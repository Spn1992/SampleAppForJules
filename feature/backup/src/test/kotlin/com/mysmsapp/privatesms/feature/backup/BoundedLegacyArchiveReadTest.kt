package com.mysmsapp.privatesms.feature.backup

import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.subtle.AesGcmJce
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupKeyDerivation
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KdfAlgorithm
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.PsmsbakHeader
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.Slot1KdfAlgorithm
import com.mysmsapp.privatesms.core.security.Slot1KdfSpec
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafTreeGateway
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveStreamOpener
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class BoundedLegacyArchiveReadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun readBytesBounded_returnsAllBytes_upToExactLimit_andRejectsOverflow() {
        val exact = ByteArray(128 * 1024) { idx -> (idx % 251).toByte() }
        val readExact = ByteArrayInputStream(exact).readBytesBounded(maxBytes = exact.size)
        assertArrayEquals(exact, readExact)

        val overflow = ByteArray(exact.size + 1) { idx -> (idx % 251).toByte() }
        try {
            ByteArrayInputStream(overflow).readBytesBounded(maxBytes = exact.size)
            fail("Expected IOException when stream exceeds maxBytes")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("exceeds maximum legacy size"))
        }
    }

    @Test
    fun readBytesBounded_handlesZeroLimitAndEmptyStream() {
        assertArrayEquals(ByteArray(0), ByteArrayInputStream(ByteArray(0)).readBytesBounded(maxBytes = 0))
        try {
            ByteArrayInputStream(byteArrayOf(1)).readBytesBounded(maxBytes = 0)
            fail("Expected IOException when stream exceeds zero maxBytes")
        } catch (_: IOException) {
            // Expected
        }
    }

    @Test
    fun restoreFromStream_oversizedLegacyPsmsbak1_throwsIoExceptionWithoutOom() {
        val manager =
            BackupRestoreManager(
                store = InMemorySmsRestoreStore(),
                logger = PrivacySafeLogger(),
            )
        val streamSizeBytes = 128L * 1024L * 1024L

        try {
            kotlinx.coroutines.runBlocking {
                manager.restoreFromArchiveStream(
                    openArchiveStream = { SyntheticOversizedLegacyStream(streamSizeBytes) },
                    credential = BackupUnlockCredential.Passphrase("inert-test-passphrase".toCharArray()),
                )
            }
            fail("Expected IOException for oversized legacy PSMSBAK1 stream")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("exceeds maximum legacy size"))
        }
    }

    @Test
    fun restoreFromStream_validLegacyPsmsbak1AndStreamingPsmsbk01_stillRestore() =
        runTest {
            val passphrase = "valid-restore-passphrase"
            val legacySms = SmsMessageRecord("+15550001111", 1_765_000_000_000L, "Legacy archive body")
            val legacyBytes =
                TestHelpers.buildLegacyPsmsbak1Bytes(
                    payload = BackupPayload(createdAtEpochMs = 1_765_000_000_000L, messages = listOf(legacySms)),
                    passphrase = passphrase.toCharArray(),
                )
            val legacyStore = InMemorySmsRestoreStore()
            val manager = BackupRestoreManager(store = legacyStore, logger = PrivacySafeLogger())

            val legacyOutcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(legacyBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.toCharArray()),
                )
            assertTrue(legacyOutcome is RestoreOutcome.Completed)
            assertEquals("Legacy archive body", legacyStore.currentMessages().single().body)

            val streamingSms = SmsMessageRecord("+15550002222", 1_765_000_100_000L, "Streaming archive body")
            val streamingBytes = TestHelpers.buildStreamingPsmsbk01Bytes(tempFolder.newFile("s.psmsbak"), streamingSms, passphrase)
            val streamingStore = InMemorySmsRestoreStore()
            val streamingManager = BackupRestoreManager(store = streamingStore, logger = PrivacySafeLogger())

            val streamingOutcome =
                streamingManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(streamingBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.toCharArray()),
                )
            assertTrue(streamingOutcome is RestoreOutcome.Completed)
            assertEquals("Streaming archive body", streamingStore.currentMessages().single().body)
        }

    @Test
    fun safBackupStorage_markAndSweepSidecarBlobs_abortsSafelyOnOversizedLegacyArchive() {
        val safRoot = tempFolder.newFolder("saf_gc_oversized")
        val delegate = DirectoryBackedSafTreeGateway(safRoot)
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
        delegate.grantPersistablePermission(treeUri)

        val orphanBlobSha = "a".repeat(64)
        delegate.writeBlobStream(treeUri, orphanBlobSha) { out -> out.write("encrypted-blob-data".toByteArray()) }

        val oversizedLegacyName = "sms-backup-20260101-000000-1700000000000.psmsbak"
        val oversizedLegacyUri = "content://saf/oversized-legacy.psmsbak"
        val gateway =
            OversizedLegacyInjectingGateway(
                delegate = delegate,
                oversizedEntry =
                    SafArchiveEntry(
                        name = oversizedLegacyName,
                        uriString = oversizedLegacyUri,
                        sizeBytes = 128L * 1024L * 1024L,
                        lastModifiedEpochMs = 1_700_000_000_000L,
                    ),
            )
        val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
        val result =
            kotlinx.coroutines.runBlocking {
                storage.writeStreamVerifyAndRotateSuspend(
                    treeUri = treeUri,
                    passphrase = "gc-test-passphrase".toCharArray(),
                    recoveryKey = RecoveryKey.generate(),
                    argon2Config = TestHelpers.fastArgon2Config,
                    keepLastN = 5,
                    nowEpochMs = 1_765_100_000_000L,
                    writePlaintextNdjson = { out ->
                        val writer = BackupArchiveNdjsonCodec.openWriter(out)
                        writer.writeRecord(
                            NdjsonArchiveRecord.Header(
                                backupId = UUID.randomUUID().toString(),
                                createdAtEpochMs = 1_765_100_000_000L,
                            ),
                        )
                        writer.flush()
                    },
                )
            }

        assertEquals(0, result.prunedBlobCount)
        assertNull(result.confirmedReferencedBlobShas)
        assertTrue("Orphan blob must not be deleted when retained legacy archive exceeds cap", delegate.blobExists(treeUri, orphanBlobSha))
    }

    @Test
    fun safTreeGateway_readArchive_throwsIoExceptionOnOversizedStream() {
        val delegate = DirectoryBackedSafTreeGateway(tempFolder.newFolder("saf_read_oversized"))
        val oversizedUri = "content://saf/oversized-read.psmsbak"
        val gateway =
            OversizedLegacyInjectingGateway(
                delegate = delegate,
                oversizedEntry =
                    SafArchiveEntry(
                        name = "oversized.psmsbak",
                        uriString = oversizedUri,
                        sizeBytes = 128L * 1024L * 1024L,
                        lastModifiedEpochMs = 1_700_000_000_000L,
                    ),
            )

        try {
            gateway.readArchive("content://saf/tree", oversizedUri)
            fail("Expected IOException when SafTreeGateway.readArchive exceeds byte cap")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("exceeds maximum legacy size"))
        }
    }

    @Test
    fun backupSettingsViewModel_onResolveRestoreConflict_handlesRevokedSafPermissionCleanly() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            try {
                val passphrase = "conflict-passphrase"
                val existingSms = SmsMessageRecord("+15551234567", 1_765_200_000_000L, "Local version")
                val incomingSms = existingSms.copy(body = "Archive version")
                val legacyBytes =
                    TestHelpers.buildLegacyPsmsbak1Bytes(
                        payload = BackupPayload(createdAtEpochMs = 1_765_200_000_000L, messages = listOf(incomingSms)),
                        passphrase = passphrase.toCharArray(),
                    )
                val openCount = AtomicInteger(0)
                val dispatchers = TestHelpers.testDispatchers(mainDispatcher, ioDispatcher)
                val viewModel =
                    TestHelpers.createViewModel(
                        tempDir = tempFolder.newFolder("vm_revoked_saf"),
                        restoreStore = InMemorySmsRestoreStore(initialMessages = listOf(existingSms)),
                        dispatchers = dispatchers,
                        archiveStreamOpener =
                            BackupArchiveStreamOpener {
                                if (openCount.incrementAndGet() == 1) {
                                    ByteArrayInputStream(legacyBytes)
                                } else {
                                    throw SecurityException("SAF read permission revoked")
                                }
                            },
                    )
                advanceUntilIdle()

                viewModel.onRestoreArchiveUriSelected("content://saf/revoked.psmsbak", "revoked.psmsbak")
                viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase.toCharArray()))
                advanceUntilIdle()
                assertNotNull(viewModel.uiState.value.pendingRestoreConfirmation)

                viewModel.onResolveRestoreConflict(overwriteExisting = true)
                advanceUntilIdle()

                assertFalse(viewModel.uiState.value.isRestoring)
                assertNull(viewModel.uiState.value.pendingRestoreConfirmation)
                assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
                assertEquals("Restore failed", viewModel.uiState.value.statusMessage)
                assertFalse(
                    viewModel.uiState.value.statusMessage
                        .orEmpty()
                        .contains("SAF", ignoreCase = true),
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    private class SyntheticOversizedLegacyStream(
        private val totalSizeBytes: Long,
    ) : InputStream() {
        private val magic = PsmsbakArchiveCodec.MAGIC_BYTES
        private var position: Long = 0L

        override fun read(): Int {
            if (position >= totalSizeBytes) return -1
            val value = if (position < magic.size) magic[position.toInt()].toInt() and 0xFF else 0
            position++
            return value
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (len == 0) return 0
            if (position >= totalSizeBytes) return -1
            val count = minOf(len.toLong(), totalSizeBytes - position).toInt()
            var written = 0
            while (written < count && position < magic.size) {
                b[off + written] = magic[position.toInt()]
                written++
                position++
            }
            if (written < count) {
                val remaining = count - written
                b.fill(0, off + written, off + written + remaining)
                position += remaining.toLong()
            }
            return count
        }
    }

    private class OversizedLegacyInjectingGateway(
        private val delegate: DirectoryBackedSafTreeGateway,
        private val oversizedEntry: SafArchiveEntry,
    ) : SafTreeGateway by delegate {
        override fun listArchives(treeUri: String): List<SafArchiveEntry> = delegate.listArchives(treeUri) + oversizedEntry

        override fun readArchive(
            treeUri: String,
            fileUriOrName: String,
        ): ByteArray = super.readArchive(treeUri, fileUriOrName)

        override fun openArchiveInputStream(
            treeUri: String,
            fileUriOrName: String,
        ): InputStream =
            if (fileUriOrName == oversizedEntry.uriString || fileUriOrName == oversizedEntry.name) {
                SyntheticOversizedLegacyStream(oversizedEntry.sizeBytes)
            } else {
                delegate.openArchiveInputStream(treeUri, fileUriOrName)
            }
    }

    private object TestHelpers {
        val fastArgon2Config =
            Argon2idConfig(
                memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                iterations = Argon2idConfig.MIN_ITERATIONS,
                parallelism = 1,
            )

        fun testDispatchers(
            mainDispatcher: kotlinx.coroutines.CoroutineDispatcher,
            ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
        ): DispatcherProvider =
            object : DispatcherProvider {
                override val io = ioDispatcher
                override val default = ioDispatcher
                override val main = mainDispatcher
            }

        fun createViewModel(
            tempDir: File,
            restoreStore: InMemorySmsRestoreStore,
            dispatchers: DispatcherProvider,
            archiveStreamOpener: BackupArchiveStreamOpener,
        ): BackupSettingsViewModel {
            val logger = PrivacySafeLogger()
            val repo = FakeBackupConfigRepository(passphrase = "local-device-pass".toCharArray())
            return BackupSettingsViewModel(
                configRepository = repo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempDir), logger),
                        driveSyncClient = DriveSyncClientFactory.create(logger),
                        logger = logger,
                        argon2Config = fastArgon2Config,
                        dispatcherProvider = dispatchers,
                    ),
                restoreManager = BackupRestoreManager(store = restoreStore, logger = logger, dispatcherProvider = dispatchers),
                archiveStreamOpener = archiveStreamOpener,
                dispatcherProvider = dispatchers,
                options = BackupSettingsViewModelOptions(ioDispatcher = dispatchers.io),
            )
        }

        fun buildStreamingPsmsbk01Bytes(
            archiveFile: File,
            sms: SmsMessageRecord,
            passphrase: String,
        ): ByteArray {
            val store =
                SafDocumentBackupStore(
                    outputOpener = { archiveFile.outputStream() },
                    inputOpener = { archiveFile.inputStream() },
                )
            val backupId = UUID.randomUUID()
            StreamingBackupEngine().createAndVerifyBackup(
                destinationStore = store,
                passphrase = passphrase.toCharArray(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2Config,
                backupId = backupId,
                createdAtEpochMillis = sms.timestampEpochMs,
            ) { out ->
                val writer = BackupArchiveNdjsonCodec.openWriter(out)
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(
                        backupId = backupId.toString(),
                        createdAtEpochMs = sms.timestampEpochMs,
                    ),
                )
                writer.writeRecord(NdjsonArchiveRecord.Sms(sms))
                writer.flush()
            }
            return archiveFile.readBytes()
        }

        fun buildLegacyPsmsbak1Bytes(
            payload: BackupPayload,
            passphrase: CharArray,
        ): ByteArray {
            AeadConfig.register()
            val json =
                Json {
                    ignoreUnknownKeys = true
                    encodeDefaults = true
                }
            val random = SecureRandom()
            val kdfSpec =
                KdfSpec(
                    algorithm = KdfAlgorithm.ARGON2ID,
                    argon2MemoryKiB = KdfSpec.MIN_ARGON2_MEMORY_KIB,
                    argon2Iterations = KdfSpec.MIN_ARGON2_ITERATIONS,
                    argon2Parallelism = 1,
                )
            val dek = ByteArray(KdfSpec.KEY_BYTES).also { random.nextBytes(it) }
            val salt = ByteArray(KdfSpec.SALT_BYTES).also { random.nextBytes(it) }
            val kek =
                BackupKeyDerivation().deriveSlot1KekFromHeader(
                    passphrase = passphrase,
                    salt = salt,
                    spec =
                        Slot1KdfSpec(
                            algorithm = Slot1KdfAlgorithm.ARGON2ID_V13,
                            memoryKiB = kdfSpec.argon2MemoryKiB,
                            iterations = kdfSpec.argon2Iterations,
                            parallelism = kdfSpec.argon2Parallelism,
                        ),
                )
            val wrappedDek =
                AesGcmJce(kek)
                    .encrypt(dek, "psmsbak-v1-dek-slot-passphrase".toByteArray(StandardCharsets.US_ASCII))
            val payloadBytes = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
            val header =
                PsmsbakHeader(
                    createdAtEpochMs = payload.createdAtEpochMs,
                    kdfSpec = kdfSpec,
                    passphraseSaltBase64 = Base64.getEncoder().encodeToString(salt),
                    wrappedDekPassphraseBase64 = Base64.getEncoder().encodeToString(wrappedDek),
                    payloadSha256Hex = PsmsbakArchiveCodec.sha256Hex(payloadBytes),
                    messageCount = payload.messages.size,
                )
            val headerBytes = json.encodeToString(header).toByteArray(StandardCharsets.UTF_8)
            val ciphertext = AesGcmJce(dek).encrypt(payloadBytes, headerBytes)
            val out = ByteArrayOutputStream()
            DataOutputStream(out).use { dos ->
                dos.write(PsmsbakArchiveCodec.MAGIC_BYTES)
                dos.writeInt(headerBytes.size)
                dos.write(headerBytes)
                dos.write(ciphertext)
            }
            return out.toByteArray()
        }
    }
}
