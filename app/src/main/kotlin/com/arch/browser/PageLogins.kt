package com.arch.browser

import androidx.annotation.StringRes
import androidx.lifecycle.lifecycleScope
import com.arch.browser.data.Login
import com.arch.browser.data.Logins
import com.arch.browser.engine.LoginForms
import com.arch.browser.tab.TabModel
import com.arch.browser.ui.Unlock
import com.arch.browser.ui.choose
import com.arch.browser.ui.editLogin
import com.arch.browser.ui.saveLogin
import com.arch.browser.ui.toast
import com.arch.browser.util.ServiceLocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONTokener

/** Fills and saves the login of the page on screen. Create it with the activity. */
class PageLogins(
    private val activity: MainActivity,
    private val current: () -> TabModel?,
    private val say: (text: String, action: Int, onAction: (() -> Unit)?) -> Unit,
) {
    private val unlock = Unlock(activity)
    private val logins by lazy { Logins(ServiceLocator.database) }

    /** Lines for the page tools. Nothing is saved from private tabs. */
    fun list(tab: TabModel): List<Pair<String, () -> Unit>> {
        val host = Logins.host(tab.url) ?: return emptyList()
        return listOfNotNull(
            activity.getString(R.string.passwords_fill) to { fill(tab, host) },
            if (tab.isPrivate) null else activity.getString(R.string.passwords_save) to { unlock.run { save(tab, host) } },
        )
    }

    /** A page finished loading: offer to fill it if there is a login for it and a form to put it in. */
    fun offer() {
        val tab = current() ?: return
        val host = Logins.host(tab.url) ?: return
        activity.lifecycleScope.launch {
            if (withContext(Dispatchers.IO) { logins.forHost(host) }.isEmpty()) return@launch
            tab.webView?.evaluateJavascript(LoginForms.PROBE) {
                if (it == "true" && shows(tab, host)) {
                    say(activity.getString(R.string.passwords_offer, host), R.string.passwords_fill_short) { fill(tab, host) }
                }
            }
        }
    }

    /** Is [tab] still on screen with a page of [host]? What the page itself says about that doesn't count. */
    private fun shows(tab: TabModel, host: String) = current() === tab && Logins.host(tab.webView?.url.orEmpty()) == host

    private fun fill(tab: TabModel, host: String) {
        activity.lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) { logins.forHost(host) }
            when (found.size) {
                0 -> say(activity.getString(R.string.passwords_none, host), 0, null)
                1 -> fill(tab, found[0])
                else -> activity.choose(host, found.map { login ->
                    login.username.ifEmpty { activity.getString(R.string.passwords_no_user) } to { fill(tab, login) }
                }, secure = true)
            }
        }
    }

    private fun fill(tab: TabModel, login: Login) = unlock.run {
        activity.lifecycleScope.launch {
            val password = withContext(Dispatchers.IO) { logins.password(login) }
            val wv = tab.webView
            when {
                password == null -> tell(R.string.passwords_unreadable)
                wv == null || !shows(tab, login.host) -> tell(R.string.passwords_moved)
                else -> wv.evaluateJavascript(LoginForms.fill(login.host, login.username, password)) {
                    when (it) {
                        "\"filled\"" -> Unit
                        "\"user\"" -> tell(R.string.passwords_only_user)
                        "\"moved\"" -> tell(R.string.passwords_moved)
                        else -> tell(R.string.passwords_no_form)
                    }
                }
            }
        }
    }

    private fun save(tab: TabModel, host: String) {
        val wv = tab.webView ?: return
        wv.evaluateJavascript(LoginForms.read(host)) { json ->
            if (activity.isFinishing) return@evaluateJavascript
            if (json == "\"moved\"" || !shows(tab, host)) return@evaluateJavascript tell(R.string.passwords_page_left)
            val typed = runCatching { JSONTokener(json).nextValue() as? String }.getOrNull()?.split('\n', limit = 2)
            activity.editLogin(host, typed?.getOrNull(0).orEmpty(), typed?.getOrNull(1).orEmpty()) {
                // The dialog may have stayed open past the five minutes.
                unlock.run { activity.saveLogin(logins, it) { tell(R.string.passwords_saved) } }
            }
        }
    }

    private fun tell(@StringRes text: Int) = activity.toast(text)
}
