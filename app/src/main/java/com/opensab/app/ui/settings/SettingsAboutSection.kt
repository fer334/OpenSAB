package com.opensab.app.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.opensab.app.R
import com.opensab.app.debug.ClusterLabLauncher
import com.opensab.app.debug.NoOpClusterLabLauncher
import com.opensab.domain.settings.AppSettings

@Composable
internal fun DiagnosticsSection(
    settings: AppSettings,
    verboseLogging: Boolean,
    onIntent: (SettingsUiIntent) -> Unit,
    onResetKeys: () -> Unit,
    onResetDefaults: () -> Unit,
    clusterLabLauncher: ClusterLabLauncher = NoOpClusterLabLauncher
) {
    SettingsCategory(
        title = stringResource(R.string.settings_hub_advanced_title),
        icon = Icons.Default.Tune
    ) {
        SettingsSwitchItem(
            title = stringResource(R.string.settings_verbose_logging_title),
            subtitle = stringResource(R.string.settings_verbose_logging_desc),
            checked = verboseLogging,
            onCheckedChange = { checked ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(verboseLogging = checked) })
            }
        )
        SettingsSwitchItem(
            title = stringResource(R.string.settings_sab_mode_rerequest_title),
            subtitle = stringResource(R.string.settings_sab_mode_rerequest_desc),
            checked = settings.sabModeRerequestOnHuMode,
            onCheckedChange = { checked ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(sabModeRerequestOnHuMode = checked) })
            }
        )
        SettingsSwitchItem(
            title = stringResource(R.string.settings_project_without_grant_title),
            subtitle = stringResource(R.string.settings_project_without_grant_desc),
            checked = settings.projectWithoutSabModeGrant,
            onCheckedChange = { checked ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(projectWithoutSabModeGrant = checked) })
            }
        )
        if (clusterLabLauncher.isAvailable) {
            val context = LocalContext.current
            SettingsActionItem(
                title = clusterLabLauncher.title,
                subtitle = clusterLabLauncher.subtitle,
                icon = Icons.Default.Tune,
                onClick = { clusterLabLauncher.launch(context) }
            )
        }
        SettingsActionItem(
            title = stringResource(R.string.settings_reset_keys_title),
            subtitle = stringResource(R.string.settings_reset_keys_desc),
            icon = Icons.Default.Key,
            onClick = onResetKeys
        )
        SettingsActionItem(
            title = stringResource(R.string.settings_reset_all_title),
            subtitle = stringResource(R.string.settings_reset_all_desc),
            icon = Icons.Default.Restore,
            isDestructive = true,
            onClick = onResetDefaults
        )
    }
}

@Composable
internal fun ResetDefaultsDialog(
    onIntent: (SettingsUiIntent) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { onDismiss() },
        title = { Text(stringResource(R.string.dialog_reset_defaults_title)) },
        text = { Text(stringResource(R.string.dialog_reset_defaults_desc)) },
        confirmButton = {
            Button(
                onClick = {
                    onIntent(SettingsUiIntent.ResetSettingsToDefaults)
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                )
            ) {
                Text(stringResource(R.string.dialog_action_reset_all))
            }
        },
        dismissButton = {
            TextButton(onClick = {
                onDismiss()
            }) { Text(stringResource(R.string.dialog_action_cancel)) }
        }
    )
}
