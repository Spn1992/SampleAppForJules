package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class JumpToLatestButtonTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun formatJumpToLatestBadgeCount_capsAboveMaximum() {
        assertEquals("1", formatJumpToLatestBadgeCount(1))
        assertEquals("999", formatJumpToLatestBadgeCount(JUMP_TO_LATEST_BADGE_MAX_COUNT))
        assertEquals("999+", formatJumpToLatestBadgeCount(JUMP_TO_LATEST_BADGE_MAX_COUNT + 1))
    }

    @Test
    fun jumpToLatestButton_preservesInteractiveSemanticsAndIsolatesPoliteLiveRegionSibling() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var unreadCount by mutableIntStateOf(0)
        var clickCount = 0

        composeRule.setContent {
            MySmsTheme {
                JumpToLatestButton(
                    unreadCount = unreadCount,
                    contentDescription =
                        if (unreadCount > 0) {
                            "Jump to latest messages, $unreadCount unread"
                        } else {
                            "Jump to latest messages"
                        },
                    onClick = { clickCount += 1 },
                    modifier = Modifier.testTag(OUTER_TAG),
                    buttonTestTag = BUTTON_TAG,
                    badgeTestTag = BADGE_TAG,
                    statusAnnouncementTestTag = STATUS_TAG,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(OUTER_TAG, useUnmergedTree = true)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        composeRule
            .onNodeWithTag(BUTTON_TAG)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .assertContentDescriptionEquals("Jump to latest messages")

        composeRule
            .onNodeWithTag(STATUS_TAG)
            .assertExists()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertEquals("", statusAnnouncementText())
        composeRule.onNodeWithTag(BADGE_TAG).assertDoesNotExist()

        composeRule.runOnIdle { unreadCount = 1 }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BUTTON_TAG)
            .assertContentDescriptionEquals("Jump to latest messages, 1 unread")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, clickCount)

        composeRule.onNodeWithTag(BADGE_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("1", useUnmergedTree = false).assertDoesNotExist()
        assertEquals(
            app.resources.getQuantityString(R.plurals.jump_to_latest_unread_announcement, 1, 1),
            statusAnnouncementText(),
        )
    }

    @Test
    fun jumpToLatestButton_throttlesBurstIncrementsIntoSingleCoalescedAnnouncement() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var unreadCount by mutableIntStateOf(0)

        composeRule.setContent {
            MySmsTheme {
                JumpToLatestButton(
                    unreadCount = unreadCount,
                    contentDescription = "Jump to latest messages",
                    onClick = {},
                    buttonTestTag = BUTTON_TAG,
                    statusAnnouncementTestTag = STATUS_TAG,
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals("", statusAnnouncementText())

        // 0 -> 1 announces immediately and starts the throttle cooldown window.
        composeRule.runOnIdle { unreadCount = 1 }
        composeRule.waitForIdle()
        val expectedOne = app.resources.getQuantityString(R.plurals.jump_to_latest_unread_announcement, 1, 1)
        assertEquals(expectedOne, statusAnnouncementText())

        // Rapid burst within cooldown (1 -> 2 -> 3) is suppressed until cooldown expires.
        composeRule.runOnIdle { unreadCount = 2 }
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        assertEquals(expectedOne, statusAnnouncementText())

        composeRule.runOnIdle { unreadCount = 3 }
        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.waitForIdle()
        assertEquals(expectedOne, statusAnnouncementText())

        // Once the cooldown window elapses, a single coalesced announcement for 3 is emitted.
        composeRule.mainClock.advanceTimeBy(JUMP_TO_LATEST_ANNOUNCEMENT_THROTTLE_MS)
        composeRule.waitForIdle()
        val expectedThree = app.resources.getQuantityString(R.plurals.jump_to_latest_unread_announcement, 3, 3)
        assertEquals(expectedThree, statusAnnouncementText())

        // After the subsequent cooldown window finishes idle, the next increment announces immediately.
        composeRule.mainClock.advanceTimeBy(JUMP_TO_LATEST_ANNOUNCEMENT_THROTTLE_MS)
        composeRule.waitForIdle()
        composeRule.runOnIdle { unreadCount = 4 }
        composeRule.waitForIdle()
        val expectedFour = app.resources.getQuantityString(R.plurals.jump_to_latest_unread_announcement, 4, 4)
        assertEquals(expectedFour, statusAnnouncementText())
    }

    @Test
    fun jumpToLatestButton_suppressesDuplicateAndDecreasingCountsAndClearsOnResetOrHide() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var unreadCount by mutableIntStateOf(0)
        var visible by mutableStateOf(true)
        var contentDescription by mutableStateOf("Jump to latest messages")

        composeRule.setContent {
            MySmsTheme {
                JumpToLatestButton(
                    unreadCount = unreadCount,
                    contentDescription = contentDescription,
                    onClick = {},
                    buttonTestTag = BUTTON_TAG,
                    statusAnnouncementTestTag = STATUS_TAG,
                    visible = visible,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle { unreadCount = 3 }
        composeRule.waitForIdle()
        val expectedThree = app.resources.getQuantityString(R.plurals.jump_to_latest_unread_announcement, 3, 3)
        assertEquals(expectedThree, statusAnnouncementText())

        // Recomposition with unchanged count does not alter or re-trigger announcement.
        composeRule.runOnIdle { contentDescription = "Jump to latest messages, updated label" }
        composeRule.mainClock.advanceTimeBy(JUMP_TO_LATEST_ANNOUNCEMENT_THROTTLE_MS + 100L)
        composeRule.waitForIdle()
        assertEquals(expectedThree, statusAnnouncementText())

        // Decreasing count (3 -> 2) does not announce a lower count.
        composeRule.runOnIdle { unreadCount = 2 }
        composeRule.mainClock.advanceTimeBy(JUMP_TO_LATEST_ANNOUNCEMENT_THROTTLE_MS + 100L)
        composeRule.waitForIdle()
        assertEquals(expectedThree, statusAnnouncementText())

        // Returning to 0 clears the live-region announcement silently.
        composeRule.runOnIdle { unreadCount = 0 }
        composeRule.waitForIdle()
        assertEquals("", statusAnnouncementText())

        // Rising again from 0 -> 1 announces immediately, then hiding clears silently while keeping node mounted.
        composeRule.runOnIdle { unreadCount = 1 }
        composeRule.waitForIdle()
        val expectedOne = app.resources.getQuantityString(R.plurals.jump_to_latest_unread_announcement, 1, 1)
        assertEquals(expectedOne, statusAnnouncementText())

        // Queue a burst during cooldown, then hide before cooldown expires: pending burst must be cancelled.
        composeRule.runOnIdle { unreadCount = 5 }
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.waitForIdle()
        composeRule.runOnIdle { visible = false }
        composeRule.mainClock.advanceTimeBy(JUMP_TO_LATEST_ANNOUNCEMENT_THROTTLE_MS + 100L)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BUTTON_TAG).assertDoesNotExist()
        composeRule
            .onNodeWithTag(STATUS_TAG)
            .assertExists()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertEquals("", statusAnnouncementText())
    }

    @Test
    fun jumpToLatestButton_handlesInitialMountWithPositiveUnreadAndSupportsCustomAnnouncementOverride() {
        var unreadCount by mutableIntStateOf(2)
        var customAnnouncement by mutableStateOf<String?>("2 new VIP messages")

        composeRule.setContent {
            MySmsTheme {
                JumpToLatestButton(
                    unreadCount = unreadCount,
                    contentDescription = "Jump to latest messages, 2 unread",
                    onClick = {},
                    buttonTestTag = BUTTON_TAG,
                    statusAnnouncementTestTag = STATUS_TAG,
                    unreadAnnouncement = customAnnouncement,
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals("2 new VIP messages", statusAnnouncementText())

        composeRule.runOnIdle {
            customAnnouncement = "4 new VIP messages"
            unreadCount = 4
        }
        composeRule.mainClock.advanceTimeBy(JUMP_TO_LATEST_ANNOUNCEMENT_THROTTLE_MS)
        composeRule.waitForIdle()

        assertEquals("4 new VIP messages", statusAnnouncementText())
    }

    private fun statusAnnouncementText(): String =
        composeRule
            .onNodeWithTag(STATUS_TAG)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.firstOrNull()
            .orEmpty()

    private companion object {
        const val OUTER_TAG = "jump_to_latest_outer"
        const val BUTTON_TAG = "jump_to_latest_button"
        const val BADGE_TAG = "jump_to_latest_badge"
        const val STATUS_TAG = "jump_to_latest_status"
    }
}
