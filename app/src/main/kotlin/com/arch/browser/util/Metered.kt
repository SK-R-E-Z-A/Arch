package com.arch.browser.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper

/** Whether the network in use costs money (mobile data, most hotspots). Watches it until the process ends. Main thread. */
class Metered(context: Context, private val onChange: () -> Unit) {

    private val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    var now: Boolean = manager.isActiveNetworkMetered
        private set

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val metered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            if (metered == now) return
            now = metered
            onChange()
        }
    }

    init {
        // Some Android 11 phones throw a SecurityException here; then the first reading stands.
        runCatching { manager.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper())) }
    }
}
