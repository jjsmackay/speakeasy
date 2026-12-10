package io.github.jjsmackay.speakeasy.sync

import io.github.jjsmackay.speakeasy.speakr.UploadResult
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Held for every run and skip in the process, so two never overlap whoever starts them. */
val SyncLock = Mutex()

/** A file modified more recently than this may still be being written. */
const val SETTLE_MILLIS = 20_000L

/**
 * How a run ended. [retryAfterSeconds] is set only when [stop] is [StopReason.RATE_LIMITED]. A
 * [held] run did nothing and recorded no run, so [runId] is [NO_RUN].
 */
data class RunResult(
    val runId: Long,
    val counts: RunCounts,
    val stop: StopReason?,
    val retryAfterSeconds: Long? = null,
    val held: Boolean = false,
)

/** The [RunResult.runId] of a run that was held and never recorded. */
const val NO_RUN = 0L

/**
 * Applies the upload rules ported from the Termux prototype. Holds no Android types: the source,
 * store and uploader are ports, so the rules run on the JVM with fakes.
 */
class SyncEngine(
    private val source: RecordingSource,
    private val store: SyncStore,
    private val sessions: SessionProvider,
    /** When the user last saved the server or token, or null if never. */
    private val settingsSavedAt: suspend () -> Long? = { null },
    /** Whether audio can be read. The app passes the READ_MEDIA_AUDIO check. */
    private val audioAccess: AudioAccess = AudioAccess { true },
    private val clock: () -> Long = System::currentTimeMillis,
    private val lock: Mutex = SyncLock,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * Runs once and records the run. However it ends, the run row is finished with a stop reason:
     * [StopReason.INTERRUPTED] if the run is cancelled (rethrown), [StopReason.FAILED] if anything
     * else throws (returned, so the worker backs off and retries).
     *
     * An [automatic][RunTrigger.automatic] run does nothing, and records nothing, while audio
     * can't be read, or after a rejected token or wrong URL until settings are saved again. Not
     * recording it keeps an empty run off Home, keeps the stop there, and keeps the hold in place.
     */
    suspend fun run(trigger: RunTrigger): RunResult = lock.withLock {
        if (trigger.automatic && (!audioAccess.granted() || heldForSettings())) {
            return@withLock RunResult(NO_RUN, RunCounts(), null, held = true)
        }
        val runId = store.startRun(trigger, clock())
        val progress = Progress()
        val outcome = try {
            runLocked(progress)
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                store.finishRun(runId, clock(), progress.counts, StopReason.INTERRUPTED)
            }
            throw e
        } catch (_: Exception) {
            Outcome(progress.counts, StopReason.FAILED)
        }
        store.finishRun(runId, clock(), outcome.counts, outcome.stop)
        RunResult(runId, outcome.counts, outcome.stop, outcome.retryAfterSeconds)
    }

    /**
     * Records every unhandled candidate added at or before [cutoffSeconds] as skipped, with its
     * hash, so it is never uploaded. Returns how many were recorded.
     */
    suspend fun skipExisting(cutoffSeconds: Long): Int = lock.withLock {
        var skipped = 0
        for (candidate in candidates()) {
            if (candidate.addedSeconds > cutoffSeconds || store.isHandled(candidate.key)) continue
            if (skip(candidate)) skipped++
        }
        skipped
    }

    /** True if the last run stopped on something only a settings save can fix, and none came since. */
    private suspend fun heldForSettings(): Boolean {
        val last = store.lastFinishedRun() ?: return false
        if (last.stop != StopReason.AUTH_FAILED && last.stop != StopReason.WRONG_URL) return false
        val saved = settingsSavedAt() ?: return true
        return saved < last.finishedAtMillis
    }

    private class Outcome(val counts: RunCounts, val stop: StopReason?, val retryAfterSeconds: Long? = null)

    /** Counts so far, kept outside [runLocked] so a run that throws still reports them. */
    private class Progress {
        var counts = RunCounts()
    }

    private suspend fun runLocked(progress: Progress): Outcome {
        val session = sessions.open() ?: return Outcome(RunCounts(), StopReason.NOT_CONFIGURED)
        val config = session.config
        val backlog = config.backlog
        if (backlog == Backlog.Unchosen) return Outcome(RunCounts(), StopReason.NO_BACKLOG_CHOICE)

        var counts by progress::counts
        for (candidate in candidates()) {
            if (store.isHandled(candidate.key)) continue
            if (backlog is Backlog.SkipExisting && candidate.addedSeconds <= backlog.cutoffSeconds) {
                // The skip worker may not have reached it yet; never upload it in the meantime.
                if (skip(candidate)) counts = counts.copy(skipped = counts.skipped + 1)
                continue
            }
            if (clock() - candidate.modifiedSeconds * 1000 < SETTLE_MILLIS) {
                counts = counts.copy(waiting = counts.waiting + 1)
                continue
            }
            // A file that vanished or can't be read stays unhandled and is tried next run.
            val hash = hashOrNull(candidate) ?: continue
            if (store.isKnownHash(hash)) {
                save(candidate, hash, RecordingState.DUPLICATE)
                counts = counts.copy(duplicate = counts.duplicate + 1)
                continue
            }
            val isBacklog = backlog is Backlog.UploadExisting && candidate.addedSeconds <= backlog.cutoffSeconds
            val file = UploadFile(
                displayName = candidate.displayName,
                sizeBytes = candidate.sizeBytes,
                sha256 = hash,
                fileLastModifiedMillis = if (isBacklog) null else candidate.modifiedSeconds * 1000,
                tagId = config.tagId,
                folderId = config.folderId,
                open = { source.open(candidate) },
            )
            when (val result = session.uploader.upload(file)) {
                is UploadResult.Accepted -> {
                    save(candidate, hash, RecordingState.UPLOADED, speakrId = result.id)
                    counts = counts.copy(uploaded = counts.uploaded + 1)
                }
                is UploadResult.Rejected -> {
                    save(candidate, hash, RecordingState.REJECTED, errorCode = result.code)
                    counts = counts.copy(rejected = counts.rejected + 1)
                }
                // Deleted or unreadable since it was hashed: stays unhandled, tried next run.
                UploadResult.SourceUnreadable -> continue
                UploadResult.AuthFailed -> return Outcome(counts, StopReason.AUTH_FAILED)
                is UploadResult.WrongUrl -> return Outcome(counts, StopReason.WRONG_URL)
                is UploadResult.RateLimited ->
                    return Outcome(counts, StopReason.RATE_LIMITED, result.retryAfterSeconds)
                UploadResult.QuotaFull -> return Outcome(counts, StopReason.QUOTA_FULL)
                is UploadResult.Transient -> return Outcome(
                    counts,
                    if (result.httpCode == null) StopReason.UNREACHABLE else StopReason.SERVER_ERROR,
                )
            }
        }
        return Outcome(counts, null)
    }

    /** Candidates, oldest first, so a backlog goes up in the order it was recorded. */
    private suspend fun candidates(): List<Candidate> =
        source.list()
            .filter { isCandidate(it.relativePath, it.displayName, it.pending) }
            .sortedWith(compareBy({ it.modifiedSeconds }, { it.relativePath }, { it.displayName }))

    private suspend fun skip(candidate: Candidate): Boolean {
        val hash = hashOrNull(candidate) ?: return false
        save(candidate, hash, RecordingState.SKIPPED)
        return true
    }

    private suspend fun save(
        candidate: Candidate,
        hash: String,
        state: RecordingState,
        speakrId: Long? = null,
        errorCode: String? = null,
    ) {
        store.save(StoredRecording(candidate.key, hash, state, speakrId, errorCode, clock()))
    }

    private suspend fun hashOrNull(candidate: Candidate): String? = withContext(ioDispatcher) {
        try {
            source.open(candidate).use { sha256Hex(it) }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}

/** Lower-case hex SHA-256 of everything [input] yields, read in chunks. */
fun sha256Hex(input: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
