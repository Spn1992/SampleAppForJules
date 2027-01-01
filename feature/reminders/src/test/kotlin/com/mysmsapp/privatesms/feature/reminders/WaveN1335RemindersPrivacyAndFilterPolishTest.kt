package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmartReminderItem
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
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1335RemindersPrivacyAndFilterPolishTest {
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
    val composeRule = createComposeRule()

    @Test
    fun compactReminderFilterCategories_preservesPrimaryAndSwapsInActiveSecondary() {
        assertEquals(
            listOf(ReminderFilterCategory.ALL, ReminderFilterCategory.BILLS, ReminderFilterCategory.DELIVERIES),
            compactReminderFilterCategories(ReminderFilterCategory.ALL),
        )
        assertEquals(
            listOf(ReminderFilterCategory.ALL, ReminderFilterCategory.BILLS, ReminderFilterCategory.DELIVERIES),
            compactReminderFilterCategories(ReminderFilterCategory.BILLS),
        )
        assertEquals(
            listOf(ReminderFilterCategory.ALL, ReminderFilterCategory.BILLS, ReminderFilterCategory.DELIVERIES),
            compactReminderFilterCategories(ReminderFilterCategory.DELIVERIES),
        )
        assertEquals(
            listOf(ReminderFilterCategory.ALL, ReminderFilterCategory.BILLS, ReminderFilterCategory.TRAVEL),
            compactReminderFilterCategories(ReminderFilterCategory.TRAVEL),
        )
        assertEquals(
            listOf(ReminderFilterCategory.ALL, ReminderFilterCategory.BILLS, ReminderFilterCategory.COMPLETED),
            compactReminderFilterCategories(ReminderFilterCategory.COMPLETED),
        )
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Suppress("LongMethod")
    fun remindersFeed_masksAllCardAmountsAndExposesSpokenHiddenLabelsWhenPrivacyEnabled() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val hiddenSpoken = app.getString(R.string.reminder_bill_payment_amount_hidden_cd)
        val expectedMask =
            InrCurrencyFormatter
                .formatMaskedAmountDisplay(
                    paise = 500_000L,
                    hideBalances = true,
                    hiddenAmountLabel = hiddenSpoken,
                ).visualText
        val expectedMaskedProgressVisual =
            app.getString(R.string.reminder_bill_payment_progress_with_total, expectedMask, expectedMask)
        val expectedMaskedProgressSpoken =
            app.getString(R.string.reminder_bill_payment_progress_with_total, hiddenSpoken, hiddenSpoken)

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(state = samplePrivacyUiState(hideBalances = true))
            }
        }
        composeRule.waitForIdle()

        saveAllRootViewsScreenshot(File("/tmp/wave_n1335_reminders_masked.png"))

        // Zero plaintext rupee figures anywhere on the feed
        listOf("5,000", "3,000", "2,000", "649", "24,500").forEach { plaintext ->
            assertTrue(
                "Expected no plaintext amount '$plaintext' when hidePassbookBalances is true",
                composeRule.onAllNodesWithText(plaintext, substring = true).fetchSemanticsNodes().isEmpty(),
            )
        }

        // UnpaidBillsSummaryCard is shown on the Bills filter
        composeRule.selectReminderFilter(ReminderFilterCategory.BILLS)
        val summaryCard = composeRule.onNodeWithTag(RemindersTestTags.UNPAID_BILLS_SUMMARY_CARD).assertIsDisplayed()
        assertTrue(
            "Expected masked total in UnpaidBillsSummaryCard",
            composeRule
                .onAllNodesWithText(expectedMask, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
        assertHasHiddenAmountSpokenNode(summaryCard.fetchSemanticsNode().id, expectedMask, hiddenSpoken)

        // Switch back to All for AutoPayNoticeCard and active ReminderDetailCard
        composeRule.selectReminderFilter(ReminderFilterCategory.ALL)

        // AutoPayNoticeCard masked visual + spoken contentDescription
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("autopay_notice_autopay-1"))
        val autoPayNode = composeRule.onNodeWithTag("autopay_notice_autopay-1").assertIsDisplayed().fetchSemanticsNode()
        val autoPayCds = collectSubtreeContentDescriptions(autoPayNode)
        assertTrue(
            "Expected AutoPayNoticeCard to expose spoken '$hiddenSpoken' (found $autoPayCds)",
            autoPayCds.any { it.contains(hiddenSpoken) && !it.contains(expectedMask) },
        )

        // Active ReminderDetailCard masked remaining amount + masked localized progress text
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("reminder_card_bill-1"))
        composeRule.onNodeWithTag("reminder_card_bill-1").assertIsDisplayed()
        val progressNode =
            composeRule
                .onNodeWithText(expectedMaskedProgressVisual, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val progressCd = progressNode.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()
        assertEquals(expectedMaskedProgressSpoken, progressCd)
        assertFalse(
            "Expected spoken progress not to contain raw bullets",
            progressCd.orEmpty().contains(expectedMask),
        )

        // CompletedReminderCard masked amount + localized Payment history menu item
        composeRule.selectReminderFilter(ReminderFilterCategory.COMPLETED)
        val completedNode =
            composeRule
                .onNodeWithTag("completed_reminder_card_completed-bill-1")
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val completedCds = collectSubtreeContentDescriptions(completedNode)
        assertTrue(
            "Expected CompletedReminderCard to expose spoken '$hiddenSpoken' (found $completedCds)",
            completedCds.any { it.contains(hiddenSpoken) && !it.contains(expectedMask) },
        )
        assertTrue(
            "Expected no plaintext completed bill amount '24,500'",
            composeRule.onAllNodesWithText("24,500", substring = true).fetchSemanticsNodes().isEmpty(),
        )

        composeRule.onNodeWithTag("completed_more_completed-bill-1").performClick()
        composeRule.waitForIdle()
        val expectedHistoryLabel = app.getString(R.string.reminder_bill_payment_history_count_action, 1)
        composeRule.onNodeWithText(expectedHistoryLabel).assertIsDisplayed()
    }

    @Test
    fun remindersFeed_rendersPlaintextAmountsWhenPrivacyDisabled() {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(state = samplePrivacyUiState(hideBalances = false))
            }
        }
        composeRule.waitForIdle()

        composeRule.selectReminderFilter(ReminderFilterCategory.BILLS)
        composeRule.onNodeWithTag(RemindersTestTags.UNPAID_BILLS_SUMMARY_CARD).assertIsDisplayed()
        assertTrue(
            "Expected plaintext ₹3,000 in UnpaidBillsSummaryCard and bill card",
            composeRule.onAllNodesWithText("₹3,000", substring = true).fetchSemanticsNodes().size >= 2,
        )

        composeRule.selectReminderFilter(ReminderFilterCategory.ALL)
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("autopay_notice_autopay-1"))
        composeRule.onNodeWithText("₹649", substring = true).assertIsDisplayed()

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("reminder_card_bill-1"))
        composeRule.onNodeWithText("Paid ₹2,000 of ₹5,000").assertIsDisplayed()

        composeRule.selectReminderFilter(ReminderFilterCategory.COMPLETED)
        composeRule.onNodeWithText("₹24,500", substring = true).assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w360dp-h844dp-xxhdpi")
    @Suppress("LongMethod")
    fun compactFilterBar_rendersInSingleRowAt360dpAndSheetSelectsAllEightCategories() {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(state = samplePrivacyUiState(hideBalances = false))
            }
        }
        composeRule.waitForIdle()

        saveAllRootViewsScreenshot(File("/tmp/wave_n1335_reminders_polish.png"))

        // Compact bar renders 4 chips on a single row at 360dp width and 1.0x font scale
        val allBounds =
            composeRule
                .onNodeWithTag(
                    "reminders_filter_ALL",
                ).assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        val billsBounds =
            composeRule
                .onNodeWithTag(
                    "reminders_filter_BILLS",
                ).assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        val deliveriesBounds =
            composeRule
                .onNodeWithTag(
                    "reminders_filter_DELIVERIES",
                ).assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        val moreBounds =
            composeRule
                .onNodeWithTag(
                    RemindersTestTags.FILTER_MORE_BUTTON,
                ).assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue(
            "Expected compact filter bar to fit on one row at 360dp (all=$allBounds, bills=$billsBounds, deliveries=$deliveriesBounds, more=$moreBounds)",
            abs(allBounds.top - billsBounds.top) < 2f &&
                abs(billsBounds.top - deliveriesBounds.top) < 2f &&
                abs(deliveriesBounds.top - moreBounds.top) < 2f,
        )

        // Open More filters bottom sheet and verify all 8 categories are selectable with Role.RadioButton and 48dp height
        composeRule.onNodeWithTag(RemindersTestTags.FILTER_MORE_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.FILTER_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.FILTER_SHEET_CLOSE_BUTTON).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val selectableGroupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        ReminderFilterCategory.entries.forEach { category ->
            composeRule
                .onNode(
                    hasTestTag(RemindersTestTags.filterSheetOption(category)) and
                        hasAnyAncestor(selectableGroupMatcher),
                ).performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }

        // Select secondary category TRAVEL -> sheet closes and TRAVEL appears selected in compact bar
        composeRule.onNodeWithTag(RemindersTestTags.filterSheetOption(ReminderFilterCategory.TRAVEL)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.FILTER_SHEET).assertDoesNotExist()
        composeRule.onNodeWithTag("reminders_filter_TRAVEL").assertIsDisplayed().assertIsSelected()
    }

    @Test
    @Config(qualifiers = "w360dp-h844dp-xxhdpi")
    fun activeBillCard_rendersTwoButtonFooterAndContextualSmartAssistWithInlinePartialPayment() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = samplePrivacyUiState(hideBalances = false).copy(autoPayNotices = emptyList()),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("reminder_card_bill-1"))
        val smartAssistBounds =
            composeRule
                .onNodeWithTag("smart_assist_pay_bill_bill-1")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        val inlinePaymentBounds =
            composeRule
                .onNodeWithTag(RemindersTestTags.inlineLogPaymentAction("bill-1"))
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        val snoozeBounds =
            composeRule
                .onNodeWithTag("reminder_snooze_bill-1")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        val markPaidBounds =
            composeRule
                .onNodeWithTag("reminder_mark_done_bill-1")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot

        // Footer has 2 buttons on the same row
        assertTrue(
            "Expected Snooze and Mark Paid on the same footer row",
            abs(snoozeBounds.top - markPaidBounds.top) < 2f,
        )
        // Contextual actions sit above the footer
        assertTrue(
            "Expected Pay Bill contextual action above footer",
            smartAssistBounds.bottom <= snoozeBounds.top + 1f,
        )
        assertTrue(
            "Expected inline Log payment action above footer",
            inlinePaymentBounds.bottom <= snoozeBounds.top + 1f,
        )

        val expectedInlineLabel = app.getString(R.string.reminder_bill_payment_log_with_count_action, 1)
        composeRule.onNodeWithText(expectedInlineLabel).assertIsDisplayed()
    }

    @Test
    fun activeBillCard_inlinePartialPaymentButtonInvokesManagePaymentsCallback() {
        var managePaymentsClicks = 0
        val bill = samplePrivacyUiState(hideBalances = false).activeReminders.first()
        composeRule.setContent {
            MySmsTheme {
                ReminderDetailCard(
                    item = bill,
                    onMarkDoneClick = {},
                    onSnoozeClick = {},
                    onEditClick = {},
                    onDeleteClick = {},
                    onViewSmsClick = null,
                    onAddToCalendarClick = {},
                    onShareBillClick = {},
                    onManagePaymentsClick = { managePaymentsClicks += 1 },
                    onSmartAssistClick = {},
                    onCopyCodeClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.inlineLogPaymentAction("bill-1")).performClick()
        composeRule.waitForIdle()
        assertEquals(1, managePaymentsClicks)
    }

    private fun assertHasHiddenAmountSpokenNode(
        rootNodeId: Int,
        expectedMask: String,
        hiddenSpoken: String,
    ) {
        val summaryNode = composeRule.onNodeWithTag(RemindersTestTags.UNPAID_BILLS_SUMMARY_CARD).fetchSemanticsNode()
        assertEquals(rootNodeId, summaryNode.id)
        val cds = collectSubtreeContentDescriptions(summaryNode)
        assertTrue(
            "Expected spoken '$hiddenSpoken' in summary card (found $cds)",
            cds.any { it == hiddenSpoken && !it.contains(expectedMask) },
        )
    }

    private fun collectSubtreeContentDescriptions(node: androidx.compose.ui.semantics.SemanticsNode): List<String> {
        val own = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        return own + node.children.flatMap { collectSubtreeContentDescriptions(it) }
    }

    private fun samplePrivacyUiState(hideBalances: Boolean): RemindersUiState =
        RemindersUiState(
            isLoading = false,
            hidePassbookBalances = hideBalances,
            unpaidBillsTotalPaise = 300_000L,
            unpaidBillsCount = 1,
            overdueBillsCount = 0,
            autoPayNotices = listOf(sampleAutoPayNotice()),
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
            smartAssistActions =
                SmartAssistActionHelper.deriveActions(
                    reminderType = ReminderType.BILL,
                    title = "BESCOM Electricity Bill",
                    providerName = "BESCOM",
                    referenceCode = null,
                ),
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
}
