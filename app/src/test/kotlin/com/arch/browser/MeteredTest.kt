package com.arch.browser

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.arch.browser.util.Metered
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
class MeteredTest {

    @Test fun `reports a change of network once`() {
        val app = RuntimeEnvironment.getApplication()
        var changes = 0
        val metered = Metered(app) { changes++ }
        val callback = shadowOf(app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).networkCallbacks.single()
        fun network(isMetered: Boolean) = callback.onCapabilitiesChanged(
            ShadowNetwork.newInstance(1),
            ShadowNetworkCapabilities.newInstance().also {
                val free = NetworkCapabilities.NET_CAPABILITY_NOT_METERED
                if (isMetered) shadowOf(it).removeCapability(free) else shadowOf(it).addCapability(free)
            },
        )
        network(metered.now)
        assertEquals(0, changes)
        val before = metered.now
        network(!before)
        network(!before)
        assertEquals(1, changes)
        assertTrue(metered.now != before)
    }
}
