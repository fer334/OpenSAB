package com.opensab.app.debug

import android.content.Context

interface ClusterLabLauncher {
    val isAvailable: Boolean
    val title: String
    val subtitle: String
    fun launch(context: Context)
}

object NoOpClusterLabLauncher : ClusterLabLauncher {
    override val isAvailable = false
    override val title = ""
    override val subtitle = ""
    override fun launch(context: Context) = Unit
}
