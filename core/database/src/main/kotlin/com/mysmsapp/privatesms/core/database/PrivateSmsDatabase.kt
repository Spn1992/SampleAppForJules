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
                CREATE TABLE IF NOT EXISTS `settled_financial_accounts` (
                    `account_id` TEXT NOT NULL,
                    `institution` TEXT NOT NULL,
                    `display_name` TEXT NOT NULL,
                    `account_kind` TEXT NOT NULL,
                    `last4` TEXT NOT NULL,
                    `reported_balance_paise` INTEGER,
                    `available_credit_limit_paise` INTEGER,
                    `cycle_card_spend_paise` INTEGER NOT NULL,
                    `last_sms_epoch_millis` INTEGER NOT NULL,
                    `last_sms_id` TEXT NOT NULL,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`account_id`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE UNIQUE INDEX IF NOT EXISTS `index_settled_financial_accounts_institution_account_kind_last4`
                ON `settled_financial_accounts` (`institution`, `account_kind`, `last4`)
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `settled_financial_transactions` (
                    `id` TEXT NOT NULL,
                    `source_sms_id` TEXT NOT NULL,
                    `paired_source_sms_id` TEXT,
                    `account_id` TEXT NOT NULL,
                    `institution` TEXT NOT NULL,
                    `account_kind` TEXT NOT NULL,
                    `last4` TEXT NOT NULL,
                    `counterparty_last4` TEXT,
                    `vpa_handle` TEXT,
                    `merchant_display_name` TEXT NOT NULL,
                    `merchant_normalized` TEXT NOT NULL,
                    `amount_paise` INTEGER NOT NULL,
                    `settled_reference_id` TEXT NOT NULL,
                    `settled_reference_kind` TEXT NOT NULL,
                    `classification` TEXT NOT NULL,
                    `review_status` TEXT NOT NULL,
                    `review_candidate_kind` TEXT NOT NULL,
                    `applied_rule_key` TEXT,
                    `reported_balance_after_paise` INTEGER,
                    `available_limit_after_paise` INTEGER,
                    `occurred_at_epoch_millis` INTEGER NOT NULL,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE UNIQUE INDEX IF NOT EXISTS `index_settled_financial_transactions_source_sms_id`
                ON `settled_financial_transactions` (`source_sms_id`)
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_settled_financial_transactions_settled_reference_id`
                ON `settled_financial_transactions` (`settled_reference_id`)
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_settled_financial_transactions_review_status_occurred_at_epoch_millis`
                ON `settled_financial_transactions` (`review_status`, `occurred_at_epoch_millis`)
                """.trimIndent(),
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `passbook_tag_rules` (
                    `rule_key` TEXT NOT NULL,
                    `match_type` TEXT NOT NULL,
                    `normalized_pattern` TEXT NOT NULL,
                    `action` TEXT NOT NULL,
                    `target_institution_label` TEXT,
                    `created_at_epoch_millis` INTEGER NOT NULL,
                    `updated_at_epoch_millis` INTEGER NOT NULL,
                    PRIMARY KEY(`rule_key`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE UNIQUE INDEX IF NOT EXISTS `index_passbook_tag_rules_match_type_normalized_pattern`
                ON `passbook_tag_rules` (`match_type`, `normalized_pattern`)
                """.trimIndent(),
            )
        }
    }

    val allMigrations: Array<Migration> = arrayOf(MIGRATION_1_2)
}

@Database(
    entities = [
        AppMetadataEntity::class,
        SettledAccountRefEntity::class,
        SettledFinancialTransactionEntity::class,
        PassbookTagRuleEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class PrivateSmsDatabase : RoomDatabase() {
    abstract fun appMetadataDao(): AppMetadataDao
    abstract fun settledPassbookDao(): SettledPassbookDao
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
    fun provideSettledPassbookDao(database: PrivateSmsDatabase): SettledPassbookDao = database.settledPassbookDao()

    @Provides
    @Singleton
    fun provideSettledPassbookRepository(dao: SettledPassbookDao): SettledPassbookRepository =
        SettledPassbookRepository(dao)

    @Provides
    @Singleton
    fun provideScopedInboxRepository(
        database: SmsAppDatabase,
    ): ScopedInboxRepository = ScopedInboxRepository(database = database)
}
