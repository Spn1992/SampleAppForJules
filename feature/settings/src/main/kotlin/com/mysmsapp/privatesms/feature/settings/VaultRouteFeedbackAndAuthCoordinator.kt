package com.mysmsapp.privatesms.feature.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.TrashLeadItemProjection
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultTrashInventoryMetrics
import com.mysmsapp.privatesms.core.database.hasExistingProtectedVaultItems
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil

internal data class VaultRouteBanner(
    val message: String,
    val severity: AccessibleStatusBannerSeverity,
)

internal class VaultRouteFeedbackCoordinator(
    internal val scope: CoroutineScope,
    val snackbarHostState: SnackbarHostState = SnackbarHostState(),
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

    fun showStatusBanner(
        message: String,
        severity: AccessibleStatusBannerSeverity = AccessibleStatusBannerSeverity.Info,
    ) {
        statusBanner = VaultRouteBanner(message = message, severity = severity)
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
    )

internal data class VaultAuthUiSnapshot(
    val isVaultUnlocked: Boolean,
    val isAuthStateHydrated: Boolean,
    val isAppLockEnabled: Boolean,
    val isPinConfigured: Boolean,
    val hasPinStorageReadError: Boolean,
    val isBiometricAvailable: Boolean,
    val showPinSheet: Boolean,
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
    val lockedVaultTrashCount: Int,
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
    var pendingEmptyBinSource by mutableStateOf<VaultSettingsDestination?>(null)
        private set
    var pendingEmptyBinAfterUnlockSource by mutableStateOf<VaultSettingsDestination?>(null)
        private set
    var isVerifyingPin by mutableStateOf(false)
        private set
    var remainingThrottleSeconds by mutableLongStateOf(0L)

    private var pinSheetGeneration by mutableLongStateOf(0L)
    private var pendingPinSetupAfterAuth by mutableStateOf(false)

    fun setPinSheetVisible(visible: Boolean) {
        pinSheetGeneration += 1L
        showPinSheet = visible
        isVerifyingPin = false
    }

    fun clearPendingEmptyBin() {
        pendingEmptyBinSource = null
    }

    fun onDestinationChanged() {
        pendingEmptyBinSource = null
        pendingEmptyBinAfterUnlockSource = null
    }

    fun onVaultLocked(
        hasPinStorageReadError: Boolean,
        isPinConfigured: Boolean,
        canBootstrapInitialPin: Boolean,
    ) {
        pendingPinSetupAfterAuth = false
        pendingEmptyBinAfterUnlockSource = null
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
        destination: VaultSettingsDestination,
        authUi: VaultAuthUiSnapshot,
        canBootstrapInitialPin: Boolean,
    ) {
        authSessionManager.onVaultUserInteraction()
        if (!authSessionManager.isUnlocked.value &&
            observedData.nonVaultTrashCount == 0 &&
            observedData.lockedVaultTrashCount > 0
        ) {
            promptUnlockForLockedOnlyTrash(
                source = source,
                destination = destination,
                authUi = authUi,
                canBootstrapInitialPin = canBootstrapInitialPin,
            )
        } else {
            pendingEmptyBinAfterUnlockSource = null
            pendingEmptyBinSource = source
        }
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
                val matched =
                    withContext(Dispatchers.Default) {
                        authSessionManager.unlockVaultWithPin(pin)
                    }
                if (pinSheetGeneration == requestGeneration) {
                    applyPinUnlockResult(matched)
                }
            } finally {
                SecretMemory.zeroize(pin)
                if (pinSheetGeneration == requestGeneration) {
                    isVerifyingPin = false
                }
            }
        }
    }

    private fun applyPinUnlockResult(matched: Boolean) {
        if (matched) {
            val resumeEmptySource = pendingEmptyBinAfterUnlockSource
            pendingEmptyBinAfterUnlockSource = null
            feedback.dismissAuthFeedback()
            setPinSheetVisible(false)
            if (resumeEmptySource != null) {
                pendingEmptyBinSource = resumeEmptySource
            }
        } else {
            remainingThrottleSeconds = computeThrottleSeconds(authSessionManager, clockMillis())
            feedback.showAuthFeedback(strings.invalidPinMsg)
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
    return VaultTrashInventory(
        vaultConversationCount = metrics.vaultConversationCount,
        vaultMessageCount = metrics.vaultMessageCount,
        vaultMmsPhotoCount = metrics.vaultMmsPhotoCount,
        isVaultBiometricLocked = isBiometricLocked,
        recycleBinMessageCount = metrics.recycleBinMessageCount,
        recycleBinMmsCount = metrics.recycleBinMmsCount,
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
    preservedVaultCount: Int,
): String {
    if (preservedVaultCount <= 0) {
        return context.resources.getQuantityString(
            R.plurals.bin_status_purged_items,
            purged,
            purged,
        )
    }
    val standardPurgedLabel =
        context.resources.getQuantityString(
            R.plurals.bin_status_purged_standard_items,
            purged,
            purged,
        )
    val remainingPrivateLabel =
        context.resources.getQuantityString(
            R.plurals.bin_status_remaining_private_items,
            preservedVaultCount,
            preservedVaultCount,
        )
    return context.resources.getString(
        R.string.bin_status_purged_partial_format,
        standardPurgedLabel,
        remainingPrivateLabel,
    )
}

@Suppress("LongParameterList")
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
) {
    if (authSessionManager.isUnlocked.value) {
        val purged = stateMachine.emptyRecycleBin()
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
        return
    }
    val nonVaultIds = dao.getNonVaultTrashedMessageIds()
    val preservedVaultCount = dao.getHiddenMessageSummaryCounts().vaultOriginatedTrashCount
    if (nonVaultIds.isNotEmpty()) {
        val purged = stateMachine.emptyRecycleBin(specificMessageIds = nonVaultIds)
        val message = formatLockedPurgeResultMessage(context, purged, preservedVaultCount)
        if (confirmSource == VaultSettingsDestination.RECYCLE_BIN && preservedVaultCount == 0) {
            onNavigateToHub()
            feedback.showStatusBanner(message, AccessibleStatusBannerSeverity.Info)
        } else if (confirmSource == VaultSettingsDestination.RECYCLE_BIN) {
            feedback.showTransientFeedback(message)
        } else {
            feedback.showStatusBanner(message, AccessibleStatusBannerSeverity.Info)
        }
    } else if (preservedVaultCount > 0) {
        feedback.showAuthFeedback(lockedPurgeRequiresUnlockMsg)
        onPromptUnlockForLockedOnlyTrash(confirmSource)
    }
}
