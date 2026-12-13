package com.dizzydizzyk.kggdecrypt.core

import com.dizzydizzyk.kggdecrypt.util.hasPrefix
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.math.tan

object KeyUnwrapper {
    private const val V2_MARKER = "QQMusic EncV2,Key:"

    private val LAYER2_SECRET_A = byteArrayOf(
        0x33, 0x38, 0x36, 0x5A, 0x4A, 0x59, 0x21, 0x40,
        0x23, 0x2A, 0x24, 0x25, 0x5E, 0x26, 0x29, 0x28,
    )

    private val LAYER2_SECRET_B = byteArrayOf(
        0x2A, 0x2A, 0x23, 0x21, 0x28, 0x23, 0x24, 0x25,
        0x26, 0x5E, 0x61, 0x31, 0x63, 0x5A, 0x2C, 0x54,
    )

    fun generateSaltTable(seedByte: Byte, count: Int): ByteArray {
        val table = ByteArray(count)
        for (idx in 0 until count) {
            val trigVal = tan(seedByte.toDouble() + idx * 0.1)
            table[idx] = (abs(trigVal) * 100.0).toInt().toByte()
        }
        return table
    }

    fun unwrapEkey(encodedBlob: ByteArray): ByteArray {
        val decodedBlob = Base64.decode(encodedBlob.decodeToString().trim())
        val v1Input = if (decodedBlob.hasPrefix(V2_MARKER.encodeToByteArray())) {
            val body = decodedBlob.copyOfRange(V2_MARKER.length, decodedBlob.size)
            unwrapLayerTwo(body)
        } else {
            decodedBlob
        }
        return unwrapLayerOne(v1Input)
    }

    fun unwrapLayerOne(blob: ByteArray): ByteArray {
        require(blob.size >= 16) { "ekey 长度过短" }
        val salt = generateSaltTable(106, 8)
        val interleavedKey = ByteArray(16)
        for (slot in 0 until 8) {
            interleavedKey[slot shl 1] = salt[slot]
            interleavedKey[(slot shl 1) + 1] = blob[slot]
        }
        val bodyPlain = decodeFramedTea(blob.copyOfRange(8, blob.size), interleavedKey)
        return blob.copyOfRange(0, 8) + bodyPlain
    }

    fun unwrapLayerTwo(cipherBlob: ByteArray): ByteArray {
        val stepOne = decodeFramedTea(cipherBlob, LAYER2_SECRET_A)
        val stepTwo = decodeFramedTea(stepOne, LAYER2_SECRET_B)
        return Base64.decode(stepTwo.decodeToString())
    }

    fun decodeFramedTea(cipherText: ByteArray, secret: ByteArray): ByteArray {
        val saltSize = 2
        val trailingZeros = 7

        require(cipherText.size % 8 == 0) { "TEA 密文长度不是 8 的倍数" }
        require(cipherText.size >= 16) { "TEA 密文长度过短" }

        val blockDecoder = FeistelBlockDecoder(secret, 32)
        val stateBlock = ByteArray(8)
        blockDecoder.decodeBlock(stateBlock, cipherText.copyOfRange(0, 8))

        val paddingBytes = stateBlock[0].toInt() and 0x7
        val plainSize = cipherText.size - 1 - paddingBytes - saltSize - trailingZeros
        require(plainSize >= 0) { "TEA 解密填充长度无效" }

        val plainOut = ByteArray(plainSize)
        var prevCipher = ByteArray(8)
        var curCipher = cipherText.copyOfRange(0, 8)

        var readCursor = 8
        var laneIndex = 1 + paddingBytes

        fun advanceBlock() {
            prevCipher = curCipher
            curCipher = cipherText.copyOfRange(readCursor, readCursor + 8)
            for (lane in stateBlock.indices) {
                stateBlock[lane] = (stateBlock[lane].toInt() xor curCipher[lane].toInt()).toByte()
            }
            blockDecoder.decodeBlock(stateBlock, stateBlock)
            readCursor += 8
            laneIndex = 0
        }

        var skippedSalt = 0
        while (skippedSalt < saltSize) {
            if (laneIndex < 8) {
                laneIndex++
                skippedSalt++
            } else {
                advanceBlock()
            }
        }

        var writeCursor = 0
        while (writeCursor < plainSize) {
            if (laneIndex < 8) {
                plainOut[writeCursor] = (stateBlock[laneIndex].toInt() xor prevCipher[laneIndex].toInt()).toByte()
                laneIndex++
                writeCursor++
            } else {
                advanceBlock()
            }
        }

        repeat(trailingZeros) {
            if (laneIndex == 8) {
                advanceBlock()
            }
            if (stateBlock[laneIndex] != prevCipher[laneIndex]) {
                throw IllegalStateException("TEA 零填充校验失败")
            }
            laneIndex++
        }

        return plainOut
    }
}
