package com.mysmsapp.privatesms.feature.scheduler

import android.content.Context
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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi")
class SchedulerCopyContrastAndReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun schedulerStatusBanner_reflowsCleanlyAt200PercentFontScaleOn320dpWidth() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        SchedulerScreen(
                            state =
                                SchedulerUiState(
                                    isLoading = false,
                                    statusMessage = "Scheduled message cancelled.",
                                    statusMessageDisplay = SchedulerStatusMessage.Cancelled,
                                    errorMessage = "Could not load scheduled messages right now.",
                                    errorMessageRes = R.string.scheduler_error_load,
                                    canRetryError = true,
                                ),
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("scheduler_error_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Unable to load scheduled messages. Tap Retry to try again.").assertIsDisplayed()
        composeRule.onNodeWithTag("scheduler_error_retry_button").assertIsDisplayed()
        composeRule.onNodeWithTag("scheduler_error_dismiss_button").assertIsDisplayed()
        val bannerBounds = composeRule.onNodeWithTag("scheduler_error_banner").getUnclippedBoundsInRoot()
        val retryBounds = composeRule.onNodeWithTag("scheduler_error_retry_button").getUnclippedBoundsInRoot()
        val dismissBounds = composeRule.onNodeWithTag("scheduler_error_dismiss_button").getUnclippedBoundsInRoot()
        assertTrue(
            "Retry button clipped past banner right edge: $retryBounds vs $bannerBounds",
            retryBounds.right <= bannerBounds.right,
        )
        assertTrue(
            "Dismiss button clipped past banner right edge: $dismissBounds vs $bannerBounds",
            dismissBounds.right <= bannerBounds.right,
        )
        composeRule.onNodeWithTag(SchedulerTestTags.SNACKBAR_HOST).assertIsDisplayed()
        composeRule.onNodeWithText("Scheduled message cancelled.").assertIsDisplayed()
    }

    @Test
    fun schedulerQueueCardBorder_meetsWcag3To1AcrossAllThemes() {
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
            val ratio = contrastRatio(resolvedExtended.controlBorder, resolvedScheme.surfaceContainerLow)
            assertTrue(
                "Expected controlBorder vs surfaceContainerLow >= 3.0:1 in $preference, got $ratio",
                ratio >= 3.0,
            )
        }
    }

    @Test
    fun schedulerStrings_useChannelNeutralPlainLanguageAndPreserveChannelBadges() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val channelNeutralCopy =
            listOf(
                context.getString(R.string.scheduler_fab_label),
                context.getString(R.string.scheduler_empty_body),
                context.getString(R.string.scheduler_attention_default_recipient),
                context.getString(R.string.scheduler_attention_sheet_body),
                context.getString(R.string.scheduler_edit_body_locked_note),
                context.getString(R.string.scheduler_cancel_route_title),
                context.getString(R.string.scheduler_cancel_route_body),
                context.getString(R.string.scheduler_error_retry_parts),
                context.getString(R.string.scheduler_error_cancel),
                context.getString(R.string.scheduler_error_update),
                context.getString(R.string.scheduler_status_cancelled),
                context.getString(R.string.scheduler_status_retrying_failed_parts),
                context.getString(R.string.scheduler_status_updated_format, "Tomorrow, 8:30 AM"),
                context.getString(R.string.scheduler_sheet_pause_subtitle),
                context.getString(R.string.scheduler_sheet_resume_subtitle),
            )
        val forbiddenTerms = listOf("sms", "alarm trigger", "clear alarms", "re-arm alarm", "segment")
        for (copy in channelNeutralCopy) {
            val lower = copy.lowercase()
            for (term in forbiddenTerms) {
                assertFalse("Expected channel-neutral plain language without '$term' in: $copy", lower.contains(term))
            }
        }
        assertEquals("Schedule message", context.getString(R.string.scheduler_fab_label))
        assertEquals("Cancel scheduled message?", context.getString(R.string.scheduler_cancel_route_title))
        assertEquals("MMS", context.getString(R.string.scheduler_mms_badge))
        assertEquals("Group MMS · 3 recipients", context.getString(R.string.scheduler_group_mms_badge_format, 3))
        assertEquals("Subject: Trip", context.getString(R.string.scheduler_mms_subject_format, "Trip"))
        assertEquals("Today · Sent (MMS)", context.getString(R.string.scheduler_sent_mms_format, "Today"))
        assertEquals(
            "Today · Sent (2 SMS parts)",
            context.resources.getQuantityString(R.plurals.scheduler_sent_sms_parts, 2, "Today", 2),
        )
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 1.0f)
    fun scheduledMmsSubject_keepsSingleLineEllipsisAtStandardScale() {
        val mmsItem =
            ScheduledQueueItemUiModel(
                scheduleUuid = "sched-mms-std",
                recipientTitle = "Alex Rivera",
                timingSubtitle = "Tomorrow 9:00 AM",
                bodyPreview = "Attached slides",
                isEditable = true,
                timingDisplay = ScheduledTimingDisplay.ExactTime("Tomorrow 9:00 AM"),
                isMms = true,
                mmsSubject = "Quarterly Board Planning Presentation and Financial Review Deck",
                attachmentCount = 1,
                groupRecipientCount = 1,
            )

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        SchedulerUiState(
                            isLoading = false,
                            canScheduleExactAlarms = true,
                            isDirectBootReady = true,
                            scheduledItems = listOf(mmsItem),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val layout = getTextLayoutResultByTag("scheduled_mms_subject_${mmsItem.scheduleUuid}")
        assertEquals("Expected single-line MMS subject at 1.0f", 1, layout.lineCount)
        assertTrue("Expected ellipsis on long MMS subject at 1.0f", layout.isLineEllipsized(0))
    }

    @Test
    @Config(qualifiers = "w320dp-h1600dp-xxhdpi", fontScale = 2.0f)
    fun scheduledMmsSubject_wrapsWithoutClippingOrEllipsisAt200PercentScale() {
        val mmsItem =
            ScheduledQueueItemUiModel(
                scheduleUuid = "sched-mms-scaled",
                recipientTitle = "Alex Rivera",
                timingSubtitle = "Tomorrow 9:00 AM",
                bodyPreview = "Attached slides",
                isEditable = true,
                timingDisplay = ScheduledTimingDisplay.ExactTime("Tomorrow 9:00 AM"),
                isMms = true,
                mmsSubject = "Quarterly Board Planning Presentation Deck",
                attachmentCount = 1,
                groupRecipientCount = 1,
            )

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        SchedulerUiState(
                            isLoading = false,
                            canScheduleExactAlarms = true,
                            isDirectBootReady = true,
                            scheduledItems = listOf(mmsItem),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val layout = getTextLayoutResultByTag("scheduled_mms_subject_${mmsItem.scheduleUuid}")
        assertEquals("Expected relaxed maxLines at 2.0f", Int.MAX_VALUE, layout.layoutInput.maxLines)
        assertTrue("Expected wrapped MMS subject at 2.0f, got ${layout.lineCount}", layout.lineCount > 1)
        assertFalse("Expected MMS subject without vertical overflow", layout.didOverflowHeight)
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected line $line not ellipsized", layout.isLineEllipsized(line))
            assertTrue(
                "Expected line $line within width (${layout.getLineRight(line)} <= ${layout.size.width})",
                layout.getLineRight(line) <= layout.size.width + 1f,
            )
        }
    }

    private fun getTextLayoutResultByTag(tag: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        val resolved =
            composeRule
                .onNodeWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layouts) == true
        assertTrue("Expected TextLayoutResult for tag '$tag'", resolved && layouts.isNotEmpty())
        return layouts.first()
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
