package com.mbclone.tvfm

import android.Manifest
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

/**
 * The one and only screen: a side list of places, a toolbar, and the file list.
 * Everything is reachable with the TV remote's arrows + OK; long-press OK (or the MENU key) opens actions.
 */
class MainActivity : AppCompatActivity() {

    // ---------- State ----------
    private lateinit var prefs: android.content.SharedPreferences
    private val ui = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()

    private var cwd: File = Environment.getExternalStorageDirectory()
    private var all: List<Entry> = emptyList()
    private var searchMode = false
    private var searchQuery = ""
    private var gen = 0                                   // bumped on each navigation, so late results are ignored
    private val selected = LinkedHashSet<String>()
    private var selectMode = false
    private var clip: List<File> = emptyList()
    private var clipCut = false
    private var lastPos = 0
    // Save the exact browser state before opening a viewer or tool, then restore it on return.
    private data class BrowserSnapshot(
        val directory: String, val scrollPosition: Int, val focusPath: String?,
        val searchMode: Boolean, val query: String, val library: Lib?, val title: String?
    )
    private var returnSnapshot: BrowserSnapshot? = null
    private var pendingSavedBrowser: BrowserSnapshot? = null
    private var resumeOwnsRestore = false
    private var started = false
    private var pendingAfterGrant: (() -> Unit)? = null
    private var opRunning = false

    // ---------- Views ----------
    private lateinit var root: LinearLayout
    private lateinit var freeText: TextView
    private lateinit var statusText: TextView
    private lateinit var emptyText: TextView
    private lateinit var list: RecyclerView
    private lateinit var adapter: FileAdapter
    private lateinit var btnHidden: TextView
    private lateinit var gate: LinearLayout                // the "please allow access" screen

    private val REQ_PERM = 11
    private val REQ_TREE = 12
    private val REQ_ALL_FILES = 13

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // =====================================================================================
    // Start-up
    // =====================================================================================

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = getSharedPreferences("main", Context.MODE_PRIVATE)
        // Preserve the open folder, cursor and clipboard when a theme change recreates this screen.
        if (b != null) {
            clip = b.getStringArrayList("clip")?.map { File(it) } ?: emptyList()
            clipCut = b.getBoolean("clipCut")
            selected.addAll(b.getStringArrayList("selected") ?: emptyList())
            selectMode = b.getBoolean("selectMode")
            pendingSavedBrowser = BrowserSnapshot(
                b.getString("dir") ?: cwd.path, b.getInt("position"), b.getString("focus"),
                b.getBoolean("search"), b.getString("query") ?: "",
                b.getString("library")?.let { name -> Lib.values().firstOrNull { it.name == name } },
                b.getString("title"))
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)   // do not sleep in the middle of browsing/copying
        buildUi()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        // Re-draw the "places" list when a USB stick / SD card is plugged in or pulled out.
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED); addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT); addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL); addDataScheme("file")
        }
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { ui.postDelayed({ volumesChanged() }, 800) }
        }, f)
    }

    override fun onResume() {
        super.onResume()
        if (hasAccess()) {
            gate.visibility = View.GONE; root.visibility = View.VISIBLE
            if (!started) {
                started = true
                val last = prefs.getString("last", null)?.let { File(it) }
                rebuildSide()
                go(if (last != null && last.isDirectory) last else Environment.getExternalStorageDirectory(), null)
                pendingSavedBrowser?.let { snapshot ->
                    pendingSavedBrowser = null
                    returnSnapshot = snapshot
                    restoreBrowser()
                }
            } else if (returnSnapshot != null && resumeOwnsRestore) {
                resumeOwnsRestore = false
                restoreBrowser()
            } else if (!searchMode && !opRunning) {
                rebuildSide(); reload(null)               // pick up changes made outside the app
            }
        } else {
            root.visibility = View.GONE; gate.visibility = View.VISIBLE
            gate.findViewWithTag<View>("grant")?.requestFocus()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("dir", cwd.path)
        outState.putInt("position", lastPos)
        outState.putString("focus", adapter.items.getOrNull(lastPos)?.file?.path)
        outState.putBoolean("search", searchMode)
        outState.putString("query", searchQuery)
        outState.putString("library", libMode?.name)
        outState.putString("title", viewTitle)
        outState.putStringArrayList("clip", ArrayList(clip.map { it.path }))
        outState.putBoolean("clipCut", clipCut)
        outState.putStringArrayList("selected", ArrayList(selected))
        outState.putBoolean("selectMode", selectMode)
        super.onSaveInstanceState(outState)
    }

    // =====================================================================================
    // Storage permission
    // =====================================================================================

    private fun hasAccess(): Boolean {
        if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) return true
        if (Build.VERSION.SDK_INT < 23) return true
        val rw = checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        return rw && Environment.getExternalStorageDirectory().list() != null
    }

    private fun askAllFiles() {
        if (Build.VERSION.SDK_INT >= 30) {
            // Try the page for this app, then the general list; some TVs have neither.
            val tries = listOf(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")),
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            )
            for (i in tries) {
                if (i.resolveActivity(packageManager) != null) {
                    try { startActivityForResult(i, REQ_ALL_FILES); return } catch (_: Throwable) { }
                }
            }
            Util.toast(this, "This TV has no 'All files access' screen. Using the basic storage permission instead.")
        }
        askBasic()
    }

    private fun askBasic() {
        requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_PERM)
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        if (code == REQ_PERM && !hasAccess()) {
            Util.toast(this, "Storage permission was not granted. The app cannot show files without it.")
        }
    }

    // =====================================================================================
    // UI construction
    // =====================================================================================

    /** Phones and small tablets get a different layout (places in a pop-up, scrolling bars) than TVs. */
    private val compact: Boolean by lazy { resources.configuration.screenWidthDp < 760 }
    private var placesDlg: AlertDialog? = null
    private lateinit var sideList: RecyclerView
    private lateinit var sideAdapter: SideAdapter
    private lateinit var titleText: TextView
    private lateinit var crumbs: LinearLayout
    private lateinit var crumbScroll: HorizontalScrollView
    private lateinit var actionBar: LinearLayout
    private lateinit var iconView: android.widget.ImageView
    private lateinit var iconSelect: android.widget.ImageView
    private lateinit var iconPaste: View
    private lateinit var usage: ProgressBar
    private val filters = linkedMapOf<Lib, TextView>()
    private var gridMode = true
    private var firstFocus = true
    private var libMode: Lib? = null
    private var viewTitle: String? = null
    private val libLinks = HashMap<Lib, SLink>()
    private var trashLink: SLink? = null

    private fun button(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text; textSize = if (compact) 14f else 12f; setTextColor(getColor(R.color.text)); gravity = Gravity.CENTER; maxLines = 1
        if (compact) setPadding(dp(14), dp(10), dp(14), dp(10)) else setPadding(dp(8), dp(7), dp(8), dp(7))
        background = getDrawable(R.drawable.bg_button)
        isFocusable = true; isClickable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) }
    }

    /** A round icon button for the top bar. */
    private fun iconBtn(res: Int, onClick: () -> Unit): android.widget.ImageView = android.widget.ImageView(this).apply {
        setImageResource(res); setColorFilter(when (res) {
            R.drawable.ic_add -> getColor(R.color.accent)
            R.drawable.ic_search -> 0xFF5CC8FF.toInt()
            R.drawable.ic_sort -> 0xFFB28AFF.toInt()
            R.drawable.ic_more -> 0xFFFFB45C.toInt()
            R.drawable.ic_paste -> 0xFF42C98A.toInt()
            R.drawable.ic_checkbox -> 0xFF42D0C4.toInt()
            else -> getColor(R.color.text)
        })
        contentDescription = when (res) {
            R.drawable.ic_menu -> "Places"
            R.drawable.ic_back -> "Back"
            R.drawable.ic_paste -> "Paste here"
            R.drawable.ic_checkbox -> "Select files"
            R.drawable.ic_search -> "Search"
            R.drawable.ic_add -> "Create"
            R.drawable.ic_sort -> "Sort"
            R.drawable.ic_settings -> "Appearance"
            R.drawable.ic_more -> "More actions"
            else -> "Change view"
        }
        if (Build.VERSION.SDK_INT >= 26) tooltipText = contentDescription
        val p = dp(if (compact) 10 else 6); setPadding(p, p, p, p)
        background = getDrawable(if (compact) R.drawable.bg_icon else R.drawable.bg_toolbar_action); isFocusable = true; isClickable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(if (compact) 44 else 30), dp(if (compact) 44 else 30)).apply { leftMargin = dp(3) }
    }

    /** TV controls show a short label so a remote user does not have to guess what an icon means. */
    private fun labeledTool(res: Int, label: String, onClick: () -> Unit): Pair<View, android.widget.ImageView> {
        val tint = when (res) {
            R.drawable.ic_add -> getColor(R.color.accent)
            R.drawable.ic_search -> 0xFF5CC8FF.toInt()
            R.drawable.ic_sort -> 0xFFB28AFF.toInt()
            R.drawable.ic_more -> 0xFFFFB45C.toInt()
            R.drawable.ic_paste -> 0xFF42C98A.toInt()
            R.drawable.ic_checkbox -> 0xFF42D0C4.toInt()
            else -> getColor(R.color.text)
        }
        val image = android.widget.ImageView(this).apply {
            setImageResource(res); setColorFilter(tint); contentDescription = label
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(5), dp(2), dp(6), dp(2)); background = getDrawable(R.drawable.bg_toolbar_action)
            isFocusable = true; isClickable = true; contentDescription = label
            layoutParams = LinearLayout.LayoutParams(-2, dp(32)).apply { leftMargin = dp(3) }
            addView(image)
            addView(TextView(this@MainActivity).apply {
                text = label; textSize = 10f; setTextColor(getColor(R.color.text)); maxLines = 1
                setPadding(dp(4), 0, 0, 0)
            })
            setOnClickListener { onClick() }
        }
        return box to image
    }

    private fun chipBtn(label: String, icon: Int, tint: Int, onClick: () -> Unit): TextView = TextView(this).apply {
        text = "  $label"; textSize = if (compact) 13f else 11f; setTextColor(getColor(R.color.text)); maxLines = 1
        if (compact) setPadding(dp(12), dp(6), dp(12), dp(6)) else setPadding(dp(8), dp(4), dp(9), dp(4)); background = getDrawable(R.drawable.bg_chip)
        val d = getDrawable(icon)!!.mutate(); d.setTint(tint); d.setBounds(0, 0, dp(15), dp(15))
        setCompoundDrawables(d, null, null, null); compoundDrawablePadding = dp(2)
        isFocusable = true; isClickable = true
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(if (compact) 8 else 6) }
        setOnClickListener { onClick() }
    }

    private fun buildUi() {
        val frame = FrameLayout(this)
        setContentView(frame)
        // Use compact rows on TV by default; keep the user's chosen layout after the first launch.
        if (!compact && !prefs.getBoolean("tvCompactDefaultApplied", false)) {
            gridMode = false
            prefs.edit().putBoolean("grid", false).putBoolean("tvCompactDefaultApplied", true).apply()
        } else gridMode = prefs.getBoolean("grid", compact)

        // ----- main screen -----
        root = LinearLayout(this).apply {
            orientation = if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.glass_backdrop)
            if (compact) setPadding(dp(8), dp(6), dp(8), dp(6)) else setPadding(dp(16), dp(10), dp(16), dp(8))        // TV: keep clear of the overscan edge
        }
        frame.addView(root, ViewGroup.LayoutParams(-1, -1))

        // Left: logo, then Drives (folder trees), Library, Folders, Tools
        sideAdapter = SideAdapter(this, { dir -> exitSearch(); selected.clear(); selectMode = false; go(dir, null) },
            { placesDlg?.dismiss() }, { prefs.getBoolean("hidden", false) }, {
                if (this::adapter.isInitialized && adapter.items.isNotEmpty()) focusRow(lastPos.coerceIn(0, adapter.items.lastIndex), 0, true)
                else if (::emptyText.isInitialized) emptyText.requestFocus()
            })
        sideList = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity); adapter = sideAdapter; itemAnimator = null
            clipToPadding = false; setPadding(dp(2), dp(4), dp(2), dp(4))
            setOnKeyListener { _, code, ev ->
                if (!compact && ev.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (this@MainActivity.adapter.items.isNotEmpty()) focusRow(lastPos.coerceIn(0, this@MainActivity.adapter.items.lastIndex), 0, true)
                    else emptyText.requestFocus()
                    true
                } else false
            }
        }
        if (!compact) {
            val sideCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(5), dp(6), dp(5), dp(4))
                setBackgroundResource(R.drawable.glass_panel)
            }
            val logo = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(5), 0, 0, dp(5)) }
            // Show the blue, cyan and amber brand mark without tinting it into a single color.
            logo.addView(android.widget.ImageView(this).apply { setImageResource(R.drawable.ic_folder_w) }, LinearLayout.LayoutParams(dp(25), dp(25)))
            logo.addView(TextView(this).apply { text = "MB Files"; textSize = 16f; setTextColor(getColor(R.color.text)); typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD); setPadding(dp(8), 0, 0, 0) })
            sideCol.addView(logo); sideCol.addView(sideList, LinearLayout.LayoutParams(-1, 0, 1f))
            root.addView(sideCol, LinearLayout.LayoutParams(dp(150), -1).apply { rightMargin = dp(8) })
            sideCol.elevation = dp(2).toFloat()
        }

        // Right: top bar, path, filter chips, files, selection bar, status
        val main = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (compact) root.addView(main, LinearLayout.LayoutParams(-1, -1)) else root.addView(main, LinearLayout.LayoutParams(0, -1, 1f))

        titleText = TextView(this).apply {
            textSize = if (compact) 20f else 19f; typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(getColor(R.color.text)); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(8), 0, dp(8), 0)
        }
        val viewAction = if (compact) iconBtn(R.drawable.ic_view_grid) { toggleView() }.let { it to it }
            else labeledTool(R.drawable.ic_view_grid, "View") { toggleView() }
        iconView = viewAction.second
        val selectAction = if (compact) iconBtn(R.drawable.ic_checkbox) { toggleSelectMode() }.let { it to it }
            else labeledTool(R.drawable.ic_checkbox, "Select") { toggleSelectMode() }
        iconSelect = selectAction.second
        val pasteAction = if (compact) iconBtn(R.drawable.ic_paste) { paste() }.let { it to it }
            else labeledTool(R.drawable.ic_paste, "Paste") { paste() }
        iconPaste = pasteAction.first
        iconPaste.visibility = View.GONE
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // Keep the name readable even at 320dp. Narrow screens have a separate tool strip.
        if (compact) top.addView(iconBtn(R.drawable.ic_menu) { showPlaces() })
        else top.addView(iconBtn(R.drawable.ic_back) { goBack() })
        top.addView(titleText, LinearLayout.LayoutParams(0, -2, 1f))
        val tools = if (compact) LinearLayout(this) else top
        if (compact) tools.addView(iconBtn(R.drawable.ic_back) { goBack() })
        tools.addView(iconPaste)
        tools.addView(selectAction.first)
        if (compact) top.addView(iconBtn(R.drawable.ic_search) { searchDialog() })
        else top.addView(labeledTool(R.drawable.ic_search, "Search") { searchDialog() }.first)
        if (compact) tools.addView(iconBtn(R.drawable.ic_add) { addMenu() }.apply { setColorFilter(getColor(R.color.accent)) })
        else tools.addView(labeledTool(R.drawable.ic_add, "New") { addMenu() }.first)
        tools.addView(viewAction.first)
        if (compact) tools.addView(iconBtn(R.drawable.ic_sort) { sortDialog() })
        else tools.addView(labeledTool(R.drawable.ic_sort, "Sort") { sortDialog() }.first)
        // Keep appearance one click away on TV and in the phone's scrolling tool strip.
        if (compact) tools.addView(iconBtn(R.drawable.ic_settings) { appearanceDialog() })
        else tools.addView(labeledTool(R.drawable.ic_settings, "Theme") { appearanceDialog() }.first)
        if (compact) top.addView(iconBtn(R.drawable.ic_more) { moreMenu() })
        else top.addView(labeledTool(R.drawable.ic_more, "More") { moreMenu() }.first)
        top.setBackgroundResource(R.drawable.glass_panel)
        top.setPadding(dp(5), dp(2), dp(5), dp(2))
        main.addView(top)

        crumbs = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        crumbScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(crumbs) }
        main.addView(crumbScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2); bottomMargin = dp(2) })
        if (compact) main.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(tools)
        })

        // Highlight the current library and let a second press return to the folder.
        val chipsRow = LinearLayout(this).apply { setPadding(0, dp(6), 0, dp(10)) }
        fun filter(lib: Lib, icon: Int, tint: Long) {
            val tab = chipBtn(lib.title, icon, tint.toInt()) {
                if (libMode == lib) { exitSearch(); reload(null) } else openLibrary(lib)
            }
            tab.gravity = Gravity.CENTER_VERTICAL
            tab.minHeight = dp(if (compact) 42 else 32)
            filters[lib] = tab
            chipsRow.addView(tab)
        }
        filter(Lib.IMAGES, R.drawable.ic_image, 0xFF42D0C4)
        filter(Lib.AUDIO, R.drawable.ic_music, 0xFFB28AFF)
        filter(Lib.VIDEO, R.drawable.ic_movie, 0xFFBE83FF)
        filter(Lib.DOCS, R.drawable.ic_doc, 0xFF4DA3FF)
        filter(Lib.LARGE, R.drawable.ic_tag, 0xFFFFA34D)
        filter(Lib.WEEK, R.drawable.ic_history, 0xFF5CC8FF)
        // On TV the library destinations already live in the navigation tree; omit duplicate chips.
        if (compact) main.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipsRow) })

        val listFrame = FrameLayout(this)
        adapter = FileAdapter(this, ::onEntryClick, ::showActions, { lastPos = it }, { sideAdapter.focusCurrent() })
        list = RecyclerView(this).apply {
            itemAnimator = null; clipToPadding = false
            setOnKeyListener { _, code, ev ->
                if (!compact && ev.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_DPAD_LEFT) sideAdapter.focusCurrent() else false
            }
        }
        applyViewMode()
        emptyText = TextView(this).apply {
            textSize = 15f; setTextColor(getColor(R.color.text_dim)); gravity = Gravity.CENTER
            visibility = View.GONE; setPadding(dp(30), dp(30), dp(30), dp(30))
            isFocusable = !compact
            setOnFocusChangeListener { _, focused -> setTextColor(getColor(if (focused) R.color.accent else R.color.text_dim)) }
            setOnKeyListener { _, code, ev ->
                if (!compact && ev.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_DPAD_LEFT) sideAdapter.focusCurrent() else false
            }
        }
        listFrame.addView(list, ViewGroup.LayoutParams(-1, -1))
        listFrame.addView(emptyText, FrameLayout.LayoutParams(-1, -1))
        main.addView(listFrame, LinearLayout.LayoutParams(-1, 0, 1f))

        // Appears when items are ticked or something is waiting to be pasted.
        actionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setBackgroundResource(R.drawable.glass_panel)
        }
        main.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(actionBar) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        statusText = TextView(this).apply { textSize = 11f; setTextColor(getColor(R.color.text_dim)); setPadding(dp(4), dp(8), 0, 0) }
        // The footer keeps available space visible while choosing a copy destination.
        val footer = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(6), dp(4), 0) }
        statusText.setPadding(0, 0, 0, 0)
        statusText.maxLines = 2
        statusText.ellipsize = android.text.TextUtils.TruncateAt.END
        footer.addView(statusText, LinearLayout.LayoutParams(0, -2, 1f))
        freeText = TextView(this).apply { textSize = 11f; setTextColor(getColor(R.color.text_dim)) }
        val storage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        storage.addView(freeText)
        usage = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.accent))
        }
        storage.addView(usage, LinearLayout.LayoutParams(-1, dp(8)))
        footer.addView(storage)
        if (compact) main.addView(footer) else main.addView(footer, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        btnHidden = button("Hidden: off") { toggleHidden() }

        // ----- "please allow access" screen -----
        gate = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(getColor(R.color.bg)); setPadding(dp(16), dp(16), dp(16), dp(16))
            visibility = View.GONE
        }
        gate.addView(TextView(this).apply {
            text = "MB Files needs access to your files"; textSize = 22f
            setTextColor(getColor(R.color.text)); gravity = Gravity.CENTER
        })
        gate.addView(TextView(this).apply {
            text = "Choose \"Allow all files\" and switch the permission on for this app, then press Back to return here.\n" +
                    "If that screen does not exist on your TV, use the basic permission instead."
            textSize = 14f; setTextColor(getColor(R.color.text_dim)); gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(18))
        })
        gate.addView(button("Allow all files") { askAllFiles() }.apply { tag = "grant"; layoutParams = LinearLayout.LayoutParams(dp(260), -2) })
        gate.addView(button("Use basic storage permission") { askBasic() }.apply {
            layoutParams = LinearLayout.LayoutParams(dp(260), -2).apply { topMargin = dp(10) }
        })
        frame.addView(gate, ViewGroup.LayoutParams(-1, -1))

        btnHidden.text = if (prefs.getBoolean("hidden", false)) "Hidden: on" else "Hidden: off"
        updateButtons()
    }

    /** Tiles (grid) or rows (list), remembered between runs. */
    private fun applyViewMode() {
        adapter.grid = gridMode
        val widthDp = resources.configuration.screenWidthDp - (if (compact) 16 else 216)
        list.layoutManager = if (gridMode) androidx.recyclerview.widget.GridLayoutManager(this, (widthDp / (if (compact) 124 else 128)).coerceAtLeast(2))
                             else LinearLayoutManager(this)
        list.adapter = adapter
        if (::iconView.isInitialized) iconView.setImageResource(if (gridMode) R.drawable.ic_view_list else R.drawable.ic_view_grid)
    }

    private fun toggleView() {
        gridMode = !gridMode
        prefs.edit().putBoolean("grid", gridMode).apply()
        applyViewMode()
        showEntries(null)
    }

    // ---------- Left panel, path bar, library views ----------

    /** Phone layout: the drives, library and folders open as a pop-up. */
    private fun showPlaces() {
        if (placesDlg?.isShowing == true) return
        (sideList.parent as? ViewGroup)?.removeView(sideList)
        val box = FrameLayout(this).apply { addView(sideList, FrameLayout.LayoutParams(-1, dp(420))) }
        placesDlg = AlertDialog.Builder(this, R.style.DialogTheme).setTitle("MB Files").setView(box)
            .setNegativeButton("Close", null).create().also { dialog ->
                dialog.setOnDismissListener {
                    (sideList.parent as? ViewGroup)?.removeView(sideList)
                    val holder = root.getChildAt(0) as? LinearLayout ?: return@setOnDismissListener
                    holder.addView(sideList, LinearLayout.LayoutParams(-1, 0, 1f))
                }
                dialog.show()
            }
    }

    private fun rebuildSide() {
        val vols = Volumes.list(this)
        val internal = Environment.getExternalStorageDirectory()
        val blue = 0xFF4DA3FF.toInt()
        val drives = vols.map {
            val free = try { Util.size(android.os.StatFs(it.root.path).availableBytes) + " free" } catch (_: Throwable) { null }
            SNode(it.root, if (!compact && !it.removable) "Internal" else it.label, 0,
                if (it.removable) R.drawable.ic_usb else R.drawable.ic_storage, blue, false, free)
        }
        libLinks.clear()
        fun lib(l: Lib, icon: Int, tint: Int): SLink = SLink(l.title, icon, tint, null, "lib:" + l.name, { openLibrary(l) }).also { libLinks[l] = it }
        trashLink = SLink("Trash", R.drawable.ic_delete, 0xFFFF6B6B.toInt(), null, null, { openChild(Intent(this, TrashActivity::class.java)) })
        val library = listOf(
            lib(Lib.RECENT, R.drawable.ic_recent, 0xFF5CC8FF.toInt()), lib(Lib.FAVORITES, R.drawable.ic_star, 0xFFFFC857.toInt()),
            lib(Lib.IMAGES, R.drawable.ic_image, 0xFF42D0C4.toInt()), lib(Lib.VIDEO, R.drawable.ic_movie, 0xFFBE83FF.toInt()),
            lib(Lib.AUDIO, R.drawable.ic_music, 0xFFB28AFF.toInt()), lib(Lib.DOCS, R.drawable.ic_doc, 0xFF4DA3FF.toInt()), trashLink!!
        )
        val folderDefs = listOf(
            Triple("Downloads", Environment.DIRECTORY_DOWNLOADS, R.drawable.ic_download), Triple("Movies", Environment.DIRECTORY_MOVIES, R.drawable.ic_movie),
            Triple("Music", Environment.DIRECTORY_MUSIC, R.drawable.ic_music), Triple("Pictures", Environment.DIRECTORY_PICTURES, R.drawable.ic_image),
            Triple("Camera", Environment.DIRECTORY_DCIM, R.drawable.ic_camera), Triple("Documents", Environment.DIRECTORY_DOCUMENTS, R.drawable.ic_doc)
        )
        val folders = folderDefs.mapNotNull { (label, d, icon) ->
            val f = Environment.getExternalStoragePublicDirectory(d)
            if (f.isDirectory) SLink(label, icon, blue, f, null, null) else null
        }
        val tools = listOf(
            SLink("Apps", R.drawable.ic_apps, 0xFF8CC96B.toInt(), null, null, { openChild(Intent(this, AppsActivity::class.java)) }),
            SLink("Network & Cloud", R.drawable.ic_cloud, 0xFF5CC8FF.toInt(), null, null, { openChild(Intent(this, com.mbclone.tvfm.remote.RemoteHomeActivity::class.java)) }),
            SLink("Duplicate finder", R.drawable.ic_dups, 0xFFFFA34D.toInt(), null, null, {
                openChild(Intent(this, DuplicatesActivity::class.java).putExtra("root", (Volumes.of(this, cwd)?.root ?: internal).path))
            })
        )
        val sections = if (compact) listOf(
            Section(null, "drives", drives, false), Section("LIBRARY", "lib", library),
            Section("FOLDERS", "folders", folders), Section("TOOLS", "tools", tools)
        ) else listOf(
            // TVs show just storage and the library; less-used destinations remain under More.
            Section(null, "drives", drives, false), Section("LIBRARY", "lib", library)
        )
        sideAdapter.setSections(sections, vols.map { it.root })
        sideAdapter.reveal(cwd)
        refreshLibCounts()
    }

    /** Fills in the "12 items" / "empty" lines under Library entries, without slowing the screen down. */
    private fun refreshLibCounts() {
        bg.execute {
            val counts = libLinks.keys.associateWith { Library.count(this, it) }
            val trash = try { Trash.list(this).size } catch (_: Throwable) { 0 }
            ui.post {
                counts.forEach { (l, n) -> libLinks[l]?.sub = Library.countText(n) }
                trashLink?.sub = Library.countText(trash)
                sideAdapter.notifyDataSetChanged()
            }
        }
    }

    /** Shows a ready-made view (all pictures, recent files...). It reuses the search results list. */
    private fun openLibrary(l: Lib) {
        gen++ // Cancel an older search or library query before replacing the displayed results.
        selected.clear(); selectMode = false
        libMode = l; viewTitle = l.title; searchMode = true; searchQuery = l.title
        sideAdapter.markOpen("lib:" + l.name)
        val myGen = ++gen
        all = emptyList(); showEntries(null)
        statusText.text = "Loading…"
        bg.execute {
            val res = Library.query(this, l)
            ui.post { if (myGen == gen) { all = res; showEntries(null) } }
        }
    }

    private fun updateTitle() {
        titleText.text = when {
            searchMode -> viewTitle ?: "Search"
            else -> {
                val vol = Volumes.of(this, cwd)
                if (vol != null && cwd.path == vol.root.path) vol.label else cwd.name.ifEmpty { "Storage" }
            }
        }
    }

    /** The path as clickable pieces: Drive › Folder › Subfolder. Pressing one jumps straight there. */
    private fun buildCrumbs(count: Int) {
        updateTitle()
        filters.forEach { (key, tab) -> tab.isSelected = libMode == key }
        crumbs.removeAllViews()
        if (searchMode) {
            crumbs.addView(chip(if (viewTitle != null) "${viewTitle}  ($count)" else "Search: \"$searchQuery\"  ($count found)", null, true)); return
        }
        val vol = Volumes.of(this, cwd)
        val root = vol?.root ?: Environment.getExternalStorageDirectory()
        val segs = ArrayList<Pair<String, File>>()
        segs.add((vol?.label ?: "Storage") to root)
        var p = root
        val rel = cwd.path.removePrefix(root.path).trim('/')
        if (rel.isNotEmpty()) for (part in rel.split('/')) { p = File(p, part); segs.add(part to p) }
        segs.forEachIndexed { i, (label, f) ->
            if (i > 0) crumbs.addView(android.widget.ImageView(this).apply {
                setImageResource(R.drawable.ic_chevron); setColorFilter(getColor(R.color.text_dim)); layoutParams = LinearLayout.LayoutParams(dp(14), dp(14))
            })
            val last = i == segs.size - 1
            crumbs.addView(chip(label, { if (f != cwd) { exitSearch(); selected.clear(); selectMode = false; go(f, null) } }, last))
        }
        crumbScroll.post { crumbScroll.scrollTo(crumbs.width, 0) }                // keep the current folder in view
    }

    private fun chip(label: String, onClick: (() -> Unit)?, last: Boolean): TextView = TextView(this).apply {
        text = label; textSize = if (compact) 13f else 12f; maxLines = 1
        setTextColor(if (last) getColor(R.color.text) else getColor(R.color.text_dim))
        setPadding(dp(8), dp(7), dp(8), dp(7)); background = getDrawable(R.drawable.bg_path); isSelected = last
        isFocusable = true; isClickable = true
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(2), 0, dp(2), 0) }
        if (last) { isFocusable = false; isClickable = false } else setOnClickListener { onClick?.invoke() }
    }

    // ---------- Selection / paste bar ----------

    private fun barButton(icon: Int, label: String, onClick: () -> Unit): RailButton =
        RailButton(this, icon, label, true).also { it.setOnClickListener { onClick() } }

    private fun updateActionBar() {
        actionBar.removeAllViews()
        val selecting = selected.isNotEmpty() || selectMode
        fun note(t: String) = actionBar.addView(TextView(this).apply {
            text = t; textSize = 13f; setTextColor(getColor(R.color.text)); setPadding(dp(8), 0, dp(14), 0)
        })
        if (selecting) {
            note("${selected.size} selected")
            actionBar.addView(barButton(R.drawable.ic_copy, "Copy") { withTargets { setClip(it, false) } })
            actionBar.addView(barButton(R.drawable.ic_cut, "Cut") { withTargets { setClip(it, true) } })
            actionBar.addView(barButton(R.drawable.ic_delete, "Delete") { withTargets { confirmDelete(it) } })
            actionBar.addView(barButton(R.drawable.ic_edit, "Rename") { withTargets { if (it.size == 1) renameDialog(it[0]) else Util.toast(this, "Rename works on one item at a time") } })
            actionBar.addView(barButton(R.drawable.ic_share, "Share") { withTargets { Util.share(this, it) } })
            actionBar.addView(barButton(R.drawable.ic_selectall, "All") { selectMode = true; adapter.items.forEach { selected.add(it.file.path) }; refreshList(); updateButtons() })
            actionBar.addView(barButton(R.drawable.ic_close, "Close") { selected.clear(); selectMode = false; refreshList(); updateButtons() })
        } else if (clip.isNotEmpty()) {
            note("${clip.size} item(s) to ${if (clipCut) "move" else "copy"}")
            actionBar.addView(barButton(R.drawable.ic_paste, "Paste here") { paste() })
            actionBar.addView(barButton(R.drawable.ic_close, "Cancel") { clip = emptyList(); com.mbclone.tvfm.remote.AppClip.files = emptyList(); updateButtons(); updateStatus() })
        } else { actionBar.visibility = View.GONE; return }
        actionBar.visibility = View.VISIBLE
    }

    private fun volumesChanged() {
        rebuildSide()
        // If the drive we were browsing disappeared, fall back to the internal storage.
        if (!cwd.exists()) { selected.clear(); exitSearch(); go(Environment.getExternalStorageDirectory(), null) }
    }

    // =====================================================================================
    // Navigation and listing
    // =====================================================================================

    private fun go(dir: File, focusName: String?) {
        gen++ // Ignore outstanding search results as soon as the user changes folders.
        cwd = dir
        prefs.edit().putString("last", dir.path).apply()
        lastPos = 0
        if (::sideAdapter.isInitialized) { sideAdapter.currentKey = null; sideAdapter.reveal(dir) }
        reload(focusName, true)
    }

    private fun goUp() {
        if (searchMode) { exitSearch(); reload(null); return }
        val vol = Volumes.of(this, cwd)
        val p = cwd.parentFile
        if (p == null || (vol != null && cwd.path == vol.root.path)) { Util.toast(this, "Already at the top of this drive"); return }
        selected.clear()
        go(p, cwd.name)
    }

    /** Back button: leave selection/search first, then go up a folder, and finally exit. */
    private fun goBack() {
        when {
            placesDlg?.isShowing == true -> placesDlg?.dismiss()
            opRunning -> Unit
            selected.isNotEmpty() || selectMode -> { selected.clear(); selectMode = false; refreshList(); updateButtons() }
            searchMode -> {
                val folder = cwd
                exitSearch()
                cwd = folder
                reload(null)
            }
            else -> {
                val vol = Volumes.of(this, cwd)
                val p = cwd.parentFile
                if (p == null || vol == null || cwd.path == vol.root.path) finish() else go(p, cwd.name)
            }
        }
    }

    private fun exitSearch() {
        gen++ // Old recursive search callbacks must never replace the normal folder listing.
        searchMode = false; searchQuery = ""; libMode = null; viewTitle = null
        if (::sideAdapter.isInitialized) sideAdapter.markOpen(null)
    }

    private fun openChild(intent: Intent) {
        val focusPath = adapter.items.getOrNull(lastPos)?.file?.path
        returnSnapshot = BrowserSnapshot(cwd.path, lastPos, focusPath, searchMode, searchQuery, libMode, viewTitle)
        resumeOwnsRestore = true
        startActivity(intent)
    }

    private fun restoreBrowser() {
        val state = returnSnapshot ?: return
        returnSnapshot = null
        resumeOwnsRestore = false
        val directory = File(state.directory)
        if (!directory.isDirectory) return
        cwd = directory
        searchMode = state.searchMode
        searchQuery = state.query
        libMode = state.library
        viewTitle = state.title
        lastPos = state.scrollPosition
        if (searchMode && libMode != null) {
            sideAdapter.markOpen("lib:" + libMode!!.name)
            val token = ++gen
            val library = libMode!!
            bg.execute {
                val results = Library.query(this, library)
                ui.post { if (token == gen) { all = results; showEntries(null); restoreCursor(state) } }
            }
        } else if (searchMode && searchQuery.isNotBlank()) {
            all = emptyList()
            runSearch(searchQuery, state)
        } else {
            searchMode = false
            sideAdapter.markOpen(null)
            reload(state.focusPath?.let { File(it).name }, true)
            list.post { list.scrollToPosition(state.scrollPosition.coerceAtLeast(0)) }
        }
    }

    private fun restoreCursor(state: BrowserSnapshot) {
        val items = adapter.items
        val found = state.focusPath?.let { path -> items.indexOfFirst { it.file.path == path } } ?: -1
        val index = if (found >= 0) found else state.scrollPosition.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        lastPos = index
        if (items.isNotEmpty()) {
            list.scrollToPosition(index)
            focusRow(index, 0, true)
        }
    }

    private fun reload(focusName: String?, forceContentFocus: Boolean = false) {
        val myGen = ++gen
        val dir = cwd
        val hidden = prefs.getBoolean("hidden", false)
        statusText.text = "Loading…"
        bg.execute {
            val arr = try { dir.listFiles() } catch (_: Throwable) { null }
            val result = arr?.filter { hidden || !it.name.startsWith(".") }
                ?.map { Entry(it, it.isDirectory, if (it.isDirectory) 0 else it.length(), it.lastModified()) }
            ui.post {
                if (myGen != gen) return@post              // user already moved on
                all = result ?: emptyList()
                showEntries(focusName, forceContentFocus)
                if (result == null) {
                    emptyText.text = "Cannot read this folder.\nCheck the storage permission, or the drive may have been removed."
                    emptyText.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun sorted(src: List<Entry>): List<Entry> {
        val mode = prefs.getInt("sort", 0)
        val byName = Comparator<Entry> { a, b -> String.CASE_INSENSITIVE_ORDER.compare(a.file.name, b.file.name) }
        val c: Comparator<Entry> = when (mode) {
            1 -> byName.reversed()
            2 -> compareByDescending { it.mtime }
            3 -> compareBy { it.mtime }
            4 -> compareByDescending { it.size }
            5 -> compareBy { it.size }
            6 -> compareBy<Entry> { Util.ext(it.file.name) }.then(byName)
            else -> byName
        }
        // Folders always stay on top.
        return src.sortedWith(compareByDescending<Entry> { it.isDir }.then(c))
    }

    private fun showEntries(focusName: String?, forceContentFocus: Boolean = false) {
        // If the cursor was in the files (not in the left panel) before the list changed, keep it there afterwards.
        val keepInContent = !sideList.hasFocus()
        val items = if (searchMode) all else sorted(all)
        adapter.items = items
        adapter.selected = selected
        adapter.notifyDataSetChanged()
        buildCrumbs(items.size)
        emptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        if (items.isEmpty()) emptyText.text = if (searchMode) "Nothing found" else "This folder is empty"
        updateFree()
        updateStatus()
        updateButtons()
        // Put the remote's focus on the item we came from (or the first one).
        var idx = if (focusName != null) items.indexOfFirst { it.file.name == focusName } else -1
        if (idx < 0) idx = if (lastPos in items.indices && focusName == null) lastPos else 0
        if (items.isNotEmpty()) {
            list.scrollToPosition(idx)
            focusRow(idx, 0, forceContentFocus || keepInContent)
        } else if (forceContentFocus || keepInContent) {
            emptyText.requestFocus()
        }
    }

    /** Puts the remote's focus on a list row; retries a few times because rows appear a moment after loading. */
    private fun focusRow(idx: Int, attempt: Int, force: Boolean = false) {
        val v = list.findViewHolderForAdapterPosition(idx)?.itemView
        // The cursor goes to the files, except when the user is working in the left panel on purpose.
        if (v != null) { if (force || !sideList.hasFocus() || attempt == 0 || firstFocus) { v.requestFocus(); firstFocus = false }; return }
        if (attempt < 12) ui.postDelayed({ focusRow(idx, attempt + 1, force) }, 60) else if (force) list.requestFocus()
    }

    /** Runs an action on the ticked items, or on the item under the cursor if nothing is ticked. */
    private fun withTargets(block: (List<File>) -> Unit) {
        val files = if (selected.isNotEmpty()) selected.map { File(it) }
                    else adapter.items.getOrNull(lastPos)?.let { listOf(it.file) } ?: emptyList()
        if (files.isEmpty()) { Util.toast(this, "Select a file or folder first"); return }
        block(files)
    }

    private fun moreMenu() {
        val labels = arrayOf("Select", "Toggle favorite", "Go up", "Toggle hidden", "Refresh",
            "Select all", "Properties", "Network & Cloud", "Apps", "Duplicate finder", "Appearance", "Check for updates", "Help")
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("More")
            .setItems(labels) { _, i ->
                when (i) {
                    0 -> toggleSelectMode()
                    1 -> adapter.items.getOrNull(lastPos)?.let { e -> val on = Library.toggleFav(this, e.file); Util.toast(this, if (on) "Added to Favorites" else "Removed from Favorites"); refreshLibCounts() }
                    2 -> goUp()
                    3 -> toggleHidden()
                    4 -> reload(null)
                    5 -> { selectMode = true; adapter.items.forEach { selected.add(it.file.path) }; refreshList(); updateButtons() }
                    6 -> withTargets { properties(it) }
                    7 -> openChild(Intent(this, com.mbclone.tvfm.remote.RemoteHomeActivity::class.java))
                    8 -> openChild(Intent(this, AppsActivity::class.java))
                    9 -> openChild(Intent(this, DuplicatesActivity::class.java)
                        .putExtra("root", (Volumes.of(this, cwd)?.root ?: Environment.getExternalStorageDirectory()).path))
                    10 -> appearanceDialog()
                    11 -> Updater.check(this)          // look for a newer release on GitHub
                    12 -> helpDialog()
                }
            }.showTv()
    }

    private fun appearanceDialog() {
        val choices = arrayOf("Use device setting", "Light", "Dark")
        val modes = arrayOf(Appearance.SYSTEM, Appearance.LIGHT, Appearance.DARK)
        val current = modes.indexOf(Appearance.current(this)).coerceAtLeast(0)
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Appearance")
            .setSingleChoiceItems(choices, current) { dialog, index ->
                dialog.dismiss()
                Appearance.choose(this, modes[index])
            }.setNegativeButton("Cancel", null).showTv()
    }

    /** The "+" button: new folder or new empty text file. */
    private fun addMenu() {
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Create")
            .setItems(arrayOf("New folder", "New text file")) { _, i -> if (i == 0) newFolder() else newTextFile() }.showTv()
    }

    private fun newTextFile() {
        if (searchMode) { Util.toast(this, "Open a real folder first"); return }
        input("New text file", "notes.txt", "Create", true) { n0 ->
            val n = n0.trim()
            if (badName(n)) { Util.toast(this, "That name is not allowed"); return@input }
            ensureWritable(cwd) {
                val f = File(cwd, n)
                if (f.exists()) Util.toast(this, "An item with that name already exists")
                else try { Fs.openOut(this, f).close(); reload(n) } catch (e: Throwable) { Util.toast(this, "Could not create the file: " + Ops.explain(e)) }
            }
        }
    }

    private fun helpDialog() {
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("How to use")
            .setMessage("• Arrows move around. OK opens a folder or file.\n" +
                "• BACK goes up one folder.\n" +
                "• To copy: highlight a file, press Copy, open the destination folder, press Paste.\n" +
                "• Several files: press Select, press OK on each one, then Copy / Cut / Delete.\n" +
                "• Hold OK (or MENU) on a file for the full list of actions.\n" +
                "• USB drives appear on the left under DRIVES.")
            .setPositiveButton("OK", null).showTv()
    }

    private fun refreshList() {
        // Keep the cursor on the files after ticking/copying, instead of letting it fall into the left panel.
        val keep = !sideList.hasFocus()
        adapter.selected = selected
        adapter.notifyDataSetChanged()
        updateStatus()
        if (keep && adapter.items.isNotEmpty()) focusRow(lastPos.coerceIn(0, adapter.items.size - 1), 0, true)
    }

    private fun updateFree() {
        try {
            val s = android.os.StatFs(cwd.path)
            usage.progress = ((s.totalBytes - s.availableBytes) * 1000 / s.totalBytes.coerceAtLeast(1)).toInt()
            freeText.text = Util.size(s.availableBytes) + " free" + if (compact) "" else " of " + Util.size(s.totalBytes)
        } catch (_: Throwable) { freeText.text = ""; usage.progress = 0 }
    }

    private fun updateStatus() {
        val sel = if (selected.isNotEmpty()) "${selected.size} selected   " else ""
        val cl = if (clip.isNotEmpty()) "Clipboard: ${clip.size} item(s) to ${if (clipCut) "move" else "copy"} — open the destination and press Paste" else ""
        statusText.text = if (sel.isEmpty() && cl.isEmpty()) if (compact) "${adapter.items.size} items   ·   Hold for actions" else "${adapter.items.size} items     ·     OK to open     ·     Hold OK for actions" else sel + cl
    }

    private fun updateButtons() {
        updateActionBar()
        iconPaste.visibility = if (clip.isNotEmpty()) View.VISIBLE else View.GONE
        iconSelect.setColorFilter(if (selectMode || selected.isNotEmpty()) getColor(R.color.accent) else 0xFF42D0C4.toInt())
    }

    private fun toggleHidden() {
        val v = !prefs.getBoolean("hidden", false)
        prefs.edit().putBoolean("hidden", v).apply()
        btnHidden.text = if (v) "Hidden: on" else "Hidden: off"
        rebuildSide()
        if (!searchMode) reload(null)
    }

    private fun toggleSelectMode() {
        selectMode = !selectMode
        if (!selectMode) selected.clear()
        refreshList(); updateButtons()
        if (selectMode) Util.toast(this, "Press OK on items to tick them, then open Actions")
    }

    private fun sortDialog() {
        val names = arrayOf("Name (A to Z)", "Name (Z to A)", "Newest first", "Oldest first", "Largest first", "Smallest first", "Type")
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Sort by")
            .setSingleChoiceItems(names, prefs.getInt("sort", 0)) { d, which ->
                prefs.edit().putInt("sort", which).apply(); d.dismiss()
                showEntries(null)
            }.showTv()
    }

    // =====================================================================================
    // Search
    // =====================================================================================

    private fun searchDialog() {
        input("Search in ${cwd.name.ifEmpty { "/" }}", "", "Search") { q ->
            if (q.isBlank()) return@input
            gen++
            libMode = null; viewTitle = null; selected.clear()
            searchQuery = q.trim()
            runSearch(searchQuery)
        }
    }

    private fun runSearch(queryText: String, restore: BrowserSnapshot? = null) {
        val myGen = ++gen
        val base = cwd
        val hidden = prefs.getBoolean("hidden", false)
        searchMode = true; searchQuery = queryText.trim()
        all = emptyList(); showEntries(null); statusText.text = "Searching…"
        val query = searchQuery
        bg.execute {
            val found = ArrayList<Entry>()
            fun walk(dir: File) {
                if (myGen != gen || found.size >= 2000) return
                val kids = try { dir.listFiles() } catch (_: Throwable) { null } ?: return
                for (file in kids) {
                    if (myGen != gen || found.size >= 2000) return
                    if (!hidden && file.name.startsWith(".")) continue
                    if (file.name.contains(query, true))
                        found.add(Entry(file, file.isDirectory, if (file.isDirectory) 0 else file.length(), file.lastModified(), file.parent))
                    if (file.isDirectory && !Ops.isLink(file)) walk(file)
                }
            }
            walk(base)
            ui.post { if (myGen == gen) {
                all = found
                showEntries(null)
                statusText.text = "${found.size} results in ${base.name.ifEmpty { "Storage" }}"
                // Restore the previous search cursor only after its results have finished loading.
                restore?.let { restoreCursor(it) }
            } }
        }
    }

    // =====================================================================================
    // Clicking and the actions menu
    // =====================================================================================

    private fun onEntryClick(e: Entry) {
        if (selectMode || selected.isNotEmpty()) { toggleSelect(e); return }
        if (e.isDir) {
            exitSearch(); go(e.file, null)
            return
        }
        when (Util.kindOf(e.file, false)) {
            Kind.IMAGE -> {
                val imgs = adapter.items.filter { !it.isDir && Util.kindOf(it.file, false) == Kind.IMAGE }.map { it.file.path }
                openChild(Intent(this, ImageViewerActivity::class.java)
                    .putStringArrayListExtra("paths", ArrayList(imgs)).putExtra("index", imgs.indexOf(e.file.path).coerceAtLeast(0)))
            }
            Kind.VIDEO, Kind.AUDIO -> {
                val kind = Util.kindOf(e.file, false)
                val same = adapter.items.filter { !it.isDir && Util.kindOf(it.file, false) == kind }.map { it.file.path }
                openChild(Intent(this, PlayerActivity::class.java)
                    .putStringArrayListExtra("paths", ArrayList(same)).putExtra("index", same.indexOf(e.file.path).coerceAtLeast(0)))
            }
            Kind.ARCHIVE -> if (Archives.isArchive(e.file.name)) extractDialog(e.file) else Util.open(this, e.file)
            Kind.DOC -> if (Util.ext(e.file.name) == "pdf") openChild(Intent(this, PdfViewerActivity::class.java).putExtra("path", e.file.path))
                else if (Office.kindOf(e.file.name) != null) openChild(Intent(this, OfficeActivity::class.java).putExtra("path", e.file.path))
                else if (Util.ext(e.file.name) in setOf("txt", "log", "json", "xml", "srt", "csv", "html", "md", "ini", "conf", "cfg", "properties", "sh", "m3u"))
                openChild(Intent(this, TextEditorActivity::class.java).putExtra("path", e.file.path))
                else Util.open(this, e.file)
            else -> Util.open(this, e.file)
        }
    }

    private fun toggleSelect(e: Entry) {
        if (!selected.add(e.file.path)) selected.remove(e.file.path)
        refreshList(); updateButtons()
    }

    private fun actionsForFocused() {
        val e = adapter.items.getOrNull(lastPos)
        if (e == null && selected.isEmpty()) { Util.toast(this, "Nothing to act on here"); return }
        showActions(e ?: Entry(File(selected.first()), false, 0, 0))
    }

    /** The files an action applies to: all ticked ones, or just the one under the cursor. */
    private fun targets(e: Entry): List<File> =
        if (selected.isNotEmpty()) selected.map { File(it) } else listOf(e.file)

    private fun showActions(e: Entry) {
        val t = targets(e)
        val single = t.size == 1
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        fun add(l: String, a: () -> Unit) { labels.add(l); acts.add(a) }

        if (single && selected.isEmpty()) add("Open") { onEntryClick(e) }
        if (single && Util.ext(t[0].name) == "apkm") add("Install APKM") { ApkmInstaller.install(this, t[0]) }
        add("Copy") { setClip(t, false) }
        add("Move") { setClip(t, true) }
        if (clip.isNotEmpty() && e.isDir && single && selected.isEmpty()) add("Paste here") { paste(e.file) }
        if (single) add(if (Library.isFav(this, t[0])) "Remove from favorites" else "Add to favorites") { Library.toggleFav(this, t[0]); refreshLibCounts() }
        add("Delete") { confirmDelete(t) }
        if (single) add("Rename") { renameDialog(t[0]) }
        add(if (selected.contains(e.file.path)) "Deselect" else "Select") {
            selectMode = true; toggleSelect(e)
        }
        add("Select all") { selectMode = true; adapter.items.forEach { selected.add(it.file.path) }; refreshList(); updateButtons() }
        if (selected.isNotEmpty()) add("Clear selection") { selected.clear(); selectMode = false; refreshList(); updateButtons() }
        add("Create ZIP") { zipDialog(t) }
        if (single && Archives.isArchive(t[0].name)) add("Extract / view") { extractDialog(t[0]) }
        if (single && Util.kindOf(t[0], false) == Kind.VIDEO) add("Edit video") { openChild(Intent(this, VideoEditorActivity::class.java).putExtra("path", t[0].path)) }
        if (single && Util.kindOf(t[0], false) == Kind.IMAGE) add("Edit photo") { openChild(Intent(this, PhotoEditorActivity::class.java).putExtra("path", t[0].path)) }
        if (t.any { it.isFile }) add("Share") { Util.share(this, t) }
        add("Properties") { properties(t) }

        AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle(if (single) e.file.name else "${t.size} items")
            .setItems(labels.toTypedArray()) { _, i -> acts[i]() }
            .showTv()
    }

    override fun onKeyDown(code: Int, ev: KeyEvent): Boolean {
        // MENU / INFO on the remote = actions for the item under the cursor.
        if ((code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_INFO) && currentFocus?.parent is RecyclerView) {
            actionsForFocused(); return true
        }
        return super.onKeyDown(code, ev)
    }

    // =====================================================================================
    // Copy / cut / paste
    // =====================================================================================

    private fun setClip(files: List<File>, cut: Boolean) {
        clip = files; clipCut = cut
        com.mbclone.tvfm.remote.AppClip.files = files          // so the Network & Cloud screen can upload them
        selected.clear(); selectMode = false
        refreshList(); updateButtons()
        Util.toast(this, "${files.size} item(s) ready to ${if (cut) "move" else "copy"}. Open the destination folder and choose Paste.")
    }

    private fun paste(dest: File = cwd) {
        if (clip.isEmpty()) { Util.toast(this, "Nothing copied yet. Highlight a file and press Copy (or Cut) first."); return }
        if (opRunning) { Util.toast(this, "Another operation is still running"); return }
        if (searchMode && dest == cwd) { Util.toast(this, "Open a real folder first, then paste"); return }
        val sources = clip.filter { it.exists() }
        if (sources.isEmpty()) { Util.toast(this, "The copied items no longer exist"); clip = emptyList(); updateButtons(); return }
        val move = clipCut

        // 1) Can we write to the destination at all? If not, guide the user (permission or drive grant).
        ensureWritable(dest) {
            // 2) Does it fit? (A move inside one drive is just a rename and needs no space.)
            val sameVolume = Volumes.of(this, dest)?.root == Volumes.of(this, sources[0])?.root
            if (!(move && sameVolume)) {
                val need = sources.sumOf { Ops.sizeOf(it) }
                val free = Ops.freeSpace(dest)
                if (need > free) {
                    AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Not enough space")
                        .setMessage("Need ${Util.size(need)} but only ${Util.size(free)} is free on the destination.")
                        .setPositiveButton("OK", null).showTv()
                    return@ensureWritable
                }
            }
            // 3) Name clashes?
            val clashes = sources.filter { s ->
                val t = File(dest, s.name)
                t.exists() && s.canonicalPath != t.canonicalPath
            }
            if (clashes.isEmpty()) {
                startTransfer(sources, dest, move, Conflict.KEEP_BOTH)
            } else {
                AlertDialog.Builder(this, R.style.DialogTheme)
                    .setTitle("${clashes.size} item(s) already exist here")
                    .setMessage(clashes.take(6).joinToString("\n") { it.name } + if (clashes.size > 6) "\n…" else "")
                    .setPositiveButton("Keep both") { _, _ -> startTransfer(sources, dest, move, Conflict.KEEP_BOTH) }
                    .setNeutralButton("Replace") { _, _ -> startTransfer(sources, dest, move, Conflict.REPLACE) }
                    .setNegativeButton("Skip those") { _, _ -> startTransfer(sources, dest, move, Conflict.SKIP) }
                    .showTv()
            }
        }
    }

    private fun startTransfer(src: List<File>, dest: File, move: Boolean, policy: Conflict) {
        runOp(if (move) "Moving" else "Copying") { ops -> ops.transfer(src, dest, move, policy) }
        if (move) { clip = emptyList(); updateButtons() }
    }

    /**
     * Makes sure we can write into [dir]. If the plain way fails on a USB/SD drive, asks the user once
     * for a folder grant for that drive through the system picker, then continues with [then].
     */
    private fun ensureWritable(dir: File, then: () -> Unit) {
        if (Fs.canWrite(this, dir)) { then(); return }
        val vol = Volumes.of(this, dir)
        if (vol != null && vol.removable) {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            if (Build.VERSION.SDK_INT >= 26) {
                picker.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                    DocumentsContract.buildRootUri("com.android.externalstorage.documents", vol.root.name))
            }
            if (picker.resolveActivity(packageManager) == null) {
                AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Cannot write to ${vol.label}")
                    .setMessage("Android blocks writing to this drive and this TV has no folder picker to allow it.\n" +
                            "Try formatting the drive as exFAT/NTFS, or give the app 'All files access'.")
                    .setPositiveButton("OK", null).showTv()
                return
            }
            AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Allow writing to ${vol.label}")
                .setMessage("Android needs your permission to write to this drive.\nOn the next screen, open the drive " +
                        "(top of the list), then choose \"Use this folder\" / \"Allow\" at the very top level of the drive.")
                .setPositiveButton("Continue") { _, _ ->
                    pendingAfterGrant = then
                    try { startActivityForResult(picker, REQ_TREE) } catch (_: Throwable) { Util.toast(this, "Cannot open the folder picker") }
                }
                .setNegativeButton("Cancel", null).showTv()
        } else {
            AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Cannot write here")
                .setMessage("${dir.path}\nis read-only for this app. Check that the storage permission is allowed.")
                .setPositiveButton("OK", null).showTv()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == REQ_TREE) {
            val uri = data?.data
            val then = pendingAfterGrant
            pendingAfterGrant = null
            if (res != RESULT_OK || uri == null) return
            val vol = Volumes.of(this, cwd) ?: return
            if (!Fs.isTreeRoot(uri)) {
                Util.toast(this, "Please choose the very top of the drive, not a subfolder"); return
            }
            val picked = DocumentsContract.getTreeDocumentId(uri).substringBefore(':')
            if (!picked.equals(vol.root.name, true) && vol.root.name.contains('-')) {
                Util.toast(this, "That is a different drive. Please choose ${vol.label}"); return
            }
            Fs.saveGrant(this, vol.root, uri)
            then?.invoke()
        }
    }

    // =====================================================================================
    // Running an operation with a progress window
    // =====================================================================================

    private fun runOp(title: String, work: (Ops) -> Unit) {
        if (opRunning) return
        opRunning = true
        val st = OpState().also { it.title = title }
        val ops = Ops(applicationContext, st)

        // Progress window
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(12), dp(24), dp(4)) }
        val cur = TextView(this).apply {
            textSize = 16f; setTextColor(getColor(R.color.text)); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        val stat = TextView(this).apply { textSize = 14f; setTextColor(getColor(R.color.text_dim)) }
        box.addView(cur)
        box.addView(bar, LinearLayout.LayoutParams(-1, dp(18)).apply { topMargin = dp(10); bottomMargin = dp(6) })
        box.addView(stat)
        val dlg = AlertDialog.Builder(this, R.style.DialogTheme).setTitle(title).setView(box).setCancelable(false)
            .setNegativeButton("Cancel", null).create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            st.cancelled = true
            (it as TextView).text = "Cancelling…"; it.isEnabled = false
        }

        try {
            val svc = Intent(this, OpService::class.java).putExtra("text", "$title…")
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc) else startService(svc)
        } catch (_: Throwable) { }

        val t0 = SystemClock.elapsedRealtime()
        ops.onTick = {
            ui.post {
                val total = st.totalBytes.coerceAtLeast(1)
                bar.progress = (st.doneBytes * 1000 / total).toInt().coerceIn(0, 1000)
                cur.text = st.current
                val secs = ((SystemClock.elapsedRealtime() - t0) / 1000.0).coerceAtLeast(0.5)
                val speed = st.doneBytes / secs
                val left = if (speed > 1 && st.totalBytes > st.doneBytes) ((st.totalBytes - st.doneBytes) / speed).toLong() else 0
                stat.text = "${Util.size(st.doneBytes)} of ${Util.size(st.totalBytes)}  •  ${Util.size(speed.toLong())}/s" +
                        (if (left > 0) "  •  ${left / 60}:${"%02d".format(left % 60)} left" else "") +
                        (if (st.errors.isNotEmpty()) "  •  ${st.errors.size} problem(s)" else "")
            }
        }

        Thread {
            var fatal: Throwable? = null
            try { work(ops) } catch (e: CancelledException) { } catch (e: Throwable) { fatal = e }
            ops.rescan()
            ui.post {
                dlg.dismiss(); opRunning = false
                try { stopService(Intent(this, OpService::class.java)) } catch (_: Throwable) { }
                if (fatal != null) st.errors.add(fatal.message ?: fatal.javaClass.simpleName)
                selected.clear(); selectMode = false
                if (!isFinishing) {
                    if (searchMode && libMode != null) openLibrary(libMode!!)
                    else if (searchMode && searchQuery.isNotBlank()) runSearch(searchQuery)
                    else { searchMode = false; reload(null) }
                    refreshLibCounts()
                }
                when {
                    st.cancelled -> Util.toast(this, "Cancelled" + if (st.errors.isNotEmpty()) " (${st.errors.size} problem(s))" else "")
                    st.errors.isNotEmpty() -> showErrors(title, st)
                    else -> Util.toast(this, "$title finished")
                }
            }
        }.start()
    }

    private fun showErrors(title: String, st: OpState) {
        val shown = st.errors.take(25).joinToString("\n\n") + if (st.errors.size > 25) "\n\n…and ${st.errors.size - 25} more" else ""
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("$title: ${st.errors.size} problem(s)")
            .setMessage(shown).setPositiveButton("OK", null).showTv()
    }

    // =====================================================================================
    // Delete, rename, new folder, zip, properties
    // =====================================================================================

    private fun confirmDelete(files: List<File>) {
        AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle("Delete ${files.size} item(s)?")
            .setMessage(files.take(8).joinToString("\n") { it.name } + (if (files.size > 8) "\n…" else ""))
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Move to Trash") { _, _ -> toTrash(files) }
            .setNeutralButton("Delete forever") { _, _ -> deleteForever(files) }
            .showTv()
    }

    private fun deleteForever(files: List<File>) {
        ensureWritable(files[0].parentFile ?: cwd) { runOp("Deleting") { ops -> ops.delete(files) } }
    }

    /** Recycle bin: an instant move into a hidden folder on the same drive. Falls back to a real delete if that is impossible. */
    private fun toTrash(files: List<File>) {
        bg.execute {
            val failed = files.filter { !Trash.put(this, it) }
            ui.post {
                selected.clear(); selectMode = false; exitSearch(); reload(null)
                if (failed.isEmpty()) Util.toast(this, "Moved to Trash")
                else AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Cannot use the Trash for ${failed.size} item(s)")
                    .setMessage("Delete them forever instead?")
                    .setNegativeButton("No", null)
                    .setPositiveButton("Delete forever") { _, _ -> deleteForever(failed) }.showTv()
            }
        }
    }

    private fun input(title: String, initial: String, okLabel: String, selectBase: Boolean = false, done: (String) -> Unit) {
        val et = EditText(this).apply {
            setText(initial); setTextColor(getColor(R.color.text)); setSingleLine(true)
            setPadding(dp(24), dp(16), dp(24), dp(16))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        val dlg = AlertDialog.Builder(this, R.style.DialogTheme).setTitle(title).setView(et)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(okLabel) { _, _ -> done(et.text.toString()) }.create()
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
        if (selectBase && initial.contains('.')) et.setSelection(0, initial.lastIndexOf('.')) else et.selectAll()
        et.setOnEditorActionListener { _, _, _ -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); true }
    }

    private fun badName(n: String) = n.isBlank() || n.contains('/') || n == "." || n == ".."

    private fun renameDialog(f: File) {
        input("Rename", f.name, "Rename", true) { n0 ->
            val n = n0.trim()
            when {
                n == f.name -> {}
                badName(n) -> Util.toast(this, "That name is not allowed")
                File(f.parentFile, n).exists() -> Util.toast(this, "An item with that name already exists")
                else -> {
                    if (Fs.rename(this, f, n)) {
                        android.media.MediaScannerConnection.scanFile(this, arrayOf(f.path, File(f.parentFile, n).path), null, null)
                        selected.clear(); exitSearch(); reload(n)
                    } else Util.toast(this, "Could not rename (permission, or the drive does not accept this name)")
                }
            }
        }
    }

    private fun newFolder() {
        if (searchMode) { Util.toast(this, "Open a real folder first"); return }
        input("New folder", "New folder", "Create") { n0 ->
            val n = n0.trim()
            if (badName(n)) { Util.toast(this, "That name is not allowed"); return@input }
            ensureWritable(cwd) {
                val f = File(cwd, n)
                if (f.exists()) Util.toast(this, "An item with that name already exists")
                else if (Fs.mkdirs(this, f)) reload(n) else Util.toast(this, "Could not create the folder")
            }
        }
    }

    private fun zipDialog(files: List<File>) {
        val base = if (files.size == 1) files[0].nameWithoutExtension.ifEmpty { files[0].name } else "Archive"
        input("Create ZIP named", "$base.zip", "Create", true) { n0 ->
            var n = n0.trim()
            if (badName(n)) { Util.toast(this, "That name is not allowed"); return@input }
            if (!n.endsWith(".zip", true)) n += ".zip"
            val dir = files[0].parentFile ?: cwd
            ensureWritable(dir) {
                val out = Ops.uniqueName(dir, n, false)
                runOp("Compressing") { ops -> ops.zip(files, out) }
            }
        }
    }

    /** Archive menu: extract everything into a new folder, or just look inside. Works for ZIP, RAR, 7z, TAR, GZ... */
    private fun extractDialog(arc: File) {
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle(arc.name)
            .setItems(arrayOf("Extract to a new folder", "View contents", "Cancel")) { _, i ->
                when (i) { 0 -> askPasswordThen(arc) { pw -> doExtract(arc, pw) }; 1 -> askPasswordThen(arc) { pw -> viewContents(arc, pw) } }
            }.showTv()
    }

    /** Asks for the password only when the archive really is protected. */
    private fun askPasswordThen(arc: File, go: (String?) -> Unit) {
        bg.execute {
            val need = Archives.needsPassword(arc)
            ui.post { if (need) input("Password for ${arc.name}", "", "OK") { go(it) } else go(null) }
        }
    }

    private fun doExtract(arc: File, pw: String?) {
        val dir = arc.parentFile ?: cwd
        ensureWritable(dir) {
            val out = Ops.uniqueName(dir, Archives.baseName(arc.name), true)
            runOp("Extracting") { ops ->
                try { Archives.extract(ops, ops.state, arc, out, pw) }
                catch (e: Throwable) { Fs.delete(applicationContext, out); throw e }       // never leave a half-extracted folder
            }
        }
    }

    private fun viewContents(arc: File, pw: String?) {
        bg.execute {
            val res = try { Archives.list(arc, pw) } catch (e: Throwable) { ui.post { Util.toast(this, Ops.explain(e)) }; return@execute }
            ui.post {
                val total = res.filter { !it.isDir }.sumOf { maxOf(it.size, 0) }
                val lines = res.take(400).joinToString("\n") { (if (it.isDir) "[folder] " else "") + it.name + (if (!it.isDir && it.size >= 0) "   (" + Util.size(it.size) + ")" else "") }
                val tv = TextView(this).apply { text = lines + (if (res.size > 400) "\n…and ${res.size - 400} more" else ""); textSize = 13f
                    setTextColor(getColor(R.color.text)); setPadding(dp(20), dp(10), dp(20), dp(10)); isFocusable = true }
                val sv = ScrollView(this).apply { addView(tv) }
                AlertDialog.Builder(this, R.style.DialogTheme).setTitle("${res.size} item(s), ${Util.size(total)} unpacked").setView(sv)
                    .setPositiveButton("Extract") { _, _ -> doExtract(arc, pw) }.setNegativeButton("Close", null).showTv()
            }
        }
    }

    private fun properties(files: List<File>) {
        val tv = TextView(this).apply {
            textSize = 16f; setTextColor(getColor(R.color.text)); setPadding(dp(24), dp(12), dp(24), dp(8))
        }
        val head = if (files.size == 1) {
            val f = files[0]
            "Name: ${f.name}\nLocation: ${f.parent}\nType: ${if (f.isDirectory) "Folder" else Util.ext(f.name).uppercase().ifEmpty { "File" }}\n" +
                    "Modified: ${Util.date(f.lastModified())}\n"
        } else "${files.size} items selected\n"
        tv.text = head + "Size: calculating…"
        val dlg = AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Properties").setView(tv)
            .setPositiveButton("OK", null).showTv()
        bg.execute {
            var n = 0; var folders = 0
            fun count(f: File) { if (f.isDirectory) { folders++; f.listFiles()?.forEach { if (!Ops.isLink(it)) count(it) } } else n++ }
            files.forEach { count(it) }
            val size = files.sumOf { Ops.sizeOf(it) }
            ui.post { if (dlg.isShowing) tv.text = head + "Size: ${Util.size(size)} ($size bytes)\nContains: $n file(s), $folders folder(s)" }
        }
    }
}
