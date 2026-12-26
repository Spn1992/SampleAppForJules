package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN712PassbookNetWorthUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `net worth summary and trend cards display totals and mask visually and in TalkBack when hidden`() {
        var hideBalances by mutableStateOf(false)
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                ) {
                    PassbookNetWorthSummaryCard(
                        summary = sampleNetWorthSummary(),
                        hideBalances = hideBalances,
                        onAddManualAccountClick = {},
                    )
                    PassbookNetWorthTrendCard(
                        trend = sampleNetWorthTrend(),
                        hideBalances = hideBalances,
                    )
                }
            }
        }

        composeRule.onNodeWithTag(PassbookNetWorthTestTags.SUMMARY_CARD).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookNetWorthTestTags.TOTAL_NET_WORTH_VALUE, useUnmergedTree = true)
            .assertTextContains("7,00,000", substring = true)
        composeRule
            .onNodeWithTag(PassbookNetWorthTestTags.TOTAL_ASSETS_VALUE, useUnmergedTree = true)
            .assertTextContains("10,00,000", substring = true)
        composeRule
            .onNodeWithTag(PassbookNetWorthTestTags.TOTAL_LIABILITIES_VALUE, useUnmergedTree = true)
            .assertTextContains("3,00,000", substring = true)
        composeRule
            .onNodeWithTag(PassbookNetWorthTestTags.NET_LIQUID_POSITION_VALUE, useUnmergedTree = true)
            .assertTextContains("1,85,000", substring = true)
        composeRule.onNodeWithTag(PassbookNetWorthTestTags.trendMonthRow("2026-12")).performScrollTo().assertIsDisplayed()

        composeRule.runOnIdle { hideBalances = true }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookNetWorthTestTags.TOTAL_NET_WORTH_VALUE, useUnmergedTree = true)
            .assertTextContains("••••", substring = true)
        val trendRowNode =
            composeRule
                .onNodeWithTag(PassbookNetWorthTestTags.trendMonthRow("2026-12"))
                .fetchSemanticsNode()
        val spoken =
            trendRowNode.config
                .getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
                .joinToString(" ")
        assertTrue(spoken.contains("Dec 2026"))
        assertFalse("Masked TalkBack description must not leak rupee digits: $spoken", spoken.contains("7,00,000"))
        assertFalse("Masked TalkBack description must not leak delta digits: $spoken", spoken.contains("50,000"))
    }

    @Test
    fun `PassbookManageAccountsSheet supports add, edit, hide, restore, and delete of manual accounts`() {
        val store = InMemoryPassbookNetWorthStore()
        var manualAccountsState by mutableStateOf(store.manualAccounts.value)
        setManageAccountsSheetContent(store = store, manualAccounts = { manualAccountsState }) {
            manualAccountsState = store.manualAccounts.value
        }

        scrollAndClick(PassbookManualAccountsTestTags.ADD_BUTTON)
        scrollAndClick(PassbookManualAccountsTestTags.categoryChip(PassbookManualAccountCategory.FIXED_DEPOSIT))
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.NAME_INPUT).performScrollTo().performTextInput("SBI FD")
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.BALANCE_INPUT).performScrollTo().performTextInput("500000")
        scrollAndClick(PassbookManualAccountsTestTags.SAVE_BUTTON)
        composeRule.waitForIdle()

        val created = store.manualAccounts.value.single()
        assertEquals("SBI FD", created.name)
        assertEquals(50_000_000L, created.currentBalancePaise)

        scrollAndClick(PassbookManualAccountsTestTags.editButton(created.accountId))
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.BALANCE_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.BALANCE_INPUT).performScrollTo().performTextInput("550000")
        scrollAndClick(PassbookManualAccountsTestTags.SAVE_BUTTON)
        composeRule.waitForIdle()
        assertEquals(
            55_000_000L,
            store.manualAccounts.value
                .single()
                .currentBalancePaise,
        )

        scrollAndClick(PassbookManualAccountsTestTags.hideToggleButton(created.accountId))
        composeRule.waitForIdle()
        assertTrue(
            store.manualAccounts.value
                .single()
                .isHidden,
        )

        scrollAndClick(PassbookManualAccountsTestTags.hideToggleButton(created.accountId))
        composeRule.waitForIdle()
        assertFalse(
            store.manualAccounts.value
                .single()
                .isHidden,
        )

        scrollAndClick(PassbookManualAccountsTestTags.deleteButton(created.accountId))
        composeRule.onNodeWithTag("passbook_manual_account_delete_confirm_button").performClick()
        composeRule.waitForIdle()
        assertTrue(store.manualAccounts.value.isEmpty())
    }

    private fun scrollAndClick(tag: String) {
        composeRule.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun setManageAccountsSheetContent(
        store: InMemoryPassbookNetWorthStore,
        manualAccounts: () -> List<PassbookManualAccount>,
        onChanged: () -> Unit,
    ) {
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookManageAccountsSheet(
                    visibleAccounts = emptyList(),
                    hiddenAccounts = emptyList(),
                    onSetAccountHidden = { _, _ -> },
                    onRestoreAllHiddenAccounts = {
                        store.restoreAllHiddenManualAccounts()
                        onChanged()
                    },
                    onDismiss = {},
                    manualAccounts = manualAccounts(),
                    onCreateManualAccount = { name, side, category, balancePaise, note ->
                        store.createManualAccount(
                            name = name,
                            side = side,
                            category = category,
                            currentBalancePaise = balancePaise,
                            note = note,
                        )
                        onChanged()
                    },
                    onUpdateManualAccount = { id, name, side, category, balancePaise, note ->
                        store.updateManualAccount(
                            accountId = id,
                            name = name,
                            side = side,
                            category = category,
                            currentBalancePaise = balancePaise,
                            note = note,
                        )
                        onChanged()
                    },
                    onSetManualAccountHidden = { id, hidden ->
                        store.setManualAccountHidden(id, hidden)
                        onChanged()
                    },
                    onDeleteManualAccount = { id ->
                        store.deleteManualAccount(id)
                        onChanged()
                    },
                )
            }
        }
    }

    private fun sampleNetWorthSummary(): PassbookNetWorthSummary =
        PassbookNetWorthSummary(
            liquidAssetsPaise = 20_000_000L,
            hasLiquidBalance = true,
            manualAssetsPaise = 80_000_000L,
            totalAssetsPaise = 100_000_000L,
            cardDuesPaise = 1_500_000L,
            manualLiabilitiesPaise = 28_500_000L,
            totalLiabilitiesPaise = 30_000_000L,
            netLiquidPositionPaise = 18_500_000L,
            totalNetWorthPaise = 70_000_000L,
            visibleManualAssetCount = 2,
            visibleManualLiabilityCount = 1,
            hiddenManualAccountCount = 0,
        )

    private fun sampleNetWorthTrend(): PassbookNetWorthTrendSummary =
        PassbookNetWorthTrendSummary(
            points =
                listOf(
                    PassbookNetWorthTrendPoint(
                        monthKey = "2026-11",
                        monthLabel = "Nov 2026",
                        netWorthPaise = 65_000_000L,
                        totalAssetsPaise = 95_000_000L,
                        totalLiabilitiesPaise = 30_000_000L,
                        deltaFromPreviousPaise = null,
                        isCurrentMonth = false,
                    ),
                    PassbookNetWorthTrendPoint(
                        monthKey = "2026-12",
                        monthLabel = "Dec 2026",
                        netWorthPaise = 70_000_000L,
                        totalAssetsPaise = 100_000_000L,
                        totalLiabilitiesPaise = 30_000_000L,
                        deltaFromPreviousPaise = 5_000_000L,
                        isCurrentMonth = true,
                    ),
                ),
            maxAbsNetWorthPaise = 70_000_000L,
            latestDeltaPaise = 5_000_000L,
        )
}
