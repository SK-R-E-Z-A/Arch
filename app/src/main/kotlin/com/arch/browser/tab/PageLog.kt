package com.arch.browser.tab

import com.arch.browser.util.Recent

/** What the page of a tab asked for and said. In memory only, and gone with the page. Safe from any thread. */
class PageLog {
    class Request(val method: String, url: String, val blocked: Boolean) {
        val url = url.take(4096)
        val time = System.currentTimeMillis()
    }

    class Message(val level: String, text: String, source: String, line: Int) {
        val text = text.take(2000)
        val source = if (source.isEmpty()) "" else "${source.take(300)}:$line"
        val time = System.currentTimeMillis()
    }

    val requests = Recent<Request>(500)
    val console = Recent<Message>(200)

    fun clear() {
        requests.clear()
        console.clear()
    }
}
