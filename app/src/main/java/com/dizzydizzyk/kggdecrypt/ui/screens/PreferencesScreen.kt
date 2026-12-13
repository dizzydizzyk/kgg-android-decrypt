package com.dizzydizzyk.kggdecrypt.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dizzydizzyk.kggdecrypt.core.RemoteCredentials
import com.dizzydizzyk.kggdecrypt.core.SuVaultExtractor
import com.dizzydizzyk.kggdecrypt.service.BatchDecryptEngine
import com.dizzydizzyk.kggdecrypt.service.DecryptConfig
import com.dizzydizzyk.kggdecrypt.service.OggOutputMode
import com.dizzydizzyk.kggdecrypt.ui.components.BannerTone
import com.dizzydizzyk.kggdecrypt.ui.components.GroupedCard
import com.dizzydizzyk.kggdecrypt.ui.components.IconBadge
import com.dizzydizzyk.kggdecrypt.ui.components.SectionHeader
import com.dizzydizzyk.kggdecrypt.ui.components.StatusBanner
import com.dizzydizzyk.kggdecrypt.ui.components.StatusPill

private const val JSON_PLACEHOLDER = """{
  "token": "...",
  "userid": "...",
  "mid": "...",
  "dfid": "...",
  "uuid": "...",
  "appid": "1001",
  "clientver": "20161"
}"""

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreferencesScreen(
    config: DecryptConfig,
    editable: Boolean,
    onEditConfig: ((DecryptConfig) -> DecryptConfig) -> Unit,
    onChooseVault: () -> Unit,
    onDetachVault: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val versionName = remember(context) {
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().takeUnless { it.isNullOrBlank() } ?: "-"
    }

    var showWebLogin by remember { mutableStateOf(false) }
    var onlineModeTab by rememberSaveable { mutableIntStateOf(0) } // 0 = 网页登录, 1 = JSON
    var expandWebFields by rememberSaveable { mutableStateOf(false) }
    var partialCaptureHint by remember { mutableStateOf<String?>(null) }
    var jsonDraft by rememberSaveable {
        mutableStateOf(if (config.hasAnyRemoteField) config.remoteCredentials.toPrettyJson() else "")
    }
    var jsonError by remember { mutableStateOf<String?>(null) }
    var jsonSavedHint by remember { mutableStateOf(false) }

    LaunchedEffect(config.hasRemoteCredentials, config.hasAnyRemoteField) {
        if (config.hasRemoteCredentials || !config.hasAnyRemoteField) {
            partialCaptureHint = null
        }
    }

    // Sync JSON draft when switching to the JSON tab if credentials were updated elsewhere.
    LaunchedEffect(onlineModeTab) {
        if (onlineModeTab == 1 && config.hasAnyRemoteField) {
            jsonDraft = config.remoteCredentials.toPrettyJson()
            jsonError = null
            jsonSavedHint = false
        }
    }

    if (showWebLogin) {
        WebLoginDialog(
            onDismiss = { showWebLogin = false },
            onSessionCaptured = { session ->
                val missingFields = mutableListOf<String>()
                onEditConfig { current ->
                    val nextMid = session.mid ?: current.deviceMid
                    val nextDfid = session.dfid ?: current.deviceDfid
                    if (nextMid.isBlank()) missingFields.add("mid")
                    if (nextDfid.isBlank()) missingFields.add("dfid")
                    current.copy(
                        accountId = session.accountId,
                        authToken = session.authToken,
                        deviceMid = nextMid,
                        deviceDfid = nextDfid,
                        deviceUuid = current.deviceUuid.ifBlank { RemoteCredentials.generateDeviceUuid() },
                        appId = current.appId.ifBlank { RemoteCredentials.DEFAULT_APP_ID },
                        clientVersion = current.clientVersion.ifBlank { RemoteCredentials.DEFAULT_CLIENT_VERSION },
                    )
                }
                if (missingFields.isNotEmpty()) {
                    expandWebFields = true
                    partialCaptureHint = "缺少 ${missingFields.joinToString(" / ")}，请补充后使用"
                } else {
                    partialCaptureHint = null
                }
                showWebLogin = false
            },
        )
    }

    val clearRemoteCredentials = {
        onEditConfig {
            it.copy(
                authToken = "",
                accountId = "",
                deviceMid = "",
                deviceDfid = "",
                deviceUuid = "",
                appId = RemoteCredentials.DEFAULT_APP_ID,
                clientVersion = RemoteCredentials.DEFAULT_CLIENT_VERSION,
            )
        }
        jsonDraft = ""
        jsonError = null
        jsonSavedHint = false
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (!editable) {
            StatusBanner(
                tone = BannerTone.Info,
                icon = Icons.Rounded.Lock,
                text = "任务进行中，设置暂不可修改",
            )
        }

        KeySourceOverview(config = config)

        // 1. Local MMKV key vault
        PreferenceSection(
            title = "本地密钥",
            icon = Icons.Rounded.Key,
            description = "读取酷狗 mggkey_multi_process 密钥库",
        ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !config.useRootVault,
                    onClick = { onEditConfig { it.copy(useRootVault = false) } },
                    enabled = editable,
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                ) {
                    Text("手动导入")
                }
                SegmentedButton(
                    selected = config.useRootVault,
                    onClick = { onEditConfig { it.copy(useRootVault = true) } },
                    enabled = editable,
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                ) {
                    Text("Root 读取")
                }
            }

            if (config.useRootVault) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = SuVaultExtractor.DEFAULT_VAULT_PATH,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else {
                val hasVault = !config.vaultUri.isNullOrBlank()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    IconBadge(
                        icon = Icons.AutoMirrored.Rounded.InsertDriveFile,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        size = 36.dp,
                    )
                    Text(
                        text = if (hasVault) {
                            config.vaultLabel?.takeIf { it.isNotBlank() } ?: "已选择 MMKV 文件"
                        } else {
                            "未选择 mggkey_multi_process"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hasVault) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (hasVault) {
                        IconButton(
                            onClick = onDetachVault,
                            enabled = editable,
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "清除文件",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = onChooseVault,
                        enabled = editable,
                    ) {
                        Text("选择")
                    }
                }
            }
        }

        // 2. Online ekey credentials
        PreferenceSection(
            title = "在线凭证",
            icon = Icons.Rounded.Cloud,
            description = "可选，用于在线获取 ekey",
        ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = onlineModeTab == 0,
                    onClick = { onlineModeTab = 0 },
                    enabled = editable,
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                ) {
                    Text("网页登录")
                }
                SegmentedButton(
                    selected = onlineModeTab == 1,
                    onClick = { onlineModeTab = 1 },
                    enabled = editable,
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                ) {
                    Text("JSON")
                }
            }

            if (onlineModeTab == 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    IconBadge(
                        icon = Icons.Rounded.Person,
                        containerColor = if (config.hasRemoteCredentials) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        contentColor = if (config.hasRemoteCredentials) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        size = 40.dp,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = if (config.hasRemoteCredentials) "已登录" else "未配置",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (config.hasRemoteCredentials) {
                                config.accountId
                            } else {
                                "登录酷狗网页版获取凭证"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    StatusPill(
                        text = if (config.hasRemoteCredentials) "已配置" else "未配置",
                        containerColor = if (config.hasRemoteCredentials) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        contentColor = if (config.hasRemoteCredentials) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { showWebLogin = true },
                        enabled = editable,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("网页登录")
                    }
                    if (config.hasAnyRemoteField) {
                        OutlinedButton(
                            onClick = clearRemoteCredentials,
                            enabled = editable,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "清空凭证",
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("清空")
                        }
                    }
                }

                partialCaptureHint?.let { hint ->
                    StatusBanner(
                        tone = BannerTone.Warning,
                        icon = Icons.Rounded.WarningAmber,
                        text = hint,
                    )
                }

                TextButton(
                    onClick = { expandWebFields = !expandWebFields },
                    enabled = editable,
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(if (expandWebFields) "收起字段" else "查看 / 编辑字段")
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = if (expandWebFields) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }

                AnimatedVisibility(visible = expandWebFields) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = config.authToken,
                            onValueChange = { v -> onEditConfig { it.copy(authToken = v.trim()) } },
                            label = { Text("token (t)") },
                            singleLine = true,
                            enabled = editable,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = config.accountId,
                            onValueChange = { v -> onEditConfig { it.copy(accountId = v.trim()) } },
                            label = { Text("userid (KugooID)") },
                            singleLine = true,
                            enabled = editable,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = config.deviceMid,
                            onValueChange = { v -> onEditConfig { it.copy(deviceMid = v.trim()) } },
                            label = { Text("mid") },
                            singleLine = true,
                            enabled = editable,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = config.deviceDfid,
                            onValueChange = { v -> onEditConfig { it.copy(deviceDfid = v.trim()) } },
                            label = { Text("dfid") },
                            singleLine = true,
                            enabled = editable,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = config.deviceUuid,
                            onValueChange = { v -> onEditConfig { it.copy(deviceUuid = v.trim()) } },
                            label = { Text("uuid") },
                            singleLine = true,
                            enabled = editable,
                            trailingIcon = {
                                IconButton(
                                    onClick = {
                                        onEditConfig {
                                            it.copy(deviceUuid = RemoteCredentials.generateDeviceUuid())
                                        }
                                    },
                                    enabled = editable,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "随机生成 UUID",
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedTextField(
                                value = config.appId,
                                onValueChange = { v -> onEditConfig { it.copy(appId = v.trim()) } },
                                label = { Text("appid") },
                                singleLine = true,
                                enabled = editable,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = config.clientVersion,
                                onValueChange = { v -> onEditConfig { it.copy(clientVersion = v.trim()) } },
                                label = { Text("clientver") },
                                singleLine = true,
                                enabled = editable,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            } else {
                OutlinedTextField(
                    value = jsonDraft,
                    onValueChange = {
                        jsonDraft = it
                        jsonError = null
                        jsonSavedHint = false
                    },
                    placeholder = {
                        Text(
                            text = JSON_PLACEHOLDER,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    },
                    isError = jsonError != null,
                    enabled = editable,
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )

                jsonError?.let { err ->
                    StatusBanner(
                        tone = BannerTone.Error,
                        icon = Icons.Rounded.ErrorOutline,
                        text = err,
                    )
                }

                if (jsonSavedHint) {
                    StatusBanner(
                        tone = BannerTone.Success,
                        icon = Icons.Rounded.CheckCircle,
                        text = "已保存",
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            RemoteCredentials.parseJson(jsonDraft)
                                .onSuccess { parsed ->
                                    onEditConfig {
                                        it.copy(
                                            authToken = parsed.authToken,
                                            accountId = parsed.accountId,
                                            deviceMid = parsed.deviceMid,
                                            deviceDfid = parsed.deviceDfid,
                                            deviceUuid = parsed.deviceUuid,
                                            appId = parsed.appId,
                                            clientVersion = parsed.clientVersion,
                                        )
                                    }
                                    jsonDraft = parsed.toPrettyJson()
                                    jsonError = null
                                    jsonSavedHint = true
                                }
                                .onFailure {
                                    jsonError = it.message ?: "JSON 解析失败"
                                    jsonSavedHint = false
                                }
                        },
                        enabled = editable && jsonDraft.isNotBlank(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("保存")
                    }
                    if (jsonDraft.isNotBlank() || config.hasAnyRemoteField) {
                        OutlinedButton(
                            onClick = clearRemoteCredentials,
                            enabled = editable,
                        ) {
                            Text("清空")
                        }
                    }
                }
            }
        }

        // 3. Output format & directory
        PreferenceSection(
            title = "输出格式",
            icon = Icons.Rounded.GraphicEq,
            description = "OGG 音源的输出方式",
        ) {
            val modes = OggOutputMode.entries
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                modes.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = config.oggOutputMode == mode,
                        onClick = { onEditConfig { it.copy(oggOutputMode = mode) } },
                        enabled = editable,
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                    ) {
                        Text(mode.shortLabel)
                    }
                }
            }

            AnimatedVisibility(visible = config.oggOutputMode == OggOutputMode.MP3) {
                val bitrates = OggOutputMode.SUPPORTED_MP3_BITRATES
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    bitrates.forEachIndexed { index, bitrate ->
                        SegmentedButton(
                            selected = config.normalizedOggMp3BitrateKbps == bitrate,
                            onClick = { onEditConfig { it.copy(oggMp3BitrateKbps = bitrate) } },
                            enabled = editable,
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = bitrates.size),
                        ) {
                            Text(OggOutputMode.formatMp3BitrateLabel(bitrate))
                        }
                    }
                }
            }

            val caption = when (config.oggOutputMode) {
                OggOutputMode.KEEP_OGG -> "保持原始 OGG 格式直接输出"
                OggOutputMode.MP3 -> if (config.normalizedOggMp3BitrateKbps == OggOutputMode.AUTO_MP3_BITRATE_KBPS) {
                    "LAME 4.0 按源音质自动匹配 128–320 kbps，保留标签与封面"
                } else {
                    "LAME 4.0 固定输出 ${config.normalizedOggMp3BitrateKbps} kbps，保留标签与封面"
                }
                OggOutputMode.FLAC -> "原生 FLAC 无损封装，保留标签与封面（体积较大）"
            }
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconBadge(
                    icon = Icons.Rounded.FolderOpen,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    size = 36.dp,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "输出目录",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = BatchDecryptEngine.TARGET_FOLDER.trimEnd('/'),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 4. About
        PreferenceSection(
            title = "关于",
            icon = Icons.Rounded.Info,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "版本",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = versionName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun KeySourceOverview(config: DecryptConfig) {
    val sources = buildList {
        if (config.useRootVault) {
            add("Root MMKV")
        } else if (!config.vaultUri.isNullOrBlank()) {
            add("MMKV 文件")
        }
        if (config.hasRemoteCredentials) {
            add("在线凭证")
        }
    }
    val ready = config.isKeySourceReady

    GroupedCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconBadge(
                icon = if (ready) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                containerColor = if (ready) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.tertiaryContainer
                },
                contentColor = if (ready) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onTertiaryContainer
                },
                size = 44.dp,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = if (ready) "密钥来源已就绪" else "尚未配置密钥来源",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (sources.isNotEmpty()) {
                        sources.joinToString(" · ")
                    } else {
                        "选择 MMKV 文件或登录在线账号"
                    },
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
private fun PreferenceSection(
    title: String,
    icon: ImageVector,
    description: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(
            title = title,
            icon = icon,
        )
        if (!description.isNullOrBlank()) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        GroupedCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                content = content,
            )
        }
    }
}
