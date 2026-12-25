package org.miracastbridge.privileged

import android.annotation.SuppressLint
import android.content.Context
import android.os.Looper
import kotlin.system.exitProcess

/** Entry point for `app_process`, used with `su` and `adb shell`. See [commandLine]. */
object WfdCommand {
    const val SUCCESS = "Done. This lasts while Miracast Bridge is running. If the app still shows Wi-Fi Direct as off, open it and run this again."

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi") // Not an app process: no non-SDK restrictions apply.
    @JvmStatic
    fun main(args: Array<String>) {
        val problem = try {
            @Suppress("DEPRECATION") // There is no framework here to do it for us.
            Looper.prepareMainLooper()
            val activityThread = Class.forName("android.app.ActivityThread")
            val thread = activityThread.getMethod("systemMain").invoke(null)
            WfdSourceMode.enable(activityThread.getMethod("getSystemContext").invoke(thread) as Context)
        } catch (e: Exception) {
            (e.cause ?: e).toString()
        }
        println(problem?.let { "Failed: $it" } ?: SUCCESS)
        exitProcess(if (problem == null) 0 else 1)
    }

    fun commandLine(packageName: String) =
        "CLASSPATH=\$(pm path $packageName | cut -d: -f2) app_process / ${WfdCommand::class.java.name}"
}
