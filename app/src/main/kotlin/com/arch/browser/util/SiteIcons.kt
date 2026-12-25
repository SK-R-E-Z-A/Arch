package com.arch.browser.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.arch.browser.engine.ContentBlocker
import java.io.File

/** Favicons by host: a small memory cache over PNG files in the cache folder. Main thread, except [save]. */
object SiteIcons {

    private val memory = LruCache<String, Bitmap>(64)

    fun remember(host: String, icon: Bitmap) {
        memory.put(host, icon)
    }

    /** Blocking. */
    fun save(context: Context, host: String, icon: Bitmap) {
        dir(context).mkdirs()
        file(context, host).outputStream().use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // ponytail: decodes a ~2 KB PNG on the main thread the first time a host is shown.
    fun get(context: Context, host: String?): Bitmap? {
        host ?: return null
        return memory.get(host) ?: BitmapFactory.decodeFile(file(context, host).path)?.also { memory.put(host, it) }
    }

    /** Icons reveal visited sites, so they go when history goes. */
    fun clear(context: Context) {
        memory.evictAll()
        dir(context).deleteRecursively()
    }

    private fun dir(context: Context) = File(context.cacheDir, "icons")
    private fun file(context: Context, host: String) =
        File(dir(context), java.lang.Long.toHexString(ContentBlocker.fnv1a(host)))
}
