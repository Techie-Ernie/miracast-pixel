package org.miracastbridge.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.miracastbridge.CastLog
import org.miracastbridge.core.mice.MiceMessage
import java.net.Inet4Address
import java.net.InetSocketAddress

/** Finds receivers that announce Miracast over Infrastructure with mDNS. Use from the main thread. */
class LanDiscovery(context: Context, private val onChanged: () -> Unit) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val multicastLock = context.getSystemService(WifiManager::class.java)
        .createMulticastLock("lan-discovery").apply { setReferenceCounted(false) }

    private val found = sortedMapOf<String, Receiver.Lan>()
    private val toResolve = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var listener: NsdManager.DiscoveryListener? = null

    val receivers: List<Receiver.Lan> get() = found.values.toList()

    fun start() {
        if (listener != null) return
        found.clear()
        multicastLock.acquire()
        listener = Listener().also { nsd.discoverServices(MiceMessage.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, it) }
    }

    fun stop() {
        try {
            listener?.let(nsd::stopServiceDiscovery)
        } catch (_: IllegalArgumentException) {
            // It never started.
        }
        listener = null
        toResolve.clear()
        multicastLock.release()
    }

    private inner class Listener : NsdManager.DiscoveryListener {
        /** Callbacks arrive on NsdManager's own thread and may still come after [stop]. */
        private fun ifCurrent(action: () -> Unit) { main.post { if (listener === this) action() } }

        override fun onServiceFound(service: NsdServiceInfo) = ifCurrent { toResolve += service; resolveNext() }
        override fun onServiceLost(service: NsdServiceInfo) = ifCurrent { if (found.remove(service.serviceName) != null) onChanged() }
        override fun onDiscoveryStarted(serviceType: String) = Unit
        override fun onDiscoveryStopped(serviceType: String) = Unit
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = ifCurrent {
            CastLog.add("LAN discovery failed to start (error $errorCode)")
            listener = null
        }
    }

    /** One at a time: older versions fail concurrent resolves. */
    @Suppress("DEPRECATION") // The replacement only exists from Android 14.
    private fun resolveNext() {
        if (resolving) return
        val service = toResolve.removeFirstOrNull() ?: return
        resolving = true
        nsd.resolveService(service, object : NsdManager.ResolveListener {
            override fun onServiceResolved(info: NsdServiceInfo) = done {
                val address = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses.firstOrNull { it is Inet4Address } else info.host as? Inet4Address
                if (address != null && listener != null) {
                    found[service.serviceName] = Receiver.Lan(service.serviceName, InetSocketAddress(address, info.port))
                    onChanged()
                }
            }

            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = done {
                CastLog.add("Could not resolve ${info.serviceName} (error $errorCode)")
            }

            private fun done(action: () -> Unit) {
                main.post {
                    resolving = false
                    action()
                    resolveNext()
                }
            }
        })
    }
}
