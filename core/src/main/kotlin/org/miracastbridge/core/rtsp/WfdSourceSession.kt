package org.miracastbridge.core.rtsp

import org.miracastbridge.core.wfd.AudioCodecs
import org.miracastbridge.core.wfd.AudioSelection
import org.miracastbridge.core.wfd.ClientRtpPorts
import org.miracastbridge.core.wfd.ResolutionTable
import org.miracastbridge.core.wfd.VideoFormats
import org.miracastbridge.core.wfd.VideoPreference
import org.miracastbridge.core.wfd.VideoSelection
import org.miracastbridge.core.wfd.WfdParameters

/** What both sides agreed on once M4 is accepted. */
data class NegotiatedFormat(
    val video: VideoSelection,
    val audio: AudioSelection,
    /** False when the sink said it never sends `wfd_idr_request`, or did not say. */
    val sinkRequestsIdr: Boolean,
)

/**
 * The source half of a Wi-Fi Display R1 RTSP session, messages M1 to M16 (WFD v2.1 §6.4).
 *
 * This class is pure protocol logic: it owns no sockets, threads or timers. The caller feeds it parsed
 * messages and a periodic [onTick], always from one thread, and gets decisions back through [Listener].
 *
 * It accepts more than the specification allows, because shipping sinks need it, but only emits what the
 * specification describes. The tolerated deviations are marked "Quirk".
 */
class WfdSourceSession(
    private val localAddress: String,
    private val sessionId: String,
    private val preference: VideoPreference,
    private val audioWanted: Boolean,
    private val nowMs: () -> Long,
    private val send: (RtspMessage) -> Unit,
    private val listener: Listener,
) {
    interface Listener {
        /** The sink accepted a format. Encoders can be prepared now. */
        fun onNegotiated(format: NegotiatedFormat)

        /** SETUP arrived. Open the media socket towards [clientRtpPort] and return its local port. */
        fun onSetup(clientRtpPort: Int): Int

        /** Start or resume media. The first frame sent must be an IDR with SPS and PPS. */
        fun onPlay()
        fun onPause()
        fun onIdrRequest()

        /** The session is over; nothing more will be sent. Called exactly once. */
        fun onEnded(reason: EndReason)

        fun onLog(line: String) {}
    }

    sealed interface EndReason {
        /** Ended on purpose by either side. */
        data class Normal(val detail: String) : EndReason
        data class Failed(val detail: String) : EndReason
    }

    private enum class State { IDLE, OPTIONS, CAPABILITIES, SET_FORMAT, TRIGGER_SETUP, AWAIT_SETUP, AWAIT_PLAY, PLAYING, PAUSED, TEARING_DOWN, ENDED }

    private class Pending(val label: String, val deadlineMs: Long, val onResponse: (RtspResponse) -> Unit)

    private var state = State.IDLE
    private var nextCseq = 1
    private val pending = HashMap<Int, Pending>()

    private var m1Answered = false
    private var m2Answered = false
    private var askedForExtensions = true

    private var candidates: List<VideoSelection> = emptyList()
    private var candidateIndex = 0
    private var audio = AudioSelection.NONE
    private var rtpPorts: ClientRtpPorts? = null
    private var rawRtpPorts = ""
    private var sinkRequestsIdr = false

    private var stateDeadlineMs = Long.MAX_VALUE
    private var lastHeardMs = 0L
    private var nextKeepAliveMs = Long.MAX_VALUE

    val isEnded: Boolean get() = state == State.ENDED

    /** Call once the sink's TCP connection is up. The source speaks first. */
    fun start() {
        check(state == State.IDLE)
        lastHeardMs = nowMs()
        enter(State.OPTIONS, HANDSHAKE_STEP_MS)
        request("M1", "OPTIONS", "*", mapOf("Require" to WFD_FEATURE)) { response ->
            if (!response.isSuccess) return@request fail("the receiver refused OPTIONS (${response.status})")
            m1Answered = true
            if (!m2Answered) stateDeadlineMs = nowMs() + M2_GRACE_MS
            queryCapabilitiesIfReady()
        }
    }

    fun onMessage(message: RtspMessage) {
        if (isEnded) return
        lastHeardMs = nowMs()
        listener.onLog("<- $message${message.body.trim().let { if (it.isEmpty()) "" else "\n$it" }}")
        when (message) {
            is RtspResponse -> onResponse(message)
            is RtspRequest -> onRequest(message)
        }
    }

    /** Drives timeouts and keep-alives. Call about once a second. */
    fun onTick() {
        if (isEnded) return
        val now = nowMs()
        val late = pending.values.firstOrNull { now >= it.deadlineMs }
        when {
            state == State.TEARING_DOWN -> if (now >= stateDeadlineMs) end(EndReason.Normal("stopped"))
            // Quirk: a sink that never sends M2 is still usable, so go on once it has answered M1.
            state == State.OPTIONS && m1Answered && now >= stateDeadlineMs -> {
                m2Answered = true
                queryCapabilitiesIfReady()
            }
            now - lastHeardMs >= SESSION_TIMEOUT_S * 1000L -> fail("the receiver stopped responding")
            late != null && !late.label.startsWith("M16") -> fail("the receiver did not answer ${late.label}")
            now >= stateDeadlineMs -> fail(
                when (state) {
                    State.AWAIT_SETUP -> "the receiver never sent SETUP"
                    State.AWAIT_PLAY -> "the receiver never sent PLAY"
                    else -> "the handshake stalled at $state"
                },
            )
            now >= nextKeepAliveMs -> sendKeepAlive(now)
        }
    }

    /** Asks the sink to end the session. A source never sends TEARDOWN itself; it triggers the sink to. */
    fun requestTeardown() {
        when (state) {
            State.ENDED, State.TEARING_DOWN -> return
            State.PLAYING, State.PAUSED -> {
                enter(State.TEARING_DOWN, TEARDOWN_GRACE_MS)
                nextKeepAliveMs = Long.MAX_VALUE
                trigger("TEARDOWN") {}
            }
            else -> end(EndReason.Normal("stopped"))
        }
    }

    /** Call when the TCP connection ends. [detail] is null if the receiver closed it in the regular way. */
    fun onDisconnected(detail: String?) {
        if (isEnded) return
        if (detail != null) listener.onLog("Connection lost: $detail")
        when (state) {
            State.TEARING_DOWN -> end(EndReason.Normal("stopped"))
            State.PLAYING, State.PAUSED ->
                if (detail == null) end(EndReason.Normal("the receiver closed the connection")) else fail("the connection to the receiver was lost")
            else -> fail("the receiver closed the connection during the handshake ($state)")
        }
    }

    /** Ends the session at once because of a problem on this side. */
    fun abort(detail: String) = fail(detail)

    // ---- source to sink ----

    private fun queryCapabilitiesIfReady() {
        if (state == State.OPTIONS && m1Answered && m2Answered) queryCapabilities()
    }

    private fun queryCapabilities() {
        enter(State.CAPABILITIES, HANDSHAKE_STEP_MS)
        // wfd_content_protection is deliberately not requested: asking for it obliges the source to start
        // the HDCP key exchange when the sink supports it (WFD v2.1 §6.4.3), and this source has no keys.
        val names = listOf(WfdParameters.VIDEO_FORMATS, WfdParameters.AUDIO_CODECS, WfdParameters.CLIENT_RTP_PORTS) +
            if (askedForExtensions) listOf(WfdParameters.IDR_REQUEST_CAPABILITY, WfdParameters.MS_DIAGNOSTICS_CAPABILITY) else emptyList()
        parameterRequest("M3", "GET_PARAMETER", *names.toTypedArray()) { response ->
            when {
                response.isSuccess -> onCapabilities(WfdParameters.parse(response.body))
                askedForExtensions -> {
                    askedForExtensions = false
                    queryCapabilities()
                }
                else -> fail("the receiver refused to list its capabilities (${response.status})")
            }
        }
    }

    private fun onCapabilities(parameters: Map<String, String>) {
        candidates = VideoFormats.rank(VideoFormats.parse(parameters[WfdParameters.VIDEO_FORMATS].orEmpty()), preference)
        audio = AudioCodecs.select(AudioCodecs.parse(parameters[WfdParameters.AUDIO_CODECS].orEmpty()), audioWanted)
        rawRtpPorts = parameters[WfdParameters.CLIENT_RTP_PORTS].orEmpty()
        rtpPorts = ClientRtpPorts.parse(rawRtpPorts)
        sinkRequestsIdr = parameters[WfdParameters.IDR_REQUEST_CAPABILITY]?.trim() == "1"
        val ports = rtpPorts ?: return fail("the receiver sent no usable RTP port (\"$rawRtpPorts\")")
        if (!ports.isUdp) return fail("the receiver only accepts media over TCP, which Miracast R1 does not define")
        setFormat()
    }

    private fun setFormat() {
        enter(State.SET_FORMAT, HANDSHAKE_STEP_MS)
        val video = candidates[candidateIndex]
        val lines = buildList {
            add("wfd_video_formats: ${video.toParameterValue()}")
            if (audio != AudioSelection.NONE) add("wfd_audio_codecs: ${audio.parameterValue}")
            add("wfd_presentation_URL: rtsp://$localAddress/wfd1.0/streamid=0 none")
            // Echoed verbatim: some sinks compare the string.
            add("wfd_client_rtp_ports: $rawRtpPorts")
        }
        parameterRequest("M4", "SET_PARAMETER", *lines.toTypedArray()) { response ->
            when {
                response.isSuccess -> {
                    listener.onNegotiated(NegotiatedFormat(video, audio, sinkRequestsIdr))
                    if (isEnded) return@parameterRequest
                    enter(State.TRIGGER_SETUP, HANDSHAKE_STEP_MS)
                    trigger("SETUP") { r ->
                        if (!r.isSuccess) fail("the receiver refused to start (${r.status})")
                        // SETUP can overtake the response to the trigger, so only move forward.
                        else if (state == State.TRIGGER_SETUP) enter(State.AWAIT_SETUP, HANDSHAKE_STEP_MS)
                    }
                }
                stepDownFormat() -> setFormat()
                else -> fail("the receiver rejected every offered video format (${response.status})")
            }
        }
    }

    /** Moves to a cheaper format. Only CEA modes, so this ends at the one format every sink must accept. */
    private fun stepDownFormat(): Boolean {
        fun cost(s: VideoSelection) = s.mode.width.toLong() * s.mode.height * s.mode.fps
        val current = cost(candidates[candidateIndex])
        val next = (candidateIndex + 1..candidates.lastIndex).firstOrNull {
            candidates[it].mode.table == ResolutionTable.CEA && cost(candidates[it]) < current
        } ?: return false
        candidateIndex = next
        return true
    }

    private fun trigger(method: String, onResponse: (RtspResponse) -> Unit) =
        parameterRequest("M5 $method", "SET_PARAMETER", "wfd_trigger_method: $method", onResponse = onResponse)

    private fun sendKeepAlive(now: Long) {
        nextKeepAliveMs = now + KEEP_ALIVE_MS
        // Any answer counts as alive whatever its status (WFD v2.1 §6.5.1), and lastHeardMs records that.
        // The Session header carries the bare id: GNOME Network Displays found that "timeout" confuses sinks.
        request("M16", "GET_PARAMETER", WFD_URI, mapOf("Session" to sessionId)) {}
    }

    private fun parameterRequest(label: String, method: String, vararg lines: String, onResponse: (RtspResponse) -> Unit) =
        request(label, method, WFD_URI, mapOf("Content-Type" to WfdParameters.CONTENT_TYPE), WfdParameters.body(*lines), onResponse)

    private fun request(
        label: String,
        method: String,
        uri: String,
        headers: Map<String, String>,
        body: String = "",
        onResponse: (RtspResponse) -> Unit,
    ) {
        val cseq = nextCseq++
        pending[cseq] = Pending(label, nowMs() + HANDSHAKE_STEP_MS, onResponse)
        emit(RtspRequest(method, uri, linkedMapOf("CSeq" to "$cseq") + headers, body))
    }

    private fun onResponse(response: RtspResponse) {
        // Quirk: match on CSeq, but fall back to the oldest outstanding request for sinks that hard-code it.
        val key = response.cseq?.takeIf { it in pending } ?: pending.keys.minOrNull() ?: return
        pending.remove(key)?.onResponse?.invoke(response)
    }

    // ---- sink to source ----

    private fun onRequest(request: RtspRequest) {
        when (request.method.uppercase()) {
            "OPTIONS" -> {
                respond(request, 200, "OK", mapOf("Public" to PUBLIC_METHODS))
                m2Answered = true
                queryCapabilitiesIfReady()
            }
            "SETUP" -> onSetup(request)
            "PLAY" -> when (state) {
                State.AWAIT_PLAY, State.PAUSED, State.PLAYING -> {
                    val alreadyPlaying = state == State.PLAYING
                    respondInSession(request, mapOf("Range" to "npt=now-"))
                    if (!alreadyPlaying) {
                        enter(State.PLAYING)
                        nextKeepAliveMs = nowMs() + KEEP_ALIVE_MS
                        listener.onPlay()
                    }
                }
                else -> respond(request, 455, "Method Not Valid in This State")
            }
            "PAUSE" -> {
                respondInSession(request)
                if (state == State.PLAYING) {
                    enter(State.PAUSED)
                    listener.onPause()
                }
            }
            "TEARDOWN" -> {
                val reason = WfdParameters.parse(request.body)[WfdParameters.MS_TEARDOWN_REASON]
                respondInSession(request, mapOf("Connection" to "close"))
                end(EndReason.Normal(reason?.let { "ended by the receiver ($it)" } ?: if (state == State.TEARING_DOWN) "stopped" else "ended by the receiver"))
            }
            "SET_PARAMETER" -> {
                respondInSession(request)
                if (WfdParameters.IDR_REQUEST in WfdParameters.parse(request.body)) listener.onIdrRequest()
            }
            // Used by some sinks as their own keep-alive.
            "GET_PARAMETER" -> respondInSession(request)
            else -> respond(request, 501, "Not Implemented")
        }
    }

    private fun onSetup(request: RtspRequest) {
        if (state != State.TRIGGER_SETUP && state != State.AWAIT_SETUP) {
            return respond(request, 455, "Method Not Valid in This State")
        }
        // The URI is not checked: Samsung TVs send rtsp://localhost/wfd1.0 instead of the presentation URL.
        val transport = request.headers["Transport"].orEmpty()
        if (transport.contains("RTP/AVP/TCP", ignoreCase = true)) return respond(request, 461, "Unsupported Transport")
        val clientPort = CLIENT_PORT.find(transport)?.groupValues?.get(1)?.toIntOrNull()
        // Quirk: old LG dongles omit client_port; the port from M3 is the same thing.
        val rtpPort = clientPort ?: rtpPorts!!.port0
        val serverPort = listener.onSetup(rtpPort)
        if (isEnded) return
        // One client port and one server port means no RTCP (WFD v2.1 §6.2.4).
        respond(
            request, 200, "OK",
            mapOf(
                "Session" to "$sessionId;timeout=$SESSION_TIMEOUT_S",
                "Transport" to "RTP/AVP/UDP;unicast;client_port=$rtpPort;server_port=$serverPort",
            ),
        )
        enter(State.AWAIT_PLAY, HANDSHAKE_STEP_MS)
    }

    private fun respondInSession(request: RtspRequest, extra: Map<String, String> = emptyMap()) =
        respond(request, 200, "OK", mapOf("Session" to sessionId) + extra)

    private fun respond(request: RtspRequest, status: Int, reason: String, extra: Map<String, String> = emptyMap()) {
        val headers = LinkedHashMap<String, String>()
        request.cseq?.let { headers["CSeq"] = "$it" }
        emit(RtspResponse(status, reason, headers + extra))
    }

    // ---- plumbing ----

    private fun emit(message: RtspMessage) {
        listener.onLog("-> $message${message.body.trim().let { if (it.isEmpty()) "" else "\n$it" }}")
        send(message)
    }

    private fun enter(next: State, withinMs: Long? = null) {
        state = next
        stateDeadlineMs = withinMs?.let { nowMs() + it } ?: Long.MAX_VALUE
    }

    private fun fail(detail: String) = end(EndReason.Failed(detail))

    private fun end(reason: EndReason) {
        if (isEnded) return
        state = State.ENDED
        pending.clear()
        listener.onEnded(reason)
    }

    companion object {
        const val WFD_FEATURE = "org.wfa.wfd1.0"
        const val WFD_URI = "rtsp://localhost/wfd1.0"
        const val PUBLIC_METHODS = "$WFD_FEATURE, SETUP, TEARDOWN, PLAY, PAUSE, GET_PARAMETER, SET_PARAMETER"

        const val SESSION_TIMEOUT_S = 30
        /** Must stay below the session timeout minus 5 s; shorter also notices a vanished sink sooner. */
        const val KEEP_ALIVE_MS = 10_000L
        /** The specification says 5 s; sinks that prompt the viewer or start slowly need more. */
        const val HANDSHAKE_STEP_MS = 15_000L
        /** The specification allows six seconds between answering M1 and sending M2. */
        const val M2_GRACE_MS = 6_500L
        const val TEARDOWN_GRACE_MS = 2_000L

        private val CLIENT_PORT = Regex("client_port=(\\d+)", RegexOption.IGNORE_CASE)
    }
}
