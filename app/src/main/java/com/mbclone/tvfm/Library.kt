package com.mbclone.tvfm

import android.content.Context
import android.provider.MediaStore
import java.io.File

/** The ready-made views: all pictures, all videos, recent files... gathered from every folder at once. */
enum class Lib(val title: String) {
    RECENT("Recent"), FAVORITES("Favorites"), IMAGES("Images"), VIDEO("Videos"), AUDIO("Audio"),
    DOCS("Documents"), LARGE("Large files"), WEEK("This week")
}

object Library {
    private val docExts = listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "txt", "csv", "rtf")

    // ---------- Favorites (starred files and folders, kept in the app's own settings) ----------

    private fun favPrefs(c: Context) = c.getSharedPreferences("main", Context.MODE_PRIVATE)
    fun favorites(c: Context): Set<String> = favPrefs(c).getStringSet("fav", emptySet()) ?: emptySet()
    fun isFav(c: Context, f: File) = favorites(c).contains(f.path)
    fun toggleFav(c: Context, f: File): Boolean {
        val s = HashSet(favorites(c))
        val now = if (s.contains(f.path)) { s.remove(f.path); false } else { s.add(f.path); true }
        favPrefs(c).edit().putStringSet("fav", s).apply()
        return now
    }

    // ---------- Queries (the system's media index is much faster than walking every folder) ----------

    private fun selection(lib: Lib): Pair<String, Array<String>?> {
        val now = System.currentTimeMillis() / 1000
        val notHidden = "${MediaStore.Files.FileColumns.DATA} NOT LIKE '%/.%' AND ${MediaStore.Files.FileColumns.DATA} NOT LIKE '%/Android/%' AND ${MediaStore.Files.FileColumns.SIZE} > 0"
        val t = MediaStore.Files.FileColumns.MEDIA_TYPE
        return when (lib) {
            Lib.IMAGES -> "$t = ${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE} AND $notHidden" to null
            Lib.VIDEO -> "$t = ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO} AND $notHidden" to null
            Lib.AUDIO -> "$t = ${MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO} AND $notHidden" to null
            Lib.DOCS -> "(" + docExts.joinToString(" OR ") { "${MediaStore.Files.FileColumns.DATA} LIKE '%.$it'" } + ") AND $notHidden" to null
            Lib.RECENT -> "${MediaStore.Files.FileColumns.DATE_MODIFIED} > ${now - 30 * 86400} AND $notHidden" to null
            Lib.WEEK -> "${MediaStore.Files.FileColumns.DATE_MODIFIED} > ${now - 7 * 86400} AND $notHidden" to null
            Lib.LARGE -> "${MediaStore.Files.FileColumns.SIZE} > ${100L * 1024 * 1024} AND $notHidden" to null
            Lib.FAVORITES -> "" to null
        }
    }

    fun query(c: Context, lib: Lib, limit: Int = 3000): List<Entry> {
        if (lib == Lib.FAVORITES) {
            return favorites(c).map { File(it) }.filter { it.exists() }
                .map { Entry(it, it.isDirectory, if (it.isDirectory) 0 else it.length(), it.lastModified(), it.parent) }
                .sortedBy { it.file.name.lowercase() }
        }
        val out = ArrayList<Entry>()
        try {
            val (sel, args) = selection(lib)
            val order = if (lib == Lib.LARGE) "${MediaStore.Files.FileColumns.SIZE} DESC" else "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
            c.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.Files.FileColumns.DATA, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.DATE_MODIFIED),
                sel, args, order
            )?.use { cur ->
                while (cur.moveToNext()) {
                    if (out.size >= limit) break
                    val path = cur.getString(0) ?: continue
                    val f = File(path)
                    if (!f.exists()) continue                           // the index can be a little behind
                    out.add(Entry(f, false, cur.getLong(1), cur.getLong(2) * 1000, f.parent))
                }
            }
        } catch (_: Throwable) { }
        return out
    }

    /** How many items a view holds, for the little "12 items" under its name. */
    fun count(c: Context, lib: Lib): Int {
        if (lib == Lib.FAVORITES) return favorites(c).count { File(it).exists() }
        return try {
            val (sel, args) = selection(lib)
            c.contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.Files.FileColumns._ID), sel, args, null)?.use { it.count } ?: 0
        } catch (_: Throwable) { 0 }
    }

    fun countText(n: Int) = when (n) { 0 -> "empty"; 1 -> "1 item"; else -> "$n items" }
}
