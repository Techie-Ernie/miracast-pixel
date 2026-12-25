package org.miracastbridge.core.rtp

import org.miracastbridge.core.h264.AnnexB
import org.miracastbridge.core.ts.TsMuxer
import org.miracastbridge.core.wfd.AudioSelection
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Turns encoded frames into a Miracast media stream: MPEG-TS over RTP over UDP, paced.
 *
 * One thread does all multiplexing and sending, so the PCR always reflects the moment of transmission and
 * the encoder threads never block on the network.
 */
class MediaStreamer(
    localAddress: InetAddress,
    private val receiver: InetSocketAddress,
    audio: AudioSelection,
    videoBitrate: Int,
    private val clockUs: () -> Long,
    prepare: (DatagramSocket) -> Unit = {},
    private val onNeedKeyFrame: () -> Unit,
    private val onError: (IOException) -> Unit,
) : Closeable {

    private class Sample(val video: Boolean, val data: ByteArray, val captureUs: Long, val keyFrame: Boolean)

    // Bound to the session's own address so packets leave through the right interface.
    private val socket = DatagramSocket(InetSocketAddress(localAddress, 0)).apply {
        sendBufferSize = SEND_BUFFER_BYTES
        trafficClass = DSCP_CS5
        prepare(this)
    }
    private val queue = LinkedBlockingQueue<Sample>()
    // Baseline level 3.1 until the first SPS says otherwise.
    private val muxer = TsMuxer(audio, byteArrayOf(66, 0xC0.toByte(), 31))
    private val rtp = RtpPacketizer(ssrc = Random.nextInt(), sequence = Random.nextInt(0x10000))
    private val paceBitsPerSecond = maxOf(videoBitrate.toLong() * 4, MIN_PACE_BPS)

    @Volatile private var running = true
    @Volatile private var paused = true
    private var waitingForKeyFrame = true
    private var nextSendNs = 0L
    private var consecutiveErrors = 0

    @Volatile var datagramsSent = 0L
        private set
    @Volatile var bytesSent = 0L
        private set

    val localPort: Int get() = socket.localPort

    private val sender = thread(name = "media-sender", start = false) { run() }.apply { priority = Thread.MAX_PRIORITY }

    /** Starts or resumes sending. The receiver gets nothing until the next key frame. */
    fun play() {
        queue.clear()
        paused = false
        if (sender.state == Thread.State.NEW) sender.start()
        onNeedKeyFrame()
    }

    fun pause() {
        paused = true
        queue.clear()
    }

    /** @param accessUnit output of [AnnexB.prepareAccessUnit]. */
    fun sendVideo(accessUnit: ByteArray, captureUs: Long, keyFrame: Boolean) =
        offer(Sample(video = true, accessUnit, captureUs, keyFrame))

    /** @param payload one ADTS frame or one LPCM block. */
    fun sendAudio(payload: ByteArray, captureUs: Long) = offer(Sample(video = false, payload, captureUs, keyFrame = false))

    private fun offer(sample: Sample) {
        if (running && !paused) queue.offer(sample)
    }

    private fun run() {
        while (running) {
            val sample = try {
                queue.poll(TsMuxer.PSI_INTERVAL_US, TimeUnit.MICROSECONDS)
            } catch (_: InterruptedException) {
                break
            }
            if (paused) {
                waitingForKeyFrame = true
                continue
            }
            if (sample == null) {
                // PAT, PMT and PCR keep flowing even when nothing is encoded (WFD v2.1 App. D.4.2).
                if (!waitingForKeyFrame) transmit(muxer.idle(clockUs()))
                continue
            }
            if (queue.size > MAX_BACKLOG) {
                // The link cannot keep up. Start afresh from a key frame instead of building up delay.
                queue.clear()
                waitingForKeyFrame = true
                onNeedKeyFrame()
                continue
            }
            // Audio waits too, so the first thing on the wire is PAT, PMT, then the IDR.
            if (waitingForKeyFrame && !sample.keyFrame) continue
            waitingForKeyFrame = false

            val now = clockUs()
            val pts = maxOf(sample.captureUs + PLAYOUT_DELAY_US, now + MIN_LEAD_US)
            transmit(
                if (sample.video) {
                    muxer.video(sample.data, pts, now, if (sample.keyFrame) AnnexB.profileBytes(sample.data) else null)
                } else {
                    muxer.audio(sample.data, pts, now)
                },
            )
        }
    }

    private fun transmit(ts: ByteArray) {
        if (ts.isEmpty()) return
        for (datagram in rtp.packetize(ts, clockUs())) {
            if (!running) return
            pace(datagram.size)
            try {
                socket.send(DatagramPacket(datagram, datagram.size, receiver))
                consecutiveErrors = 0
                datagramsSent++
                bytesSent += datagram.size
            } catch (e: IOException) {
                // Single failures happen while Wi-Fi roams; a run of them means the link is gone.
                if (running && ++consecutiveErrors == MAX_CONSECUTIVE_ERRORS) {
                    running = false
                    onError(e)
                }
            }
        }
    }

    /** Spreads key frames out instead of dumping a hundred datagrams into the Wi-Fi queue at once. */
    private fun pace(bytes: Int) {
        val now = System.nanoTime()
        if (nextSendNs < now) nextSendNs = now
        val wait = nextSendNs - now
        if (wait > PACE_GRANULARITY_NS) LockSupport.parkNanos(wait)
        nextSendNs += bytes * 8 * 1_000_000_000L / paceBitsPerSecond
    }

    override fun close() {
        running = false
        sender.interrupt()
        socket.close()
    }

    companion object {
        /** How far after capture a frame is due on the receiver. Covers encoding, pacing and Wi-Fi jitter. */
        const val PLAYOUT_DELAY_US = 100_000L
        /** Never hand the receiver a frame that is already late. */
        private const val MIN_LEAD_US = 10_000L

        private const val MAX_BACKLOG = 120
        private const val MAX_CONSECUTIVE_ERRORS = 200
        private const val SEND_BUFFER_BYTES = 512 * 1024
        private const val MIN_PACE_BPS = 30_000_000L
        private const val PACE_GRANULARITY_NS = 1_000_000L
        /** Maps to the Wi-Fi video access category. */
        private const val DSCP_CS5 = 0xA0
    }
}
