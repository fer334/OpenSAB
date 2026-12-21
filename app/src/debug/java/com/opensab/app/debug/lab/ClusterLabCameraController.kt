package com.opensab.app.debug.lab

import android.content.Context
import android.os.SystemClock
import android.util.Range
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.opensab.logging.Log
import java.io.File
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One camera-side timestamp. [monoNs] is `SystemClock.elapsedRealtimeNanos()` read when the event
 * reached this controller, the same clock the probe runner uses for its own transmissions.
 *
 * [event] is one of `"START"`, `"STATUS"`, `"FINALIZE"` or `"ERROR"`. [recordedDurationNs] is the
 * encoder's own recorded duration at that instant, the video-side half of the clock pairing.
 */
data class CameraTimingEvent(
    val event: String,
    val monoNs: Long,
    val recordedDurationNs: Long? = null,
    val detail: String? = null,
)

/** Exposure compensation limits in index units; one index step is [stepEv] stops. */
data class CameraExposureRange(
    val minIndex: Int,
    val maxIndex: Int,
    val currentIndex: Int,
    val stepEv: Float,
)

data class CameraState(
    val bound: Boolean = false,
    val recording: Boolean = false,
    val focusLocked: Boolean = false,
    val exposure: CameraExposureRange? = null,
    val error: String? = null,
)

/**
 * Rear-camera 720p30 video-only recorder used by the cluster lab.
 *
 * Ownership: the lab screen owns one instance. [bind], [tapToFocus], [setExposureIndex] and
 * [unbind] are main-thread calls. The CameraX recording callbacks arrive on the main thread, so
 * every `onTimingEvent` and `onUnexpectedStop` invocation does too.
 *
 * The recording never opens the microphone: no audio is requested, so no audio permission is
 * needed and a headset stays free.
 */
class ClusterLabCameraController {

    private val _state = MutableStateFlow(CameraState())
    val state: StateFlow<CameraState> = _state.asStateFlow()

    private val lock = Any()

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var mainExecutor: Executor? = null

    private var focusGeneration = 0L

    /** Latest recording; kept after finalize so a repeated stop reports the same outcome. */
    private var session: RecordingSession? = null

    private class RecordingSession {
        val started = CompletableDeferred<Boolean>()
        val finalized = CompletableDeferred<Boolean>()

        @Volatile var recording: Recording? = null

        @Volatile var stopRequested = false

        // Guarded by ClusterLabCameraController.lock.
        var startMonoNs: Long? = null
        var lastStatusMonoNs: Long? = null
        var lastRecordedDurationNs: Long = 0L
    }

    fun bind(context: Context, lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        val appContext = context.applicationContext
        val executor = ContextCompat.getMainExecutor(appContext)
        mainExecutor = executor
        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener(
            {
                try {
                    val cameraProvider = future.get()
                    bindUseCases(cameraProvider, lifecycleOwner, previewView)
                } catch (e: Exception) {
                    Log.w(e, "Cluster lab camera bind failed")
                    _state.update { it.copy(bound = false, error = e.message ?: e.javaClass.simpleName) }
                }
            },
            executor,
        )
    }

    private fun bindUseCases(
        cameraProvider: ProcessCameraProvider,
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
    ) {
        unbindUseCases()

        val newPreview = Preview.Builder().build()
        newPreview.setSurfaceProvider(previewView.surfaceProvider)

        val recorder = Recorder.Builder()
            .setQualitySelector(
                QualitySelector.from(
                    Quality.HD,
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
                ),
            )
            .build()
        val newVideoCapture = VideoCapture.Builder(recorder)
            .setTargetFrameRate(Range(TARGET_FPS, TARGET_FPS))
            .build()

        val newCamera = cameraProvider.bindToLifecycle(
            lifecycleOwner,
            CameraSelector.DEFAULT_BACK_CAMERA,
            newPreview,
            newVideoCapture,
        )

        provider = cameraProvider
        camera = newCamera
        preview = newPreview
        videoCapture = newVideoCapture
        _state.value = CameraState(bound = true, exposure = readExposure(newCamera))
    }

    private fun readExposure(camera: Camera): CameraExposureRange? {
        val exposure = camera.cameraInfo.exposureState
        if (!exposure.isExposureCompensationSupported) return null
        val range = exposure.exposureCompensationRange
        return CameraExposureRange(
            minIndex = range.lower,
            maxIndex = range.upper,
            currentIndex = exposure.exposureCompensationIndex,
            stepEv = exposure.exposureCompensationStep.toFloat(),
        )
    }

    /**
     * Meters AF and AE on the tapped point and keeps them there: auto-cancel is disabled so the
     * lock survives the scene changing while the bright TFT redraws. [CameraState.focusLocked]
     * follows the real metering result, never the request.
     */
    fun tapToFocus(previewView: PreviewView, x: Float, y: Float) {
        val control = camera?.cameraControl ?: return
        val executor = mainExecutor ?: return
        val point = previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
        )
            .disableAutoCancel()
            .build()

        val generation = ++focusGeneration
        _state.update { it.copy(focusLocked = false) }
        val future = control.startFocusAndMetering(action)
        future.addListener(
            {
                if (generation != focusGeneration) return@addListener
                val locked = try {
                    future.get().isFocusSuccessful
                } catch (e: CancellationException) {
                    false
                } catch (e: Exception) {
                    Log.w(e, "Cluster lab focus metering failed")
                    false
                }
                _state.update { it.copy(focusLocked = locked) }
            },
            executor,
        )
    }

    /** Clamps [index] to the supported range and applies it as exposure compensation. */
    fun setExposureIndex(index: Int) {
        val control = camera?.cameraControl ?: return
        val executor = mainExecutor ?: return
        val range = _state.value.exposure ?: return
        val clamped = index.coerceIn(range.minIndex, range.maxIndex)
        val future = control.setExposureCompensationIndex(clamped)
        future.addListener(
            {
                try {
                    val applied = future.get()
                    _state.update { s -> s.copy(exposure = s.exposure?.copy(currentIndex = applied)) }
                } catch (e: CancellationException) {
                    // Superseded by a newer index or by an unbind.
                } catch (e: Exception) {
                    Log.w(e, "Cluster lab exposure change failed")
                }
            },
            executor,
        )
    }

    /**
     * Starts a video-only recording into [outputFile] and returns once CameraX has reported the
     * `Start` event, so a success means the MP4 really began. [onTimingEvent] sees every
     * `Start`, `Status` and `Finalize`; [onUnexpectedStop] fires when the recording ends without
     * [stopRecordingAndAwaitFinalize] or [unbind] having asked for it.
     */
    suspend fun startRecording(
        context: Context,
        outputFile: File,
        onTimingEvent: (CameraTimingEvent) -> Unit,
        onUnexpectedStop: (String) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.Main.immediate) {
        val capture = videoCapture
        val executor = mainExecutor
        if (capture == null || executor == null) {
            return@withContext Result.failure(IllegalStateException("Camera is not bound"))
        }
        val newSession = RecordingSession()
        synchronized(lock) {
            val current = session
            if (current != null && !current.finalized.isCompleted) {
                return@withContext Result.failure(IllegalStateException("A recording is already active"))
            }
            session = newSession
        }

        try {
            outputFile.parentFile?.mkdirs()
            // No withAudioEnabled(): the recording is video-only by design.
            val options = FileOutputOptions.Builder(outputFile).build()
            newSession.recording = capture.output
                .prepareRecording(context.applicationContext, options)
                .start(executor) { event -> onRecordEvent(newSession, event, onTimingEvent, onUnexpectedStop) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(e, "Cluster lab recording could not start")
            newSession.stopRequested = true
            newSession.started.complete(false)
            newSession.finalized.complete(false)
            return@withContext Result.failure(e)
        }

        try {
            val started = withTimeoutOrNull(START_TIMEOUT_MS) { newSession.started.await() }
            if (started == true) {
                Result.success(Unit)
            } else {
                abandon(newSession)
                val reason = if (started == null) "Recording did not start in $START_TIMEOUT_MS ms" else "Recording failed to start"
                Result.failure(IllegalStateException(reason))
            }
        } catch (e: CancellationException) {
            abandon(newSession)
            throw e
        } catch (e: Exception) {
            abandon(newSession)
            Result.failure(e)
        }
    }

    private fun abandon(target: RecordingSession) {
        target.stopRequested = true
        target.recording?.stop()
    }

    private fun onRecordEvent(
        target: RecordingSession,
        event: VideoRecordEvent,
        onTimingEvent: (CameraTimingEvent) -> Unit,
        onUnexpectedStop: (String) -> Unit,
    ) {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        when (event) {
            is VideoRecordEvent.Start -> {
                synchronized(lock) {
                    target.startMonoNs = nowNs
                    target.lastStatusMonoNs = null
                    target.lastRecordedDurationNs = 0L
                }
                _state.update { it.copy(recording = true) }
                onTimingEvent(CameraTimingEvent("START", nowNs, 0L))
                target.started.complete(true)
            }

            is VideoRecordEvent.Status -> {
                val recorded = event.recordingStats.recordedDurationNanos
                synchronized(lock) {
                    target.lastStatusMonoNs = nowNs
                    target.lastRecordedDurationNs = recorded
                }
                onTimingEvent(CameraTimingEvent("STATUS", nowNs, recorded))
            }

            is VideoRecordEvent.Finalize -> {
                val recorded = event.recordingStats.recordedDurationNanos
                val failed = event.hasError()
                val detail = if (failed) {
                    "error=${event.error}" + (event.cause?.let { " cause=${it.message ?: it.javaClass.simpleName}" } ?: "")
                } else {
                    null
                }
                if (synchronized(lock) { session } === target) {
                    _state.update { it.copy(recording = false) }
                }
                onTimingEvent(CameraTimingEvent(if (failed) "ERROR" else "FINALIZE", nowNs, recorded, detail))
                target.started.complete(false)
                target.finalized.complete(!failed)
                if (!target.stopRequested) {
                    onUnexpectedStop(detail ?: "Recording finalized without a stop request")
                }
            }

            else -> Unit
        }
    }

    /**
     * Maps a [SystemClock.elapsedRealtimeNanos] reading to a position in the MP4, in
     * milliseconds. It is anchored on the newest `Status` (or on `Start` before the first one), so
     * the encoder's own duration absorbs drift instead of extrapolating from the start. `null`
     * while nothing is being recorded.
     */
    fun estimatedVideoOffsetMs(monoNs: Long): Long? = synchronized(lock) {
        val current = session ?: return null
        if (current.finalized.isCompleted) return null
        val start = current.startMonoNs ?: return null
        val anchorMono = current.lastStatusMonoNs ?: start
        val anchorDuration = if (current.lastStatusMonoNs != null) current.lastRecordedDurationNs else 0L
        Math.floorDiv(anchorDuration + (monoNs - anchorMono), NANOS_PER_MS)
    }

    /**
     * Asks the recorder to stop and waits for `Finalize`, which is when the MP4 is complete and
     * playable. Idempotent, and it keeps waiting even if the calling coroutine is cancelled.
     * Returns true only when the file finalized without error.
     */
    suspend fun stopRecordingAndAwaitFinalize(timeoutMs: Long = 5000L): Boolean =
        withContext(NonCancellable) {
            val current = synchronized(lock) { session } ?: return@withContext false
            current.stopRequested = true
            current.recording?.stop()
            withTimeoutOrNull(timeoutMs) { current.finalized.await() } == true
        }

    /** Stops any active recording and releases the camera. Prefer awaiting finalize first. */
    fun unbind() {
        synchronized(lock) { session }?.let { abandon(it) }
        unbindUseCases()
        _state.value = CameraState()
    }

    private fun unbindUseCases() {
        focusGeneration++
        val cameraProvider = provider
        val useCases = listOfNotNull(preview, videoCapture)
        if (cameraProvider != null && useCases.isNotEmpty()) {
            cameraProvider.unbind(*useCases.toTypedArray())
        }
        camera = null
        preview = null
        videoCapture = null
    }

    private companion object {
        const val TARGET_FPS = 30
        const val START_TIMEOUT_MS = 5_000L
        const val NANOS_PER_MS = 1_000_000L
    }
}
