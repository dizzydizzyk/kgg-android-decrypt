package com.dizzydizzyk.kggdecrypt.core

import android.util.Log
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class RemoteCredentials(
    val authToken: String,
    val accountId: String,
    val deviceMid: String,
    val deviceDfid: String,
    val deviceUuid: String,
    val appId: String = DEFAULT_APP_ID,
    val clientVersion: String = DEFAULT_CLIENT_VERSION,
) {
    val isComplete: Boolean
        get() = authToken.isNotBlank() &&
            accountId.isNotBlank() &&
            deviceMid.isNotBlank() &&
            deviceDfid.isNotBlank() &&
            deviceUuid.isNotBlank() &&
            appId.isNotBlank() &&
            clientVersion.isNotBlank()

    fun toPrettyJson(): String = buildString {
        appendLine("{")
        appendLine("  \"token\": \"${escapeJson(authToken)}\",")
        appendLine("  \"userid\": \"${escapeJson(accountId)}\",")
        appendLine("  \"mid\": \"${escapeJson(deviceMid)}\",")
        appendLine("  \"dfid\": \"${escapeJson(deviceDfid)}\",")
        appendLine("  \"uuid\": \"${escapeJson(deviceUuid)}\",")
        appendLine("  \"appid\": \"${escapeJson(appId)}\",")
        appendLine("  \"clientver\": \"${escapeJson(clientVersion)}\"")
        append("}")
    }

    companion object {
        const val DEFAULT_APP_ID = "1001"
        const val DEFAULT_CLIENT_VERSION = "20161"
        private val HEX_CHARS = "0123456789ABCDEF".toCharArray()
        private val RANDOM = SecureRandom()

        fun generateDeviceUuid(): String {
            val bytes = ByteArray(16)
            RANDOM.nextBytes(bytes)
            val chars = CharArray(32)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                chars[i * 2] = HEX_CHARS[v ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
            }
            return String(chars)
        }

        fun parseJson(rawJson: String): Result<RemoteCredentials> = runCatching {
            val fields = parseFlatJsonObject(rawJson)
            val token = fields["token"].orEmpty().trim()
            val userId = fields["userid"].orEmpty().trim()
            val mid = fields["mid"].orEmpty().trim()
            val dfid = fields["dfid"].orEmpty().trim()
            val uuid = fields["uuid"].orEmpty().trim()
            val appId = fields["appid"]?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_APP_ID
            val clientVer = fields["clientver"]?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_CLIENT_VERSION

            val missing = buildList {
                if (token.isEmpty()) add("token")
                if (userId.isEmpty()) add("userid")
                if (mid.isEmpty()) add("mid")
                if (dfid.isEmpty()) add("dfid")
                if (uuid.isEmpty()) add("uuid")
            }
            require(missing.isEmpty()) { "JSON 缺少必填字段: ${missing.joinToString(", ")}" }

            RemoteCredentials(
                authToken = token,
                accountId = userId,
                deviceMid = mid,
                deviceDfid = dfid,
                deviceUuid = uuid,
                appId = appId,
                clientVersion = clientVer,
            )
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

        private fun parseFlatJsonObject(input: String): Map<String, String> {
            val text = input.trim()
            require(text.startsWith("{") && text.endsWith("}")) { "请输入有效的 JSON 对象（以 { 开头、} 结尾）" }

            val result = LinkedHashMap<String, String>()
            var pos = 1
            val end = text.length - 1

            fun skipWhitespace() {
                while (pos < end && text[pos].isWhitespace()) pos++
            }

            fun readQuotedString(): String {
                require(pos < end && text[pos] == '"') { "JSON 格式错误：缺少引号" }
                pos++
                val sb = StringBuilder()
                while (pos < end) {
                    val ch = text[pos++]
                    if (ch == '"') return sb.toString()
                    if (ch == '\\') {
                        require(pos < end) { "JSON 格式错误：转义符未结束" }
                        when (val esc = text[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                require(pos + 4 <= end) { "JSON 格式错误：Unicode 转义不完整" }
                                val code = text.substring(pos, pos + 4).toInt(16)
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("JSON 格式错误：未知转义 \\$esc")
                        }
                    } else {
                        sb.append(ch)
                    }
                }
                throw IllegalArgumentException("JSON 格式错误：字符串未闭合")
            }

            fun skipBalancedComposite(): String {
                val open = text[pos++]
                val close = if (open == '{') '}' else ']'
                var depth = 1
                while (pos < end && depth > 0) {
                    when (text[pos]) {
                        '"' -> readQuotedString()
                        open -> {
                            depth++
                            pos++
                        }
                        close -> {
                            depth--
                            pos++
                        }
                        else -> pos++
                    }
                }
                require(depth == 0) { "JSON 格式错误：括号未闭合" }
                return ""
            }

            fun readScalarValue(): String {
                skipWhitespace()
                require(pos < end) { "JSON 格式错误：缺少字段值" }
                return when (text[pos]) {
                    '"' -> readQuotedString()
                    '{', '[' -> skipBalancedComposite()
                    else -> {
                        val start = pos
                        while (pos < end && text[pos] != ',' && !text[pos].isWhitespace()) pos++
                        val raw = text.substring(start, pos)
                        require(raw.isNotEmpty()) { "JSON 格式错误：字段值不能为空" }
                        if (raw == "null") "" else raw
                    }
                }
            }

            skipWhitespace()
            while (pos < end) {
                val key = readQuotedString().lowercase()
                skipWhitespace()
                require(pos < end && text[pos] == ':') { "JSON 格式错误：字段 \"$key\" 后缺少冒号" }
                pos++
                val value = readScalarValue()
                result[key] = value
                skipWhitespace()
                if (pos < end) {
                    require(text[pos] == ',') { "JSON 格式错误：字段间缺少逗号" }
                    pos++
                    skipWhitespace()
                }
            }
            return result
        }
    }
}

/**
 * Fetches wrapped track ekeys from the Kugou tracker gateway (`v6/get_ekey`)
 * using user-supplied account/device credentials and unwraps the AES-256-CBC payload.
 */
object RemoteKeyClient {
    private const val LOG_TAG = "RemoteKeyClient"
    private const val SIGN_SECRET = "105k9%4a04py5dt"
    private const val GATEWAY_URL = "https://gateway.kugou.com/tracker/v6/get_ekey"

    private val ENVELOPE_AES_KEY = (SIGN_SECRET + "0".repeat(32)).take(32).toByteArray(Charsets.US_ASCII)
    private val ENVELOPE_AES_IV = ENVELOPE_AES_KEY.copyOfRange(0, 16)
    private val ENVELOPE_REGEX = Regex("\"en_ekey\"\\s*:\\s*\"([^\"]*)\"")
    private val ERR_CODE_REGEX = Regex("\"(?:errcode|error_code|status)\"\\s*:\\s*(-?\\d+)")
    private val ERR_MSG_REGEX = Regex("\"(?:errmsg|error|msg|message)\"\\s*:\\s*\"([^\"]*)\"")

    private val responseCache = ConcurrentHashMap<String, ByteArray>()

    fun requestTrackKey(
        trackDigest: String,
        mediaTrackId: Long,
        audioTier: String,
        credentials: RemoteCredentials,
    ): ByteArray? = runCatching {
        requestTrackKeyOrThrow(trackDigest, mediaTrackId, audioTier, credentials)
    }.getOrNull()

    fun requestTrackKeyOrThrow(
        trackDigest: String,
        mediaTrackId: Long,
        audioTier: String,
        credentials: RemoteCredentials,
    ): ByteArray? {
        if (trackDigest.isBlank() || !credentials.isComplete) return null
        val tier = audioTier.takeIf { it.isNotBlank() } ?: "flac"
        val cacheId = "$trackDigest|$mediaTrackId|$tier|${credentials.accountId}|${credentials.appId}|${credentials.clientVersion}"
        responseCache[cacheId]?.let { return it.copyOf() }

        val fetched = performRequest(trackDigest, mediaTrackId, tier, credentials)
        if (fetched != null && fetched.isNotEmpty()) {
            responseCache.putIfAbsent(cacheId, fetched)
            return fetched.copyOf()
        }
        return null
    }

    fun invalidateCache() {
        responseCache.clear()
    }

    internal fun decryptServerEnvelope(encodedEnvelope: String): ByteArray? = try {
        val aes = Cipher.getInstance("AES/CBC/PKCS5Padding")
        aes.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(ENVELOPE_AES_KEY, "AES"),
            IvParameterSpec(ENVELOPE_AES_IV),
        )
        aes.doFinal(Base64.getDecoder().decode(encodedEnvelope))
    } catch (error: Exception) {
        logFailure("decrypt en_ekey failed: ${error.message}", error)
        null
    }

    private fun performRequest(
        trackDigest: String,
        mediaTrackId: Long,
        tier: String,
        credentials: RemoteCredentials,
    ): ByteArray? {
        val queryFields = LinkedHashMap<String, String>().apply {
            put("appid", credentials.appId)
            put("clienttime", (System.currentTimeMillis() / 1000).toString())
            put("clientver", credentials.clientVersion)
            put("dfid", credentials.deviceDfid)
            put("mid", credentials.deviceMid)
            put("uuid", credentials.deviceUuid)
            put("token", credentials.authToken)
            put("userid", credentials.accountId)
            put("album_audio_id", mediaTrackId.toString())
            put("en_hash", trackDigest)
            put("quality", tier)
        }
        val sortedKeys = queryFields.keys.sorted()
        val canonical = sortedKeys.joinToString("") { k -> "$k=${queryFields[k]}" }
        val digest = computeMd5Hex(SIGN_SECRET + canonical + SIGN_SECRET)
        val utf8 = Charsets.UTF_8.name()
        val queryString = (sortedKeys + "signature")
            .joinToString("&") { k ->
                val rawVal = if (k == "signature") digest else queryFields.getValue(k)
                "${URLEncoder.encode(k, utf8)}=${URLEncoder.encode(rawVal, utf8)}"
            }

        var conn: HttpURLConnection? = null
        return try {
            conn = (URI("$GATEWAY_URL?$queryString").toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "KuGou${credentials.clientVersion}")
            }
            val httpStatus = conn.responseCode
            val payload = (if (httpStatus in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            if (payload == null) {
                val msg = "在线取钥响应为空 (HTTP $httpStatus)"
                logFailure(msg)
                throw IllegalStateException(msg)
            }
            val wrapped = ENVELOPE_REGEX.find(payload)?.groupValues?.get(1).orEmpty()
            if (wrapped.isEmpty()) {
                val code = ERR_CODE_REGEX.find(payload)?.groupValues?.get(1)
                val errMsg = ERR_MSG_REGEX.find(payload)?.groupValues?.get(1)
                val detail = buildString {
                    append("在线接口未返回 en_ekey (HTTP $httpStatus")
                    if (!code.isNullOrBlank()) append(", code=$code")
                    if (!errMsg.isNullOrBlank()) append(", msg=$errMsg")
                    append(")")
                }
                logFailure(detail)
                throw IllegalStateException(detail)
            }
            decryptServerEnvelope(wrapped)
                ?: throw IllegalStateException("在线返回的 en_ekey 解密失败")
        } catch (error: IllegalStateException) {
            throw error
        } catch (error: Exception) {
            val safeMsg = "在线取钥请求失败: ${error::class.simpleName}"
            logFailure(safeMsg, error)
            throw IllegalStateException(safeMsg, error)
        } finally {
            conn?.disconnect()
        }
    }

    private fun computeMd5Hex(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.encodeToByteArray())
            .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun logFailure(msg: String, err: Throwable? = null) {
        runCatching { Log.e(LOG_TAG, msg, err) }
    }
}
