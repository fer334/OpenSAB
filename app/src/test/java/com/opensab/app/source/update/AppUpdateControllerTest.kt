package com.opensab.app.source.update

import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.update.AppReleaseInfo
import com.opensab.domain.update.AppUpdateDownloader
import com.opensab.domain.update.AppUpdateError
import com.opensab.domain.update.AppUpdateException
import com.opensab.domain.update.AppUpdateRepository
import com.opensab.domain.update.AppUpdateState
import com.opensab.domain.update.AppUpdateStore
import com.opensab.domain.update.AppVersion
import com.opensab.domain.update.FakeAppUpdateStore
import com.opensab.domain.update.GitHubReleaseParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateControllerTest {

    private fun release(version: String = "1.0.3") = AppReleaseInfo(
        tagName = "v$version",
        version = AppVersion.parse(version)!!,
        releaseNotes = "Changelog for $version",
        apkUrl = "${GitHubReleaseParser.ALLOWED_APK_URL_PREFIX}v$version/OpenSAB-v$version.apk",
        apkSizeBytes = 10_000_000L,
        apkSha256 = null,
        htmlUrl = "${GitHubReleaseParser.RELEASES_HTML_URL}/tag/v$version",
    )

    @Test
    fun startupCheckSkipsWhenRiding() = runTest {
        val repo = FakeUpdateRepository(Result.success(release()))
        val controller = createController(repository = repo)

        controller.checkOnStartupIfEligible(isRiding = true)
        runCurrent()

        assertEquals(0, repo.calls)
        assertEquals(AppUpdateState.Idle, controller.state.value)
    }

    @Test
    fun startupCheckSkipsWhenAutoCheckDisabled() = runTest {
        val repo = FakeUpdateRepository(Result.success(release()))
        val settings = FakeSettingsRepository(AppSettings(autoCheckUpdates = false))
        val controller = createController(repository = repo, settingsRepository = settings)

        controller.checkOnStartupIfEligible(isRiding = false)
        runCurrent()

        assertEquals(0, repo.calls)
        assertEquals(AppUpdateState.Idle, controller.state.value)
    }

    @Test
    fun startupCheckThrottlesWithinWindowAndRetriesAfterWindow() = runTest {
        var now = 1_000_000L
        val repo = FakeUpdateRepository(Result.success(null))
        val controller = createController(
            repository = repo,
            nowMillis = { now },
            throttleMillis = 60_000L,
        )

        controller.checkOnStartupIfEligible(isRiding = false)
        runCurrent()
        assertEquals(1, repo.calls)
        assertEquals(AppUpdateState.UpToDate, controller.state.value)

        now += 30_000L
        controller.checkOnStartupIfEligible(isRiding = false)
        runCurrent()
        assertEquals("Should skip within throttle window", 1, repo.calls)

        now += 31_000L
        repo.nextResult = Result.success(release("1.0.4"))
        controller.checkOnStartupIfEligible(isRiding = false)
        runCurrent()
        assertEquals(2, repo.calls)
        assertEquals(AppUpdateState.Available(release("1.0.4"), dismissed = false), controller.state.value)
    }

    @Test
    fun startupCheckFailsSilentlyWithoutExposingError() = runTest {
        val repo = FakeUpdateRepository(Result.failure(AppUpdateException(AppUpdateError.Network, "offline")))
        val controller = createController(repository = repo)

        controller.checkOnStartupIfEligible(isRiding = false)
        runCurrent()

        assertEquals(1, repo.calls)
        assertEquals(AppUpdateState.Idle, controller.state.value)
    }

    @Test
    fun manualCheckNowTransitionsToAvailableUpToDateOrError() = runTest {
        val repo = FakeUpdateRepository(Result.success(release()))
        val controller = createController(repository = repo)

        controller.checkNow()
        runCurrent()
        assertEquals(AppUpdateState.Available(release(), dismissed = false), controller.state.value)

        repo.nextResult = Result.success(null)
        controller.checkNow()
        runCurrent()
        assertEquals(AppUpdateState.UpToDate, controller.state.value)

        repo.nextResult = Result.failure(AppUpdateException(AppUpdateError.HttpStatus(403), "rate limited"))
        controller.checkNow()
        runCurrent()
        assertEquals(AppUpdateState.Error(AppUpdateError.HttpStatus(403)), controller.state.value)
    }

    @Test
    fun downloadFlowsThroughDownloadingVerifyingAndReadyToInstall() = runTest {
        val rel = release()
        val repo = FakeUpdateRepository(Result.success(rel))
        val gate = CompletableDeferred<Unit>()
        val apkFile = File("/tmp/opensab-1.0.3.apk")
        val downloader = FakeUpdateDownloader { _, onProgress, onVerifying ->
            onProgress(5_000_000L, 10_000_000L)
            gate.await()
            onVerifying()
            Result.success(apkFile)
        }
        val controller = createController(repository = repo, downloader = downloader)

        controller.checkNow()
        runCurrent()
        controller.downloadUpdate()
        runCurrent()

        val downloading = controller.state.value as AppUpdateState.Downloading
        assertEquals(5_000_000L, downloading.bytesDownloaded)
        assertEquals(0.5f, downloading.progress)

        gate.complete(Unit)
        runCurrent()

        assertEquals(AppUpdateState.ReadyToInstall(rel, apkFile.absolutePath), controller.state.value)
    }

    @Test
    fun cancelDownloadStopsTransferAndRestoresAvailableState() = runTest {
        val rel = release()
        val repo = FakeUpdateRepository(Result.success(rel))
        val neverFinishes = CompletableDeferred<Unit>()
        var downloadCancelled = false
        val downloader = FakeUpdateDownloader { _, onProgress, _ ->
            onProgress(1_000L, 10_000_000L)
            try {
                neverFinishes.await()
            } catch (ce: CancellationException) {
                downloadCancelled = true
                throw ce
            }
            Result.success(File("/tmp/unused.apk"))
        }
        val controller = createController(repository = repo, downloader = downloader)

        controller.checkNow()
        runCurrent()
        controller.downloadUpdate()
        runCurrent()
        assertTrue(controller.state.value is AppUpdateState.Downloading)

        controller.cancelDownload()
        runCurrent()

        assertTrue("Cancelling download must cancel its coroutine", downloadCancelled)
        assertEquals(AppUpdateState.Available(rel, dismissed = false), controller.state.value)
    }

    @Test
    fun dismissCurrentVersionHidesBannerUntilNewerReleaseOrManualCheck() = runTest {
        var now = 0L
        val v103 = release("1.0.3")
        val v104 = release("1.0.4")
        val repo = FakeUpdateRepository(Result.success(v103))
        val controller = createController(
            repository = repo,
            nowMillis = { now },
            throttleMillis = 1_000L,
        )

        controller.checkOnStartupIfEligible(isRiding = false)
        runCurrent()
        assertFalse((controller.state.value as AppUpdateState.Available).dismissed)

        controller.dismissCurrentVersion()
        assertTrue((controller.state.value as AppUpdateState.Available).dismissed)

        // Subsequent automatic check for the same version stays dismissed.
        now += 2_000L
        controller.checkOnStartupIfEligible(isRiding = false)
        runCurrent()
        assertTrue((controller.state.value as AppUpdateState.Available).dismissed)

        // Manual check clears dismissal so user can re-inspect.
        controller.checkNow()
        runCurrent()
        assertFalse((controller.state.value as AppUpdateState.Available).dismissed)

        // Dismissing v1.0.3 does not hide a newer v1.0.4.
        controller.dismissCurrentVersion()
        now += 2_000L
        repo.nextResult = Result.success(v104)
        controller.checkOnStartupIfEligible(isRiding = false)
        runCurrent()
        assertEquals(AppUpdateState.Available(v104, dismissed = false), controller.state.value)
    }

    @Test
    fun cancelThenImmediateRedownloadDoesNotLetStaleUnwindClobberSecondAttempt() = runTest {
        val rel = release()
        val repo = FakeUpdateRepository(Result.success(rel))
        val firstUnwindGate = CompletableDeferred<Unit>()
        val secondFinishGate = CompletableDeferred<Unit>()
        val secondApk = File("/tmp/opensab-1.0.3-second.apk")
        var attempt = 0
        val downloader = FakeUpdateDownloader { _, onProgress, onVerifying ->
            val currentAttempt = ++attempt
            if (currentAttempt == 1) {
                try {
                    onProgress(1_000L, 10_000_000L)
                    CompletableDeferred<Unit>().await()
                } finally {
                    // Simulate a slow/non-cancellable unwind that also emits a late callback
                    // after download #2 has already started.
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        firstUnwindGate.await()
                        onProgress(2_000L, 10_000_000L)
                    }
                }
                Result.success(File("/tmp/stale.apk"))
            } else {
                onProgress(7_500_000L, 10_000_000L)
                secondFinishGate.await()
                onVerifying()
                Result.success(secondApk)
            }
        }
        val controller = createController(repository = repo, downloader = downloader)

        controller.checkNow()
        runCurrent()

        // Start download #1, cancel it, and immediately start download #2 while #1 is still unwinding.
        controller.downloadUpdate()
        runCurrent()
        controller.cancelDownload()
        controller.downloadUpdate()
        runCurrent()

        val dl2 = controller.state.value as AppUpdateState.Downloading
        assertEquals(7_500_000L, dl2.bytesDownloaded)

        // Now let job #1 finish unwinding and emit its late progress + CancellationException.
        firstUnwindGate.complete(Unit)
        runCurrent()

        val stillDl2 = controller.state.value as AppUpdateState.Downloading
        assertEquals(
            "Stale job #1 unwind must not overwrite job #2's progress or state",
            7_500_000L,
            stillDl2.bytesDownloaded,
        )

        secondFinishGate.complete(Unit)
        runCurrent()
        assertEquals(AppUpdateState.ReadyToInstall(rel, secondApk.absolutePath), controller.state.value)
    }

    @Test
    fun inFlightStartupCheckFinishingAfterDownloadStartsDoesNotOverwriteDownloadingOrReady() = runTest {
        val rel = release("1.0.3")
        val checkGate = CompletableDeferred<Result<AppReleaseInfo?>>()
        var repoCalls = 0
        val repo = object : AppUpdateRepository {
            override suspend fun checkForUpdate(): Result<AppReleaseInfo?> {
                repoCalls++
                return if (repoCalls == 1) {
                    Result.success(rel)
                } else {
                    // Non-cancellable slow response simulating a socket call completing just after cancel.
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        checkGate.await()
                    }
                }
            }
        }
        val downloadGate = CompletableDeferred<Unit>()
        val apkFile = File("/tmp/opensab-1.0.3.apk")
        val downloader = FakeUpdateDownloader { _, onProgress, onVerifying ->
            onProgress(4_000_000L, 10_000_000L)
            downloadGate.await()
            onVerifying()
            Result.success(apkFile)
        }
        var now = 0L
        val controller = createController(
            repository = repo,
            downloader = downloader,
            nowMillis = { now },
            throttleMillis = 1_000L,
        )

        // First check discovers v1.0.3.
        controller.checkNow()
        runCurrent()
        assertEquals(AppUpdateState.Available(rel), controller.state.value)

        // Advance past throttle and trigger a startup check that stays in flight.
        now += 5_000L
        controller.checkOnStartupIfEligible(isRiding = false)
        runCurrent()

        // Rider starts downloading while the startup check is still in flight.
        controller.downloadUpdate()
        runCurrent()
        assertTrue(controller.state.value is AppUpdateState.Downloading)

        // Startup check completes late with UpToDate (null) — must NOT overwrite Downloading.
        checkGate.complete(Result.success(null))
        runCurrent()
        assertTrue(
            "Late startup check must not clobber active download",
            controller.state.value is AppUpdateState.Downloading,
        )

        downloadGate.complete(Unit)
        runCurrent()
        assertEquals(AppUpdateState.ReadyToInstall(rel, apkFile.absolutePath), controller.state.value)
    }

    @Test
    fun invalidateReadyApkResetsReadyStateBackToAvailable() = runTest {
        val rel = release()
        val apkFile = File("/tmp/opensab-evicted.apk")
        val controller = createController(
            repository = FakeUpdateRepository(Result.success(rel)),
            downloader = FakeUpdateDownloader { _, _, _ -> Result.success(apkFile) },
        )

        controller.checkNow()
        runCurrent()
        controller.downloadUpdate()
        runCurrent()
        assertEquals(AppUpdateState.ReadyToInstall(rel, apkFile.absolutePath), controller.state.value)

        controller.invalidateReadyApk(apkFile.absolutePath)
        assertEquals(AppUpdateState.Available(rel, dismissed = false), controller.state.value)
    }

    @Test
    fun readyToInstallRecordsWhetherSha256WasVerified() = runTest {
        val withSha = release("1.0.3").copy(apkSha256 = "a".repeat(64))
        val withoutSha = release("1.0.4").copy(apkSha256 = null)
        val repo = FakeUpdateRepository(Result.success(withSha))
        val apkFile = File("/tmp/opensab-verified.apk")
        val controller = createController(
            repository = repo,
            downloader = FakeUpdateDownloader { _, _, _ -> Result.success(apkFile) },
        )

        controller.checkNow()
        runCurrent()
        controller.downloadUpdate()
        runCurrent()
        val readyVerified = controller.state.value as AppUpdateState.ReadyToInstall
        assertTrue(readyVerified.sha256Verified)

        repo.nextResult = Result.success(withoutSha)
        controller.checkNow()
        runCurrent()
        controller.downloadUpdate()
        runCurrent()
        val readyUnverified = controller.state.value as AppUpdateState.ReadyToInstall
        assertFalse(readyUnverified.sha256Verified)
    }

    @Test
    fun startupCheckReChecksIsRidingAfterReadingSettings() = runTest {
        val gate = CompletableDeferred<Unit>()
        val settings = GatedSettingsRepository(AppSettings(autoCheckUpdates = true), gate)
        val repo = FakeUpdateRepository(Result.success(release()))
        val controller = createController(repository = repo, settingsRepository = settings)
        var riding = false

        controller.checkOnStartupIfEligible(isRiding = { riding })
        runCurrent()
        assertEquals(0, repo.calls)

        // Rider starts connecting to the bike while DataStore is reading settings.
        riding = true
        gate.complete(Unit)
        runCurrent()

        assertEquals("Must not hit network once riding flips to true", 0, repo.calls)
        assertEquals(AppUpdateState.Idle, controller.state.value)
    }

    @Test
    fun dismissCurrentVersionDismissesReadyToInstallAndDownloadErrorBanners() = runTest {
        val rel = release()
        val apkFile = File("/tmp/opensab-ready.apk")
        var failDownload = false
        val controller = createController(
            repository = FakeUpdateRepository(Result.success(rel)),
            downloader = FakeUpdateDownloader { _, _, _ ->
                if (failDownload) {
                    Result.failure(AppUpdateException(AppUpdateError.Network, "offline"))
                } else {
                    Result.success(apkFile)
                }
            },
        )

        controller.checkNow()
        runCurrent()
        controller.downloadUpdate()
        runCurrent()
        val ready = controller.state.value as AppUpdateState.ReadyToInstall
        assertFalse(ready.dismissed)

        controller.dismissCurrentVersion()
        val dismissedReady = controller.state.value as AppUpdateState.ReadyToInstall
        assertTrue(dismissedReady.dismissed)
        assertEquals(apkFile.absolutePath, dismissedReady.apkPath)

        // Trigger a download failure and confirm dismissing hides the error banner cleanly.
        failDownload = true
        controller.downloadUpdate()
        runCurrent()
        assertEquals(AppUpdateState.Error(AppUpdateError.Network, release = rel), controller.state.value)

        controller.dismissCurrentVersion()
        assertEquals(AppUpdateState.Available(rel, dismissed = true), controller.state.value)
    }

    @Test
    fun defaultThrottleIsOneDay() {
        assertEquals(24L * 60L * 60L * 1000L, AppUpdateController.DEFAULT_CHECK_THROTTLE_MILLIS)
    }

    @Test
    fun persistedThrottleSurvivesANewControllerInstance() = runTest {
        var now = 100_000_000L
        val store = FakeAppUpdateStore()
        val repo = FakeUpdateRepository(Result.success(null))
        val first = createController(repository = repo, nowMillis = { now }, store = store)

        first.checkOnStartupIfEligible(isRiding = false)
        runCurrent()
        assertEquals(1, repo.calls)
        assertEquals(now, store.lastCheck)

        // The process dies and comes back an hour later with a brand new controller.
        now += 60L * 60L * 1000L
        val second = createController(repository = repo, nowMillis = { now }, store = store)
        second.checkOnStartupIfEligible(isRiding = false)
        runCurrent()
        assertEquals("A restart must not reset the daily throttle", 1, repo.calls)

        now += AppUpdateController.DEFAULT_CHECK_THROTTLE_MILLIS
        second.checkOnStartupIfEligible(isRiding = false)
        runCurrent()
        assertEquals(2, repo.calls)
    }

    @Test
    fun clockSetBackwardsDoesNotBlockTheCheck() = runTest {
        val store = FakeAppUpdateStore(lastCheck = 500_000_000L)
        val repo = FakeUpdateRepository(Result.success(null))
        val controller = createController(repository = repo, nowMillis = { 400_000_000L }, store = store)

        controller.checkOnStartupIfEligible(isRiding = false)
        runCurrent()

        assertEquals(1, repo.calls)
        assertEquals(400_000_000L, store.lastCheck)
    }

    @Test
    fun failedCheckDoesNotConsumeTheThrottle() = runTest {
        var now = 100_000_000L
        val store = FakeAppUpdateStore()
        val repo = FakeUpdateRepository(Result.failure(AppUpdateException(AppUpdateError.Network, "offline")))
        val controller = createController(repository = repo, nowMillis = { now }, store = store)

        controller.checkOnStartupIfEligible(isRiding = false)
        runCurrent()
        assertEquals(1, repo.calls)
        assertEquals(0L, store.lastCheck)

        now += 60_000L
        repo.nextResult = Result.success(release())
        controller.checkOnStartupIfEligible(isRiding = false)
        runCurrent()
        assertEquals(2, repo.calls)
        assertEquals(now, store.lastCheck)
        assertEquals(AppUpdateState.Available(release()), controller.state.value)
    }

    @Test
    fun manualCheckBypassesTheThrottleAndRecordsASuccessfulCheck() = runTest {
        val now = 100_000_000L
        val store = FakeAppUpdateStore(lastCheck = now - 1_000L)
        val repo = FakeUpdateRepository(Result.success(null))
        val controller = createController(repository = repo, nowMillis = { now }, store = store)

        controller.checkNow()
        runCurrent()
        assertEquals(1, repo.calls)
        assertEquals(now, store.lastCheck)

        controller.checkOnStartupIfEligible(isRiding = false)
        runCurrent()
        assertEquals(1, repo.calls)
    }

    private fun TestScope.createController(
        repository: AppUpdateRepository = FakeUpdateRepository(Result.success(null)),
        downloader: AppUpdateDownloader = FakeUpdateDownloader { _, _, _ -> Result.success(File("/tmp/x.apk")) },
        settingsRepository: SettingsRepository = FakeSettingsRepository(AppSettings(autoCheckUpdates = true)),
        nowMillis: () -> Long = { 10_000L },
        throttleMillis: Long = AppUpdateController.DEFAULT_CHECK_THROTTLE_MILLIS,
        store: AppUpdateStore = FakeAppUpdateStore(),
    ) = AppUpdateController(
        repository = repository,
        downloader = downloader,
        settingsRepository = settingsRepository,
        installedVersion = AppVersion(1, 0, 2),
        scope = backgroundScope,
        store = store,
        nowMillis = nowMillis,
        checkThrottleMillis = throttleMillis,
    )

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

    private class FakeUpdateRepository(
        var nextResult: Result<AppReleaseInfo?>,
    ) : AppUpdateRepository {
        var calls = 0
        override suspend fun checkForUpdate(): Result<AppReleaseInfo?> {
            calls++
            return nextResult
        }
    }

    private class FakeUpdateDownloader(
        private val block: suspend (
            AppReleaseInfo,
            (Long, Long) -> Unit,
            () -> Unit,
        ) -> Result<File>,
    ) : AppUpdateDownloader {
        override suspend fun download(
            release: AppReleaseInfo,
            onProgress: (Long, Long) -> Unit,
            onVerifying: () -> Unit,
        ): Result<File> = block(release, onProgress, onVerifying)
    }
}
