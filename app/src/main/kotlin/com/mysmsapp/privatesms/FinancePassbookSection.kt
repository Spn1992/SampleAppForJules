package com.mysmsapp.privatesms

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheet
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheetStrings
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.feature.finance.PassbookScreen
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil

internal enum class PassbookAuthMode {
    ENABLE_LOCK,
    UNLOCK,
    DISABLE_LOCK,
    RECOVER_PIN,
}

private val FinancePinSheetStrings =
    SharedVaultPinSheetStrings(
        titleEnter = "Enter Finance PIN",
        titleCreate = "Create Finance PIN",
        titleConfirm = "Confirm Finance PIN",
        subtitleCreate = "Choose a 4 to 8 digit PIN dedicated to Finance Passbook.",
        subtitleConfirm = "Re-enter your new Finance PIN to confirm.",
        submitSave = "Save Finance PIN",
        forgotPinCta = "Forgot Finance PIN? Verify with device lock",
    )

internal data class PassbookBiometricOutcome(
    val biometricSucceeded: Boolean = false,
    val openPinSheetMode: PassbookAuthMode? = null,
    val pinError: String? = null,
    val authFeedback: String? = null,
)

internal fun resolvePassbookBiometricOutcome(
    mode: PassbookAuthMode,
    result: VaultBiometricAuthResult,
    isPinConfigured: Boolean,
): PassbookBiometricOutcome =
    when (result) {
        VaultBiometricAuthResult.Succeeded -> PassbookBiometricOutcome(biometricSucceeded = true)
        VaultBiometricAuthResult.Cancelled -> resolveCancelledOutcome(mode, isPinConfigured)
        VaultBiometricAuthResult.Unavailable -> resolveUnavailableOutcome(mode, isPinConfigured)
        is VaultBiometricAuthResult.Failed -> resolveFailedOutcome(mode, isPinConfigured)
    }

private fun resolveCancelledOutcome(
    mode: PassbookAuthMode,
    isPinConfigured: Boolean,
): PassbookBiometricOutcome =
    when (mode) {
        PassbookAuthMode.ENABLE_LOCK ->
            PassbookBiometricOutcome(
                openPinSheetMode = PassbookAuthMode.ENABLE_LOCK,
            )
        PassbookAuthMode.RECOVER_PIN ->
            PassbookBiometricOutcome(
                pinError = "Device lock verification cancelled. Try again.",
            )
        PassbookAuthMode.DISABLE_LOCK ->
            if (isPinConfigured) {
                PassbookBiometricOutcome(
                    openPinSheetMode = mode,
                    pinError = "Biometric verification cancelled. Enter your Finance PIN to disable Passbook lock.",
                )
            } else {
                PassbookBiometricOutcome(
                    authFeedback = "Biometric verification cancelled. Try again or use your Finance PIN.",
                )
            }
        PassbookAuthMode.UNLOCK ->
            PassbookBiometricOutcome(
                authFeedback = "Biometric verification cancelled. Try again or use your Finance PIN.",
            )
    }

private fun resolveUnavailableOutcome(
    mode: PassbookAuthMode,
    isPinConfigured: Boolean,
): PassbookBiometricOutcome =
    when (mode) {
        PassbookAuthMode.ENABLE_LOCK ->
            PassbookBiometricOutcome(
                openPinSheetMode = PassbookAuthMode.ENABLE_LOCK,
            )
        PassbookAuthMode.RECOVER_PIN ->
            PassbookBiometricOutcome(
                pinError = "Device lock unavailable on this device.",
            )
        PassbookAuthMode.UNLOCK,
        PassbookAuthMode.DISABLE_LOCK,
        ->
            if (isPinConfigured) {
                PassbookBiometricOutcome(
                    openPinSheetMode = mode,
                    pinError = "Biometrics unavailable. Enter your Finance PIN.",
                )
            } else {
                PassbookBiometricOutcome(
                    authFeedback = "Biometrics unavailable on this device.",
                )
            }
    }

private fun resolveFailedOutcome(
    mode: PassbookAuthMode,
    isPinConfigured: Boolean,
): PassbookBiometricOutcome =
    when (mode) {
        PassbookAuthMode.ENABLE_LOCK ->
            PassbookBiometricOutcome(
                openPinSheetMode = PassbookAuthMode.ENABLE_LOCK,
                pinError = "Biometrics failed. Set a Finance PIN instead.",
            )
        PassbookAuthMode.RECOVER_PIN ->
            PassbookBiometricOutcome(
                pinError = "Device lock verification failed. Try again.",
            )
        PassbookAuthMode.DISABLE_LOCK ->
            if (isPinConfigured) {
                PassbookBiometricOutcome(
                    openPinSheetMode = mode,
                    pinError = "Biometric verification failed. Enter your Finance PIN to disable Passbook lock.",
                )
            } else {
                PassbookBiometricOutcome(
                    authFeedback = "Biometric verification failed. Try again or use your Finance PIN.",
                )
            }
        PassbookAuthMode.UNLOCK ->
            PassbookBiometricOutcome(
                authFeedback = "Biometric verification failed. Try again or use your Finance PIN.",
            )
    }

private fun passbookBiometricPromptRequest(
    mode: PassbookAuthMode,
    isFinancePinConfigured: Boolean,
): VaultBiometricPromptRequest {
    val title =
        when (mode) {
            PassbookAuthMode.ENABLE_LOCK -> "Enable Finance Passbook Lock"
            PassbookAuthMode.UNLOCK -> "Unlock Finance Passbook"
            PassbookAuthMode.DISABLE_LOCK -> "Disable Finance Passbook Lock"
            PassbookAuthMode.RECOVER_PIN -> "Reset Finance PIN"
        }
    val subtitle =
        when (mode) {
            PassbookAuthMode.ENABLE_LOCK -> "Confirm biometrics or set a Finance PIN to protect balances"
            PassbookAuthMode.UNLOCK -> "Verify your identity to view balances and transactions"
            PassbookAuthMode.DISABLE_LOCK -> "Verify your identity to turn off Passbook lock"
            PassbookAuthMode.RECOVER_PIN -> "Verify your device screen lock to set a new Finance PIN"
        }
    val negativeButtonText =
        when (mode) {
            PassbookAuthMode.ENABLE_LOCK -> "Set Finance PIN"
            PassbookAuthMode.RECOVER_PIN -> "Cancel"
            PassbookAuthMode.UNLOCK,
            PassbookAuthMode.DISABLE_LOCK,
            -> if (isFinancePinConfigured) "Use Finance PIN" else "Cancel"
        }
    return VaultBiometricPromptRequest(
        title = title,
        subtitle = subtitle,
        negativeButtonText = negativeButtonText,
        allowDeviceCredentialFallback = true,
    )
}

private fun remainingThrottleSeconds(manager: FinanceAuthSessionManager): Long {
    val remainingMs = manager.remainingThrottleMillis()
    return if (remainingMs > 0L) ceil(remainingMs / 1000.0).toLong() else 0L
}

@Composable
internal fun FinancePassbookSection(
    activity: FragmentActivity,
    financeAuthSessionManager: FinanceAuthSessionManager,
    vaultBiometricAuthenticator: VaultBiometricAuthenticator,
    onOpenSourceSms: (String) -> Unit,
    onOpenOffersClick: () -> Unit = {},
    passbookViewModel: PassbookViewModel = hiltViewModel(),
) {
    val passbookState by passbookViewModel.uiState.collectAsStateWithLifecycle()
    val isFinanceUnlocked by financeAuthSessionManager.isFinanceUnlocked.collectAsStateWithLifecycle()
    val isFinancePinConfigured by financeAuthSessionManager.isPinConfigured.collectAsStateWithLifecycle()
    val hasFinancePinStorageReadError by financeAuthSessionManager.hasPinStorageReadError.collectAsStateWithLifecycle()
    val financeThrottledUntilMillis by financeAuthSessionManager.throttledUntilMillis.collectAsStateWithLifecycle()
    var passbookAuthMode by remember { mutableStateOf<PassbookAuthMode?>(null) }
    var passbookAuthFeedback by remember { mutableStateOf<String?>(null) }
    var passbookPinError by remember { mutableStateOf<String?>(null) }
    var isVerifyingPassbookPin by remember { mutableStateOf(false) }
    var passbookThrottleSeconds by remember { mutableLongStateOf(0L) }
    val authScope = rememberCoroutineScope()
    FinancePassbookLifecycleEffects(
        financeAuthSessionManager = financeAuthSessionManager,
        isFinanceUnlocked = isFinanceUnlocked,
        isFinanceLockEnabled = passbookState.isFinanceLockEnabled,
        financeThrottledUntilMillis = financeThrottledUntilMillis,
        passbookAuthMode = passbookAuthMode,
        onClearAuthOverlay = {
            passbookAuthMode = null
            passbookPinError = null
        },
        onThrottleSecondsChanged = { passbookThrottleSeconds = it },
    )

    fun launchPassbookBiometric(mode: PassbookAuthMode) {
        vaultBiometricAuthenticator.authenticate(
            activity = activity,
            request = passbookBiometricPromptRequest(mode, isFinancePinConfigured),
            onResult = { result ->
                val outcome = resolvePassbookBiometricOutcome(mode, result, isFinancePinConfigured)
                applyPassbookBiometricOutcome(
                    mode = mode,
                    outcome = outcome,
                    financeAuthSessionManager = financeAuthSessionManager,
                    passbookViewModel = passbookViewModel,
                    callbacks =
                        PassbookAuthUiCallbacks(
                            onAuthModeChanged = { passbookAuthMode = it },
                            onPinErrorChanged = { passbookPinError = it },
                            onFeedbackChanged = { passbookAuthFeedback = it },
                        ),
                )
            },
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        PassbookScreen(
            state = passbookState,
            onToggleHideBalances = passbookViewModel::toggleHideBalances,
            onHeaderLockClick = {
                val mode =
                    when {
                        passbookState.isFinanceLocked -> PassbookAuthMode.UNLOCK
                        passbookState.isFinanceLockEnabled -> PassbookAuthMode.DISABLE_LOCK
                        else -> {
                            passbookAuthFeedback = null
                            passbookPinError = null
                            PassbookAuthMode.ENABLE_LOCK
                        }
                    }
                launchPassbookBiometric(mode)
            },
            onUnlockWithBiometrics = { launchPassbookBiometric(PassbookAuthMode.UNLOCK) },
            onUnlockWithPin = {
                passbookPinError = null
                if (isFinancePinConfigured && !hasFinancePinStorageReadError) {
                    passbookAuthMode = PassbookAuthMode.UNLOCK
                } else {
                    launchPassbookBiometric(PassbookAuthMode.RECOVER_PIN)
                }
            },
            onSelectTransaction = passbookViewModel::selectTransaction,
            onApplyOverride = passbookViewModel::applyTransactionOverride,
            onOpenSourceSms = onOpenSourceSms,
            onToggleAccountFilter = passbookViewModel::toggleAccountFilter,
            onOpenOffersClick = onOpenOffersClick,
            authFeedbackMessage = passbookAuthFeedback,
        )

        val activeMode = passbookAuthMode
        if (activeMode != null) {
            PassbookPinGateOverlay(
                activeMode = activeMode,
                isFinancePinConfigured = isFinancePinConfigured,
                passbookThrottleSeconds = passbookThrottleSeconds,
                passbookPinError = passbookPinError,
                isVerifyingPassbookPin = isVerifyingPassbookPin,
                authScope = authScope,
                financeAuthSessionManager = financeAuthSessionManager,
                passbookViewModel = passbookViewModel,
                onDismiss = {
                    passbookAuthMode = null
                    passbookPinError = null
                },
                onLaunchBiometric = ::launchPassbookBiometric,
                onVerifyingChanged = { isVerifyingPassbookPin = it },
                onAuthSucceeded = {
                    passbookAuthMode = null
                    passbookPinError = null
                    passbookAuthFeedback = null
                },
                onPinError = { passbookPinError = it },
                onThrottleUpdated = { passbookThrottleSeconds = it },
            )
        }
    }
}

@Composable
private fun FinancePassbookLifecycleEffects(
    financeAuthSessionManager: FinanceAuthSessionManager,
    isFinanceUnlocked: Boolean,
    isFinanceLockEnabled: Boolean,
    financeThrottledUntilMillis: Long,
    passbookAuthMode: PassbookAuthMode?,
    onClearAuthOverlay: () -> Unit,
    onThrottleSecondsChanged: (Long) -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, financeAuthSessionManager) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> {
                        onClearAuthOverlay()
                        financeAuthSessionManager.lockSession()
                    }
                    Lifecycle.Event.ON_RESUME -> {
                        financeAuthSessionManager.checkAutoLockOnTimeout()
                    }
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            financeAuthSessionManager.lockSession()
        }
    }

    LaunchedEffect(isFinanceUnlocked, isFinanceLockEnabled, financeAuthSessionManager) {
        while (isFinanceUnlocked && isFinanceLockEnabled) {
            financeAuthSessionManager.checkAutoLockOnTimeout()
            delay(1_000L)
        }
    }

    var wasFinanceUnlocked by remember { mutableStateOf(isFinanceUnlocked) }
    LaunchedEffect(isFinanceUnlocked, isFinanceLockEnabled) {
        val transitionedToLocked = isFinanceLockEnabled && wasFinanceUnlocked && !isFinanceUnlocked
        if (transitionedToLocked || (!isFinanceUnlocked && passbookAuthMode == PassbookAuthMode.RECOVER_PIN)) {
            onClearAuthOverlay()
        }
        wasFinanceUnlocked = isFinanceUnlocked
    }

    LaunchedEffect(financeThrottledUntilMillis, financeAuthSessionManager) {
        while (true) {
            val seconds = remainingThrottleSeconds(financeAuthSessionManager)
            onThrottleSecondsChanged(seconds)
            if (seconds <= 0L) break
            delay(250L)
        }
    }
}

private class PassbookAuthUiCallbacks(
    val onAuthModeChanged: (PassbookAuthMode?) -> Unit,
    val onPinErrorChanged: (String?) -> Unit,
    val onFeedbackChanged: (String?) -> Unit,
)

private fun applyPassbookBiometricOutcome(
    mode: PassbookAuthMode,
    outcome: PassbookBiometricOutcome,
    financeAuthSessionManager: FinanceAuthSessionManager,
    passbookViewModel: PassbookViewModel,
    callbacks: PassbookAuthUiCallbacks,
) {
    if (outcome.biometricSucceeded) {
        financeAuthSessionManager.unlockWithBiometricSuccess()
        when (mode) {
            PassbookAuthMode.ENABLE_LOCK -> {
                passbookViewModel.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
                callbacks.onAuthModeChanged(null)
            }
            PassbookAuthMode.DISABLE_LOCK -> {
                passbookViewModel.setFinanceLockEnabled(enabled = false)
                callbacks.onAuthModeChanged(null)
            }
            PassbookAuthMode.UNLOCK -> callbacks.onAuthModeChanged(null)
            PassbookAuthMode.RECOVER_PIN -> callbacks.onAuthModeChanged(PassbookAuthMode.RECOVER_PIN)
        }
        callbacks.onFeedbackChanged(null)
        callbacks.onPinErrorChanged(null)
    } else {
        if (outcome.openPinSheetMode != null) {
            callbacks.onAuthModeChanged(outcome.openPinSheetMode)
            callbacks.onPinErrorChanged(outcome.pinError)
        } else if (outcome.pinError != null) {
            callbacks.onPinErrorChanged(outcome.pinError)
        }
        if (outcome.authFeedback != null) {
            callbacks.onFeedbackChanged(outcome.authFeedback)
        }
    }
}

@Composable
private fun PassbookPinGateOverlay(
    activeMode: PassbookAuthMode,
    isFinancePinConfigured: Boolean,
    passbookThrottleSeconds: Long,
    passbookPinError: String?,
    isVerifyingPassbookPin: Boolean,
    authScope: CoroutineScope,
    financeAuthSessionManager: FinanceAuthSessionManager,
    passbookViewModel: PassbookViewModel,
    onDismiss: () -> Unit,
    onLaunchBiometric: (PassbookAuthMode) -> Unit,
    onVerifyingChanged: (Boolean) -> Unit,
    onAuthSucceeded: () -> Unit,
    onPinError: (String) -> Unit,
    onThrottleUpdated: (Long) -> Unit,
) {
    val isCreateFinancePinMode =
        activeMode == PassbookAuthMode.RECOVER_PIN ||
            (activeMode == PassbookAuthMode.ENABLE_LOCK && !isFinancePinConfigured)
    FlagSecureScreenEffect(enabled = true)
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        }
                    }
                }.testTag("passbook_vault_pin_gate_overlay"),
        contentAlignment = Alignment.BottomCenter,
    ) {
        SharedVaultPinSheet(
            isPinConfigured = !isCreateFinancePinMode,
            remainingThrottleSeconds = if (isCreateFinancePinMode) 0L else passbookThrottleSeconds,
            errorMessage = passbookPinError,
            isBusy = isVerifyingPassbookPin,
            onClose = onDismiss,
            onRequestBiometricUnlock = { onLaunchBiometric(activeMode) },
            onRequestDeviceLockRecovery = { onLaunchBiometric(PassbookAuthMode.RECOVER_PIN) },
            onSubmitPinForUnlock = { pin ->
                if (isVerifyingPassbookPin) {
                    SecretMemory.zeroize(pin)
                } else {
                    onVerifyingChanged(true)
                    authScope.launch {
                        try {
                            val matched =
                                withContext(Dispatchers.Default) {
                                    financeAuthSessionManager.unlockWithPin(pin)
                                }
                            if (matched) {
                                when (activeMode) {
                                    PassbookAuthMode.DISABLE_LOCK ->
                                        passbookViewModel.setFinanceLockEnabled(enabled = false)
                                    PassbookAuthMode.ENABLE_LOCK ->
                                        passbookViewModel.setFinanceLockEnabled(
                                            enabled = true,
                                            unlockCurrentSession = true,
                                        )
                                    PassbookAuthMode.UNLOCK,
                                    PassbookAuthMode.RECOVER_PIN,
                                    -> Unit
                                }
                                onAuthSucceeded()
                            } else {
                                onThrottleUpdated(remainingThrottleSeconds(financeAuthSessionManager))
                                onPinError("Incorrect Finance PIN. Try again.")
                            }
                        } finally {
                            SecretMemory.zeroize(pin)
                            onVerifyingChanged(false)
                        }
                    }
                }
            },
            onConfigureNewPin = { pin ->
                if (isVerifyingPassbookPin) {
                    SecretMemory.zeroize(pin)
                } else {
                    onVerifyingChanged(true)
                    authScope.launch {
                        try {
                            val configured =
                                withContext(Dispatchers.Default) {
                                    runCatching { financeAuthSessionManager.configureFinancePin(pin) }
                                }
                            if (configured.isSuccess) {
                                if (activeMode == PassbookAuthMode.ENABLE_LOCK) {
                                    passbookViewModel.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
                                }
                                onAuthSucceeded()
                            } else {
                                onPinError("Verify device lock before setting a new Finance PIN.")
                            }
                        } finally {
                            SecretMemory.zeroize(pin)
                            onVerifyingChanged(false)
                        }
                    }
                }
            },
            strings = FinancePinSheetStrings,
            modifier = Modifier.verticalScroll(rememberScrollState()),
        )
    }
}
