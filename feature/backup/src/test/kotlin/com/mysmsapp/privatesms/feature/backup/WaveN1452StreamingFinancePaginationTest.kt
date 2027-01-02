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
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentDao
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
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1452StreamingFinancePaginationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDir: File
    private lateinit var vaultCrypto: PassbookReceiptVaultCrypto
    private val baseNowMs = 1_799_000_000_000L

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
        vaultDir = tempFolder.newFolder("n1452_receipt_vault")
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
    fun financeAndCsvStreams_paginateWithoutCallingFullSnapshotsAndDoNotCacheUnboundedList() =
        runBlocking {
            seedFinanceTransactions(count = 5)
            seedCsvBatchesAndTransactions(batchCount = 5, txCount = 5)

            val counters = PaginationSpyCounters()
            val spiedDb = buildSpiedDatabase(counters)
            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = spiedDb,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = baseNowMs,
                    receiptVaultCrypto = vaultCrypto,
                ).apply { passbookPageSize = 2 }

            val firstRunFinance = dataSource.financeTransactions().toList()
            val secondRunFinance = dataSource.financeTransactions().toList()
            val csvBatches = dataSource.passbookCsvImportBatches().toList()
            val csvTxs = dataSource.passbookCsvImportedTransactions().toList()

            assertEquals(listOf("tx_5", "tx_4", "tx_3", "tx_2", "tx_1"), firstRunFinance.map { it.id })
            assertEquals(firstRunFinance.map { it.id }, secondRunFinance.map { it.id })
            assertEquals(listOf("batch_5", "batch_4", "batch_3", "batch_2", "batch_1"), csvBatches.map { it.batchId })
            assertEquals(listOf("csv_5", "csv_4", "csv_3", "csv_2", "csv_1"), csvTxs.map { it.id })

            assertEquals(0, counters.fullFinanceSnapshotCalls.get())
            assertEquals(0, counters.fullCsvBatchSnapshotCalls.get())
            assertEquals(0, counters.fullCsvTxSnapshotCalls.get())
            assertTrue("Expected multi-page finance reads across two streams", counters.pagedFinanceCalls.get() >= 6)
            assertEquals(3, counters.pagedCsvBatchCalls.get())
            assertEquals(3, counters.pagedCsvTxCalls.get())
        }

    @Test
    fun receiptStreams_paginateAcrossPagesWithoutCallingGetAllSnapshotAndReadManualMetadataOnce() =
        runBlocking {
            seedManualCashExpenses(listOf("cash_1", "cash_2", "cash_3", "cash_4", "cash_5"))
            val payload = "%PDF-1.4\npaged-receipt\n%%EOF".encodeToByteArray()
            for (i in 1..5) {
                seedReceipt(
                    attachmentId = "rcpt_$i",
                    transactionId = "cash_$i",
                    bytes = payload,
                    createdAt = baseNowMs + i * 100L,
                )
            }

            val counters = PaginationSpyCounters()
            val spiedDb = buildSpiedDatabase(counters)
            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = spiedDb,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = baseNowMs,
                    receiptVaultCrypto = vaultCrypto,
                ).apply { passbookPageSize = 2 }

            val metadata = dataSource.passbookReceiptAttachmentMetadata().toList()
            val attachments = dataSource.passbookReceiptAttachments().toList()

            assertEquals(listOf("rcpt_1", "rcpt_2", "rcpt_3", "rcpt_4", "rcpt_5"), metadata.map { it.attachmentId })
            assertEquals(listOf("rcpt_1", "rcpt_2", "rcpt_3", "rcpt_4", "rcpt_5"), attachments.map { it.attachmentId })
            assertEquals(0, counters.fullReceiptSnapshotCalls.get())
            assertEquals(6, counters.pagedReceiptCalls.get())
            assertEquals(2, counters.manualExpenseKeyCalls.get())
        }

    private suspend fun seedFinanceTransactions(count: Int) {
        val dao = database.passbookDao()
        val sms =
            (1..count).map { i ->
                val ts = baseNowMs + i * 1_000L
                SmsMessageMetaEntity(
                    smsId = "sms_$i",
                    senderAddress = "HDFCBK",
                    previewBody = "Debited Rs $i",
                    timestampEpochMillis = ts,
                    simSlot = 0,
                    category = "FINANCE",
                    createdAt = ts,
                    updatedAt = ts,
                )
            }
        dao.upsertSmsMessages(sms)
        dao.upsertTransactions(
            (1..count).map { i ->
                val ts = baseNowMs + i * 1_000L
                FinancialTransactionEntity(
                    id = "tx_$i",
                    sourceSmsId = "sms_$i",
                    pairedSourceSmsId = null,
                    accountId = "acct_1",
                    counterpartyAccountId = null,
                    institution = "HDFC",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    counterpartyLast4 = null,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = null,
                    rrn = null,
                    merchantRaw = "Merchant $i",
                    merchantNormalized = "merchant $i",
                    merchantDisplayName = "Merchant $i",
                    amountPaise = i * 1_000L,
                    maxMandateCapPaise = null,
                    scheduledDebitEpochMillis = null,
                    occurredAtEpochMillis = ts,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                    reportedBalanceAfterPaise = null,
                    availableLimitAfterPaise = null,
                    confidence = 1.0f,
                    userOverridden = false,
                    createdAt = ts,
                    updatedAt = ts,
                )
            },
        )
    }

    private suspend fun seedCsvBatchesAndTransactions(
        batchCount: Int,
        txCount: Int,
    ) {
        val csvDao = database.passbookCsvImportDao()
        csvDao.upsertBatches(
            (1..batchCount).map { i ->
                ImportedStatementBatchEntity(
                    batchId = "batch_$i",
                    fileName = "stmt_$i.csv",
                    sourcePreset = "GENERIC",
                    totalRows = 1,
                    importedCount = 1,
                    duplicateSkippedCount = 0,
                    errorCount = 0,
                    importedAtEpochMillis = baseNowMs + i * 1_000L,
                )
            },
        )
        csvDao.upsertTransactions(
            (1..txCount).map { i ->
                val ts = baseNowMs + i * 1_000L
                ImportedFinancialTransactionEntity(
                    id = "csv_$i",
                    batchId = "batch_$i",
                    rowNumber = 1,
                    accountId = "acct_csv",
                    institution = "HDFC",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    merchantRaw = "CSV $i",
                    merchantNormalized = "csv $i",
                    merchantDisplayName = "CSV $i",
                    amountPaise = i * 500L,
                    occurredAtEpochMillis = ts,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                    createdAtEpochMillis = ts,
                    updatedAtEpochMillis = ts,
                )
            },
        )
    }

    private suspend fun seedManualCashExpenses(ids: List<String>) {
        val encoded =
            PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(
                ids.mapIndexed { idx, id ->
                    PassbookManualCashExpenseWireRecord(
                        id = id,
                        merchantName = "Cash $idx",
                        amountPaise = 1_000L,
                        category = "Cash",
                        occurredAtEpochMillis = baseNowMs + idx,
                        note = "",
                        tags = emptyList(),
                        updatedAtEpochMillis = baseNowMs + idx,
                    )
                },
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
        createdAt: Long,
    ) {
        val stored =
            vaultCrypto.encryptAndStore(
                attachmentId = attachmentId,
                mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                plaintextBytes = bytes,
            )
        database.passbookReceiptAttachmentDao().upsert(
            PassbookReceiptAttachmentEntity(
                attachmentId = attachmentId,
                transactionId = transactionId,
                displayName = "$attachmentId.pdf",
                mimeType = "application/pdf",
                relativeFilePath = stored.relativeFilePath,
                plaintextByteSize = stored.plaintextByteSize,
                encryptedByteSize = stored.encryptedByteSize,
                sha256Hex = stored.sha256Hex,
                createdAtEpochMillis = createdAt,
                updatedAtEpochMillis = createdAt,
            ),
        )
    }

    private fun buildSpiedDatabase(counters: PaginationSpyCounters): PrivateSmsDatabase {
        val realPassbookDao = database.passbookDao()
        val realCsvDao = database.passbookCsvImportDao()
        val realReceiptDao = database.passbookReceiptAttachmentDao()
        val realMetaDao = database.appMetadataDao()
        val spiedDb = spyk(database)
        every { spiedDb.passbookDao() } returns
            object : PassbookDao by realPassbookDao {
                override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> {
                    counters.fullFinanceSnapshotCalls.incrementAndGet()
                    return realPassbookDao.getTransactionsSnapshot()
                }

                override suspend fun getTransactionsFirstPage(limit: Int): List<FinancialTransactionEntity> {
                    counters.pagedFinanceCalls.incrementAndGet()
                    return realPassbookDao.getTransactionsFirstPage(limit)
                }

                override suspend fun getTransactionsPageAfter(
                    afterOccurredAtEpochMillis: Long,
                    afterId: String,
                    limit: Int,
                ): List<FinancialTransactionEntity> {
                    counters.pagedFinanceCalls.incrementAndGet()
                    return realPassbookDao.getTransactionsPageAfter(afterOccurredAtEpochMillis, afterId, limit)
                }
            }
        every { spiedDb.passbookCsvImportDao() } returns
            object : PassbookCsvImportDao by realCsvDao {
                override suspend fun getAllBatchesSnapshot(): List<ImportedStatementBatchEntity> {
                    counters.fullCsvBatchSnapshotCalls.incrementAndGet()
                    return realCsvDao.getAllBatchesSnapshot()
                }

                override suspend fun getRecentBatchesSnapshot(limit: Int): List<ImportedStatementBatchEntity> {
                    counters.pagedCsvBatchCalls.incrementAndGet()
                    return realCsvDao.getRecentBatchesSnapshot(limit)
                }

                override suspend fun getBatchesPageAfter(
                    afterImportedAtEpochMillis: Long,
                    afterBatchId: String,
                    limit: Int,
                ): List<ImportedStatementBatchEntity> {
                    counters.pagedCsvBatchCalls.incrementAndGet()
                    return realCsvDao.getBatchesPageAfter(afterImportedAtEpochMillis, afterBatchId, limit)
                }

                override suspend fun getAllTransactionsSnapshot(): List<ImportedFinancialTransactionEntity> {
                    counters.fullCsvTxSnapshotCalls.incrementAndGet()
                    return realCsvDao.getAllTransactionsSnapshot()
                }

                override suspend fun getTransactionsFirstPage(limit: Int): List<ImportedFinancialTransactionEntity> {
                    counters.pagedCsvTxCalls.incrementAndGet()
                    return realCsvDao.getTransactionsFirstPage(limit)
                }

                override suspend fun getTransactionsPageAfter(
                    afterOccurredAtEpochMillis: Long,
                    afterId: String,
                    limit: Int,
                ): List<ImportedFinancialTransactionEntity> {
                    counters.pagedCsvTxCalls.incrementAndGet()
                    return realCsvDao.getTransactionsPageAfter(afterOccurredAtEpochMillis, afterId, limit)
                }
            }
        every { spiedDb.passbookReceiptAttachmentDao() } returns
            object : PassbookReceiptAttachmentDao by realReceiptDao {
                override suspend fun getAllSnapshot(): List<PassbookReceiptAttachmentEntity> {
                    counters.fullReceiptSnapshotCalls.incrementAndGet()
                    return realReceiptDao.getAllSnapshot()
                }

                override suspend fun getFirstPage(limit: Int): List<PassbookReceiptAttachmentEntity> {
                    counters.pagedReceiptCalls.incrementAndGet()
                    return realReceiptDao.getFirstPage(limit)
                }

                override suspend fun getPageAfter(
                    afterCreatedAtEpochMillis: Long,
                    afterAttachmentId: String,
                    limit: Int,
                ): List<PassbookReceiptAttachmentEntity> {
                    counters.pagedReceiptCalls.incrementAndGet()
                    return realReceiptDao.getPageAfter(afterCreatedAtEpochMillis, afterAttachmentId, limit)
                }
            }
        every { spiedDb.appMetadataDao() } returns
            object : AppMetadataDao by realMetaDao {
                override suspend fun getByKey(metadataKey: String): AppMetadataEntity? {
                    if (metadataKey == PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES) {
                        counters.manualExpenseKeyCalls.incrementAndGet()
                    }
                    return realMetaDao.getByKey(metadataKey)
                }
            }
        return spiedDb
    }
}

private class PaginationSpyCounters {
    val fullFinanceSnapshotCalls = AtomicInteger()
    val pagedFinanceCalls = AtomicInteger()
    val fullCsvBatchSnapshotCalls = AtomicInteger()
    val pagedCsvBatchCalls = AtomicInteger()
    val fullCsvTxSnapshotCalls = AtomicInteger()
    val pagedCsvTxCalls = AtomicInteger()
    val fullReceiptSnapshotCalls = AtomicInteger()
    val pagedReceiptCalls = AtomicInteger()
    val manualExpenseKeyCalls = AtomicInteger()
}
