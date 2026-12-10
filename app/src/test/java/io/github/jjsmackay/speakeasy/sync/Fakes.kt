package io.github.jjsmackay.speakeasy.sync

import io.github.jjsmackay.speakeasy.speakr.UploadResult
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A fixed clock for engine tests: 2026-12-10 00:00:00 UTC. */
const val NOW_MILLIS = 1_796_860_800_000L
const val NOW_SECONDS = NOW_MILLIS / 1000

/** A settled Recorder copy with made-up content. */
fun recording(
    name: String,
    content: String = "audio of $name",
    path: String = "Recordings/",
    modifiedSeconds: Long = NOW_SECONDS - 3600,
    addedSeconds: Long = modifiedSeconds,
    pending: Boolean = false,
) = FakeFile(
    Candidate(
        handle = "content://media/external/audio/media/${(path + name).hashCode()}",
        relativePath = path,
        displayName = name,
        sizeBytes = content.length.toLong(),
        modifiedSeconds = modifiedSeconds,
        addedSeconds = addedSeconds,
        pending = pending,
    ),
    content.encodeToByteArray(),
)

class FakeFile(val candidate: Candidate, val bytes: ByteArray) {
    val hash: String get() = sha256Hex(ByteArrayInputStream(bytes))
}

class FakeSource(vararg files: FakeFile) : RecordingSource {
    val files = files.toMutableList()

    /** How many times each display name was opened, for hashing or upload. */
    val opens = ConcurrentHashMap<String, Int>()

    override suspend fun list(): List<Candidate> = files.map { it.candidate }

    override fun open(candidate: Candidate): InputStream {
        val file = files.firstOrNull { it.candidate == candidate } ?: throw FileNotFoundException(candidate.displayName)
        opens.merge(candidate.displayName, 1, Int::plus)
        return ByteArrayInputStream(file.bytes)
    }
}

class FakeStore : SyncStore {
    val recordings = mutableMapOf<Pair<String, String>, StoredRecording>()
    val runs = mutableListOf<FakeRun>()

    data class FakeRun(
        val id: Long,
        val trigger: RunTrigger,
        val startedAt: Long,
        var finishedAt: Long? = null,
        var counts: RunCounts? = null,
        var stop: StopReason? = null,
    )

    override suspend fun isHandled(key: RecordingKey): Boolean = synchronized(this) {
        recordings[key.relativePath to key.displayName]?.key == key
    }

    override suspend fun isKnownHash(hash: String): Boolean = synchronized(this) {
        recordings.values.any { it.hash == hash && it.state != RecordingState.REJECTED }
    }

    override suspend fun save(recording: StoredRecording) = synchronized(this) {
        recordings[recording.key.relativePath to recording.key.displayName] = recording
    }

    override suspend fun startRun(trigger: RunTrigger, startedAtMillis: Long): Long = synchronized(this) {
        val id = runs.size + 1L
        runs += FakeRun(id, trigger, startedAtMillis)
        id
    }

    override suspend fun finishRun(id: Long, finishedAtMillis: Long, counts: RunCounts, stop: StopReason?) = synchronized(this) {
        runs.first { it.id == id }.apply {
            finishedAt = finishedAtMillis
            this.counts = counts
            this.stop = stop
        }
        Unit
    }

    override suspend fun lastFinishedRun(): FinishedRun? = synchronized(this) {
        runs.filter { it.finishedAt != null }
            .maxWithOrNull(compareBy<FakeRun>({ it.finishedAt }, { it.id }))
            ?.let { FinishedRun(checkNotNull(it.finishedAt), it.stop) }
    }

    fun stateOf(name: String, path: String = "Recordings/"): RecordingState? = recordings[path to name]?.state
}

/** Answers each upload with the next queued result, or Accepted with a rising ID. */
class FakeUploader(private val results: MutableList<UploadResult> = mutableListOf()) : Uploader {
    val sent = mutableListOf<UploadFile>()
    val sentBytes = mutableListOf<ByteArray>()
    private val nextId = AtomicInteger(100)

    override suspend fun upload(file: UploadFile): UploadResult = synchronized(this) {
        sent += file
        sentBytes += file.open().use { it.readBytes() }
        results.removeFirstOrNull() ?: UploadResult.Accepted(nextId.incrementAndGet().toLong(), replay = false)
    }

    val names: List<String> get() = sent.map { it.displayName }
}

fun session(
    uploader: Uploader,
    backlog: Backlog = Backlog.UploadExisting(cutoffSeconds = 0),
    tagId: Long? = null,
    folderId: Long? = null,
) = SessionProvider { SyncSession(SyncConfig(tagId, folderId, backlog), uploader) }
