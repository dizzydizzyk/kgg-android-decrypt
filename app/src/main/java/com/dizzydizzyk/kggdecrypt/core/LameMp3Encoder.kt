package com.dizzydizzyk.kggdecrypt.core

import lame.LameGlobalFlags
import lame.MPEG_MODE_JOINT_STEREO
import lame.MPEG_MODE_MONO
import lame.VBR_OFF
import lame.lame_close
import lame.lame_encode_buffer
import lame.lame_encode_buffer_interleaved
import lame.lame_encode_flush
import lame.lame_init
import lame.lame_init_params
import lame.lame_set_VBR
import lame.lame_set_bWriteVbrTag
import lame.lame_set_brate
import lame.lame_set_findReplayGain
import lame.lame_set_in_samplerate
import lame.lame_set_mode
import lame.lame_set_num_channels
import lame.lame_set_out_samplerate
import lame.lame_set_quality
import lame.lame_set_write_id3tag_automatic
import java.io.Closeable
import java.io.OutputStream

/**
 * Pure-Kotlin MP3 encoder backed by the LAME 4.0 `:lame` module.
 */
class LameMp3Encoder(
    sampleRate: Int,
    private val inputChannels: Int,
    bitrateKbps: Int = 320,
    quality: Int = 5,
) : Closeable {
    private val encodedChannels = if (inputChannels <= 1) 1 else 2
    private val gfp: LameGlobalFlags
    private var closed = false

    private var pcmShortBuf = ShortArray(CHUNK_FRAMES * encodedChannels)
    private var mp3Buf = ByteArray(16384)

    init {
        require(sampleRate > 0) { "无效采样率: $sampleRate" }
        require(inputChannels >= 1) { "无效声道数: $inputChannels" }

        val flags = lame_init()
        try {
            fun checkSet(rc: Int, param: String) {
                if (rc < 0) {
                    throw IllegalStateException(
                        "设置 MP3 编码参数失败 ($param, code=$rc, sr=$sampleRate, ch=$inputChannels)",
                    )
                }
            }

            checkSet(lame_set_num_channels(flags, encodedChannels), "num_channels")
            checkSet(lame_set_in_samplerate(flags, sampleRate), "in_samplerate")
            checkSet(lame_set_out_samplerate(flags, selectMpegSampleRate(sampleRate)), "out_samplerate")
            checkSet(
                lame_set_mode(flags, if (encodedChannels == 1) MPEG_MODE_MONO else MPEG_MODE_JOINT_STEREO),
                "mode",
            )
            checkSet(lame_set_VBR(flags, VBR_OFF), "VBR")
            checkSet(lame_set_brate(flags, bitrateKbps), "brate")
            checkSet(lame_set_quality(flags, quality), "quality")
            // Caller streams to a non-seekable OutputStream and prepends its own ID3v2.3 tag
            checkSet(lame_set_bWriteVbrTag(flags, 0), "bWriteVbrTag")
            checkSet(lame_set_findReplayGain(flags, 0), "findReplayGain")
            lame_set_write_id3tag_automatic(flags, 0)

            val rc = lame_init_params(flags)
            if (rc < 0) {
                throw IllegalStateException("初始化 MP3 编码器失败 (code=$rc, sr=$sampleRate, ch=$inputChannels)")
            }
        } catch (err: Throwable) {
            try {
                lame_close(flags)
            } catch (_: Throwable) {
            }
            throw err
        }

        gfp = flags
    }

    /**
     * Encodes interleaved 16-bit signed little-endian PCM bytes and writes MP3 frames to [out].
     */
    fun encodePcm16Le(
        pcmBytes: ByteArray,
        offset: Int,
        length: Int,
        out: OutputStream,
        checkCancelled: () -> Unit = {},
    ) {
        check(!closed) { "MP3 编码器已关闭" }
        val bytesPerFrame = inputChannels * 2
        val totalFrames = length / bytesPerFrame
        if (totalFrames <= 0) return

        var cursor = offset
        var remainingFrames = totalFrames

        while (remainingFrames > 0) {
            checkCancelled()
            val frames = minOf(remainingFrames, CHUNK_FRAMES)
            ensureWorkBuffers(frames)

            val encoded = if (inputChannels == 1) {
                for (i in 0 until frames) {
                    pcmShortBuf[i] = readPcm16Le(pcmBytes, cursor)
                    cursor += 2
                }
                lame_encode_buffer(gfp, pcmShortBuf, null, frames, mp3Buf, mp3Buf.size)
            } else {
                // Keep front L/R channels when input has >2 channels
                val stride = inputChannels * 2
                var outPos = 0
                for (i in 0 until frames) {
                    pcmShortBuf[outPos++] = readPcm16Le(pcmBytes, cursor)
                    pcmShortBuf[outPos++] = readPcm16Le(pcmBytes, cursor + 2)
                    cursor += stride
                }
                lame_encode_buffer_interleaved(gfp, pcmShortBuf, frames, mp3Buf, mp3Buf.size)
            }

            if (encoded < 0) {
                throw IllegalStateException("MP3 编码失败 (code=$encoded)")
            }
            if (encoded > 0) {
                out.write(mp3Buf, 0, encoded)
            }
            remainingFrames -= frames
        }
    }

    fun finish(out: OutputStream) {
        if (closed) return
        val flushed = lame_encode_flush(gfp, mp3Buf, mp3Buf.size)
        if (flushed < 0) {
            throw IllegalStateException("刷新 MP3 编码缓冲失败 (code=$flushed)")
        }
        if (flushed > 0) {
            out.write(mp3Buf, 0, flushed)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            lame_close(gfp)
        } catch (_: Throwable) {
        }
    }

    private fun ensureWorkBuffers(frames: Int) {
        val requiredSamples = frames * encodedChannels
        if (pcmShortBuf.size < requiredSamples) {
            pcmShortBuf = ShortArray(requiredSamples)
        }
        val requiredMp3Bytes = (frames * 5) / 4 + 7200
        if (mp3Buf.size < requiredMp3Bytes) {
            mp3Buf = ByteArray(requiredMp3Bytes)
        }
    }

    private fun readPcm16Le(buf: ByteArray, index: Int): Short =
        ((buf[index + 1].toInt() shl 8) or (buf[index].toInt() and 0xFF)).toShort()

    companion object {
        private const val CHUNK_FRAMES = 4096

        /**
         * Picks a standard MPEG-1 / MPEG-2 / MPEG-2.5 output sample rate.
         * Standard rates (48k / 44.1k / 32k / etc.) are preserved 1:1 without resampling.
         */
        internal fun selectMpegSampleRate(inputSampleRate: Int): Int = when (inputSampleRate) {
            8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000 -> inputSampleRate
            else -> if (inputSampleRate > 44100) 48000 else 44100
        }
    }
}

/**
 * Selects an appropriate CBR MP3 bitrate based on source OGG codec, stream bitrate, and KGG tier.
 */
object Mp3BitrateSelector {
    const val AUTO_BITRATE_KBPS = 0
    const val FALLBACK_BITRATE_KBPS = 320

    private val TIER_KEYWORDS_320 = listOf("flac", "sq", "hires", "hi-res", "master", "viper", "high", "hq", "320", "256")
    private val TIER_KEYWORDS_192 = listOf("128", "standard", "normal", "std")
    private val TIER_KEYWORDS_128 = listOf("96", "64", "low")

    fun estimateAverageBitrateKbps(
        fileSizeBytes: Long,
        headerOverheadBytes: Long,
        durationUs: Long,
    ): Int? {
        if (durationUs <= 0L) return null
        val audioBytes = (fileSizeBytes - headerOverheadBytes.coerceAtLeast(0L)).coerceAtLeast(0L)
        if (audioBytes <= 0L) return null
        val kbps = (audioBytes * 8_000L + durationUs / 2L) / durationUs
        return kbps.coerceIn(1L, 10_000L).toInt()
    }

    fun selectTargetBitrateKbps(
        configuredBitrateKbps: Int,
        codec: OggStreamCodec? = null,
        nominalBitrateKbps: Int? = null,
        formatBitrateBps: Int? = null,
        averageBitrateKbps: Int? = null,
        audioTier: String = "",
    ): Int {
        if (configuredBitrateKbps > 0) return configuredBitrateKbps
        if (codec == OggStreamCodec.OGG_FLAC) return 320

        val formatKbps = formatBitrateBps?.takeIf { it > 0 }?.let { (it + 500) / 1000 }
        val sourceKbps = listOfNotNull(nominalBitrateKbps, formatKbps, averageBitrateKbps).firstOrNull { it > 0 }
        if (sourceKbps != null) {
            val efficiencyFactor = if (codec == OggStreamCodec.OPUS) 1.75 else 1.35
            val equivalentMp3Kbps = sourceKbps * efficiencyFactor
            return when {
                equivalentMp3Kbps <= 132.0 -> 128
                equivalentMp3Kbps <= 200.0 -> 192
                equivalentMp3Kbps <= 264.0 -> 256
                else -> 320
            }
        }

        return inferFromAudioTier(audioTier) ?: FALLBACK_BITRATE_KBPS
    }

    internal fun inferFromAudioTier(audioTier: String): Int? {
        val normalized = audioTier.trim().lowercase()
        if (normalized.isEmpty()) return null
        return when {
            TIER_KEYWORDS_320.any { it in normalized } -> 320
            "192" in normalized -> 256
            TIER_KEYWORDS_192.any { it in normalized } -> 192
            TIER_KEYWORDS_128.any { it in normalized } -> 128
            else -> null
        }
    }
}
