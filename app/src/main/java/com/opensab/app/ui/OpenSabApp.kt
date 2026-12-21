package com.opensab.app.ui

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.opensab.app.ui.navigation.MainTabsViewModel
import com.opensab.app.ui.navigation.TabAction
import com.opensab.app.ui.navigation.TabNavigation
import com.opensab.app.ui.navigation.TabScaffold
import com.opensab.app.ui.navigation.TabsState
import com.opensab.app.ui.navigation.TopLevelTab
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.opensab.app.R
import com.opensab.app.ui.common.ObserveAsEvents
import com.opensab.app.ui.dashboard.DashboardLiveScreen
import com.opensab.app.ui.dashboard.DashboardUiEvent
import com.opensab.app.ui.dashboard.DashboardViewModel
import com.opensab.app.ui.navigation.AppRoute
import com.opensab.app.ui.permissions.PermissionsRoute
import com.opensab.app.ui.rides.RideChip
import com.opensab.app.ui.rides.RideChipState
import com.opensab.app.ui.rides.RideDetailScreen
import com.opensab.app.ui.rides.PreciseLocationNeed
import com.opensab.app.ui.rides.PreciseLocationNotice
import com.opensab.app.ui.rides.PreciseLocationPrompt
import com.opensab.app.ui.rides.rememberPreciseLocationPrompt
import com.opensab.app.ui.rides.rememberTickingMillis
import com.opensab.app.ui.rides.RideDetailUiEvent
import com.opensab.app.ui.rides.RideDetailViewModel
import com.opensab.app.ui.rides.RideSettingsScreen
import com.opensab.app.ui.rides.RideSettingsUiEvent
import com.opensab.app.ui.rides.RideSettingsViewModel
import com.opensab.app.ui.rides.RideStatsScreen
import com.opensab.app.ui.rides.AllRidesMapScreen
import com.opensab.app.ui.rides.RideStatsUiEvent
import com.opensab.app.ui.rides.RideStatsViewModel
import com.opensab.app.ui.rides.RidesScreen
import com.opensab.app.ui.rides.map.WarmRideMap
import com.opensab.app.ui.rides.map.rememberMapBackdrop
import com.opensab.app.ui.rides.map.rememberMapLayerPicker
import com.opensab.app.ui.rides.RidesUiEvent
import com.opensab.app.ui.rides.RidesViewModel
import com.opensab.app.ui.rides.ShareRide
import com.opensab.app.ui.scan.VehicleScanScreen
import com.opensab.app.ui.scan.VehicleScanUiEvent
import com.opensab.app.ui.scan.VehicleScanViewModel
import com.opensab.app.ui.scan.resolve
import com.opensab.app.ui.sessions.SessionsScreen
import com.opensab.app.ui.sessions.SessionsUiEvent
import com.opensab.app.ui.sessions.SessionsViewModel
import com.opensab.app.ui.sessions.ShareZip
import com.opensab.app.ui.settings.SettingsScreen
import com.opensab.app.ui.settings.SettingsSubScreen
import com.opensab.app.ui.settings.SettingsUiEvent
import com.opensab.app.ui.settings.SettingsViewModel
import com.opensab.app.ui.settings.rootmenu.RootMenuSettingsScreen
import com.opensab.app.ui.settings.rootmenu.RootMenuSettingsUiEvent
import com.opensab.app.ui.settings.rootmenu.RootMenuSettingsViewModel
import com.opensab.app.ui.update.AppUpdateBanner
import com.opensab.app.ui.update.AppUpdateSheet
import com.opensab.app.ui.update.AppUpdateUiEvent
import com.opensab.app.ui.update.AppUpdateViewModel
import com.opensab.app.ui.update.shouldShowBanner
import com.opensab.app.debug.ClusterLabLauncher
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Navigation 3 host. Every route resolves its own Hilt ViewModel and reacts to its own one-off
 * events, so every move between routes has exactly one origin: an event, never a callback the
 * screen was handed.
 */
@Composable
fun OpenSabApp(
    modifier: Modifier = Modifier,
    openRideId: String? = null,
    onRideOpened: () -> Unit = {},
    openUpdateSheet: Boolean = false,
    onUpdateSheetOpened: () -> Unit = {},
) {
    val startViewModel: AppStartViewModel = hiltViewModel()
    val startRoute: AppRoute? by startViewModel.startRoute.collectAsStateWithLifecycle()

    when (val route = startRoute) {
        // "Not known yet". One frame of the theme's background rather than a jump: composing
        // NavDisplay with Scan and correcting it once DataStore answers would flash the scan
        // screen on every first run.
        null -> Unit
        else -> OpenSabNavigation(
            route = route,
            openRideId = openRideId,
            onRideOpened = onRideOpened,
            openUpdateSheet = openUpdateSheet,
            onUpdateSheetOpened = onUpdateSheetOpened,
            modifier = modifier,
        )
    }
}

/**
 * The host proper, composed only once the first route is known. **Sole owner of the three tab
 * stacks and the active tab**, kept as one saveable [TabsState]; every move is a [TabAction]
 * through [TabNavigation.reduce]. The start route is decided once and never re-evaluated.
 */
@Composable
private fun OpenSabNavigation(
    route: AppRoute,
    openRideId: String?,
    onRideOpened: () -> Unit,
    openUpdateSheet: Boolean,
    onUpdateSheetOpened: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var tabs by rememberSaveable(stateSaver = TabsStateSaver) { mutableStateOf(TabNavigation.initial(route)) }
    val tabsViewModel: MainTabsViewModel = hiltViewModel()
    val badges by tabsViewModel.badges.collectAsStateWithLifecycle()
    val chip by tabsViewModel.rideChip.collectAsStateWithLifecycle()
    val updateViewModel: AppUpdateViewModel = hiltViewModel()
    val updateState by updateViewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        updateViewModel.checkOnStartupIfEligible()
    }
    // The update notice opens the sheet over whatever tab is showing.
    LaunchedEffect(openUpdateSheet) {
        if (openUpdateSheet) {
            updateViewModel.openSheetFromNotification()
            onUpdateSheetOpened()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        updateViewModel.refreshInstallPermission()
    }
    ObserveAsEvents(updateViewModel.uiEvents) { event ->
        when (event) {
            is AppUpdateUiEvent.LaunchIntent -> {
                try {
                    context.startActivity(event.intent)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, R.string.update_installer_launch_failed, Toast.LENGTH_SHORT).show()
                } catch (_: SecurityException) {
                    Toast.makeText(context, R.string.update_installer_launch_failed, Toast.LENGTH_SHORT).show()
                } catch (_: IllegalArgumentException) {
                    Toast.makeText(context, R.string.update_installer_launch_failed, Toast.LENGTH_SHORT).show()
                }
            }
            AppUpdateUiEvent.LaunchFailed -> {
                Toast.makeText(context, R.string.update_installer_launch_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }
    val precise = rememberPreciseLocationPrompt(rideLogOn = chip.enabled)
    var preciseNoticeShown by remember { mutableStateOf(precise.memory.noticeShown) }
    if (PreciseLocationPrompt.showUpdateNotice(precise.need, chip.introSeen, preciseNoticeShown)) {
        fun done() {
            precise.memory.noticeShown = true
            preciseNoticeShown = true
        }
        PreciseLocationNotice(
            need = precise.need,
            onAct = {
                done()
                precise.act()
            },
            onDismiss = ::done,
        )
    }

    fun dispatch(action: TabAction) {
        val next = TabNavigation.reduce(tabs, action)
        if (next == null) activity?.finish() else tabs = next
    }

    val landscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }

    // The saved-ride notice opens its ride on the rides tab, over whatever that tab was showing.
    LaunchedEffect(openRideId) {
        val rideId = openRideId ?: return@LaunchedEffect
        if (tabs.active != TopLevelTab.RIDES) dispatch(TabAction.Select(TopLevelTab.RIDES))
        dispatch(TabAction.Push(AppRoute.RideDetail(rideId)))
        onRideOpened()
    }

    // Owned here, set by the ride detail while it is open: the tab bar steps aside for its map.
    // Held by the entry that asked, so one detail leaving never clears what another one set.
    var immersiveOwner by remember { mutableStateOf<Any?>(null) }
    BackHandler(enabled = TabNavigation.backAtTabRoot(tabs)) { dispatch(TabAction.Pop) }

    val provider: (AppRoute) -> NavEntry<AppRoute> = entryProvider {
        entry<AppRoute.Scan> {
            val viewModel: VehicleScanViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    is VehicleScanUiEvent.NavigateToDashboard ->
                        dispatch(TabAction.ReplaceRoot(TopLevelTab.MOTO, AppRoute.Dashboard))
                    is VehicleScanUiEvent.NavigateToPermissions ->
                        dispatch(TabAction.Push(AppRoute.Permissions()))
                    is VehicleScanUiEvent.ShowError ->
                        Toast.makeText(context, event.error.resolve(context), Toast.LENGTH_SHORT)
                            .show()
                }
            }

            VehicleScanScreen(
                state = state,
                onIntent = viewModel::sendIntent,
                modifier = Modifier.fillMaxSize(),
                updateBanner = {
                    if (updateState.shouldShowBanner()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        AppUpdateBanner(
                            state = updateState.updateState,
                            onOpenSheet = updateViewModel::openSheet,
                            onStartDownload = updateViewModel::downloadUpdate,
                            onCancelDownload = updateViewModel::cancelDownload,
                            onInstall = updateViewModel::installReadyApk,
                            onDismiss = updateViewModel::dismissBanner,
                        )
                    }
                },
            )
        }
        entry<AppRoute.Dashboard> {
            val viewModel: DashboardViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    is DashboardUiEvent.NavigateToScan ->
                        dispatch(TabAction.ReplaceRoot(TopLevelTab.MOTO, AppRoute.Scan))
                    is DashboardUiEvent.NavigateToPermissions ->
                        dispatch(TabAction.Push(AppRoute.Permissions()))
                    is DashboardUiEvent.ShowToast ->
                        Toast.makeText(context, event.messageResId, Toast.LENGTH_SHORT).show()
                }
            }

            DashboardLiveScreen(
                state = state,
                onIntent = viewModel::sendIntent,
                modifier = Modifier.fillMaxSize(),
                rideChip = {
                    RideChip(
                        state = RideChipState.of(chip.live, chip.enabled, precise.need == PreciseLocationNeed.NONE),
                        unit = chip.unit,
                        nowMillis = rememberTickingMillis(),
                        onToggle = tabsViewModel::setRideLog,
                        onAllow = precise.act,
                    )
                },
                updateBanner = {
                    if (updateState.shouldShowBanner()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        AppUpdateBanner(
                            state = updateState.updateState,
                            onOpenSheet = updateViewModel::openSheet,
                            onStartDownload = updateViewModel::downloadUpdate,
                            onCancelDownload = updateViewModel::cancelDownload,
                            onInstall = updateViewModel::installReadyApk,
                            onDismiss = updateViewModel::dismissBanner,
                        )
                    }
                },
            )
        }
        entry<AppRoute.RootMenuSettings> {
            val viewModel: RootMenuSettingsViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    RootMenuSettingsUiEvent.NavigateBack -> dispatch(TabAction.Pop)
                }
            }

            RootMenuSettingsScreen(
                state = state,
                onIntent = viewModel::sendIntent,
                modifier = Modifier.fillMaxSize()
            )
        }
        entry<AppRoute.Permissions> { key ->
            PermissionsRoute(
                isIntro = key.isIntro,
                // The intro is not a step a rider can walk back through.
                onNavigateToScan = { dispatch(TabAction.ReplaceRoot(TopLevelTab.MOTO, AppRoute.Scan)) },
                // Reached from Settings, from the scan banner or from the dashboard card it was
                // an ordinary push, and the arrow goes back.
                onNavigateBack = { dispatch(TabAction.Pop) },
                modifier = Modifier.fillMaxSize()
            )
        }
        entry<AppRoute.Settings> {
            SettingsRoute(
                dispatch = { dispatch(it) },
                context = context,
                onOpenUpdates = updateViewModel::openSheet,
            )
        }
        entry<AppRoute.AiSettings> {
            SettingsRoute(
                dispatch = { dispatch(it) },
                context = context,
                initialSubScreen = SettingsSubScreen.LOCAL_AI,
                onExitSubScreen = { dispatch(TabAction.Pop) },
                onOpenUpdates = updateViewModel::openSheet,
            )
        }
        entry<AppRoute.Rides> {
            val viewModel: RidesViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    is RidesUiEvent.NavigateToDetail -> dispatch(TabAction.Push(AppRoute.RideDetail(event.rideId)))
                    RidesUiEvent.NavigateToStats -> dispatch(TabAction.Push(AppRoute.RideStats))
                    is RidesUiEvent.Share -> ShareRide.launch(context, event.file, event.mime, ShareRide.Action.SEND)
                    RidesUiEvent.ExportFailed ->
                        Toast.makeText(context, R.string.rides_export_failed, Toast.LENGTH_SHORT).show()
                }
            }

            WarmRideMap(hasRides = !state.noRidesAtAll, recording = badges.recording)
            RidesScreen(
                state = state,
                onIntent = viewModel::sendIntent,
                modifier = Modifier.fillMaxSize(),
                precise = precise.need,
                onPrecise = precise.act,
                onOpenSettings = { dispatch(TabAction.Push(AppRoute.RideSettings)) },
            )
        }
        entry<AppRoute.RideDetail> { key ->
            val viewModel: RideDetailViewModel = hiltViewModel<RideDetailViewModel, RideDetailViewModel.Factory>(
                creationCallback = { factory -> factory.create(key.rideId) }
            )
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    RideDetailUiEvent.NavigateBack -> dispatch(TabAction.Pop)
                    is RideDetailUiEvent.Share -> ShareRide.launch(context, event.file, event.mime, event.action)
                    RideDetailUiEvent.ExportFailed ->
                        Toast.makeText(context, R.string.rides_export_failed, Toast.LENGTH_SHORT).show()
                    RideDetailUiEvent.AiSummaryFailed ->
                        Toast.makeText(context, R.string.rides_ai_suggest_failed, Toast.LENGTH_SHORT).show()
                }
            }

            val owner = remember { Any() }
            // The detail is the map edge to edge with its sheet: no tab bar while it is open.
            LaunchedEffect(Unit) { immersiveOwner = owner }
            DisposableEffect(Unit) { onDispose { if (immersiveOwner === owner) immersiveOwner = null } }
            RideDetailScreen(
                state = state,
                backdrop = rememberMapBackdrop(state.scene.bounds),
                onIntent = viewModel::sendIntent,
                modifier = Modifier.fillMaxSize(),
                onPickLayer = rememberMapLayerPicker(),
                onOpenSettings = { dispatch(TabAction.Push(AppRoute.RideSettings)) },
                onOpenAiSettings = { dispatch(TabAction.Push(AppRoute.AiSettings)) },
            )
        }
        entry<AppRoute.RideMapAll> {
            val viewModel: RideStatsViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val owner = remember { Any() }
            LaunchedEffect(Unit) { immersiveOwner = owner }
            DisposableEffect(Unit) { onDispose { if (immersiveOwner === owner) immersiveOwner = null } }
            AllRidesMapScreen(
                scene = state.scene,
                backdrop = rememberMapBackdrop(state.scene.bounds),
                onBack = { dispatch(TabAction.Pop) },
                modifier = Modifier.fillMaxSize(),
                rides = state.rides,
                unit = state.unit,
                zone = state.zone,
                onOpenRide = { rideId -> dispatch(TabAction.Push(AppRoute.RideDetail(rideId))) },
                onPickLayer = rememberMapLayerPicker(),
            )
        }
        entry<AppRoute.RideStats> {
            val viewModel: RideStatsViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    is RideStatsUiEvent.NavigateToDetail -> dispatch(TabAction.Push(AppRoute.RideDetail(event.rideId)))
                    RideStatsUiEvent.NavigateBack -> dispatch(TabAction.Pop)
                    RideStatsUiEvent.NavigateToMap -> dispatch(TabAction.Push(AppRoute.RideMapAll))
                }
            }

            RideStatsScreen(state = state, backdrop = rememberMapBackdrop(state.scene.bounds), onIntent = viewModel::sendIntent, modifier = Modifier.fillMaxSize())
        }
        entry<AppRoute.RideSettings> {
            val viewModel: RideSettingsViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    RideSettingsUiEvent.NavigateBack -> dispatch(TabAction.Pop)
                }
            }

            RideSettingsScreen(state = state, onIntent = viewModel::sendIntent, modifier = Modifier.fillMaxSize())
        }
        entry<AppRoute.Sessions> {
            val viewModel: SessionsViewModel = hiltViewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            ObserveAsEvents(viewModel.uiEvents) { event ->
                when (event) {
                    SessionsUiEvent.NavigateBack -> dispatch(TabAction.Pop)
                    SessionsUiEvent.ExportFailed ->
                        Toast.makeText(context, R.string.sessions_export_failed, Toast.LENGTH_SHORT).show()
                    is SessionsUiEvent.Share -> ShareZip.launch(context, event.zip)
                }
            }

            SessionsScreen(
                state = state,
                onIntent = viewModel::sendIntent,
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    // One set of decorated entries per tab, all kept composed: an entry's ViewModel and saved state
    // live while it is on its tab's stack, not while its tab is on screen. A single stack handed to
    // the display would clear the other tabs' ViewModels on every switch, and with them the
    // dashboard's watch on the link. Without the ViewModelStore decorator every entry would resolve
    // its ViewModel against the Activity, so a popped screen would keep observing the orchestrator
    // and replay its buffered navigation events the next time it was shown.
    val entries = TopLevelTab.entries.associateWith { tab ->
        key(tab) {
            rememberDecoratedNavEntries(
                backStack = tabs.stack(tab),
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                ),
                entryProvider = provider,
            )
        }
    }

    TabScaffold(
        tabs = tabs,
        badges = badges,
        landscape = landscape,
        onSelect = { dispatch(TabAction.Select(it)) },
        modifier = modifier.fillMaxSize(),
        immersive = immersiveOwner != null,
    ) { contentModifier ->
        NavDisplay(
            entries = entries.getValue(tabs.active),
            modifier = contentModifier,
            onBack = { dispatch(TabAction.Pop) },
            transitionSpec = {
                (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { it / 14 } + fadeIn(tween(200))) togetherWith
                    (slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { -it / 24 } + fadeOut(tween(150)))
            },
            popTransitionSpec = {
                (slideInHorizontally(tween(200, easing = FastOutSlowInEasing)) { -it / 24 } + fadeIn(tween(180))) togetherWith
                    (slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { it / 14 } + fadeOut(tween(150)))
            },
            predictivePopTransitionSpec = {
                (slideInHorizontally(tween(200, easing = FastOutSlowInEasing)) { -it / 24 } + fadeIn(tween(180))) togetherWith
                    (slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { it / 14 } + fadeOut(tween(150)))
            },
        )
    }

    if (updateState.isSheetOpen) {
        AppUpdateSheet(
            state = updateState,
            onDismiss = updateViewModel::closeSheet,
            onCheckNow = updateViewModel::checkNow,
            onStartDownload = updateViewModel::downloadUpdate,
            onCancelDownload = updateViewModel::cancelDownload,
            onInstall = updateViewModel::installReadyApk,
            onRequestUnknownSources = updateViewModel::requestUnknownSourcesPermission,
            onSetAutoCheck = updateViewModel::setAutoCheckUpdates,
        )
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ClusterLabEntryPoint {
    fun clusterLabLauncher(): ClusterLabLauncher
}

@Composable
private fun SettingsRoute(
    dispatch: (TabAction) -> Unit,
    context: android.content.Context,
    initialSubScreen: SettingsSubScreen? = null,
    onExitSubScreen: (() -> Unit)? = null,
    onOpenUpdates: () -> Unit = {},
) {
    val viewModel: SettingsViewModel = hiltViewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    ObserveAsEvents(viewModel.uiEvents) { event ->
        when (event) {
            is SettingsUiEvent.NavigateBack -> dispatch(TabAction.Pop)
            is SettingsUiEvent.NavigateToPermissions ->
                dispatch(TabAction.Push(AppRoute.Permissions()))
            is SettingsUiEvent.NavigateToRootMenu ->
                dispatch(TabAction.Push(AppRoute.RootMenuSettings))
            is SettingsUiEvent.ShowToast ->
                Toast.makeText(context, event.messageResId, Toast.LENGTH_SHORT).show()
            SettingsUiEvent.NavigateToRideLog ->
                dispatch(TabAction.Push(AppRoute.RideSettings))
            is SettingsUiEvent.NavigateToSessions ->
                dispatch(TabAction.Push(AppRoute.Sessions))
        }
    }

    val launcher = remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, ClusterLabEntryPoint::class.java)
            .clusterLabLauncher()
    }
    SettingsScreen(
        clusterLabLauncher = launcher,
        state = state,
        onIntent = viewModel::sendIntent,
        modifier = Modifier.fillMaxSize(),
        initialSubScreen = initialSubScreen,
        onExitSubScreen = onExitSubScreen,
        onOpenUpdates = onOpenUpdates,
    )
}

private val TabsStateSaver = Saver<TabsState, String>(
    save = { TabNavigation.encode(it) },
    restore = { TabNavigation.decode(it) },
)
