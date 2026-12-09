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
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.rupeevault.privatesms.core.database.FinancialAccountEntity
import com.rupeevault.privatesms.core.database.FinancialTransactionEntity
import com.rupeevault.privatesms.core.database.PassbookTypeConverters
import com.rupeevault.privatesms.core.database.SmartReminderEntity
import com.rupeevault.privatesms.core.database.SmsMessageMetaEntity
import com.rupeevault.privatesms.core.database.UserTransactionOverrideEntity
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

    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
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
                CREATE TABLE IF NOT EXISTS `passbook_entries` (
                    `entryId` TEXT NOT NULL,
                    `sourceMessageId` TEXT NOT NULL,
                    `deduplicationKey` TEXT NOT NULL,
                    `senderHeader` TEXT NOT NULL,
                    `direction` TEXT NOT NULL,
                    `amountPaise` INTEGER NOT NULL,
                    `amountFormatted` TEXT NOT NULL,
                    `currency` TEXT NOT NULL,
                    `accountOrCardLast4` TEXT,
                    `merchantOrPayee` TEXT,
                    `availableBalancePaise` INTEGER,
                    `referenceId` TEXT,
                    `ruleId` TEXT NOT NULL,
                    `timestampEpochMs` INTEGER NOT NULL,
                    PRIMARY KEY(`entryId`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_passbook_entries_sourceMessageId` ON `passbook_entries` (`sourceMessageId`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_passbook_entries_deduplicationKey` ON `passbook_entries` (`deduplicationKey`)",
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
        }
    }

    val allMigrations: Array<Migration> = arrayOf(MIGRATION_1_2)
}

@Database(
    entities = [
        AppMetadataEntity::class,
        ScopedMoveRuleEntity::class,
        SingleMessageOverrideEntity::class,
        ClassificationAuditEntity::class,
        PassbookEntryEntity::class,
        SmsMessageMetaEntity::class,
        FinancialAccountEntity::class,
        FinancialTransactionEntity::class,
        UserTransactionOverrideEntity::class,
        SmartReminderEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
@TypeConverters(PassbookTypeConverters::class)
abstract class PrivateSmsDatabase : RoomDatabase() {
    abstract fun appMetadataDao(): AppMetadataDao
    abstract fun scopedMoveRuleDao(): ScopedMoveRuleDao
    abstract fun singleMessageOverrideDao(): SingleMessageOverrideDao
    abstract fun classificationAuditDao(): ClassificationAuditDao
    abstract fun passbookDao(): PassbookDao
    abstract fun passbookLedgerDao(): PassbookLedgerDao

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
    @Provides
    @Singleton
    fun providePrivateSmsDatabase(
        @ApplicationContext context: Context,
        keyProvider: DatabaseKeyProvider,
    ): PrivateSmsDatabase {
        require(!keyProvider.policy.userAuthenticationRequired) {
            "Refusing to open SQLCipher database with an authentication-bound master key."
        }
        val builder = Room.databaseBuilder(
            context,
            PrivateSmsDatabase::class.java,
            DatabaseMigrations.DATABASE_NAME,
        ).addMigrations(*DatabaseMigrations.allMigrations)

        if (Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
            return builder.allowMainThreadQueries().build()
        }

        System.loadLibrary("sqlcipher")
        val rawKeyBytes = keyProvider.getOrCreateDatabaseKey()
        val sqlCipherFactory = SupportOpenHelperFactory(rawKeyBytes)
        return builder
            .openHelperFactory(sqlCipherFactory)
            .build()
    }

    @Provides
    fun provideAppMetadataDao(database: PrivateSmsDatabase): AppMetadataDao = database.appMetadataDao()

    @Provides
    fun provideScopedMoveRuleDao(database: PrivateSmsDatabase): ScopedMoveRuleDao = database.scopedMoveRuleDao()

    @Provides
    fun provideSingleMessageOverrideDao(database: PrivateSmsDatabase): SingleMessageOverrideDao =
        database.singleMessageOverrideDao()

    @Provides
    fun provideClassificationAuditDao(database: PrivateSmsDatabase): ClassificationAuditDao =
        database.classificationAuditDao()

    @Provides
    fun providePassbookDao(database: PrivateSmsDatabase): PassbookDao = database.passbookDao()

    @Provides
    fun providePassbookLedgerDao(database: PrivateSmsDatabase): PassbookLedgerDao = database.passbookLedgerDao()
}
