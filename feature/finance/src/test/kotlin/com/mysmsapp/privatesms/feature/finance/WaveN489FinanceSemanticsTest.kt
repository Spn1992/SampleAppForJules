package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.assertClickableNodesHaveRole
import com.mysmsapp.privatesms.core.designsystem.component.assertSelectableGroupChildrenAreSelectable
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN489FinanceSemanticsTest {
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

    @Test
    fun splitCategoryPickerChipAndExpandedGroup_exposeLabelInNameDisclosureAndRadioGroup() {
        val customCategory = PassbookCustomCategory(id = "custom_pets", label = "Pets")
        setSplitEditorContent(customCategory)

        val pickerChip = composeRule.onNodeWithTag("detail_split_leg_category_0")
        pickerChip
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        val collapsedCd =
            pickerChip
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertTrue(
            "Expected split category chip contentDescription '$collapsedCd' to start with 'Category 1: Food & Dining'",
            collapsedCd.startsWith("Category 1: Food & Dining"),
        )

        val rootBeforeExpand = composeRule.onRoot().fetchSemanticsNode()
        rootBeforeExpand.assertSubtreeVoiceLabelAndToggleSemantics()
        rootBeforeExpand.assertClickableNodesHaveRole()

        pickerChip.performClick()
        composeRule.waitForIdle()

        pickerChip.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule
            .onNodeWithTag("detail_split_leg_picker_0")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

        PassbookExpenseCategory.entries.forEach { builtIn ->
            composeRule
                .onNodeWithTag("detail_split_leg_0_cat_${builtIn.name}")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
        }
        composeRule
            .onNodeWithTag("detail_split_leg_0_cat_${customCategory.key.rawKey}")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))

        val rootExpanded = composeRule.onRoot().fetchSemanticsNode()
        rootExpanded.assertSelectableGroupChildrenAreSelectable()
        rootExpanded.assertClickableNodesHaveRole()
        rootExpanded.assertSubtreeVoiceLabelAndToggleSemantics()
    }

    private fun setSplitEditorContent(customCategory: PassbookCustomCategory) {
        composeRule.setContent {
            MySmsTheme {
                val legs =
                    remember {
                        listOf(
                            PassbookCategorySplitDraftLeg(
                                id = 1,
                                initialCategoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                                amountState = PassbookPrivacyAmountState(savedPaise = 25_000L, hideBalances = false),
                            ),
                            PassbookCategorySplitDraftLeg(
                                id = 2,
                                initialCategoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                                amountState = PassbookPrivacyAmountState(savedPaise = 25_000L, hideBalances = false),
                            ),
                        )
                    }
                val validation =
                    validateCategorySplitDraft(
                        isSplitModeActive = true,
                        legs = legs,
                        targetEffectiveSpendPaise = 50_000L,
                    )
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCategorySplitEditor(
                        legs = legs,
                        validation = validation,
                        targetEffectiveSpendPaise = 50_000L,
                        currencyCode = "INR",
                        customCategories = listOf(customCategory),
                        isEffectivelyMasked = false,
                        onAddLeg = {},
                        onRemoveLeg = {},
                        onClearSplits = {},
                    )
                }
            }
        }
    }

    @Test
    fun cashWalletEffectiveDateButton_exposesLabelInNameAndPassesSemanticsInvariants() {
        val referenceMillis =
            LocalDateTime
                .of(2026, 11, 20, 12, 0)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()

        composeRule.setContent {
            MySmsTheme {
                PassbookManageAccountsSheet(
                    visibleAccounts = emptyList(),
                    hiddenAccounts = emptyList(),
                    accountNicknames = emptyMap(),
                    hideBalances = false,
                    onSetAccountHidden = { _, _ -> },
                    onRestoreAllHiddenAccounts = {},
                    onSetAccountNickname = { _, _ -> },
                    onDismiss = {},
                    cashWalletOpeningBalance = null,
                    referenceTimeMillis = referenceMillis,
                    onSetCashWalletOpeningBalance = { _, _ -> },
                    onClearCashWalletOpeningBalance = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_BUTTON)
            .performClick()
        composeRule.waitForIdle()

        val dateButton = composeRule.onNodeWithTag(PassbookAccountCardsTestTags.CASH_EFFECTIVE_DATE_BUTTON)
        dateButton.assertIsDisplayed()
        val dateNode = dateButton.fetchSemanticsNode()
        val visibleText =
            dateNode.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(separator = " ") { it.text.trim() }
                .orEmpty()
        val contentDescription =
            dateNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertTrue(
            "Expected visible text '$visibleText' to start with 'Effective from '",
            visibleText.startsWith("Effective from "),
        )
        assertTrue(
            "Expected contentDescription '$contentDescription' to start verbatim with visible label '$visibleText'",
            contentDescription.startsWith(visibleText),
        )

        dateNode.assertSubtreeVoiceLabelAndToggleSemantics()
        dateNode.assertClickableNodesHaveRole()
    }
}
