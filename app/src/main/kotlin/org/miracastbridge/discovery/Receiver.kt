package org.miracastbridge.discovery

import android.net.wifi.p2p.WifiP2pDevice
import org.miracastbridge.core.mice.MiceMessage
import java.net.InetSocketAddress

sealed interface Receiver {
    val name: String

    /** Reached over the local network with Miracast over Infrastructure. */
    data class Lan(override val name: String, val address: InetSocketAddress) : Receiver

    /** Reached over Wi-Fi Direct. */
    data class WifiDirect(override val name: String, val device: WifiP2pDevice) : Receiver {
        override fun equals(other: Any?) = other is WifiDirect && other.device.deviceAddress == device.deviceAddress && other.name == name
        override fun hashCode() = device.deviceAddress.hashCode()
    }

    companion object {
        /** Accepts `host` or `host:port`, IPv4 or a name. Returns null if it is neither. */
        fun fromUserInput(text: String): Lan? {
            val match = Regex("([A-Za-z0-9._-]+)(?::(\\d{1,5}))?").matchEntire(text.trim()) ?: return null
            val port = match.groupValues[2].ifEmpty { "${MiceMessage.PORT}" }.toInt()
            if (port !in 1..65535) return null
            // Unresolved on purpose: name lookup must not happen on the main thread.
            return Lan(match.groupValues[1], InetSocketAddress.createUnresolved(match.groupValues[1], port))
        }
    }
}
