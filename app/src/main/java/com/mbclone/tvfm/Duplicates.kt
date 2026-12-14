package com.mbclone.tvfm

import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Finds files that are exact copies of each other. Quick pass by size, then a check of the first part of
 * the file, then a full checksum, so only true duplicates are listed.
 */
class DuplicatesActivity : AppCompatActivity() {
    private lateinit var scr: Ui.Screen
    private val adapter by lazy { RowAdapter(this) }
    private val bg = Executors.newSingleThreadExecutor()
    private var groups: List<List<File>> = emptyList()
    private val marked = HashSet<String>()
    @Volatile private var stop = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        scr = Ui.screen(this, "Duplicate finder")
        scr.bar.addView(Ui.button(this, "Mark extra copies") { markExtras() })
        scr.bar.addView(Ui.button(this, "Delete marked") { deleteMarked() })
        scr.bar.addView(Ui.button(this, "Close") { finish() })
        scr.list.adapter = adapter
        // OK on a file ticks/unticks it; the first copy in each group is never ticked automatically.
        scr.list.setOnItemClickListener { _, _, p, _ ->
            val f = adapter.rows[p].tag as? File ?: return@setOnItemClickListener
            if (!marked.add(f.path)) marked.remove(f.path)
            render()
            scr.list.setSelection(p)
        }
        setContentView(scr.root)
        scan(intent.getStringExtra("root") ?: android.os.Environment.getExternalStorageDirectory().path)
    }

    override fun onDestroy() { stop = true; super.onDestroy() }

    private fun scan(rootPath: String) {
        scr.hint.text = "Scanning $rootPath …"
        bg.execute {
            val bySize = HashMap<Long, MutableList<File>>()
            var seen = 0
            fun walk(d: File) {
                if (stop) return
                val kids = d.listFiles() ?: return
                for (k in kids) {
                    if (stop) return
                    if (k.name.startsWith(".")) continue
                    if (k.isDirectory) { if (!Ops.isLink(k) && k.name != "Android") walk(k) }
                    else if (k.length() > 0) {
                        bySize.getOrPut(k.length()) { ArrayList() }.add(k)
                        if (++seen % 300 == 0) runOnUiThread { scr.hint.text = "Scanning… $seen files looked at" }
                    }
                }
            }
            walk(File(rootPath))
            val result = ArrayList<List<File>>()
            var n = 0
            for ((_, same) in bySize) {
                if (stop) return@execute
                if (same.size < 2) continue
                // Step 1: group by a checksum of the first 64 KB (cheap).
                val byHead = same.groupBy { hash(it, 64 * 1024) }.filterKeys { it != null }.values.filter { it.size > 1 }
                for (g in byHead) {
                    // Step 2: confirm with a checksum of the whole file.
                    val byFull = g.groupBy { hash(it, Long.MAX_VALUE) }.filterKeys { it != null }.values.filter { it.size > 1 }
                    result.addAll(byFull)
                }
                if (++n % 20 == 0) runOnUiThread { scr.hint.text = "Comparing files… ${result.size} group(s) so far" }
            }
            result.sortByDescending { it[0].length() * (it.size - 1) }
            runOnUiThread { groups = result; marked.clear(); render() }
        }
    }

    private fun hash(f: File, limit: Long): String? = try {
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(64 * 1024)
        var left = limit
        FileInputStream(f).use { ins ->
            while (left > 0) {
                val r = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (r < 0) break
                md.update(buf, 0, r); left -= r
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Throwable) { null }

    private fun render() {
        val rows = ArrayList<Row>()
        var waste = 0L
        groups.forEachIndexed { i, g ->
            rows.add(Row("Group ${i + 1}: ${g.size} copies of ${Util.size(g[0].length())}", header = true))
            waste += g[0].length() * (g.size - 1)
            g.forEach { f -> rows.add(Row(f.name, f.parent ?: "", Util.date(f.lastModified()), checked = marked.contains(f.path), tag = f)) }
        }
        adapter.rows = rows
        scr.hint.text = if (groups.isEmpty()) "No duplicate files found." else
            "${groups.size} group(s); extra copies waste ${Util.size(waste)}. OK ticks a file. ${marked.size} marked."
        if (rows.isNotEmpty()) scr.list.requestFocus()
    }

    private fun markExtras() {
        marked.clear()
        groups.forEach { g -> g.drop(1).forEach { marked.add(it.path) } }   // keep the first of each group
        render()
    }

    private fun deleteMarked() {
        if (marked.isEmpty()) { Util.toast(this, "Nothing is marked. Use \"Mark extra copies\" or press OK on files."); return }
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Delete ${marked.size} file(s)?")
            .setMessage("They go to the Trash, so you can restore them.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                val files = marked.map { File(it) }
                bg.execute {
                    files.forEach { Trash.put(this, it) }
                    runOnUiThread {
                        groups = groups.map { g -> g.filter { it.exists() } }.filter { it.size > 1 }
                        marked.clear(); render()
                    }
                }
            }.showTv()
    }
}
