package com.arch.browser.ui

import android.content.res.Resources
import com.arch.browser.R
import com.arch.browser.util.Prefs

/** The user's choices from the Customize screen, laid over a theme before anything is drawn with it. */
object Look {
    val ACCENTS = listOf(
        R.string.look_crimson to R.style.Accent, R.string.look_blue to R.style.Accent_Blue,
        R.string.look_violet to R.style.Accent_Violet, R.string.look_green to R.style.Accent_Green,
        R.string.look_amber to R.style.Accent_Amber, R.string.look_mono to R.style.Accent_Mono,
    )
    val CORNERS = listOf(
        R.string.look_round to R.style.Corners,
        R.string.look_soft to R.style.Corners_Soft,
        R.string.look_square to R.style.Corners_Square,
    )

    fun apply(theme: Resources.Theme, prefs: Prefs) {
        theme.applyStyle(R.style.Look_Default, true)
        theme.applyStyle(ACCENTS.getOrElse(prefs.accent) { ACCENTS[0] }.second, true)
        theme.applyStyle(CORNERS.getOrElse(prefs.corners) { CORNERS[0] }.second, true)
        if (prefs.blackBackground) theme.applyStyle(R.style.Black, true)
        if (!prefs.homeGlow) theme.applyStyle(R.style.NoGlow, true)
    }

    /** Changes whenever a screen built earlier has to be rebuilt. */
    fun stamp(prefs: Prefs): String = with(prefs) {
        "$accent $corners $blackBackground $homeGlow $barTop $showBack $homeName $homeSearch $homeSites $homeRecent"
    }
}
