package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookManualCashExpenseWireRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SmsCategory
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

    @Test
    fun exportAndRestore_preservesParsedAmountPaiseAndAmountOverrideState() =
        runBlocking {
            val now = 1_765_250_000_000L
            sourceDb.passbookDao().insertSmsMessagesIgnore(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "manual_sms_override_1",
                        senderAddress = "HDFCBK",
                        previewBody = "Spent INR 1200.00 at Coffee House",
                        timestampEpochMillis = now,
                        simSlot = 1,
                        category = SmsCategory.TRANSACTIONS.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                ),
            )
            sourceDb.passbookDao().upsertTransactions(
                listOf(
                    sampleOverriddenFinanceEntity(
                        id = "manual_txn_override_1",
                        sourceSmsId = "manual_sms_override_1",
                        amountPaise = 85_000L,
                        parsedAmountPaise = 120_000L,
                        now = now,
                    ),
                ),
            )

            val passphrase = "passbook-parsed-amount-pass!".toCharArray()
            val archiveFile = writeArchiveFromSourceDb(sourceDb, passphrase, now)
            val outcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)

            assertEquals(1, outcome.summary.financeRecordsMerged)
            val restored = targetDb.passbookDao().getTransactionsSnapshot().single()
            assertEquals("manual_txn_override_1", restored.id)
            assertEquals(85_000L, restored.amountPaise)
            assertEquals(120_000L, restored.parsedAmountPaise)
            assertTrue(restored.userOverridden)
            val domain = restored.toDomain()
            assertTrue(domain.hasAmountOverride)
            assertEquals(120_000L, domain.effectiveParsedAmountPaise)
        }

    @Test
    fun restore_normalizesNonPositiveParsedAmountPaiseToNull() =
        runBlocking {
            val now = 1_765_260_000_000L
            val passphrase = "passbook-invalid-parsed-amount!".toCharArray()
            val archiveFile =
                writeFinanceRecordsArchive(
                    records =
                        listOf(
                            FinanceTransactionRecord(
                                id = "manual_txn_zero_parsed",
                                institution = "HDFC",
                                isCredit = false,
                                amountMinorUnits = 50_000L,
                                maskedAccountLast4 = "4821",
                                timestampEpochMs = now,
                                sourceMessageFingerprint = "manual_sms_zero_parsed",
                                merchantOrPayee = "Bakery",
                                parsedAmountPaise = 0L,
                            ),
                            FinanceTransactionRecord(
                                id = "manual_txn_negative_parsed",
                                institution = "HDFC",
                                isCredit = false,
                                amountMinorUnits = 75_000L,
                                maskedAccountLast4 = "4821",
                                timestampEpochMs = now + 1_000L,
                                sourceMessageFingerprint = "manual_sms_negative_parsed",
                                merchantOrPayee = "Bookstore",
                                parsedAmountPaise = -500L,
                            ),
                        ),
                    passphrase = passphrase,
                    now = now,
                )

            val outcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(2, outcome.summary.financeRecordsMerged)
            val restoredById = targetDb.passbookDao().getTransactionsSnapshot().associateBy { it.id }
            val zeroParsed = restoredById.getValue("manual_txn_zero_parsed")
            val negativeParsed = restoredById.getValue("manual_txn_negative_parsed")
            assertNull(zeroParsed.parsedAmountPaise)
            assertFalse(zeroParsed.toDomain().hasAmountOverride)
            assertNull(negativeParsed.parsedAmountPaise)
            assertFalse(negativeParsed.toDomain().hasAmountOverride)
        }

    private fun sampleOverriddenFinanceEntity(
        id: String,
        sourceSmsId: String,
        amountPaise: Long,
        parsedAmountPaise: Long?,
        now: Long,
    ): FinancialTransactionEntity =
        FinancialTransactionEntity(
            id = id,
            sourceSmsId = sourceSmsId,
            pairedSourceSmsId = null,
            accountId = "bank_account_hdfc_4821",
            counterpartyAccountId = null,
            institution = "HDFC",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            counterpartyLast4 = null,
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = null,
            rrn = "123456789012",
            merchantRaw = "Coffee House",
            merchantNormalized = "coffee house",
            merchantDisplayName = "Coffee House",
            amountPaise = amountPaise,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = now,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = 450_000L,
            availableLimitAfterPaise = null,
            confidence = 0.99f,
            userOverridden = true,
            createdAt = now,
            updatedAt = now,
            parsedAmountPaise = parsedAmountPaise,
        )

    private suspend fun writeFinanceRecordsArchive(
        records: List<FinanceTransactionRecord>,
        passphrase: CharArray,
        now: Long,
    ): File {
        val backupId = UUID.randomUUID()
        val archiveFile = tempFolder.newFile("passbook_finance_${UUID.randomUUID()}.psmsbak")
        val artifactStore =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                override fun openInputStream(): InputStream = archiveFile.inputStream()
            }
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
            records.forEach { record ->
                writer.writeRecord(NdjsonArchiveRecord.Finance(record))
            }
            writer.flush()
        }
        return archiveFile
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
                ds.financeTransactions().collect { financeTx ->
                    writer.writeRecord(NdjsonArchiveRecord.Finance(financeTx))
                }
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
