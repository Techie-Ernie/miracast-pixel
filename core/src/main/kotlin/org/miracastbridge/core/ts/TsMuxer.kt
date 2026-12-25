package org.miracastbridge.core.ts

import org.miracastbridge.core.wfd.AudioSelection
import java.io.ByteArrayOutputStream

/**
 * MPEG-2 transport stream multiplexer with the fixed layout Miracast prescribes (WFD v2.1 Appendices B, D).
 *
 * Differences from the sender Google removed from AOSP, both deliberate: all six PCR bytes are written
 * (AOSP dropped one, skewing its clock by up to 5.7 ms), and access unit delimiters are expected.
 *
 * Not thread-safe. Every method returns whole 188-byte packets.
 */
class TsMuxer(
    private val audio: AudioSelection,
    /** `profile_idc, constraint flags, level_idc` for the AVC descriptor. */
    private var avcProfile: ByteArray,
) {
    private val continuity = HashMap<Int, Int>()
    private var lastPsiUs = Long.MIN_VALUE

    /**
     * One H.264 access unit in one PES packet.
     *
     * @param clockUs the source's clock now, which becomes the PCR.
     * @param ptsUs when the sink should show the frame, on the same clock and later than [clockUs].
     */
    fun video(accessUnit: ByteArray, ptsUs: Long, clockUs: Long, avcProfile: ByteArray? = null): ByteArray {
        val out = ByteArrayOutputStream(accessUnit.size + accessUnit.size / 40 + 6 * PACKET)
        if (avcProfile != null) this.avcProfile = avcProfile
        writePsiIfDue(out, clockUs, force = avcProfile != null)
        // Length 0 means "unbounded", which is only legal for video.
        writePes(out, PID_VIDEO, STREAM_ID_VIDEO, accessUnit, ptsUs, aligned = true, unbounded = true)
        return out.toByteArray()
    }

    /** One audio PES. [payload] is an ADTS frame for AAC or the output of [LpcmPacker] for LPCM. */
    fun audio(payload: ByteArray, ptsUs: Long, clockUs: Long): ByteArray {
        check(audio != AudioSelection.NONE) { "no audio was negotiated" }
        val out = ByteArrayOutputStream(payload.size + 5 * PACKET)
        writePsiIfDue(out, clockUs, force = false)
        val streamId = if (audio == AudioSelection.AAC) STREAM_ID_AAC else STREAM_ID_PRIVATE_1
        // WFD v2.1 Tables 106 and 109 give audio two header stuffing bytes.
        writePes(out, PID_AUDIO, streamId, payload, ptsUs, aligned = false, unbounded = false, headerStuffing = 2)
        return out.toByteArray()
    }

    /** PAT, PMT and PCR if [PSI_INTERVAL_US] has passed since the last set, otherwise nothing. */
    fun idle(clockUs: Long): ByteArray =
        ByteArrayOutputStream(3 * PACKET).also { writePsiIfDue(it, clockUs, force = false) }.toByteArray()

    private fun writePsiIfDue(out: ByteArrayOutputStream, clockUs: Long, force: Boolean) {
        if (!force && lastPsiUs != Long.MIN_VALUE && clockUs - lastPsiUs < PSI_INTERVAL_US) return
        lastPsiUs = clockUs
        writeSection(out, PID_PAT, PAT)
        writeSection(out, PID_PMT, pmt())
        writePcr(out, clockUs)
    }

    private fun pmt(): ByteArray {
        val streams = ByteArrayOutputStream()
        val avcDescriptors = byteArrayOf(0x28, 4) + avcProfile + byteArrayOf(0x3F, 0x2A, 2, 0x7E, 0x1F)
        streams.write(streamInfo(STREAM_TYPE_H264, PID_VIDEO, avcDescriptors))
        when (audio) {
            AudioSelection.AAC -> streams.write(streamInfo(STREAM_TYPE_AAC_ADTS, PID_AUDIO, ByteArray(0)))
            AudioSelection.LPCM -> streams.write(
                // 48 kHz, 16-bit, stereo.
                streamInfo(STREAM_TYPE_LPCM, PID_AUDIO, byteArrayOf(0x83.toByte(), 2, 0x46, 0x2F)),
            )
            AudioSelection.NONE -> Unit
        }
        val body = byteArrayOf(
            0, 1, 0xC3.toByte(), 0, 0, // program_number 1, version 1, current, section 0 of 0
            (0xE0 or (PID_PCR shr 8)).toByte(), PID_PCR.toByte(),
            0xF0.toByte(), 0, // no program descriptors
        ) + streams.toByteArray()
        return section(tableId = 2, body)
    }

    private fun writeSection(out: ByteArrayOutputStream, pid: Int, section: ByteArray) {
        val packet = ByteArray(PACKET) { 0xFF.toByte() }
        header(packet, pid, unitStart = true, adaptation = false, payload = true)
        packet[4] = 0 // pointer_field
        section.copyInto(packet, 5)
        out.write(packet)
    }

    private fun writePcr(out: ByteArrayOutputStream, clockUs: Long) {
        val pcr = clockUs * 27
        val base = (pcr / 300) and 0x1_FFFF_FFFFL
        val ext = (pcr % 300).toInt()
        val packet = ByteArray(PACKET) { 0xFF.toByte() }
        // unitStart has no meaning without payload. AOSP's sender sets it, and that is what sinks were tested with.
        header(packet, PID_PCR, unitStart = true, adaptation = true, payload = false)
        packet[4] = (PACKET - 5).toByte()
        packet[5] = 0x10 // PCR_flag
        packet[6] = (base shr 25).toByte()
        packet[7] = (base shr 17).toByte()
        packet[8] = (base shr 9).toByte()
        packet[9] = (base shr 1).toByte()
        packet[10] = (((base and 1).toInt() shl 7) or 0x7E or (ext shr 8)).toByte()
        packet[11] = ext.toByte()
        out.write(packet)
    }

    private fun writePes(
        out: ByteArrayOutputStream,
        pid: Int,
        streamId: Int,
        payload: ByteArray,
        ptsUs: Long,
        aligned: Boolean,
        unbounded: Boolean,
        headerStuffing: Int = 0,
    ) {
        val headerDataLength = 5 + headerStuffing
        val length = 3 + headerDataLength + payload.size
        require(unbounded || length <= 0xFFFF) { "audio PES too large: $length" }
        val pts = (ptsUs * 9 / 100) and 0x1_FFFF_FFFFL
        val pesLength = if (length > 0xFFFF) 0 else length
        val pesHeader = ByteArray(9 + headerDataLength) { 0xFF.toByte() }
        byteArrayOf(
            0, 0, 1, streamId.toByte(),
            (pesLength shr 8).toByte(), pesLength.toByte(),
            if (aligned) 0x84.toByte() else 0x80.toByte(),
            0x80.toByte(), // PTS only: without B-frames DTS always equals PTS
            headerDataLength.toByte(),
            (0x20 or ((pts shr 30).toInt() and 7 shl 1) or 1).toByte(),
            (pts shr 22).toByte(),
            (((pts shr 15).toInt() and 0x7F shl 1) or 1).toByte(),
            (pts shr 7).toByte(),
            ((pts.toInt() and 0x7F shl 1) or 1).toByte(),
        ).copyInto(pesHeader)

        val total = pesHeader.size + payload.size
        val packet = ByteArray(PACKET)
        var position = 0
        while (position < total) {
            val room = PACKET - 4
            val chunk = minOf(room, total - position)
            val stuffing = room - chunk
            header(packet, pid, unitStart = position == 0, adaptation = stuffing > 0, payload = true)
            if (stuffing > 0) {
                packet[4] = (stuffing - 1).toByte()
                if (stuffing > 1) {
                    packet[5] = 0
                    packet.fill(0xFF.toByte(), 6, 4 + stuffing)
                }
            }
            var target = 4 + stuffing
            var remaining = chunk
            if (position < pesHeader.size) {
                val n = minOf(remaining, pesHeader.size - position)
                pesHeader.copyInto(packet, target, position, position + n)
                target += n; remaining -= n; position += n
            }
            if (remaining > 0) {
                val from = position - pesHeader.size
                payload.copyInto(packet, target, from, from + remaining)
                position += remaining
            }
            out.write(packet)
        }
    }

    private fun header(packet: ByteArray, pid: Int, unitStart: Boolean, adaptation: Boolean, payload: Boolean) {
        val counter = continuity[pid] ?: 0
        // The counter only advances on packets that carry payload (ISO/IEC 13818-1 §2.4.3.3).
        if (payload) continuity[pid] = (counter + 1) and 0xF
        packet[0] = 0x47
        packet[1] = ((if (unitStart) 0x40 else 0) or (pid shr 8)).toByte()
        packet[2] = pid.toByte()
        packet[3] = ((if (adaptation) 0x20 else 0) or (if (payload) 0x10 else 0) or counter).toByte()
    }

    companion object {
        const val PACKET = 188
        const val PID_PAT = 0x0000
        const val PID_PMT = 0x0100
        const val PID_PCR = 0x1000
        const val PID_VIDEO = 0x1011
        const val PID_AUDIO = 0x1100

        /**
         * Program tables and PCR must not be more than 100 ms apart. They are only sent ahead of a frame or
         * after an idle poll, so aim for half of that.
         */
        const val PSI_INTERVAL_US = 50_000L

        private const val STREAM_ID_VIDEO = 0xE0
        private const val STREAM_ID_AAC = 0xC0
        private const val STREAM_ID_PRIVATE_1 = 0xBD
        private const val STREAM_TYPE_H264 = 0x1B
        private const val STREAM_TYPE_AAC_ADTS = 0x0F
        private const val STREAM_TYPE_LPCM = 0x83

        private val PAT = section(
            tableId = 0,
            byteArrayOf(0, 0, 0xC3.toByte(), 0, 0, 0, 1, (0xE0 or (PID_PMT shr 8)).toByte(), PID_PMT.toByte()),
        )

        private fun streamInfo(type: Int, pid: Int, descriptors: ByteArray) = byteArrayOf(
            type.toByte(), (0xE0 or (pid shr 8)).toByte(), pid.toByte(), 0xF0.toByte(), descriptors.size.toByte(),
        ) + descriptors

        private fun section(tableId: Int, body: ByteArray): ByteArray {
            val length = body.size + 4
            val head = byteArrayOf(tableId.toByte(), (0xB0 or (length shr 8)).toByte(), length.toByte()) + body
            val crc = crc32(head)
            return head + byteArrayOf((crc shr 24).toByte(), (crc shr 16).toByte(), (crc shr 8).toByte(), crc.toByte())
        }

        /** CRC-32/MPEG-2: polynomial 0x04C11DB7, initial value all ones, no reflection, no final XOR. */
        internal fun crc32(data: ByteArray): Int {
            var crc = -1
            for (b in data) {
                crc = crc xor (b.toInt() shl 24)
                repeat(8) { crc = if (crc < 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 }
            }
            return crc
        }
    }
}
