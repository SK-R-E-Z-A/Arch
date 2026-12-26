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
    var lockPrivate: Boolean by bool("lock_private", false)

    /** 0 dark, 1 light, 2 like the phone. */
    var theme: Int by int("theme", 0)
    var autoHide: Boolean by bool("auto_hide", false)

    // The Customize screen
    var accent: Int by int("accent", 0)
    var corners: Int by int("corners", 0)
    var blackBackground: Boolean by bool("black_background", false)
    var homeGlow: Boolean by bool("home_glow", true)
    var barTop: Boolean by bool("bar_top", false)
    var showBack: Boolean by bool("show_back", true)
    var homeName: Boolean by bool("home_name", true)
    var homeSearch: Boolean by bool("home_search", true)
    var homeSites: Boolean by bool("home_sites", true)
    var homeRecent: Boolean by bool("home_recent", true)
    /** Menu tiles the user took out, by the name of their label. */
    var hiddenTiles: String by string("hidden_tiles", "")
    var imagesOnWifiOnly: Boolean by bool("wifi_images", false)
    var doNotTrack: Boolean by bool("do_not_track", false)
    /** Extra headers for the page loads Arch starts itself. WebView offers no way to add them to links. */
    val pageHeaders: Map<String, String> get() = if (doNotTrack) mapOf("DNT" to "1", "Sec-GPC" to "1") else emptyMap()
    var forceZoom: Boolean by bool("force_zoom", false)
    var thirdPartyCookies: Boolean by bool("third_party_cookies", false)
    var pageCss: String by string("page_css", "")

    /** One "keyword address" per line; %s in the address is what follows the keyword. */
    var searchWords: String by string("search_words", UrlUtils.SEARCH_WORDS)

    /** Own ad rules, one per line, and the addresses of subscribed lists. */
    var adRules: String by string("ad_rules", "")
    var adLists: String by string("ad_lists", "")

    /** Sites the user pinned to the start page, one "address<tab>title" per line. */
    private var pins: String by string("pins", "")

    /** Address to title, in the order pinned. */
    fun pinned(): List<Pair<String, String>> =
        pins.lines().filter { it.isNotEmpty() }.map { it.substringBefore('\t') to it.substringAfter('\t', "") }

    fun isPinned(url: String): Boolean = pinned().any { it.first == url }

    /** Pin [url], or unpin it if it is pinned. False when all [MAX_PINS] places are taken. */
    fun togglePin(url: String, title: String = ""): Boolean {
        val old = pinned()
        val new = if (old.any { it.first == url }) old.filter { it.first != url }
        else if (old.size >= MAX_PINS) return false
        else old + (url to title.replace(Regex("\\s+"), " "))
        pins = new.joinToString("\n") { "${it.first}\t${it.second}" }
        return true
    }

    /** The notification permission is asked for once, at the first download. */
    var askedNotifications: Boolean by bool("asked_notifications", false)

    var aiUrl: String by string("ai_url", "")
    var aiModel: String by string("ai_model", "")
    var aiPrompt: String by string("ai_prompt", "")
    /** Encrypted, see [Secrets]. */
    var aiKey: String by string("ai_key", "")

    var davUrl: String by string("dav_url", "")
    var davUser: String by string("dav_user", "")
    /** Encrypted, see [Secrets]. */
    var davPassword: String by string("dav_password", "")

    fun resetLook() = sp.edit().run {
        listOf(
            "accent", "corners", "black_background", "home_glow", "bar_top", "show_back",
            "home_name", "home_search", "home_sites", "home_recent", "hidden_tiles",
        ).forEach(::remove)
        apply()
    }

    /** The user's answer for [host] and "camera", "microphone" or "location"; null if never asked. */
    fun permission(host: String, what: String): Boolean? =
        if (sp.contains("perm|$what|$host")) sp.getBoolean("perm|$what|$host", false) else null

    fun setPermission(host: String, what: String, allowed: Boolean?) =
        sp.edit().run { if (allowed == null) remove("perm|$what|$host") else putBoolean("perm|$what|$host", allowed) }.apply()

    /** Hosts where the user switched ad blocking off. */
    fun adsAllowedOn(host: String?): Boolean = host != null && host in adsAllowed()

    fun setAdsAllowed(host: String, allowed: Boolean) =
        sp.edit().putStringSet(ADS, if (allowed) adsAllowed() + host else adsAllowed() - host).apply()

    private fun adsAllowed(): Set<String> = sp.getStringSet(ADS, null).orEmpty()

    fun toUrl(input: String): String =
        UrlUtils.shortcut(input, searchWords) ?: UrlUtils.toUrlOrSearch(input, UrlUtils.ENGINES.getOrElse(searchEngine) { UrlUtils.ENGINES[0] }.second)

    private fun int(key: String, default: Int) = object : ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getInt(key, default)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) = sp.edit().putInt(key, value).apply()
    }

    private fun string(key: String, default: String) = object : ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getString(key, default)!!
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) = sp.edit().putString(key, value).apply()
    }

    private fun bool(key: String, default: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getBoolean(key, default)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) =
            sp.edit().putBoolean(key, value).apply()
    }

    companion object {
        const val MAX_PINS = 8
        private const val ADS = "ads_allowed"
    }
}
