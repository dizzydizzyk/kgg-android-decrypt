package com.dizzydizzyk.kggdecrypt.core

import com.dizzydizzyk.kggdecrypt.util.EndianCodec.getInt32BE
import com.dizzydizzyk.kggdecrypt.util.EndianCodec.getInt32LE
import com.dizzydizzyk.kggdecrypt.util.EndianCodec.putInt32BE
import com.dizzydizzyk.kggdecrypt.util.EndianCodec.putInt32LE
import com.dizzydizzyk.kggdecrypt.util.StreamIo
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64

data class EmbeddedPicture(
    val pictureType: Int = 3, // 3 = Front cover
    val mimeType: String = "image/jpeg",
    val description: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val colorDepth: Int = 0,
    val indexedColors: Int = 0,
    val data: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EmbeddedPicture) return false
        return pictureType == other.pictureType &&
            mimeType == other.mimeType &&
            description == other.description &&
            width == other.width &&
            height == other.height &&
            colorDepth == other.colorDepth &&
            indexedColors == other.indexedColors &&
            data.contentEquals(other.data)
    }

    override fun hashCode(): Int {
        var result = pictureType
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + description.hashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + colorDepth
        result = 31 * result + indexedColors
        result = 31 * result + data.contentHashCode()
        return result
    }
}

data class AudioTagMetadata(
    val vendor: String = "",
    val comments: List<Pair<String, String>> = emptyList(),
    val pictures: List<EmbeddedPicture> = emptyList(),
) {
    val isEmpty: Boolean get() = comments.isEmpty() && pictures.isEmpty()

    fun firstValue(vararg keys: String): String? {
        for (target in keys) {
            val hit = comments.firstOrNull { (k, v) -> k.equals(target, ignoreCase = true) && v.isNotBlank() }
            if (hit != null) return hit.second.trim()
        }
        return null
    }

    fun allValues(vararg keys: String): List<String> = comments
        .filter { (k, v) -> v.isNotBlank() && keys.any { k.equals(it, ignoreCase = true) } }
        .map { it.second.trim() }
        .distinct()

    companion object {
        val EMPTY = AudioTagMetadata()
    }
}

enum class OggStreamCodec {
    VORBIS,
    OPUS,
    OGG_FLAC,
}

data class OggAudioProbe(
    val metadata: AudioTagMetadata = AudioTagMetadata.EMPTY,
    val codec: OggStreamCodec? = null,
    val nominalBitrateKbps: Int? = null,
    val estimatedHeaderBytes: Long = 0L,
) {
    companion object {
        val EMPTY = OggAudioProbe()
    }
}

/**
 * Pure-Kotlin OGG container packet reader that extracts Vorbis Comments / OpusTags / Ogg-FLAC tags,
 * stream codec, nominal bitrate, and embedded cover art (METADATA_BLOCK_PICTURE / COVERART)
 * without reading the entire audio stream.
 */
object OggMetadataParser {
    private val OGG_CAPTURE = byteArrayOf('O'.code.toByte(), 'g'.code.toByte(), 'g'.code.toByte(), 'S'.code.toByte())
    private val VORBIS_ID_PREFIX = byteArrayOf(0x01, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte())
    private val VORBIS_COMMENT_PREFIX = byteArrayOf(0x03, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte())
    private val OPUS_HEAD_PREFIX = "OpusHead".encodeToByteArray()
    private val OPUS_TAGS_PREFIX = "OpusTags".encodeToByteArray()
    private val OGG_FLAC_PREFIX = byteArrayOf(0x7F, 'F'.code.toByte(), 'L'.code.toByte(), 'A'.code.toByte(), 'C'.code.toByte())

    private const val MAX_PACKET_BYTES = 16 * 1024 * 1024 // 16 MiB safety cap
    private const val MAX_HEADER_PAGES = 1024

    fun parse(input: InputStream): AudioTagMetadata = parseWithInfo(input).metadata

    fun parseWithInfo(input: InputStream): OggAudioProbe {
        return runCatching { parseInternal(input) }.getOrDefault(OggAudioProbe.EMPTY)
    }

    private fun parseInternal(input: InputStream): OggAudioProbe {
        var codec: OggStreamCodec? = null
        var nominalBitrateKbps: Int? = null
        var headerBytesRead = 0L
        var targetSerial: Int? = null
        var packetIndex = 0
        val currentPacket = ByteArrayOutputStream()
        var packetTooLarge = false

        var oggFlacVendor = ""
        val oggFlacComments = mutableListOf<Pair<String, String>>()
        val oggFlacPictures = mutableListOf<EmbeddedPicture>()

        val pageHeader = ByteArray(27)
        val skipScratch = ByteArray(4096)
        var pageCount = 0

        while (pageCount < MAX_HEADER_PAGES) {
            if (!StreamIo.readFullyOrEof(input, pageHeader, 0, 27)) break
            if (!matchesAt(pageHeader, 0, OGG_CAPTURE)) break
            pageCount++

            val headerType = pageHeader[5].toInt() and 0xFF
            val serial = getInt32LE(pageHeader, 14)
            val segmentCount = pageHeader[26].toInt() and 0xFF
            val lacing = ByteArray(segmentCount)
            if (!StreamIo.readFullyOrEof(input, lacing, 0, segmentCount)) break

            var pageBodySize = 0
            for (b in lacing) {
                pageBodySize += b.toInt() and 0xFF
            }
            headerBytesRead += 27L + segmentCount + pageBodySize

            if (targetSerial == null) {
                targetSerial = serial
            } else if (serial != targetSerial) {
                if (!StreamIo.skipFully(input, pageBodySize.toLong(), skipScratch)) break
                continue
            }

            val isContinued = (headerType and 0x01) != 0
            if (!isContinued && currentPacket.size() > 0) {
                currentPacket.reset()
                packetTooLarge = false
            }

            val segScratch = ByteArray(256)
            for (seg in lacing) {
                val segLen = seg.toInt() and 0xFF
                if (segLen > 0) {
                    if (!StreamIo.readFullyOrEof(input, segScratch, 0, segLen)) {
                        return finishProbe(
                            codec = codec,
                            nominalBitrateKbps = nominalBitrateKbps,
                            headerBytesRead = headerBytesRead,
                            oggFlacVendor = oggFlacVendor,
                            oggFlacComments = oggFlacComments,
                            oggFlacPictures = oggFlacPictures,
                        )
                    }
                    if (!packetTooLarge) {
                        if (currentPacket.size() + segLen <= MAX_PACKET_BYTES) {
                            currentPacket.write(segScratch, 0, segLen)
                        } else {
                            packetTooLarge = true
                            currentPacket.reset()
                        }
                    }
                }

                if (segLen < 255) {
                    val packetBytes = if (packetTooLarge) ByteArray(0) else currentPacket.toByteArray()
                    currentPacket.reset()
                    packetTooLarge = false

                    if (packetIndex == 0) {
                        codec = when {
                            matchesAt(packetBytes, 0, VORBIS_ID_PREFIX) -> OggStreamCodec.VORBIS
                            matchesAt(packetBytes, 0, OPUS_HEAD_PREFIX) -> OggStreamCodec.OPUS
                            matchesAt(packetBytes, 0, OGG_FLAC_PREFIX) -> OggStreamCodec.OGG_FLAC
                            else -> return OggAudioProbe.EMPTY
                        }
                        if (codec == OggStreamCodec.VORBIS) {
                            nominalBitrateKbps = parseVorbisNominalBitrateKbps(packetBytes)
                        }
                    } else {
                        when (codec) {
                            OggStreamCodec.VORBIS -> {
                                val meta = if (matchesAt(packetBytes, 0, VORBIS_COMMENT_PREFIX)) {
                                    parseVorbisCommentBlock(packetBytes, VORBIS_COMMENT_PREFIX.size)
                                } else {
                                    AudioTagMetadata.EMPTY
                                }
                                return OggAudioProbe(
                                    metadata = meta,
                                    codec = codec,
                                    nominalBitrateKbps = nominalBitrateKbps,
                                    estimatedHeaderBytes = headerBytesRead,
                                )
                            }
                            OggStreamCodec.OPUS -> {
                                val meta = if (matchesAt(packetBytes, 0, OPUS_TAGS_PREFIX)) {
                                    parseVorbisCommentBlock(packetBytes, OPUS_TAGS_PREFIX.size)
                                } else {
                                    AudioTagMetadata.EMPTY
                                }
                                return OggAudioProbe(
                                    metadata = meta,
                                    codec = codec,
                                    nominalBitrateKbps = nominalBitrateKbps,
                                    estimatedHeaderBytes = headerBytesRead,
                                )
                            }
                            OggStreamCodec.OGG_FLAC -> {
                                if (packetBytes.size >= 4) {
                                    val firstByte = packetBytes[0].toInt() and 0xFF
                                    val isLast = (firstByte and 0x80) != 0
                                    val blockType = firstByte and 0x7F
                                    val blockLen =
                                        ((packetBytes[1].toInt() and 0xFF) shl 16) or
                                            ((packetBytes[2].toInt() and 0xFF) shl 8) or
                                            (packetBytes[3].toInt() and 0xFF)
                                    if (4 + blockLen <= packetBytes.size) {
                                        when (blockType) {
                                            4 -> {
                                                val parsed = parseVorbisCommentBlock(packetBytes, 4, 4 + blockLen)
                                                oggFlacVendor = parsed.vendor
                                                oggFlacComments.addAll(parsed.comments)
                                                oggFlacPictures.addAll(parsed.pictures)
                                            }
                                            6 -> {
                                                parseFlacPictureBlock(packetBytes, 4, 4 + blockLen)?.let {
                                                    oggFlacPictures.add(it)
                                                }
                                            }
                                        }
                                    }
                                    if (isLast) {
                                        return OggAudioProbe(
                                            metadata = AudioTagMetadata(
                                                vendor = oggFlacVendor,
                                                comments = oggFlacComments.toList(),
                                                pictures = oggFlacPictures.toList(),
                                            ),
                                            codec = codec,
                                            nominalBitrateKbps = nominalBitrateKbps,
                                            estimatedHeaderBytes = headerBytesRead,
                                        )
                                    }
                                }
                            }
                            null -> return OggAudioProbe.EMPTY
                        }
                    }
                    packetIndex++
                }
            }
        }
        return finishProbe(
            codec = codec,
            nominalBitrateKbps = nominalBitrateKbps,
            headerBytesRead = headerBytesRead,
            oggFlacVendor = oggFlacVendor,
            oggFlacComments = oggFlacComments,
            oggFlacPictures = oggFlacPictures,
        )
    }

    private fun parseVorbisNominalBitrateKbps(packetBytes: ByteArray): Int? {
        if (packetBytes.size < 28) return null
        val maxBps = getInt32LE(packetBytes, 16)
        val nomBps = getInt32LE(packetBytes, 20)
        val minBps = getInt32LE(packetBytes, 24)
        return when {
            nomBps > 0 -> ((nomBps.toLong() + 500L) / 1000L).toInt().takeIf { it > 0 }
            maxBps > 0 && minBps > 0 -> (((maxBps.toLong() + minBps.toLong()) / 2L + 500L) / 1000L).toInt().takeIf { it > 0 }
            maxBps > 0 -> ((maxBps.toLong() + 500L) / 1000L).toInt().takeIf { it > 0 }
            else -> null
        }
    }

    private fun finishProbe(
        codec: OggStreamCodec?,
        nominalBitrateKbps: Int?,
        headerBytesRead: Long,
        oggFlacVendor: String,
        oggFlacComments: List<Pair<String, String>>,
        oggFlacPictures: List<EmbeddedPicture>,
    ): OggAudioProbe {
        val metadata = if (codec == OggStreamCodec.OGG_FLAC) {
            AudioTagMetadata(vendor = oggFlacVendor, comments = oggFlacComments, pictures = oggFlacPictures)
        } else {
            AudioTagMetadata.EMPTY
        }
        return OggAudioProbe(
            metadata = metadata,
            codec = codec,
            nominalBitrateKbps = nominalBitrateKbps,
            estimatedHeaderBytes = headerBytesRead,
        )
    }

    internal fun parseVorbisCommentBlock(
        data: ByteArray,
        startOffset: Int,
        endOffset: Int = data.size,
    ): AudioTagMetadata {
        var pos = startOffset
        if (pos + 4 > endOffset) return AudioTagMetadata.EMPTY

        val vendorLen = getInt32LE(data, pos)
        pos += 4
        if (vendorLen < 0 || pos + vendorLen > endOffset) return AudioTagMetadata.EMPTY
        val vendor = String(data, pos, vendorLen, Charsets.UTF_8)
        pos += vendorLen

        if (pos + 4 > endOffset) return AudioTagMetadata(vendor = vendor)
        val commentCount = getInt32LE(data, pos)
        pos += 4
        if (commentCount < 0) return AudioTagMetadata(vendor = vendor)

        val comments = mutableListOf<Pair<String, String>>()
        val pictures = mutableListOf<EmbeddedPicture>()
        var legacyCoverData: ByteArray? = null
        var legacyCoverMime = "image/jpeg"

        for (i in 0 until commentCount) {
            if (pos + 4 > endOffset) break
            val len = getInt32LE(data, pos)
            pos += 4
            if (len < 0 || pos + len > endOffset) break

            val entry = String(data, pos, len, Charsets.UTF_8)
            pos += len

            val eqIdx = entry.indexOf('=')
            if (eqIdx <= 0) continue
            val key = entry.substring(0, eqIdx).trim()
            val value = entry.substring(eqIdx + 1)

            when {
                key.equals("METADATA_BLOCK_PICTURE", ignoreCase = true) -> {
                    runCatching { Base64.getMimeDecoder().decode(value) }
                        .getOrNull()
                        ?.let { decoded -> parseFlacPictureBlock(decoded, 0, decoded.size) }
                        ?.let { pictures.add(it) }
                }
                key.equals("COVERART", ignoreCase = true) -> {
                    legacyCoverData = runCatching { Base64.getMimeDecoder().decode(value) }.getOrNull()
                }
                key.equals("COVERARTMIME", ignoreCase = true) -> {
                    if (value.isNotBlank()) legacyCoverMime = value.trim()
                }
                else -> {
                    comments.add(key to value)
                }
            }
        }

        if (pictures.isEmpty() && legacyCoverData != null && legacyCoverData.isNotEmpty()) {
            pictures.add(
                EmbeddedPicture(
                    pictureType = 3,
                    mimeType = legacyCoverMime,
                    data = legacyCoverData,
                ),
            )
        }

        return AudioTagMetadata(
            vendor = vendor,
            comments = comments,
            pictures = pictures,
        )
    }

    internal fun parseFlacPictureBlock(
        data: ByteArray,
        startOffset: Int,
        endOffset: Int,
    ): EmbeddedPicture? {
        var pos = startOffset
        if (pos + 8 > endOffset) return null

        val pictureType = getInt32BE(data, pos)
        pos += 4

        val mimeLen = getInt32BE(data, pos)
        pos += 4
        if (mimeLen < 0 || pos + mimeLen + 4 > endOffset) return null
        val mimeType = String(data, pos, mimeLen, Charsets.US_ASCII).ifBlank { "image/jpeg" }
        pos += mimeLen

        val descLen = getInt32BE(data, pos)
        pos += 4
        if (descLen < 0 || pos + descLen + 20 > endOffset) return null
        val description = String(data, pos, descLen, Charsets.UTF_8)
        pos += descLen

        val width = getInt32BE(data, pos); pos += 4
        val height = getInt32BE(data, pos); pos += 4
        val colorDepth = getInt32BE(data, pos); pos += 4
        val indexedColors = getInt32BE(data, pos); pos += 4
        val imgLen = getInt32BE(data, pos); pos += 4

        if (imgLen <= 0 || pos + imgLen > endOffset) return null
        val imgBytes = data.copyOfRange(pos, pos + imgLen)

        return EmbeddedPicture(
            pictureType = pictureType,
            mimeType = mimeType,
            description = description,
            width = width,
            height = height,
            colorDepth = colorDepth,
            indexedColors = indexedColors,
            data = imgBytes,
        )
    }

    private fun matchesAt(buf: ByteArray, offset: Int, pattern: ByteArray): Boolean {
        if (offset + pattern.size > buf.size) return false
        for (i in pattern.indices) {
            if (buf[offset + i] != pattern[i]) return false
        }
        return true
    }
}

/**
 * Serializes [AudioTagMetadata] into a standard ID3v2.3 tag (UTF-16LE with BOM) for universal
 * compatibility across Android, Windows, macOS, car stereos, and hardware players.
 */
object Id3v2TagWriter {
    fun build(metadata: AudioTagMetadata): ByteArray {
        if (metadata.isEmpty) return ByteArray(0)

        val frames = ByteArrayOutputStream()

        metadata.firstValue("TITLE")?.let { writeTextFrame(frames, "TIT2", it) }

        val artists = metadata.allValues("ARTIST")
        if (artists.isNotEmpty()) {
            writeTextFrame(frames, "TPE1", artists.joinToString(" / "))
        }

        metadata.firstValue("ALBUM")?.let { writeTextFrame(frames, "TALB", it) }
        metadata.firstValue("ALBUMARTIST", "ALBUM ARTIST")?.let { writeTextFrame(frames, "TPE2", it) }
        metadata.firstValue("COMPOSER")?.let { writeTextFrame(frames, "TCOM", it) }

        val genres = metadata.allValues("GENRE")
        if (genres.isNotEmpty()) {
            writeTextFrame(frames, "TCON", genres.joinToString(" / "))
        }

        val year = metadata.firstValue("DATE", "YEAR")?.let { extractYear(it) }
        if (!year.isNullOrBlank()) {
            writeTextFrame(frames, "TYER", year)
        }

        val trackNumber = metadata.firstValue("TRACKNUMBER")
        if (!trackNumber.isNullOrBlank()) {
            val trackTotal = metadata.firstValue("TRACKTOTAL", "TOTALTRACKS")
            val formatted = if (!trackTotal.isNullOrBlank() && '/' !in trackNumber) {
                "$trackNumber/$trackTotal"
            } else {
                trackNumber
            }
            writeTextFrame(frames, "TRCK", formatted)
        }

        val discNumber = metadata.firstValue("DISCNUMBER")
        if (!discNumber.isNullOrBlank()) {
            val discTotal = metadata.firstValue("DISCTOTAL", "TOTALDISCS")
            val formatted = if (!discTotal.isNullOrBlank() && '/' !in discNumber) {
                "$discNumber/$discTotal"
            } else {
                discNumber
            }
            writeTextFrame(frames, "TPOS", formatted)
        }

        metadata.firstValue("COMMENT", "DESCRIPTION")?.let { writeLangTextFrame(frames, "COMM", it) }
        metadata.firstValue("LYRICS", "UNSYNCEDLYRICS")?.let { writeLangTextFrame(frames, "USLT", it) }

        for (picture in metadata.pictures) {
            if (picture.data.isNotEmpty()) {
                writeApicFrame(frames, picture)
            }
        }

        val body = frames.toByteArray()
        if (body.isEmpty()) return ByteArray(0)

        val result = ByteArray(10 + body.size)
        result[0] = 'I'.code.toByte()
        result[1] = 'D'.code.toByte()
        result[2] = '3'.code.toByte()
        result[3] = 3 // ID3v2.3
        result[4] = 0
        result[5] = 0 // flags
        writeSynchsafeInt(result, 6, body.size)
        body.copyInto(result, 10)
        return result
    }

    private fun extractYear(raw: String): String? {
        val match = Regex("(\\d{4})").find(raw)
        return match?.groupValues?.get(1)
    }

    private fun writeTextFrame(out: ByteArrayOutputStream, frameId: String, text: String) {
        val utf16 = encodeUtf16LeWithBom(text)
        val payload = ByteArray(1 + utf16.size)
        payload[0] = 0x01 // UTF-16 with BOM
        utf16.copyInto(payload, 1)
        writeFrame(out, frameId, payload)
    }

    private fun writeLangTextFrame(out: ByteArrayOutputStream, frameId: String, text: String) {
        val utf16 = encodeUtf16LeWithBom(text)
        val body = ByteArrayOutputStream(8 + utf16.size)
        body.write(0x01) // UTF-16 with BOM
        body.write('e'.code)
        body.write('n'.code)
        body.write('g'.code)
        // Empty short content descriptor (UTF-16 BOM + 0x0000 terminator)
        body.write(0xFF)
        body.write(0xFE)
        body.write(0x00)
        body.write(0x00)
        body.write(utf16)
        writeFrame(out, frameId, body.toByteArray())
    }

    private fun writeApicFrame(out: ByteArrayOutputStream, picture: EmbeddedPicture) {
        val mimeBytes = picture.mimeType.ifBlank { "image/jpeg" }.toByteArray(Charsets.ISO_8859_1)
        val hasDescription = picture.description.isNotBlank()
        val body = ByteArrayOutputStream(16 + mimeBytes.size + picture.data.size)
        body.write(if (hasDescription) 0x01 else 0x00)
        body.write(mimeBytes)
        body.write(0x00)
        body.write(picture.pictureType and 0xFF)
        if (hasDescription) {
            body.write(encodeUtf16LeWithBom(picture.description))
            body.write(0x00)
            body.write(0x00)
        } else {
            body.write(0x00)
        }
        body.write(picture.data)
        writeFrame(out, "APIC", body.toByteArray())
    }

    private fun writeFrame(out: ByteArrayOutputStream, frameId: String, payload: ByteArray) {
        require(frameId.length == 4)
        out.write(frameId.toByteArray(Charsets.US_ASCII))
        val sizeBytes = ByteArray(4)
        putInt32BE(sizeBytes, 0, payload.size)
        out.write(sizeBytes)
        out.write(0x00)
        out.write(0x00)
        out.write(payload)
    }

    private fun encodeUtf16LeWithBom(text: String): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_16LE)
        val out = ByteArray(2 + bytes.size)
        out[0] = 0xFF.toByte()
        out[1] = 0xFE.toByte()
        bytes.copyInto(out, 2)
        return out
    }

    private fun writeSynchsafeInt(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = ((value ushr 21) and 0x7F).toByte()
        dest[offset + 1] = ((value ushr 14) and 0x7F).toByte()
        dest[offset + 2] = ((value ushr 7) and 0x7F).toByte()
        dest[offset + 3] = (value and 0x7F).toByte()
    }
}

/**
 * Builds spec-compliant FLAC STREAMINFO, VORBIS_COMMENT, and PICTURE metadata blocks.
 */
object FlacMetadataWriter {
    private val FLAC_MAGIC = "fLaC".encodeToByteArray()
    private val OGG_INTERNAL_KEYS = setOf("end", "endserial", "endgran")
    private const val MAX_BLOCK_LENGTH = 0xFFFFFF // 24-bit unsigned max (~16 MiB)
    private const val STREAMINFO_SIZE = 34

    fun patchStreamInfo(
        templateStreamInfo: ByteArray?,
        sampleRate: Int,
        channelCount: Int,
        bitsPerSample: Int,
        totalSamples: Long,
        minFrameSize: Int,
        maxFrameSize: Int,
        pcmMd5: ByteArray,
        defaultBlockSize: Int = 4096,
    ): ByteArray {
        val info = if (templateStreamInfo != null && templateStreamInfo.size == STREAMINFO_SIZE) {
            templateStreamInfo.copyOf()
        } else {
            ByteArray(STREAMINFO_SIZE).also { arr ->
                arr[0] = ((defaultBlockSize ushr 8) and 0xFF).toByte()
                arr[1] = (defaultBlockSize and 0xFF).toByte()
                arr[2] = ((defaultBlockSize ushr 8) and 0xFF).toByte()
                arr[3] = (defaultBlockSize and 0xFF).toByte()
            }
        }

        val safeMinFrame = minFrameSize.coerceIn(0, MAX_BLOCK_LENGTH)
        val safeMaxFrame = maxFrameSize.coerceIn(0, MAX_BLOCK_LENGTH)
        putInt24BE(info, 4, safeMinFrame)
        putInt24BE(info, 7, safeMaxFrame)

        val packed = ((sampleRate.toLong() and 0xFFFFFL) shl 44) or
            (((channelCount - 1).coerceIn(0, 7).toLong() and 0x7L) shl 41) or
            (((bitsPerSample - 1).coerceIn(0, 31).toLong() and 0x1FL) shl 36) or
            (totalSamples.coerceAtLeast(0L) and 0xFFFFFFFFFL)

        for (i in 0 until 8) {
            info[10 + i] = ((packed ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }

        if (pcmMd5.size == 16) {
            pcmMd5.copyInto(info, 18)
        }
        return info
    }

    fun writeHeaderAndMetadata(
        out: OutputStream,
        streamInfo: ByteArray,
        metadata: AudioTagMetadata,
    ) {
        require(streamInfo.size == STREAMINFO_SIZE) { "STREAMINFO 必须为 34 字节" }

        val extraBlocks = mutableListOf<Pair<Int, ByteArray>>()
        if (metadata.comments.isNotEmpty() || metadata.vendor.isNotBlank()) {
            val commentBlock = buildVorbisCommentBlock(metadata)
            if (commentBlock.size <= MAX_BLOCK_LENGTH) {
                extraBlocks.add(4 to commentBlock)
            }
        }
        for (pic in metadata.pictures) {
            if (pic.data.isEmpty()) continue
            val picBlock = buildPictureBlock(pic)
            if (picBlock.size <= MAX_BLOCK_LENGTH) {
                extraBlocks.add(6 to picBlock)
            }
        }

        out.write(FLAC_MAGIC)
        writeMetadataBlock(
            out = out,
            blockType = 0,
            isLast = extraBlocks.isEmpty(),
            payload = streamInfo,
        )
        extraBlocks.forEachIndexed { index, (blockType, payload) ->
            writeMetadataBlock(
                out = out,
                blockType = blockType,
                isLast = index == extraBlocks.lastIndex,
                payload = payload,
            )
        }
    }

    internal fun buildVorbisCommentBlock(metadata: AudioTagMetadata): ByteArray {
        val filtered = metadata.comments.filterNot { (key, _) ->
            key.lowercase() in OGG_INTERNAL_KEYS
        }
        val out = ByteArrayOutputStream()
        val vendorBytes = metadata.vendor.ifBlank { "KggDecrypt" }.toByteArray(Charsets.UTF_8)
        writeInt32LE(out, vendorBytes.size)
        out.write(vendorBytes)
        writeInt32LE(out, filtered.size)
        for ((key, value) in filtered) {
            val entryBytes = "$key=$value".toByteArray(Charsets.UTF_8)
            writeInt32LE(out, entryBytes.size)
            out.write(entryBytes)
        }
        return out.toByteArray()
    }

    internal fun buildPictureBlock(picture: EmbeddedPicture): ByteArray {
        val mimeBytes = picture.mimeType.ifBlank { "image/jpeg" }.toByteArray(Charsets.US_ASCII)
        val descBytes = picture.description.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream(32 + mimeBytes.size + descBytes.size + picture.data.size)
        writeInt32BE(out, picture.pictureType)
        writeInt32BE(out, mimeBytes.size)
        out.write(mimeBytes)
        writeInt32BE(out, descBytes.size)
        out.write(descBytes)
        writeInt32BE(out, picture.width)
        writeInt32BE(out, picture.height)
        writeInt32BE(out, picture.colorDepth)
        writeInt32BE(out, picture.indexedColors)
        writeInt32BE(out, picture.data.size)
        out.write(picture.data)
        return out.toByteArray()
    }

    private fun writeMetadataBlock(
        out: OutputStream,
        blockType: Int,
        isLast: Boolean,
        payload: ByteArray,
    ) {
        val header = ByteArray(4)
        header[0] = ((if (isLast) 0x80 else 0x00) or (blockType and 0x7F)).toByte()
        putInt24BE(header, 1, payload.size)
        out.write(header)
        out.write(payload)
    }

    private fun putInt24BE(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = ((value ushr 16) and 0xFF).toByte()
        dest[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dest[offset + 2] = (value and 0xFF).toByte()
    }

    private fun writeInt32LE(out: ByteArrayOutputStream, value: Int) {
        val buf = ByteArray(4)
        putInt32LE(buf, 0, value)
        out.write(buf)
    }

    private fun writeInt32BE(out: ByteArrayOutputStream, value: Int) {
        val buf = ByteArray(4)
        putInt32BE(buf, 0, value)
        out.write(buf)
    }
}
