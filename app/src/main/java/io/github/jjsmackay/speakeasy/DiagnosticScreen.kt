package io.github.jjsmackay.speakeasy

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Throwaway diagnostic: what MediaStore holds under Recordings/ and what change events arrive. */
@Composable
fun DiagnosticScreen(onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val monitor = remember { RecordingsMonitor(context.contentResolver, scope) }
    val rows by monitor.rows.collectAsStateWithLifecycle()
    val events by monitor.events.collectAsStateWithLifecycle()

    LifecycleStartEffect(monitor) {
        monitor.start()
        onStopOrDispose { monitor.stop() }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Temporary entry point until recording-upload gives settings a place on the home screen.
        item {
            Button(onClick = onOpenSettings) { Text(stringResource(R.string.diagnostic_open_settings)) }
        }
        item { SectionTitle(stringResource(R.string.diagnostic_recordings_title)) }
        val current = rows
        when {
            current == null -> item { Text(stringResource(R.string.diagnostic_loading)) }
            current.isEmpty() -> item { Text(stringResource(R.string.diagnostic_no_recordings)) }
            else -> items(current, key = { it.id }) { RecordingCard(it) }
        }

        item { SectionTitle(stringResource(R.string.diagnostic_events_title)) }
        if (events.isEmpty()) {
            item { Text(stringResource(R.string.diagnostic_no_events)) }
        } else {
            items(events) { event ->
                Text(
                    stringResource(R.string.diagnostic_event, event.time, event.flags, event.uri),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun RecordingCard(row: RecordingRow) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Text(row.displayName, style = MaterialTheme.typography.titleSmall)
            Field(R.string.field_size, row.sizeBytes.toString())
            Field(R.string.field_mime, row.mimeType)
            Field(R.string.field_added, row.dateAdded)
            Field(R.string.field_modified, row.dateModified)
            Field(R.string.field_path, row.relativePath)
            Field(R.string.field_pending, row.pending.toString())
            Field(R.string.field_owner, row.ownerPackage)
        }
    }
}

@Composable
private fun Field(@StringRes label: Int, value: String) {
    Text(stringResource(label, value), style = MaterialTheme.typography.bodySmall)
}
