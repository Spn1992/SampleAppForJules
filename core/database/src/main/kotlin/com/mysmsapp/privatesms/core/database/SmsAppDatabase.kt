package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        ScopedMoveRuleEntity::class,
        SingleMessageOverrideEntity::class,
        ClassificationAuditEntity::class,
        PassbookEntryEntity::class,
        ReminderEntity::class,
    ],
    version = 2,
    exportSchema = false
)
abstract class SmsAppDatabase : RoomDatabase() {
    abstract fun scopedMoveRuleDao(): ScopedMoveRuleDao
    abstract fun singleMessageOverrideDao(): SingleMessageOverrideDao
    abstract fun classificationAuditDao(): ClassificationAuditDao
    abstract fun passbookDao(): PassbookDao
    abstract fun reminderDao(): ReminderDao

    companion object {
        /**
         * Explicit, non-destructive Room migration adding the `reminders` table and indices
         * so reminders survive process restarts and backup/restore round-trips without data loss.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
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
            }
        }

        /**
         * Builds an encrypted SQLCipher Room database in production.
         * Key bytes are caller-supplied (wrapped by Android Keystore AES-256-GCM, never bound to biometrics).
         */
        fun buildEncrypted(
            context: Context,
            passphraseBytes: ByteArray,
            databaseName: String = "private_sms_intelligence.db"
        ): SmsAppDatabase {
            System.loadLibrary("sqlcipher")
            val factory = SupportOpenHelperFactory(passphraseBytes.copyOf())
            return Room.databaseBuilder(
                context.applicationContext,
                SmsAppDatabase::class.java,
                databaseName
            )
                .openHelperFactory(factory)
                .addMigrations(MIGRATION_1_2)
                .build()
        }

        fun buildInMemoryForTest(context: Context): SmsAppDatabase {
            return Room.inMemoryDatabaseBuilder(context, SmsAppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        }
    }
}
