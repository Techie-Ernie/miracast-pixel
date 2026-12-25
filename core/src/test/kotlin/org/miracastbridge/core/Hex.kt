package org.miracastbridge.core

fun hex(text: String): ByteArray =
    text.filterNot { it.isWhitespace() || it == '|' }.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it) }
