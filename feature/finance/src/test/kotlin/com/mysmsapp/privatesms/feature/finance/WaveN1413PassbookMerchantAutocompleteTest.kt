package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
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
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1413PassbookMerchantAutocompleteTest {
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
    fun collectKnownMerchantNames_deduplicatesCaseInsensitivelyAcrossTransactionsAndRules() {
        val transactions =
            listOf(
                sampleTxn(id = "t1", merchant = "Blue Tokai"),
                sampleTxn(id = "t2", merchant = "blue tokai"),
                sampleTxn(id = "t3", merchant = "Swiggy Instamart"),
            )
        val exactActions =
            mapOf(
                "uber_trip" to PassbookMerchantRuleActions(renameMerchantTo = "Uber"),
                "blue_tokai" to PassbookMerchantRuleActions(renameMerchantTo = "BLUE TOKAI"),
            )
        val patternRules =
            listOf(
                PassbookMerchantPatternRule(
                    pattern = "amazon",
                    matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                    renameMerchantTo = "Amazon Pay",
                ),
            )

        val collected =
            collectKnownMerchantNames(
                allTransactions = transactions,
                exactRuleActions = exactActions,
                patternRules = patternRules,
            )

        assertEquals(
            listOf("Amazon Pay", "Blue Tokai", "Swiggy Instamart", "Uber"),
            collected,
        )
    }

    @Test
    fun filterKnownMerchantSuggestions_ranksPrefixAheadOfSubstringDeduplicatesAndCapsAtFive() {
        val known =
            listOf(
                "Zomato Cafe",
                "Local Cafe",
                "Cafe Coffee Day",
                "cafe coffee day",
                "Cafe Delhi Heights",
                "Cafe Madras",
                "Cafe Niloufer",
                "Cafe Noir",
                "Cafe Zoe",
                "Blue Cafe",
            )

        val suggestions = filterKnownMerchantSuggestions(query = "cafe", knownMerchantNames = known)

        assertEquals(
            listOf(
                "Cafe Coffee Day",
                "Cafe Delhi Heights",
                "Cafe Madras",
                "Cafe Niloufer",
                "Cafe Noir",
            ),
            suggestions,
        )
    }

    @Test
    fun filterKnownMerchantSuggestions_placesPrefixMatchesBeforeSubstringMatches() {
        val known =
            listOf(
                "Blue Tokai",
                "Artisan Tokai Roasters",
                "Tokai Espresso",
                "Tokai Bakery",
            )

        val suggestions = filterKnownMerchantSuggestions(query = "tok", knownMerchantNames = known)

        assertEquals(
            listOf("Tokai Bakery", "Tokai Espresso", "Artisan Tokai Roasters", "Blue Tokai"),
            suggestions,
        )
    }

    @Test
    fun filterKnownMerchantSuggestions_hidesOnBlankOrCaseInsensitiveExactMatch() {
        val known = listOf("Uber", "Uber Eats", "Blue Tokai")

        assertEquals(emptyList<String>(), filterKnownMerchantSuggestions("", known))
        assertEquals(emptyList<String>(), filterKnownMerchantSuggestions("   ", known))
        assertEquals(emptyList<String>(), filterKnownMerchantSuggestions("uber", known))
        assertEquals(emptyList<String>(), filterKnownMerchantSuggestions("  UBER  ", known))
        assertEquals(listOf("Uber", "Uber Eats"), filterKnownMerchantSuggestions("ube", known))
    }

    @Test
    fun manualCashSheet_showsAccessibleSuggestionChipsAndPopulatesMerchantOnTap() {
        val saved = mutableListOf<ManualCashExpense>()

        composeRule.setContent {
            MySmsTheme {
                PassbookManualCashEditorSheet(
                    existingExpense = null,
                    defaultEpochMillis = 1_760_000_000_000L,
                    knownMerchantNames =
                        listOf(
                            "Blue Tokai",
                            "Tokai Espresso",
                            "Local Kirana",
                        ),
                    onDismiss = {},
                    onSave = { saved += it },
                )
            }
        }

        // Blank merchant hides suggestions.
        assertTagCount(PassbookManualCashTestTags.merchantSuggestionChip("Blue Tokai"), 0)

        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performTextInput("280")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT).performTextInput("tok")
        composeRule.waitForIdle()

        val prefixChipTag = PassbookManualCashTestTags.merchantSuggestionChip("Tokai Espresso")
        val substringChipTag = PassbookManualCashTestTags.merchantSuggestionChip("Blue Tokai")

        composeRule
            .onNodeWithTag(prefixChipTag)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(substringChipTag)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        val chipNode = composeRule.onNodeWithTag(substringChipTag).fetchSemanticsNode()
        val contentDesc =
            chipNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertTrue("Expected TalkBack label to start with visible merchant name, got: $contentDesc", contentDesc.startsWith("Blue Tokai"))
        assertTrue("Expected TalkBack label to describe action, got: $contentDesc", contentDesc.contains("Use known merchant"))
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET)
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()
        captureSheetScreenshotIfRequested()

        // Tap chip -> populates merchantText and hides suggestion chips.
        composeRule.onNodeWithTag(substringChipTag).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT).assertTextContains("Blue Tokai")
        assertTagCount(substringChipTag, 0)
        assertTagCount(prefixChipTag, 0)

        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(1, saved.size)
        assertEquals("Blue Tokai", saved.single().merchantName)
    }

    @Test
    fun manualCashSheet_saveAndAddAnother_resetsMerchantAndSuggestionsForNextEntry() {
        val saved = mutableListOf<ManualCashExpense>()

        composeRule.setContent {
            MySmsTheme {
                PassbookManualCashEditorSheet(
                    existingExpense = null,
                    defaultEpochMillis = 1_760_000_000_000L,
                    knownMerchantNames = listOf("Blue Tokai", "Swiggy Instamart"),
                    onDismiss = {},
                    onSave = { saved += it },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performTextInput("190")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT).performTextInput("blu")
        composeRule.waitForIdle()

        val blueTokaiChip = PassbookManualCashTestTags.merchantSuggestionChip("Blue Tokai")
        composeRule.onNodeWithTag(blueTokaiChip).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.SAVE_AND_ADD_ANOTHER_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, saved.size)
        assertEquals("Blue Tokai", saved.first().merchantName)
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.BATCH_SAVED_STATUS)
            .performScrollTo()
            .assertIsDisplayed()
        assertEquals(
            0,
            composeRule
                .onAllNodesWithTag(blueTokaiChip)
                .fetchSemanticsNodes()
                .size,
        )

        // Second entry in batch still offers suggestions when typing.
        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performScrollTo().performTextInput("420")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT).performScrollTo().performTextInput("swig")
        composeRule.waitForIdle()

        val swiggyChip = PassbookManualCashTestTags.merchantSuggestionChip("Swiggy Instamart")
        composeRule.onNodeWithTag(swiggyChip).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, saved.size)
        assertEquals("Swiggy Instamart", saved[1].merchantName)
    }

    @Test
    fun manualCashSheet_transferMode_hidesMerchantSuggestionsAndPreservesTransferBehavior() {
        composeRule.setContent {
            MySmsTheme {
                PassbookManualCashEditorSheet(
                    existingExpense = null,
                    defaultEpochMillis = 1_760_000_000_000L,
                    knownMerchantNames = listOf("Blue Tokai"),
                    onDismiss = {},
                    onSave = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIRECTION_TRANSFER_CHIP).performClick()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT).performTextInput("blu")
        composeRule.waitForIdle()

        assertEquals(
            0,
            composeRule
                .onAllNodesWithTag(PassbookManualCashTestTags.merchantSuggestionChip("Blue Tokai"))
                .fetchSemanticsNodes()
                .size,
        )
    }

    @Test
    fun manualRecurringSheet_showsAndPopulatesKnownMerchantSuggestions() {
        val saved = mutableListOf<ManualRecurringTemplate>()

        composeRule.setContent {
            MySmsTheme {
                PassbookManualRecurringTemplateSheet(
                    existingTemplate = null,
                    defaultEpochMillis = 1_760_000_000_000L,
                    hideBalances = false,
                    knownMerchantNames = listOf("House Rent", "Broadband Fiber"),
                    onDismiss = {},
                    onSave = { saved += it },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.AMOUNT_INPUT).performTextInput("15000")
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.MERCHANT_INPUT).performTextInput("hou")
        composeRule.waitForIdle()

        val chipTag = PassbookManualRecurringTestTags.merchantSuggestionChip("House Rent")
        composeRule
            .onNodeWithTag(chipTag)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.MERCHANT_INPUT)
            .assertTextContains("House Rent")
        assertEquals(
            0,
            composeRule
                .onAllNodesWithTag(chipTag)
                .fetchSemanticsNodes()
                .size,
        )

        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, saved.size)
        assertEquals("House Rent", saved.single().merchantName)
    }

    @Test
    fun manualEntryHost_hidesEditorAndSuggestionsUnderFinanceLock() {
        val summary = sampleSummary(listOf(sampleTxn(id = "t_lock_1", merchant = "Blue Tokai")))
        val lockedState =
            PassbookUiState(
                isLoading = false,
                messages = emptyList(),
                isFinanceLocked = true,
                summary = summary,
                exactMerchantRuleActions =
                    mapOf("uber" to PassbookMerchantRuleActions(renameMerchantTo = "Uber")),
            )

        setManualEntryHostContent(
            state = lockedState,
            summary = summary,
            hideBalances = true,
            showManualCashEditor = true,
            showManualRecurringSheet = true,
        )

        composeRule.waitForIdle()
        assertTagCount(PassbookManualCashTestTags.DIALOG_SHEET, 0)
        assertTagCount(PassbookManualRecurringTestTags.SHEET, 0)
        assertTagCount(PassbookManualCashTestTags.merchantSuggestionChip("Blue Tokai"), 0)
    }

    @Test
    fun manualEntryHost_whenUnlocked_suppliesKnownMerchantsFromTransactionsAndRules() {
        val summary = sampleSummary(listOf(sampleTxn(id = "t_unlock_1", merchant = "Blue Tokai")))
        val unlockedState =
            PassbookUiState(
                isLoading = false,
                messages = emptyList(),
                isFinanceLocked = false,
                summary = summary,
                exactMerchantRuleActions =
                    mapOf("blue_uber" to PassbookMerchantRuleActions(renameMerchantTo = "Blue Ribbon")),
                merchantPatternRules =
                    listOf(
                        PassbookMerchantPatternRule(
                            pattern = "blue_dart",
                            matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                            categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                            renameMerchantTo = "Blue Dart",
                        ),
                    ),
            )

        setManualEntryHostContent(
            state = unlockedState,
            summary = summary,
            hideBalances = false,
            showManualCashEditor = true,
            showManualRecurringSheet = false,
        )

        composeRule.onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT).performTextInput("blue")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.merchantSuggestionChip("Blue Dart")).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.merchantSuggestionChip("Blue Ribbon")).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.merchantSuggestionChip("Blue Tokai")).assertIsDisplayed()
    }

    private fun assertTagCount(
        tag: String,
        expected: Int,
    ) {
        assertEquals(expected, composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().size)
    }

    private fun captureSheetScreenshotIfRequested() {
        val screenshotPath = System.getenv("PASSBOOK_CAPTURE_AUTOCOMPLETE_SCREENSHOT")
        if (!screenshotPath.isNullOrBlank()) {
            val bitmap =
                composeRule
                    .onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET)
                    .captureToImage()
                    .asAndroidBitmap()
            FileOutputStream(File(screenshotPath)).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
    }

    private fun setManualEntryHostContent(
        state: PassbookUiState,
        summary: MonthlyPassbookSummary,
        hideBalances: Boolean,
        showManualCashEditor: Boolean,
        showManualRecurringSheet: Boolean,
    ) {
        composeRule.setContent {
            MySmsTheme {
                val presetController =
                    rememberPassbookSavedFilterPresetUiController(isFinanceLocked = state.isFinanceLocked)
                PassbookManualEntryAndPresetDialogsHost(
                    state = state,
                    effectiveState = state,
                    summary = summary,
                    hideBalances = hideBalances,
                    selectedAccountDisplayName = null,
                    savedFilterPresetController = presetController,
                    showManualCashEditor = showManualCashEditor,
                    editingManualCashExpense = null,
                    duplicateManualCashDraft = null,
                    duplicateManualCashCategoryKey = null,
                    showManualRecurringSheet = showManualRecurringSheet,
                    editingManualRecurringTemplate = null,
                    onDismissManualCashEditor = {},
                    onSaveManualCashExpense = {},
                    onSaveManualCashWithCategoryKey = { _, _ -> },
                    onSaveManualRecurringTemplate = {},
                    onDeleteManualCashExpense = {},
                    onDismissManualRecurringSheet = {},
                    onDeleteManualRecurringTemplate = {},
                )
            }
        }
    }

    private fun sampleSummary(transactions: List<FinancialTransaction>): MonthlyPassbookSummary =
        MonthlyPassbookSummary(
            monthLabel = "Apr 2026",
            netSpendPaise = 50_000L,
            settledExpenseCount = transactions.size,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            accounts = emptyList(),
            openUpcomingMandates = emptyList(),
            mandateRegistrations = emptyList(),
            expiredMandates = emptyList(),
            settledActivity = emptyList(),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
            allTransactions = transactions,
        )

    private fun sampleTxn(
        id: String,
        merchant: String,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            accountId = "acct_hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            direction = TransactionDirection.DEBIT,
            state = FinancialTransactionState.POSTED_EXPENSE,
            amountPaise = 25_000L,
            merchantDisplayName = merchant,
            merchantRaw = merchant.uppercase(),
            merchantNormalized = merchant.lowercase(),
            paymentRail = PaymentRail.UPI,
            occurredAtEpochMillis = 1_760_000_000_000L,
        )
}
