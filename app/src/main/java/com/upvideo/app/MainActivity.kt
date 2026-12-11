package com.upvideo.app

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var info: TextView
    private lateinit var status: TextView
    private lateinit var preview: ImageView
    private lateinit var result: ImageView
    private lateinit var btnTest: Button
    private var currentUri: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 3, pad, pad)
        }

        val button = Button(this).apply {
            text = "Escolher vídeo"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "video/*"
                }
                startActivityForResult(intent, 1)
            }
        }

        info = TextView(this).apply {
            text = "Nenhum vídeo escolhido"
            textSize = 16f
            setPadding(0, pad, 0, pad)
        }

        preview = ImageView(this).apply { adjustViewBounds = true }

        btnTest = Button(this).apply {
            text = "Melhorar frame do meio (modelo geral)"
            isEnabled = false
            setOnClickListener { testFrame() }
        }

        status = TextView(this).apply {
            textSize = 16f
            setPadding(0, pad, 0, pad)
        }

        result = ImageView(this).apply { adjustViewBounds = true }

        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        val match = LinearLayout.LayoutParams.MATCH_PARENT
        root.addView(button)
        root.addView(info)
        root.addView(preview, LinearLayout.LayoutParams(match, wrap))
        root.addView(btnTest)
        root.addView(status)
        root.addView(result, LinearLayout.LayoutParams(match, wrap))

        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            currentUri = uri
            btnTest.isEnabled = true
            status.text = ""
            result.setImageBitmap(null)
            readVideo(uri)
        }
    }

    private fun readVideo(uri: Uri) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(this, uri)

            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) {
                val t = w; w = h; h = t
            }
            val durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L

            var fps = 0f
            if (Build.VERSION.SDK_INT >= 28) {
                val frames = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull()
                if (frames != null && durMs > 0) fps = frames * 1000f / durMs
            }
            if (fps <= 0f) fps = fpsFromExtractor(uri)

            val totalFrames = (fps * durMs / 1000f).toInt()
            info.text = String.format(
                Locale.US,
                "Resolução: %dx%d\nFPS: %.2f\nDuração: %.1f s\nFrames (aprox.): %d",
                w, h, fps, durMs / 1000f, totalFrames
            )

            val bmp = r.getFrameAtTime(durMs * 500L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            preview.setImageBitmap(bmp)
        } catch (e: Exception) {
            info.text = "Erro ao ler o vídeo: " + e.message
        } finally {
            r.release()
        }
    }

    private fun fpsFromExtractor(uri: Uri): Float {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(this, uri, null)
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && f.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    return f.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat()
                }
            }
        } catch (e: Exception) {
            // ignora
        } finally {
            ex.release()
        }
        return 0f
    }

    private fun testFrame() {
        val uri = currentUri ?: return
        btnTest.isEnabled = false
        status.text = "Carregando modelo..."

        Thread {
            try {
                val r = MediaMetadataRetriever()
                r.setDataSource(this, uri)
                val durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val frame = r.getFrameAtTime(durMs * 500L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                r.release()
                if (frame == null) {
                    runOnUiThread { status.text = "Não consegui ler o frame"; btnTest.isEnabled = true }
                    return@Thread
                }
                val src = frame.copy(Bitmap.Config.ARGB_8888, false)

                val mode = Upscaler.load(assets, "general-x4v3.param", "general-x4v3.bin", 4)
                if (mode < 0) {
                    runOnUiThread { status.text = "Erro ao carregar o modelo"; btnTest.isEnabled = true }
                    return@Thread
                }
                val where = if (mode == 1) "GPU (Vulkan)" else "CPU"
                runOnUiThread { status.text = "Processando na $where..." }

                val targetW = 1920
                val targetH = Math.round(src.height * targetW / src.width.toFloat()) and 1.inv()
                val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)

                val t0 = System.currentTimeMillis()
                val code = Upscaler.process(src, out)
                val secs = (System.currentTimeMillis() - t0) / 1000f

                if (code != 0) {
                    runOnUiThread { status.text = "Erro no processamento (código $code)"; btnTest.isEnabled = true }
                    return@Thread
                }

                saveToGallery(src, "upvideo_geral_original.png")
                saveToGallery(out, "upvideo_geral_melhorado.png")

                runOnUiThread {
                    result.setImageBitmap(out)
                    status.text = String.format(
                        Locale.US,
                        "Pronto em %.1f s na %s\nSaída: %dx%d\nSalvo em Pictures/UpVideo",
                        secs, where, out.width, out.height
                    )
                    btnTest.isEnabled = true
                }
            } catch (e: Throwable) {
                runOnUiThread { status.text = "Erro: $e"; btnTest.isEnabled = true }
            }
        }.start()
    }

    private fun saveToGallery(bmp: Bitmap, name: String) {
        if (Build.VERSION.SDK_INT < 29) return
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/UpVideo")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
        contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
