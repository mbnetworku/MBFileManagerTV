package com.mbclone.tvfm

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.ThumbnailUtils
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.util.concurrent.Executors

/** Small picture previews for images, videos and APK icons; loaded in the background and cached. */
object Thumbs {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(k: String, v: Bitmap) = v.byteCount
    }
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    /** Shows the preview in the view when ready. The tag guards against a recycled row showing a wrong picture. */
    fun load(ctx: Context, f: File, kind: Kind, view: ImageView, px: Int) {
        val key = f.path + ":" + f.lastModified()
        view.tag = key
        cache.get(key)?.let { view.setImageBitmap(it); view.visibility = android.view.View.VISIBLE; return }
        view.setImageDrawable(null)
        pool.execute {
            val bmp = try { make(ctx, f, kind, px) } catch (_: Throwable) { null }
            if (bmp != null) {
                cache.put(key, bmp)
                main.post {
                    if (view.tag == key) { view.setImageBitmap(bmp); view.visibility = android.view.View.VISIBLE }
                }
            }
        }
    }

    private fun make(ctx: Context, f: File, kind: Kind, px: Int): Bitmap? = when (kind) {
        Kind.IMAGE -> {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            var s = 1
            while (o.outWidth / (s * 2) >= px && o.outHeight / (s * 2) >= px) s *= 2
            BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
        }
        Kind.VIDEO -> @Suppress("DEPRECATION") ThumbnailUtils.createVideoThumbnail(f.path, MediaStore.Video.Thumbnails.MINI_KIND)
        Kind.APK -> {
            val pm = ctx.packageManager
            val info = pm.getPackageArchiveInfo(f.path, 0)
            info?.applicationInfo?.let {
                it.sourceDir = f.path; it.publicSourceDir = f.path
                val d = it.loadIcon(pm)
                val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
                d.setBounds(0, 0, px, px); d.draw(Canvas(b)); b
            }
        }
        else -> null
    }
}
