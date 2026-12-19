package com.mysmsapp.privatesms.feature.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.hasExistingProtectedVaultItems
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.AndroidXVaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.awaitAutoLockDeadline
import com.mysmsapp.privatesms.core.security.awaitThrottleCountdown
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.HiddenThreadSelectionKey
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil

enum class VaultSettingsDestination {
    HUB,
    PRIVATE_VAULT,
    RECYCLE_BIN,
    DEFAULT_SMS_OFFBOARDING,
}

sealed interface VaultLoadState<out T> {
    data object Loading : VaultLoadState<Nothing>

    data class Ready<out T>(
        val data: T,
    ) : VaultLoadState<T>
}

/**
 * Stateful Compose route connecting [VaultTrashStateMachine], [VaultAuthSessionManager],
 * [VaultBiometricAuthenticator], and [DefaultSmsRoleController] across the Vault & Recycle Bin
 * hub, Private Vault, Recycle Bin review, and Guided Default-SMS Offboarding flow.
 */
@Composable
fun VaultAndRecycleBinStatefulRoute(
    stateMachine: VaultTrashStateMachine,
    dao: VaultTrashDao,
    authSessionManager: VaultAuthSessionManager,
    roleController: DefaultSmsRoleController,
    onNavigateUpFromHub: () -> Unit,
    onLaunchSystemDefaultSmsPicker: () -> Unit,
    onRequestEncryptedSafBackup: () -> Unit,
    biometricAuthenticator: VaultBiometricAuthenticator = remember { AndroidXVaultBiometricAuthenticator() },
    clockMillis: () -> Long = { authSessionManager.currentTimeMillis() },
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var destination by rememberSaveable { mutableStateOf(VaultSettingsDestination.HUB) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var showPinSheet by remember { mutableStateOf(false) }
    var pinSheetGeneration by remember { mutableLongStateOf(0L) }
    var pendingEmptyBinSource by remember { mutableStateOf<VaultSettingsDestination?>(null) }
    var pendingPinSetupAfterAuth by remember { mutableStateOf(false) }
    var authFeedbackMessage by remember { mutableStateOf<String?>(null) }
    var isVerifyingPin by remember { mutableStateOf(false) }

    val isVaultUnlocked by authSessionManager.isUnlocked.collectAsStateWithLifecycle()
    val isAuthStateHydrated by authSessionManager.isAuthStateHydrated.collectAsStateWithLifecycle()
    val isAppLockEnabled by authSessionManager.isAppLockEnabled.collectAsStateWithLifecycle()
    val isPinConfigured by authSessionManager.isPinConfigured.collectAsStateWithLifecycle()
    val hasPinStorageReadError by authSessionManager.hasPinStorageReadError.collectAsStateWithLifecycle()
    val throttledUntilMillis by authSessionManager.throttledUntilMillis.collectAsStateWithLifecycle()
    val inactivityTimeoutMillis by authSessionManager.inactivityTimeoutMillis.collectAsStateWithLifecycle()
    var remainingThrottleSeconds by remember { mutableLongStateOf(0L) }

    val promptTitle = stringResource(R.string.vault_biometric_prompt_title)
    val promptSubtitle = stringResource(R.string.vault_biometric_prompt_subtitle)
    val promptNegative = stringResource(R.string.vault_biometric_prompt_negative)
    val biometricCancelledMsg = stringResource(R.string.vault_biometric_cancelled)
    val biometricUnavailableMsg = stringResource(R.string.vault_biometric_unavailable)
    val biometricUnavailableNoPinMsg = stringResource(R.string.vault_biometric_unavailable_no_pin)
    val biometricFailedMsg = stringResource(R.string.vault_biometric_failed)
    val invalidPinMsg = stringResource(R.string.vault_pin_error_invalid)
    val blockedOffboardingMsg = stringResource(R.string.offboarding_vault_restore_blocked)
    val pinSetupRequiresAuthMsg = stringResource(R.string.vault_pin_setup_requires_auth)
    val pinStorageReadErrorMsg = stringResource(R.string.vault_pin_storage_read_error)
    val lockedPurgeRequiresUnlockMsg = stringResource(R.string.bin_locked_purge_requires_unlock)
    val defaultSmsActiveMsg = stringResource(R.string.vault_status_default_sms_active)
    val defaultSmsInactiveMsg = stringResource(R.string.vault_status_default_sms_inactive)
    val conversationRestoredMsg = stringResource(R.string.vault_status_conversation_restored)
    val movedToBinMsg = stringResource(R.string.vault_status_moved_to_bin)
    val restoredToSmsMsg = stringResource(R.string.bin_status_restored_to_sms)
    val restoredToVaultMsg = stringResource(R.string.bin_status_restored_to_vault)

    val biometricLockedFlow =
        remember(authSessionManager) {
            authSessionManager.isUnlocked.map { unlocked -> !unlocked }
        }
    val inventoryFlow =
        remember(stateMachine, biometricLockedFlow) {
            stateMachine.observeInventory(biometricLockedFlow)
        }
    val inventoryLoadState: VaultLoadState<VaultTrashInventory> by
        remember(inventoryFlow) {
            inventoryFlow.map<VaultTrashInventory, VaultLoadState<VaultTrashInventory>> {
                VaultLoadState.Ready(it)
            }
        }.collectAsStateWithLifecycle(initialValue = VaultLoadState.Loading)
    val inventory = (inventoryLoadState as? VaultLoadState.Ready)?.data
    val isInventoryLoading = inventoryLoadState is VaultLoadState.Loading

    val vaultEntitiesFlow =
        remember(dao) {
            dao.observeMessagesByState(MessageStorageState.VAULT_OWNED)
        }
    val vaultEntitiesLoadState: VaultLoadState<List<MessageMetaEntity>> by
        remember(vaultEntitiesFlow) {
            vaultEntitiesFlow.map<List<MessageMetaEntity>, VaultLoadState<List<MessageMetaEntity>>> {
                VaultLoadState.Ready(it)
            }
        }.collectAsStateWithLifecycle(initialValue = VaultLoadState.Loading)
    val vaultEntities = (vaultEntitiesLoadState as? VaultLoadState.Ready)?.data.orEmpty()
    val isVaultEntitiesLoading = vaultEntitiesLoadState is VaultLoadState.Loading

    val trashEntitiesFlow =
        remember(dao) {
            dao.observeMessagesByState(MessageStorageState.TRASH_OWNED)
        }
    val trashEntitiesLoadState: VaultLoadState<List<MessageMetaEntity>> by
        remember(trashEntitiesFlow) {
            trashEntitiesFlow.map<List<MessageMetaEntity>, VaultLoadState<List<MessageMetaEntity>>> {
                VaultLoadState.Ready(it)
            }
        }.collectAsStateWithLifecycle(initialValue = VaultLoadState.Loading)
    val trashEntities = (trashEntitiesLoadState as? VaultLoadState.Ready)?.data.orEmpty()
    val isTrashEntitiesLoading = trashEntitiesLoadState is VaultLoadState.Loading

    // Auto-lock immediately when host lifecycle enters ON_STOP; re-check timeout on ON_RESUME.
    DisposableEffect(lifecycleOwner, authSessionManager) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> authSessionManager.lockVaultSession()
                    Lifecycle.Event.ON_RESUME -> authSessionManager.checkVaultAutoLockOnTimeout()
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            authSessionManager.lockVaultSession()
        }
    }

    // Single-deadline inactivity timeout timer while Vault is unlocked.
    LaunchedEffect(isVaultUnlocked, inactivityTimeoutMillis, authSessionManager) {
        if (!isVaultUnlocked) return@LaunchedEffect
        awaitAutoLockDeadline(
            nextDelayMillis = {
                if (authSessionManager.isUnlocked.value) {
                    authSessionManager.nextAutoLockDelayMillis()
                } else {
                    null
                }
            },
            checkAutoLockOnTimeout = {
                authSessionManager.checkVaultAutoLockOnTimeout()
                authSessionManager.checkAppLockAutoLockOnTimeout()
            },
        )
    }

    // Whole-second deadline countdown for progressive PIN lockout throttling.
    LaunchedEffect(throttledUntilMillis, authSessionManager) {
        awaitThrottleCountdown(
            remainingThrottleMillis = { authSessionManager.remainingThrottleMillis(clockMillis()) },
            onSecondsChanged = { seconds -> remainingThrottleSeconds = seconds },
        )
    }

    val isBiometricAvailable =
        biometricAuthenticator.checkAvailability(
            context = context,
            allowDeviceCredentialFallback = true,
        ) == VaultBiometricAvailability.AVAILABLE

    fun canOpenEnterPinSheetWhileLocked(): Boolean = isPinConfigured && !hasPinStorageReadError

    fun hasExistingProtectedVaultItemsFromObservedState(): Boolean {
        val currentInventory = inventory ?: return true
        return currentInventory.vaultConversationCount > 0 ||
            currentInventory.vaultMessageCount > 0 ||
            currentInventory.hiddenThreads.any {
                it.storageState == MessageStorageState.VAULT_OWNED || it.hasVaultOrigin
            }
    }

    fun canBootstrapInitialPin(): Boolean =
        isAuthStateHydrated &&
            !isAppLockEnabled &&
            authSessionManager.canBootstrapInitialPin(
                hasExistingProtectedVaultItems = hasExistingProtectedVaultItemsFromObservedState(),
            )

    fun setPinSheetVisible(visible: Boolean) {
        pinSheetGeneration += 1L
        showPinSheet = visible
        isVerifyingPin = false
    }

    fun handleBiometricUnavailable(requestedPinSetup: Boolean) {
        pendingPinSetupAfterAuth = false
        val supportsBootstrapPinSheetHere = destination == VaultSettingsDestination.PRIVATE_VAULT
        if (!requestedPinSetup && canOpenEnterPinSheetWhileLocked()) {
            authFeedbackMessage = biometricUnavailableMsg
            setPinSheetVisible(true)
        } else if (supportsBootstrapPinSheetHere && canBootstrapInitialPin()) {
            authFeedbackMessage = null
            setPinSheetVisible(true)
        } else {
            authFeedbackMessage =
                when {
                    hasPinStorageReadError -> pinStorageReadErrorMsg
                    requestedPinSetup -> pinSetupRequiresAuthMsg
                    else -> biometricUnavailableNoPinMsg
                }
            setPinSheetVisible(false)
        }
    }

    // Clear pending PIN creation sheet if session locks (e.g., ON_STOP or inactivity timeout).
    LaunchedEffect(isVaultUnlocked) {
        if (!isVaultUnlocked) {
            pendingPinSetupAfterAuth = false
            if (hasPinStorageReadError || (!isPinConfigured && !canBootstrapInitialPin())) {
                setPinSheetVisible(false)
            }
        }
    }

    // Ensure the PIN creation sheet closes immediately once a new PIN finishes configuring.
    LaunchedEffect(isPinConfigured) {
        if (isPinConfigured) {
            setPinSheetVisible(false)
        }
    }

    fun launchBiometricPrompt(
        allowDeviceCredentialFallback: Boolean,
        openPinSetupOnSuccess: Boolean = false,
    ) {
        val activity = context.findHostActivity()
        if (activity == null) {
            handleBiometricUnavailable(requestedPinSetup = openPinSetupOnSuccess)
            return
        }
        pendingPinSetupAfterAuth = openPinSetupOnSuccess
        biometricAuthenticator.authenticate(
            activity = activity,
            request =
                VaultBiometricPromptRequest(
                    title = promptTitle,
                    subtitle = promptSubtitle,
                    negativeButtonText = promptNegative,
                    allowDeviceCredentialFallback = allowDeviceCredentialFallback,
                ),
            onResult = { result ->
                when (result) {
                    VaultBiometricAuthResult.Succeeded -> {
                        val shouldOpenPinSetup = pendingPinSetupAfterAuth
                        pendingPinSetupAfterAuth = false
                        authFeedbackMessage = null
                        authSessionManager.unlockVaultWithBiometricSuccess()
                        setPinSheetVisible(shouldOpenPinSetup)
                    }

                    VaultBiometricAuthResult.Cancelled -> {
                        pendingPinSetupAfterAuth = false
                        setPinSheetVisible(false)
                        authFeedbackMessage = biometricCancelledMsg
                    }

                    VaultBiometricAuthResult.Unavailable -> {
                        handleBiometricUnavailable(requestedPinSetup = pendingPinSetupAfterAuth)
                    }

                    is VaultBiometricAuthResult.Failed -> {
                        pendingPinSetupAfterAuth = false
                        setPinSheetVisible(false)
                        authFeedbackMessage = biometricFailedMsg
                    }
                }
            },
        )
    }

    fun handleOpenPinSheet() {
        when {
            authSessionManager.isUnlocked.value -> {
                authFeedbackMessage = null
                setPinSheetVisible(true)
            }

            canOpenEnterPinSheetWhileLocked() -> {
                authFeedbackMessage = null
                setPinSheetVisible(true)
            }

            !isBiometricAvailable &&
                destination == VaultSettingsDestination.PRIVATE_VAULT &&
                canBootstrapInitialPin() -> {
                authFeedbackMessage = null
                setPinSheetVisible(true)
            }

            else -> {
                setPinSheetVisible(false)
                launchBiometricPrompt(
                    allowDeviceCredentialFallback = true,
                    openPinSetupOnSuccess = true,
                )
            }
        }
    }

    fun handleSubmitPinForUnlock(pin: CharArray) {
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
                    if (matched) {
                        authFeedbackMessage = null
                        setPinSheetVisible(false)
                    } else {
                        val remainingMs = authSessionManager.remainingThrottleMillis(clockMillis())
                        remainingThrottleSeconds =
                            if (remainingMs > 0L) {
                                ceil(remainingMs / 1000.0).toLong()
                            } else {
                                0L
                            }
                        authFeedbackMessage = invalidPinMsg
                    }
                }
            } finally {
                SecretMemory.zeroize(pin)
                if (pinSheetGeneration == requestGeneration) {
                    isVerifyingPin = false
                }
            }
        }
    }

    fun handleConfigureNewPin(pin: CharArray) {
        val observedProtectedVaultItems = hasExistingProtectedVaultItemsFromObservedState()
        val canConfigureNow =
            authSessionManager.isUnlocked.value ||
                authSessionManager.canBootstrapInitialPin(observedProtectedVaultItems)
        if (isVerifyingPin || !canConfigureNow) {
            SecretMemory.zeroize(pin)
            if (!canConfigureNow) {
                authFeedbackMessage = pinSetupRequiresAuthMsg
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
                    if (configured.isSuccess) {
                        authFeedbackMessage = null
                        setPinSheetVisible(false)
                    } else {
                        authFeedbackMessage = pinSetupRequiresAuthMsg
                        setPinSheetVisible(false)
                    }
                }
            } finally {
                SecretMemory.zeroize(pin)
                if (pinSheetGeneration == requestGeneration) {
                    isVerifyingPin = false
                }
            }
        }
    }

    when (destination) {
        VaultSettingsDestination.HUB -> {
            VaultAndRecycleBinScreen(
                inventory = inventory,
                isLoading = isInventoryLoading,
                statusMessage = statusBanner,
                onNavigateBack = onNavigateUpFromHub,
                onManageVaultClick = {
                    authSessionManager.onVaultUserInteraction()
                    authFeedbackMessage = null
                    setPinSheetVisible(false)
                    destination = VaultSettingsDestination.PRIVATE_VAULT
                },
                onReviewRecycleBinClick = {
                    authSessionManager.onVaultUserInteraction()
                    destination = VaultSettingsDestination.RECYCLE_BIN
                },
                onEmptyRecycleBinClick = {
                    authSessionManager.onVaultUserInteraction()
                    pendingEmptyBinSource = VaultSettingsDestination.HUB
                },
                onRestoreOrBackupBeforeSwitchingClick = {
                    authSessionManager.onVaultUserInteraction()
                    authFeedbackMessage = null
                    setPinSheetVisible(false)
                    destination = VaultSettingsDestination.DEFAULT_SMS_OFFBOARDING
                },
                onCheckDefaultSmsStatusClick = {
                    authSessionManager.onVaultUserInteraction()
                    val state = roleController.refreshRoleState()
                    statusBanner =
                        if (state.isDefaultSmsApp) {
                            defaultSmsActiveMsg
                        } else {
                            defaultSmsInactiveMsg
                        }
                },
                modifier = modifier,
            )
        }

        VaultSettingsDestination.PRIVATE_VAULT -> {
            PrivateVaultManagementScreen(
                isUnlocked = isVaultUnlocked,
                vaultMessages = if (isVaultUnlocked) vaultEntities.map { it.toDomainModel() } else emptyList(),
                isLoading = isVaultEntitiesLoading,
                onNavigateBack = {
                    authSessionManager.onVaultUserInteraction()
                    setPinSheetVisible(false)
                    authFeedbackMessage = null
                    destination = VaultSettingsDestination.HUB
                },
                onRequestBiometricUnlock = {
                    launchBiometricPrompt(allowDeviceCredentialFallback = true)
                },
                onUnvaultMessageToInbox = { id ->
                    authSessionManager.onVaultUserInteraction()
                    if (authSessionManager.isUnlocked.value) {
                        scope.launch {
                            stateMachine.unvaultToInbox(listOf(id))
                            statusBanner = conversationRestoredMsg
                        }
                    }
                },
                onMoveVaultMessageToTrash = { id ->
                    authSessionManager.onVaultUserInteraction()
                    if (authSessionManager.isUnlocked.value) {
                        scope.launch {
                            stateMachine.moveToTrash(listOf(id))
                            statusBanner = movedToBinMsg
                        }
                    }
                },
                isPinConfigured = isPinConfigured,
                hasPinStorageReadError = hasPinStorageReadError,
                canBootstrapInitialPin = canBootstrapInitialPin(),
                isBiometricAvailable = isBiometricAvailable,
                showPinSheet = showPinSheet,
                remainingThrottleSeconds = remainingThrottleSeconds,
                authFeedbackMessage = authFeedbackMessage,
                isVerifyingPin = isVerifyingPin,
                onOpenPinSheet = ::handleOpenPinSheet,
                onClosePinSheet = {
                    setPinSheetVisible(false)
                },
                onRequestDeviceLockRecovery = {
                    launchBiometricPrompt(allowDeviceCredentialFallback = true)
                },
                onSubmitPinForUnlock = ::handleSubmitPinForUnlock,
                onConfigureNewPin = ::handleConfigureNewPin,
                modifier = modifier,
            )
        }

        VaultSettingsDestination.RECYCLE_BIN -> {
            val lockedVaultTrashCount =
                if (isVaultUnlocked) {
                    0
                } else {
                    trashEntities.count { it.originBeforeTrash == MessageStorageState.VAULT_OWNED }
                }
            val visibleTrashMessages =
                trashEntities
                    .filter { isVaultUnlocked || it.originBeforeTrash != MessageStorageState.VAULT_OWNED }
                    .map { it.toDomainModel() }

            RecycleBinReviewScreen(
                trashedMessages = visibleTrashMessages,
                nowMillis = clockMillis(),
                isLoading = isTrashEntitiesLoading,
                onNavigateBack = {
                    authSessionManager.onVaultUserInteraction()
                    setPinSheetVisible(false)
                    authFeedbackMessage = null
                    destination = VaultSettingsDestination.HUB
                },
                onRestoreToInbox = { id ->
                    authSessionManager.onVaultUserInteraction()
                    val target = trashEntities.firstOrNull { it.messageMetaId == id }
                    val isVaultOrigin = target?.originBeforeTrash == MessageStorageState.VAULT_OWNED
                    if (isVaultOrigin && !authSessionManager.isUnlocked.value) {
                        authFeedbackMessage = blockedOffboardingMsg
                        launchBiometricPrompt(allowDeviceCredentialFallback = true)
                    } else {
                        scope.launch {
                            stateMachine.restoreFromTrash(
                                messageMetaIds = listOf(id),
                                destinationOverride = MessageStorageState.PROVIDER_BACKED,
                                allowVaultToCleartext = isVaultOrigin && authSessionManager.isUnlocked.value,
                            )
                            statusBanner = restoredToSmsMsg
                        }
                    }
                },
                onRestoreToVault = { id ->
                    authSessionManager.onVaultUserInteraction()
                    scope.launch {
                        stateMachine.restoreFromTrash(listOf(id), MessageStorageState.VAULT_OWNED)
                        statusBanner = restoredToVaultMsg
                    }
                },
                onEmptyBinClick = {
                    authSessionManager.onVaultUserInteraction()
                    val nonVaultCount =
                        trashEntities.count {
                            it.originBeforeTrash != MessageStorageState.VAULT_OWNED
                        }
                    if (!authSessionManager.isUnlocked.value && nonVaultCount == 0 && lockedVaultTrashCount > 0) {
                        authFeedbackMessage = lockedPurgeRequiresUnlockMsg
                        launchBiometricPrompt(allowDeviceCredentialFallback = true)
                    } else {
                        pendingEmptyBinSource = VaultSettingsDestination.RECYCLE_BIN
                    }
                },
                isVaultUnlocked = isVaultUnlocked,
                lockedVaultTrashCount = lockedVaultTrashCount,
                isPinConfigured = isPinConfigured,
                isBiometricAvailable = isBiometricAvailable,
                showPinSheet = showPinSheet,
                remainingThrottleSeconds = remainingThrottleSeconds,
                authFeedbackMessage = authFeedbackMessage,
                isVerifyingPin = isVerifyingPin,
                onRequestBiometricUnlock = {
                    launchBiometricPrompt(allowDeviceCredentialFallback = true)
                },
                onRequestDeviceLockRecovery = {
                    launchBiometricPrompt(allowDeviceCredentialFallback = true)
                },
                onOpenPinSheet = ::handleOpenPinSheet,
                onClosePinSheet = {
                    setPinSheetVisible(false)
                },
                onSubmitPinForUnlock = ::handleSubmitPinForUnlock,
                onConfigureNewPin = ::handleConfigureNewPin,
                modifier = modifier,
            )
        }

        VaultSettingsDestination.DEFAULT_SMS_OFFBOARDING -> {
            DefaultSmsOffboardingScreen(
                inventory = inventory,
                isLoading = isInventoryLoading,
                onNavigateBack = {
                    authSessionManager.onVaultUserInteraction()
                    setPinSheetVisible(false)
                    authFeedbackMessage = null
                    destination = VaultSettingsDestination.HUB
                },
                onSaveEncryptedBackupClick = {
                    authSessionManager.onVaultUserInteraction()
                    onRequestEncryptedSafBackup()
                },
                onRestoreSelectedAndLaunchSystemPicker = { selectedKeys ->
                    authSessionManager.onVaultUserInteraction()
                    val currentHiddenThreads = inventory?.hiddenThreads.orEmpty()
                    val selectedSummaries =
                        currentHiddenThreads.filter { summary ->
                            HiddenThreadSelectionKey(summary.threadId, summary.storageState) in selectedKeys
                        }
                    val includesVaultKeys =
                        selectedKeys.any { it.storageState == MessageStorageState.VAULT_OWNED } ||
                            selectedSummaries.any { it.hasVaultOrigin }
                    if (includesVaultKeys && !authSessionManager.isUnlocked.value) {
                        authFeedbackMessage = blockedOffboardingMsg
                        launchBiometricPrompt(allowDeviceCredentialFallback = true)
                    } else {
                        scope.launch {
                            val outcome = stateMachine.restoreHiddenThreadsForOffboarding(selectedKeys)
                            val restoredMessagesLabel =
                                context.resources.getQuantityString(
                                    R.plurals.offboarding_restored_hidden_messages_count,
                                    outcome.restoredMessageCount,
                                    outcome.restoredMessageCount,
                                )
                            val restoredAttachmentsLabel =
                                context.resources.getQuantityString(
                                    R.plurals.offboarding_thread_attachments_count,
                                    outcome.restoredMmsAttachmentCount,
                                    outcome.restoredMmsAttachmentCount,
                                )
                            statusBanner =
                                context.resources.getString(
                                    R.string.offboarding_status_restored_format,
                                    restoredMessagesLabel,
                                    restoredAttachmentsLabel,
                                )
                            destination = VaultSettingsDestination.HUB
                            onLaunchSystemDefaultSmsPicker()
                        }
                    }
                },
                isVaultUnlocked = isVaultUnlocked,
                isPinConfigured = isPinConfigured,
                hasPinStorageReadError = hasPinStorageReadError,
                isBiometricAvailable = isBiometricAvailable,
                showPinSheet = showPinSheet,
                remainingThrottleSeconds = remainingThrottleSeconds,
                authFeedbackMessage = authFeedbackMessage,
                isVerifyingPin = isVerifyingPin,
                onRequestBiometricUnlock = {
                    launchBiometricPrompt(allowDeviceCredentialFallback = true)
                },
                onRequestDeviceLockRecovery = {
                    launchBiometricPrompt(allowDeviceCredentialFallback = true)
                },
                onOpenPinSheet = ::handleOpenPinSheet,
                onClosePinSheet = {
                    setPinSheetVisible(false)
                },
                onSubmitPinForUnlock = ::handleSubmitPinForUnlock,
                onConfigureNewPin = ::handleConfigureNewPin,
                modifier = modifier,
            )
        }
    }

    val confirmSource = pendingEmptyBinSource
    if (confirmSource != null) {
        val totalTrashCount = maxOf(trashEntities.size, inventory?.recycleBinMessageCount ?: 0)
        val nonVaultCount =
            trashEntities.count {
                it.originBeforeTrash != MessageStorageState.VAULT_OWNED
            }
        val lockedVaultCount =
            if (isVaultUnlocked) {
                0
            } else {
                trashEntities.size - nonVaultCount
            }
        val impactSummary =
            if (!isVaultUnlocked && lockedVaultCount > 0 && nonVaultCount > 0) {
                val standardLabel =
                    pluralStringResource(
                        R.plurals.recycle_bin_standard_trashed_messages_count,
                        nonVaultCount,
                        nonVaultCount,
                    )
                val lockedLabel =
                    pluralStringResource(
                        R.plurals.recycle_bin_locked_private_items_count,
                        lockedVaultCount,
                        lockedVaultCount,
                    )
                stringResource(
                    R.string.recycle_bin_empty_confirm_body_locked_partial_format,
                    standardLabel,
                    lockedLabel,
                )
            } else {
                pluralStringResource(
                    R.plurals.recycle_bin_empty_confirm_body,
                    totalTrashCount,
                    totalTrashCount,
                )
            }
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.recycle_bin_empty_confirm_title),
            impactSummary = impactSummary,
            confirmLabel = stringResource(R.string.recycle_bin_empty_confirm_cta),
            cancelLabel = stringResource(R.string.recycle_bin_empty_cancel_cta),
            onDismiss = {
                pendingEmptyBinSource = null
            },
            onConfirm = {
                pendingEmptyBinSource = null
                authSessionManager.onVaultUserInteraction()
                scope.launch {
                    if (authSessionManager.isUnlocked.value) {
                        val purged = stateMachine.emptyRecycleBin()
                        statusBanner =
                            context.resources.getQuantityString(
                                R.plurals.bin_status_purged_items,
                                purged,
                                purged,
                            )
                        if (confirmSource == VaultSettingsDestination.RECYCLE_BIN) {
                            destination = VaultSettingsDestination.HUB
                        }
                    } else {
                        val allTrash = dao.getMessagesByState(MessageStorageState.TRASH_OWNED)
                        val nonVaultIds =
                            allTrash
                                .filter { it.originBeforeTrash != MessageStorageState.VAULT_OWNED }
                                .map { it.messageMetaId }
                        val preservedVaultCount = allTrash.size - nonVaultIds.size
                        if (nonVaultIds.isNotEmpty()) {
                            val purged = stateMachine.emptyRecycleBin(specificMessageIds = nonVaultIds)
                            statusBanner =
                                if (preservedVaultCount > 0) {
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
                                    context.resources.getString(
                                        R.string.bin_status_purged_partial_format,
                                        standardPurgedLabel,
                                        remainingPrivateLabel,
                                    )
                                } else {
                                    context.resources.getQuantityString(
                                        R.plurals.bin_status_purged_items,
                                        purged,
                                        purged,
                                    )
                                }
                            if (confirmSource == VaultSettingsDestination.RECYCLE_BIN && preservedVaultCount == 0) {
                                destination = VaultSettingsDestination.HUB
                            }
                        } else if (preservedVaultCount > 0) {
                            authFeedbackMessage = lockedPurgeRequiresUnlockMsg
                            launchBiometricPrompt(allowDeviceCredentialFallback = true)
                        }
                    }
                }
            },
        )
    }
}

private tailrec fun Context.findHostActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findHostActivity()
        else -> null
    }
