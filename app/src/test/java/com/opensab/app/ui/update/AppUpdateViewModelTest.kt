package com.opensab.app.ui.update

import android.content.Intent
import app.cash.turbine.test
import com.opensab.app.source.update.ApkInstaller
import com.opensab.app.source.update.AppUpdateController
import com.opensab.app.source.update.AppUpdateNotifier
import com.opensab.app.source.update.RecordingUpdatePoster
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.update.AppReleaseInfo
import com.opensab.domain.update.AppUpdateDownloader
import com.opensab.domain.update.AppUpdateRepository
import com.opensab.domain.update.AppUpdateState
import com.opensab.domain.update.AppVersion
import com.opensab.domain.update.FakeAppUpdateStore
import com.opensab.domain.update.GitHubReleaseParser
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.vehicle.KnownVehicle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val sampleRelease = AppReleaseInfo(
        tagName = "v1.0.3",
        version = AppVersion(1, 0, 3),
        releaseNotes = "- Better UX",
        apkUrl = "${GitHubReleaseParser.ALLOWED_APK_URL_PREFIX}v1.0.3/OpenSAB-v1.0.3.apk",
        apkSizeBytes = 10_000_000L,
        apkSha256 = null,
        htmlUrl = "${GitHubReleaseParser.RELEASES_HTML_URL}/tag/v1.0.3",
    )

    @Test
    fun startupCheckSkipsWhileConnectedAndRunsWhenDisconnected() = runTest {
        val sessions = FakeSabSessions()
        sessions.emitConnected()
        val repo = CountingUpdateRepo(Result.success(sampleRelease))
        val vm = createViewModel(repository = repo, sessions = sessions)

        vm.checkOnStartupIfEligible()
        runCurrent()
        assertEquals(0, repo.calls)
        assertTrue(vm.uiState.value.isConnectedToBike)

        sessions.emit(SabSessionState.Disconnected)
        runCurrent()
        vm.checkOnStartupIfEligible()
        runCurrent()
        assertEquals(1, repo.calls)
        assertEquals(AppUpdateState.Available(sampleRelease), vm.uiState.value.updateState)
        assertTrue(vm.uiState.value.shouldShowBanner())
    }

    @Test
    fun installReadyApkOpensSheetWhenUnknownSourcesDeniedAndLaunchesIntentWhenGranted() = runTest {
        val installer = FakeApkInstaller(canInstall = false)
        val apk = File.createTempFile("opensab-1.0.3-", ".apk").apply { deleteOnExit() }
        val vm = createViewModel(
            repository = CountingUpdateRepo(Result.success(sampleRelease)),
            downloader = InstantDownloader(apk),
            installer = installer,
        )

        vm.checkNow()
        runCurrent()
        vm.downloadUpdate()
        runCurrent()
        assertTrue(vm.uiState.value.updateState is AppUpdateState.ReadyToInstall)

        // Permission not granted: opens sheet for 1-tap permission guidance instead of launching installer.
        vm.installReadyApk()
        runCurrent()
        assertTrue(vm.uiState.value.isSheetOpen)
        assertEquals(0, installer.installIntentCalls)

        // User grants permission and returns to app.
        installer.canInstall = true
        vm.refreshInstallPermission()
        assertTrue(vm.uiState.value.canInstallPackages)

        vm.uiEvents.test {
            vm.installReadyApk()
            runCurrent()
            assertTrue(awaitItem() is AppUpdateUiEvent.LaunchIntent)
            assertEquals(1, installer.installIntentCalls)
            cancelAndIgnoreRemainingEvents()
        }
        apk.delete()
    }

    @Test
    fun installReadyApkResetsToAvailableWhenCachedApkWasEvicted() = runTest {
        val installer = FakeApkInstaller(canInstall = true)
        val missingApk = File(System.getProperty("java.io.tmpdir"), "opensab-missing-${System.nanoTime()}.apk")
        missingApk.delete()
        val vm = createViewModel(
            repository = CountingUpdateRepo(Result.success(sampleRelease)),
            downloader = InstantDownloader(missingApk),
            installer = installer,
        )

        vm.checkNow()
        runCurrent()
        vm.downloadUpdate()
        runCurrent()
        assertTrue(vm.uiState.value.updateState is AppUpdateState.ReadyToInstall)

        vm.installReadyApk()
        runCurrent()

        assertEquals(0, installer.installIntentCalls)
        assertEquals(AppUpdateState.Available(sampleRelease, dismissed = false), vm.uiState.value.updateState)
        assertTrue(vm.uiState.value.isSheetOpen)
    }

    @Test
    fun toggleAutoCheckUpdatesPersistsToSettings() = runTest {
        val settingsRepo = FakeSettingsRepository(AppSettings(autoCheckUpdates = true))
        val vm = createViewModel(settingsRepository = settingsRepo)
        runCurrent()
        assertTrue(vm.uiState.value.autoCheckUpdates)

        vm.setAutoCheckUpdates(false)
        runCurrent()

        assertFalse(settingsRepo.getSettings().autoCheckUpdates)
        assertFalse(vm.uiState.value.autoCheckUpdates)
    }

    @Test
    fun treatsConnectingSessionAsRidingAndSkipsStartupCheck() = runTest {
        val sessions = FakeSabSessions()
        sessions.emit(SabSessionState.Connecting(ConnectionStep.ESTABLISHING_SECURITY))
        val repo = CountingUpdateRepo(Result.success(sampleRelease))
        val vm = createViewModel(repository = repo, sessions = sessions)
        runCurrent()

        assertTrue(vm.uiState.value.isConnectedToBike)
        vm.checkOnStartupIfEligible()
        runCurrent()

        assertEquals(0, repo.calls)
        assertFalse(vm.uiState.value.shouldShowBanner())
    }

    @Test
    fun startupCheckAbortsIfBikeStartsConnectingWhileReadingSettings() = runTest {
        val sessions = FakeSabSessions()
        val gate = CompletableDeferred<Unit>()
        val settingsRepo = GatedSettingsRepository(AppSettings(autoCheckUpdates = true), gate)
        val repo = CountingUpdateRepo(Result.success(sampleRelease))
        val vm = createViewModel(repository = repo, settingsRepository = settingsRepo, sessions = sessions)
        runCurrent()

        vm.checkOnStartupIfEligible()
        runCurrent()
        assertEquals(0, repo.calls)

        sessions.emit(SabSessionState.Connecting(ConnectionStep.NEGOTIATING_MTU))
        gate.complete(Unit)
        runCurrent()

        assertEquals(0, repo.calls)
        assertTrue(vm.uiState.value.isConnectedToBike)
    }

    @Test
    fun openSheetCancelsAStandingUpdateNotice() = runTest {
        val poster = RecordingUpdatePoster()
        val vm = createViewModel(poster = poster)

        vm.openSheet()

        assertTrue(vm.uiState.value.isSheetOpen)
        assertEquals(1, poster.cancels)
    }

    @Test
    fun openSheetFromNotificationChecksAgainOnAColdStart() = runTest {
        val repo = CountingUpdateRepo(Result.success(sampleRelease))
        val poster = RecordingUpdatePoster()
        val vm = createViewModel(repository = repo, poster = poster)
        assertEquals(AppUpdateState.Idle, vm.uiState.value.updateState)

        vm.openSheetFromNotification()
        runCurrent()

        assertEquals(1, repo.calls)
        assertTrue(vm.uiState.value.isSheetOpen)
        assertEquals(AppUpdateState.Available(sampleRelease), vm.uiState.value.updateState)
        assertTrue(poster.cancels >= 1)
    }

    @Test
    fun openSheetFromNotificationSkipsTheNetworkWhenTheReleaseIsAlreadyKnown() = runTest {
        val repo = CountingUpdateRepo(Result.success(sampleRelease))
        val vm = createViewModel(repository = repo)
        vm.checkNow()
        runCurrent()
        assertEquals(1, repo.calls)

        vm.openSheetFromNotification()
        runCurrent()

        assertEquals(1, repo.calls)
        assertTrue(vm.uiState.value.isSheetOpen)
        assertEquals(AppUpdateState.Available(sampleRelease), vm.uiState.value.updateState)
    }

    private fun TestScope.createViewModel(
        repository: AppUpdateRepository = CountingUpdateRepo(Result.success(null)),
        downloader: AppUpdateDownloader = InstantDownloader(File("/tmp/test.apk")),
        settingsRepository: SettingsRepository = FakeSettingsRepository(AppSettings(autoCheckUpdates = true)),
        sessions: SabSessions = FakeSabSessions(),
        installer: FakeApkInstaller = FakeApkInstaller(canInstall = true),
        poster: RecordingUpdatePoster = RecordingUpdatePoster(),
    ): AppUpdateViewModel {
        val store = FakeAppUpdateStore()
        val controller = AppUpdateController(
            repository = repository,
            downloader = downloader,
            settingsRepository = settingsRepository,
            installedVersion = AppVersion(1, 0, 2),
            scope = backgroundScope,
            store = store,
        )
        val notifier = AppUpdateNotifier(
            controller = controller,
            sabSessions = sessions,
            settingsRepository = settingsRepository,
            store = store,
            isAppResumed = { true },
            poster = poster,
            scope = backgroundScope,
        )
        return mainDispatcherRule.register(
            AppUpdateViewModel(
                controller = controller,
                apkInstaller = installer,
                settingsRepository = settingsRepository,
                sabSessions = sessions,
                updateNotifier = notifier,
            )
        ).also { vm ->
            backgroundScope.launch(mainDispatcherRule.testDispatcher) { vm.uiState.collect {} }
        }
    }

    private class GatedSettingsRepository(
        initial: AppSettings,
        private val gate: CompletableDeferred<Unit>,
    ) : SettingsRepository {
        private val flow = MutableStateFlow(initial)
        override val settingsFlow: Flow<AppSettings> = flow
        override suspend fun getSettings(): AppSettings {
            gate.await()
            return flow.value
        }

        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
            flow.value = transform(flow.value)
        }

        override suspend fun resetToDefaults() {
            flow.value = AppSettings()
        }
    }

    private class CountingUpdateRepo(
        private val result: Result<AppReleaseInfo?>,
    ) : AppUpdateRepository {
        var calls = 0
        override suspend fun checkForUpdate(): Result<AppReleaseInfo?> {
            calls++
            return result
        }
    }

    private class InstantDownloader(private val file: File) : AppUpdateDownloader {
        override suspend fun download(
            release: AppReleaseInfo,
            onProgress: (Long, Long) -> Unit,
            onVerifying: () -> Unit,
        ): Result<File> {
            onProgress(release.apkSizeBytes, release.apkSizeBytes)
            onVerifying()
            return Result.success(file)
        }
    }

    private class FakeApkInstaller(var canInstall: Boolean) : ApkInstaller {
        var installIntentCalls = 0
        var unknownSourcesCalls = 0
        override fun canInstallPackages(): Boolean = canInstall
        override fun createUnknownSourcesIntent(): Intent {
            unknownSourcesCalls++
            return Intent()
        }

        override fun createInstallIntent(apkFile: File): Intent {
            installIntentCalls++
            return Intent()
        }
    }

    private class FakeSabSessions : SabSessions {
        private val _state = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
        override val state: StateFlow<SabSessionState> = _state.asStateFlow()

        fun emit(next: SabSessionState) {
            _state.value = next
        }

        fun emitConnected() = emit(
            SabSessionState.Connected(
                vehicle = KnownVehicle(
                    macAddress = "02:00:00:00:00:01",
                    displayName = "Honda CB650R",
                    vehicleInfo = VehicleInformation(
                        vehicleType = 0x01,
                        displayCapability = byteArrayOf(0x01, 0x02),
                        switchType = SwitchType.TYPE_B,
                        categoryId = 0x01,
                        seriesCode = "RH16",
                        destinationId = DestinationId.EU,
                    ),
                ),
                session = SecuritySession("02:00:00:00:00:01", ByteArray(16), isValidated = true),
            )
        )
    }
}
