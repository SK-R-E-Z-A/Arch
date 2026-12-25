package com.arch.browser.util

/** The last [max] things added. Safe from any thread. */
class Recent<T>(private val max: Int) {
    private val items = ArrayDeque<T>()

    @Synchronized fun add(item: T) {
        if (items.size == max) items.removeFirst()
        items.addLast(item)
    }

    @Synchronized fun clear() = items.clear()
    @Synchronized fun toList(): List<T> = items.toList()
}
