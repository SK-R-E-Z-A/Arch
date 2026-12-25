package com.arch.browser

import com.arch.browser.engine.LoginForms
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LoginFormsTest {

    @Test fun `a password can't break out of the script`() {
        val evil = "\"');alert(1)//\\\n</script>"
        val js = LoginForms.fill("a.example:8443", "me\"", evil)
        val args = js.substring(js.lastIndexOf("})(") + 3, js.length - 1)
        val read = JSONArray("[$args]")
        assertEquals(listOf("a.example:8443", "me\"", evil), (0..2).map { read.getString(it) })
        assertTrue("no raw line break inside a string", '\n' !in args)
    }

    @Test fun `the page is checked first, in strict mode`() {
        val check = "'use strict';if(location.protocol!=='https:'||location.host!==host||window!==window.top)return 'moved';"
        assertTrue(LoginForms.fill("a.example", "", "p").startsWith("(function(host,name,secret){$check"))
        assertTrue(LoginForms.read("a.example").startsWith("(function(host){$check"))
    }
}
