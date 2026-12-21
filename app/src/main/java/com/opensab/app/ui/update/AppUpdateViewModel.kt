package com.opensab.app.ui.update

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opensab.app.source.update.ApkInstaller
import com.opensab.app.source.update.AppUpdateController
import com.opensab.app.source.update.AppUpdateNotifier
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.update.AppUpdateState
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.File
import javax.inject.Inject

/**
 * UI bridge over the singleton [AppUpdateController] and [ApkInstaller], scoped to the top-level
 * navigation host so both the Bike home banner and the Settings screen share one sheet and state.
 */
@HiltViewModel
class AppUpdateViewModel @Inject constructor(
    private val controller: AppUpdateController,
    private val apkInstaller: ApkInstaller,
    private val settingsRepository: SettingsRepository,
    private val sabSessions: SabSessions,
    private val updateNotifier: AppUpdateNotifier,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        AppUpdateUiState(
            updateState = controller.state.value,
            installedVersion = controller.installedVersion,
            canInstallPackages = apkInstaller.canInstallPackages(),
            isConnectedToBike = sabSessions.state.value.isRidingSession(),
        )
    )
    val uiState: StateFlow<AppUpdateUiState> = _uiState.asStateFlow()

    private val _uiEvents = Channel<AppUpdateUiEvent>(Channel.BUFFERED)
    val uiEvents: Flow<AppUpdateUiEvent> = _uiEvents.receiveAsFlow()

    init {
        viewModelScope.launch {
            controller.state.collect { state ->
                _uiState.update { it.copy(updateState = state) }
            }
        }
        viewModelScope.launch {
            settingsRepository.settingsFlow.collect { settings ->
                _uiState.update { it.copy(autoCheckUpdates = settings.autoCheckUpdates) }
            }
        }
        viewModelScope.launch {
            sabSessions.state.collect { session ->
                _uiState.update { it.copy(isConnectedToBike = session.isRidingSession()) }
            }
        }
    }

    fun checkOnStartupIfEligible() {
        controller.checkOnStartupIfEligible(isRiding = { sabSessions.state.value.isRidingSession() })
    }

    fun refreshInstallPermission() {
        _uiState.update { it.copy(canInstallPackages = apkInstaller.canInstallPackages()) }
    }

    fun openSheet() {
        updateNotifier.cancelNotification()
        refreshInstallPermission()
        _uiState.update { it.copy(isSheetOpen = true) }
    }

    /**
     * Opens the sheet from the update notice. After Android killed the process the controller
     * starts empty, so it checks again instead of showing a sheet with no release in it.
     */
    fun openSheetFromNotification() {
        openSheet()
        when (controller.state.value) {
            AppUpdateState.Idle, AppUpdateState.UpToDate, is AppUpdateState.Error -> controller.checkNow()
            else -> Unit
        }
    }

    fun closeSheet() {
        _uiState.update { it.copy(isSheetOpen = false) }
    }

    fun checkNow() {
        controller.checkNow()
    }

    fun downloadUpdate() {
        controller.downloadUpdate()
    }

    fun cancelDownload() {
        controller.cancelDownload()
    }

    fun dismissBanner() {
        controller.dismissCurrentVersion()
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(autoCheckUpdates = enabled) }
        }
    }

    fun requestUnknownSourcesPermission() {
        _uiEvents.trySend(AppUpdateUiEvent.LaunchIntent(apkInstaller.createUnknownSourcesIntent()))
    }

    fun installReadyApk() {
        val ready = controller.state.value as? AppUpdateState.ReadyToInstall ?: return
        val apkFile = File(ready.apkPath)
        if (!apkFile.isFile) {
            Timber.w("Cached update APK missing before install; resetting to Available")
            controller.invalidateReadyApk(ready.apkPath)
            _uiState.update { it.copy(isSheetOpen = true) }
            return
        }
        val allowed = apkInstaller.canInstallPackages()
        _uiState.update { it.copy(canInstallPackages = allowed) }
        if (!allowed) {
            _uiState.update { it.copy(isSheetOpen = true) }
            return
        }
        try {
            val intent = apkInstaller.createInstallIntent(apkFile)
            _uiEvents.trySend(AppUpdateUiEvent.LaunchIntent(intent))
        } catch (e: Exception) {
            Timber.w(e, "Failed to build APK install intent")
            _uiEvents.trySend(AppUpdateUiEvent.LaunchFailed)
        }
    }

    private fun SabSessionState.isRidingSession(): Boolean =
        this is SabSessionState.Connecting || this is SabSessionState.Connected
}
