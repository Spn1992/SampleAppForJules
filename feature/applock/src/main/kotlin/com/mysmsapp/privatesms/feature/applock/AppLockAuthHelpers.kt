package com.mysmsapp.privatesms.feature.applock

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import kotlin.math.ceil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class AppLockPinSheetPurpose {
    DISABLE_APP_LOCK,
    CONFIGURE_PIN,
}

internal data class AppLockAuthOutcome(
    val activePinPurpose: AppLockPinSheetPurpose? = null,
    val pinError: String? = null,
    val feedbackMessage: String? = null,
)

internal fun resolveDisableAppLockBiometricResult(
    result: VaultBiometricAuthResult,
    isPinConfigured: Boolean,
    authSessionManager: VaultAuthSessionManager,
): AppLockAuthOutcome = when (result) {
    VaultBiometricAuthResult.Succeeded -> {
        authSessionManager.unlockWithBiometricSuccess()
        authSessionManager.setAppLockEnabled(false)
        AppLockAuthOutcome(feedbackMessage = "Whole-app lock disabled.")
    }

    VaultBiometricAuthResult.Unavailable -> if (isPinConfigured) {
        AppLockAuthOutcome(
            activePinPurpose = AppLockPinSheetPurpose.DISABLE_APP_LOCK,
            pinError = "Biometrics unavailable. Enter your Vault PIN to disable App Lock.",
        )
    } else {
        AppLockAuthOutcome(feedbackMessage = "Biometrics unavailable on this device.")
    }

    VaultBiometricAuthResult.Cancelled -> if (isPinConfigured) {
        AppLockAuthOutcome(
            activePinPurpose = AppLockPinSheetPurpose.DISABLE_APP_LOCK,
            pinError = "Biometric verification cancelled. Enter your Vault PIN to disable App Lock.",
        )
    } else {
        AppLockAuthOutcome(feedbackMessage = "Verification cancelled. App Lock remains enabled.")
    }

    is VaultBiometricAuthResult.Failed -> if (isPinConfigured) {
        AppLockAuthOutcome(
            activePinPurpose = AppLockPinSheetPurpose.DISABLE_APP_LOCK,
            pinError = "Biometric verification failed. Enter your Vault PIN to disable App Lock.",
        )
    } else {
        AppLockAuthOutcome(feedbackMessage = "Verification failed. App Lock remains enabled.")
    }
}

internal fun resolveConfigurePinBiometricResult(
    result: VaultBiometricAuthResult,
    currentPurpose: AppLockPinSheetPurpose?,
    authSessionManager: VaultAuthSessionManager,
): AppLockAuthOutcome = when (result) {
    VaultBiometricAuthResult.Succeeded -> {
        authSessionManager.unlockWithBiometricSuccess()
        AppLockAuthOutcome(activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN)
    }

    VaultBiometricAuthResult.Unavailable -> {
        val message = "Biometric or device credential verification is required before setting a Vault PIN."
        AppLockAuthOutcome(
            activePinPurpose = currentPurpose,
            pinError = message.takeIf { currentPurpose == AppLockPinSheetPurpose.CONFIGURE_PIN },
            feedbackMessage = message,
        )
    }

    VaultBiometricAuthResult.Cancelled -> {
        val message = "Verification cancelled. Verify your identity before setting a Vault PIN."
        AppLockAuthOutcome(
            activePinPurpose = currentPurpose,
            pinError = message.takeIf { currentPurpose == AppLockPinSheetPurpose.CONFIGURE_PIN },
            feedbackMessage = message,
        )
    }

    is VaultBiometricAuthResult.Failed -> {
        val message = "Verification failed. Verify your identity before setting a Vault PIN."
        AppLockAuthOutcome(
            activePinPurpose = currentPurpose,
            pinError = message.takeIf { currentPurpose == AppLockPinSheetPurpose.CONFIGURE_PIN },
            feedbackMessage = message,
        )
    }
}

internal fun remainingThrottleSecondsOf(authSessionManager: VaultAuthSessionManager): Long {
    val remainingMs = authSessionManager.remainingThrottleMillis()
    return if (remainingMs > 0L) ceil(remainingMs / 1000.0).toLong() else 0L
}

internal fun launchDisableAppLockAuth(
    context: Context,
    biometricAuthenticator: VaultBiometricAuthenticator,
    isPinConfigured: Boolean,
    authSessionManager: VaultAuthSessionManager,
    onOutcome: (AppLockAuthOutcome) -> Unit,
) {
    val activity = context.findHostActivity()
    if (activity == null) {
        val outcome = resolveDisableAppLockBiometricResult(
            result = VaultBiometricAuthResult.Unavailable,
            isPinConfigured = isPinConfigured,
            authSessionManager = authSessionManager,
        )
        onOutcome(
            if (isPinConfigured) {
                outcome
            } else {
                outcome.copy(
                    feedbackMessage = "Biometric or device credential verification is required to disable App Lock.",
                )
            },
        )
        return
    }
    biometricAuthenticator.authenticate(
        activity = activity,
        request = VaultBiometricPromptRequest(
            title = "Disable App Lock",
            subtitle = "Verify your identity to turn off whole-app lock",
            negativeButtonText = "Use Vault PIN",
            allowDeviceCredentialFallback = true,
        ),
        onResult = { result ->
            onOutcome(resolveDisableAppLockBiometricResult(result, isPinConfigured, authSessionManager))
        },
    )
}

internal fun launchConfigurePinAuth(
    context: Context,
    biometricAuthenticator: VaultBiometricAuthenticator,
    activePinPurpose: AppLockPinSheetPurpose?,
    authSessionManager: VaultAuthSessionManager,
    onOutcome: (AppLockAuthOutcome) -> Unit,
) {
    val activity = context.findHostActivity()
    if (activity == null) {
        onOutcome(
            AppLockAuthOutcome(
                activePinPurpose = activePinPurpose,
                feedbackMessage =
                "Biometric or device credential verification is required before setting a Vault PIN.",
            ),
        )
        return
    }
    biometricAuthenticator.authenticate(
        activity = activity,
        request = VaultBiometricPromptRequest(
            title = "Set up Vault PIN",
            subtitle = "Verify your identity before setting a shared Vault PIN",
            negativeButtonText = "Cancel",
            allowDeviceCredentialFallback = true,
        ),
        onResult = { result ->
            onOutcome(resolveConfigurePinBiometricResult(result, activePinPurpose, authSessionManager))
        },
    )
}

internal fun enableAppLockIfEligible(
    context: Context,
    biometricAuthenticator: VaultBiometricAuthenticator,
    isPinConfigured: Boolean,
    authSessionManager: VaultAuthSessionManager,
): String {
    val hasBiometricOrDeviceCredential = biometricAuthenticator.checkAvailability(
        context = context,
        allowDeviceCredentialFallback = true,
    ) == VaultBiometricAvailability.AVAILABLE
    return if (!isPinConfigured && !hasBiometricOrDeviceCredential) {
        "Set up a Vault PIN or enable a device screen lock/biometrics before turning on App Lock."
    } else {
        authSessionManager.setAppLockEnabled(true)
        "Whole-app lock enabled. Leaving the app will lock immediately."
    }
}

@Suppress("LongParameterList")
internal fun submitPinToDisableAppLock(
    pin: CharArray,
    isBusy: Boolean,
    scope: CoroutineScope,
    authSessionManager: VaultAuthSessionManager,
    onBusyChange: (Boolean) -> Unit,
    onSuccess: () -> Unit,
    onFailure: (Long) -> Unit,
) {
    if (isBusy) {
        SecretMemory.zeroize(pin)
        return
    }
    onBusyChange(true)
    scope.launch {
        try {
            val matched = withContext(Dispatchers.Default) {
                authSessionManager.unlockWithPin(pin)
            }
            if (matched) {
                authSessionManager.setAppLockEnabled(false)
                onSuccess()
            } else {
                onFailure(remainingThrottleSecondsOf(authSessionManager))
            }
        } finally {
            SecretMemory.zeroize(pin)
            onBusyChange(false)
        }
    }
}

@Suppress("LongParameterList")
internal fun submitNewVaultPin(
    pin: CharArray,
    isBusy: Boolean,
    scope: CoroutineScope,
    authSessionManager: VaultAuthSessionManager,
    onBusyChange: (Boolean) -> Unit,
    onSuccess: () -> Unit,
    onFailure: () -> Unit,
) {
    if (isBusy) {
        SecretMemory.zeroize(pin)
        return
    }
    onBusyChange(true)
    scope.launch {
        try {
            val configured = withContext(Dispatchers.Default) {
                runCatching { authSessionManager.configureVaultPin(pin = pin) }
            }
            if (configured.isSuccess) {
                onSuccess()
            } else {
                onFailure()
            }
        } finally {
            SecretMemory.zeroize(pin)
            onBusyChange(false)
        }
    }
}

internal tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
