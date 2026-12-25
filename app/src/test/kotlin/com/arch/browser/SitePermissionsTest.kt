package com.arch.browser

import android.Manifest
import android.content.DialogInterface.BUTTON_NEGATIVE
import android.content.DialogInterface.BUTTON_POSITIVE
import android.net.Uri
import android.os.Looper
import android.webkit.PermissionRequest
import androidx.appcompat.app.AlertDialog
import com.arch.browser.tab.PermissionAsk
import com.arch.browser.tab.PermissionAsk.Companion.CAMERA
import com.arch.browser.tab.PermissionAsk.Companion.MICROPHONE
import com.arch.browser.tab.TabModel
import com.arch.browser.util.ServiceLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
class SitePermissionsTest {

    private var active = 1L
    private val tab = TabModel(1, "https://news.example/", "")
    private val other = TabModel(2, "https://other.example/", "")
    private val private = TabModel(-2, "https://news.example/", "", isPrivate = true)
    private val replies = ArrayList<Pair<String, Boolean>>()
    private lateinit var permissions: SitePermissions

    @Before fun setUp() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        // ServiceLocator, and with it the answers, lives on between tests.
        listOf("a", "b", "c", "d", "embed", "bad", "known", "new").forEach { ServiceLocator.prefs.setPermission("$it.example", CAMERA, null) }
        val controller = Robolectric.buildActivity(SettingsActivity::class.java)
        permissions = SitePermissions(controller.get()) { active } // registers a launcher, so before onCreate
        controller.setup()
    }

    private fun ask(origin: String, what: String = CAMERA, from: TabModel = tab, source: Any = origin) =
        permissions.ask(PermissionAsk(from, Uri.parse(origin), listOf(what), source) { replies += origin to it })

    private fun showing() = (ShadowDialog.getLatestDialog() as? AlertDialog)?.takeIf { it.isShowing }

    private fun press(button: Int) {
        showing()!!.getButton(button).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun stored(site: String) = ServiceLocator.prefs.permission(site, CAMERA)

    @Test fun `only https origins have a site`() {
        assertEquals("a.example", PermissionAsk.site(Uri.parse("HTTPS://user@A.example:443/x")))
        assertEquals("a.example:8443", PermissionAsk.site(Uri.parse("https://a.example:8443")))
        assertNull(PermissionAsk.site(Uri.parse("http://a.example")))
        assertNull(PermissionAsk.site(Uri.parse("null")))
    }

    @Test fun `earlier answers decide, and unknown resources refuse everything`() {
        fun decide(wants: List<String>, vararg known: Pair<String, Boolean>) =
            PermissionAsk(tab, Uri.parse("https://a.example"), wants, "") {}.decide { mapOf(*known)[it] }
        val both = PermissionAsk.wants(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE, PermissionRequest.RESOURCE_AUDIO_CAPTURE))
        assertEquals(listOf(CAMERA, MICROPHONE), both)
        assertNull(decide(both, CAMERA to true))
        assertEquals(false, decide(both, CAMERA to true, MICROPHONE to false))
        assertEquals(true, decide(both, CAMERA to true, MICROPHONE to true))
        val drm = arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE, PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)
        assertEquals(false, decide(PermissionAsk.wants(drm), CAMERA to true))
    }

    @Test fun `an answer is remembered for the asking site, not the page`() {
        ask("https://embed.example")
        press(BUTTON_POSITIVE)
        ask("https://embed.example")
        assertNull(showing())
        ask("https://bad.example")
        press(BUTTON_NEGATIVE)
        ask("https://bad.example")
        assertNull(showing())
        ask("http://plain.example")
        assertEquals(listOf(true, true, false, false, false), replies.map { it.second })
        assertEquals(listOf(true, false, null), listOf("embed.example", "bad.example", "news.example").map(::stored))
    }

    @Test fun `dismissing refuses without remembering`() {
        ask("https://a.example")
        showing()!!.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("https://a.example" to false), replies)
        assertNull(stored("a.example"))
    }

    @Test fun `private tabs neither store answers nor use a stored permission`() {
        active = private.id
        ServiceLocator.prefs.setPermission("known.example", CAMERA, true)
        ask("https://known.example", from = private)
        press(BUTTON_NEGATIVE)
        ask("https://new.example", from = private)
        press(BUTTON_POSITIVE)
        ask("https://new.example", from = private)
        assertEquals(listOf(false, true, true), replies.map { it.second })
        assertEquals(true, stored("known.example"))
        assertNull(stored("new.example"))
    }

    @Test fun `one question at a time, and other tabs wait for their turn`() {
        ask("https://a.example")
        ask("https://b.example")
        ask("https://c.example", from = other)
        press(BUTTON_POSITIVE)
        press(BUTTON_POSITIVE)
        assertNull(showing())
        assertEquals(listOf("https://a.example" to true, "https://b.example" to true), replies)
        active = other.id
        permissions.tabChanged()
        active = tab.id
        permissions.tabChanged() // left again without answering
        assertNull(showing())
        active = other.id
        permissions.tabChanged()
        press(BUTTON_POSITIVE)
        assertEquals("https://c.example" to true, replies.last())
        assertEquals(3, replies.size)
    }

    @Test fun `withdrawn questions and a closing tab are answered once`() {
        ask("https://a.example")
        ask("https://b.example")
        ask("https://c.example")
        permissions.withdraw(tab, "https://a.example")
        assertEquals(listOf("https://a.example" to false), replies)
        permissions.withdraw(tab, null)
        assertNull(showing())
        ask("https://d.example")
        permissions.denyAll()
        permissions.denyAll()
        assertNull(showing())
        assertEquals(listOf("a", "b", "c", "d").map { "https://$it.example" to false }, replies.sortedBy { it.first })
    }
}
