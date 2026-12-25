package org.miracastbridge.media

import android.media.MediaCodec

/** Copies an encoded buffer. */
internal fun MediaCodec.copyOutput(index: Int, info: MediaCodec.BufferInfo): ByteArray {
    val buffer = getOutputBuffer(index)!!
    buffer.position(info.offset)
    return ByteArray(info.size).also { buffer.get(it) }
}
