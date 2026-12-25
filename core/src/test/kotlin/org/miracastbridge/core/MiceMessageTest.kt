package org.miracastbridge.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.miracastbridge.core.mice.MiceClient
import org.miracastbridge.core.mice.MiceMessage
import java.io.EOFException
import java.net.ConnectException

class MiceMessageTest {
    private val id = hex("91F4ABE9EFF5464AAEE269722AED11B5")

    /** The example packet printed in [MS-MICE] §4.2. */
    private val specExample = hex(
        "003D 01 01 00 001E 440075006D006D00790031002D004B006100620079006C0061006B006500 02 0002 1C44 03 0010 91F4ABE9EFF5464AAEE269722AED11B5",
    )

    @Test fun sourceReadyMatchesTheSpecificationExample() =
        assertEquals(specExample.toHex(), MiceMessage.sourceReady("Dummy1-Kabylake", 7236, id).toBytes().toHex())

    /** [MS-MICE] §4.3. */
    @Test fun stopProjectionMatchesTheSpecificationExample() = assertEquals(
        hex("0038 01 02 00 001E 440075006D006D00790031002D004B006100620079006C0061006B006500 03 0010 91F4ABE9EFF5464AAEE269722AED11B5").toHex(),
        MiceMessage.stopProjection("Dummy1-Kabylake", id).toBytes().toHex(),
    )

    @Test fun readsBackToBackMessages() {
        val input = (specExample + MiceMessage.stopProjection("x", id).toBytes()).inputStream()
        val first = MiceMessage.read(input)!!
        assertEquals(MiceMessage.SOURCE_READY, first.command)
        assertArrayEquals(hex("1C44"), first.tlvs[MiceMessage.TLV_RTSP_PORT])
        assertEquals(MiceMessage.STOP_PROJECTION, MiceMessage.read(input)!!.command)
        assertNull(MiceMessage.read(input))
    }

    @Test fun rejectsTruncatedInput() {
        assertThrows(EOFException::class.java) { MiceMessage.read(specExample.copyOf(30).inputStream()) }
        assertThrows(EOFException::class.java) { MiceMessage.read(hex("0008 0101 00 00FF 41").inputStream()) }
    }

    @Test fun longNamesAreCutWithoutSplittingACharacter() {
        val name = "a".repeat(31) + "\uD83D\uDCF1"
        val sent = MiceMessage.sourceReady(name, 7236, id).tlvs.getValue(MiceMessage.TLV_FRIENDLY_NAME)
        assertEquals("a".repeat(31), String(sent, Charsets.UTF_16LE))
    }

    @Test fun retriesOnlyWhileRefused() {
        var attempts = 0
        val result = MiceClient.retryWhileRefused(sleep = {}) { if (++attempts < 3) throw ConnectException() else "ok" }
        assertEquals("ok", result)
        assertEquals(3, attempts)
        attempts = 0
        assertThrows(ConnectException::class.java) { MiceClient.retryWhileRefused(sleep = {}) { attempts++; throw ConnectException() } }
        assertEquals(5, attempts)
    }
}
