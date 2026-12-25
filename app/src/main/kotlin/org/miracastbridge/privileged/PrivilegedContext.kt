package org.miracastbridge.privileged

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.os.Process

/** Presents a shell or root process as the package its uid belongs to. Android 17 QPR2 rejects any other name. */
internal class PrivilegedContext(base: Context) :
    ContextWrapper(base.createPackageContext(SHELL_PACKAGE, Context.CONTEXT_IGNORE_SECURITY)) {
    private val identity = if (Process.myUid() == Process.ROOT_UID) "root" else SHELL_PACKAGE

    override fun getApplicationContext(): Context = this
    override fun createDeviceContext(deviceId: Int): Context = this
    override fun getPackageName() = identity
    override fun getOpPackageName() = identity
    override fun getAttributionTag(): String? = null
    override fun getAttributionSource() = AttributionSource.Builder(Process.myUid()).setPackageName(identity).build()

    private companion object {
        const val SHELL_PACKAGE = "com.android.shell"
    }
}
