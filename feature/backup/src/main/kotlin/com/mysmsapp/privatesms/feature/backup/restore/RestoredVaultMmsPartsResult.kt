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
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.MmsMetadataKeyInput
import com.mysmsapp.privatesms.feature.backup.MmsPartMetadataDescriptor
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

private const val PIPE_BUFFER_BYTES = 64 * 1024
private const val PIPE_BRIDGE_PARALLELISM = 2
private const val HASH_BUFFER_BYTES = 16 * 1024

internal data class RestoredVaultMmsPartsResult(
    val entities: List<ArchivedMmsPartEntity>,
    val attachmentsRestored: Int,
    val missingAttachments: Int,
    val warnings: List<String>,
)

/**
 * Two-phase lazy MMS deduplication index over existing [TelephonyProviderGateway] MMS rows.
 *
 * Phase 1 scans provider MMS metadata once per restore session and groups candidates by
 * [RestoreFingerprinter.mmsMetadataKey] without opening any binary part stream.
 * Phase 2 computes and memoizes full payload-hashed [providerMmsRecordToFingerprint] digests
 * only for candidates whose metadata key collides with an incoming record (or lazily on a
 * cache miss in [findProviderIdByFingerprint]).
 */
internal class LazyProviderMmsIndex(
    private val gateway: TelephonyProviderGateway,
    private val fingerprinter: RestoreFingerprinter = RestoreFingerprinter(),
) {
    private var candidatesByMetadataKey: MutableMap<String, MutableList<ProviderMmsRecord>>? = null
    private val fingerprintByPduId = HashMap<Long, String>()
    private val providerIdByFingerprint = HashMap<String, Long>()
    private var allMaterialized = false

    fun containsDuplicate(
        record: MmsMessageRecord,
        fingerprint: String = MessageDeduplicator.mmsFingerprint(record),
    ): Boolean {
        if (providerIdByFingerprint.containsKey(fingerprint)) return true
        val metadataKey = mmsMessageRecordToMetadataKey(record, fingerprinter)
        val candidates = ensureMetadataIndex()[metadataKey] ?: return false
        for (candidate in candidates) {
            if (fingerprintForCandidate(candidate) == fingerprint) {
                return true
            }
        }
        return false
    }

    fun recordInserted(
        fingerprint: String,
        providerId: Long,
    ) {
        providerIdByFingerprint[fingerprint] = providerId
    }

    fun findProviderIdByFingerprint(fingerprint: String): Long? {
        providerIdByFingerprint[fingerprint]?.let { return it }
        if (allMaterialized) return null
        val index = ensureMetadataIndex()
        for (candidates in index.values) {
            for (candidate in candidates) {
                if (fingerprintForCandidate(candidate) == fingerprint) {
                    return candidate.pdu.originalPduId
                }
            }
        }
        allMaterialized = true
        return null
    }

    private fun ensureMetadataIndex(): MutableMap<String, MutableList<ProviderMmsRecord>> {
        candidatesByMetadataKey?.let { return it }
        val grouped = HashMap<String, MutableList<ProviderMmsRecord>>()
        runCatching {
            gateway.openMmsRecordStream().use { stream ->
                for (mms in stream.asSequence()) {
                    val key = providerMmsRecordToMetadataKey(mms, fingerprinter)
                    grouped.getOrPut(key) { mutableListOf() }.add(mms)
                }
            }
        }
        candidatesByMetadataKey = grouped
        return grouped
    }

    private fun fingerprintForCandidate(candidate: ProviderMmsRecord): String {
        val pduId = candidate.pdu.originalPduId
        fingerprintByPduId[pduId]?.let { return it }
        val fp = providerMmsRecordToFingerprint(candidate, gateway)
        fingerprintByPduId[pduId] = fp
        providerIdByFingerprint.putIfAbsent(fp, pduId)
        return fp
    }
}

internal fun providerMmsRecordToMetadataKey(
    record: ProviderMmsRecord,
    fingerprinter: RestoreFingerprinter = RestoreFingerprinter(),
): String =
    fingerprinter.mmsMetadataKey(
        MmsMetadataKeyInput(
            messageId = record.pdu.messageIdHeader,
            timestamp = EpochMillis.fromMmsProvider(record.pdu.dateSeconds),
            messageBox = record.pdu.msgBox,
            subject = record.pdu.subject,
            addresses = record.addresses.map { MmsAddressRole(type = it.addrType, address = it.address) },
            parts =
                record.parts.map { part ->
                    MmsPartMetadataDescriptor(
                        contentType = part.contentType,
                        fileName =
                            RestoreFingerprinter.coalescePartFileName(
                                fileName = part.fileName,
                                name = part.name,
                                contentLocation = part.contentLocation,
                            ),
                    )
                },
        ),
    )

internal fun mmsMessageRecordToMetadataKey(
    record: MmsMessageRecord,
    fingerprinter: RestoreFingerprinter = RestoreFingerprinter(),
): String =
    fingerprinter.mmsMetadataKey(
        MmsMetadataKeyInput(
            messageId = record.messageId,
            timestamp = EpochMillis(record.timestampEpochMs),
            messageBox = record.messageBox,
            subject = record.subject,
            addresses = record.addresses.map { MmsAddressRole(type = it.type, address = it.address) },
            parts =
                record.parts.map { part ->
                    MmsPartMetadataDescriptor(
                        contentType = part.contentType,
                        fileName = part.fileName,
                    )
                },
        ),
    )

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

internal suspend fun buildProviderMmsEnvelopeForRestore(
    record: MmsMessageRecord,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
    warnings: MutableList<String>,
    plaintextAttachmentSource: PlaintextAttachmentSource? = null,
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
            val (entry, isMissing) =
                buildProviderMmsPartEntry(
                    idx = idx,
                    part = part,
                    blobTable = blobTable,
                    blobSource = blobSource,
                    plaintextAttachmentSource = plaintextAttachmentSource,
                    warnings = warnings,
                )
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

@Suppress("LongParameterList")
private suspend fun buildProviderMmsPartEntry(
    idx: Int,
    part: MmsPartRecord,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
    plaintextAttachmentSource: PlaintextAttachmentSource?,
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
    val encryptedAvailable = blobRef != null && blobSource != null && blobSource.blobExistsSuspend(sha)
    val plaintextAvailable = !encryptedAvailable && plaintextAttachmentSource?.attachmentExists(sha) == true
    if (encryptedAvailable || plaintextAvailable) {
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
internal suspend fun restoreVaultTrashMmsParts(
    parts: List<ArchivedMmsPartRecord>,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource?,
    attachmentCrypto: TinkStreamingAttachmentCrypto?,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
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
                    if (canDecrypt && blobSource.blobExistsSuspend(sha)) {
                        val aad = part.associatedData?.takeIf { it.isNotBlank() } ?: "restored:vault-mms:$sha:${part.seqOrder}"
                        val encryptedMeta =
                            streamSidecarBlobToTinkAttachment(
                                blobSource = blobSource,
                                blobRef = blobRef,
                                blobSha256 = sha,
                                attachmentCrypto = attachmentCrypto,
                                associatedData = aad,
                                ioDispatcher = ioDispatcher,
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

@OptIn(ExperimentalCoroutinesApi::class)
private fun resolvePipeBridgeDispatcher(ioDispatcher: CoroutineDispatcher): CoroutineDispatcher {
    // Single-threaded test dispatchers would deadlock a blocking PipedInputStream/PipedOutputStream
    // bridge when payloads exceed the 64 KiB pipe buffer.
    val base =
        if (ioDispatcher.javaClass.name.startsWith("kotlinx.coroutines.test.")) {
            Dispatchers.IO
        } else {
            ioDispatcher
        }
    return base.limitedParallelism(PIPE_BRIDGE_PARALLELISM)
}

@Suppress("TooGenericExceptionCaught", "LongParameterList", "LongMethod")
internal suspend fun streamSidecarBlobToTinkAttachment(
    blobSource: SidecarBlobSource,
    blobRef: SidecarBlobReference,
    blobSha256: String,
    attachmentCrypto: TinkStreamingAttachmentCrypto,
    associatedData: String,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    attachmentFileStem: String? = null,
    subdirectory: String = TinkStreamingAttachmentCrypto.VAULT_ATTACHMENTS_DIR_NAME,
    restoreContextLabel: String = "Vault/Trash restore",
): EncryptedAttachmentMetadata {
    val originUuid = UUID.fromString(blobRef.originBackupId)
    val bridgeDispatcher = resolvePipeBridgeDispatcher(ioDispatcher)
    val pipedOut = PipedOutputStream()
    val pipedIn = PipedInputStream(pipedOut, PIPE_BUFFER_BYTES)
    val producerError = AtomicReference<Throwable?>(null)
    val activeEncryptedIn = AtomicReference<java.io.InputStream?>(null)
    var metadata: EncryptedAttachmentMetadata? = null

    return coroutineScope {
        val cancelWatcher =
            launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    runCatching { activeEncryptedIn.getAndSet(null)?.close() }
                    runCatching { pipedIn.close() }
                    runCatching { pipedOut.close() }
                }
            }
        val producerJob =
            launchSidecarDecryptProducer(
                dispatcher = bridgeDispatcher,
                pipedOut = pipedOut,
                blobSource = blobSource,
                blobRef = blobRef,
                blobSha256 = blobSha256,
                originUuid = originUuid,
                producerError = producerError,
                activeEncryptedIn = activeEncryptedIn,
            )
        try {
            try {
                withContext(bridgeDispatcher) {
                    try {
                        metadata =
                            if (attachmentFileStem != null) {
                                attachmentCrypto.encryptAndVerifyAttachment(
                                    plaintextSource = pipedIn,
                                    associatedData = associatedData,
                                    attachmentFileStem = attachmentFileStem,
                                    subdirectory = subdirectory,
                                )
                            } else {
                                attachmentCrypto.encryptAndVerifyAttachment(
                                    plaintextSource = pipedIn,
                                    associatedData = associatedData,
                                    subdirectory = subdirectory,
                                )
                            }
                    } finally {
                        runCatching { pipedIn.close() }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val upstreamBeforeClose = producerError.get()
                cleanupPipeAndProducer(activeEncryptedIn, pipedIn, pipedOut, producerJob, attachmentCrypto, metadata)
                if (!coroutineContext.isActive) {
                    coroutineContext.ensureActive()
                }
                val upstream = upstreamBeforeClose ?: producerError.get()
                if (upstream != null) {
                    upstream.addSuppressed(t)
                    throw IOException("Failed to decrypt sidecar blob during $restoreContextLabel", upstream)
                }
                throw t
            }
            currentCoroutineContext().ensureActive()
            producerJob.join()
            val upstream = producerError.get()
            if (upstream != null) {
                metadata?.let { runCatching { attachmentCrypto.deleteCiphertextAttachment(it.relativeFilePath) } }
                throw IOException("Sidecar blob integrity verification failed during $restoreContextLabel", upstream)
            }
            requireNotNull(metadata)
        } catch (e: CancellationException) {
            cleanupPipeAndProducer(activeEncryptedIn, pipedIn, pipedOut, producerJob, attachmentCrypto, metadata)
            throw e
        } finally {
            cancelWatcher.cancel()
        }
    }
}

@Suppress("LongParameterList")
private suspend fun cleanupPipeAndProducer(
    activeEncryptedIn: AtomicReference<java.io.InputStream?>,
    pipedIn: PipedInputStream,
    pipedOut: PipedOutputStream,
    producerJob: Job,
    attachmentCrypto: TinkStreamingAttachmentCrypto,
    metadata: EncryptedAttachmentMetadata?,
) {
    runCatching { activeEncryptedIn.getAndSet(null)?.close() }
    runCatching { pipedIn.close() }
    runCatching { pipedOut.close() }
    producerJob.cancel()
    withContext(NonCancellable) {
        producerJob.join()
        metadata?.let { runCatching { attachmentCrypto.deleteCiphertextAttachment(it.relativeFilePath) } }
    }
}

@Suppress("TooGenericExceptionCaught", "LongParameterList")
private fun CoroutineScope.launchSidecarDecryptProducer(
    dispatcher: CoroutineDispatcher,
    pipedOut: PipedOutputStream,
    blobSource: SidecarBlobSource,
    blobRef: SidecarBlobReference,
    blobSha256: String,
    originUuid: UUID,
    producerError: AtomicReference<Throwable?>,
    activeEncryptedIn: AtomicReference<java.io.InputStream?>,
): Job =
    launch(dispatcher) {
        try {
            blobSource.openBlobInputStreamSuspend(blobSha256).use { encryptedIn ->
                activeEncryptedIn.set(encryptedIn)
                if (!isActive) {
                    runCatching { activeEncryptedIn.getAndSet(null)?.close() }
                    throw CancellationException("Sidecar decrypt producer cancelled before read")
                }
                try {
                    SidecarBlobCipher.decryptBlob(
                        ciphertextInput = encryptedIn,
                        plaintextOutput = pipedOut,
                        keyBase64 = blobRef.keyBase64,
                        expectedSha256Hex = blobSha256,
                        originBackupId = originUuid,
                    )
                } finally {
                    activeEncryptedIn.compareAndSet(encryptedIn, null)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            producerError.set(t)
        } finally {
            runCatching { pipedOut.close() }
        }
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
