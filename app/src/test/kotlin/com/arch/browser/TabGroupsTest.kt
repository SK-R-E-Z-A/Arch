package com.arch.browser

import com.arch.browser.tab.TabGroups
import com.arch.browser.tab.TabModel
import org.junit.Assert.assertEquals
import org.junit.Test

class TabGroupsTest {
    private fun tab(id: Long, group: String = "", private: Boolean = false) =
        TabModel(id, "about:blank", "", 0, 0, private).also { it.group = group }

    @Test fun aGroupGathersAtItsFirstTabAndPrivateTabsStayApart() {
        val tabs = listOf(tab(1, "a"), tab(2), tab(-1, "a", private = true), tab(3, "a"), tab(4))
        assertEquals(listOf(1L, 3L, 2L, -1L, 4L), TabGroups.order(tabs).map { it.id })
    }
}
