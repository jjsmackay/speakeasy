package io.github.jjsmackay.speakeasy

import android.content.ContentResolver
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * Lists MediaStore.Audio rows under Recordings/ and watches the audio collection for changes,
 * logging each notification and re-querying once they settle. Call [start] when the screen
 * becomes visible and [stop] when it stops. All calls must come from the main thread; [scope]
 * should run there too.
 */
class RecordingsMonitor(
    private val resolver: ContentResolver,
    private val scope: CoroutineScope,
) {
    private val _rows = MutableStateFlow<List<RecordingRow>?>(null)

    /** The latest listing, newest first, or null before the first query finishes. */
    val rows: StateFlow<List<RecordingRow>?> = _rows.asStateFlow()

    private val log = ChangeEventLog()
    private val _events = MutableStateFlow<List<ChangeEvent>>(emptyList())

    /** Change notifications received while started, newest first, capped at 50. */
    val events: StateFlow<List<ChangeEvent>> = _events.asStateFlow()

    private var queryJob: Job? = null
    private var debounceJob: Job? = null
    private var observing = false

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        // API 30+ overload: carries the row URIs and the insert/update/delete flags.
        override fun onChange(selfChange: Boolean, uris: Collection<Uri>, flags: Int) {
            val time = formatLocalTime(Instant.now())
            val described = describeChangeFlags(flags)
            if (uris.isEmpty()) {
                _events.value = log.add(ChangeEvent(time, "(no uri)", described))
            }
            for (uri in uris) {
                _events.value = log.add(ChangeEvent(time, uri.toString(), described))
            }
            scheduleRefresh()
        }
    }

    fun start() {
        if (!observing) {
            resolver.registerContentObserver(Media.EXTERNAL_CONTENT_URI, true, observer)
            observing = true
        }
        refreshNow()
    }

    fun stop() {
        if (observing) {
            resolver.unregisterContentObserver(observer)
            observing = false
        }
        debounceJob?.cancel()
        debounceJob = null
        queryJob?.cancel()
        queryJob = null
    }

    /** A finishing recording can fire a burst of updates; only the settled state matters. */
    private fun scheduleRefresh() {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_MS)
            refreshNow()
        }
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
        const val DEBOUNCE_MS = 500L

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
