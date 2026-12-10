package io.github.jjsmackay.speakeasy

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect

private const val AUDIO_PERMISSION = Manifest.permission.READ_MEDIA_AUDIO

/** True if READ_MEDIA_AUDIO is granted. */
internal fun Context.hasAudioPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, AUDIO_PERMISSION) == PackageManager.PERMISSION_GRANTED

/**
 * Shows [content] once READ_MEDIA_AUDIO is granted. Asks on first open, and re-checks on every
 * resume because the user may grant it from system settings.
 */
@Composable
fun AudioPermissionGate(content: @Composable () -> Unit) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.hasAudioPermission()) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(RequestPermission()) { result ->
        granted = result
    }

    LifecycleResumeEffect(Unit) {
        granted = context.hasAudioPermission()
        onPauseOrDispose {}
    }

    LaunchedEffect(Unit) {
        if (!granted && !asked) {
            asked = true
            launcher.launch(AUDIO_PERMISSION)
        }
    }

    if (granted) {
        content()
    } else {
        PermissionDenied(
            onAskAgain = { launcher.launch(AUDIO_PERMISSION) },
            onOpenSettings = {
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            },
        )
    }
}

@Composable
private fun PermissionDenied(onAskAgain: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.permission_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Text(stringResource(R.string.permission_explanation))
        Button(onClick = onAskAgain) { Text(stringResource(R.string.permission_ask_again)) }
        OutlinedButton(onClick = onOpenSettings) {
            Text(stringResource(R.string.permission_open_settings))
        }
    }
}
