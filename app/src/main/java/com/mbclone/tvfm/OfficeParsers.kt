package com.mbclone.tvfm

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Xml
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

// ---------------------------------------------------------------------------------------
// What a document looks like once read (shared by Word, OpenDocument text and PowerPoint)
// ---------------------------------------------------------------------------------------

class Run(val text: String, val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false,
          val sizeSp: Float? = null, val color: Int? = null)

sealed class Block
class Para(val runs: List<Run>, val heading: Int = 0, val align: Int = 0, val bullet: String? = null, val indent: Int = 0) : Block()
class Tbl(val rows: List<List<List<Block>>>) : Block()
class Img(val bmp: Bitmap) : Block()
object PageBreak : Block()

class SheetData(val name: String, val rows: List<Array<String>>, val cols: Int, val truncated: Boolean)
class SlideData(val blocks: List<Block>)

/** Thrown for files this viewer cannot read (old binary .doc/.xls/.ppt, password-protected, damaged). */
class OfficeUnsupported(msg: String) : IOException(msg)

object Office {
    fun kindOf(name: String): String? = when (Util.ext(name)) {
        "docx", "odt" -> "doc"
        "xlsx", "ods", "csv", "tsv" -> "sheet"
        "pptx", "odp" -> "slides"
        else -> null
    }

    /** Old Word/Excel/PowerPoint files and password-protected ones start with this signature. */
    fun isLegacyOrEncrypted(f: File): Boolean = try {
        f.inputStream().use { val b = ByteArray(4); it.read(b); b[0] == 0xD0.toByte() && b[1] == 0xCF.toByte() && b[2] == 0x11.toByte() && b[3] == 0xE0.toByte() }
    } catch (_: Throwable) { false }

    // ----- small XML helpers -----

    class Pkg(f: File) : AutoCloseable {
        val zip = try { ZipFile(f) } catch (e: Throwable) { throw OfficeUnsupported("This file is damaged or is not a real Office file.") }
        fun bytes(name: String): ByteArray? {
            val e = zip.getEntry(name) ?: return null
            if (e.size > 80L * 1024 * 1024) throw OfficeUnsupported("A part of this file is too big to open here.")
            return zip.getInputStream(e).use { it.readBytes() }
        }
        override fun close() { try { zip.close() } catch (_: Throwable) { } }
    }

    fun dom(b: ByteArray): Element {
        val f = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return f.newDocumentBuilder().parse(ByteArrayInputStream(b)).documentElement
    }

    fun Element.kids(): List<Element> {
        val out = ArrayList<Element>(); var n: Node? = firstChild
        while (n != null) { if (n.nodeType == Node.ELEMENT_NODE) out.add(n as Element); n = n.nextSibling }
        return out
    }
    fun Element.name(): String = localName ?: nodeName.substringAfter(':')
    fun Element.kid(local: String): Element? = kids().firstOrNull { it.name() == local }
    fun Element.attr(local: String): String? {
        val m = attributes
        for (i in 0 until m.length) { val a = m.item(i); if ((a.localName ?: a.nodeName.substringAfter(':')) == local) return a.nodeValue }
        return null
    }
    fun Element.descendants(local: String, out: MutableList<Element> = ArrayList()): List<Element> {
        for (k in kids()) { if (k.name() == local) out.add(k); k.descendants(local, out) }
        return out
    }

    private fun image(pkg: Pkg, path: String): Block? {
      return try {
        val b = pkg.bytes(path) ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        var s = 1
        while (o.outWidth / (s * 2) >= 1400) s *= 2
        BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s })?.let { Img(it) }
      } catch (_: Throwable) { null }
    }

    /** Reads "Id -> Target" pairs of a relationships file; targets are turned into full paths inside the zip. */
    private fun rels(pkg: Pkg, relsPath: String, baseDir: String): Map<String, String> {
        val b = pkg.bytes(relsPath) ?: return emptyMap()
        val out = HashMap<String, String>()
        for (r in dom(b).kids()) {
            val id = r.attr("Id") ?: continue; var t = r.attr("Target") ?: continue
            t = if (t.startsWith("/")) t.substring(1) else normalise("$baseDir/$t")
            out[id] = t
        }
        return out
    }

    private fun normalise(p: String): String {
        val parts = ArrayList<String>()
        for (s in p.split('/')) { if (s == "..") { if (parts.isNotEmpty()) parts.removeAt(parts.size - 1) } else if (s != "." && s.isNotEmpty()) parts.add(s) }
        return parts.joinToString("/")
    }

    // =====================================================================================
    // Word (.docx)
    // =====================================================================================

    fun readDocx(f: File): List<Block> {
        if (isLegacyOrEncrypted(f)) throw OfficeUnsupported("This Word file is old (.doc) or password-protected.")
        Pkg(f).use { pkg ->
            val docBytes = pkg.bytes("word/document.xml") ?: throw OfficeUnsupported("Not a Word document.")
            val relMap = rels(pkg, "word/_rels/document.xml.rels", "word")
            // Style names (to spot headings) and list formats.
            val styleNames = HashMap<String, String>()
            pkg.bytes("word/styles.xml")?.let { for (s in dom(it).kids()) if (s.name() == "style") styleNames[s.attr("styleId") ?: ""] = (s.kid("name")?.attr("val") ?: "").lowercase() }
            val numFmt = HashMap<String, String>()                       // "numId:ilvl" -> numFmt
            pkg.bytes("word/numbering.xml")?.let { nb ->
                val root = dom(nb)
                val abs = HashMap<String, Map<String, String>>()
                for (a in root.kids().filter { it.name() == "abstractNum" }) {
                    val lv = HashMap<String, String>()
                    for (l in a.kids().filter { it.name() == "lvl" }) lv[l.attr("ilvl") ?: "0"] = l.kid("numFmt")?.attr("val") ?: "decimal"
                    abs[a.attr("abstractNumId") ?: ""] = lv
                }
                for (n in root.kids().filter { it.name() == "num" }) {
                    val aid = n.kid("abstractNumId")?.attr("val") ?: continue
                    abs[aid]?.forEach { (lvl, fmt) -> numFmt[(n.attr("numId") ?: "") + ":" + lvl] = fmt }
                }
            }
            val counters = HashMap<String, IntArray>()
            val out = ArrayList<Block>()
            var images = 0

            fun runsOf(el: Element, acc: MutableList<Run>, imgs: MutableList<String>, pageBreak: BooleanArray) {
                for (k in el.kids()) when (k.name()) {
                    "r" -> {
                        val pr = k.kid("rPr")
                        val bold = pr?.kid("b")?.let { it.attr("val") != "0" && it.attr("val") != "false" } ?: false
                        val ital = pr?.kid("i")?.let { it.attr("val") != "0" && it.attr("val") != "false" } ?: false
                        val und = pr?.kid("u")?.let { it.attr("val") != "none" } ?: false
                        val sz = pr?.kid("sz")?.attr("val")?.toFloatOrNull()?.div(2f)
                        val col = pr?.kid("color")?.attr("val")?.let { if (it.length == 6) try { Color.parseColor("#$it") } catch (_: Throwable) { null } else null }
                        val sb = StringBuilder()
                        for (c in k.kids()) when (c.name()) {
                            "t" -> sb.append(c.textContent)
                            "tab" -> sb.append("    ")
                            "br" -> if (c.attr("type") == "page") pageBreak[0] = true else sb.append('\n')
                            "drawing", "pict" -> {
                                for (bl in c.descendants("blip")) bl.attr("embed")?.let { imgs.add(it) }
                                for (im in c.descendants("imagedata")) im.attr("id")?.let { imgs.add(it) }
                            }
                        }
                        if (sb.isNotEmpty()) acc.add(Run(sb.toString(), bold, ital, und, sz, col))
                    }
                    "hyperlink", "smartTag", "sdt", "sdtContent", "ins", "fldSimple" -> runsOf(k, acc, imgs, pageBreak)
                }
            }

            fun para(p: Element): List<Block> {
                val res = ArrayList<Block>()
                val ppr = p.kid("pPr")
                val style = ppr?.kid("pStyle")?.attr("val") ?: ""
                val sname = styleNames[style] ?: style.lowercase()
                val heading = when {
                    sname.startsWith("heading") -> (sname.filter { it.isDigit() }.toIntOrNull() ?: 1).coerceIn(1, 6)
                    sname == "title" -> 1; sname == "subtitle" -> 3; else -> 0
                }
                val align = when (ppr?.kid("jc")?.attr("val")) { "center" -> 1; "right", "end" -> 2; else -> 0 }
                var bullet: String? = null; var indent = 0
                ppr?.kid("numPr")?.let { np ->
                    val lvl = np.kid("ilvl")?.attr("val")?.toIntOrNull() ?: 0
                    val id = np.kid("numId")?.attr("val") ?: "0"
                    if (id != "0") {
                        indent = lvl
                        val fmt = numFmt["$id:$lvl"] ?: "bullet"
                        if (fmt == "bullet" || fmt == "none") bullet = listOf("•", "◦", "▪")[lvl % 3]
                        else {
                            val c = counters.getOrPut(id) { IntArray(10) }
                            c[lvl]++; for (j in lvl + 1 until 10) c[j] = 0
                            bullet = when (fmt) { "lowerLetter" -> ('a' + (c[lvl] - 1) % 26) + ")"; "upperLetter" -> ('A' + (c[lvl] - 1) % 26) + ")"; else -> "${c[lvl]}." }
                        }
                    }
                }
                val runs = ArrayList<Run>(); val imgs = ArrayList<String>(); val pb = BooleanArray(1)
                runsOf(p, runs, imgs, pb)
                if (runs.isNotEmpty() || bullet != null) res.add(Para(runs, heading, align, bullet, indent))
                for (id in imgs) if (images < 60) relMap[id]?.let { path -> image(pkg, path)?.let { res.add(it); images++ } }
                if (pb[0]) res.add(PageBreak)
                if (runs.isEmpty() && imgs.isEmpty() && bullet == null && !pb[0]) res.add(Para(listOf(Run(" ")), 0))      // keeps blank lines
                return res
            }

            fun table(t: Element): Tbl {
                val rows = ArrayList<List<List<Block>>>()
                for (tr in t.kids().filter { it.name() == "tr" }) {
                    val cells = ArrayList<List<Block>>()
                    for (tc in tr.kids().filter { it.name() == "tc" }) {
                        val inner = ArrayList<Block>()
                        for (x in tc.kids()) when (x.name()) { "p" -> inner.addAll(para(x)); "tbl" -> inner.add(table(x)) }
                        cells.add(inner)
                    }
                    rows.add(cells)
                }
                return Tbl(rows)
            }

            val body = dom(docBytes).kid("body") ?: throw OfficeUnsupported("The document has no text.")
            for (el in body.kids()) {
                if (out.size > 6000) break
                when (el.name()) { "p" -> out.addAll(para(el)); "tbl" -> out.add(table(el)) }
            }
            return out
        }
    }

    // =====================================================================================
    // Excel (.xlsx) and CSV
    // =====================================================================================

    private fun colIndex(ref: String): Int {
        var c = 0
        for (ch in ref) { if (ch in 'A'..'Z') c = c * 26 + (ch - 'A' + 1) else if (ch in 'a'..'z') c = c * 26 + (ch - 'a' + 1) else break }
        return c - 1
    }

    private fun numberText(v: String, fmtId: Int, code: String?, percent: Boolean): String {
        val d = v.toDoubleOrNull() ?: return v
        if (isDateFmt(fmtId, code)) {
            val ms = ((d - 25569.0) * 86400000.0).toLong()
            val withTime = d != Math.floor(d)
            return SimpleDateFormat(if (withTime) "yyyy-MM-dd HH:mm" else "yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))
        }
        if (percent) return java.math.BigDecimal(d * 100).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + "%"
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return d.toLong().toString()
        return java.math.BigDecimal(d).round(java.math.MathContext(12)).stripTrailingZeros().toPlainString()
    }

    private fun isDateFmt(id: Int, code: String?): Boolean {
        if (id in 14..22 || id in 45..47) return true
        if (code == null) return false
        val c = code.lowercase().replace(Regex("\"[^\"]*\""), "").replace(Regex("\\[[^\\]]*\\]"), "")
        return c.contains('y') || c.contains('d') && c.contains('m') || c.contains("h:") || c.contains(":s")
    }

    fun readXlsx(f: File): List<SheetData> {
        if (isLegacyOrEncrypted(f)) throw OfficeUnsupported("This Excel file is old (.xls) or password-protected.")
        Pkg(f).use { pkg ->
            val wb = dom(pkg.bytes("xl/workbook.xml") ?: throw OfficeUnsupported("Not an Excel workbook."))
            val relMap = rels(pkg, "xl/_rels/workbook.xml.rels", "xl")
            // Shared strings
            val shared = ArrayList<String>()
            pkg.bytes("xl/sharedStrings.xml")?.let { sb ->
                val p = Xml.newPullParser(); p.setInput(ByteArrayInputStream(sb), null)
                var inT = false; var inPh = 0; val cur = StringBuilder(); var inSi = false
                var ev = p.eventType
                while (ev != XmlPullParser.END_DOCUMENT) {
                    when (ev) {
                        XmlPullParser.START_TAG -> when (p.name) { "si" -> { inSi = true; cur.setLength(0) }; "rPh" -> inPh++; "t" -> inT = true }
                        XmlPullParser.TEXT -> if (inT && inPh == 0 && inSi) cur.append(p.text)
                        XmlPullParser.END_TAG -> when (p.name) { "t" -> inT = false; "rPh" -> inPh--; "si" -> { shared.add(cur.toString()); inSi = false } }
                    }
                    ev = p.next()
                }
            }
            // Number formats: which cell styles mean "date" or "percent"
            val xfFmt = ArrayList<Int>(); val customFmt = HashMap<Int, String>()
            pkg.bytes("xl/styles.xml")?.let { st ->
                val root = dom(st)
                root.kid("numFmts")?.kids()?.forEach { n -> customFmt[n.attr("numFmtId")?.toIntOrNull() ?: -1] = n.attr("formatCode") ?: "" }
                root.kid("cellXfs")?.kids()?.forEach { x -> xfFmt.add(x.attr("numFmtId")?.toIntOrNull() ?: 0) }
            }
            val sheets = ArrayList<SheetData>()
            val sheetEls = wb.kid("sheets")?.kids() ?: emptyList()
            for (s in sheetEls) {
                val name = s.attr("name") ?: "Sheet"
                val path = relMap[s.attr("id") ?: ""] ?: continue
                val data = pkg.bytes(path) ?: continue
                val rows = ArrayList<Array<String>>()
                var maxCol = 0; var truncated = false
                val p = Xml.newPullParser(); p.setInput(ByteArrayInputStream(data), null)
                var row: HashMap<Int, String>? = null; var rowIdx = 0
                var cRef = ""; var cType = ""; var cStyle = 0; var inV = false; var inIs = false; var inT = false
                val vBuf = StringBuilder()
                var ev = p.eventType
                loop@ while (ev != XmlPullParser.END_DOCUMENT) {
                    when (ev) {
                        XmlPullParser.START_TAG -> when (p.name) {
                            "row" -> { row = HashMap(); rowIdx = (p.getAttributeValue(null, "r")?.toIntOrNull() ?: (rows.size + 1)) - 1 }
                            "c" -> { cRef = p.getAttributeValue(null, "r") ?: ""; cType = p.getAttributeValue(null, "t") ?: ""; cStyle = p.getAttributeValue(null, "s")?.toIntOrNull() ?: 0; vBuf.setLength(0) }
                            "v" -> { inV = true; vBuf.setLength(0) }
                            "is" -> { inIs = true; vBuf.setLength(0) }
                            "t" -> if (inIs) inT = true
                        }
                        XmlPullParser.TEXT -> if (inV || inT) vBuf.append(p.text)
                        XmlPullParser.END_TAG -> when (p.name) {
                            "v" -> inV = false
                            "t" -> inT = false
                            "is" -> inIs = false
                            "c" -> {
                                val col = colIndex(cRef)
                                if (col in 0..63 && row != null && vBuf.isNotEmpty()) {
                                    val raw = vBuf.toString()
                                    val fmtId = xfFmt.getOrElse(cStyle) { 0 }
                                    val text = when (cType) {
                                        "s" -> shared.getOrElse(raw.trim().toIntOrNull() ?: -1) { "" }
                                        "b" -> if (raw.trim() == "1") "TRUE" else "FALSE"
                                        "str", "inlineStr", "e" -> raw
                                        else -> numberText(raw.trim(), fmtId, customFmt[fmtId], fmtId == 9 || fmtId == 10)
                                    }
                                    row[col] = text; if (col + 1 > maxCol) maxCol = col + 1
                                }
                                vBuf.setLength(0)
                            }
                            "row" -> {
                                val r = row
                                if (r != null && r.isNotEmpty()) {
                                    while (rows.size < rowIdx) rows.add(emptyArray())        // keep empty rows so numbers match Excel
                                    val arr = Array(maxCol.coerceAtLeast(r.keys.max() + 1)) { r[it] ?: "" }
                                    rows.add(arr)
                                }
                                row = null
                                if (rows.size >= 5000) { truncated = true; break@loop }
                            }
                        }
                    }
                    ev = p.next()
                }
                val padded = rows.map { if (it.size < maxCol) Array(maxCol) { i -> it.getOrElse(i) { "" } } else it }
                sheets.add(SheetData(name, padded, maxCol, truncated))
            }
            if (sheets.isEmpty()) throw OfficeUnsupported("The workbook has no sheets.")
            return sheets
        }
    }

    fun readCsv(f: File): List<SheetData> {
        if (f.length() > 40L * 1024 * 1024) throw OfficeUnsupported("This text table is too big (over 40 MB).")
        val text = f.readText()
        val delim = if (Util.ext(f.name) == "tsv") '\t' else listOf(',', ';', '\t').maxByOrNull { d -> text.take(4000).count { it == d } } ?: ','
        val rows = ArrayList<Array<String>>()
        var cur = ArrayList<String>(); val sb = StringBuilder(); var q = false; var i = 0
        fun endCell() { cur.add(sb.toString()); sb.setLength(0) }
        fun endRow() { endCell(); rows.add(cur.toTypedArray()); cur = ArrayList() }
        while (i < text.length && rows.size < 5000) {
            val c = text[i]
            when {
                q && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> q = !q
                !q && c == delim -> endCell()
                !q && c == '\n' -> endRow()
                !q && c == '\r' -> {}
                else -> sb.append(c)
            }
            i++
        }
        if (sb.isNotEmpty() || cur.isNotEmpty()) endRow()
        val cols = (rows.maxOfOrNull { it.size } ?: 0).coerceAtMost(64)
        return listOf(SheetData(f.nameWithoutExtension, rows.map { r -> Array(cols) { r.getOrElse(it) { "" } } }, cols, rows.size >= 5000))
    }

    // =====================================================================================
    // PowerPoint (.pptx)
    // =====================================================================================

    fun readPptx(f: File): List<SlideData> {
        if (isLegacyOrEncrypted(f)) throw OfficeUnsupported("This PowerPoint file is old (.ppt) or password-protected.")
        Pkg(f).use { pkg ->
            val pres = dom(pkg.bytes("ppt/presentation.xml") ?: throw OfficeUnsupported("Not a PowerPoint file."))
            val relMap = rels(pkg, "ppt/_rels/presentation.xml.rels", "ppt")
            val slidePaths = pres.kid("sldIdLst")?.kids()?.mapNotNull { relMap[it.attr("id") ?: ""] } ?: emptyList()
            val slides = ArrayList<SlideData>()
            var images = 0
            for (sp in slidePaths) {
                val root = dom(pkg.bytes(sp) ?: continue)
                val dir = sp.substringBeforeLast('/')
                val srel = rels(pkg, "$dir/_rels/${sp.substringAfterLast('/')}.rels", dir)
                val blocks = ArrayList<Block>()

                fun paras(tx: Element, isTitle: Boolean, isBody: Boolean) {
                    for (p in tx.kids().filter { it.name() == "p" }) {
                        val ppr = p.kid("pPr")
                        val lvl = ppr?.attr("lvl")?.toIntOrNull() ?: 0
                        val noBullet = ppr?.kid("buNone") != null
                        val runs = ArrayList<Run>()
                        for (r in p.kids().filter { it.name() == "r" || it.name() == "fld" }) {
                            val rp = r.kid("rPr"); val t = r.kid("t")?.textContent ?: continue
                            runs.add(Run(t, rp?.attr("b") == "1", rp?.attr("i") == "1", rp?.attr("u")?.let { it != "none" } ?: false,
                                rp?.attr("sz")?.toFloatOrNull()?.div(100f), null))
                        }
                        if (p.kids().any { it.name() == "br" } && runs.isNotEmpty()) { /* line breaks inside paragraphs are rare; text stays in one run list */ }
                        if (runs.isNotEmpty()) blocks.add(Para(runs, if (isTitle) 1 else 0, 0, if (isBody && !noBullet && !isTitle) "•" else null, lvl))
                    }
                }

                fun walk(tree: Element) {
                    for (el in tree.kids()) when (el.name()) {
                        "sp" -> {
                            val ph = el.kid("nvSpPr")?.kid("nvPr")?.kid("ph")
                            val type = ph?.attr("type") ?: ""
                            val tx = el.kid("txBody") ?: continue
                            paras(tx, type == "title" || type == "ctrTitle", ph != null && type != "title" && type != "ctrTitle" && type != "subTitle" && type != "sldNum" && type != "dt" && type != "ftr")
                        }
                        "pic" -> el.descendants("blip").firstOrNull()?.attr("embed")?.let { id ->
                            if (images < 60) srel[id]?.let { path -> image(pkg, path)?.let { blocks.add(it); images++ } }
                        }
                        "grpSp" -> walk(el)
                        "graphicFrame" -> el.descendants("tbl").firstOrNull()?.let { t ->
                            val rows = t.kids().filter { it.name() == "tr" }.map { tr ->
                                tr.kids().filter { it.name() == "tc" }.map { tc ->
                                    val cb = ArrayList<Block>()
                                    tc.kid("txBody")?.kids()?.filter { it.name() == "p" }?.forEach { p ->
                                        val tx = p.descendants("t").joinToString("") { it.textContent }
                                        if (tx.isNotEmpty()) cb.add(Para(listOf(Run(tx)), 0))
                                    }
                                    cb as List<Block>
                                }
                            }
                            blocks.add(Tbl(rows))
                        }
                    }
                }
                root.kid("cSld")?.kid("spTree")?.let { walk(it) }
                slides.add(SlideData(blocks))
            }
            if (slides.isEmpty()) throw OfficeUnsupported("The presentation has no slides.")
            return slides
        }
    }

    // =====================================================================================
    // OpenDocument (.odt / .ods / .odp)
    // =====================================================================================

    private fun odfText(e: Element): String {
        val sb = StringBuilder()
        var n: Node? = e.firstChild
        while (n != null) {
            when (n.nodeType) {
                Node.TEXT_NODE -> sb.append(n.nodeValue)
                Node.ELEMENT_NODE -> { val c = n as Element
                    when (c.name()) {
                        "s" -> repeat(c.attr("c")?.toIntOrNull() ?: 1) { sb.append(' ') }
                        "tab" -> sb.append("    "); "line-break" -> sb.append('\n')
                        "note", "annotation" -> {}
                        else -> sb.append(odfText(c))
                    } }
            }
            n = n.nextSibling
        }
        return sb.toString()
    }

    private fun odfContent(f: File): Pair<Pkg, Element> {
        val pkg = Pkg(f)
        val b = pkg.bytes("content.xml") ?: run { pkg.close(); throw OfficeUnsupported("Not an OpenDocument file.") }
        return pkg to dom(b)
    }

    fun readOdt(f: File): List<Block> {
        val (pkg, root) = odfContent(f)
        pkg.use {
            val out = ArrayList<Block>()
            fun blocks(el: Element, bullet: String?) {
                for (k in el.kids()) when (k.name()) {
                    "h" -> out.add(Para(listOf(Run(odfText(k), bold = true)), (k.attr("outline-level")?.toIntOrNull() ?: 1).coerceIn(1, 6)))
                    "p" -> { val t = odfText(k); out.add(Para(listOf(Run(if (t.isEmpty()) " " else t)), 0, 0, bullet)) }
                    "list" -> for (item in k.kids()) blocks(item, "•")
                    "list-item", "list-header" -> blocks(k, bullet)
                    "table" -> {
                        val rows = k.descendants("table-row").map { tr -> tr.kids().filter { it.name() == "table-cell" }.map { tc ->
                            val inner = ArrayList<Block>(); tc.kids().filter { it.name() == "p" }.forEach { inner.add(Para(listOf(Run(odfText(it))), 0)) }; inner as List<Block> } }
                        out.add(Tbl(rows))
                    }
                    "section" -> blocks(k, bullet)
                }
            }
            root.kid("body")?.kid("text")?.let { blocks(it, null) } ?: throw OfficeUnsupported("The document has no text.")
            return out
        }
    }

    fun readOds(f: File): List<SheetData> {
        val (pkg, root) = odfContent(f)
        pkg.use {
            val sheets = ArrayList<SheetData>()
            val sp = root.kid("body")?.kid("spreadsheet") ?: throw OfficeUnsupported("The spreadsheet is empty.")
            for (t in sp.kids().filter { it.name() == "table" }) {
                val rows = ArrayList<Array<String>>(); var maxCol = 0; var truncated = false
                for (tr in t.descendants("table-row")) {
                    val repRow = (tr.attr("number-rows-repeated")?.toIntOrNull() ?: 1).coerceAtMost(50)
                    val cells = ArrayList<String>()
                    for (tc in tr.kids().filter { it.name() == "table-cell" || it.name() == "covered-table-cell" }) {
                        val rep = (tc.attr("number-columns-repeated")?.toIntOrNull() ?: 1).coerceAtMost(64)
                        val txt = odfTextCell(tc)
                        repeat(rep) { if (cells.size < 64) cells.add(txt) }
                    }
                    while (cells.isNotEmpty() && cells.last().isEmpty()) cells.removeAt(cells.size - 1)
                    repeat(if (cells.isEmpty()) 1 else repRow) { if (rows.size < 5000) rows.add(cells.toTypedArray()) else truncated = true }
                    if (cells.size > maxCol) maxCol = cells.size
                }
                while (rows.isNotEmpty() && rows.last().isEmpty()) rows.removeAt(rows.size - 1)
                sheets.add(SheetData(t.attr("name") ?: "Sheet", rows.map { r -> Array(maxCol) { r.getOrElse(it) { "" } } }, maxCol, truncated))
            }
            if (sheets.isEmpty()) throw OfficeUnsupported("The spreadsheet is empty.")
            return sheets
        }
    }

    private fun odfTextCell(tc: Element): String {
        val t = tc.kids().filter { it.name() == "p" }.joinToString("\n") { odfText(it) }
        if (t.isNotEmpty()) return t
        return tc.attr("value") ?: ""
    }

    fun readOdp(f: File): List<SlideData> {
        val (pkg, root) = odfContent(f)
        pkg.use {
            val pres = root.kid("body")?.kid("presentation") ?: throw OfficeUnsupported("The presentation is empty.")
            val slides = pres.kids().filter { it.name() == "page" }.map { pg ->
                val blocks = ArrayList<Block>()
                for (fr in pg.descendants("frame")) {
                    val isTitle = fr.attr("class") == "title"
                    for (p in fr.descendants("p")) { val t = odfText(p); if (t.isNotBlank()) blocks.add(Para(listOf(Run(t)), if (isTitle) 1 else 0, 0, if (isTitle) null else "•")) }
                }
                SlideData(blocks)
            }
            if (slides.isEmpty()) throw OfficeUnsupported("The presentation has no slides.")
            return slides
        }
    }
}
