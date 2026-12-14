package com.mbclone.tvfm

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

/** Turns document blocks (paragraphs, tables, pictures) into Android views. Used by Word, ODT and PowerPoint viewers. */
object BlockRender {
    private val headingSizes = floatArrayOf(14f, 24f, 20f, 17f, 15f, 14f, 14f)
    private val ink = Color.parseColor("#1A1A1A")

    private fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun text(c: Context, p: Para, scale: Float): TextView {
        val sb = SpannableStringBuilder()
        if (p.bullet != null) sb.append(p.bullet).append("  ")
        for (r in p.runs) {
            val start = sb.length
            sb.append(r.text)
            val end = sb.length
            if (end == start) continue
            val bold = r.bold || p.heading in 1..4
            if (bold || r.italic) sb.setSpan(StyleSpan(when { bold && r.italic -> Typeface.BOLD_ITALIC; bold -> Typeface.BOLD; else -> Typeface.ITALIC }), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (r.underline) sb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            r.color?.let { sb.setSpan(ForegroundColorSpan(it), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            r.sizeSp?.let { if (p.heading == 0) sb.setSpan(AbsoluteSizeSpan((it * scale).toInt().coerceIn(8, 60), true), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
        return TextView(c).apply {
            text = sb; setTextColor(ink); textSize = headingSizes[p.heading.coerceIn(0, 6)] * scale
            gravity = when (p.align) { 1 -> Gravity.CENTER_HORIZONTAL; 2 -> Gravity.END; else -> Gravity.START }
            setPadding(dp(c, 24 * p.indent), dp(c, if (p.heading > 0) 10 else 2), 0, dp(c, if (p.heading > 0) 4 else 2))
            setLineSpacing(0f, 1.1f)
        }
    }

    fun view(c: Context, b: Block, scale: Float = 1f): View = when (b) {
        is Para -> text(c, b, scale)
        is Img -> ImageView(c).apply { setImageBitmap(b.bmp); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(0, dp(c, 6), 0, dp(c, 6)) }
        is Tbl -> TableLayout(c).apply {
            isStretchAllColumns = true; setPadding(0, dp(c, 6), 0, dp(c, 6))
            for (row in b.rows) addView(TableRow(c).apply {
                for (cell in row) addView(LinearLayout(c).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(c, 6), dp(c, 4), dp(c, 6), dp(c, 4))
                    background = GradientDrawable().apply { setColor(Color.WHITE); setStroke(1, 0xFF999999.toInt()) }
                    for (x in cell) addView(view(c, x, 0.85f * scale))
                }, TableRow.LayoutParams(0, TableRow.LayoutParams.WRAP_CONTENT, 1f))
            })
        }
        PageBreak -> View(c).apply { setBackgroundColor(0xFFCCCCCC.toInt()); layoutParams = ViewGroup.LayoutParams(-1, dp(c, 2)) }
    }
}

/** A list that scrolls with UP/DOWN and lets focus leave upwards (to the buttons) when already at the top. */
class ScrollList(ctx: Context) : RecyclerView(ctx) {
    init { isFocusable = true; descendantFocusability = FOCUS_BLOCK_DESCENDANTS }
    override fun onKeyDown(code: Int, ev: KeyEvent): Boolean {
        val page = height * 2 / 3
        val step = if (ev.repeatCount > 5) page else height / 4
        when (code) {
            KeyEvent.KEYCODE_DPAD_DOWN -> { smoothScrollBy(0, step); return true }
            KeyEvent.KEYCODE_DPAD_UP -> { if (!canScrollVertically(-1)) return false; smoothScrollBy(0, -step); return true }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT -> { smoothScrollBy(0, page); return true }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { smoothScrollBy(0, -page); return true }
        }
        return super.onKeyDown(code, ev)
    }
}

/** A spreadsheet grid drawn directly (fast even with thousands of cells). Arrows move the selected cell. */
class SheetView(ctx: Context) : View(ctx) {
    var sheet: SheetData? = null
    var onCell: ((String) -> Unit)? = null
    private var selR = 0; private var selC = 0
    private var sx = 0; private var sy = 0
    private var colW = IntArray(0)
    private val d = ctx.resources.displayMetrics.density
    private val rowH = (28 * d).toInt(); private val headH = (26 * d).toInt(); private val rowHdrW = (52 * d).toInt()
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13 * d }
    private val lp = Paint().apply { color = 0xFFD0D4DA.toInt(); strokeWidth = 1f }
    private val fill = Paint()

    init { isFocusable = true; background = ctx.getDrawable(R.drawable.bg_focusable) }

    fun load(s: SheetData) {
        sheet = s; selR = 0; selC = 0; sx = 0; sy = 0
        // Column width from the longest text among the first rows.
        colW = IntArray(s.cols) { c ->
            var m = 4
            for (r in 0 until minOf(300, s.rows.size)) m = maxOf(m, s.rows[r].getOrElse(c) { "" }.length.coerceAtMost(40))
            (m * 8.2f * d).toInt().coerceIn((56 * d).toInt(), (300 * d).toInt())
        }
        report(); invalidate()
    }

    private fun colName(i: Int): String { var n = i; var s = ""; do { s = ('A' + n % 26) + s; n = n / 26 - 1 } while (n >= 0); return s }
    private fun colX(c: Int): Int { var x = 0; for (i in 0 until c) x += colW[i]; return x }
    private fun cell(r: Int, c: Int) = sheet?.rows?.getOrNull(r)?.getOrNull(c) ?: ""

    private fun report() { onCell?.invoke("${colName(selC)}${selR + 1}:  ${cell(selR, selC)}") }

    override fun onDraw(c: Canvas) {
        val s = sheet ?: return
        val w = width; val h = height
        fill.color = Color.WHITE; c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fill)
        val firstRow = (sy / rowH).coerceAtLeast(0)
        val lastRow = minOf(s.rows.size - 1, (sy + h - headH) / rowH + 1)
        // Visible columns
        var firstCol = 0; while (firstCol < s.cols - 1 && colX(firstCol + 1) <= sx) firstCol++
        // Cells
        for (r in firstRow..lastRow) {
            val y = headH + r * rowH - sy
            var x = rowHdrW + colX(firstCol) - sx
            var col = firstCol
            while (col < s.cols && x < w) {
                val cw = colW[col]
                val selected = r == selR && col == selC
                if (selected) { fill.color = 0xFFCFE3FF.toInt(); c.drawRect(x.toFloat(), y.toFloat(), (x + cw).toFloat(), (y + rowH).toFloat(), fill) }
                val t = cell(r, col)
                if (t.isNotEmpty()) {
                    tp.color = Color.parseColor("#1A1A1A")
                    c.save(); c.clipRect(x + 3 * d, y.toFloat(), (x + cw - 3 * d), (y + rowH).toFloat())
                    c.drawText(t.replace('\n', ' '), x + 6 * d, y + rowH * 0.68f, tp); c.restore()
                }
                c.drawLine(x.toFloat(), y.toFloat(), x.toFloat(), (y + rowH).toFloat(), lp)
                if (selected) { lp.color = 0xFF1A73E8.toInt(); lp.strokeWidth = 3f; c.drawRect(x.toFloat(), y.toFloat(), (x + cw).toFloat(), (y + rowH).toFloat(), Paint().apply { style = Paint.Style.STROKE; color = 0xFF1A73E8.toInt(); strokeWidth = 3f }); lp.color = 0xFFD0D4DA.toInt(); lp.strokeWidth = 1f }
                x += cw; col++
            }
            c.drawLine(rowHdrW.toFloat(), (y + rowH).toFloat(), w.toFloat(), (y + rowH).toFloat(), lp)
        }
        // Row numbers (left) and column letters (top) stay in place.
        fill.color = 0xFFEEF0F3.toInt()
        c.drawRect(0f, 0f, w.toFloat(), headH.toFloat(), fill); c.drawRect(0f, 0f, rowHdrW.toFloat(), h.toFloat(), fill)
        tp.color = 0xFF555B66.toInt(); tp.textAlign = Paint.Align.CENTER
        for (r in firstRow..lastRow) c.drawText("${r + 1}", rowHdrW / 2f, headH + r * rowH - sy + rowH * 0.68f, tp)
        var x = rowHdrW + colX(firstCol) - sx; var col = firstCol
        while (col < s.cols && x < w) { c.drawText(colName(col), x + colW[col] / 2f, headH * 0.7f, tp); x += colW[col]; col++ }
        tp.textAlign = Paint.Align.LEFT
        fill.color = 0xFFEEF0F3.toInt(); c.drawRect(0f, 0f, rowHdrW.toFloat(), headH.toFloat(), fill)
    }

    private fun ensureVisible() {
        val s = sheet ?: return
        val viewW = width - rowHdrW; val viewH = height - headH
        val cx = colX(selC); val cw = colW[selC]
        if (cx < sx) sx = cx else if (cx + cw > sx + viewW) sx = cx + cw - viewW
        val cy = selR * rowH
        if (cy < sy) sy = cy else if (cy + rowH > sy + viewH) sy = cy + rowH - viewH
        if (sx < 0) sx = 0; if (sy < 0) sy = 0
    }

    override fun onKeyDown(code: Int, ev: KeyEvent): Boolean {
        val s = sheet ?: return super.onKeyDown(code, ev)
        if (s.rows.isEmpty() || s.cols == 0) return super.onKeyDown(code, ev)
        val k = if (ev.repeatCount > 8) 5 else 1
        when (code) {
            KeyEvent.KEYCODE_DPAD_DOWN -> selR = minOf(s.rows.size - 1, selR + k)
            KeyEvent.KEYCODE_DPAD_UP -> { if (selR == 0) return false; selR = maxOf(0, selR - k) }
            KeyEvent.KEYCODE_DPAD_RIGHT -> selC = minOf(s.cols - 1, selC + k)
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (selC == 0) return super.onKeyDown(code, ev); selC = maxOf(0, selC - k) }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT -> selR = minOf(s.rows.size - 1, selR + 15)
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> selR = maxOf(0, selR - 15)
            else -> return super.onKeyDown(code, ev)
        }
        ensureVisible(); report(); invalidate()
        return true
    }
}

/** One slide: scrolls with UP/DOWN; LEFT/RIGHT go to the previous/next slide. */
class SlideScroll(ctx: Context) : ScrollView(ctx) {
    var onStep: ((Int) -> Unit)? = null
    init { isFocusable = true; isFillViewport = true; background = ctx.getDrawable(R.drawable.bg_focusable) }
    override fun onKeyDown(code: Int, ev: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> { onStep?.invoke(1); return true }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> { onStep?.invoke(-1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { smoothScrollBy(0, height / 3); return true }
            KeyEvent.KEYCODE_DPAD_UP -> { if (scrollY <= 0) return false; smoothScrollBy(0, -height / 3); return true }
        }
        return super.onKeyDown(code, ev)
    }
}

/**
 * Viewer for Word (.docx), Excel (.xlsx), PowerPoint (.pptx), their OpenDocument cousins (.odt .ods .odp) and CSV.
 * It reads the files itself (no heavy office library). Slides show their text and pictures, not the exact layout.
 */
class OfficeActivity : AppCompatActivity() {
    private lateinit var file: File
    private lateinit var scr: Ui.Screen
    private val bg = Executors.newSingleThreadExecutor()
    private var docBlocks: List<Block> = emptyList()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        file = File(intent.getStringExtra("path") ?: run { finish(); return })
        scr = Ui.screen(this, file.name)
        scr.root.removeView(scr.list)
        scr.hint.text = "Opening…"
        scr.bar.addView(Ui.button(this, "Open with another app") { Util.open(this, file) })
        scr.bar.addView(Ui.button(this, "Close") { finish() })
        setContentView(scr.root)
        val kind = Office.kindOf(file.name)
        bg.execute {
            try {
                val ext = Util.ext(file.name)
                when (kind) {
                    "doc" -> { val bl = if (ext == "odt") Office.readOdt(file) else Office.readDocx(file); runOnUiThread { showDoc(bl) } }
                    "sheet" -> { val sh = when (ext) { "xlsx" -> Office.readXlsx(file); "ods" -> Office.readOds(file); else -> Office.readCsv(file) }; runOnUiThread { showSheets(sh) } }
                    "slides" -> { val sl = if (ext == "odp") Office.readOdp(file) else Office.readPptx(file); runOnUiThread { showSlides(sl) } }
                    else -> throw OfficeUnsupported("This file type is not supported by the built-in viewer.")
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    val msg = if (e is OfficeUnsupported) e.message else "Could not read this file: ${e.message ?: e.javaClass.simpleName}"
                    AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Cannot show this file")
                        .setMessage(msg + "\n\nYou can try opening it with another app on the TV.")
                        .setPositiveButton("Open with another app") { _, _ -> Util.open(this, file); finish() }
                        .setNegativeButton("Close") { _, _ -> finish() }.showTv()
                }
            }
        }
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    // ---------- Word ----------

    private fun showDoc(blocks: List<Block>) {
        docBlocks = blocks
        val list = ScrollList(this).apply {
            layoutManager = LinearLayoutManager(this@OfficeActivity); setBackgroundColor(0xFF3A3F47.toInt()); itemAnimator = null
            val side = ((resources.displayMetrics.widthPixels - dp(40) - dp(760)) / 2).coerceAtLeast(dp(8))
            setPadding(side, dp(8), side, dp(8)); clipToPadding = true
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = blocks.size
                override fun onCreateViewHolder(p: ViewGroup, t: Int): RecyclerView.ViewHolder {
                    val f = FrameLayout(this@OfficeActivity).apply { setBackgroundColor(Color.WHITE); setPadding(dp(32), 0, dp(32), 0); layoutParams = RecyclerView.LayoutParams(-1, -2) }
                    return object : RecyclerView.ViewHolder(f) {}
                }
                override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                    val f = h.itemView as FrameLayout; f.removeAllViews(); f.addView(BlockRender.view(this@OfficeActivity, blocks[i]))
                    f.setPadding(dp(32), if (i == 0) dp(24) else 0, dp(32), if (i == blocks.size - 1) dp(24) else 0)
                }
            }
        }
        scr.root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        scr.bar.addView(Ui.button(this, "Save as PDF") { savePdf() }, 0)
        scr.hint.text = "${blocks.size} blocks   •   UP/DOWN scroll (hold = faster)"
        list.requestFocus()
    }

    /** Draws the document onto A4 pages and saves a PDF next to the original. */
    private fun savePdf() {
        val dir = file.parentFile ?: return
        if (!Fs.canWrite(this, dir)) { Util.toast(this, "Cannot write to this folder"); return }
        Util.toast(this, "Creating PDF…")
        val scale = 0.5f                                              // device pixels → PDF points
        val pageW = (595 / scale).toInt(); val pageH = (842 / scale).toInt()
        val margin = 90; val contentW = pageW - 2 * margin; val contentH = pageH - 2 * margin
        val pdf = PdfDocument()
        var page: PdfDocument.Page? = null; var canvas: Canvas? = null; var y = 0; var n = 0
        fun newPage() {
            page?.let { pdf.finishPage(it) }
            n++
            page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, n).create())
            canvas = page!!.canvas; canvas!!.scale(scale, scale); canvas!!.drawColor(Color.WHITE); y = margin
        }
        newPage()
        for (b in docBlocks) {
            if (b === PageBreak) { newPage(); continue }
            val v = BlockRender.view(this, b)
            v.measure(View.MeasureSpec.makeMeasureSpec(contentW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = v.measuredHeight
            v.layout(0, 0, contentW, h)
            if (h <= contentH) {
                if (y + h > pageH - margin) newPage()
                canvas!!.save(); canvas!!.translate(margin.toFloat(), y.toFloat()); v.draw(canvas!!); canvas!!.restore(); y += h
            } else {                                                  // taller than a page (big table/picture): slice it
                var off = 0
                while (off < h) {
                    if (y > margin) newPage()
                    canvas!!.save(); canvas!!.clipRect(margin.toFloat(), margin.toFloat(), (margin + contentW).toFloat(), (margin + contentH).toFloat())
                    canvas!!.translate(margin.toFloat(), (margin - off).toFloat()); v.draw(canvas!!); canvas!!.restore()
                    off += contentH; y = pageH
                }
            }
        }
        page?.let { pdf.finishPage(it) }
        val out = Ops.uniqueName(dir, file.nameWithoutExtension + ".pdf", false)
        try {
            Fs.openOut(applicationContext, out).use { pdf.writeTo(it) }
            android.media.MediaScannerConnection.scanFile(this, arrayOf(out.path), null, null)
            AlertDialog.Builder(this, R.style.DialogTheme).setTitle("PDF saved").setMessage("${out.name}\n$n page(s)").setPositiveButton("OK", null).showTv()
        } catch (e: Throwable) { Util.toast(this, "Could not save the PDF: ${Ops.explain(e)}") }
        finally { pdf.close() }
    }

    // ---------- Excel ----------

    private fun showSheets(sheets: List<SheetData>) {
        val cellInfo = TextView(this).apply { textSize = 13f; setTextColor(getColor(R.color.text)); setPadding(dp(8), dp(4), dp(8), dp(4)); maxLines = 2 }
        val grid = SheetView(this)
        grid.onCell = { cellInfo.text = it }
        var cur = 0
        fun open(i: Int) {
            cur = i; grid.load(sheets[i])
            scr.hint.text = "Sheet ${i + 1} of ${sheets.size}: ${sheets[i].name}   •   ${sheets[i].rows.size} rows × ${sheets[i].cols} columns" + if (sheets[i].truncated) "   (first 5000 rows shown)" else ""
        }
        if (sheets.size > 1) scr.bar.addView(Ui.button(this, "Choose sheet") {
            AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Sheets").setItems(sheets.map { it.name }.toTypedArray()) { _, i -> open(i); grid.requestFocus() }.showTv()
        }, 0)
        scr.root.addView(cellInfo)
        scr.root.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        open(0); grid.requestFocus()
    }

    // ---------- PowerPoint ----------

    private fun showSlides(slides: List<SlideData>) {
        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE); setPadding(dp(40), dp(28), dp(40), dp(28)) }
        val scroll = SlideScroll(this).apply { setBackgroundColor(0xFF3A3F47.toInt()); addView(holder) }
        var idx = 0
        fun show(i: Int) {
            idx = i.coerceIn(0, slides.size - 1)
            holder.removeAllViews()
            val s = slides[idx]
            if (s.blocks.isEmpty()) holder.addView(TextView(this).apply { text = "(This slide has no text or pictures)"; setTextColor(Color.GRAY); textSize = 16f })
            for (b in s.blocks) holder.addView(BlockRender.view(this, b, 1.3f))
            scr.hint.text = "Slide ${idx + 1} of ${slides.size}   •   LEFT/RIGHT change slide, UP/DOWN scroll   •   text and pictures only (not the exact layout)"
            scroll.scrollTo(0, 0)
        }
        scroll.onStep = { show(idx + it) }
        scr.bar.addView(Ui.button(this, "◀ Previous") { show(idx - 1) }, 0)
        scr.bar.addView(Ui.button(this, "Next ▶") { show(idx + 1) }, 1)
        scr.root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        show(0); scroll.requestFocus()
    }
}
