package io.github.jjsmackay.speakeasy.home

import android.os.Looper
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.jjsmackay.speakeasy.RegisterComposeHost
import io.github.jjsmackay.speakeasy.formatLocalTime
import io.github.jjsmackay.speakeasy.settings.ConnectionStatus
import io.github.jjsmackay.speakeasy.settings.SpeakrSettings
import io.github.jjsmackay.speakeasy.settings.TokenState
import io.github.jjsmackay.speakeasy.sync.Backlog
import io.github.jjsmackay.speakeasy.sync.Candidate
import io.github.jjsmackay.speakeasy.sync.NOW_MILLIS
import io.github.jjsmackay.speakeasy.sync.NOW_SECONDS
import io.github.jjsmackay.speakeasy.sync.RecordingKey
import io.github.jjsmackay.speakeasy.sync.RecordingState
import io.github.jjsmackay.speakeasy.sync.RunCounts
import io.github.jjsmackay.speakeasy.sync.RunTrigger
import io.github.jjsmackay.speakeasy.sync.StopReason
import io.github.jjsmackay.speakeasy.sync.StoredRecording
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Drives [HomeViewModel] with a fake repository and renders [HomeContent], one test per scenario in specs/sync-status/spec.md. */
@RunWith(RobolectricTestRunner::class)
class HomeViewModelTest {
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RegisterComposeHost()).around(compose)

    class FakeRepository : HomeRepository {
        override val settings = MutableStateFlow(SpeakrSettings())
        override val recent = MutableStateFlow<List<StoredRecording>>(emptyList())
        override val lastRun = MutableStateFlow<RunSummary?>(null)
        override val activity = MutableStateFlow(SyncActivity.IDLE)
        var connection: ConnectionStatus = ConnectionStatus.Ready
        var onPhone: List<Candidate> = emptyList()
        var syncRequests = 0
        val backlogAnswers = mutableListOf<Boolean>()
        val retried = mutableListOf<RecordingKey>()

        override suspend fun checkConnection() = connection

        override suspend fun candidates() = onPhone

        override suspend fun syncNow() {
            syncRequests++
        }

        override suspend fun chooseBacklog(upload: Boolean) {
            backlogAnswers += upload
        }

        override suspend fun retry(key: RecordingKey) {
            retried += key
            recent.value = recent.value.filterNot { it.key == key }
            syncRequests++
        }
    }

    private val repo = FakeRepository()

    private fun configured(backlog: Backlog = Backlog.UploadExisting(0)) {
        repo.settings.value = SpeakrSettings(url = "https://speakr.example.com", tokenState = TokenState.SET, backlog = backlog)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun viewModel(): HomeViewModel = HomeViewModel(repo, clock = { NOW_MILLIS }).also { idle() }

    private fun show(vm: HomeViewModel, onOpenSettings: () -> Unit = {}) {
        compose.setContent {
            val state by vm.state.collectAsState()
            HomeContent(state, onOpenSettings, {}, vm::syncNow, vm::chooseBacklog, vm::retry)
        }
    }

    /** Scrolls the lazy list to the text first, since rows off screen aren't composed. */
    private fun assertShown(text: String, substring: Boolean = false) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text, substring = substring))
        compose.onNodeWithText(text, substring = substring).assertExists()
    }

    private fun candidate(name: String, modified: Long = NOW_SECONDS - 3600) =
        Candidate("content://media/external/audio/media/${name.hashCode()}", "Recordings/", name, 10, modified, modified)

    private fun stored(c: Candidate, state: RecordingState, id: Long? = null, code: String? = null) =
        StoredRecording(c.key, "hash-${c.displayName}", state, id, code, NOW_MILLIS)

    // Home screen

    @Test
    fun notSetUpOffersSettings() {
        val vm = viewModel()
        assertEquals(ConnectionStatus.NotConfigured, vm.state.value.connection)
        assertFalse(vm.state.value.canSync)

        var opened = false
        show(vm) { opened = true }
        assertShown("Speakr isn't set up yet.")
        compose.onNodeWithText("Set up Speakr").performClick()
        assertTrue(opened)
    }

    @Test
    fun configuredChecksTheConnection() {
        configured()
        repo.connection = ConnectionStatus.Rejected
        val vm = viewModel()
        assertEquals(ConnectionStatus.Rejected, vm.state.value.connection)
    }

    @Test
    fun backlogQuestionOnceReadyAndUnanswered() {
        configured(Backlog.Unchosen)
        val vm = viewModel()
        assertTrue(vm.state.value.askBacklog)
        assertFalse(vm.state.value.canSync)

        show(vm)
        assertShown("Recordings already on this phone")
        compose.onNodeWithText("Skip them").performClick()
        idle()
        assertEquals(listOf(false), repo.backlogAnswers)
    }

    @Test
    fun noBacklogQuestionUntilTheConnectionIsReady() {
        configured(Backlog.Unchosen)
        repo.connection = ConnectionStatus.Rejected
        assertFalse(viewModel().state.value.askBacklog)
    }

    // Last run

    @Test
    fun runStoppedByTheServerSaysQuotaFullAndWhen() {
        configured()
        val finished = 1_765_400_000_000L
        repo.lastRun.value = RunSummary(finished, RunTrigger.SETTLE, RunCounts(uploaded = 1), StopReason.QUOTA_FULL)
        val vm = viewModel()

        show(vm)
        assertShown("Stopped: Speakr's storage quota is full. Speakeasy will try again later.")
        val time = formatLocalTime(Instant.ofEpochMilli(finished))
        assertShown("$time, started automatically")
    }

    @Test
    fun startedByHand() {
        configured()
        repo.lastRun.value = RunSummary(NOW_MILLIS, RunTrigger.MANUAL, RunCounts(uploaded = 2, waiting = 1), null)
        val vm = viewModel()

        show(vm)
        assertShown("started manually", substring = true)
        assertShown("Uploaded 2, duplicates 0, rejected 0, skipped 0, waiting 1.")
    }

    @Test
    fun lastRunNamesEachTrigger() {
        configured()
        val expected = mapOf(
            RunTrigger.MANUAL to "started manually",
            RunTrigger.BACKLOG to "started to upload existing recordings",
            RunTrigger.RETRY to "started by a retry",
            RunTrigger.BACKOFF to "started by an automatic retry",
            RunTrigger.NEW_AUDIO to "started by a new recording",
            RunTrigger.PERIODIC to "started by the hourly check",
            RunTrigger.SETTLE to "started automatically",
            RunTrigger.RATE_LIMIT to "started automatically",
        )
        assertEquals(RunTrigger.entries.toSet(), expected.keys)
        val vm = viewModel()
        show(vm)
        val time = formatLocalTime(Instant.ofEpochMilli(NOW_MILLIS))
        for ((trigger, label) in expected) {
            repo.lastRun.value = RunSummary(NOW_MILLIS, trigger, RunCounts(), null)
            idle()
            assertEquals(trigger, vm.state.value.lastRun?.trigger)
            assertShown("$time, $label")
        }
    }

    @Test
    fun tokenRejectedRunSaysSo() {
        configured()
        repo.lastRun.value = RunSummary(NOW_MILLIS, RunTrigger.MANUAL, RunCounts(), StopReason.AUTH_FAILED)
        show(viewModel())
        assertShown("Speakr rejected the token", substring = true)
    }

    // Recent recordings

    @Test
    fun mixedStates() {
        configured()
        val uploaded = candidate("Standup.m4a", NOW_SECONDS - 300)
        val rejected = candidate("Broken.m4a", NOW_SECONDS - 200)
        val waiting = candidate("Still going.m4a", NOW_SECONDS - 5)
        val notYet = candidate("Queued.m4a", NOW_SECONDS - 100)
        val skipped = candidate("Old.m4a", NOW_SECONDS - 9000)
        val duplicate = candidate("Old copy.m4a", NOW_SECONDS - 8000)
        repo.onPhone = listOf(uploaded, rejected, waiting, notYet, skipped, duplicate)
        repo.recent.value = listOf(
            stored(uploaded, RecordingState.UPLOADED, id = 123),
            stored(rejected, RecordingState.REJECTED, code = "empty_file"),
            stored(skipped, RecordingState.SKIPPED),
            stored(duplicate, RecordingState.DUPLICATE),
        )
        val vm = viewModel()

        assertEquals(
            listOf(
                ItemStatus.Waiting,
                ItemStatus.NotYetUploaded,
                ItemStatus.Rejected("empty_file"),
                ItemStatus.Uploaded(123),
                ItemStatus.Duplicate,
                ItemStatus.Skipped,
            ),
            vm.state.value.recordings.map { it.status },
        )

        show(vm)
        assertShown("Uploaded #123")
        assertShown("Rejected: empty_file")
        assertShown("Waiting for the file to settle")
        assertShown("Not yet uploaded")
    }

    @Test
    fun aChangedFileIsNotYetUploaded() {
        val before = candidate("a.m4a", NOW_SECONDS - 3600)
        val after = before.copy(sizeBytes = 20, modifiedSeconds = NOW_SECONDS - 60)
        val items = recordingItems(listOf(after), listOf(stored(before, RecordingState.UPLOADED, id = 1)), NOW_MILLIS)
        assertEquals(listOf(ItemStatus.NotYetUploaded), items.map { it.status })
    }

    @Test
    fun atMostFiftyNewestFirst() {
        val phone = (1..60).map { candidate("$it.m4a", NOW_SECONDS - 10_000 + it) }
        val items = recordingItems(phone, emptyList(), NOW_MILLIS)
        assertEquals(50, items.size)
        assertEquals("60.m4a", items.first().key.displayName)
    }

    // Sync now

    @Test
    fun syncNowRequestsASyncAndShowsItRunning() {
        configured()
        val vm = viewModel()
        show(vm)

        compose.onNodeWithText("Sync now").performClick()
        idle()
        assertEquals(1, repo.syncRequests)

        repo.activity.value = SyncActivity.RUNNING
        idle()
        assertEquals(SyncActivity.RUNNING, vm.state.value.activity)
    }

    @Test
    fun runningSyncShowsSyncing() {
        configured()
        repo.activity.value = SyncActivity.RUNNING
        show(viewModel())
        assertShown("Syncing…")
    }

    @Test
    fun syncNowDoesNothingBeforeTheBacklogChoice() {
        configured(Backlog.Unchosen)
        val vm = viewModel()
        vm.syncNow()
        idle()
        assertEquals(0, repo.syncRequests)
    }

    // Retry a rejected recording

    @Test
    fun retryClearsTheRejectionAndRequestsASync() {
        configured()
        val broken = candidate("Broken.m4a")
        repo.onPhone = listOf(broken)
        repo.recent.value = listOf(stored(broken, RecordingState.REJECTED, code = "audio_decode_failed"))
        val vm = viewModel()
        show(vm)

        assertShown("Retry")
        compose.onNodeWithText("Retry").performClick()
        idle()

        assertEquals(listOf(broken.key), repo.retried)
        assertEquals(1, repo.syncRequests)
        assertEquals(ItemStatus.NotYetUploaded, vm.state.value.recordings.single().status)
    }
}
