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
import org.miracastbridge.core.net.P2pGroup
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
import java.net.DatagramSocket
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
import java.util.concurrent.atomic.AtomicReference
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

    /** Set before the session is asked to end: what to tell the user, if anything. */
    private val ending = AtomicReference<Ending?>()
    private class Ending(val message: String?)

    @Volatile private var server: ServerSocket? = null
    @Volatile private var mice: MiceClient? = null
    @Volatile private var controller: SourceController? = null

    /** Who we talk to, once the receiver has opened its RTSP connection. */
    private class Link(val rtsp: Socket, val localAddress: InetAddress, val receiverAddress: InetAddress, val network: Network?)

    fun start() {
        CastLog.add("Casting to ${receiver.name} over ${if (receiver is Receiver.Lan) "the network" else "Wi-Fi Direct"}, $options")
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
    fun stop(message: String? = null) {
        ending.compareAndSet(null, Ending(message))
        controller?.close() ?: finish(message)
    }

    // ---- Reaching the receiver ----

    private fun reachOverLan(lan: Receiver.Lan): Link {
        val address = lan.address.let { if (it.isUnresolved) InetSocketAddress(it.hostString, it.port) else it }
        if (address.isUnresolved) throw IOException("There is no device called ${address.hostString} on this network")
        // The port is announced to the receiver, so any free one will do.
        val server = listen(WfdParameters.DEFAULT_CONTROL_PORT, orAnyPort = true)
        val network = networkTo(address.address)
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
        val joined = CompletableFuture<P2pGroup>()
        main.post {
            app.p2p.connect(target) { finish("The Wi-Fi Direct connection was lost") }
                .whenComplete { group, problem -> if (problem != null) joined.completeExceptionally(problem) else joined.complete(group) }
        }
        val group = joined.get(P2P_CONNECT_MS, TimeUnit.MILLISECONDS)
        requireDirectRoute(setOf(group.localAddress), group.neighbour)
        report(Step.WAITING_FOR_RECEIVER)
        val socket = accept(server, P2P_CONNECT_BACK_MS) { it.localAddress == group.localAddress && group.isReceiver(it.inetAddress) }
        return Link(socket, group.localAddress, socket.inetAddress, network = null)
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
        // If the user cancelled in the meantime, the cleanup may have run before there was anything to close.
        if (finished.get()) {
            socket.close()
            throw IOException("cancelled")
        }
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

    /** The network to tie sockets to, so that they do not end up in a VPN or in mobile data. */
    private fun networkTo(receiver: InetAddress): Network? {
        val network = wifiNetwork() ?: return null
        try {
            DatagramSocket().use { network.bindSocket(it) }
            return network
        } catch (e: SocketException) {
            // Most VPNs do not let apps pass them by. That is fine if this one leaves the local network alone.
            CastLog.add("Cannot use the Wi-Fi network directly: $e")
            requireDirectRoute(connectivity.getLinkProperties(network)?.linkAddresses.orEmpty().map { it.address }, receiver)
            return null
        }
    }

    /** A VPN can swallow the receiver's connection and the picture without any error, so find out which way packets would go. */
    private fun requireDirectRoute(ownAddresses: Collection<InetAddress>, receiver: InetAddress) {
        // The route to a new Wi-Fi Direct group can appear a moment after the group itself.
        repeat(ROUTE_TRIES) {
            if (addressTowards(receiver) in ownAddresses) return
            Thread.sleep(ROUTE_POLL_MS)
        }
        CastLog.add("No direct route to ${receiver.hostAddress}")
        if (connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
            throw IOException("a VPN on this phone is in the way. Pause it, or exclude Miracast Bridge from it")
        }
    }

    /** The phone's address that packets to [receiver] would carry. Connecting a UDP socket sends nothing, it only looks up the route. */
    private fun addressTowards(receiver: InetAddress): InetAddress? = try {
        DatagramSocket().use { it.connect(InetSocketAddress(receiver, 9)); it.localAddress }
    } catch (_: SocketException) {
        null
    }

    private val connectivity get() = app.getSystemService(ConnectivityManager::class.java)

    @Suppress("DEPRECATION") // The callback API has no way to ask for what is connected right now.
    private fun wifiNetwork(): Network? {
        val manager = connectivity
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
            // Read first, because taking things apart below can cause errors of its own.
            val ending = ending.get()
            media?.let { CastLog.add("Sent ${it.datagramsSent} datagrams, ${it.bytesSent / 1000} kB, skipped ahead ${it.restarts} times") }
            if (::renderer.isInitialized) CastLog.add("Drew ${renderer.framesDrawn} frames, skipped ${renderer.framesSkipped}, encoded ${encoder.framesEncoded}")
            audio?.close()
            display?.release()
            if (::renderer.isInitialized) renderer.close()
            if (::encoder.isInitialized) encoder.close()
            media?.close()
            CastLog.add("Session over: $reason")
            finish(
                when {
                    ending != null -> ending.message
                    reason is WfdSourceSession.EndReason.Failed -> reason.detail.replaceFirstChar(Char::uppercase)
                    else -> null
                },
            )
        }

        private fun fail(what: String, cause: Exception) {
            CastLog.add("$what: $cause")
            stop(what)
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
        const val P2P_CONNECT_MS = 75_000L
        const val P2P_CONNECT_BACK_MS = 60_000L
        const val CONTROL_LOSS_GRACE_MS = 2_000L
        const val ROUTE_TRIES = 15
        const val ROUTE_POLL_MS = 200L
        const val KEY_FRAMES_S = 2
        const val KEY_FRAMES_ON_REQUEST_S = 10

        /** About 0.13 bits per pixel, within what every Wi-Fi Direct link sustains. */
        fun bitrateFor(mode: VideoMode): Int =
            (mode.width.toLong() * mode.height * mode.fps * 13 / 100).coerceIn(2_000_000, 14_000_000).toInt()
    }
}
