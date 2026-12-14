package com.mbclone.tvfm

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.concurrent.Executors

/**
 * PDF viewer built on Android's own PdfRenderer (no extra library).
 * Remote: LEFT/RIGHT = previous/next page, UP/DOWN = scroll (and move to the next page at the end),
 * OK = zoom in steps, MENU = jump to a page number, BACK = close.
 */
class PdfViewerActivity : AppCompatActivity() {
    private var renderer: PdfRenderer? = null
    private var fd: ParcelFileDescriptor? = null
    private var pageCount = 0
    private var page = 0
    private var zoomIdx = 0
    private val zooms = floatArrayOf(1f, 1.5f, 2f, 3f)
    private val pool = Executors.newSingleThreadExecutor()        // PdfRenderer is not thread-safe: one worker only
    private val ui = Handler(Looper.getMainLooper())
    private var token = 0                                         // ignores results of pages we already left
    private var scrollToEndAfterLoad = false

    private lateinit var vScroll: ScrollView
    private lateinit var hScroll: HorizontalScrollView
    private lateinit var img: ImageView
    private lateinit var info: TextView
    private lateinit var name: String
    private val hideInfo = Runnable { info.visibility = View.GONE }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        name = File(path).name

        val root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#2B2F36")) }
        img = ImageView(this).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_START }
        hScroll = HorizontalScrollView(this).apply { isFocusable = false; isHorizontalScrollBarEnabled = false; addView(img) }
        vScroll = ScrollView(this).apply { isFocusable = false; isVerticalScrollBarEnabled = false; addView(hScroll) }
        root.addView(vScroll, FrameLayout.LayoutParams(-1, -1))
        info = TextView(this).apply {
            setTextColor(Color.WHITE); setBackgroundColor(0xCC000000.toInt()); textSize = 14f
            setPadding(Ui.dp(this@PdfViewerActivity, 16), Ui.dp(this@PdfViewerActivity, 8), Ui.dp(this@PdfViewerActivity, 16), Ui.dp(this@PdfViewerActivity, 8))
        }
        root.addView(info, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = Ui.dp(this@PdfViewerActivity, 16) })
        setContentView(root)

        try {
            fd = ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(fd!!)
            pageCount = renderer!!.pageCount
        } catch (e: SecurityException) {
            Util.toast(this, "This PDF is password-protected and cannot be opened here."); finish(); return
        } catch (e: Throwable) {
            Util.toast(this, "Cannot open this PDF: ${e.message ?: "damaged file"}"); finish(); return
        }
        if (pageCount == 0) { Util.toast(this, "This PDF has no pages"); finish(); return }
        showPage(0)
    }

    private fun showPage(p: Int, toEnd: Boolean = false) {
        if (p < 0 || p >= pageCount) return
        page = p
        scrollToEndAfterLoad = toEnd
        val my = ++token
        val screenW = resources.displayMetrics.widthPixels
        val zoom = zooms[zoomIdx]
        banner("Loading page ${p + 1}…")
        pool.execute {
            try {
                val r = renderer ?: return@execute
                synchronized(r) {
                    r.openPage(p).use { pg ->
                        // Width follows the zoom level; capped so huge zooms cannot run the TV out of memory.
                        val w = (screenW * zoom).toInt().coerceAtMost(3600)
                        val h = (w.toFloat() * pg.height / pg.width).toInt().coerceAtMost(7000)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)                  // PDFs are transparent by default
                        pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        ui.post {
                            if (my != token) { return@post }
                            img.setImageBitmap(bmp)
                            hScroll.scrollTo(0, 0)
                            vScroll.post { vScroll.scrollTo(0, if (scrollToEndAfterLoad) bmp.height else 0) }
                            banner("Page ${p + 1} of $pageCount   •   zoom ${(zoom * 100).toInt()}%   •   $name")
                        }
                    }
                }
            } catch (e: Throwable) {
                ui.post { Util.toast(this, "Cannot draw page ${p + 1}: ${e.message}") }
            }
        }
    }

    private fun banner(text: String) {
        info.text = text; info.visibility = View.VISIBLE
        ui.removeCallbacks(hideInfo); ui.postDelayed(hideInfo, 2500)
    }

    private fun gotoDialog() {
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine(true); hint = "1 - $pageCount"
            setTextColor(getColor(R.color.text)); setPadding(Ui.dp(this@PdfViewerActivity, 24), Ui.dp(this@PdfViewerActivity, 14), Ui.dp(this@PdfViewerActivity, 24), Ui.dp(this@PdfViewerActivity, 14))
        }
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Go to page").setView(et)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Go") { _, _ -> et.text.toString().toIntOrNull()?.let { showPage((it - 1).coerceIn(0, pageCount - 1)) } }
            .showTv()
    }

    override fun onKeyDown(code: Int, ev: KeyEvent): Boolean {
        val step = resources.displayMetrics.heightPixels / 3
        val zoomed = zoomIdx > 0
        when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (zoomed) hScroll.smoothScrollBy(step, 0) else showPage(page + 1); return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (zoomed) hScroll.smoothScrollBy(-step, 0) else showPage(page - 1); return true }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> { showPage(page + 1); return true }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> { showPage(page - 1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                val child = vScroll.getChildAt(0)
                val atEnd = vScroll.scrollY + vScroll.height >= child.height - 4
                if (atEnd) showPage(page + 1) else vScroll.smoothScrollBy(0, step)
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (vScroll.scrollY <= 4) { if (page > 0) showPage(page - 1, toEnd = true) } else vScroll.smoothScrollBy(0, -step)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { zoomIdx = (zoomIdx + 1) % zooms.size; showPage(page); return true }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> { gotoDialog(); return true }
        }
        return super.onKeyDown(code, ev)
    }

    override fun onDestroy() {
        token++
        pool.execute { try { synchronized(renderer ?: return@execute) { renderer?.close() }; fd?.close() } catch (_: Throwable) { } }
        pool.shutdown()
        super.onDestroy()
    }
}
