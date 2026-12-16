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

    @Query("SELECT COALESCE(MAX(updatedAtEpochMs), 0) FROM scoped_move_rules")
    suspend fun getMaxUpdatedAt(): Long

    @Query("DELETE FROM scoped_move_rules WHERE ruleId = :ruleId")
    suspend fun deleteRuleById(ruleId: String)

    @Query("DELETE FROM scoped_move_rules WHERE customFolderName = :folderName COLLATE NOCASE")
    suspend fun deleteRulesByCustomFolderName(folderName: String): Int

    @Query(
        """
        UPDATE scoped_move_rules
        SET customFolderName = :newFolderName, updatedAtEpochMs = :updatedAtEpochMs
        WHERE customFolderName = :oldFolderName COLLATE NOCASE
        """,
    )
    suspend fun renameCustomFolderInRules(
        oldFolderName: String,
        newFolderName: String,
        updatedAtEpochMs: Long,
    ): Int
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

    @Query("SELECT COALESCE(MAX(updatedAtEpochMs), 0) FROM single_message_overrides")
    suspend fun getMaxUpdatedAt(): Long

    @Query("DELETE FROM single_message_overrides WHERE messageId = :messageId")
    suspend fun deleteByMessageId(messageId: String)

    @Query("DELETE FROM single_message_overrides WHERE customFolderName = :folderName COLLATE NOCASE")
    suspend fun deleteByCustomFolderName(folderName: String): Int

    @Query(
        """
        UPDATE single_message_overrides
        SET customFolderName = :newFolderName, updatedAtEpochMs = :updatedAtEpochMs
        WHERE customFolderName = :oldFolderName COLLATE NOCASE
        """,
    )
    suspend fun renameCustomFolderInOverrides(
        oldFolderName: String,
        newFolderName: String,
        updatedAtEpochMs: Long,
    ): Int
}

@Dao
interface ClassificationAuditDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(records: List<ClassificationAuditEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(records: List<ClassificationAuditEntity>)

    @Query("SELECT * FROM classification_audit_records WHERE messageId = :messageId LIMIT 1")
    suspend fun getByMessageId(messageId: String): ClassificationAuditEntity?

    @Query("SELECT * FROM classification_audit_records WHERE messageId IN (:messageIds)")
    suspend fun getByMessageIds(messageIds: List<String>): List<ClassificationAuditEntity>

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

    @Query("SELECT * FROM sms_message_meta WHERE smsId = :smsId LIMIT 1")
    suspend fun getSmsById(smsId: String): SmsMessageMetaEntity?

    @Query(
        """
        SELECT * FROM sms_message_meta
        WHERE category = :category
        ORDER BY timestampEpochMillis DESC
        """,
    )
    suspend fun getMessagesByCategorySnapshot(category: String): List<SmsMessageMetaEntity>

    @Query(
        """
        SELECT m.* FROM sms_message_meta AS m
        INNER JOIN classification_audit_records AS a
            ON a.messageId = m.smsId
        WHERE a.passbookEligible = 1
          AND a.phishingFlagged = 0
        ORDER BY m.timestampEpochMillis DESC
        """,
    )
    suspend fun getFinancialEligibleMessagesSnapshot(): List<SmsMessageMetaEntity>

    @Query(
        """
        SELECT smsId FROM sms_message_meta
        WHERE smsId > :afterSmsId
        ORDER BY smsId ASC
        LIMIT :limit
        """,
    )
    suspend fun getSmsIdsPage(
        afterSmsId: String,
        limit: Int,
    ): List<String>

    @Query(
        """
        SELECT COUNT(*) FROM sms_message_meta
        WHERE smsId IN (:smsIds) AND category = :category
        """,
    )
    suspend fun countMessagesByIdsAndCategory(
        smsIds: List<String>,
        category: String,
    ): Int

    @Query(
        """
        DELETE FROM smart_reminders
        WHERE sourceSmsId IN (:smsIds)
           OR linkedTransactionId IN (
               SELECT id FROM financial_transactions
               WHERE sourceSmsId IN (:smsIds) OR pairedSourceSmsId IN (:smsIds)
           )
        """,
    )
    suspend fun deleteRemindersBySourceSmsIds(smsIds: List<String>): Int

    @Query(
        """
        DELETE FROM user_transaction_overrides
        WHERE transactionId IN (
            SELECT id FROM financial_transactions
            WHERE sourceSmsId IN (:smsIds) OR pairedSourceSmsId IN (:smsIds)
        )
        """,
    )
    suspend fun deleteUserOverridesBySourceSmsIds(smsIds: List<String>): Int

    @Query("DELETE FROM financial_transactions WHERE sourceSmsId IN (:smsIds) OR pairedSourceSmsId IN (:smsIds)")
    suspend fun deleteTransactionsBySourceSmsIds(smsIds: List<String>): Int

    @Query("DELETE FROM financial_transactions WHERE sourceSmsId IN (:smsIds)")
    suspend fun deleteTransactionsByPrimarySourceSmsIds(smsIds: List<String>): Int

    @Query("DELETE FROM extracted_offers WHERE source_sms_id IN (:smsIds)")
    suspend fun deleteExtractedOffersBySourceSmsIds(smsIds: List<String>): Int

    @Query("DELETE FROM sms_message_meta WHERE smsId IN (:smsIds)")
    suspend fun deleteSmsMessagesByIds(smsIds: List<String>): Int

    @Query(
        """
        SELECT CASE protocol
            WHEN 'SMS' THEN 'sms:' || suppressed_provider_id
            WHEN 'MMS' THEN 'mms:' || suppressed_provider_id
        END
        FROM suppression_tombstone
        WHERE ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
        """,
    )
    suspend fun getAllSuppressedPassbookSmsIds(): List<String>

    @Query(
        """
        SELECT smsId FROM sms_message_meta
        WHERE smsId IN (
            SELECT CASE protocol
                WHEN 'SMS' THEN 'sms:' || suppressed_provider_id
                WHEN 'MMS' THEN 'mms:' || suppressed_provider_id
            END
            FROM suppression_tombstone
            WHERE ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
        )
        """,
    )
    suspend fun getHiddenSuppressedSmsIds(): List<String>

    @Query(
        """
        DELETE FROM financial_accounts
        WHERE accountId NOT IN (SELECT DISTINCT accountId FROM financial_transactions)
        """,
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
        """,
    )
    fun searchMessages(query: String): Flow<List<SmsMessageMetaEntity>>

    @Query(
        """
        SELECT * FROM sms_message_meta
        WHERE senderAddress = :senderAddress COLLATE NOCASE
        ORDER BY timestampEpochMillis ASC
        """,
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

    @Transaction
    suspend fun deleteMessagesAndDerivedByIds(smsIds: List<String>): Int {
        if (smsIds.isEmpty()) return 0
        var deletedMessages = 0
        var deletedTransactions = 0
        for (chunk in smsIds.distinct().chunked(DELETE_CHUNK_SIZE)) {
            deleteExtractedOffersBySourceSmsIds(chunk)
            deleteRemindersBySourceSmsIds(chunk)
            deleteUserOverridesBySourceSmsIds(chunk)
            deletedTransactions += deleteTransactionsBySourceSmsIds(chunk)
            deletedMessages += deleteSmsMessagesByIds(chunk)
        }
        if (deletedMessages > 0 || deletedTransactions > 0) {
            deleteOrphanedAccounts()
        }
        return deletedMessages
    }

    @Transaction
    suspend fun pruneHiddenSuppressedMessages(): Int {
        val hiddenIds = getHiddenSuppressedSmsIds()
        return deleteMessagesAndDerivedByIds(hiddenIds)
    }

    @Transaction
    suspend fun replaceDerivedSnapshot(
        messages: List<SmsMessageMetaEntity>,
        accounts: List<FinancialAccountEntity>,
        transactions: List<FinancialTransactionEntity>,
        reminders: List<SmartReminderEntity>,
        clearExistingDerived: Boolean = false,
    ) {
        val suppressedIds = getAllSuppressedPassbookSmsIds().toSet()
        if (suppressedIds.isNotEmpty()) {
            pruneHiddenSuppressedMessages()
        }
        val filteredMessages =
            if (suppressedIds.isEmpty()) {
                messages
            } else {
                messages.filter { it.smsId !in suppressedIds }
            }
        val filteredTransactions =
            if (suppressedIds.isEmpty()) {
                transactions
            } else {
                transactions.filter {
                    it.sourceSmsId !in suppressedIds &&
                        (it.pairedSourceSmsId == null || it.pairedSourceSmsId !in suppressedIds)
                }
            }
        val filteredReminders =
            if (suppressedIds.isEmpty()) {
                reminders
            } else {
                reminders.filter { it.sourceSmsId !in suppressedIds }
            }
        val activeAccountIds = filteredTransactions.map { it.accountId }.toSet()
        val filteredAccounts =
            if (suppressedIds.isEmpty()) {
                accounts
            } else {
                accounts.filter { it.accountId in activeAccountIds }
            }

        if (filteredMessages.isNotEmpty()) {
            upsertSmsMessages(filteredMessages)
        }
        if (clearExistingDerived) {
            clearReminders()
            clearTransactions()
            clearAccounts()
        }
        if (filteredAccounts.isNotEmpty()) {
            upsertAccounts(filteredAccounts)
        }
        if (filteredTransactions.isNotEmpty()) {
            upsertTransactions(filteredTransactions)
        }
        if (filteredReminders.isNotEmpty()) {
            upsertReminders(filteredReminders)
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

@Dao
interface ExtractedOfferDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(offers: List<ExtractedOfferEntity>)

    @Upsert
    suspend fun upsertAll(offers: List<ExtractedOfferEntity>)

    @Query(
        """
        SELECT * FROM extracted_offers
        ORDER BY
            CASE WHEN expiry_epoch_millis IS NULL THEN 1 ELSE 0 END ASC,
            expiry_epoch_millis ASC,
            received_at_epoch_millis DESC
        """,
    )
    fun observeAllOffers(): Flow<List<ExtractedOfferEntity>>

    @Query(
        """
        SELECT * FROM extracted_offers
        ORDER BY
            CASE WHEN expiry_epoch_millis IS NULL THEN 1 ELSE 0 END ASC,
            expiry_epoch_millis ASC,
            received_at_epoch_millis DESC
        """,
    )
    suspend fun getAllOffersSnapshot(): List<ExtractedOfferEntity>

    @Query("SELECT * FROM extracted_offers WHERE offer_id = :offerId LIMIT 1")
    suspend fun getById(offerId: String): ExtractedOfferEntity?

    @Query(
        """
        UPDATE extracted_offers
        SET status = :status, updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE offer_id = :offerId
        """,
    )
    suspend fun updateStatus(
        offerId: String,
        status: String,
        updatedAtEpochMillis: Long,
    ): Int

    @Query("DELETE FROM extracted_offers WHERE source_sms_id IN (:smsIds)")
    suspend fun deleteBySourceSmsIds(smsIds: List<String>): Int

    @Query("SELECT COUNT(*) FROM extracted_offers")
    suspend fun countAll(): Int
}
