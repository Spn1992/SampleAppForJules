package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentDao
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.feature.finance.PassbookReceiptAttachmentRepository
import com.mysmsapp.privatesms.feature.finance.PassbookReceiptAttachmentViewModel
import com.mysmsapp.privatesms.feature.finance.PassbookReceiptTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1214FinancePassbookReceiptOnDemandWiringTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    private fun fakeBiometrics(): VaultBiometricAuthenticator =
        object : VaultBiometricAuthenticator {
            override fun checkAvailability(
                context: Context,
                allowDeviceCredentialFallback: Boolean,
            ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

            override fun authenticate(
                activity: Activity,
                request: VaultBiometricPromptRequest,
                onResult: (VaultBiometricAuthResult) -> Unit,
            ) {
                onResult(VaultBiometricAuthResult.Succeeded)
            }
        }

    @Test
    fun financePassbookSection_doesNotLoadReceiptsAtLaunch_andObservesOnlySelectedTransaction() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val tempDir = File(context.cacheDir, "wave_n1214_app_wiring_${System.nanoTime()}").apply { mkdirs() }
        val viewModelStore = ViewModelStore()
        try {
            val now = 1_736_935_200_000L
            val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
            val passbookViewModel = createPassbookViewModelWithTransaction(now, financeAuth)
            val txnId =
                passbookViewModel.uiState.value.summary.settledActivity
                    .first()
                    .id
            val countingDao = AppCountingReceiptDao(database.passbookReceiptAttachmentDao())
            val receiptViewModel =
                createReceiptViewModelWithSeededRows(context, database, countingDao, tempDir, viewModelStore, txnId, now)

            composeRule.setContent {
                MySmsTheme {
                    FinancePassbookSection(
                        activity = composeRule.activity,
                        financeAuthSessionManager = financeAuth,
                        vaultBiometricAuthenticator = fakeBiometrics(),
                        onOpenSourceSms = {},
                        passbookViewModel = passbookViewModel,
                        passbookReceiptViewModel = receiptViewModel,
                    )
                }
            }
            composeRule.waitForIdle()

            // Launch without an open transaction detail sheet -> zero receipt table queries
            assertEquals(0, countingDao.observeAllCalls.get())
            assertTrue(countingDao.observedTransactionIds.isEmpty())
            assertEquals(0, countingDao.activeSubscriptions.get())

            // Open detail sheet -> observes only selected transaction and renders its receipt chip
            passbookViewModel.selectTransaction(txnId)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper()
                composeRule
                    .onNodeWithTag(PassbookReceiptTestTags.chipTag("rcpt_app_target"))
                    .runCatching { fetchSemanticsNode() }
                    .isSuccess
            }
            composeRule.onNodeWithTag(PassbookReceiptTestTags.chipTag("rcpt_app_target")).performScrollTo().assertIsDisplayed()
            assertEquals(0, countingDao.observeAllCalls.get())
            assertEquals(listOf(txnId), countingDao.observedTransactionIds)
            assertEquals(1, countingDao.activeSubscriptions.get())

            // Close detail sheet -> cancels per-transaction subscription
            passbookViewModel.selectTransaction(null)
            composeRule.waitForIdle()
            assertEquals(0, countingDao.activeSubscriptions.get())
            assertEquals(0, countingDao.observeAllCalls.get())
        } finally {
            viewModelStore.clear()
            ShadowLooper.idleMainLooper()
            if (database.isOpen) database.close()
            tempDir.deleteRecursively()
        }
    }

    private fun createPassbookViewModelWithTransaction(
        now: Long,
        financeAuth: FinanceAuthSessionManager,
    ): PassbookViewModel {
        val passbookViewModel = PassbookViewModel(initialReferenceTimeMillis = now, financeAuthSessionManager = financeAuth)
        val sms =
            PassbookSmsRecord(
                smsId = "sms-n1214-1",
                senderAddress = "AX-HDFCBK-S",
                body = "Rs 450.00 debited from A/c XX4821 on 15-01-25 to VPA swiggy@okaxis (UPI Ref No 501512345678).",
                timestampEpochMillis = now - 60_000L,
            )
        runBlocking { passbookViewModel.ingestMessages(messages = listOf(sms), referenceTimeMillis = now) }
        return passbookViewModel
    }

    @Suppress("LongParameterList")
    private fun createReceiptViewModelWithSeededRows(
        context: Context,
        database: PrivateSmsDatabase,
        countingDao: AppCountingReceiptDao,
        tempDir: File,
        viewModelStore: ViewModelStore,
        txnId: String,
        now: Long,
    ): PassbookReceiptAttachmentViewModel {
        runBlocking {
            database.passbookReceiptAttachmentDao().upsertAll(
                listOf(
                    seedReceiptEntity("rcpt_app_target", txnId, now - 5_000L),
                    seedReceiptEntity("rcpt_app_other", "sms-other-hist", now - 10_000L),
                ),
            )
        }
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val repository =
            PassbookReceiptAttachmentRepository(
                context = context,
                dao = countingDao,
                vaultCrypto = PassbookReceiptVaultCrypto.createForTest(tempDir, key),
            )
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    PassbookReceiptAttachmentViewModel(context = context, repository = repository) as T
            }
        return ViewModelProvider(viewModelStore, factory)[PassbookReceiptAttachmentViewModel::class.java]
    }

    private fun seedReceiptEntity(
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
            sha256Hex = "abcdef0123456789",
            imageWidth = 4,
            imageHeight = 4,
            pageCount = null,
            createdAtEpochMillis = createdAt,
            updatedAtEpochMillis = createdAt,
        )
}

@Suppress("TooManyFunctions")
private class AppCountingReceiptDao(
    private val delegate: PassbookReceiptAttachmentDao,
) : PassbookReceiptAttachmentDao by delegate {
    val observeAllCalls = AtomicInteger(0)
    val activeSubscriptions = AtomicInteger(0)
    val observedTransactionIds: MutableList<String> = Collections.synchronizedList(mutableListOf())

    override fun observeAll(): Flow<List<PassbookReceiptAttachmentEntity>> {
        observeAllCalls.incrementAndGet()
        return delegate.observeAll()
    }

    override fun observeByTransactionId(transactionId: String): Flow<List<PassbookReceiptAttachmentEntity>> {
        observedTransactionIds += transactionId
        return delegate
            .observeByTransactionId(transactionId)
            .onStart { activeSubscriptions.incrementAndGet() }
            .onCompletion { activeSubscriptions.decrementAndGet() }
    }
}
