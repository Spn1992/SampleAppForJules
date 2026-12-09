package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.rupeevault.privatesms.core.database.OfflinePassbookRepository
import com.rupeevault.privatesms.core.database.PassbookDao as RupeeVaultPassbookDao
import com.rupeevault.privatesms.core.database.PrivateSmsDatabase as RupeeVaultPassbookDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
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

    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `reminders` (
                    `reminder_id` TEXT NOT NULL,
                    `source_sms_id` TEXT,
                    `title` TEXT NOT NULL,
                    `subtitle` TEXT NOT NULL,
                    `formatted_time_label` TEXT NOT NULL,
                    `category` TEXT NOT NULL,
                    `due_at_epoch_millis` INTEGER NOT NULL,
                    `amount_paise` INTEGER,
                    `pin_as_alarm_clock` INTEGER NOT NULL,
                    `state` TEXT NOT NULL,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`reminder_id`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_reminders_state_due_at_epoch_millis` ON `reminders` (`state`, `due_at_epoch_millis`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_reminders_source_sms_id` ON `reminders` (`source_sms_id`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `reminder_schedules` (
                    `schedule_id` TEXT NOT NULL,
                    `reminder_id` TEXT NOT NULL,
                    `trigger_epoch_millis` INTEGER NOT NULL,
                    `pin_as_alarm_clock` INTEGER NOT NULL,
                    `delivery_tier` TEXT NOT NULL,
                    `exact_alarm_granted` INTEGER NOT NULL,
                    `fired_at_epoch_millis` INTEGER,
                    `caught_up_at_epoch_millis` INTEGER,
                    `snoozed_until_millis` INTEGER,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`schedule_id`),
                    FOREIGN KEY(`reminder_id`) REFERENCES `reminders`(`reminder_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_reminder_schedules_reminder_id` ON `reminder_schedules` (`reminder_id`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_reminder_schedules_trigger_epoch_millis` ON `reminder_schedules` (`trigger_epoch_millis`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `scheduled_messages` (
                    `schedule_uuid` TEXT NOT NULL,
                    `conversation_id` INTEGER NOT NULL,
                    `recipient_address` TEXT NOT NULL,
                    `recipient_display_name` TEXT NOT NULL,
                    `sim_label` TEXT NOT NULL,
                    `sub_id` INTEGER,
                    `body_text` TEXT NOT NULL,
                    `scheduled_for_epoch_millis` INTEGER NOT NULL,
                    `formatted_scheduled_time` TEXT NOT NULL,
                    `pin_as_alarm_clock` INTEGER NOT NULL,
                    `delivery_tier` TEXT NOT NULL,
                    `state` TEXT NOT NULL,
                    `needs_attention_reason` TEXT,
                    `attempt_count` INTEGER NOT NULL,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`schedule_uuid`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_scheduled_messages_state_scheduled_for_epoch_millis` ON `scheduled_messages` (`state`, `scheduled_for_epoch_millis`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `scheduled_message_parts` (
                    `schedule_uuid` TEXT NOT NULL,
                    `part_index` INTEGER NOT NULL,
                    `total_parts` INTEGER NOT NULL,
                    `segment_text` TEXT NOT NULL,
                    `pending_intent_request_code` INTEGER NOT NULL,
                    `state` TEXT NOT NULL,
                    `last_radio_result_code` INTEGER,
                    `attempt_count` INTEGER NOT NULL,
                    `dispatched_at_epoch_millis` INTEGER,
                    `completed_at_epoch_millis` INTEGER,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`schedule_uuid`, `part_index`),
                    FOREIGN KEY(`schedule_uuid`) REFERENCES `scheduled_messages`(`schedule_uuid`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_scheduled_message_parts_schedule_uuid_state` ON `scheduled_message_parts` (`schedule_uuid`, `state`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_scheduled_message_parts_pending_intent_request_code` ON `scheduled_message_parts` (`pending_intent_request_code`)",
            )
        }
    }

    val allMigrations: Array<Migration> = arrayOf(MIGRATION_1_2)

    fun requireCredentialEncryptedContext(context: Context) {
        require(!context.isDeviceProtectedStorage) {
            "SQLCipher database files and wrapping keys must stay strictly inside credential-encrypted storage."
        }
    }
}

@Database(
    entities = [
        AppMetadataEntity::class,
        ReminderEntity::class,
        ReminderScheduleEntity::class,
        ScheduledMessageEntity::class,
        ScheduledMessagePartEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class PrivateSmsDatabase : RoomDatabase() {
    abstract fun appMetadataDao(): AppMetadataDao
    abstract fun scheduleLedgerDao(): ScheduleLedgerDao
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
        DatabaseMigrations.requireCredentialEncryptedContext(context)
        require(!keyProvider.policy.userAuthenticationRequired) {
            "Refusing to open SQLCipher database with an authentication-bound master key."
        }
        if (isRobolectricRuntime()) {
            return Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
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
    fun provideAppMetadataDao(database: PrivateSmsDatabase): AppMetadataDao = database.appMetadataDao()

    @Provides
    @Singleton
    fun providePassbookDatabase(
        @ApplicationContext context: Context,
        keyProvider: DatabaseKeyProvider,
    ): RupeeVaultPassbookDatabase {
        require(!keyProvider.policy.userAuthenticationRequired) {
            "Refusing to open SQLCipher Passbook database with an authentication-bound master key."
        }
        if (isRobolectricRuntime()) {
            return Room.inMemoryDatabaseBuilder(context, RupeeVaultPassbookDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        }
        System.loadLibrary("sqlcipher")
        val rawKeyBytes = keyProvider.getOrCreateDatabaseKey()
        val sqlCipherFactory = SupportOpenHelperFactory(rawKeyBytes)
        return RupeeVaultPassbookDatabase.buildEncrypted(
            context = context,
            openHelperFactory = sqlCipherFactory,
        )
    }

    @Provides
    fun provideRupeeVaultPassbookDao(
        database: RupeeVaultPassbookDatabase,
    ): RupeeVaultPassbookDao = database.passbookDao()

    @Provides
    @Singleton
    fun provideOfflinePassbookRepository(
        dao: RupeeVaultPassbookDao,
    ): OfflinePassbookRepository = OfflinePassbookRepository(dao = dao)

    @Provides
    @Singleton
    fun provideSmsAppDatabase(
        @ApplicationContext context: Context,
        keyProvider: DatabaseKeyProvider,
    ): SmsAppDatabase {
        require(!keyProvider.policy.userAuthenticationRequired) {
            "Refusing to open SQLCipher intelligence database with an authentication-bound master key."
        }
        if (isRobolectricRuntime()) {
            return SmsAppDatabase.buildInMemoryForTest(context)
        }
        val rawKeyBytes = keyProvider.getOrCreateDatabaseKey()
        return SmsAppDatabase.buildEncrypted(
            context = context,
            passphraseBytes = rawKeyBytes,
        )
    }

    @Provides
    fun provideScheduleLedgerDao(database: PrivateSmsDatabase): ScheduleLedgerDao = database.scheduleLedgerDao()

    @Provides
    @Singleton
    fun provideScopedInboxRepository(
        database: SmsAppDatabase,
    ): ScopedInboxRepository = ScopedInboxRepository(database = database)
}
