package com.dizzydizzyk.kggdecrypt.core

import com.dizzydizzyk.kggdecrypt.service.BatchSummary
import com.dizzydizzyk.kggdecrypt.service.DirectoryScanner
import com.dizzydizzyk.kggdecrypt.service.EkeyExportFormatter
import com.dizzydizzyk.kggdecrypt.service.TrackOutcome
import com.dizzydizzyk.kggdecrypt.util.EndianCodec.getInt32BE
import com.dizzydizzyk.kggdecrypt.util.OutputNameSanitizer
import com.dizzydizzyk.kggdecrypt.util.EndianCodec.putInt32BE
import com.dizzydizzyk.kggdecrypt.util.EndianCodec.putInt32LE
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class TrackDecryptPipelineTest {
    @Test
    fun readsContainerMetadataFields() {
        val digest = "a1b2c3d4e5f60718293a4b5c6d7e8f90"
        val tier = "flac"
        val header = forgeHeader(
            payloadStart = 2048,
            mediaTrackId = 987654321L,
            trackDigest = digest,
            audioTier = tier,
        )

        assertTrue(hasKggSignature(header))
        val meta = readContainerMetadata(header)
        assertEquals(2048u, meta.payloadStart)
        assertEquals(5u, meta.cipherVer)
        assertEquals(987654321L, meta.mediaTrackId)
        assertEquals(digest, meta.trackDigest)
        assertEquals(tier, meta.audioTier)
    }

    @Test
    fun vaultReaderExtractsRawEntry() {
        val entryKey = "abcdef0123456789abcdef0123456789"
        val entryVal = "sample-ekey-value-99999".encodeToByteArray()
        val image = forgeMmkvImage(mapOf(entryKey to entryVal))

        val reader = VaultStoreReader(image)
        assertArrayEquals(entryVal, reader.lookupEntry(entryKey))
    }

    @Test
    fun vaultReaderHandlesShortValuesScalarsUpdatesTombstonesAndTrailingBytes() {
        val out = ByteArrayOutputStream()
        val body = ByteArrayOutputStream()

        fun writeVarint(dst: ByteArrayOutputStream, value: Int) {
            var rem = value
            while (rem >= 0x80) {
                dst.write((rem and 0x7F) or 0x80)
                rem = rem ushr 7
            }
            dst.write(rem)
        }

        fun writeStringEntry(key: String, value: ByteArray) {
            val kb = key.encodeToByteArray()
            writeVarint(body, kb.size)
            body.write(kb)
            val inner = ByteArrayOutputStream()
            writeVarint(inner, value.size)
            inner.write(value)
            val container = inner.toByteArray()
            writeVarint(body, container.size)
            body.write(container)
        }

        fun writeScalarEntry(key: String, rawBytes: ByteArray) {
            val kb = key.encodeToByteArray()
            writeVarint(body, kb.size)
            body.write(kb)
            writeVarint(body, rawBytes.size)
            body.write(rawBytes)
        }

        val longKey = "11111111111111111111111111111111"
        val shortKey = "22222222222222222222222222222222"
        val deletedKey = "33333333333333333333333333333333"
        val oldVal = "OLD_EKEY".encodeToByteArray()
        val newVal = ("NEW_EKEY_" + "A".repeat(320)).encodeToByteArray()
        val shortVal = "SHORT_12".encodeToByteArray()

        // Scalar int entry + short entry + deleted entry + updated entry
        writeScalarEntry("mmkv_version_flag", byteArrayOf(0x01))
        writeStringEntry(deletedKey, "TO_DELETE".encodeToByteArray())
        writeStringEntry(longKey, oldVal)
        writeStringEntry(shortKey, shortVal)
        writeStringEntry(longKey, newVal)
        // MMKV deletion tombstone (containerLen = 0)
        writeScalarEntry(deletedKey, ByteArray(0))

        val bodyBytes = body.toByteArray()
        val header = ByteArray(8)
        putInt32LE(header, 0, 4 + bodyBytes.size)
        putInt32LE(header, 4, 0x07FFFFFF)
        out.write(header)
        out.write(bodyBytes)

        // Append stale record beyond actualSize that must be ignored.
        val stale = ByteArrayOutputStream()
        writeStringEntry("stale_key_beyond_actual_size", "STALE".encodeToByteArray())
        out.write(stale.toByteArray())
        out.write(ByteArray(64))

        val reader = VaultStoreReader(out.toByteArray())
        assertArrayEquals(newVal, reader.lookupEntry(longKey))
        assertArrayEquals(shortVal, reader.lookupEntry(shortKey))
        assertNull(reader.lookupEntry(deletedKey))
        assertNull(reader.lookupEntry("stale_key_beyond_actual_size"))
    }

    @Test
    fun pipelineRecoversFlacPayloadEndToEnd() {
        val digest = "0123456789abcdef0123456789abcdef"
        val rawEkey = forgeV1Ekey(bodySize = 350)
        val unwrappedKey = KeyUnwrapper.unwrapEkey(rawEkey)

        val expectedAudio = ByteArray(12_345) { (it * 31 + 5).toByte() }
        "fLaC".encodeToByteArray().copyInto(expectedAudio, 0)

        val cipherAudio = expectedAudio.copyOf()
        AudioStreamCipher.buildDecoder(unwrappedKey).transform(cipherAudio, 0L)

        val header = forgeHeader(
            payloadStart = 1024,
            mediaTrackId = 12345L,
            trackDigest = digest,
            audioTier = "flac",
        )
        val container = header + cipherAudio

        val vaultImage = forgeMmkvImage(mapOf(digest to rawEkey))
        val provider = TrackKeyProvider(openLocalStore = { openMmkvKeyStore(vaultImage) })
        val sink = ByteArrayOutputStream()
        var sniffedFormat = ""

        val summary = TrackDecryptPipeline.processStream(
            sourceStream = ByteArrayInputStream(container),
            keyProvider = provider,
            createSink = { fmt ->
                sniffedFormat = fmt
                sink
            },
        )

        assertEquals("flac", sniffedFormat)
        assertEquals("flac", summary.audioFormat)
        assertEquals(expectedAudio.size.toLong(), summary.outputBytes)
        assertArrayEquals(expectedAudio, sink.toByteArray())
    }

    @Test
    fun remoteClientDecryptsAesEnvelope() {
        val secret = "105k9%4a04py5dt"
        val aesKey = (secret + "0".repeat(32)).take(32).toByteArray(Charsets.US_ASCII)
        val aesIv = aesKey.copyOfRange(0, 16)
        val plain = "SAMPLE_REMOTE_EKEY".encodeToByteArray()

        val aes = Cipher.getInstance("AES/CBC/PKCS5Padding")
        aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(aesIv))
        val encoded = Base64.getEncoder().encodeToString(aes.doFinal(plain))

        assertArrayEquals(plain, RemoteKeyClient.decryptServerEnvelope(encoded))
    }

    @Test
    fun parsesRemoteCredentialsFromJsonAndRoundTrips() {
        val raw = """
            {
              "token": "sample-token-abc",
              "userid": 123456789,
              "mid": "sample-mid-001",
              "dfid": "sample-dfid-002",
              "uuid": "sample-uuid-003",
              "appid": "1005",
              "clientver": "20200"
            }
        """.trimIndent()

        val parsed = RemoteCredentials.parseJson(raw).getOrThrow()
        assertEquals("sample-token-abc", parsed.authToken)
        assertEquals("123456789", parsed.accountId)
        assertEquals("sample-mid-001", parsed.deviceMid)
        assertEquals("sample-dfid-002", parsed.deviceDfid)
        assertEquals("sample-uuid-003", parsed.deviceUuid)
        assertEquals("1005", parsed.appId)
        assertEquals("20200", parsed.clientVersion)
        assertTrue(parsed.isComplete)

        val reparsed = RemoteCredentials.parseJson(parsed.toPrettyJson()).getOrThrow()
        assertEquals(parsed, reparsed)
    }

    @Test
    fun rejectsIncompleteOrMalformedRemoteCredentialsJson() {
        val missingUuid = """
            {
              "token": "t",
              "userid": "1",
              "mid": "m",
              "dfid": "d"
            }
        """.trimIndent()
        assertTrue(RemoteCredentials.parseJson(missingUuid).isFailure)
        assertTrue(RemoteCredentials.parseJson("not-json").isFailure)
    }

    @Test
    fun parsesRemoteCredentialsJsonWithExtraNestedObjectsAndNulls() {
        val raw = """
            {
              "token": "tok-1",
              "userid": "u-1",
              "mid": "m-1",
              "dfid": "d-1",
              "uuid": "u-uuid",
              "appid": null,
              "clientver": null,
              "extra_obj": {"nested": [1, 2, {"k": "v"}]},
              "extra_arr": ["a", "b"]
            }
        """.trimIndent()
        val parsed = RemoteCredentials.parseJson(raw).getOrThrow()
        assertEquals(RemoteCredentials.DEFAULT_APP_ID, parsed.appId)
        assertEquals(RemoteCredentials.DEFAULT_CLIENT_VERSION, parsed.clientVersion)
        assertTrue(parsed.isComplete)
    }

    @Test
    fun trackKeyProviderPropagatesRemoteErrorInsteadOfSwallowing() {
        val provider = TrackKeyProvider(
            remoteLookup = { _, _, _ -> throw IllegalStateException("在线接口未返回 en_ekey (HTTP 403)") },
            openLocalStore = { LocalKeyStore { null } },
        )
        val thrown = assertThrows(IllegalStateException::class.java) {
            provider.resolveRawEkey("deadbeef", 123L, "flac")
        }
        assertTrue(thrown.message.orEmpty().contains("HTTP 403"))
    }

    @Test
    fun extractsKugooIdAndTokenFromWebCookieHeader() {
        val cookieHeader =
            "kg_mid=mockmid123456; kg_dfid=mockdfid789; " +
                "Kugoo=KugooID=100020003&KugooPwd=ABCDEF&NickName=%u0074%u0065%u0073%u0074&" +
                "Pic=http://example.com/avatar.jpg&RegState=1&RegFrom=&" +
                "t=deadbeef0123456789abcdef&t_ts=1796101408&t_key=&a_id=1014&ct=1796101408"

        val session = KugooCookieParser.parseCookieHeader(cookieHeader)
        assertEquals("100020003", session?.accountId)
        assertEquals("deadbeef0123456789abcdef", session?.authToken)
        assertEquals("mockmid123456", session?.mid)
        assertEquals("mockdfid789", session?.dfid)
    }

    @Test
    fun extractsKugooCookieWhenPercentEncodedAndRejectsMissingToken() {
        val encoded = "Kugoo=KugooID%3D888777%26NickName%3D%u0061%26t%3Dtok_999%26ct%3D123"
        val session = KugooCookieParser.parseCookieHeader(encoded)
        assertEquals("888777", session?.accountId)
        assertEquals("tok_999", session?.authToken)

        val missingToken = "Kugoo=KugooID=888777&t=&ct=123"
        assertEquals(null, KugooCookieParser.parseCookieHeader(missingToken))
    }

    @Test
    fun generates32CharUppercaseHexUuid() {
        val uuid = RemoteCredentials.generateDeviceUuid()
        assertEquals(32, uuid.length)
        assertTrue(Regex("^[0-9A-F]{32}$").matches(uuid))
    }

    @Test
    fun probesMetadataAndResolvesRawEkeyFromLocalOrRemote() {
        val digest = "fedcba9876543210fedcba9876543210"
        val header = forgeHeader(
            payloadStart = 1024,
            mediaTrackId = 424242L,
            trackDigest = digest,
            audioTier = "high",
        )
        val meta = TrackDecryptPipeline.probeMetadata(ByteArrayInputStream(header))
        assertEquals(digest, meta.trackDigest)
        assertEquals(424242L, meta.mediaTrackId)
        assertEquals("high", meta.audioTier)

        val localEkey = "LOCAL_RAW_EKEY_123"
        val localVault = forgeMmkvImage(mapOf(digest to localEkey.encodeToByteArray()))
        val localProvider = TrackKeyProvider(
            remoteLookup = { _, _, _ -> "REMOTE_FALLBACK".encodeToByteArray() },
            openLocalStore = { openMmkvKeyStore(localVault) },
        )
        val fromLocal = localProvider.resolveRawEkey(meta.trackDigest, meta.mediaTrackId, meta.audioTier)
        assertEquals(localEkey, fromLocal.ekeyText)
        assertEquals(EkeyOrigin.LOCAL_VAULT, fromLocal.origin)

        val remoteEkey = "REMOTE_RAW_EKEY_456"
        val remoteProvider = TrackKeyProvider(
            remoteLookup = { _, _, _ -> remoteEkey.encodeToByteArray() },
            openLocalStore = { LocalKeyStore { null } },
        )
        val fromRemote = remoteProvider.resolveRawEkey(meta.trackDigest, meta.mediaTrackId, meta.audioTier)
        assertEquals(remoteEkey, fromRemote.ekeyText)
        assertEquals(EkeyOrigin.REMOTE_API, fromRemote.origin)
    }

    @Test
    fun formatsEkeyExportEntriesAsEscapedJson() {
        val json = EkeyExportFormatter.toJson(
            listOf(
                EkeyExportFormatter.Entry(
                    file = "sub/song \"A\".kgg",
                    hash = "abc123",
                    ekey = "EKEY_VAL_1",
                    quality = "flac",
                ),
            ),
        )
        assertTrue(json.contains("\"file\": \"sub/song \\\"A\\\".kgg\""))
        assertTrue(json.contains("\"hash\": \"abc123\""))
        assertTrue(json.contains("\"quality\": \"flac\""))
        assertTrue(json.contains("\"ekey\": \"EKEY_VAL_1\""))
    }

    @Test
    fun recognizesKggAndKggFlacExtensionsAndStripsProperly() {
        assertTrue(DirectoryScanner.isKggFileName("track.kgg"))
        assertTrue(DirectoryScanner.isKggFileName("track.KGG"))
        assertTrue(DirectoryScanner.isKggFileName("track.kgg.flac"))
        assertTrue(DirectoryScanner.isKggFileName("track.KGG.FLAC"))
        assertEquals(false, DirectoryScanner.isKggFileName("track.flac"))
        assertEquals(false, DirectoryScanner.isKggFileName("track.mp3"))

        assertEquals("song", OutputNameSanitizer.stripLastExtension("song.kgg"))
        assertEquals("song", OutputNameSanitizer.stripLastExtension("song.kgg.flac"))
        assertEquals("song", OutputNameSanitizer.stripLastExtension("song.KGG.FLAC"))
    }

    @Test
    fun databaseLookupTakesPriorityOverVaultAndRemote() {
        val digest = "1234567890abcdef1234567890abcdef"
        var vaultOpened = false
        var remoteCalled = false

        val provider = TrackKeyProvider(
            databaseLookup = { key ->
                if (key == digest) "DB_CACHED_EKEY".encodeToByteArray() else null
            },
            remoteLookup = { _, _, _ ->
                remoteCalled = true
                "REMOTE_EKEY".encodeToByteArray()
            },
            openLocalStore = {
                vaultOpened = true
                LocalKeyStore { "VAULT_EKEY".encodeToByteArray() }
            },
        )

        val resolved = provider.resolveRawEkey(digest, 100L, "flac")
        assertEquals("DB_CACHED_EKEY", resolved.ekeyText)
        assertEquals(EkeyOrigin.LOCAL_DATABASE, resolved.origin)
        assertEquals(false, vaultOpened)
        assertEquals(false, remoteCalled)
    }

    @Test
    fun databaseMissFallsBackToVaultAndPipelineReturnsResolvedEkey() {
        val digest = "99887766554433221100ffeeddccbbaa"
        val rawEkey = forgeV1Ekey(bodySize = 350)
        val unwrappedKey = KeyUnwrapper.unwrapEkey(rawEkey)

        val expectedAudio = ByteArray(4096) { (it * 17 + 3).toByte() }
        "fLaC".encodeToByteArray().copyInto(expectedAudio, 0)
        val cipherAudio = expectedAudio.copyOf()
        AudioStreamCipher.buildDecoder(unwrappedKey).transform(cipherAudio, 0L)

        val container = forgeHeader(
            payloadStart = 1024,
            mediaTrackId = 777L,
            trackDigest = digest,
            audioTier = "flac",
        ) + cipherAudio

        val vaultImage = forgeMmkvImage(mapOf(digest to rawEkey))
        val provider = TrackKeyProvider(
            databaseLookup = { null },
            openLocalStore = { openMmkvKeyStore(vaultImage) },
        )

        val sink = ByteArrayOutputStream()
        var callbackOrigin: EkeyOrigin? = null
        val summary = TrackDecryptPipeline.processStream(
            sourceStream = ByteArrayInputStream(container),
            keyProvider = provider,
            createSink = { sink },
            onKeyResolved = { resolved -> callbackOrigin = resolved.origin },
        )

        assertEquals(EkeyOrigin.LOCAL_VAULT, callbackOrigin)
        assertEquals(EkeyOrigin.LOCAL_VAULT, summary.resolvedEkey?.origin)
        assertEquals(rawEkey.decodeToString().trim(), summary.resolvedEkey?.ekeyText)
        assertArrayEquals(expectedAudio, sink.toByteArray())

        val batchSummary = BatchSummary(
            items = listOf(
                TrackOutcome("a.kgg", succeeded = true, keyOrigin = EkeyOrigin.REMOTE_API),
                TrackOutcome("b.kgg", succeeded = true, keyOrigin = EkeyOrigin.LOCAL_DATABASE),
                TrackOutcome("c.kgg", succeeded = true, keyOrigin = EkeyOrigin.LOCAL_DATABASE),
                TrackOutcome("d.kgg", succeeded = false, keyOrigin = EkeyOrigin.REMOTE_API),
            ),
            elapsedMs = 100L,
        )
        assertEquals(
            linkedMapOf(
                EkeyOrigin.LOCAL_DATABASE to 2,
                EkeyOrigin.REMOTE_API to 1,
            ),
            batchSummary.originCounts,
        )
    }

    @Test
    fun processStreamSurvivesZeroLengthReads() {
        val digest = "0f1e2d3c4b5a69788796a5b4c3d2e1f0"
        val rawEkey = forgeV1Ekey(bodySize = 350)
        val unwrappedKey = KeyUnwrapper.unwrapEkey(rawEkey)

        val audio = ByteArray(9_000) { (it * 23 + 7).toByte() }
        "fLaC".encodeToByteArray().copyInto(audio, 0)
        val cipher = audio.copyOf().also { AudioStreamCipher.buildDecoder(unwrappedKey).transform(it, 0L) }
        // payloadStart 2048 also forces the 1024-byte header gap through the read fallback below,
        // because ZeroReadInputStream always reports skip() as 0.
        val container = forgeHeader(2048, 909L, digest, "flac") + cipher

        val provider = TrackKeyProvider(
            databaseLookup = { rawEkey },
            openLocalStore = { LocalKeyStore { null } },
        )
        val sink = ByteArrayOutputStream()
        val summary = TrackDecryptPipeline.processStream(
            sourceStream = ZeroReadInputStream(ByteArrayInputStream(container)),
            keyProvider = provider,
            createSink = { sink },
        )

        assertEquals("flac", summary.audioFormat)
        assertEquals(audio.size.toLong(), summary.outputBytes)
        assertArrayEquals(audio, sink.toByteArray())
    }

    @Test
    fun probesMetadataFromStreamThatReturnsZeroLengthReads() {
        val header = forgeHeader(
            payloadStart = 1024,
            mediaTrackId = 4242L,
            trackDigest = "1234abcd1234abcd1234abcd1234abcd",
            audioTier = "high",
        )

        val meta = TrackDecryptPipeline.probeMetadata(
            ZeroReadInputStream(ByteArrayInputStream(header)),
        )

        assertEquals(1024u, meta.payloadStart)
        assertEquals(4242L, meta.mediaTrackId)
        assertEquals("high", meta.audioTier)
    }

    @Test
    fun reusableIoBufferHandlesGapAndMultiChunkStreams() {
        val digest = "cafebabe0123456789abcdef01234567"
        val rawEkey = forgeV1Ekey(bodySize = 350)
        val unwrappedKey = KeyUnwrapper.unwrapEkey(rawEkey)

        val sharedBuffer = ByteArray(4096) { 0xAA.toByte() }
        val provider = TrackKeyProvider(
            databaseLookup = { rawEkey },
            openLocalStore = { LocalKeyStore { null } },
        )

        // Stream 1: payloadStart = 2048 (1024-byte gap) and payload > sharedBuffer.size
        val audio1 = ByteArray(10_500) { (it * 29 + 11).toByte() }
        "fLaC".encodeToByteArray().copyInto(audio1, 0)
        val cipher1 = audio1.copyOf().also { AudioStreamCipher.buildDecoder(unwrappedKey).transform(it, 0L) }
        val container1 = forgeHeader(2048, 1L, digest, "flac") + cipher1
        val sink1 = ByteArrayOutputStream()
        val summary1 = TrackDecryptPipeline.processStream(
            sourceStream = ByteArrayInputStream(container1),
            keyProvider = provider,
            createSink = { sink1 },
            ioBuffer = sharedBuffer,
        )
        assertEquals("flac", summary1.audioFormat)
        assertArrayEquals(audio1, sink1.toByteArray())

        // Stream 2: reuse the same dirty buffer for a small MP3 payload < sharedBuffer.size
        val audio2 = ByteArray(512) { (it * 7 + 3).toByte() }
        "ID3".encodeToByteArray().copyInto(audio2, 0)
        val cipher2 = audio2.copyOf().also { AudioStreamCipher.buildDecoder(unwrappedKey).transform(it, 0L) }
        val container2 = forgeHeader(1024, 2L, digest, "high") + cipher2
        val sink2 = ByteArrayOutputStream()
        val summary2 = TrackDecryptPipeline.processStream(
            sourceStream = ByteArrayInputStream(container2),
            keyProvider = provider,
            createSink = { sink2 },
            ioBuffer = sharedBuffer,
        )
        assertEquals("mp3", summary2.audioFormat)
        assertArrayEquals(audio2, sink2.toByteArray())
    }

    @Test
    fun ekeyRecordMergerPreservesMetadataAndExportsJson() {
        val initial = EkeyRecord(
            trackDigest = "aabbccdd",
            ekey = "EKEY_V1",
            fileName = "Song.kgg",
            mediaTrackId = 555L,
            audioTier = "flac",
            origin = EkeyOrigin.REMOTE_API,
            updatedAt = 1_000L,
        )

        val backfilled = EkeyRecordMerger.merge(
            existing = initial,
            incoming = EkeyRecord(
                trackDigest = " aabbccdd ",
                ekey = " EKEY_V1 ",
                fileName = "",
                mediaTrackId = 0L,
                audioTier = "",
                origin = EkeyOrigin.LOCAL_DATABASE,
                updatedAt = 2_000L,
            ),
        )
        assertEquals("aabbccdd", backfilled.trackDigest)
        assertEquals("EKEY_V1", backfilled.ekey)
        assertEquals("Song.kgg", backfilled.fileName)
        assertEquals(555L, backfilled.mediaTrackId)
        assertEquals("flac", backfilled.audioTier)
        assertEquals(EkeyOrigin.REMOTE_API, backfilled.origin)
        assertEquals(2_000L, backfilled.updatedAt)

        val updated = EkeyRecordMerger.merge(
            existing = backfilled,
            incoming = EkeyRecord(
                trackDigest = "aabbccdd",
                ekey = "EKEY_V2",
                fileName = "Renamed.kgg.flac",
                mediaTrackId = 666L,
                audioTier = "high",
                origin = EkeyOrigin.LOCAL_VAULT,
                updatedAt = 3_000L,
            ),
        )
        assertEquals("EKEY_V2", updated.ekey)
        assertEquals("Renamed.kgg.flac", updated.fileName)
        assertEquals(666L, updated.mediaTrackId)
        assertEquals("high", updated.audioTier)
        assertEquals(EkeyOrigin.LOCAL_VAULT, updated.origin)

        assertTrue(EkeyRecordMerger.matchesQuery(updated, "renamed"))
        assertTrue(EkeyRecordMerger.matchesQuery(updated, "AABB"))
        assertTrue(EkeyRecordMerger.matchesQuery(updated, "EKEY_V2"))
        assertEquals(false, EkeyRecordMerger.matchesQuery(updated, "nonexistent"))

        val json = EkeyExportFormatter.toJsonFromRecords(listOf(updated))
        assertTrue(json.contains("\"file\": \"Renamed.kgg.flac\""))
        assertTrue(json.contains("\"hash\": \"aabbccdd\""))
        assertTrue(json.contains("\"quality\": \"high\""))
        assertTrue(json.contains("\"ekey\": \"EKEY_V2\""))
    }

    private fun forgeHeader(
        payloadStart: Int,
        mediaTrackId: Long,
        trackDigest: String,
        audioTier: String,
    ): ByteArray {
        val slab = ByteArray(payloadStart)
        CONTAINER_SIGNATURE.copyInto(slab, 0)
        putInt32LE(slab, 16, payloadStart)
        putInt32LE(slab, 20, 5)
        putInt32LE(slab, 0x3C, mediaTrackId.toInt())

        val digestBytes = trackDigest.encodeToByteArray()
        putInt32LE(slab, 68, digestBytes.size)
        digestBytes.copyInto(slab, 72)

        val tierBytes = audioTier.encodeToByteArray()
        putInt32LE(slab, 0x68, tierBytes.size)
        tierBytes.copyInto(slab, 0x6C)
        return slab
    }

    private fun forgeMmkvImage(entries: Map<String, ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        fun writeVarint(dst: ByteArrayOutputStream, value: Int) {
            var rem = value
            while (rem >= 0x80) {
                dst.write((rem and 0x7F) or 0x80)
                rem = rem ushr 7
            }
            dst.write(rem)
        }
        for ((k, v) in entries) {
            val kb = k.encodeToByteArray()
            writeVarint(body, kb.size)
            body.write(kb)
            val inner = ByteArrayOutputStream()
            writeVarint(inner, v.size)
            inner.write(v)
            val container = inner.toByteArray()
            writeVarint(body, container.size)
            body.write(container)
        }
        val bodyBytes = body.toByteArray()
        val header = ByteArray(8)
        putInt32LE(header, 0, 4 + bodyBytes.size)
        putInt32LE(header, 4, 0x07FFFFFF)
        return header + bodyBytes
    }

    private fun forgeV1Ekey(bodySize: Int): ByteArray {
        val head8 = ByteArray(8) { (it + 17).toByte() }
        val body = ByteArray(bodySize) { ((it * 13 + 9) and 0xFF).toByte() }
        val salt = KeyUnwrapper.generateSaltTable(106, 8)
        val teaSecret = ByteArray(16)
        for (i in 0 until 8) {
            teaSecret[i shl 1] = salt[i]
            teaSecret[(i shl 1) + 1] = head8[i]
        }
        val encBody = encodeFramedTea(body, teaSecret)
        return Base64.getEncoder().encode(head8 + encBody)
    }

    private fun encodeFramedTea(plain: ByteArray, secret: ByteArray): ByteArray {
        val pad = (8 - ((plain.size + 1 + 2 + 7) % 8)) % 8
        val total = 1 + pad + 2 + plain.size + 7
        val framed = ByteArray(total)
        framed[0] = ((pad and 0x7) or 0xF8).toByte()
        for (i in 1..pad + 2) framed[i] = (i * 7 + 3).toByte()
        plain.copyInto(framed, 1 + pad + 2)

        val cipher = ByteArray(total)
        var prevPlain = ByteArray(8)
        var prevCipher = ByteArray(8)
        var pos = 0
        while (pos < total) {
            val mixed = ByteArray(8) { i -> (framed[pos + i].toInt() xor prevCipher[i].toInt()).toByte() }
            val enc = encodeTeaBlock(mixed, secret, 32)
            for (i in 0 until 8) {
                cipher[pos + i] = (enc[i].toInt() xor prevPlain[i].toInt()).toByte()
            }
            prevPlain = mixed
            prevCipher = cipher.copyOfRange(pos, pos + 8)
            pos += 8
        }
        return cipher
    }

    private fun encodeTeaBlock(src: ByteArray, secret: ByteArray, rounds: Int): ByteArray {
        var left = getInt32BE(src, 0).toUInt()
        var right = getInt32BE(src, 4).toUInt()
        val k0 = getInt32BE(secret, 0).toUInt()
        val k1 = getInt32BE(secret, 4).toUInt()
        val k2 = getInt32BE(secret, 8).toUInt()
        val k3 = getInt32BE(secret, 12).toUInt()
        val delta = 0x9e3779b9u
        var acc = 0u
        repeat(rounds / 2) {
            acc += delta
            left += ((right shl 4) + k0) xor (right + acc) xor ((right shr 5) + k1)
            right += ((left shl 4) + k2) xor (left + acc) xor ((left shr 5) + k3)
        }
        return ByteArray(8).also {
            putInt32BE(it, 0, left.toInt())
            putInt32BE(it, 4, right.toInt())
        }
    }
}
