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
import androidx.room.TypeConverters
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.mysmsapp.privatesms.core.security.AndroidKeystoreMasterKeyWrapper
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

    val allMigrations: Array<Migration>
        get() = arrayOf(
            PrivateSmsDatabase.MIGRATION_1_2,
            PrivateSmsDatabase.MIGRATION_2_3,
        )
}

@Database(
    entities = [
        AppMetadataEntity::class,
        MessageMetaEntity::class,
        ArchivedSmsEnvelopeEntity::class,
        ArchivedMmsPduEntity::class,
        ArchivedMmsAddrEntity::class,
        ArchivedMmsPartEntity::class,
        SuppressionTombstoneEntity::class,
        VaultedThreadEntity::class,
        MessageSearchFtsEntity::class,
        MmsMessageMetaEntity::class,
        MmsAttachmentMetaEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
@TypeConverters(DatabaseTypeConverters::class)
abstract class PrivateSmsDatabase : RoomDatabase() {
    abstract fun appMetadataDao(): AppMetadataDao
    abstract fun mmsMetadataDao(): MmsMetadataDao
    abstract fun vaultTrashDao(): VaultTrashDao

    companion object {
        const val DATABASE_NAME = DatabaseMigrations.DATABASE_NAME

        /**
         * Builds the encrypted production Room database backed by SQLCipher 4 (`SupportOpenHelperFactory`).
         * Never enables `fallbackToDestructiveMigration` per SPEC.md Section 6.
         */
        fun buildEncrypted(
            context: Context,
            keyProvider: DatabaseKeyProvider,
            customHelperFactory: SupportSQLiteOpenHelper.Factory? = null,
        ): PrivateSmsDatabase {
            require(!keyProvider.policy.userAuthenticationRequired) {
                "Refusing to open SQLCipher database with an authentication-bound master key."
            }
            val factory = customHelperFactory ?: run {
                System.loadLibrary("sqlcipher")
                val passphrase = keyProvider.getOrCreateDatabaseKey()
                SupportOpenHelperFactory(passphrase)
            }
            return Room.databaseBuilder(
                context.applicationContext,
                PrivateSmsDatabase::class.java,
                DATABASE_NAME,
            )
                .openHelperFactory(factory)
                .addMigrations(*DatabaseMigrations.allMigrations)
                .build()
        }

        /**
         * Explicit, non-destructive migration (`SPEC.md` Section 6: never use
         * `fallbackToDestructiveMigration` in production).
         * Supports migrating from both v1 bootstrap (`app_metadata` only) and v1 `message_meta`
         * rows (defaulting active rows to `PROVIDER_BACKED`), creating all SQLCipher vault/trash
         * archive, tombstone, and FTS4 tables.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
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
         * Explicit, non-destructive migration adding encrypted MMS transfer/attachment metadata tables.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `mms_message_meta` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `provider_mms_id` INTEGER NOT NULL,
                        `thread_id` INTEGER NOT NULL,
                        `subscription_id` INTEGER NOT NULL,
                        `direction` TEXT NOT NULL,
                        `transfer_state` TEXT NOT NULL,
                        `failure_reason` TEXT NOT NULL,
                        `raw_error_code` INTEGER NOT NULL,
                        `message_size_bytes` INTEGER NOT NULL,
                        `part_count` INTEGER NOT NULL,
                        `is_group_mms` INTEGER NOT NULL,
                        `transaction_id` TEXT,
                        `created_at_millis` INTEGER NOT NULL,
                        `updated_at_millis` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_mms_message_meta_provider_mms_id` ON `mms_message_meta` (`provider_mms_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_mms_message_meta_thread_id` ON `mms_message_meta` (`thread_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_mms_message_meta_transaction_id` ON `mms_message_meta` (`transaction_id`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `mms_attachment_meta` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `provider_mms_id` INTEGER NOT NULL,
                        `provider_part_id` INTEGER NOT NULL,
                        `mime_type` TEXT NOT NULL,
                        `size_bytes` INTEGER NOT NULL,
                        FOREIGN KEY(`provider_mms_id`) REFERENCES `mms_message_meta`(`provider_mms_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_mms_attachment_meta_provider_mms_id` ON `mms_attachment_meta` (`provider_mms_id`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_mms_attachment_meta_provider_part_id` ON `mms_attachment_meta` (`provider_part_id`)",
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
        require(!keyProvider.policy.userAuthenticationRequired) {
            "Refusing to open SQLCipher database with an authentication-bound master key."
        }
        if (isRobolectricRuntime()) {
            return Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        }
        return PrivateSmsDatabase.buildEncrypted(context, keyProvider)
    }

    @Provides
    fun provideAppMetadataDao(database: PrivateSmsDatabase): AppMetadataDao = database.appMetadataDao()

    @Provides
    fun provideMmsMetadataDao(database: PrivateSmsDatabase): MmsMetadataDao = database.mmsMetadataDao()

    @Provides
    @Singleton
    fun provideMmsMetadataSyncRepository(dao: MmsMetadataDao): MmsMetadataSyncRepository =
        RoomMmsMetadataSyncRepository(dao)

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
