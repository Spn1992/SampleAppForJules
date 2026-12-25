package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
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
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookCurrencyBackupRestoreRoundTripTest {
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
    @Suppress("LongMethod")
    fun encryptedBackupAndRestore_roundTripsMultiCurrencyTransactionsAndMinorUnits() =
        runBlocking {
            val now = 1_765_400_000_000L
            val seededTransactions =
                listOf(
                    seedTransaction(
                        id = "txn_manual_inr",
                        sourceSmsId = "manual_inr",
                        merchant = "Swiggy India",
                        amountMinorUnits = 54_950L,
                        currencyCode = "INR",
                        timestampEpochMs = now - 40_000L,
                    ),
                    seedTransaction(
                        id = "txn_manual_usd",
                        sourceSmsId = "manual_usd",
                        merchant = "OpenAI San Francisco",
                        amountMinorUnits = 2_000L,
                        currencyCode = "USD",
                        timestampEpochMs = now - 30_000L,
                    ),
                    seedTransaction(
                        id = "txn_manual_eur",
                        sourceSmsId = "manual_eur",
                        merchant = "Berlin Metro",
                        amountMinorUnits = 4_567L,
                        currencyCode = "EUR",
                        timestampEpochMs = now - 20_000L,
                    ),
                    seedTransaction(
                        id = "txn_manual_jpy",
                        sourceSmsId = "manual_jpy",
                        merchant = "Tokyo Ramen",
                        amountMinorUnits = 1_500L,
                        currencyCode = "JPY",
                        timestampEpochMs = now - 10_000L,
                    ),
                )
            seedFinanceRows(sourceDb, seededTransactions)

            val passphrase = "multi-currency-roundtrip-pass!".toCharArray()
            val archiveFile = writeFinanceArchiveFromSourceDb(sourceDb, passphrase, now)

            val outcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(4, outcome.summary.financeRecordsMerged)

            val restoredById = targetDb.passbookDao().getTransactionsSnapshot().associateBy { it.id }
            assertEquals(setOf("txn_manual_inr", "txn_manual_usd", "txn_manual_eur", "txn_manual_jpy"), restoredById.keys)

            assertEquals("INR", restoredById.getValue("txn_manual_inr").currencyCode)
            assertEquals(54_950L, restoredById.getValue("txn_manual_inr").amountPaise)

            assertEquals("USD", restoredById.getValue("txn_manual_usd").currencyCode)
            assertEquals(2_000L, restoredById.getValue("txn_manual_usd").amountPaise)

            assertEquals("EUR", restoredById.getValue("txn_manual_eur").currencyCode)
            assertEquals(4_567L, restoredById.getValue("txn_manual_eur").amountPaise)

            assertEquals("JPY", restoredById.getValue("txn_manual_jpy").currencyCode)
            assertEquals(1_500L, restoredById.getValue("txn_manual_jpy").amountPaise)
        }

    @Test
    @Suppress("LongMethod")
    fun exportAndRestore_normalizesLowercaseWhitespaceAndBlankCurrencies() =
        runBlocking {
            val now = 1_765_450_000_000L
            val seededTransactions =
                listOf(
                    seedTransaction(
                        id = "txn_manual_usd_dirty",
                        sourceSmsId = "manual_usd_dirty",
                        merchant = "US Coffee",
                        amountMinorUnits = 575L,
                        currencyCode = "  usd ",
                        timestampEpochMs = now - 30_000L,
                    ),
                    seedTransaction(
                        id = "txn_manual_eur_lower",
                        sourceSmsId = "manual_eur_lower",
                        merchant = "Paris Bakery",
                        amountMinorUnits = 1_290L,
                        currencyCode = "eur",
                        timestampEpochMs = now - 20_000L,
                    ),
                    seedTransaction(
                        id = "txn_manual_jpy_padded",
                        sourceSmsId = "manual_jpy_padded",
                        merchant = "Kyoto Tea",
                        amountMinorUnits = 850L,
                        currencyCode = "\tjpy ",
                        timestampEpochMs = now - 10_000L,
                    ),
                    seedTransaction(
                        id = "txn_manual_blank",
                        sourceSmsId = "manual_blank",
                        merchant = "Local Store",
                        amountMinorUnits = 12_300L,
                        currencyCode = "   ",
                        timestampEpochMs = now,
                    ),
                )
            seedFinanceRows(sourceDb, seededTransactions)

            val passphrase = "normalize-currency-pass!".toCharArray()
            val archiveFile = writeFinanceArchiveFromSourceDb(sourceDb, passphrase, now)

            val outcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(4, outcome.summary.financeRecordsMerged)

            val restoredById = targetDb.passbookDao().getTransactionsSnapshot().associateBy { it.id }
            assertEquals("USD", restoredById.getValue("txn_manual_usd_dirty").currencyCode)
            assertEquals(575L, restoredById.getValue("txn_manual_usd_dirty").amountPaise)

            assertEquals("EUR", restoredById.getValue("txn_manual_eur_lower").currencyCode)
            assertEquals(1_290L, restoredById.getValue("txn_manual_eur_lower").amountPaise)

            assertEquals("JPY", restoredById.getValue("txn_manual_jpy_padded").currencyCode)
            assertEquals(850L, restoredById.getValue("txn_manual_jpy_padded").amountPaise)

            assertEquals("INR", restoredById.getValue("txn_manual_blank").currencyCode)
            assertEquals(12_300L, restoredById.getValue("txn_manual_blank").amountPaise)
        }

    @Test
    @Suppress("LongMethod")
    fun restoreLegacyArchive_withOmittedOrBlankCurrencyField_defaultsToInrWithoutError() =
        runBlocking {
            val now = 1_765_500_000_000L
            val backupId = UUID.randomUUID()
            val passphrase = "legacy-archive-currency-pass!".toCharArray()
            val archiveFile = tempFolder.newFile("legacy_finance_${UUID.randomUUID()}.psmsbak")

            // Write an encrypted .psmsbak archive whose NDJSON payload contains:
            // 1. A legacy finance record JSON that omits the "currency" key altogether.
            // 2. A finance record with whitespace-only "currency".
            // 3. A finance record with lowercase/padded foreign currency "  eur ".
            val legacyNdjson =
                buildString {
                    append(
                        """{"type":"header","schemaVersion":1,"backupId":"$backupId","createdAtEpochMs":$now}""",
                    )
                    append('\n')
                    append(
                        """{"type":"finance","record":{"id":"txn_legacy_omitted","institution":"HDFC Bank","isCredit":false,"amountMinorUnits":75000,"maskedAccountLast4":"1234","timestampEpochMs":${now - 30_000L},"sourceMessageFingerprint":"manual_legacy_omitted","merchantOrPayee":"Legacy Merchant"}}""",
                    )
                    append('\n')
                    append(
                        """{"type":"finance","record":{"id":"txn_legacy_blank","institution":"HDFC Bank","isCredit":false,"amountMinorUnits":42500,"currency":"   ","maskedAccountLast4":"1234","timestampEpochMs":${now - 20_000L},"sourceMessageFingerprint":"manual_legacy_blank","merchantOrPayee":"Blank Currency Merchant"}}""",
                    )
                    append('\n')
                    append(
                        """{"type":"finance","record":{"id":"txn_direct_eur","institution":"HDFC Bank","isCredit":false,"amountMinorUnits":3199,"currency":"  eur ","maskedAccountLast4":"1234","timestampEpochMs":${now - 10_000L},"sourceMessageFingerprint":"manual_direct_eur","merchantOrPayee":"Euro Shop"}}""",
                    )
                    append('\n')
                }

            StreamingBackupEngine().createAndVerifyBackupSuspend(
                destinationStore = fileArtifactStore(archiveFile),
                passphrase = passphrase.copyOf(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2,
                backupId = backupId,
                createdAtEpochMillis = now,
            ) { sink ->
                sink.write(legacyNdjson.toByteArray(StandardCharsets.UTF_8))
                sink.flush()
            }

            val outcome = restoreArchiveToTargetDb(archiveFile, passphrase, targetDb)
            assertEquals(3, outcome.summary.financeRecordsMerged)

            val restoredById = targetDb.passbookDao().getTransactionsSnapshot().associateBy { it.id }
            assertEquals("INR", restoredById.getValue("txn_legacy_omitted").currencyCode)
            assertEquals(75_000L, restoredById.getValue("txn_legacy_omitted").amountPaise)

            assertEquals("INR", restoredById.getValue("txn_legacy_blank").currencyCode)
            assertEquals(42_500L, restoredById.getValue("txn_legacy_blank").amountPaise)

            assertEquals("EUR", restoredById.getValue("txn_direct_eur").currencyCode)
            assertEquals(3_199L, restoredById.getValue("txn_direct_eur").amountPaise)
        }

    @Test
    fun replaceFinanceTransactions_normalizesDirectRestoreRecordsAndPreservesMinorUnits() =
        runBlocking {
            val now = 1_765_550_000_000L
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            restoreStore.replaceFinanceTransactions(
                listOf(
                    FinanceTransactionRecord(
                        id = "txn_manual_jpy_direct",
                        institution = "SBI",
                        isCredit = false,
                        amountMinorUnits = 2_400L,
                        currency = " jpy ",
                        maskedAccountLast4 = "5678",
                        timestampEpochMs = now - 2_000L,
                        sourceMessageFingerprint = "manual_jpy_direct",
                        merchantOrPayee = "Osaka Cafe",
                    ),
                    FinanceTransactionRecord(
                        id = "txn_manual_empty_direct",
                        institution = "SBI",
                        isCredit = false,
                        amountMinorUnits = 19_900L,
                        currency = "",
                        maskedAccountLast4 = "5678",
                        timestampEpochMs = now - 1_000L,
                        sourceMessageFingerprint = "manual_empty_direct",
                        merchantOrPayee = "Mumbai Store",
                    ),
                ),
            )

            val persisted = targetDb.passbookDao().getTransactionsSnapshot().associateBy { it.id }
            assertEquals("JPY", persisted.getValue("txn_manual_jpy_direct").currencyCode)
            assertEquals(2_400L, persisted.getValue("txn_manual_jpy_direct").amountPaise)
            assertEquals("INR", persisted.getValue("txn_manual_empty_direct").currencyCode)
            assertEquals(19_900L, persisted.getValue("txn_manual_empty_direct").amountPaise)
        }

    @Test
    @Suppress("LongMethod")
    fun replaceFinanceTransactions_ignoresNonInrBalancesAndLimitsWhenRebuildingAccountSnapshots() =
        runBlocking {
            val now = 1_765_600_000_000L
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            restoreStore.replaceFinanceTransactions(
                listOf(
                    FinanceTransactionRecord(
                        id = "txn_bank_inr",
                        institution = "HDFC Bank",
                        isCredit = false,
                        amountMinorUnits = 50_000L,
                        currency = "INR",
                        maskedAccountLast4 = "1234",
                        timestampEpochMs = now - 30_000L,
                        sourceMessageFingerprint = "sms_bank_inr",
                        merchantOrPayee = "Swiggy",
                        availableBalancePaise = 5_000_000L,
                        accountKind = AccountKind.BANK_ACCOUNT.name,
                    ),
                    FinanceTransactionRecord(
                        id = "txn_bank_usd_legacy",
                        institution = "HDFC Bank",
                        isCredit = false,
                        amountMinorUnits = 2_000L,
                        currency = "USD",
                        maskedAccountLast4 = "1234",
                        timestampEpochMs = now - 20_000L,
                        sourceMessageFingerprint = "sms_bank_usd_legacy",
                        merchantOrPayee = "OpenAI",
                        availableBalancePaise = 99_999L,
                        accountKind = AccountKind.BANK_ACCOUNT.name,
                    ),
                    FinanceTransactionRecord(
                        id = "txn_bank_usd_only",
                        institution = "ICICI Bank",
                        isCredit = false,
                        amountMinorUnits = 3_500L,
                        currency = "USD",
                        maskedAccountLast4 = "7788",
                        timestampEpochMs = now - 15_000L,
                        sourceMessageFingerprint = "sms_bank_usd_only",
                        merchantOrPayee = "Foreign ATM",
                        availableBalancePaise = 400_000L,
                        accountKind = AccountKind.BANK_ACCOUNT.name,
                    ),
                    FinanceTransactionRecord(
                        id = "txn_cc_inr",
                        institution = "HDFC Credit Card",
                        isCredit = false,
                        amountMinorUnits = 100_000L,
                        currency = "INR",
                        maskedAccountLast4 = "4821",
                        timestampEpochMs = now - 10_000L,
                        sourceMessageFingerprint = "sms_cc_inr",
                        merchantOrPayee = "Amazon",
                        availableLimitAfterPaise = 12_000_000L,
                        accountKind = AccountKind.CREDIT_CARD.name,
                    ),
                    FinanceTransactionRecord(
                        id = "txn_cc_eur_legacy",
                        institution = "HDFC Credit Card",
                        isCredit = false,
                        amountMinorUnits = 1_500L,
                        currency = "EUR",
                        maskedAccountLast4 = "4821",
                        timestampEpochMs = now - 5_000L,
                        sourceMessageFingerprint = "sms_cc_eur_legacy",
                        merchantOrPayee = "Spotify EU",
                        availableLimitAfterPaise = 88_888L,
                        accountKind = AccountKind.CREDIT_CARD.name,
                    ),
                ),
            )

            val accountsByLast4 = targetDb.passbookDao().getAccountsSnapshot().associateBy { it.last4 }
            assertEquals(5_000_000L, accountsByLast4.getValue("1234").reportedBalancePaise)
            assertNull(accountsByLast4.getValue("7788").reportedBalancePaise)
            assertEquals(12_000_000L, accountsByLast4.getValue("4821").availableCreditLimitPaise)
        }

    private suspend fun seedFinanceRows(
        db: PrivateSmsDatabase,
        transactions: List<FinancialTransactionEntity>,
    ) {
        val dao = db.passbookDao()
        val smsMetas =
            transactions.map { tx ->
                SmsMessageMetaEntity(
                    smsId = tx.sourceSmsId,
                    senderAddress = tx.institution,
                    previewBody = "",
                    timestampEpochMillis = tx.occurredAtEpochMillis,
                    simSlot = 1,
                    category = SmsCategory.TRANSACTIONS.name,
                    createdAt = tx.createdAt,
                    updatedAt = tx.updatedAt,
                )
            }
        val accounts =
            transactions
                .distinctBy { it.accountId }
                .map { tx ->
                    FinancialAccountEntity(
                        accountId = tx.accountId,
                        institution = tx.institution,
                        displayName = "${tx.institution} •••• ${tx.last4}",
                        accountKind = tx.accountKind,
                        last4 = tx.last4,
                        reportedBalancePaise = null,
                        availableCreditLimitPaise = null,
                        cycleUpiSpendPaise = 0L,
                        lastSmsTimestampMillis = tx.occurredAtEpochMillis,
                        lastSmsId = tx.sourceSmsId,
                        createdAt = tx.createdAt,
                        updatedAt = tx.updatedAt,
                    )
                }
        dao.insertSmsMessagesIgnore(smsMetas)
        dao.upsertAccounts(accounts)
        dao.upsertTransactions(transactions)
    }

    @Suppress("LongParameterList")
    private fun seedTransaction(
        id: String,
        sourceSmsId: String,
        merchant: String,
        amountMinorUnits: Long,
        currencyCode: String,
        timestampEpochMs: Long,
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
            rrn = null,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountMinorUnits,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = timestampEpochMs,
            paymentRail = PaymentRail.CARD,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = null,
            availableLimitAfterPaise = null,
            confidence = 1.0f,
            userOverridden = false,
            createdAt = timestampEpochMs,
            updatedAt = timestampEpochMs,
            currencyCode = currencyCode,
        )

    private suspend fun writeFinanceArchiveFromSourceDb(
        db: PrivateSmsDatabase,
        passphrase: CharArray,
        now: Long,
    ): File {
        val backupId = UUID.randomUUID()
        val archiveFile = tempFolder.newFile("passbook_currency_${UUID.randomUUID()}.psmsbak")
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
                destinationStore = fileArtifactStore(archiveFile),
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
                ds.financeTransactions().collect { finance ->
                    writer.writeRecord(NdjsonArchiveRecord.Finance(finance))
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
        conflictPolicy: ConflictResolutionPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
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
            conflictPolicy = conflictPolicy,
        ) as RestoreOutcome.Completed
    }

    private fun fileArtifactStore(archiveFile: File): BackupArtifactStore =
        object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

            override fun openOutputStream(): OutputStream = archiveFile.outputStream()

            override fun openInputStream(): InputStream = archiveFile.inputStream()
        }
}
