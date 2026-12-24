package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.ExportDateRangePreset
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
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class ExportDateRangePickerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun presetChipsUpdateFilterAndCustomChipOpensDateRangeDialog() {
        val fixedNow = 1_770_000_000_000L
        var filter by mutableStateOf(ExportDateRangeFilter.allMessages())

        composeRule.setContent {
            MySmsTheme {
                ExportDateRangeSelector(
                    selectedFilter = filter,
                    onFilterChange = { filter = it },
                    nowEpochMsProvider = { fixedNow },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}all_messages")
            .assertIsDisplayed()
            .assertIsSelected()

        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}last_30_days")
            .performClick()
        composeRule.waitForIdle()
        assertEquals(ExportDateRangePreset.LAST_30_DAYS, filter.preset)
        assertEquals(fixedNow - ExportDateRangeFilter.DAYS_30_MS, filter.startEpochMs)
        assertNull(filter.endEpochMs)

        composeRule
            .onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}custom")
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_DIALOG)
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_ALL_BTN)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(ExportDateRangePreset.ALL_MESSAGES, filter.preset)
        assertNull(filter.startEpochMs)
        assertNull(filter.endEpochMs)
    }

    @Test
    fun exportCustomDateRangeDialog_rendersAccessibleBoundChips_andSupportsClearingBounds() {
        val mar1Start = utcStartOfDay(2026, 3, 1)
        val mar31End = utcEndOfDay(2026, 3, 31)
        var appliedRange: Pair<Long?, Long?>? = null

        composeRule.setContent {
            MySmsTheme {
                ExportCustomDateRangeDialog(
                    initialStartEpochMs = mar1Start,
                    initialEndEpochMs = mar31End,
                    onDismiss = {},
                    onApply = { start, end -> appliedRange = start to end },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_START_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_END_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_APPLY_BTN)
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(mar1Start, appliedRange?.first)
        assertNull(appliedRange?.second)
    }

    @Test
    fun exportCustomDateRangeDialog_invertedBounds_disablesApplyAndShowsAssertiveError() {
        val mar31Start = utcStartOfDay(2026, 3, 31)
        val mar1End = utcEndOfDay(2026, 3, 1)

        composeRule.setContent {
            MySmsTheme {
                ExportCustomDateRangeDialog(
                    initialStartEpochMs = mar31Start,
                    initialEndEpochMs = mar1End,
                    onDismiss = {},
                    onApply = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_APPLY_BTN)
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_ERROR_TEXT)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
    }

    private fun utcStartOfDay(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()

    private fun utcEndOfDay(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .plusDays(1)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli() - 1L
}
