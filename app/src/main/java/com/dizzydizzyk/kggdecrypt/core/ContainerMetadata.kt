package com.dizzydizzyk.kggdecrypt.core

import com.dizzydizzyk.kggdecrypt.util.EndianCodec.getInt32LE
import com.dizzydizzyk.kggdecrypt.util.hasPrefix

internal val CONTAINER_SIGNATURE = byteArrayOf(
    0x7C, 0xD5.toByte(), 0x32, 0xEB.toByte(),
    0x86.toByte(), 0x02, 0x7F, 0x4B,
    0xA8.toByte(), 0xAF.toByte(), 0xA6.toByte(), 0x8E.toByte(),
    0x0F, 0xFF.toByte(), 0x99.toByte(), 0x14,
)

const val HEADER_PROBE_BYTES = 1024

data class ContainerMetadata(
    val payloadStart: UInt,
    val cipherVer: UInt,
    val trackDigest: String = "",
    val mediaTrackId: Long = 0L,
    val audioTier: String = "",
)

fun hasKggSignature(prefix: ByteArray): Boolean =
    prefix.size >= 24 &&
        prefix.hasPrefix(CONTAINER_SIGNATURE) &&
        getInt32LE(prefix, 20).toUInt() == 5u

fun readContainerMetadata(headerBlock: ByteArray): ContainerMetadata {
    require(headerBlock.size >= 60) { "KGG 头部数据不完整" }
    require(headerBlock.hasPrefix(CONTAINER_SIGNATURE)) { "无效的 KGG 文件标识" }

    val payloadStart = getInt32LE(headerBlock, 16).toUInt()
    require(payloadStart.toLong() in 1024L..(64L * 1024L * 1024L)) {
        "无效的 KGG 音频数据偏移: $payloadStart"
    }
    val cipherVer = getInt32LE(headerBlock, 20).toUInt()
    var trackDigest = ""
    var mediaTrackId = 0L
    var audioTier = ""
    if (cipherVer == 5u) {
        if (headerBlock.size >= 64) {
            mediaTrackId = getInt32LE(headerBlock, 0x3C).toUInt().toLong()
        }
        val digestStart = 72
        require(digestStart <= headerBlock.size) { "KGG V5 头部数据不完整" }
        val digestSize = getInt32LE(headerBlock, 68).toUInt().toInt()
        require(digestSize in 1..(headerBlock.size - digestStart)) {
            "无效的 KGG 音频哈希长度: $digestSize"
        }
        require(digestSize.toLong() <= payloadStart.toLong() - digestStart.toLong()) {
            "KGG 音频哈希区域与音频数据重叠"
        }
        trackDigest = headerBlock.decodeToString(digestStart, digestStart + digestSize)

        val tierLenPos = 0x68
        if (headerBlock.size >= tierLenPos + 4) {
            val tierLen = getInt32LE(headerBlock, tierLenPos).toUInt().toInt()
            val tierStart = 0x6C
            if (tierLen in 1..32 && tierStart + tierLen <= headerBlock.size) {
                audioTier = headerBlock.decodeToString(tierStart, tierStart + tierLen)
            }
        }
    }

    return ContainerMetadata(
        payloadStart = payloadStart,
        cipherVer = cipherVer,
        trackDigest = trackDigest,
        mediaTrackId = mediaTrackId,
        audioTier = audioTier,
    )
}
