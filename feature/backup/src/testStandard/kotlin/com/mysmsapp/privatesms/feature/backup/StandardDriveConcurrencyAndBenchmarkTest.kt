package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class StandardDriveConcurrencyAndBenchmarkTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    private val testArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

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
    fun openRemoteBlobInputStream_neverCallsFindFileInFolderAfterListRemoteBlobs_andRespectsScopeAndAuthEviction() =
        runBlocking {
            val sha = "%064x".format(1)
            val blobName = SidecarBlobCipher.blobFileName(sha)
            val payload = "indexed-blob-bytes".toByteArray()
            val findFileCalls = AtomicInteger(0)
            val return401OnDownload = AtomicReference(false)

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        val auth = request.getHeader("Authorization").orEmpty()
                        return when {
                            path.contains("/drive/v3/files/blob_indexed_1") && path.contains("alt=media") -> {
                                if (return401OnDownload.get()) {
                                    MockResponse().setResponseCode(401).setBody("""{"error":{"code":401}}""")
                                } else {
                                    MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
                                }
                            }
                            path.contains(blobName) -> {
                                findFileCalls.incrementAndGet()
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[{"id":"blob_indexed_1","name":"$blobName"}]}""")
                            }
                            path.contains("blobs_dir_1") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[{"id":"blob_indexed_1","name":"$blobName"}]}""")
                            path.contains("root_dir_1") || path.contains("appDataFolder") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[{"id":"blobs_dir_1","name":"${DriveSyncClient.BLOBS_SUBFOLDER_NAME}"}]}""")
                            path.contains("/drive/v3/files") && auth.startsWith("Bearer ") -> {
                                val folder = DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[{"id":"root_dir_1","name":"$folder"}]}""")
                            }
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val client = createDriveClient(server)

            // 1. Listing populates SHA -> fileId index for (DRIVE_FILE_VISIBLE, token A).
            val shas = client.listRemoteBlobs("token-a", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            assertEquals(setOf(sha), shas)

            // 2. Downloading with same (scope, token) MUST NOT issue findFileInFolder.
            val downloaded =
                client.openRemoteBlobInputStream("token-a", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, sha).use {
                    it.readBytes()
                }
            assertArrayEquals(payload, downloaded)
            assertEquals("openRemoteBlobInputStream must not call findFileInFolder when SHA is indexed", 0, findFileCalls.get())

            // 3. Different token must NOT reuse token A's cache entry (must fall back to findFileInFolder).
            client.openRemoteBlobInputStream("token-b", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, sha).use {
                assertArrayEquals(payload, it.readBytes())
            }
            assertEquals(1, findFileCalls.get())

            // 4. HTTP 401 evicts token A's cache so subsequent open must re-query findFileInFolder.
            return401OnDownload.set(true)
            var threw = false
            try {
                client.openRemoteBlobInputStream("token-a", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, sha).use { it.readBytes() }
            } catch (_: IOException) {
                threw = true
            }
            assertTrue("Expected IOException on HTTP 401", threw)

            return401OnDownload.set(false)
            client.openRemoteBlobInputStream("token-a", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, sha).use {
                assertArrayEquals(payload, it.readBytes())
            }
            assertEquals(2, findFileCalls.get())
        }

    @Test
    fun benchmark_backupUploads_runWithBoundedConcurrencyAndClearSpeedup() =
        runBlocking {
            val blobCount = 12
            val simulatedDelayMs = 80L
            val inFlightUploads = AtomicInteger(0)
            val maxInFlightUploads = AtomicInteger(0)
            val uploadRequestCount = AtomicInteger(0)

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/upload/drive/v3/files") -> {
                                val reqNum = uploadRequestCount.incrementAndGet()
                                MockResponse()
                                    .setResponseCode(200)
                                    .addHeader("Location", server.url("/resumable/bench-$reqNum").toString())
                            }
                            path.startsWith("/resumable/bench-") -> {
                                val current = inFlightUploads.incrementAndGet()
                                maxInFlightUploads.accumulateAndGet(current, Math::max)
                                try {
                                    Thread.sleep(simulatedDelayMs)
                                } finally {
                                    inFlightUploads.decrementAndGet()
                                }
                                val id = path.substringAfterLast('/')
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"id":"uploaded_$id","name":"file_$id"}""")
                            }
                            path.contains("blobs_upload_dir") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                            path.contains("root_upload_dir") && path.contains("blobs") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[{"id":"blobs_upload_dir","name":"blobs"}]}""")
                            path.contains("root_upload_dir") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                            else -> {
                                val folder = DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[{"id":"root_upload_dir","name":"$folder"}]}""")
                            }
                        }
                    }
                }

            val sequentialStartNs = System.nanoTime()
            val seqReport =
                runOrchestratorBackup(
                    safDir = tempFolder.newFolder("saf_seq_upload"),
                    blobCount = blobCount,
                    maxConcurrentUploads = 1,
                )
            val sequentialMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sequentialStartNs)
            assertTrue(seqReport.driveMirrored)
            assertEquals(blobCount, seqReport.driveBlobsUploaded)
            assertEquals(0, seqReport.driveBlobsSkipped)
            assertEquals(1, maxInFlightUploads.get())

            maxInFlightUploads.set(0)
            uploadRequestCount.set(0)

            val concurrentStartNs = System.nanoTime()
            val concReport =
                runOrchestratorBackup(
                    safDir = tempFolder.newFolder("saf_conc_upload"),
                    blobCount = blobCount,
                    maxConcurrentUploads = BackupOrchestrator.DEFAULT_MAX_CONCURRENT_DRIVE_UPLOADS,
                )
            val concurrentMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - concurrentStartNs)

            assertTrue(concReport.driveMirrored)
            assertEquals(blobCount, concReport.driveBlobsUploaded)
            assertEquals(0, concReport.driveBlobsSkipped)
            assertTrue(
                "Expected concurrent uploads maxInFlight > 1, got ${maxInFlightUploads.get()}",
                maxInFlightUploads.get() > 1,
            )
            assertTrue(
                "Expected concurrent uploads maxInFlight <= 4, got ${maxInFlightUploads.get()}",
                maxInFlightUploads.get() <= BackupOrchestrator.DEFAULT_MAX_CONCURRENT_DRIVE_UPLOADS,
            )
            assertTrue(
                "Expected bounded concurrent uploads (${concurrentMs}ms) to be significantly faster than sequential (${sequentialMs}ms)",
                concurrentMs < sequentialMs,
            )
        }

    @Test
    fun benchmark_pruneUnreferencedBlobs_andRotateRemoteArchives_runWithBoundedConcurrency() =
        runBlocking {
            val staleCount = 12
            val simulatedDelayMs = 80L
            val keepSha = "%064x".format(999)
            val staleShas = (1..staleCount).map { "%064x".format(it) }
            val allBlobJson =
                (
                    listOf("""{"id":"keep_blob","name":"$keepSha.psmsblob"}""") +
                        staleShas.mapIndexed { idx, sha -> """{"id":"stale_blob_$idx","name":"$sha.psmsblob"}""" }
                ).joinToString(",")

            val inFlightDeletes = AtomicInteger(0)
            val maxInFlightDeletes = AtomicInteger(0)

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            request.method == "DELETE" -> {
                                val current = inFlightDeletes.incrementAndGet()
                                maxInFlightDeletes.accumulateAndGet(current, Math::max)
                                try {
                                    Thread.sleep(simulatedDelayMs)
                                } finally {
                                    inFlightDeletes.decrementAndGet()
                                }
                                MockResponse().setResponseCode(204)
                            }
                            path.startsWith("/upload/drive/v3/files") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .addHeader("Location", server.url("/resumable/prune-newest").toString())
                            path == "/resumable/prune-newest" ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"id":"arc_newest","name":"sms-backup-newest.psmsbak"}""")
                            path.contains("blobs_prune_dir") ->
                                MockResponse().setResponseCode(200).setBody("""{"files":[$allBlobJson]}""")
                            path.contains("root_prune_dir") && path.contains("blobs") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[{"id":"blobs_prune_dir","name":"blobs"}]}""")
                            path.contains("root_prune_dir") -> {
                                val archivesJson =
                                    (0 until staleCount + 2).joinToString(",") { idx ->
                                        """{"id":"arc_$idx","name":"sms-backup-$idx.psmsbak"}"""
                                    }
                                MockResponse().setResponseCode(200).setBody("""{"files":[$archivesJson]}""")
                            }
                            else -> {
                                val folder = DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[{"id":"root_prune_dir","name":"$folder"}]}""")
                            }
                        }
                    }
                }

            val sequentialClient = createDriveClient(server, maxConcurrentDeletes = 1)
            val seqStartNs = System.nanoTime()
            val seqPruned =
                sequentialClient.pruneUnreferencedBlobs(
                    accessToken = "token-1",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    referencedBlobShas = setOf(keepSha),
                )
            val seqMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - seqStartNs)
            assertEquals(staleCount, seqPruned)
            assertEquals(1, maxInFlightDeletes.get())

            maxInFlightDeletes.set(0)
            val concurrentClient =
                createDriveClient(server, maxConcurrentDeletes = OkHttpGoogleDriveSyncClient.DEFAULT_MAX_CONCURRENT_REQUESTS)
            val concStartNs = System.nanoTime()
            val concPruned =
                concurrentClient.pruneUnreferencedBlobs(
                    accessToken = "token-2",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    referencedBlobShas = setOf(keepSha),
                )
            val concMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - concStartNs)
            assertEquals(staleCount, concPruned)
            assertTrue("Expected prune maxInFlight > 1, got ${maxInFlightDeletes.get()}", maxInFlightDeletes.get() > 1)
            assertTrue("Expected prune maxInFlight <= 4, got ${maxInFlightDeletes.get()}", maxInFlightDeletes.get() <= 4)
            assertTrue("Expected concurrent prune (${concMs}ms) faster than sequential (${seqMs}ms)", concMs < seqMs)

            // Also verify rotateRemoteArchives runs with bounded concurrency and returns exact count.
            maxInFlightDeletes.set(0)
            val dummyArchive = createMinimalEncryptedArchive("rotate-pass".toCharArray(), testArgon2Config)
            val uploadOutcome =
                concurrentClient.uploadEncryptedArchiveStream(
                    accessToken = "token-3",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileName = "sms-backup-newest.psmsbak",
                    archiveSizeBytes = dummyArchive.size.toLong(),
                    openArchiveStream = { ByteArrayInputStream(dummyArchive) },
                    keepLastN = 2,
                ) as DriveUploadOutcome.Success
            assertEquals(staleCount, uploadOutcome.rotatedOutCount)
            assertTrue("Expected rotate maxInFlight > 1, got ${maxInFlightDeletes.get()}", maxInFlightDeletes.get() > 1)
            assertTrue("Expected rotate maxInFlight <= 4, got ${maxInFlightDeletes.get()}", maxInFlightDeletes.get() <= 4)
        }

    @Test
    fun failFastCancellation_on401AndNetworkError_cancelsSiblingUploadsAndRecordsErrorType() =
        runBlocking {
            verifyFailFastOnBlobError(
                safDirName = "saf_failfast_401",
                expectedErrorType = DriveOAuthErrorType.INVALID_GRANT,
                failResponse = { MockResponse().setResponseCode(401).setBody("""{"error":{"code":401}}""") },
            )
            verifyFailFastOnBlobError(
                safDirName = "saf_failfast_network",
                expectedErrorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                failResponse = { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) },
                retryOnConnectionFailure = false,
            )
        }

    @Test
    fun concurrentInitialBlobUploads_whenFoldersDoNotExist_createSingleRootAndSingleBlobsFolder() =
        runBlocking {
            val rootFolderExists = AtomicBoolean(false)
            val blobsFolderExists = AtomicBoolean(false)
            val rootFolderCreateCount = AtomicInteger(0)
            val blobsFolderCreateCount = AtomicInteger(0)
            val blobUploadCount = AtomicInteger(0)

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        val method = request.method.orEmpty()
                        return when {
                            method == "POST" && path.startsWith("/upload/drive/v3/files") -> {
                                val num = blobUploadCount.incrementAndGet()
                                MockResponse()
                                    .setResponseCode(200)
                                    .addHeader("Location", server.url("/resumable/init-$num").toString())
                            }
                            method == "PUT" && path.startsWith("/resumable/init-") -> {
                                val id = path.substringAfterLast('-')
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"id":"uploaded_blob_$id","name":"blob_$id.psmsblob"}""")
                            }
                            method == "POST" && path.startsWith("/drive/v3/files") -> {
                                val bodyText = request.body.readUtf8()
                                Thread.sleep(50L)
                                if (bodyText.contains(DriveSyncClient.BLOBS_SUBFOLDER_NAME)) {
                                    val count = blobsFolderCreateCount.incrementAndGet()
                                    blobsFolderExists.set(true)
                                    MockResponse()
                                        .setResponseCode(200)
                                        .setBody("""{"id":"created_blobs_$count","name":"${DriveSyncClient.BLOBS_SUBFOLDER_NAME}"}""")
                                } else {
                                    val count = rootFolderCreateCount.incrementAndGet()
                                    rootFolderExists.set(true)
                                    MockResponse()
                                        .setResponseCode(200)
                                        .setBody("""{"id":"created_root_$count","name":"${DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME}"}""")
                                }
                            }
                            method == "GET" && path.contains("created_root_") -> {
                                if (blobsFolderExists.get()) {
                                    MockResponse()
                                        .setResponseCode(200)
                                        .setBody(
                                            """{"files":[{"id":"created_blobs_1","name":"${DriveSyncClient.BLOBS_SUBFOLDER_NAME}"}]}""",
                                        )
                                } else {
                                    MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                                }
                            }
                            method == "GET" && path.startsWith("/drive/v3/files") -> {
                                if (rootFolderExists.get()) {
                                    MockResponse()
                                        .setResponseCode(200)
                                        .setBody(
                                            """{"files":[{"id":"created_root_1","name":"${DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME}"}]}""",
                                        )
                                } else {
                                    MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                                }
                            }
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }

            val client = createDriveClient(server)
            val payload = "initial-concurrent-blob".toByteArray()
            val outcomes =
                coroutineScope {
                    (1..6)
                        .map { idx ->
                            async(Dispatchers.IO) {
                                client.uploadEncryptedBlobStream(
                                    accessToken = "init-token",
                                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                                    sha256Hex = "%064x".format(idx),
                                    encryptedSizeBytes = payload.size.toLong(),
                                    openBlobStream = { ByteArrayInputStream(payload) },
                                )
                            }
                        }.awaitAll()
                }

            assertEquals(6, outcomes.size)
            outcomes.forEach { outcome ->
                val success = outcome as DriveUploadOutcome.Success
                assertEquals("created_blobs_1", success.folderId)
            }
            assertEquals("Expected at most one root folder creation", 1, rootFolderCreateCount.get())
            assertEquals("Expected at most one blobs/ subfolder creation", 1, blobsFolderCreateCount.get())
            assertEquals(6, blobUploadCount.get())
        }

    @Test
    fun uploadEncryptedBlobStream_whenCoroutineCancelledInFlight_propagatesCancellationException() =
        runBlocking {
            val uploadStarted = CountDownLatch(1)
            val releaseServer = CountDownLatch(1)

            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            path.startsWith("/upload/drive/v3/files") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .addHeader("Location", server.url("/resumable/cancel-1").toString())
                            path == "/resumable/cancel-1" -> {
                                uploadStarted.countDown()
                                releaseServer.await(5, TimeUnit.SECONDS)
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"id":"late_blob","name":"late.psmsblob"}""")
                            }
                            path.contains("root_cancel_dir") ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"files":[{"id":"blobs_cancel_dir","name":"${DriveSyncClient.BLOBS_SUBFOLDER_NAME}"}]}""")
                            else ->
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody(
                                        """{"files":[{"id":"root_cancel_dir","name":"${DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME}"}]}""",
                                    )
                        }
                    }
                }

            val client = createDriveClient(server, retryOnConnectionFailure = false)
            val payload = "cancellable-blob-payload".toByteArray()
            val outcomeRef = AtomicReference<DriveUploadOutcome?>(null)
            val caughtCancellation = AtomicBoolean(false)

            try {
                val job =
                    launch(Dispatchers.IO) {
                        try {
                            val outcome =
                                client.uploadEncryptedBlobStream(
                                    accessToken = "cancel-token",
                                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                                    sha256Hex = "%064x".format(42),
                                    encryptedSizeBytes = payload.size.toLong(),
                                    openBlobStream = { ByteArrayInputStream(payload) },
                                )
                            outcomeRef.set(outcome)
                        } catch (ce: CancellationException) {
                            caughtCancellation.set(true)
                            throw ce
                        }
                    }

                assertTrue("Expected in-flight upload request to reach MockWebServer", uploadStarted.await(5, TimeUnit.SECONDS))
                job.cancelAndJoin()
            } finally {
                releaseServer.countDown()
            }

            assertTrue("Expected CancellationException to propagate out of uploadEncryptedBlobStream", caughtCancellation.get())
            assertNull("Cancelled upload must not be converted into DriveUploadOutcome.Failure", outcomeRef.get())
        }

    private suspend fun verifyFailFastOnBlobError(
        safDirName: String,
        expectedErrorType: DriveOAuthErrorType,
        failResponse: () -> MockResponse,
        retryOnConnectionFailure: Boolean = true,
    ) {
        val totalBlobs = 16
        val blobUploadAttempts = AtomicInteger(0)

        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    return when {
                        path.startsWith("/upload/drive/v3/files") -> {
                            val attempt = blobUploadAttempts.incrementAndGet()
                            if (attempt == 1) {
                                failResponse()
                            } else {
                                Thread.sleep(150L)
                                MockResponse()
                                    .setResponseCode(200)
                                    .addHeader("Location", server.url("/resumable/ff-$attempt").toString())
                            }
                        }
                        path.startsWith("/resumable/ff-") -> {
                            val id = path.substringAfterLast('-')
                            MockResponse().setResponseCode(200).setBody("""{"id":"ok_$id","name":"ok_$id"}""")
                        }
                        path.contains("blobs_ff_dir") ->
                            MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                        path.contains("root_ff_dir") && path.contains("blobs") ->
                            MockResponse()
                                .setResponseCode(200)
                                .setBody("""{"files":[{"id":"blobs_ff_dir","name":"blobs"}]}""")
                        else -> {
                            val folder = DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME
                            MockResponse()
                                .setResponseCode(200)
                                .setBody("""{"files":[{"id":"root_ff_dir","name":"$folder"}]}""")
                        }
                    }
                }
            }

        val repoRef = AtomicReference<BackupConfigRepository>()
        val report =
            runOrchestratorBackup(
                safDir = tempFolder.newFolder(safDirName),
                blobCount = totalBlobs,
                maxConcurrentUploads = BackupOrchestrator.DEFAULT_MAX_CONCURRENT_DRIVE_UPLOADS,
                retryOnConnectionFailure = retryOnConnectionFailure,
                onRepoCreated = { repoRef.set(it) },
            )

        assertFalse(report.driveMirrored)
        assertEquals(expectedErrorType, report.driveError)
        assertEquals(expectedErrorType, repoRef.get().getDriveSyncStatus().lastErrorType)
        assertTrue(
            "Expected fail-fast cancellation to abort remaining uploads (< $totalBlobs attempts, got ${blobUploadAttempts.get()})",
            blobUploadAttempts.get() < totalBlobs,
        )
    }

    private suspend fun runOrchestratorBackup(
        safDir: java.io.File,
        blobCount: Int,
        maxConcurrentUploads: Int,
        retryOnConnectionFailure: Boolean = true,
        onRepoCreated: (BackupConfigRepository) -> Unit = {},
    ): com.mysmsapp.privatesms.feature.backup.worker.BackupExecutionReport {
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(gateway, logger, streamingEngine = StreamingBackupEngine(allowCloudBackup = true))
        val passphrase = "drive-concurrency-pass".toCharArray()
        val recoveryKey = RecoveryKey.generate().printableCode

        val mmsSources =
            (1..blobCount).map { idx ->
                val payload = "mms-attachment-concurrency-$idx-${"z".repeat(idx * 4)}".toByteArray()
                MmsMessageBackupSource(
                    timestampEpochMs = 1_764_920_000_000L + idx * 1000L,
                    messageBox = 1,
                    messageId = "mms-conc-$idx",
                    subject = "Attachment $idx",
                    addresses = listOf(MmsAddressRecord(address = "+15550001111", type = 137)),
                    parts =
                        listOf(
                            MmsPartBackupSource(
                                seq = 0,
                                contentType = "image/jpeg",
                                fileName = "img_$idx.jpg",
                                openBinaryStream = { ByteArrayInputStream(payload) },
                            ),
                        ),
                )
            }

        val repo =
            object : BackupConfigRepository {
                private var safConfig: SafFolderConfig? =
                    SafFolderConfig(
                        treeUri = treeUri,
                        displayPath = "Backups",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    )
                private var driveStatus =
                    DriveSyncStatus(
                        enabled = true,
                        scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                        lastErrorType = DriveOAuthErrorType.NONE,
                    )
                private var schedule = BackupScheduleConfig(keepLastN = 5, wifiOnlyForDriveMirror = false)
                private var token: String? = "test-token"

                override fun getSafFolderConfig(): SafFolderConfig? = safConfig

                override fun updateSafFolderConfig(config: SafFolderConfig?) {
                    safConfig = config
                }

                override fun getDriveSyncStatus(): DriveSyncStatus = driveStatus

                override fun updateDriveSyncStatus(status: DriveSyncStatus) {
                    driveStatus = status
                }

                override fun getScheduleConfig(): BackupScheduleConfig = schedule

                override fun updateScheduleConfig(config: BackupScheduleConfig) {
                    schedule = config
                }

                override fun getPassphraseChars(): CharArray = passphrase.copyOf()

                override fun getPrintableRecoveryKey(): String = recoveryKey

                override fun getDriveAccessToken(): String? = token

                override fun updateDriveAccessToken(token: String?) {
                    this.token = token
                }

                override fun isUnmeteredWifiConnected(): Boolean = true

                override fun isNetworkAvailable(): Boolean = true

                override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
                    BackupPayload(
                        schemaVersion = 1,
                        createdAtEpochMs = nowEpochMs,
                        appVersion = "test",
                        messages = emptyList(),
                    )

                override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource =
                    object : StreamingBackupDataSource {
                        override val createdAtEpochMs: Long = nowEpochMs

                        override fun smsMessages() = emptyFlow<com.mysmsapp.privatesms.core.model.SmsMessageRecord>()

                        override fun mmsMessages() = mmsSources.asFlow()

                        override fun senderRules() = emptyFlow<com.mysmsapp.privatesms.core.model.SenderRuleRecord>()

                        override fun reminders() = emptyFlow<com.mysmsapp.privatesms.core.model.ReminderRecord>()

                        override fun financeTransactions() = emptyFlow<com.mysmsapp.privatesms.core.model.FinanceTransactionRecord>()
                    }
            }
        onRepoCreated(repo)

        val orchestrator =
            BackupOrchestrator(
                configRepository = repo,
                safStorage = safStorage,
                driveSyncClient = createDriveClient(server, logger = logger, retryOnConnectionFailure = retryOnConnectionFailure),
                logger = logger,
                argon2Config = testArgon2Config,
                dispatcherProvider = DefaultDispatcherProvider(),
                maxConcurrentDriveBlobUploads = maxConcurrentUploads,
            )
        return orchestrator.runBackupNow(1_765_000_000_000L)
    }
}

private fun createDriveClient(
    server: MockWebServer,
    logger: PrivacySafeLogger = PrivacySafeLogger(),
    maxConcurrentDeletes: Int = OkHttpGoogleDriveSyncClient.DEFAULT_MAX_CONCURRENT_REQUESTS,
    retryOnConnectionFailure: Boolean = true,
): OkHttpGoogleDriveSyncClient =
    OkHttpGoogleDriveSyncClient(
        logger = logger,
        baseApiUrl = server.url("").toString().trimEnd('/'),
        httpClient = OkHttpClient.Builder().retryOnConnectionFailure(retryOnConnectionFailure).build(),
        maxConcurrentDeletes = maxConcurrentDeletes,
    )

private fun createMinimalEncryptedArchive(
    passphrase: CharArray,
    argon2Config: Argon2idConfig,
): ByteArray {
    val out = ByteArrayOutputStream()
    val store =
        SafDocumentBackupStore(
            outputOpener = {
                out.reset()
                out
            },
            inputOpener = { ByteArrayInputStream(out.toByteArray()) },
        )
    val backupId = UUID.randomUUID()
    StreamingBackupEngine(allowCloudBackup = true).createAndVerifyBackup(
        destinationStore = store,
        passphrase = passphrase.copyOf(),
        recoveryKey = RecoveryKey.generate(),
        argon2Config = argon2Config,
        backupId = backupId,
        createdAtEpochMillis = 1_765_000_000_000L,
    ) { plaintextOut ->
        val writer = BackupArchiveNdjsonCodec.openWriter(plaintextOut)
        writer.writeRecord(NdjsonArchiveRecord.Header(backupId = backupId.toString(), createdAtEpochMs = 1_765_000_000_000L))
        writer.flush()
    }
    return out.toByteArray()
}
