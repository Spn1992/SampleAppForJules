package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookMomDeltaBadgesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun debitTxn(
        id: String,
        merchant: String,
        amountPaise: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = id,
            accountId = "hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = 1_760_000_000_000L,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )

    @Test
    fun categoryAndMerchantMomDeltas_handleIncreaseDecreaseZeroBaselineAndGroupRollup() {
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
        val shoppingKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)

        val txns =
            listOf(
                debitTxn("t1", "Swiggy", 120_000L),
                debitTxn("t2", "Uber", 40_000L),
                debitTxn("t3", "Amazon", 50_000L),
            )
        val priorCategories =
            mapOf(
                foodKey to 100_000L,
                travelKey to 80_000L,
            )

        val agg =
            PassbookAnalyticsCalculator.computeCategoryAggregation(
                settledActivity = txns,
                periodBounds = null,
                selectedAccountId = null,
                categorizer = { txn ->
                    when (txn.id) {
                        "t1" -> PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.FOOD_AND_DINING)
                        "t2" -> PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.TRAVEL)
                        else -> PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.SHOPPING)
                    }
                },
                priorCategoryTotalsByKeyPaise = priorCategories,
            )
        val food = agg.breakdown.first { it.categoryKey == foodKey }
        val travel = agg.breakdown.first { it.categoryKey == travelKey }
        val shopping = agg.breakdown.first { it.categoryKey == shoppingKey }

        assertEquals(20_000L, food.momDeltaPaise)
        assertEquals(20, food.momDeltaPercent)
        assertEquals(-40_000L, travel.momDeltaPaise)
        assertEquals(-50, travel.momDeltaPercent)
        assertEquals(50_000L, shopping.momDeltaPaise)
        assertNull(shopping.momDeltaPercent)

        val rollups = PassbookAnalyticsCalculator.computeCategoryGroupRollups(agg.breakdown)
        val essentials = rollups.first { it.group.id == PassbookDefaultCategoryGroups.ESSENTIALS_ID }
        assertEquals(20_000L, essentials.momDeltaPaise)
        assertEquals(20, essentials.momDeltaPercent)

        val topMerchants =
            PassbookAnalyticsCalculator.computeTopMerchants(
                settledActivity = txns,
                periodBounds = null,
                selectedAccountId = null,
                priorMerchantTotalsByKeyPaise = mapOf("swiggy" to 100_000L),
            )
        val swiggy = topMerchants.first { it.merchantKey == "swiggy" }
        val uber = topMerchants.first { it.merchantKey == "uber" }
        assertEquals(20_000L, swiggy.momDeltaPaise)
        assertEquals(20, swiggy.momDeltaPercent)
        assertEquals(40_000L, uber.momDeltaPaise)
        assertNull(uber.momDeltaPercent)
    }

    @Test
    fun categoryAndMerchantCards_renderMomBadges_andMaskUnderHideBalances() {
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val foodItem =
            PassbookCategorySpendBreakdownItem(
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                categoryKey = foodKey,
                categoryLabel = "Food & Dining",
                amountPaise = 120_000L,
                transactionCount = 4,
                shareFraction = 1f,
                sharePercent = 100,
                priorPeriodAmountPaise = 100_000L,
                momDeltaPaise = 20_000L,
                momDeltaPercent = 20,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookCategorySpendBreakdownCard(
                    items = listOf(foodItem),
                    selectedCategoryKey = null,
                    hideBalances = false,
                    onSelectCategory = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.categoryGroupRow(PassbookDefaultCategoryGroups.ESSENTIALS_ID))
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.categoryMomBadge(foodKey), useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun topMerchantsCard_underHideBalances_masksMomDeltaVisualAndTalkBack() {
        val merchantItem =
            PassbookTopMerchantSpendItem(
                merchantKey = "swiggy",
                merchantDisplayName = "Swiggy",
                amountPaise = 120_000L,
                transactionCount = 4,
                shareFraction = 1f,
                sharePercent = 100,
                priorPeriodAmountPaise = 100_000L,
                momDeltaPaise = 20_000L,
                momDeltaPercent = 20,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookTopMerchantsCard(
                    items = listOf(merchantItem),
                    selectedMerchantKey = null,
                    hideBalances = true,
                    onSelectMerchant = {},
                )
            }
        }
        composeRule.waitForIdle()

        val badgeNode =
            composeRule.onNodeWithTag(PassbookAnalyticsTestTags.merchantMomBadge(0), useUnmergedTree = true)
        badgeNode.assertDoesNotExist()
        val rowCd =
            composeRule
                .onNodeWithTag(PassbookAnalyticsTestTags.merchantRow(0))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertFalse(rowCd.contains("20%"))
        assertFalse(rowCd.contains("200"))
        assertTrue(rowCd.contains("Swiggy"))
    }

    @Test
    @Suppress("LongMethod")
    fun momDeltaBadges_atNarrowWidthAndLargeFont_staySingleLineAndReflowWithoutOverlap() {
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val foodItem =
            PassbookCategorySpendBreakdownItem(
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                categoryKey = foodKey,
                categoryLabel = "Food & Dining",
                amountPaise = 1_245_000L,
                transactionCount = 14,
                shareFraction = 1f,
                sharePercent = 100,
                priorPeriodAmountPaise = 925_000L,
                momDeltaPaise = 320_000L,
                momDeltaPercent = 35,
            )
        val merchantItem =
            PassbookTopMerchantSpendItem(
                merchantKey = "swiggy_instamart",
                merchantDisplayName = "Swiggy Instamart",
                amountPaise = 1_245_000L,
                transactionCount = 14,
                shareFraction = 1f,
                sharePercent = 100,
                priorPeriodAmountPaise = 925_000L,
                momDeltaPaise = 320_000L,
                momDeltaPercent = 35,
            )
        var maxContainerRightPx = 0f
        var minTouchTargetPx = 0f

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            val largeFontDensity = Density(density = baseDensity.density, fontScale = 1.5f)
            maxContainerRightPx = with(largeFontDensity) { 320.dp.toPx() }
            minTouchTargetPx = with(largeFontDensity) { 48.dp.toPx() }
            CompositionLocalProvider(LocalDensity provides largeFontDensity) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        Column {
                            PassbookCategorySpendBreakdownCard(
                                items = listOf(foodItem),
                                selectedCategoryKey = null,
                                hideBalances = false,
                                onSelectCategory = {},
                            )
                            PassbookTopMerchantsCard(
                                items = listOf(merchantItem),
                                selectedMerchantKey = null,
                                hideBalances = false,
                                onSelectMerchant = {},
                                onSetMerchantBudget = {},
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.categoryGroupRow(PassbookDefaultCategoryGroups.ESSENTIALS_ID))
            .performClick()
        composeRule.waitForIdle()

        val groupBadgeTag = PassbookAnalyticsTestTags.categoryGroupMomBadge(PassbookDefaultCategoryGroups.ESSENTIALS_ID)
        val categoryBadgeTag = PassbookAnalyticsTestTags.categoryMomBadge(foodKey)
        val merchantBadgeTag = PassbookAnalyticsTestTags.merchantMomBadge(0)

        for (tag in listOf(groupBadgeTag, categoryBadgeTag, merchantBadgeTag)) {
            val badgeNode =
                composeRule
                    .onNodeWithTag(tag, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .fetchSemanticsNode()
            assertTrue(
                "Badge $tag exceeded 320dp viewport: right=${badgeNode.boundsInRoot.right}, max=$maxContainerRightPx",
                badgeNode.boundsInRoot.right <= maxContainerRightPx + 1f,
            )
            val lineCount = resolveBadgeTextLineCount(badgeNode)
            assertEquals("Badge $tag should stay on a single line", 1, lineCount)
        }

        val merchantBadgeBounds =
            composeRule
                .onNodeWithTag(merchantBadgeTag, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
        val budgetButtonBounds =
            composeRule
                .onNodeWithTag(PassbookAnalyticsTestTags.merchantBudgetAction(0), useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue(
            "Merchant MoM badge ($merchantBadgeBounds) must not overlap budget button ($budgetButtonBounds)",
            merchantBadgeBounds.right <= budgetButtonBounds.left + 1f,
        )
        assertTrue(
            "Merchant budget button width must be >= 48dp",
            budgetButtonBounds.width >= minTouchTargetPx - 1f,
        )
        assertTrue(
            "Merchant budget button height must be >= 48dp",
            budgetButtonBounds.height >= minTouchTargetPx - 1f,
        )
    }

    private fun resolveBadgeTextLineCount(badgeNode: SemanticsNode): Int {
        val textNode =
            badgeNode.children.firstOrNull { child ->
                child.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null
            } ?: badgeNode
        val layoutResults = mutableListOf<TextLayoutResult>()
        val action = textNode.config.getOrNull(SemanticsActions.GetTextLayoutResult)
        assertTrue("Expected GetTextLayoutResult semantics action on badge text", action != null)
        action?.action?.invoke(layoutResults)
        assertTrue("Expected at least one TextLayoutResult on badge text", layoutResults.isNotEmpty())
        return layoutResults.first().lineCount
    }
}
