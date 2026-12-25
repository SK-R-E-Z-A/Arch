package com.arch.browser.ui

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.appcompat.app.AppCompatDelegate
import com.arch.browser.R

/** Dark, light or like the phone; see Prefs.theme. */
object Themes {

    val NAMES = listOf(R.string.library_theme_dark, R.string.library_theme_light, R.string.library_theme_system)

    /** Open screens are recreated by AppCompat if this changes how they look. */
    fun apply(theme: Int) = AppCompatDelegate.setDefaultNightMode(
        when (theme) {
            1 -> AppCompatDelegate.MODE_NIGHT_NO
            2 -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            else -> AppCompatDelegate.MODE_NIGHT_YES
        }
    )

    fun isNight(context: Context): Boolean =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** AppCompat themes activities only; what lives outside of them needs its colours from here. */
    fun context(app: Context, night: Boolean): Context = ContextThemeWrapper(app, R.style.Theme_Arch).apply {
        applyOverrideConfiguration(
            Configuration().apply {
                fontScale = 0f // 0: leave the phone's
                uiMode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
        )
    }
}
