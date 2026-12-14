package com.mysmsapp.privatesms.feature.backup.restore

import android.provider.Telephony
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.MmsFingerprintInput
import com.mysmsapp.privatesms.feature.backup.MmsPartDigest
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.PartPayloadHasher
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import com.mysmsapp.privatesms.feature.backup.SenderAddressNormalizer
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.util.UUID
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

/**
 * Abstraction for resolving encrypted sidecar MMS blobs (`blobs/<sha256>.psmsblob`) during restore.
 */
interface SidecarBlobSource {
    fun blobExists(sha256Hex: String): Boolean

    fun openBlobInputStream(sha256Hex: String): InputStream
}

class SafSidecarBlobSource(
    private val safStorage: SafBackupStorage,
    private val treeUri: String,
) : SidecarBlobSource {
    override fun blobExists(sha256Hex: String): Boolean = safStorage.blobExists(treeUri, sha256Hex)

    override fun openBlobInputStream(sha256Hex: String): InputStream = safStorage.openBlobStream(treeUri, sha256Hex)
}

data class SmsBatchMergeStats(
    val inserted: Int = 0,
    val duplicatesSkipped: Int = 0,
    val conflictsPreserved: Int = 0,
    val conflictsOverwritten: Int = 0,
)

/**
 * Scoped restore session opened once per restore run to reuse local SMS indices across
 * emptiness checks, Pass 1 conflict scanning, and Pass 2 batched merges.
 */
interface SmsRestoreSession : AutoCloseable {
    fun isSmsStoreEmpty(): Boolean

    fun hasSmsConflict(record: SmsMessageRecord): Boolean

    fun mergeSmsBatch(
        batch: List<SmsMessageRecord>,
        conflictPolicy: ConflictResolutionPolicy,
    ): SmsBatchMergeStats

    override fun close() = Unit
}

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

    fun isSmsStoreEmpty(): Boolean = currentMessages().isEmpty()

    fun canWriteSmsToDevice(): Boolean = true

    fun beginRestoreSession() = Unit

    fun endRestoreSession() = Unit

    fun openSmsRestoreSession(): SmsRestoreSession {
        beginRestoreSession()
        return object : SmsRestoreSession {
            override fun isSmsStoreEmpty(): Boolean = this@SmsRestoreStore.isSmsStoreEmpty()

            override fun hasSmsConflict(record: SmsMessageRecord): Boolean = this@SmsRestoreStore.hasSmsConflict(record)

            override fun mergeSmsBatch(
                batch: List<SmsMessageRecord>,
                conflictPolicy: ConflictResolutionPolicy,
            ): SmsBatchMergeStats = this@SmsRestoreStore.mergeSmsBatch(batch, conflictPolicy)

            override fun close() {
                endRestoreSession()
            }
        }
    }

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
                    existingByFingerprint.remove(MessageDeduplicator.messageFingerprint(conflictingExisting))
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
}

private object NullOutputStream : OutputStream() {
    override fun write(b: Int) = Unit

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) = Unit
}

class InMemorySmsRestoreStore(
    initialMessages: List<SmsMessageRecord> = emptyList(),
    initialRules: List<SenderRuleRecord> = emptyList(),
    initialReminders: List<ReminderRecord> = emptyList(),
    initialFinance: List<FinanceTransactionRecord> = emptyList(),
    initialMmsMessages: List<MmsMessageRecord> = emptyList(),
) : SmsRestoreStore {
    private val messages = initialMessages.toMutableList()
    private val mmsMessages = initialMmsMessages.toMutableList()
    private val rules = initialRules.toMutableList()
    private val reminders = initialReminders.toMutableList()
    private val finance = initialFinance.toMutableList()
    private val attachments = LinkedHashMap<String, ByteArray>()

    override fun currentMessages(): List<SmsMessageRecord> = messages.toList()

    override fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        this.messages.clear()
        this.messages.addAll(messages)
    }

    override fun currentMmsMessages(): List<MmsMessageRecord> = mmsMessages.toList()

    override fun replaceAllMmsMessages(messages: List<MmsMessageRecord>) {
        this.mmsMessages.clear()
        this.mmsMessages.addAll(messages)
    }

    override fun writeRestoredAttachment(
        sha256Hex: String,
        contentType: String,
        fileName: String,
        writer: (OutputStream) -> Long,
    ): Long {
        val out = ByteArrayOutputStream()
        val bytesWritten = writer(out)
        attachments[sha256Hex.lowercase()] = out.toByteArray()
        return bytesWritten
    }

    fun restoredAttachmentBytes(sha256Hex: String): ByteArray? = attachments[sha256Hex.lowercase()]

    fun restoredAttachmentShas(): Set<String> = attachments.keys.toSet()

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
}

sealed interface RestoreOutcome {
    data class Completed(
        val summary: RestoreSummary,
    ) : RestoreOutcome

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

class BackupRestoreManager(
    private val store: SmsRestoreStore,
    private val logger: PrivacySafeLogger,
    private val streamingEngine: StreamingBackupEngine = StreamingBackupEngine(),
) {
    /**
     * Verifies and restores a `.psmsbak` archive (from SAF or browser download) via magic-header
     * dispatch, supporting both streaming `PSMSBK01` (+ sidecar `blobs/` folder) and legacy
     * `PSMSBAK1` archives.
     */
    fun restoreFromArchiveBytes(
        archiveBytes: ByteArray,
        credential: CoreBackupUnlockCredential,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
        blobSource: SidecarBlobSource? = null,
        stagingDirectory: File? = null,
    ): RestoreOutcome =
        restoreFromStream(
            openArchiveStream = { ByteArrayInputStream(archiveBytes) },
            credential = credential,
            conflictPolicy = conflictPolicy,
            blobSource = blobSource,
            stagingDirectory = stagingDirectory,
        )

    /**
     * Streaming restore entry point with magic-header dispatch (`PSMSBK01` vs legacy `PSMSBAK1`).
     *
     * - For `PSMSBK01`: authenticates 100% of segments via [StreamingBackupEngine.restoreBackup]
     *   before modifying any rows, merges SMS and MMS metadata atomically, and resolves each
     *   referenced sidecar `blobs/<sha256>.psmsblob` file using its per-blob key from the manifest.
     *   If [blobSource] is absent or individual blobs are missing (e.g. user downloaded only the
     *   `.psmsbak` file from `drive.google.com`), degrades gracefully by restoring SMS + MMS text
     *   metadata and returning explicit warnings in [RestoreSummary.warnings].
     * - For legacy `PSMSBAK1`: dispatches to [PsmsbakArchiveCodec.decryptAndVerify].
     */
    fun restoreFromStream(
        openArchiveStream: () -> InputStream,
        credential: CoreBackupUnlockCredential,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
        blobSource: SidecarBlobSource? = null,
        stagingDirectory: File? = null,
    ): RestoreOutcome {
        if (!store.canWriteSmsToDevice()) {
            logger.warn(event = "restore_blocked_not_default_role")
            return RestoreOutcome.RoleRequired()
        }

        val magic = ByteArray(8)
        var readCount = 0
        openArchiveStream().use { input ->
            while (readCount < magic.size) {
                val r = input.read(magic, readCount, magic.size - readCount)
                if (r < 0) break
                readCount += r
            }
        }
        if (readCount < 8) {
            throw GeneralSecurityException("Truncated or invalid .psmsbak archive")
        }

        return when {
            PsmsbakArchiveCodec.hasStreamingMagic(magic) ->
                restoreStreamingPsmsbk01(
                    openArchiveStream = openArchiveStream,
                    credential = credential,
                    conflictPolicy = conflictPolicy,
                    blobSource = blobSource,
                    stagingDirectory = stagingDirectory,
                )
            PsmsbakArchiveCodec.hasLegacyMagic(magic) -> {
                val bytes = openArchiveStream().use { it.readBytes() }
                val verified = PsmsbakArchiveCodec.decryptAndVerify(bytes, credential)
                applyLegacyPayload(
                    payload = verified.payload,
                    verifiedPayloadSha256 = verified.header.payloadSha256Hex,
                    conflictPolicy = conflictPolicy,
                )
            }
            else -> throw GeneralSecurityException("Unrecognized .psmsbak magic header")
        }
    }

    private fun restoreStreamingPsmsbk01(
        openArchiveStream: () -> InputStream,
        credential: CoreBackupUnlockCredential,
        conflictPolicy: ConflictResolutionPolicy,
        blobSource: SidecarBlobSource?,
        stagingDirectory: File?,
    ): RestoreOutcome {
        fun createStreamingCredential(): StreamingUnlockCredential =
            when (credential) {
                is CoreBackupUnlockCredential.Passphrase ->
                    StreamingUnlockCredential.Passphrase(credential.value.copyOf())
                is CoreBackupUnlockCredential.RecoveryKey ->
                    StreamingUnlockCredential.PrintableRecoveryKey(credential.formattedKey)
            }

        val effectiveStagingDir =
            stagingDirectory
                ?: File(System.getProperty("java.io.tmpdir"), "privatesms-restore-staging-${UUID.randomUUID()}")
        val createdTempDir = stagingDirectory == null

        val sourceStore =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = throw UnsupportedOperationException("Restore store is read-only")

                override fun openInputStream(): InputStream = openArchiveStream()
            }

        try {
            return store.openSmsRestoreSession().use { session ->
                // Scan pass (zero-disk-plaintext): authenticate archive, detect SMS conflicts, and build
                // the compact sidecar blob reference table before applying any mutations.
                var schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION
                var totalSmsInArchive = 0
                var conflictingCount = 0
                val blobTable = LinkedHashMap<String, SidecarBlobReference>()
                val checkConflictsInPass1 =
                    conflictPolicy == ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION &&
                        !session.isSmsStoreEmpty()

                val verifiedPayloadSha256 =
                    streamingEngine.restoreBackup(
                        sourceStore = sourceStore,
                        credential = createStreamingCredential(),
                        stagingDirectory = effectiveStagingDir,
                    ) { verifiedScanStream, scanMetadata ->
                        BackupArchiveNdjsonCodec.forEachRecord(verifiedScanStream) { record ->
                            when (record) {
                                is NdjsonArchiveRecord.Header -> schemaVersion = record.schemaVersion
                                is NdjsonArchiveRecord.Sms -> {
                                    totalSmsInArchive++
                                    if (checkConflictsInPass1 && session.hasSmsConflict(record.record)) {
                                        conflictingCount++
                                    }
                                }
                                is NdjsonArchiveRecord.BlobRef -> {
                                    val sha = record.record.sha256Hex.lowercase()
                                    blobTable[sha] = record.record.copy(sha256Hex = sha)
                                }
                                else -> Unit
                            }
                        }
                        scanMetadata.plaintextSha256Hex
                    }

                if (conflictingCount > 0 &&
                    conflictPolicy == ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION
                ) {
                    logger.warn(
                        event = "restore_confirmation_required",
                        attributes = mapOf("archiveCount" to totalSmsInArchive.toString()),
                    )
                    return@use RestoreOutcome.ConfirmationRequired(
                        conflictingMessageCount = conflictingCount,
                        totalArchiveMessages = totalSmsInArchive,
                        verifiedPayloadSha256 = verifiedPayloadSha256,
                    )
                }

                // Apply pass (zero-disk-plaintext): re-stream verified NDJSON pinned to the scanned SHA-256.
                streamingEngine.restoreBackup(
                    sourceStore = sourceStore,
                    credential = createStreamingCredential(),
                    stagingDirectory = effectiveStagingDir,
                    expectedPlaintextSha256Hex = verifiedPayloadSha256,
                ) { verifiedStream, metadata ->
                    val smsBatch = ArrayList<SmsMessageRecord>(SMS_MERGE_BATCH_SIZE)
                    var insertedCount = 0
                    var duplicatesSkipped = 0
                    var conflictsPreserved = 0
                    var conflictsOverwritten = 0

                    fun flushSmsBatch() {
                        if (smsBatch.isEmpty()) return
                        val stats = session.mergeSmsBatch(smsBatch, conflictPolicy)
                        insertedCount += stats.inserted
                        duplicatesSkipped += stats.duplicatesSkipped
                        conflictsPreserved += stats.conflictsPreserved
                        conflictsOverwritten += stats.conflictsOverwritten
                        smsBatch.clear()
                    }

                    val existingMms = store.currentMmsMessages()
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
                    val warnings = LinkedHashSet<String>()

                    val incomingRules = ArrayList<SenderRuleRecord>()
                    val incomingReminders = ArrayList<ReminderRecord>()
                    val incomingFinance = ArrayList<FinanceTransactionRecord>()

                    BackupArchiveNdjsonCodec.forEachRecord(verifiedStream) { record ->
                        when (record) {
                            is NdjsonArchiveRecord.Sms -> {
                                smsBatch.add(record.record)
                                if (smsBatch.size >= SMS_MERGE_BATCH_SIZE) {
                                    flushSmsBatch()
                                }
                            }
                            is NdjsonArchiveRecord.Mms -> {
                                val incomingMms = record.record
                                mmsInArchive++
                                val mmsFp = MessageDeduplicator.mmsFingerprint(incomingMms)
                                if (mmsFp in existingMmsFingerprints) {
                                    mmsDuplicatesSkipped++
                                } else {
                                    mergedMms.add(incomingMms)
                                    existingMmsFingerprints.add(mmsFp)
                                    mmsInserted++
                                }

                                for (part in incomingMms.parts) {
                                    val blobSha =
                                        part.blobSha256
                                            ?.trim()
                                            ?.lowercase()
                                            ?.takeIf { it.isNotEmpty() }
                                            ?: continue
                                    if (blobSha in restoredAttachmentShas) continue

                                    val blobRef = blobTable[blobSha]
                                    if (blobRef == null) {
                                        missingAttachments++
                                        warnings.add(
                                            "Missing sidecar blob key in manifest for attachment '${part.fileName.ifEmpty {
                                                blobSha
                                            }}'. Restored text metadata only.",
                                        )
                                        continue
                                    }

                                    if (blobSource == null || !blobSource.blobExists(blobSha)) {
                                        missingAttachments++
                                        warnings.add(
                                            "Sidecar blobs/ folder or attachment '${part.fileName.ifEmpty {
                                                blobSha
                                            }}' was not found. Restored SMS and MMS text metadata only; copy the blobs/ folder alongside the .psmsbak file to restore media attachments.",
                                        )
                                        continue
                                    }

                                    val originBackupUuid = UUID.fromString(blobRef.originBackupId)
                                    store.writeRestoredAttachment(
                                        sha256Hex = blobSha,
                                        contentType = part.contentType,
                                        fileName = part.fileName,
                                    ) { decryptedOut ->
                                        blobSource.openBlobInputStream(blobSha).use { encryptedBlobIn ->
                                            SidecarBlobCipher.decryptBlob(
                                                ciphertextInput = encryptedBlobIn,
                                                plaintextOutput = decryptedOut,
                                                keyBase64 = blobRef.keyBase64,
                                                expectedSha256Hex = blobSha,
                                                originBackupId = originBackupUuid,
                                            )
                                        }
                                    }
                                    restoredAttachmentShas.add(blobSha)
                                    attachmentsRestored++
                                }
                            }
                            is NdjsonArchiveRecord.Rule -> incomingRules.add(record.record)
                            is NdjsonArchiveRecord.Reminder -> incomingReminders.add(record.record)
                            is NdjsonArchiveRecord.Finance -> incomingFinance.add(record.record)
                            is NdjsonArchiveRecord.Header,
                            is NdjsonArchiveRecord.BlobRef,
                            -> Unit
                        }
                    }

                    flushSmsBatch()

                    if (mergedMms.isNotEmpty() || existingMms.isNotEmpty()) {
                        mergedMms.sortBy { it.timestampEpochMs }
                        store.replaceAllMmsMessages(mergedMms)
                    }

                    val mergedRules =
                        (store.currentSenderRules() + incomingRules)
                            .groupBy { it.senderPattern }
                            .map { (_, candidates) -> candidates.maxBy { it.updatedAtEpochMs } }
                    val rulesAdded = mergedRules.size - store.currentSenderRules().size
                    store.replaceSenderRules(mergedRules)

                    val existingReminders = store.currentReminders()
                    val existingReminderIds = existingReminders.map { it.id }.toSet()
                    val newReminders = incomingReminders.filter { it.id !in existingReminderIds }
                    if (newReminders.isNotEmpty()) {
                        store.replaceReminders(existingReminders + newReminders)
                    }

                    val existingFinance = store.currentFinanceTransactions()
                    val existingFinanceIds = existingFinance.map { it.id }.toSet()
                    val newFinance = incomingFinance.filter { it.id !in existingFinanceIds }
                    if (newFinance.isNotEmpty()) {
                        store.replaceFinanceTransactions(existingFinance + newFinance)
                    }

                    logger.info(
                        event = "restore_completed",
                        attributes =
                            mapOf(
                                "insertedCount" to insertedCount.toString(),
                                "duplicatesSkipped" to duplicatesSkipped.toString(),
                                "mmsInserted" to mmsInserted.toString(),
                                "attachmentsRestored" to attachmentsRestored.toString(),
                                "missingAttachments" to missingAttachments.toString(),
                                "schemaVersion" to schemaVersion.toString(),
                            ),
                    )

                    RestoreOutcome.Completed(
                        RestoreSummary(
                            totalInArchive = totalSmsInArchive,
                            messagesInserted = insertedCount,
                            duplicatesSkipped = duplicatesSkipped,
                            conflictsPreserved = conflictsPreserved,
                            conflictsOverwritten = conflictsOverwritten,
                            rulesMerged = rulesAdded.coerceAtLeast(0),
                            remindersMerged = newReminders.size,
                            financeRecordsMerged = newFinance.size,
                            verifiedPayloadSha256 = metadata.plaintextSha256Hex,
                            mmsMessagesInArchive = mmsInArchive,
                            mmsMessagesInserted = mmsInserted,
                            mmsDuplicatesSkipped = mmsDuplicatesSkipped,
                            attachmentsRestored = attachmentsRestored,
                            missingAttachments = missingAttachments,
                            warnings = warnings.toList(),
                        ),
                    )
                }
            }
        } finally {
            if (createdTempDir) {
                effectiveStagingDir.deleteRecursively()
            }
        }
    }

    @Suppress("NestedBlockDepth", "LongMethod")
    private fun applyLegacyPayload(
        payload: BackupPayload,
        verifiedPayloadSha256: String,
        conflictPolicy: ConflictResolutionPolicy,
    ): RestoreOutcome {
        return store.openSmsRestoreSession().use { session ->
            val conflictingCount =
                if (
                    conflictPolicy == ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION &&
                    !session.isSmsStoreEmpty()
                ) {
                    payload.messages.count { session.hasSmsConflict(it) }
                } else {
                    0
                }

            if (conflictingCount > 0 &&
                conflictPolicy == ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION
            ) {
                logger.warn(
                    event = "restore_confirmation_required",
                    attributes = mapOf("archiveCount" to payload.messages.size.toString()),
                )
                return@use RestoreOutcome.ConfirmationRequired(
                    conflictingMessageCount = conflictingCount,
                    totalArchiveMessages = payload.messages.size,
                    verifiedPayloadSha256 = verifiedPayloadSha256,
                )
            }

            var insertedCount = 0
            var duplicatesSkipped = 0
            var conflictsPreserved = 0
            var conflictsOverwritten = 0

            for (chunk in payload.messages.chunked(SMS_MERGE_BATCH_SIZE)) {
                val stats = session.mergeSmsBatch(chunk, conflictPolicy)
                insertedCount += stats.inserted
                duplicatesSkipped += stats.duplicatesSkipped
                conflictsPreserved += stats.conflictsPreserved
                conflictsOverwritten += stats.conflictsOverwritten
            }

            val mergedRules =
                (store.currentSenderRules() + payload.senderRules)
                    .groupBy { it.senderPattern }
                    .map { (_, candidates) -> candidates.maxBy { it.updatedAtEpochMs } }
            val rulesAdded = mergedRules.size - store.currentSenderRules().size
            store.replaceSenderRules(mergedRules)

            val existingReminders = store.currentReminders()
            val existingReminderIds = existingReminders.map { it.id }.toSet()
            val newReminders = payload.reminders.filter { it.id !in existingReminderIds }
            if (newReminders.isNotEmpty()) {
                store.replaceReminders(existingReminders + newReminders)
            }

            val existingFinance = store.currentFinanceTransactions()
            val existingFinanceIds = existingFinance.map { it.id }.toSet()
            val newFinance = payload.financeTransactions.filter { it.id !in existingFinanceIds }
            if (newFinance.isNotEmpty()) {
                store.replaceFinanceTransactions(existingFinance + newFinance)
            }

            logger.info(
                event = "restore_completed",
                attributes =
                    mapOf(
                        "insertedCount" to insertedCount.toString(),
                        "duplicatesSkipped" to duplicatesSkipped.toString(),
                        "schemaVersion" to payload.schemaVersion.toString(),
                    ),
            )

            RestoreOutcome.Completed(
                RestoreSummary(
                    totalInArchive = payload.messages.size,
                    messagesInserted = insertedCount,
                    duplicatesSkipped = duplicatesSkipped,
                    conflictsPreserved = conflictsPreserved,
                    conflictsOverwritten = conflictsOverwritten,
                    rulesMerged = rulesAdded.coerceAtLeast(0),
                    remindersMerged = newReminders.size,
                    financeRecordsMerged = newFinance.size,
                    verifiedPayloadSha256 = verifiedPayloadSha256,
                ),
            )
        }
    }

    companion object {
        private const val SMS_MERGE_BATCH_SIZE = 250
    }
}
