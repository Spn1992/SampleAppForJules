package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenTopBarAndSectionHeaderTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun screenTopBar_exposesHeadingOnTitleOnly_andPreservesBackAndTrailingControls() {
        var backClicks = 0
        var actionClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ScreenTopBar(
                    title = "Vault & Recycle Bin",
                    subtitle = "Encrypted local storage",
                    onNavigateBack = { backClicks++ },
                    backContentDescription = "Navigate back",
                    backButtonTestTag = "nav_back_button",
                    trailingActions = {
                        TextButton(onClick = { actionClicks++ }) {
                            Text("Empty bin")
                        }
                    },
                )
            }
        }

        composeRule
            .onNodeWithText("Vault & Recycle Bin")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithText("Encrypted local storage")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))

        composeRule.onNodeWithTag("nav_back_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithContentDescription("Navigate back").assertIsDisplayed()
        composeRule.onNodeWithText("Empty bin").assertIsDisplayed().performClick()

        assertEquals(1, backClicks)
        assertEquals(1, actionClicks)
    }

    @Test
    fun screenTopBar_withLeadingIconAndSectionHeader_exposeHeadingSemantics() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    ScreenTopBar(
                        title = "Smart Reminders",
                        subtitle = "Synced offline",
                        leadingContent = {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsActive,
                                contentDescription = null,
                            )
                        },
                    )
                    SectionHeader(title = "Settled Activity")
                }
            }
        }

        composeRule
            .onNodeWithText("Smart Reminders")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithText("Synced offline")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithText("Settled Activity")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun screenTopBar_unifiedClickableHeader_has48dpTargetSingleClickAndHeadingSemantics() {
        var titleClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ScreenTopBar(
                    title = "Aarav Mehta",
                    subtitle = "+91 98111 22334",
                    titleTestTag = "clickable_top_bar_title",
                    subtitleTestTag = "clickable_top_bar_subtitle",
                    onTitleClick = { titleClicks++ },
                    titleClickLabel = "Open contact details",
                )
            }
        }

        val clickableNodes =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick), useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertEquals(1, clickableNodes.size)

        val headerNode = composeRule.onNodeWithText("Aarav Mehta")
        headerNode
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .performClick()
        assertEquals(1, titleClicks)

        composeRule
            .onNodeWithTag("clickable_top_bar_title", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag("clickable_top_bar_subtitle", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
    }

    @Test
    fun screenTopBar_clickableHeaderWithCustomSubtitleContent_isolatesSubtitleAndMeets48dpHeight() {
        var titleClicks = 0
        var participantsClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ScreenTopBar(
                    title = "Family Group",
                    titleTestTag = "group_title",
                    onTitleClick = { titleClicks++ },
                    titleClickLabel = "Edit group info",
                    subtitleContent = {
                        TextButton(
                            onClick = { participantsClicks++ },
                            modifier = Modifier.testTag("group_participants_btn"),
                        ) {
                            Text("4 participants")
                        }
                    },
                )
            }
        }

        composeRule
            .onNodeWithTag("group_title")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .performClick()

        composeRule
            .onNodeWithTag("group_participants_btn")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
            .performClick()

        assertEquals(1, titleClicks)
        assertEquals(1, participantsClicks)
    }
}
