package com.upvideo.app

import android.app.Activity
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var info: TextView
    private lateinit var preview: ImageView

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

        preview = ImageView(this).apply {
            adjustViewBounds = true
        }

        root.addView(button)
        root.addView(info)
        root.addView(
            preview,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        setContentView(root)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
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
}
