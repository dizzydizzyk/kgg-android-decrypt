package com.dizzydizzyk.kggdecrypt.core

import com.dizzydizzyk.kggdecrypt.util.StreamIo
import com.dizzydizzyk.kggdecrypt.util.hasPrefix
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * End-to-end stream decryption pipeline for a single KGG V5 file.
 */
object TrackDecryptPipeline {
    private val SIG_ID3 = "ID3".encodeToByteArray()
    private val SIG_FLAC = "fLaC".encodeToByteArray()
    private val SIG_OGG = "OggS".encodeToByteArray()

    data class DecryptionSummary(
        val audioFormat: String,
        val metadata: ContainerMetadata,
        val outputBytes: Long,
        val resolvedEkey: ResolvedEkey? = null,
    )

    fun probeMetadata(sourceStream: InputStream): ContainerMetadata {
        val headerSlab = ByteArray(HEADER_PROBE_BYTES)
        StreamIo.readExact(sourceStream, headerSlab)
        val meta = readContainerMetadata(headerSlab)
        require(meta.cipherVer == 5u) { "不是有效的 KGG (V5) 文件" }
        return meta
    }

    fun processStream(
        sourceStream: InputStream,
        keyProvider: TrackKeyProvider,
        createSink: (audioFormat: String) -> OutputStream,
        onKeyResolved: (ResolvedEkey) -> Unit = {},
        ioBuffer: ByteArray = ByteArray(AudioStreamCipher.CHUNK_CAPACITY),
        checkCancelled: () -> Unit = {},
    ): DecryptionSummary {
        require(ioBuffer.size >= 4) { "I/O 缓冲区过小: ${ioBuffer.size}" }

        val meta = probeMetadata(sourceStream)

        val resolvedEkey = keyProvider.resolveRawEkey(
            trackDigest = meta.trackDigest,
            mediaTrackId = meta.mediaTrackId,
            audioTier = meta.audioTier,
        )
        onKeyResolved(resolvedEkey)
        val trackKey = KeyUnwrapper.unwrapEkey(resolvedEkey.rawEkey)
        val decoder = AudioStreamCipher.buildDecoder(trackKey)

        val gapBytes = meta.payloadStart.toLong() - HEADER_PROBE_BYTES.toLong()
        if (gapBytes > 0L && !StreamIo.skipFully(sourceStream, gapBytes, ioBuffer)) {
            throw EOFException("跳过音频偏移时文件提前结束")
        }

        checkCancelled()
        val firstFetched = StreamIo.fill(sourceStream, ioBuffer)
        if (firstFetched < 4) {
            throw EOFException("文件读取提前结束，期望至少 4 字节音频数据，实际 $firstFetched 字节")
        }

        decoder.transform(ioBuffer, 0L, firstFetched)
        val format = sniffAudioExtension(ioBuffer)

        var streamOffset = firstFetched.toLong()
        var writtenTotal = 0L
        createSink(format).use { sink ->
            sink.write(ioBuffer, 0, firstFetched)
            writtenTotal += firstFetched
            while (true) {
                checkCancelled()
                val fetched = StreamIo.fill(sourceStream, ioBuffer)
                if (fetched == 0) break
                decoder.transform(ioBuffer, streamOffset, fetched)
                sink.write(ioBuffer, 0, fetched)
                streamOffset += fetched
                writtenTotal += fetched
            }
            sink.flush()
        }

        return DecryptionSummary(
            audioFormat = format,
            metadata = meta,
            outputBytes = writtenTotal,
            resolvedEkey = resolvedEkey,
        )
    }

    internal fun sniffAudioExtension(headBytes: ByteArray): String = when {
        headBytes.hasPrefix(SIG_ID3) -> "mp3"
        headBytes.hasPrefix(SIG_FLAC) -> "flac"
        headBytes.hasPrefix(SIG_OGG) -> "ogg"
        headBytes.size >= 2 &&
            (headBytes[0].toInt() and 0xFF) == 0xFF &&
            (headBytes[1].toInt() and 0xE0) == 0xE0 -> "mp3"
        else -> throw IllegalArgumentException("无法识别解密后的音频格式，请检查密钥是否匹配")
    }
}
