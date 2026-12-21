package com.opensab.app.source.update

import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.update.AppReleaseInfo
import com.opensab.domain.update.AppUpdateDownloader
import com.opensab.domain.update.AppUpdateError
import com.opensab.domain.update.AppUpdateException
import com.opensab.domain.update.AppUpdateRepository
import com.opensab.domain.update.AppUpdateState
import com.opensab.domain.update.AppUpdateStore
import com.opensab.domain.update.AppVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates release checks, APK downloads, automatic check throttling, and banner dismissal.
 *
 * **Single owner** of [state], in-flight check/download jobs, the last successful check timestamp
 * (persisted through [store], so the daily throttle survives a process restart), and the dismissed
 * release tag. All mutable bookkeeping and [_state] transitions are serialized under [lock], while
 * job cancellations happen outside [lock] to avoid deadlock. Provided as a `@Singleton` by
 * `UpdateModule`.
 */
class AppUpdateController(
    private val repository: AppUpdateRepository,
    private val downloader: AppUpdateDownloader,
    private val settingsRepository: SettingsRepository,
    val installedVersion: AppVersion,
    private val scope: CoroutineScope,
    private val store: AppUpdateStore,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val checkThrottleMillis: Long = DEFAULT_CHECK_THROTTLE_MILLIS,
) {
    private val lock = Any()
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var checkRunId: Long = 0L
    private var downloadRunId: Long = 0L
    private var activeDownloadCancelled: AtomicBoolean? = null
    private var dismissedTag: String? = null

    /**
     * Performs a throttled background check (on app open, or after a ride disconnects) if automatic
     * checks are enabled and the rider is not actively riding (connecting or connected to the
     * motorcycle). Silent on network errors, which leave the throttle untouched.
     */
    fun checkOnStartupIfEligible(isRiding: Boolean) {
        checkOnStartupIfEligible(isRiding = { isRiding })
    }

    /**
     * Performs a throttled background check if automatic checks are enabled and [isRiding] stays
     * false before and after reading persisted settings. At most one successful check per
     * [checkThrottleMillis]; a clock set backwards never blocks it. Silent on network errors.
     */
    fun checkOnStartupIfEligible(isRiding: () -> Boolean) {
        if (isRiding()) return

        val jobToStart: Job = synchronized(lock) {
            if (isBusyOrReady(_state.value)) return
            if (checkJob?.isActive == true) return

            val runId = ++checkRunId
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val autoCheck = settingsRepository.getSettings().autoCheckUpdates
                    if (!autoCheck) return@launch
                    if (isRiding()) return@launch
                    val lastCheck = store.lastCheckEpochMillis()
                    val elapsed = nowMillis() - lastCheck
                    if (lastCheck > 0L && elapsed in 0 until checkThrottleMillis) return@launch
                    val stillEligible = synchronized(lock) {
                        checkRunId == runId && !isBusyOrReady(_state.value)
                    }
                    if (!stillEligible) return@launch

                    val result = repository.checkForUpdate()
                    if (result.isSuccess) store.setLastCheckEpochMillis(nowMillis())
                    synchronized(lock) {
                        if (checkRunId != runId || isBusyOrReady(_state.value)) return@synchronized
                        result.onSuccess { release ->
                            _state.value = if (release != null) {
                                AppUpdateState.Available(
                                    release = release,
                                    dismissed = release.tagName == dismissedTag,
                                )
                            } else {
                                AppUpdateState.UpToDate
                            }
                        }
                    }
                } finally {
                    synchronized(lock) {
                        if (checkRunId == runId) {
                            checkJob = null
                        }
                    }
                }
            }
            checkJob = job
            job
        }
        jobToStart.start()
    }

    /** Explicitly triggered by the rider from Settings or the update sheet; ignores the throttle. */
    fun checkNow() {
        val (previousCheck, jobToStart) = synchronized(lock) {
            val current = _state.value
            if (current is AppUpdateState.Downloading || current is AppUpdateState.Verifying) return

            val oldCheck = checkJob
            val runId = ++checkRunId
            dismissedTag = null
            _state.value = AppUpdateState.Checking
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val result = repository.checkForUpdate()
                    if (result.isSuccess) store.setLastCheckEpochMillis(nowMillis())
                    synchronized(lock) {
                        if (checkRunId != runId) return@synchronized
                        val stateNow = _state.value
                        if (stateNow is AppUpdateState.Downloading ||
                            stateNow is AppUpdateState.Verifying ||
                            stateNow is AppUpdateState.ReadyToInstall
                        ) {
                            return@synchronized
                        }
                        result.fold(
                            onSuccess = { release ->
                                _state.value = if (release != null) {
                                    AppUpdateState.Available(release = release, dismissed = false)
                                } else {
                                    AppUpdateState.UpToDate
                                }
                            },
                            onFailure = { error ->
                                _state.value = AppUpdateState.Error(reason = errorFrom(error))
                            },
                        )
                    }
                } finally {
                    synchronized(lock) {
                        if (checkRunId == runId) {
                            checkJob = null
                        }
                    }
                }
            }
            checkJob = job
            oldCheck to job
        }
        previousCheck?.cancel()
        jobToStart.start()
    }

    /** Downloads and verifies the currently available release APK. */
    fun downloadUpdate() {
        val (previousCheck, jobToStart) = synchronized(lock) {
            val current = _state.value
            if (current is AppUpdateState.Downloading || current is AppUpdateState.Verifying) return
            if (downloadJob?.isActive == true) return
            val release = releaseForDownload(current) ?: return

            val oldCheck = checkJob
            checkJob = null
            ++checkRunId

            val runId = ++downloadRunId
            val cancelled = AtomicBoolean(false)
            activeDownloadCancelled = cancelled
            _state.value = AppUpdateState.Downloading(
                release = release,
                bytesDownloaded = 0L,
                totalBytes = release.apkSizeBytes,
            )

            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val result = downloader.download(
                        release = release,
                        onProgress = { downloaded, total ->
                            synchronized(lock) {
                                if (downloadRunId == runId && !cancelled.get()) {
                                    _state.value = AppUpdateState.Downloading(
                                        release = release,
                                        bytesDownloaded = downloaded,
                                        totalBytes = total,
                                    )
                                }
                            }
                        },
                        onVerifying = {
                            synchronized(lock) {
                                if (downloadRunId == runId && !cancelled.get()) {
                                    _state.value = AppUpdateState.Verifying(release)
                                }
                            }
                        },
                    )
                    synchronized(lock) {
                        if (downloadRunId != runId || cancelled.get()) return@synchronized
                        result.fold(
                            onSuccess = { apkFile ->
                                _state.value = AppUpdateState.ReadyToInstall(
                                    release = release,
                                    apkPath = apkFile.absolutePath,
                                    sha256Verified = release.apkSha256 != null,
                                    dismissed = false,
                                )
                            },
                            onFailure = { error ->
                                _state.value = AppUpdateState.Error(
                                    reason = errorFrom(error),
                                    release = release,
                                )
                            },
                        )
                    }
                } catch (ce: CancellationException) {
                    synchronized(lock) {
                        if (downloadRunId == runId && !cancelled.get()) {
                            _state.value = AppUpdateState.Available(release = release, dismissed = false)
                        }
                    }
                    throw ce
                } finally {
                    synchronized(lock) {
                        if (downloadRunId == runId) {
                            downloadJob = null
                            if (activeDownloadCancelled === cancelled) {
                                activeDownloadCancelled = null
                            }
                        }
                    }
                }
            }
            downloadJob = job
            oldCheck to job
        }
        previousCheck?.cancel()
        jobToStart.start()
    }

    /** Cancels an active download and returns to [AppUpdateState.Available]. */
    fun cancelDownload() {
        val jobToCancel: Job? = synchronized(lock) {
            val current = _state.value
            val release = when (current) {
                is AppUpdateState.Downloading -> current.release
                is AppUpdateState.Verifying -> current.release
                else -> null
            }
            activeDownloadCancelled?.set(true)
            activeDownloadCancelled = null
            ++downloadRunId
            val oldDownload = downloadJob
            downloadJob = null
            if (release != null) {
                _state.value = AppUpdateState.Available(release = release, dismissed = false)
            }
            oldDownload
        }
        jobToCancel?.cancel()
    }

    /** Hides the dashboard banner for the currently offered tag without discarding update metadata. */
    fun dismissCurrentVersion() {
        synchronized(lock) {
            when (val current = _state.value) {
                is AppUpdateState.Available -> if (!current.dismissed) {
                    dismissedTag = current.release.tagName
                    _state.value = current.copy(dismissed = true)
                }
                is AppUpdateState.ReadyToInstall -> if (!current.dismissed) {
                    dismissedTag = current.release.tagName
                    _state.value = current.copy(dismissed = true)
                }
                is AppUpdateState.Error -> {
                    val release = current.release
                    if (release != null) {
                        dismissedTag = release.tagName
                        _state.value = AppUpdateState.Available(release = release, dismissed = true)
                    }
                }
                else -> Unit
            }
        }
    }

    /**
     * Resets [AppUpdateState.ReadyToInstall] back to [AppUpdateState.Available] if the cached APK
     * was evicted before the rider tapped Install, so they can cleanly re-download it.
     */
    fun invalidateReadyApk(apkPath: String) {
        synchronized(lock) {
            val current = _state.value
            if (current is AppUpdateState.ReadyToInstall && current.apkPath == apkPath) {
                _state.value = AppUpdateState.Available(release = current.release, dismissed = false)
            }
        }
    }

    private fun isBusyOrReady(state: AppUpdateState): Boolean = when (state) {
        is AppUpdateState.Checking,
        is AppUpdateState.Downloading,
        is AppUpdateState.Verifying,
        is AppUpdateState.ReadyToInstall -> true
        else -> false
    }

    private fun releaseForDownload(state: AppUpdateState): AppReleaseInfo? = when (state) {
        is AppUpdateState.Available -> state.release
        is AppUpdateState.ReadyToInstall -> state.release
        is AppUpdateState.Error -> state.release
        else -> null
    }

    private fun errorFrom(throwable: Throwable): AppUpdateError =
        (throwable as? AppUpdateException)?.error ?: AppUpdateError.Unknown

    companion object {
        const val DEFAULT_CHECK_THROTTLE_MILLIS: Long = 24L * 60L * 60L * 1000L
    }
}
