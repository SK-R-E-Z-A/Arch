package com.arch.browser.data

/** Bookmark folders exist only as paths ("News/Tech") on the bookmarks in them; "" is the top. */
object Folders {

    fun clean(path: String): String =
        path.split('/').map { it.trim().take(200) }.filter { it.isNotEmpty() }.take(20).joinToString("/")

    fun parent(folder: String): String = folder.substringBeforeLast('/', "")

    fun name(folder: String): String = folder.substringAfterLast('/')

    /** Every folder, with those that hold only folders, and how many bookmarks are somewhere in it. */
    fun counts(pages: List<PageRecord>): Map<String, Int> {
        val out = sortedMapOf<String, Int>(String.CASE_INSENSITIVE_ORDER.thenBy { it })
        for ((folder, inside) in pages.groupingBy { it.folder }.eachCount()) {
            var at = folder
            while (at.isNotEmpty()) {
                out[at] = (out[at] ?: 0) + inside
                at = parent(at)
            }
        }
        return out
    }

    /** The bookmarks in or below [from], as they are once that folder is called [to]. */
    fun move(pages: List<PageRecord>, from: String, to: String): List<PageRecord> =
        pages.filter { it.folder == from || it.folder.startsWith("$from/") }
            .map { it.copy(folder = clean(to + "/" + it.folder.removePrefix(from))) }
}
