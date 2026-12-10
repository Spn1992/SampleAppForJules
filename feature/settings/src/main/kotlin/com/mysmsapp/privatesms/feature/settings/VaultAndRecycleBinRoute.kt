package com.mysmsapp.privatesms.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

enum class VaultSettingsDestination {
    HUB,
    PRIVATE_VAULT,
    RECYCLE_BIN,
    DEFAULT_SMS_OFFBOARDING,
}

/**
 * Stateful Compose route connecting [VaultTrashStateMachine], [VaultAuthSessionManager],
 * and [DefaultSmsRoleController] across the Vault & Recycle Bin hub, Private Vault,
 * Recycle Bin review, and Guided Default-SMS Offboarding flow.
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
    clockMillis: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var destination by remember { mutableStateOf(VaultSettingsDestination.HUB) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    val isVaultUnlocked by authSessionManager.isUnlocked.collectAsState()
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
        )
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
                onManageVaultClick = { destination = VaultSettingsDestination.PRIVATE_VAULT },
                onReviewRecycleBinClick = { destination = VaultSettingsDestination.RECYCLE_BIN },
                onEmptyRecycleBinClick = {
                    scope.launch {
                        val purged = stateMachine.emptyRecycleBin()
                        statusBanner = "Permanently purged $purged Recycle Bin items."
                    }
                },
                onRestoreOrBackupBeforeSwitchingClick = {
                    destination = VaultSettingsDestination.DEFAULT_SMS_OFFBOARDING
                },
                onCheckDefaultSmsStatusClick = {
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
                vaultMessages = vaultEntities.map { it.toDomainModel() },
                onNavigateBack = { destination = VaultSettingsDestination.HUB },
                onRequestBiometricUnlock = { authSessionManager.unlockWithBiometricSuccess() },
                onUnvaultMessageToInbox = { id ->
                    scope.launch {
                        stateMachine.unvaultToInbox(listOf(id))
                        statusBanner = "Conversation restored to Android SMS storage."
                    }
                },
                onMoveVaultMessageToTrash = { id ->
                    scope.launch {
                        stateMachine.moveToTrash(listOf(id))
                        statusBanner = "Moved private message to encrypted Recycle Bin."
                    }
                },
                modifier = modifier,
            )
        }

        VaultSettingsDestination.RECYCLE_BIN -> {
            RecycleBinReviewScreen(
                trashedMessages = trashEntities.map { it.toDomainModel() },
                nowMillis = clockMillis(),
                onNavigateBack = { destination = VaultSettingsDestination.HUB },
                onRestoreToInbox = { id ->
                    scope.launch {
                        stateMachine.restoreFromTrash(listOf(id), MessageStorageState.PROVIDER_BACKED)
                        statusBanner = "Message restored to Android SMS storage."
                    }
                },
                onRestoreToVault = { id ->
                    scope.launch {
                        stateMachine.restoreFromTrash(listOf(id), MessageStorageState.VAULT_OWNED)
                        statusBanner = "Message restored to Private Vault."
                    }
                },
                onEmptyBinClick = {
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
                onNavigateBack = { destination = VaultSettingsDestination.HUB },
                onSaveEncryptedBackupClick = onRequestEncryptedSafBackup,
                onRestoreSelectedAndLaunchSystemPicker = { selectedKeys ->
                    scope.launch {
                        val outcome = stateMachine.restoreHiddenThreadsForOffboarding(selectedKeys)
                        statusBanner =
                            "Restored ${outcome.restoredMessageCount} hidden messages (${outcome.restoredMmsAttachmentCount} attachments) to Android SMS storage."
                        destination = VaultSettingsDestination.HUB
                        onLaunchSystemDefaultSmsPicker()
                    }
                },
                modifier = modifier,
            )
        }
    }
}
