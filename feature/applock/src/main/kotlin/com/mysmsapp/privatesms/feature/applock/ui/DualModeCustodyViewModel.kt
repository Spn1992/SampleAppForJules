package com.mysmsapp.privatesms.feature.applock.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.DualModeMessageMetaEntity
import com.mysmsapp.privatesms.core.model.VaultCandidateSummary
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.applock.DualModeCustodyRepository
import com.mysmsapp.privatesms.feature.applock.PermanentDeleteOutcome
import com.mysmsapp.privatesms.feature.applock.UnvaultOutcome
import com.mysmsapp.privatesms.feature.applock.VaultMigrationOutcome
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class DualModeCustodyViewModel @Inject constructor(
    private val custodyRepository: DualModeCustodyRepository,
    private val smsRoleController: SmsRoleController,
) : ViewModel() {

    private val isRoleHeldFlow = MutableStateFlow(smsRoleController.isSmsRoleHeld())
    private val statusMessageFlow = MutableStateFlow<String?>(null)
    private val pendingVaultCandidateFlow = MutableStateFlow<VaultCandidateSummary?>(null)
    private val isVaultUnlockedFlow = MutableStateFlow(false)
    private val pinErrorFlow = MutableStateFlow<String?>(null)

    val activeInboxMessages: StateFlow<List<DualModeMessageMetaEntity>> =
        custodyRepository.observeActiveInboxMessages()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val recycleBinState: StateFlow<RecycleBinUiState> = combine(
        custodyRepository.observeRecycleBinSummaries(),
        isRoleHeldFlow,
        statusMessageFlow,
        pendingVaultCandidateFlow,
    ) { items, roleHeld, status, candidate ->
        RecycleBinUiState(
            items = items,
            nowEpochMillis = System.currentTimeMillis(),
            isSmsRoleHeld = roleHeld,
            statusAnnouncement = status,
            pendingVaultCandidate = candidate,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), RecycleBinUiState())

    val privateVaultState: StateFlow<PrivateVaultUiState> = combine(
        isVaultUnlockedFlow,
        custodyRepository.observeVaultThreadSummaries(),
        isRoleHeldFlow,
        statusMessageFlow,
        pinErrorFlow,
    ) { unlocked, threads, roleHeld, status, pinErr ->
        PrivateVaultUiState(
            isUnlocked = unlocked,
            threads = threads,
            isSmsRoleHeld = roleHeld,
            statusAnnouncement = status,
            pinError = pinErr,
            pendingVaultCandidate = pendingVaultCandidateFlow.value,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), PrivateVaultUiState())

    fun refreshRoleAndSync() {
        val held = smsRoleController.isSmsRoleHeld()
        isRoleHeldFlow.value = held
        if (held) {
            viewModelScope.launch {
                custodyRepository.syncFromTelephonyProvider()
            }
        }
    }

    fun softDeleteConversation(conversationKey: String) {
        viewModelScope.launch {
            val count = custodyRepository.softDeleteConversationToRecycleBin(conversationKey)
            if (count > 0) {
                statusMessageFlow.value = "Moved conversation to 30-day Recycle Bin."
            }
        }
    }

    fun restoreTrashedItem(messageId: Long) {
        viewModelScope.launch {
            val restored = custodyRepository.restoreMessagesFromRecycleBin(listOf(messageId))
            if (restored > 0) {
                statusMessageFlow.value = "Restored message to Inbox."
            }
        }
    }

    fun deletePermanentlyNow(messageId: Long) {
        viewModelScope.launch {
            when (custodyRepository.deletePermanentlyNow(listOf(messageId))) {
                PermanentDeleteOutcome.PausedRoleNotHeld -> {
                    isRoleHeldFlow.value = false
                    statusMessageFlow.value = "Restore default SMS access to delete permanently."
                }
                is PermanentDeleteOutcome.Deleted -> {
                    statusMessageFlow.value = "Permanently deleted from Android SMS storage."
                }
            }
        }
    }

    fun emptyRecycleBinNow() {
        viewModelScope.launch {
            when (val outcome = custodyRepository.emptyRecycleBinNow()) {
                PermanentDeleteOutcome.PausedRoleNotHeld -> {
                    isRoleHeldFlow.value = false
                    statusMessageFlow.value = "Restore default SMS access to empty Recycle Bin."
                }
                is PermanentDeleteOutcome.Deleted -> {
                    statusMessageFlow.value =
                        "Permanently deleted ${outcome.localRowsDeleted} Recycle Bin messages."
                }
            }
        }
    }

    fun requestMoveToPrivateVault(conversationKey: String) {
        viewModelScope.launch {
            pendingVaultCandidateFlow.value =
                custodyRepository.buildVaultCandidateSummary(conversationKey)
        }
    }

    fun dismissMoveToPrivateVaultSheet() {
        pendingVaultCandidateFlow.value = null
    }

    fun confirmMoveToPrivateVault() {
        val candidate = pendingVaultCandidateFlow.value ?: return
        viewModelScope.launch {
            pendingVaultCandidateFlow.value = null
            when (
                val outcome = custodyRepository.moveConversationToPrivateVault(
                    conversationKey = candidate.conversationKey,
                    confirmedByUser = true,
                )
            ) {
                is VaultMigrationOutcome.MovedToVault -> {
                    statusMessageFlow.value =
                        "Encrypted ${outcome.vaultedMessageCount} messages in Private Vault and removed from Android SMS storage."
                }
                VaultMigrationOutcome.RoleSmsRequired -> {
                    isRoleHeldFlow.value = false
                    statusMessageFlow.value = "Default SMS access is required to remove system SMS copies."
                }
                VaultMigrationOutcome.ConfirmationRequired,
                VaultMigrationOutcome.NothingToVault,
                -> Unit
            }
        }
    }

    fun unlockVaultWithPin(pin: String) {
        val cleaned = pin.trim()
        if (cleaned.length >= 4 && cleaned.all { it.isDigit() }) {
            pinErrorFlow.value = null
            isVaultUnlockedFlow.value = true
        } else {
            pinErrorFlow.value = "Enter a valid 4+ digit PIN to view vaulted chats."
        }
    }

    fun lockVault() {
        isVaultUnlockedFlow.value = false
        pinErrorFlow.value = null
    }

    fun unvaultConversation(conversationKey: String) {
        viewModelScope.launch {
            when (val outcome = custodyRepository.unvaultConversationToTelephony(conversationKey)) {
                is UnvaultOutcome.RestoredToTelephony -> {
                    statusMessageFlow.value =
                        "Restored ${outcome.restoredMessageCount} messages back to Android SMS storage."
                }
                UnvaultOutcome.RoleSmsRequired -> {
                    isRoleHeldFlow.value = false
                    statusMessageFlow.value = "Default SMS access is required to restore messages to Inbox."
                }
                UnvaultOutcome.NothingToUnvault -> Unit
            }
        }
    }
}
