package com.arch.browser

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.RECORD_AUDIO
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.arch.browser.tab.PermissionAsk
import com.arch.browser.tab.PermissionAsk.Companion.CAMERA
import com.arch.browser.tab.PermissionAsk.Companion.LOCATION
import com.arch.browser.tab.PermissionAsk.Companion.MICROPHONE
import com.arch.browser.tab.TabModel
import com.arch.browser.ui.choose
import com.arch.browser.ui.toast
import com.arch.browser.util.ServiceLocator

/**
 * Asks the user when a page wants the camera, microphone or location: one question at a time, and only
 * for the tab on screen (other tabs wait until they are selected). Create it before [activity] starts.
 */
class SitePermissions(private val activity: AppCompatActivity, private val activeTab: () -> Long) {

    private val prefs get() = ServiceLocator.prefs

    private val waiting = ArrayList<PermissionAsk>()

    /** The question being settled: [dialog] is showing, or Android is asking for the app's own permission. */
    private var current: PermissionAsk? = null
    private var dialog: AlertDialog? = null

    /** Answers given in private tabs, by tab, "what|site". Memory only, gone with the tab. */
    private val privateAnswers = HashMap<Long, HashMap<String, Boolean>>()

    /** Sites that asked in a tab, so that [edit] can offer embedded ones too. */
    private val asked = HashMap<Long, LinkedHashSet<String>>()

    private val runtime = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val ask = current ?: return@registerForActivityResult // asked by an Activity that is gone
        // Not the result map: it is empty when Android dropped the request.
        val granted = ask.wants.all(::appHas)
        if (!granted) activity.toast(R.string.site_no_app_permission)
        finish(ask, granted)
    }

    fun ask(ask: PermissionAsk) {
        val site = ask.site
        if (activity.isFinishing || activity.isDestroyed || site == null) return ask.answer(false)
        asked.getOrPut(ask.tab.id) { LinkedHashSet() } += site
        if (decide(ask) == false) return ask.answer(false)
        waiting += ask
        next()
    }

    /** WebView withdrew the question [source] of [tab]; null: the tab's page is being destroyed. */
    fun withdraw(tab: TabModel, source: Any?) {
        val gone = waiting.filter { it.tab == tab && (source == null || it.source == source) }
        waiting.removeAll(gone.toSet())
        gone.forEach { it.answer(false) }
        if (source == null) {
            privateAnswers.remove(tab.id)
            asked.remove(tab.id)
        }
        val ask = current?.takeIf { it.tab == tab && (source == null || it.source == source) } ?: return
        ask.answer(false)
        if (dialog != null) finish(ask, false) // else Android's own question is still up; [runtime] goes on
    }

    /** Another tab came on screen: put away a question that belongs to the old one, show what this one asked. */
    fun tabChanged() {
        val ask = current
        if (ask != null && dialog != null && ask.tab.id != activeTab()) {
            closeDialog()
            current = null
            waiting.add(0, ask)
        }
        next()
    }

    /** The Activity is going away. */
    fun denyAll() {
        closeDialog()
        val all = waiting + listOfNotNull(current)
        waiting.clear()
        current = null
        all.forEach { it.answer(false) }
    }

    private fun next() {
        if (current != null) return
        val ask = waiting.firstOrNull { it.tab.id == activeTab() } ?: return
        waiting.remove(ask)
        current = ask
        when (decide(ask)) { // again: the question before this one may have settled it
            true -> allow(ask)
            false -> finish(ask, false)
            null -> show(ask)
        }
    }

    private fun show(ask: PermissionAsk) {
        val names = ask.wants.filter { answer(ask.tab, ask.site!!, it) == null }.joinToString { label(it) }
        dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.site_ask_title)
            // In the message, not the title: a title is cut off, and a long host could hide its real end.
            .setMessage(activity.getString(R.string.site_ask, ask.site, names))
            .setPositiveButton(R.string.site_allow) { _, _ ->
                dialog = null
                remember(ask, true)
                allow(ask)
            }
            .setNegativeButton(R.string.site_block) { _, _ ->
                dialog = null
                remember(ask, false)
                finish(ask, false)
            }
            .setOnCancelListener { finish(ask, false) } // no answer: refuse now, ask again next time
            .show()
    }

    private fun allow(ask: PermissionAsk) {
        val missing = ask.wants.filterNot(::appHas)
        if (missing.isEmpty()) finish(ask, true) else runtime.launch(missing.flatMap(::appPermissions).toTypedArray())
    }

    private fun finish(ask: PermissionAsk, allowed: Boolean) {
        closeDialog()
        current = null
        ask.answer(allowed)
        next()
    }

    private fun closeDialog() {
        dialog?.dismiss()
        dialog = null
    }

    private fun appPermissions(what: String) = when (what) {
        CAMERA -> listOf(android.Manifest.permission.CAMERA)
        MICROPHONE -> listOf(RECORD_AUDIO)
        else -> listOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
    }

    /** For location the approximate one, which the user may choose, is enough. */
    private fun appHas(what: String) = appPermissions(what).any {
        ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED
    }

    // ---- remembered answers ----

    private fun decide(ask: PermissionAsk) = ask.decide { answer(ask.tab, ask.site!!, it) }

    /** Private tabs respect a stored refusal, but a stored permission would tell the site who is back. */
    private fun answer(tab: TabModel, site: String, what: String): Boolean? {
        val stored = prefs.permission(site, what)
        if (!tab.isPrivate) return stored
        return privateAnswers[tab.id]?.get("$what|$site") ?: stored.takeIf { it == false }
    }

    private fun setAnswer(tab: TabModel, site: String, what: String, allowed: Boolean?) {
        if (!tab.isPrivate) return prefs.setPermission(site, what, allowed)
        val answers = privateAnswers.getOrPut(tab.id) { HashMap() }
        if (allowed == null) answers.remove("$what|$site") else answers["$what|$site"] = allowed
    }

    private fun remember(ask: PermissionAsk, allowed: Boolean) =
        ask.wants.filter { answer(ask.tab, ask.site!!, it) == null }.forEach { setAnswer(ask.tab, ask.site!!, it, allowed) }

    // ---- page info ----

    /** The answers for the page in [tab] and for embedded sites that asked there, and its cookies. */
    fun edit(tab: TabModel) {
        val page = PermissionAsk.site(Uri.parse(tab.url))
        val sites = listOfNotNull(page) + asked[tab.id].orEmpty().filter { it != page }
        val rows = sites.flatMap { site ->
            listOf(CAMERA, MICROPHONE, LOCATION)
                .filter { site == page || answer(tab, site, it) != null }
                .map { what ->
                    val name = if (site == page) label(what) else "${label(what)} ($site)"
                    "$name: ${state(answer(tab, site, what))}" to { change(tab, site, what) }
                }
        }
        val cookies = activity.getString(R.string.site_cookies) to {
            activity.startActivity(Intent(activity, CookiesActivity::class.java))
        }
        activity.choose(activity.getString(R.string.site_settings), rows + cookies)
    }

    private fun change(tab: TabModel, site: String, what: String) =
        activity.choose("${label(what)}: $site", listOf(true, false, null).map { allowed ->
            state(allowed) to {
                val before = answer(tab, site, what)
                setAnswer(tab, site, what, allowed)
                // A running camera or microphone only stops with the page.
                if (before == true && allowed != true) tab.webView?.reload()
            }
        })

    private fun state(allowed: Boolean?) = activity.getString(
        when (allowed) {
            true -> R.string.site_allowed
            false -> R.string.site_blocked
            null -> R.string.site_ask_first
        }
    )

    private fun label(what: String) = activity.getString(
        when (what) {
            CAMERA -> R.string.site_camera
            MICROPHONE -> R.string.site_microphone
            else -> R.string.site_location
        }
    )
}
