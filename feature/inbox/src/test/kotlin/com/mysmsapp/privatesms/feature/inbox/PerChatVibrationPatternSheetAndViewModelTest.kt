package com.mysmsapp.privatesms.feature.inbox

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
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
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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

        composeRule.onNodeWithTag("chat_notif_vibration_timing_caption").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chat_notif_vibration_muted_hint").assertDoesNotExist()
    }

    @Test
    fun `ChatNotificationSettingsSheet shows helper note when muted or silent and keeps chips interactive`() {
        var selectedPattern: ConversationVibrationPattern = ConversationVibrationPattern.DEFAULT
        composeRule.setContent {
            MySmsTheme {
                ChatNotificationSettingsSheet(
                    isMuted = true,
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

        composeRule.onNodeWithTag("chat_notif_vibration_muted_hint").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chat_notif_vibration_SHORT").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ConversationVibrationPattern.SHORT, selectedPattern)
    }

    @Test
    fun `ChatNotificationSettingsSheet shows helper note when mode is SILENT even if not muted`() {
        composeRule.setContent {
            MySmsTheme {
                ChatNotificationSettingsSheet(
                    isMuted = false,
                    isSnoozed = false,
                    notificationMode = ChatNotificationMode.SILENT,
                    vibrationPattern = ConversationVibrationPattern.LONG,
                    onToggleMute = {},
                    onSelectNotificationMode = {},
                    onSelectVibrationPattern = {},
                    onOpenSnoozeSheet = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_notif_vibration_muted_hint").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `triggerVibrationPatternPreview guards against OFF, disabled system haptics, and missing vibrator hardware`() {
        val performedHaptics = mutableListOf<HapticFeedbackType>()
        val fakeHaptic =
            object : HapticFeedback {
                override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                    performedHaptics += hapticFeedbackType
                }
            }
        val vibrator =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }
        assertNotNull(vibrator)
        val shadowVibrator = shadowOf(vibrator!!)
        shadowVibrator.setHasVibrator(true)
        Settings.System.putInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1)

        assertFalse(VibrationPatternPreviewSupport.triggerVibrationPatternPreview(context, ConversationVibrationPattern.OFF, fakeHaptic))
        assertTrue(performedHaptics.isEmpty())

        assertTrue(VibrationPatternPreviewSupport.triggerVibrationPatternPreview(context, ConversationVibrationPattern.SHORT, fakeHaptic))
        assertTrue(VibrationPatternPreviewSupport.triggerVibrationPatternPreview(context, ConversationVibrationPattern.LONG, fakeHaptic))
        assertEquals(listOf(HapticFeedbackType.TextHandleMove, HapticFeedbackType.LongPress), performedHaptics)

        performedHaptics.clear()
        Settings.System.putInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 0)
        assertFalse(VibrationPatternPreviewSupport.triggerVibrationPatternPreview(context, ConversationVibrationPattern.SHORT, fakeHaptic))
        assertTrue(performedHaptics.isEmpty())

        Settings.System.putInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1)
        shadowVibrator.setHasVibrator(false)
        assertFalse(VibrationPatternPreviewSupport.triggerVibrationPatternPreview(context, ConversationVibrationPattern.LONG, fakeHaptic))
        assertTrue(performedHaptics.isEmpty())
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

    @Test
    fun `muting does not create channel, unmuting restores preselected vibration, and SILENT to DEFAULT deletes silent channel`() =
        runBlocking {
            val threadId = 715L
            val sender = "+15550715"
            val threadKey = "thread:$threadId"
            val notificationManager = context.getSystemService(NotificationManager::class.java)
            val viewModel = buildViewModel()
            viewModel.bindConversation(senderAddress = sender, threadId = threadId)

            // Mute a DEFAULT chat -> no per-thread channel should be created
            viewModel.setChatMuted(true)
            val mutedPref = db.conversationNotificationPreferenceDao().getByThreadKey(threadKey)
            assertNull("Muting must not create a per-thread channel", mutedPref?.customChannelId)

            // Select LONG vibration while muted, then unmute -> audible channel created with LONG timings
            viewModel.setChatVibrationPattern(ConversationVibrationPattern.LONG)
            assertEquals(ConversationVibrationPattern.LONG, viewModel.uiState.value.chatVibrationPattern)
            viewModel.setChatMuted(false)
            val unmutedPref = db.conversationNotificationPreferenceDao().getByThreadKey(threadKey)
            val audibleChannelId = unmutedPref?.customChannelId
            assertNotNull(audibleChannelId)
            val audibleChannel = notificationManager.getNotificationChannel(audibleChannelId!!)
            assertNotNull(audibleChannel)
            assertEquals(NotificationManager.IMPORTANCE_HIGH, audibleChannel!!.importance)
            assertTrue(audibleChannel.shouldVibrate())
            assertArrayEquals(longArrayOf(0L, 1000L), audibleChannel.vibrationPattern)

            // Reset vibration to DEFAULT, switch to SILENT, then back to DEFAULT -> silent channel deleted & customChannelId cleared
            viewModel.setChatVibrationPattern(ConversationVibrationPattern.DEFAULT)
            viewModel.setChatNotificationMode(ChatNotificationMode.SILENT)
            val silentChannelId = db.conversationNotificationPreferenceDao().getByThreadKey(threadKey)?.customChannelId
            assertNotNull(silentChannelId)
            assertNotNull(notificationManager.getNotificationChannel(silentChannelId!!))

            viewModel.setChatNotificationMode(ChatNotificationMode.DEFAULT)
            val backToDefault = db.conversationNotificationPreferenceDao().getByThreadKey(threadKey)
            assertNull(backToDefault?.customChannelId)
            assertNull(
                "Obsolete silent channel must be deleted when returning to DEFAULT",
                notificationManager.getNotificationChannel(silentChannelId),
            )
        }

    @Test
    fun `setChatVibrationPattern rolls back UI and reports error when DAO is null or upsert fails`() =
        runBlocking {
            val noDaoVm = buildViewModel(preferenceDao = null)
            noDaoVm.bindConversation(senderAddress = "+15550716", threadId = 716L)
            noDaoVm.setChatVibrationPattern(ConversationVibrationPattern.SHORT)
            assertEquals(ConversationVibrationPattern.DEFAULT, noDaoVm.uiState.value.chatVibrationPattern)
            assertEquals(
                context.getString(R.string.inbox_feedback_vibration_update_failed),
                noDaoVm.uiState.value.actionFeedbackMessage,
            )

            val failingDao =
                object : ConversationNotificationPreferenceDao {
                    override suspend fun getAll(): List<ConversationNotificationPreferenceEntity> = emptyList()

                    override suspend fun getByThreadKey(threadKey: String): ConversationNotificationPreferenceEntity? = null

                    override suspend fun getByThreadKeysChunk(threadKeys: List<String>): List<ConversationNotificationPreferenceEntity> =
                        emptyList()

                    override fun observeAll(limit: Int): Flow<List<ConversationNotificationPreferenceEntity>> = emptyFlow()

                    override suspend fun upsert(entity: ConversationNotificationPreferenceEntity): Unit =
                        throw IllegalStateException("Simulated SQLCipher write failure")

                    override suspend fun upsertAll(entities: List<ConversationNotificationPreferenceEntity>) = Unit

                    override suspend fun deleteByThreadKeysChunk(threadKeys: List<String>): Int = 0
                }
            val failingVm = buildViewModel(preferenceDao = failingDao)
            failingVm.bindConversation(senderAddress = "+15550717", threadId = 717L)
            failingVm.setChatVibrationPattern(ConversationVibrationPattern.LONG)
            assertEquals(ConversationVibrationPattern.DEFAULT, failingVm.uiState.value.chatVibrationPattern)
            assertEquals(
                context.getString(R.string.inbox_feedback_vibration_update_failed),
                failingVm.uiState.value.actionFeedbackMessage,
            )
        }

    private fun buildViewModel(
        preferenceDao: ConversationNotificationPreferenceDao? = db.conversationNotificationPreferenceDao(),
    ): LiveConversationViewModel =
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
            conversationNotificationPreferenceDao = preferenceDao,
            appContext = context,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )
}
