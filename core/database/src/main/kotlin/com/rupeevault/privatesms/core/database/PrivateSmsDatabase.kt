package com.rupeevault.privatesms.core.database

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverters
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import kotlinx.coroutines.flow.Flow
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Dao
interface PassbookDao {
    @Upsert
    suspend fun upsertSmsMessages(messages: List<SmsMessageMetaEntity>)

    @Upsert
    suspend fun upsertAccounts(accounts: List<FinancialAccountEntity>)

    @Upsert
    suspend fun upsertTransactions(transactions: List<FinancialTransactionEntity>)

    @Upsert
    suspend fun upsertReminders(reminders: List<SmartReminderEntity>)

    @Upsert
    suspend fun upsertUserOverride(override: UserTransactionOverrideEntity)

    @Query("SELECT * FROM sms_message_meta ORDER BY timestampEpochMillis DESC")
    fun observeAllMessages(): Flow<List<SmsMessageMetaEntity>>

    @Query("SELECT * FROM sms_message_meta ORDER BY timestampEpochMillis DESC")
    suspend fun getAllMessagesSnapshot(): List<SmsMessageMetaEntity>

    @Query(
        """
        SELECT * FROM sms_message_meta
        WHERE previewBody LIKE '%' || :query || '%' COLLATE NOCASE
           OR senderAddress LIKE '%' || :query || '%' COLLATE NOCASE
           OR smsId LIKE '%' || :query || '%' COLLATE NOCASE
        ORDER BY timestampEpochMillis DESC
        """
    )
    fun searchMessages(query: String): Flow<List<SmsMessageMetaEntity>>

    @Query(
        """
        SELECT * FROM sms_message_meta
        WHERE senderAddress = :senderAddress COLLATE NOCASE
        ORDER BY timestampEpochMillis ASC
        """
    )
    fun observeMessagesBySender(senderAddress: String): Flow<List<SmsMessageMetaEntity>>

    @Query("SELECT * FROM financial_accounts ORDER BY accountKind ASC, displayName ASC")
    fun observeAccounts(): Flow<List<FinancialAccountEntity>>

    @Query("SELECT * FROM financial_transactions ORDER BY occurredAtEpochMillis DESC")
    fun observeTransactions(): Flow<List<FinancialTransactionEntity>>

    @Query("SELECT * FROM user_transaction_overrides")
    fun observeUserOverrides(): Flow<List<UserTransactionOverrideEntity>>

    @Query("SELECT * FROM smart_reminders ORDER BY dueAtEpochMillis ASC")
    fun observeReminders(): Flow<List<SmartReminderEntity>>

    @Query("SELECT * FROM financial_transactions ORDER BY occurredAtEpochMillis DESC")
    suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity>

    @Query("SELECT * FROM user_transaction_overrides")
    suspend fun getOverridesSnapshot(): List<UserTransactionOverrideEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSearchIndex(entries: List<SmsSearchFtsEntity>)

    @Query("DELETE FROM sms_search_fts")
    suspend fun clearSearchIndex()

    @Query(
        """
        SELECT sms_message_meta.* FROM sms_message_meta
        INNER JOIN sms_search_fts ON sms_message_meta.smsId = sms_search_fts.smsId
        WHERE sms_search_fts MATCH :ftsQuery
        ORDER BY sms_message_meta.timestampEpochMillis DESC
        """
    )
    suspend fun searchMessagesFts(ftsQuery: String): List<SmsMessageMetaEntity>

    @Query(
        """
        UPDATE smart_reminders
        SET confirmationStatus = :confirmationStatus, state = :state, updatedAt = :updatedAt
        WHERE reminderId = :reminderId
        """
    )
    suspend fun updateReminderConfirmation(
        reminderId: String,
        confirmationStatus: String,
        state: String,
        updatedAt: Long
    )

    @Transaction
    suspend fun replaceDerivedSnapshot(
        messages: List<SmsMessageMetaEntity>,
        accounts: List<FinancialAccountEntity>,
        transactions: List<FinancialTransactionEntity>,
        reminders: List<SmartReminderEntity>,
        searchEntries: List<SmsSearchFtsEntity> = emptyList()
    ) {
        upsertSmsMessages(messages)
        upsertAccounts(accounts)
        upsertTransactions(transactions)
        upsertReminders(reminders)
        if (searchEntries.isNotEmpty()) {
            clearSearchIndex()
            upsertSearchIndex(searchEntries)
        }
    }
}

@Database(
    entities = [
        SmsMessageMetaEntity::class,
        FinancialAccountEntity::class,
        FinancialTransactionEntity::class,
        UserTransactionOverrideEntity::class,
        SmartReminderEntity::class,
        SmsSearchFtsEntity::class
    ],
    version = 3,
    exportSchema = false
)
@TypeConverters(PassbookTypeConverters::class)
abstract class PrivateSmsDatabase : RoomDatabase() {
    abstract fun passbookDao(): PassbookDao

    companion object {
        private const val DB_NAME = "rupeevault_passbook_encrypted.db"

        /**
         * Explicit Room migration preserving user data (SPEC.md Section 6:
         * never use fallbackToDestructiveMigration in production).
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE financial_transactions ADD COLUMN pairedSourceSmsId TEXT DEFAULT NULL"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS `sms_search_fts` USING FTS4(
                        `smsId` TEXT NOT NULL,
                        `senderAddress` TEXT NOT NULL,
                        `body` TEXT NOT NULL,
                        `amountText` TEXT NOT NULL,
                        `rrn` TEXT NOT NULL,
                        `umn` TEXT NOT NULL,
                        `category` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `smart_reminders_v3` (
                        `reminderId` TEXT NOT NULL,
                        `sourceSmsId` TEXT NOT NULL,
                        `linkedTransactionId` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `provider` TEXT NOT NULL,
                        `amountPaise` INTEGER NOT NULL,
                        `dueAtEpochMillis` INTEGER NOT NULL,
                        `umnOrMandateRef` TEXT,
                        `accountLast4` TEXT,
                        `state` TEXT NOT NULL,
                        `category` TEXT NOT NULL DEFAULT 'AUTOPAY',
                        `confirmationStatus` TEXT NOT NULL DEFAULT 'AUTO_CREATED',
                        `referenceCode` TEXT,
                        `subtitle` TEXT,
                        `confidence` REAL NOT NULL DEFAULT 0.95,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`reminderId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `smart_reminders_v3` (
                        `reminderId`, `sourceSmsId`, `linkedTransactionId`, `title`, `provider`,
                        `amountPaise`, `dueAtEpochMillis`, `umnOrMandateRef`, `accountLast4`,
                        `state`, `createdAt`, `updatedAt`
                    )
                    SELECT
                        `reminderId`, `sourceSmsId`, `linkedTransactionId`, `title`, `provider`,
                        `amountPaise`, `dueAtEpochMillis`, `umnOrMandateRef`, `accountLast4`,
                        `state`, `createdAt`, `updatedAt`
                    FROM `smart_reminders`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `smart_reminders`")
                db.execSQL("ALTER TABLE `smart_reminders_v3` RENAME TO `smart_reminders`")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_smart_reminders_linkedTransactionId` ON `smart_reminders` (`linkedTransactionId`)"
                )
            }
        }

        fun buildEncrypted(
            context: Context,
            openHelperFactory: SupportSQLiteOpenHelper.Factory? = null
        ): PrivateSmsDatabase {
            val factory = openHelperFactory ?: run {
                System.loadLibrary("sqlcipher")
                val passphrase = SqlCipherKeyManager(context).getOrCreateDatabaseKey()
                SupportOpenHelperFactory(passphrase)
            }
            return Room.databaseBuilder(context, PrivateSmsDatabase::class.java, DB_NAME)
                .openHelperFactory(factory)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
        }
    }
}

/**
 * Wraps a CSPRNG 256-bit SQLCipher database key using an Android Keystore AES-256-GCM master key.
 *
 * Security guardrail (SPEC.md Section 5.1.2):
 * The Keystore wrapping key intentionally sets `setUserAuthenticationRequired(false)` so biometric
 * re-enrollment never triggers `KeyPermanentlyInvalidatedException` or destroys user database data.
 */
class SqlCipherKeyManager(
    private val context: Context
) {
    private val prefs by lazy {
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
    }

    fun getOrCreateDatabaseKey(): ByteArray {
        val existingCiphertext = prefs.getString(KEY_WRAPPED_DB_SECRET, null)
        val existingIv = prefs.getString(KEY_WRAPPED_DB_IV, null)
        val wrappingKey = getOrCreateKeystoreKey()

        if (existingCiphertext != null && existingIv != null) {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                wrappingKey,
                GCMParameterSpec(GCM_TAG_BITS, Base64.decode(existingIv, Base64.NO_WRAP))
            )
            return cipher.doFinal(Base64.decode(existingCiphertext, Base64.NO_WRAP))
        }

        val rawDbKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey)
        val wrapped = cipher.doFinal(rawDbKey)

        prefs.edit()
            .putString(KEY_WRAPPED_DB_SECRET, Base64.encodeToString(wrapped, Base64.NO_WRAP))
            .putString(KEY_WRAPPED_DB_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()

        return rawDbKey
    }

    private fun getOrCreateKeystoreKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(KEYSTORE_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "rupeevault_sqlcipher_master_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val PREFS_FILE = "rupeevault_key_envelope"
        private const val KEY_WRAPPED_DB_SECRET = "wrapped_db_secret"
        private const val KEY_WRAPPED_DB_IV = "wrapped_db_iv"
    }
}
