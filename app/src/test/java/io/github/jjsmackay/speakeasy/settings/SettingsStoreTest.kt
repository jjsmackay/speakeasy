package io.github.jjsmackay.speakeasy.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import io.github.jjsmackay.speakeasy.sync.Backlog
import java.io.File
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var scope: CoroutineScope
    private lateinit var file: File
    private lateinit var dataStore: DataStore<Preferences>
    private val cipher = FakeTokenCipher()
    private lateinit var store: SettingsStore

    @Before
    fun setUp() {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        file = File(folder.root, "speakr_settings.preferences_pb")
        dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
        store = SettingsStore(dataStore, cipher)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun savingTheServerOrTokenStampsTheTime() = runBlocking {
        var now = 1_000L
        val timed = SettingsStore(dataStore, cipher, clock = { now })
        assertNull(timed.savedAtMillis())

        timed.setUrl("https://speakr.example.com")
        assertEquals(1_000L, timed.savedAtMillis())
        now = 2_000
        timed.setToken("made-up-token")
        assertEquals(2_000L, timed.savedAtMillis())
        now = 3_000
        timed.setWifiOnly(true)
        timed.setTagId(4)
        timed.setFolderId(7)
        assertEquals(2_000L, timed.savedAtMillis())
    }

    @Test
    fun defaultsAreUnconfiguredWithWifiOnlyOff() = runBlocking {
        assertEquals(SpeakrSettings(), store.settings.first())
        assertFalse(store.settings.first().wifiOnly)
        assertNull(store.token())
    }

    @Test
    fun everySettingRoundTrips() = runBlocking {
        store.setUrl("https://speakr.example.com")
        store.setToken("made-up-token")
        store.setTagId(3)
        store.setFolderId(5)
        store.setWifiOnly(true)

        val expected = SpeakrSettings(
            url = "https://speakr.example.com",
            tokenState = TokenState.SET,
            tagId = 3,
            folderId = 5,
            wifiOnly = true,
        )
        assertEquals(expected, store.settings.first())
        assertEquals("made-up-token", store.token())
    }

    @Test
    fun settingsSurviveANewStoreOnTheSameFile() = runBlocking {
        store.setWifiOnly(true)
        store.setToken("made-up-token")
        // DataStore releases the file only once its scope has finished, not merely been cancelled.
        scope.coroutineContext.job.cancelAndJoin()

        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val reopened = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { file }, cipher)
        assertTrue(reopened.settings.first().wifiOnly)
        assertEquals("made-up-token", reopened.token())
    }

    @Test
    fun aNewTokenReplacesTheOld() = runBlocking {
        store.setToken("first-made-up-token")
        store.setToken("second-made-up-token")
        assertEquals("second-made-up-token", store.token())
    }

    @Test
    fun onlyCiphertextIsWritten() = runBlocking {
        store.setToken("made-up-token")
        val raw = dataStore.data.first().asMap().values.joinToString()
        assertFalse(raw.contains("made-up-token"))
        assertFalse(file.readBytes().decodeToString().contains("made-up-token"))
    }

    @Test
    fun undecryptableTokenReadsAsUnreadable() = runBlocking {
        store.setToken("made-up-token")
        cipher.broken = true
        assertEquals(TokenState.UNREADABLE, store.settings.first().tokenState)
        assertNull(store.token())
    }

    @Test
    fun clearingTagAndFolderRemovesThem() = runBlocking {
        store.setTagId(3)
        store.setFolderId(5)
        store.setTagId(null)
        store.setFolderId(null)
        val settings = store.settings.first()
        assertNull(settings.tagId)
        assertNull(settings.folderId)
    }

    @Test
    fun clearAllLeavesNothingBehind() = runBlocking {
        store.setUrl("https://speakr.example.com")
        store.setToken("made-up-token")
        store.setTagId(3)
        store.setFolderId(5)
        store.setWifiOnly(true)
        val stored = Base64.getEncoder().encodeToString(cipher.encrypt("made-up-token").ciphertext)
        assertTrue(file.readBytes().decodeToString().contains(stored))

        store.clear()

        assertEquals(SpeakrSettings(), store.settings.first())
        assertTrue(dataStore.data.first().asMap().isEmpty())
        assertFalse(file.readBytes().decodeToString().contains(stored))
    }

    @Test
    fun backlogIsUnchosenUntilTheUserAnswers() = runBlocking {
        assertEquals(Backlog.Unchosen, store.settings.first().backlog)
        store.chooseBacklog(upload = true, nowSeconds = 1_765_400_000)
        assertEquals(Backlog.UploadExisting(1_765_400_000), store.settings.first().backlog)
        store.chooseBacklog(upload = false, nowSeconds = 1_765_400_100)
        assertEquals(Backlog.SkipExisting(1_765_400_100), store.settings.first().backlog)
    }

    @Test
    fun clearKeepsTheBacklogChoice() = runBlocking {
        store.setUrl("https://speakr.example.com")
        store.setToken("made-up-token")
        store.chooseBacklog(upload = false, nowSeconds = 1_765_400_000)

        store.clear()

        assertEquals(SpeakrSettings(backlog = Backlog.SkipExisting(1_765_400_000)), store.settings.first())
        assertNull(store.token())
    }

    @Test
    fun aNewServerRemovesTheToken() = runBlocking {
        store.setUrl("https://speakr.example.com")
        store.setToken("made-up-token")

        assertTrue(store.setUrl("https://other.example.com"))

        assertEquals(TokenState.NOT_SET, store.settings.first().tokenState)
        assertNull(store.token())
        assertEquals("https://other.example.com", store.settings.first().url)
    }

    @Test
    fun aNewPortRemovesTheToken() = runBlocking {
        store.setUrl("https://speakr.example.com")
        store.setToken("made-up-token")
        assertTrue(store.setUrl("https://speakr.example.com:8443"))
        assertNull(store.token())
    }

    @Test
    fun aNewPathOnTheSameServerKeepsTheToken() = runBlocking {
        store.setUrl("https://speakr.example.com")
        store.setToken("made-up-token")
        assertFalse(store.setUrl("https://speakr.example.com/speakr"))
        assertEquals("made-up-token", store.token())
    }

    @Test
    fun keystoreWorkRunsOnTheCryptoDispatcher() = runBlocking {
        val threads = CopyOnWriteArrayList<String>()
        val recording = object : TokenCipher {
            override fun encrypt(plaintext: String): EncryptedToken {
                threads += Thread.currentThread().name
                return cipher.encrypt(plaintext)
            }

            override fun decrypt(token: EncryptedToken): String {
                threads += Thread.currentThread().name
                return cipher.decrypt(token)
            }
        }
        val executor = Executors.newSingleThreadExecutor { Thread(it, "crypto") }
        try {
            val onCrypto = SettingsStore(dataStore, recording, executor.asCoroutineDispatcher())
            onCrypto.setToken("made-up-token")
            assertEquals(TokenState.SET, onCrypto.settings.first().tokenState)
            assertEquals("made-up-token", onCrypto.token())
            // Coroutine debug mode appends " @coroutine#n" to the thread name.
            assertEquals(listOf("crypto", "crypto", "crypto"), threads.map { it.substringBefore(" @") })
        } finally {
            executor.shutdown()
        }
    }
}
