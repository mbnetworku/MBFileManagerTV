package com.mbclone.tvfm

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Low-level writing helpers.
 *
 * Normal case: plain java.io.File works. On some TVs/Android versions a USB stick or SD card refuses plain
 * writes; then we use a folder grant from the system file picker (Storage Access Framework, "SAF")
 * that the user gives once per drive. Every write below tries plain File first and falls back to SAF.
 */
object Fs {
    private const val PREFS = "saf_grants"

    // ---------- SAF grants (one per removable drive) ----------

    fun saveGrant(ctx: Context, volumeRoot: File, tree: Uri) {
        try {
            ctx.contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: Throwable) { }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(volumeRoot.path, tree.toString()).apply()
    }

    private fun grantFor(ctx: Context, volumeRoot: File): Uri? {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(volumeRoot.path, null) ?: return null
        val uri = Uri.parse(s)
        // Make sure the system still honours the grant (it is lost if the user revokes it).
        val ok = ctx.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        return if (ok) uri else null
    }

    /** True if the picked folder is the very top of a drive (needed so we can reach every path on it). */
    fun isTreeRoot(tree: Uri): Boolean = try {
        DocumentsContract.getTreeDocumentId(tree).endsWith(":")
    } catch (_: Throwable) { false }

    // ---------- Can we write here? ----------

    /** Really tries to create (and remove) a tiny file; this is the only reliable test on removable drives. */
    fun canWritePlain(dir: File): Boolean {
        if (!dir.isDirectory) return false
        val probe = File(dir, ".mbfm_probe_" + System.nanoTime())
        return try {
            val ok = probe.createNewFile()
            probe.delete()
            ok
        } catch (_: IOException) { false } catch (_: SecurityException) { false }
    }

    /** Plain write works, or we hold a SAF grant that covers this folder. */
    fun canWrite(ctx: Context, dir: File): Boolean = canWritePlain(dir) || docFor(ctx, dir, false) != null

    // ---------- SAF path walking ----------

    /** Finds (optionally creates) the DocumentFile for a path on a drive we hold a grant for. */
    fun docFor(ctx: Context, f: File, create: Boolean): DocumentFile? {
        val vol = Volumes.of(ctx, f) ?: return null
        val tree = grantFor(ctx, vol.root) ?: return null
        var cur = DocumentFile.fromTreeUri(ctx, tree) ?: return null
        val rel = f.absolutePath.removePrefix(vol.root.path).trim('/')
        if (rel.isEmpty()) return cur
        for (seg in rel.split('/')) {
            val next = cur.findFile(seg)
            cur = when {
                next != null -> next
                create -> cur.createDirectory(seg) ?: return null
                else -> return null
            }
        }
        return cur
    }

    private fun mimeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    // ---------- Operations (File first, SAF second) ----------

    fun mkdirs(ctx: Context, dir: File): Boolean {
        if (dir.isDirectory) return true
        if (dir.mkdirs() || dir.isDirectory) return true
        return docFor(ctx, dir, true)?.isDirectory == true
    }

    /** Opens a stream to write a new file, creating it. Caller must close it. */
    fun openOut(ctx: Context, file: File): OutputStream {
        try {
            return FileOutputStream(file)
        } catch (e: IOException) {
            val parent = file.parentFile ?: throw e
            val pd = docFor(ctx, parent, true) ?: throw e
            if (pd.findFile(file.name) != null) throw IOException("Destination already exists; refusing an unsafe replacement")
            val created = pd.createFile(mimeFor(file.name), file.name) ?: throw e
            // Some providers add an extension to the name; put it back if so.
            if (created.name != file.name) created.renameTo(file.name)
            return ctx.contentResolver.openOutputStream(created.uri, "wt") ?: throw e
        }
    }

    fun delete(ctx: Context, f: File): Boolean {
        if (!f.exists()) return true
        if (f.deleteRecursively()) return true
        return docFor(ctx, f, false)?.delete() == true || !f.exists()
    }

    fun rename(ctx: Context, f: File, newName: String): Boolean {
        val target = File(f.parentFile, newName)
        if (f.renameTo(target)) return true
        return docFor(ctx, f, false)?.renameTo(newName) == true
    }

    fun setModified(f: File, time: Long) { try { f.setLastModified(time) } catch (_: Throwable) { } }
}
