package com.mysmsapp.privatesms.feature.backup.restore

import android.provider.Telephony
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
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
import com.mysmsapp.privatesms.core.security.SecretMemory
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
import com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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

/**
 * Scoped restore session opened once per restore run to reuse local SMS indices across
 * emptiness checks, Pass 1 conflict scanning, and Pass 2 batched merges.
 */
interface SmsRestoreSession : AutoCloseable {
    suspend fun isSmsStoreEmpty(): Boolean

    suspend fun hasSmsConflict(record: SmsMessageRecord): Boolean

    suspend fun mergeSmsBatch(
        batch: List<SmsMessageRecord>,
        conflictPolicy: ConflictResolutionPolicy,
    ): SmsBatchMergeStats

    override fun close() = Unit
}

interface SmsRestoreStore {
    suspend fun currentMessages(): List<SmsMessageRecord>

    suspend fun replaceAllMessages(messages: List<SmsMessageRecord>)

    suspend fun currentSenderRules(): List<SenderRuleRecord>

    suspend fun replaceSenderRules(rules: List<SenderRuleRecord>)

    suspend fun currentReminders(): List<ReminderRecord>

    suspend fun replaceReminders(reminders: List<ReminderRecord>)

    suspend fun currentFinanceTransactions(): List<FinanceTransactionRecord>

    suspend fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>)

    suspend fun currentMmsMessages(): List<MmsMessageRecord> = emptyList()

    suspend fun replaceAllMmsMessages(messages: List<MmsMessageRecord>) {}

    suspend fun isSmsStoreEmpty(): Boolean = currentMessages().isEmpty()

    fun canWriteSmsToDevice(): Boolean = true

    fun beginRestoreSession() = Unit

    fun endRestoreSession() = Unit

    fun openSmsRestoreSession(): SmsRestoreSession {
        beginRestoreSession()
        return object : SmsRestoreSession {
            override suspend fun isSmsStoreEmpty(): Boolean = this@SmsRestoreStore.isSmsStoreEmpty()

            override suspend fun hasSmsConflict(record: SmsMessageRecord): Boolean = this@SmsRestoreStore.hasSmsConflict(record)

            override suspend fun mergeSmsBatch(
                batch: List<SmsMessageRecord>,
                conflictPolicy: ConflictResolutionPolicy,
            ): SmsBatchMergeStats = this@SmsRestoreStore.mergeSmsBatch(batch, conflictPolicy)

            override fun close() {
                endRestoreSession()
            }
        }
    }

    suspend fun hasSmsConflict(record: SmsMessageRecord): Boolean {
        val fp = MessageDeduplicator.messageFingerprint(record)
        val existing = currentMessages()
        if (existing.any { MessageDeduplicator.messageFingerprint(it) == fp }) {
            return false
        }
        val slotKey = MessageDeduplicator.slotIdentityKey(record)
        return existing.any { MessageDeduplicator.slotIdentityKey(it) == slotKey }
    }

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

    override suspend fun currentMessages(): List<SmsMessageRecord> = messages.toList()

    override suspend fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        this.messages.clear()
        this.messages.addAll(messages)
    }

    override suspend fun currentMmsMessages(): List<MmsMessageRecord> = mmsMessages.toList()

    override suspend fun replaceAllMmsMessages(messages: List<MmsMessageRecord>) {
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

    override suspend fun currentSenderRules(): List<SenderRuleRecord> = rules.toList()

    override suspend fun replaceSenderRules(rules: List<SenderRuleRecord>) {
        this.rules.clear()
        this.rules.addAll(rules)
    }

    override suspend fun currentReminders(): List<ReminderRecord> = reminders.toList()

    override suspend fun replaceReminders(reminders: List<ReminderRecord>) {
        this.reminders.clear()
        this.reminders.addAll(reminders)
    }

    override suspend fun currentFinanceTransactions(): List<FinanceTransactionRecord> = finance.toList()

    override suspend fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) {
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
    private val dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
) {
    /**
     * Test convenience wrapper that delegates to the suspending [restoreFromArchiveStream] implementation.
     */
    @Suppress("LongParameterList")
    fun restoreFromArchiveBytes(
        archiveBytes: ByteArray,
        credential: CoreBackupUnlockCredential,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
        blobSource: SidecarBlobSource? = null,
        stagingDirectory: File? = null,
        expectedPlaintextSha256Hex: String? = null,
    ): RestoreOutcome =
        runBlocking {
            restoreFromArchiveStream(
                openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                credential = credential,
                conflictPolicy = conflictPolicy,
                blobSource = blobSource,
                stagingDirectory = stagingDirectory,
                expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
            )
        }

    /**
     * Blocking convenience wrapper for synchronous callers/tests; delegates to [restoreFromArchiveStream].
     */
    @Suppress("LongParameterList")
    fun restoreFromStream(
        openArchiveStream: () -> InputStream,
        credential: CoreBackupUnlockCredential,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
        blobSource: SidecarBlobSource? = null,
        stagingDirectory: File? = null,
        expectedPlaintextSha256Hex: String? = null,
    ): RestoreOutcome =
        runBlocking {
            restoreFromArchiveStream(
                openArchiveStream = openArchiveStream,
                credential = credential,
                conflictPolicy = conflictPolicy,
                blobSource = blobSource,
                stagingDirectory = stagingDirectory,
                expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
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
        openArchiveStream: () -> InputStream,
        credential: CoreBackupUnlockCredential,
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
        blobSource: SidecarBlobSource? = null,
        stagingDirectory: File? = null,
        expectedPlaintextSha256Hex: String? = null,
    ): RestoreOutcome =
        withContext(dispatcherProvider.io) {
            if (!store.canWriteSmsToDevice()) {
                logger.warn(event = "restore_blocked_not_default_role")
                return@withContext RestoreOutcome.RoleRequired()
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

            when {
                PsmsbakArchiveCodec.hasStreamingMagic(magic) ->
                    restoreStreamingPsmsbk01(
                        StreamingRestoreRequest(
                            openArchiveStream = openArchiveStream,
                            credential = credential,
                            conflictPolicy = conflictPolicy,
                            blobSource = blobSource,
                            stagingDirectory = stagingDirectory,
                            expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
                        ),
                    )
                PsmsbakArchiveCodec.hasLegacyMagic(magic) -> {
                    val bytes = openArchiveStream().use { it.readBytes() }
                    val verified = PsmsbakArchiveCodec.decryptAndVerify(bytes, credential)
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
                    applyLegacyPayload(
                        payload = verified.payload,
                        verifiedPayloadSha256 = verified.header.payloadSha256Hex,
                        conflictPolicy = conflictPolicy,
                    )
                }
                else -> throw GeneralSecurityException("Unrecognized .psmsbak magic header")
            }
        }

    private data class StreamingRestoreRequest(
        val openArchiveStream: () -> InputStream,
        val credential: CoreBackupUnlockCredential,
        val conflictPolicy: ConflictResolutionPolicy,
        val blobSource: SidecarBlobSource?,
        val stagingDirectory: File?,
        val expectedPlaintextSha256Hex: String?,
    )

    private data class StreamingScanResult(
        val schemaVersion: Int,
        val totalSmsInArchive: Int,
        val conflictingCount: Int,
        val blobTable: Map<String, SidecarBlobReference>,
        val verifiedPayloadSha256: String,
    )

    private suspend fun restoreStreamingPsmsbk01(request: StreamingRestoreRequest): RestoreOutcome {
        val effectiveStagingDir =
            request.stagingDirectory
                ?: File(System.getProperty("java.io.tmpdir"), "privatesms-restore-staging-${UUID.randomUUID()}")
        val createdTempDir = request.stagingDirectory == null
        val sourceStore =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = throw UnsupportedOperationException("Restore store is read-only")

                override fun openInputStream(): InputStream = request.openArchiveStream()
            }

        try {
            return store.openSmsRestoreSession().use { session ->
                val scan = scanStreamingArchive(request, sourceStore, effectiveStagingDir, session)
                if (scan.conflictingCount > 0 &&
                    request.conflictPolicy == ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION
                ) {
                    logger.warn(
                        event = "restore_confirmation_required",
                        attributes = mapOf("archiveCount" to scan.totalSmsInArchive.toString()),
                    )
                    return@use RestoreOutcome.ConfirmationRequired(
                        conflictingMessageCount = scan.conflictingCount,
                        totalArchiveMessages = scan.totalSmsInArchive,
                        verifiedPayloadSha256 = scan.verifiedPayloadSha256,
                    )
                }
                applyStreamingArchive(request, sourceStore, effectiveStagingDir, session, scan)
            }
        } finally {
            if (createdTempDir) {
                effectiveStagingDir.deleteRecursively()
            }
        }
    }

    private suspend fun scanStreamingArchive(
        request: StreamingRestoreRequest,
        sourceStore: BackupArtifactStore,
        stagingDirectory: File,
        session: SmsRestoreSession,
    ): StreamingScanResult {
        var schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION
        var totalSmsInArchive = 0
        var conflictingCount = 0
        val blobTable = LinkedHashMap<String, SidecarBlobReference>()
        val checkConflictsInPass1 =
            request.conflictPolicy == ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION &&
                !session.isSmsStoreEmpty()

        val verifiedPayloadSha256 =
            streamingEngine.restoreBackupSuspend(
                sourceStore = sourceStore,
                credential = createStreamingCredential(request.credential),
                stagingDirectory = stagingDirectory,
                expectedPlaintextSha256Hex = request.expectedPlaintextSha256Hex,
            ) { verifiedScanStream, scanMetadata ->
                BackupArchiveNdjsonCodec.forEachRecordSuspend(verifiedScanStream) { record ->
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

        return StreamingScanResult(
            schemaVersion = schemaVersion,
            totalSmsInArchive = totalSmsInArchive,
            conflictingCount = conflictingCount,
            blobTable = blobTable,
            verifiedPayloadSha256 = verifiedPayloadSha256,
        )
    }

    private suspend fun applyStreamingArchive(
        request: StreamingRestoreRequest,
        sourceStore: BackupArtifactStore,
        stagingDirectory: File,
        session: SmsRestoreSession,
        scan: StreamingScanResult,
    ): RestoreOutcome.Completed =
        streamingEngine.restoreBackupSuspend(
            sourceStore = sourceStore,
            credential = createStreamingCredential(request.credential),
            stagingDirectory = stagingDirectory,
            expectedPlaintextSha256Hex = scan.verifiedPayloadSha256,
        ) { verifiedStream, metadata ->
            val acc = StreamingApplyAccumulator(store.currentMmsMessages(), SMS_MERGE_BATCH_SIZE)
            BackupArchiveNdjsonCodec.forEachRecordSuspend(verifiedStream) { record ->
                processStreamingRecord(record, acc, request, session, scan.blobTable)
            }
            flushStreamingSmsBatch(acc, session, request.conflictPolicy)

            if (acc.mergedMms.isNotEmpty() || acc.existingMmsCount > 0) {
                acc.mergedMms.sortBy { it.timestampEpochMs }
                store.replaceAllMmsMessages(acc.mergedMms)
            }

            val auxCounts = mergeAuxiliaryRecords(store, acc.incomingRules, acc.incomingReminders, acc.incomingFinance)
            logger.info(
                event = "restore_completed",
                attributes =
                    mapOf(
                        "insertedCount" to acc.insertedCount.toString(),
                        "duplicatesSkipped" to acc.duplicatesSkipped.toString(),
                        "mmsInserted" to acc.mmsInserted.toString(),
                        "attachmentsRestored" to acc.attachmentsRestored.toString(),
                        "missingAttachments" to acc.missingAttachments.toString(),
                        "schemaVersion" to scan.schemaVersion.toString(),
                    ),
            )

            RestoreOutcome.Completed(
                RestoreSummary(
                    totalInArchive = scan.totalSmsInArchive,
                    messagesInserted = acc.insertedCount,
                    duplicatesSkipped = acc.duplicatesSkipped,
                    conflictsPreserved = acc.conflictsPreserved,
                    conflictsOverwritten = acc.conflictsOverwritten,
                    rulesMerged = auxCounts.rulesAdded,
                    remindersMerged = auxCounts.remindersAdded,
                    financeRecordsMerged = auxCounts.financeAdded,
                    verifiedPayloadSha256 = metadata.plaintextSha256Hex,
                    mmsMessagesInArchive = acc.mmsInArchive,
                    mmsMessagesInserted = acc.mmsInserted,
                    mmsDuplicatesSkipped = acc.mmsDuplicatesSkipped,
                    attachmentsRestored = acc.attachmentsRestored,
                    missingAttachments = acc.missingAttachments,
                    warnings = acc.warnings.toList(),
                ),
            )
        }

    private suspend fun processStreamingRecord(
        record: NdjsonArchiveRecord,
        acc: StreamingApplyAccumulator,
        request: StreamingRestoreRequest,
        session: SmsRestoreSession,
        blobTable: Map<String, SidecarBlobReference>,
    ) {
        when (record) {
            is NdjsonArchiveRecord.Sms -> {
                acc.smsBatch.add(record.record)
                if (acc.smsBatch.size >= SMS_MERGE_BATCH_SIZE) {
                    flushStreamingSmsBatch(acc, session, request.conflictPolicy)
                }
            }
            is NdjsonArchiveRecord.Mms ->
                applyIncomingMmsRecord(
                    incomingMms = record.record,
                    acc = acc,
                    blobTable = blobTable,
                    blobSource = request.blobSource,
                )
            is NdjsonArchiveRecord.Rule -> acc.incomingRules.add(record.record)
            is NdjsonArchiveRecord.Reminder -> acc.incomingReminders.add(record.record)
            is NdjsonArchiveRecord.Finance -> acc.incomingFinance.add(record.record)
            is NdjsonArchiveRecord.Header,
            is NdjsonArchiveRecord.BlobRef,
            -> Unit
        }
    }

    private fun applyIncomingMmsRecord(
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
            restoreAttachmentPart(part, blobSha, acc, blobTable, blobSource)
        }
    }

    private fun restoreAttachmentPart(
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
        if (blobSource == null || !blobSource.blobExists(blobSha)) {
            acc.missingAttachments++
            acc.warnings.add(
                "Sidecar blobs/ folder or attachment '${part.fileName.ifEmpty {
                    blobSha
                }}' was not found. Restored SMS and MMS text metadata only; copy the blobs/ folder alongside the .psmsbak file to restore media attachments.",
            )
            return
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
        acc.restoredAttachmentShas.add(blobSha)
        acc.attachmentsRestored++
    }

    private suspend fun applyLegacyPayload(
        payload: BackupPayload,
        verifiedPayloadSha256: String,
        conflictPolicy: ConflictResolutionPolicy,
    ): RestoreOutcome {
        return store.openSmsRestoreSession().use { session ->
            val conflictingCount = countLegacyConflicts(payload.messages, conflictPolicy, session)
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

            val smsStats = applyLegacySmsBatches(payload.messages, conflictPolicy, session, SMS_MERGE_BATCH_SIZE)
            val auxCounts =
                mergeAuxiliaryRecords(
                    store = store,
                    incomingRules = payload.senderRules,
                    incomingReminders = payload.reminders,
                    incomingFinance = payload.financeTransactions,
                )

            logger.info(
                event = "restore_completed",
                attributes =
                    mapOf(
                        "insertedCount" to smsStats.inserted.toString(),
                        "duplicatesSkipped" to smsStats.duplicatesSkipped.toString(),
                        "schemaVersion" to payload.schemaVersion.toString(),
                    ),
            )

            RestoreOutcome.Completed(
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
    }

    companion object {
        private const val SMS_MERGE_BATCH_SIZE = 250
    }
}

private data class AuxMergeCounts(
    val rulesAdded: Int,
    val remindersAdded: Int,
    val financeAdded: Int,
)

private class StreamingApplyAccumulator(
    existingMms: List<MmsMessageRecord>,
    batchSize: Int,
) {
    val smsBatch = ArrayList<SmsMessageRecord>(batchSize)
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
    val warnings = LinkedHashSet<String>()

    val incomingRules = ArrayList<SenderRuleRecord>()
    val incomingReminders = ArrayList<ReminderRecord>()
    val incomingFinance = ArrayList<FinanceTransactionRecord>()
}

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
    val stats = session.mergeSmsBatch(acc.smsBatch, conflictPolicy)
    acc.insertedCount += stats.inserted
    acc.duplicatesSkipped += stats.duplicatesSkipped
    acc.conflictsPreserved += stats.conflictsPreserved
    acc.conflictsOverwritten += stats.conflictsOverwritten
    acc.smsBatch.clear()
}

private suspend fun mergeAuxiliaryRecords(
    store: SmsRestoreStore,
    incomingRules: List<SenderRuleRecord>,
    incomingReminders: List<ReminderRecord>,
    incomingFinance: List<FinanceTransactionRecord>,
): AuxMergeCounts {
    val existingRules = store.currentSenderRules()
    val mergedRules =
        (existingRules + incomingRules)
            .groupBy { it.senderPattern }
            .map { (_, candidates) -> candidates.maxBy { it.updatedAtEpochMs } }
    val rulesAdded = (mergedRules.size - existingRules.size).coerceAtLeast(0)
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

    return AuxMergeCounts(
        rulesAdded = rulesAdded,
        remindersAdded = newReminders.size,
        financeAdded = newFinance.size,
    )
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
