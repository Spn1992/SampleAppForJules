package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.feature.finance.PassbookReceiptAttachmentRepository
import com.mysmsapp.privatesms.feature.finance.PassbookReceiptAttachmentViewModel
import com.mysmsapp.privatesms.feature.finance.PassbookReceiptTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayInputStream
import java.io.File
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN984FinanceLockReceiptAttachmentTest {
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

    private class CapturingRegistry : ActivityResultRegistry() {
        var lastRequestCode: Int? = null
            private set

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            lastRequestCode = requestCode
        }
    }

    private class ReceiptTestHarness(
        val financeAuth: FinanceAuthSessionManager,
        val passbookViewModel: PassbookViewModel,
        val receiptViewModel: PassbookReceiptAttachmentViewModel,
        val transactionId: String,
        private val onClose: () -> Unit,
    ) : AutoCloseable {
        override fun close() {
            onClose()
        }
    }

    private fun createHarness(clock: () -> Long): ReceiptTestHarness {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val tempDir = File(context.cacheDir, "wave_n984_receipt_${System.nanoTime()}").apply { mkdirs() }
        val viewModelStore = ViewModelStore()
        val now = clock()
        val financeAuth =
            FinanceAuthSessionManager(
                clockMillis = clock,
                pbkdf2Iterations = 10_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val passbookViewModel = PassbookViewModel(initialReferenceTimeMillis = now, financeAuthSessionManager = financeAuth)
        val sms =
            PassbookSmsRecord(
                smsId = "sms-n984-1",
                senderAddress = "AX-HDFCBK-S",
                body = "Rs 450.00 debited from A/c XX4821 on 15-01-25 to VPA swiggy@okaxis (UPI Ref No 501512345678).",
                timestampEpochMillis = now - 60_000L,
            )
        runBlocking { passbookViewModel.ingestMessages(messages = listOf(sms), referenceTimeMillis = now) }
        val txnId =
            passbookViewModel.uiState.value.summary.settledActivity
                .first()
                .id
        passbookViewModel.selectTransaction(txnId)
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val repository =
            PassbookReceiptAttachmentRepository(
                context = context,
                dao = database.passbookReceiptAttachmentDao(),
                vaultCrypto = PassbookReceiptVaultCrypto.createForTest(tempDir, key),
            )
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    PassbookReceiptAttachmentViewModel(context = context, repository = repository) as T
            }
        val receiptViewModel = ViewModelProvider(viewModelStore, factory)[PassbookReceiptAttachmentViewModel::class.java]
        return ReceiptTestHarness(
            financeAuth = financeAuth,
            passbookViewModel = passbookViewModel,
            receiptViewModel = receiptViewModel,
            transactionId = txnId,
            onClose = {
                viewModelStore.clear()
                database.close()
                tempDir.deleteRecursively()
            },
        )
    }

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

    private fun registerContentUri(
        uri: Uri,
        bytes: ByteArray,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Shadows.shadowOf(context.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))
    }

    private fun mountSection(
        harness: ReceiptTestHarness,
        registry: CapturingRegistry,
    ) {
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = registry
            }
        composeRule.setContent {
            MySmsTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                    FinancePassbookSection(
                        activity = composeRule.activity,
                        financeAuthSessionManager = harness.financeAuth,
                        vaultBiometricAuthenticator = fakeBiometrics(),
                        onOpenSourceSms = {},
                        passbookViewModel = harness.passbookViewModel,
                        passbookReceiptViewModel = harness.receiptViewModel,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun attachingReceiptWithFinanceLockEnabledSucceedsAcrossOnStopAndPreservesUnsavedEdits() {
        var now = 1_736_935_200_000L
        val registry = CapturingRegistry()
        val photoUri = Uri.parse("content://com.mysmsapp.privatesms.test/coffee.png")
        registerContentUri(photoUri, TINY_PNG_BYTES)

        createHarness { now }.use { harness ->
            mountSection(harness, registry)
            composeRule.onNodeWithTag("detail_note_input").performScrollTo().performTextInput("Team lunch")
            composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PHOTO_BUTTON).performScrollTo().performClick()
            composeRule.waitForIdle()
            val requestCode = checkNotNull(registry.lastRequestCode)

            // Simulate ON_STOP from both lifecycle observer and MainActivity background tracker
            composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            lockAppSessionsOnBackground(
                vaultAuthSessionManager = null,
                financeAuthSessionManager = harness.financeAuth,
                smsNotificationDispatcherProvider = { null },
            )
            assertTrue(harness.financeAuth.isFinanceUnlocked.value)
            assertFalse(harness.passbookViewModel.uiState.value.isFinanceLocked)

            // Return picked photo within 60s grace window
            now += 15_000L
            composeRule.runOnUiThread { registry.dispatchResult(requestCode, photoUri) }
            composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper()
                runBlocking {
                    harness.receiptViewModel
                        .observeTransactionUiState(harness.transactionId)
                        .first()
                        .attachments
                        .isNotEmpty()
                }
            }

            val saved =
                runBlocking {
                    harness.receiptViewModel
                        .observeTransactionUiState(harness.transactionId)
                        .first()
                        .attachments
                }
            assertEquals(1, saved.size)
            composeRule.onNodeWithTag(PassbookReceiptTestTags.chipTag(saved.first().attachmentId)).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("detail_note_input").performScrollTo().assertTextContains("Team lunch")
        }
    }

    @Test
    fun cancellingPickerClearsGraceTokenSoNextOnStopLocksImmediately() {
        var now = 1_736_935_200_000L
        val registry = CapturingRegistry()

        createHarness { now }.use { harness ->
            mountSection(harness, registry)
            composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PDF_BUTTON).performScrollTo().performClick()
            composeRule.waitForIdle()
            val requestCode = checkNotNull(registry.lastRequestCode)

            composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            assertTrue(harness.financeAuth.isFinanceUnlocked.value)

            // User cancels picker
            now += 5_000L
            composeRule.runOnUiThread { registry.dispatchResult(requestCode, null) }
            composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            composeRule.waitForIdle()
            assertTrue(harness.financeAuth.isFinanceUnlocked.value)

            // Subsequent ON_STOP must lock immediately
            composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            assertFalse(harness.financeAuth.isFinanceUnlocked.value)
            assertTrue(harness.passbookViewModel.uiState.value.isFinanceLocked)
        }
    }

    @Test
    fun expiredGraceWindowLocksFinancePassbookPreventsAttachAndShowsFeedbackAfterUnlock() {
        var now = 1_736_935_200_000L
        val registry = CapturingRegistry()
        val photoUri = Uri.parse("content://com.mysmsapp.privatesms.test/expired.png")
        registerContentUri(photoUri, TINY_PNG_BYTES)

        createHarness { now }.use { harness ->
            mountSection(harness, registry)
            composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PHOTO_BUTTON).performScrollTo().performClick()
            composeRule.waitForIdle()
            val requestCode = checkNotNull(registry.lastRequestCode)

            composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            assertTrue(harness.financeAuth.isFinanceUnlocked.value)

            // Advance past 60s grace window before picker returns
            now += FinanceAuthSessionManager.DEFAULT_EXTERNAL_PICKER_GRACE_MILLIS + 1_000L
            composeRule.runOnUiThread { registry.dispatchResult(requestCode, photoUri) }
            composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            composeRule.waitForIdle()

            assertFalse(harness.financeAuth.isFinanceUnlocked.value)
            assertTrue(harness.passbookViewModel.uiState.value.isFinanceLocked)
            assertTrue(
                runBlocking {
                    harness.receiptViewModel
                        .observeTransactionUiState(harness.transactionId)
                        .first()
                        .attachments
                        .isEmpty()
                },
            )
            composeRule.onNodeWithTag("locked_passbook_card").assertIsDisplayed()
            composeRule.onNodeWithTag("passbook_auth_feedback").assertIsDisplayed()

            // Unlock via biometrics -> clear feedback remains visible after unlock
            composeRule.onNodeWithTag("passbook_unlock_biometrics_btn").performClick()
            composeRule.waitForIdle()
            assertTrue(harness.financeAuth.isFinanceUnlocked.value)
            composeRule.onNodeWithTag("passbook_auth_feedback").assertIsDisplayed()
        }
    }

    @Test
    fun explicitLockSessionInvalidatesGraceAndWholeAppLockRemainsUnconditional() {
        val now = 1_736_935_200_000L
        val financeAuth =
            FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val vaultAuth =
            VaultAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(true)
            }

        assertTrue(financeAuth.armExternalPickerGraceWindow())
        lockAppSessionsOnBackground(
            vaultAuthSessionManager = vaultAuth,
            financeAuthSessionManager = financeAuth,
            smsNotificationDispatcherProvider = { null },
        )
        // Whole-App Lock locks unconditionally; Finance Lock defers during active grace
        assertFalse(vaultAuth.isAppUnlocked.value)
        assertTrue(financeAuth.isFinanceUnlocked.value)

        // Explicit lockSession locks Finance immediately and invalidates grace token
        financeAuth.lockSession()
        assertFalse(financeAuth.isFinanceUnlocked.value)
        assertFalse(financeAuth.consumeExternalPickerGraceWindow())
    }

    companion object {
        private val TINY_PNG_BYTES =
            byteArrayOf(
                0x89.toByte(),
                0x50,
                0x4E,
                0x47,
                0x0D,
                0x0A,
                0x1A,
                0x0A,
                0x00,
                0x00,
                0x00,
                0x0D,
                0x49,
                0x48,
                0x44,
                0x52,
                0x00,
                0x00,
                0x00,
                0x01,
                0x00,
                0x00,
                0x00,
                0x01,
                0x08,
                0x06,
                0x00,
                0x00,
                0x00,
                0x1F,
                0x15,
                0xC4.toByte(),
                0x89.toByte(),
                0x00,
                0x00,
                0x00,
                0x0A,
                0x49,
                0x44,
                0x41,
                0x54,
                0x78,
                0x9C.toByte(),
                0x63,
                0x00,
                0x01,
                0x00,
                0x00,
                0x05,
                0x00,
                0x01,
                0x0D,
                0x0A,
                0x2D,
                0xB4.toByte(),
                0x00,
                0x00,
                0x00,
                0x00,
                0x49,
                0x45,
                0x4E,
                0x44,
                0xAE.toByte(),
                0x42,
                0x60,
                0x82.toByte(),
            )
    }
}
