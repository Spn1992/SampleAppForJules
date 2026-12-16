package com.mysmsapp.privatesms.feature.backup.worker

import com.mysmsapp.privatesms.core.model.ArchivedMmsPartRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.security.EncryptedBlobResult
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.PartPayloadHasher
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.VaultTrashMmsPartBackupSource
import com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex
import java.io.InputStream
import java.util.UUID

internal data class SidecarBlobCountsDelta(
    val newlyEncrypted: Int = 0,
    val existingSkipped: Int = 0,
)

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
    val reusableRef = existingBlobRefs[normalizedSha]
    if (reusableRef != null && blobIndex.contains(normalizedSha)) {
        referencedBlobTable[normalizedSha] = reusableRef
        return SidecarBlobCountsDelta(existingSkipped = 1)
    }

    var encryptedResult: EncryptedBlobResult? = null
    blobIndex.writeBlobStream(normalizedSha) { blobOut ->
        openPlaintextStream().use { plaintextStream ->
            encryptedResult =
                SidecarBlobCipher.encryptBlob(
                    plaintextInput = plaintextStream,
                    ciphertextOutput = blobOut,
                    expectedSha256Hex = normalizedSha,
                    backupId = backupId,
                )
        }
    }
    val result = checkNotNull(encryptedResult) { "Sidecar blob encryption produced no result" }
    referencedBlobTable[normalizedSha] =
        SidecarBlobReference(
            sha256Hex = result.sha256Hex,
            keyBase64 = result.keyBase64,
            originBackupId = result.originBackupId.toString(),
            plaintextSizeBytes = result.plaintextSizeBytes,
            encryptedSizeBytes = result.encryptedSizeBytes,
            contentType = contentType,
        )
    return SidecarBlobCountsDelta(newlyEncrypted = 1)
}

@Suppress("LongParameterList")
internal fun writeVaultAndTrashRecords(
    dataSource: StreamingBackupDataSource,
    ndjsonWriter: BackupArchiveNdjsonCodec.NdjsonRecordWriter,
    blobIndex: SafBlobIndex,
    existingBlobRefs: Map<String, SidecarBlobReference>,
    referencedBlobTable: MutableMap<String, SidecarBlobReference>,
    backupId: UUID,
): SidecarBlobCountsDelta {
    var newlyEncrypted = 0
    var existingSkipped = 0

    for (vaultSms in dataSource.vaultTrashSmsMessages()) {
        ndjsonWriter.writeRecord(NdjsonArchiveRecord.VaultTrashSms(vaultSms))
    }

    for (vaultMms in dataSource.vaultTrashMmsMessages()) {
        val resolvedParts = ArrayList<ArchivedMmsPartRecord>(vaultMms.parts.size)
        for (part in vaultMms.parts) {
            val (partRecord, delta) =
                resolveVaultTrashMmsPart(
                    part = part,
                    blobIndex = blobIndex,
                    existingBlobRefs = existingBlobRefs,
                    referencedBlobTable = referencedBlobTable,
                    backupId = backupId,
                )
            resolvedParts.add(partRecord)
            newlyEncrypted += delta.newlyEncrypted
            existingSkipped += delta.existingSkipped
        }
        ndjsonWriter.writeRecord(
            NdjsonArchiveRecord.VaultTrashMms(
                VaultTrashMmsRecord(
                    originalMessageMetaId = vaultMms.originalMessageMetaId,
                    threadId = vaultMms.threadId,
                    address = vaultMms.address,
                    storageState = vaultMms.storageState,
                    originBeforeTrash = vaultMms.originBeforeTrash,
                    timestampMillis = vaultMms.timestampMillis,
                    isRead = vaultMms.isRead,
                    displayTitle = vaultMms.displayTitle,
                    previewSummary = vaultMms.previewSummary,
                    attachmentCount = vaultMms.attachmentCount,
                    mmsPhotoCount = vaultMms.mmsPhotoCount,
                    trashedAtMillis = vaultMms.trashedAtMillis,
                    purgeEligibleAtMillis = vaultMms.purgeEligibleAtMillis,
                    createdAtMillis = vaultMms.createdAtMillis,
                    updatedAtMillis = vaultMms.updatedAtMillis,
                    subscriptionId = vaultMms.subscriptionId,
                    simSlot = vaultMms.simSlot,
                    pdu = vaultMms.pdu,
                    addresses = vaultMms.addresses,
                    parts = resolvedParts,
                ),
            ),
        )
    }

    for (vaultedThread in dataSource.vaultedThreads()) {
        ndjsonWriter.writeRecord(NdjsonArchiveRecord.VaultedThread(vaultedThread))
    }

    for (tombstone in dataSource.suppressionTombstones()) {
        ndjsonWriter.writeRecord(NdjsonArchiveRecord.SuppressionTombstone(tombstone))
    }

    return SidecarBlobCountsDelta(
        newlyEncrypted = newlyEncrypted,
        existingSkipped = existingSkipped,
    )
}

@Suppress("LongParameterList")
private fun resolveVaultTrashMmsPart(
    part: VaultTrashMmsPartBackupSource,
    blobIndex: SafBlobIndex,
    existingBlobRefs: Map<String, SidecarBlobReference>,
    referencedBlobTable: MutableMap<String, SidecarBlobReference>,
    backupId: UUID,
): Pair<ArchivedMmsPartRecord, SidecarBlobCountsDelta> {
    val streamOpener = part.openBinaryStream
    if (streamOpener == null) {
        return part.toArchivedMmsPartRecord(
            blobSha256 = part.expectedPlaintextSha256?.lowercase(),
            plaintextByteSize = part.expectedPlaintextByteSize,
        ) to SidecarBlobCountsDelta()
    }

    val knownSha =
        part.expectedPlaintextSha256
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.length == 64 }
    val knownSize = part.expectedPlaintextByteSize?.takeIf { it >= 0L }
    val (sha256Hex, byteSize) =
        if (knownSha != null && knownSize != null) {
            knownSha to knownSize
        } else {
            val digest = streamOpener().use { input -> PartPayloadHasher.hashStream(input) }
            digest.sha256Hex to digest.byteSize
        }

    val delta =
        ensureSidecarBlobEncrypted(
            sha256Hex = sha256Hex,
            contentType = part.contentType,
            openPlaintextStream = streamOpener,
            blobIndex = blobIndex,
            existingBlobRefs = existingBlobRefs,
            referencedBlobTable = referencedBlobTable,
            backupId = backupId,
        )
    return part.toArchivedMmsPartRecord(blobSha256 = sha256Hex, plaintextByteSize = byteSize) to delta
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
