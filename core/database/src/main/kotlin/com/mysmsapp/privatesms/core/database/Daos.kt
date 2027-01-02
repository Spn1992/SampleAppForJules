package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.mysmsapp.privatesms.core.database.SuppressionSqlPredicates.OFFER_NOT_SUPPRESSED_SQL
import com.mysmsapp.privatesms.core.database.SuppressionSqlPredicates.SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

private const val SQLITE_IN_CHUNK_SIZE: Int = 500

@Dao
@Suppress("TooManyFunctions")
interface ScopedMoveRuleDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRule(entity: ScopedMoveRuleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRules(entities: List<ScopedMoveRuleEntity>)

    @Transaction
    suspend fun upsertRulesInTransaction(entities: List<ScopedMoveRuleEntity>) {
        if (entities.isEmpty()) return
        upsertRules(entities)
    }

    @Query("SELECT * FROM scoped_move_rules WHERE normalizedSender = :normalizedSender ORDER BY updatedAtEpochMs DESC")
    suspend fun getRulesForSender(normalizedSender: String): List<ScopedMoveRuleEntity>

    suspend fun getRulesForSendersRaw(normalizedSenders: List<String>): List<ScopedMoveRuleEntity> {
        if (normalizedSenders.isEmpty()) return emptyList()
        val senderSet = normalizedSenders.toHashSet()
        return getAllRules()
            .filter { it.normalizedSender in senderSet }
            .sortedByDescending { it.updatedAtEpochMs }
    }

    suspend fun getRulesForSenders(normalizedSenders: List<String>): List<ScopedMoveRuleEntity> {
        if (normalizedSenders.isEmpty()) return emptyList()
        val distinctSenders = normalizedSenders.distinct()
        if (distinctSenders.size == 1) {
            return getRulesForSender(distinctSenders.first())
        }
        if (distinctSenders.size <= SQLITE_IN_CHUNK_SIZE) {
            return getRulesForSendersRaw(distinctSenders)
        }
        return distinctSenders
            .chunked(SQLITE_IN_CHUNK_SIZE)
            .flatMap { chunk -> getRulesForSendersRaw(chunk) }
            .sortedByDescending { it.updatedAtEpochMs }
    }

    suspend fun getRuleById(ruleId: String): ScopedMoveRuleEntity? = getAllRules().firstOrNull { it.ruleId == ruleId }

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
@Suppress("TooManyFunctions")
interface SingleMessageOverrideDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOverride(entity: SingleMessageOverrideEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOverrides(entities: List<SingleMessageOverrideEntity>)

    @Transaction
    suspend fun upsertOverridesInTransaction(entities: List<SingleMessageOverrideEntity>) {
        if (entities.isEmpty()) return
        upsertOverrides(entities)
    }

    @Query("SELECT * FROM single_message_overrides")
    suspend fun getAllOverrides(): List<SingleMessageOverrideEntity>

    @Query("SELECT * FROM single_message_overrides WHERE messageId = :messageId LIMIT 1")
    suspend fun getByMessageId(messageId: String): SingleMessageOverrideEntity?

    @Query("SELECT * FROM single_message_overrides WHERE messageId IN (:messageIds)")
    suspend fun getByMessageIds(messageIds: List<String>): List<SingleMessageOverrideEntity>

    suspend fun getByMessageIdsChunked(messageIds: List<String>): List<SingleMessageOverrideEntity> {
        if (messageIds.isEmpty()) return emptyList()
        val distinctIds = messageIds.distinct()
        if (distinctIds.size <= SQLITE_IN_CHUNK_SIZE) {
            return getByMessageIds(distinctIds)
        }
        return distinctIds.chunked(SQLITE_IN_CHUNK_SIZE).flatMap { chunk -> getByMessageIds(chunk) }
    }

    @Query("SELECT messageId FROM single_message_overrides WHERE targetCategory < 'SPAM' OR targetCategory > 'SPAM'")
    suspend fun getNonSpamMessageIds(): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(entities: List<SingleMessageOverrideEntity>)

    @Query("SELECT COUNT(*) FROM single_message_overrides")
    suspend fun countAll(): Int

    @Query("SELECT COALESCE(MAX(updatedAtEpochMs), 0) FROM single_message_overrides")
    suspend fun getMaxUpdatedAt(): Long

    @Query("DELETE FROM single_message_overrides WHERE messageId = :messageId")
    suspend fun deleteByMessageId(messageId: String)

    @Query("DELETE FROM single_message_overrides WHERE messageId IN (:messageIds)")
    suspend fun deleteByMessageIds(messageIds: List<String>)

    suspend fun deleteByMessageIdsChunked(messageIds: List<String>) {
        if (messageIds.isEmpty()) return
        val distinctIds = messageIds.distinct()
        if (distinctIds.size <= SQLITE_IN_CHUNK_SIZE) {
            deleteByMessageIds(distinctIds)
            return
        }
        for (chunk in distinctIds.chunked(SQLITE_IN_CHUNK_SIZE)) {
            deleteByMessageIds(chunk)
        }
    }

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

    suspend fun getByMessageIdsChunked(messageIds: List<String>): List<ClassificationAuditEntity> {
        if (messageIds.isEmpty()) return emptyList()
        val distinctIds = messageIds.distinct()
        if (distinctIds.size <= SQLITE_IN_CHUNK_SIZE) {
            return getByMessageIds(distinctIds)
        }
        return distinctIds.chunked(SQLITE_IN_CHUNK_SIZE).flatMap { chunk -> getByMessageIds(chunk) }
    }

    @Query("SELECT * FROM classification_audit_records WHERE visibleInAllMessages = 1 ORDER BY evaluatedAtEpochMs DESC")
    suspend fun getAllReachableInAllMessages(): List<ClassificationAuditEntity>

    @Query("SELECT COUNT(*) FROM classification_audit_records")
    suspend fun countAll(): Int
}

data class TransactionTimeBoundsProjection(
    val minTimestampMillis: Long?,
    val maxTimestampMillis: Long?,
)

data class RecurringCadenceDebitProjection(
    val merchantKey: String,
    val accountId: String,
    val occurredAtEpochMillis: Long,
    val transactionId: String = "",
    val currencyCode: String = "INR",
    val amountPaise: Long = 0L,
)

data class PassbookDeltaCandidateMessageProjection(
    @Embedded
    val message: SmsMessageMetaEntity,
    val passbookEligible: Int,
)

data class SmartReminderWithAccountProjection(
    @Embedded
    val reminder: SmartReminderEntity,
    @ColumnInfo(name = "accountId")
    val accountId: String?,
)

@Dao
@Suppress("TooManyFunctions", "LargeClass")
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

    @Query("SELECT id FROM financial_transactions WHERE sourceSmsId = :sourceSmsId")
    suspend fun getTransactionIdsBySourceSmsId(sourceSmsId: String): List<String>

    @Query("SELECT id FROM financial_transactions WHERE sourceSmsId IN (:sourceSmsIds)")
    suspend fun getTransactionIdsBySourceSmsIds(sourceSmsIds: List<String>): List<String>

    @Query("DELETE FROM financial_transactions WHERE sourceSmsId = :sourceSmsId")
    suspend fun deleteTransactionsBySourceSmsId(sourceSmsId: String)

    @Query(
        """
        SELECT m.*
        FROM sms_message_meta AS m
        WHERE $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
        ORDER BY m.timestampEpochMillis DESC
        """,
    )
    fun observeAllMessages(): Flow<List<SmsMessageMetaEntity>>

    @Query(
        """
        SELECT m.*
        FROM sms_message_meta AS m
        WHERE $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
        ORDER BY m.timestampEpochMillis DESC
        LIMIT :limit
        """,
    )
    fun observeRecentMessages(limit: Int = DEFAULT_SEARCH_LIMIT): Flow<List<SmsMessageMetaEntity>>

    @Query(
        """
        SELECT m.smsId, m.senderAddress, m.previewBody, m.timestampEpochMillis, m.category, m.simSlot
        FROM sms_message_meta AS m
        WHERE $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
        ORDER BY m.timestampEpochMillis DESC
        LIMIT :limit
        """,
    )
    fun observeRecentQuarantineCandidates(limit: Int = DEFAULT_SEARCH_LIMIT): Flow<List<QuarantineCandidateMessageProjection>>

    @Query(
        """
        SELECT m.*
        FROM sms_message_meta AS m
        WHERE $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
        ORDER BY m.timestampEpochMillis DESC
        """,
    )
    suspend fun getAllMessagesSnapshot(): List<SmsMessageMetaEntity>

    @Query(
        """
        SELECT m.*
        FROM sms_message_meta AS m
        WHERE $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
        ORDER BY m.timestampEpochMillis DESC
        LIMIT :limit
        """,
    )
    suspend fun getRecentMessagesSnapshot(limit: Int): List<SmsMessageMetaEntity>

    @Query(
        """
        WITH RECURSIVE distinct_senders(senderAddress) AS (
            SELECT MIN(senderAddress)
            FROM sms_message_meta
            UNION ALL
            SELECT (
                SELECT MIN(m2.senderAddress)
                FROM sms_message_meta AS m2
                WHERE m2.senderAddress > d.senderAddress
            )
            FROM distinct_senders AS d
            WHERE d.senderAddress IS NOT NULL
        )
        SELECT d.senderAddress
        FROM distinct_senders AS d
        WHERE d.senderAddress IS NOT NULL
          AND EXISTS (
              SELECT 1
              FROM sms_message_meta AS m
              WHERE m.senderAddress = d.senderAddress
                AND $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
          )
        """,
    )
    suspend fun getDistinctSenderAddresses(): List<String>

    @Query(
        """
        SELECT m.*
        FROM sms_message_meta AS m
        LEFT JOIN classification_audit_records AS a
            ON a.messageId = m.smsId
        WHERE m.senderAddress IN (:senders)
          AND COALESCE(a.phishingFlagged, 0) = 0
          AND $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
        ORDER BY m.timestampEpochMillis DESC
        """,
    )
    suspend fun getMessagesBySendersChunk(senders: List<String>): List<SmsMessageMetaEntity>

    suspend fun getMessagesBySenders(senders: List<String>): List<SmsMessageMetaEntity> {
        if (senders.isEmpty()) return emptyList()
        val distinctSenders = senders.distinct()
        if (distinctSenders.size <= SQLITE_IN_CHUNK_SIZE) {
            return getMessagesBySendersChunk(distinctSenders)
        }
        return distinctSenders
            .chunked(SQLITE_IN_CHUNK_SIZE)
            .flatMap { chunk -> getMessagesBySendersChunk(chunk) }
            .sortedByDescending { it.timestampEpochMillis }
    }

    @Query(
        """
        SELECT m.*
        FROM sms_message_meta AS m
        WHERE m.smsId = :smsId
          AND $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
        LIMIT 1
        """,
    )
    suspend fun getSmsById(smsId: String): SmsMessageMetaEntity?

    @Query(
        """
        SELECT m.*
        FROM sms_message_meta AS m
        WHERE m.smsId IN (:smsIds)
          AND $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
        """,
    )
    suspend fun getSmsByIdsChunk(smsIds: List<String>): List<SmsMessageMetaEntity>

    suspend fun getSmsByIds(smsIds: List<String>): List<SmsMessageMetaEntity> {
        if (smsIds.isEmpty()) return emptyList()
        val distinctIds = smsIds.distinct()
        if (distinctIds.size <= SQLITE_IN_CHUNK_SIZE) {
            return getSmsByIdsChunk(distinctIds)
        }
        return distinctIds.chunked(SQLITE_IN_CHUNK_SIZE).flatMap { chunk -> getSmsByIdsChunk(chunk) }
    }

    @Query(
        """
        SELECT m.*
        FROM sms_message_meta AS m
        WHERE m.smsId = :smsId
          AND $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
        LIMIT 1
        """,
    )
    fun observeSmsById(smsId: String): Flow<SmsMessageMetaEntity?>

    @Query(
        """
        SELECT m.* FROM sms_message_meta AS m
        INNER JOIN classification_audit_records AS a
            ON a.messageId = m.smsId
        WHERE m.smsId IN (:smsIds)
          AND a.passbookEligible = 1
          AND a.phishingFlagged = 0
          AND $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
        """,
    )
    suspend fun getFinancialEligibleMessagesByIds(smsIds: List<String>): List<SmsMessageMetaEntity>

    @Query(
        """
        SELECT m.*, COALESCE(a.passbookEligible, 0) AS passbookEligible
        FROM sms_message_meta AS m
        LEFT JOIN classification_audit_records AS a
            ON a.messageId = m.smsId
        WHERE m.smsId IN (:smsIds)
          AND COALESCE(a.phishingFlagged, 0) = 0
          AND $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
        """,
    )
    suspend fun getPassbookDeltaCandidateMessagesByIds(smsIds: List<String>): List<PassbookDeltaCandidateMessageProjection>

    @Query("SELECT * FROM financial_transactions WHERE rrn IN (:rrns)")
    suspend fun getTransactionsByRrns(rrns: List<String>): List<FinancialTransactionEntity>

    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE state = 'INTERNAL_TRANSFER'
          AND accountKind = 'BANK_ACCOUNT'
          AND occurredAtEpochMillis BETWEEN :minTimestampMillis AND :maxTimestampMillis
        ORDER BY occurredAtEpochMillis ASC
        """,
    )
    suspend fun getInternalTransferBankTransactionsInWindow(
        minTimestampMillis: Long,
        maxTimestampMillis: Long,
    ): List<FinancialTransactionEntity>

    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE state = 'POSTED_EXPENSE'
          AND accountKind = 'BANK_ACCOUNT'
          AND direction IN ('DEBIT', 'CREDIT')
          AND pairedSourceSmsId IS NULL
          AND occurredAtEpochMillis BETWEEN :minTimestampMillis AND :maxTimestampMillis
        ORDER BY occurredAtEpochMillis ASC
        """,
    )
    suspend fun getBankSelfTransferCandidatesInWindow(
        minTimestampMillis: Long,
        maxTimestampMillis: Long,
    ): List<FinancialTransactionEntity>

    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE state = 'INTERNAL_TRANSFER'
          AND accountKind = 'BANK_ACCOUNT'
          AND counterpartyLast4 IN (:counterpartyLast4Values)
        """,
    )
    suspend fun getInternalTransferBankTransactionsByCounterpartyLast4(
        counterpartyLast4Values: List<String>,
    ): List<FinancialTransactionEntity>

    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE state = 'UPCOMING_MANDATE'
          AND mandateStatus = 'OPEN'
        ORDER BY occurredAtEpochMillis ASC
        """,
    )
    suspend fun getOpenUpcomingMandates(): List<FinancialTransactionEntity>

    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE state = 'UPCOMING_MANDATE'
          AND mandateStatus = 'OPEN'
        UNION ALL
        SELECT * FROM financial_transactions
        WHERE state = 'UPCOMING_MANDATE'
          AND mandateStatus = 'EXPIRED'
          AND supersededByTransactionId IS NULL
        ORDER BY occurredAtEpochMillis ASC
        """,
    )
    suspend fun getReconcilableUpcomingMandates(): List<FinancialTransactionEntity>

    @Query("SELECT COALESCE(MAX(occurredAtEpochMillis), 0) FROM financial_transactions")
    suspend fun getMaxTransactionTimestampMillis(): Long

    @Query(
        """
        SELECT COALESCE(MAX(occurredAtEpochMillis), 0)
        FROM financial_transactions
        WHERE sourceSmsId NOT IN (:excludedSourceSmsIds)
        """,
    )
    suspend fun getMaxTransactionTimestampExcludingSourceSmsIds(excludedSourceSmsIds: List<String>): Long

    @Query("SELECT DISTINCT accountId FROM financial_transactions WHERE sourceSmsId IN (:smsIds)")
    suspend fun getAccountIdsByPrimarySourceSmsIds(smsIds: List<String>): List<String>

    @Query("SELECT * FROM financial_transactions WHERE accountId IN (:accountIds)")
    suspend fun getTransactionsByAccountIds(accountIds: List<String>): List<FinancialTransactionEntity>

    @Query("SELECT * FROM financial_transactions WHERE id IN (:transactionIds)")
    suspend fun getTransactionsByIds(transactionIds: List<String>): List<FinancialTransactionEntity>

    @Query("SELECT * FROM financial_accounts WHERE accountId IN (:accountIds)")
    suspend fun getAccountsByIds(accountIds: List<String>): List<FinancialAccountEntity>

    @Query("SELECT * FROM smart_reminders WHERE reminderId IN (:reminderIds)")
    suspend fun getRemindersByIds(reminderIds: List<String>): List<SmartReminderEntity>

    @Query("DELETE FROM smart_reminders WHERE linkedTransactionId IN (:transactionIds)")
    suspend fun deleteRemindersByLinkedTransactionIds(transactionIds: List<String>): Int

    @Query(
        """
        SELECT m.* FROM classification_audit_records AS a
        CROSS JOIN sms_message_meta AS m
            ON m.smsId = a.messageId
        WHERE a.passbookEligible = 1
          AND a.phishingFlagged = 0
          AND $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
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
        SELECT sourceSmsId, pairedSourceSmsId FROM financial_transactions
        WHERE sourceSmsId IN (:smsIds)
           OR pairedSourceSmsId IN (:smsIds)
        """,
    )
    suspend fun getTransactionSourceSmsIdPairsBySmsIds(smsIds: List<String>): List<FinancialTransactionSmsIdPairProjection>

    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE sourceSmsId IN (:smsIds)
           OR pairedSourceSmsId IN (:smsIds)
        """,
    )
    suspend fun getTransactionsBySourceOrPairedSmsIds(smsIds: List<String>): List<FinancialTransactionEntity>

    @Query("SELECT DISTINCT sourceSmsId FROM smart_reminders WHERE sourceSmsId IN (:smsIds)")
    suspend fun getReminderSourceSmsIdsBySmsIds(smsIds: List<String>): List<String>

    @Query("SELECT * FROM smart_reminders WHERE sourceSmsId IN (:smsIds)")
    suspend fun getRemindersBySourceSmsIds(smsIds: List<String>): List<SmartReminderEntity>

    @Query(
        """
        SELECT COUNT(*) FROM financial_transactions
        WHERE state = 'UPCOMING_MANDATE'
          AND mandateStatus = 'SUPERSEDED'
          AND supersededByTransactionId IN (:transactionIds)
        """,
    )
    suspend fun countMandatesSupersededByTransactionIds(transactionIds: List<String>): Int

    @Query(
        """
        SELECT smsId FROM sms_message_meta
        WHERE smsId IN (:smsIds) AND category = :category
        """,
    )
    suspend fun getSmsIdsByIdsAndCategory(
        smsIds: List<String>,
        category: String,
    ): List<String>

    @Query("DELETE FROM smart_reminders WHERE sourceSmsId IN (:smsIds)")
    suspend fun deleteRemindersByDirectSourceSmsIds(smsIds: List<String>): Int

    @Query(
        """
        DELETE FROM smart_reminders
        WHERE linkedTransactionId IN (
            SELECT id FROM financial_transactions WHERE sourceSmsId IN (:smsIds)
        )
        """,
    )
    suspend fun deleteRemindersByTransactionSourceSmsIds(smsIds: List<String>): Int

    @Transaction
    suspend fun deleteRemindersBySourceSmsIds(smsIds: List<String>): Int {
        if (smsIds.isEmpty()) return 0
        return deleteRemindersByDirectSourceSmsIds(smsIds) +
            deleteRemindersByTransactionSourceSmsIds(smsIds)
    }

    @Query(
        """
        DELETE FROM user_transaction_overrides
        WHERE transactionId IN (
            SELECT id FROM financial_transactions WHERE sourceSmsId IN (:smsIds)
        )
        """,
    )
    suspend fun deleteUserOverridesByPrimarySourceSmsIds(smsIds: List<String>): Int

    @Transaction
    suspend fun deleteUserOverridesBySourceSmsIds(smsIds: List<String>): Int {
        if (smsIds.isEmpty()) return 0
        return deleteUserOverridesByPrimarySourceSmsIds(smsIds)
    }

    @Query("DELETE FROM financial_transactions WHERE sourceSmsId IN (:smsIds)")
    suspend fun deleteTransactionsByPrimarySourceSmsIds(smsIds: List<String>): Int

    @Transaction
    suspend fun deleteTransactionsBySourceSmsIds(smsIds: List<String>): Int {
        if (smsIds.isEmpty()) return 0
        return deleteTransactionsByPrimarySourceSmsIds(smsIds)
    }

    @Query(
        """
        UPDATE financial_transactions
        SET pairedSourceSmsId = NULL,
            counterpartyAccountId = NULL,
            counterpartyLast4 = NULL,
            state = CASE
                WHEN userOverridden = 0
                     AND state = 'INTERNAL_TRANSFER'
                     AND accountKind = 'BANK_ACCOUNT'
                THEN 'POSTED_EXPENSE'
                ELSE state
            END,
            direction = CASE
                WHEN userOverridden = 0
                     AND state = 'INTERNAL_TRANSFER'
                     AND accountKind = 'BANK_ACCOUNT'
                THEN 'DEBIT'
                ELSE direction
            END
        WHERE pairedSourceSmsId IN (:smsIds)
        """,
    )
    suspend fun unlinkTransactionsByPairedSourceSmsIds(smsIds: List<String>): Int

    @Transaction
    suspend fun pruneNonTransactionDerivedRowsByPrimarySourceSmsIds(smsIds: List<String>): List<String> {
        if (smsIds.isEmpty()) return emptyList()
        val affectedAccountIds = LinkedHashSet<String>()
        var deletedTransactions = 0
        for (chunk in smsIds.distinct().chunked(DELETE_CHUNK_SIZE)) {
            affectedAccountIds.addAll(getAccountIdsByPrimarySourceSmsIds(chunk))
            deleteRemindersByDirectSourceSmsIds(chunk)
            deleteRemindersByTransactionSourceSmsIds(chunk)
            deletedTransactions += deleteTransactionsByPrimarySourceSmsIds(chunk)
        }
        if (deletedTransactions > 0) {
            deleteOrphanedAccounts()
        }
        return affectedAccountIds.toList()
    }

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
        WHERE NOT EXISTS (
            SELECT 1 FROM financial_transactions AS t
            WHERE t.accountId = financial_accounts.accountId
        )
        """,
    )
    suspend fun deleteOrphanedAccounts(): Int

    @Query("DELETE FROM smart_reminders WHERE reminderId IN (:reminderIds)")
    suspend fun deleteRemindersByIds(reminderIds: List<String>): Int

    @Query("DELETE FROM financial_transactions WHERE id IN (:transactionIds)")
    suspend fun deleteTransactionsByIds(transactionIds: List<String>): Int

    @Query("DELETE FROM financial_accounts WHERE accountId IN (:accountIds)")
    suspend fun deleteAccountsByIds(accountIds: List<String>): Int

    @Query(
        """
        UPDATE financial_accounts
        SET totalCreditLimitPaise = :totalCreditLimitPaise,
            billingCycleDay = :billingCycleDay,
            updatedAt = :updatedAt
        WHERE accountId = :accountId
        """,
    )
    suspend fun updateAccountCreditCardConfig(
        accountId: String,
        totalCreditLimitPaise: Long?,
        billingCycleDay: Int?,
        updatedAt: Long,
    ): Int

    @Query(
        """
        SELECT m.*
        FROM sms_message_meta AS m
        WHERE (
            m.previewBody LIKE '%' || :query || '%' COLLATE NOCASE
            OR m.senderAddress LIKE '%' || :query || '%' COLLATE NOCASE
            OR m.smsId LIKE '%' || :query || '%' COLLATE NOCASE
        )
          AND $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
        ORDER BY m.timestampEpochMillis DESC
        LIMIT :limit
        """,
    )
    fun searchMessages(
        query: String,
        limit: Int,
    ): Flow<List<SmsMessageMetaEntity>>

    @Query(
        """
        SELECT m.*
        FROM sms_message_meta AS m
        WHERE m.senderAddress = :senderAddress COLLATE NOCASE
          AND $SMS_MESSAGE_META_NOT_SUPPRESSED_SQL
        ORDER BY m.timestampEpochMillis ASC
        """,
    )
    fun observeMessagesBySender(senderAddress: String): Flow<List<SmsMessageMetaEntity>>

    @Query("SELECT * FROM financial_accounts ORDER BY accountKind ASC, displayName ASC")
    fun observeAccounts(): Flow<List<FinancialAccountEntity>>

    @Query("SELECT * FROM financial_transactions ORDER BY occurredAtEpochMillis DESC")
    fun observeTransactions(): Flow<List<FinancialTransactionEntity>>

    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE occurredAtEpochMillis >= :startInclusiveMillis
          AND occurredAtEpochMillis < :endExclusiveMillis
        ORDER BY occurredAtEpochMillis DESC
        """,
    )
    fun observeTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<FinancialTransactionEntity>>

    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE occurredAtEpochMillis >= :startInclusiveMillis
          AND occurredAtEpochMillis < :endExclusiveMillis
          AND accountKind IN ('CREDIT_CARD', 'RUPAY_CREDIT_CARD')
          AND UPPER(currencyCode) = 'INR'
          AND (
              direction = 'DEBIT'
              OR EXISTS (
                  SELECT 1 FROM user_transaction_overrides AS o
                  WHERE o.transactionId = financial_transactions.id
                    AND o.overriddenState IN ('POSTED_EXPENSE', 'CREDIT_CARD_UPI_SPEND')
              )
          )
        ORDER BY occurredAtEpochMillis DESC
        """,
    )
    fun observeCreditCardCycleTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<FinancialTransactionEntity>>

    @Query(
        """
        SELECT
            CASE
                WHEN o.overriddenMerchantName IS NOT NULL AND TRIM(o.overriddenMerchantName) != ''
                    THEN LOWER(TRIM(o.overriddenMerchantName))
                WHEN TRIM(t.merchantNormalized) != ''
                    THEN LOWER(TRIM(t.merchantNormalized))
                WHEN TRIM(t.merchantDisplayName) != ''
                    THEN LOWER(TRIM(t.merchantDisplayName))
                ELSE LOWER(TRIM(t.merchantRaw))
            END AS merchantKey,
            t.accountId AS accountId,
            t.occurredAtEpochMillis AS occurredAtEpochMillis,
            t.id AS transactionId,
            t.currencyCode AS currencyCode,
            COALESCE(o.overriddenAmountPaise, t.amountPaise) AS amountPaise
        FROM financial_transactions AS t
        LEFT JOIN user_transaction_overrides AS o
            ON o.transactionId = t.id
        WHERE t.occurredAtEpochMillis >= :startInclusiveMillis
          AND t.occurredAtEpochMillis < :endExclusiveMillis
          AND COALESCE(o.overriddenState, t.state) IN ('POSTED_EXPENSE', 'CREDIT_CARD_UPI_SPEND')
          AND t.direction = 'DEBIT'
          AND t.amountPaise > 0
        ORDER BY t.occurredAtEpochMillis ASC
        """,
    )
    fun observeRecurringCadenceHistoryInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<RecurringCadenceDebitProjection>>

    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE state = 'UPCOMING_MANDATE'
          AND mandateStatus IN ('OPEN', 'EXPIRED')
        """,
    )
    fun observeActiveMandates(): Flow<List<FinancialTransactionEntity>>

    @Query(
        """
        SELECT
            CASE
                WHEN o.overriddenMerchantName IS NOT NULL AND TRIM(o.overriddenMerchantName) != ''
                    THEN LOWER(TRIM(o.overriddenMerchantName))
                WHEN TRIM(t.merchantNormalized) != ''
                    THEN LOWER(TRIM(t.merchantNormalized))
                WHEN TRIM(t.merchantDisplayName) != ''
                    THEN LOWER(TRIM(t.merchantDisplayName))
                ELSE LOWER(TRIM(t.merchantRaw))
            END AS merchantKey,
            t.accountId AS accountId,
            t.occurredAtEpochMillis AS occurredAtEpochMillis,
            t.id AS transactionId,
            t.currencyCode AS currencyCode,
            COALESCE(o.overriddenAmountPaise, t.amountPaise) AS amountPaise
        FROM financial_transactions AS t
        LEFT JOIN user_transaction_overrides AS o
            ON o.transactionId = t.id
        WHERE t.occurredAtEpochMillis >= :startInclusiveMillis
          AND t.occurredAtEpochMillis < :endExclusiveMillis
          AND COALESCE(o.overriddenState, t.state) IN ('POSTED_EXPENSE', 'CREDIT_CARD_UPI_SPEND')
          AND t.direction = 'DEBIT'
          AND t.amountPaise > 0
        ORDER BY t.occurredAtEpochMillis ASC
        """,
    )
    suspend fun getRecurringCadenceHistoryInWindowSnapshot(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): List<RecurringCadenceDebitProjection>

    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE (state = 'UPCOMING_MANDATE' AND mandateStatus IN ('OPEN', 'EXPIRED'))
           OR state = 'MANDATE_REGISTRATION'
        """,
    )
    suspend fun getActiveMandatesSnapshot(): List<FinancialTransactionEntity>

    @Query(
        """
        SELECT MIN(occurredAtEpochMillis) AS minTimestampMillis,
               MAX(occurredAtEpochMillis) AS maxTimestampMillis
        FROM financial_transactions
        """,
    )
    fun observeTransactionTimeBounds(): Flow<TransactionTimeBoundsProjection>

    @Query(
        """
        WITH RECURSIVE distinct_months(ts) AS (
            SELECT MIN(occurredAtEpochMillis)
            FROM financial_transactions
            WHERE occurredAtEpochMillis IS NOT NULL
            UNION ALL
            SELECT (
                SELECT MIN(t.occurredAtEpochMillis)
                FROM financial_transactions t
                WHERE t.occurredAtEpochMillis >= (
                    CAST(
                        strftime(
                            '%s',
                            strftime('%Y-%m-01 00:00:00', (distinct_months.ts + 19800000) / 1000, 'unixepoch'),
                            '+1 month'
                        ) AS INTEGER
                    ) * 1000 - 19800000
                )
            )
            FROM distinct_months
            WHERE distinct_months.ts IS NOT NULL
        )
        SELECT strftime('%Y-%m', (ts + 19800000) / 1000, 'unixepoch')
        FROM distinct_months
        WHERE ts IS NOT NULL
        """,
    )
    fun observeDistinctTransactionYearMonths(): Flow<List<String>>

    @Query("SELECT * FROM financial_transactions WHERE id = :transactionId LIMIT 1")
    suspend fun getTransactionById(transactionId: String): FinancialTransactionEntity?

    @Query(
        """
        SELECT
            t.id,
            t.sourceSmsId,
            t.pairedSourceSmsId,
            t.accountId,
            t.counterpartyAccountId,
            t.institution,
            t.accountKind,
            t.last4,
            t.counterpartyLast4,
            COALESCE(o.overriddenState, t.state) AS state,
            t.mandateStatus,
            t.supersededByTransactionId,
            t.matchedMandateId,
            t.umnOrMandateRef,
            t.rrn,
            t.merchantRaw,
            t.merchantNormalized,
            CASE
                WHEN o.overriddenMerchantName IS NOT NULL
                    AND TRIM(o.overriddenMerchantName, ' ' || char(9) || char(10) || char(13)) != ''
                    THEN TRIM(o.overriddenMerchantName, ' ' || char(9) || char(10) || char(13))
                ELSE t.merchantDisplayName
            END AS merchantDisplayName,
            CASE
                WHEN o.overriddenAmountPaise IS NOT NULL AND o.overriddenAmountPaise > 0
                    THEN o.overriddenAmountPaise
                ELSE t.amountPaise
            END AS amountPaise,
            t.maxMandateCapPaise,
            t.scheduledDebitEpochMillis,
            t.occurredAtEpochMillis,
            t.paymentRail,
            t.direction,
            t.reportedBalanceAfterPaise,
            t.availableLimitAfterPaise,
            t.confidence,
            t.userOverridden,
            t.createdAt,
            t.updatedAt,
            t.currencyCode,
            t.parsedAmountPaise
        FROM financial_transactions AS t
        LEFT JOIN user_transaction_overrides AS o
            ON o.transactionId = t.id
        WHERE t.direction = 'DEBIT'
          AND (
              CASE
                  WHEN o.overriddenAmountPaise IS NOT NULL AND o.overriddenAmountPaise > 0
                      THEN o.overriddenAmountPaise
                  ELSE t.amountPaise
              END
          ) > 0
          AND UPPER(COALESCE(t.currencyCode, 'INR')) = 'INR'
          AND COALESCE(o.overriddenState, t.state) IN ('POSTED_EXPENSE', 'CREDIT_CARD_UPI_SPEND', 'INTERNAL_TRANSFER')
          AND NOT EXISTS (
              SELECT 1 FROM reminder_payments AS rp
              WHERE rp.linked_transaction_id = t.id
          )
          AND NOT EXISTS (
              SELECT 1 FROM reminders AS r
              WHERE r.matched_transaction_id = t.id
          )
        ORDER BY t.occurredAtEpochMillis DESC
        LIMIT :limit
        """,
    )
    fun observeRecentUnlinkedDebitTransactions(limit: Int = DEFAULT_BILL_LINK_CANDIDATE_LIMIT): Flow<List<FinancialTransactionEntity>>

    @Query("SELECT * FROM user_transaction_overrides")
    fun observeUserOverrides(): Flow<List<UserTransactionOverrideEntity>>

    @Query("SELECT * FROM smart_reminders ORDER BY dueAtEpochMillis ASC")
    fun observeReminders(): Flow<List<SmartReminderEntity>>

    @Query(
        """
        SELECT sr.*, ft.accountId AS accountId
        FROM smart_reminders AS sr
        LEFT JOIN financial_transactions AS ft
          ON ft.id = sr.linkedTransactionId
        ORDER BY sr.dueAtEpochMillis ASC
        """,
    )
    fun observeRemindersWithAccount(): Flow<List<SmartReminderWithAccountProjection>>

    @Query("SELECT * FROM financial_transactions ORDER BY occurredAtEpochMillis DESC")
    suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity>

    @Query(
        """
        SELECT * FROM financial_transactions
        ORDER BY occurredAtEpochMillis DESC, id DESC
        LIMIT :limit
        """,
    )
    suspend fun getTransactionsFirstPage(limit: Int): List<FinancialTransactionEntity>

    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE occurredAtEpochMillis < :afterOccurredAtEpochMillis
           OR (occurredAtEpochMillis = :afterOccurredAtEpochMillis AND id < :afterId)
        ORDER BY occurredAtEpochMillis DESC, id DESC
        LIMIT :limit
        """,
    )
    suspend fun getTransactionsPageAfter(
        afterOccurredAtEpochMillis: Long,
        afterId: String,
        limit: Int,
    ): List<FinancialTransactionEntity>

    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE occurredAtEpochMillis >= :startInclusiveMillis
          AND occurredAtEpochMillis < :endExclusiveMillis
        ORDER BY occurredAtEpochMillis DESC
        """,
    )
    suspend fun getTransactionsInWindowSnapshot(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): List<FinancialTransactionEntity>

    @Query("SELECT id FROM financial_transactions")
    suspend fun getTransactionIdsSnapshot(): List<String>

    suspend fun getExistingTransactionIds(transactionIds: List<String>): List<String> {
        if (transactionIds.isEmpty()) return emptyList()
        val targets = transactionIds.toSet()
        return getTransactionIdsSnapshot().filter { it in targets }
    }

    @Query("SELECT * FROM financial_accounts ORDER BY accountKind ASC, displayName ASC")
    suspend fun getAccountsSnapshot(): List<FinancialAccountEntity>

    @Query("SELECT * FROM smart_reminders ORDER BY dueAtEpochMillis ASC")
    suspend fun getRemindersSnapshot(): List<SmartReminderEntity>

    @Query("SELECT * FROM user_transaction_overrides")
    suspend fun getOverridesSnapshot(): List<UserTransactionOverrideEntity>

    suspend fun getOverridesByTransactionIds(transactionIds: List<String>): List<UserTransactionOverrideEntity> {
        if (transactionIds.isEmpty()) return emptyList()
        val targets = transactionIds.toSet()
        return getOverridesSnapshot().filter { it.transactionId in targets }
    }

    suspend fun getRemindersByIdsOrLinkedTransactionIds(
        reminderIds: List<String>,
        linkedTransactionIds: List<String>,
    ): List<SmartReminderEntity> {
        if (reminderIds.isEmpty() && linkedTransactionIds.isEmpty()) return emptyList()
        val reminderIdSet = reminderIds.toSet()
        val linkedTxIdSet = linkedTransactionIds.toSet()
        return getRemindersSnapshot().filter {
            it.reminderId in reminderIdSet || it.linkedTransactionId in linkedTxIdSet
        }
    }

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
    suspend fun deleteMessagesAndDerivedWithoutOrphanCleanup(smsIds: List<String>): Int {
        if (smsIds.isEmpty()) return 0
        var deletedMessages = 0
        for (chunk in smsIds.distinct().chunked(DELETE_CHUNK_SIZE)) {
            deleteExtractedOffersBySourceSmsIds(chunk)
            deleteRemindersBySourceSmsIds(chunk)
            deleteUserOverridesBySourceSmsIds(chunk)
            deleteTransactionsBySourceSmsIds(chunk)
            unlinkTransactionsByPairedSourceSmsIds(chunk)
            deletedMessages += deleteSmsMessagesByIds(chunk)
        }
        return deletedMessages
    }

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
            unlinkTransactionsByPairedSourceSmsIds(chunk)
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
    @Suppress("LongParameterList")
    suspend fun syncDerivedSnapshot(
        messages: List<SmsMessageMetaEntity>,
        accounts: List<FinancialAccountEntity>,
        transactions: List<FinancialTransactionEntity>,
        reminders: List<SmartReminderEntity>,
        clearExistingDerived: Boolean = false,
        pruneHiddenSuppressed: Boolean = true,
    ) {
        syncDerivedSnapshotInternal(
            messages = messages,
            accounts = accounts,
            transactions = transactions,
            reminders = reminders,
            clearExistingDerived = clearExistingDerived,
            pruneHiddenSuppressed = pruneHiddenSuppressed,
            precomputedSuppressedIds = null,
        )
    }

    @Transaction
    @Suppress("LongParameterList")
    suspend fun syncDerivedSnapshot(
        messages: List<SmsMessageMetaEntity>,
        accounts: List<FinancialAccountEntity>,
        transactions: List<FinancialTransactionEntity>,
        reminders: List<SmartReminderEntity>,
        clearExistingDerived: Boolean = false,
        pruneHiddenSuppressed: Boolean = true,
        precomputedSuppressedIds: Set<String>?,
    ) {
        syncDerivedSnapshotInternal(
            messages = messages,
            accounts = accounts,
            transactions = transactions,
            reminders = reminders,
            clearExistingDerived = clearExistingDerived,
            pruneHiddenSuppressed = pruneHiddenSuppressed,
            precomputedSuppressedIds = precomputedSuppressedIds,
        )
    }

    @Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
    private suspend fun syncDerivedSnapshotInternal(
        messages: List<SmsMessageMetaEntity>,
        accounts: List<FinancialAccountEntity>,
        transactions: List<FinancialTransactionEntity>,
        reminders: List<SmartReminderEntity>,
        clearExistingDerived: Boolean,
        pruneHiddenSuppressed: Boolean,
        precomputedSuppressedIds: Set<String>?,
    ) {
        val suppressedIds =
            precomputedSuppressedIds
                ?: if (pruneHiddenSuppressed) {
                    getAllSuppressedPassbookSmsIds().toSet()
                } else {
                    emptySet()
                }
        if (pruneHiddenSuppressed && suppressedIds.isNotEmpty()) {
            pruneHiddenSuppressedMessages()
        }
        val filteredMessages =
            if (suppressedIds.isEmpty()) {
                messages
            } else {
                messages.filter { it.smsId !in suppressedIds }
            }
        val filteredTransactions = filterSuppressedTransactions(transactions, suppressedIds)
        val filteredReminders = filterSuppressedReminders(reminders, suppressedIds)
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
        if (!clearExistingDerived) {
            if (filteredAccounts.isNotEmpty()) {
                // Avoid overwriting existing reconciled account timestamps/balances with
                // unreconciled single-batch snapshots before incremental delta sync runs.
                insertAccountsIgnore(filteredAccounts)
            }
            if (filteredTransactions.isNotEmpty()) {
                upsertTransactions(filteredTransactions)
            }
            if (filteredReminders.isNotEmpty()) {
                upsertReminders(filteredReminders)
            }
            return
        }

        val existingRemindersById = getRemindersSnapshot().associateBy { it.reminderId }
        val existingTransactionsById = getTransactionsSnapshot().associateBy { it.id }
        val existingAccountsById = getAccountsSnapshot().associateBy { it.accountId }

        val targetRemindersById = filteredReminders.associateBy { it.reminderId }
        val targetTransactionsById = filteredTransactions.associateBy { it.id }
        val targetAccountsById = filteredAccounts.associateBy { it.accountId }

        val removedReminderIds = existingRemindersById.keys.filter { it !in targetRemindersById }
        val removedTransactionIds = existingTransactionsById.keys.filter { it !in targetTransactionsById }
        val removedAccountIds = existingAccountsById.keys.filter { it !in targetAccountsById }

        for (chunk in removedReminderIds.chunked(DELETE_CHUNK_SIZE)) {
            deleteRemindersByIds(chunk)
        }
        for (chunk in removedTransactionIds.chunked(DELETE_CHUNK_SIZE)) {
            deleteTransactionsByIds(chunk)
        }
        for (chunk in removedAccountIds.chunked(DELETE_CHUNK_SIZE)) {
            deleteAccountsByIds(chunk)
        }

        upsertChangedDerivedEntities(
            accounts = filteredAccounts,
            existingAccountsById = existingAccountsById,
            transactions = filteredTransactions,
            existingTransactionsById = existingTransactionsById,
            reminders = filteredReminders,
            existingRemindersById = existingRemindersById,
        )
    }

    @Transaction
    @Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
    suspend fun syncDerivedDelta(
        accounts: List<FinancialAccountEntity> = emptyList(),
        transactions: List<FinancialTransactionEntity> = emptyList(),
        reminders: List<SmartReminderEntity> = emptyList(),
        deletedTransactionIds: List<String> = emptyList(),
        deletedAccountIds: List<String> = emptyList(),
        deletedReminderIds: List<String> = emptyList(),
        obsoleteReminderLinkedTransactionIds: List<String> = emptyList(),
        pruneHiddenSuppressed: Boolean = true,
    ) {
        val suppressedIds =
            if (pruneHiddenSuppressed) {
                getAllSuppressedPassbookSmsIds().toSet()
            } else {
                emptySet()
            }
        if (suppressedIds.isNotEmpty()) {
            pruneHiddenSuppressedMessages()
        }

        val filteredTransactions = filterSuppressedTransactions(transactions, suppressedIds)
        val filteredReminders = filterSuppressedReminders(reminders, suppressedIds)

        val existingRemindersById =
            if (filteredReminders.isEmpty()) {
                emptyMap()
            } else {
                filteredReminders
                    .map { it.reminderId }
                    .distinct()
                    .chunked(DELETE_CHUNK_SIZE)
                    .flatMap { chunk -> getRemindersByIds(chunk) }
                    .associateBy { it.reminderId }
            }
        val existingTransactionsById =
            if (filteredTransactions.isEmpty()) {
                emptyMap()
            } else {
                filteredTransactions
                    .map { it.id }
                    .distinct()
                    .chunked(DELETE_CHUNK_SIZE)
                    .flatMap { chunk -> getTransactionsByIds(chunk) }
                    .associateBy { it.id }
            }
        val existingAccountsById =
            if (accounts.isEmpty()) {
                emptyMap()
            } else {
                accounts
                    .map { it.accountId }
                    .distinct()
                    .chunked(DELETE_CHUNK_SIZE)
                    .flatMap { chunk -> getAccountsByIds(chunk) }
                    .associateBy { it.accountId }
            }

        for (chunk in deletedReminderIds.distinct().chunked(DELETE_CHUNK_SIZE)) {
            deleteRemindersByIds(chunk)
        }
        val survivingLinkedTxnIds = filteredReminders.mapTo(HashSet()) { it.linkedTransactionId }
        val linkedTxnIdsToDelete =
            (obsoleteReminderLinkedTransactionIds.filter { it !in survivingLinkedTxnIds } + deletedTransactionIds)
                .distinct()
        for (chunk in linkedTxnIdsToDelete.chunked(DELETE_CHUNK_SIZE)) {
            deleteRemindersByLinkedTransactionIds(chunk)
        }
        for (chunk in deletedTransactionIds.distinct().chunked(DELETE_CHUNK_SIZE)) {
            deleteTransactionsByIds(chunk)
        }
        for (chunk in deletedAccountIds.distinct().chunked(DELETE_CHUNK_SIZE)) {
            deleteAccountsByIds(chunk)
        }

        upsertChangedDerivedEntities(
            accounts = accounts,
            existingAccountsById = existingAccountsById,
            transactions = filteredTransactions,
            existingTransactionsById = existingTransactionsById,
            reminders = filteredReminders,
            existingRemindersById = existingRemindersById,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun upsertChangedDerivedEntities(
        accounts: List<FinancialAccountEntity>,
        existingAccountsById: Map<String, FinancialAccountEntity>,
        transactions: List<FinancialTransactionEntity>,
        existingTransactionsById: Map<String, FinancialTransactionEntity>,
        reminders: List<SmartReminderEntity>,
        existingRemindersById: Map<String, SmartReminderEntity>,
    ) {
        val changedAccounts =
            accounts.mapNotNull { candidate ->
                val existing = existingAccountsById[candidate.accountId]
                when {
                    existing == null -> candidate
                    !sameAccountBusinessFields(existing, candidate) -> candidate.copy(createdAt = existing.createdAt)
                    else -> null
                }
            }
        val changedTransactions =
            transactions.mapNotNull { candidate ->
                val existing = existingTransactionsById[candidate.id]
                when {
                    existing == null -> candidate
                    !sameTransactionBusinessFields(existing, candidate) -> candidate.copy(createdAt = existing.createdAt)
                    else -> null
                }
            }
        val changedReminders =
            reminders.mapNotNull { candidate ->
                val existing = existingRemindersById[candidate.reminderId]
                when {
                    existing == null -> candidate
                    !sameReminderBusinessFields(existing, candidate) -> candidate.copy(createdAt = existing.createdAt)
                    else -> null
                }
            }

        if (changedAccounts.isNotEmpty()) {
            upsertAccounts(changedAccounts)
        }
        if (changedTransactions.isNotEmpty()) {
            upsertTransactions(changedTransactions)
        }
        if (changedReminders.isNotEmpty()) {
            upsertReminders(changedReminders)
        }
    }

    @Transaction
    suspend fun replaceDerivedSnapshot(
        messages: List<SmsMessageMetaEntity>,
        accounts: List<FinancialAccountEntity>,
        transactions: List<FinancialTransactionEntity>,
        reminders: List<SmartReminderEntity>,
        clearExistingDerived: Boolean = false,
    ) {
        syncDerivedSnapshot(
            messages = messages,
            accounts = accounts,
            transactions = transactions,
            reminders = reminders,
            clearExistingDerived = clearExistingDerived,
            pruneHiddenSuppressed = true,
        )
    }

    @Transaction
    @Suppress("LongParameterList")
    suspend fun replaceDerivedSnapshot(
        messages: List<SmsMessageMetaEntity>,
        accounts: List<FinancialAccountEntity>,
        transactions: List<FinancialTransactionEntity>,
        reminders: List<SmartReminderEntity>,
        clearExistingDerived: Boolean = false,
        precomputedSuppressedIds: Set<String>?,
        pruneHiddenSuppressed: Boolean = true,
    ) {
        val resolvedSuppressedIds = precomputedSuppressedIds ?: getAllSuppressedPassbookSmsIds().toSet()
        syncDerivedSnapshot(
            messages = messages,
            accounts = accounts,
            transactions = transactions,
            reminders = reminders,
            clearExistingDerived = clearExistingDerived,
            pruneHiddenSuppressed = pruneHiddenSuppressed,
            precomputedSuppressedIds = resolvedSuppressedIds,
        )
    }

    companion object {
        const val DEFAULT_SEARCH_LIMIT = 200
        const val DEFAULT_BILL_LINK_CANDIDATE_LIMIT = 25
        private const val DELETE_CHUNK_SIZE = 250

        private fun filterSuppressedTransactions(
            transactions: List<FinancialTransactionEntity>,
            suppressedIds: Set<String>,
        ): List<FinancialTransactionEntity> =
            if (suppressedIds.isEmpty()) {
                transactions
            } else {
                transactions
                    .asSequence()
                    .filter { it.sourceSmsId !in suppressedIds }
                    .map { unlinkIfPairedSuppressed(it, suppressedIds) }
                    .toList()
            }

        private fun filterSuppressedReminders(
            reminders: List<SmartReminderEntity>,
            suppressedIds: Set<String>,
        ): List<SmartReminderEntity> =
            if (suppressedIds.isEmpty()) {
                reminders
            } else {
                reminders.filter { it.sourceSmsId !in suppressedIds }
            }

        private fun sameAccountBusinessFields(
            existing: FinancialAccountEntity,
            candidate: FinancialAccountEntity,
        ): Boolean = existing.copy(createdAt = 0L, updatedAt = 0L) == candidate.copy(createdAt = 0L, updatedAt = 0L)

        private fun unlinkIfPairedSuppressed(
            txn: FinancialTransactionEntity,
            suppressedIds: Set<String>,
        ): FinancialTransactionEntity {
            val pairedId = txn.pairedSourceSmsId ?: return txn
            if (pairedId !in suppressedIds) return txn
            val restoreBankTransfer =
                !txn.userOverridden &&
                    txn.state == FinancialTransactionState.INTERNAL_TRANSFER &&
                    txn.accountKind == AccountKind.BANK_ACCOUNT
            return txn.copy(
                pairedSourceSmsId = null,
                counterpartyAccountId = null,
                counterpartyLast4 = null,
                state = if (restoreBankTransfer) FinancialTransactionState.POSTED_EXPENSE else txn.state,
                direction = if (restoreBankTransfer) TransactionDirection.DEBIT else txn.direction,
            )
        }

        private fun sameTransactionBusinessFields(
            existing: FinancialTransactionEntity,
            candidate: FinancialTransactionEntity,
        ): Boolean = existing.copy(createdAt = 0L, updatedAt = 0L) == candidate.copy(createdAt = 0L, updatedAt = 0L)

        private fun sameReminderBusinessFields(
            existing: SmartReminderEntity,
            candidate: SmartReminderEntity,
        ): Boolean = existing.copy(createdAt = 0L, updatedAt = 0L) == candidate.copy(createdAt = 0L, updatedAt = 0L)
    }
}

data class QuarantineCandidateMessageProjection(
    val smsId: String,
    val senderAddress: String,
    val previewBody: String,
    val timestampEpochMillis: Long,
    val category: String,
    val simSlot: Int = 0,
)

data class FinancialTransactionSmsIdPairProjection(
    val sourceSmsId: String,
    val pairedSourceSmsId: String?,
)

data class ExtractedOfferUpdatedAtProjection(
    @ColumnInfo(name = "offer_id")
    val offerId: String,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

@Dao
interface ReminderDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(reminders: List<ReminderEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(reminders: List<ReminderEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(reminder: ReminderEntity)
}

data class ExtractedOfferMatchCandidate(
    @androidx.room.ColumnInfo(name = "source_sms_id")
    val sourceSmsId: String,
    @androidx.room.ColumnInfo(name = "sender_address")
    val senderAddress: String,
    @androidx.room.ColumnInfo(name = "source_body_preview")
    val sourceBodyPreview: String,
)

@Dao
@Suppress("TooManyFunctions")
interface ExtractedOfferDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(offers: List<ExtractedOfferEntity>)

    @Upsert
    suspend fun upsertAll(offers: List<ExtractedOfferEntity>)

    @Query(
        """
        SELECT * FROM (
            SELECT eo.* FROM extracted_offers eo
            WHERE eo.expiry_epoch_millis IS NOT NULL
              AND $OFFER_NOT_SUPPRESSED_SQL
            ORDER BY eo.expiry_epoch_millis ASC, eo.received_at_epoch_millis DESC
            LIMIT :limit
        )
        UNION ALL
        SELECT * FROM (
            SELECT eo.* FROM extracted_offers eo
            WHERE eo.expiry_epoch_millis IS NULL
              AND $OFFER_NOT_SUPPRESSED_SQL
            ORDER BY eo.received_at_epoch_millis DESC
            LIMIT :limit
        )
        LIMIT :limit
        """,
    )
    fun observeOffers(limit: Int = DEFAULT_OFFERS_LIMIT): Flow<List<ExtractedOfferEntity>>

    fun observeVisibleOffers(
        nowMillis: Long,
        limit: Int = DEFAULT_OFFERS_LIMIT,
    ): Flow<List<ExtractedOfferEntity>> = observeOffers(limit)

    @Query(
        """
        SELECT * FROM (
            SELECT eo.* FROM extracted_offers eo
            WHERE eo.expiry_epoch_millis IS NOT NULL
              AND $OFFER_NOT_SUPPRESSED_SQL
            ORDER BY eo.expiry_epoch_millis ASC, eo.received_at_epoch_millis DESC
            LIMIT 500
        )
        UNION ALL
        SELECT * FROM (
            SELECT eo.* FROM extracted_offers eo
            WHERE eo.expiry_epoch_millis IS NULL
              AND $OFFER_NOT_SUPPRESSED_SQL
            ORDER BY eo.received_at_epoch_millis DESC
            LIMIT 500
        )
        LIMIT 500
        """,
    )
    suspend fun getAllOffersSnapshot(): List<ExtractedOfferEntity>

    suspend fun getSavedOffersSnapshot(): List<ExtractedOfferEntity> = getAllOffersSnapshot().filter { it.isSaved }

    suspend fun getOfferMatchCandidates(
        @Suppress("UNUSED_PARAMETER") nowMillis: Long = System.currentTimeMillis(),
    ): List<ExtractedOfferMatchCandidate> =
        getAllOffersSnapshot()
            .map { offer ->
                ExtractedOfferMatchCandidate(
                    sourceSmsId = offer.sourceSmsId,
                    senderAddress = offer.senderAddress,
                    sourceBodyPreview = offer.sourceBodyPreview,
                )
            }

    @Query(
        """
        SELECT eo.* FROM extracted_offers eo
        WHERE eo.offer_id = :offerId
          AND $OFFER_NOT_SUPPRESSED_SQL
        LIMIT 1
        """,
    )
    suspend fun getById(offerId: String): ExtractedOfferEntity?

    suspend fun getByIds(offerIds: List<String>): List<ExtractedOfferEntity> {
        if (offerIds.isEmpty()) return emptyList()
        return offerIds.distinct().mapNotNull { offerId -> getById(offerId) }
    }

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

    @Transaction
    suspend fun deleteBySourceSmsIdsChunked(smsIds: List<String>): Int {
        if (smsIds.isEmpty()) return 0
        var deleted = 0
        for (chunk in smsIds.distinct().chunked(DELETE_CHUNK_SIZE)) {
            deleted += deleteBySourceSmsIds(chunk)
        }
        return deleted
    }

    suspend fun getSuppressedSourceSmsIds(): List<String> = emptyList()

    suspend fun getSuppressedProviderIdsForProtocol(
        protocol: String,
        providerIds: List<Long>,
    ): List<Long> {
        if (providerIds.isEmpty()) return emptyList()
        val prefix = if (protocol.equals("MMS", ignoreCase = true)) "mms:" else "sms:"
        val targets = providerIds.toSet()
        return getSuppressedSourceSmsIds()
            .asSequence()
            .filter { it.startsWith(prefix, ignoreCase = true) }
            .mapNotNull { it.substring(prefix.length).toLongOrNull() }
            .filter { it in targets }
            .toList()
    }

    suspend fun getOfferUpdatedAtByIds(offerIds: List<String>): List<ExtractedOfferUpdatedAtProjection> {
        if (offerIds.isEmpty()) return emptyList()
        val targetIds = offerIds.toSet()
        return getAllOffersSnapshot()
            .filter { it.offerId in targetIds }
            .map {
                ExtractedOfferUpdatedAtProjection(
                    offerId = it.offerId,
                    updatedAtEpochMillis = it.updatedAtEpochMillis,
                )
            }
    }

    @Transaction
    suspend fun syncExtractedOffersBatch(
        ineligibleSourceSmsIds: List<String>,
        newOffers: List<ExtractedOfferEntity>,
    ) {
        if (ineligibleSourceSmsIds.isNotEmpty()) {
            for (chunk in ineligibleSourceSmsIds.distinct().chunked(DELETE_CHUNK_SIZE)) {
                deleteBySourceSmsIds(chunk)
            }
        }
        if (newOffers.isNotEmpty()) {
            insertAllIgnore(newOffers)
        }
    }

    @Query("SELECT COUNT(*) FROM extracted_offers")
    suspend fun countAll(): Int

    suspend fun dismissExpiredActiveOffers(
        nowMillis: Long,
        updatedAtEpochMillis: Long,
    ): Int = dismissExpiredActiveOffersReturningIds(nowMillis, updatedAtEpochMillis).size

    suspend fun dismissExpiredActiveOffersReturningIds(
        nowMillis: Long,
        updatedAtEpochMillis: Long,
    ): List<String> {
        val expiredIds =
            getAllOffersSnapshot()
                .filter {
                    it.status == ExtractedOfferStatus.ACTIVE &&
                        it.expiryEpochMillis != null &&
                        it.expiryEpochMillis <= nowMillis
                }.map { it.offerId }
        for (offerId in expiredIds) {
            updateStatus(
                offerId = offerId,
                status = ExtractedOfferStatus.DISMISSED,
                updatedAtEpochMillis = updatedAtEpochMillis,
            )
        }
        return expiredIds
    }

    suspend fun dismissExpiredActiveOffersByIds(
        offerIds: List<String>,
        nowMillis: Long,
        updatedAtEpochMillis: Long,
    ): List<String> {
        val targetIds = offerIds.distinct().toSet()
        if (targetIds.isEmpty()) return emptyList()
        val expiredIds =
            getAllOffersSnapshot()
                .filter {
                    it.offerId in targetIds &&
                        it.status == ExtractedOfferStatus.ACTIVE &&
                        it.expiryEpochMillis != null &&
                        it.expiryEpochMillis <= nowMillis
                }.map { it.offerId }
        for (offerId in expiredIds) {
            updateStatus(
                offerId = offerId,
                status = ExtractedOfferStatus.DISMISSED,
                updatedAtEpochMillis = updatedAtEpochMillis,
            )
        }
        return expiredIds
    }

    suspend fun restoreDismissedOffers(
        offerIds: List<String>,
        updatedAtEpochMillis: Long,
    ): Int {
        var restored = 0
        for (offerId in offerIds.distinct()) {
            restored +=
                updateStatus(
                    offerId = offerId,
                    status = ExtractedOfferStatus.ACTIVE,
                    updatedAtEpochMillis = updatedAtEpochMillis,
                )
        }
        return restored
    }

    companion object {
        const val DEFAULT_OFFERS_LIMIT = 500
        internal const val DELETE_CHUNK_SIZE = 250
        internal const val RESTORE_LOOKUP_CHUNK_SIZE = 200
    }
}

@Dao
@Suppress("OptionalAbstractKeyword")
internal interface RoomScopedMoveRuleDao : ScopedMoveRuleDao {
    @Query("SELECT * FROM scoped_move_rules WHERE normalizedSender IN (:normalizedSenders) ORDER BY updatedAtEpochMs DESC")
    abstract override suspend fun getRulesForSendersRaw(normalizedSenders: List<String>): List<ScopedMoveRuleEntity>

    @Query("SELECT * FROM scoped_move_rules WHERE ruleId = :ruleId LIMIT 1")
    abstract override suspend fun getRuleById(ruleId: String): ScopedMoveRuleEntity?
}

internal data class VisibleOffersTableFingerprint(
    @ColumnInfo(name = "row_count")
    val rowCount: Long,
    @ColumnInfo(name = "max_id")
    val maxId: Long,
    @ColumnInfo(name = "sum_id")
    val sumId: Long,
)

@Dao
@Suppress("OptionalAbstractKeyword", "TooManyFunctions")
internal interface RoomExtractedOfferDao : ExtractedOfferDao {
    @Query(
        """
        SELECT source_sms_id, sender_address, source_body_preview
        FROM extracted_offers
        WHERE (:nowMillis IS NULL OR :nowMillis IS NOT NULL)
        """,
    )
    abstract override suspend fun getOfferMatchCandidates(nowMillis: Long): List<ExtractedOfferMatchCandidate>

    @Query(
        """
        SELECT * FROM (
            SELECT eo.* FROM extracted_offers eo
            WHERE eo.status = 'ACTIVE'
              AND eo.expiry_epoch_millis IS NOT NULL
              AND eo.expiry_epoch_millis > :nowMillis
              AND $OFFER_NOT_SUPPRESSED_SQL
            ORDER BY eo.expiry_epoch_millis ASC, eo.received_at_epoch_millis DESC
            LIMIT :limit
        )
        UNION ALL
        SELECT * FROM (
            SELECT eo.* FROM extracted_offers eo
            WHERE eo.status = 'ACTIVE'
              AND eo.expiry_epoch_millis IS NULL
              AND $OFFER_NOT_SUPPRESSED_SQL
            ORDER BY eo.received_at_epoch_millis DESC
            LIMIT :limit
        )
        UNION ALL
        SELECT * FROM (
            SELECT eo.* FROM extracted_offers eo
            WHERE eo.status = 'USED'
              AND eo.expiry_epoch_millis IS NOT NULL
              AND $OFFER_NOT_SUPPRESSED_SQL
            ORDER BY eo.expiry_epoch_millis ASC, eo.received_at_epoch_millis DESC
            LIMIT :limit
        )
        UNION ALL
        SELECT * FROM (
            SELECT eo.* FROM extracted_offers eo
            WHERE eo.status = 'USED'
              AND eo.expiry_epoch_millis IS NULL
              AND $OFFER_NOT_SUPPRESSED_SQL
            ORDER BY eo.received_at_epoch_millis DESC
            LIMIT :limit
        )
        UNION ALL
        SELECT * FROM (
            SELECT eo.* FROM extracted_offers eo
            WHERE eo.status = 'ACTIVE'
              AND eo.expiry_epoch_millis IS NOT NULL
              AND eo.expiry_epoch_millis <= :nowMillis
              AND $OFFER_NOT_SUPPRESSED_SQL
            ORDER BY eo.expiry_epoch_millis ASC, eo.received_at_epoch_millis DESC
            LIMIT :limit
        )
        LIMIT :limit
        """,
    )
    suspend fun getVisibleOffersSnapshot(
        nowMillis: Long,
        limit: Int,
    ): List<ExtractedOfferEntity>

    @Query(
        """
        SELECT
            COUNT(*) AS row_count,
            COALESCE(MAX(message_meta_id), 0) AS max_id,
            COALESCE(SUM(message_meta_id), 0) AS sum_id
        FROM message_meta
        WHERE storage_state < 'PROVIDER_BACKED' OR storage_state > 'PROVIDER_BACKED'
        """,
    )
    fun observeNonProviderBackedMessageMetaFingerprint(): Flow<VisibleOffersTableFingerprint>

    @Query(
        """
        SELECT
            COUNT(*) AS row_count,
            COALESCE(MAX(rowid), 0) AS max_id,
            COALESCE(SUM(rowid), 0) AS sum_id
        FROM classification_audit_records
        WHERE category = 'SPAM'
        """,
    )
    fun observeSpamClassificationAuditFingerprint(): Flow<VisibleOffersTableFingerprint>

    @Query(
        """
        SELECT
            EXISTS(SELECT 1 FROM extracted_offers LIMIT 1)
            + EXISTS(SELECT 1 FROM suppression_tombstone LIMIT 1)
            + EXISTS(SELECT 1 FROM vaulted_thread_rule LIMIT 1)
            + EXISTS(SELECT 1 FROM block_rules LIMIT 1)
        """,
    )
    fun observeVisibleOffersLowFrequencyTrigger(): Flow<Int>

    override fun observeVisibleOffers(
        nowMillis: Long,
        limit: Int,
    ): Flow<List<ExtractedOfferEntity>> =
        combine(
            observeVisibleOffersLowFrequencyTrigger(),
            observeNonProviderBackedMessageMetaFingerprint().distinctUntilChanged(),
            observeSpamClassificationAuditFingerprint().distinctUntilChanged(),
        ) { _, _, _ ->
            getVisibleOffersSnapshot(nowMillis = nowMillis, limit = limit)
        }

    @Query(
        """
        SELECT offer_id FROM extracted_offers
        WHERE status = 'ACTIVE'
          AND expiry_epoch_millis IS NOT NULL
          AND expiry_epoch_millis <= :nowMillis
        """,
    )
    suspend fun getExpiredActiveOfferIds(nowMillis: Long): List<String>

    @Query(
        """
        UPDATE extracted_offers
        SET status = 'DISMISSED', updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE status = 'ACTIVE'
          AND expiry_epoch_millis IS NOT NULL
          AND expiry_epoch_millis <= :nowMillis
        """,
    )
    abstract override suspend fun dismissExpiredActiveOffers(
        nowMillis: Long,
        updatedAtEpochMillis: Long,
    ): Int

    @Transaction
    override suspend fun dismissExpiredActiveOffersReturningIds(
        nowMillis: Long,
        updatedAtEpochMillis: Long,
    ): List<String> {
        val expiredIds = getExpiredActiveOfferIds(nowMillis)
        if (expiredIds.isNotEmpty()) {
            dismissExpiredActiveOffers(
                nowMillis = nowMillis,
                updatedAtEpochMillis = updatedAtEpochMillis,
            )
        }
        return expiredIds
    }

    @Query(
        """
        SELECT offer_id FROM extracted_offers
        WHERE offer_id IN (:offerIds)
          AND status = 'ACTIVE'
          AND expiry_epoch_millis IS NOT NULL
          AND expiry_epoch_millis <= :nowMillis
        """,
    )
    suspend fun getExpiredActiveOfferIdsByIdsChunk(
        offerIds: List<String>,
        nowMillis: Long,
    ): List<String>

    @Query(
        """
        UPDATE extracted_offers
        SET status = 'DISMISSED', updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE offer_id IN (:offerIds)
          AND status = 'ACTIVE'
          AND expiry_epoch_millis IS NOT NULL
          AND expiry_epoch_millis <= :nowMillis
        """,
    )
    suspend fun dismissExpiredActiveOffersByIdsChunk(
        offerIds: List<String>,
        nowMillis: Long,
        updatedAtEpochMillis: Long,
    ): Int

    @Transaction
    override suspend fun dismissExpiredActiveOffersByIds(
        offerIds: List<String>,
        nowMillis: Long,
        updatedAtEpochMillis: Long,
    ): List<String> {
        if (offerIds.isEmpty()) return emptyList()
        val dismissedIds = ArrayList<String>()
        for (chunk in offerIds.distinct().chunked(ExtractedOfferDao.DELETE_CHUNK_SIZE)) {
            val expiredInChunk =
                getExpiredActiveOfferIdsByIdsChunk(
                    offerIds = chunk,
                    nowMillis = nowMillis,
                )
            if (expiredInChunk.isNotEmpty()) {
                dismissExpiredActiveOffersByIdsChunk(
                    offerIds = expiredInChunk,
                    nowMillis = nowMillis,
                    updatedAtEpochMillis = updatedAtEpochMillis,
                )
                dismissedIds.addAll(expiredInChunk)
            }
        }
        return dismissedIds
    }

    @Query(
        """
        UPDATE extracted_offers
        SET status = 'ACTIVE', updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE offer_id IN (:offerIds)
          AND status = 'DISMISSED'
        """,
    )
    suspend fun restoreDismissedOffersChunk(
        offerIds: List<String>,
        updatedAtEpochMillis: Long,
    ): Int

    @Transaction
    override suspend fun restoreDismissedOffers(
        offerIds: List<String>,
        updatedAtEpochMillis: Long,
    ): Int {
        if (offerIds.isEmpty()) return 0
        var restored = 0
        for (chunk in offerIds.distinct().chunked(ExtractedOfferDao.DELETE_CHUNK_SIZE)) {
            restored +=
                restoreDismissedOffersChunk(
                    offerIds = chunk,
                    updatedAtEpochMillis = updatedAtEpochMillis,
                )
        }
        return restored
    }

    @Query(
        """
        SELECT eo.* FROM extracted_offers eo
        WHERE eo.is_saved = 1
          AND $OFFER_NOT_SUPPRESSED_SQL
        ORDER BY
            CASE WHEN eo.expiry_epoch_millis IS NULL THEN 1 ELSE 0 END ASC,
            eo.expiry_epoch_millis ASC,
            eo.received_at_epoch_millis DESC
        """,
    )
    abstract override suspend fun getSavedOffersSnapshot(): List<ExtractedOfferEntity>

    @Query(
        """
        SELECT CASE protocol
            WHEN 'SMS' THEN 'sms:' || suppressed_provider_id
            WHEN 'MMS' THEN 'mms:' || suppressed_provider_id
        END
        FROM suppression_tombstone
        WHERE ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
        UNION
        SELECT CASE protocol
            WHEN 'SMS' THEN 'sms:' || provider_message_id
            WHEN 'MMS' THEN 'mms:' || provider_message_id
        END
        FROM message_meta
        WHERE storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
          AND provider_message_id IS NOT NULL
        """,
    )
    abstract override suspend fun getSuppressedSourceSmsIds(): List<String>

    @Query(
        """
        SELECT suppressed_provider_id
        FROM suppression_tombstone
        WHERE ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
          AND protocol = :protocol
          AND suppressed_provider_id IN (:providerIds)
        UNION ALL
        SELECT provider_message_id
        FROM message_meta
        WHERE protocol = :protocol
          AND provider_message_id IN (:providerIds)
          AND storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
        """,
    )
    suspend fun getSuppressedProviderIdsForProtocolChunk(
        protocol: String,
        providerIds: List<Long>,
    ): List<Long>

    override suspend fun getSuppressedProviderIdsForProtocol(
        protocol: String,
        providerIds: List<Long>,
    ): List<Long> {
        if (providerIds.isEmpty()) return emptyList()
        val suppressed = ArrayList<Long>()
        for (chunk in providerIds.distinct().chunked(ExtractedOfferDao.RESTORE_LOOKUP_CHUNK_SIZE)) {
            suppressed.addAll(
                getSuppressedProviderIdsForProtocolChunk(
                    protocol = protocol,
                    providerIds = chunk,
                ),
            )
        }
        return suppressed
    }

    @Query(
        """
        SELECT eo.* FROM extracted_offers eo
        WHERE eo.offer_id IN (:offerIds)
          AND $OFFER_NOT_SUPPRESSED_SQL
        """,
    )
    suspend fun getByIdsChunk(offerIds: List<String>): List<ExtractedOfferEntity>

    override suspend fun getByIds(offerIds: List<String>): List<ExtractedOfferEntity> {
        val distinctIds = offerIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= SQLITE_IN_CHUNK_SIZE) {
            return getByIdsChunk(distinctIds)
        }
        return distinctIds.chunked(SQLITE_IN_CHUNK_SIZE).flatMap { chunk ->
            getByIdsChunk(chunk)
        }
    }

    @Query(
        """
        SELECT offer_id, updated_at_epoch_millis
        FROM extracted_offers
        WHERE offer_id IN (:offerIds)
        """,
    )
    suspend fun getOfferUpdatedAtByIdsChunk(offerIds: List<String>): List<ExtractedOfferUpdatedAtProjection>

    override suspend fun getOfferUpdatedAtByIds(offerIds: List<String>): List<ExtractedOfferUpdatedAtProjection> {
        if (offerIds.isEmpty()) return emptyList()
        val results = ArrayList<ExtractedOfferUpdatedAtProjection>()
        for (chunk in offerIds.distinct().chunked(ExtractedOfferDao.RESTORE_LOOKUP_CHUNK_SIZE)) {
            results.addAll(getOfferUpdatedAtByIdsChunk(chunk))
        }
        return results
    }
}

@Dao
@Suppress("TooManyFunctions")
internal interface RoomPassbookDao : PassbookDao {
    @Query("SELECT id FROM financial_transactions WHERE id IN (:transactionIds)")
    suspend fun getExistingTransactionIdsChunk(transactionIds: List<String>): List<String>

    override suspend fun getExistingTransactionIds(transactionIds: List<String>): List<String> {
        val distinctIds = transactionIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= ExtractedOfferDao.RESTORE_LOOKUP_CHUNK_SIZE) {
            return getExistingTransactionIdsChunk(distinctIds)
        }
        return distinctIds.chunked(ExtractedOfferDao.RESTORE_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getExistingTransactionIdsChunk(chunk)
        }
    }

    @Query("SELECT * FROM user_transaction_overrides WHERE transactionId IN (:transactionIds)")
    suspend fun getOverridesByTransactionIdsChunk(transactionIds: List<String>): List<UserTransactionOverrideEntity>

    override suspend fun getOverridesByTransactionIds(transactionIds: List<String>): List<UserTransactionOverrideEntity> {
        val distinctIds = transactionIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= ExtractedOfferDao.RESTORE_LOOKUP_CHUNK_SIZE) {
            return getOverridesByTransactionIdsChunk(distinctIds)
        }
        return distinctIds.chunked(ExtractedOfferDao.RESTORE_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getOverridesByTransactionIdsChunk(chunk)
        }
    }

    @Query("SELECT * FROM smart_reminders WHERE reminderId IN (:reminderIds)")
    suspend fun getRemindersByIdsChunk(reminderIds: List<String>): List<SmartReminderEntity>

    @Query("SELECT * FROM smart_reminders WHERE linkedTransactionId IN (:linkedTransactionIds)")
    suspend fun getRemindersByLinkedTransactionIdsChunk(linkedTransactionIds: List<String>): List<SmartReminderEntity>

    override suspend fun getRemindersByIdsOrLinkedTransactionIds(
        reminderIds: List<String>,
        linkedTransactionIds: List<String>,
    ): List<SmartReminderEntity> {
        val distinctReminderIds = reminderIds.distinct()
        val distinctLinkedTxIds = linkedTransactionIds.distinct()
        if (distinctReminderIds.isEmpty() && distinctLinkedTxIds.isEmpty()) return emptyList()
        val mergedById = LinkedHashMap<String, SmartReminderEntity>()
        for (chunk in distinctReminderIds.chunked(ExtractedOfferDao.RESTORE_LOOKUP_CHUNK_SIZE)) {
            for (row in getRemindersByIdsChunk(chunk)) {
                mergedById[row.reminderId] = row
            }
        }
        for (chunk in distinctLinkedTxIds.chunked(ExtractedOfferDao.RESTORE_LOOKUP_CHUNK_SIZE)) {
            for (row in getRemindersByLinkedTransactionIdsChunk(chunk)) {
                mergedById[row.reminderId] = row
            }
        }
        return mergedById.values.toList()
    }
}
