package com.arch.browser.ui

import android.app.Activity
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog

/** A titled list; tapping a line runs it. */
fun Activity.choose(title: String, actions: List<Pair<String, () -> Unit>>) {
    if (actions.isEmpty() || isFinishing) return
    AlertDialog.Builder(this)
        .setTitle(title)
        .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
        .show()
}

fun Activity.confirm(title: String, message: String, @StringRes ok: Int, run: () -> Unit) {
    if (isFinishing) return
    AlertDialog.Builder(this)
        .setTitle(title)
        .setMessage(message)
        .setPositiveButton(ok) { _, _ -> run() }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}

fun Activity.askText(title: String, value: String = "", hint: String = "", secret: Boolean = false, done: (String) -> Unit) {
    if (isFinishing) return
    val input = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_TEXT or
            if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setText(value)
        setHint(hint)
        setSelection(text.length)
    }
    val pad = (20 * resources.displayMetrics.density).toInt()
    AlertDialog.Builder(this)
        .setTitle(title)
        .setView(FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) })
        .setPositiveButton(android.R.string.ok) { _, _ -> done(input.text.toString().trim()) }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}

fun Activity.toast(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
fun Activity.toast(@StringRes text: Int) = toast(getString(text))
