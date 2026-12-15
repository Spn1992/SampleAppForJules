package com.mysmsapp.privatesms.feature.backup.worker

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.feature.backup.BackupDeviceDataReader
import com.mysmsapp.privatesms.feature.backup.toFinanceTransactionRecord
import com.mysmsapp.privatesms.feature.backup.toReminderRecord
import com.mysmsapp.privatesms.feature.backup.toSenderRuleRecord
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

fun interface BackupPayloadProvider {
    suspend fun collectPayload(nowEpochMs: Long): BackupPayload
}

/**
 * Production [BackupPayloadProvider] that reads SMS rows from [Telephony.Sms] and
 * sender rules, classification metadata, and finance passbook records from the
 * SQLCipher-encrypted [PrivateSmsDatabase].
 */
@Singleton
class DeviceBackupPayloadProvider
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val databaseProvider: Provider<PrivateSmsDatabase>,
        private val dispatcherProvider: DispatcherProvider,
    ) : BackupPayloadProvider {
        constructor(
            context: Context,
            databaseProvider: Provider<PrivateSmsDatabase>,
        ) : this(
            context = context,
            databaseProvider = databaseProvider,
            dispatcherProvider = DefaultDispatcherProvider(),
        )

        override suspend fun collectPayload(nowEpochMs: Long): BackupPayload =
            withContext(dispatcherProvider.io) {
                if (!hasReadSmsPermission()) {
                    throw SecurityException(
                        "SMS read permission (READ_SMS) is required to back up messages. " +
                            "Grant SMS permission or set MySMSApp as the default SMS app and try again.",
                    )
                }

                val dbData = loadDbBackupSnapshot(databaseProvider.get())
                val messages =
                    BackupDeviceDataReader.readTelephonySmsMessages(context.contentResolver).map { record ->
                        val audit = record.providerMessageId?.let { dbData.auditByMessageId[it.toString()] }
                        if (audit != null) {
                            val parsedLabels =
                                audit.labelsCsv
                                    .split(",")
                                    .map { it.trim() }
                                    .filter { it.isNotEmpty() }
                            record.copy(
                                category = audit.category,
                                labels = parsedLabels,
                            )
                        } else {
                            record
                        }
                    }

                BackupPayload(
                    createdAtEpochMs = nowEpochMs,
                    messages = messages,
                    senderRules = dbData.senderRules,
                    reminders = dbData.reminders,
                    financeTransactions = dbData.financeTransactions,
                )
            }

        private suspend fun loadDbBackupSnapshot(db: PrivateSmsDatabase): DbBackupSnapshot {
            val rules = db.scopedMoveRuleDao().getAllRules().map { it.toSenderRuleRecord() }
            val reminders =
                db
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .map { it.toReminderRecord() }
            val finance = db.passbookDao().getTransactionsSnapshot().map { it.toFinanceTransactionRecord() }
            val audits =
                db
                    .classificationAuditDao()
                    .getAllReachableInAllMessages()
                    .associateBy { it.messageId }
            return DbBackupSnapshot(rules, reminders, finance, audits)
        }

        private fun hasReadSmsPermission(): Boolean =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_SMS,
            ) == PackageManager.PERMISSION_GRANTED

        private data class DbBackupSnapshot(
            val senderRules: List<SenderRuleRecord>,
            val reminders: List<ReminderRecord>,
            val financeTransactions: List<FinanceTransactionRecord>,
            val auditByMessageId: Map<String, com.mysmsapp.privatesms.core.database.ClassificationAuditEntity>,
        )
    }
