package com.mbclone.tvfm

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.ui.PlayerView
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/** Cuts, strips or re-packs video without re-encoding (so it is instant and loses no quality). */
object Trimmer {
    class Cancelled : IOException("Cancelled")

    /**
     * Copies the chosen part of [src] into a new MP4 at [dst].
     * [rotation] (0/90/180/270) is only a "play it turned" flag in the file; the pictures are not touched.
     */
    fun run(src: File, dst: File, startUs: Long, endUs: Long, keepVideo: Boolean, keepAudio: Boolean,
            rotation: Int, progress: (Int) -> Unit, cancelled: () -> Boolean) {
        val ex = MediaExtractor()
        var mux: MediaMuxer? = null
        var started = false
        try {
            ex.setDataSource(src.path)
            mux = MediaMuxer(dst.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val map = HashMap<Int, Int>()
            var videoTrack = -1
            var baseRot = 0
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                val isVideo = mime.startsWith("video/"); val isAudio = mime.startsWith("audio/")
                if ((isVideo && keepVideo) || (isAudio && keepAudio)) {
                    map[i] = mux.addTrack(f)
                    if (isVideo) { videoTrack = i; baseRot = if (f.containsKey(MediaFormat.KEY_ROTATION)) f.getInteger(MediaFormat.KEY_ROTATION) else 0 }
                }
            }
            if (map.isEmpty()) throw IOException("This file has nothing of the requested kind (video/audio)")
            mux.setOrientationHint((baseRot + rotation) % 360)

            // Find where the picture really starts: the key-frame at or before the chosen start point.
            var baseUs = startUs
            if (videoTrack >= 0) {
                ex.selectTrack(videoTrack)
                ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                if (ex.sampleTime >= 0) baseUs = ex.sampleTime
                ex.unselectTrack(videoTrack)
            }
            map.keys.forEach { ex.selectTrack(it) }
            ex.seekTo(baseUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            mux.start(); started = true
            val buf = ByteBuffer.allocate(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            val finished = HashSet<Int>()
            val span = (endUs - baseUs).coerceAtLeast(1)
            while (finished.size < map.size) {
                if (cancelled()) throw Cancelled()
                val track = ex.sampleTrackIndex
                if (track < 0) break
                val t = ex.sampleTime
                if (t > endUs) { finished.add(track); ex.unselectTrack(track); continue }
                if (t >= baseUs) {
                    buf.clear()
                    val size = ex.readSampleData(buf, 0)
                    if (size < 0) break
                    info.set(0, size, t - baseUs, if ((ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    mux.writeSampleData(map[track]!!, buf, info)
                    progress(((t - baseUs) * 100 / span).toInt().coerceIn(0, 100))
                }
                ex.advance()
            }
        } finally {
            try { if (started) mux?.stop() } catch (_: Throwable) { }
            try { mux?.release() } catch (_: Throwable) { }
            ex.release()
        }
    }
}

/** The strip under the picture: shows the whole video, the part you keep, and where you are. */
class TrimBar(ctx: Context) : View(ctx) {
    var duration = 1L
    var pos = 0L
    var start = 0L
    var end = 1L
    var onSeek: ((Long) -> Unit)? = null
    var onToggle: (() -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    init {
        isFocusable = true
        background = ctx.getDrawable(R.drawable.bg_focusable)
        minimumHeight = (64 * ctx.resources.displayMetrics.density).toInt()
    }

    fun fmt(ms: Long): String {
        val s = ms / 1000; val d = (ms % 1000) / 100
        return "%d:%02d.%d".format(s / 60, s % 60, d)
    }

    override fun onDraw(c: Canvas) {
        val dn = resources.displayMetrics.density
        val pad = 14 * dn
        val w = width - 2 * pad
        val top = height / 2f - 9 * dn
        fun x(ms: Long) = pad + w * (ms.toFloat() / duration.coerceAtLeast(1))
        p.style = Paint.Style.FILL
        p.color = 0xFF39414F.toInt(); r.set(pad, top, pad + w, top + 18 * dn); c.drawRoundRect(r, 6 * dn, 6 * dn, p)
        p.color = 0xFF4C9AFF.toInt(); r.set(x(start), top, x(end), top + 18 * dn); c.drawRoundRect(r, 6 * dn, 6 * dn, p)
        p.color = Color.WHITE
        c.drawRect(x(start) - 2 * dn, top - 8 * dn, x(start) + 2 * dn, top + 26 * dn, p)         // start marker
        c.drawRect(x(end) - 2 * dn, top - 8 * dn, x(end) + 2 * dn, top + 26 * dn, p)             // end marker
        p.color = 0xFFFFB300.toInt(); c.drawRect(x(pos) - 1.5f * dn, top - 12 * dn, x(pos) + 1.5f * dn, top + 30 * dn, p)   // playhead
        p.color = Color.WHITE; p.textSize = 12 * dn
        c.drawText("${fmt(pos)} / ${fmt(duration)}     keep ${fmt(start)} → ${fmt(end)}  (${fmt(end - start)})", pad, height - 6 * dn, p)
    }

    override fun onKeyDown(code: Int, ev: KeyEvent): Boolean {
        val step = when { ev.repeatCount < 6 -> 1000L; ev.repeatCount < 20 -> 5000L; else -> 15000L }
        when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> { onSeek?.invoke((pos + step).coerceAtMost(duration)); return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> { onSeek?.invoke((pos - step).coerceAtLeast(0)); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { onToggle?.invoke(); return true }
        }
        return super.onKeyDown(code, ev)
    }
}

/**
 * Video editor: trim (lossless), remove sound, save only the sound, rotate, and shrink the size (re-encode).
 * Uses Android's own MediaExtractor/MediaMuxer for the lossless part and Media3 Transformer for shrinking.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class VideoEditorActivity : AppCompatActivity() {
    private lateinit var file: File
    private lateinit var player: ExoPlayer
    private lateinit var bar: TrimBar
    private lateinit var hint: TextView
    private val ui = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()
    private var rotation = 0
    private var busy = false
    private var cancel = false
    private var transformer: Transformer? = null

    private val tick = object : Runnable {
        override fun run() {
            val d = player.duration
            if (d > 0) {
                if (bar.duration != d && bar.end <= 1L) { bar.duration = d; bar.end = d }
                bar.duration = d
                bar.pos = player.currentPosition
                // "Play selection": stop at the end marker.
                if (player.isPlaying && bar.pos >= bar.end) { player.pause(); player.seekTo(bar.end) }
                bar.invalidate()
            }
            ui.postDelayed(this, 100)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        file = File(intent.getStringExtra("path") ?: run { finish(); return })
        val dp = { v: Int -> Ui.dp(this, v) }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.bg)) }
        val pv = PlayerView(this).apply { useController = false; setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING); setBackgroundColor(Color.BLACK) }
        player = ExoPlayer.Builder(this).build()
        pv.player = player
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        player.prepare()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && bar.end <= 1L) { bar.duration = player.duration; bar.end = player.duration; bar.invalidate() }
            }
        })

        bar = TrimBar(this)
        bar.onSeek = { player.seekTo(it); bar.pos = it; bar.invalidate() }
        bar.onToggle = { togglePlay() }
        hint = TextView(this).apply { textSize = 12f; setTextColor(getColor(R.color.text_dim)); setPadding(dp(16), dp(4), dp(16), dp(2)) }
        hint.text = "${file.name}   •   LEFT/RIGHT move through the video, OK plays/pauses, then use the buttons"

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), dp(2), dp(12), dp(2)) }
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), dp(2), dp(12), dp(8)) }
        row1.addView(Ui.button(this, "Play / Pause") { togglePlay() })
        row1.addView(Ui.button(this, "◀ 0.1s") { bar.onSeek?.invoke((bar.pos - 100).coerceAtLeast(0)) })
        row1.addView(Ui.button(this, "0.1s ▶") { bar.onSeek?.invoke((bar.pos + 100).coerceAtMost(bar.duration)) })
        row1.addView(Ui.button(this, "Set START here") { setStart() })
        row1.addView(Ui.button(this, "Set END here") { setEnd() })
        row1.addView(Ui.button(this, "Play selection") { playSelection() })
        val rot = Ui.button(this, "Rotate: 0°") { }
        rot.setOnClickListener { rotation = (rotation + 90) % 360; rot.text = "Rotate: $rotation°" }
        row2.addView(Ui.button(this, "Save trimmed") { export(keepVideo = true, keepAudio = true, tag = "trim") })
        row2.addView(Ui.button(this, "Remove sound") { export(keepVideo = true, keepAudio = false, tag = "mute") })
        row2.addView(Ui.button(this, "Save sound only") { export(keepVideo = false, keepAudio = true, tag = "audio") })
        row2.addView(rot)
        row2.addView(Ui.button(this, "Shrink size…") { shrinkDialog() })
        row2.addView(Ui.button(this, "Close") { finish() })
        val hs1 = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row1) }
        val hs2 = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row2) }

        root.addView(pv, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(bar, LinearLayout.LayoutParams(-1, dp(64)).apply { setMargins(dp(12), dp(6), dp(12), 0) })
        root.addView(hint); root.addView(hs1); root.addView(hs2)
        setContentView(root)
        bar.requestFocus()
        ui.post(tick)
    }

    private fun togglePlay() {
        if (player.isPlaying) player.pause() else {
            if (player.currentPosition >= bar.end) player.seekTo(bar.start)
            player.play()
        }
    }

    private fun setStart() {
        if (bar.pos >= bar.end) { Util.toast(this, "The start must be before the end"); return }
        bar.start = bar.pos; bar.invalidate(); hint.text = "Start set at ${bar.fmt(bar.start)}"
    }

    private fun setEnd() {
        if (bar.pos <= bar.start) { Util.toast(this, "The end must be after the start"); return }
        bar.end = bar.pos; bar.invalidate(); hint.text = "End set at ${bar.fmt(bar.end)}"
    }

    private fun playSelection() { player.seekTo(bar.start); player.play() }

    // ---------- Output file handling ----------

    /** Where the finished file will be: next to the original, never overwriting anything. */
    private fun target(tag: String, ext: String): File {
        val dir = file.parentFile ?: cacheDir
        return Ops.uniqueName(dir, "${file.nameWithoutExtension}_$tag.$ext", false)
    }

    private fun progressBox(title: String, onCancel: () -> Unit): Triple<AlertDialog, ProgressBar, TextView> {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(this@VideoEditorActivity, 24), Ui.dp(this@VideoEditorActivity, 12), Ui.dp(this@VideoEditorActivity, 24), 0) }
        val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val tv = TextView(this).apply { textSize = 14f; setTextColor(getColor(R.color.text_dim)); text = "Working…" }
        box.addView(pb, LinearLayout.LayoutParams(-1, Ui.dp(this, 16))); box.addView(tv)
        val d = AlertDialog.Builder(this, R.style.DialogTheme).setTitle(title).setView(box).setCancelable(false)
            .setNegativeButton("Cancel", null).create()
        d.show()
        d.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { onCancel(); (it as TextView).text = "Cancelling…"; it.isEnabled = false }
        return Triple(d, pb, tv)
    }

    private fun finishedMsg(out: File) {
        MediaScannerConnection.scanFile(this, arrayOf(out.path), null, null)
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Saved").setMessage("${out.name}\n${Util.size(out.length())}\nin ${out.parent}")
            .setPositiveButton("OK", null).showTv()
    }

    // ---------- Lossless save ----------

    private fun export(keepVideo: Boolean, keepAudio: Boolean, tag: String) {
        if (busy) return
        val dir = file.parentFile ?: return
        if (!Fs.canWritePlain(dir)) {
            Util.toast(this, "Cannot save in this folder. Move the video to the internal storage first."); return
        }
        val ext = if (keepVideo) "mp4" else "m4a"
        val out = target(tag, ext)
        val part = File(dir, "." + out.name + ".part")
        busy = true; cancel = false
        player.pause()
        val (dlg, pb, tv) = progressBox("Saving") { cancel = true }
        val startUs = bar.start * 1000; val endUs = bar.end * 1000
        bg.execute {
            var err: String? = null
            try {
                Trimmer.run(file, part, startUs, endUs, keepVideo, keepAudio, rotation, { p -> ui.post { pb.progress = p; tv.text = "$p %" } }, { cancel })
                if (!part.renameTo(out)) throw IOException("Cannot create the output file")
            } catch (e: Trimmer.Cancelled) { err = "Cancelled"
            } catch (e: Throwable) {
                err = "This video's format cannot be cut without re-encoding (${e.message}). Try \"Shrink size…\", which re-encodes it."
            } finally { if (part.exists()) part.delete() }
            ui.post {
                dlg.dismiss(); busy = false
                if (err == null) finishedMsg(out) else if (err != "Cancelled") AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Could not save").setMessage(err).setPositiveButton("OK", null).showTv()
                else Util.toast(this, "Cancelled")
            }
        }
    }

    // ---------- Re-encode (shrink) ----------

    private fun shrinkDialog() {
        if (busy) return
        val names = arrayOf("1080p (Full HD)", "720p (HD)", "480p", "360p (smallest)")
        val heights = intArrayOf(1080, 720, 480, 360)
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Shrink to…")
            .setItems(names) { _, i -> shrink(heights[i]) }.showTv()
    }

    private fun shrink(height: Int) {
        val dir = file.parentFile ?: return
        if (!Fs.canWritePlain(dir)) { Util.toast(this, "Cannot save in this folder. Move the video to the internal storage first."); return }
        val out = target("${height}p", "mp4")
        val part = File(dir, "." + out.name + ".part")
        busy = true
        player.pause()
        val clip = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(bar.start).setEndPositionMs(bar.end).build()
        val item = MediaItem.Builder().setUri(Uri.fromFile(file)).setClippingConfiguration(clip).build()
        val effects = ArrayList<androidx.media3.common.Effect>()
        effects.add(Presentation.createForHeight(height))
        if (rotation != 0) effects.add(androidx.media3.effect.ScaleAndRotateTransformation.Builder().setRotationDegrees(-rotation.toFloat()).build())
        val edited = EditedMediaItem.Builder(item).setEffects(Effects(emptyList(), effects)).build()
        val (dlg, pb, tv) = progressBox("Shrinking to ${height}p") { transformer?.cancel() }
        val t = Transformer.Builder(this).setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    ui.removeCallbacksAndMessages(null); ui.post(tick)
                    dlg.dismiss(); busy = false
                    if (part.renameTo(out)) finishedMsg(out) else Util.toast(this@VideoEditorActivity, "Cannot create the output file")
                }
                override fun onError(composition: Composition, exportResult: ExportResult, e: ExportException) {
                    ui.removeCallbacksAndMessages(null); ui.post(tick)
                    dlg.dismiss(); busy = false; part.delete()
                    if (e.errorCode != ExportException.ERROR_CODE_FAILED_RUNTIME_CHECK || e.message?.contains("cancel", true) != true)
                        AlertDialog.Builder(this@VideoEditorActivity, R.style.DialogTheme).setTitle("Could not shrink").setMessage(e.message ?: e.errorCodeName).setPositiveButton("OK", null).showTv()
                }
            }).build()
        transformer = t
        t.start(edited, part.path)
        // Show how far along it is.
        val holder = ProgressHolder()
        ui.post(object : Runnable {
            override fun run() {
                if (!busy) return
                if (t.getProgress(holder) != Transformer.PROGRESS_STATE_NOT_STARTED) { pb.progress = holder.progress; tv.text = "${holder.progress} %" }
                ui.postDelayed(this, 500)
            }
        })
    }

    override fun onStop() { super.onStop(); player.pause() }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        transformer?.cancel()
        player.release()
        super.onDestroy()
    }
}
