package com.mbclone.tvfm

import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import me.zhanghai.android.libarchive.ArchiveException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** Thrown when an archive needs a password (or the one given was wrong). */
class PasswordNeeded(msg: String) : IOException(msg)

/**
 * Archive reading by libarchive, the native (C) engine behind most Linux/BSD archive tools.
 * One engine handles ZIP (also password-protected), RAR and RAR5, 7z, TAR, TAR.GZ/BZ2/XZ/ZST and single .gz/.bz2/.xz files.
 */
object Archives {
    data class Item(val name: String, val size: Long, val isDir: Boolean)

    private val extensions = listOf(
        ".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst", ".tgz", ".tbz2", ".tbz", ".txz", ".tar",
        ".zip", ".rar", ".7z", ".gz", ".bz2", ".xz", ".zst", ".lz4", ".iso", ".cab", ".cpio", ".jar"
    )

    fun isArchive(name: String): Boolean = extensions.any { name.lowercase().endsWith(it) }

    /** Name for the folder an archive extracts into: "movie.tar.gz" → "movie". */
    fun baseName(name: String): String {
        val n = name.lowercase()
        for (e in extensions) if (n.endsWith(e)) return name.substring(0, name.length - e.length).ifEmpty { "extracted" }
        return name
    }

    private fun looksLikePassword(m: String?) =
        m != null && Regex("passphrase|password|decrypt|encrypt", RegexOption.IGNORE_CASE).containsMatchIn(m)

    /** Opens the archive with every format and filter switched on; the caller must call [close]. */
    private fun open(f: File, pw: String?): Long {
        val a = Archive.readNew()
        try {
            Archive.setCharset(a, "UTF-8".toByteArray())
            Archive.readSupportFilterAll(a)
            Archive.readSupportFormatAll(a)
            Archive.readSupportFormatRaw(a)                       // lets a lone .gz/.bz2/.xz file be unpacked
            if (!pw.isNullOrEmpty()) Archive.readAddPassphrase(a, pw.toByteArray())
            Archive.readOpenFileName(a, f.path.toByteArray(), 128 * 1024)
            return a
        } catch (e: ArchiveException) {
            close(a)
            if (looksLikePassword(e.message)) throw PasswordNeeded("Password needed")
            throw IOException(e.message ?: "Cannot open this archive")
        }
    }

    private fun close(a: Long) {
        try { Archive.readClose(a) } catch (_: Throwable) { }
        try { Archive.readFree(a) } catch (_: Throwable) { }
    }

    private fun nameOf(e: Long): String =
        ArchiveEntry.pathnameUtf8(e) ?: ArchiveEntry.pathname(e)?.let { String(it) } ?: ""

    private fun isDir(e: Long) = (ArchiveEntry.filetype(e) and ArchiveEntry.AE_IFMT) == ArchiveEntry.AE_IFDIR
    private fun isFile(e: Long) = (ArchiveEntry.filetype(e) and ArchiveEntry.AE_IFMT) == ArchiveEntry.AE_IFREG

    // ---------- Does it need a password? ----------

    fun needsPassword(f: File): Boolean {
        var a = 0L
        return try {
            a = open(f, null)
            var e = Archive.readNextHeader(a)
            var n = 0
            while (e != 0L && n++ < 50) e = Archive.readNextHeader(a)
            Archive.readHasEncryptedEntries(a) == 1
        } catch (_: PasswordNeeded) { true
        } catch (e: ArchiveException) { looksLikePassword(e.message)
        } catch (_: Throwable) { false
        } finally { if (a != 0L) close(a) }
    }

    // ---------- Listing ----------

    fun list(f: File, pw: String?, limit: Int = 5000): List<Item> {
        val out = ArrayList<Item>()
        val a = open(f, pw)
        try {
            var e = Archive.readNextHeader(a)
            while (e != 0L && out.size < limit) {
                val dir = isDir(e)
                out.add(Item(if (isRaw(a)) baseName(f.name) else nameOf(e), if (dir) 0 else ArchiveEntry.size(e), dir))
                e = Archive.readNextHeader(a)
            }
        } catch (e: ArchiveException) {
            if (looksLikePassword(e.message)) throw PasswordNeeded("Password needed")
            throw IOException(e.message ?: "Cannot read this archive")
        } finally { close(a) }
        return out
    }

    /** True for a bare compressed file (like notes.txt.gz): libarchive then gives it the generic name "data". */
    private fun isRaw(a: Long) = (Archive.format(a) and 0xff0000) == Archive.FORMAT_RAW

    // ---------- Extracting ----------

    /** Extracts everything into [dest]. Progress and cancel go through [ops]. */
    fun extract(ops: Ops, st: OpState, f: File, dest: File, pw: String?) {
        Fs.mkdirs(ops.context, dest)
        // First pass only reads names and sizes so the progress bar knows the total (skipped for huge archives).
        if (f.length() < 300L * 1024 * 1024) {
            try { st.totalBytes = list(f, pw, Int.MAX_VALUE).filter { !it.isDir }.sumOf { it.size.coerceAtLeast(0) } } catch (p: PasswordNeeded) { throw p } catch (_: Throwable) { }
        }
        val a = open(f, pw)
        val direct = ByteBuffer.allocateDirect(256 * 1024)
        val tmp = ByteArray(256 * 1024)
        try {
            var e = Archive.readNextHeader(a)
            while (e != 0L) {
                ops.checkCancel()
                val dir = isDir(e)
                val raw = isRaw(a)
                // Only plain files and folders are written; links, devices and the like are skipped for safety.
                if (dir || isFile(e)) {
                    val name = if (raw) baseName(f.name) else nameOf(e)
                    val time = if (ArchiveEntry.mtimeIsSet(e)) ArchiveEntry.mtime(e) * 1000 else 0
                    ops.writeEntry(dest, name, time, dir) { out ->
                        try {
                            while (true) {
                                direct.clear()
                                Archive.readData(a, direct)
                                val n = direct.position()
                                if (n == 0) break                              // end of this entry
                                direct.flip(); direct.get(tmp, 0, n)
                                out.write(tmp, 0, n)
                            }
                        } catch (x: ArchiveException) {
                            if (looksLikePassword(x.message)) throw PasswordNeeded("Wrong password or password needed")
                            throw IOException(x.message ?: "Cannot unpack this entry")
                        }
                    }
                }
                e = Archive.readNextHeader(a)
            }
        } catch (x: ArchiveException) {
            if (looksLikePassword(x.message)) throw PasswordNeeded("Wrong password or password needed")
            throw IOException(x.message ?: "The archive is damaged")
        } finally { close(a) }
        ops.flush()
    }
}
