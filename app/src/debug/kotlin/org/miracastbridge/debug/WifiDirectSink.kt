package org.miracastbridge.debug

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.WifiP2pWfdInfo
import android.os.Handler
import android.os.Looper
import org.miracastbridge.privileged.PrivilegedContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Turns a second emulator into a Miracast TV, so that Wi-Fi Direct can be tested without hardware. It
 * announces a display and passes RTSP and RTP on to tools/fake_sink.py on the PC. See docs/TESTING.md.
 */
@SuppressLint("MissingPermission", "PrivateApi", "DiscouragedPrivateApi", "NewApi") // Runs with app_process as the shell user.
object WifiDirectSink {
    private const val RTSP_PORT = 7236
    private const val RELAY_PORT = 17236
    private const val RTP_PORT = 19000
    private const val HOST = "10.0.2.2"

    @Volatile private var group: WifiP2pGroup? = null

    @JvmStatic
    fun main(args: Array<String>) {
        @Suppress("DEPRECATION")
        Looper.prepareMainLooper()
        val activityThread = Class.forName("android.app.ActivityThread")
        val system = activityThread.getMethod("getSystemContext").invoke(activityThread.getMethod("systemMain").invoke(null)) as Context
        val context = PrivilegedContext(system)
        val manager = context.getSystemService(WifiP2pManager::class.java)
        val channel = manager.initialize(context, Looper.getMainLooper(), null)
        val info = WifiP2pWfdInfo().apply {
            isEnabled = true
            setDeviceType(WifiP2pWfdInfo.DEVICE_TYPE_PRIMARY_SINK)
            isSessionAvailable = true
            controlPort = RTSP_PORT
            maxThroughput = 50
        }
        manager.setWfdInfo(channel, info, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = println("Announcing a Miracast display")
            override fun onFailure(reason: Int) = println("Could not announce a display (reason $reason)")
        })
        val handler = Handler(Looper.getMainLooper())
        // Stay on one channel and wait to be found, as a TV does. Scanning works too, but then the phone rarely finds it.
        var listening = false
        fun poll() {
            manager.requestGroupInfo(channel) {
                if (it != null && group == null) println("Joined ${it.networkName} as ${if (it.isGroupOwner) "group owner" else "client"}")
                if (it == null && group != null) println("The group has ended")
                group = it
                if (it != null) listening = false
                else if (!listening) manager.startListening(channel, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() { listening = true; println("Listening") }
                    override fun onFailure(reason: Int) = println("Could not listen (reason $reason)")
                })
            }
            handler.postDelayed(::poll, 3_000)
        }
        poll()
        thread { relayRtp() }
        thread { relayRtsp() }
        Looper.loop()
    }

    private fun relayRtp() {
        val host = InetAddress.getByName(HOST)
        val packet = DatagramPacket(ByteArray(2048), 2048)
        val out = DatagramSocket()
        DatagramSocket(RTP_PORT).use {
            while (true) {
                packet.setData(packet.data, 0, packet.data.size)
                it.receive(packet)
                out.send(DatagramPacket(packet.data, packet.length, host, RTP_PORT))
            }
        }
    }

    /** Connects to the phone when the PC connects here. */
    private fun relayRtsp() {
        val server = ServerSocket(RELAY_PORT, 1, InetAddress.getLoopbackAddress())
        while (true) {
            val pc = server.accept()
            val phone = connectToPhone()
            println("Connected to ${phone.inetAddress.hostAddress}")
            thread { pump(pc, phone) }
            thread { pump(phone, pc) }
        }
    }

    private fun connectToPhone(): Socket {
        while (true) {
            phoneAddress()?.let { address ->
                try {
                    return Socket(address, RTSP_PORT)
                } catch (_: IOException) {
                    // It has no address yet, or is not listening yet.
                }
            }
            Thread.sleep(500)
        }
    }

    private fun phoneAddress(): String? {
        val group = group ?: return null
        if (!group.isGroupOwner) return "192.168.49.1" // Android's fixed address for a group owner.
        val neighbours = ProcessBuilder("ip", "-4", "neigh", "show", "dev", group.`interface`).start().inputStream.bufferedReader().readText()
        return Regex("(192\\.168\\.49\\.\\d+)").find(neighbours)?.value
    }

    private fun pump(from: Socket, to: Socket) {
        try {
            from.getInputStream().copyTo(to.getOutputStream())
        } catch (_: IOException) {
            // Closed by the other direction.
        }
        from.close()
        to.close()
    }
}
