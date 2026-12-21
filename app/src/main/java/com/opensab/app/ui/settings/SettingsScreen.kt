package com.opensab.app.ui.settings

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.TwoWheeler
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.opensab.app.R
import com.opensab.app.debug.ClusterLabLauncher
import com.opensab.app.debug.NoOpClusterLabLauncher
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.update.hasActionableUpdate
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.TemperatureUnit
import com.opensab.domain.settings.ThemeMode
import com.opensab.domain.settings.Tunable
import com.opensab.domain.settings.resolveQuickReplies
import com.opensab.domain.settings.resolveTemperatureUnit
import com.opensab.domain.update.AppUpdateState
import com.opensab.sab.session.vehicle.KnownVehicle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onIntent: (SettingsUiIntent) -> Unit,
    modifier: Modifier = Modifier,
    initialSubScreen: SettingsSubScreen? = null,
    onExitSubScreen: (() -> Unit)? = null,
    onOpenUpdates: () -> Unit = {},
    clusterLabLauncher: ClusterLabLauncher = NoOpClusterLabLauncher,
) {
    val settings = state.settings
    var activeSubScreen by rememberSaveable { mutableStateOf(initialSubScreen) }
    var vehicleToDelete by remember { mutableStateOf<KnownVehicle?>(null) }
    var vehicleToEdit by remember { mutableStateOf<KnownVehicle?>(null) }
    var showResetKeysDialog by remember { mutableStateOf(false) }
    var showResetDefaultsDialog by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showTemperatureDialog by remember { mutableStateOf(false) }
    var showMusicAppDialog by remember { mutableStateOf(false) }
    var showQuickRepliesDialog by remember { mutableStateOf(false) }
    var showCreditsSheet by remember { mutableStateOf(false) }
    var tunableBeingEdited by remember { mutableStateOf<Tunable?>(null) }

    val exitSubScreen: () -> Unit = {
        if (onExitSubScreen != null && activeSubScreen == initialSubScreen) {
            onExitSubScreen()
        } else {
            activeSubScreen = null
        }
    }

    BackHandler(enabled = activeSubScreen != null) {
        exitSubScreen()
    }

    // Several permissions can only change outside the app, so the count is re-read on the way
    // back to the foreground rather than observed.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        onIntent(SettingsUiIntent.RefreshPermissions)
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (activeSubScreen != null) {
                        IconButton(onClick = exitSubScreen) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.settings_hub_back),
                            )
                        }
                    }
                },
                title = {
                    val titleRes = activeSubScreen?.titleRes ?: R.string.settings_title
                    Text(stringResource(titleRes), fontWeight = FontWeight.Bold)
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        // safeDrawing rather than the default systemBars, so a display cutout in landscape is
        // counted too and the rows do not run under the notch.
        contentWindowInsets = WindowInsets.safeDrawing
    ) { paddingValues ->
        val layoutDirection = LocalLayoutDirection.current
        val listModifier = Modifier
            .fillMaxSize()
            .consumeWindowInsets(paddingValues)
            .padding(
                start = paddingValues.calculateStartPadding(layoutDirection) + 16.dp,
                end = paddingValues.calculateEndPadding(layoutDirection) + 16.dp
            )
        val contentPadding = PaddingValues(
            top = paddingValues.calculateTopPadding() + 12.dp,
            bottom = paddingValues.calculateBottomPadding() + 32.dp
        )

        AnimatedContent(
            targetState = activeSubScreen,
            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(110)) },
            label = "settingsSubScreen",
        ) { subScreen ->
            if (subScreen == null) {
                SettingsHubContent(
                    state = state,
                    onIntent = onIntent,
                    onOpenSubScreen = { activeSubScreen = it },
                    onOpenUpdates = onOpenUpdates,
                    onOpenCredits = { showCreditsSheet = true },
                    modifier = listModifier,
                    contentPadding = contentPadding,
                )
            } else {
                LazyColumn(
                    modifier = listModifier,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = contentPadding,
                ) {
                    when (subScreen) {
                        SettingsSubScreen.BIKE_AND_CONNECTION -> {
                            item {
                                PairedVehiclesSection(
                                    knownVehicles = state.knownVehicles,
                                    onEdit = { vehicleToEdit = it },
                                    onDelete = { vehicleToDelete = it }
                                )
                            }
                            item {
                                ConnectivitySection(
                                    settings = settings,
                                    onIntent = onIntent,
                                    onEditTunable = { tunableBeingEdited = it }
                                )
                            }
                            item {
                                TimeSection(settings = settings, onIntent = onIntent)
                            }
                        }

                        SettingsSubScreen.DISPLAY_AND_CLUSTER -> {
                            item {
                                DisplaySection(
                                    settings = settings,
                                    onIntent = onIntent,
                                    onPickTheme = { showThemeDialog = true }
                                )
                            }
                        }

                        SettingsSubScreen.AUDIO_AND_VOICE -> {
                            item {
                                MusicSection(
                                    state = state,
                                    onIntent = onIntent,
                                    onPickMusicApp = { showMusicAppDialog = true }
                                )
                            }
                            item {
                                SoundCuesSection(settings = settings, onIntent = onIntent)
                            }
                            item {
                                VoiceSection(settings = settings, onIntent = onIntent)
                            }
                        }

                        SettingsSubScreen.CALLS_AND_MESSAGES -> {
                            item {
                                CallsSection(settings = settings, onIntent = onIntent)
                            }
                            item {
                                MessagesSection(
                                    settings = settings,
                                    onIntent = onIntent,
                                    onEditQuickReplies = { showQuickRepliesDialog = true },
                                    onEditTunable = { tunableBeingEdited = it }
                                )
                            }
                        }

                        SettingsSubScreen.NAVIGATION_AND_WEATHER -> {
                            item {
                                NavigationSection(settings = settings, onIntent = onIntent)
                            }
                            item {
                                WeatherSection(
                                    settings = settings,
                                    onPickTemperatureUnit = { showTemperatureDialog = true },
                                    onEditTunable = { tunableBeingEdited = it }
                                )
                            }
                        }

                        SettingsSubScreen.LOCAL_AI -> {
                            item {
                                LocalAiSection(state = state, onIntent = onIntent)
                            }
                        }

                        SettingsSubScreen.SAFETY -> {
                            item {
                                SafetySection(state = state, onIntent = onIntent)
                            }
                        }

                        SettingsSubScreen.GARAGE -> {
                            item {
                                GarageSection(state = state, onIntent = onIntent)
                            }
                        }

                        SettingsSubScreen.ADVANCED -> {
                            state.journal?.let { journal ->
                                item {
                                    JournalSection(journal = journal, onIntent = onIntent)
                                }
                            }
                            item {
                                DiagnosticsSection(
                                    clusterLabLauncher = clusterLabLauncher,
                                    settings = settings,
                                    verboseLogging = state.verboseLogging,
                                    onIntent = onIntent,
                                    onResetKeys = { showResetKeysDialog = true },
                                    onResetDefaults = { showResetDefaultsDialog = true }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreditsSheet) {
        CreditsSheet(onDismiss = { showCreditsSheet = false })
    }

    vehicleToEdit?.let { vehicle ->
        VehicleProfileDialog(
            vehicle = vehicle,
            onSave = { draft ->
                onIntent(SettingsUiIntent.SaveVehicleProfile(vehicle.macAddress, draft))
                vehicleToEdit = null
            },
            onDismiss = { vehicleToEdit = null }
        )
    }

    vehicleToDelete?.let { vehicle ->
        ForgetVehicleDialog(vehicle = vehicle, onIntent = onIntent, onDismiss = { vehicleToDelete = null })
    }

    if (showResetKeysDialog) {
        ResetSessionKeysDialog(onIntent = onIntent, onDismiss = { showResetKeysDialog = false })
    }

    if (showResetDefaultsDialog) {
        ResetDefaultsDialog(onIntent = onIntent, onDismiss = { showResetDefaultsDialog = false })
    }

    if (showTemperatureDialog) {
        SelectionDialog(
            title = stringResource(R.string.settings_temperature_unit_title),
            options = TemperatureUnit.entries,
            selected = resolveTemperatureUnit(
                settings.temperatureUnit,
                LocalLocale.current.platformLocale.country
            ),
            optionLabel = { "${it.localizedLabel()} (${it.symbol})" },
            onSelect = {
                onIntent(SettingsUiIntent.UpdateSettings { s -> s.copy(temperatureUnit = it) })
                showTemperatureDialog = false
            },
            onDismiss = { showTemperatureDialog = false }
        )
    }

    if (showQuickRepliesDialog) {
        val defaults = stringArrayResource(R.array.default_quick_replies).toList()
        QuickRepliesDialog(
            // Seeded with what the cluster is offering today, whether that is his or the app's:
            // the rider edits what he has seen, not an empty form.
            initial = resolveQuickReplies(settings.quickReplies, defaults),
            onSave = { edited ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(quickReplies = edited) })
                showQuickRepliesDialog = false
            },
            onDismiss = { showQuickRepliesDialog = false }
        )
    }

    tunableBeingEdited?.let { tunable ->
        TunableDialog(
            tunable = tunable,
            initial = tunable.valueIn(settings),
            onSave = { value ->
                onIntent(SettingsUiIntent.UpdateSettings { tunable.write(it, value) })
                tunableBeingEdited = null
            },
            onDismiss = { tunableBeingEdited = null }
        )
    }

    if (showThemeDialog) {
        SelectionDialog(
            title = stringResource(R.string.settings_theme_title),
            options = ThemeMode.entries,
            selected = settings.themeMode,
            optionLabel = { it.localizedLabel() },
            onSelect = {
                onIntent(SettingsUiIntent.UpdateSettings { s -> s.copy(themeMode = it) })
                showThemeDialog = false
            },
            onDismiss = { showThemeDialog = false }
        )
    }

    if (showMusicAppDialog) {
        val appOptions = listOf(null) + state.installedMediaApps.map { it.packageName }
        SelectionDialog(
            title = stringResource(R.string.settings_fav_music_player_title),
            options = appOptions,
            selected = settings.favoriteMediaPackage,
            optionLabel = { pkg ->
                if (pkg == null) {
                    stringResource(R.string.media_player_system_default)
                } else {
                    state.installedMediaApps.appNameFor(pkg) ?: pkg
                }
            },
            dismissButtonLabel = stringResource(R.string.dialog_action_close),
            onSelect = { pkg ->
                onIntent(SettingsUiIntent.SetFavoriteMediaPackage(pkg))
                showMusicAppDialog = false
            },
            onDismiss = { showMusicAppDialog = false }
        )
    }

    state.libraryPicker?.let { picker ->
        ColdStartPickerDialog(picker = picker, settings = settings, onIntent = onIntent)
    }
}

@Composable
private fun SettingsHubContent(
    state: SettingsUiState,
    onIntent: (SettingsUiIntent) -> Unit,
    onOpenSubScreen: (SettingsSubScreen) -> Unit,
    onOpenUpdates: () -> Unit,
    onOpenCredits: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val settings = state.settings
    val bikeLabel = state.knownVehicles.firstOrNull()?.displayName?.ifBlank { null }
        ?: stringResource(R.string.settings_hub_no_bikes)
    val autoConnectLabel = stringResource(
        if (settings.autoConnect) R.string.settings_hub_auto_connect_on
        else R.string.settings_hub_auto_connect_off
    )
    val (visibleMenu, totalMenu) = settings.rootMenuCounts()
    val displaySummary = "${settings.themeMode.localizedLabel()} · " +
        stringResource(R.string.settings_root_menu_summary, visibleMenu, totalMenu)
    val rideLogSummary = stringResource(
        if (settings.rides.enabled) R.string.settings_rides_open_on
        else R.string.settings_rides_open_off
    )
    val musicAppName = state.installedMediaApps.appNameFor(settings.favoriteMediaPackage)
        ?: stringResource(R.string.media_player_system_default)
    val audioSummary = "$musicAppName · ${settings.voiceVerbosity.localizedLabel()}"
    val callModeLabel = stringResource(
        when (settings.inboundCallMode) {
            InboundCallMode.ALERT -> R.string.settings_inbound_calls_alert
            InboundCallMode.IGNORE -> R.string.settings_inbound_calls_ignore
        }
    )
    val messageModeLabel = stringResource(
        when (settings.inboundMessageMode) {
            InboundMessageMode.PROMPT -> R.string.settings_inbound_messages_prompt
            InboundMessageMode.READ_DIRECTLY -> R.string.settings_inbound_messages_read
            InboundMessageMode.IGNORE -> R.string.settings_inbound_messages_ignore
        }
    )
    val callsMessagesSummary = "$callModeLabel · $messageModeLabel"
    val tempUnit = resolveTemperatureUnit(
        settings.temperatureUnit,
        LocalLocale.current.platformLocale.country
    )
    val navLabel = stringResource(
        if (settings.interceptGpsNotifications) R.string.settings_hub_nav_on
        else R.string.settings_hub_nav_off
    )
    val navWeatherSummary = "$navLabel · ${tempUnit.symbol}"
    val advancedSummary = stringResource(R.string.settings_hub_advanced_desc)

    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = contentPadding,
    ) {
        item(key = "permissions") {
            PermissionsSection(permissions = state.permissions, onIntent = onIntent)
        }

        item(key = "group_bike") {
            SettingsHubGroup(title = stringResource(R.string.settings_hub_group_bike)) {
                SettingsHubRow(
                    icon = Icons.Default.TwoWheeler,
                    title = stringResource(R.string.settings_hub_bike_title),
                    subtitle = "$bikeLabel · $autoConnectLabel",
                    onClick = { onOpenSubScreen(SettingsSubScreen.BIKE_AND_CONNECTION) },
                )
                SettingsHubDivider()
                SettingsHubRow(
                    icon = Icons.Default.Tv,
                    title = stringResource(R.string.settings_hub_display_title),
                    subtitle = displaySummary,
                    onClick = { onOpenSubScreen(SettingsSubScreen.DISPLAY_AND_CLUSTER) },
                )
                SettingsHubDivider()
                SettingsHubRow(
                    icon = Icons.Default.Route,
                    title = stringResource(R.string.settings_rides_title),
                    subtitle = rideLogSummary,
                    onClick = { onIntent(SettingsUiIntent.OpenRideLog) },
                )
            }
        }

        item(key = "group_features") {
            SettingsHubGroup(title = stringResource(R.string.settings_hub_group_features)) {
                SettingsHubRow(
                    icon = Icons.Default.MusicNote,
                    title = stringResource(R.string.settings_hub_audio_title),
                    subtitle = audioSummary,
                    onClick = { onOpenSubScreen(SettingsSubScreen.AUDIO_AND_VOICE) },
                )
                SettingsHubDivider()
                SettingsHubRow(
                    icon = Icons.AutoMirrored.Filled.Chat,
                    title = stringResource(R.string.settings_hub_calls_messages_title),
                    subtitle = callsMessagesSummary,
                    onClick = { onOpenSubScreen(SettingsSubScreen.CALLS_AND_MESSAGES) },
                )
                SettingsHubDivider()
                SettingsHubRow(
                    icon = Icons.Default.Directions,
                    title = stringResource(R.string.settings_hub_nav_weather_title),
                    subtitle = navWeatherSummary,
                    onClick = { onOpenSubScreen(SettingsSubScreen.NAVIGATION_AND_WEATHER) },
                )
                SettingsHubDivider()
                val safetySummary = if (!settings.safety.enabled) {
                    stringResource(R.string.settings_hub_safety_off)
                } else {
                    val contact = settings.safety.emergencyContactName.ifBlank {
                        settings.safety.emergencyContactPhone
                    }
                    if (contact.isBlank()) {
                        stringResource(R.string.settings_hub_safety_no_contact)
                    } else {
                        stringResource(R.string.settings_hub_safety_on, contact)
                    }
                }
                SettingsHubRow(
                    icon = Icons.Default.HealthAndSafety,
                    title = stringResource(R.string.settings_hub_safety_title),
                    subtitle = safetySummary,
                    onClick = { onOpenSubScreen(SettingsSubScreen.SAFETY) },
                )
                SettingsHubDivider()
                val garageSummary = if (!settings.garage.enabled) {
                    stringResource(R.string.settings_hub_garage_off)
                } else {
                    stringResource(R.string.settings_hub_garage_on, settings.garage.actions.size)
                }
                SettingsHubRow(
                    icon = Icons.Default.Garage,
                    title = stringResource(R.string.settings_hub_garage_title),
                    subtitle = garageSummary,
                    onClick = { onOpenSubScreen(SettingsSubScreen.GARAGE) },
                )
            }
        }

        item(key = "group_system") {
            val aiSummary = when (state.aiModelState) {
                com.opensab.domain.ai.AiModelState.NotInstalled ->
                    stringResource(R.string.settings_hub_ai_no_model)
                com.opensab.domain.ai.AiModelState.LowMemory,
                com.opensab.domain.ai.AiModelState.UnsupportedDevice,
                is com.opensab.domain.ai.AiModelState.Error ->
                    stringResource(R.string.settings_ai_hub_unavailable)
                else -> if (settings.ai.enabled) {
                    stringResource(R.string.settings_hub_ai_on)
                } else {
                    stringResource(R.string.settings_hub_ai_off)
                }
            }
            SettingsHubGroup(title = stringResource(R.string.settings_hub_group_system)) {
                SettingsHubRow(
                    icon = Icons.Default.AutoAwesome,
                    title = stringResource(R.string.settings_hub_ai_title),
                    subtitle = aiSummary,
                    onClick = { onOpenSubScreen(SettingsSubScreen.LOCAL_AI) },
                )
                SettingsHubDivider()
                SettingsHubRow(
                    icon = Icons.Default.Tune,
                    title = stringResource(R.string.settings_hub_advanced_title),
                    subtitle = advancedSummary,
                    onClick = { onOpenSubScreen(SettingsSubScreen.ADVANCED) },
                )
                SettingsHubDivider()
                val versionTag = state.appVersionTag.ifBlank {
                    "v${com.opensab.app.BuildConfig.VERSION_NAME}"
                }
                val updatesSummary = when (val update = state.appUpdateState) {
                    AppUpdateState.Checking -> stringResource(R.string.settings_updates_checking)
                    AppUpdateState.UpToDate -> stringResource(R.string.settings_updates_up_to_date, versionTag)
                    is AppUpdateState.Available -> stringResource(
                        R.string.settings_updates_available,
                        update.release.version.tagName,
                    )
                    is AppUpdateState.Downloading -> stringResource(
                        R.string.settings_updates_downloading,
                        update.release.version.tagName,
                    )
                    is AppUpdateState.Verifying -> stringResource(
                        R.string.settings_updates_verifying,
                        update.release.version.tagName,
                    )
                    is AppUpdateState.ReadyToInstall -> stringResource(
                        R.string.settings_updates_ready,
                        update.release.version.tagName,
                    )
                    is AppUpdateState.Error -> stringResource(R.string.settings_updates_error, versionTag)
                    AppUpdateState.Idle -> stringResource(R.string.settings_updates_current, versionTag)
                }
                SettingsHubRow(
                    icon = Icons.Default.SystemUpdate,
                    title = stringResource(R.string.settings_hub_updates_title),
                    subtitle = updatesSummary,
                    onClick = onOpenUpdates,
                    showBadge = state.appUpdateState.hasActionableUpdate(),
                )
                SettingsHubDivider()
                SettingsHubRow(
                    icon = Icons.Default.Info,
                    title = stringResource(R.string.settings_hub_about_title),
                    subtitle = stringResource(R.string.settings_hub_about_desc, versionTag),
                    onClick = onOpenCredits,
                )
            }
        }
    }
}

@Preview(name = "Light Mode", showBackground = true)
@Preview(
    name = "Dark Mode",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun SettingsScreenPreview(
    @PreviewParameter(SettingsScreenPreviewProvider::class) state: SettingsUiState
) {
    OpenSABTheme {
        SettingsScreen(
            state = state,
            onIntent = {}
        )
    }
}
