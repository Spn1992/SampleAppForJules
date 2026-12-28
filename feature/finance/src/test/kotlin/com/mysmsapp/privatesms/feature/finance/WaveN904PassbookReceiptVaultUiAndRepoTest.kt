package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN904PassbookReceiptVaultUiAndRepoTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var tempFilesDir: File
    private lateinit var vaultCrypto: PassbookReceiptVaultCrypto
    private lateinit var repository: PassbookReceiptAttachmentRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        tempFilesDir = Files.createTempDirectory("wave_n904_finance_receipt_test").toFile()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        vaultCrypto = PassbookReceiptVaultCrypto.createForTest(tempFilesDir, key)
        repository =
            PassbookReceiptAttachmentRepository(
                context = context,
                dao = db.passbookReceiptAttachmentDao(),
                vaultCrypto = vaultCrypto,
            )
    }

    @After
    fun tearDown() {
        db.close()
        tempFilesDir.deleteRecursively()
    }

    @Test
    fun `attachFromStream encrypts photos and PDFs for SMS and manual transactions and deletes cleanly without orphans`() =
        runTest {
            val pngBytes = createTinyPngBytes()
            val pdfBytes = "%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\n%%EOF".encodeToByteArray()

            val smsPhotoResult =
                repository.attachFromStream(
                    transactionId = "SMS-9041",
                    displayName = "cafe_bill.png",
                    mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                    openInputStream = { ByteArrayInputStream(pngBytes) },
                    nowEpochMillis = 1_798_100_000_000L,
                )
            assertTrue(smsPhotoResult is PassbookReceiptAttachResult.Success)
            val photoAtt = (smsPhotoResult as PassbookReceiptAttachResult.Success).attachment
            assertEquals("SMS-9041", photoAtt.transactionId)
            assertTrue(photoAtt.isImage)

            val manualPdfResult =
                repository.attachFromStream(
                    transactionId = "manual_cash_9042",
                    displayName = "laptop_warranty.pdf",
                    mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                    openInputStream = { ByteArrayInputStream(pdfBytes) },
                    nowEpochMillis = 1_798_100_010_000L,
                )
            assertTrue(manualPdfResult is PassbookReceiptAttachResult.Success)
            val pdfAtt = (manualPdfResult as PassbookReceiptAttachResult.Success).attachment
            assertEquals("manual_cash_9042", pdfAtt.transactionId)
            assertTrue(pdfAtt.isPdf)

            // Verify encrypted files live in app-private vault and do not expose plaintext
            val pdfDiskFile = vaultCrypto.resolveSafeReceiptFile(pdfAtt.relativeFilePath)
            assertTrue(pdfDiskFile.isFile)
            assertFalse(String(pdfDiskFile.readBytes(), Charsets.ISO_8859_1).contains("%PDF-1.4"))

            // Verify offline decryption returns exact original bytes
            assertArrayEquals(pngBytes, repository.decryptAttachmentBytes(photoAtt).getOrThrow())
            assertArrayEquals(pdfBytes, repository.decryptAttachmentBytes(pdfAtt).getOrThrow())

            // Verify delete removes both Room row and encrypted file without orphans
            assertTrue(repository.deleteAttachment(pdfAtt.attachmentId))
            assertFalse(pdfDiskFile.exists())
            assertTrue(repository.getForTransactionSnapshot("manual_cash_9042").isEmpty())
            assertEquals(1, repository.getForTransactionSnapshot("SMS-9041").size)
        }

    @Test
    fun `deleteAttachmentsForTransaction removes files and rows idempotently`() =
        runTest {
            val pngBytes = createTinyPngBytes()
            val pdfBytes = "%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\n%%EOF".encodeToByteArray()

            val cashAtt1 =
                (
                    repository.attachFromStream(
                        transactionId = "cash_n962_1",
                        displayName = "lunch_1.png",
                        mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                        openInputStream = { ByteArrayInputStream(pngBytes) },
                        nowEpochMillis = 1_798_100_000_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment
            val cashAtt2 =
                (
                    repository.attachFromStream(
                        transactionId = "cash_n962_1",
                        displayName = "lunch_2.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(pdfBytes) },
                        nowEpochMillis = 1_798_100_001_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment
            val keepSmsAtt =
                (
                    repository.attachFromStream(
                        transactionId = "SMS-9620",
                        displayName = "keep.png",
                        mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                        openInputStream = { ByteArrayInputStream(pngBytes) },
                        nowEpochMillis = 1_798_100_004_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment

            val cashFile1 = vaultCrypto.resolveSafeReceiptFile(cashAtt1.relativeFilePath)
            val cashFile2 = vaultCrypto.resolveSafeReceiptFile(cashAtt2.relativeFilePath)
            val keepSmsFile = vaultCrypto.resolveSafeReceiptFile(keepSmsAtt.relativeFilePath)

            // Simulate a missing file on disk for cashAtt2 before transaction-level cleanup
            assertTrue(cashFile2.delete())
            assertFalse(cashFile2.exists())

            assertEquals(2, repository.deleteAttachmentsForTransaction("cash_n962_1"))
            assertFalse(cashFile1.exists())
            assertFalse(cashFile2.exists())
            assertTrue(repository.getForTransactionSnapshot("cash_n962_1").isEmpty())

            // Re-running on an already empty or blank transaction ID is idempotent
            assertEquals(0, repository.deleteAttachmentsForTransaction("cash_n962_1"))
            assertEquals(0, repository.deleteAttachmentsForTransaction("   "))

            // Unrelated SMS receipt remains intact
            assertTrue(keepSmsFile.isFile)
            assertEquals(1, repository.getForTransactionSnapshot("SMS-9620").size)
        }

    @Test
    fun `deleteAttachmentsForTransactions removes batch files and rows idempotently`() =
        runTest {
            val pngBytes = createTinyPngBytes()
            val pdfBytes = "%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\n%%EOF".encodeToByteArray()

            val csvAtt1 =
                (
                    repository.attachFromStream(
                        transactionId = "csv_import:batchA:1",
                        displayName = "stmt_1.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(pdfBytes) },
                        nowEpochMillis = 1_798_100_002_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment
            val csvAtt2 =
                (
                    repository.attachFromStream(
                        transactionId = "csv_import:batchA:2",
                        displayName = "stmt_2.png",
                        mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                        openInputStream = { ByteArrayInputStream(pngBytes) },
                        nowEpochMillis = 1_798_100_003_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment
            val keepSmsAtt =
                (
                    repository.attachFromStream(
                        transactionId = "SMS-9621",
                        displayName = "keep_batch.png",
                        mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                        openInputStream = { ByteArrayInputStream(pngBytes) },
                        nowEpochMillis = 1_798_100_005_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment

            val csvFile1 = vaultCrypto.resolveSafeReceiptFile(csvAtt1.relativeFilePath)
            val csvFile2 = vaultCrypto.resolveSafeReceiptFile(csvAtt2.relativeFilePath)
            val keepSmsFile = vaultCrypto.resolveSafeReceiptFile(keepSmsAtt.relativeFilePath)

            // Batch deletion handles duplicates, blank entries, missing disk files, and transactions without receipts
            assertTrue(csvFile1.delete())
            val batchDeleted =
                repository.deleteAttachmentsForTransactions(
                    listOf(
                        "csv_import:batchA:1",
                        "csv_import:batchA:2",
                        "csv_import:batchA:2",
                        "csv_import:batchA:3_no_receipts",
                        "   ",
                    ),
                )
            assertEquals(2, batchDeleted)
            assertFalse(csvFile1.exists())
            assertFalse(csvFile2.exists())
            assertTrue(repository.getForTransactionSnapshot("csv_import:batchA:1").isEmpty())
            assertTrue(repository.getForTransactionSnapshot("csv_import:batchA:2").isEmpty())
            assertEquals(0, repository.deleteAttachmentsForTransactions(emptyList()))
            assertTrue(keepSmsFile.isFile)
            assertEquals(1, repository.getForTransactionSnapshot("SMS-9621").size)
        }

    @Test
    fun `attachFromStream enforces per-file size limit, MIME allowlist, and per-transaction count limit`() =
        runTest {
            val badMime =
                repository.attachFromStream(
                    transactionId = "SMS-9043",
                    displayName = "script.exe",
                    mimeType = "application/octet-stream",
                    openInputStream = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
                )
            assertTrue(badMime is PassbookReceiptAttachResult.UnsupportedFormat)

            val oversizedPdf =
                ByteArray(PassbookReceiptVaultCrypto.MAX_RECEIPT_FILE_BYTES + 16).also { arr ->
                    "%PDF-1.4".encodeToByteArray().copyInto(arr)
                }
            val tooLarge =
                repository.attachFromStream(
                    transactionId = "SMS-9043",
                    displayName = "huge.pdf",
                    mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                    openInputStream = { ByteArrayInputStream(oversizedPdf) },
                )
            assertTrue(tooLarge is PassbookReceiptAttachResult.FileTooLarge)

            val validPdf = "%PDF-1.4\nmini\n%%EOF".encodeToByteArray()
            repeat(PassbookReceiptVaultCrypto.MAX_RECEIPTS_PER_TRANSACTION) { idx ->
                val res =
                    repository.attachFromStream(
                        transactionId = "SMS-9044",
                        displayName = "receipt_$idx.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(validPdf) },
                    )
                assertTrue(res is PassbookReceiptAttachResult.Success)
            }
            val sixth =
                repository.attachFromStream(
                    transactionId = "SMS-9044",
                    displayName = "receipt_6.pdf",
                    mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                    openInputStream = { ByteArrayInputStream(validPdf) },
                )
            assertTrue(sixth is PassbookReceiptAttachResult.TransactionCountLimitReached)
        }

    @Test
    @Suppress("LongMethod")
    fun `TransactionDetailOverlay renders attachments strip, opens secure viewer, and confirms deletion`() {
        val txn =
            FinancialTransaction(
                id = "SMS-9045",
                sourceSmsId = "SMS-9045",
                accountId = "acct_hdfc_1234",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.POSTED_EXPENSE,
                mandateStatus = MandateLifecycleStatus.NONE,
                rrn = "123456789012",
                merchantRaw = "BLUE TOKAI",
                merchantNormalized = "blue tokai",
                merchantDisplayName = "Blue Tokai Coffee",
                amountPaise = 45_000L,
                occurredAtEpochMillis = 1_798_100_000_000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
                confidence = 0.99f,
            )
        val pngBytes = createTinyPngBytes()
        val receipt =
            PassbookReceiptAttachment(
                attachmentId = "rcpt_ui_1",
                transactionId = txn.id,
                displayName = "coffee_receipt.png",
                mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                relativeFilePath = "passbook_receipts/rcpt_ui_1.enc",
                plaintextByteSize = pngBytes.size.toLong(),
                encryptedByteSize = pngBytes.size.toLong() + 30L,
                sha256Hex = PassbookReceiptVaultCrypto.computeSha256Hex(pngBytes),
                imageWidth = 4,
                imageHeight = 4,
                pageCount = null,
                createdAtEpochMillis = 1_798_100_000_000L,
                updatedAtEpochMillis = 1_798_100_000_000L,
            )
        val deletedIds = mutableListOf<String>()

        val emptyState = PassbookUiState.empty()
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                CompositionLocalProvider(
                    LocalPassbookReceiptHostCallbacks provides
                        PassbookReceiptHostCallbacks(
                            attachmentsByTransactionId = mapOf(txn.id to listOf(receipt)),
                            onAttachReceipt = { _, _, _, _ -> },
                            onDeleteReceipt = { deletedIds += it },
                            onLoadReceiptBytes = { Result.success(pngBytes) },
                            onDismissFeedback = {},
                        ),
                ) {
                    PassbookScreen(
                        state =
                            emptyState.copy(
                                summary =
                                    emptyState.summary.copy(
                                        settledActivity = listOf(txn),
                                        allTransactions = listOf(txn),
                                    ),
                                selectedTransactionId = txn.id,
                            ),
                        onToggleHideBalances = {},
                        onHeaderLockClick = {},
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = {},
                        onApplyOverride = { _, _, _ -> },
                        onOpenSourceSms = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag(PassbookReceiptTestTags.STRIP).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PHOTO_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PDF_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookReceiptTestTags.chipTag(receipt.attachmentId)).assertIsDisplayed()

        // Tap chip to open offline secure viewer
        composeRule.onNodeWithTag(PassbookReceiptTestTags.chipTag(receipt.attachmentId)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_DIALOG).assertIsDisplayed()
        composeRule.onAllNodesWithText("coffee_receipt.png").assertCountEquals(2)

        // Close viewer
        composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_CLOSE_BUTTON).performClick()
        composeRule.waitForIdle()

        // Delete via chip button + confirmation dialog
        composeRule.onNodeWithTag(PassbookReceiptTestTags.deleteButtonTag(receipt.attachmentId)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookReceiptTestTags.DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookReceiptTestTags.DELETE_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(receipt.attachmentId), deletedIds)
    }

    @Test
    fun `PassbookReceiptAttachmentsStrip scopes polite liveRegion to feedback text and keeps dismiss button interactive`() {
        var dismissClicks = 0
        val dismissCd = context.getString(R.string.passbook_receipt_dismiss_feedback_cd)

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookReceiptAttachmentsStrip(
                    attachments = emptyList(),
                    isAttaching = false,
                    feedbackMessage = "Receipt saved",
                    onAddPhotoClick = {},
                    onAddPdfClick = {},
                    onPreviewAttachment = {},
                    onDeleteAttachment = {},
                    onDismissFeedback = { dismissClicks += 1 },
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookReceiptTestTags.FEEDBACK_TEXT)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithContentDescription(dismissCd)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()

        composeRule.waitForIdle()
        assertEquals(1, dismissClicks)
    }

    private fun createTinyPngBytes(): ByteArray {
        val bmp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        return try {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        } finally {
            bmp.recycle()
        }
    }
}
