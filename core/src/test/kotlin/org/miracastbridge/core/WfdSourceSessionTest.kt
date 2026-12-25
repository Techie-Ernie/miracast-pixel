package org.miracastbridge.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.miracastbridge.core.rtsp.NegotiatedFormat
import org.miracastbridge.core.rtsp.RtspMessage
import org.miracastbridge.core.rtsp.RtspReader
import org.miracastbridge.core.rtsp.RtspRequest
import org.miracastbridge.core.rtsp.RtspResponse
import org.miracastbridge.core.rtsp.WfdSourceSession
import org.miracastbridge.core.rtsp.WfdSourceSession.EndReason
import org.miracastbridge.core.wfd.AudioSelection
import org.miracastbridge.core.wfd.VideoPreference
import java.io.EOFException
import java.io.IOException

class WfdSourceSessionTest {

    /** Plays the sink by hand and records everything the source does. */
    private class Bench(preference: VideoPreference = VideoPreference()) : WfdSourceSession.Listener {
        var now = 0L
        val sent = ArrayDeque<RtspMessage>()
        val events = mutableListOf<String>()
        var format: NegotiatedFormat? = null
        var ended: EndReason? = null
        private var sinkCseq = 0

        val session = WfdSourceSession("192.168.49.1", "12345678", preference, true, { now }, { sent += roundTrip(it) }, this)

        // Serialise and re-parse, so the wire format is exercised as well.
        private fun roundTrip(m: RtspMessage) = RtspReader(m.toBytes().inputStream()).next()!!

        override fun onNegotiated(format: NegotiatedFormat) { this.format = format; events += "negotiated" }
        override fun onSetup(clientRtpPort: Int): Int { events += "setup $clientRtpPort"; return 50_000 }
        override fun onPlay() { events += "play" }
        override fun onPause() { events += "pause" }
        override fun onIdrRequest() { events += "idr" }
        override fun onEnded(reason: EndReason) { check(ended == null); ended = reason }

        fun nextRequest() = sent.removeFirst() as RtspRequest
        fun nextResponse() = sent.removeFirst() as RtspResponse
        fun answer(request: RtspRequest, status: Int = 200, body: String = "", cseq: String? = request.headers["CSeq"]) =
            session.onMessage(RtspResponse(status, "x", cseq?.let { mapOf("CSeq" to it) } ?: emptyMap(), body))
        fun ask(method: String, uri: String = "rtsp://192.168.49.1/wfd1.0/streamid=0", headers: Map<String, String> = emptyMap(), body: String = "") =
            session.onMessage(RtspRequest(method, uri, mapOf("CSeq" to "${++sinkCseq}") + headers, body))
        fun advance(ms: Long) { repeat((ms / 500).toInt()) { now += 500; session.onTick() } }

        fun toM3(): RtspRequest {
            session.start()
            answer(nextRequest())
            ask("OPTIONS", "*", mapOf("Require" to "org.wfa.wfd1.0"))
            nextResponse()
            return nextRequest()
        }

        fun toStreaming() {
            answer(toM3(), body = CAPABILITIES)
            answer(nextRequest())
            answer(nextRequest())
            ask("SETUP", headers = mapOf("Transport" to "RTP/AVP/UDP;unicast;client_port=19000"))
            nextResponse()
            ask("PLAY", headers = mapOf("Session" to "12345678"))
            nextResponse()
        }
    }

    @Test fun fullHandshake() {
        val b = Bench()
        b.session.start()

        val m1 = b.nextRequest()
        assertEquals("OPTIONS * 1 org.wfa.wfd1.0", "${m1.method} ${m1.uri} ${m1.cseq} ${m1.headers["Require"]}")
        b.answer(m1)
        assertTrue("must wait for M2", b.sent.isEmpty())

        b.ask("OPTIONS", "*", mapOf("Require" to "org.wfa.wfd1.0"))
        val m2 = b.nextResponse()
        assertEquals(1, m2.cseq)
        assertEquals("org.wfa.wfd1.0, SETUP, TEARDOWN, PLAY, PAUSE, GET_PARAMETER, SET_PARAMETER", m2.headers["Public"])

        val m3 = b.nextRequest()
        assertEquals("GET_PARAMETER rtsp://localhost/wfd1.0", "${m3.method} ${m3.uri}")
        assertTrue(m3.body.startsWith("wfd_video_formats\r\nwfd_audio_codecs\r\nwfd_client_rtp_ports\r\n"))
        assertFalse("asking about HDCP would oblige us to do it", "content_protection" in m3.body)
        b.answer(m3, body = CAPABILITIES)

        val m4 = b.nextRequest()
        assertEquals(
            "wfd_video_formats: 00 00 01 04 00000080 00000000 00000000 00 0000 0000 00 none none\r\n" +
                "wfd_audio_codecs: AAC 00000001 00\r\n" +
                "wfd_presentation_URL: rtsp://192.168.49.1/wfd1.0/streamid=0 none\r\n" +
                "wfd_client_rtp_ports: RTP/AVP/UDP;unicast 19000 0 mode=play\r\n",
            m4.body,
        )
        // Same length as the worked example in the research notes, which was counted independently.
        assertEquals("247", m4.headers["Content-Length"])
        b.answer(m4)
        assertEquals(AudioSelection.AAC, b.format!!.audio)

        val m5 = b.nextRequest()
        assertEquals("wfd_trigger_method: SETUP\r\n", m5.body)
        b.answer(m5)

        b.ask("SETUP", headers = mapOf("Transport" to "RTP/AVP/UDP;unicast;client_port=19000"))
        val m6 = b.nextResponse()
        assertEquals("12345678;timeout=30", m6.headers["Session"])
        assertEquals("RTP/AVP/UDP;unicast;client_port=19000;server_port=50000", m6.headers["Transport"])

        b.ask("PLAY", headers = mapOf("Session" to "12345678;timeout=30"))
        assertEquals(200, b.nextResponse().status)
        assertEquals(listOf("negotiated", "setup 19000", "play"), b.events)
        assertNull(b.ended)
    }

    @Test fun m2MayArriveBeforeTheAnswerToM1() {
        val b = Bench()
        b.session.start()
        val m1 = b.nextRequest()
        b.ask("OPTIONS", "*")
        assertEquals(200, b.nextResponse().status)
        assertTrue(b.sent.isEmpty())
        b.answer(m1)
        assertEquals("GET_PARAMETER", b.nextRequest().method)
    }

    @Test fun carriesOnWhenM2NeverComes() {
        val b = Bench()
        b.session.start()
        b.answer(b.nextRequest())
        b.advance(6_000)
        assertTrue(b.sent.isEmpty())
        b.advance(1_000)
        assertEquals("GET_PARAMETER", b.nextRequest().method)
    }

    @Test fun waitsForALateM2() {
        val b = Bench()
        b.session.start()
        val m1 = b.nextRequest()
        b.advance(4_500)
        b.answer(m1)
        b.advance(5_500)
        assertTrue(b.sent.isEmpty())
        b.ask("OPTIONS", "*")
        assertEquals(200, b.nextResponse().status)
        assertEquals("GET_PARAMETER", b.nextRequest().method)
    }

    @Test fun retriesM3WithoutExtensionsWhenTheSinkIsStrict() {
        val b = Bench()
        val m3 = b.toM3()
        assertTrue("wfd_idr_request_capability" in m3.body)
        b.answer(m3, status = 303)
        val retry = b.nextRequest()
        assertEquals("wfd_video_formats\r\nwfd_audio_codecs\r\nwfd_client_rtp_ports\r\n", retry.body)
        b.answer(retry, body = CAPABILITIES)
        assertTrue("wfd_presentation_URL" in b.nextRequest().body)
    }

    @Test fun stepsDownWhenTheSinkRejectsAFormat() {
        val b = Bench()
        b.answer(b.toM3(), body = CAPABILITIES)
        val offered = mutableListOf<String>()
        while (b.ended == null) {
            val m4 = b.nextRequest()
            offered += m4.body.lineSequence().first().split(' ')[5]
            b.answer(m4, status = 303)
        }
        assertEquals("1080p30 first", "00000080", offered.first())
        assertEquals("480p60 last", "00000001", offered.last())
        assertEquals(offered.distinct(), offered)
        assertEquals(EndReason.Failed("the receiver rejected every offered video format (303)"), b.ended)
    }

    @Test fun setupMayOvertakeTheTriggerResponse() {
        val b = Bench()
        b.answer(b.toM3(), body = CAPABILITIES)
        b.answer(b.nextRequest())
        val m5 = b.nextRequest()
        b.ask("SETUP", headers = mapOf("Transport" to "RTP/AVP/UDP;unicast;client_port=19000"))
        assertEquals(200, b.nextResponse().status)
        b.answer(m5)
        b.ask("PLAY")
        assertEquals(200, b.nextResponse().status)
        assertEquals("play", b.events.last())
    }

    /** Old LG dongles leave out client_port, and a Samsung TV was captured using the wrong URI. */
    @Test fun toleratesSloppySetup() {
        val b = Bench()
        b.answer(b.toM3(), body = CAPABILITIES)
        b.answer(b.nextRequest()); b.answer(b.nextRequest())
        b.ask("SETUP", uri = "rtsp://localhost/wfd1.0", headers = mapOf("transport" to "RTP/AVP/UDP;unicast"))
        assertEquals("RTP/AVP/UDP;unicast;client_port=19000;server_port=50000", b.nextResponse().headers["Transport"])
    }

    @Test fun refusesTcpTransport() {
        val b = Bench()
        b.answer(b.toM3(), body = CAPABILITIES)
        b.answer(b.nextRequest()); b.answer(b.nextRequest())
        b.ask("SETUP", headers = mapOf("Transport" to "RTP/AVP/TCP;unicast;client_port=19000"))
        assertEquals(461, b.nextResponse().status)
    }

    /** lazycast answers with fixed CSeq values and some sinks omit it. */
    @Test fun matchesAnswersWithBadCseq() {
        val b = Bench()
        b.session.start()
        b.answer(b.nextRequest(), cseq = "99")
        b.ask("OPTIONS", "*"); b.nextResponse()
        b.answer(b.nextRequest(), body = CAPABILITIES, cseq = null)
        assertTrue("wfd_presentation_URL" in b.nextRequest().body)
    }

    @Test fun keepAliveIsBareAndRegular() {
        val b = Bench()
        b.toStreaming()
        repeat(5) {
            b.advance(10_000)
            val m16 = b.nextRequest()
            assertEquals("GET_PARAMETER rtsp://localhost/wfd1.0", "${m16.method} ${m16.uri}")
            assertEquals("12345678", m16.headers["Session"])
            assertNull(m16.headers["Content-Length"])
            // Any status proves the sink is alive.
            b.answer(m16, status = 454)
        }
        assertNull(b.ended)
    }

    @Test fun silentSinkIsDroppedAfterTheSessionTimeout() {
        val b = Bench()
        b.toStreaming()
        b.advance(29_500)
        assertNull(b.ended)
        b.advance(500)
        assertEquals(EndReason.Failed("the receiver stopped responding"), b.ended)
    }

    @Test fun namesTheStepThatStalled() {
        val b = Bench()
        b.toM3()
        b.advance(20_000)
        assertEquals(EndReason.Failed("the receiver did not answer M3"), b.ended)
    }

    @Test fun idrRequestPauseAndResume() {
        val b = Bench()
        b.toStreaming()
        b.ask("SET_PARAMETER", "rtsp://localhost/wfd1.0", body = "wfd_idr_request\r\n")
        assertEquals(200, b.nextResponse().status)
        b.ask("PAUSE"); b.nextResponse()
        b.ask("PLAY"); b.nextResponse()
        assertEquals(listOf("idr", "pause", "play"), b.events.takeLast(3))
    }

    @Test fun teardownIsTriggeredAndWaitsForTheSink() {
        val b = Bench()
        b.toStreaming()
        b.session.requestTeardown()
        assertEquals("wfd_trigger_method: TEARDOWN\r\n", b.nextRequest().body)
        assertNull(b.ended)
        b.ask("TEARDOWN")
        assertEquals(200, b.nextResponse().status)
        assertEquals(EndReason.Normal("stopped"), b.ended)
    }

    @Test fun teardownDoesNotWaitForever() {
        val b = Bench()
        b.toStreaming()
        b.session.requestTeardown()
        b.advance(2_000)
        assertEquals(EndReason.Normal("stopped"), b.ended)
    }

    @Test fun tellsALostConnectionFromAClosedOne() {
        val closed = Bench()
        closed.toStreaming()
        closed.session.onDisconnected(null)
        assertEquals(EndReason.Normal("the receiver closed the connection"), closed.ended)

        val lost = Bench()
        lost.toStreaming()
        lost.session.onDisconnected("Connection reset")
        assertEquals(EndReason.Failed("the connection to the receiver was lost"), lost.ended)

        val stopping = Bench()
        stopping.toStreaming()
        stopping.session.requestTeardown()
        stopping.session.onDisconnected("Connection reset")
        assertEquals(EndReason.Normal("stopped"), stopping.ended)
    }

    @Test fun reportsWhyWindowsHungUp() {
        val b = Bench()
        b.toStreaming()
        b.ask("TEARDOWN", body = "microsoft_teardown_reason: C00D36F0 bad stream\r\n")
        assertEquals(EndReason.Normal("ended by the receiver (C00D36F0 bad stream)"), b.ended)
    }

    @Test fun failsClearlyWithoutAnRtpPort() {
        val b = Bench()
        b.answer(b.toM3(), body = "wfd_video_formats: none\r\n")
        assertTrue((b.ended as EndReason.Failed).detail.startsWith("the receiver sent no usable RTP port"))
    }

    @Test fun readerHandlesCoalescedAndSplitMessages() {
        val wire = "\r\nRTSP/1.0 200 OK\r\ncseq: 1\r\n\r\nSET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0\r\nCSeq: 5\r\nContent-Length: 17\r\n\r\nwfd_idr_request\r\nOPTIONS * RTSP/1.0\nCSeq: 6\n\n"
        // One byte per read is the worst split TCP can produce.
        val trickle = object : java.io.FilterInputStream(wire.toByteArray().inputStream()) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(1, len))
        }
        val reader = RtspReader(trickle)
        assertEquals(1, (reader.next() as RtspResponse).cseq)
        assertEquals("wfd_idr_request\r\n", reader.next()!!.body)
        assertEquals("OPTIONS", (reader.next() as RtspRequest).method)
        assertNull(reader.next())
    }

    @Test fun readerRejectsHostileInput() {
        fun read(text: String) = RtspReader(text.toByteArray().inputStream()).next()
        assertThrows(EOFException::class.java) { read("OPTIONS * RTSP/1.0\r\nCSeq") }
        assertThrows(EOFException::class.java) { read("X * RTSP/1.0\r\nContent-Length: 10\r\n\r\nabc") }
        assertThrows(IOException::class.java) { read("X * RTSP/1.0\r\nContent-Length: 99999999\r\n\r\n") }
        assertThrows(IOException::class.java) { read("X * RTSP/1.0\r\nContent-Length: -5\r\n\r\n") }
        assertThrows(IOException::class.java) { read("A".repeat(100_000)) }
        assertThrows(IOException::class.java) { read("nonsense\r\n\r\n") }
    }

    private companion object {
        const val CAPABILITIES =
            "wfd_audio_codecs: LPCM 00000003 00, AAC 00000001 00\r\n" +
                "wfd_video_formats: 40 00 02 04 0001DEFF 053C7FFF 00000FFF 00 0000 0000 11 none none, 01 04 0001DEFF 053C7FFF 00000FFF 00 0000 0000 11 none none\r\n" +
                "wfd_client_rtp_ports: RTP/AVP/UDP;unicast 19000 0 mode=play\r\n"
    }
}
