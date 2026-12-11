package com.mysmsapp.privatesms.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ScopedMoveRuleDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRule(entity: ScopedMoveRuleEntity)

    @Query("SELECT * FROM scoped_move_rules WHERE normalizedSender = :normalizedSender ORDER BY updatedAtEpochMs DESC")
    suspend fun getRulesForSender(normalizedSender: String): List<ScopedMoveRuleEntity>

    @Query("SELECT * FROM scoped_move_rules ORDER BY updatedAtEpochMs DESC")
    suspend fun getAllRules(): List<ScopedMoveRuleEntity>

    @Query("SELECT * FROM scoped_move_rules ORDER BY updatedAtEpochMs DESC")
    fun observeAllRules(): Flow<List<ScopedMoveRuleEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(entities: List<ScopedMoveRuleEntity>)

    @Query("SELECT COUNT(*) FROM scoped_move_rules")
    suspend fun countAll(): Int

    @Query("DELETE FROM scoped_move_rules WHERE ruleId = :ruleId")
    suspend fun deleteRuleById(ruleId: String)
}

@Dao
interface SingleMessageOverrideDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOverride(entity: SingleMessageOverrideEntity)

    @Query("SELECT * FROM single_message_overrides")
    suspend fun getAllOverrides(): List<SingleMessageOverrideEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(entities: List<SingleMessageOverrideEntity>)

    @Query("SELECT COUNT(*) FROM single_message_overrides")
    suspend fun countAll(): Int

    @Query("DELETE FROM single_message_overrides WHERE messageId = :messageId")
    suspend fun deleteByMessageId(messageId: String)
}

@Dao
interface ClassificationAuditDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(records: List<ClassificationAuditEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(records: List<ClassificationAuditEntity>)

    @Query("SELECT * FROM classification_audit_records WHERE messageId = :messageId LIMIT 1")
    suspend fun getByMessageId(messageId: String): ClassificationAuditEntity?

    @Query("SELECT * FROM classification_audit_records WHERE visibleInAllMessages = 1 ORDER BY evaluatedAtEpochMs DESC")
    suspend fun getAllReachableInAllMessages(): List<ClassificationAuditEntity>

    @Query("SELECT COUNT(*) FROM classification_audit_records")
    suspend fun countAll(): Int
}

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

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertUserOverridesIgnore(overrides: List<UserTransactionOverrideEntity>)

    @Query("DELETE FROM financial_transactions WHERE sourceSmsId = :sourceSmsId")
    suspend fun deleteTransactionsBySourceSmsId(sourceSmsId: String)

    @Query("SELECT * FROM sms_message_meta ORDER BY timestampEpochMillis DESC")
    fun observeAllMessages(): Flow<List<SmsMessageMetaEntity>>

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

    @Query("SELECT * FROM financial_transactions ORDER BY occurredAtEpochMillis DESC")
    suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity>

    @Query("SELECT * FROM financial_accounts ORDER BY accountKind ASC, displayName ASC")
    suspend fun getAccountsSnapshot(): List<FinancialAccountEntity>

    @Query("SELECT * FROM smart_reminders ORDER BY dueAtEpochMillis ASC")
    suspend fun getRemindersSnapshot(): List<SmartReminderEntity>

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
        searchEntries: List<SmsSearchFtsEntity> = emptyList(),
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
        if (searchEntries.isNotEmpty()) {
            clearSearchIndex()
            upsertSearchIndex(searchEntries)
        }
    }

    companion object {
        private const val DELETE_CHUNK_SIZE = 250
    }
}

@Dao
interface ReminderDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(reminders: List<ReminderEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(reminder: ReminderEntity)

    @Query("SELECT * FROM reminders ORDER BY event_epoch_millis ASC")
    suspend fun getAllReminders(): List<ReminderEntity>

    @Query("DELETE FROM reminders WHERE reminder_id = :reminderId")
    suspend fun deleteById(reminderId: String)
}
