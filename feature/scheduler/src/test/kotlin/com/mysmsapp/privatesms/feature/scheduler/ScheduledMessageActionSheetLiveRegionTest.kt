package com.mysmsapp.privatesms.feature.scheduler

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ScheduledMessageActionSheetLiveRegionTest {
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
    fun rescheduleTimePreview_exposesPoliteLiveRegionUpdatesWithoutFocusAndKeepsAssertiveError() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "live-region-uuid-1",
                recipientTitle = "Rohan (+91 98201 44121)",
                scheduleSubtitle = "Today, 10:05 AM",
                bodyText = "See you soon",
                scheduledForEpochMillis = fixedNow + 5L * 60L * 1_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    openDirectlyInEditMode = true,
                    clockMillis = { fixedNow },
                    onDismiss = {},
                    onSaveEdit = { _, _, _ -> },
                    onConfirmCancel = {},
                )
            }
        }
        composeRule.waitForIdle()

        val previewNode = composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.TIME_PREVIEW)
        previewNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))
        val initialPreviewText = previewNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_PLUS_1H).performScrollTo().performClick()
        composeRule.waitForIdle()
        val updatedPreviewText = previewNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)
        assertNotEquals(initialPreviewText, updatedPreviewText)
        previewNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_KEEP).performScrollTo().performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_CUSTOM).performScrollTo().performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.ADJUST_MINUS_15M).performScrollTo().performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.PAST_TIME_ERROR)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
    }
}
