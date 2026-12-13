package com.dizzydizzyk.kggdecrypt.core

import com.dizzydizzyk.kggdecrypt.service.DecryptConfig
import com.dizzydizzyk.kggdecrypt.service.OggOutputMode
import com.dizzydizzyk.kggdecrypt.service.TrackOutcome
import com.dizzydizzyk.kggdecrypt.util.EndianCodec.getInt32BE
import com.dizzydizzyk.kggdecrypt.util.EndianCodec.putInt32BE
import com.dizzydizzyk.kggdecrypt.util.EndianCodec.putInt32LE
import com.dizzydizzyk.kggdecrypt.util.OutputNameSanitizer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class OggAudioMetadataAndEncoderTest {

    @Test
    fun parsesVorbisCommentsAndEmbeddedPictureAcrossMultiPageOgg() {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4, 5, 6)
        val picBlock = FlacMetadataWriter.buildPictureBlock(
            EmbeddedPicture(
                pictureType = 3,
                mimeType = "image/jpeg",
                description = "Cover",
                width = 500,
                height = 500,
                colorDepth = 24,
                indexedColors = 0,
                data = fakeJpeg,
            ),
        )
        val picBase64 = Base64.getEncoder().encodeToString(picBlock)

        val idPacket = byteArrayOf(0x01) + "vorbis".encodeToByteArray() + ByteArray(23)
        val commentPayload = buildVorbisCommentPayload(
            vendor = "Xiph.Org libVorbis I 20150105",
            comments = listOf(
                "TITLE" to "把回忆拼好给你",
                "ALBUM" to "把回忆拼好给你 (新版)",
                "ARTIST" to "cici_",
                "DATE" to "2020-05-01",
                "TRACKNUMBER" to "1",
                "end" to "7425784",
                "endserial" to "678770760",
                "endgran" to "9023606",
                "METADATA_BLOCK_PICTURE" to picBase64,
            ),
        )
        val commentPacket = byteArrayOf(0x03) + "vorbis".encodeToByteArray() + commentPayload + byteArrayOf(0x01)
        val setupPacket = byteArrayOf(0x05) + "vorbis".encodeToByteArray() + ByteArray(32)

        // Split commentPacket across two OGG pages to test spanning packet reassembly
        val oggBytes = buildOggPage(serial = 0x28753848, seq = 0, headerType = 0x02, packets = listOf(idPacket)) +
            buildSpanningOggPages(serial = 0x28753848, startSeq = 1, packet = commentPacket, trailingPacket = setupPacket)

        val parsed = OggMetadataParser.parse(ByteArrayInputStream(oggBytes))
        assertEquals("Xiph.Org libVorbis I 20150105", parsed.vendor)
        assertEquals("把回忆拼好给你", parsed.firstValue("TITLE"))
        assertEquals("把回忆拼好给你 (新版)", parsed.firstValue("ALBUM"))
        assertEquals("cici_", parsed.firstValue("ARTIST"))
        assertEquals("2020-05-01", parsed.firstValue("DATE"))
        assertEquals(1, parsed.pictures.size)
        assertEquals("image/jpeg", parsed.pictures[0].mimeType)
        assertEquals(500, parsed.pictures[0].width)
        assertArrayEquals(fakeJpeg, parsed.pictures[0].data)
    }

    @Test
    fun parsesOpusTagsMetadata() {
        val opusHead = "OpusHead".encodeToByteArray() + ByteArray(11)
        val opusTags = "OpusTags".encodeToByteArray() + buildVorbisCommentPayload(
            vendor = "libopus 1.4",
            comments = listOf(
                "TITLE" to "Opus Track",
                "ARTIST" to "Artist A",
            ),
        )
        val oggBytes = buildOggPage(serial = 42, seq = 0, headerType = 0x02, packets = listOf(opusHead)) +
            buildOggPage(serial = 42, seq = 1, headerType = 0x00, packets = listOf(opusTags))

        val parsed = OggMetadataParser.parse(ByteArrayInputStream(oggBytes))
        assertEquals("libopus 1.4", parsed.vendor)
        assertEquals("Opus Track", parsed.firstValue("TITLE"))
        assertEquals("Artist A", parsed.firstValue("ARTIST"))
    }

    @Test
    fun parsesOggFromStreamThatReturnsZeroLengthReads() {
        val serial = 7
        val idPacket = byteArrayOf(0x01) + "vorbis".encodeToByteArray() + ByteArray(23)
        val commentPacket = byteArrayOf(0x03) + "vorbis".encodeToByteArray() + buildVorbisCommentPayload(
            vendor = "zero-read vendor",
            comments = listOf("TITLE" to "Zero Read"),
        )
        // A foreign-serial page exercises the page-body skip path (skip() reports 0, so the
        // implementation has to fall back to reading).
        val foreignPage = assembleRawOggPage(
            serial = 99,
            seq = 0,
            headerType = 0x00,
            lacing = byteArrayOf(64),
            body = ByteArray(64) { 0x5A },
        )
        val oggBytes = buildOggPage(serial, 0, 0x02, listOf(idPacket)) +
            foreignPage +
            buildOggPage(serial, 1, 0x00, listOf(commentPacket))

        val parsed = OggMetadataParser.parse(
            ZeroReadInputStream(ByteArrayInputStream(oggBytes)),
        )

        assertEquals("zero-read vendor", parsed.vendor)
        assertEquals("Zero Read", parsed.firstValue("TITLE"))
    }

    @Test
    fun buildsValidId3v23TagWithUnicodeAndCoverArt() {
        val cover = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x11, 0x22, 0x33)
        val meta = AudioTagMetadata(
            comments = listOf(
                "TITLE" to "把回忆拼好给你",
                "ARTIST" to "cici_",
                "ALBUM" to "把回忆拼好给你 (新版)",
                "DATE" to "2020-05-01",
                "TRACKNUMBER" to "2",
                "TRACKTOTAL" to "10",
                "LYRICS" to "[00:00.00]测试歌词",
            ),
            pictures = listOf(
                EmbeddedPicture(
                    pictureType = 3,
                    mimeType = "image/jpeg",
                    data = cover,
                ),
            ),
        )

        val tag = Id3v2TagWriter.build(meta)
        assertTrue(tag.size > 20)
        assertEquals("ID3", String(tag, 0, 3, Charsets.US_ASCII))
        assertEquals(3, tag[3].toInt())
        assertEquals(0, tag[4].toInt())

        val synchsafeSize =
            ((tag[6].toInt() and 0x7F) shl 21) or
                ((tag[7].toInt() and 0x7F) shl 14) or
                ((tag[8].toInt() and 0x7F) shl 7) or
                (tag[9].toInt() and 0x7F)
        assertEquals(tag.size - 10, synchsafeSize)

        val frames = mutableMapOf<String, ByteArray>()
        var pos = 10
        while (pos + 10 <= tag.size) {
            val id = String(tag, pos, 4, Charsets.US_ASCII)
            val size = getInt32BE(tag, pos + 4)
            frames[id] = tag.copyOfRange(pos + 10, pos + 10 + size)
            pos += 10 + size
        }

        assertEquals(tag.size, pos)
        assertTrue("TIT2" in frames)
        assertTrue("TPE1" in frames)
        assertTrue("TALB" in frames)
        assertTrue("TYER" in frames)
        assertTrue("TRCK" in frames)
        assertTrue("USLT" in frames)
        assertTrue("APIC" in frames)

        val titlePayload = frames.getValue("TIT2")
        assertEquals(0x01, titlePayload[0].toInt() and 0xFF)
        assertEquals("把回忆拼好给你", String(titlePayload, 3, titlePayload.size - 3, Charsets.UTF_16LE))

        val yearPayload = frames.getValue("TYER")
        assertEquals("2020", String(yearPayload, 3, yearPayload.size - 3, Charsets.UTF_16LE))

        val apicPayload = frames.getValue("APIC")
        assertTrue(apicPayload.copyOfRange(apicPayload.size - cover.size, apicPayload.size).contentEquals(cover))
    }

    @Test
    fun buildsFlacHeaderPatchesStreamInfoAndStripsInternalOggTags() {
        val md5 = MessageDigest.getInstance("MD5").digest(byteArrayOf(1, 2, 3, 4))
        val streamInfo = FlacMetadataWriter.patchStreamInfo(
            templateStreamInfo = null,
            sampleRate = 44_100,
            channelCount = 2,
            bitsPerSample = 16,
            totalSamples = 9_023_606L,
            minFrameSize = 1234,
            maxFrameSize = 8765,
            pcmMd5 = md5,
        )
        assertEquals(34, streamInfo.size)
        assertArrayEquals(md5, streamInfo.copyOfRange(18, 34))

        // Verify packed sample rate (20 bits), channels-1 (3 bits), bps-1 (5 bits), totalSamples (36 bits)
        var packed = 0L
        for (i in 0 until 8) {
            packed = (packed shl 8) or (streamInfo[10 + i].toLong() and 0xFFL)
        }
        assertEquals(44_100L, (packed ushr 44) and 0xFFFFFL)
        assertEquals(1L, (packed ushr 41) and 0x7L)
        assertEquals(15L, (packed ushr 36) and 0x1FL)
        assertEquals(9_023_606L, packed and 0xFFFFFFFFFL)

        val cover = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)
        val out = ByteArrayOutputStream()
        FlacMetadataWriter.writeHeaderAndMetadata(
            out = out,
            streamInfo = streamInfo,
            metadata = AudioTagMetadata(
                vendor = "KggDecrypt",
                comments = listOf(
                    "TITLE" to "把回忆拼好给你",
                    "ARTIST" to "cici_",
                    "end" to "7425784",
                    "endserial" to "678770760",
                    "endgran" to "9023606",
                ),
                pictures = listOf(EmbeddedPicture(mimeType = "image/png", data = cover)),
            ),
        )

        val flacHeader = out.toByteArray()
        assertEquals("fLaC", String(flacHeader, 0, 4, Charsets.US_ASCII))

        // Walk all metadata blocks and verify types + isLast flag + filtered comments
        var pos = 4
        val seenTypes = mutableListOf<Int>()
        var parsedComments: AudioTagMetadata? = null
        var parsedPic: EmbeddedPicture? = null
        while (pos + 4 <= flacHeader.size) {
            val b0 = flacHeader[pos].toInt() and 0xFF
            val isLast = (b0 and 0x80) != 0
            val blockType = b0 and 0x7F
            val len = ((flacHeader[pos + 1].toInt() and 0xFF) shl 16) or
                ((flacHeader[pos + 2].toInt() and 0xFF) shl 8) or
                (flacHeader[pos + 3].toInt() and 0xFF)
            pos += 4
            seenTypes.add(blockType)
            if (blockType == 4) {
                parsedComments = OggMetadataParser.parseVorbisCommentBlock(flacHeader, pos, pos + len)
            } else if (blockType == 6) {
                parsedPic = OggMetadataParser.parseFlacPictureBlock(flacHeader, pos, pos + len)
            }
            pos += len
            if (isLast) break
        }

        assertEquals(flacHeader.size, pos)
        assertEquals(listOf(0, 4, 6), seenTypes)
        assertEquals("把回忆拼好给你", parsedComments?.firstValue("TITLE"))
        assertNull(parsedComments?.firstValue("end"))
        assertNull(parsedComments?.firstValue("endserial"))
        assertNull(parsedComments?.firstValue("endgran"))
        assertArrayEquals(cover, parsedPic?.data)
    }

    @Test
    fun lameMp3EncoderEncodesStereoMonoOpusResampleAndMultichannelIntoValidMp3Frames() {
        // 1. Stereo 44.1 kHz @ 320 kbps
        val stereo44kPcm = generateSinePcm16Le(sampleRate = 44_100, channels = 2, frames = 44_100)
        val stereo44kMp3 = encodeWithLame(stereo44kPcm, sampleRate = 44_100, channels = 2, bitrateKbps = 320)
        assertValidMpeg1Layer3Stream(
            mp3 = stereo44kMp3,
            expectedBitrateKbps = 320,
            expectedSampleRate = 44_100,
            expectedMono = false,
            minFrames = 20,
        )

        // 2. Mono 44.1 kHz @ 192 kbps
        val mono44kPcm = generateSinePcm16Le(sampleRate = 44_100, channels = 1, frames = 22_050)
        val mono44kMp3 = encodeWithLame(mono44kPcm, sampleRate = 44_100, channels = 1, bitrateKbps = 192)
        assertValidMpeg1Layer3Stream(
            mp3 = mono44kMp3,
            expectedBitrateKbps = 192,
            expectedSampleRate = 44_100,
            expectedMono = true,
            minFrames = 10,
        )

        // 3. Stereo 48 kHz @ 320 kbps (Opus OGG decoded rate)
        val stereo48kPcm = generateSinePcm16Le(sampleRate = 48_000, channels = 2, frames = 24_000)
        val stereo48kMp3 = encodeWithLame(stereo48kPcm, sampleRate = 48_000, channels = 2, bitrateKbps = 320)
        assertValidMpeg1Layer3Stream(
            mp3 = stereo48kMp3,
            expectedBitrateKbps = 320,
            expectedSampleRate = 48_000,
            expectedMono = false,
            minFrames = 10,
        )

        // 4. Resampling 96 kHz stereo -> 48 kHz MP3 (exercises ucrtSin/ucrtCos blackman FIR)
        val stereo96kPcm = generateSinePcm16Le(sampleRate = 96_000, channels = 2, frames = 48_000)
        val resampledMp3 = encodeWithLame(stereo96kPcm, sampleRate = 96_000, channels = 2, bitrateKbps = 320)
        assertValidMpeg1Layer3Stream(
            mp3 = resampledMp3,
            expectedBitrateKbps = 320,
            expectedSampleRate = 48_000,
            expectedMono = false,
            minFrames = 10,
        )

        // 5. Multi-channel fallback (6ch -> front L/R 2ch)
        val multiChPcm = generateSinePcm16Le(sampleRate = 44_100, channels = 6, frames = 22_050)
        val multiChMp3 = encodeWithLame(multiChPcm, sampleRate = 44_100, channels = 6, bitrateKbps = 192)
        assertValidMpeg1Layer3Stream(
            mp3 = multiChMp3,
            expectedBitrateKbps = 192,
            expectedSampleRate = 44_100,
            expectedMono = false,
            minFrames = 10,
        )

        // 6. Auto bitrate tiers (128 kbps & 256 kbps)
        val mp3128 = encodeWithLame(stereo44kPcm, sampleRate = 44_100, channels = 2, bitrateKbps = 128)
        assertValidMpeg1Layer3Stream(
            mp3 = mp3128,
            expectedBitrateKbps = 128,
            expectedSampleRate = 44_100,
            expectedMono = false,
            minFrames = 20,
        )

        val mp3256 = encodeWithLame(stereo44kPcm, sampleRate = 44_100, channels = 2, bitrateKbps = 256)
        assertValidMpeg1Layer3Stream(
            mp3 = mp3256,
            expectedBitrateKbps = 256,
            expectedSampleRate = 44_100,
            expectedMono = false,
            minFrames = 20,
        )
    }

    @Test
    fun probesVorbisNominalBitrateHeaderOverheadAndOpusCodec() {
        val idPacket = ByteArray(30)
        idPacket[0] = 0x01
        "vorbis".encodeToByteArray().copyInto(idPacket, 1)
        putInt32LE(idPacket, 12, 44_100) // sampleRate
        putInt32LE(idPacket, 20, 192_000) // nominal bitrate 192 kbps
        val commentPayload = buildVorbisCommentPayload(
            vendor = "libVorbis",
            comments = listOf("TITLE" to "Probe Song"),
        )
        val commentPacket = byteArrayOf(0x03) + "vorbis".encodeToByteArray() + commentPayload + byteArrayOf(0x01)
        val vorbisOgg = buildOggPage(serial = 11, seq = 0, headerType = 0x02, packets = listOf(idPacket)) +
            buildOggPage(serial = 11, seq = 1, headerType = 0x00, packets = listOf(commentPacket))

        val vorbisProbe = OggMetadataParser.parseWithInfo(ByteArrayInputStream(vorbisOgg))
        assertEquals(OggStreamCodec.VORBIS, vorbisProbe.codec)
        assertEquals(192, vorbisProbe.nominalBitrateKbps)
        assertEquals(vorbisOgg.size.toLong(), vorbisProbe.estimatedHeaderBytes)
        assertEquals("Probe Song", vorbisProbe.metadata.firstValue("TITLE"))

        val opusHead = "OpusHead".encodeToByteArray() + ByteArray(11)
        val opusTags = "OpusTags".encodeToByteArray() + buildVorbisCommentPayload(
            vendor = "libopus 1.4",
            comments = listOf("TITLE" to "Opus Probe"),
        )
        val opusOgg = buildOggPage(serial = 22, seq = 0, headerType = 0x02, packets = listOf(opusHead)) +
            buildOggPage(serial = 22, seq = 1, headerType = 0x00, packets = listOf(opusTags))

        val opusProbe = OggMetadataParser.parseWithInfo(ByteArrayInputStream(opusOgg))
        assertEquals(OggStreamCodec.OPUS, opusProbe.codec)
        assertNull(opusProbe.nominalBitrateKbps)
        assertEquals(opusOgg.size.toLong(), opusProbe.estimatedHeaderBytes)
        assertEquals("Opus Probe", opusProbe.metadata.firstValue("TITLE"))
    }

    @Test
    fun mp3BitrateSelectorMatchesSourceCodecBitrateAndTier() {
        // Manual override passes through unchanged
        assertEquals(
            192,
            Mp3BitrateSelector.selectTargetBitrateKbps(
                configuredBitrateKbps = 192,
                codec = OggStreamCodec.VORBIS,
                nominalBitrateKbps = 320,
                audioTier = "flac",
            ),
        )
        assertEquals(
            320,
            Mp3BitrateSelector.selectTargetBitrateKbps(
                configuredBitrateKbps = 320,
                codec = OggStreamCodec.OPUS,
                averageBitrateKbps = 64,
            ),
        )

        // Ogg-FLAC always targets 320 kbps
        assertEquals(
            320,
            Mp3BitrateSelector.selectTargetBitrateKbps(
                configuredBitrateKbps = Mp3BitrateSelector.AUTO_BITRATE_KBPS,
                codec = OggStreamCodec.OGG_FLAC,
            ),
        )

        // Vorbis nominal bitrate tiers (1.35x equivalent factor)
        assertEquals(
            128,
            Mp3BitrateSelector.selectTargetBitrateKbps(
                configuredBitrateKbps = 0,
                codec = OggStreamCodec.VORBIS,
                nominalBitrateKbps = 96,
            ),
        )
        assertEquals(
            192,
            Mp3BitrateSelector.selectTargetBitrateKbps(
                configuredBitrateKbps = 0,
                codec = OggStreamCodec.VORBIS,
                nominalBitrateKbps = 128,
            ),
        )
        assertEquals(
            256,
            Mp3BitrateSelector.selectTargetBitrateKbps(
                configuredBitrateKbps = 0,
                codec = OggStreamCodec.VORBIS,
                nominalBitrateKbps = 192,
            ),
        )
        assertEquals(
            320,
            Mp3BitrateSelector.selectTargetBitrateKbps(
                configuredBitrateKbps = 0,
                codec = OggStreamCodec.VORBIS,
                nominalBitrateKbps = 320,
            ),
        )

        // Opus average bitrate tiers (1.75x equivalent factor)
        assertEquals(
            128,
            Mp3BitrateSelector.selectTargetBitrateKbps(
                configuredBitrateKbps = 0,
                codec = OggStreamCodec.OPUS,
                averageBitrateKbps = 64,
            ),
        )
        assertEquals(
            192,
            Mp3BitrateSelector.selectTargetBitrateKbps(
                configuredBitrateKbps = 0,
                codec = OggStreamCodec.OPUS,
                averageBitrateKbps = 96,
            ),
        )
        assertEquals(
            256,
            Mp3BitrateSelector.selectTargetBitrateKbps(
                configuredBitrateKbps = 0,
                codec = OggStreamCodec.OPUS,
                averageBitrateKbps = 128,
            ),
        )
        assertEquals(
            320,
            Mp3BitrateSelector.selectTargetBitrateKbps(
                configuredBitrateKbps = 0,
                codec = OggStreamCodec.OPUS,
                averageBitrateKbps = 160,
            ),
        )

        // Estimate average bitrate after subtracting cover art / metadata overhead:
        // 10s of 96 kbps audio = 120,000 bytes + 500,000 bytes cover art = 620,000 bytes total
        assertEquals(
            96,
            Mp3BitrateSelector.estimateAverageBitrateKbps(
                fileSizeBytes = 620_000L,
                headerOverheadBytes = 500_000L,
                durationUs = 10_000_000L,
            ),
        )

        // Fallback to KGG audioTier when stream bitrate is unavailable
        assertEquals(192, Mp3BitrateSelector.selectTargetBitrateKbps(0, audioTier = "128"))
        assertEquals(192, Mp3BitrateSelector.selectTargetBitrateKbps(0, audioTier = "standard"))
        assertEquals(256, Mp3BitrateSelector.selectTargetBitrateKbps(0, audioTier = "192"))
        assertEquals(320, Mp3BitrateSelector.selectTargetBitrateKbps(0, audioTier = "high"))
        assertEquals(320, Mp3BitrateSelector.selectTargetBitrateKbps(0, audioTier = "flac"))
        assertEquals(320, Mp3BitrateSelector.selectTargetBitrateKbps(0, audioTier = "viper_atmos"))
        assertEquals(320, Mp3BitrateSelector.selectTargetBitrateKbps(0, audioTier = ""))
    }

    @Test
    fun lameMp3EncoderIsThreadSafeAcrossConcurrentInstances() {
        val pcm = generateSinePcm16Le(sampleRate = 44_100, channels = 2, frames = 44_100)
        val expected = encodeWithLame(pcm, sampleRate = 44_100, channels = 2, bitrateKbps = 320)

        val pool = Executors.newFixedThreadPool(2)
        try {
            val futures = (0 until 2).map {
                pool.submit(
                    Callable {
                        encodeWithLame(pcm, sampleRate = 44_100, channels = 2, bitrateKbps = 320)
                    },
                )
            }
            val out0 = futures[0].get()
            val out1 = futures[1].get()
            assertArrayEquals(expected, out0)
            assertArrayEquals(expected, out1)
        } finally {
            pool.shutdownNow()
        }
    }

    private fun encodeWithLame(
        pcm: ByteArray,
        sampleRate: Int,
        channels: Int,
        bitrateKbps: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        LameMp3Encoder(sampleRate = sampleRate, inputChannels = channels, bitrateKbps = bitrateKbps).use { encoder ->
            encoder.encodePcm16Le(pcm, 0, pcm.size, out)
            encoder.finish(out)
        }
        return out.toByteArray()
    }

    private fun assertValidMpeg1Layer3Stream(
        mp3: ByteArray,
        expectedBitrateKbps: Int,
        expectedSampleRate: Int,
        expectedMono: Boolean,
        minFrames: Int,
    ) {
        val expectedBitrateIdx = when (expectedBitrateKbps) {
            128 -> 9
            192 -> 11
            256 -> 13
            320 -> 14
            else -> error("Unsupported test bitrate: $expectedBitrateKbps")
        }
        val expectedSampleRateIdx = when (expectedSampleRate) {
            44_100 -> 0
            48_000 -> 1
            32_000 -> 2
            else -> error("Unsupported test sampleRate: $expectedSampleRate")
        }

        assertTrue("MP3 stream unexpectedly small: ${mp3.size}", mp3.size > 4_000)
        var offset = 0
        var frames = 0
        while (offset + 4 <= mp3.size) {
            val b0 = mp3[offset].toInt() and 0xFF
            val b1 = mp3[offset + 1].toInt() and 0xFF
            val b2 = mp3[offset + 2].toInt() and 0xFF
            val b3 = mp3[offset + 3].toInt() and 0xFF

            assertEquals("Sync byte 0 at frame $frames (offset=$offset)", 0xFF, b0)
            assertEquals("Sync bits at frame $frames (offset=$offset)", 0xE0, b1 and 0xE0)
            assertEquals("MPEG-1 version bits at frame $frames", 3, (b1 ushr 3) and 0x03)
            assertEquals("Layer III bits at frame $frames", 1, (b1 ushr 1) and 0x03)
            assertEquals("Bitrate index at frame $frames", expectedBitrateIdx, (b2 ushr 4) and 0x0F)
            assertEquals("Sample rate index at frame $frames", expectedSampleRateIdx, (b2 ushr 2) and 0x03)
            val channelMode = (b3 ushr 6) and 0x03
            if (expectedMono) {
                assertEquals("Mono channel mode at frame $frames", 3, channelMode)
            } else {
                assertTrue("Stereo/JointStereo mode at frame $frames", channelMode == 0 || channelMode == 1)
            }

            val padding = (b2 ushr 1) and 0x01
            val frameBytes = (144 * expectedBitrateKbps * 1000) / expectedSampleRate + padding
            offset += frameBytes
            frames++
        }

        assertEquals("MP3 stream must terminate cleanly on frame boundary", mp3.size, offset)
        assertTrue("Expected at least $minFrames frames, got $frames", frames >= minFrames)
    }

    @Test
    fun configModesAndFormatLabelsBehaveAsExpected() {
        assertEquals(OggOutputMode.KEEP_OGG, OggOutputMode.fromStorageKey(null))
        assertEquals(OggOutputMode.MP3, OggOutputMode.fromStorageKey("mp3"))
        assertEquals(OggOutputMode.FLAC, OggOutputMode.fromStorageKey("flac"))
        assertEquals(OggOutputMode.AUTO_MP3_BITRATE_KBPS, OggOutputMode.normalizeMp3Bitrate(999))
        assertEquals(OggOutputMode.AUTO_MP3_BITRATE_KBPS, OggOutputMode.normalizeMp3Bitrate(0))
        assertEquals(192, OggOutputMode.normalizeMp3Bitrate(192))
        assertEquals(320, OggOutputMode.normalizeMp3Bitrate(320))

        assertNull(DecryptConfig(oggOutputMode = OggOutputMode.KEEP_OGG).oggTranscodeBadge)
        assertEquals(
            "OGG → MP3 自动",
            DecryptConfig(oggOutputMode = OggOutputMode.MP3, oggMp3BitrateKbps = 0).oggTranscodeBadge,
        )
        assertEquals("OGG → MP3 320k", DecryptConfig(oggOutputMode = OggOutputMode.MP3, oggMp3BitrateKbps = 320).oggTranscodeBadge)
        assertEquals("OGG → FLAC", DecryptConfig(oggOutputMode = OggOutputMode.FLAC).oggTranscodeBadge)

        assertEquals(
            "OGG → MP3",
            TrackOutcome(sourceTitle = "a.kgg", succeeded = true, audioFormat = "mp3", sourceAudioFormat = "ogg").formatDisplayLabel,
        )
        assertEquals(
            "OGG → MP3 192k",
            TrackOutcome(
                sourceTitle = "a.kgg",
                succeeded = true,
                audioFormat = "mp3",
                sourceAudioFormat = "ogg",
                transcodedBitrateKbps = 192,
            ).formatDisplayLabel,
        )
        assertEquals(
            "FLAC",
            TrackOutcome(sourceTitle = "b.kgg", succeeded = true, audioFormat = "flac").formatDisplayLabel,
        )
        assertEquals("ogg", TrackDecryptPipeline.sniffAudioExtension("OggS\u0000\u0002".encodeToByteArray()))
        assertEquals("song", OutputNameSanitizer.stripLastExtension("song.kgg.ogg"))
    }

    private fun generateSinePcm16Le(sampleRate: Int, channels: Int, frames: Int): ByteArray {
        val out = ByteArray(frames * channels * 2)
        var pos = 0
        for (i in 0 until frames) {
            val sample = (sin(2.0 * PI * 440.0 * i / sampleRate) * 16_000.0).roundToInt().toShort()
            val lo = (sample.toInt() and 0xFF).toByte()
            val hi = ((sample.toInt() ushr 8) and 0xFF).toByte()
            repeat(channels) {
                out[pos++] = lo
                out[pos++] = hi
            }
        }
        return out
    }

    private fun buildVorbisCommentPayload(vendor: String, comments: List<Pair<String, String>>): ByteArray {
        val out = ByteArrayOutputStream()
        val vendorBytes = vendor.toByteArray(Charsets.UTF_8)
        writeLe32(out, vendorBytes.size)
        out.write(vendorBytes)
        writeLe32(out, comments.size)
        for ((k, v) in comments) {
            val entry = "$k=$v".toByteArray(Charsets.UTF_8)
            writeLe32(out, entry.size)
            out.write(entry)
        }
        return out.toByteArray()
    }

    private fun buildOggPage(serial: Int, seq: Int, headerType: Int, packets: List<ByteArray>): ByteArray {
        val lacing = ByteArrayOutputStream()
        val body = ByteArrayOutputStream()
        for (pkt in packets) {
            var rem = pkt.size
            while (rem >= 255) {
                lacing.write(255)
                rem -= 255
            }
            lacing.write(rem)
            body.write(pkt)
        }
        return assembleRawOggPage(serial, seq, headerType, lacing.toByteArray(), body.toByteArray())
    }

    private fun buildSpanningOggPages(
        serial: Int,
        startSeq: Int,
        packet: ByteArray,
        trailingPacket: ByteArray,
    ): ByteArray {
        require(packet.size > 255) { "Test packet must exceed 255 bytes to span pages (got ${packet.size})" }
        val chunk1 = packet.copyOfRange(0, 255)
        val chunk2 = packet.copyOfRange(255, packet.size)

        val page1 = assembleRawOggPage(
            serial = serial,
            seq = startSeq,
            headerType = 0x00,
            lacing = byteArrayOf(255.toByte()),
            body = chunk1,
        )

        val lacing2 = ByteArrayOutputStream()
        val body2 = ByteArrayOutputStream()
        var rem = chunk2.size
        while (rem >= 255) {
            lacing2.write(255)
            rem -= 255
        }
        lacing2.write(rem)
        body2.write(chunk2)

        rem = trailingPacket.size
        while (rem >= 255) {
            lacing2.write(255)
            rem -= 255
        }
        lacing2.write(rem)
        body2.write(trailingPacket)

        val page2 = assembleRawOggPage(
            serial = serial,
            seq = startSeq + 1,
            headerType = 0x01, // continued packet
            lacing = lacing2.toByteArray(),
            body = body2.toByteArray(),
        )
        return page1 + page2
    }

    private fun assembleRawOggPage(
        serial: Int,
        seq: Int,
        headerType: Int,
        lacing: ByteArray,
        body: ByteArray,
    ): ByteArray {
        val header = ByteArray(27)
        "OggS".encodeToByteArray().copyInto(header, 0)
        header[4] = 0
        header[5] = headerType.toByte()
        putInt32LE(header, 14, serial)
        putInt32LE(header, 18, seq)
        header[26] = lacing.size.toByte()
        return header + lacing + body
    }

    private fun writeLe32(out: ByteArrayOutputStream, value: Int) {
        val buf = ByteArray(4)
        putInt32LE(buf, 0, value)
        out.write(buf)
    }
}
