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
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.SqlCipherPassphraseManager
import com.rupeevault.privatesms.core.database.OfflinePassbookRepository
import com.rupeevault.privatesms.core.database.PassbookDao as RupeeVaultPassbookDao
import com.rupeevault.privatesms.core.database.PrivateSmsDatabase as RupeeVaultPassbookDatabase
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
     * Non-destructive v1 -> v2 migration adding credential-encrypted `reminders`,
     * `reminder_schedules`, `scheduled_messages`, and `scheduled_message_parts` tables.
     */
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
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

    val allMigrations: Array<Migration> = arrayOf(MIGRATION_1_2)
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
@TypeConverters(DatabaseTypeConverters::class)
abstract class PrivateSmsDatabase : RoomDatabase() {
    abstract fun appMetadataDao(): AppMetadataDao
    abstract fun reminderScheduleDao(): ReminderScheduleDao
    abstract fun scheduledMessageLedgerDao(): ScheduledMessageLedgerDao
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
    fun provideAppMetadataDao(database: PrivateSmsDatabase): AppMetadataDao =
        database.appMetadataDao()

    @Provides
    fun provideReminderScheduleDao(database: PrivateSmsDatabase): ReminderScheduleDao =
        database.reminderScheduleDao()

    @Provides
    fun provideScheduledMessageLedgerDao(database: PrivateSmsDatabase): ScheduledMessageLedgerDao =
        database.scheduledMessageLedgerDao()

    @Provides
    fun provideVaultTrashDao(database: PrivateSmsDatabase): VaultTrashDao = database.vaultTrashDao()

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
    @Singleton
    fun provideScopedInboxRepository(
        database: SmsAppDatabase,
    ): ScopedInboxRepository = ScopedInboxRepository(database = database)
}

/**
 * Standalone builder for Room backed by SQLCipher (`net.zetetic:sqlcipher-android`)
 * using a random 256-bit key wrapped by an Android Keystore AES-256-GCM key that is NOT bound
 * to biometric enrollment (`SPEC.md` Section 5.1 & 6).
 */
object SqlCipherDatabaseFactory {
    fun createEncryptedDatabase(
        context: Context,
        keyWrapper: MasterKeyWrapper = AndroidKeystoreMasterKeyWrapper(),
        customOpenHelperFactory: SupportSQLiteOpenHelper.Factory? = null,
    ): PrivateSmsDatabase {
        val keyDir = File(context.noBackupFilesDir, "keystore_wrapped")
        val passphraseBytes = SqlCipherPassphraseManager(keyDir, keyWrapper).getOrCreateDatabaseKey()
        val factory = customOpenHelperFactory ?: run {
            System.loadLibrary("sqlcipher")
            SupportOpenHelperFactory(passphraseBytes)
        }
        return Room.databaseBuilder(
            context.applicationContext,
            PrivateSmsDatabase::class.java,
            PrivateSmsDatabase.DATABASE_NAME,
        )
            .openHelperFactory(factory)
            .addMigrations(*DatabaseMigrations.allMigrations)
            // Never call fallbackToDestructiveMigration() — user data safety is top priority.
            .build()
    }
}
