package com.arch.browser.engine

import android.content.Context
import android.content.res.AssetFileDescriptor
import java.io.FileInputStream
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.nio.channels.FileChannel

/**
 * Near-zero-heap domain blocker.
 *
 * `assets/blocklist.bin` is a sorted array of 64-bit FNV-1a host hashes, kept
 * uncompressed (see `androidResources.noCompress` in build.gradle.kts) so it can be
 * memory-mapped straight out of the APK. Matching is a binary search over the
 * mapped buffer — the table lives in the page cache, not the ART heap, so the whole
 * blocker costs a few dozen bytes of Java objects regardless of list size.
 *
 * [isBlocked] is safe to call from WebView worker threads.
 */
class ContentBlocker(private val context: Context) {

    @Volatile private var hashes: LongBuffer? = null
    @Volatile private var count: Int = 0
    @Volatile private var loaded = false

    /** Map the table. Blocking; call off the main thread. [isBlocked] does it on demand otherwise. */
    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            try {
                val afd: AssetFileDescriptor = context.assets.openFd(ASSET)
                FileInputStream(afd.fileDescriptor).use { fis ->
                    val channel: FileChannel = fis.channel
                    val mapped = channel.map(
                        FileChannel.MapMode.READ_ONLY,
                        afd.startOffset,
                        afd.declaredLength
                    ).order(ByteOrder.LITTLE_ENDIAN)
                    hashes = mapped.asLongBuffer()
                    count = (afd.declaredLength / 8L).toInt()
                }
            } catch (e: Exception) {
                // Asset missing or not mmap-able (e.g. got compressed): blocker disabled.
                hashes = null
                count = 0
            } finally {
                loaded = true
            }
        }
    }

    /** True if [host] or any of its parent domains is on the blocklist. */
    fun isBlocked(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        ensureLoaded()
        val table = hashes ?: return false
        var h = host.lowercase().trimEnd('.')
        while (true) {
            if (contains(table, fnv1a(h))) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
            if (h.isEmpty()) return false
        }
    }

    private fun contains(table: LongBuffer, key: Long): Boolean {
        var lo = 0
        var hi = count - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val v = table.get(mid)
            when {
                v < key -> lo = mid + 1
                v > key -> hi = mid - 1
                else -> return true
            }
        }
        return false
    }

    companion object {
        private const val ASSET = "blocklist.bin"
        private const val FNV_OFFSET = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
        private const val FNV_PRIME = 0x100000001b3L

        /** Must match the generator in tools/BlockListGen.java exactly. */
        fun fnv1a(s: String): Long {
            var h = FNV_OFFSET
            for (c in s) {
                h = h xor (c.code.toLong() and 0xFF)
                h *= FNV_PRIME
            }
            return h
        }
    }
}
