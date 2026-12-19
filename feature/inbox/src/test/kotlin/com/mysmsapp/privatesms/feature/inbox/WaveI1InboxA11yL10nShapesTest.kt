package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
class WaveI1InboxA11yL10nShapesTest {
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
    fun mapOutboundSmsFailureMessage_neverLeaksRawExceptionOrTechnicalJargon() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resolve: (Int, String) -> String = { resId, _ -> context.getString(resId) }

        val rawSamples =
            listOf(
                "android.database.sqlite.SQLiteException: database is locked (code 5)",
                "java.lang.NullPointerException: Attempt to invoke virtual method",
                "IllegalStateException: Binder transaction failed",
                "One or more messages failed to send",
                "",
                null,
            )
        rawSamples.forEach { raw ->
            val mapped = LiveConversationViewModel.mapOutboundSmsFailureMessage(raw, resolve)
            assertEquals(context.getString(R.string.inbox_sms_send_failed_preserved), mapped)
            assertFalse("Must not leak raw exception details: $mapped", mapped.contains("Exception"))
            assertFalse("Must not leak SQLite jargon: $mapped", mapped.contains("SQLite", ignoreCase = true))
            assertFalse("Must not leak Binder jargon: $mapped", mapped.contains("Binder", ignoreCase = true))
        }

        assertEquals(
            context.getString(R.string.inbox_sms_send_failed_default_role),
            LiveConversationViewModel.mapOutboundSmsFailureMessage("Default SMS role required", resolve),
        )
        assertEquals(
            context.getString(R.string.inbox_sms_send_failed_missing_fields),
            LiveConversationViewModel.mapOutboundSmsFailureMessage("Missing recipient or message text", resolve),
        )
        assertEquals(
            context.getString(R.string.inbox_sms_send_failed_no_signal),
            LiveConversationViewModel.mapOutboundSmsFailureMessage("Radio off / airplane mode", resolve),
        )
        assertEquals(
            context.getString(R.string.inbox_sms_send_failed_permission),
            LiveConversationViewModel.mapOutboundSmsFailureMessage("SecurityException: SEND_SMS", resolve),
        )
    }

    @Test
    fun pluralResourcesAndUnansweredNudge_formatSingularAndPluralCorrectly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resources = context.resources

        assertEquals("Deleted 1 message", resources.getQuantityString(R.plurals.inbox_batch_deleted_summary, 1, 1))
        assertEquals("Deleted 4 messages", resources.getQuantityString(R.plurals.inbox_batch_deleted_summary, 4, 4))
        assertEquals("Starred 1 message", resources.getQuantityString(R.plurals.inbox_batch_starred_summary, 1, 1))
        assertEquals("Starred 3 messages", resources.getQuantityString(R.plurals.inbox_batch_starred_summary, 3, 3))
        assertEquals(
            "Removed star from 1 message",
            resources.getQuantityString(R.plurals.inbox_batch_unstarred_summary, 1, 1),
        )
        assertEquals(
            "Removed star from 2 messages",
            resources.getQuantityString(R.plurals.inbox_batch_unstarred_summary, 2, 2),
        )
        assertEquals(
            "Cleared 1 spam message",
            resources.getQuantityString(R.plurals.inbox_cleared_spam_summary, 1, 1),
        )
        assertEquals(
            "Cleared 5 spam messages",
            resources.getQuantityString(R.plurals.inbox_cleared_spam_summary, 5, 5),
        )

        val nowMs = 1_765_000_000_000L
        val oneDayMs = 24L * 60L * 60L * 1000L
        val replyOneDay =
            UnansweredNudgeEvaluator.evaluate(
                input =
                    UnansweredNudgeInput(
                        threadKey = "t1",
                        category = SmsCategory.PERSONAL,
                        latestMessageId = "m1",
                        latestMessageTimestampMs = nowMs - oneDayMs,
                        isLatestMessageOutbound = false,
                    ),
                nowMillis = nowMs,
                resources = resources,
            )
        assertNotNull(replyOneDay)
        assertEquals("Received 1 day ago · Reply?", replyOneDay!!.label)
        assertEquals("Reply nudge: received 1 day ago", replyOneDay.contentDescription)

        val followUpThreeDays =
            UnansweredNudgeEvaluator.evaluate(
                input =
                    UnansweredNudgeInput(
                        threadKey = "t2",
                        category = SmsCategory.PERSONAL,
                        latestMessageId = "m2",
                        latestMessageTimestampMs = nowMs - (3L * oneDayMs),
                        isLatestMessageOutbound = true,
                    ),
                nowMillis = nowMs,
                resources = resources,
            )
        assertNotNull(followUpThreeDays)
        assertEquals("Sent 3 days ago · Follow up?", followUpThreeDays!!.label)
        assertEquals("Follow-up nudge: sent 3 days ago", followUpThreeDays.contentDescription)
    }

    @Test
    fun mmsMediaViewerStringsAndShareIntent_useLocalizedResources() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Unable to load photo", context.getString(R.string.inbox_photo_viewer_load_failed))
        assertEquals("MMS photo", context.getString(R.string.inbox_photo_viewer_default_cd))
        assertEquals("Share photo", context.getString(R.string.inbox_photo_viewer_share_chooser_title))

        val partUri = Uri.parse("content://mms/part/10")
        val part =
            ThreadMmsPart(
                partId = 10L,
                contentType = "image/jpeg",
                partUri = partUri,
                filename = "sunset.jpg",
            )
        val shareIntent =
            buildMmsMediaLaunchIntent(
                context = context,
                part = part,
                contentUri = partUri,
                normalizedMime = "image/jpeg",
                action = MmsMediaAction.SHARE,
            )
        assertEquals(Intent.ACTION_CHOOSER, shareIntent.action)
        assertEquals(
            context.getString(R.string.inbox_photo_viewer_share_chooser_title),
            shareIntent.getCharSequenceExtra(Intent.EXTRA_TITLE)?.toString(),
        )
    }

    @Test
    fun waveI1Banners_reflowActionButtonsAt200PercentFontScaleAnd320dp() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        ConversationMoveRuleScreen(
                            state =
                                ConversationMoveUiState(
                                    threadHeader = TraiHeaderParser.parse("+15550001111"),
                                    messages = emptyList(),
                                    selectedMessageId = null,
                                    activeSheetMode = ActiveSheetMode.NONE,
                                    replyDraft = "Hello",
                                    mmsStatusMessage = "Failed to send message. Your draft was preserved so you can retry.",
                                    canRetryReplySend = true,
                                    scheduleConfirmationMessage = "Scheduled SMS for Tomorrow 9:00 AM.",
                                ),
                            onBackClick = {},
                            onSendReply = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("conversation_mms_status_retry_button").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_open_scheduler_button").assertIsDisplayed()
    }

    @Test
    fun waveI1GroupAvatarAndMmsSendButton_avoidClippingAt200PercentFontScaleAnd320dp() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        ConversationMoveRuleScreen(
                            state =
                                ConversationMoveUiState(
                                    threadHeader = TraiHeaderParser.parse("Family Group"),
                                    isGroupMmsThread = true,
                                    groupParticipants =
                                        listOf(
                                            GroupParticipantUiModel(
                                                address = "+15550001111",
                                                displayName = "Alice Lee",
                                            ),
                                            GroupParticipantUiModel(
                                                address = "+15550002222",
                                                displayName = "Bob Ray",
                                            ),
                                        ),
                                    messages = emptyList(),
                                    selectedMessageId = null,
                                    activeSheetMode = ActiveSheetMode.NONE,
                                    replyDraft = "Hello everyone",
                                ),
                            onBackClick = {},
                            onSendReply = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("conversation_group_avatar_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_send_mms_badge", useUnmergedTree = true).assertIsDisplayed()

        val avatarBounds = composeRule.onNodeWithTag("conversation_group_avatar_badge").getUnclippedBoundsInRoot()
        assertTrue("Group avatar badge height should scale to >= 56dp at 200%, was ${avatarBounds.height}", avatarBounds.height >= 56.dp)
        val sendBounds = composeRule.onNodeWithTag("conversation_send_button").getUnclippedBoundsInRoot()
        assertTrue("Send button width should be >= 48dp, was ${sendBounds.width}", sendBounds.width >= 48.dp)
        assertTrue("Send button height should be >= 48dp, was ${sendBounds.height}", sendBounds.height >= 48.dp)
    }

    @Test
    fun waveI1SecondaryBarsAndDialogs_reflowCleanlyAt200PercentFontScaleAnd320dp() {
        val inventory =
            VaultTrashInventory(
                vaultConversationCount = 2,
                vaultMessageCount = 8,
                vaultMmsPhotoCount = 1,
                isVaultBiometricLocked = true,
                recycleBinMessageCount = 5,
                recycleBinMmsCount = 0,
                recycleBinLeadItemTitle = "Deleted note",
                hiddenThreads = emptyList(),
            )
        val undoAction =
            ConversationUndoAction.BatchStar(
                messageIds = setOf("m1"),
                appliedStarred = true,
                summaryMessage = "Starred 1 message",
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Column(modifier = Modifier.width(320.dp)) {
                        ConversationUndoBanner(action = undoAction, onUndo = {}, onDismiss = {})
                        ConversationTextSizeControlBar(chatFontScale = 1.2f, onScaleChange = {}, onClose = {})
                        ConversationThreadSearchTopBar(
                            query = "hello",
                            matchCount = 1,
                            activeMatchIndex = 0,
                            hasMoreOlderMessages = true,
                            isLoadingOlderMessages = false,
                            onQueryChange = {},
                            onCloseClick = {},
                            onPreviousMatchClick = {},
                            onNextMatchClick = {},
                            onLoadOlderClick = {},
                        )
                        DefaultSmsRoleBanner(
                            isDefaultSmsApp = true,
                            inventory = inventory,
                            onRequestDefaultSmsRole = {},
                            onOpenGuidedOffboarding = {},
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithTag("conversation_undo_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_undo_dismiss_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_text_size_value").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_text_size_reset_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_thread_search_load_older").assertIsDisplayed()
        composeRule.onNodeWithTag("role_banner_open_offboarding_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("role_banner_offboarding_toggle_btn").assertIsDisplayed()
    }

    @Test
    fun galleryDialog_usesScrollableTabsReadableAt200PercentFontScaleAnd320dp() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        ConversationThreadGalleryDialog(
                            threadTitle = "Alex",
                            content = ThreadGalleryContent(),
                            isLoading = false,
                            onDismiss = {},
                            onOpenPhoto = { _, _ -> },
                            onOpenMediaFile = {},
                            onOpenLink = {},
                            onShowInChat = {},
                            onUnstarMessage = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("thread_gallery_tab_media").assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_tab_links").assertIsDisplayed()
        composeRule.onNodeWithText("Media").assertIsDisplayed()
        composeRule.onNodeWithText("Links").assertIsDisplayed()
    }
}
