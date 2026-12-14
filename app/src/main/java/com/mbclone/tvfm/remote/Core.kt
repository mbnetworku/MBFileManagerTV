package com.mbclone.tvfm.remote

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.mbclone.tvfm.CancelledException
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One file or folder on a remote server or cloud drive. [path] is whatever the service needs to find it again. */
data class REntry(val name: String, val path: String, val isDir: Boolean, val size: Long, val modified: Long)

/** Everything a remote place can do. Each service (FTP, SMB, WebDAV...) implements this. */
interface RFs {
    val root: String
    fun list(dir: String): List<REntry>
    /** Writes the file's bytes to [out]; [prog] is told how many bytes have arrived (and may throw to cancel). */
    fun download(e: REntry, out: OutputStream, prog: (Long) -> Unit)
    fun upload(dir: String, name: String, file: File, prog: (Long) -> Unit)
    fun mkdir(dir: String, name: String): String
    fun delete(e: REntry)
    fun rename(e: REntry, newName: String)
    fun close() {}
}

/** A saved connection. For cloud drives [pass] holds the encrypted refresh token. */
data class Conn(
    val id: String, val type: String, val name: String, val host: String,
    val port: Int, val user: String, val pass: String, val path: String
) {
}

object Types {
    const val SMB = "smb"; const val FTP = "ftp"; const val FTPS = "ftps"; const val SFTP = "sftp"
    const val WEBDAV = "webdav"
    fun label(t: String) = when (t) {
        SMB -> "Windows share / NAS (SMB)"; FTP -> "FTP"; FTPS -> "FTPS (secure FTP)"; SFTP -> "SFTP (SSH)"
        WEBDAV -> "WebDAV"; else -> t
    }
    fun defaultPort(t: String) = when (t) { SMB -> 445; FTP -> 21; FTPS -> 21; SFTP -> 22; WEBDAV -> 443; else -> 0 }
}

/** Encrypts saved passwords/tokens with a key that lives inside Android's hardware-backed key store. */
object Secrets {
    private const val ALIAS = "mbfm_secret"

    private fun key(): SecretKey? {
        if (Build.VERSION.SDK_INT < 23) return null
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(ALIAS, null) as? SecretKey) ?: run {
                val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                g.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                g.generateKey()
            }
        } catch (_: Throwable) { null }
    }

    fun enc(plain: String): String {
        if (plain.isEmpty()) return ""
        val k = key() ?: return "p:" + Base64.encodeToString(plain.toByteArray(), Base64.NO_WRAP)
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k) }
            "e:" + Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
        } catch (_: Throwable) { "p:" + Base64.encodeToString(plain.toByteArray(), Base64.NO_WRAP) }
    }

    fun dec(s: String): String {
        if (s.isEmpty()) return ""
        return try {
            if (s.startsWith("p:")) return String(Base64.decode(s.substring(2), Base64.NO_WRAP))
            val raw = Base64.decode(s.removePrefix("e:"), Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12)) }
            String(c.doFinal(raw, 12, raw.size - 12))
        } catch (_: Throwable) { "" }
    }
}

/** Saves the list of connections (passwords already encrypted) in the app's private storage. */
object ConnStore {
    private fun sp(c: Context) = c.getSharedPreferences("remote", Context.MODE_PRIVATE)

    fun all(c: Context): List<Conn> {
        val arr = try { JSONArray(sp(c).getString("conns", "[]")) } catch (_: Throwable) { JSONArray() }
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Conn(o.getString("id"), o.getString("type"), o.getString("name"), o.optString("host"),
                o.optInt("port"), o.optString("user"), o.optString("pass"), o.optString("path"))
        }
    }

    fun save(c: Context, conn: Conn) {
        val list = all(c).filter { it.id != conn.id } + conn
        write(c, list)
    }

    fun delete(c: Context, id: String) = write(c, all(c).filter { it.id != id })

    private fun write(c: Context, list: List<Conn>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("id", it.id).put("type", it.type).put("name", it.name).put("host", it.host)
                .put("port", it.port).put("user", it.user).put("pass", it.pass).put("path", it.path))
        }
        sp(c).edit().putString("conns", arr.toString()).apply()
    }

    fun newId() = UUID.randomUUID().toString()
}

/** Small web helper built on OkHttp (it also supports odd verbs like PROPFIND that WebDAV needs). */
object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true).build()

    /** Runs a request; throws a readable IOException for any non-success answer. */
    fun run(req: Request, cl: OkHttpClient = client): Response {
        val r = cl.newCall(req).execute()
        if (!r.isSuccessful && r.code != 207) {
            val body = try { r.body?.string()?.take(300) ?: "" } catch (_: Throwable) { "" }
            r.close()
            throw IOException(when (r.code) {
                401, 403 -> "Access denied (${r.code}). Check the account/permissions. $body"
                404 -> "Not found (404)"
                else -> "Server error ${r.code} $body"
            }.trim())
        }
        return r
    }

    fun json(r: Response): JSONObject = r.use { JSONObject(it.body?.string() ?: "{}") }

    fun form(vararg p: Pair<String, String>): FormBody {
        val b = FormBody.Builder(); p.forEach { b.add(it.first, it.second) }; return b.build()
    }

    /** POSTs a form and returns the JSON answer (used for sign-in token calls). */
    fun postForm(url: String, vararg p: Pair<String, String>): JSONObject {
        val r = client.newCall(Request.Builder().url(url).post(form(*p)).build()).execute()
        r.use {
            val text = it.body?.string() ?: "{}"
            val j = try { JSONObject(text) } catch (_: Throwable) { JSONObject() }
            if (!it.isSuccessful && !j.has("error")) throw IOException("Sign-in server error ${it.code}")
            return j
        }
    }
}

fun cancelCheck(flag: () -> Boolean) { if (flag()) throw CancelledException() }

fun joinPath(dir: String, name: String) = if (dir.endsWith("/")) dir + name else "$dir/$name"
