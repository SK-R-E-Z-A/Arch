package com.arch.browser.tab

import android.net.Uri
import android.webkit.PermissionRequest

/** A page in [tab] asks for the camera, microphone or location. WebView gets exactly one answer. Main thread. */
class PermissionAsk(
    val tab: TabModel,
    /** Who asks: the frame's own origin, which for an embedded page is not the address in the bar. */
    origin: Uri,
    /** Empty if this is something Arch never grants. */
    val wants: List<String>,
    /** What WebView names when it withdraws the question: its PermissionRequest, or [LOCATION]. */
    val source: Any,
    private val reply: (Boolean) -> Unit,
) {
    val site: String? = site(origin)
    private var answered = false

    fun answer(allowed: Boolean) {
        if (answered) return
        answered = true
        reply(allowed)
    }

    /** What earlier answers decide, or null if the user has to be asked. */
    fun decide(remembered: (what: String) -> Boolean?): Boolean? = when {
        site == null || wants.isEmpty() || wants.any { remembered(it) == false } -> false
        wants.all { remembered(it) == true } -> true
        else -> null
    }

    companion object {
        const val CAMERA = "camera"
        const val MICROPHONE = "microphone"
        const val LOCATION = "location"

        /** The key answers are remembered under: host, plus the port if unusual. Null unless https. */
        fun site(url: Uri): String? {
            if (!url.scheme.equals("https", ignoreCase = true)) return null
            val host = url.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return if (url.port == -1 || url.port == 443) host else "$host:${url.port}"
        }

        /** WebView grants all of [resources] or none, so one that Arch never grants (DRM id, MIDI) refuses the lot. */
        fun wants(resources: Array<String>): List<String> = resources.map {
            when (it) {
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> CAMERA
                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> MICROPHONE
                else -> return emptyList()
            }
        }
    }
}
