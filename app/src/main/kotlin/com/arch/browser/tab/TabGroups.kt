package com.arch.browser.tab

/** The order tabs are listed and swiped through: a group's tabs together, where its first one is. */
object TabGroups {
    /** Normal and private tabs never share a group, whatever its name. */
    fun key(tab: TabModel): String = if (tab.group.isEmpty()) "tab ${tab.id}" else "${tab.isPrivate} ${tab.group}"

    fun order(tabs: List<TabModel>): List<TabModel> = tabs.groupBy(::key).values.flatten()
}
