package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupRetentionMode
import com.mysmsapp.privatesms.core.model.BackupRetentionPolicy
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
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
    val md5Checksum: String? = null,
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
    private val uploadChunkSizeBytes: Int = DEFAULT_RESUMABLE_CHUNK_BYTES,
) : DriveSyncClient {
    init {
        require(maxConcurrentDeletes >= 1) { "maxConcurrentDeletes must be >= 1" }
        require(uploadChunkSizeBytes > 0 && uploadChunkSizeBytes % RESUMABLE_CHUNK_ALIGNMENT_BYTES == 0) {
            "uploadChunkSizeBytes must be a positive multiple of $RESUMABLE_CHUNK_ALIGNMENT_BYTES"
        }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val resumableUploader =
        GoogleDriveResumableUploader(
            baseApiUrl = baseApiUrl,
            chunkSizeBytes = uploadChunkSizeBytes,
            logger = logger,
            executeCancellable = ::executeCancellable,
        )
    private val rootFolderMutexes = Array(MAX_FOLDER_MUTEX_ENTRIES) { Mutex() }
    private val subfolderMutexes = Array(MAX_FOLDER_MUTEX_ENTRIES) { Mutex() }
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
                val uploadedFile: DriveFileItem =
                    when (
                        val uploadResult =
                            resumableUploader.upload(
                                accessToken = accessToken,
                                metadataJson = json.encodeToString(metadata),
                                totalSizeBytes = archiveSizeBytes,
                                openStream = openArchiveStream,
                                onAuthOrNotFound = { evictFolderCache(accessToken, scopeMode) },
                                diagnosticPrefix = "http",
                                logFailureEvent = "drive_upload_failed",
                                parseCompleted = { body -> json.decodeFromString<DriveFileItem>(body) },
                            )
                    ) {
                        is ResumableUploadResult.Success -> uploadResult.value
                        is ResumableUploadResult.Failure -> return@withContext uploadResult.failure
                    }

                val rotated =
                    rotateRemoteArchives(
                        accessToken = accessToken,
                        scopeMode = scopeMode,
                        parentFolderId = parentFolderId,
                        retentionPolicy =
                            BackupRetentionPolicy(
                                mode = BackupRetentionMode.COUNT,
                                keepLastN = keepLastN,
                            ),
                        nowEpochMs = System.currentTimeMillis(),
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
                    md5Checksum = uploadedFile.md5Checksum?.takeIf { it.isNotBlank() },
                    sizeBytes = uploadedFile.size?.toLongOrNull() ?: archiveSizeBytes.takeIf { it >= 0L },
                )
            } catch (_: IOException) {
                logger.warn("drive_network_unavailable")
                DriveUploadOutcome.Failure(
                    errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                    diagnosticCode = "io_exception",
                )
            }
        }

    override suspend fun uploadEncryptedArchiveStream(request: DriveArchiveUploadRequest): DriveUploadOutcome =
        withContext(Dispatchers.IO) {
            validateAllowedScope(request.scopeMode)
            verifyEncryptedMagicPrefix(request.openArchiveStream)
            try {
                uploadEncryptedArchiveWithRetention(request)
            } catch (_: IOException) {
                logger.warn("drive_network_unavailable")
                DriveUploadOutcome.Failure(
                    errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                    diagnosticCode = "io_exception",
                )
            }
        }

    private suspend fun uploadEncryptedArchiveWithRetention(request: DriveArchiveUploadRequest): DriveUploadOutcome {
        val parentFolderId =
            when (val folderRes = resolveBackupRootFolder(request.accessToken, request.scopeMode)) {
                is FolderResolution.Ok -> folderRes.folderId
                is FolderResolution.NotFound ->
                    return DriveUploadOutcome.Failure(
                        errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                        diagnosticCode = "drive_folder_not_found",
                    )
                is FolderResolution.Error -> return folderRes.failure
            }
        val metadata =
            DriveCreateFileMetadata(
                name = request.fileName,
                mimeType = OCTET_STREAM_MIME,
                parents = listOf(parentFolderId),
            )
        val uploadedFile =
            when (
                val uploadResult =
                    resumableUploader.upload(
                        accessToken = request.accessToken,
                        metadataJson = json.encodeToString(metadata),
                        totalSizeBytes = request.archiveSizeBytes,
                        openStream = request.openArchiveStream,
                        onAuthOrNotFound = { evictFolderCache(request.accessToken, request.scopeMode) },
                        diagnosticPrefix = "http",
                        logFailureEvent = "drive_upload_failed",
                        parseCompleted = { body -> json.decodeFromString<DriveFileItem>(body) },
                    )
            ) {
                is ResumableUploadResult.Success -> uploadResult.value
                is ResumableUploadResult.Failure -> return uploadResult.failure
            }
        val rotated =
            rotateRemoteArchives(
                accessToken = request.accessToken,
                scopeMode = request.scopeMode,
                parentFolderId = parentFolderId,
                retentionPolicy = request.retentionPolicy,
                nowEpochMs = request.nowEpochMs,
            )
        logger.info(
            event = "drive_upload_completed",
            attributes =
                mapOf(
                    "sizeBytes" to request.archiveSizeBytes.toString(),
                    "rotatedCount" to rotated.toString(),
                ),
        )
        return DriveUploadOutcome.Success(
            fileId = uploadedFile.id,
            folderId = parentFolderId.takeIf { request.scopeMode == DriveSyncScopeMode.DRIVE_FILE_VISIBLE },
            rotatedOutCount = rotated,
            md5Checksum = uploadedFile.md5Checksum?.takeIf { it.isNotBlank() },
            sizeBytes = uploadedFile.size?.toLongOrNull() ?: request.archiveSizeBytes.takeIf { it >= 0L },
        )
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

                listArchiveFilesInFolder(accessToken, scopeMode, rootFolderId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: IOException) {
                logger.warn("drive_archive_list_network_unavailable")
                DriveArchiveListOutcome.Failure(
                    errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                    diagnosticCode = "archive_list_io_exception",
                )
            }
        }

    private suspend fun listArchiveFilesInFolder(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        parentFolderId: String,
    ): DriveArchiveListOutcome {
        val space = driveSpaceFor(scopeMode)
        val query = "'$parentFolderId' in parents and trashed = false"
        val allArchiveItems = ArrayList<DriveFileItem>()
        val visitedTokens = HashSet<String>()
        var pageToken: String? = null

        while (true) {
            currentCoroutineContext().ensureActive()
            val pageOutcome =
                fetchDriveFileListPage(
                    accessToken = accessToken,
                    scopeMode = scopeMode,
                    space = space,
                    query = query,
                    fields = "nextPageToken,files(id,name,createdTime,size,md5Checksum)",
                    orderBy = "createdTime desc",
                    pageToken = pageToken,
                )
            val page =
                when (pageOutcome) {
                    is DriveFileListPageOutcome.HttpError -> {
                        logger.warn(
                            event = "drive_archive_list_failed",
                            attributes = mapOf("statusCode" to pageOutcome.statusCode.toString()),
                        )
                        return DriveArchiveListOutcome.Failure(
                            errorType = pageOutcome.errorType,
                            diagnosticCode = "archive_list_http_${pageOutcome.statusCode}",
                        )
                    }
                    is DriveFileListPageOutcome.Success -> pageOutcome.response
                }
            page.files
                .filter { it.name.endsWith(ARCHIVE_EXTENSION) }
                .forEach { allArchiveItems.add(it) }

            val next = page.nextPageToken?.takeIf { it.isNotBlank() } ?: break
            if (!visitedTokens.add(next)) {
                logger.warn("drive_archive_list_pagination_cycle")
                return DriveArchiveListOutcome.Failure(
                    errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                    diagnosticCode = "archive_list_pagination_cycle",
                )
            }
            pageToken = next
        }

        return DriveArchiveListOutcome.Success(sortRemoteArchives(allArchiveItems, scopeMode))
    }

    private sealed interface DriveFileListPageOutcome {
        data class Success(
            val response: DriveFileListResponse,
        ) : DriveFileListPageOutcome

        data class HttpError(
            val statusCode: Int,
            val errorType: DriveOAuthErrorType,
        ) : DriveFileListPageOutcome
    }

    @Suppress("LongParameterList")
    private suspend fun fetchDriveFileListPage(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        space: String,
        query: String,
        fields: String,
        orderBy: String?,
        pageToken: String?,
    ): DriveFileListPageOutcome {
        val urlBuilder =
            "$baseApiUrl/drive/v3/files"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("spaces", space)
                .addQueryParameter("q", query)
        if (orderBy != null) {
            urlBuilder.addQueryParameter("orderBy", orderBy)
        }
        urlBuilder
            .addQueryParameter("pageSize", BLOB_LIST_PAGE_SIZE.toString())
            .addQueryParameter("fields", fields)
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

        return executeCancellable(listReq).use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                if (resp.code == HTTP_NOT_FOUND || resp.code == HTTP_UNAUTHORIZED || resp.code == HTTP_FORBIDDEN) {
                    evictFolderCache(accessToken, scopeMode)
                }
                val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(resp.code, body)
                DriveFileListPageOutcome.HttpError(
                    statusCode = resp.code,
                    errorType = errType,
                )
            } else {
                DriveFileListPageOutcome.Success(json.decodeFromString<DriveFileListResponse>(body))
            }
        }
    }

    private fun sortRemoteArchives(
        items: List<DriveFileItem>,
        scopeMode: DriveSyncScopeMode,
    ): List<DriveRemoteArchive> =
        items
            .map { item ->
                DriveRemoteArchive(
                    fileId = item.id,
                    name = item.name,
                    sizeBytes = item.size?.toLongOrNull(),
                    createdTimeEpochMs = parseDriveTimestampEpochMs(item.createdTime),
                    scopeMode = scopeMode,
                    md5Checksum = item.md5Checksum?.takeIf { it.isNotBlank() },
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
            val blobsFolderId =
                when (val resolution = resolveBlobsFolder(accessToken, scopeMode, createIfMissing = false)) {
                    is BlobsFolderResolution.Ok -> resolution.folderId
                    BlobsFolderResolution.RootNotFound,
                    BlobsFolderResolution.BlobsNotFound,
                    -> return@withContext emptySet()
                    is BlobsFolderResolution.RootError ->
                        throw IOException(
                            "Failed to resolve Google Drive backup root folder (${resolution.failure.diagnosticCode})",
                        )
                    is BlobsFolderResolution.BlobsError ->
                        throw IOException(
                            "Failed to resolve Google Drive blobs subfolder (${resolution.failure.diagnosticCode})",
                        )
                }
            val listed = listBlobFilesInFolder(accessToken, scopeMode, blobsFolderId)
            if (!listed.complete) {
                throw IOException("Incomplete remote blob listing from Google Drive")
            }
            val blobMap = ConcurrentHashMap<String, String>()
            val shas = HashSet<String>(listed.items.size)
            for (item in listed.items) {
                val sha = parseBlobShaFromName(item.name) ?: continue
                shas.add(sha)
                if (blobMap.size < MAX_BLOB_FILE_ID_CACHE_ENTRIES) {
                    blobMap[sha] = item.id
                }
            }
            replaceBlobFileIdCache(accessToken, scopeMode, blobMap)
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
            val blobsFolderId =
                when (val resolution = resolveBlobsFolder(accessToken, scopeMode, createIfMissing = false)) {
                    is BlobsFolderResolution.Ok -> resolution.folderId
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
                val blobsFolderId =
                    when (val resolution = resolveBlobsFolder(accessToken, scopeMode, createIfMissing = true)) {
                        is BlobsFolderResolution.Ok -> resolution.folderId
                        BlobsFolderResolution.RootNotFound ->
                            return@withContext DriveUploadOutcome.Failure(
                                DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                                "root_folder_not_found",
                            )
                        BlobsFolderResolution.BlobsNotFound ->
                            return@withContext DriveUploadOutcome.Failure(
                                DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                                "blobs_folder_not_found",
                            )
                        is BlobsFolderResolution.RootError -> return@withContext resolution.failure
                        is BlobsFolderResolution.BlobsError -> return@withContext resolution.failure
                    }

                val metadata =
                    DriveCreateFileMetadata(
                        name = fileName,
                        mimeType = OCTET_STREAM_MIME,
                        parents = listOf(blobsFolderId),
                    )
                val uploaded: DriveFileItem =
                    when (
                        val uploadResult =
                            resumableUploader.upload(
                                accessToken = accessToken,
                                metadataJson = json.encodeToString(metadata),
                                totalSizeBytes = encryptedSizeBytes,
                                openStream = openBlobStream,
                                onAuthOrNotFound = { evictFolderCache(accessToken, scopeMode) },
                                diagnosticPrefix = "blob_http",
                                logFailureEvent = "drive_blob_upload_failed",
                                parseCompleted = { body -> json.decodeFromString<DriveFileItem>(body) },
                            )
                    ) {
                        is ResumableUploadResult.Success -> uploadResult.value
                        is ResumableUploadResult.Failure -> return@withContext uploadResult.failure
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
            val normalizedBlobId = SidecarBlobCipher.validateBlobStorageId(sha256Hex)
            val fileName = SidecarBlobCipher.blobFileName(normalizedBlobId)
            val cacheKey = FolderCacheKey(scopeMode, tokenFingerprint(accessToken))

            openCachedBlobInputStream(accessToken, scopeMode, cacheKey, normalizedBlobId, fileName)
                ?: openFallbackBlobInputStream(accessToken, scopeMode, cacheKey, normalizedBlobId, fileName)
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

    private suspend fun openFallbackBlobInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        cacheKey: FolderCacheKey,
        normalizedSha: String,
        fileName: String,
    ): InputStream {
        val blobsFolderId =
            when (val resolution = resolveBlobsFolder(accessToken, scopeMode, createIfMissing = false)) {
                is BlobsFolderResolution.Ok -> resolution.folderId
                BlobsFolderResolution.RootNotFound,
                is BlobsFolderResolution.RootError,
                -> throw IOException("Remote backup root folder not found")
                BlobsFolderResolution.BlobsNotFound,
                is BlobsFolderResolution.BlobsError,
                -> throw IOException("Remote blobs/ folder not found")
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
            val blobsFolderId =
                when (val resolution = resolveBlobsFolder(accessToken, scopeMode, createIfMissing = false)) {
                    is BlobsFolderResolution.Ok -> resolution.folderId
                    else -> return@withContext 0
                }

            val listed = listBlobFilesInFolder(accessToken, scopeMode, blobsFolderId)
            if (!listed.complete) {
                logger.warn("drive_blob_prune_aborted_incomplete_list")
                return@withContext 0
            }
            val remoteBlobs = listed.items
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
        val deletedBlobs =
            when (val blobDeleteResult = deleteAllRemoteBlobsInRoot(accessToken, scopeMode, rootFolderId)) {
                is BlobBatchDeleteResult.Success -> blobDeleteResult.deletedCount
                is BlobBatchDeleteResult.Failure ->
                    return DriveDeleteAllOutcome.Failure(
                        errorType = blobDeleteResult.errorType,
                        diagnosticCode = blobDeleteResult.diagnosticCode,
                    )
            }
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

    private sealed interface BlobBatchDeleteResult {
        data class Success(
            val deletedCount: Int,
        ) : BlobBatchDeleteResult

        data class Failure(
            val errorType: DriveOAuthErrorType,
            val diagnosticCode: String,
        ) : BlobBatchDeleteResult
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
    ): BlobBatchDeleteResult {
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
                is FolderResolution.NotFound -> return BlobBatchDeleteResult.Success(0)
                is FolderResolution.Error ->
                    return BlobBatchDeleteResult.Failure(
                        errorType = blobs.failure.errorType,
                        diagnosticCode = blobs.failure.diagnosticCode,
                    )
            }
        val listed = listBlobFilesInFolder(accessToken, scopeMode, blobsFolderId)
        if (!listed.complete) {
            logger.warn("drive_delete_all_blobs_aborted_incomplete_list")
            return BlobBatchDeleteResult.Failure(
                errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                diagnosticCode = "delete_all_incomplete_blob_list",
            )
        }
        return try {
            deleteBlobsFailFastConcurrently(
                accessToken = accessToken,
                scopeMode = scopeMode,
                fileIds = listed.items.map { it.id },
            )
        } finally {
            blobFileIdCache.remove(FolderCacheKey(scopeMode, tokenFingerprint(accessToken)))
        }
    }

    private suspend fun deleteBlobsFailFastConcurrently(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileIds: List<String>,
    ): BlobBatchDeleteResult {
        if (fileIds.isEmpty()) return BlobBatchDeleteResult.Success(0)
        currentCoroutineContext().ensureActive()
        val semaphore = Semaphore(maxConcurrentDeletes)
        val deletedCount = AtomicInteger(0)
        val firstFailure = AtomicReference<BlobBatchDeleteResult.Failure?>(null)
        val childJobs = CopyOnWriteArrayList<Job>()

        coroutineScope {
            for (fileId in fileIds) {
                if (firstFailure.get() != null) break
                val job =
                    launch(Dispatchers.IO) {
                        semaphore.withPermit {
                            currentCoroutineContext().ensureActive()
                            if (firstFailure.get() != null) return@withPermit
                            val failure = deleteSingleBlobForWipe(accessToken, scopeMode, fileId)
                            if (failure == null) {
                                deletedCount.incrementAndGet()
                            } else if (firstFailure.compareAndSet(null, failure)) {
                                childJobs.forEach { it.cancel() }
                            }
                        }
                    }
                childJobs.add(job)
                if (firstFailure.get() != null) {
                    job.cancel()
                }
            }
        }
        currentCoroutineContext().ensureActive()
        val failure = firstFailure.get()
        return if (failure != null) {
            failure
        } else {
            BlobBatchDeleteResult.Success(deletedCount.get())
        }
    }

    private suspend fun deleteSingleBlobForWipe(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ): BlobBatchDeleteResult.Failure? {
        currentCoroutineContext().ensureActive()
        return try {
            val delReq =
                Request
                    .Builder()
                    .url("$baseApiUrl/drive/v3/files/$fileId")
                    .header("Authorization", "Bearer $accessToken")
                    .delete()
                    .build()
            executeCancellable(delReq).use { resp ->
                if (resp.isSuccessful || resp.code == HTTP_NOT_FOUND) {
                    return null
                }
                val body = resp.body?.string().orEmpty()
                if (resp.code == HTTP_UNAUTHORIZED || resp.code == HTTP_FORBIDDEN) {
                    evictFolderCache(accessToken, scopeMode)
                }
                val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(resp.code, body)
                logger.warn(
                    event = "drive_blob_delete_failed",
                    attributes = mapOf("statusCode" to resp.code.toString()),
                )
                BlobBatchDeleteResult.Failure(
                    errorType = errType,
                    diagnosticCode = "blob_delete_http_${resp.code}",
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            logger.warn("drive_blob_delete_network_unavailable")
            BlobBatchDeleteResult.Failure(
                errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                diagnosticCode = "blob_delete_io_exception",
            )
        }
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

    private sealed interface BlobsFolderResolution {
        data class Ok(
            val folderId: String,
        ) : BlobsFolderResolution

        data object RootNotFound : BlobsFolderResolution

        data object BlobsNotFound : BlobsFolderResolution

        data class RootError(
            val failure: DriveUploadOutcome.Failure,
        ) : BlobsFolderResolution

        data class BlobsError(
            val failure: DriveUploadOutcome.Failure,
        ) : BlobsFolderResolution
    }

    private suspend fun resolveBlobsFolder(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        createIfMissing: Boolean,
    ): BlobsFolderResolution {
        val rootFolderId =
            when (val root = resolveBackupRootFolder(accessToken, scopeMode, createIfMissing = createIfMissing)) {
                is FolderResolution.Ok -> root.folderId
                is FolderResolution.NotFound -> return BlobsFolderResolution.RootNotFound
                is FolderResolution.Error -> return BlobsFolderResolution.RootError(root.failure)
            }
        return when (
            val blobs =
                resolveSubfolder(
                    accessToken = accessToken,
                    scopeMode = scopeMode,
                    parentFolderId = rootFolderId,
                    folderName = DriveSyncClient.BLOBS_SUBFOLDER_NAME,
                    createIfMissing = createIfMissing,
                )
        ) {
            is FolderResolution.Ok -> BlobsFolderResolution.Ok(blobs.folderId)
            is FolderResolution.NotFound -> BlobsFolderResolution.BlobsNotFound
            is FolderResolution.Error -> BlobsFolderResolution.BlobsError(blobs.failure)
        }
    }

    private suspend fun resolveBackupRootFolder(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        createIfMissing: Boolean = true,
    ): FolderResolution =
        when (scopeMode) {
            DriveSyncScopeMode.DRIVE_FILE_VISIBLE -> {
                val key = FolderCacheKey(scopeMode, tokenFingerprint(accessToken))
                rootFolderCache[key]?.let { return FolderResolution.Ok(it) }
                val mutex = mutexForKey(rootFolderMutexes, key)
                mutex.withLock {
                    currentCoroutineContext().ensureActive()
                    rootFolderCache[key]?.let { return@withLock FolderResolution.Ok(it) }
                    queryOrCreateFolder(
                        accessToken = accessToken,
                        space = "drive",
                        folderName = DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME,
                        parentFolderId = null,
                        diagnosticPrefix = "folder",
                        createIfMissing = createIfMissing,
                    ).also { res ->
                        if (res is FolderResolution.Ok) {
                            cacheEntry(rootFolderCache, key, res.folderId)
                        }
                    }
                }
            }
            DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN ->
                FolderResolution.Ok("appDataFolder")
        }

    private suspend fun resolveSubfolder(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        parentFolderId: String,
        folderName: String,
        createIfMissing: Boolean,
    ): FolderResolution {
        val cacheKey = SubfolderCacheKey(scopeMode, tokenFingerprint(accessToken), parentFolderId, folderName)
        subfolderCache[cacheKey]?.let { return FolderResolution.Ok(it) }

        val mutex = mutexForKey(subfolderMutexes, cacheKey)
        return mutex.withLock {
            currentCoroutineContext().ensureActive()
            subfolderCache[cacheKey]?.let { return@withLock FolderResolution.Ok(it) }
            queryOrCreateFolder(
                accessToken = accessToken,
                space = driveSpaceFor(scopeMode),
                folderName = folderName,
                parentFolderId = parentFolderId,
                diagnosticPrefix = "subfolder",
                createIfMissing = createIfMissing,
            ).also { res ->
                if (res is FolderResolution.Ok) {
                    cacheEntry(subfolderCache, cacheKey, res.folderId)
                }
            }
        }
    }

    @Suppress("LongParameterList")
    private suspend fun queryOrCreateFolder(
        accessToken: String,
        space: String,
        folderName: String,
        parentFolderId: String?,
        diagnosticPrefix: String,
        createIfMissing: Boolean,
    ): FolderResolution {
        val parentClause = parentFolderId?.let { "'$it' in parents and " }.orEmpty()
        val query = "name = '$folderName' and ${parentClause}mimeType = '$FOLDER_MIME_TYPE' and trashed = false"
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

        executeCancellable(listReq).use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(resp.code, body)
                return FolderResolution.Error(
                    DriveUploadOutcome.Failure(errType, "${diagnosticPrefix}_query_${resp.code}"),
                )
            }
            val parsed = json.decodeFromString<DriveFileListResponse>(body)
            parsed.files.firstOrNull()?.let { existing ->
                return FolderResolution.Ok(existing.id)
            }
        }

        if (!createIfMissing) return FolderResolution.NotFound

        val createMeta =
            DriveCreateFileMetadata(
                name = folderName,
                mimeType = FOLDER_MIME_TYPE,
                parents = parentFolderId?.let(::listOf),
            )
        val createReq =
            Request
                .Builder()
                .url("$baseApiUrl/drive/v3/files?fields=id,name")
                .header("Authorization", "Bearer $accessToken")
                .post(json.encodeToString(createMeta).toRequestBody(JSON_MEDIA_TYPE))
                .build()

        executeCancellable(createReq).use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(resp.code, body)
                return FolderResolution.Error(
                    DriveUploadOutcome.Failure(errType, "${diagnosticPrefix}_create_${resp.code}"),
                )
            }
            val created = json.decodeFromString<DriveFileItem>(body)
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

    private suspend fun listBlobFilesInFolder(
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
            currentCoroutineContext().ensureActive()
            val page =
                when (
                    val pageOutcome =
                        fetchDriveFileListPage(
                            accessToken = accessToken,
                            scopeMode = scopeMode,
                            space = space,
                            query = query,
                            fields = "nextPageToken,files(id,name)",
                            orderBy = null,
                            pageToken = pageToken,
                        )
                ) {
                    is DriveFileListPageOutcome.HttpError ->
                        return BlobListResult(items = allBlobs, complete = false)
                    is DriveFileListPageOutcome.Success -> pageOutcome.response
                }
            page.files
                .filter { it.name.endsWith(SidecarBlobCipher.BLOB_EXTENSION) }
                .forEach { allBlobs.add(it) }
            val next = page.nextPageToken?.takeIf { it.isNotBlank() } ?: break
            if (!visitedTokens.add(next)) {
                logger.warn("drive_blob_list_pagination_cycle")
                return BlobListResult(items = allBlobs, complete = false)
            }
            pageToken = next
        }
        return BlobListResult(items = allBlobs, complete = true)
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

    private fun <K : Any> mutexForKey(
        mutexes: Array<Mutex>,
        key: K,
    ): Mutex = mutexes[(key.hashCode() and Int.MAX_VALUE) % mutexes.size]

    private fun tokenFingerprint(accessToken: String): String {
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest(accessToken.toByteArray(Charsets.UTF_8))
        return digest.toHexString(startIndex = 0, endIndex = TOKEN_FINGERPRINT_BYTES)
    }

    internal suspend fun rotateRemoteArchives(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        parentFolderId: String,
        retentionPolicy: BackupRetentionPolicy,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Int {
        if (retentionPolicy.mode == BackupRetentionMode.COUNT && retentionPolicy.keepLastN < 1) return 0
        val archives =
            try {
                when (val outcome = listArchiveFilesInFolder(accessToken, scopeMode, parentFolderId)) {
                    is DriveArchiveListOutcome.Success -> outcome.archives
                    is DriveArchiveListOutcome.Failure -> return 0
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: IOException) {
                return 0
            }

        val toDelete = selectRemoteArchivesForDeletion(archives, retentionPolicy, nowEpochMs)
        if (toDelete.isEmpty()) return 0
        return deleteFilesConcurrently(
            accessToken = accessToken,
            scopeMode = scopeMode,
            fileIds = toDelete.map { it.fileId },
        )
    }

    internal fun selectRemoteArchivesForDeletion(
        archives: List<DriveRemoteArchive>,
        retentionPolicy: BackupRetentionPolicy,
        nowEpochMs: Long,
    ): List<DriveRemoteArchive> {
        if (archives.size <= BackupRetentionPolicy.MIN_RETAINED_ARCHIVES) return emptyList()
        return when (retentionPolicy.mode) {
            BackupRetentionMode.COUNT -> {
                val keepCount = retentionPolicy.keepLastN.coerceAtLeast(BackupRetentionPolicy.MIN_RETAINED_ARCHIVES)
                if (archives.size <= keepCount) emptyList() else archives.drop(keepCount)
            }
            BackupRetentionMode.DAYS -> {
                val maxAgeDays = retentionPolicy.maxAgeDays.coerceAtLeast(1)
                val cutoffEpochMs = nowEpochMs - (maxAgeDays.toLong() * BackupRetentionPolicy.MILLIS_PER_DAY)
                val newestFirst = archives.sortedByDescending { it.createdTimeEpochMs ?: Long.MIN_VALUE }
                newestFirst.drop(BackupRetentionPolicy.MIN_RETAINED_ARCHIVES).filter { archive ->
                    val created = archive.createdTimeEpochMs
                    created != null && created < cutoffEpochMs
                }
            }
        }
    }

    private fun driveSpaceFor(scopeMode: DriveSyncScopeMode): String =
        if (scopeMode == DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN) "appDataFolder" else "drive"

    companion object {
        const val DEFAULT_DRIVE_API_BASE_URL = "https://www.googleapis.com"
        const val DEFAULT_MAX_CONCURRENT_REQUESTS = 4
        private const val ARCHIVE_EXTENSION = ".psmsbak"
        private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
        private const val OCTET_STREAM_MIME = "application/octet-stream"
        private const val BLOB_LIST_PAGE_SIZE = 1000
        private const val MAX_FOLDER_CACHE_ENTRIES = 16
        private const val MAX_FOLDER_MUTEX_ENTRIES = 64
        private const val MAX_BLOB_FILE_ID_CACHE_ENTRIES = 10_000
        private const val TOKEN_FINGERPRINT_BYTES = 8
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

object DriveSyncClientFactory {
    fun create(logger: PrivacySafeLogger): DriveSyncClient =
        OkHttpGoogleDriveSyncClient(
            logger = logger,
            httpClient = StandardBackupTransportModule.provideDriveBackupHttpClient(),
        )
}
