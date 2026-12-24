package com.arch.browser.data

/** Persisted shape of a tab row. */
data class TabRecord(
    val id: Long,
    val url: String,
    val title: String,
    val scrollY: Int,
    val position: Int,
    val active: Boolean,
)
