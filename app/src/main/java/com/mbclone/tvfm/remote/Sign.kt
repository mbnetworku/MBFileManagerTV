package com.mbclone.tvfm.remote

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Base64
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.mbclone.tvfm.R
import com.mbclone.tvfm.Ui
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors

/** One input box in a form. */
data class Field(val key: String, val label: String, val secret: Boolean = false, val initial: String = "")

/** What the phone page and the TV dialog both show. [link] is an optional web address to open on the phone. */
data class Form(val title: String, val message: String, val fields: List<Field>, val link: String? = null)

/**
 * Typing on a TV remote is slow, so any form can also be filled in from a phone: a tiny web page is served on the
 * home Wi-Fi (secret address shown on the TV). Whichever side finishes first wins.
 */
object PhoneBridge {
    private var server: ServerSocket? = null
    private var port = 0
    private val token = ByteArray(6).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }
    @Volatile private var form: Form? = null
    @Volatile private var onSubmit: ((Map<String, String>) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newCachedThreadPool()

    fun localIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is java.net.Inet4Address && it.isSiteLocalAddress }?.hostAddress
    } catch (_: Throwable) { null }

    /** Starts the page server if needed and returns the address to show, or null if there is no Wi-Fi/LAN. */
    @Synchronized fun address(): String? {
        val ip = localIp() ?: return null
        if (server == null || server!!.isClosed) {
            val s = ServerSocket()
            s.reuseAddress = true
            var p = 8765
            while (true) { try { s.bind(InetSocketAddress(p)); break } catch (e: Exception) { if (++p > 8800) return null } }
            server = s; port = p
            pool.execute { loop(s) }
        }
        return "http://$ip:$port/$token"
    }

    fun publish(f: Form, cb: (Map<String, String>) -> Unit) { form = f; onSubmit = cb }
    fun clear() { form = null; onSubmit = null }

    private fun loop(s: ServerSocket) {
        while (!s.isClosed) {
            val c = try { s.accept() } catch (_: Throwable) { return }
            pool.execute { try { handle(c) } catch (_: Throwable) { } finally { try { c.close() } catch (_: Throwable) { } } }
        }
    }

    private fun readLine(i: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) { val x = i.read(); if (x < 0) return if (b.size() == 0) null else b.toString("UTF-8"); if (x == '\n'.code) break; if (x != '\r'.code) b.write(x) }
        return b.toString("UTF-8")
    }

    private fun handle(c: Socket) {
        c.soTimeout = 8000
        val i = c.getInputStream()
        val req = readLine(i) ?: return
        val parts = req.split(" ")
        val method = parts[0]; val path = parts.getOrElse(1) { "/" }
        var len = 0
        while (true) { val h = readLine(i) ?: break; if (h.isEmpty()) break; if (h.startsWith("Content-Length:", true)) len = h.substringAfter(':').trim().toIntOrNull() ?: 0 }
        val out = c.getOutputStream()
        fun send(code: String, html: String) {
            val body = html.toByteArray()
            out.write("HTTP/1.1 $code\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(body); out.flush()
        }
        if (!path.startsWith("/$token")) { send("404 Not Found", "Not found"); return }
        if (method == "POST") {
            val body = ByteArray(minOf(len, 200_000)); var n = 0
            while (n < body.size) { val r = i.read(body, n, body.size - n); if (r < 0) break; n += r }
            val vals = String(body, 0, n).split("&").filter { it.contains("=") }
                .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val cb = onSubmit
            if (cb != null) { main.post { cb(vals) }; send("200 OK", wrap("Done", "<p>Received. You can look at the TV now.</p>")) }
            else send("200 OK", wrap("Nothing to do", "<p>The TV is not waiting for anything right now.</p>"))
            return
        }
        val f = form
        if (f == null) { send("200 OK", wrap("MB File Manager", "<p>The TV is not asking for anything right now.</p>")); return }
        val sb = StringBuilder("<p>${esc(f.message).replace("\n", "<br>")}</p>")
        if (f.link != null) sb.append("<p><a class=b href=\"${esc(f.link)}\">Open sign-in page</a></p>")
        sb.append("<form method=post action=\"/$token\">")
        f.fields.forEach {
            sb.append("<label>${esc(it.label)}</label><input name=\"${esc(it.key)}\" ${if (it.secret) "type=password" else "type=text"} value=\"${esc(it.initial)}\" autocapitalize=off autocomplete=off>")
        }
        sb.append("<button class=b type=submit>Send to TV</button></form>")
        send("200 OK", wrap(f.title, sb.toString()))
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun wrap(t: String, body: String) = "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'><title>MB File Manager</title>" +
            "<style>body{font-family:sans-serif;background:#0f1218;color:#f2f5fa;padding:20px;max-width:640px;margin:auto}" +
            "input{width:100%;padding:12px;margin:6px 0 14px;font-size:16px;box-sizing:border-box;border-radius:8px;border:0}" +
            "label{color:#9aa4b5;font-size:13px}.b{display:inline-block;background:#4c9aff;color:#fff;padding:12px 20px;border:0;border-radius:22px;font-size:16px;text-decoration:none}</style>" +
            "<h2>${esc(t)}</h2>$body"
}

/** Shows a form on the TV (and on the phone page). Calls [done] with the values, or nothing if cancelled. */
object Forms {
    fun ask(act: Activity, f: Form, okLabel: String = "OK", done: (Map<String, String>) -> Unit) {
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(act, 20), Ui.dp(act, 8), Ui.dp(act, 20), Ui.dp(act, 4)) }
        val addr = PhoneBridge.address()
        val msg = f.message + if (addr != null) "\n\nEasier on a phone: open this address on your phone (same Wi-Fi):\n$addr" else ""
        box.addView(TextView(act).apply { text = msg; textSize = 13f; setTextColor(act.getColor(R.color.text_dim)) })
        val edits = f.fields.map { fl ->
            EditText(act).apply {
                hint = fl.label; setText(fl.initial); setSingleLine(true); textSize = 15f
                setTextColor(act.getColor(R.color.text)); setHintTextColor(act.getColor(R.color.text_dim))
                inputType = InputType.TYPE_CLASS_TEXT or if (fl.secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_NORMAL
                box.addView(this)
            }
        }
        val sv = ScrollView(act).apply { addView(box) }
        var finished = false
        val dlg = AlertDialog.Builder(act, R.style.DialogTheme).setTitle(f.title).setView(sv)
            .setNegativeButton("Cancel") { _, _ -> PhoneBridge.clear() }
            .setPositiveButton(okLabel, null).create()
        dlg.setOnCancelListener { PhoneBridge.clear() }
        dlg.show()
        fun finish(v: Map<String, String>) { if (finished) return; finished = true; PhoneBridge.clear(); dlg.dismiss(); done(v) }
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            finish(f.fields.indices.associate { f.fields[it].key to edits[it].text.toString() })
        }
        if (addr != null) PhoneBridge.publish(f) { finish(it) }
    }
}

/** Finds computers/NAS boxes on the home network that offer file sharing. */
object LanScan {
    data class Host(val ip: String, val services: List<String>)

    fun scan(onFound: (Host) -> Unit, onDone: () -> Unit) {
        val ip = PhoneBridge.localIp()
        val main = Handler(Looper.getMainLooper())
        if (ip == null) { onDone(); return }
        val prefix = ip.substringBeforeLast('.')
        val pool = Executors.newFixedThreadPool(48)
        val ports = listOf(445 to "SMB", 21 to "FTP", 22 to "SFTP")
        val latch = java.util.concurrent.CountDownLatch(254)
        for (i in 1..254) {
            val h = "$prefix.$i"
            pool.execute {
                try {
                    if (h != ip) {
                        val open = ports.filter { (p, _) ->
                            try { Socket().use { it.connect(InetSocketAddress(h, p), 350); true } } catch (_: Throwable) { false }
                        }.map { it.second }
                        if (open.isNotEmpty()) main.post { onFound(Host(h, open)) }
                    }
                } finally { latch.countDown() }
            }
        }
        Thread { latch.await(); pool.shutdown(); main.post { onDone() } }.start()
    }
}
