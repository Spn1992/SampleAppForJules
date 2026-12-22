package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheet
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheetStrings
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

object VaultStealthTestTags {
    const val STEALTH_AND_DECOY_CARD = "vault_stealth_and_decoy_card"
    const val STEALTH_ENTRY_SWITCH = "vault_stealth_entry_switch"
    const val DECOY_PIN_CONFIGURE_BUTTON = "vault_decoy_pin_configure_button"
    const val DECOY_PIN_REMOVE_BUTTON = "vault_decoy_pin_remove_button"
    const val DECOY_PIN_SHEET = "vault_decoy_pin_sheet"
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
) {
    val extended = LocalPrivateSmsExtendedColors.current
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
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.vault_stealth_toggle_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.vault_stealth_toggle_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = hideVaultEntryPoints,
                    onCheckedChange = onToggleHideVaultEntryPoints,
                    modifier = Modifier.testTag(VaultStealthTestTags.STEALTH_ENTRY_SWITCH),
                )
            }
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
        }
    }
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
