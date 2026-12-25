package org.miracastbridge.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.miracastbridge.core.wfd.AudioCodecs
import org.miracastbridge.core.wfd.AudioSelection
import org.miracastbridge.core.wfd.ClientRtpPorts
import org.miracastbridge.core.wfd.H264Level
import org.miracastbridge.core.wfd.ResolutionTable
import org.miracastbridge.core.wfd.VideoFormats
import org.miracastbridge.core.wfd.VideoModes
import org.miracastbridge.core.wfd.VideoPreference

class VideoFormatsTest {
    // Captured from a Samsung TV (Intel WDS datadumps/rtsp-capture-win8.txt).
    private val samsung = "40 00 02 04 0001DEFF 053C7FFF 00000FFF 00 0000 0000 11 none none, " +
        "01 04 0001DEFF 053C7FFF 00000FFF 00 0000 0000 11 none none"

    // Reported from an LG OLED65GX6LA. The native byte says 1080p60, the bitmap does not contain it.
    private val lg = "40 00 01 10 000194FF 155575DF 00000555 00 0000 0000 1F none none, " +
        "02 10 000194FF 155575DF 00000555 00 0000 0000 1F none none"

    private val full60 = VideoPreference(1920, 1080, 60)

    private fun best(sink: String, preference: VideoPreference) =
        VideoFormats.rank(VideoFormats.parse(sink), preference).first()

    @Test fun parsesBothTuples() {
        val parsed = VideoFormats.parse(samsung)
        assertEquals(listOf(2, 1), parsed.map { it.profileMask })
        assertEquals(listOf(0x0001DEFFL, 0x0001DEFFL), parsed.map { it.cea })
        assertEquals(0x053C7FFFL, parsed[1].vesa)
        assertEquals(0xFFFL, parsed[1].hh)
    }

    @Test fun parsesSinksThatRepeatTheNativePrefix() {
        val parsed = VideoFormats.parse("00 00 01 01 00000001 00000000 00000000 00 0000 0000 00 none none, 00 00 02 10 00000080 00000000 00000000 00 0000 0000 00 none none")
        assertEquals(listOf(1, 2), parsed.map { it.profileMask })
        assertEquals(0x80L, parsed[1].cea)
    }

    @Test fun samsungLevel40CapsAt1080p30EvenWhen60IsWanted() {
        val choice = best(samsung, full60)
        assertEquals("1920x1080p30", choice.mode.toString())
        assertEquals("00 00 01 04 00000080 00000000 00000000 00 0000 0000 00 none none", choice.toParameterValue())
    }

    @Test fun lgIgnoresTheNativeByte() = assertEquals("1920x1080p30", best(lg, full60).mode.toString())

    @Test fun level42Allows1080p60() {
        val choice = best("00 00 01 10 000001FF 00000000 00000000 00 0000 0000 00 none none", full60)
        assertEquals("1920x1080p60", choice.mode.toString())
        assertEquals("00 00 01 10 00000100 00000000 00000000 00 0000 0000 00 none none", choice.toParameterValue())
    }

    @Test fun keepsTheSizeWhenASinkListsItOnlyAt60Fps() {
        assertEquals("1920x1080p60", best("00 00 01 10 00000143 00000000 00000000 00 0000 0000 00 none none", VideoPreference()).mode.toString())
        assertEquals("1280x720p60", best("00 00 01 10 000001C3 00000000 00000000 00 0000 0000 00 none none", VideoPreference(1280, 720, 30)).mode.toString())
    }

    @Test fun highProfileOnlySinkGetsHighProfileInM4() =
        assertEquals("00 00 02 04 00000080 00000000 00000000 00 0000 0000 00 none none",
            best("00 00 02 10 0001FEFF 3FFFFFFF 00000FFF 00 0000 0000 11 none none", VideoPreference()).toParameterValue())

    @Test fun profileThreeMeansEither() =
        assertEquals("01", best("00 00 03 10 0001FFFF 1FFFFFFF 00000FFF 00 0000 0000 10 none none", full60).toParameterValue().split(' ')[2])

    @Test fun respectsPreference() =
        assertEquals("1280x720p30", best(samsung, VideoPreference(1280, 720, 30)).mode.toString())

    @Test fun alwaysOffersTheMandatoryFormatLast() {
        listOf("none", "", "garbage", samsung).forEach { sink ->
            assertEquals("640x480p60", VideoFormats.rank(VideoFormats.parse(sink), VideoPreference()).last().mode.toString())
        }
    }

    @Test fun neverSelectsInterlaced() {
        val interlacedOnly = "00 00 01 10 00004210 00000000 00000000 00 0000 0000 00 none none"
        assertEquals("640x480p60", best(interlacedOnly, full60).mode.toString())
    }

    /** WFD v2.1 Table 10. */
    @Test fun minimumLevelsMatchTheSpecification() {
        fun level(w: Int, h: Int, fps: Int) =
            H264Level.minimumFor(VideoModes.CEA.first { it.width == w && it.height == h && it.fps == fps && !it.interlaced })
        assertEquals(H264Level.L3_1, level(640, 480, 60))
        assertEquals(H264Level.L3_1, level(1280, 720, 30))
        assertEquals(H264Level.L3_2, level(1280, 720, 60))
        assertEquals(H264Level.L4_0, level(1920, 1080, 30))
        assertEquals(H264Level.L4_2, level(1920, 1080, 60))
    }

    @Test fun vesaTableMatchesTheSpecification() {
        fun mode(bit: Int) = VideoModes.VESA.firstOrNull { it.bit == bit }?.toString()
        assertEquals("800x600p30", mode(0))
        assertEquals("1366x768p30", mode(12)) // Seen on air in the Samsung capture.
        assertEquals("1680x1024p60", mode(25)) // GNOME Network Displays has this one wrong.
        assertEquals("1920x1200p30", mode(28))
        assertNull(mode(29))
        assertTrue(VideoModes.HH.any { it.bit == 11 && it.toString() == "848x480p60" && it.table == ResolutionTable.HH })
    }

    @Test fun audioSelection() {
        fun select(value: String, wanted: Boolean = true) = AudioCodecs.select(AudioCodecs.parse(value), wanted)
        assertEquals(AudioSelection.AAC, select("LPCM 00000003 00, AAC 00000001 00"))
        assertEquals(AudioSelection.AAC, select("AAC 0000000F 00, AC3 00000007 00"))
        assertEquals(AudioSelection.LPCM, select("LPCM 00000002 00"))
        assertEquals(AudioSelection.NONE, select("LPCM 00000001 00"))
        assertEquals(AudioSelection.NONE, select("none"))
        assertEquals(AudioSelection.NONE, select("AAC 00000001 00", wanted = false))
    }

    @Test fun rtpPorts() {
        assertEquals(ClientRtpPorts("RTP/AVP/UDP;unicast", 1028, 0), ClientRtpPorts.parse("RTP/AVP/UDP;unicast 1028 0 mode=play"))
        assertNull(ClientRtpPorts.parse("none"))
        assertNull(ClientRtpPorts.parse("RTP/AVP/UDP;unicast 0 0 mode=play"))
        assertEquals(false, ClientRtpPorts.parse("RTP/AVP/TCP;unicast 1028 0 mode=play")!!.isUdp)
    }
}
