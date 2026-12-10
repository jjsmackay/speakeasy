package io.github.jjsmackay.speakeasy.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.jjsmackay.speakeasy.speakr.Named
import io.github.jjsmackay.speakeasy.speakr.SpeakrClient
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult
import io.github.jjsmackay.speakeasy.speakr.TokenInfo
import io.github.jjsmackay.speakeasy.speakr.UnreachableReason
import io.github.jjsmackay.speakeasy.sync.SyncScheduler
import java.security.GeneralSecurityException
import java.security.ProviderException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The outcome of the last connection check. */
sealed interface ConnectionStatus {
    /** No URL or no readable token, so nothing to check. */
    data object NotConfigured : ConnectionStatus

    data object Checking : ConnectionStatus

    data object Ready : ConnectionStatus

    data class MissingScopes(val scopes: List<String>) : ConnectionStatus

    data object Rejected : ConnectionStatus

    data class Unreachable(val reason: UnreachableReason) : ConnectionStatus

    data class Failed(val code: Int, val errorCode: String?) : ConnectionStatus
}

/** Maps the token check to what the screen reports. */
fun connectionStatusOf(result: SpeakrResult<TokenInfo>): ConnectionStatus = when (result) {
    is SpeakrResult.Ok -> ConnectionStatus.Ready
    is SpeakrResult.Forbidden -> ConnectionStatus.MissingScopes(result.missingScopes)
    SpeakrResult.Unauthorized -> ConnectionStatus.Rejected
    is SpeakrResult.Unreachable -> ConnectionStatus.Unreachable(result.reason)
    is SpeakrResult.HttpError -> ConnectionStatus.Failed(result.code, result.errorCode)
}

/** Tags or folders from the server: not asked for yet, loading, loaded, or failed to load. */
sealed interface Choices {
    data object None : Choices

    data object Loading : Choices

    data class Loaded(val items: List<Named>) : Choices

    data object Failed : Choices
}

enum class UrlError { NOT_HTTPS, INVALID }

/** Everything the screen shows except the token being typed, which is kept apart so it never prints. */
data class SettingsUiState(
    val loaded: Boolean = false,
    val urlInput: String = "",
    val urlError: UrlError? = null,
    val savedUrl: String? = null,
    val tokenState: TokenState = TokenState.NOT_SET,
    val tokenSaveFailed: Boolean = false,
    /** The server changed, so the saved token was removed and must be entered again. */
    val tokenClearedForNewServer: Boolean = false,
    val status: ConnectionStatus = ConnectionStatus.NotConfigured,
    val tags: Choices = Choices.None,
    val folders: Choices = Choices.None,
    val tagId: Long? = null,
    val folderId: Long? = null,
    val wifiOnly: Boolean = false,
)

class SettingsViewModel(
    private val store: SettingsStore,
    /** Re-arms the background triggers, so they use what was just saved. */
    private val onSaved: suspend () -> Unit = {},
    private val clientFor: (url: String, token: String) -> SpeakrClient,
) : ViewModel() {
    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    private val _tokenInput = MutableStateFlow("")

    /** The token as typed and not yet saved. Cleared on save. */
    val tokenInput: StateFlow<String> = _tokenInput.asStateFlow()

    private var checkJob: Job? = null

    init {
        viewModelScope.launch {
            var first = true
            store.settings.collect { s ->
                _state.update {
                    it.copy(
                        loaded = true,
                        urlInput = if (first) s.url.orEmpty() else it.urlInput,
                        savedUrl = s.url,
                        tokenState = s.tokenState,
                        tagId = s.tagId,
                        folderId = s.folderId,
                        wifiOnly = s.wifiOnly,
                    )
                }
                // Check on open, so saved tag and folder show by name.
                if (first && s.url != null && s.tokenState == TokenState.SET) check()
                first = false
            }
        }
    }

    fun onUrlChange(value: String) {
        _state.update { it.copy(urlInput = value, urlError = null) }
    }

    fun onTokenChange(value: String) {
        _tokenInput.value = value
        _state.update { it.copy(tokenSaveFailed = false) }
    }

    /** Saves the URL and any newly typed token, then checks the connection. */
    fun save() {
        val url = when (val result = checkServerUrl(_state.value.urlInput)) {
            is ServerUrlCheck.Valid -> result.url
            ServerUrlCheck.NotHttps -> return _state.update { it.copy(urlError = UrlError.NOT_HTTPS) }
            ServerUrlCheck.Invalid -> return _state.update { it.copy(urlError = UrlError.INVALID) }
        }
        val token = _tokenInput.value.trim()
        viewModelScope.launch {
            val tokenRemoved = store.setUrl(url)
            _state.update {
                it.copy(
                    urlInput = url,
                    tokenClearedForNewServer = (tokenRemoved || it.tokenClearedForNewServer) && token.isEmpty(),
                )
            }
            if (token.isNotEmpty()) {
                try {
                    store.setToken(token)
                    _tokenInput.value = ""
                } catch (_: GeneralSecurityException) {
                    _state.update { it.copy(tokenSaveFailed = true) }
                } catch (_: ProviderException) {
                    _state.update { it.copy(tokenSaveFailed = true) }
                }
            }
            onSaved()
            check()
        }
    }

    /** Checks the saved URL and token, and loads tags and folders once the connection is ready. */
    fun check() {
        checkJob?.cancel()
        checkJob = viewModelScope.launch {
            val url = store.settings.first().url
            val token = store.token()
            if (url == null || token == null) {
                _state.update { it.copy(status = ConnectionStatus.NotConfigured, tags = Choices.None, folders = Choices.None) }
                return@launch
            }
            _state.update { it.copy(status = ConnectionStatus.Checking) }
            val client = clientFor(url, token)
            val status = connectionStatusOf(client.tokenInfo())
            if (status != ConnectionStatus.Ready) {
                _state.update { it.copy(status = status, tags = Choices.None, folders = Choices.None) }
                return@launch
            }
            _state.update { it.copy(status = status, tags = Choices.Loading, folders = Choices.Loading) }
            val tags = async { client.tags().toChoices() }
            val folders = async { client.folders().toChoices() }
            _state.update { it.copy(tags = tags.await(), folders = folders.await()) }
        }
    }

    fun pickTag(id: Long?) {
        viewModelScope.launch { store.setTagId(id) }
    }

    fun pickFolder(id: Long?) {
        viewModelScope.launch { store.setFolderId(id) }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch {
            store.setWifiOnly(enabled)
            onSaved()
        }
    }

    /** Removes every saved setting and returns the screen to its unconfigured state. */
    fun clear() {
        checkJob?.cancel()
        viewModelScope.launch {
            store.clear()
            _tokenInput.value = ""
            _state.update { SettingsUiState(loaded = true) }
        }
    }

    private fun SpeakrResult<List<Named>>.toChoices(): Choices =
        if (this is SpeakrResult.Ok) Choices.Loaded(value) else Choices.Failed

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                SettingsViewModel(
                    store = SettingsStore(app.speakrDataStore, KeystoreTokenCipher()),
                    onSaved = { SyncScheduler.from(app).armAfterSettingsSaved() },
                    clientFor = { url, token -> SpeakrClient(url, token) },
                )
            }
        }
    }
}
