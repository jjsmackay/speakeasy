package io.github.jjsmackay.speakeasy.home

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.Data
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.jjsmackay.speakeasy.data.RecordingEntity
import io.github.jjsmackay.speakeasy.data.SyncDatabase
import io.github.jjsmackay.speakeasy.settings.FakeTokenCipher
import io.github.jjsmackay.speakeasy.settings.SettingsStore
import io.github.jjsmackay.speakeasy.sync.Backlog
import io.github.jjsmackay.speakeasy.sync.FakeSource
import io.github.jjsmackay.speakeasy.sync.NOW_SECONDS
import io.github.jjsmackay.speakeasy.sync.RecordingKey
import io.github.jjsmackay.speakeasy.sync.RecordingState
import io.github.jjsmackay.speakeasy.sync.RunTrigger
import io.github.jjsmackay.speakeasy.sync.SkipWorker
import io.github.jjsmackay.speakeasy.sync.SyncScheduler
import io.github.jjsmackay.speakeasy.sync.SyncWorkNames
import io.github.jjsmackay.speakeasy.sync.SyncWorker
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** "Upload existing", "Skip existing" and "Retry" as Home hands them to WorkManager. */
@RunWith(RobolectricTestRunner::class)
class AppHomeRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var scope: CoroutineScope
    private lateinit var db: SyncDatabase
    private lateinit var settings: SettingsStore
    private lateinit var workManager: WorkManager
    private lateinit var repository: AppHomeRepository

    /** Every worker WorkManager started: its class name and input. The workers do nothing. */
    private val started = CopyOnWriteArrayList<Pair<String, Data>>()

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
                            object : Worker(c, params) {
                                override fun doWork(): Result {
                                    started += name to params.inputData
                                    return Result.success()
                                }
                            }
                    },
                )
                .build(),
        )
        workManager = WorkManager.getInstance(context)
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val file = File(folder.root, "speakr_settings.preferences_pb")
        settings = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { file }, FakeTokenCipher())
        db = Room.inMemoryDatabaseBuilder(context, SyncDatabase::class.java).allowMainThreadQueries().build()
        repository = AppHomeRepository(settings, db.dao(), FakeSource(), workManager, nowSeconds = { NOW_SECONDS })
    }

    @After
    fun tearDown() {
        db.close()
        scope.cancel()
    }

    private fun unique(name: String): List<WorkInfo> = workManager.getWorkInfosForUniqueWork(name).get()

    /** Meets the network constraint of [info] so it runs, and returns the input it ran with. */
    private fun runWithNetwork(info: WorkInfo): Data {
        WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(info.id)
        return started.last { it.first == SyncWorker::class.java.name }.second
    }

    @Test
    fun uploadExistingRequestsABacklogSyncWithTheCutoffStored() = runBlocking {
        repository.chooseBacklog(upload = true)

        assertEquals(Backlog.UploadExisting(NOW_SECONDS), settings.settings.first().backlog)
        val request = unique(SyncWorkNames.NEXT).single()
        assertTrue(SyncWorkNames.TAG in request.tags)
        assertTrue(SyncWorkNames.SYNC in request.tags)
        assertEquals(RunTrigger.BACKLOG.name, runWithNetwork(request).getString(SyncWorker.KEY_TRIGGER))
    }

    @Test
    fun skipExistingRunsTheSkipWorkerWithTheSameCutoff() = runBlocking {
        repository.chooseBacklog(upload = false)

        assertEquals(Backlog.SkipExisting(NOW_SECONDS), settings.settings.first().backlog)
        assertEquals(WorkInfo.State.SUCCEEDED, unique(SyncWorkNames.SKIP).single().state)
        val (worker, input) = started.single()
        assertEquals(SkipWorker::class.java.name, worker)
        assertEquals(NOW_SECONDS, input.getLong(SkipWorker.KEY_CUTOFF, -1))
        assertTrue(unique(SyncWorkNames.NEXT).isEmpty())
    }

    @Test
    fun retryClearsTheRejectedStateAndRequestsARun() = runBlocking {
        val rejected = RecordingEntity(
            relativePath = "Recordings/",
            displayName = "Broken.m4a",
            sizeBytes = 1000,
            modifiedSeconds = NOW_SECONDS - 3600,
            hash = "aa11",
            state = RecordingState.REJECTED,
            speakrId = null,
            errorCode = "audio_decode_failed",
            updatedAtMillis = 1,
        )
        db.dao().upsert(rejected)

        repository.retry(rejected.key)

        assertTrue(db.dao().recent(10).first().isEmpty())
        val request = unique(SyncWorkNames.NEXT).single()
        assertEquals(RunTrigger.RETRY.name, runWithNetwork(request).getString(SyncWorker.KEY_TRIGGER))
    }

    @Test
    fun retryIsNotDroppedWhileASyncIsQueued() = runBlocking {
        SyncScheduler(workManager) { false }.syncNow()
        val queued = unique(SyncWorkNames.SYNC).single()

        repository.retry(RecordingKey("Recordings/", "a.m4a", 1000, NOW_SECONDS - 3600))
        repository.retry(RecordingKey("Recordings/", "b.m4a", 1000, NOW_SECONDS - 3600))

        assertEquals(WorkInfo.State.ENQUEUED, unique(SyncWorkNames.SYNC).single { it.id == queued.id }.state)
        // Both retries kept, the second chained behind the first.
        val next = unique(SyncWorkNames.NEXT)
        assertEquals(2, next.size)
        assertEquals(setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED), next.map { it.state }.toSet())
    }
}
