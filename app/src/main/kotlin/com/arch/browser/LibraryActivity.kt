package com.arch.browser

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.arch.browser.data.ArchDatabase
import com.arch.browser.data.PageRecord
import com.arch.browser.databinding.ActivityLibraryBinding
import com.arch.browser.ui.LibraryAdapter
import com.arch.browser.ui.LibraryItem
import com.arch.browser.ui.groupByDay
import com.arch.browser.util.ServiceLocator
import com.arch.browser.util.SiteIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Bookmarks + History. Returns the chosen page to MainActivity as [EXTRA_URL] / [EXTRA_NEW_TAB]. */
class LibraryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLibraryBinding
    private val db: ArchDatabase get() = ServiceLocator.database
    private val adapter = LibraryAdapter(onOpen = { finishWith(it, newTab = false) }, onLongPress = ::showActions)
    private var showHistory = false
    private var loadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }

        binding.rvPages.layoutManager = LinearLayoutManager(this)
        binding.rvPages.adapter = adapter
        ItemTouchHelper(swipeToDelete).attachToRecyclerView(binding.rvPages)

        binding.btnLibraryBack.setOnClickListener { finish() }
        binding.tabBookmarks.setOnClickListener { select(history = false) }
        binding.tabHistory.setOnClickListener { select(history = true) }
        binding.btnClearHistory.setOnClickListener { confirmClearHistory() }
        binding.search.doAfterTextChanged { reload() }

        select(intent.getBooleanExtra(EXTRA_HISTORY, false))
    }

    private fun select(history: Boolean) {
        showHistory = history
        binding.tabBookmarks.isSelected = !history
        binding.tabHistory.isSelected = history
        binding.btnClearHistory.visibility = if (history) View.VISIBLE else View.GONE
        binding.search.setHint(if (history) R.string.search_history else R.string.search_bookmarks)
        reload()
    }

    private fun reload() {
        val history = showHistory
        val query = binding.search.text.toString().trim()
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) {
                if (history) groupByDay(db.history(query)) else db.bookmarks(query).map { LibraryItem.Page(it) }
            }
            adapter.submit(items)
            binding.tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    /** Run a blocking DB write off the main thread, then refresh the list. */
    private fun edit(block: ArchDatabase.() -> Unit) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { db.block() }
            reload()
        }
    }

    private fun showActions(page: PageRecord) {
        val history = showHistory
        val actions = buildList<Pair<Int, () -> Unit>> {
            add(R.string.open_new_tab to { finishWith(page, newTab = true) })
            if (!history) add(R.string.edit_title to { editTitle(page) })
            add(R.string.delete to { delete(page, history) })
        }
        AlertDialog.Builder(this)
            .setTitle(page.title.ifEmpty { page.url })
            .setItems(actions.map { getString(it.first) }.toTypedArray()) { _, i -> actions[i].second() }
            .show()
    }

    private fun delete(page: PageRecord, history: Boolean) =
        edit { if (history) deleteHistory(page.id) else removeBookmark(page.url) }

    private fun editTitle(page: PageRecord) {
        val input = EditText(this).apply {
            setText(page.title)
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.edit_title)
            .setView(input)
            .setPositiveButton(R.string.save) { _, _ ->
                val title = input.text.toString().trim()
                edit { renameBookmark(page.id, title) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmClearHistory() {
        AlertDialog.Builder(this)
            .setTitle(R.string.clear_history)
            .setMessage(R.string.clear_history_message)
            .setPositiveButton(R.string.clear) { _, _ -> edit { clearHistory(); SiteIcons.clear(applicationContext) } }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun finishWith(page: PageRecord, newTab: Boolean) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_URL, page.url).putExtra(EXTRA_NEW_TAB, newTab))
        finish()
    }

    private val swipeToDelete =
        object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun getSwipeDirs(rv: RecyclerView, holder: RecyclerView.ViewHolder): Int =
                if (showHistory && holder is LibraryAdapter.PageVH) super.getSwipeDirs(rv, holder) else 0

            override fun onMove(rv: RecyclerView, a: RecyclerView.ViewHolder, b: RecyclerView.ViewHolder) = false

            override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) {
                val item = adapter.items.getOrNull(holder.bindingAdapterPosition)
                if (item is LibraryItem.Page) delete(item.record, history = true) else reload()
            }
        }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_NEW_TAB = "new_tab"
        private const val EXTRA_HISTORY = "history"

        fun intent(context: Context, history: Boolean): Intent =
            Intent(context, LibraryActivity::class.java).putExtra(EXTRA_HISTORY, history)
    }
}
