package com.arch.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.print.PrintManager
import android.text.format.DateFormat
import android.webkit.WebView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.arch.browser.ui.toast
import com.arch.browser.engine.Speaker
import com.arch.browser.engine.bounded
import com.arch.browser.tab.TabModel
import com.arch.browser.util.UrlUtils
import org.json.JSONTokener
import java.util.Locale

/** What the menu can do with the page on screen. */
class PageTools(
    private val activity: MainActivity,
    private val say: (text: Int, action: Int, onAction: (() -> Unit)?) -> Unit,
) {

    private var speaker: Speaker? = null
    val isReading get() = speaker != null

    fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        activity.startActivity(Intent.createChooser(send, null))
    }

    fun copy(link: String) {
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("url", link))
        say(R.string.copied, 0, null)
    }

    /** Android's print screen, which has "Save as PDF". */
    fun print(wv: WebView, title: String) {
        val name = title.ifEmpty { activity.getString(R.string.app_name) }
        (activity.getSystemService(Context.PRINT_SERVICE) as PrintManager)
            .print(name, wv.createPrintDocumentAdapter(name), null)
    }

    fun downloads() = start(Intent(activity, DownloadsActivity::class.java))

    fun start(intent: Intent) {
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            say(R.string.no_app, 0, null)
        }
    }

    /** The page through Google Translate, in the phone's language. Google sees the address. */
    fun translated(url: String): String =
        "https://translate.google.com/translate?sl=auto&tl=${Locale.getDefault().language}&u=${Uri.encode(url)}"

    fun readAloud(wv: WebView) {
        stopReading()
        wv.evaluateJavascript(bounded("document.body?document.body.innerText.slice(0,1000000):''", 1_000_000)) { json ->
            val text = JSONTokener(json ?: "\"\"").nextValue() as? String
            say(R.string.reading, R.string.stop, ::stopReading)
            speaker = Speaker(activity, text.orEmpty()) { ok ->
                activity.runOnUiThread {
                    stopReading()
                    if (!ok) say(R.string.read_failed, 0, null)
                }
            }
        }
    }

    fun stopReading() {
        speaker?.stop()
        speaker = null
    }

    fun addToHome(tab: TabModel) {
        val label = tab.title.ifEmpty { UrlUtils.displayLabel(tab.url) }
        val icon = tab.pageIcon?.let(IconCompat::createWithBitmap)
            ?: IconCompat.createWithResource(activity, R.mipmap.ic_launcher)
        val shortcut = ShortcutInfoCompat.Builder(activity, tab.url)
            .setShortLabel(label)
            .setIcon(icon)
            .setIntent(Intent(Intent.ACTION_VIEW, Uri.parse(tab.url), activity, MainActivity::class.java))
            .build()
        // Some launchers cannot pin, and say so only through this result.
        if (!ShortcutManagerCompat.requestPinShortcut(activity, shortcut, null)) activity.toast(R.string.add_to_home_unsupported)
    }

    fun pageInfo(wv: WebView?, tab: TabModel) {
        val secure = tab.url.startsWith("https:")
        val lines = mutableListOf(tab.url, activity.getString(if (secure) R.string.secure else R.string.not_secure))
        wv?.certificate?.takeIf { secure }?.let {
            val dates = DateFormat.getMediumDateFormat(activity)
            lines += activity.getString(
                R.string.certificate,
                it.issuedTo.cName, it.issuedBy.oName.ifEmpty { it.issuedBy.cName },
                dates.format(it.validNotBeforeDate), dates.format(it.validNotAfterDate),
            )
        }
        AlertDialog.Builder(activity)
            .setTitle(tab.title.ifEmpty { UrlUtils.displayLabel(tab.url) })
            .setMessage(lines.joinToString("\n\n"))
            .setPositiveButton(R.string.done, null)
            .setNeutralButton(R.string.action_copy) { _, _ -> copy(tab.url) }
            .setNegativeButton(R.string.site_settings) { _, _ -> activity.sitePermissions.edit(tab) }
            .show()
    }
}
