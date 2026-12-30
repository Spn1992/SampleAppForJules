package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN1219PassbookA11ySemanticsAndReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val referenceTimeMillis = 1_770_000_000_000L

    @Test
    fun categoryPickers_exposeSelectableGroupSemantics() {
        val groups = PassbookDefaultCategoryGroups.ALL
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCustomCategoryCreatorPanel(
                        name = "",
                        onNameChange = {},
                        selectedGroupId = groups.first().id,
                        onSelectGroupId = {},
                        selectedIconKey = DEFAULT_CUSTOM_CATEGORY_ICON_KEY,
                        onSelectIconKey = {},
                        selectedColorToken = "teal",
                        onSelectColorToken = {},
                        availableGroups = groups,
                        error = null,
                        onCreateClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertParentSelectableGroup(
            composeRule.onNodeWithTag(PassbookCategoryVisualTestTags.groupPickerChip(groups.first().id)),
            requireMinWidth48dp = false,
        )
        assertParentSelectableGroup(
            composeRule.onAllNodesWithTag(PassbookCategoryVisualTestTags.colorPickerOption("teal"))[0],
            requireMinWidth48dp = true,
        )
        assertParentSelectableGroup(
            composeRule.onNodeWithTag(PassbookCategoryVisualTestTags.iconPickerOption(DEFAULT_CUSTOM_CATEGORY_ICON_KEY)),
            requireMinWidth48dp = true,
        )
    }

    @Test
    fun categoryGroupManager_emptyNoticeHasPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCategoryGroupManagerSection(
                        customGroups = emptyList(),
                        onAddCategoryGroup = { _, _, _ ->
                            PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.EMPTY)
                        },
                        onRenameCategoryGroup = { _, _, _, _ ->
                            PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.EMPTY)
                        },
                        onDeleteCategoryGroup = { false },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val emptyNoticeNode =
            composeRule
                .onNodeWithText("No custom groups yet", substring = true)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, emptyNoticeNode.config.getOrNull(SemanticsProperties.LiveRegion))
    }

    @Test
    fun accountBalanceHistorySummaryStrip_announcesPolitelyAndRespectsHideBalances() {
        val bankAccount = sampleBankAccount()
        val transactions = sampleBalanceHistoryTransactions(bankAccount.accountId)
        var hideBalances by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountBalanceHistorySheet(
                    account = bankAccount,
                    accountDisplayLabel = "HDFC Savings ··1234",
                    transactions = transactions,
                    hideBalances = hideBalances,
                    referenceTimeMillis = referenceTimeMillis,
                    onSelectTransaction = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val cd30d = assertPoliteSummaryStripAndGetDescription()
        assertTrue("Expected latest balance in 30d summaryCd: $cd30d", cd30d.contains("45,000"))

        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.RANGE_ALL).performClick()
        composeRule.waitForIdle()

        val cdAll = assertPoliteSummaryStripAndGetDescription()
        assertNotEquals("Expected summaryCd to update on range change", cd30d, cdAll)
        assertTrue("Expected older min balance in ALL summaryCd: $cdAll", cdAll.contains("10,000"))

        hideBalances = true
        composeRule.waitForIdle()

        val maskedCd = assertPoliteSummaryStripAndGetDescription()
        assertFalse("Masked summaryCd must not leak 45,000: $maskedCd", maskedCd.contains("45,000"))
        assertFalse("Masked summaryCd must not leak 10,000: $maskedCd", maskedCd.contains("10,000"))
    }

    @Test
    fun categoryCreatorAndLabels_reflowCleanlyAt200PercentAnd320dp() {
        val customGroup = sampleLongCustomGroup()
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCategoryPillBadge(label = customGroup.label, iconKey = "flight", colorToken = "indigo")
                    PassbookCategoryGroupSectionHeader(group = customGroup)
                    PassbookCustomCategoryCreatorPanel(
                        name = "Long Custom Category Name",
                        onNameChange = {},
                        selectedGroupId = customGroup.id,
                        onSelectGroupId = {},
                        selectedIconKey = "flight",
                        onSelectIconKey = {},
                        selectedColorToken = "indigo",
                        onSelectColorToken = {},
                        availableGroups = listOf(customGroup),
                        error = null,
                        onCreateClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertStackedInputAndAction("custom_category_name_input", "custom_category_create_button")
        val headerNode =
            composeRule
                .onNodeWithTag(PassbookCategoryVisualTestTags.groupHeader(customGroup.id))
                .performScrollTo()
                .assertIsDisplayed()
        assertTrue("Expected group header within 320dp", headerNode.getUnclippedBoundsInRoot().right <= 321.dp)
    }

    @Test
    fun categoryGroupManager_addAndRenameRowsStackAt200PercentAnd320dp() {
        val customGroup = sampleLongCustomGroup()
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCategoryGroupManagerSection(
                        customGroups = listOf(customGroup),
                        onAddCategoryGroup = { _, _, _ -> PassbookCategoryGroupSaveResult.Saved(customGroup) },
                        onRenameCategoryGroup = { _, _, _, _ -> PassbookCategoryGroupSaveResult.Saved(customGroup) },
                        onDeleteCategoryGroup = { true },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertStackedInputAndAction(
            PassbookCategoryVisualTestTags.GROUP_NAME_INPUT,
            PassbookCategoryVisualTestTags.GROUP_ADD_BUTTON,
        )

        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameButton(customGroup.id))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertStackedInputAndAction(
            PassbookCategoryVisualTestTags.groupRenameInput(customGroup.id),
            PassbookCategoryVisualTestTags.groupRenameSaveButton(customGroup.id),
        )
    }

    @Test
    fun analyticsRollupAndSavingsGoalNote_reflowWithoutClippingAt200PercentAnd320dp() {
        val customGroup = sampleAnalyticsCustomGroup()
        val breakdownItem = sampleBreakdownItem(customGroup.id)
        val longGoalNote =
            "Dedicated emergency medical and annual insurance reserve fund covering all family hospitalizations and preventive checkups."
        val goalProgress = sampleGoalProgress(longGoalNote)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCategorySpendBreakdownCard(
                        items = listOf(breakdownItem),
                        hideBalances = false,
                        onSelectCategory = {},
                        customCategoryGroups = listOf(customGroup),
                    )
                    PassbookSavingsGoalsCard(
                        goalProgresses = listOf(goalProgress),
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

        val rollupBounds =
            composeRule
                .onNodeWithTag(PassbookAnalyticsTestTags.categoryGroupRow(customGroup.id))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected category group rollup within 320dp ($rollupBounds)", rollupBounds.right <= 321.dp)

        val goalNoteNode =
            composeRule
                .onNodeWithText(longGoalNote)
                .performScrollTo()
                .assertIsDisplayed()
        assertNoTextOverflow(goalNoteNode)
    }

    @Test
    fun iouTotalsAndCounterpartyEntryHeader_reflowWithoutClippingAt200PercentAnd320dp() {
        val iouSummary = sampleMultiCurrencyIouSummary()
        val firstEntrySummary =
            iouSummary.counterparties
                .first()
                .entries
                .first()

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookIouLedgerCard(
                        summary = iouSummary,
                        hideBalances = false,
                        onAddIouClick = {},
                        onOpenCounterparty = {},
                    )
                    PassbookIouCounterpartyEntryCard(
                        entrySummary = firstEntrySummary,
                        hideBalances = false,
                        onEditEntry = {},
                        onOpenSettlement = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val owedBounds =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.OWED_TO_YOU_VALUE)
                .performScrollTo()
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val oweBounds =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.YOU_OWE_VALUE)
                .performScrollTo()
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue("Expected IOU totals cards to stack vertically ($owedBounds vs $oweBounds)", oweBounds.top >= owedBounds.bottom)
        assertTrue("Expected Owed to you card within 320dp ($owedBounds)", owedBounds.right <= 321.dp)
        assertTrue("Expected You owe card within 320dp ($oweBounds)", oweBounds.right <= 321.dp)

        val editButtonBounds =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.editButton(firstEntrySummary.entry.iouId))
                .performScrollTo()
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected IOU entry edit button within 320dp ($editButtonBounds)", editButtonBounds.right <= 321.dp)
    }

    @Test
    fun merchantRulesSheetHeader_reflowsCleanlyAt200PercentAnd320dp() {
        composeRule.setContent {
            MySmsTheme {
                PassbookMerchantRulesSheet(
                    exactRules = mapOf("swiggy" to PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)),
                    patternRules = emptyList(),
                    customCategories = emptyList(),
                    allTransactions = emptyList(),
                    categoryKeyOverrides = emptyMap(),
                    onSaveRule = { _, _, _, _, _ ->
                        PassbookMerchantRuleSaveResult.Invalid(PassbookMerchantRuleValidationError.EMPTY_PATTERN)
                    },
                    onDeleteRule = { _, _ -> true },
                    onApplyRuleRetroactively = { _, _, _ -> 0 },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val addRuleBounds =
            composeRule
                .onNodeWithTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected Add rule button within 320dp ($addRuleBounds)", addRuleBounds.right <= 321.dp)
    }

    private fun assertParentSelectableGroup(
        optionInteraction: SemanticsNodeInteraction,
        requireMinWidth48dp: Boolean,
    ) {
        val displayed = optionInteraction.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        if (requireMinWidth48dp) {
            displayed.assertWidthIsAtLeast(48.dp)
        }
        val optionNode = displayed.fetchSemanticsNode()
        assertNotNull(
            "Expected picker FlowRow to expose SelectableGroup",
            optionNode.parent?.config?.getOrNull(SemanticsProperties.SelectableGroup),
        )
    }

    private fun assertPoliteSummaryStripAndGetDescription(): String {
        val stripNode =
            composeRule
                .onNodeWithTag(PassbookAccountBalanceHistoryTestTags.SUMMARY_STRIP)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, stripNode.config.getOrNull(SemanticsProperties.LiveRegion))
        return stripNode.config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.joinToString(" ")
            .orEmpty()
    }

    private fun assertStackedInputAndAction(
        inputTag: String,
        actionTag: String,
    ) {
        val buttonBounds =
            composeRule
                .onNodeWithTag(actionTag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val inputBounds = composeRule.onNodeWithTag(inputTag).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected $inputTag and $actionTag to stack vertically ($inputBounds vs $buttonBounds)",
            buttonBounds.top >= inputBounds.bottom - 1.dp,
        )
        assertTrue("Expected $actionTag within 320dp ($buttonBounds)", buttonBounds.right <= 321.dp)
    }

    private fun sampleLongCustomGroup(): PassbookCategoryGroup =
        PassbookCategoryGroup(
            id = "custom_group_long",
            label = "International Business Travel And Family Relocation Expenses",
            iconKey = "flight",
            colorToken = "indigo",
            isBuiltIn = false,
        )

    private fun sampleAnalyticsCustomGroup(): PassbookCategoryGroup =
        PassbookCategoryGroup(
            id = "custom_rollup_group",
            label = "Household Utilities Maintenance And Recurring Subscriptions",
            iconKey = "home",
            colorToken = "amber",
            isBuiltIn = false,
        )

    private fun sampleBreakdownItem(groupId: String): PassbookCategorySpendBreakdownItem =
        PassbookCategorySpendBreakdownItem(
            category = PassbookExpenseCategory.BILLS_AND_UTILITIES,
            amountPaise = 4_850_000L,
            shareFraction = 1f,
            sharePercent = 100,
            transactionCount = 12,
            categoryKey = PassbookCategoryKey.custom("custom_bills_n1219"),
            categoryLabel = "Quarterly Society Maintenance",
            groupId = groupId,
            iconKey = "home",
            colorToken = "amber",
        )

    private fun sampleGoalProgress(note: String): PassbookSavingsGoalProgress {
        val goal =
            PassbookSavingsGoal(
                goalId = "goal-n1219",
                name = "Emergency Reserve",
                targetAmountPaise = 50_000_000L,
                note = note,
                createdAtEpochMillis = referenceTimeMillis,
                updatedAtEpochMillis = referenceTimeMillis,
            )
        return PassbookSavingsGoalCalculator
            .evaluateAll(listOf(goal), emptyList(), referenceTimeMillis, ZoneOffset.UTC)
            .single()
    }

    private fun sampleMultiCurrencyIouSummary(): PassbookIouLedgerSummary {
        val iouInr =
            PassbookIouEntry(
                iouId = "iou-inr",
                counterpartyName = "Priya Sharma",
                normalizedCounterpartyKey = "priya sharma",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 1_500_000L,
                currencyCode = "INR",
                updatedAtEpochMillis = referenceTimeMillis,
            )
        val iouUsd =
            PassbookIouEntry(
                iouId = "iou-usd",
                counterpartyName = "Rohan Mehta",
                normalizedCounterpartyKey = "rohan mehta",
                direction = PassbookIouDirection.BORROWED,
                principalAmountPaise = 45_000L,
                currencyCode = "USD",
                updatedAtEpochMillis = referenceTimeMillis,
            )
        return PassbookIouCalculator.evaluateLedger(listOf(iouInr, iouUsd), emptyList())
    }

    private fun sampleBankAccount(): FinancialAccountRef =
        FinancialAccountRef(
            accountId = "hdfc-1234",
            institution = "HDFC Bank",
            displayName = "HDFC Savings ··1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = 4_500_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = referenceTimeMillis,
            lastSmsId = "sms-txn-5d",
        )

    private fun sampleBalanceHistoryTransactions(accountId: String): List<FinancialTransaction> =
        listOf(
            sampleBalanceTransaction(id = "txn-5d", accountId = accountId, daysAgo = 5L, balancePaise = 4_500_000L),
            sampleBalanceTransaction(id = "txn-20d", accountId = accountId, daysAgo = 20L, balancePaise = 4_000_000L),
            sampleBalanceTransaction(id = "txn-60d", accountId = accountId, daysAgo = 60L, balancePaise = 2_500_000L),
            sampleBalanceTransaction(id = "txn-120d", accountId = accountId, daysAgo = 120L, balancePaise = 1_000_000L),
        )

    private fun sampleBalanceTransaction(
        id: String,
        accountId: String,
        daysAgo: Long,
        balancePaise: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            direction = TransactionDirection.DEBIT,
            state = FinancialTransactionState.POSTED_EXPENSE,
            amountPaise = 25_000L,
            merchantRaw = "Merchant $id",
            merchantNormalized = "merchant $id",
            merchantDisplayName = "Merchant $id",
            paymentRail = PaymentRail.UPI,
            occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(daysAgo),
            reportedBalanceAfterPaise = balancePaise,
        )

    private fun assertNoTextOverflow(node: SemanticsNodeInteraction) {
        val layouts = mutableListOf<TextLayoutResult>()
        val action =
            node
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.GetTextLayoutResult)
        assertTrue("Expected GetTextLayoutResult semantics action on text node", action != null)
        action?.action?.invoke(layouts)
        assertTrue("Expected at least one TextLayoutResult", layouts.isNotEmpty())
        assertFalse("Expected text to wrap without visual overflow", layouts.first().hasVisualOverflow)
    }
}
