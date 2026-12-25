package com.arch.browser

import android.os.Bundle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.arch.browser.engine.Downloads
import com.arch.browser.ui.ListScreen
import com.arch.browser.util.ServiceLocator
import kotlinx.coroutines.launch

class DownloadsActivity : ListScreen(R.string.downloads, R.string.downloads_empty) {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ServiceLocator.downloads.items.collect { items -> show(items.map(::row)) }
            }
        }
    }

    private fun row(item: Downloads.Item) = Row(item.name, item.state.name)
}
