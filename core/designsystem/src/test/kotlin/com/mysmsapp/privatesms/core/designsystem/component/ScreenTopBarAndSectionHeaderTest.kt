package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
}
