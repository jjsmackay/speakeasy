package io.github.jjsmackay.speakeasy.home

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.jjsmackay.speakeasy.R
import io.github.jjsmackay.speakeasy.formatLocalTime
import io.github.jjsmackay.speakeasy.settings.ConnectionStatus
import io.github.jjsmackay.speakeasy.settings.ConnectionStatusText
import io.github.jjsmackay.speakeasy.sync.RecordingKey
import io.github.jjsmackay.speakeasy.sync.RunTrigger
import io.github.jjsmackay.speakeasy.sync.StopReason
import java.time.Instant

/** The app's start screen: connection, backlog choice, last run, recent recordings, "Sync now". */
@Composable
fun HomeScreen(
    onOpenSettings: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: HomeViewModel = viewModel(factory = HomeViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        // A recording may have arrived while the app was away.
        viewModel.refresh()
        onPauseOrDispose {}
    }
    HomeContent(
        state = state,
        onOpenSettings = onOpenSettings,
        onOpenDiagnostics = onOpenDiagnostics,
        onSyncNow = viewModel::syncNow,
        onChooseBacklog = viewModel::chooseBacklog,
        onRetry = viewModel::retry,
        modifier = modifier,
    )
}

@Composable
fun HomeContent(
    state: HomeUiState,
    onOpenSettings: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onSyncNow: () -> Unit,
    onChooseBacklog: (upload: Boolean) -> Unit,
    onRetry: (RecordingKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
        }
        item { Connection(state.connection, onOpenSettings) }
        if (state.askBacklog) item { BacklogCard(onChooseBacklog) }
        item { SyncRow(state, onSyncNow) }
        item { LastRun(state.lastRun) }
        item { Text(stringResource(R.string.home_recent_title), style = MaterialTheme.typography.titleMedium) }
        if (state.loaded && state.recordings.isEmpty()) {
            item { Text(stringResource(R.string.home_no_recordings)) }
        }
        items(state.recordings, key = { it.key.relativePath + it.key.displayName }) { RecordingRow(it, onRetry) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenSettings) { Text(stringResource(R.string.home_open_settings)) }
                OutlinedButton(onClick = onOpenDiagnostics) { Text(stringResource(R.string.home_open_diagnostics)) }
            }
        }
    }
}

@Composable
private fun Connection(status: ConnectionStatus, onOpenSettings: () -> Unit) {
    if (status == ConnectionStatus.NotConfigured) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_not_set_up))
            Button(onClick = onOpenSettings) { Text(stringResource(R.string.home_set_up)) }
        }
    } else {
        ConnectionStatusText(status)
    }
}

@Composable
private fun BacklogCard(onChoose: (upload: Boolean) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_backlog_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.home_backlog_body))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onChoose(true) }) { Text(stringResource(R.string.home_backlog_upload)) }
                OutlinedButton(onClick = { onChoose(false) }) { Text(stringResource(R.string.home_backlog_skip)) }
            }
        }
    }
}

@Composable
private fun SyncRow(state: HomeUiState, onSyncNow: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = onSyncNow, enabled = state.canSync && state.activity != SyncActivity.RUNNING) {
            Text(stringResource(R.string.home_sync_now))
        }
        when (state.activity) {
            SyncActivity.RUNNING -> Text(stringResource(R.string.home_syncing))
            SyncActivity.QUEUED -> Text(stringResource(R.string.home_queued))
            SyncActivity.IDLE -> Unit
        }
    }
}

@Composable
private fun LastRun(run: RunSummary?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.home_last_run_title), style = MaterialTheme.typography.titleMedium)
        if (run == null) {
            Text(stringResource(R.string.home_no_runs))
            return@Column
        }
        Text(
            stringResource(
                R.string.home_last_run_when,
                formatLocalTime(Instant.ofEpochMilli(run.finishedAtMillis)),
                stringResource(run.trigger.label()),
            ),
        )
        val c = run.counts
        Text(stringResource(R.string.home_counts, c.uploaded, c.duplicate, c.rejected, c.skipped, c.waiting))
        run.stop?.let { stop ->
            val colour = when (stop) {
                // Unreachable is "try again later", not an error to alarm anyone with.
                StopReason.UNREACHABLE, StopReason.RATE_LIMITED, StopReason.NO_BACKLOG_CHOICE,
                StopReason.INTERRUPTED,
                ->
                    MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.colorScheme.error
            }
            Text(stringResource(stop.message()), color = colour)
        }
    }
}

@Composable
private fun RecordingRow(item: RecordingItem, onRetry: (RecordingKey) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(item.key.displayName)
            Text(statusText(item.status), style = MaterialTheme.typography.bodySmall)
        }
        if (item.status is ItemStatus.Rejected) {
            TextButton(onClick = { onRetry(item.key) }) { Text(stringResource(R.string.item_retry)) }
        }
    }
}

@Composable
private fun statusText(status: ItemStatus): String = when (status) {
    is ItemStatus.Uploaded ->
        status.speakrId?.let { stringResource(R.string.item_uploaded_id, it) } ?: stringResource(R.string.item_uploaded)
    ItemStatus.Duplicate -> stringResource(R.string.item_duplicate)
    ItemStatus.Skipped -> stringResource(R.string.item_skipped)
    // The code was checked against [a-z0-9_] when it was parsed, so it can't carry the token.
    is ItemStatus.Rejected ->
        status.errorCode?.let { stringResource(R.string.item_rejected_code, it) } ?: stringResource(R.string.item_rejected)
    ItemStatus.Waiting -> stringResource(R.string.item_waiting)
    ItemStatus.NotYetUploaded -> stringResource(R.string.item_not_yet)
}

@StringRes
private fun RunTrigger.label(): Int = when (this) {
    RunTrigger.MANUAL -> R.string.trigger_manual
    RunTrigger.BACKLOG -> R.string.trigger_backlog
    RunTrigger.RETRY -> R.string.trigger_retry
    RunTrigger.BACKOFF -> R.string.trigger_backoff
    RunTrigger.NEW_AUDIO -> R.string.trigger_new_audio
    RunTrigger.PERIODIC -> R.string.trigger_periodic
    RunTrigger.SETTLE, RunTrigger.RATE_LIMIT -> R.string.trigger_automatic
}

@StringRes
private fun StopReason.message(): Int = when (this) {
    StopReason.NOT_CONFIGURED -> R.string.stop_not_configured
    StopReason.NO_BACKLOG_CHOICE -> R.string.stop_no_backlog_choice
    StopReason.AUTH_FAILED -> R.string.stop_auth_failed
    StopReason.WRONG_URL -> R.string.stop_wrong_url
    StopReason.RATE_LIMITED -> R.string.stop_rate_limited
    StopReason.QUOTA_FULL -> R.string.stop_quota_full
    StopReason.SERVER_ERROR -> R.string.stop_server_error
    StopReason.UNREACHABLE -> R.string.stop_unreachable
    StopReason.FAILED -> R.string.stop_failed
    StopReason.INTERRUPTED -> R.string.stop_interrupted
}
