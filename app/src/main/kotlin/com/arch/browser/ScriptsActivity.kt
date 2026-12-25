package com.arch.browser

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.SQLException
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.arch.browser.engine.PageScripts
import com.arch.browser.engine.UserScript
import com.arch.browser.ui.ListScreen
import com.arch.browser.ui.askText
import com.arch.browser.ui.choose
import com.arch.browser.ui.confirm
import com.arch.browser.ui.toast
import com.arch.browser.util.Http
import com.arch.browser.util.ServiceLocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URL

/** The installed userscripts, and the only way to install one: nothing is saved before the user has seen what it may do. */
class ScriptsActivity : ListScreen(R.string.scripts_title, R.string.scripts_empty) {

    private val pageScripts get() = ServiceLocator.pageScripts

    /** From the start of a download until its install dialog is closed. */
    private var offering = false
    private val busy get() = offering || saving?.isActive == true

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) offer { readFile(uri) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        button(R.drawable.ic_add, R.string.scripts_add, ::add)
        lifecycleScope.launch { loadOnce(); update() }
        // A recreated screen has handled its address already.
        if (savedInstanceState == null) handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        update()
        saving?.let(::updateAfter) // the editor closes before its text is saved
    }

    private fun handle(intent: Intent) {
        val url = intent.getStringExtra(EXTRA_URL) ?: return
        intent.removeExtra(EXTRA_URL)
        offerUrl(url)
    }

    private suspend fun loadOnce() {
        if (pageScripts.scripts.isEmpty()) pageScripts.load()
    }

    private fun update(): Unit = show(buildList {
        if (!pageScripts.supportsUserScripts) add(
            Row(getString(R.string.scripts_unsupported), getString(R.string.scripts_unsupported_detail), R.drawable.ic_warning)
        )
        if (busy) add(Row(getString(R.string.scripts_busy), icon = R.drawable.ic_download))
        pageScripts.scripts.sortedBy { it.name.lowercase() }.forEach { s ->
            val sites = if (s.everySite) getString(R.string.scripts_every_site) else s.sites.take(5).joinToString(", ") { plain(it) }
            add(Row(label(s), getString(if (s.enabled) R.string.scripts_on else R.string.scripts_off, sites), R.drawable.ic_script) { actions(s) })
        }
    })

    private fun updateAfter(job: Job) {
        lifecycleScope.launch { job.join(); update() }
    }

    private fun label(s: UserScript) = plain("${s.name} ${s.version}")

    // ---- one script ----

    private fun actions(s: UserScript) = choose(label(s), buildList {
        add(getString(if (s.enabled) R.string.scripts_turn_off else R.string.scripts_turn_on) to { change { setEnabled(s.id, !s.enabled) } })
        add(getString(R.string.scripts_edit) to { edit(s) })
        if (isHttps(s.updateUrl)) add(getString(R.string.scripts_update) to { offerUrl(s.updateUrl) })
        add(getString(R.string.scripts_details) to { details(s) })
        add(getString(R.string.delete) to { delete(s) })
    })

    /** Finished even if this screen is closed. */
    private fun change(block: suspend PageScripts.() -> Unit) =
        updateAfter(ServiceLocator.scope.launch {
            try {
                pageScripts.block()
            } catch (e: SQLException) { // a full disk
                toast(plain(e.message ?: e.javaClass.simpleName))
            }
        })

    private fun edit(s: UserScript) {
        val draft = drafts[s.id] ?: return write(s.id, s.source)
        choose(label(s), listOf(
            getString(R.string.scripts_continue) to { write(s.id, draft) },
            getString(R.string.scripts_edit_saved) to { write(s.id, s.source) },
        ))
    }

    private fun details(s: UserScript) {
        AlertDialog.Builder(this)
            .setTitle(R.string.scripts_details)
            .setMessage(describe(s, s.updateUrl, null))
            .setPositiveButton(R.string.done, null)
            .show()
    }

    private fun delete(s: UserScript) =
        confirm(getString(R.string.scripts_delete_title), getString(R.string.scripts_delete_message, label(s)), R.string.delete) {
            drafts.remove(s.id)
            change { delete(s.id) }
        }

    // ---- adding ----

    private fun add() = choose(getString(R.string.scripts_add), buildList {
        drafts[NEW]?.let { draft -> add(getString(R.string.scripts_continue) to { write(NEW, draft) }) }
        add(getString(R.string.scripts_from_url) to {
            askText(getString(R.string.scripts_from_url), "https://") { if (it.isNotEmpty()) offerUrl(if ("://" in it) it else "https://$it") }
        })
        add(getString(R.string.scripts_from_file) to {
            try {
                pickFile.launch(arrayOf("*/*")) // file managers disagree about the type of a script
            } catch (e: ActivityNotFoundException) {
                toast(R.string.no_app)
            }
        })
        add(getString(R.string.scripts_new) to { write(NEW, TEMPLATE) })
    })

    private fun write(id: Long, text: String) {
        val app = applicationContext // the editor may outlive this screen
        EditorActivity.open(this, if (id == NEW) R.string.scripts_new else R.string.scripts_edit, R.string.scripts_editor_help, text) {
            saveEdited(app, it, id)
        }
    }

    private fun offerUrl(url: String) {
        if (!isHttps(url)) return toast(R.string.scripts_https_only)
        offer { url to Http.text(url, UserScript.MAX_SOURCE) }
    }

    /** Name and text of a picked file. */
    private fun readFile(uri: Uri): Pair<String, String> {
        // Not our own files: only what the user could reach without Arch.
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.orEmpty().substringAfter('@').startsWith(packageName)) {
            throw IOException(getString(R.string.scripts_bad_file))
        }
        try {
            val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            val input = contentResolver.openInputStream(uri) ?: throw IOException(getString(R.string.scripts_bad_file))
            return (name ?: uri.lastPathSegment.orEmpty()) to String(Http.read(input, UserScript.MAX_SOURCE), Charsets.UTF_8)
        } catch (e: RuntimeException) { // whatever the other app's provider throws at us
            throw IOException(getString(R.string.scripts_bad_file), e)
        }
    }

    /** Get a script with [read] (where it is from, its text) off the main thread and ask whether to install it. */
    private fun offer(read: () -> Pair<String, String>) {
        // The open dialog stays: swapping it could put another script under the user's finger.
        if (busy) return toast(R.string.scripts_busy)
        offering = true
        update()
        lifecycleScope.launch {
            var found: Pair<String, UserScript>? = null
            val error = failure {
                loadOnce() // to know what it would replace
                found = withContext(Dispatchers.IO) {
                    val (from, source) = read()
                    require(UserScript.isScript(source)) { getString(R.string.scripts_not_a_script) }
                    // A .meta.js file would replace the script with nothing.
                    require(source.substringAfter("==/UserScript==").isNotBlank()) { getString(R.string.scripts_no_code) }
                    from to UserScript.preview(source)
                }
            }
            val (from, script) = found ?: run {
                offering = false
                update()
                return@launch confirm(getString(R.string.scripts_failed), error.orEmpty(), R.string.scripts_retry) { offer(read) }
            }
            if (!isFinishing) ask(script, from)
        }
    }

    private fun ask(s: UserScript, from: String) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.scripts_install_title)
            .setMessage(describe(s, from, pageScripts.replacedBy(s)))
            .setPositiveButton(R.string.scripts_install) { _, _ -> install(s.source) }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { offering = false; update() }
            .show()
        // A page can open this dialog while the user is tapping on something else.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            isEnabled = false
            postDelayed({ isEnabled = true }, 1000)
        }
    }

    private fun install(source: String) {
        // Not lifecycleScope: it finishes, and says so, even if this screen is closed.
        val job = ServiceLocator.scope.launch {
            val error = failure { pageScripts.save(source) }
            when {
                error == null -> toast(R.string.scripts_installed)
                isFinishing || isDestroyed -> toast(getString(R.string.scripts_install_failed, error))
                else -> confirm(getString(R.string.scripts_failed), getString(R.string.scripts_install_failed, error), R.string.scripts_retry) {
                    install(source)
                }
            }
        }
        saving = job
        update()
        updateAfter(job)
    }

    /**
     * What [s] may do, for the user to judge. Warnings and counts come first, so that no long list can push
     * them out of sight. [old] is the script it would replace.
     */
    private fun describe(s: UserScript, from: String, old: UserScript?): String = buildString {
        val loads = (s.requires + s.namedResources.map { it.second }).distinct()
        val newSites = if (old == null) emptyList() else s.sites - old.sites.toSet()
        val newConnects = if (old == null) emptyList() else s.connects - old.connects.toSet()
        fun line(@StringRes text: Int, vararg args: Any) { append(getString(text, *args)).append('\n') }
        fun list(@StringRes title: Int, values: List<String>) {
            if (values.isEmpty()) return
            append('\n')
            line(title, values.size)
            values.take(MAX_LINES).forEach { append("• ").append(plain(it)).append('\n') }
            if (values.size > MAX_LINES) line(R.string.scripts_more, values.size - MAX_LINES)
        }

        if (s.everySite) line(R.string.scripts_runs_everywhere) else line(R.string.scripts_runs_on, s.sites.size)
        line(R.string.scripts_warning)
        if ("*" in s.connects) line(R.string.scripts_connects_all)
        else if (s.connects.isNotEmpty()) line(R.string.scripts_connects_count, s.connects.size)
        if (loads.isNotEmpty()) line(R.string.scripts_loads_count, loads.size)
        if (old != null) {
            append('\n')
            line(R.string.scripts_replaces, label(old))
            if (s.everySite && !old.everySite) line(R.string.scripts_now_everywhere)
            if (newSites.isNotEmpty() || newConnects.isNotEmpty()) line(R.string.scripts_new_counts, newSites.size, newConnects.size)
        }

        append('\n')
        line(R.string.scripts_name, plain(s.name))
        if (s.version.isNotEmpty()) line(R.string.scripts_version, plain(s.version))
        if (s.description.isNotEmpty()) line(R.string.scripts_description, plain(s.description))
        if (from.isNotEmpty()) line(R.string.scripts_from, plain(from))
        // Spelled out, because https://good.example@evil.example/ is not from good.example.
        if (isHttps(from)) runCatching { URL(from).host }.getOrNull()?.let { line(R.string.scripts_from_host, plain(it)) }

        list(R.string.scripts_list_new_sites, newSites)
        list(R.string.scripts_list_new_connects, newConnects)
        list(R.string.scripts_list_sites, s.sites)
        list(R.string.scripts_list_excludes, s.excludes)
        list(R.string.scripts_list_connects, s.connects)
        list(R.string.scripts_list_loads, loads)
    }.trim()

    companion object {
        private const val EXTRA_URL = "url"
        private const val NEW = 0L
        private const val MAX_LINES = 30
        private const val MAX_VALUE = 200

        private val TEMPLATE = """
            // ==UserScript==
            // @name         New script
            // @version      1.0
            // @match        https://example.com/*
            // @grant        none
            // ==/UserScript==

            console.log('Hello from ' + location.host);
        """.trimIndent() + "\n"

        /** What was typed but not saved yet, by script id. In memory only. */
        private val drafts = HashMap<Long, String>()

        /** The latest save; it outlives the screen that started it. */
        private var saving: Job? = null

        /** Download the script at [url] and ask whether to install it. */
        fun install(context: Context, url: String) = context.startActivity(
            Intent(context, ScriptsActivity::class.java).putExtra(EXTRA_URL, url).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )

        private fun isHttps(url: String) = url.startsWith("https://", ignoreCase = true)

        private fun saveEdited(app: Context, source: String, id: Long) {
            drafts[id] = source
            saving = ServiceLocator.scope.launch {
                val error = failure {
                    require(UserScript.isScript(source)) { app.getString(R.string.scripts_not_a_script) }
                    require(source.length <= UserScript.MAX_SOURCE) { app.getString(R.string.scripts_too_large) }
                    val scripts = ServiceLocator.pageScripts
                    // Otherwise a second "New script" would silently overwrite the first.
                    require(id != NEW || scripts.replacedBy(UserScript.preview(source)) == null) { app.getString(R.string.scripts_same_name) }
                    scripts.save(source, id)
                }
                if (error == null) drafts.remove(id, source)
                val text = if (error == null) app.getString(R.string.scripts_saved) else app.getString(R.string.scripts_save_failed, error)
                Toast.makeText(app, text, Toast.LENGTH_LONG).show()
            }
        }

        /** Run [block]; null, or what went wrong in words. Cancellation is neither of these exceptions and passes through. */
        private inline fun failure(block: () -> Unit): String? = try {
            block()
            null
        } catch (e: IOException) {
            plain(e.message ?: e.javaClass.simpleName)
        } catch (e: IllegalArgumentException) {
            plain(e.message ?: e.javaClass.simpleName)
        }

        /**
         * Text by strangers on one line of limited length, without control, bidi override and invisible characters:
         * it must not be able to pass for text by Arch. The end is kept, because that is where a host name counts.
         */
        internal fun plain(text: String): String {
            val short = if (text.length <= MAX_VALUE) text else text.take(MAX_VALUE - 80) + "…" + text.takeLast(79)
            return short.map { if (it.category in HIDDEN) ' ' else it }.joinToString("").replace(Regex("\\s+"), " ").trim()
        }

        private val HIDDEN =
            setOf(CharCategory.CONTROL, CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR)
    }
}
