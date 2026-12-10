package io.github.jjsmackay.speakeasy

import android.content.ContentResolver
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lists MediaStore.Audio rows under Recordings/. Call [start] when the screen becomes visible and
 * [stop] when it stops. All calls must come from the main thread; [scope] should run there too.
 */
class RecordingsMonitor(
    private val resolver: ContentResolver,
    private val scope: CoroutineScope,
) {
    private val _rows = MutableStateFlow<List<RecordingRow>?>(null)

    /** The latest listing, newest first, or null before the first query finishes. */
    val rows: StateFlow<List<RecordingRow>?> = _rows.asStateFlow()

    private var queryJob: Job? = null

    fun start() {
        refreshNow()
    }

    fun stop() {
        queryJob?.cancel()
        queryJob = null
    }

    private fun refreshNow() {
        queryJob?.cancel()
        queryJob = scope.launch { _rows.value = withContext(Dispatchers.IO) { query() } }
    }

    private fun query(): List<RecordingRow> {
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${Media.RELATIVE_PATH} LIKE ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("Recordings/%"))
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${Media.DATE_ADDED} DESC")
            // Pending rows are hidden by default; we want to see Recorder's appear and settle.
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        val rows = mutableListOf<RecordingRow>()
        resolver.query(COLLECTION, PROJECTION, args, null)?.use { c ->
            val id = c.getColumnIndexOrThrow(Media._ID)
            val name = c.getColumnIndexOrThrow(Media.DISPLAY_NAME)
            val size = c.getColumnIndexOrThrow(Media.SIZE)
            val mime = c.getColumnIndexOrThrow(Media.MIME_TYPE)
            val added = c.getColumnIndexOrThrow(Media.DATE_ADDED)
            val modified = c.getColumnIndexOrThrow(Media.DATE_MODIFIED)
            val path = c.getColumnIndexOrThrow(Media.RELATIVE_PATH)
            val pending = c.getColumnIndexOrThrow(Media.IS_PENDING)
            val owner = c.getColumnIndexOrThrow(Media.OWNER_PACKAGE_NAME)
            while (c.moveToNext()) {
                rows += recordingRowOf(
                    id = c.getLong(id),
                    displayName = c.getString(name),
                    sizeBytes = c.getLong(size),
                    mimeType = c.getString(mime),
                    dateAddedSeconds = c.getLong(added),
                    dateModifiedSeconds = c.getLong(modified),
                    relativePath = c.getString(path),
                    isPending = c.getInt(pending),
                    ownerPackage = c.getString(owner),
                )
            }
        }
        return rows
    }

    private companion object {
        val COLLECTION = Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

        val PROJECTION = arrayOf(
            Media._ID,
            Media.DISPLAY_NAME,
            Media.SIZE,
            Media.MIME_TYPE,
            Media.DATE_ADDED,
            Media.DATE_MODIFIED,
            Media.RELATIVE_PATH,
            Media.IS_PENDING,
            Media.OWNER_PACKAGE_NAME,
        )
    }
}
