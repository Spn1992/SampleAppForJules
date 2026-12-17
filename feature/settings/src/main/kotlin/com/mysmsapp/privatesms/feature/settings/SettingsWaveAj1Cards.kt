package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot

object SettingsWaveAj1TestTags {
    const val DB_ENCRYPTION_CARD = "settings_db_encryption_card"
    const val DB_ENCRYPTION_STATUS = "settings_db_encryption_status"
    const val DB_ENCRYPTION_REFRESH_BUTTON = "settings_db_encryption_refresh_button"
    const val ROTATE_WRAPPING_KEY_BUTTON = "settings_rotate_wrapping_key_button"
    const val REKEY_SQLCIPHER_BUTTON = "settings_rekey_sqlcipher_button"
    const val DB_ENCRYPTION_OPERATION_FEEDBACK = "settings_db_encryption_operation_feedback"

    const val OTP_CLIPBOARD_AUTO_CLEAR_CARD = "settings_otp_clipboard_auto_clear_card"

    const val SMS_SIGNATURE_CARD = "settings_sms_signature_card"
    const val SMS_SIGNATURE_ENABLED_SWITCH = "settings_sms_signature_enabled_switch"
    const val SMS_GLOBAL_SIGNATURE_INPUT = "settings_sms_global_signature_input"
    const val SMS_GLOBAL_SIGNATURE_SAVE_BUTTON = "settings_sms_global_signature_save_button"

    fun otpClipboardAutoClearOption(seconds: Int): String = "settings_otp_clipboard_auto_clear_$seconds"

    fun smsSimSignatureInput(subscriptionId: Int): String = "settings_sms_sim_signature_input_$subscriptionId"

    fun smsSimSignatureSaveButton(subscriptionId: Int): String = "settings_sms_sim_signature_save_$subscriptionId"
}

@Composable
internal fun SettingsDatabaseEncryptionCard(
    encryptionState: DatabaseEncryptionUiState,
    onRefreshStatus: () -> Unit,
    onRotateWrappingKeyClick: () -> Unit,
    onRekeyDatabaseClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsWaveAj1TestTags.DB_ENCRYPTION_CARD),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Key,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Database encryption & key rotation",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                TextButton(
                    onClick = onRefreshStatus,
                    enabled = !encryptionState.isBusy,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveAj1TestTags.DB_ENCRYPTION_REFRESH_BUTTON),
                ) {
                    Text("Refresh")
                }
            }

            Text(
                text = encryptionState.statusLabel,
                modifier = Modifier.testTag(SettingsWaveAj1TestTags.DB_ENCRYPTION_STATUS),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color =
                    if (encryptionState.isRecoveryMode) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
            )

            if (!encryptionState.wrappingKeyAlias.isNullOrBlank()) {
                Text(
                    text = "Android Keystore alias: ${encryptionState.wrappingKeyAlias}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text =
                    "Your local SQLCipher database uses a non-biometric 256-bit key wrapped by Android Keystore " +
                        "so biometric changes never lock you out. You can rotate the wrapping key or re-key the " +
                        "SQLCipher database on demand.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedButton(
                onClick = onRotateWrappingKeyClick,
                enabled = encryptionState.canRotateOrRekey,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text =
                        if (encryptionState.operationStatus == DatabaseKeyOperationStatus.ROTATING_WRAPPING_KEY) {
                            "Rotating Keystore wrapping key…"
                        } else {
                            "Rotate Keystore wrapping key"
                        },
                )
            }

            OutlinedButton(
                onClick = onRekeyDatabaseClick,
                enabled = encryptionState.canRotateOrRekey,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_BUTTON),
                shape = CircleShape,
            ) {
                Text(
                    text =
                        if (encryptionState.operationStatus == DatabaseKeyOperationStatus.REKEYING_DATABASE) {
                            "Re-keying SQLCipher database…"
                        } else {
                            "Re-key SQLCipher database"
                        },
                )
            }

            if (encryptionState.operationMessage.isNotBlank()) {
                Text(
                    text = encryptionState.operationMessage,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(SettingsWaveAj1TestTags.DB_ENCRYPTION_OPERATION_FEEDBACK)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color =
                        when (encryptionState.operationStatus) {
                            DatabaseKeyOperationStatus.ERROR -> MaterialTheme.colorScheme.error
                            DatabaseKeyOperationStatus.SUCCESS -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsOtpClipboardAutoClearCard(
    selectedDelaySeconds: Int,
    onSelectDelaySeconds: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsWaveAj1TestTags.OTP_CLIPBOARD_AUTO_CLEAR_CARD),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Timer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "OTP clipboard auto-clear",
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text =
                    "Optionally clear copied OTP verification codes from the Android clipboard after a delay. " +
                        "Copied OTPs are always marked sensitive (EXTRA_IS_SENSITIVE on Android 13+) and never " +
                        "auto-copied without your tap.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OtpClipboardAutoClearPreferencesStore.SUPPORTED_DELAY_OPTIONS_SECONDS.forEach { seconds ->
                    val isSelected = selectedDelaySeconds == seconds
                    Surface(
                        shape = CircleShape,
                        color =
                            if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                        border =
                            BorderStroke(
                                width = 1.dp,
                                color =
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        LocalPrivateSmsExtendedColors.current.controlBorder
                                    },
                            ),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(SettingsWaveAj1TestTags.otpClipboardAutoClearOption(seconds))
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = { onSelectDelaySeconds(seconds) },
                                ).semantics {
                                    selected = isSelected
                                    role = Role.RadioButton
                                },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = OtpClipboardAutoClearPreferencesStore.formatDelayLabel(seconds),
                                style = MaterialTheme.typography.labelLarge,
                                color =
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsSmsSignatureCard(
    isSignatureEnabled: Boolean,
    globalSignature: String,
    activeSims: List<ActiveSimSlot>,
    perSimSignatures: Map<Int, String>,
    onToggleSignatureEnabled: (Boolean) -> Unit,
    onSaveGlobalSignature: (String) -> Unit,
    onSavePerSimSignature: (subscriptionId: Int, signature: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var globalDraft by remember(globalSignature) { mutableStateOf(globalSignature) }

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_CARD),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "SMS signatures",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Append a global or per-SIM signature to outgoing SMS replies.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val sigSwitchCd = stringResource(R.string.settings_sms_signature_switch_cd)
                Switch(
                    checked = isSignatureEnabled,
                    onCheckedChange = onToggleSignatureEnabled,
                    colors =
                        SwitchDefaults.colors(
                            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                            checkedTrackColor = MaterialTheme.colorScheme.primary,
                            uncheckedThumbColor = MaterialTheme.colorScheme.outline,
                            uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ),
                    modifier =
                        Modifier
                            .testTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_ENABLED_SWITCH)
                            .semantics { contentDescription = sigSwitchCd },
                )
            }

            OutlinedTextField(
                value = globalDraft,
                onValueChange = { globalDraft = it },
                label = { Text("Global SMS signature") },
                placeholder = { Text("e.g. -- Sent from MySMSApp") },
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_INPUT),
            )

            Button(
                onClick = { onSaveGlobalSignature(globalDraft) },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_SAVE_BUTTON),
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            ) {
                Text("Save global signature")
            }

            if (activeSims.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = "Per-SIM signatures (overrides global)",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                activeSims.forEach { sim ->
                    val persistedSimSig = perSimSignatures[sim.subscriptionId].orEmpty()
                    PerSimSignatureEditorRow(
                        sim = sim,
                        persistedSignature = persistedSimSig,
                        onSave = { updated -> onSavePerSimSignature(sim.subscriptionId, updated) },
                    )
                }
            } else {
                Text(
                    text = "Per-SIM overrides appear automatically when active SIM slots are detected.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PerSimSignatureEditorRow(
    sim: ActiveSimSlot,
    persistedSignature: String,
    onSave: (String) -> Unit,
) {
    var draft by remember(sim.subscriptionId, persistedSignature) { mutableStateOf(persistedSignature) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            label = { Text("${sim.chipLabel} signature") },
            placeholder = { Text("Optional override for ${sim.chipLabel}") },
            singleLine = true,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(SettingsWaveAj1TestTags.smsSimSignatureInput(sim.subscriptionId)),
        )
        OutlinedButton(
            onClick = { onSave(draft) },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(SettingsWaveAj1TestTags.smsSimSignatureSaveButton(sim.subscriptionId)),
            shape = CircleShape,
        ) {
            Text("Save ${sim.chipLabel} signature")
        }
    }
}
