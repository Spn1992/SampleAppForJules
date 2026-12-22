package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi")
class WaveN204FinanceAdaptiveReflowTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private fun utcEpoch(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDateTime
            .of(year, month, day, 12, 0)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()

    private fun sampleOverriddenEmiItem(): PassbookRecurringBillItem =
        PassbookRecurringBillItem(
            merchantKey = "hdfc-home-loan",
            merchantDisplayName = "HDFC Home Loan",
            amountPaise = 2_450_000L,
            category = PassbookExpenseCategory.EMI_AND_LOANS,
            status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
            dateEpochMillis = utcEpoch(2026, 4, 5),
            accountLast4 = "4321",
            cadence = PassbookRecurringCadence.MONTHLY,
            commitmentKind = PassbookCommitmentKind.EMI,
            lifecycleState = PassbookCommitmentLifecycleState.PAUSED,
            remainingInstallments = 14,
        )

    private fun sampleRuPayCreditCard(): FinancialAccountRef =
        FinancialAccountRef(
            accountId = "rupay_card_hdfc_9876",
            institution = "HDFC Tata Neu Infinity",
            displayName = "HDFC Tata Neu Infinity ··9876",
            accountKind = AccountKind.RUPAY_CREDIT_CARD,
            last4 = "9876",
            reportedBalancePaise = null,
            availableCreditLimitPaise = 10_150_000L,
            totalCreditLimitPaise = 15_000_000L,
            cycleUpiSpendPaise = 1_425_000L,
            cycleTotalSpendPaise = 4_850_000L,
            billingCycleDay = 15,
            lastSmsTimestampMillis = utcEpoch(2026, 4, 5),
            lastSmsId = "sms_rupay_9876",
        )

    private fun assertTextWrapsWithoutEllipsis(
        node: SemanticsNodeInteraction,
        label: String,
    ) {
        val layoutResults = mutableListOf<TextLayoutResult>()
        val action = node.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)
        assertTrue("Expected GetTextLayoutResult semantics action for $label", action != null)
        action?.action?.invoke(layoutResults)
        assertTrue("Expected non-empty TextLayoutResult for $label", layoutResults.isNotEmpty())
        val layout = layoutResults.first()
        assertTrue("Expected $label to allow multi-line wrapping", layout.layoutInput.maxLines > 1)
        assertFalse("Expected $label not to use TextOverflow.Ellipsis", layout.layoutInput.overflow == TextOverflow.Ellipsis)
        val lastLine = (layout.lineCount - 1).coerceAtLeast(0)
        assertFalse("Expected $label not to ellipsize on line $lastLine", layout.isLineEllipsized(lastLine))
    }

    @Test
    fun computeCreditCardCarouselMaxWidth_expandsResponsivelyWithinViewportPaddingOnReflow() {
        assertEquals(260.dp, computeCreditCardCarouselMaxWidth(viewportWidth = 412.dp, fontScale = 1.0f))
        assertEquals(260.dp, computeCreditCardCarouselMaxWidth(viewportWidth = 390.dp, fontScale = 1.0f))
        assertEquals(288.dp, computeCreditCardCarouselMaxWidth(viewportWidth = 320.dp, fontScale = 1.0f))
        assertEquals(288.dp, computeCreditCardCarouselMaxWidth(viewportWidth = 320.dp, fontScale = 2.0f))
        assertEquals(320.dp, computeCreditCardCarouselMaxWidth(viewportWidth = 412.dp, fontScale = 2.0f))
    }

    @Test
    fun recurringCommitmentSheet_reflowsResetCancelSaveAt320dpAnd200PercentWithoutClipping() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    PassbookRecurringCommitmentSheet(
                        item = sampleOverriddenEmiItem(),
                        hideBalances = false,
                        onDismiss = {},
                        onSave = { _, _ -> },
                        onReset = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val sheetBounds = composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.SHEET).fetchSemanticsNode().boundsInRoot
        val actionTags =
            listOf(
                PassbookRecurringSheetTestTags.RESET_BUTTON,
                PassbookRecurringSheetTestTags.CANCEL_BUTTON,
                PassbookRecurringSheetTestTags.SAVE_BUTTON,
            )
        actionTags.forEach { tag ->
            val node = composeRule.onNodeWithTag(tag)
            node.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue("Expected $tag inside sheet left bound", bounds.left >= sheetBounds.left - 1f)
            assertTrue("Expected $tag inside sheet right bound", bounds.right <= sheetBounds.right + 1f)
        }

        listOf("Reset to defaults", "Cancel", "Save").forEach { label ->
            val textNode = composeRule.onNodeWithText(label, useUnmergedTree = true)
            textNode.performScrollTo().assertIsDisplayed()
            assertTextWrapsWithoutEllipsis(textNode, label)
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h1180dp-xxhdpi")
    fun recurringCommitmentSheet_keepsSplitEndAlignedActionsAt412dpAnd100Percent() {
        composeRule.setContent {
            MySmsTheme {
                PassbookRecurringCommitmentSheet(
                    item = sampleOverriddenEmiItem(),
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _ -> },
                    onReset = {},
                )
            }
        }
        composeRule.waitForIdle()

        val resetBounds =
            composeRule
                .onNodeWithTag(PassbookRecurringSheetTestTags.RESET_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        val cancelBounds =
            composeRule
                .onNodeWithTag(PassbookRecurringSheetTestTags.CANCEL_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        val saveBounds =
            composeRule
                .onNodeWithTag(PassbookRecurringSheetTestTags.SAVE_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue("Expected Reset leading before Cancel on 412dp", resetBounds.right <= cancelBounds.left + 1f)
        assertTrue("Expected Save after Cancel on 412dp", saveBounds.left >= cancelBounds.right - 1f)
        assertTrue("Expected Cancel and Save inline on 412dp", cancelBounds.top < saveBounds.bottom && saveBounds.top < cancelBounds.bottom)
    }

    @Test
    fun creditCardCarouselCard_rendersAllSevenFieldsWithoutTruncationAt320dpAnd200Percent() {
        val card = sampleRuPayCreditCard()
        val refTime = utcEpoch(2026, 4, 5)
        val billDue =
            CardBillDueSummary(
                accountId = card.accountId,
                reminderId = "rem_rupay_9876",
                totalDuePaise = 4_850_000L,
                minimumDuePaise = 242_500L,
                dueEpochMillis = utcEpoch(2026, 4, 10),
                providerName = "HDFC Tata Neu Infinity",
                maskedLast4 = "9876",
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        AccountAndCardGrid(
                            accounts = listOf(card),
                            selectedAccountId = null,
                            hideBalances = false,
                            onToggleAccountFilter = {},
                            cardBillDueByAccountId = mapOf(card.accountId to billDue),
                            referenceTimeMillis = refTime,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val carouselBounds = composeRule.onNodeWithTag("accounts_carousel").fetchSemanticsNode().boundsInRoot
        val cardBounds = composeRule.onNodeWithTag("account_card_${card.accountId}").fetchSemanticsNode().boundsInRoot
        assertTrue("Expected credit card within 320dp viewport", cardBounds.right <= carouselBounds.right + 1f)

        val fieldMatchers =
            listOf(
                "UPI spend" to composeRule.onNodeWithText("UPI Spend", substring = true, useUnmergedTree = true),
                "Total limit" to
                    composeRule.onNodeWithTag(PassbookAccountCardsTestTags.cardTotalLimit(card.accountId), useUnmergedTree = true),
                "Utilization" to composeRule.onNodeWithText("% used", substring = true, useUnmergedTree = true),
                "Billing cycle" to
                    composeRule.onNodeWithTag(PassbookAccountCardsTestTags.cardBillingCycle(card.accountId), useUnmergedTree = true),
                "Total due" to composeRule.onNodeWithText("Total due:", substring = true, useUnmergedTree = true),
                "Min due" to composeRule.onNodeWithText("Min due:", substring = true, useUnmergedTree = true),
                "Due countdown" to composeRule.onNodeWithText("Due in 5 days", substring = true, useUnmergedTree = true),
            )

        fieldMatchers.forEach { (label, node) ->
            node.assertIsDisplayed()
            assertTextWrapsWithoutEllipsis(node, label)
        }
    }
}
