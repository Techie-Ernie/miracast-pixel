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
class LanDiscovery(private val context: Context, private val onChanged: () -> Unit) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val multicastLock = context.getSystemService(WifiManager::class.java)
        .createMulticastLock("lan-discovery").apply { setReferenceCounted(false) }

    private val found = sortedMapOf<String, Receiver.Lan>()
    private val toResolve = ArrayDeque<NsdServiceInfo>()
    private var resolving: Resolve? = null
    private var resolver = newResolver()
    private var listener: NsdManager.DiscoveryListener? = null

    /** Not the shared instance: before Android 14, a resolve that hangs can only be left behind together with its manager. */
    private fun newResolver() = context.createAttributionContext(null).getSystemService(NsdManager::class.java)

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
        resolving?.abandon()
        resolving = null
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
    private fun resolveNext() {
        if (resolving != null) return
        val service = toResolve.removeFirstOrNull() ?: return
        resolving = Resolve(service).also { it.start() }
    }

    @Suppress("DEPRECATION") // The replacement only exists from Android 14.
    private inner class Resolve(private val service: NsdServiceInfo) : NsdManager.ResolveListener {
        fun start() {
            resolver.resolveService(service, this)
            main.postDelayed({ ifCurrent { CastLog.add("${service.serviceName} does not say where it is"); abandon() } }, RESOLVE_MS)
        }

        override fun onServiceResolved(info: NsdServiceInfo) { main.post { ifCurrent {
            val address = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses.firstOrNull { it is Inet4Address } else info.host as? Inet4Address
            if (address != null) {
                found[service.serviceName] = Receiver.Lan(service.serviceName, InetSocketAddress(address, info.port))
                onChanged()
            }
        } } }

        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) { main.post { ifCurrent {
            CastLog.add("Could not resolve ${info.serviceName} (error $errorCode)")
        } } }

        private fun ifCurrent(action: () -> Unit) {
            if (resolving !== this) return
            resolving = null
            action()
            resolveNext()
        }

        /** Android has no timeout for this, and a resolve that never ends blocks all that come after it. */
        fun abandon() {
            if (Build.VERSION.SDK_INT >= 34) {
                try {
                    resolver.stopServiceResolution(this)
                } catch (_: IllegalArgumentException) {
                    // It has just finished.
                }
            } else {
                resolver = newResolver()
            }
        }
    }

    private companion object {
        const val RESOLVE_MS = 5_000L
    }
}
