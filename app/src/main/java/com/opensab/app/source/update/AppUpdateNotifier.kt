package com.opensab.app.source.update

import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.update.AppReleaseInfo
import com.opensab.domain.update.AppUpdateState
import com.opensab.domain.update.AppUpdateStore
import com.opensab.logging.Log
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * **Owner of the silent "new release" notice**: its channel ([CHANNEL_ID]), its id
 * ([NOTIFICATION_ID]), posting and cancelling it, the last announced tag in [store], and the
 * post-ride check trigger. Started once by the application on [scope]; it never touches the
 * connection service's scope, so a disconnect is never delayed by a release check.
 *
 * A notice is posted at most once per release tag, only while automatic checks are on, the app is
 * not in the foreground, the rider is not riding and Android allows notifications. Every Android
 * call goes through [poster], so all of these rules run in plain JVM tests.
 */
class AppUpdateNotifier(
    private val controller: AppUpdateController,
    private val sabSessions: SabSessions,
    private val settingsRepository: SettingsRepository,
    private val store: AppUpdateStore,
    private val isAppResumed: () -> Boolean,
    private val poster: Poster,
    private val scope: CoroutineScope,
) {

    /** The Android side of the notice. Implemented only by [AndroidAppUpdatePoster]. */
    interface Poster {
        fun createChannel()

        /** Whether Android currently lets the app post notifications. */
        fun canPost(): Boolean

        /** Posts the notice; false if the system refused it. */
        fun post(release: AppReleaseInfo): Boolean
        fun cancel()
    }

    /** Starts unknown: a notice posted by an earlier process may still be standing. */
    private val noticeMayBeShowing = AtomicBoolean(true)

    fun start() {
        poster.createChannel()
        scope.launch { checkWhenARideEnds() }
        scope.launch {
            controller.state.collect { state ->
                // One state that cannot be handled never silences the next ones.
                try {
                    onUpdateState(state)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.e(failure, "Update notice failed")
                }
            }
        }
    }

    /** Removes the notice, if any; the rider opened the update sheet or the release was handled. */
    fun cancelNotification() {
        noticeMayBeShowing.set(false)
        poster.cancel()
    }

    private suspend fun checkWhenARideEnds() {
        var wasConnected = false
        sabSessions.state.collect { session ->
            when (session) {
                is SabSessionState.Connected -> wasConnected = true
                is SabSessionState.Disconnected, is SabSessionState.Error -> if (wasConnected) {
                    wasConnected = false
                    try {
                        controller.checkOnStartupIfEligible(isRiding = { sabSessions.state.value.isRiding() })
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Log.e(failure, "Post-ride update check failed")
                    }
                }
                is SabSessionState.Connecting -> Unit
            }
        }
    }

    private suspend fun onUpdateState(state: AppUpdateState) {
        when (state) {
            is AppUpdateState.Available -> if (state.dismissed) {
                cancelIfShowing()
                store.setLastNotifiedTag(state.release.tagName)
            } else {
                notifyIfAllowed(state.release)
            }
            is AppUpdateState.Downloading,
            is AppUpdateState.Verifying,
            is AppUpdateState.ReadyToInstall,
            AppUpdateState.UpToDate -> cancelIfShowing()
            AppUpdateState.Idle,
            AppUpdateState.Checking,
            is AppUpdateState.Error -> Unit
        }
    }

    private suspend fun notifyIfAllowed(release: AppReleaseInfo) {
        if (!settingsRepository.getSettings().autoCheckUpdates) return
        if (isAppResumed()) return
        if (sabSessions.state.value.isRiding()) return
        if (store.lastNotifiedTag() == release.tagName) return
        if (!poster.canPost()) {
            Log.i("Update %s available, no notice: notifications not allowed", release.tagName)
            return
        }
        if (!poster.post(release)) return
        noticeMayBeShowing.set(true)
        store.setLastNotifiedTag(release.tagName)
    }

    private fun cancelIfShowing() {
        if (noticeMayBeShowing.getAndSet(false)) poster.cancel()
    }

    private fun SabSessionState.isRiding(): Boolean =
        this is SabSessionState.Connecting || this is SabSessionState.Connected

    companion object {
        const val CHANNEL_ID = "app_updates"
        const val NOTIFICATION_ID = 1002
        const val EXTRA_OPEN_UPDATE = "com.opensab.extra.OPEN_UPDATE"
    }
}
