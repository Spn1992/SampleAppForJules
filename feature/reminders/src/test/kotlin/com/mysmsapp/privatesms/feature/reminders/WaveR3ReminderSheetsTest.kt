package com.mysmsapp.privatesms.feature.reminders

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.Assert.assertNotEquals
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
import java.time.ZoneOffset
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveR3ReminderSheetsTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun formatReminderTriggerTimestamp_respectsProvidedLocale() {
        val sampleMillis = Instant.parse("2026-05-15T14:30:00Z").toEpochMilli()
        val usFormatted = formatReminderTriggerTimestamp(sampleMillis, ZoneOffset.UTC, Locale.US)
        val frFormatted = formatReminderTriggerTimestamp(sampleMillis, ZoneOffset.UTC, Locale.FRANCE)
        assertNotEquals(usFormatted, frFormatted)
    }

    @Test
    fun reminderEditorBottomSheet_usesPlainRestartCopyInsteadOfDirectBootJargon() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "New reminder",
                    initialTitle = "Pay bill",
                    initialType = ReminderType.BILL,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                )
            }
        }

        composeRule.onNodeWithText("Direct Boot", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Works after restart", substring = true).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w640dp-h320dp-xxhdpi")
    fun snoozeDurationBottomSheet_rendersCleanlyInCompactLandscape() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        composeRule.setContent {
            MySmsTheme {
                SnoozeDurationBottomSheet(
                    reminderTitle = "Pay electricity bill",
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSelectSnooze = { _, _ -> },
                )
            }
        }

        composeRule.onNodeWithTag("snooze_duration_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("snooze_option_15m").assertIsDisplayed()
    }

    @Test
    fun snoozeDurationBottomSheet_exposesCustomDisclosureStateDescription() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        composeRule.setContent {
            MySmsTheme {
                SnoozeDurationBottomSheet(
                    reminderTitle = "Pay electricity bill",
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSelectSnooze = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("snooze_option_15m")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        val customButton = composeRule.onNodeWithTag("snooze_option_custom")
        customButton
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .performClick()
        composeRule.waitForIdle()

        customButton.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        customButton.performClick()
        composeRule.waitForIdle()
        customButton.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
    fun snoozeSheetHeader_reflowsWithoutClippingAt320dpAnd200PercentFontScale() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    SnoozeDurationBottomSheet(
                        reminderTitle = "Pay electricity bill",
                        nowProvider = { fixedNow },
                        onDismiss = {},
                        onSelectSnooze = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val sheetBounds = composeRule.onNodeWithTag("snooze_duration_sheet").fetchSemanticsNode().boundsInRoot
        val titleBounds =
            composeRule
                .onNodeWithText("Snooze reminder")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val closeBounds =
            composeRule
                .onNodeWithTag("snooze_sheet_close_button")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue("Title must stay within sheet bounds ($titleBounds vs $sheetBounds)", titleBounds.right <= sheetBounds.right + 1f)
        assertTrue("Close button must stay within sheet bounds ($closeBounds vs $sheetBounds)", closeBounds.right <= sheetBounds.right + 1f)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
    fun newReminderSheetHeader_reflowsWithoutClippingAt320dpAnd200PercentFontScale() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    ReminderEditorBottomSheet(
                        sheetTitle = "New reminder",
                        initialTitle = "Pay bill",
                        initialType = ReminderType.BILL,
                        nowProvider = { fixedNow },
                        onDismiss = {},
                        onSave = { _, _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val sheetBounds = composeRule.onNodeWithTag("new_reminder_sheet").fetchSemanticsNode().boundsInRoot
        val titleBounds =
            composeRule
                .onNodeWithText("New reminder")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val closeBounds =
            composeRule
                .onNodeWithTag("new_reminder_close_button")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue("Title must stay within sheet bounds ($titleBounds vs $sheetBounds)", titleBounds.right <= sheetBounds.right + 1f)
        assertTrue("Close button must stay within sheet bounds ($closeBounds vs $sheetBounds)", closeBounds.right <= sheetBounds.right + 1f)
    }
}
