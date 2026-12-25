package org.miracastbridge.core.mice

import java.io.Closeable
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * The control connection to a receiver's port 7250. It has to stay open for the whole session: the receiver
 * must end the session when it drops ([MS-MICE] §3.1.7).
 */
class MiceClient(
    private val friendlyName: String,
    private val sourceId: ByteArray,
    private val onLog: (String) -> Unit = {},
) : Closeable {
    private val socket = Socket()
    @Volatile private var closed = false

    /** The phone's address on the route to the receiver. Valid after [announce]. */
    val localAddress get() = socket.localAddress!!
    val isConnected get() = socket.isConnected

    /**
     * Connects and announces that RTSP is listening on [rtspPort]; the receiver then connects back.
     *
     * @param prepare runs before connecting, for example to pin the socket to the Wi-Fi network.
     * @param onEnded called at most once, on a background thread, if the receiver ends the session.
     */
    @Throws(IOException::class)
    fun announce(receiver: InetSocketAddress, rtspPort: Int, prepare: (Socket) -> Unit = {}, onEnded: (String) -> Unit) {
        prepare(socket)
        socket.tcpNoDelay = true
        socket.connect(receiver, CONNECT_TIMEOUT_MS)
        socket.getOutputStream().write(MiceMessage.sourceReady(friendlyName, rtspPort, sourceId).toBytes())
        onLog("MICE: SOURCE_READY sent to $receiver, RTSP port $rtspPort")
        thread(name = "mice-reader", isDaemon = true) {
            val reason = try {
                generateSequence { MiceMessage.read(socket.getInputStream()) }
                    .onEach { onLog("MICE: received command ${it.command}") }
                    .firstOrNull { it.command == MiceMessage.STOP_PROJECTION }
                    ?.let { "the receiver stopped the projection" }
                    ?: "the receiver closed the control connection"
            } catch (e: IOException) {
                "the control connection failed: ${e.message}"
            }
            if (!closed) onEnded(reason)
        }
    }

    /** Tells the receiver to stop, so it does not keep showing the last frame, and disconnects. */
    override fun close() {
        if (closed) return
        closed = true
        socket.use {
            if (!it.isConnected || it.isClosed) return
            try {
                it.getOutputStream().write(MiceMessage.stopProjection(friendlyName, sourceId).toBytes())
                // Half-close so the message is delivered instead of being discarded by a reset.
                it.shutdownOutput()
            } catch (_: IOException) {
                // The receiver is already gone.
            }
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5_000

        /** Some TVs refuse port 7250 for a few seconds after a previous session. */
        private val RETRY_DELAYS_MS = longArrayOf(500, 1_000, 2_000, 3_000)

        /** Runs [attempt] again after the receiver actively refused the connection. */
        fun <T> retryWhileRefused(sleep: (Long) -> Unit = Thread::sleep, attempt: () -> T): T {
            for (delay in RETRY_DELAYS_MS) {
                try {
                    return attempt()
                } catch (_: ConnectException) {
                    sleep(delay)
                }
            }
            return attempt()
        }
    }
}
