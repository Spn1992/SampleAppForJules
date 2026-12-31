package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex
import com.mysmsapp.privatesms.feature.backup.saf.SafTreeGateway
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.SidecarBlobEncryptCoordinator
import com.mysmsapp.privatesms.feature.backup.worker.SidecarBlobStagingConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis

class WaveN1292SidecarBlobPipelineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AWaveN1292Pipeline"

    @Test
    @Suppress("LongMethod")
    fun orderedNdjsonEmission_standardAndVaultMms_identicalOrderAcrossConcurrency1And4() =
        runBlocking(Dispatchers.IO) {
            val dir1 = tempFolder.newFolder("ordered_c1")
            val dir4 = tempFolder.newFolder("ordered_c4")
            val passphrase = "ordered-ndjson-pass".toCharArray()
            val recoveryKey = RecoveryKey.generate()
            val nowMs = 1_767_225_600_000L

            val standardMms =
                (0 until 8).map { msgIdx ->
                    MmsMessageBackupSource(
                        timestampEpochMs = nowMs + msgIdx * 1_000L,
                        messageBox = 1,
                        messageId = "std-mms-$msgIdx",
                        subject = "Subject $msgIdx",
                        addresses = listOf(MmsAddressRecord(type = 137, address = "+1555000100$msgIdx")),
                        parts =
                            listOf(
                                MmsPartBackupSource(
                                    seq = 0,
                                    contentType = "text/plain",
                                    inlineText = "Text for MMS $msgIdx",
                                    openBinaryStream = null,
                                ),
                                MmsPartBackupSource(
                                    seq = 1,
                                    contentType = "image/jpeg",
                                    fileName = "photo_${msgIdx}_a.jpg",
                                    openBinaryStream = {
                                        // Invert latency so later messages finish faster than earlier messages.
                                        Thread.sleep(((8 - msgIdx) * 8L).coerceAtLeast(1L))
                                        ByteArrayInputStream("std-payload-$msgIdx-a".encodeToByteArray())
                                    },
                                ),
                                MmsPartBackupSource(
                                    seq = 2,
                                    contentType = "image/png",
                                    fileName = "photo_${msgIdx}_b.png",
                                    openBinaryStream = {
                                        Thread.sleep(((8 - msgIdx) * 5L).coerceAtLeast(1L))
                                        ByteArrayInputStream("std-payload-$msgIdx-b".encodeToByteArray())
                                    },
                                ),
                            ),
                        providerMessageId = 100L + msgIdx,
                        threadId = 10L + msgIdx,
                    )
                }

            val vaultMms =
                (0 until 6).map { msgIdx ->
                    val knownBytes = "vault-known-$msgIdx".encodeToByteArray()
                    val knownSha = sha256Hex(knownBytes)
                    VaultTrashMmsBackupSource(
                        originalMessageMetaId = 500L + msgIdx,
                        threadId = 50L + msgIdx,
                        address = "+1555000200$msgIdx",
                        storageState = MessageStorageState.VAULT_OWNED.name,
                        timestampMillis = nowMs + msgIdx * 1_000L,
                        isRead = true,
                        createdAtMillis = nowMs + msgIdx * 1_000L,
                        updatedAtMillis = nowMs + msgIdx * 1_000L,
                        pdu =
                            ArchivedMmsPduRecord(
                                originalPduId = 600L + msgIdx,
                                originalThreadId = 50L + msgIdx,
                                msgBox = 1,
                                dateSeconds = (nowMs + msgIdx * 1_000L) / 1_000L,
                                messageIdHeader = "vault-mms-$msgIdx",
                                subject = "Vault $msgIdx",
                            ),
                        addresses = listOf(ArchivedMmsAddrRecord(seqOrder = 0, address = "+1555000200$msgIdx", addrType = 137)),
                        parts =
                            listOf(
                                VaultTrashMmsPartBackupSource(
                                    seqOrder = 0,
                                    seq = 0,
                                    contentType = "image/jpeg",
                                    fileName = "vault_${msgIdx}_known.jpg",
                                    expectedPlaintextSha256 = knownSha,
                                    expectedPlaintextByteSize = knownBytes.size.toLong(),
                                    openBinaryStream = {
                                        Thread.sleep(((6 - msgIdx) * 8L).coerceAtLeast(1L))
                                        ByteArrayInputStream(knownBytes)
                                    },
                                ),
                                VaultTrashMmsPartBackupSource(
                                    seqOrder = 1,
                                    seq = 1,
                                    contentType = "image/png",
                                    fileName = "vault_${msgIdx}_unknown.png",
                                    expectedPlaintextSha256 = null,
                                    expectedPlaintextByteSize = null,
                                    openBinaryStream = {
                                        Thread.sleep(((6 - msgIdx) * 6L).coerceAtLeast(1L))
                                        ByteArrayInputStream("vault-unknown-$msgIdx".encodeToByteArray())
                                    },
                                ),
                            ),
                    )
                }

            val run1 = runOrchestratorBackup(dir1, passphrase, recoveryKey, nowMs, standardMms, vaultMms, concurrency = 1)
            val run4 = runOrchestratorBackup(dir4, passphrase, recoveryKey, nowMs, standardMms, vaultMms, concurrency = 4)

            assertEquals(run1.report.newBlobsEncrypted, run4.report.newBlobsEncrypted)
            assertEquals(run1.report.existingBlobsSkipped, run4.report.existingBlobsSkipped)
            assertEquals(8 * 2 + 6 * 2, run4.report.newBlobsEncrypted)

            val records1 = readArchiveRecords(run1.gateway, run1.report.safResult.writtenEntry.uriString, recoveryKey)
            val records4 = readArchiveRecords(run4.gateway, run4.report.safResult.writtenEntry.uriString, recoveryKey)

            val mms1 = records1.filterIsInstance<NdjsonArchiveRecord.Mms>().map { it.record }
            val mms4 = records4.filterIsInstance<NdjsonArchiveRecord.Mms>().map { it.record }
            assertEquals("Standard MMS NDJSON records and part lists must match in exact order", mms1, mms4)

            val vault1 = records1.filterIsInstance<NdjsonArchiveRecord.VaultTrashMms>().map { it.record }
            val vault4 = records4.filterIsInstance<NdjsonArchiveRecord.VaultTrashMms>().map { it.record }
            assertEquals("Vault/trash MMS NDJSON records and part lists must match in exact order", vault1, vault4)

            // Both archives must pass full verification.
            assertEquals(28, run1.storage.verifyLatestBackupSuspend(treeUri, passphrase, recoveryKey).verifiedBlobCount)
            assertEquals(28, run4.storage.verifyLatestBackupSuspend(treeUri, passphrase, recoveryKey).verifiedBlobCount)
        }

    @Test
    @Suppress("LongMethod")
    fun duplicateDigestCoalescing_writesEachUniqueNewBlobOnceWithAccurateCounts() =
        runBlocking(Dispatchers.IO) {
            val dir = tempFolder.newFolder("dedup_coalesce")
            val passphrase = "dedup-coalesce-pass".toCharArray()
            val recoveryKey = RecoveryKey.generate()
            val baseGateway = DirectoryBackedSafTreeGateway(dir).apply { grantPersistablePermission(treeUri) }

            val existingPayload = "already-on-disk-blob".encodeToByteArray()
            val dupPayloadA = "duplicate-payload-alpha".encodeToByteArray()
            val dupPayloadB = "duplicate-payload-beta".encodeToByteArray()

            // Seed one prior backup containing existingPayload so incremental reuse is also exercised.
            val seedMms =
                listOf(
                    MmsMessageBackupSource(
                        timestampEpochMs = 1_767_225_500_000L,
                        messageBox = 1,
                        messageId = "seed-mms",
                        addresses = listOf(MmsAddressRecord(type = 137, address = "+15550000000")),
                        parts =
                            listOf(
                                MmsPartBackupSource(
                                    seq = 0,
                                    contentType = "image/jpeg",
                                    openBinaryStream = { ByteArrayInputStream(existingPayload) },
                                ),
                            ),
                    ),
                )
            runOrchestratorBackup(
                dir = dir,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                nowMs = 1_767_225_500_000L,
                standardMms = seedMms,
                vaultMms = emptyList(),
                concurrency = 4,
                customGateway = baseGateway,
            )

            // Now run a concurrent backup where 8 standard MMS and 4 vault MMS all reference the same 2 new digests + 1 existing digest.
            val writeCalls = AtomicInteger(0)
            val trackingGateway =
                object : SafTreeGateway by baseGateway {
                    override fun openBlobIndex(treeUri: String): SafBlobIndex = super.openBlobIndex(treeUri)

                    override fun writeBlobStream(
                        treeUri: String,
                        sha256Hex: String,
                        writer: (OutputStream) -> Unit,
                    ): Long {
                        writeCalls.incrementAndGet()
                        Thread.sleep(25L)
                        return baseGateway.writeBlobStream(treeUri, sha256Hex, writer)
                    }
                }
            val dupASha = sha256Hex(dupPayloadA)
            val standardMms =
                (0 until 8).map { idx ->
                    val payload =
                        when (idx % 3) {
                            0 -> dupPayloadA
                            1 -> dupPayloadB
                            else -> existingPayload
                        }
                    MmsMessageBackupSource(
                        timestampEpochMs = 1_767_225_600_000L + idx * 1_000L,
                        messageBox = 1,
                        messageId = "dup-std-$idx",
                        addresses = listOf(MmsAddressRecord(type = 137, address = "+1555000300$idx")),
                        parts =
                            listOf(
                                MmsPartBackupSource(
                                    seq = 0,
                                    contentType = "image/jpeg",
                                    openBinaryStream = { ByteArrayInputStream(payload) },
                                ),
                            ),
                    )
                }
            val vaultMms =
                (0 until 4).map { idx ->
                    VaultTrashMmsBackupSource(
                        originalMessageMetaId = 900L + idx,
                        threadId = 90L + idx,
                        address = "+1555000400$idx",
                        storageState = MessageStorageState.VAULT_OWNED.name,
                        timestampMillis = 1_767_225_600_000L + idx * 1_000L,
                        isRead = true,
                        createdAtMillis = 1_767_225_600_000L + idx * 1_000L,
                        updatedAtMillis = 1_767_225_600_000L + idx * 1_000L,
                        pdu =
                            ArchivedMmsPduRecord(
                                originalPduId = 950L + idx,
                                originalThreadId = 90L + idx,
                                msgBox = 1,
                                dateSeconds = 1_767_225_600L + idx,
                                messageIdHeader = "dup-vault-$idx",
                            ),
                        addresses = listOf(ArchivedMmsAddrRecord(seqOrder = 0, address = "+1555000400$idx", addrType = 137)),
                        parts =
                            listOf(
                                VaultTrashMmsPartBackupSource(
                                    seqOrder = 0,
                                    seq = 0,
                                    contentType = "image/jpeg",
                                    expectedPlaintextSha256 = dupASha,
                                    expectedPlaintextByteSize = dupPayloadA.size.toLong(),
                                    openBinaryStream = { ByteArrayInputStream(dupPayloadA) },
                                ),
                            ),
                    )
                }

            val run =
                runOrchestratorBackup(
                    dir = dir,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    nowMs = 1_767_225_650_000L,
                    standardMms = standardMms,
                    vaultMms = vaultMms,
                    concurrency = 4,
                    customGateway = trackingGateway,
                )

            assertEquals("Each unique new digest must be written to SAF exactly once", 2, writeCalls.get())
            assertEquals(2, run.report.newBlobsEncrypted)
            assertEquals(1, run.report.existingBlobsSkipped)

            val records = readArchiveRecords(baseGateway, run.report.safResult.writtenEntry.uriString, recoveryKey)
            val blobRefs = records.filterIsInstance<NdjsonArchiveRecord.BlobRef>()
            assertEquals(3, blobRefs.size)
            assertEquals(3, run.storage.verifyLatestBackupSuspend(treeUri, passphrase, recoveryKey).verifiedBlobCount)
        }

    @Test
    @Suppress("LongMethod")
    fun failFastCancellation_closesAllPlaintextStreamsAndCleansStagedTempFiles() =
        runBlocking(Dispatchers.IO) {
            val dir = tempFolder.newFolder("fail_fast_streams")
            val passphrase = "fail-fast-streams-pass".toCharArray()
            val recoveryKey = RecoveryKey.generate()
            val openedStreams = AtomicInteger(0)
            val closedStreams = AtomicInteger(0)

            val standardMms =
                (0 until 10).map { idx ->
                    MmsMessageBackupSource(
                        timestampEpochMs = 1_767_225_600_000L + idx * 1_000L,
                        messageBox = 1,
                        messageId = "fail-mms-$idx",
                        addresses = listOf(MmsAddressRecord(type = 137, address = "+1555000500$idx")),
                        parts =
                            listOf(
                                MmsPartBackupSource(
                                    seq = 0,
                                    contentType = "image/jpeg",
                                    openBinaryStream = {
                                        openedStreams.incrementAndGet()
                                        val delegate = ByteArrayInputStream("fail-payload-$idx".encodeToByteArray())
                                        object : FilterInputStream(delegate) {
                                            private var closed = false

                                            override fun read(
                                                b: ByteArray,
                                                off: Int,
                                                len: Int,
                                            ): Int {
                                                if (idx == 2) {
                                                    throw IOException("Simulated fatal attachment read error")
                                                }
                                                Thread.sleep(40L)
                                                return super.read(b, off, len)
                                            }

                                            override fun close() {
                                                if (!closed) {
                                                    closed = true
                                                    closedStreams.incrementAndGet()
                                                }
                                                super.close()
                                            }
                                        }
                                    },
                                ),
                            ),
                    )
                }

            try {
                runOrchestratorBackup(
                    dir = dir,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    nowMs = 1_767_225_600_000L,
                    standardMms = standardMms,
                    vaultMms = emptyList(),
                    concurrency = 4,
                )
                fail("Expected IOException from failing attachment stream")
            } catch (_: IOException) {
                // Expected fail-fast propagation
            }

            assertEquals(
                "Every opened plaintext InputStream must be closed in finally on fail-fast cancellation",
                openedStreams.get(),
                closedStreams.get(),
            )

            // Also verify staged temp files are cleaned up when SAF writeBlobStream fails.
            val stagingDir = tempFolder.newFolder("staged_cleanup")
            val failingSafDir = tempFolder.newFolder("failing_saf_write")
            val baseGateway = DirectoryBackedSafTreeGateway(failingSafDir).apply { grantPersistablePermission(treeUri) }
            val failingWriteGateway =
                object : SafTreeGateway by baseGateway {
                    override fun openBlobIndex(treeUri: String): SafBlobIndex = super.openBlobIndex(treeUri)

                    override fun writeBlobStream(
                        treeUri: String,
                        sha256Hex: String,
                        writer: (OutputStream) -> Unit,
                    ): Long = throw IOException("Simulated SAF write failure")
                }
            val coordinator =
                SidecarBlobEncryptCoordinator(
                    blobIndex = failingWriteGateway.openBlobIndex(treeUri),
                    existingBlobRefs = emptyMap(),
                    referencedBlobTable = LinkedHashMap(),
                    backupId = UUID.randomUUID(),
                    maxConcurrency = 4,
                    stagingConfig =
                        SidecarBlobStagingConfig(
                            inMemoryStageLimitBytes = 64,
                            stagingDirectory = stagingDir,
                        ),
                )
            try {
                coordinator.hashAndEnsureSidecarBlobEncryptedSuspend(
                    contentType = "image/jpeg",
                    openPlaintextStream = { ByteArrayInputStream(ByteArray(256) { it.toByte() }) },
                )
                fail("Expected IOException from failing SAF writeBlobStream")
            } catch (_: IOException) {
                // Expected
            }
            val leftoverTempFiles =
                stagingDir
                    .listFiles()
                    ?.filter { it.name.startsWith(SidecarBlobCipher.STAGE_TEMP_FILE_PREFIX) }
                    .orEmpty()
            assertTrue("Expected zero leftover staged temp files, found=$leftoverTempFiles", leftoverTempFiles.isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun benchmark_parallelSidecarBlobPipeline_fasterThanConcurrencyOne() =
        runBlocking(Dispatchers.IO) {
            val dir1 = tempFolder.newFolder("pipeline_bench_c1")
            val dir4 = tempFolder.newFolder("pipeline_bench_c4")
            val passphrase = "pipeline-bench-pass".toCharArray()
            val recoveryKey = RecoveryKey.generate()
            val nowMs = 1_767_225_600_000L

            val standardMms =
                (0 until 12).map { idx ->
                    MmsMessageBackupSource(
                        timestampEpochMs = nowMs + idx * 1_000L,
                        messageBox = 1,
                        messageId = "bench-std-$idx",
                        addresses = listOf(MmsAddressRecord(type = 137, address = "+1555000600$idx")),
                        parts =
                            listOf(
                                MmsPartBackupSource(
                                    seq = 0,
                                    contentType = "image/jpeg",
                                    openBinaryStream = {
                                        ByteArrayInputStream("bench-std-blob-$idx".encodeToByteArray())
                                    },
                                ),
                            ),
                    )
                }
            val vaultMms =
                (0 until 8).map { idx ->
                    val bytes = "bench-vault-blob-$idx".encodeToByteArray()
                    VaultTrashMmsBackupSource(
                        originalMessageMetaId = 1_000L + idx,
                        threadId = 100L + idx,
                        address = "+1555000700$idx",
                        storageState = MessageStorageState.VAULT_OWNED.name,
                        timestampMillis = nowMs + idx * 1_000L,
                        isRead = true,
                        createdAtMillis = nowMs + idx * 1_000L,
                        updatedAtMillis = nowMs + idx * 1_000L,
                        pdu =
                            ArchivedMmsPduRecord(
                                originalPduId = 1_100L + idx,
                                originalThreadId = 100L + idx,
                                msgBox = 1,
                                dateSeconds = (nowMs + idx * 1_000L) / 1_000L,
                                messageIdHeader = "bench-vault-$idx",
                            ),
                        addresses = listOf(ArchivedMmsAddrRecord(seqOrder = 0, address = "+1555000700$idx", addrType = 137)),
                        parts =
                            listOf(
                                VaultTrashMmsPartBackupSource(
                                    seqOrder = 0,
                                    seq = 0,
                                    contentType = "image/jpeg",
                                    expectedPlaintextSha256 = sha256Hex(bytes),
                                    expectedPlaintextByteSize = bytes.size.toLong(),
                                    openBinaryStream = { ByteArrayInputStream(bytes) },
                                ),
                            ),
                    )
                }

            val simulatedWriteLatencyMs = 25L
            val base1 = DirectoryBackedSafTreeGateway(dir1).apply { grantPersistablePermission(treeUri) }
            val delayed1 = delayedWriteGateway(base1, simulatedWriteLatencyMs)
            val base4 = DirectoryBackedSafTreeGateway(dir4).apply { grantPersistablePermission(treeUri) }
            val delayed4 = delayedWriteGateway(base4, simulatedWriteLatencyMs)

            lateinit var run1: OrchestratorRunResult
            val serialMs =
                measureTimeMillis {
                    run1 =
                        runOrchestratorBackup(
                            dir = dir1,
                            passphrase = passphrase,
                            recoveryKey = recoveryKey,
                            nowMs = nowMs,
                            standardMms = standardMms,
                            vaultMms = vaultMms,
                            concurrency = 1,
                            customGateway = delayed1,
                        )
                }
            lateinit var run4: OrchestratorRunResult
            val parallelMs =
                measureTimeMillis {
                    run4 =
                        runOrchestratorBackup(
                            dir = dir4,
                            passphrase = passphrase,
                            recoveryKey = recoveryKey,
                            nowMs = nowMs,
                            standardMms = standardMms,
                            vaultMms = vaultMms,
                            concurrency = 4,
                            customGateway = delayed4,
                        )
                }

            assertEquals(20, run1.report.newBlobsEncrypted)
            assertEquals(20, run4.report.newBlobsEncrypted)
            assertEquals(0, run4.report.existingBlobsSkipped)
            assertTrue(
                "Expected parallel sidecar pipeline (${parallelMs}ms) to beat serial baseline (${serialMs}ms)",
                parallelMs < (serialMs * 0.70).toLong(),
            )
        }

    private fun delayedWriteGateway(
        delegate: SafTreeGateway,
        delayMs: Long,
    ): SafTreeGateway =
        object : SafTreeGateway by delegate {
            override fun openBlobIndex(treeUri: String): SafBlobIndex = super.openBlobIndex(treeUri)

            override fun writeBlobStream(
                treeUri: String,
                sha256Hex: String,
                writer: (OutputStream) -> Unit,
            ): Long {
                Thread.sleep(delayMs)
                return delegate.writeBlobStream(treeUri, sha256Hex, writer)
            }
        }

    private data class OrchestratorRunResult(
        val gateway: SafTreeGateway,
        val storage: SafBackupStorage,
        val report: com.mysmsapp.privatesms.feature.backup.worker.BackupExecutionReport,
    )

    @Suppress("LongParameterList")
    private suspend fun runOrchestratorBackup(
        dir: File,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        nowMs: Long,
        standardMms: List<MmsMessageBackupSource>,
        vaultMms: List<VaultTrashMmsBackupSource>,
        concurrency: Int,
        customGateway: SafTreeGateway? = null,
    ): OrchestratorRunResult {
        val gateway =
            customGateway ?: DirectoryBackedSafTreeGateway(dir).apply { grantPersistablePermission(treeUri) }
        val logger = PrivacySafeLogger()
        val storage = SafBackupStorage(gateway, logger, maxConcurrentSafOperations = concurrency)
        val source =
            object : StreamingBackupDataSource {
                override val createdAtEpochMs: Long = nowMs

                override fun smsMessages(): Flow<SmsMessageRecord> = emptyFlow()

                override fun mmsMessages(): Flow<MmsMessageBackupSource> = standardMms.asFlow()

                override fun vaultTrashMmsMessages(): Flow<VaultTrashMmsBackupSource> = vaultMms.asFlow()
            }
        val repo =
            PipelineTestConfigRepository(
                safFolderConfig =
                    SafFolderConfig(
                        treeUri = treeUri,
                        displayPath = "Backups",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
                scheduleConfig = BackupScheduleConfig(keepLastN = 5, wifiOnlyForDriveMirror = true),
                passphrase = passphrase,
                recoveryKey = recoveryKey.printableCode,
                dataSource = source,
            )
        val orchestrator =
            BackupOrchestrator(
                configRepository = repo,
                safStorage = storage,
                driveSyncClient = NoOpPipelineDriveClient,
                logger = logger,
                argon2Config = fastArgon2,
                maxConcurrentLocalSidecarBlobs = concurrency,
            )
        val report = orchestrator.runBackupNow(nowEpochMs = nowMs)
        return OrchestratorRunResult(gateway = gateway, storage = storage, report = report)
    }

    private fun readArchiveRecords(
        gateway: SafTreeGateway,
        archiveUri: String,
        recoveryKey: RecoveryKey,
    ): List<NdjsonArchiveRecord> {
        val records = ArrayList<NdjsonArchiveRecord>()
        gateway.openArchiveInputStream(treeUri, archiveUri).use { raw ->
            StreamingBackupEngine().readAuthenticatedStream(
                encryptedInputStream = raw,
                credential = BackupUnlockCredential.PrintableRecoveryKey(recoveryKey),
            ) { decrypted, _ ->
                BackupArchiveNdjsonCodec.forEachRecord(decrypted) { record ->
                    records.add(record)
                }
            }
        }
        return records
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private object NoOpPipelineDriveClient : DriveSyncClient {
        override val isSupportedInFlavor: Boolean = false

        override suspend fun uploadEncryptedArchiveStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            fileName: String,
            archiveSizeBytes: Long,
            openArchiveStream: () -> InputStream,
            keepLastN: Int,
        ): DriveUploadOutcome = DriveUploadOutcome.Success("unused", "unused", 0)

        override suspend fun listRemoteBlobs(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
        ): Set<String> = emptySet()

        override suspend fun blobExists(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            sha256Hex: String,
        ): Boolean = false

        override suspend fun uploadEncryptedBlobStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            sha256Hex: String,
            encryptedSizeBytes: Long,
            openBlobStream: () -> InputStream,
        ): DriveUploadOutcome = DriveUploadOutcome.Success("unused", "unused", 0)

        override suspend fun pruneUnreferencedBlobs(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            referencedBlobShas: Set<String>,
        ): Int = 0
    }

    private class PipelineTestConfigRepository(
        private var safFolderConfig: SafFolderConfig?,
        private var scheduleConfig: BackupScheduleConfig,
        private val passphrase: CharArray,
        private val recoveryKey: String,
        private val dataSource: StreamingBackupDataSource,
    ) : BackupConfigRepository {
        private var driveSyncStatus = DriveSyncStatus()

        override fun getSafFolderConfig(): SafFolderConfig? = safFolderConfig

        override fun updateSafFolderConfig(config: SafFolderConfig?) {
            safFolderConfig = config
        }

        override fun getDriveSyncStatus(): DriveSyncStatus = driveSyncStatus

        override fun updateDriveSyncStatus(status: DriveSyncStatus) {
            driveSyncStatus = status
        }

        override fun getScheduleConfig(): BackupScheduleConfig = scheduleConfig

        override fun updateScheduleConfig(config: BackupScheduleConfig) {
            scheduleConfig = config
        }

        override fun getPassphraseChars(): CharArray = passphrase.copyOf()

        override fun getPrintableRecoveryKey(): String = recoveryKey

        override fun getDriveAccessToken(): String? = null

        override fun updateDriveAccessToken(token: String?) = Unit

        override fun isUnmeteredWifiConnected(): Boolean = false

        override fun isNetworkAvailable(): Boolean = false

        override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
            BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

        override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = dataSource
    }
}
