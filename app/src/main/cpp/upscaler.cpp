#include <jni.h>
#include <android/asset_manager_jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <string.h>

#include "net.h"
#include "gpu.h"

// A glslang do ncnn pede esta função, que o libc++ do NDK 26 não traz.
// Só gera um hash interno, então uma implementação simples serve.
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
static int g_scale = 2;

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

// 0 = ok, negativo = erro
JNIEXPORT jint JNICALL
Java_com_upvideo_app_Upscaler_process(JNIEnv* env, jobject, jobject inBmp, jobject outBmp) {
    if (!g_net) return -1;

    AndroidBitmapInfo ii, oi;
    AndroidBitmap_getInfo(env, inBmp, &ii);
    AndroidBitmap_getInfo(env, outBmp, &oi);

    const int w = ii.width;
    const int h = ii.height;
    const int s = g_scale;
    if ((int)oi.width != w * s || (int)oi.height != h * s) return -2;

    ncnn::Mat in = ncnn::Mat::from_android_bitmap(env, inBmp, ncnn::Mat::PIXEL_RGB);
    const float norm_in[3] = {1 / 255.f, 1 / 255.f, 1 / 255.f};
    in.substract_mean_normalize(0, norm_in);

    ncnn::Mat out(w * s, h * s, 3);

    const int tile = 128;
    const int pre = 10;

    for (int y0 = 0; y0 < h; y0 += tile) {
        for (int x0 = 0; x0 < w; x0 += tile) {
            int tw = std::min(tile, w - x0);
            int th = std::min(tile, h - y0);
            int px0 = std::max(x0 - pre, 0);
            int py0 = std::max(y0 - pre, 0);
            int px1 = std::min(x0 + tw + pre, w);
            int py1 = std::min(y0 + th + pre, h);

            ncnn::Mat tin;
            ncnn::copy_cut_border(in, tin, py0, h - py1, px0, w - px1);

            ncnn::Extractor ex = g_net->create_extractor();
            ex.input("data", tin);
            ncnn::Mat tout;
            if (ex.extract("output", tout) != 0) return -3;

            int offx = (x0 - px0) * s;
            int offy = (y0 - py0) * s;
            for (int c = 0; c < 3; c++) {
                const ncnn::Mat src = tout.channel(c);
                ncnn::Mat dst = out.channel(c);
                for (int yy = 0; yy < th * s; yy++) {
                    const float* sp = src.row(offy + yy) + offx;
                    float* dp = dst.row(y0 * s + yy) + x0 * s;
                    memcpy(dp, sp, tw * s * sizeof(float));
                }
            }
        }
    }

    const float norm_out[3] = {255.f, 255.f, 255.f};
    out.substract_mean_normalize(0, norm_out);
    out.to_android_bitmap(env, outBmp, ncnn::Mat::PIXEL_RGB);
    return 0;
}

}  // extern "C"
