package com.opensab.app.di

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.opensab.app.source.music.AndroidWakeLockSeam
import com.opensab.app.source.safety.AndroidAccelerometerSource
import com.opensab.app.source.weather.AndroidLocationSource
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashDetectionParticipant
import com.opensab.cluster.safety.CrashInterruptSource
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.AccelerometerSource
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.weather.GeoPosition
import com.opensab.domain.weather.LocationSource
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object SafetyModule {

    const val MAX_SOS_FIX_AGE_MILLIS = 5 * 60_000L

    internal data class CachedLocationFix(
        val latitude: Double,
        val longitude: Double,
        val timestampMillis: Long,
    )

    @Provides
    @Singleton
    fun provideAccelerometerSource(@ApplicationContext context: Context): AccelerometerSource =
        AndroidAccelerometerSource(context.applicationContext)

    @Provides
    @Singleton
    fun provideCrashAlertController(
        @ApplicationContext context: Context,
        smsSender: SmsSender,
        cuePlayer: CuePlayer,
        settingsRepository: SettingsRepository,
        locationSource: LocationSource,
        sabSessions: Lazy<SabSessions>,
        applicationScope: CoroutineScope,
    ): CrashAlertController {
        val appContext = context.applicationContext
        val latestSettings = settingsRepository.settingsFlow
            .map { it.safety }
            .distinctUntilChanged()
            .stateIn(applicationScope, SharingStarted.Eagerly, com.opensab.domain.safety.CrashAlertSettings())
        return CrashAlertController(
            smsSender = smsSender,
            cuePlayer = cuePlayer,
            currentSettings = { latestSettings.value },
            clockMillis = SystemClock::elapsedRealtime,
            holdAwake = { timeoutMillis ->
                val wakeLock = AndroidWakeLockSeam(appContext, tag = "OpenSAB:CrashSos")
                wakeLock.acquire(timeoutMillis)
                AutoCloseable(wakeLock::release)
            },
            lastKnownPosition = {
                resolveSosPosition(
                    cachedFixes = { readCachedLocations(appContext) },
                    activeFreshPosition = { maxAge -> locationSource.currentFreshPosition(maxAge) },
                )
            },
            currentVehicleName = {
                (sabSessions.get().state.value as? SabSessionState.Connected)?.vehicle?.displayName
            },
        )
    }

    /**
     * Reads cached platform fixes without blocking on network geocoding so an offline crash still
     * attaches fresh coordinates when available, while rejecting stale cached fixes older than
     * [MAX_SOS_FIX_AGE_MILLIS].
     */
    @SuppressLint("MissingPermission")
    private fun readCachedLocations(context: Context): List<CachedLocationFix> {
        val hasCoarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCoarse) return emptyList()

        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return emptyList()
        val hasFine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add("fused")
            add(LocationManager.NETWORK_PROVIDER)
            if (hasFine) {
                add(LocationManager.GPS_PROVIDER)
                add(LocationManager.PASSIVE_PROVIDER)
            }
        }
        return providers.mapNotNull { provider ->
            try {
                manager.getLastKnownLocation(provider)?.let { loc ->
                    CachedLocationFix(
                        latitude = loc.latitude,
                        longitude = loc.longitude,
                        timestampMillis = loc.time,
                    )
                }
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    internal fun selectFreshCachedFix(
        fixes: Iterable<CachedLocationFix>,
        nowMillis: Long,
        maxAgeMillis: Long = MAX_SOS_FIX_AGE_MILLIS,
    ): Pair<Double, Double>? {
        val fresh = fixes
            .filter { AndroidLocationSource.isWithinMaxAge(it.timestampMillis, nowMillis, maxAgeMillis) }
            .maxByOrNull { it.timestampMillis }
            ?: return null
        return fresh.latitude to fresh.longitude
    }

    internal suspend fun resolveSosPosition(
        cachedFixes: () -> List<CachedLocationFix>,
        activeFreshPosition: suspend (Long) -> GeoPosition?,
        nowMillis: () -> Long = System::currentTimeMillis,
        maxAgeMillis: Long = MAX_SOS_FIX_AGE_MILLIS,
    ): Pair<Double, Double>? {
        selectFreshCachedFix(cachedFixes(), nowMillis(), maxAgeMillis)?.let { return it }
        val active = activeFreshPosition(maxAgeMillis) ?: return null
        val ts = active.timestampMillis
        if (ts != null && !AndroidLocationSource.isWithinMaxAge(ts, nowMillis(), maxAgeMillis)) {
            return null
        }
        return active.latitude to active.longitude
    }

    @Provides
    @Singleton
    fun provideCrashInterruptSource(controller: CrashAlertController): CrashInterruptSource =
        CrashInterruptSource(controller)

    @Provides
    @Singleton
    fun provideCrashDetectionParticipant(
        controller: CrashAlertController,
        settingsRepository: SettingsRepository,
        accelerometerSource: AccelerometerSource,
    ): CrashDetectionParticipant = CrashDetectionParticipant(
        controller = controller,
        settings = settingsRepository.settingsFlow.map { it.safety }.distinctUntilChanged(),
        accelerometerSource = accelerometerSource,
    )
}
