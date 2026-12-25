package org.miracastbridge

import android.app.Application
import android.os.Handler
import android.os.Looper
import org.miracastbridge.cast.CastState
import org.miracastbridge.discovery.LanDiscovery
import org.miracastbridge.discovery.P2pLink
import org.miracastbridge.discovery.Receiver
import org.miracastbridge.privileged.SourceModeSwitch

/** Holds what the activity and the cast service share. Everything here is used from the main thread. */
class App : Application() {
    /** Called on the main thread after anything below changed. */
    var onChanged: () -> Unit = {}

    val lan by lazy { LanDiscovery(this) { onChanged() } }
    val p2p by lazy { P2pLink(this, onAvailable = ::restoreSourceMode) { onChanged() } }
    val sourceMode by lazy { SourceModeSwitch(this) }

    var castState: CastState = CastState.Idle(null)
        set(value) {
            field = value
            onChanged()
        }

    /** The receiver the user picked, while Android asks for permissions. Rotating the phone replaces the activity meanwhile. */
    var chosen: Receiver? = null

    private val main = Handler(Looper.getMainLooper())
    private val restore = Runnable { if (!p2p.isSourceMode) sourceMode.tryQuietly { p2p.refreshSourceMode() } }

    /** Turning Wi-Fi off and on resets source mode. If the user has set up Shizuku, turn it on again without asking. */
    fun restoreSourceMode() {
        main.removeCallbacks(restore)
        main.postDelayed(restore, SHIZUKU_SETTLE_MS)
    }

    private companion object {
        /** Shizuku hands over its binder shortly after the process starts. */
        const val SHIZUKU_SETTLE_MS = 1_000L
    }
}
