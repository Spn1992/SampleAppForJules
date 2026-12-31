@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup.saf

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupRetentionPolicy
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.ExtractedManifestBlobs
import com.mysmsapp.privatesms.feature.backup.MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.readBytesBounded
import com.mysmsapp.privatesms.feature.backup.storageIdOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.FileNotFoundException
import java.io.PushbackInputStream
import java.security.GeneralSecurityException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

internal data class SafParallelIoContext(
    val gateway: SafTreeGateway,
    val streamingEngine: StreamingBackupEngine,
    val slot1Argon2Mutex: Mutex,
    val logger: PrivacySafeLogger,
    val maxConcurrentSafOperations: Int,
)

private sealed interface ArchiveScanOutcome {
    data class Success(
        val extracted: ExtractedManifestBlobs,
    ) : ArchiveScanOutcome

    data object Failed : ArchiveScanOutcome
}

internal suspend fun verifyReferencedSidecarBlobsParallel(
    io: SafParallelIoContext,
    treeUri: String,
    extractedBlobs: ExtractedManifestBlobs,
): Int {
    if (extractedBlobs.referencedBlobShas.isEmpty()) {
        return 0
    }
    val blobIndex = io.gateway.openBlobIndex(treeUri)
    val semaphore = Semaphore(io.maxConcurrentSafOperations)
    val verifiedCount = AtomicInteger(0)
    coroutineScope {
        for (sha in extractedBlobs.referencedBlobShas) {
            semaphore.acquire()
            val job =
                launch {
                    currentCoroutineContext().ensureActive()
                    verifySingleSidecarBlob(
                        sha = sha,
                        extractedBlobs = extractedBlobs,
                        blobIndex = blobIndex,
                    )
                    verifiedCount.incrementAndGet()
                }
            job.invokeOnCompletion { semaphore.release() }
        }
    }
    return verifiedCount.get()
}

private suspend fun verifySingleSidecarBlob(
    sha: String,
    extractedBlobs: ExtractedManifestBlobs,
    blobIndex: SafBlobIndex,
) {
    val blobRef =
        extractedBlobs.blobReferencesBySha[sha]
            ?: throw GeneralSecurityException(
                "Backup manifest is missing sidecar blob key reference",
            )
    val storageId = blobRef.storageIdOrNull()
    val resolvedBlobId =
        when {
            storageId != null && blobIndex.contains(storageId) -> storageId
            blobIndex.contains(sha) -> sha
            else -> throw FileNotFoundException(SafStorageErrorMessages.ATTACHMENT_NOT_FOUND)
        }
    val originBackupId =
        try {
            UUID.fromString(blobRef.originBackupId)
        } catch (e: IllegalArgumentException) {
            throw GeneralSecurityException("Malformed sidecar blob originBackupId UUID", e)
        }
    currentCoroutineContext().ensureActive()
    blobIndex.openInputStream(resolvedBlobId).use { blobStream ->
        currentCoroutineContext().ensureActive()
        SidecarBlobCipher.verifyBlob(
            ciphertextInput = blobStream,
            keyBase64 = blobRef.keyBase64,
            expectedSha256Hex = sha,
            originBackupId = originBackupId,
        )
    }
}

@Suppress("LongParameterList")
internal suspend fun scanRetainedArchiveBlobsParallel(
    io: SafParallelIoContext,
    treeUri: String,
    archivesToScan: List<SafArchiveEntry>,
    existingOnDisk: Set<String>,
    passphrase: CharArray,
    recoveryKey: RecoveryKey,
    retentionPolicy: BackupRetentionPolicy?,
): RetainedArchiveBlobScan {
    val outcomesByIndex = ConcurrentHashMap<Int, ArchiveScanOutcome>(archivesToScan.size)
    val resolvedShas = ConcurrentHashMap.newKeySet<String>()
    val parallelStartIndex =
        probeNewestArchiveIfPreScan(
            io = io,
            treeUri = treeUri,
            archivesToScan = archivesToScan,
            existingOnDisk = existingOnDisk,
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            retentionPolicy = retentionPolicy,
            outcomesByIndex = outcomesByIndex,
            resolvedShas = resolvedShas,
        )
    if (parallelStartIndex == null) {
        return mergeRetainedArchiveScanOutcomes(archivesToScan, outcomesByIndex, existingOnDisk)
    }
    if (parallelStartIndex < archivesToScan.size) {
        scanArchiveRangeParallel(
            io = io,
            treeUri = treeUri,
            archivesToScan = archivesToScan,
            startIndex = parallelStartIndex,
            existingOnDisk = existingOnDisk,
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            earlyExitEnabled = retentionPolicy != null,
            outcomesByIndex = outcomesByIndex,
            resolvedShas = resolvedShas,
        )
    }
    currentCoroutineContext().ensureActive()
    return mergeRetainedArchiveScanOutcomes(archivesToScan, outcomesByIndex, existingOnDisk)
}

@Suppress("LongParameterList")
private suspend fun probeNewestArchiveIfPreScan(
    io: SafParallelIoContext,
    treeUri: String,
    archivesToScan: List<SafArchiveEntry>,
    existingOnDisk: Set<String>,
    passphrase: CharArray,
    recoveryKey: RecoveryKey,
    retentionPolicy: BackupRetentionPolicy?,
    outcomesByIndex: MutableMap<Int, ArchiveScanOutcome>,
    resolvedShas: MutableSet<String>,
): Int? {
    if (retentionPolicy == null) return 0
    val firstOutcome = scanSingleRetainedArchiveOutcome(io, treeUri, archivesToScan[0], passphrase, recoveryKey)
    outcomesByIndex[0] = firstOutcome
    if (firstOutcome is ArchiveScanOutcome.Success) {
        recordResolvedOnDiskShas(existingOnDisk, firstOutcome.extracted.blobReferencesBySha, resolvedShas)
        if (resolvedShas.size >= existingOnDisk.size) {
            return null
        }
    }
    return 1
}

@Suppress("LongParameterList")
private suspend fun scanArchiveRangeParallel(
    io: SafParallelIoContext,
    treeUri: String,
    archivesToScan: List<SafArchiveEntry>,
    startIndex: Int,
    existingOnDisk: Set<String>,
    passphrase: CharArray,
    recoveryKey: RecoveryKey,
    earlyExitEnabled: Boolean,
    outcomesByIndex: MutableMap<Int, ArchiveScanOutcome>,
    resolvedShas: MutableSet<String>,
) {
    val earlyExitCutoffIndex = AtomicInteger(Int.MAX_VALUE)
    val semaphore = Semaphore(io.maxConcurrentSafOperations)
    val siblingJobs = arrayOfNulls<Job>(archivesToScan.size)
    coroutineScope {
        for (index in startIndex until archivesToScan.size) {
            if (index > earlyExitCutoffIndex.get()) break
            semaphore.acquire()
            if (index > earlyExitCutoffIndex.get()) {
                semaphore.release()
                break
            }
            val archive = archivesToScan[index]
            val job =
                launch {
                    currentCoroutineContext().ensureActive()
                    if (index > earlyExitCutoffIndex.get()) return@launch
                    val outcome = scanSingleRetainedArchiveOutcome(io, treeUri, archive, passphrase, recoveryKey)
                    outcomesByIndex[index] = outcome
                    if (earlyExitEnabled && outcome is ArchiveScanOutcome.Success) {
                        handleEarlyExitCheck(
                            index = index,
                            existingOnDisk = existingOnDisk,
                            extractedRefs = outcome.extracted.blobReferencesBySha,
                            resolvedShas = resolvedShas,
                            earlyExitCutoffIndex = earlyExitCutoffIndex,
                            siblingJobs = siblingJobs,
                        )
                    }
                }
            job.invokeOnCompletion { semaphore.release() }
            siblingJobs[index] = job
            if (index > earlyExitCutoffIndex.get()) {
                job.cancel()
            }
        }
    }
}

@Suppress("LongParameterList")
private fun handleEarlyExitCheck(
    index: Int,
    existingOnDisk: Set<String>,
    extractedRefs: Map<String, SidecarBlobReference>,
    resolvedShas: MutableSet<String>,
    earlyExitCutoffIndex: AtomicInteger,
    siblingJobs: Array<Job?>,
) {
    recordResolvedOnDiskShas(existingOnDisk, extractedRefs, resolvedShas)
    if (resolvedShas.size >= existingOnDisk.size) {
        val cutoff = earlyExitCutoffIndex.accumulateAndGet(index, ::minOf)
        for (j in (cutoff + 1) until siblingJobs.size) {
            siblingJobs[j]?.cancel()
        }
    }
}

@Suppress("TooGenericExceptionCaught")
private suspend fun scanSingleRetainedArchiveOutcome(
    io: SafParallelIoContext,
    treeUri: String,
    archive: SafArchiveEntry,
    passphrase: CharArray,
    recoveryKey: RecoveryKey,
): ArchiveScanOutcome =
    try {
        val extracted =
            extractManifestBlobsFromArchiveSuspend(
                io = io,
                treeUri = treeUri,
                archive = archive,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
            )
        ArchiveScanOutcome.Success(extracted)
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        ArchiveScanOutcome.Failed
    }

private fun recordResolvedOnDiskShas(
    existingOnDisk: Set<String>,
    extractedRefs: Map<String, SidecarBlobReference>,
    resolvedShas: MutableSet<String>,
) {
    for ((sha, ref) in extractedRefs) {
        val storageId = ref.storageIdOrNull()
        if (storageId != null && storageId in existingOnDisk) {
            resolvedShas.add(sha)
        }
    }
}

private fun mergeRetainedArchiveScanOutcomes(
    archivesToScan: List<SafArchiveEntry>,
    outcomesByIndex: Map<Int, ArchiveScanOutcome>,
    existingOnDisk: Set<String>,
): RetainedArchiveBlobScan {
    val knownRefs = LinkedHashMap<String, SidecarBlobReference>()
    val referencedShasByArchiveUri = LinkedHashMap<String, Set<String>>()
    val unauthenticatedArchiveUris = LinkedHashSet<String>()
    for (index in archivesToScan.indices) {
        val archive = archivesToScan[index]
        when (val outcome = outcomesByIndex[index]) {
            is ArchiveScanOutcome.Success -> {
                referencedShasByArchiveUri[archive.uriString] = outcome.extracted.referencedBlobStorageIds
                recordKnownBlobRefs(existingOnDisk, outcome.extracted.blobReferencesBySha, knownRefs)
            }
            ArchiveScanOutcome.Failed -> {
                unauthenticatedArchiveUris.add(archive.uriString)
            }
            null -> Unit
        }
    }
    return RetainedArchiveBlobScan(
        existingBlobRefs = knownRefs,
        referencedShasByArchiveUri = referencedShasByArchiveUri,
        unauthenticatedArchiveUris = unauthenticatedArchiveUris,
    )
}

private fun recordKnownBlobRefs(
    existingOnDisk: Set<String>,
    extractedRefs: Map<String, SidecarBlobReference>,
    target: MutableMap<String, SidecarBlobReference>,
) {
    for ((sha, ref) in extractedRefs) {
        val storageId = ref.storageIdOrNull()
        if (storageId != null && storageId in existingOnDisk && sha !in target) {
            target[sha] = ref
        }
    }
}

@Suppress("LongParameterList")
internal suspend fun markAndSweepSidecarBlobsParallel(
    io: SafParallelIoContext,
    treeUri: String,
    retainedArchives: List<SafArchiveEntry>,
    finalizedArchiveUri: String,
    passphrase: CharArray?,
    recoveryKey: RecoveryKey?,
    blobIndex: SafBlobIndex? = null,
    preScannedArchiveBlobs: RetainedArchiveBlobScan? = null,
    newArchiveReferencedBlobShas: Set<String>? = null,
): Pair<Int, Boolean> {
    val existingBlobs = blobIndex?.listBlobs() ?: io.gateway.listBlobs(treeUri)
    if (existingBlobs.isEmpty()) {
        return 0 to true
    }
    if (newArchiveReferencedBlobShas != null &&
        existingBlobs.all { it in newArchiveReferencedBlobShas }
    ) {
        return 0 to true
    }

    val referencedBlobs =
        collectRetainedReferencedBlobsParallel(
            io = io,
            treeUri = treeUri,
            retainedArchives = retainedArchives,
            finalizedArchiveUri = finalizedArchiveUri,
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            preScannedArchiveBlobs = preScannedArchiveBlobs,
            newArchiveReferencedBlobShas = newArchiveReferencedBlobShas,
        ) ?: return 0 to false

    val unreferencedBlobs = existingBlobs.filter { it !in referencedBlobs }
    if (unreferencedBlobs.isEmpty()) {
        return 0 to true
    }

    val semaphore = Semaphore(io.maxConcurrentSafOperations)
    val prunedCount = AtomicInteger(0)
    coroutineScope {
        for (blobSha in unreferencedBlobs) {
            launch {
                semaphore.withPermit {
                    currentCoroutineContext().ensureActive()
                    val deleted = blobIndex?.deleteBlob(blobSha) ?: io.gateway.deleteBlob(treeUri, blobSha)
                    if (deleted) {
                        prunedCount.incrementAndGet()
                    }
                }
            }
        }
    }
    return prunedCount.get() to true
}

@Suppress("LongParameterList")
private suspend fun collectRetainedReferencedBlobsParallel(
    io: SafParallelIoContext,
    treeUri: String,
    retainedArchives: List<SafArchiveEntry>,
    finalizedArchiveUri: String,
    passphrase: CharArray?,
    recoveryKey: RecoveryKey?,
    preScannedArchiveBlobs: RetainedArchiveBlobScan?,
    newArchiveReferencedBlobShas: Set<String>?,
): Set<String>? {
    val referencedBlobs = ConcurrentHashMap.newKeySet<String>()
    val archivesToScan =
        partitionRetainedArchivesForGc(
            retainedArchives = retainedArchives,
            finalizedArchiveUri = finalizedArchiveUri,
            preScannedArchiveBlobs = preScannedArchiveBlobs,
            newArchiveReferencedBlobShas = newArchiveReferencedBlobShas,
            referencedBlobs = referencedBlobs,
            logger = io.logger,
        ) ?: return null
    if (archivesToScan.isEmpty()) {
        return referencedBlobs
    }
    return scanUnscannedRetainedArchivesFailClosed(
        io = io,
        treeUri = treeUri,
        archivesToScan = archivesToScan,
        passphrase = passphrase,
        recoveryKey = recoveryKey,
        referencedBlobs = referencedBlobs,
    )
}

@Suppress("LongParameterList")
private fun partitionRetainedArchivesForGc(
    retainedArchives: List<SafArchiveEntry>,
    finalizedArchiveUri: String,
    preScannedArchiveBlobs: RetainedArchiveBlobScan?,
    newArchiveReferencedBlobShas: Set<String>?,
    referencedBlobs: MutableSet<String>,
    logger: PrivacySafeLogger,
): List<SafArchiveEntry>? {
    val archivesToScan = ArrayList<SafArchiveEntry>()
    for (archive in retainedArchives) {
        val reusedRefs =
            when {
                archive.uriString == finalizedArchiveUri && newArchiveReferencedBlobShas != null ->
                    newArchiveReferencedBlobShas
                preScannedArchiveBlobs != null &&
                    archive.uriString in preScannedArchiveBlobs.unauthenticatedArchiveUris -> {
                    logger.warn("saf_blob_gc_aborted_unverified_retained_archive")
                    return null
                }
                else -> preScannedArchiveBlobs?.referencedShasByArchiveUri?.get(archive.uriString)
            }
        if (reusedRefs != null) {
            referencedBlobs.addAll(reusedRefs)
        } else {
            archivesToScan.add(archive)
        }
    }
    return archivesToScan
}

@Suppress("LongParameterList", "TooGenericExceptionCaught")
private suspend fun scanUnscannedRetainedArchivesFailClosed(
    io: SafParallelIoContext,
    treeUri: String,
    archivesToScan: List<SafArchiveEntry>,
    passphrase: CharArray?,
    recoveryKey: RecoveryKey?,
    referencedBlobs: MutableSet<String>,
): Set<String>? {
    val allVerified = AtomicBoolean(true)
    val semaphore = Semaphore(io.maxConcurrentSafOperations)
    val siblingJobs = CopyOnWriteArrayList<Job>()
    coroutineScope {
        for (archive in archivesToScan) {
            if (!allVerified.get()) break
            semaphore.acquire()
            if (!allVerified.get()) {
                semaphore.release()
                break
            }
            val job =
                launch {
                    currentCoroutineContext().ensureActive()
                    if (!allVerified.get()) return@launch
                    val archiveRefs =
                        try {
                            extractManifestBlobsFromArchiveSuspend(
                                io = io,
                                treeUri = treeUri,
                                archive = archive,
                                passphrase = passphrase,
                                recoveryKey = recoveryKey,
                            ).referencedBlobStorageIds
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            null
                        }
                    if (archiveRefs == null) {
                        if (allVerified.compareAndSet(true, false)) {
                            siblingJobs.forEach { it.cancel() }
                        }
                    } else {
                        referencedBlobs.addAll(archiveRefs)
                    }
                }
            job.invokeOnCompletion { semaphore.release() }
            siblingJobs.add(job)
            if (!allVerified.get()) {
                job.cancel()
            }
        }
    }
    currentCoroutineContext().ensureActive()
    if (!allVerified.get()) {
        io.logger.warn("saf_blob_gc_aborted_unverified_retained_archive")
        return null
    }
    return referencedBlobs
}

@Suppress("LongParameterList")
internal suspend fun extractManifestBlobsFromArchiveSuspend(
    io: SafParallelIoContext,
    treeUri: String,
    archive: SafArchiveEntry,
    passphrase: CharArray?,
    recoveryKey: RecoveryKey?,
): ExtractedManifestBlobs =
    io.gateway.openArchiveInputStream(treeUri, archive.uriString).use { raw ->
        currentCoroutineContext().ensureActive()
        val pushback = PushbackInputStream(raw, 8)
        val prefix = ByteArray(8)
        val read = pushback.read(prefix)
        if (read > 0) pushback.unread(prefix, 0, read)

        when {
            read == 8 && PsmsbakArchiveCodec.hasStreamingMagic(prefix) ->
                extractStreamingManifestBlobsPreferSlot2Suspend(
                    io = io,
                    treeUri = treeUri,
                    archiveUri = archive.uriString,
                    pushback = pushback,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                )
            read == 8 && PsmsbakArchiveCodec.hasLegacyMagic(prefix) -> {
                val bytes = pushback.readBytesBounded(MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES)
                verifyLegacyRetainedArchiveSuspend(io.slot1Argon2Mutex, bytes, passphrase, recoveryKey)
                ExtractedManifestBlobs(emptySet(), emptyMap())
            }
            else -> throw GeneralSecurityException("Unrecognized retained archive header: ${archive.name}")
        }
    }

private suspend fun verifyLegacyRetainedArchiveSuspend(
    slot1Argon2Mutex: Mutex,
    bytes: ByteArray,
    passphrase: CharArray?,
    recoveryKey: RecoveryKey?,
) {
    when {
        passphrase != null ->
            slot1Argon2Mutex.withLock {
                currentCoroutineContext().ensureActive()
                val passphraseCopy = passphrase.copyOf()
                try {
                    PsmsbakArchiveCodec.decryptAndVerify(
                        archiveBytes = bytes,
                        credential = CoreBackupUnlockCredential.Passphrase(passphraseCopy),
                    )
                } finally {
                    SecretMemory.zeroize(passphraseCopy)
                }
            }
        recoveryKey != null ->
            PsmsbakArchiveCodec.decryptAndVerify(
                archiveBytes = bytes,
                credential = CoreBackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
            )
        else -> throw GeneralSecurityException("No backup credentials available to verify retained archive")
    }
}

@Suppress("LongParameterList")
private suspend fun extractStreamingManifestBlobsPreferSlot2Suspend(
    io: SafParallelIoContext,
    treeUri: String,
    archiveUri: String,
    pushback: PushbackInputStream,
    passphrase: CharArray?,
    recoveryKey: RecoveryKey?,
): ExtractedManifestBlobs {
    if (recoveryKey != null) {
        try {
            return io.streamingEngine.readAuthenticatedStream(
                encryptedInputStream = pushback,
                credential = StreamingUnlockCredential.PrintableRecoveryKey(recoveryKey),
            ) { decrypted, _ ->
                BackupArchiveNdjsonCodec.extractManifestBlobs(decrypted)
            }
        } catch (_: GeneralSecurityException) {
            // Fall back to Slot 1 (Argon2id) only if Slot 2 unwrapping fails (e.g. rotated recovery key).
        }
    }
    val fallbackPassphrase =
        passphrase ?: throw GeneralSecurityException("No backup credentials available to verify retained archive")
    return io.slot1Argon2Mutex.withLock {
        currentCoroutineContext().ensureActive()
        val passphraseCopy = fallbackPassphrase.copyOf()
        try {
            io.gateway.openArchiveInputStream(treeUri, archiveUri).use { retryRaw ->
                currentCoroutineContext().ensureActive()
                io.streamingEngine.readAuthenticatedStream(
                    encryptedInputStream = retryRaw,
                    credential = StreamingUnlockCredential.Passphrase(passphraseCopy),
                ) { decrypted, _ ->
                    BackupArchiveNdjsonCodec.extractManifestBlobs(decrypted)
                }
            }
        } finally {
            SecretMemory.zeroize(passphraseCopy)
        }
    }
}
