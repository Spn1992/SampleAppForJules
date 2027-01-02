package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MAX_SAVED_FILTER_PRESETS
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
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

@Suppress("LargeClass")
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

    @Test
    fun savePresetDialog_allValidationErrors_exposeErrorSemanticsAndPoliteLiveRegionWithoutFallback() {
        val activeError = mutableStateOf<PassbookSavedFilterPresetSaveError?>(null)
        val expectedMessages =
            mapOf(
                PassbookSavedFilterPresetSaveError.BLANK_NAME to "Enter a preset name.",
                PassbookSavedFilterPresetSaveError.DUPLICATE_NAME to "A preset with this name already exists.",
                PassbookSavedFilterPresetSaveError.NO_SAVEABLE_FILTERS to
                    "Apply at least one filter before saving a preset.",
                PassbookSavedFilterPresetSaveError.LIMIT_REACHED to "You can save up to 25 filter presets.",
                PassbookSavedFilterPresetSaveError.LOCKED to "Unlock Passbook to manage filter presets.",
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookSaveOrRenameFilterPresetDialog(
                    isRename = false,
                    initialName = "",
                    facetSummaryVisual = null,
                    facetSummarySpoken = null,
                    error = activeError.value,
                    onDismiss = {},
                    onConfirm = {},
                )
            }
        }

        PassbookSavedFilterPresetSaveError.entries.forEach { errorCase ->
            val expectedText = expectedMessages.getValue(errorCase)
            composeRule.runOnIdle { activeError.value = errorCase }
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_NAME_INPUT)
                .assert(
                    SemanticsMatcher("Error semantics == $expectedText") { node ->
                        node.config.getOrNull(SemanticsProperties.Error) == expectedText
                    },
                )
            composeRule
                .onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_ERROR_TEXT, useUnmergedTree = true)
                .assertIsDisplayed()
                .assertTextContains(expectedText)
                .assert(
                    SemanticsMatcher("LiveRegion == Polite") { node ->
                        node.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite
                    },
                )
            composeRule.onAllNodesWithText("Invalid input").assertCountEquals(0)
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
    fun presetStrip_at320dpAnd2xFontScale_wrapsLongChipLabelWithoutHorizontalOverflow() {
        val longName = "Monthly Household Groceries And Dining Under 500"
        val preset =
            PassbookSavedFilterPreset(
                id = "preset_long",
                name = longName,
                searchQuery = "groceries",
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    PassbookSavedFilterPresetStrip(
                        presets = listOf(preset),
                        activePresetId = null,
                        hasSaveableFilters = true,
                        feedback = null,
                        onApplyPreset = {},
                        onRequestRenamePreset = {},
                        onOverwritePreset = {},
                        onRequestDeletePreset = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val chipBounds =
            composeRule
                .onNodeWithTag(PassbookSavedFilterPresetTestTags.presetChip("preset_long"))
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val optionsBounds =
            composeRule
                .onNodeWithTag(PassbookSavedFilterPresetTestTags.presetOptionsButton("preset_long"))
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()

        assertTrue(
            "Expected chip width (${chipBounds.width}) to be bounded within 240.dp at 320dp width",
            chipBounds.width <= 240.5.dp,
        )
        assertTrue(
            "Expected chip height (${chipBounds.height}) to grow for multi-line wrapping at 2.0x font scale",
            chipBounds.height > 64.dp,
        )
        assertTrue(
            "Expected options button right bound (${optionsBounds.right}) to stay within 320.dp viewport",
            optionsBounds.right <= 320.5.dp,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi", fontScale = 2.0f)
    fun presetStrip_at320dpAnd2xFontScale_wrapsMultiplePresetsIntoRowsWithinBoundsAnd48dpTargets() {
        val presets =
            listOf(
                PassbookSavedFilterPreset(id = "preset_1", name = "Dining", searchQuery = "dining"),
                PassbookSavedFilterPreset(id = "preset_2", name = "Groceries", searchQuery = "groceries"),
                PassbookSavedFilterPreset(id = "preset_3", name = "Commute", searchQuery = "metro"),
                PassbookSavedFilterPreset(id = "preset_4", name = "Utilities", searchQuery = "power"),
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        PassbookSavedFilterPresetStrip(
                            presets = presets,
                            activePresetId = "preset_1",
                            hasSaveableFilters = true,
                            feedback = null,
                            onApplyPreset = {},
                            onRequestRenamePreset = {},
                            onOverwritePreset = {},
                            onRequestDeletePreset = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val stripBounds =
            composeRule
                .onNodeWithTag(PassbookSavedFilterPresetTestTags.PRESET_STRIP)
                .fetchSemanticsNode()
                .boundsInRoot

        presets.forEach { preset ->
            assertPresetWithinStripBounds(presetId = preset.id, stripBounds = stripBounds)
        }

        val firstChipBounds =
            composeRule
                .onNodeWithTag(PassbookSavedFilterPresetTestTags.presetChip(presets.first().id))
                .performScrollTo()
                .fetchSemanticsNode()
                .boundsInRoot
        val lastChipBounds =
            composeRule
                .onNodeWithTag(PassbookSavedFilterPresetTestTags.presetChip(presets.last().id))
                .performScrollTo()
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue(
            "Expected presets to wrap onto multiple vertical rows at 320dp / 2.0f fontScale " +
                "($firstChipBounds vs $lastChipBounds)",
            lastChipBounds.top >= firstChipBounds.bottom - 1f,
        )
    }

    private fun assertPresetWithinStripBounds(
        presetId: String,
        stripBounds: Rect,
    ) {
        val chipNode =
            composeRule
                .onNodeWithTag(PassbookSavedFilterPresetTestTags.presetChip(presetId))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        val chipBounds = chipNode.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Preset chip $presetId exceeded horizontal bounds ($chipBounds vs $stripBounds)",
            chipBounds.left >= stripBounds.left - 1f && chipBounds.right <= stripBounds.right + 1f,
        )

        val optionsNode =
            composeRule
                .onNodeWithTag(PassbookSavedFilterPresetTestTags.presetOptionsButton(presetId))
                .performScrollTo()
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        val optionsBounds = optionsNode.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Preset options button $presetId exceeded horizontal bounds ($optionsBounds vs $stripBounds)",
            optionsBounds.left >= stripBounds.left - 1f && optionsBounds.right <= stripBounds.right + 1f,
        )
        val optionsBoundsDp = optionsNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected options button $presetId right bound (${optionsBoundsDp.right}) within 320.dp",
            optionsBoundsDp.right <= 320.5.dp,
        )
    }

    @Test
    fun presetOptionsButton_reportsDisclosureStateAcrossOpenAndDismiss() {
        val preset =
            PassbookSavedFilterPreset(
                id = "preset_disclosure",
                name = "Office Meals",
                selectedTag = "office",
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookSavedFilterPresetStrip(
                    presets = listOf(preset),
                    activePresetId = null,
                    hasSaveableFilters = true,
                    feedback = null,
                    onApplyPreset = {},
                    onRequestRenamePreset = {},
                    onOverwritePreset = {},
                    onRequestDeletePreset = {},
                )
            }
        }
        composeRule.waitForIdle()

        val optionsButton =
            composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.presetOptionsButton(preset.id))

        optionsButton
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))

        optionsButton.performClick()
        composeRule.waitForIdle()

        optionsButton.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))

        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.MENU_RENAME).performClick()
        composeRule.waitForIdle()

        optionsButton.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
    }

    @Test
    fun presetDialogs_stateRestoration_preservesSaveInputAndErrorAndClearsErrorOnTyping() {
        val restorationTester = StateRestorationTester(composeRule)
        var controllerRef: PassbookSavedFilterPresetUiController? = null

        restorationTester.setContent {
            val callbacks =
                remember {
                    PassbookSavedFilterPresetCallbacks(
                        onSaveCurrentFilters = {
                            PassbookSavedFilterPresetSaveResult.Error(
                                PassbookSavedFilterPresetSaveError.DUPLICATE_NAME,
                            )
                        },
                    )
                }
            CompositionLocalProvider(LocalPassbookSavedFilterPresetCallbacks provides callbacks) {
                MySmsTheme {
                    val controller = rememberPassbookSavedFilterPresetUiController(isFinanceLocked = false)
                    controllerRef = controller
                    val state = emptyPassbookUiState()
                    PassbookSavedFilterPresetDialogsHost(
                        isFinanceLocked = false,
                        controller = controller,
                        selectedAccountLabel = null,
                        effectiveState = state,
                        rawState = state,
                        hideBalances = false,
                    )
                }
            }
        }

        composeRule.runOnIdle { requireNotNull(controllerRef).openSaveDialog() }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_NAME_INPUT)
            .performTextInput("Weekend Dining")
        composeRule
            .onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_CONFIRM_BUTTON)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_ERROR_TEXT, useUnmergedTree = true)
            .assertIsDisplayed()

        // Emulate configuration change (device rotation)
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_NAME_INPUT)
            .assertTextContains("Weekend Dining")
        composeRule
            .onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_ERROR_TEXT, useUnmergedTree = true)
            .assertIsDisplayed()

        // Typing into the field clears the stale validation error immediately before tapping Confirm
        composeRule
            .onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_NAME_INPUT)
            .performTextInput(" 2")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_ERROR_TEXT, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun presetDialogs_stateRestoration_preservesRenameAndDeleteAndClearsWhenPresetRemoved() {
        val restorationTester = StateRestorationTester(composeRule)
        val preset = PassbookSavedFilterPreset(id = "preset_1", name = "Groceries", searchQuery = "mart")
        var presetsState by mutableStateOf(listOf(preset))
        var controllerRef: PassbookSavedFilterPresetUiController? = null

        restorationTester.setContent {
            val callbacks = remember { PassbookSavedFilterPresetCallbacks() }
            CompositionLocalProvider(LocalPassbookSavedFilterPresetCallbacks provides callbacks) {
                MySmsTheme {
                    val controller = rememberPassbookSavedFilterPresetUiController(isFinanceLocked = false)
                    controllerRef = controller
                    val state = emptyPassbookUiState(savedFilterPresets = presetsState)
                    PassbookSavedFilterPresetDialogsHost(
                        isFinanceLocked = false,
                        controller = controller,
                        selectedAccountLabel = null,
                        effectiveState = state,
                        rawState = state,
                        hideBalances = false,
                    )
                }
            }
        }

        // Rename dialog survives rotation with edited text
        composeRule.runOnIdle { requireNotNull(controllerRef).openRenameDialog(preset) }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_NAME_INPUT)
            .performTextReplacement("Groceries Plus")
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookSavedFilterPresetTestTags.SAVE_NAME_INPUT)
            .assertTextContains("Groceries Plus")
        composeRule.runOnIdle { requireNotNull(controllerRef).dismissSaveOrRename() }
        composeRule.waitForIdle()

        // Delete dialog survives rotation and clears safely if target preset disappears
        composeRule.runOnIdle { requireNotNull(controllerRef).openDeleteDialog(preset) }
        composeRule.waitForIdle()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.DELETE_CONFIRM_DIALOG).assertIsDisplayed()

        composeRule.runOnIdle { presetsState = emptyList() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.DELETE_CONFIRM_DIALOG).assertDoesNotExist()
        assertNull(requireNotNull(controllerRef).deletingPresetId)
    }

    @Test
    fun overwritePreset_onSuccessShowsAccessibleUndoSnackbarAndRestoresPriorSnapshot() {
        val originalPreset =
            PassbookSavedFilterPreset(
                id = "preset_1",
                name = "Dining",
                searchQuery = "swiggy",
                directionFilter = PassbookDirectionFilter.DEBIT,
            )
        val updatedPreset =
            originalPreset.copy(
                searchQuery = "zomato",
                directionFilter = PassbookDirectionFilter.CREDIT,
            )
        var restoredPreset: PassbookSavedFilterPreset? = null

        composeRule.setContent {
            OverwritePresetTestHost(
                preset = originalPreset,
                callbacks =
                    remember {
                        PassbookSavedFilterPresetCallbacks(
                            onOverwritePreset = { PassbookSavedFilterPresetSaveResult.Saved(updatedPreset) },
                            onRestorePreset = { restoredPreset = it },
                        )
                    },
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.presetOptionsButton("preset_1")).performClick()
        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.MENU_OVERWRITE).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Updated \"Dining\" with current filters.").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(originalPreset, restoredPreset)
    }

    @Test
    fun overwritePreset_onErrorShowsLocalizedErrorSnackbar() {
        val preset = PassbookSavedFilterPreset(id = "preset_1", name = "Dining", searchQuery = "swiggy")

        composeRule.setContent {
            OverwritePresetTestHost(
                preset = preset,
                callbacks =
                    remember {
                        PassbookSavedFilterPresetCallbacks(
                            onOverwritePreset = {
                                PassbookSavedFilterPresetSaveResult.Error(
                                    PassbookSavedFilterPresetSaveError.NO_SAVEABLE_FILTERS,
                                )
                            },
                        )
                    },
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.presetOptionsButton("preset_1")).performClick()
        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.MENU_OVERWRITE).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Apply at least one filter before saving a preset.").assertIsDisplayed()
    }

    @Composable
    private fun OverwritePresetTestHost(
        preset: PassbookSavedFilterPreset,
        callbacks: PassbookSavedFilterPresetCallbacks,
    ) {
        val snackbarHostState = remember { SnackbarHostState() }
        val coroutineScope = rememberCoroutineScope()
        val accessibilityManager = LocalAccessibilityManager.current
        val resources = LocalResources.current
        MySmsTheme {
            Box(modifier = Modifier.fillMaxSize()) {
                PassbookSavedFilterPresetStrip(
                    presets = listOf(preset),
                    activePresetId = null,
                    hasSaveableFilters = true,
                    feedback = null,
                    onApplyPreset = {},
                    onRequestRenamePreset = {},
                    onOverwritePreset = { target ->
                        handleOverwriteSavedFilterPreset(
                            preset = target,
                            callbacks = callbacks,
                            coroutineScope = coroutineScope,
                            snackbarHostState = snackbarHostState,
                            accessibilityManager = accessibilityManager,
                            resources = resources,
                        )
                    },
                    onRequestDeletePreset = {},
                )
                SnackbarHost(hostState = snackbarHostState)
            }
        }
    }

    @Test
    fun presetStrip_dismissFeedbackButton_invokesCallbackAndHidesFeedbackStatus() {
        val preset = PassbookSavedFilterPreset(id = "preset_1", name = "Office Meals", selectedTag = "office")
        var feedback by mutableStateOf<PassbookSavedFilterPresetFeedback?>(
            PassbookSavedFilterPresetFeedback(presetName = "Office Meals", skippedAccount = true),
        )
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookSavedFilterPresetStrip(
                    presets = listOf(preset),
                    activePresetId = null,
                    hasSaveableFilters = true,
                    feedback = feedback,
                    onApplyPreset = {},
                    onRequestRenamePreset = {},
                    onOverwritePreset = {},
                    onRequestDeletePreset = {},
                    onDismissFeedback = {
                        dismissCount += 1
                        feedback = null
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.PRESET_FEEDBACK_STATUS).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookSavedFilterPresetTestTags.PRESET_FEEDBACK_DISMISS_BUTTON)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.PRESET_FEEDBACK_STATUS).assertDoesNotExist()
    }

    @Test
    fun deletePresetDialog_rendersDestructiveActionConfirmDialogWithExistingTestTags() {
        var confirmed = false

        composeRule.setContent {
            MySmsTheme {
                PassbookDeleteFilterPresetDialog(
                    presetName = "Office Meals",
                    onDismiss = {},
                    onConfirmDelete = { confirmed = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookSavedFilterPresetTestTags.DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Delete filter preset?").assertIsDisplayed()
        composeRule.onNodeWithText("Remove saved filter \"Office Meals\"?").assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookSavedFilterPresetTestTags.DELETE_CONFIRM_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionContains("Delete: Delete filter preset?")
            .performClick()
        composeRule.waitForIdle()

        assertTrue(confirmed)
    }

    @Test
    fun viewModel_overwriteAndRestoreSavedFilterPreset_restoresPriorFacets() {
        val store = InMemoryPassbookLocalMetadataStore(clockMillis = { 10_000L })
        val viewModel = PassbookViewModel(localMetadataStore = store)

        viewModel.setSearchQuery("swiggy")
        viewModel.setDirectionFilter(PassbookDirectionFilter.DEBIT)
        val saved =
            viewModel.saveCurrentFiltersAsPreset("Dining") as PassbookSavedFilterPresetSaveResult.Saved
        val previousSnapshot = saved.preset

        viewModel.setSearchQuery("zomato")
        viewModel.setDirectionFilter(PassbookDirectionFilter.CREDIT)
        val overwritten =
            viewModel.overwriteSavedFilterPresetWithCurrentFilters(previousSnapshot.id)
                as PassbookSavedFilterPresetSaveResult.Saved
        assertEquals("zomato", overwritten.preset.searchQuery)
        assertEquals(PassbookDirectionFilter.CREDIT, overwritten.preset.directionFilter)

        assertTrue(viewModel.restoreSavedFilterPreset(previousSnapshot))
        val restored =
            viewModel.uiState.value.savedFilterPresets
                .single()
        assertEquals("swiggy", restored.searchQuery)
        assertEquals(PassbookDirectionFilter.DEBIT, restored.directionFilter)
    }

    private fun emptyPassbookUiState(savedFilterPresets: List<PassbookSavedFilterPreset> = emptyList()): PassbookUiState =
        PassbookUiState(
            messages = emptyList(),
            summary =
                MonthlyPassbookSummary(
                    monthLabel = "Dec 2026",
                    netSpendPaise = 0L,
                    settledExpenseCount = 0,
                    excludedInternalTransferPaise = 0L,
                    excludedMandateCapPaise = 0L,
                    accounts = emptyList(),
                    openUpcomingMandates = emptyList(),
                    expiredMandates = emptyList(),
                    mandateRegistrations = emptyList(),
                    settledActivity = emptyList(),
                    allTransactions = emptyList(),
                    syncedReminders = emptyList(),
                    spendChartBuckets = emptyList(),
                ),
            savedFilterPresets = savedFilterPresets,
        )
}
