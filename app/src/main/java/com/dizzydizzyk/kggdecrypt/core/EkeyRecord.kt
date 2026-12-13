package com.dizzydizzyk.kggdecrypt.core

/**
 * Persisted ekey entry indexed by track digest (hash).
 */
data class EkeyRecord(
    val trackDigest: String,
    val ekey: String,
    val fileName: String = "",
    val mediaTrackId: Long = 0L,
    val audioTier: String = "",
    val origin: EkeyOrigin = EkeyOrigin.REMOTE_API,
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * Storage contract for local persisted ekeys.
 */
interface EkeyStore {
    fun findByDigest(trackDigest: String): EkeyRecord?
    fun upsert(record: EkeyRecord)
    fun listAll(query: String = ""): List<EkeyRecord>
    fun count(): Int
    fun deleteByDigest(trackDigest: String): Boolean
    fun clearAll(): Int
}

internal object EkeyRecordMerger {
    fun merge(existing: EkeyRecord?, incoming: EkeyRecord): EkeyRecord {
        val normalizedDigest = incoming.trackDigest.trim()
        val normalizedEkey = incoming.ekey.trim()
        if (existing == null) {
            return incoming.copy(
                trackDigest = normalizedDigest,
                ekey = normalizedEkey,
                fileName = incoming.fileName.trim(),
                audioTier = incoming.audioTier.trim(),
            )
        }
        val mergedFileName = incoming.fileName.trim().ifBlank { existing.fileName }
        val mergedTrackId = if (incoming.mediaTrackId != 0L) incoming.mediaTrackId else existing.mediaTrackId
        val mergedTier = incoming.audioTier.trim().ifBlank { existing.audioTier }
        val mergedOrigin = if (incoming.origin == EkeyOrigin.LOCAL_DATABASE) existing.origin else incoming.origin
        return EkeyRecord(
            trackDigest = normalizedDigest,
            ekey = normalizedEkey.ifBlank { existing.ekey },
            fileName = mergedFileName,
            mediaTrackId = mergedTrackId,
            audioTier = mergedTier,
            origin = mergedOrigin,
            updatedAt = incoming.updatedAt,
        )
    }

    fun matchesQuery(record: EkeyRecord, rawQuery: String): Boolean {
        val needle = rawQuery.trim()
        if (needle.isEmpty()) return true
        return record.fileName.contains(needle, ignoreCase = true) ||
            record.trackDigest.contains(needle, ignoreCase = true) ||
            record.audioTier.contains(needle, ignoreCase = true) ||
            record.ekey.contains(needle, ignoreCase = true)
    }
}
