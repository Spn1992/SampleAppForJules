package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN2DualSimEmptyStateTest {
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
    fun inboxEmptyThreadsCard_allMessagesWithActiveSimFilterShowsSimExplanationAndResetButton() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var resetClicks = 0

        composeRule.setContent {
            MySmsTheme {
                InboxEmptyThreadsCard(
                    activeFilterLabel = "All Messages",
                    isAllMessagesSelected = true,
                    unreadOnly = false,
                    isSimFilterActive = true,
                    activeSimFilterLabel = "SIM 2 · Jio",
                    onShowAllClick = { resetClicks += 1 },
                )
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.inbox_empty_sim_title, "All Messages", "SIM 2 · Jio"))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_empty_sim_subtitle, "SIM 2 · Jio"))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("inbox_empty_view_all_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, resetClicks)
    }

    @Test
    fun inboxEmptyThreadsCard_allMessagesWithActiveSimFilterWithoutLabelUsesFallbackAndShowsResetButton() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var resetClicks = 0

        composeRule.setContent {
            MySmsTheme {
                InboxEmptyThreadsCard(
                    activeFilterLabel = "All Messages",
                    isAllMessagesSelected = true,
                    unreadOnly = false,
                    isSimFilterActive = true,
                    activeSimFilterLabel = null,
                    onShowAllClick = { resetClicks += 1 },
                )
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.inbox_empty_selected_sim_title, "All Messages"))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_empty_selected_sim_subtitle))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("inbox_empty_view_all_button")
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, resetClicks)
    }

    @Test
    fun inboxEmptyThreadsCard_allMessagesWithoutSimOrUnreadFilterHidesResetButton() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        composeRule.setContent {
            MySmsTheme {
                InboxEmptyThreadsCard(
                    activeFilterLabel = "All Messages",
                    isAllMessagesSelected = true,
                    unreadOnly = false,
                    isSimFilterActive = false,
                    activeSimFilterLabel = null,
                    onShowAllClick = {},
                )
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.inbox_empty_title, "All Messages"))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("inbox_empty_view_all_button")
            .assertDoesNotExist()
    }

    @Test
    fun inboxEmptyThreadsCard_isolatesPoliteLiveRegionFromViewAllButtonAndPreservesHeading() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        composeRule.setContent {
            MySmsTheme {
                InboxEmptyThreadsCard(
                    activeFilterLabel = "Unread",
                    isAllMessagesSelected = false,
                    unreadOnly = true,
                    onShowAllClick = {},
                    modifier = Modifier.testTag("inbox_empty_card_root"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("inbox_empty_card_root")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val statusNode =
            composeRule
                .onNodeWithTag("inbox_empty_threads_status")
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertTrue(statusNode.hasNoClickableDescendants())

        composeRule
            .onNodeWithText(context.getString(R.string.inbox_empty_unread_title, "Unread"), useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag("inbox_empty_view_all_button")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
    }

    private fun SemanticsNode.hasNoClickableDescendants(): Boolean =
        children.all { child ->
            SemanticsActions.OnClick !in child.config && child.hasNoClickableDescendants()
        }
}
