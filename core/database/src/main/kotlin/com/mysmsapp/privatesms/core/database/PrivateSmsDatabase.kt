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
import androidx.sqlite.db.SupportSQLiteOpenHelper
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
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `inbound_pdu_journal` (
                    `journal_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `transport` TEXT NOT NULL,
                    `subscription_id` INTEGER NOT NULL,
                    `pdu_format` TEXT,
                    `raw_pdu_blob` BLOB,
                    `status` TEXT NOT NULL,
                    `provider_uri` TEXT,
                    `attempt_count` INTEGER NOT NULL,
                    `last_error_type` TEXT,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_inbound_pdu_journal_status_created_at_epoch_millis` ON `inbound_pdu_journal` (`status`, `created_at_epoch_millis`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `outbound_queue` (
                    `queue_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `destination_address` TEXT NOT NULL,
                    `message_body` TEXT NOT NULL,
                    `subscription_id` INTEGER NOT NULL,
                    `source_action` TEXT NOT NULL,
                    `delivery_state` TEXT NOT NULL,
                    `provider_uri` TEXT,
                    `attempt_count` INTEGER NOT NULL,
                    `last_error_code` INTEGER,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_outbound_queue_delivery_state_created_at_epoch_millis` ON `outbound_queue` (`delivery_state`, `created_at_epoch_millis`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `thread_summaries` (
                    `thread_id` INTEGER NOT NULL,
                    `sender_address` TEXT NOT NULL,
                    `display_title` TEXT NOT NULL,
                    `snippet` TEXT NOT NULL,
                    `last_message_epoch_millis` INTEGER NOT NULL,
                    `unread_count` INTEGER NOT NULL,
                    `message_count` INTEGER NOT NULL,
                    `transport` TEXT NOT NULL,
                    `subscription_id` INTEGER NOT NULL,
                    `category` TEXT NOT NULL,
                    `trai_suffix` TEXT,
                    `labels_csv` TEXT NOT NULL,
                    `is_otp` INTEGER NOT NULL,
                    `is_starred` INTEGER NOT NULL,
                    `mms_download_state` TEXT NOT NULL,
                    `pending_mms_id` INTEGER,
                    `pending_mms_content_location` TEXT,
                    `pending_mms_size_bytes` INTEGER NOT NULL,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`thread_id`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_thread_summaries_last_message_epoch_millis` ON `thread_summaries` (`last_message_epoch_millis`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_thread_summaries_category_last_message_epoch_millis` ON `thread_summaries` (`category`, `last_message_epoch_millis`)",
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `compose_drafts` (
                    `draft_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `recipient_key` TEXT NOT NULL,
                    `recipients_raw` TEXT NOT NULL,
                    `body_text` TEXT NOT NULL,
                    `scheme` TEXT NOT NULL,
                    `subscription_id` INTEGER NOT NULL,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_compose_drafts_recipient_key` ON `compose_drafts` (`recipient_key`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_compose_drafts_updated_at_epoch_millis` ON `compose_drafts` (`updated_at_epoch_millis`)",
            )
        }
    }

    val allMigrations: Array<Migration> = arrayOf(MIGRATION_1_2)
}

@Database(
    entities = [
        AppMetadataEntity::class,
        InboundPduJournalEntity::class,
        OutboundQueueEntity::class,
        ThreadSummaryEntity::class,
        ComposeDraftEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class PrivateSmsDatabase : RoomDatabase() {
    abstract fun appMetadataDao(): AppMetadataDao
    abstract fun inboundPduJournalDao(): InboundPduJournalDao
    abstract fun outboundQueueDao(): OutboundQueueDao
    abstract fun threadSummaryDao(): ThreadSummaryDao
    abstract fun composeDraftDao(): ComposeDraftDao
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    internal fun isAndroidArtRuntime(): Boolean =
        System.getProperty("java.vm.name").orEmpty().equals("Dalvik", ignoreCase = true)

    private fun isRobolectricRuntime(): Boolean =
        Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

    fun buildDatabase(
        context: Context,
        keyProvider: DatabaseKeyProvider,
        databaseName: String = DatabaseMigrations.DATABASE_NAME,
        openHelperFactoryOverride: SupportSQLiteOpenHelper.Factory? = null,
    ): PrivateSmsDatabase {
        require(!keyProvider.policy.userAuthenticationRequired) {
            "Refusing to open SQLCipher database with an authentication-bound master key."
        }
        val builder = Room.databaseBuilder(
            context,
            PrivateSmsDatabase::class.java,
            databaseName,
        ).addMigrations(*DatabaseMigrations.allMigrations)

        when {
            openHelperFactoryOverride != null -> {
                builder.openHelperFactory(openHelperFactoryOverride)
            }
            isAndroidArtRuntime() -> {
                System.loadLibrary("sqlcipher")
                val rawKeyBytes = keyProvider.getOrCreateDatabaseKey()
                val sqlCipherFactory = SupportOpenHelperFactory(rawKeyBytes)
                builder.openHelperFactory(sqlCipherFactory)
            }
        }
        return builder.build()
    }

    @Provides
    @Singleton
    fun providePrivateSmsDatabase(
        @ApplicationContext context: Context,
        keyProvider: DatabaseKeyProvider,
    ): PrivateSmsDatabase = buildDatabase(context = context, keyProvider = keyProvider)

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
    fun provideInboundPduJournalDao(database: PrivateSmsDatabase): InboundPduJournalDao =
        database.inboundPduJournalDao()

    @Provides
    fun provideOutboundQueueDao(database: PrivateSmsDatabase): OutboundQueueDao =
        database.outboundQueueDao()

    @Provides
    fun provideThreadSummaryDao(database: PrivateSmsDatabase): ThreadSummaryDao =
        database.threadSummaryDao()

    @Provides
    fun provideComposeDraftDao(database: PrivateSmsDatabase): ComposeDraftDao =
        database.composeDraftDao()

    @Provides
    @Singleton
    fun provideScopedInboxRepository(
        database: SmsAppDatabase,
    ): ScopedInboxRepository = ScopedInboxRepository(database = database)
}
