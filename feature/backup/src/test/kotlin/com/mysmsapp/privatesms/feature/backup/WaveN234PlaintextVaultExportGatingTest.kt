package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN234PlaintextVaultExportGatingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val viewModelStore = ViewModelStore()

    @Test
    fun lockedAndActionOnlyBiometricSessions_blockVaultExportAcrossAllFormats_whileAllowingInboxExport() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val vaultAuth = createConfiguredVaultManager(locked = true)
                vaultAuth.recordBiometricVerificationForAction()
                assertEquals(VaultSessionMode.LOCKED, vaultAuth.vaultSessionMode.value)

                val dataSource = TrackingVaultDataSource()
                val viewModel = createViewModel(vaultAuth = vaultAuth, dataSource = dataSource, dispatcher = dispatcher)
                advanceUntilIdle()

                for (format in PlaintextExportFormat.entries) {
                    viewModel.onPlaintextExportAuthenticated(financeVerified = true)
                    var streamOpened = false
                    val out = ByteArrayOutputStream()
                    viewModel.onExportPlaintextToStream(
                        format = format,
                        includeVaultAndTrash = true,
                        openOutputStream = {
                            streamOpened = true
                            out
                        },
                    )
                    advanceUntilIdle()

                    assertFalse("Locked Vault must not open output stream for $format", streamOpened)
                    assertEquals("Locked Vault must write zero bytes for $format", 0, out.size())
                    assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
                    assertEquals(BackupRetryOperation.PlaintextExport, viewModel.uiState.value.failedOperation)
                }
                assertEquals(0, dataSource.vaultSmsReads.get())
                assertEquals(0, dataSource.vaultMmsReads.get())

                // Standard inbox export without Vault still succeeds while Vault is locked.
                viewModel.onPlaintextExportAuthenticated(financeVerified = true)
                val inboxOut = ByteArrayOutputStream()
                viewModel.onExportPlaintextToStream(
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    openOutputStream = { inboxOut },
                )
                advanceUntilIdle()
                val inboxText = inboxOut.toString(StandardCharsets.UTF_8.name())
                assertTrue(inboxText.contains(INBOX_BODY_SNIPPET))
                assertFalse(inboxText.contains(VAULT_SMS_SECRET))
                assertEquals(0, dataSource.vaultSmsReads.get())
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun decoyUnhydratedAndReadErrorStates_failClosedAcrossAllFormats() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val decoyVault = createConfiguredVaultManager(locked = false)
                decoyVault.configureDecoyVaultPin("9999".toCharArray())
                decoyVault.lockVaultSession()
                assertEquals(
                    VaultSessionMode.UNLOCKED_DECOY,
                    decoyVault.unlockVaultWithPinForMode("9999".toCharArray()),
                )

                val unhydratedDispatcher = StandardTestDispatcher(TestCoroutineScheduler())
                val unhydratedVault =
                    VaultAuthSessionManager(
                        pinStore = InMemoryVaultPinStore(),
                        pbkdf2Iterations = 1_000,
                        ioDispatcher = unhydratedDispatcher,
                    )
                assertFalse(unhydratedVault.isAuthStateHydrated.value)

                val failingStore =
                    object : VaultPinStore {
                        override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                        override fun read(): VaultPinRecord = throw IOException("simulated pin store read failure")

                        override fun write(record: VaultPinRecord) = Unit

                        override fun clear() = Unit
                    }
                val errorVault = VaultAuthSessionManager(pinStore = failingStore, pbkdf2Iterations = 1_000)
                assertTrue(errorVault.hasPinStorageReadError.value)

                for ((label, vault) in listOf("decoy" to decoyVault, "unhydrated" to unhydratedVault, "readError" to errorVault)) {
                    val dataSource = TrackingVaultDataSource()
                    val viewModel = createViewModel(vaultAuth = vault, dataSource = dataSource, dispatcher = dispatcher)
                    advanceUntilIdle()
                    for (format in PlaintextExportFormat.entries) {
                        viewModel.onPlaintextExportAuthenticated(financeVerified = true)
                        val out = ByteArrayOutputStream()
                        var opened = false
                        viewModel.onExportPlaintextToStream(
                            format = format,
                            includeVaultAndTrash = true,
                            openOutputStream = {
                                opened = true
                                out
                            },
                        )
                        advanceUntilIdle()
                        assertFalse("Blocked Vault state ($label) must not open stream for $format", opened)
                        assertEquals(0, out.size())
                        assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
                    }
                    assertEquals(0, dataSource.vaultSmsReads.get())
                    assertEquals(0, dataSource.vaultMmsReads.get())
                }
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun autoLockTimeoutAndVaultStateChangeWhileDialogOpen_revokePendingVaultExportAuth() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                var nowMillis = 1_000_000L
                val vaultAuth =
                    VaultAuthSessionManager(
                        pinStore = InMemoryVaultPinStore(),
                        clockMillis = { nowMillis },
                        inactivityTimeoutMillis = 60_000L,
                        pbkdf2Iterations = 1_000,
                    ).apply {
                        unlockVaultWithBiometricSuccess()
                        configureVaultPin("1357".toCharArray())
                        configureDecoyVaultPin("9999".toCharArray())
                    }
                val dataSource = TrackingVaultDataSource()
                val viewModel = createViewModel(vaultAuth = vaultAuth, dataSource = dataSource, dispatcher = dispatcher)
                advanceUntilIdle()

                // 1. Auto-lock timeout expires between auth and stream call -> fails closed.
                viewModel.onPlaintextExportAuthenticated(financeVerified = true)
                nowMillis += 120_000L
                val timedOut = ByteArrayOutputStream()
                viewModel.onExportPlaintextToStream(
                    format = PlaintextExportFormat.JSON,
                    includeVaultAndTrash = true,
                    openOutputStream = { timedOut },
                )
                advanceUntilIdle()
                assertEquals(0, timedOut.size())
                assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
                assertEquals(VaultSessionMode.LOCKED, vaultAuth.vaultSessionMode.value)

                // 2. Vault locks while export dialog is open -> onVaultAccessStateChanged revokes auth.
                assertEquals(VaultSessionMode.UNLOCKED_REAL, vaultAuth.unlockVaultWithPinForMode("1357".toCharArray()))
                viewModel.onPlaintextExportAuthenticated(financeVerified = true)
                vaultAuth.lockVaultSession()
                viewModel.onVaultAccessStateChanged()
                assertFalse(viewModel.onConfirmPlaintextExportForPicker(includeVaultAndTrash = true))
                assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)

                // 3. Vault switches to Decoy while export dialog is open -> onVaultAccessStateChanged revokes auth.
                assertEquals(VaultSessionMode.UNLOCKED_REAL, vaultAuth.unlockVaultWithPinForMode("1357".toCharArray()))
                viewModel.onPlaintextExportAuthenticated(financeVerified = true)
                vaultAuth.lockVaultSession()
                assertEquals(VaultSessionMode.UNLOCKED_DECOY, vaultAuth.unlockVaultWithPinForMode("9999".toCharArray()))
                viewModel.onVaultAccessStateChanged()
                val decoyOut = ByteArrayOutputStream()
                viewModel.onExportPlaintextToStream(
                    format = PlaintextExportFormat.XML,
                    includeVaultAndTrash = true,
                    openOutputStream = { decoyOut },
                )
                advanceUntilIdle()
                assertEquals(0, decoyOut.size())
                assertEquals(0, dataSource.vaultSmsReads.get())
                assertEquals(0, dataSource.vaultMmsReads.get())
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun unlockedRealVault_survivesSafPickerOnStopAndExportsAllFiveFormatsWithOtpRedaction() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                for (format in PlaintextExportFormat.entries) {
                    val vaultAuth = createConfiguredVaultManager(locked = false)
                    val dataSource = TrackingVaultDataSource()
                    val viewModel = createViewModel(vaultAuth = vaultAuth, dataSource = dataSource, dispatcher = dispatcher)
                    advanceUntilIdle()

                    viewModel.onPlaintextExportAuthenticated(financeVerified = true)
                    assertTrue(viewModel.onConfirmPlaintextExportForPicker(includeVaultAndTrash = true))

                    // Simulate SAF CreateDocument picker ON_STOP locking the Vault session.
                    viewModel.onRevokeBackupAuthState(preservePendingPlaintextExport = true)
                    vaultAuth.lockSession()
                    viewModel.onVaultAccessStateChanged()

                    val out = ByteArrayOutputStream()
                    viewModel.onExportPlaintextToStream(
                        format = format,
                        includeVaultAndTrash = true,
                        openOutputStream = { out },
                    )
                    advanceUntilIdle()

                    val charset = if (format == PlaintextExportFormat.PDF) StandardCharsets.ISO_8859_1 else StandardCharsets.UTF_8
                    val exported = out.toString(charset.name())
                    assertEquals("Expected success for $format", BackupStatusKind.SUCCESS, viewModel.uiState.value.statusKind)
                    assertTrue("Inbox message missing in $format", exported.contains(INBOX_BODY_SNIPPET))
                    assertTrue("Vault SMS missing in $format", exported.contains(VAULT_SMS_SECRET))
                    assertFalse("Vault SMS OTP leaked in $format", exported.contains(VAULT_SMS_OTP))
                    if (format == PlaintextExportFormat.XML) {
                        assertTrue("Vault MMS missing in XML", exported.contains(VAULT_MMS_SECRET))
                        assertFalse("Vault MMS OTP leaked in XML", exported.contains(VAULT_MMS_OTP))
                    }

                    // Single-use gate: a second stream attempt must fail closed.
                    val secondOut = ByteArrayOutputStream()
                    viewModel.onExportPlaintextToStream(
                        format = format,
                        includeVaultAndTrash = true,
                        openOutputStream = { secondOut },
                    )
                    advanceUntilIdle()
                    assertEquals(0, secondOut.size())
                    assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
                }
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun exporterDefenseInDepth_neverReadsVaultOrTrashWhenPredicateReturnsFalseAcrossAllFiveFormats() =
        runTest {
            val exporter = PlaintextMessageExporter()
            for (format in PlaintextExportFormat.entries) {
                val dataSource = TrackingVaultDataSource()
                val out = ByteArrayOutputStream()
                val result =
                    exporter.exportStream(
                        dataSource = dataSource,
                        format = format,
                        outputStream = out,
                        includeVaultAndTrash = true,
                        isRealVaultExportAuthorized = { false },
                    )

                assertFalse("includedVaultAndTrash must be false for $format", result.includedVaultAndTrash)
                assertEquals("vaultTrashSmsMessages must not be read for $format", 0, dataSource.vaultSmsReads.get())
                assertEquals("vaultTrashMmsMessages must not be read for $format", 0, dataSource.vaultMmsReads.get())
                val charset = if (format == PlaintextExportFormat.PDF) StandardCharsets.ISO_8859_1 else StandardCharsets.UTF_8
                val exported = out.toString(charset.name())
                assertTrue("Standard inbox message must still export for $format", exported.contains(INBOX_BODY_SNIPPET))
                assertFalse("Vault SMS leaked in $format", exported.contains(VAULT_SMS_SECRET))
                assertFalse("Vault MMS leaked in $format", exported.contains(VAULT_MMS_SECRET))
            }
        }

    @Test
    fun noVaultPinConfigured_allowsRealVaultExportWhenHydratedAndNoReadError() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val vaultAuth = VaultAuthSessionManager(pinStore = InMemoryVaultPinStore(), pbkdf2Iterations = 1_000)
                assertTrue(vaultAuth.isAuthStateHydrated.value)
                assertFalse(vaultAuth.isPinConfigured.value)

                val dataSource = TrackingVaultDataSource()
                val viewModel = createViewModel(vaultAuth = vaultAuth, dataSource = dataSource, dispatcher = dispatcher)
                advanceUntilIdle()

                viewModel.onPlaintextExportAuthenticated(financeVerified = true)
                val out = ByteArrayOutputStream()
                viewModel.onExportPlaintextToStream(
                    format = PlaintextExportFormat.CSV,
                    includeVaultAndTrash = true,
                    openOutputStream = { out },
                )
                advanceUntilIdle()
                val csv = out.toString(StandardCharsets.UTF_8.name())
                assertEquals(BackupStatusKind.SUCCESS, viewModel.uiState.value.statusKind)
                assertTrue(csv.contains(VAULT_SMS_SECRET))
                assertFalse(csv.contains(VAULT_SMS_OTP))
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    private fun createConfiguredVaultManager(locked: Boolean): VaultAuthSessionManager =
        VaultAuthSessionManager(
            pinStore = InMemoryVaultPinStore(),
            pbkdf2Iterations = 1_000,
        ).apply {
            unlockVaultWithBiometricSuccess()
            configureVaultPin("1357".toCharArray())
            if (locked) {
                lockVaultSession()
            }
        }

    private fun createViewModel(
        vaultAuth: VaultAuthSessionManager,
        dataSource: StreamingBackupDataSource,
        dispatcher: CoroutineDispatcher,
    ): BackupSettingsViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val safDir = tempFolder.newFolder()
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger)
        val repo =
            object : FakeBackupConfigRepository() {
                override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = dataSource
            }
        val orchestrator =
            BackupOrchestrator(
                configRepository = repo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                argon2Config =
                    Argon2idConfig(
                        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                        iterations = Argon2idConfig.MIN_ITERATIONS,
                        parallelism = 1,
                    ),
            )
        val restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger)
        val dispatcherProvider =
            object : DispatcherProvider {
                override val io: CoroutineDispatcher = dispatcher
                override val default: CoroutineDispatcher = dispatcher
                override val main: CoroutineDispatcher = dispatcher
            }
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                dispatcherProvider = dispatcherProvider,
                options = BackupSettingsViewModelOptions(ioDispatcher = dispatcher),
                safStorage = safStorage,
                resources = context.resources,
                vaultAuthSessionManager = vaultAuth,
            ),
        )
    }

    private class TrackingVaultDataSource : StreamingBackupDataSource {
        val vaultSmsReads = AtomicInteger(0)
        val vaultMmsReads = AtomicInteger(0)

        override val createdAtEpochMs: Long = 1_766_000_000_000L

        override fun smsMessages(): Flow<SmsMessageRecord> =
            listOf(
                SmsMessageRecord(
                    providerMessageId = 1L,
                    address = "+14155550101",
                    timestampEpochMs = 1_766_000_001_000L,
                    body = INBOX_BODY_SNIPPET,
                    isIncoming = true,
                    category = "Personal",
                ),
            ).asFlow()

        override fun vaultTrashSmsMessages(): Flow<VaultTrashSmsRecord> =
            flow {
                vaultSmsReads.incrementAndGet()
                emit(
                    VaultTrashSmsRecord(
                        originalMessageMetaId = 10L,
                        threadId = 20L,
                        address = "+919999000011",
                        storageState = "VAULT",
                        timestampMillis = 1_766_000_002_000L,
                        createdAtMillis = 1_766_000_002_000L,
                        updatedAtMillis = 1_766_000_002_000L,
                        body = "$VAULT_SMS_SECRET OTP is $VAULT_SMS_OTP",
                        smsType = 1,
                    ),
                )
            }

        override fun vaultTrashMmsMessages(): Flow<VaultTrashMmsBackupSource> =
            flow {
                vaultMmsReads.incrementAndGet()
                emit(
                    VaultTrashMmsBackupSource(
                        originalMessageMetaId = 11L,
                        threadId = 21L,
                        address = "+919999000022",
                        storageState = "VAULT",
                        timestampMillis = 1_766_000_003_000L,
                        createdAtMillis = 1_766_000_003_000L,
                        updatedAtMillis = 1_766_000_003_000L,
                        simSlot = 1,
                        pdu =
                            ArchivedMmsPduRecord(
                                msgBox = 1,
                                dateSeconds = 1_766_000_003L,
                                messageIdHeader = "vault-mms-n234",
                                subject = "Vault MMS Subject",
                            ),
                        addresses = listOf(ArchivedMmsAddrRecord(seqOrder = 0, address = "+919999000022", addrType = 137)),
                        parts =
                            listOf(
                                VaultTrashMmsPartBackupSource(
                                    seqOrder = 0,
                                    seq = 0,
                                    contentType = "text/plain",
                                    name = "vault.txt",
                                    textContent = "$VAULT_MMS_SECRET OTP is $VAULT_MMS_OTP",
                                ),
                            ),
                    ),
                )
            }
    }

    private companion object {
        const val INBOX_BODY_SNIPPET = "Standard inbox greeting"
        const val VAULT_SMS_SECRET = "Top secret vault SMS"
        const val VAULT_SMS_OTP = "741852"
        const val VAULT_MMS_SECRET = "Top secret vault MMS"
        const val VAULT_MMS_OTP = "963258"
    }
}
