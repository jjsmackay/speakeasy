package io.github.jjsmackay.speakeasy.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.jjsmackay.speakeasy.data.RoomSyncStore
import io.github.jjsmackay.speakeasy.hasAudioPermission
import io.github.jjsmackay.speakeasy.data.SyncDatabase
import io.github.jjsmackay.speakeasy.settings.KeystoreTokenCipher
import io.github.jjsmackay.speakeasy.settings.SettingsStore
import io.github.jjsmackay.speakeasy.settings.speakrDataStore
import io.github.jjsmackay.speakeasy.speakr.SpeakrClient
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Unique work names. Follow-ups need their own names: `sync` is busy while they are enqueued. */
object SyncWorkNames {
    const val SYNC = "sync"
    const val SETTLE = "sync-settle"
    const val LATER = "sync-later"
    const val SKIP = "sync-skip"

    /** Runs the user asked for that must not be dropped: chained, each after the one before. */
    const val NEXT = "sync-next"

    /** The content-URI trigger on the audio collection. Fires once; the worker re-arms it. */
    const val ON_AUDIO = "sync-on-audio"

    /** The hourly fallback. */
    const val PERIODIC = "sync-periodic"

    /** A new-audio run's retry after transient trouble, kept apart from the trigger. */
    const val BACKOFF = "sync-backoff"

    /** On every request that runs the engine, so the home screen can show any of them running. */
    const val TAG = "sync-run"

    /** On the two triggers, which stay armed whatever a run's outcome. */
    const val TRIGGER = "sync-trigger"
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
     * A retry of a new-audio run after [BACKOFF_START], backing off from there, after transient
     * trouble. Recorded as [RunTrigger.BACKOFF], an automatic retry.
     */
    suspend fun scheduleBackoff() {
        val request = syncRequest(RunTrigger.BACKOFF) { setInitialDelay(BACKOFF_START) }
        workManager.enqueueUniqueWork(SyncWorkNames.BACKOFF, ExistingWorkPolicy.KEEP, request)
    }

    /**
     * Arms both triggers at app start. The content trigger is enqueued only if none is waiting or
     * running: the start may be WorkManager waking the process to run that very trigger, and
     * replacing it then would cancel the run and leave the recording for the hourly check.
     */
    suspend fun armAtStart() {
        enqueueOnAudio(ExistingWorkPolicy.KEEP)
        armPeriodic()
    }

    /**
     * Re-arms both triggers after settings are saved, so a changed network preference applies. A
     * trigger run in progress is left alone: it re-arms itself as it ends, with the new
     * preference, and replacing it would cancel the run.
     */
    suspend fun armAfterSettingsSaved() {
        val onAudio = workManager.getWorkInfosForUniqueWorkFlow(SyncWorkNames.ON_AUDIO).first()
        if (onAudio.none { it.state == WorkInfo.State.RUNNING }) rearmOnAudio()
        armPeriodic()
    }

    private suspend fun armPeriodic() {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(PERIOD, PERIOD_FLEX)
            .setConstraints(networkConstraints().build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_START)
            .setInputData(triggerData(RunTrigger.PERIODIC))
            .addTag(SyncWorkNames.TAG)
            .addTag(SyncWorkNames.TRIGGER)
            .build()
        // UPDATE keeps the schedule and applies a changed network constraint.
        workManager.enqueueUniquePeriodicWork(SyncWorkNames.PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /**
     * Arms the content-URI trigger, replacing any armed one. Used by the trigger's own run as it
     * ends, and after settings are saved.
     */
    suspend fun rearmOnAudio() = enqueueOnAudio(ExistingWorkPolicy.REPLACE)

    /**
     * The update delay collapses a burst of changes into one run; the max delay caps how long a
     * steady stream of changes can put it off.
     */
    private suspend fun enqueueOnAudio(policy: ExistingWorkPolicy) {
        val constraints = networkConstraints()
            .addContentUriTrigger(MediaStoreRecordingSource.COLLECTION, true)
            .setTriggerContentUpdateDelay(CONTENT_UPDATE_DELAY)
            .setTriggerContentMaxDelay(CONTENT_MAX_DELAY)
            .build()
        val request = OneTimeWorkRequestBuilder<NewAudioWorker>()
            .setConstraints(constraints)
            .addTag(SyncWorkNames.TAG)
            .addTag(SyncWorkNames.TRIGGER)
            .build()
        workManager.enqueueUniqueWork(SyncWorkNames.ON_AUDIO, policy, request)
    }

    /**
     * Cancels every queued sync but [current], the run asking: follow-ups included, the triggers
     * not. Used when a retry can't succeed until the user changes settings; the engine holds the
     * triggers' runs until then.
     */
    suspend fun cancelPending(current: UUID) {
        workManager.getWorkInfosByTagFlow(SyncWorkNames.TAG).first()
            .filter { it.id != current && !it.state.isFinished && SyncWorkNames.TRIGGER !in it.tags }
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
    ): OneTimeWorkRequest = OneTimeWorkRequestBuilder<SyncWorker>()
        .setConstraints(networkConstraints().build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_START)
        .setInputData(triggerData(trigger))
        .addTag(SyncWorkNames.TAG)
        .apply(configure)
        .build()

    private suspend fun networkConstraints(): Constraints.Builder {
        val network = if (wifiOnly()) NetworkType.UNMETERED else NetworkType.CONNECTED
        return Constraints.Builder().setRequiredNetworkType(network)
    }

    private fun triggerData(trigger: RunTrigger): Data =
        Data.Builder().putString(SyncWorker.KEY_TRIGGER, trigger.name).build()

    companion object {
        val SETTLE_FOLLOW_UP: Duration = Duration.ofSeconds(30)
        val BACKOFF_START: Duration = Duration.ofMinutes(1)
        val CONTENT_UPDATE_DELAY: Duration = Duration.ofSeconds(5)
        val CONTENT_MAX_DELAY: Duration = Duration.ofSeconds(60)
        val PERIOD: Duration = Duration.ofHours(1)
        val PERIOD_FLEX: Duration = Duration.ofMinutes(15)

        /** The app's scheduler, reading the network preference from saved settings. */
        fun from(context: Context): SyncScheduler {
            val app = context.applicationContext
            val settings = SettingsStore(app.speakrDataStore, KeystoreTokenCipher())
            return SyncScheduler(WorkManager.getInstance(app)) { settings.settings.first().wifiOnly }
        }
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
                audioAccess = { app.hasAudioPermission() },
            )
            return SyncDeps(engine, SyncScheduler.from(app))
        }
    }
}

/** Runs the engine once for the trigger in its input: every sync but the new-audio trigger's. */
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
        return deps().runOnce(trigger, id)
    }

    companion object {
        const val KEY_TRIGGER = "trigger"
    }
}

/**
 * Runs the engine once for [trigger] and turns its stop reason into what WorkManager should do
 * next: back off and retry for transient trouble and a full quota, wait out `Retry-After` for a
 * rate limit, and stop for a rejected token or a wrong server URL until the user acts. [workId] is
 * the asking work, spared when queued follow-ups are cancelled.
 */
internal suspend fun SyncDeps.runOnce(trigger: RunTrigger, workId: UUID): ListenableWorker.Result {
    val result = engine.run(trigger)
    return when (result.stop) {
        null -> {
            if (result.counts.waiting > 0) scheduler.scheduleSettle()
            ListenableWorker.Result.success()
        }
        StopReason.RATE_LIMITED -> {
            scheduler.scheduleAfter(result.retryAfterSeconds ?: 0)
            ListenableWorker.Result.success()
        }
        StopReason.UNREACHABLE, StopReason.SERVER_ERROR, StopReason.QUOTA_FULL, StopReason.FAILED,
        StopReason.INTERRUPTED,
        -> ListenableWorker.Result.retry()
        StopReason.AUTH_FAILED, StopReason.WRONG_URL -> {
            // Nothing may retry until settings are saved, so drop queued follow-ups too.
            scheduler.cancelPending(current = workId)
            ListenableWorker.Result.failure()
        }
        // Nothing to do until the user sets up Speakr or answers the backlog question.
        StopReason.NOT_CONFIGURED, StopReason.NO_BACKLOG_CHOICE -> ListenableWorker.Result.success()
    }
}

/**
 * Runs when the media index reports a change to audio, then re-arms the trigger on every exit
 * path. The re-arm replaces this work by name, which cancels it if it is still running, so
 * everything that must outlive the run is enqueued first: a transient failure becomes a separate
 * [RunTrigger.BACKOFF] run under [SyncWorkNames.BACKOFF] rather than a retry of this one.
 */
class NewAudioWorker(
    context: Context,
    params: WorkerParameters,
    private val deps: () -> SyncDeps,
) : CoroutineWorker(context, params) {
    constructor(context: Context, params: WorkerParameters) : this(context, params, { SyncDeps.from(context) })

    override suspend fun doWork(): Result {
        val deps = deps()
        try {
            val result = deps.runOnce(RunTrigger.NEW_AUDIO, id)
            if (result != Result.retry()) return result
            deps.scheduler.scheduleBackoff()
            return Result.success()
        } finally {
            withContext(NonCancellable) { deps.scheduler.rearmOnAudio() }
        }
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
