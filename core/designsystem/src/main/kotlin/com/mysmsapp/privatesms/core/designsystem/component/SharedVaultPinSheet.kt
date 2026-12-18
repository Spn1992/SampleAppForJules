package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dialpad
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.util.Arrays
import java.util.Locale

private const val SHARED_MIN_PIN_LENGTH = 4
private const val SHARED_MAX_PIN_LENGTH = 8

internal object VaultPinInputHelper {
    private val keyToDigitMap: Map<Key, Char> =
        mapOf(
            Key.Zero to '0',
            Key.One to '1',
            Key.Two to '2',
            Key.Three to '3',
            Key.Four to '4',
            Key.Five to '5',
            Key.Six to '6',
            Key.Seven to '7',
            Key.Eight to '8',
            Key.Nine to '9',
            Key.NumPad0 to '0',
            Key.NumPad1 to '1',
            Key.NumPad2 to '2',
            Key.NumPad3 to '3',
            Key.NumPad4 to '4',
            Key.NumPad5 to '5',
            Key.NumPad6 to '6',
            Key.NumPad7 to '7',
            Key.NumPad8 to '8',
            Key.NumPad9 to '9',
        )

    fun isValidPinPrefix(text: CharSequence): Boolean {
        if (text.length > SHARED_MAX_PIN_LENGTH) return false
        for (i in 0 until text.length) {
            if (text[i] !in '0'..'9') return false
        }
        return true
    }

    fun isValidSubmittedPin(text: CharSequence): Boolean =
        text.length in SHARED_MIN_PIN_LENGTH..SHARED_MAX_PIN_LENGTH && isValidPinPrefix(text)

    fun copyDigitsIntoBuffer(
        source: CharSequence,
        destination: CharArray,
    ): Int {
        Arrays.fill(destination, '\u0000')
        val count = minOf(source.length, destination.size)
        for (i in 0 until count) {
            destination[i] = source[i]
        }
        return count
    }

    fun mapHardwareKeyToDigit(key: Key): Char? = keyToDigitMap[key]

    fun isHardwareEnterKey(key: Key): Boolean = key == Key.Enter || key == Key.NumPadEnter
}

enum class SharedVaultPinSheetMode {
    ENTER,
    CREATE,
    CONFIRM,
}

data class SharedVaultPinSheetStrings(
    val titleEnter: String = "Enter Vault PIN",
    val titleCreate: String = "Create Vault PIN",
    val titleConfirm: String = "Confirm Vault PIN",
    val subtitleEnter: String? = null,
    val subtitleCreate: String =
        "Choose a 4 to 8 digit PIN to unlock App Lock and Private Vault when biometrics are unavailable.",
    val subtitleConfirm: String = "Re-enter your new Vault PIN to confirm.",
    val noDeviceScreenLockNotice: String =
        "No device screen lock detected. Save this PIN in a password manager, because forgotten-PIN recovery requires a device screen lock.",
    val closeContentDescription: String = "Close PIN sheet",
    val dotsDescriptionFormat: (Int, Int) -> String = { current, total ->
        "PIN entry: $current of $total digits entered"
    },
    val biometricKeyContentDescription: String = "Use biometrics",
    val backspaceContentDescription: String = "Backspace",
    val submitUnlock: String = "Unlock",
    val submitContinue: String = "Continue",
    val submitSave: String = "Save Vault PIN",
    val forgotPinCta: String = "Forgot PIN? Verify with device lock",
    val minLengthError: String = "Enter at least 4 digits.",
    val mismatchError: String = "PINs do not match. Try again.",
    val throttledFormat: (Long) -> String = { seconds ->
        "Too many failed attempts. Try again in $seconds seconds."
    },
    val useKeyboardOrPasswordManagerCta: String = "Use keyboard or password manager",
    val useNumericKeypadCta: String = "Use numeric keypad",
    val securePinFieldLabel: String = "Vault PIN (4–8 digits)",
    val securePinFieldPlaceholder: String = "Paste or type 4–8 digits",
    val invalidDigitsError: String = "Enter 4 to 8 digits (0–9 only).",
)

/**
 * Resolves default localized [SharedVaultPinSheetStrings] from `:core:designsystem` resources.
 */
@Composable
fun defaultSharedVaultPinSheetStrings(): SharedVaultPinSheetStrings {
    val dotsFormat = stringResource(R.string.vault_pin_dots_cd_format)
    val throttledFormat = stringResource(R.string.vault_pin_error_throttled_format)
    return SharedVaultPinSheetStrings(
        titleEnter = stringResource(R.string.vault_pin_title_enter),
        titleCreate = stringResource(R.string.vault_pin_title_create),
        titleConfirm = stringResource(R.string.vault_pin_title_confirm),
        subtitleEnter = null,
        subtitleCreate = stringResource(R.string.vault_pin_subtitle_create),
        subtitleConfirm = stringResource(R.string.vault_pin_subtitle_confirm),
        noDeviceScreenLockNotice = stringResource(R.string.vault_pin_no_screen_lock_notice),
        closeContentDescription = stringResource(R.string.vault_pin_close_cd),
        dotsDescriptionFormat = { current, total ->
            String.format(Locale.getDefault(), dotsFormat, current, total)
        },
        biometricKeyContentDescription = stringResource(R.string.vault_pin_biometric_key_cd),
        backspaceContentDescription = stringResource(R.string.vault_pin_backspace_cd),
        submitUnlock = stringResource(R.string.vault_pin_submit_unlock),
        submitContinue = stringResource(R.string.vault_pin_submit_continue),
        submitSave = stringResource(R.string.vault_pin_submit_save),
        forgotPinCta = stringResource(R.string.vault_pin_forgot_cta),
        minLengthError = stringResource(R.string.vault_pin_error_min_length),
        mismatchError = stringResource(R.string.vault_pin_error_mismatch),
        throttledFormat = { seconds ->
            String.format(Locale.getDefault(), throttledFormat, seconds)
        },
        useKeyboardOrPasswordManagerCta = stringResource(R.string.vault_pin_use_keyboard_paste_cta),
        useNumericKeypadCta = stringResource(R.string.vault_pin_use_keypad_cta),
        securePinFieldLabel = stringResource(R.string.vault_pin_text_field_label),
        securePinFieldPlaceholder = stringResource(R.string.vault_pin_text_field_placeholder),
        invalidDigitsError = stringResource(R.string.vault_pin_error_invalid_digits),
    )
}

/**
 * Reusable Vault PIN setup and entry sheet shared across Private Vault, Finance Passbook,
 * Backup Recovery Key, and Whole-App Lock.
 *
 * Supports numeric keypad entry, hardware keyboard digits/Backspace/Enter, and a toggleable
 * secure text input (`OutlinedSecureTextField`) with paste and Android Autofill support.
 * Entered digits are held in fixed-size [CharArray] buffers and transient text field state
 * is cleared immediately on submission, mode transition, cancellation, back press, or disposal.
 */
@Suppress("CyclomaticComplexMethod")
@Composable
fun SharedVaultPinSheet(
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
    strings: SharedVaultPinSheetStrings = defaultSharedVaultPinSheetStrings(),
    scrollable: Boolean = true,
    handleBackPress: Boolean = true,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val initialMode = if (isPinConfigured) SharedVaultPinSheetMode.ENTER else SharedVaultPinSheetMode.CREATE
    var mode by remember(isPinConfigured) { mutableStateOf(initialMode) }
    val scrollState = rememberScrollState()
    var useTextInputMode by remember { mutableStateOf(false) }
    val secureTextFieldState = rememberTextFieldState()
    val currentBuffer = remember { CharArray(SHARED_MAX_PIN_LENGTH) }
    var currentLength by remember { mutableIntStateOf(0) }
    val pendingCreateBuffer = remember { CharArray(SHARED_MAX_PIN_LENGTH) }
    var pendingCreateLength by remember { mutableIntStateOf(0) }
    var localError by remember { mutableStateOf<String?>(null) }

    fun clearCurrentBuffer() {
        Arrays.fill(currentBuffer, '\u0000')
        currentLength = 0
    }

    fun clearPendingCreateBuffer() {
        Arrays.fill(pendingCreateBuffer, '\u0000')
        pendingCreateLength = 0
    }

    fun clearTransientInput() {
        clearCurrentBuffer()
        secureTextFieldState.clearText()
    }

    DisposableEffect(Unit) {
        onDispose {
            clearTransientInput()
            clearPendingCreateBuffer()
        }
    }

    LaunchedEffect(mode) {
        scrollState.scrollTo(0)
    }

    LaunchedEffect(useTextInputMode, secureTextFieldState.text) {
        if (!useTextInputMode) return@LaunchedEffect
        val rawText = secureTextFieldState.text
        when {
            rawText.isEmpty() -> {
                clearCurrentBuffer()
                if (localError != strings.mismatchError) {
                    localError = null
                }
            }

            VaultPinInputHelper.isValidPinPrefix(rawText) -> {
                currentLength = VaultPinInputHelper.copyDigitsIntoBuffer(rawText, currentBuffer)
                localError = null
            }

            else -> {
                clearCurrentBuffer()
                localError = strings.invalidDigitsError
            }
        }
    }

    val isThrottled = remainingThrottleSeconds > 0L
    val dotSlotCount = maxOf(6, currentLength).coerceAtMost(SHARED_MAX_PIN_LENGTH)
    val titleText =
        when (mode) {
            SharedVaultPinSheetMode.ENTER -> strings.titleEnter
            SharedVaultPinSheetMode.CREATE -> strings.titleCreate
            SharedVaultPinSheetMode.CONFIRM -> strings.titleConfirm
        }
    val subtitleText =
        when (mode) {
            SharedVaultPinSheetMode.ENTER -> strings.subtitleEnter
            SharedVaultPinSheetMode.CREATE -> strings.subtitleCreate
            SharedVaultPinSheetMode.CONFIRM -> strings.subtitleConfirm
        }
    val submitLabel =
        when (mode) {
            SharedVaultPinSheetMode.ENTER -> strings.submitUnlock
            SharedVaultPinSheetMode.CREATE -> strings.submitContinue
            SharedVaultPinSheetMode.CONFIRM -> strings.submitSave
        }

    val throttledText = if (isThrottled) strings.throttledFormat(remainingThrottleSeconds) else null
    val activeStatusMessage = throttledText ?: localError ?: errorMessage

    SheetBackPressEffect(enabled = handleBackPress) {
        clearTransientInput()
        clearPendingCreateBuffer()
        onClose()
    }

    fun appendDigit(digit: Char) {
        if (isBusy || isThrottled) return
        if (currentLength < SHARED_MAX_PIN_LENGTH) {
            currentBuffer[currentLength] = digit
            currentLength += 1
            localError = null
        }
    }

    fun backspace() {
        if (isBusy) return
        if (currentLength > 0) {
            currentLength -= 1
            currentBuffer[currentLength] = '\u0000'
            localError = null
        }
    }

    fun submit() {
        if (isBusy || isThrottled) return
        if (useTextInputMode) {
            val rawText = secureTextFieldState.text
            if (!VaultPinInputHelper.isValidPinPrefix(rawText)) {
                clearCurrentBuffer()
                localError = strings.invalidDigitsError
                return
            }
            currentLength = VaultPinInputHelper.copyDigitsIntoBuffer(rawText, currentBuffer)
        }
        if (currentLength < SHARED_MIN_PIN_LENGTH) {
            localError = strings.minLengthError
            return
        }
        when (mode) {
            SharedVaultPinSheetMode.ENTER -> {
                val copy = currentBuffer.copyOf(currentLength)
                clearTransientInput()
                onSubmitPinForUnlock(copy)
            }

            SharedVaultPinSheetMode.CREATE -> {
                clearPendingCreateBuffer()
                currentBuffer.copyInto(pendingCreateBuffer, endIndex = currentLength)
                pendingCreateLength = currentLength
                clearTransientInput()
                localError = null
                mode = SharedVaultPinSheetMode.CONFIRM
            }

            SharedVaultPinSheetMode.CONFIRM -> {
                val matches =
                    currentLength == pendingCreateLength &&
                        (0 until currentLength).all { idx -> currentBuffer[idx] == pendingCreateBuffer[idx] }
                if (!matches) {
                    clearTransientInput()
                    clearPendingCreateBuffer()
                    localError = strings.mismatchError
                    mode = SharedVaultPinSheetMode.CREATE
                } else {
                    val copy = currentBuffer.copyOf(currentLength)
                    clearTransientInput()
                    clearPendingCreateBuffer()
                    localError = null
                    onConfigureNewPin(copy)
                }
            }
        }
    }

    Surface(
        shape =
            MaterialTheme.shapes.extraLarge.copy(
                bottomStart = CornerSize(0.dp),
                bottomEnd = CornerSize(0.dp),
            ),
        color = extended.surfaceLowest,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("vault_pin_sheet")
                .onKeyEvent { event ->
                    if (useTextInputMode || event.type != KeyEventType.KeyDown || isBusy) {
                        false
                    } else {
                        val digit = VaultPinInputHelper.mapHardwareKeyToDigit(event.key)
                        when {
                            digit != null -> {
                                appendDigit(digit)
                                true
                            }

                            event.key == Key.Backspace -> {
                                backspace()
                                true
                            }

                            VaultPinInputHelper.isHardwareEnterKey(event.key) -> {
                                submit()
                                true
                            }

                            else -> false
                        }
                    }
                }.focusable(),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val contentModifier =
                Modifier
                    .fillMaxWidth()
                    .let { base ->
                        if (scrollable && constraints.hasBoundedHeight) {
                            base.verticalScroll(scrollState)
                        } else {
                            base
                        }
                    }.imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 16.dp)
            Column(
                modifier = contentModifier,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Spacer(modifier = Modifier.size(48.dp))
                    Text(
                        text = titleText,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        modifier =
                            Modifier
                                .weight(1f)
                                .semantics { heading() },
                    )
                    IconButton(
                        onClick = {
                            clearTransientInput()
                            clearPendingCreateBuffer()
                            onClose()
                        },
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("close_vault_pin_sheet_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = strings.closeContentDescription,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (subtitleText != null) {
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier =
                            Modifier
                                .padding(horizontal = 12.dp)
                                .padding(bottom = 12.dp),
                    )
                } else {
                    Spacer(modifier = Modifier.height(8.dp))
                }

                val dotsDescription = strings.dotsDescriptionFormat(currentLength, dotSlotCount)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .padding(vertical = 10.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = dotsDescription
                                liveRegion = LiveRegionMode.Polite
                            }.testTag("vault_pin_dots"),
                ) {
                    for (index in 0 until dotSlotCount) {
                        val filled = index < currentLength
                        Box(
                            modifier =
                                Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (filled) extended.accentForeground else Color.Transparent,
                                    ).border(
                                        width = if (filled) 0.dp else 2.dp,
                                        color = if (filled) Color.Transparent else extended.controlBorder,
                                        shape = CircleShape,
                                    ),
                        )
                    }
                }

                PrivateSmsAccentTextButton(
                    onClick = {
                        clearTransientInput()
                        localError = null
                        useTextInputMode = !useTextInputMode
                    },
                    enabled = !isBusy,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("vault_pin_input_mode_toggle_btn"),
                ) {
                    Icon(
                        imageVector =
                            if (useTextInputMode) {
                                Icons.Outlined.Dialpad
                            } else {
                                Icons.Outlined.Keyboard
                            },
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text =
                            if (useTextInputMode) {
                                strings.useNumericKeypadCta
                            } else {
                                strings.useKeyboardOrPasswordManagerCta
                            },
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                val showNoScreenLockNotice =
                    !isBiometricAvailable &&
                        (mode == SharedVaultPinSheetMode.CREATE || mode == SharedVaultPinSheetMode.CONFIRM) &&
                        strings.noDeviceScreenLockNotice.isNotBlank()
                if (showNoScreenLockNotice) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("vault_pin_no_screen_lock_notice"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = strings.noDeviceScreenLockNotice,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }

                if (!activeStatusMessage.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("vault_pin_status_message"),
                    ) {
                        Text(
                            text = activeStatusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                } else if (!showNoScreenLockNotice) {
                    Spacer(modifier = Modifier.height(12.dp))
                } else {
                    Spacer(modifier = Modifier.height(8.dp))
                }

                if (useTextInputMode) {
                    SharedVaultPinSecureInputSection(
                        state = secureTextFieldState,
                        mode = mode,
                        enabled = !isBusy && !isThrottled,
                        isError = !activeStatusMessage.isNullOrBlank(),
                        strings = strings,
                        onSubmit = { submit() },
                    )
                } else {
                    SharedVaultPinKeypadSection(
                        enabled = !isBusy && !isThrottled,
                        isBusy = isBusy,
                        isBiometricAvailable = isBiometricAvailable,
                        canBackspace = currentLength > 0,
                        strings = strings,
                        onDigitClick = { appendDigit(it) },
                        onBiometricClick = onRequestBiometricUnlock,
                        onBackspaceClick = { backspace() },
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                PrivateSmsPrimaryButton(
                    onClick = { submit() },
                    enabled = !isBusy && !isThrottled && currentLength >= SHARED_MIN_PIN_LENGTH,
                    shape = RoundedCornerShape(12.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("vault_pin_submit_btn"),
                ) {
                    Text(
                        text = submitLabel,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                if (mode == SharedVaultPinSheetMode.ENTER && isBiometricAvailable) {
                    Spacer(modifier = Modifier.height(6.dp))
                    PrivateSmsAccentTextButton(
                        onClick = onRequestDeviceLockRecovery,
                        enabled = !isBusy,
                        modifier =
                            Modifier
                                .testTag("vault_pin_forgot_btn"),
                    ) {
                        Text(
                            text = strings.forgotPinCta,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun SharedVaultPinSecureInputSection(
    state: TextFieldState,
    mode: SharedVaultPinSheetMode,
    enabled: Boolean,
    isError: Boolean,
    strings: SharedVaultPinSheetStrings,
    onSubmit: () -> Unit,
) {
    val autofillContentType =
        if (mode == SharedVaultPinSheetMode.ENTER) {
            ContentType.Password
        } else {
            ContentType.NewPassword
        }
    OutlinedSecureTextField(
        state = state,
        enabled = enabled,
        isError = isError,
        label = { Text(strings.securePinFieldLabel) },
        placeholder = { Text(strings.securePinFieldPlaceholder) },
        textObfuscationMode = TextObfuscationMode.Hidden,
        keyboardOptions =
            KeyboardOptions(
                keyboardType = KeyboardType.NumberPassword,
                imeAction = ImeAction.Done,
            ),
        onKeyboardAction = { onSubmit() },
        shape = RoundedCornerShape(12.dp),
        colors = PrivateSmsTextFieldDefaults.outlinedColors(),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("vault_pin_secure_text_field")
                .semantics {
                    contentType = autofillContentType
                },
    )
}

@Suppress("LongParameterList")
@Composable
private fun SharedVaultPinKeypadSection(
    enabled: Boolean,
    isBusy: Boolean,
    isBiometricAvailable: Boolean,
    canBackspace: Boolean,
    strings: SharedVaultPinSheetStrings,
    onDigitClick: (Char) -> Unit,
    onBiometricClick: () -> Unit,
    onBackspaceClick: () -> Unit,
) {
    val keypadMaxWidth = (280f * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            Modifier
                .widthIn(max = keypadMaxWidth)
                .fillMaxWidth(),
    ) {
        val digitRows =
            listOf(
                listOf('1', '2', '3'),
                listOf('4', '5', '6'),
                listOf('7', '8', '9'),
            )
        digitRows.forEach { rowDigits ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                rowDigits.forEach { digit ->
                    SharedPinKeypadDigitButton(
                        digit = digit,
                        enabled = enabled,
                        onClick = { onDigitClick(digit) },
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isBiometricAvailable) {
                IconButton(
                    onClick = onBiometricClick,
                    enabled = !isBusy,
                    modifier =
                        Modifier
                            .size(56.dp)
                            .testTag("vault_pin_key_biometric"),
                ) {
                    PrivateSmsAccentIcon(
                        imageVector = Icons.Outlined.Fingerprint,
                        contentDescription = strings.biometricKeyContentDescription,
                    )
                }
            } else {
                Spacer(modifier = Modifier.size(56.dp))
            }
            SharedPinKeypadDigitButton(
                digit = '0',
                enabled = enabled,
                onClick = { onDigitClick('0') },
            )
            IconButton(
                onClick = onBackspaceClick,
                enabled = !isBusy && canBackspace,
                modifier =
                    Modifier
                        .size(56.dp)
                        .testTag("vault_pin_key_backspace"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Backspace,
                    contentDescription = strings.backspaceContentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Modal-hosted variant of [SharedVaultPinSheet] rendered inside [MySmsModalBottomSheet]
 * with [SecureFlagPolicy.SecureOn] by default so PIN entry stays protected against screenshots
 * and background focus leakage.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharedVaultPinModalSheet(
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
    strings: SharedVaultPinSheetStrings = defaultSharedVaultPinSheetStrings(),
    scrollable: Boolean = true,
    allowScrimDismiss: Boolean = true,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.SecureOn,
    modalTestTag: String? = null,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onClose,
        allowScrimDismiss = allowScrimDismiss,
        testTag = modalTestTag,
        containerColor = Color.Transparent,
        dragHandle = null,
        securePolicy = securePolicy,
    ) {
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
            strings = strings,
            scrollable = scrollable,
            handleBackPress = false,
        )
    }
}

@Composable
private fun SharedPinKeypadDigitButton(
    digit: Char,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(percent = 50),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        colors =
            ButtonDefaults.buttonColors(
                containerColor = extended.surfaceContainerLow,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
        modifier =
            Modifier
                .defaultMinSize(minWidth = 56.dp, minHeight = 56.dp)
                .testTag("vault_pin_key_$digit"),
    ) {
        Text(
            text = digit.toString(),
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

@Composable
internal fun SheetBackPressEffect(
    enabled: Boolean,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val currentOnBack by rememberUpdatedState(onBack)
    DisposableEffect(context, enabled) {
        val owner = context.findOnBackPressedDispatcherOwner()
        if (!enabled || owner == null) {
            return@DisposableEffect onDispose {}
        }
        val callback =
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    currentOnBack()
                }
            }
        owner.onBackPressedDispatcher.addCallback(callback)
        onDispose {
            callback.remove()
        }
    }
}

private tailrec fun Context.findOnBackPressedDispatcherOwner(): OnBackPressedDispatcherOwner? =
    when (this) {
        is OnBackPressedDispatcherOwner -> this
        is ContextWrapper -> baseContext.findOnBackPressedDispatcherOwner()
        else -> null
    }
