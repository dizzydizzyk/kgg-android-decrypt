package com.dizzydizzyk.kggdecrypt.service

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.dizzydizzyk.kggdecrypt.core.AudioTagMetadata
import com.dizzydizzyk.kggdecrypt.core.FlacMetadataWriter
import com.dizzydizzyk.kggdecrypt.core.Id3v2TagWriter
import com.dizzydizzyk.kggdecrypt.core.LameMp3Encoder
import com.dizzydizzyk.kggdecrypt.core.Mp3BitrateSelector
import com.dizzydizzyk.kggdecrypt.core.OggMetadataParser
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.roundToInt

/**
 * Decodes an OGG audio file (Vorbis / Opus / Ogg-FLAC) via Android's native MediaExtractor + MediaCodec
 * and re-encodes it to MP3 (via LameMp3Encoder) or FLAC (via MediaCodec audio/flac),
 * preserving Vorbis Comments and embedded cover art.
 */
object OggAudioTranscoder {
    private const val CODEC_TIMEOUT_US = 10_000L
    private const val STREAM_COPY_BUFFER_BYTES = 64 * 1024

    data class TranscodeResult(
        val mp3BitrateKbps: Int? = null,
    )

    fun transcode(
        sourceOggFile: File,
        targetMode: OggOutputMode,
        mp3BitrateKbps: Int,
        sourceAudioTier: String = "",
        cacheDir: File,
        outputStream: OutputStream,
        checkCancelled: () -> Unit = {},
    ): TranscodeResult {
        require(targetMode != OggOutputMode.KEEP_OGG) { "无需转码保持原格式的 OGG 文件" }
        checkCancelled()

        val probe = FileInputStream(sourceOggFile).buffered().use { input ->
            OggMetadataParser.parseWithInfo(input)
        }
        val metadata = probe.metadata

        val bufferedOut = BufferedOutputStream(outputStream, STREAM_COPY_BUFFER_BYTES)
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var pcmSink: PcmTargetSink? = null
        var resolvedMp3BitrateKbps: Int? = null

        try {
            extractor.setDataSource(sourceOggFile.absolutePath)
            val audioTrackIndex = findFirstAudioTrack(extractor)
                ?: throw IllegalStateException("OGG 文件中未找到可解码的音频轨道")
            extractor.selectTrack(audioTrackIndex)

            val trackFormat = extractor.getTrackFormat(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalStateException("无法识别 OGG 音频编码格式")

            val formatBitrateBps = if (trackFormat.containsKey(MediaFormat.KEY_BIT_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_BIT_RATE)
            } else {
                null
            }
            val durationUs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                trackFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }
            val avgBitrateKbps = Mp3BitrateSelector.estimateAverageBitrateKbps(
                fileSizeBytes = sourceOggFile.length(),
                headerOverheadBytes = probe.estimatedHeaderBytes,
                durationUs = durationUs,
            )
            resolvedMp3BitrateKbps = if (targetMode == OggOutputMode.MP3) {
                Mp3BitrateSelector.selectTargetBitrateKbps(
                    configuredBitrateKbps = mp3BitrateKbps,
                    codec = probe.codec,
                    nominalBitrateKbps = probe.nominalBitrateKbps,
                    formatBitrateBps = formatBitrateBps,
                    averageBitrateKbps = avgBitrateKbps,
                    audioTier = sourceAudioTier,
                )
            } else {
                null
            }
            val effectiveMp3Bitrate = resolvedMp3BitrateKbps ?: Mp3BitrateSelector.FALLBACK_BITRATE_KBPS

            var sampleRate = trackFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100)
            var channelCount = trackFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2)
            var pcmEncoding = trackFormat.getIntegerOrDefault(
                MediaFormat.KEY_PCM_ENCODING,
                AudioFormat.ENCODING_PCM_16BIT,
            )

            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(trackFormat, null, null, 0)
            decoder.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var rawScratch = ByteArray(16 * 1024)
            var pcm16Scratch = ByteArray(16 * 1024)

            while (!outputDone) {
                checkCancelled()

                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inIndex >= 0) {
                        val inBuffer = decoder.getInputBuffer(inIndex)
                            ?: throw IllegalStateException("解码器输入缓冲区不可用")
                        val sampleSize = extractor.readSampleData(inBuffer, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(
                                inIndex,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime.coerceAtLeast(0L)
                            decoder.queueInputBuffer(inIndex, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIndex = decoder.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = decoder.outputFormat
                        sampleRate = outFmt.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                        channelCount = outFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channelCount)
                        pcmEncoding = outFmt.getIntegerOrDefault(MediaFormat.KEY_PCM_ENCODING, pcmEncoding)
                    }
                    outIndex >= 0 -> {
                        try {
                            if (bufferInfo.size > 0) {
                                val sink = pcmSink ?: createTargetSink(
                                    targetMode = targetMode,
                                    sampleRate = sampleRate,
                                    channelCount = channelCount,
                                    mp3BitrateKbps = effectiveMp3Bitrate,
                                    metadata = metadata,
                                    cacheDir = cacheDir,
                                    outputStream = bufferedOut,
                                ).also { pcmSink = it }

                                val outBuf = decoder.getOutputBuffer(outIndex)
                                if (outBuf != null) {
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)

                                    if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                        val sampleCount = bufferInfo.size / 4
                                        val pcm16Len = sampleCount * 2
                                        if (pcm16Scratch.size < pcm16Len) {
                                            pcm16Scratch = ByteArray(pcm16Len)
                                        }
                                        convertFloatPcmTo16Le(outBuf, sampleCount, pcm16Scratch)
                                        sink.writePcm16Le(pcm16Scratch, 0, pcm16Len, checkCancelled)
                                    } else {
                                        if (rawScratch.size < bufferInfo.size) {
                                            rawScratch = ByteArray(bufferInfo.size)
                                        }
                                        outBuf.get(rawScratch, 0, bufferInfo.size)
                                        sink.writePcm16Le(rawScratch, 0, bufferInfo.size, checkCancelled)
                                    }
                                }
                            }
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        } finally {
                            decoder.releaseOutputBuffer(outIndex, false)
                        }
                    }
                }
            }

            val finalSink = pcmSink
                ?: throw IllegalStateException("OGG 文件解码后无有效音频数据")
            finalSink.finish(bufferedOut, checkCancelled)
            bufferedOut.flush()
            return TranscodeResult(mp3BitrateKbps = resolvedMp3BitrateKbps)
        } finally {
            runCatching { pcmSink?.close() }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun createTargetSink(
        targetMode: OggOutputMode,
        sampleRate: Int,
        channelCount: Int,
        mp3BitrateKbps: Int,
        metadata: AudioTagMetadata,
        cacheDir: File,
        outputStream: OutputStream,
    ): PcmTargetSink = when (targetMode) {
        OggOutputMode.MP3 -> Mp3PcmSink(
            sampleRate = sampleRate,
            channelCount = channelCount,
            bitrateKbps = mp3BitrateKbps,
            metadata = metadata,
            outputStream = outputStream,
        )
        OggOutputMode.FLAC -> FlacPcmSink(
            sampleRate = sampleRate,
            channelCount = channelCount,
            metadata = metadata,
            cacheDir = cacheDir,
        )
        OggOutputMode.KEEP_OGG -> error("Unreachable")
    }

    private fun findFirstAudioTrack(extractor: MediaExtractor): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        return null
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, defaultValue: Int): Int =
        if (containsKey(key)) getInteger(key) else defaultValue

    private fun convertFloatPcmTo16Le(src: ByteBuffer, sampleCount: Int, dst: ByteArray) {
        val dup = src.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        var outPos = 0
        for (i in 0 until sampleCount) {
            val clamped = dup.float.coerceIn(-1.0f, 1.0f)
            val pcm16 = (clamped * 32767.0f).roundToInt().coerceIn(-32768, 32767)
            dst[outPos++] = (pcm16 and 0xFF).toByte()
            dst[outPos++] = ((pcm16 ushr 8) and 0xFF).toByte()
        }
    }

    private interface PcmTargetSink : Closeable {
        fun writePcm16Le(
            pcmBytes: ByteArray,
            offset: Int,
            length: Int,
            checkCancelled: () -> Unit,
        )

        fun finish(outputStream: OutputStream, checkCancelled: () -> Unit)
    }

    private class Mp3PcmSink(
        sampleRate: Int,
        channelCount: Int,
        bitrateKbps: Int,
        metadata: AudioTagMetadata,
        private val outputStream: OutputStream,
    ) : PcmTargetSink {
        private val encoder = LameMp3Encoder(
            sampleRate = sampleRate,
            inputChannels = channelCount,
            bitrateKbps = bitrateKbps,
        )

        init {
            val id3Bytes = Id3v2TagWriter.build(metadata)
            if (id3Bytes.isNotEmpty()) {
                outputStream.write(id3Bytes)
            }
        }

        override fun writePcm16Le(
            pcmBytes: ByteArray,
            offset: Int,
            length: Int,
            checkCancelled: () -> Unit,
        ) {
            encoder.encodePcm16Le(
                pcmBytes = pcmBytes,
                offset = offset,
                length = length,
                out = outputStream,
                checkCancelled = checkCancelled,
            )
        }

        override fun finish(outputStream: OutputStream, checkCancelled: () -> Unit) {
            checkCancelled()
            encoder.finish(outputStream)
        }

        override fun close() {
            encoder.close()
        }
    }

    private class FlacPcmSink(
        private val sampleRate: Int,
        private val channelCount: Int,
        private val metadata: AudioTagMetadata,
        cacheDir: File,
    ) : PcmTargetSink {
        private val bytesPerFrame = channelCount * 2
        private val encoder: MediaCodec
        private val framesTempFile: File
        private val framesOut: BufferedOutputStream
        private val md5Digest = MessageDigest.getInstance("MD5")
        private val outInfo = MediaCodec.BufferInfo()

        private var templateStreamInfo: ByteArray? = null
        private var headerConsumed = false
        private var totalSamples = 0L
        private var minFrameSize = Int.MAX_VALUE
        private var maxFrameSize = 0
        private var presentationUs = 0L
        private var scratch = ByteArray(16 * 1024)
        private var closed = false

        init {
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_FLAC,
                sampleRate,
                channelCount,
            ).apply {
                setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 5)
                setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65_536)
            }

            framesTempFile = File.createTempFile("kgg_flac_frames_", ".tmp", cacheDir)
            var tempOut: BufferedOutputStream? = null
            try {
                tempOut = BufferedOutputStream(FileOutputStream(framesTempFile), STREAM_COPY_BUFFER_BYTES)
                val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_FLAC)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                framesOut = tempOut
                encoder = codec
            } catch (err: Throwable) {
                runCatching { tempOut?.close() }
                runCatching { framesTempFile.delete() }
                throw err
            }
        }

        override fun writePcm16Le(
            pcmBytes: ByteArray,
            offset: Int,
            length: Int,
            checkCancelled: () -> Unit,
        ) {
            val alignedLength = (length / bytesPerFrame) * bytesPerFrame
            if (alignedLength <= 0) return

            var cursor = offset
            var remaining = alignedLength

            while (remaining > 0) {
                checkCancelled()
                val inIndex = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                if (inIndex >= 0) {
                    val inBuf = encoder.getInputBuffer(inIndex)
                        ?: throw IllegalStateException("FLAC 编码器输入缓冲区不可用")
                    inBuf.clear()
                    val maxWritable = (inBuf.remaining() / bytesPerFrame) * bytesPerFrame
                    val chunk = minOf(remaining, maxWritable)
                    if (chunk <= 0) {
                        throw IllegalStateException("FLAC 编码器输入缓冲区过小")
                    }

                    inBuf.put(pcmBytes, cursor, chunk)
                    md5Digest.update(pcmBytes, cursor, chunk)

                    val frameCount = chunk / bytesPerFrame
                    val pts = presentationUs
                    totalSamples += frameCount
                    presentationUs = (totalSamples * 1_000_000L) / sampleRate.toLong()

                    encoder.queueInputBuffer(inIndex, 0, chunk, pts, 0)
                    cursor += chunk
                    remaining -= chunk
                }
                drainEncoder(endOfStream = false, checkCancelled = checkCancelled)
            }
        }

        override fun finish(outputStream: OutputStream, checkCancelled: () -> Unit) {
            // Queue EOS into FLAC encoder
            while (true) {
                checkCancelled()
                val inIndex = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                if (inIndex >= 0) {
                    encoder.queueInputBuffer(
                        inIndex,
                        0,
                        0,
                        presentationUs,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                    )
                    break
                }
                drainEncoder(endOfStream = false, checkCancelled = checkCancelled)
            }
            drainEncoder(endOfStream = true, checkCancelled = checkCancelled)
            framesOut.flush()
            framesOut.close()

            if (framesTempFile.length() <= 0L) {
                throw IllegalStateException("FLAC 编码器未输出有效音频数据")
            }

            val effectiveMinFrame = if (minFrameSize == Int.MAX_VALUE) 0 else minFrameSize
            val patchedStreamInfo = FlacMetadataWriter.patchStreamInfo(
                templateStreamInfo = templateStreamInfo,
                sampleRate = sampleRate,
                channelCount = channelCount,
                bitsPerSample = 16,
                totalSamples = totalSamples,
                minFrameSize = effectiveMinFrame,
                maxFrameSize = maxFrameSize,
                pcmMd5 = md5Digest.digest(),
            )

            FlacMetadataWriter.writeHeaderAndMetadata(
                out = outputStream,
                streamInfo = patchedStreamInfo,
                metadata = metadata,
            )

            val copyBuf = ByteArray(STREAM_COPY_BUFFER_BYTES)
            BufferedInputStream(FileInputStream(framesTempFile), STREAM_COPY_BUFFER_BYTES).use { input ->
                while (true) {
                    checkCancelled()
                    val n = input.read(copyBuf)
                    if (n < 0) break
                    if (n > 0) outputStream.write(copyBuf, 0, n)
                }
            }
        }

        private fun drainEncoder(endOfStream: Boolean, checkCancelled: () -> Unit) {
            while (true) {
                checkCancelled()
                val outIndex = encoder.dequeueOutputBuffer(outInfo, if (endOfStream) CODEC_TIMEOUT_US else 0L)
                when {
                    outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!endOfStream) return
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (templateStreamInfo == null) {
                            encoder.outputFormat.getByteBuffer("csd-0")?.let { csd ->
                                val dup = csd.duplicate()
                                val bytes = ByteArray(dup.remaining())
                                dup.get(bytes)
                                extractStreamInfoFromCsd(bytes)?.let { templateStreamInfo = it }
                            }
                        }
                    }
                    outIndex >= 0 -> {
                        try {
                            val size = outInfo.size
                            if (size > 0) {
                                val outBuf = encoder.getOutputBuffer(outIndex)
                                if (outBuf != null) {
                                    outBuf.position(outInfo.offset)
                                    outBuf.limit(outInfo.offset + size)
                                    if (scratch.size < size) {
                                        scratch = ByteArray(size)
                                    }
                                    outBuf.get(scratch, 0, size)
                                    handleEncodedChunk(scratch, size, outInfo.flags)
                                }
                            }
                            if ((outInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                return
                            }
                        } finally {
                            encoder.releaseOutputBuffer(outIndex, false)
                        }
                    }
                }
            }
        }

        private fun handleEncodedChunk(data: ByteArray, size: Int, flags: Int) {
            val isConfig = (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
            val startsWithFlacMagic = size >= 4 &&
                data[0] == 'f'.code.toByte() &&
                data[1] == 'L'.code.toByte() &&
                data[2] == 'a'.code.toByte() &&
                data[3] == 'C'.code.toByte()

            if (!headerConsumed && startsWithFlacMagic) {
                var pos = 4
                while (pos + 4 <= size) {
                    val b0 = data[pos].toInt() and 0xFF
                    val isLast = (b0 and 0x80) != 0
                    val blockType = b0 and 0x7F
                    val blockLen =
                        ((data[pos + 1].toInt() and 0xFF) shl 16) or
                            ((data[pos + 2].toInt() and 0xFF) shl 8) or
                            (data[pos + 3].toInt() and 0xFF)
                    pos += 4
                    if (pos + blockLen > size) break
                    if (blockType == 0 && blockLen == 34) {
                        templateStreamInfo = data.copyOfRange(pos, pos + 34)
                    }
                    pos += blockLen
                    if (isLast) break
                }
                headerConsumed = true
                val trailingFrameBytes = size - pos
                if (trailingFrameBytes > 0) {
                    recordAndWriteFrame(data, pos, trailingFrameBytes)
                }
                return
            }

            if (isConfig) {
                if (size == 34 && templateStreamInfo == null) {
                    templateStreamInfo = data.copyOfRange(0, 34)
                }
                return
            }

            headerConsumed = true
            recordAndWriteFrame(data, 0, size)
        }

        private fun extractStreamInfoFromCsd(bytes: ByteArray): ByteArray? {
            if (bytes.size == 34) return bytes.copyOf()
            if (bytes.size >= 42 &&
                bytes[0] == 'f'.code.toByte() &&
                bytes[1] == 'L'.code.toByte() &&
                bytes[2] == 'a'.code.toByte() &&
                bytes[3] == 'C'.code.toByte()
            ) {
                val blockType = bytes[4].toInt() and 0x7F
                val blockLen =
                    ((bytes[5].toInt() and 0xFF) shl 16) or
                        ((bytes[6].toInt() and 0xFF) shl 8) or
                        (bytes[7].toInt() and 0xFF)
                if (blockType == 0 && blockLen == 34 && bytes.size >= 42) {
                    return bytes.copyOfRange(8, 42)
                }
            }
            return null
        }

        private fun recordAndWriteFrame(data: ByteArray, offset: Int, length: Int) {
            if (length <= 0) return
            if (length < minFrameSize) minFrameSize = length
            if (length > maxFrameSize) maxFrameSize = length
            framesOut.write(data, offset, length)
        }

        override fun close() {
            if (closed) return
            closed = true
            runCatching { framesOut.close() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { framesTempFile.delete() }
        }
    }
}
