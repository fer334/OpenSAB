package com.opensab.app.source.update

import com.opensab.domain.update.AppReleaseInfo

/** [AppUpdateNotifier.Poster] that records what the notifier asked Android to do. */
class RecordingUpdatePoster(
    var canPost: Boolean = true,
    var postSucceeds: Boolean = true,
) : AppUpdateNotifier.Poster {
    var channelsCreated = 0
    var cancels = 0
    val posted = mutableListOf<AppReleaseInfo>()

    override fun createChannel() {
        channelsCreated++
    }

    override fun canPost(): Boolean = canPost

    override fun post(release: AppReleaseInfo): Boolean {
        if (postSucceeds) posted += release
        return postSucceeds
    }

    override fun cancel() {
        cancels++
    }
}
