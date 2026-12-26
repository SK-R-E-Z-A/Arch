package com.arch.browser.ui

import android.app.Activity
import android.app.KeyguardManager
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.arch.browser.R

/**
 * Asks for the phone's own lock before saved passwords are used. One confirmation counts for five
 * minutes everywhere in the app and is forgotten with the process. Create it with the activity.
 */
class Unlock(private val activity: ComponentActivity) {

    private var action: (() -> Unit)? = null
    private var refused: () -> Unit = {}

    /** The lock screen is up, or its answer is still to come. */
    val asking get() = action != null

    private val screen = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val run = action
        action = null
        if (it.resultCode == Activity.RESULT_OK) {
            openUntil = SystemClock.elapsedRealtime() + VALID
            run?.invoke()
        } else {
            refused()
        }
    }

    /** Run [action] once unlocked. On a phone without a screen lock it never runs. */
    fun run(
        refused: () -> Unit = {},
        title: Int = R.string.passwords_unlock,
        /** Ask even if the phone was confirmed a moment ago. */
        again: Boolean = false,
        action: () -> Unit,
    ) {
        val keyguard = activity.getSystemService(KeyguardManager::class.java)
        // BiometricPrompt would be one more dependency; this still works on every version.
        @Suppress("DEPRECATION")
        val ask = if (keyguard.isDeviceSecure) {
            keyguard.createConfirmDeviceCredentialIntent(activity.getString(title), null)
        } else null
        if (ask == null) {
            openUntil = 0
            activity.toast(if (title == R.string.passwords_unlock) R.string.passwords_no_lock else R.string.private_no_lock)
            return refused()
        }
        if (isOpen && !again) return action()
        this.action = action
        this.refused = refused
        screen.launch(ask)
    }

    companion object {
        private const val VALID = 5 * 60_000L
        private var openUntil = 0L

        val isOpen get() = SystemClock.elapsedRealtime() < openUntil
    }
}
