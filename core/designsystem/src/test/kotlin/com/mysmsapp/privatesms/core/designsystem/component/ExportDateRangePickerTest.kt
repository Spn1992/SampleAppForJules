package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.ExportDateRangePreset
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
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

    @Test
    fun customDateRangeDialogHeadline_reflowsByWidthAndFontScale_andClearsDatesOnClick() {
        var containerWidthDp by mutableStateOf(360.dp)
        var headlineFontScale by mutableStateOf(1.0f)
        var startDayUtcMs by mutableStateOf<Long?>(utcStartOfDay(2026, 3, 15))
        var endDayUtcMs by mutableStateOf<Long?>(utcStartOfDay(2026, 3, 31))

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = headlineFontScale),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(containerWidthDp).testTag("headline_container")) {
                        CustomDateRangeDialogHeadline(
                            startDayUtcMs = startDayUtcMs,
                            endDayUtcMs = endDayUtcMs,
                            validation = CustomDateRangeValidation.Valid(startDayUtcMs, endDayUtcMs),
                            locale = Locale.US,
                            copy = testDialogCopy(),
                            tags = testDialogTags(),
                            onClearStart = { startDayUtcMs = null },
                            onClearEnd = { endDayUtcMs = null },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val startInline = boundsOfTag(ExportDateRangePickerTestTags.CUSTOM_START_CHIP)
        val endInline = boundsOfTag(ExportDateRangePickerTestTags.CUSTOM_END_CHIP)
        composeRule.onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_START_CHIP).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_END_CHIP).assertHeightIsAtLeast(48.dp)
        assertTrue(
            "Expected start and end chips inline at 360.dp / 1.0f fontScale",
            endInline.left >= startInline.right && endInline.top < startInline.bottom,
        )

        containerWidthDp = 320.dp
        composeRule.waitForIdle()
        assertHeadlineChipsStacked(caseLabel = "320.dp width")

        containerWidthDp = 360.dp
        headlineFontScale = 2.0f
        composeRule.waitForIdle()
        assertHeadlineChipsStacked(caseLabel = "2.0f font scale")

        composeRule.onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_START_CHIP).performClick()
        composeRule.onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_END_CHIP).performClick()
        composeRule.waitForIdle()
        assertNull(startDayUtcMs)
        assertNull(endDayUtcMs)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi", fontScale = 2.0f)
    fun exportCustomDateRangeDialog_stackedAtLargeFontScale_keepsPickerAndFooterReachable() {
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

        assertStackedDialogLayout(caseLabel = "2.0f font scale")

        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_START_CHIP)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_START_CHIP)
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))

        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_APPLY_BTN)
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertNull(appliedRange?.first)
        assertEquals(mar31End, appliedRange?.second)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
    fun exportCustomDateRangeDialog_stackedAt320dpWidth_keepsPickerAndFooterReachable() {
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

        assertStackedDialogLayout(caseLabel = "320.dp width")

        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_END_CHIP)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_END_CHIP)
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))

        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_APPLY_BTN)
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(mar1Start, appliedRange?.first)
        assertNull(appliedRange?.second)
    }

    private fun assertHeadlineChipsStacked(caseLabel: String) {
        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_START_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_END_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        val containerBounds = boundsOfTag("headline_container")
        val startBounds = boundsOfTag(ExportDateRangePickerTestTags.CUSTOM_START_CHIP)
        val endBounds = boundsOfTag(ExportDateRangePickerTestTags.CUSTOM_END_CHIP)
        assertTrue(
            "Expected start chip stacked above end chip at $caseLabel",
            endBounds.top >= startBounds.bottom,
        )
        assertTrue(
            "Expected no horizontal overflow at $caseLabel",
            startBounds.right <= containerBounds.right + 1f && endBounds.right <= containerBounds.right + 1f,
        )
    }

    private fun assertStackedDialogLayout(caseLabel: String) {
        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_START_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_END_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        val dialogBounds = boundsOfTag(ExportDateRangePickerTestTags.CUSTOM_DIALOG)
        val startBounds = boundsOfTag(ExportDateRangePickerTestTags.CUSTOM_START_CHIP)
        val endBounds = boundsOfTag(ExportDateRangePickerTestTags.CUSTOM_END_CHIP)
        assertTrue(
            "Expected start chip stacked above end chip at $caseLabel: " +
                "dialog=$dialogBounds start=$startBounds end=$endBounds",
            endBounds.top >= startBounds.bottom,
        )
        assertTrue(
            "Expected start chip within dialog bounds at $caseLabel",
            startBounds.left >= dialogBounds.left - 1f && startBounds.right <= dialogBounds.right + 1f,
        )
        assertTrue(
            "Expected end chip within dialog bounds at $caseLabel",
            endBounds.left >= dialogBounds.left - 1f && endBounds.right <= dialogBounds.right + 1f,
        )

        composeRule
            .onNodeWithTag(ExportDateRangePickerTestTags.CUSTOM_PICKER)
            .assertIsDisplayed()
        val pickerBounds = boundsOfTag(ExportDateRangePickerTestTags.CUSTOM_PICKER)
        assertTrue("Expected calendar picker to have non-zero height at $caseLabel", pickerBounds.height > 0f)
        assertTrue(
            "Expected calendar picker not clipped past dialog bottom at $caseLabel",
            pickerBounds.bottom <= dialogBounds.bottom + 1f,
        )

        listOf(
            ExportDateRangePickerTestTags.CUSTOM_ALL_BTN,
            ExportDateRangePickerTestTags.CUSTOM_CANCEL_BTN,
            ExportDateRangePickerTestTags.CUSTOM_APPLY_BTN,
        ).forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            val buttonBounds = boundsOfTag(tag)
            assertTrue(
                "Expected footer button $tag within dialog bounds at $caseLabel",
                buttonBounds.right <= dialogBounds.right + 1f && buttonBounds.bottom <= dialogBounds.bottom + 1f,
            )
        }
    }

    private fun testDialogTags(): CustomDateRangeDialogTags =
        CustomDateRangeDialogTags(
            dialogTag = ExportDateRangePickerTestTags.CUSTOM_DIALOG,
            pickerTag = ExportDateRangePickerTestTags.CUSTOM_PICKER,
            startChipTag = ExportDateRangePickerTestTags.CUSTOM_START_CHIP,
            endChipTag = ExportDateRangePickerTestTags.CUSTOM_END_CHIP,
            errorTextTag = ExportDateRangePickerTestTags.CUSTOM_ERROR_TEXT,
            helperTextTag = ExportDateRangePickerTestTags.CUSTOM_HELPER_TEXT,
            allButtonTag = ExportDateRangePickerTestTags.CUSTOM_ALL_BTN,
            cancelButtonTag = ExportDateRangePickerTestTags.CUSTOM_CANCEL_BTN,
            applyButtonTag = ExportDateRangePickerTestTags.CUSTOM_APPLY_BTN,
        )

    private fun testDialogCopy(): CustomDateRangeDialogCopy =
        CustomDateRangeDialogCopy(
            title = "Custom date range",
            openBoundLabel = "Any",
            startChipFormatRes = R.string.export_date_range_start_chip,
            endChipFormatRes = R.string.export_date_range_end_chip,
            clearStartContentDescription = "Clear start date",
            clearEndContentDescription = "Clear end date",
            invertedErrorText = "Start date must be on or before end date.",
            emptyHintText = "Select a start or end date.",
            validHintText = "Tap a selected date chip to clear it.",
            allButtonLabel = "All",
            cancelButtonLabel = "Cancel",
            applyButtonLabel = "Apply",
        )

    private fun boundsOfTag(tag: String) = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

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
