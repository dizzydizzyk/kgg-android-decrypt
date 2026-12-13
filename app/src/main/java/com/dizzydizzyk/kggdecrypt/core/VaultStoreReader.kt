package com.dizzydizzyk.kggdecrypt.core

import com.dizzydizzyk.kggdecrypt.util.EndianCodec.getInt32LE

/**
 * Parses Kugou Android MMKV binary store (`mggkey_multi_process`)
 * and returns raw ekey blobs indexed by track digest.
 */
class VaultStoreReader(private val rawImage: ByteArray) {
    private class EntrySlice(val offset: Int, val size: Int)

    private val lookupTable by lazy { scanOffsets() }

    fun lookupEntry(entryKey: String): ByteArray? {
        val slice = lookupTable[entryKey] ?: return null
        return rawImage.copyOfRange(slice.offset, slice.offset + slice.size)
    }

    private fun scanOffsets(): Map<String, EntrySlice> {
        if (rawImage.size < 8) return emptyMap()
        val actualSize = getInt32LE(rawImage, 0).toUInt().toLong()
        if (actualSize <= 4L) return emptyMap()
        val scanLimit = minOf(rawImage.size.toLong(), 4L + actualSize).toInt()

        val table = HashMap<String, EntrySlice>()
        var cursor = 8
        while (cursor < scanLimit) {
            val keyLenDecoded = decodeVarint(cursor, scanLimit) ?: break
            val nameBytes = keyLenDecoded.first
            cursor = keyLenDecoded.second
            if (nameBytes <= 0 || nameBytes > scanLimit - cursor) break

            val nameStart = cursor
            cursor += nameBytes

            val containerLenDecoded = decodeVarint(cursor, scanLimit) ?: break
            val containerSize = containerLenDecoded.first
            cursor = containerLenDecoded.second
            if (containerSize < 0 || containerSize > scanLimit - cursor) break
            val containerEnd = cursor + containerSize

            val decodedName = rawImage.decodeToString(nameStart, nameStart + nameBytes)
            val roundTrip = decodedName.encodeToByteArray()
            val validKey = roundTrip.size == nameBytes && matchesBytes(nameStart, roundTrip)

            if (validKey) {
                if (containerSize == 0) {
                    // MMKV deletion tombstone: remove any earlier entry for this key.
                    table.remove(decodedName)
                } else {
                    val innerLenDecoded = decodeVarint(cursor, containerEnd)
                    if (innerLenDecoded != null) {
                        val payloadSize = innerLenDecoded.first
                        val payloadStart = innerLenDecoded.second
                        if (payloadSize >= 0 && payloadStart + payloadSize == containerEnd) {
                            table[decodedName] = EntrySlice(payloadStart, payloadSize)
                        }
                    }
                }
            }
            cursor = containerEnd
        }
        return table
    }

    private fun matchesBytes(offset: Int, expected: ByteArray): Boolean {
        for (i in expected.indices) {
            if (rawImage[offset + i] != expected[i]) return false
        }
        return true
    }

    private fun decodeVarint(startPos: Int, limit: Int): Pair<Int, Int>? {
        var pos = startPos
        var acc = 0
        var bitShift = 0
        repeat(5) {
            if (pos >= limit) return null
            val octet = rawImage[pos++].toInt() and 0xFF
            if (bitShift == 28 && octet > 0x0F) return null
            acc = acc or ((octet and 0x7F) shl bitShift)
            if (octet and 0x80 == 0) return acc to pos
            bitShift += 7
        }
        return null
    }
}
