#include <jni.h>
#include <android/asset_manager_jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <string.h>
#include <vector>

#include "net.h"
#include "gpu.h"

// A glslang do ncnn pede esta função, que o libc++ do NDK 26 não traz.
namespace std {
inline namespace __ndk1 {
__attribute__((weak, visibility("default")))
size_t __hash_memory(const void* p, size_t n) noexcept {
    const unsigned char* d = static_cast<const unsigned char*>(p);
    uint64_t h = 1469598103934665603ULL;
    for (size_t i = 0; i < n; i++) {
        h ^= d[i];
        h *= 1099511628211ULL;
    }
    return static_cast<size_t>(h);
}
}  // namespace __ndk1
}  // namespace std

static ncnn::Net* g_net = nullptr;
static int g_scale = 4;

static inline unsigned char to8(float v) {
    v = v * 255.f + 0.5f;
    if (v < 0.f) return 0;
    if (v > 255.f) return 255;
    return (unsigned char)v;
}

// Reduz uma imagem RGB (W x H) para ow x oh por média de área e grava em RGBA.
static void area_downscale(const unsigned char* src, int W, int H,
                           unsigned char* dst, int dstStride, int ow, int oh) {
    const double sx = (double)W / ow;
    const double sy = (double)H / oh;
    for (int oy = 0; oy < oh; oy++) {
        const double fy0 = oy * sy;
        const double fy1 = (oy + 1) * sy;
        const int iy0 = (int)fy0;
        const int iy1 = std::min(H, (int)std::ceil(fy1));
        unsigned char* drow = dst + (size_t)oy * dstStride;
        for (int ox = 0; ox < ow; ox++) {
            const double fx0 = ox * sx;
            const double fx1 = (ox + 1) * sx;
            const int ix0 = (int)fx0;
            const int ix1 = std::min(W, (int)std::ceil(fx1));
            double r = 0, g = 0, b = 0, ws = 0;
            for (int iy = iy0; iy < iy1; iy++) {
                const double wy = std::min(fy1, (double)(iy + 1)) - std::max(fy0, (double)iy);
                const unsigned char* srow = src + (size_t)iy * W * 3;
                for (int ix = ix0; ix < ix1; ix++) {
                    const double wx = std::min(fx1, (double)(ix + 1)) - std::max(fx0, (double)ix);
                    const double wgt = wx * wy;
                    const unsigned char* p = srow + (size_t)ix * 3;
                    r += p[0] * wgt;
                    g += p[1] * wgt;
                    b += p[2] * wgt;
                    ws += wgt;
                }
            }
            unsigned char* d = drow + (size_t)ox * 4;
            d[0] = (unsigned char)(r / ws + 0.5);
            d[1] = (unsigned char)(g / ws + 0.5);
            d[2] = (unsigned char)(b / ws + 0.5);
            d[3] = 255;
        }
    }
}

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    ncnn::create_gpu_instance();
    return JNI_VERSION_1_4;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM* vm, void* reserved) {
    ncnn::destroy_gpu_instance();
}

// Retorna 1 = carregou com GPU, 0 = carregou na CPU, -1 = erro
JNIEXPORT jint JNICALL
Java_com_upvideo_app_Upscaler_load(JNIEnv* env, jobject, jobject assetManager,
                                   jstring param, jstring bin, jint scale) {
    delete g_net;
    g_net = new ncnn::Net();

    bool gpu = ncnn::get_gpu_count() > 0;
    g_net->opt.use_vulkan_compute = gpu;

    AAssetManager* mgr = AAssetManager_fromJava(env, assetManager);
    const char* p = env->GetStringUTFChars(param, nullptr);
    const char* b = env->GetStringUTFChars(bin, nullptr);
    int r1 = g_net->load_param(mgr, p);
    int r2 = g_net->load_model(mgr, b);
    env->ReleaseStringUTFChars(param, p);
    env->ReleaseStringUTFChars(bin, b);

    if (r1 != 0 || r2 != 0) {
        delete g_net;
        g_net = nullptr;
        return -1;
    }
    g_scale = scale;
    return gpu ? 1 : 0;
}

// A saída pode ter qualquer tamanho: o resultado do modelo é reduzido para ele.
// 0 = ok, negativo = erro
JNIEXPORT jint JNICALL
Java_com_upvideo_app_Upscaler_process(JNIEnv* env, jobject, jobject inBmp, jobject outBmp) {
    if (!g_net) return -1;

    AndroidBitmapInfo ii, oi;
    if (AndroidBitmap_getInfo(env, inBmp, &ii) != 0) return -2;
    if (AndroidBitmap_getInfo(env, outBmp, &oi) != 0) return -2;
    if (ii.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        oi.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return -2;

    const int w = ii.width;
    const int h = ii.height;
    const int s = g_scale;
    const int W = w * s;
    const int H = h * s;

    const char* inName = "data";
    const char* outName = "output";
    if (!g_net->input_names().empty()) inName = g_net->input_names()[0];
    if (!g_net->output_names().empty()) outName = g_net->output_names()[0];

    ncnn::Mat in = ncnn::Mat::from_android_bitmap(env, inBmp, ncnn::Mat::PIXEL_RGB);
    const float norm_in[3] = {1 / 255.f, 1 / 255.f, 1 / 255.f};
    in.substract_mean_normalize(0, norm_in);

    std::vector<unsigned char> big((size_t)W * H * 3);

    const int tile = 128;
    const int pre = 10;

    for (int y0 = 0; y0 < h; y0 += tile) {
        for (int x0 = 0; x0 < w; x0 += tile) {
            const int tw = std::min(tile, w - x0);
            const int th = std::min(tile, h - y0);
            const int px0 = std::max(x0 - pre, 0);
            const int py0 = std::max(y0 - pre, 0);
            const int px1 = std::min(x0 + tw + pre, w);
            const int py1 = std::min(y0 + th + pre, h);

            ncnn::Mat tin;
            ncnn::copy_cut_border(in, tin, py0, h - py1, px0, w - px1);

            ncnn::Extractor ex = g_net->create_extractor();
            ex.input(inName, tin);
            ncnn::Mat tout;
            if (ex.extract(outName, tout) != 0) return -3;

            const int offx = (x0 - px0) * s;
            const int offy = (y0 - py0) * s;
            const ncnn::Mat c0 = tout.channel(0);
            const ncnn::Mat c1 = tout.channel(1);
            const ncnn::Mat c2 = tout.channel(2);
            for (int yy = 0; yy < th * s; yy++) {
                const float* r0 = c0.row(offy + yy) + offx;
                const float* r1 = c1.row(offy + yy) + offx;
                const float* r2 = c2.row(offy + yy) + offx;
                unsigned char* dp = big.data() + ((size_t)(y0 * s + yy) * W + (size_t)x0 * s) * 3;
                for (int xx = 0; xx < tw * s; xx++) {
                    dp[0] = to8(r0[xx]);
                    dp[1] = to8(r1[xx]);
                    dp[2] = to8(r2[xx]);
                    dp += 3;
                }
            }
        }
    }

    void* px = nullptr;
    if (AndroidBitmap_lockPixels(env, outBmp, &px) != 0) return -4;
    area_downscale(big.data(), W, H, (unsigned char*)px, (int)oi.stride, (int)oi.width, (int)oi.height);
    AndroidBitmap_unlockPixels(env, outBmp);
    return 0;
}

}  // extern "C"
