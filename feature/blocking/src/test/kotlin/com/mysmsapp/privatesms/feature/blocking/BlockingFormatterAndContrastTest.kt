package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.createComposeRule
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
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
class BlockingFormatterAndContrastTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun quarantineTimestampFormatter_reusesCachedFormatterPerLocale() {
        val usFirst = quarantineTimestampFormatter(Locale.US)
        val usSecond = quarantineTimestampFormatter(Locale.US)
        val deFormatter = quarantineTimestampFormatter(Locale.GERMANY)

        assertSame(usFirst, usSecond)
        assertNotSame(usFirst, deFormatter)
    }

    @Test
    fun blockingDividers_outlineTokenMeetsWcag3To1AcrossAllThemes() {
        val schemes = linkedMapOf<ThemePreference, ColorScheme>()
        composeRule.setContent {
            for (preference in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
                MySmsTheme(themePreference = preference) {
                    schemes[preference] = MaterialTheme.colorScheme
                }
            }
        }
        composeRule.waitForIdle()

        for ((preference, resolved) in schemes) {
            val ratio = contrastRatio(resolved.outline, resolved.surface)
            assertTrue(
                "Expected outline vs surface >= 3.0:1 in $preference, got $ratio",
                ratio >= 3.0,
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
