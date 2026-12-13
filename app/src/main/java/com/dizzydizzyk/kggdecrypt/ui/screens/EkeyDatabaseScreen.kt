package com.dizzydizzyk.kggdecrypt.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dizzydizzyk.kggdecrypt.core.EkeyRecord
import com.dizzydizzyk.kggdecrypt.service.EkeyExportFormatter
import com.dizzydizzyk.kggdecrypt.ui.EkeyDatabaseState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun EkeyDatabaseScreen(
    dbState: EkeyDatabaseState,
    onQueryChange: (String) -> Unit,
    onDeleteEntry: (String) -> Unit,
    onClearAll: () -> Unit,
    onExportJson: () -> Unit,
    onExportDb: () -> Unit,
    onDismissMessage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var showClearConfirm by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("清空 ekey 数据库") },
            text = {
                Text("确定要删除本地数据库中全部 ${dbState.totalCount} 条 ekey 记录吗？此操作不可撤销。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        onClearAll()
                    },
                ) {
                    Text("确认清空", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("取消")
                }
            },
        )
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "top_spacer") { Spacer(Modifier.height(2.dp)) }

        if (dbState.totalCount > 0) {
            item(key = "search_field") {
                OutlinedTextField(
                    value = dbState.query,
                    onValueChange = onQueryChange,
                    placeholder = { Text("搜索文件名、Hash 或音质") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (dbState.query.isNotEmpty()) {
                            IconButton(onClick = { onQueryChange("") }) {
                                Icon(Icons.Rounded.Close, contentDescription = "清空搜索")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        item(key = "toolbar_row") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val countLabel = if (dbState.query.isNotBlank()) {
                    "匹配 ${dbState.entries.size} / ${dbState.totalCount}"
                } else {
                    "共 ${dbState.totalCount} 条"
                }
                Text(
                    text = countLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = {
                            val json = EkeyExportFormatter.toJsonFromRecords(dbState.entries)
                            copyPlainText(context, "KGG ekey 数据库", json)
                            Toast.makeText(
                                context,
                                "已复制 ${dbState.entries.size} 条 ekey (JSON)",
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        enabled = dbState.entries.isNotEmpty() && !dbState.busy,
                    ) {
                        Text("复制")
                    }
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            enabled = dbState.totalCount > 0 && !dbState.busy,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "更多操作",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("导出 JSON") },
                                onClick = {
                                    menuExpanded = false
                                    onExportJson()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("导出 .db") },
                                onClick = {
                                    menuExpanded = false
                                    onExportDb()
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "清空数据库",
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    showClearConfirm = true
                                },
                            )
                        }
                    }
                }
            }
        }

        if (dbState.busy) {
            item(key = "db_progress") {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }

        dbState.statusMessage?.let { message ->
            item(key = "db_status") {
                DatabaseBanner(
                    text = message,
                    isError = false,
                    onDismiss = onDismissMessage,
                )
            }
        }

        dbState.bannerError?.let { errorText ->
            item(key = "db_error") {
                DatabaseBanner(
                    text = errorText,
                    isError = true,
                    onDismiss = onDismissMessage,
                )
            }
        }

        if (dbState.entries.isNotEmpty()) {
            itemsIndexed(
                items = dbState.entries,
                key = { _, record -> record.trackDigest },
            ) { index, record ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    EkeyRecordRow(
                        record = record,
                        busy = dbState.busy,
                        onCopyEkey = {
                            copyPlainText(context, record.fileName.ifBlank { record.trackDigest }, record.ekey)
                            Toast.makeText(context, "已复制 ekey", Toast.LENGTH_SHORT).show()
                        },
                        onDelete = { onDeleteEntry(record.trackDigest) },
                    )
                    if (index < dbState.entries.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                }
            }
        } else {
            item(key = "empty_db") {
                EmptyDatabaseState(
                    hasRecords = dbState.totalCount > 0,
                    query = dbState.query,
                )
            }
        }

        item(key = "bottom_spacer") { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun DatabaseBanner(
    text: String,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    val bg = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer
    val fg = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bg,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (isError) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = fg,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭提示",
                    tint = fg,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun EkeyRecordRow(
    record: EkeyRecord,
    busy: Boolean,
    onCopyEkey: () -> Unit,
    onDelete: () -> Unit,
) {
    var expanded by remember(record.trackDigest) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
            .padding(start = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = record.fileName.ifBlank { "未命名曲目" },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = if (expanded) 3 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val metaLine = listOfNotNull(
                    record.origin.displayName,
                    record.audioTier.takeIf { it.isNotBlank() }?.uppercase(),
                    formatTimestamp(record.updatedAt).takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                Text(
                    text = metaLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onCopyEkey,
                enabled = !busy,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = "复制 ekey",
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = onDelete,
                enabled = !busy,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "删除记录",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 8.dp, top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = "hash: ${record.trackDigest}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (record.mediaTrackId != 0L) {
                    Text(
                        text = "album_audio_id: ${record.mediaTrackId}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = record.ekey,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun EmptyDatabaseState(
    hasRecords: Boolean,
    query: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 40.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (hasRecords) Icons.Rounded.Search else Icons.Rounded.Storage,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(36.dp),
        )
        Text(
            text = if (hasRecords) "未找到匹配的记录" else "暂无已保存的 ekey",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = if (hasRecords) {
                "没有包含「$query」的记录"
            } else {
                "解密或扫描获取的 ekey 会自动保存在这里"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun formatTimestamp(epochMillis: Long): String = runCatching {
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(epochMillis))
}.getOrDefault("")

private fun copyPlainText(context: Context, label: String, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText(label, text))
}
