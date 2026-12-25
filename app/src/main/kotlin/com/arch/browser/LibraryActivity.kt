package com.arch.browser

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.arch.browser.data.ArchDatabase
import com.arch.browser.data.BookmarkHtml
import com.arch.browser.data.Folders
import com.arch.browser.data.PageRecord
import com.arch.browser.databinding.ActivityLibraryBinding
import com.arch.browser.ui.LibraryAdapter
import com.arch.browser.ui.LibraryItem
import com.arch.browser.ui.askText
import com.arch.browser.ui.choose
import com.arch.browser.ui.confirm
import com.arch.browser.ui.groupByDay
import com.arch.browser.ui.toast
import com.arch.browser.util.Http
import com.arch.browser.util.ServiceLocator
import com.arch.browser.util.SiteIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Bookmarks + History. Returns the chosen page to MainActivity as [EXTRA_URL] / [EXTRA_NEW_TAB]. */
class LibraryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLibraryBinding
    private val db: ArchDatabase get() = ServiceLocator.database
    private val adapter = LibraryAdapter(
        onOpen = { finishWith(it, newTab = false) },
        onLongPress = ::showActions,
        onFolder = ::openFolder,
        onFolderLongPress = ::showFolderActions,
    )
    private var showHistory = false

    /** The bookmark folder on screen, "" for the top. */
    private var folder = ""

    private var loadJob: Job? = null

    private val importer = registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(::importFrom) }
    private val exporter = registerForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { it?.let(::exportTo) }

    private val backToParent = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = openFolder(Folders.parent(folder))
    }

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

        onBackPressedDispatcher.addCallback(this, backToParent)
        binding.btnLibraryBack.setOnClickListener { finish() }
        binding.btnLibraryMenu.setOnClickListener { showMenu() }
        binding.tvFolder.setOnClickListener { openFolder(Folders.parent(folder)) }
        binding.tabBookmarks.setOnClickListener { select(history = false) }
        binding.tabHistory.setOnClickListener { select(history = true) }
        binding.btnClearHistory.setOnClickListener { confirmClearHistory() }
        binding.search.doAfterTextChanged { reload() }

        folder = savedInstanceState?.getString(FOLDER).orEmpty()
        select(savedInstanceState?.getBoolean(EXTRA_HISTORY) ?: intent.getBooleanExtra(EXTRA_HISTORY, false))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(EXTRA_HISTORY, showHistory)
        outState.putString(FOLDER, folder)
    }

    private fun select(history: Boolean) {
        showHistory = history
        binding.tabBookmarks.isSelected = !history
        binding.tabHistory.isSelected = history
        binding.btnLibraryMenu.visibility = if (history) View.GONE else View.VISIBLE
        binding.btnClearHistory.visibility = if (history) View.VISIBLE else View.GONE
        binding.search.setHint(if (history) R.string.search_history else R.string.search_bookmarks)
        reload()
    }

    private fun openFolder(path: String) {
        folder = path
        binding.rvPages.scrollToPosition(0)
        reload()
    }

    private fun reload() {
        val history = showHistory
        val query = binding.search.text.toString().trim()
        // A search covers every folder.
        val inFolder = !history && query.isEmpty() && folder.isNotEmpty()
        backToParent.isEnabled = inFolder
        binding.tvFolder.visibility = if (inFolder) View.VISIBLE else View.GONE
        binding.tvFolder.text = folder.replace("/", " / ")
        binding.tvFolder.contentDescription = getString(R.string.library_folder_up) + ": " + folder
        val at = folder
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) {
                when {
                    history -> groupByDay(db.history(query))
                    query.isNotEmpty() -> db.bookmarks(query).map { LibraryItem.Page(it) }
                    else -> bookmarksIn(at)
                }
            }
            // The last bookmark left, and the folder with it.
            if (inFolder && items.isEmpty()) return@launch openFolder(Folders.parent(at))
            adapter.submit(items)
            binding.tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun bookmarksIn(folder: String): List<LibraryItem> {
        val all = db.bookmarks()
        return Folders.counts(all).filterKeys { Folders.parent(it) == folder }.map { (path, n) -> LibraryItem.Folder(path, n) } +
            all.filter { it.folder == folder }.map { LibraryItem.Page(it) }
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
            if (!history) add(R.string.library_move to { chooseFolder(page) })
            add(R.string.delete to { delete(page, history) })
        }
        choose(page.title.ifEmpty { page.url }, actions.map { (label, run) -> getString(label) to run })
    }

    private fun chooseFolder(page: PageRecord) {
        fun moveTo(path: String) = edit { moveBookmark(page.id, path) }
        lifecycleScope.launch {
            val folders = withContext(Dispatchers.IO) { Folders.counts(db.bookmarks()).keys.toList() }
            choose(getString(R.string.library_move), buildList<Pair<String, () -> Unit>> {
                add(getString(R.string.library_new_folder) to {
                    askText(getString(R.string.library_move), hint = getString(R.string.library_folder_hint)) {
                        val path = Folders.clean(it)
                        if (path.isNotEmpty()) moveTo(path)
                    }
                })
                if (page.folder.isNotEmpty()) add(getString(R.string.bookmarks) to { moveTo("") })
                folders.filter { it != page.folder }.forEach { path -> add(path.replace("/", " / ") to { moveTo(path) }) }
            })
        }
    }

    private fun showFolderActions(path: String) = choose(
        path.replace("/", " / "),
        listOf(
            getString(R.string.library_rename_folder) to {
                askText(getString(R.string.library_rename_folder), path, getString(R.string.library_folder_hint)) {
                    val to = Folders.clean(it)
                    if (to.isNotEmpty() && to != path) moveFolder(path, to)
                }
            },
            getString(R.string.library_remove_folder) to {
                confirm(getString(R.string.library_remove_folder), getString(R.string.library_remove_folder_message), R.string.library_remove_folder) {
                    moveFolder(path, Folders.parent(path))
                }
            },
        ),
    )

    private fun moveFolder(from: String, to: String) = edit { putBookmarks(Folders.move(bookmarks(), from, to)) }

    // ---- import and export ----

    private fun showMenu() = choose(
        getString(R.string.bookmarks),
        listOf(
            // Some file managers don't know .html files as text/html.
            getString(R.string.library_import) to { pick { importer.launch(arrayOf("text/html", "text/plain", "application/octet-stream")) } },
            getString(R.string.library_export) to { askExport() },
        ),
    )

    private fun pick(launch: () -> Unit) = try {
        launch()
    } catch (e: ActivityNotFoundException) { // no file picker on this phone
        toast(R.string.no_app)
    }

    // Checked before the picker: it may hand back an existing file, which "nothing" would overwrite.
    private fun askExport() {
        lifecycleScope.launch {
            if (withContext(Dispatchers.IO) { db.bookmarks().isEmpty() }) return@launch toast(R.string.library_empty)
            pick { exporter.launch("bookmarks.html") }
        }
    }

    /** Adds what is new; bookmarks that exist already keep their title and folder. */
    private fun importFrom(file: Uri) {
        lifecycleScope.launch {
            val message = withContext(Dispatchers.IO) {
                val found = fileOrNull {
                    val stream = contentResolver.openInputStream(file) ?: throw IOException("no data")
                    BookmarkHtml.read(String(Http.read(stream, MAX_FILE), Charsets.UTF_8))
                }.orEmpty()
                val fresh = found.filter { !db.isBookmarked(it.url) }
                db.putBookmarks(fresh)
                when {
                    found.isEmpty() -> getString(R.string.library_import_failed)
                    fresh.isEmpty() -> getString(R.string.library_import_known)
                    else -> resources.getQuantityString(R.plurals.library_imported, fresh.size, fresh.size)
                }
            }
            toast(message)
            reload()
        }
    }

    private fun exportTo(file: Uri) {
        lifecycleScope.launch {
            val count = withContext(Dispatchers.IO) {
                fileOrNull {
                    val all = db.bookmarks()
                    // Built first: a failure here must not leave the picked file truncated.
                    val bytes = BookmarkHtml.write(all).toByteArray()
                    // "wt": the user may have picked an existing, longer file.
                    val stream = contentResolver.openOutputStream(file, "wt") ?: throw IOException("no access")
                    stream.use { it.write(bytes) }
                    all.size
                }
            }
            toast(
                if (count == null) getString(R.string.library_export_failed)
                else resources.getQuantityString(R.plurals.library_exported, count, count)
            )
        }
    }

    /** Null if the app that holds the file fails us, in whichever way it likes to. */
    private fun <T> fileOrNull(use: () -> T): T? = try {
        use()
    } catch (e: IOException) {
        null
    } catch (e: RuntimeException) {
        null
    }

    private fun delete(page: PageRecord, history: Boolean) =
        edit { if (history) deleteHistory(page.id) else removeBookmark(page.url) }

    private fun editTitle(page: PageRecord) =
        askText(getString(R.string.edit_title), page.title) { edit { renameBookmark(page.id, it) } }

    private fun confirmClearHistory() =
        confirm(getString(R.string.clear_history), getString(R.string.clear_history_message), R.string.clear) {
            edit { clearHistory(); SiteIcons.clear(applicationContext) }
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
        private const val FOLDER = "folder"
        private const val MAX_FILE = 20_000_000

        fun intent(context: Context, history: Boolean): Intent =
            Intent(context, LibraryActivity::class.java).putExtra(EXTRA_HISTORY, history)
    }
}
