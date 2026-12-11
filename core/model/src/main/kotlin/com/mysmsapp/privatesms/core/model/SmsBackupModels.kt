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
data class ReminderRecord(
    val id: String,
    val title: String,
    val dueEpochMs: Long,
    val amountMinorUnits: Long? = null,
    val sourceMessageFingerprint: String? = null,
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
)

@Serializable
data class VaultedSmsBackupRecord(
    val conversationKey: String,
    val displayTitle: String,
    val originalThreadId: Long,
    val address: String,
    val body: String,
    val dateEpochMillis: Long,
    val dateSentEpochMillis: Long = 0L,
    val messageType: Int = 1,
    val readFlag: Int = 1,
    val seen: Int = 1,
    val statusCode: Int = -1,
    val protocolCode: Int? = null,
    val subject: String? = null,
    val serviceCenter: String? = null,
    val replyPathPresent: Int? = null,
    val locked: Int = 0,
    val errorCode: Int = 0,
    val subId: Int = -1,
    val isStarred: Boolean = false,
    val restoreFingerprint: String,
    val vaultedAtEpochMillis: Long,
)

@Serializable
data class VaultedMmsAddrBackupRecord(
    val address: String,
    val addrType: Int,
    val charset: Int = 106,
    val contactId: Long? = null,
)

@Serializable
data class VaultedMmsPartBackupRecord(
    val seq: Int,
    val contentType: String,
    val name: String? = null,
    val charset: Int? = null,
    val contentDisposition: String? = null,
    val fileName: String? = null,
    val contentId: String? = null,
    val contentLocation: String? = null,
    val contentTypeStart: Int? = null,
    val contentTypeType: String? = null,
    val inlineText: String? = null,
    val binaryPayloadBase64: String? = null,
    val plaintextSha256Hex: String,
    val plaintextByteSize: Long,
)

@Serializable
data class VaultedMmsBackupRecord(
    val conversationKey: String,
    val displayTitle: String,
    val previewSnippet: String,
    val originalThreadId: Long,
    val senderAddress: String,
    val dateEpochMillis: Long,
    val dateSentEpochMillis: Long = 0L,
    val messageBox: Int = 1,
    val readFlag: Int = 1,
    val seen: Int = 1,
    val mmsMessageId: String? = null,
    val subject: String? = null,
    val subjectCharset: Int? = null,
    val contentType: String? = "application/vnd.wap.multipart.related",
    val contentLocation: String? = null,
    val expiry: Long? = null,
    val messageClass: String? = null,
    val messageTypePdu: Int? = 132,
    val mmsVersion: Int? = 18,
    val messageSize: Long? = null,
    val priority: Int? = null,
    val readReport: Int? = null,
    val reportAllowed: Int? = null,
    val responseStatus: Int? = null,
    val status: Int? = null,
    val transactionId: String? = null,
    val deliveryReport: Int? = null,
    val locked: Int = 0,
    val subId: Int = -1,
    val textOnly: Int = 0,
    val isStarred: Boolean = false,
    val restoreFingerprint: String,
    val vaultedAtEpochMillis: Long,
    val addresses: List<VaultedMmsAddrBackupRecord> = emptyList(),
    val parts: List<VaultedMmsPartBackupRecord> = emptyList(),
)

@Serializable
data class MmsAddressRoleRecord(
    val type: Int,
    val address: String,
    val charset: Int = 106,
)

@Serializable
data class MmsPartMetadataRecord(
    val partId: String,
    val contentType: String,
    val fileName: String? = null,
    val contentLocation: String? = null,
    val textContent: String? = null,
    val byteSize: Long = 0L,
    val sha256Hex: String? = null,
    val hasBinaryPayload: Boolean = false,
)

@Serializable
data class MmsPartBinaryHeader(
    val partId: String,
    val contentType: String,
    val byteSize: Long,
)

@Serializable
data class MmsMessageRecord(
    val messageId: String? = null,
    val timestampEpochMs: Long,
    val messageBox: Int = 1,
    val subject: String? = null,
    val subjectCharset: Int = 106,
    val addresses: List<MmsAddressRoleRecord> = emptyList(),
    val parts: List<MmsPartMetadataRecord> = emptyList(),
    val simSlot: Int = 1,
    val isStarred: Boolean = false,
    val category: String = "Personal",
    val labels: List<String> = emptyList(),
    val providerMessageId: Long? = null,
)

@Serializable
data class BackupArchiveMetadata(
    val schemaVersion: Int = BackupPayload.CURRENT_SCHEMA_VERSION,
    val createdAtEpochMs: Long,
    val appVersion: String = "1.0.0",
    val settings: Map<String, String> = emptyMap(),
)

@Serializable
data class BackupArchiveSummaryFooter(
    val smsCount: Int,
    val mmsCount: Int,
    val attachmentPartCount: Int,
    val senderRuleCount: Int,
    val reminderCount: Int,
    val financeTransactionCount: Int,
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
    val settings: Map<String, String> = emptyMap(),
    val vaultedSmsMessages: List<VaultedSmsBackupRecord> = emptyList(),
    val vaultedMmsMessages: List<VaultedMmsBackupRecord> = emptyList(),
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
    val vaultedChatsRestored: Int = 0,
    val mmsMessagesInserted: Int = 0,
    val mmsDuplicatesSkipped: Int = 0,
    val mmsAttachmentsRestored: Int = 0,
)
