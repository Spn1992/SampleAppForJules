package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.feature.inbox.ChatSnoozePreset
import com.mysmsapp.privatesms.feature.inbox.computeChatSnoozeUntilEpochMillis
import com.mysmsapp.privatesms.feature.settings.SwipeActionUiOption
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN976InboxSnoozePersistenceTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Suppress("LongMethod")
    fun `InboxHomeScreen wires MUTE and SNOOZE swipes, row overflow snooze, and selection bar snooze without marking read`() {
        val unreadThread = sampleThread(threadId = 401L, sender = "+919820144120").copy(isMuted = false)
        val mutedThread = sampleThread(threadId = 402L, sender = "+919811122233").copy(isMuted = true)
        val muteCalls = mutableListOf<Pair<List<String>, Boolean>>()
        val snoozeCalls = mutableListOf<Pair<List<String>, ChatSnoozePreset>>()
        val clearSnoozeCalls = mutableListOf<List<String>>()
        var markReadCalls = 0

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = false,
                    sortingState = InboxSortingState.UpToDate(2),
                    threads = listOf(unreadThread, mutedThread),
                    onOpenSettingsClick = {},
                    leftSwipeAction = InboxSwipeAction.MUTE,
                    rightSwipeAction = InboxSwipeAction.SNOOZE,
                    onToggleMuteThreads = { targets, muted -> muteCalls += targets.map { it.threadKey } to muted },
                    onSnoozeThreads = { targets, preset -> snoozeCalls += targets.map { it.threadKey } to preset },
                    onClearSnoozeThreads = { targets -> clearSnoozeCalls += targets.map { it.threadKey } },
                    onToggleReadThreads = { _, _ -> markReadCalls += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:401")).performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertEquals(listOf(listOf("thread:401") to true), muteCalls)

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:401")).performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_snooze_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_snooze_clear_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_snooze_preset_${ChatSnoozePreset.ONE_HOUR.name}").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf("thread:401") to ChatSnoozePreset.ONE_HOUR), snoozeCalls)

        composeRule.onNodeWithTag(InboxTestTags.threadOverflowMenu("thread:401")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowAction("thread:401", "snooze")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_snooze_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_snooze_preset_${ChatSnoozePreset.THREE_HOURS.name}").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("thread:401") to ChatSnoozePreset.THREE_HOURS, snoozeCalls.last())

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:401")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:402")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_SNOOZE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_snooze_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_snooze_clear_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_snooze_clear_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf("thread:401", "thread:402")), clearSnoozeCalls)
        assertEquals("Snoozing from inbox must never mark unread threads as read", 0, markReadCalls)
    }

    @Test
    fun `resolveEffectiveSwipeAction maps MUTE and SNOOZE overrides`() {
        assertEquals(
            InboxSwipeAction.MUTE,
            resolveEffectiveSwipeAction(InboxSwipeAction.DEFAULT_LEFT, SwipeActionUiOption.MUTE),
        )
        assertEquals(
            InboxSwipeAction.SNOOZE,
            resolveEffectiveSwipeAction(InboxSwipeAction.DEFAULT_RIGHT, SwipeActionUiOption.SNOOZE),
        )
    }

    @Test
    fun `snoozeThreadsInDaos persists snooze metadata, triage mute, and notification preferences`() =
        withInMemoryDb { db ->
            val nowMillis = 1_765_500_000_000L
            val thread1 = sampleThread(threadId = 501L, sender = "+919820144120")
            val thread2 = sampleThread(threadId = 502L, sender = "+919811122233")
            val expectedUntil = computeChatSnoozeUntilEpochMillis(ChatSnoozePreset.THREE_HOURS, nowMillis)

            snoozeThreadsInDaos(
                appMetadataDao = db.appMetadataDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                threads = listOf(thread1, thread2),
                preset = ChatSnoozePreset.THREE_HOURS,
                nowMillis = nowMillis,
            )

            assertEquals(
                expectedUntil.toString(),
                db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(thread1))?.metadataValue,
            )
            assertEquals(
                expectedUntil.toString(),
                db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(thread2))?.metadataValue,
            )
            assertTrue(db.threadTriageStateDao().getByThreadKey("thread:501")?.isMuted == true)
            assertTrue(db.threadTriageStateDao().getByThreadKey("thread:502")?.isMuted == true)

            val pref1 =
                PerThreadNotificationChannelManager.resolvePreferenceForConversation(
                    dao = db.conversationNotificationPreferenceDao(),
                    threadId = 501L,
                    sender = thread1.senderAddress,
                )
            assertEquals(ConversationAlertLevel.MUTED.name, pref1?.alertLevel)
            assertEquals(true, pref1?.isMuted)
            assertEquals(expectedUntil, pref1?.mutedUntilEpochMillis)
        }

    @Test
    fun `clearStaleSnoozeOnUnmuteInDaos deletes all candidate snooze keys and clears mutedUntilEpochMillis`() =
        withInMemoryDb { db ->
            val nowMillis = 1_765_500_000_000L
            val thread = sampleThread(threadId = 501L, sender = "+919820144120")
            val untilMillis = computeChatSnoozeUntilEpochMillis(ChatSnoozePreset.ONE_HOUR, nowMillis)

            snoozeThreadsInDaos(
                appMetadataDao = db.appMetadataDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                threads = listOf(thread),
                preset = ChatSnoozePreset.ONE_HOUR,
                nowMillis = nowMillis,
            )
            db.appMetadataDao().upsertValue(
                key = "${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}thread:501",
                value = untilMillis.toString(),
                nowMillis = nowMillis,
            )

            clearStaleSnoozeOnUnmuteInDaos(
                appMetadataDao = db.appMetadataDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                threads = listOf(thread),
                nowMillis = nowMillis + 1_000L,
            )

            for (key in PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(501L, thread.senderAddress)) {
                assertNull("Expected snooze metadata key $key to be deleted on unmute", db.appMetadataDao().getByKey(key))
            }
            val pref =
                PerThreadNotificationChannelManager.resolvePreferenceForConversation(
                    dao = db.conversationNotificationPreferenceDao(),
                    threadId = 501L,
                    sender = thread.senderAddress,
                )
            assertEquals(false, pref?.isMuted)
            assertEquals(ConversationAlertLevel.DEFAULT.name, pref?.alertLevel)
            assertNull(pref?.mutedUntilEpochMillis)
        }

    @Test
    fun `clearThreadsSnoozeInDaos clears snooze metadata, triage mute, and notification preferences`() =
        withInMemoryDb { db ->
            val nowMillis = 1_765_500_000_000L
            val thread = sampleThread(threadId = 502L, sender = "+919811122233")

            snoozeThreadsInDaos(
                appMetadataDao = db.appMetadataDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                threads = listOf(thread),
                preset = ChatSnoozePreset.ONE_WEEK,
                nowMillis = nowMillis,
            )
            clearThreadsSnoozeInDaos(
                appMetadataDao = db.appMetadataDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                threads = listOf(thread),
                nowMillis = nowMillis + 2_000L,
            )

            assertNull(db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(thread)))
            assertFalse(db.threadTriageStateDao().getByThreadKey("thread:502")?.isMuted == true)
            val pref =
                PerThreadNotificationChannelManager.resolvePreferenceForConversation(
                    dao = db.conversationNotificationPreferenceDao(),
                    threadId = 502L,
                    sender = thread.senderAddress,
                )
            assertEquals(false, pref?.isMuted)
            assertNull(pref?.mutedUntilEpochMillis)
        }

    private fun withInMemoryDb(block: suspend (PrivateSmsDatabase) -> Unit) =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                block(db)
            } finally {
                db.close()
            }
        }

    private fun sampleThread(
        threadId: Long,
        sender: String,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$threadId",
            threadId = threadId,
            senderAddress = sender,
            displayTitle = "Contact $threadId",
            avatarInitials = "C",
            snippet = "Unread message",
            timestampEpochMs = 1_765_500_000_000L,
            formattedTimestamp = "2m",
            unreadCount = 2,
            isMms = false,
            category = SmsCategory.PERSONAL,
        )
}
