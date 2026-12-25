package com.arch.browser.engine

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener

/** Reads text aloud with the phone's own speech engine. [onDone] runs on any thread, success or not. */
class Speaker(context: Context, text: String, private val onDone: (ok: Boolean) -> Unit) {

    private val parts = chunks(text, TextToSpeech.getMaxSpeechInputLength() - 1)

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS && parts.isNotEmpty()) speak() else onDone(false)
    }

    private fun speak() {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) {
                if (id == parts.lastIndex.toString()) onDone(true)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = onDone(false)
        })
        parts.forEachIndexed { i, part -> tts.speak(part, TextToSpeech.QUEUE_ADD, null, i.toString()) }
    }

    fun stop() = tts.shutdown()

    companion object {
        /** Split at line ends or spaces so that no piece is longer than [max]. */
        fun chunks(text: String, max: Int): List<String> {
            val out = ArrayList<String>()
            var rest = text.trim()
            while (rest.length > max) {
                val head = rest.substring(0, max)
                val cut = head.lastIndexOf('\n').takeIf { it > 0 } ?: head.lastIndexOf(' ').takeIf { it > 0 } ?: max
                out.add(rest.substring(0, cut).trim())
                rest = rest.substring(cut).trim()
            }
            if (rest.isNotEmpty()) out.add(rest)
            return out
        }
    }
}
