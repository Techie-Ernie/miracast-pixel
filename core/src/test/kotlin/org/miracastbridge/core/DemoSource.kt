package org.miracastbridge.core

import org.miracastbridge.core.h264.AnnexB
import org.miracastbridge.core.mice.MiceClient
import org.miracastbridge.core.mice.MiceMessage
import org.miracastbridge.core.rtp.MediaStreamer
import org.miracastbridge.core.rtsp.NegotiatedFormat
import org.miracastbridge.core.rtsp.SourceController
import org.miracastbridge.core.rtsp.WfdSourceSession
import org.miracastbridge.core.ts.LpcmPacker
import org.miracastbridge.core.wfd.AudioSelection
import org.miracastbridge.core.wfd.VideoPreference
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.system.exitProcess

/**
 * Casts a file from a PC, using the same protocol code as the app:
 *
 *     ./gradlew :core:demoSource --args="<receiver ip[:port]> <video.h264> <fps> [seconds]"
 *
 * The file must be a raw H.264 stream without B-frames in a format the receiver supports. A 440 Hz tone is
 * sent when the receiver takes LPCM (this tool has no AAC encoder).
 */
fun main(args: Array<String>) {
    val (host, port) = args[0].split(':').let { it[0] to (it.getOrNull(1)?.toInt() ?: MiceMessage.PORT) }
    val frames = splitAccessUnits(File(args[1]).readBytes())
    val fps = args[2].toInt()
    val seconds = args.getOrNull(3)?.toLong() ?: 30
    val clock = { System.nanoTime() / 1000 }
    val done = CountDownLatch(1)
    var failed = false

    val server = ServerSocket(0)
    val mice = MiceClient("PC demo source", Random.nextBytes(16), ::println)
    mice.announce(InetSocketAddress(host, port), server.localPort) { println("MICE: $it") }
    server.soTimeout = 30_000
    val socket = server.accept()
    println("RTSP connection from ${socket.inetAddress}")

    lateinit var controller: SourceController
    controller = SourceController(socket, mice.localAddress, VideoPreference(), audioWanted = true, object : WfdSourceSession.Listener {
        private lateinit var format: NegotiatedFormat
        private lateinit var media: MediaStreamer
        @Volatile private var rewind = false

        override fun onNegotiated(format: NegotiatedFormat) { this.format = format; println("NEGOTIATED ${format.video} ${format.audio}") }
        override fun onSetup(clientRtpPort: Int): Int {
            media = MediaStreamer(
                socket.localAddress, InetSocketAddress(socket.inetAddress, clientRtpPort), format.audio, 8_000_000, clock,
                onNeedKeyFrame = { rewind = true }, onError = { println("media error: $it") },
            )
            return media.localPort
        }
        override fun onPlay() {
            media.play()
            thread(isDaemon = true) { video() }
            if (format.audio == AudioSelection.LPCM) thread(isDaemon = true) { tone() }
            thread(isDaemon = true) { Thread.sleep(seconds * 1000); controller.close() }
        }
        override fun onPause() = media.pause()
        override fun onIdrRequest() { rewind = true }
        override fun onEnded(reason: WfdSourceSession.EndReason) {
            println("ENDED $reason, ${media.datagramsSent} datagrams")
            failed = reason is WfdSourceSession.EndReason.Failed
            media.close(); mice.close(); done.countDown()
        }
        override fun onLog(line: String) = println(line)

        private fun video() {
            var i = 0
            val start = clock()
            var n = 0L
            while (true) {
                if (rewind) { rewind = false; i = 0 }
                val unit = AnnexB.prepareAccessUnit(frames[i], null)
                media.sendVideo(unit, clock(), AnnexB.nals(unit).any { it.type == AnnexB.NAL_IDR })
                i = (i + 1) % frames.size
                val due = start + ++n * 1_000_000 / fps
                Thread.sleep(maxOf(0, (due - clock()) / 1000))
            }
        }

        private fun tone() {
            val packer = LpcmPacker()
            val start = clock()
            var n = 0L
            while (true) {
                val pcm = ByteArray(1920)
                for (s in 0 until 480) {
                    val v = (sin(2 * PI * 440 * (n * 480 + s) / 48_000) * 8000).toInt()
                    for (c in 0..1) { pcm[s * 4 + c * 2] = v.toByte(); pcm[s * 4 + c * 2 + 1] = (v shr 8).toByte() }
                }
                packer.push(pcm, pcm.size, start + n * 10_000) { block, t -> media.sendAudio(block, t) }
                n++
                Thread.sleep(maxOf(0, (start + n * 10_000 - clock()) / 1000))
            }
        }
    })
    controller.start()
    done.await()
    exitProcess(if (failed) 1 else 0)
}

private fun splitAccessUnits(stream: ByteArray): List<ByteArray> {
    val starts = AnnexB.nals(stream).filter { it.type == AnnexB.NAL_AUD }.map { it.offset - 4 }
    require(starts.isNotEmpty()) { "the stream needs access unit delimiters (ffmpeg: -x264-params aud=1)" }
    return starts.mapIndexed { i, from -> stream.copyOfRange(maxOf(from, 0), starts.getOrElse(i + 1) { stream.size }) }
}
