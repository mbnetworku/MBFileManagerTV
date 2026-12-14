package com.mbclone.tvfm.remote

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory

/** Copies a stream to another and reports progress. [prog] may throw to cancel. */
internal fun pump(input: InputStream, out: OutputStream, prog: (Long) -> Unit) {
    val buf = ByteArray(128 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
        total += n
        prog(total)
    }
    out.flush()
}

// =====================================================================================
// FTP / FTPS
// =====================================================================================

class FsFtp(private val c: Conn, private val pass: String, private val secure: Boolean) : RFs {
    private var cl: FTPClient? = null
    override val root: String = c.path.ifEmpty { "/" }

    @Synchronized private fun client(): FTPClient {
        cl?.let { if (it.isConnected) return it }
        val f: FTPClient = if (secure) FTPSClient(false) else FTPClient()
        f.connectTimeout = 15000
        f.controlEncoding = "UTF-8"
        f.connect(c.host, if (c.port > 0) c.port else 21)
        if (!FTPReply.isPositiveCompletion(f.replyCode)) throw IOException("The FTP server refused the connection")
        if (!f.login(c.user.ifEmpty { "anonymous" }, pass.ifEmpty { "guest@" })) throw IOException("Wrong FTP user name or password")
        if (f is FTPSClient) { f.execPBSZ(0); f.execPROT("P") }
        f.enterLocalPassiveMode()                 // passive mode works through routers/firewalls
        f.setFileType(FTP.BINARY_FILE_TYPE)
        f.setSoTimeout(60000)
        cl = f
        return f
    }

    @Synchronized override fun list(dir: String): List<REntry> {
        val f = client()
        val arr = f.listFiles(dir) ?: throw IOException("Cannot list $dir")
        return arr.filter { it.name != "." && it.name != ".." }.map {
            REntry(it.name, joinPath(dir, it.name), it.isDirectory, it.size, it.timestamp?.timeInMillis ?: 0)
        }
    }

    @Synchronized override fun download(e: REntry, out: OutputStream, prog: (Long) -> Unit) {
        val f = client()
        val ins = f.retrieveFileStream(e.path) ?: throw IOException("Cannot read ${e.name} (${f.replyString.trim()})")
        try { pump(ins, out, prog) } finally { ins.close(); f.completePendingCommand() }
    }

    @Synchronized override fun upload(dir: String, name: String, file: File, prog: (Long) -> Unit) {
        val f = client()
        val o = f.storeFileStream(joinPath(dir, name)) ?: throw IOException("Cannot write $name (${f.replyString.trim()})")
        try { FileInputStream(file).use { pump(it, o, prog) } } finally { o.close(); f.completePendingCommand() }
    }

    @Synchronized override fun mkdir(dir: String, name: String): String {
        if (!client().makeDirectory(joinPath(dir, name))) throw IOException("Cannot create the folder")
        return joinPath(dir, name)
    }

    @Synchronized override fun delete(e: REntry) {
        val f = client()
        fun rm(path: String, isDir: Boolean) {
            if (isDir) {
                f.listFiles(path)?.filter { it.name != "." && it.name != ".." }?.forEach { rm(joinPath(path, it.name), it.isDirectory) }
                if (!f.removeDirectory(path)) throw IOException("Cannot delete folder $path")
            } else if (!f.deleteFile(path)) throw IOException("Cannot delete $path")
        }
        rm(e.path, e.isDir)
    }

    @Synchronized override fun rename(e: REntry, newName: String) {
        val parent = e.path.substringBeforeLast('/', "")
        if (!client().rename(e.path, joinPath(parent.ifEmpty { "/" }, newName))) throw IOException("Cannot rename")
    }

    override fun close() { try { cl?.logout(); cl?.disconnect() } catch (_: Throwable) { }; cl = null }
}

// =====================================================================================
// SFTP (SSH)
// =====================================================================================

class FsSftp(private val c: Conn, private val pass: String) : RFs {
    private var session: Session? = null
    private var ch: ChannelSftp? = null
    override val root: String = c.path.ifEmpty { "/" }

    @Synchronized private fun sftp(): ChannelSftp {
        ch?.let { if (it.isConnected) return it }
        val js = JSch()
        val s = js.getSession(c.user, c.host, if (c.port > 0) c.port else 22)
        s.setPassword(pass)
        val cfg = Properties(); cfg["StrictHostKeyChecking"] = "no"     // home-network use; keys are not pinned
        s.setConfig(cfg)
        s.timeout = 30000
        try { s.connect(15000) } catch (e: Exception) { throw IOException("SFTP login failed: ${e.message}") }
        val chan = s.openChannel("sftp") as ChannelSftp
        chan.connect(15000)
        session = s; ch = chan
        return chan
    }

    @Suppress("UNCHECKED_CAST")
    @Synchronized override fun list(dir: String): List<REntry> {
        val v = sftp().ls(dir) as java.util.Vector<ChannelSftp.LsEntry>
        return v.filter { it.filename != "." && it.filename != ".." }.map {
            REntry(it.filename, joinPath(dir, it.filename), it.attrs.isDir, it.attrs.size, it.attrs.mTime * 1000L)
        }
    }

    @Synchronized override fun download(e: REntry, out: OutputStream, prog: (Long) -> Unit) {
        sftp().get(e.path).use { pump(it, out, prog) }
    }

    @Synchronized override fun upload(dir: String, name: String, file: File, prog: (Long) -> Unit) {
        sftp().put(joinPath(dir, name)).use { o -> FileInputStream(file).use { pump(it, o, prog) } }
    }

    @Synchronized override fun mkdir(dir: String, name: String): String { sftp().mkdir(joinPath(dir, name)); return joinPath(dir, name) }

    @Suppress("UNCHECKED_CAST")
    @Synchronized override fun delete(e: REntry) {
        val s = sftp()
        fun rm(path: String, isDir: Boolean) {
            if (isDir) {
                (s.ls(path) as java.util.Vector<ChannelSftp.LsEntry>).filter { it.filename != "." && it.filename != ".." }
                    .forEach { rm(joinPath(path, it.filename), it.attrs.isDir) }
                s.rmdir(path)
            } else s.rm(path)
        }
        rm(e.path, e.isDir)
    }

    @Synchronized override fun rename(e: REntry, newName: String) {
        sftp().rename(e.path, joinPath(e.path.substringBeforeLast('/', "").ifEmpty { "/" }, newName))
    }

    override fun close() { try { ch?.disconnect(); session?.disconnect() } catch (_: Throwable) { }; ch = null; session = null }
}

// =====================================================================================
// SMB (Windows shares, NAS, routers)
// =====================================================================================

class FsSmb(private val c: Conn, private val pass: String) : RFs {
    private val ctx: CIFSContext by lazy {
        val p = Properties()
        p["jcifs.smb.client.minVersion"] = "SMB1"       // old NAS boxes only speak SMB1
        p["jcifs.smb.client.maxVersion"] = "SMB311"
        p["jcifs.smb.client.responseTimeout"] = "30000"
        p["jcifs.smb.client.connTimeout"] = "15000"
        val base = BaseContext(PropertyConfiguration(p))
        if (c.user.isEmpty()) base.withAnonymousCredentials() else {
            val user = c.user.substringAfter('\\'); val domain = if (c.user.contains('\\')) c.user.substringBefore('\\') else ""
            base.withCredentials(NtlmPasswordAuthenticator(domain, user, pass))
        }
    }

    /** Root looks like smb://host/share/folder/ (the share may be empty: then we list the shares). */
    override val root: String = "smb://" + c.host + "/" + c.path.trim('/').let { if (it.isEmpty()) "" else "$it/" }

    private fun file(url: String) = SmbFile(url, ctx)

    override fun list(dir: String): List<REntry> {
        val d = file(if (dir.endsWith("/")) dir else "$dir/")
        return (d.listFiles() ?: emptyArray()).filter { !it.name.startsWith("IPC$") }.map {
            val dirFlag = it.isDirectory
            REntry(it.name.trimEnd('/'), it.path, dirFlag, if (dirFlag) 0 else try { it.length() } catch (_: Throwable) { 0 }, try { it.lastModified() } catch (_: Throwable) { 0 })
        }
    }

    override fun download(e: REntry, out: OutputStream, prog: (Long) -> Unit) { file(e.path).inputStream.use { pump(it, out, prog) } }

    override fun upload(dir: String, name: String, file: File, prog: (Long) -> Unit) {
        val target = file(joinPath(if (dir.endsWith("/")) dir.trimEnd('/') else dir, name))
        target.outputStream.use { o -> FileInputStream(file).use { pump(it, o, prog) } }
    }

    override fun mkdir(dir: String, name: String): String { val p = joinPath(dir.trimEnd('/'), name) + "/"; file(p).mkdir(); return p }

    override fun delete(e: REntry) { file(if (e.isDir && !e.path.endsWith("/")) e.path + "/" else e.path).delete() }

    override fun rename(e: REntry, newName: String) {
        val parent = e.path.trimEnd('/').substringBeforeLast('/')
        val to = joinPath(parent, newName) + if (e.isDir) "/" else ""
        file(if (e.isDir && !e.path.endsWith("/")) e.path + "/" else e.path).renameTo(file(to))
    }

    override fun close() { try { ctx.close() } catch (_: Throwable) { } }
}

// =====================================================================================
// WebDAV (Nextcloud, ownCloud, many NAS, Synology...)
// =====================================================================================

class FsWebDav(private val c: Conn, private val pass: String) : RFs {
    private val scheme = if (c.port == 80 || c.host.startsWith("http://")) "http" else "https"
    private val hostOnly = c.host.removePrefix("https://").removePrefix("http://").trimEnd('/')
    private val base = "$scheme://$hostOnly" + (if (c.port > 0 && c.port != 80 && c.port != 443) ":${c.port}" else "")
    override val root: String = "/" + c.path.trim('/').let { if (it.isEmpty()) "" else "$it/" }

    private fun auth() = if (c.user.isEmpty()) null else okhttp3.Credentials.basic(c.user, pass)

    private fun req(method: String, path: String, body: RequestBody? = null, hdr: Map<String, String> = emptyMap()): Request {
        val b = Request.Builder().url(base + encode(path))
        auth()?.let { b.header("Authorization", it) }
        hdr.forEach { (k, v) -> b.header(k, v) }
        return b.method(method, body).build()
    }

    /** Encodes each path piece but keeps the slashes. */
    private fun encode(p: String) = p.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    override fun list(dir: String): List<REntry> {
        val d = if (dir.endsWith("/")) dir else "$dir/"
        val xml = "<?xml version=\"1.0\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/></d:prop></d:propfind>"
        val r = Http.run(req("PROPFIND", d, xml.toRequestBody("application/xml".toMediaType()), mapOf("Depth" to "1")))
        val text = r.use { it.body?.string() ?: "" }
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            .parse(text.byteInputStream())
        val out = ArrayList<REntry>()
        val resps = doc.getElementsByTagNameNS("DAV:", "response")
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
        for (i in 0 until resps.length) {
            val n = resps.item(i)
            fun txt(tag: String) = (n as org.w3c.dom.Element).getElementsByTagNameNS("DAV:", tag).item(0)?.textContent ?: ""
            var href = URLDecoder.decode(txt("href").replace("+", "%2B"), "UTF-8")
            href = href.removePrefix(base).let { if (it.startsWith("http")) it.substringAfter("://").substringAfter('/').let { s -> "/$s" } else it }
            val isDir = (n as org.w3c.dom.Element).getElementsByTagNameNS("DAV:", "collection").length > 0
            if (href.trimEnd('/') == d.trimEnd('/')) continue           // the folder itself
            val name = href.trimEnd('/').substringAfterLast('/')
            val mod = try { fmt.parse(txt("getlastmodified"))?.time ?: 0 } catch (_: Throwable) { 0L }
            out.add(REntry(name, href, isDir, txt("getcontentlength").toLongOrNull() ?: 0, mod))
        }
        return out
    }

    override fun download(e: REntry, out: OutputStream, prog: (Long) -> Unit) {
        Http.run(req("GET", e.path)).use { r -> pump(r.body!!.byteStream(), out, prog) }
    }

    override fun upload(dir: String, name: String, file: File, prog: (Long) -> Unit) {
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaTypeOrNull()
            override fun contentLength() = file.length()
            override fun writeTo(sink: BufferedSink) {
                FileInputStream(file).use { ins ->
                    val buf = ByteArray(64 * 1024); var total = 0L
                    while (true) { val n = ins.read(buf); if (n < 0) break; sink.write(buf, 0, n); total += n; prog(total) }
                }
            }
        }
        Http.run(req("PUT", joinPath(dir, name), body)).close()
    }

    override fun mkdir(dir: String, name: String): String { Http.run(req("MKCOL", joinPath(dir, name))).close(); return joinPath(dir, name) }

    override fun delete(e: REntry) { Http.run(req("DELETE", e.path)).close() }

    override fun rename(e: REntry, newName: String) {
        val parent = e.path.trimEnd('/').substringBeforeLast('/')
        Http.run(req("MOVE", e.path, null, mapOf("Destination" to base + encode(joinPath(parent, newName)), "Overwrite" to "F"))).close()
    }
}
