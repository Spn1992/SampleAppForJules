package com.mysmsapp.privatesms

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.awaitThrottleCountdown

@Composable
internal fun rememberFinanceUnlockLauncher(
    activity: FragmentActivity,
    financeAuthSessionManager: FinanceAuthSessionManager,
    vaultBiometricAuthenticator: VaultBiometricAuthenticator,
): () -> Unit {
    val isFinancePinConfigured by financeAuthSessionManager.isPinConfigured.collectAsStateWithLifecycle()
    val hasFinancePinStorageReadError by financeAuthSessionManager.hasPinStorageReadError.collectAsStateWithLifecycle()
    val financeThrottledUntilMillis by financeAuthSessionManager.throttledUntilMillis.collectAsStateWithLifecycle()
    var activeAuthMode by remember { mutableStateOf<PassbookAuthMode?>(null) }
    var pinError by remember { mutableStateOf<String?>(null) }
    var isVerifyingPin by remember { mutableStateOf(false) }
    var throttleSeconds by remember { mutableLongStateOf(0L) }
    val authScope = rememberCoroutineScope()

    LaunchedEffect(financeThrottledUntilMillis, financeAuthSessionManager) {
        awaitThrottleCountdown(
            remainingThrottleMillis = financeAuthSessionManager::remainingThrottleMillis,
            onSecondsChanged = { throttleSeconds = it },
        )
    }

    fun launchBiometric(mode: PassbookAuthMode) {
        val biometricMessages = PassbookBiometricMessages.from(activity)
        val canUsePin = isFinancePinConfigured && !hasFinancePinStorageReadError
        vaultBiometricAuthenticator.authenticate(
            activity = activity,
            request = passbookBiometricPromptRequest(activity, mode, canUsePin),
            onResult = { result ->
                val outcome =
                    resolvePassbookBiometricOutcome(
                        mode = mode,
                        result = result,
                        isPinConfigured = canUsePin,
                        messages = biometricMessages,
                    )
                if (outcome.biometricSucceeded) {
                    financeAuthSessionManager.unlockWithBiometricSuccess()
                    activeAuthMode = if (mode == PassbookAuthMode.RECOVER_PIN) PassbookAuthMode.RECOVER_PIN else null
                    pinError = null
                } else if (outcome.openPinSheetMode != null) {
                    activeAuthMode = outcome.openPinSheetMode
                    pinError = outcome.pinError
                } else if (mode == PassbookAuthMode.UNLOCK && canUsePin) {
                    activeAuthMode = PassbookAuthMode.UNLOCK
                    pinError = outcome.pinError ?: outcome.authFeedback
                } else if (outcome.pinError != null) {
                    pinError = outcome.pinError
                }
            },
        )
    }

    val mode = activeAuthMode
    if (mode != null) {
        PassbookPinGateOverlay(
            activeMode = mode,
            isFinancePinConfigured = isFinancePinConfigured,
            passbookThrottleSeconds = throttleSeconds,
            passbookPinError = pinError,
            isVerifyingPassbookPin = isVerifyingPin,
            authScope = authScope,
            financeAuthSessionManager = financeAuthSessionManager,
            passbookViewModel = null,
            onDismiss = {
                activeAuthMode = null
                pinError = null
            },
            onLaunchBiometric = ::launchBiometric,
            onVerifyingChanged = { isVerifyingPin = it },
            onAuthSucceeded = {
                activeAuthMode = null
                pinError = null
            },
            onPinError = { pinError = it },
            onThrottleUpdated = { throttleSeconds = it },
        )
    }

    return { launchBiometric(PassbookAuthMode.UNLOCK) }
}
