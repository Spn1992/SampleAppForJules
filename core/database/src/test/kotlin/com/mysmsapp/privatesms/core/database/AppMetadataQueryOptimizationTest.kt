package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.RetentionPreferences
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@OptIn(ExperimentalCoroutinesApi::class)
class AppMetadataQueryOptimizationTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `EXPLAIN QUERY PLAN verifies indexed primary-key SEARCH for prefix range and batch IN queries`() {
        val sqliteDb = db.openHelper.readableDatabase

        val rangePlan =
            queryPlanLines(
                sqliteDb,
                "SELECT * FROM app_metadata WHERE metadata_key >= ? AND metadata_key < ? ORDER BY metadata_key ASC",
                arrayOf("group_custom_name:", "group_custom_name;"),
            )
        assertTrue(
            "Expected primary-key index SEARCH for prefix range query, got:\n${rangePlan.joinToString("\n")}",
            rangePlan.any { it.contains("SEARCH", ignoreCase = true) && it.contains("app_metadata", ignoreCase = true) },
        )
        assertFalse(
            "Expected no full-table SCAN for prefix range query, got:\n${rangePlan.joinToString("\n")}",
            rangePlan.any { it.contains("SCAN app_metadata", ignoreCase = true) },
        )

        val batchPlan =
            queryPlanLines(
                sqliteDb,
                "SELECT * FROM app_metadata WHERE metadata_key IN (?, ?, ?, ?) ORDER BY metadata_key ASC",
                arrayOf("k1", "k2", "k3", "k4"),
            )
        assertTrue(
            "Expected primary-key index SEARCH for IN batch query, got:\n${batchPlan.joinToString("\n")}",
            batchPlan.any { it.contains("SEARCH", ignoreCase = true) && it.contains("app_metadata", ignoreCase = true) },
        )
        assertFalse(
            "Expected no full-table SCAN for IN batch query, got:\n${batchPlan.joinToString("\n")}",
            batchPlan.any { it.contains("SCAN app_metadata", ignoreCase = true) },
        )
    }

    @Test
    fun `computeMetadataPrefixUpperBound handles colon, non-colon, surrogate, and boundary edge cases`() {
        assertEquals("group_custom_name;", computeMetadataPrefixUpperBound("group_custom_name:"))
        assertEquals("reply_draft;", computeMetadataPrefixUpperBound("reply_draft:"))
        assertEquals("sim_signaturf", computeMetadataPrefixUpperBound("sim_signature"))
        assertEquals("b", computeMetadataPrefixUpperBound("a"))
        assertEquals("a\uE000", computeMetadataPrefixUpperBound("a\uD7FF"))
        assertEquals("b", computeMetadataPrefixUpperBound("a\uFFFF"))

        assertThrows(IllegalArgumentException::class.java) {
            computeMetadataPrefixUpperBound("")
        }
        assertThrows(IllegalArgumentException::class.java) {
            computeMetadataPrefixUpperBound("\uFFFF")
        }
        assertThrows(IllegalArgumentException::class.java) {
            computeMetadataPrefixUpperBound("\uFFFF\uFFFF")
        }
    }

    @Test
    fun `extractLiteralPrefixFromLikePattern distinguishes simple prefix patterns from complex wildcards`() {
        assertEquals("reply_draft:", extractLiteralPrefixFromLikePattern("reply_draft:%"))
        assertEquals("unanswered_nudge_state:", extractLiteralPrefixFromLikePattern("unanswered_nudge_state:%"))
        assertEquals("group_custom_name:", extractLiteralPrefixFromLikePattern("group_custom_name:%"))
        assertNull(extractLiteralPrefixFromLikePattern("%"))
        assertNull(extractLiteralPrefixFromLikePattern(""))
        assertNull(extractLiteralPrefixFromLikePattern("no_trailing_wildcard"))
        assertNull(extractLiteralPrefixFromLikePattern("a%b%"))
        assertNull(extractLiteralPrefixFromLikePattern("\uFFFF%"))
    }

    @Test
    fun `observeByKeys and getByKeys handle empty key lists safely without re-emitting on writes`() =
        runTest {
            val dao = db.appMetadataDao()
            assertTrue(dao.getByKeys(emptyList()).isEmpty())

            val emissions = mutableListOf<List<AppMetadataEntity>>()
            val job =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    dao.observeByKeys(emptyList()).collect { emissions += it }
                }
            advanceUntilIdle()

            assertEquals(1, emissions.size)
            assertTrue(emissions.single().isEmpty())

            dao.upsertValue("unrelated_key", "value", 1_000L)
            advanceUntilIdle()

            assertEquals(1, emissions.size)
            job.cancel()
        }

    @Test
    fun `getByKeys deduplicates keys, preserves sorted order, and chunks batches larger than 500 keys`() =
        runTest {
            val dao = db.appMetadataDao()
            val totalRows = 525
            val entities =
                (1..totalRows).map { index ->
                    val key = "batch_key_${index.toString().padStart(4, '0')}"
                    AppMetadataEntity(key, "val_$index", 100L, 100L)
                }
            dao.upsertAll(entities)

            val requestedKeys = entities.map { it.metadataKey } + listOf("batch_key_0001", "missing_key")
            val fetched = dao.getByKeys(requestedKeys)

            assertEquals(totalRows, fetched.size)
            assertEquals(entities.map { it.metadataKey }, fetched.map { it.metadataKey })
        }

    @Test
    fun `deleteByKeys handles empty lists, duplicates, and multi-chunk batches larger than 500 keys`() =
        runTest {
            val dao = db.appMetadataDao()
            val totalRows = 525
            val entities =
                (1..totalRows).map { index ->
                    val key = "delete_batch_key_${index.toString().padStart(4, '0')}"
                    AppMetadataEntity(key, "val_$index", 100L, 100L)
                }
            val keepEntity = AppMetadataEntity("delete_batch_keep", "keep_val", 100L, 100L)
            dao.upsertAll(entities + keepEntity)

            dao.deleteByKeys(emptyList())
            assertEquals(totalRows + 1, dao.getByKeys(entities.map { it.metadataKey } + keepEntity.metadataKey).size)

            val keysToDelete = entities.map { it.metadataKey } + listOf("delete_batch_key_0001", "delete_batch_missing")
            dao.deleteByKeys(keysToDelete)

            assertTrue(dao.getByKeys(entities.map { it.metadataKey }).isEmpty())
            assertEquals("keep_val", dao.getByKey(keepEntity.metadataKey)?.metadataValue)
        }

    @Test
    fun `observeByKey and observeByKeys suppress duplicate emissions on unrelated writes`() =
        runTest {
            val dao = db.appMetadataDao()
            val keyEmissions = mutableListOf<AppMetadataEntity?>()
            val keysEmissions = mutableListOf<List<AppMetadataEntity>>()

            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val keyJob = launch(dispatcher) { dao.observeByKey("tracked_single").collect { keyEmissions += it } }
            val keysJob =
                launch(dispatcher) {
                    dao.observeByKeys(listOf("tracked_a", "tracked_b", "tracked_a")).collect { keysEmissions += it }
                }
            advanceUntilIdle()

            assertEquals(1, keyEmissions.size)
            assertEquals(1, keysEmissions.size)

            dao.upsertValue("unrelated_1", "x", 1_000L)
            dao.upsertValue("unrelated_2", "y", 2_000L)
            advanceUntilIdle()

            assertEquals(1, keyEmissions.size)
            assertEquals(1, keysEmissions.size)

            dao.upsertValue("tracked_single", "v1", 3_000L)
            advanceUntilIdle()
            assertEquals(2, keyEmissions.size)
            assertEquals("v1", keyEmissions.last()?.metadataValue)
            assertEquals(1, keysEmissions.size)

            dao.upsertValue("tracked_b", "vb", 4_000L)
            advanceUntilIdle()
            assertEquals(2, keyEmissions.size)
            assertEquals(2, keysEmissions.size)
            assertEquals(listOf("tracked_b"), keysEmissions.last().map { it.metadataKey })

            keyJob.cancel()
            keysJob.cancel()
        }

    @Test
    fun `observeByKeyPrefixIndexed and observeByKeyPrefix suppress duplicate emissions on unrelated writes`() =
        runTest {
            val dao = db.appMetadataDao()
            val indexedPrefixEmissions = mutableListOf<List<AppMetadataEntity>>()
            val patternPrefixEmissions = mutableListOf<List<AppMetadataEntity>>()

            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val indexedJob =
                launch(dispatcher) {
                    dao.observeByKeyPrefixIndexed("reply_draft:").collect { indexedPrefixEmissions += it }
                }
            val patternJob =
                launch(dispatcher) {
                    dao.observeByKeyPrefix("nudge_state:%").collect { patternPrefixEmissions += it }
                }
            advanceUntilIdle()

            assertEquals(1, indexedPrefixEmissions.size)
            assertEquals(1, patternPrefixEmissions.size)

            dao.upsertValue("unrelated_1", "x", 1_000L)
            dao.upsertValue("reply_draft;", "boundary_excluded", 2_000L)
            advanceUntilIdle()

            assertEquals(1, indexedPrefixEmissions.size)
            assertEquals(1, patternPrefixEmissions.size)

            dao.upsertValue("reply_draft:42", "draft text", 3_000L)
            advanceUntilIdle()
            assertEquals(2, indexedPrefixEmissions.size)
            assertEquals(listOf("reply_draft:42"), indexedPrefixEmissions.last().map { it.metadataKey })
            assertEquals(1, patternPrefixEmissions.size)

            dao.upsertValue("nudge_state:thread:7", "DISMISSED", 4_000L)
            advanceUntilIdle()
            assertEquals(2, patternPrefixEmissions.size)
            assertEquals(listOf("nudge_state:thread:7"), patternPrefixEmissions.last().map { it.metadataKey })

            indexedJob.cancel()
            patternJob.cancel()
        }

    @Test
    fun `DefaultInboxTabPreferencesStore suppresses unrelated writes and same-value rewrites`() =
        runTest {
            val countingDao = CountingAppMetadataDao(db.appMetadataDao())
            val store = DefaultInboxTabPreferencesStore(countingDao)
            val emissions = mutableListOf<InboxFilterTab>()

            val job =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    store.observeDefaultTab().collect { emissions += it }
                }
            advanceUntilIdle()

            assertEquals(1, countingDao.observeByKeyCalls.get())
            assertEquals(listOf(InboxFilterTab.ALL_MESSAGES), emissions)

            // Unrelated metadata writes produce zero duplicate emissions
            db.appMetadataDao().upsertValue("unrelated_pref", "true", 1_000L)
            advanceUntilIdle()
            assertEquals(1, emissions.size)

            // Updating to a new tab emits once
            store.setDefaultTab(InboxFilterTab.PERSONAL, nowMillis = 2_000L)
            advanceUntilIdle()
            assertEquals(listOf(InboxFilterTab.ALL_MESSAGES, InboxFilterTab.PERSONAL), emissions)

            // Re-writing the same tab with a newer timestamp produces zero duplicate emissions
            store.setDefaultTab(InboxFilterTab.PERSONAL, nowMillis = 3_000L)
            advanceUntilIdle()
            assertEquals(2, emissions.size)

            job.cancel()
        }

    @Test
    fun `RetentionPreferencesStore getPreferences executes single batch getByKeys query`() =
        runTest {
            val countingDao = CountingAppMetadataDao(db.appMetadataDao())
            val store = RetentionPreferencesStore(countingDao)

            store.setOtpRetention(OtpRetentionWindow.DAYS_3, nowMillis = 1_000L)
            store.setSpamRetention(FolderRetentionWindow.DAYS_30, nowMillis = 2_000L)
            store.setKeepUnread(false, nowMillis = 3_000L)
            countingDao.resetReadCounts()

            val prefs = store.getPreferences()

            assertEquals(1, countingDao.getByKeysCalls.get())
            assertEquals(0, countingDao.getByKeyCalls.get())
            assertEquals(
                RetentionPreferences(
                    otp = OtpRetentionWindow.DAYS_3,
                    promotions = FolderRetentionWindow.OFF,
                    blocked = FolderRetentionWindow.OFF,
                    spam = FolderRetentionWindow.DAYS_30,
                    keepUnread = false,
                ),
                prefs,
            )
        }

    @Test
    fun `SwipeGesturePreferencesStore getPreferences executes single batch getByKeys query`() =
        runTest {
            val countingDao = CountingAppMetadataDao(db.appMetadataDao())
            val store = SwipeGesturePreferencesStore(countingDao)

            store.setLeftSwipeAction(InboxSwipeAction.ARCHIVE, nowMillis = 1_000L)
            store.setRightSwipeAction(InboxSwipeAction.MARK_READ_UNREAD, nowMillis = 2_000L)
            countingDao.resetReadCounts()

            val prefs = store.getPreferences()

            assertEquals(1, countingDao.getByKeysCalls.get())
            assertEquals(0, countingDao.getByKeyCalls.get())
            assertEquals(
                SwipeGesturePreferences(
                    leftSwipeAction = InboxSwipeAction.ARCHIVE,
                    rightSwipeAction = InboxSwipeAction.MARK_READ_UNREAD,
                ),
                prefs,
            )
        }

    private fun queryPlanLines(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
        bindArgs: Array<Any>,
    ): List<String> {
        val lines = mutableListOf<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
            val detailColumnIndex = cursor.getColumnIndex("detail").takeIf { it >= 0 } ?: (cursor.columnCount - 1)
            while (cursor.moveToNext()) {
                lines += cursor.getString(detailColumnIndex)
            }
        }
        return lines
    }

    private class CountingAppMetadataDao(
        private val delegate: AppMetadataDao,
    ) : AppMetadataDao by delegate {
        val observeByKeyCalls = AtomicInteger(0)
        val observeByKeysCalls = AtomicInteger(0)
        val getByKeyCalls = AtomicInteger(0)
        val getByKeysCalls = AtomicInteger(0)

        fun resetReadCounts() {
            observeByKeyCalls.set(0)
            observeByKeysCalls.set(0)
            getByKeyCalls.set(0)
            getByKeysCalls.set(0)
        }

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> {
            observeByKeyCalls.incrementAndGet()
            return delegate.observeByKey(key)
        }

        override fun observeByKeys(keys: List<String>): Flow<List<AppMetadataEntity>> {
            observeByKeysCalls.incrementAndGet()
            return delegate.observeByKeys(keys)
        }

        override suspend fun getByKey(key: String): AppMetadataEntity? {
            getByKeyCalls.incrementAndGet()
            return delegate.getByKey(key)
        }

        override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
            getByKeysCalls.incrementAndGet()
            return delegate.getByKeys(keys)
        }
    }
}
