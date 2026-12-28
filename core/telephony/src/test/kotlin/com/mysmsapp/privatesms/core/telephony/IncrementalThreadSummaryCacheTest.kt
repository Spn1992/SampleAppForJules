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
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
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

    @Test
    fun `single thread vault evicts incrementally without full provider scan or replaceAll`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            seedVaultScenarioThreads(baseNow = baseNow, includeActiveDraft = true)
            val clock = AtomicLong(baseNow)
            val summaryDao = CountingInboxThreadSummaryDao(database.inboxThreadSummaryDao())
            val loader = createLoader(clock = clock, inboxThreadSummaryDao = summaryDao, vaultTrashDao = database.vaultTrashDao())

            assertEquals(30, loader.loadThreadsReadOnly().size)
            assertEquals(30, database.inboxThreadSummaryDao().getAll().size)
            val initialCacheSize = loader.classificationCacheSizeForTesting()
            assertTrue(initialCacheSize >= 30)

            smsProvider.resetQueryCounters()
            summaryDao.resetCounters()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 5L, normalizedAddressKey = "+919800000005", lockedAtMillis = baseNow),
            )

            val afterVault = loader.loadThreadsReadOnly()
            assertEquals("Vaulting 1 thread must issue 0 full-table scans", 0, smsProvider.fullTableScanCount)
            assertTrue("Vaulting 1 thread must issue 0 targeted thread queries", smsProvider.targetedThreadQueries.isEmpty())
            assertEquals("Vaulting 1 thread must not call replaceAll", 0, summaryDao.replaceAllCalls)
            assertEquals(1, summaryDao.deleteByThreadKeysInChunksCalls)
            assertEquals(listOf("thread:5"), summaryDao.deletedThreadKeys)
            assertEquals("Classification cache should remain intact", initialCacheSize, loader.classificationCacheSizeForTesting())
            assertEquals(29, afterVault.size)
            assertFalse(afterVault.any { it.threadId == 5L })
            assertFalse(loader.draftsByThreadKey.value.containsKey("thread:5"))
            assertEquals("Draft on active thread 6", loader.draftsByThreadKey.value["thread:6"]?.draftBody)

            val persistedAfterVault = database.inboxThreadSummaryDao().getAll()
            assertEquals(29, persistedAfterVault.size)
            assertFalse(persistedAfterVault.any { it.threadKey == "thread:5" })

            val freshLoader = createLoader(clock = clock, vaultTrashDao = database.vaultTrashDao())
            assertEquals(freshLoader.loadThreadsReadOnly(), afterVault)
            assertEquals(freshLoader.draftsByThreadKey.value, loader.draftsByThreadKey.value)
        }

    @Test
    fun `single thread unvault queries only affected thread_id without full scan or replaceAll`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            seedVaultScenarioThreads(baseNow = baseNow, includeActiveDraft = false)
            val clock = AtomicLong(baseNow)
            val summaryDao = CountingInboxThreadSummaryDao(database.inboxThreadSummaryDao())
            val loader = createLoader(clock = clock, inboxThreadSummaryDao = summaryDao, vaultTrashDao = database.vaultTrashDao())

            loader.loadThreadsReadOnly()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 5L, normalizedAddressKey = "+919800000005", lockedAtMillis = baseNow),
            )
            val whileVaulted = loader.loadThreadsReadOnly()
            assertEquals(29, whileVaulted.size)
            assertFalse(whileVaulted.any { it.threadId == 5L })

            smsProvider.resetQueryCounters()
            summaryDao.resetCounters()
            database.vaultTrashDao().deleteVaultedThreadsByIds(listOf(5L))

            val afterUnvault = loader.loadThreadsReadOnly()
            assertEquals("Unvaulting 1 thread must issue 0 full-table scans", 0, smsProvider.fullTableScanCount)
            assertEquals(listOf(setOf(5L)), smsProvider.targetedThreadQueries)
            assertEquals("Unvaulting 1 thread must not call replaceAll", 0, summaryDao.replaceAllCalls)
            assertEquals(1, summaryDao.upsertInChunksCalls)
            assertEquals(listOf("thread:5"), summaryDao.upsertedThreadKeys)
            assertEquals(30, afterUnvault.size)
            val restoredThread5 = afterUnvault.first { it.threadId == 5L }
            assertEquals("Unread message on thread 5", restoredThread5.snippet)
            assertEquals(1, restoredThread5.unreadCount)
            assertEquals("Draft on thread 5", loader.draftsByThreadKey.value["thread:5"]?.draftBody)

            val persistedAfterUnvault = database.inboxThreadSummaryDao().getAll()
            assertEquals(30, persistedAfterUnvault.size)
            assertEquals(1, persistedAfterUnvault.first { it.threadKey == "thread:5" }.unreadCount)

            val freshLoader = createLoader(clock = clock, vaultTrashDao = database.vaultTrashDao())
            assertEquals(freshLoader.loadThreadsReadOnly(), afterUnvault)
            assertEquals(freshLoader.draftsByThreadKey.value, loader.draftsByThreadKey.value)
        }

    private fun seedVaultScenarioThreads(
        baseNow: Long,
        includeActiveDraft: Boolean,
    ) {
        seedThreads(count = 30, baseNow = baseNow, ageOffsetMs = 3L * 60L * 60_000L)
        smsProvider.addRow(
            id = 31L,
            threadId = 5L,
            address = "+919800000005",
            body = "Unread message on thread 5",
            date = baseNow - 60_000L,
            read = 0,
        )
        smsProvider.addRow(
            id = 32L,
            threadId = 5L,
            address = "+919800000005",
            body = "Draft on thread 5",
            date = baseNow - 90_000L,
            read = 1,
            type = Telephony.Sms.MESSAGE_TYPE_DRAFT,
        )
        if (includeActiveDraft) {
            smsProvider.addRow(
                id = 33L,
                threadId = 6L,
                address = "+919800000006",
                body = "Draft on active thread 6",
                date = baseNow - 20_000L,
                read = 1,
                type = Telephony.Sms.MESSAGE_TYPE_DRAFT,
            )
        }
    }

    @Test
    fun `address-only unvault falls back to full rebuild and restores thread`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            seedThreads(count = 15, baseNow = baseNow, ageOffsetMs = 3L * 60L * 60_000L)
            val clock = AtomicLong(baseNow)
            val summaryDao = CountingInboxThreadSummaryDao(database.inboxThreadSummaryDao())
            val loader =
                createLoader(
                    clock = clock,
                    inboxThreadSummaryDao = summaryDao,
                    vaultTrashDao = database.vaultTrashDao(),
                )

            assertEquals(15, loader.loadThreadsReadOnly().size)

            // Vault thread 4 by address only (threadId = 0L).
            smsProvider.resetQueryCounters()
            summaryDao.resetCounters()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 0L,
                    normalizedAddressKey = "+919800000004",
                    lockedAtMillis = baseNow,
                ),
            )
            val afterVault = loader.loadThreadsReadOnly()
            assertEquals(14, afterVault.size)
            assertFalse(afterVault.any { it.threadId == 4L })
            assertEquals(0, smsProvider.fullTableScanCount)
            assertEquals(0, summaryDao.replaceAllCalls)

            // Unvault address-only entry -> must fall back to full rebuild.
            smsProvider.resetQueryCounters()
            summaryDao.resetCounters()
            database.vaultTrashDao().deleteVaultedThreadsByIds(listOf(0L))

            val afterUnvault = loader.loadThreadsReadOnly()
            assertEquals("Address-only unvault must fall back to full scan", 1, smsProvider.fullTableScanCount)
            assertEquals("Address-only unvault must call replaceAll", 1, summaryDao.replaceAllCalls)
            assertEquals(15, afterUnvault.size)
            assertTrue(afterUnvault.any { it.threadId == 4L })
            assertEquals(15, database.inboxThreadSummaryDao().getAll().size)
        }

    @Test
    fun `bulk unvault exceeding threshold falls back to full rebuild and restores all threads`() =
        runTest {
            val baseNow = 1_765_000_000_000L
            seedThreads(count = 30, baseNow = baseNow, ageOffsetMs = 3L * 60L * 60_000L)
            val clock = AtomicLong(baseNow)
            val summaryDao = CountingInboxThreadSummaryDao(database.inboxThreadSummaryDao())
            val loader =
                createLoader(
                    clock = clock,
                    inboxThreadSummaryDao = summaryDao,
                    vaultTrashDao = database.vaultTrashDao(),
                )

            assertEquals(30, loader.loadThreadsReadOnly().size)

            val bulkThreadIds = (1L..26L).toList()
            database.vaultTrashDao().upsertVaultedThreads(
                bulkThreadIds.map { tid ->
                    VaultedThreadEntity(
                        threadId = tid,
                        normalizedAddressKey = "+91980000%04d".format(tid),
                        lockedAtMillis = baseNow,
                    )
                },
            )
            val afterBulkVault = loader.loadThreadsReadOnly()
            assertEquals(4, afterBulkVault.size)

            // Unvault 26 threads (> BULK_DELETION_REBUILD_THRESHOLD = 25) -> must fall back to full rebuild.
            smsProvider.resetQueryCounters()
            summaryDao.resetCounters()
            database.vaultTrashDao().deleteVaultedThreadsByIds(bulkThreadIds)

            val afterBulkUnvault = loader.loadThreadsReadOnly()
            assertEquals("Bulk unvault > 25 must fall back to full scan", 1, smsProvider.fullTableScanCount)
            assertEquals("Bulk unvault > 25 must call replaceAll", 1, summaryDao.replaceAllCalls)
            assertEquals(30, afterBulkUnvault.size)
            assertEquals(30, database.inboxThreadSummaryDao().getAll().size)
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
        inboxThreadSummaryDao: InboxThreadSummaryDao? = null,
        vaultTrashDao: VaultTrashDao? = null,
    ): ContentResolverTelephonyInboxThreadLoader =
        ContentResolverTelephonyInboxThreadLoader(
            context = app,
            accessGuard = authorizedGuard(),
            ioDispatcher = Dispatchers.Unconfined,
            threadTriageStateDao = database.threadTriageStateDao(),
            contactsResolver = contactsResolver,
            inboxThreadSummaryDao = inboxThreadSummaryDao,
            activeSimProvider = activeSimProvider,
            vaultTrashDao = vaultTrashDao,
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

    private class CountingInboxThreadSummaryDao(
        private val delegate: InboxThreadSummaryDao,
    ) : InboxThreadSummaryDao by delegate {
        var replaceAllCalls: Int = 0
            private set
        var deleteByThreadKeysInChunksCalls: Int = 0
            private set
        val deletedThreadKeys = mutableListOf<String>()
        var upsertInChunksCalls: Int = 0
            private set
        val upsertedThreadKeys = mutableListOf<String>()

        fun resetCounters() {
            replaceAllCalls = 0
            deleteByThreadKeysInChunksCalls = 0
            deletedThreadKeys.clear()
            upsertInChunksCalls = 0
            upsertedThreadKeys.clear()
        }

        override suspend fun replaceAll(summaries: List<InboxThreadSummaryEntity>) {
            replaceAllCalls += 1
            delegate.replaceAll(summaries)
        }

        override suspend fun deleteByThreadKeysInChunks(threadKeys: List<String>) {
            deleteByThreadKeysInChunksCalls += 1
            deletedThreadKeys.addAll(threadKeys)
            delegate.deleteByThreadKeysInChunks(threadKeys)
        }

        override suspend fun upsertInChunks(summaries: List<InboxThreadSummaryEntity>) {
            upsertInChunksCalls += 1
            upsertedThreadKeys.addAll(summaries.map { it.threadKey })
            delegate.upsertInChunks(summaries)
        }
    }

    class IncrementalTestSmsProvider : ContentProvider() {
        private val rows = mutableListOf<TestSmsRow>()
        var fullTableScanCount: Int = 0
            private set
        val targetedThreadQueries = mutableListOf<Set<Long>>()

        fun clear() {
            rows.clear()
            resetQueryCounters()
        }

        fun resetQueryCounters() {
            fullTableScanCount = 0
            targetedThreadQueries.clear()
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
            val threadInQuery = selection?.contains("${Telephony.Sms.THREAD_ID} IN") == true
            val allowedThreadIds =
                if (threadInQuery) {
                    selectionArgs
                        ?.mapNotNull { it.toLongOrNull() }
                        ?.toSet()
                        .orEmpty()
                        .also { targetedThreadQueries += it }
                } else {
                    null
                }
            val afterId =
                if (selection?.contains("${Telephony.Sms._ID} > ?") == true) {
                    val parsed = selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
                    if (parsed == 0L) {
                        fullTableScanCount += 1
                    }
                    parsed
                } else {
                    0L
                }
            val unreadOnly = selection?.contains("${Telephony.Sms.READ} = 0") == true
            val includeDrafts = selection?.contains("${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_DRAFT}") == true
            val filtered =
                rows
                    .filter { row ->
                        (allowedThreadIds == null || row.threadId in allowedThreadIds) &&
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
