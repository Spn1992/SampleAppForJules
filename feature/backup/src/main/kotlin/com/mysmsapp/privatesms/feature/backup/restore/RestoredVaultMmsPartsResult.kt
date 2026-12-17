@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup.restore

import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.model.ArchivedMmsPartRecord
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

private const val PIPE_BUFFER_BYTES = 64 * 1024
private const val PRODUCER_JOIN_TIMEOUT_MS = 60_000L
private const val HASH_BUFFER_BYTES = 16 * 1024

internal data class RestoredVaultMmsPartsResult(
    val entities: List<ArchivedMmsPartEntity>,
    val attachmentsRestored: Int,
    val missingAttachments: Int,
    val warnings: List<String>,
)

internal fun buildExistingProviderMmsFingerprints(gateway: TelephonyProviderGateway): MutableSet<String> =
    buildExistingProviderMmsProviderIdsByFingerprint(gateway).keys.toMutableSet()

internal fun buildExistingProviderMmsProviderIdsByFingerprint(gateway: TelephonyProviderGateway): MutableMap<String, Long> {
    val result = HashMap<String, Long>()
    runCatching {
        gateway.openMmsRecordStream().use { stream ->
            for (mms in stream.asSequence()) {
                val fp = providerMmsRecordToFingerprint(mms, gateway)
                result[fp] = mms.pdu.originalPduId
            }
        }
    }
    return result
}

internal fun providerMmsRecordToFingerprint(
    record: ProviderMmsRecord,
    providerGateway: TelephonyProviderGateway,
): String {
    val timestampMs = EpochMillis.fromMmsProvider(record.pdu.dateSeconds).value
    val parts =
        record.parts.map { part ->
            val coalescedFileName =
                RestoreFingerprinter.coalescePartFileName(
                    fileName = part.fileName,
                    name = part.name,
                    contentLocation = part.contentLocation,
                )
            if (part.hasBinaryDataStream) {
                val (sha, size) = hashProviderPartStream(providerGateway, part.partId)
                MmsPartRecord(
                    contentType = part.contentType,
                    fileName = coalescedFileName,
                    byteSize = size,
                    blobSha256 = sha,
                )
            } else {
                MmsPartRecord(
                    contentType = part.contentType,
                    fileName = coalescedFileName,
                    inlineText = part.textContent,
                    byteSize =
                        part.textContent
                            ?.encodeToByteArray()
                            ?.size
                            ?.toLong() ?: 0L,
                )
            }
        }
    val model =
        MmsMessageRecord(
            timestampEpochMs = timestampMs,
            messageBox = record.pdu.msgBox,
            messageId = record.pdu.messageIdHeader,
            subject = record.pdu.subject,
            addresses = record.addresses.map { MmsAddressRecord(type = it.addrType, address = it.address) },
            parts = parts,
            simSlot = record.pdu.subId,
            providerMessageId = record.pdu.originalPduId,
        )
    return MessageDeduplicator.mmsFingerprint(model)
}

internal fun buildProviderMmsEnvelopeForRestore(
    record: MmsMessageRecord,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
    warnings: MutableList<String>,
): Pair<MmsEnvelope, Int> {
    val dateSeconds = EpochMillis(record.timestampEpochMs).toMmsProviderSeconds()
    val addresses =
        record.addresses
            .mapIndexed { idx, addr ->
                MmsAddressEntry(seqOrder = idx, address = addr.address, addrType = addr.type)
            }.ifEmpty {
                listOf(
                    MmsAddressEntry(
                        seqOrder = 0,
                        address = "insert-address-token",
                        addrType = MmsAddressEntry.PDU_HEADER_FROM,
                    ),
                )
            }
    var missingAttachments = 0
    val parts =
        record.parts.mapIndexed { idx, part ->
            val (entry, isMissing) = buildProviderMmsPartEntry(idx, part, blobTable, blobSource, warnings)
            if (isMissing) missingAttachments++
            entry
        }
    val envelope =
        MmsEnvelope(
            pdu =
                MmsPduHeader(
                    originalPduId = 0L,
                    originalThreadId = 0L,
                    msgBox = record.messageBox,
                    dateSeconds = dateSeconds,
                    dateSentSeconds = dateSeconds,
                    read = true,
                    seen = true,
                    messageIdHeader = record.messageId?.takeIf { it.isNotBlank() },
                    subject = record.subject,
                    contentType = "application/vnd.wap.multipart.related",
                    subId = record.simSlot,
                    textOnly = parts.none { it.isBinaryMediaPart },
                ),
            addresses = addresses,
            parts = parts,
        )
    return envelope to missingAttachments
}

private fun buildProviderMmsPartEntry(
    idx: Int,
    part: MmsPartRecord,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
    warnings: MutableList<String>,
): Pair<MmsPartEntry, Boolean> {
    val sha =
        part.blobSha256
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() }
    if (sha == null) {
        return MmsPartEntry(
            seqOrder = idx,
            seq = idx,
            contentType = part.contentType,
            fileName = part.fileName.ifBlank { null },
            textContent = part.inlineText,
        ) to false
    }
    val blobRef = blobTable[sha]
    val available = blobRef != null && blobSource != null && blobSource.blobExists(sha)
    if (available) {
        return MmsPartEntry(
            seqOrder = idx,
            seq = idx,
            contentType = part.contentType,
            fileName = part.fileName.ifBlank { null },
            encryptedAttachment =
                EncryptedAttachmentMetadata(
                    relativeFilePath = sha,
                    plaintextSha256 = sha,
                    ciphertextSha256 = "",
                    plaintextByteSize = part.byteSize.coerceAtLeast(0L),
                    associatedData = "",
                ),
        ) to false
    }
    warnings.add(formatMissingAttachmentWarning(part.fileName, sha, blobRef == null))
    return MmsPartEntry(
        seqOrder = idx,
        seq = idx,
        contentType = part.contentType,
        fileName = part.fileName.ifBlank { null },
        textContent = part.inlineText,
    ) to true
}

@Suppress("TooGenericExceptionCaught")
internal fun restoreVaultTrashMmsParts(
    parts: List<ArchivedMmsPartRecord>,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
    attachmentCrypto: TinkStreamingAttachmentCrypto?,
): RestoredVaultMmsPartsResult {
    val warnings = mutableListOf<String>()
    val writtenPaths = mutableListOf<String>()
    var attachmentsRestored = 0
    var missingAttachments = 0
    val entities =
        try {
            parts.map { part ->
                val sha =
                    part.blobSha256
                        ?.trim()
                        ?.lowercase()
                        ?.takeIf { it.isNotEmpty() }
                if (sha == null) {
                    part.toArchivedPartEntity(encrypted = null)
                } else {
                    val blobRef = blobTable[sha]
                    val canDecrypt = blobRef != null && blobSource != null && attachmentCrypto != null
                    if (canDecrypt && blobSource.blobExists(sha)) {
                        val aad = part.associatedData?.takeIf { it.isNotBlank() } ?: "restored:vault-mms:$sha:${part.seqOrder}"
                        val encryptedMeta =
                            streamSidecarBlobToTinkAttachment(
                                blobSource = blobSource,
                                blobRef = blobRef,
                                blobSha256 = sha,
                                attachmentCrypto = attachmentCrypto,
                                associatedData = aad,
                            )
                        writtenPaths.add(encryptedMeta.relativeFilePath)
                        attachmentsRestored++
                        part.toArchivedPartEntity(encrypted = encryptedMeta)
                    } else {
                        missingAttachments++
                        warnings.add(formatMissingAttachmentWarning(part.fileName, sha, blobRef == null))
                        part.toArchivedPartEntity(encrypted = null)
                    }
                }
            }
        } catch (t: Throwable) {
            deleteWrittenTinkAttachments(attachmentCrypto, writtenPaths)
            throw t
        }
    return RestoredVaultMmsPartsResult(
        entities = entities,
        attachmentsRestored = attachmentsRestored,
        missingAttachments = missingAttachments,
        warnings = warnings,
    )
}

internal fun deleteWrittenTinkAttachments(
    attachmentCrypto: TinkStreamingAttachmentCrypto?,
    relativePaths: Iterable<String>,
) {
    if (attachmentCrypto == null) return
    for (path in relativePaths) {
        runCatching { attachmentCrypto.deleteCiphertextAttachment(path) }
    }
}

@Suppress("TooGenericExceptionCaught")
internal fun streamSidecarBlobToTinkAttachment(
    blobSource: SidecarBlobSource,
    blobRef: SidecarBlobReference,
    blobSha256: String,
    attachmentCrypto: TinkStreamingAttachmentCrypto,
    associatedData: String,
): EncryptedAttachmentMetadata {
    val pipedOut = PipedOutputStream()
    val pipedIn = PipedInputStream(pipedOut, PIPE_BUFFER_BYTES)
    val producerError = AtomicReference<Throwable?>(null)
    val producerThread = startSidecarDecryptProducer(pipedOut, blobSource, blobRef, blobSha256, producerError)
    var metadata: EncryptedAttachmentMetadata? = null
    try {
        metadata =
            attachmentCrypto.encryptAndVerifyAttachment(
                plaintextSource = pipedIn,
                associatedData = associatedData,
            )
        pipedIn.close()
    } catch (e: CancellationException) {
        runCatching { pipedIn.close() }
        producerThread.interrupt()
        producerThread.join(PRODUCER_JOIN_TIMEOUT_MS)
        metadata?.let { runCatching { attachmentCrypto.deleteCiphertextAttachment(it.relativeFilePath) } }
        throw e
    } catch (t: Throwable) {
        val upstreamBeforeClose = producerError.get()
        runCatching { pipedIn.close() }
        producerThread.interrupt()
        producerThread.join(PRODUCER_JOIN_TIMEOUT_MS)
        metadata?.let { runCatching { attachmentCrypto.deleteCiphertextAttachment(it.relativeFilePath) } }
        if (upstreamBeforeClose != null) {
            upstreamBeforeClose.addSuppressed(t)
            throw IOException("Failed to decrypt sidecar blob during Vault/Trash restore", upstreamBeforeClose)
        }
        throw t
    }
    producerThread.join(PRODUCER_JOIN_TIMEOUT_MS)
    if (producerThread.isAlive) {
        producerThread.interrupt()
        metadata?.let { attachmentCrypto.deleteCiphertextAttachment(it.relativeFilePath) }
        throw IOException("Timed out waiting for sidecar blob producer verification during Vault/Trash restore")
    }
    val upstream = producerError.get()
    if (upstream != null) {
        metadata?.let { attachmentCrypto.deleteCiphertextAttachment(it.relativeFilePath) }
        throw IOException("Sidecar blob integrity verification failed during Vault/Trash restore", upstream)
    }
    return requireNotNull(metadata)
}

@Suppress("TooGenericExceptionCaught")
private fun startSidecarDecryptProducer(
    pipedOut: PipedOutputStream,
    blobSource: SidecarBlobSource,
    blobRef: SidecarBlobReference,
    blobSha256: String,
    producerError: AtomicReference<Throwable?>,
): Thread {
    val originUuid = UUID.fromString(blobRef.originBackupId)
    return Thread(
        {
            try {
                pipedOut.use { out ->
                    blobSource.openBlobInputStream(blobSha256).use { encryptedIn ->
                        SidecarBlobCipher.decryptBlob(
                            ciphertextInput = encryptedIn,
                            plaintextOutput = out,
                            keyBase64 = blobRef.keyBase64,
                            expectedSha256Hex = blobSha256,
                            originBackupId = originUuid,
                        )
                    }
                }
            } catch (t: Throwable) {
                producerError.set(t)
                runCatching { pipedOut.close() }
            }
        },
        "psms-blob-to-tink",
    ).also { it.start() }
}

internal fun formatMissingAttachmentWarning(
    fileName: String?,
    sha256Hex: String,
    missingKeyInManifest: Boolean,
): String {
    val label = fileName?.takeIf { it.isNotBlank() } ?: sha256Hex
    return if (missingKeyInManifest) {
        "Missing sidecar blob key in manifest for attachment '$label'. Restored text metadata only."
    } else {
        "Sidecar blobs/ folder or attachment '$label' was not found. " +
            "Restored SMS and MMS text metadata only; copy the blobs/ folder alongside the .psmsbak file to restore media attachments."
    }
}

private fun hashProviderPartStream(
    providerGateway: TelephonyProviderGateway,
    partId: Long,
): Pair<String?, Long> =
    runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        providerGateway.openMmsPartInputStream(partId).use { input ->
            val buf = ByteArray(HASH_BUFFER_BYTES)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                if (read > 0) {
                    digest.update(buf, 0, read)
                    total += read
                }
            }
        }
        digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) } to total
    }.getOrDefault(null to 0L)
