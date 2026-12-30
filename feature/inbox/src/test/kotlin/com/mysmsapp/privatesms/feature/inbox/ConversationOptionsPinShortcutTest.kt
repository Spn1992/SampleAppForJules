package com.mysmsapp.privatesms.feature.inbox

import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationOptionsPinShortcutTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun optionsSheet_showsAddToHomeScreenRowWhenSupportedAndInvokesCallbackAndDismiss() {
        var dismissCount = 0
        var pinCount = 0

        composeRule.setContent {
            MySmsTheme {
                ConversationOptionsSheet(
                    isGroupMmsThread = false,
                    canSelectMessages = true,
                    triageActions =
                        ConversationTopBarTriageActions(
                            onAddToHomeScreen = { pinCount += 1 },
                        ),
                    onDismiss = { dismissCount += 1 },
                    onOpenThreadGallery = {},
                    onRenameGroup = {},
                    onSelectMessages = {},
                    onOpenDetailsAndPrivacy = {},
                    onMoveConversationToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_menu_add_to_home_screen")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
        assertEquals(1, pinCount)
    }

    @Test
    fun optionsSheet_hidesAddToHomeScreenRowWhenCallbackIsNull() {
        composeRule.setContent {
            MySmsTheme {
                ConversationOptionsSheet(
                    isGroupMmsThread = false,
                    canSelectMessages = true,
                    triageActions =
                        ConversationTopBarTriageActions(
                            onAddToHomeScreen = null,
                        ),
                    onDismiss = {},
                    onOpenThreadGallery = {},
                    onRenameGroup = {},
                    onSelectMessages = {},
                    onOpenDetailsAndPrivacy = {},
                    onMoveConversationToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_menu_add_to_home_screen")
            .assertDoesNotExist()
    }
}
