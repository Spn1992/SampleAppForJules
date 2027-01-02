package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.UserTransactionOverride

class PassbookTypeConverters {
    @TypeConverter
    fun fromTransactionState(value: FinancialTransactionState): String = value.name

    @TypeConverter
    fun toTransactionState(value: String): FinancialTransactionState = FinancialTransactionState.valueOf(value)

    @TypeConverter
    fun fromMandateStatus(value: MandateLifecycleStatus): String = value.name

    @TypeConverter
    fun toMandateStatus(value: String): MandateLifecycleStatus = MandateLifecycleStatus.valueOf(value)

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
    fun toReminderState(value: String): ReminderLifecycleState = ReminderLifecycleState.valueOf(value)
}

/**
 * Derived message metadata referencing Android's Telephony SMS provider ID so every message
 * remains reachable in All Messages per SPEC.md Section 4.1 & Section 6.
 */
@Entity(
    tableName = "sms_message_meta",
    indices = [
        Index(value = ["timestampEpochMillis"]),
        Index(value = ["senderAddress", "timestampEpochMillis"]),
        Index(value = ["senderAddress", "smsId"]),
        Index(value = ["category", "timestampEpochMillis"]),
    ],
)
data class SmsMessageMetaEntity(
    @PrimaryKey val smsId: String,
    @ColumnInfo(collate = ColumnInfo.NOCASE)
    val senderAddress: String,
    val previewBody: String,
    val timestampEpochMillis: Long,
    val simSlot: Int,
    val category: String,
    val createdAt: Long,
    val updatedAt: Long,
) {
    fun toDomain(): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = smsId,
            senderAddress = senderAddress,
            body = previewBody,
            timestampEpochMillis = timestampEpochMillis,
            simSlot = simSlot,
            category = category,
        )
}

@Entity(
    tableName = "financial_accounts",
    indices = [
        Index(value = ["institution", "last4", "accountKind"], unique = true),
        Index(value = ["accountKind", "displayName"]),
    ],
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
    val updatedAt: Long,
    val totalCreditLimitPaise: Long? = null,
    @ColumnInfo(defaultValue = "0")
    val cycleTotalSpendPaise: Long = 0L,
    val billingCycleDay: Int? = null,
) {
    init {
        AccountMaskValidator.requireMaskedLast4(last4)
        billingCycleDay?.let { day ->
            require(day in FinancialAccountRef.MIN_BILLING_CYCLE_DAY..FinancialAccountRef.MAX_BILLING_CYCLE_DAY) {
                "billingCycleDay must be in ${FinancialAccountRef.MIN_BILLING_CYCLE_DAY}..${FinancialAccountRef.MAX_BILLING_CYCLE_DAY}, got $day"
            }
        }
    }

    fun toDomain(): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = institution,
            displayName = displayName,
            accountKind = accountKind,
            last4 = last4,
            reportedBalancePaise = reportedBalancePaise,
            availableCreditLimitPaise = availableCreditLimitPaise,
            cycleUpiSpendPaise = cycleUpiSpendPaise,
            lastSmsTimestampMillis = lastSmsTimestampMillis,
            lastSmsId = lastSmsId,
            totalCreditLimitPaise = totalCreditLimitPaise,
            cycleTotalSpendPaise = cycleTotalSpendPaise,
            billingCycleDay = billingCycleDay,
        )
}

@Entity(
    tableName = "financial_transactions",
    foreignKeys = [
        ForeignKey(
            entity = SmsMessageMetaEntity::class,
            parentColumns = ["smsId"],
            childColumns = ["sourceSmsId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["sourceSmsId"]),
        Index(value = ["pairedSourceSmsId"]),
        Index(value = ["accountId"]),
        Index(value = ["state", "mandateStatus", "occurredAtEpochMillis"]),
        Index(value = ["state", "accountKind", "occurredAtEpochMillis"]),
        Index(value = ["state", "accountKind", "counterpartyLast4"]),
        Index(value = ["last4", "merchantNormalized", "amountPaise"]),
        Index(value = ["rrn"]),
        Index(value = ["occurredAtEpochMillis"]),
        Index(
            value = ["direction", "occurredAtEpochMillis"],
            orders = [Index.Order.ASC, Index.Order.DESC],
            name = "index_financial_transactions_direction_occurredAtEpochMillis",
        ),
    ],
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
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "'INR'")
    val currencyCode: String = FinancialTransaction.DEFAULT_CURRENCY_CODE,
    val parsedAmountPaise: Long? = null,
) {
    init {
        AccountMaskValidator.requireMaskedLast4(last4)
        counterpartyLast4?.let { AccountMaskValidator.requireMaskedLast4(it) }
    }

    fun toDomain(): FinancialTransaction =
        FinancialTransaction(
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
            userOverridden = userOverridden,
            currencyCode = currencyCode,
            parsedAmountPaise = parsedAmountPaise,
        )
}

@Entity(tableName = "user_transaction_overrides")
data class UserTransactionOverrideEntity(
    @PrimaryKey val transactionId: String,
    val overriddenState: FinancialTransactionState?,
    val overriddenMerchantName: String?,
    val updatedAtEpochMillis: Long,
    val overriddenAmountPaise: Long? = null,
) {
    fun toDomain(): UserTransactionOverride =
        UserTransactionOverride(
            transactionId = transactionId,
            overriddenState = overriddenState,
            overriddenMerchantName = overriddenMerchantName,
            updatedAtEpochMillis = updatedAtEpochMillis,
            overriddenAmountPaise = overriddenAmountPaise,
        )
}

@Entity(
    tableName = "smart_reminders",
    indices = [
        Index(value = ["linkedTransactionId"], unique = true),
        Index(value = ["sourceSmsId"]),
        Index(value = ["dueAtEpochMillis"]),
    ],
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
    val accountLast4: String,
    val state: ReminderLifecycleState,
    val createdAt: Long,
    val updatedAt: Long,
) {
    init {
        AccountMaskValidator.requireMaskedLast4(accountLast4)
    }

    fun toDomain(): SmartReminderItem =
        SmartReminderItem(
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
        )
}
