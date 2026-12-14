package com.mbclone.tvfm.remote

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.mbclone.tvfm.CancelledException
import com.mbclone.tvfm.Fs
import com.mbclone.tvfm.ImageViewerActivity
import com.mbclone.tvfm.Kind
import com.mbclone.tvfm.Ops
import com.mbclone.tvfm.PlayerActivity
import com.mbclone.tvfm.R
import com.mbclone.tvfm.Row
import com.mbclone.tvfm.RowAdapter
import com.mbclone.tvfm.TextEditorActivity
import com.mbclone.tvfm.Ui
import com.mbclone.tvfm.Util
import com.mbclone.tvfm.showTv
import java.io.File
import java.util.concurrent.Executors

/** Files copied in the main screen; the remote screen can upload them. */
object AppClip { @Volatile var files: List<File> = emptyList() }

// =====================================================================================
// List of saved connections
// =====================================================================================

class RemoteHomeActivity : AppCompatActivity() {
    private lateinit var scr: Ui.Screen
    private val adapter by lazy { RowAdapter(this) }
    private var conns: List<Conn> = emptyList()
    private var found: List<LanScan.Host> = emptyList()
    private var scanning = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        scr = Ui.screen(this, "Network & Cloud")
        scr.bar.addView(Ui.button(this, "Add connection") { addDialog() })
        scr.bar.addView(Ui.button(this, "Scan network") { scan() })
        scr.bar.addView(Ui.button(this, "Close") { finish() })
        scr.list.adapter = adapter
        scr.list.setOnItemClickListener { _, _, p, _ -> rowClick(p) }
        scr.list.setOnItemLongClickListener { _, _, p, _ -> manage(p); true }
        setContentView(scr.root)
    }

    override fun onResume() { super.onResume(); render() }

    private fun render() {
        conns = ConnStore.all(this)
        val rows = ArrayList<Row>()
        rows.add(Row("YOUR CONNECTIONS", header = true))
        if (conns.isEmpty()) rows.add(Row("No connections yet", "Press \"Add connection\" to link a NAS, FTP, SFTP or WebDAV server.", tag = "none"))
        conns.forEach { rows.add(Row(it.name, Types.label(it.type) + if (it.host.isNotEmpty()) "  •  ${it.host}" else "", tag = it)) }
        if (found.isNotEmpty() || scanning) rows.add(Row(if (scanning) "FOUND ON YOUR NETWORK (scanning…)" else "FOUND ON YOUR NETWORK", header = true))
        found.forEach { rows.add(Row(it.ip, it.services.joinToString(", "), tag = it)) }
        adapter.rows = rows
        scr.hint.text = "OK opens a connection. Hold OK on one to edit or remove it."
    }

    private fun rowClick(p: Int) {
        when (val t = adapter.rows[p].tag) {
            is Conn -> startActivity(Intent(this, RemoteBrowserActivity::class.java).putExtra("id", t.id))
            is LanScan.Host -> {
                val types = t.services.map { when (it) { "SMB" -> Types.SMB; "FTP" -> Types.FTP; else -> Types.SFTP } }
                AlertDialog.Builder(this, R.style.DialogTheme).setTitle(t.ip)
                    .setItems(types.map { Types.label(it) }.toTypedArray()) { _, i -> connForm(types[i], null, t.ip) }.showTv()
            }
            "none" -> addDialog()
        }
    }

    private fun manage(p: Int) {
        val c = adapter.rows[p].tag as? Conn ?: return
        val labels = arrayListOf("Open", "Edit", "Remove")
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle(c.name).setItems(labels.toTypedArray()) { _, i ->
            when (labels[i]) {
                "Open" -> rowClick(p)
                "Edit" -> connForm(c.type, c, null)
                "Remove" -> AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Remove ${c.name}?")
                    .setMessage("Only the saved login is removed. Nothing is deleted on the server.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Remove") { _, _ -> ConnStore.delete(this, c.id); render() }.showTv()
            }
        }.showTv()
    }

    private fun addDialog() {
        val types = listOf(Types.SMB, Types.FTP, Types.SFTP, Types.WEBDAV, Types.FTPS)
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Add connection")
            .setItems(types.map { Types.label(it) }.toTypedArray()) { _, i -> connForm(types[i], null, null) }.showTv()
    }

    /** Form for FTP/SFTP/SMB/WebDAV. [existing] prefilled when editing; [host] prefilled from the network scan. */
    private fun connForm(type: String, existing: Conn?, host: String?) {
        val hint = when (type) {
            Types.SMB -> "Host = computer name or IP. Share/folder example: Movies/Action. Leave the user blank for guest access."
            Types.WEBDAV -> "Host example: cloud.example.com. Folder example: remote.php/dav/files/yourname"
            else -> "Host = server name or IP address."
        }
        val fields = listOf(
            Field("name", "Name", initial = existing?.name ?: host ?: Types.label(type).substringBefore(" (")),
            Field("host", "Host / IP", initial = existing?.host ?: host ?: ""),
            Field("port", "Port", initial = (existing?.port ?: Types.defaultPort(type)).toString()),
            Field("user", "User name", initial = existing?.user ?: ""),
            Field("pass", if (existing != null) "Password (leave blank to keep)" else "Password", true),
            Field("path", if (type == Types.SMB) "Share / folder" else "Start folder", initial = existing?.path ?: "")
        ).let { if (type == Types.SMB) it.filter { f -> f.key != "port" } else it }
        Forms.ask(this, Form(Types.label(type), hint, fields), "Save") { v ->
            val h = v["host"]?.trim() ?: ""
            if (h.isEmpty()) { Util.toast(this, "Host is required"); return@ask }
            val pw = v["pass"] ?: ""
            val c = Conn(existing?.id ?: ConnStore.newId(), type, v["name"]!!.ifBlank { h }, h,
                v["port"]?.trim()?.toIntOrNull() ?: Types.defaultPort(type), v["user"]?.trim() ?: "",
                if (pw.isEmpty() && existing != null) existing.pass else Secrets.enc(pw), v["path"]?.trim() ?: "")
            ConnStore.save(this, c); render()
            if (existing == null) startActivity(Intent(this, RemoteBrowserActivity::class.java).putExtra("id", c.id))
        }
    }

    private fun scan() {
        if (scanning) return
        scanning = true; found = emptyList(); render()
        LanScan.scan({ h -> found = (found + h).sortedBy { it.ip.substringAfterLast('.').toIntOrNull() ?: 0 }; render() },
            { scanning = false; render(); if (found.isEmpty()) Util.toast(this, "No file-sharing devices found. Is the TV on Wi-Fi/LAN?") })
    }
}

// =====================================================================================
// Browsing one connection
// =====================================================================================

class RemoteBrowserActivity : AppCompatActivity() {
    private lateinit var scr: Ui.Screen
    private lateinit var conn: Conn
    private var fs: RFs? = null
    private val stack = ArrayList<Pair<String, String>>()        // (path, label) for each folder we entered
    private var entries: List<REntry> = emptyList()
    private val selected = LinkedHashSet<String>()
    private var selectMode = false
    private val adapter by lazy { RowAdapter(this) }
    private val bg = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var busy = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        conn = ConnStore.all(this).firstOrNull { it.id == intent.getStringExtra("id") } ?: run { finish(); return }
        scr = Ui.screen(this, conn.name)
        val bar = scr.bar
        bar.addView(Ui.button(this, "Download") { withTargets { download(it) } })
        bar.addView(Ui.button(this, "Upload") { upload() })
        bar.addView(Ui.button(this, "New folder") { newFolder() })
        bar.addView(Ui.button(this, "Rename") { withTargets { if (it.size == 1) rename(it[0]) else Util.toast(this, "Rename works on one item") } })
        bar.addView(Ui.button(this, "Delete") { withTargets { delete(it) } })
        bar.addView(Ui.button(this, "Select") { toggleSelect() })
        bar.addView(Ui.button(this, "Up") { goUp() })
        bar.addView(Ui.button(this, "Close") { finish() })
        scr.list.adapter = adapter
        scr.list.setOnItemClickListener { _, _, p, _ -> click(entries[p]) }
        setContentView(scr.root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when { selectMode || selected.isNotEmpty() -> { selected.clear(); selectMode = false; render() }
                    stack.size > 1 -> goUp(); else -> finish() }
            }
        })
        connect()
    }

    override fun onDestroy() { bg.execute { try { fs?.close() } catch (_: Throwable) { } }; super.onDestroy() }

    // ---------- Listing ----------

    private fun connect() {
        scr.hint.text = "Connecting…"
        bg.execute {
            try {
                val f = Remotes.open(applicationContext, conn)
                fs = f
                val rootPath = f.root
                val list = f.list(rootPath)
                ui.post { stack.clear(); stack.add(rootPath to conn.name); entries = sortList(list); render() }
            } catch (e: Throwable) {
                ui.post { scr.hint.text = "Could not connect."; error("Could not connect", e) }
            }
        }
    }

    private fun sortList(l: List<REntry>) = l.sortedWith(compareByDescending<REntry> { it.isDir }.thenBy { it.name.lowercase() })

    private fun load(path: String, label: String?, push: Boolean) {
        val f = fs ?: return
        scr.hint.text = "Loading…"
        bg.execute {
            try {
                val l = f.list(path)
                ui.post {
                    if (push && label != null) stack.add(path to label)
                    entries = sortList(l); selected.clear(); selectMode = false; render()
                }
            } catch (e: Throwable) { ui.post { error("Cannot open this folder", e); render() } }
        }
    }

    private fun reload() { load(stack.last().first, null, false) }

    private fun goUp() {
        if (stack.size <= 1) { Util.toast(this, "Already at the top"); return }
        stack.removeAt(stack.size - 1)
        load(stack.last().first, null, false)
    }

    private fun render() {
        val folderIcon = getDrawable(R.drawable.ic_folder)
        adapter.rows = entries.map {
            Row(it.name, if (it.isDir) "Folder" else Util.size(it.size), if (it.modified > 0) Util.date(it.modified) else "",
                if (it.isDir) folderIcon else null, checked = selected.contains(it.path), tag = it)
        }
        scr.hint.text = stack.joinToString(" › ") { it.second } + "   (${entries.size} items" + (if (selected.isNotEmpty()) ", ${selected.size} ticked" else "") + ")"
        if (entries.isNotEmpty() && !scr.list.hasFocus()) scr.list.requestFocus()
    }

    private fun error(title: String, e: Throwable) {
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle(title).setMessage(Ops.explain(e)).setPositiveButton("OK", null).showTv()
    }

    // ---------- Clicks and selection ----------

    private fun click(e: REntry) {
        if (selectMode || selected.isNotEmpty()) {
            if (!selected.add(e.path)) selected.remove(e.path)
            val pos = scr.list.selectedItemPosition; render(); if (pos >= 0) scr.list.setSelection(pos); return
        }
        if (e.isDir) load(e.path, e.name, true) else openFile(e)
    }

    private fun toggleSelect() {
        selectMode = !selectMode; if (!selectMode) selected.clear(); render()
        if (selectMode) Util.toast(this, "Press OK on items to tick them")
    }

    private fun withTargets(block: (List<REntry>) -> Unit) {
        if (busy) { Util.toast(this, "Please wait, another transfer is running"); return }
        val t = if (selected.isNotEmpty()) entries.filter { selected.contains(it.path) } else listOfNotNull(entries.getOrNull(scr.list.selectedItemPosition))
        if (t.isEmpty()) { Util.toast(this, "Highlight a file or folder first"); return }
        block(t)
    }

    // ---------- Progress dialog ----------

    private class Prog { @Volatile var cancelled = false; @Volatile var total = 0L; @Volatile var done = 0L; @Volatile var current = "" }

    private fun runTransfer(title: String, work: (Prog) -> Unit, after: (Prog, String?) -> Unit) {
        busy = true
        val pr = Prog()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(this@RemoteBrowserActivity, 24), Ui.dp(this@RemoteBrowserActivity, 12), Ui.dp(this@RemoteBrowserActivity, 24), 0) }
        val cur = TextView(this).apply { textSize = 15f; setTextColor(getColor(R.color.text)); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        val stat = TextView(this).apply { textSize = 13f; setTextColor(getColor(R.color.text_dim)) }
        box.addView(cur); box.addView(bar, LinearLayout.LayoutParams(-1, Ui.dp(this, 16)).apply { topMargin = Ui.dp(this@RemoteBrowserActivity, 8); bottomMargin = Ui.dp(this@RemoteBrowserActivity, 6) }); box.addView(stat)
        val dlg = AlertDialog.Builder(this, R.style.DialogTheme).setTitle(title).setView(box).setCancelable(false).setNegativeButton("Cancel", null).create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { pr.cancelled = true; (it as TextView).text = "Cancelling…"; it.isEnabled = false }
        val t0 = SystemClock.elapsedRealtime()
        val ticker = object : Runnable {
            override fun run() {
                cur.text = pr.current
                bar.progress = if (pr.total > 0) (pr.done * 1000 / pr.total).toInt().coerceIn(0, 1000) else 0
                val secs = ((SystemClock.elapsedRealtime() - t0) / 1000.0).coerceAtLeast(0.5)
                stat.text = Util.size(pr.done) + (if (pr.total > 0) " of " + Util.size(pr.total) else "") + "  •  " + Util.size((pr.done / secs).toLong()) + "/s"
                ui.postDelayed(this, 300)
            }
        }
        ui.post(ticker)
        try { startForegroundService(Intent(this, com.mbclone.tvfm.OpService::class.java).putExtra("text", "$title…")) } catch (_: Throwable) { }
        Thread {
            var err: String? = null
            try { work(pr) } catch (e: CancelledException) { err = "Cancelled" } catch (e: Throwable) { err = Ops.explain(e) }
            ui.post {
                ui.removeCallbacks(ticker); dlg.dismiss(); busy = false
                try { stopService(Intent(this, com.mbclone.tvfm.OpService::class.java)) } catch (_: Throwable) { }
                after(pr, err)
            }
        }.start()
    }

    // ---------- Download ----------

    private fun pickFolder(start: File, cb: (File) -> Unit) {
        val subs = (start.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") } ?: emptyList()).sortedBy { it.name.lowercase() }
        val up = start.parentFile
        val labels = arrayListOf("✓ Save here:  ${start.path}")
        if (up != null && start.path != Environment.getExternalStorageDirectory().parent) labels.add("⬆ Up one folder")
        val hasUp = labels.size == 2
        labels.addAll(subs.map { it.name + "/" })
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Choose where to save").setItems(labels.toTypedArray()) { _, i ->
            when {
                i == 0 -> cb(start)
                hasUp && i == 1 -> pickFolder(up!!, cb)
                else -> pickFolder(subs[i - (if (hasUp) 2 else 1)], cb)
            }
        }.setNegativeButton("Cancel", null).showTv()
    }

    private fun download(items: List<REntry>) {
        val last = getSharedPreferences("remote", MODE_PRIVATE).getString("dl", null)?.let { File(it) }
            ?: Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        pickFolder(if (last.isDirectory) last else Environment.getExternalStorageDirectory()) { dest ->
            getSharedPreferences("remote", MODE_PRIVATE).edit().putString("dl", dest.path).apply()
            if (!Fs.canWrite(this, dest)) { Util.toast(this, "Cannot write to ${dest.path}. Choose another folder."); return@pickFolder }
            val touched = ArrayList<String>()
            runTransfer("Downloading", { pr ->
                val f = fs!!
                items.forEach { pr.total += if (it.isDir) 0 else it.size }
                fun get(e: REntry, dir: File) {
                    if (pr.cancelled) throw CancelledException()
                    if (e.isDir) {
                        val d = Ops.uniqueName(dir, e.name, true)
                        Fs.mkdirs(applicationContext, d)
                        val kids = f.list(e.path)
                        kids.forEach { if (!it.isDir) pr.total += it.size }
                        kids.forEach { get(it, d) }
                    } else {
                        pr.current = e.name
                        val target = Ops.uniqueName(dir, safeName(e.name), false)
                        val base = pr.done
                        var ok = false
                        try {
                            Fs.openOut(applicationContext, target).use { out ->
                                f.download(e, out) { n -> if (pr.cancelled) throw CancelledException(); pr.done = base + n }
                            }
                            if (e.size > 0 && target.exists() && target.length() != e.size) throw java.io.IOException("Download incomplete (${target.length()} of ${e.size} bytes)")
                            touched.add(target.path); ok = true
                        } finally { if (!ok) Fs.delete(applicationContext, target) }
                    }
                }
                items.forEach { get(it, dest) }
            }) { _, err ->
                android.media.MediaScannerConnection.scanFile(this, touched.take(300).toTypedArray(), null, null)
                if (err == null) Util.toast(this, "Saved to ${dest.path}") else error("Download", Exception(err))
                selected.clear(); selectMode = false; render()
            }
        }
    }

    /** Removes characters that FAT/NTFS drives refuse. */
    private fun safeName(n: String) = n.replace(Regex("[\\\\/:*?\"<>|]"), "_")

    // ---------- Upload ----------

    private fun upload() {
        val files = AppClip.files.filter { it.exists() }
        if (busy) { Util.toast(this, "Please wait, another transfer is running"); return }
        if (files.isEmpty()) {
            AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Nothing to upload")
                .setMessage("Go back to the main file list, highlight files, press Copy, then open this connection and press Upload.")
                .setPositiveButton("OK", null).showTv(); return
        }
        val dir = stack.last().first
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Upload ${files.size} item(s) here?")
            .setMessage(files.take(6).joinToString("\n") { it.name } + if (files.size > 6) "\n…" else "")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Upload") { _, _ ->
                runTransfer("Uploading", { pr ->
                    val f = fs!!
                    files.forEach { pr.total += Ops.sizeOf(it) }
                    fun put(local: File, to: String) {
                        if (pr.cancelled) throw CancelledException()
                        if (local.isDirectory) {
                            val newDir = f.mkdir(to, local.name)
                            local.listFiles()?.forEach { put(it, newDir) }
                        } else {
                            pr.current = local.name
                            val base = pr.done
                            f.upload(to, local.name, local) { n -> if (pr.cancelled) throw CancelledException(); pr.done = base + n }
                            pr.done = base + local.length()
                        }
                    }
                    files.forEach { put(it, dir) }
                }) { _, err -> if (err == null) Util.toast(this, "Upload finished") else error("Upload", Exception(err)); reload() }
            }.showTv()
    }

    // ---------- Open ----------

    private fun openFile(e: REntry) {
        val cache = File(cacheDir, "remote").also { it.mkdirs(); it.listFiles()?.forEach { f -> f.delete() } }
        val local = File(cache, safeName(e.name))
        runTransfer("Opening ${e.name}", { pr ->
            pr.total = e.size; pr.current = e.name
            Fs.openOut(applicationContext, local).use { out -> fs!!.download(e, out) { n -> if (pr.cancelled) throw CancelledException(); pr.done = n } }
        }) { _, err ->
            if (err != null) { if (err != "Cancelled") error("Cannot open", Exception(err)); return@runTransfer }
            when (Util.kindOf(local, false)) {
                Kind.VIDEO, Kind.AUDIO -> startActivity(Intent(this, PlayerActivity::class.java).putStringArrayListExtra("paths", arrayListOf(local.path)).putExtra("index", 0))
                Kind.IMAGE -> startActivity(Intent(this, ImageViewerActivity::class.java).putStringArrayListExtra("paths", arrayListOf(local.path)).putExtra("index", 0))
                else -> if (Util.ext(local.name) == "pdf") startActivity(Intent(this, com.mbclone.tvfm.PdfViewerActivity::class.java).putExtra("path", local.path))
                    else if (com.mbclone.tvfm.Office.kindOf(local.name) != null) startActivity(Intent(this, com.mbclone.tvfm.OfficeActivity::class.java).putExtra("path", local.path))
                    else if (Util.ext(local.name) in setOf("txt", "log", "json", "xml", "srt", "csv", "md", "ini", "conf", "cfg")) startActivity(Intent(this, TextEditorActivity::class.java).putExtra("path", local.path)) else Util.open(this, local)
            }
        }
    }

    // ---------- Folder / rename / delete ----------

    private fun input(title: String, initial: String, ok: String, done: (String) -> Unit) {
        val et = EditText(this).apply { setText(initial); setSingleLine(true); setTextColor(getColor(R.color.text)); setPadding(Ui.dp(this@RemoteBrowserActivity, 24), Ui.dp(this@RemoteBrowserActivity, 14), Ui.dp(this@RemoteBrowserActivity, 24), Ui.dp(this@RemoteBrowserActivity, 14)) }
        val d = AlertDialog.Builder(this, R.style.DialogTheme).setTitle(title).setView(et).setNegativeButton("Cancel", null)
            .setPositiveButton(ok) { _, _ -> done(et.text.toString().trim()) }.create()
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE); d.show(); et.selectAll()
    }

    private fun newFolder() {
        input("New folder", "New folder", "Create") { n ->
            if (n.isEmpty() || n.contains('/')) return@input
            bg.execute { try { fs!!.mkdir(stack.last().first, n); ui.post { reload() } } catch (e: Throwable) { ui.post { error("Cannot create folder", e) } } }
        }
    }

    private fun rename(e: REntry) {
        input("Rename", e.name, "Rename") { n ->
            if (n.isEmpty() || n == e.name || n.contains('/')) return@input
            bg.execute { try { fs!!.rename(e, n); ui.post { selected.clear(); reload() } } catch (ex: Throwable) { ui.post { error("Cannot rename", ex) } } }
        }
    }

    private fun delete(items: List<REntry>) {
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Delete ${items.size} item(s) on ${conn.name}?")
            .setMessage(items.take(8).joinToString("\n") { it.name } + "\n\nThis is done on the server" + " and cannot be undone.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                bg.execute {
                    var bad = ""
                    items.forEach { try { fs!!.delete(it) } catch (e: Throwable) { bad += "${it.name} — ${Ops.explain(e)}\n" } }
                    ui.post { selected.clear(); selectMode = false; reload(); if (bad.isNotEmpty()) error("Some items were not deleted", Exception(bad)) }
                }
            }.showTv()
    }
}
