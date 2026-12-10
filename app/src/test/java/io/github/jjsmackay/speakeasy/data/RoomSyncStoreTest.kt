package io.github.jjsmackay.speakeasy.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.jjsmackay.speakeasy.sync.FinishedRun
import io.github.jjsmackay.speakeasy.sync.RecordingKey
import io.github.jjsmackay.speakeasy.sync.RecordingState
import io.github.jjsmackay.speakeasy.sync.RunCounts
import io.github.jjsmackay.speakeasy.sync.RunTrigger
import io.github.jjsmackay.speakeasy.sync.StopReason
import io.github.jjsmackay.speakeasy.sync.StoredRecording
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomSyncStoreTest {
    private lateinit var db: SyncDatabase
    private lateinit var store: RoomSyncStore

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), SyncDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = RoomSyncStore(db.dao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private val key = RecordingKey("Recordings/", "Standup.m4a", 1000, 1_765_400_000)

    private fun stored(
        key: RecordingKey = this.key,
        hash: String = "aa11",
        state: RecordingState = RecordingState.UPLOADED,
        speakrId: Long? = 123,
        errorCode: String? = null,
        at: Long = 1,
    ) = StoredRecording(key, hash, state, speakrId, errorCode, at)

    @Test
    fun handledOnlyWhenAllFourValuesMatch() = runBlocking {
        store.save(stored())
        assertTrue(store.isHandled(key))
        assertFalse(store.isHandled(key.copy(sizeBytes = 1001)))
        assertFalse(store.isHandled(key.copy(modifiedSeconds = 1_765_400_001)))
        assertFalse(store.isHandled(key.copy(displayName = "Other.m4a")))
        assertFalse(store.isHandled(key.copy(relativePath = "Recordings/Sub/")))
    }

    @Test
    fun changedFileReplacesItsRow() = runBlocking {
        store.save(stored())
        val changed = key.copy(sizeBytes = 2000)
        store.save(stored(key = changed, hash = "bb22", speakrId = 124))

        val rows = db.dao().recent(50).first()
        assertEquals(1, rows.size)
        assertEquals(changed, rows.single().key)
        assertEquals(124L, rows.single().speakrId)
    }

    @Test
    fun knownHashCountsUploadedDuplicateAndSkippedButNotRejected() = runBlocking {
        store.save(stored(key = key.copy(displayName = "u.m4a"), hash = "u", state = RecordingState.UPLOADED))
        store.save(stored(key = key.copy(displayName = "d.m4a"), hash = "d", state = RecordingState.DUPLICATE))
        store.save(stored(key = key.copy(displayName = "s.m4a"), hash = "s", state = RecordingState.SKIPPED))
        store.save(stored(key = key.copy(displayName = "r.m4a"), hash = "r", state = RecordingState.REJECTED))

        assertTrue(store.isKnownHash("u"))
        assertTrue(store.isKnownHash("d"))
        assertTrue(store.isKnownHash("s"))
        assertFalse(store.isKnownHash("r"))
        assertFalse(store.isKnownHash("never"))
    }

    @Test
    fun recentIsNewestFirstAndLimited() = runBlocking {
        for (i in 1..60) store.save(stored(key = key.copy(displayName = "$i.m4a", modifiedSeconds = i.toLong())))
        val recent = db.dao().recent(50).first()
        assertEquals(50, recent.size)
        assertEquals("60.m4a", recent.first().displayName)
        assertEquals("11.m4a", recent.last().displayName)
    }

    @Test
    fun clearRejectedRemovesOnlyARejectedRow() = runBlocking {
        store.save(stored(state = RecordingState.REJECTED, speakrId = null, errorCode = "audio_decode_failed"))
        store.save(stored(key = key.copy(displayName = "fine.m4a")))

        assertEquals(0, db.dao().clearRejected("Recordings/", "fine.m4a"))
        assertEquals(1, db.dao().clearRejected("Recordings/", "Standup.m4a"))
        assertFalse(store.isHandled(key))
        assertEquals(listOf("fine.m4a"), db.dao().recent(50).first().map { it.displayName })
    }

    @Test
    fun rejectedRowKeepsItsErrorCode() = runBlocking {
        store.save(stored(state = RecordingState.REJECTED, speakrId = null, errorCode = "empty_file"))
        val row = db.dao().recent(1).first().single()
        assertEquals(RecordingState.REJECTED, row.state)
        assertEquals("empty_file", row.errorCode)
        assertNull(row.speakrId)
    }

    @Test
    fun lastFinishedRunCarriesTriggerCountsAndStop() = runBlocking {
        assertNull(db.dao().lastFinishedRun().first())

        val first = store.startRun(RunTrigger.MANUAL, 1_000)
        store.finishRun(first, 2_000, RunCounts(uploaded = 2, waiting = 1), null)
        val second = store.startRun(RunTrigger.SETTLE, 3_000)
        store.finishRun(second, 4_000, RunCounts(uploaded = 1), StopReason.QUOTA_FULL)
        store.startRun(RunTrigger.MANUAL, 5_000)

        val last = db.dao().lastFinishedRun().first()!!
        assertEquals(second, last.id)
        assertEquals(RunTrigger.SETTLE, last.trigger)
        assertEquals(4_000L, last.finishedAtMillis)
        assertEquals(RunCounts(uploaded = 1), last.counts)
        assertEquals(StopReason.QUOTA_FULL, last.stopReason)
    }

    @Test
    fun lastFinishedRunForTheHoldCheck() = runBlocking {
        assertNull(store.lastFinishedRun())
        val auth = store.startRun(RunTrigger.NEW_AUDIO, 1_000)
        store.finishRun(auth, 2_000, RunCounts(), StopReason.AUTH_FAILED)
        store.startRun(RunTrigger.PERIODIC, 3_000)

        assertEquals(FinishedRun(2_000, StopReason.AUTH_FAILED), store.lastFinishedRun())
        assertEquals(RunTrigger.NEW_AUDIO, db.dao().lastFinishedRun().first()!!.trigger)
    }
}
