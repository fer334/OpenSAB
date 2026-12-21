package com.opensab.app.ui.settings

import app.cash.turbine.test
import com.opensab.app.R
import com.opensab.app.logging.JournalUsageSource
import com.opensab.app.source.music.FakeMediaAppScanner
import com.opensab.app.source.music.InMemoryFavoriteMediaRepository
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.permissions.FakePermissionStatusReader
import com.opensab.app.ui.permissions.PermissionCatalog
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import com.opensab.domain.music.FakeMediaLibraryBrowser
import com.opensab.domain.music.MediaAppInfo
import com.opensab.domain.music.MediaControllerAdapter
import com.opensab.domain.music.MediaLibraryBrowser
import com.opensab.domain.music.MediaLibraryNode
import com.opensab.domain.music.MockMediaControllerAdapter
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.MuteAction
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.settings.ThemeMode
import com.opensab.logging.journal.ExportRequest
import com.opensab.logging.journal.JournalReader
import com.opensab.logging.journal.JournalUsage
import com.opensab.logging.journal.SessionListing
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.crypto.InMemorySecureKeyStore
import com.opensab.sab.session.vehicle.BodyStyle
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.InMemoryVehicleRepository
import com.opensab.sab.session.vehicle.KnownVehicle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.SabSessionState
import java.io.File
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val mac = "AA:BB:CC:11:22:33"

    private val mediaApps = listOf(
        MediaAppInfo("com.spotify.music", "Spotify"),
        MediaAppInfo("com.google.android.apps.youtube.music", "YouTube Music")
    )

    @Test
    fun initialStateLoadsSettingsKnownVehiclesAndInstalledMediaApps() = runTest {
        val vehicleRepo = InMemoryVehicleRepository().apply { saveVehicle(knownVehicle()) }
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(AppSettings(verboseLogging = true)),
            vehicleRepository = vehicleRepo
        )

        assertEquals(true, viewModel.uiState.value.settings.verboseLogging)
        assertEquals(listOf(mac), viewModel.uiState.value.knownVehicles.map { it.macAddress })
        assertEquals(2, viewModel.uiState.value.installedMediaApps.size)
    }

    @Test
    fun verboseLoggingShowsOnInADebugBuildWhenUnchosen() = runTest {
        val viewModel = createViewModel(settingsRepository = FakeSettingsRepository(AppSettings()), isDebuggable = true)
        runCurrent()
        assertTrue(viewModel.uiState.value.verboseLogging)
    }

    @Test
    fun verboseLoggingShowsOffInAReleaseWhenUnchosen() = runTest {
        val viewModel = createViewModel(settingsRepository = FakeSettingsRepository(AppSettings()), isDebuggable = false)
        runCurrent()
        assertFalse(viewModel.uiState.value.verboseLogging)
    }

    @Test
    fun updateSettingsIntentPersistsChangesInTheRepository() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val viewModel = createViewModel(settingsRepository = settingsRepo)

        viewModel.sendIntent(
            SettingsUiIntent.UpdateSettings {
                it.copy(autoConnect = false, themeMode = ThemeMode.DARK)
            }
        )

        assertFalse(settingsRepo.getSettings().autoConnect)
        assertEquals(ThemeMode.DARK, settingsRepo.getSettings().themeMode)
        assertEquals(
            "The screen renders from the repository stream, not from the intent",
            ThemeMode.DARK,
            viewModel.uiState.value.settings.themeMode
        )
    }

    @Test
    fun setFavoriteMediaPackageWritesBothTheMediaRepositoryAndTheSettings() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val favoriteRepo = InMemoryFavoriteMediaRepository()
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            favoriteMediaRepository = favoriteRepo
        )

        viewModel.sendIntent(SettingsUiIntent.SetFavoriteMediaPackage("com.spotify.music"))

        assertEquals("com.spotify.music", favoriteRepo.favoritePackage.first())
        assertEquals("com.spotify.music", settingsRepo.getSettings().favoriteMediaPackage)
        assertEquals("com.spotify.music", viewModel.uiState.value.settings.favoriteMediaPackage)

        viewModel.sendIntent(SettingsUiIntent.SetFavoriteMediaPackage(null))

        assertNull(favoriteRepo.favoritePackage.first())
        assertNull(settingsRepo.getSettings().favoriteMediaPackage)
    }

    @Test
    fun forgetVehicleRemovesTheProfileItsSessionKeyAndTellsTheRider() = runTest {
        val vehicleRepo = InMemoryVehicleRepository().apply { saveVehicle(knownVehicle()) }
        val keyStore = InMemorySecureKeyStore().apply { saveSessionKey(mac, ByteArray(16)) }
        val viewModel = createViewModel(vehicleRepository = vehicleRepo, keyStore = keyStore)

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.ForgetVehicle(mac))

            assertEquals(
                SettingsUiEvent.ShowToast(R.string.settings_toast_vehicle_forgotten),
                awaitItem()
            )
            cancelAndIgnoreRemainingEvents()
        }

        assertTrue(vehicleRepo.getAllVehicles().isEmpty())
        assertFalse(
            "A forgotten motorcycle must not keep a usable AES session key behind",
            keyStore.hasSessionKey(mac)
        )
        assertTrue(viewModel.uiState.value.knownVehicles.isEmpty())
    }

    @Test
    fun savingAProfileWritesItToTheRepository() = runTest {
        val vehicleRepo = InMemoryVehicleRepository().apply { saveVehicle(knownVehicle()) }
        val viewModel = createViewModel(vehicleRepository = vehicleRepo)

        viewModel.sendIntent(
            SettingsUiIntent.SaveVehicleProfile(
                mac,
                VehicleProfileDraft("Rebelde", BodyStyle.GENERIC, ClusterDisplay.COLOR)
            )
        )

        assertEquals("Rebelde", vehicleRepo.getVehicle(mac)!!.displayName)
    }

    @Test
    fun savingAProfileTellsTheRider() = runTest {
        val vehicleRepo = InMemoryVehicleRepository().apply { saveVehicle(knownVehicle()) }
        val viewModel = createViewModel(vehicleRepository = vehicleRepo)

        viewModel.uiEvents.test {
            viewModel.sendIntent(
                SettingsUiIntent.SaveVehicleProfile(
                    mac,
                    VehicleProfileDraft("Rebelde", BodyStyle.GENERIC, ClusterDisplay.COLOR)
                )
            )

            assertEquals(SettingsUiEvent.ShowToast(R.string.settings_toast_vehicle_saved), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * A profile edit racing a `ForgetVehicle` must not bring the motorcycle back: `updateProfile`
     * only writes with the identity record still there, which is why this stays silent instead of
     * toasting a save that never happened.
     */
    @Test
    fun savingAForgottenVehicleDoesNotResurrectIt() = runTest {
        val vehicleRepo = InMemoryVehicleRepository()
        val viewModel = createViewModel(vehicleRepository = vehicleRepo)
        val forgottenMac = "02:00:00:00:00:99"

        viewModel.uiEvents.test {
            viewModel.sendIntent(
                SettingsUiIntent.SaveVehicleProfile(
                    forgottenMac,
                    VehicleProfileDraft("Rebelde", BodyStyle.GENERIC, ClusterDisplay.COLOR)
                )
            )
            expectNoEvents()
        }

        assertNull(vehicleRepo.getVehicle(forgottenMac))
        assertNull(vehicleRepo.getProfile(forgottenMac))
    }

    @Test
    fun resetSessionKeysClearsTheKeyStore() = runTest {
        val keyStore = InMemorySecureKeyStore().apply {
            saveSessionKey(mac, ByteArray(16))
            saveSessionKey("11:22:33:44:55:66", ByteArray(16))
        }
        val viewModel = createViewModel(keyStore = keyStore)

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.ResetSessionKeys)
            assertEquals(
                SettingsUiEvent.ShowToast(R.string.settings_toast_session_keys_reset),
                awaitItem()
            )
            cancelAndIgnoreRemainingEvents()
        }

        assertFalse(keyStore.hasSessionKey(mac))
        assertFalse(keyStore.hasSessionKey("11:22:33:44:55:66"))
    }

    @Test
    fun resetSettingsToDefaultsRestoresTheFactoryValues() = runTest {
        val settingsRepo = FakeSettingsRepository(
            AppSettings(verboseLogging = true, themeMode = ThemeMode.DARK)
        )
        val viewModel = createViewModel(settingsRepository = settingsRepo)

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.ResetSettingsToDefaults)
            assertEquals(
                SettingsUiEvent.ShowToast(R.string.settings_toast_settings_reset),
                awaitItem()
            )
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(AppSettings(), settingsRepo.getSettings())
        assertEquals(AppSettings(), viewModel.uiState.value.settings)
    }

    @Test
    fun navigateBackIntentEmitsNavigateBack() = runTest {
        val viewModel = createViewModel()

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.NavigateBack)
            assertTrue(awaitItem() is SettingsUiEvent.NavigateBack)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // region Session log

    @Test
    fun theJournalSectionIsVisibleAndEnabledByDefaultInRelease() = runTest {
        val viewModel = createViewModel(isDebuggable = false)
        runCurrent()

        assertEquals(
            JournalSettingsUi(0L, 50, overLimit = false, enabled = true),
            viewModel.uiState.value.journal
        )
        assertFalse(viewModel.uiState.value.verboseLogging)
    }

    @Test
    fun togglingSessionJournalStoresIt() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val viewModel = createViewModel(settingsRepository = settingsRepo, isDebuggable = false)
        runCurrent()

        viewModel.sendIntent(SettingsUiIntent.SetSessionJournalEnabled(false))
        runCurrent()

        assertFalse(settingsRepo.getSettings().sessionJournalEnabled)
        assertEquals(false, viewModel.uiState.value.journal?.enabled)
    }

    @Test
    fun theJournalSectionShowsUsageAgainstTheLimit() = runTest {
        val usage = MutableStateFlow(JournalUsage(13_002_342, 50L shl 20))
        val viewModel = createViewModel(isDebuggable = true, usage = usage)
        runCurrent()

        assertEquals(
            JournalSettingsUi(13_002_342, 50, overLimit = false, enabled = true),
            viewModel.uiState.value.journal
        )
    }

    @Test
    fun theJournalSectionJudgesOverLimitAgainstTheStoredSettingNotTheJournalsUnboundedLimit() = runTest {
        val settingsRepo = FakeSettingsRepository(AppSettings(sessionLogLimitMb = 50))
        val usage = MutableStateFlow(JournalUsage(60L shl 20, Long.MAX_VALUE))
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            isDebuggable = true,
            usage = usage
        )
        runCurrent()

        assertEquals(
            JournalSettingsUi(60L shl 20, 50, overLimit = true, enabled = true),
            viewModel.uiState.value.journal
        )
    }

    @Test
    fun theJournalSectionNormalizesAnOutOfRangeStoredLimit() = runTest {
        val settingsRepo = FakeSettingsRepository(AppSettings(sessionLogLimitMb = 37))
        val usage = MutableStateFlow(JournalUsage(0, 50L shl 20))
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            isDebuggable = true,
            usage = usage
        )
        runCurrent()

        assertEquals(50, viewModel.uiState.value.journal?.limitMb)
    }

    @Test
    fun choosingALimitStoresIt() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val viewModel = createViewModel(settingsRepository = settingsRepo, isDebuggable = true)

        viewModel.sendIntent(SettingsUiIntent.SetSessionLogLimit(100))
        runCurrent()

        assertEquals(100, settingsRepo.getSettings().sessionLogLimitMb)
    }

    @Test
    fun openSessionsNavigates() = runTest {
        val viewModel = createViewModel(isDebuggable = true)

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.OpenSessions)
            runCurrent()
            assertEquals(SettingsUiEvent.NavigateToSessions, awaitItem())
        }
    }

    // endregion

    /**
     * The settings and vehicle streams run under `whileSubscribed()`, so they only start once
     * something observes `uiState`.
     */
    // region Permissions row

    @Test
    fun `should count the granted permissions against the ones that can be granted`() = runTest {
        val viewModel = createViewModel(permissionStatusReader = readerWithThreeOfThirteenGranted())

        assertEquals(PermissionSummary(granted = 3, total = 13), viewModel.uiState.value.permissions)
    }

    /** An `UNSUPPORTED` row leaves **both** numbers, not just the numerator. */
    @Test
    fun `should leave the unsupported ones out of both numbers`() = runTest {
        val entries = PermissionCatalog.entriesFor(sdkInt = 36)
        val allUnsupported = FakePermissionStatusReader(fallback = PermissionStatus.UNSUPPORTED)
        val viewModel = createViewModel(permissionStatusReader = allUnsupported)

        assertEquals(14, entries.size)
        assertEquals(PermissionSummary(granted = 0, total = 0), viewModel.uiState.value.permissions)
    }

    @Test
    fun `should recount when the rider comes back from the permissions screen`() = runTest {
        val reader = FakePermissionStatusReader(fallback = PermissionStatus.DENIED)
        val viewModel = createViewModel(permissionStatusReader = reader)
        assertEquals(
            PermissionSummary(granted = 0, total = 14),
            viewModel.uiState.value.permissions
        )

        reader.fallback = PermissionStatus.GRANTED
        viewModel.sendIntent(SettingsUiIntent.RefreshPermissions)

        assertEquals(
            PermissionSummary(granted = 14, total = 14),
            viewModel.uiState.value.permissions
        )
    }

    @Test
    fun `should ask to open the permissions screen`() = runTest {
        val viewModel = createViewModel()

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.OpenPermissions)

            assertEquals(SettingsUiEvent.NavigateToPermissions, awaitItem())
        }
    }

    @Test
    fun `should ask to open the ride log settings`() = runTest {
        val viewModel = createViewModel()

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.OpenRideLog)

            assertEquals(SettingsUiEvent.NavigateToRideLog, awaitItem())
        }
    }

    @Test
    fun `should ask to open the cluster menu screen`() = runTest {
        val viewModel = createViewModel()

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.OpenRootMenu)

            assertEquals(SettingsUiEvent.NavigateToRootMenu, awaitItem())
        }
    }

    /** Three granted, one impossible, nine still to go: 3 of 12 out of a thirteen-row catalogue. */
    private fun readerWithThreeOfThirteenGranted() = FakePermissionStatusReader(
        statuses = mapOf(
            PermissionId.BLUETOOTH to PermissionStatus.GRANTED,
            PermissionId.BLUETOOTH_ENABLED to PermissionStatus.GRANTED,
            PermissionId.NOTIFICATION_ACCESS to PermissionStatus.GRANTED,
            PermissionId.ANSWER_CALLS to PermissionStatus.UNSUPPORTED
        ),
        fallback = PermissionStatus.DENIED
    )

    // endregion

    @Test
    fun coldStartCountdownDecrementsAndTriggersPlay() = runTest {
        val fakeAdapter = MockMediaControllerAdapter()
        val viewModel = createViewModel(mediaControllerAdapter = fakeAdapter)

        viewModel.sendIntent(SettingsUiIntent.StartColdStartCountdown)
        testScheduler.runCurrent()
        assertEquals(5, viewModel.uiState.value.coldStartCountdown)
        assertEquals("Adapter must be attached during cold start countdown", 1, fakeAdapter.startCount)

        testScheduler.advanceTimeBy(1.seconds)
        testScheduler.runCurrent()
        assertEquals(4, viewModel.uiState.value.coldStartCountdown)

        testScheduler.advanceTimeBy(4.seconds)
        testScheduler.runCurrent()
        assertEquals(null, viewModel.uiState.value.coldStartCountdown)
        assertEquals(1, fakeAdapter.playCount)
    }

    /**
     * The adapter is a singleton the live session already attached to its own scope. Attaching it
     * again to this screen's scope took it from the session, and leaving Settings cancelled the
     * collectors the cluster's music page reads.
     */
    @Test
    fun coldStartCountdownLeavesTheAdapterToALiveSession() = runTest {
        val fakeAdapter = MockMediaControllerAdapter()
        val sessions = MutableStateFlow<SabSessionState>(
            SabSessionState.Connected(
                vehicle = KnownVehicle(
                    macAddress = "AA:BB:CC:DD:EE:FF",
                    displayName = "Honda Forza 750",
                    vehicleInfo = VehicleInformation(
                        vehicleType = 0x01,
                        displayCapability = byteArrayOf(0x01, 0x02),
                        switchType = SwitchType.TYPE_B,
                        categoryId = 0x01,
                        seriesCode = "RH10",
                        destinationId = DestinationId.EU
                    )
                ),
                session = SecuritySession(macAddress = "AA:BB:CC:DD:EE:FF", aesKey = ByteArray(16))
            )
        )
        val viewModel = createViewModel(
            mediaControllerAdapter = fakeAdapter,
            sabSessions = object : SabSessions { override val state = sessions }
        )

        viewModel.sendIntent(SettingsUiIntent.StartColdStartCountdown)
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(5.seconds)
        testScheduler.runCurrent()

        assertEquals("the live session owns the adapter", 0, fakeAdapter.startCount)
        assertEquals(1, fakeAdapter.playCount)
    }

    @Test
    fun openingThePickerConnectsAndListsTheRoot() = runTest {
        val browser = FakeMediaLibraryBrowser().apply {
            rootId = "ROOT_AUTO"
            children["ROOT_AUTO"] = listOf(
                MediaLibraryNode("MY_COLLECTION", "Colección", null, isPlayable = false, isBrowsable = true)
            )
        }
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
            ),
            libraryBrowser = browser
        )

        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        assertEquals("com.aspiro.tidal", browser.lastConnectedPackage)
        val picker = viewModel.uiState.value.libraryPicker
        assertNotNull(picker)
        assertEquals(listOf("MY_COLLECTION"), picker!!.nodes.map { it.mediaId })
        assertEquals(listOf("ROOT_AUTO"), picker.stack.map { it.mediaId })
    }

    @Test
    fun browsingAContainerPushesItOntoTheStack() = runTest {
        val browser = FakeMediaLibraryBrowser().apply {
            rootId = "ROOT_AUTO"
            children["ROOT_AUTO"] = listOf(
                MediaLibraryNode("MY_COLLECTION", "Colección", null, isPlayable = false, isBrowsable = true)
            )
            children["MY_COLLECTION"] = listOf(
                MediaLibraryNode("MY_COLLECTION_TRACKS", "Canciones", null, isPlayable = true, isBrowsable = false)
            )
        }
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
            ),
            libraryBrowser = browser
        )
        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        viewModel.sendIntent(SettingsUiIntent.BrowseColdStartNode("MY_COLLECTION", "Colección"))
        testScheduler.runCurrent()

        val picker = viewModel.uiState.value.libraryPicker!!
        assertEquals(listOf("MY_COLLECTION_TRACKS"), picker.nodes.map { it.mediaId })
        assertEquals(listOf("ROOT_AUTO", "MY_COLLECTION"), picker.stack.map { it.mediaId })
    }

    @Test
    fun backFromANestedContainerListsTheParentAgainAndKeepsThePickerOpen() = runTest {
        val browser = FakeMediaLibraryBrowser().apply {
            rootId = "ROOT_AUTO"
            children["ROOT_AUTO"] = listOf(
                MediaLibraryNode("MY_COLLECTION", "Colección", null, isPlayable = false, isBrowsable = true)
            )
            children["MY_COLLECTION"] = listOf(
                MediaLibraryNode("MY_COLLECTION_TRACKS", "Canciones", null, isPlayable = true, isBrowsable = false)
            )
        }
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
            ),
            libraryBrowser = browser
        )
        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()
        viewModel.sendIntent(SettingsUiIntent.BrowseColdStartNode("MY_COLLECTION", "Colección"))
        testScheduler.runCurrent()

        viewModel.sendIntent(SettingsUiIntent.ColdStartPickerBack)
        testScheduler.runCurrent()

        val picker = viewModel.uiState.value.libraryPicker!!
        assertEquals(listOf("MY_COLLECTION"), picker.nodes.map { it.mediaId })
        assertEquals(listOf("ROOT_AUTO"), picker.stack.map { it.mediaId })
        assertFalse(picker.isLoading)
        assertEquals(0, browser.disconnectCount)
    }

    @Test
    fun backAtTheRootDisconnectsAndClosesThePicker() = runTest {
        val browser = FakeMediaLibraryBrowser().apply { rootId = "ROOT_AUTO" }
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
            ),
            libraryBrowser = browser
        )
        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        viewModel.sendIntent(SettingsUiIntent.ColdStartPickerBack)
        testScheduler.runCurrent()

        assertNull(viewModel.uiState.value.libraryPicker)
        assertEquals(1, browser.disconnectCount)
    }

    @Test
    fun pinningWritesTheIdLabelAndPackage() = runTest {
        val settingsRepo = FakeSettingsRepository(
            AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
        )
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            libraryBrowser = FakeMediaLibraryBrowser().apply { rootId = "ROOT_AUTO" }
        )
        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        viewModel.sendIntent(SettingsUiIntent.PinColdStartMedia("MY_COLLECTION_TRACKS", "Canciones"))
        testScheduler.runCurrent()

        assertEquals("MY_COLLECTION_TRACKS", settingsRepo.getSettings().coldStartMediaId)
        assertEquals("Canciones", settingsRepo.getSettings().coldStartMediaLabel)
        assertEquals("com.aspiro.tidal", settingsRepo.getSettings().coldStartMediaPackage)
        assertNull("Pinning closes the picker", viewModel.uiState.value.libraryPicker)
    }

    @Test
    fun aFailedConnectionClosesThePickerAndWritesNothing() = runTest {
        val settingsRepo = FakeSettingsRepository(
            AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
        )
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            libraryBrowser = FakeMediaLibraryBrowser().apply { rootId = null }
        )

        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        assertNull(viewModel.uiState.value.libraryPicker)
        assertNull(settingsRepo.getSettings().coldStartMediaId)
    }

    @Test
    fun aRejectedConnectionMarksThePlayerAsUnbrowsable() = runTest {
        // Spotify answers the bind and then refuses the root ("No root for client com.opensab"),
        // which reaches us as a null from connect. The row has to stop inviting the tap.
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.spotify.music")
            ),
            libraryBrowser = FakeMediaLibraryBrowser().apply { rootId = null }
        )

        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        assertEquals("com.spotify.music", viewModel.uiState.value.libraryUnavailableFor)
    }

    @Test
    fun choosingAnotherPlayerClearsTheUnbrowsableMark() = runTest {
        // The mark belongs to a package, not to the app, so switching favourites must not carry
        // Spotify's refusal over to a player that has never been asked.
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.spotify.music")
            ),
            libraryBrowser = FakeMediaLibraryBrowser().apply { rootId = null }
        )
        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()
        assertEquals("com.spotify.music", viewModel.uiState.value.libraryUnavailableFor)

        viewModel.sendIntent(SettingsUiIntent.SetFavoriteMediaPackage("com.aspiro.tidal"))
        testScheduler.runCurrent()

        assertNull(viewModel.uiState.value.libraryUnavailableFor)
    }

    @Test
    fun aPlayerThatAnswersLeavesNoUnbrowsableMark() = runTest {
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
            ),
            libraryBrowser = FakeMediaLibraryBrowser().apply { rootId = "ROOT_AUTO" }
        )

        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        assertNull(viewModel.uiState.value.libraryUnavailableFor)
    }

    private fun TestScope.createViewModel(
        settingsRepository: SettingsRepository = FakeSettingsRepository(),
        vehicleRepository: InMemoryVehicleRepository = InMemoryVehicleRepository(),
        favoriteMediaRepository: InMemoryFavoriteMediaRepository = InMemoryFavoriteMediaRepository(),
        keyStore: InMemorySecureKeyStore = InMemorySecureKeyStore(),
        permissionEntries: List<PermissionEntry> = PermissionCatalog.entriesFor(sdkInt = 36),
        permissionStatusReader: PermissionStatusReader = FakePermissionStatusReader(),
        isDebuggable: Boolean = false,
        usage: MutableStateFlow<JournalUsage> = MutableStateFlow(JournalUsage(0, 0)),
        mediaControllerAdapter: MediaControllerAdapter = MockMediaControllerAdapter(),
        libraryBrowser: MediaLibraryBrowser = FakeMediaLibraryBrowser(),
        sabSessions: SabSessions = object : SabSessions {
            override val state = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
        },
        localModelStore: com.opensab.app.source.ai.LocalModelStore = com.opensab.app.source.ai.LocalModelStore(
            java.nio.file.Files.createTempDirectory("opensab-ai-test").toFile(),
            minValidBytes = 16L,
        ),
        localAiEngine: com.opensab.domain.ai.LocalAiEngine = com.opensab.domain.ai.NoOpLocalAiEngine,
        deviceAiHardwareReader: com.opensab.app.source.ai.DeviceAiHardwareReader = com.opensab.app.source.ai.DeviceAiHardwareReader {
            com.opensab.domain.ai.DeviceAiHardware(8_000_000_000L, 20_000_000_000L, isArm64 = true)
        },
        localModelDownloader: com.opensab.app.source.ai.LocalModelDownloader = com.opensab.app.source.ai.LocalModelDownloader(
            localModelStore,
            com.opensab.app.source.ai.LocalModelDownloader.defaultClient(),
        ),
        modelCatalogRepository: com.opensab.domain.ai.ModelCatalogRepository = object : com.opensab.domain.ai.ModelCatalogRepository {
            override suspend fun resolveLatest() = com.opensab.domain.ai.AiModelCatalog.ASSIST_MODEL
        },
        crashAlertController: com.opensab.cluster.safety.CrashAlertController = com.opensab.cluster.safety.CrashAlertController(
            smsSender = object : com.opensab.domain.message.SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = com.opensab.domain.audio.NoCuePlayer,
            clockMillis = { 0L },
            currentSettings = { com.opensab.domain.safety.CrashAlertSettings() },
        ),
        garageWebhookClient: com.opensab.domain.garage.GarageWebhookClient = com.opensab.domain.garage.GarageWebhookClient { _, _ ->
            com.opensab.domain.garage.GarageTriggerResult.Success(200)
        },
        garageSecretStore: com.opensab.domain.garage.GarageSecretStore = com.opensab.domain.garage.InMemoryGarageSecretStore(),
        garagePromptController: com.opensab.cluster.garage.GaragePromptController = com.opensab.cluster.garage.GaragePromptController(
            webhookClient = garageWebhookClient,
            secretStore = garageSecretStore,
            cuePlayer = com.opensab.domain.audio.NoCuePlayer,
        ),
        appUpdateController: com.opensab.app.source.update.AppUpdateController = com.opensab.app.source.update.AppUpdateController(
            repository = object : com.opensab.domain.update.AppUpdateRepository {
                override suspend fun checkForUpdate() = Result.success(null)
            },
            downloader = object : com.opensab.domain.update.AppUpdateDownloader {
                override suspend fun download(
                    release: com.opensab.domain.update.AppReleaseInfo,
                    onProgress: (Long, Long) -> Unit,
                    onVerifying: () -> Unit,
                ) = Result.failure<File>(UnsupportedOperationException())
            },
            settingsRepository = settingsRepository,
            installedVersion = com.opensab.domain.update.AppVersion(1, 0, 2),
            scope = backgroundScope,
            store = com.opensab.domain.update.FakeAppUpdateStore(),
        ),
    ): SettingsViewModel {
        val reader = FakeJournalReader(usage)
        backgroundScope.launch(mainDispatcherRule.testDispatcher) {
            usage.collect { reader.notifyListener(it) }
        }
        return mainDispatcherRule.register(
            SettingsViewModel(
                settingsRepository = settingsRepository,
                vehicleRepository = vehicleRepository,
                favoriteMediaRepository = favoriteMediaRepository,
                keyStore = keyStore,
                mediaAppScanner = FakeMediaAppScanner(mediaApps),
                permissionEntries = permissionEntries,
                permissionStatusReader = permissionStatusReader,
                journalUsage = JournalUsageSource(reader),
                isDebuggable = isDebuggable,
                mediaControllerAdapter = mediaControllerAdapter,
                libraryBrowser = libraryBrowser,
                sabSessions = sabSessions,
                localModelStore = localModelStore,
                localAiEngine = localAiEngine,
                deviceAiHardwareReader = deviceAiHardwareReader,
                localModelDownloader = localModelDownloader,
                modelCatalogRepository = modelCatalogRepository,
                crashAlertController = crashAlertController,
                garageWebhookClient = garageWebhookClient,
                garageSecretStore = garageSecretStore,
                garagePromptController = garagePromptController,
                appUpdateController = appUpdateController,
            )
        ).also { viewModel ->
            backgroundScope.launch(mainDispatcherRule.testDispatcher) { viewModel.uiState.collect {} }
        }
    }

    /** Its listener fires from the test's [MutableStateFlow], as the real journal fires its own. */
    private class FakeJournalReader(private val source: MutableStateFlow<JournalUsage>) : JournalReader {
        override val usage: JournalUsage get() = source.value
        private var listener: ((JournalUsage) -> Unit)? = null

        override fun setUsageListener(listener: ((JournalUsage) -> Unit)?) {
            this.listener = listener
        }

        fun notifyListener(next: JournalUsage) {
            listener?.invoke(next)
        }

        override fun listSessions(callback: (List<SessionListing>) -> Unit) = callback(emptyList())

        override fun export(request: ExportRequest, callback: (Result<File>) -> Unit) =
            callback(Result.failure(UnsupportedOperationException()))
    }

    private fun knownVehicle() = KnownVehicle(
        macAddress = mac,
        displayName = "Honda Forza 750",
        vehicleInfo = VehicleInformation(
            vehicleType = 0x01,
            displayCapability = byteArrayOf(0x01, 0x02),
            switchType = SwitchType.TYPE_B,
            categoryId = 0x01,
            seriesCode = "RH10",
            destinationId = DestinationId.EU
        )
    )

    @Test
    fun updateMuteActionEmitsNewState() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val viewModel = createViewModel(settingsRepository = settingsRepo)
        viewModel.sendIntent(SettingsUiIntent.UpdateSettings { it.copy(muteAction = MuteAction.MUTE_ALL) })
        assertEquals(MuteAction.MUTE_ALL, viewModel.uiState.value.settings.muteAction)
    }

    @Test
    fun deleteAiModelUnloadsEngineDeletesFileAndDisablesAiSetting() = runTest {
        val root = java.nio.file.Files.createTempDirectory("opensab-ai-del").toFile()
        val store = com.opensab.app.source.ai.LocalModelStore(
            directory = root,
            minValidBytes = 16L,
            ioDispatcher = mainDispatcherRule.testDispatcher,
        )
        val zipPayload = ByteArray(32) { 1 }.apply {
            this[0] = 0x50
            this[1] = 0x4B
            this[2] = 0x03
            this[3] = 0x04
        }
        store.importFrom("gemma.task") { java.io.ByteArrayInputStream(zipPayload) }
        val engine = com.opensab.domain.ai.FakeLocalAiEngine(
            initialState = com.opensab.domain.ai.AiModelState.Installed("gemma.task", 32L)
        )
        val settingsRepo = FakeSettingsRepository(
            AppSettings(ai = com.opensab.domain.ai.AiSettings(enabled = true))
        )
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            localModelStore = store,
            localAiEngine = engine,
        )
        runCurrent()
        assertTrue(viewModel.uiState.value.aiModelState is com.opensab.domain.ai.AiModelState.Installed)

        viewModel.sendIntent(SettingsUiIntent.DeleteAiModel)
        runCurrent()

        assertEquals(1, engine.unloadRequests)
        assertFalse(settingsRepo.getSettings().ai.enabled)
        assertEquals(com.opensab.domain.ai.AiModelState.NotInstalled, store.state.value)
        root.deleteRecursively()
    }

    @Test
    fun simulateAndCancelCrashAlertUpdatesUiStateWithoutSendingSms() = runTest {
        var smsSent = 0
        val controller = com.opensab.cluster.safety.CrashAlertController(
            smsSender = object : com.opensab.domain.message.SmsSender {
                override suspend fun send(recipientNumber: String, text: String): Boolean {
                    smsSent++
                    return true
                }
            },
            cuePlayer = com.opensab.domain.audio.NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { com.opensab.domain.safety.CrashAlertSettings(countdownSeconds = 15) },
        )
        val viewModel = createViewModel(crashAlertController = controller)

        viewModel.sendIntent(SettingsUiIntent.SimulateCrashAlert)
        runCurrent()
        assertEquals(
            com.opensab.cluster.safety.CrashAlertState.Countdown(15, isSimulation = true),
            viewModel.uiState.value.crashAlertState,
        )

        viewModel.sendIntent(SettingsUiIntent.CancelCrashAlert)
        runCurrent()
        assertEquals(
            com.opensab.cluster.safety.CrashAlertState.Idle,
            viewModel.uiState.value.crashAlertState,
        )
        assertEquals(0, smsSent)
    }

    @Test
    fun saveTestAndDeleteGarageActionPersistsSettingsAndEncryptedToken() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore()
        var testedToken: String? = null
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            garageWebhookClient = { _, token ->
                testedToken = token
                com.opensab.domain.garage.GarageTriggerResult.Success(200)
            },
            garageSecretStore = secretStore,
        )
        val action = com.opensab.domain.garage.GarageAction(
            id = "home-1",
            name = "Casa",
            url = "https://ha.local/api/webhook/garage",
        )

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(action, "secret-xyz"))
            runCurrent()
            assertEquals(SettingsUiEvent.ShowToast(R.string.settings_garage_saved_toast), awaitItem())
            assertEquals(listOf(action), settingsRepo.getSettings().garage.actions)
            assertEquals("secret-xyz", secretStore.getToken("home-1", action.url))

            viewModel.sendIntent(SettingsUiIntent.TestGarageAction(action))
            runCurrent()
            assertEquals(SettingsUiEvent.ShowToast(R.string.settings_garage_test_success), awaitItem())
            assertEquals("secret-xyz", testedToken)

            viewModel.sendIntent(SettingsUiIntent.DeleteGarageAction("home-1"))
            runCurrent()
            assertEquals(SettingsUiEvent.ShowToast(R.string.settings_garage_deleted_toast), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(settingsRepo.getSettings().garage.actions.isEmpty())
        assertNull(secretStore.getToken("home-1", action.url))
    }

    @Test
    fun editingGarageActionUpdatesInPlaceAndResetToDefaultsPurgesGarageTokens() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore()
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            garageSecretStore = secretStore,
        )
        val first = com.opensab.domain.garage.GarageAction(id = "g1", name = "Gate", url = "https://ha.local/1")
        val second = com.opensab.domain.garage.GarageAction(id = "g2", name = "Door", url = "https://ha.local/2")

        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(first, "tok-1"))
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(second, "tok-2"))
        runCurrent()

        val editedFirst = first.copy(name = "Main Gate")
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(editedFirst, null))
        runCurrent()

        assertEquals(
            "Editing an existing action must preserve list order",
            listOf("g1", "g2"),
            settingsRepo.getSettings().garage.actions.map { it.id },
        )
        assertEquals("Main Gate", settingsRepo.getSettings().garage.actions.first().name)
        assertEquals("tok-1", secretStore.getToken("g1", editedFirst.url))

        viewModel.sendIntent(SettingsUiIntent.ResetSettingsToDefaults)
        runCurrent()
        assertTrue(settingsRepo.getSettings().garage.actions.isEmpty())
        assertNull("Resetting settings must purge stored garage tokens", secretStore.getToken("g1", first.url))
        assertNull("Resetting settings must purge stored garage tokens", secretStore.getToken("g2", second.url))
    }

    @Test
    fun concurrentGarageTestCancelsPreviousAndClearsTestingStateCleanly() = runTest {
        val gate1 = kotlinx.coroutines.CompletableDeferred<com.opensab.domain.garage.GarageTriggerResult>()
        val gate2 = kotlinx.coroutines.CompletableDeferred<com.opensab.domain.garage.GarageTriggerResult>()
        val a1 = com.opensab.domain.garage.GarageAction(id = "g1", name = "Gate 1", url = "https://ha.local/1")
        val a2 = com.opensab.domain.garage.GarageAction(id = "g2", name = "Gate 2", url = "https://ha.local/2")
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(garage = com.opensab.domain.garage.GarageSettings(actions = listOf(a1, a2)))
            ),
            garageWebhookClient = { action, _ ->
                if (action.id == "g1") gate1.await() else gate2.await()
            },
        )

        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(a1))
        runCurrent()
        assertEquals("g1", viewModel.uiState.value.garageTestingActionId)

        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(a2))
        runCurrent()
        assertEquals("g2", viewModel.uiState.value.garageTestingActionId)

        // Completing the cancelled first gate must not prematurely clear testing state for g2.
        gate1.complete(com.opensab.domain.garage.GarageTriggerResult.Success(200))
        runCurrent()
        assertEquals("g2", viewModel.uiState.value.garageTestingActionId)

        gate2.complete(com.opensab.domain.garage.GarageTriggerResult.Success(200))
        runCurrent()
        assertNull(viewModel.uiState.value.garageTestingActionId)
    }

    @Test
    fun overlappingGarageTestForSameActionIdDoesNotClearActiveTestingState() = runTest {
        val firstStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val firstUnwindGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val secondGate = kotlinx.coroutines.CompletableDeferred<com.opensab.domain.garage.GarageTriggerResult>()
        var invocation = 0
        val sameAction = com.opensab.domain.garage.GarageAction(id = "g1", name = "Gate 1", url = "https://ha.local/1")
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(garage = com.opensab.domain.garage.GarageSettings(actions = listOf(sameAction)))
            ),
            garageWebhookClient = { _, _ ->
                if (++invocation == 1) {
                    firstStarted.complete(Unit)
                    try {
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        // Simulate cancellation unwinding on another thread after the second run starts.
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                            firstUnwindGate.await()
                        }
                    }
                } else {
                    secondGate.await()
                }
            },
        )

        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(sameAction))
        runCurrent()
        firstStarted.await()
        assertEquals("g1", viewModel.uiState.value.garageTestingActionId)

        // Second click on the exact same action ID cancels the first run and starts a new one.
        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(sameAction))
        runCurrent()
        assertEquals("g1", viewModel.uiState.value.garageTestingActionId)

        // Now let the cancelled first run finish unwinding its finally block: it must NOT clear run 2's state.
        firstUnwindGate.complete(Unit)
        runCurrent()
        assertEquals(
            "Cancelled first run for the same action ID must not clear the second run's testing state",
            "g1",
            viewModel.uiState.value.garageTestingActionId,
        )

        secondGate.complete(com.opensab.domain.garage.GarageTriggerResult.Success(200))
        runCurrent()
        assertNull(viewModel.uiState.value.garageTestingActionId)
    }

    @Test
    fun saveGarageActionToStringRedactsBearerToken() {
        val action = com.opensab.domain.garage.GarageAction(
            id = "g1",
            name = "Home",
            url = "https://ha.local/webhook",
        )
        val withSecret = SettingsUiIntent.SaveGarageAction(action, "super-secret").toString()
        val withoutSecret = SettingsUiIntent.SaveGarageAction(action, null).toString()

        assertFalse("toString must never leak bearerToken: $withSecret", withSecret.contains("super-secret"))
        assertTrue("Expected <redacted> marker in $withSecret", withSecret.contains("<redacted>"))
        assertTrue("Expected null marker in $withoutSecret", withoutSecret.contains("bearerToken=null"))
    }

    @Test
    fun editingGarageActionWithDifferentOriginWithoutNewTokenRemovesStoredToken() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore()
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            garageSecretStore = secretStore,
        )
        val original = com.opensab.domain.garage.GarageAction(
            id = "g1",
            name = "Home",
            url = "https://ha.local:443/api/webhook/open",
        )
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(original, "tok-original"))
        runCurrent()
        assertEquals("tok-original", secretStore.getToken("g1", original.url))

        // Same normalized origin (default port omitted, uppercase host, different path) keeps token.
        val sameOriginEdit = original.copy(url = "HTTPS://HA.LOCAL/api/webhook/close")
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(sameOriginEdit, null))
        runCurrent()
        assertEquals("tok-original", secretStore.getToken("g1", sameOriginEdit.url))

        // Different host without a new token MUST remove the stored token.
        val differentHostEdit = sameOriginEdit.copy(url = "https://attacker.example/api/webhook/close")
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(differentHostEdit, null))
        runCurrent()
        assertNull("Token must be purged for old origin", secretStore.getToken("g1", sameOriginEdit.url))
        assertNull("Token must be absent for new origin", secretStore.getToken("g1", differentHostEdit.url))

        // Saving a new token for the new origin stores it, then changing port purges it again.
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(differentHostEdit, "tok-new"))
        runCurrent()
        assertEquals("tok-new", secretStore.getToken("g1", differentHostEdit.url))

        val differentPortEdit = differentHostEdit.copy(url = "https://attacker.example:8443/api/webhook/close")
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(differentPortEdit, "   "))
        runCurrent()
        assertNull("Token must be purged for previous origin", secretStore.getToken("g1", differentHostEdit.url))
        assertNull("Token must be absent for new port origin", secretStore.getToken("g1", differentPortEdit.url))
    }

    @Test
    fun savingDeletingAndResettingGarageActionsDismissesPendingPromptAndCancelsActiveTest() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore()
        var gate = kotlinx.coroutines.CompletableDeferred<com.opensab.domain.garage.GarageTriggerResult>()
        val promptController = com.opensab.cluster.garage.GaragePromptController(
            webhookClient = { _, _ -> com.opensab.domain.garage.GarageTriggerResult.Success(200) },
            secretStore = secretStore,
            cuePlayer = com.opensab.domain.audio.NoCuePlayer,
        )
        promptController.attach(backgroundScope)
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            garageWebhookClient = { _, _ -> gate.await() },
            garageSecretStore = secretStore,
            garagePromptController = promptController,
        )
        val action = com.opensab.domain.garage.GarageAction(id = "g1", name = "Gate", url = "https://ha.local/1")
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(action, "tok-1"))
        runCurrent()

        // 1. Edit cancels active test and dismisses pending prompt.
        promptController.present(action)
        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(action))
        runCurrent()
        assertEquals("g1", viewModel.uiState.value.garageTestingActionId)
        assertNotNull(promptController.activePrompt.value)

        val edited = action.copy(name = "Edited")
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(edited, null))
        runCurrent()
        assertNull(viewModel.uiState.value.garageTestingActionId)
        assertNull(promptController.activePrompt.value)

        // 2. Delete cancels active test and dismisses pending prompt.
        gate = kotlinx.coroutines.CompletableDeferred()
        promptController.present(edited)
        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(edited))
        runCurrent()
        assertEquals("g1", viewModel.uiState.value.garageTestingActionId)
        assertNotNull(promptController.activePrompt.value)

        viewModel.sendIntent(SettingsUiIntent.DeleteGarageAction("g1"))
        runCurrent()
        assertNull(viewModel.uiState.value.garageTestingActionId)
        assertNull(promptController.activePrompt.value)

        // 3. Reset cancels active test and dismisses pending prompt.
        gate = kotlinx.coroutines.CompletableDeferred()
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(action, "tok-1"))
        runCurrent()
        promptController.present(action)
        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(action))
        runCurrent()
        assertEquals("g1", viewModel.uiState.value.garageTestingActionId)
        assertNotNull(promptController.activePrompt.value)

        viewModel.sendIntent(SettingsUiIntent.ResetSettingsToDefaults)
        runCurrent()
        assertNull(viewModel.uiState.value.garageTestingActionId)
        assertNull(promptController.activePrompt.value)
    }

    @Test
    fun cancelSimulatedCrashAlertDoesNotCancelRealCrashAlert() = runTest {
        val controller = com.opensab.cluster.safety.CrashAlertController(
            smsSender = object : com.opensab.domain.message.SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = com.opensab.domain.audio.NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { com.opensab.domain.safety.CrashAlertSettings(countdownSeconds = 15) },
        )
        controller.attach(backgroundScope)
        val viewModel = createViewModel(crashAlertController = controller)

        controller.startCountdown(isSimulation = false)
        runCurrent()
        assertEquals(
            com.opensab.cluster.safety.CrashAlertState.Countdown(15, isSimulation = false),
            viewModel.uiState.value.crashAlertState,
        )

        viewModel.sendIntent(SettingsUiIntent.CancelSimulatedCrashAlert)
        runCurrent()
        assertEquals(
            com.opensab.cluster.safety.CrashAlertState.Countdown(15, isSimulation = false),
            viewModel.uiState.value.crashAlertState,
        )

        viewModel.sendIntent(SettingsUiIntent.CancelCrashAlert)
        runCurrent()
        assertEquals(
            com.opensab.cluster.safety.CrashAlertState.Idle,
            viewModel.uiState.value.crashAlertState,
        )
    }

    @Test
    fun suspendedOrFailedOriginChangeSaveNeverExposesNewTokenToConcurrentConfirmOnOldOrigin() = runTest {
        val delegate = FakeSettingsRepository()
        var blockNextUpdate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var failNextUpdate = false
        val controlledRepo = object : SettingsRepository {
            override val settingsFlow = delegate.settingsFlow
            override suspend fun getSettings() = delegate.getSettings()
            override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
                blockNextUpdate?.let { gate ->
                    blockNextUpdate = null
                    gate.await()
                }
                if (failNextUpdate) {
                    failNextUpdate = false
                    throw java.io.IOException("Simulated settings persistence failure")
                }
                delegate.updateSettings(transform)
            }
            override suspend fun resetToDefaults() = delegate.resetToDefaults()
        }

        val secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore()
        val webhookCalls = mutableListOf<Pair<String, String?>>()
        val promptController = com.opensab.cluster.garage.GaragePromptController(
            webhookClient = { action, token ->
                webhookCalls += action.url to token
                com.opensab.domain.garage.GarageTriggerResult.Success(200)
            },
            secretStore = secretStore,
            cuePlayer = com.opensab.domain.audio.NoCuePlayer,
            isActionStillValid = { prompted ->
                val garage = controlledRepo.getSettings().garage
                garage.enabled && garage.actions.any { it == prompted }
            },
        )
        promptController.attach(backgroundScope)

        val viewModel = createViewModel(
            settingsRepository = controlledRepo,
            garageSecretStore = secretStore,
            garagePromptController = promptController,
        )
        val originAAction = com.opensab.domain.garage.GarageAction(
            id = "g1",
            name = "Gate",
            url = "https://origin-a.local/hook",
        )
        val originBAction = originAAction.copy(url = "https://origin-b.local/hook")

        viewModel.sendIntent(SettingsUiIntent.UpdateSettings { it.copy(garage = it.garage.copy(enabled = true)) })
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(originAAction, "tok-A"))
        runCurrent()
        assertEquals("tok-A", secretStore.getToken("g1", originAAction.url))

        // Present prompt for origin A, then start saving origin B + tok-B while updateSettings suspends & fails.
        promptController.present(originAAction)
        assertNotNull(promptController.activePrompt.value)

        val saveGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        blockNextUpdate = saveGate
        failNextUpdate = true
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(originBAction, "tok-B"))
        runCurrent()

        // Pending prompt must ALREADY be dismissed before settings save completes, and tok-B must NOT be written yet.
        assertNull("Pending prompt must be dismissed before settings save completes", promptController.activePrompt.value)
        assertNull("New origin token must not be written before settings persist", secretStore.getToken("g1", originBAction.url))

        // Even if a prompt for A fires concurrently during the suspended save, it can never see tok-B.
        promptController.present(originAAction)
        promptController.confirm()
        runCurrent()
        assertTrue(
            "Concurrent confirm on origin A must never receive origin B's token",
            webhookCalls.none { (_, token) -> token == "tok-B" },
        )

        // Now fail the suspended settings save: tok-B must never be stored and origin A's token remains intact.
        saveGate.complete(Unit)
        runCurrent()
        assertNull("Failed settings save must never write origin B's token", secretStore.getToken("g1", originBAction.url))
        assertEquals("Failed settings save must leave origin A's token intact", "tok-A", secretStore.getToken("g1", originAAction.url))
        assertEquals(originAAction.url, controlledRepo.getSettings().garage.actions.single().url)

        // Succeeding save removes origin A's token and writes origin B's token.
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(originBAction, "tok-B"))
        runCurrent()
        assertNull("Successful origin change must remove old origin's token", secretStore.getToken("g1", originAAction.url))
        assertEquals("tok-B", secretStore.getToken("g1", originBAction.url))
    }

    @Test
    fun staleTestGarageActionWithOldUrlAfterUpdateDoesNotSendNewTokenToOldOrigin() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore()
        val sentRequests = mutableListOf<Pair<String, String?>>()
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            garageWebhookClient = { action, token ->
                sentRequests += action.url to token
                com.opensab.domain.garage.GarageTriggerResult.Success(200)
            },
            garageSecretStore = secretStore,
        )
        val originAAction = com.opensab.domain.garage.GarageAction(
            id = "g1",
            name = "Gate",
            url = "https://origin-a.local/hook",
        )
        val originBAction = originAAction.copy(url = "https://origin-b.local/hook")

        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(originAAction, "tok-A"))
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(originBAction, "tok-B"))
        runCurrent()

        // Stale click carrying old URL A arrives after action was updated to B.
        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(originAAction))
        runCurrent()

        assertTrue("Stale TestGarageAction with old URL must not fire webhook: $sentRequests", sentRequests.isEmpty())
        assertNull(viewModel.uiState.value.garageTestingActionId)

        // Testing with the current saved action B works and sends tok-B to B.
        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(originBAction))
        runCurrent()
        assertEquals(listOf(originBAction.url to "tok-B"), sentRequests)
    }
}
