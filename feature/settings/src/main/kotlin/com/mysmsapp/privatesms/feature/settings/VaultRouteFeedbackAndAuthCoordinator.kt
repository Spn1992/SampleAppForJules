package com.mysmsapp.privatesms.feature.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.TrashLeadItemProjection
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultTrashInventoryMetrics
import com.mysmsapp.privatesms.core.database.hasExistingProtectedVaultItems
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil

internal suspend inline fun <T> runVaultGuarded(block: suspend () -> T): Result<T> =
    runCatching { block() }
        .onFailure { error ->
            if (error is CancellationException) {
                throw error
            }
        }

@Suppress("LongParameterList")
internal fun <T> launchGuardedVaultMutation(
    scope: CoroutineScope,
    feedback: VaultRouteFeedbackCoordinator,
    errorMessage: String,
    retryLabel: String? = null,
    showErrorAsBanner: Boolean = false,
    precondition: () -> Boolean = { true },
    onAttemptStart: () -> Unit = {},
    mutation: suspend () -> T,
    onSuccess: (T) -> Unit,
): Job {
    fun attempt(): Job =
        scope.launch {
            if (!precondition()) return@launch
            onAttemptStart()
            runVaultGuarded(mutation)
                .onSuccess(onSuccess)
                .onFailure {
                    if (showErrorAsBanner) {
                        feedback.showErrorBanner(errorMessage)
                    }
                    feedback.showErrorFeedback(
                        message = errorMessage,
                        retryLabel = retryLabel,
                        onRetry =
                            if (retryLabel != null) {
                                { attempt() }
                            } else {
                                null
                            },
                    )
                }
        }
    return attempt()
}

internal data class VaultRouteBanner(
    val message: String,
    val severity: AccessibleStatusBannerSeverity,
)

internal class VaultRouteFeedbackCoordinator(
    internal val scope: CoroutineScope,
    val snackbarHostState: SnackbarHostState = SnackbarHostState(),
    private val accessibilityManager: AccessibilityManager? = null,
) {
    var statusBanner by mutableStateOf<VaultRouteBanner?>(null)
        private set
    var authFeedbackMessage by mutableStateOf<String?>(null)
        private set

    fun showTransientFeedback(message: String) {
        scope.launch(Dispatchers.Main.immediate) {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = message,
                duration = SnackbarDuration.Short,
            )
        }
    }

    fun showActionFeedback(
        message: String,
        actionLabel: String,
        onAction: () -> Unit,
    ) {
        scope.launch(Dispatchers.Main.immediate) {
            snackbarHostState.currentSnackbarData?.dismiss()
            val result =
                showAccessibleActionSnackbar(
                    snackbarHostState = snackbarHostState,
                    accessibilityManager = accessibilityManager,
                    message = message,
                    actionLabel = actionLabel,
                )
            if (result == SnackbarResult.ActionPerformed) {
                onAction.invoke()
            }
        }
    }

    fun dismissTransientFeedback() {
        snackbarHostState.currentSnackbarData?.dismiss()
    }

    fun showErrorFeedback(
        message: String,
        retryLabel: String? = null,
        onRetry: (() -> Unit)? = null,
    ) {
        scope.launch(Dispatchers.Main.immediate) {
            snackbarHostState.currentSnackbarData?.dismiss()
            if (onRetry != null) {
                val result =
                    showAccessibleActionSnackbar(
                        snackbarHostState = snackbarHostState,
                        accessibilityManager = accessibilityManager,
                        message = message,
                        actionLabel = retryLabel,
                    )
                if (result == SnackbarResult.ActionPerformed) {
                    onRetry.invoke()
                }
            } else {
                snackbarHostState.showSnackbar(
                    message = message,
                    withDismissAction = true,
                    duration = SnackbarDuration.Short,
                )
            }
        }
    }

    fun showStatusBanner(
        message: String,
        severity: AccessibleStatusBannerSeverity = AccessibleStatusBannerSeverity.Info,
    ) {
        statusBanner = VaultRouteBanner(message = message, severity = severity)
    }

    fun showErrorBanner(message: String) {
        showStatusBanner(message = message, severity = AccessibleStatusBannerSeverity.Error)
    }

    fun dismissStatusBanner() {
        statusBanner = null
    }

    fun showAuthFeedback(message: String) {
        authFeedbackMessage = message
    }

    fun dismissAuthFeedback() {
        authFeedbackMessage = null
    }
}

internal data class VaultRouteStrings(
    val promptTitle: String,
    val promptSubtitle: String,
    val promptNegative: String,
    val biometricCancelledMsg: String,
    val biometricUnavailableMsg: String,
    val biometricUnavailableNoPinMsg: String,
    val biometricFailedMsg: String,
    val invalidPinMsg: String,
    val blockedOffboardingMsg: String,
    val pinSetupRequiresAuthMsg: String,
    val pinStorageReadErrorMsg: String,
    val lockedPurgeRequiresUnlockMsg: String,
    val defaultSmsActiveMsg: String,
    val defaultSmsInactiveMsg: String,
    val defaultSmsPickerUnavailableMsg: String,
    val conversationRestoredMsg: String,
    val movedToBinMsg: String,
    val restoredToSmsMsg: String,
    val restoredToVaultMsg: String,
    val retryActionLabel: String,
    val undoActionLabel: String,
    val unvaultErrorMsg: String,
    val moveToBinErrorMsg: String,
    val restoreFromBinErrorMsg: String,
    val emptyBinErrorMsg: String,
    val offboardingRestoreErrorMsg: String,
    val discreetUnavailableErrorMsg: String,
    val discreetSaveErrorMsg: String,
    val vaultSearchLoadErrorMsg: String,
    val vaultReaderLoadErrorMsg: String,
    val stealthEnabledStatusMsg: String,
    val stealthDisabledStatusMsg: String,
    val stealthRequiresRealUnlockMsg: String,
    val decoyPinSavedStatusMsg: String,
    val decoyPinRemovedStatusMsg: String,
    val decoyPinMatchesPrimaryErrorMsg: String,
    val decoyPinSaveErrorMsg: String,
)

@Composable
internal fun rememberVaultRouteStrings(): VaultRouteStrings =
    VaultRouteStrings(
        promptTitle = stringResource(R.string.vault_biometric_prompt_title),
        promptSubtitle = stringResource(R.string.vault_biometric_prompt_subtitle),
        promptNegative = stringResource(R.string.vault_biometric_prompt_negative),
        biometricCancelledMsg = stringResource(R.string.vault_biometric_cancelled),
        biometricUnavailableMsg = stringResource(R.string.vault_biometric_unavailable),
        biometricUnavailableNoPinMsg = stringResource(R.string.vault_biometric_unavailable_no_pin),
        biometricFailedMsg = stringResource(R.string.vault_biometric_failed),
        invalidPinMsg = stringResource(R.string.vault_pin_error_invalid),
        blockedOffboardingMsg = stringResource(R.string.offboarding_vault_restore_blocked),
        pinSetupRequiresAuthMsg = stringResource(R.string.vault_pin_setup_requires_auth),
        pinStorageReadErrorMsg = stringResource(R.string.vault_pin_storage_read_error),
        lockedPurgeRequiresUnlockMsg = stringResource(R.string.bin_locked_purge_requires_unlock),
        defaultSmsActiveMsg = stringResource(R.string.vault_status_default_sms_active),
        defaultSmsInactiveMsg = stringResource(R.string.vault_status_default_sms_inactive),
        defaultSmsPickerUnavailableMsg = stringResource(R.string.vault_default_sms_picker_unavailable),
        conversationRestoredMsg = stringResource(R.string.vault_status_conversation_restored),
        movedToBinMsg = stringResource(R.string.vault_status_moved_to_bin),
        restoredToSmsMsg = stringResource(R.string.bin_status_restored_to_sms),
        restoredToVaultMsg = stringResource(R.string.bin_status_restored_to_vault),
        retryActionLabel = stringResource(R.string.vault_action_retry),
        undoActionLabel = stringResource(R.string.vault_action_undo),
        unvaultErrorMsg = stringResource(R.string.vault_error_unvault_failed),
        moveToBinErrorMsg = stringResource(R.string.vault_error_move_to_bin_failed),
        restoreFromBinErrorMsg = stringResource(R.string.bin_error_restore_failed),
        emptyBinErrorMsg = stringResource(R.string.bin_error_empty_failed),
        offboardingRestoreErrorMsg = stringResource(R.string.offboarding_error_restore_failed),
        discreetUnavailableErrorMsg = stringResource(R.string.vault_discreet_alerts_error_unavailable),
        discreetSaveErrorMsg = stringResource(R.string.vault_discreet_alerts_error_save_failed),
        vaultSearchLoadErrorMsg = stringResource(R.string.vault_error_search_load_failed),
        vaultReaderLoadErrorMsg = stringResource(R.string.vault_error_reader_load_failed),
        stealthEnabledStatusMsg = stringResource(R.string.vault_stealth_status_enabled),
        stealthDisabledStatusMsg = stringResource(R.string.vault_stealth_status_disabled),
        stealthRequiresRealUnlockMsg = stringResource(R.string.vault_stealth_error_requires_real_unlock),
        decoyPinSavedStatusMsg = stringResource(R.string.vault_decoy_pin_saved_status),
        decoyPinRemovedStatusMsg = stringResource(R.string.vault_decoy_pin_removed_status),
        decoyPinMatchesPrimaryErrorMsg = stringResource(R.string.vault_decoy_pin_error_matches_primary),
        decoyPinSaveErrorMsg = stringResource(R.string.vault_decoy_pin_error_save_failed),
    )

internal data class VaultAuthUiSnapshot(
    val isVaultUnlocked: Boolean,
    val isDecoyUnlocked: Boolean = false,
    val vaultSessionMode: VaultSessionMode =
        when {
            isVaultUnlocked -> VaultSessionMode.UNLOCKED_REAL
            isDecoyUnlocked -> VaultSessionMode.UNLOCKED_DECOY
            else -> VaultSessionMode.LOCKED
        },
    val isAuthStateHydrated: Boolean,
    val isAppLockEnabled: Boolean,
    val isPinConfigured: Boolean,
    val isDecoyPinConfigured: Boolean = false,
    val isHideVaultEntryPointsEnabled: Boolean = false,
    val hasPinStorageReadError: Boolean,
    val isBiometricAvailable: Boolean,
    val showPinSheet: Boolean,
    val showDecoyPinSheet: Boolean = false,
    val remainingThrottleSeconds: Long,
    val isVerifyingPin: Boolean,
)

internal data class VaultObservedData(
    val metrics: VaultTrashInventoryMetrics?,
    val isMetricsLoading: Boolean,
    val hubInventory: VaultTrashInventory?,
    val offboardingInventory: VaultTrashInventory?,
    val isOffboardingLoading: Boolean,
    val vaultEntities: List<MessageMetaEntity>,
    val isVaultEntitiesLoading: Boolean,
    val trashEntities: List<MessageMetaEntity>,
    val isTrashEntitiesLoading: Boolean,
    val totalTrashCount: Int,
    val nonVaultTrashCount: Int,
)

@Suppress("LongParameterList", "TooManyFunctions")
internal class VaultRouteAuthCoordinator(
    private val context: Context,
    private val dao: VaultTrashDao,
    private val authSessionManager: VaultAuthSessionManager,
    private val biometricAuthenticator: VaultBiometricAuthenticator,
    private val feedback: VaultRouteFeedbackCoordinator,
    private val strings: VaultRouteStrings,
    private val clockMillis: () -> Long,
) {
    private val scope: CoroutineScope get() = feedback.scope
    var showPinSheet by mutableStateOf(false)
        private set
    var showDecoyPinSheet by mutableStateOf(false)
        private set
    var pendingEmptyBinSource by mutableStateOf<VaultSettingsDestination?>(null)
        private set
    var pendingEmptyBinAfterUnlockSource by mutableStateOf<VaultSettingsDestination?>(null)
        private set
    var pendingRemoveDecoyPinConfirmation by mutableStateOf(false)
        private set
    var isVerifyingPin by mutableStateOf(false)
        private set
    var remainingThrottleSeconds by mutableLongStateOf(0L)

    private var pinSheetGeneration by mutableLongStateOf(0L)
    private var pendingPinSetupAfterAuth by mutableStateOf(false)

    fun setPinSheetVisible(visible: Boolean) {
        pinSheetGeneration += 1L
        showPinSheet = visible
        if (visible) {
            showDecoyPinSheet = false
            pendingRemoveDecoyPinConfirmation = false
        }
        isVerifyingPin = false
    }

    fun setDecoyPinSheetVisible(visible: Boolean) {
        pinSheetGeneration += 1L
        showDecoyPinSheet = visible && authSessionManager.isUnlocked.value
        if (showDecoyPinSheet) {
            showPinSheet = false
            pendingRemoveDecoyPinConfirmation = false
            feedback.dismissAuthFeedback()
        }
        isVerifyingPin = false
    }

    fun toggleHideVaultEntryPoints(enabled: Boolean) {
        authSessionManager.onVaultUserInteraction()
        if (!authSessionManager.isUnlocked.value) {
            feedback.showErrorFeedback(strings.stealthRequiresRealUnlockMsg)
            return
        }
        runCatching {
            authSessionManager.setHideVaultEntryPoints(enabled)
        }.onSuccess {
            feedback.showTransientFeedback(
                if (enabled) strings.stealthEnabledStatusMsg else strings.stealthDisabledStatusMsg,
            )
        }.onFailure {
            feedback.showErrorFeedback(strings.stealthRequiresRealUnlockMsg)
        }
    }

    fun configureDecoyPin(pin: CharArray) {
        if (isVerifyingPin || !authSessionManager.isUnlocked.value) {
            SecretMemory.zeroize(pin)
            if (!authSessionManager.isUnlocked.value) {
                feedback.showAuthFeedback(strings.decoyPinSaveErrorMsg)
                setDecoyPinSheetVisible(false)
            }
            return
        }
        val requestGeneration = pinSheetGeneration
        isVerifyingPin = true
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val result =
                    withContext(Dispatchers.Default) {
                        runCatching { authSessionManager.configureDecoyVaultPin(pin) }
                    }
                if (pinSheetGeneration == requestGeneration) {
                    result.fold(
                        onSuccess = {
                            feedback.dismissAuthFeedback()
                            setDecoyPinSheetVisible(false)
                            feedback.showTransientFeedback(strings.decoyPinSavedStatusMsg)
                        },
                        onFailure = { error ->
                            val msg =
                                if (error is IllegalArgumentException) {
                                    strings.decoyPinMatchesPrimaryErrorMsg
                                } else {
                                    strings.decoyPinSaveErrorMsg
                                }
                            feedback.showAuthFeedback(msg)
                        },
                    )
                }
            } finally {
                SecretMemory.zeroize(pin)
                if (pinSheetGeneration == requestGeneration) {
                    isVerifyingPin = false
                }
            }
        }
    }

    fun requestRemoveDecoyPin() {
        authSessionManager.onVaultUserInteraction()
        if (!authSessionManager.isUnlocked.value) {
            feedback.showErrorFeedback(strings.decoyPinSaveErrorMsg)
            return
        }
        pendingRemoveDecoyPinConfirmation = true
    }

    fun dismissRemoveDecoyPinConfirmation() {
        pendingRemoveDecoyPinConfirmation = false
    }

    fun confirmRemoveDecoyPin() {
        pendingRemoveDecoyPinConfirmation = false
        removeDecoyPin()
    }

    fun removeDecoyPin() {
        authSessionManager.onVaultUserInteraction()
        if (!authSessionManager.isUnlocked.value) {
            feedback.showErrorFeedback(strings.decoyPinSaveErrorMsg)
            return
        }
        runCatching {
            authSessionManager.clearDecoyVaultPin()
        }.onSuccess {
            feedback.showTransientFeedback(strings.decoyPinRemovedStatusMsg)
        }.onFailure {
            feedback.showErrorFeedback(strings.decoyPinSaveErrorMsg)
        }
    }

    fun clearPendingEmptyBin() {
        pendingEmptyBinSource = null
    }

    fun onDestinationChanged() {
        pendingEmptyBinSource = null
        pendingEmptyBinAfterUnlockSource = null
        pendingRemoveDecoyPinConfirmation = false
    }

    fun onVaultLocked(
        hasPinStorageReadError: Boolean,
        isPinConfigured: Boolean,
        canBootstrapInitialPin: Boolean,
    ) {
        pendingPinSetupAfterAuth = false
        pendingEmptyBinAfterUnlockSource = null
        pendingRemoveDecoyPinConfirmation = false
        showDecoyPinSheet = false
        if (hasPinStorageReadError || (!isPinConfigured && !canBootstrapInitialPin)) {
            setPinSheetVisible(false)
        }
    }

    fun closePinSheet() {
        pendingEmptyBinAfterUnlockSource = null
        setPinSheetVisible(false)
    }

    fun requestEmptyRecycleBin(
        source: VaultSettingsDestination,
        observedData: VaultObservedData,
    ) {
        authSessionManager.onVaultUserInteraction()
        if (!authSessionManager.isUnlocked.value && observedData.nonVaultTrashCount == 0) {
            pendingEmptyBinAfterUnlockSource = null
            pendingEmptyBinSource = null
            return
        }
        pendingEmptyBinAfterUnlockSource = null
        pendingEmptyBinSource = source
    }

    fun promptUnlockForLockedOnlyTrash(
        source: VaultSettingsDestination,
        destination: VaultSettingsDestination,
        authUi: VaultAuthUiSnapshot,
        canBootstrapInitialPin: Boolean,
    ) {
        pendingEmptyBinSource = null
        pendingEmptyBinAfterUnlockSource = source
        feedback.showAuthFeedback(strings.lockedPurgeRequiresUnlockMsg)
        launchBiometricPrompt(
            allowDeviceCredentialFallback = true,
            openPinSetupOnSuccess = false,
            destination = destination,
            authUi = authUi,
            canBootstrapInitialPin = canBootstrapInitialPin,
        )
    }

    fun openPinSheet(
        destination: VaultSettingsDestination,
        authUi: VaultAuthUiSnapshot,
        canBootstrapInitialPin: Boolean,
    ) {
        val canEnterExistingPin = authUi.isPinConfigured && !authUi.hasPinStorageReadError
        val canBootstrapDirectly =
            !authUi.isBiometricAvailable &&
                destination == VaultSettingsDestination.PRIVATE_VAULT &&
                canBootstrapInitialPin
        if (authSessionManager.isUnlocked.value || canEnterExistingPin || canBootstrapDirectly) {
            feedback.dismissAuthFeedback()
            setPinSheetVisible(true)
        } else {
            setPinSheetVisible(false)
            launchBiometricPrompt(
                allowDeviceCredentialFallback = true,
                openPinSetupOnSuccess = true,
                destination = destination,
                authUi = authUi,
                canBootstrapInitialPin = canBootstrapInitialPin,
            )
        }
    }

    fun launchBiometricPrompt(
        allowDeviceCredentialFallback: Boolean,
        openPinSetupOnSuccess: Boolean,
        destination: VaultSettingsDestination,
        authUi: VaultAuthUiSnapshot,
        canBootstrapInitialPin: Boolean,
    ) {
        val activity = context.findHostActivity()
        if (activity == null) {
            handleBiometricUnavailable(
                requestedPinSetup = openPinSetupOnSuccess,
                destination = destination,
                authUi = authUi,
                canBootstrapInitialPin = canBootstrapInitialPin,
            )
            return
        }
        pendingPinSetupAfterAuth = openPinSetupOnSuccess
        biometricAuthenticator.authenticate(
            activity = activity,
            request =
                VaultBiometricPromptRequest(
                    title = strings.promptTitle,
                    subtitle = strings.promptSubtitle,
                    negativeButtonText = strings.promptNegative,
                    allowDeviceCredentialFallback = allowDeviceCredentialFallback,
                ),
            onResult = { result ->
                handleBiometricResult(
                    result = result,
                    destination = destination,
                    authUi = authUi,
                    canBootstrapInitialPin = canBootstrapInitialPin,
                )
            },
        )
    }

    private fun handleBiometricResult(
        result: VaultBiometricAuthResult,
        destination: VaultSettingsDestination,
        authUi: VaultAuthUiSnapshot,
        canBootstrapInitialPin: Boolean,
    ) {
        when (result) {
            VaultBiometricAuthResult.Succeeded -> {
                val shouldOpenPinSetup = pendingPinSetupAfterAuth
                val resumeEmptySource = pendingEmptyBinAfterUnlockSource
                pendingPinSetupAfterAuth = false
                pendingEmptyBinAfterUnlockSource = null
                feedback.dismissAuthFeedback()
                authSessionManager.unlockVaultWithBiometricSuccess()
                setPinSheetVisible(shouldOpenPinSetup)
                if (resumeEmptySource != null && !shouldOpenPinSetup) {
                    pendingEmptyBinSource = resumeEmptySource
                }
            }

            VaultBiometricAuthResult.Cancelled -> {
                pendingPinSetupAfterAuth = false
                pendingEmptyBinAfterUnlockSource = null
                setPinSheetVisible(false)
                feedback.showAuthFeedback(strings.biometricCancelledMsg)
            }

            VaultBiometricAuthResult.Unavailable -> {
                handleBiometricUnavailable(
                    requestedPinSetup = pendingPinSetupAfterAuth,
                    destination = destination,
                    authUi = authUi,
                    canBootstrapInitialPin = canBootstrapInitialPin,
                )
            }

            is VaultBiometricAuthResult.Failed -> {
                pendingPinSetupAfterAuth = false
                pendingEmptyBinAfterUnlockSource = null
                setPinSheetVisible(false)
                feedback.showAuthFeedback(strings.biometricFailedMsg)
            }
        }
    }

    private fun handleBiometricUnavailable(
        requestedPinSetup: Boolean,
        destination: VaultSettingsDestination,
        authUi: VaultAuthUiSnapshot,
        canBootstrapInitialPin: Boolean,
    ) {
        pendingPinSetupAfterAuth = false
        val canEnterExistingPin = authUi.isPinConfigured && !authUi.hasPinStorageReadError
        val supportsBootstrapHere = destination == VaultSettingsDestination.PRIVATE_VAULT
        if (!requestedPinSetup && canEnterExistingPin) {
            feedback.showAuthFeedback(strings.biometricUnavailableMsg)
            setPinSheetVisible(true)
        } else if (supportsBootstrapHere && canBootstrapInitialPin) {
            pendingEmptyBinAfterUnlockSource = null
            feedback.dismissAuthFeedback()
            setPinSheetVisible(true)
        } else {
            pendingEmptyBinAfterUnlockSource = null
            feedback.showAuthFeedback(
                resolveBiometricUnavailableMessage(
                    hasPinStorageReadError = authUi.hasPinStorageReadError,
                    requestedPinSetup = requestedPinSetup,
                    strings = strings,
                ),
            )
            setPinSheetVisible(false)
        }
    }

    fun submitPinForUnlock(pin: CharArray) {
        if (isVerifyingPin) {
            SecretMemory.zeroize(pin)
            return
        }
        val requestGeneration = pinSheetGeneration
        isVerifyingPin = true
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val mode =
                    withContext(Dispatchers.Default) {
                        authSessionManager.unlockVaultWithPinForMode(pin)
                    }
                if (pinSheetGeneration == requestGeneration) {
                    applyPinUnlockResult(mode)
                }
            } finally {
                SecretMemory.zeroize(pin)
                if (pinSheetGeneration == requestGeneration) {
                    isVerifyingPin = false
                }
            }
        }
    }

    private fun applyPinUnlockResult(mode: VaultSessionMode) {
        when (mode) {
            VaultSessionMode.UNLOCKED_REAL -> {
                val resumeEmptySource = pendingEmptyBinAfterUnlockSource
                pendingEmptyBinAfterUnlockSource = null
                feedback.dismissAuthFeedback()
                setPinSheetVisible(false)
                if (resumeEmptySource != null) {
                    pendingEmptyBinSource = resumeEmptySource
                }
            }

            VaultSessionMode.UNLOCKED_DECOY -> {
                pendingEmptyBinAfterUnlockSource = null
                feedback.dismissAuthFeedback()
                setPinSheetVisible(false)
            }

            VaultSessionMode.LOCKED -> {
                remainingThrottleSeconds = computeThrottleSeconds(authSessionManager, clockMillis())
                feedback.showAuthFeedback(strings.invalidPinMsg)
            }
        }
    }

    fun configureNewPin(
        pin: CharArray,
        observedProtectedVaultItems: Boolean,
    ) {
        val canConfigureNow =
            authSessionManager.isUnlocked.value ||
                authSessionManager.canBootstrapInitialPin(observedProtectedVaultItems)
        if (isVerifyingPin || !canConfigureNow) {
            SecretMemory.zeroize(pin)
            if (!canConfigureNow) {
                feedback.showAuthFeedback(strings.pinSetupRequiresAuthMsg)
                setPinSheetVisible(false)
            }
            return
        }
        val requestGeneration = pinSheetGeneration
        isVerifyingPin = true
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val configured =
                    withContext(Dispatchers.IO) {
                        val hasExistingProtectedVaultItems =
                            runCatching { dao.hasExistingProtectedVaultItems() }.getOrDefault(true)
                        withContext(Dispatchers.Default) {
                            runCatching {
                                authSessionManager.configureVaultPin(
                                    pin = pin,
                                    hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
                                )
                            }
                        }
                    }
                if (pinSheetGeneration == requestGeneration) {
                    applyConfigurePinResult(configured.isSuccess)
                }
            } finally {
                SecretMemory.zeroize(pin)
                if (pinSheetGeneration == requestGeneration) {
                    isVerifyingPin = false
                }
            }
        }
    }

    private fun applyConfigurePinResult(succeeded: Boolean) {
        if (succeeded) {
            feedback.dismissAuthFeedback()
        } else {
            feedback.showAuthFeedback(strings.pinSetupRequiresAuthMsg)
        }
        setPinSheetVisible(false)
    }
}

internal fun buildHubInventory(
    metrics: VaultTrashInventoryMetrics,
    leadItem: TrashLeadItemProjection?,
    isBiometricLocked: Boolean,
): VaultTrashInventory {
    val leadTitle =
        leadItem?.let { lead ->
            if (lead.protocol == MessageProtocol.MMS && !lead.displayTitle.contains("(MMS)")) {
                "${lead.displayTitle} (MMS)"
            } else {
                lead.displayTitle
            }
        }
    val recycleBinMessageCount =
        if (isBiometricLocked) {
            (metrics.recycleBinMessageCount - metrics.vaultOriginatedTrashCount).coerceAtLeast(0)
        } else {
            metrics.recycleBinMessageCount
        }
    val recycleBinMmsCount =
        if (isBiometricLocked) {
            (metrics.recycleBinMmsCount - metrics.vaultOriginatedTrashMmsCount).coerceAtLeast(0)
        } else {
            metrics.recycleBinMmsCount
        }
    return VaultTrashInventory(
        vaultConversationCount = if (isBiometricLocked) 0 else metrics.vaultConversationCount,
        vaultMessageCount = if (isBiometricLocked) 0 else metrics.vaultMessageCount,
        vaultMmsPhotoCount = if (isBiometricLocked) 0 else metrics.vaultMmsPhotoCount,
        isVaultBiometricLocked = isBiometricLocked,
        recycleBinMessageCount = recycleBinMessageCount,
        recycleBinMmsCount = recycleBinMmsCount,
        recycleBinLeadItemTitle = leadTitle,
        hiddenThreads = emptyList(),
    )
}

internal fun resolveBiometricUnavailableMessage(
    hasPinStorageReadError: Boolean,
    requestedPinSetup: Boolean,
    strings: VaultRouteStrings,
): String =
    when {
        hasPinStorageReadError -> strings.pinStorageReadErrorMsg
        requestedPinSetup -> strings.pinSetupRequiresAuthMsg
        else -> strings.biometricUnavailableNoPinMsg
    }

internal fun computeThrottleSeconds(
    authSessionManager: VaultAuthSessionManager,
    nowMillis: Long,
): Long {
    val remainingMs = authSessionManager.remainingThrottleMillis(nowMillis)
    return if (remainingMs > 0L) {
        ceil(remainingMs / 1000.0).toLong()
    } else {
        0L
    }
}

private tailrec fun Context.findHostActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findHostActivity()
        else -> null
    }

internal fun formatLockedPurgeResultMessage(
    context: Context,
    purged: Int,
): String =
    context.resources.getQuantityString(
        R.plurals.bin_status_purged_items,
        purged,
        purged,
    )

@Suppress("LongParameterList", "LongMethod")
internal suspend fun executeEmptyRecycleBinConfirm(
    confirmSource: VaultSettingsDestination,
    dao: VaultTrashDao,
    stateMachine: VaultTrashStateMachine,
    authSessionManager: VaultAuthSessionManager,
    feedback: VaultRouteFeedbackCoordinator,
    lockedPurgeRequiresUnlockMsg: String,
    context: Context,
    onNavigateToHub: () -> Unit,
    onPromptUnlockForLockedOnlyTrash: (VaultSettingsDestination) -> Unit,
    emptyBinErrorMsg: String = context.getString(R.string.bin_error_empty_failed),
    retryLabel: String? = context.getString(R.string.vault_action_retry),
    onRetry: (() -> Unit)? = null,
) {
    val retryAction: () -> Unit =
        onRetry ?: {
            feedback.scope.launch {
                executeEmptyRecycleBinConfirm(
                    confirmSource = confirmSource,
                    dao = dao,
                    stateMachine = stateMachine,
                    authSessionManager = authSessionManager,
                    feedback = feedback,
                    lockedPurgeRequiresUnlockMsg = lockedPurgeRequiresUnlockMsg,
                    context = context,
                    onNavigateToHub = onNavigateToHub,
                    onPromptUnlockForLockedOnlyTrash = onPromptUnlockForLockedOnlyTrash,
                    emptyBinErrorMsg = emptyBinErrorMsg,
                    retryLabel = retryLabel,
                )
            }
        }
    val showFailureFeedback = {
        if (confirmSource == VaultSettingsDestination.HUB) {
            feedback.showErrorBanner(emptyBinErrorMsg)
        }
        feedback.showErrorFeedback(
            message = emptyBinErrorMsg,
            retryLabel = retryLabel,
            onRetry = if (retryLabel != null) retryAction else null,
        )
    }

    if (authSessionManager.isUnlocked.value) {
        runVaultGuarded {
            stateMachine.emptyRecycleBin()
        }.onSuccess { purged ->
            val message =
                context.resources.getQuantityString(
                    R.plurals.bin_status_purged_items,
                    purged,
                    purged,
                )
            if (confirmSource == VaultSettingsDestination.RECYCLE_BIN) {
                onNavigateToHub()
            }
            feedback.showStatusBanner(message, AccessibleStatusBannerSeverity.Info)
        }.onFailure {
            showFailureFeedback()
        }
        return
    }

    runVaultGuarded {
        val nonVaultIds = dao.getNonVaultTrashedMessageIds()
        if (nonVaultIds.isNotEmpty()) {
            stateMachine.emptyRecycleBin(specificMessageIds = nonVaultIds)
        } else {
            null
        }
    }.onSuccess { purged ->
        if (purged != null) {
            val message = formatLockedPurgeResultMessage(context, purged)
            if (confirmSource == VaultSettingsDestination.RECYCLE_BIN) {
                onNavigateToHub()
            }
            feedback.showStatusBanner(message, AccessibleStatusBannerSeverity.Info)
        }
    }.onFailure {
        showFailureFeedback()
    }
}
