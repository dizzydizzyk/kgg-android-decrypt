package com.dizzydizzyk.kggdecrypt.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dizzydizzyk.kggdecrypt.core.EkeyOrigin
import com.dizzydizzyk.kggdecrypt.core.EkeyRecord
import com.dizzydizzyk.kggdecrypt.core.RemoteKeyClient
import com.dizzydizzyk.kggdecrypt.service.AppConfigStore
import com.dizzydizzyk.kggdecrypt.service.BatchDecryptEngine
import com.dizzydizzyk.kggdecrypt.service.BatchSummary
import com.dizzydizzyk.kggdecrypt.service.DecryptConfig
import com.dizzydizzyk.kggdecrypt.service.DirectoryScanner
import com.dizzydizzyk.kggdecrypt.service.EkeyBatchSummary
import com.dizzydizzyk.kggdecrypt.service.EkeyDatabase
import com.dizzydizzyk.kggdecrypt.service.EkeyExportFormatter
import com.dizzydizzyk.kggdecrypt.service.EkeyOutcome
import com.dizzydizzyk.kggdecrypt.service.QueuedTrack
import com.dizzydizzyk.kggdecrypt.service.ScannedTrack
import com.dizzydizzyk.kggdecrypt.service.TrackOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BatchProgress(
    val done: Int = 0,
    val total: Int = 0,
    val activeTrack: String = "",
    val activeKeyOrigin: EkeyOrigin? = null,
    val activeStage: String? = null,
)

data class WorkspaceState(
    val config: DecryptConfig = DecryptConfig(),
    val queue: List<QueuedTrack> = emptyList(),
    val running: Boolean = false,
    val progress: BatchProgress = BatchProgress(),
    val summary: BatchSummary? = null,
    val bannerError: String? = null,
)

enum class ScanOperation {
    IDLE,
    SCANNING,
    FETCHING_EKEY,
    CONVERTING,
}

data class DirectoryScanState(
    val treeUri: Uri? = null,
    val treeLabel: String? = null,
    val hasScanned: Boolean = false,
    val tracks: List<ScannedTrack> = emptyList(),
    val selectedUris: Set<Uri> = emptySet(),
    val operation: ScanOperation = ScanOperation.IDLE,
    val scanFoundCount: Int = 0,
    val scanCurrentName: String = "",
    val progress: BatchProgress = BatchProgress(),
    val ekeyResults: Map<Uri, EkeyOutcome> = emptyMap(),
    val convertResults: Map<Uri, TrackOutcome> = emptyMap(),
    val lastEkeySummary: EkeyBatchSummary? = null,
    val lastConvertSummary: BatchSummary? = null,
    val bannerError: String? = null,
) {
    val isBusy: Boolean get() = operation != ScanOperation.IDLE
}

data class EkeyDatabaseState(
    val totalCount: Int = 0,
    val query: String = "",
    val entries: List<EkeyRecord> = emptyList(),
    val busy: Boolean = false,
    val statusMessage: String? = null,
    val bannerError: String? = null,
)

class DecryptWorkspaceViewModel(application: Application) : AndroidViewModel(application) {
    private val configStore = AppConfigStore(application)
    private val ekeyDatabase = EkeyDatabase(application)
    private val engine = BatchDecryptEngine(application, ekeyDatabase)
    private val scanner = DirectoryScanner(application)

    private val _state = MutableStateFlow(WorkspaceState(config = configStore.read()))
    val state: StateFlow<WorkspaceState> = _state.asStateFlow()

    private val _scanState = MutableStateFlow(
        configStore.readScanTree().let { (uriStr, label) ->
            DirectoryScanState(
                treeUri = uriStr?.let { runCatching { Uri.parse(it) }.getOrNull() },
                treeLabel = label,
            )
        },
    )
    val scanState: StateFlow<DirectoryScanState> = _scanState.asStateFlow()

    private val _dbState = MutableStateFlow(EkeyDatabaseState())
    val dbState: StateFlow<EkeyDatabaseState> = _dbState.asStateFlow()

    private val _decryptTabRequests = MutableStateFlow(0)
    val decryptTabRequests: StateFlow<Int> = _decryptTabRequests.asStateFlow()

    private var activeJob: Job? = null
    private var activeScanJob: Job? = null
    private var dbRefreshJob: Job? = null

    init {
        refreshDatabase()
    }

    override fun onCleared() {
        super.onCleared()
        ekeyDatabase.close()
    }

    fun requestDecryptTab() {
        _decryptTabRequests.update { it + 1 }
    }

    fun enqueueTracks(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val existingUris = _state.value.queue.map { it.uri }.toSet()
            val added = withContext(Dispatchers.IO) {
                uris.distinct()
                    .filter { it !in existingUris }
                    .map { uri -> QueuedTrack(uri = uri, title = engine.queryTrackTitle(uri)) }
            }
            if (added.isNotEmpty()) {
                _state.update { cur ->
                    cur.copy(queue = cur.queue + added, bannerError = null)
                }
            }
        }
    }

    fun dequeueTrack(uri: Uri) {
        _state.update { cur ->
            cur.copy(queue = cur.queue.filterNot { it.uri == uri })
        }
    }

    fun clearQueue() {
        _state.update { cur ->
            cur.copy(queue = emptyList(), summary = null, bannerError = null)
        }
    }

    fun dismissSummary() {
        _state.update { cur ->
            cur.copy(summary = null, bannerError = null)
        }
    }

    fun editConfig(mutate: (DecryptConfig) -> DecryptConfig) {
        val current = _state.value.config
        val updated = mutate(current)
        if (updated.remoteCredentials != current.remoteCredentials) {
            RemoteKeyClient.invalidateCache()
        }
        configStore.write(updated)
        _state.update { it.copy(config = updated) }
    }

    fun attachVaultFile(uri: Uri) {
        val app = getApplication<Application>()
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        viewModelScope.launch {
            val label = withContext(Dispatchers.IO) { engine.queryTrackTitle(uri) }
            editConfig {
                it.copy(
                    useRootVault = false,
                    vaultUri = uri.toString(),
                    vaultLabel = label,
                )
            }
        }
    }

    fun detachVaultFile() {
        editConfig { it.copy(vaultUri = null, vaultLabel = null) }
    }

    fun runBatch() {
        val cur = _state.value
        if (cur.running) return
        if (cur.queue.isEmpty()) {
            _state.update { it.copy(bannerError = "请先选择需要解密的 KGG 文件") }
            return
        }
        if (!cur.config.isKeySourceReady && _dbState.value.totalCount == 0) {
            _state.update { it.copy(bannerError = "请先在「设置」中配置 MMKV 密钥库或在线密钥凭证") }
            return
        }

        val batchTracks = cur.queue
        val batchConfig = cur.config
        activeJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    running = true,
                    progress = BatchProgress(0, batchTracks.size, ""),
                    summary = null,
                    bannerError = null,
                )
            }
            try {
                val result = engine.executeBatch(
                    queue = batchTracks,
                    config = batchConfig,
                    onKeyResolved = { title, origin ->
                        _state.update { curState ->
                            curState.copy(
                                progress = curState.progress.copy(
                                    activeTrack = title,
                                    activeKeyOrigin = origin,
                                    activeStage = null,
                                ),
                            )
                        }
                    },
                    onTranscoding = { title, targetFmt ->
                        _state.update { curState ->
                            curState.copy(
                                progress = curState.progress.copy(
                                    activeTrack = title,
                                    activeStage = "正在转码 OGG → ${targetFmt.uppercase()}…",
                                ),
                            )
                        }
                    },
                    onStep = { done, total, title, origin ->
                        _state.update { curState ->
                            val nextDone = maxOf(curState.progress.done, done)
                            curState.copy(
                                progress = BatchProgress(
                                    done = nextDone,
                                    total = total,
                                    activeTrack = title,
                                    activeKeyOrigin = origin ?: curState.progress.activeKeyOrigin,
                                    activeStage = null,
                                ),
                            )
                        }
                    },
                )
                _state.update {
                    it.copy(running = false, summary = result, bannerError = null)
                }
            } catch (_: CancellationException) {
                _state.update {
                    it.copy(running = false, bannerError = "已取消解密任务")
                }
            } catch (err: Exception) {
                _state.update {
                    it.copy(running = false, bannerError = err.message ?: "解密过程发生错误")
                }
            } finally {
                refreshDatabase()
            }
        }
    }

    fun abortBatch() {
        activeJob?.cancel()
    }

    fun scanDirectory(treeUri: Uri) {
        if (_scanState.value.isBusy) return
        val app = getApplication<Application>()
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        _scanState.update {
            it.copy(
                treeUri = treeUri,
                operation = ScanOperation.SCANNING,
                scanFoundCount = 0,
                scanCurrentName = "",
                ekeyResults = emptyMap(),
                convertResults = emptyMap(),
                lastEkeySummary = null,
                lastConvertSummary = null,
                bannerError = null,
            )
        }
        activeScanJob = viewModelScope.launch {
            val label = withContext(Dispatchers.IO) { scanner.queryTreeLabel(treeUri) }
            configStore.writeScanTree(treeUri.toString(), label)
            _scanState.update { it.copy(treeLabel = label) }
            try {
                val found = scanner.scanDirectory(
                    treeUri = treeUri,
                    onFound = { count, name ->
                        _scanState.update {
                            it.copy(scanFoundCount = count, scanCurrentName = name)
                        }
                    },
                )
                _scanState.update {
                    it.copy(
                        hasScanned = true,
                        tracks = found,
                        selectedUris = found.map { track -> track.uri }.toSet(),
                        operation = ScanOperation.IDLE,
                        scanFoundCount = found.size,
                        scanCurrentName = "",
                        bannerError = null,
                    )
                }
            } catch (_: CancellationException) {
                _scanState.update {
                    it.copy(operation = ScanOperation.IDLE, bannerError = "已取消目录扫描")
                }
            } catch (err: Exception) {
                _scanState.update {
                    it.copy(
                        operation = ScanOperation.IDLE,
                        bannerError = err.message ?: "扫描目录失败，请重新选择目录",
                    )
                }
            }
        }
    }

    fun rescanDirectory() {
        val uri = _scanState.value.treeUri ?: return
        scanDirectory(uri)
    }

    fun toggleScannedSelection(uri: Uri) {
        _scanState.update { cur ->
            val next = if (uri in cur.selectedUris) cur.selectedUris - uri else cur.selectedUris + uri
            cur.copy(selectedUris = next)
        }
    }

    fun selectAllScanned() {
        _scanState.update { cur ->
            cur.copy(selectedUris = cur.tracks.map { it.uri }.toSet())
        }
    }

    fun clearScannedSelection() {
        _scanState.update { cur ->
            cur.copy(selectedUris = emptySet())
        }
    }

    fun fetchEkeysForScanned(singleUri: Uri? = null) {
        val curScan = _scanState.value
        val curConfig = _state.value.config
        if (curScan.isBusy) return
        if (!curConfig.isKeySourceReady && _dbState.value.totalCount == 0) {
            _scanState.update { it.copy(bannerError = "请先在「设置」中配置 MMKV 密钥库或在线密钥凭证") }
            return
        }
        val targets = resolveScanTargets(curScan, singleUri)
        if (targets.isEmpty()) {
            _scanState.update { it.copy(bannerError = "请先勾选至少一个 KGG 文件") }
            return
        }

        val queue = targets.map { it.toQueuedTrack() }
        activeScanJob = viewModelScope.launch {
            _scanState.update {
                it.copy(
                    operation = ScanOperation.FETCHING_EKEY,
                    progress = BatchProgress(0, queue.size, ""),
                    lastEkeySummary = if (singleUri == null) null else it.lastEkeySummary,
                    bannerError = null,
                )
            }
            try {
                val summary = engine.fetchEkeysBatch(
                    queue = queue,
                    config = curConfig,
                    onStep = { done, total, title ->
                        _scanState.update {
                            it.copy(progress = BatchProgress(done, total, title))
                        }
                    },
                )
                val merged = _scanState.value.ekeyResults + summary.items.associateBy { it.uri }
                _scanState.update {
                    it.copy(
                        operation = ScanOperation.IDLE,
                        ekeyResults = merged,
                        lastEkeySummary = summary,
                        bannerError = null,
                    )
                }
            } catch (_: CancellationException) {
                _scanState.update {
                    it.copy(operation = ScanOperation.IDLE, bannerError = "已取消获取 ekey")
                }
            } catch (err: Exception) {
                _scanState.update {
                    it.copy(
                        operation = ScanOperation.IDLE,
                        bannerError = err.message ?: "获取 ekey 发生错误",
                    )
                }
            } finally {
                refreshDatabase()
            }
        }
    }

    fun convertScanned(singleUri: Uri? = null) {
        val curScan = _scanState.value
        val curConfig = _state.value.config
        if (curScan.isBusy) return
        if (!curConfig.isKeySourceReady && _dbState.value.totalCount == 0) {
            _scanState.update { it.copy(bannerError = "请先在「设置」中配置 MMKV 密钥库或在线密钥凭证") }
            return
        }
        val targets = resolveScanTargets(curScan, singleUri)
        if (targets.isEmpty()) {
            _scanState.update { it.copy(bannerError = "请先勾选至少一个 KGG 文件") }
            return
        }

        val queue = targets.map { it.toQueuedTrack() }
        activeScanJob = viewModelScope.launch {
            _scanState.update {
                it.copy(
                    operation = ScanOperation.CONVERTING,
                    progress = BatchProgress(0, queue.size, ""),
                    lastConvertSummary = if (singleUri == null) null else it.lastConvertSummary,
                    bannerError = null,
                )
            }
            try {
                val summary = engine.executeBatch(
                    queue = queue,
                    config = curConfig,
                    onKeyResolved = { title, origin ->
                        _scanState.update { curState ->
                            curState.copy(
                                progress = curState.progress.copy(
                                    activeTrack = title,
                                    activeKeyOrigin = origin,
                                    activeStage = null,
                                ),
                            )
                        }
                    },
                    onTranscoding = { title, targetFmt ->
                        _scanState.update { curState ->
                            curState.copy(
                                progress = curState.progress.copy(
                                    activeTrack = title,
                                    activeStage = "正在转码 OGG → ${targetFmt.uppercase()}…",
                                ),
                            )
                        }
                    },
                    onStep = { done, total, title, origin ->
                        _scanState.update { curState ->
                            val nextDone = maxOf(curState.progress.done, done)
                            curState.copy(
                                progress = BatchProgress(
                                    done = nextDone,
                                    total = total,
                                    activeTrack = title,
                                    activeKeyOrigin = origin ?: curState.progress.activeKeyOrigin,
                                    activeStage = null,
                                ),
                            )
                        }
                    },
                )
                val indexed = summary.items.mapNotNull { outcome ->
                    outcome.uri?.let { uri -> uri to outcome }
                }.toMap()
                _scanState.update {
                    it.copy(
                        operation = ScanOperation.IDLE,
                        convertResults = it.convertResults + indexed,
                        lastConvertSummary = summary,
                        bannerError = null,
                    )
                }
            } catch (_: CancellationException) {
                _scanState.update {
                    it.copy(operation = ScanOperation.IDLE, bannerError = "已取消转换任务")
                }
            } catch (err: Exception) {
                _scanState.update {
                    it.copy(
                        operation = ScanOperation.IDLE,
                        bannerError = err.message ?: "转换过程发生错误",
                    )
                }
            } finally {
                refreshDatabase()
            }
        }
    }

    fun abortScanOperation() {
        activeScanJob?.cancel()
    }

    fun updateDatabaseQuery(query: String) {
        _dbState.update { it.copy(query = query, statusMessage = null, bannerError = null) }
        refreshDatabase(queryOverride = query)
    }

    fun refreshDatabase(queryOverride: String? = null) {
        val targetQuery = queryOverride ?: _dbState.value.query
        dbRefreshJob?.cancel()
        dbRefreshJob = viewModelScope.launch {
            val (total, list) = withContext(Dispatchers.IO) {
                ekeyDatabase.count() to ekeyDatabase.listAll(targetQuery)
            }
            _dbState.update { cur ->
                if (cur.query == targetQuery) {
                    cur.copy(totalCount = total, entries = list)
                } else {
                    cur.copy(totalCount = total)
                }
            }
        }
    }

    fun deleteDatabaseEntry(trackDigest: String) {
        if (_dbState.value.busy) return
        viewModelScope.launch {
            val currentQuery = _dbState.value.query
            val (deleted, total, list) = withContext(Dispatchers.IO) {
                val removed = ekeyDatabase.deleteByDigest(trackDigest)
                Triple(removed, ekeyDatabase.count(), ekeyDatabase.listAll(currentQuery))
            }
            _dbState.update {
                it.copy(
                    totalCount = total,
                    entries = list,
                    statusMessage = if (deleted) "已删除 1 条记录" else null,
                    bannerError = null,
                )
            }
        }
    }

    fun clearDatabase() {
        if (_dbState.value.busy) return
        viewModelScope.launch {
            _dbState.update { it.copy(busy = true, statusMessage = null, bannerError = null) }
            try {
                val removedCount = withContext(Dispatchers.IO) {
                    ekeyDatabase.clearAll()
                }
                _dbState.update {
                    it.copy(
                        totalCount = 0,
                        entries = emptyList(),
                        busy = false,
                        statusMessage = if (removedCount > 0) "已清空 $removedCount 条 ekey 记录" else "数据库已为空",
                        bannerError = null,
                    )
                }
            } catch (err: Exception) {
                _dbState.update {
                    it.copy(
                        busy = false,
                        bannerError = err.message ?: "清空数据库失败",
                    )
                }
            }
        }
    }

    fun exportDatabaseJson(targetUri: Uri) {
        if (_dbState.value.busy) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            _dbState.update { it.copy(busy = true, statusMessage = null, bannerError = null) }
            try {
                val exportedCount = withContext(Dispatchers.IO) {
                    val allRecords = ekeyDatabase.listAll()
                    val json = EkeyExportFormatter.toJsonFromRecords(allRecords)
                    val out = app.contentResolver.openOutputStream(targetUri, "wt")
                        ?: throw IllegalStateException("无法打开目标文件进行写入")
                    out.bufferedWriter(Charsets.UTF_8).use { writer ->
                        writer.write(json)
                    }
                    allRecords.size
                }
                _dbState.update {
                    it.copy(
                        busy = false,
                        statusMessage = "已导出 $exportedCount 条记录为 JSON",
                        bannerError = null,
                    )
                }
            } catch (err: Exception) {
                _dbState.update {
                    it.copy(
                        busy = false,
                        bannerError = err.message ?: "导出 JSON 失败",
                    )
                }
            }
        }
    }

    fun exportDatabaseFile(targetUri: Uri) {
        if (_dbState.value.busy) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            _dbState.update { it.copy(busy = true, statusMessage = null, bannerError = null) }
            try {
                val exportedCount = withContext(Dispatchers.IO) {
                    val out = app.contentResolver.openOutputStream(targetUri, "wt")
                        ?: throw IllegalStateException("无法打开目标文件进行写入")
                    out.use { stream ->
                        ekeyDatabase.exportSnapshotTo(stream)
                    }
                }
                _dbState.update {
                    it.copy(
                        busy = false,
                        statusMessage = "已导出 SQLite 数据库（共 $exportedCount 条记录）",
                        bannerError = null,
                    )
                }
            } catch (err: Exception) {
                _dbState.update {
                    it.copy(
                        busy = false,
                        bannerError = err.message ?: "导出数据库文件失败",
                    )
                }
            }
        }
    }

    fun dismissDatabaseMessage() {
        _dbState.update { it.copy(statusMessage = null, bannerError = null) }
    }

    private fun resolveScanTargets(curScan: DirectoryScanState, singleUri: Uri?): List<ScannedTrack> =
        if (singleUri != null) {
            curScan.tracks.filter { it.uri == singleUri }
        } else {
            curScan.tracks.filter { it.uri in curScan.selectedUris }
        }
}
