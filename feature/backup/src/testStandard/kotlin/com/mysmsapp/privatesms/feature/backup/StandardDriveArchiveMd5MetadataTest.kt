package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.concurrent.CopyOnWriteArrayList

class StandardDriveArchiveMd5MetadataTest {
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
    fun listRemoteArchives_requestsAndParsesMd5ChecksumField() =
        runTest {
            val capturedFields = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val fields = request.requestUrl?.queryParameter("fields").orEmpty()
                        capturedFields.add(fields)
                        return MockResponse()
                            .setResponseCode(200)
                            .setBody(
                                """{"files":[
                                    {"id":"arc-1","name":"backup-1.psmsbak","size":"1024","createdTime":"2026-01-02T00:00:00Z","md5Checksum":"0123456789abcdef0123456789abcdef"},
                                    {"id":"arc-2","name":"backup-2.psmsbak","size":"2048","createdTime":"2026-01-01T00:00:00Z","md5Checksum":""}
                                ]}""",
                            )
                    }
                }

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            val outcome =
                client.listRemoteArchives(
                    accessToken = "tok-md5",
                    scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                )

            assertTrue(outcome is DriveArchiveListOutcome.Success)
            val archives = (outcome as DriveArchiveListOutcome.Success).archives
            assertEquals(2, archives.size)
            assertTrue(
                "Expected listRemoteArchives to request md5Checksum in fields, got $capturedFields",
                capturedFields.any { it.contains("md5Checksum") },
            )
            assertEquals("0123456789abcdef0123456789abcdef", archives[0].md5Checksum)
            assertEquals(1024L, archives[0].sizeBytes)
            assertNull(archives[1].md5Checksum)
        }

    @Test
    fun uploadEncryptedArchiveStream_requestsAndReturnsMd5ChecksumAndSizeBytes() =
        runTest {
            val capturedInitPaths = CopyOnWriteArrayList<String>()
            val sessionPath = "/upload/session/md5-arc-1"
            val payload = "PSMSBK01-encrypted-archive-payload".toByteArray()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/upload/drive/v3/files") && path.contains("uploadType=resumable") -> {
                                capturedInitPaths.add(path)
                                MockResponse()
                                    .setResponseCode(200)
                                    .addHeader("Location", server.url(sessionPath).toString())
                            }
                            path == sessionPath && request.method == "PUT" ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody(
                                        """{"id":"arc-up-1","name":"backup.psmsbak","size":"${payload.size}","md5Checksum":"fedcba9876543210fedcba9876543210"}""",
                                    )
                            else -> MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                        }
                    }
                }

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            val outcome =
                client.uploadEncryptedArchiveStream(
                    accessToken = "tok-up",
                    scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                    fileName = "backup.psmsbak",
                    archiveSizeBytes = payload.size.toLong(),
                    openArchiveStream = { ByteArrayInputStream(payload) },
                    keepLastN = 5,
                )

            assertTrue(outcome is DriveUploadOutcome.Success)
            val success = outcome as DriveUploadOutcome.Success
            assertTrue(
                "Expected upload init URL to request md5Checksum, got $capturedInitPaths",
                capturedInitPaths.any { it.contains("md5Checksum") },
            )
            assertEquals("fedcba9876543210fedcba9876543210", success.md5Checksum)
            assertEquals(payload.size.toLong(), success.sizeBytes)
        }
}
