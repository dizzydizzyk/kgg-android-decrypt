package com.dizzydizzyk.kggdecrypt.service

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.dizzydizzyk.kggdecrypt.core.EkeyOrigin
import com.dizzydizzyk.kggdecrypt.core.EkeyRecord
import com.dizzydizzyk.kggdecrypt.core.EkeyRecordMerger
import com.dizzydizzyk.kggdecrypt.core.EkeyStore
import java.io.File
import java.io.OutputStream

/**
 * Local SQLite database storing resolved KGG ekeys indexed by track digest (hash).
 */
class EkeyDatabase(context: Context) : EkeyStore, AutoCloseable {
    companion object {
        const val DATABASE_NAME = "ekey_vault.db"
        private const val DATABASE_VERSION = 1

        const val TABLE_EKEYS = "ekey_entries"
        const val COL_TRACK_DIGEST = "track_digest"
        const val COL_EKEY = "ekey"
        const val COL_FILE_NAME = "file_name"
        const val COL_MEDIA_TRACK_ID = "media_track_id"
        const val COL_AUDIO_TIER = "audio_tier"
        const val COL_ORIGIN = "origin"
        const val COL_UPDATED_AT = "updated_at"

        private const val CREATE_TABLE_SQL = """
            CREATE TABLE IF NOT EXISTS $TABLE_EKEYS (
                $COL_TRACK_DIGEST TEXT PRIMARY KEY NOT NULL,
                $COL_EKEY TEXT NOT NULL,
                $COL_FILE_NAME TEXT NOT NULL DEFAULT '',
                $COL_MEDIA_TRACK_ID INTEGER NOT NULL DEFAULT 0,
                $COL_AUDIO_TIER TEXT NOT NULL DEFAULT '',
                $COL_ORIGIN TEXT NOT NULL DEFAULT 'REMOTE_API',
                $COL_UPDATED_AT INTEGER NOT NULL
            )
        """

        private const val CREATE_UPDATED_INDEX_SQL = """
            CREATE INDEX IF NOT EXISTS idx_ekey_entries_updated_at
            ON $TABLE_EKEYS ($COL_UPDATED_AT DESC)
        """

        private val ALL_COLUMNS = arrayOf(
            COL_TRACK_DIGEST,
            COL_EKEY,
            COL_FILE_NAME,
            COL_MEDIA_TRACK_ID,
            COL_AUDIO_TIER,
            COL_ORIGIN,
            COL_UPDATED_AT,
        )

        private fun originToStorage(origin: EkeyOrigin): String = when (origin) {
            EkeyOrigin.LOCAL_DATABASE -> "LOCAL_DATABASE"
            EkeyOrigin.LOCAL_VAULT -> "LOCAL_VAULT"
            EkeyOrigin.REMOTE_API -> "REMOTE_API"
        }

        private fun originFromStorage(raw: String?): EkeyOrigin = when (raw) {
            "LOCAL_DATABASE" -> EkeyOrigin.LOCAL_DATABASE
            "LOCAL_VAULT" -> EkeyOrigin.LOCAL_VAULT
            else -> EkeyOrigin.REMOTE_API
        }

        private fun escapeLikePattern(raw: String): String = buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    '\\', '%', '_' -> {
                        append('\\')
                        append(ch)
                    }
                    else -> append(ch)
                }
            }
        }
    }

    private val appContext = context.applicationContext
    private val helper = object : SQLiteOpenHelper(appContext, DATABASE_NAME, null, DATABASE_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(CREATE_TABLE_SQL)
            db.execSQL(CREATE_UPDATED_INDEX_SQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Schema version 1: no migrations yet.
        }
    }.apply {
        setWriteAheadLoggingEnabled(true)
    }

    private val writeLock = Any()

    override fun findByDigest(trackDigest: String): EkeyRecord? {
        val clean = trackDigest.trim()
        if (clean.isEmpty()) return null
        val db = helper.readableDatabase
        db.query(
            TABLE_EKEYS,
            ALL_COLUMNS,
            "$COL_TRACK_DIGEST = ?",
            arrayOf(clean),
            null,
            null,
            null,
            "1",
        ).use { cursor ->
            return if (cursor.moveToFirst()) readRecord(cursor) else null
        }
    }

    override fun upsert(record: EkeyRecord) {
        val cleanDigest = record.trackDigest.trim()
        val cleanEkey = record.ekey.trim()
        if (cleanDigest.isEmpty() || cleanEkey.isEmpty()) return

        synchronized(writeLock) {
            val existing = findByDigest(cleanDigest)
            val merged = EkeyRecordMerger.merge(existing, record)
            val db = helper.writableDatabase
            val values = toContentValues(merged)
            db.insertWithOnConflict(TABLE_EKEYS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    override fun listAll(query: String): List<EkeyRecord> {
        val db = helper.readableDatabase
        val trimmed = query.trim()
        val (selection, selectionArgs) = if (trimmed.isEmpty()) {
            null to null
        } else {
            val pattern = "%${escapeLikePattern(trimmed)}%"
            val clause = buildString {
                append("$COL_FILE_NAME LIKE ? ESCAPE '\\' OR ")
                append("$COL_TRACK_DIGEST LIKE ? ESCAPE '\\' OR ")
                append("$COL_AUDIO_TIER LIKE ? ESCAPE '\\' OR ")
                append("$COL_EKEY LIKE ? ESCAPE '\\'")
            }
            clause to arrayOf(pattern, pattern, pattern, pattern)
        }

        val records = ArrayList<EkeyRecord>()
        db.query(
            TABLE_EKEYS,
            ALL_COLUMNS,
            selection,
            selectionArgs,
            null,
            null,
            "$COL_UPDATED_AT DESC, $COL_TRACK_DIGEST ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                records.add(readRecord(cursor))
            }
        }
        return records
    }

    override fun count(): Int {
        val db = helper.readableDatabase
        return DatabaseUtils.queryNumEntries(db, TABLE_EKEYS).toInt()
    }

    override fun deleteByDigest(trackDigest: String): Boolean {
        val clean = trackDigest.trim()
        if (clean.isEmpty()) return false
        return synchronized(writeLock) {
            val db = helper.writableDatabase
            db.delete(TABLE_EKEYS, "$COL_TRACK_DIGEST = ?", arrayOf(clean)) > 0
        }
    }

    override fun clearAll(): Int = synchronized(writeLock) {
        val db = helper.writableDatabase
        db.delete(TABLE_EKEYS, null, null)
    }

    /**
     * Writes a clean, standalone SQLite database snapshot containing all stored ekeys
     * to [outputStream]. Works reliably across all Android versions (API 29+) without
     * requiring `VACUUM INTO` or closing the live database.
     */
    fun exportSnapshotTo(outputStream: OutputStream): Int {
        val snapshotRecords = synchronized(writeLock) { listAll() }
        val tempFile = File.createTempFile("ekey_export_", ".db", appContext.cacheDir)
        try {
            val exportDb = SQLiteDatabase.openOrCreateDatabase(tempFile, null)
            try {
                exportDb.disableWriteAheadLogging()
                exportDb.execSQL(CREATE_TABLE_SQL)
                exportDb.execSQL(CREATE_UPDATED_INDEX_SQL)
                exportDb.beginTransaction()
                try {
                    for (record in snapshotRecords) {
                        exportDb.insertWithOnConflict(
                            TABLE_EKEYS,
                            null,
                            toContentValues(record),
                            SQLiteDatabase.CONFLICT_REPLACE,
                        )
                    }
                    exportDb.setTransactionSuccessful()
                } finally {
                    exportDb.endTransaction()
                }
            } finally {
                exportDb.close()
            }
            tempFile.inputStream().use { input ->
                input.copyTo(outputStream)
            }
            outputStream.flush()
            return snapshotRecords.size
        } finally {
            runCatching { tempFile.delete() }
            runCatching { File("${tempFile.path}-journal").delete() }
            runCatching { File("${tempFile.path}-wal").delete() }
            runCatching { File("${tempFile.path}-shm").delete() }
        }
    }

    override fun close() {
        helper.close()
    }

    private fun toContentValues(record: EkeyRecord): ContentValues = ContentValues().apply {
        put(COL_TRACK_DIGEST, record.trackDigest)
        put(COL_EKEY, record.ekey)
        put(COL_FILE_NAME, record.fileName)
        put(COL_MEDIA_TRACK_ID, record.mediaTrackId)
        put(COL_AUDIO_TIER, record.audioTier)
        put(COL_ORIGIN, originToStorage(record.origin))
        put(COL_UPDATED_AT, record.updatedAt)
    }

    private fun readRecord(cursor: Cursor): EkeyRecord {
        val origin = originFromStorage(cursor.getString(5))
        return EkeyRecord(
            trackDigest = cursor.getString(0),
            ekey = cursor.getString(1),
            fileName = cursor.getString(2).orEmpty(),
            mediaTrackId = cursor.getLong(3),
            audioTier = cursor.getString(4).orEmpty(),
            origin = origin,
            updatedAt = cursor.getLong(6),
        )
    }
}
