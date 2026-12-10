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
import io.github.jjsmackay.speakeasy.speakr.UnreachableReason
import io.github.jjsmackay.speakeasy.speakr.UploadResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The triggers in specs/background-sync/spec.md, on WorkManager's test driver. */
@RunWith(RobolectricTestRunner::class)
class BackgroundSyncTest {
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
                // Run work, and the coroutine workers inside it, on the thread that releases it,
                // so a test driver call returns only after the run has finished.
                .setExecutor(SynchronousExecutor())
                .setTaskExecutor(SynchronousExecutor())
                .setWorkerCoroutineContext(Dispatchers.Unconfined)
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

    private fun deps(uploader: Uploader = FakeUploader(), syncStore: SyncStore = store) =
        SyncDeps(
            SyncEngine(source, syncStore, session(uploader), clock = { NOW_MILLIS }, ioDispatcher = Dispatchers.Unconfined),
            scheduler,
        )

    private fun factory(deps: SyncDeps?) = object : WorkerFactory() {
        override fun createWorker(appContext: Context, workerClassName: String, params: WorkerParameters): ListenableWorker? =
            if (deps == null) null else when (workerClassName) {
                SyncWorker::class.java.name -> SyncWorker(appContext, params) { deps }
                NewAudioWorker::class.java.name -> NewAudioWorker(appContext, params) { deps }
                else -> null
            }
    }

    private fun runNewAudio(deps: SyncDeps): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<NewAudioWorker>(context).setWorkerFactory(factory(deps)).build().doWork()
    }

    private fun unique(name: String): List<WorkInfo> = workManager.getWorkInfosForUniqueWork(name).get()

    private fun armed(name: String): WorkInfo = unique(name).single { it.state == WorkInfo.State.ENQUEUED }

    private fun assertOnAudioArmed(network: NetworkType = NetworkType.CONNECTED) {
        val c = armed(SyncWorkNames.ON_AUDIO).constraints
        val trigger = c.contentUriTriggers.single()
        assertEquals(MediaStoreRecordingSource.COLLECTION, trigger.uri)
        assertEquals("content://media/external/audio/media", trigger.uri.toString())
        assertTrue(trigger.isTriggeredForDescendants)
        assertEquals(5_000L, c.contentTriggerUpdateDelayMillis)
        assertEquals(60_000L, c.contentTriggerMaxDelayMillis)
        assertEquals(network, c.requiredNetworkType)
    }

    // Scheduler

    @Test
    fun armEnqueuesBothTriggersOnAnyNetwork() = runBlocking {
        wifiOnly = false
        scheduler.armAtStart()

        assertOnAudioArmed(NetworkType.CONNECTED)
        val periodic = armed(SyncWorkNames.PERIODIC)
        assertEquals(3_600_000L, periodic.periodicityInfo?.repeatIntervalMillis)
        assertEquals(900_000L, periodic.periodicityInfo?.flexIntervalMillis)
        assertEquals(NetworkType.CONNECTED, periodic.constraints.requiredNetworkType)
        assertTrue(SyncWorkNames.TAG in periodic.tags)
    }

    @Test
    fun armEnqueuesBothTriggersOnUnmeteredWhenWifiOnly() = runBlocking {
        wifiOnly = true
        scheduler.armAtStart()

        assertOnAudioArmed(NetworkType.UNMETERED)
        assertEquals(NetworkType.UNMETERED, armed(SyncWorkNames.PERIODIC).constraints.requiredNetworkType)
    }

    @Test
    fun savingSettingsReplacesTheTriggerAndUpdatesThePeriodicInPlace() = runBlocking {
        scheduler.armAtStart()
        val onAudio = armed(SyncWorkNames.ON_AUDIO).id
        val periodic = armed(SyncWorkNames.PERIODIC).id

        wifiOnly = true
        scheduler.armAfterSettingsSaved()

        assertNotEquals(onAudio, armed(SyncWorkNames.ON_AUDIO).id)
        assertEquals(1, unique(SyncWorkNames.ON_AUDIO).count { !it.state.isFinished })
        assertEquals(periodic, armed(SyncWorkNames.PERIODIC).id)
        assertEquals(NetworkType.UNMETERED, armed(SyncWorkNames.PERIODIC).constraints.requiredNetworkType)
        assertOnAudioArmed(NetworkType.UNMETERED)
    }

    @Test
    fun appStartKeepsAnArmedTrigger() = runBlocking {
        scheduler.armAtStart()
        val onAudio = armed(SyncWorkNames.ON_AUDIO).id
        val periodic = armed(SyncWorkNames.PERIODIC).id

        // WorkManager starting the process to run that trigger must not cancel it.
        scheduler.armAtStart()

        val infos = unique(SyncWorkNames.ON_AUDIO)
        assertEquals(onAudio, infos.single().id)
        assertEquals(WorkInfo.State.ENQUEUED, infos.single().state)
        assertEquals(periodic, armed(SyncWorkNames.PERIODIC).id)
    }

    @Test
    fun appStartArmsATriggerThatWasLost() = runBlocking {
        scheduler.armAtStart()
        val lost = armed(SyncWorkNames.ON_AUDIO).id
        workManager.cancelWorkById(lost).result.get()

        scheduler.armAtStart()

        assertNotEquals(lost, armed(SyncWorkNames.ON_AUDIO).id)
        assertOnAudioArmed()
    }

    @Test
    fun anAuthStopLeavesTheTriggersArmed() = runBlocking {
        scheduler.armAtStart()
        source.files += recording("a.m4a")

        val result = TestListenableWorkerBuilder<SyncWorker>(context)
            .setWorkerFactory(factory(deps(FakeUploader(mutableListOf(UploadResult.AuthFailed)))))
            .build()
            .doWork()

        assertEquals(ListenableWorker.Result.failure(), result)
        for (name in listOf(SyncWorkNames.ON_AUDIO, SyncWorkNames.PERIODIC)) {
            assertEquals(name, WorkInfo.State.ENQUEUED, unique(name).single().state)
        }
    }

    // New-audio worker

    @Test
    fun newAudioRunsTheEngineAndReArms() {
        source.files += recording("a.m4a")
        val uploader = FakeUploader()

        assertEquals(ListenableWorker.Result.success(), runNewAudio(deps(uploader)))

        assertEquals(RunTrigger.NEW_AUDIO, store.runs.single().trigger)
        assertEquals(listOf("a.m4a"), uploader.names)
        assertOnAudioArmed()
    }

    @Test
    fun newAudioReArmsAfterATransientStopAndRetriesApart() {
        source.files += recording("a.m4a")
        val unreachable = FakeUploader(mutableListOf(UploadResult.Transient(unreachable = UnreachableReason.TIMED_OUT)))

        assertEquals(ListenableWorker.Result.success(), runNewAudio(deps(unreachable)))

        assertEquals(StopReason.UNREACHABLE, store.runs.single().stop)
        assertOnAudioArmed()
        val backoff = armed(SyncWorkNames.BACKOFF)
        assertEquals(60_000L, backoff.initialDelayMillis)
        assertTrue(SyncWorkNames.TRIGGER !in backoff.tags)
    }

    @Test
    fun theBackoffRunIsRecordedAsAnAutomaticRetry() {
        source.files += recording("a.m4a")
        val uploader = FakeUploader(mutableListOf(UploadResult.Transient(unreachable = UnreachableReason.TIMED_OUT)))
        workerDeps = deps(uploader)
        runNewAudio(deps(uploader))
        val backoff = armed(SyncWorkNames.BACKOFF).id

        val driver = WorkManagerTestInitHelper.getTestDriver(context)!!
        driver.setAllConstraintsMet(backoff)
        driver.setInitialDelayMet(backoff)

        assertEquals(listOf(RunTrigger.NEW_AUDIO, RunTrigger.BACKOFF), store.runs.map { it.trigger })
        assertEquals(listOf("a.m4a", "a.m4a"), uploader.names)
        assertNull(store.runs.last().stop)
    }

    @Test
    fun newAudioReArmsAfterAThrownException() {
        val broken = object : SyncStore by store {
            override suspend fun startRun(trigger: RunTrigger, startedAtMillis: Long): Long =
                throw IllegalStateException("disk full")
        }

        assertThrows(IllegalStateException::class.java) { runNewAudio(deps(syncStore = broken)) }

        assertOnAudioArmed()
    }

    @Test
    fun newAudioReArmsWithTheCurrentNetworkPreference() {
        wifiOnly = true
        runNewAudio(deps())
        assertOnAudioArmed(NetworkType.UNMETERED)
    }

    @Test
    fun newAudioFiredByWorkManagerRunsAndStaysArmed() = runBlocking {
        source.files += recording("a.m4a")
        val uploader = FakeUploader()
        workerDeps = deps(uploader)
        scheduler.armAtStart()
        val first = armed(SyncWorkNames.ON_AUDIO).id

        WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(first)

        assertEquals(listOf("a.m4a"), uploader.names)
        assertEquals(RunTrigger.NEW_AUDIO, store.runs.single().trigger)
        assertNotEquals(first, armed(SyncWorkNames.ON_AUDIO).id)
        assertOnAudioArmed()
    }

    // Periodic worker

    @Test
    fun periodicRunIsRecordedAsPeriodic() = runBlocking {
        source.files += recording("a.m4a")
        val uploader = FakeUploader()
        workerDeps = deps(uploader)
        scheduler.armAtStart()
        val periodic = armed(SyncWorkNames.PERIODIC).id

        val driver = WorkManagerTestInitHelper.getTestDriver(context)!!
        driver.setAllConstraintsMet(periodic)
        driver.setPeriodDelayMet(periodic)

        assertEquals(RunTrigger.PERIODIC, store.runs.single().trigger)
        assertEquals(listOf("a.m4a"), uploader.names)
        // Still scheduled for the next period.
        assertFalse(unique(SyncWorkNames.PERIODIC).single().state.isFinished)
    }
}
