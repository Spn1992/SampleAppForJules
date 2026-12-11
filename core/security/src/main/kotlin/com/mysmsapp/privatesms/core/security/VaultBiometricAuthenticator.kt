package com.mysmsapp.privatesms.core.security

import android.app.Activity
import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import javax.inject.Inject
import javax.inject.Singleton

enum class VaultBiometricAvailability {
    AVAILABLE,
    NONE_ENROLLED,
    NO_HARDWARE,
    HARDWARE_UNAVAILABLE,
    UNSUPPORTED,
}

sealed interface VaultBiometricAuthResult {
    data object Succeeded : VaultBiometricAuthResult

    data object Cancelled : VaultBiometricAuthResult

    data object Unavailable : VaultBiometricAuthResult

    data class Failed(
        val errorCode: Int,
        val message: String,
    ) : VaultBiometricAuthResult
}

data class VaultBiometricPromptRequest(
    val title: String,
    val subtitle: String,
    val negativeButtonText: String,
    val allowDeviceCredentialFallback: Boolean = true,
)

/**
 * Abstraction over AndroidX [BiometricPrompt] for Private Vault session gating,
 * enabling deterministic unit and Compose UI testing without weakening runtime checks.
 */
interface VaultBiometricAuthenticator {
    fun checkAvailability(
        context: Context,
        allowDeviceCredentialFallback: Boolean = true,
    ): VaultBiometricAvailability

    fun authenticate(
        activity: Activity,
        request: VaultBiometricPromptRequest,
        onResult: (VaultBiometricAuthResult) -> Unit,
    )
}

@Singleton
class AndroidXVaultBiometricAuthenticator
    @Inject
    constructor() : VaultBiometricAuthenticator {
        override fun checkAvailability(
            context: Context,
            allowDeviceCredentialFallback: Boolean,
        ): VaultBiometricAvailability {
            val authenticators = resolveAllowedAuthenticators(allowDeviceCredentialFallback)
            return mapCanAuthenticateStatus(
                BiometricManager.from(context).canAuthenticate(authenticators),
            )
        }

        override fun authenticate(
            activity: Activity,
            request: VaultBiometricPromptRequest,
            onResult: (VaultBiometricAuthResult) -> Unit,
        ) {
            val fragmentActivity = activity as? FragmentActivity
            if (fragmentActivity == null) {
                onResult(VaultBiometricAuthResult.Unavailable)
                return
            }

            val allowedAuthenticators = resolveAllowedAuthenticators(request.allowDeviceCredentialFallback)
            val availability =
                mapCanAuthenticateStatus(
                    BiometricManager.from(fragmentActivity).canAuthenticate(allowedAuthenticators),
                )
            if (availability != VaultBiometricAvailability.AVAILABLE) {
                onResult(VaultBiometricAuthResult.Unavailable)
                return
            }

            val promptInfoBuilder =
                BiometricPrompt.PromptInfo
                    .Builder()
                    .setTitle(request.title)
                    .setSubtitle(request.subtitle)
                    .setAllowedAuthenticators(allowedAuthenticators)

            if (!includesDeviceCredential(allowedAuthenticators)) {
                promptInfoBuilder.setNegativeButtonText(request.negativeButtonText)
            }

            val promptInfo =
                try {
                    promptInfoBuilder.build()
                } catch (_: IllegalArgumentException) {
                    onResult(VaultBiometricAuthResult.Unavailable)
                    return
                }

            val executor = ContextCompat.getMainExecutor(fragmentActivity)
            val prompt =
                BiometricPrompt(
                    fragmentActivity,
                    executor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            onResult(VaultBiometricAuthResult.Succeeded)
                        }

                        override fun onAuthenticationError(
                            errorCode: Int,
                            errString: CharSequence,
                        ) {
                            val mapped =
                                when (errorCode) {
                                    BiometricPrompt.ERROR_USER_CANCELED,
                                    BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                                    BiometricPrompt.ERROR_CANCELED,
                                    -> VaultBiometricAuthResult.Cancelled

                                    BiometricPrompt.ERROR_HW_NOT_PRESENT,
                                    BiometricPrompt.ERROR_NO_BIOMETRICS,
                                    BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
                                    BiometricPrompt.ERROR_HW_UNAVAILABLE,
                                    -> VaultBiometricAuthResult.Unavailable

                                    else ->
                                        VaultBiometricAuthResult.Failed(
                                            errorCode = errorCode,
                                            message = errString.toString(),
                                        )
                                }
                            onResult(mapped)
                        }

                        override fun onAuthenticationFailed() {
                            // System prompt remains open for retries; never unlock here.
                        }
                    },
                )
            prompt.authenticate(promptInfo)
        }

        companion object {
            internal fun resolveAllowedAuthenticators(
                allowDeviceCredentialFallback: Boolean,
                sdkInt: Int = Build.VERSION.SDK_INT,
            ): Int {
                if (!allowDeviceCredentialFallback) {
                    return BiometricManager.Authenticators.BIOMETRIC_STRONG
                }
                return if (sdkInt >= Build.VERSION_CODES.R) {
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                } else {
                    // AndroidX Biometric 1.1.0 disallows BIOMETRIC_STRONG | DEVICE_CREDENTIAL on API 26-29.
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                }
            }

            internal fun includesDeviceCredential(authenticators: Int): Boolean =
                (authenticators and BiometricManager.Authenticators.DEVICE_CREDENTIAL) != 0

            internal fun mapCanAuthenticateStatus(status: Int): VaultBiometricAvailability =
                when (status) {
                    BiometricManager.BIOMETRIC_SUCCESS -> VaultBiometricAvailability.AVAILABLE
                    BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> VaultBiometricAvailability.NONE_ENROLLED
                    BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> VaultBiometricAvailability.NO_HARDWARE
                    BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> VaultBiometricAvailability.HARDWARE_UNAVAILABLE
                    else -> VaultBiometricAvailability.UNSUPPORTED
                }
        }
    }
