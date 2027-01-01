package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.common.BillingCycleWindow
import com.mysmsapp.privatesms.core.common.CreditCardCycleCalculator
import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.common.SmsInlineQuoteParser
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.ExtractionMatchSource
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsExtractionDiagnostic
import com.mysmsapp.privatesms.core.model.SmsExtractionRejectionReason
import com.mysmsapp.privatesms.core.model.SpendBreakdownBucket
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.UncapturedSenderGroup
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Multi-state Passbook ledger engine implementing:
 * - 48-hour UPI AutoPay settlement matching (12-digit RRN + last4 + normalized merchant + amount)
 * - 48-hour post-scheduled-date expiry for paused/opted-out mandates
 * - RuPay Credit Card on UPI liability isolation
 * - Paired RRN credit-card bill settlement & wallet load neutral transfer consolidation
 * - Smart Reminders synchronization
 * - Local user state and merchant overrides with immediate chart recalculation
 */
@Singleton
@Suppress("TooManyFunctions", "LongMethod", "CyclomaticComplexMethod", "LongParameterList", "LargeClass", "NestedBlockDepth")
open class PassbookLedgerEngine(
    private val extractor: IndianFinancialSmsExtractor = IndianFinancialSmsExtractor(),
    private val scorer: JointSmsScorer = JointSmsScorer(),
) {
    @Inject
    constructor() : this(IndianFinancialSmsExtractor(), JointSmsScorer())

    private data class ExtractionCacheKey(
        val smsId: String,
        val senderAddress: String,
        val body: String,
        val timestampEpochMillis: Long,
        val alreadyGated: Boolean,
    )

    private val extractionCacheLock = Any()
    private val extractionCache =
        object : LinkedHashMap<ExtractionCacheKey, Any>(EXTRACTION_CACHE_INITIAL_CAP, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ExtractionCacheKey, Any>?): Boolean =
                size > MAX_EXTRACTION_CACHE_ENTRIES
        }

    private val customRulesLock = Any()

    @Volatile
    private var compiledCustomRules: CompiledCustomSmsRuleIndex = CompiledCustomSmsRuleIndex.EMPTY

    fun setCustomSmsRules(rules: List<CustomSmsParserRule>) {
        val nextSignature = CompiledCustomSmsRuleIndex.computeCanonicalSignature(rules)
        synchronized(customRulesLock) {
            if (nextSignature == compiledCustomRules.canonicalSignature) {
                return
            }
            compiledCustomRules = CompiledCustomSmsRuleIndex.compile(rules)
        }
        clearExtractionCache()
    }

    fun hasActiveCustomSmsRules(): Boolean = !compiledCustomRules.isEmpty

    fun matchesAnyCustomSmsRuleSender(rawSender: String): Boolean {
        val index = compiledCustomRules
        if (index.isEmpty) return false
        val header = extractor.parseTraiHeader(rawSender)
        if (header.isPromotional) return false
        return index.matchesAnyRuleSender(rawSender, header.principalCode)
    }

    open fun clearExtractionCache() {
        synchronized(extractionCacheLock) {
            extractionCache.clear()
        }
    }

    open fun clearAllForErasure() {
        synchronized(customRulesLock) {
            compiledCustomRules = CompiledCustomSmsRuleIndex.EMPTY
        }
        clearExtractionCache()
    }

    private data class ParsedSenderHeaders(
        val traiHeaderInfo: TraiHeaderInfo,
        val senderHeader: TraiSenderHeader,
    )

    private fun extractBatchWithCache(
        messages: List<PassbookSmsRecord>,
        alreadyGated: Boolean,
        alreadyGatedSmsIds: Set<String> = emptySet(),
    ): Array<FinancialTransaction?> {
        val count = messages.size
        if (count == 0) return emptyArray()

        val hasPerMessageGatedIds = !alreadyGated && alreadyGatedSmsIds.isNotEmpty()
        val effectiveAlreadyGated =
            if (hasPerMessageGatedIds) {
                BooleanArray(count) { i -> messages[i].smsId in alreadyGatedSmsIds }
            } else {
                null
            }
        val results = arrayOfNulls<FinancialTransaction>(count)
        var coldCache = false
        var missKeys: Array<ExtractionCacheKey?>? = null
        var missIndices: IntArray? = null
        var missCount = 0

        synchronized(extractionCacheLock) {
            if (extractionCache.isEmpty()) {
                coldCache = true
            } else {
                val keys = arrayOfNulls<ExtractionCacheKey>(count)
                val misses = IntArray(count)
                for (i in 0 until count) {
                    val sms = messages[i]
                    val gated = effectiveAlreadyGated?.get(i) ?: alreadyGated
                    val key =
                        ExtractionCacheKey(
                            smsId = sms.smsId,
                            senderAddress = sms.senderAddress,
                            body = sms.body,
                            timestampEpochMillis = sms.timestampEpochMillis,
                            alreadyGated = gated,
                        )
                    val cached = extractionCache[key]
                    if (cached != null) {
                        results[i] = if (cached === CACHED_NULL_SENTINEL) null else cached as FinancialTransaction
                    } else {
                        keys[i] = key
                        misses[missCount++] = i
                    }
                }
                missKeys = keys
                missIndices = misses
            }
        }

        if (!coldCache && missCount == 0) return results

        val senderHeadersCache = HashMap<String, ParsedSenderHeaders>()
        if (coldCache) {
            for (i in 0 until count) {
                val gated = effectiveAlreadyGated?.get(i) ?: alreadyGated
                results[i] = extractSingleUncached(messages[i], gated, senderHeadersCache)
            }
            synchronized(extractionCacheLock) {
                for (i in 0 until count) {
                    val sms = messages[i]
                    val gated = effectiveAlreadyGated?.get(i) ?: alreadyGated
                    val key =
                        ExtractionCacheKey(
                            smsId = sms.smsId,
                            senderAddress = sms.senderAddress,
                            body = sms.body,
                            timestampEpochMillis = sms.timestampEpochMillis,
                            alreadyGated = gated,
                        )
                    extractionCache[key] = results[i] ?: CACHED_NULL_SENTINEL
                }
            }
            return results
        }

        val misses = missIndices!!
        val keys = missKeys!!
        for (i in 0 until missCount) {
            val idx = misses[i]
            val gated = effectiveAlreadyGated?.get(idx) ?: alreadyGated
            results[idx] = extractSingleUncached(messages[idx], gated, senderHeadersCache)
        }

        synchronized(extractionCacheLock) {
            for (i in 0 until missCount) {
                val idx = misses[i]
                extractionCache[keys[idx]!!] = results[idx] ?: CACHED_NULL_SENTINEL
            }
        }
        return results
    }

    private fun extractSingleUncached(
        sms: PassbookSmsRecord,
        alreadyGated: Boolean,
        senderHeadersCache: MutableMap<String, ParsedSenderHeaders>,
    ): FinancialTransaction? {
        val trimmedBody = SmsInlineQuoteParser.stripInlineQuotePrefix(sms.body).trim()
        if (trimmedBody.isEmpty()) return null
        val lowerBody = trimmedBody.lowercase(Locale.ROOT)
        val activeCustomRules = compiledCustomRules
        val hasSupportedCurrency = SmsFastTextScanners.hasSupportedCurrencyToken(lowerBody)
        if (!hasSupportedCurrency && activeCustomRules.isEmpty) {
            return null
        }
        val parsedHeaders =
            senderHeadersCache.getOrPut(sms.senderAddress) {
                val headerInfo = TraiHeaderParser.parse(sms.senderAddress)
                ParsedSenderHeaders(
                    traiHeaderInfo = headerInfo,
                    senderHeader = toTraiSenderHeader(headerInfo),
                )
            }
        if (!hasSupportedCurrency &&
            !activeCustomRules.matchesAnyRuleSender(sms.senderAddress, parsedHeaders.senderHeader.principalCode)
        ) {
            return null
        }
        val excluded =
            if (alreadyGated) {
                false
            } else {
                onScorerPassbookGateCheck(sms)
                if (scorer.hasDiagnosticLogger) {
                    scorer.shouldExcludeFromPassbook(
                        sms =
                            IncomingSms(
                                messageId = sms.smsId,
                                sender = sms.senderAddress,
                                body = trimmedBody,
                                timestampEpochMs = sms.timestampEpochMillis,
                            ),
                        header = parsedHeaders.traiHeaderInfo,
                        lowerBody = lowerBody,
                    )
                } else {
                    scorer.shouldExcludeFromPassbook(
                        rawBody = trimmedBody,
                        header = parsedHeaders.traiHeaderInfo,
                        lowerBody = lowerBody,
                    )
                }
            }
        if (excluded) return null
        onUncachedExtraction(sms)
        if (hasSupportedCurrency) {
            val builtIn =
                extractor.extract(
                    sms = sms,
                    header = parsedHeaders.senderHeader,
                    trimmedBody = trimmedBody,
                    lowerBody = lowerBody,
                    currencyTokenVerified = true,
                )
            if (builtIn != null) {
                return BankSelfTransferRules.annotateRefundCreditIfNeeded(builtIn, lowerBody)
            }
        }
        if (!activeCustomRules.isEmpty && !parsedHeaders.senderHeader.isPromotional) {
            val customOutcome =
                CustomSmsParserRuleEngine.extractFallback(
                    sms = sms,
                    header = parsedHeaders.senderHeader,
                    trimmedBody = trimmedBody,
                    lowerBody = lowerBody,
                    compiledRules = activeCustomRules,
                    extractor = extractor,
                    rulePack = extractor.activeRulePack,
                )
            if (customOutcome != null) {
                return BankSelfTransferRules.annotateRefundCreditIfNeeded(customOutcome.transaction, lowerBody)
            }
        }
        return null
    }

    /**
     * Runs the full offline diagnostic pipeline (`JointSmsScorer` -> `IndianFinancialSmsExtractor`
     * -> active or override custom rules) for a single SMS without touching the hot-path cache.
     */
    @Suppress("ReturnCount")
    fun diagnoseSms(
        sms: PassbookSmsRecord,
        overrideCustomRules: List<CustomSmsParserRule>? = null,
    ): SmsExtractionDiagnostic {
        val headerInfo = TraiHeaderParser.parse(sms.senderAddress)
        val senderHeader = toTraiSenderHeader(headerInfo)
        val trimmedBody = SmsInlineQuoteParser.stripInlineQuotePrefix(sms.body).trim()
        val lowerBody = trimmedBody.lowercase(Locale.ROOT)
        val activeRules =
            if (overrideCustomRules != null) {
                CompiledCustomSmsRuleIndex.compile(overrideCustomRules)
            } else {
                compiledCustomRules
            }
        val matchingRuleTokens =
            activeRules
                .findFirstMatchingRule(sms.senderAddress, senderHeader.principalCode)
                ?.lowerCustomCurrencyTokens
                .orEmpty()

        if (trimmedBody.isEmpty()) {
            return SmsExtractionDiagnostic(
                transaction = null,
                rejectionReason = SmsExtractionRejectionReason.EMPTY_BODY,
                matchSource = ExtractionMatchSource.NONE,
                traiPrincipalCode = senderHeader.principalCode,
            )
        }

        val decision =
            scorer.classify(
                sms =
                    IncomingSms(
                        messageId = sms.smsId,
                        sender = sms.senderAddress,
                        body = trimmedBody,
                        timestampEpochMs = sms.timestampEpochMillis,
                    ),
                includeTemplateHash = false,
            )
        val isPhishing = decision.phishingBanner != null
        val isTraiPromo = senderHeader.isPromotional || headerInfo.suffix == TraiSuffix.P
        if (isPhishing) {
            return SmsExtractionDiagnostic(
                transaction = null,
                rejectionReason = SmsExtractionRejectionReason.PHISHING_FLAGGED,
                matchSource = ExtractionMatchSource.NONE,
                numericCandidates = NumericCandidateScanner.scan(trimmedBody, matchingRuleTokens),
                traiPrincipalCode = senderHeader.principalCode,
                isPhishingFlagged = true,
            )
        }
        if (isTraiPromo) {
            return SmsExtractionDiagnostic(
                transaction = null,
                rejectionReason = SmsExtractionRejectionReason.TRAI_PROMOTIONAL_SUFFIX,
                matchSource = ExtractionMatchSource.NONE,
                numericCandidates = NumericCandidateScanner.scan(trimmedBody, matchingRuleTokens),
                traiPrincipalCode = senderHeader.principalCode,
            )
        }
        if (decision.category == SmsCategory.PROMOTIONS || decision.category == SmsCategory.SPAM) {
            return SmsExtractionDiagnostic(
                transaction = null,
                rejectionReason = SmsExtractionRejectionReason.SCORER_EXCLUDED_PROMO_OR_SPAM,
                matchSource = ExtractionMatchSource.NONE,
                numericCandidates = NumericCandidateScanner.scan(trimmedBody, matchingRuleTokens),
                traiPrincipalCode = senderHeader.principalCode,
            )
        }

        val builtInDiagnostic =
            extractor.evaluateDiagnostic(
                sms = sms,
                header = senderHeader,
                trimmedBody = trimmedBody,
                lowerBody = lowerBody,
                customCurrencyTokens = matchingRuleTokens,
            )
        if (builtInDiagnostic.transaction != null) {
            return builtInDiagnostic.copy(
                transaction = BankSelfTransferRules.annotateRefundCreditIfNeeded(builtInDiagnostic.transaction!!, lowerBody),
            )
        }

        if (!activeRules.isEmpty) {
            val customOutcome =
                CustomSmsParserRuleEngine.extractFallback(
                    sms = sms,
                    header = senderHeader,
                    trimmedBody = trimmedBody,
                    lowerBody = lowerBody,
                    compiledRules = activeRules,
                    extractor = extractor,
                    rulePack = extractor.activeRulePack,
                )
            if (customOutcome != null) {
                return builtInDiagnostic.copy(
                    transaction = BankSelfTransferRules.annotateRefundCreditIfNeeded(customOutcome.transaction, lowerBody),
                    rejectionReason = null,
                    matchSource = ExtractionMatchSource.CUSTOM_RULE,
                    matchedCustomRuleId = customOutcome.ruleId,
                )
            }
        }

        return builtInDiagnostic
    }

    /**
     * Groups recent unparsed local financial-like SMS senders (excluding OTPs, TRAI `-P`
     * promotional senders, phishing-flagged messages, and already-captured alerts) for
     * Passbook's "Senders seen but not captured" review list.
     */
    fun findUncapturedSenderGroups(
        messages: List<PassbookSmsRecord>,
        limit: Int = DEFAULT_UNCAPTURED_SENDER_LIMIT,
        maxScanMessages: Int = DEFAULT_UNCAPTURED_SCAN_WINDOW,
        isPreSortedDescending: Boolean = false,
    ): List<UncapturedSenderGroup> {
        if (messages.isEmpty() || limit <= 0) return emptyList()
        val effectiveScanWindow = maxScanMessages.coerceAtLeast(1)
        val recentSlice =
            if (isPreSortedDescending) {
                messages.take(effectiveScanWindow)
            } else {
                messages
                    .sortedByDescending { it.timestampEpochMillis }
                    .take(effectiveScanWindow)
            }
        val grouped = LinkedHashMap<String, UncapturedSenderAccumulator>()

        for (sms in recentSlice) {
            val diagnostic = diagnoseSms(sms)
            if (diagnostic.isCaptured) continue
            val reason = diagnostic.rejectionReason ?: continue
            if (!isEligibleForUncapturedReview(reason, diagnostic)) continue

            val senderKey =
                diagnostic.traiPrincipalCode
                    .ifBlank { sms.senderAddress.trim().uppercase(Locale.ENGLISH) }
                    .ifBlank { continue }
            val existing = grouped[senderKey]
            if (existing == null) {
                grouped[senderKey] =
                    UncapturedSenderAccumulator(
                        senderKey = senderKey,
                        displaySender = sms.senderAddress.trim(),
                        principalCode = diagnostic.traiPrincipalCode.ifBlank { senderKey },
                        messageCount = 1,
                        latestTimestampEpochMillis = sms.timestampEpochMillis,
                        sampleSms = sms,
                        sampleDiagnostic = diagnostic,
                    )
            } else {
                existing.messageCount++
                if (sms.timestampEpochMillis > existing.latestTimestampEpochMillis) {
                    existing.latestTimestampEpochMillis = sms.timestampEpochMillis
                    existing.displaySender = sms.senderAddress.trim()
                    existing.sampleSms = sms
                    existing.sampleDiagnostic = diagnostic
                }
            }
        }

        return grouped.values
            .sortedWith(
                compareByDescending<UncapturedSenderAccumulator> { it.messageCount }
                    .thenByDescending { it.latestTimestampEpochMillis },
            ).take(limit)
            .map { acc ->
                UncapturedSenderGroup(
                    senderKey = acc.senderKey,
                    displaySender = acc.displaySender,
                    principalCode = acc.principalCode,
                    messageCount = acc.messageCount,
                    latestTimestampEpochMillis = acc.latestTimestampEpochMillis,
                    sampleSms = acc.sampleSms,
                    sampleDiagnostic = acc.sampleDiagnostic,
                )
            }
    }

    private fun isEligibleForUncapturedReview(
        reason: SmsExtractionRejectionReason,
        diagnostic: SmsExtractionDiagnostic,
    ): Boolean =
        when (reason) {
            SmsExtractionRejectionReason.MISSING_CURRENCY_TOKEN,
            SmsExtractionRejectionReason.MISSING_DEBIT_OR_CREDIT_VERB,
            SmsExtractionRejectionReason.MISSING_PRIMARY_AMOUNT,
            -> diagnostic.numericCandidates.isNotEmpty()
            SmsExtractionRejectionReason.EMPTY_BODY,
            SmsExtractionRejectionReason.TRAI_PROMOTIONAL_SUFFIX,
            SmsExtractionRejectionReason.PHISHING_FLAGGED,
            SmsExtractionRejectionReason.SCORER_EXCLUDED_PROMO_OR_SPAM,
            SmsExtractionRejectionReason.OTP_CHALLENGE,
            SmsExtractionRejectionReason.PROMOTIONAL_COPY,
            SmsExtractionRejectionReason.FAILED_TRANSACTION_GUARD,
            -> false
        }

    private class UncapturedSenderAccumulator(
        val senderKey: String,
        var displaySender: String,
        val principalCode: String,
        var messageCount: Int,
        var latestTimestampEpochMillis: Long,
        var sampleSms: PassbookSmsRecord,
        var sampleDiagnostic: SmsExtractionDiagnostic,
    )

    protected open fun onUncachedExtraction(sms: PassbookSmsRecord) = Unit

    protected open fun onScorerPassbookGateCheck(sms: PassbookSmsRecord) = Unit

    private fun toTraiSenderHeader(headerInfo: TraiHeaderInfo): TraiSenderHeader {
        val rawTrimmed = headerInfo.rawSender
        val prefix = headerInfo.operatorCirclePrefix
        val entity = headerInfo.principalEntityCode
        val hasHyphenatedDlt = rawTrimmed.length >= 3 && rawTrimmed[2] == '-'
        if (prefix != null && entity != null && hasHyphenatedDlt) {
            val suffixChar =
                when (headerInfo.suffix) {
                    TraiSuffix.P -> 'P'
                    TraiSuffix.S -> 'S'
                    TraiSuffix.T -> 'T'
                    TraiSuffix.G -> 'G'
                    TraiSuffix.NONE -> null
                }
            return TraiSenderHeader(
                dltPrefix = prefix,
                principalCode = entity,
                categorySuffix = suffixChar,
            )
        }
        return if (rawTrimmed.length >= 13 && rawTrimmed[2] == '-') {
            extractor.parseTraiHeader(rawTrimmed)
        } else {
            TraiSenderHeader(
                dltPrefix = null,
                principalCode = rawTrimmed.uppercase(Locale.ENGLISH),
                categorySuffix = null,
            )
        }
    }

    internal fun extractionCacheSize(): Int = synchronized(extractionCacheLock) { extractionCache.size }

    /**
     * Processes pre-classified `(IncomingSms, ClassificationDecision)` pairs through the
     * multi-state Passbook ledger, gating each message with [JointSmsScorer]'s decision.
     */
    open fun processClassifiedBatch(
        items: List<Pair<IncomingSms, ClassificationDecision>>,
        userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeEpochMillis: Long? = null,
        monthLabelOverride: String? = null,
    ): MonthlyPassbookSummary {
        val gatedRecords =
            items.mapNotNull { (sms, decision) ->
                if (decision.category != SmsCategory.TRANSACTIONS ||
                    !decision.passbookEligible ||
                    decision.phishingBanner != null
                ) {
                    return@mapNotNull null
                }
                PassbookSmsRecord(
                    smsId = sms.messageId,
                    senderAddress = sms.sender,
                    body = sms.body,
                    timestampEpochMillis = sms.timestampEpochMs,
                    category = decision.category.displayName,
                )
            }
        return processCorpus(
            messages = gatedRecords,
            userOverrides = userOverrides,
            referenceTimeEpochMillis = referenceTimeEpochMillis,
            monthLabelOverride = monthLabelOverride,
            alreadyGated = true,
        )
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList")
    open fun processCorpus(
        messages: List<PassbookSmsRecord>,
        userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeEpochMillis: Long? = null,
        monthLabelOverride: String? = null,
        alreadyGated: Boolean = false,
        persistedAccounts: List<FinancialAccountRef>? = null,
    ): MonthlyPassbookSummary =
        processCorpusInternal(
            messages = messages,
            userOverrides = userOverrides,
            referenceTimeEpochMillis = referenceTimeEpochMillis,
            monthLabelOverride = monthLabelOverride,
            alreadyGated = alreadyGated,
            persistedAccounts = persistedAccounts,
            alreadyGatedSmsIds = emptySet(),
        )

    @Suppress("LongParameterList")
    open fun processCorpus(
        messages: List<PassbookSmsRecord>,
        userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeEpochMillis: Long? = null,
        monthLabelOverride: String? = null,
        alreadyGated: Boolean = false,
        persistedAccounts: List<FinancialAccountRef>? = null,
        alreadyGatedSmsIds: Set<String>,
    ): MonthlyPassbookSummary =
        processCorpusInternal(
            messages = messages,
            userOverrides = userOverrides,
            referenceTimeEpochMillis = referenceTimeEpochMillis,
            monthLabelOverride = monthLabelOverride,
            alreadyGated = alreadyGated,
            persistedAccounts = persistedAccounts,
            alreadyGatedSmsIds = alreadyGatedSmsIds,
        )

    @Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList")
    private fun processCorpusInternal(
        messages: List<PassbookSmsRecord>,
        userOverrides: Map<String, UserTransactionOverride>,
        referenceTimeEpochMillis: Long?,
        monthLabelOverride: String?,
        alreadyGated: Boolean,
        persistedAccounts: List<FinancialAccountRef>?,
        alreadyGatedSmsIds: Set<String>,
    ): MonthlyPassbookSummary {
        val sortedSms = messages.sortedBy { it.timestampEpochMillis }
        val effectiveReferenceTime =
            referenceTimeEpochMillis
                ?: sortedSms.lastOrNull()?.timestampEpochMillis
                ?: 0L

        val ledgerRows = ArrayList<FinancialTransaction>(sortedSms.size)
        val index = LedgerReconciliationIndex(FORTY_EIGHT_HOURS_MS)
        var rowsReorderedByDuplicateMerge = false

        val extractedBatch = extractBatchWithCache(sortedSms, alreadyGated, alreadyGatedSmsIds)
        for (i in extractedBatch.indices) {
            val extracted = extractedBatch[i] ?: continue
            if (reconcileExtractedTransaction(ledgerRows, index, extracted)) {
                rowsReorderedByDuplicateMerge = true
            }
        }

        // 4. Requirement 5: Expire unmatched OPEN UPCOMING_MANDATE rows 48h after scheduled debit date
        index.expireRemainingOpenMandates(ledgerRows, effectiveReferenceTime)

        if (rowsReorderedByDuplicateMerge) {
            ledgerRows.sortBy { it.occurredAtEpochMillis }
        }

        // 5. Requirement 8: Apply local user state / merchant overrides
        val overriddenRows = applyUserOverrides(ledgerRows, userOverrides)

        return buildMonthlySummary(
            rows = overriddenRows,
            referenceTimeEpochMillis = effectiveReferenceTime,
            monthLabelOverride = monthLabelOverride,
            rowTimeOrder = RowTimeOrder.ASCENDING,
            persistedAccounts = persistedAccounts,
            mergePersistedAccountsState = false,
        )
    }

    /**
     * Incrementally merges [newMessages] into [existingTransactions] without re-scanning or
     * re-extracting historical SMS records. Preserves RRN deduplication, RuPay credit-card bill
     * pairing, 48-hour AutoPay mandate superseding, mandate expiry, and user overrides.
     */
    @Suppress("LongMethod", "LongParameterList")
    open fun processIncrementalSms(
        existingTransactions: List<FinancialTransaction>,
        newMessages: List<PassbookSmsRecord>,
        userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeEpochMillis: Long? = null,
        monthLabelOverride: String? = null,
        alreadyGated: Boolean = false,
        persistedAccounts: List<FinancialAccountRef>? = null,
    ): MonthlyPassbookSummary {
        val sortedNew = newMessages.sortedBy { it.timestampEpochMillis }
        val ledgerRows = ArrayList<FinancialTransaction>(existingTransactions.size + sortedNew.size)
        val existingSourceIds = HashSet<String>(existingTransactions.size)
        val index = LedgerReconciliationIndex(FORTY_EIGHT_HOURS_MS)

        val sortedExisting =
            if (inspectRowTimeOrderAndMax(existingTransactions).first == RowTimeOrder.ASCENDING) {
                existingTransactions
            } else {
                existingTransactions.sortedBy { it.occurredAtEpochMillis }
            }
        for (row in sortedExisting) {
            val candidate =
                if (row.state == FinancialTransactionState.UPCOMING_MANDATE &&
                    row.mandateStatus == MandateLifecycleStatus.EXPIRED &&
                    row.supersededByTransactionId == null
                ) {
                    row.copy(mandateStatus = MandateLifecycleStatus.OPEN)
                } else {
                    row
                }
            val idx = ledgerRows.size
            ledgerRows.add(candidate)
            existingSourceIds.add(candidate.sourceSmsId)
            index.registerNewRow(candidate, idx)
        }

        var rowsReordered = false
        var lastTimestamp = sortedExisting.lastOrNull()?.occurredAtEpochMillis ?: 0L
        val supersededAccountIds = HashSet<String>()
        val unseenNewMessages = ArrayList<PassbookSmsRecord>(sortedNew.size)
        for (sms in sortedNew) {
            if (sms.smsId in existingSourceIds) continue
            unseenNewMessages.add(sms)
        }
        val extractedNew = extractBatchWithCache(unseenNewMessages, alreadyGated)
        for (i in extractedNew.indices) {
            val extracted = extractedNew[i] ?: continue
            if (extracted.sourceSmsId in existingSourceIds) continue
            existingSourceIds.add(extracted.sourceSmsId)
            if (extracted.occurredAtEpochMillis < lastTimestamp) {
                rowsReordered = true
            } else {
                lastTimestamp = extracted.occurredAtEpochMillis
            }
            if (reconcileExtractedTransaction(ledgerRows, index, extracted, supersededAccountIds)) {
                rowsReordered = true
            }
        }

        val effectiveReferenceTime =
            referenceTimeEpochMillis
                ?: maxOf(lastTimestamp, sortedNew.lastOrNull()?.timestampEpochMillis ?: 0L)

        index.expireRemainingOpenMandates(ledgerRows, effectiveReferenceTime)
        if (rowsReordered) {
            ledgerRows.sortBy { it.occurredAtEpochMillis }
        }
        val overriddenRows = applyUserOverrides(ledgerRows, userOverrides)
        val filteredPersistedAccounts =
            if (persistedAccounts != null && supersededAccountIds.isNotEmpty()) {
                val activeAccountIds = overriddenRows.mapTo(HashSet()) { it.accountId }
                persistedAccounts.filterNot {
                    it.accountId in supersededAccountIds && it.accountId !in activeAccountIds
                }
            } else {
                persistedAccounts
            }
        return buildMonthlySummary(
            rows = overriddenRows,
            referenceTimeEpochMillis = effectiveReferenceTime,
            monthLabelOverride = monthLabelOverride,
            rowTimeOrder = RowTimeOrder.ASCENDING,
            persistedAccounts = filteredPersistedAccounts,
        )
    }

    /**
     * Convenience overload of [processIncrementalSms] that takes a [previousSummary].
     */
    @Suppress("LongParameterList")
    fun processIncrementalSms(
        previousSummary: MonthlyPassbookSummary,
        newMessages: List<PassbookSmsRecord>,
        userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeEpochMillis: Long? = null,
        monthLabelOverride: String? = null,
        alreadyGated: Boolean = false,
    ): MonthlyPassbookSummary =
        processIncrementalSms(
            existingTransactions = previousSummary.allTransactions,
            newMessages = newMessages,
            userOverrides = userOverrides,
            referenceTimeEpochMillis = referenceTimeEpochMillis,
            monthLabelOverride = monthLabelOverride,
            alreadyGated = alreadyGated,
            persistedAccounts = previousSummary.accounts,
        )

    /**
     * Extracts [FinancialTransaction] candidates from a delta batch of [newMessages] and returns
     * the indexed lookup keys needed to load only the minimal candidate rows from Room.
     */
    open fun extractDeltaCandidates(
        newMessages: List<PassbookSmsRecord>,
        alreadyGated: Boolean = false,
        alreadyGatedSmsIds: Set<String> = emptySet(),
    ): PassbookDeltaExtraction {
        if (newMessages.isEmpty()) {
            return PassbookDeltaExtraction.EMPTY
        }
        val sortedNew = newMessages.sortedBy { it.timestampEpochMillis }
        val extracted = ArrayList<FinancialTransaction>(sortedNew.size)
        val rrns = LinkedHashSet<String>()
        val receiptTimestamps = ArrayList<Long>()
        val receiptLast4Values = LinkedHashSet<String>()
        val bankSelfTransferTimestamps = ArrayList<Long>()
        val affectedAccountIds = LinkedHashSet<String>()

        val extractedBatch = extractBatchWithCache(sortedNew, alreadyGated, alreadyGatedSmsIds)
        for (i in extractedBatch.indices) {
            val txn = extractedBatch[i] ?: continue
            extracted.add(txn)
            txn.rrn?.takeIf { it.isNotBlank() }?.let(rrns::add)
            if (isRuPayCardBillReceiptRow(txn)) {
                receiptTimestamps.add(txn.occurredAtEpochMillis)
                if (txn.last4.isNotBlank()) {
                    receiptLast4Values.add(txn.last4)
                }
            }
            if (BankSelfTransferRules.isCandidate(txn)) {
                bankSelfTransferTimestamps.add(txn.occurredAtEpochMillis)
            }
            if (txn.accountId.isNotBlank()) {
                affectedAccountIds.add(txn.accountId)
            }
            txn.counterpartyAccountId?.takeIf { it.isNotBlank() }?.let(affectedAccountIds::add)
        }

        return PassbookDeltaExtraction(
            extractedTransactions = extracted,
            rrns = rrns,
            cardBillReceiptTimestampsMillis = receiptTimestamps,
            cardBillReceiptLast4Values = receiptLast4Values,
            affectedAccountIds = affectedAccountIds,
            bankSelfTransferTimestampsMillis = bankSelfTransferTimestamps,
        )
    }

    /**
     * Returns true when [extractedTransactions] contains an out-of-order historical bank transfer
     * or upcoming mandate at or before [maxPersistedTimestampMillis] that could retroactively pair
     * with or supersede an already-persisted newer transaction.
     */
    fun requiresFullRebuildForOutOfOrderDelta(
        extractedTransactions: List<FinancialTransaction>,
        maxPersistedTimestampMillis: Long,
    ): Boolean {
        if (maxPersistedTimestampMillis <= 0L) return false
        return extractedTransactions.any { txn ->
            txn.occurredAtEpochMillis <= maxPersistedTimestampMillis &&
                isOutOfOrderSensitiveTransaction(txn)
        }
    }

    /**
     * Overload of [requiresFullRebuildForOutOfOrderDelta] that avoids relying on pre-mutated
     * [persistedAccounts] timestamps. When [maxPersistedTransactionTimestampMillis] is provided
     * (from `financial_transactions` excluding the current delta), it is used as the authoritative
     * watermark. Otherwise, if any account in [persistedAccounts] was already mutated by a message
     * in [extractedTransactions] (`lastSmsId`), an out-of-order-sensitive delta safely falls back
     * to a full rebuild.
     */
    fun requiresFullRebuildForOutOfOrderDelta(
        extractedTransactions: List<FinancialTransaction>,
        persistedAccounts: List<FinancialAccountRef>,
        maxPersistedTransactionTimestampMillis: Long? = null,
    ): Boolean {
        if (extractedTransactions.none(::isOutOfOrderSensitiveTransaction)) return false
        if (maxPersistedTransactionTimestampMillis != null) {
            return requiresFullRebuildForOutOfOrderDelta(
                extractedTransactions = extractedTransactions,
                maxPersistedTimestampMillis = maxPersistedTransactionTimestampMillis,
            )
        }
        val extractedSourceIds = extractedTransactions.mapTo(HashSet(extractedTransactions.size)) { it.sourceSmsId }
        val hasPreMutatedAccount = persistedAccounts.any { it.lastSmsId in extractedSourceIds }
        if (hasPreMutatedAccount) return true
        val maxAccountTs = persistedAccounts.maxOfOrNull { it.lastSmsTimestampMillis } ?: 0L
        return requiresFullRebuildForOutOfOrderDelta(
            extractedTransactions = extractedTransactions,
            maxPersistedTimestampMillis = maxAccountTs,
        )
    }

    private fun isOutOfOrderSensitiveTransaction(txn: FinancialTransaction): Boolean =
        txn.state == FinancialTransactionState.UPCOMING_MANDATE ||
            (
                txn.state == FinancialTransactionState.INTERNAL_TRANSFER &&
                    txn.accountKind == AccountKind.BANK_ACCOUNT
            )

    /**
     * Reconciles [extractedTransactions] against only the minimal persisted [reconciliationCandidates]
     * (RRN matches, 48h/counterparty bank internal transfers, and open or unsuperseded expired upcoming
     * mandates) and derives updated account snapshots using [existingAccountTransactions] and
     * [existingAccounts], emitting only the minimal changed/new rows for
     * `OfflinePassbookRepository.persistDerivedLedgerDelta`.
     */
    @Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
    open fun reconcileIncrementalDelta(
        extractedTransactions: List<FinancialTransaction>,
        reconciliationCandidates: List<FinancialTransaction>,
        existingAccountTransactions: List<FinancialTransaction>,
        existingAccounts: List<FinancialAccountRef>,
        userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeEpochMillis: Long,
    ): PassbookLedgerDelta {
        val sortedCandidates =
            reconciliationCandidates
                .distinctBy { it.id }
                .sortedBy { it.occurredAtEpochMillis }
        val initialById = LinkedHashMap<String, FinancialTransaction>(sortedCandidates.size)
        val existingAccountTxnsById = existingAccountTransactions.associateBy { it.id }
        val existingSourceIds = HashSet<String>(sortedCandidates.size + existingAccountTransactions.size)
        val ledgerRows = ArrayList<FinancialTransaction>(sortedCandidates.size + extractedTransactions.size)
        val index = LedgerReconciliationIndex(FORTY_EIGHT_HOURS_MS)

        for (row in sortedCandidates) {
            initialById[row.id] = row
            existingSourceIds.add(row.sourceSmsId)
            row.pairedSourceSmsId?.let(existingSourceIds::add)
            val candidate =
                if (row.state == FinancialTransactionState.UPCOMING_MANDATE &&
                    row.mandateStatus == MandateLifecycleStatus.EXPIRED &&
                    row.supersededByTransactionId == null
                ) {
                    row.copy(mandateStatus = MandateLifecycleStatus.OPEN)
                } else {
                    row
                }
            val idx = ledgerRows.size
            ledgerRows.add(candidate)
            index.registerNewRow(candidate, idx)
        }
        for (row in existingAccountTransactions) {
            existingSourceIds.add(row.sourceSmsId)
            row.pairedSourceSmsId?.let(existingSourceIds::add)
        }

        for (extracted in extractedTransactions) {
            if (extracted.sourceSmsId in existingSourceIds) continue
            existingSourceIds.add(extracted.sourceSmsId)
            reconcileExtractedTransaction(ledgerRows, index, extracted)
        }

        index.expireRemainingOpenMandates(ledgerRows, referenceTimeEpochMillis)
        val overriddenRows = applyUserOverrides(ledgerRows, userOverrides)

        val upsertedTransactions = ArrayList<FinancialTransaction>()
        val upsertedReminders = ArrayList<SmartReminderItem>()
        val obsoleteReminderLinkedTxnIds = LinkedHashSet<String>()
        val affectedAccountIds = LinkedHashSet<String>()
        val visibleReconciledIds = HashSet<String>(overriddenRows.size)

        for (extracted in extractedTransactions) {
            if (extracted.accountId.isNotBlank()) {
                affectedAccountIds.add(extracted.accountId)
            }
            extracted.counterpartyAccountId?.takeIf { it.isNotBlank() }?.let(affectedAccountIds::add)
        }

        val newlyHiddenPersistedIds = LinkedHashSet<String>()
        for (row in overriddenRows) {
            val previous = initialById[row.id] ?: existingAccountTxnsById[row.id]
            val changed = previous == null || previous != row
            if (changed) {
                affectedAccountIds.add(row.accountId)
                row.counterpartyAccountId?.takeIf { it.isNotBlank() }?.let(affectedAccountIds::add)
                previous?.accountId?.takeIf { it.isNotBlank() }?.let(affectedAccountIds::add)
            }
            if (isSecondaryPairedTransfer(row)) {
                if (row.id in initialById || row.id in existingAccountTxnsById) {
                    newlyHiddenPersistedIds.add(row.id)
                }
                continue
            }
            visibleReconciledIds.add(row.id)
            if (changed) {
                upsertedTransactions.add(row)
                if (shouldCreateReminderForRow(row)) {
                    upsertedReminders.add(toSmartReminderItem(row))
                } else if (previous != null && shouldCreateReminderForRow(previous)) {
                    obsoleteReminderLinkedTxnIds.add(row.id)
                }
            }
        }
        val deletedTransactionIds =
            extractedTransactions
                .mapNotNull { extracted -> extracted.id.takeIf { it !in visibleReconciledIds } }
                .toCollection(LinkedHashSet())
        deletedTransactionIds.addAll(newlyHiddenPersistedIds)
        for (deletedId in deletedTransactionIds) {
            val deletedTxn = initialById[deletedId] ?: existingAccountTxnsById[deletedId]
            deletedTxn?.accountId?.takeIf { it.isNotBlank() }?.let(affectedAccountIds::add)
            deletedTxn?.counterpartyAccountId?.takeIf { it.isNotBlank() }?.let(affectedAccountIds::add)
        }

        val existingAccountsById = existingAccounts.associateBy { it.accountId }
        val overlaidById = LinkedHashMap<String, FinancialTransaction>(existingAccountTransactions.size + overriddenRows.size)
        for (row in existingAccountTransactions) {
            overlaidById[row.id] = row
        }
        for (deletedId in deletedTransactionIds) {
            overlaidById.remove(deletedId)
        }
        for (row in overriddenRows) {
            overlaidById[row.id] = row
        }
        val affectedRows = overlaidById.values.filter { it.accountId in affectedAccountIds }
        val effectiveDeltaRefTime =
            if (referenceTimeEpochMillis > 0L) referenceTimeEpochMillis else System.currentTimeMillis()
        val derivedAccounts =
            deriveAccountSnapshots(
                rows = affectedRows,
                referenceTimeEpochMillis = effectiveDeltaRefTime,
                persistedAccountsById = existingAccountsById,
            )
        val persistedAffectedAccounts =
            affectedAccountIds.mapNotNull { existingAccountsById[it] }
        val mergedAccounts =
            mergePersistedAccounts(
                derivedAccounts = derivedAccounts,
                persistedAccounts = persistedAffectedAccounts,
            )
        val derivedAccountIds = derivedAccounts.mapTo(HashSet()) { it.accountId }
        val deletedAccountIds =
            affectedAccountIds.filterTo(LinkedHashSet()) { accountId ->
                accountId in existingAccountsById && accountId !in derivedAccountIds
            }
        val upsertedAccounts =
            mergedAccounts.filter { account ->
                account.accountId !in deletedAccountIds && existingAccountsById[account.accountId] != account
            }

        return PassbookLedgerDelta(
            upsertedTransactions = upsertedTransactions,
            upsertedAccounts = upsertedAccounts,
            upsertedReminders = upsertedReminders,
            deletedTransactionIds = deletedTransactionIds,
            deletedAccountIds = deletedAccountIds,
            obsoleteReminderLinkedTransactionIds = obsoleteReminderLinkedTxnIds,
        )
    }

    private fun reconcileExtractedTransaction(
        ledgerRows: MutableList<FinancialTransaction>,
        index: LedgerReconciliationIndex,
        extracted: FinancialTransaction,
        supersededAccountIds: MutableSet<String>? = null,
    ): Boolean {
        // 1. Deduplicate identical settled debits reported by both UPI app + Bank (same 12-digit RRN + amount)
        val duplicateIdx = index.findDuplicateDebitIndex(extracted)
        if (duplicateIdx != null) {
            val existing = ledgerRows[duplicateIdx]
            val merged = mergeDuplicateDebit(existing, extracted)
            ledgerRows[duplicateIdx] = merged
            if (supersededAccountIds != null && existing.accountId != merged.accountId) {
                supersededAccountIds.add(existing.accountId)
            }
            return merged.occurredAtEpochMillis > existing.occurredAtEpochMillis &&
                duplicateIdx < ledgerRows.lastIndex
        }

        // 2. Pair credit card bill repayment receipt (e.g. SMS-10) with bank card-bill debit (e.g. SMS-09)
        if (isRuPayCardBillReceiptRow(extracted)) {
            val pairedBankDebitIdx = index.findPairedBankTransferIndex(ledgerRows, extracted)
            if (pairedBankDebitIdx >= 0) {
                index.pairCardBillReceipt(ledgerRows, pairedBankDebitIdx, extracted)
                return false
            }
        }

        // 3. Match settled POSTED_EXPENSE with 12-digit RRN against OPEN UPCOMING_MANDATE within 48h
        if (index.isAutoPaySettlementCandidate(extracted)) {
            val candidateNoticeIdx =
                findMatchingOpenMandateIndex(
                    rows = ledgerRows,
                    openMandateIndicesByKey = index.openMandateIndicesByKey,
                    settledDebit = extracted,
                )
            if (candidateNoticeIdx >= 0) {
                index.supersedeMatchedMandate(ledgerRows, candidateNoticeIdx, extracted)
                return false
            }
        }

        // 4. Pair bank-to-bank self-transfer (UPI / IMPS / NEFT) across distinct user bank accounts
        if (BankSelfTransferRules.isCandidate(extracted)) {
            val partnerIdx = index.findBankSelfTransferPartnerIndex(ledgerRows, extracted)
            if (partnerIdx >= 0) {
                index.pairBankSelfTransfer(ledgerRows, partnerIdx, extracted)
                return false
            }
        }

        val newIdx = ledgerRows.size
        ledgerRows.add(extracted)
        index.registerNewRow(extracted, newIdx)
        return false
    }

    /**
     * Reconstructs [MonthlyPassbookSummary] directly from persisted derived Room rows
     * (`financial_transactions`, `financial_accounts`, `smart_reminders`, and
     * `user_transaction_overrides`) without re-scanning or reclassifying raw `sms_message_meta`.
     */
    @Suppress("LongParameterList")
    open fun buildSummaryFromPersistedRows(
        transactions: List<FinancialTransaction>,
        accounts: List<FinancialAccountRef> = emptyList(),
        reminders: List<SmartReminderItem> = emptyList(),
        userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeEpochMillis: Long? = null,
        monthLabelOverride: String? = null,
    ): MonthlyPassbookSummary {
        val (rowTimeOrder, maxOccurredAt) = inspectRowTimeOrderAndMax(transactions)
        val effectiveReferenceTime = referenceTimeEpochMillis ?: maxOccurredAt
        val expiryAppliedRows = applyMandateExpiry(transactions, effectiveReferenceTime)
        val overriddenRows = applyUserOverrides(expiryAppliedRows, userOverrides)
        return buildMonthlySummary(
            rows = overriddenRows,
            referenceTimeEpochMillis = effectiveReferenceTime,
            monthLabelOverride = monthLabelOverride,
            rowTimeOrder = rowTimeOrder,
            persistedAccounts = accounts,
            persistedReminders = reminders,
        )
    }

    @Suppress("LongParameterList")
    fun buildSummaryFromPersistedRows(
        transactions: List<FinancialTransaction>,
        accounts: List<FinancialAccountRef>,
        reminders: List<SmartReminderItem>,
        userOverrides: Map<String, UserTransactionOverride>,
        referenceTimeEpochMillis: Long?,
        monthLabelOverride: String?,
        activeCycleTransactions: List<FinancialTransaction>?,
        activeCycleReferenceTimeEpochMillis: Long? = null,
    ): MonthlyPassbookSummary {
        val baseSummary =
            buildSummaryFromPersistedRows(
                transactions = transactions,
                accounts = accounts,
                reminders = reminders,
                userOverrides = userOverrides,
                referenceTimeEpochMillis = referenceTimeEpochMillis,
                monthLabelOverride = monthLabelOverride,
            )
        if (activeCycleTransactions == null) return baseSummary
        val (_, maxOccurredAt) = inspectRowTimeOrderAndMax(transactions)
        val effectiveReferenceTime = referenceTimeEpochMillis ?: maxOccurredAt
        val targetReferenceTime =
            if (effectiveReferenceTime > 0L) {
                effectiveReferenceTime
            } else {
                System.currentTimeMillis()
            }
        val cycleReferenceTime = activeCycleReferenceTimeEpochMillis ?: targetReferenceTime
        val overriddenActiveCycleRows = applyUserOverrides(activeCycleTransactions, userOverrides)
        val updatedAccounts =
            applyLiveCreditCardCycleSpend(
                accounts = baseSummary.accounts,
                activeCycleTransactions = overriddenActiveCycleRows,
                referenceTimeEpochMillis = cycleReferenceTime,
            )
        return if (updatedAccounts == baseSummary.accounts) {
            baseSummary
        } else {
            baseSummary.copy(accounts = updatedAccounts)
        }
    }

    /**
     * Builds the descending settled-activity list (`POSTED_EXPENSE`, `CREDIT_CARD_UPI_SPEND`,
     * `INTERNAL_TRANSFER`) from persisted [transactions] with [userOverrides] applied, matching
     * [buildSummaryFromPersistedRows] without recomputing accounts, reminders, or monthly totals.
     */
    open fun buildSettledActivityFromPersistedRows(
        transactions: List<FinancialTransaction>,
        userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
    ): List<FinancialTransaction> {
        if (transactions.isEmpty()) return emptyList()
        val (rowTimeOrder, _) = inspectRowTimeOrderAndMax(transactions)
        val overriddenRows = applyUserOverrides(transactions, userOverrides)
        val descendingVisibleRows = collectVisibleRowsDescending(overriddenRows, rowTimeOrder)
        return descendingVisibleRows.filter { row ->
            when (row.state) {
                FinancialTransactionState.POSTED_EXPENSE,
                FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                FinancialTransactionState.INTERNAL_TRANSFER,
                -> true
                FinancialTransactionState.MANDATE_REGISTRATION,
                FinancialTransactionState.UPCOMING_MANDATE,
                -> false
            }
        }
    }

    /**
     * Computes live active-cycle `(cycleTotalSpendPaise, cycleUpiSpendPaise)` for a single credit card
     * account from [rows] (already having [UserTransactionOverride] applied) using
     * [CreditCardCycleCalculator.activeCycleWindow].
     */
    fun computeCreditCardCycleSpend(
        rows: List<FinancialTransaction>,
        accountId: String,
        billingCycleDay: Int?,
        referenceTimeEpochMillis: Long,
    ): Pair<Long, Long> {
        val normalizedCycleDay =
            billingCycleDay?.takeIf {
                it in FinancialAccountRef.MIN_BILLING_CYCLE_DAY..FinancialAccountRef.MAX_BILLING_CYCLE_DAY
            }
        val cycleWindow =
            CreditCardCycleCalculator.activeCycleWindow(
                referenceTimeEpochMillis = referenceTimeEpochMillis,
                billingCycleDay = normalizedCycleDay,
            )
        var cycleTotalSpendPaise = 0L
        var cycleUpiSpendPaise = 0L
        for (row in rows) {
            if (row.accountId != accountId) continue
            if (row.direction != TransactionDirection.DEBIT || !row.isInr) continue
            if (row.occurredAtEpochMillis !in cycleWindow.startInclusiveMillis until cycleWindow.endExclusiveMillis) {
                continue
            }
            if (row.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND) {
                cycleUpiSpendPaise += row.amountPaise
                cycleTotalSpendPaise += row.amountPaise
            } else if (row.accountKind.isCreditCard && row.state == FinancialTransactionState.POSTED_EXPENSE) {
                cycleTotalSpendPaise += row.amountPaise
            }
        }
        return cycleTotalSpendPaise to cycleUpiSpendPaise
    }

    /**
     * Recomputes surviving [FinancialAccountRef] snapshots strictly from persisted [transactions]
     * while preserving user-configured card settings (`totalCreditLimitPaise`, `billingCycleDay`)
     * from [persistedAccounts] and applying [userOverrides].
     *
     * Intentionally skips [mergePersistedAccounts] so pruned transactions cannot retain stale
     * anchors or cycle spend via `maxOf`.
     */
    open fun recomputeAccountsFromPersistedRows(
        transactions: List<FinancialTransaction>,
        persistedAccounts: List<FinancialAccountRef> = emptyList(),
        userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeEpochMillis: Long? = null,
    ): List<FinancialAccountRef> {
        if (transactions.isEmpty()) return emptyList()
        val (_, maxOccurredAt) = inspectRowTimeOrderAndMax(transactions)
        val effectiveReferenceTime = referenceTimeEpochMillis ?: maxOccurredAt
        val targetReferenceTime =
            if (effectiveReferenceTime > 0L) {
                effectiveReferenceTime
            } else {
                System.currentTimeMillis()
            }
        val expiryAppliedRows = applyMandateExpiry(transactions, effectiveReferenceTime)
        val overriddenRows = applyUserOverrides(expiryAppliedRows, userOverrides)
        val persistedAccountsById = persistedAccounts.associateBy { it.accountId }
        return deriveAccountSnapshots(
            rows = overriddenRows,
            referenceTimeEpochMillis = targetReferenceTime,
            persistedAccountsById = persistedAccountsById,
        )
    }

    private fun applyMandateExpiry(
        rows: List<FinancialTransaction>,
        effectiveReferenceTime: Long,
    ): List<FinancialTransaction> {
        return rows.map { row ->
            if (row.state != FinancialTransactionState.UPCOMING_MANDATE) {
                return@map row
            }
            val anchorTime = row.scheduledDebitEpochMillis ?: row.occurredAtEpochMillis
            when {
                row.mandateStatus == MandateLifecycleStatus.OPEN &&
                    effectiveReferenceTime > anchorTime + FORTY_EIGHT_HOURS_MS ->
                    row.copy(mandateStatus = MandateLifecycleStatus.EXPIRED)
                row.mandateStatus == MandateLifecycleStatus.EXPIRED &&
                    effectiveReferenceTime <= anchorTime + FORTY_EIGHT_HOURS_MS ->
                    row.copy(mandateStatus = MandateLifecycleStatus.OPEN)
                else -> row
            }
        }
    }

    @Suppress("CyclomaticComplexMethod")
    internal fun applyUserOverrides(
        rows: List<FinancialTransaction>,
        userOverrides: Map<String, UserTransactionOverride>,
    ): List<FinancialTransaction> {
        if (userOverrides.isEmpty() && rows.none { it.parsedAmountPaise != null }) return rows
        val unlinkedPairedSourceSmsIds = HashSet<String>()
        for (row in rows) {
            val override = userOverrides[row.id] ?: continue
            val newState = override.overriddenState ?: row.state
            if (shouldUnlinkBankSelfTransfer(row, newState)) {
                unlinkedPairedSourceSmsIds.add(row.sourceSmsId)
                row.pairedSourceSmsId?.let(unlinkedPairedSourceSmsIds::add)
            }
        }
        return rows.map { row ->
            val override = userOverrides[row.id]
            if (override == null) {
                val priorParsed = row.parsedAmountPaise
                val restored =
                    if (priorParsed != null) {
                        row.copy(amountPaise = priorParsed, parsedAmountPaise = null)
                    } else {
                        row
                    }
                return@map BankSelfTransferRules.restoreUnlinkedCounterpartIfNeeded(restored, unlinkedPairedSourceSmsIds)
            }
            val newMerchantRaw = override.overriddenMerchantName?.takeIf { it.isNotBlank() }
            val newState = override.overriddenState ?: row.state
            val unlinkPair = shouldUnlinkBankSelfTransfer(row, newState)
            val updatedDirection =
                when (newState) {
                    FinancialTransactionState.POSTED_EXPENSE ->
                        if (row.direction == TransactionDirection.CREDIT) TransactionDirection.CREDIT else TransactionDirection.DEBIT
                    FinancialTransactionState.CREDIT_CARD_UPI_SPEND -> TransactionDirection.DEBIT
                    FinancialTransactionState.INTERNAL_TRANSFER ->
                        if (row.direction == TransactionDirection.CREDIT) TransactionDirection.CREDIT else TransactionDirection.NEUTRAL
                    FinancialTransactionState.UPCOMING_MANDATE,
                    FinancialTransactionState.MANDATE_REGISTRATION,
                    -> TransactionDirection.NOTICE
                }
            val updatedMandateStatus =
                when {
                    newState == FinancialTransactionState.UPCOMING_MANDATE &&
                        row.mandateStatus == MandateLifecycleStatus.NONE -> MandateLifecycleStatus.OPEN
                    newState != FinancialTransactionState.UPCOMING_MANDATE -> MandateLifecycleStatus.NONE
                    else -> row.mandateStatus
                }
            val baseParsedAmount = row.parsedAmountPaise ?: row.amountPaise
            val validAmountOverride = override.overriddenAmountPaise?.takeIf { it > 0L }
            val updatedAmountPaise = validAmountOverride ?: baseParsedAmount
            val updatedParsedAmountPaise =
                if (validAmountOverride != null && validAmountOverride != baseParsedAmount) {
                    baseParsedAmount
                } else {
                    null
                }
            row.copy(
                state = newState,
                direction = updatedDirection,
                mandateStatus = updatedMandateStatus,
                pairedSourceSmsId = if (unlinkPair) null else row.pairedSourceSmsId,
                counterpartyAccountId = if (unlinkPair) null else row.counterpartyAccountId,
                counterpartyLast4 = if (unlinkPair) null else row.counterpartyLast4,
                merchantDisplayName = newMerchantRaw ?: row.merchantDisplayName,
                merchantNormalized =
                    if (newMerchantRaw != null) {
                        MerchantNormalizer.normalize(newMerchantRaw)
                    } else {
                        row.merchantNormalized
                    },
                amountPaise = updatedAmountPaise,
                parsedAmountPaise = updatedParsedAmountPaise,
                userOverridden = true,
            )
        }
    }

    fun shouldUnlinkBankSelfTransfer(
        row: FinancialTransaction,
        newState: FinancialTransactionState,
    ): Boolean =
        row.state == FinancialTransactionState.INTERNAL_TRANSFER &&
            newState != FinancialTransactionState.INTERNAL_TRANSFER &&
            row.accountKind == AccountKind.BANK_ACCOUNT &&
            row.pairedSourceSmsId != null

    private fun findMatchingOpenMandateIndex(
        rows: List<FinancialTransaction>,
        openMandateIndicesByKey: Map<OpenMandateKey, List<Int>>,
        settledDebit: FinancialTransaction,
    ): Int {
        val candidateIndices =
            openMandateIndicesByKey[OpenMandateKey(settledDebit.last4, settledDebit.amountPaise)]
                ?: return -1
        var bestIdx = -1
        var bestTimeDelta = Long.MAX_VALUE

        for (idx in candidateIndices) {
            val candidate = rows[idx]
            if (!MerchantNormalizer.areNormalizedEquivalent(candidate.merchantNormalized, settledDebit.merchantNormalized)) {
                continue
            }

            val scheduledTime = candidate.scheduledDebitEpochMillis ?: candidate.occurredAtEpochMillis
            val deltaFromScheduled = abs(settledDebit.occurredAtEpochMillis - scheduledTime)
            val deltaFromNotice = settledDebit.occurredAtEpochMillis - candidate.occurredAtEpochMillis

            val withinScheduledWindow = deltaFromScheduled <= FORTY_EIGHT_HOURS_MS
            val withinNoticeWindow = deltaFromNotice in 0L..FORTY_EIGHT_HOURS_MS
            if ((withinScheduledWindow || withinNoticeWindow) && deltaFromScheduled < bestTimeDelta) {
                bestTimeDelta = deltaFromScheduled
                bestIdx = idx
            }
        }
        return bestIdx
    }

    private fun mergeDuplicateDebit(
        existing: FinancialTransaction,
        incoming: FinancialTransaction,
    ): FinancialTransaction {
        val preferIncomingBalance = incoming.reportedBalanceAfterPaise != null
        val resolvedLast4 =
            when {
                preferIncomingBalance && incoming.last4 != IndianFinancialSmsExtractor.UNKNOWN_LAST4 -> incoming.last4
                existing.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4 -> incoming.last4
                else -> existing.last4
            }
        return existing.copy(
            pairedSourceSmsId = existing.pairedSourceSmsId ?: incoming.sourceSmsId,
            institution = if (preferIncomingBalance) incoming.institution else existing.institution,
            accountId = if (preferIncomingBalance) incoming.accountId else existing.accountId,
            accountKind = if (preferIncomingBalance) incoming.accountKind else existing.accountKind,
            last4 = resolvedLast4,
            reportedBalanceAfterPaise = incoming.reportedBalanceAfterPaise ?: existing.reportedBalanceAfterPaise,
            availableLimitAfterPaise = incoming.availableLimitAfterPaise ?: existing.availableLimitAfterPaise,
            totalLimitAfterPaise = incoming.totalLimitAfterPaise ?: existing.totalLimitAfterPaise,
            occurredAtEpochMillis = maxOf(existing.occurredAtEpochMillis, incoming.occurredAtEpochMillis),
        )
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList")
    private fun buildMonthlySummary(
        rows: List<FinancialTransaction>,
        referenceTimeEpochMillis: Long,
        monthLabelOverride: String?,
        rowTimeOrder: RowTimeOrder,
        persistedAccounts: List<FinancialAccountRef>? = null,
        persistedReminders: List<SmartReminderItem>? = null,
        mergePersistedAccountsState: Boolean = true,
    ): MonthlyPassbookSummary {
        // Hide secondary paired card-receipt row from visible list so a paired RRN transfer shows once
        val descendingVisibleRows = collectVisibleRowsDescending(rows, rowTimeOrder)

        val targetReferenceTime =
            if (referenceTimeEpochMillis > 0L) {
                referenceTimeEpochMillis
            } else {
                System.currentTimeMillis()
            }
        val referenceYearMonth = SmsDateFormatter.yearMonthOf(targetReferenceTime)
        val targetYearMonth =
            monthLabelOverride?.let(SmsDateFormatter::parseMonthYearOrNull)
                ?: referenceYearMonth
        val isCurrentReferenceMonth = targetYearMonth == referenceYearMonth
        val (monthStartInclusive, nextMonthStartExclusive) = SmsDateFormatter.monthEpochBounds(targetYearMonth)

        val summaryAcc = SummaryPassAccumulator()
        for (row in descendingVisibleRows) {
            val inTargetMonth = row.occurredAtEpochMillis in monthStartInclusive until nextMonthStartExclusive
            val scheduledInTargetMonth =
                (row.scheduledDebitEpochMillis ?: row.occurredAtEpochMillis) in
                    monthStartInclusive until nextMonthStartExclusive
            val mandateInTargetMonth = scheduledInTargetMonth || (isCurrentReferenceMonth && inTargetMonth)
            summaryAcc.recordRow(row, inTargetMonth, mandateInTargetMonth, ::toSmartReminderItem)
        }

        summaryAcc.openUpcomingMandates.sortBy { it.scheduledDebitEpochMillis ?: it.occurredAtEpochMillis }
        summaryAcc.derivedReminders.sortBy { it.dueAtEpochMillis }

        val persistedAccountsById = persistedAccounts?.associateBy { it.accountId }.orEmpty()
        val derivedAccounts =
            deriveAccountSnapshots(
                rows = rows,
                referenceTimeEpochMillis = targetReferenceTime,
                persistedAccountsById = persistedAccountsById,
            )
        val accounts =
            if (mergePersistedAccountsState) {
                mergePersistedAccounts(derivedAccounts, persistedAccounts)
            } else {
                derivedAccounts
            }
        val reminders =
            if (summaryAcc.derivedReminders.isEmpty() && !persistedReminders.isNullOrEmpty()) {
                persistedReminders.sortedBy { it.dueAtEpochMillis }
            } else {
                summaryAcc.derivedReminders
            }
        val chartBuckets =
            buildSpendChartBuckets(
                autoPayPaise = summaryAcc.autoPayPaise,
                ruPayUpiPaise = summaryAcc.ruPayUpiPaise,
                directBankAndWalletPaise = summaryAcc.directBankAndWalletPaise,
                totalSpendPaise = summaryAcc.netSpendPaise,
            )

        val monthLabel = monthLabelOverride ?: SmsDateFormatter.formatMonthYear(targetReferenceTime)

        return MonthlyPassbookSummary(
            monthLabel = monthLabel,
            netSpendPaise = summaryAcc.netSpendPaise,
            settledExpenseCount = summaryAcc.settledExpenseCount,
            excludedInternalTransferPaise = summaryAcc.excludedInternalTransfersPaise,
            excludedMandateCapPaise = summaryAcc.excludedMandateCapsPaise,
            accounts = accounts,
            openUpcomingMandates = summaryAcc.openUpcomingMandates,
            expiredMandates = summaryAcc.expiredMandates,
            mandateRegistrations = summaryAcc.mandateRegistrations,
            settledActivity = summaryAcc.settledActivity,
            allTransactions = descendingVisibleRows,
            syncedReminders = reminders,
            spendChartBuckets = chartBuckets,
            foreignCurrencySpendByCode = summaryAcc.sortedForeignCurrencySpend(),
        )
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    private fun deriveAccountSnapshots(
        rows: List<FinancialTransaction>,
        referenceTimeEpochMillis: Long,
        persistedAccountsById: Map<String, FinancialAccountRef> = emptyMap(),
    ): List<FinancialAccountRef> {
        val accumulatorsByAccount = LinkedHashMap<String, AccountSnapshotAccumulator>()
        val cycleWindowCache = HashMap<Int?, BillingCycleWindow>()

        fun cycleWindowFor(billingCycleDay: Int?): BillingCycleWindow =
            cycleWindowCache.getOrPut(billingCycleDay) {
                CreditCardCycleCalculator.activeCycleWindow(
                    referenceTimeEpochMillis = referenceTimeEpochMillis,
                    billingCycleDay = billingCycleDay,
                )
            }

        for (row in rows) {
            val acc =
                accumulatorsByAccount.getOrPut(row.accountId) {
                    AccountSnapshotAccumulator(latest = row)
                }
            if (row.occurredAtEpochMillis >= acc.latest.occurredAtEpochMillis) {
                acc.latest = row
            }
            if (row.isInr) {
                if (row.reportedBalanceAfterPaise != null &&
                    (
                        acc.latestWithBalance == null ||
                            row.occurredAtEpochMillis >= acc.latestWithBalance!!.occurredAtEpochMillis
                    )
                ) {
                    acc.latestWithBalance = row
                }
                if (row.availableLimitAfterPaise != null &&
                    (
                        acc.latestWithLimit == null ||
                            row.occurredAtEpochMillis >= acc.latestWithLimit!!.occurredAtEpochMillis
                    )
                ) {
                    acc.latestWithLimit = row
                }
                if (row.totalLimitAfterPaise != null &&
                    (
                        acc.latestWithTotalLimit == null ||
                            row.occurredAtEpochMillis >= acc.latestWithTotalLimit!!.occurredAtEpochMillis
                    )
                ) {
                    acc.latestWithTotalLimit = row
                }
            }
            if (row.direction == TransactionDirection.DEBIT && row.isInr) {
                val billingCycleDay =
                    persistedAccountsById[row.accountId]
                        ?.billingCycleDay
                        ?.takeIf {
                            it in FinancialAccountRef.MIN_BILLING_CYCLE_DAY..FinancialAccountRef.MAX_BILLING_CYCLE_DAY
                        }
                val cycleWindow = cycleWindowFor(billingCycleDay)
                val inActiveCycle =
                    row.occurredAtEpochMillis in cycleWindow.startInclusiveMillis until cycleWindow.endExclusiveMillis
                if (inActiveCycle) {
                    if (row.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND) {
                        acc.upiSpendPaise += row.amountPaise
                        acc.cycleTotalSpendPaise += row.amountPaise
                    } else if (row.accountKind.isCreditCard && row.state == FinancialTransactionState.POSTED_EXPENSE) {
                        acc.cycleTotalSpendPaise += row.amountPaise
                    }
                }
            }
        }

        val refs = ArrayList<FinancialAccountRef>(accumulatorsByAccount.size)
        for ((accountId, acc) in accumulatorsByAccount) {
            val latest = acc.latest
            val latestWithBalance = acc.latestWithBalance
            val latestWithLimit = acc.latestWithLimit
            val anchorTxn =
                when {
                    latest.accountKind.isCreditCard -> latestWithLimit ?: latest
                    else -> latestWithBalance ?: latest
                }
            val persisted = persistedAccountsById[accountId]
            val persistedTotalCreditLimitPaise = persisted?.totalCreditLimitPaise?.takeIf { it > 0L }
            val persistedBillingCycleDay =
                persisted?.billingCycleDay?.takeIf {
                    it in FinancialAccountRef.MIN_BILLING_CYCLE_DAY..FinancialAccountRef.MAX_BILLING_CYCLE_DAY
                }

            refs.add(
                FinancialAccountRef(
                    accountId = accountId,
                    institution = latest.institution,
                    displayName = formatAccountDisplayName(latest.institution, latest.last4),
                    accountKind = latest.accountKind,
                    last4 = latest.last4,
                    reportedBalancePaise = latestWithBalance?.reportedBalanceAfterPaise,
                    availableCreditLimitPaise = latestWithLimit?.availableLimitAfterPaise,
                    cycleUpiSpendPaise = acc.upiSpendPaise,
                    lastSmsTimestampMillis = anchorTxn.occurredAtEpochMillis,
                    lastSmsId = anchorTxn.sourceSmsId,
                    totalCreditLimitPaise = persistedTotalCreditLimitPaise ?: acc.latestWithTotalLimit?.totalLimitAfterPaise,
                    cycleTotalSpendPaise = acc.cycleTotalSpendPaise,
                    billingCycleDay = persistedBillingCycleDay,
                ),
            )
        }

        return sortAccountRefs(refs)
    }

    private fun applyLiveCreditCardCycleSpend(
        accounts: List<FinancialAccountRef>,
        activeCycleTransactions: List<FinancialTransaction>,
        referenceTimeEpochMillis: Long,
    ): List<FinancialAccountRef> {
        if (accounts.none { it.accountKind.isCreditCard }) return accounts
        val cycleWindowCache = HashMap<Int?, BillingCycleWindow>()
        val billingCycleDayByAccountId = HashMap<String, Int?>()
        for (account in accounts) {
            if (account.accountKind.isCreditCard) {
                billingCycleDayByAccountId[account.accountId] =
                    account.billingCycleDay?.takeIf {
                        it in FinancialAccountRef.MIN_BILLING_CYCLE_DAY..FinancialAccountRef.MAX_BILLING_CYCLE_DAY
                    }
            }
        }
        val totalSpendByAccountId = HashMap<String, Long>()
        val upiSpendByAccountId = HashMap<String, Long>()
        for (row in activeCycleTransactions) {
            if (row.accountId !in billingCycleDayByAccountId) continue
            if (row.direction != TransactionDirection.DEBIT || !row.isInr) continue
            val billingCycleDay = billingCycleDayByAccountId[row.accountId]
            val cycleWindow =
                cycleWindowCache.getOrPut(billingCycleDay) {
                    CreditCardCycleCalculator.activeCycleWindow(
                        referenceTimeEpochMillis = referenceTimeEpochMillis,
                        billingCycleDay = billingCycleDay,
                    )
                }
            if (row.occurredAtEpochMillis !in cycleWindow.startInclusiveMillis until cycleWindow.endExclusiveMillis) {
                continue
            }
            if (row.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND) {
                upiSpendByAccountId[row.accountId] = (upiSpendByAccountId[row.accountId] ?: 0L) + row.amountPaise
                totalSpendByAccountId[row.accountId] = (totalSpendByAccountId[row.accountId] ?: 0L) + row.amountPaise
            } else if (row.accountKind.isCreditCard && row.state == FinancialTransactionState.POSTED_EXPENSE) {
                totalSpendByAccountId[row.accountId] = (totalSpendByAccountId[row.accountId] ?: 0L) + row.amountPaise
            }
        }
        return accounts.map { account ->
            if (!account.accountKind.isCreditCard) {
                account
            } else {
                val liveTotal = totalSpendByAccountId[account.accountId] ?: 0L
                val liveUpi = upiSpendByAccountId[account.accountId] ?: 0L
                if (account.cycleTotalSpendPaise == liveTotal && account.cycleUpiSpendPaise == liveUpi) {
                    account
                } else {
                    account.copy(
                        cycleTotalSpendPaise = liveTotal,
                        cycleUpiSpendPaise = liveUpi,
                    )
                }
            }
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun mergePersistedAccounts(
        derivedAccounts: List<FinancialAccountRef>,
        persistedAccounts: List<FinancialAccountRef>?,
    ): List<FinancialAccountRef> {
        if (persistedAccounts.isNullOrEmpty()) return derivedAccounts
        if (derivedAccounts.isEmpty()) return sortAccountRefs(persistedAccounts)
        val persistedById = persistedAccounts.associateBy { it.accountId }
        val merged =
            derivedAccounts
                .map { derived ->
                    val persisted = persistedById[derived.accountId] ?: return@map derived
                    val usePersistedAnchor =
                        persisted.lastSmsTimestampMillis >= derived.lastSmsTimestampMillis &&
                            (
                                persisted.availableCreditLimitPaise != derived.availableCreditLimitPaise ||
                                    persisted.reportedBalancePaise != derived.reportedBalancePaise
                            )
                    derived.copy(
                        reportedBalancePaise =
                            if (usePersistedAnchor) {
                                persisted.reportedBalancePaise ?: derived.reportedBalancePaise
                            } else {
                                derived.reportedBalancePaise ?: persisted.reportedBalancePaise
                            },
                        availableCreditLimitPaise =
                            if (usePersistedAnchor) {
                                persisted.availableCreditLimitPaise ?: derived.availableCreditLimitPaise
                            } else {
                                derived.availableCreditLimitPaise ?: persisted.availableCreditLimitPaise
                            },
                        cycleUpiSpendPaise = derived.cycleUpiSpendPaise,
                        lastSmsTimestampMillis =
                            if (usePersistedAnchor) {
                                persisted.lastSmsTimestampMillis
                            } else {
                                derived.lastSmsTimestampMillis
                            },
                        lastSmsId =
                            if (usePersistedAnchor) {
                                persisted.lastSmsId
                            } else {
                                derived.lastSmsId
                            },
                        totalCreditLimitPaise = persisted.totalCreditLimitPaise ?: derived.totalCreditLimitPaise,
                        cycleTotalSpendPaise = derived.cycleTotalSpendPaise,
                        billingCycleDay = persisted.billingCycleDay ?: derived.billingCycleDay,
                    )
                }.toMutableList()
        val derivedIds = derivedAccounts.map { it.accountId }.toSet()
        for (persisted in persistedAccounts) {
            if (persisted.accountId !in derivedIds) {
                merged.add(persisted)
            }
        }
        return sortAccountRefs(merged)
    }

    private fun sortAccountRefs(refs: List<FinancialAccountRef>): List<FinancialAccountRef> =
        refs.sortedWith(
            compareBy<FinancialAccountRef> {
                when (it.accountKind) {
                    AccountKind.BANK_ACCOUNT -> 0
                    AccountKind.CREDIT_CARD -> 1
                    AccountKind.RUPAY_CREDIT_CARD -> 2
                    AccountKind.WALLET -> 3
                }
            }.thenBy { it.displayName },
        )

    private fun toSmartReminderItem(txn: FinancialTransaction): SmartReminderItem {
        val reminderState =
            when (txn.mandateStatus) {
                MandateLifecycleStatus.OPEN -> ReminderLifecycleState.ACTIVE
                MandateLifecycleStatus.SUPERSEDED -> ReminderLifecycleState.COMPLETED
                MandateLifecycleStatus.EXPIRED -> ReminderLifecycleState.EXPIRED
                MandateLifecycleStatus.NONE -> ReminderLifecycleState.DISMISSED
            }
        return SmartReminderItem(
            reminderId = "rem_${txn.id}",
            sourceSmsId = txn.sourceSmsId,
            linkedTransactionId = txn.id,
            title = "${txn.merchantDisplayName} AutoPay",
            provider = formatAccountDisplayName(txn.institution, txn.last4),
            amountPaise = txn.amountPaise,
            dueAtEpochMillis = txn.scheduledDebitEpochMillis ?: txn.occurredAtEpochMillis,
            umnOrMandateRef = txn.umnOrMandateRef,
            accountLast4 = txn.last4,
            state = reminderState,
        )
    }

    private fun formatAccountDisplayName(
        institution: String,
        last4: String,
    ): String =
        if (last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4) {
            institution
        } else {
            "$institution ··$last4"
        }

    private fun buildSpendChartBuckets(
        autoPayPaise: Long,
        ruPayUpiPaise: Long,
        directBankAndWalletPaise: Long,
        totalSpendPaise: Long,
    ): List<SpendBreakdownBucket> {
        val denom = totalSpendPaise.coerceAtLeast(1L).toFloat()
        return listOf(
            SpendBreakdownBucket(
                key = "autopay_settled",
                label = "AutoPay Settled",
                amountPaise = autoPayPaise,
                shareFraction = autoPayPaise / denom,
            ),
            SpendBreakdownBucket(
                key = "rupay_credit_upi",
                label = "RuPay Credit UPI",
                amountPaise = ruPayUpiPaise,
                shareFraction = ruPayUpiPaise / denom,
            ),
            SpendBreakdownBucket(
                key = "direct_bank_wallet",
                label = "Direct UPI & Wallet",
                amountPaise = directBankAndWalletPaise,
                shareFraction = directBankAndWalletPaise / denom,
            ),
        )
    }

    companion object {
        const val TWENTY_FOUR_HOURS_MS: Long = 24L * 60L * 60L * 1000L
        const val FORTY_EIGHT_HOURS_MS: Long = 48L * 60L * 60L * 1000L
        const val DEFAULT_UNCAPTURED_SENDER_LIMIT: Int = 25
        const val DEFAULT_UNCAPTURED_SCAN_WINDOW: Int = 500
        private const val EXTRACTION_CACHE_INITIAL_CAP = 64
        private const val MAX_EXTRACTION_CACHE_ENTRIES = 8192
        private val CACHED_NULL_SENTINEL = Any()
    }
}

/**
 * Extracted financial transactions from a delta batch of SMS records, along with the indexed
 * lookup keys needed to fetch only the minimal candidate rows from Room.
 */
data class PassbookDeltaExtraction(
    val extractedTransactions: List<FinancialTransaction>,
    val rrns: Set<String>,
    val cardBillReceiptTimestampsMillis: List<Long>,
    val cardBillReceiptLast4Values: Set<String>,
    val affectedAccountIds: Set<String>,
    val bankSelfTransferTimestampsMillis: List<Long> = emptyList(),
) {
    companion object {
        val EMPTY =
            PassbookDeltaExtraction(
                extractedTransactions = emptyList(),
                rrns = emptySet(),
                cardBillReceiptTimestampsMillis = emptyList(),
                cardBillReceiptLast4Values = emptySet(),
                affectedAccountIds = emptySet(),
                bankSelfTransferTimestampsMillis = emptyList(),
            )
    }
}

/**
 * Minimal delta of derived ledger rows produced by [PassbookLedgerEngine.reconcileIncrementalDelta],
 * ready to be persisted via `OfflinePassbookRepository.persistDerivedLedgerDelta`.
 */
data class PassbookLedgerDelta(
    val upsertedTransactions: List<FinancialTransaction>,
    val upsertedAccounts: List<FinancialAccountRef>,
    val upsertedReminders: List<SmartReminderItem>,
    val deletedTransactionIds: Set<String> = emptySet(),
    val deletedAccountIds: Set<String> = emptySet(),
    val obsoleteReminderLinkedTransactionIds: Set<String> = emptySet(),
) {
    val isEmpty: Boolean
        get() =
            upsertedTransactions.isEmpty() &&
                upsertedAccounts.isEmpty() &&
                upsertedReminders.isEmpty() &&
                deletedTransactionIds.isEmpty() &&
                deletedAccountIds.isEmpty() &&
                obsoleteReminderLinkedTransactionIds.isEmpty()
}

private enum class RowTimeOrder {
    ASCENDING,
    DESCENDING,
    UNSORTED,
}

private data class DuplicateDebitKey(
    val rrn: String,
    val amountPaise: Long,
    val state: FinancialTransactionState,
)

private data class BankTransferRrnKey(
    val rrn: String,
    val amountPaise: Long,
)

private data class BankTransferCounterpartyKey(
    val counterpartyLast4: String,
    val amountPaise: Long,
)

private data class OpenMandateKey(
    val last4: String,
    val amountPaise: Long,
)

private class AccountSnapshotAccumulator(
    var latest: FinancialTransaction,
    var latestWithBalance: FinancialTransaction? = null,
    var latestWithLimit: FinancialTransaction? = null,
    var latestWithTotalLimit: FinancialTransaction? = null,
    var upiSpendPaise: Long = 0L,
    var cycleTotalSpendPaise: Long = 0L,
)

private class LedgerReconciliationIndex(
    private val windowMs: Long,
) {
    private val debitIndexByKey = HashMap<DuplicateDebitKey, Int>()
    private val bankTransferIndexByRrn = HashMap<BankTransferRrnKey, Int>()
    private val bankTransferIndexByCounterparty = HashMap<BankTransferCounterpartyKey, Int>()
    private val unpairedBankDebitsByRrn = HashMap<BankTransferRrnKey, MutableList<Int>>()
    private val unpairedBankCreditsByRrn = HashMap<BankTransferRrnKey, MutableList<Int>>()
    private val unpairedBankDebitsByAmount = HashMap<Long, MutableList<Int>>()
    private val unpairedBankCreditsByAmount = HashMap<Long, MutableList<Int>>()
    val openMandateIndicesByKey = HashMap<OpenMandateKey, MutableList<Int>>()

    fun findDuplicateDebitIndex(extracted: FinancialTransaction): Int? {
        val rrn = extracted.rrn ?: return null
        if (extracted.direction != TransactionDirection.DEBIT) return null
        return debitIndexByKey[DuplicateDebitKey(rrn, extracted.amountPaise, extracted.state)]
    }

    fun isAutoPaySettlementCandidate(row: FinancialTransaction): Boolean {
        val rrn = row.rrn ?: return false
        return row.state == FinancialTransactionState.POSTED_EXPENSE &&
            row.direction == TransactionDirection.DEBIT &&
            isTwelveAsciiDigits(rrn)
    }

    fun findPairedBankTransferIndex(
        rows: List<FinancialTransaction>,
        receipt: FinancialTransaction,
    ): Int {
        val rrnMatchIdx =
            receipt.rrn?.let { rrn ->
                bankTransferIndexByRrn[BankTransferRrnKey(rrn, receipt.amountPaise)]
            } ?: -1
        val counterpartyCandidateIdx =
            bankTransferIndexByCounterparty[BankTransferCounterpartyKey(receipt.last4, receipt.amountPaise)]
        val counterpartyMatchIdx =
            if (counterpartyCandidateIdx != null &&
                abs(receipt.occurredAtEpochMillis - rows[counterpartyCandidateIdx].occurredAtEpochMillis) <= windowMs
            ) {
                counterpartyCandidateIdx
            } else {
                -1
            }
        return maxOf(rrnMatchIdx, counterpartyMatchIdx)
    }

    fun pairCardBillReceipt(
        rows: MutableList<FinancialTransaction>,
        pairedBankDebitIdx: Int,
        receipt: FinancialTransaction,
    ) {
        val bankDebit = rows[pairedBankDebitIdx]
        val updatedBankDebit =
            bankDebit.copy(
                pairedSourceSmsId = receipt.sourceSmsId,
                counterpartyAccountId = receipt.accountId,
                counterpartyLast4 = receipt.last4,
                availableLimitAfterPaise = receipt.availableLimitAfterPaise ?: bankDebit.availableLimitAfterPaise,
            )
        rows[pairedBankDebitIdx] = updatedBankDebit
        if (updatedBankDebit.counterpartyLast4 != bankDebit.counterpartyLast4) {
            val cpKey = BankTransferCounterpartyKey(updatedBankDebit.counterpartyLast4!!, updatedBankDebit.amountPaise)
            val prevIdx = bankTransferIndexByCounterparty[cpKey]
            if (prevIdx == null || pairedBankDebitIdx > prevIdx) {
                bankTransferIndexByCounterparty[cpKey] = pairedBankDebitIdx
            }
        }
        rows.add(receipt.copy(pairedSourceSmsId = bankDebit.sourceSmsId))
    }

    fun supersedeMatchedMandate(
        rows: MutableList<FinancialTransaction>,
        candidateNoticeIdx: Int,
        extracted: FinancialTransaction,
    ) {
        val matchedNotice = rows[candidateNoticeIdx]
        val settledTxn =
            extracted.copy(
                matchedMandateId = matchedNotice.id,
                umnOrMandateRef = extracted.umnOrMandateRef ?: matchedNotice.umnOrMandateRef,
                paymentRail = PaymentRail.UPI_AUTOPAY,
            )
        rows[candidateNoticeIdx] =
            matchedNotice.copy(
                mandateStatus = MandateLifecycleStatus.SUPERSEDED,
                supersededByTransactionId = settledTxn.id,
            )
        val mandateKey = OpenMandateKey(matchedNotice.last4, matchedNotice.amountPaise)
        openMandateIndicesByKey[mandateKey]?.let { bucket ->
            bucket.remove(candidateNoticeIdx)
            if (bucket.isEmpty()) {
                openMandateIndicesByKey.remove(mandateKey)
            }
        }
        val settledIdx = rows.size
        rows.add(settledTxn)
        debitIndexByKey.putIfAbsent(
            DuplicateDebitKey(settledTxn.rrn!!, settledTxn.amountPaise, settledTxn.state),
            settledIdx,
        )
    }

    fun findBankSelfTransferPartnerIndex(
        rows: List<FinancialTransaction>,
        incoming: FinancialTransaction,
    ): Int {
        if (!BankSelfTransferRules.isCandidate(incoming)) return -1
        val incomingIsDebit = incoming.direction == TransactionDirection.DEBIT
        val oppositeByAmount = if (incomingIsDebit) unpairedBankCreditsByAmount else unpairedBankDebitsByAmount
        if (oppositeByAmount.isEmpty()) return -1

        val incomingRrn = incoming.rrn?.takeIf(::isTwelveAsciiDigits)
        if (incomingRrn != null) {
            val oppositeByRrn = if (incomingIsDebit) unpairedBankCreditsByRrn else unpairedBankDebitsByRrn
            val rrnMatch =
                BankSelfTransferRules.findClosestCandidate(
                    rows = rows,
                    candidateIndices = oppositeByRrn[BankTransferRrnKey(incomingRrn, incoming.amountPaise)],
                    incoming = incoming,
                    incomingRrn = incomingRrn,
                    requireKnownWindowFallback = false,
                )
            if (rrnMatch >= 0) return rrnMatch
        }

        if (!BankSelfTransferRules.isKnownUserBankAccount(incoming)) return -1
        return BankSelfTransferRules.findClosestCandidate(
            rows = rows,
            candidateIndices = oppositeByAmount[incoming.amountPaise],
            incoming = incoming,
            incomingRrn = incomingRrn,
            requireKnownWindowFallback = true,
        )
    }

    fun pairBankSelfTransfer(
        rows: MutableList<FinancialTransaction>,
        partnerIdx: Int,
        incoming: FinancialTransaction,
    ) {
        val partner = rows[partnerIdx]
        removeUnpairedBankTransferCandidate(partner, partnerIdx)

        val partnerIsDebit = partner.direction == TransactionDirection.DEBIT
        val debitLeg = if (partnerIsDebit) partner else incoming
        val creditLeg = if (partnerIsDebit) incoming else partner

        val updatedDebit =
            debitLeg.copy(
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                pairedSourceSmsId = creditLeg.sourceSmsId,
                counterpartyAccountId = creditLeg.accountId,
                counterpartyLast4 = creditLeg.last4,
            )
        val updatedCredit =
            creditLeg.copy(
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.CREDIT,
                pairedSourceSmsId = debitLeg.sourceSmsId,
                counterpartyAccountId = debitLeg.accountId,
                counterpartyLast4 = debitLeg.last4,
            )

        if (partnerIsDebit) {
            rows[partnerIdx] = updatedDebit
            rows.add(updatedCredit)
        } else {
            rows[partnerIdx] = updatedCredit
            val debitIdx = rows.size
            rows.add(updatedDebit)
            updatedDebit.rrn?.let { rrn ->
                debitIndexByKey.putIfAbsent(
                    DuplicateDebitKey(rrn, updatedDebit.amountPaise, FinancialTransactionState.POSTED_EXPENSE),
                    debitIdx,
                )
            }
        }
    }

    private fun removeUnpairedBankTransferCandidate(
        row: FinancialTransaction,
        index: Int,
    ) {
        val isDebit = row.direction == TransactionDirection.DEBIT
        val byRrn = if (isDebit) unpairedBankDebitsByRrn else unpairedBankCreditsByRrn
        val byAmount = if (isDebit) unpairedBankDebitsByAmount else unpairedBankCreditsByAmount
        row.rrn?.takeIf(::isTwelveAsciiDigits)?.let { rrn ->
            BankSelfTransferRules.removeIndexFromBucket(byRrn, BankTransferRrnKey(rrn, row.amountPaise), index)
        }
        BankSelfTransferRules.removeIndexFromBucket(byAmount, row.amountPaise, index)
    }

    fun registerNewRow(
        row: FinancialTransaction,
        index: Int,
    ) {
        if (row.rrn != null && row.direction == TransactionDirection.DEBIT) {
            debitIndexByKey.putIfAbsent(DuplicateDebitKey(row.rrn!!, row.amountPaise, row.state), index)
        }
        if (row.state == FinancialTransactionState.INTERNAL_TRANSFER && row.accountKind == AccountKind.BANK_ACCOUNT) {
            row.rrn?.let { rrn -> bankTransferIndexByRrn[BankTransferRrnKey(rrn, row.amountPaise)] = index }
            row.counterpartyLast4?.let { cpLast4 ->
                bankTransferIndexByCounterparty[BankTransferCounterpartyKey(cpLast4, row.amountPaise)] = index
            }
        }
        if (BankSelfTransferRules.isCandidate(row)) {
            val byRrn =
                if (row.direction == TransactionDirection.DEBIT) {
                    unpairedBankDebitsByRrn
                } else {
                    unpairedBankCreditsByRrn
                }
            val byAmount =
                if (row.direction == TransactionDirection.DEBIT) {
                    unpairedBankDebitsByAmount
                } else {
                    unpairedBankCreditsByAmount
                }
            row.rrn?.takeIf(::isTwelveAsciiDigits)?.let { rrn ->
                byRrn
                    .getOrPut(BankTransferRrnKey(rrn, row.amountPaise)) { mutableListOf() }
                    .add(index)
            }
            byAmount
                .getOrPut(row.amountPaise) { mutableListOf() }
                .add(index)
        }
        if (row.state == FinancialTransactionState.UPCOMING_MANDATE && row.mandateStatus == MandateLifecycleStatus.OPEN) {
            openMandateIndicesByKey
                .getOrPut(OpenMandateKey(row.last4, row.amountPaise)) { mutableListOf() }
                .add(index)
        }
    }

    fun expireRemainingOpenMandates(
        rows: MutableList<FinancialTransaction>,
        effectiveReferenceTime: Long,
    ) {
        for (bucket in openMandateIndicesByKey.values) {
            for (idx in bucket) {
                val row = rows[idx]
                val anchorTime = row.scheduledDebitEpochMillis ?: row.occurredAtEpochMillis
                if (effectiveReferenceTime > anchorTime + windowMs) {
                    rows[idx] = row.copy(mandateStatus = MandateLifecycleStatus.EXPIRED)
                }
            }
        }
    }
}

private class SummaryPassAccumulator {
    var netSpendPaise: Long = 0L
    var settledExpenseCount: Int = 0
    var excludedInternalTransfersPaise: Long = 0L
    var excludedMandateCapsPaise: Long = 0L
    var autoPayPaise: Long = 0L
    var directBankAndWalletPaise: Long = 0L
    var ruPayUpiPaise: Long = 0L
    private val foreignCurrencySpendTotals: MutableMap<String, Long> = LinkedHashMap()
    val expiredMandates: MutableList<FinancialTransaction> = mutableListOf()
    val openUpcomingMandates: MutableList<FinancialTransaction> = mutableListOf()
    val mandateRegistrations: MutableList<FinancialTransaction> = mutableListOf()
    val settledActivity: MutableList<FinancialTransaction> = mutableListOf()
    val derivedReminders: MutableList<SmartReminderItem> = mutableListOf()

    fun sortedForeignCurrencySpend(): Map<String, Long> =
        if (foreignCurrencySpendTotals.isEmpty()) {
            emptyMap()
        } else {
            foreignCurrencySpendTotals.entries
                .sortedBy { it.key }
                .associate { it.key to it.value }
        }

    fun recordRow(
        row: FinancialTransaction,
        inTargetMonth: Boolean,
        mandateInTargetMonth: Boolean,
        reminderMapper: (FinancialTransaction) -> SmartReminderItem,
    ) {
        if (inTargetMonth && row.countsTowardMonthlySpend) {
            recordMonthlySpend(row)
        }
        recordStateRow(row, inTargetMonth, mandateInTargetMonth)
        if (shouldCreateReminder(row)) {
            derivedReminders.add(reminderMapper(row))
        }
    }

    private fun recordMonthlySpend(row: FinancialTransaction) {
        if (!row.isInr) {
            val code = row.currencyCode.uppercase(java.util.Locale.ENGLISH)
            foreignCurrencySpendTotals[code] = (foreignCurrencySpendTotals[code] ?: 0L) + row.amountPaise
            return
        }
        netSpendPaise += row.amountPaise
        settledExpenseCount++
        when (row.state) {
            FinancialTransactionState.POSTED_EXPENSE ->
                if (row.isAutoPayMatched) {
                    autoPayPaise += row.amountPaise
                } else {
                    directBankAndWalletPaise += row.amountPaise
                }
            FinancialTransactionState.CREDIT_CARD_UPI_SPEND -> ruPayUpiPaise += row.amountPaise
            else -> Unit
        }
    }

    private fun recordStateRow(
        row: FinancialTransaction,
        inTargetMonth: Boolean,
        mandateInTargetMonth: Boolean,
    ) {
        when (row.state) {
            FinancialTransactionState.POSTED_EXPENSE,
            FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
            -> settledActivity.add(row)
            FinancialTransactionState.INTERNAL_TRANSFER -> {
                settledActivity.add(row)
                if (inTargetMonth && row.isInr) excludedInternalTransfersPaise += row.amountPaise
            }
            FinancialTransactionState.MANDATE_REGISTRATION -> {
                mandateRegistrations.add(row)
                if (inTargetMonth && row.isInr) excludedMandateCapsPaise += row.maxMandateCapPaise ?: row.amountPaise
            }
            FinancialTransactionState.UPCOMING_MANDATE -> recordUpcomingMandate(row, mandateInTargetMonth)
        }
    }

    private fun recordUpcomingMandate(
        row: FinancialTransaction,
        mandateInTargetMonth: Boolean,
    ) {
        when (row.mandateStatus) {
            MandateLifecycleStatus.OPEN -> if (mandateInTargetMonth) openUpcomingMandates.add(row)
            MandateLifecycleStatus.EXPIRED -> expiredMandates.add(row)
            MandateLifecycleStatus.SUPERSEDED,
            MandateLifecycleStatus.NONE,
            -> Unit
        }
    }

    private fun shouldCreateReminder(row: FinancialTransaction): Boolean = shouldCreateReminderForRow(row)
}

private object BankSelfTransferRules {
    private val RAILS: Set<PaymentRail> =
        setOf(PaymentRail.UPI, PaymentRail.IMPS, PaymentRail.NEFT)

    private val REFUND_OR_REVERSAL_BODY_REGEX =
        Regex("\\b(?:refund|refunded|reversal|reversed|chargeback|cashback\\s+reversal|reimburs\\w*|rev)\\b")

    fun annotateRefundCreditIfNeeded(
        extracted: FinancialTransaction,
        lowerBody: String,
    ): FinancialTransaction {
        val isUnmarkedCredit =
            extracted.state == FinancialTransactionState.POSTED_EXPENSE &&
                extracted.direction == TransactionDirection.CREDIT &&
                extracted.countsTowardMonthlyIncome
        if (!isUnmarkedCredit || !isRefundOrReversalSmsBody(lowerBody)) {
            return extracted
        }
        val refundLabel =
            if (extracted.merchantDisplayName.equals("Merchant", ignoreCase = true) ||
                extracted.merchantDisplayName.isBlank()
            ) {
                "Refund"
            } else {
                "${extracted.merchantDisplayName} Refund"
            }
        return extracted.copy(
            merchantRaw = refundLabel,
            merchantDisplayName = refundLabel,
            merchantNormalized = MerchantNormalizer.normalize(refundLabel),
        )
    }

    fun restoreUnlinkedCounterpartIfNeeded(
        row: FinancialTransaction,
        unlinkedPairedSourceSmsIds: Set<String>,
    ): FinancialTransaction {
        val isPairedBankTransfer =
            row.state == FinancialTransactionState.INTERNAL_TRANSFER &&
                row.accountKind == AccountKind.BANK_ACCOUNT &&
                row.pairedSourceSmsId != null
        if (!isPairedBankTransfer || row.sourceSmsId !in unlinkedPairedSourceSmsIds) {
            return row
        }
        val restoredDirection =
            if (row.direction == TransactionDirection.CREDIT) {
                TransactionDirection.CREDIT
            } else {
                TransactionDirection.DEBIT
            }
        return row.copy(
            state = FinancialTransactionState.POSTED_EXPENSE,
            direction = restoredDirection,
            pairedSourceSmsId = null,
            counterpartyAccountId = null,
            counterpartyLast4 = null,
        )
    }

    fun findClosestCandidate(
        rows: List<FinancialTransaction>,
        candidateIndices: List<Int>?,
        incoming: FinancialTransaction,
        incomingRrn: String?,
        requireKnownWindowFallback: Boolean,
    ): Int {
        if (candidateIndices.isNullOrEmpty()) return -1
        var bestIdx = -1
        var bestDelta = Long.MAX_VALUE
        for (idx in candidateIndices) {
            val candidate = rows[idx]
            if (!isMatchingLeg(candidate, incoming, incomingRrn, requireKnownWindowFallback)) {
                continue
            }
            val delta = abs(incoming.occurredAtEpochMillis - candidate.occurredAtEpochMillis)
            if (requireKnownWindowFallback && delta > PassbookLedgerEngine.TWENTY_FOUR_HOURS_MS) {
                continue
            }
            if (delta < bestDelta) {
                bestDelta = delta
                bestIdx = idx
            }
        }
        return bestIdx
    }

    fun <K> removeIndexFromBucket(
        map: MutableMap<K, MutableList<Int>>,
        key: K,
        index: Int,
    ) {
        map[key]?.let { bucket ->
            bucket.remove(index)
            if (bucket.isEmpty()) {
                map.remove(key)
            }
        }
    }

    fun isCandidate(row: FinancialTransaction): Boolean =
        row.state == FinancialTransactionState.POSTED_EXPENSE &&
            row.accountKind == AccountKind.BANK_ACCOUNT &&
            row.pairedSourceSmsId == null &&
            row.matchedMandateId == null &&
            !row.userOverridden &&
            row.amountPaise > 0L &&
            row.paymentRail in RAILS &&
            (
                row.direction == TransactionDirection.DEBIT ||
                    (row.direction == TransactionDirection.CREDIT && row.countsTowardMonthlyIncome)
            )

    fun isKnownUserBankAccount(row: FinancialTransaction): Boolean =
        row.accountKind == AccountKind.BANK_ACCOUNT &&
            row.accountId.isNotBlank() &&
            row.last4 != IndianFinancialSmsExtractor.UNKNOWN_LAST4

    private fun isMatchingLeg(
        candidate: FinancialTransaction,
        incoming: FinancialTransaction,
        incomingRrn: String?,
        requireKnownWindowFallback: Boolean,
    ): Boolean {
        if (!areCompatibleLegs(candidate, incoming)) return false
        if (!requireKnownWindowFallback) return true
        if (!isKnownUserBankAccount(candidate)) return false
        val candidateRrn = candidate.rrn?.takeIf(::isTwelveAsciiDigits)
        return incomingRrn == null || candidateRrn == null || incomingRrn == candidateRrn
    }

    private fun areCompatibleLegs(
        candidate: FinancialTransaction,
        incoming: FinancialTransaction,
    ): Boolean =
        isCandidate(candidate) &&
            candidate.direction != incoming.direction &&
            candidate.accountId.isNotBlank() &&
            incoming.accountId.isNotBlank() &&
            candidate.accountId != incoming.accountId &&
            candidate.amountPaise == incoming.amountPaise &&
            candidate.currencyCode.equals(incoming.currencyCode, ignoreCase = true)

    private fun isRefundOrReversalSmsBody(lowerBody: String): Boolean =
        (
            lowerBody.contains("refund") ||
                lowerBody.contains("revers") ||
                lowerBody.contains("chargeback") ||
                lowerBody.contains("reimburs") ||
                lowerBody.contains("rev")
        ) &&
            REFUND_OR_REVERSAL_BODY_REGEX.containsMatchIn(lowerBody)
}

private fun isTwelveAsciiDigits(value: String): Boolean {
    if (value.length != 12) return false
    for (i in 0 until 12) {
        if (value[i] !in '0'..'9') return false
    }
    return true
}

private fun isRuPayCardBillReceiptRow(row: FinancialTransaction): Boolean =
    row.state == FinancialTransactionState.INTERNAL_TRANSFER &&
        row.accountKind.isCreditCard &&
        row.direction == TransactionDirection.CREDIT

private fun shouldCreateReminderForRow(row: FinancialTransaction): Boolean =
    row.state == FinancialTransactionState.UPCOMING_MANDATE ||
        (row.userOverridden && row.umnOrMandateRef != null && row.scheduledDebitEpochMillis != null)

private fun isSecondaryPairedTransfer(row: FinancialTransaction): Boolean =
    row.state == FinancialTransactionState.INTERNAL_TRANSFER &&
        row.direction == TransactionDirection.CREDIT &&
        row.pairedSourceSmsId != null &&
        (row.accountKind.isCreditCard || row.accountKind == AccountKind.BANK_ACCOUNT)

private fun inspectRowTimeOrderAndMax(rows: List<FinancialTransaction>): Pair<RowTimeOrder, Long> {
    if (rows.isEmpty()) return RowTimeOrder.ASCENDING to 0L
    var isAscending = true
    var isDescending = true
    var prevTs = rows[0].occurredAtEpochMillis
    var maxTs = prevTs
    for (i in 1 until rows.size) {
        val ts = rows[i].occurredAtEpochMillis
        if (ts > maxTs) maxTs = ts
        if (ts < prevTs) isAscending = false
        if (ts > prevTs) isDescending = false
        prevTs = ts
    }
    val order =
        when {
            isDescending -> RowTimeOrder.DESCENDING
            isAscending -> RowTimeOrder.ASCENDING
            else -> RowTimeOrder.UNSORTED
        }
    return order to maxTs
}

private fun collectVisibleRowsDescending(
    rows: List<FinancialTransaction>,
    rowTimeOrder: RowTimeOrder,
): List<FinancialTransaction> {
    val result = ArrayList<FinancialTransaction>(rows.size)
    when (rowTimeOrder) {
        RowTimeOrder.DESCENDING -> appendVisibleRowsForward(rows, result)
        RowTimeOrder.ASCENDING -> appendVisibleRowsAscendingReversed(rows, result)
        RowTimeOrder.UNSORTED -> {
            appendVisibleRowsForward(rows, result)
            result.sortByDescending { it.occurredAtEpochMillis }
        }
    }
    return result
}

private fun appendVisibleRowsForward(
    rows: List<FinancialTransaction>,
    destination: MutableList<FinancialTransaction>,
) {
    for (row in rows) {
        if (!isSecondaryPairedTransfer(row)) {
            destination.add(row)
        }
    }
}

private fun appendVisibleRowsAscendingReversed(
    rows: List<FinancialTransaction>,
    destination: MutableList<FinancialTransaction>,
) {
    // Reverse distinct timestamps while preserving relative order of equal-timestamp ties
    // to match stable List.sortedByDescending { it.occurredAtEpochMillis }.
    var end = rows.lastIndex
    while (end >= 0) {
        val ts = rows[end].occurredAtEpochMillis
        var start = end
        while (start > 0 && rows[start - 1].occurredAtEpochMillis == ts) {
            start--
        }
        for (i in start..end) {
            val row = rows[i]
            if (!isSecondaryPairedTransfer(row)) {
                destination.add(row)
            }
        }
        end = start - 1
    }
}
