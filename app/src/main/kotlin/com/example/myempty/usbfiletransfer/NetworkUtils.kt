package com.example.myempty.usbfiletransfer

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

object NetworkUtils {

    private val usbPrefixes = listOf("rndis", "ncm", "usb", "eth")

    fun getUsbTetherIp(): String? {
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: return null
        for (intf in interfaces) {
            if (!intf.isUp || intf.isLoopback) continue
            val name = intf.name.lowercase()
            if (usbPrefixes.any { name.startsWith(it) }) {
                val ipv4 = intf.inetAddresses.toList()
                    .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
                if (ipv4 != null) return ipv4.hostAddress
            }
        }
        return null
    }

    fun getUsbBroadcastAddress(): InetAddress? {
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: return null
        for (intf in interfaces) {
            if (!intf.isUp || intf.isLoopback) continue
            val name = intf.name.lowercase()
            if (usbPrefixes.any { name.startsWith(it) }) {
                val broadcast = intf.interfaceAddresses
                    .firstOrNull { it.address is Inet4Address && it.broadcast != null }
                    ?.broadcast
                if (broadcast != null) return broadcast
            }
        }
        return null
    }
}
