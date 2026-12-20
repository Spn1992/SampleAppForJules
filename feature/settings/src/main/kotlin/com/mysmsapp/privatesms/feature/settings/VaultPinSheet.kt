package com.mysmsapp.privatesms.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheet
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheetStrings

/**
 * Inline Vault PIN setup and entry sheet delegating to [SharedVaultPinSheet] with
 * localized `:feature:settings` string resources.
 */
@Composable
fun VaultPinSheet(
    isPinConfigured: Boolean,
    remainingThrottleSeconds: Long,
    errorMessage: String?,
    isBusy: Boolean,
    onClose: () -> Unit,
    onRequestBiometricUnlock: () -> Unit,
    onRequestDeviceLockRecovery: () -> Unit,
    onSubmitPinForUnlock: (CharArray) -> Unit,
    onConfigureNewPin: (CharArray) -> Unit,
    modifier: Modifier = Modifier,
    isBiometricAvailable: Boolean = true,
    scrollable: Boolean = true,
    handleBackPress: Boolean = true,
) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val titleEnter = stringResource(R.string.vault_pin_sheet_title_enter)
    val titleCreate = stringResource(R.string.vault_pin_sheet_title_create)
    val titleConfirm = stringResource(R.string.vault_pin_sheet_title_confirm)
    val subtitleCreate = stringResource(R.string.vault_pin_sheet_subtitle_create)
    val subtitleConfirm = stringResource(R.string.vault_pin_sheet_subtitle_confirm)
    val noDeviceScreenLockNotice = stringResource(R.string.vault_pin_no_screen_lock_notice)
    val closeCd = stringResource(R.string.vault_pin_sheet_close_cd)
    val biometricCd = stringResource(R.string.vault_pin_key_biometric_cd)
    val backspaceCd = stringResource(R.string.vault_pin_key_backspace_cd)
    val submitUnlock = stringResource(R.string.vault_pin_submit_unlock)
    val submitContinue = stringResource(R.string.vault_pin_submit_continue)
    val submitSave = stringResource(R.string.vault_pin_submit_save)
    val forgotCta = stringResource(R.string.vault_pin_forgot_cta)
    val minLengthError = stringResource(R.string.vault_pin_error_min_length)
    val mismatchError = stringResource(R.string.vault_pin_error_mismatch)
    val dotsFormat = stringResource(R.string.vault_pin_dots_cd)

    SharedVaultPinSheet(
        isPinConfigured = isPinConfigured,
        remainingThrottleSeconds = remainingThrottleSeconds,
        errorMessage = errorMessage,
        isBusy = isBusy,
        onClose = onClose,
        onRequestBiometricUnlock = onRequestBiometricUnlock,
        onRequestDeviceLockRecovery = onRequestDeviceLockRecovery,
        onSubmitPinForUnlock = onSubmitPinForUnlock,
        onConfigureNewPin = onConfigureNewPin,
        modifier = modifier,
        isBiometricAvailable = isBiometricAvailable,
        scrollable = scrollable,
        handleBackPress = handleBackPress,
        strings =
            SharedVaultPinSheetStrings(
                titleEnter = titleEnter,
                titleCreate = titleCreate,
                titleConfirm = titleConfirm,
                subtitleCreate = subtitleCreate,
                subtitleConfirm = subtitleConfirm,
                noDeviceScreenLockNotice = noDeviceScreenLockNotice,
                closeContentDescription = closeCd,
                dotsDescriptionFormat = { current, total -> String.format(locale, dotsFormat, current, total) },
                biometricKeyContentDescription = biometricCd,
                backspaceContentDescription = backspaceCd,
                submitUnlock = submitUnlock,
                submitContinue = submitContinue,
                submitSave = submitSave,
                forgotPinCta = forgotCta,
                minLengthError = minLengthError,
                mismatchError = mismatchError,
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
