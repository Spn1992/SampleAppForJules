package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.Serializable

@Serializable
data class SmsMessageRecord(
    val address: String,
    val timestampEpochMs: Long,
    val body: String,
    val isIncoming: Boolean = true,
    val simSlot: Int = 1,
    val isStarred: Boolean = false,
    val category: String = "Personal",
    val labels: List<String> = emptyList(),
    val providerMessageId: Long? = null,
    val smsType: Int? = null,
    val isRead: Boolean = true,
    val isSeen: Boolean = true,
)

@Serializable
data class SenderRuleRecord(
    val senderPattern: String,
    val targetCategory: String,
    val updatedAtEpochMs: Long,
)

@Serializable
data class ReminderScheduleRecord(
    val scheduleId: String,
    val triggerEpochMillis: Long,
    val firedAtEpochMillis: Long? = null,
    val snoozedUntilMillis: Long? = null,
)

@Serializable
data class ReminderRecord(
    val id: String,
    val title: String,
    val dueEpochMs: Long,
    val amountMinorUnits: Long? = null,
    val sourceMessageFingerprint: String? = null,
    val reminderType: String = ReminderType.BILL.name,
    val status: String = ReminderStatus.ACTIVE.name,
    val providerName: String? = null,
    val recurrenceRule: String? = null,
    val schedules: List<ReminderScheduleRecord> = emptyList(),
)

@Serializable
data class FinanceTransactionRecord(
    val id: String,
    val institution: String,
    val isCredit: Boolean,
    val amountMinorUnits: Long,
    val currency: String = "INR",
    val maskedAccountLast4: String,
    val timestampEpochMs: Long,
    val sourceMessageFingerprint: String,
    val merchantOrPayee: String? = null,
    val availableBalancePaise: Long? = null,
    val referenceId: String? = null,
    val accountKind: String = AccountKind.BANK_ACCOUNT.name,
    val state: String = FinancialTransactionState.POSTED_EXPENSE.name,
    val mandateStatus: String = MandateLifecycleStatus.NONE.name,
    val paymentRail: String = PaymentRail.UPI.name,
    val availableLimitAfterPaise: Long? = null,
    val maxMandateCapPaise: Long? = null,
    val scheduledDebitEpochMillis: Long? = null,
    val umnOrMandateRef: String? = null,
    val rrn: String? = null,
    val counterpartyLast4: String? = null,
    val userOverridden: Boolean = false,
)

@Serializable
data class UserTransactionOverrideRecord(
    val transactionId: String,
    val overriddenState: String? = null,
    val overriddenMerchantName: String? = null,
    val updatedAtEpochMs: Long,
)

@Serializable
data class MmsAddressRecord(
    val type: Int,
    val address: String,
)

@Serializable
data class MmsPartRecord(
    val seq: Int = 0,
    val contentType: String,
    val fileName: String = "",
    val inlineText: String? = null,
    val blobSha256: String? = null,
    val byteSize: Long = 0L,
)

@Serializable
data class MmsMessageRecord(
    val timestampEpochMs: Long,
    val messageBox: Int,
    val messageId: String? = null,
    val subject: String? = null,
    val addresses: List<MmsAddressRecord> = emptyList(),
    val parts: List<MmsPartRecord> = emptyList(),
    val simSlot: Int = 1,
    val isStarred: Boolean = false,
    val category: String = "Personal",
    val labels: List<String> = emptyList(),
    val providerMessageId: Long? = null,
)

@Serializable
data class SidecarBlobReference(
    val sha256Hex: String,
    val keyBase64: String,
    val originBackupId: String,
    val plaintextSizeBytes: Long,
    val encryptedSizeBytes: Long = 0L,
    val contentType: String = "application/octet-stream",
)

@Serializable
data class BackupPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val createdAtEpochMs: Long,
    val appVersion: String = "1.0.0",
    val messages: List<SmsMessageRecord>,
    val mmsMessages: List<MmsMessageRecord> = emptyList(),
    val senderRules: List<SenderRuleRecord> = emptyList(),
    val reminders: List<ReminderRecord> = emptyList(),
    val financeTransactions: List<FinanceTransactionRecord> = emptyList(),
    val transactionOverrides: List<UserTransactionOverrideRecord> = emptyList(),
    val settings: Map<String, String> = emptyMap(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

enum class SafProviderType(val displayLabel: String) {
    LOCAL_STORAGE("Local storage"),
    SYNCTHING("Syncthing"),
    NEXTCLOUD("Nextcloud"),
    GOOGLE_DRIVE_PROVIDER("Google Drive"),
    CUSTOM_PROVIDER("Document provider"),
}

@Serializable
data class SafFolderConfig(
    val treeUri: String,
    val displayPath: String,
    val providerType: SafProviderType,
    val hasPersistedReadWritePermission: Boolean,
    val lastVerifiedEpochMs: Long? = null,
    val lastArchiveSizeBytes: Long? = null,
    val lastArchiveFileName: String? = null,
) {
    val formattedFolderLabel: String
        get() = when (providerType) {
            SafProviderType.LOCAL_STORAGE -> "$displayPath (Local)"
            else -> "$displayPath (${providerType.displayLabel})"
        }
}

enum class DriveSyncScopeMode(
    val oauthScope: String,
    val title: String,
    val subtitle: String,
    val locksToKeystore: Boolean,
) {
    DRIVE_FILE_VISIBLE(
        oauthScope = "https://www.googleapis.com/auth/drive.file",
        title = "Visible Drive folder (drive.file)",
        subtitle = "Downloadable in browser if APK signing key changes",
        locksToKeystore = false,
    ),
    DRIVE_APPDATA_HIDDEN(
        oauthScope = "https://www.googleapis.com/auth/drive.appdata",
        title = "Hidden appDataFolder",
        subtitle = "Locks backups to current Cloud project & keystore",
        locksToKeystore = true,
    ),
}

enum class OAuthPublishingMode {
    TESTING,
    PRODUCTION,
}

enum class DriveOAuthErrorType {
    NONE,
    INVALID_GRANT,
    CLIENT_USER_MISMATCH,
    NETWORK_UNAVAILABLE,
}

enum class DriveTokenHealthState {
    HEALTHY,
    EXPIRING_SOON,
    EXPIRED_TESTING_WINDOW,
    AUTH_ERROR,
}

@Serializable
data class DriveSyncStatus(
    val enabled: Boolean = false,
    val scopeMode: DriveSyncScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
    val publishingMode: OAuthPublishingMode = OAuthPublishingMode.TESTING,
    val tokenIssuedAtEpochMs: Long? = null,
    val lastSyncedEpochMs: Long? = null,
    val lastErrorType: DriveOAuthErrorType = DriveOAuthErrorType.NONE,
    val remoteFolderId: String? = null,
)

enum class ScheduleFrequency(val label: String) {
    MANUAL("Manual only"),
    DAILY("Daily"),
    WEEKLY("Weekly"),
}

@Serializable
data class BackupScheduleConfig(
    val frequency: ScheduleFrequency = ScheduleFrequency.DAILY,
    val hourOfDay: Int = 2,
    val minute: Int = 0,
    val wifiOnlyForDriveMirror: Boolean = true,
    val chargingOnly: Boolean = false,
    val keepLastN: Int = 10,
) {
    fun formatSummary(): String {
        if (frequency == ScheduleFrequency.MANUAL) {
            return "Manual backups only"
        }
        val hour12 = when {
            hourOfDay == 0 -> 12
            hourOfDay > 12 -> hourOfDay - 12
            else -> hourOfDay
        }
        val amPm = if (hourOfDay < 12) "AM" else "PM"
        val timeFormatted = "%02d:%02d %s".format(hour12, minute, amPm)
        val networkSuffix = if (wifiOnlyForDriveMirror) " · Wi-Fi only" else ""
        return "${frequency.label} at $timeFormatted$networkSuffix"
    }
}

enum class ConflictResolutionPolicy {
    REQUIRE_USER_CONFIRMATION,
    KEEP_EXISTING,
    OVERWRITE_CONFIRMED,
}

@Serializable
data class RestoreSummary(
    val totalInArchive: Int,
    val messagesInserted: Int,
    val duplicatesSkipped: Int,
    val conflictsPreserved: Int,
    val conflictsOverwritten: Int,
    val rulesMerged: Int,
    val remindersMerged: Int,
    val financeRecordsMerged: Int,
    val verifiedPayloadSha256: String,
    val mmsMessagesInArchive: Int = 0,
    val mmsMessagesInserted: Int = 0,
    val mmsDuplicatesSkipped: Int = 0,
    val attachmentsRestored: Int = 0,
    val missingAttachments: Int = 0,
    val warnings: List<String> = emptyList(),
)
