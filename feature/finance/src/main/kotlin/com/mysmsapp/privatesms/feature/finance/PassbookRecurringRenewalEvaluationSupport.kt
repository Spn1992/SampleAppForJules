package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookManualRecurringTemplateDao
import com.mysmsapp.privatesms.core.database.PassbookRecurringCommitmentDao
import com.mysmsapp.privatesms.core.database.RecurringCadenceDebitProjection
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import java.time.YearMonth
import java.time.ZoneId

data class PassbookRecurringRenewalEvaluationDaos(
    val appMetadataDao: AppMetadataDao,
    val recurringCommitmentDao: PassbookRecurringCommitmentDao,
    val manualRecurringTemplateDao: PassbookManualRecurringTemplateDao,
    val offlinePassbookRepository: OfflinePassbookRepository,
)

data class PassbookRecurringRenewalEvaluationMetadata(
    val globalEnabled: Boolean,
    val globalDefaultLeadDays: Int,
    val financialMonthStartDay: Int,
    val visibilityCriteria: PassbookVisibilityCriteria,
    val annotations: Map<String, TransactionAnnotation>,
    val refundLinks: List<RefundLink>,
    val refundTotalsByDebitId: Map<String, Long>,
    val offlineFxRates: Map<String, OfflineFxRate>,
    val customCategories: List<PassbookCustomCategory> = emptyList(),
    val compiledRuleIndex: CompiledMerchantRuleIndex = CompiledMerchantRuleIndex.EMPTY,
)

data class PassbookRecurringCycleWindow(
    val currentCycleYearMonth: YearMonth,
    val periodBounds: Pair<Long, Long>,
    val cadenceStartInclusiveMillis: Long,
)

data class PassbookRecurringRenewalCheckOutcome(
    val skippedGlobalDisabled: Boolean = false,
    val evaluatedDetectedCount: Int = 0,
    val evaluation: PassbookRecurringRenewalEvaluationResult = PassbookRecurringRenewalEvaluationResult(),
)

/**
 * Shared offline evaluator for Passbook recurring renewal alerts modeled on
 * [PassbookBudgetAlertEvaluationSupport]. Batch-loads Passbook local metadata (annotations,
 * refund links, offline FX rates, merged duplicate links, hidden accounts, financial cycle start
 * day) and renewal alert settings in one [AppMetadataDao.getByKeys] query so background renewal
 * notifications stay aligned with Passbook UI recurring spend and visibility rules.
 */
object PassbookRecurringRenewalEvaluationSupport {
    private val RENEWAL_EVALUATION_METADATA_KEYS: List<String> =
        listOf(
            PassbookCustomCategoryCodec.METADATA_KEY_CUSTOM_CATEGORIES,
            PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES,
            RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS,
            RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS,
            RoomPassbookLocalMetadataStore.METADATA_KEY_OFFLINE_FX_RATES,
            RoomPassbookLocalMetadataStore.METADATA_KEY_MERGED_DUPLICATE_LINKS,
            RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS,
            RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY,
            PassbookRecurringRenewalAlertKeys.NOTIFICATIONS_ENABLED,
            PassbookRecurringRenewalAlertKeys.DEFAULT_LEAD_DAYS,
        )

    suspend fun readEvaluationMetadata(appMetadataDao: AppMetadataDao): PassbookRecurringRenewalEvaluationMetadata {
        val valuesByKey =
            appMetadataDao
                .getByKeys(RENEWAL_EVALUATION_METADATA_KEYS)
                .associate { it.metadataKey to it.metadataValue }
        val customMeta = PassbookCustomCategoryCodec.decodeFromValues(valuesByKey)
        val compiledRuleIndex =
            CompiledMerchantRuleIndex.compile(
                exactRules = customMeta.merchantRules,
                patternRules = customMeta.merchantPatternRules,
                exactRuleActions = customMeta.exactMerchantRuleActions,
            )
        val localMeta = PassbookLocalMetadataCodec.decodeForRecurringRenewalEvaluation(valuesByKey)
        val globalEnabled =
            PassbookRecurringRenewalAlertKeys.isNotificationsEnabled(
                valuesByKey[PassbookRecurringRenewalAlertKeys.NOTIFICATIONS_ENABLED],
            )
        val globalDefaultLeadDays =
            PassbookRecurringRenewalAlertKeys.parseDefaultLeadDays(
                valuesByKey[PassbookRecurringRenewalAlertKeys.DEFAULT_LEAD_DAYS],
            )
        return PassbookRecurringRenewalEvaluationMetadata(
            globalEnabled = globalEnabled,
            globalDefaultLeadDays = globalDefaultLeadDays,
            financialMonthStartDay = localMeta.financialMonthStartDay,
            visibilityCriteria =
                PassbookVisibilityCriteria(
                    mergedDuplicateLinks = localMeta.mergedDuplicateLinks,
                    hiddenAccountIds = localMeta.hiddenAccountIds,
                ),
            annotations = localMeta.annotations,
            refundLinks = localMeta.refundLinks,
            refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(localMeta.refundLinks),
            offlineFxRates = localMeta.offlineFxRates,
            customCategories = customMeta.customCategories,
            compiledRuleIndex = compiledRuleIndex,
        )
    }

    fun resolveRecurringCycleWindow(
        financialMonthStartDay: Int,
        nowEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): PassbookRecurringCycleWindow {
        val currentCycleYearMonth =
            SmsDateFormatter.financialCycleYearMonthOf(
                epochMillis = nowEpochMillis,
                startDay = financialMonthStartDay,
                zoneId = zoneId,
            )
        val periodBounds =
            SmsDateFormatter.financialCycleEpochBounds(
                cycleYearMonth = currentCycleYearMonth,
                startDay = financialMonthStartDay,
                zoneId = zoneId,
            )
        val cadenceStartYearMonth =
            currentCycleYearMonth.minusMonths(PassbookRecurringRenewalAlertKeys.RECURRING_CADENCE_LOOKBACK_MONTHS)
        val cadenceStartInclusiveMillis =
            SmsDateFormatter
                .financialCycleEpochBounds(
                    cycleYearMonth = cadenceStartYearMonth,
                    startDay = financialMonthStartDay,
                    zoneId = zoneId,
                ).first
        return PassbookRecurringCycleWindow(
            currentCycleYearMonth = currentCycleYearMonth,
            periodBounds = periodBounds,
            cadenceStartInclusiveMillis = cadenceStartInclusiveMillis,
        )
    }

    fun filterEligibleCadenceHistory(
        cadenceHistory: List<RecurringCadenceDebitProjection>,
        metadata: PassbookRecurringRenewalEvaluationMetadata,
    ): List<RecurringCadenceDebitProjection> {
        val visibleHistory =
            PassbookTransactionVisibilityFilter.filterVisibleCadenceHistory(
                cadenceHistory = cadenceHistory,
                criteria = metadata.visibilityCriteria,
            )
        if (visibleHistory.isEmpty()) return emptyList()
        return visibleHistory.filter { row ->
            isRecurringCadenceHistoryRowEligible(
                row = row,
                annotations = metadata.annotations,
                refundTotalsByDebitId = metadata.refundTotalsByDebitId,
                offlineFxRates = metadata.offlineFxRates,
                compiledRuleIndex = metadata.compiledRuleIndex,
            )
        }
    }

    suspend fun evaluate(
        daos: PassbookRecurringRenewalEvaluationDaos,
        nowEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        ledgerEngine: PassbookLedgerEngine = PassbookLedgerEngine(),
    ): PassbookRecurringRenewalCheckOutcome {
        val metadata = readEvaluationMetadata(daos.appMetadataDao)
        if (!metadata.globalEnabled) {
            return PassbookRecurringRenewalCheckOutcome(skippedGlobalDisabled = true)
        }

        val commitmentOverrides =
            daos.recurringCommitmentDao
                .getAllSnapshot()
                .associate { entity -> entity.merchantKey to entity.toDomain() }
        val manualTemplates =
            daos.manualRecurringTemplateDao
                .getAllTemplatesSnapshot()
                .mapNotNull { it.toDomainOrNull() }
        val processedOccurrenceKeys =
            daos.manualRecurringTemplateDao
                .getAllOccurrenceKeysSnapshot()
                .toHashSet()

        val detectedItems =
            computeDetectedRecurringItems(
                offlinePassbookRepository = daos.offlinePassbookRepository,
                commitmentOverrides = commitmentOverrides,
                metadata = metadata,
                nowEpochMillis = nowEpochMillis,
                zoneId = zoneId,
                ledgerEngine = ledgerEngine,
            )

        val evaluation =
            PassbookRecurringRenewalAlertEvaluator.evaluate(
                detectedItems = detectedItems,
                commitmentOverrides = commitmentOverrides,
                manualTemplates = manualTemplates,
                processedOccurrenceKeys = processedOccurrenceKeys,
                nowEpochMillis = nowEpochMillis,
                globalEnabled = true,
                globalDefaultLeadDays = metadata.globalDefaultLeadDays,
                zoneId = zoneId,
                hiddenAccountIds = metadata.visibilityCriteria.hiddenAccountIds,
            )

        return PassbookRecurringRenewalCheckOutcome(
            skippedGlobalDisabled = false,
            evaluatedDetectedCount = detectedItems.size,
            evaluation = evaluation,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun computeDetectedRecurringItems(
        offlinePassbookRepository: OfflinePassbookRepository,
        commitmentOverrides: Map<String, PassbookRecurringCommitmentOverride>,
        metadata: PassbookRecurringRenewalEvaluationMetadata,
        nowEpochMillis: Long,
        zoneId: ZoneId,
        ledgerEngine: PassbookLedgerEngine,
    ): List<PassbookRecurringBillItem> {
        val window =
            resolveRecurringCycleWindow(
                financialMonthStartDay = metadata.financialMonthStartDay,
                nowEpochMillis = nowEpochMillis,
                zoneId = zoneId,
            )
        val visibleTransactions =
            loadVisibleRecurringTransactions(
                offlinePassbookRepository = offlinePassbookRepository,
                startInclusiveMillis = window.cadenceStartInclusiveMillis,
                endExclusiveMillis = window.periodBounds.second,
                visibilityCriteria = metadata.visibilityCriteria,
            )
        if (visibleTransactions.isEmpty()) return emptyList()

        val userOverrides =
            offlinePassbookRepository.getUserOverridesByTransactionIds(
                visibleTransactions.map { it.id },
            )
        val rawCadenceHistory =
            offlinePassbookRepository.getRecurringCadenceHistoryInWindowSnapshot(
                startInclusiveMillis = window.cadenceStartInclusiveMillis,
                endExclusiveMillis = window.periodBounds.second,
            )
        val cadenceHistory = filterEligibleCadenceHistory(rawCadenceHistory, metadata)
        val summary =
            ledgerEngine.buildSummaryFromPersistedRows(
                transactions = visibleTransactions,
                userOverrides = userOverrides,
                referenceTimeEpochMillis = nowEpochMillis,
                monthLabelOverride = window.currentCycleYearMonth.toString(),
            )
        val recurringSummary =
            PassbookRecurringCommitmentsEngine.computeSummary(
                summary = summary,
                periodBounds = window.periodBounds,
                selectedAccountId = null,
                categorizer = buildRenewalCategorizer(metadata),
                annotations = metadata.annotations,
                refundTotalsByDebitId = metadata.refundTotalsByDebitId,
                financialMonthStartDay = metadata.financialMonthStartDay,
                commitmentOverrides = commitmentOverrides,
                cadenceHistory = cadenceHistory,
                referenceTimeMillis = nowEpochMillis,
                customCategories = metadata.customCategories,
                offlineFxRates = metadata.offlineFxRates,
                compiledRuleIndex = metadata.compiledRuleIndex,
            )
        return recurringSummary.items.filter { it.manualTemplateId == null }
    }

    private fun buildRenewalCategorizer(
        metadata: PassbookRecurringRenewalEvaluationMetadata,
    ): (FinancialTransaction) -> PassbookResolvedCategory {
        val customCategoriesById = indexPassbookCustomCategoriesById(metadata.customCategories)
        val validCustomIds = customCategoriesById.keys
        return { txn ->
            val categoryKey =
                PassbookExpenseCategorizer.categorizeKey(
                    txn = txn,
                    compiledRuleIndex = metadata.compiledRuleIndex,
                    validCustomCategoryIds = validCustomIds,
                )
            resolvePassbookCategory(categoryKey, customCategoriesById)
        }
    }

    private suspend fun loadVisibleRecurringTransactions(
        offlinePassbookRepository: OfflinePassbookRepository,
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
        visibilityCriteria: PassbookVisibilityCriteria,
    ): List<FinancialTransaction> {
        val windowTransactions =
            offlinePassbookRepository.getTransactionsInWindowSnapshot(
                startInclusiveMillis = startInclusiveMillis,
                endExclusiveMillis = endExclusiveMillis,
            )
        val activeMandates = offlinePassbookRepository.getActiveMandatesSnapshot()
        val mergedTransactions =
            LinkedHashMap<String, FinancialTransaction>(windowTransactions.size + activeMandates.size)
                .apply {
                    for (txn in windowTransactions) put(txn.id, txn)
                    for (mandate in activeMandates) putIfAbsent(mandate.id, mandate)
                }.values
                .toList()
        return PassbookTransactionVisibilityFilter.filterVisibleTransactions(
            transactions = mergedTransactions,
            criteria = visibilityCriteria,
        )
    }
}

internal fun isRecurringCadenceHistoryRowEligible(
    row: RecurringCadenceDebitProjection,
    annotations: Map<String, TransactionAnnotation>,
    refundTotalsByDebitId: Map<String, Long>,
    offlineFxRates: Map<String, OfflineFxRate>,
    compiledRuleIndex: CompiledMerchantRuleIndex = CompiledMerchantRuleIndex.EMPTY,
): Boolean {
    val annotation = if (row.transactionId.isNotBlank()) annotations[row.transactionId] else null
    val actions = compiledRuleIndex.resolveActionsForMerchantKey(row.merchantKey)
    if (PassbookMerchantRuleEngine.isExcludedByAnnotationOrRule(annotation, actions)) return false
    if (!hasEligibleCadenceCurrency(row.currencyCode, annotation, offlineFxRates)) return false
    val linkedRefundPaise = if (row.transactionId.isNotBlank()) refundTotalsByDebitId[row.transactionId] ?: 0L else 0L
    return !isFullyRefundedCadenceRow(row.amountPaise, annotation, linkedRefundPaise)
}

private fun hasEligibleCadenceCurrency(
    rawCurrencyCode: String,
    annotation: TransactionAnnotation?,
    offlineFxRates: Map<String, OfflineFxRate>,
): Boolean {
    val normalizedCurrency = InrCurrencyFormatter.normalizeCurrencyCode(rawCurrencyCode)
    if (normalizedCurrency == InrCurrencyFormatter.DEFAULT_CURRENCY_CODE) return true
    val hasOverride = annotation?.billedInrOverridePaise?.let { it > 0L } == true
    val hasFxRate = offlineFxRates[normalizedCurrency]?.rateMicroInrPerUnit?.let { it > 0L } == true
    return hasOverride || hasFxRate
}

private fun isFullyRefundedCadenceRow(
    amountPaise: Long,
    annotation: TransactionAnnotation?,
    linkedRefundPaise: Long,
): Boolean {
    if (linkedRefundPaise <= 0L || amountPaise <= 0L) return false
    val personalShare = annotation?.personalSharePaise
    val baseSpend =
        if (personalShare != null && personalShare > 0L) {
            personalShare.coerceIn(1L, amountPaise)
        } else {
            amountPaise
        }
    return linkedRefundPaise >= baseSpend
}
