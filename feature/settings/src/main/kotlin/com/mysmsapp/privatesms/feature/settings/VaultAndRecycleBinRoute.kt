package com.mysmsapp.privatesms.feature.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.AndroidXVaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class VaultSettingsDestination {
    HUB,
    PRIVATE_VAULT,
    RECYCLE_BIN,
    DEFAULT_SMS_OFFBOARDING,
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

    var destination by remember { mutableStateOf(VaultSettingsDestination.HUB) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var showPinSheet by remember { mutableStateOf(false) }
    var authFeedbackMessage by remember { mutableStateOf<String?>(null) }
    var isVerifyingPin by remember { mutableStateOf(false) }

    val isVaultUnlocked by authSessionManager.isUnlocked.collectAsState()
    val isPinConfigured by authSessionManager.isPinConfigured.collectAsState()
    val throttledUntilMillis by authSessionManager.throttledUntilMillis.collectAsState()
    var remainingThrottleSeconds by remember { mutableLongStateOf(0L) }

    val promptTitle = stringResource(R.string.vault_biometric_prompt_title)
    val promptSubtitle = stringResource(R.string.vault_biometric_prompt_subtitle)
    val promptNegative = stringResource(R.string.vault_biometric_prompt_negative)
    val biometricCancelledMsg = stringResource(R.string.vault_biometric_cancelled)
    val biometricUnavailableMsg = stringResource(R.string.vault_biometric_unavailable)
    val biometricFailedMsg = stringResource(R.string.vault_biometric_failed)
    val invalidPinMsg = stringResource(R.string.vault_pin_error_invalid)
    val blockedOffboardingMsg = stringResource(R.string.offboarding_vault_restore_blocked)

    // Auto-lock immediately when host lifecycle enters ON_STOP; re-check timeout on ON_RESUME.
    DisposableEffect(lifecycleOwner, authSessionManager) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> authSessionManager.lockSession()
                Lifecycle.Event.ON_RESUME -> authSessionManager.checkAutoLockOnTimeout()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Periodic inactivity timeout check while unlocked.
    LaunchedEffect(isVaultUnlocked, authSessionManager) {
        while (isVaultUnlocked) {
            authSessionManager.checkAutoLockOnTimeout()
            if (!authSessionManager.isUnlocked.value) break
            delay(1_000L)
        }
    }

    // Live countdown ticker for progressive PIN lockout throttling.
    LaunchedEffect(throttledUntilMillis, authSessionManager) {
        while (true) {
            val remainingMs = authSessionManager.remainingThrottleMillis(clockMillis())
            remainingThrottleSeconds = if (remainingMs > 0L) {
                ceil(remainingMs / 1000.0).toLong()
            } else {
                0L
            }
            if (remainingMs <= 0L) break
            delay(250L)
        }
    }

    // Reset transient auth UI state once unlocked.
    LaunchedEffect(isVaultUnlocked) {
        if (isVaultUnlocked) {
            showPinSheet = false
            authFeedbackMessage = null
        }
    }

    fun launchBiometricPrompt(allowDeviceCredentialFallback: Boolean) {
        val activity = context.findHostActivity()
        if (activity == null) {
            authFeedbackMessage = biometricUnavailableMsg
            showPinSheet = true
            return
        }
        biometricAuthenticator.authenticate(
            activity = activity,
            request = VaultBiometricPromptRequest(
                title = promptTitle,
                subtitle = promptSubtitle,
                negativeButtonText = promptNegative,
                allowDeviceCredentialFallback = allowDeviceCredentialFallback,
            ),
            onResult = { result ->
                when (result) {
                    VaultBiometricAuthResult.Succeeded -> {
                        authFeedbackMessage = null
                        showPinSheet = false
                        authSessionManager.unlockWithBiometricSuccess()
                    }

                    VaultBiometricAuthResult.Cancelled -> {
                        authFeedbackMessage = biometricCancelledMsg
                    }

                    VaultBiometricAuthResult.Unavailable -> {
                        authFeedbackMessage = biometricUnavailableMsg
                        showPinSheet = true
                    }

                    is VaultBiometricAuthResult.Failed -> {
                        authFeedbackMessage = biometricFailedMsg
                    }
                }
            },
        )
    }

    fun handleSubmitPinForUnlock(pin: CharArray) {
        if (isVerifyingPin) {
            SecretMemory.zeroize(pin)
            return
        }
        isVerifyingPin = true
        scope.launch {
            try {
                val matched = withContext(Dispatchers.Default) {
                    authSessionManager.unlockWithPin(pin)
                }
                if (matched) {
                    authFeedbackMessage = null
                    showPinSheet = false
                } else {
                    val remainingMs = authSessionManager.remainingThrottleMillis(clockMillis())
                    remainingThrottleSeconds = if (remainingMs > 0L) {
                        ceil(remainingMs / 1000.0).toLong()
                    } else {
                        0L
                    }
                    authFeedbackMessage = invalidPinMsg
                }
            } finally {
                SecretMemory.zeroize(pin)
                isVerifyingPin = false
            }
        }
    }

    fun handleConfigureNewPin(pin: CharArray) {
        if (isVerifyingPin) {
            SecretMemory.zeroize(pin)
            return
        }
        isVerifyingPin = true
        scope.launch {
            val verifyCopy = pin.copyOf()
            try {
                val unlocked = withContext(Dispatchers.Default) {
                    authSessionManager.configureVaultPin(pin)
                    authSessionManager.unlockWithPin(verifyCopy)
                }
                if (unlocked) {
                    authFeedbackMessage = null
                    showPinSheet = false
                }
            } finally {
                SecretMemory.zeroize(pin)
                SecretMemory.zeroize(verifyCopy)
                isVerifyingPin = false
            }
        }
    }

    val biometricLockedFlow = remember(authSessionManager) {
        authSessionManager.isUnlocked.map { unlocked -> !unlocked }
    }
    val inventory by stateMachine.observeInventory(biometricLockedFlow).collectAsState(
        initial = VaultTrashInventory(
            vaultConversationCount = 0,
            vaultMessageCount = 0,
            vaultMmsPhotoCount = 0,
            isVaultBiometricLocked = !isVaultUnlocked,
            recycleBinMessageCount = 0,
            recycleBinMmsCount = 0,
            recycleBinLeadItemTitle = null,
            hiddenThreads = emptyList(),
        ),
    )
    val vaultEntities by dao.observeMessagesByState(MessageStorageState.VAULT_OWNED)
        .collectAsState(initial = emptyList())
    val trashEntities by dao.observeMessagesByState(MessageStorageState.TRASH_OWNED)
        .collectAsState(initial = emptyList())

    when (destination) {
        VaultSettingsDestination.HUB -> {
            VaultAndRecycleBinScreen(
                inventory = inventory,
                statusMessage = statusBanner,
                onNavigateBack = onNavigateUpFromHub,
                onManageVaultClick = {
                    authSessionManager.onUserInteraction()
                    authFeedbackMessage = null
                    showPinSheet = false
                    destination = VaultSettingsDestination.PRIVATE_VAULT
                },
                onReviewRecycleBinClick = {
                    authSessionManager.onUserInteraction()
                    destination = VaultSettingsDestination.RECYCLE_BIN
                },
                onEmptyRecycleBinClick = {
                    authSessionManager.onUserInteraction()
                    scope.launch {
                        val purged = stateMachine.emptyRecycleBin()
                        statusBanner = "Permanently purged $purged Recycle Bin items."
                    }
                },
                onRestoreOrBackupBeforeSwitchingClick = {
                    authSessionManager.onUserInteraction()
                    authFeedbackMessage = null
                    showPinSheet = false
                    destination = VaultSettingsDestination.DEFAULT_SMS_OFFBOARDING
                },
                onCheckDefaultSmsStatusClick = {
                    authSessionManager.onUserInteraction()
                    val state = roleController.refreshRoleState()
                    statusBanner = if (state.isDefaultSmsApp) {
                        "Default SMS status: Active (${state.ourPackageName})"
                    } else {
                        "Default SMS status: Inactive (sync paused until re-enabled)"
                    }
                },
                modifier = modifier,
            )
        }

        VaultSettingsDestination.PRIVATE_VAULT -> {
            PrivateVaultManagementScreen(
                isUnlocked = isVaultUnlocked,
                vaultMessages = if (isVaultUnlocked) vaultEntities.map { it.toDomainModel() } else emptyList(),
                onNavigateBack = {
                    authSessionManager.onUserInteraction()
                    showPinSheet = false
                    authFeedbackMessage = null
                    destination = VaultSettingsDestination.HUB
                },
                onRequestBiometricUnlock = {
                    launchBiometricPrompt(allowDeviceCredentialFallback = true)
                },
                onUnvaultMessageToInbox = { id ->
                    authSessionManager.onUserInteraction()
                    if (authSessionManager.isUnlocked.value) {
                        scope.launch {
                            stateMachine.unvaultToInbox(listOf(id))
                            statusBanner = "Conversation restored to Android SMS storage."
                        }
                    }
                },
                onMoveVaultMessageToTrash = { id ->
                    authSessionManager.onUserInteraction()
                    if (authSessionManager.isUnlocked.value) {
                        scope.launch {
                            stateMachine.moveToTrash(listOf(id))
                            statusBanner = "Moved private message to encrypted Recycle Bin."
                        }
                    }
                },
                isPinConfigured = isPinConfigured,
                showPinSheet = showPinSheet,
                remainingThrottleSeconds = remainingThrottleSeconds,
                authFeedbackMessage = authFeedbackMessage,
                isVerifyingPin = isVerifyingPin,
                onOpenPinSheet = {
                    authFeedbackMessage = null
                    showPinSheet = true
                },
                onClosePinSheet = {
                    showPinSheet = false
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
            RecycleBinReviewScreen(
                trashedMessages = trashEntities.map { it.toDomainModel() },
                nowMillis = clockMillis(),
                onNavigateBack = {
                    authSessionManager.onUserInteraction()
                    destination = VaultSettingsDestination.HUB
                },
                onRestoreToInbox = { id ->
                    authSessionManager.onUserInteraction()
                    scope.launch {
                        stateMachine.restoreFromTrash(listOf(id), MessageStorageState.PROVIDER_BACKED)
                        statusBanner = "Message restored to Android SMS storage."
                    }
                },
                onRestoreToVault = { id ->
                    authSessionManager.onUserInteraction()
                    scope.launch {
                        stateMachine.restoreFromTrash(listOf(id), MessageStorageState.VAULT_OWNED)
                        statusBanner = "Message restored to Private Vault."
                    }
                },
                onEmptyBinClick = {
                    authSessionManager.onUserInteraction()
                    scope.launch {
                        val purged = stateMachine.emptyRecycleBin()
                        statusBanner = "Permanently purged $purged Recycle Bin items."
                        destination = VaultSettingsDestination.HUB
                    }
                },
                modifier = modifier,
            )
        }

        VaultSettingsDestination.DEFAULT_SMS_OFFBOARDING -> {
            DefaultSmsOffboardingScreen(
                inventory = inventory,
                onNavigateBack = {
                    authSessionManager.onUserInteraction()
                    showPinSheet = false
                    authFeedbackMessage = null
                    destination = VaultSettingsDestination.HUB
                },
                onSaveEncryptedBackupClick = {
                    authSessionManager.onUserInteraction()
                    onRequestEncryptedSafBackup()
                },
                onRestoreSelectedAndLaunchSystemPicker = { selectedKeys ->
                    authSessionManager.onUserInteraction()
                    val includesVaultKeys = selectedKeys.any { it.storageState == MessageStorageState.VAULT_OWNED }
                    if (includesVaultKeys && !authSessionManager.isUnlocked.value) {
                        authFeedbackMessage = blockedOffboardingMsg
                        launchBiometricPrompt(allowDeviceCredentialFallback = true)
                    } else {
                        scope.launch {
                            val outcome = stateMachine.restoreHiddenThreadsForOffboarding(selectedKeys)
                            statusBanner =
                                "Restored ${outcome.restoredMessageCount} hidden messages (${outcome.restoredMmsAttachmentCount} attachments) to Android SMS storage."
                            destination = VaultSettingsDestination.HUB
                            onLaunchSystemDefaultSmsPicker()
                        }
                    }
                },
                isVaultUnlocked = isVaultUnlocked,
                isPinConfigured = isPinConfigured,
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
                onOpenPinSheet = {
                    authFeedbackMessage = null
                    showPinSheet = true
                },
                onClosePinSheet = {
                    showPinSheet = false
                },
                onSubmitPinForUnlock = ::handleSubmitPinForUnlock,
                onConfigureNewPin = ::handleConfigureNewPin,
                modifier = modifier,
            )
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
