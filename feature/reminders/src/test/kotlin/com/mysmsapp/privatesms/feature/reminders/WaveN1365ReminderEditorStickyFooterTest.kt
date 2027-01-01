package com.mysmsapp.privatesms.feature.reminders

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1365ReminderEditorStickyFooterTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()

    @Test
    fun createMode_defaultsCollapsedWithTenUpfrontChipsHeadingsAndPinnedSaveFooter() {
        var savedTitle: String? = null

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "New Reminder",
                    initialTitle = "",
                    initialType = ReminderType.CUSTOM,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { title, _, _ -> savedTitle = title },
                )
            }
        }
        composeRule.waitForIdle()

        // Section headers have heading semantics
        composeRule
            .onNodeWithTag("new_reminder_type_section_header")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag("new_reminder_time_section_header")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        // 10 upfront chips (6 type + 4 time) are rendered
        ReminderType.entries.forEach { type ->
            composeRule.onNodeWithTag("new_reminder_type_${type.name}").assertIsDisplayed()
        }
        ReminderTimePreset.entries
            .filter { it != ReminderTimePreset.KEEP_CURRENT }
            .forEach { preset ->
                composeRule.onNodeWithTag("new_reminder_preset_${preset.name}").assertIsDisplayed()
            }

        // Repeat and alert controls start collapsed behind a 48dp disclosure toggle with live summary
        composeRule
            .onNodeWithTag("new_reminder_repeat_alerts_toggle")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .assertTextContains("Does not repeat, At event time", substring = true)
        composeRule.onNodeWithTag("new_reminder_repeat_NONE").assertDoesNotExist()
        composeRule.onNodeWithTag("new_reminder_alerts_section").assertDoesNotExist()

        // Trigger preview and save button are pinned in footer without scrolling
        composeRule.onNodeWithTag("new_reminder_trigger_preview").assertIsDisplayed()
        composeRule
            .onNodeWithTag("new_reminder_save_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        saveAllRootViewsScreenshot(File("/tmp/wave_n1365_editor_collapsed.png"))

        // Quick save works without scrolling
        composeRule.onNodeWithTag("new_reminder_title_input").performTextInput("Call dentist")
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        composeRule.waitForIdle()
        assertEquals("Call dentist", savedTitle)
    }

    @Test
    fun disclosureToggle_expandsControlsAndUpdatesLiveSummary() {
        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "New Reminder",
                    initialTitle = "Pay rent",
                    initialType = ReminderType.CUSTOM,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("new_reminder_repeat_alerts_toggle").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("new_reminder_repeat_alerts_toggle")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule.onNodeWithTag("new_reminder_repeat_WEEKLY").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_alert_offset_1h").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("new_reminder_repeat_alerts_toggle")
            .performScrollTo()
            .assertTextContains("Weekly, At event time, 1 hour before", substring = true)

        saveAllRootViewsScreenshot(File("/tmp/wave_n1365_editor_expanded.png"))

        // Collapsing hides controls while preserving the live summary
        composeRule.onNodeWithTag("new_reminder_repeat_alerts_toggle").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("new_reminder_repeat_alerts_toggle")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .assertTextContains("Weekly, At event time, 1 hour before", substring = true)
        composeRule.onNodeWithTag("new_reminder_repeat_WEEKLY").assertDoesNotExist()
        composeRule.onNodeWithTag("new_reminder_alerts_section").assertDoesNotExist()
    }

    @Test
    fun editMode_collapsesOnDefaultsAndAutoExpandsOnNonDefaultRecurrenceOrAlerts() {
        val existingEvent = fixedNow + 7_200_000L

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "Edit Reminder",
                    initialTitle = "Simple task",
                    initialType = ReminderType.CUSTOM,
                    initialEventEpochMillis = existingEvent,
                    initialRecurrenceRule = null,
                    initialAlertOffsetsMillis = listOf(0L),
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("new_reminder_repeat_alerts_toggle")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        composeRule.onNodeWithTag("new_reminder_repeat_NONE").assertDoesNotExist()
    }

    @Test
    fun editMode_autoExpandsWhenNonDefaultRecurrenceIsActive() {
        val existingEvent = fixedNow + 7_200_000L

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "Edit Reminder",
                    initialTitle = "Bi-weekly review",
                    initialType = ReminderType.CUSTOM,
                    initialEventEpochMillis = existingEvent,
                    initialRecurrenceRule = "FREQ=WEEKLY;INTERVAL=2",
                    initialAlertOffsetsMillis = listOf(0L),
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("new_reminder_repeat_alerts_toggle")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
            .assertTextContains("Repeats, At event time", substring = true)
        composeRule.onNodeWithTag("new_reminder_repeat_NONE").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun editMode_autoExpandsWhenNonDefaultAlertOffsetIsActive() {
        val existingEvent = fixedNow + 86_400_000L

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "Edit Reminder",
                    initialTitle = "Flight check-in",
                    initialType = ReminderType.TRAVEL,
                    initialEventEpochMillis = existingEvent,
                    initialRecurrenceRule = null,
                    initialAlertOffsetsMillis = listOf(0L, 3_600_000L),
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("new_reminder_repeat_alerts_toggle")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
            .assertTextContains("Does not repeat, At event time, 1 hour before", substring = true)
        composeRule.onNodeWithTag("new_reminder_alert_offset_1h").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun stickyFooter_remainsPinnedWhenBillAndCustomControlsExpandAndBodyScrolls() {
        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "New Reminder",
                    initialTitle = "Electricity Bill",
                    initialType = ReminderType.CUSTOM,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("new_reminder_type_BILL").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_preset_CUSTOM").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_repeat_alerts_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Scroll body down to bottom alert controls
        composeRule.onNodeWithTag("new_reminder_alert_add_custom_button").performScrollTo().assertIsDisplayed()

        // Header and sticky footer remain visible without scrolling them
        composeRule.onNodeWithTag("new_reminder_close_button").assertIsDisplayed()
        composeRule.onNodeWithTag("new_reminder_trigger_preview").assertIsDisplayed()
        composeRule.onNodeWithTag("new_reminder_save_button").assertIsDisplayed()

        val bodyBounds = composeRule.onNodeWithTag("new_reminder_form_body").fetchSemanticsNode().boundsInRoot
        val footerBounds = composeRule.onNodeWithTag("new_reminder_sticky_footer").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected sticky footer ($footerBounds) below scrollable form body ($bodyBounds)",
            footerBounds.top >= bodyBounds.bottom - 1f,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun narrowViewportAt200PercentFontScale_rendersHeaderBodyExpandedControlsAndFooterWithoutOverflow() {
        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "New Reminder",
                    initialTitle = "Pay electricity bill",
                    initialType = ReminderType.BILL,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("new_reminder_repeat_alerts_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()

        val sheetBounds = composeRule.onNodeWithTag("new_reminder_sheet").fetchSemanticsNode().boundsInRoot

        val pinnedTags =
            listOf(
                "new_reminder_close_button",
                "new_reminder_trigger_preview",
                "new_reminder_save_button",
            )
        pinnedTags.forEach { tag ->
            val bounds =
                composeRule
                    .onNodeWithTag(tag)
                    .assertIsDisplayed()
                    .fetchSemanticsNode()
                    .boundsInRoot
            assertTrue(
                "Pinned node $tag exceeded sheet horizontal bounds ($bounds vs $sheetBounds)",
                bounds.left >= sheetBounds.left - 1f && bounds.right <= sheetBounds.right + 1f,
            )
        }

        val scrollableTags =
            listOf(
                "new_reminder_type_section_header",
                "new_reminder_time_section_header",
                "new_reminder_repeat_alerts_toggle",
                "new_reminder_repeat_WEEKLY",
                "new_reminder_alert_offset_1h",
            )
        scrollableTags.forEach { tag ->
            val bounds =
                composeRule
                    .onNodeWithTag(tag)
                    .performScrollTo()
                    .assertIsDisplayed()
                    .fetchSemanticsNode()
                    .boundsInRoot
            assertTrue(
                "Scrollable node $tag exceeded sheet horizontal bounds ($bounds vs $sheetBounds)",
                bounds.left >= sheetBounds.left - 1f && bounds.right <= sheetBounds.right + 1f,
            )
        }

        saveAllRootViewsScreenshot(File("/tmp/wave_n1365_editor_320dp_2x.png"))
    }

    private fun saveAllRootViewsScreenshot(outputFile: File) {
        outputFile.parentFile?.mkdirs()
        val wmGlobalClass = Class.forName("android.view.WindowManagerGlobal")
        val wmGlobal = wmGlobalClass.getMethod("getInstance").invoke(null)
        val viewsField = wmGlobalClass.getDeclaredField("mViews").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val rootViews = (viewsField.get(wmGlobal) as List<View>).filter { it.width > 0 && it.height > 0 }
        assertTrue("Expected at least one rendered root view", rootViews.isNotEmpty())
        val base = rootViews.first()
        val bitmap = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        rootViews.forEach { view ->
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            canvas.save()
            canvas.translate(loc[0].toFloat(), loc[1].toFloat())
            view.draw(canvas)
            canvas.restore()
        }
        FileOutputStream(outputFile).use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }
}
