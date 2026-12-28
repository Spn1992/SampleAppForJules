package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
class WaveN987PassbookReceiptSmsCascadeCleanupTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var tempFilesDir: File
    private lateinit var vaultCrypto: PassbookReceiptVaultCrypto
    private lateinit var repository: OfflinePassbookRepository

    private val baseNowMs = 1_798_500_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        tempFilesDir = Files.createTempDirectory("wave_n987_sms_cascade_test").toFile()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        vaultCrypto = PassbookReceiptVaultCrypto.createForTest(tempFilesDir, key)
        repository =
            OfflinePassbookRepository(
                dao = database.passbookDao(),
                logger = PrivacySafeLogger(),
                receiptAttachmentDao = database.passbookReceiptAttachmentDao(),
                receiptVaultCrypto = vaultCrypto,
            )
    }

    @After
    fun tearDown() {
        if (database.isOpen) database.close()
        tempFilesDir.deleteRecursively()
    }

    @Test
    fun `PassbookReceiptAttachmentDao bulk getByTransactionIds and deleteByTransactionIds handle targeted subsets cleanly`() =
        runTest {
            val receiptDao = database.passbookReceiptAttachmentDao()
            seedReceipt("rcpt_bulk_1", "txn_a")
            seedReceipt("rcpt_bulk_2", "txn_a")
            seedReceipt("rcpt_bulk_3", "txn_b")
            seedReceipt("rcpt_bulk_keep", "txn_keep")

            val fetched = receiptDao.getByTransactionIds(listOf("txn_a", "txn_b", "txn_missing"))
            assertEquals(setOf("rcpt_bulk_1", "rcpt_bulk_2", "rcpt_bulk_3"), fetched.map { it.attachmentId }.toSet())

            val deleted = receiptDao.deleteByTransactionIds(listOf("txn_a", "txn_b"))
            assertEquals(3, deleted)
            assertTrue(receiptDao.getByTransactionIds(listOf("txn_a", "txn_b")).isEmpty())

            val remaining = receiptDao.getAllSnapshot()
            assertEquals(listOf("rcpt_bulk_keep"), remaining.map { it.attachmentId })
        }

    @Test
    fun `deleteTransactionsBySourceSmsId cascades encrypted file and row deletion without touching unrelated receipts`() =
        runTest {
            seedSmsAndTransaction(smsId = "sms:101", txnId = "txn_sms_101")
            seedSmsAndTransaction(smsId = "sms:102", txnId = "txn_sms_102")
            val targetFile = seedReceipt("rcpt_101", "txn_sms_101")
            val keepFile = seedReceipt("rcpt_102", "txn_sms_102")

            repository.deleteTransactionsBySourceSmsId("sms:101")

            assertFalse(targetFile.exists())
            assertTrue(database.passbookReceiptAttachmentDao().getByTransactionIdSnapshot("txn_sms_101").isEmpty())
            assertTrue(database.passbookDao().getTransactionById("txn_sms_101") == null)
            assertTrue(keepFile.isFile)
            assertEquals(1, database.passbookReceiptAttachmentDao().getByTransactionIdSnapshot("txn_sms_102").size)
        }

    @Test
    fun `deleteTransactionsBySourceSmsIds and ByPrimarySourceSmsIds cascade cleanup across chunk boundaries`() =
        runTest {
            val chunkCount = OfflinePassbookRepository.DEFAULT_DELETE_CHUNK_SIZE + 15
            val smsIds = (1..chunkCount).map { idx -> "sms:chunk_$idx" }
            val firstTxnId = "txn_chunk_1"
            val lastTxnId = "txn_chunk_$chunkCount"
            seedSmsAndTransaction(smsId = smsIds.first(), txnId = firstTxnId)
            seedSmsAndTransaction(smsId = smsIds.last(), txnId = lastTxnId)
            seedSmsAndTransaction(smsId = "sms:primary_1", txnId = "txn_primary_1")
            seedSmsAndTransaction(smsId = "sms:keep_bulk", txnId = "txn_keep_bulk")

            val firstFile = seedReceipt("rcpt_chunk_first", firstTxnId)
            val lastFile = seedReceipt("rcpt_chunk_last", lastTxnId)
            val primaryFile = seedReceipt("rcpt_primary_1", "txn_primary_1")
            val keepFile = seedReceipt("rcpt_keep_bulk", "txn_keep_bulk")

            // Simulate already-missing disk file for idempotency
            assertTrue(lastFile.delete())

            repository.deleteTransactionsBySourceSmsIds(smsIds)
            assertFalse(firstFile.exists())
            assertFalse(lastFile.exists())
            assertTrue(database.passbookReceiptAttachmentDao().getByTransactionIds(listOf(firstTxnId, lastTxnId)).isEmpty())

            repository.deleteTransactionsByPrimarySourceSmsIds(listOf("sms:primary_1"))
            assertFalse(primaryFile.exists())
            assertTrue(database.passbookReceiptAttachmentDao().getByTransactionIdSnapshot("txn_primary_1").isEmpty())

            assertTrue(keepFile.isFile)
            assertEquals(1, database.passbookReceiptAttachmentDao().getByTransactionIdSnapshot("txn_keep_bulk").size)
        }

    @Test
    fun `deleteMessagesByIds, pruneHiddenSuppressedMessages, and pruneNonTransactionDerivedRows cascade receipt cleanup`() =
        runTest {
            seedSmsAndTransaction(smsId = "sms:del_msg", txnId = "txn_del_msg")
            seedSmsAndTransaction(smsId = "sms:42", txnId = "txn_suppressed_42")
            seedSmsAndTransaction(smsId = "sms:prune_non_txn", txnId = "txn_prune_non_txn")
            seedSmsAndTransaction(smsId = "sms:unrelated", txnId = "txn_unrelated")

            val delMsgFile = seedReceipt("rcpt_del_msg", "txn_del_msg")
            val suppressedFile = seedReceipt("rcpt_suppressed_42", "txn_suppressed_42")
            val pruneNonTxnFile = seedReceipt("rcpt_prune_non_txn", "txn_prune_non_txn")
            val unrelatedFile = seedReceipt("rcpt_unrelated", "txn_unrelated")

            // 1. deleteMessagesByIds
            repository.deleteMessagesByIds(listOf("sms:del_msg"))
            assertFalse(delMsgFile.exists())
            assertTrue(database.passbookReceiptAttachmentDao().getByTransactionIdSnapshot("txn_del_msg").isEmpty())

            // 2. pruneHiddenSuppressedMessages
            val metaId =
                database
                    .vaultTrashDao()
                    .insertMessageMetas(
                        listOf(
                            MessageMetaEntity(
                                threadId = 10L,
                                address = "AD-HDFCBK-T",
                                protocol = MessageProtocol.SMS,
                                providerMessageId = 42L,
                                storageState = MessageStorageState.TRASH_OWNED,
                                timestampMillis = baseNowMs,
                                isRead = true,
                                displayTitle = "AD-HDFCBK-T",
                                previewSummary = "Spent INR 500.00",
                                attachmentCount = 0,
                                mmsPhotoCount = 0,
                                createdAtMillis = baseNowMs,
                                updatedAtMillis = baseNowMs,
                                normalizedAddress = "AD-HDFCBK-T",
                            ),
                        ),
                    ).first()
            database.vaultTrashDao().upsertSuppressionTombstones(
                listOf(
                    SuppressionTombstoneEntity(
                        messageMetaId = metaId,
                        protocol = MessageProtocol.SMS,
                        suppressedProviderId = 42L,
                        suppressedProviderUri = "content://sms/42",
                        envelopeFingerprint = "fp_42",
                        ownershipState = MessageStorageState.TRASH_OWNED,
                        createdAtMillis = baseNowMs,
                    ),
                ),
            )
            repository.pruneHiddenSuppressedMessages()
            assertFalse(suppressedFile.exists())
            assertTrue(database.passbookReceiptAttachmentDao().getByTransactionIdSnapshot("txn_suppressed_42").isEmpty())

            // 3. pruneNonTransactionDerivedRowsByPrimarySourceSmsIds
            repository.pruneNonTransactionDerivedRowsByPrimarySourceSmsIds(listOf("sms:prune_non_txn"))
            assertFalse(pruneNonTxnFile.exists())
            assertTrue(database.passbookReceiptAttachmentDao().getByTransactionIdSnapshot("txn_prune_non_txn").isEmpty())

            // Unrelated transaction and receipt remain intact
            assertTrue(unrelatedFile.isFile)
            assertEquals(1, database.passbookReceiptAttachmentDao().getByTransactionIdSnapshot("txn_unrelated").size)
        }

    private suspend fun seedSmsAndTransaction(
        smsId: String,
        txnId: String,
    ) {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = "AD-HDFCBK-T",
                    previewBody = "Spent INR 500.00 at Coffee House",
                    timestampEpochMillis = baseNowMs,
                    simSlot = 0,
                    category = OfflinePassbookRepository.FINANCIAL_CATEGORY_NAME,
                    createdAt = baseNowMs,
                    updatedAt = baseNowMs,
                ),
            ),
        )
        database.passbookDao().upsertTransactions(
            listOf(
                FinancialTransactionEntity(
                    id = txnId,
                    sourceSmsId = smsId,
                    pairedSourceSmsId = null,
                    accountId = "acct_hdfc_1234",
                    counterpartyAccountId = null,
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    counterpartyLast4 = null,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = null,
                    rrn = null,
                    merchantRaw = "COFFEE HOUSE",
                    merchantNormalized = "coffee house",
                    merchantDisplayName = "Coffee House",
                    amountPaise = 500_00L,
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
                    parsedAmountPaise = 500_00L,
                ),
            ),
        )
    }

    private suspend fun seedReceipt(
        attachmentId: String,
        transactionId: String,
    ): File {
        val bytes = "%PDF-1.4\n$attachmentId\n%%EOF".encodeToByteArray()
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
                mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                relativeFilePath = stored.relativeFilePath,
                plaintextByteSize = stored.plaintextByteSize,
                encryptedByteSize = stored.encryptedByteSize,
                sha256Hex = stored.sha256Hex,
                createdAtEpochMillis = baseNowMs,
                updatedAtEpochMillis = baseNowMs,
            ),
        )
        return vaultCrypto.resolveSafeReceiptFile(stored.relativeFilePath)
    }
}
