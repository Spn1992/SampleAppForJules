package com.mysmsapp.privatesms.feature.finance

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN984PassbookReceiptPickerHoistTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private class CapturingActivityResultRegistry(
        var throwActivityNotFound: Boolean = false,
    ) : ActivityResultRegistry() {
        var lastRequestCode: Int? = null
            private set
        var launchCount: Int = 0
            private set

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            if (throwActivityNotFound) {
                throw ActivityNotFoundException("No picker installed")
            }
            lastRequestCode = requestCode
            launchCount += 1
        }
    }

    private fun sampleTransaction(): FinancialTransaction =
        FinancialTransaction(
            id = "txn_hoist_1",
            sourceSmsId = "sms_hoist_1",
            accountId = "acct_hdfc_4821",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            rrn = "501512345678",
            merchantRaw = "BLUE TOKAI",
            merchantNormalized = "blue tokai",
            merchantDisplayName = "Blue Tokai",
            amountPaise = 52_500L,
            occurredAtEpochMillis = 1_798_100_000_000L,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            confidence = 0.99f,
        )

    private fun mountPassbookScreen(
        txn: FinancialTransaction,
        registry: CapturingActivityResultRegistry,
        isLockedProvider: () -> Boolean,
        attachedTxnIds: MutableList<String>,
        graceCallbacks: PassbookReceiptPickerGraceCallbacks,
    ) {
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = registry
            }
        val emptyState = PassbookUiState.empty()
        composeRule.setContent {
            val locked = isLockedProvider()
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides registryOwner,
                    LocalPassbookReceiptHostCallbacks provides
                        PassbookReceiptHostCallbacks(
                            isFinanceLocked = locked,
                            onAttachReceipt = { txnId, _, _, _ -> attachedTxnIds += txnId },
                            onDeleteReceipt = {},
                            onLoadReceiptBytes = { Result.failure(IllegalStateException("unused")) },
                            onDismissFeedback = {},
                        ),
                    LocalPassbookReceiptPickerGraceCallbacks provides graceCallbacks,
                ) {
                    PassbookScreen(
                        state =
                            emptyState.copy(
                                isFinanceLockEnabled = true,
                                isFinanceLocked = locked,
                                summary =
                                    emptyState.summary.copy(
                                        settledActivity = listOf(txn),
                                        allTransactions = listOf(txn),
                                    ),
                                selectedTransactionId = if (locked) null else txn.id,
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
    }

    @Test
    fun hoistedLaunchersStayRegisteredWhenLockedAndSurfaceFeedbackAfterUnlock() {
        val txn = sampleTransaction()
        val registry = CapturingActivityResultRegistry()
        var isFinanceLocked by mutableStateOf(false)
        var beforeLaunchCalls = 0
        var pickerReturnedCalls = 0
        val attachedTxnIds = mutableListOf<String>()

        mountPassbookScreen(
            txn = txn,
            registry = registry,
            isLockedProvider = { isFinanceLocked },
            attachedTxnIds = attachedTxnIds,
            graceCallbacks =
                PassbookReceiptPickerGraceCallbacks(
                    onBeforeLaunchPicker = { beforeLaunchCalls += 1 },
                    onPickerReturned = {
                        pickerReturnedCalls += 1
                        !isFinanceLocked
                    },
                ),
        )

        composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PHOTO_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, beforeLaunchCalls)
        assertEquals(1, registry.launchCount)
        val requestCode = checkNotNull(registry.lastRequestCode)

        // Lock Finance Passbook (unmounts TransactionDetailOverlay), then dispatch picker result
        isFinanceLocked = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("locked_passbook_card").assertIsDisplayed()

        composeRule.runOnUiThread {
            registry.dispatchResult(requestCode, Uri.parse("content://test/receipt.jpg"))
        }
        composeRule.waitForIdle()

        assertEquals(1, pickerReturnedCalls)
        assertTrue(attachedTxnIds.isEmpty())
        composeRule.onNodeWithTag("passbook_auth_feedback").assertIsDisplayed()
        composeRule.onNodeWithText(RECEIPT_PICKER_LOCKED_FEEDBACK_MESSAGE).assertIsDisplayed()

        // Unlock -> feedback remains visible after unlock and can be dismissed
        isFinanceLocked = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_auth_feedback").assertIsDisplayed()
        composeRule.onNodeWithText(RECEIPT_PICKER_LOCKED_FEEDBACK_MESSAGE).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookReceiptTestTags.LOCKED_PICKER_FEEDBACK_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithTag("passbook_auth_feedback").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun cancellingPickerConsumesGraceCallbackWithoutAttachingOrShowingLockedError() {
        val txn = sampleTransaction()
        val registry = CapturingActivityResultRegistry()
        var pickerReturnedCalls = 0
        val attachedTxnIds = mutableListOf<String>()

        mountPassbookScreen(
            txn = txn,
            registry = registry,
            isLockedProvider = { false },
            attachedTxnIds = attachedTxnIds,
            graceCallbacks =
                PassbookReceiptPickerGraceCallbacks(
                    onPickerReturned = {
                        pickerReturnedCalls += 1
                        true
                    },
                ),
        )

        composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PDF_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        val requestCode = checkNotNull(registry.lastRequestCode)

        composeRule.runOnUiThread {
            registry.dispatchResult(requestCode, null)
        }
        composeRule.waitForIdle()

        assertEquals(1, pickerReturnedCalls)
        assertTrue(attachedTxnIds.isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("passbook_auth_feedback").fetchSemanticsNodes().isEmpty())
    }

    @Test
    @Suppress("LongMethod")
    fun activityNotFoundShowsLocalizedTransactionScopedFeedbackWithoutCrashingAndClearsOnDismissOrNextLaunch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val txnA = sampleTransaction()
        val txnB = txnA.copy(id = "txn_hoist_2", sourceSmsId = "sms_hoist_2", merchantDisplayName = "Third Wave")
        val registry = CapturingActivityResultRegistry(throwActivityNotFound = true)
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = registry
            }
        var selectedTxnId by mutableStateOf<String?>(txnA.id)
        var beforeLaunchCalls = 0
        var pickerReturnedCalls = 0
        val emptyState = PassbookUiState.empty()

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides registryOwner,
                    LocalPassbookReceiptHostCallbacks provides
                        PassbookReceiptHostCallbacks(
                            isFinanceLocked = false,
                            onAttachReceipt = { _, _, _, _ -> },
                            onDeleteReceipt = {},
                            onLoadReceiptBytes = { Result.failure(IllegalStateException("unused")) },
                            onDismissFeedback = {},
                        ),
                    LocalPassbookReceiptPickerGraceCallbacks provides
                        PassbookReceiptPickerGraceCallbacks(
                            onBeforeLaunchPicker = { beforeLaunchCalls += 1 },
                            onPickerReturned = {
                                pickerReturnedCalls += 1
                                true
                            },
                        ),
                ) {
                    PassbookScreen(
                        state =
                            emptyState.copy(
                                isFinanceLockEnabled = true,
                                isFinanceLocked = false,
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
                        onSelectTransaction = { selectedTxnId = it },
                        onApplyOverride = { _, _, _ -> },
                        onOpenSourceSms = {},
                    )
                }
            }
        }

        // Photo picker unavailable -> does not crash, restores grace state, shows localized inline feedback
        composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PHOTO_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, beforeLaunchCalls)
        assertEquals(1, pickerReturnedCalls)
        composeRule
            .onNodeWithTag(PassbookReceiptTestTags.FEEDBACK_TEXT)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.passbook_receipt_error_photo_picker_unavailable))

        // Switching to another transaction hides txnA's picker unavailable feedback
        selectedTxnId = txnB.id
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithTag(PassbookReceiptTestTags.FEEDBACK_TEXT).fetchSemanticsNodes().isEmpty())

        // Switching back to txnA still shows it and dismissing clears it
        selectedTxnId = txnA.id
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookReceiptTestTags.FEEDBACK_TEXT).performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithContentDescription(context.getString(R.string.passbook_receipt_dismiss_feedback_cd))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithTag(PassbookReceiptTestTags.FEEDBACK_TEXT).fetchSemanticsNodes().isEmpty())

        // PDF picker unavailable -> shows PDF-specific localized message
        composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PDF_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(2, beforeLaunchCalls)
        assertEquals(2, pickerReturnedCalls)
        composeRule
            .onNodeWithTag(PassbookReceiptTestTags.FEEDBACK_TEXT)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.passbook_receipt_error_pdf_picker_unavailable))

        // Next successful picker launch clears prior unavailable feedback
        registry.throwActivityNotFound = false
        composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PHOTO_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, registry.launchCount)
        assertTrue(composeRule.onAllNodesWithTag(PassbookReceiptTestTags.FEEDBACK_TEXT).fetchSemanticsNodes().isEmpty())
    }
}
