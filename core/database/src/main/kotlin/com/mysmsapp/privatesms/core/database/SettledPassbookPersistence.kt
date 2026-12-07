package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.mysmsapp.privatesms.core.model.PassbookReviewCandidateKind
import com.mysmsapp.privatesms.core.model.PassbookReviewStatus
import com.mysmsapp.privatesms.core.model.PassbookTagRule
import com.mysmsapp.privatesms.core.model.PassbookTagRuleAction
import com.mysmsapp.privatesms.core.model.PassbookTagRuleMatchType
import com.mysmsapp.privatesms.core.model.SettledAccountKind
import com.mysmsapp.privatesms.core.model.SettledAccountSnapshot
import com.mysmsapp.privatesms.core.model.SettledFinancialTransaction
import com.mysmsapp.privatesms.core.model.SettledLedgerClassification
import com.mysmsapp.privatesms.core.model.SettledMaskGuard
import com.mysmsapp.privatesms.core.model.SettledPassbookSummary
import com.mysmsapp.privatesms.core.model.SettledReferenceKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(
    tableName = "settled_financial_accounts",
    indices = [
        Index(value = ["institution", "account_kind", "last4"], unique = true),
    ],
)
data class SettledAccountRefEntity(
    @PrimaryKey
    @ColumnInfo(name = "account_id")
    val accountId: String,
    @ColumnInfo(name = "institution")
    val institution: String,
    @ColumnInfo(name = "display_name")
    val displayName: String,
    @ColumnInfo(name = "account_kind")
    val accountKind: String,
    @ColumnInfo(name = "last4")
    val last4: String,
    @ColumnInfo(name = "reported_balance_paise")
    val reportedBalancePaise: Long?,
    @ColumnInfo(name = "available_credit_limit_paise")
    val availableCreditLimitPaise: Long?,
    @ColumnInfo(name = "cycle_card_spend_paise")
    val cycleCardSpendPaise: Long,
    @ColumnInfo(name = "last_sms_epoch_millis")
    val lastSmsEpochMillis: Long,
    @ColumnInfo(name = "last_sms_id")
    val lastSmsId: String,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
) {
    init {
        SettledMaskGuard.requireMaskedLast4(last4)
    }

    fun toDomain(): SettledAccountSnapshot = SettledAccountSnapshot(
        accountId = accountId,
        institution = institution,
        displayName = displayName,
        accountKind = SettledAccountKind.valueOf(accountKind),
        last4 = last4,
        reportedBalancePaise = reportedBalancePaise,
        availableCreditLimitPaise = availableCreditLimitPaise,
        cycleCardSpendPaise = cycleCardSpendPaise,
        lastSmsEpochMillis = lastSmsEpochMillis,
        lastSmsId = lastSmsId,
    )

    companion object {
        fun fromDomain(snapshot: SettledAccountSnapshot, nowEpochMillis: Long): SettledAccountRefEntity =
            SettledAccountRefEntity(
                accountId = snapshot.accountId,
                institution = snapshot.institution,
                displayName = snapshot.displayName,
                accountKind = snapshot.accountKind.name,
                last4 = snapshot.last4,
                reportedBalancePaise = snapshot.reportedBalancePaise,
                availableCreditLimitPaise = snapshot.availableCreditLimitPaise,
                cycleCardSpendPaise = snapshot.cycleCardSpendPaise,
                lastSmsEpochMillis = snapshot.lastSmsEpochMillis,
                lastSmsId = snapshot.lastSmsId,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            )
    }
}

@Entity(
    tableName = "settled_financial_transactions",
    indices = [
        Index(value = ["source_sms_id"], unique = true),
        Index(value = ["settled_reference_id"]),
        Index(value = ["review_status", "occurred_at_epoch_millis"]),
    ],
)
data class SettledFinancialTransactionEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "source_sms_id")
    val sourceSmsId: String,
    @ColumnInfo(name = "paired_source_sms_id")
    val pairedSourceSmsId: String?,
    @ColumnInfo(name = "account_id")
    val accountId: String,
    @ColumnInfo(name = "institution")
    val institution: String,
    @ColumnInfo(name = "account_kind")
    val accountKind: String,
    @ColumnInfo(name = "last4")
    val last4: String,
    @ColumnInfo(name = "counterparty_last4")
    val counterpartyLast4: String?,
    @ColumnInfo(name = "vpa_handle")
    val vpaHandle: String?,
    @ColumnInfo(name = "merchant_display_name")
    val merchantDisplayName: String,
    @ColumnInfo(name = "merchant_normalized")
    val merchantNormalized: String,
    @ColumnInfo(name = "amount_paise")
    val amountPaise: Long,
    @ColumnInfo(name = "settled_reference_id")
    val settledReferenceId: String,
    @ColumnInfo(name = "settled_reference_kind")
    val settledReferenceKind: String,
    @ColumnInfo(name = "classification")
    val classification: String,
    @ColumnInfo(name = "review_status")
    val reviewStatus: String,
    @ColumnInfo(name = "review_candidate_kind")
    val reviewCandidateKind: String,
    @ColumnInfo(name = "applied_rule_key")
    val appliedRuleKey: String?,
    @ColumnInfo(name = "reported_balance_after_paise")
    val reportedBalanceAfterPaise: Long?,
    @ColumnInfo(name = "available_limit_after_paise")
    val availableLimitAfterPaise: Long?,
    @ColumnInfo(name = "occurred_at_epoch_millis")
    val occurredAtEpochMillis: Long,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
) {
    init {
        SettledMaskGuard.requireMaskedLast4(last4)
        counterpartyLast4?.let { SettledMaskGuard.requireMaskedLast4(it) }
        vpaHandle?.let {
            require(it == SettledMaskGuard.normalizeVpaHandle(it)) {
                "Persisted VPA handle must be normalized and PAN-masked"
            }
        }
    }

    fun toDomain(): SettledFinancialTransaction = SettledFinancialTransaction(
        id = id,
        sourceSmsId = sourceSmsId,
        pairedSourceSmsId = pairedSourceSmsId,
        accountId = accountId,
        institution = institution,
        accountKind = SettledAccountKind.valueOf(accountKind),
        last4 = last4,
        counterpartyLast4 = counterpartyLast4,
        vpaHandle = vpaHandle,
        merchantDisplayName = merchantDisplayName,
        merchantNormalized = merchantNormalized,
        amountPaise = amountPaise,
        settledReferenceId = settledReferenceId,
        settledReferenceKind = SettledReferenceKind.valueOf(settledReferenceKind),
        classification = SettledLedgerClassification.valueOf(classification),
        reviewStatus = PassbookReviewStatus.valueOf(reviewStatus),
        reviewCandidateKind = PassbookReviewCandidateKind.valueOf(reviewCandidateKind),
        appliedRuleKey = appliedRuleKey,
        reportedBalanceAfterPaise = reportedBalanceAfterPaise,
        availableLimitAfterPaise = availableLimitAfterPaise,
        occurredAtEpochMillis = occurredAtEpochMillis,
    )

    companion object {
        fun fromDomain(txn: SettledFinancialTransaction, nowEpochMillis: Long): SettledFinancialTransactionEntity =
            SettledFinancialTransactionEntity(
                id = txn.id,
                sourceSmsId = txn.sourceSmsId,
                pairedSourceSmsId = txn.pairedSourceSmsId,
                accountId = txn.accountId,
                institution = txn.institution,
                accountKind = txn.accountKind.name,
                last4 = txn.last4,
                counterpartyLast4 = txn.counterpartyLast4,
                vpaHandle = txn.vpaHandle,
                merchantDisplayName = txn.merchantDisplayName,
                merchantNormalized = txn.merchantNormalized,
                amountPaise = txn.amountPaise,
                settledReferenceId = txn.settledReferenceId,
                settledReferenceKind = txn.settledReferenceKind.name,
                classification = txn.classification.name,
                reviewStatus = txn.reviewStatus.name,
                reviewCandidateKind = txn.reviewCandidateKind.name,
                appliedRuleKey = txn.appliedRuleKey,
                reportedBalanceAfterPaise = txn.reportedBalanceAfterPaise,
                availableLimitAfterPaise = txn.availableLimitAfterPaise,
                occurredAtEpochMillis = txn.occurredAtEpochMillis,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            )
    }
}

@Entity(
    tableName = "passbook_tag_rules",
    indices = [
        Index(value = ["match_type", "normalized_pattern"], unique = true),
    ],
)
data class PassbookTagRuleEntity(
    @PrimaryKey
    @ColumnInfo(name = "rule_key")
    val ruleKey: String,
    @ColumnInfo(name = "match_type")
    val matchType: String,
    @ColumnInfo(name = "normalized_pattern")
    val normalizedPattern: String,
    @ColumnInfo(name = "action")
    val action: String,
    @ColumnInfo(name = "target_institution_label")
    val targetInstitutionLabel: String?,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
) {
    init {
        when (PassbookTagRuleMatchType.valueOf(matchType)) {
            PassbookTagRuleMatchType.CARD_LAST4 -> SettledMaskGuard.requireMaskedLast4(normalizedPattern)
            PassbookTagRuleMatchType.VPA -> {
                require(normalizedPattern == SettledMaskGuard.normalizeVpaHandle(normalizedPattern)) {
                    "Persisted VPA rule pattern must be normalized and PAN-masked"
                }
            }
        }
    }

    fun toDomain(): PassbookTagRule = PassbookTagRule(
        ruleKey = ruleKey,
        matchType = PassbookTagRuleMatchType.valueOf(matchType),
        normalizedPattern = normalizedPattern,
        action = PassbookTagRuleAction.valueOf(action),
        targetInstitutionLabel = targetInstitutionLabel,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
    )

    companion object {
        fun fromDomain(rule: PassbookTagRule): PassbookTagRuleEntity = PassbookTagRuleEntity(
            ruleKey = rule.ruleKey,
            matchType = rule.matchType.name,
            normalizedPattern = rule.normalizedPattern,
            action = rule.action.name,
            targetInstitutionLabel = rule.targetInstitutionLabel,
            createdAtEpochMillis = rule.createdAtEpochMillis,
            updatedAtEpochMillis = rule.updatedAtEpochMillis,
        )
    }
}

@Dao
interface SettledPassbookDao {
    @Upsert
    suspend fun upsertTagRule(rule: PassbookTagRuleEntity)

    @Upsert
    suspend fun upsertAccounts(accounts: List<SettledAccountRefEntity>)

    @Upsert
    suspend fun upsertTransactions(transactions: List<SettledFinancialTransactionEntity>)

    @Query("DELETE FROM settled_financial_accounts")
    suspend fun clearAccounts()

    @Query("DELETE FROM settled_financial_transactions")
    suspend fun clearTransactions()

    @Query("SELECT * FROM passbook_tag_rules ORDER BY updated_at_epoch_millis DESC")
    fun observeTagRules(): Flow<List<PassbookTagRuleEntity>>

    @Query("SELECT * FROM passbook_tag_rules ORDER BY updated_at_epoch_millis DESC")
    suspend fun getTagRulesSnapshot(): List<PassbookTagRuleEntity>

    @Query("SELECT * FROM settled_financial_accounts ORDER BY account_kind ASC, display_name ASC")
    suspend fun getAccountsSnapshot(): List<SettledAccountRefEntity>

    @Query("SELECT * FROM settled_financial_transactions ORDER BY occurred_at_epoch_millis DESC")
    suspend fun getTransactionsSnapshot(): List<SettledFinancialTransactionEntity>

    @Transaction
    suspend fun replaceLedgerSnapshot(
        accounts: List<SettledAccountRefEntity>,
        transactions: List<SettledFinancialTransactionEntity>,
    ) {
        clearAccounts()
        clearTransactions()
        if (accounts.isNotEmpty()) {
            upsertAccounts(accounts)
        }
        if (transactions.isNotEmpty()) {
            upsertTransactions(transactions)
        }
    }
}

/**
 * Offline SQLCipher-backed repository persisting reusable VPA and `last4` Passbook tag rules
 * (`SPEC.md` Section 4.2 & Section 6) and derived settled RRN transactions.
 */
class SettledPassbookRepository(
    private val dao: SettledPassbookDao,
) {
    fun observeSavedRules(): Flow<Map<String, PassbookTagRule>> =
        dao.observeTagRules().map { entities ->
            entities.associate { entity ->
                val domain = entity.toDomain()
                domain.ruleKey to domain
            }
        }

    suspend fun loadSavedRules(): Map<String, PassbookTagRule> =
        dao.getTagRulesSnapshot().associate { entity ->
            val domain = entity.toDomain()
            domain.ruleKey to domain
        }

    suspend fun saveRule(rule: PassbookTagRule) {
        dao.upsertTagRule(PassbookTagRuleEntity.fromDomain(rule))
    }

    suspend fun persistSummary(
        summary: SettledPassbookSummary,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val accountEntities = summary.accounts.map {
            SettledAccountRefEntity.fromDomain(it, nowEpochMillis)
        }
        val txnEntities = summary.allLedgerRows.map {
            SettledFinancialTransactionEntity.fromDomain(it, nowEpochMillis)
        }
        dao.replaceLedgerSnapshot(accountEntities, txnEntities)
    }
}
