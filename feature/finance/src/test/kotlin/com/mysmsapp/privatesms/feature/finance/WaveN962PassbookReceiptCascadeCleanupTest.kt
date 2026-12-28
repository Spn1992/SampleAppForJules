package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import javax.crypto.KeyGenerator

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class WaveN962PassbookReceiptCascadeCleanupTest {
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    private val testDispatcher = StandardTestDispatcher()
    private val zoneId = ZoneId.of("Asia/Kolkata")
    private val referenceMillis =
        LocalDate
            .of(2026, 3, 20)
            .atTime(12, 0)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var tempFilesDir: File
    private lateinit var vaultCrypto: PassbookReceiptVaultCrypto
    private lateinit var receiptRepository: PassbookReceiptAttachmentRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        tempFilesDir = Files.createTempDirectory("wave_n962_cascade_cleanup_test").toFile()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        vaultCrypto = PassbookReceiptVaultCrypto.createForTest(tempFilesDir, key)
        receiptRepository =
            PassbookReceiptAttachmentRepository(
                context = context,
                dao = db.passbookReceiptAttachmentDao(),
                vaultCrypto = vaultCrypto,
                ioDispatcher = testDispatcher,
            )
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll { testDispatcher.scheduler.advanceUntilIdle() }
        Dispatchers.resetMain()
        if (db.isOpen) db.close()
        tempFilesDir.deleteRecursively()
    }

    @Test
    fun `deleteManualCashExpense cascades deletion of attached receipt files and rows without affecting other transactions`() =
        runTest(testDispatcher) {
            val metadataStore = InMemoryPassbookLocalMetadataStore()
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = referenceMillis,
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    localMetadataStore = metadataStore,
                    receiptAttachmentRepository = receiptRepository,
                ).also(viewModelTeardown::track)
            advanceUntilIdle()

            val expenseToDelete =
                ManualCashExpense(
                    id = "cash_n962_delete_me",
                    merchantName = "Local Kirana",
                    amountPaise = 420_00L,
                    occurredAtEpochMillis = referenceMillis - 3_600_000L,
                )
            val expenseToKeep =
                ManualCashExpense(
                    id = "cash_n962_keep_me",
                    merchantName = "Auto Rickshaw",
                    amountPaise = 120_00L,
                    occurredAtEpochMillis = referenceMillis - 1_800_000L,
                )
            metadataStore.upsertManualCashExpense(expenseToDelete)
            metadataStore.upsertManualCashExpense(expenseToKeep)
            advanceUntilIdle()

            val pdfBytes = "%PDF-1.4\ncash-receipt\n%%EOF".encodeToByteArray()
            val att1 =
                (
                    receiptRepository.attachFromStream(
                        transactionId = expenseToDelete.id,
                        displayName = "kirana_1.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(pdfBytes) },
                        nowEpochMillis = referenceMillis,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment
            val att2 =
                (
                    receiptRepository.attachFromStream(
                        transactionId = expenseToDelete.id,
                        displayName = "kirana_2.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(pdfBytes) },
                        nowEpochMillis = referenceMillis + 1_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment
            val keepAtt =
                (
                    receiptRepository.attachFromStream(
                        transactionId = expenseToKeep.id,
                        displayName = "auto_keep.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(pdfBytes) },
                        nowEpochMillis = referenceMillis + 2_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment

            val deleteFile1 = vaultCrypto.resolveSafeReceiptFile(att1.relativeFilePath)
            val deleteFile2 = vaultCrypto.resolveSafeReceiptFile(att2.relativeFilePath)
            val keepFile = vaultCrypto.resolveSafeReceiptFile(keepAtt.relativeFilePath)
            assertTrue(deleteFile1.isFile)
            assertTrue(deleteFile2.isFile)
            assertTrue(keepFile.isFile)

            // Delete cash expense and verify all attached encrypted files & Room rows are removed
            vm.deleteManualCashExpense(expenseToDelete.id)
            advanceUntilIdle()

            assertFalse(metadataStore.manualCashExpenses.value.any { it.id == expenseToDelete.id })
            assertFalse(deleteFile1.exists())
            assertFalse(deleteFile2.exists())
            val grouped = receiptRepository.observeAllGroupedByTransaction().first()
            assertTrue(grouped[expenseToDelete.id].isNullOrEmpty())

            // Unrelated cash expense and its receipt remain untouched
            assertTrue(metadataStore.manualCashExpenses.value.any { it.id == expenseToKeep.id })
            assertTrue(keepFile.isFile)
            assertEquals(1, grouped[expenseToKeep.id]?.size)
        }

    @Test
    fun `deleteManualCashExpense handles missing receipt files and empty attachment lists idempotently`() =
        runTest(testDispatcher) {
            val metadataStore = InMemoryPassbookLocalMetadataStore()
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = referenceMillis,
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    localMetadataStore = metadataStore,
                    receiptAttachmentRepository = receiptRepository,
                ).also(viewModelTeardown::track)
            advanceUntilIdle()

            val noReceiptExpense =
                ManualCashExpense(
                    id = "cash_n962_no_receipt",
                    merchantName = "Tea Stall",
                    amountPaise = 30_00L,
                    occurredAtEpochMillis = referenceMillis - 600_000L,
                )
            val missingFileExpense =
                ManualCashExpense(
                    id = "cash_n962_missing_file",
                    merchantName = "Bakery",
                    amountPaise = 250_00L,
                    occurredAtEpochMillis = referenceMillis - 300_000L,
                )
            metadataStore.upsertManualCashExpense(noReceiptExpense)
            metadataStore.upsertManualCashExpense(missingFileExpense)
            advanceUntilIdle()

            val pdfBytes = "%PDF-1.4\nmissing-disk\n%%EOF".encodeToByteArray()
            val att =
                (
                    receiptRepository.attachFromStream(
                        transactionId = missingFileExpense.id,
                        displayName = "bakery.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(pdfBytes) },
                        nowEpochMillis = referenceMillis,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment
            val diskFile = vaultCrypto.resolveSafeReceiptFile(att.relativeFilePath)
            assertTrue(diskFile.delete())

            vm.deleteManualCashExpense(noReceiptExpense.id)
            vm.deleteManualCashExpense(missingFileExpense.id)
            advanceUntilIdle()

            assertTrue(metadataStore.manualCashExpenses.value.isEmpty())
            assertTrue(db.passbookReceiptAttachmentDao().getAllSnapshot().isEmpty())
        }

    @Test
    fun `undoCsvImportBatch cascades deletion of all batch receipt files and rows while preserving other receipts`() =
        runTest(testDispatcher) {
            val csvStore = InMemoryPassbookCsvImportStore()
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = referenceMillis,
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    csvImportStore = csvStore,
                    receiptAttachmentRepository = receiptRepository,
                ).also(viewModelTeardown::track)
            advanceUntilIdle()

            val csvPayload =
                "Date,Merchant,Amount,Bank,Account Last 4\n" +
                    "2026-03-15,Blue Tokai,-450.00,HDFC Bank,4321\n" +
                    "2026-03-16,Swiggy,-550.00,HDFC Bank,4321\n" +
                    "2026-03-17,Metro Card,-200.00,HDFC Bank,4321\n"

            vm.openCsvImportSheet()
            vm.loadCsvForImport("march_statement.csv") {
                ByteArrayInputStream(csvPayload.toByteArray(StandardCharsets.UTF_8))
            }
            advanceUntilIdle()
            vm.proceedToCsvImportPreview()
            advanceUntilIdle()
            vm.confirmCsvImportCommit()
            advanceUntilIdle()

            val commitResult = vm.uiState.value.csvImportState.lastCommitResult!!
            val batchId = commitResult.batch.batchId
            val importedTxns = commitResult.importedTransactions.map { it.transaction }
            assertEquals(3, importedTxns.size)

            val pdfBytes = "%PDF-1.4\ncsv-receipt\n%%EOF".encodeToByteArray()
            // Attach receipts to txn 0 (two receipts, one missing on disk) and txn 1 (one receipt);
            // leave txn 2 with zero receipts to verify idempotent handling.
            val batchAtt0A =
                (
                    receiptRepository.attachFromStream(
                        transactionId = importedTxns[0].id,
                        displayName = "coffee_a.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(pdfBytes) },
                        nowEpochMillis = referenceMillis,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment
            val batchAtt0B =
                (
                    receiptRepository.attachFromStream(
                        transactionId = importedTxns[0].id,
                        displayName = "coffee_b.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(pdfBytes) },
                        nowEpochMillis = referenceMillis + 1_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment
            val batchAtt1 =
                (
                    receiptRepository.attachFromStream(
                        transactionId = importedTxns[1].id,
                        displayName = "swiggy.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(pdfBytes) },
                        nowEpochMillis = referenceMillis + 2_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment
            val unrelatedSmsAtt =
                (
                    receiptRepository.attachFromStream(
                        transactionId = "txn_sms:9621",
                        displayName = "sms_keep.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(pdfBytes) },
                        nowEpochMillis = referenceMillis + 3_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment

            val file0A = vaultCrypto.resolveSafeReceiptFile(batchAtt0A.relativeFilePath)
            val file0B = vaultCrypto.resolveSafeReceiptFile(batchAtt0B.relativeFilePath)
            val file1 = vaultCrypto.resolveSafeReceiptFile(batchAtt1.relativeFilePath)
            val unrelatedFile = vaultCrypto.resolveSafeReceiptFile(unrelatedSmsAtt.relativeFilePath)

            // Simulate already-missing disk file on one of the batch attachments
            assertTrue(file0B.delete())

            vm.undoCsvImportBatch(batchId)
            advanceUntilIdle()

            assertEquals(CsvImportFeedback.BatchUndone(3), vm.uiState.value.csvImportState.feedback)
            assertFalse(file0A.exists())
            assertFalse(file0B.exists())
            assertFalse(file1.exists())
            val grouped = receiptRepository.observeAllGroupedByTransaction().first()
            for (txn in importedTxns) {
                assertTrue(grouped[txn.id].isNullOrEmpty())
            }

            // Unrelated SMS receipt remains intact
            assertTrue(unrelatedFile.isFile)
            assertEquals(1, grouped["txn_sms:9621"]?.size)
        }
}
