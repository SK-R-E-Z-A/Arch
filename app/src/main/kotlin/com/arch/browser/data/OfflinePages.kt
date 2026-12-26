package com.arch.browser.data

import java.io.File

/**
 * Pages kept for reading without a connection: a web archive each, and beside it a small file with
 * the address and title. In the app's own storage, which the backup rules leave out.
 */
class OfflinePages(private val dir: File) {

    class Page(val file: File, val url: String, val title: String) {
        val savedAt: Long get() = file.nameWithoutExtension.toLongOrNull() ?: 0
    }

    /** Where WebView should write the next archive. */
    fun newFile(now: Long = System.currentTimeMillis()): File {
        dir.mkdirs()
        return File(dir, "$now.mht")
    }

    /** List the archive in [file]. Without this it stays out of the list. */
    fun keep(file: File, url: String, title: String) =
        info(file).writeText(url + "\n" + title.replace(Regex("\\s+"), " "))

    /** Newest first. */
    fun list(): List<Page> = dir.listFiles { f -> f.extension == "mht" }.orEmpty()
        .filter { info(it).isFile }
        .map { f -> info(f).readText().let { Page(f, it.substringBefore('\n'), it.substringAfter('\n', "")) } }
        .sortedByDescending { it.savedAt }

    /** The page saved as [name], or null. A name is all that travels between screens, never a path. */
    fun find(name: String): Page? = list().firstOrNull { it.file.name == name }

    fun delete(page: Page) {
        page.file.delete()
        info(page.file).delete()
    }

    private fun info(file: File) = File(file.parentFile, file.nameWithoutExtension + ".txt")
}
