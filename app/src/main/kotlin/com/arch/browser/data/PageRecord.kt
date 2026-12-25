package com.arch.browser.data

/** A history or bookmark row. [time] is epoch millis; [folder] is "" or a path like "News/Tech" (bookmarks only). */
data class PageRecord(val id: Long, val url: String, val title: String, val time: Long, val folder: String = "")
