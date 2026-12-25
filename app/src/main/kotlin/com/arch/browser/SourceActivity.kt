package com.arch.browser

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import com.arch.browser.ui.ListScreen
import com.arch.browser.ui.toast
import com.arch.browser.util.ServiceLocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Long text from a page, line by line. */
class SourceActivity : ListScreen(R.string.page_source, R.string.page_source_empty, searchable = true, wrap = true) {

    private var mine: Text? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = current ?: return finish() // the process was restarted
        mine = text
        binding.title.text = text.title
        binding.empty.text = ""
        button(R.drawable.ic_copy, R.string.page_copy_all) { copyText(text.text) }
        button(R.drawable.ic_download, R.string.page_save_file) { save(text) }
        lifecycleScope.launch {
            val rows = withContext(Dispatchers.Default) {
                lines(text.text).map { Row(it, onLong = { copyText(it) }) }
            }
            binding.empty.setText(R.string.page_source_empty)
            show(rows)
        }
    }

    private fun save(text: Text) {
        val app = applicationContext
        // Outlives this screen, so the file is never left half written.
        ServiceLocator.scope.launch {
            val item = ServiceLocator.downloads.save("page.html", "text/html", text.private) { it.write(text.text.toByteArray()) }
            val message = if (item == null) app.getString(R.string.page_save_failed) else app.getString(R.string.download_done, item.name)
            android.widget.Toast.makeText(app, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        if (isFinishing && current === mine) current = null
        super.onDestroy()
    }

    private class Text(val title: String, val text: String, val private: Boolean)

    companion object {
        // Handed over in memory: a page can be larger than an Intent may carry.
        private var current: Text? = null

        /** [private]: from a private tab, so a saved copy is not remembered in the list of downloads. */
        fun open(context: Context, title: String, text: String, private: Boolean) {
            current = Text(title, text, private)
            context.startActivity(Intent(context, SourceActivity::class.java))
        }

        /** Lines, with very long ones (minified code) cut up: a text view chokes on them. */
        fun lines(text: String, max: Int = 1000): List<String> =
            if (text.isEmpty()) emptyList()
            else text.lineSequence().flatMap { if (it.length <= max) sequenceOf(it) else it.chunkedSequence(max) }.toList()
    }
}

/** The clipboard travels through the same narrow channel as Intents, hence the limit. */
fun Activity.copyText(text: String) {
    if (text.length > 200_000) return toast(R.string.page_copy_too_long)
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("page", text))
    toast(R.string.page_copied)
}
