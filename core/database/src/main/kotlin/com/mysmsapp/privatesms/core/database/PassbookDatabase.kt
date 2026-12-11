package com.mysmsapp.privatesms.core.database

import android.content.Context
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
import kotlinx.coroutines.flow.Flow

@Dao
interface PassbookDao {
    @Upsert
    suspend fun upsertSmsMessages(messages: List<SmsMessageMetaEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSmsMessagesIgnore(messages: List<SmsMessageMetaEntity>)

    @Upsert
    suspend fun upsertAccounts(accounts: List<FinancialAccountEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAccountsIgnore(accounts: List<FinancialAccountEntity>)

    @Upsert
    suspend fun upsertTransactions(transactions: List<FinancialTransactionEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTransactionsIgnore(transactions: List<FinancialTransactionEntity>)

    @Upsert
    suspend fun upsertReminders(reminders: List<SmartReminderEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRemindersIgnore(reminders: List<SmartReminderEntity>)

    @Upsert
    suspend fun upsertUserOverride(override: UserTransactionOverrideEntity)

    @Upsert
    suspend fun upsertUserOverrides(overrides: List<UserTransactionOverrideEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertUserOverridesIgnore(overrides: List<UserTransactionOverrideEntity>)

    @Query("DELETE FROM financial_transactions WHERE sourceSmsId = :sourceSmsId")
    suspend fun deleteTransactionsBySourceSmsId(sourceSmsId: String)

    @Query("SELECT * FROM sms_message_meta ORDER BY timestampEpochMillis DESC")
    fun observeAllMessages(): Flow<List<SmsMessageMetaEntity>>

    @Query("SELECT * FROM sms_message_meta ORDER BY timestampEpochMillis DESC")
    suspend fun getMessagesSnapshot(): List<SmsMessageMetaEntity>

    @Query("SELECT * FROM sms_message_meta ORDER BY timestampEpochMillis DESC")
    suspend fun getAllMessagesSnapshot(): List<SmsMessageMetaEntity>

    @Query(
        """
        SELECT * FROM sms_message_meta
        WHERE category = :category
        ORDER BY timestampEpochMillis DESC
        """
    )
    suspend fun getMessagesByCategorySnapshot(category: String): List<SmsMessageMetaEntity>

    @Query(
        """
        SELECT smsId FROM sms_message_meta
        WHERE smsId > :afterSmsId
        ORDER BY smsId ASC
        LIMIT :limit
        """
    )
    suspend fun getSmsIdsPage(afterSmsId: String, limit: Int): List<String>

    @Query(
        """
        SELECT COUNT(*) FROM sms_message_meta
        WHERE smsId IN (:smsIds) AND category = :category
        """
    )
    suspend fun countMessagesByIdsAndCategory(smsIds: List<String>, category: String): Int

    @Query("DELETE FROM smart_reminders WHERE sourceSmsId IN (:smsIds)")
    suspend fun deleteRemindersBySourceSmsIds(smsIds: List<String>): Int

    @Query("DELETE FROM financial_transactions WHERE sourceSmsId IN (:smsIds) OR pairedSourceSmsId IN (:smsIds)")
    suspend fun deleteTransactionsBySourceSmsIds(smsIds: List<String>): Int

    @Query("DELETE FROM sms_message_meta WHERE smsId IN (:smsIds)")
    suspend fun deleteSmsMessagesByIds(smsIds: List<String>): Int

    @Query(
        """
        DELETE FROM financial_accounts
        WHERE accountId NOT IN (SELECT DISTINCT accountId FROM financial_transactions)
        """
    )
    suspend fun deleteOrphanedAccounts(): Int

    @Query("DELETE FROM smart_reminders")
    suspend fun clearReminders(): Int

    @Query("DELETE FROM financial_transactions")
    suspend fun clearTransactions(): Int

    @Query("DELETE FROM financial_accounts")
    suspend fun clearAccounts(): Int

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

    @Query("SELECT * FROM financial_accounts ORDER BY accountKind ASC, displayName ASC")
    suspend fun getAccountsSnapshot(): List<FinancialAccountEntity>

    @Query("SELECT * FROM smart_reminders ORDER BY dueAtEpochMillis ASC")
    suspend fun getRemindersSnapshot(): List<SmartReminderEntity>

    @Query("SELECT * FROM financial_transactions ORDER BY occurredAtEpochMillis DESC")
    suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity>

    @Query("SELECT * FROM user_transaction_overrides")
    suspend fun getOverridesSnapshot(): List<UserTransactionOverrideEntity>

    @Query("SELECT COUNT(*) FROM sms_message_meta")
    suspend fun countMessages(): Int

    @Query("SELECT COUNT(*) FROM financial_accounts")
    suspend fun countAccounts(): Int

    @Query("SELECT COUNT(*) FROM financial_transactions")
    suspend fun countTransactions(): Int

    @Query("SELECT COUNT(*) FROM user_transaction_overrides")
    suspend fun countOverrides(): Int

    @Query("SELECT COUNT(*) FROM smart_reminders")
    suspend fun countReminders(): Int

    @Transaction
    suspend fun deleteMessagesAndDerivedByIds(smsIds: List<String>): Int {
        if (smsIds.isEmpty()) return 0
        var deletedMessages = 0
        for (chunk in smsIds.distinct().chunked(DELETE_CHUNK_SIZE)) {
            deleteRemindersBySourceSmsIds(chunk)
            deleteTransactionsBySourceSmsIds(chunk)
            deletedMessages += deleteSmsMessagesByIds(chunk)
        }
        if (deletedMessages > 0) {
            deleteOrphanedAccounts()
        }
        return deletedMessages
    }

    @Transaction
    suspend fun replaceDerivedSnapshot(
        messages: List<SmsMessageMetaEntity>,
        accounts: List<FinancialAccountEntity>,
        transactions: List<FinancialTransactionEntity>,
        reminders: List<SmartReminderEntity>,
        clearExistingDerived: Boolean = false,
    ) {
        if (messages.isNotEmpty()) {
            upsertSmsMessages(messages)
        }
        if (clearExistingDerived) {
            clearReminders()
            clearTransactions()
            clearAccounts()
        }
        if (accounts.isNotEmpty()) {
            upsertAccounts(accounts)
        }
        if (transactions.isNotEmpty()) {
            upsertTransactions(transactions)
        }
        if (reminders.isNotEmpty()) {
            upsertReminders(reminders)
        }
    }

    companion object {
        private const val DELETE_CHUNK_SIZE = 250
    }
}

/**
 * Explicit Room migration registry for [PassbookDatabase].
 * Per SPEC.md Section 6: NEVER call fallbackToDestructiveMigration — financial overrides and ledger
 * rows must always survive upgrades.
 */
object PassbookDatabaseMigrations {
    const val DATABASE_NAME = "passbook_encrypted.db"
    const val ALLOW_DESTRUCTIVE_MIGRATION = false

    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE financial_transactions ADD COLUMN pairedSourceSmsId TEXT DEFAULT NULL",
            )
        }
    }

    val allMigrations: Array<Migration> = arrayOf(MIGRATION_1_2)
}

@Database(
    entities = [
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
abstract class PassbookDatabase : RoomDatabase() {
    abstract fun passbookDao(): PassbookDao

    companion object {
        val MIGRATION_1_2: Migration = PassbookDatabaseMigrations.MIGRATION_1_2

        fun buildInMemoryForTest(context: Context): PassbookDatabase =
            Room.inMemoryDatabaseBuilder(context, PassbookDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }
}
