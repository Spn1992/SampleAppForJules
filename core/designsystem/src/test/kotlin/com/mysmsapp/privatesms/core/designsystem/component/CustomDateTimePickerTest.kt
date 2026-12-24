package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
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
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class CustomDateTimePickerTest {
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
    fun `CustomDateTimePickerState computes target millis, adjusts deltas, tracks modals, and re-validates on confirm`() {
        val zone = ZoneOffset.UTC
        val startDay = LocalDate.of(2026, 6, 15).toEpochDay()
        val nowMillis = AtomicLong(ZonedDateTime.of(2026, 6, 15, 23, 30, 0, 0, zone).toInstant().toEpochMilli())
        val state =
            CustomDateTimePickerState(
                initialEpochDay = startDay,
                initialHour = 23,
                initialMinute = 45,
                initialValidationNowMillis = nowMillis.get(),
            )

        assertFalse(state.hasOpenModal)
        state.showDatePicker = true
        assertTrue(state.hasOpenModal)
        state.showDatePicker = false
        state.showTimePicker = true
        assertTrue(state.hasOpenModal)
        state.showTimePicker = false
        assertFalse(state.hasOpenModal)

        assertTrue(state.isValid(nowProvider = nowMillis::get, zone = zone))

        state.adjustDelta(deltaDays = 0L, deltaMinutes = 25L, zone = zone)
        assertEquals(startDay + 1L, state.epochDay)
        assertEquals(0, state.hour)
        assertEquals(10, state.minute)

        state.adjustDelta(deltaDays = -1L, deltaMinutes = 0L, zone = zone)
        assertEquals(startDay, state.epochDay)
        assertFalse(state.isValid(nowProvider = nowMillis::get, zone = zone))

        state.adjustDelta(deltaDays = 1L, deltaMinutes = 0L, zone = zone)
        val expectedTarget = state.targetEpochMillis(zone)
        var confirmedPair: Pair<Long, Long>? = null
        assertTrue(
            state.confirmIfValid(zone = zone, nowProvider = nowMillis::get) { target, confirmNow ->
                confirmedPair = target to confirmNow
            },
        )
        assertEquals(expectedTarget to nowMillis.get(), confirmedPair)

        nowMillis.set(expectedTarget)
        var rejectedCalled = false
        assertFalse(
            state.confirmIfValid(zone = zone, nowProvider = nowMillis::get) { _, _ ->
                rejectedCalled = true
            },
        )
        assertFalse(rejectedCalled)
        assertEquals(expectedTarget, state.validationNowMillis)
        assertFalse(state.isValid(nowProvider = { expectedTarget - 1_000L }, zone = zone))
    }

    @Test
    fun `rememberCustomDateTimePickerState persists edits across restoration and resets when key changes`() {
        val zone = ZoneOffset.UTC
        val baseNow = Instant.parse("2026-06-15T10:00:00Z").toEpochMilli()
        val seedA = Instant.parse("2026-06-16T09:00:00Z").toEpochMilli()
        val seedB = Instant.parse("2026-06-20T14:30:00Z").toEpochMilli()
        var currentKey by mutableStateOf("key-a")
        var currentSeed by mutableStateOf<Long?>(seedA)
        lateinit var capturedState: CustomDateTimePickerState

        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            capturedState =
                rememberCustomDateTimePickerState(
                    key = currentKey,
                    initialSeedEpochMillis = currentSeed,
                    nowProvider = { baseNow },
                    zone = zone,
                )
        }

        assertEquals(LocalDate.of(2026, 6, 16).toEpochDay(), capturedState.epochDay)
        assertEquals(9, capturedState.hour)
        assertEquals(0, capturedState.minute)

        composeRule.runOnIdle {
            capturedState.adjustDelta(deltaDays = 2L, deltaMinutes = 0L, zone = zone)
            capturedState.hour = 17
            capturedState.minute = 45
            capturedState.showDatePicker = true
        }
        restorationTester.emulateSavedInstanceStateRestore()

        assertEquals(LocalDate.of(2026, 6, 18).toEpochDay(), capturedState.epochDay)
        assertEquals(17, capturedState.hour)
        assertEquals(45, capturedState.minute)
        assertFalse(capturedState.hasOpenModal)

        composeRule.runOnIdle {
            currentKey = "key-b"
            currentSeed = seedB
        }
        composeRule.waitForIdle()

        assertEquals(LocalDate.of(2026, 6, 20).toEpochDay(), capturedState.epochDay)
        assertEquals(14, capturedState.hour)
        assertEquals(30, capturedState.minute)
    }

    @Test
    fun `CustomDateTimePickerModals opens, confirms, and dismisses date and time pickers`() {
        val initialDay = LocalDate.of(2026, 7, 4).toEpochDay()
        val state =
            CustomDateTimePickerState(
                initialEpochDay = initialDay,
                initialHour = 13,
                initialMinute = 20,
            )
        val modalTags =
            CustomDateTimePickerModalTestTags(
                dateDialog = "shared_date_dialog",
                dateConfirm = "shared_date_confirm",
                dateDismiss = "shared_date_dismiss",
                timeModal = "shared_time_modal",
                timeConfirm = "shared_time_confirm",
                timeDismiss = "shared_time_dismiss",
            )

        composeRule.setContent {
            MySmsTheme {
                CustomDateTimePickerModals(state = state, testTags = modalTags)
            }
        }

        composeRule.runOnIdle { state.showDatePicker = true }
        composeRule.onNodeWithTag("shared_date_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("shared_date_dismiss").performClick()
        assertFalse(state.showDatePicker)

        composeRule.runOnIdle { state.showDatePicker = true }
        composeRule.onNodeWithTag("shared_date_confirm").performClick()
        assertFalse(state.showDatePicker)
        assertEquals(initialDay, state.epochDay)

        composeRule.runOnIdle { state.showTimePicker = true }
        composeRule.onNodeWithTag("shared_time_modal").assertIsDisplayed()
        composeRule.onNodeWithTag("shared_time_confirm").performClick()
        assertFalse(state.showTimePicker)
        assertEquals(13, state.hour)
        assertEquals(20, state.minute)
    }

    @Test
    fun `CustomDateTimePickerSection announces past error assertively and re-validates on confirm`() {
        val zone = ZoneOffset.UTC
        val clockMillis = AtomicLong(Instant.parse("2026-06-15T10:00:00Z").toEpochMilli())
        val confirmations = mutableListOf<Pair<Long, Long>>()
        val sectionTags =
            CustomDateTimePickerSectionTestTags(
                modals =
                    CustomDateTimePickerModalTestTags(
                        dateDialog = "sec_date_dialog",
                        dateConfirm = "sec_date_confirm",
                        timeModal = "sec_time_modal",
                        timeConfirm = "sec_time_confirm",
                    ),
                previewText = "sec_preview",
                pastTimeErrorText = "sec_past_error",
                confirmButton = "sec_confirm",
            )

        composeRule.setContent {
            MySmsTheme {
                CustomDateTimePickerSection(
                    formatTargetTime = { millis, _ -> "T=$millis" },
                    previewText = { formatted -> "Scheduled: $formatted" },
                    pastTimeErrorText = "Choose a future time",
                    confirmButtonLabel = "Confirm time",
                    onConfirm = { target, confirmNow -> confirmations += target to confirmNow },
                    nowProvider = clockMillis::get,
                    zone = zone,
                    testTags = sectionTags,
                )
            }
        }

        composeRule
            .onNodeWithTag("sec_preview")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("sec_confirm")
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag(DateTimeDeltaAdjusterTestTags.Default.minusHourButton).performClick()
        composeRule
            .onNodeWithTag("sec_past_error")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule.onNodeWithTag("sec_confirm").assertIsNotEnabled()

        composeRule.onNodeWithTag(DateTimeDeltaAdjusterTestTags.Default.plusHourButton).performClick()
        composeRule.onNodeWithTag("sec_past_error").assertDoesNotExist()
        composeRule.onNodeWithTag("sec_confirm").assertIsEnabled()

        clockMillis.addAndGet(20L * 60L * 1000L)
        composeRule.onNodeWithTag("sec_confirm").performClick()
        composeRule.waitForIdle()

        assertTrue(confirmations.isEmpty())
        composeRule.onNodeWithTag("sec_past_error").assertIsDisplayed()
        composeRule.onNodeWithTag("sec_confirm").assertIsNotEnabled()

        composeRule.onNodeWithTag(DateTimeDeltaAdjusterTestTags.Default.plusHourButton).performClick()
        composeRule.onNodeWithTag("sec_confirm").assertIsEnabled().performClick()
        assertEquals(1, confirmations.size)
        assertTrue(confirmations[0].first > confirmations[0].second)
    }

    @Test
    fun `CustomDateTimePickerSection re-evaluates validity when externalValidationNowMillis advances`() {
        val zone = ZoneOffset.UTC
        val fixedNow = Instant.parse("2026-06-15T10:00:00Z").toEpochMilli()
        val externalValidationNow = androidx.compose.runtime.mutableLongStateOf(0L)

        composeRule.setContent {
            MySmsTheme {
                CustomDateTimePickerSection(
                    formatTargetTime = { millis, _ -> "T=$millis" },
                    previewText = { formatted -> "Scheduled: $formatted" },
                    pastTimeErrorText = "Choose a future time",
                    confirmButtonLabel = "Confirm time",
                    onConfirm = { _, _ -> },
                    nowProvider = { fixedNow },
                    externalValidationNowMillis = externalValidationNow.longValue,
                    zone = zone,
                )
            }
        }

        composeRule.onNodeWithTag(CustomDateTimePickerSectionTestTags.Default.confirmButton).assertIsEnabled()
        composeRule.onNodeWithTag(CustomDateTimePickerSectionTestTags.Default.pastTimeErrorText).assertDoesNotExist()

        composeRule.runOnUiThread {
            externalValidationNow.longValue = fixedNow + 20L * 60L * 1000L
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(CustomDateTimePickerSectionTestTags.Default.pastTimeErrorText).assertIsDisplayed()
        composeRule.onNodeWithTag(CustomDateTimePickerSectionTestTags.Default.confirmButton).assertIsNotEnabled()

        composeRule.onNodeWithTag(DateTimeDeltaAdjusterTestTags.Default.plusHourButton).performClick()
        composeRule.onNodeWithTag(CustomDateTimePickerSectionTestTags.Default.pastTimeErrorText).assertDoesNotExist()
        composeRule.onNodeWithTag(CustomDateTimePickerSectionTestTags.Default.confirmButton).assertIsEnabled()
    }
}
