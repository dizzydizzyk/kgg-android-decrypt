package com.dizzydizzyk.kggdecrypt.core

import com.dizzydizzyk.kggdecrypt.util.EndianCodec.getInt32BE
import com.dizzydizzyk.kggdecrypt.util.EndianCodec.putInt32BE

class FeistelBlockDecoder(secret: ByteArray, private val roundCount: Int = 64) {
    private val blockKey = ByteArray(16)

    init {
        require(secret.size == 16) { "TEA 密钥长度必须为 16 字节" }
        require(roundCount % 2 == 0) { "TEA 轮数必须为偶数" }
        secret.copyInto(blockKey)
    }

    fun decodeBlock(output: ByteArray, input: ByteArray) {
        var left = getInt32BE(input, 0).toUInt()
        var right = getInt32BE(input, 4).toUInt()

        val kw0 = getInt32BE(blockKey, 0).toUInt()
        val kw1 = getInt32BE(blockKey, 4).toUInt()
        val kw2 = getInt32BE(blockKey, 8).toUInt()
        val kw3 = getInt32BE(blockKey, 12).toUInt()

        val halfRounds = roundCount / 2
        var accumulator = STEP_DELTA * halfRounds.toUInt()

        repeat(halfRounds) {
            right -= ((left shl 4) + kw2) xor (left + accumulator) xor ((left shr 5) + kw3)
            left -= ((right shl 4) + kw0) xor (right + accumulator) xor ((right shr 5) + kw1)
            accumulator -= STEP_DELTA
        }

        putInt32BE(output, 0, left.toInt())
        putInt32BE(output, 4, right.toInt())
    }

    private companion object {
        const val STEP_DELTA = 0x9e3779b9u
    }
}
