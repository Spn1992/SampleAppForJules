@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup.worker

import com.mysmsapp.privatesms.core.model.ArchivedMmsPartRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.security.EncryptedBlobResult
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.StagedSidecarBlobPayload
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.VaultTrashMmsBackupSource
import com.mysmsapp.privatesms.feature.backup.VaultTrashMmsPartBackupSource
import com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex
import com.mysmsapp.privatesms.feature.backup.storageIdOrNull
import kotlinx.coroutines.flow.filter
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

internal data class SidecarBlobCountsDelta(
    val newlyEncrypted: Int = 0,
    val existingSkipped: Int = 0,
)

internal data class ResolvedSidecarBlob(
    val sha256Hex: String,
    val plaintextByteSize: Long,
    val delta: SidecarBlobCountsDelta,
)

@Suppress("LongParameterList")
private fun resolveOrEncryptSidecarBlob(
    normalizedSha: String,
    contentType: String,
    blobIndex: SafBlobIndex,
    existingBlobRefs: Map<String, SidecarBlobReference>,
    backupId: UUID,
    encryptToStream: (blobOut: OutputStream, keyBase64: String) -> EncryptedBlobResult,
): Pair<SidecarBlobReference, SidecarBlobCountsDelta> {
    val reusableRef = existingBlobRefs[normalizedSha]
    val reusableStorageId = reusableRef?.storageIdOrNull()
    if (reusableRef != null && reusableStorageId != null && blobIndex.contains(reusableStorageId)) {
        return reusableRef to SidecarBlobCountsDelta(existingSkipped = 1)
    }

    val keyBase64 = SidecarBlobCipher.generateBlobKeyBase64()
    val storageId = SidecarBlobCipher.blobStorageId(normalizedSha, backupId, keyBase64)
    var encryptedResult: EncryptedBlobResult? = null
    blobIndex.writeBlobStream(storageId) { blobOut ->
        encryptedResult = encryptToStream(blobOut, keyBase64)
    }
    val result = checkNotNull(encryptedResult) { "Sidecar blob encryption produced no result" }
    val newRef =
        SidecarBlobReference(
            sha256Hex = result.sha256Hex,
            keyBase64 = result.keyBase64,
            originBackupId = result.originBackupId.toString(),
            plaintextSizeBytes = result.plaintextSizeBytes,
            encryptedSizeBytes = result.encryptedSizeBytes,
            contentType = contentType,
        )
    return newRef to SidecarBlobCountsDelta(newlyEncrypted = 1)
}

@Suppress("LongParameterList")
internal fun resolveOrEncryptStagedSidecarBlob(
    normalizedSha: String,
    contentType: String,
    payload: StagedSidecarBlobPayload,
    blobIndex: SafBlobIndex,
    existingBlobRefs: Map<String, SidecarBlobReference>,
    backupId: UUID,
): Pair<SidecarBlobReference, SidecarBlobCountsDelta> =
    resolveOrEncryptSidecarBlob(
        normalizedSha = normalizedSha,
        contentType = contentType,
        blobIndex = blobIndex,
        existingBlobRefs = existingBlobRefs,
        backupId = backupId,
    ) { blobOut, keyBase64 ->
        payload.encryptTo(
            ciphertextOutput = blobOut,
            backupId = backupId,
            keyBase64 = keyBase64,
        )
    }

@Suppress("LongParameterList")
internal fun resolveOrEncryptKnownShaSidecarBlob(
    normalizedSha: String,
    contentType: String,
    openPlaintextStream: () -> InputStream,
    blobIndex: SafBlobIndex,
    existingBlobRefs: Map<String, SidecarBlobReference>,
    backupId: UUID,
): Pair<SidecarBlobReference, SidecarBlobCountsDelta> =
    resolveOrEncryptSidecarBlob(
        normalizedSha = normalizedSha,
        contentType = contentType,
        blobIndex = blobIndex,
        existingBlobRefs = existingBlobRefs,
        backupId = backupId,
    ) { blobOut, keyBase64 ->
        openPlaintextStream().use { plaintextStream ->
            SidecarBlobCipher.encryptBlob(
                plaintextInput = plaintextStream,
                ciphertextOutput = blobOut,
                expectedSha256Hex = normalizedSha,
                backupId = backupId,
                keyBase64 = keyBase64,
            )
        }
    }

@Suppress("LongParameterList")
internal fun hashAndEnsureSidecarBlobEncrypted(
    contentType: String,
    openPlaintextStream: () -> InputStream,
    blobIndex: SafBlobIndex,
    existingBlobRefs: Map<String, SidecarBlobReference>,
    referencedBlobTable: MutableMap<String, SidecarBlobReference>,
    backupId: UUID,
    inMemoryStageLimitBytes: Int = SidecarBlobCipher.DEFAULT_STAGE_IN_MEMORY_LIMIT_BYTES,
    stagingDirectory: File? = null,
): ResolvedSidecarBlob {
    val staged =
        openPlaintextStream().use { plaintextStream ->
            SidecarBlobCipher.stageAndHashBlob(
                plaintextInput = plaintextStream,
                inMemoryLimitBytes = inMemoryStageLimitBytes,
                stagingDirectory = stagingDirectory,
            )
        }
    return staged.use { payload ->
        val normalizedSha = payload.sha256Hex
        if (referencedBlobTable.containsKey(normalizedSha)) {
            return@use ResolvedSidecarBlob(
                sha256Hex = normalizedSha,
                plaintextByteSize = payload.plaintextSizeBytes,
                delta = SidecarBlobCountsDelta(),
            )
        }
        val (ref, delta) =
            resolveOrEncryptStagedSidecarBlob(
                normalizedSha = normalizedSha,
                contentType = contentType,
                payload = payload,
                blobIndex = blobIndex,
                existingBlobRefs = existingBlobRefs,
                backupId = backupId,
            )
        referencedBlobTable[normalizedSha] = ref
        ResolvedSidecarBlob(
            sha256Hex = normalizedSha,
            plaintextByteSize = payload.plaintextSizeBytes,
            delta = delta,
        )
    }
}

@Suppress("LongParameterList")
internal fun ensureSidecarBlobEncrypted(
    sha256Hex: String,
    contentType: String,
    openPlaintextStream: () -> InputStream,
    blobIndex: SafBlobIndex,
    existingBlobRefs: Map<String, SidecarBlobReference>,
    referencedBlobTable: MutableMap<String, SidecarBlobReference>,
    backupId: UUID,
): SidecarBlobCountsDelta {
    val normalizedSha = sha256Hex.lowercase()
    if (referencedBlobTable.containsKey(normalizedSha)) {
        return SidecarBlobCountsDelta()
    }
    val (ref, delta) =
        resolveOrEncryptKnownShaSidecarBlob(
            normalizedSha = normalizedSha,
            contentType = contentType,
            openPlaintextStream = openPlaintextStream,
            blobIndex = blobIndex,
            existingBlobRefs = existingBlobRefs,
            backupId = backupId,
        )
    referencedBlobTable[normalizedSha] = ref
    return delta
}

@Suppress("LongParameterList")
internal suspend fun writeVaultAndTrashRecords(
    dataSource: StreamingBackupDataSource,
    ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
    blobIndex: SafBlobIndex,
    existingBlobRefs: Map<String, SidecarBlobReference>,
    referencedBlobTable: MutableMap<String, SidecarBlobReference>,
    backupId: UUID,
    includeMmsAttachments: Boolean = true,
    scopeFilter: BackupScopeFilter = BackupScopeFilter(),
    sidecarCoordinator: SidecarBlobEncryptCoordinator? = null,
): SidecarBlobCountsDelta {
    val coordinator =
        sidecarCoordinator
            ?: SidecarBlobEncryptCoordinator(
                blobIndex = blobIndex,
                existingBlobRefs = existingBlobRefs,
                referencedBlobTable = referencedBlobTable,
                backupId = backupId,
            )
    val exportedVaultThreadIds = HashSet<Long>()
    val exportedVaultMetaIds = HashSet<Long>()

    writeScopedVaultTrashSmsRecords(
        dataSource = dataSource,
        ndjsonWriter = ndjsonWriter,
        scopeFilter = scopeFilter,
        exportedVaultThreadIds = exportedVaultThreadIds,
        exportedVaultMetaIds = exportedVaultMetaIds,
    )
    val mmsDelta =
        writeScopedVaultTrashMmsRecords(
            dataSource = dataSource,
            ndjsonWriter = ndjsonWriter,
            sidecarCoordinator = coordinator,
            includeMmsAttachments = includeMmsAttachments,
            scopeFilter = scopeFilter,
            exportedVaultThreadIds = exportedVaultThreadIds,
            exportedVaultMetaIds = exportedVaultMetaIds,
        )
    writeScopedVaultedThreads(
        dataSource = dataSource,
        ndjsonWriter = ndjsonWriter,
        scopeFilter = scopeFilter,
        exportedVaultThreadIds = exportedVaultThreadIds,
    )
    writeScopedSuppressionTombstones(
        dataSource = dataSource,
        ndjsonWriter = ndjsonWriter,
        scopeFilter = scopeFilter,
        exportedVaultMetaIds = exportedVaultMetaIds,
    )
    return mmsDelta
}

private suspend fun writeScopedVaultTrashSmsRecords(
    dataSource: StreamingBackupDataSource,
    ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
    scopeFilter: BackupScopeFilter,
    exportedVaultThreadIds: MutableSet<Long>,
    exportedVaultMetaIds: MutableSet<Long>,
) {
    dataSource.vaultTrashSmsMessages().collect { vaultSms ->
        val effectiveThreadId = vaultSms.originalThreadId.takeIf { it > 0L } ?: vaultSms.threadId
        if (!scopeFilter.matchesMessage(vaultSms.timestampMillis, effectiveThreadId)) {
            return@collect
        }
        if (effectiveThreadId > 0L) exportedVaultThreadIds.add(effectiveThreadId)
        if (vaultSms.originalMessageMetaId > 0L) exportedVaultMetaIds.add(vaultSms.originalMessageMetaId)
        ndjsonWriter.writeRecord(NdjsonArchiveRecord.VaultTrashSms(vaultSms))
    }
}

private data class PreparedVaultTrashMmsRecord(
    val effectiveThreadId: Long,
    val originalMessageMetaId: Long,
    val record: VaultTrashMmsRecord,
    val newlyEncrypted: Int,
    val existingSkipped: Int,
)

@Suppress("LongParameterList")
private suspend fun writeScopedVaultTrashMmsRecords(
    dataSource: StreamingBackupDataSource,
    ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
    sidecarCoordinator: SidecarBlobEncryptCoordinator,
    includeMmsAttachments: Boolean,
    scopeFilter: BackupScopeFilter,
    exportedVaultThreadIds: MutableSet<Long>,
    exportedVaultMetaIds: MutableSet<Long>,
): SidecarBlobCountsDelta {
    var newlyEncrypted = 0
    var existingSkipped = 0
    val filteredFlow =
        dataSource.vaultTrashMmsMessages().filter { vaultMms ->
            val effectiveThreadId = vaultMms.pdu.originalThreadId.takeIf { it > 0L } ?: vaultMms.threadId
            scopeFilter.matchesMessage(vaultMms.timestampMillis, effectiveThreadId)
        }
    processOrderedWithBoundedConcurrency(
        source = filteredFlow,
        maxConcurrency = sidecarCoordinator.maxConcurrency,
        transform = { vaultMms ->
            prepareVaultTrashMmsRecordSuspend(
                vaultMms = vaultMms,
                sidecarCoordinator = sidecarCoordinator,
                includeMmsAttachments = includeMmsAttachments,
            )
        },
        onResultInOrder = { prepared ->
            if (prepared.effectiveThreadId > 0L) exportedVaultThreadIds.add(prepared.effectiveThreadId)
            if (prepared.originalMessageMetaId > 0L) exportedVaultMetaIds.add(prepared.originalMessageMetaId)
            newlyEncrypted += prepared.newlyEncrypted
            existingSkipped += prepared.existingSkipped
            ndjsonWriter.writeRecord(NdjsonArchiveRecord.VaultTrashMms(prepared.record))
        },
    )
    return SidecarBlobCountsDelta(
        newlyEncrypted = newlyEncrypted,
        existingSkipped = existingSkipped,
    )
}

private suspend fun prepareVaultTrashMmsRecordSuspend(
    vaultMms: VaultTrashMmsBackupSource,
    sidecarCoordinator: SidecarBlobEncryptCoordinator,
    includeMmsAttachments: Boolean,
): PreparedVaultTrashMmsRecord {
    val effectiveThreadId = vaultMms.pdu.originalThreadId.takeIf { it > 0L } ?: vaultMms.threadId
    val (resolvedParts, delta) =
        resolveMmsPartsWithCountsDelta(
            parts = vaultMms.parts,
            maxConcurrency = sidecarCoordinator.maxConcurrency,
        ) { part ->
            resolveVaultTrashMmsPartSuspend(
                part = part,
                sidecarCoordinator = sidecarCoordinator,
                includeMmsAttachments = includeMmsAttachments,
            )
        }
    return PreparedVaultTrashMmsRecord(
        effectiveThreadId = effectiveThreadId,
        originalMessageMetaId = vaultMms.originalMessageMetaId,
        record = vaultMms.toVaultTrashMmsRecord(resolvedParts),
        newlyEncrypted = delta.newlyEncrypted,
        existingSkipped = delta.existingSkipped,
    )
}

private suspend fun writeScopedVaultedThreads(
    dataSource: StreamingBackupDataSource,
    ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
    scopeFilter: BackupScopeFilter,
    exportedVaultThreadIds: Set<Long>,
) {
    dataSource.vaultedThreads().collect { vaultedThread ->
        val threadAllowed = !scopeFilter.hasThreadFilter || vaultedThread.threadId in scopeFilter.includedThreadIds
        val dateAllowed =
            !scopeFilter.hasDateBounds ||
                vaultedThread.threadId in exportedVaultThreadIds ||
                (vaultedThread.lockedAtMillis > 0L && scopeFilter.matchesTimestamp(vaultedThread.lockedAtMillis))
        if (scopeFilter.isDatasetScopeUnfiltered || (threadAllowed && dateAllowed)) {
            ndjsonWriter.writeRecord(NdjsonArchiveRecord.VaultedThread(vaultedThread))
        }
    }
}

private suspend fun writeScopedSuppressionTombstones(
    dataSource: StreamingBackupDataSource,
    ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
    scopeFilter: BackupScopeFilter,
    exportedVaultMetaIds: Set<Long>,
) {
    dataSource.suppressionTombstones().collect { tombstone ->
        val matchesExportedMeta =
            tombstone.originalMessageMetaId > 0L && tombstone.originalMessageMetaId in exportedVaultMetaIds
        val matchesFallbackDate =
            tombstone.originalMessageMetaId <= 0L &&
                !scopeFilter.hasThreadFilter &&
                scopeFilter.matchesTimestamp(tombstone.createdAtMillis)
        if (scopeFilter.isDatasetScopeUnfiltered || matchesExportedMeta || matchesFallbackDate) {
            ndjsonWriter.writeRecord(NdjsonArchiveRecord.SuppressionTombstone(tombstone))
        }
    }
}

private fun com.mysmsapp.privatesms.feature.backup.VaultTrashMmsBackupSource.toVaultTrashMmsRecord(
    resolvedParts: List<ArchivedMmsPartRecord>,
): VaultTrashMmsRecord =
    VaultTrashMmsRecord(
        originalMessageMetaId = originalMessageMetaId,
        threadId = threadId,
        address = address,
        storageState = storageState,
        originBeforeTrash = originBeforeTrash,
        timestampMillis = timestampMillis,
        isRead = isRead,
        displayTitle = displayTitle,
        previewSummary = previewSummary,
        attachmentCount = attachmentCount,
        mmsPhotoCount = mmsPhotoCount,
        trashedAtMillis = trashedAtMillis,
        purgeEligibleAtMillis = purgeEligibleAtMillis,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        subscriptionId = subscriptionId,
        simSlot = simSlot,
        pdu = pdu,
        addresses = addresses,
        parts = resolvedParts,
    )

private suspend fun resolveVaultTrashMmsPartSuspend(
    part: VaultTrashMmsPartBackupSource,
    sidecarCoordinator: SidecarBlobEncryptCoordinator,
    includeMmsAttachments: Boolean,
): Pair<ArchivedMmsPartRecord, SidecarBlobCountsDelta> {
    val streamOpener = part.openBinaryStream
    if (streamOpener == null) {
        return part.toArchivedMmsPartRecord(
            blobSha256 = if (includeMmsAttachments) part.expectedPlaintextSha256?.lowercase() else null,
            plaintextByteSize = part.expectedPlaintextByteSize,
        ) to SidecarBlobCountsDelta()
    }
    if (!includeMmsAttachments) {
        return part.toArchivedMmsPartRecord(
            blobSha256 = null,
            plaintextByteSize = part.expectedPlaintextByteSize,
        ) to SidecarBlobCountsDelta()
    }

    val knownSha =
        part.expectedPlaintextSha256
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.length == 64 }
    val knownSize = part.expectedPlaintextByteSize?.takeIf { it >= 0L }
    if (knownSha != null && knownSize != null) {
        val delta =
            sidecarCoordinator.ensureSidecarBlobEncryptedSuspend(
                sha256Hex = knownSha,
                contentType = part.contentType,
                openPlaintextStream = streamOpener,
            )
        return part.toArchivedMmsPartRecord(blobSha256 = knownSha, plaintextByteSize = knownSize) to delta
    }

    val resolved =
        sidecarCoordinator.hashAndEnsureSidecarBlobEncryptedSuspend(
            contentType = part.contentType,
            openPlaintextStream = streamOpener,
        )
    return part.toArchivedMmsPartRecord(
        blobSha256 = resolved.sha256Hex,
        plaintextByteSize = resolved.plaintextByteSize,
    ) to resolved.delta
}

private fun VaultTrashMmsPartBackupSource.toArchivedMmsPartRecord(
    blobSha256: String?,
    plaintextByteSize: Long?,
): ArchivedMmsPartRecord =
    ArchivedMmsPartRecord(
        seqOrder = seqOrder,
        seq = seq,
        contentType = contentType,
        name = name,
        charset = charset,
        contentDisposition = contentDisposition,
        fileName = fileName,
        contentId = contentId,
        contentLocation = contentLocation,
        contentTransferEncoding = contentTransferEncoding,
        textContent = textContent,
        originalPartId = originalPartId,
        blobSha256 = blobSha256,
        plaintextByteSize = plaintextByteSize,
        associatedData = associatedData,
    )
