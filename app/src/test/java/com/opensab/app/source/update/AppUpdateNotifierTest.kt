package com.opensab.app.source.update

import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateNotifierTest {

    private fun release(version: String) = AppReleaseInfo(
        tagName = "v$version",
        version = AppVersion.parse(version)!!,
        releaseNotes = "Changelog for $version",
        apkUrl = "${GitHubReleaseParser.ALLOWED_APK_URL_PREFIX}v$version/OpenSAB-v$version.apk",
        apkSizeBytes = 10_000_000L,
        apkSha256 = null,
        htmlUrl = "${GitHubReleaseParser.RELEASES_HTML_URL}/tag/v$version",
    )

    private val v103 = release("1.0.3")
    private val v104 = release("1.0.4")

    @Test
    fun startCreatesTheChannel() = runTest {
        val h = harness()
        h.notifier.start()
        runCurrent()

        assertEquals(1, h.poster.channelsCreated)
    }

    @Test
    fun disconnectAfterARideTriggersTheCheck() = runTest {
        val h = harness()
        h.notifier.start()
        runCurrent()
        assertEquals("Starting disconnected is not the end of a ride", 0, h.repo.calls)

        h.sessions.value = connected()
        runCurrent()
        assertEquals(0, h.repo.calls)

        h.sessions.value = SabSessionState.Disconnected
        runCurrent()
        assertEquals(1, h.repo.calls)
    }

    @Test
    fun connectingThatNeverConnectedDoesNotTriggerTheCheck() = runTest {
        val h = harness()
        h.notifier.start()
        runCurrent()

        h.sessions.value = SabSessionState.Connecting(ConnectionStep.ESTABLISHING_SECURITY)
        runCurrent()
        h.sessions.value = SabSessionState.Disconnected
        runCurrent()

        assertEquals(0, h.repo.calls)
    }

    @Test
    fun availableAfterARidePostsOnceAndRemembersTheTag() = runTest {
        val h = harness()
        h.notifier.start()
        endRide(h)

        assertEquals(listOf(v103), h.poster.posted)
        assertEquals("v1.0.3", h.store.notifiedTag)

        // The same release offered again (another check) is never announced twice.
        h.controller.checkNow()
        runCurrent()
        assertEquals(AppUpdateState.Available(v103), h.controller.state.value)
        assertEquals(1, h.poster.posted.size)
    }

    @Test
    fun aNewerTagNotifiesAgain() = runTest {
        val h = harness()
        h.notifier.start()
        endRide(h)

        h.repo.nextResult = Result.success(v104)
        h.controller.checkNow()
        runCurrent()

        assertEquals(listOf(v103, v104), h.poster.posted)
        assertEquals("v1.0.4", h.store.notifiedTag)
    }

    @Test
    fun suppressedWhileTheAppIsInTheForeground() = runTest {
        val h = harness(resumed = true)
        h.notifier.start()
        endRide(h)

        assertEquals(AppUpdateState.Available(v103), h.controller.state.value)
        assertTrue(h.poster.posted.isEmpty())
        assertNull("A suppressed notice must not burn the tag", h.store.notifiedTag)
    }

    @Test
    fun suppressedWhenAutomaticChecksAreOff() = runTest {
        val h = harness(autoCheck = false)
        h.notifier.start()
        runCurrent()

        h.controller.checkNow()
        runCurrent()

        assertEquals(AppUpdateState.Available(v103), h.controller.state.value)
        assertTrue(h.poster.posted.isEmpty())
        assertNull(h.store.notifiedTag)
    }

    @Test
    fun suppressedWhenNotificationsAreNotAllowed() = runTest {
        val h = harness()
        h.poster.canPost = false
        h.notifier.start()
        endRide(h)

        assertTrue(h.poster.posted.isEmpty())
        assertNull("The tag is only recorded once the notice was actually posted", h.store.notifiedTag)
    }

    @Test
    fun aNoticeTheSystemRefusedDoesNotBurnTheTag() = runTest {
        val h = harness()
        h.poster.postSucceeds = false
        h.notifier.start()
        endRide(h)

        assertNull(h.store.notifiedTag)
    }

    @Test
    fun suppressedWhileRiding() = runTest {
        val h = harness()
        h.sessions.value = connected()
        h.notifier.start()
        runCurrent()

        h.controller.checkNow()
        runCurrent()

        assertEquals(AppUpdateState.Available(v103), h.controller.state.value)
        assertTrue(h.poster.posted.isEmpty())
    }

    @Test
    fun aTagAnnouncedByAnEarlierProcessIsNotAnnouncedAgain() = runTest {
        val h = harness(store = FakeAppUpdateStore(notifiedTag = "v1.0.3"))
        h.notifier.start()
        endRide(h)

        assertTrue(h.poster.posted.isEmpty())
    }

    @Test
    fun dismissingTheBannerCancelsTheNoticeAndRemembersTheTag() = runTest {
        val h = harness(resumed = true)
        h.notifier.start()
        endRide(h)
        assertNull(h.store.notifiedTag)
        val cancelsBefore = h.poster.cancels

        h.controller.dismissCurrentVersion()
        runCurrent()

        assertTrue(h.poster.cancels > cancelsBefore)
        assertEquals("v1.0.3", h.store.notifiedTag)

        // After a restart the dismissed version stays silent even with the app in the background.
        val restarted = harness(store = h.store)
        restarted.notifier.start()
        endRide(restarted)
        assertTrue(restarted.poster.posted.isEmpty())
    }

    @Test
    fun downloadingCancelsTheNotice() = runTest {
        val gate = CompletableDeferred<Unit>()
        val h = harness(downloader = FakeDownloader { _, onProgress ->
            onProgress(1_000L, 10_000_000L)
            gate.await()
            Result.success(File("/tmp/opensab.apk"))
        })
        h.notifier.start()
        endRide(h)
        val cancelsBefore = h.poster.cancels

        h.controller.downloadUpdate()
        runCurrent()

        assertTrue(h.controller.state.value is AppUpdateState.Downloading)
        assertEquals(cancelsBefore + 1, h.poster.cancels)
        gate.complete(Unit)
        runCurrent()
    }

    @Test
    fun upToDateCancelsTheNotice() = runTest {
        val h = harness()
        h.notifier.start()
        endRide(h)
        val cancelsBefore = h.poster.cancels

        h.repo.nextResult = Result.success(null)
        h.controller.checkNow()
        runCurrent()

        assertEquals(AppUpdateState.UpToDate, h.controller.state.value)
        assertEquals(cancelsBefore + 1, h.poster.cancels)
    }

    @Test
    fun cancelNotificationCancelsTheNotice() = runTest {
        val h = harness()

        h.notifier.cancelNotification()

        assertEquals(1, h.poster.cancels)
    }

    private fun TestScope.endRide(h: Harness) {
        runCurrent()
        h.sessions.value = connected()
        runCurrent()
        h.sessions.value = SabSessionState.Disconnected
        runCurrent()
    }

    private class Harness(
        val notifier: AppUpdateNotifier,
        val controller: AppUpdateController,
        val repo: FakeRepository,
        val sessions: MutableStateFlow<SabSessionState>,
        val store: FakeAppUpdateStore,
        val poster: RecordingUpdatePoster,
    )

    private fun TestScope.harness(
        resumed: Boolean = false,
        autoCheck: Boolean = true,
        store: FakeAppUpdateStore = FakeAppUpdateStore(),
        downloader: AppUpdateDownloader = FakeDownloader { _, _ -> Result.success(File("/tmp/x.apk")) },
    ): Harness {
        val repo = FakeRepository(Result.success(v103))
        val settings = FakeSettingsRepository(AppSettings(autoCheckUpdates = autoCheck))
        val sessionState = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
        val sessions = object : SabSessions {
            override val state: StateFlow<SabSessionState> = sessionState
        }
        val controller = AppUpdateController(
            repository = repo,
            downloader = downloader,
            settingsRepository = settings,
            installedVersion = AppVersion(1, 0, 2),
            scope = backgroundScope,
            store = store,
            nowMillis = { 100_000_000L },
        )
        val poster = RecordingUpdatePoster()
        val notifier = AppUpdateNotifier(
            controller = controller,
            sabSessions = sessions,
            settingsRepository = settings,
            store = store,
            isAppResumed = { resumed },
            poster = poster,
            scope = backgroundScope,
        )
        return Harness(notifier, controller, repo, sessionState, store, poster)
    }

    private fun connected() = SabSessionState.Connected(
        vehicle = KnownVehicle(
            macAddress = "02:00:00:00:00:01",
            displayName = "Test bike",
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

    private class FakeRepository(var nextResult: Result<AppReleaseInfo?>) : AppUpdateRepository {
        var calls = 0
        override suspend fun checkForUpdate(): Result<AppReleaseInfo?> {
            calls++
            return nextResult
        }
    }

    private class FakeDownloader(
        private val block: suspend (AppReleaseInfo, (Long, Long) -> Unit) -> Result<File>,
    ) : AppUpdateDownloader {
        override suspend fun download(
            release: AppReleaseInfo,
            onProgress: (Long, Long) -> Unit,
            onVerifying: () -> Unit,
        ): Result<File> = block(release, onProgress)
    }
}
