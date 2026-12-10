package io.github.jjsmackay.speakeasy.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The first-run backlog choice and the backlog date rule, from specs/recording-upload/spec.md. */
class BacklogTest {
    private val cutoff = NOW_SECONDS - 600

    /** Three recordings bulk-copied before the choice, so all carry the copy time. */
    private fun existing() = arrayOf(
        recording("18 Jan at 12_55.m4a", modifiedSeconds = cutoff - 100, addedSeconds = cutoff - 100),
        recording("19 Jan at 09_10.m4a", modifiedSeconds = cutoff - 100, addedSeconds = cutoff - 100),
        recording("20 Jan at 16_02.m4a", modifiedSeconds = cutoff - 100, addedSeconds = cutoff - 100),
    )

    private val afterChoice = recording("New idea.m4a", modifiedSeconds = cutoff + 60, addedSeconds = cutoff + 60)

    private fun engine(source: FakeSource, store: FakeStore, uploader: FakeUploader, backlog: Backlog) =
        SyncEngine(source, store, session(uploader, backlog), clock = { NOW_MILLIS })

    @Test
    fun nothingUploadsBeforeAChoice() = runBlocking {
        val source = FakeSource(*existing(), afterChoice)
        val store = FakeStore()
        val uploader = FakeUploader()

        val result = engine(source, store, uploader, Backlog.Unchosen).run(RunTrigger.MANUAL)

        assertEquals(StopReason.NO_BACKLOG_CHOICE, result.stop)
        assertTrue(uploader.sent.isEmpty())
        assertTrue(store.recordings.isEmpty())
        assertTrue(source.opens.isEmpty())
    }

    @Test
    fun uploadExistingSendsAllThreeWithoutLastModified() = runBlocking {
        val uploader = FakeUploader()

        engine(FakeSource(*existing()), FakeStore(), uploader, Backlog.UploadExisting(cutoff)).run(RunTrigger.BACKLOG)

        assertEquals(3, uploader.sent.size)
        uploader.sent.forEach { assertNull(it.displayName, it.fileLastModifiedMillis) }
    }

    @Test
    fun recordingAfterTheChoiceCarriesLastModified() = runBlocking {
        val uploader = FakeUploader()

        engine(FakeSource(afterChoice), FakeStore(), uploader, Backlog.UploadExisting(cutoff)).run(RunTrigger.MANUAL)

        assertEquals((cutoff + 60) * 1000, uploader.sent.single().fileLastModifiedMillis)
    }

    @Test
    fun skipExistingRecordsAllThreeAndUploadsOnlyALaterOne() = runBlocking {
        val files = existing()
        val source = FakeSource(*files)
        val store = FakeStore()
        val uploader = FakeUploader()
        val engine = engine(source, store, uploader, Backlog.SkipExisting(cutoff))

        assertEquals(3, engine.skipExisting(cutoff))
        files.forEach {
            val saved = store.recordings["Recordings/" to it.candidate.displayName]!!
            assertEquals(RecordingState.SKIPPED, saved.state)
            assertEquals(it.hash, saved.hash)
        }

        source.files += afterChoice
        engine.run(RunTrigger.MANUAL)

        assertEquals(listOf("New idea.m4a"), uploader.names)
        assertEquals((cutoff + 60) * 1000, uploader.sent.single().fileLastModifiedMillis)
    }

    @Test
    fun aRunBeforeTheSkipWorkerFinishesStillSkips() = runBlocking {
        val store = FakeStore()
        val uploader = FakeUploader()

        val result = engine(FakeSource(*existing()), store, uploader, Backlog.SkipExisting(cutoff)).run(RunTrigger.MANUAL)

        assertTrue(uploader.sent.isEmpty())
        assertEquals(3, result.counts.skipped)
        assertTrue(store.recordings.values.all { it.state == RecordingState.SKIPPED })
    }
}
