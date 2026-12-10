package io.github.jjsmackay.speakeasy.sync

import io.github.jjsmackay.speakeasy.speakr.UploadResult
import java.io.IOException
import java.io.InputStream

/** Where Recorder copies live, relative to shared storage. */
const val RECORDINGS_DIR = "Recordings/"

/**
 * True for a Pixel Recorder copy: under `Recordings/`, an `.m4a` in any case, and not pending.
 * Null values, which MediaStore allows, never qualify.
 */
fun isCandidate(relativePath: String?, displayName: String?, pending: Boolean): Boolean =
    !pending &&
        relativePath != null && relativePath.startsWith(RECORDINGS_DIR) &&
        displayName != null && displayName.endsWith(".m4a", ignoreCase = true)

/** What identifies a handled file: the same four values mean the same, unchanged file. */
data class RecordingKey(
    val relativePath: String,
    val displayName: String,
    val sizeBytes: Long,
    val modifiedSeconds: Long,
)

/** One audio item the source lists. [handle] is opaque to everything but the source. */
data class Candidate(
    val handle: String,
    val relativePath: String,
    val displayName: String,
    val sizeBytes: Long,
    /** MediaStore `DATE_MODIFIED`, seconds since the epoch. */
    val modifiedSeconds: Long,
    /** MediaStore `DATE_ADDED`, seconds since the epoch. */
    val addedSeconds: Long,
    val pending: Boolean = false,
) {
    val key: RecordingKey get() = RecordingKey(relativePath, displayName, sizeBytes, modifiedSeconds)
}

/** Lists recordings and opens them for reading. Never writes to them. */
interface RecordingSource {
    /** Audio items under `Recordings/`. May include non-candidates; the engine filters. */
    suspend fun list(): List<Candidate>

    /** Opens the candidate's bytes. The caller closes the stream. */
    @Throws(IOException::class)
    fun open(candidate: Candidate): InputStream
}

enum class RecordingState { UPLOADED, DUPLICATE, SKIPPED, REJECTED }

/** A handled recording as the store holds it. */
data class StoredRecording(
    val key: RecordingKey,
    val hash: String,
    val state: RecordingState,
    val speakrId: Long? = null,
    val errorCode: String? = null,
    val updatedAtMillis: Long,
)

/** What started a run. */
enum class RunTrigger {
    /** "Sync now". */
    MANUAL,

    /** The user chose to upload the recordings already on the phone. */
    BACKLOG,

    /** The user retried a rejected recording. */
    RETRY,

    /** A follow-up for files that were still being written. */
    SETTLE,

    /** A follow-up after Speakr's `Retry-After`. */
    RATE_LIMIT,

    /** The media index reported a change to audio. */
    NEW_AUDIO,

    /** The hourly fallback. */
    PERIODIC,

    /** An automatic retry of a new-audio run that stopped on transient trouble (`sync-backoff`). */
    BACKOFF,
    ;

    /**
     * True for runs nobody asked for just now. These are held after a rejected token or wrong URL
     * until settings are saved again; a run the user starts goes ahead.
     */
    val automatic: Boolean get() = this == SETTLE || this == RATE_LIMIT || this == NEW_AUDIO || this == PERIODIC ||
            this == BACKOFF
}

/** Why a run ended early. A run with no stop reason went through every candidate. */
enum class StopReason {
    NOT_CONFIGURED,
    NO_BACKLOG_CHOICE,
    AUTH_FAILED,

    /** 404 or 405 on upload: the server URL is wrong. Like [AUTH_FAILED], waits for settings. */
    WRONG_URL,
    RATE_LIMITED,
    QUOTA_FULL,
    SERVER_ERROR,
    UNREACHABLE,

    /** Something on the phone threw mid-run. Retried with backoff. */
    FAILED,

    /** The run was cancelled, for example when WorkManager stopped it because the network went. */
    INTERRUPTED,
}

data class RunCounts(
    val uploaded: Int = 0,
    val duplicate: Int = 0,
    val rejected: Int = 0,
    val skipped: Int = 0,
    val waiting: Int = 0,
)

/** When a run finished and why it stopped, if it stopped early. */
data class FinishedRun(val finishedAtMillis: Long, val stop: StopReason?)

/** Handled-file state and run history. */
interface SyncStore {
    suspend fun isHandled(key: RecordingKey): Boolean

    /** True if [hash] belongs to a recording that was uploaded, a duplicate, or skipped. */
    suspend fun isKnownHash(hash: String): Boolean

    /** Inserts or replaces the record for this file's path and name. */
    suspend fun save(recording: StoredRecording)

    /** Records a run's start and returns its ID. */
    suspend fun startRun(trigger: RunTrigger, startedAtMillis: Long): Long

    suspend fun finishRun(id: Long, finishedAtMillis: Long, counts: RunCounts, stop: StopReason?)

    /** The most recently finished run, or null if none has finished. */
    suspend fun lastFinishedRun(): FinishedRun?
}

/** What a run uploads and with which settings. Holds no token. */
data class SyncConfig(val tagId: Long?, val folderId: Long?, val backlog: Backlog)

/** The user's first-run answer about recordings already on the phone. */
sealed interface Backlog {
    data object Unchosen : Backlog

    /** Upload them. Files added at or before [cutoffSeconds] are backlog. */
    data class UploadExisting(val cutoffSeconds: Long) : Backlog

    /** Skip them. Files added at or before [cutoffSeconds] are recorded as skipped. */
    data class SkipExisting(val cutoffSeconds: Long) : Backlog
}

/** One file to send. [open] gives a fresh stream each call, so a retried body can be rewritten. */
class UploadFile(
    val displayName: String,
    val sizeBytes: Long,
    val sha256: String,
    /** Null for backlog files, whose modified time is the bulk-copy time. */
    val fileLastModifiedMillis: Long?,
    val tagId: Long?,
    val folderId: Long?,
    val open: () -> InputStream,
)

fun interface Uploader {
    suspend fun upload(file: UploadFile): UploadResult
}

/** Settings plus an uploader bound to the saved server and token. */
class SyncSession(val config: SyncConfig, val uploader: Uploader)

/** Whether Speakeasy may read audio files. Without it the media index lists none of Recorder's. */
fun interface AudioAccess {
    fun granted(): Boolean
}

fun interface SessionProvider {
    /** The current session, or null if no server URL or readable token is saved. */
    suspend fun open(): SyncSession?
}
