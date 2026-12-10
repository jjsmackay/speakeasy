package io.github.jjsmackay.speakeasy.home

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.jjsmackay.speakeasy.data.SyncDao
import io.github.jjsmackay.speakeasy.data.SyncDatabase
import io.github.jjsmackay.speakeasy.settings.ConnectionStatus
import io.github.jjsmackay.speakeasy.settings.KeystoreTokenCipher
import io.github.jjsmackay.speakeasy.settings.SettingsStore
import io.github.jjsmackay.speakeasy.settings.SpeakrSettings
import io.github.jjsmackay.speakeasy.settings.connectionStatusOf
import io.github.jjsmackay.speakeasy.settings.speakrDataStore
import io.github.jjsmackay.speakeasy.speakr.SpeakrClient
import io.github.jjsmackay.speakeasy.sync.Candidate
import io.github.jjsmackay.speakeasy.sync.MediaStoreRecordingSource
import io.github.jjsmackay.speakeasy.sync.RecordingKey
import io.github.jjsmackay.speakeasy.sync.RecordingSource
import io.github.jjsmackay.speakeasy.sync.RunTrigger
import io.github.jjsmackay.speakeasy.sync.StoredRecording
import io.github.jjsmackay.speakeasy.sync.SyncScheduler
import io.github.jjsmackay.speakeasy.sync.SyncWorkNames
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** [HomeRepository] on the app's DataStore, Room database, MediaStore and WorkManager. */
class AppHomeRepository internal constructor(
    private val store: SettingsStore,
    private val dao: SyncDao,
    private val source: RecordingSource,
    private val workManager: WorkManager,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
) : HomeRepository {
    constructor(context: Context) : this(
        store = SettingsStore(context.applicationContext.speakrDataStore, KeystoreTokenCipher()),
        dao = SyncDatabase.get(context.applicationContext).dao(),
        source = MediaStoreRecordingSource(context.applicationContext.contentResolver),
        workManager = WorkManager.getInstance(context.applicationContext),
    )

    private val scheduler = SyncScheduler(workManager) { store.settings.first().wifiOnly }

    override val settings: Flow<SpeakrSettings> = store.settings

    override val recent: Flow<List<StoredRecording>> = dao.recent(RECENT_LIMIT).map { rows -> rows.map { it.toStored() } }

    override val lastRun: Flow<RunSummary?> = dao.lastFinishedRun().map { run ->
        run?.let { RunSummary(checkNotNull(it.finishedAtMillis), it.trigger, it.counts, it.stopReason) }
    }

    override val activity: Flow<SyncActivity> = workManager.getWorkInfosByTagFlow(SyncWorkNames.TAG).map { infos ->
        when {
            infos.any { it.state == WorkInfo.State.RUNNING } -> SyncActivity.RUNNING
            infos.any { it.state == WorkInfo.State.ENQUEUED && SyncWorkNames.SYNC in it.tags } -> SyncActivity.QUEUED
            else -> SyncActivity.IDLE
        }
    }

    override suspend fun checkConnection(): ConnectionStatus {
        val url = store.settings.first().url ?: return ConnectionStatus.NotConfigured
        val token = store.token() ?: return ConnectionStatus.NotConfigured
        return connectionStatusOf(SpeakrClient(url, token).tokenInfo())
    }

    override suspend fun candidates(): List<Candidate> =
        try {
            source.list()
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: IOException) {
            emptyList()
        }

    override suspend fun syncNow() = scheduler.syncNow()

    override suspend fun chooseBacklog(upload: Boolean) {
        val now = nowSeconds()
        store.chooseBacklog(upload, now)
        if (upload) {
            scheduler.requestRunAfterCurrent(RunTrigger.BACKLOG)
        } else {
            scheduler.skipExisting(now)
        }
    }

    override suspend fun retry(key: RecordingKey) {
        dao.clearRejected(key.relativePath, key.displayName)
        scheduler.requestRunAfterCurrent(RunTrigger.RETRY)
    }
}
