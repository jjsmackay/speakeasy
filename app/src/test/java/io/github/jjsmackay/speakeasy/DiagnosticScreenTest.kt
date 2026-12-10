package io.github.jjsmackay.speakeasy

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DiagnosticScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun settingsButtonOpensSettings() {
        var opened = false
        compose.setContent { DiagnosticScreen(onOpenSettings = { opened = true }) }
        compose.onNodeWithText("Settings").assertHasClickAction().performClick()
        assertTrue(opened)
    }
}
