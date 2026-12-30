package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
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
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h1180dp-xxhdpi")
@Suppress("LongMethod")
class WaveN707PassbookControlSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val utc = ZoneOffset.UTC

    private fun epochMillisOf(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atStartOfDay(utc)
            .toInstant()
            .toEpochMilli()

    @Test
    fun iouSettlementSheet_exposesRadioGroupRepaymentRowsHistoryHeadingAndFieldErrors() {
        val openEntry =
            PassbookIouEntry(
                iouId = "iou-n707-1",
                counterpartyName = "Aarav",
                normalizedCounterpartyKey = "aarav",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 100_000L,
            )
        val entrySummary = PassbookIouCalculator.evaluateEntry(openEntry, emptyList())
        val tx1 =
            FinancialTransaction(
                id = "tx-repay-1",
                sourceSmsId = "SMS-1",
                merchantRaw = "Aarav UPI",
                merchantDisplayName = "Aarav UPI",
                merchantNormalized = "aarav upi",
                amountPaise = 50_000L,
                currencyCode = "INR",
                direction = TransactionDirection.CREDIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                accountId = "acct-1",
                accountKind = AccountKind.BANK_ACCOUNT,
                institution = "HDFC Bank",
                last4 = "1234",
                paymentRail = PaymentRail.UPI,
                occurredAtEpochMillis = 1_796_000_000_000L,
            )
        val tx2 = tx1.copy(id = "tx-repay-2", merchantDisplayName = "Aarav IMPS", amountPaise = 30_000L)

        composeRule.setContent {
            MySmsTheme {
                PassbookIouSettlementSheet(
                    entrySummary = entrySummary,
                    candidateTransactions = listOf(tx1, tx2),
                    hideBalances = false,
                    onDismiss = {},
                    onRecordSettlement = { _, _, _, _ -> },
                    onDeleteSettlement = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Recorded settlements heading exposes heading() semantics
        composeRule
            .onNodeWithText("Recorded settlements")
            .performScrollTo()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        // Invalid amount binds SemanticsProperties.Error directly to the amount field
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_SUBMIT_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // Typing clears field error
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT).performTextInput("400")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))

        // Switch to Link transaction mode and verify selectableGroup + Role.RadioButton rows
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_MODE_TX).performScrollTo().performClick()
        composeRule.waitForIdle()

        // Submitting without selecting a transaction emits polite live-region error without marking amount field invalid
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_SUBMIT_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_ERROR)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        val row1 = composeRule.onNodeWithTag(PassbookIouTestTags.repaymentCandidateRow("tx-repay-1"))
        val row2 = composeRule.onNodeWithTag(PassbookIouTestTags.repaymentCandidateRow("tx-repay-2"))

        row1
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
            .assertIsNotSelected()
        row2
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()

        // Verify repayment rows are inside a selectableGroup container
        val selectableGroups =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
                .fetchSemanticsNodes()
        assertTrue("Expected selectableGroup for repayment rows", selectableGroups.size >= 2)

        // Selecting row1 sets Selected = true and clears transaction error
        row1.performScrollTo().performClick()
        composeRule.waitForIdle()
        row1.assertIsSelected()
        row2.assertIsNotSelected()
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_ERROR).assertDoesNotExist()
    }

    @Test
    fun iouEditorDialog_exposesHeadingTitleAndPerFieldErrorsClearedOnInput() {
        composeRule.setContent {
            MySmsTheme {
                PassbookIouEditorDialog(
                    existingEntry = null,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Add IOU")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        // Submit empty -> counterparty field gets Error semantics
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookIouTestTags.EDITOR_COUNTERPARTY_INPUT)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        composeRule
            .onNodeWithTag(PassbookIouTestTags.EDITOR_AMOUNT_INPUT)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))

        // Typing counterparty clears counterparty error
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_COUNTERPARTY_INPUT).performScrollTo().performTextInput("Meera")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookIouTestTags.EDITOR_COUNTERPARTY_INPUT)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))

        // Submit without amount -> amount field gets Error semantics
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookIouTestTags.EDITOR_AMOUNT_INPUT)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))

        // Typing amount clears amount error
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_AMOUNT_INPUT).performScrollTo().performTextInput("500")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookIouTestTags.EDITOR_AMOUNT_INPUT)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
    }

    @Test
    fun savingsGoalsCard_archivedToggleExposesLocalizedDisclosureState() {
        val now = epochMillisOf(2026, 1, 1)
        val archivedGoal =
            PassbookSavingsGoal(
                goalId = "g-arch-n707",
                name = "Old Fund",
                targetAmountPaise = 500_000L,
                isArchived = true,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val progress = PassbookSavingsGoalCalculator.evaluateAll(listOf(archivedGoal), emptyList(), now, utc).single()

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalsCard(
                    goalProgresses = listOf(progress),
                    hideBalances = false,
                    onAddGoalClick = {},
                    onContributeClick = {},
                    onEditGoalClick = {},
                    onToggleArchiveGoal = {},
                )
            }
        }
        composeRule.waitForIdle()

        val toggle = composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.ARCHIVED_TOGGLE)
        toggle
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))

        toggle.performClick()
        composeRule.waitForIdle()

        toggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
    }

    @Test
    fun savingsGoalEditorDialog_usesActionChipsForDatePresetsAndBindsPerFieldErrors() {
        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalEditorDialog(
                    existingGoal = null,
                    hideBalances = false,
                    referenceTimeMillis = epochMillisOf(2026, 3, 15),
                    onDismiss = {},
                    onSave = { _, _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        // Date preset chips are PrivateSmsActionChip (Role.Button, no Selected or ToggleableState)
        listOf(
            PassbookSavingsGoalsTestTags.EDITOR_DATE_PRESET_3M,
            PassbookSavingsGoalsTestTags.EDITOR_DATE_PRESET_6M,
            PassbookSavingsGoalsTestTags.EDITOR_DATE_PRESET_12M,
        ).forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
        }

        // Empty submit binds error to Name field
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_NAME_INPUT)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_TARGET_INPUT)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_NAME_INPUT).performScrollTo().performTextInput("Bike")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_NAME_INPUT)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))

        // Submit without target binds error to Target field
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_TARGET_INPUT)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_TARGET_INPUT).performScrollTo().performTextInput("5000")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_TARGET_INPUT)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
    }

    @Test
    fun savingsGoalContributionSheet_bindsFieldErrorOnInvalidAmountAndClearsOnInput() {
        val now = epochMillisOf(2026, 1, 1)
        val goal = PassbookSavingsGoal(goalId = "g-n707", name = "Trip", targetAmountPaise = 500_000L, createdAtEpochMillis = now)
        val progress = PassbookSavingsGoalCalculator.evaluateAll(listOf(goal), emptyList(), now, utc).single()

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalContributionSheet(
                    progress = progress,
                    hideBalances = false,
                    onDismiss = {},
                    onLogContribution = { _, _, _ -> },
                    onDeleteContribution = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_SUBMIT_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_AMOUNT_INPUT)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_AMOUNT_INPUT).performTextInput("250")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_AMOUNT_INPUT)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
    }

    @Test
    fun budgetRolloverPreview_usesClearAndSetSemanticsWithPoliteLiveRegionWithoutDuplicateText() {
        val existingBudgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                    rolloverStartYearMonth = "2026-02",
                ),
            )
        val historicalSpend =
            mapOf(
                "2026-02" to PassbookMonthlySpendSnapshot(netSpendPaise = 65_000L),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Mar 2026",
                    activeYearMonth = "2026-03",
                    existingBudgets = existingBudgets,
                    hideBalances = true,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                    historicalSpendByYearMonth = historicalSpend,
                )
            }
        }
        composeRule.waitForIdle()

        val previewNode =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.BUDGET_ROLLOVER_PREVIEW)
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()

        // clearAndSetSemantics prevents child visual Text from being merged alongside ContentDescription
        assertNull(
            "Merged preview node must not duplicate visual Text alongside ContentDescription",
            previewNode.config.getOrNull(SemanticsProperties.Text),
        )
        val cd = previewNode.config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue("Spoken summary must include preview title ($cd)", cd.contains("Carryover preview", ignoreCase = true))
        assertTrue("Spoken summary must include masked spoken copy ($cd)", cd.contains("hidden", ignoreCase = true))
        assertTrue("Spoken summary must include start month ($cd)", cd.contains("2026-02"))
        assertFalse("Masked spoken summary must not leak bullet masks ($cd)", cd.contains("•"))
        assertEquals(0, previewNode.children.size)
    }
}
