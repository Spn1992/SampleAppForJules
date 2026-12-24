package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.LauncherIconPreview
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheet
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheetStrings
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.LauncherIconPreset

object VaultStealthTestTags {
    const val STEALTH_AND_DECOY_CARD = "vault_stealth_and_decoy_card"
    const val STEALTH_ENTRY_SWITCH = "vault_stealth_entry_switch"
    const val DECOY_PIN_CONFIGURE_BUTTON = "vault_decoy_pin_configure_button"
    const val DECOY_PIN_REMOVE_BUTTON = "vault_decoy_pin_remove_button"
    const val DECOY_PIN_SHEET = "vault_decoy_pin_sheet"
    const val ICON_DISGUISE_SECTION = "vault_icon_disguise_section"
    const val ICON_DISGUISE_CONFIRM_DIALOG = "vault_icon_disguise_confirm_dialog"
    const val ICON_DISGUISE_CONFIRM_BUTTON = "vault_icon_disguise_confirm_button"
    const val ICON_DISGUISE_CANCEL_BUTTON = "vault_icon_disguise_cancel_button"

    fun iconDisguiseOption(preset: LauncherIconPreset): String = "vault_icon_disguise_option_${preset.storageKey}"
}

@Composable
internal fun VaultStealthAndDecoyControlsCard(
    hideVaultEntryPoints: Boolean,
    isPinConfigured: Boolean,
    isDecoyPinConfigured: Boolean,
    onToggleHideVaultEntryPoints: (Boolean) -> Unit,
    onConfigureDecoyPinClick: () -> Unit,
    onRemoveDecoyPinClick: () -> Unit,
    modifier: Modifier = Modifier,
    selectedLauncherIconPreset: LauncherIconPreset = LauncherIconPreset.DEFAULT,
    onSelectLauncherIconPreset: (LauncherIconPreset) -> Unit = {},
) {
    val extended = LocalPrivateSmsExtendedColors.current
    var pendingIconPreset by remember { mutableStateOf<LauncherIconPreset?>(null) }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = extended.surfaceLowest,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(VaultStealthTestTags.STEALTH_AND_DECOY_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.vault_stealth_card_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            PrivateSmsToggleRow(
                title = stringResource(R.string.vault_stealth_toggle_title),
                subtitle = stringResource(R.string.vault_stealth_toggle_subtitle),
                checked = hideVaultEntryPoints,
                onCheckedChange = onToggleHideVaultEntryPoints,
                modifier = Modifier.testTag(VaultStealthTestTags.STEALTH_ENTRY_SWITCH),
            )
            HorizontalDivider(color = extended.cardBorder)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.vault_decoy_pin_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text =
                        stringResource(
                            when {
                                !isPinConfigured -> R.string.vault_decoy_pin_requires_primary_pin
                                isDecoyPinConfigured -> R.string.vault_decoy_pin_status_configured
                                else -> R.string.vault_decoy_pin_status_unconfigured
                            },
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onConfigureDecoyPinClick,
                        enabled = isPinConfigured,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(VaultStealthTestTags.DECOY_PIN_CONFIGURE_BUTTON),
                    ) {
                        Text(
                            text =
                                stringResource(
                                    if (isDecoyPinConfigured) {
                                        R.string.vault_decoy_pin_change_cta
                                    } else {
                                        R.string.vault_decoy_pin_setup_cta
                                    },
                                ),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    if (isDecoyPinConfigured) {
                        TextButton(
                            onClick = onRemoveDecoyPinClick,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(VaultStealthTestTags.DECOY_PIN_REMOVE_BUTTON),
                        ) {
                            Text(
                                text = stringResource(R.string.vault_decoy_pin_remove_cta),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = extended.cardBorder)
            AppIconDisguiseSelectorSection(
                selectedPreset = selectedLauncherIconPreset,
                onRequestSelectPreset = { candidate ->
                    if (candidate != selectedLauncherIconPreset) {
                        pendingIconPreset = candidate
                    }
                },
            )
        }
    }

    val confirmTarget = pendingIconPreset
    if (confirmTarget != null) {
        AppIconDisguiseConfirmDialog(
            targetPreset = confirmTarget,
            onDismiss = { pendingIconPreset = null },
            onConfirm = {
                pendingIconPreset = null
                onSelectLauncherIconPreset(confirmTarget)
            },
        )
    }
}

@Composable
private fun AppIconDisguiseSelectorSection(
    selectedPreset: LauncherIconPreset,
    onRequestSelectPreset: (LauncherIconPreset) -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(VaultStealthTestTags.ICON_DISGUISE_SECTION),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.vault_icon_disguise_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.vault_icon_disguise_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LauncherIconPreset.entries.forEach { preset ->
                val isSelected = preset == selectedPreset
                val label = launcherIconPresetLabel(preset)
                val optionContentDescription =
                    if (isSelected) {
                        stringResource(R.string.vault_icon_disguise_option_selected_cd_format, label)
                    } else {
                        stringResource(R.string.vault_icon_disguise_option_select_cd_format, label)
                    }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color =
                        if (isSelected) {
                            extended.selectedSurface.container
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                    border =
                        BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color =
                                if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    extended.cardBorder
                                },
                        ),
                    modifier =
                        Modifier
                            .widthIn(min = 136.dp)
                            .heightIn(min = 56.dp)
                            .clickable(
                                role = Role.RadioButton,
                                onClick = { onRequestSelectPreset(preset) },
                            ).semantics(mergeDescendants = true) {
                                role = Role.RadioButton
                                selected = isSelected
                                contentDescription = optionContentDescription
                            }.testTag(VaultStealthTestTags.iconDisguiseOption(preset)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        LauncherIconPreview(
                            preset = preset,
                            size = 36.dp,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                color =
                                    if (isSelected) {
                                        extended.selectedSurface.content
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                            )
                            if (isSelected) {
                                Text(
                                    text = stringResource(R.string.vault_icon_disguise_active_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = extended.selectedSurface.content,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppIconDisguiseConfirmDialog(
    targetPreset: LauncherIconPreset,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val presetLabel = launcherIconPresetLabel(targetPreset)
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.vault_icon_disguise_confirm_title_format, presetLabel),
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        modifier = Modifier.testTag(VaultStealthTestTags.ICON_DISGUISE_CONFIRM_DIALOG),
        text = {
            Text(
                text = stringResource(R.string.vault_icon_disguise_confirm_body_format, presetLabel),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.testTag(VaultStealthTestTags.ICON_DISGUISE_CONFIRM_BUTTON),
            ) {
                Text(text = stringResource(R.string.vault_icon_disguise_confirm_cta))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(VaultStealthTestTags.ICON_DISGUISE_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.vault_icon_disguise_cancel_cta))
            }
        },
    )
}

@Composable
private fun launcherIconPresetLabel(preset: LauncherIconPreset): String =
    when (preset) {
        LauncherIconPreset.DEFAULT -> stringResource(R.string.vault_icon_disguise_preset_default)
        LauncherIconPreset.CALCULATOR -> stringResource(R.string.vault_icon_disguise_preset_calculator)
        LauncherIconPreset.NOTES -> stringResource(R.string.vault_icon_disguise_preset_notes)
        LauncherIconPreset.WEATHER -> stringResource(R.string.vault_icon_disguise_preset_weather)
    }

@Composable
internal fun VaultDecoyPinSheet(
    errorMessage: String?,
    isBusy: Boolean,
    onClose: () -> Unit,
    onConfigureDecoyPin: (CharArray) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val dotsFormat = stringResource(R.string.vault_pin_dots_cd)
    SharedVaultPinSheet(
        isPinConfigured = false,
        remainingThrottleSeconds = 0L,
        errorMessage = errorMessage,
        isBusy = isBusy,
        onClose = onClose,
        onRequestBiometricUnlock = {},
        onRequestDeviceLockRecovery = {},
        onSubmitPinForUnlock = {},
        onConfigureNewPin = onConfigureDecoyPin,
        isBiometricAvailable = false,
        modifier = modifier.testTag(VaultStealthTestTags.DECOY_PIN_SHEET),
        strings =
            SharedVaultPinSheetStrings(
                titleEnter = stringResource(R.string.vault_decoy_pin_sheet_title_create),
                titleCreate = stringResource(R.string.vault_decoy_pin_sheet_title_create),
                titleConfirm = stringResource(R.string.vault_decoy_pin_sheet_title_confirm),
                subtitleCreate = stringResource(R.string.vault_decoy_pin_sheet_subtitle_create),
                subtitleConfirm = stringResource(R.string.vault_decoy_pin_sheet_subtitle_confirm),
                noDeviceScreenLockNotice = "",
                closeContentDescription = stringResource(R.string.vault_pin_sheet_close_cd),
                dotsDescriptionFormat = { current, total -> String.format(locale, dotsFormat, current, total) },
                biometricKeyContentDescription = stringResource(R.string.vault_pin_key_biometric_cd),
                backspaceContentDescription = stringResource(R.string.vault_pin_key_backspace_cd),
                submitUnlock = stringResource(R.string.vault_decoy_pin_submit_save),
                submitContinue = stringResource(R.string.vault_pin_submit_continue),
                submitSave = stringResource(R.string.vault_decoy_pin_submit_save),
                forgotPinCta = "",
                minLengthError = stringResource(R.string.vault_pin_error_min_length),
                mismatchError = stringResource(R.string.vault_pin_error_mismatch),
                throttledFormat = { seconds ->
                    val quantity = seconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    context.resources.getQuantityString(
                        R.plurals.vault_pin_error_throttled_seconds,
                        quantity,
                        seconds,
                    )
                },
            ),
    )
}

@Composable
internal fun RemoveDecoyPinConfirmDialogHost(
    isConfirmationVisible: Boolean,
    isVaultUnlocked: Boolean,
    isDecoyPinConfigured: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (!isConfirmationVisible || !isVaultUnlocked || !isDecoyPinConfigured) return
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.vault_decoy_pin_remove_confirm_title),
        impactSummary = stringResource(R.string.vault_decoy_pin_remove_confirm_body),
        confirmLabel = stringResource(R.string.vault_decoy_pin_remove_cta),
        onDismiss = onDismiss,
        onConfirm = onConfirm,
    )
}
