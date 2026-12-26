package com.arch.browser.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.arch.browser.R
import com.arch.browser.databinding.ItemGroupBinding
import com.arch.browser.databinding.ItemTabBinding
import com.arch.browser.tab.TabGroups
import com.arch.browser.tab.TabModel
import com.arch.browser.util.UrlUtils

/** Small list of open tabs for the switcher sheet. notifyDataSetChanged is fine — lists are tiny. */
class TabAdapter(
    private val onSelect: (Long) -> Unit,
    private val onClose: (Long) -> Unit,
    private val onTabMenu: (TabModel) -> Unit,
    private val onGroupMenu: (List<TabModel>) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** Private tabs are listed without saying what is in them. */
    var hidePrivate = false

    private class Header(val key: String, val tabs: List<TabModel>)

    private var tabs: List<TabModel> = emptyList()
    private var activeId = -1L
    private var rows: List<Any> = emptyList()
    private val folded = HashSet<String>()

    fun submit(newTabs: List<TabModel>, newActive: Long) {
        tabs = newTabs
        activeId = newActive
        rebuild()
    }

    /** Where the tab [id] is listed, or its group when that is folded. */
    fun position(id: Long): Int = rows.indexOfFirst {
        if (it is Header) it.key in folded && it.tabs.any { tab -> tab.id == id } else (it as TabModel).id == id
    }

    private fun rebuild() {
        rows = TabGroups.order(tabs).groupBy(TabGroups::key).flatMap { (key, members) ->
            // A locked private group keeps its name to itself.
            if (members[0].group.isEmpty() || (hidePrivate && members[0].isPrivate)) members
            else listOf(Header(key, members)) + if (key in folded) emptyList() else members
        }
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int) = if (rows[position] is Header) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 1) GroupHolder(ItemGroupBinding.inflate(inflater, parent, false))
        else TabHolder(ItemTabBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Header -> bindGroup((holder as GroupHolder).binding, row)
            else -> bindTab((holder as TabHolder).binding, row as TabModel)
        }
    }

    private fun bindGroup(b: ItemGroupBinding, header: Header) {
        val context = b.root.context
        val open = header.key !in folded
        b.groupName.text = context.getString(R.string.group_header, header.tabs[0].group, header.tabs.size)
        b.groupName.setCompoundDrawablesRelativeWithIntrinsicBounds(if (open) R.drawable.ic_down else R.drawable.ic_forward, 0, 0, 0)
        b.root.contentDescription =
            context.getString(if (open) R.string.group_open else R.string.group_folded, header.tabs[0].group, header.tabs.size)
        b.root.setOnClickListener {
            if (!folded.remove(header.key)) folded.add(header.key)
            rebuild()
        }
        b.groupMenu.setOnClickListener { onGroupMenu(header.tabs) }
    }

    private fun bindTab(b: ItemTabBinding, tab: TabModel) {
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
        // Indented under its group's header, so the end of a group shows.
        val indent = if (tab.group.isEmpty() || hidden) 0 else (20 * b.root.resources.displayMetrics.density).toInt()
        (b.root.layoutParams as ViewGroup.MarginLayoutParams).marginStart = indent
        b.root.isSelected = tab.id == activeId
        b.root.setOnClickListener { onSelect(tab.id) }
        b.root.setOnLongClickListener(if (hidden) null else View.OnLongClickListener { onTabMenu(tab); true })
        b.root.isLongClickable = !hidden
        b.btnTabClose.setOnClickListener { onClose(tab.id) }
    }

    private class TabHolder(val binding: ItemTabBinding) : RecyclerView.ViewHolder(binding.root)
    private class GroupHolder(val binding: ItemGroupBinding) : RecyclerView.ViewHolder(binding.root)
}
