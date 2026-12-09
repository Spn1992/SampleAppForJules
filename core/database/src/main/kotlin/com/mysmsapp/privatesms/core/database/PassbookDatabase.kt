package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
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

    @Upsert
    suspend fun upsertAccounts(accounts: List<FinancialAccountEntity>)

    @Upsert
    suspend fun upsertTransactions(transactions: List<FinancialTransactionEntity>)

    @Upsert
    suspend fun upsertReminders(reminders: List<SmartReminderEntity>)

    @Upsert
    suspend fun upsertUserOverride(override: UserTransactionOverrideEntity)

    @Upsert
    suspend fun upsertUserOverrides(overrides: List<UserTransactionOverrideEntity>)

    @Query("SELECT * FROM sms_message_meta ORDER BY timestampEpochMillis DESC")
    fun observeAllMessages(): Flow<List<SmsMessageMetaEntity>>

    @Query("SELECT * FROM sms_message_meta ORDER BY timestampEpochMillis DESC")
    suspend fun getMessagesSnapshot(): List<SmsMessageMetaEntity>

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

    @Query("SELECT * FROM smart_reminders ORDER BY dueAtEpochMillis ASC")
    suspend fun getRemindersSnapshot(): List<SmartReminderEntity>

    @Query("SELECT * FROM financial_transactions ORDER BY occurredAtEpochMillis DESC")
    suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity>

    @Query("SELECT * FROM user_transaction_overrides")
    suspend fun getOverridesSnapshot(): List<UserTransactionOverrideEntity>

    @Transaction
    suspend fun replaceDerivedSnapshot(
        messages: List<SmsMessageMetaEntity>,
        accounts: List<FinancialAccountEntity>,
        transactions: List<FinancialTransactionEntity>,
        reminders: List<SmartReminderEntity>,
    ) {
        upsertSmsMessages(messages)
        upsertAccounts(accounts)
        upsertTransactions(transactions)
        upsertReminders(reminders)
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
                .build()
    }
}
