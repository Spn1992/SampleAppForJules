package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class DateTimePickerFoundationTest {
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
    fun `DateTimePickerMath converts UTC epoch days and combines date and time across ZoneIds`() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val baseMillis = ZonedDateTime.of(2026, 6, 15, 22, 45, 0, 0, kolkata).toInstant().toEpochMilli()

        val initialUtcMillis = DateTimePickerMath.toUtcDatePickerInitialMillis(baseMillis, kolkata)
        val expectedUtcMidnight =
            LocalDate
                .of(2026, 6, 15)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        assertEquals(expectedUtcMidnight, initialUtcMillis)
        assertEquals(LocalDate.of(2026, 6, 15).toEpochDay(), DateTimePickerMath.utcDatePickerMillisToEpochDay(initialUtcMillis))

        val pickedUtcMillis = DateTimePickerMath.epochDayToUtcDatePickerMillis(LocalDate.of(2026, 6, 20).toEpochDay())
        val combinedDateMillis =
            DateTimePickerMath.combinePickedDateUtcMillisWithTime(
                pickedUtcDateMillis = pickedUtcMillis,
                baseEpochMillis = baseMillis,
                zoneId = kolkata,
            )
        val combinedDateZdt = Instant.ofEpochMilli(combinedDateMillis).atZone(kolkata)
        assertEquals(LocalDate.of(2026, 6, 20), combinedDateZdt.toLocalDate())
        assertEquals(22, combinedDateZdt.hour)
        assertEquals(45, combinedDateZdt.minute)

        val combinedTimeMillis =
            DateTimePickerMath.combineDateWithPickedTime(
                baseEpochMillis = baseMillis,
                hour = 7,
                minute = 15,
                zoneId = kolkata,
            )
        val combinedTimeZdt = Instant.ofEpochMilli(combinedTimeMillis).atZone(kolkata)
        assertEquals(LocalDate.of(2026, 6, 15), combinedTimeZdt.toLocalDate())
        assertEquals(7, combinedTimeZdt.hour)
        assertEquals(15, combinedTimeZdt.minute)
    }

    @Test
    fun `DateTimePickerMath adjustMinutes handles forward and backward midnight rollover`() {
        val zone = ZoneId.of("UTC")
        val startDay = LocalDate.of(2026, 3, 10).toEpochDay()

        val rolledForward =
            DateTimePickerMath.adjustMinutes(
                epochDay = startDay,
                hour = 23,
                minute = 50,
                deltaMinutes = 25,
                zoneId = zone,
            )
        assertEquals(LocalDateTimeParts(startDay + 1L, 0, 15), rolledForward)

        val rolledBackward =
            DateTimePickerMath.adjustMinutes(
                epochDay = startDay,
                hour = 0,
                minute = 10,
                deltaMinutes = -30,
                zoneId = zone,
            )
        assertEquals(LocalDateTimeParts(startDay - 1L, 23, 40), rolledBackward)
    }

    @Test
    fun `MySmsDatePickerModal confirms UTC epoch day, dismisses, and enforces 48dp buttons`() {
        val initialDay = LocalDate.of(2026, 7, 4).toEpochDay()
        var confirmedDay: Long? = null
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                MySmsDatePickerModal(
                    initialEpochDay = initialDay,
                    onDismiss = { dismissCount += 1 },
                    onConfirmEpochDay = { confirmedDay = it },
                    confirmLabel = "Apply date",
                    dismissLabel = "Back",
                    dialogTestTag = "custom_date_dialog",
                    confirmTestTag = "custom_date_confirm",
                    dismissTestTag = "custom_date_dismiss",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("custom_date_dialog").assertIsDisplayed()
        composeRule
            .onNodeWithTag("custom_date_dismiss")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, dismissCount)

        composeRule
            .onNodeWithTag("custom_date_confirm")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(initialDay, confirmedDay)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `MySmsTimePickerModal renders heading, scroll, 48dp buttons, confirm, and Escape dismissal`() {
        var confirmedTime: Pair<Int, Int>? = null
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                MySmsTimePickerModal(
                    initialHour = 14,
                    initialMinute = 35,
                    onDismiss = { dismissCount += 1 },
                    onConfirmTime = { hour, minute -> confirmedTime = hour to minute },
                    title = "Pick reminder time",
                    confirmLabel = "Set time",
                    dismissLabel = "Close",
                    modalTestTag = "custom_time_modal",
                    confirmTestTag = "custom_time_confirm",
                    dismissTestTag = "custom_time_dismiss",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNodeWithTag("custom_time_modal").assertIsDisplayed()
        composeRule
            .onNodeWithText("Pick reminder time")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        val scrollableNodes = composeRule.onAllNodes(hasScrollAction()).fetchSemanticsNodes()
        assertTrue("Expected vertical scrolling inside MySmsTimePickerModal", scrollableNodes.isNotEmpty())

        composeRule
            .onNodeWithTag("custom_time_confirm")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(14 to 35, confirmedTime)

        composeRule
            .onNodeWithTag("custom_time_dismiss")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, dismissCount)

        composeRule.onNodeWithTag("custom_time_modal").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
    }

    @Test
    fun `MySmsTimePickerModal keeps footer actions inline at standard width and wraps cleanly at 320dp and 200 percent font scale`() {
        var modalWidthDp by mutableStateOf(360.dp)
        var modalFontScale by mutableStateOf(1.0f)
        var dismissLabel by mutableStateOf("Cancel")
        var confirmLabel by mutableStateOf("Set time")
        var confirmedTime: Pair<Int, Int>? = null
        var dismissCount = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = modalFontScale)) {
                MySmsTheme {
                    MySmsTimePickerModal(
                        initialHour = 9,
                        initialMinute = 45,
                        onDismiss = { dismissCount += 1 },
                        onConfirmTime = { hour, minute -> confirmedTime = hour to minute },
                        modifier = Modifier.width(modalWidthDp),
                        confirmLabel = confirmLabel,
                        dismissLabel = dismissLabel,
                        modalTestTag = "reflow_time_modal",
                        confirmTestTag = "reflow_time_confirm",
                        dismissTestTag = "reflow_time_dismiss",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val dismissInline = boundsOfTag("reflow_time_dismiss")
        val confirmInline = boundsOfTag("reflow_time_confirm")
        assertTrue(
            "Expected inline footer actions at 360.dp/1.0f (dismiss=$dismissInline, confirm=$confirmInline)",
            confirmInline.left >= dismissInline.right && confirmInline.top < dismissInline.bottom,
        )

        modalWidthDp = 320.dp
        modalFontScale = 2.0f
        dismissLabel = "Cancel reminder"
        confirmLabel = "Confirm scheduled time"
        composeRule.waitForIdle()

        assertTimePickerActionsWrappedWithinModal(
            modalTag = "reflow_time_modal",
            dismissTag = "reflow_time_dismiss",
            confirmTag = "reflow_time_confirm",
        )

        composeRule
            .onNodeWithTag("reflow_time_dismiss")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, dismissCount)
        composeRule
            .onNodeWithTag("reflow_time_confirm")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(9 to 45, confirmedTime)
    }

    private fun boundsOfTag(tag: String) = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun assertTimePickerActionsWrappedWithinModal(
        modalTag: String,
        dismissTag: String,
        confirmTag: String,
    ) {
        composeRule.onNodeWithTag(confirmTag).performScrollTo()
        composeRule.waitForIdle()

        val modalBounds = boundsOfTag(modalTag)
        val dismissBounds = boundsOfTag(dismissTag)
        val confirmBounds = boundsOfTag(confirmTag)
        assertTrue(
            "Expected wrapped footer actions at 320.dp/2.0f (dismiss=$dismissBounds, confirm=$confirmBounds)",
            confirmBounds.top >= dismissBounds.bottom,
        )
        assertTrue(
            "Expected dismiss button within modal bounds (dismiss=$dismissBounds, modal=$modalBounds)",
            dismissBounds.left >= modalBounds.left - 1f && dismissBounds.right <= modalBounds.right + 1f,
        )
        assertTrue(
            "Expected confirm button within modal bounds (confirm=$confirmBounds, modal=$modalBounds)",
            confirmBounds.left >= modalBounds.left - 1f && confirmBounds.right <= modalBounds.right + 1f,
        )
    }

    @Test
    fun `DateTimeDeltaAdjusterControls renders Pick Date, Pick Time, and all eight delta buttons with 48dp height`() {
        var openDateCount = 0
        var openTimeCount = 0
        val receivedDeltas = mutableListOf<Pair<Long, Long>>()
        val customTags =
            DateTimeDeltaAdjusterTestTags(
                pickDateButton = "test_pick_date",
                pickTimeButton = "test_pick_time",
                minusDayButton = "test_m1d",
                plusDayButton = "test_p1d",
                minusHourButton = "test_m1h",
                plusHourButton = "test_p1h",
                minus15MinButton = "test_m15m",
                plus15MinButton = "test_p15m",
                minus1MinButton = "test_m1m",
                plus1MinButton = "test_p1m",
            )

        composeRule.setContent {
            MySmsTheme {
                DateTimeDeltaAdjusterControls(
                    onOpenDatePicker = { openDateCount += 1 },
                    onOpenTimePicker = { openTimeCount += 1 },
                    onAdjustDelta = { days, minutes -> receivedDeltas += days to minutes },
                    testTags = customTags,
                )
            }
        }
        composeRule.waitForIdle()

        listOf(customTags.pickDateButton, customTags.pickTimeButton).forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHasClickAction()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        }

        val expectedByTag =
            listOf(
                customTags.minusDayButton to (-1L to 0L),
                customTags.plusDayButton to (1L to 0L),
                customTags.minusHourButton to (0L to -60L),
                customTags.plusHourButton to (0L to 60L),
                customTags.minus15MinButton to (0L to -15L),
                customTags.plus15MinButton to (0L to 15L),
                customTags.minus1MinButton to (0L to -1L),
                customTags.plus1MinButton to (0L to 1L),
            )
        expectedByTag.forEach { (tag, _) ->
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHasClickAction()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        }

        assertEquals(1, openDateCount)
        assertEquals(1, openTimeCount)
        assertEquals(expectedByTag.map { it.second }, receivedDeltas)
    }
}
