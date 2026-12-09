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

    val allMigrations: Array<Migration> = emptyArray()
}

@Database(
    entities = [
        AppMetadataEntity::class,
        MessageMetaEntity::class,
        AttachmentMetaEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class PrivateSmsDatabase : RoomDatabase() {
    abstract fun appMetadataDao(): AppMetadataDao
    abstract fun mmsMetadataDao(): MmsMetadataDao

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
