package io.github.jjsmackay.speakeasy

import android.Manifest
import android.app.Application
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class DiagnosticScreenTest {
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RegisterComposeHost()).around(compose)

    @Before
    fun grantAudio() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
    }

    @Test
    fun backButtonGoesBack() {
        var back = false
        compose.setContent { DiagnosticScreen(onBack = { back = true }) }
        compose.onNodeWithText("Back").assertHasClickAction().performClick()
        assertTrue(back)
    }

    @Test
    fun homeOpensDiagnosticsAndBackReturns() {
        compose.setContent {
            SpeakeasyApp(home = { _, open -> Button(onClick = open) { Text("Diagnostics") } })
        }
        compose.onNodeWithText("Diagnostics").performClick()
        compose.onNodeWithText("Audio under Recordings/").assertExists()
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("Diagnostics").assertExists()
    }

    @Test
    fun homeOpensSettings() {
        compose.setContent {
            SpeakeasyApp(home = { open, _ -> Button(onClick = open) { Text("Settings") } })
        }
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Speakr connection").assertExists()
    }
}
