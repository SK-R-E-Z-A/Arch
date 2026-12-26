package com.arch.browser

import android.os.Bundle
import android.view.View
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.arch.browser.databinding.ActivitySettingsBinding
import com.arch.browser.databinding.ItemSettingBinding
import com.arch.browser.ui.Look
import com.arch.browser.util.ServiceLocator
import kotlin.reflect.KMutableProperty0

/** Colours, shapes and what is on screen. Each change rebuilds this screen, which is the preview. */
class CustomizeActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val prefs get() = ServiceLocator.prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        binding.btnSettingsBack.setOnClickListener { finish() }
        binding.screenTitle.setText(R.string.look_title)

        choice(R.string.look_accent, Look.ACCENTS.map { it.first }, prefs::accent)
        choice(R.string.look_corners, Look.CORNERS.map { it.first }, prefs::corners)
        choice(R.string.look_bar, listOf(R.string.look_bottom, R.string.look_top), prefs.barTop.compareTo(false)) {
            prefs.barTop = it == 1
        }
        toggle(R.string.look_black, prefs::blackBackground)
        toggle(R.string.look_back, prefs::showBack)
        toggle(R.string.look_name, prefs::homeName)
        toggle(R.string.look_glow, prefs::homeGlow)
        toggle(R.string.look_search, prefs::homeSearch)
        toggle(R.string.look_sites, prefs::homeSites)
        toggle(R.string.look_recent, prefs::homeRecent)
        row(R.string.look_menu).root.setOnClickListener { menuTiles() }
        row(R.string.look_reset).root.setOnClickListener {
            prefs.resetLook()
            recreate()
        }
    }

    private val toggles = ArrayList<() -> Unit>()

    // Not in onCreate: after a rebuild the switches came up off there, seen on a phone.
    override fun onResume() {
        super.onResume()
        toggles.forEach { it() }
    }

    private fun menuTiles() {
        // Settings is not on the list: it is the way back here.
        val tiles = listOf(
            R.string.new_tab, R.string.private_tab, R.string.bookmarks, R.string.history, R.string.downloads,
            R.string.block_ads, R.string.desktop_site, R.string.text_size, R.string.read_aloud, R.string.translate,
            R.string.save_pdf, R.string.add_to_home, R.string.full_screen, R.string.page_tools, R.string.scripts_ai_title,
        )
        val names = tiles.map { resources.getResourceEntryName(it) }
        val hidden = prefs.hiddenTiles.split(' ')
        val shown = BooleanArray(tiles.size) { names[it] !in hidden }
        AlertDialog.Builder(this)
            .setTitle(R.string.look_menu)
            .setMultiChoiceItems(tiles.map { getString(it) }.toTypedArray(), shown) { _, i, on -> shown[i] = on }
            .setPositiveButton(R.string.save) { _, _ ->
                prefs.hiddenTiles = names.filterIndexed { i, _ -> !shown[i] }.joinToString(" ")
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun row(@StringRes title: Int): ItemSettingBinding {
        val b = ItemSettingBinding.inflate(layoutInflater, binding.rows, true)
        b.title.setText(title)
        b.summary.visibility = View.GONE
        b.toggle.visibility = View.GONE
        return b
    }

    private fun choice(@StringRes title: Int, names: List<Int>, value: KMutableProperty0<Int>) =
        choice(title, names, value.get()) { value.set(it) }

    private fun choice(@StringRes title: Int, names: List<Int>, now: Int, pick: (Int) -> Unit) {
        val b = row(title)
        b.summary.visibility = View.VISIBLE
        b.summary.setText(names.getOrElse(now) { names[0] })
        b.root.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(names.map { getString(it) }.toTypedArray(), now) { d, i ->
                    d.dismiss()
                    pick(i)
                    recreate()
                }
                .show()
        }
    }

    private fun toggle(@StringRes title: Int, value: KMutableProperty0<Boolean>) {
        val b = row(title)
        b.toggle.visibility = View.VISIBLE
        b.toggle.isSaveEnabled = false // every row has the same view id
        toggles += { b.toggle.isChecked = value.get() }
        b.root.setOnClickListener {
            value.set(!value.get())
            recreate()
        }
    }
}
