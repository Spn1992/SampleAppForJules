package com.mysmsapp.privatesms.feature.applock

import android.content.res.Resources
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveTopBarWithBadge
import com.mysmsapp.privatesms.core.designsystem.component.LauncherIconPreview
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveRowSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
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
    const val BIOMETRIC_UNLOCK_PLACEHOLDER = "app_lock_biometric_unlock_placeholder"
    const val TIMEOUT_CARD = "app_lock_timeout_card"
    const val BACKGROUND_GRACE_CARD = "app_lock_background_grace_card"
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
    const val GATE_RETRY_AVAILABILITY_BTN = "app_lock_gate_retry_availability_btn"
    const val GATE_FEEDBACK = "app_lock_gate_feedback"

    fun timeoutOption(timeoutMillis: Long): String = "app_lock_timeout_${timeoutMillis / 60_000L}m"

    fun backgroundGraceOption(timeoutMillis: Long): String =
        when {
            timeoutMillis <= VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS ->
                "app_lock_background_grace_immediate"
            timeoutMillis < 60_000L ->
                "app_lock_background_grace_${timeoutMillis / 1_000L}s"
            else ->
                "app_lock_background_grace_${timeoutMillis / 60_000L}m"
        }
}

enum class AppLockFeedbackSeverity {
    INFO,
    ERROR,
}

data class AppLockFeedback(
    val message: String,
    val severity: AppLockFeedbackSeverity,
)

@Suppress("TooManyFunctions")
private class AppLockRouteController(
    private val viewModel: AppLockViewModel,
    private val orchestrator: VaultAuthOrchestrator,
    private val authSessionManager: VaultAuthSessionManager,
    private val resourcesProvider: () -> Resources,
    private val hasExistingProtectedVaultItemsProvider: () -> Boolean,
) {
    private val resources: Resources
        get() = resourcesProvider()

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
        viewModel.updateFeedback(message = message, severity = severity)
    }

    fun dismissPinSheet() {
        authSessionManager.revokePinConfigurationAuthorization()
        viewModel.dismissPinSheet(clearPendingDisableBiometric = true)
    }

    fun onToggleAppLock(
        enable: Boolean,
        isPinConfigured: Boolean,
    ) {
        if (!enable) {
            if (!isAppLockBiometricActive && isPinConfigured) {
                viewModel.openPinSheet(
                    purpose = AppLockPinSheetPurpose.DISABLE_APP_LOCK,
                    clearFeedback = true,
                )
            } else {
                authenticateToDisableAppLock(isPinConfigured)
            }
            return
        }
        val hasBiometricOrDeviceCredential = isBiometricAvailable
        if (!isPinConfigured && !hasBiometricOrDeviceCredential) {
            updateFeedback(resources.getString(R.string.applock_enable_requires_auth), AppLockFeedbackSeverity.ERROR)
        } else {
            try {
                authSessionManager.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
                val graceMillis = authSessionManager.backgroundGraceTimeoutMillis.value
                val enabledFeedback =
                    if (graceMillis <= VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS) {
                        resources.getString(R.string.applock_enabled_feedback)
                    } else {
                        resources.getString(
                            R.string.applock_enabled_with_grace_feedback_format,
                            formatBackgroundGraceLabel(resources, graceMillis),
                        )
                    }
                updateFeedback(enabledFeedback)
            } catch (_: IllegalStateException) {
                updateFeedback(
                    resources.getString(R.string.applock_auth_required_error),
                    AppLockFeedbackSeverity.ERROR,
                )
            }
        }
    }

    fun onToggleBiometricUnlock(
        enable: Boolean,
        isAppLockEnabled: Boolean,
        isPinConfigured: Boolean,
        isVaultUnlocked: Boolean,
    ) {
        if (enable) {
            if (isPinConfigured && !isVaultUnlocked) {
                viewModel.updateRouteState { state ->
                    state.copy(
                        activePinPurpose = AppLockPinSheetPurpose.ENABLE_BIOMETRIC_UNLOCK,
                        pendingDisableBiometricUnlock = false,
                        feedback = null,
                        pinPrompt = null,
                        pinError = null,
                    )
                }
            } else {
                authSessionManager.setBiometricUnlockEnabled(true)
                updateFeedback(resources.getString(R.string.applock_biometric_unlock_enabled_feedback))
            }
            return
        }
        if (!isPinConfigured) {
            viewModel.updateRouteState { state ->
                state.copy(
                    pendingDisableBiometricUnlock = true,
                    pinError = null,
                    pinPrompt = null,
                    feedback =
                        AppLockFeedback(
                            message = resources.getString(R.string.applock_biometric_unlock_requires_pin_feedback),
                            severity = AppLockFeedbackSeverity.ERROR,
                        ),
                )
            }
            if (isVaultUnlocked) {
                viewModel.openPinSheet(purpose = AppLockPinSheetPurpose.CONFIGURE_PIN)
            } else {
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
        viewModel.updateRouteState { state ->
            state.copy(
                pinError = null,
                pinPrompt = null,
                pendingDisableBiometricUnlock = false,
            )
        }
        val hasExistingProtectedVaultItems = hasExistingProtectedVaultItemsProvider()
        val canBootstrap = authSessionManager.canBootstrapInitialPin(hasExistingProtectedVaultItems)
        when {
            isVaultUnlocked -> {
                viewModel.openPinSheet(purpose = AppLockPinSheetPurpose.CONFIGURE_PIN)
            }

            isPinConfigured && !isAppLockBiometricActive -> {
                viewModel.openPinSheet(
                    purpose = AppLockPinSheetPurpose.VERIFY_CURRENT_PIN_FOR_CHANGE,
                    clearFeedback = true,
                )
            }

            isPinConfigured -> {
                authenticateToConfigurePin(isPinConfigured = true)
            }

            !isBiometricAvailable && canBootstrap -> {
                viewModel.openPinSheet(
                    purpose = AppLockPinSheetPurpose.CONFIGURE_PIN,
                    clearFeedback = true,
                )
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
        viewModel.updateRouteState { state ->
            state.copy(
                pinError = null,
                pinPrompt = null,
                pendingDisableBiometricUnlock = false,
            )
        }
        if (!isAppLockBiometricActive && isPinConfigured) {
            viewModel.openPinSheet(
                purpose = AppLockPinSheetPurpose.RECOVER_HIDDEN_VAULT,
                clearFeedback = true,
            )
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
        if (!isAppLockBiometricActive) {
            applyPinFallback(
                purpose = AppLockPinSheetPurpose.RECOVER_HIDDEN_VAULT,
                isPinConfigured = isPinConfigured,
                fallbackPrompt =
                    resources.getString(R.string.applock_recover_vault_biometrics_unavailable_pin_prompt),
                fallbackFeedback = resources.getString(R.string.applock_recover_vault_verification_unavailable),
            )
            return
        }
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
        val titleRes =
            if (isPinConfigured) R.string.applock_biometric_change_pin_title else R.string.applock_biometric_setup_pin_title
        val subtitleRes =
            if (isPinConfigured) {
                R.string.applock_biometric_change_pin_subtitle
            } else {
                R.string.applock_biometric_setup_pin_subtitle
            }
        val negativeRes =
            if (isPinConfigured) {
                R.string.applock_biometric_negative_use_current_pin
            } else {
                R.string.applock_biometric_negative_cancel
            }
        orchestrator.authenticateWithBiometrics(
            request =
                VaultBiometricPromptRequest(
                    title = resources.getString(titleRes),
                    subtitle = resources.getString(subtitleRes),
                    negativeButtonText = resources.getString(negativeRes),
                    allowDeviceCredentialFallback = true,
                ),
            onActivityUnavailable = { handleConfigurePinActivityUnavailable(isPinConfigured) },
            onResult = { result -> handleConfigurePinResult(result, isPinConfigured) },
        )
    }

    private fun handleConfigurePinActivityUnavailable(isPinConfigured: Boolean) {
        if (isPinConfigured) {
            openVerifyCurrentPinForChange(R.string.applock_change_pin_biometrics_unavailable)
            return
        }
        val hasExistingProtectedVaultItems = hasExistingProtectedVaultItemsProvider()
        if (authSessionManager.canBootstrapInitialPin(hasExistingProtectedVaultItems)) {
            openConfigurePinSheetPreservingPendingFeedback()
        } else {
            viewModel.completeWithFeedback(
                message =
                    describeInitialBootstrapBlockedReason(
                        authSessionManager = authSessionManager,
                        hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
                        resources = resources,
                    ),
                severity = AppLockFeedbackSeverity.ERROR,
                clearPendingDisableBiometric = true,
            )
        }
    }

    private fun openConfigurePinSheetPreservingPendingFeedback() {
        val keepFeedback = viewModel.routeUiState.value.pendingDisableBiometricUnlock
        viewModel.openPinSheet(
            purpose = AppLockPinSheetPurpose.CONFIGURE_PIN,
            clearFeedback = !keepFeedback,
        )
    }

    fun submitPinForUnlock(pin: CharArray) {
        when (viewModel.routeUiState.value.activePinPurpose) {
            AppLockPinSheetPurpose.VERIFY_CURRENT_PIN_FOR_CHANGE ->
                submitPinWithFeedback(
                    pin = pin,
                    verify = authSessionManager::unlockVaultWithPin,
                ) {
                    viewModel.openPinSheet(purpose = AppLockPinSheetPurpose.CONFIGURE_PIN, clearFeedback = true)
                }

            AppLockPinSheetPurpose.RECOVER_HIDDEN_VAULT ->
                submitPinWithFeedback(
                    pin = pin,
                    verify = authSessionManager::recoverHiddenVaultEntryPointsWithPin,
                ) {
                    viewModel.completeWithFeedback(resources.getString(R.string.applock_recover_vault_restored_feedback))
                }

            AppLockPinSheetPurpose.DISABLE_BIOMETRIC_UNLOCK ->
                submitActionPin(pin) {
                    authSessionManager.setBiometricUnlockEnabled(false)
                    updateFeedback(resources.getString(R.string.applock_biometric_unlock_disabled_feedback))
                }

            AppLockPinSheetPurpose.ENABLE_BIOMETRIC_UNLOCK ->
                submitPinWithFeedback(
                    pin = pin,
                    verify = authSessionManager::enableBiometricUnlockWithPin,
                ) {
                    viewModel.completeWithFeedback(
                        resources.getString(R.string.applock_biometric_unlock_enabled_feedback),
                    )
                }

            else ->
                submitActionPin(pin) {
                    try {
                        authSessionManager.setAppLockEnabled(false)
                        updateFeedback(resources.getString(R.string.applock_disabled_feedback))
                    } catch (_: IllegalStateException) {
                        updateFeedback(
                            resources.getString(R.string.applock_auth_required_error),
                            AppLockFeedbackSeverity.ERROR,
                        )
                    }
                }
        }
    }

    private fun submitPinWithFeedback(
        pin: CharArray,
        verify: (CharArray) -> Boolean,
        onSuccess: () -> Unit,
    ) {
        orchestrator.submitPin(
            pin = pin,
            verify = verify,
            onSuccess = onSuccess,
            onFailure = { viewModel.setPinError(resources.getString(R.string.applock_pin_incorrect_error)) },
        )
    }

    private fun submitActionPin(
        pin: CharArray,
        onActionVerified: () -> Unit,
    ) {
        submitPinWithFeedback(
            pin = pin,
            verify = authSessionManager::verifyPinForAction,
            onSuccess = {
                onActionVerified()
                viewModel.dismissPinSheet(clearPendingDisableBiometric = false)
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
                val shouldDisableBiometric = viewModel.routeUiState.value.pendingDisableBiometricUnlock
                if (shouldDisableBiometric) {
                    authSessionManager.setBiometricUnlockEnabled(false)
                }
                val confirmationRes =
                    if (shouldDisableBiometric) {
                        R.string.applock_pin_saved_biometric_disabled_feedback
                    } else {
                        R.string.applock_pin_saved_feedback
                    }
                viewModel.completeWithFeedback(
                    message = resources.getString(confirmationRes),
                    clearPendingDisableBiometric = true,
                )
            },
            onFailure = {
                viewModel.updateRouteState { state ->
                    state.copy(
                        pendingDisableBiometricUnlock = false,
                        pinError =
                            describeInitialBootstrapBlockedReason(
                                authSessionManager = authSessionManager,
                                hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
                                resources = resources,
                            ),
                    )
                }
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
            viewModel.openPinSheet(purpose = purpose, prompt = fallbackPrompt)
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
                try {
                    authSessionManager.setAppLockEnabled(false)
                    viewModel.completeWithFeedback(resources.getString(R.string.applock_disabled_feedback))
                } catch (_: IllegalStateException) {
                    viewModel.completeWithFeedback(
                        message = resources.getString(R.string.applock_auth_required_error),
                        severity = AppLockFeedbackSeverity.ERROR,
                    )
                }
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
                viewModel.completeWithFeedback(resources.getString(R.string.applock_biometric_unlock_disabled_feedback))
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
                viewModel.completeWithFeedback(resources.getString(R.string.applock_recover_vault_restored_feedback))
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
        viewModel.openPinSheet(
            purpose = AppLockPinSheetPurpose.VERIFY_CURRENT_PIN_FOR_CHANGE,
            prompt = resources.getString(promptResId),
            clearFeedback = true,
        )
    }

    private fun handleConfigurePinResult(
        result: VaultBiometricAuthResult,
        isPinConfigured: Boolean,
    ) {
        val hasExistingProtectedVaultItems = hasExistingProtectedVaultItemsProvider()
        if (result == VaultBiometricAuthResult.Succeeded) {
            authSessionManager.recordBiometricVerificationForAction(allowPinConfiguration = true)
            openConfigurePinSheetPreservingPendingFeedback()
            return
        }
        if (isPinConfigured) {
            val promptRes =
                when (result) {
                    VaultBiometricAuthResult.Unavailable -> R.string.applock_change_pin_biometrics_unavailable
                    VaultBiometricAuthResult.Cancelled -> R.string.applock_change_pin_biometrics_cancelled
                    else -> R.string.applock_change_pin_biometrics_failed
                }
            openVerifyCurrentPinForChange(promptRes)
            return
        }
        if (
            result == VaultBiometricAuthResult.Unavailable &&
            authSessionManager.canBootstrapInitialPin(hasExistingProtectedVaultItems)
        ) {
            openConfigurePinSheetPreservingPendingFeedback()
            return
        }
        val rejectionMessage =
            when (result) {
                VaultBiometricAuthResult.Unavailable ->
                    describeInitialBootstrapBlockedReason(
                        authSessionManager = authSessionManager,
                        hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
                        resources = resources,
                    )
                VaultBiometricAuthResult.Cancelled ->
                    resources.getString(R.string.applock_setup_pin_verification_cancelled)
                else -> resources.getString(R.string.applock_setup_pin_verification_failed)
            }
        viewModel.updateRouteState { state ->
            state.copy(
                pendingDisableBiometricUnlock = false,
                feedback = AppLockFeedback(rejectionMessage, AppLockFeedbackSeverity.ERROR),
                pinError =
                    if (state.activePinPurpose == AppLockPinSheetPurpose.CONFIGURE_PIN) {
                        rejectionMessage
                    } else {
                        state.pinError
                    },
            )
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
    viewModel: AppLockViewModel = viewModel(),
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
        remember(viewModel, orchestrator, authSessionManager) {
            AppLockRouteController(
                viewModel = viewModel,
                orchestrator = orchestrator,
                authSessionManager = authSessionManager,
                resourcesProvider = { latestResources.value },
                hasExistingProtectedVaultItemsProvider = { latestHasProtectedItems.value },
            )
        }

    val routeUiState by viewModel.routeUiState.collectAsStateWithLifecycle()
    val isAppLockEnabled by authSessionManager.isAppLockEnabled.collectAsStateWithLifecycle()
    val isBiometricUnlockEnabled by authSessionManager.isBiometricUnlockEnabled.collectAsStateWithLifecycle()
    val isVaultUnlocked by authSessionManager.isUnlocked.collectAsStateWithLifecycle()
    val isPinConfigured by authSessionManager.isPinConfigured.collectAsStateWithLifecycle()
    val inactivityTimeoutMillis by authSessionManager.inactivityTimeoutMillis.collectAsStateWithLifecycle()
    val backgroundGraceTimeoutMillis by authSessionManager.backgroundGraceTimeoutMillis.collectAsStateWithLifecycle()
    val isHideVaultEntryPointsEnabled by authSessionManager.isHideVaultEntryPointsEnabled.collectAsStateWithLifecycle()

    Box(modifier = modifier.fillMaxSize()) {
        val currentFeedback = routeUiState.feedback
        AppLockScreen(
            isAppLockEnabled = isAppLockEnabled,
            isPinConfigured = isPinConfigured,
            feedbackMessage = currentFeedback?.message,
            onBackClick = onBackClick,
            onToggleAppLock = { enable -> controller.onToggleAppLock(enable, isPinConfigured) },
            onSetupPinClick = { controller.onSetupPinClick(isVaultUnlocked, isPinConfigured) },
            isBiometricAvailable = controller.isBiometricAvailable,
            biometricAvailability = orchestrator.biometricAvailability,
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
                val currentResources = latestResources.value
                try {
                    authSessionManager.setInactivityTimeoutMillis(timeoutMillis)
                    val timeoutLabel =
                        currentResources.getString(
                            R.string.applock_timeout_minutes_format,
                            (timeoutMillis / 60_000L).coerceAtLeast(1L),
                        )
                    controller.updateFeedback(
                        currentResources.getString(R.string.applock_timeout_updated_format, timeoutLabel),
                    )
                } catch (_: IllegalStateException) {
                    controller.updateFeedback(
                        currentResources.getString(R.string.applock_auth_required_error),
                        AppLockFeedbackSeverity.ERROR,
                    )
                }
            },
            backgroundGraceTimeoutMillis = backgroundGraceTimeoutMillis,
            onSelectBackgroundGraceTimeout = { timeoutMillis ->
                val currentResources = latestResources.value
                try {
                    authSessionManager.setBackgroundGraceTimeoutMillis(timeoutMillis)
                    val feedbackText =
                        if (timeoutMillis <= VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS) {
                            currentResources.getString(R.string.applock_background_grace_updated_immediate_feedback)
                        } else {
                            currentResources.getString(
                                R.string.applock_background_grace_updated_format,
                                formatBackgroundGraceLabel(currentResources, timeoutMillis),
                            )
                        }
                    controller.updateFeedback(feedbackText)
                } catch (_: IllegalStateException) {
                    controller.updateFeedback(
                        currentResources.getString(R.string.applock_auth_required_error),
                        AppLockFeedbackSeverity.ERROR,
                    )
                }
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

        val purpose = routeUiState.activePinPurpose
        if (purpose != null) {
            key(purpose) {
                AppLockPinSheetOverlay(
                    purpose = purpose,
                    isPinConfigured = isPinConfigured,
                    remainingThrottleSeconds = controller.remainingThrottleSeconds,
                    pinPrompt = routeUiState.pinPrompt,
                    pinError = routeUiState.pinError,
                    isBusy = controller.isBusy,
                    isBiometricAvailable =
                        purpose != AppLockPinSheetPurpose.ENABLE_BIOMETRIC_UNLOCK &&
                            controller.isAppLockBiometricActive,
                    hasHardwareBiometrics = controller.isBiometricAvailable,
                    onClose = controller::dismissPinSheet,
                    onRequestBiometricAuth = {
                        when (purpose) {
                            AppLockPinSheetPurpose.DISABLE_APP_LOCK ->
                                controller.authenticateToDisableAppLock(isPinConfigured)
                            AppLockPinSheetPurpose.DISABLE_BIOMETRIC_UNLOCK ->
                                controller.authenticateToDisableBiometricUnlock()
                            AppLockPinSheetPurpose.ENABLE_BIOMETRIC_UNLOCK -> Unit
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

        AppLockPinSheetPurpose.ENABLE_BIOMETRIC_UNLOCK ->
            defaultStrings.copy(
                titleEnter = stringResource(R.string.applock_pin_sheet_enable_biometric_title),
                subtitleEnter =
                    pinPrompt?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.applock_pin_sheet_enable_biometric_subtitle),
                submitUnlock = stringResource(R.string.applock_pin_sheet_enable_biometric_submit),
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
    biometricAvailability: VaultBiometricAvailability? =
        if (isBiometricAvailable) {
            VaultBiometricAvailability.AVAILABLE
        } else {
            VaultBiometricAvailability.NONE_ENROLLED
        },
    isBiometricUnlockEnabled: Boolean = true,
    onToggleBiometricUnlock: (Boolean) -> Unit = {},
    inactivityTimeoutMillis: Long = VaultAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS,
    onSelectInactivityTimeout: (Long) -> Unit = {},
    backgroundGraceTimeoutMillis: Long = VaultAuthSessionManager.DEFAULT_BACKGROUND_GRACE_TIMEOUT_MILLIS,
    onSelectBackgroundGraceTimeout: (Long) -> Unit = {},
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
                        formatAppLockStatusText(
                            isAppLockEnabled = isAppLockEnabled,
                            inactivityTimeoutMillis = inactivityTimeoutMillis,
                            backgroundGraceTimeoutMillis = backgroundGraceTimeoutMillis,
                        )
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

                    val biometricUnlockSubtitle =
                        when {
                            !isBiometricUnlockEnabled ->
                                stringResource(R.string.applock_biometric_unlock_disabled_subtitle)
                            !isPinConfigured ->
                                stringResource(R.string.applock_biometric_unlock_requires_pin_subtitle)
                            else ->
                                stringResource(R.string.applock_biometric_unlock_enabled_subtitle)
                        }
                    when (biometricAvailability) {
                        null -> {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0f),
                            )
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .alpha(0f)
                                        .clearAndSetSemantics {}
                                        .testTag(AppLockTestTags.BIOMETRIC_UNLOCK_PLACEHOLDER),
                            ) {
                                PrivateSmsToggleRow(
                                    title = stringResource(R.string.applock_biometric_unlock_title),
                                    subtitle = biometricUnlockSubtitle,
                                    checked = isBiometricUnlockEnabled,
                                    onCheckedChange = {},
                                    enabled = false,
                                )
                            }
                        }

                        VaultBiometricAvailability.AVAILABLE -> {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            PrivateSmsToggleRow(
                                title = stringResource(R.string.applock_biometric_unlock_title),
                                subtitle = biometricUnlockSubtitle,
                                checked = isBiometricUnlockEnabled,
                                onCheckedChange = onToggleBiometricUnlock,
                                modifier = Modifier.testTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH),
                            )
                        }

                        else -> Unit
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

            BackgroundGraceSelectorCard(
                selectedGraceMillis = backgroundGraceTimeoutMillis,
                onSelectGrace = onSelectBackgroundGraceTimeout,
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
