package org.miracastbridge.cast

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import org.miracastbridge.App
import org.miracastbridge.CastLog
import org.miracastbridge.cast.CastState.Step
import org.miracastbridge.core.mice.MiceClient
import org.miracastbridge.core.rtp.MediaStreamer
import org.miracastbridge.core.rtsp.NegotiatedFormat
import org.miracastbridge.core.rtsp.SourceController
import org.miracastbridge.core.rtsp.WfdSourceSession
import org.miracastbridge.core.wfd.AudioSelection
import org.miracastbridge.core.wfd.VideoMode
import org.miracastbridge.core.wfd.WfdParameters
import org.miracastbridge.discovery.Receiver
import org.miracastbridge.media.AudioStreamer
import org.miracastbridge.media.ScreenRenderer
import org.miracastbridge.media.VideoEncoder
import java.io.IOException
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * One cast from start to end: reach the receiver, let it connect back, negotiate, stream, clean up.
 *
 * @param onState and [onFinished] are called on the main thread. [onFinished] is called exactly once, with a
 *   message if the user should be told why.
 */
class CastSession(
    private val app: App,
    private val projection: MediaProjection,
    private val receiver: Receiver,
    private val options: CastOptions,
    private val onState: (CastState) -> Unit,
    private val onFinished: (String?) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val finished = AtomicBoolean()

    @Volatile private var server: ServerSocket? = null
    @Volatile private var mice: MiceClient? = null
    @Volatile private var controller: SourceController? = null

    /** Who we talk to, once the receiver has opened its RTSP connection. */
    private class Link(val rtsp: Socket, val localAddress: InetAddress, val receiverAddress: InetAddress, val network: Network?)

    fun start() {
        CastLog.add("Casting to $receiver with $options")
        report(Step.REACHING_RECEIVER)
        thread(name = "cast-connect") {
            try {
                val link = when (receiver) {
                    is Receiver.Lan -> reachOverLan(receiver)
                    is Receiver.WifiDirect -> reachOverWifiDirect(receiver)
                }
                report(Step.NEGOTIATING)
                controller = SourceController(link.rtsp, link.localAddress, options.quality.preference, options.audio, Pipeline(link))
                    .also { it.start() }
                if (finished.get()) controller?.close()
            } catch (e: Exception) {
                finish(describe(e))
            }
        }
    }

    /** Ends the session the polite way if there is one, so the receiver does not freeze on the last frame. */
    fun stop() {
        controller?.close() ?: finish(null)
    }

    // ---- Reaching the receiver ----

    private fun reachOverLan(lan: Receiver.Lan): Link {
        val address = lan.address.let { if (it.isUnresolved) InetSocketAddress(it.hostString, it.port) else it }
        if (address.isUnresolved) throw IOException("There is no device called ${address.hostString} on this network")
        // The port is announced to the receiver, so any free one will do.
        val server = listen(WfdParameters.DEFAULT_CONTROL_PORT, orAnyPort = true)
        val network = wifiNetwork()
        val mice = MiceClient.retryWhileRefused {
            val client = MiceClient(deviceName(), Random.nextBytes(16), CastLog::add)
            mice = client
            if (finished.get()) throw IOException("cancelled")
            client.announce(address, server.localPort, prepare = { network?.bindSocket(it) }) { reason ->
                // Usually the RTSP session has already ended by itself. If not, this is the reason.
                main.postDelayed({ finish(reason) }, CONTROL_LOSS_GRACE_MS)
            }
            client
        }
        report(Step.WAITING_FOR_RECEIVER)
        val socket = accept(server, LAN_CONNECT_BACK_MS) { it.inetAddress == address.address }
        return Link(socket, mice.localAddress, address.address, network)
    }

    private fun reachOverWifiDirect(target: Receiver.WifiDirect): Link {
        // AOSP: these dongles ignore the port announced by the source.
        val broadcom = target.name.startsWith("DIRECT-") && target.name.endsWith("Broadcom")
        // Listening starts before the group exists, because some receivers connect within milliseconds.
        val server = listen(if (broadcom) 8554 else WfdParameters.DEFAULT_CONTROL_PORT, orAnyPort = false)
        val joined = CompletableFuture<InetAddress>()
        main.post {
            app.p2p.connect(target) { finish("The Wi-Fi Direct connection was lost") }
                .whenComplete { address, problem -> if (problem != null) joined.completeExceptionally(problem) else joined.complete(address) }
        }
        val local = joined.get(P2P_CONNECT_MS, TimeUnit.MILLISECONDS)
        report(Step.WAITING_FOR_RECEIVER)
        // Only the receiver is in the group with us, so arriving on the group's address identifies it.
        val socket = accept(server, P2P_CONNECT_BACK_MS) { it.localAddress == local }
        return Link(socket, local, socket.inetAddress, network = null)
    }

    private fun listen(port: Int, orAnyPort: Boolean): ServerSocket {
        val socket = ServerSocket()
        socket.reuseAddress = true
        try {
            socket.bind(InetSocketAddress(port))
        } catch (e: BindException) {
            if (!orAnyPort) throw IOException("Another app is using the Miracast port $port", e)
            socket.bind(InetSocketAddress(0))
        }
        server = socket
        return socket
    }

    /**
     * Whoever gets through here sees the screen, so connections from anyone but the chosen receiver are
     * dropped.
     */
    private fun accept(server: ServerSocket, timeoutMs: Long, isReceiver: (Socket) -> Boolean): Socket {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            server.soTimeout = ((deadline - System.nanoTime()) / 1_000_000).toInt()
                .also { if (it <= 0) throw SocketTimeoutException() }
            val socket = server.accept()
            if (isReceiver(socket)) {
                CastLog.add("Receiver connected from ${socket.inetAddress.hostAddress}")
                server.close()
                return socket
            }
            CastLog.add("Rejected a connection from ${socket.inetAddress.hostAddress}")
            socket.close()
        }
    }

    /** Keeps the LAN route off a VPN or mobile data. */
    @Suppress("DEPRECATION") // The callback API has no way to ask for what is connected right now.
    private fun wifiNetwork(): Network? {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        fun on(transport: Int) = manager.allNetworks.firstOrNull { network ->
            manager.getNetworkCapabilities(network)?.let {
                it.hasTransport(transport) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            } == true
        }
        return on(NetworkCapabilities.TRANSPORT_WIFI) ?: on(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun deviceName(): String = Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME) ?: android.os.Build.MODEL

    // ---- Streaming ----

    /** Builds the media chain as the negotiation progresses. All calls come from the session's thread. */
    private inner class Pipeline(private val link: Link) : WfdSourceSession.Listener {
        private lateinit var format: NegotiatedFormat
        private lateinit var encoder: VideoEncoder
        private lateinit var renderer: ScreenRenderer
        private var display: VirtualDisplay? = null
        private var audio: AudioStreamer? = null
        @Volatile private var media: MediaStreamer? = null

        override fun onLog(line: String) = CastLog.add(line)

        override fun onNegotiated(format: NegotiatedFormat) {
            this.format = format
            val mode = format.video.mode
            encoder = VideoEncoder(
                format.video, bitrateFor(mode), if (format.sinkRequestsIdr) KEY_FRAMES_ON_REQUEST_S else KEY_FRAMES_S,
                onFrame = { unit, timeUs, key -> media?.sendVideo(unit, timeUs, key) },
                onError = { fail("The video encoder failed", it) },
            )
            renderer = ScreenRenderer(encoder.input, mode.width, mode.height, mode.fps) { fail("Drawing the screen failed", it) }
            // The display has the TV's shape; Android fits the phone's picture into it, also after rotation.
            display = projection.createVirtualDisplay(
                "Miracast", mode.width, mode.height, DisplayMetrics.DENSITY_XHIGH,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, renderer.input, null, null,
            )
        }

        override fun onSetup(clientRtpPort: Int): Int {
            val streamer = MediaStreamer(
                link.localAddress, InetSocketAddress(link.receiverAddress, clientRtpPort), format.audio, bitrateFor(format.video.mode),
                clockUs = { System.nanoTime() / 1000 },
                prepare = { link.network?.bindSocket(it) },
                onNeedKeyFrame = { encoder.requestKeyFrame() },
                onError = { fail("Sending to the receiver failed", it) },
            )
            media = streamer
            return streamer.localPort
        }

        override fun onPlay() {
            if (format.audio != AudioSelection.NONE && audio == null) {
                audio = AudioStreamer(projection, format.audio) { payload, timeUs -> media?.sendAudio(payload, timeUs) }
            }
            media!!.play()
            setState(CastState.Casting(receiver.name, "${format.video.mode.width}×${format.video.mode.height}, ${format.video.mode.fps} fps"))
        }

        override fun onPause() = media!!.pause()
        override fun onIdrRequest() = encoder.requestKeyFrame()

        override fun onEnded(reason: WfdSourceSession.EndReason) {
            media?.let { CastLog.add("Sent ${it.datagramsSent} datagrams, ${it.bytesSent / 1000} kB") }
            if (::renderer.isInitialized) CastLog.add("Drew ${renderer.framesDrawn} frames, skipped ${renderer.framesSkipped}, encoded ${encoder.framesEncoded}")
            audio?.close()
            display?.release()
            if (::renderer.isInitialized) renderer.close()
            if (::encoder.isInitialized) encoder.close()
            media?.close()
            finish(
                when (reason) {
                    is WfdSourceSession.EndReason.Failed -> reason.detail.replaceFirstChar(Char::uppercase)
                    is WfdSourceSession.EndReason.Normal -> null.also { CastLog.add("Session over: ${reason.detail}") }
                },
            )
        }

        private fun fail(what: String, cause: Exception) {
            CastLog.add("$what: $cause")
            controller?.close()
        }
    }

    // ---- Ending ----

    private fun finish(message: String?) {
        if (!finished.compareAndSet(false, true)) return
        CastLog.add("Finished: ${message ?: "normally"}")
        // Closing sockets is network I/O.
        thread(name = "cast-cleanup") {
            controller?.close()
            mice?.close()
            server?.close()
            main.post {
                if (receiver is Receiver.WifiDirect) app.p2p.disconnect()
                projection.stop()
                onFinished(message)
            }
        }
    }

    private fun report(step: Step) = setState(CastState.Connecting(receiver.name, step))
    private fun setState(state: CastState) { main.post { if (!finished.get()) onState(state) } }

    private fun describe(problem: Exception): String? {
        CastLog.add("Could not connect: $problem")
        val cause = if (problem is ExecutionException) problem.cause ?: problem else problem
        return when {
            finished.get() -> null
            cause is TimeoutException -> "${receiver.name} did not answer the Wi-Fi Direct invitation"
            cause is SocketTimeoutException && server?.isClosed == false && mice?.isConnected != false ->
                "${receiver.name} never opened the connection. Check whether it is asking for permission to be cast to"
            // Covers "refused", "no route" and connect timeouts. The log has the details.
            cause is SocketException || cause is SocketTimeoutException ->
                "Could not reach ${receiver.name}. Check that it is on the same network and ready for screen mirroring"
            else -> "Could not connect to ${receiver.name}: ${cause.message}"
        }
    }

    private companion object {
        const val LAN_CONNECT_BACK_MS = 30_000L
        const val P2P_CONNECT_MS = 60_000L
        const val P2P_CONNECT_BACK_MS = 60_000L
        const val CONTROL_LOSS_GRACE_MS = 2_000L
        const val KEY_FRAMES_S = 2
        const val KEY_FRAMES_ON_REQUEST_S = 10

        /** About 0.13 bits per pixel, within what every Wi-Fi Direct link sustains. */
        fun bitrateFor(mode: VideoMode): Int =
            (mode.width.toLong() * mode.height * mode.fps * 13 / 100).coerceIn(2_000_000, 14_000_000).toInt()
    }
}
