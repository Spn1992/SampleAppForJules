package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import com.mysmsapp.privatesms.core.model.GeneralSmartReminder
import com.mysmsapp.privatesms.core.model.GeneralSmartReminderCategory
import com.mysmsapp.privatesms.core.model.OtpCardModel
import com.mysmsapp.privatesms.core.model.ScamSeverity
import com.rupeevault.privatesms.core.model.FinancialTransactionState
import com.rupeevault.privatesms.core.model.SmsMessageRecord
import com.rupeevault.privatesms.core.model.UserTransactionOverride

/**
 * Encrypted SQLCipher index of every Telephony SMS/MMS message.
 * Every row preserves `visibleInAllMessages = true` (Golden Rule: never silently drop a message
 * even if an individual extractor plugin throws or skips a row).
 */
@Entity(
    tableName = "indexed_messages",
    indices = [
        Index(value = ["messageId"], unique = true),
        Index(value = ["threadKey", "timestampEpochMs"]),
        Index(value = ["category", "timestampEpochMs"]),
        Index(value = ["providerRowId", "isMms"]),
    ],
)
data class IndexedMessageEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "rowid")
    val rowId: Long = 0L,
    val messageId: String,
    val providerRowId: Long,
    val isMms: Boolean,
    val threadId: Long,
    val threadKey: String,
    val senderAddress: String,
    val body: String,
    val timestampEpochMs: Long,
    val isRead: Boolean,
    val subId: Int,
    val category: String,
    val labelsCsv: String,
    val winningRuleId: String,
    val classifierRuleVersion: String,
    val whySummary: String,
    val hasOtp: Boolean,
    val hasPassbook: Boolean,
    val hasTravel: Boolean,
    val scamSeverity: String = ScamSeverity.NONE.name,
    val scamLabel: String? = null,
    val scamTitle: String? = null,
    val scamExplanation: String? = null,
    val scamRuleIdsCsv: String = "",
    val scamRuleVersion: String? = null,
    val unknownSenderLinksDisabled: Boolean = false,
    val scamUrlsCsv: String = "",
    val isStarred: Boolean = false,
    val mmsDownloadState: String = "NOT_APPLICABLE",
    val visibleInAllMessages: Boolean = true,
) {
    fun toSmsMessageRecord(): SmsMessageRecord = SmsMessageRecord(
        smsId = messageId,
        senderAddress = senderAddress,
        body = body,
        timestampEpochMillis = timestampEpochMs,
        simSlot = if (subId > 0) subId else 1,
        category = category,
    )
}

/**
 * Offline FTS4 virtual table synced with [IndexedMessageEntity] inside SQLCipher.
 */
@Fts4(contentEntity = IndexedMessageEntity::class)
@Entity(tableName = "indexed_messages_fts")
data class IndexedMessageFtsEntity(
    val senderAddress: String,
    val body: String,
    val category: String,
    val labelsCsv: String,
)

/**
 * Per-message extractor version stamp persisted in SQLCipher so upgrading a single rule pack
 * triggers targeted background re-indexing only for affected messages without wiping derived tables.
 */
@Entity(
    tableName = "message_extractor_stamps",
    primaryKeys = ["messageId", "pluginId"],
    indices = [
        Index(value = ["pluginId", "rulePackVersion"]),
    ],
)
data class MessageExtractorStampEntity(
    val messageId: String,
    val pluginId: String,
    val rulePackVersion: String,
    val status: String,
    val evaluatedAtEpochMs: Long,
)

/**
 * Durable WorkManager indexing checkpoint surviving process death on 100k-message histories.
 */
@Entity(tableName = "indexing_checkpoints")
data class IndexingCheckpointEntity(
    @PrimaryKey
    val checkpointId: String = PRIMARY_CHECKPOINT_ID,
    val lastProcessedSmsId: Long = 0L,
    val lastProcessedMmsId: Long = 0L,
    val processedCount: Int = 0,
    val totalCount: Int = 0,
    val activeRulePackVersion: String = "2.4",
    val status: String = STATUS_IDLE,
    val updatedAtEpochMs: Long = 0L,
) {
    companion object {
        const val PRIMARY_CHECKPOINT_ID = "primary"
        const val STATUS_IDLE = "IDLE"
        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_PAUSED_ROLE_LOST = "PAUSED_ROLE_LOST"
        const val STATUS_BLOCKED_ONBOARDING = "BLOCKED_ONBOARDING"
        const val STATUS_COMPLETED = "COMPLETED"
    }
}

/**
 * Deduplicated OTP cards extracted offline from versioned OTP rule packs.
 * Primary key `messageId` guarantees zero duplicate OTP cards per message.
 */
@Entity(
    tableName = "extracted_otps",
    indices = [Index(value = ["timestampEpochMs"])],
)
data class ExtractedOtpEntity(
    @PrimaryKey
    val messageId: String,
    val code: String,
    val serviceName: String,
    val senderAddress: String,
    val timestampEpochMs: Long,
    val expiresAtEpochMs: Long,
    val ruleId: String,
    val rulePackVersion: String,
) {
    fun toModel(): OtpCardModel = OtpCardModel(
        messageId = messageId,
        code = code,
        serviceName = serviceName,
        senderAddress = senderAddress,
        timestampEpochMs = timestampEpochMs,
        expiresAtEpochMs = expiresAtEpochMs,
        ruleId = ruleId,
        rulePackVersion = rulePackVersion,
    )

    companion object {
        fun fromModel(model: OtpCardModel): ExtractedOtpEntity = ExtractedOtpEntity(
            messageId = model.messageId,
            code = model.code,
            serviceName = model.serviceName,
            senderAddress = model.senderAddress,
            timestampEpochMs = model.timestampEpochMs,
            expiresAtEpochMs = model.expiresAtEpochMs,
            ruleId = model.ruleId,
            rulePackVersion = model.rulePackVersion,
        )
    }
}

/**
 * Multi-category Smart Reminders derived offline (Bills, Trains/PNR, Flights, Deliveries, Appointments).
 */
@Entity(
    tableName = "general_smart_reminders",
    indices = [
        Index(value = ["sourceSmsId"]),
        Index(value = ["dueAtEpochMillis"]),
    ],
)
data class GeneralSmartReminderEntity(
    @PrimaryKey
    val reminderId: String,
    val sourceSmsId: String,
    val category: String,
    val title: String,
    val provider: String,
    val amountPaise: Long?,
    val dueAtEpochMillis: Long,
    val pnrOrRef: String?,
    val secondaryInfo: String?,
    val state: String,
    val ruleId: String,
    val rulePackVersion: String,
) {
    fun toModel(): GeneralSmartReminder = GeneralSmartReminder(
        reminderId = reminderId,
        sourceSmsId = sourceSmsId,
        category = runCatching { GeneralSmartReminderCategory.valueOf(category) }
            .getOrDefault(GeneralSmartReminderCategory.BILL),
        title = title,
        provider = provider,
        dueAtEpochMillis = dueAtEpochMillis,
        amountPaise = amountPaise,
        pnrOrRef = pnrOrRef,
        secondaryInfo = secondaryInfo,
        state = state,
        ruleId = ruleId,
        rulePackVersion = rulePackVersion,
    )

    companion object {
        fun fromModel(model: GeneralSmartReminder): GeneralSmartReminderEntity =
            GeneralSmartReminderEntity(
                reminderId = model.reminderId,
                sourceSmsId = model.sourceSmsId,
                category = model.category.name,
                title = model.title,
                provider = model.provider,
                amountPaise = model.amountPaise,
                dueAtEpochMillis = model.dueAtEpochMillis,
                pnrOrRef = model.pnrOrRef,
                secondaryInfo = model.secondaryInfo,
                state = model.state,
                ruleId = model.ruleId,
                rulePackVersion = model.rulePackVersion,
            )
    }
}

/**
 * Persisted user Passbook transaction overrides preserved across rule-pack upgrades.
 */
@Entity(tableName = "pipeline_passbook_overrides")
data class PipelinePassbookOverrideEntity(
    @PrimaryKey
    val transactionId: String,
    val overriddenState: String?,
    val overriddenMerchantName: String?,
    val updatedAtEpochMillis: Long,
) {
    fun toModel(): UserTransactionOverride = UserTransactionOverride(
        transactionId = transactionId,
        overriddenState = overriddenState?.let {
            runCatching { FinancialTransactionState.valueOf(it) }.getOrNull()
        },
        overriddenMerchantName = overriddenMerchantName,
        updatedAtEpochMillis = updatedAtEpochMillis,
    )
}
