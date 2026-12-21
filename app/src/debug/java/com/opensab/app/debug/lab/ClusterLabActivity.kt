package com.opensab.app.debug.lab

import android.Manifest
import android.speech.tts.TextToSpeech
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlin.math.roundToInt

/**
 * Debug-only garage workbench activity for autonomous cluster hardware probing with synchronized
 * 720p30 rear-camera video capture.
 */
@AndroidEntryPoint
class ClusterLabActivity : ComponentActivity() {

    private val viewModel: ClusterLabViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            OpenSABTheme {
                val state by viewModel.uiState.collectAsState()
                val step by viewModel.overlayStep.collectAsState()
                val resume by viewModel.overlayResume.collectAsState()
                val backBlockedMessage = stringResource(R.string.debug_lab_back_blocked)

                BackHandler(enabled = state.isActiveRun) {
                    Toast.makeText(this, backBlockedMessage, Toast.LENGTH_SHORT).show()
                }

                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    viewModel.setCameraPermissionGranted(granted)
                }

                LaunchedEffect(Unit) {
                    val granted = ContextCompat.checkSelfPermission(
                        this@ClusterLabActivity,
                        Manifest.permission.CAMERA
                    ) == PackageManager.PERMISSION_GRANTED
                    viewModel.setCameraPermissionGranted(granted)
                }

                ClusterLabScreen(
                    state = state,
                    cameraController = viewModel.cameraController,
                    onClose = {
                        if (state.isActiveRun) {
                            Toast.makeText(this, backBlockedMessage, Toast.LENGTH_SHORT).show()
                        } else {
                            finish()
                        }
                    },
                    onGrantCamera = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    onRequestScreen = viewModel::requestClusterScreen,
                    onSelectProfile = viewModel::selectProfile,
                    onToggleExtension = viewModel::toggleExtension,
                    onSelectDwell = viewModel::selectDwellMs,
                    onSetRecordVideo = viewModel::setRecordVideo,
                    onStart = { viewModel.startRun() },
                    step = step,
                    canResume = resume != null,
                    onResume = { viewModel.startRun(resume = true) },
                    onAnswer = viewModel::answerOverlay,
                    onStop = viewModel::stopRun,
                    onShareSummary = { viewModel.shareSummaryZip(this) },
                    onCopyPullCommand = { cmd ->
                        val clipboard = getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(ClipData.newPlainText("adb pull", cmd))
                        Toast.makeText(this, "Copied adb pull command", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.onActivityStoppedWhileRunning()
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ClusterLabScreen(
    state: ClusterLabUiState,
    cameraController: ClusterLabCameraController,
    onClose: () -> Unit,
    onGrantCamera: () -> Unit,
    onRequestScreen: () -> Unit,
    onSelectProfile: (LabProfile) -> Unit,
    onToggleExtension: (LabExtension) -> Unit,
    onSelectDwell: (Long) -> Unit,
    onSetRecordVideo: (Boolean) -> Unit,
    onStart: () -> Unit,
    step: LabOverlayStep?,
    canResume: Boolean,
    onResume: () -> Unit,
    onAnswer: (LabOverlayStep, LabStepResult) -> Unit,
    onStop: () -> Unit,
    onShareSummary: () -> Unit,
    onCopyPullCommand: (String) -> Unit
) {
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
        bottomBar = {
            if (state.standalone == LabExtension.OPT_HANDOVER_NATIVE_OVERLAY) {
                Surface(shadowElevation = 4.dp) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.debug_lab_overlay_stationary), style = MaterialTheme.typography.titleLarge)
                        OverlayPrompt(step, onAnswer)
                    }
                }
            }
        },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.debug_cluster_lab_title), fontWeight = FontWeight.Bold)
                        state.connectedVehicleName?.let { bike ->
                            Text(
                                text = bike,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onClose, enabled = !state.isActiveRun) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.debug_lab_button_close)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 32.dp)
        ) {
            item {
                CameraPreviewCard(
                    state = state,
                    cameraController = cameraController,
                    onGrantCamera = onGrantCamera,
                    onSetRecordVideo = onSetRecordVideo
                )
            }

            item {
                if (state.standalone == LabExtension.OPT_HANDOVER_NATIVE_OVERLAY) {
                    if (canResume && !state.isActiveRun) {
                        OutlinedButton(onClick = onResume, enabled = state.canStart) {
                            Text(stringResource(R.string.debug_lab_overlay_resume))
                        }
                    }
                }
                PrimaryControlCard(
                    state = state,
                    onStart = onStart,
                    onStop = onStop,
                    onRequestScreen = onRequestScreen
                )
            }

            if (state.progress.state != LabRunState.IDLE) {
                item {
                    LiveTelemetryCard(
                        state = state,
                        onShareSummary = onShareSummary,
                        onCopyPullCommand = onCopyPullCommand
                    )
                }
            }

            item {
                PreflightCard(state = state)
            }

            if (!state.isActiveRun) {
                item {
                    ProfileAndCadenceCard(
                        state = state,
                        onSelectProfile = onSelectProfile,
                        onSelectDwell = onSelectDwell
                    )
                }

                item {
                    ExtensionsCard(
                        state = state,
                        onToggleExtension = onToggleExtension
                    )
                }
            }

            item {
                GarageNoticeCard()
            }
        }
    }
}

@Composable
private fun CameraPreviewCard(
    state: ClusterLabUiState,
    cameraController: ClusterLabCameraController,
    onGrantCamera: () -> Unit,
    onSetRecordVideo: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Videocam, contentDescription = null)
                    Text(
                        text = stringResource(R.string.debug_lab_camera_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Switch(
                    checked = state.recordVideo,
                    onCheckedChange = onSetRecordVideo,
                    enabled = !state.isActiveRun
                )
            }

            if (state.recordVideo) {
                if (!state.cameraPermissionGranted) {
                    OutlinedButton(onClick = onGrantCamera, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.debug_lab_button_grant_camera))
                    }
                } else {
                    val previewView = remember(context) {
                        PreviewView(context).apply {
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                            setOnTouchListener { _, event ->
                                if (event.action == MotionEvent.ACTION_UP) {
                                    cameraController.tapToFocus(this, event.x, event.y)
                                    performClick()
                                }
                                true
                            }
                        }
                    }

                    DisposableEffect(lifecycleOwner, previewView, state.cameraPermissionGranted, state.recordVideo) {
                        cameraController.bind(context, lifecycleOwner, previewView)
                        onDispose { cameraController.unbind() }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black)
                    ) {
                        AndroidView(
                            factory = { previewView },
                            modifier = Modifier.fillMaxSize()
                        )
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(8.dp)
                                .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (state.cameraState.recording) {
                                Icon(
                                    imageVector = Icons.Default.FiberManualRecord,
                                    contentDescription = null,
                                    tint = Color.Red,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = "REC 720p30",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace
                                )
                            } else {
                                Text(
                                    text = if (state.cameraState.focusLocked) {
                                        stringResource(R.string.debug_lab_camera_focus_locked)
                                    } else {
                                        stringResource(R.string.debug_lab_camera_focus_hint)
                                    },
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }

                    state.cameraState.exposure?.let { exp ->
                        val ev = exp.currentIndex * exp.stepEv
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.debug_lab_camera_exposure_label),
                                style = MaterialTheme.typography.bodySmall
                            )
                            Slider(
                                value = exp.currentIndex.toFloat(),
                                onValueChange = { cameraController.setExposureIndex(it.roundToInt()) },
                                valueRange = exp.minIndex.toFloat()..exp.maxIndex.toFloat(),
                                enabled = !state.isActiveRun,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = stringResource(R.string.debug_lab_camera_exposure_value, ev),
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    state.cameraState.error?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayPrompt(step: LabOverlayStep?, onAnswer: (LabOverlayStep, LabStepResult) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var voice by remember { mutableStateOf<TextToSpeech?>(null) }
    var voiceReady by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val engine = TextToSpeech(context) { status -> voiceReady = status == TextToSpeech.SUCCESS }
        voice = engine
        onDispose {
            voice = null
            voiceReady = false
            engine.shutdown()
        }
    }
    val message = step?.let {
        stringResource(when (it) {
            LabOverlayStep.OIL_WARNING -> R.string.debug_lab_overlay_oil
            LabOverlayStep.DISMISS_WARNING -> R.string.debug_lab_overlay_dismiss
            LabOverlayStep.START_ENGINE -> R.string.debug_lab_overlay_engine
            LabOverlayStep.HOLD_RIGHT -> R.string.debug_lab_overlay_right
            LabOverlayStep.REQUEST_AGAIN -> R.string.debug_lab_overlay_request
        })
    }
    val stationary = stringResource(R.string.debug_lab_overlay_stationary)
    LaunchedEffect(message, voiceReady) {
        voice?.stop()
        if (voiceReady && message != null) {
            voice?.language = context.resources.configuration.locales[0]
            val prompt = if (step == LabOverlayStep.OIL_WARNING) "$stationary. $message" else message
            voice?.speak(prompt, TextToSpeech.QUEUE_FLUSH, null, step.name)
        }
    }
    if (step != null && message != null) {
        Text(message, style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { onAnswer(step, LabStepResult.DONE) }) {
                Text(stringResource(R.string.debug_lab_overlay_done))
            }
            OutlinedButton(onClick = { onAnswer(step, LabStepResult.SKIPPED) }) {
                Text(stringResource(R.string.debug_lab_overlay_skip))
            }
        }
    }
}

@Composable
private fun PrimaryControlCard(
    state: ClusterLabUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRequestScreen: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.isActiveRun) {
            Button(
                onClick = onStop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            ) {
                Icon(Icons.Default.Stop, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(
                    text = stringResource(R.string.debug_lab_button_stop),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        } else {
            Button(
                onClick = onStart,
                enabled = state.canStart,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(
                    text = if (state.standalone == null) {
                        "${stringResource(R.string.debug_lab_button_start)} (${state.estimatedTxCount} TX)"
                    } else stringResource(R.string.debug_lab_button_start),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            if (PreflightBlocker.NOT_CONFIRMED_SAB_MODE in state.preflight.blockers &&
                PreflightBlocker.NO_SESSION !in state.preflight.blockers
            ) {
                OutlinedButton(
                    onClick = onRequestScreen,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.debug_lab_button_request_screen))
                }
            }
        }
    }
}

@Composable
private fun LiveTelemetryCard(
    state: ClusterLabUiState,
    onShareSummary: () -> Unit,
    onCopyPullCommand: (String) -> Unit
) {
    val p = state.progress
    val fraction = if (p.totalProbes > 0) (p.completedProbes.toFloat() / p.totalProbes).coerceIn(0f, 1f) else 0f

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = p.state.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${p.completedProbes} / ${p.totalProbes}",
                    style = MaterialTheme.typography.labelLarge,
                    fontFamily = FontFamily.Monospace
                )
            }

            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())

            p.currentSuite?.let { suite ->
                Text(
                    text = "${suite.name} · ${p.currentLabel.orEmpty()}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace
                )
            }

            Text(
                text = "ACK ${p.ackCount} · NACK ${p.nackCount} · TO ${p.timeoutCount} · RTT ${p.lastRttMs ?: "-"} ms · ETA ${formatDurationMs(p.etaMs)}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace
            )

            p.lastTxHex?.let { tx ->
                Text(
                    text = "TX $tx",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2
                )
            }
            p.lastRxHex?.let { rx ->
                Text(
                    text = "RX $rx",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace
                )
            }

            p.abortReason?.let { reason ->
                Text(
                    text = "Abort: $reason",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold
                )
            }

            state.videoWarning?.let { warn ->
                Text(
                    text = "Video: $warn",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (!state.isActiveRun && p.outputDirPath != null) {
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(onClick = onShareSummary, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.debug_lab_button_share_summary))
                    }
                    state.adbPullCommand?.let { cmd ->
                        OutlinedButton(onClick = { onCopyPullCommand(cmd) }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("adb pull")
                        }
                    }
                }
                state.adbPullCommand?.let { cmd ->
                    Text(
                        text = cmd,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                state.shareError?.let { err ->
                    Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun PreflightCard(state: ClusterLabUiState) {
    val blockers = state.preflight.blockers.toSet()
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.debug_lab_preflight_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            PreflightRow(
                label = stringResource(R.string.debug_lab_preflight_connected),
                ok = PreflightBlocker.NO_SESSION !in blockers && PreflightBlocker.BLE_DISCONNECTED !in blockers
            )
            if (state.standalone == null) {
                PreflightRow(
                    label = stringResource(R.string.debug_lab_preflight_screen_granted),
                    ok = PreflightBlocker.NOT_CONFIRMED_SAB_MODE !in blockers && PreflightBlocker.NO_SESSION !in blockers
                )
            } else if (PreflightBlocker.SAB_MODE_RETRY_ACTIVE in blockers) {
                PreflightRow(
                    label = stringResource(R.string.debug_lab_preflight_retry_active),
                    ok = false
                )
            }
            PreflightRow(
                label = stringResource(R.string.debug_lab_preflight_clean_state),
                ok = PreflightBlocker.ENGINE_BUSY !in blockers && PreflightBlocker.NO_SESSION !in blockers
            )
            if (state.recordVideo) {
                PreflightRow(
                    label = stringResource(R.string.debug_lab_preflight_camera_ready),
                    ok = state.cameraPermissionGranted && state.cameraState.bound
                )
            }
        }
    }
}

@Composable
private fun PreflightRow(label: String, ok: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = if (ok) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
            contentDescription = null,
            tint = if (ok) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(18.dp)
        )
        Text(text = label, style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileAndCadenceCard(
    state: ClusterLabUiState,
    onSelectProfile: (LabProfile) -> Unit,
    onSelectDwell: (Long) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(R.string.debug_lab_profile_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.profile == LabProfile.QUICK,
                    onClick = { onSelectProfile(LabProfile.QUICK) },
                    label = { Text("${stringResource(R.string.debug_lab_profile_quick)} (367 TX · ~2m)") }
                )
                FilterChip(
                    selected = state.profile == LabProfile.RECOMMENDED,
                    onClick = { onSelectProfile(LabProfile.RECOMMENDED) },
                    label = { Text("${stringResource(R.string.debug_lab_profile_recommended)} (763 TX · ~3m30s)") }
                )
            }

            Text(
                text = stringResource(R.string.debug_lab_cadence_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(250L, 300L, 400L, 500L).forEach { ms ->
                    FilterChip(
                        selected = state.dwellMs == ms,
                        onClick = { onSelectDwell(ms) },
                        label = { Text(stringResource(R.string.debug_lab_cadence_option, ms)) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ExtensionsCard(
    state: ClusterLabUiState,
    onToggleExtension: (LabExtension) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.debug_lab_extensions_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.debug_lab_extensions_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LabExtension.entries.forEach { ext ->
                val labelRes = when (ext) {
                    LabExtension.ANIMATION -> R.string.debug_lab_ext_animation
                    LabExtension.LIMITS_OVER -> R.string.debug_lab_ext_limits_over
                    LabExtension.INDICATORS_RESERVED -> R.string.debug_lab_ext_indicators_reserved
                    LabExtension.ATLAS_UNKNOWN -> R.string.debug_lab_ext_atlas_unknown
                    LabExtension.COLORS_UNASSIGNED -> R.string.debug_lab_ext_colors_unassigned
                    LabExtension.ACTIONS_SAMPLE -> R.string.debug_lab_ext_actions_sample
                    LabExtension.OPT_GATT_PASSIVE_SNIFF -> R.string.debug_lab_ext_passive
                    LabExtension.OPT_HANDOVER_NATIVE_OVERLAY -> R.string.debug_lab_ext_overlay
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(labelRes), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = if (ext.isStandalone) stringResource(R.string.debug_lab_standalone) else "+${ext.nominalTx} TX",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = ext in state.extensions,
                        onCheckedChange = { onToggleExtension(ext) }
                    )
                }
            }
        }
    }
}

@Composable
private fun GarageNoticeCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.debug_lab_garage_notice_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.debug_lab_garage_notice_body),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

private fun formatDurationMs(ms: Long?): String {
    if (ms == null || ms < 0) return "--:--"
    val totalSeconds = ms / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(minutes, seconds)
}
