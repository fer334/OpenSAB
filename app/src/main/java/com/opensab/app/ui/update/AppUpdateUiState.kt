package com.opensab.app.ui.update

import android.content.Intent
import com.opensab.domain.update.AppUpdateState
import com.opensab.domain.update.AppVersion
import java.util.Locale

/** UI projection of the singleton self-updater state for the dashboard banner and update sheet. */
data class AppUpdateUiState(
    val updateState: AppUpdateState = AppUpdateState.Idle,
    val installedVersion: AppVersion = AppVersion(0, 0, 0),
    val autoCheckUpdates: Boolean = true,
    val canInstallPackages: Boolean = true,
    val isConnectedToBike: Boolean = false,
    val isSheetOpen: Boolean = false,
)

/** One-off Android navigation events emitted by [AppUpdateViewModel]. */
sealed interface AppUpdateUiEvent {
    data class LaunchIntent(val intent: Intent) : AppUpdateUiEvent
    data object LaunchFailed : AppUpdateUiEvent
}

/** Structured markdown block used to render GitHub release notes cleanly in Compose. */
sealed interface ReleaseNoteBlock {
    data class Heading(val text: String) : ReleaseNoteBlock
    data class Bullet(val text: String) : ReleaseNoteBlock
    data class Paragraph(val text: String) : ReleaseNoteBlock
}

/** Honest verification badge state for the update sheet metadata row. */
internal enum class VerificationBadge {
    /** APK was downloaded and matched the release's SHA-256 digest. */
    Sha256Verified,
    /** Release metadata advertises a SHA-256 digest to be verified after download. */
    Sha256Pending,
    /** APK was downloaded without a published SHA-256 digest; size and ZIP/APK archive verified. */
    ArchiveVerified,
    /** Error state or no verification metadata to claim. */
    None,
}

/** Resolves the honest verification badge for [state]; never claims verification on errors. */
internal fun verificationBadgeFor(state: AppUpdateState): VerificationBadge = when (state) {
    is AppUpdateState.ReadyToInstall -> if (state.sha256Verified && state.release.apkSha256 != null) {
        VerificationBadge.Sha256Verified
    } else {
        VerificationBadge.ArchiveVerified
    }
    is AppUpdateState.Available -> if (state.release.apkSha256 != null) {
        VerificationBadge.Sha256Pending
    } else {
        VerificationBadge.None
    }
    is AppUpdateState.Downloading -> if (state.release.apkSha256 != null) {
        VerificationBadge.Sha256Pending
    } else {
        VerificationBadge.None
    }
    is AppUpdateState.Verifying -> if (state.release.apkSha256 != null) {
        VerificationBadge.Sha256Pending
    } else {
        VerificationBadge.None
    }
    is AppUpdateState.Error,
    AppUpdateState.Idle,
    AppUpdateState.Checking,
    AppUpdateState.UpToDate -> VerificationBadge.None
}

/** True when the update banner should be displayed on the home/dashboard screens. */
fun AppUpdateUiState.shouldShowBanner(): Boolean {
    if (isConnectedToBike) return false
    return when (val s = updateState) {
        is AppUpdateState.Available -> !s.dismissed
        is AppUpdateState.Downloading,
        is AppUpdateState.Verifying -> true
        is AppUpdateState.ReadyToInstall -> !s.dismissed
        is AppUpdateState.Error -> s.release != null
        else -> false
    }
}

/** True when a newer release has been discovered (including while downloading or ready to install). */
fun AppUpdateState.hasActionableUpdate(): Boolean = when (this) {
    is AppUpdateState.Available,
    is AppUpdateState.Downloading,
    is AppUpdateState.Verifying,
    is AppUpdateState.ReadyToInstall -> true
    else -> false
}

/** Formats a byte count into a single-decimal megabyte readout (e.g. `18.4 MB`). */
fun formatMegabytes(bytes: Long, locale: Locale = Locale.getDefault()): String {
    val mb = bytes.coerceAtLeast(0L) / (1024.0 * 1024.0)
    return String.format(locale, "%.1f MB", mb)
}

/**
 * Lightweight pure parser for GitHub Releases markdown notes into headings, bullets, and paragraphs,
 * stripping inline emphasis and code ticks for clean Material typography.
 */
fun parseReleaseNotesBlocks(markdown: String, locale: Locale = Locale.getDefault()): List<ReleaseNoteBlock> {
    val localizedNotes = selectReleaseNotes(markdown, locale)
    if (localizedNotes.isBlank()) return emptyList()
    val blocks = mutableListOf<ReleaseNoteBlock>()
    val headingPrefix = Regex("^#{1,6}\\s+")
    val bulletPrefix = Regex("^[-*+]\\s+")

    for (rawLine in localizedNotes.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty() || line == "---" || line == "***") continue
        when {
            headingPrefix.containsMatchIn(line) -> {
                val text = cleanInlineMarkdown(line.replaceFirst(headingPrefix, ""))
                if (text.isNotEmpty()) blocks += ReleaseNoteBlock.Heading(text)
            }
            bulletPrefix.containsMatchIn(line) -> {
                val text = cleanInlineMarkdown(line.replaceFirst(bulletPrefix, ""))
                if (text.isNotEmpty()) blocks += ReleaseNoteBlock.Bullet(text)
            }
            else -> {
                val text = cleanInlineMarkdown(line)
                if (text.isNotEmpty()) blocks += ReleaseNoteBlock.Paragraph(text)
            }
        }
    }
    return blocks
}

private val releaseNotesLanguageMarker = Regex("(?m)^[ \t]*<!-- lang:([a-z]+) -->[ \t]*\r?$")

private fun selectReleaseNotes(markdown: String, locale: Locale): String {
    val markers = releaseNotesLanguageMarker.findAll(markdown).toList()
    if (markers.isEmpty()) return markdown
    fun section(language: String): String? {
        val index = markers.indexOfFirst { it.groupValues[1] == language }
        if (index < 0) return null
        val end = markers.getOrNull(index + 1)?.range?.first ?: markdown.length
        return markdown.substring(markers[index].range.last + 1, end).takeIf { it.isNotBlank() }
    }
    return if (locale.language == "es") section("es") ?: section("en").orEmpty() else section("en").orEmpty()
}

private val inlineLinkRegex = Regex("\\[([^\\]]+)]\\([^)]+\\)")
private val inlineStrongRegex = Regex("\\*\\*([^*]+)\\*\\*|__([^_]+)__")
private val inlineCodeRegex = Regex("`([^`]+)`")

private fun cleanInlineMarkdown(input: String): String = input
    .replace(inlineLinkRegex, "$1")
    .replace(inlineStrongRegex) { it.groupValues[1].ifEmpty { it.groupValues[2] } }
    .replace(inlineCodeRegex, "$1")
    .trim()
