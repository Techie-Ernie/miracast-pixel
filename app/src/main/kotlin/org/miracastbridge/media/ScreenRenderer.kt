package org.miracastbridge.media

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture

/**
 * Copies the captured screen to the video encoder at a constant frame rate.
 *
 * Android only produces a frame when something on the screen changes, but a TV treats a pause in the stream
 * as a fault. So the latest picture is redrawn on every tick, changed or not. The encoder turns repeats into
 * a few bytes. This is what the RepeaterSource in AOSP's removed Miracast sender was for.
 */
class ScreenRenderer(
    private val output: Surface,
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val onError: (Exception) -> Unit,
) : Closeable {
    private val thread = HandlerThread("screen-renderer", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)

    private var display = EGL14.EGL_NO_DISPLAY
    private var context = EGL14.EGL_NO_CONTEXT
    private var surface = EGL14.EGL_NO_SURFACE
    private lateinit var texture: SurfaceTexture
    private lateinit var inputSurface: Surface
    private val transform = FloatArray(16)
    private var transformLocation = 0

    private var hasPicture = false
    private var closed = false
    private var firstTickMs = 0L
    private var ticks = 0L

    /** For the log: a phone that cannot keep up shows here. */
    @Volatile var framesDrawn = 0L
        private set
    @Volatile var framesSkipped = 0L
        private set

    /** Where the virtual display draws. */
    val input: Surface

    init {
        val ready = CompletableFuture<Surface>()
        handler.post {
            try {
                setUp()
                ready.complete(inputSurface)
                firstTickMs = SystemClock.uptimeMillis()
                tick()
            } catch (e: Exception) {
                ready.completeExceptionally(e)
            }
        }
        input = try {
            ready.join()
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    private fun tick() {
        try {
            if (hasPicture) {
                draw()
                framesDrawn++
            }
        } catch (e: Exception) {
            return onError(e)
        }
        val now = SystemClock.uptimeMillis()
        ticks++
        // Skip what was missed instead of catching up in a burst.
        while (dueMs() < now) {
            ticks++
            framesSkipped++
        }
        handler.postAtTime(::tick, dueMs())
    }

    /**
     * Takes every frame out of the queue as it arrives, although the screen may draw more often than the
     * stream does. Leaving any behind fills the queue. Android then has nowhere to draw, sends no more
     * signals, and the picture freezes.
     */
    private fun onScreenChanged() {
        if (closed) return
        try {
            texture.updateTexImage()
            texture.getTransformMatrix(transform)
            hasPicture = true
        } catch (e: Exception) {
            onError(e)
        }
    }

    /** Computed from the start each time, so 60 fps does not drift although Handler works in whole milliseconds. */
    private fun dueMs() = firstTickMs + ticks * 1000 / fps

    private fun draw() {
        GLES20.glUniformMatrix4fv(transformLocation, 1, false, transform, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        EGLExt.eglPresentationTimeANDROID(display, surface, System.nanoTime())
        check(EGL14.eglSwapBuffers(display, surface)) { "eglSwapBuffers failed: ${EGL14.eglGetError()}" }
    }

    private fun setUp() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "no EGL" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        EGL14.eglChooseConfig(
            display,
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
            ),
            0, configs, 0, 1, count, 0,
        )
        val config = checkNotNull(configs[0]) { "no EGL configuration for video" }
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        surface = EGL14.eglCreateWindowSurface(display, config, output, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "eglMakeCurrent failed: ${EGL14.eglGetError()}" }

        val program = GLES20.glCreateProgram()
        for ((type, source) in listOf(GLES20.GL_VERTEX_SHADER to VERTEX_SHADER, GLES20.GL_FRAGMENT_SHADER to FRAGMENT_SHADER)) {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            GLES20.glAttachShader(program, shader)
        }
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        check(linked[0] != 0) { "shader error: ${GLES20.glGetProgramInfoLog(program)}" }
        GLES20.glUseProgram(program)
        transformLocation = GLES20.glGetUniformLocation(program, "transform")

        val corners = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        corners.put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)).position(0)
        // Copied into OpenGL. Given the buffer itself, GLES20 would keep only its address and not the object,
        // and after a garbage collection it would draw nothing.
        val buffers = IntArray(1)
        GLES20.glGenBuffers(1, buffers, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffers[0])
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, 8 * 4, corners, GLES20.GL_STATIC_DRAW)
        val position = GLES20.glGetAttribLocation(program, "position")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, 0)
        GLES20.glViewport(0, 0, width, height)

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[0])
        texture = SurfaceTexture(textures[0]).apply {
            setDefaultBufferSize(this@ScreenRenderer.width, this@ScreenRenderer.height)
            setOnFrameAvailableListener({ onScreenChanged() }, handler)
        }
        inputSurface = Surface(texture)
    }

    override fun close() {
        handler.removeCallbacksAndMessages(null)
        handler.post {
            closed = true
            if (::texture.isInitialized) {
                inputSurface.release()
                texture.release()
            }
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
        }
        thread.quitSafely()
        thread.join(1_000)
    }

    private companion object {
        const val VERTEX_SHADER = """
            attribute vec2 position;
            uniform mat4 transform;
            varying vec2 at;
            void main() {
                gl_Position = vec4(position * 2.0 - 1.0, 0.0, 1.0);
                at = (transform * vec4(position, 0.0, 1.0)).xy;
            }"""
        const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 at;
            uniform samplerExternalOES screen;
            void main() { gl_FragColor = texture2D(screen, at); }"""
    }
}
