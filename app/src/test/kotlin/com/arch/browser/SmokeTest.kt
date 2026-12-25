package com.arch.browser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import com.arch.browser.util.ServiceLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog

/** Launches the real activities. One test because ServiceLocator's singletons outlive a test method. */
@RunWith(RobolectricTestRunner::class)
class SmokeTest {

    @Test fun `launch, open a link, refuse http, use the library`() {
        val main = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = main.get()
        val tabs = ServiceLocator.tabManager
        waitUntil("first tab attached") { tabs.currentTab()?.isLive == true }

        val home = activity.findViewById<View>(R.id.home_overlay)
        assertTrue("home screen must survive attaching a WebView", home.isShown)

        // A full-screen video must not stay over the tab a link opens.
        var left = 0
        activity.onFullscreen(View(activity), WebChromeClient.CustomViewCallback { left++ })
        main.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")))
        waitUntil("link opened") { tabs.currentTab()?.url == "https://example.com" && tabs.currentTab()!!.isLive }
        assertEquals("https://example.com", shadowOf(tabs.currentTab()!!.webView).lastLoadedUrl)
        assertFalse(home.isShown)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.video_container).visibility)
        assertEquals(1, left)

        // Dropdowns and JS dialogs need the Activity; an off-screen tab must not hold on to it.
        fun host(wv: WebView) = (wv.context as MutableContextWrapper).baseContext
        val shown = tabs.currentTab()!!.webView!!
        assertEquals(activity, host(shown))
        val hidden = tabs.tabs.value.first { it.isLive && it.webView !== shown }.webView!!
        assertNotEquals(activity, host(hidden))

        val http = Uri.parse("http://plain.example/")
        tabs.insecure(tabs.currentTab()!!, http, secureFailed = false)
        waitUntil("warning") { ShadowDialog.getLatestDialog()?.isShowing == true }
        val warning = ShadowDialog.getLatestDialog() as AlertDialog
        warning.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        waitUntil("dismissed") { !warning.isShowing }
        assertFalse("Go back must not approve the host", tabs.mayLoad(http))

        activity.onDownload("blob:https://other.example/1", null, null, null)
        assertEquals(
            activity.getString(R.string.download_unsupported),
            activity.findViewById<TextView>(R.id.snackbar_text).text,
        )

        ServiceLocator.database.addHistory("https://example.com/", "Example", System.currentTimeMillis())
        val library = Robolectric.buildActivity(
            LibraryActivity::class.java, LibraryActivity.intent(activity, history = true)
        ).setup().get()
        val list = library.findViewById<RecyclerView>(R.id.rv_pages)
        waitUntil("history rows") { list.adapter!!.itemCount == 2 && list.childCount == 2 } // header + page
        list.getChildAt(1).performClick()
        assertEquals(Activity.RESULT_OK, shadowOf(library).resultCode)
        assertEquals("https://example.com/", shadowOf(library).resultIntent.getStringExtra(LibraryActivity.EXTRA_URL))

        // With TalkBack on the bar can't hide, so the page must end above it.
        val container = activity.findViewById<View>(R.id.web_container)
        fun below() = (container.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
        val talkBack = shadowOf(activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager)
        ServiceLocator.prefs.autoHide = true
        main.pause().resume()
        assertEquals(0, below())
        talkBack.setTouchExplorationEnabled(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(activity.resources.getDimensionPixelSize(R.dimen.library_bar), below())
        talkBack.setTouchExplorationEnabled(false)
        ServiceLocator.prefs.autoHide = false

        main.pause().stop().destroy()
        assertNotEquals("a dead Activity must not leak", activity, host(shown))
    }
}
