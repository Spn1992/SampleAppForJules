package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class StandardDriveFolderResolutionConcurrencyTest {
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
    fun concurrentSameKeyFolderResolution_coalescesToSingleFolderQuery() =
        runBlocking {
            val rootFolderQueryCount = AtomicInteger(0)
            val blobsFolderQueryCount = AtomicInteger(0)
            val firstQueryEntered = CountDownLatch(1)
            val releaseFirstQuery = CountDownLatch(1)

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val q = request.requestUrl?.queryParameter("q").orEmpty()
                        return when {
                            q.contains("application/vnd.google-apps.folder") &&
                                q.contains(DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME) -> {
                                if (rootFolderQueryCount.incrementAndGet() == 1) {
                                    firstQueryEntered.countDown()
                                    releaseFirstQuery.await(5, TimeUnit.SECONDS)
                                }
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody(
                                        """{"files":[{"id":"root-folder-1","name":"${DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME}"}]}""",
                                    )
                            }
                            q.contains("application/vnd.google-apps.folder") &&
                                q.contains(DriveSyncClient.BLOBS_SUBFOLDER_NAME) -> {
                                blobsFolderQueryCount.incrementAndGet()
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[{"id":"blobs-folder-1","name":"blobs"}]}""")
                            }
                            else ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[]}""")
                        }
                    }
                }

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient.Builder().build(),
                )

            val outcomes =
                coroutineScope {
                    val jobs =
                        (1..4).map {
                            async(Dispatchers.IO) {
                                client.listRemoteBlobs(
                                    accessToken = "token-same",
                                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                                )
                            }
                        }
                    assertTrue(
                        "First root folder query should reach server",
                        firstQueryEntered.await(5, TimeUnit.SECONDS),
                    )
                    // Give sibling coroutines a moment to contend on the per-key Mutex
                    Thread.sleep(100)
                    releaseFirstQuery.countDown()
                    jobs.awaitAll()
                }

            assertTrue(outcomes.all { it.isEmpty() })
            assertEquals("Expected single-flight root folder query", 1, rootFolderQueryCount.get())
            assertEquals("Expected single-flight blobs subfolder query", 1, blobsFolderQueryCount.get())
        }

    @Test
    fun concurrentDistinctKeyFolderResolutions_doNotBlockEachOther() =
        runBlocking {
            val tokenAEntered = CountDownLatch(1)
            val tokenBCompleted = CountDownLatch(1)
            val releaseTokenA = CountDownLatch(1)

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val auth = request.getHeader("Authorization").orEmpty()
                        val q = request.requestUrl?.queryParameter("q").orEmpty()
                        if (auth == "Bearer token-A" && q.contains(DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME)) {
                            tokenAEntered.countDown()
                            releaseTokenA.await(5, TimeUnit.SECONDS)
                            return MockResponse()
                                .setResponseCode(200)
                                .setBody("""{"files":[{"id":"root-A","name":"${DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME}"}]}""")
                        }
                        if (auth == "Bearer token-B" && q.contains(DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME)) {
                            return MockResponse()
                                .setResponseCode(200)
                                .setBody("""{"files":[{"id":"root-B","name":"${DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME}"}]}""")
                        }
                        return MockResponse()
                            .setResponseCode(200)
                            .setBody("""{"files":[]}""")
                    }
                }

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient.Builder().build(),
                )

            coroutineScope {
                val jobA =
                    async(Dispatchers.IO) {
                        client.listRemoteArchives("token-A", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                    }
                assertTrue("token-A query must start", tokenAEntered.await(5, TimeUnit.SECONDS))

                val jobB =
                    async(Dispatchers.IO) {
                        val res = client.listRemoteArchives("token-B", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                        tokenBCompleted.countDown()
                        res
                    }

                // token-B MUST complete while token-A's HTTP call is still blocked (no shared synchronized monitor!)
                assertTrue(
                    "Distinct key folder resolution must not stall behind token-A HTTP call",
                    tokenBCompleted.await(5, TimeUnit.SECONDS),
                )
                releaseTokenA.countDown()

                assertTrue(jobA.await() is DriveArchiveListOutcome.Success)
                assertTrue(jobB.await() is DriveArchiveListOutcome.Success)
            }
        }

    @Test
    fun folderResolution_respectsCoroutineCancellationForBothLeaderAndWaiter() =
        runBlocking {
            val leaderEntered = CountDownLatch(1)
            val releaseLeader = CountDownLatch(1)
            val waiterCancelled = AtomicBoolean(false)
            val leaderCancelled = AtomicBoolean(false)

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        leaderEntered.countDown()
                        releaseLeader.await(10, TimeUnit.SECONDS)
                        return MockResponse()
                            .setResponseCode(200)
                            .setBody("""{"files":[{"id":"root-cancel","name":"MySMSApp Backups"}]}""")
                    }
                }

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient.Builder().build(),
                )

            coroutineScope {
                val leaderJob =
                    launch(Dispatchers.IO) {
                        try {
                            client.listRemoteArchives("token-cancel", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                        } catch (ce: CancellationException) {
                            leaderCancelled.set(true)
                            throw ce
                        }
                    }
                assertTrue("Leader must reach server", leaderEntered.await(5, TimeUnit.SECONDS))

                val waiterJob =
                    launch(Dispatchers.IO) {
                        try {
                            client.listRemoteArchives("token-cancel", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                        } catch (ce: CancellationException) {
                            waiterCancelled.set(true)
                            throw ce
                        }
                    }
                // Let waiter suspend on the per-key Mutex
                Thread.sleep(100)

                // Cancel waiter while leader is still blocked in HTTP call -> waiter must cancel promptly
                waiterJob.cancelAndJoin()
                assertTrue("Waiting coroutine must respect cancellation immediately", waiterCancelled.get())

                // Cancel leader while HTTP call is in-flight -> executeCancellable cancels OkHttp call
                leaderJob.cancelAndJoin()
                releaseLeader.countDown()
                assertTrue("Leader coroutine must respect cancellation during HTTP call", leaderCancelled.get())
            }
        }

    @Test
    fun stripedMutexes_preserveSingleFlightAcrossMoreThan64TokenRotations() =
        runBlocking {
            val activeTokenQueryCount = AtomicInteger(0)
            val activeTokenInFlight = AtomicInteger(0)
            val maxConcurrentForActiveToken = AtomicInteger(0)
            val leaderEntered = CountDownLatch(1)
            val releaseLeader = CountDownLatch(1)
            val rotationsCompleted = CountDownLatch(65)

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val auth = request.getHeader("Authorization").orEmpty()
                        val q = request.requestUrl?.queryParameter("q").orEmpty()
                        if (auth == "Bearer token-active" && q.contains(DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME)) {
                            val concurrent = activeTokenInFlight.incrementAndGet()
                            maxConcurrentForActiveToken.accumulateAndGet(concurrent, Math::max)
                            try {
                                if (activeTokenQueryCount.incrementAndGet() == 1) {
                                    leaderEntered.countDown()
                                    releaseLeader.await(10, TimeUnit.SECONDS)
                                }
                                return MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[{"id":"root-active","name":"${DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME}"}]}""")
                            } finally {
                                activeTokenInFlight.decrementAndGet()
                            }
                        }
                        if (q.contains(DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME)) {
                            return MockResponse()
                                .setResponseCode(200)
                                .setBody("""{"files":[{"id":"root-rot","name":"${DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME}"}]}""")
                        }
                        return MockResponse()
                            .setResponseCode(200)
                            .setBody("""{"files":[]}""")
                    }
                }

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient.Builder().build(),
                )

            coroutineScope {
                val leaderJob =
                    async(Dispatchers.IO) {
                        client.listRemoteArchives("token-active", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                    }
                assertTrue("Active leader must reach server", leaderEntered.await(5, TimeUnit.SECONDS))

                // Rotate > 64 distinct tokens while token-active holds its striped Mutex
                val rotationJobs =
                    (0 until 80).map { idx ->
                        async(Dispatchers.IO) {
                            val outcome = client.listRemoteArchives("token-rot-$idx", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                            rotationsCompleted.countDown()
                            outcome
                        }
                    }
                assertTrue(
                    "At least 65 rotated tokens should complete while leader is active",
                    rotationsCompleted.await(5, TimeUnit.SECONDS),
                )

                // Launch a second coroutine for token-active; striped Mutex must never be evicted
                val waiterJob =
                    async(Dispatchers.IO) {
                        client.listRemoteArchives("token-active", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                    }
                Thread.sleep(100)
                assertEquals(
                    "Waiter must remain blocked on the same striped Mutex after >64 token rotations",
                    1,
                    activeTokenQueryCount.get(),
                )

                releaseLeader.countDown()
                assertTrue(leaderJob.await() is DriveArchiveListOutcome.Success)
                assertTrue(waiterJob.await() is DriveArchiveListOutcome.Success)
                assertTrue(rotationJobs.awaitAll().all { it is DriveArchiveListOutcome.Success })
            }
            assertEquals(
                "Active token folder queries must never overlap concurrently",
                1,
                maxConcurrentForActiveToken.get(),
            )
        }
}
