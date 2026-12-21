package com.opensab.app.ui.update

import com.opensab.domain.update.AppReleaseInfo
import com.opensab.domain.update.AppUpdateError
import com.opensab.domain.update.AppUpdateState
import com.opensab.domain.update.AppVersion
import com.opensab.domain.update.GitHubReleaseParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class AppUpdateDisplayTest {

    private val release = AppReleaseInfo(
        tagName = "v1.0.3",
        version = AppVersion(1, 0, 3),
        releaseNotes = "## What's New\n- **Self-updater** built in\n* Faster BLE reconnect\n\nThank you for riding!",
        apkUrl = "${GitHubReleaseParser.ALLOWED_APK_URL_PREFIX}v1.0.3/OpenSAB-v1.0.3.apk",
        apkSizeBytes = 18_874_368L,
        apkSha256 = "a".repeat(64),
        htmlUrl = "${GitHubReleaseParser.RELEASES_HTML_URL}/tag/v1.0.3",
    )

    @Test
    fun selectsSpanishNotesForSpanishLocalesIncludingMexico() {
        val notes = "<!-- lang:en -->\n- English\n<!-- lang:es -->\n- Espa\u00f1ol"
        for (tag in listOf("es-ES", "es-MX")) {
            assertEquals(listOf(ReleaseNoteBlock.Bullet("Espa\u00f1ol")), parseReleaseNotesBlocks(notes, Locale.forLanguageTag(tag)))
        }
    }

    @Test
    fun selectsOnlyEnglishNotesForEnglishAndFrenchLocales() {
        val notes = "<!-- lang:en -->\n- English\n<!-- lang:es -->\n- Espa\u00f1ol"
        for (locale in listOf(Locale.US, Locale.FRENCH)) {
            assertEquals(listOf(ReleaseNoteBlock.Bullet("English")), parseReleaseNotesBlocks(notes, locale))
        }
    }

    @Test
    fun fallsBackToEnglishWhenSpanishNotesAreMissing() {
        val notes = "<!-- lang:en -->\n- English"
        assertEquals(listOf(ReleaseNoteBlock.Bullet("English")), parseReleaseNotesBlocks(notes, Locale.forLanguageTag("es-MX")))
    }

    @Test
    fun treatsUnmarkedNotesAsTheLegacyBody() {
        val notes = "## What's new\n- First fix\nThank you!"
        assertEquals(
            listOf(
                ReleaseNoteBlock.Heading("What's new"),
                ReleaseNoteBlock.Bullet("First fix"),
                ReleaseNoteBlock.Paragraph("Thank you!"),
            ),
            parseReleaseNotesBlocks(notes, Locale.forLanguageTag("es-MX"))
        )
    }

    @Test
    fun bannerShowsOnlyWhenActionableNotDismissedAndNotConnected() {
        val available = AppUpdateUiState(
            updateState = AppUpdateState.Available(release, dismissed = false),
            isConnectedToBike = false,
        )
        assertTrue(available.shouldShowBanner())

        assertFalse(
            "Banner must stay hidden while connected to the motorcycle",
            available.copy(isConnectedToBike = true).shouldShowBanner(),
        )
        assertFalse(
            "Dismissed version hides the banner",
            available.copy(updateState = AppUpdateState.Available(release, dismissed = true)).shouldShowBanner(),
        )
        assertTrue(
            available.copy(updateState = AppUpdateState.Downloading(release, 100L, 1000L)).shouldShowBanner(),
        )
        assertTrue(
            available.copy(updateState = AppUpdateState.Verifying(release)).shouldShowBanner(),
        )
        assertTrue(
            available.copy(updateState = AppUpdateState.ReadyToInstall(release, "/cache/a.apk")).shouldShowBanner(),
        )
        assertFalse(
            "Dismissed ReadyToInstall hides the banner",
            available.copy(
                updateState = AppUpdateState.ReadyToInstall(release, "/cache/a.apk", dismissed = true),
            ).shouldShowBanner(),
        )
        assertFalse(
            available.copy(updateState = AppUpdateState.Idle).shouldShowBanner(),
        )
        assertFalse(
            available.copy(updateState = AppUpdateState.Checking).shouldShowBanner(),
        )
        assertFalse(
            available.copy(updateState = AppUpdateState.UpToDate).shouldShowBanner(),
        )
        assertFalse(
            "Check failure without release stays hidden from banner",
            available.copy(updateState = AppUpdateState.Error(AppUpdateError.Network)).shouldShowBanner(),
        )
        assertTrue(
            "Download failure with release surfaces cleanly in the banner",
            available.copy(
                updateState = AppUpdateState.Error(AppUpdateError.Network, release = release),
            ).shouldShowBanner(),
        )
        assertFalse(
            "Download failure banner stays hidden while connected to the bike",
            available.copy(
                isConnectedToBike = true,
                updateState = AppUpdateState.Error(AppUpdateError.Network, release = release),
            ).shouldShowBanner(),
        )
    }

    @Test
    fun verificationBadgeIsHonestAcrossAllStates() {
        val unhashedRelease = release.copy(apkSha256 = null)

        assertEquals(
            VerificationBadge.Sha256Verified,
            verificationBadgeFor(AppUpdateState.ReadyToInstall(release, "/a.apk", sha256Verified = true)),
        )
        assertEquals(
            VerificationBadge.ArchiveVerified,
            verificationBadgeFor(AppUpdateState.ReadyToInstall(unhashedRelease, "/a.apk", sha256Verified = false)),
        )
        assertEquals(
            VerificationBadge.ArchiveVerified,
            verificationBadgeFor(AppUpdateState.ReadyToInstall(release, "/a.apk", sha256Verified = false)),
        )
        assertEquals(
            VerificationBadge.Sha256Pending,
            verificationBadgeFor(AppUpdateState.Available(release)),
        )
        assertEquals(
            VerificationBadge.Sha256Pending,
            verificationBadgeFor(AppUpdateState.Downloading(release, 100L, 1000L)),
        )
        assertEquals(
            VerificationBadge.Sha256Pending,
            verificationBadgeFor(AppUpdateState.Verifying(release)),
        )
        assertEquals(
            VerificationBadge.None,
            verificationBadgeFor(AppUpdateState.Available(unhashedRelease)),
        )
        assertEquals(
            VerificationBadge.None,
            verificationBadgeFor(AppUpdateState.Error(AppUpdateError.ChecksumMismatch, release = release)),
        )
        assertEquals(
            VerificationBadge.None,
            verificationBadgeFor(AppUpdateState.Error(AppUpdateError.Network, release = release)),
        )
        assertEquals(VerificationBadge.None, verificationBadgeFor(AppUpdateState.Idle))
        assertEquals(VerificationBadge.None, verificationBadgeFor(AppUpdateState.Checking))
        assertEquals(VerificationBadge.None, verificationBadgeFor(AppUpdateState.UpToDate))
    }

    @Test
    fun formatsMegabytesCleanly() {
        assertEquals("0.0 MB", formatMegabytes(0L, Locale.US))
        assertEquals("18.0 MB", formatMegabytes(18L * 1024L * 1024L, Locale.US))
        assertEquals("1.5 MB", formatMegabytes((1.5 * 1024 * 1024).toLong(), Locale.US))
    }

    @Test
    fun parsesMarkdownReleaseNotesIntoStructuredBlocks() {
        val blocks = parseReleaseNotesBlocks(release.releaseNotes)

        assertEquals(
            listOf(
                ReleaseNoteBlock.Heading("What's New"),
                ReleaseNoteBlock.Bullet("Self-updater built in"),
                ReleaseNoteBlock.Bullet("Faster BLE reconnect"),
                ReleaseNoteBlock.Paragraph("Thank you for riding!"),
            ),
            blocks,
        )
    }
}
