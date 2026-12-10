package io.github.jjsmackay.speakeasy.settings

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.jjsmackay.speakeasy.sync.Backlog
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** The app's one settings file. Backups and device transfer exclude it with everything else. */
val Context.speakrDataStore: DataStore<Preferences> by preferencesDataStore(name = "speakr_settings")

enum class TokenState {
    NOT_SET,
    SET,

    /** Ciphertext is stored but no longer decrypts; the user must enter the token again. */
    UNREADABLE,
}

/** What the user has configured. Holds no plaintext token, so it is safe to log or display. */
data class SpeakrSettings(
    val url: String? = null,
    val tokenState: TokenState = TokenState.NOT_SET,
    val tagId: Long? = null,
    val folderId: Long? = null,
    val wifiOnly: Boolean = false,
    /** The first-run answer about recordings already on the phone. */
    val backlog: Backlog = Backlog.Unchosen,
)

/**
 * Speakr connection settings on DataStore Preferences, with the token stored only encrypted.
 * Keystore work runs on [cryptoDispatcher], never on the caller's (often Main) thread.
 */
class SettingsStore(
    private val dataStore: DataStore<Preferences>,
    private val cipher: TokenCipher,
    private val cryptoDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val preferences: Flow<Preferences> = dataStore.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }

    val settings: Flow<SpeakrSettings> = preferences.map { p ->
        val stored = p.encryptedToken()
        SpeakrSettings(
            url = p[URL],
            tokenState = when {
                stored == null -> TokenState.NOT_SET
                cipher.decryptOrNull(stored) == null -> TokenState.UNREADABLE
                else -> TokenState.SET
            },
            tagId = p[TAG_ID],
            folderId = p[FOLDER_ID],
            wifiOnly = p[WIFI_ONLY] ?: false,
            backlog = p.backlog(),
        )
    }.flowOn(cryptoDispatcher)

    /** The plaintext token, or null if none is stored or it no longer decrypts. */
    suspend fun token(): String? {
        val stored = preferences.first().encryptedToken() ?: return null
        return withContext(cryptoDispatcher) { cipher.decryptOrNull(stored) }
    }

    /** When the server or token was last saved, or null if never. Lifts a hold after a rejected token. */
    suspend fun savedAtMillis(): Long? = preferences.first()[SAVED_AT]

    /**
     * Stores [url]. If it names a different server (scheme, host or port) from the stored URL, the
     * stored token is removed in the same edit, so it is never sent to the new server. Returns true
     * if a token was removed.
     */
    suspend fun setUrl(url: String): Boolean {
        var removed = false
        dataStore.edit {
            val previous = it[URL]
            if (previous != null && !sameServer(previous, url) && it.contains(TOKEN_CIPHERTEXT)) {
                it.remove(TOKEN_CIPHERTEXT)
                it.remove(TOKEN_IV)
                removed = true
            }
            it[URL] = url
            it[SAVED_AT] = clock()
        }
        return removed
    }

    suspend fun setToken(plaintext: String) {
        val encrypted = withContext(cryptoDispatcher) { cipher.encrypt(plaintext) }
        dataStore.edit {
            it[TOKEN_CIPHERTEXT] = encrypted.ciphertext.toBase64()
            it[TOKEN_IV] = encrypted.iv.toBase64()
            it[SAVED_AT] = clock()
        }
    }

    suspend fun setTagId(id: Long?) {
        dataStore.edit { if (id == null) it.remove(TAG_ID) else it[TAG_ID] = id }
    }

    suspend fun setFolderId(id: Long?) {
        dataStore.edit { if (id == null) it.remove(FOLDER_ID) else it[FOLDER_ID] = id }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        dataStore.edit { it[WIFI_ONLY] = enabled }
    }

    /**
     * Records the first-run answer: upload the recordings already on the phone, or skip them.
     * Recordings added at or before [nowSeconds] count as already there.
     */
    suspend fun chooseBacklog(upload: Boolean, nowSeconds: Long) {
        dataStore.edit {
            it[BACKLOG_CHOICE] = if (upload) CHOICE_UPLOAD else CHOICE_SKIP
            it[BACKLOG_CUTOFF] = nowSeconds
        }
    }

    /**
     * Removes every connection setting, the token ciphertext included. Keeps the backlog choice,
     * so pointing at a fresh server doesn't upload old recordings again.
     */
    suspend fun clear() {
        dataStore.edit { p ->
            val choice = p[BACKLOG_CHOICE]
            val cutoff = p[BACKLOG_CUTOFF]
            p.clear()
            choice?.let { p[BACKLOG_CHOICE] = it }
            cutoff?.let { p[BACKLOG_CUTOFF] = it }
        }
    }

    private fun Preferences.backlog(): Backlog {
        val cutoff = this[BACKLOG_CUTOFF] ?: return Backlog.Unchosen
        return when (this[BACKLOG_CHOICE]) {
            CHOICE_UPLOAD -> Backlog.UploadExisting(cutoff)
            CHOICE_SKIP -> Backlog.SkipExisting(cutoff)
            else -> Backlog.Unchosen
        }
    }

    private fun Preferences.encryptedToken(): EncryptedToken? {
        val ciphertext = this[TOKEN_CIPHERTEXT] ?: return null
        val iv = this[TOKEN_IV] ?: return null
        return try {
            EncryptedToken(ciphertext.fromBase64(), iv.fromBase64())
        } catch (_: IllegalArgumentException) {
            // Corrupt base64 is as unreadable as a lost key; report it the same way.
            EncryptedToken(ByteArray(0), ByteArray(0))
        }
    }

    private companion object {
        val URL = stringPreferencesKey("url")
        val TOKEN_CIPHERTEXT = stringPreferencesKey("token_ciphertext")
        val TOKEN_IV = stringPreferencesKey("token_iv")
        val TAG_ID = longPreferencesKey("tag_id")
        val FOLDER_ID = longPreferencesKey("folder_id")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val BACKLOG_CHOICE = stringPreferencesKey("backlog_choice")
        val BACKLOG_CUTOFF = longPreferencesKey("backlog_cutoff")
        val SAVED_AT = longPreferencesKey("saved_at")
        const val CHOICE_UPLOAD = "UPLOAD"
        const val CHOICE_SKIP = "SKIP"

        fun ByteArray.toBase64(): String = Base64.encodeToString(this, Base64.NO_WRAP)

        fun String.fromBase64(): ByteArray = Base64.decode(this, Base64.NO_WRAP)
    }
}
