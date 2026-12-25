package org.miracastbridge

import android.util.Log
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Keeps the recent protocol log in memory so it can be copied from the app when a receiver misbehaves. */
object CastLog {
    private const val MAX_LINES = 1_000
    private val time = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    private val lines = ArrayDeque<String>()

    fun add(text: String) {
        Log.i("MiracastBridge", text)
        synchronized(lines) {
            lines += "${LocalTime.now().format(time)} $text"
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
    }

    fun text(): String = synchronized(lines) { lines.joinToString("\n") }
}
