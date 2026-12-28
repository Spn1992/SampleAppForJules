package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PromoOptOutStoreTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var store: PromoOptOutStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        store = PromoOptOutStore(db.appMetadataDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `recordOptOut persists STOP_SMS_SENT and LOCAL_PROMO_MUTE with timestamps and supports undo`() =
        runTest {
            val stopTimestamp = 1_766_000_000_000L
            val muteTimestamp = 1_766_000_060_000L

            val stopRecord =
                store.recordOptOut(
                    senderAddress = " 56161 ",
                    mode = PromoOptOutMode.STOP_SMS_SENT,
                    nowMillis = stopTimestamp,
                )
            assertNotNull(stopRecord)
            assertEquals("56161", stopRecord!!.normalizedSenderKey)
            assertEquals(PromoOptOutMode.STOP_SMS_SENT, stopRecord.mode)
            assertEquals(stopTimestamp, stopRecord.optedOutAtEpochMillis)

            val muteRecord =
                store.recordOptOut(
                    senderAddress = "vm-swiggy-p",
                    mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                    nowMillis = muteTimestamp,
                )
            assertNotNull(muteRecord)
            assertEquals("SWIGGY", muteRecord!!.normalizedSenderKey)
            assertEquals("vm-swiggy-p", muteRecord.rawSender)
            assertEquals(PromoOptOutMode.LOCAL_PROMO_MUTE, muteRecord.mode)
            assertEquals(muteTimestamp, muteRecord.optedOutAtEpochMillis)
            assertNotNull(db.appMetadataDao().getByKey("promo_opt_out:SWIGGY"))
            assertNull(db.appMetadataDao().getByKey("promo_opt_out:VM-SWIGGY-P"))

            // Normalized lookup works regardless of casing/whitespace and across rotated TRAI prefixes
            assertTrue(store.isOptedOut("56161"))
            assertTrue(store.isOptedOut("VM-SWIGGY-P"))
            assertTrue(store.isOptedOut("AD-SWIGGY-P"))
            assertTrue(store.isOptedOut("VM-SWIGGY"))
            assertTrue(store.isOptedOut("SWIGGY"))
            assertTrue(store.isOptedOut("  vm-swiggy-p "))
            assertEquals(muteRecord, store.getOptOut("AD-SWIGGY-P"))
            assertEquals(muteRecord, store.observeOptOut("AD-SWIGGY-P").first())
            assertTrue(PromoOptOutStore.isSenderOptedOut(db.appMetadataDao(), "VM-SWIGGY-P"))
            assertTrue(PromoOptOutStore.isSenderOptedOut(db.appMetadataDao(), "AD-SWIGGY-P"))
            assertFalse(PromoOptOutStore.isSenderOptedOut(db.appMetadataDao(), "AX-HDFCBK-S"))
            assertFalse(PromoOptOutStore.isSenderOptedOut(null, "VM-SWIGGY-P"))

            // Reactive flows reflect persisted records under canonical keys
            assertEquals(stopRecord, store.observeOptOut("56161").first())
            val allOptOuts = store.observeAllOptOuts().first()
            assertEquals(2, allOptOuts.size)
            assertEquals(stopRecord, allOptOuts["56161"])
            assertEquals(muteRecord, allOptOuts["SWIGGY"])

            // Undo clears opt-out cleanly across rotated prefix without affecting other opted-out senders
            store.clearOptOut("AD-SWIGGY-P")
            assertNull(store.getOptOut("VM-SWIGGY-P"))
            assertNull(store.getOptOut("AD-SWIGGY-P"))
            assertFalse(store.isOptedOut("VM-SWIGGY-P"))
            assertNull(store.observeOptOut("AD-SWIGGY-P").first())
            assertTrue(store.isOptedOut("56161"))
        }

    @Test
    fun `legacy prefixed promo_opt_out rows match rotated TRAI prefixes and are cleaned up on clearOptOut`() =
        runTest {
            val legacyTimestamp = 1_766_000_120_000L
            db.appMetadataDao().upsertValue(
                key = "promo_opt_out:VM-SWIGGY-P",
                value = """{"rawSender":"VM-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":$legacyTimestamp}""",
                nowMillis = legacyTimestamp,
            )
            db.appMetadataDao().upsertValue(
                key = "promo_opt_out:56161",
                value = """{"rawSender":"56161","mode":"STOP_SMS_SENT","optedOutAtEpochMillis":$legacyTimestamp}""",
                nowMillis = legacyTimestamp,
            )

            // Fallback reads match rotated prefix AD-SWIGGY-P and expose canonical key SWIGGY
            assertTrue(PromoOptOutStore.isSenderOptedOut(db.appMetadataDao(), "AD-SWIGGY-P"))
            val fetched = store.getOptOut("AD-SWIGGY-P")
            assertNotNull(fetched)
            assertEquals("SWIGGY", fetched!!.normalizedSenderKey)
            assertEquals("VM-SWIGGY-P", fetched.rawSender)
            assertEquals(PromoOptOutMode.LOCAL_PROMO_MUTE, fetched.mode)
            assertEquals(legacyTimestamp, fetched.optedOutAtEpochMillis)

            assertEquals(fetched, store.observeOptOut("AD-SWIGGY-P").first())

            val allOptOuts = store.observeAllOptOuts().first()
            assertEquals(2, allOptOuts.size)
            assertEquals(fetched, allOptOuts["SWIGGY"])
            assertNotNull(allOptOuts["56161"])

            // clearOptOut removes legacy row as well as canonical key
            store.clearOptOut("AD-SWIGGY-P")
            assertNull(db.appMetadataDao().getByKey("promo_opt_out:VM-SWIGGY-P"))
            assertNull(db.appMetadataDao().getByKey("promo_opt_out:SWIGGY"))
            assertFalse(PromoOptOutStore.isSenderOptedOut(db.appMetadataDao(), "AD-SWIGGY-P"))
            assertNull(store.getOptOut("AD-SWIGGY-P"))
            assertNull(store.observeOptOut("AD-SWIGGY-P").first())
            assertTrue(store.isOptedOut("56161"))
        }

    @Test
    fun `recordOptOut removes stale legacy prefixed rows for the same TRAI entity`() =
        runTest {
            val oldTimestamp = 1_766_000_100_000L
            val newTimestamp = 1_766_000_200_000L
            db.appMetadataDao().upsertValue(
                key = "promo_opt_out:VM-SWIGGY-P",
                value = """{"rawSender":"VM-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":$oldTimestamp}""",
                nowMillis = oldTimestamp,
            )

            store.recordOptOut(
                senderAddress = "AD-SWIGGY-P",
                mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                nowMillis = newTimestamp,
            )

            assertNull(db.appMetadataDao().getByKey("promo_opt_out:VM-SWIGGY-P"))
            assertNotNull(db.appMetadataDao().getByKey("promo_opt_out:SWIGGY"))
            assertEquals(newTimestamp, store.getOptOut("VM-SWIGGY-P")?.optedOutAtEpochMillis)
        }

    @Test
    fun `blank sender addresses are safely ignored`() =
        runTest {
            assertNull(store.recordOptOut("   ", PromoOptOutMode.LOCAL_PROMO_MUTE))
            assertNull(store.getOptOut("   "))
            assertFalse(store.isOptedOut(""))
            assertNull(store.observeOptOut("").first())
        }

    @Test
    fun `steady-state misses execute zero getByKeyPrefix calls across 200 opted-out senders`() =
        runTest {
            seedCanonicalOptOuts(db.appMetadataDao(), count = 200)
            val countingDao = CountingAppMetadataDao(db.appMetadataDao())
            val cachedStore = PromoOptOutStore(countingDao)

            // Initial hydration executes a single prefix scan
            assertTrue(cachedStore.isOptedOut("VM-SHOP000-P"))
            assertEquals(1, countingDao.getByKeyPrefixCalls.get())
            countingDao.resetCounts()

            // Steady-state misses via both isSenderOptedOut and getOptOut execute zero prefix scans
            for (index in 0 until 25) {
                val missSender = "AX-OTHER$index-P"
                assertFalse(PromoOptOutStore.isSenderOptedOut(countingDao, missSender))
                assertNull(cachedStore.getOptOut(missSender))
            }
            assertEquals(0, countingDao.getByKeyPrefixCalls.get())
            assertEquals(0, countingDao.getByKeyPrefixRangeCalls.get())
            assertEquals(0, countingDao.getByKeyCalls.get())

            // Writes and clears also avoid prefix scans after canonicalization
            cachedStore.recordOptOut("VM-NEWBRAND-P", PromoOptOutMode.LOCAL_PROMO_MUTE, nowMillis = 2_000L)
            assertTrue(PromoOptOutStore.isSenderOptedOut(countingDao, "AD-NEWBRAND-P"))
            cachedStore.clearOptOut("AD-NEWBRAND-P")
            assertFalse(PromoOptOutStore.isSenderOptedOut(countingDao, "VM-NEWBRAND-P"))
            assertEquals(0, countingDao.getByKeyPrefixCalls.get())
            assertEquals(0, countingDao.getByKeyPrefixRangeCalls.get())

            // Standalone static lookup without a registered store also skips prefix scans once marker exists
            val uncachedCountingDao = CountingAppMetadataDao(db.appMetadataDao())
            assertFalse(PromoOptOutStore.isSenderOptedOut(uncachedCountingDao, "AX-UNREGISTERED-P"))
            assertEquals(0, uncachedCountingDao.getByKeyPrefixCalls.get())
            assertEquals(0, uncachedCountingDao.getByKeyPrefixRangeCalls.get())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `observeOptOut ignores unrelated sender mutations without prefix scan or re-emission`() =
        runTest {
            val countingDao = CountingAppMetadataDao(db.appMetadataDao())
            val cachedStore = PromoOptOutStore(countingDao)
            // Hydrate once before observing
            assertFalse(cachedStore.isOptedOut("VM-SWIGGY-P"))
            countingDao.resetCounts()

            val emissions = CopyOnWriteArrayList<PromoOptOutRecord?>()
            val collectJob =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    cachedStore.observeOptOut("VM-SWIGGY-P").collect { emissions.add(it) }
                }
            testScheduler.advanceUntilIdle()
            assertEquals(listOf<PromoOptOutRecord?>(null), emissions)
            assertEquals(1, countingDao.observeByKeyCalls.get())
            assertEquals(0, countingDao.observeByKeyPrefixIndexedCalls.get())
            assertEquals(0, countingDao.observeByKeyPrefixRangeCalls.get())

            // Mutate an unrelated sender; target observer must not prefix-scan or re-emit
            cachedStore.recordOptOut("VM-ZOMATO-P", PromoOptOutMode.LOCAL_PROMO_MUTE, nowMillis = 3_000L)
            cachedStore.clearOptOut("VM-ZOMATO-P")
            testScheduler.advanceUntilIdle()
            assertEquals(listOf<PromoOptOutRecord?>(null), emissions)
            assertEquals(0, countingDao.getByKeyPrefixCalls.get())
            assertEquals(0, countingDao.observeByKeyPrefixIndexedCalls.get())
            assertEquals(0, countingDao.observeByKeyPrefixRangeCalls.get())

            // Mutate target sender via rotated prefix; target observer emits updated record
            val expected = cachedStore.recordOptOut("AD-SWIGGY-P", PromoOptOutMode.LOCAL_PROMO_MUTE, nowMillis = 4_000L)
            testScheduler.advanceUntilIdle()
            assertEquals(listOf(null, expected), emissions)
            collectJob.cancel()
        }

    @Test
    fun `one-time migration canonicalizes legacy keys, deletes stale rows, and skips future prefix scans`() =
        runTest {
            val dao = db.appMetadataDao()
            dao.upsertAll(
                listOf(
                    AppMetadataEntity(
                        metadataKey = "promo_opt_out:VM-SWIGGY-P",
                        metadataValue = """{"rawSender":"VM-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":1000}""",
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 1_000L,
                    ),
                    AppMetadataEntity(
                        metadataKey = "promo_opt_out:AD-SWIGGY-P",
                        metadataValue = """{"rawSender":"AD-SWIGGY-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":2000}""",
                        createdAtEpochMillis = 2_000L,
                        updatedAtEpochMillis = 2_000L,
                    ),
                    AppMetadataEntity(
                        metadataKey = "promo_opt_out:ZOMATO",
                        metadataValue = """{"rawSender":"ZOMATO","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":1200}""",
                        createdAtEpochMillis = 1_200L,
                        updatedAtEpochMillis = 1_200L,
                    ),
                    AppMetadataEntity(
                        metadataKey = "promo_opt_out:JD-ZOMATO-P",
                        metadataValue = """{"rawSender":"JD-ZOMATO-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":1500}""",
                        createdAtEpochMillis = 1_500L,
                        updatedAtEpochMillis = 1_500L,
                    ),
                ),
            )
            val countingDao = CountingAppMetadataDao(dao)
            val migratingStore = PromoOptOutStore(countingDao)

            val swiggy = migratingStore.getOptOut("BX-SWIGGY-P")
            assertNotNull(swiggy)
            assertEquals("SWIGGY", swiggy!!.normalizedSenderKey)
            assertEquals("AD-SWIGGY-P", swiggy.rawSender)
            assertEquals(2_000L, swiggy.optedOutAtEpochMillis)
            assertEquals(1_200L, migratingStore.getOptOut("VM-ZOMATO-P")?.optedOutAtEpochMillis)

            assertNotNull(dao.getByKey("promo_opt_out:SWIGGY"))
            assertNull(dao.getByKey("promo_opt_out:VM-SWIGGY-P"))
            assertNull(dao.getByKey("promo_opt_out:AD-SWIGGY-P"))
            assertNotNull(dao.getByKey("promo_opt_out:ZOMATO"))
            assertNull(dao.getByKey("promo_opt_out:JD-ZOMATO-P"))
            assertNotNull(dao.getByKey(PromoOptOutStore.CANONICALIZATION_MARKER_KEY))

            countingDao.resetCounts()
            assertTrue(migratingStore.isOptedOut("VM-SWIGGY-P"))
            assertFalse(migratingStore.isOptedOut("AX-UNKNOWN-P"))
            assertFalse(PromoOptOutStore.isSenderOptedOut(countingDao, "AX-UNKNOWN-P"))
            assertEquals(0, countingDao.getByKeyPrefixCalls.get())
            assertEquals(0, countingDao.getByKeyPrefixRangeCalls.get())
        }

    @Test
    fun `microbenchmark compares 1000 miss lookups across 50, 200, and 500 stored opt-out rows`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val results =
                listOf(50, 200, 500).map { rowCount ->
                    runMissLookupBenchmark(context = context, rowCount = rowCount, iterations = 1_000)
                }
            for (result in results) {
                println(
                    "PromoOptOutBenchmark rows=${result.rowCount}: " +
                        "baseline=${result.baselineMs}ms (queries=${result.baselineQueries}, " +
                        "prefixScans=${result.baselinePrefixScans}) vs " +
                        "cached=${result.cachedMs}ms (queries=${result.cachedQueries}, " +
                        "prefixScans=${result.cachedPrefixScans})",
                )
                assertEquals(1_000, result.baselinePrefixScans)
                assertEquals(2_000, result.baselineQueries)
                assertEquals(0, result.cachedPrefixScans)
                assertEquals(0, result.cachedQueries)
            }
            val result500 = results.last()
            assertTrue(
                "Expected cached 500-row lookups (${result500.cachedMs}ms) to beat baseline (${result500.baselineMs}ms)",
                result500.cachedMs < result500.baselineMs,
            )
        }
}

private data class BenchmarkResult(
    val rowCount: Int,
    val baselineMs: Double,
    val baselineQueries: Int,
    val baselinePrefixScans: Int,
    val cachedMs: Double,
    val cachedQueries: Int,
    val cachedPrefixScans: Int,
)

private suspend fun seedCanonicalOptOuts(
    dao: AppMetadataDao,
    count: Int,
) {
    val entities =
        (0 until count).map { index ->
            val key = "SHOP%03d".format(index)
            AppMetadataEntity(
                metadataKey = PromoOptOutStore.metadataKeyFor(key),
                metadataValue = """{"rawSender":"VM-$key-P","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":1000}""",
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            )
        }
    dao.upsertAll(entities)
}

private suspend fun legacyIsSenderOptedOutBaseline(
    dao: AppMetadataDao,
    senderAddress: String,
): Boolean {
    val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(senderAddress)
    if (normalizedKey.isEmpty()) return false
    if (dao.getByKey(PromoOptOutStore.metadataKeyFor(normalizedKey)) != null) return true
    return dao.getByKeyPrefix(PromoOptOutStore.KEY_PREFIX).any { entity ->
        val rawKey = entity.metadataKey.removePrefix(PromoOptOutStore.KEY_PREFIX)
        PromoOptOutClassifier.normalizeSenderKey(rawKey) == normalizedKey
    }
}

private suspend fun runMissLookupBenchmark(
    context: Context,
    rowCount: Int,
    iterations: Int,
): BenchmarkResult {
    val benchDb = PrivateSmsDatabase.buildInMemoryForTest(context)
    try {
        seedCanonicalOptOuts(benchDb.appMetadataDao(), count = rowCount)
        val baselineDao = CountingAppMetadataDao(benchDb.appMetadataDao())
        val baselineNanos =
            measureNanoTime {
                for (i in 0 until iterations) {
                    assertFalse(legacyIsSenderOptedOutBaseline(baselineDao, "AX-MISS$i-P"))
                }
            }
        val baselineQueries = baselineDao.getByKeyCalls.get() + baselineDao.getByKeyPrefixCalls.get()
        val baselinePrefixScans = baselineDao.getByKeyPrefixCalls.get()

        val cachedDao = CountingAppMetadataDao(benchDb.appMetadataDao())
        val cachedStore = PromoOptOutStore(cachedDao)
        assertFalse(cachedStore.isOptedOut("AX-WARMUP-P"))
        cachedDao.resetCounts()
        val cachedNanos =
            measureNanoTime {
                for (i in 0 until iterations) {
                    assertFalse(PromoOptOutStore.isSenderOptedOut(cachedDao, "AX-MISS$i-P"))
                }
            }
        val cachedQueries = cachedDao.getByKeyCalls.get() + cachedDao.getByKeyPrefixCalls.get()
        val cachedPrefixScans = cachedDao.getByKeyPrefixCalls.get()

        return BenchmarkResult(
            rowCount = rowCount,
            baselineMs = baselineNanos / 1_000_000.0,
            baselineQueries = baselineQueries,
            baselinePrefixScans = baselinePrefixScans,
            cachedMs = cachedNanos / 1_000_000.0,
            cachedQueries = cachedQueries,
            cachedPrefixScans = cachedPrefixScans,
        )
    } finally {
        benchDb.close()
    }
}

private class CountingAppMetadataDao(
    private val delegate: AppMetadataDao,
) : AppMetadataDao by delegate {
    val getByKeyCalls = AtomicInteger(0)
    val getByKeyPrefixCalls = AtomicInteger(0)
    val getByKeyPrefixRangeCalls = AtomicInteger(0)
    val observeByKeyCalls = AtomicInteger(0)
    val observeByKeyPrefixIndexedCalls = AtomicInteger(0)
    val observeByKeyPrefixRangeCalls = AtomicInteger(0)

    fun resetCounts() {
        getByKeyCalls.set(0)
        getByKeyPrefixCalls.set(0)
        getByKeyPrefixRangeCalls.set(0)
        observeByKeyCalls.set(0)
        observeByKeyPrefixIndexedCalls.set(0)
        observeByKeyPrefixRangeCalls.set(0)
    }

    override suspend fun getByKey(key: String): AppMetadataEntity? {
        getByKeyCalls.incrementAndGet()
        return delegate.getByKey(key)
    }

    override suspend fun getByKeyPrefix(prefix: String): List<AppMetadataEntity> {
        getByKeyPrefixCalls.incrementAndGet()
        return delegate.getByKeyPrefix(prefix)
    }

    override suspend fun getByKeyPrefixRange(
        prefixStart: String,
        prefixEnd: String,
    ): List<AppMetadataEntity> {
        getByKeyPrefixRangeCalls.incrementAndGet()
        return delegate.getByKeyPrefixRange(prefixStart, prefixEnd)
    }

    override fun observeByKey(key: String): Flow<AppMetadataEntity?> {
        observeByKeyCalls.incrementAndGet()
        return delegate.observeByKey(key)
    }

    override fun observeByKeyPrefixIndexed(prefix: String): Flow<List<AppMetadataEntity>> {
        observeByKeyPrefixIndexedCalls.incrementAndGet()
        return delegate.observeByKeyPrefixIndexed(prefix)
    }

    override fun observeByKeyPrefixRange(
        prefixStart: String,
        prefixEnd: String,
    ): Flow<List<AppMetadataEntity>> {
        observeByKeyPrefixRangeCalls.incrementAndGet()
        return delegate.observeByKeyPrefixRange(prefixStart, prefixEnd)
    }
}
