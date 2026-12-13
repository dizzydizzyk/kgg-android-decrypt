package com.dizzydizzyk.kggdecrypt.service

import android.content.Context
import com.dizzydizzyk.kggdecrypt.core.Mp3BitrateSelector
import com.dizzydizzyk.kggdecrypt.core.RemoteCredentials

enum class OggOutputMode(
    val storageKey: String,
    val outputExtension: String,
    val shortLabel: String,
) {
    KEEP_OGG("ogg", "ogg", "保持 OGG"),
    MP3("mp3", "mp3", "转为 MP3"),
    FLAC("flac", "flac", "转为 FLAC"),
    ;

    companion object {
        const val AUTO_MP3_BITRATE_KBPS = Mp3BitrateSelector.AUTO_BITRATE_KBPS
        const val DEFAULT_MP3_BITRATE_KBPS = AUTO_MP3_BITRATE_KBPS
        val SUPPORTED_MP3_BITRATES = listOf(AUTO_MP3_BITRATE_KBPS, 192, 320)

        fun fromStorageKey(key: String?): OggOutputMode =
            entries.firstOrNull { it.storageKey.equals(key, ignoreCase = true) } ?: KEEP_OGG

        fun normalizeMp3Bitrate(bitrateKbps: Int): Int =
            if (bitrateKbps in SUPPORTED_MP3_BITRATES) bitrateKbps else DEFAULT_MP3_BITRATE_KBPS

        fun formatMp3BitrateLabel(bitrateKbps: Int): String =
            if (bitrateKbps == AUTO_MP3_BITRATE_KBPS) "自动" else "$bitrateKbps kbps"
    }
}

data class DecryptConfig(
    val useRootVault: Boolean = false,
    val vaultUri: String? = null,
    val vaultLabel: String? = null,
    val authToken: String = "",
    val accountId: String = "",
    val deviceMid: String = "",
    val deviceDfid: String = "",
    val deviceUuid: String = "",
    val appId: String = RemoteCredentials.DEFAULT_APP_ID,
    val clientVersion: String = RemoteCredentials.DEFAULT_CLIENT_VERSION,
    val oggOutputMode: OggOutputMode = OggOutputMode.KEEP_OGG,
    val oggMp3BitrateKbps: Int = OggOutputMode.DEFAULT_MP3_BITRATE_KBPS,
) {
    val remoteCredentials: RemoteCredentials
        get() = RemoteCredentials(
            authToken = authToken,
            accountId = accountId,
            deviceMid = deviceMid,
            deviceDfid = deviceDfid,
            deviceUuid = deviceUuid,
            appId = appId,
            clientVersion = clientVersion,
        )

    val hasAnyRemoteField: Boolean
        get() = authToken.isNotBlank() ||
            accountId.isNotBlank() ||
            deviceMid.isNotBlank() ||
            deviceDfid.isNotBlank() ||
            deviceUuid.isNotBlank()

    val hasLocalVault: Boolean get() = useRootVault || !vaultUri.isNullOrBlank()
    val hasRemoteCredentials: Boolean get() = remoteCredentials.isComplete
    val isKeySourceReady: Boolean get() = hasLocalVault || hasRemoteCredentials
    val normalizedOggMp3BitrateKbps: Int
        get() = OggOutputMode.normalizeMp3Bitrate(oggMp3BitrateKbps)
    val oggTranscodeBadge: String?
        get() = when (oggOutputMode) {
            OggOutputMode.KEEP_OGG -> null
            OggOutputMode.MP3 -> if (normalizedOggMp3BitrateKbps == OggOutputMode.AUTO_MP3_BITRATE_KBPS) {
                "OGG → MP3 自动"
            } else {
                "OGG → MP3 ${normalizedOggMp3BitrateKbps}k"
            }
            OggOutputMode.FLAC -> "OGG → FLAC"
        }
}

class AppConfigStore(context: Context) {
    private val store = context.getSharedPreferences("app_decrypt_config", Context.MODE_PRIVATE)

    fun read(): DecryptConfig = DecryptConfig(
        useRootVault = store.getBoolean(FIELD_ROOT_VAULT, false),
        vaultUri = store.getString(FIELD_VAULT_URI, null),
        vaultLabel = store.getString(FIELD_VAULT_LABEL, null),
        authToken = store.getString(FIELD_AUTH_TOKEN, "").orEmpty(),
        accountId = store.getString(FIELD_ACCOUNT_ID, "").orEmpty(),
        deviceMid = store.getString(FIELD_DEVICE_MID, "").orEmpty(),
        deviceDfid = store.getString(FIELD_DEVICE_DFID, "").orEmpty(),
        deviceUuid = store.getString(FIELD_DEVICE_UUID, "").orEmpty(),
        appId = store.getString(FIELD_APP_ID, RemoteCredentials.DEFAULT_APP_ID)
            ?.takeIf { it.isNotBlank() } ?: RemoteCredentials.DEFAULT_APP_ID,
        clientVersion = store.getString(FIELD_CLIENT_VER, RemoteCredentials.DEFAULT_CLIENT_VERSION)
            ?.takeIf { it.isNotBlank() } ?: RemoteCredentials.DEFAULT_CLIENT_VERSION,
        oggOutputMode = OggOutputMode.fromStorageKey(store.getString(FIELD_OGG_OUTPUT_MODE, null)),
        oggMp3BitrateKbps = OggOutputMode.normalizeMp3Bitrate(
            store.getInt(FIELD_OGG_MP3_BITRATE, OggOutputMode.DEFAULT_MP3_BITRATE_KBPS),
        ),
    )

    fun write(config: DecryptConfig) {
        store.edit().apply {
            putBoolean(FIELD_ROOT_VAULT, config.useRootVault)
            if (config.vaultUri.isNullOrBlank()) {
                remove(FIELD_VAULT_URI)
                remove(FIELD_VAULT_LABEL)
            } else {
                putString(FIELD_VAULT_URI, config.vaultUri)
                putString(FIELD_VAULT_LABEL, config.vaultLabel)
            }
            putOrRemove(FIELD_AUTH_TOKEN, config.authToken)
            putOrRemove(FIELD_ACCOUNT_ID, config.accountId)
            putOrRemove(FIELD_DEVICE_MID, config.deviceMid)
            putOrRemove(FIELD_DEVICE_DFID, config.deviceDfid)
            putOrRemove(FIELD_DEVICE_UUID, config.deviceUuid)
            putOrRemove(FIELD_APP_ID, config.appId)
            putOrRemove(FIELD_CLIENT_VER, config.clientVersion)
            putString(FIELD_OGG_OUTPUT_MODE, config.oggOutputMode.storageKey)
            putInt(FIELD_OGG_MP3_BITRATE, config.normalizedOggMp3BitrateKbps)
        }.apply()
    }

    fun readScanTree(): Pair<String?, String?> =
        store.getString(FIELD_SCAN_TREE_URI, null) to store.getString(FIELD_SCAN_TREE_LABEL, null)

    fun writeScanTree(uri: String?, label: String?) {
        store.edit().apply {
            if (uri.isNullOrBlank()) {
                remove(FIELD_SCAN_TREE_URI)
                remove(FIELD_SCAN_TREE_LABEL)
            } else {
                putString(FIELD_SCAN_TREE_URI, uri)
                putString(FIELD_SCAN_TREE_LABEL, label)
            }
        }.apply()
    }

    private fun android.content.SharedPreferences.Editor.putOrRemove(key: String, value: String) {
        if (value.isBlank()) remove(key) else putString(key, value)
    }

    private companion object {
        const val FIELD_ROOT_VAULT = "use_root_vault"
        const val FIELD_VAULT_URI = "vault_uri"
        const val FIELD_VAULT_LABEL = "vault_label"
        const val FIELD_AUTH_TOKEN = "auth_token"
        const val FIELD_ACCOUNT_ID = "account_id"
        const val FIELD_DEVICE_MID = "device_mid"
        const val FIELD_DEVICE_DFID = "device_dfid"
        const val FIELD_DEVICE_UUID = "device_uuid"
        const val FIELD_APP_ID = "app_id"
        const val FIELD_CLIENT_VER = "client_ver"
        const val FIELD_OGG_OUTPUT_MODE = "ogg_output_mode"
        const val FIELD_OGG_MP3_BITRATE = "ogg_mp3_bitrate"
        const val FIELD_SCAN_TREE_URI = "scan_tree_uri"
        const val FIELD_SCAN_TREE_LABEL = "scan_tree_label"
    }
}
