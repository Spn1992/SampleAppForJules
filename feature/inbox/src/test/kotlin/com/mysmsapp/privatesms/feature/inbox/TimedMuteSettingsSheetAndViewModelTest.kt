package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class TimedMuteSettingsSheetAndViewModelTest {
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
        db.close()
    }

    @Test
    fun `ChatNotificationSettingsSheet supports 2-tap timed mute duration selection and 48dp touch targets`() {
        var selectedOption: TimedMuteDurationOption? = null
        var selectedCustomMillis: Long? = -1L

        composeRule.setContent {
            MySmsTheme {
                ChatNotificationSettingsSheet(
                    isMuted = false,
                    isSnoozed = false,
                    notificationMode = ChatNotificationMode.DEFAULT,
                    onToggleMute = {},
                    onSelectTimedMuteDuration = { option, customMillis ->
                        selectedOption = option
                        selectedCustomMillis = customMillis
                    },
                    onSelectNotificationMode = {},
                    onOpenSnoozeSheet = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val chipTags =
            listOf(
                "chat_notif_mute_duration_ONE_HOUR",
                "chat_notif_mute_duration_TWO_HOURS",
                "chat_notif_mute_duration_EIGHT_HOURS",
                "chat_notif_mute_duration_TWENTY_FOUR_HOURS",
                "chat_notif_mute_duration_CUSTOM",
                "chat_notif_mute_duration_ALWAYS",
            )
        chipTags.forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }
        composeRule
            .onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup) and
                    hasAnyAncestor(hasTestTag("chat_notif_mute_duration_picker")),
            ).assertExists()

        composeRule.onNodeWithTag("chat_notif_mute_duration_ONE_HOUR").performClick()
        composeRule.waitForIdle()

        assertEquals(TimedMuteDurationOption.ONE_HOUR, selectedOption)
        assertNull(selectedCustomMillis)
    }

    @Test
    fun `TimedMuteDurationPicker displays checkmark icon on selected chip with RadioButton semantics`() {
        composeRule.setContent {
            MySmsTheme {
                ChatNotificationSettingsSheet(
                    isMuted = true,
                    isSnoozed = false,
                    mutedUntilEpochMillis = null,
                    notificationMode = ChatNotificationMode.DEFAULT,
                    onToggleMute = {},
                    onSelectTimedMuteDuration = { _, _ -> },
                    onSelectNotificationMode = {},
                    onOpenSnoozeSheet = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and
                    hasAnyAncestor(hasTestTag("chat_notif_mute_duration_ALWAYS")),
                useUnmergedTree = true,
            ).assertExists()
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and
                    hasAnyAncestor(hasTestTag("chat_notif_mute_duration_ONE_HOUR")),
                useUnmergedTree = true,
            ).assertDoesNotExist()
        composeRule
            .onNodeWithTag("chat_notif_mute_duration_ALWAYS")
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
    }

    @Test
    fun `ChatNotificationSettingsSheet displays active timed mute banner with polite live region and one-tap Unmute`() {
        val fixedFutureMillis = 1_800_000_000_000L
        var toggledMuteValue: Boolean? = null

        composeRule.setContent {
            MySmsTheme {
                ChatNotificationSettingsSheet(
                    isMuted = true,
                    isSnoozed = true,
                    mutedUntilEpochMillis = fixedFutureMillis,
                    notificationMode = ChatNotificationMode.DEFAULT,
                    onToggleMute = { toggledMuteValue = it },
                    onSelectTimedMuteDuration = { _, _ -> },
                    onSelectNotificationMode = {},
                    onOpenSnoozeSheet = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("chat_notif_mute_expiry_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("Muted", substring = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag("chat_notif_unmute_btn")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(false, toggledMuteValue)
    }

    @Test
    fun `ChatNotificationSettingsSheet custom duration picker computes future timestamp and applies it`() {
        val fixedNow = 1_760_000_000_000L
        var capturedOption: TimedMuteDurationOption? = null
        var capturedCustomMillis: Long? = null

        composeRule.setContent {
            MySmsTheme {
                ChatNotificationSettingsSheet(
                    isMuted = false,
                    isSnoozed = false,
                    notificationMode = ChatNotificationMode.DEFAULT,
                    onToggleMute = {},
                    onSelectTimedMuteDuration = { option, customMillis ->
                        capturedOption = option
                        capturedCustomMillis = customMillis
                    },
                    onSelectNotificationMode = {},
                    onOpenSnoozeSheet = {},
                    onDismiss = {},
                    nowMillisProvider = { fixedNow },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_notif_mute_duration_CUSTOM").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_notif_mute_custom_picker").assertIsDisplayed()
        listOf(
            "chat_notif_custom_day_value",
            "chat_notif_custom_hour_value",
            "chat_notif_custom_minute_value",
        ).forEach { valueTag ->
            composeRule
                .onNodeWithTag(valueTag)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        }
        composeRule
            .onNodeWithTag("chat_notif_custom_day_inc")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag("chat_notif_mute_custom_apply")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(TimedMuteDurationOption.CUSTOM, capturedOption)
        assertNotNull(capturedCustomMillis)
        assertTrue((capturedCustomMillis ?: 0L) > fixedNow)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h1180dp-xxhdpi")
    fun `ChatNotificationSettingsSheet stacks mute banner and custom steppers without overflow at 320dp and 200 percent scale`() {
        var toggledMuteValue: Boolean? = null

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    ChatNotificationSettingsSheet(
                        isMuted = true,
                        isSnoozed = false,
                        mutedUntilEpochMillis = null,
                        notificationMode = ChatNotificationMode.DEFAULT,
                        onToggleMute = { toggledMuteValue = it },
                        onSelectTimedMuteDuration = { _, _ -> },
                        onSelectNotificationMode = {},
                        onOpenSnoozeSheet = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val bannerBounds = composeRule.onNodeWithTag("chat_notif_mute_expiry_banner").fetchSemanticsNode().boundsInRoot
        val statusBounds =
            composeRule
                .onNodeWithText(context.getString(R.string.inbox_notif_mute_indefinite), useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
        val unmuteBounds = composeRule.onNodeWithTag("chat_notif_unmute_btn").fetchSemanticsNode().boundsInRoot

        composeRule
            .onNodeWithTag("chat_notif_mute_expiry_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_notif_mute_indefinite))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertTrue("Expected Unmute stacked below status text", unmuteBounds.top >= statusBounds.bottom)
        assertTrue("Expected Unmute within banner bounds", unmuteBounds.right <= bannerBounds.right + 1f)
        composeRule.onNodeWithTag("chat_notif_unmute_btn").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(false, toggledMuteValue)

        composeRule.onNodeWithTag("chat_notif_mute_duration_CUSTOM").performScrollTo().performClick()
        composeRule.waitForIdle()

        val pickerBounds = composeRule.onNodeWithTag("chat_notif_mute_custom_picker").fetchSemanticsNode().boundsInRoot
        val dayLabelBounds =
            composeRule.onNodeWithText(context.getString(R.string.inbox_notif_custom_mute_day_label)).fetchSemanticsNode().boundsInRoot
        val dayDecBounds = composeRule.onNodeWithTag("chat_notif_custom_day_dec").fetchSemanticsNode().boundsInRoot
        val dayIncBounds = composeRule.onNodeWithTag("chat_notif_custom_day_inc").fetchSemanticsNode().boundsInRoot
        assertTrue("Expected Day stepper controls stacked below label", dayDecBounds.top >= dayLabelBounds.bottom)
        assertTrue("Expected Day stepper within picker bounds", dayIncBounds.right <= pickerBounds.right + 1f)
        composeRule.onNodeWithTag("chat_notif_custom_day_inc").performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `LiveConversationViewModel persists timed mute in preference table clears legacy snooze and unmutes cleanly`() =
        runBlocking {
            val threadId = 77L
            val sender = "+15550199"
            val threadKey = "thread:$threadId"
            val legacySnoozeKey = "chat_snooze:$threadKey"
            val now = System.currentTimeMillis()
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = legacySnoozeKey,
                    metadataValue = (now + 60_000L).toString(),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            val viewModel =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = passbookRepository,
                    telephonyThreadRepository = emptyTelephonyRepo(),
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeRoleController(),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )

            viewModel.bindConversation(senderAddress = sender, threadId = threadId)
            val targetUntil = System.currentTimeMillis() + 2L * 60L * 60L * 1000L
            viewModel.muteChatWithDuration(option = TimedMuteDurationOption.CUSTOM, customUntilEpochMillis = targetUntil)

            val savedPref = db.conversationNotificationPreferenceDao().getByThreadKey(threadKey)
            assertNotNull(savedPref)
            assertTrue(savedPref!!.isMuted)
            assertEquals(ConversationAlertLevel.MUTED.name, savedPref.alertLevel)
            assertEquals(targetUntil, savedPref.mutedUntilEpochMillis)
            assertNull(db.appMetadataDao().getByKey(legacySnoozeKey))
            assertTrue(viewModel.uiState.value.isChatMuted)
            assertEquals(targetUntil, viewModel.uiState.value.snoozedUntilEpochMillis)

            viewModel.setChatMuted(muted = false)
            val unmutedPref = db.conversationNotificationPreferenceDao().getByThreadKey(threadKey)
            assertNotNull(unmutedPref)
            assertFalse(unmutedPref!!.isMuted)
            assertNull(unmutedPref.mutedUntilEpochMillis)
            assertFalse(viewModel.uiState.value.isChatMuted)
            assertNull(viewModel.uiState.value.snoozedUntilEpochMillis)
        }

    @Test
    fun `LiveConversationViewModel auto-clears expired timed mute on bindConversation`() =
        runBlocking {
            val threadId = 88L
            val sender = "+15550188"
            val threadKey = "thread:$threadId"
            val expiredMillis = System.currentTimeMillis() - 60_000L
            db.conversationNotificationPreferenceDao().upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = threadKey,
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    mutedUntilEpochMillis = expiredMillis,
                    updatedAtEpochMillis = expiredMillis,
                ),
            )

            val viewModel =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = passbookRepository,
                    telephonyThreadRepository = emptyTelephonyRepo(),
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeRoleController(),
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                )

            viewModel.bindConversation(senderAddress = sender, threadId = threadId)

            val reconciled = db.conversationNotificationPreferenceDao().getByThreadKey(threadKey)
            assertNotNull(reconciled)
            assertFalse(reconciled!!.isMuted)
            assertNull(reconciled.mutedUntilEpochMillis)
            assertEquals(ConversationAlertLevel.DEFAULT.name, reconciled.alertLevel)
            assertFalse(viewModel.uiState.value.isChatMuted)
            assertNull(viewModel.uiState.value.snoozedUntilEpochMillis)
        }

    private fun emptyTelephonyRepo(): TelephonyThreadRepository =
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
        }

    private fun fakeRoleController(): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = "com.mysmsapp.privatesms"
            override val sdkInt: Int = 34

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }
}
