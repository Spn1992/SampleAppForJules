package com.mysmsapp.privatesms.feature.backup.worker

import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.EncryptedBlobResult
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.StagedSidecarBlobPayload
import com.mysmsapp.privatesms.feature.backup.MmsMessageBackupSource
import com.mysmsapp.privatesms.feature.backup.MmsPartBackupSource
import com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex
import com.mysmsapp.privatesms.feature.backup.storageIdOrNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.InputStream
import java.util.UUID

internal const val DEFAULT_MAX_CONCURRENT_LOCAL_SIDECAR_BLOBS = 4

/**
 * Coordinates bounded concurrent hashing, AES-GCM encryption, and SAF sidecar blob writes across
 * standard MMS and vault/trash MMS attachment workers:
 * - Caps concurrent plaintext stream reads, staging buffers/files, and SAF writes via [ioSemaphore].
 * - Coalesces concurrent work on identical SHA-256 digests so each unique blob is encrypted and
 *   written via [SafBlobIndex.writeBlobStream] at most once, with accurate [SidecarBlobCountsDelta].
 * - Synchronizes all reads/writes to [referencedBlobTable] without holding locks across I/O.
 */
internal data class SidecarBlobStagingConfig(
    val inMemoryStageLimitBytes: Int = SidecarBlobCipher.DEFAULT_STAGE_IN_MEMORY_LIMIT_BYTES,
    val stagingDirectory: File? = null,
)

internal class SidecarBlobEncryptCoordinator(
    private val blobIndex: SafBlobIndex,
    private val existingBlobRefs: Map<String, SidecarBlobReference>,
    private val referencedBlobTable: MutableMap<String, SidecarBlobReference>,
    private val backupId: UUID,
    val maxConcurrency: Int = DEFAULT_MAX_CONCURRENT_LOCAL_SIDECAR_BLOBS,
    private val stagingConfig: SidecarBlobStagingConfig = SidecarBlobStagingConfig(),
) {
    init {
        require(maxConcurrency >= 1) { "maxConcurrency must be >= 1" }
    }

    private val ioSemaphore = Semaphore(maxConcurrency)
    private val stateLock = Any()
    private val inFlightBySha = HashMap<String, CompletableDeferred<SidecarBlobReference>>()

    private sealed interface DigestClaim {
        data object AlreadyRecorded : DigestClaim

        data class Join(
            val deferred: CompletableDeferred<SidecarBlobReference>,
        ) : DigestClaim

        data class Owner(
            val deferred: CompletableDeferred<SidecarBlobReference>,
        ) : DigestClaim
    }

    private sealed interface StageAndEncryptOutcome {
        data class Completed(
            val resolved: ResolvedSidecarBlob,
        ) : StageAndEncryptOutcome

        data class AwaitInFlight(
            val sha256Hex: String,
            val plaintextByteSize: Long,
            val deferred: CompletableDeferred<SidecarBlobReference>,
        ) : StageAndEncryptOutcome
    }

    suspend fun hashAndEnsureSidecarBlobEncryptedSuspend(
        contentType: String,
        openPlaintextStream: () -> InputStream,
    ): ResolvedSidecarBlob {
        val outcome =
            ioSemaphore.withPermit {
                currentCoroutineContext().ensureActive()
                val staged =
                    openPlaintextStream().use { plaintextStream ->
                        SidecarBlobCipher.stageAndHashBlob(
                            plaintextInput = plaintextStream,
                            inMemoryLimitBytes = stagingConfig.inMemoryStageLimitBytes,
                            stagingDirectory = stagingConfig.stagingDirectory,
                        )
                    }
                staged.use { payload ->
                    currentCoroutineContext().ensureActive()
                    processStagedPayloadUnderPermit(
                        contentType = contentType,
                        payload = payload,
                    )
                }
            }
        return when (outcome) {
            is StageAndEncryptOutcome.Completed -> outcome.resolved
            is StageAndEncryptOutcome.AwaitInFlight -> {
                outcome.deferred.await()
                ResolvedSidecarBlob(
                    sha256Hex = outcome.sha256Hex,
                    plaintextByteSize = outcome.plaintextByteSize,
                    delta = SidecarBlobCountsDelta(),
                )
            }
        }
    }

    suspend fun ensureSidecarBlobEncryptedSuspend(
        sha256Hex: String,
        contentType: String,
        openPlaintextStream: () -> InputStream,
    ): SidecarBlobCountsDelta {
        val normalizedSha = sha256Hex.lowercase()
        return when (val claim = claimDigest(normalizedSha)) {
            DigestClaim.AlreadyRecorded -> SidecarBlobCountsDelta()
            is DigestClaim.Join -> {
                claim.deferred.await()
                SidecarBlobCountsDelta()
            }
            is DigestClaim.Owner ->
                completeOwnedKnownSha(
                    normalizedSha = normalizedSha,
                    contentType = contentType,
                    openPlaintextStream = openPlaintextStream,
                    ownedDeferred = claim.deferred,
                )
        }
    }

    private fun processStagedPayloadUnderPermit(
        contentType: String,
        payload: StagedSidecarBlobPayload,
    ): StageAndEncryptOutcome {
        val normalizedSha = payload.sha256Hex
        return when (val claim = claimDigest(normalizedSha)) {
            DigestClaim.AlreadyRecorded ->
                StageAndEncryptOutcome.Completed(
                    ResolvedSidecarBlob(
                        sha256Hex = normalizedSha,
                        plaintextByteSize = payload.plaintextSizeBytes,
                        delta = SidecarBlobCountsDelta(),
                    ),
                )
            is DigestClaim.Join ->
                StageAndEncryptOutcome.AwaitInFlight(
                    sha256Hex = normalizedSha,
                    plaintextByteSize = payload.plaintextSizeBytes,
                    deferred = claim.deferred,
                )
            is DigestClaim.Owner -> {
                val delta =
                    completeOwnedStagedPayload(
                        normalizedSha = normalizedSha,
                        contentType = contentType,
                        payload = payload,
                        ownedDeferred = claim.deferred,
                    )
                StageAndEncryptOutcome.Completed(
                    ResolvedSidecarBlob(
                        sha256Hex = normalizedSha,
                        plaintextByteSize = payload.plaintextSizeBytes,
                        delta = delta,
                    ),
                )
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun completeOwnedStagedPayload(
        normalizedSha: String,
        contentType: String,
        payload: StagedSidecarBlobPayload,
        ownedDeferred: CompletableDeferred<SidecarBlobReference>,
    ): SidecarBlobCountsDelta =
        try {
            val reusableRef = findReusableRef(normalizedSha)
            if (reusableRef != null) {
                finishDigestSuccess(normalizedSha, reusableRef, ownedDeferred)
                SidecarBlobCountsDelta(existingSkipped = 1)
            } else {
                val keyBase64 = SidecarBlobCipher.generateBlobKeyBase64()
                val storageId = SidecarBlobCipher.blobStorageId(normalizedSha, backupId, keyBase64)
                var encryptedResult: EncryptedBlobResult? = null
                blobIndex.writeBlobStream(storageId) { blobOut ->
                    encryptedResult =
                        payload.encryptTo(
                            ciphertextOutput = blobOut,
                            backupId = backupId,
                            keyBase64 = keyBase64,
                        )
                }
                val result = checkNotNull(encryptedResult) { "Sidecar blob encryption produced no result" }
                val newRef = buildBlobReference(result, contentType)
                finishDigestSuccess(normalizedSha, newRef, ownedDeferred)
                SidecarBlobCountsDelta(newlyEncrypted = 1)
            }
        } catch (t: Throwable) {
            finishDigestFailure(normalizedSha, ownedDeferred, t)
            throw t
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun completeOwnedKnownSha(
        normalizedSha: String,
        contentType: String,
        openPlaintextStream: () -> InputStream,
        ownedDeferred: CompletableDeferred<SidecarBlobReference>,
    ): SidecarBlobCountsDelta =
        try {
            ioSemaphore.withPermit {
                currentCoroutineContext().ensureActive()
                val reusableRef = findReusableRef(normalizedSha)
                if (reusableRef != null) {
                    finishDigestSuccess(normalizedSha, reusableRef, ownedDeferred)
                    SidecarBlobCountsDelta(existingSkipped = 1)
                } else {
                    val keyBase64 = SidecarBlobCipher.generateBlobKeyBase64()
                    val storageId = SidecarBlobCipher.blobStorageId(normalizedSha, backupId, keyBase64)
                    var encryptedResult: EncryptedBlobResult? = null
                    blobIndex.writeBlobStream(storageId) { blobOut ->
                        openPlaintextStream().use { plaintextStream ->
                            encryptedResult =
                                SidecarBlobCipher.encryptBlob(
                                    plaintextInput = plaintextStream,
                                    ciphertextOutput = blobOut,
                                    expectedSha256Hex = normalizedSha,
                                    backupId = backupId,
                                    keyBase64 = keyBase64,
                                )
                        }
                    }
                    val result = checkNotNull(encryptedResult) { "Sidecar blob encryption produced no result" }
                    val newRef = buildBlobReference(result, contentType)
                    finishDigestSuccess(normalizedSha, newRef, ownedDeferred)
                    SidecarBlobCountsDelta(newlyEncrypted = 1)
                }
            }
        } catch (t: Throwable) {
            finishDigestFailure(normalizedSha, ownedDeferred, t)
            throw t
        }

    private fun claimDigest(normalizedSha: String): DigestClaim =
        synchronized(stateLock) {
            if (referencedBlobTable.containsKey(normalizedSha)) {
                return@synchronized DigestClaim.AlreadyRecorded
            }
            val existing = inFlightBySha[normalizedSha]
            if (existing != null) {
                return@synchronized DigestClaim.Join(existing)
            }
            val owned = CompletableDeferred<SidecarBlobReference>()
            inFlightBySha[normalizedSha] = owned
            DigestClaim.Owner(owned)
        }

    private fun findReusableRef(normalizedSha: String): SidecarBlobReference? {
        val reusableRef = existingBlobRefs[normalizedSha] ?: return null
        val reusableStorageId = reusableRef.storageIdOrNull() ?: return null
        return reusableRef.takeIf { blobIndex.contains(reusableStorageId) }
    }

    private fun finishDigestSuccess(
        normalizedSha: String,
        ref: SidecarBlobReference,
        ownedDeferred: CompletableDeferred<SidecarBlobReference>,
    ) {
        synchronized(stateLock) {
            referencedBlobTable[normalizedSha] = ref
            if (inFlightBySha[normalizedSha] === ownedDeferred) {
                inFlightBySha.remove(normalizedSha)
            }
        }
        ownedDeferred.complete(ref)
    }

    private fun finishDigestFailure(
        normalizedSha: String,
        ownedDeferred: CompletableDeferred<SidecarBlobReference>,
        failure: Throwable,
    ) {
        synchronized(stateLock) {
            if (inFlightBySha[normalizedSha] === ownedDeferred) {
                inFlightBySha.remove(normalizedSha)
            }
        }
        ownedDeferred.completeExceptionally(failure)
    }

    private fun buildBlobReference(
        result: EncryptedBlobResult,
        contentType: String,
    ): SidecarBlobReference =
        SidecarBlobReference(
            sha256Hex = result.sha256Hex,
            keyBase64 = result.keyBase64,
            originBackupId = result.originBackupId.toString(),
            plaintextSizeBytes = result.plaintextSizeBytes,
            encryptedSizeBytes = result.encryptedSizeBytes,
            contentType = contentType,
        )
}

/**
 * Processes [source] items with bounded concurrency up to [windowSize] in-flight tasks while
 * invoking [onResultInOrder] strictly sequentially in exact source emission order on the caller's
 * coroutine. Any error in [transform], [source], or [onResultInOrder] cancels sibling workers
 * promptly and propagates the first fatal exception.
 */
internal suspend fun <S, R> processOrderedWithBoundedConcurrency(
    source: Flow<S>,
    maxConcurrency: Int,
    windowSize: Int = (maxConcurrency * 2).coerceAtLeast(1),
    transform: suspend (S) -> R,
    onResultInOrder: suspend (R) -> Unit,
) {
    require(maxConcurrency >= 1) { "maxConcurrency must be >= 1" }
    require(windowSize >= 1) { "windowSize must be >= 1" }
    if (maxConcurrency == 1) {
        source.collect { item ->
            currentCoroutineContext().ensureActive()
            onResultInOrder(transform(item))
        }
        return
    }
    coroutineScope {
        val inFlightChannel = Channel<Deferred<R>>(capacity = windowSize)
        val producerJob =
            launch {
                try {
                    source.collect { item ->
                        currentCoroutineContext().ensureActive()
                        val deferred = async { transform(item) }
                        inFlightChannel.send(deferred)
                    }
                } finally {
                    inFlightChannel.close()
                }
            }
        for (deferred in inFlightChannel) {
            onResultInOrder(deferred.await())
        }
        producerJob.join()
    }
}

internal data class PreparedStandardMmsRecord(
    val threadId: Long?,
    val record: MmsMessageRecord,
    val newlyEncrypted: Int,
    val existingSkipped: Int,
)

internal suspend fun resolveStandardMmsRecordSuspend(
    mmsSource: MmsMessageBackupSource,
    sidecarCoordinator: SidecarBlobEncryptCoordinator,
    includeMmsAttachments: Boolean,
): PreparedStandardMmsRecord {
    val resolvedPartEntries =
        if (sidecarCoordinator.maxConcurrency > 1 && mmsSource.parts.size > 1) {
            coroutineScope {
                mmsSource.parts
                    .map { part ->
                        async {
                            resolveStandardMmsPartSuspend(
                                part = part,
                                sidecarCoordinator = sidecarCoordinator,
                                includeMmsAttachments = includeMmsAttachments,
                            )
                        }
                    }.awaitAll()
            }
        } else {
            mmsSource.parts.map { part ->
                resolveStandardMmsPartSuspend(
                    part = part,
                    sidecarCoordinator = sidecarCoordinator,
                    includeMmsAttachments = includeMmsAttachments,
                )
            }
        }
    val resolvedParts = ArrayList<MmsPartRecord>(resolvedPartEntries.size)
    var newlyEncrypted = 0
    var existingSkipped = 0
    for (entry in resolvedPartEntries) {
        if (entry != null) {
            resolvedParts.add(entry.first)
            newlyEncrypted += entry.second.newlyEncrypted
            existingSkipped += entry.second.existingSkipped
        }
    }
    return PreparedStandardMmsRecord(
        threadId = mmsSource.threadId,
        record =
            MmsMessageRecord(
                timestampEpochMs = mmsSource.timestampEpochMs,
                messageBox = mmsSource.messageBox,
                messageId = mmsSource.messageId,
                subject = mmsSource.subject,
                addresses = mmsSource.addresses,
                parts = resolvedParts,
                simSlot = mmsSource.simSlot,
                isStarred = mmsSource.isStarred,
                category = mmsSource.category,
                labels = mmsSource.labels,
                providerMessageId = mmsSource.providerMessageId,
            ),
        newlyEncrypted = newlyEncrypted,
        existingSkipped = existingSkipped,
    )
}

private suspend fun resolveStandardMmsPartSuspend(
    part: MmsPartBackupSource,
    sidecarCoordinator: SidecarBlobEncryptCoordinator,
    includeMmsAttachments: Boolean,
): Pair<MmsPartRecord, SidecarBlobCountsDelta>? {
    val streamOpener = part.openBinaryStream
    return if (streamOpener != null && includeMmsAttachments) {
        val resolvedBlob =
            sidecarCoordinator.hashAndEnsureSidecarBlobEncryptedSuspend(
                contentType = part.contentType,
                openPlaintextStream = streamOpener,
            )
        MmsPartRecord(
            seq = part.seq,
            contentType = part.contentType,
            fileName = part.fileName,
            inlineText = part.inlineText,
            blobSha256 = resolvedBlob.sha256Hex,
            byteSize = resolvedBlob.plaintextByteSize,
        ) to resolvedBlob.delta
    } else if (streamOpener == null) {
        val textBytes =
            part.inlineText
                ?.toByteArray(Charsets.UTF_8)
                ?.size
                ?.toLong() ?: 0L
        MmsPartRecord(
            seq = part.seq,
            contentType = part.contentType,
            fileName = part.fileName,
            inlineText = part.inlineText,
            blobSha256 = null,
            byteSize = textBytes,
        ) to SidecarBlobCountsDelta()
    } else {
        null
    }
}
