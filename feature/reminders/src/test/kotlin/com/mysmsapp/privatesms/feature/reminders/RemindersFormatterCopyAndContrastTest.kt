package com.mysmsapp.privatesms.feature.reminders

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemindersFormatterCopyAndContrastTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun reminderTriggerTimeFormatter_reusesCachedFormatterPerLocale() {
        val usFirst = reminderTriggerTimeFormatter(Locale.US)
        val usSecond = reminderTriggerTimeFormatter(Locale.US)
        val jpFormatter = reminderTriggerTimeFormatter(Locale.JAPAN)

        assertSame(usFirst, usSecond)
        assertNotSame(usFirst, jpFormatter)
    }

    @Test
    fun smartAssistActions_provideStringResourceIdsForLocalization() {
        val flightActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.TRAVEL,
                title = "IndiGo 6E-204 Flight",
                providerName = "IndiGo",
                referenceCode = null,
            )
        val trainActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.TRAVEL,
                title = "Shatabdi Express",
                providerName = "IRCTC",
                referenceCode = "PNR 8421904412",
            )
        val appointmentActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.APPOINTMENT,
                title = "Dentist",
                providerName = null,
                referenceCode = null,
            )

        assertTrue(flightActions.isNotEmpty())
        assertTrue(trainActions.isNotEmpty())
        assertTrue(appointmentActions.isNotEmpty())
        (flightActions + trainActions + appointmentActions).forEach { action ->
            assertNotNull("Expected labelRes for SmartAssistAction ${action.id}", action.labelRes)
        }
    }

    @Test
    fun remindersBordersDividersAndProgressTrack_meetWcag3To1AcrossAllThemes() {
        val pairs = linkedMapOf<ThemePreference, Pair<ColorScheme, PrivateSmsExtendedColors>>()
        composeRule.setContent {
            for (preference in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
                MySmsTheme(themePreference = preference) {
                    pairs[preference] = MaterialTheme.colorScheme to LocalPrivateSmsExtendedColors.current
                }
            }
        }
        composeRule.waitForIdle()

        for ((preference, pair) in pairs) {
            val (resolvedScheme, resolvedExtended) = pair
            val cardBorderRatio = contrastRatio(resolvedExtended.controlBorder, resolvedScheme.surfaceContainerLowest)
            val trackRatio = contrastRatio(resolvedScheme.outline, resolvedScheme.surface)
            assertTrue(
                "Expected controlBorder vs surfaceContainerLowest >= 3.0:1 in $preference, got $cardBorderRatio",
                cardBorderRatio >= 3.0,
            )
            assertTrue(
                "Expected outline progress track vs surface >= 3.0:1 in $preference, got $trackRatio",
                trackRatio >= 3.0,
            )
        }
    }

    @Test
    fun remindersErrorBanner_reflowsActionsCleanlyAt200PercentFontScaleOnNarrowWidth() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(240.dp)) {
                        RemindersErrorBanner(
                            message = "Unable to update reminder right now.",
                            canRetry = true,
                            onRetry = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag(RemindersTestTags.ERROR_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.ERROR_RETRY_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.ERROR_DISMISS_BUTTON).assertIsDisplayed()
        val bannerBounds = composeRule.onNodeWithTag(RemindersTestTags.ERROR_BANNER).getUnclippedBoundsInRoot()
        val retryBounds = composeRule.onNodeWithTag(RemindersTestTags.ERROR_RETRY_BUTTON).getUnclippedBoundsInRoot()
        val dismissBounds = composeRule.onNodeWithTag(RemindersTestTags.ERROR_DISMISS_BUTTON).getUnclippedBoundsInRoot()
        assertTrue(
            "Retry button clipped past banner right edge: $retryBounds vs $bannerBounds",
            retryBounds.right <= bannerBounds.right,
        )
        assertTrue(
            "Dismiss button clipped past banner right edge: $dismissBounds vs $bannerBounds",
            dismissBounds.right <= bannerBounds.right,
        )
    }

    @Test
    fun reminderAlertOffsetsSection_reflowsCustomOffsetActionsCleanlyAt200PercentFontScaleOnNarrowWidth() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(280.dp)) {
                        ReminderAlertOffsetsSection(
                            selectedOffsetsMillis = listOf(0L),
                            onToggleOffset = {},
                            onAddCustomOffset = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("new_reminder_alert_add_custom_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("new_reminder_alert_custom_add_confirm").assertIsDisplayed()
        composeRule.onNodeWithTag("new_reminder_alert_custom_cancel").assertIsDisplayed()
        val sectionBounds = composeRule.onNodeWithTag("new_reminder_alerts_section").getUnclippedBoundsInRoot()
        val addBounds = composeRule.onNodeWithTag("new_reminder_alert_custom_add_confirm").getUnclippedBoundsInRoot()
        val cancelBounds = composeRule.onNodeWithTag("new_reminder_alert_custom_cancel").getUnclippedBoundsInRoot()
        assertTrue(
            "Add alert button clipped past section right edge: $addBounds vs $sectionBounds",
            addBounds.right <= sectionBounds.right,
        )
        assertTrue(
            "Cancel button clipped past section right edge: $cancelBounds vs $sectionBounds",
            cancelBounds.right <= sectionBounds.right,
        )
    }

    @Test
    fun reminderRecurrencePreset_formatLabelResMapsBuiltInAndCustomRules() {
        assertNull(ReminderRecurrencePreset.formatLabelRes(null))
        assertNull(ReminderRecurrencePreset.formatLabelRes("   "))
        assertEquals(R.string.reminder_repeat_daily, ReminderRecurrencePreset.formatLabelRes("FREQ=DAILY;INTERVAL=1"))
        assertEquals(R.string.reminder_repeat_weekly, ReminderRecurrencePreset.formatLabelRes("FREQ=WEEKLY;INTERVAL=1"))
        assertEquals(R.string.reminder_repeat_monthly, ReminderRecurrencePreset.formatLabelRes("FREQ=MONTHLY;INTERVAL=1"))
        assertEquals(R.string.reminder_repeat_yearly, ReminderRecurrencePreset.formatLabelRes("FREQ=YEARLY;INTERVAL=1"))
        assertEquals(
            R.string.reminder_repeat_custom,
            ReminderRecurrencePreset.formatLabelRes("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,FR"),
        )
    }

    @Test
    fun overdueBadge_meetsWcagAaContrastAcrossLightDarkAndAmoledThemes() {
        val schemes = linkedMapOf<ThemePreference, ColorScheme>()
        composeRule.setContent {
            for (preference in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
                MySmsTheme(themePreference = preference) {
                    schemes[preference] = MaterialTheme.colorScheme
                }
            }
        }
        composeRule.waitForIdle()

        for ((preference, scheme) in schemes) {
            val ratio = contrastRatio(scheme.onErrorContainer, scheme.errorContainer)
            assertTrue(
                "Expected onErrorContainer vs errorContainer >= 4.5:1 in $preference, got $ratio",
                ratio >= 4.5,
            )
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w390dp-h920dp-xxhdpi")
    @Suppress("LongMethod", "UNCHECKED_CAST")
    fun billsTab_showsUnpaidBillsSummaryCardAndOverdueBadgeOnPastDueBillsOnly() {
        val overdueBillId = "bill-overdue-1"
        val upcomingBillId = "bill-upcoming-2"
        val travelId = "travel-1"

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            unpaidBillsTotalPaise = 309_000L,
                            unpaidBillsCount = 2,
                            overdueBillsCount = 1,
                            activeReminders =
                                listOf(
                                    ReminderCardUiModel(
                                        reminderId = overdueBillId,
                                        reminderType = ReminderType.BILL,
                                        title = "HDFC Credit Card",
                                        subtitle = "HDFC Bank",
                                        scheduleSummary = "Dec 14, 9:00 AM · Exact time",
                                        providerName = "HDFC Bank",
                                        amountPaise = 125_000L,
                                        isOverdue = true,
                                    ),
                                    ReminderCardUiModel(
                                        reminderId = upcomingBillId,
                                        reminderType = ReminderType.BILL,
                                        title = "BESCOM Electricity",
                                        subtitle = "BESCOM",
                                        scheduleSummary = "Dec 22, 9:00 AM · Exact time",
                                        providerName = "BESCOM",
                                        amountPaise = 184_000L,
                                        isOverdue = false,
                                    ),
                                    ReminderCardUiModel(
                                        reminderId = travelId,
                                        reminderType = ReminderType.TRAVEL,
                                        title = "Shatabdi Express",
                                        subtitle = "IRCTC",
                                        scheduleSummary = "Dec 23, 6:00 AM · Exact time",
                                        providerName = "IRCTC",
                                        isOverdue = false,
                                    ),
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        // Summary card is hidden on the default All tab; overdue badge renders only on the past-due bill
        composeRule.onNodeWithTag(RemindersTestTags.UNPAID_BILLS_SUMMARY_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersTestTags.overdueBadge(overdueBillId)).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.overdueBadge(upcomingBillId)).assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersTestTags.overdueBadge(travelId)).assertDoesNotExist()

        // Switch to Bills tab: summary card and overdue section header appear
        composeRule.onNodeWithTag("reminders_filter_BILLS").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.UNPAID_BILLS_SUMMARY_CARD).assertIsDisplayed()
        composeRule.onNodeWithText("₹3,090").assertIsDisplayed()
        composeRule.onNodeWithText("2 unpaid bills").assertIsDisplayed()
        composeRule.onNodeWithText("1 overdue").assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.OVERDUE_SECTION_HEADER).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.overdueBadge(overdueBillId)).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.overdueBadge(upcomingBillId)).assertDoesNotExist()

        val views =
            runCatching {
                val wmgClass = Class.forName("android.view.WindowManagerGlobal")
                val instance = wmgClass.getMethod("getInstance").invoke(null)
                val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
                (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
            }.getOrDefault(emptyList())
        if (views.isNotEmpty()) {
            val baseView = views.first().findViewById<View>(android.R.id.content) ?: views.first()
            val bitmap = Bitmap.createBitmap(baseView.width.coerceAtLeast(1), baseView.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            views.forEach { it.draw(canvas) }
            val screenshotFile = File("/tmp/reminders_bills_overdue_summary.png")
            FileOutputStream(screenshotFile).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun unpaidBillsSummaryCard_rendersCountOnlyFallbackWhenTotalIsZero_andReflowsAt200PercentFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(260.dp)) {
                        UnpaidBillsSummaryCard(
                            unpaidBillsTotalPaise = 0L,
                            unpaidBillsCount = 2,
                            overdueBillsCount = 1,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.UNPAID_BILLS_SUMMARY_CARD).assertIsDisplayed()
        composeRule.onNodeWithText("2 unpaid bills").assertIsDisplayed()
        composeRule.onNodeWithText("No bill amounts recorded").assertIsDisplayed()
        composeRule.onNodeWithText("1 overdue").assertIsDisplayed()
        composeRule.onNodeWithText("₹0").assertDoesNotExist()
    }

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val fg = if (foreground.alpha < 1f) foreground.compositeOver(background) else foreground
        val l1 = fg.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
