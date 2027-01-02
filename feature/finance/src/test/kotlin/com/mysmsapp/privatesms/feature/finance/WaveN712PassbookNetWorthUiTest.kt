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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

        openManualAccountMenuAction(created.accountId, PassbookManualAccountsTestTags.editButton(created.accountId))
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

        openManualAccountMenuAction(created.accountId, PassbookManualAccountsTestTags.hideToggleButton(created.accountId))
        composeRule.waitForIdle()
        assertTrue(
            store.manualAccounts.value
                .single()
                .isHidden,
        )

        openManualAccountMenuAction(created.accountId, PassbookManualAccountsTestTags.hideToggleButton(created.accountId))
        composeRule.waitForIdle()
        assertFalse(
            store.manualAccounts.value
                .single()
                .isHidden,
        )

        openManualAccountMenuAction(created.accountId, PassbookManualAccountsTestTags.deleteButton(created.accountId))
        composeRule.onNodeWithTag("passbook_manual_account_delete_confirm_button").performClick()
        composeRule.waitForIdle()
        assertTrue(store.manualAccounts.value.isEmpty())
    }

    @Test
    fun `unmodified existing manual account closes cleanly in normal and privacy modes without false discard prompt`() {
        val store = InMemoryPassbookNetWorthStore()
        val existing =
            checkNotNull(
                store.createManualAccount(
                    name = "SBI FD",
                    side = PassbookManualAccountSide.ASSET,
                    category = PassbookManualAccountCategory.FIXED_DEPOSIT,
                    currentBalancePaise = 50_000_000L,
                    note = "5 year deposit",
                ),
            )
        var manualAccountsState by mutableStateOf(store.manualAccounts.value)
        var hideBalances by mutableStateOf(true)
        var dismissedCount = 0
        setManageAccountsSheetContent(
            store = store,
            manualAccounts = { manualAccountsState },
            hideBalances = { hideBalances },
            onDismiss = { dismissedCount++ },
        ) {
            manualAccountsState = store.manualAccounts.value
        }

        // Open edit mode under privacy mode: tapping Cancel closes inline editor without discard dialog
        openManualAccountMenuAction(existing.accountId, PassbookManualAccountsTestTags.editButton(existing.accountId))
        composeRule.waitForIdle()
        scrollAndClick(PassbookManualAccountsTestTags.CANCEL_BUTTON)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.ADD_BUTTON).performScrollTo().assertIsDisplayed()
        assertEquals(0, dismissedCount)

        // Open edit mode, toggle balance reveal and re-hide without typing: Done closes cleanly without discard dialog
        openManualAccountMenuAction(existing.accountId, PassbookManualAccountsTestTags.editButton(existing.accountId))
        composeRule.waitForIdle()
        scrollAndClick(PassbookManualAccountsTestTags.BALANCE_REVEAL_BUTTON)
        composeRule.waitForIdle()
        scrollAndClick(PassbookManualAccountsTestTags.BALANCE_REVEAL_BUTTON)
        composeRule.waitForIdle()
        scrollAndClick("passbook_manage_accounts_done_button")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissedCount)

        // Also verify unmodified edit mode with hideBalances = false
        hideBalances = false
        composeRule.waitForIdle()
        scrollAndClick("passbook_manage_accounts_done_button")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(2, dismissedCount)
    }

    @Test
    @Suppress("LongMethod")
    fun `manual account editor guards side, category, name, note, and balance edits with scoped Cancel vs Done discard`() {
        val store = InMemoryPassbookNetWorthStore()
        val existing =
            checkNotNull(
                store.createManualAccount(
                    name = "HDFC FD",
                    side = PassbookManualAccountSide.ASSET,
                    category = PassbookManualAccountCategory.FIXED_DEPOSIT,
                    currentBalancePaise = 25_000_000L,
                    note = "Emergency reserve",
                ),
            )
        var manualAccountsState by mutableStateOf(store.manualAccounts.value)
        var dismissedCount = 0
        setManageAccountsSheetContent(
            store = store,
            manualAccounts = { manualAccountsState },
            initialAddManualAccount = true,
            onDismiss = { dismissedCount++ },
        ) {
            manualAccountsState = store.manualAccounts.value
        }

        // Create mode (initialAddManualAccount = true) unmodified -> Done closes without discard dialog
        scrollAndClick("passbook_manage_accounts_done_button")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissedCount)

        // Create mode: changing only side triggers discard dialog on Cancel; Keep Editing preserves editor;
        // Discard closes only inline editor and keeps sheet open
        scrollAndClick(PassbookManualAccountsTestTags.SIDE_LIABILITY_CHIP)
        composeRule.waitForIdle()
        scrollAndClick(PassbookManualAccountsTestTags.CANCEL_BUTTON)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.CANCEL_BUTTON).performScrollTo().assertIsDisplayed()

        scrollAndClick(PassbookManualAccountsTestTags.CANCEL_BUTTON)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.ADD_BUTTON).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_SHEET).assertIsDisplayed()
        assertEquals(1, dismissedCount)

        // Edit mode: changing only category triggers discard dialog on Done; Discard dismisses sheet and resets editor
        openManualAccountMenuAction(existing.accountId, PassbookManualAccountsTestTags.editButton(existing.accountId))
        composeRule.waitForIdle()
        scrollAndClick(PassbookManualAccountsTestTags.categoryChip(PassbookManualAccountCategory.GOLD))
        composeRule.waitForIdle()
        scrollAndClick("passbook_manage_accounts_done_button")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        assertEquals(1, dismissedCount)
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissedCount)
        assertTrue(
            composeRule
                .onAllNodesWithTag(PassbookManualAccountsTestTags.CANCEL_BUTTON)
                .fetchSemanticsNodes()
                .isEmpty(),
        )

        // Edit mode: changing only note triggers discard dialog on Cancel; Keep Editing preserves typed note
        openManualAccountMenuAction(existing.accountId, PassbookManualAccountsTestTags.editButton(existing.accountId))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.NOTE_INPUT).performScrollTo().performTextClearance()
        composeRule
            .onNodeWithTag(PassbookManualAccountsTestTags.NOTE_INPUT)
            .performScrollTo()
            .performTextInput("Updated reserve")
        scrollAndClick(PassbookManualAccountsTestTags.CANCEL_BUTTON)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookManualAccountsTestTags.NOTE_INPUT)
            .performScrollTo()
            .assertTextContains("Updated reserve", substring = true)

        scrollAndClick(PassbookManualAccountsTestTags.CANCEL_BUTTON)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.ADD_BUTTON).performScrollTo().assertIsDisplayed()
        assertEquals(2, dismissedCount)

        // Edit mode: changing only name triggers discard dialog on Cancel
        openManualAccountMenuAction(existing.accountId, PassbookManualAccountsTestTags.editButton(existing.accountId))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.NAME_INPUT).performScrollTo().performTextClearance()
        composeRule
            .onNodeWithTag(PassbookManualAccountsTestTags.NAME_INPUT)
            .performScrollTo()
            .performTextInput("HDFC FD 2027")
        scrollAndClick(PassbookManualAccountsTestTags.CANCEL_BUTTON)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.ADD_BUTTON).performScrollTo().assertIsDisplayed()
        assertEquals(2, dismissedCount)

        // Edit mode: changing only balance triggers discard dialog on Cancel
        openManualAccountMenuAction(existing.accountId, PassbookManualAccountsTestTags.editButton(existing.accountId))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.BALANCE_INPUT).performScrollTo().performTextClearance()
        composeRule
            .onNodeWithTag(PassbookManualAccountsTestTags.BALANCE_INPUT)
            .performScrollTo()
            .performTextInput("300000")
        scrollAndClick(PassbookManualAccountsTestTags.CANCEL_BUTTON)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.ADD_BUTTON).performScrollTo().assertIsDisplayed()
        assertEquals(2, dismissedCount)
    }

    @Test
    @Suppress("LongMethod")
    fun `manual account editor exposes SelectableGroup radio semantics and category heading across side switches`() {
        val store = InMemoryPassbookNetWorthStore()
        var manualAccountsState by mutableStateOf(store.manualAccounts.value)
        setManageAccountsSheetContent(
            store = store,
            manualAccounts = { manualAccountsState },
            initialAddManualAccount = true,
        ) {
            manualAccountsState = store.manualAccounts.value
        }

        val assetChipNode =
            composeRule
                .onNodeWithTag(PassbookManualAccountsTestTags.SIDE_ASSET_CHIP)
                .performScrollTo()
                .fetchSemanticsNode()
        val liabilityChipNode =
            composeRule
                .onNodeWithTag(PassbookManualAccountsTestTags.SIDE_LIABILITY_CHIP)
                .performScrollTo()
                .fetchSemanticsNode()

        assertEquals(Role.RadioButton, assetChipNode.config.getOrNull(SemanticsProperties.Role))
        assertEquals(Role.RadioButton, liabilityChipNode.config.getOrNull(SemanticsProperties.Role))
        assertEquals(true, assetChipNode.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(false, liabilityChipNode.config.getOrNull(SemanticsProperties.Selected))

        val sideGroup = findSelectableGroupAncestor(assetChipNode)
        assertNotNull("Asset chip must be inside a SelectableGroup", sideGroup)
        assertEquals(sideGroup?.id, findSelectableGroupAncestor(liabilityChipNode)?.id)

        val categoryHeadingNode =
            composeRule
                .onNodeWithText("Category")
                .performScrollTo()
                .fetchSemanticsNode()
        assertTrue(
            "Category label must expose heading() semantics",
            SemanticsProperties.Heading in categoryHeadingNode.config,
        )

        val assetCategoryDefault = PassbookManualAccountCategory.defaultFor(PassbookManualAccountSide.ASSET)
        val assetCategoryNode =
            composeRule
                .onNodeWithTag(PassbookManualAccountsTestTags.categoryChip(assetCategoryDefault))
                .performScrollTo()
                .fetchSemanticsNode()
        val goldCategoryNode =
            composeRule
                .onNodeWithTag(PassbookManualAccountsTestTags.categoryChip(PassbookManualAccountCategory.GOLD))
                .performScrollTo()
                .fetchSemanticsNode()

        assertEquals(Role.RadioButton, assetCategoryNode.config.getOrNull(SemanticsProperties.Role))
        assertEquals(Role.RadioButton, goldCategoryNode.config.getOrNull(SemanticsProperties.Role))
        assertEquals(true, assetCategoryNode.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(false, goldCategoryNode.config.getOrNull(SemanticsProperties.Selected))

        val assetCategoryGroup = findSelectableGroupAncestor(assetCategoryNode)
        assertNotNull("Asset category chips must be inside a SelectableGroup", assetCategoryGroup)
        assertEquals(assetCategoryGroup?.id, findSelectableGroupAncestor(goldCategoryNode)?.id)
        assertNotEquals(
            "Side selector and category selector must be separate SelectableGroups",
            sideGroup?.id,
            assetCategoryGroup?.id,
        )

        val saveButtonNode =
            composeRule
                .onNodeWithTag(PassbookManualAccountsTestTags.SAVE_BUTTON)
                .performScrollTo()
                .fetchSemanticsNode()
        val cancelButtonNode =
            composeRule
                .onNodeWithTag(PassbookManualAccountsTestTags.CANCEL_BUTTON)
                .performScrollTo()
                .fetchSemanticsNode()
        assertNull("Save button must stay outside any SelectableGroup", findSelectableGroupAncestor(saveButtonNode))
        assertNull("Cancel button must stay outside any SelectableGroup", findSelectableGroupAncestor(cancelButtonNode))

        // Switch from Asset to Liability and verify updated category chips remain inside a SelectableGroup
        scrollAndClick(PassbookManualAccountsTestTags.SIDE_LIABILITY_CHIP)
        composeRule.waitForIdle()

        val liabilityDefault = PassbookManualAccountCategory.defaultFor(PassbookManualAccountSide.LIABILITY)
        val liabilityCategories = PassbookManualAccountCategory.forSide(PassbookManualAccountSide.LIABILITY)
        val secondLiabilityCategory = liabilityCategories.first { it != liabilityDefault }

        val liabilityDefaultNode =
            composeRule
                .onNodeWithTag(PassbookManualAccountsTestTags.categoryChip(liabilityDefault))
                .performScrollTo()
                .fetchSemanticsNode()
        val secondLiabilityNode =
            composeRule
                .onNodeWithTag(PassbookManualAccountsTestTags.categoryChip(secondLiabilityCategory))
                .performScrollTo()
                .fetchSemanticsNode()

        assertEquals(Role.RadioButton, liabilityDefaultNode.config.getOrNull(SemanticsProperties.Role))
        assertEquals(Role.RadioButton, secondLiabilityNode.config.getOrNull(SemanticsProperties.Role))
        assertEquals(true, liabilityDefaultNode.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(false, secondLiabilityNode.config.getOrNull(SemanticsProperties.Selected))

        val liabilityCategoryGroup = findSelectableGroupAncestor(liabilityDefaultNode)
        assertNotNull("Liability category chips must remain inside a SelectableGroup", liabilityCategoryGroup)
        assertEquals(liabilityCategoryGroup?.id, findSelectableGroupAncestor(secondLiabilityNode)?.id)
    }

    private fun findSelectableGroupAncestor(node: SemanticsNode): SemanticsNode? {
        var current = node.parent
        while (current != null) {
            if (SemanticsProperties.SelectableGroup in current.config) {
                return current
            }
            current = current.parent
        }
        return null
    }

    private fun scrollAndClick(tag: String) {
        composeRule.onNodeWithTag(tag).performScrollTo().performClick()
    }

    @Suppress("LongParameterList")
    private fun setManageAccountsSheetContent(
        store: InMemoryPassbookNetWorthStore,
        manualAccounts: () -> List<PassbookManualAccount>,
        hideBalances: () -> Boolean = { false },
        initialAddManualAccount: Boolean = false,
        onDismiss: () -> Unit = {},
        onChanged: () -> Unit,
    ) {
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookManageAccountsSheet(
                    visibleAccounts = emptyList(),
                    hiddenAccounts = emptyList(),
                    hideBalances = hideBalances(),
                    onSetAccountHidden = { _, _ -> },
                    onRestoreAllHiddenAccounts = {
                        store.restoreAllHiddenManualAccounts()
                        onChanged()
                    },
                    onDismiss = onDismiss,
                    manualAccounts = manualAccounts(),
                    initialAddManualAccount = initialAddManualAccount,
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
        )

    private fun openManualAccountMenuAction(
        accountId: String,
        actionTag: String,
    ) {
        scrollAndClick(PassbookManualAccountsTestTags.optionsButton(accountId))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(actionTag).performClick()
    }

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
        )
}
