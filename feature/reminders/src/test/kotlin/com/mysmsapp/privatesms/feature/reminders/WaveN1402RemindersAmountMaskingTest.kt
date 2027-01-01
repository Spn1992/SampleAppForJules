package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1402RemindersAmountMaskingTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = app.packageName
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
                Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun shouldMaskBillAmounts_isTrueWhenEitherFinanceLockOrHidePassbookBalancesIsEnabled() {
        assertFalse(RemindersUiState(isFinanceLocked = false, hidePassbookBalances = false).shouldMaskBillAmounts)
        assertTrue(RemindersUiState(isFinanceLocked = true, hidePassbookBalances = false).shouldMaskBillAmounts)
        assertTrue(RemindersUiState(isFinanceLocked = false, hidePassbookBalances = true).shouldMaskBillAmounts)
        assertTrue(RemindersUiState(isFinanceLocked = true, hidePassbookBalances = true).shouldMaskBillAmounts)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
    fun remindersFeed_masksAllCardAmountsUnderFinanceLockEvenWhenHidePassbookBalancesIsFalse() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val hiddenSpoken = app.getString(R.string.reminder_bill_payment_amount_hidden_cd)
        val expectedMask = maskedVisualPlaceholder(hiddenSpoken)
        val expectedProgressVisual =
            app.getString(R.string.reminder_bill_payment_progress_with_total, expectedMask, expectedMask)
        val expectedProgressSpoken =
            app.getString(R.string.reminder_bill_payment_progress_with_total, hiddenSpoken, hiddenSpoken)

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(state = sampleMaskingUiState(isFinanceLocked = true, hideBalances = false))
            }
        }
        composeRule.waitForIdle()
        saveAllRootViewsScreenshot(File("/tmp/wave_n1402_reminders_finance_locked.png"))

        listOf("5,000", "3,000", "2,000", "649", "24,500").forEach { plaintext ->
            assertTrue(
                "Expected no plaintext amount '$plaintext' under Finance Lock",
                composeRule.onAllNodesWithText(plaintext, substring = true).fetchSemanticsNodes().isEmpty(),
            )
        }

        composeRule.selectReminderFilter(ReminderFilterCategory.BILLS)
        val summaryNode =
            composeRule.onNodeWithTag(RemindersTestTags.UNPAID_BILLS_SUMMARY_CARD).assertIsDisplayed().fetchSemanticsNode()
        assertTrue(
            collectSubtreeContentDescriptions(summaryNode).any { it == hiddenSpoken && !it.contains(expectedMask) },
        )

        composeRule.selectReminderFilter(ReminderFilterCategory.ALL)
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("reminder_card_bill-1"))
        val progressNode =
            composeRule.onNodeWithText(expectedProgressVisual, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(expectedProgressSpoken, progressNode.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull())

        composeRule.selectReminderFilter(ReminderFilterCategory.COMPLETED)
        val completedNode =
            composeRule
                .onNodeWithTag("completed_reminder_card_completed-bill-1")
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertTrue(
            collectSubtreeContentDescriptions(completedNode).any { it.contains(hiddenSpoken) && !it.contains(expectedMask) },
        )
        assertTrue(composeRule.onAllNodesWithText("24,500", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun remindersFeed_masksAutoPayWhenHideBalancesEnabledAndRendersPlaintextWhenBothPrivacyFlagsFalse() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val hiddenSpoken = app.getString(R.string.reminder_bill_payment_amount_hidden_cd)
        val expectedMask = maskedVisualPlaceholder(hiddenSpoken)
        val stateFlow = MutableStateFlow(sampleMaskingUiState(isFinanceLocked = false, hideBalances = true))
        val eventsFlow = MutableSharedFlow<RemindersUiEvent>()
        val viewModel =
            mockk<RemindersViewModel>(relaxed = true).apply {
                every { uiState } returns stateFlow
                every { uiEvents } returns eventsFlow
            }

        composeRule.setContent {
            MySmsTheme {
                RemindersRoute(viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("autopay_notice_autopay-1"))
        val maskedAutoPay = composeRule.onNodeWithTag("autopay_notice_autopay-1").assertIsDisplayed().fetchSemanticsNode()
        assertTrue(collectSubtreeContentDescriptions(maskedAutoPay).any { it.contains(hiddenSpoken) && !it.contains(expectedMask) })
        assertTrue(composeRule.onAllNodesWithText("649", substring = true).fetchSemanticsNodes().isEmpty())

        stateFlow.value = sampleMaskingUiState(isFinanceLocked = false, hideBalances = false)
        composeRule.waitForIdle()

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("autopay_notice_autopay-1"))
        composeRule.onNodeWithText("₹649", substring = true).assertIsDisplayed()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("reminder_card_bill-1"))
        composeRule.onNodeWithText("Paid ₹2,000 of ₹5,000").assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun billPaymentLedgerDialog_masksSummaryHistoryAndDeleteConfirmUnderFinanceLockAndShowsLockedLinkCard() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val hiddenSpoken = app.getString(R.string.reminder_bill_payment_amount_hidden_cd)
        val expectedManualDeleteSpoken =
            app.getString(R.string.reminder_bill_payment_delete_manual_confirm_body, hiddenSpoken)
        val expectedAutoDeleteSpoken =
            app.getString(R.string.reminder_bill_payment_delete_auto_confirm_body, hiddenSpoken)

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = sampleLedgerBill(),
                        isFinanceLocked = true,
                        hidePassbookBalances = false,
                        passbookDebitCandidates = listOf(sampleDebitCandidate()),
                        onLogPayment = { _, _ -> },
                        onDeletePayment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        saveAllRootViewsScreenshot(File("/tmp/wave_n1402_ledger_finance_locked.png"))

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_LINK_LOCKED_NOTICE).performScrollTo().assertIsDisplayed()
        listOf("5,000", "3,500", "1,500", "2,000").forEach { plaintext ->
            assertTrue(
                "Expected no plaintext ledger amount '$plaintext' under Finance Lock",
                composeRule.onAllNodesWithText(plaintext, substring = true).fetchSemanticsNodes().isEmpty(),
            )
        }

        val expectedSummarySpoken =
            app.getString(
                R.string.reminder_bill_payment_summary_with_total,
                hiddenSpoken,
                hiddenSpoken,
                hiddenSpoken,
            )
        composeRule.onNode(hasContentDescription(expectedSummarySpoken)).assertIsDisplayed()

        composeRule.onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-manual")).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasContentDescription(expectedManualDeleteSpoken)).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-auto")).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasContentDescription(expectedAutoDeleteSpoken)).assertIsDisplayed()
    }

    @Test
    fun smartAssistShareBill_redactsAmountLineWhenHideAmountIsTrueAndPreservesWhenFalse() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val redactedText =
            SmartAssistActionHelper.formatShareBillText(
                resources = resources,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                dueEpochMillis = 1_765_942_200_000L,
                referenceCode = "CA 123456789",
                hideAmount = true,
            )
        assertTrue(redactedText.contains("Bill Reminder: BESCOM Electricity Bill (BESCOM)"))
        assertTrue(redactedText.contains("Due:"))
        assertTrue(redactedText.contains("Ref: CA 123456789"))
        assertFalse(redactedText.contains("Amount:"))
        assertFalse(redactedText.contains("1,840"))
        assertFalse(redactedText.contains("₹"))

        val visibleText =
            SmartAssistActionHelper.formatShareBillText(
                resources = resources,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                dueEpochMillis = 1_765_942_200_000L,
                referenceCode = "CA 123456789",
                hideAmount = false,
            )
        assertTrue(visibleText.contains("Amount: ₹1,840"))

        val redactedIntent =
            SmartAssistActionHelper.createShareBillIntent(
                resources = resources,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                dueEpochMillis = 1_765_942_200_000L,
                referenceCode = "CA 123456789",
                hideAmount = true,
            )
        assertEquals(redactedText, extractSharedExtraText(redactedIntent))
    }

    @Test
    fun remindersRoute_onShareBillClickRedactsAmountUnderEitherPrivacyFlagAndSharesPlaintextWhenUnlocked() {
        val stateFlow = MutableStateFlow(sampleMaskingUiState(isFinanceLocked = true, hideBalances = false))
        val eventsFlow = MutableSharedFlow<RemindersUiEvent>()
        val viewModel =
            mockk<RemindersViewModel>(relaxed = true).apply {
                every { uiState } returns stateFlow
                every { uiEvents } returns eventsFlow
            }

        composeRule.setContent {
            MySmsTheme {
                RemindersRoute(viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()

        val lockedSharedText = triggerShareBillAndCaptureText()
        assertTrue(lockedSharedText.contains("BESCOM Electricity Bill"))
        assertTrue(lockedSharedText.contains("Ref: CA 123456789"))
        assertFalse(lockedSharedText.contains("Amount:"))
        assertFalse(lockedSharedText.contains("5,000"))

        stateFlow.value = sampleMaskingUiState(isFinanceLocked = false, hideBalances = true)
        composeRule.waitForIdle()
        val hiddenBalancesText = triggerShareBillAndCaptureText()
        assertFalse(hiddenBalancesText.contains("Amount:"))
        assertFalse(hiddenBalancesText.contains("5,000"))

        stateFlow.value = sampleMaskingUiState(isFinanceLocked = false, hideBalances = false)
        composeRule.waitForIdle()
        val plaintextSharedText = triggerShareBillAndCaptureText()
        assertTrue(plaintextSharedText.contains("Amount: ₹5,000"))
        assertTrue(plaintextSharedText.contains("Ref: CA 123456789"))
    }

    private fun triggerShareBillAndCaptureText(): String {
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("reminder_card_bill-1"))
        composeRule.onNodeWithTag("reminder_more_bill-1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminder_share_bill_bill-1").performClick()
        composeRule.waitForIdle()
        val launched = Shadows.shadowOf(composeRule.activity).nextStartedActivity
        assertNotNull("Expected share chooser intent to be started", launched)
        return extractSharedExtraText(launched)
    }
}

private fun extractSharedExtraText(chooserIntent: Intent): String {
    assertEquals(Intent.ACTION_CHOOSER, chooserIntent.action)
    val sendIntent = IntentCompat.getParcelableExtra(chooserIntent, Intent.EXTRA_INTENT, Intent::class.java)
    assertNotNull("Expected ACTION_SEND intent inside chooser", sendIntent)
    assertEquals(Intent.ACTION_SEND, sendIntent?.action)
    return requireNotNull(sendIntent?.getStringExtra(Intent.EXTRA_TEXT))
}

private fun maskedVisualPlaceholder(hiddenSpoken: String): String =
    InrCurrencyFormatter
        .formatMaskedAmountDisplay(
            paise = 500_000L,
            hideBalances = true,
            hiddenAmountLabel = hiddenSpoken,
        ).visualText

private fun collectSubtreeContentDescriptions(node: SemanticsNode): List<String> {
    val own = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    return own + node.children.flatMap { collectSubtreeContentDescriptions(it) }
}

private fun sampleMaskingUiState(
    isFinanceLocked: Boolean,
    hideBalances: Boolean,
): RemindersUiState =
    RemindersUiState(
        isLoading = false,
        isFinanceLocked = isFinanceLocked,
        hidePassbookBalances = hideBalances,
        unpaidBillsTotalPaise = 300_000L,
        unpaidBillsCount = 1,
        overdueBillsCount = 0,
        autoPayNotices = if (isFinanceLocked) emptyList() else listOf(sampleAutoPayNotice()),
        activeReminders = listOf(sampleActiveBillReminder()),
        completedReminders = listOf(sampleCompletedBillReminder()),
    )

private fun sampleAutoPayNotice(): SmartReminderItem =
    SmartReminderItem(
        reminderId = "autopay-1",
        sourceSmsId = "9001",
        linkedTransactionId = "txn-ap-1",
        title = "Netflix AutoPay",
        provider = "HDFC Bank",
        amountPaise = 64_900L,
        dueAtEpochMillis = 1_795_600_000_000L,
        umnOrMandateRef = "UMN98765",
        accountLast4 = "4821",
        state = ReminderLifecycleState.ACTIVE,
    )

private fun sampleActiveBillReminder(): ReminderCardUiModel =
    ReminderCardUiModel(
        reminderId = "bill-1",
        reminderType = ReminderType.BILL,
        title = "BESCOM Electricity Bill",
        subtitle = "BESCOM",
        scheduleSummary = "Tomorrow, 9:00 AM",
        providerName = "BESCOM",
        referenceCode = "CA 123456789",
        amountPaise = 500_000L,
        paidAmountPaise = 200_000L,
        remainingAmountPaise = 300_000L,
        payments =
            listOf(
                ReminderPaymentUiModel(
                    paymentId = "pay-1",
                    amountPaise = 200_000L,
                    paidAtEpochMillis = 1_795_400_000_000L,
                    formattedPaidAt = "Nov 18",
                    note = "UPI part payment",
                    isAutoReconciled = false,
                ),
            ),
        eventEpochMillis = 1_795_500_000_000L,
    )

private fun sampleCompletedBillReminder(): ReminderCardUiModel =
    ReminderCardUiModel(
        reminderId = "completed-bill-1",
        reminderType = ReminderType.BILL,
        title = "HDFC Credit Card Bill",
        subtitle = "HDFC Bank",
        scheduleSummary = "Paid · Nov 15",
        providerName = "HDFC Bank",
        amountPaise = 2_450_000L,
        paidAmountPaise = 2_450_000L,
        remainingAmountPaise = 0L,
        payments =
            listOf(
                ReminderPaymentUiModel(
                    paymentId = "pay-comp-1",
                    amountPaise = 2_450_000L,
                    paidAtEpochMillis = 1_795_300_000_000L,
                    formattedPaidAt = "Nov 15",
                    note = "Full payment",
                    isAutoReconciled = false,
                ),
            ),
        eventEpochMillis = 1_795_300_000_000L,
        isCompleted = true,
    )

private fun sampleLedgerBill(): ReminderCardUiModel =
    ReminderCardUiModel(
        reminderId = "bill-hdfc",
        reminderType = ReminderType.BILL,
        title = "HDFC Credit Card",
        subtitle = "HDFC · Due tomorrow",
        scheduleSummary = "Tomorrow, 9:00 AM",
        providerName = "HDFC",
        amountPaise = 500_000L,
        paidAmountPaise = 350_000L,
        remainingAmountPaise = 150_000L,
        payments =
            listOf(
                ReminderPaymentUiModel(
                    paymentId = "pay-manual",
                    amountPaise = 150_000L,
                    paidAtEpochMillis = 1_766_053_800_000L,
                    formattedPaidAt = "Dec 18, 10:30 AM",
                    isAutoReconciled = false,
                    note = "UPI partial",
                ),
                ReminderPaymentUiModel(
                    paymentId = "pay-auto",
                    amountPaise = 200_000L,
                    paidAtEpochMillis = 1_766_160_900_000L,
                    formattedPaidAt = "Dec 19, 4:15 PM",
                    isAutoReconciled = true,
                ),
            ),
    )

private fun sampleDebitCandidate(): PassbookDebitCandidateUiModel =
    PassbookDebitCandidateUiModel(
        transactionId = "txn-1",
        merchantDisplayName = "HDFC Card Payment",
        amountPaise = 150_000L,
        formattedOccurredAt = "Dec 20, 9:00 AM",
        accountLabel = "HDFC ••1234",
        occurredAtEpochMillis = 1_766_200_000_000L,
    )

private fun saveAllRootViewsScreenshot(outputFile: File) {
    val views = getWindowRootViews()
    assertNotNull("Expected at least one root view to screenshot", views.firstOrNull())
    val baseRoot = views.first()
    val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
    val width = baseView.width.coerceAtLeast(1)
    val height = baseView.height.coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    views.forEach { view -> view.draw(canvas) }
    outputFile.parentFile?.mkdirs()
    FileOutputStream(outputFile).use { stream ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
    }
}

@Suppress("UNCHECKED_CAST")
private fun getWindowRootViews(): List<View> =
    runCatching {
        val wmgClass = Class.forName("android.view.WindowManagerGlobal")
        val instance = wmgClass.getMethod("getInstance").invoke(null)
        val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
        (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
    }.getOrElse { emptyList() }
