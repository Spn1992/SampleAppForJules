package com.mysmsapp.privatesms.feature.finance

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN653FinanceBannerLiveRegionSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun nonMonthlyBudgetNotice_scopesLiveRegionToTextAndKeepsSwitchButtonIndependent() {
        var switchClicks = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookMonthlyBudgetSummaryCard(
                    isMonthlyBudgetScope = false,
                    overallProgress = null,
                    hasAnyBudget = true,
                    monthLabel = "Jan 2026",
                    hideBalances = false,
                    onOpenBudgetEditor = {},
                    onSwitchToMonth = { switchClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.NON_MONTHLY_BUDGET_SCOPE_NOTICE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("Monthly budgets track limits per month.", substring = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.SWITCH_TO_MONTH_BUTTON)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, switchClicks)
    }

    @Test
    fun budgetAlertBanner_scopesLiveRegionAndCdToStatusColumnAndKeepsDismissIndependent() {
        var dismissClicks = 0
        val alert =
            PassbookBudgetAlertBanner(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = "2026-01",
                category = null,
                limitPaise = 200_000L,
                spentPaise = 180_000L,
                overspentPaise = 0L,
                utilizationPercent = 90,
                alertLevel = BudgetAlertLevel.WARNING_80,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetAlertBannerItem(
                    alert = alert,
                    hideBalances = false,
                    onDismiss = { dismissClicks += 1 },
                    selectedAccountDisplayName = "HDFC ··1234",
                )
            }
        }
        composeRule.waitForIdle()

        val outerNode =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.alertBanner(alert.scopeKey))
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertNull(outerNode.config.getOrNull(SemanticsProperties.LiveRegion))
        assertNull(outerNode.config.getOrNull(SemanticsProperties.ContentDescription))

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.alertStatus(alert.scopeKey))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.alertDismiss(alert.scopeKey))
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, dismissClicks)
    }

    @Test
    fun csvExportFeedbackBanner_scopesLiveRegionToTextAndKeepsDismissButtonIndependent() {
        var dismissClicks = 0
        val state =
            PassbookUiState.empty().copy(
                csvExportFeedback = PassbookCsvExportFeedback.PdfFailed,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onDismissCsvExportFeedback = { dismissClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("passbook_csv_export_feedback")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("PDF statement export failed")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule
            .onNodeWithTag("passbook_csv_export_feedback_dismiss")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, dismissClicks)
    }

    @Test
    fun financeLockActiveBanner_isolatesLogTriggerWhenPresentAndKeepsPoliteLiveRegion() {
        var openLogClicks = 0

        composeRule.setContent {
            MySmsTheme {
                FinanceLockActiveBanner(
                    intrusionAuditCount = 2,
                    onOpenIntrusionLog = { openLogClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("finance_lock_active_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag("finance_lock_active_status")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, openLogClicks)
    }

    @Test
    fun upcomingAutopayBanner_scopesLiveRegionToHeaderAndKeepsMandateRowsIndependent() {
        var clickedMandateId: String? = null
        val mandate =
            FinancialTransaction(
                id = "mandate-n653",
                sourceSmsId = "SMS-N653",
                accountId = "acct-hdfc-1234",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.UPCOMING_MANDATE,
                mandateStatus = MandateLifecycleStatus.OPEN,
                umnOrMandateRef = "netflix@hdfcbank",
                merchantRaw = "NETFLIX",
                merchantNormalized = "netflix",
                merchantDisplayName = "Netflix",
                amountPaise = 64_900L,
                currencyCode = "INR",
                occurredAtEpochMillis = 1_760_000_000_000L,
                scheduledDebitEpochMillis = 1_760_086_400_000L,
                paymentRail = PaymentRail.UPI_AUTOPAY,
                direction = TransactionDirection.NOTICE,
            )

        composeRule.setContent {
            MySmsTheme {
                UpcomingAutoPayBanner(
                    openMandates = listOf(mandate),
                    hideBalances = false,
                    onRowClick = { clickedMandateId = it.id },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("upcoming_autopay_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag("upcoming_autopay_header")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag("mandate_row_SMS-N653")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals("mandate-n653", clickedMandateId)
    }
}
