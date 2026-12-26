package com.arch.browser

import com.arch.browser.ui.unprefilled
import org.junit.Assert.assertEquals
import org.junit.Test

class DialogsTest {
    @Test
    fun `an address typed after the prefilled scheme keeps only its own`() {
        assertEquals("http://a.example/dav", unprefilled("https://http://a.example/dav"))
        assertEquals("https://a.example", unprefilled(" https://https://a.example "))
        assertEquals("https://a.example", unprefilled("https://a.example"))
        assertEquals("https://", unprefilled("https://"))
    }
}
