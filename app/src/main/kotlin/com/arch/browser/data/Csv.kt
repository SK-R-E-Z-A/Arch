package com.arch.browser.data

/** Password import and export in the format Chrome uses. */
object Csv {

    private const val MAX_ROWS = 20_000
    private const val MAX_FIELD = 10_000

    /** [skipped] counts rows that held no usable login. */
    class Import(val logins: List<PlainLogin>, val skipped: Int)

    // Values starting with = + - @ stay as they are: escaping them for spreadsheets would change
    // the password on the next import, here and in Chrome.
    fun write(logins: List<PlainLogin>): String = buildString {
        append("name,url,username,password\r\n")
        for (l in logins) {
            listOf(l.host, "https://${l.host}/", l.username, l.password)
                .joinTo(this, ",", postfix = "\r\n") { "\"" + it.replace("\"", "\"\"") + "\"" }
        }
    }

    /** @throws IllegalArgumentException if this is not a password file; the message never quotes the file. */
    fun read(text: String): Import {
        val rows = rows(text).iterator()
        val header = if (rows.hasNext()) rows.next().map { it.lowercase() } else emptyList()
        val columns = listOf("url", "username", "password").map { header.indexOf(it) }
        require(columns.all { it >= 0 }) { "No url, username or password column" }

        val logins = LinkedHashMap<Pair<String, String>, PlainLogin>()
        var count = 0
        var skipped = 0
        for (row in rows) {
            require(++count <= MAX_ROWS) { "More than $MAX_ROWS rows" }
            val fields = columns.mapNotNull { row.getOrNull(it) }
            if (fields.size < 3 || fields.any { it.length > MAX_FIELD }) {
                skipped++
                continue
            }
            val (url, username, password) = fields
            val host = Logins.host(url)
            if (host == null || password.isEmpty()) skipped++
            else logins[host to username] = PlainLogin(host, username, password)
        }
        return Import(logins.values.toList(), skipped)
    }

    /** RFC 4180 with any line end. Lazy, so an oversized file is refused before all of it is parsed. */
    private fun rows(text: String): Sequence<List<String>> = sequence {
        var i = if (text.startsWith('\uFEFF')) 1 else 0
        while (i < text.length) {
            val row = ArrayList<String>()
            while (true) {
                val field = StringBuilder()
                if (i < text.length && text[i] == '"') {
                    i++
                    while (true) {
                        val end = text.indexOf('"', i)
                        require(end >= 0) { "Unterminated quote" }
                        field.append(text, i, end)
                        i = end + 1
                        if (i >= text.length || text[i] != '"') break
                        field.append('"')
                        i++
                    }
                }
                val start = i
                while (i < text.length && text[i] != ',' && text[i] != '\r' && text[i] != '\n') i++
                field.append(text, start, i)
                row.add(field.toString())
                if (i < text.length && text[i] == ',') i++ else break
            }
            i += if (text.startsWith("\r\n", i)) 2 else 1
            if (row.size > 1 || row[0].isNotEmpty()) yield(row)
        }
    }
}
