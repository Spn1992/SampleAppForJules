package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
    fun enteringCustomMinMax_updatesActiveRangeChipAndClearsBothAmountOnlyAndBounds() {
        var filters by mutableStateOf(SearchFilterCriteria(amountOnly = true))
        renderSearchTabWithAmountState(
            filtersProvider = { filters },
            onUpdateFilters = { filters = it },
        )

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_filter_amount_min_input").performScrollTo().performTextInput("1200")
        composeRule.onNodeWithTag("search_filter_amount_max_input").performScrollTo().performTextInput("1500")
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
        assertNull(filters.minAmount)
        assertNull(filters.maxAmount)
    }

    private fun renderSearchTabWithAmountState(
        filtersProvider: () -> SearchFilterCriteria,
        onUpdateFilters: (SearchFilterCriteria) -> Unit,
    ) {
        composeRule.setContent {
            MySmsTheme {
                val current = filtersProvider()
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = current,
                    onToggleAmountOnly = {
                        val active = current.amountOnly || current.hasAmountRange
                        onUpdateFilters(
                            if (active) {
                                current.copy(amountOnly = false, minAmount = null, maxAmount = null)
                            } else {
                                current.copy(amountOnly = true)
                            },
                        )
                    },
                    onSetAmountRange = { minAmount, maxAmount ->
                        val (normMin, normMax) = normalizeAmountBounds(minAmount, maxAmount)
                        onUpdateFilters(current.copy(minAmount = normMin, maxAmount = normMax))
                    },
                    onClearAmountFilter = {
                        onUpdateFilters(current.copy(amountOnly = false, minAmount = null, maxAmount = null))
                    },
                    onClearFilters = { onUpdateFilters(SearchFilterCriteria()) },
                )
            }
        }
    }
}
