package com.opensab.app.ui.update

import android.content.ActivityNotFoundException
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.OpenSabCard
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.signalGreen
import com.opensab.domain.update.AppReleaseInfo
import com.opensab.domain.update.AppUpdateError
import com.opensab.domain.update.AppUpdateState
import java.util.Locale

/**
 * Modal bottom sheet presenting release notes, version transition (`vCurrent -> vNew`), APK size,
 * 1-tap unknown-sources permission guidance, live download progress, 1-tap Install, and the
 * automatic-check preference toggle.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppUpdateSheet(
    state: AppUpdateUiState,
    onDismiss: () -> Unit,
    onCheckNow: () -> Unit,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
    onRequestUnknownSources: () -> Unit,
    onSetAutoCheck: (Boolean) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        AppUpdateSheetContent(
            state = state,
            onDismiss = onDismiss,
            onCheckNow = onCheckNow,
            onStartDownload = onStartDownload,
            onCancelDownload = onCancelDownload,
            onInstall = onInstall,
            onRequestUnknownSources = onRequestUnknownSources,
            onSetAutoCheck = onSetAutoCheck,
        )
    }
}

@Composable
internal fun AppUpdateSheetContent(
    state: AppUpdateUiState,
    onDismiss: () -> Unit,
    onCheckNow: () -> Unit,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
    onRequestUnknownSources: () -> Unit,
    onSetAutoCheck: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val updateState = state.updateState
    val release = updateState.releaseOrNull()
    val green = MaterialTheme.colorScheme.signalGreen

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
    ) {
        // Header: icon + title + version transition chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val (icon, iconContainer, iconTint) = when (updateState) {
                is AppUpdateState.UpToDate,
                is AppUpdateState.ReadyToInstall -> Triple(
                    Icons.Default.CheckCircle,
                    green.copy(alpha = 0.16f),
                    green,
                )
                is AppUpdateState.Error -> Triple(
                    Icons.Default.ErrorOutline,
                    MaterialTheme.colorScheme.errorContainer,
                    MaterialTheme.colorScheme.onErrorContainer,
                )
                else -> Triple(
                    Icons.Default.SystemUpdate,
                    MaterialTheme.colorScheme.primaryContainer,
                    MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .background(iconContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = sheetTitleFor(updateState),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    VersionPill(
                        text = state.installedVersion.tagName,
                        muted = release != null,
                    )
                    if (release != null) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        VersionPill(
                            text = release.version.tagName,
                            highlightGreen = updateState is AppUpdateState.ReadyToInstall,
                        )
                    }
                }
            }
        }

        // Metadata badges for an available release (APK size + honest verification status)
        if (release != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MetadataChip(text = stringResource(R.string.update_apk_size_label, formatMegabytes(release.apkSizeBytes)))
                when (verificationBadgeFor(updateState)) {
                    VerificationBadge.Sha256Verified -> MetadataChip(
                        text = stringResource(R.string.update_sha256_verified_badge),
                        verified = true,
                    )
                    VerificationBadge.Sha256Pending -> MetadataChip(
                        text = stringResource(R.string.update_sha256_available_badge),
                        verified = false,
                    )
                    VerificationBadge.ArchiveVerified -> MetadataChip(
                        text = stringResource(R.string.update_archive_verified_badge),
                        verified = false,
                    )
                    VerificationBadge.None -> Unit
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            ReleaseNotesCard(release = release)
        }

        // Unknown-sources one-time permission guidance when needed
        if (release != null && !state.canInstallPackages) {
            Spacer(modifier = Modifier.height(14.dp))
            UnknownSourcesGuidanceCard(onOpenSettings = onRequestUnknownSources)
        }

        // Progress / error / status block
        when (updateState) {
            is AppUpdateState.Checking -> {
                Spacer(modifier = Modifier.height(16.dp))
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                    strokeCap = StrokeCap.Round,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.update_checking_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is AppUpdateState.Downloading -> {
                Spacer(modifier = Modifier.height(16.dp))
                val progress = updateState.progress
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp),
                        strokeCap = StrokeCap.Round,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp),
                        strokeCap = StrokeCap.Round,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val bytesLabel = if (updateState.totalBytes > 0L) {
                        stringResource(
                            R.string.update_download_bytes_of_total,
                            formatMegabytes(updateState.bytesDownloaded),
                            formatMegabytes(updateState.totalBytes),
                        )
                    } else {
                        formatMegabytes(updateState.bytesDownloaded)
                    }
                    Text(
                        text = bytesLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (progress != null) {
                        Text(
                            text = "${(progress * 100).toInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            is AppUpdateState.Verifying -> {
                Spacer(modifier = Modifier.height(16.dp))
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                    strokeCap = StrokeCap.Round,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.update_verifying_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is AppUpdateState.UpToDate -> {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = stringResource(R.string.update_up_to_date_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is AppUpdateState.Idle -> {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = stringResource(R.string.update_idle_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is AppUpdateState.Error -> {
                Spacer(modifier = Modifier.height(14.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = OpenSabShapes.Banner,
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Text(
                        text = errorTextFor(updateState.reason),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            is AppUpdateState.Available,
            is AppUpdateState.ReadyToInstall -> Unit
        }

        Spacer(modifier = Modifier.height(18.dp))

        // Primary action buttons
        SheetActionButtons(
            state = state,
            onDismiss = onDismiss,
            onCheckNow = onCheckNow,
            onStartDownload = onStartDownload,
            onCancelDownload = onCancelDownload,
            onInstall = onInstall,
            onRequestUnknownSources = onRequestUnknownSources,
        )

        Spacer(modifier = Modifier.height(16.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        Spacer(modifier = Modifier.height(12.dp))

        // Automatic background check switch
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                Text(
                    text = stringResource(R.string.update_auto_check_title),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.update_auto_check_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = state.autoCheckUpdates,
                onCheckedChange = onSetAutoCheck,
            )
        }
    }
}

@Composable
private fun ReleaseNotesCard(release: AppReleaseInfo) {
    val uriHandler = LocalUriHandler.current
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val blocks = remember(release.releaseNotes, locale) { parseReleaseNotesBlocks(release.releaseNotes, locale) }

    OpenSabCard {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.update_release_notes_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(
                    onClick = {
                        try {
                            uriHandler.openUri(release.htmlUrl)
                        } catch (_: IllegalArgumentException) {
                        } catch (_: ActivityNotFoundException) {
                        } catch (_: SecurityException) {
                        }
                    },
                ) {
                    Text(
                        text = stringResource(R.string.update_view_on_github),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (blocks.isEmpty()) {
                    Text(
                        text = stringResource(R.string.update_release_notes_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    for (block in blocks) {
                        when (block) {
                            is ReleaseNoteBlock.Heading -> Text(
                                text = block.text,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            is ReleaseNoteBlock.Bullet -> Row(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "•",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(end = 8.dp),
                                )
                                Text(
                                    text = block.text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            is ReleaseNoteBlock.Paragraph -> Text(
                                text = block.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnknownSourcesGuidanceCard(onOpenSettings: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = OpenSabShapes.Banner,
        color = MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.update_unknown_sources_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.update_unknown_sources_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(modifier = Modifier.height(10.dp))
            FilledTonalButton(
                onClick = onOpenSettings,
                shape = OpenSabShapes.Control,
            ) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.update_unknown_sources_action))
            }
        }
    }
}

@Composable
private fun SheetActionButtons(
    state: AppUpdateUiState,
    onDismiss: () -> Unit,
    onCheckNow: () -> Unit,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
    onRequestUnknownSources: () -> Unit,
) {
    val green = MaterialTheme.colorScheme.signalGreen
    when (val update = state.updateState) {
        is AppUpdateState.Available -> {
            Button(
                onClick = onStartDownload,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = OpenSabShapes.Control,
            ) {
                Icon(imageVector = Icons.Default.Download, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        R.string.update_action_download_with_size,
                        formatMegabytes(update.release.apkSizeBytes),
                    ),
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.update_action_later))
            }
        }
        is AppUpdateState.Downloading,
        is AppUpdateState.Verifying -> {
            OutlinedButton(
                onClick = onCancelDownload,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = OpenSabShapes.Control,
            ) {
                Text(stringResource(R.string.update_action_cancel_download))
            }
        }
        is AppUpdateState.ReadyToInstall -> {
            if (state.canInstallPackages) {
                Button(
                    onClick = onInstall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = OpenSabShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = green,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Icon(imageVector = Icons.Default.SystemUpdate, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.update_action_install_version, update.release.version.tagName),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            } else {
                Button(
                    onClick = onRequestUnknownSources,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = OpenSabShapes.Control,
                ) {
                    Icon(imageVector = Icons.Default.Settings, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.update_unknown_sources_continue),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        is AppUpdateState.Checking -> Unit
        is AppUpdateState.Idle,
        is AppUpdateState.UpToDate -> {
            Button(
                onClick = onCheckNow,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = OpenSabShapes.Control,
            ) {
                Icon(imageVector = Icons.Default.Refresh, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.update_action_check_now),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        is AppUpdateState.Error -> {
            if (update.release != null) {
                Button(
                    onClick = onStartDownload,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = OpenSabShapes.Control,
                ) {
                    Icon(imageVector = Icons.Default.Refresh, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.update_action_retry_download),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(
                    onClick = onCheckNow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.update_action_check_now))
                }
            } else {
                Button(
                    onClick = onCheckNow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = OpenSabShapes.Control,
                ) {
                    Icon(imageVector = Icons.Default.Refresh, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.update_action_try_again),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun MetadataChip(
    text: String,
    verified: Boolean = false,
) {
    val green = MaterialTheme.colorScheme.signalGreen
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (verified) green.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (verified) {
                Icon(
                    imageVector = Icons.Default.VerifiedUser,
                    contentDescription = null,
                    tint = green,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = if (verified) green else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun sheetTitleFor(state: AppUpdateState): String = when (state) {
    is AppUpdateState.Idle -> stringResource(R.string.update_sheet_title_default)
    is AppUpdateState.Checking -> stringResource(R.string.update_sheet_title_checking)
    is AppUpdateState.UpToDate -> stringResource(R.string.update_sheet_title_up_to_date)
    is AppUpdateState.Available -> stringResource(R.string.update_sheet_title_available)
    is AppUpdateState.Downloading -> stringResource(R.string.update_sheet_title_downloading)
    is AppUpdateState.Verifying -> stringResource(R.string.update_sheet_title_verifying)
    is AppUpdateState.ReadyToInstall -> stringResource(R.string.update_sheet_title_ready)
    is AppUpdateState.Error -> stringResource(R.string.update_sheet_title_error)
}

@Composable
internal fun errorTextFor(error: AppUpdateError): String = when (error) {
    AppUpdateError.Network -> stringResource(R.string.update_error_network)
    is AppUpdateError.HttpStatus -> stringResource(R.string.update_error_http, error.code)
    AppUpdateError.InvalidApk -> stringResource(R.string.update_error_invalid_apk)
    AppUpdateError.ChecksumMismatch -> stringResource(R.string.update_error_checksum)
    AppUpdateError.InsufficientStorage -> stringResource(R.string.update_error_storage)
    AppUpdateError.Unknown -> stringResource(R.string.update_error_unknown)
}

private fun AppUpdateState.releaseOrNull(): AppReleaseInfo? = when (this) {
    is AppUpdateState.Available -> release
    is AppUpdateState.Downloading -> release
    is AppUpdateState.Verifying -> release
    is AppUpdateState.ReadyToInstall -> release
    is AppUpdateState.Error -> release
    else -> null
}
