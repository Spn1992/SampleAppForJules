package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN758InboxLiveRegionSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun mmsDownloadFailedBubble_isolatesLiveRegionFromRetryButton() {
        var retryClicks = 0
        composeRule.setContent {
            MySmsTheme {
                IncomingMmsDownloadStatusCard(
                    mmsMeta =
                        MmsMessageMeta(
                            mmsId = 42L,
                            downloadState = MmsDownloadState.RETRYABLE_FAILURE,
                            messageSizeBytes = 128_000L,
                            simLabel = "SIM 1",
                        ),
                    shape = RoundedCornerShape(16.dp),
                    onRetryMmsDownload = { retryClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("mms_download_failed_bubble_42")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val liveNode =
            composeRule
                .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .fetchSemanticsNode()
        assertTrue(liveNode.hasNoClickableDescendants())

        composeRule
            .onNodeWithTag("retry_mms_download_42")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, retryClicks)
    }

    @Test
    fun incomingOtpCopyChip_keepsRoleButtonOutsideSeparatePoliteStatusNode() {
        var copied by mutableStateOf(false)
        composeRule.setContent {
            MySmsTheme {
                IncomingOtpCopyChip(
                    messageId = "msg-otp-1",
                    otpCode = "482910",
                    otpCopied = copied,
                    onClick = { copied = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("copy_otp_chip_msg-otp-1")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        composeRule.waitForIdle()

        val statusNode =
            composeRule
                .onNodeWithTag("copy_otp_chip_status_msg-otp-1")
                .assertExists()
                .assertHasNoClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertTrue(statusNode.hasNoClickableDescendants())
        val description =
            statusNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertTrue("Expected copied confirmation in status node, got: $description", description.contains("482910"))
    }

    @Test
    fun quotedReplyPreviewBanner_isolatesLiveRegionFromDismissButton() {
        var dismissClicks = 0
        composeRule.setContent {
            MySmsTheme {
                QuotedReplyPreviewBanner(
                    target =
                        QuotedReplyTarget(
                            messageId = "m1",
                            senderLabel = "Alice",
                            previewText = "See you at 5pm",
                        ),
                    onDismiss = { dismissClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_quoted_reply_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val liveNode =
            composeRule
                .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .fetchSemanticsNode()
        assertTrue(liveNode.hasNoClickableDescendants())

        composeRule
            .onNodeWithTag("conversation_quoted_reply_dismiss_button")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, dismissClicks)
    }

    @Test
    fun editingFailedMessageBanner_isolatesLiveRegionFromDismissButton() {
        var dismissClicks = 0
        composeRule.setContent {
            MySmsTheme {
                EditingFailedMessageBanner(
                    target =
                        EditingFailedMessageTarget(
                            messageId = "sms:42",
                            providerUri = "content://sms/42",
                            originalBody = "Original failed message body",
                        ),
                    onDismiss = { dismissClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_edit_failed_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val liveNode =
            composeRule
                .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .fetchSemanticsNode()
        assertTrue(liveNode.hasNoClickableDescendants())

        composeRule
            .onNodeWithTag("conversation_edit_failed_dismiss_button")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, dismissClicks)
    }

    @Test
    fun threadSearchTruncatedBanner_isolatesLiveRegionFromContinueButton() {
        var continueClicks = 0
        composeRule.setContent {
            MySmsTheme {
                ThreadSearchFullHistoryBanner(
                    isSearchingFullHistory = false,
                    isLoadingOlderMessages = false,
                    isJumpLoadCapped = false,
                    isSearchTruncated = true,
                    onLoadOlderClick = {},
                    onContinueSearchClick = { continueClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_thread_search_truncated")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val liveNode =
            composeRule
                .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .fetchSemanticsNode()
        assertTrue(liveNode.hasNoClickableDescendants())

        composeRule
            .onNodeWithTag("conversation_thread_search_continue")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, continueClicks)
    }

    @Test
    fun roleBannerNotDefault_isolatesLiveRegionFromActionButton() {
        composeRule.setContent {
            MySmsTheme {
                DefaultSmsRoleBanner(
                    isDefaultSmsApp = false,
                    inventory = sampleVaultTrashInventory(),
                    onOpenGuidedOffboarding = {},
                    onRequestDefaultSmsRole = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("role_banner_not_default")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        val notDefaultLive =
            composeRule
                .onNodeWithTag("role_banner_not_default_status")
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertTrue(notDefaultLive.hasNoClickableDescendants())
    }

    @Test
    fun roleBannerOffboardingGuard_isolatesLiveRegionFromButtons() {
        composeRule.setContent {
            MySmsTheme {
                DefaultSmsRoleBanner(
                    isDefaultSmsApp = true,
                    inventory = sampleVaultTrashInventory(),
                    onOpenGuidedOffboarding = {},
                    onRequestDefaultSmsRole = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("role_banner_offboarding_guard")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        val guardLive =
            composeRule
                .onNodeWithTag("role_banner_offboarding_guard_status")
                .assertExists()
                .assertHasNoClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertTrue(guardLive.hasNoClickableDescendants())
        composeRule
            .onNodeWithTag("role_banner_open_offboarding_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag("role_banner_offboarding_toggle_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
    }

    private fun sampleVaultTrashInventory(): VaultTrashInventory =
        VaultTrashInventory(
            vaultConversationCount = 1,
            vaultMessageCount = 2,
            vaultMmsPhotoCount = 0,
            isVaultBiometricLocked = false,
            recycleBinMessageCount = 1,
            recycleBinMmsCount = 0,
            recycleBinLeadItemTitle = null,
            hiddenThreads = emptyList(),
        )

    private fun SemanticsNode.hasNoClickableDescendants(): Boolean =
        children.all { child ->
            SemanticsActions.OnClick !in child.config && child.hasNoClickableDescendants()
        }
}
