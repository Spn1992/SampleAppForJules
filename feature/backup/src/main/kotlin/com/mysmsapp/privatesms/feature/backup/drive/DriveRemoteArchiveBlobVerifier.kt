package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.PushbackInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

internal const val DEFAULT_MAX_CONCURRENT_ARCHIVE_DOWNLOADS = 4

/**
 * Fail-closed verifier that collects the union of sidecar blob SHA-256 digests referenced by all
 * [retainedArchives] on Google Drive.
 *
 * - Any archive present in [preResolvedShasByFileId] reuses its in-memory referenced blob set
 *   without downloading the archive again.
 * - Every other retained archive is downloaded and stream-authenticated via recovery key (Slot 2)
 *   first, falling back to passphrase (Slot 1) with per-archive `CharArray` copies zeroized in
 *   `finally`.
 * - Returns `null` (fail closed) if ANY retained archive cannot be downloaded, authenticated, or
 *   parsed.
 */
@Suppress("LongParameterList", "TooGenericExceptionCaught")
internal suspend fun collectVerifiedRemoteArchiveBlobShas(
    accessToken: String,
    scopeMode: DriveSyncScopeMode,
    retainedArchives: List<DriveRemoteArchive>,
    configRepository: BackupConfigRepository,
    driveSyncClient: DriveSyncClient,
    streamingEngine: StreamingBackupEngine = StreamingBackupEngine(),
    maxConcurrentArchiveDownloads: Int = DEFAULT_MAX_CONCURRENT_ARCHIVE_DOWNLOADS,
    preResolvedShasByFileId: Map<String, Set<String>> = emptyMap(),
    candidateRemoteBlobs: Set<String>? = null,
    onArchiveVerified: ((DriveRemoteArchive, Set<String>) -> Unit)? = null,
): Set<String>? {
    val passphrase =
        try {
            configRepository.getPassphraseChars()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    val recoveryKey =
        try {
            RecoveryKey.parse(configRepository.getPrintableRecoveryKey())
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }

    return try {
        collectVerifiedRemoteArchiveBlobShas(
            accessToken = accessToken,
            scopeMode = scopeMode,
            retainedArchives = retainedArchives,
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            driveSyncClient = driveSyncClient,
            streamingEngine = streamingEngine,
            maxConcurrentArchiveDownloads = maxConcurrentArchiveDownloads,
            preResolvedShasByFileId = preResolvedShasByFileId,
            candidateRemoteBlobs = candidateRemoteBlobs,
            onArchiveVerified = onArchiveVerified,
        )
    } finally {
        if (passphrase != null) {
            SecretMemory.zeroize(passphrase)
        }
    }
}

/**
 * Overload for callers (such as `BackupOrchestrator`) that already hold [passphrase] and
 * [recoveryKey] in memory. Does NOT zeroize the caller's [passphrase] array; per-archive copies
 * are zeroized in `finally`.
 */
@Suppress("LongParameterList", "TooGenericExceptionCaught", "LongMethod", "CyclomaticComplexMethod")
internal suspend fun collectVerifiedRemoteArchiveBlobShas(
    accessToken: String,
    scopeMode: DriveSyncScopeMode,
    retainedArchives: List<DriveRemoteArchive>,
    passphrase: CharArray?,
    recoveryKey: RecoveryKey?,
    driveSyncClient: DriveSyncClient,
    streamingEngine: StreamingBackupEngine = StreamingBackupEngine(),
    maxConcurrentArchiveDownloads: Int = DEFAULT_MAX_CONCURRENT_ARCHIVE_DOWNLOADS,
    preResolvedShasByFileId: Map<String, Set<String>> = emptyMap(),
    candidateRemoteBlobs: Set<String>? = null,
    onArchiveVerified: ((DriveRemoteArchive, Set<String>) -> Unit)? = null,
): Set<String>? {
    require(maxConcurrentArchiveDownloads >= 1) { "maxConcurrentArchiveDownloads must be >= 1" }
    if (retainedArchives.isEmpty()) return emptySet()

    val collectedShas = ConcurrentHashMap.newKeySet<String>()
    val unconfirmedBlobs: MutableSet<String>? =
        candidateRemoteBlobs?.let { candidates ->
            ConcurrentHashMap.newKeySet<String>().apply {
                candidates.forEach { add(it.lowercase()) }
            }
        }
    val archivesToDownload = ArrayList<DriveRemoteArchive>(retainedArchives.size)
    for (archive in retainedArchives) {
        val preResolved = preResolvedShasByFileId[archive.fileId]
        if (preResolved != null) {
            for (sha in preResolved) {
                val normalized = sha.lowercase()
                collectedShas.add(normalized)
                unconfirmedBlobs?.remove(normalized)
            }
        } else {
            archivesToDownload.add(archive)
        }
    }

    if (archivesToDownload.isEmpty() || (unconfirmedBlobs != null && unconfirmedBlobs.isEmpty())) {
        return collectedShas
    }

    val allVerified = AtomicBoolean(true)
    val allConfirmedEarly = AtomicBoolean(false)
    val semaphore = Semaphore(maxConcurrentArchiveDownloads)
    val siblingJobs = CopyOnWriteArrayList<Job>()

    coroutineScope {
        for (remaining in archivesToDownload) {
            if (allConfirmedEarly.get() || !allVerified.get()) break
            val job =
                launch {
                    if (allConfirmedEarly.get() || !allVerified.get()) return@launch
                    semaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        if (allConfirmedEarly.get() || !allVerified.get()) return@withPermit
                        val shas =
                            extractVerifiedRemoteArchiveBlobShas(
                                accessToken = accessToken,
                                scopeMode = scopeMode,
                                fileId = remaining.fileId,
                                driveSyncClient = driveSyncClient,
                                streamingEngine = streamingEngine,
                                passphrase = passphrase,
                                recoveryKey = recoveryKey,
                            )
                        if (shas == null) {
                            if (!allConfirmedEarly.get() && allVerified.compareAndSet(true, false)) {
                                siblingJobs.forEach { it.cancel() }
                            }
                        } else {
                            val normalizedShas = shas.mapTo(HashSet(shas.size)) { it.lowercase() }
                            onArchiveVerified?.invoke(remaining, normalizedShas)
                            collectedShas.addAll(normalizedShas)
                            if (unconfirmedBlobs != null) {
                                unconfirmedBlobs.removeAll(normalizedShas)
                                if (unconfirmedBlobs.isEmpty() && allConfirmedEarly.compareAndSet(false, true)) {
                                    siblingJobs.forEach { it.cancel() }
                                }
                            }
                        }
                    }
                }
            siblingJobs.add(job)
            if (allConfirmedEarly.get() || !allVerified.get()) {
                job.cancel()
            }
        }
    }

    currentCoroutineContext().ensureActive()
    return if (allConfirmedEarly.get() || allVerified.get()) collectedShas else null
}

@Suppress("LongParameterList", "TooGenericExceptionCaught")
private suspend fun extractVerifiedRemoteArchiveBlobShas(
    accessToken: String,
    scopeMode: DriveSyncScopeMode,
    fileId: String,
    driveSyncClient: DriveSyncClient,
    streamingEngine: StreamingBackupEngine,
    passphrase: CharArray?,
    recoveryKey: RecoveryKey?,
): Set<String>? {
    currentCoroutineContext().ensureActive()
    if (recoveryKey != null) {
        val byRecoveryKey =
            tryExtractWithCredential(
                accessToken = accessToken,
                scopeMode = scopeMode,
                fileId = fileId,
                driveSyncClient = driveSyncClient,
                streamingEngine = streamingEngine,
                credential = StreamingUnlockCredential.PrintableRecoveryKey(recoveryKey),
            )
        if (byRecoveryKey != null) return byRecoveryKey
    }
    currentCoroutineContext().ensureActive()
    if (passphrase != null && passphrase.isNotEmpty()) {
        val copy = passphrase.copyOf()
        try {
            return tryExtractWithCredential(
                accessToken = accessToken,
                scopeMode = scopeMode,
                fileId = fileId,
                driveSyncClient = driveSyncClient,
                streamingEngine = streamingEngine,
                credential = StreamingUnlockCredential.Passphrase(copy),
            )
        } finally {
            SecretMemory.zeroize(copy)
        }
    }
    return null
}

@Suppress("LongParameterList", "TooGenericExceptionCaught")
private suspend fun tryExtractWithCredential(
    accessToken: String,
    scopeMode: DriveSyncScopeMode,
    fileId: String,
    driveSyncClient: DriveSyncClient,
    streamingEngine: StreamingBackupEngine,
    credential: StreamingUnlockCredential,
): Set<String>? =
    try {
        currentCoroutineContext().ensureActive()
        driveSyncClient.openRemoteArchiveInputStream(accessToken, scopeMode, fileId).use { raw ->
            currentCoroutineContext().ensureActive()
            val pushback = PushbackInputStream(raw, MAGIC_PREFIX_BYTES)
            val prefix = ByteArray(MAGIC_PREFIX_BYTES)
            val read = pushback.read(prefix)
            if (read > 0) pushback.unread(prefix, 0, read)
            if (read == MAGIC_PREFIX_BYTES && PsmsbakArchiveCodec.hasStreamingMagic(prefix)) {
                streamingEngine
                    .readAuthenticatedStream(
                        encryptedInputStream = pushback,
                        credential = credential,
                    ) { decryptedStream, _ ->
                        BackupArchiveNdjsonCodec.extractManifestBlobs(decryptedStream)
                    }.referencedBlobStorageIds
            } else {
                null
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }

private const val MAGIC_PREFIX_BYTES = 8
