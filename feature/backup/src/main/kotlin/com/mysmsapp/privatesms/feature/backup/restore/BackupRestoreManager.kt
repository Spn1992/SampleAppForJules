package com.mysmsapp.privatesms.feature.backup.restore

import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.BackupArchiveMetadata
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartBinaryHeader
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultedMmsBackupRecord
import com.mysmsapp.privatesms.core.model.VaultedSmsBackupRecord
import com.mysmsapp.privatesms.core.security.BackupArchiveStreamVisitor
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.MmsFingerprintInput
import com.mysmsapp.privatesms.feature.backup.MmsPartDigest
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import com.mysmsapp.privatesms.feature.backup.SenderAddressNormalizer
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

data class SmsBatchMergeStats(
    val inserted: Int = 0,
    val duplicatesSkipped: Int = 0,
    val conflictsPreserved: Int = 0,
    val conflictsOverwritten: Int = 0,
)

data class MmsBatchMergeStats(
    val inserted: Int = 0,
    val duplicatesSkipped: Int = 0,
)

interface SmsRestoreStore {
    fun currentMessages(): List<SmsMessageRecord>
    fun replaceAllMessages(messages: List<SmsMessageRecord>)
    fun currentSenderRules(): List<SenderRuleRecord>
    fun replaceSenderRules(rules: List<SenderRuleRecord>)
    fun currentReminders(): List<ReminderRecord>
    fun replaceReminders(reminders: List<ReminderRecord>)
    fun currentFinanceTransactions(): List<FinanceTransactionRecord>
    fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>)

    fun currentVaultedSms(): List<VaultedSmsBackupRecord> = emptyList()
    fun replaceVaultedSms(vaultedSms: List<VaultedSmsBackupRecord>) {}
    fun currentVaultedMms(): List<VaultedMmsBackupRecord> = emptyList()
    fun replaceVaultedMms(vaultedMms: List<VaultedMmsBackupRecord>) {}

    /**
     * Merges vaulted SMS and MMS conversations from an E2E encrypted `.psmsbak` archive directly
     * into Private Vault custody without writing cleartext rows to `TelephonyProvider`.
     */
    fun importVaultedRecords(
        vaultedSms: List<VaultedSmsBackupRecord>,
        vaultedMms: List<VaultedMmsBackupRecord>,
    ): Int {
        if (vaultedSms.isEmpty() && vaultedMms.isEmpty()) return 0
        val existingSmsFps = currentVaultedSms().map { it.restoreFingerprint }.toSet()
        val newVaultedSms = vaultedSms.filter { it.restoreFingerprint !in existingSmsFps }
        if (newVaultedSms.isNotEmpty()) {
            replaceVaultedSms(currentVaultedSms() + newVaultedSms)
        }

        val existingMmsFps = currentVaultedMms().map { it.restoreFingerprint }.toSet()
        val newVaultedMms = vaultedMms.filter { it.restoreFingerprint !in existingMmsFps }
        if (newVaultedMms.isNotEmpty()) {
            replaceVaultedMms(currentVaultedMms() + newVaultedMms)
        }
        return newVaultedSms.size + newVaultedMms.size
    }

    fun isSmsStoreEmpty(): Boolean = currentMessages().isEmpty()

    fun canWriteSmsToDevice(): Boolean = true

    fun hasSmsConflict(record: SmsMessageRecord): Boolean {
        val fp = MessageDeduplicator.messageFingerprint(record)
        val existing = currentMessages()
        if (existing.any { MessageDeduplicator.messageFingerprint(it) == fp }) {
            return false
        }
        val slotKey = MessageDeduplicator.slotIdentityKey(record)
        return existing.any { MessageDeduplicator.slotIdentityKey(it) == slotKey }
    }

    fun mergeSmsBatch(
        batch: List<SmsMessageRecord>,
        conflictPolicy: ConflictResolutionPolicy,
    ): SmsBatchMergeStats {
        val existingMessages = currentMessages()
        val existingByFingerprint = existingMessages.associateBy { MessageDeduplicator.messageFingerprint(it) }
            .toMutableMap()
        val existingBySlot = existingMessages.associateBy { MessageDeduplicator.slotIdentityKey(it) }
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
                val enriched = exactExisting.copy(
                    isStarred = exactExisting.isStarred || incoming.isStarred,
                    category = if (exactExisting.category == "Personal" && incoming.category != "Personal") {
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
                continue
            }

            val slotKey = MessageDeduplicator.slotIdentityKey(incoming)
            val conflictingExisting = existingBySlot[slotKey]
            if (conflictingExisting != null) {
                if (conflictPolicy == ConflictResolutionPolicy.OVERWRITE_CONFIRMED) {
                    val idx = mergedMessages.indexOfFirst { MessageDeduplicator.slotIdentityKey(it) == slotKey }
                    if (idx >= 0) {
                        mergedMessages[idx] = incoming
                    } else {
                        mergedMessages.add(incoming)
                    }
                    existingBySlot[slotKey] = incoming
                    existingByFingerprint[fp] = incoming
                    conflictsOverwritten++
                } else {
                    conflictsPreserved++
                }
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

    fun mergeMmsBatch(batch: List<MmsMessageRecord>): MmsBatchMergeStats =
        MmsBatchMergeStats(inserted = batch.size, duplicatesSkipped = 0)

    fun writeMmsAttachmentPart(partHeader: MmsPartBinaryHeader, dataStream: InputStream) {
        val buf = ByteArray(65_536)
        while (true) {
            val read = dataStream.read(buf)
            if (read < 0) break
        }
    }
}

class InMemorySmsRestoreStore(
    initialMessages: List<SmsMessageRecord> = emptyList(),
    initialMmsMessages: List<MmsMessageRecord> = emptyList(),
    initialRules: List<SenderRuleRecord> = emptyList(),
    initialReminders: List<ReminderRecord> = emptyList(),
    initialFinance: List<FinanceTransactionRecord> = emptyList(),
    initialVaultedSms: List<VaultedSmsBackupRecord> = emptyList(),
    initialVaultedMms: List<VaultedMmsBackupRecord> = emptyList(),
) : SmsRestoreStore {
    private val messages = initialMessages.toMutableList()
    private val mmsMessages = initialMmsMessages.toMutableList()
    private val mmsAttachmentDigests = mutableMapOf<String, Pair<Long, String>>()
    private val rules = initialRules.toMutableList()
    private val reminders = initialReminders.toMutableList()
    private val finance = initialFinance.toMutableList()
    private val vaultedSms = initialVaultedSms.toMutableList()
    private val vaultedMms = initialVaultedMms.toMutableList()

    override fun currentMessages(): List<SmsMessageRecord> = messages.toList()
    override fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        this.messages.clear()
        this.messages.addAll(messages)
    }

    fun currentMmsMessages(): List<MmsMessageRecord> = mmsMessages.toList()

    fun restoredAttachmentDigest(partId: String): Pair<Long, String>? = mmsAttachmentDigests[partId]

    override fun mergeMmsBatch(batch: List<MmsMessageRecord>): MmsBatchMergeStats {
        val existingFingerprints = mmsMessages.map { MessageDeduplicator.mmsFingerprint(it) }.toMutableSet()
        var inserted = 0
        var duplicates = 0
        for (incoming in batch) {
            val fp = MessageDeduplicator.mmsFingerprint(incoming)
            if (existingFingerprints.add(fp)) {
                mmsMessages.add(incoming)
                inserted++
            } else {
                duplicates++
            }
        }
        return MmsBatchMergeStats(inserted = inserted, duplicatesSkipped = duplicates)
    }

    override fun writeMmsAttachmentPart(partHeader: MmsPartBinaryHeader, dataStream: InputStream) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65_536)
        var total = 0L
        while (true) {
            val read = dataStream.read(buf)
            if (read < 0) break
            if (read == 0) continue
            digest.update(buf, 0, read)
            total += read
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        mmsAttachmentDigests[partHeader.partId] = total to hex
    }

    override fun currentSenderRules(): List<SenderRuleRecord> = rules.toList()
    override fun replaceSenderRules(rules: List<SenderRuleRecord>) {
        this.rules.clear()
        this.rules.addAll(rules)
    }

    override fun currentReminders(): List<ReminderRecord> = reminders.toList()
    override fun replaceReminders(reminders: List<ReminderRecord>) {
        this.reminders.clear()
        this.reminders.addAll(reminders)
    }

    override fun currentFinanceTransactions(): List<FinanceTransactionRecord> = finance.toList()
    override fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) {
        this.finance.clear()
        this.finance.addAll(transactions)
    }

    override fun currentVaultedSms(): List<VaultedSmsBackupRecord> = vaultedSms.toList()
    override fun replaceVaultedSms(vaultedSms: List<VaultedSmsBackupRecord>) {
        this.vaultedSms.clear()
        this.vaultedSms.addAll(vaultedSms)
    }

    override fun currentVaultedMms(): List<VaultedMmsBackupRecord> = vaultedMms.toList()
    override fun replaceVaultedMms(vaultedMms: List<VaultedMmsBackupRecord>) {
        this.vaultedMms.clear()
        this.vaultedMms.addAll(vaultedMms)
    }
}

sealed interface RestoreOutcome {
    data class Completed(val summary: RestoreSummary) : RestoreOutcome
    data class ConfirmationRequired(
        val conflictingMessageCount: Int,
        val totalArchiveMessages: Int,
        val verifiedPayloadSha256: String,
    ) : RestoreOutcome
    data class RoleRequired(
        val reason: String = DEFAULT_ROLE_REQUIRED_MESSAGE,
    ) : RestoreOutcome

    companion object {
        const val DEFAULT_ROLE_REQUIRED_MESSAGE: String =
            "Default SMS app role (ROLE_SMS) is required to restore messages. " +
                "Set MySMSApp as your default SMS app and retry."
    }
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
    ): String {
        return fingerprinter.fingerprintSms(
            address = address,
            timestamp = EpochMillis(timestampEpochMs),
            body = body,
            messageType = messageType,
        ).value
    }

    fun mmsFingerprint(record: MmsMessageRecord): String {
        val zeroSha256 = "0".repeat(64)
        return fingerprinter.fingerprintMms(
            MmsFingerprintInput(
                timestamp = EpochMillis(record.timestampEpochMs),
                messageBox = record.messageBox,
                messageId = record.messageId,
                subject = record.subject,
                addresses = record.addresses.map { MmsAddressRole(type = it.type, address = it.address) },
                parts = record.parts.map { part ->
                    MmsPartDigest(
                        contentType = part.contentType,
                        fileName = part.fileName ?: part.contentLocation,
                        byteSize = part.byteSize,
                        payloadSha256Hex = part.sha256Hex ?: zeroSha256,
                    )
                },
            ),
        ).value
    }

    fun slotIdentityKey(record: SmsMessageRecord): String {
        val messageType = resolvedMessageType(record)
        return "slot:${normalizeAddress(record.address)}|${record.timestampEpochMs}|$messageType"
    }

    fun normalizeAddress(rawAddress: String): String = addressNormalizer.normalize(rawAddress)
}

class BackupRestoreManager(
    private val store: SmsRestoreStore,
    private val logger: PrivacySafeLogger,
    private val smsBatchSize: Int = DEFAULT_SMS_BATCH_SIZE,
    private val mmsBatchSize: Int = DEFAULT_MMS_BATCH_SIZE,
) {
    /**
     * Authenticates 100% of an encrypted `.psmsbak` stream (v1 or v2) into an app-private staging
     * file inside [stagingDirectory], performs conflict checks and batched SMS/MMS/attachment merges,
     * and deterministically zero-wipes and deletes the staging file in `finally`.
     */
    fun restoreFromArchiveStream(
        openArchiveStream: () -> InputStream,
        credential: BackupUnlockCredential,
        stagingDirectory: File,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
        expectedPlaintextSha256Hex: String? = null,
    ): RestoreOutcome {
        if (!store.canWriteSmsToDevice()) {
            logger.warn(event = "restore_blocked_not_default_role")
            return RestoreOutcome.RoleRequired()
        }

        val staged = openArchiveStream().use { encryptedStream ->
            PsmsbakArchiveCodec.decryptToStagingFile(
                inputStream = encryptedStream,
                credential = credential,
                stagingDirectory = stagingDirectory,
                expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
            )
        }

        try {
            // Pass 1: Conflict detection when user confirmation is required and local store is non-empty.
            if (conflictPolicy == ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION && !store.isSmsStoreEmpty()) {
                var conflictingCount = 0
                var totalArchiveSms = 0
                PsmsbakArchiveCodec.readStagedArchive(
                    staged = staged,
                    visitor = object : BackupArchiveStreamVisitor {
                        override fun onSmsMessage(record: SmsMessageRecord) {
                            totalArchiveSms++
                            if (store.hasSmsConflict(record)) {
                                conflictingCount++
                            }
                        }
                    },
                )
                if (conflictingCount > 0) {
                    logger.warn(
                        event = "restore_confirmation_required",
                        attributes = mapOf("archiveCount" to totalArchiveSms.toString()),
                    )
                    return RestoreOutcome.ConfirmationRequired(
                        conflictingMessageCount = conflictingCount,
                        totalArchiveMessages = totalArchiveSms,
                        verifiedPayloadSha256 = staged.plaintextSha256Hex,
                    )
                }
            }

            // Pass 2: Batched merge of SMS, MMS, streamed binary MMS attachments, and metadata.
            var schemaVersion = staged.header.formatVersion
            var totalArchiveSms = 0
            var smsInserted = 0
            var smsDuplicates = 0
            var conflictsPreserved = 0
            var conflictsOverwritten = 0
            var mmsInserted = 0
            var mmsDuplicates = 0
            var mmsAttachmentsRestored = 0

            val smsBatch = ArrayList<SmsMessageRecord>(smsBatchSize)
            val mmsBatch = ArrayList<MmsMessageRecord>(mmsBatchSize)
            val incomingRules = mutableListOf<SenderRuleRecord>()
            val incomingReminders = mutableListOf<ReminderRecord>()
            val incomingFinance = mutableListOf<FinanceTransactionRecord>()
            val incomingVaultedSms = mutableListOf<VaultedSmsBackupRecord>()
            val incomingVaultedMms = mutableListOf<VaultedMmsBackupRecord>()

            fun flushSmsBatch() {
                if (smsBatch.isEmpty()) return
                val stats = store.mergeSmsBatch(smsBatch, conflictPolicy)
                smsInserted += stats.inserted
                smsDuplicates += stats.duplicatesSkipped
                conflictsPreserved += stats.conflictsPreserved
                conflictsOverwritten += stats.conflictsOverwritten
                smsBatch.clear()
            }

            fun flushMmsBatch() {
                if (mmsBatch.isEmpty()) return
                val stats = store.mergeMmsBatch(mmsBatch)
                mmsInserted += stats.inserted
                mmsDuplicates += stats.duplicatesSkipped
                mmsBatch.clear()
            }

            PsmsbakArchiveCodec.readStagedArchive(
                staged = staged,
                visitor = object : BackupArchiveStreamVisitor {
                    override fun onMetadata(metadata: BackupArchiveMetadata) {
                        schemaVersion = metadata.schemaVersion
                    }

                    override fun onSmsMessage(record: SmsMessageRecord) {
                        totalArchiveSms++
                        smsBatch.add(record)
                        if (smsBatch.size >= smsBatchSize) {
                            flushSmsBatch()
                        }
                    }

                    override fun onMmsMessage(record: MmsMessageRecord) {
                        mmsBatch.add(record)
                        if (mmsBatch.size >= mmsBatchSize) {
                            flushMmsBatch()
                        }
                    }

                    override fun onMmsAttachmentPart(header: MmsPartBinaryHeader, dataStream: InputStream) {
                        store.writeMmsAttachmentPart(header, dataStream)
                        mmsAttachmentsRestored++
                    }

                    override fun onSenderRule(record: SenderRuleRecord) {
                        incomingRules.add(record)
                    }

                    override fun onReminder(record: ReminderRecord) {
                        incomingReminders.add(record)
                    }

                    override fun onFinanceTransaction(record: FinanceTransactionRecord) {
                        incomingFinance.add(record)
                    }

                    override fun onVaultedSmsMessage(record: VaultedSmsBackupRecord) {
                        incomingVaultedSms.add(record)
                    }

                    override fun onVaultedMmsMessage(record: VaultedMmsBackupRecord) {
                        incomingVaultedMms.add(record)
                    }
                },
            )
            flushSmsBatch()
            flushMmsBatch()

            val rulesAdded = if (incomingRules.isNotEmpty()) {
                val existingRules = store.currentSenderRules()
                val mergedRules = (existingRules + incomingRules)
                    .groupBy { it.senderPattern }
                    .map { (_, candidates) -> candidates.maxBy { it.updatedAtEpochMs } }
                val added = (mergedRules.size - existingRules.size).coerceAtLeast(0)
                store.replaceSenderRules(mergedRules)
                added
            } else {
                0
            }

            val remindersAdded = if (incomingReminders.isNotEmpty()) {
                val existingReminders = store.currentReminders()
                val existingIds = existingReminders.map { it.id }.toSet()
                val newReminders = incomingReminders.filter { it.id !in existingIds }
                if (newReminders.isNotEmpty()) {
                    store.replaceReminders(existingReminders + newReminders)
                }
                newReminders.size
            } else {
                0
            }

            val financeAdded = if (incomingFinance.isNotEmpty()) {
                val existingFinance = store.currentFinanceTransactions()
                val existingIds = existingFinance.map { it.id }.toSet()
                val newFinance = incomingFinance.filter { it.id !in existingIds }
                if (newFinance.isNotEmpty()) {
                    store.replaceFinanceTransactions(existingFinance + newFinance)
                }
                newFinance.size
            } else {
                0
            }

            val vaultedRestoredCount = store.importVaultedRecords(
                vaultedSms = incomingVaultedSms,
                vaultedMms = incomingVaultedMms,
            )

            logger.info(
                event = "restore_completed",
                attributes = mapOf(
                    "insertedCount" to smsInserted.toString(),
                    "duplicatesSkipped" to smsDuplicates.toString(),
                    "vaultedRestoredCount" to vaultedRestoredCount.toString(),
                    "schemaVersion" to schemaVersion.toString(),
                ),
            )

            return RestoreOutcome.Completed(
                RestoreSummary(
                    totalInArchive = totalArchiveSms,
                    messagesInserted = smsInserted,
                    duplicatesSkipped = smsDuplicates,
                    conflictsPreserved = conflictsPreserved,
                    conflictsOverwritten = conflictsOverwritten,
                    rulesMerged = rulesAdded,
                    remindersMerged = remindersAdded,
                    financeRecordsMerged = financeAdded,
                    verifiedPayloadSha256 = staged.plaintextSha256Hex,
                    vaultedChatsRestored = vaultedRestoredCount,
                    mmsMessagesInserted = mmsInserted,
                    mmsDuplicatesSkipped = mmsDuplicates,
                    mmsAttachmentsRestored = mmsAttachmentsRestored,
                ),
            )
        } finally {
            PsmsbakArchiveCodec.secureDeleteStagingFile(staged.stagedFile)
        }
    }

    /**
     * Convenience wrapper for small in-memory `.psmsbak` byte buffers (e.g., UI tests).
     * Large archives should always use [restoreFromArchiveStream].
     */
    fun restoreFromArchiveBytes(
        archiveBytes: ByteArray,
        credential: BackupUnlockCredential,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
        stagingDirectory: File = defaultTempStagingDir(),
    ): RestoreOutcome = restoreFromArchiveStream(
        openArchiveStream = { ByteArrayInputStream(archiveBytes) },
        credential = credential,
        stagingDirectory = stagingDirectory,
        conflictPolicy = conflictPolicy,
    )

    private fun defaultTempStagingDir(): File =
        File(System.getProperty("java.io.tmpdir") ?: "/tmp", "psmsbak-restore-staging")

    companion object {
        const val DEFAULT_SMS_BATCH_SIZE = 500
        const val DEFAULT_MMS_BATCH_SIZE = 200
    }
}
