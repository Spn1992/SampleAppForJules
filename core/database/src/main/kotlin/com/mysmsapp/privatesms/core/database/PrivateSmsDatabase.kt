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
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `message_meta` (
                    `message_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `protocol` TEXT NOT NULL,
                    `provider_message_id` INTEGER,
                    `system_thread_id` INTEGER NOT NULL,
                    `conversation_key` TEXT NOT NULL,
                    `sender_address` TEXT NOT NULL,
                    `display_title` TEXT NOT NULL,
                    `preview_snippet` TEXT NOT NULL,
                    `sub_id` INTEGER NOT NULL,
                    `received_at` INTEGER NOT NULL,
                    `sent_at` INTEGER NOT NULL,
                    `is_read` INTEGER NOT NULL,
                    `is_starred` INTEGER NOT NULL,
                    `restore_fingerprint` TEXT NOT NULL,
                    `is_trashed` INTEGER NOT NULL,
                    `trashed_at` INTEGER,
                    `purge_after` INTEGER,
                    `is_vaulted` INTEGER NOT NULL,
                    `vaulted_at` INTEGER,
                    `attachment_count` INTEGER NOT NULL,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_message_meta_protocol_provider_id` ON `message_meta` (`protocol`, `provider_message_id`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_message_meta_trash_purge` ON `message_meta` (`is_trashed`, `purge_after`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_message_meta_vault_conversation` ON `message_meta` (`is_vaulted`, `conversation_key`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_message_meta_received_at` ON `message_meta` (`received_at`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_message_meta_restore_fingerprint` ON `message_meta` (`restore_fingerprint`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `vault_sms_envelopes` (
                    `message_id` INTEGER NOT NULL,
                    `original_provider_sms_id` INTEGER NOT NULL,
                    `original_thread_id` INTEGER NOT NULL,
                    `address` TEXT NOT NULL,
                    `person` INTEGER,
                    `date_epoch_millis` INTEGER NOT NULL,
                    `date_sent_epoch_millis` INTEGER NOT NULL,
                    `protocol_code` INTEGER,
                    `read_flag` INTEGER NOT NULL,
                    `status_code` INTEGER NOT NULL,
                    `message_type` INTEGER NOT NULL,
                    `reply_path_present` INTEGER,
                    `subject` TEXT,
                    `body` TEXT NOT NULL,
                    `service_center` TEXT,
                    `locked` INTEGER NOT NULL,
                    `error_code` INTEGER NOT NULL,
                    `sub_id` INTEGER NOT NULL,
                    `creator_package` TEXT,
                    `seen` INTEGER NOT NULL,
                    PRIMARY KEY(`message_id`),
                    FOREIGN KEY(`message_id`) REFERENCES `message_meta`(`message_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `vault_mms_pdu` (
                    `message_id` INTEGER NOT NULL,
                    `original_provider_mms_id` INTEGER NOT NULL,
                    `original_thread_id` INTEGER NOT NULL,
                    `date_epoch_millis` INTEGER NOT NULL,
                    `date_sent_epoch_millis` INTEGER NOT NULL,
                    `message_box` INTEGER NOT NULL,
                    `read_flag` INTEGER NOT NULL,
                    `seen` INTEGER NOT NULL,
                    `mms_message_id` TEXT,
                    `subject` TEXT,
                    `subject_charset` INTEGER,
                    `content_type` TEXT,
                    `content_location` TEXT,
                    `expiry` INTEGER,
                    `message_class` TEXT,
                    `message_type_pdu` INTEGER,
                    `mms_version` INTEGER,
                    `message_size` INTEGER,
                    `priority` INTEGER,
                    `read_report` INTEGER,
                    `report_allowed` INTEGER,
                    `response_status` INTEGER,
                    `status` INTEGER,
                    `transaction_id` TEXT,
                    `delivery_report` INTEGER,
                    `locked` INTEGER NOT NULL,
                    `sub_id` INTEGER NOT NULL,
                    `creator_package` TEXT,
                    `text_only` INTEGER NOT NULL,
                    PRIMARY KEY(`message_id`),
                    FOREIGN KEY(`message_id`) REFERENCES `message_meta`(`message_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `vault_mms_addr` (
                    `vault_addr_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `message_id` INTEGER NOT NULL,
                    `address` TEXT NOT NULL,
                    `addr_type` INTEGER NOT NULL,
                    `charset` INTEGER NOT NULL,
                    `contact_id` INTEGER,
                    FOREIGN KEY(`message_id`) REFERENCES `message_meta`(`message_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_vault_mms_addr_message_id` ON `vault_mms_addr` (`message_id`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `vault_mms_parts` (
                    `vault_part_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `message_id` INTEGER NOT NULL,
                    `original_part_id` INTEGER NOT NULL,
                    `seq` INTEGER NOT NULL,
                    `content_type` TEXT NOT NULL,
                    `name` TEXT,
                    `charset` INTEGER,
                    `content_disposition` TEXT,
                    `file_name` TEXT,
                    `content_id` TEXT,
                    `content_location` TEXT,
                    `content_type_start` INTEGER,
                    `content_type_type` TEXT,
                    `inline_text` TEXT,
                    `encrypted_blob_rel_path` TEXT,
                    `plaintext_sha256` TEXT NOT NULL,
                    `plaintext_byte_size` INTEGER NOT NULL,
                    FOREIGN KEY(`message_id`) REFERENCES `message_meta`(`message_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_vault_mms_parts_message_seq` ON `vault_mms_parts` (`message_id`, `seq`)",
            )
        }
    }

    val allMigrations: Array<Migration> = arrayOf(MIGRATION_1_2)
}

@Database(
    entities = [
        AppMetadataEntity::class,
        MessageMetaEntity::class,
        VaultSmsEnvelopeEntity::class,
        VaultMmsPduEntity::class,
        VaultMmsAddrEntity::class,
        VaultMmsPartEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class PrivateSmsDatabase : RoomDatabase() {
    abstract fun appMetadataDao(): AppMetadataDao
    abstract fun messageMetaDao(): MessageMetaDao
    abstract fun vaultEnvelopeDao(): VaultEnvelopeDao

    companion object {
        fun buildInMemoryForTest(context: Context): PrivateSmsDatabase =
            Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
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
    fun provideMessageMetaDao(database: PrivateSmsDatabase): MessageMetaDao = database.messageMetaDao()

    @Provides
    fun provideVaultEnvelopeDao(database: PrivateSmsDatabase): VaultEnvelopeDao = database.vaultEnvelopeDao()

    @Provides
    @Singleton
    fun provideScopedInboxRepository(
        database: SmsAppDatabase,
    ): ScopedInboxRepository = ScopedInboxRepository(database = database)
}
