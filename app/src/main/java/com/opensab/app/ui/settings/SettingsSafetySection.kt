package com.opensab.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.safety.CrashSensitivity

@Composable
internal fun SafetySection(
    state: SettingsUiState,
    onIntent: (SettingsUiIntent) -> Unit,
) {
    val safety = state.settings.safety
    var contactName by remember(safety.emergencyContactName) { mutableStateOf(safety.emergencyContactName) }
    var contactPhone by remember(safety.emergencyContactPhone) { mutableStateOf(safety.emergencyContactPhone) }

    SettingsCategory(
        title = stringResource(R.string.settings_hub_safety_title),
        icon = Icons.Default.HealthAndSafety,
    ) {
        SettingsSwitchItem(
            title = stringResource(R.string.settings_safety_enable_title),
            subtitle = stringResource(R.string.settings_safety_enable_desc),
            checked = safety.enabled,
            onCheckedChange = { enabled ->
                onIntent(SettingsUiIntent.UpdateSettings { it.copy(safety = it.safety.copy(enabled = enabled)) })
            },
        )
    }

    Spacer(Modifier.height(12.dp))

    SettingsCategory(
        title = stringResource(R.string.settings_safety_contact_section),
        icon = Icons.Default.Person,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = contactName,
                onValueChange = {
                    contactName = it
                    onIntent(
                        SettingsUiIntent.UpdateSettings { s ->
                            s.copy(safety = s.safety.copy(emergencyContactName = it))
                        }
                    )
                },
                label = { Text(stringResource(R.string.settings_safety_contact_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = contactPhone,
                onValueChange = {
                    contactPhone = it
                    onIntent(
                        SettingsUiIntent.UpdateSettings { s ->
                            s.copy(safety = s.safety.copy(emergencyContactPhone = it))
                        }
                    )
                },
                label = { Text(stringResource(R.string.settings_safety_contact_phone_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.settings_safety_sensitivity_title),
                style = MaterialTheme.typography.labelLarge,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrashSensitivity.entries.forEach { level ->
                    FilterChip(
                        selected = safety.sensitivity == level,
                        onClick = {
                            onIntent(
                                SettingsUiIntent.UpdateSettings { s ->
                                    s.copy(safety = s.safety.copy(sensitivity = level))
                                }
                            )
                        },
                        label = { Text(stringResource(level.labelRes())) },
                    )
                }
            }
            Text(
                text = stringResource(R.string.settings_safety_countdown_title),
                style = MaterialTheme.typography.labelLarge,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(15, 30, 45, 60).forEach { seconds ->
                    FilterChip(
                        selected = safety.normalizedCountdownSeconds() == seconds,
                        onClick = {
                            onIntent(
                                SettingsUiIntent.UpdateSettings { s ->
                                    s.copy(safety = s.safety.copy(countdownSeconds = seconds))
                                }
                            )
                        },
                        label = { Text("${seconds}s") },
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(12.dp))

    SettingsCategory(
        title = stringResource(R.string.settings_safety_simulation_section),
        icon = Icons.Default.NotificationsActive,
    ) {
        Text(
            text = stringResource(R.string.settings_safety_simulation_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        when (val alert = state.crashAlertState) {
            is CrashAlertState.Countdown -> {
                Button(
                    onClick = {
                        onIntent(
                            if (alert.isSimulation) {
                                SettingsUiIntent.CancelSimulatedCrashAlert
                            } else {
                                SettingsUiIntent.CancelCrashAlert
                            }
                        )
                    },
                    shape = OpenSabShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val labelRes = if (alert.isSimulation) {
                        R.string.settings_safety_cancel_countdown
                    } else {
                        R.string.settings_safety_cancel_real_countdown
                    }
                    Text(stringResource(labelRes, alert.secondsRemaining))
                }
            }
            CrashAlertState.SosSending -> Text(stringResource(R.string.settings_safety_sending_sos))
            else -> {
                OutlinedButton(
                    onClick = { onIntent(SettingsUiIntent.SimulateCrashAlert) },
                    enabled = alert is CrashAlertState.Idle,
                    shape = OpenSabShapes.Control,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_safety_simulate_button))
                }
            }
        }
    }
}

private fun CrashSensitivity.labelRes(): Int = when (this) {
    CrashSensitivity.LOW -> R.string.settings_safety_sensitivity_low
    CrashSensitivity.NORMAL -> R.string.settings_safety_sensitivity_normal
    CrashSensitivity.HIGH -> R.string.settings_safety_sensitivity_high
}
