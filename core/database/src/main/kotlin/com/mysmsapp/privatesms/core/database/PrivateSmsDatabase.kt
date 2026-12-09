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
 * Explicit Room migration registry for [PrivateSmsDatabase].
 * Per SPEC.md Section 6: NEVER call fallbackToDestructiveMigration — user data must always survive upgrades.
 */
object DatabaseMigrations {
    const val DATABASE_NAME = "privatesms_encrypted.db"
    const val ALLOW_DESTRUCTIVE_MIGRATION = false

    /**
     * Migrates [PrivateSmsDatabase] from v1 (`app_metadata`) to v2 by adding the scoped move rules,
     * single-message overrides, and privacy-safe classification audit tables consolidated from
     * the retired SmsAppDatabase.
     */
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
    ],
    version = 2,
    exportSchema = true,
)
abstract class PrivateSmsDatabase : RoomDatabase() {
    abstract fun appMetadataDao(): AppMetadataDao
    abstract fun scopedMoveRuleDao(): ScopedMoveRuleDao
    abstract fun singleMessageOverrideDao(): SingleMessageOverrideDao
    abstract fun classificationAuditDao(): ClassificationAuditDao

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

    private fun <T : RoomDatabase> openEncryptedDatabase(
        context: Context,
        keyProvider: DatabaseKeyProvider,
        klass: Class<T>,
        databaseName: String,
        migrations: Array<Migration>,
    ): T {
        require(!keyProvider.policy.userAuthenticationRequired) {
            "Refusing to open SQLCipher database with an authentication-bound master key."
        }
        if (isRobolectricRuntime()) {
            return Room.inMemoryDatabaseBuilder(context, klass)
                .allowMainThreadQueries()
                .addMigrations(*migrations)
                .build()
        }
        System.loadLibrary("sqlcipher")
        val rawKeyBytes = keyProvider.getOrCreateDatabaseKey()
        val sqlCipherFactory = SupportOpenHelperFactory(rawKeyBytes)
        return Room.databaseBuilder(context, klass, databaseName)
            .openHelperFactory(sqlCipherFactory)
            .addMigrations(*migrations)
            .build()
    }

    @Provides
    @Singleton
    fun providePrivateSmsDatabase(
        @ApplicationContext context: Context,
        keyProvider: DatabaseKeyProvider,
    ): PrivateSmsDatabase = openEncryptedDatabase(
        context = context,
        keyProvider = keyProvider,
        klass = PrivateSmsDatabase::class.java,
        databaseName = DatabaseMigrations.DATABASE_NAME,
        migrations = DatabaseMigrations.allMigrations,
    )

    @Provides
    @Singleton
    fun providePassbookDatabase(
        @ApplicationContext context: Context,
        keyProvider: DatabaseKeyProvider,
    ): PassbookDatabase = openEncryptedDatabase(
        context = context,
        keyProvider = keyProvider,
        klass = PassbookDatabase::class.java,
        databaseName = PassbookDatabaseMigrations.DATABASE_NAME,
        migrations = PassbookDatabaseMigrations.allMigrations,
    )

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
    fun providePassbookDao(database: PassbookDatabase): PassbookDao = database.passbookDao()

    @Provides
    @Singleton
    fun provideScopedInboxRepository(
        database: PrivateSmsDatabase,
    ): ScopedInboxRepository = ScopedInboxRepository(database = database)
}
