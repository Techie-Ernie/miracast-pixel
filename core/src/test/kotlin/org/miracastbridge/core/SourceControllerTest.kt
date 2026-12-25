package org.miracastbridge.core

import org.junit.Assert.assertTrue
import org.junit.Test
import org.miracastbridge.core.rtsp.NegotiatedFormat
import org.miracastbridge.core.rtsp.SourceController
import org.miracastbridge.core.rtsp.WfdSourceSession
import org.miracastbridge.core.wfd.VideoPreference
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class SourceControllerTest {
    /** The phone answers every request. If the receiver never reads the answers, the phone's writes get stuck. */
    @Test fun closesEvenIfTheReceiverFloodsItAndNeverReads() {
        val ended = CountDownLatch(1)
        val listener = object : WfdSourceSession.Listener {
            override fun onNegotiated(format: NegotiatedFormat) = Unit
            override fun onSetup(clientRtpPort: Int) = 0
            override fun onPlay() = Unit
            override fun onPause() = Unit
            override fun onIdrRequest() = Unit
            override fun onLog(line: String) = Unit
            override fun onEnded(reason: WfdSourceSession.EndReason) = ended.countDown()
        }
        val local = InetAddress.getLoopbackAddress()
        ServerSocket(0, 1, local).use { server ->
            // Small buffers, so that they are full at once.
            val sink = Socket().apply { receiveBufferSize = 4_096; connect(server.localSocketAddress) }
            val phone = server.accept().apply { sendBufferSize = 4_096 }
            val controller = SourceController(phone, local, VideoPreference(), true, listener)
            controller.start()
            val request = "GET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0\r\nCSeq: 1\r\n\r\n".repeat(1_000).toByteArray()
            thread(isDaemon = true) {
                try {
                    while (true) sink.getOutputStream().write(request)
                } catch (_: IOException) {
                    // The phone has hung up, as it should.
                }
            }
            Thread.sleep(1_500)
            controller.close()
            assertTrue(ended.await(8, TimeUnit.SECONDS))
            sink.close()
        }
    }
}
