package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveJm1InboxA11yAndCleanupTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun allMessagesScreen_emptyStateTitleExposesHeadingSemantics() {
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = emptyList(),
                    highlightedSmsId = null,
                )
            }
        }

        composeRule
            .onNodeWithText("No matching messages yet")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun defaultSmsRoleBanner_offboardingGuardExposesPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                DefaultSmsRoleBanner(
                    isDefaultSmsApp = true,
                    inventory =
                        VaultTrashInventory(
                            vaultConversationCount = 2,
                            vaultMessageCount = 5,
                            vaultMmsPhotoCount = 0,
                            isVaultBiometricLocked = false,
                            recycleBinMessageCount = 1,
                            recycleBinMmsCount = 0,
                            recycleBinLeadItemTitle = null,
                            hiddenThreads = emptyList(),
                        ),
                    onOpenGuidedOffboarding = {},
                    onRequestDefaultSmsRole = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("role_banner_offboarding_guard")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag("role_banner_offboarding_guard_status")
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun conversationTopBar_singleSenderAvatarMeets48dpTouchTarget() {
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919876543210"),
                            contactDisplayName = "Aarav Sharma",
                            contactLookupKey = "lookup-aarav",
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                        ),
                )
            }
        }

        composeRule
            .onNodeWithTag("conversation_top_bar_avatar")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun conversationTopBar_groupAvatarBadgeMeets48dpWidth() {
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("Family Group"),
                            isGroupMmsThread = true,
                            groupParticipants =
                                listOf(
                                    GroupParticipantUiModel(address = "+919800000001", displayName = "Aarav"),
                                    GroupParticipantUiModel(address = "+919800000002", displayName = "Meera"),
                                ),
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                        ),
                )
            }
        }

        composeRule
            .onNodeWithTag("conversation_group_avatar_badge")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }
}
