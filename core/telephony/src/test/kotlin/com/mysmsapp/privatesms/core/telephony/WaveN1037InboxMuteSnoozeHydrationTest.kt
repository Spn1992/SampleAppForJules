package com.mysmsapp.privatesms.core.telephony

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1037InboxMuteSnoozeHydrationTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: InMemorySmsProvider
    private var fakeClockMs: Long = BASE_NOW_MS

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        fakeClockMs = BASE_NOW_MS
        database =
            Room
                .inMemoryDatabaseBuilder(app, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        smsProvider =
            Robolectric.setupContentProvider(
                InMemorySmsProvider::class.java,
                Telephony.Sms.CONTENT_URI.authority!!,
            )
        smsProvider.reset()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `hydrates permanent mute, active thread and sender snoozes, expired snooze reconciliation, and unmute transitions`() =
        runTest {
            smsProvider.addSms(id = 1L, threadId = 101L, address = "+919820144101", body = "Permanent mute", dateMs = BASE_NOW_MS - 60_000L)
            smsProvider.addSms(id = 2L, threadId = 102L, address = "+919820144102", body = "Thread snooze", dateMs = BASE_NOW_MS - 50_000L)
            smsProvider.addSms(
                id = 3L,
                threadId = 103L,
                address = "+91 98201-44103",
                body = "Sender snooze",
                dateMs = BASE_NOW_MS - 40_000L,
            )
            smsProvider.addSms(id = 4L, threadId = 104L, address = "+919820144104", body = "Expired snooze", dateMs = BASE_NOW_MS - 30_000L)
            smsProvider.addSms(
                id = 5L,
                threadId = 105L,
                address = "+919820144105",
                body = "Pref permanent mute",
                dateMs =
                    BASE_NOW_MS - 20_000L,
            )
            smsProvider.addSms(id = 6L, threadId = 106L, address = "+919820144106", body = "Normal thread", dateMs = BASE_NOW_MS - 10_000L)

            val triageDao = database.threadTriageStateDao()
            val prefDao = database.conversationNotificationPreferenceDao()

            val activeUntil = BASE_NOW_MS + 3_600_000L
            val senderUntil = BASE_NOW_MS + 7_200_000L
            val expiredUntil = BASE_NOW_MS - 5_000L

            // 101: permanently muted via triage
            triageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:101",
                    isMuted = true,
                    updatedAtMillis = BASE_NOW_MS - 1_000L,
                ),
            )
            // 102: actively snoozed via thread:<id>
            triageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:102",
                    isMuted = true,
                    updatedAtMillis = BASE_NOW_MS - 1_000L,
                ),
            )
            prefDao.upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:102",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    mutedUntilEpochMillis = activeUntil,
                    updatedAtEpochMillis = BASE_NOW_MS - 1_000L,
                ),
            )
            // 103: actively snoozed via sender:<normalized> (from conversation settings)
            prefDao.upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "sender:+919820144103",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    mutedUntilEpochMillis = senderUntil,
                    updatedAtEpochMillis = BASE_NOW_MS - 1_000L,
                ),
            )
            // 104: expired snooze with stale triage.isMuted = true
            triageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:104",
                    isMuted = true,
                    updatedAtMillis = BASE_NOW_MS - 20_000L,
                ),
            )
            prefDao.upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:104",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    mutedUntilEpochMillis = expiredUntil,
                    updatedAtEpochMillis = BASE_NOW_MS - 20_000L,
                ),
            )
            // 105: permanently muted via conversation notification preference (no triage row)
            prefDao.upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:105",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    mutedUntilEpochMillis = null,
                    updatedAtEpochMillis = BASE_NOW_MS - 1_000L,
                ),
            )

            val loader = buildLoader()
            val firstPass = loader.loadThreadsReadOnly().associateBy { it.threadKey }

            val permanent = firstPass.getValue("thread:101")
            assertTrue(permanent.isMuted)
            assertNull(permanent.snoozedUntilEpochMillis)
            assertFalse(permanent.isSnoozedAt(fakeClockMs))
            assertTrue(permanent.isEffectivelyMutedAt(fakeClockMs))

            val threadSnoozed = firstPass.getValue("thread:102")
            assertTrue(threadSnoozed.isMuted)
            assertEquals(activeUntil, threadSnoozed.snoozedUntilEpochMillis)
            assertTrue(threadSnoozed.isSnoozedAt(fakeClockMs))
            assertTrue(threadSnoozed.isEffectivelyMutedAt(fakeClockMs))

            val senderSnoozed = firstPass.getValue("thread:103")
            assertTrue(senderSnoozed.isMuted)
            assertEquals(senderUntil, senderSnoozed.snoozedUntilEpochMillis)
            assertTrue(senderSnoozed.isSnoozedAt(fakeClockMs))

            val expired = firstPass.getValue("thread:104")
            assertFalse("Expired timed snooze must not remain muted", expired.isMuted)
            assertNull("Expired timed snooze must clear snoozedUntilEpochMillis", expired.snoozedUntilEpochMillis)
            assertFalse(expired.isSnoozedAt(fakeClockMs))
            assertFalse(expired.isEffectivelyMutedAt(fakeClockMs))

            val prefPermanent = firstPass.getValue("thread:105")
            assertTrue(prefPermanent.isMuted)
            assertNull(prefPermanent.snoozedUntilEpochMillis)

            val normal = firstPass.getValue("thread:106")
            assertFalse(normal.isMuted)
            assertNull(normal.snoozedUntilEpochMillis)

            // Unmute thread:101 and clear snooze on thread:102
            triageDao.upsert(ThreadTriageStateEntity(threadKey = "thread:101", isMuted = false, updatedAtMillis = BASE_NOW_MS + 1_000L))
            triageDao.upsert(ThreadTriageStateEntity(threadKey = "thread:102", isMuted = false, updatedAtMillis = BASE_NOW_MS + 1_000L))
            prefDao.upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:102",
                    alertLevel = ConversationAlertLevel.DEFAULT.name,
                    isMuted = false,
                    mutedUntilEpochMillis = null,
                    updatedAtEpochMillis = BASE_NOW_MS + 1_000L,
                ),
            )
            // Re-mute thread:104 AFTER its snooze expired
            triageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:104",
                    isMuted = true,
                    updatedAtMillis = BASE_NOW_MS + 1_000L,
                ),
            )

            val secondPass = loader.loadThreadsReadOnly().associateBy { it.threadKey }
            assertFalse(secondPass.getValue("thread:101").isMuted)
            assertNull(secondPass.getValue("thread:101").snoozedUntilEpochMillis)
            assertFalse(secondPass.getValue("thread:102").isMuted)
            assertNull(secondPass.getValue("thread:102").snoozedUntilEpochMillis)
            assertTrue(
                "Explicit permanent mute after snooze expiry should take effect",
                secondPass.getValue("thread:104").isMuted,
            )
            assertNull(secondPass.getValue("thread:104").snoozedUntilEpochMillis)
        }

    @Test
    fun `incremental snapshot diffing rebuilds only affected rows on preference change and snooze expiry`() =
        runTest {
            val messageTime = BASE_NOW_MS - 3 * 3_600_000L
            for (i in 1..6) {
                smsProvider.addSms(
                    id = i.toLong(),
                    threadId = 200L + i,
                    address = "+91982015500$i",
                    body = "Message $i",
                    dateMs = messageTime + i * 1_000L,
                )
            }
            val prefDao = database.conversationNotificationPreferenceDao()
            val loader = buildLoader()

            val initial = loader.loadThreadsReadOnly().associateBy { it.threadKey }
            assertEquals(6, initial.size)
            assertEquals(6L, loader.summaryBuildCountForTesting())

            // Incremental update 1: snooze only thread:201 (by sender key) within the same minute bucket
            loader.resetSummaryBuildCountForTesting()
            val snoozeUntil = fakeClockMs + 30_000L
            prefDao.upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "sender:+919820155001",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    mutedUntilEpochMillis = snoozeUntil,
                    updatedAtEpochMillis = fakeClockMs,
                ),
            )
            val afterSnooze = loader.loadThreadsReadOnly().associateBy { it.threadKey }
            assertEquals(1L, loader.summaryBuildCountForTesting())
            val snoozed = afterSnooze.getValue("thread:201")
            assertTrue(snoozed.isMuted)
            assertEquals(snoozeUntil, snoozed.snoozedUntilEpochMillis)
            assertNotNull(afterSnooze["thread:202"])
            assertFalse(afterSnooze.getValue("thread:202").isMuted)

            // Incremental update 2: advance clock past snoozeUntil (no DB write!) -> rebuilds only thread:201
            loader.resetSummaryBuildCountForTesting()
            fakeClockMs = snoozeUntil + 1_000L
            val afterExpiry = loader.loadThreadsReadOnly().associateBy { it.threadKey }
            assertEquals(1L, loader.summaryBuildCountForTesting())
            val expired = afterExpiry.getValue("thread:201")
            assertFalse(expired.isMuted)
            assertNull(expired.snoozedUntilEpochMillis)
        }

    private fun buildLoader(): ContentResolverTelephonyInboxThreadLoader =
        ContentResolverTelephonyInboxThreadLoader(
            context = app,
            accessGuard = authorizedGuard(),
            ioDispatcher = Dispatchers.Unconfined,
            contactsResolver = EmptyContactsResolver,
            threadTriageStateDao = database.threadTriageStateDao(),
            conversationNotificationPreferenceDao = database.conversationNotificationPreferenceDao(),
        ).apply {
            clockMillisProvider = { fakeClockMs }
        }

    private fun authorizedGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore =
                object : OnboardingStateStore {
                    override val completionState: StateFlow<OnboardingCompletionState> =
                        MutableStateFlow(OnboardingCompletionState.Completed)

                    override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

                    override suspend fun markOnboardingCompleted() = Unit
                },
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = app.packageName
                    override val sdkInt: Int = Build.VERSION.SDK_INT

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

                    override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
                },
        )

    class InMemorySmsProvider : ContentProvider() {
        private data class SmsRow(
            val id: Long,
            val threadId: Long,
            val address: String,
            val body: String,
            val dateMs: Long,
            val read: Int = 1,
            val type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
            val subId: Int = -1,
        )

        private val rows = mutableListOf<SmsRow>()

        fun reset() {
            rows.clear()
        }

        fun addSms(
            id: Long,
            threadId: Long,
            address: String,
            body: String,
            dateMs: Long,
        ) {
            rows += SmsRow(id = id, threadId = threadId, address = address, body = body, dateMs = dateMs)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                projection?.takeIf { it.isNotEmpty() } ?: arrayOf(
                    BaseColumns._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.READ,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.SUBSCRIPTION_ID,
                )
            val filtered = filterRows(uri, selection, selectionArgs)
            val cursor = MatrixCursor(cols)
            for (row in filtered) {
                val values =
                    Array<Any?>(cols.size) { index ->
                        when (cols[index]) {
                            BaseColumns._ID -> row.id
                            Telephony.Sms.THREAD_ID -> row.threadId
                            Telephony.Sms.ADDRESS -> row.address
                            Telephony.Sms.BODY -> row.body
                            Telephony.Sms.DATE -> row.dateMs
                            Telephony.Sms.READ -> row.read
                            Telephony.Sms.TYPE -> row.type
                            Telephony.Sms.SUBSCRIPTION_ID -> row.subId
                            else -> null
                        }
                    }
                cursor.addRow(values)
            }
            return cursor
        }

        private fun filterRows(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): List<SmsRow> {
            val isDraft = uri == Telephony.Sms.Draft.CONTENT_URI
            val base =
                if (isDraft) {
                    rows.filter { it.type == Telephony.Sms.MESSAGE_TYPE_DRAFT }
                } else {
                    rows.toList()
                }
            val sel = selection.orEmpty()
            var result = base
            if (sel.contains("_id > ?") && !selectionArgs.isNullOrEmpty()) {
                val minId = selectionArgs[0].toLongOrNull() ?: 0L
                result = result.filter { it.id > minId }
            }
            if (sel.contains("read = 0")) {
                result = result.filter { it.read == 0 }
            }
            return result.sortedBy { it.id }
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    companion object {
        private const val BASE_NOW_MS: Long = 1_765_500_000_000L
    }
}
