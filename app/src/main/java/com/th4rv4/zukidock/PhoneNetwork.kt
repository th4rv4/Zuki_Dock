package com.th4rv4.zukidock

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Finds the phone on the Wi-Fi this device has joined. When that Wi-Fi is the phone's hotspot,
 * the phone is the network's gateway.
 */
object PhoneNetwork {

    /** The IPv4 gateway of the Wi-Fi network, or null when this device is not on Wi-Fi. */
    fun findPhone(context: Context): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        for (net in cm.allNetworksCompat()) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            val routes = cm.getLinkProperties(net)?.routes ?: continue
            val gateway = routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
                ?.gateway?.hostAddress
            if (gateway != null && gateway != "0.0.0.0") return gateway
        }
        return null
    }

    /**
     * The Wi-Fi network that actually reaches [ip]. A leftover Wi-Fi Direct group also counts as
     * Wi-Fi, so pick the network whose routes cover the phone, not just the first Wi-Fi one.
     */
    fun networkFor(context: Context, ip: String): Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val target = try { InetAddress.getByName(ip) } catch (_: Exception) { return null }
        var fallback: Network? = null
        for (net in cm.allNetworksCompat()) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            val routes = cm.getLinkProperties(net)?.routes ?: continue
            if (routes.any { !it.isDefaultRoute && it.matches(target) }) return net
            if (fallback == null && routes.any { it.isDefaultRoute && it.gateway == target }) fallback = net
        }
        return fallback
    }

    @Suppress("DEPRECATION")
    private fun ConnectivityManager.allNetworksCompat(): Array<Network> = allNetworks
}
