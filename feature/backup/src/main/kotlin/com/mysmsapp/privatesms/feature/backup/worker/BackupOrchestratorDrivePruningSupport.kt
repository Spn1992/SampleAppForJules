package com.mysmsapp.privatesms.feature.backup.worker

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.buildReferencedBlobStorageIds
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveUploadRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.VerifiedDriveArchiveBlobEntry
import com.mysmsapp.privatesms.feature.backup.drive.VerifiedDriveArchiveBlobIndex
import com.mysmsapp.privatesms.feature.backup.drive.buildPreResolvedShasFromCache
import com.mysmsapp.privatesms.feature.backup.drive.collectVerifiedRemoteArchiveBlobShas
import com.mysmsapp.privatesms.feature.backup.drive.persistVerifiedArchiveToIndex
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.storageId
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.cancellation.CancellationException

@Suppress("LongParameterList", "LongMethod")
internal suspend fun mirrorBackupToDrive(
    configRepository: BackupConfigRepository,
    safStorage: SafBackupStorage,
    driveSyncClient: DriveSyncClient,
    driveOAuthClient: com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient,
    logger: PrivacySafeLogger,
    maxConcurrentDriveBlobUploads: Int,
    safConfig: com.mysmsapp.privatesms.core.model.SafFolderConfig,
    schedule: com.mysmsapp.privatesms.core.model.BackupScheduleConfig,
    driveStatus: com.mysmsapp.privatesms.core.model.DriveSyncStatus,
    safResult: com.mysmsapp.privatesms.feature.backup.saf.SafWriteAndVerifyResult,
    referencedBlobTable: Map<String, com.mysmsapp.privatesms.core.model.SidecarBlobReference>,
    blobIndex: com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex,
    passphrase: CharArray,
    recoveryKey: RecoveryKey,
    nowEpochMs: Long,
    counts: BackupExecutionCounts,
): BackupExecutionReport {
    var activeDriveStatus = driveStatus
    val resolvedTokenResult =
        com.mysmsapp.privatesms.feature.backup.ui.resolveValidDriveAccessToken(
            configRepository = configRepository,
            driveOAuthClient = driveOAuthClient,
            driveStatus = activeDriveStatus,
            nowEpochMs = nowEpochMs,
        )
    val token =
        when (resolvedTokenResult) {
            is com.mysmsapp.privatesms.feature.backup.ui.DriveTokenResolution.Valid -> {
                activeDriveStatus = resolvedTokenResult.updatedStatus
                resolvedTokenResult.accessToken
            }
            is com.mysmsapp.privatesms.feature.backup.ui.DriveTokenResolution.Failure -> {
                configRepository.updateDriveSyncStatus(
                    activeDriveStatus.copy(lastErrorType = resolvedTokenResult.errorType),
                )
                return buildExecutionReport(
                    safResult = safResult,
                    driveMirrored = false,
                    driveError = resolvedTokenResult.errorType,
                    counts = counts,
                )
            }
        }

    var driveBlobsUploaded = 0
    var driveBlobsSkipped = 0
    var knownRemoteBlobs: MutableSet<String>? = null
    if (referencedBlobTable.isNotEmpty()) {
        val remoteBlobs =
            try {
                driveSyncClient
                    .listRemoteBlobs(token, activeDriveStatus.scopeMode)
                    .mapTo(HashSet()) { it.lowercase() }
            } catch (_: java.io.IOException) {
                logger.warn("drive_mirror_list_remote_blobs_failed")
                val networkError = com.mysmsapp.privatesms.core.model.DriveOAuthErrorType.NETWORK_UNAVAILABLE
                configRepository.updateDriveSyncStatus(activeDriveStatus.copy(lastErrorType = networkError))
                return buildExecutionReport(
                    safResult = safResult,
                    driveMirrored = false,
                    driveError = networkError,
                    driveErrorDiagnosticCode = "blob_list_incomplete_or_io_error",
                    counts = counts,
                )
            }
        knownRemoteBlobs = remoteBlobs
        val uploadSummary =
            uploadMissingDriveBlobs(
                driveSyncClient = driveSyncClient,
                maxConcurrentDriveBlobUploads = maxConcurrentDriveBlobUploads,
                token = token,
                scopeMode = activeDriveStatus.scopeMode,
                referencedBlobTable = referencedBlobTable,
                remoteBlobs = remoteBlobs,
                blobIndex = blobIndex,
            )
        driveBlobsUploaded = uploadSummary.uploadedCount
        driveBlobsSkipped = uploadSummary.skippedCount
        val failure = uploadSummary.failure
        if (failure != null) {
            configRepository.updateDriveSyncStatus(activeDriveStatus.copy(lastErrorType = failure.errorType))
            return buildExecutionReport(
                safResult = safResult,
                driveMirrored = false,
                driveError = failure.errorType,
                driveErrorDiagnosticCode = failure.diagnosticCode,
                driveBlobsUploaded = driveBlobsUploaded,
                driveBlobsSkipped = driveBlobsSkipped,
                counts = counts,
            )
        }
    }

    return when (
        val upload =
            driveSyncClient.uploadEncryptedArchiveStream(
                DriveArchiveUploadRequest(
                    accessToken = token,
                    scopeMode = activeDriveStatus.scopeMode,
                    fileName = safResult.writtenEntry.name,
                    archiveSizeBytes = safResult.writtenEntry.sizeBytes,
                    openArchiveStream = { safStorage.openBackupStream(safConfig.treeUri, safResult.writtenEntry.uriString) },
                    retentionPolicy = schedule.toRetentionPolicy(),
                    nowEpochMs = nowEpochMs,
                ),
            )
    ) {
        is com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome.Success -> {
            val currentArchiveBlobShas = buildReferencedBlobStorageIds(referencedBlobTable)
            val verifiedArchiveBlobIndex = configRepository.getVerifiedDriveArchiveBlobIndex()
            recordUploadedArchiveInBlobIndex(
                index = verifiedArchiveBlobIndex,
                scopeMode = activeDriveStatus.scopeMode,
                fileId = upload.fileId,
                md5Checksum = upload.md5Checksum,
                sizeBytes = upload.sizeBytes ?: safResult.writtenEntry.sizeBytes.takeIf { it >= 0L },
                referencedBlobStorageIds = currentArchiveBlobShas,
            )
            val drivePruned =
                pruneRemoteDriveBlobsFailClosed(
                    driveSyncClient = driveSyncClient,
                    logger = logger,
                    token = token,
                    scopeMode = activeDriveStatus.scopeMode,
                    uploadedArchiveFileId = upload.fileId,
                    currentArchiveBlobShas = currentArchiveBlobShas,
                    knownRemoteBlobs = knownRemoteBlobs,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    verifiedArchiveBlobIndex = verifiedArchiveBlobIndex,
                )
            configRepository.updateDriveSyncStatus(
                activeDriveStatus.copy(
                    lastSyncedEpochMs = nowEpochMs,
                    lastErrorType = com.mysmsapp.privatesms.core.model.DriveOAuthErrorType.NONE,
                    remoteFolderId = upload.folderId ?: activeDriveStatus.remoteFolderId,
                ),
            )
            buildExecutionReport(
                safResult = safResult,
                driveMirrored = true,
                driveError = com.mysmsapp.privatesms.core.model.DriveOAuthErrorType.NONE,
                driveBlobsUploaded = driveBlobsUploaded,
                driveBlobsSkipped = driveBlobsSkipped,
                driveBlobsPruned = drivePruned,
                counts = counts,
            )
        }
        is com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome.Failure -> {
            configRepository.updateDriveSyncStatus(activeDriveStatus.copy(lastErrorType = upload.errorType))
            buildExecutionReport(
                safResult = safResult,
                driveMirrored = false,
                driveError = upload.errorType,
                driveErrorDiagnosticCode = upload.diagnosticCode,
                driveBlobsUploaded = driveBlobsUploaded,
                driveBlobsSkipped = driveBlobsSkipped,
                counts = counts,
            )
        }
    }
}

internal data class BackupExecutionCounts(
    val newBlobsEncrypted: Int,
    val existingBlobsSkipped: Int,
    val messageCount: Int,
    val senderRuleCount: Int,
    val financeRecordCount: Int,
)

@Suppress("LongParameterList")
private fun buildExecutionReport(
    safResult: com.mysmsapp.privatesms.feature.backup.saf.SafWriteAndVerifyResult,
    driveMirrored: Boolean,
    driveError: com.mysmsapp.privatesms.core.model.DriveOAuthErrorType,
    counts: BackupExecutionCounts,
    driveErrorDiagnosticCode: String? = null,
    driveBlobsUploaded: Int = 0,
    driveBlobsSkipped: Int = 0,
    driveBlobsPruned: Int = 0,
): BackupExecutionReport =
    BackupExecutionReport(
        safResult = safResult,
        driveMirrored = driveMirrored,
        driveError = driveError,
        driveErrorDiagnosticCode = driveErrorDiagnosticCode,
        newBlobsEncrypted = counts.newBlobsEncrypted,
        existingBlobsSkipped = counts.existingBlobsSkipped,
        driveBlobsUploaded = driveBlobsUploaded,
        driveBlobsSkipped = driveBlobsSkipped,
        driveBlobsPruned = driveBlobsPruned,
        messageCount = counts.messageCount,
        senderRuleCount = counts.senderRuleCount,
        financeRecordCount = counts.financeRecordCount,
    )

@Suppress("LongParameterList", "TooGenericExceptionCaught")
internal suspend fun pruneRemoteDriveBlobsFailClosed(
    driveSyncClient: DriveSyncClient,
    logger: PrivacySafeLogger,
    token: String,
    scopeMode: DriveSyncScopeMode,
    uploadedArchiveFileId: String,
    currentArchiveBlobShas: Set<String>,
    knownRemoteBlobs: Set<String>?,
    passphrase: CharArray,
    recoveryKey: RecoveryKey,
    verifiedArchiveBlobIndex: VerifiedDriveArchiveBlobIndex? = null,
): Int {
    val normalizedCurrentShas = currentArchiveBlobShas.mapTo(HashSet()) { it.lowercase() }
    val remoteBlobs = resolveRemoteBlobsForPruning(driveSyncClient, logger, token, scopeMode, knownRemoteBlobs) ?: return 0
    if (remoteBlobs.none { it !in normalizedCurrentShas }) {
        return 0
    }

    val retainedArchives = listRetainedRemoteArchivesForPruning(driveSyncClient, logger, token, scopeMode) ?: return 0
    verifiedArchiveBlobIndex?.retainOnly(scopeMode, retainedArchives.mapTo(HashSet()) { it.fileId })
    val uploadedArchive = retainedArchives.firstOrNull { it.fileId == uploadedArchiveFileId }
    if (uploadedArchive == null) {
        logger.warn("drive_blob_gc_skipped_uploaded_archive_missing")
        return 0
    }
    persistVerifiedArchiveToIndex(
        index = verifiedArchiveBlobIndex,
        scopeMode = scopeMode,
        archive = uploadedArchive,
        referencedBlobStorageIds = normalizedCurrentShas,
    )
    val verifiedReferencedShas =
        collectVerifiedReferencedShasForPruning(
            driveSyncClient = driveSyncClient,
            token = token,
            scopeMode = scopeMode,
            retainedArchives = retainedArchives,
            uploadedArchiveFileId = uploadedArchiveFileId,
            normalizedCurrentShas = normalizedCurrentShas,
            remoteBlobs = remoteBlobs,
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            verifiedArchiveBlobIndex = verifiedArchiveBlobIndex,
        )
    if (verifiedReferencedShas == null) {
        logger.warn("drive_blob_gc_skipped_unverified_remote_archive")
        return 0
    }

    if (remoteBlobs.none { it !in verifiedReferencedShas }) {
        return 0
    }

    return try {
        driveSyncClient.pruneUnreferencedBlobs(
            accessToken = token,
            scopeMode = scopeMode,
            referencedBlobShas = verifiedReferencedShas,
        )
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        logger.warn("drive_blob_gc_prune_failed")
        0
    }
}

@Suppress("LongParameterList")
private fun recordUploadedArchiveInBlobIndex(
    index: VerifiedDriveArchiveBlobIndex?,
    scopeMode: DriveSyncScopeMode,
    fileId: String,
    md5Checksum: String?,
    sizeBytes: Long?,
    referencedBlobStorageIds: Set<String>,
) {
    if (index == null) return
    val normalizedMd5 = md5Checksum?.trim()
    if (normalizedMd5.isNullOrBlank() || sizeBytes == null || sizeBytes < 0L) return
    index.put(
        VerifiedDriveArchiveBlobEntry(
            scopeMode = scopeMode,
            fileId = fileId,
            md5Checksum = normalizedMd5,
            sizeBytes = sizeBytes,
            referencedBlobStorageIds = referencedBlobStorageIds,
        ),
    )
}

@Suppress("LongParameterList")
private suspend fun collectVerifiedReferencedShasForPruning(
    driveSyncClient: DriveSyncClient,
    token: String,
    scopeMode: DriveSyncScopeMode,
    retainedArchives: List<DriveRemoteArchive>,
    uploadedArchiveFileId: String,
    normalizedCurrentShas: Set<String>,
    remoteBlobs: Set<String>,
    passphrase: CharArray,
    recoveryKey: RecoveryKey,
    verifiedArchiveBlobIndex: VerifiedDriveArchiveBlobIndex?,
): Set<String>? {
    val preResolvedShasByFileId =
        HashMap(
            buildPreResolvedShasFromCache(
                index = verifiedArchiveBlobIndex,
                scopeMode = scopeMode,
                retainedArchives = retainedArchives,
            ),
        ).apply {
            put(uploadedArchiveFileId, normalizedCurrentShas)
        }
    return collectVerifiedRemoteArchiveBlobShas(
        accessToken = token,
        scopeMode = scopeMode,
        retainedArchives = retainedArchives,
        passphrase = passphrase,
        recoveryKey = recoveryKey,
        driveSyncClient = driveSyncClient,
        preResolvedShasByFileId = preResolvedShasByFileId,
        candidateRemoteBlobs = remoteBlobs,
        onArchiveVerified = { verifiedArchive, shas ->
            persistVerifiedArchiveToIndex(
                index = verifiedArchiveBlobIndex,
                scopeMode = scopeMode,
                archive = verifiedArchive,
                referencedBlobStorageIds = shas,
            )
        },
    )
}

@Suppress("TooGenericExceptionCaught")
private suspend fun resolveRemoteBlobsForPruning(
    driveSyncClient: DriveSyncClient,
    logger: PrivacySafeLogger,
    token: String,
    scopeMode: DriveSyncScopeMode,
    knownRemoteBlobs: Set<String>?,
): Set<String>? =
    knownRemoteBlobs ?: try {
        driveSyncClient
            .listRemoteBlobs(token, scopeMode)
            .mapTo(HashSet()) { it.lowercase() }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        logger.warn("drive_blob_gc_skipped_list_remote_blobs_failed")
        null
    }

@Suppress("TooGenericExceptionCaught")
private suspend fun listRetainedRemoteArchivesForPruning(
    driveSyncClient: DriveSyncClient,
    logger: PrivacySafeLogger,
    token: String,
    scopeMode: DriveSyncScopeMode,
): List<DriveRemoteArchive>? =
    try {
        when (val listOutcome = driveSyncClient.listRemoteArchives(token, scopeMode)) {
            is DriveArchiveListOutcome.Success -> listOutcome.archives
            is DriveArchiveListOutcome.Failure -> {
                logger.warn("drive_blob_gc_skipped_list_remote_archives_failed")
                null
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        logger.warn("drive_blob_gc_skipped_list_remote_archives_failed")
        null
    }

@Suppress("LongParameterList")
internal suspend fun uploadMissingDriveBlobs(
    driveSyncClient: DriveSyncClient,
    maxConcurrentDriveBlobUploads: Int,
    token: String,
    scopeMode: DriveSyncScopeMode,
    referencedBlobTable: Map<String, com.mysmsapp.privatesms.core.model.SidecarBlobReference>,
    remoteBlobs: MutableSet<String>,
    blobIndex: com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex,
): BlobUploadBatchResult {
    val entriesWithStorageIds = referencedBlobTable.entries.map { (sha256, ref) -> Triple(sha256, ref, ref.storageId()) }
    val (alreadyRemote, pendingUploads) = entriesWithStorageIds.partition { (_, _, storageId) -> storageId in remoteBlobs }
    if (pendingUploads.isEmpty()) {
        return BlobUploadBatchResult(uploadedCount = 0, skippedCount = alreadyRemote.size, failure = null)
    }

    val semaphore = Semaphore(maxConcurrentDriveBlobUploads)
    val uploadedCount =
        java.util.concurrent.atomic
            .AtomicInteger(0)
    val uploadedBlobIds =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet<String>()
    val firstFailure =
        java.util.concurrent.atomic
            .AtomicReference<com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome.Failure?>(null)

    val failure =
        try {
            coroutineScope {
                for ((sha256, ref, storageId) in pendingUploads) {
                    launch {
                        semaphore.withPermit {
                            ensureActive()
                            val outcome =
                                driveSyncClient.uploadEncryptedBlobStream(
                                    accessToken = token,
                                    scopeMode = scopeMode,
                                    sha256Hex = storageId,
                                    encryptedSizeBytes = ref.encryptedSizeBytes.takeIf { it > 0L } ?: -1L,
                                    openBlobStream = { openLocalBlobForDriveUpload(blobIndex, storageId, sha256) },
                                )
                            when (outcome) {
                                is com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome.Success -> {
                                    uploadedCount.incrementAndGet()
                                    uploadedBlobIds.add(storageId)
                                }
                                is com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome.Failure -> {
                                    firstFailure.compareAndSet(null, outcome)
                                    throw BlobUploadFailureException(outcome)
                                }
                            }
                        }
                    }
                }
            }
            null
        } catch (abort: BlobUploadFailureException) {
            firstFailure.get() ?: abort.failure
        }

    remoteBlobs.addAll(uploadedBlobIds)
    return BlobUploadBatchResult(uploadedCount = uploadedCount.get(), skippedCount = alreadyRemote.size, failure = failure)
}

private fun openLocalBlobForDriveUpload(
    blobIndex: com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex,
    storageId: String,
    legacySha256: String,
): java.io.InputStream =
    if (blobIndex.contains(storageId)) {
        blobIndex.openInputStream(storageId)
    } else {
        blobIndex.openInputStream(legacySha256)
    }

internal data class BlobUploadBatchResult(
    val uploadedCount: Int,
    val skippedCount: Int,
    val failure: com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome.Failure?,
)

private class BlobUploadFailureException(
    val failure: com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome.Failure,
) : RuntimeException("Drive blob upload failed: ${failure.diagnosticCode}")
