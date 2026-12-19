package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafWriteAndVerifyResult
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.formatBackupExecutionOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupExecutionReport
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest

class StandardDriveResumableUploadTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun resumableUpload_largeArchiveAbove5MiB_streamsAlignedChunksAndAssemblesIdentically() =
        runTest {
            val totalSize = 6 * 1024 * 1024 + 1234
            val chunkSize = 2 * 1024 * 1024
            val contentRanges = mutableListOf<String>()
            var totalReceivedBytes = 0L
            val receivedHash = MessageDigest.getInstance("SHA-256")
            val sessionPath = "/upload/session/large-archive-1"

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/upload/drive/v3/files") && path.contains("uploadType=resumable") -> {
                                assertEquals(totalSize.toString(), request.getHeader("X-Upload-Content-Length"))
                                MockResponse()
                                    .setResponseCode(200)
                                    .addHeader("Location", server.url(sessionPath).toString())
                            }
                            path == sessionPath && request.method == "PUT" -> {
                                contentRanges += request.getHeader("Content-Range").orEmpty()
                                val chunkBytes = request.body.readByteArray()
                                receivedHash.update(chunkBytes)
                                totalReceivedBytes += chunkBytes.size
                                if (totalReceivedBytes < totalSize) {
                                    MockResponse()
                                        .setResponseCode(308)
                                        .addHeader("Range", "bytes=0-${totalReceivedBytes - 1}")
                                } else {
                                    MockResponse()
                                        .setResponseCode(200)
                                        .setBody("""{"id": "large_arc_1", "name": "large.psmsbak"}""")
                                }
                            }
                            path.contains("root_large_1") ->
                                MockResponse().setResponseCode(200).setBody("""{"files": []}""")
                            else ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files": [{"id": "root_large_1", "name": "PrivateSMS Backups"}]}""")
                        }
                    }
                }

            val expectedDigest = computePatternDigest(totalSize)
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                    uploadChunkSizeBytes = chunkSize,
                )

            val outcome =
                client.uploadEncryptedArchiveStream(
                    accessToken = "ya29.large-token",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileName = "large.psmsbak",
                    archiveSizeBytes = totalSize.toLong(),
                    openArchiveStream = { openGeneratedArchiveStream(totalSize) },
                    keepLastN = 5,
                ) as DriveUploadOutcome.Success

            assertEquals("large_arc_1", outcome.fileId)
            assertEquals(totalSize.toLong(), totalReceivedBytes)
            assertArrayEquals(expectedDigest, receivedHash.digest())
            assertEquals(4, contentRanges.size)
            assertEquals("bytes 0-${chunkSize - 1}/$totalSize", contentRanges[0])
            assertEquals("bytes $chunkSize-${2 * chunkSize - 1}/$totalSize", contentRanges[1])
            assertEquals("bytes ${2 * chunkSize}-${3 * chunkSize - 1}/$totalSize", contentRanges[2])
            assertEquals("bytes ${3 * chunkSize}-${totalSize - 1}/$totalSize", contentRanges[3])
        }

    @Test
    fun resumableUpload_unknownLengthStream_uploadsWithWildcardAndFinalTotal() =
        runTest {
            val chunkSize = 256 * 1024
            val payload = ByteArray(chunkSize + 500) { idx -> (idx % 251).toByte() }
            val assembled = ByteArrayOutputStream()
            val ranges = mutableListOf<String>()
            val sessionPath = "/upload/session/unknown-len"

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/upload/drive/v3/files") && path.contains("uploadType=resumable") -> {
                                assertEquals(null, request.getHeader("X-Upload-Content-Length"))
                                MockResponse()
                                    .setResponseCode(200)
                                    .addHeader("Location", server.url(sessionPath).toString())
                            }
                            path == sessionPath && request.method == "PUT" -> {
                                val range = request.getHeader("Content-Range").orEmpty()
                                ranges += range
                                assembled.write(request.body.readByteArray())
                                if (range.endsWith("/*")) {
                                    MockResponse()
                                        .setResponseCode(308)
                                        .addHeader("Range", "bytes=0-${assembled.size() - 1}")
                                } else {
                                    MockResponse()
                                        .setResponseCode(200)
                                        .setBody("""{"id": "unknown_len_blob", "name": "blob.psmsblob"}""")
                                }
                            }
                            path.contains("root_unk") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files": [{"id": "blobs_unk", "name": "blobs"}]}""")
                            else ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files": [{"id": "root_unk", "name": "PrivateSMS Backups"}]}""")
                        }
                    }
                }

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                    uploadChunkSizeBytes = chunkSize,
                )

            val outcome =
                client.uploadEncryptedBlobStream(
                    accessToken = "ya29.unk-token",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    sha256Hex = "a".repeat(64),
                    encryptedSizeBytes = -1L,
                    openBlobStream = { ByteArrayInputStream(payload) },
                ) as DriveUploadOutcome.Success

            assertEquals("unknown_len_blob", outcome.fileId)
            assertArrayEquals(payload, assembled.toByteArray())
            assertEquals(listOf("bytes 0-${chunkSize - 1}/*", "bytes $chunkSize-${payload.size - 1}/${payload.size}"), ranges)
        }

    @Test
    fun resumableUpload_http400_413_and403Quota_areNotClassifiedAsNetworkOrAuthErrors() =
        runTest {
            val payload = "small-blob".toByteArray()
            val cases =
                listOf(
                    400 to """{"error": {"code": 400, "message": "Invalid multipart request"}}""",
                    413 to """{"error": {"code": 413, "message": "Request Entity Too Large"}}""",
                    403 to """{"error": {"code": 403, "errors": [{"reason": "storageQuotaExceeded", "message": "Quota exceeded"}]}}""",
                )
            for ((idx, pair) in cases.withIndex()) {
                val (code, body) = pair
                val client =
                    OkHttpGoogleDriveSyncClient(
                        logger = PrivacySafeLogger(),
                        baseApiUrl = server.url("").toString().trimEnd('/'),
                        httpClient = OkHttpClient(),
                    )
                server.enqueue(
                    MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_err_$idx", "name": "PrivateSMS Backups"}]}"""),
                )
                server.enqueue(
                    MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "blobs_err_$idx", "name": "blobs"}]}"""),
                )
                server.enqueue(MockResponse().setResponseCode(code).setBody(body))

                val failure =
                    client.uploadEncryptedBlobStream(
                        accessToken = "ya29.err-$idx",
                        scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                        sha256Hex = "%064x".format(idx + 100),
                        encryptedSizeBytes = payload.size.toLong(),
                        openBlobStream = { ByteArrayInputStream(payload) },
                    ) as DriveUploadOutcome.Failure

                assertEquals("HTTP $code must not be misclassified as auth or network error", DriveOAuthErrorType.NONE, failure.errorType)
                assertTrue("Expected non-null diagnosticCode for HTTP $code", !failure.diagnosticCode.isNullOrBlank())
            }
        }

    @Test
    fun oauthClassification_http400ScopeError_isInsufficientScope_andNonAuthRejectionRetriesLocalBackup() {
        val scopeErr =
            DriveOAuthTokenTracker.classifyOAuthErrorPayload(
                httpStatus = 400,
                responseBody = """{"error": "insufficient_scope", "error_description": "Missing scope"}""",
            )
        assertEquals(DriveOAuthErrorType.INSUFFICIENT_SCOPE, scopeErr)

        val status =
            formatBackupExecutionOutcome(
                BackupExecutionReport(
                    safResult =
                        SafWriteAndVerifyResult(
                            writtenEntry =
                                SafArchiveEntry(
                                    name = "backup.psmsbak",
                                    uriString = "content://test/backup.psmsbak",
                                    sizeBytes = 1024L,
                                    lastModifiedEpochMs = 1_765_000_000_000L,
                                ),
                            verifiedPayloadSha256 = "a".repeat(64),
                            rotatedOutCount = 0,
                            retainedArchiveCount = 1,
                        ),
                    driveMirrored = false,
                    driveError = DriveOAuthErrorType.NONE,
                    driveErrorDiagnosticCode = "drive_upload_413",
                    messageCount = 5,
                ),
            )
        assertEquals(BackupRetryOperation.LocalBackup, status.failedOperation)
    }

    @Test
    fun resumableUpload_unexpectedEofAndStalled308_failWithExplicitDiagnostics() =
        runTest {
            val sessionPath = "/upload/session/edge-cases"
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/upload/drive/v3/files") && path.contains("uploadType=resumable") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .addHeader("Location", server.url(sessionPath).toString())
                            path == sessionPath && request.method == "PUT" ->
                                MockResponse().setResponseCode(308)
                            path.contains("root_edge") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files": [{"id": "blobs_edge", "name": "blobs"}]}""")
                            else ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files": [{"id": "root_edge", "name": "PrivateSMS Backups"}]}""")
                        }
                    }
                }

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                    uploadChunkSizeBytes = 256 * 1024,
                )

            val eofFailure =
                client.uploadEncryptedBlobStream(
                    accessToken = "ya29.eof-token",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    sha256Hex = "c".repeat(64),
                    encryptedSizeBytes = 1024L,
                    openBlobStream = { ByteArrayInputStream(ByteArray(0)) },
                ) as DriveUploadOutcome.Failure
            assertEquals("blob_http_unexpected_eof", eofFailure.diagnosticCode)

            val stalledSessionPath = "/upload/session/stalled-308"
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/upload/drive/v3/files") && path.contains("uploadType=resumable") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .addHeader("Location", server.url(stalledSessionPath).toString())
                            path == stalledSessionPath && request.method == "PUT" ->
                                MockResponse()
                                    .setResponseCode(308)
                                    .addHeader("Range", "bytes=0-10")
                            else ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files": [{"id": "blobs_edge", "name": "blobs"}]}""")
                        }
                    }
                }

            val payload = ByteArray(512 * 1024) { 1 }
            val stalledFailure =
                client.uploadEncryptedBlobStream(
                    accessToken = "ya29.stalled-token",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    sha256Hex = "d".repeat(64),
                    encryptedSizeBytes = payload.size.toLong(),
                    openBlobStream = { ByteArrayInputStream(payload) },
                ) as DriveUploadOutcome.Failure
            assertEquals("blob_http_stalled_308", stalledFailure.diagnosticCode)
        }
}

private val ARCHIVE_MAGIC = "PSMSBK01".toByteArray(Charsets.US_ASCII)
private val ARCHIVE_PATTERN = ByteArray(4096) { idx -> (idx * 31 + 7).toByte() }

private fun computePatternDigest(totalSize: Int): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(ARCHIVE_MAGIC)
    var remaining = totalSize - ARCHIVE_MAGIC.size
    while (remaining > 0) {
        val step = minOf(remaining, ARCHIVE_PATTERN.size)
        digest.update(ARCHIVE_PATTERN, 0, step)
        remaining -= step
    }
    return digest.digest()
}

private fun openGeneratedArchiveStream(totalSize: Int): InputStream =
    object : InputStream() {
        private var pos = 0

        override fun read(): Int {
            if (pos >= totalSize) return -1
            val b =
                if (pos < ARCHIVE_MAGIC.size) {
                    ARCHIVE_MAGIC[pos].toInt() and 0xFF
                } else {
                    ARCHIVE_PATTERN[(pos - ARCHIVE_MAGIC.size) % ARCHIVE_PATTERN.size].toInt() and 0xFF
                }
            pos++
            return b
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (pos >= totalSize) return -1
            val toRead = minOf(len, totalSize - pos)
            var copied = 0
            while (copied < toRead) {
                val cur = pos + copied
                if (cur < ARCHIVE_MAGIC.size) {
                    val step = minOf(toRead - copied, ARCHIVE_MAGIC.size - cur)
                    System.arraycopy(ARCHIVE_MAGIC, cur, b, off + copied, step)
                    copied += step
                } else {
                    val patternOffset = (cur - ARCHIVE_MAGIC.size) % ARCHIVE_PATTERN.size
                    val step = minOf(toRead - copied, ARCHIVE_PATTERN.size - patternOffset)
                    System.arraycopy(ARCHIVE_PATTERN, patternOffset, b, off + copied, step)
                    copied += step
                }
            }
            pos += toRead
            return toRead
        }
    }
