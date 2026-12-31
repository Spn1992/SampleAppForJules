package com.mysmsapp.privatesms.feature.backup.ui

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.FakeBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.registerBackupViewModelInStore
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.tearDownBackupViewModelTest
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerOpenHelperFactoryProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1231ArchiveViewerThreadExportViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var context: Context
    private lateinit var cacheRoot: File
    private val testFactoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() }

    private val testDispatcherProvider =
        object : DispatcherProvider {
            override val main: CoroutineDispatcher = testDispatcher
            override val io: CoroutineDispatcher = testDispatcher
            override val default: CoroutineDispatcher = testDispatcher
        }

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        cacheRoot = tempFolder.newFolder("wave_n1231_vm_cache")
    }

    @After
    fun tearDown() {
        tearDownBackupViewModelTest(
            viewModelStore = viewModelStore,
            beforeResetMain = { testDispatcher.scheduler.advanceUntilIdle() },
        )
    }

    @Test
    fun exportArchiveViewerThread_streamsAllPagesBeyondUiPageLimitWithOtpRedactionAndZeroLiveWrites() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val totalMessages = 75
            val archiveBytes =
                buildMultiMessageArchiveBytes(
                    recoveryKey = recoveryKey,
                    address = "+15551234567",
                    messageCount = totalMessages,
                )
            val restoreStore = InMemorySmsRestoreStore()
            val viewModel =
                createViewModel(
                    restoreStore = restoreStore,
                    archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                )
            advanceUntilIdle()

            unlockAndOpenThread(viewModel, recoveryKey, archiveBytes.size.toLong(), "+15551234567")
            advanceUntilIdle()

            val viewerBefore = viewModel.uiState.value.archiveViewer!!
            assertEquals(ARCHIVE_VIEWER_MESSAGE_PAGE_SIZE, viewerBefore.threadMessages.size)
            assertEquals(totalMessages, viewerBefore.threadTotalMessageCount)
            assertTrue(viewerBefore.canExportThread)

            // Confirmation dialog gating
            viewModel.onArchiveViewerOpenThreadExportDialog()
            assertTrue(
                viewModel.uiState.value.archiveViewer!!
                    .showThreadExportDialog,
            )
            var capturedRequest: PendingArchiveViewerThreadExportRequest? = null
            viewModel.onConfirmArchiveViewerThreadExport(PlaintextExportFormat.TXT) { capturedRequest = it }
            val request = capturedRequest
            assertNotNull(request)
            assertFalse(
                viewModel.uiState.value.archiveViewer!!
                    .showThreadExportDialog,
            )
            assertEquals("thread-15551234567.txt", request!!.suggestedFileName)

            val output = ByteArrayOutputStream()
            val deletedEmpty = AtomicBoolean(false)
            viewModel.onExportArchiveViewerThreadToStream(
                conversationKey = request.conversationKey,
                format = request.format,
                includeProtected = request.includeProtected,
                generation = request.generation,
                openOutputStream = { output },
                onDeleteEmptyDestination = { deletedEmpty.set(true) },
            )
            advanceUntilIdle()

            val exportedText = output.toString(StandardCharsets.UTF_8.name())
            assertFalse("Destination must not be deleted on success", deletedEmpty.get())
            assertTrue(exportedText.contains("Message #1 "))
            assertTrue("Must export beyond UI page 1 (60) up to message 75", exportedText.contains("Message #75 "))
            assertFalse("OTP code must be redacted", exportedText.contains("739201"))
            assertTrue("Viewer export must never write to live restore store", restoreStore.currentMessages().isEmpty())

            val viewerAfter = viewModel.uiState.value.archiveViewer!!
            assertFalse(viewerAfter.isExportingThread)
            assertFalse(viewerAfter.isThreadExportStatusError)
            assertNotNull(viewerAfter.threadExportStatusMessage)
            assertTrue(viewerAfter.threadExportStatusMessage!!.contains("75"))
        }

    @Test
    fun cancelArchiveViewerThreadExport_abortsMidStreamAndDeletesDestination() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val archiveBytes =
                buildMultiMessageArchiveBytes(
                    recoveryKey = recoveryKey,
                    address = "+15551234567",
                    messageCount = 150,
                    padding = "x".repeat(120),
                )
            val restoreStore = InMemorySmsRestoreStore()
            val viewModel =
                createViewModel(
                    restoreStore = restoreStore,
                    archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                )
            advanceUntilIdle()

            unlockAndOpenThread(viewModel, recoveryKey, archiveBytes.size.toLong(), "+15551234567")
            advanceUntilIdle()

            var capturedRequest: PendingArchiveViewerThreadExportRequest? = null
            viewModel.onConfirmArchiveViewerThreadExport(PlaintextExportFormat.TXT) { capturedRequest = it }
            val request = requireNotNull(capturedRequest)

            val deletedDestination = AtomicBoolean(false)
            val writeCalls = AtomicInteger(0)
            val cancellingOutput =
                object : OutputStream() {
                    override fun write(b: Int) {
                        triggerCancelOnFirstFlush()
                    }

                    override fun write(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ) {
                        triggerCancelOnFirstFlush()
                    }

                    private fun triggerCancelOnFirstFlush() {
                        if (writeCalls.incrementAndGet() == 1) {
                            viewModel.onCancelArchiveViewerThreadExport()
                        }
                    }
                }

            viewModel.onExportArchiveViewerThreadToStream(
                conversationKey = request.conversationKey,
                format = request.format,
                includeProtected = request.includeProtected,
                generation = request.generation,
                openOutputStream = { cancellingOutput },
                onDeleteEmptyDestination = { deletedDestination.set(true) },
            )
            advanceUntilIdle()

            assertTrue("Cancelled export must delete aborted SAF document", deletedDestination.get())
            val viewer = viewModel.uiState.value.archiveViewer!!
            assertFalse(viewer.isExportingThread)
            assertFalse(viewer.isThreadExportCancelling)
            assertTrue(
                viewer.threadExportStatusMessage
                    .orEmpty()
                    .contains("cancel", ignoreCase = true),
            )
        }

    @Test
    fun vaultLockBeforeSafLaunch_blocksProtectedThreadExport() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val archiveBytes = buildProtectedThreadArchiveBytes(recoveryKey)
            val restoreStore = InMemorySmsRestoreStore()
            val vaultAuth = createLockedVaultAuthManager(realPin = "123456")
            val viewModel =
                createViewModel(
                    restoreStore = restoreStore,
                    archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                    vaultAuthSessionManager = vaultAuth,
                )
            advanceUntilIdle()

            unlockAndOpenThread(viewModel, recoveryKey, archiveBytes.size.toLong(), "+15551234567")
            advanceUntilIdle()
            vaultAuth.unlockVaultWithPinForMode("123456".toCharArray())
            viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value.archiveViewer!!
                    .isVaultUnlocked,
            )

            vaultAuth.lockVaultSession()
            var blockedRequest: PendingArchiveViewerThreadExportRequest? = null
            viewModel.onConfirmArchiveViewerThreadExport(PlaintextExportFormat.HTML) { blockedRequest = it }
            assertNull("Confirming export after vault lock must not launch SAF", blockedRequest)
            assertFalse(
                viewModel.uiState.value.archiveViewer!!
                    .isVaultUnlocked,
            )
        }

    @Test
    fun vaultLockMidStream_abortsProtectedThreadExportAndDeletesEmptyDestination() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val archiveBytes = buildProtectedThreadArchiveBytes(recoveryKey)
            val restoreStore = InMemorySmsRestoreStore()
            val vaultAuth = createLockedVaultAuthManager(realPin = "123456")
            val viewModel =
                createViewModel(
                    restoreStore = restoreStore,
                    archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                    vaultAuthSessionManager = vaultAuth,
                )
            advanceUntilIdle()

            unlockAndOpenThread(viewModel, recoveryKey, archiveBytes.size.toLong(), "+15551234567")
            advanceUntilIdle()
            vaultAuth.unlockVaultWithPinForMode("123456".toCharArray())
            viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
            advanceUntilIdle()
            viewModel.onArchiveViewerOpenConversation("+15551234567")
            advanceUntilIdle()

            var capturedActiveRequest: PendingArchiveViewerThreadExportRequest? = null
            viewModel.onConfirmArchiveViewerThreadExport(PlaintextExportFormat.TXT) { capturedActiveRequest = it }
            val activeRequest = requireNotNull(capturedActiveRequest)
            assertTrue(activeRequest.includeProtected)

            val deletedOnLock = AtomicBoolean(false)
            val lockingStream = createFirstWriteTriggerOutputStream { vaultAuth.lockVaultSession() }

            viewModel.onExportArchiveViewerThreadToStream(
                conversationKey = activeRequest.conversationKey,
                format = activeRequest.format,
                includeProtected = activeRequest.includeProtected,
                generation = activeRequest.generation,
                openOutputStream = { lockingStream },
                onDeleteEmptyDestination = { deletedOnLock.set(true) },
            )
            advanceUntilIdle()

            assertTrue("Vault lock mid-stream must delete aborted SAF document", deletedOnLock.get())
            val viewerAfterLock = viewModel.uiState.value.archiveViewer!!
            assertFalse(viewerAfterLock.isVaultUnlocked)
            assertFalse(viewerAfterLock.isExportingThread)
            assertTrue(viewerAfterLock.isThreadExportStatusError)
            assertTrue(
                viewerAfterLock.threadExportStatusMessage
                    .orEmpty()
                    .contains("Vault locked", ignoreCase = true),
            )
        }

    @Test
    fun onRevokeBackupAuthState_preservesViewerWhenLaunchingSafPickerAndClosesOtherwise() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val archiveBytes =
                buildMultiMessageArchiveBytes(
                    recoveryKey = recoveryKey,
                    address = "+15551234567",
                    messageCount = 5,
                )
            val restoreStore = InMemorySmsRestoreStore()
            val viewModel =
                createViewModel(
                    restoreStore = restoreStore,
                    archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                )
            advanceUntilIdle()

            unlockAndOpenThread(viewModel, recoveryKey, archiveBytes.size.toLong(), "+15551234567")
            advanceUntilIdle()
            assertNotNull(viewModel.uiState.value.archiveViewer)

            // Launching SAF picker triggers ON_STOP with preserveArchiveViewerForExport = true
            viewModel.onRevokeBackupAuthState(preserveArchiveViewerForExport = true)
            advanceUntilIdle()
            assertNotNull(
                "Viewer must stay open while SAF CreateDocument picker is active",
                viewModel.uiState.value.archiveViewer,
            )

            // Normal ON_STOP closes viewer cleanly
            viewModel.onRevokeBackupAuthState(preserveArchiveViewerForExport = false)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.archiveViewer)
        }

    private fun unlockAndOpenThread(
        viewModel: BackupSettingsViewModel,
        recoveryKey: RecoveryKey,
        sizeBytes: Long,
        conversationKey: String,
    ) {
        viewModel.onViewSafArchive(
            SafArchiveEntry(
                uriString = "content://docs/wave-n1231.psmsbak",
                name = "wave-n1231.psmsbak",
                lastModifiedEpochMs = 1_700_000_000_000L,
                sizeBytes = sizeBytes,
            ),
        )
        viewModel.onUnlockAndRestore(BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode))
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.onArchiveViewerOpenConversation(conversationKey)
    }

    private fun createViewModel(
        restoreStore: InMemorySmsRestoreStore,
        archiveStreamOpener: BackupArchiveStreamOpener,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
    ): BackupSettingsViewModel {
        val configRepo = FakeBackupConfigRepository()
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder()), logger)
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                dispatcherProvider = testDispatcherProvider,
            )
        val restoreManager =
            BackupRestoreManager(
                store = restoreStore,
                logger = logger,
                dispatcherProvider = testDispatcherProvider,
            )
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = configRepo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                archiveStreamOpener = archiveStreamOpener,
                dispatcherProvider = testDispatcherProvider,
                options = BackupSettingsViewModelOptions(ioDispatcher = testDispatcher),
                vaultAuthSessionManager = vaultAuthSessionManager,
                archiveViewerEnvironment =
                    ArchiveViewerEnvironment(
                        context = context,
                        cacheRoot = cacheRoot,
                        factoryProvider = testFactoryProvider,
                    ),
            ),
        )
    }

    private fun createLockedVaultAuthManager(realPin: String): VaultAuthSessionManager =
        VaultAuthSessionManager(
            pinStore = InMemoryVaultPinStore(),
            pbkdf2Iterations = 1_000,
        ).apply {
            configureVaultPin(realPin.toCharArray(), hasExistingProtectedVaultItems = false)
            lockVaultSession()
        }

    private fun buildMultiMessageArchiveBytes(
        recoveryKey: RecoveryKey,
        address: String,
        messageCount: Int,
        padding: String = "",
    ): ByteArray =
        buildTestPsmsbk01Bytes(recoveryKey) { writeRecord ->
            for (idx in 1..messageCount) {
                val body =
                    if (idx == 1) {
                        "Message #1 your verification code is 739201 $padding".trim()
                    } else {
                        "Message #$idx archived text line $padding".trim()
                    }
                writeRecord(
                    NdjsonArchiveRecord.Sms(
                        SmsMessageRecord(
                            address = address,
                            body = body,
                            timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                            isIncoming = idx % 2 == 1,
                        ),
                    ),
                )
            }
        }

    private fun buildProtectedThreadArchiveBytes(recoveryKey: RecoveryKey): ByteArray =
        buildTestPsmsbk01Bytes(recoveryKey) { writeRecord ->
            for (idx in 1..5) {
                writeRecord(
                    NdjsonArchiveRecord.Sms(
                        SmsMessageRecord(
                            address = "+15551234567",
                            body = "Public message #$idx",
                            timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                            isIncoming = true,
                        ),
                    ),
                )
            }
            for (idx in 6..150) {
                val ts = 1_700_000_000_000L + idx * 1_000L
                val vaultBody = "Protected vault message #$idx ${"v".repeat(120)}"
                writeRecord(
                    NdjsonArchiveRecord.VaultTrashSms(
                        VaultTrashSmsRecord(
                            originalMessageMetaId = idx.toLong(),
                            threadId = idx.toLong(),
                            address = "+15551234567",
                            storageState = "VAULT_OWNED",
                            timestampMillis = ts,
                            displayTitle = "Protected Contact",
                            previewSummary = vaultBody,
                            createdAtMillis = ts,
                            updatedAtMillis = ts,
                            body = vaultBody,
                        ),
                    ),
                )
            }
        }

    private fun buildTestPsmsbk01Bytes(
        recoveryKey: RecoveryKey,
        writeRecords: ((NdjsonArchiveRecord) -> Unit) -> Unit,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        var writtenBytes = ByteArray(0)
        val backupId = UUID.randomUUID()
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream =
                    object : OutputStream() {
                        override fun write(b: Int) {
                            output.write(b)
                        }

                        override fun write(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ) {
                            output.write(b, off, len)
                        }

                        override fun close() {
                            writtenBytes = output.toByteArray()
                        }
                    }

                override fun openInputStream(): InputStream = ByteArrayInputStream(writtenBytes)
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = "wave-n1231-test-passphrase".toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config =
                Argon2idConfig(
                    memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                    iterations = Argon2idConfig.MIN_ITERATIONS,
                    parallelism = 1,
                ),
            backupId = backupId,
            createdAtEpochMillis = 1_765_000_000_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                    createdAtEpochMs = 1_765_000_000_000L,
                    backupId = backupId.toString(),
                    appVersion = "1.0.0",
                ),
            )
            writeRecords(writer::writeRecord)
            writer.flush()
        }
        return writtenBytes
    }

    private fun createFirstWriteTriggerOutputStream(onFirstWrite: () -> Unit): OutputStream {
        val writes = AtomicInteger(0)
        return object : OutputStream() {
            override fun write(b: Int) {
                if (writes.incrementAndGet() == 1) onFirstWrite()
            }

            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) {
                if (writes.incrementAndGet() == 1) onFirstWrite()
            }
        }
    }
}
