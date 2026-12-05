package uk.garbledmess.subtitleoverlay

import java.net.Inet4Address
import java.net.NetworkInterface

object NetUtils {
    /** Best-guess LAN IPv4 address (Wi-Fi or Ethernet), or null. */
    fun lanAddress(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress
    } catch (_: Exception) {
        null
    }

    fun controlUrl(): String = "http://${lanAddress() ?: "<stick-ip>"}:$HTTP_PORT"
}
