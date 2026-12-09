package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.UserTransactionOverrideRecord
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates backup and restore snapshots across both Hilt-managed SQLCipher databases
 * ([PrivateSmsDatabase] and [PassbookDatabase]) so encrypted `.psmsbak` backups always capture
 * both core SMS classification rules and Passbook financial transactions + user overrides.
 */
@Singleton
class DualDatabaseBackupCoordinator @Inject constructor(
    private val privateSmsDatabase: PrivateSmsDatabase,
    private val passbookDatabase: PassbookDatabase,
    private val logger: PrivacySafeLogger,
) {
    suspend fun captureCoordinatedSnapshot(nowEpochMs: Long): BackupPayload {
        val scopedRules = privateSmsDatabase.scopedMoveRuleDao().getAllRules()
        val passbookDao = passbookDatabase.passbookDao()
        val smsMessages = passbookDao.getMessagesSnapshot()
        val transactions = passbookDao.getTransactionsSnapshot()
        val reminders = passbookDao.getRemindersSnapshot()
        val overrides = passbookDao.getOverridesSnapshot()

        val payload = BackupPayload(
            createdAtEpochMs = nowEpochMs,
            messages = smsMessages.map { msg ->
                SmsMessageRecord(
                    address = msg.senderAddress,
                    timestampEpochMs = msg.timestampEpochMillis,
                    body = msg.previewBody,
                    simSlot = msg.simSlot,
                    category = msg.category,
                )
            },
            senderRules = scopedRules.map { rule ->
                SenderRuleRecord(
                    senderPattern = rule.normalizedSender,
                    targetCategory = rule.targetCategory,
                    updatedAtEpochMs = rule.updatedAtEpochMs,
                )
            },
            reminders = reminders.map { rem ->
                ReminderRecord(
                    id = rem.reminderId,
                    title = rem.title,
                    dueEpochMs = rem.dueAtEpochMillis,
                    amountMinorUnits = rem.amountPaise,
                    sourceMessageFingerprint = rem.sourceSmsId,
                )
            },
            financeTransactions = transactions.map { txn ->
                FinanceTransactionRecord(
                    id = txn.id,
                    institution = txn.institution,
                    isCredit = txn.direction == TransactionDirection.CREDIT,
                    amountMinorUnits = txn.amountPaise,
                    maskedAccountLast4 = txn.last4,
                    timestampEpochMs = txn.occurredAtEpochMillis,
                    sourceMessageFingerprint = txn.sourceSmsId,
                )
            },
            transactionOverrides = overrides.map { ov ->
                UserTransactionOverrideRecord(
                    transactionId = ov.transactionId,
                    overriddenState = ov.overriddenState?.name,
                    overriddenMerchantName = ov.overriddenMerchantName,
                    updatedAtEpochMs = ov.updatedAtEpochMillis,
                )
            },
        )
        logger.info(
            event = "dual_db_backup_snapshot_captured",
            attributes = mapOf(
                "schemaVersion" to payload.schemaVersion.toString(),
                "archiveCount" to payload.messages.size.toString(),
            ),
        )
        return payload
    }

    suspend fun restoreFinancialOverrides(overrides: List<UserTransactionOverrideRecord>) {
        if (overrides.isEmpty()) return
        val entities = overrides.map { record ->
            UserTransactionOverrideEntity(
                transactionId = record.transactionId,
                overriddenState = record.overriddenState?.let { stateName ->
                    runCatching { FinancialTransactionState.valueOf(stateName) }.getOrNull()
                },
                overriddenMerchantName = record.overriddenMerchantName,
                updatedAtEpochMillis = record.updatedAtEpochMs,
            )
        }
        passbookDatabase.passbookDao().upsertUserOverrides(entities)
        logger.info(
            event = "dual_db_overrides_restored",
            attributes = mapOf("insertedCount" to entities.size.toString()),
        )
    }
}
