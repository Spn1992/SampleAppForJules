package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class IncrementalThreadSummaryCacheTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: IncrementalTestSmsProvider

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_PHONE_STATE,
        )
        database =
            Room
                .inMemoryDatabaseBuilder(app, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        smsProvider = Robolectric.setupContentProvider(IncrementalTestSmsProvider::class.java, "sms")
        smsProvider.clear()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `incremental sync only rebuilds summaries for updated and added threads while preserving exact sorted order`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            seedThreads(count = 40, baseNow = baseNow, ageOffsetMs = 3L * 60L * 60_000L)
            val clock = AtomicLong(baseNow)
            val loader = createLoader(clock = clock)

            val initial = loader.loadThreadsReadOnly()
            assertEquals(40, initial.size)
            assertEquals(40L, loader.summaryBuildCountForTesting())
            assertStrictlyOrderedDescending(initial)

            // No-op incremental sync rebuilds 0 summaries.
            loader.resetSummaryBuildCountForTesting()
            val unchanged = loader.loadThreadsReadOnly()
            assertEquals(0L, loader.summaryBuildCountForTesting())
            assertEquals(initial, unchanged)

            // Update existing thread 35 (becomes newest) + add brand-new thread 41 (middle timestamp).
            val middleTimestamp = initial[10].timestampEpochMs + 1_000L
            smsProvider.addRow(41L, 35L, "+919800000035", "Newest reply on thread 35", baseNow - 10_000L, read = 0)
            smsProvider.addRow(42L, 41L, "+919800000041", "Middle timestamp new thread", middleTimestamp, read = 0)

            val updated = loader.loadThreadsReadOnly()
            assertEquals("Only the 2 dirty/added threads should be rebuilt", 2L, loader.summaryBuildCountForTesting())
            assertEquals(41, updated.size)
            assertStrictlyOrderedDescending(updated)
            assertEquals(35L, updated.first().threadId)
            assertEquals("Newest reply on thread 35", updated.first().snippet)
            assertEquals(1, updated.first().unreadCount)
            assertTrue(updated.any { it.threadId == 41L && it.timestampEpochMs == middleTimestamp })
        }

    @Test
    fun `incremental sync handles triage pinning, draft-only additions, and removals without rebuilding untouched threads`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            seedThreads(count = 20, baseNow = baseNow, ageOffsetMs = 3L * 60L * 60_000L)
            val clock = AtomicLong(baseNow)
            val loader = createLoader(clock = clock)

            val initial = loader.loadThreadsReadOnly()
            assertEquals(20, initial.size)
            assertEquals(20L, loader.summaryBuildCountForTesting())

            // Pin thread 18 -> only thread 18 rebuilt and repositioned to index 0.
            loader.resetSummaryBuildCountForTesting()
            database.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(threadKey = "thread:18", isPinned = true, pinnedAtMillis = baseNow),
            )
            val afterPin = loader.loadThreadsReadOnly()
            assertEquals(1L, loader.summaryBuildCountForTesting())
            assertEquals(18L, afterPin.first().threadId)
            assertTrue(afterPin.first().isPinned)

            // Add a draft-only thread -> only the new draft thread is rebuilt.
            loader.resetSummaryBuildCountForTesting()
            smsProvider.addRow(
                id = 21L,
                threadId = 21L,
                address = "+919800000021",
                body = "Unsent draft text",
                date = baseNow - 5_000L,
                read = 0,
                type = Telephony.Sms.MESSAGE_TYPE_DRAFT,
            )
            val afterDraft = loader.loadThreadsReadOnly()
            assertEquals(1L, loader.summaryBuildCountForTesting())
            assertEquals(21, afterDraft.size)
            assertEquals(0, afterDraft.first { it.threadId == 21L }.unreadCount)
            assertEquals("Unsent draft text", loader.draftsByThreadKey.value["thread:21"]?.draftBody)

            // Remove thread 10 incrementally -> 0 summaries rebuilt, thread 10 removed, order intact.
            loader.resetSummaryBuildCountForTesting()
            loader.removeThreadFromCacheForTesting("thread:10")
            val afterRemoval = loader.loadThreadsReadOnly()
            assertEquals(0L, loader.summaryBuildCountForTesting())
            assertEquals(20, afterRemoval.size)
            assertFalse(afterRemoval.any { it.threadId == 10L })
            assertEquals(18L, afterRemoval.first().threadId)
        }

    @Test
    fun `minute rollover updates only recent threads while day rollover, SIM, contact, and cache invalidation trigger full rebuild`() =
        runTest {
            val baseNow = 1_765_020_000_000L
            seedThreads(count = 12, baseNow = baseNow, ageOffsetMs = 3L * 60L * 60_000L, subId = 1)
            val clock = AtomicLong(baseNow)
            var currentSimSlotIndex = 0
            val simProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getDefaultSmsSubscriptionId(): Int = 1

                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(
                                subscriptionId = 1,
                                simSlotIndex = currentSimSlotIndex,
                                carrierName = if (currentSimSlotIndex == 0) "Airtel" else "Jio",
                                displayName = if (currentSimSlotIndex == 0) "SIM 1" else "SIM 2",
                            ),
                        )
                }
            val contactsResolver = AndroidContactsResolver(app)
            val loader = createLoader(clock = clock, contactsResolver = contactsResolver, activeSimProvider = simProvider)

            val initial = loader.loadThreadsReadOnly()
            assertEquals(12, initial.size)
            assertEquals(12L, loader.summaryBuildCountForTesting())

            // Add 1 recent message (1 minute old), then advance clock by 2 minutes (same day).
            smsProvider.addRow(13L, 13L, "+919800000013", "Recent chat", baseNow - 60_000L, read = 1, subId = 1)
            loader.resetSummaryBuildCountForTesting()
            val withRecent = loader.loadThreadsReadOnly()
            assertEquals(1L, loader.summaryBuildCountForTesting())
            assertEquals("1m", withRecent.first { it.threadId == 13L }.formattedTimestamp)

            clock.set(baseNow + 2L * 60_000L)
            loader.resetSummaryBuildCountForTesting()
            val afterMinuteTick = loader.loadThreadsReadOnly()
            assertEquals("Only recent thread within 1h should rebuild on minute rollover", 1L, loader.summaryBuildCountForTesting())
            assertEquals("3m", afterMinuteTick.first { it.threadId == 13L }.formattedTimestamp)

            // Day rollover (+24h) -> full rebuild of all 13 threads.
            clock.set(baseNow + 24L * 60L * 60_000L)
            loader.resetSummaryBuildCountForTesting()
            val afterDayRollover = loader.loadThreadsReadOnly()
            assertEquals(13L, loader.summaryBuildCountForTesting())
            assertEquals("Yesterday", afterDayRollover.first { it.threadId == 13L }.formattedTimestamp)

            // SIM metadata change -> full rebuild with updated badge.
            currentSimSlotIndex = 1
            loader.resetSummaryBuildCountForTesting()
            val afterSimChange = loader.loadThreadsReadOnly()
            assertEquals(13L, loader.summaryBuildCountForTesting())
            assertTrue(afterSimChange.all { it.simBadgeLabel == "SIM 2" })

            // Contact cache generation change & explicit invalidateCache -> full rebuild.
            contactsResolver.clearCache()
            loader.resetSummaryBuildCountForTesting()
            loader.loadThreadsReadOnly()
            assertEquals(13L, loader.summaryBuildCountForTesting())

            loader.invalidateCache()
            loader.resetSummaryBuildCountForTesting()
            loader.loadThreadsReadOnly()
            assertEquals(13L, loader.summaryBuildCountForTesting())
        }

    private fun seedThreads(
        count: Int,
        baseNow: Long,
        ageOffsetMs: Long,
        subId: Int = -1,
    ) {
        for (i in 1..count) {
            smsProvider.addRow(
                id = i.toLong(),
                threadId = i.toLong(),
                address = "+91980000%04d".format(i),
                body = "Thread message $i",
                date = baseNow - ageOffsetMs - i * 5L * 60_000L,
                read = 1,
                subId = subId,
            )
        }
    }

    private fun createLoader(
        clock: AtomicLong,
        contactsResolver: ContactsResolver = EmptyContactsResolver,
        activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    ): ContentResolverTelephonyInboxThreadLoader =
        ContentResolverTelephonyInboxThreadLoader(
            context = app,
            accessGuard = authorizedGuard(),
            ioDispatcher = Dispatchers.Unconfined,
            threadTriageStateDao = database.threadTriageStateDao(),
            contactsResolver = contactsResolver,
            activeSimProvider = activeSimProvider,
        ).apply {
            clockMillisProvider = { clock.get() }
        }

    private fun assertStrictlyOrderedDescending(summaries: List<com.mysmsapp.privatesms.core.model.InboxThreadSummary>) {
        for (i in 1 until summaries.size) {
            assertTrue(
                "Expected thread[${i - 1}] >= thread[$i]",
                summaries[i - 1].timestampEpochMs >= summaries[i].timestampEpochMs,
            )
        }
    }

    private fun authorizedGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore =
                object : OnboardingStateStore {
                    override val completionState =
                        MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)

                    override suspend fun markOnboardingCompleted() = Unit

                    override suspend fun resetOnboarding() = Unit

                    override fun isOnboardingCompletedSync(): Boolean = true
                },
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = app.packageName
                    override val sdkInt: Int = 34

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
        )

    private data class TestSmsRow(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val date: Long,
        val read: Int,
        val type: Int,
        val subId: Int,
    )

    class IncrementalTestSmsProvider : ContentProvider() {
        private val rows = mutableListOf<TestSmsRow>()

        fun clear() {
            rows.clear()
        }

        @Suppress("LongParameterList")
        fun addRow(
            id: Long,
            threadId: Long,
            address: String,
            body: String,
            date: Long,
            read: Int = 1,
            type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId: Int = -1,
        ) {
            rows += TestSmsRow(id, threadId, address, body, date, read, type, subId)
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
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.DATE_SENT,
                    Telephony.Sms.READ,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.SUBSCRIPTION_ID,
                )
            val cursor = MatrixCursor(cols)
            val afterId =
                if (selection?.contains("${Telephony.Sms._ID} > ?") == true) {
                    selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
                } else {
                    0L
                }
            val unreadOnly = selection?.contains("${Telephony.Sms.READ} = 0") == true
            val includeDrafts = selection?.contains("${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_DRAFT}") == true
            val filtered =
                rows
                    .filter { row ->
                        row.id > afterId &&
                            (
                                !unreadOnly ||
                                    (row.read == 0 && row.type != Telephony.Sms.MESSAGE_TYPE_DRAFT) ||
                                    (includeDrafts && row.type == Telephony.Sms.MESSAGE_TYPE_DRAFT)
                            )
                    }.sortedBy { it.id }
            for (row in filtered) {
                cursor.addRow(
                    arrayOf<Any>(row.id, row.threadId, row.address, row.body, row.date, row.date, row.read, row.type, row.subId),
                )
            }
            return cursor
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
}
