package org.miracastbridge.media

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Process
import org.miracastbridge.CastLog
import org.miracastbridge.core.ts.Adts
import org.miracastbridge.core.ts.LpcmPacker
import org.miracastbridge.core.wfd.AudioSelection
import java.io.Closeable
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Captures what other apps play, 48 kHz stereo, and hands it over in the negotiated Miracast format.
 *
 * Once audio has been negotiated, receivers want it to be there: some end the session when it is missing.
 * If capture is not possible, silence is sent instead.
 */
@SuppressLint("MissingPermission") // Audio is only negotiated when RECORD_AUDIO is granted.
class AudioStreamer(
    projection: MediaProjection,
    private val format: AudioSelection,
    private val onPayload: (payload: ByteArray, timeUs: Long) -> Unit,
) : Closeable {
    @Volatile private var running = true

    private val record: AudioRecord? = try {
        AudioRecord.Builder()
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build(),
            )
            .setBufferSizeInBytes(BLOCK_BYTES * 8)
            .setAudioPlaybackCaptureConfig(
                AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build(),
            )
            .build()
    } catch (e: Exception) {
        CastLog.add("Audio capture failed, sending silence: $e")
        null
    }

    private val worker = thread(name = "audio-streamer") {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        try {
            if (format == AudioSelection.AAC) streamAac() else streamLpcm()
        } catch (e: IllegalStateException) {
            if (running) CastLog.add("Audio stopped: $e")
        }
    }

    private fun streamLpcm() {
        val packer = LpcmPacker()
        capture { block, timeUs -> packer.push(block, block.size, timeUs, onPayload) }
    }

    private fun streamAac() {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            codec.configure(
                MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 2).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, AAC_BITRATE)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, BLOCK_BYTES)
                },
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            codec.start()
            val info = MediaCodec.BufferInfo()
            capture { block, timeUs ->
                val index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
                if (index >= 0) {
                    codec.getInputBuffer(index)!!.put(block)
                    codec.queueInputBuffer(index, 0, block.size, timeUs, 0)
                }
                while (true) {
                    val out = codec.dequeueOutputBuffer(info, 0)
                    if (out == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (out < 0) continue
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        onPayload(Adts.frame(codec.copyOutput(out, info)), info.presentationTimeUs)
                    }
                    codec.releaseOutputBuffer(out, false)
                }
            }
        } finally {
            codec.release()
        }
    }

    /** Delivers 10 ms blocks with their capture times on the video clock. */
    private fun capture(onBlock: (ByteArray, timeUs: Long) -> Unit) {
        var source = record?.takeIf(::startRecording)
        val block = ByteArray(BLOCK_BYTES)
        val timestamp = AudioTimestamp()
        var timeUs = System.nanoTime() / 1000
        var framesRead = 0L
        var blocksAdrift = 0
        while (running) {
            var capturedUs = System.nanoTime() / 1000 - BLOCK_US
            if (source != null) {
                val n = source.read(block, 0, block.size)
                if (n < block.size) {
                    if (!running) break // close() interrupts the read.
                    CastLog.add("Audio capture stopped, sending silence (read returned $n)")
                    source = null
                    block.fill(0)
                    continue
                }
                // The block may have waited in the buffer, so ask when it was captured instead of using the time now.
                capturedUs = if (source.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                    timestamp.nanoTime / 1000 + (framesRead - timestamp.framePosition) * 1_000_000 / SAMPLE_RATE
                } else {
                    System.nanoTime() / 1000 - BLOCK_US
                }
                framesRead += BLOCK_FRAMES
            } else {
                Thread.sleep(maxOf(0, (timeUs - capturedUs) / 1000))
            }
            // Counting samples gives the even times that receivers expect. The reported ones jump about, most of all at the
            // start, so follow them only when they stay away from the count.
            val drift = capturedUs - timeUs
            blocksAdrift = if (abs(drift) > MAX_DRIFT_US) blocksAdrift + 1 else 0
            if (blocksAdrift > PATIENCE_BLOCKS) {
                // Time must not run backwards. When the count is ahead, leave out sound until it is right again.
                if (drift < 0) continue
                timeUs = capturedUs
            }
            onBlock(block, timeUs)
            timeUs += BLOCK_US
        }
    }

    /** Started only when the encoder is ready. Otherwise sound piles up and stays late for the whole session. */
    private fun startRecording(record: AudioRecord): Boolean = try {
        record.startRecording()
        // A capture that the audio server turns down is not reported in any other way.
        (record.recordingState == AudioRecord.RECORDSTATE_RECORDING).also { if (!it) CastLog.add("Audio capture did not start, sending silence") }
    } catch (e: IllegalStateException) {
        CastLog.add("Audio capture did not start, sending silence: $e")
        false
    }

    override fun close() {
        running = false
        try {
            record?.stop() // Unblocks a pending read.
        } catch (_: IllegalStateException) {
            // It never started.
        }
        worker.join(1_000)
        record?.release()
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val BLOCK_US = 10_000L
        const val BLOCK_FRAMES = 480
        const val BLOCK_BYTES = BLOCK_FRAMES * 4
        const val AAC_BITRATE = 192_000
        const val INPUT_TIMEOUT_US = 20_000L
        const val MAX_DRIFT_US = 20_000L
        const val PATIENCE_BLOCKS = 20
    }
}
