package com.arch.browser

import com.arch.browser.util.LocalNet.isLocal
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetTest {

    @Test fun `this phone and its network are local`() = listOf(
        "localhost", "LOCALHOST", "127.0.0.1", "10.0.0.1", "10.255.255.255", "172.16.0.1", "172.31.255.255", "192.168.1.5",
        "169.254.1.1", "100.64.0.1", "100.127.255.255", "[::1]", "::1", "fd00::1", "fe80::1", "nas.local",
    ).forEach { assertTrue(it, isLocal(it)) }

    @Test fun `everything else is not`() = listOf(
        "8.8.8.8", "172.15.0.1", "172.32.0.1", "100.63.0.1", "100.128.0.1", "192.169.1.1", "192.168.1.5.evil.com",
        "localhost.evil.com", "evillocalhost", "0x7f.1", "2130706433", "nas", "2001:db8::1", "example.com", "",
    ).forEach { assertFalse(it, isLocal(it)) }
}
