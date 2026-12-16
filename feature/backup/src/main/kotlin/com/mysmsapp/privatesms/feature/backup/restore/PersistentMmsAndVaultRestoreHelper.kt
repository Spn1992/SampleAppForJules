package com.mysmsapp.privatesms.feature.backup.restore

import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import java.util.UUID
import javax.inject.Provider

internal class PersistentMmsAndVaultRestoreHelper(
    private val databaseProvider: Provider<PrivateSmsDatabase>,
    private val providerGateway: TelephonyProviderGateway?,
    private val attachmentCrypto: TinkStreamingAttachmentCrypto?,
    private val smsRoleController: SmsRoleController,
    private val logger: PrivacySafeLogger,
) {
    private val originalToRestoredMetaId = HashMap<Long, Long>()
    private var existingMmsFingerprints: MutableSet<String>? = null
    private var existingVaultTrashSmsByKey: MutableMap<String, Long>? = null
    private var existingVaultTrashMmsByKey: MutableMap<String, Long>? = null

    fun supportsStreamingMms(): Boolean = providerGateway != null

    fun beginSession() {
        originalToRestoredMetaId.clear()
        existingMmsFingerprints = null
        existingVaultTrashSmsByKey = null
        existingVaultTrashMmsByKey = null
    }

    fun endSession() {
        originalToRestoredMetaId.clear()
        existingMmsFingerprints = null
        existingVaultTrashSmsByKey = null
        existingVaultTrashMmsByKey = null
    }

    fun insertRestoredMms(
        record: MmsMessageRecord,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
    ): MmsRestoreRecordResult {
        val gateway = providerGateway ?: return MmsRestoreRecordResult()
        if (!smsRoleController.isSmsRoleHeld()) {
            logger.warn(event = "restore_mms_skipped_not_default_role")
            return MmsRestoreRecordResult()
        }
        val fingerprints =
            existingMmsFingerprints ?: buildExistingProviderMmsFingerprints(gateway).also { existingMmsFingerprints = it }
        val fp = MessageDeduplicator.mmsFingerprint(record)
        if (fp in fingerprints) {
            return MmsRestoreRecordResult(inserted = false, duplicateSkipped = true)
        }

        val warnings = mutableListOf<String>()
        val (envelope, missingAttachments) = buildProviderMmsEnvelopeForRestore(record, blobTable, blobSource, warnings)
        var attachmentsRestored = 0
        gateway.insertMms(envelope) { partEntry, outputStream ->
            val sha = partEntry.encryptedAttachment?.plaintextSha256 ?: return@insertMms
            val blobRef = blobTable[sha] ?: return@insertMms
            val source = blobSource ?: return@insertMms
            val originUuid = UUID.fromString(blobRef.originBackupId)
            source.openBlobInputStream(sha).use { encryptedIn ->
                SidecarBlobCipher.decryptBlob(
                    ciphertextInput = encryptedIn,
                    plaintextOutput = outputStream,
                    keyBase64 = blobRef.keyBase64,
                    expectedSha256Hex = sha,
                    originBackupId = originUuid,
                )
            }
            attachmentsRestored++
        }
        fingerprints.add(fp)
        return MmsRestoreRecordResult(
            inserted = true,
            duplicateSkipped = false,
            attachmentsRestored = attachmentsRestored,
            missingAttachments = missingAttachments,
            warnings = warnings,
        )
    }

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
            )
        }

        val partsResult = restoreVaultTrashMmsParts(record.parts, blobTable, blobSource, attachmentCrypto)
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

    suspend fun restoreVaultedThread(record: VaultedThreadRecord): Boolean {
        databaseProvider.get().vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(
                threadId = record.threadId,
                normalizedAddressKey = record.normalizedAddressKey,
                lockedAtMillis = record.lockedAtMillis,
            ),
        )
        return true
    }

    suspend fun restoreSuppressionTombstone(record: SuppressionTombstoneRecord): Boolean {
        val mappedMetaId = originalToRestoredMetaId[record.originalMessageMetaId] ?: return false
        val protocol = MessageProtocol.entries.firstOrNull { it.name.equals(record.protocol, ignoreCase = true) } ?: return false
        val ownershipState = parseHiddenStorageState(record.ownershipState) ?: return false
        databaseProvider.get().vaultTrashDao().upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                tombstoneId = 0L,
                messageMetaId = mappedMetaId,
                protocol = protocol,
                suppressedProviderId = record.suppressedProviderId,
                suppressedProviderUri = record.suppressedProviderUri,
                envelopeFingerprint = record.envelopeFingerprint,
                ownershipState = ownershipState,
                createdAtMillis = record.createdAtMillis,
            ),
        )
        return true
    }

    private suspend fun getOrLoadExistingVaultTrashSmsKeys(): MutableMap<String, Long> {
        existingVaultTrashSmsByKey?.let { return it }
        val dao = databaseProvider.get().vaultTrashDao()
        val keys = HashMap<String, Long>()
        var lastId = 0L
        while (true) {
            val page = dao.getHiddenMessageMetasPage(afterMessageMetaId = lastId, limit = PAGE_SIZE)
            if (page.isEmpty()) break
            for (meta in page) {
                if (meta.protocol == MessageProtocol.SMS) {
                    val env = dao.getArchivedSms(meta.messageMetaId) ?: continue
                    val key = buildVaultTrashSmsDedupKey(meta.storageState, env.address, env.dateMillis, env.smsType, env.body)
                    keys[key] = meta.messageMetaId
                }
            }
            lastId = page.last().messageMetaId
            if (page.size < PAGE_SIZE) break
        }
        existingVaultTrashSmsByKey = keys
        return keys
    }

    private suspend fun getOrLoadExistingVaultTrashMmsKeys(): MutableMap<String, Long> {
        existingVaultTrashMmsByKey?.let { return it }
        val dao = databaseProvider.get().vaultTrashDao()
        val keys = HashMap<String, Long>()
        var lastId = 0L
        while (true) {
            val page = dao.getHiddenMessageMetasPage(afterMessageMetaId = lastId, limit = PAGE_SIZE)
            if (page.isEmpty()) break
            for (meta in page) {
                if (meta.protocol == MessageProtocol.MMS) {
                    val pdu = dao.getArchivedMmsPdu(meta.messageMetaId) ?: continue
                    val parts = dao.getArchivedMmsParts(meta.messageMetaId)
                    val digests = parts.map { it.plaintextSha256 ?: it.textContent.orEmpty() }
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
                    keys[key] = meta.messageMetaId
                }
            }
            lastId = page.last().messageMetaId
            if (page.size < PAGE_SIZE) break
        }
        existingVaultTrashMmsByKey = keys
        return keys
    }

    companion object {
        private const val PAGE_SIZE = 200
    }
}

@Suppress("TooGenericExceptionCaught")
private suspend fun backfillMissingVaultTrashMmsParts(
    database: PrivateSmsDatabase,
    attachmentCrypto: TinkStreamingAttachmentCrypto?,
    existingMetaId: Long,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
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
            val restored = tryBackfillSinglePart(part, blobTable, blobSource, crypto, warnings)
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

private fun tryBackfillSinglePart(
    part: ArchivedMmsPartEntity,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource,
    crypto: TinkStreamingAttachmentCrypto,
    warnings: MutableList<String>,
): ArchivedMmsPartEntity? {
    val sha =
        part.plaintextSha256
            ?.trim()
            ?.lowercase()
            .orEmpty()
    val blobRef = blobTable[sha]
    if (blobRef == null || !blobSource.blobExists(sha)) {
        warnings.add(formatMissingAttachmentWarning(part.fileName, sha, blobRef == null))
        return null
    }
    val aad = part.associatedData?.takeIf { it.isNotBlank() } ?: "restored:vault-mms:$sha:${part.seqOrder}"
    val encryptedMeta = streamSidecarBlobToTinkAttachment(blobSource, blobRef, sha, crypto, aad)
    return part.copy(
        encryptedFileRelativePath = encryptedMeta.relativeFilePath,
        plaintextSha256 = encryptedMeta.plaintextSha256,
        ciphertextSha256 = encryptedMeta.ciphertextSha256,
        plaintextByteSize = encryptedMeta.plaintextByteSize,
        associatedData = encryptedMeta.associatedData,
    )
}
