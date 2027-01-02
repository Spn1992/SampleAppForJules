package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1452PassbookPagedBackupQueriesTest {
    @Test
    fun `passbookDao keyset pagination matches full snapshot order including timestamp ties`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookDao()
                val seeded =
                    listOf(
                        "tx_a" to 1_000L,
                        "tx_b" to 2_000L,
                        "tx_c" to 2_000L,
                        "tx_d" to 3_000L,
                        "tx_e" to 3_000L,
                    )
                dao.upsertSmsMessages(
                    seeded.map { (id, ts) ->
                        SmsMessageMetaEntity(
                            smsId = "sms_$id",
                            senderAddress = "HDFCBK",
                            previewBody = "Debited Rs 100",
                            timestampEpochMillis = ts,
                            simSlot = 0,
                            category = "FINANCE",
                            createdAt = ts,
                            updatedAt = ts,
                        )
                    },
                )
                dao.upsertTransactions(seeded.map { (id, ts) -> financialTx(id, "sms_$id", ts) })

                val collected = ArrayList<FinancialTransactionEntity>()
                var cursorTs: Long? = null
                var cursorId: String? = null
                while (true) {
                    val page =
                        if (cursorTs == null || cursorId == null) {
                            dao.getTransactionsFirstPage(limit = 2)
                        } else {
                            dao.getTransactionsPageAfter(cursorTs, cursorId, limit = 2)
                        }
                    if (page.isEmpty()) break
                    collected.addAll(page)
                    cursorTs = page.last().occurredAtEpochMillis
                    cursorId = page.last().id
                    if (page.size < 2) break
                }

                assertEquals(listOf("tx_e", "tx_d", "tx_c", "tx_b", "tx_a"), collected.map { it.id })
            } finally {
                db.close()
            }
        }

    @Test
    fun `csvImportDao and receiptAttachmentDao keyset pagination preserve deterministic ordering`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val csvDao = db.passbookCsvImportDao()
                val batches =
                    listOf(
                        csvBatch("batch_1", 1_000L),
                        csvBatch("batch_2", 2_000L),
                        csvBatch("batch_3", 2_000L),
                        csvBatch("batch_4", 3_000L),
                    )
                csvDao.upsertBatches(batches)
                csvDao.upsertTransactions(
                    listOf(
                        csvTx("csv_1", "batch_1", 1_000L),
                        csvTx("csv_2", "batch_2", 2_000L),
                        csvTx("csv_3", "batch_3", 2_000L),
                        csvTx("csv_4", "batch_4", 3_000L),
                        csvTx("csv_5", "batch_4", 3_000L),
                    ),
                )

                val pagedBatches = collectBatchesPaged(csvDao, pageSize = 2)
                assertEquals(csvDao.getAllBatchesSnapshot().map { it.batchId }, pagedBatches.map { it.batchId })

                val pagedCsvTxs = collectCsvTxsPaged(csvDao, pageSize = 2)
                assertEquals(csvDao.getAllTransactionsSnapshot().map { it.id }, pagedCsvTxs.map { it.id })

                val receiptDao = db.passbookReceiptAttachmentDao()
                receiptDao.upsertAll(
                    listOf(
                        receipt("rcpt_c", 2_000L),
                        receipt("rcpt_a", 1_000L),
                        receipt("rcpt_b", 2_000L),
                        receipt("rcpt_d", 3_000L),
                    ),
                )
                val pagedReceipts = collectReceiptsPaged(receiptDao, pageSize = 2)
                assertEquals(
                    receiptDao.getAllSnapshot().map { it.attachmentId },
                    pagedReceipts.map { it.attachmentId },
                )
            } finally {
                db.close()
            }
        }
}

private suspend fun collectBatchesPaged(
    dao: PassbookCsvImportDao,
    pageSize: Int,
): List<ImportedStatementBatchEntity> {
    val result = ArrayList<ImportedStatementBatchEntity>()
    var ts: Long? = null
    var id: String? = null
    while (true) {
        val page =
            if (ts == null || id == null) {
                dao.getRecentBatchesSnapshot(pageSize)
            } else {
                dao.getBatchesPageAfter(ts, id, pageSize)
            }
        if (page.isEmpty()) break
        result.addAll(page)
        ts = page.last().importedAtEpochMillis
        id = page.last().batchId
        if (page.size < pageSize) break
    }
    return result
}

private suspend fun collectCsvTxsPaged(
    dao: PassbookCsvImportDao,
    pageSize: Int,
): List<ImportedFinancialTransactionEntity> {
    val result = ArrayList<ImportedFinancialTransactionEntity>()
    var ts: Long? = null
    var id: String? = null
    while (true) {
        val page =
            if (ts == null || id == null) {
                dao.getTransactionsFirstPage(pageSize)
            } else {
                dao.getTransactionsPageAfter(ts, id, pageSize)
            }
        if (page.isEmpty()) break
        result.addAll(page)
        ts = page.last().occurredAtEpochMillis
        id = page.last().id
        if (page.size < pageSize) break
    }
    return result
}

private suspend fun collectReceiptsPaged(
    dao: PassbookReceiptAttachmentDao,
    pageSize: Int,
): List<PassbookReceiptAttachmentEntity> {
    val result = ArrayList<PassbookReceiptAttachmentEntity>()
    var ts: Long? = null
    var id: String? = null
    while (true) {
        val page =
            if (ts == null || id == null) {
                dao.getFirstPage(pageSize)
            } else {
                dao.getPageAfter(ts, id, pageSize)
            }
        if (page.isEmpty()) break
        result.addAll(page)
        ts = page.last().createdAtEpochMillis
        id = page.last().attachmentId
        if (page.size < pageSize) break
    }
    return result
}

private fun financialTx(
    id: String,
    sourceSmsId: String,
    occurredAt: Long,
): FinancialTransactionEntity =
    FinancialTransactionEntity(
        id = id,
        sourceSmsId = sourceSmsId,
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
        merchantRaw = "MERCHANT",
        merchantNormalized = "merchant",
        merchantDisplayName = "Merchant",
        amountPaise = 10_000L,
        maxMandateCapPaise = null,
        scheduledDebitEpochMillis = null,
        occurredAtEpochMillis = occurredAt,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        reportedBalanceAfterPaise = null,
        availableLimitAfterPaise = null,
        confidence = 1.0f,
        userOverridden = false,
        createdAt = occurredAt,
        updatedAt = occurredAt,
    )

private fun csvBatch(
    batchId: String,
    importedAt: Long,
): ImportedStatementBatchEntity =
    ImportedStatementBatchEntity(
        batchId = batchId,
        fileName = "$batchId.csv",
        sourcePreset = "GENERIC",
        totalRows = 1,
        importedCount = 1,
        duplicateSkippedCount = 0,
        errorCount = 0,
        importedAtEpochMillis = importedAt,
    )

private fun csvTx(
    id: String,
    batchId: String,
    occurredAt: Long,
): ImportedFinancialTransactionEntity =
    ImportedFinancialTransactionEntity(
        id = id,
        batchId = batchId,
        rowNumber = 1,
        accountId = "acct_csv",
        institution = "HDFC",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        state = FinancialTransactionState.POSTED_EXPENSE,
        merchantRaw = "CSV",
        merchantNormalized = "csv",
        merchantDisplayName = "CSV",
        amountPaise = 5_000L,
        occurredAtEpochMillis = occurredAt,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        createdAtEpochMillis = occurredAt,
        updatedAtEpochMillis = occurredAt,
    )

private fun receipt(
    attachmentId: String,
    createdAt: Long,
): PassbookReceiptAttachmentEntity =
    PassbookReceiptAttachmentEntity(
        attachmentId = attachmentId,
        transactionId = "tx_1",
        displayName = "$attachmentId.pdf",
        mimeType = "application/pdf",
        relativeFilePath = "$attachmentId.enc",
        plaintextByteSize = 64L,
        encryptedByteSize = 96L,
        sha256Hex = "a".repeat(64),
        createdAtEpochMillis = createdAt,
        updatedAtEpochMillis = createdAt,
    )
