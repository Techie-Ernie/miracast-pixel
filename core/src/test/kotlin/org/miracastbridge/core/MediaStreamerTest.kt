package org.miracastbridge.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.miracastbridge.core.rtp.MediaStreamer
import org.miracastbridge.core.wfd.AudioSelection
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Runs in real time over loopback. The capture times are made up, so the checks do not depend on the PC's speed. */
class MediaStreamerTest {
    private class Sent(val video: Boolean, val ptsUs: Long, val keyFrame: Boolean)

    private val local = InetAddress.getLoopbackAddress()
    private val receiver = DatagramSocket(InetSocketAddress(local, 0))
    private val keyFramesWanted = AtomicInteger()
    private val streamer = MediaStreamer(
        local, InetSocketAddress(local, receiver.localPort), AudioSelection.LPCM, 8_000_000,
        clockUs = ::now, onNeedKeyFrame = { keyFramesWanted.incrementAndGet() }, onError = { throw it },
    )

    private fun now() = System.nanoTime() / 1000
    private fun video(captureUs: Long, keyFrame: Boolean, size: Int = 2_000) {
        val type = if (keyFrame) "09F0 00000001 6742C01F 00000001 68CE3C80 00000001 65" else "09F0 00000001 41"
        streamer.sendVideo(hex("00000001 $type") + ByteArray(size) { 0x55 }, captureUs, keyFrame)
    }
    private fun audio(captureUs: Long) = streamer.sendAudio(ByteArray(1_924), captureUs)

    /** What has arrived so far: one entry for each start of a PES packet. */
    private val arrived = Collections.synchronizedList(mutableListOf<Sent>())
    private val reader = thread(isDaemon = true) {
        val packet = DatagramPacket(ByteArray(2_048), 2_048)
        while (true) {
            try {
                receiver.receive(packet)
            } catch (_: SocketException) {
                break
            }
            for (at in 12 until packet.length step 188) parse(packet.data.copyOfRange(at, at + 188).map { it.toInt() and 0xFF })
        }
    }

    private fun parse(ts: List<Int>) {
        val pid = ts[1] and 0x1F shl 8 or ts[2]
        if (ts[1] and 0x40 == 0 || pid != 0x1011 && pid != 0x1100) return
        val pes = 4 + if (ts[3] and 0x20 != 0) 1 + ts[4] else 0
        val pts = (ts[pes + 9] shr 1 and 7).toLong() shl 30 or (ts[pes + 10].toLong() shl 22) or
            ((ts[pes + 11] shr 1).toLong() shl 15) or (ts[pes + 12].toLong() shl 7) or (ts[pes + 13] shr 1).toLong()
        val nalTypes = ts.windowed(4).filter { it[0] == 0 && it[1] == 0 && it[2] == 1 }.map { it[3] and 0x1F }
        arrived += Sent(pid == 0x1011, pts * 100 / 9, 5 in nalTypes)
    }

    /** Ends the stream. The streamer never falls silent by itself, so give the last samples a moment to arrive. */
    private fun finish(): List<Sent> {
        Thread.sleep(400)
        streamer.close()
        receiver.close()
        reader.join()
        return arrived
    }

    private fun List<Sent>.audioSteps() = filter { !it.video }.map { it.ptsUs }.zipWithNext { a, b -> b - a }

    @Test fun aLargeKeyFrameDoesNotDisturbTheAudioTimes() {
        streamer.play()
        val start = now()
        video(start, keyFrame = true, size = 300_000) // About 75 ms on the wire.
        repeat(20) { audio(start - 60_000 + it * 10_000L) }
        val steps = finish().audioSteps()
        assertEquals(19, steps.size)
        // One step is allowed to be longer, where the common delay goes up. None may be shorter.
        assertTrue("$steps", steps.all { it > 9_900 } && steps.count { it > 10_100 } <= 1)
    }

    @Test fun waitsForAKeyFrameAfterAPauseHoweverShort() {
        streamer.play()
        video(now(), keyFrame = true)
        video(now(), keyFrame = false)
        Thread.sleep(20)
        streamer.pause()
        streamer.play()
        video(now(), keyFrame = false)
        Thread.sleep(150) // Later than the last one is due, so that time does not run backwards.
        video(now(), keyFrame = true)
        assertEquals(listOf(true, false, true), finish().map { it.keyFrame })
        assertEquals(2, keyFramesWanted.get())
    }

    @Test fun startsAfreshInsteadOfFallingBehind() {
        streamer.play()
        video(now(), keyFrame = true)
        video(now() - 1_500_000, keyFrame = false)
        video(now(), keyFrame = false)
        Thread.sleep(150)
        video(now(), keyFrame = true)
        assertEquals(listOf(true, true), finish().map { it.keyFrame })
    }

    @Test fun delayGoesBackDownAfterAnInterruption() {
        streamer.play()
        var captured = now()
        video(captured, keyFrame = true)
        var answered = keyFramesWanted.get()
        repeat(280) { i ->
            captured += 30_000
            if (i == 10) Thread.sleep(600) // The next frames arrive late and in a burst.
            while (now() < captured) Thread.sleep(1)
            val wanted = keyFramesWanted.get()
            video(captured, keyFrame = wanted != answered)
            answered = wanted
            // Sound takes longer to arrive than the picture.
            repeat(3) { audio(captured - 60_000 + it * 10_000) }
        }
        val (video, sound) = finish().partition { it.video }.toList().map { stream -> stream.map { it.ptsUs } }
        for (pts in listOf(video, sound)) {
            val steps = pts.zipWithNext { a, b -> b - a }
            assertTrue("$steps", steps.all { it > 0 })
            assertEquals("the delay goes up once", 1, steps.count { it > 300_000 })
        }
        assertEquals("and is back to normal", 100_000.0, (video.last() - captured).toDouble(), 1_000.0)
    }
}
