package com.mbclone.tvfm

import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/** Applies the saved appearance before any file browser or viewer creates its views. */
class MbFilesApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Appearance.apply(this)
    }
}

object Appearance {
    private const val KEY = "appearance"
    const val SYSTEM = "system"
    const val LIGHT = "light"
    const val DARK = "dark"

    fun current(ctx: Context): String = ctx.getSharedPreferences("main", Context.MODE_PRIVATE)
        .getString(KEY, SYSTEM) ?: SYSTEM

    fun apply(ctx: Context) {
        val mode = when (current(ctx)) {
            LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            DARK -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    fun choose(ctx: Context, value: String) {
        ctx.getSharedPreferences("main", Context.MODE_PRIVATE).edit().putString(KEY, value).apply()
        // AppCompat recreates the screen so every view and dialog picks up the new palette.
        apply(ctx)
    }
}
