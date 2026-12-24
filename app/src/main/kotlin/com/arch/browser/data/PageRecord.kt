package com.arch.browser.data

/** A bookmark or history row. [time] is when it was created / last visited (epoch ms). */
data class PageRecord(val id: Long, val url: String, val title: String, val time: Long)
