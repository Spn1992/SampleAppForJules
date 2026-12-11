package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager

enum class VaultPinSheetMode {
    ENTER,
    CREATE,
    CONFIRM,
}

/**
 * Inline Vault PIN setup and entry sheet matching the approved Stitch mockup
 * (`eaecdb59cc4e4a50ae9c8183eddf5b25`).
 *
 * Entered digits are held exclusively in fixed-size [CharArray] buffers and zeroized
 * immediately on submission, cancellation, or disposal.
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
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val initialMode = if (isPinConfigured) VaultPinSheetMode.ENTER else VaultPinSheetMode.CREATE
    var mode by remember(isPinConfigured) { mutableStateOf(initialMode) }
    val currentBuffer = remember { CharArray(VaultAuthSessionManager.MAX_PIN_LENGTH) }
    var currentLength by remember { mutableIntStateOf(0) }
    val pendingCreateBuffer = remember { CharArray(VaultAuthSessionManager.MAX_PIN_LENGTH) }
    var pendingCreateLength by remember { mutableIntStateOf(0) }
    var localError by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            SecretMemory.zeroize(currentBuffer)
            SecretMemory.zeroize(pendingCreateBuffer)
        }
    }

    val isThrottled = remainingThrottleSeconds > 0L
    val dotSlotCount = maxOf(6, currentLength).coerceAtMost(VaultAuthSessionManager.MAX_PIN_LENGTH)
    val titleText = when (mode) {
        VaultPinSheetMode.ENTER -> stringResource(R.string.vault_pin_sheet_title_enter)
        VaultPinSheetMode.CREATE -> stringResource(R.string.vault_pin_sheet_title_create)
        VaultPinSheetMode.CONFIRM -> stringResource(R.string.vault_pin_sheet_title_confirm)
    }
    val subtitleText = when (mode) {
        VaultPinSheetMode.ENTER -> null
        VaultPinSheetMode.CREATE -> stringResource(R.string.vault_pin_sheet_subtitle_create)
        VaultPinSheetMode.CONFIRM -> stringResource(R.string.vault_pin_sheet_subtitle_confirm)
    }
    val submitLabel = when (mode) {
        VaultPinSheetMode.ENTER -> stringResource(R.string.vault_pin_submit_unlock)
        VaultPinSheetMode.CREATE -> stringResource(R.string.vault_pin_submit_continue)
        VaultPinSheetMode.CONFIRM -> stringResource(R.string.vault_pin_submit_save)
    }

    val minLengthError = stringResource(R.string.vault_pin_error_min_length)
    val mismatchError = stringResource(R.string.vault_pin_error_mismatch)
    val throttledText = if (isThrottled) {
        stringResource(R.string.vault_pin_error_throttled_format, remainingThrottleSeconds)
    } else {
        null
    }
    val activeStatusMessage = throttledText ?: localError ?: errorMessage

    fun clearCurrentBuffer() {
        SecretMemory.zeroize(currentBuffer)
        currentLength = 0
    }

    fun clearPendingCreateBuffer() {
        SecretMemory.zeroize(pendingCreateBuffer)
        pendingCreateLength = 0
    }

    fun appendDigit(digit: Char) {
        if (isBusy || isThrottled) return
        if (currentLength < VaultAuthSessionManager.MAX_PIN_LENGTH) {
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
        if (currentLength < VaultAuthSessionManager.MIN_PIN_LENGTH) {
            localError = minLengthError
            return
        }
        when (mode) {
            VaultPinSheetMode.ENTER -> {
                val copy = currentBuffer.copyOf(currentLength)
                clearCurrentBuffer()
                onSubmitPinForUnlock(copy)
            }

            VaultPinSheetMode.CREATE -> {
                clearPendingCreateBuffer()
                currentBuffer.copyInto(pendingCreateBuffer, endIndex = currentLength)
                pendingCreateLength = currentLength
                clearCurrentBuffer()
                localError = null
                mode = VaultPinSheetMode.CONFIRM
            }

            VaultPinSheetMode.CONFIRM -> {
                val matches = currentLength == pendingCreateLength &&
                    (0 until currentLength).all { idx -> currentBuffer[idx] == pendingCreateBuffer[idx] }
                if (!matches) {
                    clearCurrentBuffer()
                    clearPendingCreateBuffer()
                    localError = mismatchError
                    mode = VaultPinSheetMode.CREATE
                } else {
                    val copy = currentBuffer.copyOf(currentLength)
                    clearCurrentBuffer()
                    clearPendingCreateBuffer()
                    localError = null
                    onConfigureNewPin(copy)
                }
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        color = extended.surfaceLowest,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier = modifier
            .fillMaxWidth()
            .testTag("vault_pin_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Sheet Header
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
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                IconButton(
                    onClick = {
                        clearCurrentBuffer()
                        clearPendingCreateBuffer()
                        onClose()
                    },
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("close_vault_pin_sheet_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.vault_pin_sheet_close_cd),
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
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                )
            } else {
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Circular PIN Indicator Dots
            val dotsDescription = stringResource(R.string.vault_pin_dots_cd, currentLength, dotSlotCount)
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = dotsDescription
                        liveRegion = LiveRegionMode.Polite
                    }
                    .testTag("vault_pin_dots"),
            ) {
                for (index in 0 until dotSlotCount) {
                    val filled = index < currentLength
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(
                                if (filled) extended.primaryContainerSolid else Color.Transparent,
                            )
                            .border(
                                width = if (filled) 0.dp else 2.dp,
                                color = if (filled) Color.Transparent else MaterialTheme.colorScheme.outlineVariant,
                                shape = CircleShape,
                            ),
                    )
                }
            }

            if (!activeStatusMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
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
            } else {
                Spacer(modifier = Modifier.height(12.dp))
            }

            // 3x4 Numeric Keypad
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .widthIn(max = 280.dp)
                    .fillMaxWidth(),
            ) {
                val digitRows = listOf(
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
                            PinKeypadDigitButton(
                                digit = digit,
                                enabled = !isBusy && !isThrottled,
                                onClick = { appendDigit(digit) },
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onRequestBiometricUnlock,
                        enabled = !isBusy,
                        modifier = Modifier
                            .size(56.dp)
                            .testTag("vault_pin_key_biometric"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Fingerprint,
                            contentDescription = stringResource(R.string.vault_pin_key_biometric_cd),
                            tint = extended.primaryContainerSolid,
                        )
                    }
                    PinKeypadDigitButton(
                        digit = '0',
                        enabled = !isBusy && !isThrottled,
                        onClick = { appendDigit('0') },
                    )
                    IconButton(
                        onClick = { backspace() },
                        enabled = !isBusy && currentLength > 0,
                        modifier = Modifier
                            .size(56.dp)
                            .testTag("vault_pin_key_backspace"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Backspace,
                            contentDescription = stringResource(R.string.vault_pin_key_backspace_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = { submit() },
                enabled = !isBusy && !isThrottled && currentLength >= VaultAuthSessionManager.MIN_PIN_LENGTH,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = extended.primaryContainerSolid,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("vault_pin_submit_btn"),
            ) {
                Text(
                    text = submitLabel,
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            if (mode == VaultPinSheetMode.ENTER) {
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(
                    onClick = onRequestDeviceLockRecovery,
                    enabled = !isBusy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("vault_pin_forgot_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.vault_pin_forgot_cta),
                        style = MaterialTheme.typography.labelLarge,
                        color = extended.primaryContainerSolid,
                    )
                }
            }
        }
    }
}

@Composable
private fun PinKeypadDigitButton(
    digit: Char,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = extended.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        modifier = Modifier
            .size(56.dp)
            .testTag("vault_pin_key_$digit"),
    ) {
        Text(
            text = digit.toString(),
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}
