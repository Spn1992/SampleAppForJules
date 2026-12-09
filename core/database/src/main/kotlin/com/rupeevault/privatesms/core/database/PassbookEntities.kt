package com.rupeevault.privatesms.core.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.rupeevault.privatesms.core.model.AccountKind
import com.rupeevault.privatesms.core.model.AccountMaskValidator
import com.rupeevault.privatesms.core.model.FinancialAccountRef
import com.rupeevault.privatesms.core.model.FinancialTransaction
import com.rupeevault.privatesms.core.model.FinancialTransactionState
import com.rupeevault.privatesms.core.model.MandateLifecycleStatus
import com.rupeevault.privatesms.core.model.PaymentRail
import com.rupeevault.privatesms.core.model.ReminderCategory
import com.rupeevault.privatesms.core.model.ReminderConfirmationStatus
import com.rupeevault.privatesms.core.model.ReminderLifecycleState
import com.rupeevault.privatesms.core.model.SmartReminderItem
import com.rupeevault.privatesms.core.model.SmsMessageRecord
import com.rupeevault.privatesms.core.model.TransactionDirection
import com.rupeevault.privatesms.core.model.UserTransactionOverride

class PassbookTypeConverters {
    @TypeConverter
    fun fromTransactionState(value: FinancialTransactionState): String = value.name

    @TypeConverter
    fun toTransactionState(value: String): FinancialTransactionState =
        FinancialTransactionState.valueOf(value)

    @TypeConverter
    fun fromMandateStatus(value: MandateLifecycleStatus): String = value.name

    @TypeConverter
    fun toMandateStatus(value: String): MandateLifecycleStatus =
        MandateLifecycleStatus.valueOf(value)

    @TypeConverter
    fun fromAccountKind(value: AccountKind): String = value.name

    @TypeConverter
    fun toAccountKind(value: String): AccountKind = AccountKind.valueOf(value)

    @TypeConverter
    fun fromPaymentRail(value: PaymentRail): String = value.name

    @TypeConverter
    fun toPaymentRail(value: String): PaymentRail = PaymentRail.valueOf(value)

    @TypeConverter
    fun fromDirection(value: TransactionDirection): String = value.name

    @TypeConverter
    fun toDirection(value: String): TransactionDirection = TransactionDirection.valueOf(value)

    @TypeConverter
    fun fromReminderState(value: ReminderLifecycleState): String = value.name

    @TypeConverter
    fun toReminderState(value: String): ReminderLifecycleState =
        ReminderLifecycleState.valueOf(value)

    @TypeConverter
    fun fromReminderCategory(value: ReminderCategory): String = value.name

    @TypeConverter
    fun toReminderCategory(value: String): ReminderCategory =
        runCatching { ReminderCategory.valueOf(value) }.getOrDefault(ReminderCategory.AUTOPAY)

    @TypeConverter
    fun fromReminderConfirmationStatus(value: ReminderConfirmationStatus): String = value.name

    @TypeConverter
    fun toReminderConfirmationStatus(value: String): ReminderConfirmationStatus =
        runCatching { ReminderConfirmationStatus.valueOf(value) }
            .getOrDefault(ReminderConfirmationStatus.AUTO_CREATED)
}

/**
 * SQLCipher FTS4 virtual table backing Offline Search across sender, body, amount, RRN, UMN, and category.
 */
@Fts4
@Entity(tableName = "sms_search_fts")
data class SmsSearchFtsEntity(
    val smsId: String,
    val senderAddress: String,
    val body: String,
    val amountText: String,
    val rrn: String,
    val umn: String,
    val category: String
)

/**
 * Derived message metadata referencing Android's Telephony SMS provider ID so every message
 * remains reachable in All Messages per SPEC.md Section 4.1 & Section 6.
 */
@Entity(
    tableName = "sms_message_meta",
    indices = [Index(value = ["timestampEpochMillis"])]
)
data class SmsMessageMetaEntity(
    @PrimaryKey val smsId: String,
    val senderAddress: String,
    val previewBody: String,
    val timestampEpochMillis: Long,
    val simSlot: Int,
    val category: String,
    val createdAt: Long,
    val updatedAt: Long
) {
    fun toDomain(): SmsMessageRecord = SmsMessageRecord(
        smsId = smsId,
        senderAddress = senderAddress,
        body = previewBody,
        timestampEpochMillis = timestampEpochMillis,
        simSlot = simSlot,
        category = category
    )
}

@Entity(
    tableName = "financial_accounts",
    indices = [Index(value = ["institution", "last4", "accountKind"], unique = true)]
)
data class FinancialAccountEntity(
    @PrimaryKey val accountId: String,
    val institution: String,
    val displayName: String,
    val accountKind: AccountKind,
    val last4: String,
    val reportedBalancePaise: Long?,
    val availableCreditLimitPaise: Long?,
    val cycleUpiSpendPaise: Long,
    val lastSmsTimestampMillis: Long,
    val lastSmsId: String,
    val createdAt: Long,
    val updatedAt: Long
) {
    init {
        AccountMaskValidator.requireMaskedLast4(last4)
    }

    fun toDomain(): FinancialAccountRef = FinancialAccountRef(
        accountId = accountId,
        institution = institution,
        displayName = displayName,
        accountKind = accountKind,
        last4 = last4,
        reportedBalancePaise = reportedBalancePaise,
        availableCreditLimitPaise = availableCreditLimitPaise,
        cycleUpiSpendPaise = cycleUpiSpendPaise,
        lastSmsTimestampMillis = lastSmsTimestampMillis,
        lastSmsId = lastSmsId
    )
}

@Entity(
    tableName = "financial_transactions",
    foreignKeys = [
        ForeignKey(
            entity = SmsMessageMetaEntity::class,
            parentColumns = ["smsId"],
            childColumns = ["sourceSmsId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["sourceSmsId"]),
        Index(value = ["state", "mandateStatus"]),
        Index(value = ["last4", "merchantNormalized", "amountPaise"]),
        Index(value = ["rrn"]),
        Index(value = ["occurredAtEpochMillis"])
    ]
)
data class FinancialTransactionEntity(
    @PrimaryKey val id: String,
    val sourceSmsId: String,
    val pairedSourceSmsId: String?,
    val accountId: String,
    val counterpartyAccountId: String?,
    val institution: String,
    val accountKind: AccountKind,
    val last4: String,
    val counterpartyLast4: String?,
    val state: FinancialTransactionState,
    val mandateStatus: MandateLifecycleStatus,
    val supersededByTransactionId: String?,
    val matchedMandateId: String?,
    val umnOrMandateRef: String?,
    val rrn: String?,
    val merchantRaw: String,
    val merchantNormalized: String,
    val merchantDisplayName: String,
    val amountPaise: Long,
    val maxMandateCapPaise: Long?,
    val scheduledDebitEpochMillis: Long?,
    val occurredAtEpochMillis: Long,
    val paymentRail: PaymentRail,
    val direction: TransactionDirection,
    val reportedBalanceAfterPaise: Long?,
    val availableLimitAfterPaise: Long?,
    val confidence: Float,
    val userOverridden: Boolean,
    val createdAt: Long,
    val updatedAt: Long
) {
    init {
        AccountMaskValidator.requireMaskedLast4(last4)
        counterpartyLast4?.let { AccountMaskValidator.requireMaskedLast4(it) }
    }

    fun toDomain(): FinancialTransaction = FinancialTransaction(
        id = id,
        sourceSmsId = sourceSmsId,
        pairedSourceSmsId = pairedSourceSmsId,
        accountId = accountId,
        counterpartyAccountId = counterpartyAccountId,
        institution = institution,
        accountKind = accountKind,
        last4 = last4,
        counterpartyLast4 = counterpartyLast4,
        state = state,
        mandateStatus = mandateStatus,
        supersededByTransactionId = supersededByTransactionId,
        matchedMandateId = matchedMandateId,
        umnOrMandateRef = umnOrMandateRef,
        rrn = rrn,
        merchantRaw = merchantRaw,
        merchantNormalized = merchantNormalized,
        merchantDisplayName = merchantDisplayName,
        amountPaise = amountPaise,
        maxMandateCapPaise = maxMandateCapPaise,
        scheduledDebitEpochMillis = scheduledDebitEpochMillis,
        occurredAtEpochMillis = occurredAtEpochMillis,
        paymentRail = paymentRail,
        direction = direction,
        reportedBalanceAfterPaise = reportedBalanceAfterPaise,
        availableLimitAfterPaise = availableLimitAfterPaise,
        confidence = confidence,
        userOverridden = userOverridden
    )
}

@Entity(tableName = "user_transaction_overrides")
data class UserTransactionOverrideEntity(
    @PrimaryKey val transactionId: String,
    val overriddenState: FinancialTransactionState?,
    val overriddenMerchantName: String?,
    val updatedAtEpochMillis: Long
) {
    fun toDomain(): UserTransactionOverride = UserTransactionOverride(
        transactionId = transactionId,
        overriddenState = overriddenState,
        overriddenMerchantName = overriddenMerchantName,
        updatedAtEpochMillis = updatedAtEpochMillis
    )
}

@Entity(
    tableName = "smart_reminders",
    indices = [Index(value = ["linkedTransactionId"], unique = true)]
)
data class SmartReminderEntity(
    @PrimaryKey val reminderId: String,
    val sourceSmsId: String,
    val linkedTransactionId: String,
    val title: String,
    val provider: String,
    val amountPaise: Long,
    val dueAtEpochMillis: Long,
    val umnOrMandateRef: String?,
    val accountLast4: String?,
    val state: ReminderLifecycleState,
    val category: ReminderCategory = ReminderCategory.AUTOPAY,
    val confirmationStatus: ReminderConfirmationStatus = ReminderConfirmationStatus.AUTO_CREATED,
    val referenceCode: String? = null,
    val subtitle: String? = null,
    val confidence: Float = 0.95f,
    val createdAt: Long,
    val updatedAt: Long
) {
    init {
        accountLast4?.let { AccountMaskValidator.requireMaskedLast4(it) }
    }

    fun toDomain(): SmartReminderItem = SmartReminderItem(
        reminderId = reminderId,
        sourceSmsId = sourceSmsId,
        linkedTransactionId = linkedTransactionId,
        title = title,
        provider = provider,
        amountPaise = amountPaise,
        dueAtEpochMillis = dueAtEpochMillis,
        umnOrMandateRef = umnOrMandateRef,
        accountLast4 = accountLast4,
        state = state,
        category = category,
        confirmationStatus = confirmationStatus,
        referenceCode = referenceCode,
        subtitle = subtitle,
        confidence = confidence
    )
}
