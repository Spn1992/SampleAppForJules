@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup.restore

import android.provider.Telephony
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupArchiveScopeSummary
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BackupSettingsAllowlist
import com.mysmsapp.privatesms.feature.backup.BackupSimMetadataProvider
import com.mysmsapp.privatesms.feature.backup.BackupSimSubscriptionsSnapshot
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.BackupVaultIsolationPolicy
import com.mysmsapp.privatesms.feature.backup.BlockRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.CanonicalMessageIdCodec
import com.mysmsapp.privatesms.feature.backup.ConversationNotificationPreferenceBackupRecord
import com.mysmsapp.privatesms.feature.backup.CustomFolderBackupRecord
import com.mysmsapp.privatesms.feature.backup.CustomSmsParserRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.KeywordSortingRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.MmsFingerprintInput
import com.mysmsapp.privatesms.feature.backup.MmsPartDigest
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecordClassifier
import com.mysmsapp.privatesms.feature.backup.PartPayloadHasher
import com.mysmsapp.privatesms.feature.backup.PassbookAccountNicknameBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookCategoryOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookCsvImportBatchBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookCsvImportedTransactionBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookDismissedDuplicatePairBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookHiddenAccountBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookIouEntryBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookIouSettlementLinkBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookManualAccountBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookManualCashExpenseBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookManualRecurringOccurrenceBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookManualRecurringTemplateBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookMergedDuplicateLinkBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookMonthlyBudgetBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookNetWorthSnapshotBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookReceiptAttachmentBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookRecurringCommitmentBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookRefundLinkBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSavingsGoalBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSavingsGoalContributionBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSmartReminderBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookTransactionAnnotationBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookTransactionOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.PendingScheduledSmsBackupRecord
import com.mysmsapp.privatesms.feature.backup.PinnedMessageBackupRecord
import com.mysmsapp.privatesms.feature.backup.PreparedStreamingRestore
import com.mysmsapp.privatesms.feature.backup.RestoreDatasetBucket
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import com.mysmsapp.privatesms.feature.backup.RestoreSimRemappingReport
import com.mysmsapp.privatesms.feature.backup.RestoredOrganizationCounts
import com.mysmsapp.privatesms.feature.backup.SavedOfferBookmarkBackupRecord
import com.mysmsapp.privatesms.feature.backup.ScopedSenderRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.SettingsAndRulesTransferVaultPolicy
import com.mysmsapp.privatesms.feature.backup.SimSubscriptionBackupRecord
import com.mysmsapp.privatesms.feature.backup.SimSubscriptionRemapper
import com.mysmsapp.privatesms.feature.backup.SingleMessageOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.StarredMessageBackupRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.SuspendRestoreTransactionRunner
import com.mysmsapp.privatesms.feature.backup.ThreadAutoDeleteTimerBackupRecord
import com.mysmsapp.privatesms.feature.backup.ThreadCustomizationBackupRecord
import com.mysmsapp.privatesms.feature.backup.ThreadTriageStateBackupRecord
import com.mysmsapp.privatesms.feature.backup.Trai1909ReportBackupRecord
import com.mysmsapp.privatesms.feature.backup.TrustedSenderBackupRecord
import com.mysmsapp.privatesms.feature.backup.evaluateSimRemapping
import com.mysmsapp.privatesms.feature.backup.export.XmlImportProgress
import com.mysmsapp.privatesms.feature.backup.export.XmlImportReport
import com.mysmsapp.privatesms.feature.backup.export.importUnifiedMessageBackupStream
import com.mysmsapp.privatesms.feature.backup.export.scanUnifiedMessageBackupPreview
import com.mysmsapp.privatesms.feature.backup.readBytesBounded
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex
import com.mysmsapp.privatesms.feature.backup.storageIdOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.security.GeneralSecurityException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

/**
 * Abstraction for resolving encrypted sidecar MMS blobs (`blobs/<sha256>-<keyTag>.psmsblob` with
 * legacy `<sha256>.psmsblob` fallback) during restore.
 */
interface SidecarBlobSource {
    fun blobExists(sha256Hex: String): Boolean

    fun openBlobInputStream(sha256Hex: String): InputStream

    val supportsConcurrentDownloads: Boolean
        get() = false

    suspend fun blobExistsSuspend(sha256Hex: String): Boolean = blobExists(sha256Hex)

    suspend fun openBlobInputStreamSuspend(sha256Hex: String): InputStream = openBlobInputStream(sha256Hex)

    fun resolveBlobId(blobRef: SidecarBlobReference): String? {
        val storageId = blobRef.storageIdOrNull()
        if (storageId != null && blobExists(storageId)) return storageId
        val legacySha = blobRef.sha256Hex.trim().lowercase(Locale.ROOT)
        return legacySha.takeIf { it.isNotEmpty() && blobExists(it) }
    }

    suspend fun resolveBlobIdSuspend(blobRef: SidecarBlobReference): String? {
        val storageId = blobRef.storageIdOrNull()
        if (storageId != null && blobExistsSuspend(storageId)) return storageId
        val legacySha = blobRef.sha256Hex.trim().lowercase(Locale.ROOT)
        return legacySha.takeIf { it.isNotEmpty() && blobExistsSuspend(it) }
    }

    fun blobExists(blobRef: SidecarBlobReference): Boolean = resolveBlobId(blobRef) != null

    suspend fun blobExistsSuspend(blobRef: SidecarBlobReference): Boolean = resolveBlobIdSuspend(blobRef) != null

    fun openBlobInputStream(blobRef: SidecarBlobReference): InputStream {
        val resolvedId =
            resolveBlobId(blobRef)
                ?: blobRef.storageIdOrNull()
                ?: blobRef.sha256Hex.trim().lowercase(Locale.ROOT)
        return openBlobInputStream(resolvedId)
    }

    suspend fun openBlobInputStreamSuspend(blobRef: SidecarBlobReference): InputStream {
        val resolvedId =
            resolveBlobIdSuspend(blobRef)
                ?: blobRef.storageIdOrNull()
                ?: blobRef.sha256Hex.trim().lowercase(Locale.ROOT)
        return openBlobInputStreamSuspend(resolvedId)
    }
}

/**
 * Abstraction for resolving decoded plaintext MMS attachment streams keyed by lowercase SHA-256
 * hex digest during XML import without `SidecarBlobCipher` encryption.
 */
interface PlaintextAttachmentSource {
    fun attachmentExists(sha256Hex: String): Boolean

    fun openAttachmentInputStream(sha256Hex: String): InputStream
}

class SafSidecarBlobSource(
    private val safStorage: SafBackupStorage,
    private val treeUri: String,
) : SidecarBlobSource {
    private val blobIndex: SafBlobIndex by lazy { safStorage.openBlobIndex(treeUri) }

    override fun blobExists(sha256Hex: String): Boolean = blobIndex.contains(sha256Hex)

    override fun openBlobInputStream(sha256Hex: String): InputStream = blobIndex.openInputStream(sha256Hex)
}

data class SmsBatchMergeStats(
    val inserted: Int = 0,
    val duplicatesSkipped: Int = 0,
    val conflictsPreserved: Int = 0,
    val conflictsOverwritten: Int = 0,
)

data class MmsRestoreRecordResult(
    val inserted: Boolean = false,
    val duplicateSkipped: Boolean = false,
    val attachmentsRestored: Int = 0,
    val missingAttachments: Int = 0,
    val warnings: List<String> = emptyList(),
)

data class VaultTrashRestoreItemResult(
    val inserted: Boolean = false,
    val isVault: Boolean = false,
    val isTrash: Boolean = false,
    val attachmentsRestored: Int = 0,
    val missingAttachments: Int = 0,
    val warnings: List<String> = emptyList(),
)

data class VaultTrashBatchRestoreResult(
    val vaultItemsRestored: Int = 0,
    val trashItemsRestored: Int = 0,
    val attachmentsRestored: Int = 0,
    val missingAttachments: Int = 0,
    val warnings: List<String> = emptyList(),
)

data class ScheduledSmsBatchRestoreResult(
    val restoredCount: Int = 0,
    val attachmentsRestored: Int = 0,
    val missingAttachments: Int = 0,
    val warnings: List<String> = emptyList(),
)

/**
 * Snapshot of conversation keys and provider thread IDs currently locked inside on-device
 * Private Vault (`vaulted_thread_rule` + pre-registered Vault contacts).
 */
data class OnDeviceVaultScope(
    val conversationKeys: Set<String> = emptySet(),
    val threadIds: Set<Long> = emptySet(),
) {
    val isEmpty: Boolean
        get() = conversationKeys.isEmpty() && threadIds.isEmpty()
}

data class RestorableReminderRecord(
    val record: ReminderRecord,
    val sourceMessageId: Long? = null,
    val sourceMessageFingerprint: String? = null,
    val protocol: String? = null,
    val userModifiedAtEpochMillis: Long? = null,
    val createdAtEpochMillis: Long? = null,
    val updatedAtEpochMillis: Long? = null,
)

/**
 * Tri-state classification of an archive SMS record against the local device index during Pass 1
 * restore preview scanning.
 */
enum class SmsPreviewMatchStatus {
    NEW,
    EXACT_DUPLICATE,
    SLOT_CONFLICT,
}

/**
 * Scoped restore session opened once per restore run to reuse local SMS indices across
 * emptiness checks, Pass 1 conflict scanning, and Pass 2 batched merges.
 */
interface SmsRestoreSession : AutoCloseable {
    suspend fun isSmsStoreEmpty(): Boolean

    suspend fun hasSmsConflict(record: SmsMessageRecord): Boolean

    suspend fun classifySmsForPreview(record: SmsMessageRecord): SmsPreviewMatchStatus = SmsPreviewMatchStatus.NEW

    suspend fun mergeSmsBatch(
        batch: List<SmsMessageRecord>,
        conflictPolicy: ConflictResolutionPolicy,
    ): SmsBatchMergeStats

    suspend fun mergeSmsBatchWithCustomFolders(
        batch: List<Pair<SmsMessageRecord, String?>>,
        conflictPolicy: ConflictResolutionPolicy,
    ): SmsBatchMergeStats = mergeSmsBatch(batch.map { it.first }, conflictPolicy)

    fun resolveSmsProviderIdByFingerprint(fingerprint: String): Long? = null

    fun resolveThreadIdByNormalizedAddress(normalizedAddress: String): Long? = null

    override fun close() = Unit
}

interface SmsRestoreStore {
    suspend fun currentMessages(): List<SmsMessageRecord>

    suspend fun replaceAllMessages(messages: List<SmsMessageRecord>)

    suspend fun currentSenderRules(): List<SenderRuleRecord>

    suspend fun replaceSenderRules(rules: List<SenderRuleRecord>)

    suspend fun currentReminders(): List<ReminderRecord>

    suspend fun currentRestorableReminders(): List<RestorableReminderRecord> = currentReminders().map { RestorableReminderRecord(it) }

    suspend fun replaceReminders(reminders: List<ReminderRecord>)

    suspend fun replaceRemindersWithSourceLinks(
        reminders: List<RestorableReminderRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ) {
        replaceReminders(reminders.map { it.record })
    }

    suspend fun currentFinanceTransactions(): List<FinanceTransactionRecord>

    suspend fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>)

    suspend fun replaceFinanceTransactionsWithSourceLinks(
        transactions: List<FinanceTransactionRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int {
        val existingFinance = currentFinanceTransactions()
        val existingFinanceIds = existingFinance.mapTo(HashSet()) { it.id }
        val newFinance = transactions.filter { it.id !in existingFinanceIds }
        if (newFinance.isNotEmpty()) {
            replaceFinanceTransactions(existingFinance + newFinance)
        }
        return newFinance.size
    }

    suspend fun currentMmsMessages(): List<MmsMessageRecord> = emptyList()

    suspend fun replaceAllMmsMessages(messages: List<MmsMessageRecord>) {}

    suspend fun isSmsStoreEmpty(): Boolean = currentMessages().isEmpty()

    fun canWriteSmsToDevice(): Boolean = true

    fun beginRestoreSession() = Unit

    fun endRestoreSession() = Unit

    /**
     * Executes Pass 2 restore persistence inside a reversible database transaction so a midway I/O
     * error, coroutine cancellation, or ciphertext tamper never leaves SQLCipher partially restored.
     */
    suspend fun <T> runInRestoreTransaction(block: suspend () -> T): T = block()

    fun openSmsRestoreSession(): SmsRestoreSession {
        beginRestoreSession()
        return object : SmsRestoreSession {
            override suspend fun isSmsStoreEmpty(): Boolean = this@SmsRestoreStore.isSmsStoreEmpty()

            override suspend fun hasSmsConflict(record: SmsMessageRecord): Boolean = this@SmsRestoreStore.hasSmsConflict(record)

            override suspend fun classifySmsForPreview(record: SmsMessageRecord): SmsPreviewMatchStatus =
                this@SmsRestoreStore.classifySmsForPreview(record)

            override suspend fun mergeSmsBatch(
                batch: List<SmsMessageRecord>,
                conflictPolicy: ConflictResolutionPolicy,
            ): SmsBatchMergeStats = this@SmsRestoreStore.mergeSmsBatch(batch, conflictPolicy)

            override fun close() {
                endRestoreSession()
            }
        }
    }

    suspend fun classifySmsForPreview(record: SmsMessageRecord): SmsPreviewMatchStatus {
        val fp = MessageDeduplicator.messageFingerprint(record)
        val existing = currentMessages()
        if (existing.any { MessageDeduplicator.messageFingerprint(it) == fp }) {
            return SmsPreviewMatchStatus.EXACT_DUPLICATE
        }
        val slotKey = MessageDeduplicator.slotIdentityKey(record)
        return if (existing.any { MessageDeduplicator.slotIdentityKey(it) == slotKey }) {
            SmsPreviewMatchStatus.SLOT_CONFLICT
        } else {
            SmsPreviewMatchStatus.NEW
        }
    }

    suspend fun hasSmsConflict(record: SmsMessageRecord): Boolean = classifySmsForPreview(record) == SmsPreviewMatchStatus.SLOT_CONFLICT

    suspend fun mergeSmsBatch(
        batch: List<SmsMessageRecord>,
        conflictPolicy: ConflictResolutionPolicy,
    ): SmsBatchMergeStats {
        val existingMessages = currentMessages()
        val existingByFingerprint =
            existingMessages
                .associateBy { MessageDeduplicator.messageFingerprint(it) }
                .toMutableMap()
        val existingBySlot =
            existingMessages
                .associateBy { MessageDeduplicator.slotIdentityKey(it) }
                .toMutableMap()
        val mergedMessages = existingMessages.toMutableList()

        var insertedCount = 0
        var duplicatesSkipped = 0
        var conflictsPreserved = 0
        var conflictsOverwritten = 0

        for (incoming in batch) {
            val fp = MessageDeduplicator.messageFingerprint(incoming)
            val exactExisting = existingByFingerprint[fp]
            if (exactExisting != null) {
                duplicatesSkipped++
                enrichExistingDuplicate(exactExisting, incoming, fp, mergedMessages, existingByFingerprint)
                continue
            }

            val slotKey = MessageDeduplicator.slotIdentityKey(incoming)
            val conflictingExisting = existingBySlot[slotKey]
            if (conflictingExisting != null) {
                val overwritten =
                    resolveSlotConflict(
                        conflictingExisting = conflictingExisting,
                        incoming = incoming,
                        fp = fp,
                        slotKey = slotKey,
                        conflictPolicy = conflictPolicy,
                        mergedMessages = mergedMessages,
                        existingByFingerprint = existingByFingerprint,
                        existingBySlot = existingBySlot,
                    )
                if (overwritten) conflictsOverwritten++ else conflictsPreserved++
                continue
            }

            mergedMessages.add(incoming)
            existingByFingerprint[fp] = incoming
            existingBySlot[slotKey] = incoming
            insertedCount++
        }

        mergedMessages.sortBy { it.timestampEpochMs }
        replaceAllMessages(mergedMessages)

        return SmsBatchMergeStats(
            inserted = insertedCount,
            duplicatesSkipped = duplicatesSkipped,
            conflictsPreserved = conflictsPreserved,
            conflictsOverwritten = conflictsOverwritten,
        )
    }

    private fun enrichExistingDuplicate(
        exactExisting: SmsMessageRecord,
        incoming: SmsMessageRecord,
        fp: String,
        mergedMessages: MutableList<SmsMessageRecord>,
        existingByFingerprint: MutableMap<String, SmsMessageRecord>,
    ) {
        val enriched =
            exactExisting.copy(
                isStarred = exactExisting.isStarred || incoming.isStarred,
                category =
                    if (exactExisting.category == "Personal" && incoming.category != "Personal") {
                        incoming.category
                    } else {
                        exactExisting.category
                    },
                labels = (exactExisting.labels + incoming.labels).distinct(),
            )
        if (enriched != exactExisting) {
            val idx = mergedMessages.indexOfFirst { MessageDeduplicator.messageFingerprint(it) == fp }
            if (idx >= 0) mergedMessages[idx] = enriched
            existingByFingerprint[fp] = enriched
        }
    }

    @Suppress("LongParameterList")
    private fun resolveSlotConflict(
        conflictingExisting: SmsMessageRecord,
        incoming: SmsMessageRecord,
        fp: String,
        slotKey: String,
        conflictPolicy: ConflictResolutionPolicy,
        mergedMessages: MutableList<SmsMessageRecord>,
        existingByFingerprint: MutableMap<String, SmsMessageRecord>,
        existingBySlot: MutableMap<String, SmsMessageRecord>,
    ): Boolean {
        if (conflictPolicy != ConflictResolutionPolicy.OVERWRITE_CONFIRMED) return false
        val idx = mergedMessages.indexOfFirst { MessageDeduplicator.slotIdentityKey(it) == slotKey }
        if (idx >= 0) {
            mergedMessages[idx] = incoming
        } else {
            mergedMessages.add(incoming)
        }
        existingByFingerprint.remove(MessageDeduplicator.messageFingerprint(conflictingExisting))
        existingBySlot[slotKey] = incoming
        existingByFingerprint[fp] = incoming
        return true
    }

    /**
     * Streams a decrypted MMS attachment directly from `SidecarBlobCipher.decryptBlob` into storage
     * without buffering multi-megabyte attachments in RAM.
     */
    fun writeRestoredAttachment(
        sha256Hex: String,
        contentType: String,
        fileName: String,
        writer: (OutputStream) -> Long,
    ): Long = writer(NullOutputStream)

    fun supportsStreamingMmsPersistence(): Boolean = false

    suspend fun insertRestoredMms(
        record: MmsMessageRecord,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        plaintextAttachmentSource: PlaintextAttachmentSource? = null,
    ): MmsRestoreRecordResult = MmsRestoreRecordResult()

    suspend fun restoreVaultTrashSms(record: VaultTrashSmsRecord): VaultTrashRestoreItemResult = VaultTrashRestoreItemResult()

    suspend fun restoreVaultTrashMms(
        record: VaultTrashMmsRecord,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
    ): VaultTrashRestoreItemResult = VaultTrashRestoreItemResult()

    suspend fun restoreVaultedThread(
        record: VaultedThreadRecord,
        resolveThreadIdByNormalizedAddress: (String) -> Long? = { null },
    ): Boolean = false

    suspend fun restoreSuppressionTombstone(
        record: SuppressionTombstoneRecord,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Boolean = false

    suspend fun restoreVaultTrashSmsBatch(records: List<VaultTrashSmsRecord>): VaultTrashBatchRestoreResult {
        var vaultCount = 0
        var trashCount = 0
        var attachments = 0
        var missing = 0
        val warnings = LinkedHashSet<String>()
        for (record in records) {
            val res = restoreVaultTrashSms(record)
            if (res.inserted) {
                if (res.isVault) vaultCount++
                if (res.isTrash) trashCount++
            }
            attachments += res.attachmentsRestored
            missing += res.missingAttachments
            warnings.addAll(res.warnings)
        }
        return VaultTrashBatchRestoreResult(
            vaultItemsRestored = vaultCount,
            trashItemsRestored = trashCount,
            attachmentsRestored = attachments,
            missingAttachments = missing,
            warnings = warnings.toList(),
        )
    }

    suspend fun restoreVaultTrashMmsBatch(
        records: List<VaultTrashMmsRecord>,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
    ): VaultTrashBatchRestoreResult {
        var vaultCount = 0
        var trashCount = 0
        var attachments = 0
        var missing = 0
        val warnings = LinkedHashSet<String>()
        for (record in records) {
            val res = restoreVaultTrashMms(record, blobTable, blobSource)
            if (res.inserted) {
                if (res.isVault) vaultCount++
                if (res.isTrash) trashCount++
            }
            attachments += res.attachmentsRestored
            missing += res.missingAttachments
            warnings.addAll(res.warnings)
        }
        return VaultTrashBatchRestoreResult(
            vaultItemsRestored = vaultCount,
            trashItemsRestored = trashCount,
            attachmentsRestored = attachments,
            missingAttachments = missing,
            warnings = warnings.toList(),
        )
    }

    suspend fun restoreVaultedThreadsAndTombstonesBatch(
        vaultedThreads: List<VaultedThreadRecord>,
        tombstones: List<SuppressionTombstoneRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
        resolveThreadIdByNormalizedAddress: (String) -> Long? = { null },
    ): Pair<Int, Int> {
        var threadsRestored = 0
        for (thread in vaultedThreads) {
            if (restoreVaultedThread(thread, resolveThreadIdByNormalizedAddress)) threadsRestored++
        }
        var tombstonesRestored = 0
        for (tombstone in tombstones) {
            if (restoreSuppressionTombstone(tombstone, resolveSmsProviderId)) tombstonesRestored++
        }
        return threadsRestored to tombstonesRestored
    }

    suspend fun restoreAppSettings(settings: Map<String, String>): Int = 0

    suspend fun restoreAppSettings(
        settings: Map<String, String>,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Int = restoreAppSettings(settings)

    suspend fun replaceSenderRules(
        rules: List<SenderRuleRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ) = replaceSenderRules(rules)

    suspend fun replaceScopedSenderRules(rules: List<ScopedSenderRuleBackupRecord>) {
        replaceSenderRules(rules.map { it.toLegacySenderRuleRecord() })
    }

    suspend fun replaceScopedSenderRules(
        rules: List<ScopedSenderRuleBackupRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ) = replaceScopedSenderRules(rules)

    suspend fun restoreBlockRulesBatch(rules: List<BlockRuleBackupRecord>): Int = 0

    suspend fun restoreBlockRulesBatch(
        rules: List<BlockRuleBackupRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Int = restoreBlockRulesBatch(rules)

    suspend fun purgeDerivedArtifactsForActiveBlockRules(): Unit = Unit

    suspend fun restoreKeywordSortingRulesBatch(rules: List<KeywordSortingRuleBackupRecord>): Int = 0

    suspend fun restoreCustomFoldersBatch(folders: List<CustomFolderBackupRecord>): Int = 0

    suspend fun restoreStarredMessagesBatch(
        items: List<StarredMessageBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restorePinnedMessagesBatch(
        items: List<PinnedMessageBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
        resolveThreadIdByNormalizedAddress: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restoreSingleMessageOverridesBatch(
        items: List<SingleMessageOverrideBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restoreThreadTriageStatesBatch(
        states: List<ThreadTriageStateBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restoreThreadTriageStatesBatch(
        states: List<ThreadTriageStateBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): Int = restoreThreadTriageStatesBatch(states, resolveThreadIdByNormalizedAddress)

    suspend fun restoreConversationNotificationPreferencesBatch(
        preferences: List<ConversationNotificationPreferenceBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restoreConversationNotificationPreferencesBatch(
        preferences: List<ConversationNotificationPreferenceBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): Int = restoreConversationNotificationPreferencesBatch(preferences, resolveThreadIdByNormalizedAddress)

    suspend fun restoreThreadCustomizationsBatch(
        customizations: List<ThreadCustomizationBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restoreThreadCustomizationsBatch(
        customizations: List<ThreadCustomizationBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): Int = restoreThreadCustomizationsBatch(customizations, resolveThreadIdByNormalizedAddress)

    suspend fun restoreThreadAutoDeleteTimersBatch(
        timers: List<ThreadAutoDeleteTimerBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restoreThreadAutoDeleteTimersBatch(
        timers: List<ThreadAutoDeleteTimerBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): Int = restoreThreadAutoDeleteTimersBatch(timers, resolveThreadIdByNormalizedAddress)

    suspend fun restorePendingScheduledSmsBatch(
        records: List<PendingScheduledSmsBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restorePendingScheduledSmsBatch(
        records: List<PendingScheduledSmsBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long? = { null },
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
    ): ScheduledSmsBatchRestoreResult =
        ScheduledSmsBatchRestoreResult(
            restoredCount = restorePendingScheduledSmsBatch(records, resolveThreadIdByNormalizedAddress),
        )

    suspend fun restorePendingScheduledSmsBatch(
        records: List<PendingScheduledSmsBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        isConversationAllowed: ((String) -> Boolean)?,
    ): ScheduledSmsBatchRestoreResult =
        restorePendingScheduledSmsBatch(
            records = records,
            resolveThreadIdByNormalizedAddress = resolveThreadIdByNormalizedAddress,
            blobTable = blobTable,
            blobSource = blobSource,
        )

    suspend fun restorePassbookTransactionOverridesBatch(
        overrides: List<PassbookTransactionOverrideBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restorePassbookCategoryOverridesBatch(
        overrides: List<PassbookCategoryOverrideBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restoreTrustedSendersBatch(senders: List<TrustedSenderBackupRecord>): Int = 0

    suspend fun restoreTrustedSendersBatch(
        senders: List<TrustedSenderBackupRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Int = restoreTrustedSendersBatch(senders)

    suspend fun restoreTrai1909ReportsBatch(reports: List<Trai1909ReportBackupRecord>): Int = 0

    suspend fun restoreTrai1909ReportsBatch(
        reports: List<Trai1909ReportBackupRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Int = restoreTrai1909ReportsBatch(reports)

    suspend fun restorePassbookMonthlyBudgetsBatch(budgets: List<PassbookMonthlyBudgetBackupRecord>): Int = 0

    suspend fun restorePassbookManualCashExpensesBatch(expenses: List<PassbookManualCashExpenseBackupRecord>): Int = 0

    suspend fun restorePassbookTransactionAnnotationsBatch(
        annotations: List<PassbookTransactionAnnotationBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restorePassbookHiddenAccountsBatch(hiddenAccounts: List<PassbookHiddenAccountBackupRecord>): Int = 0

    suspend fun restorePassbookAccountNicknamesBatch(
        nicknames: List<PassbookAccountNicknameBackupRecord>,
        overwriteExisting: Boolean = false,
    ): Int = 0

    suspend fun restorePassbookRefundLinksBatch(
        refundLinks: List<PassbookRefundLinkBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restorePassbookMergedDuplicateLinksBatch(
        mergedLinks: List<PassbookMergedDuplicateLinkBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restorePassbookDismissedDuplicatePairsBatch(
        dismissedPairs: List<PassbookDismissedDuplicatePairBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restorePassbookRecurringCommitmentsBatch(commitments: List<PassbookRecurringCommitmentBackupRecord>): Int = 0

    suspend fun restorePassbookManualRecurringTemplatesBatch(templates: List<PassbookManualRecurringTemplateBackupRecord>): Int = 0

    suspend fun restorePassbookManualRecurringOccurrencesBatch(occurrences: List<PassbookManualRecurringOccurrenceBackupRecord>): Int = 0

    suspend fun reconcileDateScopedPassbookManualRecurringHistory(
        restoredTemplates: List<PassbookManualRecurringTemplateBackupRecord>,
        scopeSummary: BackupArchiveScopeSummary,
    ): Int = 0

    suspend fun restorePassbookSavingsGoalsBatch(goals: List<PassbookSavingsGoalBackupRecord>): Int = 0

    suspend fun restorePassbookSavingsGoalContributionsBatch(contributions: List<PassbookSavingsGoalContributionBackupRecord>): Int = 0

    suspend fun restorePassbookIouEntriesBatch(
        entries: List<PassbookIouEntryBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restorePassbookIouSettlementLinksBatch(
        links: List<PassbookIouSettlementLinkBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restorePassbookManualAccountsBatch(accounts: List<PassbookManualAccountBackupRecord>): Int = 0

    suspend fun restorePassbookNetWorthSnapshotsBatch(snapshots: List<PassbookNetWorthSnapshotBackupRecord>): Int = 0

    suspend fun restorePassbookCsvImportBatchesBatch(batches: List<PassbookCsvImportBatchBackupRecord>): Int = 0

    suspend fun restorePassbookCsvImportedTransactionsBatch(transactions: List<PassbookCsvImportedTransactionBackupRecord>): Int = 0

    suspend fun restorePassbookReceiptAttachmentsBatch(
        attachments: List<PassbookReceiptAttachmentBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restoreCustomSmsParserRulesBatch(rules: List<CustomSmsParserRuleBackupRecord>): Int = 0

    suspend fun rebuildPassbookForRestoredCustomRules(): Unit = Unit

    suspend fun restorePassbookSmartRemindersBatch(
        reminders: List<PassbookSmartReminderBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int = 0

    suspend fun restoreSavedOfferBookmarksBatch(
        offers: List<SavedOfferBookmarkBackupRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Int = 0

    /**
     * Returns the canonical conversation keys and provider thread IDs currently locked inside
     * on-device Private Vault, or `null` when membership cannot be verified (fail-closed during
     * locked or Decoy restores).
     */
    suspend fun currentOnDeviceVaultScope(): OnDeviceVaultScope? = OnDeviceVaultScope()
}

private object NullOutputStream : OutputStream() {
    override fun write(b: Int) = Unit

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) = Unit
}

/**
 * Short-lived in-memory restore session carried across [RestoreOutcome.ConfirmationRequired]
 * so [BackupRestoreManager.resumePendingRestore] resumes directly at Pass 2 without re-running
 * Argon2id or Pass 1 conflict scanning.
 */
class PendingStreamingRestoreSession internal constructor(
    internal val preparedRestore: PreparedStreamingRestore<StreamingScanResult>,
    internal val blobSource: SidecarBlobSource?,
    private val stagingDirectory: File,
    private val createdTempDir: Boolean,
) : Closeable {
    @Volatile
    private var closed: Boolean = false

    override fun close() {
        if (closed) return
        closed = true
        try {
            preparedRestore.close()
        } finally {
            if (createdTempDir) {
                stagingDirectory.deleteRecursively()
            }
        }
    }
}

sealed interface RestoreOutcome {
    data class Completed(
        val summary: RestoreSummary,
        val organizationCounts: RestoredOrganizationCounts = RestoredOrganizationCounts(),
        val simRemappingReport: RestoreSimRemappingReport = RestoreSimRemappingReport(),
    ) : RestoreOutcome

    data class ConfirmationRequired(
        val conflictingMessageCount: Int,
        val totalArchiveMessages: Int,
        val verifiedPayloadSha256: String,
        val pendingSession: PendingStreamingRestoreSession? = null,
    ) : RestoreOutcome

    data class PreviewReady(
        val preview: RestoreArchivePreview,
        val verifiedPayloadSha256: String,
        val pendingSession: PendingStreamingRestoreSession? = null,
    ) : RestoreOutcome

    data class RoleRequired(
        val reason: String = DEFAULT_ROLE_REQUIRED_MESSAGE,
    ) : RestoreOutcome

    companion object {
        const val DEFAULT_ROLE_REQUIRED_MESSAGE: String =
            "To restore messages, set this app as your default messaging app first."
    }
}

sealed interface XmlImportOutcome {
    data class Completed(
        val report: XmlImportReport,
    ) : XmlImportOutcome

    data class RoleRequired(
        val reason: String = DEFAULT_ROLE_REQUIRED_MESSAGE,
    ) : XmlImportOutcome

    companion object {
        const val DEFAULT_ROLE_REQUIRED_MESSAGE: String =
            "To import messages, set this app as your default messaging app first."
    }
}

sealed interface XmlPreviewOutcome {
    data class Ready(
        val preview: RestoreArchivePreview,
    ) : XmlPreviewOutcome

    data class RoleRequired(
        val reason: String = XmlImportOutcome.DEFAULT_ROLE_REQUIRED_MESSAGE,
    ) : XmlPreviewOutcome
}

object MessageDeduplicator {
    private val addressNormalizer = SenderAddressNormalizer()
    private val fingerprinter = RestoreFingerprinter(addressNormalizer)

    fun resolvedMessageType(record: SmsMessageRecord): Int {
        val explicit = record.smsType
        if (explicit != null && explicit > 0) {
            return explicit
        }
        return if (record.isIncoming) {
            Telephony.Sms.MESSAGE_TYPE_INBOX
        } else {
            Telephony.Sms.MESSAGE_TYPE_SENT
        }
    }

    /**
     * Computes deterministic canonical SMS restore fingerprint (`restore-fingerprint:v2:sms`)
     * from normalized address, millisecond EpochMillis timestamp, SMS direction/type, and Unicode NFC body text.
     */
    fun messageFingerprint(record: SmsMessageRecord): String {
        val messageType = resolvedMessageType(record)
        return messageFingerprint(
            address = record.address,
            timestampEpochMs = record.timestampEpochMs,
            body = record.body,
            messageType = messageType,
        )
    }

    fun messageFingerprint(
        address: String,
        timestampEpochMs: Long,
        body: String,
        messageType: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
    ): String =
        fingerprinter
            .fingerprintSms(
                address = address,
                timestamp = EpochMillis(timestampEpochMs),
                body = body,
                messageType = messageType,
            ).value

    fun mmsFingerprint(record: MmsMessageRecord): String {
        val partDigests =
            record.parts.map { part ->
                val digestHex =
                    part.blobSha256
                        ?.trim()
                        ?.lowercase()
                        ?.takeIf { it.length == 64 }
                        ?: PartPayloadHasher.sha256TextNfcHex(part.inlineText.orEmpty())
                val byteSize = if (part.byteSize >= 0L) part.byteSize else 0L
                MmsPartDigest(
                    contentType = part.contentType,
                    payloadSha256Hex = digestHex,
                    fileName = part.fileName,
                    byteSize = byteSize,
                )
            }
        return fingerprinter
            .fingerprintMms(
                MmsFingerprintInput(
                    messageId = record.messageId,
                    timestamp = EpochMillis(record.timestampEpochMs),
                    messageBox = record.messageBox,
                    subject = record.subject,
                    addresses = record.addresses.map { MmsAddressRole(it.type, it.address) },
                    parts = partDigests,
                ),
            ).value
    }

    fun slotIdentityKey(record: SmsMessageRecord): String {
        val messageType = resolvedMessageType(record)
        return slotIdentityKey(
            address = record.address,
            timestampEpochMs = record.timestampEpochMs,
            messageType = messageType,
        )
    }

    fun slotIdentityKey(
        address: String,
        timestampEpochMs: Long,
        messageType: Int,
    ): String = "slot:${normalizeAddress(address)}|$timestampEpochMs|$messageType"

    fun normalizeAddress(rawAddress: String): String = addressNormalizer.normalize(rawAddress)
}

@Suppress("TooManyFunctions")
class BackupRestoreManager(
    private val store: SmsRestoreStore,
    private val logger: PrivacySafeLogger,
    private val streamingEngine: StreamingBackupEngine = StreamingBackupEngine(),
    private val dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
    private val simMetadataProvider: BackupSimMetadataProvider = BackupSimMetadataProvider { emptyList() },
) {
    fun canWriteSmsToDevice(): Boolean = store.canWriteSmsToDevice()

    /** Streams Pass 1 preview metadata from XML or JSON (Fossify / `mysmsapp_plaintext_v1`) backups. */
    suspend fun previewMessageBackupStream(inputStream: InputStream): XmlPreviewOutcome =
        withContext(dispatcherProvider.io) {
            if (!store.canWriteSmsToDevice()) {
                logger.warn(event = "message_backup_preview_blocked_not_default_role")
                return@withContext XmlPreviewOutcome.RoleRequired()
            }
            XmlPreviewOutcome.Ready(scanUnifiedMessageBackupPreview(inputStream))
        }

    /** Streams XML or JSON (Fossify / `mysmsapp_plaintext_v1`) backups into [store] with deduplication. */
    suspend fun importMessageBackupStream(
        inputStream: InputStream,
        overwriteExisting: Boolean = false,
        stagingDirectory: File? = null,
        onProgress: ((XmlImportProgress) -> Unit)? = null,
        contentSelection: RestoreContentSelection = RestoreContentSelection(),
    ): XmlImportOutcome =
        withContext(dispatcherProvider.io) {
            if (!store.canWriteSmsToDevice()) {
                logger.warn(event = "message_backup_import_blocked_not_default_role")
                return@withContext XmlImportOutcome.RoleRequired()
            }
            XmlImportOutcome.Completed(
                importUnifiedMessageBackupStream(inputStream, store, overwriteExisting, stagingDirectory, onProgress, contentSelection),
            )
        }

    /**
     * Main-safe suspending streaming restore entry point with magic-header dispatch (`PSMSBK01` vs legacy `PSMSBAK1`).
     *
     * Executes all cryptography, SAF/stream I/O, conflict scanning, and database/Telephony writes
     * on [DispatcherProvider.io].
     */
    @Suppress("LongParameterList")
    suspend fun restoreFromArchiveStream(
        openArchiveStream: suspend () -> InputStream,
        credential: CoreBackupUnlockCredential,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
        blobSource: SidecarBlobSource? = null,
        stagingDirectory: File? = null,
        expectedPlaintextSha256Hex: String? = null,
        storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF,
        requirePreview: Boolean = false,
        contentSelection: RestoreContentSelection = RestoreContentSelection(),
        includeProtectedVaultInPreview: Boolean = false,
    ): RestoreOutcome =
        withContext(dispatcherProvider.io) {
            if (!store.canWriteSmsToDevice()) {
                logger.warn(event = "restore_blocked_not_default_role")
                return@withContext RestoreOutcome.RoleRequired()
            }

            val magic = ByteArray(8)
            var readCount = 0
            val initialStream = PushbackInputStream(openArchiveStream(), magic.size)
            val unclaimedFirstStream = AtomicReference<InputStream?>(initialStream)
            try {
                while (readCount < magic.size) {
                    val r = initialStream.read(magic, readCount, magic.size - readCount)
                    if (r < 0) break
                    readCount += r
                }
                if (readCount < 8) {
                    throw GeneralSecurityException("Truncated or invalid .psmsbak archive")
                }
                initialStream.unread(magic, 0, readCount)
                val reusableOpener: suspend () -> InputStream = {
                    unclaimedFirstStream.getAndSet(null) ?: openArchiveStream()
                }

                when {
                    PsmsbakArchiveCodec.hasStreamingMagic(magic) ->
                        restoreStreamingPsmsbk01(
                            StreamingRestoreRequest(
                                openArchiveStream = reusableOpener,
                                credential = credential,
                                conflictPolicy = conflictPolicy,
                                blobSource = blobSource,
                                stagingDirectory = stagingDirectory,
                                expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
                                storageKind = storageKind,
                                requirePreview = requirePreview,
                                contentSelection = contentSelection,
                                includeProtectedVaultInPreview = includeProtectedVaultInPreview,
                            ),
                        )
                    PsmsbakArchiveCodec.hasLegacyMagic(magic) -> {
                        val verified =
                            decryptAndVerifyLegacyStream(
                                stream = reusableOpener(),
                                credential = credential,
                                expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
                            )
                        applyLegacyPayload(
                            payload = verified.payload,
                            verifiedPayloadSha256 = verified.header.payloadSha256Hex,
                            conflictPolicy = conflictPolicy,
                            requirePreview = requirePreview,
                            contentSelection = contentSelection,
                        )
                    }
                    else -> throw GeneralSecurityException("Unrecognized .psmsbak magic header")
                }
            } finally {
                unclaimedFirstStream.getAndSet(null)?.close()
            }
        }

    internal data class StreamingRestoreRequest(
        val openArchiveStream: suspend () -> InputStream,
        val credential: CoreBackupUnlockCredential,
        val conflictPolicy: ConflictResolutionPolicy,
        val blobSource: SidecarBlobSource?,
        val stagingDirectory: File?,
        val expectedPlaintextSha256Hex: String?,
        val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF,
        val requirePreview: Boolean = false,
        val contentSelection: RestoreContentSelection = RestoreContentSelection(),
        val includeProtectedVaultInPreview: Boolean = false,
    )

    /**
     * Resumes a pending `PSMSBK01` streaming restore directly at Pass 2 after the user resolves
     * conflicts or confirms the post-unlock preview, reusing the authenticated Pass 1 envelope
     * and scan state without re-running Argon2id. Always closes [session] before returning.
     */
    suspend fun resumePendingRestore(
        session: PendingStreamingRestoreSession,
        conflictPolicy: ConflictResolutionPolicy,
        contentSelection: RestoreContentSelection = RestoreContentSelection(),
    ): RestoreOutcome =
        withContext(dispatcherProvider.io) {
            session.use { activeSession ->
                if (!store.canWriteSmsToDevice()) {
                    logger.warn(event = "restore_blocked_not_default_role")
                    return@withContext RestoreOutcome.RoleRequired()
                }
                store.openSmsRestoreSession().use { smsSession ->
                    applyPreparedStreamingArchive(
                        preparedRestore = activeSession.preparedRestore,
                        blobSource = activeSession.blobSource,
                        conflictPolicy = conflictPolicy,
                        session = smsSession,
                        contentSelection = contentSelection,
                    )
                }
            }
        }

    private suspend fun restoreStreamingPsmsbk01(request: StreamingRestoreRequest): RestoreOutcome {
        val effectiveStagingDir =
            request.stagingDirectory
                ?: File(System.getProperty("java.io.tmpdir"), "privatesms-restore-staging-${UUID.randomUUID()}")
        val createdTempDir = request.stagingDirectory == null
        val sourceStore =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = request.storageKind

                override fun openOutputStream(): OutputStream = throw UnsupportedOperationException("Restore store is read-only")

                override fun openInputStream(): InputStream =
                    throw UnsupportedOperationException("Use openInputStreamSuspend() for suspending restore streams")

                override suspend fun openInputStreamSuspend(): InputStream = request.openArchiveStream()
            }

        var preparedRestore: PreparedStreamingRestore<StreamingScanResult>? = null
        var handedOffSession = false
        try {
            return store.openSmsRestoreSession().use { session ->
                val prepared = prepareStreamingPass1(request, sourceStore, effectiveStagingDir, session)
                preparedRestore = prepared
                val pendingOutcome =
                    buildPendingStreamingOutcomeOrNull(
                        request = request,
                        prepared = prepared,
                        effectiveStagingDir = effectiveStagingDir,
                        createdTempDir = createdTempDir,
                        logger = logger,
                        simRemappingReport =
                            if (request.requirePreview) {
                                evaluateSimRemapping(prepared.scanResult.simSubscriptions, loadTargetSimSubscriptionsSnapshot())
                            } else {
                                RestoreSimRemappingReport()
                            },
                    )
                if (pendingOutcome != null) {
                    handedOffSession = true
                    return@use pendingOutcome
                }
                applyPreparedStreamingArchive(
                    preparedRestore = prepared,
                    blobSource = request.blobSource,
                    conflictPolicy = request.conflictPolicy,
                    session = session,
                    contentSelection = request.contentSelection,
                )
            }
        } finally {
            if (!handedOffSession) {
                preparedRestore?.close()
                if (createdTempDir) {
                    effectiveStagingDir.deleteRecursively()
                }
            }
        }
    }

    private suspend fun prepareStreamingPass1(
        request: StreamingRestoreRequest,
        sourceStore: BackupArtifactStore,
        stagingDirectory: File,
        session: SmsRestoreSession,
    ): PreparedStreamingRestore<StreamingScanResult> {
        val shouldClassifyInPass1 =
            request.requirePreview || request.conflictPolicy == ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION
        val isStoreEmpty = if (shouldClassifyInPass1) session.isSmsStoreEmpty() else true
        val checkExistingInPass1 = shouldClassifyInPass1 && !isStoreEmpty

        return streamingEngine.beginRestorePass1Suspend(
            sourceStore = sourceStore,
            credential = createStreamingCredential(request.credential),
            stagingDirectory = stagingDirectory,
            expectedPlaintextSha256Hex = request.expectedPlaintextSha256Hex,
        ) { pass1Stream, _ ->
            val counter = StreamingPass1Counter(includeProtectedVaultInPreview = request.includeProtectedVaultInPreview)
            BackupArchiveNdjsonCodec.forEachRecordSuspend(pass1Stream) { record ->
                counter.record(
                    record = record,
                    checkConflicts = checkExistingInPass1,
                    classifyPreview = shouldClassifyInPass1,
                    session = session,
                )
            }
            counter.toScanResult()
        }
    }

    private suspend fun applyPreparedStreamingArchive(
        preparedRestore: PreparedStreamingRestore<StreamingScanResult>,
        blobSource: SidecarBlobSource?,
        conflictPolicy: ConflictResolutionPolicy,
        session: SmsRestoreSession,
        contentSelection: RestoreContentSelection = RestoreContentSelection(),
    ): RestoreOutcome.Completed {
        val scan = preparedRestore.scanResult
        val streamingMms = store.supportsStreamingMmsPersistence()
        val targetSimSnapshot = loadTargetSimSubscriptionsSnapshot()
        val completed =
            preparedRestore.executePass2Suspend(transactionRunner = store.asTransactionRunner()) { verifiedStream, metadata ->
                val existingMms = if (streamingMms || !contentSelection.includeSms) emptyList() else store.currentMmsMessages()
                val acc = StreamingApplyAccumulator(existingMms, SMS_MERGE_BATCH_SIZE, targetSimSnapshot.activeSims)
                if (!contentSelection.includeProtectedVault) {
                    acc.blockedVaultConversationKeys.addAll(scan.blockedVaultConversationKeys)
                    if (scan.failClosedVaultMetadata) {
                        acc.failClosedVaultMetadata = true
                    }
                }
                val vaultGate = resolveLockedVaultMetadataGate(store, acc, contentSelection)
                BackupArchiveNdjsonCodec.forEachRecordSuspend(verifiedStream) { record ->
                    processStreamingRecord(
                        record = record,
                        acc = acc,
                        conflictPolicy = conflictPolicy,
                        blobSource = blobSource,
                        session = session,
                        blobTable = scan.blobTable,
                        streamingMms = streamingMms,
                        contentSelection = contentSelection,
                        vaultGate = vaultGate,
                    )
                }
                val effectiveMmsBlobSource = if (contentSelection.includeMmsAttachments) blobSource else null
                if (contentSelection.includeSms) {
                    val filterTombstones = contentSelection.hasMessageFilter || !contentSelection.includeProtectedVault
                    flushStreamingMessagesAndVault(
                        store = store,
                        acc = acc,
                        session = session,
                        conflictPolicy = conflictPolicy,
                        blobTable = scan.blobTable,
                        blobSource = effectiveMmsBlobSource,
                        streamingMms = streamingMms,
                        filterTombstonesToIncludedMetaIds = filterTombstones,
                        flushPendingMms = { flushPendingMmsBatch(acc, scan.blobTable, effectiveMmsBlobSource, streamingMms) },
                    )
                }
                finalizeStreamingPass2(
                    acc = acc,
                    scan = scan,
                    session = session,
                    contentSelection = contentSelection,
                    conflictPolicy = conflictPolicy,
                    effectiveMmsBlobSource = effectiveMmsBlobSource,
                    targetSimSnapshot = targetSimSnapshot,
                    plaintextSha256Hex = metadata.plaintextSha256Hex,
                    vaultGate = vaultGate,
                )
            }
        if (completed.organizationCounts.customSmsParserRulesRestored > 0) runPostRestoreCustomRuleBackfill(store, logger)
        if (completed.organizationCounts.blockRulesRestored > 0) runPostRestoreBlockedDerivedArtifactPurge(store, logger)
        return completed
    }

    @Suppress("LongParameterList")
    private suspend fun finalizeStreamingPass2(
        acc: StreamingApplyAccumulator,
        scan: StreamingScanResult,
        session: SmsRestoreSession,
        contentSelection: RestoreContentSelection,
        conflictPolicy: ConflictResolutionPolicy,
        effectiveMmsBlobSource: SidecarBlobSource?,
        targetSimSnapshot: BackupSimSubscriptionsSnapshot,
        plaintextSha256Hex: String,
        vaultGate: LockedVaultMetadataGate? = null,
    ): RestoreOutcome.Completed {
        val auxCounts =
            mergeAuxiliaryRecords(
                store = store,
                incomingRules = if (contentSelection.includeRules) acc.incomingRules else emptyList(),
                incomingScopedRules = if (contentSelection.includeRules) acc.incomingScopedRules else emptyList(),
                incomingReminders = if (contentSelection.includeReminders) acc.incomingReminders else emptyList(),
                incomingFinance = if (contentSelection.includeFinance) acc.incomingFinance else emptyList(),
                resolveSmsProviderId = session::resolveSmsProviderIdByFingerprint,
                vaultGate = vaultGate,
                isLinkedMessageBlocked = { fp, protocol, sourceId ->
                    isLinkedMessageBlockedByVault(acc, fp, protocol, sourceId)
                },
            )
        val orgCounts =
            flushOrganizationRecords(
                store = store,
                acc = acc,
                session = session,
                contentSelection = contentSelection,
                conflictPolicy = conflictPolicy,
                blobTable = scan.blobTable,
                blobSource = effectiveMmsBlobSource,
                vaultGate = vaultGate,
            )
        val simRemappingReport = evaluateAppliedSimRemapping(acc, scan, contentSelection, targetSimSnapshot)
        logStreamingRestoreCompleted(logger, acc, orgCounts, scan.schemaVersion, simRemappingReport)
        return buildStreamingRestoreOutcome(
            acc,
            auxCounts.rulesAdded,
            auxCounts.remindersAdded,
            auxCounts.financeAdded,
            orgCounts,
            scan,
            plaintextSha256Hex,
            simRemappingReport,
        )
    }

    /**
     * Evaluates SIM remapping preview against the current device's active SIMs and phone-state
     * permission status (used when refreshing preview state after permission changes).
     */
    fun evaluateSimRemappingPreview(sourceSims: List<SimSubscriptionBackupRecord>): RestoreSimRemappingReport =
        evaluateSimRemapping(sourceSims, loadTargetSimSubscriptionsSnapshot())

    private fun loadTargetSimSubscriptionsSnapshot(): BackupSimSubscriptionsSnapshot =
        runCatching { simMetadataProvider.loadActiveSimSubscriptionsSnapshot() }
            .getOrDefault(BackupSimSubscriptionsSnapshot(activeSims = emptyList(), hasPhoneStatePermission = true))

    @Suppress("LongParameterList")
    private suspend fun processStreamingRecord(
        record: NdjsonArchiveRecord,
        acc: StreamingApplyAccumulator,
        conflictPolicy: ConflictResolutionPolicy,
        blobSource: SidecarBlobSource?,
        session: SmsRestoreSession,
        blobTable: Map<String, SidecarBlobReference>,
        streamingMms: Boolean,
        contentSelection: RestoreContentSelection = RestoreContentSelection(),
        vaultGate: LockedVaultMetadataGate? = null,
    ) {
        when (record) {
            is NdjsonArchiveRecord.Sms ->
                processSmsStreamingRecord(record, acc, conflictPolicy, session, contentSelection, vaultGate)
            is NdjsonArchiveRecord.Mms ->
                processMmsRecordSelection(record, acc, blobTable, blobSource, streamingMms, session, contentSelection, vaultGate)
            is NdjsonArchiveRecord.VaultTrashSms,
            is NdjsonArchiveRecord.VaultTrashMms,
            is NdjsonArchiveRecord.VaultedThread,
            is NdjsonArchiveRecord.SuppressionTombstone,
            ->
                processFilteredVaultStreamingRecord(
                    store = store,
                    record = record,
                    acc = acc,
                    blobTable = blobTable,
                    blobSource = blobSource,
                    contentSelection = contentSelection,
                )
            is NdjsonArchiveRecord.BlobRef -> Unit
            else ->
                if (!accumulateSimpleStreamingRecord(record, acc, contentSelection)) {
                    processOrganizationStreamingRecord(record, acc, contentSelection)
                }
        }
    }

    @Suppress("LongParameterList")
    private suspend fun processSmsStreamingRecord(
        record: NdjsonArchiveRecord.Sms,
        acc: StreamingApplyAccumulator,
        conflictPolicy: ConflictResolutionPolicy,
        session: SmsRestoreSession,
        contentSelection: RestoreContentSelection,
        vaultGate: LockedVaultMetadataGate? = null,
    ) {
        if (!contentSelection.includeSms || !matchesSmsSelection(record.record, contentSelection)) return
        if (vaultGate != null && !vaultGate.isSmsRecordAllowed(record.record, session)) {
            acc.recordBlockedSms(record.record)
            return
        }
        if (contentSelection.hasMessageFilter) {
            acc.recordIncludedSms(record.record)
        }
        val remappedSms = acc.simRemapper.remapSmsRecord(record.record)
        acc.smsBatch.add(remappedSms to record.customFolderName)
        if (acc.smsBatch.size >= SMS_MERGE_BATCH_SIZE) {
            flushStreamingSmsBatch(acc, session, conflictPolicy)
        }
    }

    @Suppress("LongParameterList")
    private suspend fun processMmsRecordSelection(
        record: NdjsonArchiveRecord.Mms,
        acc: StreamingApplyAccumulator,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        streamingMms: Boolean,
        session: SmsRestoreSession,
        contentSelection: RestoreContentSelection,
        vaultGate: LockedVaultMetadataGate? = null,
    ) {
        if (!contentSelection.includeSms || !matchesMmsSelection(record.record, contentSelection)) return
        if (vaultGate != null && !vaultGate.isMmsRecordAllowed(record.record, session)) {
            acc.recordBlockedMms(record.record)
            return
        }
        if (contentSelection.hasMessageFilter) {
            acc.recordIncludedMms(record.record)
        }
        val filteredMms = acc.simRemapper.remapMmsRecord(filterMmsForSelection(record.record, contentSelection))
        val effectiveBlobSource = if (contentSelection.includeMmsAttachments) blobSource else null
        processMmsStreamingRecord(filteredMms, acc, blobTable, effectiveBlobSource, streamingMms)
    }

    private suspend fun processMmsStreamingRecord(
        mms: MmsMessageRecord,
        acc: StreamingApplyAccumulator,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        streamingMms: Boolean,
    ) {
        when {
            blobSource?.supportsConcurrentDownloads == true -> {
                acc.pendingMmsBatch.add(mms)
                if (acc.pendingMmsBatch.size >= MMS_CONCURRENT_RESTORE_BATCH_SIZE) {
                    flushPendingMmsBatch(acc, blobTable, blobSource, streamingMms)
                }
            }
            streamingMms -> applyStreamingMmsRecord(store, mms, acc, blobTable, blobSource)
            else ->
                applyIncomingMmsRecord(
                    incomingMms = mms,
                    acc = acc,
                    blobTable = blobTable,
                    blobSource = blobSource,
                )
        }
    }

    private suspend fun processOrganizationStreamingRecord(
        record: NdjsonArchiveRecord,
        acc: StreamingApplyAccumulator,
        contentSelection: RestoreContentSelection = RestoreContentSelection(),
    ) {
        when (record) {
            is NdjsonArchiveRecord.BlockRule -> {
                if (!contentSelection.includeRules) return
                acc.blockRuleBuffer.add(record.record)
            }
            is NdjsonArchiveRecord.KeywordSortingRule -> {
                if (!contentSelection.includeRules) return
                acc.keywordSortingRulesRestored +=
                    bufferAndFlushOrgBatch(
                        acc.keywordSortingRuleBuffer,
                        record.record,
                        store::restoreKeywordSortingRulesBatch,
                    )
            }
            is NdjsonArchiveRecord.CustomFolder -> {
                if (!contentSelection.includeRules) return
                acc.customFoldersRestored +=
                    bufferAndFlushOrgBatch(acc.customFolderBuffer, record.record, store::restoreCustomFoldersBatch)
            }
            is NdjsonArchiveRecord.StarredMessage ->
                if (shouldBufferMessageMetadata(record.record.messageFingerprint, contentSelection)) {
                    acc.starredMessageBuffer.add(record.record)
                }
            is NdjsonArchiveRecord.SingleMessageOverride ->
                if (shouldBufferMessageMetadata(record.record.messageFingerprint, contentSelection)) {
                    acc.singleMessageOverrideBuffer.add(record.record)
                }
            is NdjsonArchiveRecord.ThreadTriageState ->
                if (shouldBufferThreadMetadata(
                        threadKey = record.record.threadKey,
                        normalizedAddressKey = record.record.normalizedAddressKey,
                        timestampEpochMs = record.record.updatedAtMillis,
                        contentSelection = contentSelection,
                    )
                ) {
                    acc.threadTriageBuffer.add(record.record)
                }
            else -> bufferSecondaryOrganizationRecord(record, acc, contentSelection)
        }
    }

    private suspend inline fun <T> bufferAndFlushOrgBatch(
        buffer: MutableList<T>,
        item: T,
        flush: suspend (List<T>) -> Int,
    ): Int {
        buffer.add(item)
        if (buffer.size < ORG_RECORD_BATCH_SIZE) return 0
        val count = flush(buffer)
        buffer.clear()
        return count
    }

    private suspend fun flushPendingMmsBatch(
        acc: StreamingApplyAccumulator,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        streamingMms: Boolean,
    ) {
        if (acc.pendingMmsBatch.isEmpty()) return
        val batch = acc.pendingMmsBatch.toList()
        acc.pendingMmsBatch.clear()
        val batchShas =
            batch.flatMapTo(HashSet()) { mms ->
                mms.parts.mapNotNull { it.blobSha256 }
            }
        val prefetched =
            if (blobSource != null && blobSource.supportsConcurrentDownloads && batchShas.isNotEmpty()) {
                prefetchSidecarBlobs(
                    requestedShas = batchShas,
                    blobTable = blobTable,
                    blobSource = blobSource,
                    ioDispatcher = dispatcherProvider.io,
                )
            } else {
                null
            }
        val effectiveBlobSource = prefetched ?: blobSource
        try {
            for (mms in batch) {
                if (streamingMms) {
                    applyStreamingMmsRecord(store, mms, acc, blobTable, effectiveBlobSource)
                } else {
                    applyIncomingMmsRecord(
                        incomingMms = mms,
                        acc = acc,
                        blobTable = blobTable,
                        blobSource = effectiveBlobSource,
                    )
                }
            }
        } finally {
            prefetched?.close()
        }
    }

    private suspend fun applyIncomingMmsRecord(
        incomingMms: MmsMessageRecord,
        acc: StreamingApplyAccumulator,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
    ) {
        acc.mmsInArchive++
        val mmsFp = MessageDeduplicator.mmsFingerprint(incomingMms)
        if (mmsFp in acc.existingMmsFingerprints) {
            acc.mmsDuplicatesSkipped++
        } else {
            acc.mergedMms.add(incomingMms)
            acc.existingMmsFingerprints.add(mmsFp)
            acc.mmsInserted++
        }

        for (part in incomingMms.parts) {
            val blobSha =
                part.blobSha256
                    ?.trim()
                    ?.lowercase()
                    ?.takeIf { it.isNotEmpty() } ?: continue
            if (blobSha in acc.restoredAttachmentShas) continue
            restoreAttachmentPart(store, part, blobSha, acc, blobTable, blobSource)
        }
    }

    private suspend fun applyLegacyPayload(
        payload: BackupPayload,
        verifiedPayloadSha256: String,
        conflictPolicy: ConflictResolutionPolicy,
        requirePreview: Boolean = false,
        contentSelection: RestoreContentSelection = RestoreContentSelection(),
    ): RestoreOutcome =
        applyLegacyPayloadWithStore(
            store = store,
            logger = logger,
            payload = payload,
            verifiedPayloadSha256 = verifiedPayloadSha256,
            conflictPolicy = conflictPolicy,
            requirePreview = requirePreview,
            contentSelection = contentSelection,
            batchSize = SMS_MERGE_BATCH_SIZE,
        )

    companion object {
        private const val SMS_MERGE_BATCH_SIZE = 250
        private const val ORG_RECORD_BATCH_SIZE = 200
    }
}

@Suppress("LongParameterList")
private suspend fun applyLegacyPayloadWithStore(
    store: SmsRestoreStore,
    logger: PrivacySafeLogger,
    payload: BackupPayload,
    verifiedPayloadSha256: String,
    conflictPolicy: ConflictResolutionPolicy,
    requirePreview: Boolean,
    contentSelection: RestoreContentSelection,
    batchSize: Int,
): RestoreOutcome =
    store.openSmsRestoreSession().use { session ->
        val conflictCheckPolicy =
            if (requirePreview) ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION else conflictPolicy
        val conflictingCount = countLegacyConflicts(payload.messages, conflictCheckPolicy, session)
        val preflightOutcome =
            buildLegacyPreflightOutcomeOrNull(
                payload = payload,
                verifiedPayloadSha256 = verifiedPayloadSha256,
                conflictingCount = conflictingCount,
                conflictPolicy = conflictPolicy,
                requirePreview = requirePreview,
                contentSelection = contentSelection,
                logger = logger,
            )
        if (preflightOutcome != null) return@use preflightOutcome

        val vaultGate = resolveLegacyLockedVaultMetadataGate(store, contentSelection)
        val smsStats =
            applyFilteredLegacyMessages(
                messages = payload.messages,
                contentSelection = contentSelection,
                conflictPolicy = conflictPolicy,
                session = session,
                batchSize = batchSize,
                vaultGate = vaultGate,
            )
        val auxCounts =
            mergeAuxiliaryRecords(
                store = store,
                incomingRules = if (contentSelection.includeRules) payload.senderRules else emptyList(),
                incomingReminders =
                    if (contentSelection.includeReminders) {
                        payload.reminders.map { RestorableReminderRecord(it) }
                    } else {
                        emptyList()
                    },
                incomingFinance = if (contentSelection.includeFinance) payload.financeTransactions else emptyList(),
                resolveSmsProviderId = session::resolveSmsProviderIdByFingerprint,
                vaultGate = vaultGate,
            )
        buildLegacyRestoreCompleted(
            logger = logger,
            payload = payload,
            smsStats = smsStats,
            auxCounts = auxCounts,
            verifiedPayloadSha256 = verifiedPayloadSha256,
        )
    }

private fun buildLegacyRestoreCompleted(
    logger: PrivacySafeLogger,
    payload: BackupPayload,
    smsStats: SmsBatchMergeStats,
    auxCounts: AuxMergeCounts,
    verifiedPayloadSha256: String,
): RestoreOutcome.Completed {
    logger.info(
        event = "restore_completed",
        attributes =
            mapOf(
                "insertedCount" to smsStats.inserted.toString(),
                "duplicatesSkipped" to smsStats.duplicatesSkipped.toString(),
                "schemaVersion" to payload.schemaVersion.toString(),
            ),
    )
    return RestoreOutcome.Completed(
        RestoreSummary(
            totalInArchive = payload.messages.size,
            messagesInserted = smsStats.inserted,
            duplicatesSkipped = smsStats.duplicatesSkipped,
            conflictsPreserved = smsStats.conflictsPreserved,
            conflictsOverwritten = smsStats.conflictsOverwritten,
            rulesMerged = auxCounts.rulesAdded,
            remindersMerged = auxCounts.remindersAdded,
            financeRecordsMerged = auxCounts.financeAdded,
            verifiedPayloadSha256 = verifiedPayloadSha256,
        ),
    )
}

private fun logStreamingRestoreCompleted(
    logger: PrivacySafeLogger,
    acc: StreamingApplyAccumulator,
    orgCounts: RestoredOrganizationCounts,
    schemaVersion: Int,
    simRemappingReport: RestoreSimRemappingReport,
) {
    logger.info(
        event = "restore_completed",
        attributes =
            mapOf(
                "insertedCount" to acc.insertedCount.toString(),
                "duplicatesSkipped" to acc.duplicatesSkipped.toString(),
                "mmsInserted" to acc.mmsInserted.toString(),
                "vaultItemsRestored" to acc.vaultItemsRestored.toString(),
                "trashItemsRestored" to acc.trashItemsRestored.toString(),
                "attachmentsRestored" to acc.attachmentsRestored.toString(),
                "missingAttachments" to acc.missingAttachments.toString(),
                "blockRulesRestored" to orgCounts.blockRulesRestored.toString(),
                "customFoldersRestored" to orgCounts.customFoldersRestored.toString(),
                "starredMessagesRestored" to orgCounts.starredMessagesRestored.toString(),
                "pinnedMessagesRestored" to orgCounts.pinnedMessagesRestored.toString(),
                "singleMessageOverridesRestored" to orgCounts.singleMessageOverridesRestored.toString(),
                "threadTriageStatesRestored" to orgCounts.threadTriageStatesRestored.toString(),
                "conversationNotificationPreferencesRestored" to
                    orgCounts.conversationNotificationPreferencesRestored.toString(),
                "pendingScheduledSmsRestored" to orgCounts.pendingScheduledSmsRestored.toString(),
                "settingsRestored" to orgCounts.settingsRestored.toString(),
                "passbookTransactionOverridesRestored" to orgCounts.passbookTransactionOverridesRestored.toString(),
                "passbookCategoryOverridesRestored" to orgCounts.passbookCategoryOverridesRestored.toString(),
                "trustedSendersRestored" to orgCounts.trustedSendersRestored.toString(),
                "trai1909ReportsRestored" to orgCounts.trai1909ReportsRestored.toString(),
                "passbookMonthlyBudgetsRestored" to orgCounts.passbookMonthlyBudgetsRestored.toString(),
                "passbookManualCashExpensesRestored" to orgCounts.passbookManualCashExpensesRestored.toString(),
                "passbookTransactionAnnotationsRestored" to orgCounts.passbookTransactionAnnotationsRestored.toString(),
                "passbookHiddenAccountsRestored" to orgCounts.passbookHiddenAccountsRestored.toString(),
                "passbookAccountNicknamesRestored" to orgCounts.passbookAccountNicknamesRestored.toString(),
                "passbookRefundLinksRestored" to orgCounts.passbookRefundLinksRestored.toString(),
                "passbookRecurringCommitmentsRestored" to orgCounts.passbookRecurringCommitmentsRestored.toString(),
                "passbookManualRecurringTemplatesRestored" to
                    orgCounts.passbookManualRecurringTemplatesRestored.toString(),
                "passbookManualRecurringOccurrencesRestored" to
                    orgCounts.passbookManualRecurringOccurrencesRestored.toString(),
                "passbookSavingsGoalsRestored" to orgCounts.passbookSavingsGoalsRestored.toString(),
                "passbookSavingsGoalContributionsRestored" to
                    orgCounts.passbookSavingsGoalContributionsRestored.toString(),
                "passbookIouEntriesRestored" to orgCounts.passbookIouEntriesRestored.toString(),
                "passbookIouSettlementLinksRestored" to orgCounts.passbookIouSettlementLinksRestored.toString(),
                "passbookManualAccountsRestored" to orgCounts.passbookManualAccountsRestored.toString(),
                "passbookNetWorthSnapshotsRestored" to orgCounts.passbookNetWorthSnapshotsRestored.toString(),
                "passbookCsvImportBatchesRestored" to orgCounts.passbookCsvImportBatchesRestored.toString(),
                "passbookCsvImportedTransactionsRestored" to
                    orgCounts.passbookCsvImportedTransactionsRestored.toString(),
                "passbookReceiptAttachmentsRestored" to
                    orgCounts.passbookReceiptAttachmentsRestored.toString(),
                "customSmsParserRulesRestored" to
                    orgCounts.customSmsParserRulesRestored.toString(),
                "passbookSmartRemindersRestored" to orgCounts.passbookSmartRemindersRestored.toString(),
                "savedOfferBookmarksRestored" to orgCounts.savedOfferBookmarksRestored.toString(),
                "simRemappingState" to simRemappingReport.state.name,
                "simRemappedCount" to simRemappingReport.remappedSimCount.toString(),
                "schemaVersion" to schemaVersion.toString(),
            ) + passbookDuplicateRestoreLogAttributes(orgCounts),
    )
}

private fun passbookDuplicateRestoreLogAttributes(orgCounts: RestoredOrganizationCounts): Map<String, String> =
    mapOf(
        "passbookMergedDuplicateLinksRestored" to orgCounts.passbookMergedDuplicateLinksRestored.toString(),
        "passbookDismissedDuplicatePairsRestored" to orgCounts.passbookDismissedDuplicatePairsRestored.toString(),
    )

@Suppress("LongParameterList")
private fun buildStreamingRestoreOutcome(
    acc: StreamingApplyAccumulator,
    rulesAdded: Int,
    remindersAdded: Int,
    financeAdded: Int,
    orgCounts: RestoredOrganizationCounts,
    scan: StreamingScanResult,
    verifiedPayloadSha256: String,
    simRemappingReport: RestoreSimRemappingReport = RestoreSimRemappingReport(),
): RestoreOutcome.Completed =
    RestoreOutcome.Completed(
        summary =
            RestoreSummary(
                totalInArchive = scan.totalSmsInArchive,
                messagesInserted = acc.insertedCount,
                duplicatesSkipped = acc.duplicatesSkipped,
                conflictsPreserved = acc.conflictsPreserved,
                conflictsOverwritten = acc.conflictsOverwritten,
                rulesMerged = rulesAdded,
                remindersMerged = remindersAdded,
                financeRecordsMerged = financeAdded,
                verifiedPayloadSha256 = verifiedPayloadSha256,
                mmsMessagesInArchive = acc.mmsInArchive,
                mmsMessagesInserted = acc.mmsInserted,
                mmsDuplicatesSkipped = acc.mmsDuplicatesSkipped,
                attachmentsRestored = acc.attachmentsRestored,
                missingAttachments = acc.missingAttachments,
                vaultItemsRestored = acc.vaultItemsRestored,
                trashItemsRestored = acc.trashItemsRestored,
                vaultedThreadsRestored = acc.vaultedThreadsRestored,
                tombstonesRestored = acc.tombstonesRestored,
                warnings = acc.warnings.toList(),
            ),
        organizationCounts = orgCounts,
        simRemappingReport = simRemappingReport,
    )

@Suppress("LongParameterList")
private suspend fun flushStreamingMessagesAndVault(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    session: SmsRestoreSession,
    conflictPolicy: ConflictResolutionPolicy,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
    streamingMms: Boolean,
    filterTombstonesToIncludedMetaIds: Boolean,
    flushPendingMms: suspend () -> Unit,
) {
    flushStreamingSmsBatch(acc, session, conflictPolicy)
    flushPendingMms()
    if (!streamingMms && (acc.mergedMms.isNotEmpty() || acc.existingMmsCount > 0)) {
        acc.mergedMms.sortBy { it.timestampEpochMs }
        store.replaceAllMmsMessages(acc.mergedMms)
    }
    flushVaultTrashBuffers(
        store = store,
        acc = acc,
        blobTable = blobTable,
        blobSource = blobSource,
        includeTombstones = true,
        session = session,
        filterTombstonesToIncludedMetaIds = filterTombstonesToIncludedMetaIds,
    )
}

@Suppress("LongParameterList")
private suspend fun processFilteredVaultStreamingRecord(
    store: SmsRestoreStore,
    record: NdjsonArchiveRecord,
    acc: StreamingApplyAccumulator,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
    contentSelection: RestoreContentSelection,
) {
    if (isBlockedByProtectedVaultGate(record, contentSelection)) {
        recordBlockedVaultConversationKey(record, acc)
        recordBlockedVaultMessageReference(record, acc)
        return
    }
    if (!contentSelection.includeSms || !matchesVaultRecordSelection(record, contentSelection)) return
    recordIncludedVaultMetaId(record, acc)
    if (contentSelection.hasMessageFilter) {
        recordIncludedVaultConversationKey(record, acc)
    }
    val effectiveBlobSource = if (contentSelection.includeMmsAttachments) blobSource else null
    val remappedRecord =
        remapVaultRecordSubscriptions(
            filterVaultRecordForSelection(record, contentSelection),
            acc.simRemapper,
        )
    processVaultTrashStreamingRecord(
        store = store,
        record = remappedRecord,
        acc = acc,
        blobTable = blobTable,
        blobSource = effectiveBlobSource,
    )
}

@Suppress("LongParameterList")
private suspend fun applyFilteredLegacyMessages(
    messages: List<SmsMessageRecord>,
    contentSelection: RestoreContentSelection,
    conflictPolicy: ConflictResolutionPolicy,
    session: SmsRestoreSession,
    batchSize: Int,
    vaultGate: LockedVaultMetadataGate? = null,
): SmsBatchMergeStats {
    if (!contentSelection.includeSms || vaultGate?.failClosed == true) return SmsBatchMergeStats()
    val filtered =
        messages.filter { record ->
            (!contentSelection.hasMessageFilter || matchesSmsSelection(record, contentSelection)) &&
                (vaultGate == null || vaultGate.isSmsRecordAllowed(record, session))
        }
    return if (filtered.isNotEmpty()) {
        applyLegacySmsBatches(filtered, conflictPolicy, session, batchSize)
    } else {
        SmsBatchMergeStats()
    }
}

private fun evaluateAppliedSimRemapping(
    acc: StreamingApplyAccumulator,
    scan: StreamingScanResult,
    contentSelection: RestoreContentSelection,
    targetSimSnapshot: BackupSimSubscriptionsSnapshot,
): RestoreSimRemappingReport {
    if (!contentSelection.includeSms && !contentSelection.includeSettings) {
        return RestoreSimRemappingReport()
    }
    val effectiveSourceSims = acc.sourceSimSubscriptions.ifEmpty { scan.simSubscriptions }
    return evaluateSimRemapping(effectiveSourceSims, targetSimSnapshot)
}

@Suppress("LongParameterList")
private fun buildPendingStreamingOutcomeOrNull(
    request: BackupRestoreManager.StreamingRestoreRequest,
    prepared: PreparedStreamingRestore<StreamingScanResult>,
    effectiveStagingDir: File,
    createdTempDir: Boolean,
    logger: PrivacySafeLogger,
    simRemappingReport: RestoreSimRemappingReport = RestoreSimRemappingReport(),
): RestoreOutcome? {
    val scan = prepared.scanResult
    if (request.requirePreview) {
        return RestoreOutcome.PreviewReady(
            preview = scan.toPreview(simRemappingReport = simRemappingReport),
            verifiedPayloadSha256 = prepared.metadata.plaintextSha256Hex,
            pendingSession =
                PendingStreamingRestoreSession(
                    preparedRestore = prepared,
                    blobSource = request.blobSource,
                    stagingDirectory = effectiveStagingDir,
                    createdTempDir = createdTempDir,
                ),
        )
    }
    if (scan.conflictingCount > 0 &&
        request.conflictPolicy == ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION &&
        request.contentSelection.includeSms
    ) {
        logger.warn(
            event = "restore_confirmation_required",
            attributes = mapOf("archiveCount" to scan.totalSmsInArchive.toString()),
        )
        return RestoreOutcome.ConfirmationRequired(
            conflictingMessageCount = scan.conflictingCount,
            totalArchiveMessages = scan.totalSmsInArchive,
            verifiedPayloadSha256 = prepared.metadata.plaintextSha256Hex,
            pendingSession =
                PendingStreamingRestoreSession(
                    preparedRestore = prepared,
                    blobSource = request.blobSource,
                    stagingDirectory = effectiveStagingDir,
                    createdTempDir = createdTempDir,
                ),
        )
    }
    return null
}

@Suppress("LongParameterList")
private fun buildLegacyPreflightOutcomeOrNull(
    payload: BackupPayload,
    verifiedPayloadSha256: String,
    conflictingCount: Int,
    conflictPolicy: ConflictResolutionPolicy,
    requirePreview: Boolean,
    contentSelection: RestoreContentSelection,
    logger: PrivacySafeLogger,
): RestoreOutcome? {
    if (requirePreview) {
        val conversationAccumulator = RestoreConversationSummaryAccumulator()
        payload.messages.forEach { sms ->
            conversationAccumulator.recordMessage(
                conversationKey = RestoreConversationKeyNormalizer.smsKey(sms.address),
                displayLabel = RestoreConversationKeyNormalizer.smsDisplayLabel(sms.address),
                timestampEpochMs = sms.timestampEpochMs,
                rawSnippet = RestoreSnippetFormatter.smsSnippet(sms),
            )
        }
        return RestoreOutcome.PreviewReady(
            preview =
                RestoreArchivePreview(
                    smsCount = payload.messages.size,
                    rulesCount = payload.senderRules.size,
                    remindersCount = payload.reminders.size,
                    financeCount = payload.financeTransactions.size,
                    conflictingMessageCount = conflictingCount,
                    schemaVersion = payload.schemaVersion,
                    conversations = conversationAccumulator.buildSummaries(),
                    earliestTimestampEpochMs = conversationAccumulator.earliestTimestampEpochMs,
                    latestTimestampEpochMs = conversationAccumulator.latestTimestampEpochMs,
                ),
            verifiedPayloadSha256 = verifiedPayloadSha256,
            pendingSession = null,
        )
    }
    if (conflictingCount > 0 &&
        conflictPolicy == ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION &&
        contentSelection.includeSms
    ) {
        logger.warn(
            event = "restore_confirmation_required",
            attributes = mapOf("archiveCount" to payload.messages.size.toString()),
        )
        return RestoreOutcome.ConfirmationRequired(
            conflictingMessageCount = conflictingCount,
            totalArchiveMessages = payload.messages.size,
            verifiedPayloadSha256 = verifiedPayloadSha256,
        )
    }
    return null
}

private fun matchesSmsSelection(
    record: SmsMessageRecord,
    contentSelection: RestoreContentSelection,
): Boolean =
    !contentSelection.hasMessageFilter ||
        contentSelection.matchesMessage(
            conversationKey = RestoreConversationKeyNormalizer.smsKey(record.address),
            timestampEpochMs = record.timestampEpochMs,
        )

private fun matchesMmsSelection(
    record: MmsMessageRecord,
    contentSelection: RestoreContentSelection,
): Boolean =
    !contentSelection.hasMessageFilter ||
        contentSelection.matchesMessage(
            conversationKey = RestoreConversationKeyNormalizer.mmsKey(record),
            timestampEpochMs = record.timestampEpochMs,
        )

private fun isBlockedByProtectedVaultGate(
    record: NdjsonArchiveRecord,
    contentSelection: RestoreContentSelection,
): Boolean {
    if (contentSelection.includeProtectedVault) return false
    return when (record) {
        is NdjsonArchiveRecord.VaultTrashSms ->
            isProtectedVaultRecord(record.record.storageState, record.record.originBeforeTrash)
        is NdjsonArchiveRecord.VaultTrashMms ->
            isProtectedVaultRecord(record.record.storageState, record.record.originBeforeTrash)
        is NdjsonArchiveRecord.VaultedThread -> true
        else -> false
    }
}

private fun matchesVaultRecordSelection(
    record: NdjsonArchiveRecord,
    contentSelection: RestoreContentSelection,
): Boolean {
    if (isBlockedByProtectedVaultGate(record, contentSelection)) return false
    if (!contentSelection.hasMessageFilter) return true
    return when (record) {
        is NdjsonArchiveRecord.VaultTrashSms ->
            contentSelection.matchesMessage(
                conversationKey = RestoreConversationKeyNormalizer.vaultTrashSmsKey(record.record),
                timestampEpochMs = record.record.timestampMillis,
            )
        is NdjsonArchiveRecord.VaultTrashMms ->
            contentSelection.matchesMessage(
                conversationKey = RestoreConversationKeyNormalizer.vaultTrashMmsKey(record.record),
                timestampEpochMs = record.record.timestampMillis,
            )
        is NdjsonArchiveRecord.VaultedThread ->
            contentSelection.matchesConversation(
                RestoreConversationKeyNormalizer.vaultedThreadKey(record.record),
            )
        is NdjsonArchiveRecord.SuppressionTombstone -> true
        else -> true
    }
}

private fun recordIncludedVaultMetaId(
    record: NdjsonArchiveRecord,
    acc: StreamingApplyAccumulator,
) {
    when (record) {
        is NdjsonArchiveRecord.VaultTrashSms -> acc.includedVaultMetaIds.add(record.record.originalMessageMetaId)
        is NdjsonArchiveRecord.VaultTrashMms -> acc.includedVaultMetaIds.add(record.record.originalMessageMetaId)
        else -> Unit
    }
}

private fun recordIncludedVaultConversationKey(
    record: NdjsonArchiveRecord,
    acc: StreamingApplyAccumulator,
) {
    when (record) {
        is NdjsonArchiveRecord.VaultTrashSms ->
            acc.includedConversationKeys.add(RestoreConversationKeyNormalizer.vaultTrashSmsKey(record.record))
        is NdjsonArchiveRecord.VaultTrashMms ->
            acc.includedConversationKeys.add(RestoreConversationKeyNormalizer.vaultTrashMmsKey(record.record))
        is NdjsonArchiveRecord.VaultedThread ->
            acc.includedConversationKeys.add(RestoreConversationKeyNormalizer.vaultedThreadKey(record.record))
        else -> Unit
    }
}

private fun recordBlockedVaultConversationKey(
    record: NdjsonArchiveRecord,
    acc: StreamingApplyAccumulator,
) {
    val key =
        when (record) {
            is NdjsonArchiveRecord.VaultTrashSms ->
                RestoreMetadataKeyNormalizer.normalizeAddressOrGroupKeyOrNull(record.record.address)
                    ?: RestoreConversationKeyNormalizer.vaultTrashSmsKey(record.record)
            is NdjsonArchiveRecord.VaultTrashMms ->
                RestoreConversationKeyNormalizer.vaultTrashMmsKey(record.record)
            is NdjsonArchiveRecord.VaultedThread ->
                RestoreMetadataKeyNormalizer.normalizeAddressOrGroupKeyOrNull(record.record.normalizedAddressKey)
                    ?: RestoreConversationKeyNormalizer.vaultedThreadKey(record.record)
            else -> null
        }
    if (!key.isNullOrBlank() && key != RestoreConversationKeyNormalizer.UNKNOWN_CONVERSATION_KEY) {
        acc.blockedVaultConversationKeys.add(key)
    }
}

private fun recordBlockedVaultMessageReference(
    record: NdjsonArchiveRecord,
    acc: StreamingApplyAccumulator,
) {
    when (record) {
        is NdjsonArchiveRecord.VaultTrashSms -> {
            val sms = record.record
            val timestamp = if (sms.dateMillis > 0L) sms.dateMillis else sms.timestampMillis
            acc.blockedVaultSmsFingerprints.add(
                MessageDeduplicator.messageFingerprint(
                    address = sms.address,
                    timestampEpochMs = timestamp,
                    body = sms.body,
                    messageType = sms.smsType,
                ),
            )
            if (sms.timestampMillis > 0L && sms.timestampMillis != timestamp) {
                acc.blockedVaultSmsFingerprints.add(
                    MessageDeduplicator.messageFingerprint(
                        address = sms.address,
                        timestampEpochMs = sms.timestampMillis,
                        body = sms.body,
                        messageType = sms.smsType,
                    ),
                )
            }
            if (sms.originalProviderId > 0L) {
                acc.blockedVaultSmsProviderIds.add(sms.originalProviderId)
            }
        }
        is NdjsonArchiveRecord.VaultTrashMms -> {
            val mms = record.record
            val mmsRecord =
                MmsMessageRecord(
                    timestampEpochMs = mms.timestampMillis,
                    messageBox = mms.pdu.msgBox,
                    messageId = mms.pdu.messageIdHeader,
                    subject = mms.pdu.subject,
                    addresses = mms.addresses.map { MmsAddressRecord(type = it.addrType, address = it.address) },
                    parts =
                        mms.parts.map { part ->
                            MmsPartRecord(
                                seq = part.seq,
                                contentType = part.contentType,
                                fileName = part.fileName.orEmpty(),
                                inlineText = part.textContent,
                                blobSha256 = part.blobSha256,
                                byteSize = part.plaintextByteSize ?: 0L,
                            )
                        },
                )
            acc.blockedVaultMmsFingerprints.add(MessageDeduplicator.mmsFingerprint(mmsRecord))
            if (mms.pdu.originalPduId > 0L) {
                acc.blockedVaultMmsProviderIds.add(mms.pdu.originalPduId)
            }
        }
        else -> Unit
    }
}

private fun matchesThreadMetadataAtBufferTime(
    threadKey: String,
    normalizedAddressKey: String?,
    timestampEpochMs: Long,
    contentSelection: RestoreContentSelection,
): Boolean {
    if (!contentSelection.hasMessageFilter) return true
    val conversationKey =
        RestoreMetadataKeyNormalizer.threadRecordKeyOrNull(threadKey, normalizedAddressKey)
            ?: return false
    if (contentSelection.hasConversationFilter && !contentSelection.matchesConversation(conversationKey)) {
        return false
    }
    if (contentSelection.hasDateRangeFilter &&
        timestampEpochMs > 0L &&
        !contentSelection.matchesTimestamp(timestampEpochMs)
    ) {
        return false
    }
    return true
}

private fun shouldBufferThreadMetadata(
    threadKey: String,
    normalizedAddressKey: String?,
    timestampEpochMs: Long,
    contentSelection: RestoreContentSelection,
): Boolean =
    contentSelection.includeSms &&
        matchesThreadMetadataAtBufferTime(
            threadKey = threadKey,
            normalizedAddressKey = normalizedAddressKey,
            timestampEpochMs = timestampEpochMs,
            contentSelection = contentSelection,
        )

private fun shouldBufferThreadPreferenceMetadata(
    threadKey: String,
    normalizedAddressKey: String?,
    timestampEpochMs: Long,
    contentSelection: RestoreContentSelection,
): Boolean =
    (contentSelection.includeSettings || contentSelection.includeSms) &&
        matchesThreadMetadataAtBufferTime(
            threadKey = threadKey,
            normalizedAddressKey = normalizedAddressKey,
            timestampEpochMs = timestampEpochMs,
            contentSelection = contentSelection,
        )

private fun shouldBufferMessageMetadata(
    fingerprint: String?,
    contentSelection: RestoreContentSelection,
): Boolean =
    contentSelection.includeSms &&
        (!contentSelection.hasMessageFilter || !fingerprint.isNullOrBlank())

private fun matchesThreadMetadataAtFlushTime(
    threadKey: String,
    normalizedAddressKey: String?,
    timestampEpochMs: Long,
    contentSelection: RestoreContentSelection,
    includedConversationKeys: Set<String>,
): Boolean {
    if (!contentSelection.hasMessageFilter) return true
    val conversationKey =
        RestoreMetadataKeyNormalizer.threadRecordKeyOrNull(threadKey, normalizedAddressKey)
            ?: return false
    if (contentSelection.hasConversationFilter && !contentSelection.matchesConversation(conversationKey)) {
        return false
    }
    if (contentSelection.hasDateRangeFilter) {
        if (timestampEpochMs > 0L) {
            if (!contentSelection.matchesTimestamp(timestampEpochMs)) return false
            if (!contentSelection.hasConversationFilter && conversationKey !in includedConversationKeys) {
                return false
            }
        } else if (conversationKey !in includedConversationKeys) {
            return false
        }
    }
    return true
}

private fun matchesScopedPendingScheduledSms(
    record: PendingScheduledSmsBackupRecord,
    contentSelection: RestoreContentSelection,
): Boolean {
    if (!contentSelection.hasMessageFilter) return true
    val conversationKey = RestoreMetadataKeyNormalizer.pendingScheduledSmsKeyOrNull(record) ?: return false
    val matchesConversation =
        !contentSelection.hasConversationFilter || contentSelection.matchesConversation(conversationKey)
    val matchesDate =
        !contentSelection.hasDateRangeFilter || contentSelection.matchesTimestamp(record.scheduledForEpochMillis)
    return matchesConversation && matchesDate
}

private fun matchesScopedMessageRecord(
    fingerprint: String?,
    protocol: String?,
    acc: StreamingApplyAccumulator,
    contentSelection: RestoreContentSelection,
): Boolean {
    if (!contentSelection.hasMessageFilter) return true
    val fp = fingerprint?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return when {
        protocol.equals(CanonicalMessageIdCodec.PROTOCOL_MMS, ignoreCase = true) ->
            fp in acc.includedMmsFingerprints
        protocol.equals(CanonicalMessageIdCodec.PROTOCOL_SMS, ignoreCase = true) ->
            fp in acc.includedSmsFingerprints
        protocol.isNullOrBlank() ->
            fp in acc.includedSmsFingerprints || fp in acc.includedMmsFingerprints
        else -> false
    }
}

private fun filterMmsForSelection(
    mms: MmsMessageRecord,
    contentSelection: RestoreContentSelection,
): MmsMessageRecord =
    if (contentSelection.includeMmsAttachments) {
        mms
    } else {
        mms.copy(parts = mms.parts.filter { it.blobSha256.isNullOrBlank() })
    }

private fun filterVaultRecordForSelection(
    record: NdjsonArchiveRecord,
    contentSelection: RestoreContentSelection,
): NdjsonArchiveRecord =
    if (record is NdjsonArchiveRecord.VaultTrashMms && !contentSelection.includeMmsAttachments) {
        record.copy(
            record = record.record.copy(parts = record.record.parts.filter { it.blobSha256.isNullOrBlank() }),
        )
    } else {
        record
    }

private fun remapVaultRecordSubscriptions(
    record: NdjsonArchiveRecord,
    remapper: SimSubscriptionRemapper,
): NdjsonArchiveRecord =
    when (record) {
        is NdjsonArchiveRecord.VaultTrashSms ->
            record.copy(record = remapper.remapVaultTrashSmsRecord(record.record))
        is NdjsonArchiveRecord.VaultTrashMms ->
            record.copy(record = remapper.remapVaultTrashMmsRecord(record.record))
        else -> record
    }

private fun accumulateSimpleStreamingRecord(
    record: NdjsonArchiveRecord,
    acc: StreamingApplyAccumulator,
    contentSelection: RestoreContentSelection,
): Boolean =
    when (record) {
        is NdjsonArchiveRecord.Header -> {
            acc.archiveScopeSummary = record.scopeSummary
            if (record.simSubscriptions.isNotEmpty()) {
                acc.configureSimRemapper(record.simSubscriptions)
            }
            accumulateHeaderSettings(record.settings, acc, contentSelection)
            true
        }
        is NdjsonArchiveRecord.Rule -> {
            if (contentSelection.includeRules) accumulateRuleRecord(record, acc)
            true
        }
        is NdjsonArchiveRecord.Reminder -> {
            if (contentSelection.includeReminders) {
                acc.incomingReminders.add(
                    RestorableReminderRecord(
                        record = record.record,
                        sourceMessageId = record.sourceMessageId,
                        sourceMessageFingerprint = record.sourceMessageFingerprint,
                        protocol = record.protocol,
                        userModifiedAtEpochMillis = record.userModifiedAtEpochMillis,
                        createdAtEpochMillis = record.createdAtEpochMillis,
                        updatedAtEpochMillis = record.updatedAtEpochMillis,
                    ),
                )
            }
            true
        }
        is NdjsonArchiveRecord.Finance -> {
            if (contentSelection.includeFinance) {
                val effectiveFinance =
                    record.record.copy(
                        sourceMessageFingerprint =
                            record.sourceMessageFingerprint
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() }
                                ?: record.record.sourceMessageFingerprint,
                        protocol = record.protocol ?: record.record.protocol,
                    )
                acc.incomingFinance.add(effectiveFinance)
            }
            true
        }
        else -> false
    }

private fun SmsRestoreStore.asTransactionRunner(): SuspendRestoreTransactionRunner =
    object : SuspendRestoreTransactionRunner {
        override suspend fun <T> runInTransaction(block: suspend () -> T): T = runInRestoreTransaction(block)
    }

private fun accumulateHeaderSettings(
    settings: Map<String, String>,
    acc: StreamingApplyAccumulator,
    contentSelection: RestoreContentSelection,
) {
    if (!contentSelection.includeProtectedVault) {
        collectBlockedPreRegisteredVaultContacts(settings, acc)
    }
    if (settings.isEmpty() || (!contentSelection.includeSettings && !contentSelection.includeFinance)) return
    val filtered =
        BackupSettingsAllowlist
            .filterAllowed(settings)
            .filterKeys { key ->
                when (key) {
                    in BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS -> contentSelection.includeFinance
                    in BackupSettingsAllowlist.VAULT_METADATA_KEYS ->
                        contentSelection.includeSettings && contentSelection.includeProtectedVault
                    else -> contentSelection.includeSettings
                }
            }
    acc.incomingSettings.putAll(filtered)
}

private fun collectBlockedPreRegisteredVaultContacts(
    settings: Map<String, String>,
    acc: StreamingApplyAccumulator,
) {
    val rawJson = settings[BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY] ?: return
    if (rawJson.isBlank()) return
    try {
        val normalizedAddresses = VaultPreRegisteredContactsStore.decodeNormalizedAddressesStrict(rawJson)
        for (address in normalizedAddresses) {
            val canonical = RestoreMetadataKeyNormalizer.normalizeAddressOrGroupKeyOrNull(address) ?: address
            if (canonical.isNotEmpty()) {
                acc.blockedVaultConversationKeys.add(canonical)
            }
        }
    } catch (_: JSONException) {
        acc.failClosedVaultMetadata = true
    } catch (_: IllegalArgumentException) {
        acc.failClosedVaultMetadata = true
    }
}

private fun bufferSecondaryOrganizationRecord(
    record: NdjsonArchiveRecord,
    acc: StreamingApplyAccumulator,
    contentSelection: RestoreContentSelection = RestoreContentSelection(),
) {
    if (bufferPassbookOrganizationRecord(record, acc, contentSelection)) return
    if (bufferSmsMetadataOrganizationRecord(record, acc, contentSelection)) return
    when (record) {
        is NdjsonArchiveRecord.ThreadCustomization ->
            if (shouldBufferThreadPreferenceMetadata(
                    threadKey = record.record.threadKey,
                    normalizedAddressKey = record.record.normalizedAddressKey,
                    timestampEpochMs = record.record.updatedAtEpochMillis,
                    contentSelection = contentSelection,
                )
            ) {
                acc.threadCustomizationBuffer.add(
                    acc.simRemapper.remapThreadCustomizationRecord(record.record),
                )
            }
        is NdjsonArchiveRecord.TrustedSender ->
            if (contentSelection.includeRules) acc.trustedSenderBuffer.add(record.record)
        is NdjsonArchiveRecord.Trai1909Report ->
            if (contentSelection.includeRules) acc.trai1909ReportBuffer.add(record.record)
        else -> Unit
    }
}

private fun bufferSmsMetadataOrganizationRecord(
    record: NdjsonArchiveRecord,
    acc: StreamingApplyAccumulator,
    contentSelection: RestoreContentSelection,
): Boolean =
    when (record) {
        is NdjsonArchiveRecord.ConversationNotificationPreference -> {
            if (shouldBufferThreadPreferenceMetadata(
                    threadKey = record.record.threadKey,
                    normalizedAddressKey = record.record.normalizedAddressKey,
                    timestampEpochMs = record.record.updatedAtEpochMillis,
                    contentSelection = contentSelection,
                )
            ) {
                acc.conversationNotificationPreferenceBuffer.add(record.record)
            }
            true
        }
        is NdjsonArchiveRecord.ThreadAutoDeleteTimer -> {
            if (shouldBufferThreadPreferenceMetadata(
                    threadKey = record.record.threadKey,
                    normalizedAddressKey = record.record.normalizedAddressKey,
                    timestampEpochMs = record.record.updatedAtEpochMillis,
                    contentSelection = contentSelection,
                )
            ) {
                acc.threadAutoDeleteTimerBuffer.add(record.record)
            }
            true
        }
        is NdjsonArchiveRecord.PendingScheduledSms -> {
            if (contentSelection.includeSms && matchesScopedPendingScheduledSms(record.record, contentSelection)) {
                acc.pendingScheduledSmsBuffer.add(acc.simRemapper.remapPendingScheduledSmsRecord(record.record))
            }
            true
        }
        is NdjsonArchiveRecord.SavedOfferBookmark -> {
            if (shouldBufferMessageMetadata(record.record.sourceMessageFingerprint, contentSelection)) {
                acc.savedOfferBookmarkBuffer.add(record.record)
            }
            true
        }
        is NdjsonArchiveRecord.PinnedMessage -> {
            if (shouldBufferMessageMetadata(record.record.messageFingerprint, contentSelection)) {
                acc.pinnedMessageBuffer.add(record.record)
            }
            true
        }
        else -> false
    }

private fun bufferPassbookOrganizationRecord(
    record: NdjsonArchiveRecord,
    acc: StreamingApplyAccumulator,
    contentSelection: RestoreContentSelection,
): Boolean {
    if (!contentSelection.includeFinance) return record.isPassbookRecord()
    if (bufferPassbookGoalOrIouRecord(record, acc)) return true
    return when (record) {
        is NdjsonArchiveRecord.PassbookTransactionOverride -> acc.passbookTransactionOverrideBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookCategoryOverride -> acc.passbookCategoryOverrideBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookMonthlyBudget -> acc.passbookMonthlyBudgetBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookManualCashExpense -> acc.passbookManualCashExpenseBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookTransactionAnnotation -> acc.passbookTransactionAnnotationBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookHiddenAccount -> acc.passbookHiddenAccountBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookAccountNickname -> acc.passbookAccountNicknameBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookRefundLink -> acc.passbookRefundLinkBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookRecurringCommitment -> acc.passbookRecurringCommitmentBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookSmartReminder -> acc.passbookSmartReminderBuffer.add(record.record)
        else -> false
    }
}

private fun bufferPassbookGoalOrIouRecord(
    record: NdjsonArchiveRecord,
    acc: StreamingApplyAccumulator,
): Boolean =
    when (record) {
        is NdjsonArchiveRecord.PassbookManualRecurringTemplate ->
            acc.passbookManualRecurringTemplateBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookManualRecurringOccurrence ->
            acc.passbookManualRecurringOccurrenceBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookSavingsGoal -> acc.passbookSavingsGoalBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookSavingsGoalContribution ->
            acc.passbookSavingsGoalContributionBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookIouEntry -> acc.passbookIouEntryBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookIouSettlementLink ->
            acc.passbookIouSettlementLinkBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookManualAccount -> acc.passbookManualAccountBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookNetWorthSnapshot -> acc.passbookNetWorthSnapshotBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookCsvImportBatch -> acc.passbookCsvImportBatchBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookCsvImportedTransaction ->
            acc.passbookCsvImportedTransactionBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookReceiptAttachment ->
            acc.passbookReceiptAttachmentBuffer.add(record.record)
        is NdjsonArchiveRecord.CustomSmsParserRule ->
            acc.customSmsParserRuleBuffer.add(record.record)
        else -> bufferPassbookDuplicateRecord(record, acc)
    }

private fun bufferPassbookDuplicateRecord(
    record: NdjsonArchiveRecord,
    acc: StreamingApplyAccumulator,
): Boolean =
    when (record) {
        is NdjsonArchiveRecord.PassbookMergedDuplicateLink ->
            acc.passbookMergedDuplicateLinkBuffer.add(record.record)
        is NdjsonArchiveRecord.PassbookDismissedDuplicatePair ->
            acc.passbookDismissedDuplicatePairBuffer.add(record.record)
        else -> false
    }

private fun NdjsonArchiveRecord.isPassbookRecord(): Boolean = isCorePassbookRecord() || isExtendedPassbookRecord()

private fun NdjsonArchiveRecord.isCorePassbookRecord(): Boolean =
    this is NdjsonArchiveRecord.PassbookTransactionOverride ||
        this is NdjsonArchiveRecord.PassbookCategoryOverride ||
        this is NdjsonArchiveRecord.PassbookMonthlyBudget ||
        this is NdjsonArchiveRecord.PassbookManualCashExpense ||
        this is NdjsonArchiveRecord.PassbookTransactionAnnotation ||
        this is NdjsonArchiveRecord.PassbookHiddenAccount ||
        this is NdjsonArchiveRecord.PassbookAccountNickname ||
        this is NdjsonArchiveRecord.PassbookRefundLink ||
        this is NdjsonArchiveRecord.PassbookMergedDuplicateLink ||
        this is NdjsonArchiveRecord.PassbookDismissedDuplicatePair ||
        this is NdjsonArchiveRecord.PassbookRecurringCommitment

private fun NdjsonArchiveRecord.isExtendedPassbookRecord(): Boolean =
    this is NdjsonArchiveRecord.PassbookManualRecurringTemplate ||
        this is NdjsonArchiveRecord.PassbookManualRecurringOccurrence ||
        this is NdjsonArchiveRecord.PassbookSavingsGoal ||
        this is NdjsonArchiveRecord.PassbookSavingsGoalContribution ||
        this is NdjsonArchiveRecord.PassbookIouEntry ||
        this is NdjsonArchiveRecord.PassbookIouSettlementLink ||
        this is NdjsonArchiveRecord.PassbookManualAccount ||
        this is NdjsonArchiveRecord.PassbookNetWorthSnapshot ||
        this is NdjsonArchiveRecord.PassbookCsvImportBatch ||
        this is NdjsonArchiveRecord.PassbookCsvImportedTransaction ||
        this is NdjsonArchiveRecord.PassbookReceiptAttachment ||
        this is NdjsonArchiveRecord.CustomSmsParserRule ||
        this is NdjsonArchiveRecord.PassbookSmartReminder

private class StreamingPass1Counter(
    private val includeProtectedVaultInPreview: Boolean = false,
) {
    private var schemaVersion: Int = BackupPayload.CURRENT_SCHEMA_VERSION
    private var conflictingCount: Int = 0
    private var totalRulesInArchive: Int = 0
    private var totalRemindersInArchive: Int = 0
    private var totalFinanceInArchive: Int = 0
    private var totalSettingsInArchive: Int = 0
    private val blobTable = LinkedHashMap<String, SidecarBlobReference>()
    private var simSubscriptions: List<SimSubscriptionBackupRecord> = emptyList()
    private val messageTracker = RestorePreviewMessageTracker(includeProtectedVaultInPreview)
    private val blockedVaultConversationKeys = HashSet<String>()
    private var failClosedVaultMetadata: Boolean = false

    private fun recordHeader(record: NdjsonArchiveRecord.Header) {
        schemaVersion = record.schemaVersion
        if (record.simSubscriptions.isNotEmpty()) {
            simSubscriptions = record.simSubscriptions
        }
        val headerCounts =
            NdjsonArchiveRecordClassifier.countHeaderSettings(
                settings = record.settings,
                includeProtectedVault = includeProtectedVaultInPreview,
            )
        totalFinanceInArchive += headerCounts.financeCount
        totalSettingsInArchive += headerCounts.settingsCount
        collectHeaderPreRegisteredVaultContacts(record.settings)
    }

    private fun collectHeaderPreRegisteredVaultContacts(settings: Map<String, String>) {
        val rawJson = settings[BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY] ?: return
        if (rawJson.isBlank()) return
        try {
            val normalizedAddresses = VaultPreRegisteredContactsStore.decodeNormalizedAddressesStrict(rawJson)
            for (address in normalizedAddresses) {
                val canonical = RestoreMetadataKeyNormalizer.normalizeAddressOrGroupKeyOrNull(address) ?: address
                if (canonical.isNotEmpty()) {
                    blockedVaultConversationKeys.add(canonical)
                    messageTracker.recordVaultedThread(canonical)
                }
            }
        } catch (_: JSONException) {
            failClosedVaultMetadata = true
            messageTracker.markVaultMetadataFailClosed()
        } catch (_: IllegalArgumentException) {
            failClosedVaultMetadata = true
            messageTracker.markVaultMetadataFailClosed()
        }
    }

    private fun addBlockedVaultKey(key: String?) {
        if (!key.isNullOrBlank() && key != RestoreConversationKeyNormalizer.UNKNOWN_CONVERSATION_KEY) {
            blockedVaultConversationKeys.add(key)
        }
    }

    suspend fun record(
        record: NdjsonArchiveRecord,
        checkConflicts: Boolean,
        session: SmsRestoreSession,
        classifyPreview: Boolean = checkConflicts,
    ) {
        when (record) {
            is NdjsonArchiveRecord.Header -> recordHeader(record)
            is NdjsonArchiveRecord.Sms -> recordSms(record.record, checkConflicts, classifyPreview, session)
            is NdjsonArchiveRecord.Mms -> recordMms(record.record)
            is NdjsonArchiveRecord.BlobRef -> {
                val sha = record.record.sha256Hex.lowercase()
                blobTable[sha] = record.record.copy(sha256Hex = sha)
            }
            is NdjsonArchiveRecord.VaultTrashSms -> recordVaultTrashSms(record.record)
            is NdjsonArchiveRecord.VaultTrashMms -> recordVaultTrashMms(record.record)
            is NdjsonArchiveRecord.VaultedThread -> {
                val key =
                    RestoreMetadataKeyNormalizer.normalizeAddressOrGroupKeyOrNull(record.record.normalizedAddressKey)
                        ?: RestoreConversationKeyNormalizer.vaultedThreadKey(record.record)
                addBlockedVaultKey(key)
                messageTracker.recordVaultedThread(key)
            }
            else -> recordClassifiedCount(record)
        }
    }

    private fun recordClassifiedCount(record: NdjsonArchiveRecord) {
        when (NdjsonArchiveRecordClassifier.classify(record)) {
            RestoreDatasetBucket.RULES -> totalRulesInArchive++
            RestoreDatasetBucket.REMINDERS -> totalRemindersInArchive++
            RestoreDatasetBucket.FINANCE -> totalFinanceInArchive++
            RestoreDatasetBucket.SETTINGS -> totalSettingsInArchive++
            RestoreDatasetBucket.MESSAGES,
            RestoreDatasetBucket.NON_COUNTED_METADATA,
            -> Unit
        }
    }

    private suspend fun recordSms(
        sms: SmsMessageRecord,
        checkConflicts: Boolean,
        classifyPreview: Boolean,
        session: SmsRestoreSession,
    ) {
        val matchStatus =
            when {
                checkConflicts -> session.classifySmsForPreview(sms)
                classifyPreview -> SmsPreviewMatchStatus.NEW
                else -> null
            }
        messageTracker.recordSms(
            conversationKey = RestoreConversationKeyNormalizer.smsKey(sms.address),
            displayLabel = RestoreConversationKeyNormalizer.smsDisplayLabel(sms.address),
            timestampEpochMs = sms.timestampEpochMs,
            rawSnippet = RestoreSnippetFormatter.smsSnippet(sms),
            matchStatus = matchStatus,
        )
        if (matchStatus == SmsPreviewMatchStatus.SLOT_CONFLICT) {
            conflictingCount++
        }
    }

    private fun recordMms(mms: MmsMessageRecord) {
        messageTracker.recordMms(
            conversationKey = RestoreConversationKeyNormalizer.mmsKey(mms),
            displayLabel = RestoreConversationKeyNormalizer.mmsDisplayLabel(mms),
            timestampEpochMs = mms.timestampEpochMs,
            rawSnippet = RestoreSnippetFormatter.mmsSnippet(mms),
        )
    }

    private fun recordVaultTrashSms(record: VaultTrashSmsRecord) {
        val conversationKey =
            RestoreMetadataKeyNormalizer.normalizeAddressOrGroupKeyOrNull(record.address)
                ?: RestoreConversationKeyNormalizer.vaultTrashSmsKey(record)
        val isProtected =
            messageTracker.recordVaultTrash(
                conversationKey = RestoreConversationKeyNormalizer.vaultTrashSmsKey(record),
                displayLabel = RestoreConversationKeyNormalizer.smsDisplayLabel(record.address, record.displayTitle),
                timestampEpochMs = record.timestampMillis,
                rawSnippet = RestoreSnippetFormatter.vaultTrashSmsSnippet(record),
                storageState = record.storageState,
                originBeforeTrash = record.originBeforeTrash,
            )
        if (isProtected) {
            addBlockedVaultKey(conversationKey)
        }
    }

    private fun recordVaultTrashMms(record: VaultTrashMmsRecord) {
        val conversationKey = RestoreConversationKeyNormalizer.vaultTrashMmsKey(record)
        val isProtected =
            messageTracker.recordVaultTrash(
                conversationKey = conversationKey,
                displayLabel =
                    RestoreConversationKeyNormalizer.mmsDisplayLabel(
                        messageBox = record.pdu.msgBox,
                        addresses = record.addresses.map { it.addrType to it.address },
                        contactName = record.displayTitle,
                        fallbackAddress = record.address,
                    ),
                timestampEpochMs = record.timestampMillis,
                rawSnippet = RestoreSnippetFormatter.vaultTrashMmsSnippet(record),
                storageState = record.storageState,
                originBeforeTrash = record.originBeforeTrash,
            )
        if (isProtected) {
            addBlockedVaultKey(conversationKey)
        }
    }

    fun toScanResult(): StreamingScanResult {
        val snapshot = messageTracker.buildSnapshot()
        return StreamingScanResult(
            schemaVersion = schemaVersion,
            totalSmsInArchive = snapshot.rawSmsCount,
            previewSmsCount = snapshot.smsCount,
            conflictingCount = conflictingCount,
            blobTable = blobTable,
            totalMmsInArchive = snapshot.mmsCount,
            totalAttachmentsInArchive = blobTable.size,
            totalRulesInArchive = totalRulesInArchive,
            totalRemindersInArchive = totalRemindersInArchive,
            totalFinanceInArchive = totalFinanceInArchive,
            totalSettingsInArchive = totalSettingsInArchive,
            totalVaultAndTrashInArchive = snapshot.vaultAndTrashCount,
            protectedVaultCount = snapshot.protectedVaultCount,
            includesProtectedVaultInPreview = snapshot.includesProtectedVault,
            simSubscriptions = simSubscriptions,
            conversations = snapshot.conversations,
            earliestTimestampEpochMs = snapshot.earliestTimestampEpochMs,
            latestTimestampEpochMs = snapshot.latestTimestampEpochMs,
            newMessageCount = snapshot.newMessageCount,
            duplicateMessageCount = snapshot.duplicateMessageCount,
            blockedVaultConversationKeys = blockedVaultConversationKeys.toSet(),
            failClosedVaultMetadata = failClosedVaultMetadata,
        )
    }
}

internal data class StreamingScanResult(
    val schemaVersion: Int,
    val totalSmsInArchive: Int,
    val conflictingCount: Int,
    val blobTable: Map<String, SidecarBlobReference>,
    val previewSmsCount: Int = totalSmsInArchive,
    val totalMmsInArchive: Int = 0,
    val totalAttachmentsInArchive: Int = 0,
    val totalRulesInArchive: Int = 0,
    val totalRemindersInArchive: Int = 0,
    val totalFinanceInArchive: Int = 0,
    val totalSettingsInArchive: Int = 0,
    val totalVaultAndTrashInArchive: Int = 0,
    val protectedVaultCount: Int = 0,
    val includesProtectedVaultInPreview: Boolean = false,
    val simSubscriptions: List<SimSubscriptionBackupRecord> = emptyList(),
    val conversations: List<RestoreConversationSummary> = emptyList(),
    val earliestTimestampEpochMs: Long? = null,
    val latestTimestampEpochMs: Long? = null,
    val newMessageCount: Int = 0,
    val duplicateMessageCount: Int = 0,
    val blockedVaultConversationKeys: Set<String> = emptySet(),
    val failClosedVaultMetadata: Boolean = false,
) {
    fun toPreview(simRemappingReport: RestoreSimRemappingReport = RestoreSimRemappingReport()): RestoreArchivePreview =
        RestoreArchivePreview(
            smsCount = previewSmsCount,
            mmsCount = totalMmsInArchive,
            attachmentCount = totalAttachmentsInArchive,
            rulesCount = totalRulesInArchive,
            remindersCount = totalRemindersInArchive,
            financeCount = totalFinanceInArchive,
            settingsCount = totalSettingsInArchive,
            vaultAndTrashCount = totalVaultAndTrashInArchive,
            protectedVaultCount = protectedVaultCount,
            includesProtectedVault = includesProtectedVaultInPreview,
            conflictingMessageCount = conflictingCount,
            schemaVersion = schemaVersion,
            simSubscriptions = simSubscriptions,
            simRemappingReport = simRemappingReport,
            conversations = conversations,
            earliestTimestampEpochMs = earliestTimestampEpochMs,
            latestTimestampEpochMs = latestTimestampEpochMs,
            newMessageCount = newMessageCount,
            duplicateMessageCount = duplicateMessageCount,
        )
}

private data class AuxMergeCounts(
    val rulesAdded: Int,
    val remindersAdded: Int,
    val financeAdded: Int,
)

private class StreamingApplyAccumulator(
    existingMms: List<MmsMessageRecord>,
    batchSize: Int,
    private val targetSims: List<SimSubscriptionBackupRecord> = emptyList(),
) {
    var simRemapper: SimSubscriptionRemapper = SimSubscriptionRemapper.IDENTITY
        private set
    var sourceSimSubscriptions: List<SimSubscriptionBackupRecord> = emptyList()
        private set
    var archiveScopeSummary: BackupArchiveScopeSummary? = null

    fun configureSimRemapper(sourceSims: List<SimSubscriptionBackupRecord>) {
        sourceSimSubscriptions = sourceSims
        if (sourceSims.isNotEmpty() && targetSims.isNotEmpty()) {
            simRemapper = SimSubscriptionRemapper(sourceSims = sourceSims, targetSims = targetSims)
        }
    }

    val smsBatch = ArrayList<Pair<SmsMessageRecord, String?>>(batchSize)
    var insertedCount = 0
    var duplicatesSkipped = 0
    var conflictsPreserved = 0
    var conflictsOverwritten = 0

    val existingMmsCount = existingMms.size
    val mergedMms = existingMms.toMutableList()
    val existingMmsFingerprints =
        existingMms
            .mapTo(HashSet(existingMms.size * 2)) { MessageDeduplicator.mmsFingerprint(it) }
    var mmsInArchive = 0
    var mmsInserted = 0
    var mmsDuplicatesSkipped = 0

    val restoredAttachmentShas = HashSet<String>()
    var attachmentsRestored = 0
    var missingAttachments = 0
    var vaultItemsRestored = 0
    var trashItemsRestored = 0
    var vaultedThreadsRestored = 0
    var tombstonesRestored = 0
    val warnings = LinkedHashSet<String>()

    val vaultTrashSmsBuffer = ArrayList<VaultTrashSmsRecord>(VAULT_SMS_BATCH_SIZE)
    val vaultTrashMmsBuffer = ArrayList<VaultTrashMmsRecord>(VAULT_MMS_BATCH_SIZE)
    val vaultedThreadBuffer = ArrayList<VaultedThreadRecord>(VAULT_META_BATCH_SIZE)
    val suppressionTombstoneBuffer = ArrayList<SuppressionTombstoneRecord>(VAULT_META_BATCH_SIZE)
    val includedVaultMetaIds = HashSet<Long>()
    val blockedVaultConversationKeys = HashSet<String>()
    val blockedVaultSmsFingerprints = HashSet<String>()
    val blockedVaultMmsFingerprints = HashSet<String>()
    val blockedVaultSmsProviderIds = HashSet<Long>()
    val blockedVaultMmsProviderIds = HashSet<Long>()
    var failClosedVaultMetadata: Boolean = false
    val includedConversationKeys = HashSet<String>()
    val includedSmsFingerprints = HashSet<String>()
    val includedMmsFingerprints = HashSet<String>()
    val pendingMmsBatch = ArrayList<MmsMessageRecord>(MMS_CONCURRENT_RESTORE_BATCH_SIZE)

    fun recordBlockedSms(record: SmsMessageRecord) {
        blockedVaultSmsFingerprints.add(MessageDeduplicator.messageFingerprint(record))
        record.providerMessageId?.takeIf { it > 0L }?.let(blockedVaultSmsProviderIds::add)
    }

    fun recordBlockedMms(record: MmsMessageRecord) {
        blockedVaultMmsFingerprints.add(MessageDeduplicator.mmsFingerprint(record))
        record.providerMessageId?.takeIf { it > 0L }?.let(blockedVaultMmsProviderIds::add)
    }

    fun recordIncludedSms(record: SmsMessageRecord) {
        includedConversationKeys.add(RestoreConversationKeyNormalizer.smsKey(record.address))
        includedSmsFingerprints.add(MessageDeduplicator.messageFingerprint(record))
    }

    fun recordIncludedMms(record: MmsMessageRecord) {
        includedConversationKeys.add(RestoreConversationKeyNormalizer.mmsKey(record))
        includedMmsFingerprints.add(MessageDeduplicator.mmsFingerprint(record))
    }

    val incomingSettings = LinkedHashMap<String, String>()
    val incomingRules = ArrayList<SenderRuleRecord>()
    val incomingScopedRules = ArrayList<ScopedSenderRuleBackupRecord>()
    val incomingReminders = ArrayList<RestorableReminderRecord>()
    val incomingFinance = ArrayList<FinanceTransactionRecord>()

    val blockRuleBuffer = ArrayList<BlockRuleBackupRecord>()
    val keywordSortingRuleBuffer = ArrayList<KeywordSortingRuleBackupRecord>()
    val customFolderBuffer = ArrayList<CustomFolderBackupRecord>()
    val starredMessageBuffer = ArrayList<StarredMessageBackupRecord>()
    val pinnedMessageBuffer = ArrayList<PinnedMessageBackupRecord>()
    val singleMessageOverrideBuffer = ArrayList<SingleMessageOverrideBackupRecord>()
    val threadTriageBuffer = ArrayList<ThreadTriageStateBackupRecord>()
    val conversationNotificationPreferenceBuffer = ArrayList<ConversationNotificationPreferenceBackupRecord>()
    val threadCustomizationBuffer = ArrayList<ThreadCustomizationBackupRecord>()
    val threadAutoDeleteTimerBuffer = ArrayList<ThreadAutoDeleteTimerBackupRecord>()
    val pendingScheduledSmsBuffer = ArrayList<PendingScheduledSmsBackupRecord>()
    val passbookTransactionOverrideBuffer = ArrayList<PassbookTransactionOverrideBackupRecord>()
    val passbookCategoryOverrideBuffer = ArrayList<PassbookCategoryOverrideBackupRecord>()
    val trustedSenderBuffer = ArrayList<TrustedSenderBackupRecord>()
    val trai1909ReportBuffer = ArrayList<Trai1909ReportBackupRecord>()
    val passbookMonthlyBudgetBuffer = ArrayList<PassbookMonthlyBudgetBackupRecord>()
    val savedOfferBookmarkBuffer = ArrayList<SavedOfferBookmarkBackupRecord>()
    val passbookManualCashExpenseBuffer = ArrayList<PassbookManualCashExpenseBackupRecord>()
    val passbookTransactionAnnotationBuffer = ArrayList<PassbookTransactionAnnotationBackupRecord>()
    val passbookHiddenAccountBuffer = ArrayList<PassbookHiddenAccountBackupRecord>()
    val passbookAccountNicknameBuffer = ArrayList<PassbookAccountNicknameBackupRecord>()
    val passbookRefundLinkBuffer = ArrayList<PassbookRefundLinkBackupRecord>()
    val passbookMergedDuplicateLinkBuffer = ArrayList<PassbookMergedDuplicateLinkBackupRecord>()
    val passbookDismissedDuplicatePairBuffer = ArrayList<PassbookDismissedDuplicatePairBackupRecord>()
    val passbookRecurringCommitmentBuffer = ArrayList<PassbookRecurringCommitmentBackupRecord>()
    val passbookManualRecurringTemplateBuffer = ArrayList<PassbookManualRecurringTemplateBackupRecord>()
    val passbookManualRecurringOccurrenceBuffer = ArrayList<PassbookManualRecurringOccurrenceBackupRecord>()
    val passbookSavingsGoalBuffer = ArrayList<PassbookSavingsGoalBackupRecord>()
    val passbookSavingsGoalContributionBuffer = ArrayList<PassbookSavingsGoalContributionBackupRecord>()
    val passbookIouEntryBuffer = ArrayList<PassbookIouEntryBackupRecord>()
    val passbookIouSettlementLinkBuffer = ArrayList<PassbookIouSettlementLinkBackupRecord>()
    val passbookManualAccountBuffer = ArrayList<PassbookManualAccountBackupRecord>()
    val passbookNetWorthSnapshotBuffer = ArrayList<PassbookNetWorthSnapshotBackupRecord>()
    val passbookCsvImportBatchBuffer = ArrayList<PassbookCsvImportBatchBackupRecord>()
    val passbookCsvImportedTransactionBuffer = ArrayList<PassbookCsvImportedTransactionBackupRecord>()
    val passbookReceiptAttachmentBuffer = ArrayList<PassbookReceiptAttachmentBackupRecord>()
    val customSmsParserRuleBuffer = ArrayList<CustomSmsParserRuleBackupRecord>()
    val passbookSmartReminderBuffer = ArrayList<PassbookSmartReminderBackupRecord>()

    var blockRulesRestored = 0
    var keywordSortingRulesRestored = 0
    var customFoldersRestored = 0
    var starredMessagesRestored = 0
    var pinnedMessagesRestored = 0
    var singleMessageOverridesRestored = 0
    var threadTriageStatesRestored = 0
    var conversationNotificationPreferencesRestored = 0
    var threadCustomizationsRestored = 0
    var threadAutoDeleteTimersRestored = 0
    var pendingScheduledSmsRestored = 0
    var passbookTransactionOverridesRestored = 0
    var passbookCategoryOverridesRestored = 0
    var trustedSendersRestored = 0
    var trai1909ReportsRestored = 0
    var passbookMonthlyBudgetsRestored = 0
    var passbookManualCashExpensesRestored = 0
    var passbookTransactionAnnotationsRestored = 0
    var passbookHiddenAccountsRestored = 0
    var passbookAccountNicknamesRestored = 0
    var passbookRefundLinksRestored = 0
    var passbookMergedDuplicateLinksRestored = 0
    var passbookDismissedDuplicatePairsRestored = 0
    var passbookRecurringCommitmentsRestored = 0
    var passbookManualRecurringTemplatesRestored = 0
    var passbookManualRecurringOccurrencesRestored = 0
    var passbookSavingsGoalsRestored = 0
    var passbookSavingsGoalContributionsRestored = 0
    var passbookIouEntriesRestored = 0
    var passbookIouSettlementLinksRestored = 0
    var passbookManualAccountsRestored = 0
    var passbookNetWorthSnapshotsRestored = 0
    var passbookCsvImportBatchesRestored = 0
    var passbookCsvImportedTransactionsRestored = 0
    var passbookReceiptAttachmentsRestored = 0
    var customSmsParserRulesRestored = 0
    var passbookSmartRemindersRestored = 0
    var savedOfferBookmarksRestored = 0

    fun applyVaultTrashBatchResult(result: VaultTrashBatchRestoreResult) {
        vaultItemsRestored += result.vaultItemsRestored
        trashItemsRestored += result.trashItemsRestored
        attachmentsRestored += result.attachmentsRestored
        missingAttachments += result.missingAttachments
        warnings.addAll(result.warnings)
    }
}

private const val VAULT_SMS_BATCH_SIZE = 200
private const val VAULT_MMS_BATCH_SIZE = 50
private const val VAULT_META_BATCH_SIZE = 200
private const val ORG_FLUSH_CHUNK_SIZE = 200
private const val PASSBOOK_RECEIPT_FLUSH_CHUNK_SIZE = 4

private fun createStreamingCredential(credential: CoreBackupUnlockCredential): StreamingUnlockCredential =
    when (credential) {
        is CoreBackupUnlockCredential.Passphrase ->
            StreamingUnlockCredential.Passphrase(credential.value.copyOf())
        is CoreBackupUnlockCredential.RecoveryKey ->
            StreamingUnlockCredential.PrintableRecoveryKey(credential.formattedKey)
    }

private suspend fun flushStreamingSmsBatch(
    acc: StreamingApplyAccumulator,
    session: SmsRestoreSession,
    conflictPolicy: ConflictResolutionPolicy,
) {
    if (acc.smsBatch.isEmpty()) return
    val stats = session.mergeSmsBatchWithCustomFolders(acc.smsBatch, conflictPolicy)
    acc.insertedCount += stats.inserted
    acc.duplicatesSkipped += stats.duplicatesSkipped
    acc.conflictsPreserved += stats.conflictsPreserved
    acc.conflictsOverwritten += stats.conflictsOverwritten
    acc.smsBatch.clear()
}

private fun accumulateRuleRecord(
    record: NdjsonArchiveRecord.Rule,
    acc: StreamingApplyAccumulator,
) {
    val hasScopedMetadata =
        record.ruleId != null ||
            record.scope != null ||
            record.scopedCompositeKey != null ||
            record.customFolderName != null ||
            record.displaySender != null ||
            record.normalizedTemplateHash != null ||
            record.intentLabelsCsv != null ||
            record.createdAtEpochMs != null
    if (hasScopedMetadata) {
        val sender = record.record.senderPattern
        val resolvedScope = record.scope?.takeIf { it.isNotBlank() } ?: "ALL_NON_OTP"
        acc.incomingScopedRules.add(
            ScopedSenderRuleBackupRecord(
                ruleId = record.ruleId?.takeIf { it.isNotBlank() } ?: "restored_$sender",
                normalizedSender = sender,
                displaySender = record.displaySender?.takeIf { it.isNotBlank() } ?: sender,
                targetCategory = record.record.targetCategory,
                scope = resolvedScope,
                customFolderName = record.customFolderName,
                normalizedTemplateHash = record.normalizedTemplateHash,
                scopedCompositeKey = record.scopedCompositeKey?.takeIf { it.isNotBlank() } ?: "$resolvedScope:$sender",
                intentLabelsCsv = record.intentLabelsCsv.orEmpty(),
                createdAtEpochMs = record.createdAtEpochMs ?: record.record.updatedAtEpochMs,
                updatedAtEpochMs = record.record.updatedAtEpochMs,
            ),
        )
    } else {
        acc.incomingRules.add(record.record)
    }
}

private suspend fun flushAppSettings(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    contentSelection: RestoreContentSelection,
    vaultGate: LockedVaultMetadataGate? = null,
): Int {
    if (vaultGate?.failClosed == true) return 0
    if ((!contentSelection.includeSettings && !contentSelection.includeFinance) || acc.incomingSettings.isEmpty()) {
        return 0
    }
    val remappedSettings =
        BackupSettingsAllowlist
            .filterAllowed(
                acc.simRemapper.remapSettings(acc.incomingSettings),
            ).let { allowed ->
                if (contentSelection.includeProtectedVault) {
                    allowed
                } else {
                    allowed.filterKeys { it !in BackupSettingsAllowlist.VAULT_METADATA_KEYS }
                }
            }.let { allowed ->
                if (vaultGate == null) {
                    allowed
                } else {
                    filterSettingsForLockedVault(allowed, vaultGate)
                }
            }
    return if (remappedSettings.isNotEmpty()) {
        store.restoreAppSettings(
            settings = remappedSettings,
            isAddressVaulted = vaultGate?.let { gate -> gate::isAddressVaulted },
        )
    } else {
        0
    }
}

private fun filterSettingsForLockedVault(
    settings: Map<String, String>,
    vaultGate: LockedVaultMetadataGate,
): Map<String, String> {
    val resolved = LinkedHashMap<String, String>(settings.size)
    for ((key, value) in settings) {
        val filteredValue =
            BackupVaultIsolationPolicy.resolveMetadataEntryForVault(
                key = key,
                value = value,
                existingValue = null,
                failClosed = vaultGate.failClosed,
                isVaultedAddress = vaultGate::isAddressVaulted,
            )
        if (filteredValue != null) {
            resolved[key] = filteredValue
        }
    }
    return resolved
}

@Suppress("LongParameterList")
private suspend fun flushOrganizationRecords(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    session: SmsRestoreSession,
    contentSelection: RestoreContentSelection = RestoreContentSelection(),
    conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
    blobTable: Map<String, SidecarBlobReference> = emptyMap(),
    blobSource: SidecarBlobSource? = null,
    vaultGate: LockedVaultMetadataGate? = null,
): RestoredOrganizationCounts {
    flushImmediateOrganizationBuffers(store, acc, vaultGate)
    flushRelinkedOrganizationBuffers(store, acc, session, contentSelection, blobTable, blobSource, vaultGate)
    val settingsRestored = flushAppSettings(store, acc, contentSelection, vaultGate)
    flushPassbookOverrideBuffers(
        store = store,
        acc = acc,
        session = session,
        contentSelection = contentSelection,
        overwriteExisting = conflictPolicy == ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
        vaultGate = vaultGate,
    )
    return RestoredOrganizationCounts(
        blockRulesRestored = acc.blockRulesRestored,
        keywordSortingRulesRestored = acc.keywordSortingRulesRestored,
        customFoldersRestored = acc.customFoldersRestored,
        starredMessagesRestored = acc.starredMessagesRestored,
        pinnedMessagesRestored = acc.pinnedMessagesRestored,
        singleMessageOverridesRestored = acc.singleMessageOverridesRestored,
        threadTriageStatesRestored = acc.threadTriageStatesRestored,
        conversationNotificationPreferencesRestored = acc.conversationNotificationPreferencesRestored,
        pendingScheduledSmsRestored = acc.pendingScheduledSmsRestored,
        settingsRestored = settingsRestored,
        passbookTransactionOverridesRestored = acc.passbookTransactionOverridesRestored,
        passbookCategoryOverridesRestored = acc.passbookCategoryOverridesRestored,
        trustedSendersRestored = acc.trustedSendersRestored,
        trai1909ReportsRestored = acc.trai1909ReportsRestored,
        passbookMonthlyBudgetsRestored = acc.passbookMonthlyBudgetsRestored,
        passbookManualCashExpensesRestored = acc.passbookManualCashExpensesRestored,
        passbookTransactionAnnotationsRestored = acc.passbookTransactionAnnotationsRestored,
        passbookHiddenAccountsRestored = acc.passbookHiddenAccountsRestored,
        passbookAccountNicknamesRestored = acc.passbookAccountNicknamesRestored,
        savedOfferBookmarksRestored = acc.savedOfferBookmarksRestored,
        threadCustomizationsRestored = acc.threadCustomizationsRestored,
        passbookRefundLinksRestored = acc.passbookRefundLinksRestored,
        passbookMergedDuplicateLinksRestored = acc.passbookMergedDuplicateLinksRestored,
        passbookDismissedDuplicatePairsRestored = acc.passbookDismissedDuplicatePairsRestored,
        passbookRecurringCommitmentsRestored = acc.passbookRecurringCommitmentsRestored,
        passbookManualRecurringTemplatesRestored = acc.passbookManualRecurringTemplatesRestored,
        passbookManualRecurringOccurrencesRestored = acc.passbookManualRecurringOccurrencesRestored,
        passbookSavingsGoalsRestored = acc.passbookSavingsGoalsRestored,
        passbookSavingsGoalContributionsRestored = acc.passbookSavingsGoalContributionsRestored,
        passbookIouEntriesRestored = acc.passbookIouEntriesRestored,
        passbookIouSettlementLinksRestored = acc.passbookIouSettlementLinksRestored,
        passbookManualAccountsRestored = acc.passbookManualAccountsRestored,
        passbookNetWorthSnapshotsRestored = acc.passbookNetWorthSnapshotsRestored,
        passbookCsvImportBatchesRestored = acc.passbookCsvImportBatchesRestored,
        passbookCsvImportedTransactionsRestored = acc.passbookCsvImportedTransactionsRestored,
        passbookReceiptAttachmentsRestored = acc.passbookReceiptAttachmentsRestored,
        customSmsParserRulesRestored = acc.customSmsParserRulesRestored,
        passbookSmartRemindersRestored = acc.passbookSmartRemindersRestored,
    )
}

private suspend fun flushImmediateOrganizationBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    vaultGate: LockedVaultMetadataGate? = null,
) {
    if (acc.blockRuleBuffer.isNotEmpty()) {
        if (vaultGate?.failClosed == true) {
            acc.blockRuleBuffer.clear()
        } else {
            if (vaultGate != null) {
                acc.blockRuleBuffer.retainAll { record ->
                    SettingsAndRulesTransferVaultPolicy.isNonContactBlockRuleType(record.ruleType) ||
                        !BackupVaultIsolationPolicy.isBlockRuleVaulted(
                            pattern = record.pattern,
                            normalizedPattern = record.normalizedPattern,
                            isVaultedAddress = vaultGate::isAddressVaulted,
                        )
                }
            }
            val isAddressVaulted = vaultGate?.let { it::isAddressVaulted }
            acc.blockRulesRestored +=
                flushChunkedOrgBuffer(acc.blockRuleBuffer) { chunk ->
                    store.restoreBlockRulesBatch(
                        rules = chunk,
                        isAddressVaulted = isAddressVaulted,
                    )
                }
        }
    }
    if (acc.keywordSortingRuleBuffer.isNotEmpty()) {
        acc.keywordSortingRulesRestored += store.restoreKeywordSortingRulesBatch(acc.keywordSortingRuleBuffer)
        acc.keywordSortingRuleBuffer.clear()
    }
    if (acc.customFolderBuffer.isNotEmpty()) {
        acc.customFoldersRestored += store.restoreCustomFoldersBatch(acc.customFolderBuffer)
        acc.customFolderBuffer.clear()
    }
}

@Suppress("LongParameterList")
private suspend fun flushRelinkedOrganizationBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    session: SmsRestoreSession,
    contentSelection: RestoreContentSelection = RestoreContentSelection(),
    blobTable: Map<String, SidecarBlobReference> = emptyMap(),
    blobSource: SidecarBlobSource? = null,
    preResolvedVaultGate: LockedVaultMetadataGate? = null,
) {
    val vaultGate = preResolvedVaultGate ?: resolveLockedVaultMetadataGate(store, acc, contentSelection)
    val threadConversationAllowed = buildThreadConversationPredicate(acc, contentSelection, vaultGate)
    val scheduledConversationAllowed = buildScheduledConversationPredicate(contentSelection, vaultGate)
    val scopedThreadResolver =
        scopedThreadIdResolver(session, threadConversationAllowed, vaultGate?.blockedThreadIds.orEmpty())
    val scopedScheduledThreadResolver =
        scopedThreadIdResolver(session, scheduledConversationAllowed, vaultGate?.blockedThreadIds.orEmpty())

    if (contentSelection.hasMessageFilter) {
        retainScopedOrganizationBuffers(acc, contentSelection)
    }
    if (vaultGate != null) {
        retainNonVaultedOrganizationBuffers(acc, session, vaultGate)
    }

    flushThreadStateOrganizationBuffers(store, acc, scopedThreadResolver, threadConversationAllowed)
    flushPendingScheduledSmsBuffer(
        store = store,
        acc = acc,
        resolveThreadId = scopedScheduledThreadResolver,
        isConversationAllowed = scheduledConversationAllowed,
        blobTable = blobTable,
        blobSource = blobSource,
    )
    flushMessageMetadataOrganizationBuffers(store, acc, session, scopedThreadResolver)
}

private class LockedVaultMetadataGate(
    val blockedConversationKeys: Set<String>,
    val blockedThreadIds: Set<Long>,
    val failClosed: Boolean,
) {
    fun isConversationAllowed(conversationKey: String): Boolean =
        !failClosed && !RestoreMetadataKeyNormalizer.isBlockedByVaultKeys(conversationKey, blockedConversationKeys)

    fun isAddressVaulted(address: String): Boolean {
        if (failClosed) return true
        val normalized = RestoreMetadataKeyNormalizer.normalizeAddressOrGroupKeyOrNull(address) ?: return false
        return !isConversationAllowed(normalized)
    }

    fun isSmsRecordAllowed(
        record: SmsMessageRecord,
        session: SmsRestoreSession,
    ): Boolean {
        if (failClosed) return false
        val conversationKey =
            RestoreMetadataKeyNormalizer.normalizeAddressOrGroupKeyOrNull(record.address)
                ?: RestoreConversationKeyNormalizer.smsKey(record.address)
        if (!isConversationAllowed(conversationKey)) return false
        if (blockedThreadIds.isEmpty()) return true
        val targetThreadId = session.resolveThreadIdByNormalizedAddress(conversationKey)
        return targetThreadId == null || targetThreadId !in blockedThreadIds
    }

    fun isMmsRecordAllowed(
        record: MmsMessageRecord,
        session: SmsRestoreSession,
    ): Boolean {
        if (failClosed) return false
        val conversationKey = RestoreConversationKeyNormalizer.mmsKey(record)
        if (!isConversationAllowed(conversationKey)) return false
        if (blockedThreadIds.isEmpty()) return true
        val targetThreadId = session.resolveThreadIdByNormalizedAddress(conversationKey)
        return targetThreadId == null || targetThreadId !in blockedThreadIds
    }

    fun isThreadRecordAllowed(
        threadKey: String,
        normalizedAddressKey: String?,
        session: SmsRestoreSession,
    ): Boolean {
        if (failClosed) return false
        val conversationKey =
            RestoreMetadataKeyNormalizer.threadRecordKeyOrNull(threadKey, normalizedAddressKey)
                ?: return false
        if (!isConversationAllowed(conversationKey)) return false
        val targetThreadId = session.resolveThreadIdByNormalizedAddress(conversationKey)
        return targetThreadId == null || targetThreadId !in blockedThreadIds
    }

    fun isScheduledRecordAllowed(
        record: PendingScheduledSmsBackupRecord,
        session: SmsRestoreSession,
    ): Boolean {
        if (failClosed) return false
        val conversationKey = RestoreMetadataKeyNormalizer.pendingScheduledSmsKeyOrNull(record) ?: return false
        if (!isConversationAllowed(conversationKey)) return false
        val resolvedThreadId = session.resolveThreadIdByNormalizedAddress(conversationKey)?.takeIf { it > 0L }
        val effectiveThreadId = resolvedThreadId ?: record.conversationId.takeIf { it > 0L }
        return effectiveThreadId == null || effectiveThreadId !in blockedThreadIds
    }

    fun isPinnedRecordAllowed(record: PinnedMessageBackupRecord): Boolean {
        if (failClosed) return false
        val conversationKey = RestoreMetadataKeyNormalizer.normalizeAddressOrGroupKeyOrNull(record.normalizedAddressKey)
        return conversationKey == null || isConversationAllowed(conversationKey)
    }

    fun isMessageMetadataAllowed(
        fingerprint: String?,
        protocol: String?,
        canonicalMessageId: String?,
        acc: StreamingApplyAccumulator,
    ): Boolean {
        if (failClosed) return false
        val parsedId = canonicalMessageId?.let(CanonicalMessageIdCodec::parse)
        val effectiveProtocol = protocol ?: parsedId?.protocol
        return !isLinkedMessageBlockedByVault(acc, fingerprint, effectiveProtocol, parsedId?.providerId)
    }
}

private suspend fun resolveLockedVaultMetadataGate(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    contentSelection: RestoreContentSelection,
): LockedVaultMetadataGate? {
    if (contentSelection.includeProtectedVault) return null
    val onDeviceScope = store.currentOnDeviceVaultScope()
    val failClosed = acc.failClosedVaultMetadata || onDeviceScope == null
    val blockedKeys =
        if (onDeviceScope == null || onDeviceScope.conversationKeys.isEmpty()) {
            acc.blockedVaultConversationKeys
        } else {
            acc.blockedVaultConversationKeys + onDeviceScope.conversationKeys
        }
    return LockedVaultMetadataGate(
        blockedConversationKeys = blockedKeys,
        blockedThreadIds = onDeviceScope?.threadIds.orEmpty(),
        failClosed = failClosed,
    )
}

private suspend fun resolveLegacyLockedVaultMetadataGate(
    store: SmsRestoreStore,
    contentSelection: RestoreContentSelection,
): LockedVaultMetadataGate? {
    if (contentSelection.includeProtectedVault) return null
    val onDeviceScope = store.currentOnDeviceVaultScope()
    return LockedVaultMetadataGate(
        blockedConversationKeys = onDeviceScope?.conversationKeys.orEmpty(),
        blockedThreadIds = onDeviceScope?.threadIds.orEmpty(),
        failClosed = onDeviceScope == null,
    )
}

private fun buildThreadConversationPredicate(
    acc: StreamingApplyAccumulator,
    contentSelection: RestoreContentSelection,
    vaultGate: LockedVaultMetadataGate?,
): ((String) -> Boolean)? {
    if (!contentSelection.hasMessageFilter && vaultGate == null) return null
    return { conversationKey ->
        val allowedByVault = vaultGate == null || vaultGate.isConversationAllowed(conversationKey)
        val allowedByFilter =
            !contentSelection.hasMessageFilter ||
                (
                    contentSelection.matchesConversation(conversationKey) &&
                        (
                            !contentSelection.hasDateRangeFilter ||
                                contentSelection.hasConversationFilter ||
                                conversationKey in acc.includedConversationKeys
                        )
                )
        allowedByVault && allowedByFilter
    }
}

private fun buildScheduledConversationPredicate(
    contentSelection: RestoreContentSelection,
    vaultGate: LockedVaultMetadataGate?,
): ((String) -> Boolean)? {
    if (!contentSelection.hasMessageFilter && vaultGate == null) return null
    return { conversationKey ->
        val allowedByVault = vaultGate == null || vaultGate.isConversationAllowed(conversationKey)
        val allowedByFilter = !contentSelection.hasMessageFilter || contentSelection.matchesConversation(conversationKey)
        allowedByVault && allowedByFilter
    }
}

private fun retainNonVaultedOrganizationBuffers(
    acc: StreamingApplyAccumulator,
    session: SmsRestoreSession,
    vaultGate: LockedVaultMetadataGate,
) {
    acc.threadTriageBuffer.retainAll { record ->
        vaultGate.isThreadRecordAllowed(record.threadKey, record.normalizedAddressKey, session)
    }
    acc.conversationNotificationPreferenceBuffer.retainAll { record ->
        vaultGate.isThreadRecordAllowed(record.threadKey, record.normalizedAddressKey, session)
    }
    acc.threadCustomizationBuffer.retainAll { record ->
        vaultGate.isThreadRecordAllowed(record.threadKey, record.normalizedAddressKey, session)
    }
    acc.threadAutoDeleteTimerBuffer.retainAll { record ->
        vaultGate.isThreadRecordAllowed(record.threadKey, record.normalizedAddressKey, session)
    }
    acc.pendingScheduledSmsBuffer.retainAll { record ->
        vaultGate.isScheduledRecordAllowed(record, session)
    }
    acc.pinnedMessageBuffer.retainAll { record ->
        vaultGate.isPinnedRecordAllowed(record) &&
            vaultGate.isMessageMetadataAllowed(record.messageFingerprint, record.protocol, record.messageId, acc)
    }
    acc.starredMessageBuffer.retainAll { record ->
        vaultGate.isMessageMetadataAllowed(record.messageFingerprint, record.protocol, record.messageId, acc)
    }
    acc.singleMessageOverrideBuffer.retainAll { record ->
        vaultGate.isMessageMetadataAllowed(record.messageFingerprint, record.protocol, record.messageId, acc)
    }
    acc.savedOfferBookmarkBuffer.retainAll { record ->
        val senderAllowed =
            RestoreMetadataKeyNormalizer
                .normalizeAddressOrGroupKeyOrNull(record.senderAddress)
                ?.let(vaultGate::isConversationAllowed)
                ?: !vaultGate.failClosed
        senderAllowed &&
            vaultGate.isMessageMetadataAllowed(record.sourceMessageFingerprint, record.protocol, record.sourceSmsId, acc)
    }
}

private fun isLinkedMessageBlockedByVault(
    acc: StreamingApplyAccumulator,
    fingerprint: String?,
    protocol: String?,
    sourceProviderId: Long?,
): Boolean {
    val fp = fingerprint?.trim()?.takeIf { it.isNotEmpty() }
    val blockedByFingerprint =
        when {
            fp == null -> false
            protocol.equals(CanonicalMessageIdCodec.PROTOCOL_MMS, ignoreCase = true) ->
                fp in acc.blockedVaultMmsFingerprints
            protocol.equals(CanonicalMessageIdCodec.PROTOCOL_SMS, ignoreCase = true) ->
                fp in acc.blockedVaultSmsFingerprints
            else ->
                fp in acc.blockedVaultSmsFingerprints || fp in acc.blockedVaultMmsFingerprints
        }
    if (blockedByFingerprint) return true
    val providerId = sourceProviderId?.takeIf { it > 0L } ?: return false
    return when {
        protocol.equals(CanonicalMessageIdCodec.PROTOCOL_MMS, ignoreCase = true) ->
            providerId in acc.blockedVaultMmsProviderIds
        protocol.equals(CanonicalMessageIdCodec.PROTOCOL_SMS, ignoreCase = true) ->
            providerId in acc.blockedVaultSmsProviderIds
        else ->
            providerId in acc.blockedVaultSmsProviderIds || providerId in acc.blockedVaultMmsProviderIds
    }
}

private fun retainScopedOrganizationBuffers(
    acc: StreamingApplyAccumulator,
    contentSelection: RestoreContentSelection,
) {
    acc.threadTriageBuffer.retainAll { record ->
        matchesThreadMetadataAtFlushTime(
            threadKey = record.threadKey,
            normalizedAddressKey = record.normalizedAddressKey,
            timestampEpochMs = record.updatedAtMillis,
            contentSelection = contentSelection,
            includedConversationKeys = acc.includedConversationKeys,
        )
    }
    acc.conversationNotificationPreferenceBuffer.retainAll { record ->
        matchesThreadMetadataAtFlushTime(
            threadKey = record.threadKey,
            normalizedAddressKey = record.normalizedAddressKey,
            timestampEpochMs = record.updatedAtEpochMillis,
            contentSelection = contentSelection,
            includedConversationKeys = acc.includedConversationKeys,
        )
    }
    acc.threadCustomizationBuffer.retainAll { record ->
        matchesThreadMetadataAtFlushTime(
            threadKey = record.threadKey,
            normalizedAddressKey = record.normalizedAddressKey,
            timestampEpochMs = record.updatedAtEpochMillis,
            contentSelection = contentSelection,
            includedConversationKeys = acc.includedConversationKeys,
        )
    }
    acc.threadAutoDeleteTimerBuffer.retainAll { record ->
        matchesThreadMetadataAtFlushTime(
            threadKey = record.threadKey,
            normalizedAddressKey = record.normalizedAddressKey,
            timestampEpochMs = record.updatedAtEpochMillis,
            contentSelection = contentSelection,
            includedConversationKeys = acc.includedConversationKeys,
        )
    }
    acc.pendingScheduledSmsBuffer.retainAll { record ->
        matchesScopedPendingScheduledSms(record, contentSelection)
    }
    acc.starredMessageBuffer.retainAll { record ->
        matchesScopedMessageRecord(record.messageFingerprint, record.protocol, acc, contentSelection)
    }
    acc.pinnedMessageBuffer.retainAll { record ->
        matchesScopedMessageRecord(record.messageFingerprint, record.protocol, acc, contentSelection)
    }
    acc.singleMessageOverrideBuffer.retainAll { record ->
        matchesScopedMessageRecord(record.messageFingerprint, record.protocol, acc, contentSelection)
    }
}

private suspend fun flushThreadStateOrganizationBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    scopedThreadResolver: (String) -> Long?,
    threadConversationAllowed: ((String) -> Boolean)?,
) {
    acc.threadTriageStatesRestored +=
        flushChunkedOrgBuffer(acc.threadTriageBuffer) { chunk ->
            if (threadConversationAllowed != null) {
                store.restoreThreadTriageStatesBatch(chunk, scopedThreadResolver, threadConversationAllowed)
            } else {
                store.restoreThreadTriageStatesBatch(chunk, scopedThreadResolver)
            }
        }
    acc.conversationNotificationPreferencesRestored +=
        flushChunkedOrgBuffer(acc.conversationNotificationPreferenceBuffer) { chunk ->
            if (threadConversationAllowed != null) {
                store.restoreConversationNotificationPreferencesBatch(chunk, scopedThreadResolver, threadConversationAllowed)
            } else {
                store.restoreConversationNotificationPreferencesBatch(chunk, scopedThreadResolver)
            }
        }
    acc.threadCustomizationsRestored +=
        flushChunkedOrgBuffer(acc.threadCustomizationBuffer) { chunk ->
            if (threadConversationAllowed != null) {
                store.restoreThreadCustomizationsBatch(chunk, scopedThreadResolver, threadConversationAllowed)
            } else {
                store.restoreThreadCustomizationsBatch(chunk, scopedThreadResolver)
            }
        }
    acc.threadAutoDeleteTimersRestored +=
        flushChunkedOrgBuffer(acc.threadAutoDeleteTimerBuffer) { chunk ->
            if (threadConversationAllowed != null) {
                store.restoreThreadAutoDeleteTimersBatch(chunk, scopedThreadResolver, threadConversationAllowed)
            } else {
                store.restoreThreadAutoDeleteTimersBatch(chunk, scopedThreadResolver)
            }
        }
}

@Suppress("LongParameterList")
private suspend fun flushPendingScheduledSmsBuffer(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    resolveThreadId: (String) -> Long?,
    isConversationAllowed: ((String) -> Boolean)?,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
) {
    if (acc.pendingScheduledSmsBuffer.isEmpty()) return
    for (chunk in acc.pendingScheduledSmsBuffer.chunked(ORG_FLUSH_CHUNK_SIZE)) {
        val result =
            if (isConversationAllowed != null) {
                store.restorePendingScheduledSmsBatch(
                    records = chunk,
                    resolveThreadIdByNormalizedAddress = resolveThreadId,
                    blobTable = blobTable,
                    blobSource = blobSource,
                    isConversationAllowed = isConversationAllowed,
                )
            } else {
                store.restorePendingScheduledSmsBatch(
                    records = chunk,
                    resolveThreadIdByNormalizedAddress = resolveThreadId,
                    blobTable = blobTable,
                    blobSource = blobSource,
                )
            }
        acc.pendingScheduledSmsRestored += result.restoredCount
        acc.attachmentsRestored += result.attachmentsRestored
        acc.missingAttachments += result.missingAttachments
        acc.warnings.addAll(result.warnings)
    }
    acc.pendingScheduledSmsBuffer.clear()
}

private suspend fun flushMessageMetadataOrganizationBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    session: SmsRestoreSession,
    scopedThreadResolver: (String) -> Long?,
) {
    acc.starredMessagesRestored +=
        flushChunkedOrgBuffer(acc.starredMessageBuffer) { chunk ->
            store.restoreStarredMessagesBatch(chunk, session::resolveSmsProviderIdByFingerprint)
        }
    acc.pinnedMessagesRestored +=
        flushChunkedOrgBuffer(acc.pinnedMessageBuffer) { chunk ->
            store.restorePinnedMessagesBatch(
                items = chunk,
                resolveSmsProviderId = session::resolveSmsProviderIdByFingerprint,
                resolveThreadIdByNormalizedAddress = scopedThreadResolver,
            )
        }
    acc.singleMessageOverridesRestored +=
        flushChunkedOrgBuffer(acc.singleMessageOverrideBuffer) { chunk ->
            store.restoreSingleMessageOverridesBatch(chunk, session::resolveSmsProviderIdByFingerprint)
        }
}

private fun scopedThreadIdResolver(
    session: SmsRestoreSession,
    isConversationAllowed: ((String) -> Boolean)?,
    blockedThreadIds: Set<Long> = emptySet(),
): (String) -> Long? {
    if (isConversationAllowed == null && blockedThreadIds.isEmpty()) {
        return session::resolveThreadIdByNormalizedAddress
    }
    return { rawAddress ->
        val conversationKey = RestoreMetadataKeyNormalizer.normalizeAddressOrGroupKeyOrNull(rawAddress)
        if (conversationKey != null && (isConversationAllowed == null || isConversationAllowed(conversationKey))) {
            session.resolveThreadIdByNormalizedAddress(rawAddress)?.takeUnless { it in blockedThreadIds }
        } else {
            null
        }
    }
}

private suspend inline fun <T> flushChunkedOrgBuffer(
    buffer: MutableList<T>,
    flushChunk: suspend (List<T>) -> Int,
): Int {
    if (buffer.isEmpty()) return 0
    var restored = 0
    for (chunk in buffer.chunked(ORG_FLUSH_CHUNK_SIZE)) {
        restored += flushChunk(chunk)
    }
    buffer.clear()
    return restored
}

private suspend fun flushRuleLedgerBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    vaultGate: LockedVaultMetadataGate? = null,
) {
    if (vaultGate?.failClosed == true) {
        acc.trustedSenderBuffer.clear()
        acc.trai1909ReportBuffer.clear()
        return
    }
    if (vaultGate != null) {
        acc.trustedSenderBuffer.retainAll { record ->
            !BackupVaultIsolationPolicy.isTrustedSenderVaulted(
                normalizedAddress = record.normalizedAddress,
                displayAddress = record.displayAddress,
                isVaultedAddress = vaultGate::isAddressVaulted,
            )
        }
        acc.trai1909ReportBuffer.retainAll { record ->
            !BackupVaultIsolationPolicy.isTrai1909ReportVaulted(
                senderAddress = record.senderAddress,
                normalizedSender = record.normalizedSender,
                isVaultedAddress = vaultGate::isAddressVaulted,
            )
        }
    }
    val isAddressVaulted = vaultGate?.let { it::isAddressVaulted }
    acc.trustedSendersRestored +=
        flushChunkedOrgBuffer(acc.trustedSenderBuffer) { chunk ->
            store.restoreTrustedSendersBatch(
                senders = chunk,
                isAddressVaulted = isAddressVaulted,
            )
        }
    acc.trai1909ReportsRestored +=
        flushChunkedOrgBuffer(acc.trai1909ReportBuffer) { chunk ->
            store.restoreTrai1909ReportsBatch(
                reports = chunk,
                isAddressVaulted = isAddressVaulted,
            )
        }
}

@Suppress("LongParameterList")
private suspend fun flushPassbookOverrideBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    session: SmsRestoreSession,
    contentSelection: RestoreContentSelection = RestoreContentSelection(),
    overwriteExisting: Boolean = false,
    vaultGate: LockedVaultMetadataGate? = null,
) {
    acc.passbookTransactionOverridesRestored +=
        flushChunkedOrgBuffer(acc.passbookTransactionOverrideBuffer) { chunk ->
            store.restorePassbookTransactionOverridesBatch(chunk, session::resolveSmsProviderIdByFingerprint)
        }
    acc.passbookCategoryOverridesRestored +=
        flushChunkedOrgBuffer(acc.passbookCategoryOverrideBuffer) { chunk ->
            store.restorePassbookCategoryOverridesBatch(chunk, session::resolveSmsProviderIdByFingerprint)
        }
    flushRuleLedgerBuffers(store, acc, vaultGate)
    acc.passbookMonthlyBudgetsRestored +=
        flushChunkedOrgBuffer(acc.passbookMonthlyBudgetBuffer) { chunk ->
            store.restorePassbookMonthlyBudgetsBatch(chunk)
        }
    acc.passbookManualCashExpensesRestored +=
        flushChunkedOrgBuffer(acc.passbookManualCashExpenseBuffer) { chunk ->
            store.restorePassbookManualCashExpensesBatch(chunk)
        }
    acc.passbookTransactionAnnotationsRestored +=
        flushChunkedOrgBuffer(acc.passbookTransactionAnnotationBuffer) { chunk ->
            store.restorePassbookTransactionAnnotationsBatch(chunk, session::resolveSmsProviderIdByFingerprint)
        }
    acc.passbookHiddenAccountsRestored +=
        flushChunkedOrgBuffer(acc.passbookHiddenAccountBuffer) { chunk ->
            store.restorePassbookHiddenAccountsBatch(chunk)
        }
    acc.passbookAccountNicknamesRestored +=
        flushChunkedOrgBuffer(acc.passbookAccountNicknameBuffer) { chunk ->
            store.restorePassbookAccountNicknamesBatch(chunk, overwriteExisting = overwriteExisting)
        }
    flushPassbookLinkAndDuplicateBuffers(store, acc, session)
    acc.passbookRecurringCommitmentsRestored +=
        flushChunkedOrgBuffer(acc.passbookRecurringCommitmentBuffer) { chunk ->
            store.restorePassbookRecurringCommitmentsBatch(chunk)
        }
    flushPassbookManualRecurringBuffers(store, acc)
    flushPassbookSavingsGoalBuffers(store, acc)
    flushPassbookIouBuffers(store, acc, session)
    flushPassbookNetWorthBuffers(store, acc)
    flushPassbookCsvImportBuffers(store, acc)
    flushPassbookReceiptAttachmentBuffers(store, acc, session)
    flushCustomSmsParserRuleBuffers(store, acc)
    acc.passbookSmartRemindersRestored +=
        flushChunkedOrgBuffer(acc.passbookSmartReminderBuffer) { chunk ->
            store.restorePassbookSmartRemindersBatch(chunk, session::resolveSmsProviderIdByFingerprint)
        }
    if (contentSelection.hasMessageFilter) {
        acc.savedOfferBookmarkBuffer.retainAll { record ->
            matchesScopedMessageRecord(record.sourceMessageFingerprint, record.protocol, acc, contentSelection)
        }
    }
    acc.savedOfferBookmarksRestored +=
        flushChunkedOrgBuffer(acc.savedOfferBookmarkBuffer) { chunk ->
            store.restoreSavedOfferBookmarksBatch(chunk, session::resolveSmsProviderIdByFingerprint)
        }
}

private suspend fun flushPassbookLinkAndDuplicateBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    session: SmsRestoreSession,
) {
    acc.passbookRefundLinksRestored +=
        flushChunkedOrgBuffer(acc.passbookRefundLinkBuffer) { chunk ->
            store.restorePassbookRefundLinksBatch(chunk, session::resolveSmsProviderIdByFingerprint)
        }
    acc.passbookMergedDuplicateLinksRestored +=
        flushChunkedOrgBuffer(acc.passbookMergedDuplicateLinkBuffer) { chunk ->
            store.restorePassbookMergedDuplicateLinksBatch(chunk, session::resolveSmsProviderIdByFingerprint)
        }
    acc.passbookDismissedDuplicatePairsRestored +=
        flushChunkedOrgBuffer(acc.passbookDismissedDuplicatePairBuffer) { chunk ->
            store.restorePassbookDismissedDuplicatePairsBatch(chunk, session::resolveSmsProviderIdByFingerprint)
        }
}

private suspend fun flushCustomSmsParserRuleBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
) {
    acc.customSmsParserRulesRestored +=
        flushChunkedOrgBuffer(acc.customSmsParserRuleBuffer) { chunk ->
            store.restoreCustomSmsParserRulesBatch(chunk)
        }
}

private suspend fun flushPassbookManualRecurringBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
) {
    val templateSnapshot = acc.passbookManualRecurringTemplateBuffer.toList()
    acc.passbookManualRecurringTemplatesRestored +=
        flushChunkedOrgBuffer(acc.passbookManualRecurringTemplateBuffer) { chunk ->
            store.restorePassbookManualRecurringTemplatesBatch(chunk)
        }
    acc.passbookManualRecurringOccurrencesRestored +=
        flushChunkedOrgBuffer(acc.passbookManualRecurringOccurrenceBuffer) { chunk ->
            store.restorePassbookManualRecurringOccurrencesBatch(chunk)
        }
    val scopeSummary = acc.archiveScopeSummary
    if (templateSnapshot.isNotEmpty() && scopeSummary?.startEpochMs != null) {
        store.reconcileDateScopedPassbookManualRecurringHistory(
            restoredTemplates = templateSnapshot,
            scopeSummary = scopeSummary,
        )
    }
}

private suspend fun flushPassbookSavingsGoalBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
) {
    acc.passbookSavingsGoalsRestored +=
        flushChunkedOrgBuffer(acc.passbookSavingsGoalBuffer) { chunk ->
            store.restorePassbookSavingsGoalsBatch(chunk)
        }
    acc.passbookSavingsGoalContributionsRestored +=
        flushChunkedOrgBuffer(acc.passbookSavingsGoalContributionBuffer) { chunk ->
            store.restorePassbookSavingsGoalContributionsBatch(chunk)
        }
}

private suspend fun flushPassbookIouBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    session: SmsRestoreSession,
) {
    acc.passbookIouEntriesRestored +=
        flushChunkedOrgBuffer(acc.passbookIouEntryBuffer) { chunk ->
            store.restorePassbookIouEntriesBatch(chunk, session::resolveSmsProviderIdByFingerprint)
        }
    acc.passbookIouSettlementLinksRestored +=
        flushChunkedOrgBuffer(acc.passbookIouSettlementLinkBuffer) { chunk ->
            store.restorePassbookIouSettlementLinksBatch(chunk, session::resolveSmsProviderIdByFingerprint)
        }
}

private suspend fun flushPassbookNetWorthBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
) {
    acc.passbookManualAccountsRestored +=
        flushChunkedOrgBuffer(acc.passbookManualAccountBuffer) { chunk ->
            store.restorePassbookManualAccountsBatch(chunk)
        }
    acc.passbookNetWorthSnapshotsRestored +=
        flushChunkedOrgBuffer(acc.passbookNetWorthSnapshotBuffer) { chunk ->
            store.restorePassbookNetWorthSnapshotsBatch(chunk)
        }
}

private suspend fun flushPassbookCsvImportBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
) {
    acc.passbookCsvImportBatchesRestored +=
        flushChunkedOrgBuffer(acc.passbookCsvImportBatchBuffer) { chunk ->
            store.restorePassbookCsvImportBatchesBatch(chunk)
        }
    acc.passbookCsvImportedTransactionsRestored +=
        flushChunkedOrgBuffer(acc.passbookCsvImportedTransactionBuffer) { chunk ->
            store.restorePassbookCsvImportedTransactionsBatch(chunk)
        }
}

@Suppress("TooGenericExceptionCaught")
private suspend fun runPostRestoreCustomRuleBackfill(
    store: SmsRestoreStore,
    logger: PrivacySafeLogger,
) {
    try {
        store.rebuildPassbookForRestoredCustomRules()
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        logger.warn(
            event = "post_restore_custom_sms_rule_backfill_failed",
            attributes = mapOf("errorType" to (t::class.simpleName ?: "Throwable")),
        )
    }
}

@Suppress("TooGenericExceptionCaught")
private suspend fun runPostRestoreBlockedDerivedArtifactPurge(
    store: SmsRestoreStore,
    logger: PrivacySafeLogger,
) {
    try {
        store.purgeDerivedArtifactsForActiveBlockRules()
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        logger.warn(
            event = "post_restore_blocked_artifact_purge_failed",
            attributes = mapOf("errorType" to (t::class.simpleName ?: "Throwable")),
        )
    }
}

private suspend fun flushPassbookReceiptAttachmentBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    session: SmsRestoreSession,
) {
    if (acc.passbookReceiptAttachmentBuffer.isEmpty()) return
    val chunks = acc.passbookReceiptAttachmentBuffer.chunked(PASSBOOK_RECEIPT_FLUSH_CHUNK_SIZE)
    acc.passbookReceiptAttachmentBuffer.clear()
    for (chunk in chunks) {
        acc.passbookReceiptAttachmentsRestored +=
            store.restorePassbookReceiptAttachmentsBatch(chunk, session::resolveSmsProviderIdByFingerprint)
    }
}

@Suppress("LongParameterList")
private suspend fun mergeAuxiliaryRecords(
    store: SmsRestoreStore,
    incomingRules: List<SenderRuleRecord>,
    incomingReminders: List<RestorableReminderRecord>,
    incomingFinance: List<FinanceTransactionRecord>,
    incomingScopedRules: List<ScopedSenderRuleBackupRecord> = emptyList(),
    resolveSmsProviderId: (String) -> Long? = { null },
    vaultGate: LockedVaultMetadataGate? = null,
    isLinkedMessageBlocked: (fingerprint: String?, protocol: String?, sourceMessageId: Long?) -> Boolean = { _, _, _ -> false },
): AuxMergeCounts {
    val rulesAdded = mergeIncomingSenderRules(store, incomingScopedRules, incomingRules, vaultGate)
    val filteredReminders = filterIncomingRemindersByVault(incomingReminders, vaultGate, isLinkedMessageBlocked)
    val filteredFinance = filterIncomingFinanceByVault(incomingFinance, vaultGate, isLinkedMessageBlocked)
    val remindersAdded = mergeFilteredReminders(store, filteredReminders, resolveSmsProviderId)
    val financeAdded =
        if (filteredFinance.isNotEmpty()) {
            store.replaceFinanceTransactionsWithSourceLinks(
                transactions = filteredFinance,
                resolveSmsProviderId = resolveSmsProviderId,
            )
        } else {
            0
        }

    return AuxMergeCounts(
        rulesAdded = rulesAdded,
        remindersAdded = remindersAdded,
        financeAdded = financeAdded,
    )
}

private suspend fun mergeIncomingSenderRules(
    store: SmsRestoreStore,
    incomingScopedRules: List<ScopedSenderRuleBackupRecord>,
    incomingRules: List<SenderRuleRecord>,
    vaultGate: LockedVaultMetadataGate? = null,
): Int {
    if (vaultGate?.failClosed == true) return 0
    val filteredScopedRules = filterScopedSenderRulesByVault(incomingScopedRules, vaultGate)
    val filteredLegacyRules = filterLegacySenderRulesByVault(incomingRules, vaultGate)
    if (filteredScopedRules.isEmpty() && filteredLegacyRules.isEmpty()) return 0
    val existingRules = store.currentSenderRules()
    var rulesAdded = 0
    val isAddressVaulted = vaultGate?.let { gate -> gate::isAddressVaulted }
    if (filteredScopedRules.isNotEmpty()) {
        store.replaceScopedSenderRules(filteredScopedRules, isAddressVaulted)
        val afterRulesCount = store.currentSenderRules().size
        rulesAdded += (afterRulesCount - existingRules.size).coerceAtLeast(0)
    }
    if (filteredLegacyRules.isNotEmpty()) {
        val currentBeforeLegacy = if (filteredScopedRules.isNotEmpty()) store.currentSenderRules() else existingRules
        val currentPublicRules = filterLegacySenderRulesByVault(currentBeforeLegacy, vaultGate)
        val mergedRules =
            (currentPublicRules + filteredLegacyRules)
                .groupBy { it.senderPattern }
                .map { (_, candidates) -> candidates.maxBy { it.updatedAtEpochMs } }
        rulesAdded += (mergedRules.size - currentPublicRules.size).coerceAtLeast(0)
        store.replaceSenderRules(mergedRules, isAddressVaulted)
    }
    return rulesAdded
}

private fun filterScopedSenderRulesByVault(
    rules: List<ScopedSenderRuleBackupRecord>,
    vaultGate: LockedVaultMetadataGate?,
): List<ScopedSenderRuleBackupRecord> =
    if (vaultGate == null) {
        rules
    } else {
        rules.filterNot { rule ->
            BackupVaultIsolationPolicy.isSenderRuleVaulted(
                normalizedSender = rule.normalizedSender,
                displaySender = rule.displaySender,
                isVaultedAddress = vaultGate::isAddressVaulted,
            )
        }
    }

private fun filterLegacySenderRulesByVault(
    rules: List<SenderRuleRecord>,
    vaultGate: LockedVaultMetadataGate?,
): List<SenderRuleRecord> =
    if (vaultGate == null) {
        rules
    } else {
        rules.filterNot { rule ->
            BackupVaultIsolationPolicy.isSenderRuleVaulted(
                normalizedSender = rule.senderPattern,
                displaySender = rule.senderPattern,
                isVaultedAddress = vaultGate::isAddressVaulted,
            )
        }
    }

private fun filterIncomingRemindersByVault(
    incomingReminders: List<RestorableReminderRecord>,
    vaultGate: LockedVaultMetadataGate?,
    isLinkedMessageBlocked: (fingerprint: String?, protocol: String?, sourceMessageId: Long?) -> Boolean,
): List<RestorableReminderRecord> =
    when {
        vaultGate == null -> incomingReminders
        vaultGate.failClosed -> emptyList()
        else -> incomingReminders.filterNot { isReminderBlockedByVault(it, isLinkedMessageBlocked) }
    }

private fun filterIncomingFinanceByVault(
    incomingFinance: List<FinanceTransactionRecord>,
    vaultGate: LockedVaultMetadataGate?,
    isLinkedMessageBlocked: (fingerprint: String?, protocol: String?, sourceMessageId: Long?) -> Boolean,
): List<FinanceTransactionRecord> =
    when {
        vaultGate == null -> incomingFinance
        vaultGate.failClosed -> emptyList()
        else -> incomingFinance.filterNot { isFinanceBlockedByVault(it, isLinkedMessageBlocked) }
    }

private suspend fun mergeFilteredReminders(
    store: SmsRestoreStore,
    filteredReminders: List<RestorableReminderRecord>,
    resolveSmsProviderId: (String) -> Long?,
): Int {
    val existingReminders = store.currentRestorableReminders()
    val existingById = existingReminders.associateBy { it.record.id }
    val remindersToUpsert = ArrayList<RestorableReminderRecord>()
    for (incoming in filteredReminders) {
        val existing = existingById[incoming.record.id]
        if (existing == null || shouldIncomingReminderWin(existing, incoming)) {
            remindersToUpsert.add(incoming)
        }
    }
    if (remindersToUpsert.isNotEmpty()) {
        val mergedById = LinkedHashMap<String, RestorableReminderRecord>(existingReminders.size + remindersToUpsert.size)
        for (existing in existingReminders) {
            mergedById[existing.record.id] = existing
        }
        for (winner in remindersToUpsert) {
            mergedById[winner.record.id] = winner
        }
        store.replaceRemindersWithSourceLinks(
            reminders = mergedById.values.toList(),
            resolveSmsProviderId = resolveSmsProviderId,
        )
    }
    return remindersToUpsert.size
}

private fun isReminderBlockedByVault(
    reminder: RestorableReminderRecord,
    isLinkedMessageBlocked: (fingerprint: String?, protocol: String?, sourceMessageId: Long?) -> Boolean,
): Boolean {
    val primaryFingerprint = reminder.sourceMessageFingerprint ?: reminder.record.sourceMessageFingerprint
    if (isLinkedMessageBlocked(primaryFingerprint, reminder.protocol, reminder.sourceMessageId)) return true
    if (isLinkedMessageBlocked(
            reminder.record.matchedTransactionMessageFingerprint,
            reminder.record.matchedTransactionProtocol,
            null,
        )
    ) {
        return true
    }
    return isLinkedMessageBlocked(
        reminder.record.lastReconciledTransactionMessageFingerprint,
        reminder.record.lastReconciledTransactionProtocol,
        null,
    )
}

private fun isFinanceBlockedByVault(
    tx: FinanceTransactionRecord,
    isLinkedMessageBlocked: (fingerprint: String?, protocol: String?, sourceMessageId: Long?) -> Boolean,
): Boolean =
    isLinkedMessageBlocked(tx.sourceMessageFingerprint, tx.protocol, null) ||
        isLinkedMessageBlocked(tx.pairedSourceMessageFingerprint, tx.pairedSourceProtocol, null) ||
        isLinkedMessageBlocked(tx.supersededByMessageFingerprint, tx.supersededByProtocol, null) ||
        isLinkedMessageBlocked(tx.matchedMandateMessageFingerprint, tx.matchedMandateProtocol, null)

private fun shouldIncomingReminderWin(
    existing: RestorableReminderRecord,
    incoming: RestorableReminderRecord,
): Boolean {
    val incomingEditedAt = incoming.userModifiedAtEpochMillis ?: return false
    val existingEditedAt = existing.userModifiedAtEpochMillis ?: return true
    return incomingEditedAt > existingEditedAt
}

private suspend fun countLegacyConflicts(
    messages: List<SmsMessageRecord>,
    conflictPolicy: ConflictResolutionPolicy,
    session: SmsRestoreSession,
): Int {
    if (conflictPolicy != ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION || session.isSmsStoreEmpty()) {
        return 0
    }
    var conflictingCount = 0
    for (incoming in messages) {
        if (session.hasSmsConflict(incoming)) {
            conflictingCount++
        }
    }
    return conflictingCount
}

private suspend fun applyLegacySmsBatches(
    messages: List<SmsMessageRecord>,
    conflictPolicy: ConflictResolutionPolicy,
    session: SmsRestoreSession,
    batchSize: Int,
): SmsBatchMergeStats {
    var insertedCount = 0
    var duplicatesSkipped = 0
    var conflictsPreserved = 0
    var conflictsOverwritten = 0
    for (chunk in messages.chunked(batchSize)) {
        val stats = session.mergeSmsBatch(chunk, conflictPolicy)
        insertedCount += stats.inserted
        duplicatesSkipped += stats.duplicatesSkipped
        conflictsPreserved += stats.conflictsPreserved
        conflictsOverwritten += stats.conflictsOverwritten
    }
    return SmsBatchMergeStats(
        inserted = insertedCount,
        duplicatesSkipped = duplicatesSkipped,
        conflictsPreserved = conflictsPreserved,
        conflictsOverwritten = conflictsOverwritten,
    )
}

private fun decryptAndVerifyLegacyStream(
    stream: InputStream,
    credential: CoreBackupUnlockCredential,
    expectedPlaintextSha256Hex: String?,
) = PsmsbakArchiveCodec
    .decryptAndVerify(
        stream.use { it.readBytesBounded(MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES) },
        credential,
    ).also { verified ->
        if (expectedPlaintextSha256Hex != null &&
            !SecretMemory.constantTimeEquals(
                expectedPlaintextSha256Hex.lowercase().encodeToByteArray(),
                verified.header.payloadSha256Hex
                    .lowercase()
                    .encodeToByteArray(),
            )
        ) {
            throw GeneralSecurityException(
                "Restore verification failed: legacy archive SHA-256 does not match expected checksum",
            )
        }
    }

@Suppress("LongParameterList")
private suspend fun restoreAttachmentPart(
    store: SmsRestoreStore,
    part: com.mysmsapp.privatesms.core.model.MmsPartRecord,
    blobSha: String,
    acc: StreamingApplyAccumulator,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
) {
    val blobRef = blobTable[blobSha]
    if (blobRef == null) {
        acc.missingAttachments++
        acc.warnings.add(
            "Missing sidecar blob key in manifest for attachment '${part.fileName.ifEmpty { blobSha }}'. Restored text metadata only.",
        )
        return
    }
    if (blobSource == null || !blobSource.blobExistsSuspend(blobRef)) {
        acc.missingAttachments++
        acc.warnings.add(
            "Sidecar blobs/ folder or attachment '${part.fileName.ifEmpty {
                blobSha
            }}' was not found. Restored SMS and MMS text metadata only; copy the blobs/ folder alongside the .psmsbak file to restore media attachments.",
        )
        return
    }

    val originBackupUuid = UUID.fromString(blobRef.originBackupId)
    blobSource.openBlobInputStreamSuspend(blobRef).use { encryptedBlobIn ->
        store.writeRestoredAttachment(
            sha256Hex = blobSha,
            contentType = part.contentType,
            fileName = part.fileName,
        ) { decryptedOut ->
            SidecarBlobCipher.decryptBlob(
                ciphertextInput = encryptedBlobIn,
                plaintextOutput = decryptedOut,
                keyBase64 = blobRef.keyBase64,
                expectedSha256Hex = blobSha,
                originBackupId = originBackupUuid,
            )
        }
    }
    acc.restoredAttachmentShas.add(blobSha)
    acc.attachmentsRestored++
}

private suspend fun applyStreamingMmsRecord(
    store: SmsRestoreStore,
    incomingMms: MmsMessageRecord,
    acc: StreamingApplyAccumulator,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
) {
    acc.mmsInArchive++
    val res = store.insertRestoredMms(incomingMms, blobTable, blobSource)
    if (res.inserted) acc.mmsInserted++
    if (res.duplicateSkipped) acc.mmsDuplicatesSkipped++
    acc.attachmentsRestored += res.attachmentsRestored
    acc.missingAttachments += res.missingAttachments
    acc.warnings.addAll(res.warnings)
}

private suspend fun processVaultTrashStreamingRecord(
    store: SmsRestoreStore,
    record: NdjsonArchiveRecord,
    acc: StreamingApplyAccumulator,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
) {
    when (record) {
        is NdjsonArchiveRecord.VaultTrashSms -> {
            acc.vaultTrashSmsBuffer.add(record.record)
            if (acc.vaultTrashSmsBuffer.size >= VAULT_SMS_BATCH_SIZE) {
                acc.applyVaultTrashBatchResult(store.restoreVaultTrashSmsBatch(acc.vaultTrashSmsBuffer))
                acc.vaultTrashSmsBuffer.clear()
            }
        }
        is NdjsonArchiveRecord.VaultTrashMms -> {
            acc.vaultTrashMmsBuffer.add(record.record)
            if (acc.vaultTrashMmsBuffer.size >= VAULT_MMS_BATCH_SIZE) {
                acc.applyVaultTrashBatchResult(store.restoreVaultTrashMmsBatch(acc.vaultTrashMmsBuffer, blobTable, blobSource))
                acc.vaultTrashMmsBuffer.clear()
            }
        }
        is NdjsonArchiveRecord.VaultedThread -> {
            acc.vaultedThreadBuffer.add(record.record)
        }
        is NdjsonArchiveRecord.SuppressionTombstone -> {
            acc.suppressionTombstoneBuffer.add(record.record)
        }
        else -> Unit
    }
}

@Suppress("LongParameterList")
private suspend fun flushVaultTrashBuffers(
    store: SmsRestoreStore,
    acc: StreamingApplyAccumulator,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
    includeTombstones: Boolean,
    session: SmsRestoreSession? = null,
    filterTombstonesToIncludedMetaIds: Boolean = false,
) {
    if (acc.vaultTrashSmsBuffer.isNotEmpty()) {
        acc.applyVaultTrashBatchResult(store.restoreVaultTrashSmsBatch(acc.vaultTrashSmsBuffer))
        acc.vaultTrashSmsBuffer.clear()
    }
    if (acc.vaultTrashMmsBuffer.isNotEmpty()) {
        acc.applyVaultTrashBatchResult(store.restoreVaultTrashMmsBatch(acc.vaultTrashMmsBuffer, blobTable, blobSource))
        acc.vaultTrashMmsBuffer.clear()
    }
    if (includeTombstones && (acc.vaultedThreadBuffer.isNotEmpty() || acc.suppressionTombstoneBuffer.isNotEmpty())) {
        val effectiveTombstones =
            if (filterTombstonesToIncludedMetaIds) {
                acc.suppressionTombstoneBuffer.filter { it.originalMessageMetaId in acc.includedVaultMetaIds }
            } else {
                acc.suppressionTombstoneBuffer
            }
        val resolveSmsId: (String) -> Long? = session?.let { it::resolveSmsProviderIdByFingerprint } ?: { null }
        val resolveThreadId: (String) -> Long? = session?.let { it::resolveThreadIdByNormalizedAddress } ?: { null }
        val (threadsRestored, tombstonesRestored) =
            store.restoreVaultedThreadsAndTombstonesBatch(
                vaultedThreads = acc.vaultedThreadBuffer,
                tombstones = effectiveTombstones,
                resolveSmsProviderId = resolveSmsId,
                resolveThreadIdByNormalizedAddress = resolveThreadId,
            )
        acc.vaultedThreadsRestored += threadsRestored
        acc.tombstonesRestored += tombstonesRestored
        acc.vaultedThreadBuffer.clear()
        acc.suppressionTombstoneBuffer.clear()
    }
}
