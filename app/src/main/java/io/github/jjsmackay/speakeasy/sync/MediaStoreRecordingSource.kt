package io.github.jjsmackay.speakeasy.sync

import android.content.ContentResolver
import android.content.ContentUris
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import androidx.core.net.toUri
import java.io.FileNotFoundException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Lists Recorder copies from `MediaStore.Audio`, the same query `mediastore-check` proved on the
 * device, with pending rows left out. Reads files through their content URI and never writes.
 */
class MediaStoreRecordingSource(private val resolver: ContentResolver) : RecordingSource {
    override suspend fun list(): List<Candidate> = withContext(Dispatchers.IO) {
        val args = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${Media.RELATIVE_PATH} LIKE ? AND ${Media.DISPLAY_NAME} LIKE ?",
            )
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("$RECORDINGS_DIR%", "%.m4a"))
            // Pending rows are still being written; leave them for a later run.
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE)
        }
        val candidates = mutableListOf<Candidate>()
        resolver.query(COLLECTION, PROJECTION, args, null)?.use { c ->
            val id = c.getColumnIndexOrThrow(Media._ID)
            val name = c.getColumnIndexOrThrow(Media.DISPLAY_NAME)
            val size = c.getColumnIndexOrThrow(Media.SIZE)
            val added = c.getColumnIndexOrThrow(Media.DATE_ADDED)
            val modified = c.getColumnIndexOrThrow(Media.DATE_MODIFIED)
            val path = c.getColumnIndexOrThrow(Media.RELATIVE_PATH)
            val pending = c.getColumnIndexOrThrow(Media.IS_PENDING)
            while (c.moveToNext()) {
                val relativePath = c.getString(path)
                val displayName = c.getString(name)
                val isPending = c.getInt(pending) != 0
                // The provider's LIKE is the coarse filter; this is the rule.
                if (!isCandidate(relativePath, displayName, isPending)) continue
                candidates += Candidate(
                    handle = ContentUris.withAppendedId(COLLECTION, c.getLong(id)).toString(),
                    relativePath = relativePath,
                    displayName = displayName,
                    sizeBytes = c.getLong(size),
                    modifiedSeconds = c.getLong(modified),
                    addedSeconds = c.getLong(added),
                    pending = isPending,
                )
            }
        }
        candidates
    }

    override fun open(candidate: Candidate): InputStream =
        resolver.openInputStream(candidate.handle.toUri())
            ?: throw FileNotFoundException("No stream for ${candidate.displayName}")

    companion object {
        val COLLECTION: Uri = Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

        private val PROJECTION = arrayOf(
            Media._ID,
            Media.DISPLAY_NAME,
            Media.SIZE,
            Media.DATE_ADDED,
            Media.DATE_MODIFIED,
            Media.RELATIVE_PATH,
            Media.IS_PENDING,
        )
    }
}
