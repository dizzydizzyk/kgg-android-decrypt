package com.dizzydizzyk.kggdecrypt.ui.screens

import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dizzydizzyk.kggdecrypt.service.BatchDecryptEngine
import com.dizzydizzyk.kggdecrypt.service.BatchSummary
import com.dizzydizzyk.kggdecrypt.service.DecryptConfig
import com.dizzydizzyk.kggdecrypt.service.QueuedTrack
import com.dizzydizzyk.kggdecrypt.service.TrackOutcome
import com.dizzydizzyk.kggdecrypt.ui.WorkspaceState
import com.dizzydizzyk.kggdecrypt.ui.components.BannerTone
import com.dizzydizzyk.kggdecrypt.ui.components.BottomActionBar
import com.dizzydizzyk.kggdecrypt.ui.components.GroupDivider
import com.dizzydizzyk.kggdecrypt.ui.components.GroupedCard
import com.dizzydizzyk.kggdecrypt.ui.components.IconBadge
import com.dizzydizzyk.kggdecrypt.ui.components.SectionHeader
import com.dizzydizzyk.kggdecrypt.ui.components.StatBlock
import com.dizzydizzyk.kggdecrypt.ui.components.StatusBanner
import com.dizzydizzyk.kggdecrypt.ui.components.StatusPill
import com.dizzydizzyk.kggdecrypt.ui.components.formatElapsed

@Composable
fun WorkspaceScreen(
    state: WorkspaceState,
    savedEkeyCount: Int = 0,
    onAddTracks: () -> Unit,
    onRemoveTrack: (Uri) -> Unit,
    onClearTracks: () -> Unit,
    onDismissSummary: () -> Unit = {},
    onRunBatch: () -> Unit,
    onAbortBatch: () -> Unit,
    onNavigateToScan: () -> Unit = {},
    onNavigateToDatabase: () -> Unit = {},
    onNavigateToPreferences: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyReady = state.config.isKeySourceReady || savedEkeyCount > 0

    Column(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "hero") {
                OverviewHeroCard(
                    config = state.config,
                    savedEkeyCount = savedEkeyCount,
                    onConfigureClick = onNavigateToPreferences,
                )
            }

            state.bannerError?.let { errorText ->
                item(key = "banner_error") {
                    StatusBanner(
                        tone = BannerTone.Error,
                        icon = Icons.Rounded.ErrorOutline,
                        text = errorText,
                    )
                }
            }

            if (state.queue.isEmpty() && !state.running) {
                item(key = "empty_section_header") {
                    SectionHeader(title = "开始")
                }
                item(key = "empty_action_tiles") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ActionTile(
                            title = "选择文件",
                            description = "从设备选取 .kgg 文件",
                            icon = Icons.Rounded.Add,
                            badgeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            badgeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            onClick = onAddTracks,
                            modifier = Modifier.weight(1f),
                        )
                        ActionTile(
                            title = "扫描目录",
                            description = "批量查找并转换",
                            icon = Icons.Rounded.FolderOpen,
                            badgeContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            badgeContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            onClick = onNavigateToScan,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                item(key = "empty_format_hint") {
                    Text(
                        text = "支持 .kgg / .kgg.flac",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                    )
                }
            }

            state.summary?.let { batchSummary ->
                item(key = "summary_card") {
                    BatchResultCard(
                        summary = batchSummary,
                        onDismiss = onDismissSummary,
                    )
                }
                if (batchSummary.items.isNotEmpty()) {
                    item(key = "outcome_section_header") {
                        SectionHeader(title = "结果")
                    }
                    item(key = "outcome_list") {
                        GroupedCard {
                            batchSummary.items.forEachIndexed { index, outcome ->
                                OutcomeItemRow(outcome = outcome)
                                if (index < batchSummary.items.lastIndex) {
                                    GroupDivider()
                                }
                            }
                        }
                    }
                }
            }

            if (state.queue.isNotEmpty()) {
                item(key = "queue_header") {
                    SectionHeader(
                        title = "待解密 · ${state.queue.size}",
                        trailing = {
                            if (!state.running) {
                                TextButton(onClick = onAddTracks) {
                                    Text("添加")
                                }
                                TextButton(onClick = onClearTracks) {
                                    Text("清空")
                                }
                            }
                        },
                    )
                }
                item(key = "queue_list") {
                    GroupedCard {
                        state.queue.forEachIndexed { index, track ->
                            QueuedTrackRow(
                                track = track,
                                removable = !state.running,
                                onRemove = { onRemoveTrack(track.uri) },
                            )
                            if (index < state.queue.lastIndex) {
                                GroupDivider()
                            }
                        }
                    }
                }
            }
        }

        if (state.running || state.queue.isNotEmpty()) {
            BottomActionBar {
                if (state.running) {
                    BatchProgressBlock(
                        done = state.progress.done,
                        total = state.progress.total,
                        activeTrack = state.progress.activeTrack,
                        activeStage = state.progress.activeStage,
                    )
                    FilledTonalButton(
                        onClick = onAbortBatch,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("取消解密")
                    }
                } else {
                    if (!keyReady) {
                        Text(
                            text = "请先在设置中配置密钥来源",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Button(
                        onClick = onRunBatch,
                        enabled = state.queue.isNotEmpty() && keyReady,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp),
                    ) {
                        Icon(Icons.Rounded.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("开始解密 (${state.queue.size})")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OverviewHeroCard(
    config: DecryptConfig,
    savedEkeyCount: Int,
    onConfigureClick: () -> Unit,
) {
    val ready = config.isKeySourceReady || savedEkeyCount > 0
    val shape = RoundedCornerShape(24.dp)
    val gradient = Brush.linearGradient(
        colors = listOf(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.tertiaryContainer,
        ),
    )

    Surface(
        shape = shape,
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(gradient)
            .clickable(onClick = onConfigureClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "KGG 解密",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = "输出至 ${BatchDecryptEngine.TARGET_FOLDER.trimEnd('/')}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "前往设置",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(22.dp),
                )
            }

            if (!ready) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "未配置密钥来源，无法解密",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(onClick = onConfigureClick) {
                        Text("去设置")
                    }
                }
            } else {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (savedEkeyCount > 0) {
                        StatusPill(
                            text = "本地库 $savedEkeyCount",
                            icon = Icons.Rounded.Storage,
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    if (config.useRootVault) {
                        StatusPill(
                            text = "Root MMKV",
                            icon = Icons.Rounded.Key,
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    } else if (!config.vaultUri.isNullOrBlank()) {
                        StatusPill(
                            text = "MMKV",
                            icon = Icons.Rounded.Key,
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    if (config.hasRemoteCredentials) {
                        StatusPill(
                            text = "在线",
                            icon = Icons.Rounded.Cloud,
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    config.oggTranscodeBadge?.let { badge ->
                        StatusPill(
                            text = badge,
                            icon = Icons.Rounded.GraphicEq,
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionTile(
    title: String,
    description: String,
    icon: ImageVector,
    badgeContainerColor: Color,
    badgeContentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(20.dp)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconBadge(
                icon = icon,
                containerColor = badgeContainerColor,
                contentColor = badgeContentColor,
                size = 44.dp,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun BatchProgressBlock(
    done: Int,
    total: Int,
    activeTrack: String,
    activeStage: String? = null,
) {
    val targetRatio = if (total > 0) done.toFloat() / total.toFloat() else 0f
    val animatedRatio by animateFloatAsState(targetValue = targetRatio, label = "decryptProgress")

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = activeStage ?: "正在解密…",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "$done / $total",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        LinearProgressIndicator(
            progress = { animatedRatio },
            strokeCap = StrokeCap.Round,
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp),
        )
        if (activeTrack.isNotBlank()) {
            Text(
                text = activeTrack,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BatchResultCard(
    summary: BatchSummary,
    onDismiss: () -> Unit,
) {
    GroupedCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 10.dp, end = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "解密完成",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "隐藏结果",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                StatBlock(
                    value = summary.okCount.toString(),
                    label = "成功",
                    valueColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                StatBlock(
                    value = summary.errCount.toString(),
                    label = "失败",
                    valueColor = if (summary.errCount > 0) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.weight(1f),
                )
                StatBlock(
                    value = formatElapsed(summary.elapsedMs),
                    label = "耗时",
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun OutcomeItemRow(
    outcome: TrackOutcome,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconBadge(
            icon = if (outcome.succeeded) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
            containerColor = if (outcome.succeeded) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.errorContainer
            },
            contentColor = if (outcome.succeeded) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onErrorContainer
            },
            size = 36.dp,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = outcome.savedName ?: outcome.sourceTitle,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val detailText = if (outcome.succeeded) {
                listOfNotNull(outcome.formatDisplayLabel, outcome.keyOrigin?.displayName).joinToString(" · ")
            } else {
                outcome.failureReason.orEmpty()
            }
            if (detailText.isNotBlank()) {
                Text(
                    text = detailText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (outcome.succeeded) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun QueuedTrackRow(
    track: QueuedTrack,
    removable: Boolean,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconBadge(
            icon = Icons.Rounded.AudioFile,
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            size = 36.dp,
        )
        Text(
            text = track.title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (removable) {
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "移除文件",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
