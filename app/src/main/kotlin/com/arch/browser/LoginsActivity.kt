package com.arch.browser

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.net.Uri
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.DocumentsContract
import android.view.WindowManager
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.arch.browser.data.Csv
import com.arch.browser.data.Login
import com.arch.browser.data.Logins
import com.arch.browser.data.PlainLogin
import com.arch.browser.ui.ListScreen
import com.arch.browser.ui.Unlock
import com.arch.browser.ui.choose
import com.arch.browser.ui.confirm
import com.arch.browser.ui.editLogin
import com.arch.browser.ui.saveLogin
import com.arch.browser.ui.toast
import com.arch.browser.util.Http
import com.arch.browser.util.ServiceLocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer

/** The saved passwords, behind the phone's lock. */
class LoginsActivity : ListScreen(R.string.passwords_title, R.string.passwords_empty, searchable = true) {

    private val logins = Logins(ServiceLocator.database)
    private val unlock = Unlock(this)
    private var editor: AlertDialog? = null

    private val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) unlock.run { readFile(uri) }
    }
    private val exportFile = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) unlock.run { writeFile(uri) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        super.onCreate(savedInstanceState)
        binding.empty.text = "" // nothing is known until it is unlocked
        button(R.drawable.ic_add, R.string.passwords_add) { unlock.run { editor = editLogin(null) { store(it) } } }
        button(R.drawable.ic_more_vert, R.string.passwords_more) {
            choose(
                getString(R.string.passwords_more),
                listOf(
                    getString(R.string.passwords_import) to { pick(importFile, arrayOf("*/*")) },
                    getString(R.string.passwords_export) to { askExport() },
                ),
            )
        }
    }

    // Answers of the lock screen and the file picker arrive before this.
    override fun onResume() {
        super.onResume()
        if (isFinishing || unlock.asking) return
        if (!Unlock.isOpen) {
            editor?.dismiss()
            show(emptyList())
        }
        // Also when still unlocked: it refuses if the screen lock has been removed since.
        unlock.run(refused = ::finish) { reload() }
    }

    override fun onDestroy() {
        editor?.dismiss()
        super.onDestroy()
    }

    private fun reload() {
        lifecycleScope.launch {
            val (all, broken) = withContext(Dispatchers.IO) {
                val all = logins.all()
                // ponytail: tries only the oldest; the keystore is slow, and a lost key takes the oldest with it.
                all to (all.minByOrNull { it.id }?.let { logins.password(it) == null } ?: false)
            }
            binding.empty.setText(R.string.passwords_empty)
            val rows = all.map { login ->
                Row(login.host, name(login.username), R.drawable.ic_lock) { actions(login) }
            }
            val warning = Row(getString(R.string.passwords_key_gone_title), icon = R.drawable.ic_warning) { keyGone() }
            show(if (broken) listOf(warning) + rows else rows)
        }
    }

    private fun name(username: String) = username.ifEmpty { getString(R.string.passwords_no_user) }

    private fun actions(login: Login) = choose(
        "${login.host}\n${name(login.username)}",
        listOf(
            getString(R.string.passwords_edit) to {
                reveal(login) { password ->
                    editor = editLogin(login.host, login.username, password.orEmpty()) { store(it, login.id) }
                    if (password == null) keyGone() // after the editor, so it is on top
                }
            },
            getString(R.string.passwords_copy_user) to { copy(login.username) },
            getString(R.string.passwords_copy) to { reveal(login) { if (it == null) keyGone() else copy(it) } },
            getString(R.string.delete) to { askDelete(login) },
        ),
    )

    /** [then] gets null if the password can't be decrypted any more. */
    private fun reveal(login: Login, then: (String?) -> Unit) = unlock.run {
        lifecycleScope.launch {
            val password = withContext(Dispatchers.IO) { logins.password(login) }
            if (!isFinishing) then(password)
        }
    }

    // A dialog, not a toast: Android cuts toasts to two lines.
    private fun keyGone() {
        AlertDialog.Builder(this)
            .setMessage(R.string.passwords_key_gone)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun store(login: PlainLogin, id: Long = 0) = unlock.run { saveLogin(logins, login, id) { reload() } }

    private fun askDelete(login: Login) = confirm(
        getString(R.string.passwords_delete),
        getString(R.string.passwords_delete_message, name(login.username), login.host),
        R.string.delete,
    ) {
        unlock.run {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { logins.delete(login.id) }
                reload()
            }
        }
    }

    /** Marked sensitive: Android 13+ hides it in its preview and clears it after a while. */
    private fun copy(text: String) {
        val clip = ClipData.newPlainText("", text)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        toast(R.string.passwords_copied)
    }

    // ---- files ----

    private fun <T> pick(picker: ActivityResultLauncher<T>, input: T) {
        try {
            picker.launch(input)
        } catch (e: android.content.ActivityNotFoundException) {
            toast(R.string.no_app)
        }
    }

    private fun readFile(uri: Uri) {
        lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) {
                try {
                    val bytes = Http.read(contentResolver.openInputStream(uri) ?: throw IOException(), MAX_FILE)
                    val file = Csv.read(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())
                    val here = logins.all().map { it.host to it.username }.toSet()
                    file to file.logins.count { (it.host to it.username) in here }
                } catch (e: Exception) { // not CSV, not UTF-8, too large or gone
                    null
                }
            }
            if (found == null) return@launch toast(R.string.passwords_import_bad)
            val (file, replaced) = found
            if (file.logins.isEmpty()) return@launch toast(R.string.passwords_import_nothing)
            confirm(
                getString(R.string.passwords_import),
                getString(R.string.passwords_import_message, file.logins.size, replaced, file.skipped),
                R.string.passwords_import_ok,
            ) {
                unlock.run { importAll(file.logins) }
            }
        }
    }

    private fun importAll(list: List<PlainLogin>) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { logins.saveAll(list) }.isSuccess }
            toast(if (ok) R.string.passwords_imported else R.string.passwords_not_saved)
            reload()
        }
    }

    // Checked before the picker: it may hand back an existing file, which must not be touched for nothing.
    private fun askExport() {
        lifecycleScope.launch {
            val any = withContext(Dispatchers.IO) { logins.all().any { logins.password(it) != null } }
            if (!any) return@launch toast(R.string.passwords_export_nothing)
            confirm(getString(R.string.passwords_export), getString(R.string.passwords_export_message), R.string.passwords_export_ok) {
                unlock.run { pick(exportFile, "Arch passwords.csv") }
            }
        }
    }

    private fun writeFile(uri: Uri) {
        lifecycleScope.launch {
            val message = withContext(Dispatchers.IO) {
                val all = logins.all()
                val readable = all.mapNotNull { login -> logins.password(login)?.let { PlainLogin(login.host, login.username, it) } }
                val bytes = Csv.write(readable).toByteArray()
                var opened = false
                val written = readable.isNotEmpty() && runCatching {
                    val out = contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                    opened = true
                    out.use { it.write(bytes) }
                }.isSuccess
                // Until the stream is open, the picked file may be an older backup that is still whole. Once "wt"
                // has opened it, the old content is gone, and half a file with passwords must not stay.
                if (opened && !written) runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
                when {
                    written -> getString(R.string.passwords_exported, readable.size, all.size - readable.size)
                    readable.isEmpty() -> getString(R.string.passwords_export_nothing)
                    else -> getString(R.string.passwords_export_failed)
                }
            }
            toast(message)
        }
    }

    private companion object {
        const val MAX_FILE = 10_000_000
    }
}
