package com.dizzydizzyk.kggdecrypt.core

import kotlinx.coroutines.CancellationException

fun interface LocalKeyStore {
    fun findRawEkey(trackDigest: String): ByteArray?
}

fun openMmkvKeyStore(mmkvBytes: ByteArray): LocalKeyStore {
    val reader = VaultStoreReader(mmkvBytes)
    return LocalKeyStore(reader::lookupEntry)
}

enum class EkeyOrigin(val displayName: String) {
    LOCAL_DATABASE("本地数据库"),
    LOCAL_VAULT("本地 MMKV"),
    REMOTE_API("在线获取"),
}

data class ResolvedEkey(
    val rawEkey: ByteArray,
    val origin: EkeyOrigin,
) {
    val ekeyText: String get() = rawEkey.decodeToString().trim()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ResolvedEkey) return false
        return rawEkey.contentEquals(other.rawEkey) && origin == other.origin
    }

    override fun hashCode(): Int = 31 * rawEkey.contentHashCode() + origin.hashCode()
}

/**
 * Resolves unwrapped audio keys per batch using the local SQLite database first,
 * then a lazily-initialized local MMKV store, with optional online fallback.
 */
class TrackKeyProvider(
    private val databaseLookup: ((trackDigest: String) -> ByteArray?)? = null,
    private val remoteLookup: ((trackDigest: String, mediaTrackId: Long, audioTier: String) -> ByteArray?)? = null,
    openLocalStore: () -> LocalKeyStore,
) {
    private val localStoreResult by lazy {
        try {
            Result.success(openLocalStore())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    fun resolveRawEkey(trackDigest: String, mediaTrackId: Long = 0L, audioTier: String = ""): ResolvedEkey {
        var dbError: Throwable? = null
        if (databaseLookup != null) {
            val dbRaw = try {
                databaseLookup.invoke(trackDigest)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                dbError = err
                null
            }
            if (dbRaw != null && dbRaw.isNotEmpty()) {
                return ResolvedEkey(dbRaw, EkeyOrigin.LOCAL_DATABASE)
            }
        }

        var localError: Throwable? = null
        val localRaw = try {
            localStoreResult.getOrThrow().findRawEkey(trackDigest)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            localError = err
            null
        }
        if (localRaw != null && localRaw.isNotEmpty()) {
            return ResolvedEkey(localRaw, EkeyOrigin.LOCAL_VAULT)
        }

        var remoteError: Throwable? = null
        if (remoteLookup != null) {
            val remoteRaw = try {
                remoteLookup.invoke(trackDigest, mediaTrackId, audioTier)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                remoteError = err
                null
            }
            if (remoteRaw != null && remoteRaw.isNotEmpty()) {
                return ResolvedEkey(remoteRaw, EkeyOrigin.REMOTE_API)
            }
        }

        val errors = buildList {
            dbError?.let { add("数据库: ${it.message}" to it) }
            localError?.let { add("本地: ${it.message}" to it) }
            remoteError?.let { add("在线: ${it.message}" to it) }
        }
        if (errors.size >= 2) {
            throw IllegalStateException(
                "多种密钥来源均失败；${errors.joinToString("；") { it.first }}",
                errors.last().second,
            )
        }
        errors.singleOrNull()?.second?.let { throw it }
        throw IllegalStateException("未找到该歌曲的 ekey (hash=$trackDigest)")
    }

    fun resolveTrackKey(trackDigest: String, mediaTrackId: Long = 0L, audioTier: String = ""): ByteArray =
        KeyUnwrapper.unwrapEkey(resolveRawEkey(trackDigest, mediaTrackId, audioTier).rawEkey)
}
