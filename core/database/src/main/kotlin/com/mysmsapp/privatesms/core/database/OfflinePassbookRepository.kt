package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Offline repository persisting derived multi-state Passbook rows, source SMS links,
 * Smart Reminders, and local user overrides in the SQLCipher-backed Room database.
 */
@Singleton
class OfflinePassbookRepository @Inject constructor(
    private val dao: PassbookDao,
    private val logger: AppLogger,
) {
    constructor(dao: PassbookDao) : this(dao, PrivacySafeLogger())

    fun observeAllMessages(): Flow<List<PassbookSmsRecord>> =
        dao.observeAllMessages().map { list -> list.map { it.toDomain() } }

    fun observeTransactions(): Flow<List<FinancialTransaction>> =
        dao.observeTransactions().map { list -> list.map { it.toDomain() } }

    fun searchMessages(query: String): Flow<List<PassbookSmsRecord>> {
        val trimmed = query.trim()
        val source = if (trimmed.isEmpty()) {
            dao.observeAllMessages()
        } else {
            dao.searchMessages(trimmed)
        }
        return source.map { list -> list.map { it.toDomain() } }
    }

    fun observeMessagesBySender(senderAddress: String): Flow<List<PassbookSmsRecord>> =
        dao.observeMessagesBySender(senderAddress).map { list -> list.map { it.toDomain() } }

    suspend fun getAllMessagesSnapshot(): List<PassbookSmsRecord> =
        dao.getAllMessagesSnapshot().map { it.toDomain() }

    suspend fun getUserOverridesSnapshot(): Map<String, UserTransactionOverride> =
        dao.getOverridesSnapshot().associate { entity -> entity.transactionId to entity.toDomain() }

    suspend fun upsertSmsMessages(
        messages: List<PassbookSmsRecord>,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        if (messages.isEmpty()) return
        val smsEntities = messages.map { sms ->
            SmsMessageMetaEntity(
                smsId = sms.smsId,
                senderAddress = sms.senderAddress,
                previewBody = sms.body,
                timestampEpochMillis = sms.timestampEpochMillis,
                simSlot = sms.simSlot,
                category = sms.category,
                createdAt = nowMillis,
                updatedAt = nowMillis
            )
        }
        dao.upsertSmsMessages(smsEntities)
    }

    fun observeUserOverrides(): Flow<Map<String, UserTransactionOverride>> =
        dao.observeUserOverrides().map { list ->
            list.associate { entity -> entity.transactionId to entity.toDomain() }
        }

    suspend fun getTransactionsSnapshot(): List<FinancialTransaction> =
        dao.getTransactionsSnapshot().map { it.toDomain() }

    suspend fun deleteTransactionsBySourceSmsId(sourceSmsId: String) {
        dao.deleteTransactionsBySourceSmsId(sourceSmsId)
    }

    suspend fun persistComputedLedger(
        messages: List<PassbookSmsRecord>,
        summary: MonthlyPassbookSummary,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val smsEntities = messages.map { sms ->
            SmsMessageMetaEntity(
                smsId = sms.smsId,
                senderAddress = sms.senderAddress,
                previewBody = sms.body,
                timestampEpochMillis = sms.timestampEpochMillis,
                simSlot = sms.simSlot,
                category = sms.category,
                createdAt = nowMillis,
                updatedAt = nowMillis
            )
        }

        val accountEntities = summary.accounts.map { acc ->
            FinancialAccountEntity(
                accountId = acc.accountId,
                institution = acc.institution,
                displayName = acc.displayName,
                accountKind = acc.accountKind,
                last4 = acc.last4,
                reportedBalancePaise = acc.reportedBalancePaise,
                availableCreditLimitPaise = acc.availableCreditLimitPaise,
                cycleUpiSpendPaise = acc.cycleUpiSpendPaise,
                lastSmsTimestampMillis = acc.lastSmsTimestampMillis,
                lastSmsId = acc.lastSmsId,
                createdAt = nowMillis,
                updatedAt = nowMillis
            )
        }

        val txnEntities = summary.allTransactions.map { txn ->
            FinancialTransactionEntity(
                id = txn.id,
                sourceSmsId = txn.sourceSmsId,
                pairedSourceSmsId = txn.pairedSourceSmsId,
                accountId = txn.accountId,
                counterpartyAccountId = txn.counterpartyAccountId,
                institution = txn.institution,
                accountKind = txn.accountKind,
                last4 = txn.last4,
                counterpartyLast4 = txn.counterpartyLast4,
                state = txn.state,
                mandateStatus = txn.mandateStatus,
                supersededByTransactionId = txn.supersededByTransactionId,
                matchedMandateId = txn.matchedMandateId,
                umnOrMandateRef = txn.umnOrMandateRef,
                rrn = txn.rrn,
                merchantRaw = txn.merchantRaw,
                merchantNormalized = txn.merchantNormalized,
                merchantDisplayName = txn.merchantDisplayName,
                amountPaise = txn.amountPaise,
                maxMandateCapPaise = txn.maxMandateCapPaise,
                scheduledDebitEpochMillis = txn.scheduledDebitEpochMillis,
                occurredAtEpochMillis = txn.occurredAtEpochMillis,
                paymentRail = txn.paymentRail,
                direction = txn.direction,
                reportedBalanceAfterPaise = txn.reportedBalanceAfterPaise,
                availableLimitAfterPaise = txn.availableLimitAfterPaise,
                confidence = txn.confidence,
                userOverridden = txn.userOverridden,
                createdAt = nowMillis,
                updatedAt = nowMillis
            )
        }

        val reminderEntities = summary.syncedReminders.map { rem ->
            SmartReminderEntity(
                reminderId = rem.reminderId,
                sourceSmsId = rem.sourceSmsId,
                linkedTransactionId = rem.linkedTransactionId,
                title = rem.title,
                provider = rem.provider,
                amountPaise = rem.amountPaise,
                dueAtEpochMillis = rem.dueAtEpochMillis,
                umnOrMandateRef = rem.umnOrMandateRef,
                accountLast4 = rem.accountLast4,
                state = rem.state,
                createdAt = nowMillis,
                updatedAt = nowMillis
            )
        }

        dao.replaceDerivedSnapshot(
            messages = smsEntities,
            accounts = accountEntities,
            transactions = txnEntities,
            reminders = reminderEntities
        )
        logger.info("passbook_snapshot_persisted", mapOf("status" to "ok"))
    }

    suspend fun saveUserOverride(
        transactionId: String,
        newState: FinancialTransactionState?,
        newMerchantName: String?,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        dao.upsertUserOverride(
            UserTransactionOverrideEntity(
                transactionId = transactionId,
                overriddenState = newState,
                overriddenMerchantName = newMerchantName?.trim()?.takeIf { it.isNotEmpty() },
                updatedAtEpochMillis = nowMillis
            )
        )
        logger.info("passbook_override_saved", mapOf("overridden" to "true"))
    }
}
