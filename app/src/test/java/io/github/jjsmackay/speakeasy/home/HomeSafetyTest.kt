package io.github.jjsmackay.speakeasy.home

import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.SemanticsMatcher
import io.github.jjsmackay.speakeasy.RegisterComposeHost
import io.github.jjsmackay.speakeasy.SpeakeasyApp
import io.github.jjsmackay.speakeasy.settings.connectionStatusOf
import io.github.jjsmackay.speakeasy.speakr.SpeakrClient
import io.github.jjsmackay.speakeasy.sync.FakeSource
import io.github.jjsmackay.speakeasy.sync.FakeStore
import io.github.jjsmackay.speakeasy.sync.NOW_MILLIS
import io.github.jjsmackay.speakeasy.sync.RunCounts
import io.github.jjsmackay.speakeasy.sync.RunTrigger
import io.github.jjsmackay.speakeasy.sync.StopReason
import io.github.jjsmackay.speakeasy.sync.SyncEngine
import io.github.jjsmackay.speakeasy.sync.Uploader
import io.github.jjsmackay.speakeasy.sync.recording
import io.github.jjsmackay.speakeasy.sync.session
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** "Permission missing" and "Error echo" from specs/sync-status/spec.md. */
@RunWith(RobolectricTestRunner::class)
class HomeSafetyTest {
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RegisterComposeHost()).around(compose)

    private val token = "made-up-token-5678"
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun homeAsksForAudioAccessBeforeAnythingElse() {
        compose.setContent { SpeakeasyApp(home = { _, _ -> Text("Home body") }) }
        compose.onNodeWithText("Audio access needed").assertExists()
        compose.onNodeWithText("Home body").assertDoesNotExist()
    }

    /** Every text on screen, joined. */
    private fun screenText(): String =
        compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            .joinToString("\n") { it.text }

    @Test
    fun anEchoedTokenNeverReachesTheScreen() = runBlocking {
        val echo = """{"error": "Bearer $token is not allowed", "code": "Bearer $token"}"""
        server.enqueue(MockResponse.Builder().code(400).body(echo).build())
        server.enqueue(MockResponse.Builder().code(500).body(echo).build())
        val client = SpeakrClient(server.url("").toString().trimEnd('/'), token)

        // A rejected upload, through the engine into the store.
        val source = FakeSource(recording("Broken.m4a"))
        val store = FakeStore()
        SyncEngine(source, store, session(Uploader(client::upload)), clock = { NOW_MILLIS }).run(RunTrigger.MANUAL)
        // A failed connection check.
        val connection = connectionStatusOf(client.tokenInfo())

        val state = HomeUiState(
            loaded = true,
            connection = connection,
            recordings = recordingItems(source.list(), store.recordings.values.toList(), NOW_MILLIS),
        )
        compose.setContent { HomeContent(state, {}, {}, {}, {}, {}) }

        val text = screenText()
        assertTrue(text, text.contains("Rejected"))
        assertTrue(text, text.contains("HTTP 500"))
        assertFalse(text, text.contains(token))
        assertFalse(text, text.contains("not allowed"))
    }

    @Test
    fun wrongUrlStopIsShownAsAServerUrlProblem() {
        val run = RunSummary(NOW_MILLIS, RunTrigger.MANUAL, RunCounts(), StopReason.WRONG_URL)
        compose.setContent { HomeContent(HomeUiState(loaded = true, lastRun = run), {}, {}, {}, {}, {}) }
        val text = screenText()
        assertTrue(text, text.contains("server URL"))
        assertTrue(text, text.contains("won't retry"))
    }
}
