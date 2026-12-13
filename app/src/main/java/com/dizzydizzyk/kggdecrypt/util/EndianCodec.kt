package com.dizzydizzyk.kggdecrypt.util

internal object EndianCodec {
    fun getInt32LE(buffer: ByteArray, pos: Int): Int =
        (buffer[pos].toInt() and 0xFF) or
            ((buffer[pos + 1].toInt() and 0xFF) shl 8) or
            ((buffer[pos + 2].toInt() and 0xFF) shl 16) or
            ((buffer[pos + 3].toInt() and 0xFF) shl 24)

    fun putInt32LE(buffer: ByteArray, pos: Int, value: Int) {
        buffer[pos] = (value and 0xFF).toByte()
        buffer[pos + 1] = ((value ushr 8) and 0xFF).toByte()
        buffer[pos + 2] = ((value ushr 16) and 0xFF).toByte()
        buffer[pos + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    fun getInt32BE(buffer: ByteArray, pos: Int): Int =
        ((buffer[pos].toInt() and 0xFF) shl 24) or
            ((buffer[pos + 1].toInt() and 0xFF) shl 16) or
            ((buffer[pos + 2].toInt() and 0xFF) shl 8) or
            (buffer[pos + 3].toInt() and 0xFF)

    fun putInt32BE(buffer: ByteArray, pos: Int, value: Int) {
        buffer[pos] = ((value ushr 24) and 0xFF).toByte()
        buffer[pos + 1] = ((value ushr 16) and 0xFF).toByte()
        buffer[pos + 2] = ((value ushr 8) and 0xFF).toByte()
        buffer[pos + 3] = (value and 0xFF).toByte()
    }
}

internal fun ByteArray.hasPrefix(expected: ByteArray): Boolean {
    if (size < expected.size) return false
    for (idx in expected.indices) {
        if (this[idx] != expected[idx]) return false
    }
    return true
}
