package com.opensab.app.di

import android.content.Context
import android.content.Intent
import com.opensab.app.R
import com.opensab.app.debug.ClusterLabLauncher
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
object ClusterLabModule {
    @Provides
    fun provideClusterLabLauncher(@ApplicationContext app: Context): ClusterLabLauncher = object : ClusterLabLauncher {
        private fun intent(context: Context) =
            Intent().setClassName(context, "com.opensab.app.debug.lab.ClusterLabActivity")

        override val isAvailable get() = app.packageManager.resolveActivity(intent(app), 0) != null
        override val title get() = app.getString(R.string.debug_cluster_lab_title)
        override val subtitle get() = app.getString(R.string.debug_cluster_lab_subtitle)

        override fun launch(context: Context) {
            context.startActivity(intent(context))
        }
    }
}
