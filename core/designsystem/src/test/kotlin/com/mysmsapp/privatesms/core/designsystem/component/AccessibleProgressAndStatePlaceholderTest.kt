package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AccessibleProgressAndStatePlaceholderTest {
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
    fun `AccessibleProgressIndicator exposes Polite liveRegion and contentDescription for linear and circular`() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    AccessibleProgressIndicator(
                        contentDescription = "Uploading encrypted backup",
                        variant = AccessibleProgressIndicatorVariant.Linear,
                        progress = { 0.45f },
                        modifier = Modifier.fillMaxWidth().testTag("linear_progress"),
                    )
                    AccessibleProgressIndicator(
                        contentDescription = "Syncing borderless progress",
                        variant = AccessibleProgressIndicatorVariant.Linear,
                        progress = { 0.75f },
                        trackBorder = null,
                        modifier = Modifier.fillMaxWidth().testTag("linear_progress_borderless"),
                    )
                    AccessibleProgressIndicator(
                        contentDescription = "Loading attachment preview",
                        variant = AccessibleProgressIndicatorVariant.Circular,
                        color = Color.White,
                        trackColor = Color.DarkGray,
                        modifier = Modifier.testTag("circular_progress"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("linear_progress")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Uploading encrypted backup")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag("linear_progress_borderless")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Syncing borderless progress")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag("circular_progress")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Loading attachment preview")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun `AccessibleProgressIndicator Circular supports custom color, strokeWidth, contentDescription, and Polite liveRegion`() {
        composeRule.setContent {
            MySmsTheme {
                AccessibleProgressIndicator(
                    contentDescription = "Resetting encrypted database",
                    variant = AccessibleProgressIndicatorVariant.Circular,
                    color = Color.White,
                    strokeWidth = 2.dp,
                    modifier = Modifier.testTag("recovery_circular_spinner"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("recovery_circular_spinner")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Resetting encrypted database")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun `AccessibleProgressIndicator rejects blank contentDescription`() {
        assertThrows(IllegalArgumentException::class.java) {
            composeRule.setContent {
                MySmsTheme {
                    AccessibleProgressIndicator(contentDescription = "   ")
                }
            }
        }
    }

    @Test
    fun `AccessibleStatePlaceholder uses Polite for Loading and Assertive for Error with custom colors`() {
        var retryClicks = 0

        composeRule.setContent {
            MySmsTheme {
                Column {
                    AccessibleStatePlaceholder(
                        kind = AccessibleStatePlaceholderKind.Loading,
                        message = "Decrypting media attachment...",
                        containerColor = Color.Black,
                        contentColor = Color.White,
                        iconTint = Color.White,
                        modifier = Modifier.testTag("loading_placeholder"),
                    )
                    AccessibleStatePlaceholder(
                        kind = AccessibleStatePlaceholderKind.Error,
                        title = "Unable to open media",
                        message = "The encrypted attachment could not be decoded.",
                        icon = Icons.Outlined.BrokenImage,
                        containerColor = Color.Black,
                        contentColor = Color.White,
                        secondaryContentColor = Color.LightGray,
                        iconTint = Color.White,
                        actionLabel = "Retry",
                        onActionClick = { retryClicks += 1 },
                        actionTestTag = "error_retry_btn",
                        modifier = Modifier.testTag("error_placeholder"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("loading_placeholder")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag("error_placeholder")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        composeRule
            .onNodeWithTag("error_retry_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, retryClicks)
    }

    @Test
    fun `AccessibleStatePlaceholder keeps custom actionContent independently focusable`() {
        var customActionClicks = 0

        composeRule.setContent {
            MySmsTheme {
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Error,
                    message = "Viewer closed",
                    actionContent = {
                        OutlinedButton(
                            onClick = { customActionClicks += 1 },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("custom_action_btn"),
                        ) {
                            Text("Close")
                        }
                    },
                    modifier = Modifier.testTag("custom_action_placeholder"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("custom_action_placeholder")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        composeRule
            .onNodeWithTag("custom_action_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, customActionClicks)
    }

    @Test
    fun `AccessibleStatePlaceholder Empty kind exposes Polite liveRegion and optional heading title`() {
        var actionClicks = 0

        composeRule.setContent {
            MySmsTheme {
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Empty,
                    title = "No archived conversations",
                    titleIsHeading = true,
                    message = "Archived threads appear here.",
                    actionLabel = "Go to inbox",
                    onActionClick = { actionClicks += 1 },
                    actionTestTag = "empty_action_btn",
                    modifier = Modifier.testTag("empty_placeholder"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("empty_placeholder")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithText("No archived conversations")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag("empty_action_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, actionClicks)
    }

    @Test
    fun `AccessibleStatePlaceholder omits heading semantics on title by default`() {
        composeRule.setContent {
            MySmsTheme {
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Empty,
                    title = "No upcoming reminders",
                    message = "Reminders appear here when scheduled.",
                    modifier = Modifier.testTag("default_empty_placeholder"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("default_empty_placeholder")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithText("No upcoming reminders")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
    }

    @Test
    fun `ScheduleEmptyStateCard exposes Polite liveRegion, optional heading title, and actionContent`() {
        var actionClicks = 0

        composeRule.setContent {
            MySmsTheme {
                Column {
                    ScheduleEmptyStateCard(
                        title = "No scheduled messages",
                        body = "Queue a text to send later.",
                        cardTestTag = "schedule_empty_card",
                        actionContent = {
                            PrivateSmsOutlinedButton(
                                onClick = { actionClicks += 1 },
                                modifier = Modifier.testTag("schedule_empty_cta"),
                            ) {
                                Text("Schedule message")
                            }
                        },
                    )
                    ScheduleEmptyStateCard(
                        title = "No reminders queued",
                        body = "Add a reminder to see it here.",
                        cardTestTag = "schedule_empty_heading_card",
                        titleIsHeading = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("schedule_empty_card")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithText("No scheduled messages")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithText("No reminders queued")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag("schedule_empty_cta")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, actionClicks)
    }

    @Test
    fun `AccessibleListEmptyState merges heading and body in Polite liveRegion while keeping actions focusable`() {
        var actionClicks = 0

        composeRule.setContent {
            MySmsTheme {
                AccessibleListEmptyState(
                    icon = Icons.Outlined.Block,
                    title = "No matching block rules",
                    message = "Clear your filter to view all rules.",
                    modifier = Modifier.fillMaxWidth().testTag("list_empty_state"),
                ) {
                    OutlinedButton(
                        onClick = { actionClicks += 1 },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("list_empty_action_btn"),
                    ) {
                        Text("Clear filter")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("list_empty_state").assertIsDisplayed()

        // The merged column exposes Polite liveRegion and includes heading + body text.
        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()

        composeRule
            .onNodeWithText("No matching block rules", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithText("Clear your filter to view all rules.", useUnmergedTree = true)
            .assertIsDisplayed()

        // Action button must remain outside the merged liveRegion node and independently clickable.
        composeRule
            .onNodeWithTag("list_empty_action_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()

        assertEquals(1, actionClicks)
    }

    @Test
    fun `AccessibleListEmptyState renders without actionContent`() {
        composeRule.setContent {
            MySmsTheme {
                AccessibleListEmptyState(
                    icon = Icons.Outlined.Shield,
                    title = "No quarantined messages",
                    message = "Blocked messages appear here.",
                    modifier = Modifier.fillMaxWidth().testTag("list_empty_no_action"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("list_empty_no_action").assertIsDisplayed()
        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()
        composeRule
            .onNodeWithText("No quarantined messages", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Blocked messages appear here.", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun `AccessibleSearchEmptyStateCard merges heading and body in Polite liveRegion while keeping action focusable`() {
        var clearClicks = 0

        composeRule.setContent {
            MySmsTheme {
                AccessibleSearchEmptyStateCard(
                    title = "No matching messages",
                    message = "Try a different keyword or clear your search.",
                    modifier = Modifier.testTag("search_empty_card"),
                ) {
                    OutlinedButton(
                        onClick = { clearClicks += 1 },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("search_empty_clear_btn"),
                    ) {
                        Text("Clear search")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("search_empty_card")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()

        composeRule
            .onNodeWithText("No matching messages", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithText("Try a different keyword or clear your search.", useUnmergedTree = true)
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag("search_empty_clear_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()

        assertEquals(1, clearClicks)
    }

    @Test
    fun `AccessibleSearchEmptyStateCard renders without actionContent`() {
        composeRule.setContent {
            MySmsTheme {
                AccessibleSearchEmptyStateCard(
                    title = "No matching items",
                    message = "Adjust your filters to see results.",
                    modifier = Modifier.testTag("search_empty_no_action"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("search_empty_no_action").assertIsDisplayed()
        composeRule
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()
        composeRule
            .onNodeWithText("No matching items", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Adjust your filters to see results.", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun `AccessibleInlineStatusText exposes Polite liveRegion by default and supports opting out`() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    AccessibleInlineStatusText(
                        text = "No eligible transactions available to link.",
                        modifier = Modifier.testTag("inline_status_polite"),
                    )
                    AccessibleInlineStatusText(
                        text = "Static helper caption.",
                        liveRegionMode = null,
                        modifier = Modifier.testTag("inline_status_static"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("inline_status_polite")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag("inline_status_static")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
    }

    @Test
    fun `AccessibleInlineStatusText supports Error tone with Polite liveRegion and neutral default`() {
        lateinit var scheme: ColorScheme
        composeRule.setContent {
            MySmsTheme {
                scheme = MaterialTheme.colorScheme
                Column {
                    AccessibleInlineStatusText(
                        text = "Warning message",
                        modifier = Modifier.testTag("inline_status_neutral"),
                    )
                    AccessibleInlineStatusText(
                        text = "Warning message",
                        tone = AccessibleInlineStatusTone.Error,
                        modifier = Modifier.testTag("inline_status_error"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(scheme.onSurfaceVariant, AccessibleInlineStatusTone.Neutral.defaultColor(scheme))
        assertEquals(scheme.error, AccessibleInlineStatusTone.Error.defaultColor(scheme))
        composeRule
            .onNodeWithTag("inline_status_error")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        val neutralBitmap = composeRule.onNodeWithTag("inline_status_neutral").captureToImage().asAndroidBitmap()
        val errorBitmap = composeRule.onNodeWithTag("inline_status_error").captureToImage().asAndroidBitmap()
        assertFalse(neutralBitmap.sameAs(errorBitmap))
    }
}
