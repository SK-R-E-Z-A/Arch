package com.arch.browser.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.recyclerview.widget.RecyclerView
import com.arch.browser.R
import com.arch.browser.data.Folders
import com.arch.browser.data.PageRecord
import com.arch.browser.databinding.ItemTabBinding
import com.arch.browser.util.UrlUtils
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

sealed interface LibraryItem {
    data class Header(@StringRes val title: Int) : LibraryItem
    data class Folder(val path: String, val count: Int) : LibraryItem
    data class Page(val record: PageRecord) : LibraryItem
}

/** Insert Today / Yesterday / Older headers into [pages], which must be newest first. */
fun groupByDay(
    pages: List<PageRecord>,
    today: LocalDate = LocalDate.now(),
    zone: ZoneId = ZoneId.systemDefault(),
): List<LibraryItem> {
    val out = ArrayList<LibraryItem>(pages.size + 3)
    var last = 0
    for (p in pages) {
        val day = Instant.ofEpochMilli(p.time).atZone(zone).toLocalDate()
        val title = when {
            day >= today -> R.string.today
            day == today.minusDays(1) -> R.string.yesterday
            else -> R.string.older
        }
        if (title != last) out.add(LibraryItem.Header(title))
        last = title
        out.add(LibraryItem.Page(p))
    }
    return out
}

class LibraryAdapter(
    private val onOpen: (PageRecord) -> Unit,
    private val onLongPress: (PageRecord) -> Unit,
    private val onFolder: (String) -> Unit = {},
    private val onFolderLongPress: (String) -> Unit = {},
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var items: List<LibraryItem> = emptyList()
        private set

    fun submit(newItems: List<LibraryItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int =
        if (items[position] is LibraryItem.Header) R.layout.item_header else R.layout.item_tab

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        if (viewType == R.layout.item_header) {
            return HeaderVH(inflater.inflate(viewType, parent, false) as TextView)
        }
        val b = ItemTabBinding.inflate(inflater, parent, false)
        b.btnTabClose.visibility = View.GONE
        return PageVH(b)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is LibraryItem.Header -> (holder as HeaderVH).text.setText(item.title)
            is LibraryItem.Folder -> {
                val b = (holder as PageVH).binding
                b.tvTabTitle.text = Folders.name(item.path)
                b.tvTabUrl.text = b.root.resources.getQuantityString(R.plurals.library_items, item.count, item.count)
                b.site.letter.text = ""
                b.site.favicon.setImageResource(R.drawable.ic_folder)
                b.root.setOnClickListener { onFolder(item.path) }
                b.root.setOnLongClickListener { onFolderLongPress(item.path); true }
            }
            is LibraryItem.Page -> {
                val b = (holder as PageVH).binding
                b.tvTabTitle.text = item.record.title.ifEmpty { UrlUtils.displayLabel(item.record.url) }
                b.tvTabUrl.text = item.record.url.removePrefix("https://").removePrefix("www.").trimEnd('/')
                b.site.show(item.record.url)
                b.root.setOnClickListener { onOpen(item.record) }
                b.root.setOnLongClickListener { onLongPress(item.record); true }
            }
        }
    }

    class HeaderVH(val text: TextView) : RecyclerView.ViewHolder(text)
    class PageVH(val binding: ItemTabBinding) : RecyclerView.ViewHolder(binding.root)
}
