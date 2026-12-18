package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.createComposeRule
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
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
