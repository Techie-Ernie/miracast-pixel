package org.miracastbridge.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.miracastbridge.core.net.P2pGroup
import java.net.InetAddress

class P2pGroupTest {
    private val phone = ip("192.168.49.205")
    private val tv = ip("192.168.49.1")

    @Test fun onlyTheReceiverPassesWhenItsAddressIsKnown() {
        val group = P2pGroup(phone, 24) { tv }
        assertTrue(group.isReceiver(tv))
        assertFalse("another member of the group", group.isReceiver(ip("192.168.49.77")))
        assertFalse("another app on this phone", group.isReceiver(phone))
        assertFalse("a device on the normal Wi-Fi", group.isReceiver(ip("192.168.1.66")))
    }

    @Test fun onlyTheGroupPassesWhenTheAddressIsUnknown() {
        val group = P2pGroup(phone, 24) { null }
        assertTrue(group.isReceiver(tv))
        assertFalse(group.isReceiver(phone))
        assertFalse(group.isReceiver(ip("192.168.48.1")))
        assertFalse(group.isReceiver(ip("127.0.0.1")))
        assertFalse(group.isReceiver(ip("fe80::1")))
    }

    @Test fun neighbourIsInTheGroup() = assertTrue(P2pGroup(phone, 24) { null }.run { isReceiver(neighbour) })

    private fun ip(text: String) = InetAddress.getByName(text)
}
