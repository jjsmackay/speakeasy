package io.github.jjsmackay.speakeasy.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import io.github.jjsmackay.speakeasy.sync.FinishedRun
import io.github.jjsmackay.speakeasy.sync.RecordingKey
import io.github.jjsmackay.speakeasy.sync.RecordingState
import io.github.jjsmackay.speakeasy.sync.RunCounts
import io.github.jjsmackay.speakeasy.sync.RunTrigger
import io.github.jjsmackay.speakeasy.sync.StopReason
import io.github.jjsmackay.speakeasy.sync.StoredRecording
import io.github.jjsmackay.speakeasy.sync.SyncStore
import kotlinx.coroutines.flow.Flow

/** A handled recording. One row per path and name; a changed file replaces its row. */
@Entity(
    tableName = "recording",
    primaryKeys = ["relative_path", "display_name"],
    indices = [Index("hash")],
)
data class RecordingEntity(
    @ColumnInfo(name = "relative_path") val relativePath: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    @ColumnInfo(name = "modified_seconds") val modifiedSeconds: Long,
    val hash: String,
    val state: RecordingState,
    @ColumnInfo(name = "speakr_id") val speakrId: Long?,
    @ColumnInfo(name = "error_code") val errorCode: String?,
    @ColumnInfo(name = "updated_at") val updatedAtMillis: Long,
) {
    val key: RecordingKey get() = RecordingKey(relativePath, displayName, sizeBytes, modifiedSeconds)

    fun toStored(): StoredRecording = StoredRecording(key, hash, state, speakrId, errorCode, updatedAtMillis)
}

/** One sync run. [finishedAtMillis] is null while it runs, or if the process died during it. */
@Entity(tableName = "run")
data class RunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trigger: RunTrigger,
    @ColumnInfo(name = "started_at") val startedAtMillis: Long,
    @ColumnInfo(name = "finished_at") val finishedAtMillis: Long? = null,
    val uploaded: Int = 0,
    val duplicate: Int = 0,
    val rejected: Int = 0,
    val skipped: Int = 0,
    val waiting: Int = 0,
    @ColumnInfo(name = "stop_reason") val stopReason: StopReason? = null,
) {
    val counts: RunCounts get() = RunCounts(uploaded, duplicate, rejected, skipped, waiting)
}

@Dao
interface SyncDao {
    @Query(
        """SELECT EXISTS(SELECT 1 FROM recording WHERE relative_path = :path AND display_name = :name
        AND size_bytes = :size AND modified_seconds = :modified)""",
    )
    suspend fun isHandled(path: String, name: String, size: Long, modified: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM recording WHERE hash = :hash AND state != 'REJECTED')")
    suspend fun isKnownHash(hash: String): Boolean

    @Upsert
    suspend fun upsert(recording: RecordingEntity)

    @Query("SELECT * FROM recording ORDER BY modified_seconds DESC, display_name LIMIT :limit")
    fun recent(limit: Int): Flow<List<RecordingEntity>>

    /** Clears a rejected file's row so the next run considers it again. Returns rows removed. */
    @Query("DELETE FROM recording WHERE relative_path = :path AND display_name = :name AND state = 'REJECTED'")
    suspend fun clearRejected(path: String, name: String): Int

    @Insert
    suspend fun insertRun(run: RunEntity): Long

    @Query(
        """UPDATE run SET finished_at = :finishedAt, uploaded = :uploaded, duplicate = :duplicate,
        rejected = :rejected, skipped = :skipped, waiting = :waiting, stop_reason = :stop WHERE id = :id""",
    )
    suspend fun finishRun(
        id: Long,
        finishedAt: Long,
        uploaded: Int,
        duplicate: Int,
        rejected: Int,
        skipped: Int,
        waiting: Int,
        stop: StopReason?,
    )

    @Query("SELECT * FROM run WHERE finished_at IS NOT NULL ORDER BY finished_at DESC, id DESC LIMIT 1")
    fun lastFinishedRun(): Flow<RunEntity?>

    @Query("SELECT * FROM run WHERE finished_at IS NOT NULL ORDER BY finished_at DESC, id DESC LIMIT 1")
    suspend fun lastFinishedRunNow(): RunEntity?
}

@Database(entities = [RecordingEntity::class, RunEntity::class], version = 1, exportSchema = true)
abstract class SyncDatabase : RoomDatabase() {
    abstract fun dao(): SyncDao

    companion object {
        @Volatile private var instance: SyncDatabase? = null

        fun get(context: Context): SyncDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, SyncDatabase::class.java, "sync.db")
                .build()
                .also { instance = it }
        }
    }
}

/** [SyncStore] on Room. */
class RoomSyncStore(private val dao: SyncDao) : SyncStore {
    override suspend fun isHandled(key: RecordingKey): Boolean =
        dao.isHandled(key.relativePath, key.displayName, key.sizeBytes, key.modifiedSeconds)

    override suspend fun isKnownHash(hash: String): Boolean = dao.isKnownHash(hash)

    override suspend fun save(recording: StoredRecording) {
        val key = recording.key
        dao.upsert(
            RecordingEntity(
                relativePath = key.relativePath,
                displayName = key.displayName,
                sizeBytes = key.sizeBytes,
                modifiedSeconds = key.modifiedSeconds,
                hash = recording.hash,
                state = recording.state,
                speakrId = recording.speakrId,
                errorCode = recording.errorCode,
                updatedAtMillis = recording.updatedAtMillis,
            ),
        )
    }

    override suspend fun startRun(trigger: RunTrigger, startedAtMillis: Long): Long =
        dao.insertRun(RunEntity(trigger = trigger, startedAtMillis = startedAtMillis))

    override suspend fun finishRun(id: Long, finishedAtMillis: Long, counts: RunCounts, stop: StopReason?) {
        dao.finishRun(
            id,
            finishedAtMillis,
            counts.uploaded,
            counts.duplicate,
            counts.rejected,
            counts.skipped,
            counts.waiting,
            stop,
        )
    }

    override suspend fun lastFinishedRun(): FinishedRun? =
        dao.lastFinishedRunNow()?.let { FinishedRun(checkNotNull(it.finishedAtMillis), it.stopReason) }
}
