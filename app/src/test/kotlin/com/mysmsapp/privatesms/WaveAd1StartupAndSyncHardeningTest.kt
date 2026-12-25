package com.mysmsapp.privatesms

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.CursorWrapper
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedAddressIdProjection
import com.mysmsapp.privatesms.core.database.ProviderBackedThreadIdProjection
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAd1StartupAndSyncHardeningTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun observerUriBatcher_collectsBoundedSingleRowBurst_withoutNullEscalation() {
        val batcher = TelephonyObserverUriBatcher(maxBatchedUris = 32)
        val uris =
            listOf(
                "content://sms/101",
                "content://sms/inbox/102",
                "content://mms/201",
                "content://sms/101", // duplicate ignored
                "content://mms/sent/202",
            )
        uris.forEach(batcher::record)

        val drained = batcher.drain()
        assertEquals(
            ObserverReconcileBatch.TargetedUris(
                listOf(
                    "content://sms/101",
                    "content://sms/inbox/102",
                    "content://mms/201",
                    "content://mms/sent/202",
                ),
            ),
            drained,
        )
        assertEquals(ObserverReconcileBatch.Empty, batcher.drain())
    }

    @Test
    fun observerUriBatcher_escalatesToFullCollection_onNullCollectionOrOversizedBurst() {
        val nullBatcher = TelephonyObserverUriBatcher(maxBatchedUris = 4)
        nullBatcher.record("content://sms/1")
        nullBatcher.record(null)
        nullBatcher.record("content://sms/2")
        assertEquals(ObserverReconcileBatch.FullCollection, nullBatcher.drain())

        val collectionBatcher = TelephonyObserverUriBatcher(maxBatchedUris = 4)
        collectionBatcher.record("content://sms/1")
        collectionBatcher.record("content://sms")
        assertEquals(ObserverReconcileBatch.FullCollection, collectionBatcher.drain())

        val overflowBatcher = TelephonyObserverUriBatcher(maxBatchedUris = 3)
        overflowBatcher.record("content://sms/1")
        overflowBatcher.record("content://sms/2")
        overflowBatcher.record("content://sms/3")
        overflowBatcher.record("content://sms/4")
        assertEquals(ObserverReconcileBatch.FullCollection, overflowBatcher.drain())
    }

    @Test
    fun resolveConversationMetaIdsBounded_isolatesThreadIdFromSharedSender_andSkipsFullReconcileWhenPresent() =
        runBlocking {
            val vaultDao = database.vaultTrashDao()
            val thread10Id =
                vaultDao.insertMessageMeta(
                    sampleMeta(providerId = 1L, threadId = 10L, address = "+15550100"),
                )
            val thread20Id =
                vaultDao.insertMessageMeta(
                    sampleMeta(providerId = 2L, threadId = 20L, address = "+15550100"),
                )

            val fullReconcileCalls = AtomicInteger(0)
            val selectedForThread10 =
                resolveConversationMetaIdsBounded(
                    boundedMessageQueryDao = database.boundedMessageQueryDao(),
                    senderAddress = "+15550100",
                    threadId = 10L,
                    reconcileFull = { fullReconcileCalls.incrementAndGet() },
                )
            assertEquals(listOf(thread10Id), selectedForThread10)
            assertEquals(0, fullReconcileCalls.get())

            val selectedByAddressFallback =
                resolveConversationMetaIdsBounded(
                    boundedMessageQueryDao = database.boundedMessageQueryDao(),
                    senderAddress = "+15550100",
                    threadId = -1L,
                    reconcileFull = { fullReconcileCalls.incrementAndGet() },
                )
            assertEquals(setOf(thread10Id, thread20Id), selectedByAddressFallback.toSet())
            assertEquals(0, fullReconcileCalls.get())

            // Missing thread triggers fallback reconcile once
            val missingResult =
                resolveConversationMetaIdsBounded(
                    boundedMessageQueryDao = database.boundedMessageQueryDao(),
                    senderAddress = "+15559999",
                    threadId = 999L,
                    reconcileFull = { fullReconcileCalls.incrementAndGet() },
                )
            assertTrue(missingResult.isEmpty())
            assertEquals(1, fullReconcileCalls.get())
        }

    @Test
    fun resolveThreadsMetaIdsBounded_usesIndexedQueries_preservesThreadIsolation_andAvoidsFullScanWhenPresent() =
        runBlocking {
            val vaultDao = database.vaultTrashDao()
            val thread10Id =
                vaultDao.insertMessageMeta(
                    sampleMeta(providerId = 11L, threadId = 10L, address = "+15550100"),
                )
            vaultDao.insertMessageMeta(
                sampleMeta(providerId = 12L, threadId = 20L, address = "+15550100"),
            )

            val fullReconcileCalls = AtomicInteger(0)
            val selected =
                resolveThreadsMetaIdsBounded(
                    boundedMessageQueryDao = database.boundedMessageQueryDao(),
                    threads = listOf(sampleThreadSummary(threadId = 10L, address = "+15550100")),
                    reconcileFull = { fullReconcileCalls.incrementAndGet() },
                )
            assertEquals(listOf(thread10Id), selected)
            assertEquals(0, fullReconcileCalls.get())

            val missingThread =
                resolveThreadsMetaIdsBounded(
                    boundedMessageQueryDao = database.boundedMessageQueryDao(),
                    threads = listOf(sampleThreadSummary(threadId = 777L, address = "+15557777")),
                    reconcileFull = { fullReconcileCalls.incrementAndGet() },
                )
            assertTrue(missingThread.isEmpty())
            assertEquals(1, fullReconcileCalls.get())
        }

    @Test
    fun resolveThreadsMetaIdsBounded_batchesCaseInsensitiveFallbackAddresses_preservesThreadIsolation_andAvoidsFullRowQueries() =
        runBlocking {
            val vaultDao = database.vaultTrashDao()
            val thread10Id =
                vaultDao.insertMessageMeta(
                    sampleMeta(providerId = 101L, threadId = 10L, address = "+15550100"),
                )
            // Same sender on a different thread must remain isolated when threadId = 10L is requested.
            vaultDao.insertMessageMeta(
                sampleMeta(providerId = 102L, threadId = 20L, address = "+15550100"),
            )
            val hdfcUpperId =
                vaultDao.insertMessageMeta(
                    sampleMeta(providerId = 103L, threadId = 30L, address = "AD-HDFCBK-T"),
                )
            val hdfcLowerId =
                vaultDao.insertMessageMeta(
                    sampleMeta(providerId = 104L, threadId = 31L, address = "ad-hdfcbk-t"),
                )
            val iciciId =
                vaultDao.insertMessageMeta(
                    sampleMeta(providerId = 105L, threadId = 40L, address = "VM-ICICIB-S"),
                )
            // VAULT_OWNED and TRASH_OWNED rows must never be returned.
            vaultDao.insertMessageMeta(
                sampleMeta(
                    providerId = 106L,
                    threadId = 10L,
                    address = "+15550100",
                    storageState = MessageStorageState.VAULT_OWNED,
                ),
            )
            vaultDao.insertMessageMeta(
                sampleMeta(
                    providerId = 107L,
                    threadId = 40L,
                    address = "VM-ICICIB-S",
                    storageState = MessageStorageState.TRASH_OWNED,
                ),
            )

            val countingDao = CountingBoundedMessageQueryDao(database.boundedMessageQueryDao())
            val fullReconcileCalls = AtomicInteger(0)
            val resolved =
                resolveThreadsMetaIdsBounded(
                    boundedMessageQueryDao = countingDao,
                    threads =
                        listOf(
                            sampleThreadSummary(threadId = 10L, address = "+15550100"),
                            sampleThreadSummary(threadId = -1L, address = " aD-hDfCbK-t "),
                            sampleThreadSummary(threadId = -1L, address = "vm-icicib-s"),
                            sampleThreadSummary(threadId = -1L, address = "AD-HDFCBK-T"),
                        ),
                    reconcileFull = { fullReconcileCalls.incrementAndGet() },
                )

            assertEquals(setOf(thread10Id, hdfcUpperId, hdfcLowerId, iciciId), resolved.toSet())
            assertEquals(0, fullReconcileCalls.get())
            assertEquals(listOf(listOf(10L)), countingDao.threadIdQueryBatches)
            assertEquals(1, countingDao.addressQueryBatches.size)
            assertEquals(2, countingDao.addressQueryBatches.single().size)
            assertEquals(0, countingDao.legacyFullRowQueries)
        }

    @Test
    fun resolveThreadsMetaIdsBounded_chunksThreadIdsAndFallbackAddressesAt500() =
        runBlocking {
            val vaultDao = database.vaultTrashDao()
            val expectedIds = HashSet<Long>(1010)
            val threads = ArrayList<InboxThreadSummary>(1010)

            for (i in 1..505) {
                val threadId = i.toLong()
                val address = "+1555${i.toString().padStart(6, '0')}"
                expectedIds +=
                    vaultDao.insertMessageMeta(
                        sampleMeta(providerId = i.toLong(), threadId = threadId, address = address),
                    )
                threads += sampleThreadSummary(threadId = threadId, address = address)
            }
            for (i in 1..505) {
                val address = "VM-BATCH-${i.toString().padStart(4, '0')}"
                expectedIds +=
                    vaultDao.insertMessageMeta(
                        sampleMeta(
                            providerId = 10_000L + i,
                            threadId = 10_000L + i,
                            address = address,
                        ),
                    )
                threads += sampleThreadSummary(threadId = -1L, address = address.lowercase())
            }

            val countingDao = CountingBoundedMessageQueryDao(database.boundedMessageQueryDao())
            val fullReconcileCalls = AtomicInteger(0)
            val resolved =
                resolveThreadsMetaIdsBounded(
                    boundedMessageQueryDao = countingDao,
                    threads = threads,
                    reconcileFull = { fullReconcileCalls.incrementAndGet() },
                )

            assertEquals(expectedIds, resolved.toSet())
            assertEquals(0, fullReconcileCalls.get())
            assertEquals(listOf(500, 5), countingDao.threadIdQueryBatches.map { it.size })
            assertEquals(listOf(500, 5), countingDao.addressQueryBatches.map { it.size })
            assertEquals(0, countingDao.legacyFullRowQueries)
        }

    @Test
    fun resolveThreadsMetaIdsBounded_reQueriesOnlyMissingTargetsAfterSingleReconcile() =
        runBlocking {
            val vaultDao = database.vaultTrashDao()
            val presentThreadId =
                vaultDao.insertMessageMeta(
                    sampleMeta(providerId = 201L, threadId = 10L, address = "+15550100"),
                )
            val presentAddressId =
                vaultDao.insertMessageMeta(
                    sampleMeta(providerId = 202L, threadId = 30L, address = "VM-PRESENT-1"),
                )

            var syncedThreadId = -1L
            var syncedAddressId = -1L
            val fullReconcileCalls = AtomicInteger(0)
            val countingDao = CountingBoundedMessageQueryDao(database.boundedMessageQueryDao())

            val resolved =
                resolveThreadsMetaIdsBounded(
                    boundedMessageQueryDao = countingDao,
                    threads =
                        listOf(
                            sampleThreadSummary(threadId = 10L, address = "+15550100"),
                            sampleThreadSummary(threadId = 99L, address = "+15550099"),
                            sampleThreadSummary(threadId = -1L, address = "vm-present-1"),
                            sampleThreadSummary(threadId = -1L, address = "vm-missing-2"),
                        ),
                    reconcileFull = {
                        fullReconcileCalls.incrementAndGet()
                        syncedThreadId =
                            vaultDao.insertMessageMeta(
                                sampleMeta(providerId = 203L, threadId = 99L, address = "+15550099"),
                            )
                        syncedAddressId =
                            vaultDao.insertMessageMeta(
                                sampleMeta(providerId = 204L, threadId = 40L, address = "VM-MISSING-2"),
                            )
                    },
                )

            assertEquals(1, fullReconcileCalls.get())
            assertEquals(
                setOf(presentThreadId, presentAddressId, syncedThreadId, syncedAddressId),
                resolved.toSet(),
            )
            assertEquals(listOf(listOf(10L, 99L), listOf(99L)), countingDao.threadIdQueryBatches)
            assertEquals(
                listOf(listOf("vm-present-1", "vm-missing-2"), listOf("vm-missing-2")),
                countingDao.addressQueryBatches,
            )
            assertEquals(0, countingDao.legacyFullRowQueries)
        }

    @Test
    fun resumeSyncCoordinator_skipsUnchangedFingerprint_andTriggersOnChangeOrError() =
        runBlocking {
            val coordinator = ResumeSyncCoordinator(minIntervalMs = 60_000L)
            val initialFp =
                TelephonyProviderFingerprint(
                    sms = TelephonyTableFingerprint(latestId = 100L, latestDate = 1_000L),
                    mms = TelephonyTableFingerprint(latestId = 20L, latestDate = 2_000L),
                )
            val changedFp =
                initialFp.copy(
                    sms = TelephonyTableFingerprint(latestId = 101L, latestDate = 3_000L),
                )
            val fullSyncCount = AtomicInteger(0)

            // First resume runs full reconcile and records initial fingerprint
            assertTrue(coordinator.tryClaimResumeSyncWindow(nowMs = 1_000L, roleRestored = false))
            assertTrue(
                coordinator.reconcileOnResumeIfNeeded(
                    roleRestored = false,
                    readFingerprint = { initialFp },
                    reconcileFull = { fullSyncCount.incrementAndGet() },
                    nowMs = 1_000L,
                ),
            )
            assertEquals(1, fullSyncCount.get())

            // Within cooldown window -> rejected before IO
            assertFalse(coordinator.tryClaimResumeSyncWindow(nowMs = 30_000L, roleRestored = false))

            // After cooldown elapsed with unchanged fingerprint -> skips full reconcile
            assertTrue(coordinator.tryClaimResumeSyncWindow(nowMs = 70_000L, roleRestored = false))
            assertFalse(
                coordinator.reconcileOnResumeIfNeeded(
                    roleRestored = false,
                    readFingerprint = { initialFp },
                    reconcileFull = { fullSyncCount.incrementAndGet() },
                    nowMs = 70_000L,
                ),
            )
            assertEquals(1, fullSyncCount.get())

            // After cooldown elapsed with changed fingerprint -> runs full reconcile
            assertTrue(coordinator.tryClaimResumeSyncWindow(nowMs = 140_000L, roleRestored = false))
            assertTrue(
                coordinator.reconcileOnResumeIfNeeded(
                    roleRestored = false,
                    readFingerprint = { changedFp },
                    reconcileFull = { fullSyncCount.incrementAndGet() },
                    nowMs = 140_000L,
                ),
            )
            assertEquals(2, fullSyncCount.get())

            // Null fingerprint (query error) safely falls back to full reconcile
            assertTrue(coordinator.tryClaimResumeSyncWindow(nowMs = 210_000L, roleRestored = false))
            assertTrue(
                coordinator.reconcileOnResumeIfNeeded(
                    roleRestored = false,
                    readFingerprint = { null },
                    reconcileFull = { fullSyncCount.incrementAndGet() },
                    nowMs = 210_000L,
                ),
            )
            assertEquals(3, fullSyncCount.get())
        }

    @Test
    fun resumeSyncCoordinator_roleRestoreReadsOnce_andStaleWindowForcesReconcile() =
        runBlocking {
            val coordinator = ResumeSyncCoordinator(minIntervalMs = 60_000L, forceReconcileIntervalMs = 300_000L)
            val fp =
                TelephonyProviderFingerprint(
                    sms = TelephonyTableFingerprint(latestId = 50L, latestDate = 5_000L),
                    mms = TelephonyTableFingerprint(latestId = 10L, latestDate = 6_000L),
                )
            val readCount = AtomicInteger(0)
            val syncCount = AtomicInteger(0)
            val reader: () -> TelephonyProviderFingerprint = {
                readCount.incrementAndGet()
                fp
            }

            assertTrue(coordinator.tryClaimResumeSyncWindow(nowMs = 1_000L, roleRestored = true))
            assertTrue(
                coordinator.reconcileOnResumeIfNeeded(
                    roleRestored = true,
                    readFingerprint = reader,
                    reconcileFull = { syncCount.incrementAndGet() },
                    nowMs = 1_000L,
                ),
            )
            assertEquals(1, syncCount.get())
            assertEquals("Role restoration must invoke readFingerprint once post-sync", 1, readCount.get())

            assertTrue(coordinator.tryClaimResumeSyncWindow(nowMs = 100_000L, roleRestored = false))
            assertFalse(
                coordinator.reconcileOnResumeIfNeeded(
                    roleRestored = false,
                    readFingerprint = reader,
                    reconcileFull = { syncCount.incrementAndGet() },
                    nowMs = 100_000L,
                ),
            )
            assertEquals(1, syncCount.get())

            assertTrue(coordinator.tryClaimResumeSyncWindow(nowMs = 350_000L, roleRestored = false))
            assertTrue(
                coordinator.reconcileOnResumeIfNeeded(
                    roleRestored = false,
                    readFingerprint = reader,
                    reconcileFull = { syncCount.incrementAndGet() },
                    nowMs = 350_000L,
                ),
            )
            assertEquals(2, syncCount.get())
        }

    @Test
    fun resumeSyncCoordinator_observerInvalidationAdvancesCooldownAndTriggersNextResumeReconcile() =
        runBlocking {
            val coordinator = ResumeSyncCoordinator(minIntervalMs = 60_000L, forceReconcileIntervalMs = 300_000L)
            val fp =
                TelephonyProviderFingerprint(
                    sms = TelephonyTableFingerprint(latestId = 50L, latestDate = 5_000L),
                    mms = TelephonyTableFingerprint(latestId = 10L, latestDate = 6_000L),
                )
            val readCount = AtomicInteger(0)
            val syncCount = AtomicInteger(0)

            coordinator.recordExternalSync(nowMs = 1_000L, fingerprint = fp)
            coordinator.recordExternalSyncWithoutFingerprint(nowMs = 400_000L)
            assertEquals(0, readCount.get())
            assertFalse(coordinator.tryClaimResumeSyncWindow(nowMs = 430_000L, roleRestored = false))
            assertTrue(coordinator.tryClaimResumeSyncWindow(nowMs = 470_000L, roleRestored = false))
            assertTrue(
                coordinator.reconcileOnResumeIfNeeded(
                    roleRestored = false,
                    readFingerprint = {
                        readCount.incrementAndGet()
                        fp
                    },
                    reconcileFull = { syncCount.incrementAndGet() },
                    nowMs = 470_000L,
                ),
            )
            assertEquals(1, syncCount.get())
            assertEquals(1, readCount.get())
        }

    @Test
    fun readTelephonyProviderFingerprint_usesBoundedLimit1Query_andNeverCallsCursorCount() {
        val observedBundleLimits = mutableListOf<Int>()
        val observedSortDirs = mutableListOf<Int>()
        val observedUris = mutableListOf<Uri>()
        val spyProvider =
            object : ContentProvider() {
                override fun onCreate(): Boolean = true

                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor = throw AssertionError("Expected API 26+ Bundle query to be used first")

                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    queryArgs: Bundle?,
                    cancellationSignal: CancellationSignal?,
                ): Cursor {
                    observedUris += uri
                    observedBundleLimits += (queryArgs?.getInt(ContentResolver.QUERY_ARG_LIMIT, -1) ?: -1)
                    observedSortDirs += (queryArgs?.getInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, -1) ?: -1)
                    val cursor = MatrixCursor(arrayOf(projection!![0], projection[1]))
                    if (uri == Telephony.Sms.CONTENT_URI) {
                        cursor.addRow(arrayOf(999L, 1_750_000_000_000L))
                    } else {
                        cursor.addRow(arrayOf(88L, 1_750_000_001_000L))
                    }
                    return object : CursorWrapper(cursor) {
                        override fun getCount(): Int = throw AssertionError("cursor.count must not be called")
                    }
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
        ShadowContentResolver.registerProviderInternal("sms", spyProvider)
        ShadowContentResolver.registerProviderInternal("mms", spyProvider)

        val fingerprint = readTelephonyProviderFingerprint(context.contentResolver)
        assertEquals(
            TelephonyProviderFingerprint(
                sms = TelephonyTableFingerprint(latestId = 999L, latestDate = 1_750_000_000_000L),
                mms = TelephonyTableFingerprint(latestId = 88L, latestDate = 1_750_000_001_000L),
            ),
            fingerprint,
        )
        assertEquals(listOf(Telephony.Sms.CONTENT_URI, Telephony.Mms.CONTENT_URI), observedUris)
        assertEquals(listOf(1, 1), observedBundleLimits)
        assertEquals(
            listOf(
                ContentResolver.QUERY_SORT_DIRECTION_DESCENDING,
                ContentResolver.QUERY_SORT_DIRECTION_DESCENDING,
            ),
            observedSortDirs,
        )
    }

    @Test
    fun mainActivity_usesLazySecurityInjection_andAsyncIntegrityEvaluation() {
        val repoRoot =
            generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
                .firstOrNull { File(it, "settings.gradle.kts").exists() }
                ?: error("Could not locate repository root")
        val mainActivitySource =
            File(
                repoRoot,
                "app/src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt",
            ).readText()

        assertTrue(
            "MainActivity must inject Lazy<AppSecurityPreferencesStore>",
            mainActivitySource.contains("lateinit var appSecurityPreferencesStore: Lazy<AppSecurityPreferencesStore>"),
        )
        assertTrue(
            "MainActivity must inject Lazy<LocalDeviceIntegrityDetector>",
            mainActivitySource.contains("lateinit var localDeviceIntegrityDetector: Lazy<LocalDeviceIntegrityDetector>"),
        )
        assertTrue(
            "MainActivity must evaluate localDeviceIntegrityDetector asynchronously inside produceState",
            mainActivitySource.contains("produceState(initialValue = DeviceIntegrityAssessment())") &&
                mainActivitySource.contains("localDeviceIntegrityDetector.get().assess()"),
        )
    }

    private class CountingBoundedMessageQueryDao(
        private val delegate: BoundedMessageQueryDao,
    ) : BoundedMessageQueryDao by delegate {
        val threadIdQueryBatches = mutableListOf<List<Long>>()
        val addressQueryBatches = mutableListOf<List<String>>()
        var legacyFullRowQueries: Int = 0
            private set

        override suspend fun getProviderBackedIdsByThreadIds(threadIds: List<Long>): List<ProviderBackedThreadIdProjection> {
            threadIdQueryBatches += threadIds.toList()
            return delegate.getProviderBackedIdsByThreadIds(threadIds)
        }

        override suspend fun getProviderBackedIdsByAddresses(addresses: List<String>): List<ProviderBackedAddressIdProjection> {
            addressQueryBatches += addresses.toList()
            return delegate.getProviderBackedIdsByAddresses(addresses)
        }

        override suspend fun getProviderBackedByThreadIds(threadIds: List<Long>): List<MessageMetaEntity> {
            legacyFullRowQueries++
            return delegate.getProviderBackedByThreadIds(threadIds)
        }

        override suspend fun getProviderBackedByAddress(address: String): List<MessageMetaEntity> {
            legacyFullRowQueries++
            return delegate.getProviderBackedByAddress(address)
        }
    }

    private fun sampleMeta(
        providerId: Long,
        protocol: MessageProtocol = MessageProtocol.SMS,
        threadId: Long,
        address: String,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
    ): MessageMetaEntity =
        MessageMetaEntity(
            storageState = storageState,
            protocol = protocol,
            providerMessageId = providerId,
            threadId = threadId,
            address = address,
            timestampMillis = 1_700_000_000_000L + providerId,
            isRead = true,
            displayTitle = address,
            previewSummary = "Test message $providerId",
            createdAtMillis = 1_700_000_000_000L + providerId,
            updatedAtMillis = 1_700_000_000_000L + providerId,
        )

    private fun sampleThreadSummary(
        threadId: Long,
        address: String,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$threadId",
            threadId = threadId,
            senderAddress = address,
            displayTitle = address,
            avatarInitials = "TS",
            snippet = "Hello",
            isMms = false,
            timestampEpochMs = 1_700_000_000_000L,
            formattedTimestamp = "Now",
            unreadCount = 0,
            simBadgeLabel = null,
            isOtp = false,
            category = SmsCategory.PERSONAL,
        )
}
