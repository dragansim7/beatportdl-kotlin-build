package com.example.ui.state

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.model.AppSettings
import com.example.data.model.AudioQuality
import com.example.data.model.BeatportException
import com.example.data.model.DownloadRecord
import com.example.data.network.BeatportApiClient
import com.example.data.network.BeatportUrlParser
import com.example.data.network.UrlParseResult
import com.example.data.storage.DownloadNotificationHelper
import com.example.data.storage.MediaStoreDownloader
import com.example.data.storage.SecureCredentialStore
import com.example.data.storage.UserPreferencesRepository
import com.example.ui.components.formatBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

sealed class DownloadPhase {
    data object Idle : DownloadPhase()
    data class Running(
        val statusText: String,
        val progress: Float?,
        val bytesRead: Long = 0L,
        val totalBytes: Long = -1L,
        val trackLabel: String? = null,
    ) : DownloadPhase()

    data class Success(
        val fileName: String,
        val savedLocation: String,
        val fileSizeBytes: Long,
        val qualityBadge: String,
        val artists: String,
        val title: String,
    ) : DownloadPhase()

    data class Error(
        val message: String,
    ) : DownloadPhase()
}

data class AuthUiState(
    val username: String = "",
    val password: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val isAuthenticated: Boolean = false,
    val savedUsername: String? = null,
)

data class DashboardUiState(
    val urlInput: String = "",
    val parseResult: UrlParseResult? = null,
    val selectedQuality: AudioQuality = AudioQuality.LOSSLESS,
    val downloadPhase: DownloadPhase = DownloadPhase.Idle,
) {
    val isDownloading: Boolean
        get() = downloadPhase is DownloadPhase.Running
}

sealed class UiEvent {
    data class Toast(val message: String) : UiEvent()
    data object NavigateToDashboard : UiEvent()
    data object NavigateToLogin : UiEvent()
}

class BeatportViewModel(
    private val credentialStore: SecureCredentialStore,
    private val preferencesRepository: UserPreferencesRepository,
    private val apiClient: BeatportApiClient,
    private val mediaStoreDownloader: MediaStoreDownloader,
    private val notificationHelper: DownloadNotificationHelper,
) : ViewModel() {

    private val _authState = MutableStateFlow(
        AuthUiState(
            isAuthenticated = credentialStore.hasCredentials(),
            savedUsername = credentialStore.getUsername(),
            username = credentialStore.getUsername().orEmpty(),
        )
    )
    val authState: StateFlow<AuthUiState> = _authState.asStateFlow()

    private val _dashboardState = MutableStateFlow(DashboardUiState())
    val dashboardState: StateFlow<DashboardUiState> = _dashboardState.asStateFlow()

    val settingsState: StateFlow<AppSettings> = preferencesRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), AppSettings())

    val historyState: StateFlow<List<DownloadRecord>> = preferencesRepository.historyFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<UiEvent> = _events.asSharedFlow()

    private var activeDownloadJob: Job? = null

    init {
        viewModelScope.launch {
            val savedSettings = preferencesRepository.settingsFlow.first()
            _dashboardState.update { it.copy(selectedQuality = savedSettings.defaultQuality) }
        }
    }

    fun onUsernameChanged(value: String) {
        _authState.update { it.copy(username = value, errorMessage = null) }
    }

    fun onPasswordChanged(value: String) {
        _authState.update { it.copy(password = value, errorMessage = null) }
    }

    fun loginAndSave() {
        val current = _authState.value
        if (current.isLoading) return

        val username = current.username.trim()
        val password = current.password
        if (username.isEmpty()) {
            _authState.update { it.copy(errorMessage = "Enter your Beatport username or email.") }
            return
        }
        if (password.isEmpty()) {
            _authState.update { it.copy(errorMessage = "Enter your password.") }
            return
        }

        _authState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            try {
                apiClient.loginAndSave(username, password)
                _authState.update {
                    it.copy(
                        isLoading = false,
                        password = "",
                        errorMessage = null,
                        isAuthenticated = true,
                        savedUsername = username,
                    )
                }
                _events.emit(UiEvent.Toast("Signed in and encrypted credentials saved."))
                _events.emit(UiEvent.NavigateToDashboard)
            } catch (e: BeatportException) {
                _authState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Authentication failed.",
                    )
                }
            } catch (e: Exception) {
                _authState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Unexpected sign-in error.",
                    )
                }
            }
        }
    }

    fun logout() {
        cancelActiveDownload()
        apiClient.clearSession()
        _authState.value = AuthUiState(isAuthenticated = false, savedUsername = null)
        _dashboardState.update {
            DashboardUiState(selectedQuality = settingsState.value.defaultQuality)
        }
        viewModelScope.launch {
            _events.emit(UiEvent.Toast("Logged out. Saved credentials cleared."))
            _events.emit(UiEvent.NavigateToLogin)
        }
    }

    fun onUrlChanged(value: String) {
        val parsed = if (value.isBlank()) null else BeatportUrlParser.parseTrackUrl(value)
        _dashboardState.update {
            it.copy(
                urlInput = value,
                parseResult = parsed,
                downloadPhase = if (it.downloadPhase is DownloadPhase.Error) {
                    DownloadPhase.Idle
                } else {
                    it.downloadPhase
                },
            )
        }
    }

    fun clearUrl() {
        onUrlChanged("")
    }

    fun onQualitySelected(quality: AudioQuality) {
        _dashboardState.update { it.copy(selectedQuality = quality) }
    }

    fun startDownload() {
        if (_dashboardState.value.isDownloading) return

        val rawUrl = _dashboardState.value.urlInput.trim()
        val parsed = BeatportUrlParser.parseTrackUrl(rawUrl)
        _dashboardState.update { it.copy(parseResult = parsed) }

        val trackUrl = when (parsed) {
            is UrlParseResult.Valid -> parsed.track
            is UrlParseResult.UnsupportedCollection -> {
                val msg = "${parsed.kind.replaceFirstChar { it.uppercase() }} URLs are not supported in v1. Paste a single track link."
                _dashboardState.update { it.copy(downloadPhase = DownloadPhase.Error(msg)) }
                return
            }
            is UrlParseResult.Invalid -> {
                _dashboardState.update { it.copy(downloadPhase = DownloadPhase.Error(parsed.message)) }
                return
            }
        }

        val quality = _dashboardState.value.selectedQuality
        val currentSettings = settingsState.value

        activeDownloadJob = viewModelScope.launch {
            var destinationPrepared = false
            var prepared: com.example.data.storage.PreparedDestination? = null

            try {
                _dashboardState.update {
                    it.copy(
                        downloadPhase = DownloadPhase.Running(
                            statusText = "Checking Beatport session...",
                            progress = null,
                        )
                    )
                }
                apiClient.ensureSessionReady()

                _dashboardState.update {
                    it.copy(
                        downloadPhase = DownloadPhase.Running(
                            statusText = "Fetching track metadata (#${trackUrl.trackId})...",
                            progress = null,
                        )
                    )
                }
                val track = apiClient.fetchTrack(trackUrl.trackId)
                val trackLabel = "${track.artistsDisplay} - ${track.name}"

                _dashboardState.update {
                    it.copy(
                        downloadPhase = DownloadPhase.Running(
                            statusText = "Requesting ${quality.label} (${quality.shortLabel}) stream...",
                            progress = null,
                            trackLabel = trackLabel,
                        )
                    )
                }
                val (downloadUrl, resolvedQualityLabel) = apiClient.resolveDownloadUrl(trackUrl.trackId, quality)

                val fileName = BeatportUrlParser.buildSanitizedFilename(
                    artists = track.artistsDisplay,
                    name = track.name,
                    mix = track.mixName,
                    extension = quality.extension,
                )

                prepared = mediaStoreDownloader.openDestination(
                    fileName = fileName,
                    quality = quality,
                    subfolder = currentSettings.downloadSubfolder,
                )
                destinationPrepared = true

                var lastUiUpdateMs = 0L
                val bytesWritten = prepared.outputStream.use { out ->
                    apiClient.streamToOutput(
                        downloadUrl = downloadUrl,
                        outputStream = out,
                        onProgress = { read, total ->
                            val now = System.currentTimeMillis()
                            if (now - lastUiUpdateMs >= PROGRESS_UPDATE_THROTTLE_MS || (total > 0L && read >= total)) {
                                lastUiUpdateMs = now
                                val fraction = if (total > 0L) (read.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                                val status = if (total > 0L) {
                                    "Downloading ${formatBytes(read)} / ${formatBytes(total)}"
                                } else {
                                    "Downloading ${formatBytes(read)}..."
                                }
                                _dashboardState.update { state ->
                                    state.copy(
                                        downloadPhase = DownloadPhase.Running(
                                            statusText = status,
                                            progress = fraction,
                                            bytesRead = read,
                                            totalBytes = total,
                                            trackLabel = trackLabel,
                                        )
                                    )
                                }
                            }
                        },
                        checkCancelled = { coroutineContext.ensureActive() },
                    )
                }

                prepared.commit()
                destinationPrepared = false

                val record = DownloadRecord(
                    id = UUID.randomUUID().toString(),
                    trackId = track.id,
                    title = track.name.ifBlank { "Untitled Track" },
                    artists = track.artistsDisplay,
                    mix = track.mixName,
                    qualityApiValue = quality.apiValue,
                    qualityBadge = resolvedQualityLabel,
                    fileName = prepared.finalFileName,
                    fileSizeBytes = bytesWritten,
                    savedLocation = prepared.displayLocation,
                    timestampMillis = System.currentTimeMillis(),
                )
                preferencesRepository.addDownloadRecord(record)

                _dashboardState.update {
                    it.copy(
                        downloadPhase = DownloadPhase.Success(
                            fileName = prepared.finalFileName,
                            savedLocation = prepared.displayLocation,
                            fileSizeBytes = bytesWritten,
                            qualityBadge = resolvedQualityLabel,
                            artists = track.artistsDisplay,
                            title = track.name,
                        )
                    )
                }

                if (currentSettings.showNotifications) {
                    notificationHelper.showDownloadComplete(prepared.finalFileName, prepared.displayLocation)
                }
                _events.emit(UiEvent.Toast("Saved ${prepared.finalFileName}"))
            } catch (_: CancellationException) {
                if (destinationPrepared) prepared?.abort()
                _dashboardState.update { it.copy(downloadPhase = DownloadPhase.Idle) }
                _events.emit(UiEvent.Toast("Download cancelled."))
            } catch (e: BeatportException.AuthenticationRequired) {
                if (destinationPrepared) prepared?.abort()
                val msg = e.message ?: "Session expired. Please log in again."
                _dashboardState.update { it.copy(downloadPhase = DownloadPhase.Error(msg)) }
                _events.emit(UiEvent.Toast(msg))
            } catch (e: BeatportException) {
                if (destinationPrepared) prepared?.abort()
                val msg = e.message ?: "Download failed."
                _dashboardState.update { it.copy(downloadPhase = DownloadPhase.Error(msg)) }
                if (currentSettings.showNotifications) {
                    notificationHelper.showDownloadFailed(msg)
                }
            } catch (e: Exception) {
                if (destinationPrepared) prepared?.abort()
                val msg = e.message ?: "Unexpected error while downloading track."
                _dashboardState.update { it.copy(downloadPhase = DownloadPhase.Error(msg)) }
            } finally {
                activeDownloadJob = null
            }
        }
    }

    fun cancelActiveDownload() {
        activeDownloadJob?.cancel()
        activeDownloadJob = null
    }

    fun updateDefaultQuality(quality: AudioQuality) {
        viewModelScope.launch {
            preferencesRepository.setDefaultQuality(quality)
            _dashboardState.update { state ->
                if (!state.isDownloading) state.copy(selectedQuality = quality) else state
            }
            _events.emit(UiEvent.Toast("Default quality set to ${quality.label} (${quality.shortLabel})."))
        }
    }

    fun updateDownloadSubfolder(rawFolder: String) {
        viewModelScope.launch {
            val saved = preferencesRepository.setDownloadSubfolder(rawFolder)
            _events.emit(UiEvent.Toast("Downloads will save to Downloads/$saved."))
        }
    }

    fun updateNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setShowNotifications(enabled)
        }
    }

    fun invalidateTokenCache() {
        apiClient.invalidateTokenCache()
        viewModelScope.launch {
            _events.emit(UiEvent.Toast("Token cache cleared. Next request will refresh automatically."))
        }
    }

    fun clearDownloadHistory() {
        viewModelScope.launch {
            preferencesRepository.clearHistory()
            _events.emit(UiEvent.Toast("Recent download history cleared."))
        }
    }

    fun reportStoragePermissionDenied() {
        val message = "Storage permission is required to save tracks to Downloads on this Android version."
        _dashboardState.update { it.copy(downloadPhase = DownloadPhase.Error(message)) }
        viewModelScope.launch {
            _events.emit(UiEvent.Toast(message))
        }
    }

    private companion object {
        const val PROGRESS_UPDATE_THROTTLE_MS = 100L
    }
}

class BeatportViewModelFactory(context: Context) : ViewModelProvider.Factory {
    private val appContext = context.applicationContext

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(BeatportViewModel::class.java)) {
            val credentialStore = SecureCredentialStore(appContext)
            val preferencesRepository = UserPreferencesRepository(appContext)
            val apiClient = BeatportApiClient(credentialStore)
            val mediaStoreDownloader = MediaStoreDownloader(appContext)
            val notificationHelper = DownloadNotificationHelper(appContext)
            return BeatportViewModel(
                credentialStore = credentialStore,
                preferencesRepository = preferencesRepository,
                apiClient = apiClient,
                mediaStoreDownloader = mediaStoreDownloader,
                notificationHelper = notificationHelper,
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
