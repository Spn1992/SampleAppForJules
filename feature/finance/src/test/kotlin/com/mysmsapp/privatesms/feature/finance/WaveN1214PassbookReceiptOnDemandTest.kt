package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentDao
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1214PassbookReceiptOnDemandTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var tempFilesDir: File
    private lateinit var vaultCrypto: PassbookReceiptVaultCrypto
    private lateinit var countingDao: CountingPassbookReceiptAttachmentDao
    private lateinit var repository: PassbookReceiptAttachmentRepository
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var viewModel: PassbookReceiptAttachmentViewModel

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
        tempFilesDir = Files.createTempDirectory("wave_n1214_receipt_on_demand").toFile()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        vaultCrypto = PassbookReceiptVaultCrypto.createForTest(tempFilesDir, key)
        countingDao = CountingPassbookReceiptAttachmentDao(db.passbookReceiptAttachmentDao())
        repository =
            PassbookReceiptAttachmentRepository(
                context = context,
                dao = countingDao,
                vaultCrypto = vaultCrypto,
            )
        viewModelStore = ViewModelStore()
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    PassbookReceiptAttachmentViewModel(
                        context = context,
                        repository = repository,
                    ) as T
            }
        viewModel = ViewModelProvider(viewModelStore, factory)[PassbookReceiptAttachmentViewModel::class.java]
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        ShadowLooper.idleMainLooper()
        if (db.isOpen) db.close()
        tempFilesDir.deleteRecursively()
    }

    @Test
    fun `Passbook launch performs zero receipt queries and opening detail sheet is O(1) bounded and cancels on close`() {
        val txnTarget = sampleTransaction("SMS-TARGET", "Target Merchant")
        val txnOther = sampleTransaction("SMS-OTHER", "Other Merchant")
        seedHistoricalReceipts(txnTarget.id, txnOther.id, backgroundTxnCount = 18)
        countingDao.resetCounters()

        var selectedTxnId by mutableStateOf<String?>(null)
        mountPassbookScreen(
            transactions = listOf(txnTarget, txnOther),
            selectedTxnIdProvider = { selectedTxnId },
            onSelectTransaction = { selectedTxnId = it },
        )

        // 1. Launch with no detail sheet open -> zero receipt reads
        assertEquals(0, countingDao.observeAllCalls.get())
        assertEquals(0, countingDao.getAllSnapshotCalls.get())
        assertTrue(countingDao.observedTransactionIds.isEmpty())
        assertEquals(0, countingDao.activeTransactionSubscriptions.get())

        // 2. Open detail sheet for txnTarget -> indexed query for txnTarget only, bounded to 5 rows in creation order
        selectedTxnId = txnTarget.id
        waitForChip("rcpt_target_5")

        assertEquals(0, countingDao.observeAllCalls.get())
        assertEquals(listOf(txnTarget.id), countingDao.observedTransactionIds)
        assertEquals(1, countingDao.activeTransactionSubscriptions.get())
        assertEquals(PassbookReceiptVaultCrypto.MAX_RECEIPTS_PER_TRANSACTION, countingDao.maxRowsEmitted.get())
        assertEquals(
            listOf("rcpt_target_1", "rcpt_target_2", "rcpt_target_3", "rcpt_target_4", "rcpt_target_5"),
            currentAttachments(txnTarget.id).map { it.attachmentId },
        )

        // 3. Switch to txnOther -> cancels txnTarget subscription and observes only txnOther
        selectedTxnId = txnOther.id
        waitForChip("rcpt_other_1")

        assertEquals(0, countingDao.observeAllCalls.get())
        assertEquals(1, countingDao.activeTransactionSubscriptions.get())
        composeRule.onAllNodesWithTag(PassbookReceiptTestTags.chipTag("rcpt_target_1")).assertCountEquals(0)
        composeRule.onNodeWithTag(PassbookReceiptTestTags.chipTag("rcpt_other_1")).performScrollTo().assertIsDisplayed()

        // 4. Close detail sheet -> cancels active per-transaction subscription
        selectedTxnId = null
        composeRule.waitForIdle()
        assertEquals(0, countingDao.activeTransactionSubscriptions.get())
        assertEquals(0, countingDao.observeAllCalls.get())
    }

    @Test
    fun `attach and delete use primary-key lookup without full-table scan or root PassbookScreen recomposition`() {
        val txnEdit = sampleTransaction("SMS-EDIT", "Edit Merchant")
        seedHistoricalReceipts("SMS-BACKGROUND-ONLY", "SMS-OTHER-ONLY", backgroundTxnCount = 10)
        countingDao.resetCounters()

        var rootCompositions = 0
        var lastObservedCallbacks: PassbookReceiptHostCallbacks? = null
        mountPassbookScreen(
            transactions = listOf(txnEdit),
            selectedTxnIdProvider = { txnEdit.id },
            onRootComposed = { callbacks ->
                rootCompositions += 1
                lastObservedCallbacks = callbacks
            },
        )
        val compositionsBefore = rootCompositions
        val callbacksBefore = requireNotNull(lastObservedCallbacks)

        // Attach a receipt -> updates detail sheet live without recomposing root or scanning full table
        viewModel.attachReceipt(
            transactionId = txnEdit.id,
            displayName = "dinner_bill.png",
            mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
            openInputStream = { ByteArrayInputStream(tinyPngBytes) },
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            viewModel.feedback.value?.transactionId == txnEdit.id && !viewModel.isAttaching.value
        }
        composeRule.waitForIdle()

        val attached = currentAttachments(txnEdit.id).single()
        val diskFile = vaultCrypto.resolveSafeReceiptFile(attached.relativeFilePath)
        assertTrue(diskFile.isFile)
        composeRule.onNodeWithTag(PassbookReceiptTestTags.chipTag(attached.attachmentId)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookReceiptTestTags.FEEDBACK_TEXT).performScrollTo().assertIsDisplayed()
        assertEquals(0, countingDao.observeAllCalls.get())
        assertEquals(compositionsBefore, rootCompositions)
        assertSame(callbacksBefore, lastObservedCallbacks)

        // Delete receipt -> single primary-key getById lookup, deletes file & row, emits feedback, zero root recompositions
        countingDao.getByIdCalls.clear()
        val expectedDeleteMsg = context.getString(R.string.passbook_receipt_deleted_feedback)
        viewModel.deleteReceipt(attached.attachmentId)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            viewModel.feedback.value?.message == expectedDeleteMsg
        }
        composeRule.waitForIdle()

        assertEquals(0, countingDao.observeAllCalls.get())
        assertEquals(listOf(attached.attachmentId), countingDao.getByIdCalls)
        assertFalse(diskFile.exists())
        assertTrue(currentAttachments(txnEdit.id).isEmpty())
        assertEquals(txnEdit.id, viewModel.feedback.value?.transactionId)
        composeRule.onAllNodesWithTag(PassbookReceiptTestTags.chipTag(attached.attachmentId)).assertCountEquals(0)
        assertEquals(compositionsBefore, rootCompositions)
        assertSame(callbacksBefore, lastObservedCallbacks)
    }

    private fun mountPassbookScreen(
        transactions: List<FinancialTransaction>,
        selectedTxnIdProvider: () -> String?,
        onSelectTransaction: (String?) -> Unit = {},
        onRootComposed: (PassbookReceiptHostCallbacks) -> Unit = {},
    ) {
        val emptyState = PassbookUiState.empty()
        val summary =
            emptyState.summary.copy(
                settledActivity = transactions,
                allTransactions = transactions,
            )
        composeRule.setContent {
            val callbacks =
                remember(viewModel) {
                    PassbookReceiptHostCallbacks(
                        observeTransactionUiState = viewModel::observeTransactionUiState,
                        onAttachReceipt = viewModel::attachReceipt,
                        onDeleteReceipt = viewModel::deleteReceipt,
                        onLoadReceiptBytes = viewModel::loadDecryptedReceiptBytes,
                        onDismissFeedback = viewModel::dismissFeedback,
                    )
                }
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                CompositionLocalProvider(LocalPassbookReceiptHostCallbacks provides callbacks) {
                    SideEffect { onRootComposed(callbacks) }
                    PassbookScreen(
                        state =
                            emptyState.copy(
                                summary = summary,
                                selectedTransactionId = selectedTxnIdProvider(),
                            ),
                        onToggleHideBalances = {},
                        onHeaderLockClick = {},
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = onSelectTransaction,
                        onApplyOverride = { _, _, _ -> },
                        onOpenSourceSms = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun waitForChip(attachmentId: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeRule
                .onAllNodesWithTag(PassbookReceiptTestTags.chipTag(attachmentId))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun currentAttachments(transactionId: String): List<PassbookReceiptAttachment> =
        runBlocking { viewModel.observeTransactionUiState(transactionId).first().attachments }

    private fun seedHistoricalReceipts(
        targetTxnId: String,
        otherTxnId: String,
        backgroundTxnCount: Int,
    ) = runBlocking {
        val entities = mutableListOf<PassbookReceiptAttachmentEntity>()
        // Seed 5 receipts for targetTxnId in non-sorted insertion order to verify ORDER BY created_at, attachment_id
        for (idx in listOf(5, 2, 4, 1, 3)) {
            entities +=
                sampleEntity(
                    attachmentId = "rcpt_target_$idx",
                    transactionId = targetTxnId,
                    createdAt = 1_798_100_000_000L + idx * 1_000L,
                )
        }
        entities += sampleEntity("rcpt_other_1", otherTxnId, 1_798_200_000_000L)
        entities += sampleEntity("rcpt_other_2", otherTxnId, 1_798_200_001_000L)
        for (txnIdx in 1..backgroundTxnCount) {
            for (rcptIdx in 1..3) {
                entities +=
                    sampleEntity(
                        attachmentId = "rcpt_bg_${txnIdx}_$rcptIdx",
                        transactionId = "SMS-BG-$txnIdx",
                        createdAt = 1_798_000_000_000L + txnIdx * 10_000L + rcptIdx,
                    )
            }
        }
        db.passbookReceiptAttachmentDao().upsertAll(entities)
    }

    private fun sampleEntity(
        attachmentId: String,
        transactionId: String,
        createdAt: Long,
    ): PassbookReceiptAttachmentEntity =
        PassbookReceiptAttachmentEntity(
            attachmentId = attachmentId,
            transactionId = transactionId,
            displayName = "$attachmentId.png",
            mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
            relativeFilePath = "${PassbookReceiptVaultCrypto.PASSBOOK_RECEIPTS_DIR_NAME}/$attachmentId.enc",
            plaintextByteSize = 128L,
            encryptedByteSize = 158L,
            sha256Hex = "0123456789abcdef",
            imageWidth = 4,
            imageHeight = 4,
            pageCount = null,
            createdAtEpochMillis = createdAt,
            updatedAtEpochMillis = createdAt,
        )

    private fun sampleTransaction(
        id: String,
        merchantName: String,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = id,
            accountId = "acct_hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            rrn = "501512345678",
            merchantRaw = merchantName.uppercase(),
            merchantNormalized = merchantName.lowercase(),
            merchantDisplayName = merchantName,
            amountPaise = 42_000L,
            occurredAtEpochMillis = 1_798_100_000_000L,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            confidence = 0.99f,
        )
}

@Suppress("TooManyFunctions")
private class CountingPassbookReceiptAttachmentDao(
    private val delegate: PassbookReceiptAttachmentDao,
) : PassbookReceiptAttachmentDao by delegate {
    val observeAllCalls = AtomicInteger(0)
    val getAllSnapshotCalls = AtomicInteger(0)
    val activeTransactionSubscriptions = AtomicInteger(0)
    val maxRowsEmitted = AtomicInteger(0)
    val observedTransactionIds: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val getByIdCalls: MutableList<String> = Collections.synchronizedList(mutableListOf())

    fun resetCounters() {
        observeAllCalls.set(0)
        getAllSnapshotCalls.set(0)
        activeTransactionSubscriptions.set(0)
        maxRowsEmitted.set(0)
        observedTransactionIds.clear()
        getByIdCalls.clear()
    }

    override fun observeAll(): Flow<List<PassbookReceiptAttachmentEntity>> {
        observeAllCalls.incrementAndGet()
        return delegate.observeAll()
    }

    override fun observeByTransactionId(transactionId: String): Flow<List<PassbookReceiptAttachmentEntity>> {
        observedTransactionIds += transactionId
        return delegate
            .observeByTransactionId(transactionId)
            .onStart { activeTransactionSubscriptions.incrementAndGet() }
            .onEach { rows ->
                maxRowsEmitted.accumulateAndGet(rows.size, ::maxOf)
            }.onCompletion { activeTransactionSubscriptions.decrementAndGet() }
    }

    override suspend fun getById(attachmentId: String): PassbookReceiptAttachmentEntity? {
        getByIdCalls += attachmentId
        return delegate.getById(attachmentId)
    }

    override suspend fun getAllSnapshot(): List<PassbookReceiptAttachmentEntity> {
        getAllSnapshotCalls.incrementAndGet()
        return delegate.getAllSnapshot()
    }
}
