package org.miracastbridge.core.ts

/** Wraps raw AAC-LC frames (48 kHz stereo, as MediaCodec outputs them) in ADTS headers. */
object Adts {
    private const val HEADER = 7
    private const val SAMPLE_RATE_INDEX_48K = 3
    private const val CHANNELS = 2

    fun frame(aac: ByteArray): ByteArray {
        val length = aac.size + HEADER
        require(length < 1 shl 13) { "AAC frame too large: ${aac.size}" }
        val out = ByteArray(length)
        out[0] = 0xFF.toByte()
        out[1] = 0xF9.toByte() // MPEG-2 AAC, no CRC
        out[2] = ((1 shl 6) or (SAMPLE_RATE_INDEX_48K shl 2) or (CHANNELS shr 2)).toByte() // AAC-LC
        out[3] = ((CHANNELS and 3 shl 6) or (length shr 11)).toByte()
        out[4] = (length shr 3).toByte()
        out[5] = ((length and 7 shl 5) or 0x1F).toByte()
        out[6] = 0xFC.toByte()
        aac.copyInto(out, HEADER)
        return out
    }
}

/**
 * Cuts 48 kHz 16-bit stereo little-endian PCM into Miracast LPCM payloads: a 4-byte private header and
 * 480 big-endian frames, 10 ms each (WFD v2.1 Table 106).
 */
class LpcmPacker {
    private val pending = ByteArray(BLOCK_BYTES)
    private var filled = 0

    /**
     * Feeds PCM whose first sample was captured at [timeUs] and calls [emit] with each full payload and the
     * capture time of its first sample.
     */
    fun push(pcm: ByteArray, length: Int, timeUs: Long, emit: (payload: ByteArray, timeUs: Long) -> Unit) {
        var blockTimeUs = timeUs - bytesToUs(filled)
        var offset = 0
        while (offset < length) {
            val n = minOf(length - offset, BLOCK_BYTES - filled)
            pcm.copyInto(pending, filled, offset, offset + n)
            filled += n
            offset += n
            if (filled == BLOCK_BYTES) {
                emit(pack(), blockTimeUs)
                filled = 0
                blockTimeUs += BLOCK_US
            }
        }
    }

    private fun pack(): ByteArray {
        val out = ByteArray(HEADER.size + BLOCK_BYTES)
        HEADER.copyInto(out)
        for (i in 0 until BLOCK_BYTES step 2) {
            out[HEADER.size + i] = pending[i + 1]
            out[HEADER.size + i + 1] = pending[i]
        }
        return out
    }

    private fun bytesToUs(bytes: Int) = bytes * BLOCK_US / BLOCK_BYTES

    companion object {
        const val BLOCK_BYTES = 1920
        const val BLOCK_US = 10_000L

        /** sub_stream_id, 6 access units, no emphasis, 16-bit / 48 kHz / stereo. */
        private val HEADER = byteArrayOf(0xA0.toByte(), 6, 0, 0x11)
    }
}
