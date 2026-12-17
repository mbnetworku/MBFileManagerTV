package com.mbclone.tvfm

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

/** One line of the left panel: a section heading, a shortcut/library/tool entry, or a folder in a drive's tree. */
sealed class SideItem
class SHeader(val text: String, val key: String, val collapsible: Boolean) : SideItem()
class SLink(val label: String, val icon: Int, val tint: Int, val dir: File?, val key: String?, val action: (() -> Unit)?, var sub: String? = null) : SideItem()
class SNode(val file: File, val label: String, val depth: Int, val icon: Int, val tint: Int?, var expanded: Boolean = false, var sub: String? = null) : SideItem()

/** A named group of entries (LIBRARY, FOLDERS...). [title] null = no heading (the drives at the top). */
class Section(val title: String?, val key: String, val items: List<SideItem>, val collapsible: Boolean = true)

/** Colours and icons for the different kinds of files. */
class IconStyle(val res: Int, val tint: Int?, val label: String?)

object FileIcons {
    // Keep file types easy to spot with the familiar colors used by common document apps.
    private val red = 0xFFFF5B68.toInt(); private val blue = 0xFF4DA3FF.toInt(); private val green = 0xFF42C98A.toInt()
    private val orange = 0xFFFFA34D.toInt(); private val gray = 0xFF9BA8BB.toInt(); private val brown = 0xFFD99A62.toInt()
    private val purple = 0xFFB28AFF.toInt(); private val violet = 0xFFBE83FF.toInt(); private val teal = 0xFF42D0C4.toInt()
    private val android = 0xFF8CC96B.toInt()

    fun of(f: File, isDir: Boolean): IconStyle {
        if (isDir) return IconStyle(R.drawable.ic_folder, null, null)
        val e = Util.ext(f.name)
        return when (e) {
            "pdf" -> IconStyle(R.drawable.ic_doc, red, "PDF")
            "doc", "docx", "odt", "rtf" -> IconStyle(R.drawable.ic_doc, blue, "DOC")
            "xls", "xlsx", "ods" -> IconStyle(R.drawable.ic_doc, green, "XLS")
            "csv", "tsv" -> IconStyle(R.drawable.ic_doc, green, "CSV")
            "ppt", "pptx", "odp" -> IconStyle(R.drawable.ic_doc, orange, "PPT")
            "txt", "log", "md", "ini", "conf", "cfg", "srt" -> IconStyle(R.drawable.ic_doc, gray, "TXT")
            "json", "xml", "html", "js", "css", "sh", "m3u" -> IconStyle(R.drawable.ic_doc, gray, e.uppercase().take(4))
            "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "zst" -> IconStyle(R.drawable.ic_doc, brown, e.uppercase().take(3))
            "apk", "xapk", "apks" -> IconStyle(R.drawable.ic_doc, android, "APK")
            "apkm" -> IconStyle(R.drawable.ic_doc, android, "APKM")
            else -> when (Util.kindOf(f, false)) {
                Kind.IMAGE -> IconStyle(R.drawable.ic_image, teal, null)
                Kind.VIDEO -> IconStyle(R.drawable.ic_movie, violet, null)
                Kind.AUDIO -> IconStyle(R.drawable.ic_music, purple, null)
                else -> IconStyle(R.drawable.ic_doc, gray, e.uppercase().take(4).ifEmpty { null })
            }
        }
    }
}

/**
 * The left panel. Drives are real folder trees (RIGHT opens a folder, LEFT closes it), followed by sections
 * that can be folded away: LIBRARY (all pictures, videos, recent files...), FOLDERS and TOOLS.
 */
class SideAdapter(
    private val ctx: Context,
    private val onOpen: (File) -> Unit,
    private val afterClick: () -> Unit,
    private val showHidden: () -> Boolean,
    private val focusContent: () -> Unit
) : RecyclerView.Adapter<SideAdapter.VH>() {

    var items = ArrayList<SideItem>()
    var current: File? = null
    var currentKey: String? = null
    private var sections: List<Section> = emptyList()
    private val collapsed = HashSet<String>()
    private var rv: RecyclerView? = null
    private val ui = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()
    private var roots: List<File> = emptyList()
    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    class VH(val row: LinearLayout, val indent: View, val chev: ImageView, val icon: ImageView, val title: TextView, val sub: TextView, val fold: ImageView) : RecyclerView.ViewHolder(row)

    override fun onAttachedToRecyclerView(r: RecyclerView) { rv = r }

    fun setSections(list: List<Section>, driveRoots: List<File>) { sections = list; roots = driveRoots; flatten() }

    /** Starts the TV sidebar with secondary sections folded; users can expand them when needed. */
    fun collapseSection(key: String) {
        if (collapsed.add(key)) flatten()
    }

    private fun flatten() {
        val out = ArrayList<SideItem>()
        for (s in sections) {
            if (s.title != null) out.add(SHeader(s.title, s.key, s.collapsible))
            if (!(s.collapsible && collapsed.contains(s.key))) out.addAll(s.items)
        }
        items = out
        notifyDataSetChanged()
    }

    override fun getItemCount() = items.size
    override fun getItemViewType(p: Int) = if (items[p] is SHeader) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, type: Int): VH {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(0, dp(1), 0, dp(1)) }
        }
        val indent = View(ctx)
        val chev = ImageView(ctx).apply { setColorFilter(ctx.getColor(R.color.text_dim)) }
        val icon = ImageView(ctx)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(ctx).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setTextColor(ctx.getColor(R.color.text)) }
        val sub = TextView(ctx).apply { maxLines = 1; textSize = 11f; setTextColor(ctx.getColor(R.color.text_dim)) }
        val fold = ImageView(ctx).apply { setColorFilter(ctx.getColor(R.color.text_dim)) }
        col.addView(title); col.addView(sub)
        row.addView(indent, LinearLayout.LayoutParams(0, 1))
        row.addView(chev, LinearLayout.LayoutParams(dp(13), dp(13)))
        row.addView(icon, LinearLayout.LayoutParams(dp(17), dp(17)).apply { leftMargin = dp(2); rightMargin = dp(7) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(fold, LinearLayout.LayoutParams(dp(20), dp(20)))
        if (type == 0) {
            row.setPadding(dp(10), dp(8), dp(10), dp(3)); chev.visibility = View.GONE; icon.visibility = View.GONE
            row.isFocusable = true; row.isClickable = true; row.background = ctx.getDrawable(R.drawable.bg_side)
        } else {
            row.background = ctx.getDrawable(R.drawable.bg_side); row.setPadding(dp(8), dp(4), dp(9), dp(4)); row.isFocusable = true; row.isClickable = true
        }
        return VH(row, indent, chev, icon, title, sub, fold)
    }

    override fun onBindViewHolder(h: VH, pos: Int) {
        when (val item = items[pos]) {
            is SHeader -> {
                h.title.text = item.text; h.title.textSize = 10f; h.title.setTextColor(ctx.getColor(R.color.text_dim)); h.title.letterSpacing = 0.08f
                h.sub.visibility = View.GONE
                h.fold.visibility = if (item.collapsible) View.VISIBLE else View.GONE
                h.fold.setImageResource(R.drawable.ic_expand); h.fold.setColorFilter(ctx.getColor(R.color.text_dim))
                h.fold.rotation = if (collapsed.contains(item.key)) 0f else 180f
                h.row.isSelected = false
                h.row.setOnClickListener { if (item.collapsible) { if (!collapsed.add(item.key)) collapsed.remove(item.key); flatten(); current?.let { reveal(it) } } }
                h.row.setOnKeyListener(null)
            }
            is SLink -> {
                h.title.textSize = 12f; h.title.setTextColor(ctx.getColor(R.color.text)); h.title.letterSpacing = 0f
                h.indent.layoutParams.width = 0; h.chev.visibility = View.GONE; h.fold.visibility = View.GONE
                h.icon.visibility = View.VISIBLE; h.icon.setImageResource(item.icon); h.icon.setColorFilter(item.tint)
                h.title.text = item.label
                h.sub.text = item.sub ?: ""; h.sub.visibility = if (item.sub.isNullOrEmpty()) View.GONE else View.VISIBLE
                h.row.isSelected = (item.key != null && item.key == currentKey) || (item.dir != null && currentKey == null && item.dir == current)
                h.row.setOnClickListener { afterClick(); val d = item.dir; if (d != null) onOpen(d) else item.action?.invoke() }
                h.row.setOnKeyListener { _, code, ev ->
                    if (ev.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_DPAD_RIGHT) { focusContent(); true } else false
                }
            }
            is SNode -> {
                h.title.textSize = 12f; h.title.setTextColor(ctx.getColor(R.color.text)); h.title.letterSpacing = 0f
                h.indent.layoutParams.width = dp(12 * item.depth.coerceAtMost(5))
                h.chev.visibility = View.VISIBLE; h.chev.setColorFilter(ctx.getColor(R.color.text_dim)); h.fold.visibility = View.GONE
                h.chev.setImageResource(if (item.expanded) R.drawable.ic_expand else R.drawable.ic_chevron)
                h.icon.visibility = View.VISIBLE; h.icon.setImageResource(item.icon)
                if (item.tint == null) h.icon.clearColorFilter() else h.icon.setColorFilter(item.tint)
                h.title.text = item.label
                h.sub.text = item.sub ?: ""; h.sub.visibility = if (item.sub.isNullOrEmpty()) View.GONE else View.VISIBLE
                h.row.isSelected = currentKey == null && item.file == current
                h.chev.setOnClickListener { toggle(item) }                      // touch: the little arrow only expands/collapses
                // Opening a folder in the file pane must not also grow the sidebar tree.
                h.row.setOnClickListener { afterClick(); onOpen(item.file) }
                h.row.setOnKeyListener { _, code, ev ->
                    if (ev.action != KeyEvent.ACTION_DOWN) false
                    else when (code) {
                        KeyEvent.KEYCODE_DPAD_RIGHT -> if (!item.expanded) { toggle(item); true } else false
                        KeyEvent.KEYCODE_DPAD_LEFT -> when {
                            item.expanded -> { toggle(item); true }
                            item.depth > 0 -> { focusParent(item); true }
                            else -> false
                        }
                        else -> false
                    }
                }
            }
        }
    }

    private fun focusParent(n: SNode) {
        val i = items.indexOf(n)
        for (j in i - 1 downTo 0) { val p = items[j]; if (p is SNode && p.depth < n.depth) { rv?.scrollToPosition(j); rv?.post { rv?.findViewHolderForAdapterPosition(j)?.itemView?.requestFocus() }; return } }
    }

    private fun listDirs(f: File): List<File> {
        val hidden = showHidden()
        return (f.listFiles { x -> x.isDirectory && (hidden || !x.name.startsWith(".")) } ?: emptyArray()).sortedBy { it.name.lowercase() }
    }

    /** Opens or closes one folder of the tree. Children are read in the background so a slow USB drive never freezes the screen. */
    fun toggle(n: SNode) {
        val i = items.indexOf(n); if (i < 0) return
        if (n.expanded) {
            n.expanded = false
            var j = i + 1
            while (j < items.size && items[j].let { it is SNode && it.depth > n.depth }) items.removeAt(j)
            notifyDataSetChanged()
        } else {
            n.expanded = true
            notifyItemChanged(i)
            bg.execute {
                val kids = listDirs(n.file).map { SNode(it, it.name, n.depth + 1, R.drawable.ic_folder, null) }
                ui.post {
                    val at = items.indexOf(n)
                    if (at >= 0 && n.expanded) { items.addAll(at + 1, kids); notifyDataSetChanged() }
                }
            }
        }
    }

    /** Marks a library view (Images, Recent...) as the open one, or clears it with null. */
    fun markOpen(k: String?) { currentKey = k; notifyDataSetChanged() }

    /** Moves the remote from the file list to the current place in the sidebar. */
    fun focusCurrent(): Boolean {
        val target = current
        val at = if (currentKey != null) {
            items.indexOfFirst { it is SLink && it.key == currentKey }
        } else {
            val linked = items.indexOfFirst { it is SLink && it.dir == target }
            if (linked >= 0) linked else {
                val visible = items.filterIsInstance<SNode>().filter { node ->
                    target != null && (target.path == node.file.path || target.path.startsWith(node.file.path + File.separator))
                }.maxByOrNull { it.depth }
                items.indexOfFirst { it is SNode && visible?.file == it.file }
            }
        }
        if (at < 0) return false
        rv?.scrollToPosition(at)
        rv?.post { rv?.findViewHolderForAdapterPosition(at)?.itemView?.requestFocus() }
        return true
    }

    /** Marks the current drive or visible tree folder without unfolding every parent folder. */
    fun reveal(target: File) {
        current = target
        notifyDataSetChanged()
        val root = roots.filter { target.path == it.path || target.path.startsWith(it.path + File.separator) }
            .maxByOrNull { it.path.length }
        val visible = items.filterIsInstance<SNode>()
        val currentNode = visible.filter { node ->
            target.path == node.file.path || target.path.startsWith(node.file.path + File.separator)
        }.maxByOrNull { it.depth }
        val selectedFile = currentNode?.file ?: root
        val at = items.indexOfFirst { item ->
            (item is SNode && item.file == selectedFile) || (item is SLink && item.dir == target)
        }
        if (at >= 0 && rv?.hasFocus() != true) {
            (rv?.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager)?.scrollToPositionWithOffset(at, 0)
                ?: rv?.scrollToPosition(at)
        }
    }
}
