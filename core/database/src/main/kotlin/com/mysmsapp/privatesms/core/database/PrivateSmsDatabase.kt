package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import android.os.UserManager
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.mysmsapp.privatesms.core.logging.DiagnosticLogger
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.KeystoreDatabaseKeyManager
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.SqlCipherPassphraseManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Entity(
    tableName = "app_metadata",
    indices = [Index(value = ["updated_at_epoch_millis"])],
)
data class AppMetadataEntity(
    @PrimaryKey
    @ColumnInfo(name = "metadata_key")
    val metadataKey: String,
    @ColumnInfo(name = "metadata_value")
    val metadataValue: String,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

@Dao
interface AppMetadataDao {
    @Query("SELECT * FROM app_metadata WHERE metadata_key = :key LIMIT 1")
    fun observeByKey(key: String): Flow<AppMetadataEntity?>

    @Query("SELECT * FROM app_metadata WHERE metadata_key = :key LIMIT 1")
    suspend fun getByKey(key: String): AppMetadataEntity?

    @Upsert
    suspend fun upsert(entity: AppMetadataEntity)
}

/**
 * Explicit Room migration registry.
 * Per SPEC.md Section 6: NEVER call fallbackToDestructiveMigration — user data must always survive upgrades.
 */
object DatabaseMigrations {
    const val DATABASE_NAME = "privatesms_encrypted.db"
    const val ALLOW_DESTRUCTIVE_MIGRATION = false

    /**
     * Non-destructive migration from v1 (`app_metadata` and optional legacy `message_meta`)
     * to consolidated v2 (scoped inbox rules, classification audit, multi-state Passbook +
     * Smart Reminders, and SQLCipher Vault/Trash archive, tombstone, and FTS4 tables).
     */
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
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
                "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` ON `app_metadata` (`updated_at_epoch_millis`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `scoped_move_rules` (
                    `ruleId` TEXT NOT NULL,
                    `normalizedSender` TEXT NOT NULL,
                    `displaySender` TEXT NOT NULL,
                    `scope` TEXT NOT NULL,
                    `targetCategory` TEXT NOT NULL,
                    `customFolderName` TEXT,
                    `normalizedTemplateHash` TEXT NOT NULL,
                    `scopedCompositeKey` TEXT NOT NULL,
                    `intentLabelsCsv` TEXT NOT NULL,
                    `createdAtEpochMs` INTEGER NOT NULL,
                    `updatedAtEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`ruleId`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_scoped_move_rules_normalizedSender` ON `scoped_move_rules` (`normalizedSender`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_scoped_move_rules_normalizedSender_scope_scopedCompositeKey` ON `scoped_move_rules` (`normalizedSender`, `scope`, `scopedCompositeKey`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `single_message_overrides` (
                    `messageId` TEXT NOT NULL,
                    `targetCategory` TEXT NOT NULL,
                    `customFolderName` TEXT,
                    `updatedAtEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`messageId`)
                )
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `classification_audit_records` (
                    `messageId` TEXT NOT NULL,
                    `category` TEXT NOT NULL,
                    `customFolderName` TEXT,
                    `labelsCsv` TEXT NOT NULL,
                    `transactionScore` REAL NOT NULL,
                    `promotionScore` REAL NOT NULL,
                    `confidence` REAL NOT NULL,
                    `traiSuffix` TEXT NOT NULL,
                    `traiPriorWeight` REAL NOT NULL,
                    `winningRuleId` TEXT NOT NULL,
                    `rulePackVersion` TEXT NOT NULL,
                    `normalizedTemplateHash` TEXT NOT NULL,
                    `phishingFlagged` INTEGER NOT NULL,
                    `passbookEligible` INTEGER NOT NULL,
                    `visibleInAllMessages` INTEGER NOT NULL,
                    `evaluatedAtEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`messageId`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_category` ON `classification_audit_records` (`category`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_normalizedTemplateHash` ON `classification_audit_records` (`normalizedTemplateHash`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `sms_message_meta` (
                    `smsId` TEXT NOT NULL,
                    `senderAddress` TEXT NOT NULL,
                    `previewBody` TEXT NOT NULL,
                    `timestampEpochMillis` INTEGER NOT NULL,
                    `simSlot` INTEGER NOT NULL,
                    `category` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`smsId`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_sms_message_meta_timestampEpochMillis` ON `sms_message_meta` (`timestampEpochMillis`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `financial_accounts` (
                    `accountId` TEXT NOT NULL,
                    `institution` TEXT NOT NULL,
                    `displayName` TEXT NOT NULL,
                    `accountKind` TEXT NOT NULL,
                    `last4` TEXT NOT NULL,
                    `reportedBalancePaise` INTEGER,
                    `availableCreditLimitPaise` INTEGER,
                    `cycleUpiSpendPaise` INTEGER NOT NULL,
                    `lastSmsTimestampMillis` INTEGER NOT NULL,
                    `lastSmsId` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`accountId`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_financial_accounts_institution_last4_accountKind` ON `financial_accounts` (`institution`, `last4`, `accountKind`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `financial_transactions` (
                    `id` TEXT NOT NULL,
                    `sourceSmsId` TEXT NOT NULL,
                    `pairedSourceSmsId` TEXT,
                    `accountId` TEXT NOT NULL,
                    `counterpartyAccountId` TEXT,
                    `institution` TEXT NOT NULL,
                    `accountKind` TEXT NOT NULL,
                    `last4` TEXT NOT NULL,
                    `counterpartyLast4` TEXT,
                    `state` TEXT NOT NULL,
                    `mandateStatus` TEXT NOT NULL,
                    `supersededByTransactionId` TEXT,
                    `matchedMandateId` TEXT,
                    `umnOrMandateRef` TEXT,
                    `rrn` TEXT,
                    `merchantRaw` TEXT NOT NULL,
                    `merchantNormalized` TEXT NOT NULL,
                    `merchantDisplayName` TEXT NOT NULL,
                    `amountPaise` INTEGER NOT NULL,
                    `maxMandateCapPaise` INTEGER,
                    `scheduledDebitEpochMillis` INTEGER,
                    `occurredAtEpochMillis` INTEGER NOT NULL,
                    `paymentRail` TEXT NOT NULL,
                    `direction` TEXT NOT NULL,
                    `reportedBalanceAfterPaise` INTEGER,
                    `availableLimitAfterPaise` INTEGER,
                    `confidence` REAL NOT NULL,
                    `userOverridden` INTEGER NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`),
                    FOREIGN KEY(`sourceSmsId`) REFERENCES `sms_message_meta`(`smsId`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_financial_transactions_sourceSmsId` ON `financial_transactions` (`sourceSmsId`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_financial_transactions_state_mandateStatus` ON `financial_transactions` (`state`, `mandateStatus`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_financial_transactions_last4_merchantNormalized_amountPaise` ON `financial_transactions` (`last4`, `merchantNormalized`, `amountPaise`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_financial_transactions_rrn` ON `financial_transactions` (`rrn`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_financial_transactions_occurredAtEpochMillis` ON `financial_transactions` (`occurredAtEpochMillis`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `user_transaction_overrides` (
                    `transactionId` TEXT NOT NULL,
                    `overriddenState` TEXT,
                    `overriddenMerchantName` TEXT,
                    `updatedAtEpochMillis` INTEGER NOT NULL,
                    PRIMARY KEY(`transactionId`)
                )
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `smart_reminders` (
                    `reminderId` TEXT NOT NULL,
                    `sourceSmsId` TEXT NOT NULL,
                    `linkedTransactionId` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `provider` TEXT NOT NULL,
                    `amountPaise` INTEGER NOT NULL,
                    `dueAtEpochMillis` INTEGER NOT NULL,
                    `umnOrMandateRef` TEXT,
                    `accountLast4` TEXT NOT NULL,
                    `state` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`reminderId`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_smart_reminders_linkedTransactionId` ON `smart_reminders` (`linkedTransactionId`)",
            )

            val existingMessageMetaColumns = mutableSetOf<String>()
            db.query("PRAGMA table_info(`message_meta`)").use { cursor ->
                val nameIndex = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIndex >= 0) {
                        existingMessageMetaColumns += cursor.getString(nameIndex)
                    }
                }
            }

            if (existingMessageMetaColumns.isEmpty()) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `message_meta` (
                        `message_meta_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `thread_id` INTEGER NOT NULL,
                        `address` TEXT NOT NULL,
                        `protocol` TEXT NOT NULL,
                        `provider_message_id` INTEGER,
                        `storage_state` TEXT NOT NULL,
                        `origin_before_trash` TEXT,
                        `timestamp_millis` INTEGER NOT NULL,
                        `is_read` INTEGER NOT NULL,
                        `display_title` TEXT NOT NULL,
                        `preview_summary` TEXT NOT NULL,
                        `attachment_count` INTEGER NOT NULL,
                        `mms_photo_count` INTEGER NOT NULL,
                        `trashed_at_millis` INTEGER,
                        `purge_eligible_at_millis` INTEGER,
                        `created_at_millis` INTEGER NOT NULL,
                        `updated_at_millis` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
            } else {
                if ("storage_state" !in existingMessageMetaColumns) {
                    db.execSQL(
                        "ALTER TABLE `message_meta` ADD COLUMN `storage_state` TEXT NOT NULL DEFAULT 'PROVIDER_BACKED'",
                    )
                }
                if ("origin_before_trash" !in existingMessageMetaColumns) {
                    db.execSQL("ALTER TABLE `message_meta` ADD COLUMN `origin_before_trash` TEXT")
                }
                if ("trashed_at_millis" !in existingMessageMetaColumns) {
                    db.execSQL("ALTER TABLE `message_meta` ADD COLUMN `trashed_at_millis` INTEGER")
                }
                if ("purge_eligible_at_millis" !in existingMessageMetaColumns) {
                    db.execSQL("ALTER TABLE `message_meta` ADD COLUMN `purge_eligible_at_millis` INTEGER")
                }
            }

            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state` ON `message_meta` (`storage_state`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_message_meta_thread_id_storage_state` ON `message_meta` (`thread_id`, `storage_state`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_message_meta_protocol_provider_message_id` ON `message_meta` (`protocol`, `provider_message_id`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_message_meta_purge_eligible_at_millis` ON `message_meta` (`purge_eligible_at_millis`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `archived_sms_envelope` (
                    `message_meta_id` INTEGER NOT NULL,
                    `original_provider_id` INTEGER NOT NULL,
                    `original_thread_id` INTEGER NOT NULL,
                    `address` TEXT NOT NULL,
                    `body` TEXT NOT NULL,
                    `date_millis` INTEGER NOT NULL,
                    `date_sent_millis` INTEGER NOT NULL,
                    `sms_type` INTEGER NOT NULL,
                    `read` INTEGER NOT NULL,
                    `seen` INTEGER NOT NULL,
                    `status` INTEGER NOT NULL,
                    `subject` TEXT,
                    `service_center` TEXT,
                    `protocol_id` INTEGER,
                    `reply_path_present` INTEGER NOT NULL,
                    `locked` INTEGER NOT NULL,
                    `sub_id` INTEGER NOT NULL,
                    `error_code` INTEGER NOT NULL,
                    `creator` TEXT,
                    `person` INTEGER,
                    PRIMARY KEY(`message_meta_id`),
                    FOREIGN KEY(`message_meta_id`) REFERENCES `message_meta`(`message_meta_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_archived_sms_envelope_message_meta_id` ON `archived_sms_envelope` (`message_meta_id`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `archived_mms_pdu` (
                    `message_meta_id` INTEGER NOT NULL,
                    `original_pdu_id` INTEGER NOT NULL,
                    `original_thread_id` INTEGER NOT NULL,
                    `msg_box` INTEGER NOT NULL,
                    `date_seconds` INTEGER NOT NULL,
                    `date_sent_seconds` INTEGER NOT NULL,
                    `read` INTEGER NOT NULL,
                    `seen` INTEGER NOT NULL,
                    `m_id` TEXT,
                    `sub` TEXT,
                    `sub_cs` INTEGER,
                    `ct_t` TEXT NOT NULL,
                    `ct_l` TEXT,
                    `exp` INTEGER,
                    `m_cls` TEXT,
                    `m_type` INTEGER NOT NULL,
                    `v` INTEGER NOT NULL,
                    `m_size` INTEGER,
                    `pri` INTEGER NOT NULL,
                    `rr` INTEGER,
                    `rpt_a` INTEGER,
                    `resp_st` INTEGER,
                    `st` INTEGER,
                    `tr_id` TEXT,
                    `retr_st` INTEGER,
                    `retr_txt` TEXT,
                    `retr_txt_cs` INTEGER,
                    `read_status` INTEGER,
                    `ct_cls` INTEGER,
                    `resp_txt` TEXT,
                    `d_tm` INTEGER,
                    `d_rpt` INTEGER,
                    `locked` INTEGER NOT NULL,
                    `sub_id` INTEGER NOT NULL,
                    `text_only` INTEGER NOT NULL,
                    `creator` TEXT,
                    PRIMARY KEY(`message_meta_id`),
                    FOREIGN KEY(`message_meta_id`) REFERENCES `message_meta`(`message_meta_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_archived_mms_pdu_message_meta_id` ON `archived_mms_pdu` (`message_meta_id`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `archived_mms_addr` (
                    `archived_addr_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `message_meta_id` INTEGER NOT NULL,
                    `seq_order` INTEGER NOT NULL,
                    `address` TEXT NOT NULL,
                    `addr_type` INTEGER NOT NULL,
                    `charset` INTEGER NOT NULL,
                    FOREIGN KEY(`message_meta_id`) REFERENCES `archived_mms_pdu`(`message_meta_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_archived_mms_addr_message_meta_id_seq_order` ON `archived_mms_addr` (`message_meta_id`, `seq_order`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `archived_mms_part` (
                    `archived_part_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `message_meta_id` INTEGER NOT NULL,
                    `seq_order` INTEGER NOT NULL,
                    `seq` INTEGER NOT NULL,
                    `ct` TEXT NOT NULL,
                    `name` TEXT,
                    `chset` INTEGER,
                    `cd` TEXT,
                    `fn` TEXT,
                    `cid` TEXT,
                    `cl` TEXT,
                    `ctt_t` TEXT,
                    `text_content` TEXT,
                    `original_part_id` INTEGER,
                    `encrypted_file_relative_path` TEXT,
                    `plaintext_sha256` TEXT,
                    `ciphertext_sha256` TEXT,
                    `plaintext_byte_size` INTEGER,
                    `associated_data` TEXT,
                    FOREIGN KEY(`message_meta_id`) REFERENCES `archived_mms_pdu`(`message_meta_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_archived_mms_part_message_meta_id_seq_order` ON `archived_mms_part` (`message_meta_id`, `seq_order`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `suppression_tombstone` (
                    `tombstone_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `message_meta_id` INTEGER NOT NULL,
                    `protocol` TEXT NOT NULL,
                    `suppressed_provider_id` INTEGER NOT NULL,
                    `suppressed_provider_uri` TEXT NOT NULL,
                    `envelope_fingerprint` TEXT NOT NULL,
                    `ownership_state` TEXT NOT NULL,
                    `created_at_millis` INTEGER NOT NULL,
                    FOREIGN KEY(`message_meta_id`) REFERENCES `message_meta`(`message_meta_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_suppression_tombstone_message_meta_id` ON `suppression_tombstone` (`message_meta_id`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_suppression_tombstone_protocol_suppressed_provider_id` ON `suppression_tombstone` (`protocol`, `suppressed_provider_id`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_suppression_tombstone_suppressed_provider_uri` ON `suppression_tombstone` (`suppressed_provider_uri`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_suppression_tombstone_envelope_fingerprint` ON `suppression_tombstone` (`envelope_fingerprint`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `vaulted_thread_rule` (
                    `thread_id` INTEGER NOT NULL,
                    `normalized_address_key` TEXT NOT NULL,
                    `locked_at_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`thread_id`)
                )
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE VIRTUAL TABLE IF NOT EXISTS `message_search_fts` USING FTS4(
                    `sender_address` TEXT NOT NULL,
                    `display_title` TEXT NOT NULL,
                    `searchable_body` TEXT NOT NULL
                )
                """.trimIndent(),
            )
        }
    }

    /**
     * Non-destructive v2 -> v3 migration adding credential-encrypted `reminders`,
     * `reminder_schedules`, `scheduled_messages`, and `scheduled_message_parts` tables.
     */
    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `reminders` (
                    `reminder_id` TEXT NOT NULL,
                    `source_message_id` INTEGER,
                    `reminder_type` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `provider_name` TEXT,
                    `event_epoch_millis` INTEGER NOT NULL,
                    `amount_paise` INTEGER,
                    `reference_code` TEXT,
                    `status` TEXT NOT NULL,
                    `recurrence_rule` TEXT,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`reminder_id`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_rem_status_time` ON `reminders` (`status`, `event_epoch_millis`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_rem_source_msg` ON `reminders` (`source_message_id`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `reminder_schedules` (
                    `schedule_id` TEXT NOT NULL,
                    `reminder_id` TEXT NOT NULL,
                    `trigger_epoch_millis` INTEGER NOT NULL,
                    `exact_alarm_granted` INTEGER NOT NULL,
                    `fired_at_epoch_millis` INTEGER,
                    `fired_in_direct_boot` INTEGER NOT NULL,
                    `snoozed_until_millis` INTEGER,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`schedule_id`),
                    FOREIGN KEY(`reminder_id`) REFERENCES `reminders`(`reminder_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_rem_sched_reminder` ON `reminder_schedules` (`reminder_id`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_rem_sched_trigger` ON `reminder_schedules` (`trigger_epoch_millis`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `scheduled_messages` (
                    `schedule_uuid` TEXT NOT NULL,
                    `conversation_id` INTEGER NOT NULL,
                    `recipient_address` TEXT NOT NULL,
                    `recipient_display_name` TEXT NOT NULL,
                    `body_text` TEXT NOT NULL,
                    `sub_id` INTEGER,
                    `sim_label` TEXT,
                    `scheduled_for_epoch_millis` INTEGER NOT NULL,
                    `exact_alarm_granted` INTEGER NOT NULL,
                    `state` TEXT NOT NULL,
                    `attempt_count` INTEGER NOT NULL,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`schedule_uuid`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_sched_state_time` ON `scheduled_messages` (`state`, `scheduled_for_epoch_millis`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `scheduled_message_parts` (
                    `schedule_uuid` TEXT NOT NULL,
                    `part_index` INTEGER NOT NULL,
                    `total_parts` INTEGER NOT NULL,
                    `char_start_offset` INTEGER NOT NULL,
                    `char_end_offset` INTEGER NOT NULL,
                    `state` TEXT NOT NULL,
                    `request_code` INTEGER NOT NULL,
                    `attempt_count` INTEGER NOT NULL,
                    `dispatched_at_epoch_millis` INTEGER,
                    `completed_at_epoch_millis` INTEGER,
                    `radio_result_code` INTEGER,
                    `failure_reason` TEXT,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`schedule_uuid`, `part_index`),
                    FOREIGN KEY(`schedule_uuid`) REFERENCES `scheduled_messages`(`schedule_uuid`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_sched_parts_uuid` ON `scheduled_message_parts` (`schedule_uuid`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_sched_parts_state` ON `scheduled_message_parts` (`state`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_sched_parts_req_code` ON `scheduled_message_parts` (`request_code`)",
            )
        }
    }

    /**
     * Non-destructive v3 -> v4 migration adding nullable `provider_message_uri` to
     * `scheduled_messages` so scheduled SMS share the same `Telephony.Sms` Outbox/Sent/Failed
     * custody row lifecycle as immediate outbound SMS.
     */
    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            val existingColumns = mutableSetOf<String>()
            db.query("PRAGMA table_info(`scheduled_messages`)").use { cursor ->
                val nameIndex = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIndex >= 0) {
                        existingColumns += cursor.getString(nameIndex)
                    }
                }
            }
            if ("provider_message_uri" !in existingColumns) {
                db.execSQL(
                    "ALTER TABLE `scheduled_messages` ADD COLUMN `provider_message_uri` TEXT",
                )
            }
        }
    }

    val allMigrations: Array<Migration>
        get() = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            PrivateSmsDatabase.MIGRATION_4_5,
        )
}

@Database(
    entities = [
        AppMetadataEntity::class,
        ScopedMoveRuleEntity::class,
        SingleMessageOverrideEntity::class,
        ClassificationAuditEntity::class,
        SmsMessageMetaEntity::class,
        FinancialAccountEntity::class,
        FinancialTransactionEntity::class,
        UserTransactionOverrideEntity::class,
        SmartReminderEntity::class,
        MessageMetaEntity::class,
        ArchivedSmsEnvelopeEntity::class,
        ArchivedMmsPduEntity::class,
        ArchivedMmsAddrEntity::class,
        ArchivedMmsPartEntity::class,
        SuppressionTombstoneEntity::class,
        VaultedThreadEntity::class,
        MessageSearchFtsEntity::class,
        ReminderEntity::class,
        ReminderScheduleEntity::class,
        ScheduledMessageEntity::class,
        ScheduledMessagePartEntity::class,
        IndexedMessageEntity::class,
        IndexedMessageFtsEntity::class,
        MessageExtractorStampEntity::class,
        IndexingCheckpointEntity::class,
        ExtractedOtpEntity::class,
        GeneralSmartReminderEntity::class,
        PipelinePassbookOverrideEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
@TypeConverters(PassbookTypeConverters::class, DatabaseTypeConverters::class)
abstract class PrivateSmsDatabase : RoomDatabase() {
    abstract fun appMetadataDao(): AppMetadataDao
    abstract fun scopedMoveRuleDao(): ScopedMoveRuleDao
    abstract fun singleMessageOverrideDao(): SingleMessageOverrideDao
    abstract fun classificationAuditDao(): ClassificationAuditDao
    abstract fun passbookDao(): PassbookDao
    abstract fun vaultTrashDao(): VaultTrashDao
    abstract fun indexedMessageDao(): IndexedMessageDao
    abstract fun reminderDao(): ReminderDao
    abstract fun reminderScheduleDao(): ReminderScheduleDao
    abstract fun scheduledMessageLedgerDao(): ScheduledMessageLedgerDao

    companion object {
        const val DATABASE_NAME = DatabaseMigrations.DATABASE_NAME
        val MIGRATION_1_2: Migration = DatabaseMigrations.MIGRATION_1_2

        fun buildInMemoryForTest(context: Context): PrivateSmsDatabase =
            Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `indexed_messages` (
                        `rowid` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `messageId` TEXT NOT NULL,
                        `providerRowId` INTEGER NOT NULL,
                        `isMms` INTEGER NOT NULL,
                        `threadId` INTEGER NOT NULL,
                        `threadKey` TEXT NOT NULL,
                        `senderAddress` TEXT NOT NULL,
                        `body` TEXT NOT NULL,
                        `timestampEpochMs` INTEGER NOT NULL,
                        `isRead` INTEGER NOT NULL,
                        `subId` INTEGER NOT NULL,
                        `category` TEXT NOT NULL,
                        `labelsCsv` TEXT NOT NULL,
                        `winningRuleId` TEXT NOT NULL,
                        `classifierRuleVersion` TEXT NOT NULL,
                        `whySummary` TEXT NOT NULL,
                        `hasOtp` INTEGER NOT NULL,
                        `hasPassbook` INTEGER NOT NULL,
                        `hasTravel` INTEGER NOT NULL,
                        `scamSeverity` TEXT NOT NULL,
                        `scamLabel` TEXT,
                        `scamTitle` TEXT,
                        `scamExplanation` TEXT,
                        `scamRuleIdsCsv` TEXT NOT NULL,
                        `scamRuleVersion` TEXT,
                        `unknownSenderLinksDisabled` INTEGER NOT NULL,
                        `scamUrlsCsv` TEXT NOT NULL,
                        `isStarred` INTEGER NOT NULL,
                        `mmsDownloadState` TEXT NOT NULL,
                        `visibleInAllMessages` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_indexed_messages_messageId` ON `indexed_messages` (`messageId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_indexed_messages_threadKey_timestampEpochMs` ON `indexed_messages` (`threadKey`, `timestampEpochMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_indexed_messages_category_timestampEpochMs` ON `indexed_messages` (`category`, `timestampEpochMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_indexed_messages_providerRowId_isMms` ON `indexed_messages` (`providerRowId`, `isMms`)")

                db.execSQL(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS `indexed_messages_fts`
                    USING FTS4(`senderAddress` TEXT NOT NULL, `body` TEXT NOT NULL, `category` TEXT NOT NULL, `labelsCsv` TEXT NOT NULL, content=`indexed_messages`)
                    """.trimIndent(),
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `message_extractor_stamps` (
                        `messageId` TEXT NOT NULL,
                        `pluginId` TEXT NOT NULL,
                        `rulePackVersion` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `evaluatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`messageId`, `pluginId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_message_extractor_stamps_pluginId_rulePackVersion` ON `message_extractor_stamps` (`pluginId`, `rulePackVersion`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `indexing_checkpoints` (
                        `checkpointId` TEXT NOT NULL,
                        `lastProcessedSmsId` INTEGER NOT NULL,
                        `lastProcessedMmsId` INTEGER NOT NULL,
                        `processedCount` INTEGER NOT NULL,
                        `totalCount` INTEGER NOT NULL,
                        `activeRulePackVersion` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`checkpointId`)
                    )
                    """.trimIndent(),
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `extracted_otps` (
                        `messageId` TEXT NOT NULL,
                        `code` TEXT NOT NULL,
                        `serviceName` TEXT NOT NULL,
                        `senderAddress` TEXT NOT NULL,
                        `timestampEpochMs` INTEGER NOT NULL,
                        `expiresAtEpochMs` INTEGER NOT NULL,
                        `ruleId` TEXT NOT NULL,
                        `rulePackVersion` TEXT NOT NULL,
                        PRIMARY KEY(`messageId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_extracted_otps_timestampEpochMs` ON `extracted_otps` (`timestampEpochMs`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `general_smart_reminders` (
                        `reminderId` TEXT NOT NULL,
                        `sourceSmsId` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `provider` TEXT NOT NULL,
                        `amountPaise` INTEGER,
                        `dueAtEpochMillis` INTEGER NOT NULL,
                        `pnrOrRef` TEXT,
                        `secondaryInfo` TEXT,
                        `state` TEXT NOT NULL,
                        `ruleId` TEXT NOT NULL,
                        `rulePackVersion` TEXT NOT NULL,
                        PRIMARY KEY(`reminderId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_general_smart_reminders_sourceSmsId` ON `general_smart_reminders` (`sourceSmsId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_general_smart_reminders_dueAtEpochMillis` ON `general_smart_reminders` (`dueAtEpochMillis`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pipeline_passbook_overrides` (
                        `transactionId` TEXT NOT NULL,
                        `overriddenState` TEXT,
                        `overriddenMerchantName` TEXT,
                        `updatedAtEpochMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`transactionId`)
                    )
                    """.trimIndent(),
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scoped_move_rules` (
                        `ruleId` TEXT NOT NULL,
                        `normalizedSender` TEXT NOT NULL,
                        `displaySender` TEXT NOT NULL,
                        `scope` TEXT NOT NULL,
                        `targetCategory` TEXT NOT NULL,
                        `customFolderName` TEXT,
                        `normalizedTemplateHash` TEXT NOT NULL,
                        `scopedCompositeKey` TEXT NOT NULL,
                        `intentLabelsCsv` TEXT NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`ruleId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_scoped_move_rules_normalizedSender` ON `scoped_move_rules` (`normalizedSender`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_scoped_move_rules_normalizedSender_scope_scopedCompositeKey` ON `scoped_move_rules` (`normalizedSender`, `scope`, `scopedCompositeKey`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `single_message_overrides` (
                        `messageId` TEXT NOT NULL,
                        `targetCategory` TEXT NOT NULL,
                        `customFolderName` TEXT,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`messageId`)
                    )
                    """.trimIndent(),
                )
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    private fun isRobolectricRuntime(): Boolean =
        Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

    @Provides
    @Singleton
    fun providePrivateSmsDatabase(
        @ApplicationContext context: Context,
        keyProvider: DatabaseKeyProvider,
    ): PrivateSmsDatabase {
        check(!context.isDeviceProtectedStorage) {
            "privatesms_encrypted.db MUST reside strictly inside credential-encrypted storage."
        }
        val userManager = context.getSystemService(UserManager::class.java)
        check(userManager == null || userManager.isUserUnlocked) {
            "Refusing to open credential-encrypted SQLCipher database before user unlock (Direct Boot)."
        }
        require(!keyProvider.policy.userAuthenticationRequired) {
            "Refusing to open SQLCipher database with an authentication-bound master key."
        }
        if (isRobolectricRuntime()) {
            return PrivateSmsDatabase.buildInMemoryForTest(context)
        }
        System.loadLibrary("sqlcipher")
        val rawKeyBytes = keyProvider.getOrCreateDatabaseKey()
        val sqlCipherFactory = SupportOpenHelperFactory(rawKeyBytes)
        return Room.databaseBuilder(
            context,
            PrivateSmsDatabase::class.java,
            DatabaseMigrations.DATABASE_NAME,
        )
            .openHelperFactory(sqlCipherFactory)
            .addMigrations(*DatabaseMigrations.allMigrations)
            .build()
    }

    @Provides
    fun provideAppMetadataDao(database: PrivateSmsDatabase): AppMetadataDao =
        database.appMetadataDao()

    @Provides
    fun provideReminderDao(database: PrivateSmsDatabase): ReminderDao =
        database.reminderDao()

    @Provides
    fun provideReminderScheduleDao(database: PrivateSmsDatabase): ReminderScheduleDao =
        database.reminderScheduleDao()

    @Provides
    fun provideScheduledMessageLedgerDao(database: PrivateSmsDatabase): ScheduledMessageLedgerDao =
        database.scheduledMessageLedgerDao()

    @Provides
    fun provideScopedMoveRuleDao(database: PrivateSmsDatabase): ScopedMoveRuleDao = database.scopedMoveRuleDao()

    @Provides
    fun provideVaultTrashDao(database: PrivateSmsDatabase): VaultTrashDao = database.vaultTrashDao()

    @Provides
    fun provideSingleMessageOverrideDao(database: PrivateSmsDatabase): SingleMessageOverrideDao =
        database.singleMessageOverrideDao()

    @Provides
    fun provideClassificationAuditDao(database: PrivateSmsDatabase): ClassificationAuditDao =
        database.classificationAuditDao()

    @Provides
    fun providePassbookDao(database: PrivateSmsDatabase): PassbookDao = database.passbookDao()

    @Provides
    fun provideIndexedMessageDao(database: PrivateSmsDatabase): IndexedMessageDao =
        database.indexedMessageDao()

    @Provides
    @Singleton
    fun provideScopedInboxRepository(
        database: PrivateSmsDatabase,
        diagnosticLogger: DiagnosticLogger,
        passbookRepository: OfflinePassbookRepository,
    ): ScopedInboxRepository = ScopedInboxRepository(
        database = database,
        diagnosticLogger = diagnosticLogger,
        passbookRepository = passbookRepository,
    )
}

/**
 * Standalone builder for Room backed by SQLCipher (`net.zetetic:sqlcipher-android`)
 * consolidated onto [KeystoreDatabaseKeyManager] so all callers open `privatesms_encrypted.db`
 * with the same non-biometric 256-bit AES-GCM-wrapped key (`SPEC.md` Section 5.1 & 6).
 */
object SqlCipherDatabaseFactory {
    fun createEncryptedDatabase(
        context: Context,
        keyProvider: DatabaseKeyProvider = KeystoreDatabaseKeyManager(context.applicationContext),
        keyWrapper: MasterKeyWrapper? = null,
        customOpenHelperFactory: SupportSQLiteOpenHelper.Factory? = null,
    ): PrivateSmsDatabase {
        val appContext = context.applicationContext
        val passphraseBytes = if (keyWrapper != null) {
            val keyDir = File(appContext.noBackupFilesDir, "keystore_wrapped")
            SqlCipherPassphraseManager(keyDir, keyWrapper).getOrCreateDatabaseKey()
        } else {
            require(!keyProvider.policy.userAuthenticationRequired) {
                "Refusing to open SQLCipher database with an authentication-bound master key."
            }
            keyProvider.getOrCreateDatabaseKey()
        }
        val factory = customOpenHelperFactory ?: run {
            System.loadLibrary("sqlcipher")
            SupportOpenHelperFactory(passphraseBytes)
        }
        return Room.databaseBuilder(
            appContext,
            PrivateSmsDatabase::class.java,
            PrivateSmsDatabase.DATABASE_NAME,
        )
            .openHelperFactory(factory)
            .addMigrations(*DatabaseMigrations.allMigrations)
            // Destructive migrations are strictly forbidden — user data safety is top priority.
            .build()
    }
}
