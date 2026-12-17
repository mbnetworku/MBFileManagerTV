package com.mbclone.tvfm

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.concurrent.Executors

/** Lists installed apps and lets you open, uninstall, back up (save the APK) or view info. */
class AppsActivity : AppCompatActivity() {
    private lateinit var scr: Ui.Screen
    private val adapter by lazy { RowAdapter(this) }
    private var apps: List<PackageInfo> = emptyList()
    private var showSystem = false
    private val bg = Executors.newSingleThreadExecutor()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        scr = Ui.screen(this, "Apps")
        scr.bar.addView(Ui.button(this, "Show system apps") { showSystem = !showSystem; load() })
        scr.bar.addView(Ui.button(this, "Close") { finish() })
        scr.list.adapter = adapter
        scr.list.setOnItemClickListener { _, _, p, _ -> appDialog(apps[p]) }
        setContentView(scr.root)
    }

    override fun onResume() { super.onResume(); load() }   // refresh after an uninstall

    private fun load() {
        scr.hint.text = "Loading…"
        bg.execute {
            val pm = packageManager
            val list = pm.getInstalledPackages(0)
                .filter { showSystem || (it.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
                .sortedBy { pm.getApplicationLabel(it.applicationInfo).toString().lowercase() }
            val rows = list.map {
                val ai = it.applicationInfo
                Row(pm.getApplicationLabel(ai).toString(), it.packageName,
                    "v${it.versionName ?: "?"}${if (ai.enabled) "" else " (disabled)"}\n" + Util.size(File(ai.sourceDir).length()), pm.getApplicationIcon(ai))
            }
            runOnUiThread {
                apps = list; adapter.rows = rows
                scr.hint.text = "${list.size} app(s). Press OK on an app for actions."
                if (list.isNotEmpty()) scr.list.requestFocus()
            }
        }
    }

    private fun appDialog(p: PackageInfo) {
        val name = packageManager.getApplicationLabel(p.applicationInfo).toString()
        val enabled = p.applicationInfo.enabled
        val labels = arrayOf("Open", "Uninstall", "Extract APK to Download", if (enabled) "Disable app" else "Enable app", "App info (system settings)")
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle(name)
            .setItems(labels) { _, i ->
                when (i) {
                    0 -> packageManager.getLaunchIntentForPackage(p.packageName)?.let { startActivity(it) }
                        ?: packageManager.getLeanbackLaunchIntentForPackage(p.packageName)?.let { startActivity(it) }
                        ?: Util.toast(this, "This app cannot be opened")
                    1 -> try { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${p.packageName}"))) }
                         catch (_: Throwable) { Util.toast(this, "Cannot uninstall this app") }
                    2 -> backup(p, name)
                    3 -> setEnabled(p, !enabled)
                    4 -> try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${p.packageName}"))) }
                         catch (_: Throwable) { Util.toast(this, "This TV has no app info screen") }
                }
            }.showTv()
    }

    /**
     * Turns an app off or on. Android only lets the system (or a rooted/ADB shell) do this directly,
     * so we try, and if the TV refuses we open the app's own settings page where "Disable" lives.
     */
    private fun setEnabled(p: PackageInfo, enable: Boolean) {
        val state = if (enable) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    else PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
        try {
            packageManager.setApplicationEnabledSetting(p.packageName, state, 0)
            Util.toast(this, if (enable) "App enabled" else "App disabled")
            load()
        } catch (_: Throwable) {
            Util.toast(this, "Android does not allow this here - use the Disable button on the next screen")
            try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${p.packageName}"))) }
            catch (_: Throwable) { Util.toast(this, "This TV has no app info screen") }
        }
    }

    /** Copies the app's APK to Download/AppBackups. */
    private fun backup(p: PackageInfo, name: String) {
        bg.execute {
            try {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AppBackups")
                dir.mkdirs()
                val out = Ops.uniqueName(dir, "${name.replace(Regex("[^A-Za-z0-9._ -]"), "_")}_${p.versionName}.apk", false)
                File(p.applicationInfo.sourceDir).copyTo(out)
                runOnUiThread { Util.toast(this, "Saved: ${out.path}") }
            } catch (e: Throwable) {
                runOnUiThread { Util.toast(this, "Backup failed: ${Ops.explain(e)}") }
            }
        }
    }
}
