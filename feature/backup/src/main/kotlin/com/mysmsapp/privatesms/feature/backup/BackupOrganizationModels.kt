package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.Serializable

/**
 * Explicit allowlist of non-sensitive `app_metadata` keys eligible for `PSMSBK01` backup export and
 * restore. Security-sensitive keys (passphrases, recovery keys, SQLCipher keys, OAuth tokens, PIN
 * hashes, or any unknown key) are strictly excluded on both export and restore.
 */
object BackupSettingsAllowlist {
    const val SIM_SIGNATURE_KEY_PREFIX: String = "sms_signature_sim_"
    const val GROUP_CUSTOM_NAME_KEY_PREFIX: String = "group_custom_name:"
    const val CHAT_THEME_COLOR_KEY_PREFIX: String = "chat_theme_color:"
    const val PASSBOOK_CUSTOM_CATEGORIES_KEY: String = "passbook_custom_categories_json"
    const val PASSBOOK_MERCHANT_CATEGORY_RULES_KEY: String = "passbook_merchant_category_rules_json"
    const val PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY: String =
        PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY
    const val PASSBOOK_CASH_WALLET_OPENING_BALANCE_KEY: String =
        PassbookLocalMetadataJsonCodec.METADATA_KEY_CASH_WALLET_OPENING_BALANCE

    val PASSBOOK_METADATA_KEYS: Set<String> =
        setOf(
            PASSBOOK_CUSTOM_CATEGORIES_KEY,
            PASSBOOK_MERCHANT_CATEGORY_RULES_KEY,
            PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY,
            PASSBOOK_CASH_WALLET_OPENING_BALANCE_KEY,
        )

    val ALLOWED_KEYS: Set<String> =
        setOf(
            "default_inbox_tab",
            "retention_otp_window",
            "retention_promotions_window",
            "retention_blocked_window",
            "retention_spam_window",
            "inbox_swipe_left_action",
            "inbox_swipe_right_action",
            "inbox_swipe_left_override",
            "inbox_swipe_right_override",
            "blocking_quarantine_unknown_senders",
            "sms_delivery_reports_enabled",
            "whole_app_flag_secure_enabled",
            "sms_signature_enabled",
            "sms_signature_global",
            "otp_clipboard_auto_clear_seconds",
            "notification_preview_privacy_mode",
            "notification_hide_sensitive_previews",
            "mms_auto_download_enabled",
            "mms_auto_download_roaming_enabled",
            "multi_recipient_send_mode",
            "sms_simple_characters_enabled",
            "chat_font_size_option",
            "chat_font_scale",
            "custom_quick_replies_v1",
            "search_history_enabled",
            "search_saved_presets_v1",
            "pref_show_iphone_reactions_as_emoji",
            "pref_unanswered_nudges_enabled",
            "pref_inbox_preview_lines",
            "long_sms_to_mms_mode",
            "long_sms_to_mms_custom_threshold",
            "sms_send_delay_seconds",
            "theme_preference",
            "dynamic_color",
            "recent_otp_expiry_minutes",
            PASSBOOK_CUSTOM_CATEGORIES_KEY,
            PASSBOOK_MERCHANT_CATEGORY_RULES_KEY,
            PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY,
            PASSBOOK_CASH_WALLET_OPENING_BALANCE_KEY,
        )

    fun isAllowedKey(key: String): Boolean =
        key in ALLOWED_KEYS ||
            (key.startsWith(SIM_SIGNATURE_KEY_PREFIX) && key.substring(SIM_SIGNATURE_KEY_PREFIX.length).toIntOrNull() != null)

    fun normalizeAllowedValue(
        key: String,
        value: String,
    ): String? {
        if (!isAllowedKey(key)) return null
        if (key == PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY) {
            val day = value.trim().toIntOrNull() ?: return null
            val validRange =
                PassbookLocalMetadataJsonCodec.MIN_FINANCIAL_MONTH_START_DAY..PassbookLocalMetadataJsonCodec.MAX_FINANCIAL_MONTH_START_DAY
            return if (day in validRange) day.toString() else null
        }
        if (key == PASSBOOK_CASH_WALLET_OPENING_BALANCE_KEY) {
            val decoded = PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance(value) ?: return null
            return PassbookLocalMetadataJsonCodec.encodeCashWalletOpeningBalance(decoded).takeIf { it.isNotEmpty() }
        }
        return value
    }

    fun filterAllowed(entries: Map<String, String>): Map<String, String> =
        buildMap(entries.size) {
            for ((key, value) in entries) {
                val normalized = normalizeAllowedValue(key, value) ?: continue
                put(key, normalized)
            }
        }
}

@Serializable
data class ScopedSenderRuleBackupRecord(
    val ruleId: String,
    val normalizedSender: String,
    val displaySender: String,
    val targetCategory: String,
    val scope: String,
    val customFolderName: String? = null,
    val normalizedTemplateHash: String? = null,
    val scopedCompositeKey: String,
    val intentLabelsCsv: String = "",
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
) {
    fun toLegacySenderRuleRecord(): SenderRuleRecord =
        SenderRuleRecord(
            senderPattern = normalizedSender,
            targetCategory = targetCategory,
            updatedAtEpochMs = updatedAtEpochMs,
        )
}

@Serializable
data class BlockRuleBackupRecord(
    val ruleId: String,
    val ruleType: String,
    val pattern: String,
    val normalizedPattern: String,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

@Serializable
data class KeywordSortingRuleBackupRecord(
    val ruleId: String,
    val keyword: String,
    val targetCategory: String,
    val customFolderName: String? = null,
    val matchMode: String,
    val isEnabled: Boolean = true,
    val priority: Int = 0,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

@Serializable
data class CustomFolderBackupRecord(
    val folderId: String,
    val displayName: String,
    val normalizedName: String,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

@Serializable
data class StarredMessageBackupRecord(
    val messageId: String,
    val starredAtEpochMillis: Long,
    val messageFingerprint: String? = null,
    val protocol: String? = null,
)

@Serializable
data class PinnedMessageBackupRecord(
    val threadId: Long,
    val messageId: String,
    val previewText: String,
    val messageTimestampEpochMillis: Long,
    val pinnedAtEpochMillis: Long,
    val messageFingerprint: String? = null,
    val protocol: String? = null,
    val normalizedAddressKey: String? = null,
)

@Serializable
data class SingleMessageOverrideBackupRecord(
    val messageId: String,
    val targetCategory: String,
    val customFolderName: String? = null,
    val updatedAtEpochMs: Long,
    val messageFingerprint: String? = null,
    val protocol: String? = null,
)

@Serializable
data class ThreadTriageStateBackupRecord(
    val threadKey: String,
    val isPinned: Boolean,
    val pinnedAtMillis: Long? = null,
    val isStarred: Boolean = false,
    val isArchived: Boolean = false,
    val isMuted: Boolean = false,
    val updatedAtMillis: Long,
    val normalizedAddressKey: String? = null,
)

@Serializable
data class PassbookTransactionOverrideBackupRecord(
    val transactionId: String,
    val overriddenState: String? = null,
    val overriddenMerchantName: String? = null,
    val updatedAtEpochMillis: Long,
    val sourceMessageFingerprint: String? = null,
    val protocol: String? = null,
    val overriddenAmountPaise: Long? = null,
)

@Serializable
data class PassbookCategoryOverrideBackupRecord(
    val transactionId: String,
    val categoryName: String,
    val updatedAtEpochMillis: Long,
    val sourceMessageFingerprint: String? = null,
    val protocol: String? = null,
)

@Serializable
data class TrustedSenderBackupRecord(
    val trustedId: String,
    val displayAddress: String,
    val normalizedAddress: String,
    val note: String? = null,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

@Serializable
data class PassbookMonthlyBudgetBackupRecord(
    val scopeKey: String,
    val yearMonth: String,
    val limitPaise: Long,
    val dismissedAlertLevel: String? = null,
    val updatedAtEpochMillis: Long,
)

@Serializable
data class PassbookManualCashExpenseBackupRecord(
    val id: String,
    val merchantName: String,
    val amountPaise: Long,
    val category: String? = null,
    val occurredAtEpochMillis: Long,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val updatedAtEpochMillis: Long = occurredAtEpochMillis,
    val state: String = "POSTED_EXPENSE",
    val direction: String = "DEBIT",
)

@Serializable
data class PassbookCategorySplitBackupRecord(
    val categoryKey: String,
    val amountPaise: Long,
    val note: String = "",
)

@Serializable
data class PassbookTransactionAnnotationBackupRecord(
    val transactionId: String,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val updatedAtEpochMillis: Long = 0L,
    val sourceMessageFingerprint: String? = null,
    val protocol: String? = null,
    val excludedFromSpend: Boolean = false,
    val personalSharePaise: Long? = null,
    val categorySplits: List<PassbookCategorySplitBackupRecord> = emptyList(),
)

@Serializable
data class PassbookRefundLinkBackupRecord(
    val refundTransactionId: String,
    val debitTransactionId: String,
    val appliedAmountPaise: Long,
    val updatedAtEpochMillis: Long = 0L,
    val refundSourceMessageFingerprint: String? = null,
    val refundProtocol: String? = null,
    val debitSourceMessageFingerprint: String? = null,
    val debitProtocol: String? = null,
)

interface PassbookRefundLinkBackupDataSource {
    fun passbookRefundLinks(): Flow<PassbookRefundLinkBackupRecord> = emptyFlow()
}

@Serializable
data class PassbookHiddenAccountBackupRecord(
    val accountId: String,
)

@Serializable
data class PassbookAccountNicknameBackupRecord(
    val accountId: String,
    val nickname: String,
)

@Serializable
data class PassbookRecurringCommitmentBackupRecord(
    val merchantKey: String,
    val lifecycleState: String,
    val remainingInstallments: Int? = null,
    val cadenceOverride: String? = null,
    val commitmentKindOverride: String? = null,
    val updatedAtEpochMillis: Long,
)

@Serializable
data class SavedOfferBookmarkBackupRecord(
    val offerId: String,
    val sourceSmsId: String,
    val senderAddress: String,
    val merchantNormalized: String,
    val merchantDisplayName: String,
    val couponCode: String? = null,
    val discountSummary: String,
    val expiryEpochMillis: Long? = null,
    val confidence: Float,
    val status: String,
    val sourceBodyPreview: String,
    val receivedAtEpochMillis: Long,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val category: String = "OTHER",
    val isSaved: Boolean = true,
    val savedAtEpochMillis: Long? = null,
    val sourceMessageFingerprint: String? = null,
    val protocol: String? = null,
)

@Serializable
data class ConversationNotificationPreferenceBackupRecord(
    val threadKey: String,
    val alertLevel: String = "DEFAULT",
    val isMuted: Boolean = false,
    val soundUri: String? = null,
    val vibrationEnabled: Boolean? = null,
    val bypassDnd: Boolean = false,
    val customChannelId: String? = null,
    val updatedAtEpochMillis: Long = 0L,
    val normalizedAddressKey: String? = null,
)

@Serializable
data class ThreadCustomizationBackupRecord(
    val threadKey: String,
    val customGroupName: String? = null,
    val chatThemeColor: String? = null,
    val updatedAtEpochMillis: Long = 0L,
    val normalizedAddressKey: String? = null,
)

@Serializable
data class PendingScheduledSmsPartBackupRecord(
    val partIndex: Int,
    val totalParts: Int,
    val charStartOffset: Int,
    val charEndOffset: Int,
    val state: String,
    val requestCode: Int,
    val attemptCount: Int = 0,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

@Serializable
data class PendingScheduledMmsAttachmentBackupRecord(
    val sortOrder: Int = 0,
    val contentType: String,
    val displayName: String = "",
    val blobSha256: String? = null,
    val plaintextByteSize: Long = 0L,
)

@Serializable
data class PendingScheduledSmsBackupRecord(
    val scheduleUuid: String,
    val conversationId: Long,
    val recipientAddress: String,
    val recipientDisplayName: String,
    val bodyText: String,
    val subId: Int? = null,
    val simLabel: String? = null,
    val scheduledForEpochMillis: Long,
    val exactAlarmGranted: Boolean = false,
    val state: String = "SCHEDULED",
    val attemptCount: Int = 0,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val normalizedRecipientAddress: String? = null,
    val parts: List<PendingScheduledSmsPartBackupRecord> = emptyList(),
    val recurrenceRule: String? = null,
    val isMms: Boolean = false,
    val mmsSubject: String? = null,
    val groupRecipients: List<String> = emptyList(),
    val attachmentCount: Int = 0,
    val attachments: List<PendingScheduledMmsAttachmentBackupRecord> = emptyList(),
)

data class RestoredOrganizationCounts(
    val blockRulesRestored: Int = 0,
    val keywordSortingRulesRestored: Int = 0,
    val customFoldersRestored: Int = 0,
    val starredMessagesRestored: Int = 0,
    val pinnedMessagesRestored: Int = 0,
    val singleMessageOverridesRestored: Int = 0,
    val threadTriageStatesRestored: Int = 0,
    val conversationNotificationPreferencesRestored: Int = 0,
    val pendingScheduledSmsRestored: Int = 0,
    val settingsRestored: Int = 0,
    val passbookTransactionOverridesRestored: Int = 0,
    val passbookCategoryOverridesRestored: Int = 0,
    val trustedSendersRestored: Int = 0,
    val passbookMonthlyBudgetsRestored: Int = 0,
    val passbookManualCashExpensesRestored: Int = 0,
    val passbookTransactionAnnotationsRestored: Int = 0,
    val passbookHiddenAccountsRestored: Int = 0,
    val passbookAccountNicknamesRestored: Int = 0,
    val savedOfferBookmarksRestored: Int = 0,
    val threadCustomizationsRestored: Int = 0,
    val passbookRefundLinksRestored: Int = 0,
    val passbookRecurringCommitmentsRestored: Int = 0,
) {
    val totalItems: Int
        get() =
            blockRulesRestored +
                keywordSortingRulesRestored +
                customFoldersRestored +
                starredMessagesRestored +
                pinnedMessagesRestored +
                singleMessageOverridesRestored +
                threadTriageStatesRestored +
                conversationNotificationPreferencesRestored +
                pendingScheduledSmsRestored +
                settingsRestored +
                passbookTransactionOverridesRestored +
                passbookCategoryOverridesRestored +
                trustedSendersRestored +
                passbookMonthlyBudgetsRestored +
                passbookManualCashExpensesRestored +
                passbookTransactionAnnotationsRestored +
                passbookHiddenAccountsRestored +
                passbookAccountNicknamesRestored +
                savedOfferBookmarksRestored +
                threadCustomizationsRestored +
                passbookRefundLinksRestored +
                passbookRecurringCommitmentsRestored
}

internal data class ParsedCanonicalMessageId(
    val protocol: String,
    val providerId: Long,
    val prefix: String,
) {
    fun formatWithProviderId(newProviderId: Long): String = "$prefix$newProviderId"
}

internal object CanonicalMessageIdCodec {
    const val PROTOCOL_SMS: String = "SMS"
    const val PROTOCOL_MMS: String = "MMS"

    private const val PREFIX_SMS: String = "sms:"
    private const val PREFIX_MMS: String = "mms:"
    private const val PREFIX_TXN: String = "txn_"

    fun smsMessageId(providerId: Long): String = "$PREFIX_SMS$providerId"

    fun parse(messageId: String): ParsedCanonicalMessageId? {
        val trimmed = messageId.trim()
        if (trimmed.isEmpty()) return null
        return when {
            trimmed.startsWith(PREFIX_SMS, ignoreCase = true) -> {
                val id = trimmed.substring(PREFIX_SMS.length).toLongOrNull() ?: return null
                ParsedCanonicalMessageId(
                    protocol = PROTOCOL_SMS,
                    providerId = id,
                    prefix = trimmed.substring(0, PREFIX_SMS.length),
                )
            }
            trimmed.startsWith(PREFIX_MMS, ignoreCase = true) -> {
                val id = trimmed.substring(PREFIX_MMS.length).toLongOrNull() ?: return null
                ParsedCanonicalMessageId(
                    protocol = PROTOCOL_MMS,
                    providerId = id,
                    prefix = trimmed.substring(0, PREFIX_MMS.length),
                )
            }
            else -> {
                val id = trimmed.toLongOrNull() ?: return null
                ParsedCanonicalMessageId(
                    protocol = PROTOCOL_SMS,
                    providerId = id,
                    prefix = "",
                )
            }
        }
    }

    fun formatForProtocol(
        originalMessageId: String,
        protocol: String?,
        newProviderId: Long,
    ): String {
        val parsed = parse(originalMessageId)
        if (parsed != null) {
            return parsed.formatWithProviderId(newProviderId)
        }
        return when (protocol?.uppercase()) {
            PROTOCOL_MMS -> "$PREFIX_MMS$newProviderId"
            PROTOCOL_SMS -> "$PREFIX_SMS$newProviderId"
            else -> newProviderId.toString()
        }
    }

    fun parseTransactionId(transactionId: String): ParsedCanonicalMessageId? {
        val trimmed = transactionId.trim()
        if (!trimmed.startsWith(PREFIX_TXN, ignoreCase = true)) return null
        val txnPrefix = trimmed.substring(0, PREFIX_TXN.length)
        val inner = parse(trimmed.substring(PREFIX_TXN.length)) ?: return null
        return inner.copy(prefix = "$txnPrefix${inner.prefix}")
    }

    fun formatTransactionIdForProtocol(
        originalTransactionId: String,
        protocol: String?,
        newProviderId: Long,
    ): String {
        val parsed = parseTransactionId(originalTransactionId)
        if (parsed != null) {
            return parsed.formatWithProviderId(newProviderId)
        }
        return when (protocol?.uppercase()) {
            PROTOCOL_MMS -> "$PREFIX_TXN$PREFIX_MMS$newProviderId"
            PROTOCOL_SMS -> "$PREFIX_TXN$PREFIX_SMS$newProviderId"
            else -> "$PREFIX_TXN$newProviderId"
        }
    }
}

private const val MMS_INSERT_ADDRESS_PLACEHOLDER = "insert-address-token"
private const val GROUP_PARTICIPANT_SEPARATOR = ","

/**
 * Produces a deterministic thread address key from an MMS message's participant addresses:
 * - For 1:1 MMS threads (1 unique non-placeholder participant), returns that single normalized
 *   address (matching 1:1 SMS threads).
 * - For group MMS threads (2+ unique participants), returns the sorted comma-joined normalized
 *   participant set so group preferences never collide with 1:1 chats.
 */
internal fun canonicalMmsThreadAddressKey(
    rawAddresses: Iterable<String>,
    normalizer: SenderAddressNormalizer,
): String? {
    val participants = sortedSetOf<String>()
    for (raw in rawAddresses) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.equals(MMS_INSERT_ADDRESS_PLACEHOLDER, ignoreCase = true)) {
            continue
        }
        val normalized = normalizer.normalize(trimmed)
        if (normalized.isNotEmpty()) {
            participants.add(normalized)
        }
    }
    if (participants.isEmpty()) return null
    return if (participants.size == 1) {
        participants.first()
    } else {
        participants.joinToString(GROUP_PARTICIPANT_SEPARATOR)
    }
}
