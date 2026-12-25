package org.miracastbridge.privileged

import android.content.Context
import kotlin.system.exitProcess

/** Hosts [WfdSourceMode] in a process that Shizuku starts as shell or root. */
class WfdUserService(private val context: Context) : IWfdService.Stub() {
    override fun enableSourceMode(): String? = try {
        WfdSourceMode.enable(context)
    } catch (e: Exception) {
        e.toString()
    }

    override fun destroy() = exitProcess(0)
}
