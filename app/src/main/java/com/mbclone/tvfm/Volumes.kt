package com.mbclone.tvfm

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File

/** One storage place the user can open: the built-in storage, a USB stick or an SD card. */
data class Volume(val root: File, val label: String, val removable: Boolean)

/** Finds all storage volumes that are mounted right now (built-in, USB, SD). */
object Volumes {

    fun list(ctx: Context): List<Volume> {
        val result = ArrayList<Volume>()
        val seen = HashSet<String>()

        // 1) The built-in storage.
        val internal = Environment.getExternalStorageDirectory()
        result.add(Volume(internal, "Internal storage", false))
        seen.add(internal.path)

        // 2) Friendly names the system knows for each volume, keyed by the volume's id (like 1A2B-3C4D).
        val names = HashMap<String, String>()
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                val sm = ctx.getSystemService(Context.STORAGE_SERVICE) as StorageManager
                for (v in sm.storageVolumes) {
                    val uuid = v.uuid ?: continue
                    names[uuid.uppercase()] = v.getDescription(ctx)
                }
            }
        } catch (_: Throwable) { }

        // 3) Removable volumes: derive their top folder from the app's own per-volume folders.
        val candidates = ArrayList<File>()
        try {
            for (d in ctx.getExternalFilesDirs(null)) {
                if (d == null) continue
                val p = d.absolutePath
                val i = p.indexOf("/Android/data")
                if (i > 0) candidates.add(File(p.substring(0, i)))
            }
        } catch (_: Throwable) { }
        // Also look straight in /storage, in case the system hides a volume from the call above.
        try {
            File("/storage").listFiles()?.forEach { f ->
                if (f.isDirectory && Regex("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}|[0-9A-Fa-f-]{16,}").matches(f.name) && f.canRead()) candidates.add(f)
            }
        } catch (_: Throwable) { }

        for (c in candidates) {
            if (c.path in seen) continue
            // Skip folders that are really just the internal storage under another name.
            if (c.path.startsWith("/storage/emulated") || c.path == internal.path) continue
            if (c.list() == null) continue            // not readable → not a usable volume
            seen.add(c.path)
            val name = names[c.name.uppercase()]
            result.add(Volume(c, name ?: "USB / SD (${c.name})", true))
        }
        return result
    }

    /** The volume that contains this path, if any. */
    fun of(ctx: Context, f: File): Volume? {
        val p = f.absolutePath
        return list(ctx).filter { p == it.root.path || p.startsWith(it.root.path + "/") }
            .maxByOrNull { it.root.path.length }
    }
}
