package org.miracastbridge.core.h264

/** Helpers for H.264 byte streams (ITU-T H.264 Annex B), the form Android's encoders produce. */
object AnnexB {
    const val NAL_IDR = 5
    const val NAL_SPS = 7
    const val NAL_PPS = 8
    const val NAL_AUD = 9

    /** Access unit delimiter with primary_pic_type 7, "any slice type". */
    val ACCESS_UNIT_DELIMITER = byteArrayOf(0, 0, 0, 1, NAL_AUD.toByte(), 0xF0.toByte())

    class Nal(val type: Int, /** First byte after the start code. */ val offset: Int)

    fun nals(data: ByteArray): List<Nal> = buildList {
        var i = 0
        while (i + 3 < data.size) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()) {
                add(Nal(data[i + 3].toInt() and 0x1F, i + 3))
                i += 4
            } else {
                i++
            }
        }
    }

    /**
     * Makes one encoder output buffer safe to put on air as an access unit.
     *
     * - ISO/IEC 13818-1 §2.14 requires a delimiter in front of each access unit.
     * - Miracast requires SPS and PPS in front of each IDR; [codecConfig] is inserted if the encoder left
     *   them out.
     * - Miracast's baseline profile is *Constrained* Baseline. Encoders often signal plain Baseline although
     *   they use none of the tools that differ, so constraint_set1_flag is set for them.
     */
    fun prepareAccessUnit(encoded: ByteArray, codecConfig: ByteArray?): ByteArray {
        val nals = nals(encoded)
        val body = if (nals.firstOrNull()?.type == NAL_AUD) withoutFirstNal(encoded, nals) else encoded
        val needsConfig = nals.any { it.type == NAL_IDR } && nals.none { it.type == NAL_SPS }
        val config = if (needsConfig && codecConfig != null) codecConfig else ByteArray(0)
        return markConstrainedBaseline(ACCESS_UNIT_DELIMITER + config + body)
    }

    private fun withoutFirstNal(data: ByteArray, nals: List<Nal>): ByteArray {
        val next = nals.getOrNull(1) ?: return ByteArray(0)
        val startCode = next.offset - 3
        return data.copyOfRange(if (startCode > 0 && data[startCode - 1] == 0.toByte()) startCode - 1 else startCode, data.size)
    }

    /** `profile_idc, constraint flags, level_idc` from the first SPS, or null if there is none. */
    fun profileBytes(data: ByteArray): ByteArray? {
        val sps = nals(data).firstOrNull { it.type == NAL_SPS } ?: return null
        if (sps.offset + 3 >= data.size) return null
        return data.copyOfRange(sps.offset + 1, sps.offset + 4)
    }

    private fun markConstrainedBaseline(data: ByteArray): ByteArray {
        nals(data).filter { it.type == NAL_SPS && it.offset + 2 < data.size }.forEach { sps ->
            if (data[sps.offset + 1].toInt() == PROFILE_BASELINE) {
                data[sps.offset + 2] = (data[sps.offset + 2].toInt() or 0xC0).toByte()
            }
        }
        return data
    }

    private const val PROFILE_BASELINE = 66
}
