package org.miracastbridge.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.miracastbridge.core.h264.AnnexB
import org.miracastbridge.core.rtp.RtpPacketizer
import org.miracastbridge.core.ts.Adts
import org.miracastbridge.core.ts.LpcmPacker
import org.miracastbridge.core.ts.TsMuxer
import org.miracastbridge.core.wfd.AudioSelection
import java.io.ByteArrayOutputStream
import kotlin.random.Random

class TsMuxerTest {
    private val cbp31 = hex("42C01F")
    private fun packets(ts: ByteArray) = ts.toList().chunked(188).map { it.toByteArray() }
    private fun pid(p: ByteArray) = (p[1].toInt() and 0x1F shl 8) or (p[2].toInt() and 0xFF)

    /** Reference bytes were derived from AOSP's TSPacketizer by a separate script during research. */
    @Test fun programTablesMatchTheReference() {
        val aac = packets(TsMuxer(AudioSelection.AAC, cbp31).idle(0))
        assertEquals(hex("47400010 00 00B00D0000C300000001E100 2DF65295 FF").toHex(), aac[0].copyOf(22).toHex())
        assertEquals(
            hex("47410010 00 02B0210001C30000F000F000 1BF011F00A 280442C01F3F 2A027E1F 0FF100F000 4098D5A0 FF").toHex(),
            aac[1].copyOf(42).toHex(),
        )
        val lpcm = packets(TsMuxer(AudioSelection.LPCM, cbp31).idle(0))
        assertEquals(
            hex("47410010 00 02B0250001C30000F000F000 1BF011F00A 280442C01F3F 2A027E1F 83F100F004 8302462F 914C0F26 FF").toHex(),
            lpcm[1].copyOf(46).toHex(),
        )
    }

    @Test fun pcrRoundTrips() {
        // Includes a clock past the 33-bit wrap, which a phone reaches after 26.5 hours of uptime.
        for (clockUs in listOf(0L, 1L, 1_234_567L, 95_443_717_688L, 200_000_000_123L)) {
            val p = packets(TsMuxer(AudioSelection.NONE, cbp31).idle(clockUs)).last()
            assertEquals(TsMuxer.PID_PCR, pid(p))
            assertEquals(hex("47500020 B710").toHex(), p.copyOf(6).toHex())
            val b = p.copyOfRange(6, 12).map { it.toLong() and 0xFF }
            val base = (b[0] shl 25) or (b[1] shl 17) or (b[2] shl 9) or (b[3] shl 1) or (b[4] shr 7)
            val ext = (b[4] and 1 shl 8) or b[5]
            assertEquals(clockUs * 27 % (300L * (1L shl 33)), base * 300 + ext)
        }
    }

    @Test fun psiRepeatsAtTheInterval() {
        val mux = TsMuxer(AudioSelection.AAC, cbp31)
        assertEquals(3, packets(mux.idle(1_000_000)).size)
        assertEquals(0, mux.idle(1_000_000 + TsMuxer.PSI_INTERVAL_US - 1).size)
        assertEquals(3, packets(mux.idle(1_000_000 + TsMuxer.PSI_INTERVAL_US)).size)
    }

    /** Reassembles PES for every payload size around the packet boundaries and checks nothing is lost. */
    @Test fun videoPayloadSurvivesPacketisation() {
        val mux = TsMuxer(AudioSelection.NONE, cbp31)
        var lastCounter = -1
        for (size in (1..400) + listOf(65_520, 65_521, 65_522, 65_536, 200_000)) {
            val payload = Random(size).nextBytes(size)
            val video = packets(mux.video(payload, ptsUs = 1_000_000, clockUs = 0)).filter { pid(it) == TsMuxer.PID_VIDEO }
            val pes = ByteArrayOutputStream()
            video.forEachIndexed { i, p ->
                assertEquals(0x47.toByte(), p[0])
                assertEquals(i == 0, p[1].toInt() and 0x40 != 0)
                val counter = p[3].toInt() and 0xF
                if (lastCounter >= 0) assertEquals((lastCounter + 1) and 0xF, counter)
                lastCounter = counter
                val adaptation = if (p[3].toInt() and 0x20 != 0) 1 + (p[4].toInt() and 0xFF) else 0
                pes.write(p, 4 + adaptation, 184 - adaptation)
            }
            val bytes = pes.toByteArray()
            val expectedLength = if (size + 8 > 0xFFFF) 0 else size + 8
            assertEquals(expectedLength, (bytes[4].toInt() and 0xFF shl 8) or (bytes[5].toInt() and 0xFF))
            // PTS 1 s = 90000 = 0x15F90
            assertEquals(hex("000001E0").toHex() + " | " + hex("848005 210005BF21").toHex(),
                bytes.copyOf(4).toHex() + " | " + bytes.copyOfRange(6, 14).toHex())
            assertArrayEquals("size $size", payload, bytes.copyOfRange(14, bytes.size))
        }
    }

    /** WFD v2.1 Table 106: 1920 bytes of PCM per PES, PES_packet_length 0x078E, header length 7. */
    @Test fun lpcmPesMatchesTheSpecification() {
        val blocks = mutableListOf<Pair<ByteArray, Long>>()
        val pcm = ByteArray(1920) { it.toByte() }
        LpcmPacker().push(pcm, pcm.size, 5_000) { b, t -> blocks += b to t }
        val (block, time) = blocks.single()
        assertEquals(5_000, time)
        assertEquals("A0 06 00 11 01 00 03 02", block.copyOf(8).toHex())
        val ts = TsMuxer(AudioSelection.LPCM, cbp31).also { it.idle(0) }.audio(block, 0, 1)
        assertEquals(TsMuxer.PID_AUDIO, pid(ts))
        assertEquals(hex("000001BD 078E 808007 2100010001 FFFF A0060011").toHex(), ts.copyOfRange(4, 24).toHex())
    }

    /** WFD v2.1 Table 109: like LPCM, two stuffing bytes after the timestamp. */
    @Test fun aacPesMatchesTheSpecification() {
        val frame = Adts.frame(ByteArray(100) { 0x55 })
        val ts = TsMuxer(AudioSelection.AAC, cbp31).also { it.idle(0) }.audio(frame, 0, 1)
        assertEquals(TsMuxer.PID_AUDIO, pid(ts))
        // 9 + 7 + 107 bytes of PES, so the adaptation field fills the first 61 bytes of the payload.
        assertEquals(hex("000001C0 0075 808007 2100010001 FFFF FFF94C80").toHex(), ts.copyOfRange(65, 85).toHex())
        assertArrayEquals(frame, ts.copyOfRange(81, 188))
    }

    @Test fun lpcmPackerKeepsTimeAcrossUnevenReads() {
        val times = mutableListOf<Long>()
        val packer = LpcmPacker()
        // 1000 bytes is 5208 us of audio.
        var t = 0L
        repeat(10) { packer.push(ByteArray(1000), 1000, t) { _, at -> times += at }; t += 1000 * 10_000L / 1920 }
        assertEquals(5, times.size)
        times.forEachIndexed { i, at -> assertTrue("block $i at $at", kotlin.math.abs(at - i * 10_000L) <= 20) }
    }

    @Test fun adtsHeader() = assertEquals(
        // Sync, MPEG-2, no CRC; LC, 48 kHz, stereo; length 107.
        hex("FFF94C800D7FFC").toHex(), Adts.frame(ByteArray(100)).copyOf(7).toHex(),
    )

    @Test fun accessUnitsGetDelimiterAndParameterSets() {
        val config = hex("00000001 6742801F AA 00000001 68CE")
        val idr = hex("00000001 65 88 84")
        // Plain Baseline (constraint flags 80) becomes Constrained Baseline (C0).
        assertEquals(hex("00000001 09F0 00000001 67 42 C0 1F AA 00000001 68CE 00000001 658884").toHex(),
            AnnexB.prepareAccessUnit(idr, config).toHex())
        // Already complete: only the delimiter is added.
        assertEquals(hex("00000001 09F0 00000001 6742C01FAA 00000001 68CE 00000001 658884").toHex(),
            AnnexB.prepareAccessUnit(config + idr, config).toHex())
        // Non-IDR frames are left alone, and an existing delimiter is not doubled.
        assertEquals(hex("00000001 09F0 00000001 419A").toHex(), AnnexB.prepareAccessUnit(hex("00000001 0930 00000001 419A"), config).toHex())
        assertEquals("42 C0 1F", AnnexB.profileBytes(AnnexB.prepareAccessUnit(idr, config))!!.toHex())
    }

    @Test fun highProfileIsNotTouched() =
        assertEquals("64 00 28", AnnexB.profileBytes(AnnexB.prepareAccessUnit(hex("00000001 65"), hex("00000001 67640028AA")))!!.toHex())

    @Test fun rtpFraming() {
        val rtp = RtpPacketizer(ssrc = 0x01020304, sequence = 0xFFFF)
        val out = rtp.packetize(ByteArray(188 * 9), clockUs = 1_000_000)
        assertEquals(listOf(1328, 12 + 376), out.map { it.size })
        assertEquals(hex("8021FFFF 00015F90 01020304").toHex(), out[0].copyOf(12).toHex())
        assertEquals(hex("80210000 00015F90 01020304").toHex(), out[1].copyOf(12).toHex())
    }
}
