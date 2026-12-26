package com.arch.browser.ui

import android.app.Activity
import android.app.Dialog
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.arch.browser.R
import com.arch.browser.databinding.ItemMenuBinding
import com.arch.browser.databinding.SheetMenuBinding
import com.arch.browser.util.ServiceLocator

/** The main menu: a row of icon buttons over a grid of labelled tiles. */
class MenuSheet(
    private val activity: Activity,
    private val quick: List<Action>,
    private val tiles: List<Action>,
) : Dialog(activity, R.style.Sheet) {

    class Action(
        @DrawableRes val icon: Int,
        @StringRes val label: Int,
        val on: Boolean = false,
        val enabled: Boolean = true,
        val run: () -> Unit,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Look.apply(context.theme, ServiceLocator.prefs)
        val b = SheetMenuBinding.inflate(layoutInflater)
        setContentView(b.root)
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        window?.setGravity(Gravity.BOTTOM)
        setCanceledOnTouchOutside(true)

        val height = (52 * activity.resources.displayMetrics.density).toInt()
        for (action in quick) {
            val button = ImageButton(activity).apply {
                setImageResource(action.icon)
                setBackgroundResource(R.drawable.bg_menu_tile)
                imageTintList = ContextCompat.getColorStateList(activity, R.color.on_tile)
                contentDescription = activity.getString(action.label)
                isEnabled = action.enabled
                isSelected = action.on
                alpha = if (action.enabled) 1f else 0.35f
                setOnClickListener { run(action) }
            }
            b.quick.addView(button, LinearLayout.LayoutParams(0, height, 1f))
        }
        for (action in tiles) {
            val tile = ItemMenuBinding.inflate(layoutInflater, b.tiles, false).root
            tile.setText(action.label)
            tile.setCompoundDrawablesRelativeWithIntrinsicBounds(0, action.icon, 0, 0)
            tile.isSelected = action.on
            tile.setOnClickListener { run(action) }
            (tile.layoutParams as GridLayout.LayoutParams).columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            b.tiles.addView(tile)
        }
    }

    private fun run(action: Action) {
        dismiss()
        action.run()
    }
}
