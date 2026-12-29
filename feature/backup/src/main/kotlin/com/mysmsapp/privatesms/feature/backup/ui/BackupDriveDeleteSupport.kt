package com.mysmsapp.privatesms.feature.backup.ui

import android.content.res.Resources
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.drive.DEFAULT_MAX_CONCURRENT_ARCHIVE_DOWNLOADS
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteAllOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.buildPreResolvedShasFromCache
import com.mysmsapp.privatesms.feature.backup.drive.collectVerifiedRemoteArchiveBlobShas
import com.mysmsapp.privatesms.feature.backup.drive.persistVerifiedArchiveToIndex
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal sealed interface DriveSingleDeleteResult {
    data class Success(
        val deletedArchive: DriveRemoteArchive,
        val remainingArchives: List<DriveRemoteArchive>,
        val prunedBlobCount: Int,
        val skippedBlobPruningReason: String? = null,
        val updatedDriveStatus: DriveSyncStatus? = null,
    ) : DriveSingleDeleteResult

    data class Failed(
        val message: String,
    ) : DriveSingleDeleteResult
}

internal sealed interface DriveDeleteAllResult {
    data class Success(
        val deletedArchiveCount: Int,
        val deletedBlobCount: Int,
        val updatedDriveStatus: DriveSyncStatus? = null,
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
    resources: Resources? = null,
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
                        formatDriveAuthErrorMessage(tokenResolution.errorType, resources = resources),
                    )
            }

        val scopeMode = archive.scopeMode
        val verifiedArchiveBlobIndex = configRepository.getVerifiedDriveArchiveBlobIndex()
        when (driveSyncClient.deleteRemoteArchive(accessToken, scopeMode, archive.fileId)) {
            is DriveDeleteOutcome.Failure ->
                return@withContext DriveSingleDeleteResult.Failed(
                    resources?.getString(R.string.backup_drive_delete_single_error, archive.name)
                        ?: "Could not delete ${archive.name} from Google Drive. Please try again.",
                )
            is DriveDeleteOutcome.Success -> {
                verifiedArchiveBlobIndex?.remove(scopeMode, archive.fileId)
            }
        }

        currentCoroutineContext().ensureActive()
        val remainingOutcome = driveSyncClient.listRemoteArchives(accessToken, scopeMode)
        val remainingArchives =
            when (remainingOutcome) {
                is DriveArchiveListOutcome.Success -> remainingOutcome.archives
                is DriveArchiveListOutcome.Failure -> {
                    val updatedDriveStatus =
                        reconcileDriveStateAfterSingleDelete(
                            deletedArchive = archive,
                            remainingArchives = null,
                            configRepository = configRepository,
                        )
                    return@withContext DriveSingleDeleteResult.Success(
                        deletedArchive = archive,
                        remainingArchives = emptyList(),
                        prunedBlobCount = 0,
                        skippedBlobPruningReason =
                            resources?.getString(R.string.backup_drive_delete_verify_remaining_skipped)
                                ?: "Could not verify remaining cloud backups; cloud attachments were kept safely.",
                        updatedDriveStatus = updatedDriveStatus,
                    )
                }
            }

        verifiedArchiveBlobIndex?.retainOnly(scopeMode, remainingArchives.mapTo(HashSet()) { it.fileId })
        val updatedDriveStatus =
            reconcileDriveStateAfterSingleDelete(
                deletedArchive = archive,
                remainingArchives = remainingArchives,
                configRepository = configRepository,
            )

        if (remainingArchives.isEmpty()) {
            val pruned = pruneUnreferencedBlobsSafely(driveSyncClient, accessToken, scopeMode, emptySet())
            return@withContext DriveSingleDeleteResult.Success(
                deletedArchive = archive,
                remainingArchives = emptyList(),
                prunedBlobCount = pruned,
                updatedDriveStatus = updatedDriveStatus,
            )
        }

        pruneRemainingRemoteBlobsForSingleDelete(
            archive = archive,
            remainingArchives = remainingArchives,
            accessToken = accessToken,
            scopeMode = scopeMode,
            configRepository = configRepository,
            driveSyncClient = driveSyncClient,
            streamingEngine = streamingEngine,
            maxConcurrentArchiveDownloads = maxConcurrentArchiveDownloads,
            resources = resources,
        ).copy(updatedDriveStatus = updatedDriveStatus)
    }
}

private fun reconcileDriveStateAfterSingleDelete(
    deletedArchive: DriveRemoteArchive,
    remainingArchives: List<DriveRemoteArchive>?,
    configRepository: BackupConfigRepository,
): DriveSyncStatus {
    val currentStatus = configRepository.getDriveSyncStatus()
    if (remainingArchives == null) {
        configRepository.updateLastDriveBackupWatermark(null)
        return currentStatus
    }
    if (remainingArchives.isEmpty()) {
        configRepository.updateLastDriveBackupWatermark(null)
        val updatedStatus = currentStatus.copy(lastSyncedEpochMs = null)
        configRepository.updateDriveSyncStatus(updatedStatus)
        return updatedStatus
    }
    val deletedTime = deletedArchive.createdTimeEpochMs
    val newestRemainingTime = remainingArchives.mapNotNull { it.createdTimeEpochMs }.maxOrNull()
    val deletedWasNewest =
        deletedTime == null ||
            newestRemainingTime == null ||
            deletedTime >= newestRemainingTime
    if (!deletedWasNewest) {
        return currentStatus
    }
    configRepository.updateLastDriveBackupWatermark(null)
    val updatedStatus =
        if (newestRemainingTime != null) {
            currentStatus.copy(lastSyncedEpochMs = newestRemainingTime)
        } else {
            currentStatus
        }
    if (updatedStatus != currentStatus) {
        configRepository.updateDriveSyncStatus(updatedStatus)
    }
    return updatedStatus
}

@Suppress("LongParameterList")
private suspend fun pruneRemainingRemoteBlobsForSingleDelete(
    archive: DriveRemoteArchive,
    remainingArchives: List<DriveRemoteArchive>,
    accessToken: String,
    scopeMode: DriveSyncScopeMode,
    configRepository: BackupConfigRepository,
    driveSyncClient: DriveSyncClient,
    streamingEngine: StreamingBackupEngine,
    maxConcurrentArchiveDownloads: Int,
    resources: Resources?,
): DriveSingleDeleteResult.Success {
    currentCoroutineContext().ensureActive()
    val candidateRemoteBlobs =
        listRemoteBlobsForSingleDelete(driveSyncClient, accessToken, scopeMode)
            ?: return skippedPruningSuccess(
                archive = archive,
                remainingArchives = remainingArchives,
                reason =
                    resources?.getString(R.string.backup_drive_delete_verify_remaining_skipped)
                        ?: "Could not verify remaining cloud backups; cloud attachments were kept safely.",
            )

    if (candidateRemoteBlobs.isEmpty()) {
        return DriveSingleDeleteResult.Success(archive, remainingArchives, prunedBlobCount = 0)
    }

    val verifiedArchiveBlobIndex = configRepository.getVerifiedDriveArchiveBlobIndex()
    val preResolvedShasByFileId = buildPreResolvedShasFromCache(verifiedArchiveBlobIndex, scopeMode, remainingArchives)
    val referencedShas =
        collectVerifiedRemoteArchiveBlobShas(
            accessToken = accessToken,
            scopeMode = scopeMode,
            retainedArchives = remainingArchives,
            configRepository = configRepository,
            driveSyncClient = driveSyncClient,
            streamingEngine = streamingEngine,
            maxConcurrentArchiveDownloads = maxConcurrentArchiveDownloads,
            preResolvedShasByFileId = preResolvedShasByFileId,
            candidateRemoteBlobs = candidateRemoteBlobs,
            onArchiveVerified = { verifiedArchive, shas ->
                persistVerifiedArchiveToIndex(verifiedArchiveBlobIndex, scopeMode, verifiedArchive, shas)
            },
        )
            ?: return skippedPruningSuccess(
                archive = archive,
                remainingArchives = remainingArchives,
                reason =
                    resources?.getString(R.string.backup_drive_delete_some_remaining_skipped)
                        ?: "Some remaining cloud backups could not be verified; cloud attachments were kept safely.",
            )

    val pruned =
        if (candidateRemoteBlobs.none { it !in referencedShas }) {
            0
        } else {
            pruneUnreferencedBlobsSafely(driveSyncClient, accessToken, scopeMode, referencedShas)
        }
    return DriveSingleDeleteResult.Success(archive, remainingArchives, prunedBlobCount = pruned)
}

private fun skippedPruningSuccess(
    archive: DriveRemoteArchive,
    remainingArchives: List<DriveRemoteArchive>,
    reason: String,
): DriveSingleDeleteResult.Success =
    DriveSingleDeleteResult.Success(
        deletedArchive = archive,
        remainingArchives = remainingArchives,
        prunedBlobCount = 0,
        skippedBlobPruningReason = reason,
    )

@Suppress("TooGenericExceptionCaught")
private suspend fun listRemoteBlobsForSingleDelete(
    driveSyncClient: DriveSyncClient,
    accessToken: String,
    scopeMode: DriveSyncScopeMode,
): Set<String>? =
    try {
        driveSyncClient
            .listRemoteBlobs(accessToken, scopeMode)
            .mapTo(HashSet()) { it.lowercase() }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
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

@Suppress("LongParameterList")
internal suspend fun deleteAllDriveBackupsForActiveScope(
    configRepository: BackupConfigRepository,
    driveOAuthClient: DriveOAuthClient,
    driveSyncClient: DriveSyncClient,
    nowEpochMs: Long,
    ioDispatcher: CoroutineDispatcher,
    resources: Resources? = null,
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
                        formatDriveAuthErrorMessage(tokenResolution.errorType, resources = resources),
                    )
            }

        val scopeMode = driveStatus.scopeMode
        when (val outcome = driveSyncClient.deleteAllRemoteBackups(accessToken, scopeMode)) {
            is DriveDeleteAllOutcome.Success -> {
                configRepository.getVerifiedDriveArchiveBlobIndex()?.retainOnly(scopeMode, emptySet())
                configRepository.updateLastDriveBackupWatermark(null)
                val updatedStatus = configRepository.getDriveSyncStatus().copy(lastSyncedEpochMs = null)
                configRepository.updateDriveSyncStatus(updatedStatus)
                DriveDeleteAllResult.Success(
                    deletedArchiveCount = outcome.deletedArchiveCount,
                    deletedBlobCount = outcome.deletedBlobCount,
                    updatedDriveStatus = updatedStatus,
                )
            }
            is DriveDeleteAllOutcome.Failure -> {
                val message =
                    if (hasBlockingDriveAuthError(outcome.errorType)) {
                        formatDriveAuthErrorMessage(
                            errorType = outcome.errorType,
                            diagnosticCode = outcome.diagnosticCode,
                            resources = resources,
                        )
                    } else {
                        resources?.getString(R.string.backup_drive_delete_all_error)
                            ?: "Could not delete cloud backups from Google Drive. Please try again."
                    }
                DriveDeleteAllResult.Failed(message)
            }
        }
    }
