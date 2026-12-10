package io.github.jjsmackay.speakeasy.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jjsmackay.speakeasy.R

/** The app's start screen: sync state, and entries to Settings and Diagnostics. */
@Composable
fun HomeScreen(onOpenSettings: () -> Unit, onOpenDiagnostics: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOpenSettings) { Text(stringResource(R.string.home_open_settings)) }
            OutlinedButton(onClick = onOpenDiagnostics) { Text(stringResource(R.string.home_open_diagnostics)) }
        }
    }
}
