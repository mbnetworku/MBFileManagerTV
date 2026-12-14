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
 * Folders are round blue badges (with a small mark for Downloads, Music, Movies...), every file type has its own
 * coloured icon, and pictures/videos/apps show a real preview. Items are focusable for the TV remote.
 */
class FileAdapter(
    private val ctx: Context,
    private val onClick: (Entry) -> Unit,
    private val onLong: (Entry) -> Unit,
    private val onFocused: (Int) -> Unit
) : RecyclerView.Adapter<FileAdapter.VH>() {

    var items: List<Entry> = emptyList()
    var selected: Set<String> = emptySet()
    var grid = true

    private val compact = ctx.resources.configuration.screenWidthDp < 600
    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    class VH(val root: ViewGroup, val icon: ImageView, val label: TextView, val thumb: ImageView, val badge: ImageView,
             val name: TextView, val sub: TextView, val meta: TextView, val check: ImageView) : RecyclerView.ViewHolder(root)

    override fun getItemViewType(position: Int) = if (grid) 1 else 0

    private class Parts(val box: FrameLayout, val icon: ImageView, val label: TextView, val thumb: ImageView, val badge: ImageView)

    /** The square holding the icon, the little type label (PDF, DOC...), the preview picture and the folder badge. */
    private fun tile(size: Int): Parts {
        val t = FrameLayout(ctx)
        val icon = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val label = TextView(ctx).apply {
            gravity = Gravity.CENTER; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
            textSize = if (size >= 56) 12f else 8f; maxLines = 1
        }
        val thumb = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0xFF222B38.toInt()) }
            clipToOutline = true; outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        val bs = (size * 0.34f).toInt().coerceAtLeast(dp(14))
        val badge = ImageView(ctx).apply {
            visibility = View.GONE; setPadding(bs / 5, bs / 5, bs / 5, bs / 5)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF2B3340.toInt()) }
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
            val p = tile(if (compact) 64 else 76)
            val cell = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(14), dp(12), dp(12))
                background = ctx.getDrawable(R.drawable.bg_card); isFocusable = true; isClickable = true
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
            }
            name.textSize = 13f; name.setPadding(0, dp(10), 0, 0)
            sub.textSize = 11f
            val top = FrameLayout(ctx)
            top.addView(p.box, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL))
            top.addView(check, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.END or Gravity.TOP))
            cell.addView(top, LinearLayout.LayoutParams(-1, -2)); cell.addView(name, LinearLayout.LayoutParams(-1, -2)); cell.addView(sub, LinearLayout.LayoutParams(-1, -2))
            return VH(cell, p.icon, p.label, p.thumb, p.badge, name, sub, meta, check)
        }
        // ---------- list row ----------
        val p = tile(if (compact) 42 else 38)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(if (compact) 9 else 6), dp(14), dp(if (compact) 9 else 6))
            background = ctx.getDrawable(R.drawable.bg_card); isFocusable = true; isClickable = true
            layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(0, dp(3), 0, dp(3)) }
        }
        name.textSize = 15f; sub.textSize = 11f; meta.textSize = 11f
        row.addView(p.box, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(12) })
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
        "download", "downloads" -> R.drawable.ic_download to 0xFF8FB8FF.toInt()
        "documents", "document" -> R.drawable.ic_doc to 0xFF7C9CF5.toInt()
        "movies", "video", "videos" -> R.drawable.ic_movie to 0xFFFF6B6B.toInt()
        "music", "audiobooks", "podcasts", "ringtones", "notifications", "alarms" -> R.drawable.ic_music to 0xFFFFA64D.toInt()
        "pictures", "screenshots" -> R.drawable.ic_image to 0xFF3DC9B0.toInt()
        "dcim", "camera" -> R.drawable.ic_camera to 0xFF3DC9B0.toInt()
        "android" -> R.drawable.ic_apps to 0xFF3DDC84.toInt()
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
        h.check.visibility = if (sel) View.VISIBLE else View.GONE

        // Folders: round blue badge with a white folder; files: their coloured page icon.
        if (e.isDir) {
            h.icon.setImageResource(R.drawable.ic_folder_w); h.icon.setColorFilter(Color.WHITE)
            val pad = h.icon.layoutParams.width / 4
            h.icon.setPadding(pad, pad, pad, pad)
            h.icon.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF14A6EE.toInt()) }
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
        h.root.setOnFocusChangeListener { _, has -> if (has) onFocused(h.adapterPosition) }
    }
}
