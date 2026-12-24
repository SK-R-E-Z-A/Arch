package com.arch.browser

import com.arch.browser.engine.ContentBlocker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/** Runs against the shipped assets/blocklist.bin. */
@RunWith(RobolectricTestRunner::class)
class ContentBlockerTest {

    private val blocker = ContentBlocker(RuntimeEnvironment.getApplication())

    @Test fun `blocks exact domains`() {
        for (h in listOf("doubleclick.net", "criteo.com", "ads.google.com")) assertTrue(h, blocker.isBlocked(h))
    }

    @Test fun `blocks subdomains, any case, trailing dot`() {
        assertTrue(blocker.isBlocked("securepubads.g.doubleclick.net"))
        assertTrue(blocker.isBlocked("Stats.G.DoubleClick.NET"))
        assertTrue(blocker.isBlocked("doubleclick.net."))
    }

    @Test fun `does not match lookalikes or parents`() {
        for (h in listOf("notdoubleclick.net", "doubleclick.net.example.com", "net", "example.com", "", null)) {
            assertFalse("$h", blocker.isBlocked(h))
        }
    }

    @Test fun `every source domain is blocked unless allowlisted, and no allowlisted host is`() {
        val tools = File("../tools")
        val allowed = domains(File(tools, "allowlist_domains.txt"))
        assertTrue(allowed.size > 20)
        for (h in allowed) assertFalse(h, blocker.isBlocked(h))

        val listed = listOf("blocklist_domains.txt", "lists/adaway.txt", "lists/stevenblack.txt")
            .flatMap { domains(File(tools, it)) }.toSet() - allowed
        assertTrue(listed.size > 10_000)
        val missed = listed.filterNot(blocker::isBlocked)
        assertTrue("blocklist.bin is stale, rerun BlockListGen: $missed", missed.isEmpty())
    }

    private fun domains(f: File): List<String> = f.readLines()
        .map { it.substringBefore('#').trim().substringAfterLast(' ').substringAfterLast('\t').lowercase() }
        .filter { '.' in it && it != "0.0.0.0" }
}
