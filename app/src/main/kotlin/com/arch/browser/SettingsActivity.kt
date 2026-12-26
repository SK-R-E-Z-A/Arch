package com.arch.browser

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.arch.browser.databinding.ActivitySettingsBinding
import com.arch.browser.databinding.ItemSettingBinding
import com.arch.browser.ui.Look
import com.arch.browser.ui.Themes
import com.arch.browser.ui.Unlock
import com.arch.browser.util.BrowsingData
import com.arch.browser.util.ServiceLocator
import com.arch.browser.util.UrlUtils
import kotlinx.coroutines.launch
import kotlin.reflect.KMutableProperty0

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val prefs get() = ServiceLocator.prefs
    private val unlock = Unlock(this)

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

        val engine = row(R.string.search_engine)
        engine.summary.text = UrlUtils.ENGINES[prefs.searchEngine].first
        engine.root.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.search_engine)
                .setSingleChoiceItems(UrlUtils.ENGINES.map { it.first }.toTypedArray(), prefs.searchEngine) { d, i ->
                    prefs.searchEngine = i
                    engine.summary.text = UrlUtils.ENGINES[i].first
                    d.dismiss()
                }
                .show()
        }
        row(R.string.library_words, R.string.library_words_summary).root.setOnClickListener {
            EditorActivity.open(this, R.string.library_words, R.string.library_words_help, prefs.searchWords) {
                ServiceLocator.prefs.searchWords = it
            }
        }
        val theme = row(R.string.library_theme)
        theme.summary.setText(Themes.NAMES[prefs.theme])
        theme.root.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.library_theme)
                .setSingleChoiceItems(Themes.NAMES.map { getString(it) }.toTypedArray(), prefs.theme) { d, i ->
                    prefs.theme = i
                    theme.summary.setText(Themes.NAMES[i])
                    d.dismiss()
                    Themes.apply(i)
                }
                .show()
        }
        row(R.string.look_title, R.string.look_summary).root.setOnClickListener {
            startActivity(Intent(this, CustomizeActivity::class.java))
        }
        toggle(R.string.library_auto_hide, R.string.library_auto_hide_summary, prefs::autoHide)
        if (ServiceLocator.pageScripts.supported) {
            row(R.string.library_css, R.string.library_css_summary).root.setOnClickListener {
                EditorActivity.open(this, R.string.library_css, R.string.library_css_help, prefs.pageCss) {
                    ServiceLocator.prefs.pageCss = it
                    ServiceLocator.tabManager.refreshScripts()
                }
            }
        }
        toggle(R.string.block_ads, R.string.block_ads_summary, prefs::blockAds)
        row(R.string.scripts_title, R.string.scripts_summary).root.setOnClickListener {
            startActivity(Intent(this, ScriptsActivity::class.java))
        }
        row(R.string.scripts_ai_title, R.string.scripts_ai_summary).root.setOnClickListener { aiSettings() }
        row(R.string.downloads_filters, R.string.downloads_filters_summary).root.setOnClickListener {
            startActivity(Intent(this, FiltersActivity::class.java))
        }
        toggle(R.string.dark_pages, R.string.dark_pages_summary, prefs::darkPages)
        toggle(R.string.site_force_zoom, R.string.site_force_zoom_summary, prefs::forceZoom)
        toggle(R.string.site_wifi_images, R.string.site_wifi_images_summary, prefs::imagesOnWifiOnly)
        toggle(R.string.site_third_party_cookies, R.string.site_third_party_cookies_summary, prefs::thirdPartyCookies)
        toggle(R.string.site_do_not_track, R.string.site_do_not_track_summary, prefs::doNotTrack)
        toggle(R.string.clear_on_start, R.string.clear_on_start_summary, prefs::clearOnStart)
        if (ServiceLocator.tabManager.supportsPrivate) lockPrivateRow()
        row(R.string.passwords_title, R.string.passwords_summary).root.setOnClickListener {
            startActivity(Intent(this, LoginsActivity::class.java))
        }
        row(R.string.passwords_sync_title, R.string.passwords_sync_summary).root.setOnClickListener {
            startActivity(Intent(this, SyncActivity::class.java))
        }
        row(R.string.clear_data, R.string.clear_data_summary).root.setOnClickListener { confirmClear() }
        row(R.string.default_browser, R.string.default_browser_summary).root.setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }
    }

    /** Switching it off takes the unlock too, or anyone holding the phone could. */
    private fun lockPrivateRow() {
        val b = row(R.string.private_lock, R.string.private_lock_summary)
        b.toggle.visibility = View.VISIBLE
        b.toggle.isSaveEnabled = false
        toggles += { b.toggle.isChecked = prefs.lockPrivate }
        b.root.setOnClickListener {
            unlock.run(title = R.string.private_unlock, again = true) {
                prefs.lockPrivate = !prefs.lockPrivate
                if (!prefs.lockPrivate) (application as ArchApplication).privateLock.locked = false
                b.toggle.isChecked = prefs.lockPrivate
            }
        }
    }

    private fun row(@StringRes title: Int, @StringRes summary: Int = 0): ItemSettingBinding {
        val b = ItemSettingBinding.inflate(layoutInflater, binding.rows, true)
        b.title.setText(title)
        if (summary != 0) b.summary.setText(summary)
        b.toggle.visibility = View.GONE
        return b
    }

    private val toggles = ArrayList<() -> Unit>()

    private var look = ""

    override fun onStart() {
        super.onStart()
        val now = Look.stamp(prefs)
        if (look.isNotEmpty() && look != now) recreate()
        look = now
        toggles.forEach { it() }
    }

    private fun toggle(@StringRes title: Int, @StringRes summary: Int, value: KMutableProperty0<Boolean>) {
        val b = row(title, summary)
        b.toggle.visibility = View.VISIBLE
        b.toggle.isSaveEnabled = false // every row has the same view id
        toggles += { b.toggle.isChecked = value.get() }
        b.root.setOnClickListener {
            value.set(!value.get())
            b.toggle.isChecked = value.get()
            ServiceLocator.tabManager.applyPrefs()
        }
    }

    override fun onResume() {
        super.onResume()
        toggles.forEach { it() }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle(R.string.clear_data)
            .setMessage(R.string.clear_data_message)
            .setPositiveButton(R.string.clear) { _, _ ->
                lifecycleScope.launch {
                    BrowsingData.clear(applicationContext)
                    Toast.makeText(applicationContext, R.string.cleared, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
