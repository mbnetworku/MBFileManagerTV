package com.mbclone.tvfm

import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.concurrent.Executors

/** Basic text editor for .txt, .log, .json, .xml, .srt and similar files. */
class TextEditorActivity : AppCompatActivity() {
    private lateinit var file: File
    private lateinit var edit: EditText
    private var original = ""
    private val bg = Executors.newSingleThreadExecutor()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        file = File(intent.getStringExtra("path") ?: run { finish(); return })
        val scr = Ui.screen(this, file.name)
        scr.hint.text = file.path
        scr.bar.addView(Ui.button(this, "Save") { save(false) })
        scr.bar.addView(Ui.button(this, "Save and close") { save(true) })
        scr.bar.addView(Ui.button(this, "Close") { tryClose() })
        // The ListView from the shared screen is replaced by the editor.
        scr.root.removeView(scr.list)
        edit = EditText(this).apply {
            typeface = Typeface.MONOSPACE; textSize = 13f; gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(getColor(R.color.text)); setBackgroundColor(getColor(R.color.panel))
            setPadding(Ui.dp(this@TextEditorActivity, 12), Ui.dp(this@TextEditorActivity, 8), Ui.dp(this@TextEditorActivity, 12), Ui.dp(this@TextEditorActivity, 8))
        }
        scr.root.addView(edit, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(scr.root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = tryClose()
        })

        if (file.length() > 2 * 1024 * 1024) {      // keep the TV from running out of memory
            Util.toast(this, "File is larger than 2 MB; too big for the editor"); finish(); return
        }
        bg.execute {
            val text = try { file.readText() } catch (e: Throwable) { null }
            runOnUiThread {
                if (text == null) { Util.toast(this, "Cannot read this file"); finish() }
                else { original = text; edit.setText(text) }
            }
        }
    }

    private fun save(close: Boolean) {
        val text = edit.text.toString()
        bg.execute {
            try {
                Fs.openOut(applicationContext, file).use { it.write(text.toByteArray()) }
                runOnUiThread { original = text; Util.toast(this, "Saved"); if (close) finish() }
            } catch (e: Throwable) {
                runOnUiThread { Util.toast(this, "Could not save: ${Ops.explain(e)}") }
            }
        }
    }

    private fun tryClose() {
        if (edit.text.toString() == original) { finish(); return }
        AlertDialog.Builder(this, R.style.DialogTheme).setTitle("Unsaved changes")
            .setMessage("Close without saving?")
            .setNegativeButton("Keep editing", null)
            .setPositiveButton("Discard") { _, _ -> finish() }.showTv()
    }
}
