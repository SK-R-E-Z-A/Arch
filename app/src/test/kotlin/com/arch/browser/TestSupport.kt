package com.arch.browser

import android.os.Looper
import org.robolectric.Shadows.shadowOf

/** Pump the main looper until [condition] holds; IO coroutines finish on real background threads. */
fun waitUntil(what: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + 5_000_000_000L
    while (true) {
        shadowOf(Looper.getMainLooper()).idle()
        if (condition()) return
        check(System.nanoTime() < deadline) { "Timed out waiting for: $what" }
        Thread.sleep(5)
    }
}
