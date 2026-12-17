package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteAllOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteOutcome
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class StandardDriveDeleteTest {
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
    fun `deleteRemoteArchive issues DELETE and handles 204 and 401`() =
        runTest {
            server.enqueue(MockResponse().setResponseCode(204))
            server.enqueue(MockResponse().setResponseCode(401))

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            val ok =
                client.deleteRemoteArchive(
                    accessToken = "tok-1",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileId = "file-abc",
                )
            assertTrue(ok is DriveDeleteOutcome.Success)

            val firstReq = server.takeRequest()
            assertEquals("DELETE", firstReq.method)
            assertEquals("/drive/v3/files/file-abc", firstReq.path)
            assertEquals("Bearer tok-1", firstReq.getHeader("Authorization"))

            val unauth =
                client.deleteRemoteArchive(
                    accessToken = "tok-expired",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileId = "file-abc",
                )
            assertTrue(unauth is DriveDeleteOutcome.Failure)
            assertEquals(DriveOAuthErrorType.INVALID_GRANT, (unauth as DriveDeleteOutcome.Failure).errorType)
        }

    @Test
    fun `deleteAllRemoteBackups deletes all archives and blobs in appDataFolder scope`() =
        runTest {
            val deletedPaths = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            request.method == "DELETE" -> {
                                deletedPaths.add(path)
                                MockResponse().setResponseCode(204)
                            }
                            path.contains("blobs-folder-1") -> {
                                val sha1 = "a".repeat(64)
                                val sha2 = "b".repeat(64)
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody(
                                        """{"files":[{"id":"blob-1","name":"$sha1.psmsblob"},{"id":"blob-2","name":"$sha2.psmsblob"}]}""",
                                    )
                            }
                            path.contains("blobs") -> {
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[{"id":"blobs-folder-1","name":"blobs"}]}""")
                            }
                            path.contains("appDataFolder") -> {
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody(
                                        """{"files":[{"id":"arc-1","name":"backup-1.psmsbak","size":"100"},{"id":"arc-2","name":"backup-2.psmsbak","size":"120"}]}""",
                                    )
                            }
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
                client.deleteAllRemoteBackups(
                    accessToken = "tok-2",
                    scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                )

            assertTrue(outcome is DriveDeleteAllOutcome.Success)
            val success = outcome as DriveDeleteAllOutcome.Success
            assertEquals(2, success.deletedArchiveCount)
            assertEquals(2, success.deletedBlobCount)
            assertTrue(deletedPaths.contains("/drive/v3/files/arc-1"))
            assertTrue(deletedPaths.contains("/drive/v3/files/arc-2"))
            assertTrue(deletedPaths.contains("/drive/v3/files/blob-1"))
            assertTrue(deletedPaths.contains("/drive/v3/files/blob-2"))
        }
}
