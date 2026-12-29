package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.ConversationVibrationPattern
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationCandidate
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.feature.inbox.ChatSnoozePreset
import com.mysmsapp.privatesms.feature.inbox.computeChatSnoozeUntilEpochMillis
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1081InboxMuteSnoozeRegressionTest {
    @Test
    fun `muting thread after expired snooze clears stale snooze markers and keeps incoming messages muted`() =
        withInMemoryDb { db ->
            val snoozeStart = 1_765_500_000_000L
            val thread = sampleThread(threadId = 701L, sender = "+919820144701")
            val snoozeUntil = computeChatSnoozeUntilEpochMillis(ChatSnoozePreset.ONE_HOUR, snoozeStart)

            db.withTransaction {
                snoozeThreadsInDaos(
                    appMetadataDao = db.appMetadataDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    threads = listOf(thread),
                    preset = ChatSnoozePreset.ONE_HOUR,
                    nowMillis = snoozeStart,
                )
            }

            // Advance past snooze expiry and mute from inbox before any incoming message reconciles snooze.
            val muteAt = snoozeUntil + 120_000L
            db.withTransaction {
                muteThreadsInDaos(
                    appMetadataDao = db.appMetadataDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    threads = listOf(thread),
                    nowMillis = muteAt,
                )
            }

            for (key in PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(701L, thread.senderAddress)) {
                assertNull("Expected snooze metadata key $key to be cleared on inbox mute", db.appMetadataDao().getByKey(key))
            }
            assertTrue(db.threadTriageStateDao().getByThreadKey("thread:701")?.isMuted == true)
            val pref = db.conversationNotificationPreferenceDao().getByThreadKey("thread:701")
            assertNull(pref?.mutedUntilEpochMillis)
            assertEquals(false, pref?.isMuted)

            // Incoming message after mute must stay suppressed and must not clear triage mute.
            val incomingAt = muteAt + 60_000L
            val filter = privacyFilter(db = db, clockMillis = { incomingAt })
            assertTrue(filter.isThreadOrSenderMuted(threadId = 701L, senderAddress = thread.senderAddress))
            val batchResults =
                filter.evaluateIncomingNotifications(
                    listOf(
                        IncomingNotificationCandidate(
                            providerMessageUri = "content://sms/701",
                            threadId = 701L,
                            senderAddress = thread.senderAddress,
                            messageBody = "Incoming after inbox mute",
                        ),
                    ),
                )
            assertEquals(listOf(false), batchResults)
            assertTrue(db.threadTriageStateDao().getByThreadKey("thread:701")?.isMuted == true)
        }

    @Test
    fun `undoing inbox mute after expired snooze restores prior triage, metadata, and timed preference state`() =
        withInMemoryDb { db ->
            val snoozeStart = 1_765_500_000_000L
            val thread = sampleThread(threadId = 702L, sender = "+919820144702")
            val snoozeUntil = computeChatSnoozeUntilEpochMillis(ChatSnoozePreset.ONE_HOUR, snoozeStart)

            db.withTransaction {
                snoozeThreadsInDaos(
                    appMetadataDao = db.appMetadataDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    threads = listOf(thread),
                    preset = ChatSnoozePreset.ONE_HOUR,
                    nowMillis = snoozeStart,
                )
            }
            val expectedMetaBeforeMute = db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(thread))
            val expectedTriageBeforeMute = db.threadTriageStateDao().getByThreadKey("thread:702")
            val expectedPrefBeforeMute = db.conversationNotificationPreferenceDao().getByThreadKey("thread:702")

            val muteAt = snoozeUntil + 60_000L
            val snapshot =
                db.withTransaction {
                    muteThreadsInDaos(
                        appMetadataDao = db.appMetadataDao(),
                        threadTriageStateDao = db.threadTriageStateDao(),
                        conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                        threads = listOf(thread),
                        nowMillis = muteAt,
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

            assertEquals(expectedMetaBeforeMute, db.appMetadataDao().getByKey(resolveInboxSnoozeMetadataKey(thread)))
            assertEquals(expectedTriageBeforeMute, db.threadTriageStateDao().getByThreadKey("thread:702"))
            assertEquals(expectedPrefBeforeMute, db.conversationNotificationPreferenceDao().getByThreadKey("thread:702"))
        }

    @Test
    fun `muting thread preserves permanent per-chat notification preferences where mutedUntilEpochMillis is null`() =
        withInMemoryDb { db ->
            val nowMillis = 1_765_500_000_000L
            val customThread = sampleThread(threadId = 703L, sender = "+919820144703")
            val permanentMutedThread = sampleThread(threadId = 704L, sender = "+919820144704")
            val (highPriorityPref, permanentMutedPref) = samplePermanentPreferences(nowMillis)

            db.conversationNotificationPreferenceDao().upsertAll(listOf(highPriorityPref, permanentMutedPref))
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:703",
                    isPinned = true,
                    isMuted = false,
                    updatedAtMillis = nowMillis - 10_000L,
                ),
            )

            val snapshot =
                db.withTransaction {
                    muteThreadsInDaos(
                        appMetadataDao = db.appMetadataDao(),
                        threadTriageStateDao = db.threadTriageStateDao(),
                        conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                        threads = listOf(customThread, permanentMutedThread),
                        nowMillis = nowMillis,
                    )
                }

            assertEquals(highPriorityPref, db.conversationNotificationPreferenceDao().getByThreadKey("thread:703"))
            assertEquals(permanentMutedPref, db.conversationNotificationPreferenceDao().getByThreadKey("thread:704"))
            assertTrue(snapshot.notificationPreferences.isEmpty())
            assertTrue(db.threadTriageStateDao().getByThreadKey("thread:703")?.isMuted == true)
            assertTrue(db.threadTriageStateDao().getByThreadKey("thread:704")?.isMuted == true)

            val filter = privacyFilter(db = db, clockMillis = { nowMillis + 5_000L })
            assertTrue(filter.isThreadOrSenderMuted(threadId = 703L, senderAddress = customThread.senderAddress))
            assertTrue(filter.isThreadOrSenderMuted(threadId = 704L, senderAddress = permanentMutedThread.senderAddress))

            db.withTransaction {
                restoreThreadTriageRollbackSnapshotInDaos(
                    threadTriageStateDao = db.threadTriageStateDao(),
                    appMetadataDao = db.appMetadataDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    snapshot = snapshot,
                )
            }
            assertFalse(db.threadTriageStateDao().getByThreadKey("thread:703")?.isMuted == true)
            assertEquals(highPriorityPref, db.conversationNotificationPreferenceDao().getByThreadKey("thread:703"))
            assertEquals(permanentMutedPref, db.conversationNotificationPreferenceDao().getByThreadKey("thread:704"))
        }

    private fun samplePermanentPreferences(
        nowMillis: Long,
    ): Pair<ConversationNotificationPreferenceEntity, ConversationNotificationPreferenceEntity> {
        val highPriorityPref =
            ConversationNotificationPreferenceEntity(
                threadKey = "thread:703",
                alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                isMuted = false,
                soundUri = "content://settings/priority_tone",
                vibrationEnabled = true,
                bypassDnd = true,
                updatedAtEpochMillis = nowMillis - 10_000L,
                mutedUntilEpochMillis = null,
                vibrationPattern = ConversationVibrationPattern.LONG.name,
            )
        val permanentMutedPref =
            ConversationNotificationPreferenceEntity(
                threadKey = "thread:704",
                alertLevel = ConversationAlertLevel.MUTED.name,
                isMuted = true,
                soundUri = null,
                vibrationEnabled = false,
                bypassDnd = false,
                updatedAtEpochMillis = nowMillis - 10_000L,
                mutedUntilEpochMillis = null,
            )
        return highPriorityPref to permanentMutedPref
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
