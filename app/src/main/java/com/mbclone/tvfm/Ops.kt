package com.mbclone.tvfm

import android.content.Context
import android.media.MediaScannerConnection
import android.os.StatFs
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** What to do when a file with the same name already exists in the destination. */
enum class Conflict { KEEP_BOTH, REPLACE, SKIP }

/** Live state of a running operation; the progress dialog reads it. */
class OpState {
    @Volatile var cancelled = false
    @Volatile var title = ""
    @Volatile var current = ""
    @Volatile var doneBytes = 0L
    @Volatile var totalBytes = 0L
    @Volatile var doneItems = 0
    val errors = ArrayList<String>()           // "name — reason" for every item that failed
    val touched = ArrayList<String>()          // paths created/changed, for the gallery re-scan
}

class CancelledException : IOException("Cancelled")

/**
 * The engine behind copy, move, delete, zip and unzip. It runs on a background thread.
 * Principles: never lose data (a move deletes the source only after the copy was verified),
 * never leave half-written files behind, and always tell the user which item failed and why.
 */
class Ops(private val ctx: Context, private val st: OpState) {
    val context: Context get() = ctx
    val state: OpState get() = st

    private val buf = ByteArray(256 * 1024)
    private var lastTick = 0L
    var onTick: (() -> Unit)? = null

    private fun tick(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (force || now - lastTick > 120) { lastTick = now; onTick?.invoke() }
    }

    private fun check() { if (st.cancelled) throw CancelledException() }

    // ---------- Helpers ----------

    companion object {
        fun sizeOf(f: File): Long {
            if (!f.isDirectory) return f.length()
            var n = 0L
            f.listFiles()?.forEach { n += if (isLink(it)) 0 else sizeOf(it) }
            return n
        }

        /** A symlink pointing elsewhere; we never follow those (avoids endless loops). */
        fun isLink(f: File): Boolean = try {
            f.canonicalPath != File(f.parentFile?.canonicalFile, f.name).path
        } catch (_: IOException) { true }

        /** "name (1).ext", "name (2).ext"... first one that does not exist yet. */
        fun uniqueName(dir: File, name: String, isDir: Boolean): File {
            var f = File(dir, name)
            if (!f.exists()) return f
            val ext = if (isDir || !name.contains('.')) "" else "." + name.substringAfterLast('.')
            val base = if (ext.isEmpty()) name else name.substringBeforeLast('.')
            var i = 1
            while (true) {
                f = File(dir, "$base ($i)$ext")
                if (!f.exists()) return f
                i++
            }
        }

        /** True if "inner" is the same as or inside "outer". */
        fun isInside(outer: File, inner: File): Boolean {
            val o = outer.canonicalPath
            val i = inner.canonicalPath
            return i == o || i.startsWith(o + "/")
        }

        /** Free bytes on the volume that holds this folder. */
        fun freeSpace(dir: File): Long {
            var d: File? = dir
            while (d != null && !d.exists()) d = d.parentFile
            return try { StatFs((d ?: dir).path).availableBytes } catch (_: Throwable) { Long.MAX_VALUE }
        }

        /** Turns a low-level error into a sentence a person can act on. */
        fun explain(e: Throwable, size: Long = 0): String {
            val m = e.message ?: e.javaClass.simpleName
            return when {
                m.contains("ENOSPC") || m.contains("No space", true) -> "Not enough free space on the destination"
                m.contains("EFBIG") || m.contains("File too large", true) ->
                    "File is too big for this drive (FAT32 drives cannot hold files over 4 GB; format as exFAT/NTFS)"
                m.contains("EROFS") || m.contains("Read-only", true) -> "The destination is read-only"
                m.contains("EACCES") || m.contains("Permission denied", true) -> "Permission denied"
                m.contains("EINVAL") || m.contains("Invalid argument", true) ->
                    "The destination drive does not accept this file name (try a simpler name)"
                m.contains("ENOENT") || m.contains("No such file", true) -> "File not found (was the drive removed?)"
                m.contains("EIO") || m.contains("I/O error", true) -> "Read/write error (drive disconnected or damaged?)"
                else -> m
            }
        }
    }

    private fun fail(name: String, e: Throwable) {
        if (e is CancelledException) throw e
        st.errors.add("$name — ${explain(e)}")
    }

    // ---------- Copy / Move ----------

    /** Copies or moves each source into destDir. Returns normally even if some items failed; see st.errors. */
    fun transfer(sources: List<File>, destDir: File, move: Boolean, policy: Conflict) {
        if (!Fs.mkdirs(ctx, destDir)) { st.errors.add("${destDir.name} — cannot create or open the destination folder"); return }
        st.totalBytes = sources.sumOf { sizeOf(it) }
        for (src in sources) {
            check()
            st.current = src.name
            tick(true)
            try {
                transferOne(src, destDir, move, policy)
            } catch (e: CancelledException) {
                throw e
            } catch (e: Throwable) {
                fail(src.name, e)
            }
            st.doneItems++
        }
        tick(true)
    }

    private fun transferOne(src: File, destDir: File, move: Boolean, policy: Conflict) {
        if (!src.exists()) throw IOException("File not found")
        val isDir = src.isDirectory
        if (isDir && isInside(src, destDir)) throw IOException("A folder cannot be copied into itself")

        var target = File(destDir, src.name)
        val sameSpot = src.canonicalPath == target.canonicalPath
        if (sameSpot && move) return                                   // moving onto itself: nothing to do
        if (target.exists()) {
            when {
                sameSpot || policy == Conflict.KEEP_BOTH -> target = uniqueName(destDir, src.name, isDir)
                policy == Conflict.SKIP -> { st.doneBytes += sizeOf(src); return }
                policy == Conflict.REPLACE && isDir != target.isDirectory ->
                    throw IOException("File and folder names conflict. Choose Keep both.")
                isDir && isInside(target, src) ->
                    throw IOException("Cannot merge a folder into its own ancestor")
                // Folder onto folder with REPLACE: merge, overwriting files inside.
            }
        }

        if (move) {
            // Fast path: same drive → instant rename, no data copied.
            val sourceVolume = Volumes.of(ctx, src)
            val destinationVolume = Volumes.of(ctx, destDir)
            if (!target.exists() && sourceVolume?.root == destinationVolume?.root && src.renameTo(target)) {
                st.doneBytes += sizeOf(target)
                st.touched.add(target.path); st.touched.add(src.path)
                return
            }
        }

        val errorsBefore = st.errors.size
        copyNode(src, target)
        if (move) {
            // Only delete the original when every byte arrived safely.
            if (st.errors.size == errorsBefore) {
                if (!Fs.delete(ctx, src)) st.errors.add("${src.name} — copied, but the original could not be removed")
                else st.touched.add(src.path)
            } else {
                st.errors.add("${src.name} — original kept because the copy was incomplete")
            }
        }
    }

    private fun copyNode(src: File, dst: File) {
        check()
        if (isLink(src) || isLink(dst)) throw IOException("Cannot safely transfer a symbolic link")
        if (dst.exists() && src.isDirectory != dst.isDirectory)
            throw IOException("File and folder names conflict. Choose Keep both.")
        if (src.isDirectory) {
            if (!Fs.mkdirs(ctx, dst)) throw IOException("Cannot create folder ${dst.name}")
            val kids = src.listFiles() ?: throw IOException("Cannot read folder ${src.name}")
            for (k in kids) {
                check()
                try {
                    copyNode(k, File(dst, k.name))
                } catch (e: CancelledException) { throw e
                } catch (e: Throwable) { fail("${src.name}/${k.name}", e) }
            }
            Fs.setModified(dst, src.lastModified())
        } else {
            if (dst.exists()) replaceFile(src, dst) else copyFile(src, dst)
        }
    }

    /** Commit the replacement only after all bytes arrive. A volume that refuses
     * a same-directory rename retains the original file. */
    private fun replaceFile(src: File, dst: File) {
        val staged = File.createTempFile(".mbfm-", ".part", dst.parentFile)
        try {
            copyFile(src, staged)
            check()
            android.system.Os.rename(staged.path, dst.path)
            st.touched.add(dst.path)
        } finally {
            st.touched.remove(staged.path)
            staged.delete()
        }
    }

    /** Copies one file safely: writes, flushes to disk, checks the size, and cleans up on any failure. */
    private fun copyFile(src: File, dst: File) {
        st.current = src.name
        val srcLen = src.length()
        // Make sure the destination has room before we start (a half-copied big file is the worst outcome).
        val free = freeSpace(dst.parentFile ?: dst)
        if (srcLen > free - 1024 * 1024 && free != Long.MAX_VALUE) {
            // Overwriting an existing file frees its space; allow that case.
            if (!(dst.exists() && srcLen <= free + dst.length())) throw IOException("ENOSPC")
        }
        var ok = false
        try {
            FileInputStream(src).use { input ->
                val out = Fs.openOut(ctx, dst)
                try {
                    while (true) {
                        check()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        st.doneBytes += n
                        tick()
                    }
                    out.flush()
                    // Force the data onto the drive so unplugging right after is safe.
                    if (out is FileOutputStream) try { out.fd.sync() } catch (_: Throwable) { }
                } finally {
                    out.close()
                }
            }
            // Verify: the copy must have the same size as the original (SAF files are measured via DocumentFile).
            val got = if (dst.exists()) dst.length() else (Fs.docFor(ctx, dst, false)?.length()
                ?: throw IOException("Cannot verify the copied file"))
            if (got != srcLen) throw IOException("Copy is incomplete ($got of $srcLen bytes)")
            Fs.setModified(dst, src.lastModified())
            st.touched.add(dst.path)
            ok = true
        } finally {
            if (!ok) Fs.delete(ctx, dst)                               // never leave a broken half file
        }
    }

    // ---------- Delete ----------

    fun delete(items: List<File>) {
        st.totalBytes = items.size.toLong()
        for (f in items) {
            check()
            st.current = f.name
            tick(true)
            try {
                if (!Fs.delete(ctx, f)) throw IOException("Permission denied")
                st.touched.add(f.path)
            } catch (e: CancelledException) { throw e
            } catch (e: Throwable) { fail(f.name, e) }
            st.doneBytes++
            st.doneItems++
        }
        tick(true)
    }

    // ---------- Zip ----------

    fun zip(items: List<File>, zipFile: File) {
        st.totalBytes = items.sumOf { sizeOf(it) }
        var ok = false
        try {
            ZipOutputStream(Fs.openOut(ctx, zipFile).buffered()).use { zos ->
                for (f in items) { check(); zipNode(zos, f, f.name) }
            }
            ok = true
            st.touched.add(zipFile.path)
        } finally {
            if (!ok) Fs.delete(ctx, zipFile)
        }
        tick(true)
    }

    private fun zipNode(zos: ZipOutputStream, f: File, entry: String) {
        check()
        if (f.isDirectory) {
            if (isLink(f)) return
            zos.putNextEntry(ZipEntry("$entry/").apply { time = f.lastModified() })
            zos.closeEntry()
            f.listFiles()?.forEach { zipNode(zos, it, "$entry/${it.name}") }
        } else {
            st.current = f.name
            try {
                FileInputStream(f).use { input ->
                    zos.putNextEntry(ZipEntry(entry).apply { time = f.lastModified() })
                    while (true) {
                        check()
                        val n = input.read(buf)
                        if (n < 0) break
                        zos.write(buf, 0, n)
                        st.doneBytes += n
                        tick()
                    }
                    zos.closeEntry()
                }
            } catch (e: CancelledException) { throw e
            } catch (e: Throwable) { fail(f.name, e) }
        }
    }

    // ---------- Unzip ----------

    fun unzip(zipFile: File, destDir: File) {
        st.totalBytes = zipFile.length()
        if (!Fs.mkdirs(ctx, destDir)) throw IOException("Cannot create ${destDir.name}")
        var ok = false
        val root = destDir.canonicalPath
        try {
            // Count bytes by how much of the zip file has been consumed, so the bar moves smoothly.
            val counting = object : java.io.FilterInputStream(FileInputStream(zipFile).buffered()) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = super.read(b, off, len); if (n > 0) st.doneBytes += n; return n
                }
            }
            ZipInputStream(counting).use { zis ->
                while (true) {
                    check()
                    val e = zis.nextEntry ?: break
                    val out = File(destDir, e.name)
                    // Zip-slip protection: refuse entries that try to escape the destination folder.
                    if (!out.canonicalPath.startsWith("$root/") && out.canonicalPath != root) {
                        st.errors.add("${e.name} — skipped (unsafe path)"); continue
                    }
                    st.current = e.name
                    if (e.isDirectory) { Fs.mkdirs(ctx, out); continue }
                    Fs.mkdirs(ctx, out.parentFile!!)
                    try {
                        Fs.openOut(ctx, out).use { o ->
                            while (true) {
                                check()
                                val n = zis.read(buf)
                                if (n < 0) break
                                o.write(buf, 0, n)
                                tick()
                            }
                        }
                        if (e.time > 0) Fs.setModified(out, e.time)
                        st.touched.add(out.path)
                    } catch (ex: CancelledException) { Fs.delete(ctx, out); throw ex
                    } catch (ex: Throwable) { Fs.delete(ctx, out); fail(e.name, ex) }
                }
            }
            ok = true
        } finally {
            if (!ok && st.cancelled) Fs.delete(ctx, destDir)
        }
        tick(true)
    }

    // ---------- Archive entries (used for RAR, 7z, tar, encrypted zip) ----------

    /** Stops the operation if the user pressed Cancel. */
    fun checkCancel() = check()

    /**
     * Writes one entry from an archive safely: refuses paths that escape the destination folder (zip-slip),
     * creates folders, tracks progress, and removes a half-written file on any failure.
     * [writer] receives a stream to write the entry's bytes into. Set [count] false if progress is tracked elsewhere.
     */
    fun writeEntry(destDir: File, relRaw: String, time: Long, isDir: Boolean, count: Boolean = true, writer: ((java.io.OutputStream) -> Unit)?) {
        val rel = relRaw.replace('\\', '/').trimStart('/')
        if (rel.isEmpty()) return
        val out = File(destDir, rel)
        val root = destDir.canonicalPath
        if (!out.canonicalPath.startsWith("$root/")) { st.errors.add("$rel — skipped (unsafe path)"); return }
        check()
        if (isDir) { Fs.mkdirs(ctx, out); return }
        Fs.mkdirs(ctx, out.parentFile ?: destDir)
        st.current = rel
        var ok = false
        try {
            Fs.openOut(ctx, out).use { o ->
                val counting = object : java.io.OutputStream() {
                    override fun write(b: Int) { o.write(b) }
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        check(); o.write(b, off, len)
                        if (count) st.doneBytes += len
                        tick()
                    }
                }
                writer?.invoke(counting)
            }
            if (time > 0) Fs.setModified(out, time)
            st.touched.add(out.path)
            ok = true
        } catch (e: CancelledException) { throw e
        } catch (e: PasswordNeeded) { throw e                       // wrong password: stop instead of failing every file
        } catch (e: Throwable) { fail(rel, e)
        } finally { if (!ok) Fs.delete(ctx, out) }
    }

    fun flush() = tick(true)

    // ---------- After the work ----------

    /** Tells the gallery/media apps about new or removed files so they show up (or vanish) there. */
    fun rescan() {
        val paths = st.touched.distinct().take(400).toTypedArray()
        if (paths.isNotEmpty()) try {
            MediaScannerConnection.scanFile(ctx, paths, null, null)
        } catch (_: Throwable) { }
    }
}
