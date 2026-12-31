package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Telephony
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.BackupWatermarkCategory
import com.mysmsapp.privatesms.core.database.BackupWatermarkTriggerSchema
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.StreamingBackupWatermarkHasher
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupLightweightSupport
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.security.MessageDigest
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1129RoomWatermarkTriggersTest {
    private lateinit var application: Application
    private lateinit var smsProvider: StubTelephonyProvider
    private lateinit var mmsProvider: StubTelephonyProvider
    private val recordedQueries = Collections.synchronizedList(mutableListOf<String>())
    private var recordingQueries: Boolean = false
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        smsProvider = StubTelephonyProvider()
        mmsProvider = StubTelephonyProvider()
        ShadowContentResolver.registerProviderInternal(Telephony.Sms.CONTENT_URI.authority!!, smsProvider)
        ShadowContentResolver.registerProviderInternal(Telephony.Mms.CONTENT_URI.authority!!, mmsProvider)
        database = buildTrackedInMemoryDatabase()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun triggerCompleteness_coversEveryRoomTableHashedByHashRoomDatasets() {
        assertEquals(
            "BackupWatermarkTriggerSchema.TABLE_TO_CATEGORY must match all backed-up Room tables",
            EXPECTED_TABLE_CATEGORIES,
            BackupWatermarkTriggerSchema.TABLE_TO_CATEGORY,
        )

        val sqliteDb = database.openHelper.readableDatabase
        val existingTables = queryTableNames(sqliteDb)
        val triggersByName = queryTriggersByName(sqliteDb)

        for ((tableName, category) in EXPECTED_TABLE_CATEGORIES) {
            assertTrue("Table $tableName must exist in PrivateSmsDatabase", tableName in existingTables)
            for ((eventCode, eventSql) in listOf("ins" to "AFTER INSERT", "upd" to "AFTER UPDATE", "del" to "AFTER DELETE")) {
                val trgName = BackupWatermarkTriggerSchema.triggerName(eventCode, tableName)
                val trgSql = triggersByName[trgName]
                assertNotNull("Missing trigger $trgName for $tableName", trgSql)
                assertTrue(
                    "Trigger $trgName must be $eventSql on $tableName",
                    trgSql!!.contains(eventSql, ignoreCase = true) && trgSql.contains(tableName),
                )
                assertTrue(
                    "Trigger $trgName must update category '$category'",
                    trgSql.contains("'$category'"),
                )
            }
        }
    }

    private fun queryTableNames(sqliteDb: androidx.sqlite.db.SupportSQLiteDatabase): Set<String> =
        buildSet {
            sqliteDb.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
                while (cursor.moveToNext()) {
                    add(cursor.getString(0))
                }
            }
        }

    private fun queryTriggersByName(sqliteDb: androidx.sqlite.db.SupportSQLiteDatabase): Map<String, String> =
        buildMap {
            sqliteDb.query("SELECT name, sql FROM sqlite_master WHERE type = 'trigger'").use { cursor ->
                while (cursor.moveToNext()) {
                    put(cursor.getString(0), cursor.getString(1).orEmpty())
                }
            }
        }

    @Test
    fun computeLightweightChangeWatermark_performsZeroFullTableScansAndZeroHiddenMessageMetasPageCalls() =
        runBlocking {
            val baseMs = 1_740_000_000_000L
            smsProvider.rows.add(1L to baseMs)
            seedBulkRoomRows(
                BulkRoomSeedSpec(
                    baseMs = baseMs,
                    transactionCount = 25,
                    ruleCount = 15,
                    reminderCount = 10,
                    vaultSmsCount = 10,
                ),
            )

            val dataSource = StreamingDeviceBackupDataSource(application, database, null, null, baseMs)
            val queries =
                captureSqlQueries {
                    val watermark = dataSource.computeLightweightChangeWatermark(BackupContentSelection())
                    assertNotNull(watermark)
                }

            val generationQueries = queries.filter { it.contains(BackupWatermarkTriggerSchema.TABLE_NAME, ignoreCase = true) }
            assertEquals(
                "Expected exactly 1 indexed query against backup_watermark_generations, got: $generationQueries",
                1,
                generationQueries.size,
            )

            val forbiddenTables =
                BackupWatermarkTriggerSchema.TABLE_TO_CATEGORY.keys - "app_metadata"
            val scannedForbidden =
                queries.filter { sql ->
                    forbiddenTables.any { table ->
                        Regex("\\b${Regex.escape(table)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(sql)
                    }
                }
            assertTrue(
                "computeLightweightChangeWatermark must execute zero queries against backed-up Room tables " +
                    "(including zero getHiddenMessageMetasPage calls on message_meta), but executed: $scannedForbidden",
                scannedForbidden.isEmpty(),
            )
        }

    @Test
    fun fallbackHashRoomDatasets_cachesHiddenMetasWithinSingleInvocationSoMessageMetaIsNotPaginatedTwice() =
        runBlocking {
            val baseMs = 1_741_000_000_000L
            seedSingleVaultSms(baseMs)

            val dataSource = StreamingDeviceBackupDataSource(application, database, null, null, baseMs)
            val json =
                Json {
                    ignoreUnknownKeys = true
                    encodeDefaults = true
                }
            val queries =
                captureSqlQueries {
                    val digest = MessageDigest.getInstance("SHA-256")
                    StreamingBackupWatermarkHasher.hashRoomDatasets(
                        digest = digest,
                        dataSource = dataSource,
                        json = json,
                        nowEpochMs = baseMs,
                        contentSelection = BackupContentSelection(),
                        openBinaryAttachments = false,
                        includeThreadAddressLookup = false,
                    )
                }

            val hiddenMetaPageQueries =
                queries.filter { sql ->
                    sql.contains("FROM message_meta", ignoreCase = true) &&
                        sql.contains("storage_state", ignoreCase = true) &&
                        sql.contains("LIMIT", ignoreCase = true)
                }
            assertEquals(
                "Fallback hashRoomDatasets must paginate hidden message_meta once (shared across SMS and MMS), " +
                    "not twice; observed queries: $hiddenMetaPageQueries",
                1,
                hiddenMetaPageQueries.size,
            )
        }

    private suspend fun seedSingleVaultSms(baseMs: Long) {
        val metaId =
            database.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 77L,
                    address = "+15550077",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 777L,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = baseMs,
                    isRead = true,
                    displayTitle = "Vaulted",
                    previewSummary = "Secret",
                    createdAtMillis = baseMs,
                    updatedAtMillis = baseMs,
                ),
            )
        database.vaultTrashDao().upsertArchivedSms(
            ArchivedSmsEnvelopeEntity(
                messageMetaId = metaId,
                originalProviderId = 777L,
                originalThreadId = 77L,
                address = "+15550077",
                body = "Secret body",
                dateMillis = baseMs,
                dateSentMillis = baseMs,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                read = true,
                seen = true,
                status = -1,
                subject = null,
                serviceCenter = null,
                protocolId = null,
                replyPathPresent = false,
                locked = false,
                subId = 1,
                errorCode = 0,
                creator = null,
                person = null,
            ),
        )
    }

    @Test
    fun versionPrefixBump_v4DiffersFromLegacyV3PrefixForFailOpenUpgrade() =
        runBlocking {
            assertEquals("lightweight-watermark-v4", StreamingDeviceBackupLightweightSupport.LIGHTWEIGHT_WATERMARK_VERSION)
            val baseMs = 1_742_000_000_000L
            smsProvider.rows.add(1L to baseMs)
            val dataSource = StreamingDeviceBackupDataSource(application, database, null, null, baseMs)
            val v4Hash = requireNotNull(dataSource.computeLightweightChangeWatermark(BackupContentSelection()))
            // Legacy v3 watermark hashed "lightweight-watermark-v3", so v4 fails open for one scheduled backup
            val syntheticLegacyV3 =
                MessageDigest
                    .getInstance("SHA-256")
                    .digest("lightweight-watermark-v3".toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
            assertNotEquals(syntheticLegacyV3, v4Hash)
        }

    @Test
    fun customSmsParserRuleMutations_changeLightweightWatermarkOnlyWhenFinanceIncluded() =
        runBlocking {
            val baseMs = 1_743_000_000_000L
            smsProvider.rows.add(1L to baseMs)
            val dataSource = StreamingDeviceBackupDataSource(application, database, null, null, baseMs)
            val withFinance = BackupContentSelection(includeFinance = true)
            val withoutFinance = BackupContentSelection(includeFinance = false)

            val financeBefore = requireNotNull(dataSource.computeLightweightChangeWatermark(withFinance))
            val nonFinanceBefore = requireNotNull(dataSource.computeLightweightChangeWatermark(withoutFinance))

            val rule =
                CustomSmsParserRuleEntity(
                    ruleId = "custom_rule_wm_1",
                    senderPattern = "COOPBK*",
                    senderMatchMode = "WILDCARD_GLOB",
                    debitKeywordsJson = "[\"debited\"]",
                    creditKeywordsJson = "[\"credited\"]",
                    customCurrencyTokensJson = "[\"INR\"]",
                    amountTokenIndex = null,
                    accountKind = "BANK_ACCOUNT",
                    enabled = true,
                    createdAtEpochMillis = baseMs,
                    updatedAtEpochMillis = baseMs,
                )
            database.customSmsParserRuleDao().upsert(rule)
            val financeAfterInsert = requireNotNull(dataSource.computeLightweightChangeWatermark(withFinance))
            val nonFinanceAfterInsert = requireNotNull(dataSource.computeLightweightChangeWatermark(withoutFinance))
            assertNotEquals("INSERT on custom_sms_parser_rules must advance finance watermark", financeBefore, financeAfterInsert)
            assertEquals("INSERT must not change watermark when includeFinance=false", nonFinanceBefore, nonFinanceAfterInsert)

            database.customSmsParserRuleDao().setEnabled("custom_rule_wm_1", enabled = false, updatedAtEpochMillis = baseMs + 1_000L)
            val financeAfterUpdate = requireNotNull(dataSource.computeLightweightChangeWatermark(withFinance))
            val nonFinanceAfterUpdate = requireNotNull(dataSource.computeLightweightChangeWatermark(withoutFinance))
            assertNotEquals("UPDATE on custom_sms_parser_rules must advance finance watermark", financeAfterInsert, financeAfterUpdate)
            assertEquals("UPDATE must not change watermark when includeFinance=false", nonFinanceBefore, nonFinanceAfterUpdate)

            database.customSmsParserRuleDao().deleteById("custom_rule_wm_1")
            val financeAfterDelete = requireNotNull(dataSource.computeLightweightChangeWatermark(withFinance))
            val nonFinanceAfterDelete = requireNotNull(dataSource.computeLightweightChangeWatermark(withoutFinance))
            assertNotEquals("DELETE on custom_sms_parser_rules must advance finance watermark", financeAfterUpdate, financeAfterDelete)
            assertEquals("DELETE must not change watermark when includeFinance=false", nonFinanceBefore, nonFinanceAfterDelete)
        }

    @Test
    fun benchmark_lightweightWatermarkScalesO1FromSmallToTenThousandPlusRoomRows() =
        runBlocking {
            val baseMs = 1_745_000_000_000L
            smsProvider.rows.add(1L to baseMs)

            seedBulkRoomRows(BulkRoomSeedSpec(baseMs, transactionCount = 10, ruleCount = 10, reminderCount = 10, vaultSmsCount = 10))
            val smallMeasurement = measureLightweightWatermark(baseMs, warmUp = true)

            seedBulkRoomRows(
                BulkRoomSeedSpec(
                    baseMs = baseMs + 100_000L,
                    transactionCount = 5_000,
                    ruleCount = 2_000,
                    reminderCount = 1_500,
                    vaultSmsCount = 2_000,
                    idOffset = 1_000,
                ),
            )
            val largeMeasurement = measureLightweightWatermark(baseMs + 100_000L, warmUp = false)
            val legacyMeasurement = measureLegacyFullRoomHash(baseMs + 100_000L)

            println(
                "BENCHMARK[WaveN1129RoomWatermark] " +
                    "smallRows=40 smallQueries=${smallMeasurement.queryCount} smallMs=${"%.2f".format(smallMeasurement.elapsedMs)} | " +
                    "largeRows=10540 largeQueries=${largeMeasurement.queryCount} largeMs=${"%.2f".format(largeMeasurement.elapsedMs)} | " +
                    "legacyFullScanQueries=${legacyMeasurement.queryCount} legacyFullScanMs=${"%.2f".format(legacyMeasurement.elapsedMs)}",
            )

            assertNotEquals("Seeding 10,500+ rows must advance watermark", smallMeasurement.hash, largeMeasurement.hash)
            assertEquals(
                "O(1) scaling: query count at 10,500+ rows must equal query count at 40 rows",
                smallMeasurement.queryCount,
                largeMeasurement.queryCount,
            )
            assertTrue(
                "Lightweight watermark (${largeMeasurement.elapsedMs} ms) must be faster than legacy scan (${legacyMeasurement.elapsedMs} ms)",
                largeMeasurement.elapsedMs < legacyMeasurement.elapsedMs,
            )
            assertTrue(
                "Lightweight query count (${largeMeasurement.queryCount}) must be smaller than legacy scan (${legacyMeasurement.queryCount})",
                largeMeasurement.queryCount < legacyMeasurement.queryCount,
            )
        }

    private suspend fun measureLightweightWatermark(
        nowMs: Long,
        warmUp: Boolean,
    ): WatermarkMeasurement {
        val source = StreamingDeviceBackupDataSource(application, database, null, null, nowMs)
        if (warmUp) {
            source.computeLightweightChangeWatermark(BackupContentSelection())
        }
        val queries = captureSqlQueries { source.computeLightweightChangeWatermark(BackupContentSelection()) }
        val startNs = System.nanoTime()
        val hash = requireNotNull(source.computeLightweightChangeWatermark(BackupContentSelection()))
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        return WatermarkMeasurement(hash = hash, queryCount = queries.size, elapsedMs = elapsedMs)
    }

    private suspend fun measureLegacyFullRoomHash(nowMs: Long): WatermarkMeasurement {
        val source = StreamingDeviceBackupDataSource(application, database, null, null, nowMs)
        val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
        val startNs = System.nanoTime()
        val queries =
            captureSqlQueries {
                val digest = MessageDigest.getInstance("SHA-256")
                StreamingBackupWatermarkHasher.hashRoomDatasets(
                    digest = digest,
                    dataSource = source,
                    json = json,
                    nowEpochMs = nowMs,
                    contentSelection = BackupContentSelection(),
                    openBinaryAttachments = false,
                    includeThreadAddressLookup = false,
                )
            }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        return WatermarkMeasurement(hash = "", queryCount = queries.size, elapsedMs = elapsedMs)
    }

    private fun buildTrackedInMemoryDatabase(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .setQueryCallback(
                RoomDatabase.QueryCallback { sqlQuery, _ ->
                    if (recordingQueries) {
                        recordedQueries.add(sqlQuery)
                    }
                },
                Runnable::run,
            ).build()

    private suspend fun captureSqlQueries(block: suspend () -> Unit): List<String> {
        recordedQueries.clear()
        recordingQueries = true
        return try {
            block()
            recordedQueries.toList()
        } finally {
            recordingQueries = false
        }
    }

    private fun seedBulkRoomRows(spec: BulkRoomSeedSpec) {
        val db = database.openHelper.writableDatabase
        db.beginTransaction()
        try {
            seedBulkTransactions(db, spec)
            seedBulkRulesAndReminders(db, spec)
            seedBulkVaultSms(db, spec)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun seedBulkTransactions(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        spec: BulkRoomSeedSpec,
    ) {
        val smsStmt =
            db.compileStatement(
                "INSERT OR REPLACE INTO `sms_message_meta` (" +
                    "`smsId`, `senderAddress`, `previewBody`, `timestampEpochMillis`, " +
                    "`simSlot`, `category`, `createdAt`, `updatedAt`" +
                    ") VALUES (?, 'AD-BANK-T', 'Spent INR 100', ?, 0, 'TRANSACTIONS', ?, ?)",
            )
        val txnStmt =
            db.compileStatement(
                "INSERT OR REPLACE INTO `financial_transactions` (" +
                    "`id`, `sourceSmsId`, `accountId`, `institution`, `accountKind`, `last4`, `state`, `mandateStatus`, " +
                    "`merchantRaw`, `merchantNormalized`, `merchantDisplayName`, `amountPaise`, `occurredAtEpochMillis`, " +
                    "`paymentRail`, `direction`, `confidence`, `userOverridden`, `createdAt`, `updatedAt`, `currencyCode`" +
                    ") VALUES (?, ?, 'acct_1', 'Bank', 'BANK_ACCOUNT', '1234', 'POSTED_EXPENSE', 'NONE', " +
                    "'MERCHANT', 'merchant', 'Merchant', 10000, ?, 'UPI', 'DEBIT', 0.95, 0, ?, ?, 'INR')",
            )
        for (i in 1..spec.transactionCount) {
            val idx = spec.idOffset + i
            val ts = spec.baseMs + idx
            val smsId = "sms:bulk_$idx"
            smsStmt.clearBindings()
            smsStmt.bindString(1, smsId)
            smsStmt.bindLong(2, ts)
            smsStmt.bindLong(3, ts)
            smsStmt.bindLong(4, ts)
            smsStmt.executeInsert()

            txnStmt.clearBindings()
            txnStmt.bindString(1, "txn_bulk_$idx")
            txnStmt.bindString(2, smsId)
            txnStmt.bindLong(3, ts)
            txnStmt.bindLong(4, ts)
            txnStmt.bindLong(5, ts)
            txnStmt.executeInsert()
        }
    }

    private fun seedBulkRulesAndReminders(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        spec: BulkRoomSeedSpec,
    ) {
        val ruleStmt =
            db.compileStatement(
                "INSERT OR REPLACE INTO `scoped_move_rules` (" +
                    "`ruleId`, `normalizedSender`, `displaySender`, `scope`, `targetCategory`, " +
                    "`normalizedTemplateHash`, `scopedCompositeKey`, `intentLabelsCsv`, `createdAtEpochMs`, `updatedAtEpochMs`" +
                    ") VALUES (?, ?, ?, 'SENDER_ALL', 'FINANCE', '', ?, '', ?, ?)",
            )
        for (i in 1..spec.ruleCount) {
            val idx = spec.idOffset + i
            val sender = "+1555$idx"
            ruleStmt.clearBindings()
            ruleStmt.bindString(1, "rule_bulk_$idx")
            ruleStmt.bindString(2, sender)
            ruleStmt.bindString(3, sender)
            ruleStmt.bindString(4, "$sender|SENDER_ALL")
            ruleStmt.bindLong(5, spec.baseMs)
            ruleStmt.bindLong(6, spec.baseMs + idx)
            ruleStmt.executeInsert()
        }

        val remStmt =
            db.compileStatement(
                "INSERT OR REPLACE INTO `reminders` (" +
                    "`reminder_id`, `reminder_type`, `title`, `event_epoch_millis`, `status`, " +
                    "`created_at_epoch_millis`, `updated_at_epoch_millis`" +
                    ") VALUES (?, 'BILL', 'Pay Bill', ?, 'ACTIVE', ?, ?)",
            )
        for (i in 1..spec.reminderCount) {
            val idx = spec.idOffset + i
            remStmt.clearBindings()
            remStmt.bindString(1, "rem_bulk_$idx")
            remStmt.bindLong(2, spec.baseMs + idx)
            remStmt.bindLong(3, spec.baseMs)
            remStmt.bindLong(4, spec.baseMs + idx)
            remStmt.executeInsert()
        }
    }

    private fun seedBulkVaultSms(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        spec: BulkRoomSeedSpec,
    ) {
        val metaStmt =
            db.compileStatement(
                "INSERT INTO `message_meta` (" +
                    "`thread_id`, `address`, `protocol`, `provider_message_id`, `storage_state`, " +
                    "`timestamp_millis`, `is_read`, `display_title`, `preview_summary`, `attachment_count`, " +
                    "`mms_photo_count`, `created_at_millis`, `updated_at_millis`" +
                    ") VALUES (42, '+15550042', 'SMS', ?, 'VAULT_OWNED', ?, 1, 'Vault', 'Hidden', 0, 0, ?, ?)",
            )
        val envStmt =
            db.compileStatement(
                "INSERT OR REPLACE INTO `archived_sms_envelope` (" +
                    "`message_meta_id`, `original_provider_id`, `original_thread_id`, `address`, `body`, " +
                    "`date_millis`, `date_sent_millis`, `sms_type`, `read`, `seen`, `status`, " +
                    "`reply_path_present`, `locked`, `sub_id`, `error_code`" +
                    ") VALUES (?, ?, 42, '+15550042', 'Secret', ?, ?, 1, 1, 1, -1, 0, 0, 1, 0)",
            )
        for (i in 1..spec.vaultSmsCount) {
            val idx = spec.idOffset + i
            val ts = spec.baseMs + idx
            metaStmt.clearBindings()
            metaStmt.bindLong(1, idx.toLong())
            metaStmt.bindLong(2, ts)
            metaStmt.bindLong(3, ts)
            metaStmt.bindLong(4, ts)
            val metaId = metaStmt.executeInsert()

            envStmt.clearBindings()
            envStmt.bindLong(1, metaId)
            envStmt.bindLong(2, idx.toLong())
            envStmt.bindLong(3, ts)
            envStmt.bindLong(4, ts)
            envStmt.executeInsert()
        }
    }

    private companion object {
        val EXPECTED_TABLE_CATEGORIES: Map<String, String> =
            mapOf(
                "scoped_move_rules" to BackupWatermarkCategory.RULES,
                "block_rules" to BackupWatermarkCategory.RULES,
                "keyword_sorting_rules" to BackupWatermarkCategory.RULES,
                "custom_folders" to BackupWatermarkCategory.RULES,
                "trusted_senders" to BackupWatermarkCategory.RULES,
                "trai_1909_reports" to BackupWatermarkCategory.RULES,
                "starred_messages" to BackupWatermarkCategory.CONVERSATION_METADATA,
                "pinned_messages" to BackupWatermarkCategory.CONVERSATION_METADATA,
                "single_message_overrides" to BackupWatermarkCategory.CONVERSATION_METADATA,
                "thread_triage_state" to BackupWatermarkCategory.CONVERSATION_METADATA,
                "conversation_notification_preferences" to BackupWatermarkCategory.CONVERSATION_METADATA,
                "thread_auto_delete_timers" to BackupWatermarkCategory.CONVERSATION_METADATA,
                "scheduled_messages" to BackupWatermarkCategory.CONVERSATION_METADATA,
                "scheduled_message_parts" to BackupWatermarkCategory.CONVERSATION_METADATA,
                "scheduled_message_attachments" to BackupWatermarkCategory.CONVERSATION_METADATA,
                "extracted_offers" to BackupWatermarkCategory.CONVERSATION_METADATA,
                "reminders" to BackupWatermarkCategory.REMINDERS,
                "reminder_schedules" to BackupWatermarkCategory.REMINDERS,
                "reminder_payments" to BackupWatermarkCategory.REMINDERS,
                "financial_accounts" to BackupWatermarkCategory.FINANCE,
                "financial_transactions" to BackupWatermarkCategory.FINANCE,
                "user_transaction_overrides" to BackupWatermarkCategory.FINANCE,
                "passbook_category_overrides" to BackupWatermarkCategory.FINANCE,
                "passbook_monthly_budgets" to BackupWatermarkCategory.FINANCE,
                "passbook_recurring_commitments" to BackupWatermarkCategory.FINANCE,
                "passbook_manual_recurring_templates" to BackupWatermarkCategory.FINANCE,
                "passbook_manual_recurring_occurrences" to BackupWatermarkCategory.FINANCE,
                "passbook_savings_goals" to BackupWatermarkCategory.FINANCE,
                "passbook_savings_goal_links" to BackupWatermarkCategory.FINANCE,
                "passbook_savings_goal_contributions" to BackupWatermarkCategory.FINANCE,
                "passbook_iou_entries" to BackupWatermarkCategory.FINANCE,
                "passbook_iou_settlement_links" to BackupWatermarkCategory.FINANCE,
                "passbook_manual_accounts" to BackupWatermarkCategory.FINANCE,
                "passbook_net_worth_snapshots" to BackupWatermarkCategory.FINANCE,
                "imported_statement_batches" to BackupWatermarkCategory.FINANCE,
                "imported_financial_transactions" to BackupWatermarkCategory.FINANCE,
                "passbook_receipt_attachments" to BackupWatermarkCategory.FINANCE,
                "smart_reminders" to BackupWatermarkCategory.FINANCE,
                "custom_sms_parser_rules" to BackupWatermarkCategory.FINANCE,
                "message_meta" to BackupWatermarkCategory.VAULT_TRASH,
                "archived_sms_envelope" to BackupWatermarkCategory.VAULT_TRASH,
                "archived_mms_pdu" to BackupWatermarkCategory.VAULT_TRASH,
                "archived_mms_addr" to BackupWatermarkCategory.VAULT_TRASH,
                "archived_mms_part" to BackupWatermarkCategory.VAULT_TRASH,
                "vaulted_thread_rule" to BackupWatermarkCategory.VAULT_TRASH,
                "suppression_tombstone" to BackupWatermarkCategory.VAULT_TRASH,
                "app_metadata" to BackupWatermarkCategory.APP_METADATA,
            )
    }
}

private data class BulkRoomSeedSpec(
    val baseMs: Long,
    val transactionCount: Int,
    val ruleCount: Int,
    val reminderCount: Int,
    val vaultSmsCount: Int,
    val idOffset: Int = 0,
)

private data class WatermarkMeasurement(
    val hash: String,
    val queryCount: Int,
    val elapsedMs: Double,
)

private class StubTelephonyProvider : ContentProvider() {
    val rows = mutableListOf<Pair<Long, Long>>()

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        queryArgs: Bundle?,
        cancellationSignal: CancellationSignal?,
    ): Cursor {
        val limit = queryArgs?.getInt(ContentResolver.QUERY_ARG_LIMIT, Int.MAX_VALUE) ?: Int.MAX_VALUE
        val sortCol = queryArgs?.getStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS)?.firstOrNull()
        return buildCursor(projection, sortCol, limit)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val sortCol = sortOrder?.substringBefore(" ")?.trim()
        val limit = if (sortOrder?.contains("LIMIT 1", ignoreCase = true) == true) 1 else Int.MAX_VALUE
        return buildCursor(projection, sortCol, limit)
    }

    private fun buildCursor(
        projection: Array<out String>?,
        sortCol: String?,
        limit: Int,
    ): Cursor {
        val cols = projection?.toList() ?: listOf(Telephony.Sms._ID, Telephony.Sms.DATE)
        val ordered =
            when (sortCol) {
                Telephony.Sms._ID -> rows.sortedByDescending { it.first }
                Telephony.Sms.DATE -> rows.sortedByDescending { it.second }
                else -> rows
            }.take(limit)
        val cursor = MatrixCursor(cols.toTypedArray())
        for ((id, date) in ordered) {
            val values: Array<Any?> =
                cols
                    .map { col ->
                        when (col) {
                            Telephony.Sms._ID -> id
                            Telephony.Sms.DATE, Telephony.Sms.DATE_SENT -> date
                            else -> null
                        }
                    }.toTypedArray()
            cursor.addRow(values)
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
