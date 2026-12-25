package com.arch.browser.ui

import android.app.Activity
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.arch.browser.R
import com.arch.browser.data.Logins
import com.arch.browser.data.PlainLogin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Like show(), but kept out of screenshots and the list of recent apps. A dialog has its own window, so the activity's flag is not enough. */
private fun AlertDialog.Builder.showSecure(): AlertDialog = create().apply {
    window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    show()
}

/** A field that neither autofill, the keyboard's memory nor saved instance state may keep. */
private fun Activity.field(@StringRes label: Int, value: String, secret: Boolean) = EditText(this).apply {
    inputType = InputType.TYPE_CLASS_TEXT or
        if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    isSaveEnabled = false
    setHint(label)
    setText(value)
}

private fun Activity.column(vararg views: View) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    val pad = (20 * resources.displayMetrics.density).toInt()
    setPadding(pad, pad / 2, pad, 0)
    views.forEach { addView(it) }
}

/** Ask for a password; [done] gets it exactly as typed. */
fun Activity.askSecret(title: String, done: (String) -> Unit) {
    if (isFinishing) return
    val input = field(R.string.passwords_password, "", secret = true)
    AlertDialog.Builder(this)
        .setTitle(title)
        .setView(column(input))
        .setPositiveButton(android.R.string.ok) { _, _ -> done(input.text.toString()) }
        .setNegativeButton(android.R.string.cancel, null)
        .showSecure()
}

/** Show and edit a login. The site can be typed only if [host] is null. */
fun Activity.editLogin(host: String?, username: String = "", password: String = "", done: (PlainLogin) -> Unit): AlertDialog {
    val site = field(R.string.passwords_site, "", secret = false)
    val user = field(R.string.passwords_user, username, secret = false)
    val pass = field(R.string.passwords_password, password, secret = true)
    val show = CheckBox(this).apply {
        setText(R.string.passwords_show)
        isSaveEnabled = false
        setOnCheckedChangeListener { _, on ->
            pass.transformationMethod = if (on) null else PasswordTransformationMethod.getInstance()
        }
    }
    val dialog = AlertDialog.Builder(this)
        .setTitle(host ?: getString(R.string.passwords_add))
        .setView(if (host == null) column(site, user, pass, show) else column(user, pass, show))
        .setPositiveButton(R.string.save, null)
        .setNegativeButton(android.R.string.cancel, null)
        .showSecure()
    // Set here rather than on the builder, so that a mistake doesn't close the dialog.
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val typed = site.text.toString().trim()
        val to = host ?: Logins.host(if ("://" in typed) typed else "https://$typed")
        when {
            to == null -> toast(R.string.passwords_bad_site)
            pass.text.isEmpty() -> toast(R.string.passwords_no_password)
            else -> {
                dialog.dismiss()
                done(PlainLogin(to, user.text.toString(), pass.text.toString()))
            }
        }
    }
    return dialog
}

/** Store [login] (in row [id], if given), asking first if another saved password would be lost. */
fun AppCompatActivity.saveLogin(logins: Logins, login: PlainLogin, id: Long = 0, saved: () -> Unit) {
    fun write() {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { logins.save(login, id) }.isSuccess }
            if (ok) saved() else toast(R.string.passwords_not_saved)
        }
    }
    lifecycleScope.launch {
        val old = withContext(Dispatchers.IO) { logins.find(login.host, login.username) }
        if (old == null || old.id == id) return@launch write()
        val name = login.username.ifEmpty { getString(R.string.passwords_no_user) }
        confirm(
            getString(R.string.passwords_replace),
            getString(R.string.passwords_replace_message, name, login.host),
            R.string.passwords_replace_ok,
        ) { write() }
    }
}
