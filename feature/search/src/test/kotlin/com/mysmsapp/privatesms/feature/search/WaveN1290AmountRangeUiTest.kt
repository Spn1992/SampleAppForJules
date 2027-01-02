package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1290AmountRangeUiTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        Locale.setDefault(Locale.US)
        RuntimeEnvironment.setFontScale(1.0f)
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1.0f)
        Locale.setDefault(Locale.US)
    }

    @Test
    fun selectingPresetChips_updatesActiveFilterChipAndClearsCleanly() {
        var filters by mutableStateOf(SearchFilterCriteria())
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_amount_preset_over_5000").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_sheet_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(5000.0, filters.minAmount)
        assertNull(filters.maxAmount)
        composeRule
            .onNodeWithTag("search_active_filter_amounts")
            .assertIsDisplayed()
            .assertTextContains("Amounts: 5,000+", substring = true)

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_amount_preset_under_500").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_sheet_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertNull(filters.minAmount)
        assertEquals(500.0, filters.maxAmount)
        composeRule
            .onNodeWithTag("search_active_filter_amounts")
            .assertTextContains("Amounts: Up to 500", substring = true)

        composeRule.onNodeWithTag("search_active_filter_amounts").performClick()
        composeRule.waitForIdle()
        assertFalse(filters.amountOnly)
        assertNull(filters.minAmount)
        assertNull(filters.maxAmount)
        composeRule.onNodeWithTag("search_active_filter_amounts").assertDoesNotExist()
    }

    @Test
    fun enteringCustomMinMax_requiresExplicitApplyAndClearsBothAmountOnlyAndBounds() {
        var filters by mutableStateOf(SearchFilterCriteria(amountOnly = true))
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextInput("1200")
        composeRule.onNodeWithTag("search_filter_amount_max_input").performScrollTo().performTextInput("1500")
        composeRule.waitForIdle()

        assertNull(filters.minAmount)
        assertNull(filters.maxAmount)

        composeRule
            .onNodeWithTag("search_filter_amount_apply")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.onNodeWithTag("search_sheet_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(1200.0, filters.minAmount)
        assertEquals(1500.0, filters.maxAmount)
        composeRule
            .onNodeWithTag("search_active_filter_amounts")
            .assertIsDisplayed()
            .assertTextContains("Amounts: 1,200 – 1,500", substring = true)

        composeRule.onNodeWithTag("search_active_filter_amounts").performClick()
        composeRule.waitForIdle()
        assertFalse(filters.amountOnly)
        assertNull(filters.minAmount)
        assertNull(filters.maxAmount)
    }

    @Test
    fun invertedMinMaxBounds_showsInlineErrorDisablesApplyAndDispatchesOnceWhenValid() {
        var filters by mutableStateOf(SearchFilterCriteria())
        var dispatchCount = 0
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
            onAmountRangeDispatched = { dispatchCount++ },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextInput("1000")
        composeRule.onNodeWithTag("search_filter_amount_max_input").performScrollTo().performTextInput("5")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("search_filter_amount_range_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Min amount must be less than or equal to max amount.", substring = true)
        composeRule.onNodeWithTag("search_filter_amount_apply").performScrollTo().assertIsNotEnabled()
        assertEquals(0, dispatchCount)
        assertNull(filters.minAmount)
        assertNull(filters.maxAmount)

        composeRule.onNodeWithTag("search_filter_amount_max_input").performScrollTo().performTextInput("000")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("search_filter_amount_range_error").assertDoesNotExist()
        composeRule
            .onNodeWithTag("search_filter_amount_apply")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, dispatchCount)
        assertEquals(1000.0, filters.minAmount)
        assertEquals(5000.0, filters.maxAmount)
    }

    @Test
    fun invalidNegativeAmountInput_displaysValidationErrorWithoutSettingNegativeBound() {
        var filters by mutableStateOf(SearchFilterCriteria())
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextInput("-50")
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Enter a valid non-negative number.").assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_amount_apply").performScrollTo().assertIsNotEnabled()
        assertNull(filters.minAmount)
        assertNull(filters.maxAmount)
    }

    @Test
    @Config(sdk = [34], qualifiers = "de-rDE-w390dp-h844dp-xxhdpi")
    fun commaDecimalLocale_acceptsCommaDecimalAndRejectsMalformedInput() {
        Locale.setDefault(Locale.GERMANY)
        var filters by mutableStateOf(SearchFilterCriteria())
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextInput("12,50")
        composeRule.onNodeWithTag("search_filter_amount_max_input").performScrollTo().performTextInput("45,00")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("search_filter_amount_apply")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(12.5, filters.minAmount)
        assertEquals(45.0, filters.maxAmount)

        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextInput(",0")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Enter a valid non-negative number.").assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_amount_apply").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun selectingCurrencyChip_updatesActiveFilterChipAndClearsCleanly() {
        var filters by mutableStateOf(SearchFilterCriteria())
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_amount_currency_usd").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextInput("0")
        composeRule.onNodeWithTag("search_filter_amount_max_input").performScrollTo().performTextInput("50")
        composeRule
            .onNodeWithTag("search_filter_amount_apply")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.onNodeWithTag("search_sheet_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals("USD", filters.currencyCode)
        assertEquals(0.0, filters.minAmount)
        assertEquals(50.0, filters.maxAmount)
        composeRule
            .onNodeWithTag("search_active_filter_amounts")
            .assertIsDisplayed()
            .assertTextContains("Amounts (USD): 0 – 50", substring = true)

        composeRule.onNodeWithTag("search_active_filter_amounts").performClick()
        composeRule.waitForIdle()
        assertNull(filters.currencyCode)
        assertNull(filters.minAmount)
        assertNull(filters.maxAmount)
    }

    @Test
    fun currencyChips_exposeSelectableGroupAndRadioButtonSemanticsAcrossAllOptions() {
        var filters by mutableStateOf(SearchFilterCriteria())
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()

        val hasSelectableGroup = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        val hasRadioRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        composeRule
            .onNodeWithTag("search_filter_amount_currency_group")
            .performScrollTo()
            .assert(hasSelectableGroup)

        val options =
            listOf(
                "search_filter_amount_currency_any" to null,
                "search_filter_amount_currency_inr" to "INR",
                "search_filter_amount_currency_usd" to "USD",
                "search_filter_amount_currency_eur" to "EUR",
                "search_filter_amount_currency_gbp" to "GBP",
            )
        for ((tag, _) in options) {
            composeRule.onNodeWithTag(tag).performScrollTo().assert(hasRadioRole)
        }
        composeRule.onNodeWithTag("search_filter_amount_currency_any").assertIsSelected()

        for ((selectedTag, expectedCode) in options.drop(1) + options.first()) {
            composeRule.onNodeWithTag(selectedTag).performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(expectedCode, filters.currencyCode)
            for ((tag, _) in options) {
                val node = composeRule.onNodeWithTag(tag)
                if (tag == selectedTag) {
                    node.assertIsSelected()
                } else {
                    node.assertIsNotSelected()
                }
            }
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi")
    fun narrowViewport_stacksMinAndMaxInputsVerticallyAtFullWidth() {
        var filters by mutableStateOf(SearchFilterCriteria())
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        val minNode = composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().assertIsDisplayed()
        val maxNode = composeRule.onNodeWithTag("search_filter_amount_max_input").performScrollTo().assertIsDisplayed()

        val minBounds = minNode.getUnclippedBoundsInRoot()
        val maxBounds = maxNode.getUnclippedBoundsInRoot()
        assertTrue("Expected Min input above Max input on 320dp viewport", minBounds.bottom <= maxBounds.top)
        assertEquals(minBounds.left, maxBounds.left)
        assertEquals(minBounds.right, maxBounds.right)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w480dp-h844dp-xxhdpi")
    fun largeFontScale_2x_stacksMinAndMaxInputsVerticallyWithoutClipping() {
        RuntimeEnvironment.setFontScale(2.0f)
        var filters by mutableStateOf(SearchFilterCriteria())
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
            fontScaleOverride = 2.0f,
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        val minNode = composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().assertIsDisplayed()
        val maxNode = composeRule.onNodeWithTag("search_filter_amount_max_input").performScrollTo().assertIsDisplayed()

        val minBounds = minNode.getUnclippedBoundsInRoot()
        val maxBounds = maxNode.getUnclippedBoundsInRoot()
        assertTrue("Expected Min input above Max input at 2.0f font scale", minBounds.bottom <= maxBounds.top)
        assertEquals(minBounds.left, maxBounds.left)
        assertEquals(minBounds.right, maxBounds.right)

        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextInput("-50")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Enter a valid non-negative number.").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w480dp-h844dp-xxhdpi")
    fun wideViewport_normalFontScale_placesMinAndMaxInputsSideBySide() {
        var filters by mutableStateOf(SearchFilterCriteria())
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        val minNode = composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().assertIsDisplayed()
        val maxNode = composeRule.onNodeWithTag("search_filter_amount_max_input").performScrollTo().assertIsDisplayed()

        val minBounds = minNode.getUnclippedBoundsInRoot()
        val maxBounds = maxNode.getUnclippedBoundsInRoot()
        assertTrue("Expected Min input to the left of Max input on wide viewport", minBounds.right <= maxBounds.left)
        assertEquals(minBounds.top, maxBounds.top)
    }

    @Test
    fun tappingDone_withUnappliedValidBounds_autoCommitsAndClosesSheet() {
        var filters by mutableStateOf(SearchFilterCriteria())
        var dispatchCount = 0
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
            onAmountRangeDispatched = { dispatchCount++ },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextInput("1200")
        composeRule.onNodeWithTag("search_filter_amount_max_input").performScrollTo().performTextInput("1500")
        composeRule.waitForIdle()

        assertEquals(0, dispatchCount)

        composeRule.onNodeWithTag("search_sheet_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(1, dispatchCount)
        assertEquals(1200.0, filters.minAmount)
        assertEquals(1500.0, filters.maxAmount)
        composeRule.onNodeWithTag("offline_search_filters_sheet").assertDoesNotExist()
        composeRule
            .onNodeWithTag("search_active_filter_amounts")
            .assertIsDisplayed()
            .assertTextContains("Amounts: 1,200 – 1,500", substring = true)
    }

    @Test
    fun tappingDone_withInvertedOrMalformedBounds_blocksDismissalAndShowsError() {
        var filters by mutableStateOf(SearchFilterCriteria())
        var dispatchCount = 0
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
            onAmountRangeDispatched = { dispatchCount++ },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextInput("1000")
        composeRule.onNodeWithTag("search_filter_amount_max_input").performScrollTo().performTextInput("5")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("search_sheet_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(0, dispatchCount)
        assertNull(filters.minAmount)
        assertNull(filters.maxAmount)
        composeRule.onNodeWithTag("offline_search_filters_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("search_filter_amount_range_error").assertIsDisplayed()

        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextInput("-50")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("search_sheet_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(0, dispatchCount)
        assertNull(filters.minAmount)
        assertNull(filters.maxAmount)
        composeRule.onNodeWithTag("offline_search_filters_sheet").assertIsDisplayed()
        composeRule.onNodeWithText("Enter a valid non-negative number.").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun dismissingSheetViaBackOrEscape_autoCommitsValidDraftAndDiscardsInvalidDraft() {
        var filters by mutableStateOf(SearchFilterCriteria())
        var dispatchCount = 0
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
            onAmountRangeDispatched = { dispatchCount++ },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextInput("250")
        composeRule.onNodeWithTag("search_filter_amount_max_input").performScrollTo().performTextInput("750")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("offline_search_filters_sheet").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()

        assertEquals(1, dispatchCount)
        assertEquals(250.0, filters.minAmount)
        assertEquals(750.0, filters.maxAmount)
        composeRule.onNodeWithTag("offline_search_filters_sheet").assertDoesNotExist()

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextInput("-50")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("offline_search_filters_sheet").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()

        assertEquals(1, dispatchCount)
        assertEquals(250.0, filters.minAmount)
        assertEquals(750.0, filters.maxAmount)
        composeRule.onNodeWithTag("offline_search_filters_sheet").assertDoesNotExist()
    }

    @Test
    fun imeNextMovesFocusToMaxAndImeDoneCommitsOnlyValidBounds() {
        var filters by mutableStateOf(SearchFilterCriteria())
        var dispatchCount = 0
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
            onAmountRangeDispatched = { dispatchCount++ },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performTextInput("1200")
        composeRule.onNodeWithTag("search_filter_amount_min_input").performImeAction()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("search_filter_amount_max_input").assertIsFocused()

        composeRule.onNodeWithTag("search_filter_amount_max_input").performTextInput("1500")
        composeRule.onNodeWithTag("search_filter_amount_max_input").performImeAction()
        composeRule.waitForIdle()

        assertEquals(1, dispatchCount)
        assertEquals(1200.0, filters.minAmount)
        assertEquals(1500.0, filters.maxAmount)
        composeRule.onNodeWithTag("search_filter_amount_max_input").assertIsNotFocused()
        composeRule.onNodeWithTag("search_filter_amount_apply").performScrollTo().assertIsNotEnabled()

        composeRule.onNodeWithTag("search_filter_amount_max_input").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_filter_amount_max_input").performTextClearance()
        composeRule.onNodeWithTag("search_filter_amount_max_input").performTextInput("100")
        composeRule.onNodeWithTag("search_filter_amount_max_input").performImeAction()
        composeRule.waitForIdle()

        assertEquals(1, dispatchCount)
        assertEquals(1200.0, filters.minAmount)
        assertEquals(1500.0, filters.maxAmount)
        composeRule.onNodeWithTag("search_filter_amount_range_error").performScrollTo().assertIsDisplayed()
    }

    private fun renderSearchTabWithAmountState(
        filtersProvider: () -> SearchFilterCriteria,
        onUpdateFilters: (SearchFilterCriteria) -> Unit,
        onAmountRangeDispatched: (() -> Unit)? = null,
        fontScaleOverride: Float? = null,
    ) {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            val effectiveDensity =
                if (fontScaleOverride != null) {
                    Density(density = baseDensity.density, fontScale = fontScaleOverride)
                } else {
                    baseDensity
                }
            CompositionLocalProvider(LocalDensity provides effectiveDensity) {
                MySmsTheme {
                    val current = filtersProvider()
                    OfflineSearchTab(
                        results = emptyList(),
                        query = "",
                        onQueryChange = {},
                        onOpenConversation = {},
                        filters = current,
                        onToggleAmountOnly = {
                            val active = current.hasAmountFilter
                            onUpdateFilters(
                                if (active) {
                                    current.copy(
                                        amountOnly = false,
                                        minAmount = null,
                                        maxAmount = null,
                                        currencyCode = null,
                                    )
                                } else {
                                    current.copy(amountOnly = true)
                                },
                            )
                        },
                        onSetAmountRange = { minAmount, maxAmount ->
                            onAmountRangeDispatched?.invoke()
                            val (normMin, normMax) = normalizeAmountBounds(minAmount, maxAmount)
                            onUpdateFilters(current.copy(minAmount = normMin, maxAmount = normMax))
                        },
                        onSetAmountCurrency = { currencyCode ->
                            onUpdateFilters(current.copy(currencyCode = normalizeAmountCurrencyCode(currencyCode)))
                        },
                        onClearAmountFilter = {
                            onUpdateFilters(
                                current.copy(
                                    amountOnly = false,
                                    minAmount = null,
                                    maxAmount = null,
                                    currencyCode = null,
                                ),
                            )
                        },
                        onClearFilters = { onUpdateFilters(SearchFilterCriteria()) },
                    )
                }
            }
        }
    }
}
