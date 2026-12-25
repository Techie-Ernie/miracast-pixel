package org.miracastbridge.discovery

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.NetworkInfo
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pDeviceList
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.WifiP2pWfdInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.miracastbridge.CastLog
import org.miracastbridge.core.net.P2pGroup
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * The app's Wi-Fi Direct connection. Use from the main thread.
 *
 * The connect sequence mirrors AOSP's WifiDisplayController, the part of the platform's own Miracast support
 * that still exists.
 *
 * Its channel stays open for the life of the process on purpose: the Wi-Fi service forgets that the phone is
 * a Wi-Fi Display source as soon as nobody uses Wi-Fi Direct any more.
 */
@SuppressLint("MissingPermission") // open() is only called with NEARBY_WIFI_DEVICES granted.
class P2pLink(
    private val context: Context,
    /** Wi-Fi Direct has been switched on. Source mode does not survive that. */
    private val onAvailable: () -> Unit,
    private val onChanged: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val manager: WifiP2pManager? =
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) context.getSystemService(WifiP2pManager::class.java) else null
    private var channel: WifiP2pManager.Channel? = null
    private var attempt: Attempt? = null

    val isSupported: Boolean get() = manager != null

    /** Whether Wi-Fi Direct is switched on. */
    var isAvailable = false
        private set

    /** Whether the phone currently announces itself as a Miracast source. */
    var isSourceMode = false
        private set
    var receivers: List<Receiver.WifiDirect> = emptyList()
        private set

    fun open() {
        if (channel != null || manager == null) return
        channel = manager.initialize(context, Looper.getMainLooper()) {
            CastLog.add("Wi-Fi Direct: the system closed the channel")
            channel = null
            isSourceMode = false
            onChanged()
        }
        context.registerReceiver(
            broadcasts,
            IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
            },
            Context.RECEIVER_NOT_EXPORTED,
        )
        refreshSourceMode()
    }

    fun discover() {
        val channel = channel ?: return
        if (attempt != null) return
        manager!!.discoverPeers(channel, listener("start discovery") {})
    }

    fun stopDiscovery() {
        if (attempt == null) channel?.let { manager!!.stopPeerDiscovery(it, null) }
    }

    fun refreshSourceMode() {
        val channel = channel ?: return
        manager!!.requestDeviceInfo(channel) { device -> updateSourceMode(device) }
    }

    private fun updateSourceMode(device: WifiP2pDevice?) {
        val info = device?.wfdInfo
        val now = info != null && info.isEnabled && info.deviceType == WifiP2pWfdInfo.DEVICE_TYPE_WFD_SOURCE
        if (now != isSourceMode) {
            isSourceMode = now
            CastLog.add("Wi-Fi Direct source mode is ${if (now) "on" else "off"}")
            onChanged()
        }
    }

    private val broadcasts = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val wasAvailable = isAvailable
                    isAvailable = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, 0) == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    if (!isAvailable) receivers = emptyList()
                    if (isAvailable && !wasAvailable) onAvailable()
                    refreshSourceMode()
                    onChanged()
                }
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> channel?.let { manager!!.requestPeers(it) { peers ->
                    attempt?.onPeers(peers)
                    receivers = peers.deviceList.filter { it.isMiracastSink }
                        .map { Receiver.WifiDirect(it.deviceName.ifBlank { it.deviceAddress }, it) }.sortedBy { it.name }
                    onChanged()
                } }
                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION ->
                    updateSourceMode(intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE, WifiP2pDevice::class.java))
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val formed = intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_INFO, WifiP2pInfo::class.java)?.groupFormed == true
                    @Suppress("DEPRECATION") // There is no other way to learn that an invitation was declined.
                    val failed = intent.getParcelableExtra(WifiP2pManager.EXTRA_NETWORK_INFO, NetworkInfo::class.java)?.detailedState == NetworkInfo.DetailedState.FAILED
                    attempt?.onConnectionChanged(formed, failed)
                }
            }
        }
    }

    /**
     * Joins a Wi-Fi Direct group with [receiver]. The future never completes on its own if the receiver does
     * not react, so wait with a timeout and then call [disconnect].
     *
     * @param onLost called if the group breaks up after the future has completed.
     */
    fun connect(receiver: Receiver.WifiDirect, onLost: () -> Unit): CompletableFuture<P2pGroup> {
        val channel = channel ?: return CompletableFuture.failedFuture(IllegalStateException("Wi-Fi Direct is not available"))
        attempt?.fail("replaced by a new connection")
        return Attempt(channel, receiver.device, onLost).also { attempt = it; it.start() }.result
    }

    fun disconnect() {
        val channel = channel ?: return
        val joined = attempt?.joined == true
        attempt = null
        if (joined) manager!!.removeGroup(channel, listener("leave the group") {})
        else manager!!.cancelConnect(channel, null)
    }

    private inner class Attempt(
        private val channel: WifiP2pManager.Channel,
        private val target: WifiP2pDevice,
        private val onLost: () -> Unit,
    ) {
        val result = CompletableFuture<P2pGroup>()
        var joined = false
            private set
        private var triesLeft = CONNECT_TRIES
        private var invitationsLeft = INVITATIONS

        /** An invitation is out. Cancelling one looks like a refusal, so this tells them apart. */
        private var invited = false

        /** Connecting only works while the Wi-Fi service has the receiver in sight. True while waiting for that. */
        private var searching = false
        private val giveUpSearch = Runnable {
            if (attempt === this) fail("the phone has lost sight of it. Check that it is still ready for screen mirroring")
        }

        fun start() {
            manager!!.requestGroupInfo(channel) { group ->
                when {
                    group == null -> negotiate()
                    group.contains(target) -> onGroup(group)
                    else -> {
                        CastLog.add("Wi-Fi Direct: leaving the existing group ${group.networkName}")
                        manager.removeGroup(channel, listener("leave the old group", ::search))
                    }
                }
            }
        }

        private fun negotiate() {
            if (attempt !== this || joined) return
            // Discovery keeps running on purpose. Stopping it makes the Wi-Fi service forget the receiver, and the
            // invitation then fails without an error.
            val config = WifiP2pConfig().apply {
                deviceAddress = target.deviceAddress
                wps.setup = when {
                    target.wpsPbcSupported() -> WpsInfo.PBC
                    // If the receiver shows a PIN, the phone asks for it, and the other way round.
                    target.wpsDisplaySupported() -> WpsInfo.KEYPAD
                    else -> WpsInfo.DISPLAY
                }
                // Same as the platform: as a client the phone can stay on its normal Wi-Fi channel.
                groupOwnerIntent = WifiP2pConfig.GROUP_OWNER_INTENT_MIN
            }
            CastLog.add("Wi-Fi Direct: connecting to ${target.deviceName} (group owner: ${target.isGroupOwner}, WPS method ${config.wps.setup})")
            manager!!.connect(channel, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    CastLog.add("Wi-Fi Direct: inviting")
                    invited = true
                    main.postDelayed(::onNoAnswer, INVITATION_MS)
                }

                override fun onFailure(reason: Int) {
                    CastLog.add("Wi-Fi Direct: connect failed (${describe(reason)})")
                    if (--triesLeft == 0) fail("Wi-Fi Direct could not start the connection (${describe(reason)})") else search()
                }
            })
        }

        private fun search() {
            if (attempt !== this || joined) return
            searching = true
            manager!!.discoverPeers(channel, null)
            manager.requestPeers(channel, ::onPeers)
            main.postDelayed(giveUpSearch, SEARCH_MS)
        }

        fun onPeers(peers: WifiP2pDeviceList) {
            if (!searching || peers.get(target.deviceAddress) == null) return
            searching = false
            main.removeCallbacks(giveUpSearch)
            main.postDelayed(::negotiate, RETRY_MS)
        }

        /** Success from connect() only means that Android will try. Invitations do get lost, so repeat it once. */
        private fun onNoAnswer() {
            if (attempt !== this || joined || --invitationsLeft == 0) return
            CastLog.add("Wi-Fi Direct: no answer yet, trying again")
            invited = false
            manager!!.cancelConnect(channel, listener("cancel the invitation", ::search))
        }

        fun onConnectionChanged(formed: Boolean, failed: Boolean) {
            if (formed && !joined) manager!!.requestGroupInfo(channel) { group ->
                if (group != null && group.contains(target)) onGroup(group)
            } else if (!formed && joined) {
                joined = false
                fail("the Wi-Fi Direct connection was lost")
            } else if (failed && invited && !joined) {
                invited = false
                fail("it declined, or the Wi-Fi Direct negotiation failed")
            }
        }

        private fun onGroup(group: WifiP2pGroup) {
            if (joined || attempt !== this) return
            joined = true
            CastLog.add("Wi-Fi Direct: joined ${group.networkName} on ${group.`interface`} as ${if (group.isGroupOwner) "group owner" else "client"}, ${group.frequency} MHz")
            awaitAddress(group, ADDRESS_TRIES)
        }

        /** As a client, the phone gets its address by DHCP a moment after joining. */
        private fun awaitAddress(group: WifiP2pGroup, tries: Int) {
            if (attempt !== this) return
            val own = NetworkInterface.getByName(group.`interface`)?.interfaceAddresses?.firstOrNull { it.address is Inet4Address }
            when {
                own != null && group.owner?.deviceAddress == target.deviceAddress ->
                    manager!!.requestConnectionInfo(channel) { info -> result.complete(P2pGroup(own.address, own.networkPrefixLength.toInt()) { info?.groupOwnerAddress }) }
                own != null -> result.complete(P2pGroup(own.address, own.networkPrefixLength.toInt(), ::addressAsClient))
                tries > 0 -> main.postDelayed({ awaitAddress(group, tries - 1) }, ADDRESS_POLL_MS)
                else -> fail("the phone got no address on ${group.`interface`}")
            }
        }

        /** Asked only when the receiver connects, because Android learns the address when it hands it out. */
        private fun addressAsClient(): InetAddress? {
            if (Build.VERSION.SDK_INT < 35) return null
            val address = CompletableFuture<InetAddress?>()
            manager!!.requestGroupInfo(channel) { group ->
                address.complete(group?.clientList?.firstOrNull { it.deviceAddress == target.deviceAddress }?.ipAddress)
            }
            return address.completeOnTimeout(null, ADDRESS_ANSWER_MS, TimeUnit.MILLISECONDS).get()
        }

        fun fail(reason: String) {
            CastLog.add("Wi-Fi Direct: $reason")
            if (!result.completeExceptionally(IOException(reason))) onLost()
        }
    }

    private fun listener(what: String, onDone: () -> Unit) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = onDone()
        override fun onFailure(reason: Int) {
            CastLog.add("Wi-Fi Direct: could not $what (${describe(reason)})")
            onDone()
        }
    }

    private companion object {
        const val CONNECT_TRIES = 5
        const val RETRY_MS = 1_000L
        const val SEARCH_MS = 30_000L
        const val INVITATIONS = 2
        /** Long enough for someone to find the remote and accept. */
        const val INVITATION_MS = 30_000L
        const val ADDRESS_TRIES = 50
        const val ADDRESS_POLL_MS = 200L
        const val ADDRESS_ANSWER_MS = 2_000L

        val WifiP2pDevice.isMiracastSink: Boolean
            get() = wfdInfo?.let {
                it.isEnabled && (it.deviceType == WifiP2pWfdInfo.DEVICE_TYPE_PRIMARY_SINK ||
                    it.deviceType == WifiP2pWfdInfo.DEVICE_TYPE_SOURCE_OR_PRIMARY_SINK)
            } == true

        fun WifiP2pGroup.contains(device: WifiP2pDevice) =
            owner?.deviceAddress == device.deviceAddress || clientList.any { it.deviceAddress == device.deviceAddress }

        fun describe(reason: Int) = when (reason) {
            WifiP2pManager.BUSY -> "busy"
            WifiP2pManager.P2P_UNSUPPORTED -> "unsupported"
            WifiP2pManager.ERROR -> "internal error"
            else -> "reason $reason"
        }
    }
}
