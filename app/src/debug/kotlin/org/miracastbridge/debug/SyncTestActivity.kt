package org.miracastbridge.debug

import android.app.Activity
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Bundle
import android.view.Choreographer
import android.view.View
import android.view.WindowManager
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/**
 * Flashes white and beeps for the first 100 ms of every second, to check lip sync on a receiver:
 *
 *     adb shell am start -n org.miracastbridge/.debug.SyncTestActivity
 */
class SyncTestActivity : Activity(), Choreographer.FrameCallback {
    private lateinit var screen: View
    private lateinit var track: AudioTrack
    private val timestamp = AudioTimestamp()
    @Volatile private var playing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen = View(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(screen)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .build()
    }

    override fun onStart() {
        super.onStart()
        playing = true
        track.play()
        thread {
            val second = ShortArray(RATE) { i -> if (i < BEEP_FRAMES) (sin(2 * PI * 1000 * i / RATE) * 20_000).toInt().toShort() else 0 }
            while (playing) track.write(second, 0, second.size)
        }
        Choreographer.getInstance().postFrameCallback(this)
    }

    /** Follows the audio clock, like a video player does. */
    override fun doFrame(frameTimeNanos: Long) {
        if (track.getTimestamp(timestamp)) {
            val frame = timestamp.framePosition + (System.nanoTime() - timestamp.nanoTime) * RATE / 1_000_000_000
            screen.setBackgroundColor(if (frame % RATE < BEEP_FRAMES) Color.WHITE else Color.BLACK)
        }
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onStop() {
        super.onStop()
        Choreographer.getInstance().removeFrameCallback(this)
        playing = false
        track.stop()
        finish() // Starting again would need the positions to be reset.
    }

    override fun onDestroy() {
        super.onDestroy()
        track.release()
    }

    private companion object {
        const val RATE = 48_000
        const val BEEP_FRAMES = RATE / 10
    }
}
