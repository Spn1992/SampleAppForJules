package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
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
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone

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
        val zoneId = ZoneId.systemDefault()
        val mar1Start = localStartOfDay(2026, 3, 1, zoneId)
        val mar31End = localEndOfDay(2026, 3, 31, zoneId)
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
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_END_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_END_CHIP)
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))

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
        val zoneId = ZoneId.systemDefault()
        val mar31Start = localStartOfDay(2026, 3, 31, zoneId)
        val mar1End = localEndOfDay(2026, 3, 1, zoneId)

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

    @Test
    fun customDateRangeHelper_roundTripsLocalBoundsInPositiveNegativeAndDstTimeZones() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val losAngeles = ZoneId.of("America/Los_Angeles")

        val mar15PickerUtc = utcStartOfDay(2026, 3, 15)
        val kolkataValid =
            CustomDateRangeHelper.validate(mar15PickerUtc, mar15PickerUtc, kolkata) as CustomDateRangeValidation.Valid
        assertEquals(localStartOfDay(2026, 3, 15, kolkata), kolkataValid.startEpochMs)
        assertEquals(localEndOfDay(2026, 3, 15, kolkata), kolkataValid.endEpochMs)

        // Reopening in Asia/Kolkata must preserve Mar 15 instead of shifting backward to Mar 14.
        val kolkataReopen =
            CustomDateRangeHelper.resolveInitialState(kolkataValid.startEpochMs, kolkataValid.endEpochMs, kolkata)
        assertEquals(mar15PickerUtc, kolkataReopen.pickerStartDayUtcMs)
        assertEquals(mar15PickerUtc, kolkataReopen.pickerEndDayUtcMs)
        assertNull(kolkataReopen.detachedEndDayUtcMs)

        val laValid =
            CustomDateRangeHelper.validate(mar15PickerUtc, mar15PickerUtc, losAngeles) as CustomDateRangeValidation.Valid
        assertEquals(localStartOfDay(2026, 3, 15, losAngeles), laValid.startEpochMs)
        assertEquals(localEndOfDay(2026, 3, 15, losAngeles), laValid.endEpochMs)

        // Reopening in America/Los_Angeles must preserve Mar 15 instead of shifting forward to Mar 16.
        val laReopen =
            CustomDateRangeHelper.resolveInitialState(laValid.startEpochMs, laValid.endEpochMs, losAngeles)
        assertEquals(mar15PickerUtc, laReopen.pickerStartDayUtcMs)
        assertEquals(mar15PickerUtc, laReopen.pickerEndDayUtcMs)

        // DST transitions: 23-hour spring-forward (2026-03-08) and 25-hour fall-back (2026-11-01).
        val springUtc = utcStartOfDay(2026, 3, 8)
        val springValid =
            CustomDateRangeHelper.validate(springUtc, springUtc, losAngeles) as CustomDateRangeValidation.Valid
        assertEquals(23L * 60L * 60L * 1000L, springValid.endEpochMs!! - springValid.startEpochMs!! + 1L)

        val fallUtc = utcStartOfDay(2026, 11, 1)
        val fallValid =
            CustomDateRangeHelper.validate(fallUtc, fallUtc, losAngeles) as CustomDateRangeValidation.Valid
        assertEquals(25L * 60L * 60L * 1000L, fallValid.endEpochMs!! - fallValid.startEpochMs!! + 1L)
    }

    @Test
    fun exportDateRangeSelector_formatsCustomSummaryInLocalZoneAndReopensWithoutDayShift() {
        val originalTimeZone = TimeZone.getDefault()
        val kolkata = ZoneId.of("Asia/Kolkata")
        TimeZone.setDefault(TimeZone.getTimeZone(kolkata))
        try {
            val mar15Start = localStartOfDay(2026, 3, 15, kolkata)
            val mar15End = localEndOfDay(2026, 3, 15, kolkata)
            var filter by mutableStateOf(ExportDateRangeFilter.custom(mar15Start, mar15End))

            composeRule.setContent {
                MySmsTheme {
                    ExportDateRangeSelector(
                        selectedFilter = filter,
                        onFilterChange = { filter = it },
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_SUMMARY)
                .assertIsDisplayed()
                .assertTextContains("Mar 15, 2026", substring = true)

            composeRule
                .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_EDIT_BTN)
                .performClick()
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_APPLY_BTN)
                .assertIsEnabled()
                .performClick()
            composeRule.waitForIdle()

            assertEquals(mar15Start, filter.startEpochMs)
            assertEquals(mar15End, filter.endEpochMs)
        } finally {
            TimeZone.setDefault(originalTimeZone)
        }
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

    private fun localStartOfDay(
        year: Int,
        month: Int,
        day: Int,
        zoneId: ZoneId,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atStartOfDay(zoneId)
            .toInstant()
            .toEpochMilli()

    private fun localEndOfDay(
        year: Int,
        month: Int,
        day: Int,
        zoneId: ZoneId,
    ): Long =
        LocalDate
            .of(year, month, day)
            .plusDays(1)
            .atStartOfDay(zoneId)
            .toInstant()
            .toEpochMilli() - 1L
}
