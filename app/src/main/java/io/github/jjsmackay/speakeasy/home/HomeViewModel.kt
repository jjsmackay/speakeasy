package io.github.jjsmackay.speakeasy.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.jjsmackay.speakeasy.settings.ConnectionStatus
import io.github.jjsmackay.speakeasy.settings.SpeakrSettings
import io.github.jjsmackay.speakeasy.settings.TokenState
import io.github.jjsmackay.speakeasy.sync.Backlog
import io.github.jjsmackay.speakeasy.sync.Candidate
import io.github.jjsmackay.speakeasy.sync.RecordingKey
import io.github.jjsmackay.speakeasy.sync.RecordingState
import io.github.jjsmackay.speakeasy.sync.RunCounts
import io.github.jjsmackay.speakeasy.sync.RunTrigger
import io.github.jjsmackay.speakeasy.sync.SETTLE_MILLIS
import io.github.jjsmackay.speakeasy.sync.StopReason
import io.github.jjsmackay.speakeasy.sync.StoredRecording
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A finished run as Home reports it. */
data class RunSummary(
    val finishedAtMillis: Long,
    val trigger: RunTrigger,
    val counts: RunCounts,
    val stop: StopReason?,
)

/** Whether a sync is running, or requested and waiting for its network. */
enum class SyncActivity { IDLE, QUEUED, RUNNING }

/** What Home reads and does. The app wires it to DataStore, Room, MediaStore and WorkManager. */
interface HomeRepository {
    val settings: Flow<SpeakrSettings>

    /** Handled recordings, most recently modified first, at most [RECENT_LIMIT]. */
    val recent: Flow<List<StoredRecording>>

    val lastRun: Flow<RunSummary?>

    val activity: Flow<SyncActivity>

    /** Checks the saved server and token. */
    suspend fun checkConnection(): ConnectionStatus

    /** Recorder copies on the phone now. */
    suspend fun candidates(): List<Candidate>

    suspend fun syncNow()

    suspend fun chooseBacklog(upload: Boolean)

    /** Clears a rejected recording's state and requests a sync. */
    suspend fun retry(key: RecordingKey)
}

const val RECENT_LIMIT = 50

/** A recording's state as the list shows it. */
sealed interface ItemStatus {
    data class Uploaded(val speakrId: Long?) : ItemStatus

    data object Duplicate : ItemStatus

    data object Skipped : ItemStatus

    data class Rejected(val errorCode: String?) : ItemStatus

    data object Waiting : ItemStatus

    data object NotYetUploaded : ItemStatus
}

data class RecordingItem(val key: RecordingKey, val status: ItemStatus)

data class HomeUiState(
    val loaded: Boolean = false,
    val connection: ConnectionStatus = ConnectionStatus.NotConfigured,
    val backlog: Backlog = Backlog.Unchosen,
    val lastRun: RunSummary? = null,
    val recordings: List<RecordingItem> = emptyList(),
    val activity: SyncActivity = SyncActivity.IDLE,
) {
    /** The backlog question is asked once the connection is ready, and only until answered. */
    val askBacklog: Boolean get() = connection == ConnectionStatus.Ready && backlog == Backlog.Unchosen

    val canSync: Boolean get() = connection != ConnectionStatus.NotConfigured && backlog != Backlog.Unchosen
}

/**
 * Merges what the phone holds with what the store has handled: a handled file shows its stored
 * state; anything else is waiting if modified in the last [SETTLE_MILLIS], or not yet uploaded.
 * Newest first, at most [RECENT_LIMIT].
 */
fun recordingItems(candidates: List<Candidate>, stored: List<StoredRecording>, nowMillis: Long): List<RecordingItem> {
    val byFile = stored.associateBy { it.key.file }
    val onPhone = candidates.mapTo(HashSet()) { it.key.file }
    val phoneItems = candidates.map { c ->
        val record = byFile[c.key.file]?.takeIf { it.key == c.key }
        val status = when {
            record != null -> record.status()
            nowMillis - c.modifiedSeconds * 1000 < SETTLE_MILLIS -> ItemStatus.Waiting
            else -> ItemStatus.NotYetUploaded
        }
        RecordingItem(c.key, status)
    }
    val goneItems = stored.filter { it.key.file !in onPhone }.map { RecordingItem(it.key, it.status()) }
    return (phoneItems + goneItems)
        .sortedWith(compareByDescending<RecordingItem> { it.key.modifiedSeconds }.thenBy { it.key.displayName })
        .take(RECENT_LIMIT)
}

/** A file's path and name, without the size and time that say whether it changed. */
private val RecordingKey.file: Pair<String, String> get() = relativePath to displayName

private fun StoredRecording.status(): ItemStatus = when (state) {
    RecordingState.UPLOADED -> ItemStatus.Uploaded(speakrId)
    RecordingState.DUPLICATE -> ItemStatus.Duplicate
    RecordingState.SKIPPED -> ItemStatus.Skipped
    RecordingState.REJECTED -> ItemStatus.Rejected(errorCode)
}

class HomeViewModel(
    private val repository: HomeRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private val candidates = MutableStateFlow<List<Candidate>>(emptyList())
    private var checkJob: Job? = null
    private var listJob: Job? = null

    init {
        viewModelScope.launch {
            // Re-check whenever the server or token changes, such as on return from Settings.
            repository.settings
                .map { it.url to it.tokenState }
                .distinctUntilChanged()
                .collect { (url, token) -> check(configured = url != null && token == TokenState.SET) }
        }
        viewModelScope.launch {
            repository.settings.collect { s -> _state.update { it.copy(backlog = s.backlog) } }
        }
        viewModelScope.launch {
            repository.activity.collect { a -> _state.update { it.copy(activity = a) } }
        }
        viewModelScope.launch {
            // A finished run may have changed what's on the phone; list it again.
            repository.lastRun.collect { run ->
                _state.update { it.copy(lastRun = run) }
                refresh()
            }
        }
        viewModelScope.launch {
            combine(candidates, repository.recent) { c, r -> recordingItems(c, r, clock()) }
                .collect { items -> _state.update { it.copy(loaded = true, recordings = items) } }
        }
    }

    /** Lists the phone's recordings again, for example when the screen resumes. */
    fun refresh() {
        listJob?.cancel()
        listJob = viewModelScope.launch { candidates.value = repository.candidates() }
    }

    private fun check(configured: Boolean) {
        checkJob?.cancel()
        if (!configured) {
            _state.update { it.copy(connection = ConnectionStatus.NotConfigured) }
            return
        }
        checkJob = viewModelScope.launch {
            _state.update { it.copy(connection = ConnectionStatus.Checking) }
            val status = repository.checkConnection()
            _state.update { it.copy(connection = status) }
        }
    }

    fun syncNow() {
        if (!_state.value.canSync) return
        viewModelScope.launch { repository.syncNow() }
    }

    fun chooseBacklog(upload: Boolean) {
        viewModelScope.launch { repository.chooseBacklog(upload) }
    }

    fun retry(key: RecordingKey) {
        viewModelScope.launch { repository.retry(key) }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { HomeViewModel(AppHomeRepository(checkNotNull(this[APPLICATION_KEY]))) }
        }
    }
}
