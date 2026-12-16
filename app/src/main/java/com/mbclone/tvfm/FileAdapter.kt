package com.mbclone.tvfm

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.io.File

/** One line in the list: a file or folder (plus an optional extra line used by search results). */
data class Entry(val file: File, val isDir: Boolean, val size: Long, val mtime: Long, val sub: String? = null)

/**
 * Draws the files either as tiles (grid, like a phone gallery) or as rounded rows (list).
 * Folders have a tabbed silhouette (with a small mark for Downloads, Music, Movies...), every file type has its own
 * coloured icon, and pictures/videos/apps show a real preview. Items are focusable for the TV remote.
 */
class FileAdapter(
    private val ctx: Context,
    private val onClick: (Entry) -> Unit,
    private val onLong: (Entry) -> Unit,
    private val onFocused: (Int) -> Unit,
    private val onNavigateSide: () -> Boolean = { false }
) : RecyclerView.Adapter<FileAdapter.VH>() {

    var items: List<Entry> = emptyList()
    var selected: Set<String> = emptySet()
    var grid = true

    private val compact = ctx.resources.configuration.screenWidthDp < 760
    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    class VH(val root: ViewGroup, val icon: ImageView, val label: TextView, val thumb: ImageView, val badge: ImageView,
             val name: TextView, val sub: TextView, val meta: TextView, val check: ImageView) : RecyclerView.ViewHolder(root)

    override fun getItemViewType(position: Int) = if (grid) 1 else 0

    private class Parts(val box: FrameLayout, val icon: ImageView, val label: TextView, val thumb: ImageView, val badge: ImageView)

    /** The square holding the icon, a compact file type label, the preview and the folder badge. */
    private fun tile(size: Int): Parts {
        val t = FrameLayout(ctx)
        val icon = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val label = TextView(ctx).apply {
            gravity = Gravity.CENTER; setTextColor(Color.BLACK); typeface = Typeface.DEFAULT_BOLD
            // Keep type tags legible while making them visually quieter than the file icon.
            textSize = if (size >= 44) 7f else 5f; includeFontPadding = false; maxLines = 1
        }
        val thumb = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0xFF282828.toInt()) }
            clipToOutline = true; outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        val bs = dp((size * 0.38f).toInt()).coerceAtLeast(dp(11))
        val badge = ImageView(ctx).apply {
            visibility = View.GONE; setPadding(bs / 5, bs / 5, bs / 5, bs / 5)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF4A4A4A.toInt()) }
        }
        t.addView(icon, FrameLayout.LayoutParams(dp(size), dp(size)))
        t.addView(label, FrameLayout.LayoutParams(dp(size), dp(size)).apply { topMargin = dp(size / 5) })
        t.addView(thumb, FrameLayout.LayoutParams(dp(size), dp(size)))
        t.addView(badge, FrameLayout.LayoutParams(bs, bs, Gravity.END or Gravity.BOTTOM))
        return Parts(t, icon, label, thumb, badge)
    }

    override fun onCreateViewHolder(parent: ViewGroup, type: Int): VH {
        val check = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_check); setColorFilter(Color.WHITE); setPadding(dp(3), dp(3), dp(3), dp(3))
            background = ctx.getDrawable(R.drawable.bg_checkdot); visibility = View.GONE
        }
        val name = TextView(ctx).apply { setTextColor(ctx.getColor(R.color.text)); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        val sub = TextView(ctx).apply { setTextColor(ctx.getColor(R.color.text_dim)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val meta = TextView(ctx).apply { setTextColor(ctx.getColor(R.color.text_dim)); gravity = Gravity.END; maxLines = 2 }

        if (type == 1) {                                                              // ---------- grid tile ----------
            val p = tile(if (compact) 40 else 34)
            val cell = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(9), dp(8), dp(9), dp(8))
                background = ctx.getDrawable(R.drawable.bg_card); isFocusable = true; isClickable = true
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
            }
            name.textSize = if (compact) 13f else 12f; name.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); name.setPadding(0, dp(4), 0, 0)
            sub.textSize = 10f
            // A touch shortcut opens the same actions as holding OK on the remote.
            val top = FrameLayout(ctx)
            top.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_more)
                setColorFilter(ctx.getColor(R.color.text_dim))
                setPadding(dp(8), dp(7), dp(5), dp(8))
                contentDescription = "File actions"
                setOnClickListener { cell.performLongClick() }
                isFocusable = false
            }, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.END))
            top.addView(p.box, FrameLayout.LayoutParams(-2, -2, Gravity.START))
            top.addView(check, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.END or Gravity.TOP))
            cell.addView(top, LinearLayout.LayoutParams(-1, -2)); cell.addView(name, LinearLayout.LayoutParams(-1, -2)); cell.addView(sub, LinearLayout.LayoutParams(-1, -2))
            return VH(cell, p.icon, p.label, p.thumb, p.badge, name, sub, meta, check)
        }
        // ---------- list row ----------
        val p = tile(if (compact) 36 else 27)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(if (compact) 9 else 4), dp(14), dp(if (compact) 9 else 4))
            background = ctx.getDrawable(R.drawable.bg_card); isFocusable = true; isClickable = true
            layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(0, dp(2), 0, dp(2)) }
        }
        name.textSize = 13f; sub.textSize = 10f; meta.textSize = 10f
        row.elevation = dp(1).toFloat()
        row.addView(p.box, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(10) })
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(name); col.addView(sub)
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(meta, LinearLayout.LayoutParams(dp(if (compact) 84 else 130), -2).apply { leftMargin = dp(10) })
        row.addView(check, LinearLayout.LayoutParams(dp(20), dp(20)).apply { leftMargin = dp(10) })
        return VH(row, p.icon, p.label, p.thumb, p.badge, name, sub, meta, check)
    }

    override fun getItemCount() = items.size

    /** A small mark on a folder tile for the well-known folders. */
    private fun badgeFor(name: String): Pair<Int, Int>? = when (name.lowercase()) {
        "download", "downloads" -> R.drawable.ic_download to 0xFFE8E8E8.toInt()
        "documents", "document" -> R.drawable.ic_doc to 0xFFE8E8E8.toInt()
        "movies", "video", "videos" -> R.drawable.ic_movie to 0xFFE8E8E8.toInt()
        "music", "audiobooks", "podcasts", "ringtones", "notifications", "alarms" -> R.drawable.ic_music to 0xFFE8E8E8.toInt()
        "pictures", "screenshots" -> R.drawable.ic_image to 0xFFE8E8E8.toInt()
        "dcim", "camera" -> R.drawable.ic_camera to 0xFFE8E8E8.toInt()
        "android" -> R.drawable.ic_apps to 0xFFE8E8E8.toInt()
        else -> null
    }

    override fun onBindViewHolder(h: VH, pos: Int) {
        val e = items[pos]
        val style = FileIcons.of(e.file, e.isDir)
        h.name.text = e.file.name
        val rel = DateUtils.getRelativeTimeSpanString(e.mtime, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
        h.sub.text = e.sub ?: if (grid) "$rel  ${if (e.isDir) "" else Util.size(e.size)}".trim() else if (e.isDir) "Folder" else Util.ext(e.file.name).uppercase().ifEmpty { "File" }
        h.meta.text = (if (e.isDir) "" else Util.size(e.size) + "\n") + Util.date(e.mtime)
        val sel = selected.contains(e.file.path)
        h.root.isSelected = sel
        if (grid) (h.check.parent as FrameLayout).getChildAt(0).visibility = if (sel) View.INVISIBLE else View.VISIBLE
        h.check.visibility = if (sel) View.VISIBLE else View.GONE

        // Clear the tint left by a recycled file tile before drawing the two-tone folder.
        if (e.isDir) {
            h.icon.setImageResource(R.drawable.ic_folder)
            h.icon.clearColorFilter()
            h.icon.setPadding(0, 0, 0, 0)
            h.icon.background = null
        } else {
            h.icon.setImageResource(style.res)
            if (style.tint != null) h.icon.setColorFilter(style.tint) else h.icon.clearColorFilter()
            h.icon.setPadding(dp(2), dp(2), dp(2), dp(2)); h.icon.background = null
        }
        val b = if (e.isDir) badgeFor(e.file.name) else null
        if (b != null) { h.badge.setImageResource(b.first); h.badge.setColorFilter(b.second); h.badge.visibility = View.VISIBLE } else h.badge.visibility = View.GONE
        h.label.text = style.label ?: ""
        h.label.visibility = if (style.label != null) View.VISIBLE else View.GONE
        h.thumb.visibility = View.GONE; h.thumb.tag = null
        val kind = Util.kindOf(e.file, e.isDir)
        if (kind == Kind.IMAGE || kind == Kind.VIDEO || kind == Kind.APK) Thumbs.load(ctx, e.file, kind, h.thumb, dp(120))

        h.root.setOnClickListener { onClick(e) }
        h.root.setOnLongClickListener { onLong(e); true }
        h.root.setOnKeyListener { _, code, ev ->
            ev.action == android.view.KeyEvent.ACTION_DOWN && code == android.view.KeyEvent.KEYCODE_DPAD_LEFT && onNavigateSide()
        }
        h.root.setOnFocusChangeListener { _, has -> if (has) onFocused(h.adapterPosition) }
    }
}
