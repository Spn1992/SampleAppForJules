package com.mysmsapp.privatesms.feature.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.CursorWrapper
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.saf.AndroidDocumentFileTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.AndroidSafBlobIndex
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupFolderManager
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SafBlobIndexDocumentsProviderRobolectricTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var provider: CountingSafDocumentsProvider
    private lateinit var treeUri: Uri
    private lateinit var treeUriString: String

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        val baseContext: Context = ApplicationProvider.getApplicationContext()
        context =
            object : ContextWrapper(baseContext) {
                override fun checkCallingOrSelfUriPermission(
                    uri: Uri,
                    modeFlags: Int,
                ): Int {
                    val wantRead = (modeFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
                    val wantWrite = (modeFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0
                    val granted =
                        contentResolver.persistedUriPermissions.any { perm ->
                            perm.uri.authority == uri.authority &&
                                (!wantRead || perm.isReadPermission) &&
                                (!wantWrite || perm.isWritePermission)
                        }
                    return if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
                }
            }
        provider = Robolectric.setupContentProvider(CountingSafDocumentsProvider::class.java, TEST_AUTHORITY)
        provider.rootDir = tempFolder.newFolder("saf_provider_root")
        treeUri = DocumentsContract.buildTreeDocumentUri(TEST_AUTHORITY, ROOT_DOC_ID)
        treeUriString = treeUri.toString()
        context.contentResolver.takePersistableUriPermission(
            treeUri,
            SafBackupFolderManager.PERSISTABLE_RW_FLAGS,
        )
    }

    @Test
    fun fiveHundredBlobs_incrementalBackupGcDriveMirrorAndRestore_usesLinearSingleQuery() =
        runTest(timeout = 5.minutes) {
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(AndroidDocumentFileTreeGateway(context), logger)
            val passphrase = "scoped-blob-index-passphrase!".toCharArray()
            val recoveryKey = RecoveryKey.generate().printableCode
            val retainedCount = 495
            val orphanCount = 5
            val payloads = (0..retainedCount).associateWith { idx -> "mms-payload-$idx-${idx * 31}".toByteArray() }

            seedInitialBlobsAndOrphans(safStorage, logger, passphrase, recoveryKey, payloads, retainedCount, orphanCount)
            assertEquals(500, safStorage.listBlobs(treeUriString).size)

            val fakeDrive = CountingDriveSyncClient()
            val incrementalOrchestrator =
                createOrchestrator(
                    safStorage = safStorage,
                    logger = logger,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    driveEnabled = true,
                    driveClient = fakeDrive,
                    source = createStreamingSource(payloads, 0..retainedCount),
                )

            provider.resetCounters()
            val incReport = incrementalOrchestrator.runBackupNow(nowEpochMs = 1_770_000_100_000L)
            val backupQueries = provider.blobsChildQueryCount.get()
            val backupRowsScanned = provider.blobsChildRowsScanned.get()
            val backupProjection = provider.lastBlobsProjection

            assertEquals(retainedCount, incReport.existingBlobsSkipped)
            assertEquals(1, incReport.newBlobsEncrypted)
            assertEquals(orphanCount, incReport.safResult.prunedBlobCount)
            assertTrue(incReport.driveMirrored)
            assertEquals(retainedCount + 1, incReport.driveBlobsUploaded)
            assertEquals(EXPECTED_PROJECTION, backupProjection)
            assertTrue("Regression: backup blobs/ queries=$backupQueries exceeded 2", backupQueries <= 2)
            assertEquals("Expected single blobs/ child query during backup", 1, backupQueries)
            assertEquals("Expected O(B) scanned rows during backup", 500, backupRowsScanned)

            val restoreStore = InMemorySmsRestoreStore()
            val restoreManager = BackupRestoreManager(restoreStore, logger)
            val archiveUri = incReport.safResult.writtenEntry.uriString

            provider.resetCounters()
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUriString, archiveUri) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
                    blobSource = SafSidecarBlobSource(safStorage, treeUriString),
                )
            val restoreQueries = provider.blobsChildQueryCount.get()
            val restoreRowsScanned = provider.blobsChildRowsScanned.get()

            assertTrue(outcome is RestoreOutcome.Completed)
            val summary = (outcome as RestoreOutcome.Completed).summary
            assertEquals(retainedCount + 1, summary.attachmentsRestored)
            assertEquals(0, summary.missingAttachments)
            val sampleSha = PartPayloadHasher.hashBytes(payloads.getValue(0)).sha256Hex
            assertArrayEquals(payloads.getValue(0), restoreStore.restoredAttachmentBytes(sampleSha))
            assertEquals(EXPECTED_PROJECTION, provider.lastBlobsProjection)
            assertTrue("Regression: restore blobs/ queries=$restoreQueries exceeded 2", restoreQueries <= 2)
            assertEquals("Expected single blobs/ child query during restore", 1, restoreQueries)
            assertEquals("Expected O(B) scanned rows during restore", retainedCount + 1, restoreRowsScanned)
        }

    @Test
    fun midRunExternalDeletion_openAndDeleteRefreshIndexOnceBeforeReportingMissing() {
        val gateway = AndroidDocumentFileTreeGateway(context)
        val shaA = PartPayloadHasher.hashBytes("blob-a".toByteArray()).sha256Hex
        val shaB = PartPayloadHasher.hashBytes("blob-b".toByteArray()).sha256Hex
        gateway.writeBlobStream(treeUriString, shaA) { it.write("cipher-a".toByteArray()) }
        gateway.writeBlobStream(treeUriString, shaB) { it.write("cipher-b".toByteArray()) }

        val index = gateway.openBlobIndex(treeUriString)
        assertTrue(index.contains(shaA))
        assertTrue(index.contains(shaB))

        // Externally delete blob A on disk after index creation
        val blobsDir = File(provider.rootDir, SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)
        assertTrue(File(blobsDir, SidecarBlobCipher.blobFileName(shaA)).delete())

        provider.resetCounters()
        assertThrows(FileNotFoundException::class.java) {
            index.openInputStream(shaA).use { it.readBytes() }
        }
        assertEquals(1, provider.blobsChildQueryCount.get())
        assertFalse(index.contains(shaA))

        // Externally delete blob B on disk before deleteBlob
        assertTrue(File(blobsDir, SidecarBlobCipher.blobFileName(shaB)).delete())
        provider.resetCounters()
        assertFalse(index.deleteBlob(shaB))
        assertEquals(1, provider.blobsChildQueryCount.get())
        assertFalse(index.contains(shaB))
    }

    @Test
    fun midRunSecurityException_openInputStreamRefreshesIndexOnceAndRecovers() {
        val gateway = AndroidDocumentFileTreeGateway(context)
        val sha = PartPayloadHasher.hashBytes("blob-sec".toByteArray()).sha256Hex
        val expectedBytes = "encrypted-bytes-sec".toByteArray()
        gateway.writeBlobStream(treeUriString, sha) { it.write(expectedBytes) }

        val index = gateway.openBlobIndex(treeUriString)
        provider.resetCounters()
        provider.failNextOpenWithSecurityException.set(true)

        val actual = index.openInputStream(sha).use { it.readBytes() }
        assertArrayEquals(expectedBytes, actual)
        assertEquals(1, provider.blobsChildQueryCount.get())
    }

    @Test
    fun writeBlobStream_withoutPersistedWritePermission_throwsSecurityExceptionAndDoesNotCreateBlobsDir() {
        context.contentResolver.releasePersistableUriPermission(
            treeUri,
            SafBackupFolderManager.PERSISTABLE_RW_FLAGS,
        )
        val gateway = AndroidDocumentFileTreeGateway(context)
        val index = gateway.openBlobIndex(treeUriString)
        val sha = PartPayloadHasher.hashBytes("blocked-blob".toByteArray()).sha256Hex

        assertThrows(SecurityException::class.java) {
            index.writeBlobStream(sha) { it.write("nope".toByteArray()) }
        }
        assertFalse(File(provider.rootDir, SidecarBlobCipher.BLOBS_SUBFOLDER_NAME).exists())
    }

    @Test
    fun writeAndDeleteOnScopedIndex_updatesInMemoryMapImmediatelyWithZeroExtraQueries() {
        val gateway = AndroidDocumentFileTreeGateway(context)
        provider.resetCounters()
        val index = gateway.openBlobIndex(treeUriString)
        assertEquals(0, provider.blobsChildQueryCount.get())

        val sha = PartPayloadHasher.hashBytes("fresh-blob".toByteArray()).sha256Hex
        val payload = "encrypted-fresh-blob".toByteArray()
        val written = index.writeBlobStream(sha) { it.write(payload) }

        assertEquals(payload.size.toLong(), written)
        assertTrue(index.contains(sha))
        assertEquals(setOf(sha), index.listBlobs())
        assertArrayEquals(payload, index.openInputStream(sha).use { it.readBytes() })
        assertTrue(index.deleteBlob(sha))
        assertFalse(index.contains(sha))
        assertTrue(index.listBlobs().isEmpty())
        assertEquals(0, provider.blobsChildQueryCount.get())
    }

    @Test
    fun pausedRefreshQuery_readersStayLockFreeAndDuplicateStaleRetriesCoalesceIntoSingleQuery() {
        val gateway = AndroidDocumentFileTreeGateway(context)
        val validSha = PartPayloadHasher.hashBytes("valid-blob".toByteArray()).sha256Hex
        val validPayload = "valid-encrypted-bytes".toByteArray()
        val staleSha1 = PartPayloadHasher.hashBytes("stale-blob-1".toByteArray()).sha256Hex
        val staleSha2 = PartPayloadHasher.hashBytes("stale-blob-2".toByteArray()).sha256Hex
        gateway.writeBlobStream(treeUriString, validSha) { it.write(validPayload) }
        gateway.writeBlobStream(treeUriString, staleSha1) { it.write("stale-1".toByteArray()) }
        gateway.writeBlobStream(treeUriString, staleSha2) { it.write("stale-2".toByteArray()) }

        val index = gateway.openBlobIndex(treeUriString)
        val blobsDir = File(provider.rootDir, SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)
        assertTrue(File(blobsDir, SidecarBlobCipher.blobFileName(staleSha1)).delete())
        assertTrue(File(blobsDir, SidecarBlobCipher.blobFileName(staleSha2)).delete())

        val queryEntered = CountDownLatch(1)
        val releaseQuery = CountDownLatch(1)
        val retry2Coalesced = CountDownLatch(1)
        val androidIndex = index as AndroidSafBlobIndex
        provider.resetCounters()
        provider.onBlobsChildQuery = {
            queryEntered.countDown()
            assertTrue("Timed out waiting to release paused refresh query", releaseQuery.await(10, TimeUnit.SECONDS))
        }
        androidIndex.onCoalescedRefreshJoin = { retry2Coalesced.countDown() }

        val executor = Executors.newFixedThreadPool(3)
        try {
            val retry1 =
                executor.submit<Boolean> {
                    runCatching { index.openInputStream(staleSha1).use { it.readBytes() } }.exceptionOrNull() is FileNotFoundException
                }
            assertTrue("Refresh query did not start in time", queryEntered.await(5, TimeUnit.SECONDS))

            // Second concurrent stale-URI retry should coalesce onto the single in-flight refresh.
            val retry2 =
                executor.submit<Boolean> {
                    runCatching { index.openInputStream(staleSha2).use { it.readBytes() } }.exceptionOrNull() is FileNotFoundException
                }

            // Lock-free readers must complete immediately while the refresh query is paused.
            val readerResult =
                executor.submit<ByteArray> {
                    assertTrue(index.contains(validSha) && validSha in index.listBlobs())
                    index.openInputStream(validSha).use { it.readBytes() }
                }
            assertArrayEquals(validPayload, readerResult.get(3, TimeUnit.SECONDS))

            assertTrue("Second stale retry did not coalesce in time", retry2Coalesced.await(5, TimeUnit.SECONDS))
            releaseQuery.countDown()
            assertTrue(retry1.get(5, TimeUnit.SECONDS) && retry2.get(5, TimeUnit.SECONDS))
            assertEquals("Concurrent stale-URI retries must coalesce into one query", 1, provider.blobsChildQueryCount.get())
            assertTrue(index.contains(validSha) && !index.contains(staleSha1) && !index.contains(staleSha2))
        } finally {
            androidIndex.onCoalescedRefreshJoin = null
            provider.onBlobsChildQuery = null
            releaseQuery.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun listBlobs_returnsIsolatedReadOnlySnapshotDuringDeleteIteration() {
        val gateway = AndroidDocumentFileTreeGateway(context)
        val index = gateway.openBlobIndex(treeUriString)
        val shas = (0 until 25).map { idx -> syntheticBlobSha(idx) }
        for (sha in shas) {
            index.writeBlobStream(sha) { it.write("payload-$sha".toByteArray()) }
        }

        val snapshot = index.listBlobs()
        assertEquals(shas.toSet(), snapshot)

        val visited = mutableListOf<String>()
        for (sha in snapshot) {
            visited.add(sha)
            assertTrue(index.deleteBlob(sha))
        }

        val addedSha = syntheticBlobSha(999)
        index.writeBlobStream(addedSha) { it.write("post-snapshot".toByteArray()) }

        assertEquals(shas.size, visited.size)
        assertEquals(shas.toSet(), snapshot)
        assertEquals(setOf(addedSha), index.listBlobs())
        assertFalse(addedSha in snapshot)
    }

    @Test
    fun pausedRefreshQuery_replaysConcurrentWritesAndDeletesOnSwappedSnapshot() {
        val gateway = AndroidDocumentFileTreeGateway(context)
        val retainedSha = syntheticBlobSha(1)
        val staleSha1 = syntheticBlobSha(2)
        val staleSha2 = syntheticBlobSha(3)
        val deletedDuringRefreshSha = syntheticBlobSha(4)
        val writtenDuringRefreshSha = syntheticBlobSha(5)
        for (sha in listOf(retainedSha, staleSha1, staleSha2, deletedDuringRefreshSha)) {
            gateway.writeBlobStream(treeUriString, sha) { it.write("seed-$sha".toByteArray()) }
        }
        val index = gateway.openBlobIndex(treeUriString) as AndroidSafBlobIndex
        val blobsDir = File(provider.rootDir, SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)
        assertTrue(File(blobsDir, SidecarBlobCipher.blobFileName(staleSha1)).delete())
        assertTrue(File(blobsDir, SidecarBlobCipher.blobFileName(staleSha2)).delete())

        val queryEntered = CountDownLatch(1)
        val releaseQuery = CountDownLatch(1)
        val coalesced = CountDownLatch(1)
        provider.resetCounters()
        provider.onBlobsChildQuery = {
            queryEntered.countDown()
            assertTrue(releaseQuery.await(10, TimeUnit.SECONDS))
        }
        index.onCoalescedRefreshJoin = { coalesced.countDown() }

        val executor = Executors.newFixedThreadPool(4)
        try {
            val staleRead1 = executor.submit<Boolean> { expectNotFound(index, staleSha1) }
            assertTrue(queryEntered.await(5, TimeUnit.SECONDS))
            val staleRead2 = executor.submit<Boolean> { expectNotFound(index, staleSha2) }
            assertTrue(coalesced.await(5, TimeUnit.SECONDS))

            val payload = "written-during-refresh".toByteArray()
            val writeTask = executor.submit<Long> { index.writeBlobStream(writtenDuringRefreshSha) { it.write(payload) } }
            val deleteTask = executor.submit<Boolean> { index.deleteBlob(deletedDuringRefreshSha) }
            assertEquals(payload.size.toLong(), writeTask.get(5, TimeUnit.SECONDS))
            assertTrue(deleteTask.get(5, TimeUnit.SECONDS))
            assertTrue(index.contains(writtenDuringRefreshSha) && !index.contains(deletedDuringRefreshSha))

            releaseQuery.countDown()
            assertTrue(staleRead1.get(5, TimeUnit.SECONDS) && staleRead2.get(5, TimeUnit.SECONDS))
            assertEquals(1, provider.blobsChildQueryCount.get())
            assertEquals(setOf(retainedSha, writtenDuringRefreshSha), index.listBlobs())
            assertArrayEquals(payload, index.openInputStream(writtenDuringRefreshSha).use { it.readBytes() })
        } finally {
            index.onCoalescedRefreshJoin = null
            provider.onBlobsChildQuery = null
            releaseQuery.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun concurrentReadsWritesDeletesAndRefreshes_remainThreadSafeAndConsistent() {
        val gateway = AndroidDocumentFileTreeGateway(context)
        val retainedShas = (0 until 12).map { syntheticBlobSha(100 + it) }
        val deleteShas = (0 until 12).map { syntheticBlobSha(200 + it) }
        val staleShas = (0 until 4).map { syntheticBlobSha(300 + it) }
        val writeShas = (0 until 12).map { syntheticBlobSha(400 + it) }

        for (sha in retainedShas + deleteShas + staleShas) {
            gateway.writeBlobStream(treeUriString, sha) { it.write("seed-$sha".toByteArray()) }
        }
        val index = gateway.openBlobIndex(treeUriString)
        val blobsDir = File(provider.rootDir, SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)
        staleShas.forEach { sha -> assertTrue(File(blobsDir, SidecarBlobCipher.blobFileName(sha)).delete()) }

        runConcurrentIndexWorkload(index, retainedShas, deleteShas, staleShas, writeShas)

        assertEquals((retainedShas + writeShas).toSet(), index.listBlobs())
        for (sha in writeShas) {
            assertArrayEquals("written-$sha".toByteArray(), index.openInputStream(sha).use { it.readBytes() })
        }
    }

    private fun runConcurrentIndexWorkload(
        index: SafBlobIndex,
        retainedShas: List<String>,
        deleteShas: List<String>,
        staleShas: List<String>,
        writeShas: List<String>,
    ) {
        val startBarrier = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(6)
        try {
            val futures = mutableListOf<Future<*>>()
            futures +=
                executor.submit {
                    assertTrue(startBarrier.await(5, TimeUnit.SECONDS))
                    writeShas.forEach { sha -> index.writeBlobStream(sha) { it.write("written-$sha".toByteArray()) } }
                }
            futures +=
                executor.submit {
                    assertTrue(startBarrier.await(5, TimeUnit.SECONDS))
                    deleteShas.forEach { sha -> assertTrue(index.deleteBlob(sha)) }
                }
            repeat(2) {
                futures +=
                    executor.submit {
                        assertTrue(startBarrier.await(5, TimeUnit.SECONDS))
                        repeat(20) { round ->
                            val target = retainedShas[round % retainedShas.size]
                            assertTrue(index.contains(target) && target in index.listBlobs())
                            assertArrayEquals("seed-$target".toByteArray(), index.openInputStream(target).use { it.readBytes() })
                        }
                    }
            }
            staleShas.take(2).forEach { staleSha ->
                futures +=
                    executor.submit {
                        assertTrue(startBarrier.await(5, TimeUnit.SECONDS))
                        assertTrue(expectNotFound(index, staleSha))
                    }
            }
            startBarrier.countDown()
            futures.forEach { it.get(15, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun bulkWriteAndDeleteOverOneThousandBlobs_maintainsExactIndexConsistencyWithZeroExtraQueries() {
        val gateway = AndroidDocumentFileTreeGateway(context)
        provider.resetCounters()
        val index = gateway.openBlobIndex(treeUriString)
        val blobCount = 1_024
        val shas = (0 until blobCount).map { idx -> syntheticBlobSha(idx) }

        for ((idx, sha) in shas.withIndex()) {
            val payload = "bulk-$idx".toByteArray()
            val bytesWritten = index.writeBlobStream(sha) { it.write(payload) }
            assertEquals(payload.size.toLong(), bytesWritten)
        }
        assertEquals(0, provider.blobsChildQueryCount.get())
        assertEquals(blobCount, index.listBlobs().size)
        assertArrayEquals("bulk-0".toByteArray(), index.openInputStream(shas.first()).use { it.readBytes() })
        assertArrayEquals("bulk-${blobCount - 1}".toByteArray(), index.openInputStream(shas.last()).use { it.readBytes() })

        val fullSnapshot = index.listBlobs()
        val firstHalf = shas.take(blobCount / 2)
        val secondHalf = shas.drop(blobCount / 2)
        for (sha in firstHalf) {
            assertTrue(index.deleteBlob(sha))
        }
        assertEquals(blobCount, fullSnapshot.size)
        assertEquals(secondHalf.toSet(), index.listBlobs())
        assertFalse(index.contains(firstHalf.first()))
        assertTrue(index.contains(secondHalf.first()))
        assertEquals(0, provider.blobsChildQueryCount.get())

        for (sha in secondHalf) {
            assertTrue(index.deleteBlob(sha))
        }
        assertTrue(index.listBlobs().isEmpty())
        assertEquals(0, provider.blobsChildQueryCount.get())
    }

    private fun syntheticBlobSha(index: Int): String = String.format(Locale.ROOT, "%064x", index + 1)

    private fun expectNotFound(
        index: SafBlobIndex,
        sha: String,
    ): Boolean = runCatching { index.openInputStream(sha).use { it.readBytes() } }.exceptionOrNull() is FileNotFoundException

    @Suppress("LongParameterList")
    private suspend fun seedInitialBlobsAndOrphans(
        safStorage: SafBackupStorage,
        logger: PrivacySafeLogger,
        passphrase: CharArray,
        recoveryKey: String,
        payloads: Map<Int, ByteArray>,
        retainedCount: Int,
        orphanCount: Int,
    ) {
        val seedOrchestrator =
            createOrchestrator(
                safStorage = safStorage,
                logger = logger,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                driveEnabled = false,
                driveClient = CountingDriveSyncClient(),
                source = createStreamingSource(payloads, 0 until retainedCount),
            )
        val seedReport = seedOrchestrator.runBackupNow(nowEpochMs = 1_770_000_000_000L)
        assertEquals(retainedCount, seedReport.newBlobsEncrypted)

        val orphanBackupId = UUID.randomUUID()
        val seedIndex = safStorage.openBlobIndex(treeUriString)
        for (i in 0 until orphanCount) {
            val orphanBytes = "orphan-blob-$i".toByteArray()
            val sha = PartPayloadHasher.hashBytes(orphanBytes).sha256Hex
            seedIndex.writeBlobStream(sha) { out ->
                SidecarBlobCipher.encryptBlob(
                    plaintextInput = ByteArrayInputStream(orphanBytes),
                    ciphertextOutput = out,
                    expectedSha256Hex = sha,
                    backupId = orphanBackupId,
                )
            }
        }
    }

    @Suppress("LongParameterList")
    private fun createOrchestrator(
        safStorage: SafBackupStorage,
        logger: PrivacySafeLogger,
        passphrase: CharArray,
        recoveryKey: String,
        driveEnabled: Boolean,
        driveClient: DriveSyncClient,
        source: StreamingBackupDataSource,
        keepLastN: Int = 1,
    ): BackupOrchestrator =
        BackupOrchestrator(
            configRepository =
                BenchmarkBackupConfigRepo(
                    treeUriString = treeUriString,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    driveEnabled = driveEnabled,
                    source = source,
                    keepLastN = keepLastN,
                ),
            safStorage = safStorage,
            driveSyncClient = driveClient,
            logger = logger,
            argon2Config = fastArgon2,
        )

    private fun createStreamingSource(
        payloadsByIndex: Map<Int, ByteArray>,
        indices: IntRange,
    ): StreamingBackupDataSource =
        object : StreamingBackupDataSource {
            override val createdAtEpochMs: Long = 1_770_000_000_000L

            override fun smsMessages(): Flow<SmsMessageRecord> =
                flowOf(
                    SmsMessageRecord(
                        address = "+919876543210",
                        timestampEpochMs = 1_769_000_000_000L,
                        body = "Benchmark SMS",
                        isIncoming = true,
                    ),
                )

            override fun mmsMessages(): Flow<MmsMessageBackupSource> =
                indices.asFlow().map { idx ->
                    val bytes = payloadsByIndex.getValue(idx)
                    MmsMessageBackupSource(
                        timestampEpochMs = 1_769_000_000_000L + idx * 1000L,
                        messageBox = 1,
                        messageId = "mms-bench-$idx",
                        subject = "Attachment $idx",
                        addresses = listOf(MmsAddressRecord(type = 137, address = "+919876543210")),
                        parts =
                            listOf(
                                MmsPartBackupSource(
                                    seq = 0,
                                    contentType = "image/jpeg",
                                    fileName = "img_$idx.jpg",
                                    openBinaryStream = { ByteArrayInputStream(bytes) },
                                ),
                            ),
                    )
                }
        }

    @Test
    fun listArchives_projectsMetadataInSingleRootChildQueryWithZeroPerFileQueries() {
        val gateway = AndroidDocumentFileTreeGateway(context)
        val older =
            File(provider.rootDir, "sms-backup-20260101-010000.psmsbak").apply {
                writeBytes(ByteArray(128) { 1 })
                setLastModified(1_767_229_200_000L)
            }
        val tiedA =
            File(provider.rootDir, "sms-backup-20260102-010000-a.psmsbak").apply {
                writeBytes(ByteArray(256) { 2 })
                setLastModified(1_767_315_600_000L)
            }
        val tiedB =
            File(provider.rootDir, "sms-backup-20260102-010000-b.psmsbak").apply {
                writeBytes(ByteArray(512) { 3 })
                setLastModified(1_767_315_600_000L)
            }
        File(provider.rootDir, "ignore-me.txt").writeText("not an archive")
        File(provider.rootDir, "nested.psmsbak").mkdirs()

        provider.resetCounters()
        val archives = gateway.listArchives(treeUriString)

        assertEquals(listOf(tiedB.name, tiedA.name, older.name), archives.map { it.name })
        assertEquals(listOf(512L, 256L, 128L), archives.map { it.sizeBytes })
        assertEquals(
            listOf(1_767_315_600_000L, 1_767_315_600_000L, 1_767_229_200_000L),
            archives.map { it.lastModifiedEpochMs },
        )
        assertEquals(1, provider.rootChildQueryCount.get())
        assertEquals(0, provider.documentQueryCount.get())
        assertEquals(0, provider.blobsChildQueryCount.get())
        assertEquals(AndroidDocumentFileTreeGateway.ARCHIVE_LIST_PROJECTION.toList(), provider.lastRootProjection)
    }

    @Test
    fun deleteArchive_byUriUsesZeroQueriesAndOneDelete_andByNameUsesSingleRootQuery() {
        val gateway = AndroidDocumentFileTreeGateway(context)
        val first = File(provider.rootDir, "sms-backup-1.psmsbak").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val second = File(provider.rootDir, "sms-backup-2.psmsbak").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val listedByName = gateway.listArchives(treeUriString).associateBy { it.name }

        provider.resetCounters()
        val deletedByUri = gateway.deleteArchive(treeUriString, listedByName.getValue(first.name).uriString)
        assertTrue(deletedByUri)
        assertFalse(first.exists())
        assertEquals(0, provider.rootChildQueryCount.get())
        assertEquals(0, provider.documentQueryCount.get())
        assertEquals(1, provider.deleteDocumentCallCount.get())

        provider.resetCounters()
        val deletedByName = gateway.deleteArchive(treeUriString, second.name)
        assertTrue(deletedByName)
        assertFalse(second.exists())
        assertEquals(1, provider.rootChildQueryCount.get())
        assertEquals(0, provider.documentQueryCount.get())
        assertEquals(1, provider.deleteDocumentCallCount.get())
        assertEquals(AndroidDocumentFileTreeGateway.ARCHIVE_NAME_LOOKUP_PROJECTION.toList(), provider.lastRootProjection)

        provider.resetCounters()
        assertFalse(gateway.deleteArchive(treeUriString, "missing-archive.psmsbak"))
        assertFalse(gateway.deleteArchive(treeUriString, listedByName.getValue(first.name).uriString))
        assertEquals(1, provider.rootChildQueryCount.get())
        assertEquals(1, provider.deleteDocumentCallCount.get())
    }

    @Test
    fun deleteArchiveWithSafeBlobPruning_usesBlobIndexForLinearIpcAndZeroBlobQueriesWhenCredentialsMissing() =
        runTest(timeout = 2.minutes) {
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(AndroidDocumentFileTreeGateway(context), logger)
            val passphrase = "single-delete-ipc-passphrase!".toCharArray()
            val recoveryKey = RecoveryKey.generate()
            val keptPayloads = (0..1).associateWith { idx -> "kept-blob-$idx".toByteArray() }
            val allPayloads = keptPayloads + (2..6).associateWith { idx -> "orphan-blob-$idx".toByteArray() }

            val keptArchive = writeRetainedArchive(safStorage, logger, passphrase, recoveryKey, keptPayloads, 0..1, 1_770_000_000_000L)
            val deletedArchive = writeRetainedArchive(safStorage, logger, passphrase, recoveryKey, allPayloads, 0..6, 1_770_000_060_000L)
            val thirdArchive = writeRetainedArchive(safStorage, logger, passphrase, recoveryKey, allPayloads, 0..6, 1_770_000_120_000L)
            assertEquals(7, safStorage.listBlobs(treeUriString).size)

            // 1. Delete with missing credentials -> skips pruning with zero blobs/ queries
            provider.resetCounters()
            val skippedResult = safStorage.deleteArchiveWithSafeBlobPruningSuspend(treeUriString, thirdArchive, null, null)
            assertEquals(0, skippedResult.prunedBlobCount)
            assertTrue(skippedResult.skippedBlobPruningReason != null)
            assertEquals(0, provider.blobsChildQueryCount.get())
            assertEquals(1, provider.deleteDocumentCallCount.get())

            // 2. Delete archive with 5 unreferenced blobs -> 1 blobs/ query + 1 archive delete + 5 blob deletes
            provider.resetCounters()
            val prunedResult =
                safStorage.deleteArchiveWithSafeBlobPruningSuspend(treeUriString, deletedArchive, passphrase.copyOf(), recoveryKey)
            assertEquals(5, prunedResult.prunedBlobCount)
            assertEquals(null, prunedResult.skippedBlobPruningReason)
            assertEquals(listOf(keptArchive.name), prunedResult.remainingArchives.map { it.name })
            assertEquals(1, provider.blobsChildQueryCount.get())
            assertEquals(6, provider.deleteDocumentCallCount.get())
            assertEquals(2, safStorage.listBlobs(treeUriString).size)

            // 3. Delete last remaining archive without credentials -> 1 blobs/ query + 1 archive delete + 2 blob deletes
            provider.resetCounters()
            val lastDeleteResult = safStorage.deleteArchiveWithSafeBlobPruningSuspend(treeUriString, keptArchive, null, null)
            assertTrue(lastDeleteResult.remainingArchives.isEmpty())
            assertEquals(2, lastDeleteResult.prunedBlobCount)
            assertEquals(null, lastDeleteResult.skippedBlobPruningReason)
            assertEquals(1, provider.blobsChildQueryCount.get())
            assertEquals(3, provider.deleteDocumentCallCount.get())
            assertTrue(safStorage.listBlobs(treeUriString).isEmpty())
        }

    @Suppress("LongParameterList")
    private suspend fun writeRetainedArchive(
        safStorage: SafBackupStorage,
        logger: PrivacySafeLogger,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        payloads: Map<Int, ByteArray>,
        indices: IntRange,
        nowEpochMs: Long,
    ) = createOrchestrator(
        safStorage = safStorage,
        logger = logger,
        passphrase = passphrase,
        recoveryKey = recoveryKey.printableCode,
        driveEnabled = false,
        driveClient = CountingDriveSyncClient(),
        source = createStreamingSource(payloads, indices),
        keepLastN = 5,
    ).runBackupNow(nowEpochMs = nowEpochMs).safResult.writtenEntry

    companion object {
        const val TEST_AUTHORITY = "com.mysmsapp.privatesms.test.documents"
        const val ROOT_DOC_ID = "root"
        private val EXPECTED_PROJECTION =
            listOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )
    }
}

private class BenchmarkBackupConfigRepo(
    treeUriString: String,
    private val passphrase: CharArray,
    private val recoveryKey: String,
    driveEnabled: Boolean,
    private val source: StreamingBackupDataSource,
    keepLastN: Int = 1,
) : BackupConfigRepository {
    private var safConfig: SafFolderConfig? =
        SafFolderConfig(
            treeUri = treeUriString,
            displayPath = "Backups",
            providerType = SafProviderType.LOCAL_STORAGE,
            hasPersistedReadWritePermission = true,
        )
    private var driveStatus =
        DriveSyncStatus(
            enabled = driveEnabled,
            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            grantedScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
        )
    private var scheduleConfig = BackupScheduleConfig(keepLastN = keepLastN, wifiOnlyForDriveMirror = false)
    private var accessToken: String? = "test-drive-token"

    override fun getSafFolderConfig(): SafFolderConfig? = safConfig

    override fun updateSafFolderConfig(config: SafFolderConfig?) {
        safConfig = config
    }

    override fun getDriveSyncStatus(): DriveSyncStatus = driveStatus

    override fun updateDriveSyncStatus(status: DriveSyncStatus) {
        driveStatus = status
    }

    override fun getScheduleConfig(): BackupScheduleConfig = scheduleConfig

    override fun updateScheduleConfig(config: BackupScheduleConfig) {
        scheduleConfig = config
    }

    override fun getPassphraseChars(): CharArray = passphrase.copyOf()

    override fun getPrintableRecoveryKey(): String = recoveryKey

    override fun getDriveAccessToken(): String? = accessToken

    override fun updateDriveAccessToken(token: String?) {
        accessToken = token
    }

    override fun isUnmeteredWifiConnected(): Boolean = true

    override fun isNetworkAvailable(): Boolean = true

    override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
        throw UnsupportedOperationException("Use streaming source")

    override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = source
}

private class CountingDriveSyncClient : DriveSyncClient {
    override val isSupportedInFlavor: Boolean = true
    private val uploadedBlobs: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override suspend fun listRemoteBlobs(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): Set<String> = uploadedBlobs.toSet()

    override suspend fun uploadEncryptedBlobStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
        encryptedSizeBytes: Long,
        openBlobStream: () -> InputStream,
    ): DriveUploadOutcome {
        openBlobStream().use { input ->
            val buf = ByteArray(8192)
            while (input.read(buf) >= 0) {
                // Consume stream to verify readability
            }
        }
        uploadedBlobs.add(sha256Hex)
        return DriveUploadOutcome.Success(
            fileId = "drive-blob-$sha256Hex",
            folderId = "folder-blobs",
            rotatedOutCount = 0,
        )
    }

    override suspend fun uploadEncryptedArchiveStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveSizeBytes: Long,
        openArchiveStream: () -> InputStream,
        keepLastN: Int,
    ): DriveUploadOutcome {
        openArchiveStream().use { input ->
            val buf = ByteArray(8192)
            while (input.read(buf) >= 0) {
                // Consume stream
            }
        }
        return DriveUploadOutcome.Success(
            fileId = "drive-archive-$fileName",
            folderId = "folder-1",
            rotatedOutCount = 0,
        )
    }

    override suspend fun pruneUnreferencedBlobs(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        referencedBlobShas: Set<String>,
    ): Int {
        val before = uploadedBlobs.size
        uploadedBlobs.retainAll(referencedBlobShas)
        return before - uploadedBlobs.size
    }
}

class CountingSafDocumentsProvider : ContentProvider() {
    lateinit var rootDir: File

    val blobsChildQueryCount = AtomicInteger(0)
    val blobsChildRowsMaterialized = AtomicInteger(0)
    val blobsChildRowsScanned = AtomicInteger(0)
    val rootChildQueryCount = AtomicInteger(0)
    val documentQueryCount = AtomicInteger(0)
    val deleteDocumentCallCount = AtomicInteger(0)
    val failNextOpenWithSecurityException = AtomicBoolean(false)

    @Volatile
    var lastBlobsProjection: List<String>? = null

    @Volatile
    var lastRootProjection: List<String>? = null

    @Volatile
    var onBlobsChildQuery: (() -> Unit)? = null

    fun resetCounters() {
        blobsChildQueryCount.set(0)
        blobsChildRowsMaterialized.set(0)
        blobsChildRowsScanned.set(0)
        rootChildQueryCount.set(0)
        documentQueryCount.set(0)
        deleteDocumentCallCount.set(0)
        lastBlobsProjection = null
        lastRootProjection = null
        onBlobsChildQuery = null
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val isChildrenQuery = uri.pathSegments.lastOrNull() == "children"
        return if (isChildrenQuery) {
            queryChildDocuments(extractChildParentDocumentId(uri), projection)
        } else {
            queryDocument(DocumentsContract.getDocumentId(uri), projection)
        }
    }

    override fun call(
        method: String,
        arg: String?,
        extras: Bundle?,
    ): Bundle {
        val result = Bundle()
        when (method) {
            "android:createDocument" -> {
                @Suppress("DEPRECATION")
                val parentUri =
                    extras?.getParcelable<Uri>(EXTRA_URI_KEY)
                        ?: throw IllegalArgumentException("Missing parent URI")
                val mimeType = extras.getString(DocumentsContract.Document.COLUMN_MIME_TYPE).orEmpty()
                val displayName = extras.getString(DocumentsContract.Document.COLUMN_DISPLAY_NAME).orEmpty()
                val newDocId = createDocument(DocumentsContract.getDocumentId(parentUri), mimeType, displayName)
                val treeUri =
                    DocumentsContract.buildTreeDocumentUri(
                        parentUri.authority!!,
                        DocumentsContract.getTreeDocumentId(parentUri),
                    )
                result.putParcelable(EXTRA_URI_KEY, DocumentsContract.buildDocumentUriUsingTree(treeUri, newDocId))
            }
            "android:deleteDocument" -> {
                deleteDocumentCallCount.incrementAndGet()
                @Suppress("DEPRECATION")
                val targetUri =
                    extras?.getParcelable<Uri>(EXTRA_URI_KEY)
                        ?: throw IllegalArgumentException("Missing document URI")
                deleteDocument(DocumentsContract.getDocumentId(targetUri))
            }
            else -> throw UnsupportedOperationException("Unsupported DocumentsContract method: $method")
        }
        return result
    }

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor {
        if (failNextOpenWithSecurityException.compareAndSet(true, false)) {
            throw SecurityException("Simulated mid-run URI grant invalidation")
        }
        val documentId = DocumentsContract.getDocumentId(uri)
        val file = resolveFile(documentId)
        val pfdMode = ParcelFileDescriptor.parseMode(mode)
        if (!file.exists() && (pfdMode and ParcelFileDescriptor.MODE_WRITE_ONLY) == 0) {
            throw FileNotFoundException("Document not found: $documentId")
        }
        return ParcelFileDescriptor.open(file, pfdMode)
    }

    override fun getType(uri: Uri): String = AndroidDocumentFileTreeGateway.PSMSBAK_MIME_TYPE

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = throw UnsupportedOperationException()

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException()

    private fun queryDocument(
        documentId: String,
        projection: Array<out String>?,
    ): Cursor {
        documentQueryCount.incrementAndGet()
        val file = resolveFile(documentId)
        val cols = projection ?: DEFAULT_DOC_PROJECTION
        val cursor = MatrixCursor(cols)
        if (file.exists()) {
            addFileRow(cursor, cols, documentId, file)
        }
        return cursor
    }

    private fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
    ): Cursor {
        val parent = resolveFile(parentDocumentId)
        val cols = projection ?: DEFAULT_DOC_PROJECTION
        val cursor = MatrixCursor(cols)
        val isRootDir = parentDocumentId == SafBlobIndexDocumentsProviderRobolectricTest.ROOT_DOC_ID
        val isBlobsDir = parentDocumentId == BLOBS_DOC_ID
        if (isRootDir) {
            rootChildQueryCount.incrementAndGet()
            lastRootProjection = projection?.toList()
        }
        if (isBlobsDir) {
            blobsChildQueryCount.incrementAndGet()
            lastBlobsProjection = projection?.toList()
            onBlobsChildQuery?.invoke()
        }
        val children = parent.listFiles()?.sortedBy { it.name }.orEmpty()
        for (child in children) {
            addFileRow(cursor, cols, toDocumentId(child), child)
        }
        if (isBlobsDir) {
            blobsChildRowsMaterialized.addAndGet(children.size)
            return CountingCursorWrapper(cursor, blobsChildRowsScanned)
        }
        return cursor
    }

    private fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String,
    ): String {
        val parent = resolveFile(parentDocumentId)
        val target = File(parent, displayName)
        val ok =
            if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                target.exists() || target.mkdirs()
            } else {
                target.exists() || target.createNewFile()
            }
        if (!ok) throw FileNotFoundException("Failed to create $displayName")
        return toDocumentId(target)
    }

    private fun deleteDocument(documentId: String) {
        val file = resolveFile(documentId)
        if (!file.exists() || !file.deleteRecursively()) {
            throw FileNotFoundException("Failed to delete $documentId")
        }
    }

    private fun extractChildParentDocumentId(uri: Uri): String {
        val segments = uri.pathSegments
        val docIdx = segments.indexOf("document")
        return if (docIdx >= 0 && docIdx + 1 < segments.size) {
            segments[docIdx + 1]
        } else {
            DocumentsContract.getTreeDocumentId(uri)
        }
    }

    private fun resolveFile(documentId: String): File =
        if (documentId == SafBlobIndexDocumentsProviderRobolectricTest.ROOT_DOC_ID) {
            rootDir
        } else {
            val relative = documentId.removePrefix("${SafBlobIndexDocumentsProviderRobolectricTest.ROOT_DOC_ID}/")
            File(rootDir, relative)
        }

    private fun toDocumentId(file: File): String {
        val rel = file.relativeTo(rootDir).path.replace(File.separatorChar, '/')
        return if (rel.isEmpty()) {
            SafBlobIndexDocumentsProviderRobolectricTest.ROOT_DOC_ID
        } else {
            "${SafBlobIndexDocumentsProviderRobolectricTest.ROOT_DOC_ID}/$rel"
        }
    }

    private fun addFileRow(
        cursor: MatrixCursor,
        cols: Array<out String>,
        docId: String,
        file: File,
    ) {
        val row = cursor.newRow()
        val mime =
            if (file.isDirectory) {
                DocumentsContract.Document.MIME_TYPE_DIR
            } else {
                AndroidDocumentFileTreeGateway.PSMSBAK_MIME_TYPE
            }
        val flags =
            DocumentsContract.Document.FLAG_SUPPORTS_DELETE or
                DocumentsContract.Document.FLAG_SUPPORTS_WRITE or
                if (file.isDirectory) DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE else 0
        for (col in cols) {
            when (col) {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID -> row.add(docId)
                DocumentsContract.Document.COLUMN_DISPLAY_NAME -> row.add(file.name)
                DocumentsContract.Document.COLUMN_MIME_TYPE -> row.add(mime)
                DocumentsContract.Document.COLUMN_SIZE -> row.add(file.length())
                DocumentsContract.Document.COLUMN_LAST_MODIFIED -> row.add(file.lastModified())
                DocumentsContract.Document.COLUMN_FLAGS -> row.add(flags)
                else -> row.add(null)
            }
        }
    }

    companion object {
        private const val EXTRA_URI_KEY = "uri"
        private const val BLOBS_DOC_ID =
            "${SafBlobIndexDocumentsProviderRobolectricTest.ROOT_DOC_ID}/${SidecarBlobCipher.BLOBS_SUBFOLDER_NAME}"
        private val DEFAULT_DOC_PROJECTION =
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                DocumentsContract.Document.COLUMN_FLAGS,
            )
    }
}

private class CountingCursorWrapper(
    cursor: Cursor,
    private val rowsScannedCounter: AtomicInteger,
) : CursorWrapper(cursor) {
    override fun moveToNext(): Boolean {
        val moved = super.moveToNext()
        if (moved) {
            rowsScannedCounter.incrementAndGet()
        }
        return moved
    }
}
