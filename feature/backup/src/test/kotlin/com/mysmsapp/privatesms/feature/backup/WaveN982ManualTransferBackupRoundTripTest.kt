package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookManualCashExpenseWireRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN982ManualTransferBackupRoundTripTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var targetDb: PrivateSmsDatabase

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        targetDb =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        if (targetDb.isOpen) targetDb.close()
    }

    @Test
    fun backupDataSourceHelpersAndNdjsonCodec_roundTripExtendedAccountAndTransferFields() {
        val transferWire =
            PassbookManualCashExpenseWireRecord(
                id = "cash_transfer_backup_1",
                merchantName = "ATM Withdrawal",
                amountPaise = 250_000L,
                category = "OTHER",
                occurredAtEpochMillis = 1_765_500_000_000L,
                note = "From HDFC",
                tags = listOf("atm"),
                updatedAtEpochMillis = 1_765_500_010_000L,
                state = FinancialTransactionState.INTERNAL_TRANSFER.name,
                direction = TransactionDirection.NEUTRAL.name,
                accountId = "bank_hdfc_4321",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT.name,
                last4 = "4111111111114321",
                counterpartyAccountId = PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_ACCOUNT_ID,
                adjustsManualNetWorthBalance = true,
            )

        val backupRecord = StreamingBackupDataSource.manualCashExpenseToBackupRecord(transferWire)
        assertEquals("4321", backupRecord.last4)
        assertNull(backupRecord.category)
        assertEquals("bank_hdfc_4321", backupRecord.accountId)
        assertEquals("HDFC Bank", backupRecord.institution)
        assertEquals(AccountKind.BANK_ACCOUNT.name, backupRecord.accountKind)
        assertEquals(
            PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_ACCOUNT_ID,
            backupRecord.counterpartyAccountId,
        )
        assertTrue(backupRecord.adjustsManualNetWorthBalance)

        val out = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(out)
        writer.writeRecord(NdjsonArchiveRecord.PassbookManualCashExpense(backupRecord))
        writer.flush()

        val decoded = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(out.toByteArray())) { decoded.add(it) }
        assertEquals(1, decoded.size)
        val restoredRecord = (decoded.single() as NdjsonArchiveRecord.PassbookManualCashExpense).record
        assertEquals(backupRecord, restoredRecord)

        // Self-transfer backup record is rejected on restore sanitization
        val invalidSelfTransfer = backupRecord.copy(counterpartyAccountId = backupRecord.accountId)
        assertNull(StreamingBackupDataSource.manualCashExpenseToWireRecordOrNull(invalidSelfTransfer))
    }

    @Test
    @Suppress("LongMethod")
    fun encryptedBackupAndRestore_roundTripsExtendedTransferAndLegacyCashRecords() =
        runBlocking {
            val now = 1_765_600_000_000L
            val backupId = UUID.randomUUID()
            val passphrase = "wave-n982-transfer-backup!".toCharArray()
            val archiveFile = tempFolder.newFile("wave_n982_transfer_${UUID.randomUUID()}.psmsbak")
            val artifactStore =
                object : BackupArtifactStore {
                    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                    override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                    override fun openInputStream(): InputStream = archiveFile.inputStream()
                }

            val legacyNdjson =
                """
                {"type":"passbook_manual_cash_expense","record":{"id":"cash_legacy_restore","merchantName":"Chai","amountPaise":3000,"occurredAtEpochMillis":1765000000000,"updatedAtEpochMillis":1765000000000}}
                """.trimIndent() + "\n"
            val legacyRecord =
                buildList {
                    BackupArchiveNdjsonCodec.forEachRecord(
                        ByteArrayInputStream(legacyNdjson.toByteArray(StandardCharsets.UTF_8)),
                    ) { record ->
                        if (record is NdjsonArchiveRecord.PassbookManualCashExpense) add(record.record)
                    }
                }.single()

            val transferRecord =
                StreamingBackupDataSource.manualCashExpenseToBackupRecord(
                    PassbookManualCashExpenseWireRecord(
                        id = "cash_transfer_restore",
                        merchantName = "Bank to FD",
                        amountPaise = 500_000L,
                        category = null,
                        occurredAtEpochMillis = now,
                        note = "Monthly FD",
                        tags = listOf("savings"),
                        updatedAtEpochMillis = now,
                        state = FinancialTransactionState.INTERNAL_TRANSFER.name,
                        direction = TransactionDirection.NEUTRAL.name,
                        accountId = "bank_hdfc_4321",
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT.name,
                        last4 = "4321",
                        counterpartyAccountId = "manual_fd_1",
                        adjustsManualNetWorthBalance = true,
                    ),
                )

            StreamingBackupEngine().createAndVerifyBackupSuspend(
                destinationStore = artifactStore,
                passphrase = passphrase.copyOf(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2,
                backupId = backupId,
                createdAtEpochMillis = now,
            ) { sink ->
                val writer = BackupArchiveNdjsonCodec.openWriter(sink)
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(
                        schemaVersion = 1,
                        backupId = backupId.toString(),
                        createdAtEpochMs = now,
                    ),
                )
                writer.writeRecord(NdjsonArchiveRecord.PassbookManualCashExpense(legacyRecord))
                writer.writeRecord(NdjsonArchiveRecord.PassbookManualCashExpense(transferRecord))
                writer.flush()
            }

            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = dispatcherProvider,
                )
            val restoreManager =
                BackupRestoreManager(
                    store = restoreStore,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = dispatcherProvider,
                )
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(),
                ) as RestoreOutcome.Completed

            assertEquals(2, outcome.organizationCounts.passbookManualCashExpensesRestored)

            val persistedJson =
                targetDb
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES)
                    ?.metadataValue
            val persisted = PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(persistedJson)
            assertEquals(2, persisted.size)

            val restoredTransfer = persisted.first { it.id == "cash_transfer_restore" }
            assertEquals(FinancialTransactionState.INTERNAL_TRANSFER.name, restoredTransfer.state)
            assertEquals(TransactionDirection.NEUTRAL.name, restoredTransfer.direction)
            assertEquals("bank_hdfc_4321", restoredTransfer.accountId)
            assertEquals("HDFC Bank", restoredTransfer.institution)
            assertEquals(AccountKind.BANK_ACCOUNT.name, restoredTransfer.accountKind)
            assertEquals("4321", restoredTransfer.last4)
            assertEquals("manual_fd_1", restoredTransfer.counterpartyAccountId)
            assertNull(restoredTransfer.category)
            assertTrue(restoredTransfer.adjustsManualNetWorthBalance)

            val restoredLegacy = persisted.first { it.id == "cash_legacy_restore" }
            assertEquals(PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_ACCOUNT_ID, restoredLegacy.accountId)
            assertEquals(PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_INSTITUTION, restoredLegacy.institution)
            assertEquals(AccountKind.WALLET.name, restoredLegacy.accountKind)
            assertEquals(PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_LAST4, restoredLegacy.last4)
            assertNull(restoredLegacy.counterpartyAccountId)
            assertEquals(TransactionDirection.DEBIT.name, restoredLegacy.direction)
            assertFalse(restoredLegacy.adjustsManualNetWorthBalance)
        }

    @Test
    fun streamingDeviceBackupDataSource_exportsAccountTransferAndNetWorthAdjustmentFields() =
        runBlocking {
            val now = 1_765_700_000_000L
            val transferWire =
                PassbookManualCashExpenseWireRecord(
                    id = "cash_device_export_1",
                    merchantName = "Bank to FD",
                    amountPaise = 750_000L,
                    category = null,
                    occurredAtEpochMillis = now,
                    note = "Auto FD",
                    tags = listOf("fd"),
                    updatedAtEpochMillis = now,
                    state = FinancialTransactionState.INTERNAL_TRANSFER.name,
                    direction = TransactionDirection.NEUTRAL.name,
                    accountId = "bank_hdfc_4321",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT.name,
                    last4 = "4321",
                    counterpartyAccountId = "manual_fd_1",
                    adjustsManualNetWorthBalance = true,
                )
            targetDb.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES,
                    metadataValue = PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(listOf(transferWire)),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            val deviceSource = StreamingDeviceBackupDataSource(application, targetDb, null, null, createdAtEpochMs = now)
            val exported = deviceSource.passbookManualCashExpenses().toList()
            assertEquals(1, exported.size)
            assertEquals(
                StreamingBackupDataSource.manualCashExpenseToBackupRecord(transferWire),
                exported.single(),
            )
            assertEquals("bank_hdfc_4321", exported.single().accountId)
            assertEquals("HDFC Bank", exported.single().institution)
            assertEquals(AccountKind.BANK_ACCOUNT.name, exported.single().accountKind)
            assertEquals("4321", exported.single().last4)
            assertEquals("manual_fd_1", exported.single().counterpartyAccountId)
            assertTrue(exported.single().adjustsManualNetWorthBalance)
        }
}
