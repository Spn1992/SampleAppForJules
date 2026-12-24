package com.mysmsapp.privatesms.core.model

/**
 * Domain representation of a message record tracked in `:core:database` (`MessageMeta`).
 */
data class MessageMetaRecord(
    val messageMetaId: Long,
    val threadId: Long,
    val address: String,
    val protocol: MessageProtocol,
    val providerMessageId: Long?,
    val storageState: MessageStorageState,
    val originBeforeTrash: MessageStorageState?,
    val timestampMillis: Long,
    val isRead: Boolean,
    val displayTitle: String,
    val previewSummary: String,
    val attachmentCount: Int,
    val mmsPhotoCount: Int,
    val trashedAtMillis: Long?,
    val purgeEligibleAtMillis: Long?,
    val subscriptionId: Int? = null,
    val simSlot: Int? = null,
    val isOutbound: Boolean? = null,
) {
    fun canonicalMessageId(): String? {
        val providerId = providerMessageId ?: return null
        return when (protocol) {
            MessageProtocol.SMS -> "sms:$providerId"
            MessageProtocol.MMS -> "mms:$providerId"
        }
    }

    fun remainingDaysUntilPurge(nowMillis: Long): Int {
        val purgeAt = purgeEligibleAtMillis ?: return 0
        val remainingMillis = (purgeAt - nowMillis).coerceAtLeast(0L)
        val dayMillis = 24L * 60L * 60L * 1000L
        return ((remainingMillis + dayMillis - 1L) / dayMillis).toInt()
    }
}

/**
 * Aggregated inventory state powering the `Vault & Recycle Bin` screen, role banners,
 * and the guided Default-SMS offboarding flow.
 */
data class VaultTrashInventory(
    val vaultConversationCount: Int,
    val vaultMessageCount: Int,
    val vaultMmsPhotoCount: Int,
    val isVaultBiometricLocked: Boolean,
    val recycleBinMessageCount: Int,
    val recycleBinMmsCount: Int,
    val recycleBinLeadItemTitle: String?,
    val hiddenThreads: List<HiddenThreadSummary>,
) {
    val totalHiddenMessageCount: Int
        get() = vaultMessageCount + recycleBinMessageCount

    val hasHiddenItems: Boolean
        get() = totalHiddenMessageCount > 0
}

data class HiddenThreadSummary(
    val threadId: Long,
    val displayTitle: String,
    val addressSummary: String,
    val storageState: MessageStorageState,
    val messageIds: List<Long>,
    val messageCount: Int,
    val mmsAttachmentCount: Int,
    val latestTimestampMillis: Long,
    val hasVaultOrigin: Boolean = storageState == MessageStorageState.VAULT_OWNED,
)

data class OffboardingRestoreOutcome(
    val restoredMessageCount: Int,
    val restoredThreadCount: Int,
    val restoredMmsAttachmentCount: Int,
    val remainingHiddenMessageCount: Int,
)
