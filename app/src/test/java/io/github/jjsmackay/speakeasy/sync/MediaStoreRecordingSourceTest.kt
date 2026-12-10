package io.github.jjsmackay.speakeasy.sync

import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MediaStoreRecordingSourceTest {
    @get:Rule
    val folder = TemporaryFolder()

    /**
     * Stands in for MediaStore: returns every row it holds, ignoring the selection, so the
     * source's own filter is what's tested. Records the query arguments it was given.
     */
    class FakeMediaProvider : ContentProvider() {
        val rows = mutableListOf<Array<Any?>>()
        val files = mutableMapOf<Long, File>()
        var lastArgs: Bundle? = null

        override fun onCreate() = true

        override fun query(uri: Uri, projection: Array<String>?, queryArgs: Bundle?, cancel: CancellationSignal?): Cursor {
            lastArgs = queryArgs
            val columns = projection ?: COLUMNS
            return MatrixCursor(columns).apply {
                rows.forEach { row -> addRow(columns.map { row[COLUMNS.indexOf(it)] }) }
            }
        }

        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor =
            query(uri, p, null as Bundle?, null)

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            check(mode == "r") { "Opened for writing: $mode" }
            val file = files[uri.lastPathSegment!!.toLong()] ?: throw FileNotFoundException(uri.toString())
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("read only")

        override fun delete(uri: Uri, s: String?, a: Array<String>?): Int = error("read only")

        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?): Int = error("read only")

        companion object {
            val COLUMNS = arrayOf(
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

    private lateinit var provider: FakeMediaProvider
    private lateinit var source: MediaStoreRecordingSource

    @Before
    fun setUp() {
        provider = Robolectric.setupContentProvider(FakeMediaProvider::class.java, MediaStore.AUTHORITY)
        source = MediaStoreRecordingSource(ApplicationProvider.getApplicationContext<Application>().contentResolver)
    }

    private fun row(id: Long, name: String?, path: String?, pending: Int = 0, size: Long = 10) {
        provider.rows += arrayOf(id, name, size, 1_765_000_000L, 1_765_000_100L, path, pending)
    }

    @Test
    fun listsOnlySettledRecorderCopies() = runBlocking {
        row(1, "Meeting notes.m4a", "Recordings/")
        row(2, "song.m4a", "Music/")
        row(3, "clip.wav", "Recordings/")
        row(4, "Writing.m4a", "Recordings/", pending = 1)
        row(5, "LOUD.M4A", "Recordings/")
        row(6, null, "Recordings/")

        val listed = source.list()

        assertEquals(listOf("Meeting notes.m4a", "LOUD.M4A"), listed.map { it.displayName })
        val first = listed.first()
        assertEquals("content://media/external/audio/media/1", first.handle)
        assertEquals("Recordings/", first.relativePath)
        assertEquals(10L, first.sizeBytes)
        assertEquals(1_765_000_000L, first.addedSeconds)
        assertEquals(1_765_000_100L, first.modifiedSeconds)
    }

    @Test
    fun asksForRecordingsOnlyAndExcludesPending() = runBlocking {
        source.list()
        val args = provider.lastArgs!!
        assertEquals(MediaStore.MATCH_EXCLUDE, args.getInt(MediaStore.QUERY_ARG_MATCH_PENDING))
        assertEquals(
            listOf("Recordings/%", "%.m4a"),
            args.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)?.toList(),
        )
    }

    @Test
    fun hashesFromTheContentUri() = runBlocking {
        val file = folder.newFile("a.m4a").apply { writeText("made-up audio") }
        row(9, "a.m4a", "Recordings/", size = file.length())
        provider.files[9] = file

        val candidate = source.list().single()
        val hash = source.open(candidate).use { sha256Hex(it) }

        assertEquals(sha256Hex(file.inputStream()), hash)
        assertEquals("made-up audio", file.readText())
    }

    @Test
    fun missingFileThrowsSoTheEngineLeavesItUnhandled() = runBlocking {
        row(9, "gone.m4a", "Recordings/")
        val candidate = source.list().single()
        val thrown = runCatching { source.open(candidate) }.exceptionOrNull()
        assertEquals(FileNotFoundException::class.java, thrown?.javaClass)
    }
}
