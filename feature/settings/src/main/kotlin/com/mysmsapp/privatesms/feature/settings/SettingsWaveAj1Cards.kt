package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot

object SettingsWaveAj1TestTags {
    const val DB_ENCRYPTION_CARD = "settings_db_encryption_card"
    const val DB_ENCRYPTION_STATUS = "settings_db_encryption_status"
    const val DB_ENCRYPTION_REFRESH_BUTTON = "settings_db_encryption_refresh_button"
    const val ROTATE_WRAPPING_KEY_BUTTON = "settings_rotate_wrapping_key_button"
    const val ROTATE_WRAPPING_KEY_CONFIRM_DIALOG = "settings_rotate_wrapping_key_confirm_dialog"
    const val ROTATE_WRAPPING_KEY_CONFIRM_BUTTON = "settings_rotate_wrapping_key_confirm_button"
    const val ROTATE_WRAPPING_KEY_DISMISS_BUTTON = "settings_rotate_wrapping_key_dismiss_button"
    const val REKEY_SQLCIPHER_BUTTON = "settings_rekey_sqlcipher_button"
    const val REKEY_SQLCIPHER_CONFIRM_DIALOG = "settings_rekey_sqlcipher_confirm_dialog"
    const val REKEY_SQLCIPHER_CONFIRM_BUTTON = "settings_rekey_sqlcipher_confirm_button"
    const val REKEY_SQLCIPHER_DISMISS_BUTTON = "settings_rekey_sqlcipher_dismiss_button"
    const val DB_ENCRYPTION_OPERATION_FEEDBACK = "settings_db_encryption_operation_feedback"
    const val DB_ENCRYPTION_PROGRESS_INDICATOR = "settings_db_encryption_progress_indicator"

    const val OTP_CLIPBOARD_AUTO_CLEAR_CARD = "settings_otp_clipboard_auto_clear_card"

    const val SMS_SIGNATURE_CARD = "settings_sms_signature_card"
    const val SMS_SIGNATURE_ENABLED_SWITCH = "settings_sms_signature_enabled_switch"
    const val SMS_GLOBAL_SIGNATURE_INPUT = "settings_sms_global_signature_input"
    const val SMS_GLOBAL_SIGNATURE_SAVE_BUTTON = "settings_sms_global_signature_save_button"
    const val SMS_SIGNATURE_DISCARD_DIALOG = "settings_sms_signature_discard_dialog"
    const val SMS_SIGNATURE_DISCARD_CONFIRM_BUTTON = "settings_sms_signature_discard_confirm_button"
    const val SMS_SIGNATURE_DISCARD_KEEP_BUTTON = "settings_sms_signature_discard_keep_button"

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
    var showRotateKeyConfirm by rememberSaveable { mutableStateOf(false) }
    var showRekeyDatabaseConfirm by rememberSaveable { mutableStateOf(false) }

    SettingsCardSurface(
        modifier = modifier.testTag(SettingsWaveAj1TestTags.DB_ENCRYPTION_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.align(Alignment.CenterVertically),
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
                        text = stringResource(R.string.settings_db_encryption_title),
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
                    Text(stringResource(R.string.settings_data_management_refresh_cta))
                }
            }

            val encryptionStateDesc =
                when {
                    encryptionState.isRecoveryMode ->
                        stringResource(R.string.settings_db_encryption_state_recovery)
                    encryptionState.isResetPendingRestart ->
                        stringResource(R.string.settings_db_encryption_state_reset_pending)
                    else ->
                        stringResource(R.string.settings_db_encryption_state_healthy)
                }

            Text(
                text =
                    encryptionState.statusLabel.ifBlank {
                        stringResource(R.string.settings_db_encryption_status_checking)
                    },
                modifier =
                    Modifier
                        .testTag(SettingsWaveAj1TestTags.DB_ENCRYPTION_STATUS)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                            stateDescription = encryptionStateDesc
                        },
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
                    text =
                        stringResource(
                            R.string.settings_db_encryption_key_id_format,
                            encryptionState.wrappingKeyAlias,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text = stringResource(R.string.settings_db_encryption_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedButton(
                onClick = { showRotateKeyConfirm = true },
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
                            stringResource(R.string.settings_db_encryption_rotating_cta)
                        } else {
                            stringResource(R.string.settings_db_encryption_rotate_cta)
                        },
                )
            }

            OutlinedButton(
                onClick = { showRekeyDatabaseConfirm = true },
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
                            stringResource(R.string.settings_db_encryption_rekeying_cta)
                        } else {
                            stringResource(R.string.settings_db_encryption_rekey_cta)
                        },
                )
            }

            DatabaseEncryptionOperationFeedback(encryptionState = encryptionState)
        }
    }

    DatabaseEncryptionConfirmDialogs(
        showRotateKeyConfirm = showRotateKeyConfirm,
        showRekeyDatabaseConfirm = showRekeyDatabaseConfirm,
        onDismissRotate = { showRotateKeyConfirm = false },
        onConfirmRotate = {
            showRotateKeyConfirm = false
            onRotateWrappingKeyClick()
        },
        onDismissRekey = { showRekeyDatabaseConfirm = false },
        onConfirmRekey = {
            showRekeyDatabaseConfirm = false
            onRekeyDatabaseClick()
        },
    )
}

@Composable
private fun DatabaseEncryptionOperationFeedback(encryptionState: DatabaseEncryptionUiState) {
    val isOperationRunning =
        encryptionState.operationStatus == DatabaseKeyOperationStatus.ROTATING_WRAPPING_KEY ||
            encryptionState.operationStatus == DatabaseKeyOperationStatus.REKEYING_DATABASE
    val feedbackMessage =
        encryptionState.operationMessage.ifBlank {
            when (encryptionState.operationStatus) {
                DatabaseKeyOperationStatus.ROTATING_WRAPPING_KEY ->
                    stringResource(R.string.settings_db_encryption_rotating_progress)
                DatabaseKeyOperationStatus.REKEYING_DATABASE ->
                    stringResource(R.string.settings_db_encryption_rekeying_progress)
                else -> ""
            }
        }
    if (!isOperationRunning && feedbackMessage.isBlank()) return
    val feedbackColor =
        when (encryptionState.operationStatus) {
            DatabaseKeyOperationStatus.ERROR -> MaterialTheme.colorScheme.error
            DatabaseKeyOperationStatus.SUCCESS -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (isOperationRunning) {
            AccessibleProgressIndicator(
                contentDescription = feedbackMessage,
                variant = AccessibleProgressIndicatorVariant.Circular,
                modifier =
                    Modifier
                        .size(18.dp)
                        .testTag(SettingsWaveAj1TestTags.DB_ENCRYPTION_PROGRESS_INDICATOR),
                strokeWidth = 2.dp,
            )
        }
        Text(
            text = feedbackMessage,
            modifier =
                Modifier
                    .weight(1f)
                    .testTag(SettingsWaveAj1TestTags.DB_ENCRYPTION_OPERATION_FEEDBACK)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = feedbackColor,
        )
    }
}

@Composable
@Suppress("LongParameterList")
private fun DatabaseEncryptionConfirmDialogs(
    showRotateKeyConfirm: Boolean,
    showRekeyDatabaseConfirm: Boolean,
    onDismissRotate: () -> Unit,
    onConfirmRotate: () -> Unit,
    onDismissRekey: () -> Unit,
    onConfirmRekey: () -> Unit,
) {
    if (showRotateKeyConfirm) {
        PrivateSmsAlertDialog(
            modifier = Modifier.testTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_CONFIRM_DIALOG),
            onDismissRequest = onDismissRotate,
            title = stringResource(R.string.settings_db_encryption_rotate_confirm_title),
            text = {
                Text(
                    text = stringResource(R.string.settings_db_encryption_rotate_confirm_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmRotate,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_CONFIRM_BUTTON),
                ) {
                    Text(stringResource(R.string.settings_db_encryption_rotate_confirm_cta))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissRotate,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_DISMISS_BUTTON),
                ) {
                    Text(stringResource(R.string.settings_dialog_cancel))
                }
            },
        )
    }

    if (showRekeyDatabaseConfirm) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.settings_db_encryption_rekey_confirm_title),
            impactSummary = stringResource(R.string.settings_db_encryption_rekey_confirm_body),
            confirmLabel = stringResource(R.string.settings_db_encryption_rekey_confirm_cta),
            cancelLabel = stringResource(R.string.settings_dialog_cancel),
            onConfirm = onConfirmRekey,
            onDismiss = onDismissRekey,
            dialogTestTag = SettingsWaveAj1TestTags.REKEY_SQLCIPHER_CONFIRM_DIALOG,
            confirmTestTag = SettingsWaveAj1TestTags.REKEY_SQLCIPHER_CONFIRM_BUTTON,
            dismissTestTag = SettingsWaveAj1TestTags.REKEY_SQLCIPHER_DISMISS_BUTTON,
        )
    }
}

@Composable
internal fun SettingsOtpClipboardAutoClearCard(
    selectedDelaySeconds: Int,
    onSelectDelaySeconds: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsCardSurface(
        modifier = modifier.testTag(SettingsWaveAj1TestTags.OTP_CLIPBOARD_AUTO_CLEAR_CARD),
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
                    text = stringResource(R.string.settings_otp_clipboard_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = stringResource(R.string.settings_otp_clipboard_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val context = LocalContext.current
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OtpClipboardAutoClearPreferencesStore.SUPPORTED_DELAY_OPTIONS_SECONDS.forEach { seconds ->
                    SettingsSelectablePill(
                        label = OtpClipboardAutoClearPreferencesStore.formatDelayLabel(context, seconds),
                        selected = selectedDelaySeconds == seconds,
                        onClick = { onSelectDelaySeconds(seconds) },
                        testTag = SettingsWaveAj1TestTags.otpClipboardAutoClearOption(seconds),
                    )
                }
            }
        }
    }
}

private val DirtySimIdsSaver: Saver<Set<Int>, Any> =
    listSaver(
        save = { it.toList() },
        restore = { it.toSet() },
    )

@Composable
@Suppress("LongParameterList")
internal fun SettingsSmsSignatureCard(
    isSignatureEnabled: Boolean,
    globalSignature: String,
    activeSims: List<ActiveSimSlot>,
    perSimSignatures: Map<Int, String>,
    onToggleSignatureEnabled: (Boolean) -> Unit,
    onSaveGlobalSignature: (String) -> Unit,
    onSavePerSimSignature: (subscriptionId: Int, signature: String) -> Unit,
    modifier: Modifier = Modifier,
    onUnsavedChangesChanged: (Boolean) -> Unit = {},
) {
    var globalDraft by rememberSaveable(globalSignature) { mutableStateOf(globalSignature) }
    var dirtySimIds by rememberSaveable(stateSaver = DirtySimIdsSaver) { mutableStateOf(emptySet<Int>()) }
    val isGlobalDirty = globalDraft != globalSignature
    val hasUnsavedChanges = isSignatureEnabled && (isGlobalDirty || dirtySimIds.isNotEmpty())

    LaunchedEffect(hasUnsavedChanges) {
        onUnsavedChangesChanged(hasUnsavedChanges)
    }
    DisposableEffect(Unit) {
        onDispose { onUnsavedChangesChanged(false) }
    }

    SettingsCardSurface(
        modifier = modifier.testTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsToggleRow(
                title = stringResource(R.string.settings_sms_signature_enable_label),
                subtitle = stringResource(R.string.settings_sms_signature_subtitle),
                checked = isSignatureEnabled,
                onCheckedChange = onToggleSignatureEnabled,
                modifier = Modifier.testTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_ENABLED_SWITCH),
            )

            if (isSignatureEnabled) {
                PrivateSmsLabeledTextField(
                    value = globalDraft,
                    onValueChange = { globalDraft = it },
                    label = stringResource(R.string.settings_sms_signature_global_label),
                    placeholder = stringResource(R.string.settings_sms_signature_global_placeholder),
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_INPUT),
                )

                PrivateSmsPrimaryButton(
                    onClick = { onSaveGlobalSignature(globalDraft) },
                    enabled = isGlobalDirty,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_SAVE_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.settings_sms_signature_save_global_cta))
                }

                if (activeSims.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        text = stringResource(R.string.settings_sms_signature_per_sim_header),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    activeSims.forEach { sim ->
                        val persistedSimSig = perSimSignatures[sim.subscriptionId].orEmpty()
                        key(sim.subscriptionId) {
                            PerSimSignatureEditorRow(
                                sim = sim,
                                persistedSignature = persistedSimSig,
                                onDirtyChanged = { isDirty ->
                                    dirtySimIds =
                                        if (isDirty) {
                                            dirtySimIds + sim.subscriptionId
                                        } else {
                                            dirtySimIds - sim.subscriptionId
                                        }
                                },
                                onSave = { updated -> onSavePerSimSignature(sim.subscriptionId, updated) },
                            )
                        }
                    }
                } else {
                    Text(
                        text = stringResource(R.string.settings_sms_signature_per_sim_empty_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PerSimSignatureEditorRow(
    sim: ActiveSimSlot,
    persistedSignature: String,
    onDirtyChanged: (Boolean) -> Unit,
    onSave: (String) -> Unit,
) {
    var draft by rememberSaveable(sim.subscriptionId, persistedSignature) { mutableStateOf(persistedSignature) }
    val isDirty = draft != persistedSignature
    LaunchedEffect(isDirty) {
        onDirtyChanged(isDirty)
    }
    DisposableEffect(sim.subscriptionId) {
        onDispose { onDirtyChanged(false) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PrivateSmsLabeledTextField(
            value = draft,
            onValueChange = { draft = it },
            label = stringResource(R.string.settings_sms_signature_per_sim_label, sim.chipLabel),
            placeholder = stringResource(R.string.settings_sms_signature_per_sim_placeholder, sim.chipLabel),
            singleLine = true,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(SettingsWaveAj1TestTags.smsSimSignatureInput(sim.subscriptionId)),
        )
        OutlinedButton(
            onClick = { onSave(draft) },
            enabled = isDirty,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(SettingsWaveAj1TestTags.smsSimSignatureSaveButton(sim.subscriptionId)),
            shape = CircleShape,
        ) {
            Text(stringResource(R.string.settings_sms_signature_per_sim_save_cta, sim.chipLabel))
        }
    }
}
