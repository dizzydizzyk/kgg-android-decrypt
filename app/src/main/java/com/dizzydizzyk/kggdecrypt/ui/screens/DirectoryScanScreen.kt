package com.dizzydizzyk.kggdecrypt.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dizzydizzyk.kggdecrypt.service.DecryptConfig
import com.dizzydizzyk.kggdecrypt.service.EkeyExportFormatter
import com.dizzydizzyk.kggdecrypt.service.EkeyOutcome
import com.dizzydizzyk.kggdecrypt.service.ScannedTrack
import com.dizzydizzyk.kggdecrypt.service.TrackOutcome
import com.dizzydizzyk.kggdecrypt.ui.DirectoryScanState
import com.dizzydizzyk.kggdecrypt.ui.ScanOperation
import com.dizzydizzyk.kggdecrypt.ui.components.BannerTone
import com.dizzydizzyk.kggdecrypt.ui.components.BottomActionBar
import com.dizzydizzyk.kggdecrypt.ui.components.EmptyState
import com.dizzydizzyk.kggdecrypt.ui.components.GroupedCard
import com.dizzydizzyk.kggdecrypt.ui.components.IconBadge
import com.dizzydizzyk.kggdecrypt.ui.components.StatBlock
import com.dizzydizzyk.kggdecrypt.ui.components.StatusBanner
import com.dizzydizzyk.kggdecrypt.ui.components.StatusPill
import com.dizzydizzyk.kggdecrypt.ui.components.formatByteSize
import com.dizzydizzyk.kggdecrypt.ui.components.formatElapsed

@Composable
fun DirectoryScanScreen(
    config: DecryptConfig,
    scanState: DirectoryScanState,
    savedEkeyCount: Int = 0,
    onChooseDirectory: () -> Unit,
    onRescanDirectory: () -> Unit,
    onToggleSelect: (Uri) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onFetchEkeys: () -> Unit,
    onFetchSingleEkey: (Uri) -> Unit,
    onConvertSelected: () -> Unit,
    onConvertSingle: (Uri) -> Unit,
    onAbortOperation: () -> Unit,
    onNavigateToPreferences: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val keyReady = config.isKeySourceReady || savedEkeyCount > 0
    val selectedCount = scanState.selectedUris.size
    val allSelected = scanState.tracks.isNotEmpty() && selectedCount == scanState.tracks.size
    val successfulEkeys = scanState.tracks.mapNotNull { track ->
        val outcome = scanState.ekeyResults[track.uri]
        if (outcome != null && outcome.succeeded && !outcome.ekey.isNullOrBlank()) {
            EkeyExportFormatter.Entry(
                file = if (track.relativePath.isBlank()) track.title else "${track.relativePath}/${track.title}",
                hash = outcome.trackDigest.orEmpty(),
                ekey = outcome.ekey,
                quality = outcome.audioTier,
            )
        } else {
            null
        }
    }
    val convertedCount = scanState.convertResults.values.count { it.succeeded }

    Column(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            if (!keyReady) {
                item(key = "key_missing_banner") {
                    StatusBanner(
                        tone = BannerTone.Warning,
                        icon = Icons.Rounded.WarningAmber,
                        text = "请先配置密钥来源",
                        actionLabel = "去设置",
                        onAction = onNavigateToPreferences,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
            }

            item(key = "directory_bar") {
                DirectoryCard(
                    treeLabel = scanState.treeLabel,
                    hasTree = scanState.treeUri != null,
                    busy = scanState.isBusy,
                    oggTranscodeBadge = config.oggTranscodeBadge,
                    trackCount = scanState.tracks.size,
                    selectedCount = selectedCount,
                    ekeyCount = successfulEkeys.size,
                    convertedCount = convertedCount,
                    onChooseDirectory = onChooseDirectory,
                    onRescanDirectory = onRescanDirectory,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
            }

            scanState.bannerError?.let { errorText ->
                item(key = "scan_error") {
                    StatusBanner(
                        tone = BannerTone.Error,
                        icon = Icons.Rounded.ErrorOutline,
                        text = errorText,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
            }

            if (scanState.lastEkeySummary != null || successfulEkeys.isNotEmpty()) {
                item(key = "ekey_summary") {
                    val summary = scanState.lastEkeySummary
                    val summaryText = if (summary != null) {
                        "ekey 成功 ${summary.okCount} / 失败 ${summary.errCount}"
                    } else {
                        "已获取 ${successfulEkeys.size} 条 ekey"
                    }
                    StatusBanner(
                        tone = BannerTone.Info,
                        icon = Icons.Rounded.Key,
                        text = summaryText,
                        actionLabel = if (successfulEkeys.isNotEmpty()) "复制全部" else null,
                        onAction = if (successfulEkeys.isNotEmpty()) {
                            {
                                val json = EkeyExportFormatter.toJson(successfulEkeys)
                                copyToClipboard(context, "KGG ekey 列表", json)
                                Toast.makeText(
                                    context,
                                    "已复制 ${successfulEkeys.size} 条 ekey (JSON)",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        } else {
                            null
                        },
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
            }

            scanState.lastConvertSummary?.let { summary ->
                item(key = "convert_summary") {
                    StatusBanner(
                        tone = BannerTone.Success,
                        icon = Icons.Rounded.CheckCircle,
                        text = "转换完成 · 成功 ${summary.okCount} / 失败 ${summary.errCount} · ${formatElapsed(summary.elapsedMs)}",
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
            }

            if (scanState.tracks.isNotEmpty()) {
                item(key = "selection_header") {
                    val toggleState = when {
                        allSelected -> ToggleableState.On
                        selectedCount == 0 -> ToggleableState.Off
                        else -> ToggleableState.Indeterminate
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TriStateCheckbox(
                            state = toggleState,
                            onClick = { if (allSelected) onClearSelection() else onSelectAll() },
                            enabled = !scanState.isBusy,
                        )
                        Text(
                            text = "已选 $selectedCount / ${scanState.tracks.size}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { if (allSelected) onClearSelection() else onSelectAll() },
                            enabled = !scanState.isBusy,
                        ) {
                            Text(if (allSelected) "取消全选" else "全选")
                        }
                    }
                }

                itemsIndexed(
                    items = scanState.tracks,
                    key = { _, track -> track.uri.toString() },
                ) { index, track ->
                    val selected = track.uri in scanState.selectedUris
                    val shape = when {
                        scanState.tracks.size == 1 -> RoundedCornerShape(20.dp)
                        index == 0 -> RoundedCornerShape(
                            topStart = 20.dp,
                            topEnd = 20.dp,
                            bottomStart = 4.dp,
                            bottomEnd = 4.dp,
                        )
                        index == scanState.tracks.lastIndex -> RoundedCornerShape(
                            topStart = 4.dp,
                            topEnd = 4.dp,
                            bottomStart = 20.dp,
                            bottomEnd = 20.dp,
                        )
                        else -> RoundedCornerShape(4.dp)
                    }
                    val containerColor = if (selected) {
                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = if (index < scanState.tracks.lastIndex) 2.dp else 12.dp),
                    ) {
                        Surface(
                            shape = shape,
                            color = containerColor,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            ScannedTrackRow(
                                track = track,
                                selected = selected,
                                busy = scanState.isBusy,
                                keyReady = keyReady,
                                ekeyOutcome = scanState.ekeyResults[track.uri],
                                convertOutcome = scanState.convertResults[track.uri],
                                onToggleSelect = { onToggleSelect(track.uri) },
                                onFetchEkey = { onFetchSingleEkey(track.uri) },
                                onConvert = { onConvertSingle(track.uri) },
                                onCopyEkey = { ekey ->
                                    copyToClipboard(context, track.title, ekey)
                                    Toast.makeText(context, "已复制 ekey", Toast.LENGTH_SHORT).show()
                                },
                            )
                        }
                    }
                }
            } else if (scanState.hasScanned && !scanState.isBusy) {
                item(key = "empty_scan") {
                    EmptyState(
                        icon = Icons.Rounded.FolderOpen,
                        title = "未发现 KGG 文件",
                        description = "所选目录及其子目录中没有 .kgg / .kgg.flac 文件",
                        modifier = Modifier.padding(bottom = 12.dp),
                    ) {
                        FilledTonalButton(onClick = onChooseDirectory) {
                            Text("重新选择")
                        }
                    }
                }
            } else if (scanState.treeUri == null && !scanState.hasScanned && !scanState.isBusy) {
                item(key = "initial_scan_empty") {
                    EmptyState(
                        icon = Icons.Rounded.TravelExplore,
                        title = "扫描整个目录",
                        description = "选择酷狗下载目录，批量获取 ekey 并转换",
                        modifier = Modifier.padding(bottom = 12.dp),
                    ) {
                        Button(onClick = onChooseDirectory) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("选择目录")
                        }
                    }
                }
            }
        }

        if (scanState.isBusy || scanState.tracks.isNotEmpty()) {
            BottomActionBar {
                if (scanState.isBusy) {
                    ScanProgressBlock(
                        scanState = scanState,
                        onAbortOperation = onAbortOperation,
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FilledTonalButton(
                            onClick = onFetchEkeys,
                            enabled = selectedCount > 0 && keyReady,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp),
                        ) {
                            Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("获取 ekey")
                        }
                        Button(
                            onClick = onConvertSelected,
                            enabled = selectedCount > 0 && keyReady,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp),
                        ) {
                            Icon(Icons.Rounded.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (selectedCount > 0) "转换 ($selectedCount)" else "转换")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DirectoryCard(
    treeLabel: String?,
    hasTree: Boolean,
    busy: Boolean,
    oggTranscodeBadge: String?,
    trackCount: Int,
    selectedCount: Int,
    ekeyCount: Int,
    convertedCount: Int,
    onChooseDirectory: () -> Unit,
    onRescanDirectory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GroupedCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconBadge(
                    icon = Icons.Rounded.FolderOpen,
                    size = 48.dp,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = treeLabel?.takeIf { it.isNotBlank() } ?: "未选择目录",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = oggTranscodeBadge ?: if (!hasTree) "选择包含 KGG 的目录" else null
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (hasTree) {
                    IconButton(
                        onClick = onRescanDirectory,
                        enabled = !busy,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "重新扫描",
                        )
                    }
                }
            }

            FilledTonalButton(
                onClick = onChooseDirectory,
                enabled = !busy,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (hasTree) "切换目录" else "选择目录")
            }

            if (trackCount > 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    StatBlock(value = trackCount.toString(), label = "文件", modifier = Modifier.weight(1f))
                    StatBlock(value = selectedCount.toString(), label = "已选", modifier = Modifier.weight(1f))
                    StatBlock(value = ekeyCount.toString(), label = "ekey", modifier = Modifier.weight(1f))
                    StatBlock(
                        value = convertedCount.toString(),
                        label = "已转换",
                        valueColor = if (convertedCount > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ScanProgressBlock(
    scanState: DirectoryScanState,
    onAbortOperation: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (scanState.operation == ScanOperation.SCANNING) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "正在扫描 · 已发现 ${scanState.scanFoundCount} 个",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onAbortOperation) {
                    Text("取消")
                }
            }
            LinearProgressIndicator(
                strokeCap = StrokeCap.Round,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
            )
            if (scanState.scanCurrentName.isNotBlank()) {
                Text(
                    text = scanState.scanCurrentName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            val label = if (scanState.operation == ScanOperation.FETCHING_EKEY) {
                "正在获取 ekey"
            } else {
                scanState.progress.activeStage ?: "正在转换"
            }
            val done = scanState.progress.done
            val total = scanState.progress.total
            val ratio = if (total > 0) done.toFloat() / total.toFloat() else 0f
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "$label · $done / $total",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onAbortOperation) {
                    Text("取消")
                }
            }
            LinearProgressIndicator(
                progress = { ratio },
                strokeCap = StrokeCap.Round,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
            )
            if (scanState.progress.activeTrack.isNotBlank()) {
                Text(
                    text = scanState.progress.activeTrack,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ScannedTrackRow(
    track: ScannedTrack,
    selected: Boolean,
    busy: Boolean,
    keyReady: Boolean,
    ekeyOutcome: EkeyOutcome?,
    convertOutcome: TrackOutcome?,
    onToggleSelect: () -> Unit,
    onFetchEkey: () -> Unit,
    onConvert: () -> Unit,
    onCopyEkey: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !busy, onClick = onToggleSelect)
                .padding(start = 4.dp, top = 6.dp, bottom = 6.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Checkbox(
                checked = selected,
                onCheckedChange = { if (!busy) onToggleSelect() },
                enabled = !busy,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val metaParts = buildList {
                    if (track.relativePath.isNotBlank()) add(track.relativePath)
                    if (track.sizeBytes >= 0) add(formatByteSize(track.sizeBytes))
                }
                if (metaParts.isNotEmpty()) {
                    Text(
                        text = metaParts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (convertOutcome != null) {
                    if (convertOutcome.succeeded) {
                        StatusPill(
                            text = listOfNotNull("已转换", convertOutcome.formatDisplayLabel).joinToString(" · "),
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    } else {
                        StatusPill(
                            text = "失败",
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            text = convertOutcome.failureReason ?: "未知错误",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (!busy) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilledTonalIconButton(
                        onClick = onFetchEkey,
                        enabled = keyReady,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ),
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = "获取 ekey",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    FilledTonalIconButton(
                        onClick = onConvert,
                        enabled = keyReady,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LockOpen,
                            contentDescription = "直接转换",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        if (ekeyOutcome != null) {
            if (ekeyOutcome.succeeded && !ekeyOutcome.ekey.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 52.dp, end = 10.dp, bottom = 6.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, top = 2.dp, bottom = 2.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = ekeyOutcome.ekey,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { onCopyEkey(ekeyOutcome.ekey) },
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "复制 ekey",
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            } else {
                Text(
                    text = "ekey 失败: ${ekeyOutcome.failureReason ?: "未知错误"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 52.dp, end = 10.dp, bottom = 6.dp),
                )
            }
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText(label, text))
}
