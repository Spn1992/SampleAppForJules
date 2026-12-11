package com.mysmsapp.privatesms.feature.backup.restore

import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.BackupEnvelopeHeader
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.DualSlotEnvelopeManager
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.MmsFingerprintInput
import com.mysmsapp.privatesms.feature.backup.MmsPartDigest
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import com.mysmsapp.privatesms.feature.backup.SenderAddressNormalizer
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.archive.BackupArchiveManifest
import com.mysmsapp.privatesms.feature.backup.archive.BackupSettingRecord
import com.mysmsapp.privatesms.feature.backup.archive.StreamingArchiveVisitor
import com.mysmsapp.privatesms.feature.backup.archive.StreamingBackupArchiveFormat
import com.mysmsapp.privatesms.feature.backup.archive.StreamingBackupArchiveReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

data class BatchMergeCounts(
    val inserted: Int = 0,
    val duplicatesSkipped: Int = 0,
    val conflictsPreserved: Int = 0,
    val conflictsOverwritten: Int = 0,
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

    fun currentMmsMessages(): List<MmsMessageRecord> = emptyList()
    fun replaceAllMmsMessages(messages: List<MmsMessageRecord>) {}
    fun restoreSettings(settings: Map<String, String>) {}

    fun canWriteSmsToDevice(): Boolean = true

    /**
     * Streams a raw MMS binary attachment (`parts/<partId>`) from the verified archive into storage.
     * Implementations must consume [contentStream] without closing the caller's outer ZIP stream
     * and return the number of bytes written.
     */
    fun storeMmsPartPayload(partId: String, contentStream: InputStream): Long {
        val buffer = ByteArray(StreamingBackupArchiveFormat.PART_IO_BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read = contentStream.read(buffer)
            if (read < 0) break
            total += read
        }
        return total
    }

    fun countSmsConflicts(batch: List<SmsMessageRecord>): Int {
        val existing = currentMessages()
        val existingByFp = existing.map { MessageDeduplicator.messageFingerprint(it) }.toHashSet()
        val existingBySlot = existing.map { MessageDeduplicator.slotIdentityKey(it) }.toHashSet()
        return batch.count { incoming ->
            val fp = MessageDeduplicator.messageFingerprint(incoming)
            fp !in existingByFp && MessageDeduplicator.slotIdentityKey(incoming) in existingBySlot
        }
    }

    fun mergeSmsBatch(
        batch: List<SmsMessageRecord>,
        conflictPolicy: ConflictResolutionPolicy,
    ): BatchMergeCounts {
        if (batch.isEmpty()) return BatchMergeCounts()
        val merged = currentMessages().toMutableList()
        val fpIndex = HashMap<String, Int>(merged.size + batch.size)
        val slotIndex = HashMap<String, Int>(merged.size + batch.size)
        merged.forEachIndexed { idx, record ->
            fpIndex[MessageDeduplicator.messageFingerprint(record)] = idx
            slotIndex[MessageDeduplicator.slotIdentityKey(record)] = idx
        }

        var inserted = 0
        var duplicatesSkipped = 0
        var conflictsPreserved = 0
        var conflictsOverwritten = 0

        for (incoming in batch) {
            val fp = MessageDeduplicator.messageFingerprint(incoming)
            val existingIdx = fpIndex[fp]
            if (existingIdx != null) {
                duplicatesSkipped++
                val exactExisting = merged[existingIdx]
                val enriched = enrichSmsMetadata(exactExisting, incoming)
                if (enriched != exactExisting) {
                    merged[existingIdx] = enriched
                }
                continue
            }

            val slotKey = MessageDeduplicator.slotIdentityKey(incoming)
            val conflictIdx = slotIndex[slotKey]
            if (conflictIdx != null) {
                if (conflictPolicy == ConflictResolutionPolicy.OVERWRITE_CONFIRMED) {
                    val previousFp = MessageDeduplicator.messageFingerprint(merged[conflictIdx])
                    fpIndex.remove(previousFp)
                    merged[conflictIdx] = incoming
                    fpIndex[fp] = conflictIdx
                    conflictsOverwritten++
                } else {
                    conflictsPreserved++
                }
                continue
            }

            val newIdx = merged.size
            merged.add(incoming)
            fpIndex[fp] = newIdx
            slotIndex[slotKey] = newIdx
            inserted++
        }

        merged.sortBy { it.timestampEpochMs }
        replaceAllMessages(merged)
        return BatchMergeCounts(
            inserted = inserted,
            duplicatesSkipped = duplicatesSkipped,
            conflictsPreserved = conflictsPreserved,
            conflictsOverwritten = conflictsOverwritten,
        )
    }

    fun countMmsConflicts(batch: List<MmsMessageRecord>): Int {
        val existing = currentMmsMessages()
        if (existing.isEmpty()) return 0
        val existingByFp = existing.map { MessageDeduplicator.mmsFingerprint(it) }.toHashSet()
        val existingBySlot = existing.mapNotNull { MessageDeduplicator.mmsSlotIdentityKey(it) }.toHashSet()
        return batch.count { incoming ->
            val fp = MessageDeduplicator.mmsFingerprint(incoming)
            val slot = MessageDeduplicator.mmsSlotIdentityKey(incoming)
            fp !in existingByFp && slot != null && slot in existingBySlot
        }
    }

    fun mergeMmsBatch(
        batch: List<MmsMessageRecord>,
        conflictPolicy: ConflictResolutionPolicy,
    ): BatchMergeCounts {
        if (batch.isEmpty()) return BatchMergeCounts()
        val merged = currentMmsMessages().toMutableList()
        val fpIndex = HashMap<String, Int>(merged.size + batch.size)
        val slotIndex = HashMap<String, Int>(merged.size + batch.size)
        merged.forEachIndexed { idx, record ->
            fpIndex[MessageDeduplicator.mmsFingerprint(record)] = idx
            MessageDeduplicator.mmsSlotIdentityKey(record)?.let { slotIndex[it] = idx }
        }

        var inserted = 0
        var duplicatesSkipped = 0
        var conflictsPreserved = 0
        var conflictsOverwritten = 0

        for (incoming in batch) {
            val fp = MessageDeduplicator.mmsFingerprint(incoming)
            val existingIdx = fpIndex[fp]
            if (existingIdx != null) {
                duplicatesSkipped++
                val exactExisting = merged[existingIdx]
                val enriched = enrichMmsMetadata(exactExisting, incoming)
                if (enriched != exactExisting) {
                    merged[existingIdx] = enriched
                }
                continue
            }

            val slotKey = MessageDeduplicator.mmsSlotIdentityKey(incoming)
            val conflictIdx = slotKey?.let { slotIndex[it] }
            if (conflictIdx != null) {
                if (conflictPolicy == ConflictResolutionPolicy.OVERWRITE_CONFIRMED) {
                    val previousFp = MessageDeduplicator.mmsFingerprint(merged[conflictIdx])
                    fpIndex.remove(previousFp)
                    merged[conflictIdx] = incoming
                    fpIndex[fp] = conflictIdx
                    conflictsOverwritten++
                } else {
                    conflictsPreserved++
                }
                continue
            }

            val newIdx = merged.size
            merged.add(incoming)
            fpIndex[fp] = newIdx
            if (slotKey != null) slotIndex[slotKey] = newIdx
            inserted++
        }

        merged.sortBy { it.timestampEpochMs }
        replaceAllMmsMessages(merged)
        return BatchMergeCounts(
            inserted = inserted,
            duplicatesSkipped = duplicatesSkipped,
            conflictsPreserved = conflictsPreserved,
            conflictsOverwritten = conflictsOverwritten,
        )
    }

    fun mergeSenderRulesBatch(batch: List<SenderRuleRecord>): Int {
        if (batch.isEmpty()) return 0
        val current = currentSenderRules()
        val merged = (current + batch)
            .groupBy { it.senderPattern }
            .map { (_, candidates) -> candidates.maxBy { it.updatedAtEpochMs } }
        replaceSenderRules(merged)
        return (merged.size - current.size).coerceAtLeast(0)
    }

    fun mergeRemindersBatch(batch: List<ReminderRecord>): Int {
        if (batch.isEmpty()) return 0
        val current = currentReminders()
        val existingIds = current.map { it.id }.toHashSet()
        val newItems = batch.filter { it.id !in existingIds }
        if (newItems.isNotEmpty()) {
            replaceReminders(current + newItems)
        }
        return newItems.size
    }

    fun mergeFinanceBatch(batch: List<FinanceTransactionRecord>): Int {
        if (batch.isEmpty()) return 0
        val current = currentFinanceTransactions()
        val existingIds = current.map { it.id }.toHashSet()
        val newItems = batch.filter { it.id !in existingIds }
        if (newItems.isNotEmpty()) {
            replaceFinanceTransactions(current + newItems)
        }
        return newItems.size
    }
}

private fun enrichSmsMetadata(existing: SmsMessageRecord, incoming: SmsMessageRecord): SmsMessageRecord {
    return existing.copy(
        isStarred = existing.isStarred || incoming.isStarred,
        category = if (existing.category == "Personal" && incoming.category != "Personal") {
            incoming.category
        } else {
            existing.category
        },
        labels = (existing.labels + incoming.labels).distinct(),
    )
}

private fun enrichMmsMetadata(existing: MmsMessageRecord, incoming: MmsMessageRecord): MmsMessageRecord {
    return existing.copy(
        isStarred = existing.isStarred || incoming.isStarred,
        category = if (existing.category == "Personal" && incoming.category != "Personal") {
            incoming.category
        } else {
            existing.category
        },
        labels = (existing.labels + incoming.labels).distinct(),
    )
}

class InMemorySmsRestoreStore(
    initialMessages: List<SmsMessageRecord> = emptyList(),
    initialMmsMessages: List<MmsMessageRecord> = emptyList(),
    initialRules: List<SenderRuleRecord> = emptyList(),
    initialReminders: List<ReminderRecord> = emptyList(),
    initialFinance: List<FinanceTransactionRecord> = emptyList(),
    private val retainPartBytesInMemory: Boolean = true,
) : SmsRestoreStore {
    private val messages = initialMessages.toMutableList()
    private val smsIndexByFingerprint = HashMap<String, Int>(initialMessages.size)
    private val smsIndexBySlot = HashMap<String, Int>(initialMessages.size)

    private val mmsMessages = initialMmsMessages.toMutableList()
    private val mmsIndexByFingerprint = HashMap<String, Int>(initialMmsMessages.size)
    private val mmsIndexBySlot = HashMap<String, Int>(initialMmsMessages.size)

    private val partBytes = LinkedHashMap<String, ByteArray>()
    private val partDigests = LinkedHashMap<String, Pair<Long, String>>()
    private val rules = initialRules.toMutableList()
    private val reminders = initialReminders.toMutableList()
    private val finance = initialFinance.toMutableList()
    private val settings = LinkedHashMap<String, String>()

    init {
        rebuildSmsIndexes()
        rebuildMmsIndexes()
    }

    override fun currentMessages(): List<SmsMessageRecord> = messages.toList()
    override fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        this.messages.clear()
        this.messages.addAll(messages)
        rebuildSmsIndexes()
    }

    override fun currentMmsMessages(): List<MmsMessageRecord> = mmsMessages.toList()
    override fun replaceAllMmsMessages(messages: List<MmsMessageRecord>) {
        this.mmsMessages.clear()
        this.mmsMessages.addAll(messages)
        rebuildMmsIndexes()
    }

    fun storedPartBytes(partId: String): ByteArray? = partBytes[partId]?.copyOf()
    fun storedPartDigest(partId: String): Pair<Long, String>? = partDigests[partId]
    fun currentSettings(): Map<String, String> = settings.toMap()

    override fun restoreSettings(settings: Map<String, String>) {
        this.settings.putAll(settings)
    }

    override fun storeMmsPartPayload(partId: String, contentStream: InputStream): Long {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(StreamingBackupArchiveFormat.PART_IO_BUFFER_BYTES)
        val out = if (retainPartBytesInMemory) java.io.ByteArrayOutputStream() else null
        var total = 0L
        while (true) {
            val read = contentStream.read(buffer)
            if (read < 0) break
            if (read > 0) {
                digest.update(buffer, 0, read)
                out?.write(buffer, 0, read)
                total += read
            }
        }
        val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
        partDigests[partId] = total to shaHex
        if (out != null) {
            partBytes[partId] = out.toByteArray()
        }
        return total
    }

    override fun countSmsConflicts(batch: List<SmsMessageRecord>): Int {
        var conflicts = 0
        for (incoming in batch) {
            val fp = MessageDeduplicator.messageFingerprint(incoming)
            if (fp !in smsIndexByFingerprint && MessageDeduplicator.slotIdentityKey(incoming) in smsIndexBySlot) {
                conflicts++
            }
        }
        return conflicts
    }

    override fun mergeSmsBatch(
        batch: List<SmsMessageRecord>,
        conflictPolicy: ConflictResolutionPolicy,
    ): BatchMergeCounts {
        var inserted = 0
        var duplicatesSkipped = 0
        var conflictsPreserved = 0
        var conflictsOverwritten = 0

        for (incoming in batch) {
            val fp = MessageDeduplicator.messageFingerprint(incoming)
            val existingIdx = smsIndexByFingerprint[fp]
            if (existingIdx != null) {
                duplicatesSkipped++
                val exactExisting = messages[existingIdx]
                val enriched = enrichSmsMetadata(exactExisting, incoming)
                if (enriched != exactExisting) {
                    messages[existingIdx] = enriched
                }
                continue
            }

            val slotKey = MessageDeduplicator.slotIdentityKey(incoming)
            val conflictIdx = smsIndexBySlot[slotKey]
            if (conflictIdx != null) {
                if (conflictPolicy == ConflictResolutionPolicy.OVERWRITE_CONFIRMED) {
                    val prevFp = MessageDeduplicator.messageFingerprint(messages[conflictIdx])
                    smsIndexByFingerprint.remove(prevFp)
                    messages[conflictIdx] = incoming
                    smsIndexByFingerprint[fp] = conflictIdx
                    conflictsOverwritten++
                } else {
                    conflictsPreserved++
                }
                continue
            }

            val newIdx = messages.size
            messages.add(incoming)
            smsIndexByFingerprint[fp] = newIdx
            smsIndexBySlot[slotKey] = newIdx
            inserted++
        }

        return BatchMergeCounts(
            inserted = inserted,
            duplicatesSkipped = duplicatesSkipped,
            conflictsPreserved = conflictsPreserved,
            conflictsOverwritten = conflictsOverwritten,
        )
    }

    override fun countMmsConflicts(batch: List<MmsMessageRecord>): Int {
        var conflicts = 0
        for (incoming in batch) {
            val fp = MessageDeduplicator.mmsFingerprint(incoming)
            val slot = MessageDeduplicator.mmsSlotIdentityKey(incoming)
            if (fp !in mmsIndexByFingerprint && slot != null && slot in mmsIndexBySlot) {
                conflicts++
            }
        }
        return conflicts
    }

    override fun mergeMmsBatch(
        batch: List<MmsMessageRecord>,
        conflictPolicy: ConflictResolutionPolicy,
    ): BatchMergeCounts {
        var inserted = 0
        var duplicatesSkipped = 0
        var conflictsPreserved = 0
        var conflictsOverwritten = 0

        for (incoming in batch) {
            val fp = MessageDeduplicator.mmsFingerprint(incoming)
            val existingIdx = mmsIndexByFingerprint[fp]
            if (existingIdx != null) {
                duplicatesSkipped++
                val exactExisting = mmsMessages[existingIdx]
                val enriched = enrichMmsMetadata(exactExisting, incoming)
                if (enriched != exactExisting) {
                    mmsMessages[existingIdx] = enriched
                }
                continue
            }

            val slotKey = MessageDeduplicator.mmsSlotIdentityKey(incoming)
            val conflictIdx = slotKey?.let { mmsIndexBySlot[it] }
            if (conflictIdx != null) {
                if (conflictPolicy == ConflictResolutionPolicy.OVERWRITE_CONFIRMED) {
                    val prevFp = MessageDeduplicator.mmsFingerprint(mmsMessages[conflictIdx])
                    mmsIndexByFingerprint.remove(prevFp)
                    mmsMessages[conflictIdx] = incoming
                    mmsIndexByFingerprint[fp] = conflictIdx
                    conflictsOverwritten++
                } else {
                    conflictsPreserved++
                }
                continue
            }

            val newIdx = mmsMessages.size
            mmsMessages.add(incoming)
            mmsIndexByFingerprint[fp] = newIdx
            if (slotKey != null) mmsIndexBySlot[slotKey] = newIdx
            inserted++
        }

        return BatchMergeCounts(
            inserted = inserted,
            duplicatesSkipped = duplicatesSkipped,
            conflictsPreserved = conflictsPreserved,
            conflictsOverwritten = conflictsOverwritten,
        )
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

    private fun rebuildSmsIndexes() {
        smsIndexByFingerprint.clear()
        smsIndexBySlot.clear()
        messages.forEachIndexed { idx, record ->
            smsIndexByFingerprint[MessageDeduplicator.messageFingerprint(record)] = idx
            smsIndexBySlot[MessageDeduplicator.slotIdentityKey(record)] = idx
        }
    }

    private fun rebuildMmsIndexes() {
        mmsIndexByFingerprint.clear()
        mmsIndexBySlot.clear()
        mmsMessages.forEachIndexed { idx, record ->
            mmsIndexByFingerprint[MessageDeduplicator.mmsFingerprint(record)] = idx
            MessageDeduplicator.mmsSlotIdentityKey(record)?.let { mmsIndexBySlot[it] = idx }
        }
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

    /**
     * Computes deterministic canonical MMS restore fingerprint (`restore-fingerprint:v2:mms`)
     * matching `docs/BACKUP_AND_RESTORE.md`.
     */
    fun mmsFingerprint(record: MmsMessageRecord): String {
        val orderedParts = record.parts
            .sortedBy { it.seq }
            .map { part ->
                MmsPartDigest(
                    contentType = part.contentType,
                    payloadSha256Hex = part.payloadSha256Hex,
                    fileName = part.fileName,
                    byteSize = part.byteSize,
                )
            }
        val addressRoles = record.addresses.map { addr ->
            MmsAddressRole(type = addr.type, address = addr.address)
        }
        return fingerprinter.fingerprintMms(
            MmsFingerprintInput(
                messageId = record.messageId,
                transactionId = record.transactionId,
                timestamp = EpochMillis(record.timestampEpochMs),
                messageBox = record.messageBox,
                subject = record.subject,
                addresses = addressRoles,
                parts = orderedParts,
            ),
        ).value
    }

    fun slotIdentityKey(record: SmsMessageRecord): String {
        val messageType = resolvedMessageType(record)
        return "slot:${normalizeAddress(record.address)}|${record.timestampEpochMs}|$messageType"
    }

    fun mmsSlotIdentityKey(record: MmsMessageRecord): String? {
        val providerId = record.providerMessageId
        return if (providerId != null) {
            "mms-provider:$providerId"
        } else {
            null
        }
    }

    fun normalizeAddress(rawAddress: String): String = addressNormalizer.normalize(rawAddress)
}

class BackupRestoreManager(
    private val store: SmsRestoreStore,
    private val logger: PrivacySafeLogger,
    private val streamingEngine: StreamingBackupEngine = StreamingBackupEngine(DualSlotEnvelopeManager()),
    private val stagingDirectory: File = defaultStagingDir(),
    private val batchSize: Int = StreamingBackupArchiveFormat.DEFAULT_BATCH_SIZE,
) {
    /**
     * Verifies and restores a `.psmsbak` archive from a streaming [BackupArtifactStore] by
     * dispatching on the 8-byte magic header:
     * - `PSMSBK01`: authenticated streaming decrypt to staging file + bounded-batch ZIP/NDJSON merge.
     * - `PSMSBAK1`: read-only legacy adapter (`PsmsbakArchiveCodec.decryptAndVerify`).
     */
    fun restoreFromStore(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
        stagingDirOverride: File = stagingDirectory,
    ): RestoreOutcome {
        if (!store.canWriteSmsToDevice()) {
            logger.warn(event = "restore_blocked_not_default_role")
            return RestoreOutcome.RoleRequired()
        }

        val magic = readMagicHeader(sourceStore)
        return when {
            magic.contentEquals(BackupEnvelopeHeader.MAGIC_BYTES) -> {
                restorePsmsbk01Stream(
                    sourceStore = sourceStore,
                    credential = credential,
                    conflictPolicy = conflictPolicy,
                    stagingDir = stagingDirOverride,
                )
            }
            magic.contentEquals(PsmsbakArchiveCodec.MAGIC_BYTES) -> {
                restoreLegacyPsmsbak1(
                    sourceStore = sourceStore,
                    credential = credential,
                    conflictPolicy = conflictPolicy,
                )
            }
            else -> throw GeneralSecurityException("Unsupported .psmsbak archive magic header")
        }
    }

    /**
     * Convenience wrapper over [restoreFromStore] for callers holding an in-memory archive buffer.
     */
    fun restoreFromArchiveBytes(
        archiveBytes: ByteArray,
        credential: BackupUnlockCredential,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
    ): RestoreOutcome {
        val memoryStore = object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF
            override fun openOutputStream(): OutputStream =
                throw UnsupportedOperationException("In-memory restore store is read-only")
            override fun openInputStream(): InputStream = ByteArrayInputStream(archiveBytes)
        }
        return restoreFromStore(
            sourceStore = memoryStore,
            credential = credential,
            conflictPolicy = conflictPolicy,
        )
    }

    private fun restorePsmsbk01Stream(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
        conflictPolicy: ConflictResolutionPolicy,
        stagingDir: File,
    ): RestoreOutcome {
        var precheckedSha256Hex: String? = null
        // Pass 1 (optional): Pre-write conflict detection with zero plaintext written to disk.
        if (conflictPolicy == ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION) {
            val confirmationNeeded = streamingEngine.restoreBackup(
                sourceStore = sourceStore,
                credential = toStreamingCredential(credential),
                stagingDirectory = stagingDir,
            ) { verifiedStream, metadata ->
                precheckedSha256Hex = metadata.plaintextSha256Hex
                var totalMessages = 0
                var conflictingCount = 0
                StreamingBackupArchiveReader.readStream(
                    inputStream = verifiedStream,
                    batchSize = batchSize,
                    visitor = object : StreamingArchiveVisitor {
                        override fun onSmsBatch(batch: List<SmsMessageRecord>) {
                            totalMessages += batch.size
                            conflictingCount += store.countSmsConflicts(batch)
                        }

                        override fun onMmsBatch(batch: List<MmsMessageRecord>) {
                            totalMessages += batch.size
                            conflictingCount += store.countMmsConflicts(batch)
                        }
                    },
                )
                if (conflictingCount > 0) {
                    logger.warn(
                        event = "restore_confirmation_required",
                        attributes = mapOf("archiveCount" to totalMessages.toString()),
                    )
                    RestoreOutcome.ConfirmationRequired(
                        conflictingMessageCount = conflictingCount,
                        totalArchiveMessages = totalMessages,
                        verifiedPayloadSha256 = metadata.plaintextSha256Hex,
                    )
                } else {
                    null
                }
            }
            if (confirmationNeeded != null) {
                return confirmationNeeded
            }
        }

        // Pass 2: Zero-disk-plaintext streaming merge of SMS, MMS, rules, reminders, finance, settings, and MMS parts.
        return streamingEngine.restoreBackup(
            sourceStore = sourceStore,
            credential = toStreamingCredential(credential),
            stagingDirectory = stagingDir,
            expectedPlaintextSha256Hex = precheckedSha256Hex,
        ) { verifiedStream, metadata ->
            var schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION
            var totalSmsInArchive = 0
            var totalMmsInArchive = 0
            var smsInserted = 0
            var smsDuplicatesSkipped = 0
            var conflictsPreserved = 0
            var conflictsOverwritten = 0
            var mmsInserted = 0
            var mmsDuplicatesSkipped = 0
            var mmsPartsRestored = 0
            var rulesMerged = 0
            var remindersMerged = 0
            var financeMerged = 0

            StreamingBackupArchiveReader.readStream(
                inputStream = verifiedStream,
                batchSize = batchSize,
                visitor = object : StreamingArchiveVisitor {
                    override fun onManifest(manifest: BackupArchiveManifest) {
                        schemaVersion = manifest.schemaVersion
                    }

                    override fun onSmsBatch(batch: List<SmsMessageRecord>) {
                        totalSmsInArchive += batch.size
                        val counts = store.mergeSmsBatch(batch, conflictPolicy)
                        smsInserted += counts.inserted
                        smsDuplicatesSkipped += counts.duplicatesSkipped
                        conflictsPreserved += counts.conflictsPreserved
                        conflictsOverwritten += counts.conflictsOverwritten
                    }

                    override fun onMmsBatch(batch: List<MmsMessageRecord>) {
                        totalMmsInArchive += batch.size
                        val counts = store.mergeMmsBatch(batch, conflictPolicy)
                        mmsInserted += counts.inserted
                        mmsDuplicatesSkipped += counts.duplicatesSkipped
                        conflictsPreserved += counts.conflictsPreserved
                        conflictsOverwritten += counts.conflictsOverwritten
                    }

                    override fun onSenderRulesBatch(batch: List<SenderRuleRecord>) {
                        rulesMerged += store.mergeSenderRulesBatch(batch)
                    }

                    override fun onRemindersBatch(batch: List<ReminderRecord>) {
                        remindersMerged += store.mergeRemindersBatch(batch)
                    }

                    override fun onFinanceBatch(batch: List<FinanceTransactionRecord>) {
                        financeMerged += store.mergeFinanceBatch(batch)
                    }

                    override fun onSettingsBatch(batch: List<BackupSettingRecord>) {
                        if (batch.isNotEmpty()) {
                            store.restoreSettings(batch.associate { it.key to it.value })
                        }
                    }

                    override fun onMmsPart(partId: String, contentStream: InputStream) {
                        store.storeMmsPartPayload(partId, contentStream)
                        mmsPartsRestored++
                    }
                },
            )

            logger.info(
                event = "restore_completed",
                attributes = mapOf(
                    "insertedCount" to smsInserted.toString(),
                    "mmsInsertedCount" to mmsInserted.toString(),
                    "mmsPartsRestored" to mmsPartsRestored.toString(),
                    "duplicatesSkipped" to smsDuplicatesSkipped.toString(),
                    "schemaVersion" to schemaVersion.toString(),
                    "format" to BackupEnvelopeHeader.MAGIC_STRING,
                ),
            )

            RestoreOutcome.Completed(
                RestoreSummary(
                    totalInArchive = totalSmsInArchive + totalMmsInArchive,
                    messagesInserted = smsInserted,
                    duplicatesSkipped = smsDuplicatesSkipped,
                    conflictsPreserved = conflictsPreserved,
                    conflictsOverwritten = conflictsOverwritten,
                    rulesMerged = rulesMerged,
                    remindersMerged = remindersMerged,
                    financeRecordsMerged = financeMerged,
                    verifiedPayloadSha256 = metadata.plaintextSha256Hex,
                    mmsInserted = mmsInserted,
                    mmsDuplicatesSkipped = mmsDuplicatesSkipped,
                    mmsPartsRestored = mmsPartsRestored,
                ),
            )
        }
    }

    private fun restoreLegacyPsmsbak1(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
        conflictPolicy: ConflictResolutionPolicy,
    ): RestoreOutcome {
        val archiveBytes = sourceStore.openInputStream().use { it.readBytes() }
        val verified = PsmsbakArchiveCodec.decryptAndVerify(archiveBytes, credential)
        val payload = verified.payload

        if (conflictPolicy == ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION) {
            val smsConflicts = store.countSmsConflicts(payload.messages)
            val mmsConflicts = store.countMmsConflicts(payload.mmsMessages)
            val totalConflicts = smsConflicts + mmsConflicts
            if (totalConflicts > 0) {
                logger.warn(
                    event = "restore_confirmation_required",
                    attributes = mapOf("archiveCount" to (payload.messages.size + payload.mmsMessages.size).toString()),
                )
                return RestoreOutcome.ConfirmationRequired(
                    conflictingMessageCount = totalConflicts,
                    totalArchiveMessages = payload.messages.size + payload.mmsMessages.size,
                    verifiedPayloadSha256 = verified.header.payloadSha256Hex,
                )
            }
        }

        val smsCounts = store.mergeSmsBatch(payload.messages, conflictPolicy)
        val mmsCounts = store.mergeMmsBatch(payload.mmsMessages, conflictPolicy)
        val rulesMerged = store.mergeSenderRulesBatch(payload.senderRules)
        val remindersMerged = store.mergeRemindersBatch(payload.reminders)
        val financeMerged = store.mergeFinanceBatch(payload.financeTransactions)
        if (payload.settings.isNotEmpty()) {
            store.restoreSettings(payload.settings)
        }

        logger.info(
            event = "restore_completed",
            attributes = mapOf(
                "insertedCount" to smsCounts.inserted.toString(),
                "duplicatesSkipped" to smsCounts.duplicatesSkipped.toString(),
                "schemaVersion" to payload.schemaVersion.toString(),
                "format" to "PSMSBAK1",
            ),
        )

        return RestoreOutcome.Completed(
            RestoreSummary(
                totalInArchive = payload.messages.size + payload.mmsMessages.size,
                messagesInserted = smsCounts.inserted,
                duplicatesSkipped = smsCounts.duplicatesSkipped,
                conflictsPreserved = smsCounts.conflictsPreserved + mmsCounts.conflictsPreserved,
                conflictsOverwritten = smsCounts.conflictsOverwritten + mmsCounts.conflictsOverwritten,
                rulesMerged = rulesMerged,
                remindersMerged = remindersMerged,
                financeRecordsMerged = financeMerged,
                verifiedPayloadSha256 = verified.header.payloadSha256Hex,
                mmsInserted = mmsCounts.inserted,
                mmsDuplicatesSkipped = mmsCounts.duplicatesSkipped,
                mmsPartsRestored = 0,
            ),
        )
    }

    private fun readMagicHeader(sourceStore: BackupArtifactStore): ByteArray {
        val magic = ByteArray(MAGIC_LENGTH)
        sourceStore.openInputStream().use { input ->
            var offset = 0
            while (offset < MAGIC_LENGTH) {
                val read = input.read(magic, offset, MAGIC_LENGTH - offset)
                if (read < 0) {
                    throw GeneralSecurityException("Truncated .psmsbak archive header")
                }
                offset += read
            }
        }
        return magic
    }

    private fun toStreamingCredential(credential: BackupUnlockCredential): StreamingUnlockCredential =
        when (credential) {
            is BackupUnlockCredential.Passphrase -> StreamingUnlockCredential.Passphrase(credential.value.copyOf())
            is BackupUnlockCredential.RecoveryKey -> StreamingUnlockCredential.PrintableRecoveryKey(credential.formattedKey)
        }

    companion object {
        private const val MAGIC_LENGTH = 8

        private fun defaultStagingDir(): File =
            File(System.getProperty("java.io.tmpdir", "/tmp"), "privatesms-restore-staging")
    }
}
