package com.mbclone.tvfm

import android.content.Context
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.concurrent.Executors

/** One thing sitting in the recycle bin. */
data class TrashItem(val stored: File, val meta: File, val original: String, val deletedAt: Long)

/**
 * A simple recycle bin. "Deleting" moves the item into a hidden folder on the same drive
 * (instant, no copying) and remembers where it came from so it can be restored.
 */
object Trash {
    private const val DIR = ".mbfm_trash"

    private fun dirFor(ctx: Context, f: File): File {
        val root = Volumes.of(ctx, f)?.root ?: android.os.Environment.getExternalStorageDirectory()
        return File(root, DIR)
    }

    /** Moves a file or folder into the bin. Returns false if it could not (caller can offer permanent delete). */
    fun put(ctx: Context, f: File): Boolean {
        return try {
            val dir = dirFor(ctx, f)
            if (!Fs.mkdirs(ctx, dir)) return false
            val id = System.currentTimeMillis().toString() + "_" + f.name
            val target = File(dir, id)
            if (!f.renameTo(target)) return false
            File(dir, "$id.meta").writeText(f.absolutePath)
            true
        } catch (_: Throwable) { false }
    }

    fun list(ctx: Context): List<TrashItem> {
        val out = ArrayList<TrashItem>()
        for (v in Volumes.list(ctx)) {
            val dir = File(v.root, DIR)
            dir.listFiles()?.filter { !it.name.endsWith(".meta") }?.forEach { stored ->
                val meta = File(dir, stored.name + ".meta")
                val orig = try { meta.readText() } catch (_: Throwable) { File(v.root, "Restored/" + stored.name.substringAfter('_')).path }
                out.add(TrashItem(stored, meta, orig, stored.name.substringBefore('_').toLongOrNull() ?: stored.lastModified()))
            }
        }
        return out.sortedByDescending { it.deletedAt }
    }

    /** Puts an item back where it came from (renamed with "(1)" if something is there now). */
    fun restore(ctx: Context, t: TrashItem): Boolean {
        val orig = File(t.original)
        val parent = orig.parentFile ?: return false
        if (!Fs.mkdirs(ctx, parent)) return false
        val target = if (orig.exists()) Ops.uniqueName(parent, orig.name, t.stored.isDirectory) else orig
        if (!t.stored.renameTo(target)) return false
        t.meta.delete()
        return true
    }

    fun erase(ctx: Context, t: TrashItem): Boolean {
        val ok = Fs.delete(ctx, t.stored)
        if (ok) t.meta.delete()
        return ok
    }
}

/** Screen that lists the recycle bin with Restore / Delete forever / Empty. */
class TrashActivity : AppCompatActivity() {
    private lateinit var scr: Ui.Screen
    private val adapter by lazy { RowAdapter(this) }
    private var items: List<TrashItem> = emptyList()
    private val bg = Executors.newSingleThreadExecutor()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        scr = Ui.screen(this, "Trash")
        scr.hint.text = "Deleted items wait here until you restore them or empty the trash. Press OK on an item."
        scr.bar.addView(Ui.button(this, "Restore all") { restoreAll() })
        scr.bar.addView(Ui.button(this, "Empty trash") { emptyAll() })
        scr.bar.addView(Ui.button(this, "Close") { finish() })
        scr.list.adapter = adapter
        scr.list.setOnItemClickListener { _, _, p, _ -> itemDialog(items[p]) }
        setContentView(scr.root)
        reload()
    }

    private fun reload() {
        bg.execute {
            val l = Trash.list(this)
            runOnUiThread {
                items = l
                adapter.rows = l.map {
                    Row(File(it.original).name, "from " + (File(it.original).parent ?: ""),
                        Util.date(it.deletedAt) + if (it.stored.isFile) "\n" + Util.size(it.stored.length()) else "")
                }
                scr.hint.text = if (l.isEmpty()) "The trash is empty." else "${l.size} item(s). Press OK on an item to restore or delete it."
                if (l.isNotEmpty()) scr.list.requestFocus()
            }
        }
    }

    private fun itemDialog(t: TrashItem) {
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle(File(t.original).name)
            .setItems(arrayOf("Restore", "Delete forever", "Cancel")) { _, i ->
                when (i) {
                    0 -> { if (!Trash.restore(this, t)) Util.toast(this, "Could not restore"); reload() }
                    1 -> { Trash.erase(this, t); reload() }
                }
            }.showTv()
    }

    private fun restoreAll() {
        val l = items
        bg.execute { var bad = 0; l.forEach { if (!Trash.restore(this, it)) bad++ }
            runOnUiThread { if (bad > 0) Util.toast(this, "$bad item(s) could not be restored"); reload() } }
    }

    private fun emptyAll() {
        if (items.isEmpty()) return
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Empty the trash?")
            .setMessage("${items.size} item(s) will be deleted forever.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Empty") { _, _ ->
                val l = items
                bg.execute { l.forEach { Trash.erase(this, it) }; runOnUiThread { reload() } }
            }.showTv()
    }
}
