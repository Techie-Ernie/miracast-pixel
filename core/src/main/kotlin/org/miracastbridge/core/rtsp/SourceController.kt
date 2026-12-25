package org.miracastbridge.core.rtsp

import org.miracastbridge.core.wfd.VideoPreference
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Runs a [WfdSourceSession] over a receiver's RTSP connection.
 *
 * All session logic and all listener calls happen on one thread owned by this class.
 */
class SourceController(
    private val socket: Socket,
    /** The phone's address as the receiver knows it, for the presentation URL. */
    localAddress: InetAddress,
    preference: VideoPreference,
    audioWanted: Boolean,
    private val listener: WfdSourceSession.Listener,
) : Closeable {

    private val loop = Executors.newSingleThreadScheduledExecutor { Thread(it, "wfd-session") }

    private val session = WfdSourceSession(
        localAddress = if (localAddress is Inet4Address) localAddress.hostAddress!! else "[${localAddress.hostAddress}]",
        // Eight digits: some LG TVs reject long ids, and digits suit receivers that parse a number.
        sessionId = Random.nextInt(10_000_000, 100_000_000).toString(),
        preference = preference,
        audioWanted = audioWanted,
        nowMs = { System.nanoTime() / 1_000_000 },
        send = ::write,
        listener = object : WfdSourceSession.Listener by listener {
            override fun onEnded(reason: WfdSourceSession.EndReason) {
                loop.shutdown()
                socket.close()
                listener.onEnded(reason)
            }
        },
    )

    fun start() {
        socket.tcpNoDelay = true
        post { session.start() }
        loop.scheduleWithFixedDelay({ guarded { session.onTick() } }, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS)
        thread(name = "wfd-reader", isDaemon = true) {
            val detail = try {
                val reader = RtspReader(BufferedInputStream(socket.getInputStream()))
                while (true) {
                    val message = reader.next() ?: break
                    post { session.onMessage(message) }
                }
                null
            } catch (e: IOException) {
                e.message
            }
            post { session.onDisconnected(detail) }
        }
    }

    /** Ends the session politely. [WfdSourceSession.Listener.onEnded] follows within about two seconds. */
    override fun close() = post { session.requestTeardown() }

    private fun write(message: RtspMessage) {
        try {
            socket.getOutputStream().write(message.toBytes())
        } catch (e: IOException) {
            // Queued, not called: the session is in the middle of a transition.
            post { session.onDisconnected("could not send to the receiver: ${e.message}") }
        }
    }

    private fun post(action: () -> Unit) {
        try {
            loop.execute { guarded(action) }
        } catch (_: RejectedExecutionException) {
            // The session has ended.
        }
    }

    /** A bug or an encoder failure in a callback must end the session visibly, not kill the loop silently. */
    private fun guarded(action: () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            session.abort("internal error: $e")
        }
    }

    private companion object {
        const val TICK_MS = 500L
    }
}
