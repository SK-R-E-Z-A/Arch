package com.arch.browser.util

import android.content.Context
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** User settings. Reads are in-memory after the first, so any thread may use them. */
class Prefs(context: Context) {

    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var searchEngine: Int by int("search_engine", 0)
    var textZoom: Int by int("text_zoom", 100)
    var blockAds: Boolean by bool("block_ads", true)
    var darkPages: Boolean by bool("dark_pages", true)
    var clearOnStart: Boolean by bool("clear_on_start", false)

    /** Hosts where the user switched ad blocking off. */
    fun adsAllowedOn(host: String?): Boolean = host != null && host in adsAllowed()

    fun setAdsAllowed(host: String, allowed: Boolean) =
        sp.edit().putStringSet(ADS, if (allowed) adsAllowed() + host else adsAllowed() - host).apply()

    private fun adsAllowed(): Set<String> = sp.getStringSet(ADS, null).orEmpty()

    fun toUrl(input: String): String =
        UrlUtils.toUrlOrSearch(input, UrlUtils.ENGINES.getOrElse(searchEngine) { UrlUtils.ENGINES[0] }.second)

    private fun int(key: String, default: Int) = object : ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getInt(key, default)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) = sp.edit().putInt(key, value).apply()
    }

    private fun bool(key: String, default: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getBoolean(key, default)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) =
            sp.edit().putBoolean(key, value).apply()
    }

    private companion object {
        const val ADS = "ads_allowed"
    }
}
