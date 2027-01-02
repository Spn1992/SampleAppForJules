package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationResult
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import kotlinx.coroutines.Dispatchers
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class IndexedRematerializationMigration36To37Test {
    private val migrationDbName = "indexed_rematerialization_migration_36_37_test.db"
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
    fun `MIGRATION_36_37 preserves audit rows, adds covering indexes with NOCASE customFolderName, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(migrationDbName)

            val now = 1_810_000_000_000L
            seedVersion36Database(context, now)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, migrationDbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Verify idempotency: running MIGRATION_36_37 twice succeeds cleanly with data intact.
                val sqliteDb = migratedDb.openHelper.writableDatabase
                DatabaseMigrations.MIGRATION_36_37.migrate(sqliteDb)

                val audits = migratedDb.classificationAuditDao().getAllReachableInAllMessages()
                assertEquals(3, audits.size)
                val byId = audits.associateBy { it.messageId }
                assertEquals("Bills", byId.getValue("sms:1").customFolderName)
                assertEquals("bills", byId.getValue("sms:2").customFolderName)
                assertEquals(null, byId.getValue("sms:3").customFolderName)
                assertEquals("rule_all_1", byId.getValue("sms:1").winningRuleId)
                assertEquals("rule_sim_2", byId.getValue("sms:2").winningRuleId)

                // Verify both new covering indexes exist on classification_audit_records.
                val indexes = readIndexNames(sqliteDb, "classification_audit_records")
                assertTrue(
                    "Expected $AUDIT_FOLDER_INDEX_NAME in $indexes",
                    AUDIT_FOLDER_INDEX_NAME in indexes,
                )
                assertTrue(
                    "Expected $AUDIT_RULE_INDEX_NAME in $indexes",
                    AUDIT_RULE_INDEX_NAME in indexes,
                )

                // Verify case-insensitive custom folder lookup finds both "Bills" and "bills".
                val matchedFolderIds =
                    migratedDb.boundedMessageQueryDao().getAuditMessageIdsByCustomFolderNamePage(
                        customFolderName = "BILLS",
                        afterMessageId = "",
                        limit = 50,
                    )
                assertEquals(listOf("sms:1", "sms:2"), matchedFolderIds)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `EXPLAIN QUERY PLAN uses indexes for message_meta, classification_audit_records, and sms_message_meta`() =
        runTest {
            val baseTs = 1_785_000_000_000L
            seedLargeQueryPlanCorpus(baseTs)
            val sqliteDb = inMemoryDb.openHelper.readableDatabase

            val providerSenderPlan =
                explainQueryPlan(
                    sqliteDb,
                    BoundedMessageQueryDao.GET_PROVIDER_BACKED_SMS_BY_NORMALIZED_ADDRESSES_PAGE_SQL
                        .replace(":normalizedAddresses", "'AX-HDFCBK-S', 'AX HDFCBK-S', 'AXHDFCBK-S'")
                        .replace(":afterMessageMetaId", "0")
                        .replace(":limit", "200"),
                )
            val providerKeysetIndexName =
                "index_message_meta_storage_state_protocol_normalized_address_message_meta_id"
            assertTrue(
                "Provider-backed sender query must use $MESSAGE_META_INDEX_NAME or $providerKeysetIndexName:\n$providerSenderPlan",
                providerSenderPlan.contains(MESSAGE_META_INDEX_NAME, ignoreCase = true) ||
                    providerSenderPlan.contains(providerKeysetIndexName, ignoreCase = true),
            )
            assertFalse(
                "Provider-backed sender query must not full-scan message_meta:\n$providerSenderPlan",
                providerSenderPlan.contains("SCAN m", ignoreCase = true) ||
                    providerSenderPlan.contains("SCAN message_meta", ignoreCase = true),
            )

            val auditFolderPlan =
                explainQueryPlan(
                    sqliteDb,
                    BoundedMessageQueryDao.GET_AUDIT_MESSAGE_IDS_BY_CUSTOM_FOLDER_NAME_PAGE_SQL
                        .replace(":customFolderName", "'Invoices'")
                        .replace(":afterMessageId", "''")
                        .replace(":limit", "200"),
                )
            assertTrue(
                "Custom folder audit query must use $AUDIT_FOLDER_INDEX_NAME:\n$auditFolderPlan",
                auditFolderPlan.contains(AUDIT_FOLDER_INDEX_NAME, ignoreCase = true),
            )
            assertFalse(
                "Custom folder audit query must not scan table or use temp B-tree:\n$auditFolderPlan",
                auditFolderPlan.contains("SCAN classification_audit_records", ignoreCase = true) ||
                    auditFolderPlan.contains("USE TEMP B-TREE", ignoreCase = true),
            )

            val auditRulePlan =
                explainQueryPlan(
                    sqliteDb,
                    BoundedMessageQueryDao.GET_AUDIT_MESSAGE_IDS_BY_WINNING_RULE_IDS_PAGE_SQL
                        .replace(":winningRuleIds", "'rule_1', 'rule_2'")
                        .replace(":afterMessageId", "''")
                        .replace(":limit", "200"),
                )
            assertTrue(
                "Winning rule audit query must use $AUDIT_RULE_INDEX_NAME:\n$auditRulePlan",
                auditRulePlan.contains(AUDIT_RULE_INDEX_NAME, ignoreCase = true),
            )
            assertFalse(
                "Winning rule audit query must not scan classification_audit_records:\n$auditRulePlan",
                auditRulePlan.contains("SCAN classification_audit_records", ignoreCase = true),
            )

            val passbookSenderPlan =
                explainQueryPlan(
                    sqliteDb,
                    BoundedMessageQueryDao.GET_PASSBOOK_SMS_BY_SENDER_ADDRESSES_PAGE_SQL
                        .replace(":senderAddresses", "'AX-HDFCBK-S', 'AX HDFCBK-S'")
                        .replace(":afterSmsId", "''")
                        .replace(":limit", "200"),
                )
            val passbookKeysetIndexName = "index_sms_message_meta_senderAddress_smsId"
            assertTrue(
                "Passbook sender query must use $PASSBOOK_SENDER_INDEX_NAME or $passbookKeysetIndexName:\n$passbookSenderPlan",
                passbookSenderPlan.contains(PASSBOOK_SENDER_INDEX_NAME, ignoreCase = true) ||
                    passbookSenderPlan.contains(passbookKeysetIndexName, ignoreCase = true),
            )
            assertFalse(
                "Passbook sender query must not scan sms_message_meta:\n$passbookSenderPlan",
                passbookSenderPlan.contains("SCAN sms_message_meta", ignoreCase = true),
            )
        }

    @Test
    fun `expandNormalizedSenderCandidates covers DLT variants, 140-series, personal numbers, and emails`() {
        val dltCandidates = ScopedInboxRepository.expandNormalizedSenderCandidates(setOf("AX-HDFCBK-S"))
        assertTrue("AX-HDFCBK-S" in dltCandidates)
        assertTrue("AX HDFCBK-S" in dltCandidates)
        assertTrue("AXHDFCBK-S" in dltCandidates)

        val promo140Candidates = ScopedInboxRepository.expandNormalizedSenderCandidates(setOf("1401234567"))
        assertTrue("1401234567" in promo140Candidates)
        assertTrue("+911401234567" in promo140Candidates)
        assertTrue("911401234567" in promo140Candidates)

        val personalCandidates = ScopedInboxRepository.expandNormalizedSenderCandidates(setOf("+919876543210"))
        assertTrue("+919876543210" in personalCandidates)
        assertTrue("9876543210" in personalCandidates)
        assertTrue("09876543210" in personalCandidates)
        assertTrue("919876543210" in personalCandidates)

        val emailCandidates = ScopedInboxRepository.expandNormalizedSenderCandidates(setOf("ALERTS@EXAMPLE.COM"))
        assertTrue("ALERTS@EXAMPLE.COM" in emailCandidates)
        assertTrue("alerts@example.com" in emailCandidates)
    }

    @Test
    fun `140-series candidate queries match both passbook and provider-backed rows across raw formats`() =
        runTest {
            val now = 1_796_500_000_000L
            val repo = ScopedInboxRepository(inMemoryDb, ioDispatcher = Dispatchers.Unconfined)
            repo.evaluateAndPersistBatch(
                messages =
                    listOf(
                        IncomingSms("sms:901", "1401234567", "Promo alert #1", now),
                        IncomingSms("sms:902", "+911401234567", "Promo alert #2", now + 1_000L),
                    ),
                nowEpochMs = now,
            )
            insertProviderBackedSms(inMemoryDb, 903L, "911401234567", "Provider promo #3", now + 2_000L)
            insertProviderBackedSms(inMemoryDb, 904L, "+91-140-123-4567", "Provider promo #4", now + 3_000L)

            val candidates = ScopedInboxRepository.expandNormalizedSenderCandidates(setOf("1401234567"))
            val dao = inMemoryDb.boundedMessageQueryDao()
            val passbookMatched = dao.getPassbookSmsBySenderAddressesPage(candidates, limit = 50).map { it.smsId }
            val providerMatched =
                dao
                    .getProviderBackedSmsByNormalizedAddressesPage(
                        candidates,
                        limit = 50,
                    ).map { it.meta.providerMessageId }

            assertEquals(listOf("sms:901", "sms:902"), passbookMatched)
            assertEquals(listOf(903L, 904L), providerMatched)
        }

    @Test
    @Suppress("LongMethod")
    fun `targeted sender move, rule delete, and folder edit avoid scanning unrelated rows and deduplicate across paths`() =
        runTest {
            val now = 1_795_000_000_000L
            val countingScam = CountingScamDetector()
            val repo =
                ScopedInboxRepository(
                    database = inMemoryDb,
                    ioDispatcher = Dispatchers.Unconfined,
                    scamDetector = countingScam,
                )

            // Seed 1,000 unrelated provider-backed messages + 100 unrelated passbook messages.
            val passbookUnrelated =
                (1..100).map { idx ->
                    IncomingSms(
                        messageId = "sms:pb-other-$idx",
                        sender = "AX-OTHER$idx-S",
                        body = "Routine status notification #$idx.",
                        timestampEpochMs = now - idx * 1_000L,
                    )
                }
            repo.evaluateAndPersistBatch(passbookUnrelated, nowEpochMs = now)

            val sqliteDb = inMemoryDb.openHelper.writableDatabase
            sqliteDb.beginTransaction()
            try {
                for (i in 1L..1_000L) {
                    val sender = "AX-NOISE${i % 50}-S"
                    val normalized = SenderAddressNormalizer.DEFAULT.normalize(sender)
                    val ts = now - i * 500L
                    sqliteDb.execSQL(
                        """
                        INSERT INTO `message_meta` (
                            `thread_id`, `address`, `normalized_address`, `protocol`, `provider_message_id`,
                            `storage_state`, `timestamp_millis`, `is_read`, `display_title`,
                            `preview_summary`, `attachment_count`, `mms_photo_count`,
                            `created_at_millis`, `updated_at_millis`
                        ) VALUES (?, ?, ?, 'SMS', ?, 'PROVIDER_BACKED', ?, 1, ?, 'Unrelated update', 0, 0, ?, ?)
                        """.trimIndent(),
                        arrayOf<Any>(i, sender, normalized, 10_000L + i, ts, sender, ts, ts),
                    )
                }
                sqliteDb.setTransactionSuccessful()
            } finally {
                sqliteDb.endTransaction()
            }

            // Seed 4 target messages across BOTH passbook and provider-backed tables (including overlapping sms:5001).
            val targetPassbook =
                listOf(
                    IncomingSms("sms:5001", "AX-TARGET-S", "Target newsletter #1", now + 1_000L),
                    IncomingSms("sms:5002", "ax target-s", "Target newsletter #2", now + 2_000L),
                )
            repo.evaluateAndPersistBatch(targetPassbook, nowEpochMs = now)
            insertProviderBackedSms(inMemoryDb, 5001L, "AX-TARGET-S", "Target newsletter #1", now + 1_000L)
            insertProviderBackedSms(inMemoryDb, 5003L, "AXTARGET-S", "Target newsletter #3", now + 3_000L)
            insertProviderBackedSms(inMemoryDb, 5004L, "AX-TARGET-S", "Target newsletter #4", now + 4_000L)

            val folder =
                CustomFolderEntity(
                    folderId = "folder_vip",
                    displayName = "VIP",
                    normalizedName = "vip",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            inMemoryDb.customFolderDao().upsertFolder(folder)

            // 1. Single-sender move must touch only the 4 target messages, never the 1,100 unrelated rows.
            countingScam.reset()
            val savedRule =
                repo.applyMoveDecision(
                    anchorSms = targetPassbook.first(),
                    targetCategory = SmsCategory.PROMOTIONS,
                    scope = RuleScope.ALL_NON_OTP,
                    customFolderName = "VIP",
                    nowEpochMs = now + 5_000L,
                )
            assertTrue(
                "Expected <= 6 scam evaluations for 4 target messages (got ${countingScam.totalCalls.get()})",
                countingScam.totalCalls.get() <= 6,
            )
            for (id in listOf("sms:5001", "sms:5002", "sms:5003", "sms:5004")) {
                assertEquals("VIP", inMemoryDb.classificationAuditDao().getByMessageId(id)?.customFolderName)
            }

            // 2. Rename custom folder combines targetNormalizedSenders + targetCustomFolderName:
            //    each canonical messageId must be evaluated strictly ONCE (deduplicated across paths).
            countingScam.reset()
            repo.renameCustomFolderAndRules(folder, "VIP Alerts", nowEpochMs = now + 6_000L)
            assertEquals(4, countingScam.totalCalls.get())
            assertTrue(countingScam.callsPerBody.values.all { it == 1 })
            for (id in listOf("sms:5001", "sms:5002", "sms:5003", "sms:5004")) {
                assertEquals("VIP Alerts", inMemoryDb.classificationAuditDao().getByMessageId(id)?.customFolderName)
            }

            // 3. Delete scoped rule combines targetNormalizedSenders + targetWinningRuleId:
            //    each canonical messageId must be evaluated strictly ONCE.
            countingScam.reset()
            repo.deleteScopedRule(savedRule!!.ruleId, nowEpochMs = now + 7_000L)
            assertEquals(4, countingScam.totalCalls.get())
            assertTrue(countingScam.callsPerBody.values.all { it == 1 })
            for (id in listOf("sms:5001", "sms:5002", "sms:5003", "sms:5004")) {
                assertEquals(null, inMemoryDb.classificationAuditDao().getByMessageId(id)?.customFolderName)
            }
        }

    private fun seedVersion36Database(
        context: Context,
        now: Long,
    ) {
        val pre37Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 36 }
        val v36Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(migrationDbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(36) {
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
                            pre37Migrations.forEach { it.migrate(db) }
                            val rows =
                                listOf(
                                    arrayOf<Any?>("sms:1", "PROMOTIONS", "Bills", "rule_all_1", now),
                                    arrayOf<Any?>("sms:2", "PROMOTIONS", "bills", "rule_sim_2", now + 1_000L),
                                    arrayOf<Any?>("sms:3", "PERSONAL", null, "default_rule", now + 2_000L),
                                )
                            for (row in rows) {
                                db.execSQL(
                                    """
                                    INSERT INTO `classification_audit_records` (
                                        `messageId`, `category`, `customFolderName`, `labelsCsv`,
                                        `transactionScore`, `promotionScore`, `confidence`, `traiSuffix`,
                                        `traiPriorWeight`, `winningRuleId`, `rulePackVersion`,
                                        `normalizedTemplateHash`, `phishingFlagged`, `passbookEligible`,
                                        `visibleInAllMessages`, `evaluatedAtEpochMs`
                                    ) VALUES (?, ?, ?, '', 0.1, 0.9, 0.9, 'S', 0.0, ?, 'v1', 'hash', 0, 0, 1, ?)
                                    """.trimIndent(),
                                    row,
                                )
                            }
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()
        FrameworkSQLiteOpenHelperFactory().create(v36Config).use { helper ->
            helper.writableDatabase.version
        }
    }

    private suspend fun seedLargeQueryPlanCorpus(baseTs: Long) {
        val sqliteDb = inMemoryDb.openHelper.writableDatabase
        sqliteDb.beginTransaction()
        try {
            for (i in 1L..200L) {
                val sender = if (i <= 5L) "AX-HDFCBK-S" else "AX-OTHER$i-S"
                val normalized = SenderAddressNormalizer.DEFAULT.normalize(sender)
                val ts = baseTs + i * 100L
                sqliteDb.execSQL(
                    """
                    INSERT INTO `message_meta` (
                        `thread_id`, `address`, `normalized_address`, `protocol`, `provider_message_id`,
                        `storage_state`, `timestamp_millis`, `is_read`, `display_title`,
                        `preview_summary`, `attachment_count`, `mms_photo_count`,
                        `created_at_millis`, `updated_at_millis`
                    ) VALUES (?, ?, ?, 'SMS', ?, 'PROVIDER_BACKED', ?, 1, ?, 'Body', 0, 0, ?, ?)
                    """.trimIndent(),
                    arrayOf<Any>(i, sender, normalized, i, ts, sender, ts, ts),
                )
                sqliteDb.execSQL(
                    """
                    INSERT INTO `sms_message_meta` (
                        `smsId`, `senderAddress`, `previewBody`, `timestampEpochMillis`,
                        `simSlot`, `category`, `createdAt`, `updatedAt`
                    ) VALUES (?, ?, 'Body', ?, 0, 'PERSONAL', ?, ?)
                    """.trimIndent(),
                    arrayOf<Any>("sms:$i", sender, ts, ts, ts),
                )
                sqliteDb.execSQL(
                    """
                    INSERT INTO `classification_audit_records` (
                        `messageId`, `category`, `customFolderName`, `labelsCsv`,
                        `transactionScore`, `promotionScore`, `confidence`, `traiSuffix`,
                        `traiPriorWeight`, `winningRuleId`, `rulePackVersion`,
                        `normalizedTemplateHash`, `phishingFlagged`, `passbookEligible`,
                        `visibleInAllMessages`, `evaluatedAtEpochMs`
                    ) VALUES (?, 'PERSONAL', ?, '', 0.1, 0.1, 0.9, 'S', 0.0, ?, 'v1', 'hash', 0, 0, 1, ?)
                    """.trimIndent(),
                    arrayOf<Any?>(
                        "sms:$i",
                        if (i <= 5L) "Invoices" else null,
                        if (i <= 5L) "rule_1" else "default",
                        ts,
                    ),
                )
            }
            sqliteDb.setTransactionSuccessful()
        } finally {
            sqliteDb.endTransaction()
        }
    }

    private suspend fun insertProviderBackedSms(
        db: PrivateSmsDatabase,
        providerId: Long,
        sender: String,
        body: String,
        timestampMillis: Long,
    ) {
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = sender,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = sender,
                    previewSummary = body.take(80),
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = sender,
                displayTitle = sender,
                searchableBody = body,
            ),
        )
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

    private class CountingScamDetector(
        private val delegate: ScamSignalBoundary = DeterministicScamDetector(),
    ) : ScamSignalBoundary {
        val totalCalls = AtomicInteger(0)
        val callsPerBody = ConcurrentHashMap<String, Int>()

        override fun evaluate(input: ScamEvaluationInput): ScamEvaluationResult {
            totalCalls.incrementAndGet()
            callsPerBody.merge(input.body, 1, Int::plus)
            return delegate.evaluate(input)
        }

        fun reset() {
            totalCalls.set(0)
            callsPerBody.clear()
        }
    }

    private companion object {
        const val MESSAGE_META_INDEX_NAME = "index_message_meta_storage_state_normalized_address_timestamp_millis"
        const val AUDIT_FOLDER_INDEX_NAME = "index_classification_audit_records_customFolderName_messageId"
        const val AUDIT_RULE_INDEX_NAME = "index_classification_audit_records_winningRuleId_messageId"
        const val PASSBOOK_SENDER_INDEX_NAME = "index_sms_message_meta_senderAddress_timestampEpochMillis"
    }
}
