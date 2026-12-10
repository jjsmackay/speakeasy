package io.github.jjsmackay.speakeasy.settings

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.jjsmackay.speakeasy.RegisterComposeHost
import io.github.jjsmackay.speakeasy.speakr.SpeakrClient
import io.github.jjsmackay.speakeasy.sync.SyncScheduler
import io.github.jjsmackay.speakeasy.sync.SyncWorkNames
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Drives [SettingsViewModel] and [SettingsScreen] against a fake Speakr. Every client the view
 * model asks for talks to the mock server, whatever URL it was saved with; [clientUrls] records
 * which URL that was.
 */
@RunWith(RobolectricTestRunner::class)
class SettingsViewModelTest {
    private val compose = createComposeRule()
    private val folder = TemporaryFolder()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(folder).around(RegisterComposeHost()).around(compose)

    private lateinit var scope: CoroutineScope
    private lateinit var store: SettingsStore
    private lateinit var server: MockWebServer
    private lateinit var workManager: WorkManager
    private lateinit var scheduler: SyncScheduler
    private val viewModelStores = mutableListOf<ViewModelStore>()

    /** Requests the server saw, as path and `Authorization` header. */
    private val requests = CopyOnWriteArrayList<Pair<String, String?>>()
    private val clientUrls = CopyOnWriteArrayList<String>()

    @Volatile private var tagsBody = """{"tags": [{"id": 1, "name": "Work Meetings"}, {"id": 7, "name": "Voice notes"}]}"""

    @Volatile private var foldersBody = """[{"id": 5, "name": "Client Calls"}]"""

    @Before
    fun setUp() {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val file = File(folder.root, "speakr_settings.preferences_pb")
        store = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { file }, FakeTokenCipher())
        WorkManagerTestInitHelper.initializeTestWorkManager(
            ApplicationProvider.getApplicationContext<Application>(),
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        workManager = WorkManager.getInstance(ApplicationProvider.getApplicationContext<Application>())
        scheduler = SyncScheduler(workManager) { store.settings.first().wifiOnly }
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                requests += path to request.headers["Authorization"]
                val body = when (path) {
                    "/api/v1/tokens/current" -> """{"name": "Speakeasy", "scopes": ["upload", "read"]}"""
                    "/api/v1/tags" -> tagsBody
                    "/api/v1/folders" -> foldersBody
                    else -> return MockResponse.Builder().code(404).build()
                }
                return MockResponse.Builder().code(200).body(body).build()
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        viewModelStores.forEach { it.clear() }
        server.close()
        scope.cancel()
    }

    private fun newViewModel(): SettingsViewModel {
        val owner = ViewModelStore().also { viewModelStores += it }
        val base = server.url("/").toString().trimEnd('/')
        val factory = viewModelFactory {
            initializer {
                SettingsViewModel(store, onSaved = { scheduler.armAfterSettingsSaved() }) { url, token ->
                    clientUrls += url
                    SpeakrClient(base, token)
                }
            }
        }
        return ViewModelProvider.create(owner, factory)[SettingsViewModel::class]
    }

    private fun show(vm: SettingsViewModel) {
        compose.setContent { SettingsScreen(onBack = {}, viewModel = vm) }
    }

    private fun SettingsViewModel.awaitState(condition: (SettingsUiState) -> Boolean) = await { condition(state.value) }

    /** Runs the main looper until [condition] holds. Work on IO posts its results back to it. */
    private fun await(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) break
            if (System.currentTimeMillis() > deadline) throw AssertionError("Timed out; server saw $requests")
            Thread.sleep(10)
        }
        compose.waitForIdle()
    }

    private fun SettingsViewModel.awaitLists() = awaitState {
        it.status == ConnectionStatus.Ready && it.tags is Choices.Loaded && it.folders is Choices.Loaded
    }

    private fun configure(tagId: Long? = null, folderId: Long? = null) = runBlocking {
        store.setUrl("https://speakr.example.com")
        store.setToken("made-up-token")
        store.setTagId(tagId)
        store.setFolderId(folderId)
    }

    private fun text(value: String) = compose.onNodeWithText(value).performScrollTo().assertIsDisplayed()

    @Test
    fun plainHttpIsRefusedWithTheHttpsMessage() {
        val vm = newViewModel()
        show(vm)
        vm.awaitState { it.loaded }

        vm.onUrlChange("http://speakr.example.com")
        vm.save()

        assertEquals(UrlError.NOT_HTTPS, vm.state.value.urlError)
        text("The URL must start with https://")
        assertNull(runBlocking { store.settings.first().url })
        assertTrue(requests.isEmpty())
    }

    /** The network each armed trigger waits for, or null for a trigger not armed. */
    private fun armedNetworks(): List<NetworkType?> = listOf(SyncWorkNames.ON_AUDIO, SyncWorkNames.PERIODIC).map { name ->
        workManager.getWorkInfosForUniqueWork(name).get()
            .singleOrNull { it.state == WorkInfo.State.ENQUEUED }
            ?.constraints?.requiredNetworkType
    }

    @Test
    fun savingSettingsArmsTheTriggers() {
        val vm = newViewModel()
        show(vm)
        vm.awaitState { it.loaded }
        assertEquals(listOf(null, null), armedNetworks())

        vm.onUrlChange("https://speakr.example.com")
        vm.onTokenChange("made-up-token")
        vm.save()
        await { armedNetworks() == listOf(NetworkType.CONNECTED, NetworkType.CONNECTED) }
    }

    @Test
    fun turningOnWifiOnlyReArmsOnUnmetered() {
        configure()
        val vm = newViewModel()
        show(vm)
        vm.awaitLists()
        runBlocking { scheduler.armAtStart() }
        assertEquals(listOf(NetworkType.CONNECTED, NetworkType.CONNECTED), armedNetworks())

        vm.setWifiOnly(true)
        await { armedNetworks() == listOf(NetworkType.UNMETERED, NetworkType.UNMETERED) }
    }

    @Test
    fun saveStoresThenChecks() {
        val vm = newViewModel()
        show(vm)
        vm.awaitState { it.loaded }

        vm.onUrlChange("https://speakr.example.com/")
        vm.onTokenChange("made-up-token")
        vm.save()
        vm.awaitLists()

        assertEquals("https://speakr.example.com", runBlocking { store.settings.first().url })
        assertEquals("", vm.tokenInput.value)
        assertEquals(listOf("https://speakr.example.com"), clientUrls.distinct())
        assertEquals("/api/v1/tokens/current" to "Bearer made-up-token", requests.first())
        text("Connected. The token has the scopes Speakeasy needs.")
    }

    @Test
    fun savedTagMissingFromTheServerShowsAsMissingAndStays() {
        configure(tagId = 99)
        val vm = newViewModel()
        show(vm)
        vm.awaitLists()

        text("Missing")
        text("The saved tag no longer exists on the server. Pick another.")
        assertEquals(99L, vm.state.value.tagId)
        assertEquals(99L, runBlocking { store.settings.first().tagId })
    }

    @Test
    fun emptyFolderListOffersOnlyNone() {
        foldersBody = "[]"
        configure(tagId = 7)
        val vm = newViewModel()
        show(vm)
        vm.awaitLists()

        text("No folders are available on this server.")
        // The tag shows by name, so the only "None" before opening is the folder field.
        compose.onNodeWithText("None").performScrollTo().performClick()
        compose.waitForIdle()
        // The field and one menu item; no folder names.
        compose.onAllNodesWithText("None").fetchSemanticsNodes().let { assertEquals(2, it.size) }
        compose.onAllNodesWithText("Client Calls").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }

    @Test
    fun clearWithConfirmReturnsToUnconfigured() {
        configure(tagId = 7, folderId = 5)
        runBlocking { store.setWifiOnly(true) }
        val vm = newViewModel()
        show(vm)
        vm.awaitLists()

        compose.onNodeWithText("Clear settings").performScrollTo().performClick()
        compose.onNodeWithText("Clear").performClick()
        vm.awaitState { it == SettingsUiState(loaded = true) }

        text("Enter the server URL and token, then save.")
        text("Token not set.")
        assertEquals(SpeakrSettings(), runBlocking { store.settings.first() })
        assertNull(runBlocking { store.token() })
    }

    @Test
    fun pickedTagAndFolderShowByNameOnReopen() {
        configure()
        val first = newViewModel()
        first.awaitLists()
        first.pickTag(7)
        first.pickFolder(5)
        await {
            runBlocking { store.settings.first() }.let { it.tagId == 7L && it.folderId == 5L }
        }
        viewModelStores.removeAt(0).clear()

        val reopened = newViewModel()
        show(reopened)
        reopened.awaitLists()

        text("Voice notes")
        text("Client Calls")
    }

    @Test
    fun newServerWithoutATokenAsksForItAgain() {
        configure()
        val vm = newViewModel()
        show(vm)
        vm.awaitLists()
        val before = requests.size

        vm.onUrlChange("https://other.example.com")
        vm.save()
        vm.awaitState { it.status == ConnectionStatus.NotConfigured && it.tokenState == TokenState.NOT_SET }

        assertTrue(vm.state.value.tokenClearedForNewServer)
        text("The server changed, so the saved token was removed. Enter the token for this server.")
        assertNull(runBlocking { store.token() })
        assertFalse("https://other.example.com" in clientUrls)
        assertEquals(before, requests.size)
    }

    @Test
    fun newServerWithANewTokenUsesIt() {
        configure()
        val vm = newViewModel()
        show(vm)
        vm.awaitLists()
        requests.clear()

        vm.onUrlChange("https://other.example.com")
        vm.onTokenChange("other-made-up-token")
        vm.save()
        await { "https://other.example.com" in clientUrls }
        vm.awaitLists()

        assertFalse(vm.state.value.tokenClearedForNewServer)
        assertEquals("other-made-up-token", runBlocking { store.token() })
        assertEquals("https://other.example.com", clientUrls.last())
        assertTrue(requests.all { it.second == "Bearer other-made-up-token" })
        text("Token set. Enter a new one to replace it.")
    }
}
