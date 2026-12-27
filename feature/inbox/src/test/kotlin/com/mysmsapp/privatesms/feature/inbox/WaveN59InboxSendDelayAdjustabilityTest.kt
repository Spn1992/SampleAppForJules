package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SEND_DELAY_EXTEND_SECONDS
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN59InboxSendDelayAdjustabilityTest {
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

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WaveV22InboxSmsRecoveryAndSendDelayTest.InMemorySmsContentProvider.reset()
        Robolectric
            .buildContentProvider(WaveV22InboxSmsRecoveryAndSendDelayTest.InMemorySmsContentProvider::class.java)
            .create("sms")
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun liveConversationViewModel_scalesWithAccessibilityTimeoutPausesResumesAndExtendsTenTimes() =
        runBlocking {
            val sent = mutableListOf<String>()
            val viewModel = buildViewModel(onSendSms = { sent += it })
            viewModel.bindConversation(senderAddress = "+15551230001", threadId = 31L)
            seedSendDelayAndAwait(viewModel, 3)
            viewModel.onAccessibilityRecommendedSendDelayMillisChanged(10_000L)

            viewModel.onReplyDraftChanged("Adjustable inbox reply")
            viewModel.onSendReply()

            val initial = viewModel.uiState.value.pendingDelayedSend
            assertNotNull(initial)
            assertEquals(10, initial?.remainingSeconds)
            assertFalse(initial?.isPaused == true)

            // Pause freezes countdown across time advancement without losing payload
            viewModel.togglePausePendingDelayedSend()
            assertTrue(
                viewModel.uiState.value.pendingDelayedSend
                    ?.isPaused == true,
            )
            repeat(4) {
                delay(20L)
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40L))
            }
            assertEquals(
                10,
                viewModel.uiState.value.pendingDelayedSend
                    ?.remainingSeconds,
            )
            assertTrue(sent.isEmpty())

            // Repeatedly extend at least 10 times (+10s each)
            repeat(10) { index ->
                viewModel.extendPendingDelayedSend()
                assertEquals(
                    10 + (index + 1) * SEND_DELAY_EXTEND_SECONDS,
                    viewModel.uiState.value.pendingDelayedSend
                        ?.remainingSeconds,
                )
            }
            assertEquals(
                110,
                viewModel.uiState.value.pendingDelayedSend
                    ?.remainingSeconds,
            )
            assertTrue(
                viewModel.uiState.value.pendingDelayedSend
                    ?.isPaused == true,
            )

            // Resume and send now dispatches cleanly once
            viewModel.togglePausePendingDelayedSend()
            assertFalse(
                viewModel.uiState.value.pendingDelayedSend
                    ?.isPaused == true,
            )
            viewModel.sendPendingDelayedSendNow()
            repeat(2) {
                delay(10L)
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20L))
            }
            assertNull(viewModel.uiState.value.pendingDelayedSend)
            assertEquals(listOf("Adjustable inbox reply"), sent)
        }

    @Test
    fun liveConversationViewModel_appliesThirtySecondPreset() =
        runBlocking {
            val viewModel = buildViewModel(onSendSms = {})
            viewModel.bindConversation(senderAddress = "+15551230002", threadId = 32L)
            seedSendDelayAndAwait(viewModel, 30)

            viewModel.onReplyDraftChanged("Thirty second delay")
            viewModel.onSendReply()

            val pending = viewModel.uiState.value.pendingDelayedSend
            assertNotNull(pending)
            assertEquals(30, pending?.remainingSeconds)
            assertEquals(30, pending?.totalSeconds)
            viewModel.cancelPendingDelayedSend()
        }

    @Test
    fun conversationDelayedSendBanner_throttlesLiveRegionAndSupportsPauseAndExtend() {
        var remaining by mutableIntStateOf(8)
        var paused by mutableStateOf(false)
        var extendClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ConversationDelayedSendBanner(
                    pendingSend =
                        PendingDelayedSmsSend(
                            recipient = "+15551234567",
                            draft = "Hello",
                            bodyToSend = "Hello",
                            subscriptionId = 1,
                            totalSeconds = 8,
                            remainingSeconds = remaining,
                            isPaused = paused,
                            onTogglePause = { paused = !paused },
                            onExtend = {
                                extendClicks += 1
                                remaining += SEND_DELAY_EXTEND_SECONDS
                            },
                        ),
                    onCancelClick = {},
                    onSendNowClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val statusTextTag = "send_delay_countdown_status"
        assertDelayedSendLiveRegionIsolated(statusTextTag)
        val initialAnnouncement = contentDescriptionOfTag(statusTextTag)
        assertTrue("Expected initial 8s announcement, was: $initialAnnouncement", initialAnnouncement.contains("8"))

        remaining = 7
        composeRule.waitForIdle()
        remaining = 6
        composeRule.waitForIdle()
        assertEquals(initialAnnouncement, contentDescriptionOfTag(statusTextTag))

        remaining = 5
        composeRule.waitForIdle()
        assertTrue(contentDescriptionOfTag(statusTextTag).contains("5"))

        composeRule
            .onNodeWithTag("conversation_delayed_send_pause_resume_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertTrue(contentDescriptionOfTag(statusTextTag).contains("paused"))

        composeRule
            .onNodeWithTag("conversation_delayed_send_extend_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, extendClicks)
        assertTrue(contentDescriptionOfTag(statusTextTag).contains("15"))
    }

    private fun assertDelayedSendLiveRegionIsolated(statusTextTag: String) {
        composeRule
            .onNodeWithTag("conversation_delayed_send_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag(statusTextTag)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun contentDescriptionOfTag(tag: String): String =
        composeRule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.firstOrNull()
            .orEmpty()

    private suspend fun seedSendDelayAndAwait(
        viewModel: LiveConversationViewModel,
        seconds: Int,
    ) {
        db.appMetadataDao().upsert(
            AppMetadataEntity(
                metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
                metadataValue = seconds.toString(),
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            ),
        )
        repeat(10) {
            if (viewModel.uiState.value.smsSendDelaySeconds == seconds) return
            delay(10L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(seconds, viewModel.uiState.value.smsSendDelaySeconds)
    }

    private fun buildViewModel(onSendSms: (String) -> Unit): LiveConversationViewModel {
        val gateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) {
                    onSendSms(body)
                }

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: PendingIntent?,
                ) = Unit
            }
        val notifications =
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
            }
        val sorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val handler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = gateway,
                notificationDispatcher = notifications,
                providerStore = TelephonySmsProviderStore(context, sorter),
                smsRoleController = roleController,
                trackerStore = SharedPreferencesOutboundSmsTrackerStore(context),
            )
        val telephonyRepo = FakeInMemoryTelephonyThreadRepository(emptyList(), resolvedThreadId = 31L)
        return LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            telephonyThreadRepository = telephonyRepo,
            outboundSmsCustodyHandler = handler,
            appMetadataDao = db.appMetadataDao(),
            appContext = context,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
            sendDelayTickMs = 20L,
        )
    }
}
