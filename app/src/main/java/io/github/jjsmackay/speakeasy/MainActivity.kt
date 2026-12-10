package io.github.jjsmackay.speakeasy

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.jjsmackay.speakeasy.home.HomeScreen
import io.github.jjsmackay.speakeasy.settings.SettingsScreen
import kotlinx.serialization.Serializable

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { SpeakeasyApp() }
    }
}

@Serializable
data object HomeRoute

@Serializable
data object SettingsRoute

@Serializable
data object DiagnosticsRoute

@Composable
fun SpeakeasyApp(
    navController: NavHostController = rememberNavController(),
    home: @Composable (onOpenSettings: () -> Unit, onOpenDiagnostics: () -> Unit) -> Unit = { settings, diagnostics ->
        HomeScreen(onOpenSettings = settings, onOpenDiagnostics = diagnostics)
    },
) {
    val context = LocalContext.current
    val colours = if (isSystemInDarkTheme()) {
        dynamicDarkColorScheme(context)
    } else {
        dynamicLightColorScheme(context)
    }
    MaterialTheme(colorScheme = colours) {
        Scaffold(modifier = Modifier.fillMaxSize()) { padding ->
            NavHost(
                navController = navController,
                startDestination = HomeRoute,
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                composable<HomeRoute> {
                    // Everything else needs the recordings, so Home asks before anything else.
                    AudioPermissionGate {
                        home(
                            { navController.navigate(SettingsRoute) { launchSingleTop = true } },
                            { navController.navigate(DiagnosticsRoute) { launchSingleTop = true } },
                        )
                    }
                }
                composable<SettingsRoute> { SettingsScreen(onBack = { navController.popBackStack() }) }
                composable<DiagnosticsRoute> {
                    AudioPermissionGate { DiagnosticScreen(onBack = { navController.popBackStack() }) }
                }
            }
        }
    }
}
