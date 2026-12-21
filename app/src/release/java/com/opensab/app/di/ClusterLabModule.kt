package com.opensab.app.di

import com.opensab.app.debug.ClusterLabLauncher
import com.opensab.app.debug.NoOpClusterLabLauncher
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
object ClusterLabModule {
    @Provides
    fun provideClusterLabLauncher(): ClusterLabLauncher = NoOpClusterLabLauncher
}
