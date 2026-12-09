package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.security.BackupEnvelopeHeader
import com.mysmsapp.privatesms.core.security.PrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import kotlinx.coroutines.Dispatchers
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
import java.io.IOException

@Serializable
private data class DriveFileListResponse(
    val files: List<DriveFileItem> = emptyList(),
)

@Serializable
private data class DriveFileItem(
    val id: String,
    val name: String,
    val createdTime: String? = null,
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
    private val httpClient: OkHttpClient = OkHttpClient(),
) : DriveSyncClient {

    private val json = Json { ignoreUnknownKeys = true }

    override val isSupportedInFlavor: Boolean = true

    override suspend fun uploadEncryptedArchive(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveStore: BackupArtifactStore,
        archiveSizeBytes: Long,
        keepLastN: Int,
    ): DriveUploadOutcome = withContext(Dispatchers.IO) {
        validateAllowedScope(scopeMode)
        // Guardrail: validate the PSMSBK01 binary envelope header via streaming readFrom before any network upload.
        archiveStore.openInputStream().use { input ->
            BackupEnvelopeHeader.readFrom(input)
        }

        try {
            val parentFolderId = when (scopeMode) {
                DriveSyncScopeMode.DRIVE_FILE_VISIBLE -> {
                    when (val folderRes = getOrCreateVisibleBackupFolder(accessToken)) {
                        is FolderResolution.Ok -> folderRes.folderId
                        is FolderResolution.Error -> return@withContext folderRes.failure
                    }
                }
                DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN -> "appDataFolder"
            }

            val metadata = DriveCreateFileMetadata(
                name = fileName,
                mimeType = "application/octet-stream",
                parents = listOf(parentFolderId),
            )
            val metadataBody = json.encodeToString(metadata)
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            val archiveBody = StreamingArchiveRequestBody(
                archiveStore = archiveStore,
                contentLengthBytes = archiveSizeBytes,
            )

            val multipart = MultipartBody.Builder()
                .setType("multipart/related".toMediaType())
                .addPart(metadataBody)
                .addPart(archiveBody)
                .build()

            val uploadUrl = "$baseApiUrl/upload/drive/v3/files?uploadType=multipart&fields=id,name"
            val uploadRequest = Request.Builder()
                .url(uploadUrl)
                .header("Authorization", "Bearer $accessToken")
                .post(multipart)
                .build()

            val uploadedFile: DriveFileItem = httpClient.newCall(uploadRequest).execute().use { resp ->
                val respBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(resp.code, respBody)
                    logger.warn(
                        event = "drive_upload_failed",
                        attributes = mapOf("statusCode" to resp.code.toString()),
                    )
                    return@withContext DriveUploadOutcome.Failure(errType, "http_${resp.code}")
                }
                json.decodeFromString<DriveFileItem>(respBody)
            }

            val rotated = rotateRemoteArchives(
                accessToken = accessToken,
                scopeMode = scopeMode,
                parentFolderId = parentFolderId,
                keepLastN = keepLastN,
            )

            logger.info(
                event = "drive_upload_completed",
                attributes = mapOf(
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

    private class StreamingArchiveRequestBody(
        private val archiveStore: BackupArtifactStore,
        private val contentLengthBytes: Long,
    ) : RequestBody() {
        override fun contentType(): MediaType = "application/octet-stream".toMediaType()

        override fun contentLength(): Long = if (contentLengthBytes >= 0L) contentLengthBytes else -1L

        override fun writeTo(sink: BufferedSink) {
            archiveStore.openInputStream().use { input ->
                val buffer = ByteArray(UPLOAD_CHUNK_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        sink.write(buffer, 0, read)
                    }
                }
            }
        }

        companion object {
            private const val UPLOAD_CHUNK_BYTES = 65_536
        }
    }

    private sealed interface FolderResolution {
        data class Ok(val folderId: String) : FolderResolution
        data class Error(val failure: DriveUploadOutcome.Failure) : FolderResolution
    }

    private fun getOrCreateVisibleBackupFolder(accessToken: String): FolderResolution {
        val query = "name = '${DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME}' and " +
            "mimeType = 'application/vnd.google-apps.folder' and trashed = false"
        val listUrl = "$baseApiUrl/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("spaces", "drive")
            .addQueryParameter("q", query)
            .addQueryParameter("fields", "files(id,name)")
            .build()

        val listReq = Request.Builder()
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

        val createMeta = DriveCreateFileMetadata(
            name = DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME,
            mimeType = "application/vnd.google-apps.folder",
        )
        val createReq = Request.Builder()
            .url("$baseApiUrl/drive/v3/files?fields=id,name")
            .header("Authorization", "Bearer $accessToken")
            .post(json.encodeToString(createMeta).toRequestBody("application/json; charset=utf-8".toMediaType()))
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

    private fun rotateRemoteArchives(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        parentFolderId: String,
        keepLastN: Int,
    ): Int {
        if (keepLastN < 1) return 0
        val space = if (scopeMode == DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN) "appDataFolder" else "drive"
        val query = "'$parentFolderId' in parents and trashed = false"
        val listUrl = "$baseApiUrl/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("spaces", space)
            .addQueryParameter("q", query)
            .addQueryParameter("orderBy", "createdTime desc")
            .addQueryParameter("fields", "files(id,name,createdTime)")
            .build()

        val listReq = Request.Builder()
            .url(listUrl)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        val files = httpClient.newCall(listReq).execute().use { resp ->
            if (!resp.isSuccessful) return 0
            val body = resp.body?.string().orEmpty()
            json.decodeFromString<DriveFileListResponse>(body).files
                .filter { it.name.endsWith(".psmsbak") }
        }

        if (files.size <= keepLastN) return 0
        var deleted = 0
        for (stale in files.drop(keepLastN)) {
            val delReq = Request.Builder()
                .url("$baseApiUrl/drive/v3/files/${stale.id}")
                .header("Authorization", "Bearer $accessToken")
                .delete()
                .build()
            httpClient.newCall(delReq).execute().use { delResp ->
                if (delResp.isSuccessful) deleted++
            }
        }
        return deleted
    }

    companion object {
        const val DEFAULT_DRIVE_API_BASE_URL = "https://www.googleapis.com"
    }
}

object DriveSyncClientFactory {
    fun create(logger: PrivacySafeLogger): DriveSyncClient = OkHttpGoogleDriveSyncClient(logger)
}
