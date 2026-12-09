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

    val allMigrations: Array<Migration> = arrayOf(MIGRATION_1_2)
}

@Database(
    entities = [
        AppMetadataEntity::class,
        IndexedMessageEntity::class,
        IndexedMessageFtsEntity::class,
        MessageExtractorStampEntity::class,
        IndexingCheckpointEntity::class,
        ExtractedOtpEntity::class,
        GeneralSmartReminderEntity::class,
        PipelinePassbookOverrideEntity::class,
        ScopedMoveRuleEntity::class,
        SingleMessageOverrideEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class PrivateSmsDatabase : RoomDatabase() {
    abstract fun appMetadataDao(): AppMetadataDao
    abstract fun indexedMessageDao(): IndexedMessageDao

    companion object {
        fun buildInMemoryForTest(context: Context): PrivateSmsDatabase =
            Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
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
    fun provideIndexedMessageDao(database: PrivateSmsDatabase): IndexedMessageDao =
        database.indexedMessageDao()

    @Provides
    @Singleton
    fun provideScopedInboxRepository(
        database: SmsAppDatabase,
    ): ScopedInboxRepository = ScopedInboxRepository(database = database)
}
