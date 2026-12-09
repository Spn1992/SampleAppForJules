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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface PassbookDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSmsMessages(messages: List<SmsMessageMetaEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAccounts(accounts: List<FinancialAccountEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTransactions(transactions: List<FinancialTransactionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReminders(reminders: List<SmartReminderEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUserOverride(override: UserTransactionOverrideEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUserOverrides(overrides: List<UserTransactionOverrideEntity>)

    @Query("SELECT * FROM sms_message_meta ORDER BY timestampEpochMillis DESC")
    fun observeAllMessages(): Flow<List<SmsMessageMetaEntity>>

    @Query("SELECT * FROM sms_message_meta ORDER BY timestampEpochMillis DESC")
    suspend fun getMessagesSnapshot(): List<SmsMessageMetaEntity>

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
