package io.github.jjsmackay.speakeasy.sync

import io.github.jjsmackay.speakeasy.speakr.UploadResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Held until ready" in specs/background-sync/spec.md, on the engine with fakes. */
class HeldUntilReadyTest {
    private val source = FakeSource(recording("a.m4a"))
    private val store = FakeStore()
    private val uploader = FakeUploader()
    private var savedAt: Long? = null
    private var audioGranted = true

    private fun engine(sessions: SessionProvider = session(uploader), now: Long = NOW_MILLIS) =
        SyncEngine(source, store, sessions, settingsSavedAt = { savedAt }, audioAccess = { audioGranted }, clock = { now })

    /** A run that stopped on [stop], finished a minute before [NOW_MILLIS]. */
    private fun lastRunStopped(stop: StopReason) = runBlocking {
        val id = store.startRun(RunTrigger.MANUAL, NOW_MILLIS - 61_000)
        store.finishRun(id, NOW_MILLIS - 60_000, RunCounts(), stop)
    }

    @Test
    fun notSetUpMakesNoRequest() = runBlocking {
        var opened = 0
        for (trigger in listOf(RunTrigger.NEW_AUDIO, RunTrigger.PERIODIC)) {
            val result = engine(sessions = { opened++; null }).run(trigger)
            assertEquals(StopReason.NOT_CONFIGURED, result.stop)
        }
        assertEquals(2, opened)
        assertTrue(uploader.sent.isEmpty())
        assertEquals(0, source.opens.size)
    }

    @Test
    fun missingPermissionHoldsTriggeredRunsAndRecordsNothing() = runBlocking {
        audioGranted = false
        var opened = 0
        for (trigger in RunTrigger.entries.filter { it.automatic }) {
            val result = engine(sessions = { opened++; session(uploader).open() }).run(trigger)
            assertTrue(trigger.name, result.held)
            assertNull(trigger.name, result.stop)
            assertEquals(NO_RUN, result.runId)
        }
        assertEquals(0, opened)
        assertTrue(uploader.sent.isEmpty())
        assertEquals(0, source.opens.size)
        // No empty run reaches Home's last-run line.
        assertTrue(store.runs.isEmpty())
    }

    @Test
    fun grantingThePermissionLiftsItsHold() = runBlocking {
        audioGranted = false
        assertTrue(engine().run(RunTrigger.NEW_AUDIO).held)

        audioGranted = true
        val result = engine().run(RunTrigger.NEW_AUDIO)

        assertFalse(result.held)
        assertEquals(listOf("a.m4a"), uploader.names)
        assertEquals(RunTrigger.NEW_AUDIO, store.runs.single().trigger)
    }

    @Test
    fun noBacklogChoiceUploadsNothing() = runBlocking {
        val result = engine(sessions = session(uploader, Backlog.Unchosen)).run(RunTrigger.NEW_AUDIO)
        assertEquals(StopReason.NO_BACKLOG_CHOICE, result.stop)
        assertTrue(uploader.sent.isEmpty())
    }

    @Test
    fun rejectedTokenHoldsTriggeredRunsUntilSettingsAreSaved() = runBlocking {
        savedAt = NOW_MILLIS - 3_600_000
        lastRunStopped(StopReason.AUTH_FAILED)

        for (trigger in RunTrigger.entries.filter { it.automatic }) {
            val result = engine().run(trigger)
            assertTrue(trigger.name, result.held)
            assertNull(trigger.name, result.stop)
            assertEquals(NO_RUN, result.runId)
        }
        assertTrue(uploader.sent.isEmpty())
        assertEquals(0, source.opens.size)
        // Held runs aren't recorded, so Home still shows the rejected token.
        assertEquals(StopReason.AUTH_FAILED, store.runs.single().stop)
    }

    @Test
    fun neverSavedCountsAsNotSavedSince() = runBlocking {
        savedAt = null
        lastRunStopped(StopReason.AUTH_FAILED)
        assertTrue(engine().run(RunTrigger.PERIODIC).held)
        assertTrue(uploader.sent.isEmpty())
    }

    @Test
    fun wrongUrlHoldsLikeARejectedToken() = runBlocking {
        lastRunStopped(StopReason.WRONG_URL)
        assertTrue(engine().run(RunTrigger.NEW_AUDIO).held)
        assertTrue(uploader.sent.isEmpty())
    }

    @Test
    fun savingSettingsLiftsTheHold() = runBlocking {
        lastRunStopped(StopReason.AUTH_FAILED)
        savedAt = NOW_MILLIS - 30_000

        val result = engine().run(RunTrigger.NEW_AUDIO)

        assertFalse(result.held)
        assertNull(result.stop)
        assertEquals(listOf("a.m4a"), uploader.names)
        assertEquals(RunTrigger.NEW_AUDIO, store.runs.last().trigger)
    }

    @Test
    fun theAutomaticTriggersAreTheTriggersAndTheirFollowUps() {
        assertEquals(
            setOf(RunTrigger.NEW_AUDIO, RunTrigger.PERIODIC, RunTrigger.SETTLE, RunTrigger.RATE_LIMIT, RunTrigger.BACKOFF),
            RunTrigger.entries.filter { it.automatic }.toSet(),
        )
    }

    @Test
    fun aRunTheUserStartsIsNotHeld() = runBlocking {
        lastRunStopped(StopReason.AUTH_FAILED)
        for (trigger in listOf(RunTrigger.MANUAL, RunTrigger.BACKLOG, RunTrigger.RETRY)) {
            assertFalse(trigger.name, engine().run(trigger).held)
        }
        assertEquals(listOf("a.m4a"), uploader.names)
    }

    @Test
    fun otherStopsDontHold() = runBlocking {
        lastRunStopped(StopReason.UNREACHABLE)
        val result = engine().run(RunTrigger.PERIODIC)
        assertFalse(result.held)
        assertEquals(listOf("a.m4a"), uploader.names)
    }

    @Test
    fun aRejectedTokenAgainKeepsTheHold() = runBlocking {
        lastRunStopped(StopReason.AUTH_FAILED)
        savedAt = NOW_MILLIS - 30_000
        val rejecting = FakeUploader(mutableListOf(UploadResult.AuthFailed))

        assertEquals(StopReason.AUTH_FAILED, engine(sessions = session(rejecting)).run(RunTrigger.NEW_AUDIO).stop)
        assertTrue(engine(sessions = session(rejecting), now = NOW_MILLIS + 60_000).run(RunTrigger.PERIODIC).held)
        assertEquals(1, rejecting.sent.size)
    }
}
