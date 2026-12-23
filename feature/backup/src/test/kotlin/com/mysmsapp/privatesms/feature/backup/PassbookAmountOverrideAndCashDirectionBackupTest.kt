package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookAmountOverrideAndCashDirectionBackupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var sourceDb: PrivateSmsDatabase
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
        sourceDb = buildInMemoryDb()
        targetDb = buildInMemoryDb()
    }

    @After
    fun tearDown() {
        if (sourceDb.isOpen) sourceDb.close()
        if (targetDb.isOpen) targetDb.close()
    }

    private fun buildInMemoryDb(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

    @Test
    fun ndjsonCodec_roundTripsCreditDirectionAndOverriddenAmountAndDecodesLegacyRecords() {
        val incomeRecord =
            PassbookManualCashExpenseBackupRecord(
                id = "cash_income_99",
                merchantName = "Cash Bonus",
                amountPaise = 300_000L,
                category = null,
                occurredAtEpochMillis = 1_765_000_000_000L,
                note = "Festival bonus",
                tags = listOf("income"),
                updatedAtEpochMillis = 1_765_000_010_000L,
                state = FinancialTransactionState.POSTED_EXPENSE.name,
                direction = TransactionDirection.CREDIT.name,
            )
        val overrideRecord =
            PassbookTransactionOverrideBackupRecord(
                transactionId = "txn_sms:202",
                overriddenState = FinancialTransactionState.POSTED_EXPENSE.name,
                overriddenMerchantName = "Swiggy",
                updatedAtEpochMillis = 1_765_000_020_000L,
                overriddenAmountPaise = 42_500L,
            )

        val out = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(out)
        writer.writeRecord(NdjsonArchiveRecord.PassbookManualCashExpense(incomeRecord))
        writer.writeRecord(NdjsonArchiveRecord.PassbookTransactionOverride(overrideRecord))
        writer.flush()

        val decoded = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(out.toByteArray())) { decoded.add(it) }
        assertEquals(2, decoded.size)
        assertEquals(NdjsonArchiveRecord.PassbookManualCashExpense(incomeRecord), decoded[0])
        assertEquals(NdjsonArchiveRecord.PassbookTransactionOverride(overrideRecord), decoded[1])

        // Legacy NDJSON lines without "direction" or "overriddenAmountPaise" deserialize with safe defaults
        val legacyNdjson =
            """
            {"type":"passbook_manual_cash_expense","record":{"id":"cash_legacy","merchantName":"Chai","amountPaise":3000,"occurredAtEpochMillis":1765000000000,"updatedAtEpochMillis":1765000000000}}
            {"type":"passbook_transaction_override","record":{"transactionId":"txn_legacy","overriddenState":"POSTED_EXPENSE","updatedAtEpochMillis":1765000000000}}
            """.trimIndent() + "\n"
        val legacyDecoded = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(
            ByteArrayInputStream(legacyNdjson.toByteArray(StandardCharsets.UTF_8)),
        ) { legacyDecoded.add(it) }

        assertEquals(2, legacyDecoded.size)
        val legacyCash = (legacyDecoded[0] as NdjsonArchiveRecord.PassbookManualCashExpense).record
        val legacyOverride = (legacyDecoded[1] as NdjsonArchiveRecord.PassbookTransactionOverride).record
        assertEquals(TransactionDirection.DEBIT.name, legacyCash.direction)
        assertNull(legacyOverride.overriddenAmountPaise)
    }

    @Test
    fun exportAndRestore_preservesManualCashDirectionAndOverriddenAmountPaise() =
        runBlocking {
            val now = 1_765_200_000_000L
            val encodedManualCash =
                PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(
                    listOf(
                        PassbookManualCashExpenseWireRecord(
                            id = "cash_inc_1",
                            merchantName = "Freelance Client",
                            amountPaise = 450_000L,
                            category = null,
                            occurredAtEpochMillis = now,
                            note = "Invoice #4",
                            tags = listOf("freelance"),
                            updatedAtEpochMillis = now,
                            state = FinancialTransactionState.POSTED_EXPENSE.name,
                            direction = TransactionDirection.CREDIT.name,
                        ),
                    ),
                )
            sourceDb.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES,
                    metadataValue = encodedManualCash,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            sourceDb.passbookDao().upsertUserOverride(
                UserTransactionOverrideEntity(
                    transactionId = "txn_sms:777",
                    overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                    overriddenMerchantName = "Local Mart",
                    overriddenAmountPaise = 88_900L,
                    updatedAtEpochMillis = now,
                ),
            )

            val passphrase = "passbook-amount-override-pass!".toCharArray()
            val archiveFile = writeArchiveFromSourceDb(sourceDb, passphrase, now)
            val outcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)

            assertEquals(1, outcome.organizationCounts.passbookManualCashExpensesRestored)
            assertEquals(1, outcome.organizationCounts.passbookTransactionOverridesRestored)

            val restoredCash =
                PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(
                    targetDb.appMetadataDao().getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES)?.metadataValue,
                )
            assertEquals(1, restoredCash.size)
            assertEquals("cash_inc_1", restoredCash.single().id)
            assertEquals(TransactionDirection.CREDIT.name, restoredCash.single().direction)

            val restoredOverrides = targetDb.passbookDao().getOverridesSnapshot()
            assertEquals(1, restoredOverrides.size)
            assertEquals("txn_sms:777", restoredOverrides.single().transactionId)
            assertEquals(88_900L, restoredOverrides.single().overriddenAmountPaise)
        }

    private suspend fun writeArchiveFromSourceDb(
        db: PrivateSmsDatabase,
        passphrase: CharArray,
        now: Long,
    ): File {
        val backupId = UUID.randomUUID()
        val archiveFile = tempFolder.newFile("passbook_override_${UUID.randomUUID()}.psmsbak")
        val artifactStore =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                override fun openInputStream(): InputStream = archiveFile.inputStream()
            }
        val dataSource =
            StreamingDeviceBackupDataSource(
                context = application,
                database = db,
                providerGateway = null,
                attachmentCrypto = null,
                createdAtEpochMs = now,
            )
        dataSource.use { ds ->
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
                ds.passbookManualCashExpenses().collect { expense ->
                    writer.writeRecord(NdjsonArchiveRecord.PassbookManualCashExpense(expense))
                }
                ds.passbookTransactionOverrides().collect { overrideRecord ->
                    writer.writeRecord(NdjsonArchiveRecord.PassbookTransactionOverride(overrideRecord))
                }
                writer.flush()
            }
        }
        return archiveFile
    }

    private suspend fun restoreArchiveToTargetDb(
        archiveFile: File,
        passphrase: CharArray,
        db: PrivateSmsDatabase,
    ): RestoreOutcome.Completed {
        val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
        val restoreStore =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { db },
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
        return restoreManager.restoreFromArchiveStream(
            openArchiveStream = { archiveFile.inputStream() },
            credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
            conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
            contentSelection = RestoreContentSelection(),
        ) as RestoreOutcome.Completed
    }
}
