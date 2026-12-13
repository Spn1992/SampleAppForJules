package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

data class PruneTelephonyResult(
    val prunedMessageCount: Int,
    val prunedFinancialCount: Int,
    val prunedIds: Set<String> = emptySet(),
)

/**
 * Offline repository persisting derived multi-state Passbook rows, source SMS links,
 * Smart Reminders, and local user overrides in the SQLCipher-backed Room database.
 */
@Singleton
class OfflinePassbookRepository
    @Inject
    constructor(
        private val dao: PassbookDao,
        private val logger: AppLogger,
    ) {
        constructor(dao: PassbookDao) : this(dao, PrivacySafeLogger())

        fun observeAllMessages(): Flow<List<PassbookSmsRecord>> = dao.observeAllMessages().map { list -> list.map { it.toDomain() } }

        fun observeAccounts(): Flow<List<FinancialAccountRef>> = dao.observeAccounts().map { list -> list.map { it.toDomain() } }

        fun observeTransactions(): Flow<List<FinancialTransaction>> = dao.observeTransactions().map { list -> list.map { it.toDomain() } }

        fun observeReminders(): Flow<List<SmartReminderItem>> = dao.observeReminders().map { list -> list.map { it.toDomain() } }

        suspend fun getSmsById(smsId: String): PassbookSmsRecord? = dao.getSmsById(smsId)?.toDomain()

        fun searchMessages(query: String): Flow<List<PassbookSmsRecord>> {
            val trimmed = query.trim()
            val source =
                if (trimmed.isEmpty()) {
                    dao.observeAllMessages()
                } else {
                    dao.searchMessages(trimmed)
                }
            return source.map { list -> list.map { it.toDomain() } }
        }

        fun observeMessagesBySender(senderAddress: String): Flow<List<PassbookSmsRecord>> =
            dao.observeMessagesBySender(senderAddress).map { list -> list.map { it.toDomain() } }

        suspend fun getAllMessagesSnapshot(): List<PassbookSmsRecord> = dao.getAllMessagesSnapshot().map { it.toDomain() }

        suspend fun getFinancialMessagesSnapshot(financialCategory: String = FINANCIAL_CATEGORY_NAME): List<PassbookSmsRecord> =
            dao.getMessagesByCategorySnapshot(financialCategory).map { it.toDomain() }

        suspend fun getFinancialEligibleMessagesSnapshot(): List<PassbookSmsRecord> =
            dao.getFinancialEligibleMessagesSnapshot().map { it.toDomain() }

        suspend fun getUserOverridesSnapshot(): Map<String, UserTransactionOverride> =
            dao.getOverridesSnapshot().associate { entity -> entity.transactionId to entity.toDomain() }

        suspend fun deleteMessagesByIds(smsIds: List<String>): Int = dao.deleteMessagesAndDerivedByIds(smsIds)

        /**
         * Scans stored Telephony-backed IDs (`sms:*` and `mms:*`) in keyset-paged chunks, compares
         * each chunk against live provider IDs returned by [findPresentIds], and deletes any missing
         * rows along with their derived `financial_transactions`, `smart_reminders`, and orphaned
         * `financial_accounts`.
         */
        suspend fun pruneMissingTelephonyIds(
            pageSize: Int = DEFAULT_RECONCILE_PAGE_SIZE,
            financialCategory: String = FINANCIAL_CATEGORY_NAME,
            findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
        ): PruneTelephonyResult {
            val effectivePageSize = pageSize.coerceAtLeast(1)
            var afterSmsId = ""
            var totalPruned = 0
            var financialPruned = 0
            val prunedIds = LinkedHashSet<String>()

            while (true) {
                val pageIds = dao.getSmsIdsPage(afterSmsId = afterSmsId, limit = effectivePageSize)
                if (pageIds.isEmpty()) break
                afterSmsId = pageIds.last()

                val telephonyIds =
                    pageIds.filter { id ->
                        id.startsWith(SMS_ID_PREFIX) || id.startsWith(MMS_ID_PREFIX)
                    }
                if (telephonyIds.isNotEmpty()) {
                    val presentIds = findPresentIds(telephonyIds) ?: break
                    val missingIds = telephonyIds.filter { it !in presentIds }
                    if (missingIds.isNotEmpty()) {
                        financialPruned += dao.countMessagesByIdsAndCategory(missingIds, financialCategory)
                        totalPruned += dao.deleteMessagesAndDerivedByIds(missingIds)
                        prunedIds.addAll(missingIds)
                    }
                }

                if (pageIds.size < effectivePageSize) break
            }

            if (totalPruned > 0) {
                logger.info(
                    "passbook_telephony_pruned",
                    mapOf("prunedCount" to totalPruned.toString()),
                )
            }
            return PruneTelephonyResult(
                prunedMessageCount = totalPruned,
                prunedFinancialCount = financialPruned,
                prunedIds = prunedIds,
            )
        }

        suspend fun upsertSmsMessages(
            messages: List<PassbookSmsRecord>,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            if (messages.isEmpty()) return
            val smsEntities =
                messages.map { sms ->
                    SmsMessageMetaEntity(
                        smsId = sms.smsId,
                        senderAddress = sms.senderAddress,
                        previewBody = sms.body,
                        timestampEpochMillis = sms.timestampEpochMillis,
                        simSlot = sms.simSlot,
                        category = sms.category,
                        createdAt = nowMillis,
                        updatedAt = nowMillis,
                    )
                }
            dao.upsertSmsMessages(smsEntities)
        }

        fun observeUserOverrides(): Flow<Map<String, UserTransactionOverride>> =
            dao.observeUserOverrides().map { list ->
                list.associate { entity -> entity.transactionId to entity.toDomain() }
            }

        suspend fun getTransactionsSnapshot(): List<FinancialTransaction> = dao.getTransactionsSnapshot().map { it.toDomain() }

        suspend fun deleteTransactionsBySourceSmsId(sourceSmsId: String) {
            dao.deleteTransactionsBySourceSmsId(sourceSmsId)
        }

        suspend fun persistDerivedLedgerOnly(
            summary: MonthlyPassbookSummary,
            nowMillis: Long = System.currentTimeMillis(),
            clearExistingDerived: Boolean = true,
        ) {
            val (accountEntities, txnEntities, reminderEntities) = mapDerivedEntities(summary, nowMillis)
            dao.replaceDerivedSnapshot(
                messages = emptyList(),
                accounts = accountEntities,
                transactions = txnEntities,
                reminders = reminderEntities,
                clearExistingDerived = clearExistingDerived,
            )
            logger.info("passbook_snapshot_persisted", mapOf("status" to "ok"))
        }

        suspend fun persistComputedLedger(
            messages: List<PassbookSmsRecord>,
            summary: MonthlyPassbookSummary,
            nowMillis: Long = System.currentTimeMillis(),
            clearExistingDerived: Boolean = false,
        ) {
            val smsEntities =
                messages.map { sms ->
                    SmsMessageMetaEntity(
                        smsId = sms.smsId,
                        senderAddress = sms.senderAddress,
                        previewBody = sms.body,
                        timestampEpochMillis = sms.timestampEpochMillis,
                        simSlot = sms.simSlot,
                        category = sms.category,
                        createdAt = nowMillis,
                        updatedAt = nowMillis,
                    )
                }

            val (accountEntities, txnEntities, reminderEntities) = mapDerivedEntities(summary, nowMillis)

            dao.replaceDerivedSnapshot(
                messages = smsEntities,
                accounts = accountEntities,
                transactions = txnEntities,
                reminders = reminderEntities,
                clearExistingDerived = clearExistingDerived,
            )
            logger.info("passbook_snapshot_persisted", mapOf("status" to "ok"))
        }

        private fun mapDerivedEntities(
            summary: MonthlyPassbookSummary,
            nowMillis: Long,
        ): Triple<List<FinancialAccountEntity>, List<FinancialTransactionEntity>, List<SmartReminderEntity>> {
            val accountEntities =
                summary.accounts.map { acc ->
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
                        updatedAt = nowMillis,
                    )
                }

            val txnEntities =
                summary.allTransactions.map { txn ->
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
                        updatedAt = nowMillis,
                    )
                }

            val reminderEntities =
                summary.syncedReminders.map { rem ->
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
                        updatedAt = nowMillis,
                    )
                }

            return Triple(accountEntities, txnEntities, reminderEntities)
        }

        suspend fun saveUserOverride(
            transactionId: String,
            newState: FinancialTransactionState?,
            newMerchantName: String?,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            dao.upsertUserOverride(
                UserTransactionOverrideEntity(
                    transactionId = transactionId,
                    overriddenState = newState,
                    overriddenMerchantName = newMerchantName?.trim()?.takeIf { it.isNotEmpty() },
                    updatedAtEpochMillis = nowMillis,
                ),
            )
            logger.info("passbook_override_saved", mapOf("overridden" to "true"))
        }

        companion object {
            const val DEFAULT_RECONCILE_PAGE_SIZE = 250
            const val FINANCIAL_CATEGORY_NAME = "TRANSACTIONS"
            private const val SMS_ID_PREFIX = "sms:"
            private const val MMS_ID_PREFIX = "mms:"
        }
    }
