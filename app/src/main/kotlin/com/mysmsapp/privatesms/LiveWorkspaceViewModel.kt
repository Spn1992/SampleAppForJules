package com.mysmsapp.privatesms

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.map
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.IndexedMessageDao
import com.mysmsapp.privatesms.core.database.IndexedMessageEntity
import com.mysmsapp.privatesms.core.database.IndexedThreadRow
import com.mysmsapp.privatesms.core.database.IndexingCheckpointEntity
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.GeneralSmartReminder
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.OtpCardModel
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScamSeverity
import com.mysmsapp.privatesms.core.model.ScamSignalResult
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SingleMessageOverride
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.InboxIndexingScheduler
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.mysmsapp.privatesms.pipeline.MessageIntelligencePipeline
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class LiveConversationPayload(
    val threadKey: String,
    val senderAddress: String,
    val messages: List<EvaluatedSmsMessage>,
    val scamSignals: Map<String, ScamSignalResult>,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LiveWorkspaceViewModel @Inject constructor(
    private val indexedMessageDao: IndexedMessageDao,
    private val pipeline: MessageIntelligencePipeline,
    private val indexingScheduler: InboxIndexingScheduler,
    private val telephonyAccessGuard: TelephonyAccessGuard,
) : ViewModel() {

    private val selectedTabFlow = MutableStateFlow(InboxFilterTab.ALL_MESSAGES)
    private val searchQueryFlow = MutableStateFlow("")

    val sortingState: StateFlow<InboxSortingState> = indexedMessageDao.observeCheckpoint()
        .map { checkpoint -> mapCheckpointToSortingState(checkpoint) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = InboxSortingState.UpToDate(categorizedMessages = 0),
        )

    val pagedThreads: Flow<PagingData<InboxThreadSummary>> = selectedTabFlow
        .flatMapLatest { tab ->
            Pager(
                config = PagingConfig(
                    pageSize = 40,
                    prefetchDistance = 12,
                    enablePlaceholders = false,
                ),
                pagingSourceFactory = {
                    when (tab) {
                        InboxFilterTab.ALL_MESSAGES -> indexedMessageDao.pagingAllThreads()
                        InboxFilterTab.PERSONAL -> indexedMessageDao.pagingPersonalThreads()
                        InboxFilterTab.TRANSACTIONS -> indexedMessageDao.pagingThreadsByCategory(SmsCategory.TRANSACTIONS.name)
                        InboxFilterTab.PROMOTIONS -> indexedMessageDao.pagingThreadsByCategory(SmsCategory.PROMOTIONS.name)
                        InboxFilterTab.STARRED -> indexedMessageDao.pagingStarredThreads()
                    }
                },
            ).flow.map { pagingData -> pagingData.map { it.toInboxThreadSummary() } }
        }
        .cachedIn(viewModelScope)

    val pagedSearchResults: Flow<PagingData<PassbookSmsRecord>> = searchQueryFlow
        .flatMapLatest { rawQuery ->
            val ftsQuery = buildSafeFtsQuery(rawQuery)
            Pager(
                config = PagingConfig(
                    pageSize = 40,
                    prefetchDistance = 12,
                    enablePlaceholders = false,
                ),
                pagingSourceFactory = {
                    if (ftsQuery.isBlank()) {
                        indexedMessageDao.pagingAllMessages()
                    } else {
                        indexedMessageDao.pagingSearchFts(ftsQuery)
                    }
                },
            ).flow.map { pagingData -> pagingData.map { it.toPassbookSmsRecord() } }
        }
        .cachedIn(viewModelScope)

    val recentOtps: StateFlow<List<OtpCardModel>> = indexedMessageDao
        .observeRecentOtps(sinceEpochMs = System.currentTimeMillis() - TEN_MINUTES_MS)
        .map { rows -> rows.map { it.toModel() } }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList(),
        )

    val generalReminders: StateFlow<List<GeneralSmartReminder>> = indexedMessageDao
        .observeAllReminders()
        .map { rows -> rows.map { it.toModel() } }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList(),
        )

    val liveMessages: StateFlow<List<PassbookSmsRecord>> = indexedMessageDao
        .observeAllMessages()
        .map { rows -> rows.map { it.toPassbookSmsRecord() } }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList(),
        )

    val passbookOverrides: StateFlow<Map<String, UserTransactionOverride>> = indexedMessageDao
        .observePassbookOverrides()
        .map { rows -> rows.associate { it.transactionId to it.toModel() } }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyMap(),
        )

    fun setSelectedTab(tab: InboxFilterTab) {
        selectedTabFlow.value = tab
    }

    fun setSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    fun refreshIndexing() {
        if (telephonyAccessGuard.canReadHistoricalTelephony()) {
            indexingScheduler.enqueueOrResumeIndexing()
            if (Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching { pipeline.runCheckpointedIndexPass() }
                }
            }
        } else {
            indexingScheduler.cancelIndexing()
        }
    }

    fun observeConversation(threadKey: String): Flow<LiveConversationPayload> =
        indexedMessageDao.observeThreadMessages(threadKey).map { rows ->
            val sender = rows.lastOrNull()?.senderAddress ?: threadKey
            val evaluated = rows.map { it.toEvaluatedSmsMessage() }
            val scamMap = rows.mapNotNull { row ->
                row.toScamSignalResult()?.let { row.messageId to it }
            }.toMap()
            LiveConversationPayload(
                threadKey = threadKey,
                senderAddress = sender,
                messages = evaluated,
                scamSignals = scamMap,
            )
        }

    fun applyScopedMove(
        threadKey: String,
        item: EvaluatedSmsMessage,
        destination: SmsCategory,
        scope: RuleScope,
    ) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            if (scope == RuleScope.JUST_THIS_MESSAGE) {
                pipeline.saveSingleMessageOverrideAndReclassify(
                    override = SingleMessageOverride(
                        messageId = item.sms.messageId,
                        targetCategory = destination,
                        updatedAtEpochMs = now,
                    ),
                    threadKey = threadKey,
                )
            } else {
                val normalizedSender = TraiHeaderParser.parse(item.sms.sender).normalizedSender
                val templateHash = SmsTemplateNormalizer.computeTemplateHash(item.sms.body)
                pipeline.saveScopedMoveRuleAndReclassify(
                    rule = ScopedMoveRule(
                        ruleId = "user-${UUID.randomUUID()}",
                        normalizedSender = normalizedSender,
                        displaySender = item.sms.sender,
                        scope = scope,
                        targetCategory = destination,
                        normalizedTemplateHash = templateHash,
                        intentLabels = item.decision.labels,
                        createdAtEpochMs = now,
                        updatedAtEpochMs = now,
                    ),
                    threadKey = threadKey,
                )
            }
        }
    }

    fun savePassbookOverride(override: UserTransactionOverride) {
        viewModelScope.launch {
            pipeline.savePassbookOverride(override)
        }
    }

    private fun mapCheckpointToSortingState(checkpoint: IndexingCheckpointEntity?): InboxSortingState {
        if (!telephonyAccessGuard.canReadHistoricalTelephony()) {
            return if (telephonyAccessGuard.canAcceptInboundCustody()) {
                InboxSortingState.BlockedUntilOnboardingComplete
            } else {
                InboxSortingState.PausedDefaultSmsRoleLost
            }
        }
        if (checkpoint == null) return InboxSortingState.UpToDate(categorizedMessages = 0)
        return when (checkpoint.status) {
            IndexingCheckpointEntity.STATUS_RUNNING -> InboxSortingState.SortingInBackground(
                processedMessages = checkpoint.processedCount,
                totalMessages = checkpoint.totalCount,
                rulePackVersion = checkpoint.activeRulePackVersion,
            )
            IndexingCheckpointEntity.STATUS_COMPLETED -> InboxSortingState.UpToDate(
                categorizedMessages = checkpoint.totalCount,
                rulePackVersion = checkpoint.activeRulePackVersion,
            )
            IndexingCheckpointEntity.STATUS_PAUSED_ROLE_LOST ->
                InboxSortingState.PausedDefaultSmsRoleLost
            IndexingCheckpointEntity.STATUS_BLOCKED_ONBOARDING ->
                InboxSortingState.BlockedUntilOnboardingComplete
            else -> InboxSortingState.UpToDate(
                categorizedMessages = checkpoint.processedCount,
                rulePackVersion = checkpoint.activeRulePackVersion,
            )
        }
    }

    companion object {
        private const val TEN_MINUTES_MS = 10L * 60L * 1_000L

        fun buildSafeFtsQuery(rawQuery: String): String {
            val tokens = rawQuery.trim()
                .split(Regex("\\s+"))
                .map { it.replace(Regex("[^A-Za-z0-9]"), "") }
                .filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return ""
            return tokens.joinToString(" ") { "$it*" }
        }
    }
}

private fun IndexedThreadRow.toInboxThreadSummary(): InboxThreadSummary {
    val cleanTitle = senderAddress.trim().ifBlank { "Unknown sender" }
    val initials = cleanTitle
        .split(Regex("[\\s\\-]+"))
        .filter { it.isNotBlank() }
        .take(2)
        .joinToString("") { it.first().uppercaseChar().toString() }
        .ifBlank { "?" }
    val formattedTime = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault())
        .format(java.util.Date(timestampEpochMs))
    return InboxThreadSummary(
        threadKey = threadKey,
        threadId = threadId,
        senderAddress = senderAddress,
        displayTitle = cleanTitle,
        avatarInitials = initials,
        snippet = body,
        isMms = isMms,
        mmsDownloadState = runCatching { MmsDownloadState.valueOf(mmsDownloadState) }
            .getOrDefault(MmsDownloadState.NOT_APPLICABLE),
        timestampEpochMs = timestampEpochMs,
        formattedTimestamp = formattedTime,
        unreadCount = unreadCount,
        simBadgeLabel = if (subId > 0) "SIM $subId" else null,
        isOtp = hasOtp,
        category = runCatching { SmsCategory.valueOf(category) }.getOrDefault(SmsCategory.GENERAL),
        isStarred = isStarred,
        hasPassbook = hasPassbook,
        hasTravel = hasTravel,
        scamLabel = scamLabel,
        latestMessageId = messageId,
        hasAutoPayNotice = AUTOPAY_NOTICE_REGEX.containsMatchIn(body),
    )
}

private val AUTOPAY_NOTICE_REGEX =
    Regex("""(?i)\b(will be debited|pre[- ]?debit|autopay|e[- ]?mandate)\b""")

private fun IndexedMessageEntity.toEvaluatedSmsMessage(): EvaluatedSmsMessage {
    val parsedCategory = runCatching { SmsCategory.valueOf(category) }
        .getOrDefault(SmsCategory.GENERAL)
    val parsedLabels = if (labelsCsv.isBlank()) {
        emptySet()
    } else {
        labelsCsv.split(",")
            .mapNotNull { token -> runCatching { MessageLabel.valueOf(token.trim()) }.getOrNull() }
            .toSet()
    }
    val sms = IncomingSms(
        messageId = messageId,
        sender = senderAddress,
        body = body,
        timestampEpochMs = timestampEpochMs,
    )
    val traiHeader = TraiHeaderParser.parse(senderAddress)
    val phishingBanner = if (
        traiHeader.suffix == TraiSuffix.P &&
        (
            scamLabel != null ||
                scamSeverity != ScamSeverity.NONE.name ||
                winningRuleId.contains("phish", ignoreCase = true)
            )
    ) {
        PhishingBanner(
            ruleId = winningRuleId,
            title = "Suspicious bank or OTP text on Promotional (-P) sender",
            description = scamExplanation ?: whySummary,
        )
    } else {
        null
    }
    val decision = ClassificationDecision(
        messageId = messageId,
        category = parsedCategory,
        labels = parsedLabels,
        transactionScore = if (parsedCategory == SmsCategory.TRANSACTIONS) 0.9 else 0.1,
        promotionScore = if (parsedCategory == SmsCategory.PROMOTIONS) 0.9 else 0.1,
        confidence = 0.9,
        traiHeader = traiHeader,
        phishingBanner = phishingBanner,
        passbookEligible = hasPassbook,
        normalizedTemplateHash = SmsTemplateNormalizer.computeTemplateHash(body),
        winningRuleId = winningRuleId,
        rulePackVersion = classifierRuleVersion,
        whyIsThisHere = WhyIsThisHereInfo(
            traiSuffix = traiHeader.suffix,
            traiSignalSummary = "Header: ${traiHeader.normalizedSender} (${traiHeader.suffix.name})",
            traiPriorWeight = 0.0,
            winningRuleId = winningRuleId,
            winningSignalSummary = whySummary,
            compactCardSummary = "$whySummary (Rule pack v$classifierRuleVersion)",
            passbookNote = if (hasPassbook) "Included in offline Passbook" else "Not a Passbook debit/credit",
        ),
    )
    val financialTransaction = if (hasPassbook) PassbookLedgerEngine().extractGated(sms, decision) else null
    return EvaluatedSmsMessage(
        sms = sms,
        decision = decision,
        financialTransaction = financialTransaction,
    )
}

private fun IndexedMessageEntity.toScamSignalResult(): ScamSignalResult? {
    val parsedSeverity = runCatching { ScamSeverity.valueOf(scamSeverity) }
        .getOrDefault(ScamSeverity.NONE)
    if (parsedSeverity == ScamSeverity.NONE || scamLabel.isNullOrBlank()) return null
    return ScamSignalResult(
        messageId = messageId,
        severity = parsedSeverity,
        categoryLabel = scamLabel ?: "Scam Warning",
        title = scamTitle ?: "Scam Shield Warning",
        explanation = scamExplanation ?: "Suspicious message detected on-device.",
        matchedRuleIds = scamRuleIdsCsv.split(",").filter { it.isNotBlank() },
        rulePackVersion = scamRuleVersion ?: MessageIntelligencePipeline.DEFAULT_RULE_PACK_VERSION,
        unknownSenderLinksDisabled = unknownSenderLinksDisabled,
        extractedUrls = scamUrlsCsv.split("|").filter { it.isNotBlank() },
    )
}
