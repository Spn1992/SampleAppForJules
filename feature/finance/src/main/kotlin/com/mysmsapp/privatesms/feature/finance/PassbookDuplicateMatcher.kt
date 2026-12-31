package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

/**
 * Reason why two live Passbook transactions were flagged as a candidate duplicate pair.
 */
enum class PassbookDuplicateMatchReason {
    RRN_MATCH,
    FUZZY_MATCH,
}

/**
 * Persisted local merge link hiding [droppedTransactionId] from spend totals and settled activity
 * while preserving the underlying SMS message intact in All Messages (Golden Message Safety).
 */
data class PassbookDuplicateMergeLink(
    val keptTransactionId: String,
    val droppedTransactionId: String,
    val mergedAtEpochMillis: Long,
)

/**
 * Resolved UI projection of a persisted [PassbookDuplicateMergeLink] for persistent unmerge recovery.
 */
data class PassbookMergedDuplicateEntry(
    val link: PassbookDuplicateMergeLink,
    val keptTransaction: FinancialTransaction? = null,
    val droppedTransaction: FinancialTransaction? = null,
)

/**
 * Candidate duplicate pair detected offline across SMS, manual, and imported Passbook rows.
 * [keptTransaction] is pre-selected via deterministic merge resolution rules.
 */
data class PassbookDuplicateCandidatePair(
    val pairKey: String,
    val keptTransaction: FinancialTransaction,
    val droppedTransaction: FinancialTransaction,
    val reason: PassbookDuplicateMatchReason,
)

/**
 * Compatible candidate transaction shown in the manual entry detail merge picker.
 */
data class PassbookDetailMergeCandidate(
    val transaction: FinancialTransaction,
    val isFuzzyMatch: Boolean,
    val matchReason: PassbookDuplicateMatchReason?,
)

/**
 * Shared offline fuzzy duplicate matcher used by both statement imports (`PassbookCsvImportEngine`)
 * and live Passbook activity (`PassbookViewModel`).
 *
 * Matches candidate pairs across SMS, manual, and imported rows by RRN or by currency, amount,
 * direction, 24-hour window, compatible `last4`, and normalized merchant substring, bounded by
 * [MAX_FUZZY_SCAN_PER_BUCKET].
 */
@Suppress("TooManyFunctions")
object PassbookDuplicateMatcher {
    internal const val MAX_FUZZY_SCAN_PER_BUCKET: Int = 64
    internal const val DUPLICATE_TIME_WINDOW_MILLIS: Long = 24L * 60L * 60L * 1000L
    internal const val UNKNOWN_LAST4: String = "0000"
    private const val DETAIL_CANDIDATE_WINDOW_MILLIS: Long = 7L * 24L * 60L * 60L * 1000L
    private const val MAX_DETAIL_MERGE_CANDIDATES: Int = 20
    private val FUZZY_DATE_OFFSETS = longArrayOf(0L, -1L, 1L)

    private data class CurrencyRrnKey(
        val currencyCode: String,
        val rrn: String,
    )

    private data class CurrencyAmountKey(
        val currencyCode: String,
        val amountPaise: Long,
        val direction: TransactionDirection,
    )

    private data class ExactMerchantKey(
        val currencyCode: String,
        val amountPaise: Long,
        val direction: TransactionDirection,
        val localDate: LocalDate,
        val merchantNormalized: String,
    )

    internal data class DuplicateFingerprint(
        val id: String,
        val isImported: Boolean,
        val occurredAtEpochMillis: Long,
        val localDate: LocalDate,
        val amountPaise: Long,
        val currencyCode: String,
        val direction: TransactionDirection,
        val last4: String,
        val merchantNormalized: String,
        val rrn: String?,
    ) {
        companion object {
            fun fromTransaction(
                txn: FinancialTransaction,
                zoneId: ZoneId,
            ): DuplicateFingerprint =
                DuplicateFingerprint(
                    id = txn.id,
                    isImported = isImportedCsvTransaction(txn),
                    occurredAtEpochMillis = txn.occurredAtEpochMillis,
                    localDate = Instant.ofEpochMilli(txn.occurredAtEpochMillis).atZone(zoneId).toLocalDate(),
                    amountPaise = txn.amountPaise,
                    currencyCode = InrCurrencyFormatter.normalizeCurrencyCode(txn.currencyCode),
                    direction = txn.direction,
                    last4 = txn.last4,
                    merchantNormalized = txn.merchantNormalized.lowercase(Locale.US),
                    rrn = txn.rrn?.trim()?.takeIf { it.isNotEmpty() },
                )

            fun fromCandidate(
                candidate: CsvParsedRowCandidate,
                zoneId: ZoneId,
            ): DuplicateFingerprint =
                DuplicateFingerprint(
                    id = "line:${candidate.lineNumber}",
                    isImported = true,
                    occurredAtEpochMillis = candidate.occurredAtEpochMillis,
                    localDate = Instant.ofEpochMilli(candidate.occurredAtEpochMillis).atZone(zoneId).toLocalDate(),
                    amountPaise = candidate.amountPaise,
                    currencyCode = InrCurrencyFormatter.normalizeCurrencyCode(candidate.currencyCode),
                    direction = candidate.direction,
                    last4 = candidate.last4,
                    merchantNormalized = candidate.merchantNormalized.lowercase(Locale.US),
                    rrn = candidate.rrn?.trim()?.takeIf { it.isNotEmpty() },
                )
        }
    }

    /**
     * Bounded lookup index for O(1) RRN/exact-merchant lookup and bounded fuzzy bucket scanning.
     */
    class DuplicateLookupIndex internal constructor() {
        private val byRrn = HashMap<CurrencyRrnKey, MutableList<DuplicateFingerprint>>()
        private val byExactMerchant = HashMap<ExactMerchantKey, MutableList<DuplicateFingerprint>>()
        private val byAmount = HashMap<CurrencyAmountKey, HashMap<LocalDate, MutableList<DuplicateFingerprint>>>()

        internal fun add(fingerprint: DuplicateFingerprint) {
            val rrn = fingerprint.rrn
            if (rrn != null) {
                byRrn
                    .getOrPut(CurrencyRrnKey(fingerprint.currencyCode, rrn)) { ArrayList(2) }
                    .add(fingerprint)
            }
            if (fingerprint.merchantNormalized.isNotEmpty()) {
                val exactKey =
                    ExactMerchantKey(
                        currencyCode = fingerprint.currencyCode,
                        amountPaise = fingerprint.amountPaise,
                        direction = fingerprint.direction,
                        localDate = fingerprint.localDate,
                        merchantNormalized = fingerprint.merchantNormalized,
                    )
                byExactMerchant.getOrPut(exactKey) { ArrayList(2) }.add(fingerprint)
            }
            val dateBuckets =
                byAmount.getOrPut(
                    CurrencyAmountKey(fingerprint.currencyCode, fingerprint.amountPaise, fingerprint.direction),
                ) { HashMap(2) }
            dateBuckets.getOrPut(fingerprint.localDate) { ArrayList(2) }.add(fingerprint)
        }

        internal fun matchExisting(candidate: DuplicateFingerprint): Pair<CsvDuplicateMatchReason, String>? {
            findRrnMatch(candidate)?.let { rrnMatch ->
                return CsvDuplicateMatchReason.RRN_MATCH to rrnMatch.id
            }
            findFuzzyMatch(candidate)?.let { existing ->
                val reason =
                    if (existing.isImported) {
                        CsvDuplicateMatchReason.PREVIOUS_IMPORT_OVERLAP
                    } else {
                        CsvDuplicateMatchReason.SMS_OVERLAP
                    }
                return reason to existing.id
            }
            return null
        }

        internal fun matchIntraFile(candidate: DuplicateFingerprint): Pair<CsvDuplicateMatchReason, String>? {
            findRrnMatch(candidate)?.let { rrnMatch ->
                return CsvDuplicateMatchReason.INTRA_FILE_DUPLICATE to rrnMatch.id
            }
            findFuzzyMatch(candidate)?.let { earlier ->
                return CsvDuplicateMatchReason.INTRA_FILE_DUPLICATE to earlier.id
            }
            return null
        }

        internal fun findLiveMatches(candidate: DuplicateFingerprint): List<Pair<PassbookDuplicateMatchReason, DuplicateFingerprint>> {
            val results = ArrayList<Pair<PassbookDuplicateMatchReason, DuplicateFingerprint>>(2)
            val seenIds = HashSet<String>(4)
            collectRrnMatches(candidate, seenIds, results)
            collectFuzzyMatches(candidate, seenIds, results)
            return results
        }

        private fun collectRrnMatches(
            candidate: DuplicateFingerprint,
            seenIds: MutableSet<String>,
            results: MutableList<Pair<PassbookDuplicateMatchReason, DuplicateFingerprint>>,
        ) {
            val rrn = candidate.rrn ?: return
            val bucket = byRrn[CurrencyRrnKey(candidate.currencyCode, rrn)] ?: return
            var checked = 0
            for (existing in bucket) {
                if (isRrnMatch(existing, candidate) && seenIds.add(existing.id)) {
                    results.add(PassbookDuplicateMatchReason.RRN_MATCH to existing)
                }
                checked++
                if (checked >= MAX_FUZZY_SCAN_PER_BUCKET) break
            }
        }

        private fun isRrnMatch(
            existing: DuplicateFingerprint,
            candidate: DuplicateFingerprint,
        ): Boolean =
            existing.id != candidate.id &&
                existing.amountPaise == candidate.amountPaise &&
                existing.currencyCode == candidate.currencyCode &&
                existing.direction == candidate.direction

        private fun collectFuzzyMatches(
            candidate: DuplicateFingerprint,
            seenIds: MutableSet<String>,
            results: MutableList<Pair<PassbookDuplicateMatchReason, DuplicateFingerprint>>,
        ) {
            val dateBuckets =
                byAmount[CurrencyAmountKey(candidate.currencyCode, candidate.amountPaise, candidate.direction)]
                    ?: return
            for (dayOffset in FUZZY_DATE_OFFSETS) {
                val bucket = dateBuckets[candidate.localDate.plusDays(dayOffset)] ?: continue
                var checked = 0
                for (existing in bucket) {
                    if (existing.id != candidate.id &&
                        existing.id !in seenIds &&
                        isFuzzyMatch(candidate, existing)
                    ) {
                        seenIds.add(existing.id)
                        results.add(PassbookDuplicateMatchReason.FUZZY_MATCH to existing)
                    }
                    checked++
                    if (checked >= MAX_FUZZY_SCAN_PER_BUCKET) break
                }
            }
        }

        private fun findRrnMatch(candidate: DuplicateFingerprint): DuplicateFingerprint? {
            val rrn = candidate.rrn ?: return null
            val bucket = byRrn[CurrencyRrnKey(candidate.currencyCode, rrn)] ?: return null
            return bucket.firstOrNull { existing ->
                existing.amountPaise == candidate.amountPaise && existing.currencyCode == candidate.currencyCode
            }
        }

        private fun findExactMerchantMatch(candidate: DuplicateFingerprint): DuplicateFingerprint? {
            if (candidate.merchantNormalized.isEmpty()) return null
            for (dayOffset in FUZZY_DATE_OFFSETS) {
                val key =
                    ExactMerchantKey(
                        currencyCode = candidate.currencyCode,
                        amountPaise = candidate.amountPaise,
                        direction = candidate.direction,
                        localDate = candidate.localDate.plusDays(dayOffset),
                        merchantNormalized = candidate.merchantNormalized,
                    )
                val bucket = byExactMerchant[key] ?: continue
                var checked = 0
                for (existing in bucket) {
                    if (isFuzzyMatch(candidate, existing)) {
                        return existing
                    }
                    checked++
                    if (checked >= MAX_FUZZY_SCAN_PER_BUCKET) break
                }
            }
            return null
        }

        private fun findFuzzyMatch(candidate: DuplicateFingerprint): DuplicateFingerprint? {
            findExactMerchantMatch(candidate)?.let { return it }
            val dateBuckets =
                byAmount[CurrencyAmountKey(candidate.currencyCode, candidate.amountPaise, candidate.direction)]
                    ?: return null
            for (dayOffset in FUZZY_DATE_OFFSETS) {
                val bucket = dateBuckets[candidate.localDate.plusDays(dayOffset)] ?: continue
                var checked = 0
                for (existing in bucket) {
                    if (isFuzzyMatch(candidate, existing)) {
                        return existing
                    }
                    checked++
                    if (checked >= MAX_FUZZY_SCAN_PER_BUCKET) break
                }
            }
            return null
        }

        companion object {
            fun fromTransactions(
                transactions: List<FinancialTransaction>,
                zoneId: ZoneId = ZoneId.systemDefault(),
            ): DuplicateLookupIndex {
                val index = DuplicateLookupIndex()
                for (txn in transactions) {
                    index.add(DuplicateFingerprint.fromTransaction(txn, zoneId))
                }
                return index
            }
        }
    }

    internal fun isFuzzyMatch(
        a: DuplicateFingerprint,
        b: DuplicateFingerprint,
    ): Boolean {
        if (a.currencyCode != b.currencyCode || a.amountPaise != b.amountPaise || a.direction != b.direction) {
            return false
        }
        val sameDateOrWithin24h =
            a.localDate == b.localDate ||
                abs(a.occurredAtEpochMillis - b.occurredAtEpochMillis) <= DUPLICATE_TIME_WINDOW_MILLIS
        if (!sameDateOrWithin24h) return false
        val compatibleLast4 =
            a.last4 == b.last4 || a.last4 == UNKNOWN_LAST4 || b.last4 == UNKNOWN_LAST4
        if (!compatibleLast4) return false
        return merchantsMatch(a.merchantNormalized, b.merchantNormalized)
    }

    internal fun merchantsMatch(
        a: String,
        b: String,
    ): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        val shorter = if (a.length <= b.length) a else b
        val longer = if (a.length <= b.length) b else a
        return shorter.length >= 3 && longer.contains(shorter)
    }

    /**
     * Canonical order-independent pair key for persisting dismissed duplicate pairs.
     */
    fun canonicalDuplicatePairKey(
        firstId: String,
        secondId: String,
    ): String = PassbookLocalMetadataJsonCodec.canonicalDuplicatePairKey(firstId, secondId)

    /**
     * Returns true when two transactions are eligible for manual/bulk merge:
     * distinct IDs, matching normalized currency code, and matching direction.
     */
    fun canBulkMergeTransactions(
        first: FinancialTransaction,
        second: FinancialTransaction,
    ): Boolean {
        if (first.id == second.id) return false
        val firstCurrency = InrCurrencyFormatter.normalizeCurrencyCode(first.currencyCode)
        val secondCurrency = InrCurrencyFormatter.normalizeCurrencyCode(second.currencyCode)
        return firstCurrency == secondCurrency && first.direction == second.direction
    }

    /**
     * Deterministic merge resolution:
     * 1. Keep SMS or imported transaction over a manual entry.
     * 2. When both rows share the same source tier, keep the row with a non-null reported balance.
     * 3. Next, keep the row with the newer timestamp.
     * 4. Next, prefer SMS over imported statement.
     * 5. Finally, tie-break deterministically by lexicographically smaller ID.
     */
    fun resolveKeptAndDropped(
        first: FinancialTransaction,
        second: FinancialTransaction,
    ): Pair<FinancialTransaction, FinancialTransaction> {
        val firstIsManual = isManualCashTransaction(first)
        val secondIsManual = isManualCashTransaction(second)
        if (firstIsManual != secondIsManual) {
            return if (!firstIsManual) first to second else second to first
        }
        val firstHasBalance = first.reportedBalanceAfterPaise != null
        val secondHasBalance = second.reportedBalanceAfterPaise != null
        if (firstHasBalance != secondHasBalance) {
            return if (firstHasBalance) first to second else second to first
        }
        if (first.occurredAtEpochMillis != second.occurredAtEpochMillis) {
            return if (first.occurredAtEpochMillis > second.occurredAtEpochMillis) {
                first to second
            } else {
                second to first
            }
        }
        val firstIsImported = isImportedCsvTransaction(first)
        val secondIsImported = isImportedCsvTransaction(second)
        if (firstIsImported != secondIsImported) {
            return if (!firstIsImported) first to second else second to first
        }
        return if (first.id <= second.id) first to second else second to first
    }

    /**
     * Derives the set of dropped transaction IDs from persisted [mergedLinks], matching the
     * dropped-ID semantics used by summary and ledger duplicate exclusion.
     */
    fun droppedTransactionIds(mergedLinks: List<PassbookDuplicateMergeLink>): Set<String> =
        if (mergedLinks.isEmpty()) {
            emptySet()
        } else {
            mergedLinks.mapTo(HashSet(mergedLinks.size)) { it.droppedTransactionId }
        }

    /**
     * Filters out transactions whose [FinancialTransaction.id] appears as a dropped duplicate in
     * [mergedLinks] without mutating raw persisted rows or merge links.
     */
    fun excludeMergedDuplicates(
        transactions: List<FinancialTransaction>,
        mergedLinks: List<PassbookDuplicateMergeLink>,
    ): List<FinancialTransaction> {
        if (transactions.isEmpty() || mergedLinks.isEmpty()) return transactions
        val droppedIds = droppedTransactionIds(mergedLinks)
        return transactions.filterNot { it.id in droppedIds }
    }

    /**
     * Scans [transactions] offline for candidate duplicate pairs across SMS, manual, and imported
     * rows, excluding already merged secondary rows and dismissed pair keys.
     */
    fun findLiveDuplicatePairs(
        transactions: List<FinancialTransaction>,
        mergedLinks: List<PassbookDuplicateMergeLink> = emptyList(),
        dismissedPairKeys: Set<String> = emptySet(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<PassbookDuplicateCandidatePair> {
        if (transactions.size < 2) return emptyList()
        val droppedIds = droppedTransactionIds(mergedLinks)
        val activeTxns =
            transactions.filter { txn ->
                txn.id !in droppedIds && txn.direction != TransactionDirection.NOTICE
            }
        if (activeTxns.size < 2) return emptyList()

        val txnById = HashMap<String, FinancialTransaction>(activeTxns.size * 2)
        for (txn in activeTxns) {
            txnById[txn.id] = txn
        }

        val index = DuplicateLookupIndex()
        val seenPairs = HashSet<String>()
        val candidates = ArrayList<PassbookDuplicateCandidatePair>()

        for (txn in activeTxns) {
            val fp = DuplicateFingerprint.fromTransaction(txn, zoneId)
            val matches = index.findLiveMatches(fp)
            for ((reason, matchFp) in matches) {
                val other = txnById[matchFp.id] ?: continue
                val pairKey = canonicalDuplicatePairKey(txn.id, other.id)
                if (pairKey.isEmpty() || pairKey in dismissedPairKeys || !seenPairs.add(pairKey)) {
                    continue
                }
                val (kept, dropped) = resolveKeptAndDropped(txn, other)
                candidates.add(
                    PassbookDuplicateCandidatePair(
                        pairKey = pairKey,
                        keptTransaction = kept,
                        droppedTransaction = dropped,
                        reason = reason,
                    ),
                )
            }
            index.add(fp)
        }

        return candidates.sortedWith(
            compareByDescending<PassbookDuplicateCandidatePair> { it.keptTransaction.occurredAtEpochMillis }
                .thenBy { it.pairKey },
        )
    }

    /**
     * Lists compatible candidate transactions for one-tap merging from a manual entry detail card.
     * Prioritizes fuzzy/RRN matches first, then same-amount same-direction entries within 7 days.
     */
    fun findMergeCandidatesForTransaction(
        target: FinancialTransaction,
        allTransactions: List<FinancialTransaction>,
        mergedLinks: List<PassbookDuplicateMergeLink> = emptyList(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<PassbookDetailMergeCandidate> {
        val droppedIds = droppedTransactionIds(mergedLinks)
        val targetFp = DuplicateFingerprint.fromTransaction(target, zoneId)
        val candidates = ArrayList<PassbookDetailMergeCandidate>()

        for (other in allTransactions) {
            if (other.id == target.id || other.id in droppedIds) continue
            val candidate = evaluateDetailMergeCandidate(target, targetFp, other, zoneId) ?: continue
            candidates.add(candidate)
        }

        return candidates
            .sortedWith(
                compareByDescending<PassbookDetailMergeCandidate> { it.isFuzzyMatch }
                    .thenBy { isManualCashTransaction(it.transaction) }
                    .thenBy { abs(it.transaction.occurredAtEpochMillis - target.occurredAtEpochMillis) }
                    .thenBy { it.transaction.id },
            ).take(MAX_DETAIL_MERGE_CANDIDATES)
    }

    private fun evaluateDetailMergeCandidate(
        target: FinancialTransaction,
        targetFp: DuplicateFingerprint,
        other: FinancialTransaction,
        zoneId: ZoneId,
    ): PassbookDetailMergeCandidate? {
        if (other.direction != target.direction || other.amountPaise != target.amountPaise) return null

        val hasRrnMatch = targetFp.rrn != null && other.rrn?.trim() == targetFp.rrn
        val withinWindow =
            abs(other.occurredAtEpochMillis - target.occurredAtEpochMillis) <= DETAIL_CANDIDATE_WINDOW_MILLIS
        if (!hasRrnMatch && !withinWindow) return null

        if (InrCurrencyFormatter.normalizeCurrencyCode(other.currencyCode) != targetFp.currencyCode) return null

        if (hasRrnMatch) {
            return PassbookDetailMergeCandidate(
                transaction = other,
                isFuzzyMatch = true,
                matchReason = PassbookDuplicateMatchReason.RRN_MATCH,
            )
        }

        val otherFp = DuplicateFingerprint.fromTransaction(other, zoneId)
        val reason =
            if (isFuzzyMatch(targetFp, otherFp)) {
                PassbookDuplicateMatchReason.FUZZY_MATCH
            } else {
                null
            }
        return PassbookDetailMergeCandidate(
            transaction = other,
            isFuzzyMatch = reason != null,
            matchReason = reason,
        )
    }

    /**
     * Merges missing or additive annotation fields from the dropped row onto the kept row:
     * - Notes: fill blank note or append distinct non-blank note.
     * - Tags: union case-insensitively.
     * - Personal share / category splits / billed INR override: copy when empty on kept row.
     */
    fun mergeTransactionAnnotations(
        keptTransactionId: String,
        keptAnnotation: TransactionAnnotation?,
        droppedAnnotation: TransactionAnnotation?,
        droppedManualExpense: ManualCashExpense?,
        nowMillis: Long,
    ): TransactionAnnotation? {
        val keptNote = keptAnnotation?.note?.trim().orEmpty()
        val droppedNote =
            droppedAnnotation?.note?.trim()?.takeIf { it.isNotEmpty() }
                ?: droppedManualExpense?.note?.trim().orEmpty()
        val mergedNote =
            when {
                keptNote.isEmpty() -> droppedNote
                droppedNote.isEmpty() -> keptNote
                keptNote.equals(droppedNote, ignoreCase = true) -> keptNote
                else -> "$keptNote\n$droppedNote"
            }

        val droppedTags =
            droppedAnnotation?.tags?.takeIf { it.isNotEmpty() }
                ?: droppedManualExpense?.tags.orEmpty()
        val mergedTags = normalizeTagList(keptAnnotation?.tags.orEmpty() + droppedTags)

        val keptExcluded = keptAnnotation?.excludedFromSpend == true
        val mergedPersonalShare =
            if (keptExcluded) {
                null
            } else {
                keptAnnotation?.personalSharePaise?.takeIf { it > 0L }
                    ?: droppedAnnotation?.personalSharePaise?.takeIf { it > 0L }
            }
        val mergedSplits =
            if (keptExcluded) {
                emptyList()
            } else {
                keptAnnotation?.categorySplits?.takeIf { it.isNotEmpty() }
                    ?: droppedAnnotation?.categorySplits.orEmpty()
            }
        val mergedBilledInr =
            keptAnnotation?.billedInrOverridePaise?.takeIf { it > 0L }
                ?: droppedAnnotation?.billedInrOverridePaise?.takeIf { it > 0L }
        val (mergedStatus, mergedReconciledAt) = mergeReconciliationStatus(keptAnnotation, droppedAnnotation)

        val candidate =
            TransactionAnnotation(
                transactionId = keptTransactionId,
                note = mergedNote,
                tags = mergedTags,
                updatedAtEpochMillis = nowMillis,
                excludedFromSpend = keptExcluded,
                personalSharePaise = mergedPersonalShare,
                categorySplits = normalizeCategorySplits(mergedSplits),
                billedInrOverridePaise = mergedBilledInr,
                excludeFromSpendOverride = keptAnnotation?.excludeFromSpendOverride,
                reconciliationStatus = mergedStatus,
                reconciledAtEpochMillis = mergedReconciledAt,
            )
        return if (candidate.isEmpty) null else candidate
    }

    private fun mergeReconciliationStatus(
        keptAnnotation: TransactionAnnotation?,
        droppedAnnotation: TransactionAnnotation?,
    ): Pair<com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus, Long?> {
        val keptStatus =
            keptAnnotation?.reconciliationStatus
                ?: com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus.UNCLEARED
        val droppedStatus =
            droppedAnnotation?.reconciliationStatus
                ?: com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus.UNCLEARED
        val mergedStatus =
            when {
                keptStatus == com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus.RECONCILED ||
                    droppedStatus == com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus.RECONCILED ->
                    com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus.RECONCILED
                keptStatus == com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus.CLEARED ||
                    droppedStatus == com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus.CLEARED ->
                    com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus.CLEARED
                else -> com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus.UNCLEARED
            }
        val mergedReconciledAt =
            if (mergedStatus == com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus.RECONCILED) {
                keptAnnotation?.reconciledAtEpochMillis ?: droppedAnnotation?.reconciledAtEpochMillis
            } else {
                null
            }
        return mergedStatus to mergedReconciledAt
    }
}
