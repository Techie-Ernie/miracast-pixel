package org.miracastbridge.core.wfd

import java.util.Locale

/** `text/parameters` bodies: one `name: value` or bare `name` per line. */
object WfdParameters {
    const val CONTENT_TYPE = "text/parameters"

    /** Where receivers expect the source's RTSP server (WFD v2.1 §5.1.2). */
    const val DEFAULT_CONTROL_PORT = 7236

    const val VIDEO_FORMATS = "wfd_video_formats"
    const val AUDIO_CODECS = "wfd_audio_codecs"
    const val CLIENT_RTP_PORTS = "wfd_client_rtp_ports"
    const val PRESENTATION_URL = "wfd_presentation_url"
    const val TRIGGER_METHOD = "wfd_trigger_method"
    const val IDR_REQUEST = "wfd_idr_request"
    const val IDR_REQUEST_CAPABILITY = "wfd_idr_request_capability"
    const val MS_DIAGNOSTICS_CAPABILITY = "microsoft_diagnostics_capability"
    const val MS_TEARDOWN_REASON = "microsoft_teardown_reason"

    /** Keys are lower-cased. A bare name maps to an empty string. */
    fun parse(body: String): Map<String, String> = buildMap {
        body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
            val colon = line.indexOf(':')
            if (colon < 0) put(line.lowercase(Locale.ROOT), "")
            else put(line.substring(0, colon).trim().lowercase(Locale.ROOT), line.substring(colon + 1).trim())
        }
    }

    fun body(vararg lines: String): String = lines.joinToString(separator = "") { "$it\r\n" }
}

/** `RTP/AVP/UDP;unicast <port0> <port1> mode=play`. */
data class ClientRtpPorts(val profile: String, val port0: Int, val port1: Int) {
    val isUdp: Boolean get() = !profile.uppercase(Locale.ROOT).contains("TCP")

    companion object {
        fun parse(value: String): ClientRtpPorts? {
            val fields = value.trim().split(Regex("\\s+"))
            if (fields.size < 2) return null
            val port0 = fields[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return ClientRtpPorts(fields[0], port0, fields.getOrNull(2)?.toIntOrNull() ?: 0)
        }
    }
}
