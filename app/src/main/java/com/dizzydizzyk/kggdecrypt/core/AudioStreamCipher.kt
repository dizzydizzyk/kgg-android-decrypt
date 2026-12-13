package com.dizzydizzyk.kggdecrypt.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin stream cipher for KGG/QMC audio payloads with precomputed
 * segment keystreams, periodic mask tables, and 64-bit word-aligned XOR loops.
 */
object AudioStreamCipher {
    const val SEGMENT_SPAN = 5120
    const val CHUNK_CAPACITY = 128 * SEGMENT_SPAN

    private const val HEAD_SPAN = 128
    private const val TABLE_CYCLE = 0x7FFF
    private val NATIVE_ORDER: ByteOrder = ByteOrder.nativeOrder()

    private val FIXED_LUT = byteArrayOf(
        0x77, 0x48, 0x32, 0x73, 0xDE.toByte(), 0xF2.toByte(), 0xC0.toByte(), 0xC8.toByte(),
        0x95.toByte(), 0xEC.toByte(), 0x30, 0xB2.toByte(), 0x51, 0xC3.toByte(), 0xE1.toByte(), 0xA0.toByte(),
        0x9E.toByte(), 0xE6.toByte(), 0x9D.toByte(), 0xCF.toByte(), 0xFA.toByte(), 0x7F, 0x14, 0xD1.toByte(),
        0xCE.toByte(), 0xB8.toByte(), 0xDC.toByte(), 0xC3.toByte(), 0x4A, 0x67, 0x93.toByte(), 0xD6.toByte(),
        0x28, 0xC2.toByte(), 0x91.toByte(), 0x70, 0xCA.toByte(), 0x8D.toByte(), 0xA2.toByte(), 0xA4.toByte(),
        0xF0.toByte(), 0x08, 0x61, 0x90.toByte(), 0x7E, 0x6F, 0xA2.toByte(), 0xE0.toByte(),
        0xEB.toByte(), 0xAE.toByte(), 0x3E, 0xB6.toByte(), 0x67, 0xC7.toByte(), 0x92.toByte(), 0xF4.toByte(),
        0x91.toByte(), 0xB5.toByte(), 0xF6.toByte(), 0x6C, 0x5E, 0x84.toByte(), 0x40, 0xF7.toByte(),
        0xF3.toByte(), 0x1B, 0x02, 0x7F, 0xD5.toByte(), 0xAB.toByte(), 0x41, 0x89.toByte(),
        0x28, 0xF4.toByte(), 0x25, 0xCC.toByte(), 0x52, 0x11, 0xAD.toByte(), 0x43,
        0x68, 0xA6.toByte(), 0x41, 0x8B.toByte(), 0x84.toByte(), 0xB5.toByte(), 0xFF.toByte(), 0x2C,
        0x92.toByte(), 0x4A, 0x26, 0xD8.toByte(), 0x47, 0x6A, 0x7C, 0x95.toByte(),
        0x61, 0xCC.toByte(), 0xE6.toByte(), 0xCB.toByte(), 0xBB.toByte(), 0x3F, 0x47, 0x58,
        0x89.toByte(), 0x75, 0xC3.toByte(), 0x75, 0xA1.toByte(), 0xD9.toByte(), 0xAF.toByte(), 0xCC.toByte(),
        0x08, 0x73, 0x17, 0xDC.toByte(), 0xAA.toByte(), 0x9A.toByte(), 0xA2.toByte(), 0x16,
        0x41, 0xD8.toByte(), 0xA2.toByte(), 0x06, 0xC6.toByte(), 0x8B.toByte(), 0xFC.toByte(), 0x66,
        0x34, 0x9F.toByte(), 0xCF.toByte(), 0x18, 0x23, 0xA0.toByte(), 0x0A, 0x74,
        0xE7.toByte(), 0x2B, 0x27, 0x70, 0x92.toByte(), 0xE9.toByte(), 0xAF.toByte(), 0x37,
        0xE6.toByte(), 0x8C.toByte(), 0xA7.toByte(), 0xBC.toByte(), 0x62, 0x65, 0x9C.toByte(), 0xC2.toByte(),
        0x08, 0xC9.toByte(), 0x88.toByte(), 0xB3.toByte(), 0xF3.toByte(), 0x43, 0xAC.toByte(), 0x74,
        0x2C, 0x0F, 0xD4.toByte(), 0xAF.toByte(), 0xA1.toByte(), 0xC3.toByte(), 0x01, 0x64,
        0x95.toByte(), 0x4E, 0x48, 0x9F.toByte(), 0xF4.toByte(), 0x35, 0x78, 0x95.toByte(),
        0x7A, 0x39, 0xD6.toByte(), 0x6A, 0xA0.toByte(), 0x6D, 0x40, 0xE8.toByte(),
        0x4F, 0xA8.toByte(), 0xEF.toByte(), 0x11, 0x1D, 0xF3.toByte(), 0x1B, 0x3F,
        0x3F, 0x07, 0xDD.toByte(), 0x6F, 0x5B, 0x19, 0x30, 0x19,
        0xFB.toByte(), 0xEF.toByte(), 0x0E, 0x37, 0xF0.toByte(), 0x0E, 0xCD.toByte(), 0x16,
        0x49, 0xFE.toByte(), 0x53, 0x47, 0x13, 0x1A, 0xBD.toByte(), 0xA4.toByte(),
        0xF1.toByte(), 0x40, 0x19, 0x60, 0x0E, 0xED.toByte(), 0x68, 0x09,
        0x06, 0x5F, 0x4D, 0xCF.toByte(), 0x3D, 0x1A, 0xFE.toByte(), 0x20,
        0x77, 0xE4.toByte(), 0xD9.toByte(), 0xDA.toByte(), 0xF9.toByte(), 0xA4.toByte(), 0x2B, 0x76,
        0x1C, 0x71, 0xDB.toByte(), 0x00, 0xBC.toByte(), 0xFD.toByte(), 0x0C, 0x6C,
        0xA5.toByte(), 0x47, 0xF7.toByte(), 0xF6.toByte(), 0x00, 0x79, 0x4A, 0x11,
    )

    interface ChunkDecoder {
        fun transform(chunk: ByteArray, streamPos: Long = 0L, count: Int = chunk.size)
    }

    fun buildDecoder(keyBytes: ByteArray): ChunkDecoder =
        if (keyBytes.size > 300) SegmentedRc4Decoder(keyBytes) else PeriodicMaskDecoder(keyBytes)

    private fun checkBounds(chunk: ByteArray, streamPos: Long, count: Int) {
        require(streamPos >= 0L) { "流位置不能为负数: $streamPos" }
        require(count >= 0 && count <= chunk.size) { "处理长度超出缓冲区: $count (size=${chunk.size})" }
        require(streamPos <= Long.MAX_VALUE - count.toLong()) { "流位置溢出" }
    }

    private fun wrapNative(bytes: ByteArray): ByteBuffer =
        ByteBuffer.wrap(bytes).order(NATIVE_ORDER)

    private fun applyXor(
        target: ByteArray,
        targetBuf: ByteBuffer,
        targetOffset: Int,
        mask: ByteArray,
        maskBuf: ByteBuffer,
        maskOffset: Int,
        span: Int,
    ) {
        var tIdx = targetOffset
        var mIdx = maskOffset
        val unrolledEnd = targetOffset + (span and -32)
        while (tIdx < unrolledEnd) {
            targetBuf.putLong(tIdx, targetBuf.getLong(tIdx) xor maskBuf.getLong(mIdx))
            targetBuf.putLong(tIdx + 8, targetBuf.getLong(tIdx + 8) xor maskBuf.getLong(mIdx + 8))
            targetBuf.putLong(tIdx + 16, targetBuf.getLong(tIdx + 16) xor maskBuf.getLong(mIdx + 16))
            targetBuf.putLong(tIdx + 24, targetBuf.getLong(tIdx + 24) xor maskBuf.getLong(mIdx + 24))
            tIdx += 32
            mIdx += 32
        }
        val longEnd = targetOffset + (span and -8)
        while (tIdx < longEnd) {
            targetBuf.putLong(tIdx, targetBuf.getLong(tIdx) xor maskBuf.getLong(mIdx))
            tIdx += 8
            mIdx += 8
        }
        val limit = targetOffset + span
        while (tIdx < limit) {
            target[tIdx] = (target[tIdx].toInt() xor mask[mIdx].toInt()).toByte()
            tIdx++
            mIdx++
        }
    }

    private class SegmentedRc4Decoder(sourceKey: ByteArray) : ChunkDecoder {
        private val keyLen = sourceKey.size
        private val keyLenLong = keyLen.toLong()
        private val keyUnsigned = IntArray(keyLen) { sourceKey[it].toInt() and 0xFF }
        private val keyHashDouble: Double
        private val headMask = ByteArray(HEAD_SPAN)
        private val headMaskBuf = wrapNative(headMask)
        private val keystream = ByteArray(keyLen - 1 + SEGMENT_SPAN)
        private val keystreamBuf = wrapNative(keystream)

        init {
            var acc = 1u
            for (idx in 0 until keyLen) {
                val octet = keyUnsigned[idx].toUInt()
                if (octet == 0u) continue
                val product = acc * octet
                if (product <= acc) break
                acc = product
            }
            keyHashDouble = acc.toDouble()

            val sbox = IntArray(keyLen) { it and 0xFF }
            var swapIdx = 0
            for (idx in 0 until keyLen) {
                swapIdx = (swapIdx + sbox[idx] + keyUnsigned[idx]) % keyLen
                val saved = sbox[idx]
                sbox[idx] = sbox[swapIdx]
                sbox[swapIdx] = saved
            }

            var headKeyIdx = 0
            for (idx in 0 until HEAD_SPAN) {
                headMask[idx] = sourceKey[computeSegmentOffset(idx.toLong(), headKeyIdx)]
                if (++headKeyIdx == keyLen) headKeyIdx = 0
            }

            var p = 0
            var q = 0
            for (idx in keystream.indices) {
                if (++p == keyLen) p = 0
                val sp = sbox[p]
                q += sp
                if (q >= keyLen) q -= keyLen
                val sq = sbox[q]
                sbox[p] = sq
                sbox[q] = sp
                var pick = sp + sq
                if (pick >= keyLen) pick -= keyLen
                keystream[idx] = sbox[pick].toByte()
            }
        }

        private fun computeSegmentOffset(segmentId: Long, keyIndex: Int): Int {
            val factor = keyUnsigned[keyIndex]
            val rawPos = if (factor == 0) {
                Long.MAX_VALUE
            } else {
                (keyHashDouble / ((segmentId + 1L) * factor.toLong()).toDouble() * 100.0).toLong()
            }
            return (rawPos % keyLenLong).toInt()
        }

        override fun transform(chunk: ByteArray, streamPos: Long, count: Int) {
            checkBounds(chunk, streamPos, count)
            if (count == 0) return

            val targetBuf = wrapNative(chunk)
            var chunkCursor = 0
            var absPos = streamPos
            var left = count

            if (absPos < HEAD_SPAN) {
                val take = minOf(left, (HEAD_SPAN - absPos).toInt())
                applyXor(chunk, targetBuf, chunkCursor, headMask, headMaskBuf, absPos.toInt(), take)
                chunkCursor += take
                absPos += take
                left -= take
            }

            if (left <= 0) return

            var segId = absPos / SEGMENT_SPAN
            var offsetInSeg = (absPos - segId * SEGMENT_SPAN).toInt()
            var keyIdx = (segId % keyLenLong).toInt()
            while (left > 0) {
                val take = minOf(left, SEGMENT_SPAN - offsetInSeg)
                val segShift = computeSegmentOffset(segId, keyIdx)
                applyXor(chunk, targetBuf, chunkCursor, keystream, keystreamBuf, offsetInSeg + segShift, take)
                chunkCursor += take
                left -= take
                segId++
                offsetInSeg = 0
                if (++keyIdx == keyLen) keyIdx = 0
            }
        }
    }

    private class PeriodicMaskDecoder(sourceKey: ByteArray) : ChunkDecoder {
        private val periodTable = ByteArray(TABLE_CYCLE + 1)
        private val periodTableBuf = wrapNative(periodTable)

        init {
            val keyLen = sourceKey.size
            if (keyLen == 0) {
                for (pos in 0..TABLE_CYCLE) {
                    periodTable[pos] = FIXED_LUT[(pos * pos + 27) and 0xFF]
                }
            } else {
                val preRotated = ByteArray(keyLen) { slot ->
                    val shift = ((slot and 7) + 4) % 8
                    val octet = sourceKey[slot].toInt() and 0xFF
                    (((octet shl shift) or (octet ushr shift)) and 0xFF).toByte()
                }
                val keyLenLong = keyLen.toLong()
                for (pos in 0..TABLE_CYCLE) {
                    val slot = ((pos.toLong() * pos.toLong() + 71214L) % keyLenLong).toInt()
                    periodTable[pos] = preRotated[slot]
                }
            }
        }

        override fun transform(chunk: ByteArray, streamPos: Long, count: Int) {
            checkBounds(chunk, streamPos, count)
            if (count == 0) return

            val targetBuf = wrapNative(chunk)
            var chunkCursor = 0
            var absPos = streamPos
            var left = count

            if (absPos <= TABLE_CYCLE) {
                val take = minOf(left, (TABLE_CYCLE + 1L - absPos).toInt())
                applyXor(chunk, targetBuf, chunkCursor, periodTable, periodTableBuf, absPos.toInt(), take)
                chunkCursor += take
                absPos += take
                left -= take
            }

            var wrapped = (absPos % TABLE_CYCLE).toInt()
            while (left > 0) {
                val take = minOf(left, TABLE_CYCLE - wrapped)
                applyXor(chunk, targetBuf, chunkCursor, periodTable, periodTableBuf, wrapped, take)
                chunkCursor += take
                left -= take
                wrapped = 0
            }
        }
    }
}
