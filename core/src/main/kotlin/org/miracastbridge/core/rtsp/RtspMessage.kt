package org.miracastbridge.core.rtsp

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.TreeMap

private const val VERSION = "RTSP/1.0"

sealed class RtspMessage {
    abstract val headers: Map<String, String>
    abstract val body: String
    protected abstract val startLine: String

    val cseq: Int? get() = headers["CSeq"]?.trim()?.toIntOrNull()

    fun toBytes(): ByteArray {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val head = buildString {
            append(startLine).append("\r\n")
            headers.forEach { (name, value) -> append(name).append(": ").append(value).append("\r\n") }
            if (bodyBytes.isNotEmpty()) append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("\r\n")
        }
        return head.toByteArray(Charsets.UTF_8) + bodyBytes
    }
}

class RtspRequest(
    val method: String,
    val uri: String,
    override val headers: Map<String, String>,
    override val body: String = "",
) : RtspMessage() {
    override val startLine get() = "$method $uri $VERSION"
    override fun toString() = "$method $uri (CSeq ${cseq ?: "-"})"
}

class RtspResponse(
    val status: Int,
    val reason: String,
    override val headers: Map<String, String>,
    override val body: String = "",
) : RtspMessage() {
    val isSuccess: Boolean get() = status in 200..299
    override val startLine get() = "$VERSION $status $reason"
    override fun toString() = "$status $reason (CSeq ${cseq ?: "-"})"
}

/**
 * Reads RTSP messages off a byte stream. Requests and responses interleave and TCP may coalesce or split
 * them, so framing relies only on the blank line and Content-Length.
 */
class RtspReader(private val input: InputStream) {

    /** Blocks for the next message. Returns null when the peer closed the connection between messages. */
    @Throws(IOException::class)
    fun next(): RtspMessage? {
        var start: String
        do { start = readLine() ?: return null } while (start.isBlank())

        val headers = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
        while (true) {
            val line = readLine() ?: throw EOFException("connection closed inside RTSP headers")
            if (line.isEmpty()) break
            if (headers.size >= MAX_HEADERS) throw IOException("too many RTSP headers")
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim()] = line.substring(colon + 1).trim()
        }

        val length = headers["Content-Length"]?.toIntOrNull() ?: 0
        if (length !in 0..MAX_BODY) throw IOException("unreasonable RTSP Content-Length $length")
        val bodyBytes = input.readNBytes(length)
        if (bodyBytes.size < length) throw EOFException("connection closed inside RTSP body")
        val body = String(bodyBytes, Charsets.UTF_8)

        val parts = start.trim().split(' ', limit = 3)
        return if (parts[0].startsWith("RTSP/", ignoreCase = true)) {
            val status = parts.getOrNull(1)?.toIntOrNull() ?: throw IOException("malformed RTSP status line: $start")
            RtspResponse(status, parts.getOrElse(2) { "" }, headers, body)
        } else {
            if (parts.size < 3) throw IOException("malformed RTSP request line: $start")
            RtspRequest(parts[0], parts[1], headers, body)
        }
    }

    private fun readLine(): String? {
        val line = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (line.isEmpty()) null else throw EOFException("connection closed inside an RTSP line")
            if (c == '\n'.code) break
            if (line.length >= MAX_LINE) throw IOException("RTSP line too long")
            line.append(c.toChar())
        }
        if (line.endsWith('\r')) line.setLength(line.length - 1)
        return line.toString()
    }

    private companion object {
        const val MAX_LINE = 8 * 1024
        const val MAX_HEADERS = 64
        const val MAX_BODY = 64 * 1024
    }
}
