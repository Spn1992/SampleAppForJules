package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LargeClass")
class WaveN904PassbookReceiptVaultUiAndRepoTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var tempFilesDir: File
    private lateinit var vaultCrypto: PassbookReceiptVaultCrypto
    private lateinit var repository: PassbookReceiptAttachmentRepository

    private val tinyPngBytes: ByteArray by lazy {
        val bmp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        try {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        } finally {
            bmp.recycle()
        }
    }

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
            val pngBytes = tinyPngBytes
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
            val grouped = repository.observeAllGroupedByTransaction().first()
            assertTrue(grouped["manual_cash_9042"].isNullOrEmpty())
            assertEquals(1, grouped["SMS-9041"]?.size)
        }

    @Test
    fun `deleteAttachmentsForTransaction removes files and rows idempotently`() =
        runTest {
            val pngBytes = tinyPngBytes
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
            val groupedAfterDelete = repository.observeAllGroupedByTransaction().first()
            assertTrue(groupedAfterDelete["cash_n962_1"].isNullOrEmpty())

            // Re-running on an already empty or blank transaction ID is idempotent
            assertEquals(0, repository.deleteAttachmentsForTransaction("cash_n962_1"))
            assertEquals(0, repository.deleteAttachmentsForTransaction("   "))

            // Unrelated SMS receipt remains intact
            assertTrue(keepSmsFile.isFile)
            assertEquals(1, groupedAfterDelete["SMS-9620"]?.size)
        }

    @Test
    fun `deleteAttachmentsForTransactions removes batch files and rows idempotently`() =
        runTest {
            val pngBytes = tinyPngBytes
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
            val groupedAfterBatch = repository.observeAllGroupedByTransaction().first()
            assertTrue(groupedAfterBatch["csv_import:batchA:1"].isNullOrEmpty())
            assertTrue(groupedAfterBatch["csv_import:batchA:2"].isNullOrEmpty())
            assertEquals(0, repository.deleteAttachmentsForTransactions(emptyList()))
            assertTrue(keepSmsFile.isFile)
            assertEquals(1, groupedAfterBatch["SMS-9621"]?.size)
        }

    @Test
    fun `deleteAttachmentsForTransactions chunks large transaction ID lists across SQLite bind boundaries`() =
        runTest {
            val pdfBytes = "%PDF-1.4\nchunk-test\n%%EOF".encodeToByteArray()
            val totalIds = PassbookReceiptAttachmentRepository.BULK_TRANSACTION_QUERY_CHUNK_SIZE + 25
            val batchIds = (1..totalIds).map { index -> "csv_import:bulk_chunk:$index" }

            // Attach receipts in the first chunk and in the second chunk beyond the 200-ID boundary
            val firstChunkAtt =
                (
                    repository.attachFromStream(
                        transactionId = batchIds.first(),
                        displayName = "first_chunk.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(pdfBytes) },
                        nowEpochMillis = 1_798_100_010_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment
            val secondChunkAtt =
                (
                    repository.attachFromStream(
                        transactionId = batchIds.last(),
                        displayName = "second_chunk.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(pdfBytes) },
                        nowEpochMillis = 1_798_100_011_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment
            val keepAtt =
                (
                    repository.attachFromStream(
                        transactionId = "SMS-9870-KEEP",
                        displayName = "keep_chunk.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        openInputStream = { ByteArrayInputStream(pdfBytes) },
                        nowEpochMillis = 1_798_100_012_000L,
                    ) as PassbookReceiptAttachResult.Success
                ).attachment

            val firstFile = vaultCrypto.resolveSafeReceiptFile(firstChunkAtt.relativeFilePath)
            val secondFile = vaultCrypto.resolveSafeReceiptFile(secondChunkAtt.relativeFilePath)
            val keepFile = vaultCrypto.resolveSafeReceiptFile(keepAtt.relativeFilePath)

            // Simulate already-missing disk file in the second chunk to verify idempotency across chunks
            assertTrue(secondFile.delete())

            val deletedCount = repository.deleteAttachmentsForTransactions(batchIds)
            assertEquals(2, deletedCount)
            assertFalse(firstFile.exists())
            assertFalse(secondFile.exists())
            val groupedAfterChunked = repository.observeAllGroupedByTransaction().first()
            assertTrue(groupedAfterChunked[batchIds.first()].isNullOrEmpty())
            assertTrue(groupedAfterChunked[batchIds.last()].isNullOrEmpty())

            // Re-running on already cleaned chunked list is idempotent
            assertEquals(0, repository.deleteAttachmentsForTransactions(batchIds))

            // Unrelated receipt remains intact
            assertTrue(keepFile.isFile)
            assertEquals(1, groupedAfterChunked["SMS-9870-KEEP"]?.size)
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
        val pngBytes = tinyPngBytes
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
        composeRule.onAllNodesWithText("coffee_receipt.png").assertCountEquals(1)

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

    @Test
    @Suppress("LongMethod")
    fun `PassbookReceiptViewerDialog requires confirmation before deleting and keeps viewer open on cancel`() {
        val pngBytes = tinyPngBytes
        val receipt =
            PassbookReceiptAttachment(
                attachmentId = "rcpt_viewer_confirm_1",
                transactionId = "SMS-9046",
                displayName = "warranty_bill.png",
                mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                relativeFilePath = "passbook_receipts/rcpt_viewer_confirm_1.enc",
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
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookReceiptViewerDialog(
                    attachment = receipt,
                    loadReceiptBytes = { Result.success(pngBytes) },
                    onDelete = { deletedIds += it },
                    onDismiss = { dismissCount += 1 },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_DIALOG).assertIsDisplayed()

        // Tapping delete icon opens confirmation dialog without deleting or dismissing viewer
        composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_DELETE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookReceiptTestTags.DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        assertTrue(deletedIds.isEmpty())
        assertEquals(0, dismissCount)

        // Cancelling keeps viewer open and leaves attachment untouched
        composeRule.onNodeWithTag(PassbookReceiptTestTags.DELETE_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(PassbookReceiptTestTags.DELETE_CONFIRM_DIALOG).assertCountEquals(0)
        composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_DIALOG).assertIsDisplayed()
        assertTrue(deletedIds.isEmpty())
        assertEquals(0, dismissCount)

        // Confirming invokes onDelete and dismisses viewer
        composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_DELETE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookReceiptTestTags.DELETE_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(receipt.attachmentId), deletedIds)
        assertEquals(1, dismissCount)
    }

    @Test
    @Suppress("LongMethod")
    fun `OfflineImageReceiptViewer clamps pan offsets within zoomed bounds and resets on double tap or 1x zoom`() {
        val containerSize = IntSize(400, 800)
        assertEquals(Offset.Zero, clampReceiptPanOffset(Offset(120f, -80f), 1f, containerSize))
        assertEquals(Offset.Zero, clampReceiptPanOffset(Offset(120f, -80f), 2f, IntSize.Zero))
        assertEquals(Offset(200f, -400f), clampReceiptPanOffset(Offset(500f, -600f), 2f, containerSize))
        assertEquals(Offset(-600f, 1200f), clampReceiptPanOffset(Offset(-999f, 1500f), 4f, containerSize))

        var lastScale = 1f
        var lastOffset = Offset.Zero
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                Box(modifier = Modifier.size(300.dp, 500.dp)) {
                    OfflineImageReceiptViewer(
                        imageBytes = tinyPngBytes,
                        displayName = "long_receipt.png",
                        onTransformChanged = { s, o ->
                            lastScale = s
                            lastOffset = o
                        },
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(PassbookReceiptTestTags.VIEWER_IMAGE).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_IMAGE).assertIsDisplayed()

        // Pinch to zoom in
        composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_IMAGE).performTouchInput {
            pinch(
                start0 = center + Offset(-20f, 0f),
                end0 = center + Offset(-120f, 0f),
                start1 = center + Offset(20f, 0f),
                end1 = center + Offset(120f, 0f),
            )
        }
        composeRule.waitForIdle()
        assertTrue("Expected scale > 1f after pinch, was $lastScale", lastScale > 1f)

        // Drag while zoomed and verify pan offset updates within clamped container bounds
        val bounds = composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_IMAGE).fetchSemanticsNode().size
        composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_IMAGE).performTouchInput {
            swipe(start = center, end = center + Offset(80f, -100f))
        }
        composeRule.waitForIdle()
        val maxBoundX = (bounds.width * (lastScale - 1f)) / 2f + 1f
        val maxBoundY = (bounds.height * (lastScale - 1f)) / 2f + 1f
        assertTrue("Expected non-zero pan offset after drag, was $lastOffset", lastOffset != Offset.Zero)
        assertTrue("Expected |x| <= $maxBoundX, was ${lastOffset.x}", abs(lastOffset.x) <= maxBoundX)
        assertTrue("Expected |y| <= $maxBoundY, was ${lastOffset.y}", abs(lastOffset.y) <= maxBoundY)

        // Double-tap resets zoom to 1x and translation to zero
        composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_IMAGE).performTouchInput {
            doubleClick(center)
        }
        composeRule.waitForIdle()
        assertEquals(1f, lastScale, 0.001f)
        assertEquals(Offset.Zero, lastOffset)
    }

    @Test
    fun `OfflinePdfReceiptViewer announces plain loading description without format placeholders`() {
        val expectedLoadingCd = context.getString(R.string.passbook_receipt_viewer_pdf_loading_cd)
        assertTrue(expectedLoadingCd.isNotBlank())
        assertFalse("Loading description must not contain format placeholders", expectedLoadingCd.contains("%"))

        val gate = CountDownLatch(1)
        val sessionHolder =
            PdfRendererSessionHolder(
                openDocument = {
                    gate.await(5, TimeUnit.SECONDS)
                    error("Test cancelled PDF open")
                },
            )
        try {
            composeRule.setContent {
                MySmsTheme(darkTheme = false, dynamicColor = false) {
                    OfflinePdfReceiptViewer(
                        cacheDir = tempFilesDir,
                        attachmentId = "rcpt_pdf_loading_1",
                        pdfBytes = "%PDF-1.4\n%%EOF".encodeToByteArray(),
                        sessionHolder = sessionHolder,
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithContentDescription(expectedLoadingCd).assertIsDisplayed()
        } finally {
            gate.countDown()
            sessionHolder.closeAndDeleteTempFile()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `receipt feedback is scoped to target transaction in ViewModel and PassbookScreen`() {
        val viewModelStore = ViewModelStore()
        try {
            val factory =
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        PassbookReceiptAttachmentViewModel(
                            context = context,
                            repository = repository,
                        ) as T
                }
            val viewModel = ViewModelProvider(viewModelStore, factory)[PassbookReceiptAttachmentViewModel::class.java]
            val txnA =
                FinancialTransaction(
                    id = "SMS-A",
                    sourceSmsId = "SMS-A",
                    accountId = "acct_hdfc_1234",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    rrn = "111111111111",
                    merchantRaw = "MERCHANT A",
                    merchantNormalized = "merchant a",
                    merchantDisplayName = "Merchant A",
                    amountPaise = 10_000L,
                    occurredAtEpochMillis = 1_798_100_000_000L,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                    confidence = 0.99f,
                )
            val txnB = txnA.copy(id = "SMS-B", sourceSmsId = "SMS-B", rrn = "222222222222", merchantDisplayName = "Merchant B")
            var selectedTxnId by mutableStateOf("SMS-A")
            val emptyState = PassbookUiState.empty()

            composeRule.setContent {
                val receiptUiState by viewModel.uiState.collectAsState()
                val callbacks =
                    PassbookReceiptHostCallbacks(
                        attachmentsByTransactionId = receiptUiState.attachmentsByTransactionId,
                        isAttaching = receiptUiState.isAttaching,
                        feedback = receiptUiState.feedback,
                        onAttachReceipt = viewModel::attachReceipt,
                        onDeleteReceipt = viewModel::deleteReceipt,
                        onLoadReceiptBytes = viewModel::loadDecryptedReceiptBytes,
                        onDismissFeedback = viewModel::dismissFeedback,
                    )
                MySmsTheme(darkTheme = false, dynamicColor = false) {
                    CompositionLocalProvider(LocalPassbookReceiptHostCallbacks provides callbacks) {
                        PassbookScreen(
                            state =
                                emptyState.copy(
                                    summary =
                                        emptyState.summary.copy(
                                            settledActivity = listOf(txnA, txnB),
                                            allTransactions = listOf(txnA, txnB),
                                        ),
                                    selectedTransactionId = selectedTxnId,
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

            viewModel.attachReceipt(
                transactionId = "SMS-A",
                displayName = "receipt_a.png",
                mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                openInputStream = { ByteArrayInputStream(tinyPngBytes) },
            )
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper()
                val state = viewModel.uiState.value
                state.feedback?.transactionId == "SMS-A" &&
                    state.attachmentsByTransactionId["SMS-A"]?.isNotEmpty() == true
            }
            composeRule.waitForIdle()
            val attachmentId =
                viewModel.uiState.value.attachmentsByTransactionId
                    .getValue("SMS-A")
                    .first()
                    .attachmentId
            assertTrue(
                viewModel.uiState.value.feedback
                    ?.message
                    ?.contains("receipt_a.png") == true,
            )
            composeRule.onNodeWithTag(PassbookReceiptTestTags.FEEDBACK_TEXT).performScrollTo().assertIsDisplayed()

            // Switching to SMS-B hides SMS-A's attach feedback
            selectedTxnId = "SMS-B"
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(PassbookReceiptTestTags.STRIP).performScrollTo().assertIsDisplayed()
            composeRule.onAllNodesWithTag(PassbookReceiptTestTags.FEEDBACK_TEXT).assertCountEquals(0)

            // Deleting SMS-A's receipt scopes deletion feedback to SMS-A only
            selectedTxnId = "SMS-A"
            composeRule.waitForIdle()
            val deletedExpected = context.getString(R.string.passbook_receipt_deleted_feedback)
            viewModel.deleteReceipt(attachmentId)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper()
                viewModel.uiState.value.feedback
                    ?.message == deletedExpected
            }
            composeRule.waitForIdle()
            val finalFeedback = viewModel.uiState.value.feedback
            assertEquals("SMS-A", finalFeedback?.transactionId)
            val callbacksSnapshot = PassbookReceiptHostCallbacks(feedback = finalFeedback)
            assertEquals(deletedExpected, callbacksSnapshot.feedbackMessageFor("SMS-A"))
            assertNull(callbacksSnapshot.feedbackMessageFor("SMS-B"))
            composeRule.onNodeWithTag(PassbookReceiptTestTags.FEEDBACK_TEXT).performScrollTo().assertIsDisplayed()

            selectedTxnId = "SMS-B"
            composeRule.waitForIdle()
            composeRule.onAllNodesWithTag(PassbookReceiptTestTags.FEEDBACK_TEXT).assertCountEquals(0)
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `ReceiptAttachmentChip exposes sibling Role Button preview and delete controls and delete dialog heading`() {
        val pngBytes = tinyPngBytes
        val receipt =
            PassbookReceiptAttachment(
                attachmentId = "rcpt_a11y_1",
                transactionId = "SMS-9050",
                displayName = "bakery_bill.png",
                mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                relativeFilePath = "passbook_receipts/rcpt_a11y_1.enc",
                plaintextByteSize = pngBytes.size.toLong(),
                encryptedByteSize = pngBytes.size.toLong() + 30L,
                sha256Hex = PassbookReceiptVaultCrypto.computeSha256Hex(pngBytes),
                imageWidth = 4,
                imageHeight = 4,
                pageCount = null,
                createdAtEpochMillis = 1_798_100_000_000L,
                updatedAtEpochMillis = 1_798_100_000_000L,
            )
        var previewClicks = 0
        val expectedPreviewCd =
            context.getString(
                R.string.passbook_receipt_preview_cd,
                receipt.displayName,
                context.getString(R.string.passbook_receipt_type_photo),
                formatReceiptByteSize(receipt.plaintextByteSize),
            )
        val expectedDeleteDialogTitle = context.getString(R.string.passbook_receipt_delete_confirm_title)

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookReceiptAttachmentsStrip(
                    attachments = listOf(receipt),
                    isAttaching = false,
                    feedbackMessage = null,
                    onAddPhotoClick = {},
                    onAddPdfClick = {},
                    onPreviewAttachment = { previewClicks += 1 },
                    onDeleteAttachment = {},
                    onDismissFeedback = {},
                )
            }
        }

        val chipNode = composeRule.onNodeWithTag(PassbookReceiptTestTags.chipTag(receipt.attachmentId))
        chipNode
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals(expectedPreviewCd)

        // Delete button must be a sibling rather than nested inside the preview chip
        val chipChildren = chipNode.fetchSemanticsNode().children
        assertTrue(
            "Preview chip must not nest delete button inside its semantics subtree",
            chipChildren.none { child ->
                child.config.getOrElse(SemanticsProperties.TestTag) { "" } ==
                    PassbookReceiptTestTags.deleteButtonTag(receipt.attachmentId)
            },
        )

        chipNode.performClick()
        composeRule.waitForIdle()
        assertEquals(1, previewClicks)

        // Clicking sibling delete button opens DestructiveActionConfirmDialog with heading() title
        composeRule
            .onNodeWithTag(PassbookReceiptTestTags.deleteButtonTag(receipt.attachmentId))
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, previewClicks)
        composeRule.onNodeWithTag(PassbookReceiptTestTags.DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText(expectedDeleteDialogTitle)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun `PassbookReceiptAttachmentsStrip and Viewer expose dedicated loading descriptions and viewer heading`() {
        val attachingCd = context.getString(R.string.passbook_receipt_attaching_cd)
        assertFalse(attachingCd.contains("%"))

        val receipt =
            PassbookReceiptAttachment(
                attachmentId = "rcpt_a11y_2",
                transactionId = "SMS-9051",
                displayName = "flight_invoice.png",
                mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                relativeFilePath = "passbook_receipts/rcpt_a11y_2.enc",
                plaintextByteSize = 1024L,
                encryptedByteSize = 1054L,
                sha256Hex = "abcd",
                imageWidth = 4,
                imageHeight = 4,
                pageCount = null,
                createdAtEpochMillis = 1_798_100_000_000L,
                updatedAtEpochMillis = 1_798_100_000_000L,
            )
        val decryptingCd = context.getString(R.string.passbook_receipt_viewer_decrypting_cd, receipt.displayName)
        assertFalse(decryptingCd.contains("%"))
        val deferred = CompletableDeferred<Result<ByteArray>>()

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookReceiptAttachmentsStrip(
                    attachments = listOf(receipt),
                    isAttaching = true,
                    feedbackMessage = null,
                    onAddPhotoClick = {},
                    onAddPdfClick = {},
                    onPreviewAttachment = {},
                    onDeleteAttachment = {},
                    onDismissFeedback = {},
                )
                PassbookReceiptViewerDialog(
                    attachment = receipt,
                    loadReceiptBytes = { deferred.await() },
                    onDelete = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(attachingCd).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(decryptingCd).assertIsDisplayed()
        composeRule
            .onNodeWithText(receipt.displayName)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        deferred.cancel()
    }

    @Test
    fun `PassbookReceiptViewerDialog announces errors assertively and PDF pagination updates politely`() {
        val receipt =
            PassbookReceiptAttachment(
                attachmentId = "rcpt_a11y_err",
                transactionId = "SMS-9052",
                displayName = "broken.png",
                mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                relativeFilePath = "passbook_receipts/rcpt_a11y_err.enc",
                plaintextByteSize = 64L,
                encryptedByteSize = 94L,
                sha256Hex = "beef",
                imageWidth = 4,
                imageHeight = 4,
                pageCount = null,
                createdAtEpochMillis = 1_798_100_000_000L,
                updatedAtEpochMillis = 1_798_100_000_000L,
            )
        val expectedError = context.getString(R.string.passbook_receipt_viewer_error)

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookReceiptViewerDialog(
                    attachment = receipt,
                    loadReceiptBytes = { Result.failure(IllegalStateException("decrypt failed")) },
                    onDelete = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(expectedError)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
    }

    @Test
    fun `OfflinePdfReceiptViewer announces page indicator politely and navigates pages`() {
        val fakeHandle =
            object : PdfDocumentHandle {
                override val pageCount: Int = 2

                override fun renderPage(pageIndex: Int): Bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)

                override fun close() = Unit
            }
        val sessionHolder = PdfRendererSessionHolder(openDocument = { fakeHandle })

        try {
            composeRule.setContent {
                MySmsTheme(darkTheme = false, dynamicColor = false) {
                    OfflinePdfReceiptViewer(
                        cacheDir = tempFilesDir,
                        attachmentId = "rcpt_pdf_pages_1",
                        pdfBytes = "%PDF-1.4\n%%EOF".encodeToByteArray(),
                        sessionHolder = sessionHolder,
                    )
                }
            }

            composeRule.waitUntil(timeoutMillis = 3_000L) {
                composeRule
                    .onAllNodesWithTag(PassbookReceiptTestTags.VIEWER_PDF_PAGE_INDICATOR)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule
                .onNodeWithTag(PassbookReceiptTestTags.VIEWER_PDF_PAGE_INDICATOR)
                .assertIsDisplayed()
                .assertTextEquals(context.getString(R.string.passbook_receipt_viewer_page_indicator, 1, 2))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

            composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_PDF_NEXT).performClick()
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag(PassbookReceiptTestTags.VIEWER_PDF_PAGE_INDICATOR)
                .assertTextEquals(context.getString(R.string.passbook_receipt_viewer_page_indicator, 2, 2))
        } finally {
            sessionHolder.closeAndDeleteTempFile()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    @Suppress("LongMethod")
    fun `OfflineImageReceiptViewer supports single-pointer zoom controls and modifier-gated keyboard zoom`() {
        var lastScale = 1f
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                Box(modifier = Modifier.size(320.dp, 520.dp)) {
                    OfflineImageReceiptViewer(
                        imageBytes = tinyPngBytes,
                        displayName = "zoom_receipt.png",
                        onTransformChanged = { scale, _ -> lastScale = scale },
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(PassbookReceiptTestTags.VIEWER_ZOOM_CONTROLS).fetchSemanticsNodes().isNotEmpty()
        }

        val zoomLevelNode = composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_ZOOM_LEVEL)
        val zoomOutNode = composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_ZOOM_OUT)
        val zoomResetNode = composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_ZOOM_RESET)
        val zoomInNode = composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_ZOOM_IN)

        zoomLevelNode
            .assertIsDisplayed()
            .assertTextEquals("100%")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        zoomOutNode.assertIsNotEnabled()
        zoomResetNode.assertIsNotEnabled()
        zoomInNode.assertIsEnabled()

        // Single-pointer zoom in, zoom out, and reset
        zoomInNode.performClick()
        composeRule.waitForIdle()
        assertEquals(1.5f, lastScale, 0.001f)
        zoomLevelNode.assertTextEquals("150%")
        zoomOutNode.assertIsEnabled()
        zoomResetNode.assertIsEnabled()

        zoomInNode.performClick()
        composeRule.waitForIdle()
        assertEquals(2.0f, lastScale, 0.001f)
        zoomLevelNode.assertTextEquals("200%")

        zoomResetNode.performClick()
        composeRule.waitForIdle()
        assertEquals(1.0f, lastScale, 0.001f)
        zoomLevelNode.assertTextEquals("100%")
        zoomOutNode.assertIsNotEnabled()

        // Unmodified character key '+' must NOT zoom (WCAG 2.2 SC 2.1.4)
        zoomInNode.requestFocus()
        composeRule.waitForIdle()
        zoomInNode.performKeyInput { pressKey(Key.Plus) }
        composeRule.waitForIdle()
        assertEquals(1.0f, lastScale, 0.001f)
        zoomLevelNode.assertTextEquals("100%")

        // Modifier-gated Ctrl+Plus zooms in and Ctrl+0 resets zoom (WCAG 2.2 SC 2.1.1 / SC 2.1.4)
        zoomInNode.performKeyInput {
            withKeyDown(Key.CtrlLeft) {
                pressKey(Key.Plus)
            }
        }
        composeRule.waitForIdle()
        assertEquals(1.5f, lastScale, 0.001f)
        zoomLevelNode.assertTextEquals("150%")

        zoomInNode.performKeyInput {
            withKeyDown(Key.CtrlLeft) {
                pressKey(Key.Zero)
            }
        }
        composeRule.waitForIdle()
        assertEquals(1.0f, lastScale, 0.001f)
        zoomLevelNode.assertTextEquals("100%")
    }

    @Test
    fun `PassbookReceiptAttachmentsStrip reflows action buttons vertically at 200 percent font scale`() {
        val receipt =
            PassbookReceiptAttachment(
                attachmentId = "rcpt_reflow_1",
                transactionId = "SMS-9053",
                displayName = "very_long_tax_invoice_filename_2026_q4.pdf",
                mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                relativeFilePath = "passbook_receipts/rcpt_reflow_1.enc",
                plaintextByteSize = 24_576L,
                encryptedByteSize = 24_606L,
                sha256Hex = "cafe",
                imageWidth = null,
                imageHeight = null,
                pageCount = 3,
                createdAtEpochMillis = 1_798_100_000_000L,
                updatedAtEpochMillis = 1_798_100_000_000L,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme(darkTheme = false, dynamicColor = false) {
                    Box(modifier = Modifier.width(320.dp)) {
                        PassbookReceiptAttachmentsStrip(
                            attachments = listOf(receipt),
                            isAttaching = false,
                            feedbackMessage = null,
                            onAddPhotoClick = {},
                            onAddPdfClick = {},
                            onPreviewAttachment = {},
                            onDeleteAttachment = {},
                            onDismissFeedback = {},
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        val photoBounds = composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PHOTO_BUTTON).getUnclippedBoundsInRoot()
        val pdfBounds = composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PDF_BUTTON).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Add Photo and Add PDF buttons to stack vertically at 200% font scale: photo=$photoBounds pdf=$pdfBounds",
            pdfBounds.top >= photoBounds.bottom,
        )
        composeRule.onNodeWithTag(PassbookReceiptTestTags.chipTag(receipt.attachmentId)).assertIsDisplayed()
    }

    @Test
    fun `PassbookReceiptViewerDialog retry button re-invokes loadReceiptBytes and recovers on success`() {
        val receipt =
            PassbookReceiptAttachment(
                attachmentId = "rcpt_retry_decrypt",
                transactionId = "SMS-9060",
                displayName = "retry_receipt.png",
                mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                relativeFilePath = "passbook_receipts/rcpt_retry_decrypt.enc",
                plaintextByteSize = tinyPngBytes.size.toLong(),
                encryptedByteSize = tinyPngBytes.size.toLong() + 30L,
                sha256Hex = PassbookReceiptVaultCrypto.computeSha256Hex(tinyPngBytes),
                imageWidth = 4,
                imageHeight = 4,
                pageCount = null,
                createdAtEpochMillis = 1_798_100_000_000L,
                updatedAtEpochMillis = 1_798_100_000_000L,
            )
        var attempts = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookReceiptViewerDialog(
                    attachment = receipt,
                    loadReceiptBytes = {
                        attempts += 1
                        if (attempts == 1) {
                            Result.failure(IllegalStateException("transient decrypt failure"))
                        } else {
                            Result.success(tinyPngBytes)
                        }
                    },
                    onDelete = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.waitForIdle()
        assertEquals(1, attempts)
        composeRule
            .onNodeWithText(context.getString(R.string.passbook_receipt_viewer_error))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookReceiptTestTags.VIEWER_RETRY_BUTTON)
            .assertIsDisplayed()
            .performClick()

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(PassbookReceiptTestTags.VIEWER_IMAGE).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, attempts)
        composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_IMAGE).assertIsDisplayed()
    }

    @Test
    fun `OfflineImageReceiptViewer retry button re-runs image decoding and recovers`() {
        var decodeAttempts = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                OfflineImageReceiptViewer(
                    imageBytes = tinyPngBytes,
                    displayName = "retry_decode.png",
                    decodeBitmap = {
                        decodeAttempts += 1
                        if (decodeAttempts == 1) {
                            null
                        } else {
                            Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
                        }
                    },
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodesWithTag(PassbookReceiptTestTags.VIEWER_RETRY_BUTTON)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(1, decodeAttempts)
        composeRule.onNodeWithText(context.getString(R.string.passbook_receipt_viewer_error)).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_RETRY_BUTTON).performClick()

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(PassbookReceiptTestTags.VIEWER_IMAGE).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, decodeAttempts)
        composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_IMAGE).assertIsDisplayed()
    }

    @Test
    fun `OfflinePdfReceiptViewer retry resets stale PdfRendererSessionHolder resources and recovers`() {
        var openCount = 0
        var firstHandleClosed = false
        var firstTempFile: File? = null
        val sessionHolder =
            PdfRendererSessionHolder(
                openDocument = { file ->
                    openCount += 1
                    if (openCount == 1) {
                        firstTempFile = file
                        object : PdfDocumentHandle {
                            override val pageCount: Int = 1

                            override fun renderPage(pageIndex: Int): Bitmap = throw IllegalStateException("broken renderer handle")

                            override fun close() {
                                firstHandleClosed = true
                            }
                        }
                    } else {
                        object : PdfDocumentHandle {
                            override val pageCount: Int = 1

                            override fun renderPage(pageIndex: Int): Bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)

                            override fun close() = Unit
                        }
                    }
                },
            )

        try {
            composeRule.setContent {
                MySmsTheme(darkTheme = false, dynamicColor = false) {
                    OfflinePdfReceiptViewer(
                        cacheDir = tempFilesDir,
                        attachmentId = "rcpt_pdf_retry_1",
                        pdfBytes = "%PDF-1.4\n%%EOF".encodeToByteArray(),
                        sessionHolder = sessionHolder,
                    )
                }
            }

            composeRule.waitUntil(timeoutMillis = 3_000L) {
                composeRule
                    .onAllNodesWithTag(PassbookReceiptTestTags.VIEWER_RETRY_BUTTON)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            assertEquals(1, openCount)
            assertTrue("Expected failed renderPage to close stale PdfDocumentHandle", firstHandleClosed)
            assertFalse("Expected failed renderPage to delete stale temp PDF file", firstTempFile?.exists() == true)
            composeRule.onNodeWithText(context.getString(R.string.passbook_receipt_viewer_pdf_error)).assertIsDisplayed()

            composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_RETRY_BUTTON).performClick()

            composeRule.waitUntil(timeoutMillis = 3_000L) {
                composeRule
                    .onAllNodesWithTag(PassbookReceiptTestTags.VIEWER_PDF_PAGE)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            assertEquals(2, openCount)
            composeRule.onNodeWithTag(PassbookReceiptTestTags.VIEWER_PDF_PAGE).assertIsDisplayed()
        } finally {
            sessionHolder.closeAndDeleteTempFile()
        }
    }
}
