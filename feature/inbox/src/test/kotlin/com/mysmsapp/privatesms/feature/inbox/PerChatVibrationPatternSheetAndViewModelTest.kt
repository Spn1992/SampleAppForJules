package com.mysmsapp.privatesms.feature.inbox

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ConversationVibrationPattern
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class PerChatVibrationPatternSheetAndViewModelTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var passbookRepository: OfflinePassbookRepository
    private lateinit var outboundSmsCustodyHandler: OutboundSmsCustodyHandler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(database = db, ioDispatcher = Dispatchers.Unconfined)
        passbookRepository = OfflinePassbookRepository(db.passbookDao())
        outboundSmsCustodyHandler =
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

    @After
    fun tearDown() {
        PerThreadNotificationChannelManager.deleteAllPerThreadChannels(context)
        db.close()
    }

    @Test
    fun `ChatNotificationSettingsSheet exposes vibration pattern chips with 48dp touch targets and radio semantics`() {
        var selectedPattern: ConversationVibrationPattern = ConversationVibrationPattern.DEFAULT

        composeRule.setContent {
            MySmsTheme {
                ChatNotificationSettingsSheet(
                    isMuted = false,
                    isSnoozed = false,
                    notificationMode = ChatNotificationMode.DEFAULT,
                    vibrationPattern = selectedPattern,
                    onToggleMute = {},
                    onSelectNotificationMode = {},
                    onSelectVibrationPattern = { selectedPattern = it },
                    onOpenSnoozeSheet = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup) and
                    hasAnyAncestor(hasTestTag("chat_notif_vibration_picker")),
            ).assertExists()

        val tags =
            listOf(
                "chat_notif_vibration_DEFAULT",
                "chat_notif_vibration_SHORT",
                "chat_notif_vibration_LONG",
                "chat_notif_vibration_OFF",
            )
        tags.forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }

        composeRule.onNodeWithTag("chat_notif_vibration_SHORT").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ConversationVibrationPattern.SHORT, selectedPattern)

        composeRule.onNodeWithTag("chat_notif_vibration_LONG").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ConversationVibrationPattern.LONG, selectedPattern)

        composeRule.onNodeWithTag("chat_notif_vibration_OFF").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ConversationVibrationPattern.OFF, selectedPattern)
    }

    @Test
    fun `LiveConversationViewModel persists vibration pattern, rotates channels, preserves across mute, and restores on rebind`() =
        runBlocking {
            val threadId = 710L
            val sender = "+15550710"
            val threadKey = "thread:$threadId"
            val notificationManager = context.getSystemService(NotificationManager::class.java)

            val viewModel = buildViewModel()
            viewModel.bindConversation(senderAddress = sender, threadId = threadId)
            assertEquals(ConversationVibrationPattern.DEFAULT, viewModel.uiState.value.chatVibrationPattern)

            // Select SHORT -> persists and creates rotated channel
            viewModel.setChatVibrationPattern(ConversationVibrationPattern.SHORT)
            assertEquals(ConversationVibrationPattern.SHORT, viewModel.uiState.value.chatVibrationPattern)
            val shortPref = db.conversationNotificationPreferenceDao().getByThreadKey(threadKey)
            assertNotNull(shortPref)
            assertEquals(ConversationVibrationPattern.SHORT.name, shortPref?.vibrationPattern)
            val shortChannelId = shortPref?.customChannelId
            assertNotNull(shortChannelId)
            val shortChannel = notificationManager.getNotificationChannel(shortChannelId!!)
            assertNotNull(shortChannel)
            assertArrayEquals(longArrayOf(0L, 100L, 100L, 100L), shortChannel!!.vibrationPattern)

            // Mute and unmute preserves saved vibration pattern
            viewModel.setChatMuted(true)
            viewModel.setChatMuted(false)
            val afterUnmute = db.conversationNotificationPreferenceDao().getByThreadKey(threadKey)
            assertEquals(ConversationVibrationPattern.SHORT.name, afterUnmute?.vibrationPattern)

            // Rebind into a fresh ViewModel restores chatVibrationPattern
            val reboundVm = buildViewModel()
            reboundVm.bindConversation(senderAddress = sender, threadId = threadId)
            assertEquals(ConversationVibrationPattern.SHORT, reboundVm.uiState.value.chatVibrationPattern)

            // Reset to DEFAULT deletes superseded per-thread channel and clears customChannelId
            reboundVm.setChatVibrationPattern(ConversationVibrationPattern.DEFAULT)
            assertEquals(ConversationVibrationPattern.DEFAULT, reboundVm.uiState.value.chatVibrationPattern)
            val resetPref = db.conversationNotificationPreferenceDao().getByThreadKey(threadKey)
            assertNull(resetPref?.vibrationPattern)
            assertNull(resetPref?.customChannelId)
            assertNull(notificationManager.getNotificationChannel(shortChannelId))
        }

    private fun buildViewModel(): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = passbookRepository,
            telephonyThreadRepository =
                object : TelephonyThreadRepository {
                    override suspend fun resolveThreadId(address: String): Long? = null

                    override suspend fun loadMessagesForThread(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): List<ThreadSmsRecord> = emptyList()

                    override suspend fun markThreadAsRead(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): Int = 0
                },
            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = "com.mysmsapp.privatesms"
                    override val sdkInt: Int = 34

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
            appMetadataDao = db.appMetadataDao(),
            starredMessageDao = db.starredMessageDao(),
            conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
            appContext = context,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )
}
