package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class CashDatePickerModalComposeTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val initialIstMillis = ZonedDateTime.parse("2026-11-18T18:45:00+05:30").toInstant().toEpochMilli()
    private val expectedNoonIstMillis = ZonedDateTime.parse("2026-11-18T12:00:00+05:30").toInstant().toEpochMilli()
    private val expectedStartOfDayIstMillis = ZonedDateTime.parse("2026-11-18T00:00:00+05:30").toInstant().toEpochMilli()

    @Test
    fun manualCashConfiguration_confirmMapsToNoonIst() {
        var confirmedMillis: Long? = null
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                CashDatePickerModal(
                    initialEpochMillis = initialIstMillis,
                    confirmButtonTestTag = PassbookManualCashTestTags.DATE_PICKER_CONFIRM,
                    cancelButtonTestTag = PassbookManualCashTestTags.DATE_PICKER_CANCEL,
                    mapSelectedUtcMillis = ::fromUtcCashDatePickerSelectedMillis,
                    onDismiss = { dismissCount++ },
                    onConfirmEpochMillis = { confirmedMillis = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.DATE_PICKER_CONFIRM).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(expectedNoonIstMillis, confirmedMillis)
        assertEquals(0, dismissCount)
    }

    @Test
    fun cashWalletEffectiveDateConfiguration_confirmMapsToStartOfDayIst() {
        var confirmedMillis: Long? = null
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                CashDatePickerModal(
                    initialEpochMillis = initialIstMillis,
                    confirmButtonTestTag = PassbookAccountCardsTestTags.CASH_EFFECTIVE_DATE_CONFIRM,
                    cancelButtonTestTag = PassbookAccountCardsTestTags.CASH_EFFECTIVE_DATE_CANCEL,
                    mapSelectedUtcMillis = ::fromUtcCashDatePickerStartOfDayMillis,
                    onDismiss = { dismissCount++ },
                    onConfirmEpochMillis = { confirmedMillis = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CASH_EFFECTIVE_DATE_CONFIRM)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(expectedStartOfDayIstMillis, confirmedMillis)
        assertEquals(0, dismissCount)
    }

    @Test
    fun manualCashConfiguration_cancelDismissesWithoutConfirm() {
        var confirmedMillis: Long? = null
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                CashDatePickerModal(
                    initialEpochMillis = initialIstMillis,
                    confirmButtonTestTag = PassbookManualCashTestTags.DATE_PICKER_CONFIRM,
                    cancelButtonTestTag = PassbookManualCashTestTags.DATE_PICKER_CANCEL,
                    mapSelectedUtcMillis = ::fromUtcCashDatePickerSelectedMillis,
                    onDismiss = { dismissCount++ },
                    onConfirmEpochMillis = { confirmedMillis = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.DATE_PICKER_CANCEL).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertNull(confirmedMillis)
        assertEquals(1, dismissCount)
    }

    @Test
    fun cashWalletEffectiveDateConfiguration_cancelDismissesWithoutConfirm() {
        var confirmedMillis: Long? = null
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                CashDatePickerModal(
                    initialEpochMillis = initialIstMillis,
                    confirmButtonTestTag = PassbookAccountCardsTestTags.CASH_EFFECTIVE_DATE_CONFIRM,
                    cancelButtonTestTag = PassbookAccountCardsTestTags.CASH_EFFECTIVE_DATE_CANCEL,
                    mapSelectedUtcMillis = ::fromUtcCashDatePickerStartOfDayMillis,
                    onDismiss = { dismissCount++ },
                    onConfirmEpochMillis = { confirmedMillis = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CASH_EFFECTIVE_DATE_CANCEL)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertNull(confirmedMillis)
        assertEquals(1, dismissCount)
    }

    @Test
    fun manualCashConfiguration_nullSelectionOnConfirmFallsBackToDismiss() {
        var confirmedMillis: Long? = null
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                CashDatePickerModal(
                    initialEpochMillis = initialIstMillis,
                    confirmButtonTestTag = PassbookManualCashTestTags.DATE_PICKER_CONFIRM,
                    cancelButtonTestTag = PassbookManualCashTestTags.DATE_PICKER_CANCEL,
                    mapSelectedUtcMillis = ::fromUtcCashDatePickerSelectedMillis,
                    onDismiss = { dismissCount++ },
                    onConfirmEpochMillis = { confirmedMillis = it },
                )
            }
        }
        composeRule.waitForIdle()

        clearDatePickerSelectionToNull()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DATE_PICKER_CONFIRM).performClick()
        composeRule.waitForIdle()

        assertNull(confirmedMillis)
        assertEquals(1, dismissCount)
    }

    @Test
    fun cashWalletEffectiveDateConfiguration_nullSelectionOnConfirmFallsBackToDismiss() {
        var confirmedMillis: Long? = null
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                CashDatePickerModal(
                    initialEpochMillis = initialIstMillis,
                    confirmButtonTestTag = PassbookAccountCardsTestTags.CASH_EFFECTIVE_DATE_CONFIRM,
                    cancelButtonTestTag = PassbookAccountCardsTestTags.CASH_EFFECTIVE_DATE_CANCEL,
                    mapSelectedUtcMillis = ::fromUtcCashDatePickerStartOfDayMillis,
                    onDismiss = { dismissCount++ },
                    onConfirmEpochMillis = { confirmedMillis = it },
                )
            }
        }
        composeRule.waitForIdle()

        clearDatePickerSelectionToNull()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.CASH_EFFECTIVE_DATE_CONFIRM).performClick()
        composeRule.waitForIdle()

        assertNull(confirmedMillis)
        assertEquals(1, dismissCount)
    }

    @Test
    fun datePickerUtcConversions_preserveCalendarDateAcrossTimeZonesForStartAndEndOfDay() {
        listOf(ZoneId.of("America/Los_Angeles"), ZoneId.of("Asia/Kolkata"), ZoneId.of("UTC")).forEach { zone ->
            val targetDate = LocalDate.of(2026, 11, 18)
            val lateEveningMillis =
                targetDate
                    .atTime(23, 30)
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
            val utcInitial = toUtcDatePickerInitialMillis(lateEveningMillis, zone)

            val startOfDayMillis = fromUtcDatePickerStartOfDayMillis(utcInitial, zone)
            val endOfDayMillis = fromUtcDatePickerEndOfDayMillis(utcInitial, zone)

            assertEquals(targetDate, Instant.ofEpochMilli(startOfDayMillis).atZone(zone).toLocalDate())
            assertEquals(targetDate, Instant.ofEpochMilli(endOfDayMillis).atZone(zone).toLocalDate())
            assertEquals(targetDate.atStartOfDay(zone).toInstant().toEpochMilli(), startOfDayMillis)
            assertEquals(
                targetDate
                    .plusDays(1)
                    .atStartOfDay(zone)
                    .toInstant()
                    .toEpochMilli() - 1L,
                endOfDayMillis,
            )
        }
    }

    private fun clearDatePickerSelectionToNull() {
        composeRule.onNodeWithContentDescription("Switch to text input mode").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.waitForIdle()
    }
}
