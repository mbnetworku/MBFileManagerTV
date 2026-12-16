package com.mbclone.tvfm

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/** One line in a simple list screen (Trash, Duplicates, Apps). */
data class Row(
    val title: String,
    val sub: String = "",
    val meta: String = "",
    val icon: Drawable? = null,
    val header: Boolean = false,     // a section title: not selectable
    val checked: Boolean = false,    // shows a tick mark when true
    val tag: Any? = null
)

/** Shared building blocks so every extra screen looks the same as the main one. */
object Ui {
    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun button(ctx: Context, text: String, onClick: () -> Unit): TextView = TextView(ctx).apply {
        this.text = text; minHeight = dp(ctx, 46); textSize = 14f; setTextColor(ctx.getColor(R.color.text)); gravity = Gravity.CENTER; maxLines = 1
        setPadding(dp(ctx, 12), dp(ctx, 7), dp(ctx, 12), dp(ctx, 7))
        background = ctx.getDrawable(R.drawable.bg_button)
        isFocusable = true; isClickable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(ctx, 6) }
    }

    /** Page skeleton: a title, a hint line, a row of buttons, then a list that fills the rest. */
    class Screen(val root: LinearLayout, val title: TextView, val hint: TextView, val bar: LinearLayout, val list: ListView)

    fun screen(ctx: Context, titleText: String): Screen {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ctx.getColor(R.color.bg))
            setPadding(dp(ctx, 24), dp(ctx, 14), dp(ctx, 24), dp(ctx, 10))
        }
        val title = TextView(ctx).apply { text = titleText; textSize = 24f; typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(ctx.getColor(R.color.text)) }
        val hint = TextView(ctx).apply { textSize = 12f; setTextColor(ctx.getColor(R.color.text_dim)); setPadding(0, 0, 0, dp(ctx, 4)) }
        val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(ctx, 4), 0, dp(ctx, 8)) }
        val list = ListView(ctx).apply {
            divider = null; dividerHeight = dp(ctx, 3)
            selector = ctx.getDrawable(R.drawable.bg_focusable)
            isFocusable = true
            setDrawSelectorOnTop(false)
        }
        root.addView(title); root.addView(hint)
        // Many buttons: let the row scroll sideways on narrow screens (phones).
        root.addView(android.widget.HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(bar) })
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        return Screen(root, title, hint, bar, list)
    }

    fun tick(ctx: Context): String = "✓ "
}

/** Draws [Row]s in a ListView. */
class RowAdapter(private val ctx: Context) : BaseAdapter() {
    var rows: List<Row> = emptyList()
        set(v) { field = v; notifyDataSetChanged() }

    override fun getCount() = rows.size
    override fun getItem(p: Int) = rows[p]
    override fun getItemId(p: Int) = p.toLong()
    override fun isEnabled(p: Int) = !rows[p].header
    override fun areAllItemsEnabled() = false

    override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
        val r = rows[p]
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, if (r.header) 10 else 6), Ui.dp(ctx, 12), Ui.dp(ctx, 6))
        }
        if (r.header) {
            row.addView(TextView(ctx).apply { text = r.title; textSize = 12f; setTextColor(ctx.getColor(R.color.accent)) })
            return row
        }
        if (r.icon != null) {
            row.addView(ImageView(ctx).apply { setImageDrawable(r.icon) },
                LinearLayout.LayoutParams(Ui.dp(ctx, 34), Ui.dp(ctx, 34)).apply { rightMargin = Ui.dp(ctx, 12) })
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(ctx).apply {
            text = (if (r.checked) Ui.tick(ctx) else "") + r.title
            textSize = 15f; maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextColor(if (r.checked) ctx.getColor(R.color.accent) else ctx.getColor(R.color.text))
        })
        if (r.sub.isNotEmpty()) col.addView(TextView(ctx).apply {
            text = r.sub; textSize = 11f; maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextColor(ctx.getColor(R.color.text_dim))
        })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        if (r.meta.isNotEmpty()) row.addView(TextView(ctx).apply {
            text = r.meta; textSize = 11f; gravity = Gravity.END; setTextColor(ctx.getColor(R.color.text_dim))
        }, LinearLayout.LayoutParams(Ui.dp(ctx, 120), -2))
        return row
    }
}

/** A toolbar button with an icon above a short label (Copy, Cut, Paste...). */
class RailButton(ctx: Context, icon: Int, label: String, compact: Boolean) : LinearLayout(ctx) {
    private val img = android.widget.ImageView(ctx)
    private val txt = TextView(ctx)

    var text: CharSequence
        get() = txt.text
        set(v) { txt.text = v }

    fun setIcon(res: Int) = img.setImageResource(res)

    init {
        orientation = VERTICAL; gravity = Gravity.CENTER
        val d = ctx.resources.displayMetrics.density
        setPadding((3 * d).toInt(), (4 * d).toInt(), (3 * d).toInt(), (4 * d).toInt())
        background = ctx.getDrawable(R.drawable.bg_button)
        isFocusable = true; isClickable = true
        img.setImageResource(icon); img.setColorFilter(when (icon) {
            R.drawable.ic_delete -> ctx.getColor(R.color.danger)
            R.drawable.ic_cut -> 0xFFE08A2E.toInt()
            R.drawable.ic_paste -> 0xFF2E9A68.toInt()
            R.drawable.ic_share -> 0xFF238F92.toInt()
            else -> ctx.getColor(R.color.accent)
        })
        txt.text = label; txt.textSize = if (compact) 11f else 10f; txt.setTextColor(ctx.getColor(R.color.text)); txt.maxLines = 1; txt.gravity = Gravity.CENTER
        addView(img, LayoutParams((22 * d).toInt(), (22 * d).toInt()))
        addView(txt, LayoutParams(-2, -2))
        layoutParams = if (compact) LayoutParams((64 * d).toInt(), -2).apply { rightMargin = (6 * d).toInt() }
                       else LayoutParams(0, -2, 1f).apply { rightMargin = (5 * d).toInt() }
    }
}

/**
 * Dialog menus (setItems / choice lists) do not show which line the TV remote is on. This swaps the plain list for
 * a column of real focusable rows (the same blue outline as everywhere else) and keeps clicks working.
 */
private fun tvSelector(list: android.widget.ListView?): Boolean {
    list ?: return false
    val ctx = list.context
    val parent = list.parent as? android.view.ViewGroup ?: return false
    val ad = list.adapter ?: return false
    val d = ctx.resources.displayMetrics.density
    // Long TV menus use two short columns, so actions fit without covering the browser.
    val twoColumns = ctx.resources.configuration.screenWidthDp >= 600 && ad.count > 6
    val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding((6 * d).toInt(), (2 * d).toInt(), (6 * d).toInt(), (2 * d).toInt()) }
    val focusRows = ArrayList<TextView>()
    var pair: LinearLayout? = null
    for (i in 0 until ad.count) {
        val src = ad.getView(i, null, list)
        val label = (src.findViewById<TextView>(android.R.id.text1)?.text ?: (src as? TextView)?.text ?: "").toString()
        val checked = try { list.isItemChecked(i) } catch (_: Throwable) { false }
        val item = TextView(ctx).apply {
            text = (if (checked) "●  " else "") + label
            textSize = if (twoColumns) 12f else 14f; setTextColor(ctx.getColor(R.color.text))
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(((if (twoColumns) 8 else 12) * d).toInt(), 0, (8 * d).toInt(), 0)
            background = ctx.getDrawable(R.drawable.bg_menu_row)
            isFocusable = true; isClickable = true
            setOnClickListener { list.performItemClick(this, i, ad.getItemId(i)) }
        }
        focusRows.add(item)
        val height = ((if (twoColumns) 30 else 40) * d).toInt()
        if (twoColumns) {
            if (i % 2 == 0) {
                pair = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                box.addView(pair, LinearLayout.LayoutParams(-1, height + (2 * d).toInt()))
            }
            pair?.addView(item, LinearLayout.LayoutParams(0, height, 1f).apply { setMargins((1 * d).toInt(), (1 * d).toInt(), (1 * d).toInt(), (1 * d).toInt()) })
        } else box.addView(item, LinearLayout.LayoutParams(-1, height).apply { setMargins(0, (1 * d).toInt(), 0, (1 * d).toInt()) })
    }
    if (twoColumns && ad.count % 2 == 1) pair?.addView(android.view.View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
    val at = parent.indexOfChild(list)
    val lp = list.layoutParams
    parent.removeView(list)
    parent.addView(android.widget.ScrollView(ctx).apply { addView(box) }, at, lp)
    // Start on the ticked line for choice lists, otherwise on the first line.
    val first = (0 until ad.count).firstOrNull { try { list.isItemChecked(it) } catch (_: Throwable) { false } } ?: 0
    // Reapply focus after dialog layout; some TVs move it back to the underlying file tile.
    focusRows.getOrNull(first)?.requestFocus()
    box.post { focusRows.getOrNull(first)?.requestFocus() }
    return true
}

fun android.app.AlertDialog.Builder.showTv(): android.app.AlertDialog {
    val d = create(); d.show()
    if (tvSelector(d.listView)) compactMenu(d.window, d.context)
    return d
}

fun androidx.appcompat.app.AlertDialog.Builder.showTv(): androidx.appcompat.app.AlertDialog {
    val d = create(); d.show()
    if (tvSelector(d.listView)) compactMenu(d.window, d.context)
    return d
}

private fun compactMenu(window: android.view.Window?, ctx: Context) {
    // A percentage of the screen keeps the same menu usable on phones and TVs.
    val screen = ctx.resources.displayMetrics.widthPixels
    val width = minOf((340 * ctx.resources.displayMetrics.density).toInt(), (screen * 0.88f).toInt())
    window?.setLayout(width, android.view.WindowManager.LayoutParams.WRAP_CONTENT)
}
