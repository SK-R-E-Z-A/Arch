package com.arch.browser

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/** The entries shown on a long press of Arch's icon. Set from code, so they follow the application id. */
object AppShortcuts {
    const val NEW_TAB = "com.arch.browser.NEW_TAB"
    const val PRIVATE_TAB = "com.arch.browser.PRIVATE_TAB"
    const val SCAN = "com.arch.browser.SCAN_QR"
    /** From [SearchWidget]. */
    const val SEARCH = "com.arch.browser.SEARCH"

    fun publish(context: Context, private: Boolean) {
        fun entry(action: String, label: Int, icon: Int) = ShortcutInfoCompat.Builder(context, action)
            .setShortLabel(context.getString(label))
            .setIcon(IconCompat.createWithResource(context, icon))
            .setIntent(Intent(context, MainActivity::class.java).setAction(action))
            .build()
        val entries = listOfNotNull(
            entry(NEW_TAB, R.string.new_tab, R.drawable.shortcut_new_tab),
            if (private) entry(PRIVATE_TAB, R.string.private_tab, R.drawable.shortcut_private) else null,
            entry(SCAN, R.string.page_qr_title, R.drawable.shortcut_scan),
        )
        // Some launchers have no shortcuts and throw; the app works the same without them.
        runCatching { ShortcutManagerCompat.setDynamicShortcuts(context, entries) }
    }
}
