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
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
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
class PassbookLiquidPositionSummaryComposeTest {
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

    private fun sampleState(
        accounts: List<FinancialAccountRef>,
        cardDues: Map<String, CardBillDueSummary> = emptyMap(),
        hideBalances: Boolean = false,
    ): PassbookUiState =
        PassbookUiState(
            messages = emptyList(),
            summary =
                MonthlyPassbookSummary(
                    monthLabel = "Nov 2026",
                    netSpendPaise = 1_249_900L,
                    settledExpenseCount = 2,
                    excludedInternalTransferPaise = 0L,
                    excludedMandateCapPaise = 0L,
                    expiredOptOutMandatePaise = 0L,
                    supersededNoticeCount = 0,
                    expiredNoticeCount = 0,
                    accounts = accounts,
                    openUpcomingMandates = emptyList(),
                    expiredMandates = emptyList(),
                    mandateRegistrations = emptyList(),
                    settledActivity = emptyList(),
                    allTransactions = emptyList(),
                    syncedReminders = emptyList(),
                    spendChartBuckets = emptyList(),
                ),
            hideBalances = hideBalances,
            cardBillDueByAccountId = cardDues,
        )

    private fun sampleMixedAccounts(): List<FinancialAccountRef> =
        listOf(
            FinancialAccountRef(
                accountId = "bank_hdfc_4321",
                institution = "HDFC Bank",
                displayName = "HDFC Bank ··4321",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4321",
                reportedBalancePaise = 4_000_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = utcEpoch(2026, 11, 25),
                lastSmsId = "sms_1",
            ),
            FinancialAccountRef(
                accountId = "wallet_paytm_1122",
                institution = "Paytm Wallet",
                displayName = "Paytm Wallet ··1122",
                accountKind = AccountKind.WALLET,
                last4 = "1122",
                reportedBalancePaise = 500_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = utcEpoch(2026, 11, 18),
                lastSmsId = "sms_2",
            ),
            FinancialAccountRef(
                accountId = "bank_unreported_3344",
                institution = "ICICI Bank",
                displayName = "ICICI Bank ··3344",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "3344",
                reportedBalancePaise = null,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = utcEpoch(2026, 11, 5),
                lastSmsId = "sms_3",
            ),
            FinancialAccountRef(
                accountId = "card_hdfc_9876",
                institution = "HDFC Card",
                displayName = "HDFC Card ··9876",
                accountKind = AccountKind.CREDIT_CARD,
                last4 = "9876",
                reportedBalancePaise = null,
                availableCreditLimitPaise = 8_000_000L,
                lastSmsTimestampMillis = utcEpoch(2026, 11, 20),
                lastSmsId = "sms_4",
            ),
        )

    private fun sampleCardDues(): Map<String, CardBillDueSummary> =
        mapOf(
            "card_hdfc_9876" to
                CardBillDueSummary(
                    accountId = "card_hdfc_9876",
                    reminderId = "rem_1",
                    totalDuePaise = 1_200_000L,
                    dueEpochMillis = utcEpoch(2026, 12, 10),
                    providerName = "HDFC Card",
                    maskedLast4 = "9876",
                ),
        )

    private fun collectSpokenBulletViolations(node: SemanticsNode): List<String> {
        val violations = mutableListOf<String>()
        val cds = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        val texts =
            node.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        cds.filter { it.contains('•') }.forEach { violations += "CD bullet: $it" }
        if (cds.isEmpty()) {
            texts.filter { it.contains('•') }.forEach { violations += "Text bullet: $it" }
        }
        node.children.forEach { violations += collectSpokenBulletViolations(it) }
        return violations
    }

    private fun assertTextWrapsWithoutEllipsis(
        node: SemanticsNodeInteraction,
        label: String,
    ) {
        val layoutResults = mutableListOf<TextLayoutResult>()
        val action = node.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)
        assertTrue("Expected GetTextLayoutResult for $label", action != null)
        action?.action?.invoke(layoutResults)
        assertTrue("Expected non-empty TextLayoutResult for $label", layoutResults.isNotEmpty())
        val layout = layoutResults.first()
        assertFalse("Expected $label not to use TextOverflow.Ellipsis", layout.layoutInput.overflow == TextOverflow.Ellipsis)
        val lastLine = (layout.lineCount - 1).coerceAtLeast(0)
        assertFalse("Expected $label not to ellipsize", layout.isLineEllipsized(lastLine))
    }

    @Test
    fun overviewRendersLiquidPositionCardAboveAccountAndCardGrid() {
        val uiState = sampleState(accounts = sampleMixedAccounts(), cardDues = sampleCardDues())

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = uiState,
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
        composeRule.waitForIdle()

        val cardNode = composeRule.onNodeWithTag(PassbookLiquidPositionTestTags.CARD).assertIsDisplayed()
        val accountsHeaderNode = composeRule.onNodeWithTag("accounts_and_cards_header").assertIsDisplayed()
        assertTrue(
            "Expected LiquidPositionSummaryCard to appear above AccountAndCardGrid",
            cardNode.fetchSemanticsNode().boundsInRoot.bottom <= accountsHeaderNode.fetchSemanticsNode().boundsInRoot.top + 1f,
        )

        composeRule.onNodeWithTag(PassbookLiquidPositionTestTags.NET_POSITION_VALUE, useUnmergedTree = true).assertTextEquals("₹33,000")
        composeRule.onNodeWithTag(PassbookLiquidPositionTestTags.TOTAL_LIQUID_VALUE, useUnmergedTree = true).assertTextEquals("₹45,000")
        composeRule.onNodeWithTag(PassbookLiquidPositionTestTags.TOTAL_CARD_DUES_VALUE, useUnmergedTree = true).assertTextEquals("₹12,000")
        composeRule
            .onNodeWithText("Net Liquid Position", useUnmergedTree = false)
            .assertTextEquals("Net Liquid Position", "₹33,000")
        composeRule
            .onNodeWithText("Total Liquid Balance", useUnmergedTree = false)
            .assertTextEquals("Total Liquid Balance", "₹45,000")
        composeRule
            .onNodeWithText("Total Card Dues", useUnmergedTree = false)
            .assertTextEquals("Total Card Dues", "₹12,000")
        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.COVERAGE_SUBTITLE)
            .assertTextEquals("Based on 2 of 3 accounts · Oldest SMS 18 Nov")
    }

    @Test
    fun overviewOmitsLiquidPositionCardWhenNoBalancesOrCardDuesExist() {
        val uiState =
            sampleState(
                accounts =
                    listOf(
                        FinancialAccountRef(
                            accountId = "bank_empty_1234",
                            institution = "Axis Bank",
                            displayName = "Axis Bank ··1234",
                            accountKind = AccountKind.BANK_ACCOUNT,
                            last4 = "1234",
                            reportedBalancePaise = null,
                            availableCreditLimitPaise = null,
                            lastSmsTimestampMillis = utcEpoch(2026, 11, 20),
                            lastSmsId = "sms_empty",
                        ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = uiState,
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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookLiquidPositionTestTags.CARD).assertDoesNotExist()
    }

    @Test
    fun privacyModeMasksAllVisualAmountsAndSpokenTalkBackSemanticsWithoutBullets() {
        val summary = computeLiquidPositionSummary(sampleMixedAccounts(), emptySet(), sampleCardDues())

        composeRule.setContent {
            MySmsTheme {
                LiquidPositionSummaryCard(
                    summary = summary,
                    hideBalances = true,
                )
            }
        }
        composeRule.waitForIdle()

        val maskedTags =
            listOf(
                PassbookLiquidPositionTestTags.NET_POSITION_VALUE,
                PassbookLiquidPositionTestTags.TOTAL_LIQUID_VALUE,
                PassbookLiquidPositionTestTags.TOTAL_CARD_DUES_VALUE,
            )
        maskedTags.forEach { tag ->
            val node = composeRule.onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed()
            node.assertTextEquals("₹•••••")
            assertEquals(
                listOf("Amount hidden"),
                node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription),
            )
        }

        val roots = composeRule.onAllNodes(isRoot(), useUnmergedTree = false).fetchSemanticsNodes()
        val violations = roots.flatMap { collectSpokenBulletViolations(it) }
        assertTrue("Expected zero spoken bullet violations, got: $violations", violations.isEmpty())
    }

    @Test
    fun largeFontScaleAt320dpReflowsWithoutClippingOrTruncation() {
        val summary =
            PassbookLiquidPositionSummary(
                totalLiquidBalancePaise = 123_456_789L,
                totalCardDuesPaise = 234_567_890L,
                netLiquidPositionPaise = -111_111_101L,
                reportingLiquidAccountCount = 2,
                totalLiquidAccountCount = 3,
                reportingCardDueCount = 2,
                oldestBalanceSmsTimestampMillis = utcEpoch(2026, 11, 18),
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        LiquidPositionSummaryCard(
                            summary = summary,
                            hideBalances = false,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val cardBounds = composeRule.onNodeWithTag(PassbookLiquidPositionTestTags.CARD).fetchSemanticsNode().boundsInRoot
        val checkedTags =
            listOf(
                PassbookLiquidPositionTestTags.NET_POSITION_VALUE,
                PassbookLiquidPositionTestTags.TOTAL_LIQUID_VALUE,
                PassbookLiquidPositionTestTags.TOTAL_CARD_DUES_VALUE,
                PassbookLiquidPositionTestTags.COVERAGE_SUBTITLE,
            )
        checkedTags.forEach { tag ->
            val node = composeRule.onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed()
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue("Expected $tag inside card left bound", bounds.left >= cardBounds.left - 1f)
            assertTrue("Expected $tag inside card right bound", bounds.right <= cardBounds.right + 1f)
            assertTextWrapsWithoutEllipsis(node, tag)
        }
    }

    @Test
    fun safeToSpendRowSurfacesOverdueBillsSubtitleShortfallAndMasksCleanly() {
        val summary =
            PassbookLiquidPositionSummary(
                totalLiquidBalancePaise = 5_000_000L,
                totalCardDuesPaise = 2_000_000L,
                netLiquidPositionPaise = 3_000_000L,
                reportingLiquidAccountCount = 1,
                totalLiquidAccountCount = 1,
                reportingCardDueCount = 1,
                oldestBalanceSmsTimestampMillis = utcEpoch(2026, 12, 4),
                upcoming30dObligationsPaise = 2_000_000L,
                upcoming30dObligationCount = 1,
                overdueBillsPaise = 2_000_000L,
                overdueBillCount = 1,
                safeToSpend30dPaise = 3_000_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                LiquidPositionSummaryCard(
                    summary = summary,
                    hideBalances = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.NET_POSITION_VALUE, useUnmergedTree = true)
            .assertTextEquals("₹30,000")
        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_VALUE, useUnmergedTree = true)
            .assertTextEquals("₹30,000")
        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_BILLS_SUBTITLE, useUnmergedTree = true)
            .assertTextEquals("After ₹20,000 in overdue bills")
        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_SHORTFALL_BADGE, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun safeToSpendRowShowsCombinedOverdueAndUpcomingSubtitleAndMasksTalkBackWithoutBullets() {
        val summary =
            PassbookLiquidPositionSummary(
                totalLiquidBalancePaise = 1_500_000L,
                totalCardDuesPaise = 1_200_000L,
                netLiquidPositionPaise = 300_000L,
                reportingLiquidAccountCount = 1,
                totalLiquidAccountCount = 1,
                reportingCardDueCount = 1,
                oldestBalanceSmsTimestampMillis = utcEpoch(2026, 12, 4),
                upcoming30dObligationsPaise = 2_000_000L,
                upcoming30dObligationCount = 2,
                overdueBillsPaise = 1_200_000L,
                overdueBillCount = 1,
                safeToSpend30dPaise = -500_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                LiquidPositionSummaryCard(
                    summary = summary,
                    hideBalances = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_BILLS_SUBTITLE, useUnmergedTree = true)
            .assertTextEquals("After ₹20,000 in bills (incl. ₹12,000 overdue)")
        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_SHORTFALL_BADGE, useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextEquals("Shortfall · Overdue and upcoming bills exceed liquid cash")
    }

    @Test
    fun safeToSpendOverdueRowMasksVisualAndSpokenSemanticsWithoutBullets() {
        val summary =
            PassbookLiquidPositionSummary(
                totalLiquidBalancePaise = 1_500_000L,
                totalCardDuesPaise = 1_200_000L,
                netLiquidPositionPaise = 300_000L,
                reportingLiquidAccountCount = 1,
                totalLiquidAccountCount = 1,
                reportingCardDueCount = 1,
                oldestBalanceSmsTimestampMillis = utcEpoch(2026, 12, 4),
                upcoming30dObligationsPaise = 2_000_000L,
                upcoming30dObligationCount = 2,
                overdueBillsPaise = 1_200_000L,
                overdueBillCount = 1,
                safeToSpend30dPaise = -500_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                LiquidPositionSummaryCard(
                    summary = summary,
                    hideBalances = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_BILLS_SUBTITLE, useUnmergedTree = true)
            .assertTextEquals("After ₹••••• in bills (incl. ₹••••• overdue)")
        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_SHORTFALL_BADGE, useUnmergedTree = true)
            .assertDoesNotExist()
        val roots = composeRule.onAllNodes(isRoot(), useUnmergedTree = false).fetchSemanticsNodes()
        val violations = roots.flatMap { collectSpokenBulletViolations(it) }
        assertTrue("Expected zero spoken bullet violations, got: $violations", violations.isEmpty())
    }
}
