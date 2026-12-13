package com.dizzydizzyk.kggdecrypt.service

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.dizzydizzyk.kggdecrypt.core.AudioStreamCipher
import com.dizzydizzyk.kggdecrypt.core.EkeyOrigin
import com.dizzydizzyk.kggdecrypt.core.EkeyRecord
import com.dizzydizzyk.kggdecrypt.core.EkeyStore
import com.dizzydizzyk.kggdecrypt.core.LocalKeyStore
import com.dizzydizzyk.kggdecrypt.core.RemoteKeyClient
import com.dizzydizzyk.kggdecrypt.core.ResolvedEkey
import com.dizzydizzyk.kggdecrypt.core.SuVaultExtractor
import com.dizzydizzyk.kggdecrypt.core.TrackDecryptPipeline
import com.dizzydizzyk.kggdecrypt.core.TrackKeyProvider
import com.dizzydizzyk.kggdecrypt.core.openMmkvKeyStore
import com.dizzydizzyk.kggdecrypt.util.OutputNameSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

data class QueuedTrack(
    val uri: Uri,
    val title: String,
)

data class TrackOutcome(
    val sourceTitle: String,
    val succeeded: Boolean,
    val savedName: String? = null,
    val audioFormat: String? = null,
    val sourceAudioFormat: String? = null,
    val transcodedBitrateKbps: Int? = null,
    val keyOrigin: EkeyOrigin? = null,
    val failureReason: String? = null,
    val uri: Uri? = null,
) {
    val formatDisplayLabel: String?
        get() {
            val target = audioFormat?.takeIf { it.isNotBlank() }?.uppercase() ?: return null
            val source = sourceAudioFormat
                ?.takeIf { it.isNotBlank() && !it.equals(audioFormat, ignoreCase = true) }
                ?.uppercase()
            return if (source != null) {
                if (transcodedBitrateKbps != null && target == "MP3") {
                    "$source → $target ${transcodedBitrateKbps}k"
                } else {
                    "$source → $target"
                }
            } else {
                target
            }
        }
}

data class BatchSummary(
    val items: List<TrackOutcome>,
    val elapsedMs: Long,
) {
    val okCount: Int get() = items.count { it.succeeded }
    val errCount: Int get() = items.count { !it.succeeded }
    val originCounts: Map<EkeyOrigin, Int>
        get() {
            val counts = items.asSequence()
                .filter { it.succeeded }
                .mapNotNull { it.keyOrigin }
                .groupingBy { it }
                .eachCount()
            return buildMap {
                for (origin in EkeyOrigin.entries) {
                    val count = counts[origin] ?: continue
                    if (count > 0) put(origin, count)
                }
            }
        }
}

data class EkeyOutcome(
    val uri: Uri,
    val sourceTitle: String,
    val succeeded: Boolean,
    val ekey: String? = null,
    val origin: EkeyOrigin? = null,
    val trackDigest: String? = null,
    val mediaTrackId: Long = 0L,
    val audioTier: String? = null,
    val failureReason: String? = null,
)

data class EkeyBatchSummary(
    val items: List<EkeyOutcome>,
    val elapsedMs: Long,
) {
    val okCount: Int get() = items.count { it.succeeded }
    val errCount: Int get() = items.count { !it.succeeded }
}

object EkeyExportFormatter {
    data class Entry(
        val file: String,
        val hash: String,
        val ekey: String,
        val quality: String? = null,
    )

    fun toJsonFromRecords(records: List<EkeyRecord>): String = toJson(
        records.map { record ->
            Entry(
                file = record.fileName,
                hash = record.trackDigest,
                ekey = record.ekey,
                quality = record.audioTier.takeIf { it.isNotBlank() },
            )
        },
    )

    fun toJson(entries: List<Entry>): String = buildString {
        appendLine("[")
        entries.forEachIndexed { index, entry ->
            appendLine("  {")
            appendLine("    \"file\": \"${escapeJson(entry.file)}\",")
            appendLine("    \"hash\": \"${escapeJson(entry.hash)}\",")
            if (!entry.quality.isNullOrBlank()) {
                appendLine("    \"quality\": \"${escapeJson(entry.quality)}\",")
            }
            appendLine("    \"ekey\": \"${escapeJson(entry.ekey)}\"")
            append(if (index < entries.lastIndex) "  }," else "  }")
            appendLine()
        }
        append("]")
    }

    private fun escapeJson(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }
}

class BatchDecryptEngine(
    private val appContext: Context,
    private val ekeyStore: EkeyStore,
) {
    companion object {
        private const val LOG_TAG = "BatchDecryptEngine"
        val TARGET_FOLDER = "${Environment.DIRECTORY_MUSIC}/KggDecrypt/"
        private const val MIN_WORKER_LANES = 4
        private const val MAX_WORKER_LANES = 6
        private const val MAX_TRANSCODE_LANES = 2
        const val EKEY_BATCH_DELAY_MS = 350L
    }

    private val suExtractor by lazy { SuVaultExtractor(appContext.cacheDir) }

    fun queryTrackTitle(uri: Uri): String {
        if (uri.scheme == "content") {
            val cols = arrayOf(OpenableColumns.DISPLAY_NAME)
            val resolved = runCatching {
                appContext.contentResolver.query(uri, cols, null, null, null)?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && cursor.moveToFirst()) cursor.getString(nameIdx) else null
                }
            }.getOrNull()
            if (!resolved.isNullOrBlank()) return resolved
        }
        return DocumentFile.fromSingleUri(appContext, uri)?.name
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "未知文件.kgg"
    }

    suspend fun executeBatch(
        queue: List<QueuedTrack>,
        config: DecryptConfig,
        onKeyResolved: ((trackTitle: String, origin: EkeyOrigin) -> Unit)? = null,
        onTranscoding: ((trackTitle: String, targetFormat: String) -> Unit)? = null,
        onStep: suspend (done: Int, total: Int, trackTitle: String, keyOrigin: EkeyOrigin?) -> Unit,
    ): BatchSummary {
        ensureAnyKeySourceReady(config)
        val startedAt = System.currentTimeMillis()
        val doneCounter = AtomicInteger(0)
        val progressMutex = Mutex()
        val maxLanes = Runtime.getRuntime().availableProcessors().coerceIn(MIN_WORKER_LANES, MAX_WORKER_LANES)
        val laneCount = minOf(queue.size.coerceAtLeast(1), maxLanes)
        val ioDispatcher = Dispatchers.IO.limitedParallelism(laneCount)
        val transcodeSemaphore = Semaphore(MAX_TRANSCODE_LANES)
        val dbHitCache = ConcurrentHashMap<String, EkeyRecord>()
        val keyProvider = buildKeyProvider(config, dbHitCache)
        val bufferPool = ConcurrentLinkedQueue<ByteArray>()

        val outcomes = supervisorScope {
            queue.map { track ->
                async(ioDispatcher) {
                    val ctx = currentCoroutineContext()
                    val ioBuffer = bufferPool.poll() ?: ByteArray(AudioStreamCipher.CHUNK_CAPACITY)
                    val outcome = try {
                        ctx.ensureActive()
                        processTrack(
                            track = track,
                            config = config,
                            keyProvider = keyProvider,
                            dbHitCache = dbHitCache,
                            transcodeSemaphore = transcodeSemaphore,
                            ioBuffer = ioBuffer,
                            onKeyResolved = { resolved ->
                                onKeyResolved?.invoke(track.title, resolved.origin)
                            },
                            onTranscoding = { targetFmt ->
                                onTranscoding?.invoke(track.title, targetFmt)
                            },
                            checkCancelled = { ctx.ensureActive() },
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (err: Exception) {
                        TrackOutcome(
                            sourceTitle = track.title,
                            succeeded = false,
                            failureReason = err.message ?: err::class.simpleName ?: "解密失败",
                            uri = track.uri,
                        )
                    } finally {
                        bufferPool.offer(ioBuffer)
                    }
                    progressMutex.withLock {
                        onStep(doneCounter.incrementAndGet(), queue.size, track.title, outcome.keyOrigin)
                    }
                    outcome
                }
            }.awaitAll()
        }

        return BatchSummary(
            items = outcomes,
            elapsedMs = System.currentTimeMillis() - startedAt,
        )
    }

    suspend fun fetchEkeysBatch(
        queue: List<QueuedTrack>,
        config: DecryptConfig,
        delayBetweenMs: Long = EKEY_BATCH_DELAY_MS,
        onStep: suspend (done: Int, total: Int, trackTitle: String) -> Unit,
    ): EkeyBatchSummary {
        ensureAnyKeySourceReady(config)
        val startedAt = System.currentTimeMillis()
        val dbHitCache = ConcurrentHashMap<String, EkeyRecord>()
        val keyProvider = buildKeyProvider(config, dbHitCache)

        val outcomes = withContext(Dispatchers.IO) {
            queue.mapIndexed { index, track ->
                currentCoroutineContext().ensureActive()
                val outcome = try {
                    extractTrackEkey(track, keyProvider, dbHitCache)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (err: Exception) {
                    EkeyOutcome(
                        uri = track.uri,
                        sourceTitle = track.title,
                        succeeded = false,
                        failureReason = err.message ?: err::class.simpleName ?: "获取 ekey 失败",
                    )
                }
                onStep(index + 1, queue.size, track.title)
                val needsThrottle = !outcome.succeeded || outcome.origin == EkeyOrigin.REMOTE_API
                if (index < queue.lastIndex && delayBetweenMs > 0L && needsThrottle) {
                    delay(delayBetweenMs)
                }
                outcome
            }
        }

        return EkeyBatchSummary(
            items = outcomes,
            elapsedMs = System.currentTimeMillis() - startedAt,
        )
    }

    private suspend fun ensureAnyKeySourceReady(config: DecryptConfig) {
        if (config.isKeySourceReady) return
        val hasStoredKeys = withContext(Dispatchers.IO) { ekeyStore.count() > 0 }
        require(hasStoredKeys) { "请先在设置中配置 MMKV 密钥库或在线密钥凭证" }
    }

    private fun buildKeyProvider(
        config: DecryptConfig,
        dbHitCache: ConcurrentHashMap<String, EkeyRecord>,
    ): TrackKeyProvider {
        val remoteCreds = config.remoteCredentials
        return TrackKeyProvider(
            databaseLookup = { digest ->
                val clean = digest.trim()
                val record = dbHitCache[clean] ?: ekeyStore.findByDigest(clean)?.also {
                    dbHitCache[clean] = it
                }
                record?.ekey?.takeIf { it.isNotBlank() }?.encodeToByteArray()
            },
            remoteLookup = if (remoteCreds.isComplete) {
                { digest, mediaId, tier ->
                    RemoteKeyClient.requestTrackKeyOrThrow(
                        trackDigest = digest,
                        mediaTrackId = mediaId,
                        audioTier = tier,
                        credentials = remoteCreds,
                    )
                }
            } else {
                null
            },
            openLocalStore = {
                if (config.hasLocalVault) {
                    loadMmkvStore(config)
                } else {
                    LocalKeyStore { null }
                }
            },
        )
    }

    private fun extractTrackEkey(
        track: QueuedTrack,
        keyProvider: TrackKeyProvider,
        dbHitCache: ConcurrentHashMap<String, EkeyRecord>,
    ): EkeyOutcome {
        val stream = appContext.contentResolver.openInputStream(track.uri)
            ?: throw IllegalStateException("无法打开输入文件: ${track.title}")
        val meta = stream.use { input ->
            TrackDecryptPipeline.probeMetadata(input)
        }
        val resolved = keyProvider.resolveRawEkey(
            trackDigest = meta.trackDigest,
            mediaTrackId = meta.mediaTrackId,
            audioTier = meta.audioTier,
        )
        persistResolvedEkey(
            trackTitle = track.title,
            trackDigest = meta.trackDigest,
            mediaTrackId = meta.mediaTrackId,
            audioTier = meta.audioTier,
            resolved = resolved,
            dbHitCache = dbHitCache,
        )
        return EkeyOutcome(
            uri = track.uri,
            sourceTitle = track.title,
            succeeded = true,
            ekey = resolved.ekeyText,
            origin = resolved.origin,
            trackDigest = meta.trackDigest,
            mediaTrackId = meta.mediaTrackId,
            audioTier = meta.audioTier.takeIf { it.isNotBlank() },
        )
    }

    private fun persistResolvedEkey(
        trackTitle: String,
        trackDigest: String,
        mediaTrackId: Long,
        audioTier: String,
        resolved: ResolvedEkey,
        dbHitCache: ConcurrentHashMap<String, EkeyRecord>,
    ) {
        val cleanDigest = trackDigest.trim()
        val cleanEkey = resolved.ekeyText
        if (cleanDigest.isEmpty() || cleanEkey.isEmpty()) return

        runCatching {
            if (resolved.origin == EkeyOrigin.LOCAL_DATABASE) {
                val existing = dbHitCache[cleanDigest] ?: ekeyStore.findByDigest(cleanDigest) ?: return
                val needsBackfill = (existing.fileName.isBlank() && trackTitle.isNotBlank()) ||
                    (existing.audioTier.isBlank() && audioTier.isNotBlank()) ||
                    (existing.mediaTrackId == 0L && mediaTrackId != 0L)
                if (!needsBackfill) return
            }
            val saved = EkeyRecord(
                trackDigest = cleanDigest,
                ekey = cleanEkey,
                fileName = trackTitle,
                mediaTrackId = mediaTrackId,
                audioTier = audioTier,
                origin = resolved.origin,
                updatedAt = System.currentTimeMillis(),
            )
            ekeyStore.upsert(saved)
            dbHitCache[cleanDigest] = saved
        }.onFailure { err ->
            runCatching { Log.w(LOG_TAG, "Failed to save ekey to local database", err) }
        }
    }

    private suspend fun processTrack(
        track: QueuedTrack,
        config: DecryptConfig,
        keyProvider: TrackKeyProvider,
        dbHitCache: ConcurrentHashMap<String, EkeyRecord>,
        transcodeSemaphore: Semaphore,
        ioBuffer: ByteArray,
        onKeyResolved: (ResolvedEkey) -> Unit,
        onTranscoding: (targetFormat: String) -> Unit,
        checkCancelled: () -> Unit,
    ): TrackOutcome {
        val stem = OutputNameSanitizer.stripLastExtension(track.title)
        var targetUri: Uri? = null
        var targetName: String? = null
        var tempOggFile: File? = null

        try {
            val stream = appContext.contentResolver.openInputStream(track.uri)
                ?: throw IllegalStateException("无法打开输入文件: ${track.title}")

            val summary = stream.use { input ->
                TrackDecryptPipeline.processStream(
                    sourceStream = input,
                    keyProvider = keyProvider,
                    createSink = { audioFmt ->
                        if (audioFmt.equals("ogg", ignoreCase = true) && config.oggOutputMode != OggOutputMode.KEEP_OGG) {
                            val stagingFile = File.createTempFile("kgg_ogg_", ".ogg", appContext.cacheDir)
                            tempOggFile = stagingFile
                            BufferedOutputStream(FileOutputStream(stagingFile))
                        } else {
                            val (uri, name) = allocateOutputFile(stem, audioFmt)
                            targetUri = uri
                            targetName = name
                            appContext.contentResolver.openOutputStream(uri, "w")
                                ?: throw IllegalStateException("无法打开输出文件: $name")
                        }
                    },
                    onKeyResolved = onKeyResolved,
                    ioBuffer = ioBuffer,
                    checkCancelled = checkCancelled,
                )
            }

            var finalFormat = summary.audioFormat
            var transcodedFrom: String? = null
            var transcodedBitrateKbps: Int? = null

            val stagingOgg = tempOggFile
            if (stagingOgg != null && config.oggOutputMode != OggOutputMode.KEEP_OGG) {
                val targetExt = config.oggOutputMode.outputExtension
                val transcodeResult = transcodeSemaphore.withPermit {
                    checkCancelled()
                    onTranscoding(targetExt)
                    val (uri, name) = allocateOutputFile(stem, targetExt)
                    targetUri = uri
                    targetName = name
                    val outStream = appContext.contentResolver.openOutputStream(uri, "w")
                        ?: throw IllegalStateException("无法打开输出文件: $name")
                    outStream.use { sink ->
                        OggAudioTranscoder.transcode(
                            sourceOggFile = stagingOgg,
                            targetMode = config.oggOutputMode,
                            mp3BitrateKbps = config.normalizedOggMp3BitrateKbps,
                            sourceAudioTier = summary.metadata.audioTier,
                            cacheDir = appContext.cacheDir,
                            outputStream = sink,
                            checkCancelled = checkCancelled,
                        )
                    }
                }
                finalFormat = targetExt
                transcodedFrom = summary.audioFormat
                transcodedBitrateKbps = transcodeResult.mp3BitrateKbps
            }

            val publishedUri = targetUri
            if (publishedUri != null) {
                val publishValues = ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }
                appContext.contentResolver.update(publishedUri, publishValues, null, null)
                targetName = queryMediaDisplayName(publishedUri) ?: targetName
            }

            summary.resolvedEkey?.let { resolved ->
                persistResolvedEkey(
                    trackTitle = track.title,
                    trackDigest = summary.metadata.trackDigest,
                    mediaTrackId = summary.metadata.mediaTrackId,
                    audioTier = summary.metadata.audioTier,
                    resolved = resolved,
                    dbHitCache = dbHitCache,
                )
            }

            return TrackOutcome(
                sourceTitle = track.title,
                succeeded = true,
                savedName = targetName,
                audioFormat = finalFormat,
                sourceAudioFormat = transcodedFrom,
                transcodedBitrateKbps = transcodedBitrateKbps,
                keyOrigin = summary.resolvedEkey?.origin,
                uri = track.uri,
            )
        } catch (err: Throwable) {
            targetUri?.let { uri ->
                runCatching { appContext.contentResolver.delete(uri, null, null) }
            }
            throw err
        } finally {
            tempOggFile?.let { file ->
                runCatching { file.delete() }
            }
        }
    }

    private fun loadMmkvStore(config: DecryptConfig): LocalKeyStore {
        val snapshot = if (config.useRootVault) {
            suExtractor.extractSnapshot()
        } else {
            val uriStr = requireNotNull(config.vaultUri) { "请先选择 MMKV 密钥库文件" }
            val uri = Uri.parse(uriStr)
            val stream = appContext.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("无法打开所选 MMKV 文件，请重新选择")
            stream.use { it.readBytes() }
        }
        return openMmkvKeyStore(snapshot)
    }

    private fun allocateOutputFile(
        stem: String,
        ext: String,
    ): Pair<Uri, String> {
        val cleanExt = OutputNameSanitizer.cleanExtension(ext)
        val fileName = OutputNameSanitizer.formatOutputName(stem, cleanExt)
        val mime = when (cleanExt) {
            "flac" -> "audio/flac"
            "ogg" -> "audio/ogg"
            else -> "audio/mpeg"
        }

        val meta = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Audio.Media.MIME_TYPE, mime)
            put(MediaStore.Audio.Media.RELATIVE_PATH, TARGET_FOLDER)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = appContext.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, meta)
            ?: throw IllegalStateException("无法在媒体库创建输出文件: $fileName")
        return uri to fileName
    }

    private fun queryMediaDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()
}
