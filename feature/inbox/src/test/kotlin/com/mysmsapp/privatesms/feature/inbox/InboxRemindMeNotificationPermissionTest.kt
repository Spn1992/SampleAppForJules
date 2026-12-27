package com.mysmsapp.privatesms.feature.inbox

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.provider.Settings
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxRemindMeNotificationPermissionTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun remindMeSheet_showsBlockedBanner_requestsPermission_savesOnDeny_andRecoversOnResume() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Shadows.shadowOf(app).clearNextStartedActivities()

        val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }
        val permissionRequests = AtomicInteger(0)
        var pendingPermissionCallback: ((Boolean) -> Unit)? = null
        val scheduledPresets = mutableListOf<RemindMePreset>()

        setConversationContent(
            lifecycleRegistry = lifecycleRegistry,
            onScheduleRemindMe = { _, request -> request.preset?.let(scheduledPresets::add) },
            onRequestNotificationPermission = { callback ->
                permissionRequests.incrementAndGet()
                pendingPermissionCallback = callback
            },
        )

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_remind_me").performClick()
        composeRule.waitForIdle()

        // Sheet displays NotificationPermissionBlockedBanner above presets with 48dp Settings CTA
        assertBlockedBannerLaunchesSettings(
            app = app,
            bannerTag = "remind_me_notification_permission_banner",
            settingsButtonTag = "remind_me_notification_permission_open_settings_button",
        )
        Shadows.shadowOf(app).clearNextStartedActivities()

        // Selecting a preset requests POST_NOTIFICATIONS before scheduling
        composeRule.onNodeWithTag("remind_me_preset_IN_ONE_HOUR").performClick()
        composeRule.waitForIdle()
        assertEquals(1, permissionRequests.get())
        assertTrue(scheduledPresets.isEmpty())

        // Deny -> reminder still schedules, and conversation screen shows blocked banner with Settings CTA
        composeRule.runOnUiThread { pendingPermissionCallback?.invoke(false) }
        composeRule.waitForIdle()

        assertEquals(listOf(RemindMePreset.IN_ONE_HOUR), scheduledPresets)
        composeRule.onNodeWithTag("remind_me_sheet").assertDoesNotExist()

        assertBlockedBannerLaunchesSettings(
            app = app,
            bannerTag = "conversation_remind_me_permission_blocked_banner",
            settingsButtonTag = "conversation_remind_me_open_settings_button",
        )

        // Enabling notifications in Settings + ON_RESUME clears the blocked banner automatically
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        composeRule.runOnUiThread {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_remind_me_permission_blocked_banner").assertDoesNotExist()
    }

    private fun assertBlockedBannerLaunchesSettings(
        app: Application,
        bannerTag: String,
        settingsButtonTag: String,
    ) {
        val banner = composeRule.onNodeWithTag(bannerTag)
        banner.assertIsDisplayed()
        banner.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(bannerTag)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertExists()
        val settingsButton = composeRule.onNodeWithTag(settingsButtonTag)
        settingsButton.assertIsDisplayed()
        settingsButton.assertHeightIsAtLeast(48.dp)
        settingsButton.performClick()
        composeRule.waitForIdle()

        val settingsIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(settingsIntent)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, settingsIntent?.action)
        assertEquals(app.packageName, settingsIntent?.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test
    fun remindMeSheet_clearsSheetBannerOnResumeAfterEnablingNotificationsInSettings() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(false)

        val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }

        setConversationContent(
            lifecycleRegistry = lifecycleRegistry,
            onRequestNotificationPermission = { callback -> callback(false) },
        )

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_remind_me").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("remind_me_notification_permission_banner").assertIsDisplayed()

        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)
        composeRule.runOnUiThread {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("remind_me_notification_permission_banner").assertDoesNotExist()
    }

    @Test
    fun remindMeSheet_whenPermissionGranted_hidesBlockedBannersAndShowsConfirmation() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)

        val lifecycleRegistry = LifecycleRegistry(composeRule.activity).apply { currentState = Lifecycle.State.RESUMED }
        val permissionRequests = AtomicInteger(0)

        setConversationContent(
            lifecycleRegistry = lifecycleRegistry,
            onScheduleRemindMe = null,
            onRequestNotificationPermission = { permissionRequests.incrementAndGet() },
        )

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_remind_me").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("remind_me_notification_permission_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("remind_me_preset_IN_ONE_HOUR").performClick()
        composeRule.waitForIdle()

        assertEquals(0, permissionRequests.get())
        composeRule.onNodeWithTag("conversation_remind_me_permission_blocked_banner").assertDoesNotExist()
        composeRule
            .onNodeWithTag("conversation_action_feedback_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("Reminder set for", substring = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun liveConversationViewModel_scheduleRemindMe_persistsAndReportsBlockedNoticeWhenNotificationsDenied() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

            val db = PrivateSmsDatabase.buildInMemoryForTest(app)
            try {
                val scopedRepo = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
                val threadId = 88L
                val sender = "+919876543210"
                val threadRecords =
                    listOf(
                        ThreadSmsRecord(
                            providerId = 1L,
                            threadId = threadId,
                            address = sender,
                            body = "Follow up on invoice",
                            timestampEpochMs = 1_700_000_000_000L,
                            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                            subId = 1,
                            isRead = true,
                        ),
                    )
                val repo =
                    object : TelephonyThreadRepository {
                        override suspend fun loadMessagesForThread(
                            threadId: Long,
                            fallbackAddress: String?,
                        ): List<ThreadSmsRecord> = threadRecords

                        override suspend fun loadThreadParticipants(threadId: Long): List<String> = emptyList()

                        override suspend fun resolveThreadId(address: String): Long? = threadId

                        override suspend fun markThreadAsRead(
                            threadId: Long,
                            fallbackAddress: String?,
                        ): Int = 0

                        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
                    }
                val vm =
                    LiveConversationViewModel(
                        scopedInboxRepository = scopedRepo,
                        telephonyThreadRepository = repo,
                        outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(app),
                        reminderDao = db.reminderDao(),
                        contactsResolver = EmptyContactsResolver,
                        ioDispatcher = Dispatchers.Unconfined,
                        draftSaveDebounceMs = 0L,
                        appContext = app,
                    )
                vm.bindConversation(senderAddress = sender, threadId = threadId)
                composeRule.waitForIdle()

                vm.scheduleRemindMe(message = null, preset = RemindMePreset.IN_ONE_HOUR)

                val reminders =
                    db
                        .reminderScheduleDao()
                        .observeAllRemindersWithSchedules()
                        .first()
                        .map { it.reminder }
                assertEquals(1, reminders.size)
                val feedback =
                    vm.uiState.value.actionFeedbackMessage
                        .orEmpty()
                assertTrue("Expected blocked-notifications notice, got: $feedback", feedback.contains("notifications are turned off"))
                assertFalse("Must not show misleading 'Reminder set for' confirmation", feedback.startsWith("Reminder set for"))
            } finally {
                db.close()
            }
        }

    private fun setConversationContent(
        lifecycleRegistry: LifecycleRegistry,
        onScheduleRemindMe: ((EvaluatedSmsMessage?, RemindMeScheduleRequest) -> Unit)? = null,
        onRequestNotificationPermission: (((Boolean) -> Unit) -> Unit)? = null,
    ) {
        val fakeLifecycleOwner =
            object : LifecycleOwner {
                override val lifecycle: Lifecycle
                    get() = lifecycleRegistry
            }
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeLifecycleOwner) {
                MySmsTheme {
                    ConversationMoveRuleScreen(
                        state = sampleState(),
                        onScheduleRemindMe = onScheduleRemindMe,
                        onRequestNotificationPermission = onRequestNotificationPermission,
                    )
                }
            }
        }
    }

    private fun sampleState(): ConversationMoveUiState {
        val sender = "AX-HDFCBK-S"
        val header = TraiHeaderParser.parse(sender)
        val message =
            EvaluatedSmsMessage(
                sms =
                    IncomingSms(
                        messageId = "m1",
                        sender = sender,
                        body = "Account statement ready for review.",
                        timestampEpochMs = 1_764_920_040_000L,
                        formattedTime = "10:14 AM",
                    ),
                decision =
                    ClassificationDecision(
                        messageId = "m1",
                        category = SmsCategory.TRANSACTIONS,
                        customFolderName = null,
                        labels = emptySet(),
                        transactionScore = 0.9,
                        promotionScore = 0.1,
                        confidence = 0.95,
                        traiHeader = header,
                        phishingBanner = null,
                        normalizedTemplateHash = "hash-m1",
                        winningRuleId = "rule-m1",
                        rulePackVersion = "1.0.0",
                        whyIsThisHere =
                            WhyIsThisHereInfo(
                                traiSuffix = header.suffix,
                                traiSignalSummary = "Service header",
                                traiPriorWeight = 0.5,
                                winningRuleId = "rule-m1",
                                winningSignalSummary = "Categorized automatically",
                                compactCardSummary = "Auto-categorized",
                                passbookNote = "",
                            ),
                    ),
                financialTransaction = null,
            )
        return ConversationMoveUiState(
            threadHeader = header,
            messages = listOf(message),
            selectedMessageId = message.sms.messageId,
        )
    }
}
