package com.opensab.app.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.opensab.app.BuildConfig
import com.opensab.app.persistence.DataStoreAppUpdateStore
import com.opensab.app.service.AppVisibility
import com.opensab.app.source.update.AndroidAppUpdatePoster
import com.opensab.app.source.update.AndroidApkInstaller
import com.opensab.app.source.update.AndroidAppUpdateDownloader
import com.opensab.app.source.update.ApkInstaller
import com.opensab.app.source.update.AppUpdateController
import com.opensab.app.source.update.AppUpdateNotifier
import com.opensab.app.source.update.GitHubAppUpdateRepository
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.update.AppUpdateDownloader
import com.opensab.domain.update.AppUpdateRepository
import com.opensab.domain.update.AppUpdateStore
import com.opensab.domain.update.AppVersion
import com.opensab.sab.session.SabSessions
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import java.io.File
import javax.inject.Qualifier
import javax.inject.Singleton

/** Installed OpenSAB SemVer parsed once from `BuildConfig.VERSION_NAME`. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class InstalledAppVersion

@Module
@InstallIn(SingletonComponent::class)
object UpdateModule {

    @Provides
    @Singleton
    @InstalledAppVersion
    fun provideInstalledAppVersion(): AppVersion =
        AppVersion.parse(BuildConfig.VERSION_NAME) ?: AppVersion(0, 0, 0)

    @Provides
    @Singleton
    fun provideAppUpdateRepository(
        @InstalledAppVersion installedVersion: AppVersion,
    ): AppUpdateRepository = GitHubAppUpdateRepository(
        currentVersion = installedVersion,
        client = GitHubAppUpdateRepository.defaultClient(),
    )

    @Provides
    @Singleton
    fun provideAppUpdateDownloader(
        @ApplicationContext context: Context,
    ): AppUpdateDownloader = AndroidAppUpdateDownloader(
        updatesDir = File(context.cacheDir, AndroidAppUpdateDownloader.CACHE_FOLDER),
        client = AndroidAppUpdateDownloader.defaultClient(),
    )

    @Provides
    @Singleton
    fun provideApkInstaller(
        @ApplicationContext context: Context,
    ): ApkInstaller = AndroidApkInstaller(context)

    @Provides
    @Singleton
    fun provideAppUpdateStore(
        dataStore: DataStore<Preferences>,
    ): AppUpdateStore = DataStoreAppUpdateStore(dataStore)

    @Provides
    @Singleton
    fun provideAppUpdateController(
        repository: AppUpdateRepository,
        downloader: AppUpdateDownloader,
        settingsRepository: SettingsRepository,
        @InstalledAppVersion installedVersion: AppVersion,
        applicationScope: CoroutineScope,
        store: AppUpdateStore,
    ): AppUpdateController = AppUpdateController(
        repository = repository,
        downloader = downloader,
        settingsRepository = settingsRepository,
        installedVersion = installedVersion,
        scope = applicationScope,
        store = store,
    )

    @Provides
    @Singleton
    fun provideAppUpdateNotifier(
        @ApplicationContext context: Context,
        controller: AppUpdateController,
        sabSessions: SabSessions,
        settingsRepository: SettingsRepository,
        store: AppUpdateStore,
        appVisibility: AppVisibility,
        applicationScope: CoroutineScope,
    ): AppUpdateNotifier = AppUpdateNotifier(
        controller = controller,
        sabSessions = sabSessions,
        settingsRepository = settingsRepository,
        store = store,
        isAppResumed = appVisibility::isResumed,
        poster = AndroidAppUpdatePoster(context),
        scope = applicationScope,
    )
}
