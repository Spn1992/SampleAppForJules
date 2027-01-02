package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedFinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedStatementBatchEntity
import com.mysmsapp.privatesms.core.database.PassbookCsvImportDao
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookManualCashExpenseWireRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import io.mockk.every
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1074ReceiptBackupExportQueryAndChecksumTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDir: File
    private lateinit var vaultCrypto: PassbookReceiptVaultCrypto
    private val baseNowMs = 1_798_500_000_000L

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
        vaultDir = tempFolder.newFolder("n1074_receipt_vault")
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        vaultCrypto = PassbookReceiptVaultCrypto.createForTest(vaultDir, key)
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun passbookReceiptAttachments_usesScopedIdQueriesWithoutFullSnapshots() =
        runBlocking {
            seedSmsTransaction("txn_sms_1", "sms_1")
            seedCsvTransaction("csv_txn_1")
            seedManualCashExpense("manual_cash_1")

            val smsBytes = "%PDF-1.4\nsms-receipt\n%%EOF".encodeToByteArray()
            val csvBytes = "%PDF-1.4\ncsv-receipt\n%%EOF".encodeToByteArray()
            val cashBytes = "%PDF-1.4\ncash-receipt\n%%EOF".encodeToByteArray()
            val orphanBytes = "%PDF-1.4\norphan-receipt\n%%EOF".encodeToByteArray()

            // Seed with same createdAt on two rows to confirm (created_at_epoch_millis ASC, attachment_id ASC) ordering.
            seedReceipt("rcpt_b_csv", "csv_txn_1", csvBytes, createdAt = baseNowMs + 100L)
            seedReceipt("rcpt_a_sms", "txn_sms_1", smsBytes, createdAt = baseNowMs + 100L)
            seedReceipt("rcpt_c_cash", "manual_cash_1", cashBytes, createdAt = baseNowMs + 200L)
            seedReceipt("rcpt_d_orphan", "deleted_txn_99", orphanBytes, createdAt = baseNowMs + 50L)

            val counters = SpyDaoCounters()
            val spiedDb = buildSpiedDatabase(counters)
            val dataSource = createDataSource(spiedDb, vaultCrypto)

            val exported = dataSource.passbookReceiptAttachments().toList()

            assertEquals(listOf("rcpt_a_sms", "rcpt_b_csv", "rcpt_c_cash"), exported.map { it.attachmentId })
            assertEquals(0, counters.smsFullSnapshotCalls.get())
            assertEquals(0, counters.csvFullSnapshotCalls.get())
            assertEquals(1, counters.smsExistingIdCalls.get())
            assertEquals(1, counters.csvExistingIdCalls.get())
            assertEquals(1, counters.manualExpenseKeyCalls.get())
            assertEquals(
                setOf("txn_sms_1", "csv_txn_1", "manual_cash_1", "deleted_txn_99"),
                counters.smsQueriedIds.flatten().toSet(),
            )
            assertEquals(
                setOf("csv_txn_1", "manual_cash_1", "deleted_txn_99"),
                counters.csvQueriedIds.flatten().toSet(),
            )
            assertArrayEquals(smsBytes, Base64.getDecoder().decode(exported[0].payloadBase64))
            assertArrayEquals(csvBytes, Base64.getDecoder().decode(exported[1].payloadBase64))
            assertArrayEquals(cashBytes, Base64.getDecoder().decode(exported[2].payloadBase64))
        }

    @Test
    fun passbookReceiptAttachments_shortCircuitsCsvAndManualLookupsWhenResolvedEarly() =
        runBlocking {
            seedSmsTransaction("txn_sms_only", "sms_only")
            seedReceipt("rcpt_sms_only", "txn_sms_only", "%PDF-1.4\nsms-only\n%%EOF".encodeToByteArray())

            val smsOnlyCounters = SpyDaoCounters()
            val smsOnlyExported =
                createDataSource(buildSpiedDatabase(smsOnlyCounters), vaultCrypto)
                    .passbookReceiptAttachments()
                    .toList()

            assertEquals(listOf("rcpt_sms_only"), smsOnlyExported.map { it.attachmentId })
            assertEquals(1, smsOnlyCounters.smsExistingIdCalls.get())
            assertEquals(0, smsOnlyCounters.csvExistingIdCalls.get())
            assertEquals(0, smsOnlyCounters.manualExpenseKeyCalls.get())

            seedCsvTransaction("csv_txn_only")
            seedReceipt("rcpt_csv_second", "csv_txn_only", "%PDF-1.4\ncsv-only\n%%EOF".encodeToByteArray())

            val smsAndCsvCounters = SpyDaoCounters()
            val smsAndCsvExported =
                createDataSource(buildSpiedDatabase(smsAndCsvCounters), vaultCrypto)
                    .passbookReceiptAttachments()
                    .toList()

            assertEquals(setOf("rcpt_sms_only", "rcpt_csv_second"), smsAndCsvExported.map { it.attachmentId }.toSet())
            assertEquals(1, smsAndCsvCounters.smsExistingIdCalls.get())
            assertEquals(1, smsAndCsvCounters.csvExistingIdCalls.get())
            assertEquals(listOf(listOf("csv_txn_only")), smsAndCsvCounters.csvQueriedIds)
            assertEquals(0, smsAndCsvCounters.manualExpenseKeyCalls.get())
        }

    @Test
    fun passbookReceiptAttachments_validatesChecksumsBeforeDecryptionCanonicalizesUppercaseAndSkipsTampered() =
        runBlocking {
            seedSmsTransaction("txn_sms_chk", "sms_chk")
            val validLowerBytes = "%PDF-1.4\nvalid-lower\n%%EOF".encodeToByteArray()
            val validUpperBytes = "%PDF-1.4\nvalid-upper\n%%EOF".encodeToByteArray()
            val blankShaBytes = "%PDF-1.4\nblank-sha\n%%EOF".encodeToByteArray()
            val paddedShaBytes = "%PDF-1.4\npadded-sha\n%%EOF".encodeToByteArray()
            val tamperedBytes = "%PDF-1.4\ntampered\n%%EOF".encodeToByteArray()

            val expectedUpperHex = PassbookReceiptVaultCrypto.computeSha256Hex(validUpperBytes)
            val expectedPaddedHex = PassbookReceiptVaultCrypto.computeSha256Hex(paddedShaBytes)

            seedReceipt("rcpt_1_lower", "txn_sms_chk", validLowerBytes, createdAt = baseNowMs + 1L)
            seedReceipt(
                attachmentId = "rcpt_2_upper",
                transactionId = "txn_sms_chk",
                bytes = validUpperBytes,
                createdAt = baseNowMs + 2L,
                sha256Override = expectedUpperHex.uppercase(Locale.ROOT),
            )
            seedReceipt(
                attachmentId = "rcpt_3_blank",
                transactionId = "txn_sms_chk",
                bytes = blankShaBytes,
                createdAt = baseNowMs + 3L,
                sha256Override = "   ",
            )
            seedReceipt(
                attachmentId = "rcpt_4_padded",
                transactionId = "txn_sms_chk",
                bytes = paddedShaBytes,
                createdAt = baseNowMs + 4L,
                sha256Override = " $expectedPaddedHex ",
            )
            val tamperedStored =
                seedReceipt("rcpt_5_tampered", "txn_sms_chk", tamperedBytes, createdAt = baseNowMs + 5L)
            val tamperedFile = vaultCrypto.resolveSafeReceiptFile(tamperedStored.relativeFilePath)
            val corrupted = tamperedFile.readBytes().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0xFF).toByte() }
            tamperedFile.writeBytes(corrupted)

            val spiedCrypto = spyk(vaultCrypto)
            val exported = createDataSource(database, spiedCrypto).passbookReceiptAttachments().toList()

            assertEquals(listOf("rcpt_1_lower", "rcpt_2_upper"), exported.map { it.attachmentId })
            assertEquals(PassbookReceiptVaultCrypto.computeSha256Hex(validLowerBytes), exported[0].sha256Hex)
            assertEquals(expectedUpperHex, exported[1].sha256Hex)
            assertArrayEquals(validUpperBytes, Base64.getDecoder().decode(exported[1].payloadBase64))

            // Blank and padded checksums must be rejected before disk I/O / decryption.
            verify(exactly = 0) { spiedCrypto.decryptReceipt(any(), eq("rcpt_3_blank"), any(), any()) }
            verify(exactly = 0) { spiedCrypto.decryptReceipt(any(), eq("rcpt_4_padded"), any(), any()) }
            verify(exactly = 1) { spiedCrypto.decryptReceipt(any(), eq("rcpt_1_lower"), any(), any()) }
            verify(exactly = 1) { spiedCrypto.decryptReceipt(any(), eq("rcpt_2_upper"), any(), any()) }
            verify(exactly = 1) { spiedCrypto.decryptReceipt(any(), eq("rcpt_5_tampered"), any(), any()) }
        }

    @Test
    fun passbookReceiptAttachmentMetadata_usesScopedIdQueriesExcludesOrphansAndSkipsDecryption() =
        runBlocking {
            seedSmsTransaction("txn_meta_sms", "sms_meta_1")
            seedCsvTransaction("csv_meta_1")
            seedManualCashExpense("manual_meta_1")

            val smsBytes = "%PDF-1.4\nmeta-sms\n%%EOF".encodeToByteArray()
            val csvBytes = "%PDF-1.4\nmeta-csv\n%%EOF".encodeToByteArray()
            val cashBytes = "%PDF-1.4\nmeta-cash\n%%EOF".encodeToByteArray()
            val orphanBytes = "%PDF-1.4\nmeta-orphan\n%%EOF".encodeToByteArray()

            seedReceipt("rcpt_m_b_csv", "csv_meta_1", csvBytes, createdAt = baseNowMs + 100L)
            seedReceipt("rcpt_m_a_sms", "txn_meta_sms", smsBytes, createdAt = baseNowMs + 100L)
            seedReceipt("rcpt_m_c_cash", "manual_meta_1", cashBytes, createdAt = baseNowMs + 200L)
            seedReceipt("rcpt_m_d_orphan", "deleted_meta_99", orphanBytes, createdAt = baseNowMs + 50L)

            val counters = SpyDaoCounters()
            val spiedCrypto = spyk(vaultCrypto)
            val exported = createDataSource(buildSpiedDatabase(counters), spiedCrypto).passbookReceiptAttachmentMetadata().toList()

            assertEquals(listOf("rcpt_m_a_sms", "rcpt_m_b_csv", "rcpt_m_c_cash"), exported.map { it.attachmentId })
            assertEquals(
                listOf(smsBytes.size.toLong(), csvBytes.size.toLong(), cashBytes.size.toLong()),
                exported.map { it.plaintextByteSize },
            )
            assertEquals(0, counters.smsFullSnapshotCalls.get())
            assertEquals(0, counters.csvFullSnapshotCalls.get())
            assertEquals(1, counters.smsExistingIdCalls.get())
            assertEquals(1, counters.csvExistingIdCalls.get())
            assertEquals(1, counters.manualExpenseKeyCalls.get())
            verify(exactly = 0) { spiedCrypto.decryptReceipt(any(), any(), any(), any()) }
        }

    @Test
    fun passbookReceiptAttachmentMetadata_shortCircuitsLookupsAndCanonicalizesValidChecksumsOnly() =
        runBlocking {
            seedSmsTransaction("txn_meta_only", "sms_meta_only")
            val validUpperBytes = "%PDF-1.4\nmeta-upper\n%%EOF".encodeToByteArray()
            val expectedUpperHex = PassbookReceiptVaultCrypto.computeSha256Hex(validUpperBytes)
            val storedUpper =
                seedReceipt(
                    attachmentId = "rcpt_meta_upper",
                    transactionId = "txn_meta_only",
                    bytes = validUpperBytes,
                    createdAt = baseNowMs + 1L,
                    sha256Override = expectedUpperHex.uppercase(Locale.ROOT),
                )
            seedReceipt(
                attachmentId = "rcpt_meta_blank",
                transactionId = "txn_meta_only",
                bytes = "%PDF-1.4\nblank\n%%EOF".encodeToByteArray(),
                createdAt = baseNowMs + 2L,
                sha256Override = "   ",
            )
            seedReceipt(
                attachmentId = "rcpt_meta_padded",
                transactionId = "txn_meta_only",
                bytes = "%PDF-1.4\npadded\n%%EOF".encodeToByteArray(),
                createdAt = baseNowMs + 3L,
                sha256Override = " $expectedUpperHex ",
            )

            val counters = SpyDaoCounters()
            val spiedCrypto = spyk(vaultCrypto)
            val exported = createDataSource(buildSpiedDatabase(counters), spiedCrypto).passbookReceiptAttachmentMetadata().toList()

            assertEquals(1, exported.size)
            assertEquals("rcpt_meta_upper", exported.single().attachmentId)
            assertEquals(expectedUpperHex, exported.single().sha256Hex)
            assertEquals(storedUpper.plaintextByteSize, exported.single().plaintextByteSize)
            assertEquals(1, counters.smsExistingIdCalls.get())
            assertEquals(0, counters.csvExistingIdCalls.get())
            assertEquals(0, counters.manualExpenseKeyCalls.get())
            verify(exactly = 0) { spiedCrypto.decryptReceipt(any(), any(), any(), any()) }
        }

    private fun createDataSource(
        db: PrivateSmsDatabase,
        crypto: PassbookReceiptVaultCrypto,
    ): StreamingDeviceBackupDataSource =
        StreamingDeviceBackupDataSource(
            context = application,
            database = db,
            providerGateway = null,
            attachmentCrypto = null,
            createdAtEpochMs = baseNowMs,
            receiptVaultCrypto = crypto,
        )

    private fun buildSpiedDatabase(counters: SpyDaoCounters): PrivateSmsDatabase {
        val realPassbookDao = database.passbookDao()
        val realCsvDao = database.passbookCsvImportDao()
        val realMetaDao = database.appMetadataDao()

        val guardedPassbookDao =
            object : PassbookDao by realPassbookDao {
                override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> {
                    counters.smsFullSnapshotCalls.incrementAndGet()
                    throw AssertionError("passbookReceiptAttachments must not call PassbookDao.getTransactionsSnapshot()")
                }

                override suspend fun getExistingTransactionIds(transactionIds: List<String>): List<String> {
                    counters.smsExistingIdCalls.incrementAndGet()
                    counters.smsQueriedIds.add(transactionIds)
                    return realPassbookDao.getExistingTransactionIds(transactionIds)
                }
            }

        val guardedCsvDao =
            object : PassbookCsvImportDao by realCsvDao {
                override suspend fun getAllTransactionsSnapshot(): List<ImportedFinancialTransactionEntity> {
                    counters.csvFullSnapshotCalls.incrementAndGet()
                    throw AssertionError("passbookReceiptAttachments must not call PassbookCsvImportDao.getAllTransactionsSnapshot()")
                }

                override suspend fun getExistingTransactionIds(transactionIds: List<String>): List<String> {
                    counters.csvExistingIdCalls.incrementAndGet()
                    counters.csvQueriedIds.add(transactionIds)
                    return realCsvDao.getExistingTransactionIds(transactionIds)
                }
            }

        val countingMetaDao =
            object : AppMetadataDao by realMetaDao {
                override suspend fun getByKey(key: String): AppMetadataEntity? {
                    if (key == PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES) {
                        counters.manualExpenseKeyCalls.incrementAndGet()
                    }
                    return realMetaDao.getByKey(key)
                }
            }

        return spyk(database).also { spied ->
            every { spied.passbookDao() } returns guardedPassbookDao
            every { spied.passbookCsvImportDao() } returns guardedCsvDao
            every { spied.appMetadataDao() } returns countingMetaDao
        }
    }

    private suspend fun seedSmsTransaction(
        transactionId: String,
        sourceSmsId: String,
    ) {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = sourceSmsId,
                    senderAddress = "AD-HDFCBK-T",
                    previewBody = "INR 300 debited",
                    timestampEpochMillis = baseNowMs,
                    simSlot = 0,
                    category = "TRANSACTIONS",
                    createdAt = baseNowMs,
                    updatedAt = baseNowMs,
                ),
            ),
        )
        database.passbookDao().upsertTransactions(
            listOf(
                FinancialTransactionEntity(
                    id = transactionId,
                    sourceSmsId = sourceSmsId,
                    pairedSourceSmsId = null,
                    accountId = "acct_hdfc_4321",
                    counterpartyAccountId = null,
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4321",
                    counterpartyLast4 = null,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = null,
                    rrn = null,
                    merchantRaw = "COFFEE",
                    merchantNormalized = "coffee",
                    merchantDisplayName = "Coffee",
                    amountPaise = 30_000L,
                    maxMandateCapPaise = null,
                    scheduledDebitEpochMillis = null,
                    occurredAtEpochMillis = baseNowMs,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                    reportedBalanceAfterPaise = null,
                    availableLimitAfterPaise = null,
                    confidence = 0.95f,
                    userOverridden = false,
                    createdAt = baseNowMs,
                    updatedAt = baseNowMs,
                    currencyCode = "INR",
                    parsedAmountPaise = 30_000L,
                ),
            ),
        )
    }

    private suspend fun seedCsvTransaction(transactionId: String) {
        database.passbookCsvImportDao().commitBatch(
            batch =
                ImportedStatementBatchEntity(
                    batchId = "batch_$transactionId",
                    fileName = "statement.csv",
                    sourcePreset = "GENERIC",
                    totalRows = 1,
                    importedCount = 1,
                    duplicateSkippedCount = 0,
                    errorCount = 0,
                    importedAtEpochMillis = baseNowMs,
                ),
            transactions =
                listOf(
                    ImportedFinancialTransactionEntity(
                        id = transactionId,
                        batchId = "batch_$transactionId",
                        rowNumber = 1,
                        accountId = "acct_hdfc_4321",
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "4321",
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        rrn = null,
                        merchantRaw = "CSV SHOP",
                        merchantNormalized = "csv shop",
                        merchantDisplayName = "CSV Shop",
                        amountPaise = 45_000L,
                        occurredAtEpochMillis = baseNowMs,
                        paymentRail = PaymentRail.UPI,
                        direction = TransactionDirection.DEBIT,
                        currencyCode = "INR",
                        categoryName = null,
                        tagsSerialized = "",
                        note = null,
                        createdAtEpochMillis = baseNowMs,
                        updatedAtEpochMillis = baseNowMs,
                    ),
                ),
        )
    }

    private suspend fun seedManualCashExpense(expenseId: String) {
        val encoded =
            PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(
                listOf(
                    PassbookManualCashExpenseWireRecord(
                        id = expenseId,
                        merchantName = "Cash Cafe",
                        amountPaise = 20_000L,
                        category = null,
                        occurredAtEpochMillis = baseNowMs,
                        note = "",
                        tags = emptyList(),
                        updatedAtEpochMillis = baseNowMs,
                    ),
                ),
            )
        database.appMetadataDao().upsert(
            AppMetadataEntity(
                metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES,
                metadataValue = encoded,
                createdAtEpochMillis = baseNowMs,
                updatedAtEpochMillis = baseNowMs,
            ),
        )
    }

    private suspend fun seedReceipt(
        attachmentId: String,
        transactionId: String,
        bytes: ByteArray,
        createdAt: Long = baseNowMs,
        sha256Override: String? = null,
    ): PassbookReceiptAttachmentEntity {
        val stored =
            vaultCrypto.encryptAndStore(
                attachmentId = attachmentId,
                mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                plaintextBytes = bytes,
            )
        val entity =
            PassbookReceiptAttachmentEntity(
                attachmentId = attachmentId,
                transactionId = transactionId,
                displayName = "$attachmentId.pdf",
                mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                relativeFilePath = stored.relativeFilePath,
                plaintextByteSize = stored.plaintextByteSize,
                encryptedByteSize = stored.encryptedByteSize,
                sha256Hex = sha256Override ?: stored.sha256Hex,
                createdAtEpochMillis = createdAt,
                updatedAtEpochMillis = createdAt,
            )
        database.passbookReceiptAttachmentDao().upsert(entity)
        return entity
    }
}

private class SpyDaoCounters {
    val smsFullSnapshotCalls = AtomicInteger(0)
    val csvFullSnapshotCalls = AtomicInteger(0)
    val smsExistingIdCalls = AtomicInteger(0)
    val csvExistingIdCalls = AtomicInteger(0)
    val manualExpenseKeyCalls = AtomicInteger(0)
    val smsQueriedIds = ArrayList<List<String>>()
    val csvQueriedIds = ArrayList<List<String>>()
}
