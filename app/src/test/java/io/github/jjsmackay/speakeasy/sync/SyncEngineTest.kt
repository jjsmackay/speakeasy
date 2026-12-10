package io.github.jjsmackay.speakeasy.sync

import io.github.jjsmackay.speakeasy.speakr.UnreachableReason
import io.github.jjsmackay.speakeasy.speakr.UploadResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One test per scenario in specs/recording-upload/spec.md, "Candidate recordings" to "Run-stopping failures". */
class SyncEngineTest {
    private fun engine(
        source: FakeSource,
        store: FakeStore,
        sessions: SessionProvider,
        now: Long = NOW_MILLIS,
    ) = SyncEngine(source, store, sessions, clock = { now })

    // Candidate recordings

    @Test
    fun recorderCopyIsConsidered() = runBlocking {
        val source = FakeSource(recording("Meeting notes.m4a"))
        val uploader = FakeUploader()
        engine(source, FakeStore(), session(uploader)).run(RunTrigger.MANUAL)
        assertEquals(listOf("Meeting notes.m4a"), uploader.names)
    }

    @Test
    fun otherAudioIsIgnored() = runBlocking {
        val source = FakeSource(
            recording("song.m4a", path = "Music/"),
            recording("clip.wav"),
            recording("Pending.m4a", pending = true),
            recording("Loud.M4A"),
        )
        val uploader = FakeUploader()
        engine(source, FakeStore(), session(uploader)).run(RunTrigger.MANUAL)
        assertEquals(listOf("Loud.M4A"), uploader.names)
        assertNull(source.opens["song.m4a"])
        assertNull(source.opens["clip.wav"])
    }

    @Test
    fun candidateFilter() {
        assertTrue(isCandidate("Recordings/", "a.m4a", pending = false))
        assertTrue(isCandidate("Recordings/Sub/", "a.M4a", pending = false))
        assertFalse(isCandidate("Recordings/", "a.m4a", pending = true))
        assertFalse(isCandidate("Music/", "a.m4a", pending = false))
        assertFalse(isCandidate("Recordings/", "a.wav", pending = false))
        assertFalse(isCandidate(null, "a.m4a", pending = false))
        assertFalse(isCandidate("Recordings/", null, pending = false))
    }

    // Handled files are skipped

    @Test
    fun alreadyUploadedIsNotHashedOrUploadedAgain() = runBlocking {
        val source = FakeSource(recording("a.m4a"))
        val store = FakeStore()
        val uploader = FakeUploader()
        engine(source, store, session(uploader)).run(RunTrigger.MANUAL)
        source.opens.clear()

        val second = engine(source, store, session(uploader)).run(RunTrigger.MANUAL)

        assertEquals(1, uploader.sent.size)
        assertNull(source.opens["a.m4a"])
        assertEquals(RunCounts(), second.counts)
    }

    @Test
    fun changedFileIsANewCandidate() = runBlocking {
        val source = FakeSource(recording("a.m4a", content = "first take"))
        val store = FakeStore()
        val uploader = FakeUploader()
        engine(source, store, session(uploader)).run(RunTrigger.MANUAL)
        source.files[0] = recording("a.m4a", content = "first take, longer", modifiedSeconds = NOW_SECONDS - 60)

        engine(source, store, session(uploader)).run(RunTrigger.MANUAL)

        assertEquals(2, uploader.sent.size)
        assertEquals(source.files[0].candidate.key, store.recordings["Recordings/" to "a.m4a"]?.key)
    }

    // Settle before upload

    @Test
    fun fileStillBeingWrittenWaits() = runBlocking {
        val source = FakeSource(recording("new.m4a", modifiedSeconds = NOW_SECONDS - 5))
        val store = FakeStore()
        val uploader = FakeUploader()

        val result = engine(source, store, session(uploader)).run(RunTrigger.MANUAL)

        assertEquals(1, result.counts.waiting)
        assertNull(result.stop)
        assertTrue(uploader.sent.isEmpty())
        assertNull(source.opens["new.m4a"])
        assertNull(store.stateOf("new.m4a"))

        // Thirty seconds later it has settled.
        engine(source, store, session(uploader), now = NOW_MILLIS + 30_000).run(RunTrigger.SETTLE)
        assertEquals(listOf("new.m4a"), uploader.names)
    }

    // Content dedupe

    @Test
    fun renamedCopyIsADuplicate() = runBlocking {
        val source = FakeSource(recording("a.m4a", content = "same audio"))
        val store = FakeStore()
        val uploader = FakeUploader()
        engine(source, store, session(uploader)).run(RunTrigger.MANUAL)
        source.files += recording("a (1).m4a", content = "same audio")

        val result = engine(source, store, session(uploader)).run(RunTrigger.MANUAL)

        assertEquals(1, uploader.sent.size)
        assertEquals(1, result.counts.duplicate)
        assertEquals(RecordingState.DUPLICATE, store.stateOf("a (1).m4a"))
        assertEquals(source.files[0].hash, store.recordings["Recordings/" to "a (1).m4a"]?.hash)
    }

    @Test
    fun skippedHashAlsoDedupes() = runBlocking {
        val store = FakeStore()
        val old = recording("old.m4a", content = "old audio")
        store.save(StoredRecording(old.candidate.key, old.hash, RecordingState.SKIPPED, updatedAtMillis = 0))
        val source = FakeSource(old, recording("copy.m4a", content = "old audio"))
        val uploader = FakeUploader()

        engine(source, store, session(uploader)).run(RunTrigger.MANUAL)

        assertTrue(uploader.sent.isEmpty())
        assertEquals(RecordingState.DUPLICATE, store.stateOf("copy.m4a"))
    }

    // Upload request

    @Test
    fun uploadCarriesHashTimeTagAndFolderFromSettings() = runBlocking {
        val file = recording(
            "Standup.m4a",
            modifiedSeconds = 1_765_400_000,
            addedSeconds = 1_765_400_000,
        )
        val uploader = FakeUploader()
        engine(FakeSource(file), FakeStore(), session(uploader, tagId = 7, backlog = Backlog.UploadExisting(0)))
            .run(RunTrigger.MANUAL)

        val sent = uploader.sent.single()
        assertEquals("Standup.m4a", sent.displayName)
        assertEquals(file.hash, sent.sha256)
        assertEquals(1_765_400_000_000L, sent.fileLastModifiedMillis)
        assertEquals(7L, sent.tagId)
        assertNull(sent.folderId)
        assertArrayEquals(file.bytes, uploader.sentBytes.single())
    }

    // Accepted uploads

    @Test
    fun replayIsRecordedAsUploadedWithItsId() = runBlocking {
        val store = FakeStore()
        val file = recording("a.m4a")
        val uploader = FakeUploader(mutableListOf(UploadResult.Accepted(123, replay = true)))

        val result = engine(FakeSource(file), store, session(uploader)).run(RunTrigger.MANUAL)

        val saved = store.recordings["Recordings/" to "a.m4a"]!!
        assertEquals(RecordingState.UPLOADED, saved.state)
        assertEquals(123L, saved.speakrId)
        assertEquals(file.hash, saved.hash)
        assertEquals(1, result.counts.uploaded)
    }

    // Rejected files

    @Test
    fun rejectedFileIsMarkedAndTheRunMovesOn() = runBlocking {
        val store = FakeStore()
        val source = FakeSource(
            recording("damaged.m4a", modifiedSeconds = NOW_SECONDS - 200),
            recording("fine.m4a", modifiedSeconds = NOW_SECONDS - 100),
        )
        val uploader = FakeUploader(mutableListOf(UploadResult.Rejected("audio_decode_failed")))

        val result = engine(source, store, session(uploader)).run(RunTrigger.MANUAL)

        assertEquals(listOf("damaged.m4a", "fine.m4a"), uploader.names)
        val damaged = store.recordings["Recordings/" to "damaged.m4a"]!!
        assertEquals(RecordingState.REJECTED, damaged.state)
        assertEquals("audio_decode_failed", damaged.errorCode)
        assertEquals(RecordingState.UPLOADED, store.stateOf("fine.m4a"))
        assertEquals(RunCounts(uploaded = 1, rejected = 1), result.counts)
        assertNull(result.stop)

        // Not retried automatically.
        engine(source, store, session(uploader)).run(RunTrigger.MANUAL)
        assertEquals(2, uploader.sent.size)
    }

    // Run-stopping failures

    private fun assertStops(answer: UploadResult, reason: StopReason): RunResult = runBlocking {
        val store = FakeStore()
        val source = FakeSource(
            recording("first.m4a", modifiedSeconds = NOW_SECONDS - 200),
            recording("second.m4a", modifiedSeconds = NOW_SECONDS - 100),
        )
        val uploader = FakeUploader(mutableListOf(answer))

        val result = engine(source, store, session(uploader)).run(RunTrigger.MANUAL)

        assertEquals(reason, result.stop)
        assertEquals(listOf("first.m4a"), uploader.names)
        assertTrue(store.recordings.isEmpty())
        assertEquals(reason, store.runs.single().stop)
        result
    }

    @Test
    fun serverDownStopsTheRun() {
        assertStops(UploadResult.Transient(unreachable = UnreachableReason.CONNECTION_REFUSED), StopReason.UNREACHABLE)
    }

    @Test
    fun serverErrorStopsTheRun() {
        assertStops(UploadResult.Transient(httpCode = 502), StopReason.SERVER_ERROR)
    }

    @Test
    fun rateLimitStopsTheRunWithRetryAfter() {
        val result = assertStops(UploadResult.RateLimited(120), StopReason.RATE_LIMITED)
        assertEquals(120L, result.retryAfterSeconds)
    }

    @Test
    fun tokenRevokedStopsTheRun() {
        assertStops(UploadResult.AuthFailed, StopReason.AUTH_FAILED)
    }

    @Test
    fun wrongUrlStopsTheRun() {
        assertStops(UploadResult.WrongUrl(404), StopReason.WRONG_URL)
    }

    @Test
    fun storageFullStopsTheRun() {
        assertStops(UploadResult.QuotaFull, StopReason.QUOTA_FULL)
    }

    @Test
    fun failedFileIsUploadedOnTheNextRun() = runBlocking {
        val store = FakeStore()
        val source = FakeSource(recording("a.m4a"))
        val uploader = FakeUploader(mutableListOf(UploadResult.Transient(httpCode = 503)))
        engine(source, store, session(uploader)).run(RunTrigger.MANUAL)

        engine(source, store, session(uploader)).run(RunTrigger.MANUAL)

        assertEquals(2, uploader.sent.size)
        assertEquals(RecordingState.UPLOADED, store.stateOf("a.m4a"))
    }

    // Supporting rules

    @Test
    fun notConfiguredStopsBeforeListing() = runBlocking {
        val source = FakeSource(recording("a.m4a"))
        val result = engine(source, FakeStore(), { null }).run(RunTrigger.MANUAL)
        assertEquals(StopReason.NOT_CONFIGURED, result.stop)
        assertTrue(source.opens.isEmpty())
    }

    @Test
    fun unreadableFileStaysUnhandled() = runBlocking {
        val gone = recording("gone.m4a")
        val source = FakeSource(gone)
        source.files.clear()
        val listing = object : RecordingSource by source {
            override suspend fun list() = listOf(gone.candidate)
        }
        val store = FakeStore()
        val uploader = FakeUploader()

        val result = SyncEngine(listing, store, session(uploader), clock = { NOW_MILLIS }).run(RunTrigger.MANUAL)

        assertNull(result.stop)
        assertTrue(uploader.sent.isEmpty())
        assertTrue(store.recordings.isEmpty())
    }

    @Test
    fun fileUnreadableDuringUploadStaysUnhandledAndTheRunMovesOn() = runBlocking {
        val store = FakeStore()
        val source = FakeSource(
            recording("deleted.m4a", modifiedSeconds = NOW_SECONDS - 200),
            recording("fine.m4a", modifiedSeconds = NOW_SECONDS - 100),
        )
        val uploader = FakeUploader(mutableListOf(UploadResult.SourceUnreadable))

        val result = engine(source, store, session(uploader)).run(RunTrigger.MANUAL)

        assertNull(result.stop)
        assertEquals(listOf("deleted.m4a", "fine.m4a"), uploader.names)
        assertNull(store.stateOf("deleted.m4a"))
        assertEquals(RecordingState.UPLOADED, store.stateOf("fine.m4a"))
        assertEquals(RunCounts(uploaded = 1), result.counts)
    }

    @Test
    fun unexpectedExceptionStillFinishesTheRun() = runBlocking {
        val store = FakeStore()
        val source = FakeSource(
            recording("first.m4a", modifiedSeconds = NOW_SECONDS - 200),
            recording("second.m4a", modifiedSeconds = NOW_SECONDS - 100),
        )
        var calls = 0
        val uploader = Uploader {
            if (calls++ == 0) UploadResult.Accepted(1, replay = false) else throw IllegalStateException("bug")
        }

        val result = engine(source, store, session(uploader)).run(RunTrigger.MANUAL)

        assertEquals(StopReason.FAILED, result.stop)
        val run = store.runs.single()
        assertEquals(NOW_MILLIS, run.finishedAt)
        assertEquals(StopReason.FAILED, run.stop)
        assertEquals(RunCounts(uploaded = 1), run.counts)
        assertNull(store.stateOf("second.m4a"))
    }

    @Test
    fun cancelledRunIsFinishedAsInterrupted() = runBlocking {
        val store = FakeStore()
        val started = CompletableDeferred<Unit>()
        val uploader = Uploader {
            started.complete(Unit)
            awaitCancellation()
        }
        val job = launch(Dispatchers.Default) {
            engine(FakeSource(recording("a.m4a")), store, session(uploader)).run(RunTrigger.MANUAL)
        }
        started.await()
        job.cancelAndJoin()

        val run = store.runs.single()
        assertEquals(NOW_MILLIS, run.finishedAt)
        assertEquals(StopReason.INTERRUPTED, run.stop)
    }

    @Test
    fun runIsRecordedWithTriggerAndCounts() = runBlocking {
        val store = FakeStore()
        engine(FakeSource(recording("a.m4a")), store, session(FakeUploader())).run(RunTrigger.MANUAL)
        val run = store.runs.single()
        assertEquals(RunTrigger.MANUAL, run.trigger)
        assertEquals(RunCounts(uploaded = 1), run.counts)
        assertEquals(NOW_MILLIS, run.finishedAt)
    }
}
