package com.mysmsapp.privatesms.feature.backup.restore

import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RestoredVaultTrashMmsBatchItem
import com.mysmsapp.privatesms.core.database.RestoredVaultTrashSmsBatchItem
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.MmsInsertSession
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Provider

@Suppress("TooManyFunctions")
internal class PersistentMmsAndVaultRestoreHelper(
    private val databaseProvider: Provider<PrivateSmsDatabase>,
    private val providerGateway: TelephonyProviderGateway?,
    private val attachmentCrypto: TinkStreamingAttachmentCrypto?,
    private val smsRoleController: SmsRoleController,
    private val logger: PrivacySafeLogger,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val originalToRestoredMetaId = HashMap<Long, Long>()
    private var lazyProviderMmsIndex: LazyProviderMmsIndex? = null
    private var existingVaultTrashSmsByKey: MutableMap<String, Long>? = null
    private var existingVaultTrashMmsByKey: MutableMap<String, Long>? = null
    private var sessionActive: Boolean = false
    private var mmsInsertSession: MmsInsertSession? = null

    fun supportsStreamingMms(): Boolean = providerGateway != null

    fun beginSession() {
        runCatching { mmsInsertSession?.close() }
        mmsInsertSession = null
        sessionActive = true
        originalToRestoredMetaId.clear()
        lazyProviderMmsIndex = null
        existingVaultTrashSmsByKey = null
        existingVaultTrashMmsByKey = null
    }

    fun endSession() {
        sessionActive = false
        runCatching { mmsInsertSession?.close() }
        mmsInsertSession = null
        originalToRestoredMetaId.clear()
        lazyProviderMmsIndex = null
        existingVaultTrashSmsByKey = null
        existingVaultTrashMmsByKey = null
    }

    fun findMmsProviderIdByFingerprint(fingerprint: String): Long? {
        val gateway = providerGateway ?: return null
        val index = lazyProviderMmsIndex ?: LazyProviderMmsIndex(gateway).also { lazyProviderMmsIndex = it }
        return index.findProviderIdByFingerprint(fingerprint)
    }

    suspend fun insertRestoredMms(
        record: MmsMessageRecord,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        plaintextAttachmentSource: PlaintextAttachmentSource? = null,
    ): MmsRestoreRecordResult {
        val gateway = providerGateway ?: return MmsRestoreRecordResult()
        if (!smsRoleController.isSmsRoleHeld()) {
            logger.warn(event = "restore_mms_skipped_not_default_role")
            return MmsRestoreRecordResult()
        }
        val mmsIndex = lazyProviderMmsIndex ?: LazyProviderMmsIndex(gateway).also { lazyProviderMmsIndex = it }
        val fp = MessageDeduplicator.mmsFingerprint(record)
        if (mmsIndex.containsDuplicate(record, fp)) {
            return MmsRestoreRecordResult(inserted = false, duplicateSkipped = true)
        }

        val sources =
            MmsAttachmentSources(
                blobTable = blobTable,
                blobSource = blobSource,
                plaintextAttachmentSource = plaintextAttachmentSource,
            )
        val warnings = mutableListOf<String>()
        val (envelope, missingAttachments) =
            buildProviderMmsEnvelopeForRestore(
                record = record,
                blobTable = blobTable,
                blobSource = blobSource,
                warnings = warnings,
                plaintextAttachmentSource = plaintextAttachmentSource,
            )
        val preOpenedStreams = HashMap<Int, java.io.InputStream>()
        var attachmentsRestored = 0
        val inserted =
            try {
                preOpenAttachmentStreams(envelope, blobTable, blobSource, preOpenedStreams)
                val writeBinaryPart: (com.mysmsapp.privatesms.core.model.MmsPartEntry, java.io.OutputStream) -> Unit =
                    { partEntry, outputStream ->
                        if (writeMmsAttachmentPart(partEntry, outputStream, sources, preOpenedStreams)) {
                            attachmentsRestored++
                        }
                    }
                if (sessionActive) {
                    val activeSession =
                        mmsInsertSession
                            ?: gateway.openMmsInsertSession().also { mmsInsertSession = it }
                    activeSession.insertMms(envelope, writeBinaryPart)
                } else {
                    gateway.insertMms(envelope, writeBinaryPart)
                }
            } finally {
                preOpenedStreams.values.forEach { runCatching { it.close() } }
            }
        mmsIndex.recordInserted(fp, inserted.providerId)
        return MmsRestoreRecordResult(
            inserted = true,
            duplicateSkipped = false,
            attachmentsRestored = attachmentsRestored,
            missingAttachments = missingAttachments,
            warnings = warnings,
        )
    }

    private suspend fun preOpenAttachmentStreams(
        envelope: com.mysmsapp.privatesms.core.model.MmsEnvelope,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        preOpenedStreams: MutableMap<Int, java.io.InputStream>,
    ) {
        if (blobSource == null) return
        for (partEntry in envelope.parts) {
            val sha = partEntry.encryptedAttachment?.plaintextSha256 ?: continue
            val blobRef = blobTable[sha] ?: continue
            preOpenedStreams[partEntry.seqOrder] = blobSource.openBlobInputStreamSuspend(blobRef)
        }
    }

    private fun writeMmsAttachmentPart(
        partEntry: com.mysmsapp.privatesms.core.model.MmsPartEntry,
        outputStream: java.io.OutputStream,
        sources: MmsAttachmentSources,
        preOpenedStreams: MutableMap<Int, java.io.InputStream>,
    ): Boolean {
        val sha = partEntry.encryptedAttachment?.plaintextSha256 ?: return false
        val blobRef = sources.blobTable[sha]
        if (blobRef != null) {
            val encryptedIn =
                preOpenedStreams.remove(partEntry.seqOrder)
                    ?: sources.blobSource?.openBlobInputStream(blobRef)
            if (encryptedIn != null) {
                encryptedIn.use { stream ->
                    SidecarBlobCipher.decryptBlob(
                        ciphertextInput = stream,
                        plaintextOutput = outputStream,
                        keyBase64 = blobRef.keyBase64,
                        expectedSha256Hex = sha,
                        originBackupId = UUID.fromString(blobRef.originBackupId),
                    )
                }
                return true
            }
        }
        val plaintextSource = sources.plaintextAttachmentSource
        if (plaintextSource != null && plaintextSource.attachmentExists(sha)) {
            plaintextSource.openAttachmentInputStream(sha).use { stream ->
                stream.copyTo(outputStream, bufferSize = ATTACHMENT_COPY_BUFFER_BYTES)
            }
            return true
        }
        return false
    }

    private data class MmsAttachmentSources(
        val blobTable: Map<String, SidecarBlobReference>,
        val blobSource: SidecarBlobSource?,
        val plaintextAttachmentSource: PlaintextAttachmentSource?,
    )

    suspend fun restoreVaultTrashSms(record: VaultTrashSmsRecord): VaultTrashRestoreItemResult {
        val state = parseHiddenStorageState(record.storageState) ?: return VaultTrashRestoreItemResult()
        val existingByKey = getOrLoadExistingVaultTrashSmsKeys()
        val key = buildVaultTrashSmsDedupKey(state, record.address, record.dateMillis, record.smsType, record.body)
        val existingMetaId = existingByKey[key]
        if (existingMetaId != null) {
            originalToRestoredMetaId[record.originalMessageMetaId] = existingMetaId
            return VaultTrashRestoreItemResult(inserted = false)
        }

        val (meta, envelope) = record.toEntities(state)
        val insertedMetaId = databaseProvider.get().vaultTrashDao().insertRestoredVaultTrashSms(meta, envelope)
        existingByKey[key] = insertedMetaId
        originalToRestoredMetaId[record.originalMessageMetaId] = insertedMetaId
        return VaultTrashRestoreItemResult(
            inserted = true,
            isVault = state == MessageStorageState.VAULT_OWNED,
            isTrash = state == MessageStorageState.TRASH_OWNED,
        )
    }

    @Suppress("TooGenericExceptionCaught")
    suspend fun restoreVaultTrashMms(
        record: VaultTrashMmsRecord,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
    ): VaultTrashRestoreItemResult {
        val state = parseHiddenStorageState(record.storageState) ?: return VaultTrashRestoreItemResult()
        val existingByKey = getOrLoadExistingVaultTrashMmsKeys()
        val key =
            buildVaultTrashMmsDedupKey(
                VaultTrashMmsDedupInput(
                    storageState = state,
                    address = record.address,
                    timestampMillis = record.timestampMillis,
                    msgBox = record.pdu.msgBox,
                    messageIdHeader = record.pdu.messageIdHeader,
                    partDigests = record.parts.map { it.blobSha256 ?: it.textContent.orEmpty() },
                ),
            )
        val existingMetaId = existingByKey[key]
        if (existingMetaId != null) {
            originalToRestoredMetaId[record.originalMessageMetaId] = existingMetaId
            return backfillMissingVaultTrashMmsParts(
                database = databaseProvider.get(),
                attachmentCrypto = attachmentCrypto,
                existingMetaId = existingMetaId,
                blobTable = blobTable,
                blobSource = blobSource,
                ioDispatcher = ioDispatcher,
            )
        }

        val partsResult =
            if (blobSource != null && blobSource.supportsConcurrentDownloads) {
                val shas = record.parts.mapNotNullTo(HashSet()) { it.blobSha256 }
                prefetchSidecarBlobs(shas, blobTable, blobSource, ioDispatcher = ioDispatcher).use { prefetched ->
                    restoreVaultTrashMmsParts(record.parts, blobTable, prefetched, attachmentCrypto, ioDispatcher)
                }
            } else {
                restoreVaultTrashMmsParts(record.parts, blobTable, blobSource, attachmentCrypto, ioDispatcher)
            }
        val (meta, pdu) = record.toMetaAndPduEntities(state)
        val addrs = record.toArchivedAddrEntities()
        val insertedMetaId =
            try {
                databaseProvider.get().vaultTrashDao().insertRestoredVaultTrashMms(meta, pdu, addrs, partsResult.entities)
            } catch (t: Throwable) {
                deleteWrittenTinkAttachments(
                    attachmentCrypto = attachmentCrypto,
                    relativePaths = partsResult.entities.mapNotNull { it.encryptedFileRelativePath },
                )
                throw t
            }
        existingByKey[key] = insertedMetaId
        originalToRestoredMetaId[record.originalMessageMetaId] = insertedMetaId
        return VaultTrashRestoreItemResult(
            inserted = true,
            isVault = state == MessageStorageState.VAULT_OWNED,
            isTrash = state == MessageStorageState.TRASH_OWNED,
            attachmentsRestored = partsResult.attachmentsRestored,
            missingAttachments = partsResult.missingAttachments,
            warnings = partsResult.warnings,
        )
    }

    suspend fun restoreVaultTrashSmsBatch(records: List<VaultTrashSmsRecord>): VaultTrashBatchRestoreResult {
        if (records.isEmpty()) return VaultTrashBatchRestoreResult()
        val existingByKey = getOrLoadExistingVaultTrashSmsKeys()
        val pendingItems = ArrayList<RestoredVaultTrashSmsBatchItem>(records.size)
        val pendingMeta = ArrayList<Triple<VaultTrashSmsRecord, MessageStorageState, String>>(records.size)
        val pendingKeys = HashSet<String>(records.size * 2)

        for (record in records) {
            val state = parseHiddenStorageState(record.storageState) ?: continue
            val key = buildVaultTrashSmsDedupKey(state, record.address, record.dateMillis, record.smsType, record.body)
            val existingMetaId = existingByKey[key]
            if (existingMetaId != null) {
                originalToRestoredMetaId[record.originalMessageMetaId] = existingMetaId
                continue
            }
            if (!pendingKeys.add(key)) continue
            val (meta, envelope) = record.toEntities(state)
            pendingItems.add(RestoredVaultTrashSmsBatchItem(meta = meta, smsEnvelope = envelope))
            pendingMeta.add(Triple(record, state, key))
        }

        if (pendingItems.isEmpty()) return VaultTrashBatchRestoreResult()
        val insertedIds = databaseProvider.get().vaultTrashDao().insertRestoredVaultTrashSmsBatch(pendingItems)
        var vaultCount = 0
        var trashCount = 0
        for (i in pendingMeta.indices) {
            val (record, state, key) = pendingMeta[i]
            val insertedMetaId = insertedIds[i]
            existingByKey[key] = insertedMetaId
            originalToRestoredMetaId[record.originalMessageMetaId] = insertedMetaId
            if (state == MessageStorageState.VAULT_OWNED) vaultCount++
            if (state == MessageStorageState.TRASH_OWNED) trashCount++
        }
        return VaultTrashBatchRestoreResult(
            vaultItemsRestored = vaultCount,
            trashItemsRestored = trashCount,
        )
    }

    private suspend fun prefetchVaultTrashMmsBlobs(
        records: List<VaultTrashMmsRecord>,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
    ): PrefetchedSidecarBlobSource? {
        if (blobSource == null || !blobSource.supportsConcurrentDownloads) return null
        val batchShas = records.flatMapTo(HashSet()) { rec -> rec.parts.mapNotNull { it.blobSha256 } }
        return prefetchSidecarBlobs(batchShas, blobTable, blobSource, ioDispatcher = ioDispatcher)
    }

    @Suppress("TooGenericExceptionCaught", "LongMethod")
    suspend fun restoreVaultTrashMmsBatch(
        records: List<VaultTrashMmsRecord>,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
    ): VaultTrashBatchRestoreResult {
        if (records.isEmpty()) return VaultTrashBatchRestoreResult()
        val existingByKey = getOrLoadExistingVaultTrashMmsKeys()
        val pendingItems = ArrayList<RestoredVaultTrashMmsBatchItem>(records.size)
        val pendingMeta = ArrayList<Triple<VaultTrashMmsRecord, MessageStorageState, String>>(records.size)
        val pendingKeys = HashSet<String>(records.size * 2)
        val allWrittenTinkPaths = ArrayList<String>()
        val warnings = LinkedHashSet<String>()
        var attachmentsRestored = 0
        var missingAttachments = 0

        val prefetched = prefetchVaultTrashMmsBlobs(records, blobTable, blobSource)
        val effectiveBlobSource = prefetched ?: blobSource
        try {
            for (record in records) {
                val state = parseHiddenStorageState(record.storageState) ?: continue
                val key =
                    buildVaultTrashMmsDedupKey(
                        VaultTrashMmsDedupInput(
                            storageState = state,
                            address = record.address,
                            timestampMillis = record.timestampMillis,
                            msgBox = record.pdu.msgBox,
                            messageIdHeader = record.pdu.messageIdHeader,
                            partDigests = record.parts.map { it.blobSha256 ?: it.textContent.orEmpty() },
                        ),
                    )
                val existingMetaId = existingByKey[key]
                if (existingMetaId != null) {
                    originalToRestoredMetaId[record.originalMessageMetaId] = existingMetaId
                    val backfill =
                        backfillMissingVaultTrashMmsParts(
                            database = databaseProvider.get(),
                            attachmentCrypto = attachmentCrypto,
                            existingMetaId = existingMetaId,
                            blobTable = blobTable,
                            blobSource = effectiveBlobSource,
                            ioDispatcher = ioDispatcher,
                        )
                    attachmentsRestored += backfill.attachmentsRestored
                    missingAttachments += backfill.missingAttachments
                    warnings.addAll(backfill.warnings)
                    continue
                }
                if (!pendingKeys.add(key)) continue
                val partsResult =
                    restoreVaultTrashMmsParts(
                        parts = record.parts,
                        blobTable = blobTable,
                        blobSource = effectiveBlobSource,
                        attachmentCrypto = attachmentCrypto,
                        ioDispatcher = ioDispatcher,
                    )
                allWrittenTinkPaths.addAll(partsResult.entities.mapNotNull { it.encryptedFileRelativePath })
                attachmentsRestored += partsResult.attachmentsRestored
                missingAttachments += partsResult.missingAttachments
                warnings.addAll(partsResult.warnings)
                val (meta, pdu) = record.toMetaAndPduEntities(state)
                val addrs = record.toArchivedAddrEntities()
                pendingItems.add(
                    RestoredVaultTrashMmsBatchItem(
                        meta = meta,
                        pdu = pdu,
                        addrs = addrs,
                        parts = partsResult.entities,
                    ),
                )
                pendingMeta.add(Triple(record, state, key))
            }

            if (pendingItems.isEmpty()) {
                return VaultTrashBatchRestoreResult(
                    attachmentsRestored = attachmentsRestored,
                    missingAttachments = missingAttachments,
                    warnings = warnings.toList(),
                )
            }
            return commitVaultTrashMmsBatch(
                pendingItems = pendingItems,
                pendingMeta = pendingMeta,
                existingByKey = existingByKey,
                attachmentsRestored = attachmentsRestored,
                missingAttachments = missingAttachments,
                warnings = warnings,
            )
        } catch (t: Throwable) {
            deleteWrittenTinkAttachments(attachmentCrypto, allWrittenTinkPaths)
            throw t
        } finally {
            prefetched?.close()
        }
    }

    @Suppress("LongParameterList")
    private suspend fun commitVaultTrashMmsBatch(
        pendingItems: List<RestoredVaultTrashMmsBatchItem>,
        pendingMeta: List<Triple<VaultTrashMmsRecord, MessageStorageState, String>>,
        existingByKey: MutableMap<String, Long>,
        attachmentsRestored: Int,
        missingAttachments: Int,
        warnings: Set<String>,
    ): VaultTrashBatchRestoreResult {
        val insertedIds = databaseProvider.get().vaultTrashDao().insertRestoredVaultTrashMmsBatch(pendingItems)
        var vaultCount = 0
        var trashCount = 0
        for (i in pendingMeta.indices) {
            val (record, state, key) = pendingMeta[i]
            val insertedMetaId = insertedIds[i]
            existingByKey[key] = insertedMetaId
            originalToRestoredMetaId[record.originalMessageMetaId] = insertedMetaId
            if (state == MessageStorageState.VAULT_OWNED) vaultCount++
            if (state == MessageStorageState.TRASH_OWNED) trashCount++
        }
        return VaultTrashBatchRestoreResult(
            vaultItemsRestored = vaultCount,
            trashItemsRestored = trashCount,
            attachmentsRestored = attachmentsRestored,
            missingAttachments = missingAttachments,
            warnings = warnings.toList(),
        )
    }

    suspend fun restoreVaultedThreadsAndTombstonesBatch(
        vaultedThreads: List<VaultedThreadRecord>,
        tombstones: List<SuppressionTombstoneRecord>,
        resolveSmsProviderId: (String) -> Long? = { null },
        resolveThreadIdByNormalizedAddress: (String) -> Long? = { null },
    ): Pair<Int, Int> {
        val threadEntities =
            vaultedThreads.mapNotNull { record ->
                buildRemappedVaultedThreadEntity(record, resolveThreadIdByNormalizedAddress)
            }
        val tombstoneEntities =
            tombstones.mapNotNull { record ->
                buildRemappedTombstoneEntity(record, resolveSmsProviderId)
            }
        if (threadEntities.isEmpty() && tombstoneEntities.isEmpty()) {
            return 0 to 0
        }
        databaseProvider.get().vaultTrashDao().upsertVaultedThreadsAndTombstonesBatch(
            vaultedThreads = threadEntities,
            tombstones = tombstoneEntities,
        )
        return threadEntities.size to tombstoneEntities.size
    }

    suspend fun restoreVaultedThread(
        record: VaultedThreadRecord,
        resolveThreadIdByNormalizedAddress: (String) -> Long? = { null },
    ): Boolean {
        val entity = buildRemappedVaultedThreadEntity(record, resolveThreadIdByNormalizedAddress) ?: return false
        databaseProvider.get().vaultTrashDao().upsertVaultedThread(entity)
        return true
    }

    suspend fun restoreSuppressionTombstone(
        record: SuppressionTombstoneRecord,
        resolveSmsProviderId: (String) -> Long? = { null },
    ): Boolean {
        val entity = buildRemappedTombstoneEntity(record, resolveSmsProviderId) ?: return false
        databaseProvider.get().vaultTrashDao().upsertSuppressionTombstone(entity)
        return true
    }

    private fun buildRemappedVaultedThreadEntity(
        record: VaultedThreadRecord,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): VaultedThreadEntity? {
        val normalizedKey = SenderAddressNormalizer.DEFAULT.normalize(record.normalizedAddressKey)
        if (normalizedKey.isEmpty()) return null
        val targetThreadId =
            resolveThreadIdByNormalizedAddress(normalizedKey)?.takeIf { it > 0L }
                ?: syntheticVaultedThreadId(normalizedKey)
        return VaultedThreadEntity(
            threadId = targetThreadId,
            normalizedAddressKey = normalizedKey,
            lockedAtMillis = record.lockedAtMillis,
        )
    }

    private fun buildRemappedTombstoneEntity(
        record: SuppressionTombstoneRecord,
        resolveSmsProviderId: (String) -> Long?,
    ): SuppressionTombstoneEntity? {
        val mappedMetaId = originalToRestoredMetaId[record.originalMessageMetaId] ?: return null
        val protocol =
            MessageProtocol.entries.firstOrNull { it.name.equals(record.protocol, ignoreCase = true) }
                ?: return null
        val ownershipState = parseHiddenStorageState(record.ownershipState) ?: return null
        val fingerprint = record.envelopeFingerprint.trim()
        if (fingerprint.isEmpty()) return null
        val targetProviderId =
            when (protocol) {
                MessageProtocol.SMS -> resolveSmsProviderId(fingerprint)
                MessageProtocol.MMS -> findMmsProviderIdByFingerprint(fingerprint)
            } ?: return null
        val targetUri =
            when (protocol) {
                MessageProtocol.SMS -> "content://sms/$targetProviderId"
                MessageProtocol.MMS -> "content://mms/$targetProviderId"
            }
        return SuppressionTombstoneEntity(
            tombstoneId = 0L,
            messageMetaId = mappedMetaId,
            protocol = protocol,
            suppressedProviderId = targetProviderId,
            suppressedProviderUri = targetUri,
            envelopeFingerprint = fingerprint,
            ownershipState = ownershipState,
            createdAtMillis = record.createdAtMillis,
        )
    }

    private suspend fun getOrLoadExistingVaultTrashSmsKeys(): MutableMap<String, Long> {
        if (existingVaultTrashSmsByKey == null) {
            val (smsKeys, mmsKeys) = loadExistingVaultTrashKeys(databaseProvider.get(), PAGE_SIZE)
            existingVaultTrashSmsByKey = smsKeys
            existingVaultTrashMmsByKey = mmsKeys
        }
        return requireNotNull(existingVaultTrashSmsByKey)
    }

    private suspend fun getOrLoadExistingVaultTrashMmsKeys(): MutableMap<String, Long> {
        if (existingVaultTrashMmsByKey == null) {
            val (smsKeys, mmsKeys) = loadExistingVaultTrashKeys(databaseProvider.get(), PAGE_SIZE)
            existingVaultTrashSmsByKey = smsKeys
            existingVaultTrashMmsByKey = mmsKeys
        }
        return requireNotNull(existingVaultTrashMmsByKey)
    }

    companion object {
        private const val PAGE_SIZE = 200
        private const val ATTACHMENT_COPY_BUFFER_BYTES = 8 * 1024
    }
}

/**
 * Generates a deterministic negative synthetic thread ID (< 0) from [normalizedAddressKey] so
 * restored vaulted threads without an active TelephonyProvider thread on the target device never
 * collide with positive target-device `Telephony.Threads` IDs.
 */
internal fun syntheticVaultedThreadId(normalizedAddressKey: String): Long {
    val digest = MessageDigest.getInstance("SHA-256").digest("vaulted-thread:$normalizedAddressKey".encodeToByteArray())
    val positive = ByteBuffer.wrap(digest, 0, Long.SIZE_BYTES).long and Long.MAX_VALUE
    return if (positive == 0L) -1L else -positive
}

private suspend fun loadExistingVaultTrashKeys(
    database: PrivateSmsDatabase,
    pageSize: Int,
): Pair<MutableMap<String, Long>, MutableMap<String, Long>> {
    val dao = database.vaultTrashDao()
    val smsKeys = HashMap<String, Long>()
    val mmsKeys = HashMap<String, Long>()
    var lastId = 0L
    while (true) {
        val page = dao.getHiddenMessageMetasPage(afterMessageMetaId = lastId, limit = pageSize)
        if (page.isEmpty()) break
        appendSmsDedupKeys(database, page, smsKeys)
        appendMmsDedupKeys(database, page, mmsKeys)
        lastId = page.last().messageMetaId
        if (page.size < pageSize) break
    }
    return smsKeys to mmsKeys
}

private suspend fun appendSmsDedupKeys(
    database: PrivateSmsDatabase,
    page: List<MessageMetaEntity>,
    smsKeys: MutableMap<String, Long>,
) {
    val smsMetas = page.filter { it.protocol == MessageProtocol.SMS }
    if (smsMetas.isEmpty()) return
    val smsById =
        database
            .vaultTrashDao()
            .getArchivedSmsByIds(smsMetas.map { it.messageMetaId })
            .associateBy { it.messageMetaId }
    for (meta in smsMetas) {
        val env = smsById[meta.messageMetaId] ?: continue
        val key = buildVaultTrashSmsDedupKey(meta.storageState, env.address, env.dateMillis, env.smsType, env.body)
        smsKeys[key] = meta.messageMetaId
    }
}

private suspend fun appendMmsDedupKeys(
    database: PrivateSmsDatabase,
    page: List<MessageMetaEntity>,
    mmsKeys: MutableMap<String, Long>,
) {
    val mmsMetas = page.filter { it.protocol == MessageProtocol.MMS }
    if (mmsMetas.isEmpty()) return
    val dao = database.vaultTrashDao()
    val mmsIds = mmsMetas.map { it.messageMetaId }
    val pdusById = dao.getArchivedMmsPdusByIds(mmsIds).associateBy { it.messageMetaId }
    val partsById = dao.getArchivedMmsPartsByIds(mmsIds).groupBy { it.messageMetaId }
    for (meta in mmsMetas) {
        val pdu = pdusById[meta.messageMetaId] ?: continue
        val digests = partsById[meta.messageMetaId].orEmpty().map { it.plaintextSha256 ?: it.textContent.orEmpty() }
        val key =
            buildVaultTrashMmsDedupKey(
                VaultTrashMmsDedupInput(
                    storageState = meta.storageState,
                    address = meta.address,
                    timestampMillis = meta.timestampMillis,
                    msgBox = pdu.msgBox,
                    messageIdHeader = pdu.messageIdHeader,
                    partDigests = digests,
                ),
            )
        mmsKeys[key] = meta.messageMetaId
    }
}

@Suppress("TooGenericExceptionCaught", "LongParameterList")
private suspend fun backfillMissingVaultTrashMmsParts(
    database: PrivateSmsDatabase,
    attachmentCrypto: TinkStreamingAttachmentCrypto?,
    existingMetaId: Long,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
    ioDispatcher: CoroutineDispatcher,
): VaultTrashRestoreItemResult {
    val crypto = attachmentCrypto
    if (blobSource == null || crypto == null) return VaultTrashRestoreItemResult(inserted = false)
    val dao = database.vaultTrashDao()
    val missingParts =
        dao.getArchivedMmsParts(existingMetaId).filter {
            it.encryptedFileRelativePath == null && !it.plaintextSha256.isNullOrBlank()
        }
    if (missingParts.isEmpty()) return VaultTrashRestoreItemResult(inserted = false)

    val warnings = mutableListOf<String>()
    val updatedParts = mutableListOf<ArchivedMmsPartEntity>()
    val writtenPaths = mutableListOf<String>()
    var missingAttachments = 0
    try {
        for (part in missingParts) {
            val restored = tryBackfillSinglePart(part, blobTable, blobSource, crypto, warnings, ioDispatcher)
            if (restored != null) {
                writtenPaths.add(requireNotNull(restored.encryptedFileRelativePath))
                updatedParts.add(restored)
            } else {
                missingAttachments++
            }
        }
        if (updatedParts.isNotEmpty()) {
            dao.insertArchivedMmsParts(updatedParts)
        }
    } catch (t: Throwable) {
        deleteWrittenTinkAttachments(crypto, writtenPaths)
        throw t
    }
    return VaultTrashRestoreItemResult(
        inserted = false,
        attachmentsRestored = updatedParts.size,
        missingAttachments = missingAttachments,
        warnings = warnings,
    )
}

@Suppress("LongParameterList")
private suspend fun tryBackfillSinglePart(
    part: ArchivedMmsPartEntity,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource,
    crypto: TinkStreamingAttachmentCrypto,
    warnings: MutableList<String>,
    ioDispatcher: CoroutineDispatcher,
): ArchivedMmsPartEntity? {
    val sha =
        part.plaintextSha256
            ?.trim()
            ?.lowercase()
            .orEmpty()
    val blobRef = blobTable[sha]
    if (blobRef == null || !blobSource.blobExistsSuspend(blobRef)) {
        warnings.add(formatMissingAttachmentWarning(part.fileName, sha, blobRef == null))
        return null
    }
    val aad = part.associatedData?.takeIf { it.isNotBlank() } ?: "restored:vault-mms:$sha:${part.seqOrder}"
    val encryptedMeta = streamSidecarBlobToTinkAttachment(blobSource, blobRef, sha, crypto, aad, ioDispatcher)
    return part.copy(
        encryptedFileRelativePath = encryptedMeta.relativeFilePath,
        plaintextSha256 = encryptedMeta.plaintextSha256,
        ciphertextSha256 = encryptedMeta.ciphertextSha256,
        plaintextByteSize = encryptedMeta.plaintextByteSize,
        associatedData = encryptedMeta.associatedData,
    )
}
