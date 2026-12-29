package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class NormalizedAddressMigration34To35Test {
    private val migrationDbName = "normalized_address_migration_34_35_test.db"
    private lateinit var inMemoryDb: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        inMemoryDb = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        inMemoryDb.close()
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(migrationDbName)
    }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_34_35 backfills normalized_address across all address formats, creates index, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(migrationDbName)

            val now = 1_800_000_000_000L
            val rawAddresses =
                listOf(
                    "+91 98765-43210",
                    "9876543210",
                    "(987) 654-3210",
                    "09876543210",
                    "0091 98765 43210",
                    "+1 (555) 234-5678",
                    "1909",
                    "5676789",
                    "vm-hdfcbk-t",
                    "VM-HDFCBK-T",
                    "User@Example.COM",
                    "insert-address-token",
                )
            seedVersion34Database(context, now, rawAddresses)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, migrationDbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Verify idempotency: running MIGRATION_34_35 a second time must succeed cleanly.
                val sqliteDb = migratedDb.openHelper.writableDatabase
                DatabaseMigrations.MIGRATION_34_35.migrate(sqliteDb)

                // Verify every migrated row matches SenderAddressNormalizer.DEFAULT.normalize(address).
                val rows = readNormalizedAddressByProviderId(sqliteDb)
                assertEquals(rawAddresses.size + 2, rows.size)
                rawAddresses.forEachIndexed { index, raw ->
                    val providerId = (index + 1).toLong()
                    val expected = SenderAddressNormalizer.DEFAULT.normalize(raw)
                    assertEquals(
                        "Expected normalized_address for '$raw' to equal '$expected'",
                        expected,
                        rows[providerId],
                    )
                }
                // Also verify VAULT_OWNED and TRASH_OWNED rows were backfilled.
                assertEquals("+919876543210", rows[9001L])
                assertEquals("+919876543210", rows[9002L])

                // Verify composite index exists on message_meta.
                val indexes = readIndexNames(sqliteDb, "message_meta")
                assertTrue(
                    "Expected $COMPOSITE_INDEX_NAME in $indexes",
                    COMPOSITE_INDEX_NAME in indexes,
                )
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `EXPLAIN QUERY PLAN uses composite normalized_address index for both address-fallback queries`() =
        runTest {
            val baseTs = 1_770_000_000_000L
            seedMultiSenderInbox(
                baseTs = baseTs,
                senderCount = 20,
                messagesPerSender = 10,
                targetRawVariants = listOf("+91 98765-43210", "9876543210", "(987) 654-3210"),
                targetMessageCount = 15,
            )

            val sqliteDb = inMemoryDb.openHelper.readableDatabase
            val olderPlan =
                explainQueryPlan(
                    sqliteDb,
                    BoundedMessageQueryDao.HAS_PROVIDER_BACKED_OLDER_THAN_FOR_ADDRESS_SQL
                        .replace(":normalizedAddress", "'+919876543210'")
                        .replace(":beforeTimestampMillis", (baseTs + 10_000L).toString()),
                )
            val substringPlan =
                explainQueryPlan(
                    sqliteDb,
                    BoundedMessageQueryDao.SEARCH_PROVIDER_BACKED_FILTERED_SUBSTRING_FOR_ADDRESS_PAGE_SQL
                        .replace(":normalizedAddress", "'+919876543210'")
                        .replace(":likePattern", "'%invoice%'")
                        .replace(":isOutbound", "NULL")
                        .replace(":senderNormalizedAddress", "NULL")
                        .replace(":minTimestampMillis", "NULL")
                        .replace(":maxTimestampMillis", "NULL")
                        .replace(":cursorTimestampMillis", "NULL")
                        .replace(":cursorMessageMetaId", Long.MAX_VALUE.toString())
                        .replace(":limit", "50"),
                )

            assertTrue(
                "HAS_PROVIDER_BACKED_OLDER_THAN_FOR_ADDRESS_SQL must use $COMPOSITE_INDEX_NAME:\n$olderPlan",
                olderPlan.contains(COMPOSITE_INDEX_NAME, ignoreCase = true),
            )
            assertFalse(
                "HAS_PROVIDER_BACKED_OLDER_THAN_FOR_ADDRESS_SQL must not scan message_meta:\n$olderPlan",
                olderPlan.contains("SCAN message_meta", ignoreCase = true) ||
                    olderPlan.contains("index_message_meta_storage_state_timestamp_millis", ignoreCase = true),
            )

            assertTrue(
                "SEARCH_PROVIDER_BACKED_FILTERED_SUBSTRING_FOR_ADDRESS_PAGE_SQL must use $COMPOSITE_INDEX_NAME:\n$substringPlan",
                substringPlan.contains(COMPOSITE_INDEX_NAME, ignoreCase = true),
            )
            assertFalse(
                "SEARCH_PROVIDER_BACKED_FILTERED_SUBSTRING_FOR_ADDRESS_PAGE_SQL must not scan message_meta or use temp B-tree:\n$substringPlan",
                substringPlan.contains("SCAN m", ignoreCase = true) ||
                    substringPlan.contains("SCAN message_meta", ignoreCase = true) ||
                    substringPlan.contains("USE TEMP B-TREE FOR ORDER BY", ignoreCase = true),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `unresolved-thread DAO queries match across formatted address variants and isolate VAULT and TRASH rows`() =
        runTest {
            val baseTs = 1_780_000_000_000L
            val vaultDao = inMemoryDb.vaultTrashDao()
            val dao = inMemoryDb.boundedMessageQueryDao()

            suspend fun insertRow(
                providerId: Long,
                address: String,
                body: String,
                ts: Long,
                state: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
            ): Long {
                val id =
                    vaultDao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 0L,
                            address = address,
                            protocol = MessageProtocol.SMS,
                            providerMessageId = if (state == MessageStorageState.PROVIDER_BACKED) providerId else null,
                            storageState = state,
                            timestampMillis = ts,
                            isRead = true,
                            displayTitle = "Contact",
                            previewSummary = body,
                            createdAtMillis = ts,
                            updatedAtMillis = ts,
                        ),
                    )
                if (state == MessageStorageState.PROVIDER_BACKED) {
                    vaultDao.upsertFtsEntry(
                        MessageSearchFtsEntity(
                            rowId = id,
                            senderAddress = address,
                            displayTitle = "Contact",
                            searchableBody = body,
                        ),
                    )
                }
                return id
            }

            // Three PROVIDER_BACKED rows stored under different raw formats of the same number (+919876543210),
            // including two sharing an identical timestamp to verify deterministic keyset pagination.
            insertRow(101L, "+91 98765-43210", "Receipt invoice #1", baseTs + 1_000L)
            insertRow(102L, "9876543210", "Receipt invoice #2", baseTs + 2_000L)
            insertRow(103L, "(987) 654-3210", "Receipt invoice #3", baseTs + 2_000L)

            // Hidden rows for the exact same normalized address MUST NOT leak.
            insertRow(201L, "+91 98765-43210", "Vault invoice secret", baseTs + 3_000L, MessageStorageState.VAULT_OWNED)
            insertRow(202L, "9876543210", "Trash invoice secret", baseTs + 4_000L, MessageStorageState.TRASH_OWNED)

            // Different sender MUST NOT match.
            insertRow(301L, "+91 99999-00000", "Other sender invoice", baseTs + 5_000L)

            // Blank / placeholder address MUST NOT match when normalizedAddress is empty.
            insertRow(401L, "insert-address-token", "Placeholder invoice", baseTs + 6_000L)

            val targetNormalized = SenderAddressNormalizer.DEFAULT.normalize("+91 98765-43210")
            assertEquals("+919876543210", targetNormalized)

            val pattern = BoundedMessageQueryDao.buildEscapedLikePattern("invoice")
            val page1 =
                dao.searchProviderBackedFilteredSubstringForAddressPage(
                    likePattern = pattern,
                    normalizedAddress = targetNormalized,
                    limit = 2,
                )
            assertEquals(listOf(103L, 102L), page1.map { it.meta.providerMessageId })
            assertTrue(page1.all { it.meta.storageState == MessageStorageState.PROVIDER_BACKED })

            val page2 =
                dao.searchProviderBackedFilteredSubstringForAddressPage(
                    likePattern = pattern,
                    normalizedAddress = targetNormalized,
                    cursorTimestampMillis = page1.last().meta.timestampMillis,
                    cursorMessageMetaId = page1.last().meta.messageMetaId,
                    limit = 2,
                )
            assertEquals(listOf(101L), page2.map { it.meta.providerMessageId })
            assertTrue(page2.all { it.meta.storageState == MessageStorageState.PROVIDER_BACKED })

            // Empty normalizedAddress must return empty and false even if placeholder rows exist.
            assertTrue(
                dao
                    .searchProviderBackedFilteredSubstringForAddressPage(
                        likePattern = pattern,
                        normalizedAddress = "",
                        limit = 10,
                    ).isEmpty(),
            )
            assertFalse(
                dao.hasProviderBackedMessageOlderThanForAddress(
                    normalizedAddress = "",
                    beforeTimestampMillis = baseTs + 10_000L,
                ),
            )

            // Older-message existence check respects timestamp and PROVIDER_BACKED isolation.
            assertTrue(
                dao.hasProviderBackedMessageOlderThanForAddress(
                    normalizedAddress = targetNormalized,
                    beforeTimestampMillis = baseTs + 1_500L,
                ),
            )
            assertFalse(
                dao.hasProviderBackedMessageOlderThanForAddress(
                    normalizedAddress = targetNormalized,
                    beforeTimestampMillis = baseTs + 1_000L,
                ),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `benchmark compares legacy REPLACE TRIM multi-page scan against indexed normalized_address seeks`() =
        runTest {
            val baseTs = 1_790_000_000_000L
            // Populate a multi-sender inbox with 4,000 non-matching PROVIDER_BACKED rows and 40 target rows.
            seedMultiSenderInbox(
                baseTs = baseTs,
                senderCount = 80,
                messagesPerSender = 50,
                targetRawVariants = listOf("+91 98765-43210", "9876543210", "(987) 654-3210"),
                targetMessageCount = 40,
            )

            val sqliteDb = inMemoryDb.openHelper.readableDatabase
            val targetNormalized = "+919876543210"
            val likePattern = "%invoice%"
            val iterations = 15
            val pageSize = 10

            val legacyMetrics =
                measureMedianAndP95Micros(iterations) {
                    var totalFetched = 0
                    var cursorTs: Long? = null
                    var cursorId = Long.MAX_VALUE
                    repeat(4) {
                        var lastTs: Long? = null
                        var lastId = Long.MAX_VALUE
                        var pageCount = 0
                        sqliteDb
                            .query(
                                LEGACY_NON_SARGABLE_ADDRESS_PAGE_SQL,
                                arrayOf<Any?>(
                                    targetNormalized,
                                    targetNormalized,
                                    targetNormalized,
                                    likePattern,
                                    cursorTs,
                                    cursorTs,
                                    cursorTs,
                                    cursorId,
                                    pageSize,
                                ),
                            ).use { cursor ->
                                val idCol = cursor.getColumnIndexOrThrow("message_meta_id")
                                val tsCol = cursor.getColumnIndexOrThrow("timestamp_millis")
                                while (cursor.moveToNext()) {
                                    pageCount++
                                    lastId = cursor.getLong(idCol)
                                    lastTs = cursor.getLong(tsCol)
                                }
                            }
                        totalFetched += pageCount
                        cursorTs = lastTs
                        cursorId = lastId
                    }
                    totalFetched
                }

            val indexedMetrics =
                measureMedianAndP95Micros(iterations) {
                    var totalFetched = 0
                    var cursorTs: Long? = null
                    var cursorId = Long.MAX_VALUE
                    repeat(4) {
                        var lastTs: Long? = null
                        var lastId = Long.MAX_VALUE
                        var pageCount = 0
                        sqliteDb
                            .query(
                                INDEXED_NORMALIZED_ADDRESS_PAGE_SQL,
                                arrayOf<Any?>(
                                    targetNormalized,
                                    targetNormalized,
                                    likePattern,
                                    cursorTs,
                                    cursorTs,
                                    cursorTs,
                                    cursorId,
                                    pageSize,
                                ),
                            ).use { cursor ->
                                val idCol = cursor.getColumnIndexOrThrow("message_meta_id")
                                val tsCol = cursor.getColumnIndexOrThrow("timestamp_millis")
                                while (cursor.moveToNext()) {
                                    pageCount++
                                    lastId = cursor.getLong(idCol)
                                    lastTs = cursor.getLong(tsCol)
                                }
                            }
                        totalFetched += pageCount
                        cursorTs = lastTs
                        cursorId = lastId
                    }
                    totalFetched
                }

            println(
                "NormalizedAddress v35 Multi-Page Search Benchmark (4,040 rows, 4 pages, median/p95 us over $iterations runs): " +
                    "legacy REPLACE/TRIM=${legacyMetrics.first}/${legacyMetrics.second} us -> " +
                    "indexed normalized_address=${indexedMetrics.first}/${indexedMetrics.second} us",
            )
            assertTrue(
                "Expected indexed multi-page search (${indexedMetrics.first} us) to be faster than legacy scan (${legacyMetrics.first} us)",
                indexedMetrics.first < legacyMetrics.first,
            )
        }

    private fun seedVersion34Database(
        context: Context,
        now: Long,
        rawAddresses: List<String>,
    ) {
        val pre35Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 34 }
        val v34Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(migrationDbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(34) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `app_metadata` (
                                    `metadata_key` TEXT NOT NULL,
                                    `metadata_value` TEXT NOT NULL,
                                    `created_at_epoch_millis` INTEGER NOT NULL,
                                    `updated_at_epoch_millis` INTEGER NOT NULL,
                                    PRIMARY KEY(`metadata_key`)
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
                                    "ON `app_metadata` (`updated_at_epoch_millis`)",
                            )
                            pre35Migrations.forEach { it.migrate(db) }
                            rawAddresses.forEachIndexed { index, rawAddress ->
                                val ts = now + index * 1_000L
                                db.execSQL(
                                    """
                                    INSERT INTO `message_meta` (
                                        `thread_id`, `address`, `protocol`, `provider_message_id`,
                                        `storage_state`, `timestamp_millis`, `is_read`, `display_title`,
                                        `preview_summary`, `attachment_count`, `mms_photo_count`,
                                        `created_at_millis`, `updated_at_millis`
                                    ) VALUES (?, ?, 'SMS', ?, 'PROVIDER_BACKED', ?, 1, 'Sender', 'Preview', 0, 0, ?, ?)
                                    """.trimIndent(),
                                    arrayOf<Any>(index + 1L, rawAddress, index + 1L, ts, ts, ts),
                                )
                            }
                            // Also seed VAULT_OWNED and TRASH_OWNED rows to verify backfill covers all states.
                            db.execSQL(
                                """
                                INSERT INTO `message_meta` (
                                    `thread_id`, `address`, `protocol`, `provider_message_id`,
                                    `storage_state`, `timestamp_millis`, `is_read`, `display_title`,
                                    `preview_summary`, `attachment_count`, `mms_photo_count`,
                                    `created_at_millis`, `updated_at_millis`
                                ) VALUES (9001, '+91 98765-43210', 'SMS', 9001, 'VAULT_OWNED', ?, 1, 'Vault', 'Hidden', 0, 0, ?, ?)
                                """.trimIndent(),
                                arrayOf<Any>(now + 50_000L, now, now),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `message_meta` (
                                    `thread_id`, `address`, `protocol`, `provider_message_id`,
                                    `storage_state`, `timestamp_millis`, `is_read`, `display_title`,
                                    `preview_summary`, `attachment_count`, `mms_photo_count`,
                                    `created_at_millis`, `updated_at_millis`
                                ) VALUES (9002, '(987) 654-3210', 'SMS', 9002, 'TRASH_OWNED', ?, 1, 'Trash', 'Trashed', 0, 0, ?, ?)
                                """.trimIndent(),
                                arrayOf<Any>(now + 51_000L, now, now),
                            )
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()
        FrameworkSQLiteOpenHelperFactory().create(v34Config).use { helper ->
            helper.writableDatabase.version
        }
    }

    private fun seedMultiSenderInbox(
        baseTs: Long,
        senderCount: Int,
        messagesPerSender: Int,
        targetRawVariants: List<String>,
        targetMessageCount: Int,
    ) {
        val sqliteDb = inMemoryDb.openHelper.writableDatabase
        sqliteDb.beginTransaction()
        try {
            var providerId = 1L
            for (s in 0 until senderCount) {
                val rawAddress = "+91 90000-${(10000 + s)}"
                val normalized = SenderAddressNormalizer.DEFAULT.normalize(rawAddress)
                repeat(messagesPerSender) {
                    val ts = baseTs + providerId * 100L
                    sqliteDb.execSQL(
                        """
                        INSERT INTO `message_meta` (
                            `thread_id`, `address`, `normalized_address`, `protocol`, `provider_message_id`,
                            `storage_state`, `timestamp_millis`, `is_read`, `display_title`,
                            `preview_summary`, `attachment_count`, `mms_photo_count`,
                            `created_at_millis`, `updated_at_millis`
                        ) VALUES (?, ?, ?, 'SMS', ?, 'PROVIDER_BACKED', ?, 1, 'Other', 'Unrelated invoice chatter', 0, 0, ?, ?)
                        """.trimIndent(),
                        arrayOf<Any>(s + 100L, rawAddress, normalized, providerId, ts, ts, ts),
                    )
                    providerId++
                }
            }
            for (i in 0 until targetMessageCount) {
                val rawAddress = targetRawVariants[i % targetRawVariants.size]
                val normalized = SenderAddressNormalizer.DEFAULT.normalize(rawAddress)
                val ts = baseTs + providerId * 100L
                sqliteDb.execSQL(
                    """
                    INSERT INTO `message_meta` (
                        `thread_id`, `address`, `normalized_address`, `protocol`, `provider_message_id`,
                        `storage_state`, `timestamp_millis`, `is_read`, `display_title`,
                        `preview_summary`, `attachment_count`, `mms_photo_count`,
                        `created_at_millis`, `updated_at_millis`
                    ) VALUES (0, ?, ?, 'SMS', ?, 'PROVIDER_BACKED', ?, 1, 'Target', 'Target invoice #$i', 0, 0, ?, ?)
                    """.trimIndent(),
                    arrayOf<Any>(rawAddress, normalized, providerId, ts, ts, ts),
                )
                providerId++
            }
            sqliteDb.setTransactionSuccessful()
        } finally {
            sqliteDb.endTransaction()
        }
    }

    private fun readNormalizedAddressByProviderId(db: SupportSQLiteDatabase): Map<Long, String> {
        val result = LinkedHashMap<Long, String>()
        db.query("SELECT `provider_message_id`, `normalized_address` FROM `message_meta`").use { cursor ->
            while (cursor.moveToNext()) {
                result[cursor.getLong(0)] = cursor.getString(1)
            }
        }
        return result
    }

    private fun readIndexNames(
        db: SupportSQLiteDatabase,
        tableName: String,
    ): Set<String> {
        val names = mutableSetOf<String>()
        db.query("PRAGMA index_list(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) names += cursor.getString(nameIdx)
            }
        }
        return names
    }

    private fun explainQueryPlan(
        db: SupportSQLiteDatabase,
        sql: String,
    ): String {
        val lines = mutableListOf<String>()
        db.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            val detailIdx = cursor.getColumnIndexOrThrow("detail")
            while (cursor.moveToNext()) {
                lines += cursor.getString(detailIdx)
            }
        }
        return lines.joinToString("\n")
    }

    private fun measureMedianAndP95Micros(
        iterations: Int,
        block: () -> Int,
    ): Pair<Long, Long> {
        // Warmup
        repeat(3) { block() }
        val samples = LongArray(iterations)
        for (i in 0 until iterations) {
            val start = System.nanoTime()
            block()
            samples[i] = (System.nanoTime() - start) / 1_000L
        }
        samples.sort()
        val median = samples[iterations / 2]
        val p95 = samples[((iterations * 95) / 100).coerceIn(0, iterations - 1)]
        return median to p95
    }

    private companion object {
        const val COMPOSITE_INDEX_NAME = "index_message_meta_storage_state_normalized_address_timestamp_millis"

        const val LEGACY_NON_SARGABLE_ADDRESS_PAGE_SQL =
            """
            SELECT m.*
            FROM message_meta AS m
            LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
            WHERE m.storage_state = 'PROVIDER_BACKED'
              AND (
                  ? IS NOT NULL
                  AND (
                      m.address = ? COLLATE NOCASE
                      OR REPLACE(REPLACE(REPLACE(REPLACE(TRIM(m.address), ' ', ''), '-', ''), '(', ''), ')', '') = ? COLLATE NOCASE
                  )
              )
              AND COALESCE(fts.searchable_body, m.preview_summary) LIKE ? ESCAPE '\' COLLATE NOCASE
              AND (
                  ? IS NULL
                  OR m.timestamp_millis < ?
                  OR (m.timestamp_millis = ? AND m.message_meta_id < ?)
              )
            ORDER BY +m.timestamp_millis DESC, m.message_meta_id DESC
            LIMIT ?
            """

        const val INDEXED_NORMALIZED_ADDRESS_PAGE_SQL =
            """
            SELECT m.*
            FROM message_meta AS m
            LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
            WHERE m.storage_state = 'PROVIDER_BACKED'
              AND m.normalized_address = ?
              AND ? != ''
              AND COALESCE(fts.searchable_body, m.preview_summary) LIKE ? ESCAPE '\' COLLATE NOCASE
              AND (
                  ? IS NULL
                  OR m.timestamp_millis < ?
                  OR (m.timestamp_millis = ? AND m.message_meta_id < ?)
              )
            ORDER BY m.timestamp_millis DESC, m.message_meta_id DESC
            LIMIT ?
            """
    }
}
