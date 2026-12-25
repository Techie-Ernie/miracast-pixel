package org.miracastbridge.core.rtp

import org.miracastbridge.core.ts.TsMuxer

/** RTP framing for MPEG-TS: payload type 33, up to seven TS packets per datagram (WFD v2.1 Table 110). */
class RtpPacketizer(private val ssrc: Int, private var sequence: Int) {

    /**
     * Splits [ts] into datagrams. A short last datagram is sent as is rather than held back, trading a
     * little overhead for latency.
     *
     * @param clockUs the same clock as the PCR. The RTP timestamp is the transmission time, not the PTS.
     */
    fun packetize(ts: ByteArray, clockUs: Long): List<ByteArray> {
        require(ts.size % TsMuxer.PACKET == 0) { "not whole TS packets: ${ts.size}" }
        val timestamp = (clockUs * 9 / 100).toInt()
        return (ts.indices step PAYLOAD).map { from ->
            val to = minOf(from + PAYLOAD, ts.size)
            ByteArray(HEADER + to - from).also { datagram ->
                datagram[0] = 0x80.toByte()
                datagram[1] = PAYLOAD_TYPE_MP2T
                datagram[2] = (sequence shr 8).toByte()
                datagram[3] = sequence.toByte()
                putInt(datagram, 4, timestamp)
                putInt(datagram, 8, ssrc)
                ts.copyInto(datagram, HEADER, from, to)
                sequence = (sequence + 1) and 0xFFFF
            }
        }
    }

    private fun putInt(target: ByteArray, at: Int, value: Int) {
        for (i in 0..3) target[at + i] = (value shr (24 - 8 * i)).toByte()
    }

    companion object {
        const val HEADER = 12
        const val PAYLOAD = 7 * TsMuxer.PACKET
        const val PAYLOAD_TYPE_MP2T: Byte = 33
    }
}
