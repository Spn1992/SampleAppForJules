package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.StandardBackupTransportModule
import com.mysmsapp.privatesms.feature.backup.saf.parseBlobShaFromName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@Serializable
private data class DriveFileListResponse(
    val files: List<DriveFileItem> = emptyList(),
    val nextPageToken: String? = null,
)

private data class FolderCacheKey(
    val scopeMode: DriveSyncScopeMode,
    val tokenFingerprint: String,
)

private data class SubfolderCacheKey(
    val scopeMode: DriveSyncScopeMode,
    val tokenFingerprint: String,
    val parentFolderId: String,
    val folderName: String,
)

@Serializable
private data class DriveFileItem(
    val id: String,
    val name: String,
    val createdTime: String? = null,
    val size: String? = null,
)

@Serializable
private data class DriveCreateFileMetadata(
    val name: String,
    val mimeType: String? = null,
    val parents: List<String>? = null,
)

class OkHttpGoogleDriveSyncClient(
    private val logger: PrivacySafeLogger,
    private val baseApiUrl: String = DEFAULT_DRIVE_API_BASE_URL,
    private val httpClient: OkHttpClient = StandardBackupTransportModule.provideDriveBackupHttpClient(),
    private val maxConcurrentDeletes: Int = DEFAULT_MAX_CONCURRENT_REQUESTS,
) : DriveSyncClient {
    init {
        require(maxConcurrentDeletes >= 1) { "maxConcurrentDeletes must be >= 1" }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val folderResolutionLock = Any()
    private val rootFolderCache = ConcurrentHashMap<FolderCacheKey, String>()
    private val subfolderCache = ConcurrentHashMap<SubfolderCacheKey, String>()
    private val blobFileIdCache = ConcurrentHashMap<FolderCacheKey, ConcurrentHashMap<String, String>>()

    override val isSupportedInFlavor: Boolean = true

    override suspend fun uploadEncryptedArchiveStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveSizeBytes: Long,
        openArchiveStream: () -> InputStream,
        keepLastN: Int,
    ): DriveUploadOutcome =
        withContext(Dispatchers.IO) {
            validateAllowedScope(scopeMode)
            // Guardrail: verify archive carries an encrypted PSMSBK01 (or legacy PSMSBAK1) magic header
            // before any network upload without buffering the full archive in RAM.
            verifyEncryptedMagicPrefix(openArchiveStream)

            try {
                val parentFolderId =
                    when (val folderRes = resolveBackupRootFolder(accessToken, scopeMode)) {
                        is FolderResolution.Ok -> folderRes.folderId
                        is FolderResolution.NotFound -> return@withContext DriveUploadOutcome.Failure(
                            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                            diagnosticCode = "drive_folder_not_found",
                        )
                        is FolderResolution.Error -> return@withContext folderRes.failure
                    }

                val metadata =
                    DriveCreateFileMetadata(
                        name = fileName,
                        mimeType = OCTET_STREAM_MIME,
                        parents = listOf(parentFolderId),
                    )
                val metadataBody =
                    json
                        .encodeToString(metadata)
                        .toRequestBody(JSON_MEDIA_TYPE)
                val archiveBody =
                    streamingRequestBody(
                        contentLength = archiveSizeBytes,
                        contentType = OCTET_STREAM_MEDIA_TYPE,
                        openStream = openArchiveStream,
                    )

                val multipart =
                    MultipartBody
                        .Builder()
                        .setType("multipart/related".toMediaType())
                        .addPart(metadataBody)
                        .addPart(archiveBody)
                        .build()

                val uploadUrl = "$baseApiUrl/upload/drive/v3/files?uploadType=multipart&fields=id,name"
                val uploadRequest =
                    Request
                        .Builder()
                        .url(uploadUrl)
                        .header("Authorization", "Bearer $accessToken")
                        .post(multipart)
                        .build()

                val uploadedFile: DriveFileItem =
                    httpClient.newCall(uploadRequest).execute().use { resp ->
                        val respBody = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            if (resp.code == HTTP_NOT_FOUND || resp.code == HTTP_UNAUTHORIZED || resp.code == HTTP_FORBIDDEN) {
                                evictFolderCache(accessToken, scopeMode)
                            }
                            val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(resp.code, respBody)
                            logger.warn(
                                event = "drive_upload_failed",
                                attributes = mapOf("statusCode" to resp.code.toString()),
                            )
                            return@withContext DriveUploadOutcome.Failure(errType, "http_${resp.code}")
                        }
                        json.decodeFromString<DriveFileItem>(respBody)
                    }

                val rotated =
                    rotateRemoteArchives(
                        accessToken = accessToken,
                        scopeMode = scopeMode,
                        parentFolderId = parentFolderId,
                        keepLastN = keepLastN,
                    )

                logger.info(
                    event = "drive_upload_completed",
                    attributes =
                        mapOf(
                            "sizeBytes" to archiveSizeBytes.toString(),
                            "rotatedCount" to rotated.toString(),
                        ),
                )

                DriveUploadOutcome.Success(
                    fileId = uploadedFile.id,
                    folderId = parentFolderId.takeIf { scopeMode == DriveSyncScopeMode.DRIVE_FILE_VISIBLE },
                    rotatedOutCount = rotated,
                )
            } catch (_: IOException) {
                logger.warn("drive_network_unavailable")
                DriveUploadOutcome.Failure(
                    errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                    diagnosticCode = "io_exception",
                )
            }
        }

    override suspend fun listRemoteArchives(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveArchiveListOutcome =
        withContext(Dispatchers.IO) {
            validateAllowedScope(scopeMode)
            try {
                val rootFolderId =
                    when (val root = resolveBackupRootFolder(accessToken, scopeMode, createIfMissing = false)) {
                        is FolderResolution.Ok -> root.folderId
                        is FolderResolution.NotFound -> return@withContext DriveArchiveListOutcome.Success(emptyList())
                        is FolderResolution.Error ->
                            return@withContext DriveArchiveListOutcome.Failure(
                                errorType = root.failure.errorType,
                                diagnosticCode = root.failure.diagnosticCode,
                            )
                    }

                val space = driveSpaceFor(scopeMode)
                val query = "'$rootFolderId' in parents and trashed = false"
                val listUrl =
                    "$baseApiUrl/drive/v3/files"
                        .toHttpUrl()
                        .newBuilder()
                        .addQueryParameter("spaces", space)
                        .addQueryParameter("q", query)
                        .addQueryParameter("orderBy", "createdTime desc")
                        .addQueryParameter("fields", "files(id,name,createdTime,size)")
                        .build()

                val listReq =
                    Request
                        .Builder()
                        .url(listUrl)
                        .header("Authorization", "Bearer $accessToken")
                        .get()
                        .build()

                httpClient.newCall(listReq).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(resp.code, body)
                        logger.warn(
                            event = "drive_archive_list_failed",
                            attributes = mapOf("statusCode" to resp.code.toString()),
                        )
                        return@withContext DriveArchiveListOutcome.Failure(
                            errorType = errType,
                            diagnosticCode = "archive_list_http_${resp.code}",
                        )
                    }
                    DriveArchiveListOutcome.Success(parseAndSortRemoteArchives(body, scopeMode))
                }
            } catch (_: IOException) {
                logger.warn("drive_archive_list_network_unavailable")
                DriveArchiveListOutcome.Failure(
                    errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                    diagnosticCode = "archive_list_io_exception",
                )
            }
        }

    private fun parseAndSortRemoteArchives(
        body: String,
        scopeMode: DriveSyncScopeMode,
    ): List<DriveRemoteArchive> =
        json
            .decodeFromString<DriveFileListResponse>(body)
            .files
            .filter { it.name.endsWith(ARCHIVE_EXTENSION) }
            .map { item ->
                DriveRemoteArchive(
                    fileId = item.id,
                    name = item.name,
                    sizeBytes = item.size?.toLongOrNull(),
                    createdTimeEpochMs = parseDriveTimestampEpochMs(item.createdTime),
                    createdTimeIso = item.createdTime,
                    scopeMode = scopeMode,
                )
            }.sortedWith(
                compareByDescending<DriveRemoteArchive> { it.createdTimeEpochMs ?: Long.MIN_VALUE }
                    .thenByDescending { it.name },
            )

    override suspend fun openRemoteArchiveInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ): InputStream =
        withContext(Dispatchers.IO) {
            validateAllowedScope(scopeMode)
            require(fileId.isNotBlank()) { "Remote Drive archive fileId must not be blank" }
            openDriveFileMediaStream(
                accessToken = accessToken,
                fileId = fileId,
                resourceLabel = "archive",
            )
        }

    override suspend fun listRemoteBlobs(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): Set<String> =
        withContext(Dispatchers.IO) {
            validateAllowedScope(scopeMode)
            val rootFolderId =
                when (val root = resolveBackupRootFolder(accessToken, scopeMode, createIfMissing = false)) {
                    is FolderResolution.Ok -> root.folderId
                    is FolderResolution.Error -> return@withContext emptySet()
                    is FolderResolution.NotFound -> return@withContext emptySet()
                }
            val blobsFolderId =
                when (
                    val blobs =
                        resolveSubfolder(
                            accessToken,
                            scopeMode,
                            rootFolderId,
                            DriveSyncClient.BLOBS_SUBFOLDER_NAME,
                            createIfMissing = false,
                        )
                ) {
                    is FolderResolution.Ok -> blobs.folderId
                    is FolderResolution.Error -> return@withContext emptySet()
                    is FolderResolution.NotFound -> return@withContext emptySet()
                }
            val listed = listBlobFilesInFolder(accessToken, scopeMode, blobsFolderId)
            val blobMap = ConcurrentHashMap<String, String>()
            val shas = HashSet<String>(listed.items.size)
            for (item in listed.items) {
                val sha = parseBlobShaFromName(item.name) ?: continue
                shas.add(sha)
                if (blobMap.size < MAX_BLOB_FILE_ID_CACHE_ENTRIES) {
                    blobMap[sha] = item.id
                }
            }
            if (listed.complete) {
                replaceBlobFileIdCache(accessToken, scopeMode, blobMap)
            }
            shas
        }

    override suspend fun blobExists(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
    ): Boolean =
        withContext(Dispatchers.IO) {
            validateAllowedScope(scopeMode)
            val fileName = SidecarBlobCipher.blobFileName(sha256Hex)
            val rootFolderId =
                when (val root = resolveBackupRootFolder(accessToken, scopeMode, createIfMissing = false)) {
                    is FolderResolution.Ok -> root.folderId
                    else -> return@withContext false
                }
            val blobsFolderId =
                when (
                    val blobs =
                        resolveSubfolder(
                            accessToken,
                            scopeMode,
                            rootFolderId,
                            DriveSyncClient.BLOBS_SUBFOLDER_NAME,
                            createIfMissing = false,
                        )
                ) {
                    is FolderResolution.Ok -> blobs.folderId
                    else -> return@withContext false
                }
            findFileInFolder(accessToken, scopeMode, blobsFolderId, fileName) != null
        }

    override suspend fun uploadEncryptedBlobStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
        encryptedSizeBytes: Long,
        openBlobStream: () -> InputStream,
    ): DriveUploadOutcome =
        withContext(Dispatchers.IO) {
            validateAllowedScope(scopeMode)
            val fileName = SidecarBlobCipher.blobFileName(sha256Hex)

            try {
                val rootFolderId =
                    when (val root = resolveBackupRootFolder(accessToken, scopeMode, createIfMissing = true)) {
                        is FolderResolution.Ok -> root.folderId
                        is FolderResolution.Error -> return@withContext root.failure
                        is FolderResolution.NotFound -> return@withContext DriveUploadOutcome.Failure(
                            DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                            "root_folder_not_found",
                        )
                    }
                val blobsFolderId =
                    when (
                        val blobs =
                            resolveSubfolder(
                                accessToken = accessToken,
                                scopeMode = scopeMode,
                                parentFolderId = rootFolderId,
                                folderName = DriveSyncClient.BLOBS_SUBFOLDER_NAME,
                                createIfMissing = true,
                            )
                    ) {
                        is FolderResolution.Ok -> blobs.folderId
                        is FolderResolution.Error -> return@withContext blobs.failure
                        is FolderResolution.NotFound -> return@withContext DriveUploadOutcome.Failure(
                            DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                            "blobs_folder_not_found",
                        )
                    }

                val metadata =
                    DriveCreateFileMetadata(
                        name = fileName,
                        mimeType = OCTET_STREAM_MIME,
                        parents = listOf(blobsFolderId),
                    )
                val metadataBody = json.encodeToString(metadata).toRequestBody(JSON_MEDIA_TYPE)
                val blobBody =
                    streamingRequestBody(
                        contentLength = encryptedSizeBytes,
                        contentType = OCTET_STREAM_MEDIA_TYPE,
                        openStream = openBlobStream,
                    )

                val multipart =
                    MultipartBody
                        .Builder()
                        .setType("multipart/related".toMediaType())
                        .addPart(metadataBody)
                        .addPart(blobBody)
                        .build()

                val uploadUrl = "$baseApiUrl/upload/drive/v3/files?uploadType=multipart&fields=id,name"
                val uploadRequest =
                    Request
                        .Builder()
                        .url(uploadUrl)
                        .header("Authorization", "Bearer $accessToken")
                        .post(multipart)
                        .build()

                val uploaded: DriveFileItem =
                    executeCancellable(uploadRequest).use { resp ->
                        val respBody = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            if (resp.code == HTTP_NOT_FOUND || resp.code == HTTP_UNAUTHORIZED || resp.code == HTTP_FORBIDDEN) {
                                evictFolderCache(accessToken, scopeMode)
                            }
                            val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(resp.code, respBody)
                            logger.warn(
                                event = "drive_blob_upload_failed",
                                attributes = mapOf("statusCode" to resp.code.toString()),
                            )
                            return@withContext DriveUploadOutcome.Failure(errType, "blob_http_${resp.code}")
                        }
                        json.decodeFromString<DriveFileItem>(respBody)
                    }

                DriveUploadOutcome.Success(
                    fileId = uploaded.id,
                    folderId = blobsFolderId,
                    rotatedOutCount = 0,
                )
            } catch (_: IOException) {
                logger.warn("drive_blob_network_unavailable")
                DriveUploadOutcome.Failure(
                    errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                    diagnosticCode = "blob_io_exception",
                )
            }
        }

    override suspend fun openRemoteBlobInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
    ): InputStream =
        withContext(Dispatchers.IO) {
            validateAllowedScope(scopeMode)
            val normalizedSha = sha256Hex.trim().lowercase()
            val fileName = SidecarBlobCipher.blobFileName(normalizedSha)
            val cacheKey = FolderCacheKey(scopeMode, tokenFingerprint(accessToken))

            openCachedBlobInputStream(accessToken, scopeMode, cacheKey, normalizedSha, fileName)
                ?: openFallbackBlobInputStream(accessToken, scopeMode, cacheKey, normalizedSha, fileName)
        }

    private fun openCachedBlobInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        cacheKey: FolderCacheKey,
        normalizedSha: String,
        fileName: String,
    ): InputStream? {
        val cachedFileId = blobFileIdCache[cacheKey]?.get(normalizedSha) ?: return null
        return when (
            val attempt =
                tryOpenDriveFileMediaStream(
                    accessToken = accessToken,
                    fileId = cachedFileId,
                    resourceLabel = "blob $fileName",
                )
        ) {
            is MediaStreamResult.Success -> attempt.stream
            is MediaStreamResult.HttpError -> {
                if (attempt.code == HTTP_NOT_FOUND) {
                    blobFileIdCache[cacheKey]?.remove(normalizedSha, cachedFileId)
                    null
                } else {
                    if (attempt.code == HTTP_UNAUTHORIZED || attempt.code == HTTP_FORBIDDEN) {
                        evictFolderCache(accessToken, scopeMode)
                    }
                    throw IOException("Failed to download remote blob $fileName (HTTP ${attempt.code})")
                }
            }
        }
    }

    private fun openFallbackBlobInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        cacheKey: FolderCacheKey,
        normalizedSha: String,
        fileName: String,
    ): InputStream {
        val rootFolderId =
            when (val root = resolveBackupRootFolder(accessToken, scopeMode, createIfMissing = false)) {
                is FolderResolution.Ok -> root.folderId
                else -> throw IOException("Remote backup root folder not found")
            }
        val blobsFolderId =
            when (
                val blobs =
                    resolveSubfolder(
                        accessToken,
                        scopeMode,
                        rootFolderId,
                        DriveSyncClient.BLOBS_SUBFOLDER_NAME,
                        createIfMissing = false,
                    )
            ) {
                is FolderResolution.Ok -> blobs.folderId
                else -> throw IOException("Remote blobs/ folder not found")
            }
        val fileItem =
            findFileInFolder(accessToken, scopeMode, blobsFolderId, fileName)
                ?: throw IOException("Remote sidecar blob not found: $fileName")

        cacheBlobFileId(cacheKey, normalizedSha, fileItem.id)

        return when (
            val fallbackAttempt =
                tryOpenDriveFileMediaStream(
                    accessToken = accessToken,
                    fileId = fileItem.id,
                    resourceLabel = "blob $fileName",
                )
        ) {
            is MediaStreamResult.Success -> fallbackAttempt.stream
            is MediaStreamResult.HttpError -> {
                if (fallbackAttempt.code == HTTP_UNAUTHORIZED ||
                    fallbackAttempt.code == HTTP_FORBIDDEN ||
                    fallbackAttempt.code == HTTP_NOT_FOUND
                ) {
                    evictFolderCache(accessToken, scopeMode)
                }
                throw IOException("Failed to download remote blob $fileName (HTTP ${fallbackAttempt.code})")
            }
        }
    }

    private sealed interface MediaStreamResult {
        data class Success(
            val stream: InputStream,
        ) : MediaStreamResult

        data class HttpError(
            val code: Int,
        ) : MediaStreamResult
    }

    private fun openDriveFileMediaStream(
        accessToken: String,
        fileId: String,
        resourceLabel: String,
    ): InputStream =
        when (val result = tryOpenDriveFileMediaStream(accessToken, fileId, resourceLabel)) {
            is MediaStreamResult.Success -> result.stream
            is MediaStreamResult.HttpError ->
                throw IOException("Failed to download remote $resourceLabel (HTTP ${result.code})")
        }

    private fun tryOpenDriveFileMediaStream(
        accessToken: String,
        fileId: String,
        resourceLabel: String,
    ): MediaStreamResult {
        val downloadReq =
            Request
                .Builder()
                .url("$baseApiUrl/drive/v3/files/$fileId?alt=media")
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()

        val response = httpClient.newCall(downloadReq).execute()
        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            return MediaStreamResult.HttpError(code)
        }
        val bodyStream =
            response.body?.byteStream()
                ?: run {
                    response.close()
                    throw IOException("Empty response body for remote $resourceLabel")
                }

        return MediaStreamResult.Success(
            object : FilterInputStream(bodyStream) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        response.close()
                    }
                }
            },
        )
    }

    private fun parseDriveTimestampEpochMs(isoTimestamp: String?): Long? {
        if (isoTimestamp.isNullOrBlank()) return null
        return runCatching { Instant.parse(isoTimestamp).toEpochMilli() }.getOrNull()
    }

    override suspend fun pruneUnreferencedBlobs(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        referencedBlobShas: Set<String>,
    ): Int =
        withContext(Dispatchers.IO) {
            validateAllowedScope(scopeMode)
            val normalizedReferenced = referencedBlobShas.map { it.lowercase() }.toSet()
            val rootFolderId =
                when (val root = resolveBackupRootFolder(accessToken, scopeMode, createIfMissing = false)) {
                    is FolderResolution.Ok -> root.folderId
                    else -> return@withContext 0
                }
            val blobsFolderId =
                when (
                    val blobs =
                        resolveSubfolder(
                            accessToken,
                            scopeMode,
                            rootFolderId,
                            DriveSyncClient.BLOBS_SUBFOLDER_NAME,
                            createIfMissing = false,
                        )
                ) {
                    is FolderResolution.Ok -> blobs.folderId
                    else -> return@withContext 0
                }

            val remoteBlobs = listBlobFilesInFolder(accessToken, scopeMode, blobsFolderId).items
            val staleBlobs =
                remoteBlobs.mapNotNull { item ->
                    val sha = parseBlobShaFromName(item.name) ?: return@mapNotNull null
                    if (sha !in normalizedReferenced) sha to item.id else null
                }
            val cacheKey = FolderCacheKey(scopeMode, tokenFingerprint(accessToken))
            val fileIdToSha = staleBlobs.associate { (sha, fileId) -> fileId to sha }
            deleteFilesConcurrently(
                accessToken = accessToken,
                scopeMode = scopeMode,
                fileIds = staleBlobs.map { it.second },
                onDeleted = { deletedFileId ->
                    val deletedSha = fileIdToSha[deletedFileId]
                    if (deletedSha != null) {
                        blobFileIdCache[cacheKey]?.remove(deletedSha, deletedFileId)
                    }
                },
            )
        }

    override suspend fun deleteRemoteArchive(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ): DriveDeleteOutcome =
        withContext(Dispatchers.IO) {
            validateAllowedScope(scopeMode)
            try {
                val delReq =
                    Request
                        .Builder()
                        .url("$baseApiUrl/drive/v3/files/$fileId")
                        .header("Authorization", "Bearer $accessToken")
                        .delete()
                        .build()
                executeCancellable(delReq).use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.isSuccessful || resp.code == HTTP_NOT_FOUND) {
                        logger.info(
                            event = "drive_archive_deleted",
                            attributes = mapOf("statusCode" to resp.code.toString()),
                        )
                        DriveDeleteOutcome.Success(deletedFileId = fileId)
                    } else {
                        if (resp.code == HTTP_UNAUTHORIZED || resp.code == HTTP_FORBIDDEN) {
                            evictFolderCache(accessToken, scopeMode)
                        }
                        val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(resp.code, body)
                        logger.warn(
                            event = "drive_archive_delete_failed",
                            attributes = mapOf("statusCode" to resp.code.toString()),
                        )
                        DriveDeleteOutcome.Failure(errType, "delete_http_${resp.code}")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: IOException) {
                logger.warn("drive_archive_delete_network_unavailable")
                DriveDeleteOutcome.Failure(
                    errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                    diagnosticCode = "delete_io_exception",
                )
            }
        }

    override suspend fun deleteAllRemoteBackups(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveDeleteAllOutcome =
        withContext(Dispatchers.IO) {
            validateAllowedScope(scopeMode)
            currentCoroutineContext().ensureActive()
            try {
                executeDeleteAllRemoteBackups(accessToken, scopeMode)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: IOException) {
                logger.warn("drive_delete_all_network_unavailable")
                DriveDeleteAllOutcome.Failure(
                    errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                    diagnosticCode = "delete_all_io_exception",
                )
            }
        }

    private suspend fun executeDeleteAllRemoteBackups(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveDeleteAllOutcome {
        val rootFolderId =
            when (val root = resolveBackupRootFolder(accessToken, scopeMode, createIfMissing = false)) {
                is FolderResolution.Ok -> root.folderId
                is FolderResolution.NotFound ->
                    return DriveDeleteAllOutcome.Success(deletedArchiveCount = 0, deletedBlobCount = 0)
                is FolderResolution.Error ->
                    return DriveDeleteAllOutcome.Failure(
                        errorType = root.failure.errorType,
                        diagnosticCode = root.failure.diagnosticCode,
                    )
            }

        val archives =
            when (val archivesOutcome = listRemoteArchives(accessToken, scopeMode)) {
                is DriveArchiveListOutcome.Success -> archivesOutcome.archives
                is DriveArchiveListOutcome.Failure ->
                    return DriveDeleteAllOutcome.Failure(
                        errorType = archivesOutcome.errorType,
                        diagnosticCode = archivesOutcome.diagnosticCode,
                    )
            }

        val deletedArchives =
            when (val archiveDeleteResult = deleteArchivesConcurrently(accessToken, scopeMode, archives)) {
                is ArchiveBatchDeleteResult.Success -> archiveDeleteResult.deletedCount
                is ArchiveBatchDeleteResult.Failure ->
                    return DriveDeleteAllOutcome.Failure(
                        errorType = archiveDeleteResult.failure.errorType,
                        diagnosticCode = archiveDeleteResult.failure.diagnosticCode,
                    )
            }

        currentCoroutineContext().ensureActive()
        val deletedBlobs = deleteAllRemoteBlobsInRoot(accessToken, scopeMode, rootFolderId)
        logger.info(
            event = "drive_delete_all_completed",
            attributes =
                mapOf(
                    "deletedArchives" to deletedArchives.toString(),
                    "deletedBlobs" to deletedBlobs.toString(),
                ),
        )
        return DriveDeleteAllOutcome.Success(
            deletedArchiveCount = deletedArchives,
            deletedBlobCount = deletedBlobs,
        )
    }

    private sealed interface ArchiveBatchDeleteResult {
        data class Success(
            val deletedCount: Int,
        ) : ArchiveBatchDeleteResult

        data class Failure(
            val failure: DriveDeleteOutcome.Failure,
        ) : ArchiveBatchDeleteResult
    }

    private suspend fun deleteArchivesConcurrently(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        archives: List<DriveRemoteArchive>,
    ): ArchiveBatchDeleteResult {
        if (archives.isEmpty()) return ArchiveBatchDeleteResult.Success(0)
        val semaphore = Semaphore(maxConcurrentDeletes)
        val deletedCount = AtomicInteger(0)
        val firstFailure = AtomicReference<DriveDeleteOutcome.Failure?>(null)
        val childJobs = CopyOnWriteArrayList<Job>()

        coroutineScope {
            for (archive in archives) {
                val job =
                    launch(Dispatchers.IO) {
                        semaphore.withPermit {
                            currentCoroutineContext().ensureActive()
                            if (firstFailure.get() != null) return@withPermit
                            when (val del = deleteRemoteArchive(accessToken, scopeMode, archive.fileId)) {
                                is DriveDeleteOutcome.Success -> deletedCount.incrementAndGet()
                                is DriveDeleteOutcome.Failure -> {
                                    if (firstFailure.compareAndSet(null, del)) {
                                        childJobs.forEach { it.cancel() }
                                    }
                                }
                            }
                        }
                    }
                childJobs.add(job)
            }
        }
        currentCoroutineContext().ensureActive()
        val failure = firstFailure.get()
        return if (failure != null) {
            ArchiveBatchDeleteResult.Failure(failure)
        } else {
            ArchiveBatchDeleteResult.Success(deletedCount.get())
        }
    }

    private suspend fun deleteAllRemoteBlobsInRoot(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        rootFolderId: String,
    ): Int {
        val blobsFolderId =
            when (
                val blobs =
                    resolveSubfolder(
                        accessToken,
                        scopeMode,
                        rootFolderId,
                        DriveSyncClient.BLOBS_SUBFOLDER_NAME,
                        createIfMissing = false,
                    )
            ) {
                is FolderResolution.Ok -> blobs.folderId
                else -> return 0
            }
        val remoteBlobs = listBlobFilesInFolder(accessToken, scopeMode, blobsFolderId).items
        val deletedBlobs =
            deleteFilesConcurrently(
                accessToken = accessToken,
                scopeMode = scopeMode,
                fileIds = remoteBlobs.map { it.id },
                treatNotFoundAsDeleted = true,
            )
        blobFileIdCache.remove(FolderCacheKey(scopeMode, tokenFingerprint(accessToken)))
        return deletedBlobs
    }

    private fun verifyEncryptedMagicPrefix(openArchiveStream: () -> InputStream) {
        val prefix = ByteArray(8)
        var totalRead = 0
        openArchiveStream().use { input ->
            while (totalRead < prefix.size) {
                val r = input.read(prefix, totalRead, prefix.size - totalRead)
                if (r < 0) break
                totalRead += r
            }
        }
        if (totalRead < 8 ||
            (!PsmsbakArchiveCodec.hasStreamingMagic(prefix) && !PsmsbakArchiveCodec.hasLegacyMagic(prefix))
        ) {
            throw GeneralSecurityException("Refusing to upload unencrypted or invalid .psmsbak archive")
        }
    }

    private sealed interface FolderResolution {
        data class Ok(
            val folderId: String,
        ) : FolderResolution

        data object NotFound : FolderResolution

        data class Error(
            val failure: DriveUploadOutcome.Failure,
        ) : FolderResolution
    }

    private fun resolveBackupRootFolder(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        createIfMissing: Boolean = true,
    ): FolderResolution =
        when (scopeMode) {
            DriveSyncScopeMode.DRIVE_FILE_VISIBLE -> {
                val key = FolderCacheKey(scopeMode, tokenFingerprint(accessToken))
                rootFolderCache[key]?.let { return FolderResolution.Ok(it) }
                synchronized(folderResolutionLock) {
                    rootFolderCache[key]?.let { return FolderResolution.Ok(it) }
                    getOrCreateVisibleBackupFolder(accessToken, createIfMissing).also { res ->
                        if (res is FolderResolution.Ok) {
                            cacheEntry(rootFolderCache, key, res.folderId)
                        }
                    }
                }
            }
            DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN ->
                FolderResolution.Ok("appDataFolder")
        }

    private fun getOrCreateVisibleBackupFolder(
        accessToken: String,
        createIfMissing: Boolean = true,
    ): FolderResolution {
        val query =
            "name = '${DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME}' and " +
                "mimeType = '$FOLDER_MIME_TYPE' and trashed = false"
        val listUrl =
            "$baseApiUrl/drive/v3/files"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("spaces", "drive")
                .addQueryParameter("q", query)
                .addQueryParameter("fields", "files(id,name)")
                .build()

        val listReq =
            Request
                .Builder()
                .url(listUrl)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()

        httpClient.newCall(listReq).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(resp.code, body)
                return FolderResolution.Error(DriveUploadOutcome.Failure(errType, "folder_query_${resp.code}"))
            }
            val parsed = json.decodeFromString<DriveFileListResponse>(body)
            parsed.files.firstOrNull()?.let { existing ->
                return FolderResolution.Ok(existing.id)
            }
        }

        if (!createIfMissing) return FolderResolution.NotFound

        val createMeta =
            DriveCreateFileMetadata(
                name = DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME,
                mimeType = FOLDER_MIME_TYPE,
            )
        val createReq =
            Request
                .Builder()
                .url("$baseApiUrl/drive/v3/files?fields=id,name")
                .header("Authorization", "Bearer $accessToken")
                .post(json.encodeToString(createMeta).toRequestBody(JSON_MEDIA_TYPE))
                .build()

        httpClient.newCall(createReq).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(resp.code, body)
                return FolderResolution.Error(DriveUploadOutcome.Failure(errType, "folder_create_${resp.code}"))
            }
            val created = json.decodeFromString<DriveFileItem>(body)
            return FolderResolution.Ok(created.id)
        }
    }

    private fun resolveSubfolder(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        parentFolderId: String,
        folderName: String,
        createIfMissing: Boolean,
    ): FolderResolution {
        val cacheKey = SubfolderCacheKey(scopeMode, tokenFingerprint(accessToken), parentFolderId, folderName)
        subfolderCache[cacheKey]?.let { return FolderResolution.Ok(it) }

        return synchronized(folderResolutionLock) {
            subfolderCache[cacheKey]?.let { return FolderResolution.Ok(it) }
            queryOrCreateSubfolder(
                accessToken = accessToken,
                cacheKey = cacheKey,
                createIfMissing = createIfMissing,
            )
        }
    }

    private fun queryOrCreateSubfolder(
        accessToken: String,
        cacheKey: SubfolderCacheKey,
        createIfMissing: Boolean,
    ): FolderResolution {
        val space = driveSpaceFor(cacheKey.scopeMode)
        val query =
            "name = '${cacheKey.folderName}' and '${cacheKey.parentFolderId}' in parents and " +
                "mimeType = '$FOLDER_MIME_TYPE' and trashed = false"
        val listUrl =
            "$baseApiUrl/drive/v3/files"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("spaces", space)
                .addQueryParameter("q", query)
                .addQueryParameter("fields", "files(id,name)")
                .build()

        val listReq =
            Request
                .Builder()
                .url(listUrl)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()

        httpClient.newCall(listReq).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(resp.code, body)
                return FolderResolution.Error(DriveUploadOutcome.Failure(errType, "subfolder_query_${resp.code}"))
            }
            val parsed = json.decodeFromString<DriveFileListResponse>(body)
            parsed.files.firstOrNull()?.let { existing ->
                cacheEntry(subfolderCache, cacheKey, existing.id)
                return FolderResolution.Ok(existing.id)
            }
        }

        if (!createIfMissing) return FolderResolution.NotFound

        val createMeta =
            DriveCreateFileMetadata(
                name = cacheKey.folderName,
                mimeType = FOLDER_MIME_TYPE,
                parents = listOf(cacheKey.parentFolderId),
            )
        val createReq =
            Request
                .Builder()
                .url("$baseApiUrl/drive/v3/files?fields=id,name")
                .header("Authorization", "Bearer $accessToken")
                .post(json.encodeToString(createMeta).toRequestBody(JSON_MEDIA_TYPE))
                .build()

        httpClient.newCall(createReq).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(resp.code, body)
                return FolderResolution.Error(DriveUploadOutcome.Failure(errType, "subfolder_create_${resp.code}"))
            }
            val created = json.decodeFromString<DriveFileItem>(body)
            cacheEntry(subfolderCache, cacheKey, created.id)
            return FolderResolution.Ok(created.id)
        }
    }

    private fun findFileInFolder(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        parentFolderId: String,
        fileName: String,
    ): DriveFileItem? {
        val space = driveSpaceFor(scopeMode)
        val query = "name = '$fileName' and '$parentFolderId' in parents and trashed = false"
        val listUrl =
            "$baseApiUrl/drive/v3/files"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("spaces", space)
                .addQueryParameter("q", query)
                .addQueryParameter("fields", "files(id,name)")
                .build()

        val listReq =
            Request
                .Builder()
                .url(listUrl)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()

        return httpClient.newCall(listReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                if (resp.code == HTTP_NOT_FOUND || resp.code == HTTP_UNAUTHORIZED || resp.code == HTTP_FORBIDDEN) {
                    evictFolderCache(accessToken, scopeMode)
                }
                return null
            }
            val body = resp.body?.string().orEmpty()
            json.decodeFromString<DriveFileListResponse>(body).files.firstOrNull()
        }
    }

    private data class BlobListResult(
        val items: List<DriveFileItem>,
        val complete: Boolean,
    )

    private fun listBlobFilesInFolder(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        blobsFolderId: String,
    ): BlobListResult {
        val space = driveSpaceFor(scopeMode)
        val query = "'$blobsFolderId' in parents and trashed = false"
        val allBlobs = ArrayList<DriveFileItem>()
        val visitedTokens = HashSet<String>()
        var pageToken: String? = null

        while (true) {
            val page =
                fetchBlobListPage(accessToken, scopeMode, space, query, pageToken)
                    ?: return BlobListResult(items = allBlobs, complete = false)
            page.files
                .filter { it.name.endsWith(SidecarBlobCipher.BLOB_EXTENSION) }
                .forEach { allBlobs.add(it) }
            val next = page.nextPageToken?.takeIf { it.isNotBlank() } ?: break
            if (!visitedTokens.add(next)) break
            pageToken = next
        }
        return BlobListResult(items = allBlobs, complete = true)
    }

    private fun fetchBlobListPage(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        space: String,
        query: String,
        pageToken: String?,
    ): DriveFileListResponse? {
        val urlBuilder =
            "$baseApiUrl/drive/v3/files"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("spaces", space)
                .addQueryParameter("q", query)
                .addQueryParameter("pageSize", BLOB_LIST_PAGE_SIZE.toString())
                .addQueryParameter("fields", "nextPageToken,files(id,name)")
        if (pageToken != null) {
            urlBuilder.addQueryParameter("pageToken", pageToken)
        }
        val listReq =
            Request
                .Builder()
                .url(urlBuilder.build())
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()
        return httpClient.newCall(listReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                if (resp.code == HTTP_NOT_FOUND || resp.code == HTTP_UNAUTHORIZED || resp.code == HTTP_FORBIDDEN) {
                    evictFolderCache(accessToken, scopeMode)
                }
                return null
            }
            json.decodeFromString<DriveFileListResponse>(resp.body?.string().orEmpty())
        }
    }

    private fun evictFolderCache(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ) {
        val fp = tokenFingerprint(accessToken)
        val folderKey = FolderCacheKey(scopeMode, fp)
        rootFolderCache.remove(folderKey)
        subfolderCache.keys.removeIf { it.scopeMode == scopeMode && it.tokenFingerprint == fp }
        blobFileIdCache.remove(folderKey)
    }

    private fun replaceBlobFileIdCache(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        entries: ConcurrentHashMap<String, String>,
    ) {
        val key = FolderCacheKey(scopeMode, tokenFingerprint(accessToken))
        if (blobFileIdCache.size >= MAX_FOLDER_CACHE_ENTRIES && !blobFileIdCache.containsKey(key)) {
            blobFileIdCache.clear()
        }
        blobFileIdCache[key] = entries
    }

    private fun cacheBlobFileId(
        key: FolderCacheKey,
        normalizedSha: String,
        fileId: String,
    ) {
        if (blobFileIdCache.size >= MAX_FOLDER_CACHE_ENTRIES && !blobFileIdCache.containsKey(key)) {
            blobFileIdCache.clear()
        }
        val bucket = blobFileIdCache.computeIfAbsent(key) { ConcurrentHashMap() }
        if (bucket.size < MAX_BLOB_FILE_ID_CACHE_ENTRIES || bucket.containsKey(normalizedSha)) {
            bucket[normalizedSha] = fileId
        }
    }

    private suspend fun executeCancellable(request: Request): okhttp3.Response {
        currentCoroutineContext().ensureActive()
        val call = httpClient.newCall(request)
        val cancelHandle =
            currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    call.cancel()
                }
            }
        return try {
            call.execute()
        } catch (io: IOException) {
            currentCoroutineContext().ensureActive()
            throw io
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun deleteFilesConcurrently(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileIds: List<String>,
        treatNotFoundAsDeleted: Boolean = false,
        onDeleted: (String) -> Unit = {},
    ): Int {
        if (fileIds.isEmpty()) return 0
        currentCoroutineContext().ensureActive()
        val semaphore = Semaphore(maxConcurrentDeletes)
        val deletedCount = AtomicInteger(0)
        coroutineScope {
            for (fileId in fileIds) {
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        val delReq =
                            Request
                                .Builder()
                                .url("$baseApiUrl/drive/v3/files/$fileId")
                                .header("Authorization", "Bearer $accessToken")
                                .delete()
                                .build()
                        executeCancellable(delReq).use { delResp ->
                            if (delResp.isSuccessful || (treatNotFoundAsDeleted && delResp.code == HTTP_NOT_FOUND)) {
                                deletedCount.incrementAndGet()
                                onDeleted(fileId)
                            } else if (delResp.code == HTTP_UNAUTHORIZED || delResp.code == HTTP_FORBIDDEN) {
                                evictFolderCache(accessToken, scopeMode)
                            }
                        }
                    }
                }
            }
        }
        return deletedCount.get()
    }

    private fun <K> cacheEntry(
        cache: ConcurrentHashMap<K, String>,
        key: K,
        value: String,
    ) {
        if (cache.size >= MAX_FOLDER_CACHE_ENTRIES) {
            cache.clear()
        }
        cache[key] = value
    }

    private fun tokenFingerprint(accessToken: String): String {
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest(accessToken.toByteArray(StandardCharsets.UTF_8))
        return digest.take(TOKEN_FINGERPRINT_BYTES).joinToString("") { "%02x".format(it) }
    }

    private suspend fun rotateRemoteArchives(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        parentFolderId: String,
        keepLastN: Int,
    ): Int {
        if (keepLastN < 1) return 0
        val space = driveSpaceFor(scopeMode)
        val query = "'$parentFolderId' in parents and trashed = false"
        val listUrl =
            "$baseApiUrl/drive/v3/files"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("spaces", space)
                .addQueryParameter("q", query)
                .addQueryParameter("orderBy", "createdTime desc")
                .addQueryParameter("fields", "files(id,name,createdTime)")
                .build()

        val listReq =
            Request
                .Builder()
                .url(listUrl)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()

        val files =
            httpClient.newCall(listReq).execute().use { resp ->
                if (!resp.isSuccessful) return 0
                val body = resp.body?.string().orEmpty()
                json
                    .decodeFromString<DriveFileListResponse>(body)
                    .files
                    .filter { it.name.endsWith(".psmsbak") }
            }

        if (files.size <= keepLastN) return 0
        return deleteFilesConcurrently(
            accessToken = accessToken,
            scopeMode = scopeMode,
            fileIds = files.drop(keepLastN).map { it.id },
        )
    }

    private fun driveSpaceFor(scopeMode: DriveSyncScopeMode): String =
        if (scopeMode == DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN) "appDataFolder" else "drive"

    private fun streamingRequestBody(
        contentLength: Long,
        contentType: MediaType,
        openStream: () -> InputStream,
    ): RequestBody =
        object : RequestBody() {
            override fun contentType(): MediaType = contentType

            override fun contentLength(): Long = contentLength

            override fun writeTo(sink: BufferedSink) {
                openStream().use { input ->
                    val buffer = ByteArray(STREAM_COPY_BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read > 0) sink.write(buffer, 0, read)
                    }
                }
            }
        }

    companion object {
        const val DEFAULT_DRIVE_API_BASE_URL = "https://www.googleapis.com"
        const val DEFAULT_MAX_CONCURRENT_REQUESTS = 4
        private const val ARCHIVE_EXTENSION = ".psmsbak"
        private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
        private const val OCTET_STREAM_MIME = "application/octet-stream"
        private const val STREAM_COPY_BUFFER_BYTES = 64 * 1024
        private const val BLOB_LIST_PAGE_SIZE = 1000
        private const val MAX_FOLDER_CACHE_ENTRIES = 16
        private const val MAX_BLOB_FILE_ID_CACHE_ENTRIES = 10_000
        private const val TOKEN_FINGERPRINT_BYTES = 8
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val OCTET_STREAM_MEDIA_TYPE = OCTET_STREAM_MIME.toMediaType()
    }
}

object DriveSyncClientFactory {
    fun create(logger: PrivacySafeLogger): DriveSyncClient =
        OkHttpGoogleDriveSyncClient(
            logger = logger,
            httpClient = StandardBackupTransportModule.provideDriveBackupHttpClient(),
        )
}
