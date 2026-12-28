package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookRecurringFilterAndSheetGuardrailsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun epochOf(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()

    @Suppress("LongParameterList")
    private fun sampleCommitmentItem(
        merchantKey: String,
        merchantName: String,
        kind: PassbookCommitmentKind,
        category: PassbookExpenseCategory,
        lifecycleState: PassbookCommitmentLifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
        remainingInstallments: Int? = null,
    ): PassbookRecurringBillItem =
        PassbookRecurringBillItem(
            merchantKey = merchantKey,
            merchantDisplayName = merchantName,
            amountPaise = 1_250_000L,
            category = category,
            status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
            dateEpochMillis = epochOf(2026, 12, 5),
            accountLast4 = "4321",
            cadence = PassbookRecurringCadence.MONTHLY,
            commitmentKind = kind,
            lifecycleState = lifecycleState,
            remainingInstallments = remainingInstallments,
        )

    private fun buildGroup(
        kind: PassbookCommitmentKind,
        item: PassbookRecurringBillItem,
    ): PassbookRecurringCommitmentGroup =
        PassbookRecurringCommitmentGroup(
            kind = kind,
            items = listOf(item),
            activeMonthlyPaise = item.monthlyEquivalentPaise,
            activeAnnualizedPaise = item.annualizedPaise,
        )

    @Test
    fun recurringBillsCard_autoResetsStaleKindFilterWhenSwitchingToSingleGroupPeriod() {
        val emiItem =
            sampleCommitmentItem(
                merchantKey = "hdfc-emi",
                merchantName = "HDFC Home Loan",
                kind = PassbookCommitmentKind.EMI,
                category = PassbookExpenseCategory.EMI_AND_LOANS,
                remainingInstallments = 14,
            )
        val subscriptionItem =
            sampleCommitmentItem(
                merchantKey = "netflix",
                merchantName = "Netflix",
                kind = PassbookCommitmentKind.SUBSCRIPTION,
                category = PassbookExpenseCategory.SUBSCRIPTIONS,
            )
        val multiGroupSummary =
            PassbookRecurringBillsSummary(
                items = listOf(emiItem, subscriptionItem),
                totalMonthlyPaise = emiItem.monthlyEquivalentPaise + subscriptionItem.monthlyEquivalentPaise,
                paidCount = 2,
                activeCount = 2,
            )
        val singleGroupSummary =
            PassbookRecurringBillsSummary(
                items = listOf(subscriptionItem),
                totalMonthlyPaise = subscriptionItem.monthlyEquivalentPaise,
                paidCount = 1,
                activeCount = 1,
            )
        var currentSummary by mutableStateOf(multiGroupSummary)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookRecurringBillsCard(summary = currentSummary, hideBalances = false)
                }
            }
        }

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringGroupFilterChip(PassbookCommitmentKind.EMI))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithText("HDFC Home Loan", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Netflix", useUnmergedTree = true).assertDoesNotExist()

        composeRule.runOnIdle { currentSummary = singleGroupSummary }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Netflix", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookRecurringCommitmentsTestTags.FILTER_EMPTY_STATE).assertDoesNotExist()
    }

    @Test
    fun recurringBillsCard_showsEmptyFilterFallbackAndRecoversWithShowAll() {
        val subscriptionItem =
            sampleCommitmentItem(
                merchantKey = "netflix",
                merchantName = "Netflix",
                kind = PassbookCommitmentKind.SUBSCRIPTION,
                category = PassbookExpenseCategory.SUBSCRIPTIONS,
            )
        val phantomEmiItem =
            sampleCommitmentItem(
                merchantKey = "hdfc-emi",
                merchantName = "HDFC Home Loan",
                kind = PassbookCommitmentKind.EMI,
                category = PassbookExpenseCategory.EMI_AND_LOANS,
            )
        val mismatchedSummary =
            PassbookRecurringBillsSummary(
                items = listOf(subscriptionItem),
                totalMonthlyPaise = subscriptionItem.monthlyEquivalentPaise,
                paidCount = 1,
                activeCount = 1,
                groupedSections =
                    listOf(
                        buildGroup(PassbookCommitmentKind.SUBSCRIPTION, subscriptionItem),
                        buildGroup(PassbookCommitmentKind.EMI, phantomEmiItem),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookRecurringBillsCard(summary = mismatchedSummary, hideBalances = false)
                }
            }
        }

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringGroupFilterChip(PassbookCommitmentKind.EMI))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.FILTER_EMPTY_STATE)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.FILTER_SHOW_ALL_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        composeRule.onNodeWithText("Netflix", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookRecurringCommitmentsTestTags.FILTER_EMPTY_STATE).assertDoesNotExist()
    }

    @Test
    fun recurringCommitmentSheet_hidesEmiFieldForNonEmiWithoutExistingInstallments() {
        val subscription =
            sampleCommitmentItem(
                merchantKey = "netflix",
                merchantName = "Netflix",
                kind = PassbookCommitmentKind.SUBSCRIPTION,
                category = PassbookExpenseCategory.SUBSCRIPTIONS,
            )
        val sip =
            sampleCommitmentItem(
                merchantKey = "groww-sip",
                merchantName = "Groww SIP",
                kind = PassbookCommitmentKind.SIP,
                category = PassbookExpenseCategory.SIP_AND_INVESTMENTS,
            )
        val bill =
            sampleCommitmentItem(
                merchantKey = "jio-fiber",
                merchantName = "Jio Fiber",
                kind = PassbookCommitmentKind.BILL,
                category = PassbookExpenseCategory.BILLS_AND_UTILITIES,
            )
        var currentItem by mutableStateOf(subscription)

        composeRule.setContent {
            MySmsTheme {
                PassbookRecurringCommitmentSheet(
                    item = currentItem,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _ -> },
                    onReset = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT).assertDoesNotExist()

        composeRule.runOnIdle { currentItem = sip }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT).assertDoesNotExist()

        composeRule.runOnIdle { currentItem = bill }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT).assertDoesNotExist()

        composeRule.runOnIdle { currentItem = subscription.copy(remainingInstallments = 6) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT).assertIsDisplayed()
    }

    @Test
    fun recurringCommitmentSheet_validatesRemainingInstallmentsWithinZeroToSixHundred() {
        assertNull(parseRemainingInstallments(""))
        assertNull(parseRemainingInstallments("   "))
        assertEquals(0, parseRemainingInstallments("0"))
        assertEquals(600, parseRemainingInstallments("600"))
        assertNull(parseRemainingInstallments("-1"))
        assertNull(parseRemainingInstallments("601"))
        assertNull(parseRemainingInstallments("12.5"))
        assertNull(parseRemainingInstallments("abc"))

        val emiItem =
            sampleCommitmentItem(
                merchantKey = "hdfc-emi",
                merchantName = "HDFC Home Loan",
                kind = PassbookCommitmentKind.EMI,
                category = PassbookExpenseCategory.EMI_AND_LOANS,
                remainingInstallments = 14,
            )
        var saveCount = 0
        var lastSavedRemaining: Int? = -1

        composeRule.setContent {
            MySmsTheme {
                PassbookRecurringCommitmentSheet(
                    item = emiItem,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, remaining ->
                        saveCount++
                        lastSavedRemaining = remaining
                    },
                    onReset = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT).performTextInput("-1")
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.EMI_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
        assertEquals(0, saveCount)

        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT).performTextInput("601")
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.EMI_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
        assertEquals(0, saveCount)

        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT).performTextInput("600")
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.SAVE_BUTTON).performScrollTo().performClick()
        assertEquals(1, saveCount)
        assertEquals(600, lastSavedRemaining)
    }

    @Test
    fun recurringCommitmentSheet_guardsDirtyDismissWithDiscardDialog() {
        val subscription =
            sampleCommitmentItem(
                merchantKey = "netflix",
                merchantName = "Netflix",
                kind = PassbookCommitmentKind.SUBSCRIPTION,
                category = PassbookExpenseCategory.SUBSCRIPTIONS,
            )
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookRecurringCommitmentSheet(
                    item = subscription,
                    hideBalances = false,
                    onDismiss = { dismissCount++ },
                    onSave = { _, _ -> },
                    onReset = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissCount)

        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.lifecycleChip(PassbookCommitmentLifecycleState.PAUSED))
            .performClick()
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        assertEquals(1, dismissCount)

        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissCount)

        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        assertEquals(2, dismissCount)
    }

    @Test
    fun recurringCommitmentSheet_hidesResetWithoutOverrideAndConfirmsResetWhenOverridden() {
        val defaultSubscription =
            sampleCommitmentItem(
                merchantKey = "netflix",
                merchantName = "Netflix",
                kind = PassbookCommitmentKind.SUBSCRIPTION,
                category = PassbookExpenseCategory.SUBSCRIPTIONS,
            )
        var currentItem by mutableStateOf(defaultSubscription)
        var resetCount = 0
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookRecurringCommitmentSheet(
                    item = currentItem,
                    hideBalances = false,
                    onDismiss = { dismissCount++ },
                    onSave = { _, _ -> },
                    onReset = { resetCount++ },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.RESET_BUTTON).assertDoesNotExist()

        composeRule.runOnIdle {
            currentItem = defaultSubscription.copy(lifecycleState = PassbookCommitmentLifecycleState.PAUSED)
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.RESET_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.RESET_CONFIRM_DIALOG).assertIsDisplayed()
        assertEquals(0, resetCount)

        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.RESET_CANCEL_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.RESET_CONFIRM_DIALOG).assertDoesNotExist()
        assertEquals(0, resetCount)

        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.RESET_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.RESET_CONFIRM_BUTTON).performClick()
        assertEquals(1, resetCount)
        assertEquals(1, dismissCount)
    }

    @Test
    fun recurringCommitmentSheet_exposesHeadingAndRadioSemanticsAndReflowsAt200PercentFontScale() {
        val emiItem =
            sampleCommitmentItem(
                merchantKey = "hdfc-emi",
                merchantName = "HDFC Home Loan",
                kind = PassbookCommitmentKind.EMI,
                category = PassbookExpenseCategory.EMI_AND_LOANS,
                remainingInstallments = 14,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    PassbookRecurringCommitmentSheet(
                        item = emiItem,
                        hideBalances = false,
                        onDismiss = {},
                        onSave = { _, _ -> },
                        onReset = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithText("Manage Commitment")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup) and
                    hasAnyChild(
                        hasTestTag(
                            PassbookRecurringSheetTestTags.lifecycleChip(PassbookCommitmentLifecycleState.ACTIVE),
                        ),
                    ),
            ).assertExists()

        PassbookCommitmentLifecycleState.entries.forEach { state ->
            composeRule
                .onNodeWithTag(PassbookRecurringSheetTestTags.lifecycleChip(state))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }

        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.SAVE_BUTTON).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.CANCEL_BUTTON).performScrollTo().assertIsDisplayed()
    }
}
