package com.opensab.app.debug.lab

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opensab.app.ui.sessions.ShareZip
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.sab.session.LiveSessionLinkHolder
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.input.InputDispatcher
import com.opensab.sab.session.input.ScreenGrant
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject

data class ClusterLabUiState(
    val profile: LabProfile = LabProfile.RECOMMENDED,
    val extensions: Set<LabExtension> = emptySet(),
    val dwellMs: Long = 300L,
    val recordVideo: Boolean = true,
    val cameraPermissionGranted: Boolean = false,
    val cameraState: CameraState = CameraState(),
    val preflight: PreflightStatus = PreflightStatus(listOf(PreflightBlocker.NO_SESSION)),
    val connectedVehicleName: String? = null,
    val screenGrant: ScreenGrant = ScreenGrant.NONE,
    val progress: LabProgress = LabProgress.Idle,
    val videoWarning: String? = null,
    val shareError: String? = null
) {
    val isActiveRun: Boolean
        get() = progress.state == LabRunState.STARTING ||
            progress.state == LabRunState.RUNNING ||
            progress.state == LabRunState.FINALIZING

    val canStart: Boolean
        get() = preflight.ready && !isActiveRun && (!recordVideo || (cameraPermissionGranted && cameraState.bound))

    val standalone: LabExtension? get() = extensions.singleOrNull()?.takeIf { it.isStandalone }

    val estimatedTxCount: Int
        get() = profile.nominalTx + extensions.sumOf { it.nominalTx }

    val adbPullCommand: String?
        get() {
            val runId = progress.runId.takeIf { it.isNotEmpty() } ?: return null
            return "adb pull /sdcard/Android/data/com.opensab.debug/files/cluster-lab/$runId ./$runId/"
        }
}

/**
 * Coordinates the debug hardware lab UI, CameraX recording lifecycle, and [ClusterLabRunner].
 *
 * The run coroutine itself launches on [applicationScope] rather than [viewModelScope] so leaving
 * the screen mid-run still finishes releasing the motorcycle cluster and finalizing the MP4.
 */
@HiltViewModel
class ClusterLabViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val runner: ClusterLabRunner,
    private val sabSessions: SabSessions,
    private val inputDispatcher: InputDispatcher,
    private val handoverCoordinator: ClusterHandoverCoordinator,
    private val liveLinkHolder: LiveSessionLinkHolder,
    private val applicationScope: CoroutineScope
) : ViewModel() {

    val cameraController = ClusterLabCameraController()
    val overlayStep = runner.overlayGuide.step
    val overlayResume = runner.overlayResume

    fun answerOverlay(step: LabOverlayStep, result: LabStepResult) {
        runner.overlayGuide.answer(step, result)
    }

    private val _uiState = MutableStateFlow(ClusterLabUiState())
    val uiState: StateFlow<ClusterLabUiState> = _uiState.asStateFlow()

    private val cameraEventSink = AtomicReference<((LabCameraEvent) -> Unit)?>(null)
    private var runJob: Job? = null

    init {
        viewModelScope.launch {
            combine(
                sabSessions.state,
                inputDispatcher.screenGrant,
                runner.progress,
                cameraController.state
            ) { sessionState, grant, progress, cameraState ->
                val connectedName = (sessionState as? SabSessionState.Connected)?.vehicle?.displayName
                _uiState.update { current ->
                    current.copy(
                        cameraState = cameraState,
                        preflight = runner.checkPreflight(current.standalone),
                        connectedVehicleName = connectedName,
                        screenGrant = grant,
                        progress = progress
                    )
                }
            }.collect {}
        }
        viewModelScope.launch {
            while (true) {
                delay(PREFLIGHT_POLL_MS)
                _uiState.update { it.copy(preflight = runner.checkPreflight(_uiState.value.standalone)) }
            }
        }
    }

    fun setCameraPermissionGranted(granted: Boolean) {
        _uiState.update { it.copy(cameraPermissionGranted = granted) }
    }

    fun selectProfile(profile: LabProfile) {
        if (_uiState.value.isActiveRun) return
        _uiState.update { it.copy(profile = profile) }
    }

    fun toggleExtension(extension: LabExtension) {
        if (_uiState.value.isActiveRun) return
        _uiState.update { current ->
            val next = when {
                extension in current.extensions -> current.extensions - extension
                extension.isStandalone -> setOf(extension)
                else -> current.extensions.filterNot { it.isStandalone }.toSet() + extension
            }
            current.copy(extensions = next, preflight = runner.checkPreflight(next.singleOrNull()?.takeIf { it.isStandalone }))
        }
    }

    fun selectDwellMs(dwellMs: Long) {
        if (_uiState.value.isActiveRun) return
        _uiState.update { it.copy(dwellMs = dwellMs) }
    }

    fun setRecordVideo(enabled: Boolean) {
        if (_uiState.value.isActiveRun) return
        _uiState.update { it.copy(recordVideo = enabled, videoWarning = null) }
    }

    fun requestClusterScreen() {
        viewModelScope.launch {
            handoverCoordinator.requestClusterHandover().onFailure { error ->
                Timber.w(error, "Cluster handover request from lab failed")
            }
            _uiState.update { it.copy(preflight = runner.checkPreflight(_uiState.value.standalone)) }
        }
    }

    fun startRun(resume: Boolean = false) {
        val current = _uiState.value
        if (!current.canStart || liveLinkHolder.current == null || runJob?.isActive == true) return
        _uiState.update { it.copy(videoWarning = null, shareError = null) }

        val config = LabRunConfig.forProfile(current.profile, current.extensions).copy(
            dwellMs = current.dwellMs,
            overlayResume = overlayResume.value.takeIf { resume }
        )
        val outputRoot = outputRootDir()
        val withVideo = current.recordVideo && current.cameraPermissionGranted && current.cameraState.bound

        val videoClock = if (withVideo) {
            object : LabVideoClock {
                override val isRecording: Boolean
                    get() = cameraController.state.value.recording

                override fun offsetMsFor(monoNs: Long): Long? =
                    cameraController.estimatedVideoOffsetMs(monoNs)
            }
        } else {
            null
        }

        runJob = applicationScope.launch {
            var videoStarted = false
            runner.run(
                config = config,
                outputRoot = outputRoot,
                videoClock = videoClock,
                onCameraEventSinkReady = { sink -> cameraEventSink.set(sink) },
                onRunDirReady = { runDir ->
                    if (withVideo) {
                        val videoFile = File(runDir, LabArtifactWriter.VIDEO)
                        val result = cameraController.startRecording(
                            context = appContext,
                            outputFile = videoFile,
                            onTimingEvent = { ev ->
                                cameraEventSink.get()?.invoke(
                                    LabCameraEvent(
                                        event = ev.event,
                                        monoNs = ev.monoNs,
                                        recordedDurationNs = ev.recordedDurationNs,
                                        detail = ev.detail
                                    )
                                )
                            },
                            onUnexpectedStop = { reason ->
                                Timber.w("Cluster lab video stopped unexpectedly: %s", reason)
                                _uiState.update { it.copy(videoWarning = reason) }
                                runner.stop()
                            }
                        )
                        if (result.isSuccess) {
                            videoStarted = true
                            delay(VIDEO_PREROLL_MS)
                        } else {
                            val msg = result.exceptionOrNull()?.message ?: "Camera start failed"
                            Timber.w("Cluster lab video failed to start, continuing BLE-only: %s", msg)
                            _uiState.update { it.copy(videoWarning = msg) }
                        }
                    }
                },
                requestHandover = handoverCoordinator::requestClusterHandover,
                onAfterWireReleased = {
                    if (videoStarted) {
                        val finalizedOk = cameraController.stopRecordingAndAwaitFinalize(FINALIZE_TIMEOUT_MS)
                        if (!finalizedOk) {
                            _uiState.update { it.copy(videoWarning = "MP4 finalize timed out or reported an error") }
                        }
                    }
                }
            )
        }
    }

    fun stopRun() {
        runner.stop()
    }

    fun shareSummaryZip(activityContext: Context) {
        val progress = _uiState.value.progress
        val path = progress.outputDirPath ?: return
        val runId = progress.runId.takeIf { it.isNotEmpty() } ?: return
        try {
            val zip = LabArtifactWriter.createShareZip(
                runDir = File(path),
                exportsDir = appContext.cacheDir.resolve("exports"),
                runId = runId
            )
            ShareZip.launch(activityContext, zip)
            _uiState.update { it.copy(shareError = null) }
        } catch (error: Exception) {
            Timber.w(error, "Failed to share cluster lab summary ZIP")
            _uiState.update { it.copy(shareError = error.message ?: error.javaClass.simpleName) }
        }
    }

    fun onActivityStoppedWhileRunning() {
        if (_uiState.value.isActiveRun && (_uiState.value.cameraState.recording || _uiState.value.standalone == LabExtension.OPT_HANDOVER_NATIVE_OVERLAY)) {
            runner.stop()
        }
    }

    override fun onCleared() {
        super.onCleared()
        if (_uiState.value.isActiveRun) {
            runner.stop()
        }
        cameraController.unbind()
    }

    private fun outputRootDir(): File {
        val base = appContext.getExternalFilesDir(null) ?: appContext.filesDir
        return File(base, "cluster-lab").apply { mkdirs() }
    }

    private companion object {
        const val PREFLIGHT_POLL_MS = 750L
        const val VIDEO_PREROLL_MS = 500L
        const val FINALIZE_TIMEOUT_MS = 5_000L
    }
}
