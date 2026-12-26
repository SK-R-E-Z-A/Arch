package com.arch.browser

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import com.arch.browser.data.OfflinePages
import com.arch.browser.ui.ListScreen
import com.arch.browser.ui.confirm
import com.arch.browser.util.UrlUtils
import java.io.File

fun Context.offlinePages() = OfflinePages(File(filesDir, "offline"))

/** The saved pages. */
class OfflineActivity : ListScreen(R.string.offline_title, R.string.offline_empty, searchable = true) {

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val pages = offlinePages()
        show(pages.list().map { page ->
            val name = page.title.ifEmpty { UrlUtils.displayLabel(page.url) }
            Row(
                title = name,
                detail = UrlUtils.displayLabel(page.url) + " · " + DateUtils.getRelativeTimeSpanString(page.savedAt),
                button = R.drawable.ic_close,
                buttonLabel = R.string.delete,
                onButton = {
                    confirm(getString(R.string.offline_delete), name, R.string.delete) {
                        pages.delete(page)
                        refresh()
                    }
                },
                onClick = {
                    startActivity(Intent(this, OfflinePageActivity::class.java).putExtra(OfflinePageActivity.NAME, page.file.name))
                },
            )
        })
    }
}
