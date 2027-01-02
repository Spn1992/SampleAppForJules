package com.mysmsapp.privatesms

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.CompiledBlockRuleSnapshot
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PinnedMessageDao
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.StarredMessageDao
import com.mysmsapp.privatesms.core.database.ThreadAutoDeleteDao
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.RetentionPreferences
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.ProviderMessageMetadata
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.RetentionPolicy
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.feature.settings.RetentionCleanupTrigger
import com.mysmsapp.privatesms.intelligence.rules.CompiledKeywordRuleMatcher
import com.mysmsapp.privatesms.intelligence.rules.KeywordSortingRuleMatcher
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Summary returned by [RetentionCleanupCoordinator.runCleanup] for tests and telemetry-free
 * local diagnostics. Never contains raw message bodies, OTPs, or sender addresses.
 */
data class RetentionCleanupReport(
    val scannedCount: Int = 0,
    val movedToTrashCount: Int = 0,
    val skippedStarredCount: Int = 0,
    val skippedPinnedCount: Int = 0,
    val skippedUnreadCount: Int = 0,
    val skippedNoRole: Boolean = false,
    val skippedAllDisabled: Boolean = false,
)

enum class OnDemandCleanupScope {
    PROMOTIONS,
    EXPIRED_OTPS,
}

data class ScopedCleanupPreview(
    val scope: OnDemandCleanupScope,
    val eligibleCount: Int = 0,
    val sparedStarredCount: Int = 0,
    val sparedPinnedCount: Int = 0,
    val sparedUnreadCount: Int = 0,
    val activeWindowDays: Int = 0,
    val skippedNoRole: Boolean = false,
) {
    val totalSparedCount: Int
        get() = sparedStarredCount + sparedPinnedCount + sparedUnreadCount
}

data class ScopedCleanupExecutionResult(
    val scope: OnDemandCleanupScope,
    val movedMetaIds: List<Long> = emptyList(),
    val sparedStarredCount: Int = 0,
    val sparedPinnedCount: Int = 0,
    val sparedUnreadCount: Int = 0,
    val skippedNoRole: Boolean = false,
)

/**
 * Evaluates configured OTP, Promotions, Blocked, and Spam retention policies against
 * `PROVIDER_BACKED` rows in bounded SQLite pages and transitions expired items into
 * `TRASH_OWNED` (30-day Recycle Bin) via [VaultTrashStateMachine.moveToTrash].
 *
 * Safety invariants:
 * 1. Gated on `RoleManager.ROLE_SMS` via [isSmsRoleHeld] — never touches `TelephonyProvider`
 *    when the default SMS role is not held.
 * 2. Starred messages (`StarredMessageDao`) are never auto-deleted.
 * 3. `VAULT_OWNED` and `TRASH_OWNED` rows are never touched.
 * 4. Rows with unpopulated/non-positive timestamps (`<= 0L`) are never auto-deleted.
 * 5. Live user overrides (`SingleMessageOverride`, `ScopedMoveRule`, and enabled
 *    `KeywordSortingRule`) are resolved at read time using `JointSmsScorer` precedence, and
 *    non-spam single-message rescue overrides are excluded from blocked retention windows.
 */
@Suppress("LongParameterList")
class RetentionCleanupCoordinator(
    internal val isSmsRoleHeld: () -> Boolean,
    internal val retentionPreferencesStore: RetentionPreferencesStore,
    internal val boundedMessageQueryDao: BoundedMessageQueryDao,
    internal val classificationAuditDao: ClassificationAuditDao,
    private val starredMessageDao: StarredMessageDao,
    private val blockRuleMatcher: BlockRuleMatcher,
    internal val vaultTrashStateMachine: VaultTrashStateMachine,
    internal val clockMillis: () -> Long = { System.currentTimeMillis() },
    internal val singleMessageOverrideDao: SingleMessageOverrideDao? = null,
    private val trustedSenderDao: TrustedSenderDao? = null,
    private val scopedMoveRuleDao: ScopedMoveRuleDao? = null,
    private val keywordSortingRuleDao: KeywordSortingRuleDao? = null,
    internal val telephonyProviderGateway: TelephonyProviderGateway? = null,
    private val pinnedMessageDao: PinnedMessageDao? = null,
    private val threadAutoDeleteDao: ThreadAutoDeleteDao? = null,
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
) {
    internal data class CleanupRuleSnapshot(
        val starredIds: Set<String>,
        val pinnedIds: Set<String>,
        val blockRuleSnapshot: CompiledBlockRuleSnapshot,
        val fallbackTrustedSenders: List<TrustedSenderEntity>,
        val scopedRulesBySender: Map<String, List<ScopedMoveRule>>,
        val compiledKeywordRules: CompiledKeywordRuleMatcher,
    )

    internal data class CategoryResolution(
        val effectiveCategory: SmsCategory?,
        val hasOtpLabel: Boolean,
        val isOtpRetentionExempt: Boolean,
        val hasNonSpamOverride: Boolean,
        val resolvedByHigherPrecedenceRule: Boolean,
        val hasProtectedAnchor: Boolean,
    )

    internal data class ExpiredCandidate(
        val messageMetaId: Long,
        val protocol: MessageProtocol,
        val providerMessageId: Long?,
    )

    internal data class PendingKeywordRescueCandidate(
        val entity: MessageMetaEntity,
        val resolution: CategoryResolution,
        val isBlocked: Boolean,
        val isTrustedSender: Boolean,
        val threadAutoDeleteWindowMillis: Long?,
    ) {
        fun toExpiredCandidate(): ExpiredCandidate =
            ExpiredCandidate(
                messageMetaId = entity.messageMetaId,
                protocol = entity.protocol,
                providerMessageId = entity.providerMessageId,
            )

        fun extractFullBody(
            smsEnvelopesById: Map<Long, SmsEnvelope>,
            mmsRecordsById: Map<Long, ProviderMmsRecord>,
        ): String? {
            val providerId = entity.providerMessageId ?: return null
            return when (entity.protocol) {
                MessageProtocol.SMS -> smsEnvelopesById[providerId]?.body
                MessageProtocol.MMS -> {
                    val record = mmsRecordsById[providerId] ?: return null
                    record.parts
                        .asSequence()
                        .filter { it.contentType.startsWith("text/plain", ignoreCase = true) }
                        .mapNotNull { it.textContent?.trim()?.takeIf { text -> text.isNotEmpty() } }
                        .joinToString("\n")
                        .ifBlank { record.pdu.subject }
                }
            }
        }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "NestedBlockDepth")
    suspend fun runCleanup(): RetentionCleanupReport {
        if (!isSmsRoleHeld()) {
            return RetentionCleanupReport(skippedNoRole = true)
        }

        val preferences = retentionPreferencesStore.getPreferences()
        val activeThreadTimers = loadActiveThreadTimers()
        if (!preferences.hasAnyEnabled && activeThreadTimers.isEmpty()) {
            return RetentionCleanupReport(skippedAllDisabled = true)
        }

        val now = EpochMillis(clockMillis())
        val shortestWindowMillis =
            resolveShortestActiveWindowMillis(preferences, activeThreadTimers)
                ?: return RetentionCleanupReport(skippedAllDisabled = true)
        val maxCutoff =
            RetentionPolicy.computeCutoff(now, shortestWindowMillis)
                ?: return RetentionCleanupReport(skippedAllDisabled = true)
        val maxCutoffMillis = maxCutoff.value
        if (maxCutoffMillis <= 0L) {
            return RetentionCleanupReport()
        }
        val rules = loadRuleSnapshot()

        var cursorTimestampMillis = 0L
        var cursorMessageMetaId = 0L
        var scannedCount = 0
        var skippedStarredCount = 0
        var skippedPinnedCount = 0
        var skippedUnreadCount = 0
        val expiredCandidates = ArrayList<ExpiredCandidate>()

        while (true) {
            val page =
                boundedMessageQueryDao.getProviderBackedPageUpToTimestamp(
                    maxTimestampMillis = maxCutoffMillis,
                    cursorTimestampMillis = cursorTimestampMillis,
                    cursorMessageMetaId = cursorMessageMetaId,
                    limit = PAGE_SIZE,
                )
            if (page.isEmpty()) break

            val unprotectedRows = ArrayList<Pair<MessageMetaEntity, String?>>(page.size)
            for (entity in page) {
                if (entity.storageState != MessageStorageState.PROVIDER_BACKED) continue
                scannedCount++
                if (entity.timestampMillis <= 0L) continue

                val canonicalId = entity.toDomainModel().canonicalMessageId()
                if (canonicalId != null && canonicalId in rules.starredIds) {
                    skippedStarredCount++
                    continue
                }
                if (canonicalId != null && canonicalId in rules.pinnedIds) {
                    skippedPinnedCount++
                    continue
                }
                unprotectedRows += entity to canonicalId
            }

            val distinctCanonicalIds = unprotectedRows.mapNotNull { it.second }.distinct()
            val auditsByCanonicalId =
                if (distinctCanonicalIds.isEmpty()) {
                    emptyMap()
                } else {
                    classificationAuditDao
                        .getByMessageIdsChunked(distinctCanonicalIds)
                        .associateBy { it.messageId }
                }
            val overridesByCanonicalId =
                if (distinctCanonicalIds.isEmpty() || singleMessageOverrideDao == null) {
                    emptyMap()
                } else {
                    singleMessageOverrideDao
                        .getByMessageIdsChunked(distinctCanonicalIds)
                        .associateBy { it.messageId }
                }
            val savedStatusBySender =
                if (rules.blockRuleSnapshot.hasBodyRules && unprotectedRows.isNotEmpty()) {
                    val candidateSenders =
                        unprotectedRows
                            .asSequence()
                            .map { it.first.address }
                            .filter { it.isNotBlank() }
                            .distinct()
                            .toList()
                    if (candidateSenders.isEmpty()) {
                        emptyMap()
                    } else {
                        try {
                            contactsResolver.resolveSavedContactStatus(candidateSenders)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            emptyMap()
                        }
                    }
                } else {
                    emptyMap()
                }
            val pendingRescueCandidates = ArrayList<PendingKeywordRescueCandidate>()

            for ((entity, canonicalId) in unprotectedRows) {
                val audit = canonicalId?.let { auditsByCanonicalId[it] }
                val singleOverride = canonicalId?.let { overridesByCanonicalId[it] }
                val isTrustedSender =
                    blockRuleMatcher.isTrustedSender(rules.blockRuleSnapshot, entity.address) ||
                        (
                            rules.fallbackTrustedSenders.isNotEmpty() &&
                                blockRuleMatcher.isTrustedSender(rules.fallbackTrustedSenders, entity.address)
                        )
                val resolution = resolveCategory(entity, audit, singleOverride, rules)
                val isBlocked =
                    !isTrustedSender &&
                        !resolution.hasNonSpamOverride &&
                        !rules.blockRuleSnapshot.isEmpty &&
                        blockRuleMatcher.isBlocked(
                            snapshot = rules.blockRuleSnapshot,
                            senderAddress = entity.address,
                            messageBody = entity.previewSummary,
                            isSavedContact = savedStatusBySender[entity.address] == true,
                        )
                val threadAutoDeleteWindowMillis =
                    resolveThreadAutoDeleteWindowMillis(
                        entity = entity,
                        activeThreadTimers = activeThreadTimers,
                    )
                val retentionWindowMillis =
                    resolveEffectiveRetentionWindowMillis(
                        entity = entity,
                        hasOtpLabel = resolution.hasOtpLabel,
                        isOtpRetentionExempt = resolution.isOtpRetentionExempt,
                        effectiveCategory = resolution.effectiveCategory,
                        isBlocked = isBlocked,
                        isTrustedSender = isTrustedSender,
                        hasNonSpamOverride = resolution.hasNonSpamOverride,
                        preferences = preferences,
                        threadAutoDeleteWindowMillis = threadAutoDeleteWindowMillis,
                    ) ?: continue

                val eligible =
                    RetentionPolicy.isEligibleForCleanup(
                        messageTimestamp = EpochMillis(entity.timestampMillis),
                        now = now,
                        retentionWindowMillis = retentionWindowMillis,
                        isStarred = false,
                        isRead = entity.isRead,
                        keepUnread = preferences.keepUnread,
                    )
                if (eligible) {
                    val needsFullBodyKeywordCheck =
                        !resolution.resolvedByHigherPrecedenceRule &&
                            !rules.compiledKeywordRules.isEmpty &&
                            telephonyProviderGateway != null &&
                            entity.providerMessageId != null
                    if (needsFullBodyKeywordCheck) {
                        pendingRescueCandidates +=
                            PendingKeywordRescueCandidate(
                                entity = entity,
                                resolution = resolution,
                                isBlocked = isBlocked,
                                isTrustedSender = isTrustedSender,
                                threadAutoDeleteWindowMillis = threadAutoDeleteWindowMillis,
                            )
                    } else {
                        expiredCandidates +=
                            ExpiredCandidate(
                                messageMetaId = entity.messageMetaId,
                                protocol = entity.protocol,
                                providerMessageId = entity.providerMessageId,
                            )
                    }
                } else if (preferences.keepUnread && !entity.isRead) {
                    skippedUnreadCount++
                }
            }

            if (pendingRescueCandidates.isNotEmpty() && telephonyProviderGateway != null) {
                expiredCandidates +=
                    resolveUnrescuedCandidates(
                        pendingCandidates = pendingRescueCandidates,
                        gateway = telephonyProviderGateway,
                        compiledKeywordRules = rules.compiledKeywordRules,
                        preferences = preferences,
                        now = now,
                    )
            }

            val last = page.last()
            if (last.timestampMillis == cursorTimestampMillis && last.messageMetaId == cursorMessageMetaId) {
                break
            }
            cursorTimestampMillis = last.timestampMillis
            cursorMessageMetaId = last.messageMetaId
            if (page.size < PAGE_SIZE) break
        }

        var movedToTrashCount = 0
        for (chunk in expiredCandidates.chunked(TRASH_BATCH_SIZE)) {
            if (!isSmsRoleHeld()) break
            val eligibleMetaIds =
                if (preferences.keepUnread && telephonyProviderGateway != null) {
                    filterOutLiveUnreadCandidates(chunk, telephonyProviderGateway)
                } else {
                    chunk.map { it.messageMetaId }
                }
            skippedUnreadCount += chunk.size - eligibleMetaIds.size
            if (eligibleMetaIds.isNotEmpty()) {
                val moved = vaultTrashStateMachine.moveToTrash(eligibleMetaIds)
                movedToTrashCount += moved.size
            }
        }

        return RetentionCleanupReport(
            scannedCount = scannedCount,
            movedToTrashCount = movedToTrashCount,
            skippedStarredCount = skippedStarredCount,
            skippedPinnedCount = skippedPinnedCount,
            skippedUnreadCount = skippedUnreadCount,
        )
    }

    internal suspend fun loadRuleSnapshot(): CleanupRuleSnapshot {
        val starredIds = starredMessageDao.getStarredMessageIds().toHashSet()
        val pinnedIds = pinnedMessageDao?.getPinnedMessageIds().orEmpty().toHashSet()
        val blockRuleSnapshot = blockRuleMatcher.loadCompiledSnapshot()
        val fallbackTrustedSenders =
            if (!blockRuleSnapshot.hasTrustedSenders && trustedSenderDao != null) {
                trustedSenderDao.getAll()
            } else {
                emptyList()
            }
        val scopedRulesBySender =
            scopedMoveRuleDao
                ?.getAllRules()
                .orEmpty()
                .mapNotNull { runCatching { it.toModel() }.getOrNull() }
                .groupBy { it.normalizedSender.uppercase(Locale.ROOT) }
        val compiledKeywordRules =
            KeywordSortingRuleMatcher.compile(
                keywordSortingRuleDao
                    ?.getEnabledSnapshot()
                    .orEmpty()
                    .map { it.toMatchSpec() },
            )
        return CleanupRuleSnapshot(
            starredIds = starredIds,
            pinnedIds = pinnedIds,
            blockRuleSnapshot = blockRuleSnapshot,
            fallbackTrustedSenders = fallbackTrustedSenders,
            scopedRulesBySender = scopedRulesBySender,
            compiledKeywordRules = compiledKeywordRules,
        )
    }

    @Suppress("CyclomaticComplexMethod")
    internal fun resolveCategory(
        entity: MessageMetaEntity,
        audit: ClassificationAuditEntity?,
        singleOverride: SingleMessageOverrideEntity?,
        rules: CleanupRuleSnapshot,
    ): CategoryResolution {
        val auditLabels = parseAuditLabels(audit)
        val hasOtpLabel = MessageLabel.OTP in auditLabels
        val hasOtpRetentionGuard = audit?.passbookEligible == true || auditLabels.any { it in OTP_RETENTION_EXEMPT_LABELS }
        val header = TraiHeaderParser.parse(entity.address)
        val hasProtectedAnchor = hasProtectedAnchor(header.suffix, audit, hasOtpLabel, hasOtpRetentionGuard)

        val overrideCategory = parseSmsCategory(singleOverride?.targetCategory)
        if (overrideCategory != null) {
            val isSingleOverrideRescue = overrideCategory != SmsCategory.PROMOTIONS && overrideCategory != SmsCategory.SPAM
            return CategoryResolution(
                effectiveCategory = overrideCategory,
                hasOtpLabel = hasOtpLabel,
                isOtpRetentionExempt = hasOtpRetentionGuard || isSingleOverrideRescue,
                hasNonSpamOverride = overrideCategory != SmsCategory.SPAM,
                resolvedByHigherPrecedenceRule = true,
                hasProtectedAnchor = hasProtectedAnchor,
            )
        }

        if (rules.scopedRulesBySender.isNotEmpty()) {
            val senderRules = rules.scopedRulesBySender[header.normalizedSender.uppercase(Locale.ROOT)].orEmpty()
            val templateHash = audit?.normalizedTemplateHash.orEmpty()
            val matchingScopedRule =
                senderRules.firstOrNull { rule ->
                    templateHash.isNotEmpty() &&
                        rule.scope == RuleScope.SIMILAR_MESSAGES &&
                        rule.intentLabels == auditLabels &&
                        rule.normalizedTemplateHash == templateHash
                } ?: senderRules.firstOrNull { !hasOtpLabel && it.scope == RuleScope.ALL_NON_OTP }
            if (matchingScopedRule != null) {
                return CategoryResolution(
                    effectiveCategory = applyProtectedAnchorGuard(matchingScopedRule.targetCategory, hasProtectedAnchor),
                    hasOtpLabel = hasOtpLabel,
                    isOtpRetentionExempt = hasOtpRetentionGuard,
                    hasNonSpamOverride = false,
                    resolvedByHigherPrecedenceRule = true,
                    hasProtectedAnchor = hasProtectedAnchor,
                )
            }
        }

        val matchedKeywordRule = rules.compiledKeywordRules.findFirstMatch(entity.previewSummary)
        val effectiveCategory =
            matchedKeywordRule?.let { applyProtectedAnchorGuard(it.targetCategory, hasProtectedAnchor) }
                ?: parseSmsCategory(audit?.category)
        return CategoryResolution(
            effectiveCategory = effectiveCategory,
            hasOtpLabel = hasOtpLabel,
            isOtpRetentionExempt = hasOtpRetentionGuard,
            hasNonSpamOverride = false,
            resolvedByHigherPrecedenceRule = false,
            hasProtectedAnchor = hasProtectedAnchor,
        )
    }

    private suspend fun loadActiveThreadTimers(): Map<String, Long> =
        threadAutoDeleteDao
            ?.getAll()
            .orEmpty()
            .mapNotNull { entity ->
                val window = entity.toWindow()
                if (window.isEnabled) entity.threadKey to window.retentionMillis else null
            }.toMap()

    private fun resolveThreadAutoDeleteWindowMillis(
        entity: MessageMetaEntity,
        activeThreadTimers: Map<String, Long>,
    ): Long? {
        if (activeThreadTimers.isEmpty()) return null
        val candidateKeys =
            SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                threadId = entity.threadId,
                senderAddress = entity.address,
                includeSenderKeysWithThreadId = true,
                includeLowercaseRawSender = true,
            )
        for (key in candidateKeys) {
            val windowMillis = activeThreadTimers[key]
            if (windowMillis != null && windowMillis > 0L) {
                return windowMillis
            }
        }
        return null
    }

    @Suppress("LongParameterList")
    private fun resolveEffectiveRetentionWindowMillis(
        entity: MessageMetaEntity,
        hasOtpLabel: Boolean,
        isOtpRetentionExempt: Boolean,
        effectiveCategory: SmsCategory?,
        isBlocked: Boolean,
        isTrustedSender: Boolean,
        hasNonSpamOverride: Boolean,
        preferences: RetentionPreferences,
        threadAutoDeleteWindowMillis: Long? = null,
    ): Long? {
        if (entity.storageState != MessageStorageState.PROVIDER_BACKED) return null

        val candidateWindows = ArrayList<Long>(5)

        fun addWindow(millis: Long) {
            if (millis > 0L) candidateWindows += millis
        }
        if (hasOtpLabel && !isOtpRetentionExempt) {
            addWindow(preferences.otp.retentionMillis)
        }
        if (isBlocked && !isTrustedSender && !hasNonSpamOverride) {
            addWindow(preferences.blocked.retentionMillis)
        }
        if (effectiveCategory == SmsCategory.PROMOTIONS) {
            addWindow(preferences.promotions.retentionMillis)
        } else if (effectiveCategory == SmsCategory.SPAM && !isTrustedSender && !hasNonSpamOverride) {
            addWindow(preferences.spam.retentionMillis)
        }
        if (threadAutoDeleteWindowMillis != null) {
            addWindow(threadAutoDeleteWindowMillis)
        }
        return candidateWindows.minOrNull()
    }

    internal fun resolveUnrescuedCandidates(
        pendingCandidates: List<PendingKeywordRescueCandidate>,
        gateway: TelephonyProviderGateway,
        compiledKeywordRules: CompiledKeywordRuleMatcher,
        preferences: RetentionPreferences,
        now: EpochMillis,
    ): List<ExpiredCandidate> {
        if (!isSmsRoleHeld()) {
            return pendingCandidates.map { it.toExpiredCandidate() }
        }
        val smsIds = distinctProviderIds(pendingCandidates, MessageProtocol.SMS)
        val mmsIds = distinctProviderIds(pendingCandidates, MessageProtocol.MMS)
        val smsEnvelopesById =
            if (smsIds.isEmpty()) emptyMap() else gateway.readSmsEnvelopesByIds(smsIds).associateBy { it.originalProviderId }
        val mmsRecordsById =
            if (mmsIds.isEmpty()) emptyMap() else gateway.readMmsRecordsByIds(mmsIds).associateBy { it.pdu.originalPduId }

        return pendingCandidates
            .filterNot { candidate ->
                val fullBody = candidate.extractFullBody(smsEnvelopesById, mmsRecordsById)
                val matchedRule =
                    if (fullBody == null || fullBody == candidate.entity.previewSummary) {
                        null
                    } else {
                        compiledKeywordRules.findFirstMatch(fullBody)
                    }
                val guardedCategory =
                    matchedRule?.let { applyProtectedAnchorGuard(it.targetCategory, candidate.resolution.hasProtectedAnchor) }
                if (guardedCategory == null || guardedCategory == candidate.resolution.effectiveCategory) {
                    false
                } else {
                    val updatedWindowMillis =
                        resolveEffectiveRetentionWindowMillis(
                            entity = candidate.entity,
                            hasOtpLabel = candidate.resolution.hasOtpLabel,
                            isOtpRetentionExempt = candidate.resolution.isOtpRetentionExempt,
                            effectiveCategory = guardedCategory,
                            isBlocked = candidate.isBlocked,
                            isTrustedSender = candidate.isTrustedSender,
                            hasNonSpamOverride = candidate.resolution.hasNonSpamOverride,
                            preferences = preferences,
                            threadAutoDeleteWindowMillis = candidate.threadAutoDeleteWindowMillis,
                        )
                    updatedWindowMillis == null ||
                        !RetentionPolicy.isEligibleForCleanup(
                            messageTimestamp = EpochMillis(candidate.entity.timestampMillis),
                            now = now,
                            retentionWindowMillis = updatedWindowMillis,
                            isStarred = false,
                            isRead = candidate.entity.isRead,
                            keepUnread = preferences.keepUnread,
                        )
                }
            }.map { it.toExpiredCandidate() }
    }

    internal fun filterOutLiveUnreadCandidates(
        candidates: List<ExpiredCandidate>,
        gateway: TelephonyProviderGateway,
    ): List<Long> {
        val smsIds = candidates.filter { it.protocol == MessageProtocol.SMS }.mapNotNull { it.providerMessageId }
        val mmsIds = candidates.filter { it.protocol == MessageProtocol.MMS }.mapNotNull { it.providerMessageId }
        val liveSmsById = fetchLiveMetadataById(smsIds) { gateway.listSmsMetadataByIds(it) }
        val liveMmsById = fetchLiveMetadataById(mmsIds) { gateway.listMmsMetadataByIds(it) }
        return candidates
            .filter { isCandidateEligibleForRetention(it, liveSmsById, liveMmsById) }
            .map { it.messageMetaId }
    }

    private fun fetchLiveMetadataById(
        ids: List<Long>,
        loader: (Collection<Long>) -> List<ProviderMessageMetadata>,
    ): Map<Long, ProviderMessageMetadata>? {
        if (ids.isEmpty()) return emptyMap()
        return runCatching { loader(ids).associateBy { it.providerId } }
            .onFailure { throwable -> if (throwable is CancellationException) throw throwable }
            .getOrNull()
    }

    private fun isCandidateEligibleForRetention(
        candidate: ExpiredCandidate,
        liveSmsById: Map<Long, ProviderMessageMetadata>?,
        liveMmsById: Map<Long, ProviderMessageMetadata>?,
    ): Boolean {
        val providerId = candidate.providerMessageId ?: return true
        val liveMap =
            when (candidate.protocol) {
                MessageProtocol.SMS -> liveSmsById
                MessageProtocol.MMS -> liveMmsById
            } ?: return false
        val liveMeta = liveMap[providerId]
        return liveMeta == null || liveMeta.isRead
    }

    internal companion object {
        const val PAGE_SIZE = 250
        const val TRASH_BATCH_SIZE = 50
        const val ON_DEMAND_DEFAULT_PROMO_DAYS = 7
        const val ON_DEMAND_DEFAULT_OTP_DAYS = 1
        val FINANCIAL_LEDGER_LABELS =
            setOf(
                MessageLabel.FINANCIAL_TRANSACTION,
                MessageLabel.DEBIT,
                MessageLabel.CREDIT,
                MessageLabel.REFUND,
            )
        val OTP_RETENTION_EXEMPT_LABELS =
            FINANCIAL_LEDGER_LABELS +
                setOf(
                    MessageLabel.SECURITY_ALERT,
                    MessageLabel.MANDATE,
                    MessageLabel.BALANCE_UPDATE,
                    MessageLabel.DELIVERY,
                    MessageLabel.TRAVEL,
                )

        private fun distinctProviderIds(
            candidates: List<PendingKeywordRescueCandidate>,
            protocol: MessageProtocol,
        ): List<Long> =
            candidates
                .asSequence()
                .filter { it.entity.protocol == protocol }
                .mapNotNull { it.entity.providerMessageId }
                .distinct()
                .toList()
    }
}

private data class ScopedCleanupEvaluation(
    val candidates: List<RetentionCleanupCoordinator.ExpiredCandidate>,
    val sparedStarredCount: Int,
    val sparedPinnedCount: Int,
    val sparedUnreadCount: Int,
    val activeWindowDays: Int,
    val keepUnread: Boolean,
)

suspend fun RetentionCleanupCoordinator.previewScopedCleanup(scope: OnDemandCleanupScope): ScopedCleanupPreview {
    val roleHeld = isSmsRoleHeld()
    val evaluation =
        evaluateScopedCleanupCandidates(
            scope = scope,
            allowLiveProviderRead = roleHeld,
        )
    return ScopedCleanupPreview(
        scope = scope,
        eligibleCount = evaluation.candidates.size,
        sparedStarredCount = evaluation.sparedStarredCount,
        sparedPinnedCount = evaluation.sparedPinnedCount,
        sparedUnreadCount = evaluation.sparedUnreadCount,
        activeWindowDays = evaluation.activeWindowDays,
        skippedNoRole = !roleHeld,
    )
}

suspend fun RetentionCleanupCoordinator.runScopedCleanup(scope: OnDemandCleanupScope): ScopedCleanupExecutionResult {
    if (!isSmsRoleHeld()) {
        return ScopedCleanupExecutionResult(
            scope = scope,
            skippedNoRole = true,
        )
    }
    val evaluation =
        evaluateScopedCleanupCandidates(
            scope = scope,
            allowLiveProviderRead = true,
        )
    var sparedUnreadCount = evaluation.sparedUnreadCount
    val movedMetaIds = ArrayList<Long>(evaluation.candidates.size)
    for (chunk in evaluation.candidates.chunked(RetentionCleanupCoordinator.TRASH_BATCH_SIZE)) {
        if (!isSmsRoleHeld()) break
        val eligibleMetaIds =
            if (evaluation.keepUnread && telephonyProviderGateway != null) {
                filterOutLiveUnreadCandidates(chunk, telephonyProviderGateway)
            } else {
                chunk.map { it.messageMetaId }
            }
        sparedUnreadCount += chunk.size - eligibleMetaIds.size
        if (eligibleMetaIds.isNotEmpty()) {
            val moved = vaultTrashStateMachine.moveToTrash(eligibleMetaIds)
            movedMetaIds.addAll(moved.map { it.messageMetaId })
        }
    }
    return ScopedCleanupExecutionResult(
        scope = scope,
        movedMetaIds = movedMetaIds,
        sparedStarredCount = evaluation.sparedStarredCount,
        sparedPinnedCount = evaluation.sparedPinnedCount,
        sparedUnreadCount = sparedUnreadCount,
    )
}

@Suppress("CyclomaticComplexMethod", "LongMethod", "NestedBlockDepth")
private suspend fun RetentionCleanupCoordinator.evaluateScopedCleanupCandidates(
    scope: OnDemandCleanupScope,
    allowLiveProviderRead: Boolean,
): ScopedCleanupEvaluation {
    val preferences = retentionPreferencesStore.getPreferences()
    val (windowMillis, activeWindowDays) = resolveOnDemandWindow(scope, preferences)
    val now = EpochMillis(clockMillis())
    val cutoffMillis = RetentionPolicy.computeCutoff(now, windowMillis)?.value ?: 0L
    if (cutoffMillis <= 0L) {
        return ScopedCleanupEvaluation(
            candidates = emptyList(),
            sparedStarredCount = 0,
            sparedPinnedCount = 0,
            sparedUnreadCount = 0,
            activeWindowDays = activeWindowDays,
            keepUnread = preferences.keepUnread,
        )
    }
    val scopedPreferences =
        when (scope) {
            OnDemandCleanupScope.PROMOTIONS ->
                RetentionPreferences(
                    promotions =
                        if (preferences.promotions != FolderRetentionWindow.OFF) {
                            preferences.promotions
                        } else {
                            FolderRetentionWindow.DAYS_7
                        },
                    keepUnread = preferences.keepUnread,
                    recycleBin = preferences.recycleBin,
                )
            OnDemandCleanupScope.EXPIRED_OTPS ->
                RetentionPreferences(
                    otp =
                        if (preferences.otp != OtpRetentionWindow.OFF) {
                            preferences.otp
                        } else {
                            OtpRetentionWindow.DAYS_1
                        },
                    keepUnread = preferences.keepUnread,
                    recycleBin = preferences.recycleBin,
                )
        }
    val rules = loadRuleSnapshot()
    var cursorTimestampMillis = 0L
    var cursorMessageMetaId = 0L
    var sparedStarredCount = 0
    var sparedPinnedCount = 0
    var sparedUnreadCount = 0
    val expiredCandidates = ArrayList<RetentionCleanupCoordinator.ExpiredCandidate>()

    while (true) {
        val page =
            boundedMessageQueryDao.getProviderBackedPageUpToTimestamp(
                maxTimestampMillis = cutoffMillis,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorMessageMetaId = cursorMessageMetaId,
                limit = RetentionCleanupCoordinator.PAGE_SIZE,
            )
        if (page.isEmpty()) break

        val validRows =
            page.mapNotNull { entity ->
                if (entity.storageState != MessageStorageState.PROVIDER_BACKED || entity.timestampMillis <= 0L) {
                    null
                } else {
                    entity to entity.toDomainModel().canonicalMessageId()
                }
            }
        val distinctCanonicalIds = validRows.mapNotNull { it.second }.distinct()
        val auditsByCanonicalId =
            if (distinctCanonicalIds.isEmpty()) {
                emptyMap()
            } else {
                classificationAuditDao
                    .getByMessageIdsChunked(distinctCanonicalIds)
                    .associateBy { it.messageId }
            }
        val overridesByCanonicalId =
            if (distinctCanonicalIds.isEmpty() || singleMessageOverrideDao == null) {
                emptyMap()
            } else {
                singleMessageOverrideDao
                    .getByMessageIdsChunked(distinctCanonicalIds)
                    .associateBy { it.messageId }
            }
        val pendingRescueCandidates = ArrayList<RetentionCleanupCoordinator.PendingKeywordRescueCandidate>()

        for ((entity, canonicalId) in validRows) {
            val audit = canonicalId?.let { auditsByCanonicalId[it] }
            val singleOverride = canonicalId?.let { overridesByCanonicalId[it] }
            val resolution = resolveCategory(entity, audit, singleOverride, rules)
            if (!matchesOnDemandScope(scope, resolution)) continue

            val isStarred = canonicalId != null && canonicalId in rules.starredIds
            if (isStarred) {
                sparedStarredCount++
                continue
            }
            val isPinned = canonicalId != null && canonicalId in rules.pinnedIds
            if (isPinned) {
                sparedPinnedCount++
                continue
            }
            val eligible =
                RetentionPolicy.isEligibleForCleanup(
                    messageTimestamp = EpochMillis(entity.timestampMillis),
                    now = now,
                    retentionWindowMillis = windowMillis,
                    isStarred = false,
                    isRead = entity.isRead,
                    keepUnread = scopedPreferences.keepUnread,
                )
            if (eligible) {
                val needsFullBodyKeywordCheck =
                    allowLiveProviderRead &&
                        !resolution.resolvedByHigherPrecedenceRule &&
                        !rules.compiledKeywordRules.isEmpty &&
                        telephonyProviderGateway != null &&
                        entity.providerMessageId != null
                if (needsFullBodyKeywordCheck) {
                    pendingRescueCandidates +=
                        RetentionCleanupCoordinator.PendingKeywordRescueCandidate(
                            entity = entity,
                            resolution = resolution,
                            isBlocked = false,
                            isTrustedSender = false,
                            threadAutoDeleteWindowMillis = null,
                        )
                } else {
                    expiredCandidates +=
                        RetentionCleanupCoordinator.ExpiredCandidate(
                            messageMetaId = entity.messageMetaId,
                            protocol = entity.protocol,
                            providerMessageId = entity.providerMessageId,
                        )
                }
            } else if (scopedPreferences.keepUnread && !entity.isRead) {
                sparedUnreadCount++
            }
        }

        if (pendingRescueCandidates.isNotEmpty() && allowLiveProviderRead && telephonyProviderGateway != null) {
            expiredCandidates +=
                resolveUnrescuedCandidates(
                    pendingCandidates = pendingRescueCandidates,
                    gateway = telephonyProviderGateway,
                    compiledKeywordRules = rules.compiledKeywordRules,
                    preferences = scopedPreferences,
                    now = now,
                )
        }

        val last = page.last()
        if (last.timestampMillis == cursorTimestampMillis && last.messageMetaId == cursorMessageMetaId) {
            break
        }
        cursorTimestampMillis = last.timestampMillis
        cursorMessageMetaId = last.messageMetaId
        if (page.size < RetentionCleanupCoordinator.PAGE_SIZE) break
    }

    return ScopedCleanupEvaluation(
        candidates = expiredCandidates,
        sparedStarredCount = sparedStarredCount,
        sparedPinnedCount = sparedPinnedCount,
        sparedUnreadCount = sparedUnreadCount,
        activeWindowDays = activeWindowDays,
        keepUnread = scopedPreferences.keepUnread,
    )
}

private fun resolveOnDemandWindow(
    scope: OnDemandCleanupScope,
    preferences: RetentionPreferences,
): Pair<Long, Int> =
    when (scope) {
        OnDemandCleanupScope.PROMOTIONS -> {
            val window =
                if (preferences.promotions != FolderRetentionWindow.OFF) {
                    preferences.promotions
                } else {
                    FolderRetentionWindow.DAYS_7
                }
            window.retentionMillis to (window.days ?: RetentionCleanupCoordinator.ON_DEMAND_DEFAULT_PROMO_DAYS)
        }
        OnDemandCleanupScope.EXPIRED_OTPS -> {
            val window =
                if (preferences.otp != OtpRetentionWindow.OFF) {
                    preferences.otp
                } else {
                    OtpRetentionWindow.DAYS_1
                }
            window.retentionMillis to (window.days ?: RetentionCleanupCoordinator.ON_DEMAND_DEFAULT_OTP_DAYS)
        }
    }

private fun matchesOnDemandScope(
    scope: OnDemandCleanupScope,
    resolution: RetentionCleanupCoordinator.CategoryResolution,
): Boolean =
    when (scope) {
        OnDemandCleanupScope.PROMOTIONS -> resolution.effectiveCategory == SmsCategory.PROMOTIONS
        OnDemandCleanupScope.EXPIRED_OTPS -> resolution.hasOtpLabel && !resolution.isOtpRetentionExempt
    }

private const val SAFETY_GUARD_RULE_SUFFIX = ".safety_guard"

private fun parseAuditLabels(audit: ClassificationAuditEntity?): Set<MessageLabel> =
    audit
        ?.labelsCsv
        ?.takeIf { it.isNotBlank() }
        ?.split(',')
        ?.mapNotNull { runCatching { MessageLabel.valueOf(it.trim().uppercase(Locale.ROOT)) }.getOrNull() }
        ?.toSet()
        .orEmpty()

private fun parseSmsCategory(rawCategory: String?): SmsCategory? =
    rawCategory?.let { runCatching { SmsCategory.valueOf(it.trim().uppercase(Locale.ROOT)) }.getOrNull() }

private fun hasProtectedAnchor(
    headerSuffix: TraiSuffix,
    audit: ClassificationAuditEntity?,
    hasOtpLabel: Boolean,
    hasOtpRetentionGuard: Boolean,
): Boolean {
    val auditSuffix =
        audit?.traiSuffix?.let {
            runCatching { TraiSuffix.valueOf(it.trim().uppercase(Locale.ROOT)) }.getOrNull()
        }
    val isPromotionalCapped = headerSuffix == TraiSuffix.P || auditSuffix == TraiSuffix.P
    if (isPromotionalCapped) return false
    return hasOtpRetentionGuard ||
        hasOtpLabel ||
        audit?.winningRuleId?.endsWith(SAFETY_GUARD_RULE_SUFFIX) == true
}

private fun applyProtectedAnchorGuard(
    targetCategory: SmsCategory,
    hasProtectedAnchor: Boolean,
): SmsCategory =
    if (hasProtectedAnchor && targetCategory != SmsCategory.TRANSACTIONS) {
        SmsCategory.TRANSACTIONS
    } else {
        targetCategory
    }

/**
 * Daily background `WorkManager` worker enforcing user-configured auto-delete retention windows
 * by moving expired `PROVIDER_BACKED` rows to the encrypted 30-day Recycle Bin (`TRASH_OWNED`).
 */
class RetentionCleanupWorker(
    appContext: Context,
    params: WorkerParameters,
    private val injectedCoordinator: RetentionCleanupCoordinator? = null,
) : CoroutineWorker(appContext, params) {
    constructor(
        appContext: Context,
        params: WorkerParameters,
    ) : this(appContext, params, null)

    override suspend fun doWork(): Result {
        val overrideCoordinator = testCoordinatorOverride
        if (overrideCoordinator != null) {
            overrideCoordinator.runCleanup()
            return Result.success()
        }

        val coordinator = injectedCoordinator ?: return Result.retry()
        return try {
            coordinator.runCleanup()
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "privatesms_retention_daily_cleanup"
        const val ONE_TIME_WORK_NAME = "privatesms_retention_manual_cleanup"

        @Volatile
        var testCoordinatorOverride: RetentionCleanupCoordinator? = null

        fun scheduleDailyCleanup(context: Context) {
            val request =
                PeriodicWorkRequestBuilder<RetentionCleanupWorker>(24, TimeUnit.HOURS)
                    .setConstraints(
                        Constraints
                            .Builder()
                            .setRequiresBatteryNotLow(true)
                            .build(),
                    ).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun enqueueOneTimeCleanup(context: Context) {
            val request = OneTimeWorkRequestBuilder<RetentionCleanupWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }
}

/**
 * Hilt-backed [WorkerFactory] constructing [RetentionCleanupWorker] lazily so SQLCipher
 * is only opened when WorkManager actually executes the retention job.
 */
@Singleton
@Suppress("LongParameterList")
class RetentionCleanupWorkerFactory
    @Inject
    constructor(
        private val accessGuard: Lazy<TelephonyAccessGuard>,
        private val retentionPreferencesStore: Lazy<RetentionPreferencesStore>,
        private val boundedMessageQueryDao: Lazy<BoundedMessageQueryDao>,
        private val classificationAuditDao: Lazy<ClassificationAuditDao>,
        private val starredMessageDao: Lazy<StarredMessageDao>,
        private val blockRuleMatcher: Lazy<BlockRuleMatcher>,
        private val vaultTrashStateMachine: Lazy<VaultTrashStateMachine>,
        private val singleMessageOverrideDao: Lazy<SingleMessageOverrideDao>,
        private val trustedSenderDao: Lazy<TrustedSenderDao>,
        private val scopedMoveRuleDao: Lazy<ScopedMoveRuleDao>,
        private val keywordSortingRuleDao: Lazy<KeywordSortingRuleDao>,
        private val telephonyProviderGateway: Lazy<TelephonyProviderGateway>,
        private val pinnedMessageDao: Lazy<PinnedMessageDao>,
        private val threadAutoDeleteDao: Lazy<ThreadAutoDeleteDao>,
        private val contactsResolver: Lazy<ContactsResolver>,
    ) : WorkerFactory() {
        fun createCoordinator(): RetentionCleanupCoordinator {
            val guard = accessGuard.get()
            return RetentionCleanupCoordinator(
                isSmsRoleHeld = { guard.canAcceptInboundCustody() },
                retentionPreferencesStore = retentionPreferencesStore.get(),
                boundedMessageQueryDao = boundedMessageQueryDao.get(),
                classificationAuditDao = classificationAuditDao.get(),
                starredMessageDao = starredMessageDao.get(),
                blockRuleMatcher = blockRuleMatcher.get(),
                vaultTrashStateMachine = vaultTrashStateMachine.get(),
                singleMessageOverrideDao = singleMessageOverrideDao.get(),
                trustedSenderDao = trustedSenderDao.get(),
                scopedMoveRuleDao = scopedMoveRuleDao.get(),
                keywordSortingRuleDao = keywordSortingRuleDao.get(),
                telephonyProviderGateway = telephonyProviderGateway.get(),
                pinnedMessageDao = pinnedMessageDao.get(),
                threadAutoDeleteDao = threadAutoDeleteDao.get(),
                contactsResolver = contactsResolver.get(),
            )
        }

        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters,
        ): ListenableWorker? {
            if (workerClassName != RetentionCleanupWorker::class.java.name) {
                return null
            }
            return RetentionCleanupWorker(
                appContext = appContext,
                params = workerParameters,
                injectedCoordinator = createCoordinator(),
            )
        }
    }

@Module
@InstallIn(SingletonComponent::class)
object RetentionCleanupModule {
    @Provides
    @Singleton
    fun provideRetentionCleanupTrigger(
        @ApplicationContext context: Context,
    ): RetentionCleanupTrigger =
        RetentionCleanupTrigger {
            RetentionCleanupWorker.enqueueOneTimeCleanup(context)
        }
}

private fun resolveShortestActiveWindowMillis(
    preferences: RetentionPreferences,
    activeThreadTimers: Map<String, Long>,
): Long? {
    var minWindow = Long.MAX_VALUE

    fun consider(millis: Long) {
        if (millis > 0L && millis < minWindow) {
            minWindow = millis
        }
    }
    consider(preferences.otp.retentionMillis)
    consider(preferences.promotions.retentionMillis)
    consider(preferences.blocked.retentionMillis)
    consider(preferences.spam.retentionMillis)
    for (windowMillis in activeThreadTimers.values) {
        consider(windowMillis)
    }
    return minWindow.takeIf { it != Long.MAX_VALUE }
}
