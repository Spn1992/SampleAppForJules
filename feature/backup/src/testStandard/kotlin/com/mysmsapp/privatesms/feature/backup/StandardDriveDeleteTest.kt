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
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun `deleteAllRemoteBackups parallelizes archive and blob deletes with bounded concurrency`() =
        runTest {
            val activeDeletes =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val peakDeletes =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val deletedPaths = CopyOnWriteArrayList<String>()
            val archiveJson =
                (1..6).joinToString(",") { i -> """{"id":"arc-$i","name":"backup-$i.psmsbak","size":"100"}""" }
            val blobJson =
                (1..6).joinToString(",") { i ->
                    val sha = i.toString().repeat(64)
                    """{"id":"blob-$i","name":"$sha.psmsblob"}"""
                }

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            request.method == "DELETE" -> {
                                val current = activeDeletes.incrementAndGet()
                                peakDeletes.updateAndGet { maxOf(it, current) }
                                try {
                                    Thread.sleep(80L)
                                    deletedPaths.add(path)
                                    MockResponse().setResponseCode(204)
                                } finally {
                                    activeDeletes.decrementAndGet()
                                }
                            }
                            path.contains("blobs-folder-1") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[$blobJson]}""")
                            path.contains("blobs") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"blobs-folder-1","name":"blobs"}]}""")
                            path.contains("appDataFolder") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[$archiveJson]}""")
                            else -> MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                        }
                    }
                }

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                    maxConcurrentDeletes = 3,
                )

            val outcome =
                client.deleteAllRemoteBackups(
                    accessToken = "tok-par",
                    scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                )

            assertTrue(outcome is DriveDeleteAllOutcome.Success)
            val success = outcome as DriveDeleteAllOutcome.Success
            assertEquals(6, success.deletedArchiveCount)
            assertEquals(6, success.deletedBlobCount)
            assertEquals(12, deletedPaths.size)
            assertTrue("Expected concurrent delete requests (>1), peak=${peakDeletes.get()}", peakDeletes.get() > 1)
            assertTrue("Expected peak concurrency <= 3, peak=${peakDeletes.get()}", peakDeletes.get() <= 3)
        }

    @Test
    fun `deleteAllRemoteBackups fails when an archive delete returns server error`() =
        runTest {
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            request.method == "DELETE" && path.endsWith("/arc-2") ->
                                MockResponse().setResponseCode(500)
                            request.method == "DELETE" ->
                                MockResponse().setResponseCode(204)
                            path.contains("appDataFolder") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody(
                                        """{"files":[{"id":"arc-1","name":"backup-1.psmsbak","size":"100"},{"id":"arc-2","name":"backup-2.psmsbak","size":"100"}]}""",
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
                    maxConcurrentDeletes = 2,
                )

            val outcome =
                client.deleteAllRemoteBackups(
                    accessToken = "tok-fail",
                    scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                )

            assertTrue("Expected Failure on 500 response, got $outcome", outcome is DriveDeleteAllOutcome.Failure)
        }

    @Test
    fun `deleteAllRemoteBackups fails fast on blob HTTP 401, classifies INVALID_GRANT, and evicts folder cache`() =
        runTest {
            val rootFolderQueries = AtomicInteger(0)
            val blobDeleteAttempts = AtomicInteger(0)
            val blobJson =
                (1..6).joinToString(",") { i ->
                    val sha = i.toString().repeat(64)
                    """{"id":"blob-$i","name":"$sha.psmsblob"}"""
                }

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            request.method == "DELETE" && path.contains("/blob-") -> {
                                val attempt = blobDeleteAttempts.incrementAndGet()
                                if (attempt == 1) {
                                    MockResponse()
                                        .setResponseCode(401)
                                        .setBody("""{"error":"invalid_grant"}""")
                                } else {
                                    Thread.sleep(250L)
                                    MockResponse().setResponseCode(204)
                                }
                            }
                            request.method == "DELETE" -> MockResponse().setResponseCode(204)
                            path.contains("blobs-folder-1") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[$blobJson]}""")
                            path.contains("blobs") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"blobs-folder-1","name":"blobs"}]}""")
                            path.contains("root-folder-1") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                            path.contains("folder") -> {
                                rootFolderQueries.incrementAndGet()
                                MockResponse()
                                    .setResponseCode(
                                        200,
                                    ).setBody("""{"files":[{"id":"root-folder-1","name":"MySMSApp Backups"}]}""")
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
                    maxConcurrentDeletes = 2,
                )

            val outcome =
                client.deleteAllRemoteBackups(
                    accessToken = "tok-blob-401",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                )

            assertTrue("Expected Failure on blob 401, got $outcome", outcome is DriveDeleteAllOutcome.Failure)
            val failure = outcome as DriveDeleteAllOutcome.Failure
            assertEquals(DriveOAuthErrorType.INVALID_GRANT, failure.errorType)
            assertEquals("blob_delete_http_401", failure.diagnosticCode)
            assertTrue(
                "Expected fail-fast sibling cancellation (<6 attempts), got ${blobDeleteAttempts.get()}",
                blobDeleteAttempts.get() < 6,
            )
            assertEquals(1, rootFolderQueries.get())

            // Re-running with the same token must re-query the root folder because 401 evicted the folder cache.
            client.deleteAllRemoteBackups(
                accessToken = "tok-blob-401",
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            )
            assertEquals(2, rootFolderQueries.get())
        }

    @Test
    fun `deleteAllRemoteBackups fails fast on blob HTTP 429 and cancels sibling deletes`() =
        runTest {
            val blobDeleteAttempts = AtomicInteger(0)
            val blobJson =
                (1..6).joinToString(",") { i ->
                    val sha = i.toString().repeat(64)
                    """{"id":"blob-$i","name":"$sha.psmsblob"}"""
                }

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            request.method == "DELETE" && path.contains("/blob-") -> {
                                val attempt = blobDeleteAttempts.incrementAndGet()
                                if (attempt == 1) {
                                    MockResponse()
                                        .setResponseCode(429)
                                        .setBody("""{"error":{"code":429,"message":"Rate Limit Exceeded"}}""")
                                } else {
                                    Thread.sleep(250L)
                                    MockResponse().setResponseCode(204)
                                }
                            }
                            request.method == "DELETE" -> MockResponse().setResponseCode(204)
                            path.contains("blobs-folder-1") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[$blobJson]}""")
                            path.contains("blobs") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"blobs-folder-1","name":"blobs"}]}""")
                            path.contains("appDataFolder") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                            else -> MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                        }
                    }
                }

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                    maxConcurrentDeletes = 2,
                )

            val outcome =
                client.deleteAllRemoteBackups(
                    accessToken = "tok-blob-429",
                    scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                )

            assertTrue("Expected Failure on blob 429, got $outcome", outcome is DriveDeleteAllOutcome.Failure)
            val failure = outcome as DriveDeleteAllOutcome.Failure
            assertEquals(DriveOAuthErrorType.NETWORK_UNAVAILABLE, failure.errorType)
            assertEquals("blob_delete_http_429", failure.diagnosticCode)
            assertTrue(
                "Expected fail-fast sibling cancellation (<6 attempts), got ${blobDeleteAttempts.get()}",
                blobDeleteAttempts.get() < 6,
            )
        }

    @Test
    fun `deleteAllRemoteBackups fails fast on blob HTTP 500, clears blobFileIdCache, and treats 404 as deleted on retry`() =
        runTest {
            val sha1 = "a".repeat(64)
            val sha2 = "b".repeat(64)
            val blobExistsLookups = AtomicInteger(0)
            val failBlob2 = AtomicInteger(1)

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            request.method == "DELETE" && path.endsWith("/blob-2") && failBlob2.get() > 0 ->
                                MockResponse().setResponseCode(500)
                            request.method == "DELETE" && path.endsWith("/blob-1") && failBlob2.get() == 0 ->
                                MockResponse().setResponseCode(404)
                            request.method == "DELETE" -> MockResponse().setResponseCode(204)
                            path.contains("$sha1.psmsblob") -> {
                                blobExistsLookups.incrementAndGet()
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[{"id":"blob-1","name":"$sha1.psmsblob"}]}""")
                            }
                            path.contains("blobs-folder-1") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody(
                                        """{"files":[{"id":"blob-1","name":"$sha1.psmsblob"},{"id":"blob-2","name":"$sha2.psmsblob"}]}""",
                                    )
                            path.contains("blobs") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"blobs-folder-1","name":"blobs"}]}""")
                            path.contains("appDataFolder") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                            else -> MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                        }
                    }
                }

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                    maxConcurrentDeletes = 2,
                )

            // Populate blobFileIdCache before wipe.
            assertTrue(client.blobExists("tok-blob-500", DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN, sha1))
            assertEquals(1, blobExistsLookups.get())

            val firstOutcome =
                client.deleteAllRemoteBackups(
                    accessToken = "tok-blob-500",
                    scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                )
            assertTrue("Expected Failure on blob 500, got $firstOutcome", firstOutcome is DriveDeleteAllOutcome.Failure)
            val failure = firstOutcome as DriveDeleteAllOutcome.Failure
            assertEquals(DriveOAuthErrorType.NETWORK_UNAVAILABLE, failure.errorType)
            assertEquals("blob_delete_http_500", failure.diagnosticCode)

            // blobFileIdCache must have been cleared on failure so subsequent lookups re-query Drive.
            assertTrue(client.blobExists("tok-blob-500", DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN, sha1))
            assertEquals(2, blobExistsLookups.get())

            // Retry after transient 500 resolves: blob-1 returns 404 (already deleted) and blob-2 returns 204.
            failBlob2.set(0)
            val retryOutcome =
                client.deleteAllRemoteBackups(
                    accessToken = "tok-blob-500",
                    scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                )
            assertTrue("Expected Success on retry, got $retryOutcome", retryOutcome is DriveDeleteAllOutcome.Success)
            assertEquals(2, (retryOutcome as DriveDeleteAllOutcome.Success).deletedBlobCount)
        }

    @Test
    fun `pruneUnreferencedBlobs remains best-effort when a blob delete returns HTTP 500`() =
        runTest {
            val attemptedPaths = CopyOnWriteArrayList<String>()
            val sha1 = "1".repeat(64)
            val sha2 = "2".repeat(64)
            val sha3 = "3".repeat(64)

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            request.method == "DELETE" -> {
                                attemptedPaths.add(path)
                                if (path.endsWith("/blob-2")) {
                                    MockResponse().setResponseCode(500)
                                } else {
                                    MockResponse().setResponseCode(204)
                                }
                            }
                            path.contains("blobs-folder-1") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody(
                                        """{"files":[{"id":"blob-1","name":"$sha1.psmsblob"},{"id":"blob-2","name":"$sha2.psmsblob"},{"id":"blob-3","name":"$sha3.psmsblob"}]}""",
                                    )
                            path.contains("blobs") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"blobs-folder-1","name":"blobs"}]}""")
                            else -> MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                        }
                    }
                }

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                    maxConcurrentDeletes = 1,
                )

            val deletedCount =
                client.pruneUnreferencedBlobs(
                    accessToken = "tok-prune",
                    scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                    referencedBlobShas = emptySet(),
                )

            assertEquals(2, deletedCount)
            assertEquals(3, attemptedPaths.size)
            assertTrue(attemptedPaths.contains("/drive/v3/files/blob-1"))
            assertTrue(attemptedPaths.contains("/drive/v3/files/blob-2"))
            assertTrue(attemptedPaths.contains("/drive/v3/files/blob-3"))
        }
}
