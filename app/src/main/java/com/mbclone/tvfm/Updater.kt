package com.mbclone.tvfm

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import com.mbclone.tvfm.remote.Http
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Self-update from the project's public GitHub releases.
 * Flow: ask GitHub for the latest release -> compare its version with the installed one ->
 * download the APK -> check its SHA-256 against the release's SHA256SUMS.txt -> hand it to the
 * system installer (which only accepts it if it is signed with the same key as this app).
 */
object Updater {
    private const val REPO = "mbnetworku/MBFileManagerTV"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    private val bg = Executors.newSingleThreadExecutor()

    /** Info about the newest published release. */
    private class Release(val tag: String, val notes: String, val apkUrl: String, val sumsUrl: String?)

    /** Installed version name, e.g. "3.3.8". */
    private fun installed(a: Activity): String =
        a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: "0"

    /** Turns "v3.3.9" into [3,3,9] so versions compare numerically (3.10 > 3.9). */
    private fun parts(v: String) = v.trim().removePrefix("v").split('.', '-').map { it.toIntOrNull() ?: 0 }

    private fun isNewer(remote: String, local: String): Boolean {
        val r = parts(remote); val l = parts(local)
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }; val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** Entry point used by the More menu. */
    fun check(a: Activity) {
        Util.toast(a, "Checking GitHub for updates…")
        bg.execute {
            try {
                val rel = fetchLatest()
                a.runOnUiThread {
                    val now = installed(a)
                    if (isNewer(rel.tag, now)) offer(a, rel, now)
                    else AlertDialog.Builder(a, R.style.DialogTheme).setTitle("You are up to date")
                        .setMessage("Installed version: $now\nLatest on GitHub: ${rel.tag.removePrefix("v")}")
                        .setPositiveButton("OK", null).showTv()
                }
            } catch (e: Throwable) {
                a.runOnUiThread { Util.toast(a, "Update check failed: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private fun fetchLatest(): Release {
        val req = Request.Builder().url(API).header("Accept", "application/vnd.github+json").build()
        Http.run(req).use { r ->
            val j = JSONObject(r.body!!.string())
            val assets = j.getJSONArray("assets")
            var apk: String? = null; var sums: String? = null
            for (i in 0 until assets.length()) {
                val o = assets.getJSONObject(i)
                val n = o.getString("name")
                if (n.endsWith(".apk", true) && apk == null) apk = o.getString("browser_download_url")
                if (n.equals("SHA256SUMS.txt", true)) sums = o.getString("browser_download_url")
            }
            return Release(j.getString("tag_name"), j.optString("body", ""), apk ?: error("The release has no APK file"), sums)
        }
    }

    private fun offer(a: Activity, rel: Release, now: String) {
        AlertDialog.Builder(a, R.style.DialogTheme).setTitle("Update available: ${rel.tag.removePrefix("v")}")
            .setMessage("Installed: $now\n\n" + rel.notes.take(700))
            .setPositiveButton("Download & install") { _, _ -> download(a, rel) }
            .setNegativeButton("Later", null).showTv()
    }

    private fun download(a: Activity, rel: Release) {
        // Android 8+ must allow this app to install packages first.
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            Util.toast(a, "Allow MB Files to install apps, then run Check for updates again")
            try { a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}"))) } catch (_: Throwable) { }
            return
        }
        val box = AlertDialog.Builder(a, R.style.DialogTheme).setTitle("Downloading update")
            .setMessage("Starting…").setCancelable(false).create()
        box.show()
        bg.execute {
            try {
                val dir = File(a.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val out = File(dir, "MBFileManagerTV-${rel.tag.removePrefix("v")}.apk")
                val sha = MessageDigest.getInstance("SHA-256")
                Http.run(Request.Builder().url(rel.apkUrl).build()).use { r ->
                    val total = r.body!!.contentLength()
                    var done = 0L; var lastUi = 0L
                    r.body!!.byteStream().use { inp -> out.outputStream().use { os ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = inp.read(buf); if (n < 0) break
                            os.write(buf, 0, n); sha.update(buf, 0, n); done += n
                            val t = System.currentTimeMillis()
                            if (t - lastUi > 300) {   // update the text a few times a second
                                lastUi = t
                                val pct = if (total > 0) " (${done * 100 / total}%)" else ""
                                a.runOnUiThread { box.setMessage("${Util.size(done)}$pct") }
                            }
                        }
                    } }
                }
                // Check the download against the checksum file published with the release.
                val got = sha.digest().joinToString("") { "%02x".format(it) }
                rel.sumsUrl?.let { u ->
                    val line = Http.run(Request.Builder().url(u).build()).use { it.body!!.string() }
                        .lines().firstOrNull { it.contains(".apk", true) }
                    val want = line?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.lowercase()
                    if (want != null && want != got) { out.delete(); error("Checksum does not match - download discarded") }
                }
                a.runOnUiThread { box.dismiss(); Util.open(a, out) }   // opens the system installer
            } catch (e: Throwable) {
                a.runOnUiThread { box.dismiss(); Util.toast(a, "Update failed: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }
}
