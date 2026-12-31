package com.mysmsapp.privatesms.core.database

import androidx.room.withTransaction
import com.mysmsapp.privatesms.core.logging.DiagnosticLogger
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SingleMessageOverride
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.extractors.CouponExtractionInput
import com.mysmsapp.privatesms.intelligence.extractors.CouponExtractorBoundary
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicCouponExtractor
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicOtpExtractor
import com.mysmsapp.privatesms.intelligence.extractors.OtpExtractorBoundary
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.rules.CompiledKeywordRuleMatcher
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.KeywordMatchMode
import com.mysmsapp.privatesms.intelligence.rules.KeywordRuleMatchSpec
import com.mysmsapp.privatesms.intelligence.rules.KeywordSortingRuleMatcher
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

data class EvaluatedSmsMessage(
    val sms: IncomingSms,
    val decision: ClassificationDecision,
    val financialTransaction: FinancialTransaction?,
)

/**
 * Match strategy for [KeywordRematerializationSpec], mirroring [KeywordMatchMode] without
 * leaking `:intelligence:rules` across module boundaries.
 */
enum class KeywordRematerializationMatchMode {
    CONTAINS,
    WHOLE_WORD,
    ;

    internal fun toRuleMatchMode(): KeywordMatchMode =
        when (this) {
            CONTAINS -> KeywordMatchMode.CONTAINS
            WHOLE_WORD -> KeywordMatchMode.WHOLE_WORD
        }
}

/**
 * Candidate filter specification for keyword-rule rematerialization.
 *
 * Raw keyword patterns are never logged.
 */
data class KeywordRematerializationSpec(
    val ruleId: String,
    val keyword: String,
    val matchMode: KeywordRematerializationMatchMode,
)

/**
 * Cross-module port allowing `:core:database` to purge reminders and cancel OS alarms / Direct
 * Boot triggers for source SMS IDs without depending on `:core:telephony`.
 */
fun interface SourceMessageReminderPurger {
    suspend fun purgeRemindersForSourceMessageIds(
        sourceMessageIds: Collection<Long>,
        nowEpochMillis: Long,
    ): Int
}

/**
 * Coordinates deterministic SMS scoring, scoped user Move rules, Passbook ledger gating,
 * and privacy-safe persistence in Room/SQLCipher.
 */
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
class ScopedInboxRepository(
    private val database: PrivateSmsDatabase,
    val diagnosticLogger: DiagnosticLogger = PrivacySafeLogger(),
    private val scorer: JointSmsScorer = JointSmsScorer(diagnosticLogger = diagnosticLogger),
    private val passbookLedgerEngine: PassbookLedgerEngine = PassbookLedgerEngine(scorer = scorer),
    private val passbookRepository: OfflinePassbookRepository = OfflinePassbookRepository(database.passbookDao()),
    private val couponExtractor: CouponExtractorBoundary = DeterministicCouponExtractor(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scamDetector: ScamSignalBoundary = DeterministicScamDetector(),
    private val otpExtractor: OtpExtractorBoundary = DeterministicOtpExtractor(),
    private val keywordSortingRuleDao: KeywordSortingRuleDao = database.keywordSortingRuleDao(),
    private val enrichmentPipeline: MessageEnrichmentPipeline =
        MessageEnrichmentPipeline(
            classificationAuditDao = database.classificationAuditDao(),
            extractedOfferDao = database.extractedOfferDao(),
            passbookRepository = passbookRepository,
            scamDetector = scamDetector,
            otpExtractor = otpExtractor,
        ),
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
    private val vaultMembershipResolver: VaultMembershipResolver =
        VaultMembershipResolver(
            vaultTrashDao = database.vaultTrashDao(),
            appMetadataDao = database.appMetadataDao(),
        ),
    val blockRuleMatcher: BlockRuleMatcher =
        BlockRuleMatcher(
            blockRuleDao = database.blockRuleDao(),
            trustedSenderDao = database.trustedSenderDao(),
        ),
    private val purgeRemindersForSourceMessageIds: (suspend (sourceMessageIds: Collection<Long>, nowEpochMillis: Long) -> Int)? = null,
) {
    private val passbookDeltaCoordinator =
        PassbookIncrementalDeltaCoordinator(
            passbookRepository = passbookRepository,
            ledgerEngine = passbookLedgerEngine,
        )

    @Suppress("LongParameterList")
    suspend fun evaluateAndPersistBatch(
        messages: List<IncomingSms>,
        nowEpochMs: Long = System.currentTimeMillis(),
        outboundMessageIds: Set<String> = emptySet(),
        persistDerivedLedger: Boolean = false,
        suppressedSmsIds: Set<String>? = null,
        pruneHiddenSuppressed: Boolean = true,
        extractInMemoryTransactions: Boolean = false,
    ): List<EvaluatedSmsMessage> =
        withContext(ioDispatcher) {
            if (messages.isEmpty()) {
                return@withContext emptyList()
            }
            val rules = database.scopedMoveRuleDao().getAllRules().map { it.toModel() }
            val overrides = loadOverridesForMessages(messages)
            val keywordRules = keywordSortingRuleDao.getEnabledSnapshot().map { it.toMatchSpec() }

            val batchDecisions =
                scorer.classifyBatch(
                    messages = messages,
                    scopedRules = rules,
                    singleMessageOverrides = overrides,
                    keywordRules = keywordRules,
                    includeTemplateHash = false,
                )
            val decisions =
                messages.zip(batchDecisions) { sms, decision ->
                    val resolvedDecision =
                        if (sms.messageId in outboundMessageIds) {
                            enrichmentPipeline.sanitizeOutboundDecision(decision)
                        } else {
                            enrichmentPipeline.enrichDecision(sms, decision)
                        }
                    sms to resolvedDecision
                }

            val auditRecords =
                decisions.map { (_, decision) ->
                    ClassificationAuditEntity.fromDecision(decision, nowEpochMs)
                }
            database.classificationAuditDao().upsertAll(auditRecords)

            val resolvedSuppressedIds =
                when {
                    suppressedSmsIds != null -> suppressedSmsIds
                    !pruneHiddenSuppressed || !persistDerivedLedger ->
                        passbookRepository.getSuppressedPassbookSmsIds()
                    else -> null
                }

            val validTxnByMsgId =
                persistLedgerAndPruneNonTransactions(
                    decisions = decisions,
                    nowEpochMs = nowEpochMs,
                    persistDerivedLedger = persistDerivedLedger,
                    suppressedSmsIds = resolvedSuppressedIds,
                    pruneHiddenSuppressed = pruneHiddenSuppressed,
                    extractInMemoryTransactions = extractInMemoryTransactions,
                )
            extractAndPersistOffers(
                decisions = decisions,
                nowEpochMs = nowEpochMs,
                suppressedSmsIds = resolvedSuppressedIds,
            )

            decisions.map { (sms, decision) ->
                EvaluatedSmsMessage(
                    sms = sms,
                    decision = decision,
                    financialTransaction = validTxnByMsgId[sms.messageId],
                )
            }
        }

    private suspend fun persistLedgerAndPruneNonTransactions(
        decisions: List<Pair<IncomingSms, ClassificationDecision>>,
        nowEpochMs: Long,
        persistDerivedLedger: Boolean,
        suppressedSmsIds: Set<String>?,
        pruneHiddenSuppressed: Boolean,
        extractInMemoryTransactions: Boolean = false,
    ): Map<String, FinancialTransaction> {
        val smsRecords =
            decisions.map { (sms, decision) ->
                PassbookSmsRecord(
                    smsId = sms.messageId,
                    senderAddress = sms.sender,
                    body = sms.body,
                    timestampEpochMillis = sms.timestampEpochMs,
                    simSlot = sms.simSlot,
                    category = decision.category.name,
                )
            }
        if (!persistDerivedLedger) {
            return persistMetadataAndPruneWithoutDerivedLedger(
                decisions = decisions,
                smsRecords = smsRecords,
                nowEpochMs = nowEpochMs,
                suppressedSmsIds = suppressedSmsIds,
                extractInMemoryTransactions = extractInMemoryTransactions,
            )
        }

        val ledgerSummary =
            passbookLedgerEngine.processClassifiedBatch(
                items = decisions,
                referenceTimeEpochMillis = nowEpochMs,
            )
        val validTxnByMsgId = ledgerSummary.allTransactions.associateBy { it.sourceSmsId }
        val linkedSmsIds =
            buildSet {
                for (txn in ledgerSummary.allTransactions) {
                    add(txn.sourceSmsId)
                    txn.pairedSourceSmsId?.let { add(it) }
                }
            }

        passbookRepository.persistComputedLedger(
            messages = smsRecords,
            summary = ledgerSummary,
            nowMillis = nowEpochMs,
            suppressedSmsIds = suppressedSmsIds,
            pruneHiddenSuppressed = pruneHiddenSuppressed,
        )
        val nonTransactionIds =
            decisions.mapNotNull { (sms, _) ->
                sms.messageId.takeIf { it !in linkedSmsIds }
            }
        if (nonTransactionIds.isNotEmpty()) {
            // Ensure messages moved out of Transactions or rejected by anchors do not linger in Passbook
            // (pruning primary transactions, linked reminders, and orphaned/stale accounts)
            // without deleting primary transactions that paired with a secondary SMS ID in an earlier batch.
            val affectedAccountIds =
                passbookRepository.pruneNonTransactionDerivedRowsByPrimarySourceSmsIds(nonTransactionIds)
            if (affectedAccountIds.isNotEmpty()) {
                recomputeSurvivingAccountsAfterPrune(affectedAccountIds, nowEpochMs)
            }
        }
        return validTxnByMsgId
    }

    private suspend fun persistMetadataAndPruneWithoutDerivedLedger(
        decisions: List<Pair<IncomingSms, ClassificationDecision>>,
        smsRecords: List<PassbookSmsRecord>,
        nowEpochMs: Long,
        suppressedSmsIds: Set<String>?,
        extractInMemoryTransactions: Boolean,
    ): Map<String, FinancialTransaction> {
        val suppressedIds = suppressedSmsIds ?: passbookRepository.getSuppressedPassbookSmsIds()
        val visibleSmsRecords =
            if (suppressedIds.isEmpty()) {
                smsRecords
            } else {
                smsRecords.filter { it.smsId !in suppressedIds }
            }
        passbookRepository.upsertSmsMessages(
            messages = visibleSmsRecords,
            nowMillis = nowEpochMs,
        )
        if (!extractInMemoryTransactions) {
            return emptyMap()
        }
        return passbookLedgerEngine
            .processClassifiedBatch(
                items = decisions,
                referenceTimeEpochMillis = nowEpochMs,
            ).allTransactions
            .associateBy { it.sourceSmsId }
    }

    private suspend fun recomputeSurvivingAccountsAfterPrune(
        affectedAccountIds: List<String>,
        nowEpochMs: Long,
    ) {
        val remainingTransactions = passbookRepository.getTransactionsByAccountIds(affectedAccountIds)
        if (remainingTransactions.isEmpty()) return
        val persistedAccounts = passbookRepository.getAccountsByIds(affectedAccountIds)
        val userOverrides = passbookRepository.getUserOverridesSnapshot()
        val recomputedAccounts =
            passbookLedgerEngine.recomputeAccountsFromPersistedRows(
                transactions = remainingTransactions,
                persistedAccounts = persistedAccounts,
                userOverrides = userOverrides,
                referenceTimeEpochMillis = nowEpochMs,
            )
        if (recomputedAccounts.isNotEmpty()) {
            passbookRepository.persistDerivedLedgerDelta(
                accounts = recomputedAccounts,
                nowMillis = nowEpochMs,
                pruneHiddenSuppressed = false,
            )
        }
    }

    internal suspend fun extractAndPersistOffers(
        decisions: List<Pair<IncomingSms, ClassificationDecision>>,
        nowEpochMs: Long,
        suppressedSmsIds: Set<String>? = null,
    ) {
        val offerEntities = mutableListOf<ExtractedOfferEntity>()
        val ineligibleIds = mutableListOf<String>()
        var resolvedSuppressedIds: Set<String>? = suppressedSmsIds
        var resolvedBlockRuleSnapshot: CompiledBlockRuleSnapshot? = null

        for ((sms, decision) in decisions) {
            if (isSyntheticOrBlankMessageId(sms.messageId)) {
                continue
            }
            if (decision.phishingBanner != null || decision.category != SmsCategory.PROMOTIONS) {
                ineligibleIds += sms.messageId
                continue
            }
            val suppressedIds =
                resolvedSuppressedIds
                    ?: passbookRepository.getSuppressedPassbookSmsIds().also { resolvedSuppressedIds = it }
            val blockRuleSnapshot =
                resolvedBlockRuleSnapshot
                    ?: blockRuleMatcher.loadCompiledSnapshot().also { resolvedBlockRuleSnapshot = it }
            val offerEntity =
                extractOfferEntityIfEligible(
                    sms = sms,
                    suppressedIds = suppressedIds,
                    blockRuleSnapshot = blockRuleSnapshot,
                    nowEpochMs = nowEpochMs,
                )
            if (offerEntity != null) {
                offerEntities += offerEntity
            } else {
                ineligibleIds += sms.messageId
            }
        }

        if (ineligibleIds.isNotEmpty() || offerEntities.isNotEmpty()) {
            database.extractedOfferDao().syncExtractedOffersBatch(
                ineligibleSourceSmsIds = ineligibleIds,
                newOffers = offerEntities,
            )
        }
    }

    private fun extractOfferEntityIfEligible(
        sms: IncomingSms,
        suppressedIds: Set<String>,
        blockRuleSnapshot: CompiledBlockRuleSnapshot,
        nowEpochMs: Long,
    ): ExtractedOfferEntity? {
        if (sms.messageId in suppressedIds) {
            return null
        }
        if (blockRuleMatcher.isBlocked(blockRuleSnapshot, sms.sender, sms.body, isSavedContact = sms.isSavedContact)) {
            return null
        }
        val extracted =
            couponExtractor.extract(
                CouponExtractionInput(
                    smsId = sms.messageId,
                    sender = sms.sender,
                    body = sms.body,
                    timestampEpochMillis = sms.timestampEpochMs,
                    phishingFlagged = false,
                    zoneId = zoneIdProvider(),
                ),
            ) ?: return null
        return ExtractedOfferEntity.fromExtracted(
            coupon = extracted,
            sourceBodyPreview = sms.body,
            receivedAtEpochMillis = sms.timestampEpochMs,
            nowEpochMillis = nowEpochMs,
        )
    }

    /**
     * Applies a user Move decision:
     * - `SIMILAR_MESSAGES`: saves a template+intent scoped rule for `<Sender>`
     * - `ALL_NON_OTP`: saves a sender rule protected by the non-overridable transactional safety guard
     * - `JUST_THIS_MESSAGE`: moves only this single `messageId` without creating a future rule
     */
    suspend fun applyMoveDecision(
        anchorSms: IncomingSms,
        targetCategory: SmsCategory,
        scope: RuleScope,
        customFolderName: String? = null,
        existingRuleIdToUpdate: String? = null,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): ScopedMoveRule? =
        withContext(ioDispatcher) {
            if (scope == RuleScope.JUST_THIS_MESSAGE) {
                persistSingleMessageMoves(
                    anchorMessages = listOf(anchorSms),
                    targetCategory = targetCategory,
                    customFolderName = customFolderName,
                    nowEpochMs = nowEpochMs,
                )
                return@withContext null
            }

            val rule =
                buildScopedMoveRule(
                    anchorSms = anchorSms,
                    targetCategory = targetCategory,
                    scope = scope,
                    customFolderName = customFolderName,
                    existingRuleIdToUpdate = existingRuleIdToUpdate,
                    nowEpochMs = nowEpochMs,
                )
            val canonicalAnchors = listOf(anchorSms).filterNot { isSyntheticOrBlankMessageId(it.messageId) }
            val existingAudits = loadAuditRecordsForMessages(canonicalAnchors)
            val previouslyFinancialIds = findPreviouslyFinancialIds(canonicalAnchors)
            val anchorDecisions = materializeScopedAnchorDecisions(canonicalAnchors, listOf(rule))
            val anchorAudits =
                anchorDecisions.map { (_, decision) ->
                    ClassificationAuditEntity.fromDecision(decision, nowEpochMs)
                }
            database.withTransaction {
                database.scopedMoveRuleDao().upsertRule(ScopedMoveRuleEntity.fromModel(rule))
                if (canonicalAnchors.isNotEmpty()) {
                    // Clear any single-message override so the scoped rule cleanly governs this message too
                    database.singleMessageOverrideDao().deleteByMessageId(anchorSms.messageId)
                    database.classificationAuditDao().upsertAll(anchorAudits)
                }
            }
            val anchorPassbookDelta =
                syncDerivedArtifactsForDecisions(
                    decisions = anchorDecisions,
                    existingAudits = existingAudits,
                    previouslyFinancialIds = previouslyFinancialIds,
                    nowEpochMs = nowEpochMs,
                    rebuildPassbookImmediately = false,
                )
            rematerializeEffectiveCategoriesInternal(
                targetNormalizedSenders = setOf(rule.normalizedSender),
                nowEpochMs = nowEpochMs,
                initialPassbookDelta = anchorPassbookDelta,
            )
            rule
        }

    /**
     * Batch-applies user Move decisions for multiple anchor messages inside a single Room
     * transaction, committing overrides or scoped rules, clearing superseded single-message
     * overrides, and persisting effective [ClassificationAuditEntity] rows atomically.
     */
    suspend fun applyMoveDecisions(
        anchorMessages: List<IncomingSms>,
        targetCategory: SmsCategory,
        scope: RuleScope,
        customFolderName: String? = null,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): List<ScopedMoveRule> =
        withContext(ioDispatcher) {
            if (anchorMessages.isEmpty()) return@withContext emptyList()
            if (scope == RuleScope.JUST_THIS_MESSAGE) {
                persistSingleMessageMoves(
                    anchorMessages = anchorMessages,
                    targetCategory = targetCategory,
                    customFolderName = customFolderName,
                    nowEpochMs = nowEpochMs,
                )
                return@withContext emptyList()
            }

            val rules =
                anchorMessages.map { anchorSms ->
                    buildScopedMoveRule(
                        anchorSms = anchorSms,
                        targetCategory = targetCategory,
                        scope = scope,
                        customFolderName = customFolderName,
                        existingRuleIdToUpdate = null,
                        nowEpochMs = nowEpochMs,
                    )
                }
            val ruleEntities = rules.map { ScopedMoveRuleEntity.fromModel(it) }
            val canonicalAnchors = anchorMessages.filterNot { isSyntheticOrBlankMessageId(it.messageId) }
            val canonicalMessageIds = canonicalAnchors.map { it.messageId }
            val existingAudits = loadAuditRecordsForMessages(canonicalAnchors)
            val previouslyFinancialIds = findPreviouslyFinancialIds(canonicalAnchors)
            val anchorDecisions = materializeScopedAnchorDecisions(canonicalAnchors, rules)
            val anchorAudits =
                anchorDecisions.map { (_, decision) ->
                    ClassificationAuditEntity.fromDecision(decision, nowEpochMs)
                }
            database.withTransaction {
                database.scopedMoveRuleDao().upsertRules(ruleEntities)
                if (canonicalMessageIds.isNotEmpty()) {
                    database.singleMessageOverrideDao().deleteByMessageIdsChunked(canonicalMessageIds)
                    database.classificationAuditDao().upsertAll(anchorAudits)
                }
            }
            val anchorPassbookDelta =
                syncDerivedArtifactsForDecisions(
                    decisions = anchorDecisions,
                    existingAudits = existingAudits,
                    previouslyFinancialIds = previouslyFinancialIds,
                    nowEpochMs = nowEpochMs,
                    rebuildPassbookImmediately = false,
                )
            rematerializeEffectiveCategoriesInternal(
                targetNormalizedSenders = rules.mapTo(HashSet()) { it.normalizedSender },
                nowEpochMs = nowEpochMs,
                initialPassbookDelta = anchorPassbookDelta,
            )
            rules
        }

    private suspend fun persistSingleMessageMoves(
        anchorMessages: List<IncomingSms>,
        targetCategory: SmsCategory,
        customFolderName: String?,
        nowEpochMs: Long,
    ) {
        val canonicalAnchors = anchorMessages.filterNot { isSyntheticOrBlankMessageId(it.messageId) }
        if (canonicalAnchors.isEmpty()) return
        val existingAudits = loadAuditRecordsForMessages(canonicalAnchors)
        val previouslyFinancialIds = findPreviouslyFinancialIds(canonicalAnchors)
        val requestedOverrides =
            canonicalAnchors.associate { anchorSms ->
                anchorSms.messageId to
                    SingleMessageOverride(
                        messageId = anchorSms.messageId,
                        targetCategory = targetCategory,
                        customFolderName = customFolderName,
                        updatedAtEpochMs = nowEpochMs,
                    )
            }
        val materialized =
            materializeSingleMessageDecisions(
                messages = canonicalAnchors,
                overrides = requestedOverrides,
                nowEpochMs = nowEpochMs,
            )
        val effectiveOverrides =
            canonicalAnchors.zip(materialized) { anchorSms, (decision, _) ->
                SingleMessageOverrideEntity.fromModel(
                    SingleMessageOverride(
                        messageId = anchorSms.messageId,
                        targetCategory = decision.category,
                        customFolderName = decision.customFolderName,
                        updatedAtEpochMs = nowEpochMs,
                    ),
                )
            }
        val audits = materialized.map { it.second }
        database.withTransaction {
            database.singleMessageOverrideDao().upsertOverrides(effectiveOverrides)
            database.classificationAuditDao().upsertAll(audits)
        }
        val decisions = canonicalAnchors.zip(materialized) { sms, (decision, _) -> sms to decision }
        syncDerivedArtifactsForDecisions(
            decisions = decisions,
            existingAudits = existingAudits,
            previouslyFinancialIds = previouslyFinancialIds,
            nowEpochMs = nowEpochMs,
            rebuildPassbookImmediately = true,
        )
    }

    private fun buildScopedMoveRule(
        anchorSms: IncomingSms,
        targetCategory: SmsCategory,
        scope: RuleScope,
        customFolderName: String?,
        existingRuleIdToUpdate: String?,
        nowEpochMs: Long,
    ): ScopedMoveRule {
        val baselineDecision = scorer.classify(anchorSms)
        val header = TraiHeaderParser.parse(anchorSms.sender)
        val templateHash = SmsTemplateNormalizer.computeTemplateHash(anchorSms.body)
        val ruleId =
            existingRuleIdToUpdate
                ?: "rule_${scope.name.lowercase()}_${UUID.randomUUID().toString().take(8)}"
        return ScopedMoveRule(
            ruleId = ruleId,
            normalizedSender = header.normalizedSender,
            displaySender = header.rawSender.ifBlank { header.normalizedSender },
            scope = scope,
            targetCategory = targetCategory,
            customFolderName = customFolderName,
            normalizedTemplateHash = templateHash,
            intentLabels = baselineDecision.labels,
            createdAtEpochMs = nowEpochMs,
            updatedAtEpochMs = nowEpochMs,
        )
    }

    /**
     * Persists non-spam rescue overrides ([SmsCategory.PERSONAL]) and refreshes
     * [ClassificationAuditEntity] rows for messages rescued by the user via "Not spam".
     */
    suspend fun persistNotSpamMessageRescues(
        rescuedMessages: List<EvaluatedSmsMessage>,
        nowEpochMs: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        val canonicalRescues = rescuedMessages.filterNot { isSyntheticOrBlankMessageId(it.sms.messageId) }
        if (canonicalRescues.isEmpty()) return@withContext
        val smsList = canonicalRescues.map { it.sms }
        val existingAudits = loadAuditRecordsForMessages(smsList)
        val previouslyFinancialIds = findPreviouslyFinancialIds(smsList)
        val overrides =
            canonicalRescues.map { item ->
                SingleMessageOverrideEntity.fromModel(
                    SingleMessageOverride(
                        messageId = item.sms.messageId,
                        targetCategory = SmsCategory.PERSONAL,
                        customFolderName = null,
                        updatedAtEpochMs = nowEpochMs,
                    ),
                )
            }
        val rescuedDecisions =
            canonicalRescues.map { item ->
                item.sms to
                    item.decision.copy(
                        category = SmsCategory.PERSONAL,
                        phishingBanner = null,
                        customFolderName = null,
                        passbookEligible = false,
                    )
            }
        val audits =
            rescuedDecisions.map { (_, rescuedDecision) ->
                ClassificationAuditEntity.fromDecision(
                    decision = rescuedDecision,
                    evaluatedAtEpochMs = nowEpochMs,
                )
            }
        database.withTransaction {
            database.singleMessageOverrideDao().upsertOverrides(overrides)
            database.classificationAuditDao().upsertAll(audits)
        }
        syncDerivedArtifactsForDecisions(
            decisions = rescuedDecisions,
            existingAudits = existingAudits,
            previouslyFinancialIds = previouslyFinancialIds,
            nowEpochMs = nowEpochMs,
            rebuildPassbookImmediately = true,
        )
    }

    suspend fun deleteScopedRule(
        ruleId: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        val existingRule = database.scopedMoveRuleDao().getRuleById(ruleId)
        database.scopedMoveRuleDao().deleteRuleById(ruleId)
        if (existingRule != null) {
            rematerializeEffectiveCategories(
                targetNormalizedSenders = setOf(existingRule.normalizedSender),
                targetWinningRuleId = ruleId,
                nowEpochMs = nowEpochMs,
            )
        }
    }

    /**
     * Deletes a custom folder and cleans up all dependent `ScopedMoveRule` and
     * `SingleMessageOverride` rows targeting that folder name so no orphaned rules remain.
     */
    suspend fun deleteCustomFolderAndRules(
        folderId: String,
        folderDisplayName: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        val trimmedName = folderDisplayName.trim()
        val affectedSenders =
            if (trimmedName.isNotEmpty()) {
                database
                    .scopedMoveRuleDao()
                    .getAllRules()
                    .filter { it.customFolderName.equals(trimmedName, ignoreCase = true) }
                    .mapTo(HashSet()) { it.normalizedSender }
            } else {
                emptySet()
            }
        if (trimmedName.isNotEmpty()) {
            database.scopedMoveRuleDao().deleteRulesByCustomFolderName(trimmedName)
            database.singleMessageOverrideDao().deleteByCustomFolderName(trimmedName)
            keywordSortingRuleDao.deleteByCustomFolderName(trimmedName)
        }
        database.customFolderDao().deleteFolderById(folderId)
        if (trimmedName.isNotEmpty()) {
            rematerializeEffectiveCategories(
                targetNormalizedSenders = affectedSenders.takeIf { it.isNotEmpty() },
                targetCustomFolderName = trimmedName,
                nowEpochMs = nowEpochMs,
            )
        }
    }

    /**
     * Renames a custom folder and updates all dependent `ScopedMoveRule` and
     * `SingleMessageOverride` rows in place.
     */
    suspend fun renameCustomFolderAndRules(
        folder: CustomFolderEntity,
        newDisplayName: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): CustomFolderEntity =
        withContext(ioDispatcher) {
            val cleaned = newDisplayName.trim()
            require(cleaned.isNotEmpty()) { "Folder name cannot be blank" }
            val updated =
                folder.copy(
                    displayName = cleaned,
                    normalizedName = cleaned.lowercase(Locale.US),
                    updatedAtEpochMillis = nowEpochMs,
                )
            database.customFolderDao().upsertFolder(updated)
            if (!folder.displayName.equals(cleaned, ignoreCase = false)) {
                database.scopedMoveRuleDao().renameCustomFolderInRules(
                    oldFolderName = folder.displayName,
                    newFolderName = cleaned,
                    updatedAtEpochMs = nowEpochMs,
                )
                database.singleMessageOverrideDao().renameCustomFolderInOverrides(
                    oldFolderName = folder.displayName,
                    newFolderName = cleaned,
                    updatedAtEpochMs = nowEpochMs,
                )
                keywordSortingRuleDao.renameCustomFolder(
                    oldFolderName = folder.displayName,
                    newFolderName = cleaned,
                    updatedAtEpochMs = nowEpochMs,
                )
                val affectedSenders =
                    database
                        .scopedMoveRuleDao()
                        .getAllRules()
                        .filter { it.customFolderName.equals(cleaned, ignoreCase = true) }
                        .mapTo(HashSet()) { it.normalizedSender }
                rematerializeEffectiveCategories(
                    targetNormalizedSenders = affectedSenders.takeIf { it.isNotEmpty() },
                    targetCustomFolderName = folder.displayName,
                    nowEpochMs = nowEpochMs,
                )
            }
            updated
        }

    suspend fun evaluateBatchWithPersistedRules(
        messages: List<IncomingSms>,
        outboundMessageIds: Set<String> = emptySet(),
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Map<String, ClassificationDecision> =
        withContext(ioDispatcher) {
            if (messages.isEmpty()) return@withContext emptyMap()
            val rules = database.scopedMoveRuleDao().getAllRules().map { it.toModel() }
            val overrides = loadOverridesForMessages(messages)
            val keywordRules = keywordSortingRuleDao.getEnabledSnapshot().map { it.toMatchSpec() }
            val existingAuditsById = loadAuditRecordsForMessages(messages)
            val batchDecisions =
                scorer.classifyBatch(
                    messages = messages,
                    scopedRules = rules,
                    singleMessageOverrides = overrides,
                    keywordRules = keywordRules,
                    includeTemplateHash = false,
                )
            val auditDecisionsToPersist = ArrayList<ClassificationDecision>()
            val scamFlaggedIds = ArrayList<String>()
            val result =
                buildMap(messages.size) {
                    for (i in messages.indices) {
                        val sms = messages[i]
                        val base = batchDecisions[i]
                        val enriched =
                            if (sms.messageId in outboundMessageIds) {
                                enrichmentPipeline.sanitizeOutboundDecision(base)
                            } else {
                                enrichmentPipeline.enrichDecision(sms, base)
                            }
                        put(sms.messageId, enriched)
                        val existingAudit = existingAuditsById[sms.messageId]
                        val categoryOrFolderChanged =
                            existingAudit == null ||
                                existingAudit.category != enriched.category.name ||
                                existingAudit.customFolderName != enriched.customFolderName
                        if (enriched !== base || categoryOrFolderChanged) {
                            auditDecisionsToPersist += enriched
                        }
                        if (enriched !== base && enriched.phishingBanner != null) {
                            scamFlaggedIds += sms.messageId
                        }
                    }
                }
            enrichmentPipeline.persistEnrichedEvaluationArtifacts(
                enrichedDecisions = auditDecisionsToPersist,
                scamFlaggedIds = scamFlaggedIds,
                nowEpochMs = nowEpochMs,
            )
            result
        }

    /**
     * Re-materializes `classification_audit_records` off the main thread in bounded batches using
     * the authoritative [JointSmsScorer] precedence and safety guards.
     */
    @Suppress("LongParameterList")
    suspend fun rematerializeEffectiveCategories(
        targetNormalizedSenders: Set<String>? = null,
        targetCustomFolderName: String? = null,
        targetWinningRuleId: String? = null,
        targetWinningRuleIds: Set<String>? = null,
        targetKeywordSpecs: List<KeywordRematerializationSpec>? = null,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Int =
        withContext(ioDispatcher) {
            rematerializeEffectiveCategoriesInternal(
                targetNormalizedSenders = targetNormalizedSenders,
                targetCustomFolderName = targetCustomFolderName,
                targetWinningRuleId = targetWinningRuleId,
                targetWinningRuleIds = targetWinningRuleIds,
                targetKeywordSpecs = targetKeywordSpecs,
                nowEpochMs = nowEpochMs,
                initialPassbookDelta = PassbookEligibilityDelta.EMPTY,
            )
        }

    /**
     * Loads stored canonical messages from `sms_message_meta` and provider-backed `message_meta`
     * + `message_search_fts` for inbox thread moves so real message bodies are used instead of
     * truncated thread snippets.
     */
    suspend fun loadStoredMessagesByIds(canonicalIds: Collection<String>): Map<String, IncomingSms> =
        withContext(ioDispatcher) {
            val validIds = canonicalIds.map { it.trim() }.filterNot(::isSyntheticOrBlankMessageId).distinct()
            if (validIds.isEmpty()) return@withContext emptyMap()
            val passbookDao = database.passbookDao()
            val boundedDao = database.boundedMessageQueryDao()
            val resolved = LinkedHashMap<String, IncomingSms>(validIds.size)
            for (row in passbookDao.getSmsByIds(validIds)) {
                resolved[row.smsId] = row.toIncomingSms()
            }
            val missingSmsIds = ArrayList<Long>()
            val missingMmsIds = ArrayList<Long>()
            for (id in validIds) {
                if (id in resolved) continue
                when {
                    id.startsWith(SMS_CANONICAL_PREFIX) ->
                        id.removePrefix(SMS_CANONICAL_PREFIX).toLongOrNull()?.let(missingSmsIds::add)
                    id.startsWith(MMS_CANONICAL_PREFIX) ->
                        id.removePrefix(MMS_CANONICAL_PREFIX).toLongOrNull()?.let(missingMmsIds::add)
                }
            }
            if (missingSmsIds.isNotEmpty()) {
                val rows =
                    boundedDao.getProviderBackedWithBodyByProtocolAndProviderIds(
                        protocol = MessageProtocol.SMS,
                        providerIds = missingSmsIds,
                    )
                for (row in rows) {
                    row.toStoredIncomingSmsOrNull()?.let { sms -> resolved.putIfAbsent(sms.messageId, sms) }
                }
            }
            if (missingMmsIds.isNotEmpty()) {
                val rows =
                    boundedDao.getProviderBackedWithBodyByProtocolAndProviderIds(
                        protocol = MessageProtocol.MMS,
                        providerIds = missingMmsIds,
                    )
                for (row in rows) {
                    row.toStoredIncomingSmsOrNull()?.let { sms -> resolved.putIfAbsent(sms.messageId, sms) }
                }
            }
            resolved
        }

    @Suppress("LongParameterList")
    private suspend fun rematerializeEffectiveCategoriesInternal(
        targetNormalizedSenders: Set<String>? = null,
        targetCustomFolderName: String? = null,
        targetWinningRuleId: String? = null,
        targetWinningRuleIds: Set<String>? = null,
        targetKeywordSpecs: List<KeywordRematerializationSpec>? = null,
        nowEpochMs: Long = System.currentTimeMillis(),
        initialPassbookDelta: PassbookEligibilityDelta = PassbookEligibilityDelta.EMPTY,
    ): Int {
        val filter =
            buildRematerializationFilter(
                targetNormalizedSenders = targetNormalizedSenders,
                targetCustomFolderName = targetCustomFolderName,
                targetWinningRuleId = targetWinningRuleId,
                targetWinningRuleIds = targetWinningRuleIds,
                targetKeywordSpecs = targetKeywordSpecs,
            )
        val rules = database.scopedMoveRuleDao().getAllRules().map { it.toModel() }
        val keywordRules = keywordSortingRuleDao.getEnabledSnapshot().map { it.toMatchSpec() }
        val suppressedSmsIds = passbookRepository.getSuppressedPassbookSmsIds()
        val state =
            RematerializationState(
                rules = rules,
                keywordRules = keywordRules,
                suppressedSmsIds = suppressedSmsIds,
                nowEpochMs = nowEpochMs,
                isBroad = filter.isBroad,
                addedEligibleSmsIds = LinkedHashSet(initialPassbookDelta.addedEligibleSmsIds),
                removedEligibleSmsIds = LinkedHashSet(initialPassbookDelta.removedEligibleSmsIds),
                processedMessageIds = if (filter.isBroad) null else HashSet(),
            )
        if (!filter.isBroad) {
            filter.targetWinningRuleIds?.let { winningIds ->
                rematerializeByWinningRuleIds(winningIds, state)
            }
            filter.targetCustomFolderName?.let { customFolderName ->
                rematerializeByCustomFolderName(customFolderName, state)
            }
            filter.targetNormalizedSenders?.let { normalizedSenders ->
                rematerializeByNormalizedSenders(normalizedSenders, state)
            }
            filter.targetKeywordSpecs?.let { specs ->
                rematerializeByKeywordSpecs(specs, state)
            }
        } else {
            rematerializeFromPassbookMeta(filter, state)
            rematerializeFromProviderBackedMeta(filter, state)
        }
        val eligibilityDelta = state.toPassbookEligibilityDelta()
        if (!eligibilityDelta.isEmpty) {
            syncPassbookDerivedLedger(
                delta = eligibilityDelta,
                nowEpochMs = nowEpochMs,
                forceFullRebuild = filter.isBroad,
            )
        }
        return state.updatedCount
    }

    suspend fun getRulesRevisionToken(): String =
        withContext(ioDispatcher) {
            val ruleCount = database.scopedMoveRuleDao().countAll()
            val maxRuleUpdated = database.scopedMoveRuleDao().getMaxUpdatedAt()
            val overrideCount = database.singleMessageOverrideDao().countAll()
            val maxOverrideUpdated = database.singleMessageOverrideDao().getMaxUpdatedAt()
            val keywordRuleCount = keywordSortingRuleDao.countAll()
            val maxKeywordRuleUpdated = keywordSortingRuleDao.getMaxUpdatedAt()
            "$ruleCount:$maxRuleUpdated:$overrideCount:$maxOverrideUpdated:$keywordRuleCount:$maxKeywordRuleUpdated"
        }

    private suspend fun materializeSingleMessageDecisions(
        messages: List<IncomingSms>,
        overrides: Map<String, SingleMessageOverride>,
        nowEpochMs: Long,
    ): List<Pair<ClassificationDecision, ClassificationAuditEntity>> {
        val batchDecisions =
            scorer.classifyBatch(
                messages = messages,
                scopedRules = emptyList(),
                singleMessageOverrides = overrides,
                keywordRules = emptyList(),
                includeTemplateHash = false,
            )
        return messages.zip(batchDecisions) { sms, base ->
            val enriched = enrichmentPipeline.enrichDecision(sms, base)
            enriched to ClassificationAuditEntity.fromDecision(enriched, nowEpochMs)
        }
    }

    private suspend fun materializeScopedAnchorDecisions(
        anchorMessages: List<IncomingSms>,
        newRules: List<ScopedMoveRule>,
    ): List<Pair<IncomingSms, ClassificationDecision>> {
        if (anchorMessages.isEmpty()) return emptyList()
        val newById = newRules.associateBy { it.ruleId }
        val existingRules =
            database
                .scopedMoveRuleDao()
                .getAllRules()
                .map { it.toModel() }
                .filterNot { it.ruleId in newById }
        val effectiveRules = newRules + existingRules
        val keywordRules = keywordSortingRuleDao.getEnabledSnapshot().map { it.toMatchSpec() }
        val batchDecisions =
            scorer.classifyBatch(
                messages = anchorMessages,
                scopedRules = effectiveRules,
                singleMessageOverrides = emptyMap(),
                keywordRules = keywordRules,
                includeTemplateHash = false,
            )
        return anchorMessages.zip(batchDecisions) { sms, base ->
            sms to enrichmentPipeline.enrichDecision(sms, base)
        }
    }

    private suspend fun findPreviouslyFinancialIds(messages: List<IncomingSms>): Set<String> {
        val ids = messages.map { it.messageId }.filterNot(::isSyntheticOrBlankMessageId).distinct()
        if (ids.isEmpty()) return emptySet()
        return findPersistedPassbookDerivedSmsIds(ids)
    }

    private suspend fun findPersistedPassbookDerivedSmsIds(smsIds: List<String>): Set<String> {
        val distinctIds = smsIds.filterNot(::isSyntheticOrBlankMessageId).distinct()
        if (distinctIds.isEmpty()) return emptySet()
        val passbookDao = database.passbookDao()
        val requestedSet = distinctIds.toHashSet()
        val matched = HashSet<String>()
        for (chunk in distinctIds.chunked(OVERRIDE_LOOKUP_CHUNK_SIZE)) {
            for (pair in passbookDao.getTransactionSourceSmsIdPairsBySmsIds(chunk)) {
                if (pair.sourceSmsId in requestedSet) {
                    matched += pair.sourceSmsId
                }
                val pairedId = pair.pairedSourceSmsId
                if (pairedId != null && pairedId in requestedSet) {
                    matched += pairedId
                }
            }
            matched += passbookDao.getReminderSourceSmsIdsBySmsIds(chunk)
        }
        return matched
    }

    private suspend fun upsertPassbookSmsMeta(
        decisions: List<Pair<IncomingSms, ClassificationDecision>>,
        nowEpochMs: Long,
        suppressedSmsIds: Set<String>,
    ) {
        val visibleSmsRecords =
            decisions.mapNotNull { (sms, decision) ->
                if (isSyntheticOrBlankMessageId(sms.messageId) || sms.messageId in suppressedSmsIds) {
                    null
                } else {
                    PassbookSmsRecord(
                        smsId = sms.messageId,
                        senderAddress = sms.sender,
                        body = sms.body,
                        timestampEpochMillis = sms.timestampEpochMs,
                        simSlot = sms.simSlot,
                        category = decision.category.name,
                    )
                }
            }
        if (visibleSmsRecords.isNotEmpty()) {
            passbookRepository.upsertSmsMessages(
                messages = visibleSmsRecords,
                nowMillis = nowEpochMs,
            )
        }
    }

    private suspend fun syncDerivedArtifactsForDecisions(
        decisions: List<Pair<IncomingSms, ClassificationDecision>>,
        existingAudits: Map<String, ClassificationAuditEntity>,
        previouslyFinancialIds: Set<String>,
        nowEpochMs: Long,
        rebuildPassbookImmediately: Boolean,
    ): PassbookEligibilityDelta {
        val canonicalDecisions = decisions.filterNot { (sms, _) -> isSyntheticOrBlankMessageId(sms.messageId) }
        if (canonicalDecisions.isEmpty()) return PassbookEligibilityDelta.EMPTY
        val suppressedSmsIds = passbookRepository.getSuppressedPassbookSmsIds()
        upsertPassbookSmsMeta(
            decisions = canonicalDecisions,
            nowEpochMs = nowEpochMs,
            suppressedSmsIds = suppressedSmsIds,
        )
        extractAndPersistOffers(
            decisions = canonicalDecisions,
            nowEpochMs = nowEpochMs,
            suppressedSmsIds = suppressedSmsIds,
        )
        purgeRemindersForSpamDecisions(
            decisions = canonicalDecisions,
            nowEpochMs = nowEpochMs,
        )
        val eligibilityDelta =
            collectPassbookEligibilityDelta(
                decisions = canonicalDecisions,
                existingAudits = existingAudits,
                previouslyFinancialIds = previouslyFinancialIds,
                suppressedSmsIds = suppressedSmsIds,
            )
        if (!eligibilityDelta.isEmpty && rebuildPassbookImmediately) {
            syncPassbookDerivedLedger(
                delta = eligibilityDelta,
                nowEpochMs = nowEpochMs,
                forceFullRebuild = false,
            )
        }
        return eligibilityDelta
    }

    private fun collectPassbookEligibilityDelta(
        decisions: List<Pair<IncomingSms, ClassificationDecision>>,
        existingAudits: Map<String, ClassificationAuditEntity>,
        previouslyFinancialIds: Set<String>,
        suppressedSmsIds: Set<String>,
    ): PassbookEligibilityDelta {
        val addedEligibleSmsIds = LinkedHashSet<String>()
        val removedEligibleSmsIds = LinkedHashSet<String>()
        for ((sms, decision) in decisions) {
            val wasEligible =
                isPassbookEligibleAudit(existingAudits[sms.messageId]) ||
                    sms.messageId in previouslyFinancialIds
            val nowEligible =
                sms.messageId !in suppressedSmsIds && isPassbookEligibleDecision(decision)
            when {
                !wasEligible && nowEligible -> {
                    addedEligibleSmsIds.add(sms.messageId)
                    removedEligibleSmsIds.remove(sms.messageId)
                }
                wasEligible && !nowEligible -> {
                    removedEligibleSmsIds.add(sms.messageId)
                    addedEligibleSmsIds.remove(sms.messageId)
                }
            }
        }
        return PassbookEligibilityDelta(
            addedEligibleSmsIds = addedEligibleSmsIds,
            removedEligibleSmsIds = removedEligibleSmsIds,
        )
    }

    private suspend fun syncPassbookDerivedLedger(
        delta: PassbookEligibilityDelta,
        nowEpochMs: Long,
        forceFullRebuild: Boolean,
    ) {
        if (delta.isEmpty) return
        val result =
            passbookDeltaCoordinator.syncEligibilityDelta(
                delta = delta,
                nowMs = nowEpochMs,
                forceFullRebuild = forceFullRebuild,
            )
        if (result == PassbookIncrementalDeltaResult.RequiresFullRebuild) {
            rebuildPassbookDerivedLedger(nowEpochMs)
        }
    }

    /**
     * Rebuilds the derived Passbook ledger after custom SMS parser rules are created, edited,
     * toggled, or deleted so matching historical local SMS backfill automatically while
     * preserving non-overridable TRAI `-P`, phishing, and OTP guards.
     */
    suspend fun rebuildPassbookForCustomRules(
        nowEpochMs: Long = System.currentTimeMillis(),
        preSyncedEnabledRules: List<CustomSmsParserRule>? = null,
    ) {
        val enabledRules =
            preSyncedEnabledRules
                ?: database.customSmsParserRuleDao().getEnabledSnapshot().map { it.toDomain() }
        passbookLedgerEngine.setCustomSmsRules(enabledRules)
        rebuildPassbookDerivedLedger(nowEpochMs)
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun loadVaultSnapshotOrFailClosed(): VaultMembershipSnapshot? =
        try {
            vaultMembershipResolver.loadSnapshot()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }

    private suspend fun rebuildPassbookDerivedLedger(nowEpochMs: Long) {
        passbookRepository.pruneHiddenSuppressedMessages()
        val vaultSnapshot = loadVaultSnapshotOrFailClosed()
        val inputs = loadPassbookRebuildInputs(vaultSnapshot)
        val overrides = passbookRepository.getUserOverridesSnapshot()
        val persistedAccounts = passbookRepository.getAccountsSnapshot()
        val referenceTime = inputs.messages.maxOfOrNull { it.timestampEpochMillis } ?: nowEpochMs
        val summary =
            passbookLedgerEngine.processCorpus(
                messages = inputs.messages,
                userOverrides = overrides,
                referenceTimeEpochMillis = referenceTime,
                alreadyGated = inputs.alreadyGated,
                persistedAccounts = persistedAccounts,
                alreadyGatedSmsIds = inputs.alreadyGatedSmsIds,
            )
        passbookRepository.persistDerivedLedgerOnly(
            summary = summary,
            nowMillis = nowEpochMs,
            clearExistingDerived = true,
            pruneHiddenSuppressed = false,
        )
    }

    private data class PassbookRebuildInputs(
        val messages: List<PassbookSmsRecord>,
        val alreadyGated: Boolean,
        val alreadyGatedSmsIds: Set<String>,
    )

    private suspend fun loadPassbookRebuildInputs(vaultSnapshot: VaultMembershipSnapshot?): PassbookRebuildInputs {
        if (vaultSnapshot == null) {
            return PassbookRebuildInputs(
                messages = emptyList(),
                alreadyGated = true,
                alreadyGatedSmsIds = emptySet(),
            )
        }
        val financialMessages =
            passbookRepository
                .getFinancialEligibleMessagesSnapshot()
                .filterNot { isVaultedSender(it.senderAddress, vaultSnapshot) }
        if (!passbookLedgerEngine.hasActiveCustomSmsRules()) {
            return PassbookRebuildInputs(
                messages = financialMessages,
                alreadyGated = true,
                alreadyGatedSmsIds = emptySet(),
            )
        }
        val byId = LinkedHashMap<String, PassbookSmsRecord>(financialMessages.size)
        val gatedIds = HashSet<String>(financialMessages.size)
        for (msg in financialMessages) {
            byId[msg.smsId] = msg
            gatedIds.add(msg.smsId)
        }
        appendCustomRuleMatchedMessages(byId, vaultSnapshot)
        return PassbookRebuildInputs(
            messages = byId.values.toList(),
            alreadyGated = false,
            alreadyGatedSmsIds = gatedIds,
        )
    }

    private suspend fun appendCustomRuleMatchedMessages(
        byId: LinkedHashMap<String, PassbookSmsRecord>,
        vaultSnapshot: VaultMembershipSnapshot,
    ) {
        val matchedSenders =
            passbookRepository
                .getDistinctSenderAddresses()
                .filter { sender ->
                    !isVaultedSender(sender, vaultSnapshot) &&
                        passbookLedgerEngine.matchesAnyCustomSmsRuleSender(sender)
                }
        if (matchedSenders.isEmpty()) return
        for (msg in passbookRepository.getMessagesBySenders(matchedSenders)) {
            if (isEligibleCustomRuleCandidate(msg, byId, vaultSnapshot)) {
                byId[msg.smsId] = msg
            }
        }
    }

    private fun isVaultedSender(
        senderAddress: String,
        vaultSnapshot: VaultMembershipSnapshot,
    ): Boolean = !vaultSnapshot.isEmpty && vaultSnapshot.isVaulted(threadId = null, address = senderAddress)

    private fun isEligibleCustomRuleCandidate(
        msg: PassbookSmsRecord,
        byId: Map<String, PassbookSmsRecord>,
        vaultSnapshot: VaultMembershipSnapshot,
    ): Boolean =
        msg.smsId !in byId &&
            !isVaultedSender(msg.senderAddress, vaultSnapshot) &&
            passbookLedgerEngine.matchesAnyCustomSmsRuleSender(msg.senderAddress)

    private suspend fun rematerializeByWinningRuleIds(
        winningRuleIds: Set<String>,
        state: RematerializationState,
    ) {
        val boundedDao = database.boundedMessageQueryDao()
        val passbookDao = database.passbookDao()
        for (ruleIdChunk in winningRuleIds.toList().chunked(OVERRIDE_LOOKUP_CHUNK_SIZE)) {
            var afterMessageId = ""
            while (true) {
                val idPage =
                    boundedDao.getAuditMessageIdsByWinningRuleIdsPage(
                        winningRuleIds = ruleIdChunk,
                        afterMessageId = afterMessageId,
                        limit = REMATERIALIZATION_BATCH_SIZE,
                    )
                if (idPage.isEmpty()) break
                afterMessageId = idPage.last()
                val batch = loadMessagesByCanonicalIds(idPage, passbookDao, boundedDao)
                rematerializeBatch(batch, filter = null, state = state)
                yield()
                if (idPage.size < REMATERIALIZATION_BATCH_SIZE) break
            }
        }
    }

    private suspend fun rematerializeByCustomFolderName(
        customFolderName: String,
        state: RematerializationState,
    ) {
        val boundedDao = database.boundedMessageQueryDao()
        val passbookDao = database.passbookDao()
        var afterMessageId = ""
        while (true) {
            val idPage =
                boundedDao.getAuditMessageIdsByCustomFolderNamePage(
                    customFolderName = customFolderName,
                    afterMessageId = afterMessageId,
                    limit = REMATERIALIZATION_BATCH_SIZE,
                )
            if (idPage.isEmpty()) break
            afterMessageId = idPage.last()
            val batch = loadMessagesByCanonicalIds(idPage, passbookDao, boundedDao)
            rematerializeBatch(batch, filter = null, state = state)
            yield()
            if (idPage.size < REMATERIALIZATION_BATCH_SIZE) break
        }
    }

    private suspend fun rematerializeByNormalizedSenders(
        targetNormalizedSenders: Set<String>,
        state: RematerializationState,
    ) {
        val candidateAddresses = expandNormalizedSenderCandidates(targetNormalizedSenders)
        if (candidateAddresses.isEmpty()) return
        rematerializePassbookByNormalizedSenders(
            targetNormalizedSenders = targetNormalizedSenders,
            candidateAddresses = candidateAddresses,
            state = state,
        )
        rematerializeProviderBackedByNormalizedSenders(
            targetNormalizedSenders = targetNormalizedSenders,
            candidateAddresses = candidateAddresses,
            state = state,
        )
    }

    private suspend fun rematerializePassbookByNormalizedSenders(
        targetNormalizedSenders: Set<String>,
        candidateAddresses: List<String>,
        state: RematerializationState,
    ) {
        val boundedDao = database.boundedMessageQueryDao()
        for (addressChunk in candidateAddresses.chunked(OVERRIDE_LOOKUP_CHUNK_SIZE)) {
            var afterSmsId = ""
            while (true) {
                val rows =
                    boundedDao.getPassbookSmsBySenderAddressesPage(
                        senderAddresses = addressChunk,
                        afterSmsId = afterSmsId,
                        limit = REMATERIALIZATION_BATCH_SIZE,
                    )
                if (rows.isEmpty()) break
                afterSmsId = rows.last().smsId
                val matchedBatch =
                    rows.mapNotNull { row ->
                        val sms = row.toIncomingSms()
                        if (matchesTargetNormalizedSender(sms, targetNormalizedSenders)) sms else null
                    }
                rematerializeBatch(matchedBatch, filter = null, state = state)
                yield()
                if (rows.size < REMATERIALIZATION_BATCH_SIZE) break
            }
        }
    }

    private suspend fun rematerializeProviderBackedByNormalizedSenders(
        targetNormalizedSenders: Set<String>,
        candidateAddresses: List<String>,
        state: RematerializationState,
    ) {
        val boundedDao = database.boundedMessageQueryDao()
        for (addressChunk in candidateAddresses.chunked(OVERRIDE_LOOKUP_CHUNK_SIZE)) {
            var afterMetaId = 0L
            while (true) {
                val rows =
                    boundedDao.getProviderBackedSmsByNormalizedAddressesPage(
                        normalizedAddresses = addressChunk,
                        afterMessageMetaId = afterMetaId,
                        limit = REMATERIALIZATION_BATCH_SIZE,
                    )
                if (rows.isEmpty()) break
                afterMetaId = rows.last().meta.messageMetaId
                val matchedBatch =
                    rows
                        .mapNotNull { row ->
                            val sms = row.toIncomingSmsOrNull() ?: return@mapNotNull null
                            if (matchesTargetNormalizedSender(sms, targetNormalizedSenders)) sms else null
                        }.distinctBy { it.messageId }
                rematerializeBatch(matchedBatch, filter = null, state = state)
                yield()
                if (rows.size < REMATERIALIZATION_BATCH_SIZE) break
            }
        }
    }

    private fun matchesTargetNormalizedSender(
        sms: IncomingSms,
        targetNormalizedSenders: Set<String>,
    ): Boolean = TraiHeaderParser.parse(sms.sender).normalizedSender.uppercase(Locale.ROOT) in targetNormalizedSenders

    private suspend fun loadMessagesByCanonicalIds(
        canonicalIds: List<String>,
        passbookDao: PassbookDao,
        boundedDao: BoundedMessageQueryDao,
    ): List<IncomingSms> {
        val passbookRows = passbookDao.getSmsByIds(canonicalIds)
        val batch = ArrayList<IncomingSms>(canonicalIds.size)
        val foundInPassbook = HashSet<String>(passbookRows.size)
        for (row in passbookRows) {
            foundInPassbook += row.smsId
            batch += row.toIncomingSms()
        }
        val remainingProviderIds =
            canonicalIds.mapNotNull { id ->
                if (id in foundInPassbook || !id.startsWith(SMS_CANONICAL_PREFIX)) {
                    null
                } else {
                    id.removePrefix(SMS_CANONICAL_PREFIX).toLongOrNull()
                }
            }
        if (remainingProviderIds.isNotEmpty()) {
            val providerRows =
                boundedDao.getProviderBackedWithBodyByProtocolAndProviderIds(
                    protocol = MessageProtocol.SMS,
                    providerIds = remainingProviderIds,
                )
            for (row in providerRows) {
                row.toIncomingSmsOrNull()?.let { sms -> batch += sms }
            }
        }
        return batch.distinctBy { it.messageId }
    }

    private suspend fun rematerializeByKeywordSpecs(
        keywordSpecs: List<KeywordRematerializationSpec>,
        state: RematerializationState,
    ) {
        val distinctSpecs =
            keywordSpecs.distinctBy { spec ->
                spec.keyword.trim().lowercase(Locale.ROOT) to spec.matchMode
            }
        for (spec in distinctSpecs) {
            val specMatcher = compileSingleKeywordSpecMatcher(spec)
            if (specMatcher.isEmpty) continue
            rematerializePassbookByKeywordSpec(spec, specMatcher, state)
            rematerializeProviderBackedByKeywordSpec(spec, specMatcher, state)
        }
    }

    private suspend fun rematerializePassbookByKeywordSpec(
        spec: KeywordRematerializationSpec,
        specMatcher: CompiledKeywordRuleMatcher,
        state: RematerializationState,
    ) {
        val trimmed = spec.keyword.trim()
        val boundedDao = database.boundedMessageQueryDao()
        val passbookDao = database.passbookDao()
        val useSqlLike = isSqlLikeCaseFoldSafe(trimmed)
        val likePattern = if (useSqlLike) buildEscapedLikeContainsPattern(trimmed) else ""
        var afterSmsId = ""
        while (true) {
            val rows: List<SmsMessageMetaEntity>
            val reachedEnd: Boolean
            if (useSqlLike) {
                rows =
                    boundedDao.getPassbookSmsMatchingBodyPage(
                        likePattern = likePattern,
                        afterSmsId = afterSmsId,
                        limit = REMATERIALIZATION_BATCH_SIZE,
                    )
                if (rows.isNotEmpty()) {
                    afterSmsId = rows.last().smsId
                }
                reachedEnd = rows.size < REMATERIALIZATION_BATCH_SIZE
            } else {
                val idPage = passbookDao.getSmsIdsPage(afterSmsId, REMATERIALIZATION_BATCH_SIZE)
                if (idPage.isNotEmpty()) {
                    afterSmsId = idPage.last()
                }
                rows = if (idPage.isEmpty()) emptyList() else passbookDao.getSmsByIds(idPage)
                reachedEnd = idPage.size < REMATERIALIZATION_BATCH_SIZE
            }
            if (rows.isNotEmpty()) {
                val matchedBatch =
                    rows.mapNotNull { row ->
                        val sms = row.toIncomingSms()
                        if (specMatcher.findFirstMatch(sms.body) != null) sms else null
                    }
                rematerializeBatch(matchedBatch, filter = null, state = state)
            }
            yield()
            if (reachedEnd) break
        }
    }

    private suspend fun rematerializeProviderBackedByKeywordSpec(
        spec: KeywordRematerializationSpec,
        specMatcher: CompiledKeywordRuleMatcher,
        state: RematerializationState,
    ) {
        val trimmed = spec.keyword.trim()
        val boundedDao = database.boundedMessageQueryDao()
        val ftsQuery = buildFtsWholeWordQuery(spec)
        val likePattern =
            if (ftsQuery == null && isSqlLikeCaseFoldSafe(trimmed)) {
                buildEscapedLikeContainsPattern(trimmed)
            } else {
                null
            }
        var afterMetaId = 0L
        while (true) {
            val rows =
                when {
                    ftsQuery != null ->
                        boundedDao.getProviderBackedSmsFtsPageExcludingPassbook(
                            ftsQuery = ftsQuery,
                            afterMessageMetaId = afterMetaId,
                            limit = REMATERIALIZATION_BATCH_SIZE,
                        )
                    likePattern != null ->
                        boundedDao.getProviderBackedSmsSubstringPageExcludingPassbook(
                            likePattern = likePattern,
                            afterMessageMetaId = afterMetaId,
                            limit = REMATERIALIZATION_BATCH_SIZE,
                        )
                    else ->
                        boundedDao.getProviderBackedSmsPageExcludingPassbook(
                            afterMessageMetaId = afterMetaId,
                            limit = REMATERIALIZATION_BATCH_SIZE,
                        )
                }
            if (rows.isEmpty()) break
            afterMetaId = rows.last().meta.messageMetaId
            val matchedBatch =
                rows
                    .mapNotNull { row ->
                        val sms = row.toIncomingSmsOrNull() ?: return@mapNotNull null
                        if (specMatcher.findFirstMatch(sms.body) != null) sms else null
                    }.distinctBy { it.messageId }
            rematerializeBatch(matchedBatch, filter = null, state = state)
            yield()
            if (rows.size < REMATERIALIZATION_BATCH_SIZE) break
        }
    }

    private suspend fun rematerializeFromPassbookMeta(
        filter: RematerializationFilter,
        state: RematerializationState,
    ) {
        val passbookDao = database.passbookDao()
        var afterSmsId = ""
        while (true) {
            val idPage = passbookDao.getSmsIdsPage(afterSmsId, REMATERIALIZATION_BATCH_SIZE)
            if (idPage.isEmpty()) break
            afterSmsId = idPage.last()
            val batch = passbookDao.getSmsByIds(idPage).map { it.toIncomingSms() }
            rematerializeBatch(batch, filter = filter, state = state)
            yield()
            if (idPage.size < REMATERIALIZATION_BATCH_SIZE) break
        }
    }

    private suspend fun rematerializeFromProviderBackedMeta(
        filter: RematerializationFilter,
        state: RematerializationState,
    ) {
        val boundedDao = database.boundedMessageQueryDao()
        var afterMetaId = 0L
        while (true) {
            val metaPage =
                boundedDao.getProviderBackedSmsPageExcludingPassbook(
                    afterMessageMetaId = afterMetaId,
                    limit = REMATERIALIZATION_BATCH_SIZE,
                )
            if (metaPage.isEmpty()) break
            afterMetaId = metaPage.last().meta.messageMetaId
            val batch = metaPage.mapNotNull { it.toIncomingSmsOrNull() }.distinctBy { it.messageId }
            rematerializeBatch(batch, filter = filter, state = state)
            yield()
            if (metaPage.size < REMATERIALIZATION_BATCH_SIZE) break
        }
    }

    private suspend fun rematerializeBatch(
        batch: List<IncomingSms>,
        filter: RematerializationFilter?,
        state: RematerializationState,
    ) {
        if (batch.isEmpty()) return
        val unseenBatch =
            if (filter == null && state.processedMessageIds != null) {
                batch.filter { state.processedMessageIds.add(it.messageId) }
            } else {
                batch
            }
        if (unseenBatch.isEmpty()) return
        val existingAudits = loadAuditRecordsForMessages(unseenBatch)
        val candidates =
            if (filter == null || filter.isBroad) {
                unseenBatch
            } else {
                unseenBatch.filter { sms -> filter.matches(sms, existingAudits[sms.messageId]) }
            }
        if (candidates.isEmpty()) return
        val overrides = loadOverridesForMessages(candidates)
        val decisions =
            scorer.classifyBatch(
                messages = candidates,
                scopedRules = state.rules,
                singleMessageOverrides = overrides,
                keywordRules = state.keywordRules,
                includeTemplateHash = false,
            )
        val auditsToUpsert = ArrayList<ClassificationAuditEntity>()
        val changedDecisions = ArrayList<Pair<IncomingSms, ClassificationDecision>>()
        val nonEligibleChangedIds = ArrayList<String>()
        for (index in candidates.indices) {
            val sms = candidates[index]
            val enriched = enrichmentPipeline.enrichDecision(sms, decisions[index])
            val existing = existingAudits[sms.messageId]
            if (hasAuditDecisionChanged(existing, enriched)) {
                auditsToUpsert += ClassificationAuditEntity.fromDecision(enriched, state.nowEpochMs)
                changedDecisions += sms to enriched
                trackPassbookChangeForRematerializedRow(
                    sms = sms,
                    existing = existing,
                    enriched = enriched,
                    state = state,
                    nonEligibleChangedIds = nonEligibleChangedIds,
                )
            }
        }
        if (auditsToUpsert.isEmpty()) return
        persistRematerializedBatchChanges(
            auditsToUpsert = auditsToUpsert,
            changedDecisions = changedDecisions,
            nonEligibleChangedIds = nonEligibleChangedIds,
            state = state,
        )
    }

    private suspend fun persistRematerializedBatchChanges(
        auditsToUpsert: List<ClassificationAuditEntity>,
        changedDecisions: List<Pair<IncomingSms, ClassificationDecision>>,
        nonEligibleChangedIds: List<String>,
        state: RematerializationState,
    ) {
        if (nonEligibleChangedIds.isNotEmpty() && !state.shouldSkipNonEligibleDerivedProbe()) {
            val persistedDerivedIds = findPersistedPassbookDerivedSmsIds(nonEligibleChangedIds)
            for (smsId in persistedDerivedIds) {
                state.removedEligibleSmsIds.add(smsId)
                state.addedEligibleSmsIds.remove(smsId)
            }
        }
        database.classificationAuditDao().upsertAll(auditsToUpsert)
        upsertPassbookSmsMeta(
            decisions = changedDecisions,
            nowEpochMs = state.nowEpochMs,
            suppressedSmsIds = state.suppressedSmsIds,
        )
        extractAndPersistOffers(
            decisions = changedDecisions,
            nowEpochMs = state.nowEpochMs,
            suppressedSmsIds = state.suppressedSmsIds,
        )
        purgeRemindersForSpamDecisions(
            decisions = changedDecisions,
            nowEpochMs = state.nowEpochMs,
        )
        state.updatedCount += auditsToUpsert.size
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun purgeRemindersForSpamDecisions(
        decisions: List<Pair<IncomingSms, ClassificationDecision>>,
        nowEpochMs: Long,
    ) {
        val purger = purgeRemindersForSourceMessageIds ?: return
        val spamSourceMessageIds =
            decisions
                .asSequence()
                .filter { (_, decision) -> decision.category == SmsCategory.SPAM }
                .mapNotNull { (sms, _) -> parseNumericSmsSourceMessageId(sms.messageId) }
                .distinct()
                .toList()
        if (spamSourceMessageIds.isEmpty()) return
        try {
            purger.invoke(spamSourceMessageIds, nowEpochMs)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Preserve privacy by never logging sender/body details; SQL SPAM suppression remains defense-in-depth.
        }
    }

    private fun parseNumericSmsSourceMessageId(messageId: String): Long? {
        val trimmed = messageId.trim()
        val numericPart =
            when {
                trimmed.startsWith("sms:", ignoreCase = true) -> trimmed.substring(4)
                trimmed.startsWith("mms:", ignoreCase = true) -> return null
                else -> trimmed
            }
        return numericPart.toLongOrNull()?.takeIf { it > 0L }
    }

    private fun trackPassbookChangeForRematerializedRow(
        sms: IncomingSms,
        existing: ClassificationAuditEntity?,
        enriched: ClassificationDecision,
        state: RematerializationState,
        nonEligibleChangedIds: MutableList<String>,
    ) {
        if (isSyntheticOrBlankMessageId(sms.messageId)) return
        val wasEligible = isPassbookEligibleAudit(existing)
        val nowEligible =
            sms.messageId !in state.suppressedSmsIds && isPassbookEligibleDecision(enriched)
        when {
            !wasEligible && nowEligible -> {
                state.addedEligibleSmsIds.add(sms.messageId)
                state.removedEligibleSmsIds.remove(sms.messageId)
            }
            wasEligible && !nowEligible -> {
                state.removedEligibleSmsIds.add(sms.messageId)
                state.addedEligibleSmsIds.remove(sms.messageId)
            }
            !nowEligible && !state.shouldSkipNonEligibleDerivedProbe() -> {
                nonEligibleChangedIds += sms.messageId
            }
        }
    }

    private fun hasAuditDecisionChanged(
        existing: ClassificationAuditEntity?,
        enriched: ClassificationDecision,
    ): Boolean =
        existing == null ||
            existing.category != enriched.category.name ||
            existing.customFolderName != enriched.customFolderName ||
            existing.winningRuleId != enriched.winningRuleId ||
            existing.passbookEligible != enriched.passbookEligible ||
            existing.phishingFlagged != (enriched.phishingBanner != null)

    private class RematerializationState(
        val rules: List<ScopedMoveRule>,
        val keywordRules: List<KeywordRuleMatchSpec>,
        val suppressedSmsIds: Set<String>,
        val nowEpochMs: Long,
        val isBroad: Boolean = false,
        var updatedCount: Int = 0,
        val addedEligibleSmsIds: MutableSet<String> = LinkedHashSet(),
        val removedEligibleSmsIds: MutableSet<String> = LinkedHashSet(),
        val processedMessageIds: MutableSet<String>? = null,
    ) {
        fun shouldSkipNonEligibleDerivedProbe(): Boolean {
            val totalChanged = addedEligibleSmsIds.size + removedEligibleSmsIds.size
            if (totalChanged == 0) return false
            return isBroad || totalChanged > PassbookIncrementalDeltaCoordinator.MAX_INCREMENTAL_DELTA_SMS
        }

        fun toPassbookEligibilityDelta(): PassbookEligibilityDelta =
            PassbookEligibilityDelta(
                addedEligibleSmsIds = addedEligibleSmsIds.toSet(),
                removedEligibleSmsIds = removedEligibleSmsIds.toSet(),
            )
    }

    private suspend fun loadAuditRecordsForMessages(messages: List<IncomingSms>): Map<String, ClassificationAuditEntity> {
        val ids = messages.map { it.messageId }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return emptyMap()
        return database
            .classificationAuditDao()
            .getByMessageIdsChunked(ids)
            .associateBy { it.messageId }
    }

    private fun buildRematerializationFilter(
        targetNormalizedSenders: Set<String>?,
        targetCustomFolderName: String?,
        targetWinningRuleId: String?,
        targetWinningRuleIds: Set<String>?,
        targetKeywordSpecs: List<KeywordRematerializationSpec>?,
    ): RematerializationFilter {
        val normalizedSenders =
            targetNormalizedSenders
                ?.map { it.uppercase(Locale.ROOT) }
                ?.toHashSet()
                ?.takeIf { it.isNotEmpty() }
        val customFolder = targetCustomFolderName?.trim()?.takeIf { it.isNotEmpty() }
        val validKeywordSpecs =
            targetKeywordSpecs
                ?.filter { KeywordRuleMatchSpec.isValidKeyword(it.keyword) }
                ?.takeIf { it.isNotEmpty() }
        val winningRuleIds =
            buildSet {
                targetWinningRuleId?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                targetWinningRuleIds?.forEach { id -> id.trim().takeIf { it.isNotEmpty() }?.let(::add) }
                targetKeywordSpecs?.forEach { spec ->
                    spec.ruleId
                        .trim()
                        .takeIf { it.isNotEmpty() }
                        ?.let(::add)
                }
            }.takeIf { it.isNotEmpty() }
        val compiledKeywordFilter =
            validKeywordSpecs?.let { specs ->
                KeywordSortingRuleMatcher.compile(
                    specs.mapIndexed { idx, spec ->
                        KeywordRuleMatchSpec(
                            ruleId = spec.ruleId.ifBlank { "kw_filter_$idx" },
                            keyword = spec.keyword.trim(),
                            targetCategory = SmsCategory.PERSONAL,
                            matchMode = spec.matchMode.toRuleMatchMode(),
                            isEnabled = true,
                        )
                    },
                )
            }
        return RematerializationFilter(
            targetNormalizedSenders = normalizedSenders,
            targetCustomFolderName = customFolder,
            targetWinningRuleIds = winningRuleIds,
            targetKeywordSpecs = validKeywordSpecs,
            compiledKeywordFilter = compiledKeywordFilter,
        )
    }

    private data class RematerializationFilter(
        val targetNormalizedSenders: Set<String>? = null,
        val targetCustomFolderName: String? = null,
        val targetWinningRuleIds: Set<String>? = null,
        val targetKeywordSpecs: List<KeywordRematerializationSpec>? = null,
        val compiledKeywordFilter: CompiledKeywordRuleMatcher? = null,
    ) {
        val isBroad: Boolean
            get() =
                targetNormalizedSenders == null &&
                    targetCustomFolderName == null &&
                    targetWinningRuleIds == null &&
                    targetKeywordSpecs == null

        fun matches(
            sms: IncomingSms,
            existingAudit: ClassificationAuditEntity?,
        ): Boolean {
            val senderMatch =
                targetNormalizedSenders != null &&
                    TraiHeaderParser.parse(sms.sender).normalizedSender.uppercase(Locale.ROOT) in targetNormalizedSenders
            val folderMatch =
                targetCustomFolderName != null &&
                    existingAudit?.customFolderName.equals(targetCustomFolderName, ignoreCase = true)
            val ruleMatch =
                targetWinningRuleIds != null &&
                    existingAudit?.winningRuleId in targetWinningRuleIds
            val keywordMatch =
                compiledKeywordFilter != null &&
                    compiledKeywordFilter.findFirstMatch(sms.body) != null
            return senderMatch || folderMatch || ruleMatch || keywordMatch
        }
    }

    private fun SmsMessageMetaEntity.toIncomingSms(): IncomingSms =
        IncomingSms(
            messageId = smsId,
            sender = senderAddress,
            body = previewBody,
            timestampEpochMs = timestampEpochMillis,
            simSlot = simSlot,
        )

    private fun ProviderBackedSearchRow.toIncomingSmsOrNull(): IncomingSms? {
        val providerId = meta.providerMessageId ?: return null
        if (meta.protocol != MessageProtocol.SMS) return null
        return IncomingSms(
            messageId = "$SMS_CANONICAL_PREFIX$providerId",
            sender = meta.address,
            body = searchableBody ?: meta.previewSummary,
            timestampEpochMs = meta.timestampMillis,
            simSlot = meta.simSlot ?: 0,
        )
    }

    private fun ProviderBackedSearchRow.toStoredIncomingSmsOrNull(): IncomingSms? {
        val providerId = meta.providerMessageId ?: return null
        val prefix =
            when (meta.protocol) {
                MessageProtocol.SMS -> SMS_CANONICAL_PREFIX
                MessageProtocol.MMS -> MMS_CANONICAL_PREFIX
            }
        return IncomingSms(
            messageId = "$prefix$providerId",
            sender = meta.address,
            body = searchableBody?.takeIf { it.isNotBlank() } ?: meta.previewSummary,
            timestampEpochMs = meta.timestampMillis,
            simSlot = meta.simSlot ?: 0,
        )
    }

    private suspend fun loadOverridesForMessages(messages: List<IncomingSms>): Map<String, SingleMessageOverride> {
        val ids = messages.map { it.messageId }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return emptyMap()
        val dao = database.singleMessageOverrideDao()
        val result = HashMap<String, SingleMessageOverride>()
        for (chunk in ids.chunked(OVERRIDE_LOOKUP_CHUNK_SIZE)) {
            for (entity in dao.getByMessageIds(chunk)) {
                result[entity.messageId] = entity.toModel()
            }
        }
        return result
    }

    companion object {
        private const val OVERRIDE_LOOKUP_CHUNK_SIZE = 500
        private const val REMATERIALIZATION_BATCH_SIZE = 200
        private const val SMS_CANONICAL_PREFIX = "sms:"
        private const val MMS_CANONICAL_PREFIX = "mms:"
        internal const val SYNTHETIC_THREAD_ANCHOR_PREFIX = "thread_anchor:"
        private const val ASCII_MAX_CODE = 0x7F
        private val DLT_WITH_SUFFIX_NORMALIZED_REGEX = Regex("^([A-Z]{2})-([A-Z0-9]{3,9})-([PSTG])$")
        private val PROMO_140_NORMALIZED_REGEX = Regex("^140\\d{7}$")
        private val INDIA_E164_NORMALIZED_REGEX = Regex("^\\+91(\\d{10})$")
        private val INTL_E164_NORMALIZED_REGEX = Regex("^\\+([1-9]\\d{6,14})$")

        /**
         * Expands canonical [TraiHeaderParser] normalized sender strings into a deterministic set
         * of candidate keys matching both `message_meta.normalized_address` (populated via
         * [SenderAddressNormalizer.DEFAULT]) and `sms_message_meta.senderAddress` (`COLLATE NOCASE`).
         *
         * Callers must still apply `TraiHeaderParser.parse(sms.sender)` as a post-filter on
         * fetched candidates to guarantee exact parity.
         */
        internal fun expandNormalizedSenderCandidates(normalizedSenders: Set<String>): List<String> =
            buildSet {
                for (rawSender in normalizedSenders) {
                    addExpandedSenderCandidates(rawSender, this)
                }
            }.toList()

        private fun addExpandedSenderCandidates(
            rawSender: String,
            out: MutableSet<String>,
        ) {
            val trimmed = rawSender.trim()
            if (trimmed.isEmpty()) return
            val upper = trimmed.uppercase(Locale.ROOT)
            out += upper
            val normalizedByAddress = SenderAddressNormalizer.DEFAULT.normalize(trimmed)
            if (normalizedByAddress.isNotEmpty()) {
                out += normalizedByAddress
            }
            DLT_WITH_SUFFIX_NORMALIZED_REGEX.matchEntire(upper)?.let { match ->
                val (prefix, entity, suffix) = match.destructured
                out += "$prefix-$entity-$suffix"
                out += "$prefix $entity-$suffix"
                out += "$prefix$entity-$suffix"
                return
            }
            if (PROMO_140_NORMALIZED_REGEX.matches(upper)) {
                out += "+91$upper"
                out += "91$upper"
                out += "+91 $upper"
                out += "+91-$upper"
                out += "91 $upper"
                out += "91-$upper"
                return
            }
            INDIA_E164_NORMALIZED_REGEX.matchEntire(upper)?.let { match ->
                val subscriber = match.groupValues[1]
                out += subscriber
                out += "0$subscriber"
                out += "91$subscriber"
                out += "+91 $subscriber"
                out += "+91-$subscriber"
                return
            }
            INTL_E164_NORMALIZED_REGEX.matchEntire(upper)?.let { match ->
                val digits = match.groupValues[1]
                out += "00$digits"
                out += digits
            }
        }

        internal fun isSyntheticOrBlankMessageId(messageId: String): Boolean {
            val trimmed = messageId.trim()
            return trimmed.isEmpty() || trimmed.startsWith(SYNTHETIC_THREAD_ANCHOR_PREFIX)
        }

        internal fun isPassbookEligibleDecision(decision: ClassificationDecision): Boolean =
            decision.category == SmsCategory.TRANSACTIONS &&
                decision.passbookEligible &&
                decision.phishingBanner == null

        private fun isPassbookEligibleAudit(audit: ClassificationAuditEntity?): Boolean =
            audit != null &&
                audit.category == SmsCategory.TRANSACTIONS.name &&
                audit.passbookEligible &&
                !audit.phishingFlagged

        private fun compileSingleKeywordSpecMatcher(spec: KeywordRematerializationSpec): CompiledKeywordRuleMatcher {
            val trimmed = spec.keyword.trim()
            if (!KeywordRuleMatchSpec.isValidKeyword(trimmed)) return CompiledKeywordRuleMatcher.EMPTY
            return KeywordSortingRuleMatcher.compile(
                listOf(
                    KeywordRuleMatchSpec(
                        ruleId = spec.ruleId.ifBlank { "kw_candidate" },
                        keyword = trimmed,
                        targetCategory = SmsCategory.PERSONAL,
                        matchMode = spec.matchMode.toRuleMatchMode(),
                        isEnabled = true,
                    ),
                ),
            )
        }

        /**
         * Builds a column-scoped FTS4 phrase query for `WHOLE_WORD` rules whose normalized tokens
         * are strictly ASCII alphanumeric separated by single spaces. Returns `null` for `CONTAINS`
         * rules or keywords containing punctuation, underscores, consecutive spaces, or non-ASCII
         * characters so callers fall back to bounded SQL substring filtering.
         */
        internal fun buildFtsWholeWordQuery(spec: KeywordRematerializationSpec): String? {
            if (spec.matchMode != KeywordRematerializationMatchMode.WHOLE_WORD) return null
            val trimmed = spec.keyword.trim()
            if (!KeywordRuleMatchSpec.isValidKeyword(trimmed)) return null
            var previousWasSpace = false
            for (ch in trimmed) {
                val isAsciiAlphaNum = ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9'
                if (isAsciiAlphaNum) {
                    previousWasSpace = false
                } else if (ch == ' ' && !previousWasSpace) {
                    previousWasSpace = true
                } else {
                    return null
                }
            }
            return "\"${trimmed.lowercase(Locale.ROOT)}\""
        }

        internal fun isSqlLikeCaseFoldSafe(trimmedKeyword: String): Boolean =
            trimmedKeyword.all { ch ->
                ch.code <= ASCII_MAX_CODE || ch.lowercaseChar() == ch.uppercaseChar()
            }

        internal fun buildEscapedLikeContainsPattern(trimmedKeyword: String): String =
            buildString(trimmedKeyword.length + 2) {
                append('%')
                for (ch in trimmedKeyword) {
                    if (ch == '\\' || ch == '%' || ch == '_') {
                        append('\\')
                    }
                    append(ch)
                }
                append('%')
            }
    }
}
