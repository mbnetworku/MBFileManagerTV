package com.mbclone.tvfm

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Kinds of files, used for the coloured tile and for deciding how to open. */
enum class Kind(val color: Int) {
    FOLDER(0xFFF5B73B.toInt()), IMAGE(0xFF3FA66B.toInt()), VIDEO(0xFFB05AD6.toInt()),
    AUDIO(0xFFE0703A.toInt()), ARCHIVE(0xFF8A7A5A.toInt()), APK(0xFF5BB45B.toInt()),
    DOC(0xFF4C7DD6.toInt()), OTHER(0xFF6B7587.toInt())
}

object Util {
    fun ext(name: String): String = if (name.contains('.')) name.substringAfterLast('.').lowercase() else ""

    fun kindOf(f: File, isDir: Boolean): Kind {
        if (isDir) return Kind.FOLDER
        return when (ext(f.name)) {
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic" -> Kind.IMAGE
            "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "ts", "m4v", "3gp", "mpg", "mpeg" -> Kind.VIDEO
            "mp3", "flac", "wav", "aac", "m4a", "ogg", "opus", "wma" -> Kind.AUDIO
            "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "tbz2", "tbz", "txz" -> Kind.ARCHIVE
            "apk", "xapk", "apks", "apkm" -> Kind.APK
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "tsv", "txt", "srt", "log", "json", "xml", "csv", "html" -> Kind.DOC
            else -> Kind.OTHER
        }
    }

    fun size(b: Long): String {
        if (b < 1024) return "$b B"
        val u = arrayOf("KB", "MB", "GB", "TB")
        var v = b.toDouble(); var i = -1
        while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
        return String.format(if (v >= 100) "%.0f %s" else "%.1f %s", v, u[i])
    }

    fun date(t: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(t))

    fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

    /** Opens a file with whatever app can handle it (video player, installer, etc.). */
    fun open(ctx: Context, f: File) {
        // An APKM bundles several APKs, so it needs a split-package install session.
        if (ext(f.name) == "apkm") { ApkmInstaller.install(ctx, f); return }
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext(f.name)) ?: "*/*"
        val isApk = ext(f.name) == "apk"
        // Android 8+ asks the user to allow "install unknown apps" for this app first.
        if (isApk && Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            Util.toast(ctx, "Allow this app to install apps, then open the APK again")
            try {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")))
            } catch (_: Throwable) { }
            return
        }
        try {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, if (isApk) "application/vnd.android.package-archive" else mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(i)
        } catch (_: ActivityNotFoundException) {
            toast(ctx, "No app on this device can open ${f.name}")
        } catch (e: Throwable) {
            toast(ctx, "Cannot open: ${e.message}")
        }
    }

    fun share(ctx: Context, files: List<File>) {
        val list = files.filter { it.isFile }
        if (list.isEmpty()) { toast(ctx, "Only files can be shared"); return }
        try {
            val uris = ArrayList(list.map { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", it) })
            val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            i.type = "*/*"
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(i, "Share"))
        } catch (_: Throwable) { toast(ctx, "Nothing can receive this on this device") }
    }
}
