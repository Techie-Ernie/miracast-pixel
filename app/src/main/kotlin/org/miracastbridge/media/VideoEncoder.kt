package org.miracastbridge.media

import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecInfo.EncoderCapabilities
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Surface
import org.miracastbridge.CastLog
import org.miracastbridge.core.h264.AnnexB
import org.miracastbridge.core.wfd.H264Level
import org.miracastbridge.core.wfd.VideoSelection
import java.io.Closeable

/** H.264 encoder configured for Miracast: Constrained Baseline, no B-frames, low latency. */
class VideoEncoder(
    selection: VideoSelection,
    bitrate: Int,
    keyFrameIntervalS: Int,
    /** Called on the encoder's thread with a complete access unit and its capture time. */
    private val onFrame: (accessUnit: ByteArray, timeUs: Long, keyFrame: Boolean) -> Unit,
    private val onError: (Exception) -> Unit,
) : Closeable {
    private val thread = HandlerThread("video-encoder", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val codec = try {
        MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    } catch (e: Exception) {
        thread.quitSafely()
        throw e
    }
    private var parameterSets: ByteArray? = null
    @Volatile var framesEncoded = 0L
        private set

    /** Where to draw. */
    val input: Surface

    init {
        try {
            codec.setCallback(Callback(), Handler(thread.looper))
            configure(selection, bitrate, keyFrameIntervalS)
            input = codec.createInputSurface()
            codec.start()
        } catch (e: Exception) {
            codec.release()
            thread.quitSafely()
            throw e
        }
    }

    /** Vendor encoders reject keys they do not know, so drop the optional ones step by step. */
    private fun configure(selection: VideoSelection, bitrate: Int, keyFrameIntervalS: Int) {
        val capabilities = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val profiles = capabilities.profileLevels.map { it.profile }

        fun format(tuned: Boolean, strict: Boolean) =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, selection.mode.width, selection.mode.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, selection.mode.fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, keyFrameIntervalS)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                if (strict) {
                    val constrained = CodecProfileLevel.AVCProfileConstrainedBaseline
                    setInteger(MediaFormat.KEY_PROFILE, if (constrained in profiles) constrained else CodecProfileLevel.AVCProfileBaseline)
                    setInteger(MediaFormat.KEY_LEVEL, codecLevel(selection.level))
                }
                if (tuned) {
                    if (capabilities.encoderCapabilities!!.isBitrateModeSupported(EncoderCapabilities.BITRATE_MODE_CBR)) {
                        setInteger(MediaFormat.KEY_BITRATE_MODE, EncoderCapabilities.BITRATE_MODE_CBR)
                    }
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    setInteger(MediaFormat.KEY_LATENCY, 1)
                    setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                    setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                }
            }

        val attempts = listOf(format(tuned = true, strict = true), format(tuned = false, strict = true), format(tuned = false, strict = false))
        attempts.forEachIndexed { i, format ->
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                CastLog.add("Encoder ${codec.name}, $selection, ${bitrate / 1_000_000} Mbit/s, settings variant $i")
                return
            } catch (e: Exception) {
                if (i == attempts.lastIndex) throw e
                CastLog.add("Encoder ${codec.name} refused settings variant $i: ${e.message}")
                codec.reset()
                codec.setCallback(Callback(), Handler(thread.looper))
            }
        }
    }

    fun requestKeyFrame() {
        try {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (_: IllegalStateException) {
            // Already stopped.
        }
    }

    private inner class Callback : MediaCodec.Callback() {
        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            try {
                val data = codec.copyOutput(index, info)
                codec.releaseOutputBuffer(index, false)
                when {
                    info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0 -> parameterSets = data
                    data.isNotEmpty() -> {
                        framesEncoded++
                        val keyFrame = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        onFrame(AnnexB.prepareAccessUnit(data, parameterSets), info.presentationTimeUs, keyFrame)
                    }
                }
            } catch (_: IllegalStateException) {
                // Stopped while this callback was on its way.
            }
        }

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = CastLog.add("Encoder output: $format")
        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) = onError(e as Exception)
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit
    }

    override fun close() {
        try {
            codec.stop()
        } catch (_: IllegalStateException) {
            // It has already failed.
        }
        codec.release()
        input.release()
        thread.quitSafely()
    }

    private companion object {
        fun codecLevel(level: H264Level) = when (level) {
            H264Level.L3_1 -> CodecProfileLevel.AVCLevel31
            H264Level.L3_2 -> CodecProfileLevel.AVCLevel32
            H264Level.L4_0 -> CodecProfileLevel.AVCLevel4
            H264Level.L4_1 -> CodecProfileLevel.AVCLevel41
            H264Level.L4_2 -> CodecProfileLevel.AVCLevel42
        }
    }
}
