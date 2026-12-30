package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN750PassbookAdaptiveReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun passbookIouLedgerCard_reflowsHeaderAndWrapsLongCounterpartyNameWithoutEllipsis() {
        val longCounterparty = "Dr. Venkatasubramanian Krishnamurthy Regional Office"
        val entry =
            PassbookIouEntry(
                iouId = "iou-n750-1",
                counterpartyName = longCounterparty,
                normalizedCounterpartyKey = PassbookIouCalculator.normalizeCounterpartyKey(longCounterparty),
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 250_000L,
                updatedAtEpochMillis = 1_770_000_000_000L,
            )
        val summary = PassbookIouCalculator.evaluateLedger(listOf(entry), emptyList())

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookIouLedgerCard(
                        summary = summary,
                        hideBalances = false,
                        onAddIouClick = {},
                        onOpenCounterparty = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val headingBounds =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.SECTION_HEADING)
                .performScrollTo()
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val addButtonBounds =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.ADD_IOU_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val rowBounds =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.counterpartyRow(entry.normalizedCounterpartyKey))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()

        assertTrue("Expected IOU heading within 320dp ($headingBounds)", headingBounds.right <= 321.dp)
        assertTrue("Expected Add IOU button within 320dp ($addButtonBounds)", addButtonBounds.right <= 321.dp)
        assertTrue("Expected counterparty row within 320dp ($rowBounds)", rowBounds.right <= 321.dp)

        assertNoTextOverflow(composeRule.onNodeWithText(longCounterparty, useUnmergedTree = true))
    }

    @Test
    fun passbookIouSettlementSheet_wrapsLongRepaymentMerchantNameWithoutEllipsis() {
        val longMerchant = "Bengaluru Metropolitan Co-operative Housing Society Maintenance"
        val entry =
            PassbookIouEntry(
                iouId = "iou-n750-2",
                counterpartyName = "Aarav Patel",
                normalizedCounterpartyKey = "aarav patel",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 180_000L,
                updatedAtEpochMillis = 1_770_000_000_000L,
            )
        val summary = PassbookIouCalculator.evaluateLedger(listOf(entry), emptyList())
        val entrySummary =
            summary.counterparties
                .first()
                .entries
                .first()
        val candidateTx = sampleCreditTransaction(id = "tx-n750-1", merchant = longMerchant)

        composeRule.setContent {
            MySmsTheme {
                PassbookIouSettlementSheet(
                    entrySummary = entrySummary,
                    candidateTransactions = listOf(candidateTx),
                    hideBalances = false,
                    onDismiss = {},
                    onRecordSettlement = { _, _, _, _ -> },
                    onDeleteSettlement = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_MODE_TX)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        val candidateBounds =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.repaymentCandidateRow(candidateTx.id))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected repayment candidate row within 320dp ($candidateBounds)", candidateBounds.right <= 321.dp)

        assertNoTextOverflow(composeRule.onNodeWithText(longMerchant, useUnmergedTree = true))
    }

    @Test
    fun passbookSavingsGoalsCard_wrapsLongGoalNameBesideStatusBadgeWithoutEllipsis() {
        val now = 1_770_000_000_000L
        val longGoalName = "Family Medical Emergency And Annual Insurance Reserve Fund 2026"
        val goal =
            PassbookSavingsGoal(
                goalId = "goal-n750",
                name = longGoalName,
                targetAmountPaise = 50_000_000L,
                targetDateEpochMillis = now + 90L * 86_400_000L,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val contribution =
            PassbookSavingsGoalContribution(
                contributionId = "contrib-n750",
                goalId = "goal-n750",
                amountPaise = 12_500_000L,
                occurredAtEpochMillis = now,
            )
        val progress = PassbookSavingsGoalCalculator.evaluateAll(listOf(goal), listOf(contribution), now, ZoneOffset.UTC).single()

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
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
        }
        composeRule.waitForIdle()

        val goalNameNode =
            composeRule
                .onNodeWithText(longGoalName)
                .performScrollTo()
                .assertIsDisplayed()
        val goalNameBounds = goalNameNode.getUnclippedBoundsInRoot()
        assertTrue("Expected goal name within 320dp ($goalNameBounds)", goalNameBounds.right <= 321.dp)
        assertNoTextOverflow(goalNameNode)
    }

    @Test
    fun passbookSavingsGoalContributionSheet_wrapsLongContributionNoteBesideDeleteButton() {
        val now = 1_770_000_000_000L
        val longNote = "Monthly automated transfer from primary salary account after quarterly bonus"
        val goal =
            PassbookSavingsGoal(
                goalId = "goal-n750-contrib",
                name = "Home Down Payment",
                targetAmountPaise = 50_000_000L,
                targetDateEpochMillis = now + 180L * 86_400_000L,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val contribution =
            PassbookSavingsGoalContribution(
                contributionId = "contrib-n750-1",
                goalId = "goal-n750-contrib",
                amountPaise = 5_000_000L,
                note = longNote,
                occurredAtEpochMillis = now,
            )
        val progress = PassbookSavingsGoalCalculator.evaluateAll(listOf(goal), listOf(contribution), now, ZoneOffset.UTC).single()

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

        val deleteBounds =
            composeRule
                .onNodeWithTag(PassbookSavingsGoalsTestTags.deleteContributionButton(contribution.contributionId))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected delete button within 320dp ($deleteBounds)", deleteBounds.right <= 321.dp)

        val noteNode =
            composeRule
                .onNodeWithText(longNote, substring = true)
                .performScrollTo()
                .assertIsDisplayed()
        assertNoTextOverflow(noteNode)
    }

    private fun sampleCreditTransaction(
        id: String,
        merchant: String,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-n750-1",
            accountId = "acct-n750",
            institution = "HDFC",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4321",
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.CREDIT,
            state = FinancialTransactionState.POSTED_EXPENSE,
            amountPaise = 180_000L,
            currencyCode = "INR",
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            occurredAtEpochMillis = 1_770_000_050_000L,
        )

    private fun assertNoTextOverflow(node: SemanticsNodeInteraction) {
        val layouts = mutableListOf<TextLayoutResult>()
        node
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for node", layouts.isNotEmpty())
        val layout = layouts.first()
        assertFalse("Expected zero visual overflow, but text overflowed", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected line $line not to be ellipsized", layout.isLineEllipsized(line))
        }
    }
}
