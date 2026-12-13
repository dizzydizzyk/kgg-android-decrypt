package com.dizzydizzyk.kggdecrypt.service

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class ScannedTrack(
    val uri: Uri,
    val title: String,
    val relativePath: String,
    val sizeBytes: Long,
) {
    fun toQueuedTrack(): QueuedTrack = QueuedTrack(uri = uri, title = title)
}

/**
 * Recursively scans a SAF document tree URI for `.kgg` files using DocumentsContract queries.
 */
class DirectoryScanner(private val appContext: Context) {
    companion object {
        private const val MAX_SCAN_DEPTH = 16
        private val PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )

        fun isKggFileName(name: String): Boolean =
            name.endsWith(".kgg", ignoreCase = true) ||
                name.endsWith(".kgg.flac", ignoreCase = true)
    }

    fun queryTreeLabel(treeUri: Uri): String {
        val docName = runCatching { DocumentFile.fromTreeUri(appContext, treeUri)?.name }.getOrNull()
        if (!docName.isNullOrBlank()) return docName
        val treeId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        return treeId?.substringAfter(':')?.ifBlank { treeId }
            ?: treeUri.lastPathSegment
            ?: "已选目录"
    }

    suspend fun scanDirectory(
        treeUri: Uri,
        onFound: suspend (foundCount: Int, currentName: String) -> Unit = { _, _ -> },
    ): List<ScannedTrack> = withContext(Dispatchers.IO) {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val results = ArrayList<ScannedTrack>()
        val visited = HashSet<String>()

        suspend fun walk(parentDocId: String, prefix: String, depth: Int) {
            currentCoroutineContext().ensureActive()
            if (depth > MAX_SCAN_DEPTH || !visited.add(parentDocId)) return

            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            val subDirs = ArrayList<Pair<String, String>>()

            val cursor = appContext.contentResolver.query(childrenUri, PROJECTION, null, null, null)
                ?: return
            cursor.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

                while (c.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    if (idIdx < 0 || nameIdx < 0) continue
                    val docId = c.getString(idIdx) ?: continue
                    val name = c.getString(nameIdx) ?: continue
                    val mime = if (mimeIdx >= 0) c.getString(mimeIdx) else null
                    val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else -1L

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        val nextPrefix = if (prefix.isEmpty()) name else "$prefix/$name"
                        subDirs.add(docId to nextPrefix)
                    } else if (isKggFileName(name)) {
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        results.add(
                            ScannedTrack(
                                uri = fileUri,
                                title = name,
                                relativePath = prefix,
                                sizeBytes = size,
                            ),
                        )
                        onFound(results.size, name)
                    }
                }
            }

            for ((subDocId, subPrefix) in subDirs) {
                walk(subDocId, subPrefix, depth + 1)
            }
        }

        walk(rootDocId, "", 0)
        results.sortWith(
            compareBy<ScannedTrack> { it.relativePath.lowercase() }
                .thenBy { it.title.lowercase() },
        )
        results
    }
}
