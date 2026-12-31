package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalProvidableLocaleList
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import androidx.compose.ui.text.intl.LocaleList as ComposeLocaleList

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ScheduleSendBottomSheetUpgradeTest {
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
    fun `ScheduleSendTimeCalculator delegates picker math and supports explicit Locale in formatDateTime`() {
        val utc = ZoneId.of("UTC")
        val baseMillis = ZonedDateTime.of(2026, 2, 11, 18, 30, 0, 0, utc).toInstant().toEpochMilli()

        val initialUtcMillis = ScheduleSendTimeCalculator.toUtcDatePickerInitialMillis(baseMillis, utc)
        assertEquals(
            LocalDate
                .of(2026, 2, 11)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli(),
            initialUtcMillis,
        )

        val pickedDateMillis =
            LocalDate
                .of(2026, 2, 14)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        val combinedDate =
            ScheduleSendTimeCalculator.combinePickedDateUtcMillisWithTime(
                pickedUtcDateMillis = pickedDateMillis,
                baseEpochMillis = baseMillis,
                zoneId = utc,
            )
        assertEquals(
            ZonedDateTime.of(2026, 2, 14, 18, 30, 0, 0, utc).toInstant().toEpochMilli(),
            combinedDate,
        )

        val combinedTime =
            ScheduleSendTimeCalculator.combineDateWithPickedTime(
                baseEpochMillis = baseMillis,
                hour = 9,
                minute = 15,
                zoneId = utc,
            )
        assertEquals(
            ZonedDateTime.of(2026, 2, 11, 9, 15, 0, 0, utc).toInstant().toEpochMilli(),
            combinedTime,
        )

        val usText = ScheduleSendTimeCalculator.formatDateTime(baseMillis, utc, Locale.US)
        val frText = ScheduleSendTimeCalculator.formatDateTime(baseMillis, utc, Locale.FRANCE)
        assertNotEquals(usText, frText)
    }

    @Test
    fun `ScheduleSendModalBottomSheet opens DatePicker and TimePicker modals and updates custom timestamp`() {
        val baseMillis = ZonedDateTime.of(2026, 8, 20, 10, 15, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
        val updatedTimestamps = mutableListOf<Long>()
        val customTags =
            ScheduleSendSheetTestTags(
                customPickDateButton = "compose_pick_date_btn",
                customPickTimeButton = "compose_pick_time_btn",
                datePickerDialog = "compose_date_dialog",
                datePickerConfirmButton = "compose_date_confirm",
                timePickerDialog = "compose_time_dialog",
                timePickerConfirmButton = "compose_time_confirm",
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduleSendModalBottomSheet(
                    selectedPreset = ScheduleSendPreset.CUSTOM,
                    customScheduledEpochMillis = baseMillis,
                    simAndPartSummary = "SIM 1 · 1 SMS",
                    canScheduleExactAlarms = false,
                    onSelectPreset = {},
                    onAdjustCustomSchedule = { _, _ -> },
                    onSetCustomScheduleEpochMillis = { updatedTimestamps += it },
                    onConfirmClick = {},
                    onCancelClick = {},
                    validationError = "Pick a future time",
                    testTags = customTags,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(customTags.validationError)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag(customTags.confirmButton).assertIsNotEnabled()

        composeRule.onNodeWithTag(customTags.customPickDateButton).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(customTags.datePickerDialog).assertIsDisplayed()
        composeRule.onNodeWithTag(customTags.datePickerConfirmButton).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(customTags.customPickTimeButton).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(customTags.timePickerDialog).assertIsDisplayed()
        composeRule.onNodeWithTag(customTags.timePickerConfirmButton).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()

        assertEquals(2, updatedTimestamps.size)
        val confirmedZdt = Instant.ofEpochMilli(updatedTimestamps.last()).atZone(ZoneId.systemDefault())
        assertEquals(10, confirmedZdt.hour)
        assertEquals(15, confirmedZdt.minute)
    }

    @Test
    fun `ScheduleSendBottomSheet stacks Pick Date and Pick Time vertically at 320dp width`() {
        val tags = ScheduleSendSheetTestTags.Default
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(320.dp)) {
                    ScheduleSendBottomSheet(
                        selectedPreset = ScheduleSendPreset.CUSTOM,
                        customScheduledEpochMillis = 1_800_000_000_000L,
                        simAndPartSummary = "SIM 1 · 1 SMS",
                        canScheduleExactAlarms = true,
                        onSelectPreset = {},
                        onAdjustCustomSchedule = { _, _ -> },
                        onSetCustomScheduleEpochMillis = {},
                        onConfirmClick = {},
                        onCancelClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val pickDateBounds = composeRule.onNodeWithTag(tags.customPickDateButton).getUnclippedBoundsInRoot()
        val pickTimeBounds = composeRule.onNodeWithTag(tags.customPickTimeButton).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Pick Time (${pickTimeBounds.top}) to stack below Pick Date (${pickDateBounds.bottom}) at 320dp width",
            pickTimeBounds.top >= pickDateBounds.bottom,
        )
    }

    @Test
    fun `ScheduleSendBottomSheet stacks Pick Date and Pick Time and preset trailingTime at 200 percent fontScale`() {
        val tags = ScheduleSendSheetTestTags.Default
        val preCutoffMillis =
            ZonedDateTime.of(2026, 8, 20, 14, 0, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    ScheduleSendBottomSheet(
                        selectedPreset = ScheduleSendPreset.CUSTOM,
                        customScheduledEpochMillis = 1_800_000_000_000L,
                        simAndPartSummary = "SIM 1 · 1 SMS",
                        canScheduleExactAlarms = true,
                        onSelectPreset = {},
                        onAdjustCustomSchedule = { _, _ -> },
                        onSetCustomScheduleEpochMillis = {},
                        onConfirmClick = {},
                        onCancelClick = {},
                        nowEpochMillis = preCutoffMillis,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val pickDateBounds =
            composeRule
                .onNodeWithTag(tags.customPickDateButton)
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val pickTimeBounds =
            composeRule
                .onNodeWithTag(tags.customPickTimeButton)
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Pick Time to stack below Pick Date at 200% font scale",
            pickTimeBounds.top >= pickDateBounds.bottom,
        )

        val laterTodayNode = composeRule.onNodeWithText("Later today", useUnmergedTree = true)
        val laterTodayTimeNode = composeRule.onNodeWithText("6:00 PM", useUnmergedTree = true)
        assertNotNull(laterTodayNode.fetchSemanticsNode())
        assertTrue(
            "Expected trailingTime to stack below label at >= 1.3f font scale",
            laterTodayTimeNode.getUnclippedBoundsInRoot().top >= laterTodayNode.getUnclippedBoundsInRoot().bottom,
        )
    }

    @Test
    fun `ScheduleSendBottomSheet formats custom schedule summary using LocalLocale and recomposes`() {
        val customMillis = Instant.parse("2026-05-15T14:30:00Z").toEpochMilli()
        val expectedFr = ScheduleSendTimeCalculator.formatDateTime(customMillis, locale = Locale.FRANCE)
        val expectedUs = ScheduleSendTimeCalculator.formatDateTime(customMillis, locale = Locale.US)
        assertNotEquals(expectedFr, expectedUs)

        var localeTag by mutableStateOf("fr-FR")
        composeRule.setContent {
            CompositionLocalProvider(LocalProvidableLocaleList provides ComposeLocaleList(localeTag)) {
                MySmsTheme {
                    ScheduleSendBottomSheet(
                        selectedPreset = ScheduleSendPreset.CUSTOM,
                        customScheduledEpochMillis = customMillis,
                        simAndPartSummary = "SIM 1 · 1 SMS",
                        canScheduleExactAlarms = true,
                        onSelectPreset = {},
                        onAdjustCustomSchedule = { _, _ -> },
                        onSetCustomScheduleEpochMillis = {},
                        onConfirmClick = {},
                        onCancelClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedFr, substring = true, useUnmergedTree = true).assertIsDisplayed()

        composeRule.runOnIdle { localeTag = "en-US" }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedUs, substring = true, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText(expectedFr, substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `ScheduleSendBottomSheet validation error live region merges error text`() {
        val tags = ScheduleSendSheetTestTags.Default
        var errorText by mutableStateOf<String?>("Pick a future time")

        composeRule.setContent {
            MySmsTheme {
                ScheduleSendBottomSheet(
                    selectedPreset = ScheduleSendPreset.CUSTOM,
                    customScheduledEpochMillis = 1_800_000_000_000L,
                    simAndPartSummary = "SIM 1 · 1 SMS",
                    canScheduleExactAlarms = true,
                    onSelectPreset = {},
                    onAdjustCustomSchedule = { _, _ -> },
                    onSetCustomScheduleEpochMillis = {},
                    onConfirmClick = {},
                    onCancelClick = {},
                    validationError = errorText,
                )
            }
        }
        composeRule.waitForIdle()

        val errorNode = composeRule.onNodeWithTag(tags.validationError)
        errorNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertTextEquals("Pick a future time")

        composeRule.runOnIdle { errorText = "Time must be in the future" }
        composeRule.waitForIdle()

        errorNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertTextEquals("Time must be in the future")
    }

    @Test
    fun `ScheduleSendPresetRow exposes radio semantics without redundant selected suffix in contentDescription`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val selectedSuffix = app.getString(R.string.schedule_send_preset_selected_suffix)
        val tags = ScheduleSendSheetTestTags.Default
        val preCutoffMillis =
            ZonedDateTime.of(2026, 8, 20, 14, 0, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
        val customMillis =
            ZonedDateTime.of(2026, 8, 22, 9, 30, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
        var selectedPreset by mutableStateOf(ScheduleSendPreset.LATER_TODAY)

        composeRule.setContent {
            MySmsTheme {
                ScheduleSendBottomSheet(
                    selectedPreset = selectedPreset,
                    customScheduledEpochMillis = customMillis,
                    simAndPartSummary = "SIM 1 · 1 SMS",
                    canScheduleExactAlarms = true,
                    onSelectPreset = { selectedPreset = it },
                    onAdjustCustomSchedule = { _, _ -> },
                    onSetCustomScheduleEpochMillis = {},
                    onConfirmClick = {},
                    onCancelClick = {},
                    nowEpochMillis = preCutoffMillis,
                )
            }
        }
        composeRule.waitForIdle()

        val laterTodaySelectedCd =
            assertPresetRowSemantics(tags.presetLaterToday, true, "Later today", selectedSuffix)
        val tomorrowUnselectedCd =
            assertPresetRowSemantics(tags.presetTomorrowMorning, false, "Tomorrow morning", selectedSuffix)
        assertPresetRowSemantics(tags.presetCustom, false, "Pick date & time", selectedSuffix)

        composeRule.onNodeWithTag(tags.presetTomorrowMorning).performClick()
        composeRule.waitForIdle()

        val laterTodayUnselectedCd =
            assertPresetRowSemantics(tags.presetLaterToday, false, "Later today", selectedSuffix)
        val tomorrowSelectedCd =
            assertPresetRowSemantics(tags.presetTomorrowMorning, true, "Tomorrow morning", selectedSuffix)
        assertEquals(laterTodaySelectedCd, laterTodayUnselectedCd)
        assertEquals(tomorrowUnselectedCd, tomorrowSelectedCd)

        composeRule.onNodeWithTag(tags.presetCustom).performClick()
        composeRule.waitForIdle()

        assertPresetRowSemantics(tags.presetCustom, true, "Pick date & time", selectedSuffix)
    }

    private fun assertPresetRowSemantics(
        tag: String,
        expectedSelected: Boolean,
        expectedLabelSubstring: String,
        selectedSuffix: String,
    ): String {
        val node = composeRule.onNodeWithTag(tag)
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        if (expectedSelected) {
            node.assertIsSelected()
        } else {
            node.assertIsNotSelected()
        }
        val contentDescription =
            node
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(separator = " ")
                .orEmpty()
        assertTrue(
            "Expected contentDescription '$contentDescription' to include '$expectedLabelSubstring'",
            contentDescription.contains(expectedLabelSubstring),
        )
        assertFalse(
            "Expected contentDescription '$contentDescription' not to include redundant '$selectedSuffix'",
            contentDescription.contains(selectedSuffix, ignoreCase = true),
        )
        return contentDescription
    }
}
