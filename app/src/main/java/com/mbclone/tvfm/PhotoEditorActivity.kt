package com.mbclone.tvfm

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.ExifInterface
import android.media.MediaScannerConnection
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** Which tool is active on the canvas. */
enum class Tool { NONE, CROP, ADJUST, FILTER, DRAW, TEXT }

/**
 * The picture and everything drawn over it. Works in picture pixels; the view only scales it to fit the screen.
 * While a tool is active the TV remote's arrow keys are used by the tool (see [onKeyDown]).
 */
class EditorView(ctx: Context) : View(ctx) {
    var bmp: Bitmap? = null
    var tool = Tool.NONE
    /** Called when the tool changes the picture itself (drawing), so the screen can update its status. */
    var onInfo: ((String) -> Unit)? = null

    // Colour preview (adjust / filter)
    var previewFilter: ColorMatrixColorFilter? = null

    // Crop
    val crop = RectF()
    var cropEdge = 0                       // 0 left, 1 top, 2 right, 3 bottom, 4 move whole box
    var ratio = 0f                         // 0 = free, otherwise width / height

    // Adjust
    val adj = intArrayOf(0, 0, 0, 0)       // brightness, contrast, saturation, warmth (-100..100)
    var adjIdx = 0
    val adjNames = arrayOf("Brightness", "Contrast", "Saturation", "Warmth")

    // Filter
    var filterIdx = 0

    // Draw / text
    var work: Bitmap? = null               // editable copy while drawing or placing text
    var cx = 0f; var cy = 0f               // cursor (picture pixels)
    var penDown = false
    var penColor = Color.RED
    var penSize = 12f
    var text = "Text"
    var textSize = 80f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val over = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fit = Matrix()
    private val shown = RectF()

    init { isFocusable = true; isFocusableInTouchMode = false; setBackgroundColor(Color.parseColor("#1A1D23")) }

    fun image(): Bitmap? = work ?: bmp

    private fun layoutFit() {
        val b = image() ?: return
        val s = min(width.toFloat() / b.width, height.toFloat() / b.height)
        val w = b.width * s; val h = b.height * s
        shown.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        fit.setScale(s, s); fit.postTranslate(shown.left, shown.top)
    }

    private fun toScreen(x: Float, y: Float): Pair<Float, Float> {
        val b = image() ?: return 0f to 0f
        val s = shown.width() / b.width
        return (shown.left + x * s) to (shown.top + y * s)
    }

    override fun onDraw(c: Canvas) {
        val b = image() ?: return
        layoutFit()
        paint.colorFilter = previewFilter
        c.drawBitmap(b, fit, paint)
        paint.colorFilter = null
        val s = shown.width() / b.width
        when (tool) {
            Tool.CROP -> {
                // Darken everything outside the crop box, then outline it and mark the active edge.
                over.style = Paint.Style.FILL; over.color = 0x99000000.toInt()
                val l = shown.left + crop.left * s; val t = shown.top + crop.top * s
                val r = shown.left + crop.right * s; val bt = shown.top + crop.bottom * s
                c.drawRect(shown.left, shown.top, shown.right, t, over)
                c.drawRect(shown.left, bt, shown.right, shown.bottom, over)
                c.drawRect(shown.left, t, l, bt, over)
                c.drawRect(r, t, shown.right, bt, over)
                over.style = Paint.Style.STROKE; over.strokeWidth = 3f; over.color = Color.WHITE
                c.drawRect(l, t, r, bt, over)
                over.strokeWidth = 1f; over.color = 0x88FFFFFF.toInt()                  // thirds grid
                for (i in 1..2) {
                    c.drawLine(l + (r - l) * i / 3, t, l + (r - l) * i / 3, bt, over)
                    c.drawLine(l, t + (bt - t) * i / 3, r, t + (bt - t) * i / 3, over)
                }
                over.strokeWidth = 8f; over.color = Color.parseColor("#4C9AFF")
                when (cropEdge) {
                    0 -> c.drawLine(l, t, l, bt, over); 1 -> c.drawLine(l, t, r, t, over)
                    2 -> c.drawLine(r, t, r, bt, over); 3 -> c.drawLine(l, bt, r, bt, over)
                    else -> { over.style = Paint.Style.STROKE; c.drawRect(l + 4, t + 4, r - 4, bt - 4, over) }
                }
            }
            Tool.DRAW -> {
                val (sx, sy) = toScreen(cx, cy)
                over.style = Paint.Style.STROKE; over.strokeWidth = 2f
                over.color = if (penDown) penColor else Color.WHITE
                val rad = max(6f, penSize * s / 2)
                c.drawCircle(sx, sy, rad, over)
                c.drawLine(sx - rad - 8, sy, sx + rad + 8, sy, over); c.drawLine(sx, sy - rad - 8, sx, sy + rad + 8, over)
            }
            Tool.TEXT -> {
                val (sx, sy) = toScreen(cx, cy)
                over.style = Paint.Style.FILL; over.color = penColor; over.textSize = textSize * s
                over.typeface = Typeface.DEFAULT_BOLD
                c.drawText(text, sx, sy, over)
                over.style = Paint.Style.STROKE; over.strokeWidth = 2f; over.color = Color.WHITE
                c.drawRect(sx - 4, sy - textSize * s, sx + over.measureText(text) + 4, sy + 8, over)
            }
            Tool.ADJUST -> {
                // A small readout of the four sliders, the active one highlighted.
                over.style = Paint.Style.FILL; over.textSize = 30f; over.typeface = Typeface.DEFAULT
                over.color = 0xCC000000.toInt(); c.drawRect(16f, 16f, 360f, 16f + 4 * 44f + 12, over)
                for (i in 0..3) {
                    over.color = if (i == adjIdx) Color.parseColor("#4C9AFF") else Color.WHITE
                    c.drawText((if (i == adjIdx) "▶ " else "   ") + adjNames[i] + "  " + adj[i], 28f, 56f + i * 44f, over)
                }
            }
            Tool.FILTER -> {
                over.style = Paint.Style.FILL; over.textSize = 34f; over.typeface = Typeface.DEFAULT_BOLD
                over.color = 0xCC000000.toInt(); c.drawRect(16f, 16f, 420f, 70f, over)
                over.color = Color.WHITE
                c.drawText("◀ " + Filters.names[filterIdx] + " ▶  (${filterIdx + 1}/${Filters.names.size})", 28f, 55f, over)
            }
            Tool.NONE -> {}
        }
    }

    // ---------- Keys used by the active tool ----------

    override fun onKeyDown(code: Int, ev: KeyEvent): Boolean {
        val b = image() ?: return super.onKeyDown(code, ev)
        if (tool == Tool.NONE) return super.onKeyDown(code, ev)
        val dx = when (code) { KeyEvent.KEYCODE_DPAD_LEFT -> -1; KeyEvent.KEYCODE_DPAD_RIGHT -> 1; else -> 0 }
        val dy = when (code) { KeyEvent.KEYCODE_DPAD_UP -> -1; KeyEvent.KEYCODE_DPAD_DOWN -> 1; else -> 0 }
        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
        if (dx == 0 && dy == 0 && !ok) return super.onKeyDown(code, ev)
        // Holding a key speeds up: small steps first, then bigger ones.
        val accel = 1 + ev.repeatCount / 4
        val unit = max(2f, max(b.width, b.height) / 300f)
        val step = unit * accel
        when (tool) {
            Tool.CROP -> {
                if (ok) { cropEdge = (cropEdge + 1) % 5 }
                else moveCrop(dx, dy, step, b)
            }
            Tool.ADJUST -> {
                if (dy != 0) adjIdx = (adjIdx + dy + 4) % 4
                if (dx != 0) { adj[adjIdx] = (adj[adjIdx] + dx * 4 * accel).coerceIn(-100, 100); previewFilter = Filters.adjust(adj) }
                if (ok) { adj[adjIdx] = 0; previewFilter = Filters.adjust(adj) }
            }
            Tool.FILTER -> {
                if (dx != 0) { filterIdx = (filterIdx + dx + Filters.names.size) % Filters.names.size; previewFilter = Filters.filter(filterIdx) }
            }
            Tool.DRAW -> {
                val px = cx; val py = cy
                cx = (cx + dx * step).coerceIn(0f, b.width.toFloat()); cy = (cy + dy * step).coerceIn(0f, b.height.toFloat())
                if (ok) { penDown = !penDown; onInfo?.invoke(if (penDown) "Pen DOWN: move to draw" else "Pen up") }
                if (penDown && (dx != 0 || dy != 0)) {
                    val w = work
                    if (w != null) {
                        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = penColor; strokeWidth = penSize; strokeCap = Paint.Cap.ROUND; style = Paint.Style.STROKE }
                        Canvas(w).drawLine(px, py, cx, cy, p)
                    }
                }
            }
            Tool.TEXT -> {
                if (ok) stampText() else { cx = (cx + dx * step * 2).coerceIn(0f, b.width.toFloat()); cy = (cy + dy * step * 2).coerceIn(0f, b.height.toFloat()) }
            }
            Tool.NONE -> {}
        }
        invalidate()
        return true
    }

    private fun moveCrop(dx: Int, dy: Int, step: Float, b: Bitmap) {
        val minSize = 40f
        val w = b.width.toFloat(); val h = b.height.toFloat()
        when (cropEdge) {
            0 -> crop.left = (crop.left + dx * step).coerceIn(0f, crop.right - minSize)
            2 -> crop.right = (crop.right + dx * step).coerceIn(crop.left + minSize, w)
            1 -> crop.top = (crop.top + dy * step).coerceIn(0f, crop.bottom - minSize)
            3 -> crop.bottom = (crop.bottom + dy * step).coerceIn(crop.top + minSize, h)
            4 -> {
                val mx = (dx * step).coerceIn(-crop.left, w - crop.right); val my = (dy * step).coerceIn(-crop.top, h - crop.bottom)
                crop.offset(mx, my)
            }
        }
        if (ratio > 0 && cropEdge != 4) fitRatio(b)
    }

    /** Keeps the box at the chosen shape (like 16:9) after an edge moved, anchored on the opposite side. */
    fun fitRatio(b: Bitmap) {
        if (ratio <= 0) return
        val w = b.width.toFloat(); val h = b.height.toFloat()
        if (cropEdge == 1 || cropEdge == 3) {
            var nw = crop.height() * ratio
            if (nw > w) { nw = w; setHeight(nw / ratio, h) }
            crop.right = crop.left + nw
            if (crop.right > w) { crop.right = w; crop.left = w - nw }
        } else {
            var nh = crop.width() / ratio
            if (nh > h) { nh = h; crop.right = crop.left + nh * ratio }
            crop.bottom = crop.top + nh
            if (crop.bottom > h) { crop.bottom = h; crop.top = h - nh }
        }
    }

    private fun setHeight(nh: Float, h: Float) { crop.bottom = min(h, crop.top + nh) }

    fun resetCrop() {
        val b = image() ?: return
        crop.set(0f, 0f, b.width.toFloat(), b.height.toFloat()); cropEdge = 0
        if (ratio > 0) {                                      // biggest centred box of that shape
            val bw = b.width.toFloat(); val bh = b.height.toFloat()
            var w = bw; var h = w / ratio
            if (h > bh) { h = bh; w = h * ratio }
            crop.set((bw - w) / 2, (bh - h) / 2, (bw + w) / 2, (bh + h) / 2)
        }
        invalidate()
    }

    /** Stamps the current text onto the working picture at the cursor. */
    fun stampText() {
        val w = work ?: return
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = penColor; textSize = this@EditorView.textSize; typeface = Typeface.DEFAULT_BOLD }
        Canvas(w).drawText(text, cx, cy, p)
        onInfo?.invoke("Text placed. Move and press OK again to add another, or choose Done.")
    }
}

/** Colour maths for the Adjust and Filters tools. */
object Filters {
    val names = arrayOf("Original", "Black & white", "Sepia", "Vintage", "Cool", "Warm", "Vivid", "Fade", "Noir", "Invert")

    fun filter(i: Int): ColorMatrixColorFilter? {
        if (i == 0) return null
        val m = ColorMatrix()
        when (i) {
            1 -> m.setSaturation(0f)
            2 -> m.set(floatArrayOf(0.393f, 0.769f, 0.189f, 0f, 0f, 0.349f, 0.686f, 0.168f, 0f, 0f, 0.272f, 0.534f, 0.131f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
            3 -> { m.setSaturation(0.6f); m.postConcat(ColorMatrix(floatArrayOf(1.1f, 0f, 0f, 0f, 12f, 0f, 1.0f, 0f, 0f, 6f, 0f, 0f, 0.85f, 0f, -6f, 0f, 0f, 0f, 1f, 0f))) }
            4 -> m.set(floatArrayOf(0.9f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1.15f, 0f, 6f, 0f, 0f, 0f, 1f, 0f))
            5 -> m.set(floatArrayOf(1.15f, 0f, 0f, 0f, 6f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 0.88f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
            6 -> { m.setSaturation(1.5f); m.postConcat(contrast(1.1f)) }
            7 -> m.postConcat(ColorMatrix(floatArrayOf(0.8f, 0f, 0f, 0f, 40f, 0f, 0.8f, 0f, 0f, 40f, 0f, 0f, 0.8f, 0f, 40f, 0f, 0f, 0f, 1f, 0f)))
            8 -> { m.setSaturation(0f); m.postConcat(contrast(1.5f)) }
            9 -> m.set(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))
        }
        return ColorMatrixColorFilter(m)
    }

    private fun contrast(c: Float) = ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, 128f * (1 - c), 0f, c, 0f, 0f, 128f * (1 - c), 0f, 0f, c, 0f, 128f * (1 - c), 0f, 0f, 0f, 1f, 0f))

    /** a = brightness, contrast, saturation, warmth, each -100..100. */
    fun adjust(a: IntArray): ColorMatrixColorFilter? {
        if (a.all { it == 0 }) return null
        val m = ColorMatrix()
        m.setSaturation(1f + a[2] / 100f)
        m.postConcat(contrast(1f + a[1] / 100f))
        val b = a[0] * 1.28f
        m.postConcat(ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, b, 0f, 1f, 0f, 0f, b, 0f, 0f, 1f, 0f, b, 0f, 0f, 0f, 1f, 0f)))
        val w = a[3] / 200f
        m.postConcat(ColorMatrix(floatArrayOf(1f + w, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f - w, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
        return ColorMatrixColorFilter(m)
    }
}

/**
 * Photo editor: rotate, flip, crop, brightness/contrast/saturation/warmth, filters, drawing and text.
 * Pictures are edited at up to 2048 px on the long side so the TV never runs out of memory.
 */
class PhotoEditorActivity : AppCompatActivity() {
    private lateinit var file: File
    private lateinit var view: EditorView
    private lateinit var hint: TextView
    private lateinit var barHolder: LinearLayout
    private lateinit var hs: HorizontalScrollView
    private var base: Bitmap? = null
    private val undo = ArrayList<Bitmap>()
    private var dirty = false
    private val bg = Executors.newSingleThreadExecutor()
    private val colors = intArrayOf(Color.RED, Color.WHITE, Color.BLACK, Color.YELLOW, Color.parseColor("#4C9AFF"), Color.GREEN, Color.MAGENTA, Color.parseColor("#FF8A00"))
    private var colorIdx = 0
    private val sizes = floatArrayOf(6f, 12f, 24f, 48f)
    private var sizeIdx = 1
    private val ratios = floatArrayOf(0f, 1f, 4f / 3, 3f / 4, 16f / 9, 9f / 16)
    private val ratioNames = arrayOf("Free", "1:1", "4:3", "3:4", "16:9", "9:16")
    private var ratioIdx = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        file = File(intent.getStringExtra("path") ?: run { finish(); return })

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.bg)) }
        view = EditorView(this)
        view.onInfo = { hint.text = it }
        hint = TextView(this).apply { textSize = 12f; setTextColor(getColor(R.color.text_dim)); setPadding(Ui.dp(this@PhotoEditorActivity, 16), Ui.dp(this@PhotoEditorActivity, 4), 0, Ui.dp(this@PhotoEditorActivity, 2)) }
        barHolder = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(Ui.dp(this@PhotoEditorActivity, 12), Ui.dp(this@PhotoEditorActivity, 2), Ui.dp(this@PhotoEditorActivity, 12), Ui.dp(this@PhotoEditorActivity, 6)) }
        hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(barHolder) }
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(hint); root.addView(hs)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        showMainBar()
        hint.text = "Loading…"
        bg.execute {
            val bmp = load(file)
            runOnUiThread {
                if (bmp == null) { Util.toast(this, "Cannot open this picture"); finish(); return@runOnUiThread }
                base = bmp; view.bmp = bmp; view.invalidate()
                hint.text = "${file.name}   ${bmp.width}×${bmp.height}   •   pick a tool below"
            }
        }
    }

    /** Loads the picture reduced to at most 2048 px and turned the right way up using its EXIF tag. */
    private fun load(f: File): Bitmap? {
        return try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (max(o.outWidth, o.outHeight) / (s * 2) >= 2048) s *= 2
        var bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s; inMutable = true }) ?: return null
        val rot = when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }
        if (rot != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true)
        if (!bmp.isMutable) bmp = bmp.copy(Bitmap.Config.ARGB_8888, true)
        bmp
        } catch (_: Throwable) { null }
    }

    // =====================================================================================
    // Button bars
    // =====================================================================================

    private fun btn(text: String, onClick: () -> Unit): TextView = Ui.button(this, text, onClick)

    private fun setBar(vararg items: TextView) {
        barHolder.removeAllViews(); items.forEach { barHolder.addView(it) }
        hs.scrollTo(0, 0)
    }

    private fun showMainBar() {
        view.tool = Tool.NONE; view.previewFilter = null
        setBar(
            btn("Rotate left") { geometry { rotate(-90f) } }, btn("Rotate right") { geometry { rotate(90f) } },
            btn("Flip ↔") { geometry { flip(true) } }, btn("Flip ↕") { geometry { flip(false) } },
            btn("Crop") { startCrop() }, btn("Adjust") { startAdjust() }, btn("Filters") { startFilter() },
            btn("Draw") { startDraw() }, btn("Text") { startText() },
            btn("Undo") { undoLast() }, btn("Save") { saveDialog() }, btn("Close") { goBack() }
        )
        view.invalidate()
    }

    private fun toolBar(vararg extra: TextView, applyLabel: String = "Apply", onApply: () -> Unit) {
        setBar(*extra, btn(applyLabel) { onApply() }, btn("Cancel") { cancelTool() })
        view.requestFocus()
    }

    // =====================================================================================
    // Undo and geometry
    // =====================================================================================

    private fun commit(newBmp: Bitmap) {
        base?.let { undo.add(it); if (undo.size > 5) undo.removeAt(0) }        // keep only 5 steps to spare memory
        base = newBmp; view.bmp = newBmp; view.work = null; dirty = true
        hint.text = "${newBmp.width}×${newBmp.height}"
        view.invalidate()
    }

    private fun undoLast() {
        if (undo.isEmpty()) { Util.toast(this, "Nothing to undo"); return }
        val b = undo.removeAt(undo.size - 1)
        base = b; view.bmp = b; view.invalidate(); hint.text = "Undone  (${undo.size} step(s) left)"
    }

    private inline fun geometry(f: Bitmap.() -> Bitmap) { base?.let { commit(it.f()) } }
    private fun Bitmap.rotate(deg: Float) = Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(deg) }, true)
    private fun Bitmap.flip(horizontal: Boolean) =
        Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { if (horizontal) preScale(-1f, 1f) else preScale(1f, -1f) }, true)

    // =====================================================================================
    // Tools
    // =====================================================================================

    private fun cancelTool() { view.work = null; showMainBar(); hint.text = "Cancelled"; view.requestFocus(); focusFirstButton() }
    private fun focusFirstButton() { barHolder.getChildAt(0)?.requestFocus() }

    private fun startCrop() {
        view.tool = Tool.CROP; view.ratio = ratios[ratioIdx]; view.resetCrop()
        hint.text = "CROP: OK picks the edge (blue)  •  arrows move it  •  BACK = Apply/Cancel buttons"
        toolBar(btn("Shape: ${ratioNames[ratioIdx]}") {
            ratioIdx = (ratioIdx + 1) % ratios.size; view.ratio = ratios[ratioIdx]; view.resetCrop()
            (barHolder.getChildAt(0) as TextView).text = "Shape: ${ratioNames[ratioIdx]}"
        }) {
            val b = base ?: return@toolBar
            val r = view.crop
            val x = r.left.toInt().coerceIn(0, b.width - 1); val y = r.top.toInt().coerceIn(0, b.height - 1)
            val w = r.width().toInt().coerceIn(1, b.width - x); val h = r.height().toInt().coerceIn(1, b.height - y)
            val out = Bitmap.createBitmap(b, x, y, w, h).copy(Bitmap.Config.ARGB_8888, true)
            showMainBar(); commit(out); focusFirstButton()
        }
    }

    private fun startAdjust() {
        view.tool = Tool.ADJUST; view.adj.fill(0); view.adjIdx = 0; view.previewFilter = null
        hint.text = "ADJUST: UP/DOWN choose  •  LEFT/RIGHT change  •  OK resets that slider  •  BACK = Apply/Cancel"
        toolBar { applyColor(view.previewFilter) }
        view.invalidate()
    }

    private fun startFilter() {
        view.tool = Tool.FILTER; view.filterIdx = 0; view.previewFilter = null
        hint.text = "FILTERS: LEFT/RIGHT to browse  •  BACK = Apply/Cancel"
        toolBar { applyColor(view.previewFilter) }
        view.invalidate()
    }

    /** Bakes the previewed colour change into a new picture. */
    private fun applyColor(f: ColorMatrixColorFilter?) {
        val b = base ?: return
        if (f == null) { showMainBar(); focusFirstButton(); return }
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(b, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = f })
        showMainBar(); commit(out); focusFirstButton()
    }

    private fun startDraw() {
        val b = base ?: return
        view.work = b.copy(Bitmap.Config.ARGB_8888, true)
        view.tool = Tool.DRAW; view.cx = b.width / 2f; view.cy = b.height / 2f; view.penDown = false
        view.penColor = colors[colorIdx]; view.penSize = sizes[sizeIdx] * max(1f, max(b.width, b.height) / 1000f)
        hint.text = "DRAW: arrows move the cursor  •  OK = pen down/up  •  BACK = Done/Cancel buttons"
        toolBar(colorButton(), sizeButton(), applyLabel = "Done") { view.work?.let { w -> showMainBar(); commit(w); focusFirstButton() } }
        view.invalidate()
    }

    private fun startText() {
        val b = base ?: return
        input("Text to add", view.text) { t ->
            if (t.isBlank()) return@input
            view.text = t
            view.work = b.copy(Bitmap.Config.ARGB_8888, true)
            view.tool = Tool.TEXT; view.cx = b.width / 6f; view.cy = b.height / 2f
            view.penColor = colors[colorIdx]; view.textSize = 40f * sizes[sizeIdx] / 12f * max(1f, max(b.width, b.height) / 1000f)
            hint.text = "TEXT: arrows move it  •  OK stamps it on the picture  •  BACK = Done/Cancel buttons"
            toolBar(colorButton(), sizeButton(), btn("Edit text") { input("Text to add", view.text) { s -> if (s.isNotBlank()) { view.text = s; view.invalidate() } } },
                applyLabel = "Done") { view.work?.let { w -> showMainBar(); commit(w); focusFirstButton() } }
            view.invalidate()
        }
    }

    private fun colorButton(): TextView = btn("Colour ●") {
        colorIdx = (colorIdx + 1) % colors.size; view.penColor = colors[colorIdx]
        (barHolder.getChildAt(0) as TextView).setTextColor(colors[colorIdx]); view.invalidate()
    }.also { it.setTextColor(colors[colorIdx]) }

    private fun sizeButton(): TextView = btn("Size") {
        val b = base
        if (b != null) {
        sizeIdx = (sizeIdx + 1) % sizes.size
        val k = max(1f, max(b.width, b.height) / 1000f)
        view.penSize = sizes[sizeIdx] * k
        view.textSize = 40f * sizes[sizeIdx] / 12f * k
        hint.text = "Size ${sizeIdx + 1} of ${sizes.size}"; view.invalidate()
        }
    }

    private fun input(title: String, initial: String, done: (String) -> Unit) {
        val et = EditText(this).apply {
            setText(initial); setSingleLine(true); setTextColor(getColor(R.color.text))
            setPadding(Ui.dp(this@PhotoEditorActivity, 24), Ui.dp(this@PhotoEditorActivity, 14), Ui.dp(this@PhotoEditorActivity, 24), Ui.dp(this@PhotoEditorActivity, 14))
        }
        val d = AlertDialog.Builder(this, R.style.DialogTheme).setTitle(title).setView(et)
            .setNegativeButton("Cancel", null).setPositiveButton("OK") { _, _ -> done(et.text.toString()) }.create()
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show(); et.selectAll()
    }

    // =====================================================================================
    // Back and save
    // =====================================================================================

    private fun goBack() {
        when {
            view.tool != Tool.NONE -> {
                // First BACK moves to the Apply/Cancel buttons; BACK again on them cancels the tool.
                if (view.hasFocus()) barHolder.getChildAt(barHolder.childCount - 2)?.requestFocus() else cancelTool()
            }
            dirty -> AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Leave without saving?")
                .setMessage("Your changes will be lost.").setNegativeButton("Keep editing", null)
                .setNeutralButton("Save") { _, _ -> saveDialog() }
                .setPositiveButton("Discard") { _, _ -> finish() }.showTv()
            else -> finish()
        }
    }

    private fun saveDialog() {
        val b = base ?: return
        if (view.tool != Tool.NONE) { Util.toast(this, "Finish the current tool first (Apply or Cancel)"); return }
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Save picture")
            .setItems(arrayOf("Save as a new copy", "Replace the original", "Cancel")) { _, i ->
                if (i == 2) return@setItems
                val png = Util.ext(file.name) == "png"
                val ext = if (png) "png" else "jpg"
                val dir = file.parentFile ?: return@setItems
                val target = if (i == 0) Ops.uniqueName(dir, file.nameWithoutExtension + "_edited." + ext, false) else file
                if (!Fs.canWrite(this, dir)) { Util.toast(this, "Cannot write to this folder"); return@setItems }
                hint.text = "Saving…"
                bg.execute {
                    try {
                        Fs.openOut(applicationContext, target).use { out ->
                            val ok = b.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 92, out)
                            if (!ok) throw java.io.IOException("Could not encode the picture")
                        }
                        MediaScannerConnection.scanFile(this, arrayOf(target.path), null, null)
                        runOnUiThread { dirty = false; hint.text = "Saved: ${target.name}"; Util.toast(this, "Saved ${target.name}") }
                    } catch (e: Throwable) {
                        runOnUiThread { hint.text = "Save failed"; Util.toast(this, "Could not save: ${Ops.explain(e)}") }
                    }
                }
            }.showTv()
    }
}
