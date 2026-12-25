package com.arch.browser.engine

import android.net.Uri

/** A video or sound file a page uses. */
class Media private constructor(val url: String, val mime: String) {
    /** A playlist of pieces: nothing to download as one file. */
    val isStream get() = mime in STREAMS
    val name: String get() = Uri.parse(url).lastPathSegment?.takeIf { it.isNotBlank() } ?: url

    companion object {
        private const val HLS = "application/vnd.apple.mpegurl"
        private const val DASH = "application/dash+xml"
        private val STREAMS = setOf(HLS, DASH)
        private val TYPES = mapOf(
            "mp4" to "video/mp4", "m4v" to "video/mp4", "webm" to "video/webm", "mkv" to "video/x-matroska",
            "mov" to "video/quicktime", "3gp" to "video/3gpp", "ogv" to "video/ogg",
            "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "ogg" to "audio/ogg", "oga" to "audio/ogg",
            "opus" to "audio/ogg", "wav" to "audio/wav", "flac" to "audio/flac",
            "m3u8" to HLS, "mpd" to DASH,
        )

        /** By the extension of the path; what follows the "?" is up to the server. */
        fun mimeOf(url: String): String? =
            Uri.parse(url).lastPathSegment?.substringAfterLast('.', "")?.lowercase()?.let { TYPES[it] }

        /** [requested]: everything the page loaded. [playing]: what its players name, so media whatever the address looks like. */
        fun find(requested: List<String>, playing: List<String>): List<Media> {
            fun web(url: String) = url.startsWith("https://") || url.startsWith("http://")
            val players = playing.filter(::web).map { Media(it, mimeOf(it) ?: "video/*") }
            val loaded = requested.filter(::web).mapNotNull { url -> mimeOf(url)?.let { Media(url, it) } }
            return (players + loaded).distinctBy { it.url }
        }
    }
}
