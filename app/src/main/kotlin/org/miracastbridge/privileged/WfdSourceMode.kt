package org.miracastbridge.privileged

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.WifiP2pWfdInfo
import android.os.Build
import android.os.HandlerThread
import android.os.Process
import org.miracastbridge.core.wfd.WfdParameters
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The only thing in this project that needs more than ordinary app permissions.
 *
 * Miracast receivers ignore Wi-Fi Direct devices that do not announce themselves as a Wi-Fi Display source.
 * That announcement is set with [WifiP2pManager.setWfdInfo], which requires CONFIGURE_WIFI_DISPLAY. Apps
 * cannot hold it, but the ADB shell can since Android 14, and root always could. This code therefore runs in
 * a process started by Shizuku, `su` or `adb shell`, does its one call and is done.
 *
 * The setting lives in the Wi-Fi service, not in this process. It lasts until Wi-Fi is turned off or the last
 * Wi-Fi Direct client disconnects, which is why the app keeps its own channel open.
 */
object WfdSourceMode {
    private const val SHELL_PACKAGE = "com.android.shell"
    private const val TIMEOUT_S = 10L
    private const val MAX_THROUGHPUT_MBPS = 50

    /** @return null on success, otherwise what went wrong. */
    @SuppressLint("MissingPermission", "NewApi") // Runs as shell or root. setWfdInfo was a system API before 34.
    fun enable(base: Context): String? {
        val uid = Process.myUid()
        if (uid != Process.ROOT_UID && uid != Process.SHELL_UID) return "not running as shell or root (uid $uid)"
        val context = PrivilegedContext(base)
        if (context.checkSelfPermission("android.permission.CONFIGURE_WIFI_DISPLAY") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return "this Android version (${Build.VERSION.SDK_INT}) does not give the shell permission to configure Wi-Fi Display; it needs Android 14 or root"
        }
        val manager = context.getSystemService(WifiP2pManager::class.java) ?: return "this device has no Wi-Fi Direct"
        val looper = HandlerThread("wfd-source-mode").apply { start() }.looper
        val channel = manager.initialize(context, looper, null) ?: return "the Wi-Fi service refused the connection"
        try {
            val info = WifiP2pWfdInfo().apply {
                isEnabled = true
                setDeviceType(WifiP2pWfdInfo.DEVICE_TYPE_WFD_SOURCE)
                isSessionAvailable = true
                controlPort = WfdParameters.DEFAULT_CONTROL_PORT
                maxThroughput = MAX_THROUGHPUT_MBPS
            }
            val result = CompletableFuture<String?>()
            manager.setWfdInfo(channel, info, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { result.complete(null) }
                override fun onFailure(reason: Int) { result.complete("the Wi-Fi service rejected it (reason $reason)") }
            })
            return result.get(TIMEOUT_S, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            return "the Wi-Fi service did not answer"
        } finally {
            channel.close()
            looper.quitSafely()
        }
    }

    /** Presents the process as the package its uid belongs to. Android 17 rejects any other name. */
    private class PrivilegedContext(base: Context) :
        ContextWrapper(base.createPackageContext(SHELL_PACKAGE, Context.CONTEXT_IGNORE_SECURITY)) {
        private val identity = if (Process.myUid() == Process.ROOT_UID) "root" else SHELL_PACKAGE

        override fun getApplicationContext(): Context = this
        override fun getPackageName() = identity
        override fun getOpPackageName() = identity
        override fun getAttributionTag(): String? = null
        override fun getAttributionSource() = AttributionSource.Builder(Process.myUid()).setPackageName(identity).build()
    }
}
