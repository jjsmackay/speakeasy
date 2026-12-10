package io.github.jjsmackay.speakeasy.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.jjsmackay.speakeasy.R
import io.github.jjsmackay.speakeasy.speakr.Named
import io.github.jjsmackay.speakeasy.speakr.UnreachableReason

/** Speakr connection settings: server, token, connection check, tag, folder and network. */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val tokenInput by viewModel.tokenInput.collectAsStateWithLifecycle()
    var confirmClear by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.settings_back)) }
        Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleLarge)
        if (!state.loaded) return@Column

        OutlinedTextField(
            value = state.urlInput,
            onValueChange = viewModel::onUrlChange,
            label = { Text(stringResource(R.string.settings_url_label)) },
            placeholder = { Text(stringResource(R.string.settings_url_placeholder)) },
            isError = state.urlError != null,
            supportingText = state.urlError?.let { error -> { Text(stringResource(error.message())) } },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = tokenInput,
            onValueChange = viewModel::onTokenChange,
            label = { Text(stringResource(R.string.settings_token_label)) },
            supportingText = { Text(stringResource(tokenSupportingText(state))) },
            isError = state.tokenSaveFailed || state.tokenClearedForNewServer ||
                state.tokenState == TokenState.UNREADABLE,
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(stringResource(R.string.settings_token_scope_hint), style = MaterialTheme.typography.bodySmall)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = viewModel::save) { Text(stringResource(R.string.settings_save)) }
            OutlinedButton(
                onClick = viewModel::check,
                enabled = state.savedUrl != null && state.tokenState == TokenState.SET,
            ) { Text(stringResource(R.string.settings_check)) }
        }
        ConnectionStatusText(state.status)

        if (state.status == ConnectionStatus.Ready) {
            HorizontalDivider()
            ChoicePicker(
                label = stringResource(R.string.settings_tag_label),
                choices = state.tags,
                selectedId = state.tagId,
                missingText = stringResource(R.string.settings_tag_missing),
                emptyText = null,
                failedText = stringResource(R.string.settings_tags_failed),
                onPick = viewModel::pickTag,
            )
            ChoicePicker(
                label = stringResource(R.string.settings_folder_label),
                choices = state.folders,
                selectedId = state.folderId,
                missingText = stringResource(R.string.settings_folder_missing),
                emptyText = stringResource(R.string.settings_no_folders),
                failedText = stringResource(R.string.settings_folders_failed),
                onPick = viewModel::pickFolder,
            )
        }

        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_wifi_only))
                Text(stringResource(R.string.settings_wifi_only_detail), style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = state.wifiOnly, onCheckedChange = viewModel::setWifiOnly)
        }

        HorizontalDivider()
        OutlinedButton(onClick = { confirmClear = true }) { Text(stringResource(R.string.settings_clear)) }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.settings_clear_title)) },
            text = { Text(stringResource(R.string.settings_clear_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    viewModel.clear()
                }) { Text(stringResource(R.string.settings_clear_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.settings_cancel)) }
            },
        )
    }
}

private fun UrlError.message(): Int = when (this) {
    UrlError.NOT_HTTPS -> R.string.settings_url_not_https
    UrlError.INVALID -> R.string.settings_url_invalid
}

private fun tokenSupportingText(state: SettingsUiState): Int = when {
    state.tokenSaveFailed -> R.string.settings_token_save_failed
    state.tokenClearedForNewServer -> R.string.settings_token_cleared_new_server
    state.tokenState == TokenState.SET -> R.string.settings_token_set
    state.tokenState == TokenState.UNREADABLE -> R.string.settings_token_unreadable
    else -> R.string.settings_token_not_set
}

@Composable
internal fun ConnectionStatusText(status: ConnectionStatus) {
    val text = when (status) {
        ConnectionStatus.NotConfigured -> stringResource(R.string.status_not_configured)
        ConnectionStatus.Checking -> stringResource(R.string.status_checking)
        ConnectionStatus.Ready -> stringResource(R.string.status_ready)
        is ConnectionStatus.MissingScopes ->
            if (status.scopes.isEmpty()) {
                stringResource(R.string.status_forbidden)
            } else {
                stringResource(R.string.status_missing_scopes, status.scopes.joinToString(", "))
            }
        ConnectionStatus.Rejected -> stringResource(R.string.status_rejected)
        is ConnectionStatus.Unreachable ->
            stringResource(R.string.status_unreachable, stringResource(status.reason.message()))
        is ConnectionStatus.Failed ->
            stringResource(R.string.status_failed, status.code, status.errorCode ?: "-")
    }
    val colour = when (status) {
        ConnectionStatus.Ready -> MaterialTheme.colorScheme.primary
        ConnectionStatus.NotConfigured, ConnectionStatus.Checking -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.error
    }
    Text(text, color = colour)
}

private fun UnreachableReason.message(): Int = when (this) {
    UnreachableReason.HOST_NOT_FOUND -> R.string.reason_host_not_found
    UnreachableReason.CONNECTION_REFUSED -> R.string.reason_connection_refused
    UnreachableReason.TIMED_OUT -> R.string.reason_timed_out
    UnreachableReason.TLS_FAILED -> R.string.reason_tls_failed
    UnreachableReason.NETWORK -> R.string.reason_network
}

/**
 * A dropdown of [choices] by name plus "None". A [selectedId] the server no longer lists shows
 * as missing and stays stored until the user picks again.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoicePicker(
    label: String,
    choices: Choices,
    selectedId: Long?,
    missingText: String,
    emptyText: String?,
    failedText: String,
    onPick: (Long?) -> Unit,
) {
    when (choices) {
        Choices.None -> return
        Choices.Loading -> return Text(stringResource(R.string.settings_loading_choices, label))
        Choices.Failed -> return Text(failedText, color = MaterialTheme.colorScheme.error)
        is Choices.Loaded -> Unit
    }
    val items: List<Named> = choices.items
    val none = stringResource(R.string.settings_none)
    val selected = items.firstOrNull { it.id == selectedId }
    val missing = selectedId != null && selected == null
    val shown = when {
        selected != null -> selected.name
        missing -> stringResource(R.string.settings_missing_value)
        else -> none
    }
    val note = when {
        missing -> missingText
        items.isEmpty() -> emptyText
        else -> null
    }
    var expanded by remember { mutableStateOf(false) }

    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = shown,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            isError = missing,
            supportingText = note?.let { { Text(it) } },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text(none) }, onClick = {
                expanded = false
                onPick(null)
            })
            for (item in items) {
                DropdownMenuItem(text = { Text(item.name) }, onClick = {
                    expanded = false
                    onPick(item.id)
                })
            }
        }
    }
}
