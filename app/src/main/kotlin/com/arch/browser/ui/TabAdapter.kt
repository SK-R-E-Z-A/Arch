package com.arch.browser.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.arch.browser.R
import com.arch.browser.databinding.ItemTabBinding
import com.arch.browser.tab.TabModel
import com.arch.browser.util.UrlUtils

/** Small list of open tabs for the switcher sheet. notifyDataSetChanged is fine — lists are tiny. */
class TabAdapter(
    private var items: List<TabModel>,
    private var activeId: Long,
    private val onSelect: (Long) -> Unit,
    private val onClose: (Long) -> Unit,
) : RecyclerView.Adapter<TabAdapter.VH>() {

    /** Private tabs are listed without saying what is in them. */
    var hidePrivate = false

    fun submit(newItems: List<TabModel>, newActive: Long) {
        items = newItems
        activeId = newActive
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemTabBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val tab = items[position]
        val b = holder.binding
        val hidden = hidePrivate && tab.isPrivate
        val label = if (hidden) "" else UrlUtils.displayLabel(tab.url)
        b.tvTabTitle.text = when {
            hidden -> b.root.context.getString(R.string.private_tab)
            label.isEmpty() -> b.root.context.getString(R.string.new_tab)
            else -> tab.title.ifEmpty { label }
        }
        b.tvTabUrl.text = label
        b.site.show(if (hidden) "" else tab.url, tab.pageIcon.takeUnless { hidden }, stored = !tab.isPrivate)
        if (tab.isPrivate) b.tvTabUrl.text = b.root.context.getString(R.string.private_tab) + (if (label.isEmpty()) "" else " · $label")
        b.root.isSelected = tab.id == activeId
        b.root.setOnClickListener { onSelect(tab.id) }
        b.btnTabClose.setOnClickListener { onClose(tab.id) }
    }

    class VH(val binding: ItemTabBinding) : RecyclerView.ViewHolder(binding.root)
}
