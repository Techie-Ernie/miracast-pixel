package org.miracastbridge.privileged

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.miracastbridge.CastLog
import rikka.shizuku.Shizuku
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Runs [WfdSourceMode] through whatever privilege the phone offers. Results arrive on the main thread. */
class SourceModeSwitch(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())

    val isShizukuRunning: Boolean get() = Shizuku.pingBinder()
    private val isShizukuAllowed: Boolean
        get() = isShizukuRunning && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    /** To be entered inside `adb shell`. As an argument to it, PowerShell, cmd and Unix shells each need different quotes. */
    val shellCommand: String get() = WfdCommand.commandLine(context.packageName)

    /** Turns source mode on without asking the user anything, if they have already allowed it through Shizuku. */
    fun tryQuietly(onResult: (problem: String?) -> Unit) {
        if (isShizukuAllowed) bindAndRun(onResult)
    }

    fun viaShizuku(onResult: (problem: String?) -> Unit) {
        if (!isShizukuRunning) return onResult("Shizuku is not running")
        if (isShizukuAllowed) return bindAndRun(onResult)
        Shizuku.addRequestPermissionResultListener(object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                Shizuku.removeRequestPermissionResultListener(this)
                if (grantResult == PackageManager.PERMISSION_GRANTED) bindAndRun(onResult)
                else main.post { onResult("Shizuku permission was denied") }
            }
        })
        Shizuku.requestPermission(1)
    }

    private fun bindAndRun(onResult: (String?) -> Unit) {
        val args = Shizuku.UserServiceArgs(ComponentName(context, WfdUserService::class.java))
            .daemon(false).processNameSuffix("wfd").tag("wfd").version(1)
        var answered = false
        fun finish(problem: String?) = main.post {
            if (!answered) {
                answered = true
                report("Shizuku", problem, onResult)
            }
        }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                // The call waits for the Wi-Fi service, so keep it off the main thread.
                thread(name = "wfd-shizuku") {
                    finish(runCatching { IWfdService.Stub.asInterface(binder).enableSourceMode() }.getOrElse { it.toString() })
                    main.post { Shizuku.unbindUserService(args, this, true) }
                }
            }

            override fun onServiceDisconnected(name: ComponentName) = finish("the Shizuku helper stopped").let {}
        }
        main.postDelayed({ finish("the Shizuku helper did not start") }, SHIZUKU_TIMEOUT_MS)
        try {
            Shizuku.bindUserService(args, connection)
        } catch (e: RuntimeException) {
            finish("Shizuku could not start the helper: ${e.message}")
        }
    }

    fun viaRoot(onResult: (problem: String?) -> Unit) {
        thread(name = "wfd-root") {
            val problem = try {
                val process = ProcessBuilder("su", "-c", WfdCommand.commandLine(context.packageName)).redirectErrorStream(true).start()
                // Generous, because the root manager may be asking the user.
                if (!process.waitFor(ROOT_TIMEOUT_S, TimeUnit.SECONDS)) {
                    process.destroy()
                    "the root request timed out"
                } else {
                    val output = process.inputStream.bufferedReader().readText().trim()
                    if (process.exitValue() == 0) null else output.lines().last().removePrefix("Failed: ").ifEmpty { "root was denied" }
                }
            } catch (_: IOException) {
                // Some root managers hide `su` from apps that are not allowed yet, instead of asking.
                "no root access. If this phone is rooted, allow Miracast Bridge in the root manager first"
            }
            main.post { report("root", problem, onResult) }
        }
    }

    private fun report(route: String, problem: String?, onResult: (String?) -> Unit) {
        CastLog.add("Source mode via $route: ${problem ?: "on"}")
        onResult(problem)
    }

    private companion object {
        const val SHIZUKU_TIMEOUT_MS = 20_000L
        const val ROOT_TIMEOUT_S = 60L
    }
}
