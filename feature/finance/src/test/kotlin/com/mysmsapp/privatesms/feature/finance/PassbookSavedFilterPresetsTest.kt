package com.mysmsapp.privatesms.feature.finance

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MAX_SAVED_FILTER_PRESETS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookSavedFilterPresetsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun presetValidation_rejectsBlankDuplicateAndLimitReached() {
        val existing =
            listOf(
                PassbookSavedFilterPreset(
                    id = "preset_1",
                    name = "Dining",
                    searchQuery = "swiggy",
                ),
            )
        assertEquals(
            PassbookSavedFilterPresetSaveError.BLANK_NAME,
            validateSavedFilterPresetName("   ", existing),
        )
        assertEquals(
            PassbookSavedFilterPresetSaveError.DUPLICATE_NAME,
            validateSavedFilterPresetName("dining", existing),
        )
        assertNull(
            validateSavedFilterPresetName("Dining", existing, excludingPresetId = "preset_1"),
        )
        val full =
            (1..MAX_SAVED_FILTER_PRESETS).map { idx ->
                PassbookSavedFilterPreset(id = "p_$idx", name = "Preset $idx", searchQuery = "q$idx")
            }
        assertEquals(
            PassbookSavedFilterPresetSaveError.LIMIT_REACHED,
            validateSavedFilterPresetName("One More", full, requireCapacity = true),
        )
    }

    @Test
    fun inMemoryStore_upsertAndDeleteSavedFilterPresets_updatesStateFlow() {
        val store = InMemoryPassbookLocalMetadataStore(clockMillis = { 10_000L })
        val preset =
            PassbookSavedFilterPreset(
                id = "preset_food",
                name = "Food Debits",
                directionFilter = PassbookDirectionFilter.DEBIT,
                selectedCategoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
            )

        store.upsertSavedFilterPreset(preset)
        assertEquals(1, store.savedFilterPresets.value.size)
        assertEquals(
            "Food Debits",
            store.savedFilterPresets.value
                .single()
                .name,
        )

        store.upsertSavedFilterPreset(preset.copy(name = "Renamed Food"))
        assertEquals(1, store.savedFilterPresets.value.size)
        assertEquals(
            "Renamed Food",
            store.savedFilterPresets.value
                .single()
                .name,
        )

        store.deleteSavedFilterPreset("preset_food")
        assertTrue(store.savedFilterPresets.value.isEmpty())
    }

    @Test
    fun presetStrip_rendersChipsTriggersApplyAndShowsSkippedFeedback() {
        val preset =
            PassbookSavedFilterPreset(
                id = "preset_1",
                name = "Office Meals",
                selectedTag = "office",
            )
        var appliedId: String? = null
        var renameRequested = false
        var deleteRequested = false

        composeRule.setContent {
            MySmsTheme {
                PassbookSavedFilterPresetStrip(
                    presets = listOf(preset),
                    activePresetId = null,
                    hasSaveableFilters = true,
                    feedback = PassbookSavedFilterPresetFeedback(presetName = "Office Meals", skippedAccount = true),
                    onApplyPreset = { appliedId = it.id },
                    onRequestRenamePreset = { renameRequested = true },
                    onOverwritePreset = {},
                    onRequestDeletePreset = { deleteRequested = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.PRESET_STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.presetChip("preset_1")).performClick()
        assertEquals("preset_1", appliedId)
        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.PRESET_FEEDBACK_STATUS).assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.presetOptionsButton("preset_1")).performClick()
        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.MENU_RENAME).performClick()
        assertTrue(renameRequested)

        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.presetOptionsButton("preset_1")).performClick()
        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.MENU_DELETE).performClick()
        assertTrue(deleteRequested)
    }

    @Test
    fun savePresetDialog_underHideBalances_masksAmountRangeSummary() {
        var visualSummary = ""
        var spokenSummary = ""

        composeRule.setContent {
            MySmsTheme {
                val summary =
                    buildSavedFilterFacetSummary(
                        selectedAccountLabel = null,
                        selectedCategoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                        customCategories = emptyList(),
                        searchQuery = "",
                        directionFilter = PassbookDirectionFilter.DEBIT,
                        reconciliationFilter = PassbookReconciliationFilter.ALL,
                        selectedCurrencyCode = null,
                        availableCurrencyCodes = listOf("INR"),
                        selectedTag = null,
                        minAmountPaise = 10_000L,
                        maxAmountPaise = 50_000L,
                        hideBalances = true,
                    )
                visualSummary = summary?.first.orEmpty()
                spokenSummary = summary?.second.orEmpty()
                PassbookSaveOrRenameFilterPresetDialog(
                    isRename = false,
                    initialName = "",
                    facetSummaryVisual = visualSummary,
                    facetSummarySpoken = spokenSummary,
                    error = null,
                    onDismiss = {},
                    onConfirm = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_FACET_SUMMARY).assertIsDisplayed()
        assertFalse(visualSummary.contains("100"))
        assertFalse(visualSummary.contains("500"))
        assertFalse(spokenSummary.contains("100"))
        assertFalse(spokenSummary.contains("500"))
        composeRule.onNodeWithText("Save filter preset").assertIsDisplayed()
    }
}
