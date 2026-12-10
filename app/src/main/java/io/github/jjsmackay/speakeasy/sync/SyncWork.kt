package io.github.jjsmackay.speakeasy.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.jjsmackay.speakeasy.data.RoomSyncStore
import io.github.jjsmackay.speakeasy.data.SyncDatabase
import io.github.jjsmackay.speakeasy.settings.KeystoreTokenCipher
import io.github.jjsmackay.speakeasy.settings.SettingsStore
import io.github.jjsmackay.speakeasy.settings.speakrDataStore
import io.github.jjsmackay.speakeasy.speakr.SpeakrClient
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.flow.first

/** Unique work names. Follow-ups need their own names: `sync` is busy while they are enqueued. */
object SyncWorkNames {
    const val SYNC = "sync"
    const val SETTLE = "sync-settle"
    const val LATER = "sync-later"
    const val SKIP = "sync-skip"

    /** Runs the user asked for that must not be dropped: chained, each after the one before. */
    const val NEXT = "sync-next"

    /** On every request that runs the engine, so the home screen can show any of them running. */
    const val TAG = "sync-run"
}

/** Builds a session from saved settings: the server, the token and the tag, folder and backlog. */
class SettingsSessionProvider(
    private val settings: SettingsStore,
    private val clientFor: (url: String, token: String) -> SpeakrClient = ::SpeakrClient,
) : SessionProvider {
    override suspend fun open(): SyncSession? {
        val s = settings.settings.first()
        val url = s.url ?: return null
        val token = settings.token() ?: return null
        val client = clientFor(url, token)
        return SyncSession(SyncConfig(s.tagId, s.folderId, s.backlog), Uploader(client::upload))
    }
}

/** Enqueues sync work with the network constraint the Wi-Fi-only setting asks for. */
class SyncScheduler(
    private val workManager: WorkManager,
    private val wifiOnly: suspend () -> Boolean,
) {
    /** A sync for [trigger]. Dropped if one is already queued or running under `sync`. */
    suspend fun requestSync(trigger: RunTrigger, expedited: Boolean = false) {
        val request = syncRequest(trigger) {
            // Tagged so Home can tell a requested sync waiting for its network from a follow-up.
            addTag(SyncWorkNames.SYNC)
            if (expedited) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        workManager.enqueueUniqueWork(SyncWorkNames.SYNC, ExistingWorkPolicy.KEEP, request)
    }

    /**
     * A sync for [trigger] that is never dropped: appended under `sync-next`, so it runs after any
     * sync-next already queued, and waits on the engine's lock for any other run in progress. A
     * failed or cancelled chain is replaced rather than blocking it.
     */
    suspend fun requestRunAfterCurrent(trigger: RunTrigger) {
        val request = syncRequest(trigger) {
            addTag(SyncWorkNames.SYNC)
            setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        workManager.enqueueUniqueWork(SyncWorkNames.NEXT, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** "Sync now": expedited, falling back to ordinary work when out of expedited quota. */
    suspend fun syncNow() = requestSync(RunTrigger.MANUAL, expedited = true)

    /** Another run in [SETTLE_FOLLOW_UP] for files still being written. */
    suspend fun scheduleSettle() {
        val request = syncRequest(RunTrigger.SETTLE) { setInitialDelay(SETTLE_FOLLOW_UP) }
        workManager.enqueueUniqueWork(SyncWorkNames.SETTLE, ExistingWorkPolicy.REPLACE, request)
    }

    /** Another run no sooner than [seconds] from now, after a 429. */
    suspend fun scheduleAfter(seconds: Long) {
        val request = syncRequest(RunTrigger.RATE_LIMIT) { setInitialDelay(Duration.ofSeconds(seconds)) }
        workManager.enqueueUniqueWork(SyncWorkNames.LATER, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * Cancels every queued sync but [current], the run asking: follow-ups included. Used when a
     * retry can't succeed until the user changes settings.
     */
    suspend fun cancelPending(current: UUID) {
        workManager.getWorkInfosByTagFlow(SyncWorkNames.TAG).first()
            .filter { it.id != current && !it.state.isFinished }
            .forEach { workManager.cancelWorkById(it.id) }
    }

    /** Records the recordings already present as skipped. Needs no network. */
    fun skipExisting(cutoffSeconds: Long) {
        val request = OneTimeWorkRequestBuilder<SkipWorker>()
            .setInputData(Data.Builder().putLong(SkipWorker.KEY_CUTOFF, cutoffSeconds).build())
            .build()
        workManager.enqueueUniqueWork(SyncWorkNames.SKIP, ExistingWorkPolicy.KEEP, request)
    }

    private suspend fun syncRequest(
        trigger: RunTrigger,
        configure: OneTimeWorkRequest.Builder.() -> Unit,
    ): OneTimeWorkRequest {
        val network = if (wifiOnly()) NetworkType.UNMETERED else NetworkType.CONNECTED
        return OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_START)
            .setInputData(Data.Builder().putString(SyncWorker.KEY_TRIGGER, trigger.name).build())
            .addTag(SyncWorkNames.TAG)
            .apply(configure)
            .build()
    }

    companion object {
        val SETTLE_FOLLOW_UP: Duration = Duration.ofSeconds(30)
        val BACKOFF_START: Duration = Duration.ofMinutes(1)
    }
}

/** What the workers need. [from] builds the real thing; tests pass fakes. */
class SyncDeps(val engine: SyncEngine, val scheduler: SyncScheduler) {
    companion object {
        fun from(context: Context): SyncDeps {
            val app = context.applicationContext
            val settings = SettingsStore(app.speakrDataStore, KeystoreTokenCipher())
            val engine = SyncEngine(
                source = MediaStoreRecordingSource(app.contentResolver),
                store = RoomSyncStore(SyncDatabase.get(app).dao()),
                sessions = SettingsSessionProvider(settings),
                settingsSavedAt = settings::savedAtMillis,
            )
            val scheduler = SyncScheduler(WorkManager.getInstance(app)) { settings.settings.first().wifiOnly }
            return SyncDeps(engine, scheduler)
        }
    }
}

/**
 * Runs the engine once and turns its stop reason into what WorkManager should do next: back off
 * and retry for transient trouble and a full quota, wait out `Retry-After` for a rate limit, and
 * stop for a rejected token or a wrong server URL until the user acts.
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters,
    private val deps: () -> SyncDeps,
) : CoroutineWorker(context, params) {
    constructor(context: Context, params: WorkerParameters) : this(context, params, { SyncDeps.from(context) })

    override suspend fun doWork(): Result {
        val trigger = inputData.getString(KEY_TRIGGER)
            ?.let { name -> RunTrigger.entries.firstOrNull { it.name == name } }
            ?: RunTrigger.MANUAL
        val deps = deps()
        val result = deps.engine.run(trigger)
        return when (result.stop) {
            null -> {
                if (result.counts.waiting > 0) deps.scheduler.scheduleSettle()
                Result.success()
            }
            StopReason.RATE_LIMITED -> {
                deps.scheduler.scheduleAfter(result.retryAfterSeconds ?: 0)
                Result.success()
            }
            StopReason.UNREACHABLE, StopReason.SERVER_ERROR, StopReason.QUOTA_FULL, StopReason.FAILED,
            StopReason.INTERRUPTED,
            -> Result.retry()
            StopReason.AUTH_FAILED, StopReason.WRONG_URL -> {
                // Nothing may retry until settings are saved, so drop queued follow-ups too.
                deps.scheduler.cancelPending(current = id)
                Result.failure()
            }
            // Nothing to do until the user sets up Speakr or answers the backlog question.
            StopReason.NOT_CONFIGURED, StopReason.NO_BACKLOG_CHOICE -> Result.success()
        }
    }

    companion object {
        const val KEY_TRIGGER = "trigger"
    }
}

/** Records the recordings present at the backlog choice as skipped, with their hashes. */
class SkipWorker(
    context: Context,
    params: WorkerParameters,
    private val deps: () -> SyncDeps,
) : CoroutineWorker(context, params) {
    constructor(context: Context, params: WorkerParameters) : this(context, params, { SyncDeps.from(context) })

    override suspend fun doWork(): Result {
        val cutoff = inputData.getLong(KEY_CUTOFF, -1)
        if (cutoff < 0) return Result.failure()
        deps().engine.skipExisting(cutoff)
        return Result.success()
    }

    companion object {
        const val KEY_CUTOFF = "cutoff"
    }
}
