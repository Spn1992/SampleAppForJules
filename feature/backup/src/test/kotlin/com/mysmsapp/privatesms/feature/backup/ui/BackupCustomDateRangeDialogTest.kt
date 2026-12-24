package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateRangeHelper
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateRangeValidation
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class BackupCustomDateRangeDialogTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun helper_validate_computesUtcStartAndEndOfDayBoundaries_andRejectsInvalidRanges() {
        val mar1Start = utcStartOfDay(2026, 3, 1)
        val mar31Midday = utcStartOfDay(2026, 3, 31) + 12L * 60L * 60L * 1000L
        val mar31End = utcEndOfDay(2026, 3, 31)

        val bounded = CustomDateRangeHelper.validate(mar1Start, mar31Midday, ZoneOffset.UTC)
        assertEquals(CustomDateRangeValidation.Valid(mar1Start, mar31End), bounded)

        val sameDay = CustomDateRangeHelper.validate(mar1Start, mar1Start, ZoneOffset.UTC)
        assertEquals(CustomDateRangeValidation.Valid(mar1Start, utcEndOfDay(2026, 3, 1)), sameDay)

        val startOnly = CustomDateRangeHelper.validate(mar1Start, null, ZoneOffset.UTC)
        assertEquals(CustomDateRangeValidation.Valid(mar1Start, null), startOnly)

        val endOnly = CustomDateRangeHelper.validate(null, mar31Midday, ZoneOffset.UTC)
        assertEquals(CustomDateRangeValidation.Valid(null, mar31End), endOnly)

        assertEquals(
            CustomDateRangeValidation.Inverted,
            CustomDateRangeHelper.validate(mar31Midday, mar1Start, ZoneOffset.UTC),
        )
        assertEquals(
            CustomDateRangeValidation.Empty,
            CustomDateRangeHelper.validate(null, null, ZoneOffset.UTC),
        )
    }

    @Test
    fun dialog_rendersDateRangePicker_andAppliesBoundedRangeWithLocalBoundaries() {
        val zoneId = ZoneId.systemDefault()
        val mar1Start = localStartOfDay(2026, 3, 1, zoneId)
        val mar31End = localEndOfDay(2026, 3, 31, zoneId)
        var appliedRange: Pair<Long?, Long?>? = null

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupCustomDateRangeDialog(
                    initialStartEpochMs = mar1Start,
                    initialEndEpochMs = mar31End,
                    onDismiss = {},
                    onApply = { start, end -> appliedRange = start to end },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_RANGE_PICKER).assertIsDisplayed()
        composeRule
            .onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_START_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_END_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_ALL_TIME_BTN)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_CANCEL_BTN)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_APPLY_BTN)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(mar1Start to mar31End, appliedRange)
    }

    @Test
    fun dialog_clearingEndChip_appliesStartOnlyOpenEndedRange() {
        val zoneId = ZoneId.systemDefault()
        val jan1Start = localStartOfDay(2026, 1, 1, zoneId)
        val mar31End = localEndOfDay(2026, 3, 31, zoneId)
        var appliedRange: Pair<Long?, Long?>? = null

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupCustomDateRangeDialog(
                    initialStartEpochMs = jan1Start,
                    initialEndEpochMs = mar31End,
                    onDismiss = {},
                    onApply = { start, end -> appliedRange = start to end },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_END_CHIP).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("End: Any", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_APPLY_BTN).assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(jan1Start, appliedRange?.first)
        assertNull(appliedRange?.second)
    }

    @Test
    fun dialog_clearingStartChip_appliesEndOnlyOpenEndedRange() {
        val zoneId = ZoneId.systemDefault()
        val mar1Start = localStartOfDay(2026, 3, 1, zoneId)
        val mar31End = localEndOfDay(2026, 3, 31, zoneId)
        var appliedRange: Pair<Long?, Long?>? = null

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupCustomDateRangeDialog(
                    initialStartEpochMs = mar1Start,
                    initialEndEpochMs = mar31End,
                    onDismiss = {},
                    onApply = { start, end -> appliedRange = start to end },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_START_CHIP).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Start: Any", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_APPLY_BTN).assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertNull(appliedRange?.first)
        assertEquals(mar31End, appliedRange?.second)
    }

    @Test
    fun dialog_bothBoundsBlank_disablesApply_andAllTimeActionRoutesToAllTime() {
        var applyCalled = false
        var appliedBounds: Pair<Long?, Long?>? = null

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupCustomDateRangeDialog(
                    initialStartEpochMs = null,
                    initialEndEpochMs = null,
                    onDismiss = {},
                    onApply = { start, end ->
                        applyCalled = true
                        appliedBounds = start to end
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_APPLY_BTN).assertIsNotEnabled()
        composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_HELPER_TEXT).assertIsDisplayed()
        assertFalse(applyCalled)

        composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_ALL_TIME_BTN).performClick()
        composeRule.waitForIdle()

        assertTrue(applyCalled)
        assertEquals(null to null, appliedBounds)
    }

    @Test
    fun dialog_invertedBounds_disablesApply_andAnnouncesAssertiveError() {
        val zoneId = ZoneId.systemDefault()
        val mar31Start = localStartOfDay(2026, 3, 31, zoneId)
        val mar1End = localEndOfDay(2026, 3, 1, zoneId)
        var applyCalled = false

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupCustomDateRangeDialog(
                    initialStartEpochMs = mar31Start,
                    initialEndEpochMs = mar1End,
                    onDismiss = {},
                    onApply = { _, _ -> applyCalled = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_APPLY_BTN).assertIsNotEnabled()
        composeRule
            .onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_ERROR_TEXT)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        assertFalse(applyCalled)
    }

    @Test
    fun dialog_reopeningInAsiaKolkata_preservesSelectedCalendarDayWithoutBackwardShift() {
        val originalTimeZone = TimeZone.getDefault()
        val kolkata = ZoneId.of("Asia/Kolkata")
        TimeZone.setDefault(TimeZone.getTimeZone(kolkata))
        try {
            val mar15Start = localStartOfDay(2026, 3, 15, kolkata)
            val mar15End = localEndOfDay(2026, 3, 15, kolkata)
            var appliedRange: Pair<Long?, Long?>? = null

            composeRule.setContent {
                MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                    BackupCustomDateRangeDialog(
                        initialStartEpochMs = mar15Start,
                        initialEndEpochMs = mar15End,
                        onDismiss = {},
                        onApply = { start, end -> appliedRange = start to end },
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("Start: Mar 15, 2026", substring = true).assertIsDisplayed()
            composeRule.onNodeWithText("End: Mar 15, 2026", substring = true).assertIsDisplayed()
            composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_APPLY_BTN).assertIsEnabled().performClick()
            composeRule.waitForIdle()

            assertEquals(mar15Start to mar15End, appliedRange)
        } finally {
            TimeZone.setDefault(originalTimeZone)
        }
    }

    @Test
    fun dialog_reopeningInAmericaLosAngeles_preservesSelectedCalendarDayAcrossDst() {
        val originalTimeZone = TimeZone.getDefault()
        val losAngeles = ZoneId.of("America/Los_Angeles")
        TimeZone.setDefault(TimeZone.getTimeZone(losAngeles))
        try {
            val mar8Start = localStartOfDay(2026, 3, 8, losAngeles)
            val mar8End = localEndOfDay(2026, 3, 8, losAngeles)
            var appliedRange: Pair<Long?, Long?>? = null

            composeRule.setContent {
                MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                    BackupCustomDateRangeDialog(
                        initialStartEpochMs = mar8Start,
                        initialEndEpochMs = mar8End,
                        onDismiss = {},
                        onApply = { start, end -> appliedRange = start to end },
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("Start: Mar 8, 2026", substring = true).assertIsDisplayed()
            composeRule.onNodeWithText("End: Mar 8, 2026", substring = true).assertIsDisplayed()
            composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_APPLY_BTN).assertIsEnabled().performClick()
            composeRule.waitForIdle()

            assertEquals(mar8Start to mar8End, appliedRange)
            assertEquals(23L * 60L * 60L * 1000L, appliedRange!!.second!! - appliedRange!!.first!! + 1L)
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
