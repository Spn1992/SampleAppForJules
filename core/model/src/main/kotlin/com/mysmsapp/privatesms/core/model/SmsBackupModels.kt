package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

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
data class ReminderPaymentRecord(
    val paymentId: String,
    val amountPaise: Long,
    val paidAtEpochMillis: Long,
    val sourceType: String,
    val note: String? = null,
    val linkedTransactionId: String? = null,
    val cycleEventEpochMillis: Long,
    val createdAtEpochMillis: Long,
    val linkedTransactionMessageFingerprint: String? = null,
    val linkedTransactionProtocol: String? = null,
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
    val payments: List<ReminderPaymentRecord> = emptyList(),
    val lastReconciledPaymentEpochMillis: Long? = null,
    val lastReconciledTransactionId: String? = null,
    val matchedTransactionId: String? = null,
    val deliveryStage: String? = null,
    val matchedTransactionMessageFingerprint: String? = null,
    val matchedTransactionProtocol: String? = null,
    val lastReconciledTransactionMessageFingerprint: String? = null,
    val lastReconciledTransactionProtocol: String? = null,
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
    val protocol: String? = null,
    val totalCreditLimitPaise: Long? = null,
    val billingCycleDay: Int? = null,
    val pairedSourceSmsId: String? = null,
    val pairedSourceMessageFingerprint: String? = null,
    val pairedSourceProtocol: String? = null,
    val counterpartyAccountId: String? = null,
    val supersededByTransactionId: String? = null,
    val supersededByMessageFingerprint: String? = null,
    val supersededByProtocol: String? = null,
    val matchedMandateId: String? = null,
    val matchedMandateMessageFingerprint: String? = null,
    val matchedMandateProtocol: String? = null,
    val parsedAmountPaise: Long? = null,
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
data class VaultTrashSmsRecord(
    val recordVersion: Int = 1,
    val originalMessageMetaId: Long,
    val threadId: Long,
    val address: String,
    val storageState: String,
    val originBeforeTrash: String? = null,
    val timestampMillis: Long,
    val isRead: Boolean = true,
    val displayTitle: String = "",
    val previewSummary: String = "",
    val trashedAtMillis: Long? = null,
    val purgeEligibleAtMillis: Long? = null,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val subscriptionId: Int? = null,
    val simSlot: Int? = null,
    val originalProviderId: Long = 0L,
    val originalThreadId: Long = 0L,
    val body: String = "",
    val dateMillis: Long = timestampMillis,
    val dateSentMillis: Long = timestampMillis,
    val smsType: Int = 1,
    val seen: Boolean = true,
    val status: Int = -1,
    val subject: String? = null,
    val serviceCenter: String? = null,
    val protocolId: Int? = null,
    val replyPathPresent: Boolean = false,
    val locked: Boolean = false,
    val subId: Int = -1,
    val errorCode: Int = 0,
    val creator: String? = null,
    val person: Int? = null,
)

@Serializable
data class ArchivedMmsPduRecord(
    val originalPduId: Long = 0L,
    val originalThreadId: Long = 0L,
    val msgBox: Int = 1,
    val dateSeconds: Long = 0L,
    val dateSentSeconds: Long = 0L,
    val read: Boolean = true,
    val seen: Boolean = true,
    val messageIdHeader: String? = null,
    val subject: String? = null,
    val subjectCharset: Int? = 106,
    val contentType: String = "application/vnd.wap.multipart.related",
    val contentLocation: String? = null,
    val expiry: Long? = null,
    val messageClass: String? = "personal",
    val pduMessageType: Int = 132,
    val mmsVersion: Int = 18,
    val messageSize: Long? = null,
    val priority: Int = 129,
    val readReport: Int? = null,
    val reportAllowed: Int? = null,
    val responseStatus: Int? = null,
    val status: Int? = null,
    val transactionId: String? = null,
    val retrieveStatus: Int? = null,
    val retrieveText: String? = null,
    val retrieveTextCharset: Int? = null,
    val readStatus: Int? = null,
    val contentClass: Int? = null,
    val responseText: String? = null,
    val deliveryTime: Long? = null,
    val deliveryReport: Int? = null,
    val locked: Boolean = false,
    val subId: Int = -1,
    val textOnly: Boolean = false,
    val creator: String? = null,
)

@Serializable
data class ArchivedMmsAddrRecord(
    val seqOrder: Int,
    val address: String,
    val addrType: Int,
    val charset: Int = 106,
)

@Serializable
data class ArchivedMmsPartRecord(
    val seqOrder: Int,
    val seq: Int = 0,
    val contentType: String,
    val name: String? = null,
    val charset: Int? = null,
    val contentDisposition: String? = null,
    val fileName: String? = null,
    val contentId: String? = null,
    val contentLocation: String? = null,
    val contentTransferEncoding: String? = null,
    val textContent: String? = null,
    val originalPartId: Long? = null,
    val blobSha256: String? = null,
    val plaintextByteSize: Long? = null,
    val associatedData: String? = null,
)

@Serializable
data class VaultTrashMmsRecord(
    val recordVersion: Int = 1,
    val originalMessageMetaId: Long,
    val threadId: Long,
    val address: String,
    val storageState: String,
    val originBeforeTrash: String? = null,
    val timestampMillis: Long,
    val isRead: Boolean = true,
    val displayTitle: String = "",
    val previewSummary: String = "",
    val attachmentCount: Int = 0,
    val mmsPhotoCount: Int = 0,
    val trashedAtMillis: Long? = null,
    val purgeEligibleAtMillis: Long? = null,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val subscriptionId: Int? = null,
    val simSlot: Int? = null,
    val pdu: ArchivedMmsPduRecord,
    val addresses: List<ArchivedMmsAddrRecord> = emptyList(),
    val parts: List<ArchivedMmsPartRecord> = emptyList(),
)

@Serializable
data class VaultedThreadRecord(
    val recordVersion: Int = 1,
    val threadId: Long,
    val normalizedAddressKey: String,
    val lockedAtMillis: Long,
)

@Serializable
data class SuppressionTombstoneRecord(
    val recordVersion: Int = 1,
    val originalMessageMetaId: Long,
    val protocol: String,
    val suppressedProviderId: Long,
    val suppressedProviderUri: String,
    val envelopeFingerprint: String,
    val ownershipState: String,
    val createdAtMillis: Long,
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
    val vaultTrashSmsMessages: List<VaultTrashSmsRecord> = emptyList(),
    val vaultTrashMmsMessages: List<VaultTrashMmsRecord> = emptyList(),
    val vaultedThreads: List<VaultedThreadRecord> = emptyList(),
    val suppressionTombstones: List<SuppressionTombstoneRecord> = emptyList(),
    val settings: Map<String, String> = emptyMap(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

enum class SafProviderType(
    val displayLabel: String,
) {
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
        get() =
            when (providerType) {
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
    INSUFFICIENT_SCOPE,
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
    val grantedScopeMode: DriveSyncScopeMode? = null,
    val publishingMode: OAuthPublishingMode = OAuthPublishingMode.TESTING,
    val tokenIssuedAtEpochMs: Long? = null,
    val lastSyncedEpochMs: Long? = null,
    val lastErrorType: DriveOAuthErrorType = DriveOAuthErrorType.NONE,
    val remoteFolderId: String? = null,
)

enum class ScheduleFrequency(
    val label: String,
) {
    MANUAL("Manual only"),
    DAILY("Daily"),
    WEEKLY("Weekly"),
    MONTHLY("Monthly"),
}

@Serializable
enum class BackupRetentionMode {
    COUNT,
    DAYS,
}

@Serializable
data class BackupRetentionPolicy(
    val mode: BackupRetentionMode = BackupRetentionMode.COUNT,
    val keepLastN: Int = DEFAULT_KEEP_LAST_N,
    val maxAgeDays: Int = DEFAULT_MAX_AGE_DAYS,
) {
    companion object {
        const val DEFAULT_KEEP_LAST_N = 10
        const val DEFAULT_MAX_AGE_DAYS = 30
        const val MIN_RETAINED_ARCHIVES = 1
        const val MILLIS_PER_DAY = 86_400_000L
    }
}

@Serializable
data class BackupScheduleConfig(
    val frequency: ScheduleFrequency = ScheduleFrequency.DAILY,
    val hourOfDay: Int = 2,
    val minute: Int = 0,
    val wifiOnlyForDriveMirror: Boolean = true,
    val chargingOnly: Boolean = false,
    val keepLastN: Int = BackupRetentionPolicy.DEFAULT_KEEP_LAST_N,
    val retentionMode: BackupRetentionMode = BackupRetentionMode.COUNT,
    val maxAgeDays: Int = BackupRetentionPolicy.DEFAULT_MAX_AGE_DAYS,
    val skipScheduledIfUnchanged: Boolean = false,
    val requiresBatteryNotLow: Boolean = false,
    val requiresDeviceIdle: Boolean = false,
    val dayOfWeek: Int = DEFAULT_WEEKLY_DAY_OF_WEEK,
) {
    fun toRetentionPolicy(): BackupRetentionPolicy =
        BackupRetentionPolicy(
            mode = retentionMode,
            keepLastN = keepLastN.coerceAtLeast(BackupRetentionPolicy.MIN_RETAINED_ARCHIVES),
            maxAgeDays = maxAgeDays.coerceAtLeast(1),
        )

    fun formatSummary(): String {
        if (frequency == ScheduleFrequency.MANUAL) {
            return "Manual backups only"
        }
        val hour12 =
            when {
                hourOfDay == 0 -> 12
                hourOfDay > 12 -> hourOfDay - 12
                else -> hourOfDay
            }
        val amPm = if (hourOfDay < 12) "AM" else "PM"
        val timeFormatted = "%02d:%02d %s".format(hour12, minute, amPm)
        val networkSuffix = if (wifiOnlyForDriveMirror) " · Wi-Fi only" else ""
        if (frequency == ScheduleFrequency.WEEKLY) {
            val dayLabel =
                DayOfWeek
                    .of(dayOfWeek.coerceIn(MIN_DAY_OF_WEEK, MAX_DAY_OF_WEEK))
                    .getDisplayName(TextStyle.FULL, Locale.US)
            return "${frequency.label} on $dayLabel at $timeFormatted$networkSuffix"
        }
        return "${frequency.label} at $timeFormatted$networkSuffix"
    }

    companion object {
        const val MIN_DAY_OF_WEEK: Int = 1
        const val MAX_DAY_OF_WEEK: Int = 7
        const val DEFAULT_WEEKLY_DAY_OF_WEEK: Int = 7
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
    val vaultItemsRestored: Int = 0,
    val trashItemsRestored: Int = 0,
    val vaultedThreadsRestored: Int = 0,
    val tombstonesRestored: Int = 0,
    val warnings: List<String> = emptyList(),
)
