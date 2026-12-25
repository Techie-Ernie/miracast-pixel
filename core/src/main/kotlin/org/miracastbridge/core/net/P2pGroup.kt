package org.miracastbridge.core.net

import java.net.InetAddress

/** The Wi-Fi Direct group that the phone shares with the chosen receiver. */
class P2pGroup(
    /** The phone's own address in the group. */
    val localAddress: InetAddress,
    private val prefixLength: Int,
    /** The receiver's address in the group, or null if Android does not say. May block for a moment. */
    private val receiverAddress: () -> InetAddress?,
) {
    /** Some other address in the group, for looking up the route to it. */
    val neighbour: InetAddress = InetAddress.getByAddress(localAddress.address.also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })

    /**
     * Whether [peer] is the receiver. That a connection arrived on the group's address proves nothing: Linux also accepts it from
     * other apps on this phone and from devices on other networks.
     */
    fun isReceiver(peer: InetAddress): Boolean {
        if (peer == localAddress) return false
        return receiverAddress()?.let { it == peer } ?: isInside(peer)
    }

    private fun isInside(peer: InetAddress): Boolean {
        val a = localAddress.address
        val b = peer.address
        return a.size == b.size && (0 until prefixLength).all { a[it / 8].toInt() xor b[it / 8].toInt() and (0x80 shr it % 8) == 0 }
    }
}
