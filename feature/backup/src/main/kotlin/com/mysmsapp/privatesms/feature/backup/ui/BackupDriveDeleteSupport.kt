package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteAllOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.PushbackInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

private const val DEFAULT_MAX_CONCURRENT_ARCHIVE_DOWNLOADS = 4

internal sealed interface DriveSingleDeleteResult {
    data class Success(
        val deletedArchive: DriveRemoteArchive,
        val remainingArchives: List<DriveRemoteArchive>,
        val prunedBlobCount: Int,
        val skippedBlobPruningReason: String? = null,
    ) : DriveSingleDeleteResult

    data class Failed(
        val message: String,
    ) : DriveSingleDeleteResult
}

internal sealed interface DriveDeleteAllResult {
    data class Success(
        val deletedArchiveCount: Int,
        val deletedBlobCount: Int,
    ) : DriveDeleteAllResult

    data class Failed(
        val message: String,
    ) : DriveDeleteAllResult
}

/**
 * Deletes a single remote `.psmsbak` archive from Google Drive and safely prunes unreferenced
 * remote `blobs/` entries ONLY when all remaining remote archives verify cleanly (or when zero
 * remote archives remain).
 */
@Suppress("LongParameterList", "TooGenericExceptionCaught", "LongMethod")
internal suspend fun deleteSingleDriveArchiveWithSafeBlobPruning(
    archive: DriveRemoteArchive,
    configRepository: BackupConfigRepository,
    driveOAuthClient: DriveOAuthClient,
    driveSyncClient: DriveSyncClient,
    nowEpochMs: Long,
    ioDispatcher: CoroutineDispatcher,
    streamingEngine: StreamingBackupEngine = StreamingBackupEngine(),
    maxConcurrentArchiveDownloads: Int = DEFAULT_MAX_CONCURRENT_ARCHIVE_DOWNLOADS,
): DriveSingleDeleteResult {
    require(maxConcurrentArchiveDownloads >= 1) { "maxConcurrentArchiveDownloads must be >= 1" }
    return withContext(ioDispatcher) {
        currentCoroutineContext().ensureActive()
        val driveStatus = configRepository.getDriveSyncStatus()
        val tokenResolution =
            resolveValidDriveAccessToken(
                configRepository = configRepository,
                driveOAuthClient = driveOAuthClient,
                driveStatus = driveStatus,
                nowEpochMs = nowEpochMs,
            )
        val accessToken =
            when (tokenResolution) {
                is DriveTokenResolution.Valid -> tokenResolution.accessToken
                is DriveTokenResolution.Failure ->
                    return@withContext DriveSingleDeleteResult.Failed(
                        formatDriveAuthErrorMessage(tokenResolution.errorType),
                    )
            }

        val scopeMode = archive.scopeMode
        when (driveSyncClient.deleteRemoteArchive(accessToken, scopeMode, archive.fileId)) {
            is DriveDeleteOutcome.Failure ->
                return@withContext DriveSingleDeleteResult.Failed(
                    "Could not delete ${archive.name} from Google Drive. Please try again.",
                )
            is DriveDeleteOutcome.Success -> Unit
        }

        currentCoroutineContext().ensureActive()
        val remainingOutcome = driveSyncClient.listRemoteArchives(accessToken, scopeMode)
        val remainingArchives =
            when (remainingOutcome) {
                is DriveArchiveListOutcome.Success -> remainingOutcome.archives
                is DriveArchiveListOutcome.Failure ->
                    return@withContext DriveSingleDeleteResult.Success(
                        deletedArchive = archive,
                        remainingArchives = emptyList(),
                        prunedBlobCount = 0,
                        skippedBlobPruningReason = "Could not verify remaining cloud backups; cloud attachments were kept safely.",
                    )
            }

        if (remainingArchives.isEmpty()) {
            val pruned = pruneUnreferencedBlobsSafely(driveSyncClient, accessToken, scopeMode, emptySet())
            return@withContext DriveSingleDeleteResult.Success(
                deletedArchive = archive,
                remainingArchives = emptyList(),
                prunedBlobCount = pruned,
            )
        }

        val referencedShas =
            collectVerifiedRemoteArchiveBlobShas(
                accessToken = accessToken,
                scopeMode = scopeMode,
                remainingArchives = remainingArchives,
                configRepository = configRepository,
                driveSyncClient = driveSyncClient,
                streamingEngine = streamingEngine,
                maxConcurrentArchiveDownloads = maxConcurrentArchiveDownloads,
            )
                ?: return@withContext DriveSingleDeleteResult.Success(
                    deletedArchive = archive,
                    remainingArchives = remainingArchives,
                    prunedBlobCount = 0,
                    skippedBlobPruningReason = "Some remaining cloud backups could not be verified; cloud attachments were kept safely.",
                )

        val pruned = pruneUnreferencedBlobsSafely(driveSyncClient, accessToken, scopeMode, referencedShas)

        DriveSingleDeleteResult.Success(
            deletedArchive = archive,
            remainingArchives = remainingArchives,
            prunedBlobCount = pruned,
        )
    }
}

@Suppress("TooGenericExceptionCaught")
private suspend fun pruneUnreferencedBlobsSafely(
    driveSyncClient: DriveSyncClient,
    accessToken: String,
    scopeMode: DriveSyncScopeMode,
    referencedShas: Set<String>,
): Int {
    currentCoroutineContext().ensureActive()
    return try {
        driveSyncClient.pruneUnreferencedBlobs(accessToken, scopeMode, referencedShas)
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        0
    }
}

@Suppress("LongParameterList", "TooGenericExceptionCaught")
private suspend fun collectVerifiedRemoteArchiveBlobShas(
    accessToken: String,
    scopeMode: DriveSyncScopeMode,
    remainingArchives: List<DriveRemoteArchive>,
    configRepository: BackupConfigRepository,
    driveSyncClient: DriveSyncClient,
    streamingEngine: StreamingBackupEngine,
    maxConcurrentArchiveDownloads: Int,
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

    val allVerified = AtomicBoolean(true)
    val collectedShas = ConcurrentHashMap.newKeySet<String>()
    val semaphore = Semaphore(maxConcurrentArchiveDownloads)
    val siblingJobs = CopyOnWriteArrayList<Job>()

    try {
        coroutineScope {
            for (remaining in remainingArchives) {
                val job =
                    launch {
                        semaphore.withPermit {
                            currentCoroutineContext().ensureActive()
                            if (!allVerified.get()) return@withPermit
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
                                if (allVerified.compareAndSet(true, false)) {
                                    siblingJobs.forEach { it.cancel() }
                                }
                            } else {
                                collectedShas.addAll(shas)
                            }
                        }
                    }
                siblingJobs.add(job)
            }
        }
    } finally {
        if (passphrase != null) {
            SecretMemory.zeroize(passphrase)
        }
    }

    currentCoroutineContext().ensureActive()
    return if (allVerified.get()) collectedShas else null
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
            val pushback = PushbackInputStream(raw, 8)
            val prefix = ByteArray(8)
            val read = pushback.read(prefix)
            if (read > 0) pushback.unread(prefix, 0, read)
            if (read == 8 && PsmsbakArchiveCodec.hasStreamingMagic(prefix)) {
                streamingEngine
                    .readAuthenticatedStream(
                        encryptedInputStream = pushback,
                        credential = credential,
                    ) { decryptedStream, _ ->
                        BackupArchiveNdjsonCodec.extractManifestBlobs(decryptedStream)
                    }.referencedBlobShas
            } else {
                null
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
    }

internal suspend fun deleteAllDriveBackupsForActiveScope(
    configRepository: BackupConfigRepository,
    driveOAuthClient: DriveOAuthClient,
    driveSyncClient: DriveSyncClient,
    nowEpochMs: Long,
    ioDispatcher: CoroutineDispatcher,
): DriveDeleteAllResult =
    withContext(ioDispatcher) {
        val driveStatus = configRepository.getDriveSyncStatus()
        val tokenResolution =
            resolveValidDriveAccessToken(
                configRepository = configRepository,
                driveOAuthClient = driveOAuthClient,
                driveStatus = driveStatus,
                nowEpochMs = nowEpochMs,
            )
        val accessToken =
            when (tokenResolution) {
                is DriveTokenResolution.Valid -> tokenResolution.accessToken
                is DriveTokenResolution.Failure ->
                    return@withContext DriveDeleteAllResult.Failed(
                        formatDriveAuthErrorMessage(tokenResolution.errorType),
                    )
            }

        val scopeMode = driveStatus.scopeMode
        when (val outcome = driveSyncClient.deleteAllRemoteBackups(accessToken, scopeMode)) {
            is DriveDeleteAllOutcome.Success ->
                DriveDeleteAllResult.Success(
                    deletedArchiveCount = outcome.deletedArchiveCount,
                    deletedBlobCount = outcome.deletedBlobCount,
                )
            is DriveDeleteAllOutcome.Failure ->
                DriveDeleteAllResult.Failed(
                    "Could not delete cloud backups from Google Drive. Please try again.",
                )
        }
    }
