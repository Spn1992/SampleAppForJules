package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScheduleSendPresetResolverTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun resolvePresets_beforeCutoff_returnsLaterTodayAndTomorrowMorning() {
        val zone = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 8, 20, 15, 0, 0, 0, zone).toInstant().toEpochMilli()

        val presets =
            ScheduleSendPresetResolver.resolvePresets(
                nowEpochMillis = now,
                zoneId = zone,
                locale = Locale.US,
                is24Hour = false,
            )

        assertEquals(2, presets.size)
        val laterToday = presets[0]
        assertEquals(ScheduleSendPreset.LATER_TODAY, laterToday.preset)
        assertEquals(R.string.schedule_send_preset_later_today, laterToday.labelRes)
        assertEquals("6:00 PM", laterToday.formattedTime)
        assertFalse(laterToday.isRolledOver)
        assertEquals(
            ZonedDateTime.of(2026, 8, 20, 18, 0, 0, 0, zone).toInstant().toEpochMilli(),
            laterToday.epochMillis,
        )

        val tomorrowMorning = presets[1]
        assertEquals(ScheduleSendPreset.TOMORROW_MORNING, tomorrowMorning.preset)
        assertEquals(R.string.schedule_send_preset_tomorrow_morning, tomorrowMorning.labelRes)
        assertEquals("8:00 AM", tomorrowMorning.formattedTime)
        assertFalse(tomorrowMorning.isRolledOver)
        assertEquals(
            ZonedDateTime.of(2026, 8, 21, 8, 0, 0, 0, zone).toInstant().toEpochMilli(),
            tomorrowMorning.epochMillis,
        )
    }

    @Test
    fun resolvePresets_atExactCutoffAndPostCutoff_rollsLaterTodayToTomorrowEvening() {
        val zone = ZoneId.of("UTC")
        val exactCutoff = ZonedDateTime.of(2026, 8, 20, 17, 59, 0, 0, zone).toInstant().toEpochMilli()
        val postCutoff = ZonedDateTime.of(2026, 8, 20, 20, 15, 0, 0, zone).toInstant().toEpochMilli()
        val expectedTomorrowEvening = ZonedDateTime.of(2026, 8, 21, 18, 0, 0, 0, zone).toInstant().toEpochMilli()

        listOf(exactCutoff, postCutoff).forEach { now ->
            val laterToday =
                ScheduleSendPresetResolver.resolvePreset(
                    preset = ScheduleSendPreset.LATER_TODAY,
                    nowEpochMillis = now,
                    zoneId = zone,
                    locale = Locale.US,
                    is24Hour = false,
                )
            assertTrue(laterToday.isRolledOver)
            assertEquals(R.string.schedule_send_preset_tomorrow_evening, laterToday.labelRes)
            assertEquals(expectedTomorrowEvening, laterToday.epochMillis)
        }
    }

    @Test
    fun resolvePresets_respects24HourAndLocaleFormatting() {
        val zone = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 8, 20, 10, 0, 0, 0, zone).toInstant().toEpochMilli()

        val presets24h =
            ScheduleSendPresetResolver.resolvePresets(
                nowEpochMillis = now,
                zoneId = zone,
                locale = Locale.FRANCE,
                is24Hour = true,
            )
        assertEquals("18:00", presets24h[0].formattedTime)
        assertEquals("08:00", presets24h[1].formattedTime)
    }

    @Test
    fun resolvePresets_preservesWallClockAcrossDstBoundaries() {
        val nyZone = ZoneId.of("America/New_York")
        val preSpringForward = ZonedDateTime.of(2026, 3, 7, 20, 0, 0, 0, nyZone).toInstant().toEpochMilli()
        val springPresets =
            ScheduleSendPresetResolver.resolvePresets(
                nowEpochMillis = preSpringForward,
                zoneId = nyZone,
                locale = Locale.US,
                is24Hour = false,
            )
        val springEveningZdt = Instant.ofEpochMilli(springPresets[0].epochMillis).atZone(nyZone)
        val springMorningZdt = Instant.ofEpochMilli(springPresets[1].epochMillis).atZone(nyZone)
        assertEquals(18, springEveningZdt.hour)
        assertEquals(0, springEveningZdt.minute)
        assertEquals(8, springMorningZdt.hour)
        assertEquals(0, springMorningZdt.minute)

        val preFallBack = ZonedDateTime.of(2026, 10, 31, 20, 0, 0, 0, nyZone).toInstant().toEpochMilli()
        val fallPresets =
            ScheduleSendPresetResolver.resolvePresets(
                nowEpochMillis = preFallBack,
                zoneId = nyZone,
                locale = Locale.US,
                is24Hour = false,
            )
        val fallMorningZdt = Instant.ofEpochMilli(fallPresets[1].epochMillis).atZone(nyZone)
        assertEquals(8, fallMorningZdt.hour)
        assertEquals(0, fallMorningZdt.minute)
    }

    @Test
    fun scheduleSendBottomSheet_postCutoffShowsTomorrowEveningLabelInsteadOfLaterToday() {
        val postCutoff =
            ZonedDateTime.of(2026, 8, 20, 20, 15, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
        composeRule.setContent {
            MySmsTheme {
                ScheduleSendBottomSheet(
                    selectedPreset = ScheduleSendPreset.TOMORROW_MORNING,
                    customScheduledEpochMillis = null,
                    simAndPartSummary = "SIM 1 · 1 SMS",
                    canScheduleExactAlarms = true,
                    onSelectPreset = {},
                    onAdjustCustomSchedule = { _, _ -> },
                    onConfirmClick = {},
                    onCancelClick = {},
                    nowEpochMillis = postCutoff,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ScheduleSendSheetTestTags.Default.presetLaterToday).assertIsDisplayed()
        composeRule.onNodeWithText("Tomorrow evening", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Later today", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Tomorrow morning", useUnmergedTree = true).assertIsDisplayed()
    }
}
