package com.mbclone.tvfm

import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File

/**
 * Plays video and music from the folder. Uses ExoPlayer, which handles MKV, MP4, AVI-in-MP4, MP3, FLAC and more.
 * Remote: OK = pause/play (and shows the bar), LEFT/RIGHT = jump 10 s, channel/next/previous keys = other file.
 */
class PlayerActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null
    private lateinit var view: PlayerView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val paths = intent.getStringArrayListExtra("paths") ?: arrayListOf()
        val start = intent.getIntExtra("index", 0).coerceIn(0, (paths.size - 1).coerceAtLeast(0))
        if (paths.isEmpty()) { finish(); return }

        view = PlayerView(this).apply {
            setShowNextButton(true); setShowPreviousButton(true)
            controllerShowTimeoutMs = 4000
            setBackgroundColor(0xFF000000.toInt())
        }
        setContentView(view)

        val p = ExoPlayer.Builder(this).build()
        player = p
        view.player = p
        // A playlist of every file of the same kind in the folder, starting at the chosen one.
        p.setMediaItems(paths.map {
            MediaItem.Builder().setUri(Uri.fromFile(File(it)))
                .setMediaMetadata(MediaMetadata.Builder().setTitle(File(it).nameWithoutExtension).build()).build()
        }, start, 0)
        p.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                Util.toast(this@PlayerActivity, "Cannot play this file: ${e.errorCodeName}")
                if (p.hasNextMediaItem()) { p.seekToNextMediaItem(); p.prepare() }
            }
        })
        p.prepare()
        p.playWhenReady = true
    }

    override fun onKeyDown(code: Int, ev: KeyEvent): Boolean {
        val p = player ?: return super.onKeyDown(code, ev)
        when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (!view.isControllerFullyVisible) { p.seekTo(p.currentPosition + 10_000); return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (!view.isControllerFullyVisible) { p.seekTo((p.currentPosition - 10_000).coerceAtLeast(0)); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (!view.isControllerFullyVisible) {
                if (p.isPlaying) p.pause() else p.play(); view.showController(); return true
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> {
                val cur = p.currentMediaItem?.localConfiguration?.uri?.path
                if (cur != null && Util.kindOf(File(cur), false) == Kind.VIDEO) {
                    p.pause(); startActivity(android.content.Intent(this, VideoEditorActivity::class.java).putExtra("path", cur)); return true
                }
            }
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> { p.seekToNextMediaItem(); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> { p.seekToPreviousMediaItem(); return true }
        }
        return super.onKeyDown(code, ev)
    }

    override fun onStop() { super.onStop(); player?.pause() }
    override fun onDestroy() { player?.release(); player = null; super.onDestroy() }
}
