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
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.feature.backup.AndroidBackupSimMetadataProvider
import com.mysmsapp.privatesms.feature.backup.BackupDeviceDataReader
import com.mysmsapp.privatesms.feature.backup.BackupExternalPreferencesContributor
import com.mysmsapp.privatesms.feature.backup.BackupSimMetadataProvider
import com.mysmsapp.privatesms.feature.backup.CanonicalMessageIdCodec
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.toFinanceTransactionRecord
import com.mysmsapp.privatesms.feature.backup.toReminderRecord
import com.mysmsapp.privatesms.feature.backup.toSenderRuleRecord
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Provider
import javax.inject.Singleton

fun interface BackupPayloadProvider {
    suspend fun collectPayload(nowEpochMs: Long): BackupPayload
}

fun interface StreamingBackupSourceProvider {
    suspend fun openStreamingSource(nowEpochMs: Long): StreamingBackupDataSource
}

/**
 * Production [BackupPayloadProvider] and [StreamingBackupSourceProvider] that streams SMS/MMS rows
 * from `TelephonyProvider` and Vault, Trash, sender rules, classification metadata, reminders, and
 * finance passbook records from the SQLCipher-encrypted [PrivateSmsDatabase].
 */
@Singleton
@Suppress("LongParameterList")
class DeviceBackupPayloadProvider(
    @ApplicationContext private val context: Context,
    private val databaseProvider: Provider<PrivateSmsDatabase>,
    private val dispatcherProvider: DispatcherProvider,
    private val providerGateway: TelephonyProviderGateway? = null,
    private val attachmentCrypto: TinkStreamingAttachmentCrypto? = null,
    private val simMetadataProvider: BackupSimMetadataProvider = AndroidBackupSimMetadataProvider(context),
    private val externalPreferencesContributors: Set<BackupExternalPreferencesContributor> = emptySet(),
) : BackupPayloadProvider,
    StreamingBackupSourceProvider {
    constructor(
        context: Context,
        databaseProvider: Provider<PrivateSmsDatabase>,
    ) : this(
        context = context,
        databaseProvider = databaseProvider,
        dispatcherProvider = DefaultDispatcherProvider(),
        providerGateway = null,
        attachmentCrypto = null,
        simMetadataProvider = AndroidBackupSimMetadataProvider(context),
        externalPreferencesContributors = emptySet(),
    )

    override suspend fun openStreamingSource(nowEpochMs: Long): StreamingBackupDataSource =
        withContext(dispatcherProvider.io) {
            requireReadSmsPermission()
            StreamingDeviceBackupDataSource(
                context = context,
                database = databaseProvider.get(),
                providerGateway = providerGateway,
                attachmentCrypto = attachmentCrypto,
                createdAtEpochMs = nowEpochMs,
                simMetadataProvider = simMetadataProvider,
                externalPreferencesContributors = externalPreferencesContributors,
            )
        }

    override suspend fun collectPayload(nowEpochMs: Long): BackupPayload =
        withContext(dispatcherProvider.io) {
            requireReadSmsPermission()

            val dbData = loadDbBackupSnapshot(databaseProvider.get())
            val messages =
                BackupDeviceDataReader.readTelephonySmsMessages(context.contentResolver).map { record ->
                    val audit =
                        record.providerMessageId?.let { providerId ->
                            dbData.auditByMessageId[CanonicalMessageIdCodec.smsMessageId(providerId)]
                                ?: dbData.auditByMessageId[providerId.toString()]
                        }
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
        val accountsById = db.passbookDao().getAccountsSnapshot().associateBy { it.accountId }
        val finance =
            db.passbookDao().getTransactionsSnapshot().map {
                it.toFinanceTransactionRecord(accountsById[it.accountId])
            }
        val audits =
            db
                .classificationAuditDao()
                .getAllReachableInAllMessages()
                .associateBy { it.messageId }
        return DbBackupSnapshot(rules, reminders, finance, audits)
    }

    private fun requireReadSmsPermission() {
        if (!hasReadSmsPermission()) {
            throw SecurityException(
                "SMS read permission (READ_SMS) is required to back up messages. " +
                    "Grant SMS permission or set MySMSApp as the default SMS app and try again.",
            )
        }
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
