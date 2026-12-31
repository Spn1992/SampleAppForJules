package com.mysmsapp.privatesms.feature.applock

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveTopBarWithBadge
import com.mysmsapp.privatesms.core.designsystem.component.LauncherIconPreview
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveRowSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinModalSheet
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheetStrings
import com.mysmsapp.privatesms.core.designsystem.component.defaultSharedVaultPinSheetStrings
import com.mysmsapp.privatesms.core.designsystem.component.launcherIconPresetLabel
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import com.mysmsapp.privatesms.core.security.AndroidXVaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthOrchestrator
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.rememberVaultAuthOrchestrator

object AppLockTestTags {
    const val SWITCH = "app_lock_switch"
    const val BIOMETRIC_UNLOCK_SWITCH = "app_lock_biometric_unlock_switch"
    const val TIMEOUT_CARD = "app_lock_timeout_card"
    const val SETUP_PIN_BUTTON = "app_lock_setup_pin_button"
    const val RECOVER_HIDDEN_VAULT_CARD = "app_lock_recover_hidden_vault_card"
    const val RECOVER_HIDDEN_VAULT_BUTTON = "app_lock_recover_hidden_vault_button"
    const val ICON_DISGUISE_SHORTCUT_ROW = "app_lock_icon_disguise_shortcut_row"
    const val FEEDBACK_BANNER = "app_lock_feedback_banner"
    const val FEEDBACK_DISMISS_BUTTON = "app_lock_feedback_dismiss_button"
    const val FEEDBACK_ERROR_ICON = "app_lock_feedback_error_icon"
    const val FEEDBACK_INFO_ICON = "app_lock_feedback_info_icon"
    const val GATE_OVERLAY = "app_lock_gate_overlay"
    const val GATE_BIOMETRIC_BTN = "app_lock_gate_biometric_btn"
    const val GATE_PIN_BTN = "app_lock_gate_pin_btn"
    const val GATE_FEEDBACK = "app_lock_gate_feedback"

    fun timeoutOption(timeoutMillis: Long): String = "app_lock_timeout_${timeoutMillis / 60_000L}m"
}

enum class AppLockFeedbackSeverity {
    INFO,
    ERROR,
}

data class AppLockFeedback(
    val message: String,
    val severity: AppLockFeedbackSeverity,
)

private enum class AppLockPinSheetPurpose {
    DISABLE_APP_LOCK,
    DISABLE_BIOMETRIC_UNLOCK,
    VERIFY_CURRENT_PIN_FOR_CHANGE,
    CONFIGURE_PIN,
    RECOVER_HIDDEN_VAULT,
}

@Suppress("TooManyFunctions")
private class AppLockRouteController(
    private val orchestrator: VaultAuthOrchestrator,
    private val authSessionManager: VaultAuthSessionManager,
    private val resourcesProvider: () -> Resources,
    private val hasExistingProtectedVaultItemsProvider: () -> Boolean,
) {
    private val resources: Resources
        get() = resourcesProvider()

    var activePinPurpose by mutableStateOf<AppLockPinSheetPurpose?>(null)
    var feedback by mutableStateOf<AppLockFeedback?>(null)
    var pinPrompt by mutableStateOf<String?>(null)
    var pinError by mutableStateOf<String?>(null)
    private var preserveFeedbackOnPinSetupSuccess: Boolean = false

    val isBusy: Boolean
        get() = orchestrator.isBusy

    val remainingThrottleSeconds: Long
        get() = orchestrator.remainingThrottleSeconds

    val isBiometricAvailable: Boolean
        get() = orchestrator.isCachedBiometricAvailable

    val isAppLockBiometricActive: Boolean
        get() = isBiometricAvailable && authSessionManager.isBiometricUnlockEnabled.value

    fun updateFeedback(
        message: String?,
        severity: AppLockFeedbackSeverity = AppLockFeedbackSeverity.INFO,
    ) {
        feedback = message?.let { AppLockFeedback(message = it, severity = severity) }
    }

    fun onToggleAppLock(
        enable: Boolean,
        isPinConfigured: Boolean,
    ) {
        if (!enable) {
            if (!isAppLockBiometricActive && isPinConfigured) {
                pinError = null
                pinPrompt = null
                updateFeedback(null)
                activePinPurpose = AppLockPinSheetPurpose.DISABLE_APP_LOCK
            } else {
                authenticateToDisableAppLock(isPinConfigured)
            }
            return
        }
        val hasBiometricOrDeviceCredential = isBiometricAvailable
        if (!isPinConfigured && !hasBiometricOrDeviceCredential) {
            updateFeedback(resources.getString(R.string.applock_enable_requires_auth), AppLockFeedbackSeverity.ERROR)
        } else {
            authSessionManager.setAppLockEnabled(true)
            updateFeedback(resources.getString(R.string.applock_enabled_feedback))
        }
    }

    fun onToggleBiometricUnlock(
        enable: Boolean,
        isAppLockEnabled: Boolean,
        isPinConfigured: Boolean,
        isVaultUnlocked: Boolean,
    ) {
        if (enable) {
            authSessionManager.setBiometricUnlockEnabled(true)
            updateFeedback(resources.getString(R.string.applock_biometric_unlock_enabled_feedback))
            return
        }
        if (!isPinConfigured) {
            pinError = null
            pinPrompt = null
            updateFeedback(
                resources.getString(R.string.applock_biometric_unlock_requires_pin_feedback),
                AppLockFeedbackSeverity.ERROR,
            )
            if (isVaultUnlocked) {
                activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN
            } else {
                preserveFeedbackOnPinSetupSuccess = true
                authenticateToConfigurePin(isPinConfigured = false)
            }
            return
        }
        if (!isAppLockEnabled) {
            authSessionManager.setBiometricUnlockEnabled(false)
            updateFeedback(resources.getString(R.string.applock_biometric_unlock_disabled_feedback))
        } else {
            authenticateToDisableBiometricUnlock()
        }
    }

    fun onSetupPinClick(
        isVaultUnlocked: Boolean,
        isPinConfigured: Boolean,
    ) {
        pinError = null
        pinPrompt = null
        preserveFeedbackOnPinSetupSuccess = false
        val hasExistingProtectedVaultItems = hasExistingProtectedVaultItemsProvider()
        val canBootstrap = authSessionManager.canBootstrapInitialPin(hasExistingProtectedVaultItems)
        when {
            isVaultUnlocked -> {
                activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN
            }

            isPinConfigured && !isAppLockBiometricActive -> {
                updateFeedback(null)
                activePinPurpose = AppLockPinSheetPurpose.VERIFY_CURRENT_PIN_FOR_CHANGE
            }

            isPinConfigured -> {
                authenticateToConfigurePin(isPinConfigured = true)
            }

            !isBiometricAvailable && canBootstrap -> {
                updateFeedback(null)
                activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN
            }

            !isBiometricAvailable -> {
                updateFeedback(
                    describeInitialBootstrapBlockedReason(
                        authSessionManager = authSessionManager,
                        hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
                        resources = resources,
                    ),
                    AppLockFeedbackSeverity.ERROR,
                )
            }

            else -> {
                authenticateToConfigurePin(isPinConfigured = false)
            }
        }
    }

    fun onRecoverHiddenVaultAccessClick(isPinConfigured: Boolean) {
        pinError = null
        pinPrompt = null
        if (!isBiometricAvailable && isPinConfigured) {
            updateFeedback(null)
            activePinPurpose = AppLockPinSheetPurpose.RECOVER_HIDDEN_VAULT
        } else {
            authenticateToRecoverHiddenVault(isPinConfigured)
        }
    }

    fun authenticateToDisableAppLock(isPinConfigured: Boolean) {
        orchestrator.authenticateWithBiometrics(
            request =
                VaultBiometricPromptRequest(
                    title = resources.getString(R.string.applock_biometric_disable_title),
                    subtitle = resources.getString(R.string.applock_biometric_disable_subtitle),
                    negativeButtonText = resources.getString(R.string.applock_gate_pin_cta),
                    allowDeviceCredentialFallback = true,
                ),
            onActivityUnavailable = {
                applyPinFallback(
                    purpose = AppLockPinSheetPurpose.DISABLE_APP_LOCK,
                    isPinConfigured = isPinConfigured,
                    fallbackPrompt = resources.getString(R.string.applock_disable_biometrics_unavailable_pin_prompt),
                    fallbackFeedback = resources.getString(R.string.applock_disable_verification_required),
                )
            },
            onResult = { result -> handleDisableResult(result, isPinConfigured) },
        )
    }

    fun authenticateToDisableBiometricUnlock() {
        orchestrator.authenticateWithBiometrics(
            request =
                VaultBiometricPromptRequest(
                    title = resources.getString(R.string.applock_biometric_disable_biometric_title),
                    subtitle = resources.getString(R.string.applock_biometric_disable_biometric_subtitle),
                    negativeButtonText = resources.getString(R.string.applock_gate_pin_cta),
                    allowDeviceCredentialFallback = true,
                ),
            onActivityUnavailable = {
                applyPinFallback(
                    purpose = AppLockPinSheetPurpose.DISABLE_BIOMETRIC_UNLOCK,
                    isPinConfigured = true,
                    fallbackPrompt = resources.getString(R.string.applock_disable_biometric_unavailable_pin_prompt),
                    fallbackFeedback = resources.getString(R.string.applock_disable_biometric_verification_required),
                )
            },
            onResult = ::handleDisableBiometricUnlockResult,
        )
    }

    fun authenticateToRecoverHiddenVault(isPinConfigured: Boolean) {
        orchestrator.authenticateWithBiometrics(
            request =
                VaultBiometricPromptRequest(
                    title = resources.getString(R.string.applock_biometric_recover_vault_title),
                    subtitle = resources.getString(R.string.applock_biometric_recover_vault_subtitle),
                    negativeButtonText =
                        resources.getString(
                            if (isPinConfigured) {
                                R.string.applock_gate_pin_cta
                            } else {
                                R.string.applock_biometric_negative_cancel
                            },
                        ),
                    allowDeviceCredentialFallback = true,
                ),
            onActivityUnavailable = {
                applyPinFallback(
                    purpose = AppLockPinSheetPurpose.RECOVER_HIDDEN_VAULT,
                    isPinConfigured = isPinConfigured,
                    fallbackPrompt =
                        resources.getString(R.string.applock_recover_vault_biometrics_unavailable_pin_prompt),
                    fallbackFeedback = resources.getString(R.string.applock_recover_vault_verification_unavailable),
                )
            },
            onResult = { result -> handleRecoverHiddenVaultResult(result, isPinConfigured) },
        )
    }

    fun authenticateToConfigurePin(isPinConfigured: Boolean = authSessionManager.isPinConfigured.value) {
        orchestrator.authenticateWithBiometrics(
            request =
                VaultBiometricPromptRequest(
                    title =
                        resources.getString(
                            if (isPinConfigured) {
                                R.string.applock_biometric_change_pin_title
                            } else {
                                R.string.applock_biometric_setup_pin_title
                            },
                        ),
                    subtitle =
                        resources.getString(
                            if (isPinConfigured) {
                                R.string.applock_biometric_change_pin_subtitle
                            } else {
                                R.string.applock_biometric_setup_pin_subtitle
                            },
                        ),
                    negativeButtonText =
                        resources.getString(
                            if (isPinConfigured) {
                                R.string.applock_biometric_negative_use_current_pin
                            } else {
                                R.string.applock_biometric_negative_cancel
                            },
                        ),
                    allowDeviceCredentialFallback = true,
                ),
            onActivityUnavailable = {
                if (isPinConfigured) {
                    pinError = null
                    pinPrompt = resources.getString(R.string.applock_change_pin_biometrics_unavailable)
                    updateFeedback(null)
                    activePinPurpose = AppLockPinSheetPurpose.VERIFY_CURRENT_PIN_FOR_CHANGE
                } else {
                    val hasExistingProtectedVaultItems = hasExistingProtectedVaultItemsProvider()
                    if (authSessionManager.canBootstrapInitialPin(hasExistingProtectedVaultItems)) {
                        pinError = null
                        pinPrompt = null
                        updateFeedback(null)
                        activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN
                    } else {
                        updateFeedback(
                            describeInitialBootstrapBlockedReason(
                                authSessionManager = authSessionManager,
                                hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
                                resources = resources,
                            ),
                            AppLockFeedbackSeverity.ERROR,
                        )
                    }
                }
            },
            onResult = { result -> handleConfigurePinResult(result, isPinConfigured) },
        )
    }

    fun submitPinForUnlock(pin: CharArray) {
        when (activePinPurpose) {
            AppLockPinSheetPurpose.VERIFY_CURRENT_PIN_FOR_CHANGE -> {
                orchestrator.submitPin(
                    pin = pin,
                    verify = authSessionManager::unlockVaultWithPin,
                    onSuccess = {
                        pinError = null
                        pinPrompt = null
                        updateFeedback(null)
                        activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN
                    },
                    onFailure = {
                        pinError = resources.getString(R.string.applock_pin_incorrect_error)
                    },
                )
            }

            AppLockPinSheetPurpose.RECOVER_HIDDEN_VAULT -> {
                orchestrator.submitPin(
                    pin = pin,
                    verify = authSessionManager::recoverHiddenVaultEntryPointsWithPin,
                    onSuccess = {
                        activePinPurpose = null
                        pinError = null
                        pinPrompt = null
                        updateFeedback(resources.getString(R.string.applock_recover_vault_restored_feedback))
                    },
                    onFailure = {
                        pinError = resources.getString(R.string.applock_pin_incorrect_error)
                    },
                )
            }

            AppLockPinSheetPurpose.DISABLE_BIOMETRIC_UNLOCK -> {
                submitActionPin(pin) {
                    authSessionManager.setBiometricUnlockEnabled(false)
                    updateFeedback(resources.getString(R.string.applock_biometric_unlock_disabled_feedback))
                }
            }

            else -> {
                submitActionPin(pin) {
                    authSessionManager.setAppLockEnabled(false)
                    updateFeedback(resources.getString(R.string.applock_disabled_feedback))
                }
            }
        }
    }

    private fun submitActionPin(
        pin: CharArray,
        onActionVerified: () -> Unit,
    ) {
        orchestrator.submitPin(
            pin = pin,
            verify = authSessionManager::verifyPinForAction,
            onSuccess = {
                onActionVerified()
                activePinPurpose = null
                pinError = null
                pinPrompt = null
            },
            onFailure = {
                pinError = resources.getString(R.string.applock_pin_incorrect_error)
            },
        )
    }

    fun configureNewPin(pin: CharArray) {
        val hasExistingProtectedVaultItems = hasExistingProtectedVaultItemsProvider()
        orchestrator.configurePin(
            pin = pin,
            hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
            onSuccess = {
                authSessionManager.lockVaultSession()
                activePinPurpose = null
                pinError = null
                pinPrompt = null
                updateFeedback(resources.getString(R.string.applock_pin_saved_feedback))
            },
            onFailure = {
                pinError =
                    describeInitialBootstrapBlockedReason(
                        authSessionManager = authSessionManager,
                        hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
                        resources = resources,
                    )
            },
        )
    }

    private fun applyPinFallback(
        purpose: AppLockPinSheetPurpose,
        isPinConfigured: Boolean,
        fallbackPrompt: String,
        fallbackFeedback: String,
    ) {
        if (isPinConfigured) {
            pinError = null
            pinPrompt = fallbackPrompt
            activePinPurpose = purpose
        } else {
            updateFeedback(fallbackFeedback, AppLockFeedbackSeverity.ERROR)
        }
    }

    private fun handleDisableResult(
        result: VaultBiometricAuthResult,
        isPinConfigured: Boolean,
    ) {
        when (result) {
            VaultBiometricAuthResult.Succeeded -> {
                authSessionManager.recordBiometricVerificationForAction()
                authSessionManager.setAppLockEnabled(false)
                activePinPurpose = null
                pinError = null
                pinPrompt = null
                updateFeedback(resources.getString(R.string.applock_disabled_feedback))
            }

            VaultBiometricAuthResult.Unavailable ->
                applyPinFallback(
                    purpose = AppLockPinSheetPurpose.DISABLE_APP_LOCK,
                    isPinConfigured = isPinConfigured,
                    fallbackPrompt = resources.getString(R.string.applock_disable_biometrics_unavailable_pin_prompt),
                    fallbackFeedback = resources.getString(R.string.applock_biometrics_unavailable_device),
                )

            VaultBiometricAuthResult.Cancelled ->
                applyPinFallback(
                    purpose = AppLockPinSheetPurpose.DISABLE_APP_LOCK,
                    isPinConfigured = isPinConfigured,
                    fallbackPrompt = resources.getString(R.string.applock_disable_biometrics_cancelled_pin_prompt),
                    fallbackFeedback = resources.getString(R.string.applock_disable_verification_cancelled),
                )

            is VaultBiometricAuthResult.Failed ->
                applyPinFallback(
                    purpose = AppLockPinSheetPurpose.DISABLE_APP_LOCK,
                    isPinConfigured = isPinConfigured,
                    fallbackPrompt = resources.getString(R.string.applock_disable_biometrics_failed_pin_prompt),
                    fallbackFeedback = resources.getString(R.string.applock_disable_verification_failed),
                )
        }
    }

    private fun handleDisableBiometricUnlockResult(result: VaultBiometricAuthResult) {
        when (result) {
            VaultBiometricAuthResult.Succeeded -> {
                authSessionManager.recordBiometricVerificationForAction()
                authSessionManager.setBiometricUnlockEnabled(false)
                activePinPurpose = null
                pinError = null
                pinPrompt = null
                updateFeedback(resources.getString(R.string.applock_biometric_unlock_disabled_feedback))
            }

            VaultBiometricAuthResult.Unavailable ->
                applyPinFallback(
                    purpose = AppLockPinSheetPurpose.DISABLE_BIOMETRIC_UNLOCK,
                    isPinConfigured = true,
                    fallbackPrompt = resources.getString(R.string.applock_disable_biometric_unavailable_pin_prompt),
                    fallbackFeedback = resources.getString(R.string.applock_biometrics_unavailable_device),
                )

            VaultBiometricAuthResult.Cancelled ->
                applyPinFallback(
                    purpose = AppLockPinSheetPurpose.DISABLE_BIOMETRIC_UNLOCK,
                    isPinConfigured = true,
                    fallbackPrompt = resources.getString(R.string.applock_disable_biometric_cancelled_pin_prompt),
                    fallbackFeedback = resources.getString(R.string.applock_disable_biometric_verification_cancelled),
                )

            is VaultBiometricAuthResult.Failed ->
                applyPinFallback(
                    purpose = AppLockPinSheetPurpose.DISABLE_BIOMETRIC_UNLOCK,
                    isPinConfigured = true,
                    fallbackPrompt = resources.getString(R.string.applock_disable_biometric_failed_pin_prompt),
                    fallbackFeedback = resources.getString(R.string.applock_disable_biometric_verification_failed),
                )
        }
    }

    private fun handleRecoverHiddenVaultResult(
        result: VaultBiometricAuthResult,
        isPinConfigured: Boolean,
    ) {
        when (result) {
            VaultBiometricAuthResult.Succeeded -> {
                authSessionManager.recoverHiddenVaultEntryPointsAfterBiometricVerification()
                activePinPurpose = null
                pinError = null
                pinPrompt = null
                updateFeedback(resources.getString(R.string.applock_recover_vault_restored_feedback))
            }

            VaultBiometricAuthResult.Unavailable ->
                applyPinFallback(
                    purpose = AppLockPinSheetPurpose.RECOVER_HIDDEN_VAULT,
                    isPinConfigured = isPinConfigured,
                    fallbackPrompt =
                        resources.getString(R.string.applock_recover_vault_biometrics_unavailable_pin_prompt),
                    fallbackFeedback = resources.getString(R.string.applock_recover_vault_verification_unavailable),
                )

            VaultBiometricAuthResult.Cancelled ->
                applyPinFallback(
                    purpose = AppLockPinSheetPurpose.RECOVER_HIDDEN_VAULT,
                    isPinConfigured = isPinConfigured,
                    fallbackPrompt =
                        resources.getString(R.string.applock_recover_vault_biometrics_cancelled_pin_prompt),
                    fallbackFeedback = resources.getString(R.string.applock_recover_vault_verification_cancelled),
                )

            is VaultBiometricAuthResult.Failed ->
                applyPinFallback(
                    purpose = AppLockPinSheetPurpose.RECOVER_HIDDEN_VAULT,
                    isPinConfigured = isPinConfigured,
                    fallbackPrompt = resources.getString(R.string.applock_recover_vault_biometrics_failed_pin_prompt),
                    fallbackFeedback = resources.getString(R.string.applock_recover_vault_verification_failed),
                )
        }
    }

    private fun openVerifyCurrentPinForChange(promptResId: Int) {
        pinError = null
        pinPrompt = resources.getString(promptResId)
        updateFeedback(null)
        activePinPurpose = AppLockPinSheetPurpose.VERIFY_CURRENT_PIN_FOR_CHANGE
    }

    private fun handleConfigurePinResult(
        result: VaultBiometricAuthResult,
        isPinConfigured: Boolean,
    ) {
        val hasExistingProtectedVaultItems = hasExistingProtectedVaultItemsProvider()
        val rejectionMessage =
            when (result) {
                VaultBiometricAuthResult.Succeeded -> {
                    val keepFeedback = preserveFeedbackOnPinSetupSuccess
                    preserveFeedbackOnPinSetupSuccess = false
                    authSessionManager.recordBiometricVerificationForAction(allowPinConfiguration = true)
                    pinError = null
                    pinPrompt = null
                    if (!keepFeedback) updateFeedback(null)
                    activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN
                    return
                }

                VaultBiometricAuthResult.Unavailable -> {
                    if (isPinConfigured) {
                        openVerifyCurrentPinForChange(R.string.applock_change_pin_biometrics_unavailable)
                        return
                    }
                    if (authSessionManager.canBootstrapInitialPin(hasExistingProtectedVaultItems)) {
                        pinError = null
                        pinPrompt = null
                        updateFeedback(null)
                        activePinPurpose = AppLockPinSheetPurpose.CONFIGURE_PIN
                        return
                    }
                    describeInitialBootstrapBlockedReason(
                        authSessionManager = authSessionManager,
                        hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
                        resources = resources,
                    )
                }

                VaultBiometricAuthResult.Cancelled -> {
                    if (isPinConfigured) {
                        openVerifyCurrentPinForChange(R.string.applock_change_pin_biometrics_cancelled)
                        return
                    }
                    resources.getString(R.string.applock_setup_pin_verification_cancelled)
                }

                is VaultBiometricAuthResult.Failed -> {
                    if (isPinConfigured) {
                        openVerifyCurrentPinForChange(R.string.applock_change_pin_biometrics_failed)
                        return
                    }
                    resources.getString(R.string.applock_setup_pin_verification_failed)
                }
            }
        updateFeedback(rejectionMessage, AppLockFeedbackSeverity.ERROR)
        preserveFeedbackOnPinSetupSuccess = false
        if (activePinPurpose == AppLockPinSheetPurpose.CONFIGURE_PIN) {
            pinError = rejectionMessage
        }
    }
}

private fun describeInitialBootstrapBlockedReason(
    authSessionManager: VaultAuthSessionManager,
    hasExistingProtectedVaultItems: Boolean,
    resources: Resources,
): String =
    when {
        authSessionManager.hasPinStorageReadError.value ->
            resources.getString(R.string.applock_bootstrap_blocked_storage_error)

        authSessionManager.isPinConfigured.value ->
            resources.getString(R.string.applock_bootstrap_blocked_pin_configured)

        authSessionManager.isAppLockEnabled.value ->
            resources.getString(R.string.applock_bootstrap_blocked_applock_enabled)

        hasExistingProtectedVaultItems ->
            resources.getString(R.string.applock_bootstrap_blocked_vault_items)

        else ->
            resources.getString(R.string.applock_bootstrap_blocked_verification_required)
    }

@Composable
fun AppLockRoute(
    authSessionManager: VaultAuthSessionManager,
    biometricAuthenticator: VaultBiometricAuthenticator = remember { AndroidXVaultBiometricAuthenticator() },
    hasExistingProtectedVaultItems: Boolean = false,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    selectedLauncherIconPreset: LauncherIconPreset = LauncherIconPreset.DEFAULT,
    onOpenAppIconDisguiseClick: (() -> Unit)? = null,
    appName: String = AppBrandConfig.DEFAULT_APP_NAME,
) {
    val orchestrator =
        rememberVaultAuthOrchestrator(
            authSessionManager = authSessionManager,
            biometricAuthenticator = biometricAuthenticator,
            mainDispatcher = kotlin.coroutines.EmptyCoroutineContext,
        )
    val latestResources = rememberUpdatedState(LocalResources.current)
    val latestHasProtectedItems = rememberUpdatedState(hasExistingProtectedVaultItems)
    val controller =
        remember(orchestrator, authSessionManager) {
            AppLockRouteController(
                orchestrator = orchestrator,
                authSessionManager = authSessionManager,
                resourcesProvider = { latestResources.value },
                hasExistingProtectedVaultItemsProvider = { latestHasProtectedItems.value },
            )
        }

    val isAppLockEnabled by authSessionManager.isAppLockEnabled.collectAsStateWithLifecycle()
    val isBiometricUnlockEnabled by authSessionManager.isBiometricUnlockEnabled.collectAsStateWithLifecycle()
    val isVaultUnlocked by authSessionManager.isUnlocked.collectAsStateWithLifecycle()
    val isPinConfigured by authSessionManager.isPinConfigured.collectAsStateWithLifecycle()
    val inactivityTimeoutMillis by authSessionManager.inactivityTimeoutMillis.collectAsStateWithLifecycle()
    val isHideVaultEntryPointsEnabled by authSessionManager.isHideVaultEntryPointsEnabled.collectAsStateWithLifecycle()

    Box(modifier = modifier.fillMaxSize()) {
        val currentFeedback = controller.feedback
        AppLockScreen(
            isAppLockEnabled = isAppLockEnabled,
            isPinConfigured = isPinConfigured,
            feedbackMessage = currentFeedback?.message,
            onBackClick = onBackClick,
            onToggleAppLock = { enable -> controller.onToggleAppLock(enable, isPinConfigured) },
            onSetupPinClick = { controller.onSetupPinClick(isVaultUnlocked, isPinConfigured) },
            isBiometricAvailable = controller.isBiometricAvailable,
            isBiometricUnlockEnabled = isBiometricUnlockEnabled,
            onToggleBiometricUnlock = { enable ->
                controller.onToggleBiometricUnlock(
                    enable = enable,
                    isAppLockEnabled = isAppLockEnabled,
                    isPinConfigured = isPinConfigured,
                    isVaultUnlocked = isVaultUnlocked,
                )
            },
            inactivityTimeoutMillis = inactivityTimeoutMillis,
            onSelectInactivityTimeout = { timeoutMillis ->
                authSessionManager.setInactivityTimeoutMillis(timeoutMillis)
                val currentResources = latestResources.value
                val timeoutLabel =
                    currentResources.getString(
                        R.string.applock_timeout_minutes_format,
                        (timeoutMillis / 60_000L).coerceAtLeast(1L),
                    )
                controller.updateFeedback(
                    currentResources.getString(R.string.applock_timeout_updated_format, timeoutLabel),
                )
            },
            isHideVaultEntryPointsEnabled = isHideVaultEntryPointsEnabled,
            onRecoverHiddenVaultAccessClick = {
                controller.onRecoverHiddenVaultAccessClick(isPinConfigured)
            },
            feedbackSeverity = currentFeedback?.severity ?: AppLockFeedbackSeverity.INFO,
            onDismissFeedback = { controller.updateFeedback(null) },
            selectedLauncherIconPreset = selectedLauncherIconPreset,
            onOpenAppIconDisguiseClick = onOpenAppIconDisguiseClick,
            appName = appName,
        )

        val purpose = controller.activePinPurpose
        if (purpose != null) {
            key(purpose) {
                val sheetBiometricAvailable =
                    if (purpose == AppLockPinSheetPurpose.RECOVER_HIDDEN_VAULT) {
                        controller.isBiometricAvailable
                    } else {
                        controller.isAppLockBiometricActive
                    }
                AppLockPinSheetOverlay(
                    purpose = purpose,
                    isPinConfigured = isPinConfigured,
                    remainingThrottleSeconds = controller.remainingThrottleSeconds,
                    pinPrompt = controller.pinPrompt,
                    pinError = controller.pinError,
                    isBusy = controller.isBusy,
                    isBiometricAvailable = sheetBiometricAvailable,
                    hasHardwareBiometrics = controller.isBiometricAvailable,
                    onClose = {
                        authSessionManager.revokePinConfigurationAuthorization()
                        controller.activePinPurpose = null
                        controller.pinError = null
                        controller.pinPrompt = null
                    },
                    onRequestBiometricAuth = {
                        when (purpose) {
                            AppLockPinSheetPurpose.DISABLE_APP_LOCK ->
                                controller.authenticateToDisableAppLock(isPinConfigured)
                            AppLockPinSheetPurpose.DISABLE_BIOMETRIC_UNLOCK ->
                                controller.authenticateToDisableBiometricUnlock()
                            AppLockPinSheetPurpose.VERIFY_CURRENT_PIN_FOR_CHANGE,
                            AppLockPinSheetPurpose.CONFIGURE_PIN,
                            -> controller.authenticateToConfigurePin(isPinConfigured)
                            AppLockPinSheetPurpose.RECOVER_HIDDEN_VAULT ->
                                controller.authenticateToRecoverHiddenVault(isPinConfigured)
                        }
                    },
                    onSubmitPinForUnlock = controller::submitPinForUnlock,
                    onConfigureNewPin = controller::configureNewPin,
                )
            }
        }
    }
}

@Composable
private fun rememberAppLockPinSheetStrings(
    purpose: AppLockPinSheetPurpose,
    isPinConfigured: Boolean,
    pinPrompt: String?,
): SharedVaultPinSheetStrings {
    val defaultStrings = defaultSharedVaultPinSheetStrings()
    return when (purpose) {
        AppLockPinSheetPurpose.DISABLE_APP_LOCK ->
            defaultStrings.copy(
                titleEnter = stringResource(R.string.applock_pin_sheet_disable_title),
                subtitleEnter =
                    pinPrompt?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.applock_pin_sheet_disable_subtitle),
                submitUnlock = stringResource(R.string.applock_pin_sheet_disable_submit),
            )

        AppLockPinSheetPurpose.DISABLE_BIOMETRIC_UNLOCK ->
            defaultStrings.copy(
                titleEnter = stringResource(R.string.applock_pin_sheet_disable_biometric_title),
                subtitleEnter =
                    pinPrompt?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.applock_pin_sheet_disable_biometric_subtitle),
                submitUnlock = stringResource(R.string.applock_pin_sheet_disable_biometric_submit),
            )

        AppLockPinSheetPurpose.VERIFY_CURRENT_PIN_FOR_CHANGE ->
            defaultStrings.copy(
                titleEnter = stringResource(R.string.applock_pin_sheet_verify_current_title),
                subtitleEnter =
                    pinPrompt?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.applock_pin_sheet_verify_current_subtitle),
                submitUnlock = stringResource(R.string.applock_pin_sheet_verify_current_submit),
            )

        AppLockPinSheetPurpose.CONFIGURE_PIN ->
            if (isPinConfigured) {
                defaultStrings.copy(
                    titleCreate = stringResource(R.string.applock_pin_sheet_create_new_title),
                    titleConfirm = stringResource(R.string.applock_pin_sheet_confirm_new_title),
                    submitSave = stringResource(R.string.applock_pin_sheet_update_submit),
                )
            } else {
                defaultStrings
            }

        AppLockPinSheetPurpose.RECOVER_HIDDEN_VAULT ->
            defaultStrings.copy(
                titleEnter = stringResource(R.string.applock_pin_sheet_recover_vault_title),
                subtitleEnter =
                    pinPrompt?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.applock_pin_sheet_recover_vault_subtitle),
                submitUnlock = stringResource(R.string.applock_pin_sheet_recover_vault_submit),
            )
    }
}

@Suppress("LongParameterList")
@Composable
private fun AppLockPinSheetOverlay(
    purpose: AppLockPinSheetPurpose,
    isPinConfigured: Boolean,
    remainingThrottleSeconds: Long,
    pinPrompt: String?,
    pinError: String?,
    isBusy: Boolean,
    isBiometricAvailable: Boolean,
    hasHardwareBiometrics: Boolean = isBiometricAvailable,
    onClose: () -> Unit,
    onRequestBiometricAuth: () -> Unit,
    onSubmitPinForUnlock: (CharArray) -> Unit,
    onConfigureNewPin: (CharArray) -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    val basePinSheetStrings =
        rememberAppLockPinSheetStrings(
            purpose = purpose,
            isPinConfigured = isPinConfigured,
            pinPrompt = pinPrompt,
        )
    val pinSheetStrings =
        if (hasHardwareBiometrics && !isBiometricAvailable) {
            basePinSheetStrings.copy(noDeviceScreenLockNotice = "")
        } else {
            basePinSheetStrings
        }
    SharedVaultPinModalSheet(
        isPinConfigured = purpose != AppLockPinSheetPurpose.CONFIGURE_PIN,
        remainingThrottleSeconds = remainingThrottleSeconds,
        errorMessage = pinError,
        isBusy = isBusy,
        isBiometricAvailable = isBiometricAvailable,
        strings = pinSheetStrings,
        onClose = onClose,
        onRequestBiometricUnlock = onRequestBiometricAuth,
        onRequestDeviceLockRecovery = onRequestBiometricAuth,
        onSubmitPinForUnlock = onSubmitPinForUnlock,
        onConfigureNewPin = onConfigureNewPin,
        securePolicy = SecureFlagPolicy.SecureOn,
        modalTestTag = "app_lock_pin_sheet_overlay",
    )
}

@Suppress("LongParameterList")
@Composable
fun AppLockScreen(
    isAppLockEnabled: Boolean,
    isPinConfigured: Boolean,
    feedbackMessage: String?,
    onBackClick: () -> Unit,
    onToggleAppLock: (Boolean) -> Unit,
    onSetupPinClick: () -> Unit,
    isBiometricAvailable: Boolean = false,
    isBiometricUnlockEnabled: Boolean = true,
    onToggleBiometricUnlock: (Boolean) -> Unit = {},
    inactivityTimeoutMillis: Long = VaultAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS,
    onSelectInactivityTimeout: (Long) -> Unit = {},
    isHideVaultEntryPointsEnabled: Boolean = false,
    onRecoverHiddenVaultAccessClick: () -> Unit = {},
    feedbackSeverity: AppLockFeedbackSeverity = AppLockFeedbackSeverity.INFO,
    onDismissFeedback: () -> Unit = {},
    modifier: Modifier = Modifier,
    selectedLauncherIconPreset: LauncherIconPreset = LauncherIconPreset.DEFAULT,
    onOpenAppIconDisguiseClick: (() -> Unit)? = null,
    appName: String = AppBrandConfig.DEFAULT_APP_NAME,
) {
    FlagSecureScreenEffect(enabled = true)
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            AdaptiveTopBarWithBadge(
                title = stringResource(R.string.applock_title),
                onNavigateBack = onBackClick,
                badge = { OfflinePrivateBadge() },
                backContentDescription = stringResource(R.string.applock_back_cd),
                modifier =
                    Modifier
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val appLockStatusText =
                        if (isAppLockEnabled) {
                            stringResource(
                                R.string.applock_status_active_format,
                                stringResource(
                                    R.string.applock_timeout_minutes_format,
                                    (inactivityTimeoutMillis / 60_000L).coerceAtLeast(1L),
                                ),
                            )
                        } else {
                            stringResource(R.string.applock_status_off)
                        }
                    PrivateSmsToggleRow(
                        title = stringResource(R.string.applock_require_unlock_title),
                        subtitle = appLockStatusText,
                        checked = isAppLockEnabled,
                        onCheckedChange = onToggleAppLock,
                        modifier = Modifier.testTag(AppLockTestTags.SWITCH),
                    )

                    Text(
                        text = stringResource(R.string.applock_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (isBiometricAvailable) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val biometricUnlockSubtitle =
                            when {
                                !isBiometricUnlockEnabled ->
                                    stringResource(R.string.applock_biometric_unlock_disabled_subtitle)
                                !isPinConfigured ->
                                    stringResource(R.string.applock_biometric_unlock_requires_pin_subtitle)
                                else ->
                                    stringResource(R.string.applock_biometric_unlock_enabled_subtitle)
                            }
                        PrivateSmsToggleRow(
                            title = stringResource(R.string.applock_biometric_unlock_title),
                            subtitle = biometricUnlockSubtitle,
                            checked = isBiometricUnlockEnabled,
                            onCheckedChange = onToggleBiometricUnlock,
                            modifier = Modifier.testTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH),
                        )
                    }
                }
            }

            if (!feedbackMessage.isNullOrBlank()) {
                AppLockFeedbackBanner(
                    message = feedbackMessage,
                    severity = feedbackSeverity,
                    onDismiss = onDismissFeedback,
                )
            }

            InactivityTimeoutSelectorCard(
                selectedTimeoutMillis = inactivityTimeoutMillis,
                onSelectTimeout = onSelectInactivityTimeout,
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = stringResource(R.string.applock_pin_fallback_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    Text(
                        text =
                            if (isPinConfigured) {
                                stringResource(R.string.applock_pin_configured_description)
                            } else {
                                stringResource(R.string.applock_pin_unconfigured_description)
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = onSetupPinClick,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.primary,
                            ),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(AppLockTestTags.SETUP_PIN_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text =
                                stringResource(
                                    if (isPinConfigured) {
                                        R.string.applock_change_pin_cta
                                    } else {
                                        R.string.applock_setup_pin_cta
                                    },
                                ),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            if (onOpenAppIconDisguiseClick != null) {
                AppIconDisguiseShortcutRow(
                    selectedPreset = selectedLauncherIconPreset,
                    appName = appName,
                    onClick = onOpenAppIconDisguiseClick,
                )
            }

            if (isHideVaultEntryPointsEnabled) {
                RecoverHiddenVaultAccessCard(
                    onRecoverHiddenVaultAccessClick = onRecoverHiddenVaultAccessClick,
                )
            }
        }
    }
}

@Composable
private fun AppIconDisguiseShortcutRow(
    selectedPreset: LauncherIconPreset,
    appName: String,
    onClick: () -> Unit,
) {
    val presetLabel = launcherIconPresetLabel(selectedPreset, appName = appName)
    val rowContentDescription = stringResource(R.string.applock_icon_disguise_row_cd_format, presetLabel)
    PrivateSmsInteractiveRowSurface(
        onClick = onClick,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = rowContentDescription
                }.testTag(AppLockTestTags.ICON_DISGUISE_SHORTCUT_ROW),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LauncherIconPreview(
                preset = selectedPreset,
                size = 40.dp,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.applock_icon_disguise_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.applock_icon_disguise_subtitle_format, presetLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RecoverHiddenVaultAccessCard(onRecoverHiddenVaultAccessClick: () -> Unit) {
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(AppLockTestTags.RECOVER_HIDDEN_VAULT_CARD),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = stringResource(R.string.applock_recover_hidden_vault_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Text(
                text = stringResource(R.string.applock_recover_hidden_vault_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onRecoverHiddenVaultAccessClick,
                shape = CircleShape,
                border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                colors =
                    ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.primary,
                    ),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(AppLockTestTags.RECOVER_HIDDEN_VAULT_BUTTON),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Shield,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.applock_recover_hidden_vault_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
internal fun AppLockFeedbackBanner(
    message: String,
    severity: AppLockFeedbackSeverity,
    onDismiss: () -> Unit,
) {
    val isError = severity == AppLockFeedbackSeverity.ERROR
    val contentColor =
        if (isError) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        }
    AccessibleStatusBanner(
        message = message,
        severity =
            if (isError) {
                AccessibleStatusBannerSeverity.Error
            } else {
                AccessibleStatusBannerSeverity.Info
            },
        leadingIcon = if (isError) Icons.Outlined.ErrorOutline else Icons.Outlined.CheckCircle,
        leadingIconContentDescription =
            if (isError) {
                stringResource(R.string.applock_feedback_error_cd)
            } else {
                null
            },
        leadingIconTestTag =
            if (isError) {
                AppLockTestTags.FEEDBACK_ERROR_ICON
            } else {
                AppLockTestTags.FEEDBACK_INFO_ICON
            },
        iconTint = contentColor,
        modifier = Modifier.testTag(AppLockTestTags.FEEDBACK_BANNER),
        trailingContent = {
            IconButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(AppLockTestTags.FEEDBACK_DISMISS_BUTTON),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.applock_feedback_dismiss_cd),
                    tint = contentColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        },
    )
}

@Composable
private fun InactivityTimeoutSelectorCard(
    selectedTimeoutMillis: Long,
    onSelectTimeout: (Long) -> Unit,
) {
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(AppLockTestTags.TIMEOUT_CARD),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(R.string.applock_timeout_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            }
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaultAuthSessionManager.SUPPORTED_INACTIVITY_TIMEOUTS_MILLIS.forEach { presetMillis ->
                    val isSelected = selectedTimeoutMillis == presetMillis
                    val label =
                        stringResource(
                            R.string.applock_timeout_minutes_format,
                            (presetMillis / 60_000L).coerceAtLeast(1L),
                        )
                    val optionContentDescription =
                        if (isSelected) {
                            stringResource(R.string.applock_timeout_selected_cd_format, label)
                        } else {
                            stringResource(R.string.applock_timeout_set_cd_format, label)
                        }
                    Surface(
                        shape = CircleShape,
                        color =
                            if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                        border =
                            if (isSelected) {
                                PrivateSmsInteractiveSurfaceDefaults.prominentBorder()
                            } else {
                                PrivateSmsInteractiveSurfaceDefaults.border()
                            },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .clip(CircleShape)
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = { onSelectTimeout(presetMillis) },
                                ).semantics {
                                    contentDescription = optionContentDescription
                                }.testTag(AppLockTestTags.timeoutOption(presetMillis)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            val relaxLineCaps =
                                LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                color =
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
                            )
                        }
                    }
                }
            }
            Text(
                text = stringResource(R.string.applock_timeout_helper),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Full-screen whole-app lock gate rendered over the app navigation graph on cold start and
 * foreground resume whenever whole-app lock is enabled.
 */
@Composable
fun AppLockGateOverlay(
    authSessionManager: VaultAuthSessionManager,
    biometricAuthenticator: VaultBiometricAuthenticator,
    appName: String,
    modifier: Modifier = Modifier,
) {
    FlagSecureScreenEffect(enabled = true)

    val resources = LocalResources.current
    val orchestrator =
        rememberVaultAuthOrchestrator(
            authSessionManager = authSessionManager,
            biometricAuthenticator = biometricAuthenticator,
            mainDispatcher = kotlin.coroutines.EmptyCoroutineContext,
        )
    val isPinConfigured by authSessionManager.isPinConfigured.collectAsStateWithLifecycle()
    val isBiometricUnlockEnabled by authSessionManager.isBiometricUnlockEnabled.collectAsStateWithLifecycle()
    val biometricAvailability = orchestrator.biometricAvailability
    val isBiometricAvailable = biometricAvailability == VaultBiometricAvailability.AVAILABLE
    val isBiometricUnlockActive = isBiometricAvailable && isBiometricUnlockEnabled
    val isPinOnlyMode =
        biometricAvailability != null &&
            (!isBiometricAvailable || !isBiometricUnlockEnabled) &&
            isPinConfigured

    var showPinSheet by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var pinSheetPrompt by remember { mutableStateOf<String?>(null) }
    var pinSheetError by remember { mutableStateOf<String?>(null) }
    var hasAttemptedAutoPrompt by remember { mutableStateOf(false) }

    BackHandler(enabled = true) {
        if (showPinSheet) {
            showPinSheet = false
            pinSheetPrompt = null
            pinSheetError = null
        }
    }

    fun launchBiometricPrompt() {
        if (!isBiometricUnlockEnabled) return
        orchestrator.authenticateWithBiometrics(
            request =
                VaultBiometricPromptRequest(
                    title = resources.getString(R.string.applock_gate_biometric_title_format, appName),
                    subtitle = resources.getString(R.string.applock_gate_biometric_subtitle),
                    negativeButtonText = resources.getString(R.string.applock_gate_pin_cta),
                    allowDeviceCredentialFallback = true,
                ),
            onActivityUnavailable = {
                if (isPinConfigured) {
                    pinSheetError = null
                    pinSheetPrompt = resources.getString(R.string.applock_gate_biometrics_unavailable_use_pin)
                    showPinSheet = true
                } else {
                    feedbackMessage = resources.getString(R.string.applock_biometrics_unavailable_device)
                }
            },
            onResult = { result ->
                when (result) {
                    VaultBiometricAuthResult.Succeeded -> {
                        feedbackMessage = null
                        pinSheetPrompt = null
                        pinSheetError = null
                        showPinSheet = false
                        authSessionManager.unlockAppWithBiometricSuccess()
                    }

                    VaultBiometricAuthResult.Cancelled -> {
                        feedbackMessage = resources.getString(R.string.applock_gate_biometrics_cancelled)
                    }

                    VaultBiometricAuthResult.Unavailable -> {
                        if (isPinConfigured) {
                            pinSheetError = null
                            pinSheetPrompt = resources.getString(R.string.applock_gate_biometrics_unavailable_enter_pin)
                            showPinSheet = true
                        } else {
                            feedbackMessage = resources.getString(R.string.applock_biometrics_unavailable_device)
                        }
                    }

                    is VaultBiometricAuthResult.Failed -> {
                        feedbackMessage = resources.getString(R.string.applock_gate_biometrics_failed)
                    }
                }
            },
        )
    }

    LaunchedEffect(biometricAvailability, isPinConfigured, isBiometricUnlockEnabled) {
        if (biometricAvailability != null && !hasAttemptedAutoPrompt) {
            hasAttemptedAutoPrompt = true
            if (isPinOnlyMode) {
                showPinSheet = true
            } else if (isBiometricUnlockActive && orchestrator.resolveHostActivity() is FragmentActivity) {
                launchBiometricPrompt()
            }
        }
    }

    MySmsModalDialog(
        onDismissRequest = {},
        allowDismiss = false,
        fullScreen = true,
        securePolicy = SecureFlagPolicy.SecureOn,
        containerColor = MaterialTheme.colorScheme.surface,
        testTag = AppLockTestTags.GATE_OVERLAY,
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 16.dp),
            ) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.secondaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = stringResource(R.string.applock_gate_locked_title_format, appName),
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { heading() },
                    )

                    Text(
                        text =
                            stringResource(
                                if (isPinOnlyMode) {
                                    R.string.applock_gate_subtitle_pin_only
                                } else {
                                    R.string.applock_gate_subtitle
                                },
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )

                    if (!feedbackMessage.isNullOrBlank()) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .semantics { liveRegion = LiveRegionMode.Assertive }
                                    .testTag(AppLockTestTags.GATE_FEEDBACK),
                        ) {
                            Text(
                                text = feedbackMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    if (!isPinOnlyMode && isBiometricUnlockEnabled) {
                        PrivateSmsPrimaryButton(
                            onClick = ::launchBiometricPrompt,
                            shape = CircleShape,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag(AppLockTestTags.GATE_BIOMETRIC_BTN),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Fingerprint,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.applock_gate_biometric_cta),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }

                    if (isPinOnlyMode) {
                        PrivateSmsPrimaryButton(
                            onClick = {
                                feedbackMessage = null
                                pinSheetPrompt = null
                                pinSheetError = null
                                showPinSheet = true
                            },
                            shape = CircleShape,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag(AppLockTestTags.GATE_PIN_BTN),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.applock_gate_pin_primary_cta),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    } else if (isPinConfigured) {
                        OutlinedButton(
                            onClick = {
                                feedbackMessage = null
                                pinSheetPrompt = null
                                pinSheetError = null
                                showPinSheet = true
                            },
                            shape = CircleShape,
                            border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                            colors =
                                ButtonDefaults.outlinedButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                    contentColor = MaterialTheme.colorScheme.primary,
                                ),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag(AppLockTestTags.GATE_PIN_BTN),
                        ) {
                            Text(
                                text = stringResource(R.string.applock_gate_pin_cta),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.applock_gate_footer),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }

    if (showPinSheet) {
        val gatePinStrings =
            defaultSharedVaultPinSheetStrings().let { defaults ->
                if (!pinSheetPrompt.isNullOrBlank()) {
                    defaults.copy(subtitleEnter = pinSheetPrompt)
                } else {
                    defaults
                }
            }
        SharedVaultPinModalSheet(
            isPinConfigured = true,
            remainingThrottleSeconds = orchestrator.remainingThrottleSeconds,
            errorMessage = pinSheetError,
            isBusy = orchestrator.isBusy,
            isBiometricAvailable = isBiometricUnlockActive,
            strings = gatePinStrings,
            onClose = {
                showPinSheet = false
                pinSheetPrompt = null
                pinSheetError = null
            },
            onRequestBiometricUnlock = ::launchBiometricPrompt,
            onRequestDeviceLockRecovery = ::launchBiometricPrompt,
            onSubmitPinForUnlock = { pin ->
                orchestrator.submitPin(
                    pin = pin,
                    verify = authSessionManager::unlockAppWithPin,
                    onSuccess = {
                        feedbackMessage = null
                        pinSheetPrompt = null
                        pinSheetError = null
                        showPinSheet = false
                    },
                    onFailure = {
                        pinSheetError = resources.getString(R.string.applock_pin_incorrect_error)
                    },
                )
            },
            onConfigureNewPin = { pin -> SecretMemory.zeroize(pin) },
            securePolicy = SecureFlagPolicy.SecureOn,
        )
    }
}
