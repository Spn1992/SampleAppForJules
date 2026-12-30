package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationSnoozeExpiryTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun liveConversationViewModel_unansweredNudgesRespectSnoozeExpiryAcrossLoadDraftRestoreAndRefresh() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val nowMillis = System.currentTimeMillis()
                val overdueTimestamp = nowMillis - 2 * 24 * 60 * 60 * 1000L
                val sender = "+919820144801"
                val threadId = 801L
                val overdueMessage =
                    ThreadSmsRecord(
                        providerId = 8011L,
                        threadId = threadId,
                        address = sender,
                        body = "Can you confirm our dinner time?",
                        timestampEpochMs = overdueTimestamp,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                val futureSnoozeUntil = nowMillis + 3_600_000L
                val snoozeKey = PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(threadId, sender).first()
                db.appMetadataDao().upsertValue(snoozeKey, futureSnoozeUntil.toString(), nowMillis)

                val viewModel =
                    LiveConversationViewModel(
                        scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
                        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao()),
                        telephonyThreadRepository =
                            FakeInMemoryTelephonyThreadRepository(
                                listOf(overdueMessage),
                                resolvedThreadId = threadId,
                            ),
                        outboundSmsCustodyHandler = createNoOpCustodyHandler(context),
                        appMetadataDao = db.appMetadataDao(),
                        starredMessageDao = db.starredMessageDao(),
                        threadTriageStateDao = db.threadTriageStateDao(),
                        conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                        ioDispatcher = Dispatchers.Unconfined,
                    )

                // Active future snooze suppresses unanswered nudge on load/restore
                viewModel.bindConversation(senderAddress = sender, threadId = threadId)
                assertNotNull(viewModel.uiState.value.snoozedUntilEpochMillis)
                assertNull(viewModel.uiState.value.activeUnansweredNudge)

                // Refreshing after expiration clears snooze state and activates unanswered nudge
                viewModel.refreshExpiredSnoozeState(nowMillis = futureSnoozeUntil + 1_000L)
                assertNull(viewModel.uiState.value.snoozedUntilEpochMillis)
                assertNotNull(viewModel.uiState.value.activeUnansweredNudge)

                // Re-snooze with already-expired timestamp via snoozeChat + draft edit: onReplyDraftChanged must not suppress nudge
                viewModel.snoozeChat(preset = ChatSnoozePreset.ONE_HOUR, nowMillis = nowMillis - 7_200_000L)
                viewModel.onReplyDraftChanged("typing")
                assertNull(viewModel.uiState.value.activeUnansweredNudge)
                viewModel.onReplyDraftChanged("")
                assertNotNull(viewModel.uiState.value.activeUnansweredNudge)
            } finally {
                db.close()
            }
        }

    @Test
    fun conversationMoveRuleScreen_expiredSnoozeNeverRendersBannerOrActiveSnoozeSheetState() {
        val nowMillis = 1_766_000_000_000L
        val expiredSnoozeUntil = nowMillis - 60_000L
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144802"),
                messages = emptyList(),
                selectedMessageId = null,
                isChatMuted = true,
                snoozedUntilEpochMillis = expiredSnoozeUntil,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    snoozeNowProvider = { nowMillis },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_snooze_banner").assertDoesNotExist()
    }

    @Test
    fun conversationMoveRuleScreen_snoozeBannerAutoDismissesWhenExpirationTimerFires() {
        val baseNowMillis = 1_766_000_000_000L
        val snoozeDurationMs = 5_000L
        val snoozeUntil = baseNowMillis + snoozeDurationMs
        var refreshInvocations = 0
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144803"),
                messages = emptyList(),
                selectedMessageId = null,
                isChatMuted = true,
                snoozedUntilEpochMillis = snoozeUntil,
                actionBridge =
                    ConversationActionBridge(
                        onToggleMuteChat = {},
                        onSelectNotificationMode = {},
                        onSnoozeChat = {},
                        onClearChatSnooze = {},
                        onScheduleRemindMe = { _, _ -> },
                        onReportNotSpam = {},
                        onEmptySpam = {},
                        onSetCustomScheduleEpochMillis = {},
                        onEditScheduledMessage = { _, _, _ -> },
                        onSendScheduledMessageNow = {},
                        onCancelScheduledMessage = {},
                        onSelectChatThemeColor = {},
                        onRefreshExpiredSnoozeState = { refreshInvocations += 1 },
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    snoozeNowProvider = { baseNowMillis },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_snooze_banner").assertIsDisplayed()

        composeRule.mainClock.advanceTimeBy(snoozeDurationMs + 100L)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_snooze_banner").assertDoesNotExist()
        assertTrue(refreshInvocations >= 1)
    }

    @Test
    fun chatSnoozeBottomSheet_showsUnsnoozeOnlyWhileSnoozeIsActive() {
        val baseNowMillis = 1_766_000_000_000L
        val snoozeDurationMs = 3_000L
        val snoozeUntil = baseNowMillis + snoozeDurationMs
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144804"),
                messages = emptyList(),
                selectedMessageId = null,
                isChatMuted = true,
                snoozedUntilEpochMillis = snoozeUntil,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    snoozeNowProvider = { baseNowMillis },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_snooze_banner").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(snoozeDurationMs + 100L)
        composeRule.waitForIdle()

        // Open options -> Notification settings -> Snooze sheet after expiry
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_notification_settings").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Snooze settings (Active)", substring = true).assertDoesNotExist()
        composeRule
            .onNodeWithText("Snooze notifications", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_snooze_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_snooze_clear_btn").assertDoesNotExist()
    }

    private fun createNoOpCustodyHandler(context: Context): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway =
                object : SmsTransportGateway {
                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntent: PendingIntent?,
                    ) = Unit

                    override fun downloadMultimediaMessage(
                        subId: Int,
                        contentLocation: String,
                        destinationContentUri: Uri,
                        downloadedIntent: PendingIntent?,
                    ) = Unit
                },
            notificationDispatcher =
                object : SmsNotificationDispatcher {
                    override fun ensureChannelsRegistered() = Unit

                    override fun notifyIncomingSms(
                        messageUri: Uri?,
                        sender: String,
                        body: String,
                        subId: Int,
                        threadId: Long?,
                    ) = Unit

                    override fun notifyIncomingMms(
                        mmsUri: Uri?,
                        sender: String?,
                        subject: String?,
                        retryableDownloadPending: Boolean,
                        subId: Int,
                        threadId: Long?,
                    ) = Unit

                    override fun notifyFailedMessage(
                        messageUri: Uri?,
                        recipient: String,
                    ) = Unit
                },
            backgroundInboxSorter =
                object : BackgroundInboxSorter {
                    override val sortingState: StateFlow<InboxSortingState> =
                        MutableStateFlow(InboxSortingState.UpToDate(0))

                    override fun syncAuthorizationState() = Unit

                    override fun startInitialSortIfAuthorized() = Unit
                },
        )
}
