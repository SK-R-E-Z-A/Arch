package com.arch.browser.ui

import android.app.Activity
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog

/** A dialog has its own window, so the activity's FLAG_SECURE does not cover it. */
fun AlertDialog.Builder.show(secure: Boolean): AlertDialog = create().apply {
    if (secure) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    show()
}

private val Activity.isSecure get() = window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

/** A titled list; tapping a line runs it. */
fun Activity.choose(title: String, actions: List<Pair<String, () -> Unit>>, secure: Boolean = isSecure) {
    if (actions.isEmpty() || isFinishing) return
    AlertDialog.Builder(this)
        .setTitle(title)
        .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
        .show(secure)
}

fun Activity.confirm(title: String, message: String, @StringRes ok: Int, secure: Boolean = isSecure, run: () -> Unit) {
    if (isFinishing) return
    AlertDialog.Builder(this)
        .setTitle(title)
        .setMessage(message)
        .setPositiveButton(ok) { _, _ -> run() }
        .setNegativeButton(android.R.string.cancel, null)
        .show(secure)
}

/** Address fields start with "https://"; drop it when a whole address was typed or pasted after it. */
internal fun unprefilled(text: String) = text.trim().replaceFirst(Regex("^https://(?=https?://)", RegexOption.IGNORE_CASE), "")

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
        .setPositiveButton(android.R.string.ok) { _, _ -> done(unprefilled(input.text.toString())) }
        .setNegativeButton(android.R.string.cancel, null)
        .show(secret || isSecure)
}

fun Activity.toast(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
fun Activity.toast(@StringRes text: Int) = toast(getString(text))
