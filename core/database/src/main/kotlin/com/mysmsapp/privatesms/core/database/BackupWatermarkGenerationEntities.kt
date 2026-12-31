package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Backup watermark category keys tracked in [BackupWatermarkGenerationEntity].
 *
 * Each category corresponds to a slice of [com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection]
 * so lightweight watermark checks can read only enabled categories in O(1) time.
 */
object BackupWatermarkCategory {
    const val RULES = "rules"
    const val CONVERSATION_METADATA = "conversation_metadata"
    const val REMINDERS = "reminders"
    const val FINANCE = "finance"
    const val VAULT_TRASH = "vault_trash"
    const val APP_METADATA = "app_metadata"

    val ALL: List<String> =
        listOf(
            APP_METADATA,
            CONVERSATION_METADATA,
            FINANCE,
            REMINDERS,
            RULES,
            VAULT_TRASH,
        )
}

@Entity(tableName = BackupWatermarkTriggerSchema.TABLE_NAME)
data class BackupWatermarkGenerationEntity(
    @PrimaryKey
    @ColumnInfo(name = "category")
    val category: String,
    @ColumnInfo(name = "generation")
    val generation: Long,
)

@Dao
interface BackupWatermarkGenerationDao {
    @Query(
        "SELECT * FROM backup_watermark_generations " +
            "WHERE category IN (:categories) " +
            "ORDER BY category ASC",
    )
    suspend fun getGenerationsForCategories(categories: List<String>): List<BackupWatermarkGenerationEntity>

    @Query("SELECT * FROM backup_watermark_generations ORDER BY category ASC")
    suspend fun getAllGenerations(): List<BackupWatermarkGenerationEntity>

    @Query("SELECT generation FROM backup_watermark_generations WHERE category = :category")
    suspend fun getGeneration(category: String): Long?
}

/**
 * SQLite DDL and trigger installation helpers for `backup_watermark_generations`.
 *
 * Uses standard SQLite `INSERT OR IGNORE` + `UPDATE` statements inside `AFTER INSERT`,
 * `AFTER UPDATE`, and `AFTER DELETE` triggers so triggers work identically across
 * SQLCipher, Android API 26+ SQLite, and Robolectric, and self-heal if `clearAllTables()`
 * removes seeded rows.
 */
object BackupWatermarkTriggerSchema {
    const val TABLE_NAME = "backup_watermark_generations"

    private val TRIGGER_EVENTS: List<Pair<String, String>> =
        listOf(
            "ins" to "AFTER INSERT",
            "upd" to "AFTER UPDATE",
            "del" to "AFTER DELETE",
        )

    /**
     * Authoritative mapping from every backed-up Room table hashed by
     * `StreamingBackupWatermarkHasher.hashRoomDatasets` to its watermark category.
     */
    val TABLE_TO_CATEGORY: Map<String, String> =
        linkedMapOf(
            // rules (BackupContentSelection.includeRules)
            "scoped_move_rules" to BackupWatermarkCategory.RULES,
            "block_rules" to BackupWatermarkCategory.RULES,
            "keyword_sorting_rules" to BackupWatermarkCategory.RULES,
            "custom_folders" to BackupWatermarkCategory.RULES,
            "trusted_senders" to BackupWatermarkCategory.RULES,
            "trai_1909_reports" to BackupWatermarkCategory.RULES,
            // conversation_metadata (always included)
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
            // reminders (BackupContentSelection.includeReminders)
            "reminders" to BackupWatermarkCategory.REMINDERS,
            "reminder_schedules" to BackupWatermarkCategory.REMINDERS,
            "reminder_payments" to BackupWatermarkCategory.REMINDERS,
            // finance (BackupContentSelection.includeFinance)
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
            // vault_trash (always included; fires even when vault UI is locked)
            "message_meta" to BackupWatermarkCategory.VAULT_TRASH,
            "archived_sms_envelope" to BackupWatermarkCategory.VAULT_TRASH,
            "archived_mms_pdu" to BackupWatermarkCategory.VAULT_TRASH,
            "archived_mms_addr" to BackupWatermarkCategory.VAULT_TRASH,
            "archived_mms_part" to BackupWatermarkCategory.VAULT_TRASH,
            "vaulted_thread_rule" to BackupWatermarkCategory.VAULT_TRASH,
            "suppression_tombstone" to BackupWatermarkCategory.VAULT_TRASH,
            // app_metadata (always included: thread customizations, settings, Passbook metadata)
            "app_metadata" to BackupWatermarkCategory.APP_METADATA,
        )

    fun triggerName(
        eventCode: String,
        tableName: String,
    ): String = "trg_bwm_${eventCode}_$tableName"

    fun expectedTriggerNames(): Set<String> =
        buildSet(TABLE_TO_CATEGORY.size * TRIGGER_EVENTS.size) {
            for (tableName in TABLE_TO_CATEGORY.keys) {
                for ((eventCode, _) in TRIGGER_EVENTS) {
                    add(triggerName(eventCode, tableName))
                }
            }
        }

    fun createTable(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `$TABLE_NAME` (
                `category` TEXT NOT NULL,
                `generation` INTEGER NOT NULL,
                PRIMARY KEY(`category`)
            )
            """.trimIndent(),
        )
    }

    fun seedCategories(db: SupportSQLiteDatabase) {
        for (category in BackupWatermarkCategory.ALL) {
            db.execSQL(
                "INSERT OR IGNORE INTO `$TABLE_NAME` (`category`, `generation`) VALUES ('$category', 0)",
            )
        }
    }

    fun installTriggers(db: SupportSQLiteDatabase) {
        for ((tableName, category) in TABLE_TO_CATEGORY) {
            for ((eventCode, eventSql) in TRIGGER_EVENTS) {
                val trgName = triggerName(eventCode, tableName)
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `$trgName`
                    $eventSql ON `$tableName`
                    BEGIN
                        UPDATE `$TABLE_NAME`
                        SET `generation` = `generation` + 1
                        WHERE `category` = '$category';
                        INSERT INTO `$TABLE_NAME` (`category`, `generation`)
                        SELECT '$category', 1
                        WHERE (SELECT changes()) = 0;
                    END
                    """.trimIndent(),
                )
            }
        }
    }

    fun createTableSeedAndInstallTriggers(db: SupportSQLiteDatabase) {
        createTable(db)
        seedCategories(db)
        installTriggers(db)
    }

    fun seedAndInstallTriggers(db: SupportSQLiteDatabase) {
        seedCategories(db)
        installTriggers(db)
    }
}

/**
 * Room [RoomDatabase.Callback] that seeds initial watermark category rows and installs
 * all mutation-tracking triggers on fresh database creation.
 */
class BackupWatermarkTriggerCallback : RoomDatabase.Callback() {
    override fun onCreate(db: SupportSQLiteDatabase) {
        super.onCreate(db)
        BackupWatermarkTriggerSchema.seedAndInstallTriggers(db)
    }
}
