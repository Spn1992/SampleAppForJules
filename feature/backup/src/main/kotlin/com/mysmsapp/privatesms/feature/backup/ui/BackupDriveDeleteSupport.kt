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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.PushbackInputStream
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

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
): DriveSingleDeleteResult =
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
                    return@withContext DriveSingleDeleteResult.Failed(
                        "Google Drive authentication required (${tokenResolution.errorType.name})",
                    )
            }

        val scopeMode = archive.scopeMode
        when (val delOutcome = driveSyncClient.deleteRemoteArchive(accessToken, scopeMode, archive.fileId)) {
            is DriveDeleteOutcome.Failure ->
                return@withContext DriveSingleDeleteResult.Failed(
                    "Could not delete ${archive.name} (${delOutcome.diagnosticCode})",
                )
            is DriveDeleteOutcome.Success -> Unit
        }

        val remainingOutcome = driveSyncClient.listRemoteArchives(accessToken, scopeMode)
        val remainingArchives =
            when (remainingOutcome) {
                is DriveArchiveListOutcome.Success -> remainingOutcome.archives
                is DriveArchiveListOutcome.Failure ->
                    return@withContext DriveSingleDeleteResult.Success(
                        deletedArchive = archive,
                        remainingArchives = emptyList(),
                        prunedBlobCount = 0,
                        skippedBlobPruningReason = "Could not verify remaining remote manifests; remote blobs retained safely.",
                    )
            }

        if (remainingArchives.isEmpty()) {
            val pruned =
                runCatching {
                    driveSyncClient.pruneUnreferencedBlobs(accessToken, scopeMode, emptySet())
                }.getOrDefault(0)
            return@withContext DriveSingleDeleteResult.Success(
                deletedArchive = archive,
                remainingArchives = emptyList(),
                prunedBlobCount = pruned,
            )
        }

        val referencedShas = LinkedHashSet<String>()
        val passphrase = runCatching { configRepository.getPassphraseChars() }.getOrNull()
        val recoveryKey = runCatching { RecoveryKey.parse(configRepository.getPrintableRecoveryKey()) }.getOrNull()
        var allVerified = true

        try {
            for (remaining in remainingArchives) {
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
                    allVerified = false
                    break
                }
                referencedShas.addAll(shas)
            }
        } finally {
            if (passphrase != null) {
                SecretMemory.zeroize(passphrase)
            }
        }

        if (!allVerified) {
            return@withContext DriveSingleDeleteResult.Success(
                deletedArchive = archive,
                remainingArchives = remainingArchives,
                prunedBlobCount = 0,
                skippedBlobPruningReason = "One or more remaining archives could not be verified cleanly; remote blobs retained safely.",
            )
        }

        val pruned =
            runCatching {
                driveSyncClient.pruneUnreferencedBlobs(accessToken, scopeMode, referencedShas)
            }.getOrDefault(0)

        DriveSingleDeleteResult.Success(
            deletedArchive = archive,
            remainingArchives = remainingArchives,
            prunedBlobCount = pruned,
        )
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
        driveSyncClient.openRemoteArchiveInputStream(accessToken, scopeMode, fileId).use { raw ->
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
                        "Google Drive authentication required (${tokenResolution.errorType.name})",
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
                    "Could not delete cloud backups (${outcome.diagnosticCode})",
                )
        }
    }
