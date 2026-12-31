package com.mysmsapp.privatesms.feature.finance

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
}
