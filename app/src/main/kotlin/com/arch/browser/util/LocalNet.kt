package com.arch.browser.util

import java.net.InetAddress

/** Addresses that only exist on this phone or its own network. */
object LocalNet {

    private val IPV4 = Regex("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})")

    /**
     * Is [host] certain to be on this phone or network, judged by its spelling alone? Unusual ways to write
     * an address (0x7f.1) and names without a dot give false: they may as well be public.
     */
    fun isLocal(host: String): Boolean {
        val h = host.lowercase().trimEnd('.').removeSurrounding("[", "]").substringBefore('%')
        if (h == "localhost" || LOCAL_ENDINGS.any(h::endsWith)) return true
        // The colon makes sure this is an address: getByName must never look a name up here.
        if (':' in h) return runCatching { isLocal(InetAddress.getByName(h)) }.getOrDefault(false)
        val n = IPV4.matchEntire(h)?.groupValues?.drop(1)?.map { it.toInt() } ?: return false
        if (n.any { it > 255 }) return false
        return isLocal(InetAddress.getByAddress(ByteArray(4) { n[it].toByte() }))
    }

    fun isLocal(a: InetAddress): Boolean {
        val b = a.address
        fun at(i: Int) = b[i].toInt() and 0xff
        return a.isLoopbackAddress || a.isAnyLocalAddress || a.isLinkLocalAddress || a.isSiteLocalAddress ||
            (b.size == 4 && at(0) == 100 && at(1) in 64..127) || // 100.64/10: provider NAT, Tailscale
            (b.size == 16 && at(0) and 0xfe == 0xfc)             // fc00::/7
    }

    private val LOCAL_ENDINGS = listOf(".localhost", ".local", ".lan", ".home.arpa")
}
