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
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.ConversationVibrationPattern
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.ChatSnoozeStatus
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationCandidate
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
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
@Suppress("TooManyFunctions")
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
        val snoozedThread =
            sampleThread(threadId = 402L, sender = "+919811122233").copy(
                isMuted = true,
                snoozedUntilEpochMillis = System.currentTimeMillis() + 3_600_000L,
            )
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
                    threads = listOf(unreadThread, snoozedThread),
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
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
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

    @Test
    fun `undoing single snooze on unmuted thread removes metadata and preference rows and unblocks alerts`() =
        withInMemoryDb { db ->
            val nowMillis = 1_765_500_000_000L
            val thread = sampleThread(threadId = 601L, sender = "+919820144601")
            val filter = privacyFilter(db = db, clockMillis = { nowMillis + 1_000L })

            val snapshot =
                db.withTransaction {
                    snoozeThreadsInDaos(
                        appMetadataDao = db.appMetadataDao(),
                        threadTriageStateDao = db.threadTriageStateDao(),
                        conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                        threads = listOf(thread),
                        preset = ChatSnoozePreset.ONE_HOUR,
                        nowMillis = nowMillis,
                    )
                }
            assertTrue(filter.isThreadOrSenderMuted(threadId = 601L, senderAddress = thread.senderAddress))

            db.withTransaction {
                restoreThreadTriageRollbackSnapshotInDaos(
                    threadTriageStateDao = db.threadTriageStateDao(),
                    appMetadataDao = db.appMetadataDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    snapshot = snapshot,
                )
            }

            assertNull(db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(thread)))
            assertNull(db.conversationNotificationPreferenceDao().getByThreadKey("thread:601"))
            assertNull(db.threadTriageStateDao().getByThreadKey("thread:601"))
            assertFalse(filter.isThreadOrSenderMuted(threadId = 601L, senderAddress = thread.senderAddress))
        }

    @Test
    fun `undoing snooze on thread with custom notification preferences restores exact prior preference fields`() =
        withInMemoryDb { db ->
            val nowMillis = 1_765_500_000_000L
            val thread = sampleThread(threadId = 602L, sender = "+919820144602")
            val customPref =
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:602",
                    alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                    isMuted = false,
                    soundUri = "content://settings/custom_ringtone",
                    vibrationEnabled = false,
                    bypassDnd = true,
                    updatedAtEpochMillis = nowMillis - 50_000L,
                    mutedUntilEpochMillis = null,
                    vibrationPattern = ConversationVibrationPattern.SHORT.name,
                )
            val priorTriage =
                ThreadTriageStateEntity(
                    threadKey = "thread:602",
                    isStarred = true,
                    isMuted = false,
                    updatedAtMillis = nowMillis - 50_000L,
                )
            db.conversationNotificationPreferenceDao().upsert(customPref)
            db.threadTriageStateDao().upsert(priorTriage)

            val snapshot =
                db.withTransaction {
                    snoozeThreadsInDaos(
                        appMetadataDao = db.appMetadataDao(),
                        threadTriageStateDao = db.threadTriageStateDao(),
                        conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                        threads = listOf(thread),
                        preset = ChatSnoozePreset.THREE_HOURS,
                        nowMillis = nowMillis,
                    )
                }
            db.withTransaction {
                restoreThreadTriageRollbackSnapshotInDaos(
                    threadTriageStateDao = db.threadTriageStateDao(),
                    appMetadataDao = db.appMetadataDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    snapshot = snapshot,
                )
            }

            assertNull(db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(thread)))
            assertEquals(customPref, db.conversationNotificationPreferenceDao().getByThreadKey("thread:602"))
            assertEquals(priorTriage, db.threadTriageStateDao().getByThreadKey("thread:602"))
            val filter = privacyFilter(db = db, clockMillis = { nowMillis + 1_000L })
            assertFalse(filter.isThreadOrSenderMuted(threadId = 602L, senderAddress = thread.senderAddress))
        }

    @Test
    fun `undoing unsnooze or unmute restores snooze expiry and allows automatic expiry reconciliation`() =
        withInMemoryDb { db ->
            val nowMillis = 1_765_500_000_000L
            val thread1 = sampleThread(threadId = 603L, sender = "+919820144603")
            val thread2 = sampleThread(threadId = 604L, sender = "+919820144604")
            val expectedUntil = computeChatSnoozeUntilEpochMillis(ChatSnoozePreset.ONE_HOUR, nowMillis)

            snoozeInTx(db, listOf(thread1, thread2), ChatSnoozePreset.ONE_HOUR, nowMillis)
            val clearSnapshot = clearSnoozeInTx(db, listOf(thread1, thread2), nowMillis + 5_000L)
            val activeFilter = privacyFilter(db = db, clockMillis = { nowMillis + 10_000L })
            assertFalse(activeFilter.isThreadOrSenderMuted(threadId = 603L, senderAddress = thread1.senderAddress))

            restoreInTx(db, clearSnapshot)

            assertEquals(expectedUntil.toString(), db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(thread1))?.metadataValue)
            assertEquals(expectedUntil, db.conversationNotificationPreferenceDao().getByThreadKey("thread:603")?.mutedUntilEpochMillis)
            assertTrue(db.threadTriageStateDao().getByThreadKey("thread:603")?.isMuted == true)
            assertTrue(activeFilter.isThreadOrSenderMuted(threadId = 603L, senderAddress = thread1.senderAddress))

            val afterExpiry = expectedUntil + 60_000L
            val reconcileStatus =
                PerThreadNotificationChannelManager.reconcileChatSnoozeState(
                    appMetadataDao = db.appMetadataDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    threadId = 603L,
                    sender = thread1.senderAddress,
                    nowMillis = afterExpiry,
                )
            assertEquals(ChatSnoozeStatus.EXPIRED_AND_CLEARED, reconcileStatus)
            assertFalse(db.threadTriageStateDao().getByThreadKey("thread:603")?.isMuted == true)

            val expiredFilter = privacyFilter(db = db, clockMillis = { afterExpiry })
            val batchResults =
                expiredFilter.evaluateIncomingNotifications(
                    listOf(
                        IncomingNotificationCandidate(
                            providerMessageUri = "content://sms/604",
                            threadId = 604L,
                            senderAddress = thread2.senderAddress,
                            messageBody = "Hello after expiry",
                        ),
                    ),
                )
            assertEquals(listOf(true), batchResults)
            assertFalse(db.threadTriageStateDao().getByThreadKey("thread:604")?.isMuted == true)
            assertNull(db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(thread2)))
        }

    @Test
    fun `undoing bulk snooze and bulk unsnooze across mixed threads restores each thread independently`() =
        withInMemoryDb { db ->
            val nowMillis = 1_765_500_000_000L
            val freshThread = sampleThread(threadId = 605L, sender = "+919820144605")
            val customThread = sampleThread(threadId = 606L, sender = "+919820144606")
            val snoozedThread = sampleThread(threadId = 607L, sender = "+919820144607")
            val customPref =
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:606",
                    alertLevel = ConversationAlertLevel.SILENT.name,
                    isMuted = false,
                    soundUri = "content://settings/silent_tone",
                    vibrationEnabled = false,
                    bypassDnd = true,
                    updatedAtEpochMillis = nowMillis - 10_000L,
                )
            val customTriage = ThreadTriageStateEntity(threadKey = "thread:606", isPinned = true, updatedAtMillis = nowMillis - 10_000L)
            db.conversationNotificationPreferenceDao().upsert(customPref)
            db.threadTriageStateDao().upsert(customTriage)
            val initialSnoozeUntil = computeChatSnoozeUntilEpochMillis(ChatSnoozePreset.ONE_HOUR, nowMillis)
            snoozeInTx(db, listOf(snoozedThread), ChatSnoozePreset.ONE_HOUR, nowMillis)

            val allThreads = listOf(freshThread, customThread, snoozedThread)
            val snoozeSnapshot = snoozeInTx(db, allThreads, ChatSnoozePreset.ONE_WEEK, nowMillis + 5_000L)
            restoreInTx(db, snoozeSnapshot)
            assertNull(db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(freshThread)))
            assertNull(db.conversationNotificationPreferenceDao().getByThreadKey("thread:605"))
            assertNull(db.threadTriageStateDao().getByThreadKey("thread:605"))
            assertEquals(customPref, db.conversationNotificationPreferenceDao().getByThreadKey("thread:606"))
            assertEquals(customTriage, db.threadTriageStateDao().getByThreadKey("thread:606"))
            assertEquals(
                initialSnoozeUntil.toString(),
                db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(snoozedThread))?.metadataValue,
            )
            assertEquals(initialSnoozeUntil, db.conversationNotificationPreferenceDao().getByThreadKey("thread:607")?.mutedUntilEpochMillis)

            val clearSnapshot = clearSnoozeInTx(db, allThreads, nowMillis + 10_000L)
            restoreInTx(db, clearSnapshot)
            assertNull(db.conversationNotificationPreferenceDao().getByThreadKey("thread:605"))
            assertEquals(customPref, db.conversationNotificationPreferenceDao().getByThreadKey("thread:606"))
            assertEquals(
                initialSnoozeUntil.toString(),
                db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(snoozedThread))?.metadataValue,
            )
            assertTrue(db.threadTriageStateDao().getByThreadKey("thread:607")?.isMuted == true)
        }

    @Test
    fun `ConversationNotificationPreferenceDao deleteByThreadKeys chunks over 500 keys cleanly`() =
        withInMemoryDb { db ->
            val dao = db.conversationNotificationPreferenceDao()
            val keysToDelete = (1..505).map { "thread:$it" }
            dao.upsertAll(keysToDelete.map { ConversationNotificationPreferenceEntity(threadKey = it) })
            dao.upsert(ConversationNotificationPreferenceEntity(threadKey = "thread:keep"))

            val deletedCount = dao.deleteByThreadKeys(keysToDelete)

            assertEquals(505, deletedCount)
            assertNull(dao.getByThreadKey("thread:1"))
            assertNull(dao.getByThreadKey("thread:505"))
            assertEquals("thread:keep", dao.getByThreadKey("thread:keep")?.threadKey)
        }

    @Test
    fun `bulk snooze and unmute use constant batched DAO calls instead of per-thread N+1 queries`() =
        withInMemoryDb { db ->
            val nowMillis = 1_765_500_000_000L
            val threads = (1..50).map { idx -> sampleThread(threadId = 1000L + idx, sender = "+9198201${idx.toString().padStart(5, '0')}") }
            val countingMetadataDao = CountingAppMetadataDao(db.appMetadataDao())
            val countingPrefDao = CountingConversationNotificationPreferenceDao(db.conversationNotificationPreferenceDao())

            snoozeThreadsInDaos(
                appMetadataDao = countingMetadataDao,
                threadTriageStateDao = db.threadTriageStateDao(),
                conversationNotificationPreferenceDao = countingPrefDao,
                threads = threads,
                preset = ChatSnoozePreset.ONE_HOUR,
                nowMillis = nowMillis,
            )

            assertEquals(0, countingMetadataDao.upsertValueCalls)
            assertEquals(0, countingMetadataDao.deleteByKeyCalls)
            assertEquals(1, countingMetadataDao.getByKeysCalls)
            assertEquals(1, countingMetadataDao.upsertAllCalls)
            assertEquals(0, countingPrefDao.singleUpsertCalls)
            assertEquals(1, countingPrefDao.getByThreadKeysCalls)
            assertEquals(1, countingPrefDao.upsertAllCalls)

            countingMetadataDao.reset()
            countingPrefDao.reset()

            clearStaleSnoozeOnUnmuteInDaos(
                appMetadataDao = countingMetadataDao,
                conversationNotificationPreferenceDao = countingPrefDao,
                threads = threads,
                nowMillis = nowMillis + 5_000L,
            )

            assertEquals(0, countingMetadataDao.upsertValueCalls)
            assertEquals(0, countingMetadataDao.deleteByKeyCalls)
            assertEquals(1, countingMetadataDao.getByKeysCalls)
            assertEquals(1, countingMetadataDao.deleteByKeysCalls)
            assertEquals(0, countingPrefDao.singleUpsertCalls)
            assertEquals(1, countingPrefDao.getByThreadKeysCalls)
            assertEquals(1, countingPrefDao.upsertAllCalls)
        }

    @Test
    fun `bulk snooze preserves createdAtEpochMillis, deduplicates aliased keys, and unmute skips non-muted threads`() =
        withInMemoryDb { db ->
            val createdAt = 1_765_400_000_000L
            val resnoozeAt = 1_765_500_000_000L
            val unmuteAt = 1_765_505_000_000L
            val thread1 = sampleThread(threadId = 2001L, sender = "+919820142001")
            val aliasA = sampleThread(threadId = -1L, sender = "+91 98201-42002").copy(threadKey = "addr:alias_a")
            val aliasB = sampleThread(threadId = -1L, sender = "+919820142002").copy(threadKey = "addr:alias_b")
            val unmutedThread = sampleThread(threadId = 2003L, sender = "+919820142003")

            val unmutedPref =
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:2003",
                    alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                    isMuted = false,
                    mutedUntilEpochMillis = null,
                    updatedAtEpochMillis = createdAt,
                )
            db.conversationNotificationPreferenceDao().upsert(unmutedPref)

            snoozeThreadsInDaos(
                appMetadataDao = db.appMetadataDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                threads = listOf(thread1),
                preset = ChatSnoozePreset.ONE_HOUR,
                nowMillis = createdAt,
            )
            snoozeThreadsInDaos(
                appMetadataDao = db.appMetadataDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                threads = listOf(thread1, aliasA, aliasB),
                preset = ChatSnoozePreset.THREE_HOURS,
                nowMillis = resnoozeAt,
            )

            val resnoozedMeta = db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(thread1))
            assertEquals(createdAt, resnoozedMeta?.createdAtEpochMillis)
            assertEquals(resnoozeAt, resnoozedMeta?.updatedAtEpochMillis)

            clearStaleSnoozeOnUnmuteInDaos(
                appMetadataDao = db.appMetadataDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                threads = listOf(thread1, aliasA, aliasB, unmutedThread),
                nowMillis = unmuteAt,
            )

            assertEquals(unmutedPref, db.conversationNotificationPreferenceDao().getByThreadKey("thread:2003"))
            assertEquals(false, db.conversationNotificationPreferenceDao().getByThreadKey("thread:2001")?.isMuted)
            assertNull(db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(thread1)))
            assertNull(db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(aliasA)))
        }

    @Test
    fun `bulk snooze and unmute chunk cleanly over 500 threads`() =
        withInMemoryDb { db ->
            val nowMillis = 1_765_500_000_000L
            val threads =
                (1..505).map { idx ->
                    sampleThread(
                        threadId = 3000L + idx,
                        sender = "+9198202${idx.toString().padStart(5, '0')}",
                    )
                }

            snoozeThreadsInDaos(
                appMetadataDao = db.appMetadataDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                threads = threads,
                preset = ChatSnoozePreset.ONE_HOUR,
                nowMillis = nowMillis,
            )

            assertTrue(db.threadTriageStateDao().getByThreadKey("thread:3001")?.isMuted == true)
            assertTrue(db.threadTriageStateDao().getByThreadKey("thread:3505")?.isMuted == true)
            assertEquals(true, db.conversationNotificationPreferenceDao().getByThreadKey("thread:3505")?.isMuted)

            clearStaleSnoozeOnUnmuteInDaos(
                appMetadataDao = db.appMetadataDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                threads = threads,
                nowMillis = nowMillis + 5_000L,
            )

            assertNull(db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(threads.first())))
            assertNull(db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(threads.last())))
            assertEquals(false, db.conversationNotificationPreferenceDao().getByThreadKey("thread:3001")?.isMuted)
            assertEquals(false, db.conversationNotificationPreferenceDao().getByThreadKey("thread:3505")?.isMuted)
        }

    private class CountingAppMetadataDao(
        private val delegate: AppMetadataDao,
    ) : AppMetadataDao by delegate {
        var getByKeysCalls: Int = 0
        var upsertValueCalls: Int = 0
        var upsertAllCalls: Int = 0
        var deleteByKeyCalls: Int = 0
        var deleteByKeysCalls: Int = 0

        override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
            getByKeysCalls += 1
            return delegate.getByKeys(keys)
        }

        override suspend fun upsertValue(
            key: String,
            value: String,
            nowMillis: Long,
        ) {
            upsertValueCalls += 1
            delegate.upsertValue(key, value, nowMillis)
        }

        override suspend fun upsertAll(entities: List<AppMetadataEntity>) {
            upsertAllCalls += 1
            delegate.upsertAll(entities)
        }

        override suspend fun deleteByKey(key: String) {
            deleteByKeyCalls += 1
            delegate.deleteByKey(key)
        }

        override suspend fun deleteByKeys(keys: List<String>) {
            deleteByKeysCalls += 1
            delegate.deleteByKeys(keys)
        }

        fun reset() {
            getByKeysCalls = 0
            upsertValueCalls = 0
            upsertAllCalls = 0
            deleteByKeyCalls = 0
            deleteByKeysCalls = 0
        }
    }

    private class CountingConversationNotificationPreferenceDao(
        private val delegate: ConversationNotificationPreferenceDao,
    ) : ConversationNotificationPreferenceDao by delegate {
        var getByThreadKeysCalls: Int = 0
        var singleUpsertCalls: Int = 0
        var upsertAllCalls: Int = 0

        override suspend fun getByThreadKeys(threadKeys: List<String>): List<ConversationNotificationPreferenceEntity> {
            getByThreadKeysCalls += 1
            return delegate.getByThreadKeys(threadKeys)
        }

        override suspend fun upsert(entity: ConversationNotificationPreferenceEntity) {
            singleUpsertCalls += 1
            delegate.upsert(entity)
        }

        override suspend fun upsertAll(entities: List<ConversationNotificationPreferenceEntity>) {
            upsertAllCalls += 1
            delegate.upsertAll(entities)
        }

        fun reset() {
            getByThreadKeysCalls = 0
            singleUpsertCalls = 0
            upsertAllCalls = 0
        }
    }

    private suspend fun snoozeInTx(
        db: PrivateSmsDatabase,
        threads: List<InboxThreadSummary>,
        preset: ChatSnoozePreset,
        nowMillis: Long,
    ): ThreadTriageRollbackSnapshot =
        db.withTransaction {
            snoozeThreadsInDaos(
                appMetadataDao = db.appMetadataDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                threads = threads,
                preset = preset,
                nowMillis = nowMillis,
            )
        }

    private suspend fun clearSnoozeInTx(
        db: PrivateSmsDatabase,
        threads: List<InboxThreadSummary>,
        nowMillis: Long,
    ): ThreadTriageRollbackSnapshot =
        db.withTransaction {
            clearThreadsSnoozeInDaos(
                appMetadataDao = db.appMetadataDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                threads = threads,
                nowMillis = nowMillis,
            )
        }

    private suspend fun restoreInTx(
        db: PrivateSmsDatabase,
        snapshot: ThreadTriageRollbackSnapshot,
    ) {
        db.withTransaction {
            restoreThreadTriageRollbackSnapshotInDaos(
                threadTriageStateDao = db.threadTriageStateDao(),
                appMetadataDao = db.appMetadataDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                snapshot = snapshot,
            )
        }
    }

    private fun privacyFilter(
        db: PrivateSmsDatabase,
        clockMillis: () -> Long,
    ): MessageNotificationPrivacyFilter =
        MessageNotificationPrivacyFilter(
            dao = db.vaultTrashDao(),
            threadTriageStateDao = db.threadTriageStateDao(),
            blockRuleMatcher = null,
            conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
            appMetadataDao = db.appMetadataDao(),
            clockMillis = clockMillis,
        )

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
