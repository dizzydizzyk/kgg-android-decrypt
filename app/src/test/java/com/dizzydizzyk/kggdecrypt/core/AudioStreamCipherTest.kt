package com.dizzydizzyk.kggdecrypt.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.math.abs
import kotlin.math.tan

class AudioStreamCipherTest {
    private fun synthKey(len: Int, seed: Int): ByteArray =
        ByteArray(len) { ((abs(tan(seed + it * 0.37)) * 251).toInt() + 1).toByte() }

    private val longKeys = listOf(
        synthKey(301, 1),
        synthKey(512, 2),
        synthKey(768, 3),
        ByteArray(400) { if (it % 37 == 0) 0 else (it * 11 + 5).toByte() },
        ByteArray(512),
    )

    @Test
    fun segmentedRc4MatchesBaselineAtBoundaries() {
        val positions = longArrayOf(0, 1, 7, 8, 31, 32, 127, 128, 129, 5119, 5120, 5121, 10239, 327_680)
        val spans = intArrayOf(0, 1, 7, 8, 9, 31, 32, 33, 63, 64, 65, 127, 128, 129, 5119, 5120, 5121, 10241)
        for (secret in longKeys) {
            val decoder = AudioStreamCipher.buildDecoder(secret)
            for (pos in positions) {
                for (span in spans) {
                    val sample = ByteArray(span) { (it * 7 + pos.toInt()).toByte() }
                    val expected = sample.copyOf().also { BaselineRc4(secret).apply(it, pos) }
                    val actual = sample.copyOf().also { decoder.transform(it, pos) }
                    assertArrayEquals("len=${secret.size} pos=$pos span=$span", expected, actual)
                }
            }
        }
    }

    @Test
    fun chunkedStreamMatchesWholeAndLeavesGuardBytesIntact() {
        val secret = synthKey(768, 9)
        val sample = ByteArray(2 * AudioStreamCipher.CHUNK_CAPACITY + 777) { (it * 13 + 1).toByte() }
        val expected = sample.copyOf().also { BaselineRc4(secret).apply(it, 0L) }

        val decoder = AudioStreamCipher.buildDecoder(secret)
        val slab = ByteArray(AudioStreamCipher.CHUNK_CAPACITY)
        val actual = ByteArray(sample.size)
        var cursor = 0
        while (cursor < sample.size) {
            val take = minOf(slab.size, sample.size - cursor)
            sample.copyInto(slab, 0, cursor, cursor + take)
            slab.fill(0x5A, take)
            decoder.transform(slab, cursor.toLong(), take)
            assertArrayEquals(ByteArray(slab.size - take) { 0x5A }, slab.copyOfRange(take, slab.size))
            slab.copyInto(actual, cursor, 0, take)
            cursor += take
        }
        assertArrayEquals(expected, actual)
    }

    @Test
    fun segmentedRc4SupportsHighStreamPositions() {
        val secret = synthKey(512, 4)
        val decoder = AudioStreamCipher.buildDecoder(secret)
        val startPos = Long.MAX_VALUE - 8193L
        val sample = ByteArray(8193) { (it * 7 + 3).toByte() }
        val expected = sample.copyOf().also { BaselineRc4(secret).apply(it, startPos) }
        val actual = sample.copyOf().also { decoder.transform(it, startPos) }
        assertArrayEquals(expected, actual)
    }

    @Test
    fun periodicMaskModesMatchBaselineAcrossCycle() {
        val positions = longArrayOf(0, 1, 0x7FFE, 0x7FFF, 0x8000, 0xFFFE, 0xFFFF, 123_456_789L)
        val spans = intArrayOf(0, 1, 2, 100, 70_000)
        val shortKeys = listOf(synthKey(1, 4), synthKey(7, 5), synthKey(300, 7))
        for (pos in positions) {
            for (span in spans) {
                val sample = ByteArray(span) { (it * 3 + 11).toByte() }
                for (secret in shortKeys) {
                    val expected = sample.copyOf().also { BaselineMap(secret).apply(it, pos) }
                    val actual = sample.copyOf().also { AudioStreamCipher.buildDecoder(secret).transform(it, pos) }
                    assertArrayEquals("short len=${secret.size} pos=$pos span=$span", expected, actual)
                }
                val expectedFixed = sample.copyOf().also { BaselineFixed.apply(it, pos) }
                val actualFixed = sample.copyOf().also { AudioStreamCipher.buildDecoder(ByteArray(0)).transform(it, pos) }
                assertArrayEquals("fixed pos=$pos span=$span", expectedFixed, actualFixed)
            }
        }
    }

    @Test
    fun rejectsInvalidBounds() {
        val slab = ByteArray(16)
        val decoders = listOf(
            AudioStreamCipher.buildDecoder(synthKey(512, 1)),
            AudioStreamCipher.buildDecoder(synthKey(16, 1)),
            AudioStreamCipher.buildDecoder(ByteArray(0)),
        )
        for (decoder in decoders) {
            assertThrows(IllegalArgumentException::class.java) { decoder.transform(slab, -1L) }
            assertThrows(IllegalArgumentException::class.java) { decoder.transform(slab, 0L, slab.size + 1) }
            assertThrows(IllegalArgumentException::class.java) { decoder.transform(slab, 0L, -1) }
            assertThrows(IllegalArgumentException::class.java) { decoder.transform(slab, Long.MAX_VALUE) }
        }
    }

    private class BaselineRc4(private val secret: ByteArray) {
        private val len = secret.size
        private val perm = ByteArray(len) { it.toByte() }
        private var hashAcc = 1u

        init {
            var j = 0
            for (i in 0 until len) {
                j = (j + (perm[i].toInt() and 0xFF) + (secret[i % len].toInt() and 0xFF)) % len
                val t = perm[i]
                perm[i] = perm[j]
                perm[j] = t
            }
            for (i in 0 until len) {
                val v = (secret[i].toInt() and 0xFF).toUInt()
                if (v == 0u) continue
                val next = hashAcc * v
                if (next == 0u || next <= hashAcc) break
                hashAcc = next
            }
        }

        fun apply(buf: ByteArray, startPos: Long) {
            var cur = startPos
            var rem = buf.size
            var outIdx = 0
            if (cur < 128L) {
                val take = minOf(rem, (128L - cur).toInt())
                for (i in 0 until take) {
                    buf[outIdx + i] = (buf[outIdx + i].toInt() xor secret[segSkip(cur + i)].toInt()).toByte()
                }
                cur += take
                rem -= take
                outIdx += take
            }
            while (rem > 0) {
                val take = minOf(rem, (5120L - cur % 5120L).toInt())
                val s = perm.copyOf()
                var a = 0
                var b = 0
                val drop = (cur % 5120L).toInt() + segSkip(cur / 5120L)
                for (i in -drop until take) {
                    a = (a + 1) % len
                    b = ((s[a].toInt() and 0xFF) + b) % len
                    val t = s[a]
                    s[a] = s[b]
                    s[b] = t
                    if (i >= 0) {
                        val mask = s[((s[a].toInt() and 0xFF) + (s[b].toInt() and 0xFF)) % len]
                        buf[outIdx + i] = (buf[outIdx + i].toInt() xor mask.toInt()).toByte()
                    }
                }
                cur += take
                rem -= take
                outIdx += take
            }
        }

        private fun segSkip(segId: Long): Int {
            val factor = secret[(segId % len.toLong()).toInt()].toInt() and 0xFF
            val raw = (hashAcc.toDouble() / ((segId + 1L) * factor).toDouble() * 100.0).toLong()
            return abs(raw % len.toLong()).toInt()
        }
    }

    private class BaselineMap(private val secret: ByteArray) {
        fun apply(buf: ByteArray, startPos: Long) {
            for (i in buf.indices) {
                var o = startPos + i
                if (o > 0x7FFF) o %= 0x7FFFL
                val slot = ((o * o + 71214L) % secret.size.toLong()).toInt()
                val rot = ((slot and 7) + 4) % 8
                val v = secret[slot].toInt() and 0xFF
                val mask = ((v shl rot) or (v ushr rot)) and 0xFF
                buf[i] = (buf[i].toInt() xor mask).toByte()
            }
        }
    }

    private object BaselineFixed {
        private val lut = byteArrayOf(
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

        fun apply(buf: ByteArray, startPos: Long) {
            for (i in buf.indices) {
                var o = startPos + i
                if (o > 0x7FFF) o %= 0x7FFFL
                val slot = ((o * o + 27L) and 0xFFL).toInt()
                buf[i] = (buf[i].toInt() xor (lut[slot].toInt() and 0xFF)).toByte()
            }
        }
    }
}
