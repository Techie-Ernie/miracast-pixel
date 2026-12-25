package org.miracastbridge.core.mice

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * Messages of Miracast over Infrastructure ([MS-MICE] §2.2), which lets a source ask a receiver on the same
 * LAN to open a Miracast session without Wi-Fi Direct.
 *
 * Only the unencrypted flow is implemented: SOURCE_READY to start and STOP_PROJECTION to end.
 */
class MiceMessage(val command: Int, val tlvs: Map<Int, ByteArray>) {

    fun toBytes(): ByteArray {
        val body = ByteArrayOutputStream()
        tlvs.forEach { (type, value) ->
            body.write(type)
            body.write(value.size shr 8)
            body.write(value.size)
            body.write(value)
        }
        val size = HEADER + body.size()
        return byteArrayOf((size shr 8).toByte(), size.toByte(), VERSION, command.toByte()) + body.toByteArray()
    }

    companion object {
        const val PORT = 7250
        const val SERVICE_TYPE = "_display._tcp"

        const val SOURCE_READY = 0x01
        const val STOP_PROJECTION = 0x02

        const val TLV_FRIENDLY_NAME = 0x00
        const val TLV_RTSP_PORT = 0x02
        const val TLV_SOURCE_ID = 0x03

        private const val VERSION: Byte = 1
        private const val HEADER = 4
        private const val SOURCE_ID_BYTES = 16

        /** Windows shows only the first 32 characters. */
        private const val MAX_NAME_CHARS = 32

        fun sourceReady(friendlyName: String, rtspPort: Int, sourceId: ByteArray) = MiceMessage(
            SOURCE_READY,
            linkedMapOf(
                TLV_FRIENDLY_NAME to encodeName(friendlyName),
                TLV_RTSP_PORT to byteArrayOf((rtspPort shr 8).toByte(), rtspPort.toByte()),
                TLV_SOURCE_ID to checkId(sourceId),
            ),
        )

        fun stopProjection(friendlyName: String, sourceId: ByteArray) = MiceMessage(
            STOP_PROJECTION,
            linkedMapOf(TLV_FRIENDLY_NAME to encodeName(friendlyName), TLV_SOURCE_ID to checkId(sourceId)),
        )

        /** Blocks for one message. Returns null if the peer closed the connection cleanly. */
        @Throws(IOException::class)
        fun read(input: InputStream): MiceMessage? {
            val first = input.read()
            if (first < 0) return null
            val data = DataInputStream(input)
            val size = (first shl 8) or data.readUnsignedByte()
            if (size < HEADER) throw IOException("bad MICE message size $size")
            data.readUnsignedByte() // version
            val command = data.readUnsignedByte()
            val body = ByteArray(size - HEADER).also(data::readFully)
            val tlvs = LinkedHashMap<Int, ByteArray>()
            var at = 0
            while (at + 3 <= body.size) {
                val length = (body[at + 1].toInt() and 0xFF shl 8) or (body[at + 2].toInt() and 0xFF)
                if (at + 3 + length > body.size) throw EOFException("truncated MICE TLV")
                tlvs[body[at].toInt() and 0xFF] = body.copyOfRange(at + 3, at + 3 + length)
                at += 3 + length
            }
            return MiceMessage(command, tlvs)
        }

        /** UTF-16LE without a byte order mark, as in the specification's example packet. */
        private fun encodeName(name: String): ByteArray {
            var text = name.ifBlank { "Android" }.take(MAX_NAME_CHARS)
            if (text.last().isHighSurrogate()) text = text.dropLast(1)
            return text.toByteArray(Charsets.UTF_16LE)
        }

        private fun checkId(id: ByteArray) = id.also { require(it.size == SOURCE_ID_BYTES) }
    }
}
