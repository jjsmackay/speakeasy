package io.github.jjsmackay.speakeasy.sync

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import io.github.jjsmackay.speakeasy.speakr.UnreachableReason
import io.github.jjsmackay.speakeasy.speakr.UploadResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncWorkerTest {
    private lateinit var context: Context
    private lateinit var workManager: WorkManager
    private var wifiOnly = false
    private lateinit var scheduler: SyncScheduler
    private val source = FakeSource()
    private val store = FakeStore()

    /** What work WorkManager itself runs gets; tests that let it run set this first. */
    private var workerDeps: SyncDeps? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setExecutor(SynchronousExecutor())
                .setWorkerFactory(
                    object : WorkerFactory() {
                        override fun createWorker(c: Context, name: String, params: WorkerParameters) =
                            factory(workerDeps).createWorker(c, name, params)
                    },
                )
                .build(),
        )
        workManager = WorkManager.getInstance(context)
        scheduler = SyncScheduler(workManager) { wifiOnly }
    }

    private fun deps(uploader: Uploader, backlog: Backlog = Backlog.UploadExisting(0), now: Long = NOW_MILLIS) =
        SyncDeps(SyncEngine(source, store, session(uploader, backlog), clock = { now }), scheduler)

    private fun factory(deps: SyncDeps?) = object : WorkerFactory() {
        override fun createWorker(appContext: Context, workerClassName: String, params: WorkerParameters): ListenableWorker? =
            if (deps == null) null else when (workerClassName) {
                SyncWorker::class.java.name -> SyncWorker(appContext, params) { deps }
                SkipWorker::class.java.name -> SkipWorker(appContext, params) { deps }
                else -> null
            }
    }

    private fun runSync(deps: SyncDeps, trigger: RunTrigger = RunTrigger.MANUAL): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<SyncWorker>(context)
            .setWorkerFactory(factory(deps))
            .setInputData(workDataOf(SyncWorker.KEY_TRIGGER to trigger.name))
            .build()
            .doWork()
    }

    private fun unique(name: String): List<WorkInfo> = workManager.getWorkInfosForUniqueWork(name).get()

    private fun failing(result: UploadResult) = FakeUploader(mutableListOf(result))

    // Result mapping, one per stop reason

    @Test
    fun completedRunSucceeds() {
        source.files += recording("a.m4a")
        assertEquals(ListenableWorker.Result.success(), runSync(deps(FakeUploader())))
        assertTrue(unique(SyncWorkNames.SETTLE).isEmpty())
        assertEquals(RunTrigger.MANUAL, store.runs.single().trigger)
    }

    @Test
    fun waitingFilesScheduleASettleRunIn30Seconds() {
        source.files += recording("new.m4a", modifiedSeconds = NOW_SECONDS - 5)
        assertEquals(ListenableWorker.Result.success(), runSync(deps(FakeUploader())))
        val settle = unique(SyncWorkNames.SETTLE).single()
        assertEquals(30_000L, settle.initialDelayMillis)
        assertTrue(SyncWorkNames.TAG in settle.tags)
    }

    @Test
    fun unreachableRetriesWithBackoff() {
        source.files += recording("a.m4a")
        val result = runSync(deps(failing(UploadResult.Transient(unreachable = UnreachableReason.TIMED_OUT))))
        assertEquals(ListenableWorker.Result.retry(), result)
    }

    @Test
    fun serverErrorRetriesWithBackoff() {
        source.files += recording("a.m4a")
        assertEquals(ListenableWorker.Result.retry(), runSync(deps(failing(UploadResult.Transient(httpCode = 503)))))
    }

    @Test
    fun quotaFullRetriesWithBackoff() {
        source.files += recording("a.m4a")
        assertEquals(ListenableWorker.Result.retry(), runSync(deps(failing(UploadResult.QuotaFull))))
    }

    @Test
    fun rateLimitWaitsForRetryAfter() {
        source.files += recording("a.m4a")
        assertEquals(ListenableWorker.Result.success(), runSync(deps(failing(UploadResult.RateLimited(120)))))
        val later = unique(SyncWorkNames.LATER).single()
        assertEquals(120_000L, later.initialDelayMillis)
    }

    @Test
    fun authFailureStopsWithoutRetry() {
        source.files += recording("a.m4a")
        assertEquals(ListenableWorker.Result.failure(), runSync(deps(failing(UploadResult.AuthFailed))))
        assertTrue(unique(SyncWorkNames.SETTLE).isEmpty())
        assertTrue(unique(SyncWorkNames.LATER).isEmpty())
    }

    @Test
    fun wrongUrlStopsWithoutRetry() = runBlocking {
        scheduler.scheduleSettle()
        source.files += recording("a.m4a")
        assertEquals(ListenableWorker.Result.failure(), runSync(deps(failing(UploadResult.WrongUrl(404)))))
        assertEquals(WorkInfo.State.CANCELLED, unique(SyncWorkNames.SETTLE).single().state)
    }

    @Test
    fun authFailureCancelsQueuedFollowUps() = runBlocking {
        scheduler.scheduleSettle()
        scheduler.scheduleAfter(120)
        wifiOnly = true // keeps the requested sync queued
        scheduler.syncNow()
        source.files += recording("a.m4a")

        assertEquals(ListenableWorker.Result.failure(), runSync(deps(failing(UploadResult.AuthFailed))))

        for (name in listOf(SyncWorkNames.SETTLE, SyncWorkNames.LATER, SyncWorkNames.SYNC)) {
            assertEquals(name, WorkInfo.State.CANCELLED, unique(name).single().state)
        }
    }

    @Test
    fun notConfiguredDoesNothing() = runBlocking {
        source.files += recording("a.m4a")
        val deps = SyncDeps(SyncEngine(source, store, { null }, clock = { NOW_MILLIS }), scheduler)
        assertEquals(ListenableWorker.Result.success(), runSync(deps))
        assertEquals(StopReason.NOT_CONFIGURED, store.runs.single().stop)
    }

    @Test
    fun noBacklogChoiceUploadsNothing() {
        source.files += recording("a.m4a")
        val uploader = FakeUploader()
        assertEquals(ListenableWorker.Result.success(), runSync(deps(uploader, Backlog.Unchosen)))
        assertTrue(uploader.sent.isEmpty())
        assertEquals(StopReason.NO_BACKLOG_CHOICE, store.runs.single().stop)
    }

    @Test
    fun triggerComesFromInput() {
        runSync(deps(FakeUploader()), RunTrigger.SETTLE)
        assertEquals(RunTrigger.SETTLE, store.runs.single().trigger)
    }

    // Scheduling

    @Test
    fun syncNowIsUniqueAndKeepsARunningSync() = runBlocking {
        scheduler.syncNow()
        val first = unique(SyncWorkNames.SYNC).single().id
        scheduler.syncNow()
        val infos = unique(SyncWorkNames.SYNC)
        assertEquals(1, infos.size)
        assertEquals(first, infos.single().id)
        assertTrue(SyncWorkNames.TAG in infos.single().tags)
    }

    @Test
    fun anyNetworkWhenWifiOnlyIsOff() = runBlocking {
        wifiOnly = false
        scheduler.syncNow()
        assertEquals(NetworkType.CONNECTED, unique(SyncWorkNames.SYNC).single().constraints.requiredNetworkType)
    }

    @Test
    fun unmeteredOnlyWhenWifiOnlyIsOn() = runBlocking {
        wifiOnly = true
        scheduler.syncNow()
        scheduler.scheduleSettle()
        scheduler.scheduleAfter(120)
        for (name in listOf(SyncWorkNames.SYNC, SyncWorkNames.SETTLE, SyncWorkNames.LATER)) {
            assertEquals(name, NetworkType.UNMETERED, unique(name).single().constraints.requiredNetworkType)
        }
    }

    @Test
    fun syncWaitsWhileTheNetworkConstraintIsUnmet() = runBlocking {
        wifiOnly = true
        scheduler.syncNow()
        // The test driver hasn't reported the constraint met, so the work stays queued.
        assertEquals(WorkInfo.State.ENQUEUED, unique(SyncWorkNames.SYNC).single().state)
    }

    // Skip worker

    @Test
    fun skipWorkerRecordsExistingRecordingsAsSkipped() = runBlocking {
        val cutoff = NOW_SECONDS - 60
        source.files += recording("one.m4a", addedSeconds = cutoff - 30)
        source.files += recording("two.m4a", addedSeconds = cutoff)
        source.files += recording("after.m4a", addedSeconds = cutoff + 1)
        val uploader = FakeUploader()

        val result = TestListenableWorkerBuilder<SkipWorker>(context)
            .setWorkerFactory(factory(deps(uploader, Backlog.SkipExisting(cutoff))))
            .setInputData(workDataOf(SkipWorker.KEY_CUTOFF to cutoff))
            .build()
            .doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(RecordingState.SKIPPED, store.stateOf("one.m4a"))
        assertEquals(RecordingState.SKIPPED, store.stateOf("two.m4a"))
        assertEquals(source.files[0].hash, store.recordings["Recordings/" to "one.m4a"]?.hash)
        assertEquals(null, store.stateOf("after.m4a"))
        assertTrue(uploader.sent.isEmpty())
    }

    @Test
    fun skipExistingRunsTheSkipWorkerWithoutANetwork() {
        source.files += recording("old.m4a", addedSeconds = NOW_SECONDS - 600)
        workerDeps = deps(FakeUploader(), Backlog.SkipExisting(NOW_SECONDS))

        scheduler.skipExisting(NOW_SECONDS)

        assertEquals(WorkInfo.State.SUCCEEDED, unique(SyncWorkNames.SKIP).single().state)
        assertEquals(RecordingState.SKIPPED, store.stateOf("old.m4a"))
    }
}
