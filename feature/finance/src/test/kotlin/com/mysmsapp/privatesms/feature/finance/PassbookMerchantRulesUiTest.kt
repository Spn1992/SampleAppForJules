package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookMerchantRulesUiTest {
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

    private class RulesSheetHarness(
        val transactions: List<FinancialTransaction>,
    ) {
        val store =
            InMemoryPassbookCustomCategoryStore().apply {
                saveMerchantRule(
                    pattern = "swiggy instamart",
                    matchMode = PassbookMerchantRuleMatchMode.EXACT,
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                )
            }
        var exactRules by mutableStateOf(store.merchantRules.value)
        var exactRuleLabels by mutableStateOf(store.merchantRuleLabels.value)
        var patternRules by mutableStateOf(store.merchantPatternRules.value)
        var overrides by mutableStateOf(
            mapOf("t1" to PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)),
        )

        fun saveRule(
            pattern: String,
            mode: PassbookMerchantRuleMatchMode,
            categoryKey: PassbookCategoryKey,
            repPattern: String?,
            repMode: PassbookMerchantRuleMatchMode?,
        ): PassbookMerchantRuleSaveResult {
            val res = store.saveMerchantRule(pattern, mode, categoryKey, repPattern, repMode)
            exactRules = store.merchantRules.value
            exactRuleLabels = store.merchantRuleLabels.value
            patternRules = store.merchantPatternRules.value
            return res
        }

        fun deleteRule(
            pattern: String,
            mode: PassbookMerchantRuleMatchMode,
        ): Boolean {
            val removed = store.deleteMerchantRule(pattern, mode)
            exactRules = store.merchantRules.value
            exactRuleLabels = store.merchantRuleLabels.value
            patternRules = store.merchantPatternRules.value
            return removed
        }

        fun applyRetroactively(
            pattern: String,
            mode: PassbookMerchantRuleMatchMode,
            categoryKey: PassbookCategoryKey,
        ): Int {
            val preview =
                PassbookExpenseCategorizer.computeMerchantRuleMatchPreview(
                    transactions = transactions,
                    categoryKeyOverrides = overrides,
                    request =
                        PassbookMerchantRulePreviewRequest(
                            pattern = pattern,
                            matchMode = mode,
                            targetCategoryKey = categoryKey,
                            existingExactRules = exactRules,
                            existingPatternRules = patternRules,
                        ),
                )
            overrides = overrides - preview.conflictingTransactionIds
            return preview.conflictingOverrideCount
        }
    }

    @Test
    fun rulesSheet_searchFilterCreateEditDeleteAndRetroactiveApply() {
        val harness =
            RulesSheetHarness(
                listOf(
                    sampleTxn("t1", "uber trip", "Uber Trip"),
                    sampleTxn("t2", "uber auto", "Uber Auto"),
                    sampleTxn("t3", "swiggy instamart", "Swiggy Instamart"),
                ),
            )
        setRulesSheetContent(harness)

        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performTextInput("uber")
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.categoryChip(PassbookExpenseCategory.TRAVEL.name))
            .performScrollTo()
            .performClick()
        assertPreviewMatchesContains("2")
        composeRule
            .onNodeWithTag(
                PassbookMerchantRulesTestTags.PREVIEW_CONFLICTS,
            ).performScrollTo()
            .assertTextContains("1", substring = true)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.SAVE_BUTTON).performScrollTo().performClick()

        val uberRowTag = PassbookMerchantRulesTestTags.ruleRow(PassbookMerchantRuleMatchMode.CONTAINS, "uber")
        composeRule.onNodeWithTag(uberRowTag).performScrollTo().assertIsDisplayed()
        maybeCaptureScreenshot()

        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.FILTER_CONTAINS).performScrollTo().performClick()
        composeRule.onNodeWithTag(uberRowTag).performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.ruleRow(PassbookMerchantRuleMatchMode.EXACT, "swiggyinstamart"))
            .assertDoesNotExist()

        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.applyButton(PassbookMerchantRuleMatchMode.CONTAINS, "uber"))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.APPLY_DIALOG).assertIsDisplayed()
        waitForApplyConfirmAndClick { harness.overrides.isEmpty() }
        assertTrue(harness.overrides.isEmpty())
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.FEEDBACK_BANNER).performScrollTo().assertIsDisplayed()

        verifyEditAndDeleteRule(harness)
    }

    @Test
    fun passbookScreen_hidesRulesEntryWhenLockedAndOpensFromActivityAndDetailShortcut() {
        val txn = sampleTxn("t1", "ubertrip", "Uber Trip")
        var locked by mutableStateOf(true)
        var selectedId by mutableStateOf<String?>(null)

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = sampleSummary(txn),
                            isFinanceLocked = locked,
                            selectedTab = PassbookTab.ACTIVITY,
                            selectedTransactionId = selectedId,
                        ),
                    selectedTab = PassbookTab.ACTIVITY,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { selectedId = it },
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.OPEN_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.SHEET).assertDoesNotExist()

        locked = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.OPEN_BUTTON).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.SHEET).assertIsDisplayed()

        locked = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.SHEET).assertDoesNotExist()

        locked = false
        selectedId = txn.id
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.MANAGE_SHORTCUT_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).assertTextContains("Uber Trip", substring = true)
    }

    @Test
    fun rulesSheet_rejectsShortContainsAndRespectsPrecedenceDuringPreviewAndApply() {
        val harness =
            RulesSheetHarness(
                listOf(
                    sampleTxn("t1", "ubertrip", "Uber Trip"),
                    sampleTxn("t2", "uberauto", "Uber Auto"),
                ),
            ).apply {
                saveRule(
                    pattern = "Uber Trip",
                    mode = PassbookMerchantRuleMatchMode.EXACT,
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                    repPattern = null,
                    repMode = null,
                )
                overrides =
                    mapOf(
                        "t1" to PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                        "t2" to PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                    )
            }
        setRulesSheetContent(harness)

        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.ruleRow(PassbookMerchantRuleMatchMode.EXACT, "ubertrip"))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Uber Trip").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performTextInput("ub")
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_ERROR, useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.SAVE_BUTTON).performScrollTo().assertIsNotEnabled()

        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performTextInput("uber")
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.SAVE_BUTTON).performScrollTo().assertIsEnabled()
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.categoryChip(PassbookExpenseCategory.TRAVEL.name))
            .performScrollTo()
            .performClick()
        assertPreviewMatchesContains("1")
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.PREVIEW_CONFLICTS)
            .performScrollTo()
            .assertTextContains("1", substring = true)
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.EDITOR_APPLY_RETROACTIVE_BUTTON)
            .performScrollTo()
            .performClick()
        waitForApplyConfirmAndClick { harness.overrides.size == 1 }

        assertEquals(
            mapOf("t1" to PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)),
            harness.overrides,
        )
    }

    @Test
    fun rulesSheet_exposesSheetHeadingFilterRadioGroupEmptyLiveRegionAndActionDescriptions() {
        val harness = createSemanticsTestHarness()
        setRulesSheetContent(harness)

        composeRule
            .onNodeWithText("Merchant rules")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        assertRadioChipGroupSemantics(
            PassbookMerchantRulesTestTags.FILTER_ALL,
            PassbookMerchantRulesTestTags.FILTER_EXACT,
            PassbookMerchantRulesTestTags.FILTER_CONTAINS,
        )

        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.editButton(PassbookMerchantRuleMatchMode.CONTAINS, "uber"))
            .performScrollTo()
            .assertContentDescriptionEquals("Edit rule for uber")
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.applyButton(PassbookMerchantRuleMatchMode.CONTAINS, "uber"))
            .performScrollTo()
            .assertContentDescriptionEquals("Apply retroactively for uber")
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.deleteButton(PassbookMerchantRuleMatchMode.CONTAINS, "uber"))
            .performScrollTo()
            .assertContentDescriptionEquals("Delete rule for uber")

        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.SEARCH_INPUT)
            .performScrollTo()
            .performTextInput("no-matching-rule-xyz")
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.EMPTY_STATE)
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun rulesSheet_editorExposesHeadingRadioGroupsAndPreviewLiveRegionSemantics() {
        val harness = createSemanticsTestHarness()
        setRulesSheetContent(harness)

        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON).performScrollTo().performClick()
        composeRule
            .onNodeWithText("Create merchant rule")
            .performScrollTo()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        assertRadioChipGroupSemantics(
            PassbookMerchantRulesTestTags.MODE_EXACT_CHIP,
            PassbookMerchantRulesTestTags.MODE_CONTAINS_CHIP,
        )
        assertRadioChipGroupSemantics(
            PassbookMerchantRulesTestTags.categoryChip(PassbookExpenseCategory.FOOD_AND_DINING.name),
            PassbookMerchantRulesTestTags.categoryChip(PassbookExpenseCategory.TRAVEL.name),
        )

        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performScrollTo().performTextInput("uber")
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.PREVIEW_MATCHES)
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.PREVIEW_CONFLICTS)
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.editButton(PassbookMerchantRuleMatchMode.CONTAINS, "uber"))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule
            .onNodeWithText("Edit merchant rule")
            .performScrollTo()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun rulesSheet_editorExposesDisclosureToggleSwitchAndFormErrorSemantics() {
        val harness = createSemanticsTestHarness()
        setRulesSheetContent(harness)

        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON).performScrollTo().performClick()

        val moreActions = composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.MORE_ACTIONS_TOGGLE).performScrollTo()
        moreActions.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        moreActions.performClick()
        moreActions.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))

        val excludeSwitch = composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.EXCLUDE_FROM_SPEND_SWITCH).performScrollTo()
        excludeSwitch
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .assertTextContains("Exclude from spend", substring = true)
        excludeSwitch.performClick()
        excludeSwitch.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        excludeSwitch.performClick()
        excludeSwitch.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))

        moreActions.performScrollTo().performClick()
        moreActions.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))

        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performScrollTo().performTextInput("uber")
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.KEEP_CURRENT_CATEGORY_CHIP).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.SAVE_BUTTON).performScrollTo().performClick()

        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.FORM_ERROR)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Configure at least one action", substring = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_ERROR, useUnmergedTree = true)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT)
            .performScrollTo()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))

        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.EXCLUDE_FROM_SPEND_SWITCH).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.FORM_ERROR).assertDoesNotExist()
    }

    private fun createSemanticsTestHarness(): RulesSheetHarness =
        RulesSheetHarness(
            listOf(
                sampleTxn("t1", "uber trip", "Uber Trip"),
                sampleTxn("t2", "swiggy instamart", "Swiggy Instamart"),
            ),
        ).apply {
            saveRule(
                pattern = "uber",
                mode = PassbookMerchantRuleMatchMode.CONTAINS,
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
                repPattern = null,
                repMode = null,
            )
        }

    private fun assertRadioChipGroupSemantics(vararg chipTags: String) {
        chipTags.forEach { tag ->
            val interaction = composeRule.onNodeWithTag(tag).performScrollTo()
            interaction.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            val parent = interaction.fetchSemanticsNode().parent
            assertNotNull("Expected SelectableGroup parent for $tag", parent?.config?.getOrNull(SemanticsProperties.SelectableGroup))
        }
    }

    private fun assertPreviewMatchesContains(expectedSubstring: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag(PassbookMerchantRulesTestTags.PREVIEW_MATCHES)
                .fetchSemanticsNodes()
                .any { node ->
                    node.config
                        .getOrNull(SemanticsProperties.Text)
                        .orEmpty()
                        .any { it.text.contains(expectedSubstring) }
                }
        }
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.PREVIEW_MATCHES)
            .performScrollTo()
            .assertTextContains(expectedSubstring, substring = true)
    }

    private fun waitForApplyConfirmAndClick(until: () -> Boolean) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag(PassbookMerchantRulesTestTags.APPLY_CONFIRM_BUTTON)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.APPLY_CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L, condition = until)
    }

    private fun setRulesSheetContent(harness: RulesSheetHarness) {
        composeRule.setContent {
            MySmsTheme {
                PassbookMerchantRulesSheet(
                    exactRules = harness.exactRules,
                    exactRuleLabels = harness.exactRuleLabels,
                    patternRules = harness.patternRules,
                    customCategories = emptyList(),
                    allTransactions = harness.transactions,
                    categoryKeyOverrides = harness.overrides,
                    onSaveRule = harness::saveRule,
                    onDeleteRule = harness::deleteRule,
                    onApplyRuleRetroactively = harness::applyRetroactively,
                    onDismiss = {},
                )
            }
        }
    }

    private fun maybeCaptureScreenshot() {
        if (System.getenv("CAPTURE_MERCHANT_RULES_SCREENSHOT") == "true") {
            val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
            FileOutputStream(File("/tmp/passbook_merchant_rules_manager.png")).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
    }

    private fun verifyEditAndDeleteRule(harness: RulesSheetHarness) {
        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.editButton(PassbookMerchantRuleMatchMode.CONTAINS, "uber"))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performTextInput("uber ride")
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.SAVE_BUTTON).performScrollTo().performClick()
        assertEquals(listOf("uber ride"), harness.patternRules.map { it.pattern })

        composeRule
            .onNodeWithTag(PassbookMerchantRulesTestTags.deleteButton(PassbookMerchantRuleMatchMode.CONTAINS, "uber ride"))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.DELETE_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.DELETE_CONFIRM_BUTTON).performClick()
        assertTrue(harness.patternRules.isEmpty())
    }

    private fun sampleSummary(txn: FinancialTransaction): MonthlyPassbookSummary =
        MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = txn.amountPaise,
            settledExpenseCount = 1,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            accounts = emptyList(),
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = listOf(txn),
            allTransactions = listOf(txn),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )

    private fun sampleTxn(
        id: String,
        merchantNormalized: String,
        merchantDisplay: String,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc-1234",
            institution = "HDFC",
            last4 = "1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            direction = TransactionDirection.DEBIT,
            amountPaise = 25_000L,
            merchantDisplayName = merchantDisplay,
            merchantNormalized = merchantNormalized,
            merchantRaw = merchantDisplay,
            paymentRail = PaymentRail.UPI,
            state = FinancialTransactionState.POSTED_EXPENSE,
            occurredAtEpochMillis = 1_794_652_800_000L,
        )
}
