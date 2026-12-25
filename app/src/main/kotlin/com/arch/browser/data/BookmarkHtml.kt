package com.arch.browser.data

/** The Netscape bookmark file that every browser can import and export. */
object BookmarkHtml {

    // ponytail: only bounds a hostile file (imports are capped at 20 MB); raise it if someone really has more.
    private const val MAX_BOOKMARKS = 50_000
    private const val MAX_NAME = 200
    private const val MAX_URL = 8_000
    private const val MAX_DEPTH = 20

    fun write(bookmarks: List<PageRecord>): String = buildString {
        append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
        append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
        append("<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n")
        var open = emptyList<String>()
        fun line(depth: Int, text: String) = append("    ".repeat(depth)).append(text).append('\n')
        fun moveTo(folder: List<String>) {
            val shared = open.zip(folder).takeWhile { (a, b) -> a == b }.size
            for (depth in open.size downTo shared + 1) line(depth, "</DL><p>")
            for (depth in shared + 1..folder.size) {
                line(depth, "<DT><H3>${escape(folder[depth - 1])}</H3>")
                line(depth, "<DL><p>")
            }
            open = folder
        }
        // NUL sorts before everything else, so a folder is directly followed by its subfolders.
        bookmarks.groupBy { p -> p.folder.split('/').map { it.trim() }.filter { it.isNotEmpty() } }
            .toList().sortedBy { (folder, _) -> folder.joinToString("\u0000") }
            .forEach { (folder, pages) ->
                moveTo(folder)
                for (p in pages) {
                    line(folder.size + 1, "<DT><A HREF=\"${escape(p.url)}\" ADD_DATE=\"${p.time / 1000}\">${escape(p.title)}</A>")
                }
            }
        moveTo(emptyList())
        append("</DL><p>\n")
    }

    /** Web bookmarks in [html], which may be broken or hostile: other schemes are dropped, sizes are capped. */
    fun read(html: String): List<PageRecord> = Reader(html).read()

    private class Reader(private val html: String) {
        private var pos = 0

        // Known up front, so that many unclosed quotes do not each search the rest of the file.
        private val lastQuote = mapOf('"' to html.lastIndexOf('"'), '\'' to html.lastIndexOf('\''))

        private val out = LinkedHashMap<String, PageRecord>()
        private val folders = arrayListOf("")

        /** Name of the last H3, waiting for its DL. */
        private var folderName = ""

        /** The A or H3 whose text is being collected in [text]. */
        private var element: String? = null
        private val text = StringBuilder()
        private var href = ""
        private var date = ""

        fun read(): List<PageRecord> {
            while (pos < html.length && out.size < MAX_BOOKMARKS) {
                val next = html.getOrElse(pos + 1) { ' ' }
                when {
                    html[pos] != '<' -> text(html.indexOf('<', pos))
                    html.startsWith("<!--", pos) -> skipPast("-->")
                    next == '!' || next == '?' -> skipPast(">")
                    next == '/' || next.isAsciiLetter() -> tag()
                    else -> text(pos + 1)
                }
            }
            if (out.size < MAX_BOOKMARKS) endElement()
            return out.values.toList()
        }

        private fun text(end: Int) {
            val stop = if (end < 0) html.length else end
            if (element != null) text.append(html, pos, stop)
            pos = stop
        }

        private fun skipPast(end: String) {
            val at = html.indexOf(end, pos)
            pos = if (at < 0) html.length else at + end.length
        }

        private fun tag() {
            val start = ++pos
            if (html[pos] == '/') pos++
            skipWhile { !it.isSpace() && it != '/' && it != '>' }
            val name = html.substring(start, pos).lowercase()
            var newHref: String? = null
            var newDate: String? = null
            attributes { key, from, to ->
                if (name == "a") {
                    if (newHref == null && key.equals("href", true)) newHref = html.substring(from, to)
                    if (newDate == null && key.equals("add_date", true)) newDate = html.substring(from, to)
                }
            }
            // Other tags, such as <b>, may sit inside a title. These also end one that was left open.
            if (name !in STRUCTURE) return
            endElement()
            when (name) {
                "a" -> {
                    element = name
                    href = newHref.orEmpty()
                    date = newDate.orEmpty()
                    folderName = ""
                }
                "h3" -> element = name
                "dl" -> {
                    val parent = folders.last()
                    folders += when {
                        folderName.isEmpty() -> parent
                        parent.isEmpty() -> folderName
                        parent.count { it == '/' } + 1 >= MAX_DEPTH -> parent
                        else -> "$parent/$folderName"
                    }
                    folderName = ""
                }
                "/dl" -> if (folders.size > 1) folders.removeAt(folders.lastIndex)
            }
        }

        /** Reads up to and including the ">" and reports where each value is. */
        private inline fun attributes(found: (key: String, from: Int, to: Int) -> Unit) {
            while (true) {
                skipWhile { it.isSpace() || it == '/' }
                if (pos >= html.length) return
                if (html[pos] == '>') {
                    pos++
                    return
                }
                val start = pos++ // Always one step, even on a stray "=".
                skipWhile { !it.isSpace() && it != '/' && it != '>' && it != '=' }
                val key = html.substring(start, pos)
                skipWhile { it.isSpace() }
                if (html.getOrNull(pos) != '=') continue
                pos++
                skipWhile { it.isSpace() }
                val last = html.getOrNull(pos)?.let { lastQuote[it] }
                if (last != null) pos++
                val from = pos
                if (last != null && last >= from) {
                    pos = html.indexOf(html[from - 1], from)
                    found(key, from, pos++)
                } else {
                    skipWhile { !it.isSpace() && it != '>' }
                    found(key, from, pos)
                }
            }
        }

        private inline fun skipWhile(test: (Char) -> Boolean) {
            while (pos < html.length && test(html[pos])) pos++
        }

        private fun endElement() {
            when (element) {
                "h3" -> folderName = name(decode(text).replace('/', '-'))
                "a" -> webUrl(href)?.let { url ->
                    if (url !in out) out[url] = PageRecord(0, url, name(decode(text)), millis(date), folders.last())
                }
            }
            element = null
            text.setLength(0)
        }
    }

    private val STRUCTURE = setOf("a", "/a", "h3", "/h3", "dl", "/dl", "dt", "dd", "hr")

    private fun Char.isSpace() = this <= ' '
    private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'

    /** One trimmed line of at most [MAX_NAME] characters. */
    private fun name(text: String): String {
        val line = text.map { if (it.isISOControl() || it == '\u2028' || it == '\u2029') ' ' else it }
            .joinToString("").trim()
        val cut = line.take(MAX_NAME)
        // Do not leave half an emoji behind.
        return (if (cut.length < line.length && cut.last().isHighSurrogate()) cut.dropLast(1) else cut).trim()
    }

    /** The decoded address if it is http(s) with a host, else null. */
    private fun webUrl(raw: String): String? {
        val url = decode(raw).filterNot { it.isISOControl() }.trim()
        val scheme = listOf("https://", "http://").firstOrNull { url.startsWith(it, ignoreCase = true) } ?: return null
        if (url.length > MAX_URL) return null
        val host = url.substring(scheme.length).takeWhile { it !in "/?#\\" }.substringAfterLast('@')
        // The characters are what a missing closing quote drags in.
        val valid = host.isNotEmpty() && host[0] != ':' && host.none { it.isWhitespace() || it in "<>\"" }
        return url.takeIf { valid }
    }

    private fun millis(seconds: String): Long =
        seconds.trim().toLongOrNull()?.takeIf { it in 0..Long.MAX_VALUE / 1000 }?.times(1000) ?: 0

    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")

    /** One pass, so "&amp;lt;" becomes "&lt;" and not "<". Unknown entities stay as they are. */
    private fun decode(text: CharSequence): String = buildString(text.length) {
        var i = 0
        while (i < text.length) {
            // The short window keeps a run of "&" linear.
            val end = if (text[i] == '&') (i + 1..minOf(i + 12, text.lastIndex)).firstOrNull { text[it] == ';' } else null
            val decoded = end?.let { entity(text.substring(i + 1, it)) }
            if (decoded == null) append(text[i++]) else {
                append(decoded)
                i = end + 1
            }
        }
    }

    private fun entity(name: String): String? = when (name.lowercase()) {
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "apos" -> "'"
        "nbsp" -> "\u00A0"
        else -> {
            val code = when {
                name.startsWith("#x", ignoreCase = true) -> name.drop(2).toIntOrNull(16)
                name.startsWith("#") -> name.drop(1).toIntOrNull()
                else -> null
            }
            when (code) {
                null -> null
                in 1..0xD7FF, in 0xE000..0x10FFFF -> String(Character.toChars(code))
                else -> "\uFFFD"
            }
        }
    }
}
