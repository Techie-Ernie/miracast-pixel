package org.miracastbridge

import android.app.Application
import org.miracastbridge.cast.CastState
import org.miracastbridge.discovery.LanDiscovery
import org.miracastbridge.discovery.P2pLink
import org.miracastbridge.privileged.SourceModeSwitch

/** Holds what the activity and the cast service share. Everything here is used from the main thread. */
class App : Application() {
    /** Called on the main thread after anything below changed. */
    var onChanged: () -> Unit = {}

    val lan by lazy { LanDiscovery(this) { onChanged() } }
    val p2p by lazy { P2pLink(this) { onChanged() } }
    val sourceMode by lazy { SourceModeSwitch(this) }

    var castState: CastState = CastState.Idle(null)
        set(value) {
            field = value
            onChanged()
        }
}
