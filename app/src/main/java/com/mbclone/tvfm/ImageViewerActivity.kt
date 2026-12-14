package com.mbclone.tvfm

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.concurrent.Executors

/** Simple full-screen picture viewer: LEFT/RIGHT on the remote shows the previous/next picture. */
class ImageViewerActivity : AppCompatActivity() {
    private lateinit var paths: List<String>
    private var idx = 0
    private lateinit var img: ImageView
    private lateinit var caption: TextView
    private val pool = Executors.newSingleThreadExecutor()
    private var token = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        paths = intent.getStringArrayListExtra("paths") ?: emptyList()
        idx = intent.getIntExtra("index", 0)
        val f = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        img = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        caption = TextView(this).apply {
            setTextColor(Color.WHITE); setBackgroundColor(0x99000000.toInt()); textSize = 16f; setPadding(30, 14, 30, 14)
        }
        f.addView(img, ViewGroup.LayoutParams(-1, -1))
        f.addView(caption, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(f)
        show()
    }

    private fun show() {
        if (paths.isEmpty()) { finish(); return }
        idx = idx.coerceIn(0, paths.size - 1)
        val p = paths[idx]
        caption.text = "${File(p).name}    (${idx + 1}/${paths.size})    •    MENU = edit photo"
        val my = ++token
        val w = resources.displayMetrics.widthPixels
        pool.execute {
            // Load a reduced copy so big photos do not run the TV out of memory.
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(p, o)
            var s = 1
            while (o.outWidth / (s * 2) >= w) s *= 2
            val bmp: Bitmap? = try {
                BitmapFactory.decodeFile(p, BitmapFactory.Options().apply { inSampleSize = s })
            } catch (_: Throwable) { null }
            runOnUiThread { if (my == token) img.setImageBitmap(bmp) }
        }
    }

    override fun onKeyDown(code: Int, ev: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT -> { if (idx < paths.size - 1) { idx++; show() }; return true }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { if (idx > 0) { idx--; show() }; return true }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO ->
                { startActivity(android.content.Intent(this, PhotoEditorActivity::class.java).putExtra("path", paths[idx])); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                caption.visibility = if (caption.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                return true
            }
        }
        return super.onKeyDown(code, ev)
    }
}
