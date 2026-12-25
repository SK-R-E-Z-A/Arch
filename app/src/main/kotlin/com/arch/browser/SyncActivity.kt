package com.arch.browser

import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.annotation.PluralsRes
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.arch.browser.engine.Problem
import com.arch.browser.engine.Sync
import com.arch.browser.ui.ListScreen
import com.arch.browser.ui.askSecret
import com.arch.browser.ui.askText
import com.arch.browser.ui.confirm
import com.arch.browser.ui.toast
import com.arch.browser.util.Http
import com.arch.browser.util.Secrets
import com.arch.browser.util.ServiceLocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL

/** Sets up and runs WebDAV sync. */
class SyncActivity : ListScreen(R.string.passwords_sync_title, R.string.library_empty) {

    private val prefs = ServiceLocator.prefs
    private val baseFile by lazy { File(noBackupFilesDir, "sync-base.json") }
    private var running = false
    private var outcome = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        super.onCreate(savedInstanceState)
        // The explanation and the results are longer than the one line a row normally shows.
        binding.list.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                view.findViewById<TextView>(R.id.tv_tab_url).maxLines = Int.MAX_VALUE
            }

            override fun onChildViewDetachedFromWindow(view: View) = Unit
        })
        render()
    }

    private fun render(): Unit = show(buildList {
        val none = getString(R.string.passwords_sync_not_set)
        add(Row(getString(R.string.passwords_sync_address), prefs.davUrl.ifEmpty { none }) { idle { askAddress(prefs.davUrl) } })
        add(Row(getString(R.string.passwords_sync_user), prefs.davUser.ifEmpty { none }) { idle(::askUser) })
        val set = if (prefs.davPassword.isEmpty()) none else getString(R.string.passwords_sync_set)
        add(Row(getString(R.string.passwords_sync_password), set) { idle(::askPassword) })
        add(Row(getString(R.string.passwords_sync_now), if (running) getString(R.string.passwords_sync_running) else outcome) { sync() })
        if (prefs.davUrl.isNotEmpty()) add(Row(getString(R.string.passwords_sync_stop)) { idle(::askStop) })
        add(Row(getString(R.string.passwords_sync_about), getString(R.string.passwords_sync_about_text)))
    })

    /** Settings stay as they are while a sync is using them. */
    private fun idle(run: () -> Unit) {
        if (!running) run()
    }

    private fun askAddress(value: String) {
        askText(getString(R.string.passwords_sync_address), value.ifEmpty { "https://" }, getString(R.string.passwords_sync_address_hint)) {
            val old = Sync.fileUrl(prefs.davUrl)
            val new = Sync.fileUrl(it)
            if (new == null) {
                toast(R.string.passwords_sync_bad_address)
                return@askText askAddress(it)
            }
            if (new != old) {
                baseFile.delete()
                // Or someone holding the phone could have the password sent to a server of their own.
                if (prefs.davPassword.isNotEmpty() && (old == null || !Http.sameOrigin(URL(old), URL(new)))) {
                    prefs.davPassword = ""
                    toast(R.string.passwords_sync_password_cleared)
                }
                outcome = ""
            }
            prefs.davUrl = it
            render()
        }
    }

    private fun askUser(): Unit = askText(getString(R.string.passwords_sync_user), prefs.davUser) {
        if (it != prefs.davUser) {
            baseFile.delete()
            prefs.davUser = it
            outcome = ""
        }
        render()
    }

    private fun askPassword(): Unit = askSecret(getString(R.string.passwords_sync_password)) { password ->
        if (password.isEmpty()) return@askSecret
        lifecycleScope.launch {
            val secret = withContext(Dispatchers.IO) { runCatching { Secrets.encrypt(password) }.getOrNull() }
            if (secret == null) toast(R.string.passwords_sync_keystore) else prefs.davPassword = secret
            render()
        }
    }

    private fun askStop(): Unit =
        confirm(getString(R.string.passwords_sync_stop_title), getString(R.string.passwords_sync_stop_message), R.string.passwords_sync_stop) {
            prefs.davUrl = ""
            prefs.davUser = ""
            prefs.davPassword = ""
            baseFile.delete()
            outcome = ""
            render()
        }

    private fun sync(allowMassDelete: Boolean = false) {
        if (running) return
        running = true
        render()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                Sync(ServiceLocator.database, prefs, baseFile, { ServiceLocator.filters.reload() }).run(allowMassDelete)
            }
            running = false
            outcome = when (result) {
                is Sync.Result.Done -> describe(result)
                is Sync.Result.Failed -> describe(result)
                is Sync.Result.MassDelete -> getString(R.string.passwords_sync_nothing_changed)
            }
            render()
            if (result is Sync.Result.MassDelete) askMassDelete(result)
        }
    }

    private fun askMassDelete(found: Sync.Result.MassDelete) {
        val message = if (found.onServer) R.plurals.passwords_sync_mass_server else R.plurals.passwords_sync_mass_message
        AlertDialog.Builder(this)
            .setTitle(R.string.passwords_sync_mass_title)
            .setMessage(resources.getQuantityString(message, found.total, found.removed, found.total))
            .setPositiveButton(R.string.passwords_sync_mass_apply) { _, _ -> sync(allowMassDelete = true) }
            .setNegativeButton(R.string.passwords_sync_mass_keep) { _, _ ->
                baseFile.delete() // like a first sync: both sides get everything
                sync()
            }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    private fun describe(done: Sync.Result.Done): String {
        fun count(@PluralsRes text: Int, n: Int) = if (n == 0) null else resources.getQuantityString(text, n, n)
        return listOfNotNull(
            count(R.plurals.passwords_sync_added, done.added),
            count(R.plurals.passwords_sync_changed, done.changed),
            count(R.plurals.passwords_sync_removed, done.removed),
            if (done.rules) getString(R.string.passwords_sync_rules) else null,
            if (done.sent) getString(R.string.passwords_sync_sent) else null,
        ).joinToString(" ").ifEmpty { getString(R.string.passwords_sync_up_to_date) }
    }

    private fun describe(failed: Sync.Result.Failed): String = when (failed.problem) {
        Problem.ADDRESS -> getString(R.string.passwords_sync_bad_address)
        Problem.PASSWORD -> getString(R.string.passwords_sync_no_password)
        Problem.DENIED -> getString(R.string.passwords_sync_denied)
        Problem.FOLDER -> getString(R.string.passwords_sync_no_folder)
        Problem.HTTP -> getString(R.string.passwords_sync_http, failed.code)
        Problem.REDIRECT -> getString(R.string.passwords_sync_redirect)
        Problem.NETWORK -> getString(R.string.passwords_sync_network)
        Problem.BAD_FILE -> getString(R.string.passwords_sync_bad_file)
        Problem.NEWER -> getString(R.string.passwords_sync_newer)
        Problem.NO_ETAG -> getString(R.string.passwords_sync_no_etag)
        Problem.CONFLICT -> getString(R.string.passwords_sync_conflict)
        Problem.TOO_MUCH -> getString(R.string.passwords_sync_too_much)
        Problem.STORAGE -> getString(R.string.passwords_sync_storage)
    }
}
