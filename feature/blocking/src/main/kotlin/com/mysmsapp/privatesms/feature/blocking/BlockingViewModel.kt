package com.mysmsapp.privatesms.feature.blocking

import android.net.Uri
import android.telephony.SubscriptionManager
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistReadResult
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistUnavailableReason
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

sealed interface BlockingTextResource {
    data class Plain(
        @StringRes val resId: Int,
    ) : BlockingTextResource

    data class WithArg(
        @StringRes val resId: Int,
        val arg: String,
    ) : BlockingTextResource

    data class WithRuleType(
        @StringRes val resId: Int,
        val ruleType: BlockRuleType,
    ) : BlockingTextResource

    data class WithRuleKind(
        @StringRes val resId: Int,
        val ruleKind: BlockingRuleKind,
    ) : BlockingTextResource

    data class Plural(
        @PluralsRes val resId: Int,
        val quantity: Int,
    ) : BlockingTextResource

    data class BulkBlockSummary(
        val newlyBlockedCount: Int,
        val alreadyBlockedCount: Int,
        val skippedInvalidCount: Int,
    ) : BlockingTextResource

    data class SystemSyncSummary(
        val importedCount: Int,
        val pushedCount: Int,
        val pushFailedCount: Int,
    ) : BlockingTextResource

    data class StarterPackAppliedSummary(
        val packId: StarterSpamPackId,
        val addedRulesCount: Int,
        val duplicateCount: Int,
        val reEnabledRulesCount: Int = 0,
    ) : BlockingTextResource

    data class StarterPackUndone(
        val packId: StarterSpamPackId,
        val removedRulesCount: Int,
        val reEnabledRevertedCount: Int = 0,
        val appliedPackCount: Int = 1,
    ) : BlockingTextResource
}

data class PendingSenderBlockUndo(
    val createdRuleIds: List<String>,
    val reEnabledRuleIds: List<String>,
    val singleSenderDisplay: String? = null,
    val bannerMessage: String? = null,
    val bannerRes: BlockingTextResource? = null,
) {
    val totalAffectedCount: Int
        get() = createdRuleIds.size + reEnabledRuleIds.size
}

data class PendingBulkDeleteRulesUndo(
    val deletedRules: List<BlockRuleEntity>,
    val bannerMessage: String? = null,
    val bannerRes: BlockingTextResource? = null,
) {
    val count: Int
        get() = deletedRules.size
}

data class PendingStarterPackUndo(
    val packId: StarterSpamPackId,
    val insertedRuleIds: List<String>,
    val reEnabledRuleIds: List<String> = emptyList(),
    val appliedPackCount: Int = 1,
    val bannerMessage: String? = null,
    val bannerRes: BlockingTextResource? = null,
) {
    val count: Int
        get() = insertedRuleIds.size + reEnabledRuleIds.size
}

enum class BlockingTab {
    QUARANTINED,
    BLOCK_RULES,
}

enum class BlockingContactPickTarget {
    SENDER_RULE,
    TRUSTED_SENDER,
}

sealed interface BlockingContentState {
    data object Loading : BlockingContentState

    data object Empty : BlockingContentState

    data class FilteredEmpty(
        val activeFilter: BlockingRuleKind? = null,
        val searchQuery: String = "",
    ) : BlockingContentState

    data class Populated(
        val rules: List<BlockRuleItem>,
    ) : BlockingContentState

    data class Error(
        val message: String,
        val messageRes: BlockingTextResource? = null,
    ) : BlockingContentState
}

sealed interface QuarantinedContentState {
    data object Loading : QuarantinedContentState

    data object Empty : QuarantinedContentState

    data class FilteredEmpty(
        val searchQuery: String,
        val reasonFilter: QuarantineReasonFilter,
    ) : QuarantinedContentState

    data class Populated(
        val messages: List<QuarantinedMessageItem>,
    ) : QuarantinedContentState

    data class Error(
        val message: String,
        val messageRes: BlockingTextResource? = null,
    ) : QuarantinedContentState
}

sealed interface Report1909HistoryContentState {
    data object Loading : Report1909HistoryContentState

    data object Empty : Report1909HistoryContentState

    data class Populated(
        val reports: List<Trai1909ReportItem>,
    ) : Report1909HistoryContentState

    data class Error(
        val message: String,
        val messageRes: BlockingTextResource? = null,
    ) : Report1909HistoryContentState
}

data class Report1909Draft(
    val senderAddress: String,
    val messageExcerpt: String,
    val incidentTimestampEpochMillis: Long = System.currentTimeMillis(),
    val subscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
) {
    val isValid: Boolean
        get() = senderAddress.isNotBlank() && messageExcerpt.isNotBlank()

    fun buildComplaintPayload(): String {
        val cleanExcerpt =
            sanitizeField(messageExcerpt)
                .take(MAX_EXCERPT_LENGTH)
                .trimEnd()
                .ifEmpty { DEFAULT_EXCERPT }
        val cleanSender = sanitizeField(senderAddress)
        val formattedDate =
            Instant
                .ofEpochMilli(incidentTimestampEpochMillis)
                .atZone(TRAI_1909_ZONE_ID)
                .format(TRAI_1909_DATE_FORMATTER)
        return "$cleanExcerpt, $cleanSender, $formattedDate"
    }

    companion object {
        private const val MAX_EXCERPT_LENGTH = 120
        private const val DEFAULT_EXCERPT = "Unsolicited commercial communication"
        private val TRAI_1909_ZONE_ID: ZoneId = ZoneId.of("Asia/Kolkata")
        private val TRAI_1909_DATE_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("dd/MM/yy", Locale.ROOT)
        private val FORBIDDEN_CHARS_REGEX = Regex("[,\\r\\n]")
        private val REPEATED_SPACES_REGEX = Regex("\\s+")

        private fun sanitizeField(raw: String): String =
            raw
                .replace(FORBIDDEN_CHARS_REGEX, " ")
                .replace(REPEATED_SPACES_REGEX, " ")
                .trim()
    }
}

sealed interface BlockingOverlayState {
    data object None : BlockingOverlayState

    data class AddRule(
        val draftRuleType: BlockRuleType = BlockRuleType.SENDER,
        val draftPattern: String = "",
        val draftError: String? = null,
        val draftErrorRes: BlockingTextResource? = null,
        val draftRuleKind: BlockingRuleKind = BlockingRuleKind.fromBlockRuleType(draftRuleType),
        val previewState: DraftRulePreviewState = DraftRulePreviewState.Idle,
        val initialKind: BlockingRuleKind = draftRuleKind,
        val initialPattern: String = draftPattern,
        val editingRuleId: String? = null,
    ) : BlockingOverlayState {
        val isEditing: Boolean
            get() = editingRuleId != null

        val hasUnsavedChanges: Boolean
            get() = draftRuleKind != initialKind || draftPattern != initialPattern
    }

    data class Report1909(
        val draft: Report1909Draft,
        val errorMessage: String? = null,
        val isSubmitting: Boolean = false,
        val errorMessageRes: BlockingTextResource? = null,
        val senderTouched: Boolean = false,
        val excerptTouched: Boolean = false,
        val submitAttempted: Boolean = false,
        val initialDraft: Report1909Draft = draft,
    ) : BlockingOverlayState {
        val hasUnsavedChanges: Boolean
            get() = draft != initialDraft
    }

    data class ReviewingQuarantined(
        val item: QuarantinedMessageItem,
        val errorMessage: String? = null,
        val errorMessageRes: BlockingTextResource? = null,
        val isBlockingSender: Boolean = false,
    ) : BlockingOverlayState

    data class ConfirmDeleteRule(
        val rule: BlockRuleItem,
    ) : BlockingOverlayState

    data class ConfirmBulkDeleteRules(
        val ruleIds: List<String>,
    ) : BlockingOverlayState

    data class ConfirmDeleteQuarantined(
        val item: QuarantinedMessageItem,
    ) : BlockingOverlayState

    data class ConfirmPermanentDeleteQuarantined(
        val item: QuarantinedMessageItem,
    ) : BlockingOverlayState

    data class ConfirmBulkDeleteQuarantined(
        val smsIds: List<String>,
        val isEmptyQuarantine: Boolean = false,
        val isFilteredScope: Boolean = false,
    ) : BlockingOverlayState

    data class ConfirmPermanentBulkDeleteQuarantined(
        val smsIds: List<String>,
        val isEmptyQuarantine: Boolean = false,
        val isFilteredScope: Boolean = false,
    ) : BlockingOverlayState

    data class BlocklistImportPreview(
        val preview: BlocklistImportPreviewData,
        val selectedMode: BlocklistImportMode = BlocklistImportMode.MERGE,
        val isApplying: Boolean = false,
    ) : BlockingOverlayState

    data class Report1909History(
        val pendingDeleteEntry: Trai1909ReportItem? = null,
        val statusBannerMessage: String? = null,
        val statusBannerRes: BlockingTextResource? = null,
        val statusBannerIsError: Boolean = false,
    ) : BlockingOverlayState

    data object StarterSpamPacks : BlockingOverlayState

    data class RuleSimulator(
        val senderInput: String = "",
        val bodyInput: String = "",
        val selectedRecentSmsId: String? = null,
        val selectedRecentSmsCategory: String? = null,
        val recentMessages: List<BlockingRuleSimulationSampleSms> = emptyList(),
        val isSimulating: Boolean = false,
        val result: BlockingRuleSimulationResult? = null,
    ) : BlockingOverlayState
}

data class BlockingUiState(
    val contentState: BlockingContentState = BlockingContentState.Loading,
    val selectedTab: BlockingTab = BlockingTab.BLOCK_RULES,
    val quarantinedState: QuarantinedContentState = QuarantinedContentState.Loading,
    val selectedFilter: BlockRuleType? = null,
    val activeOverlay: BlockingOverlayState = BlockingOverlayState.None,
    val statusBannerMessage: String? = null,
    val statusBannerIsError: Boolean = false,
    val quarantineUnknownSenders: Boolean = false,
    val isContactsPermissionGranted: Boolean = true,
    val trustedSenders: List<String> = emptyList(),
    val trustedSenderInput: String = "",
    val trustedSenderInputError: String? = null,
    val statusBannerRes: BlockingTextResource? = null,
    val trustedSenderInputErrorRes: BlockingTextResource? = null,
    val selectedRuleKindFilter: BlockingRuleKind? = null,
    val isContactsPermissionPermanentlyDenied: Boolean = false,
    val spamStats: SpamProtectionStats? = null,
    val quarantineSearchQuery: String = "",
    val selectedQuarantineReasonFilter: QuarantineReasonFilter = QuarantineReasonFilter.ALL,
    val selectedQuarantinedIds: Set<String> = emptySet(),
    val isQuarantineSelectionMode: Boolean = false,
    val totalQuarantinedCount: Int? = null,
    val isBlocklistTransferInProgress: Boolean = false,
    val statusBannerTransfer: BlocklistTransferBanner? = null,
    val unknownSenderQuarantineMode: UnknownSenderQuarantineMode =
        if (quarantineUnknownSenders) UnknownSenderQuarantineMode.ALL else UnknownSenderQuarantineMode.OFF,
    val report1909HistoryState: Report1909HistoryContentState = Report1909HistoryContentState.Loading,
    val report1909HistoryFilterQuery: String = "",
    val enabledBlockedSenderPatterns: Set<String> = emptySet(),
    val pendingSenderBlockUndo: PendingSenderBlockUndo? = null,
    val isUndoingSenderBlock: Boolean = false,
    val isSystemBlocklistSyncEnabled: Boolean = false,
    val isSystemBlocklistAvailable: Boolean = false,
    val systemBlocklistUnavailableReason: SystemBlocklistUnavailableReason? = null,
    val isSystemBlocklistSyncing: Boolean = false,
    val multiNumberContactChoices: List<ContactSummary> = emptyList(),
    val pendingContactsPermissionForContactPick: Boolean = false,
    val ruleSearchQuery: String = "",
    val selectedRuleIds: Set<String> = emptySet(),
    val isRuleSelectionMode: Boolean = false,
    val pendingBulkDeleteRulesUndo: PendingBulkDeleteRulesUndo? = null,
    val isUndoingBulkDeleteRules: Boolean = false,
    val pendingStarterPackUndo: PendingStarterPackUndo? = null,
    val isUndoingStarterPack: Boolean = false,
    val applyingStarterPackId: StarterSpamPackId? = null,
    val starterPackStatuses: Map<StarterSpamPackId, StarterSpamPackStatus> = emptyMap(),
    val starterPacksSheetFeedbackMessage: String? = null,
    val starterPacksSheetFeedbackRes: BlockingTextResource? = null,
    val starterPacksSheetFeedbackIsError: Boolean = false,
    val hasAppliedStarterPackInSheet: Boolean = false,
) {
    val activeSenderBlockUndo: PendingSenderBlockUndo?
        get() =
            pendingSenderBlockUndo?.takeIf { undo ->
                statusBannerMessage != null &&
                    !statusBannerIsError &&
                    statusBannerTransfer == null &&
                    (undo.bannerMessage == null || statusBannerMessage == undo.bannerMessage) &&
                    (undo.bannerRes == null || statusBannerRes == undo.bannerRes)
            }

    val activeBulkDeleteRulesUndo: PendingBulkDeleteRulesUndo?
        get() =
            pendingBulkDeleteRulesUndo?.takeIf { undo ->
                undo.deletedRules.isNotEmpty() &&
                    statusBannerMessage != null &&
                    !statusBannerIsError &&
                    statusBannerTransfer == null &&
                    (undo.bannerMessage == null || statusBannerMessage == undo.bannerMessage) &&
                    (undo.bannerRes == null || statusBannerRes == undo.bannerRes)
            }

    val showStarterPacksViewRulesAction: Boolean
        get() = selectedTab == BlockingTab.QUARANTINED && hasAppliedStarterPackInSheet

    val activeStarterPackUndo: PendingStarterPackUndo?
        get() =
            pendingStarterPackUndo?.takeIf { undo ->
                undo.count > 0 &&
                    statusBannerMessage != null &&
                    !statusBannerIsError &&
                    statusBannerTransfer == null &&
                    (undo.bannerMessage == null || statusBannerMessage == undo.bannerMessage) &&
                    (undo.bannerRes == null || statusBannerRes == undo.bannerRes)
            }

    fun isQuarantinedSenderBlocked(item: QuarantinedMessageItem): Boolean {
        val trimmed = item.senderAddress.trim()
        val normalized =
            if (trimmed.isEmpty()) {
                ""
            } else {
                BlockRuleMatcher.normalizePattern(BlockRuleType.SENDER, trimmed)
            }
        if (normalized.isNotBlank()) {
            if (normalized in enabledBlockedSenderPatterns) return true
            val visibleRules = (contentState as? BlockingContentState.Populated)?.rules.orEmpty()
            val matchesVisibleRule =
                visibleRules.any { rule ->
                    rule.isEnabled &&
                        rule.kind == BlockingRuleKind.SENDER &&
                        BlockRuleMatcher.normalizePattern(BlockRuleType.SENDER, rule.pattern) == normalized
                }
            if (matchesVisibleRule) return true
        }
        return (item.reason as? QuarantineReason.BlockedRule)?.ruleKind == BlockingRuleKind.SENDER
    }

    val effectiveFilterKind: BlockingRuleKind?
        get() = selectedRuleKindFilter ?: selectedFilter?.let(BlockingRuleKind::fromBlockRuleType)

    val hasActiveQuarantineFilters: Boolean
        get() = quarantineSearchQuery.isNotBlank() || selectedQuarantineReasonFilter != QuarantineReasonFilter.ALL

    val effectiveSpamStats: SpamProtectionStats by lazy(LazyThreadSafetyMode.PUBLICATION) {
        spamStats ?: computeSpamProtectionStats(
            rules = (contentState as? BlockingContentState.Populated)?.rules.orEmpty(),
            quarantinedMessages = (quarantinedState as? QuarantinedContentState.Populated)?.messages.orEmpty(),
        )
    }
}

@HiltViewModel
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
class BlockingViewModel(
    private val repository: BlockingRepository,
    private val report1909Dispatcher: Report1909Dispatcher,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val previewDebounceMillis: Long = DEFAULT_PREVIEW_DEBOUNCE_MILLIS,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val quarantineSearchDebounceMillis: Long = DEFAULT_QUARANTINE_SEARCH_DEBOUNCE_MILLIS,
    private val nowMillisProvider: () -> Long = System::currentTimeMillis,
    private val ruleSearchDebounceMillis: Long = DEFAULT_RULE_SEARCH_DEBOUNCE_MILLIS,
    private val vaultAuthSessionManager: VaultAuthSessionManager? = null,
) : ViewModel() {
    @Inject
    constructor(
        repository: BlockingRepository,
        report1909Dispatcher: Report1909Dispatcher,
        vaultAuthSessionManager: VaultAuthSessionManager,
    ) : this(
        repository = repository,
        report1909Dispatcher = report1909Dispatcher,
        ioDispatcher = Dispatchers.IO,
        previewDebounceMillis = DEFAULT_PREVIEW_DEBOUNCE_MILLIS,
        computeDispatcher = Dispatchers.Default,
        quarantineSearchDebounceMillis = DEFAULT_QUARANTINE_SEARCH_DEBOUNCE_MILLIS,
        nowMillisProvider = System::currentTimeMillis,
        ruleSearchDebounceMillis = DEFAULT_RULE_SEARCH_DEBOUNCE_MILLIS,
        vaultAuthSessionManager = vaultAuthSessionManager,
    )

    private val _uiState = MutableStateFlow(BlockingUiState())
    val uiState: StateFlow<BlockingUiState> = _uiState.asStateFlow()

    private var observeJob: Job? = null
    private var observeQuarantinedJob: Job? = null
    private var observeUnknownSenderPolicyJob: Job? = null
    private var observeTrustedSendersJob: Job? = null
    private var observeReport1909HistoryJob: Job? = null
    private var observeSystemBlocklistSyncJob: Job? = null
    private var observeSystemSyncIssuesJob: Job? = null
    private var observeVaultSessionJob: Job? = null
    private var initialSystemBlocklistAvailabilityJob: Job? = null
    private var previewJob: Job? = null
    private var ruleSimulatorJob: Job? = null
    private var ruleSimulatorRecentJob: Job? = null
    private var quarantineFilterJob: Job? = null
    private var quarantineFilterGeneration: Long = 0L
    private var quarantineDatasetGeneration: Long = 0L
    private var ruleFilterJob: Job? = null
    private var ruleFilterGeneration: Long = 0L
    private var ruleDatasetGeneration: Long = 0L
    private var cachedRuleSearchIndexGeneration: Long = -1L
    private var cachedRuleSearchIndex: BlockRuleSearchIndex = BlockRuleSearchIndex.EMPTY
    private val statsCacheLock = Any()
    private var cachedSpamStatsRuleGeneration: Long = -1L
    private var cachedSpamStatsQuarantineGeneration: Long = -1L
    private var cachedSpamStats: SpamProtectionStats = SpamProtectionStats()
    private var cachedRuleMetadataGeneration: Long = -1L
    private var cachedEnabledBlockedSenderPatterns: Set<String> = emptySet()
    private var cachedSourceRuleIds: Set<String> = emptySet()
    private var cachedStarterPackStatuses: Map<StarterSpamPackId, StarterSpamPackStatus> = emptyMap()
    private var hasPendingDeferredStarterPackPurge: Boolean = false
    internal var spamStatsRecomputeCount: Int = 0
        private set
    internal val currentQuarantineDatasetGeneration: Long
        get() = quarantineDatasetGeneration
    private var activePreviewSnapshot: DraftRulePreviewSnapshot? = null
    private var previewSnapshotGeneration: Long = 0L
    private var allRules: List<BlockRuleItem> = emptyList()
    private var allQuarantinedMessages: List<QuarantinedMessageItem> = emptyList()
    private var pendingUnknownSenderQuarantineMode: UnknownSenderQuarantineMode? = null
    private var pendingContactPickTarget: BlockingContactPickTarget? = null
    private var pendingContactUriAfterPermission: Pair<Uri, BlockingContactPickTarget>? = null

    init {
        _uiState.update {
            it.copy(
                isContactsPermissionGranted = repository.hasContactsPermission(),
            )
        }
        refreshInitialSystemBlocklistAvailability()
        startObservingRules()
        startObservingQuarantinedMessages()
        startObservingUnknownSenderPolicy()
        startObservingTrustedSenders()
        startObservingReport1909History()
        startObservingSystemBlocklistSync()
        startObservingSystemSyncIssues()
        startObservingStarterPackPurgeTrigger()
        startObservingVaultSession()
    }

    private fun startObservingVaultSession() {
        val sessionManager = vaultAuthSessionManager ?: return
        observeVaultSessionJob?.cancel()
        var wasUnlocked = sessionManager.isUnlocked.value
        observeVaultSessionJob =
            viewModelScope.launch {
                sessionManager.isUnlocked.collect { unlocked ->
                    if (wasUnlocked && !unlocked) {
                        clearSensitiveStateOnVaultLock()
                    }
                    wasUnlocked = unlocked
                }
            }
    }

    private fun clearSensitiveStateOnVaultLock() {
        previewJob?.cancel()
        previewJob = null
        ruleSimulatorJob?.cancel()
        ruleSimulatorJob = null
        invalidateDraftPreviewSnapshot()
        repository.invalidateDraftPreviewSnapshot()
        _uiState.update { state ->
            val hadUndoBanner =
                state.activeSenderBlockUndo != null ||
                    state.activeBulkDeleteRulesUndo != null ||
                    state.activeStarterPackUndo != null
            state.copy(
                activeOverlay = sanitizeOverlayOnVaultLock(state.activeOverlay),
                pendingSenderBlockUndo = null,
                pendingBulkDeleteRulesUndo = null,
                pendingStarterPackUndo = null,
                selectedRuleIds = emptySet(),
                isRuleSelectionMode = false,
                selectedQuarantinedIds = emptySet(),
                isQuarantineSelectionMode = false,
                multiNumberContactChoices = emptyList(),
                statusBannerMessage = if (hadUndoBanner) null else state.statusBannerMessage,
                statusBannerRes = if (hadUndoBanner) null else state.statusBannerRes,
                statusBannerIsError = if (hadUndoBanner) false else state.statusBannerIsError,
            )
        }
    }

    private fun sanitizeOverlayOnVaultLock(overlay: BlockingOverlayState): BlockingOverlayState =
        when (overlay) {
            is BlockingOverlayState.AddRule,
            is BlockingOverlayState.RuleSimulator,
            is BlockingOverlayState.Report1909,
            is BlockingOverlayState.BlocklistImportPreview,
            is BlockingOverlayState.ReviewingQuarantined,
            is BlockingOverlayState.ConfirmDeleteRule,
            is BlockingOverlayState.ConfirmBulkDeleteRules,
            is BlockingOverlayState.ConfirmDeleteQuarantined,
            is BlockingOverlayState.ConfirmPermanentDeleteQuarantined,
            is BlockingOverlayState.ConfirmBulkDeleteQuarantined,
            is BlockingOverlayState.ConfirmPermanentBulkDeleteQuarantined,
            -> BlockingOverlayState.None

            is BlockingOverlayState.Report1909History ->
                overlay.copy(pendingDeleteEntry = null)

            BlockingOverlayState.None,
            BlockingOverlayState.StarterSpamPacks,
            -> overlay
        }

    private fun startObservingStarterPackPurgeTrigger() {
        viewModelScope.launch {
            var hadActiveUndo = false
            _uiState.collect { state ->
                val isUndoActiveOrRunning = state.activeStarterPackUndo != null || state.isUndoingStarterPack
                if (hadActiveUndo && !isUndoActiveOrRunning && hasPendingDeferredStarterPackPurge) {
                    flushDeferredStarterPackPurge()
                }
                hadActiveUndo = isUndoActiveOrRunning
            }
        }
    }

    override fun onCleared() {
        if (hasPendingDeferredStarterPackPurge) {
            hasPendingDeferredStarterPackPurge = false
            kotlinx.coroutines
                .CoroutineScope(kotlinx.coroutines.SupervisorJob() + ioDispatcher)
                .launch {
                    runCatching {
                        repository.purgeDerivedArtifactsForActiveBlockRules(nowMillisProvider())
                    }
                }
        }
        super.onCleared()
    }

    private fun flushDeferredStarterPackPurge() {
        if (!hasPendingDeferredStarterPackPurge) return
        hasPendingDeferredStarterPackPurge = false
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.purgeDerivedArtifactsForActiveBlockRules(nowMillisProvider())
                }
            }
        }
    }

    private fun refreshInitialSystemBlocklistAvailability() {
        initialSystemBlocklistAvailabilityJob?.cancel()
        initialSystemBlocklistAvailabilityJob =
            viewModelScope.launch {
                val systemUnavailableReason =
                    withContext(ioDispatcher) {
                        repository.systemBlocklistUnavailableReason()
                    }
                _uiState.update {
                    it.copy(
                        isSystemBlocklistAvailable = systemUnavailableReason == null,
                        systemBlocklistUnavailableReason = systemUnavailableReason,
                    )
                }
            }
    }

    private fun startObservingSystemBlocklistSync() {
        observeSystemBlocklistSyncJob?.cancel()
        observeSystemBlocklistSyncJob =
            viewModelScope.launch {
                repository
                    .observeSystemBlocklistSyncEnabled()
                    .catch { /* keep last known sync state */ }
                    .collect { enabled ->
                        _uiState.update { it.copy(isSystemBlocklistSyncEnabled = enabled) }
                    }
            }
    }

    private fun startObservingSystemSyncIssues() {
        observeSystemSyncIssuesJob?.cancel()
        observeSystemSyncIssuesJob =
            viewModelScope.launch {
                repository
                    .observeLastSystemSyncIssue()
                    .collect { issue ->
                        if (issue != null) {
                            publishSystemBlocklistUnavailableBanner(issue.reason)
                        }
                    }
            }
    }

    fun onBlockingScreenLoaded() {
        initialSystemBlocklistAvailabilityJob?.cancel()
        viewModelScope.launch {
            val (unavailableReason, syncEnabled) =
                withContext(ioDispatcher) {
                    repository.systemBlocklistUnavailableReason() to repository.isSystemBlocklistSyncEnabled()
                }
            _uiState.update {
                it.copy(
                    isSystemBlocklistAvailable = unavailableReason == null,
                    systemBlocklistUnavailableReason = unavailableReason,
                    isSystemBlocklistSyncEnabled = syncEnabled,
                )
            }
            if (!syncEnabled) return@launch
            if (unavailableReason != null) {
                publishSystemBlocklistUnavailableBanner(unavailableReason)
            } else {
                reconcileSystemBlocklistInternal(explicit = false)
            }
        }
    }

    fun setSystemBlocklistSyncEnabled(enabled: Boolean) {
        initialSystemBlocklistAvailabilityJob?.cancel()
        viewModelScope.launch {
            if (enabled) {
                val unavailableReason =
                    withContext(ioDispatcher) {
                        repository.systemBlocklistUnavailableReason()
                    }
                if (unavailableReason != null) {
                    publishSystemBlocklistUnavailableBanner(unavailableReason)
                    return@launch
                }
                withContext(ioDispatcher) {
                    repository.setSystemBlocklistSyncEnabled(true, nowEpochMillis = nowMillisProvider())
                }
                _uiState.update {
                    it.copy(
                        isSystemBlocklistSyncEnabled = true,
                        isSystemBlocklistAvailable = true,
                        systemBlocklistUnavailableReason = null,
                        statusBannerMessage = "Android blocklist sync enabled.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_status_system_sync_enabled),
                        statusBannerTransfer = null,
                        statusBannerIsError = false,
                    )
                }
                reconcileSystemBlocklistInternal(explicit = false)
            } else {
                withContext(ioDispatcher) {
                    repository.setSystemBlocklistSyncEnabled(false, nowEpochMillis = nowMillisProvider())
                }
                _uiState.update {
                    it.copy(
                        isSystemBlocklistSyncEnabled = false,
                        statusBannerMessage = "Android blocklist sync disabled. Local rules stay in Spam Quarantine.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_status_system_sync_disabled),
                        statusBannerTransfer = null,
                        statusBannerIsError = false,
                    )
                }
            }
        }
    }

    fun syncSystemBlocklistNow() {
        viewModelScope.launch {
            reconcileSystemBlocklistInternal(explicit = true)
        }
    }

    private suspend fun reconcileSystemBlocklistInternal(explicit: Boolean) {
        if (_uiState.value.isSystemBlocklistSyncing) return
        _uiState.update { it.copy(isSystemBlocklistSyncing = true) }
        val result =
            runCatching {
                withContext(ioDispatcher) {
                    repository.reconcileSystemBlockedNumbers(nowEpochMillis = nowMillisProvider())
                }
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                SystemBlocklistReconcileResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
            }
        _uiState.update { it.copy(isSystemBlocklistSyncing = false) }
        when (result) {
            is SystemBlocklistReconcileResult.Unavailable -> {
                publishSystemBlocklistUnavailableBanner(result.reason)
            }

            is SystemBlocklistReconcileResult.Success -> {
                applySystemBlocklistReconcileSuccess(result = result, explicit = explicit)
            }
        }
    }

    private fun applySystemBlocklistReconcileSuccess(
        result: SystemBlocklistReconcileResult.Success,
        explicit: Boolean,
    ) {
        if (result.importedCount > 0) {
            invalidateDraftPreviewSnapshot()
        }
        if (result.pushFailedCount > 0) {
            val failureReason = result.pushFailureReason ?: SystemBlocklistUnavailableReason.PROVIDER_ERROR
            _uiState.update {
                it.copy(
                    isSystemBlocklistAvailable = false,
                    systemBlocklistUnavailableReason = failureReason,
                    statusBannerMessage = formatSystemSyncSummaryFallback(result),
                    statusBannerRes = buildSystemSyncSummaryResource(result),
                    statusBannerTransfer = null,
                    statusBannerIsError = true,
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                isSystemBlocklistAvailable = true,
                systemBlocklistUnavailableReason = null,
            )
        }
        if (result.importedCount > 0 || result.pushedCount > 0) {
            _uiState.update {
                it.copy(
                    statusBannerMessage = formatSystemSyncSummaryFallback(result),
                    statusBannerRes = buildSystemSyncSummaryResource(result),
                    statusBannerTransfer = null,
                    statusBannerIsError = false,
                )
            }
        } else if (explicit) {
            _uiState.update {
                it.copy(
                    statusBannerMessage = "Android system blocklist is already up to date.",
                    statusBannerRes =
                        BlockingTextResource.Plain(R.string.blocking_status_system_sync_up_to_date),
                    statusBannerTransfer = null,
                    statusBannerIsError = false,
                )
            }
        }
    }

    private fun buildSystemSyncSummaryResource(result: SystemBlocklistReconcileResult.Success): BlockingTextResource =
        when {
            result.pushFailedCount == 0 && result.importedCount > 0 && result.pushedCount == 0 ->
                BlockingTextResource.Plural(
                    R.plurals.blocking_status_system_sync_imported,
                    result.importedCount,
                )

            result.pushFailedCount == 0 && result.importedCount == 0 && result.pushedCount > 0 ->
                BlockingTextResource.Plural(
                    R.plurals.blocking_status_system_sync_pushed,
                    result.pushedCount,
                )

            result.pushFailedCount > 0 && result.importedCount == 0 && result.pushedCount == 0 ->
                BlockingTextResource.Plural(
                    R.plurals.blocking_status_system_sync_push_failed,
                    result.pushFailedCount,
                )

            else ->
                BlockingTextResource.SystemSyncSummary(
                    importedCount = result.importedCount,
                    pushedCount = result.pushedCount,
                    pushFailedCount = result.pushFailedCount,
                )
        }

    private fun formatSystemSyncSummaryFallback(result: SystemBlocklistReconcileResult.Success): String =
        when {
            result.pushFailedCount == 0 && result.importedCount > 0 && result.pushedCount == 0 ->
                formatSimpleCount(
                    count = result.importedCount,
                    singular = "Synced 1 blocked number from Android.",
                    plural = "Synced ${result.importedCount} blocked numbers from Android.",
                )

            result.pushFailedCount == 0 && result.importedCount == 0 && result.pushedCount > 0 ->
                formatSimpleCount(
                    count = result.pushedCount,
                    singular = "Pushed 1 blocked number to Android.",
                    plural = "Pushed ${result.pushedCount} blocked numbers to Android.",
                )

            result.pushFailedCount > 0 && result.importedCount == 0 && result.pushedCount == 0 ->
                formatSimpleCount(
                    count = result.pushFailedCount,
                    singular = "Could not sync 1 blocked number to Android. Your local rules remain active.",
                    plural = "Could not sync ${result.pushFailedCount} blocked numbers to Android. Your local rules remain active.",
                )

            else -> formatMixedSystemSyncSummaryFallback(result)
        }

    private fun formatSimpleCount(
        count: Int,
        singular: String,
        plural: String,
    ): String = if (count == 1) singular else plural

    private fun formatMixedSystemSyncSummaryFallback(result: SystemBlocklistReconcileResult.Success): String {
        val parts =
            buildList {
                if (result.importedCount > 0) {
                    add("${result.importedCount} pulled from Android")
                }
                if (result.pushedCount > 0) {
                    add("${result.pushedCount} pushed to Android")
                }
                if (result.pushFailedCount > 0) {
                    add("${result.pushFailedCount} failed to sync")
                }
            }
        val summary = parts.joinToString(", ")
        return if (result.pushFailedCount > 0) {
            "Android blocklist partially synced ($summary). Your local rules remain active."
        } else {
            "Android blocklist synced: $summary."
        }
    }

    fun prepareSystemBlocklistImport() {
        if (_uiState.value.isBlocklistTransferInProgress) return
        _uiState.update { it.copy(isBlocklistTransferInProgress = true) }
        viewModelScope.launch {
            val readResult =
                runCatching {
                    withContext(ioDispatcher) { repository.querySystemBlockedNumbers() }
                }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    SystemBlocklistReadResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
                }
            when (readResult) {
                is SystemBlocklistReadResult.Unavailable -> {
                    _uiState.update { it.copy(isBlocklistTransferInProgress = false) }
                    publishSystemBlocklistUnavailableBanner(readResult.reason)
                }

                is SystemBlocklistReadResult.Success -> {
                    val parsed =
                        withContext(computeDispatcher) {
                            SystemBlocklistSyncHelper.toParsedBlocklistImport(readResult.entries)
                        }
                    openSystemBlocklistImportPreview(parsed)
                }
            }
        }
    }

    private suspend fun openSystemBlocklistImportPreview(parsed: ParsedBlocklistImport) {
        if (parsed.rules.isEmpty()) {
            _uiState.update {
                it.copy(
                    isBlocklistTransferInProgress = false,
                    isSystemBlocklistAvailable = true,
                    systemBlocklistUnavailableReason = null,
                    statusBannerMessage = "No blocked phone numbers were found in Android's system blocklist.",
                    statusBannerRes = BlockingTextResource.Plain(R.string.blocking_status_system_import_empty),
                    statusBannerTransfer = null,
                    statusBannerIsError = false,
                )
            }
            return
        }
        val preview =
            withContext(ioDispatcher) {
                BlocklistTransferCodec.computePreview(
                    parsed = parsed,
                    existingRules = repository.getAllRulesSnapshot(),
                    existingTrustedSenders = repository.getTrustedSenders(),
                )
            }
        _uiState.update {
            it.copy(
                isBlocklistTransferInProgress = false,
                isSystemBlocklistAvailable = true,
                systemBlocklistUnavailableReason = null,
                activeOverlay =
                    BlockingOverlayState.BlocklistImportPreview(
                        preview = preview,
                        selectedMode = BlocklistImportMode.MERGE,
                    ),
            )
        }
    }

    private fun publishSystemBlocklistUnavailableBanner(reason: SystemBlocklistUnavailableReason) {
        val fallbackMessage =
            when (reason) {
                SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD ->
                    "Set this app as your default SMS app to import or sync with Android's system blocklist. Your local rules remain active."

                SystemBlocklistUnavailableReason.USER_CANNOT_BLOCK ->
                    "Android's system blocklist is unavailable for this user profile. Your local rules remain active."

                SystemBlocklistUnavailableReason.SECURITY_EXCEPTION ->
                    "Android denied access to the system blocklist. Your local rules remain intact."

                SystemBlocklistUnavailableReason.PROVIDER_ERROR ->
                    "Android's system blocklist is currently unavailable. Your local rules remain intact."
            }
        _uiState.update {
            it.copy(
                isSystemBlocklistAvailable = false,
                systemBlocklistUnavailableReason = reason,
                statusBannerMessage = fallbackMessage,
                statusBannerRes = BlockingTextResource.Plain(reason.toUnavailableMessageRes()),
                statusBannerTransfer = null,
                statusBannerIsError = true,
            )
        }
    }

    fun retryReport1909HistoryLoad() {
        _uiState.update { it.copy(report1909HistoryState = Report1909HistoryContentState.Loading) }
        startObservingReport1909History()
    }

    private fun startObservingReport1909History() {
        observeReport1909HistoryJob?.cancel()
        observeReport1909HistoryJob =
            viewModelScope.launch {
                repository
                    .observeReport1909History()
                    .catch {
                        _uiState.update { current ->
                            current.copy(
                                report1909HistoryState =
                                    Report1909HistoryContentState.Error(
                                        message = "Could not load your 1909 report history. Tap Retry to try again.",
                                        messageRes =
                                            BlockingTextResource.Plain(R.string.blocking_error_load_report_1909_history),
                                    ),
                            )
                        }
                    }.collect { history ->
                        _uiState.update { current ->
                            val nextState =
                                if (history.isEmpty()) {
                                    Report1909HistoryContentState.Empty
                                } else {
                                    Report1909HistoryContentState.Populated(history)
                                }
                            val reconciledOverlay =
                                when (val overlay = current.activeOverlay) {
                                    is BlockingOverlayState.Report1909History -> {
                                        val pendingId = overlay.pendingDeleteEntry?.reportId
                                        if (pendingId != null && history.none { it.reportId == pendingId }) {
                                            overlay.copy(pendingDeleteEntry = null)
                                        } else {
                                            overlay
                                        }
                                    }

                                    else -> overlay
                                }
                            current.copy(
                                report1909HistoryState = nextState,
                                activeOverlay = reconciledOverlay,
                            )
                        }
                    }
            }
    }

    private fun startObservingTrustedSenders() {
        observeTrustedSendersJob?.cancel()
        observeTrustedSendersJob =
            viewModelScope.launch {
                repository
                    .observeTrustedSenders()
                    .catch { /* keep last known allowlist */ }
                    .collect { senders ->
                        val changed = _uiState.value.trustedSenders != senders
                        _uiState.update { it.copy(trustedSenders = senders) }
                        if (changed) {
                            invalidateDraftPreviewSnapshot()
                            val activeAddRule = _uiState.value.activeOverlay as? BlockingOverlayState.AddRule
                            if (activeAddRule != null) {
                                refreshDraftRulePreview(
                                    kind = activeAddRule.draftRuleKind,
                                    rawPattern = activeAddRule.draftPattern,
                                    debounce = false,
                                )
                            }
                        }
                    }
            }
    }

    fun updateTrustedSenderInput(value: String) {
        _uiState.update {
            it.copy(
                trustedSenderInput = value,
                trustedSenderInputError = null,
                trustedSenderInputErrorRes = null,
            )
        }
    }

    fun addTrustedSender() {
        val raw = _uiState.value.trustedSenderInput.trim()
        if (raw.length < 2) {
            _uiState.update {
                it.copy(
                    trustedSenderInputError = "Enter a valid phone number or sender ID.",
                    trustedSenderInputErrorRes =
                        BlockingTextResource.Plain(R.string.blocking_error_invalid_trusted_sender),
                )
            }
            return
        }
        viewModelScope.launch {
            val result =
                runCatching {
                    withContext(ioDispatcher) {
                        repository.addTrustedSender(raw)
                    }
                }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    TrustedSenderMutationResult.StorageError(error)
                }
            applyAddTrustedSenderResult(raw, result)
        }
    }

    private fun applyAddTrustedSenderResult(
        raw: String,
        result: TrustedSenderMutationResult,
    ) {
        when (result) {
            TrustedSenderMutationResult.Success -> {
                invalidateDraftPreviewSnapshot()
                _uiState.update {
                    it.copy(
                        trustedSenderInput = "",
                        trustedSenderInputError = null,
                        trustedSenderInputErrorRes = null,
                        statusBannerMessage = "Added $raw to trusted senders.",
                        statusBannerRes =
                            BlockingTextResource.WithArg(R.string.blocking_status_trusted_sender_added, raw),
                        statusBannerIsError = false,
                    )
                }
            }

            TrustedSenderMutationResult.Duplicate -> {
                _uiState.update {
                    it.copy(
                        trustedSenderInputError = "This sender is already in your trusted list.",
                        trustedSenderInputErrorRes =
                            BlockingTextResource.Plain(R.string.blocking_error_trusted_sender_duplicate),
                    )
                }
            }

            TrustedSenderMutationResult.Invalid -> {
                _uiState.update {
                    it.copy(
                        trustedSenderInputError = "Enter a valid phone number or sender ID.",
                        trustedSenderInputErrorRes =
                            BlockingTextResource.Plain(R.string.blocking_error_invalid_trusted_sender),
                    )
                }
            }

            TrustedSenderMutationResult.NotFound,
            is TrustedSenderMutationResult.StorageError,
            -> {
                _uiState.update {
                    it.copy(
                        trustedSenderInputError = "Could not save trusted sender. Please try again.",
                        trustedSenderInputErrorRes =
                            BlockingTextResource.Plain(R.string.blocking_error_trusted_sender_save),
                        statusBannerMessage = "Could not save trusted sender. Please try again.",
                        statusBannerRes =
                            BlockingTextResource.Plain(R.string.blocking_error_trusted_sender_save),
                        statusBannerIsError = true,
                    )
                }
            }
        }
    }

    fun removeTrustedSender(sender: String) {
        viewModelScope.launch {
            val result =
                runCatching {
                    withContext(ioDispatcher) {
                        repository.removeTrustedSender(sender)
                    }
                }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    TrustedSenderMutationResult.StorageError(error)
                }
            applyRemoveTrustedSenderResult(sender, result)
        }
    }

    private fun applyRemoveTrustedSenderResult(
        sender: String,
        result: TrustedSenderMutationResult,
    ) {
        when (result) {
            TrustedSenderMutationResult.Success -> {
                invalidateDraftPreviewSnapshot()
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Removed $sender from trusted senders.",
                        statusBannerRes =
                            BlockingTextResource.WithArg(R.string.blocking_status_trusted_sender_removed, sender),
                        statusBannerIsError = false,
                    )
                }
            }

            TrustedSenderMutationResult.NotFound -> {
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Trusted sender was not found in your allowlist.",
                        statusBannerRes =
                            BlockingTextResource.Plain(R.string.blocking_error_trusted_sender_not_found),
                        statusBannerIsError = true,
                    )
                }
            }

            TrustedSenderMutationResult.Invalid -> {
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Enter a valid phone number or sender ID.",
                        statusBannerRes =
                            BlockingTextResource.Plain(R.string.blocking_error_invalid_trusted_sender),
                        statusBannerIsError = true,
                    )
                }
            }

            TrustedSenderMutationResult.Duplicate,
            is TrustedSenderMutationResult.StorageError,
            -> {
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Could not remove trusted sender. Please try again.",
                        statusBannerRes =
                            BlockingTextResource.Plain(R.string.blocking_error_trusted_sender_remove),
                        statusBannerIsError = true,
                    )
                }
            }
        }
    }

    private fun startObservingUnknownSenderPolicy() {
        observeUnknownSenderPolicyJob?.cancel()
        observeUnknownSenderPolicyJob =
            viewModelScope.launch {
                repository
                    .observeUnknownSenderQuarantineMode()
                    .catch { /* keep last known mode state */ }
                    .collect { mode ->
                        _uiState.update {
                            it.copy(
                                quarantineUnknownSenders = mode.isEnabled,
                                unknownSenderQuarantineMode = mode,
                            )
                        }
                    }
            }
    }

    fun requestEnableUnknownSenderQuarantineAfterPermission(mode: UnknownSenderQuarantineMode = UnknownSenderQuarantineMode.ALL) {
        pendingUnknownSenderQuarantineMode = mode.takeIf { it.isEnabled }
    }

    fun refreshContactsPermission() {
        val granted = repository.hasContactsPermission()
        val wasGranted = _uiState.value.isContactsPermissionGranted
        if (granted != wasGranted) {
            repository.notifyContactsPermissionChanged()
        }
        if (granted) {
            val pendingMode = pendingUnknownSenderQuarantineMode
            pendingUnknownSenderQuarantineMode = null
            val pendingPick = pendingContactUriAfterPermission
            pendingContactUriAfterPermission = null
            clearContactsWarningBannerAndMarkGranted()
            if (pendingMode != null && pendingMode.isEnabled) {
                persistUnknownSenderQuarantine(mode = pendingMode, hasContacts = true)
            }
            if (pendingPick != null) {
                onPickedContactUri(pendingPick.first, pendingPick.second)
            }
        } else {
            _uiState.update { it.copy(isContactsPermissionGranted = false) }
        }
    }

    fun onContactsPermissionResult(
        granted: Boolean,
        permanentlyDenied: Boolean = false,
    ) {
        val effectiveGranted = granted || repository.hasContactsPermission()
        if (effectiveGranted) {
            val pendingMode = pendingUnknownSenderQuarantineMode
            pendingUnknownSenderQuarantineMode = null
            val pendingPick = pendingContactUriAfterPermission
            pendingContactUriAfterPermission = null
            repository.notifyContactsPermissionChanged()
            clearContactsWarningBannerAndMarkGranted()
            if (pendingMode != null && pendingMode.isEnabled) {
                persistUnknownSenderQuarantine(mode = pendingMode, hasContacts = true)
            }
            if (pendingPick != null) {
                onPickedContactUri(pendingPick.first, pendingPick.second)
            }
        } else {
            pendingUnknownSenderQuarantineMode = null
            val pendingPick = pendingContactUriAfterPermission
            _uiState.update {
                it.copy(
                    isContactsPermissionGranted = false,
                    isContactsPermissionPermanentlyDenied = permanentlyDenied,
                    pendingContactsPermissionForContactPick = false,
                )
            }
            if (pendingPick != null) {
                publishContactPickError(
                    target = pendingPick.second,
                    fallbackMessage = "Contacts permission is required to read this contact's phone number.",
                    resId = R.string.blocking_contact_permission_required,
                )
            } else {
                _uiState.update {
                    it.copy(
                        statusBannerMessage =
                            "Contacts permission is required before unknown senders can be quarantined.",
                        statusBannerRes =
                            BlockingTextResource.Plain(
                                R.string.blocking_status_quarantine_unknown_contacts_needed,
                            ),
                        statusBannerIsError = true,
                    )
                }
            }
        }
    }

    fun onPickedContactUri(
        contactUri: Uri?,
        target: BlockingContactPickTarget,
    ) {
        if (contactUri == null) return
        viewModelScope.launch {
            val matches =
                withContext(ioDispatcher) {
                    repository.resolveContactFromPickedUri(contactUri)
                }
            when {
                matches.isEmpty() -> handleEmptyContactPickResult(contactUri, target)

                matches.size == 1 -> {
                    pendingContactPickTarget = null
                    pendingContactUriAfterPermission = null
                    _uiState.update { it.copy(multiNumberContactChoices = emptyList()) }
                    applyPickedContactNumber(matches.first().phoneNumber, target)
                }

                else -> {
                    pendingContactPickTarget = target
                    pendingContactUriAfterPermission = null
                    _uiState.update { it.copy(multiNumberContactChoices = matches) }
                }
            }
        }
    }

    fun onSelectMultiNumberContact(contact: ContactSummary) {
        val target = pendingContactPickTarget ?: return
        pendingContactPickTarget = null
        _uiState.update { it.copy(multiNumberContactChoices = emptyList()) }
        applyPickedContactNumber(contact.phoneNumber, target)
    }

    fun onDismissMultiNumberContactDialog() {
        pendingContactPickTarget = null
        _uiState.update { it.copy(multiNumberContactChoices = emptyList()) }
    }

    fun onContactPickerUnavailable(target: BlockingContactPickTarget) {
        publishContactPickError(
            target = target,
            fallbackMessage = "No contacts app found on this device.",
            resId = R.string.blocking_contact_picker_unavailable,
        )
    }

    fun onBlocklistDocumentPickerUnavailable() {
        val textRes = BlockingTextResource.Plain(R.string.blocking_document_picker_unavailable)
        _uiState.update { current ->
            current.copy(
                isBlocklistTransferInProgress = false,
                statusBannerMessage = "No file picker app is available on this device.",
                statusBannerRes = textRes,
                statusBannerTransfer = null,
                statusBannerIsError = true,
            )
        }
    }

    fun onContactsPermissionForContactPickConsumed() {
        _uiState.update { it.copy(pendingContactsPermissionForContactPick = false) }
    }

    private fun handleEmptyContactPickResult(
        contactUri: Uri,
        target: BlockingContactPickTarget,
    ) {
        if (!repository.hasContactsPermission()) {
            pendingContactUriAfterPermission = contactUri to target
            _uiState.update {
                it.copy(
                    isContactsPermissionGranted = false,
                    pendingContactsPermissionForContactPick = true,
                )
            }
            return
        }
        publishContactPickError(
            target = target,
            fallbackMessage = "Selected contact has no phone number.",
            resId = R.string.blocking_contact_no_phone_number,
        )
    }

    private fun applyPickedContactNumber(
        phoneNumber: String,
        target: BlockingContactPickTarget,
    ) {
        when (target) {
            BlockingContactPickTarget.SENDER_RULE -> onDraftPatternChanged(phoneNumber)
            BlockingContactPickTarget.TRUSTED_SENDER -> updateTrustedSenderInput(phoneNumber)
        }
    }

    private fun publishContactPickError(
        target: BlockingContactPickTarget,
        fallbackMessage: String,
        @StringRes resId: Int,
    ) {
        val textRes = BlockingTextResource.Plain(resId)
        _uiState.update { current ->
            val updatedOverlay =
                if (target == BlockingContactPickTarget.SENDER_RULE && current.activeOverlay is BlockingOverlayState.AddRule) {
                    current.activeOverlay.copy(
                        draftError = fallbackMessage,
                        draftErrorRes = textRes,
                    )
                } else {
                    current.activeOverlay
                }
            current.copy(
                activeOverlay = updatedOverlay,
                trustedSenderInputError =
                    if (target == BlockingContactPickTarget.TRUSTED_SENDER) {
                        fallbackMessage
                    } else {
                        current.trustedSenderInputError
                    },
                trustedSenderInputErrorRes =
                    if (target == BlockingContactPickTarget.TRUSTED_SENDER) {
                        textRes
                    } else {
                        current.trustedSenderInputErrorRes
                    },
                statusBannerMessage = fallbackMessage,
                statusBannerRes = textRes,
                statusBannerIsError = true,
            )
        }
    }

    private fun clearContactsWarningBannerAndMarkGranted() {
        _uiState.update { current ->
            val clearBanner =
                current.statusBannerRes ==
                    BlockingTextResource.Plain(R.string.blocking_status_quarantine_unknown_contacts_needed) ||
                    current.statusBannerRes ==
                    BlockingTextResource.Plain(R.string.blocking_contact_permission_required)
            current.copy(
                isContactsPermissionGranted = true,
                isContactsPermissionPermanentlyDenied = false,
                statusBannerMessage = if (clearBanner) null else current.statusBannerMessage,
                statusBannerRes = if (clearBanner) null else current.statusBannerRes,
                statusBannerIsError = if (clearBanner) false else current.statusBannerIsError,
            )
        }
    }

    fun setQuarantineUnknownSenders(enabled: Boolean) {
        setUnknownSenderQuarantineMode(
            if (enabled) UnknownSenderQuarantineMode.ALL else UnknownSenderQuarantineMode.OFF,
        )
    }

    fun setUnknownSenderQuarantineMode(mode: UnknownSenderQuarantineMode) {
        val hasContacts = repository.hasContactsPermission()
        if (!mode.isEnabled) {
            pendingUnknownSenderQuarantineMode = null
            persistUnknownSenderQuarantine(mode = UnknownSenderQuarantineMode.OFF, hasContacts = hasContacts)
            return
        }
        if (!hasContacts) {
            _uiState.update {
                it.copy(
                    quarantineUnknownSenders = false,
                    unknownSenderQuarantineMode = UnknownSenderQuarantineMode.OFF,
                    isContactsPermissionGranted = false,
                    statusBannerMessage =
                        "Contacts permission is required before unknown senders can be quarantined.",
                    statusBannerRes =
                        BlockingTextResource.Plain(
                            R.string.blocking_status_quarantine_unknown_contacts_needed,
                        ),
                    statusBannerIsError = true,
                )
            }
            return
        }
        persistUnknownSenderQuarantine(mode = mode, hasContacts = true)
    }

    private fun persistUnknownSenderQuarantine(
        mode: UnknownSenderQuarantineMode,
        hasContacts: Boolean,
    ) {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.setUnknownSenderQuarantineMode(mode)
                }
            }.onSuccess {
                val (bannerMessage, bannerRes) =
                    when (mode) {
                        UnknownSenderQuarantineMode.OFF ->
                            "Unknown-sender quarantine turned off." to
                                BlockingTextResource.Plain(R.string.blocking_status_quarantine_unknown_off)

                        UnknownSenderQuarantineMode.LINKS_ONLY ->
                            "Unknown senders with links will be quarantined for review." to
                                BlockingTextResource.Plain(R.string.blocking_status_quarantine_unknown_links_only)

                        UnknownSenderQuarantineMode.ALL ->
                            "Unknown senders will be quarantined for review." to
                                BlockingTextResource.Plain(R.string.blocking_status_quarantine_unknown_on)
                    }
                _uiState.update {
                    it.copy(
                        quarantineUnknownSenders = mode.isEnabled,
                        unknownSenderQuarantineMode = mode,
                        isContactsPermissionGranted = hasContacts,
                        statusBannerMessage = bannerMessage,
                        statusBannerRes = bannerRes,
                        statusBannerIsError = false,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Could not update unknown-sender quarantine setting. Please try again.",
                        statusBannerRes =
                            BlockingTextResource.Plain(R.string.blocking_error_quarantine_unknown_update),
                        statusBannerIsError = true,
                    )
                }
            }
        }
    }

    fun selectTab(tab: BlockingTab) {
        _uiState.update { current ->
            current.copy(
                selectedTab = tab,
                selectedQuarantinedIds =
                    if (tab != BlockingTab.QUARANTINED) {
                        emptySet()
                    } else {
                        current.selectedQuarantinedIds
                    },
                isQuarantineSelectionMode =
                    if (tab != BlockingTab.QUARANTINED) {
                        false
                    } else {
                        current.isQuarantineSelectionMode
                    },
                selectedRuleIds =
                    if (tab != BlockingTab.BLOCK_RULES) {
                        emptySet()
                    } else {
                        current.selectedRuleIds
                    },
                isRuleSelectionMode =
                    if (tab != BlockingTab.BLOCK_RULES) {
                        false
                    } else {
                        current.isRuleSelectionMode
                    },
            )
        }
    }

    fun applyInitialContext(
        sender: String?,
        reportBody: String?,
        openReport: Boolean,
        incidentTimestampEpochMillis: Long? = null,
        subscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    ) {
        val cleanSender = sender?.trim().orEmpty()
        val cleanBody = reportBody?.trim().orEmpty()
        if (openReport && (cleanSender.isNotEmpty() || cleanBody.isNotEmpty())) {
            val initialDraft =
                Report1909Draft(
                    senderAddress = cleanSender,
                    messageExcerpt = cleanBody,
                    incidentTimestampEpochMillis = incidentTimestampEpochMillis?.takeIf { it > 0L } ?: nowMillisProvider(),
                    subscriptionId = subscriptionId.takeIf { it >= 0 } ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                )
            _uiState.update {
                it.copy(
                    activeOverlay =
                        BlockingOverlayState.Report1909(
                            draft = initialDraft,
                            initialDraft = initialDraft,
                        ),
                )
            }
        } else if (cleanSender.isNotEmpty()) {
            val inferredType =
                if (cleanSender.contains("-") && cleanSender.any { it.isLetter() }) {
                    BlockRuleType.HEADER
                } else {
                    BlockRuleType.SENDER
                }
            val inferredKind = BlockingRuleKind.fromBlockRuleType(inferredType)
            invalidateDraftPreviewSnapshot()
            _uiState.update {
                it.copy(
                    selectedTab = BlockingTab.BLOCK_RULES,
                    selectedQuarantinedIds = emptySet(),
                    isQuarantineSelectionMode = false,
                    activeOverlay =
                        BlockingOverlayState.AddRule(
                            draftRuleType = inferredType,
                            draftPattern = cleanSender,
                            draftError = null,
                            draftRuleKind = inferredKind,
                            initialKind = inferredKind,
                            initialPattern = cleanSender,
                        ),
                )
            }
            refreshDraftRulePreview(inferredKind, cleanSender, debounce = false)
        }
    }

    fun retryLoad() {
        _uiState.update { it.copy(contentState = BlockingContentState.Loading) }
        startObservingRules()
    }

    fun retryQuarantinedLoad() {
        _uiState.update { it.copy(quarantinedState = QuarantinedContentState.Loading) }
        startObservingQuarantinedMessages()
    }

    private fun startObservingRules() {
        observeJob?.cancel()
        observeJob =
            viewModelScope.launch {
                repository
                    .observeRules()
                    .distinctUntilChanged()
                    .catch {
                        _uiState.update { current ->
                            current.copy(
                                contentState =
                                    BlockingContentState.Error(
                                        message = "Could not load your local block rules. Tap Retry to try again.",
                                        messageRes = BlockingTextResource.Plain(R.string.blocking_error_load_rules),
                                    ),
                            )
                        }
                    }.collect { rules ->
                        synchronized(statsCacheLock) {
                            allRules = rules
                            ruleDatasetGeneration++
                        }
                        scheduleRuleFiltering(debounce = false)
                    }
            }
    }

    private fun startObservingQuarantinedMessages() {
        observeQuarantinedJob?.cancel()
        quarantineFilterJob?.cancel()
        observeQuarantinedJob =
            viewModelScope.launch {
                var hasLoadedInitial = false
                repository
                    .observeQuarantinedMessages()
                    .distinctUntilChanged()
                    .catch {
                        quarantineFilterJob?.cancel()
                        _uiState.update { current ->
                            current.copy(
                                quarantinedState =
                                    QuarantinedContentState.Error(
                                        message = "Could not load quarantined messages. Tap Retry to try again.",
                                        messageRes =
                                            BlockingTextResource.Plain(R.string.blocking_error_load_quarantined),
                                    ),
                            )
                        }
                    }.collect { messages ->
                        if (hasLoadedInitial && messages == allQuarantinedMessages) {
                            return@collect
                        }
                        hasLoadedInitial = true
                        val nextStats =
                            synchronized(statsCacheLock) {
                                allQuarantinedMessages = messages
                                quarantineDatasetGeneration++
                                resolveSpamProtectionStatsLocked(
                                    rules = allRules,
                                    rulesGeneration = ruleDatasetGeneration,
                                    quarantinedMessages = messages,
                                    quarantineGeneration = quarantineDatasetGeneration,
                                )
                            }
                        _uiState.update { current ->
                            val reconciledOverlay =
                                reconcileQuarantinedOverlay(
                                    overlay = current.activeOverlay,
                                    messages = messages,
                                )
                            current.copy(
                                totalQuarantinedCount = messages.size,
                                activeOverlay = reconciledOverlay,
                                spamStats = nextStats,
                            )
                        }
                        scheduleQuarantineFiltering(debounce = false)
                    }
            }
    }

    fun updateQuarantineSearchQuery(query: String) {
        _uiState.update { it.copy(quarantineSearchQuery = query) }
        scheduleQuarantineFiltering(debounce = true)
    }

    fun selectQuarantineReasonFilter(filter: QuarantineReasonFilter) {
        _uiState.update { it.copy(selectedQuarantineReasonFilter = filter) }
        scheduleQuarantineFiltering(debounce = false)
    }

    fun clearQuarantineFilters() {
        _uiState.update {
            it.copy(
                quarantineSearchQuery = "",
                selectedQuarantineReasonFilter = QuarantineReasonFilter.ALL,
            )
        }
        scheduleQuarantineFiltering(debounce = false)
    }

    fun enterQuarantineSelectionMode() {
        _uiState.update { current ->
            val hasVisibleMessages =
                (current.quarantinedState as? QuarantinedContentState.Populated)
                    ?.messages
                    ?.isNotEmpty() == true
            if (!hasVisibleMessages) return@update current
            current.copy(isQuarantineSelectionMode = true)
        }
    }

    fun toggleQuarantinedSelection(smsId: String) {
        _uiState.update { current ->
            val visibleIds =
                (current.quarantinedState as? QuarantinedContentState.Populated)
                    ?.messages
                    ?.mapTo(HashSet()) { it.smsId }
                    .orEmpty()
            if (smsId !in visibleIds) return@update current
            val nextSelection =
                if (smsId in current.selectedQuarantinedIds) {
                    current.selectedQuarantinedIds - smsId
                } else {
                    current.selectedQuarantinedIds + smsId
                }
            current.copy(
                selectedQuarantinedIds = nextSelection,
                isQuarantineSelectionMode = current.isQuarantineSelectionMode || nextSelection.isNotEmpty(),
            )
        }
    }

    fun selectAllVisibleQuarantined() {
        _uiState.update { current ->
            val visibleIds =
                (current.quarantinedState as? QuarantinedContentState.Populated)
                    ?.messages
                    ?.map { it.smsId }
                    ?.toSet()
                    .orEmpty()
            current.copy(
                selectedQuarantinedIds = visibleIds,
                isQuarantineSelectionMode = current.isQuarantineSelectionMode || visibleIds.isNotEmpty(),
            )
        }
    }

    fun clearQuarantinedSelection() {
        _uiState.update {
            it.copy(
                selectedQuarantinedIds = emptySet(),
                isQuarantineSelectionMode = false,
            )
        }
    }

    fun restoreSelectedQuarantinedMessages() {
        val current = _uiState.value
        val visibleMessages = (current.quarantinedState as? QuarantinedContentState.Populated)?.messages.orEmpty()
        val selectedItems = visibleMessages.filter { it.smsId in current.selectedQuarantinedIds }
        if (selectedItems.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.restoreQuarantinedMessages(selectedItems)
                }
            }.onSuccess { result ->
                val (bannerText, bannerRes) =
                    formatBulkRestoreBanner(
                        count = result.restoredCount,
                        hasBroadRules = result.preservedBroadRuleKinds.isNotEmpty(),
                    )
                _uiState.update { state ->
                    state.copy(
                        selectedQuarantinedIds = emptySet(),
                        isQuarantineSelectionMode = false,
                        statusBannerMessage = bannerText,
                        statusBannerRes = bannerRes,
                        statusBannerIsError = false,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Could not restore selected messages. Please try again.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_error_bulk_restore),
                        statusBannerIsError = true,
                    )
                }
            }
        }
    }

    private fun formatBulkRestoreBanner(
        count: Int,
        hasBroadRules: Boolean,
    ): Pair<String, BlockingTextResource> {
        val baseText =
            if (count == 1) {
                "Restored 1 message to inbox."
            } else {
                "Restored $count messages to inbox."
            }
        val bannerText = if (hasBroadRules) "$baseText Broader block rules remain active." else baseText
        val resId =
            if (hasBroadRules) {
                R.plurals.blocking_status_bulk_restored_with_rules
            } else {
                R.plurals.blocking_status_bulk_restored
            }
        return bannerText to BlockingTextResource.Plural(resId = resId, quantity = count)
    }

    fun blockSelectedQuarantinedSenders() {
        val current = _uiState.value
        val visibleMessages = (current.quarantinedState as? QuarantinedContentState.Populated)?.messages.orEmpty()
        val selectedItems = visibleMessages.filter { it.smsId in current.selectedQuarantinedIds }
        if (selectedItems.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.blockQuarantinedSenders(selectedItems.map { it.senderAddress })
                }
            }.onSuccess { result ->
                val (bannerText, bannerRes, isError) = formatBulkBlockSendersBanner(result)
                val undoAction =
                    if (result.canUndo) {
                        PendingSenderBlockUndo(
                            createdRuleIds = result.createdRuleIds,
                            reEnabledRuleIds = result.reEnabledRuleIds,
                            singleSenderDisplay = null,
                            bannerMessage = bannerText,
                            bannerRes = bannerRes,
                        )
                    } else {
                        null
                    }
                _uiState.update { state ->
                    state.copy(
                        selectedQuarantinedIds = emptySet(),
                        isQuarantineSelectionMode = false,
                        statusBannerMessage = bannerText,
                        statusBannerRes = bannerRes,
                        statusBannerTransfer = null,
                        statusBannerIsError = isError,
                        pendingSenderBlockUndo = undoAction,
                        isUndoingSenderBlock = false,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Could not block selected senders. Please try again.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_error_bulk_block_senders),
                        statusBannerTransfer = null,
                        statusBannerIsError = true,
                        pendingSenderBlockUndo = null,
                        isUndoingSenderBlock = false,
                    )
                }
            }
        }
    }

    private fun formatBulkBlockSendersBanner(result: BatchBlockSendersResult): Triple<String, BlockingTextResource, Boolean> =
        when {
            result.newlyActiveCount > 0 -> formatNewlyBlockedSendersBanner(result)

            result.alreadyBlockedCount > 0 && result.skippedInvalidCount == 0 ->
                Triple(
                    "All selected senders are already blocked.",
                    BlockingTextResource.Plain(R.string.blocking_status_bulk_senders_already_blocked),
                    false,
                )

            result.alreadyBlockedCount > 0 -> {
                val alreadyLabel =
                    if (result.alreadyBlockedCount == 1) {
                        "1 sender already blocked"
                    } else {
                        "${result.alreadyBlockedCount} senders already blocked"
                    }
                Triple(
                    "$alreadyLabel, ${result.skippedInvalidCount} invalid skipped.",
                    BlockingTextResource.BulkBlockSummary(
                        newlyBlockedCount = 0,
                        alreadyBlockedCount = result.alreadyBlockedCount,
                        skippedInvalidCount = result.skippedInvalidCount,
                    ),
                    false,
                )
            }

            else ->
                Triple(
                    "No valid sender addresses to block.",
                    BlockingTextResource.Plain(R.string.blocking_status_bulk_senders_invalid),
                    true,
                )
        }

    private fun formatNewlyBlockedSendersBanner(result: BatchBlockSendersResult): Triple<String, BlockingTextResource, Boolean> {
        val count = result.newlyActiveCount
        val base = if (count == 1) "Blocked 1 sender" else "Blocked $count senders"
        val details =
            buildList {
                if (result.alreadyBlockedCount > 0) add("${result.alreadyBlockedCount} already blocked")
                if (result.skippedInvalidCount > 0) add("${result.skippedInvalidCount} invalid skipped")
            }
        return if (details.isEmpty()) {
            Triple(
                "$base.",
                BlockingTextResource.Plural(
                    resId = R.plurals.blocking_status_bulk_senders_blocked,
                    quantity = count,
                ),
                false,
            )
        } else {
            Triple(
                "$base (${details.joinToString(", ")}).",
                BlockingTextResource.BulkBlockSummary(
                    newlyBlockedCount = count,
                    alreadyBlockedCount = result.alreadyBlockedCount,
                    skippedInvalidCount = result.skippedInvalidCount,
                ),
                false,
            )
        }
    }

    fun requestDeleteSelectedQuarantined() {
        val current = _uiState.value
        val visibleIds =
            (current.quarantinedState as? QuarantinedContentState.Populated)
                ?.messages
                ?.map { it.smsId }
                ?.filter { it in current.selectedQuarantinedIds }
                .orEmpty()
        if (visibleIds.isEmpty()) return
        _uiState.update {
            it.copy(
                activeOverlay =
                    BlockingOverlayState.ConfirmBulkDeleteQuarantined(
                        smsIds = visibleIds,
                        isEmptyQuarantine = false,
                        isFilteredScope = current.hasActiveQuarantineFilters,
                    ),
            )
        }
    }

    fun requestEmptyQuarantine() {
        val current = _uiState.value
        val visibleIds =
            (current.quarantinedState as? QuarantinedContentState.Populated)
                ?.messages
                ?.map { it.smsId }
                .orEmpty()
        if (visibleIds.isEmpty()) return
        _uiState.update {
            it.copy(
                activeOverlay =
                    BlockingOverlayState.ConfirmBulkDeleteQuarantined(
                        smsIds = visibleIds,
                        isEmptyQuarantine = true,
                        isFilteredScope = current.hasActiveQuarantineFilters,
                    ),
            )
        }
    }

    fun requestPermanentBulkDeleteQuarantined() {
        _uiState.update { current ->
            val overlay =
                current.activeOverlay as? BlockingOverlayState.ConfirmBulkDeleteQuarantined
                    ?: return@update current
            current.copy(
                activeOverlay =
                    BlockingOverlayState.ConfirmPermanentBulkDeleteQuarantined(
                        smsIds = overlay.smsIds,
                        isEmptyQuarantine = overlay.isEmptyQuarantine,
                        isFilteredScope = overlay.isFilteredScope,
                    ),
            )
        }
    }

    fun dismissBulkDeleteQuarantinedConfirmation() {
        _uiState.update { current ->
            when (current.activeOverlay) {
                is BlockingOverlayState.ConfirmBulkDeleteQuarantined,
                is BlockingOverlayState.ConfirmPermanentBulkDeleteQuarantined,
                -> current.copy(activeOverlay = BlockingOverlayState.None)
                else -> current
            }
        }
    }

    fun confirmBulkDeleteQuarantined(mode: QuarantineBatchDeleteMode) {
        val targetIds =
            when (val overlay = _uiState.value.activeOverlay) {
                is BlockingOverlayState.ConfirmBulkDeleteQuarantined -> overlay.smsIds
                is BlockingOverlayState.ConfirmPermanentBulkDeleteQuarantined -> overlay.smsIds
                else -> return
            }
        if (targetIds.isEmpty()) {
            dismissBulkDeleteQuarantinedConfirmation()
            return
        }
        _uiState.update { it.copy(activeOverlay = BlockingOverlayState.None) }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.deleteQuarantinedMessages(smsIds = targetIds, mode = mode)
                }
            }.onSuccess { result ->
                val (bannerText, bannerRes) = formatBulkDeleteBanner(mode, result)
                val removedSet = targetIds.toSet()
                _uiState.update { state ->
                    val remainingSelected = state.selectedQuarantinedIds - removedSet
                    state.copy(
                        selectedQuarantinedIds = remainingSelected,
                        isQuarantineSelectionMode = remainingSelected.isNotEmpty(),
                        statusBannerMessage = bannerText,
                        statusBannerRes = bannerRes,
                        statusBannerIsError = false,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update {
                    it.copy(
                        statusBannerMessage =
                            "Could not remove quarantined messages. Make sure this app is your default SMS app and try again.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_error_bulk_delete),
                        statusBannerIsError = true,
                    )
                }
            }
        }
    }

    private fun formatBulkDeleteBanner(
        mode: QuarantineBatchDeleteMode,
        result: BatchDeleteResult,
    ): Pair<String, BlockingTextResource> =
        when (mode) {
            QuarantineBatchDeleteMode.MOVE_TO_RECYCLE_BIN -> {
                val movedCount = result.movedToRecycleBinCount
                if (movedCount > 0) {
                    (
                        if (movedCount == 1) {
                            "Moved 1 quarantined message to Recycle Bin."
                        } else {
                            "Moved $movedCount quarantined messages to Recycle Bin."
                        }
                    ) to
                        BlockingTextResource.Plural(
                            resId = R.plurals.blocking_status_bulk_moved_to_bin,
                            quantity = movedCount,
                        )
                } else {
                    val removedCount = result.affectedCount
                    (
                        if (removedCount == 1) {
                            "Removed 1 orphaned quarantined message."
                        } else {
                            "Removed $removedCount orphaned quarantined messages."
                        }
                    ) to
                        BlockingTextResource.Plural(
                            resId = R.plurals.blocking_status_bulk_removed_orphaned,
                            quantity = removedCount,
                        )
                }
            }

            QuarantineBatchDeleteMode.DELETE_PERMANENTLY -> {
                val count = result.affectedCount
                (
                    if (count == 1) {
                        "Permanently deleted 1 quarantined message."
                    } else {
                        "Permanently deleted $count quarantined messages."
                    }
                ) to
                    BlockingTextResource.Plural(
                        resId = R.plurals.blocking_status_bulk_deleted_permanently,
                        quantity = count,
                    )
            }
        }

    private fun scheduleQuarantineFiltering(debounce: Boolean) {
        quarantineFilterJob?.cancel()
        val filterGeneration = ++quarantineFilterGeneration
        val shouldDebounce = debounce && quarantineSearchDebounceMillis > 0L
        quarantineFilterJob =
            viewModelScope.launch {
                if (shouldDebounce) {
                    delay(quarantineSearchDebounceMillis)
                }
                val snapshot = _uiState.value
                val expectedQuery = snapshot.quarantineSearchQuery
                val expectedReasonFilter = snapshot.selectedQuarantineReasonFilter
                val expectedMessages = allQuarantinedMessages
                val expectedDatasetGeneration = quarantineDatasetGeneration
                val filtered =
                    withContext(computeDispatcher) {
                        filterQuarantinedMessages(
                            messages = expectedMessages,
                            query = expectedQuery,
                            reasonFilter = expectedReasonFilter,
                        )
                    }
                if (filterGeneration != quarantineFilterGeneration ||
                    expectedDatasetGeneration != quarantineDatasetGeneration
                ) {
                    return@launch
                }
                publishFilteredQuarantinedMessages(
                    filtered = filtered,
                    expectedQuery = expectedQuery,
                    expectedReasonFilter = expectedReasonFilter,
                    sourceMessagesEmpty = expectedMessages.isEmpty(),
                )
            }
    }

    private fun publishFilteredQuarantinedMessages(
        filtered: List<QuarantinedMessageItem>,
        expectedQuery: String,
        expectedReasonFilter: QuarantineReasonFilter,
        sourceMessagesEmpty: Boolean,
    ) {
        _uiState.update { current ->
            if (current.quarantineSearchQuery != expectedQuery ||
                current.selectedQuarantineReasonFilter != expectedReasonFilter
            ) {
                return@update current
            }
            val nextState =
                when {
                    sourceMessagesEmpty -> QuarantinedContentState.Empty
                    filtered.isEmpty() ->
                        QuarantinedContentState.FilteredEmpty(
                            searchQuery = expectedQuery,
                            reasonFilter = expectedReasonFilter,
                        )
                    else -> QuarantinedContentState.Populated(filtered)
                }
            val prunedSelection =
                if (current.selectedQuarantinedIds.isEmpty()) {
                    emptySet()
                } else {
                    val visibleIds = filtered.mapTo(HashSet(filtered.size)) { it.smsId }
                    current.selectedQuarantinedIds.filterTo(LinkedHashSet()) { it in visibleIds }
                }
            current.copy(
                quarantinedState = nextState,
                selectedQuarantinedIds = prunedSelection,
                isQuarantineSelectionMode = if (sourceMessagesEmpty) false else current.isQuarantineSelectionMode,
            )
        }
    }

    private fun reconcileQuarantinedOverlay(
        overlay: BlockingOverlayState,
        messages: List<QuarantinedMessageItem>,
    ): BlockingOverlayState =
        when (overlay) {
            is BlockingOverlayState.ReviewingQuarantined -> {
                val refreshed = messages.firstOrNull { it.smsId == overlay.item.smsId }
                if (refreshed != null) {
                    overlay.copy(item = refreshed)
                } else {
                    BlockingOverlayState.None
                }
            }

            is BlockingOverlayState.ConfirmDeleteQuarantined -> {
                val refreshed = messages.firstOrNull { it.smsId == overlay.item.smsId }
                if (refreshed != null) {
                    BlockingOverlayState.ConfirmDeleteQuarantined(refreshed)
                } else {
                    BlockingOverlayState.None
                }
            }

            is BlockingOverlayState.ConfirmPermanentDeleteQuarantined -> {
                val refreshed = messages.firstOrNull { it.smsId == overlay.item.smsId }
                if (refreshed != null) {
                    BlockingOverlayState.ConfirmPermanentDeleteQuarantined(refreshed)
                } else {
                    BlockingOverlayState.None
                }
            }

            is BlockingOverlayState.ConfirmBulkDeleteQuarantined -> {
                val allIds = messages.mapTo(HashSet(messages.size)) { it.smsId }
                val remaining = overlay.smsIds.filter { it in allIds }
                if (remaining.isEmpty()) {
                    BlockingOverlayState.None
                } else {
                    overlay.copy(smsIds = remaining)
                }
            }

            is BlockingOverlayState.ConfirmPermanentBulkDeleteQuarantined -> {
                val allIds = messages.mapTo(HashSet(messages.size)) { it.smsId }
                val remaining = overlay.smsIds.filter { it in allIds }
                if (remaining.isEmpty()) {
                    BlockingOverlayState.None
                } else {
                    overlay.copy(smsIds = remaining)
                }
            }

            else -> overlay
        }

    fun openQuarantinedReview(item: QuarantinedMessageItem) {
        _uiState.update { it.copy(activeOverlay = BlockingOverlayState.ReviewingQuarantined(item)) }
    }

    fun dismissQuarantinedReview() {
        _uiState.update { current ->
            if (current.activeOverlay is BlockingOverlayState.ReviewingQuarantined) {
                current.copy(activeOverlay = BlockingOverlayState.None)
            } else {
                current
            }
        }
    }

    fun requestDeleteQuarantinedMessage(item: QuarantinedMessageItem) {
        _uiState.update {
            it.copy(activeOverlay = BlockingOverlayState.ConfirmDeleteQuarantined(item))
        }
    }

    fun requestPermanentDeleteQuarantinedMessage() {
        _uiState.update { current ->
            val overlay =
                current.activeOverlay as? BlockingOverlayState.ConfirmDeleteQuarantined
                    ?: return@update current
            current.copy(
                activeOverlay = BlockingOverlayState.ConfirmPermanentDeleteQuarantined(overlay.item),
            )
        }
    }

    fun dismissDeleteQuarantinedConfirmation() {
        _uiState.update { current ->
            when (current.activeOverlay) {
                is BlockingOverlayState.ConfirmDeleteQuarantined,
                is BlockingOverlayState.ConfirmPermanentDeleteQuarantined,
                -> current.copy(activeOverlay = BlockingOverlayState.None)
                else -> current
            }
        }
    }

    fun requestDeleteRule(rule: BlockRuleItem) {
        _uiState.update {
            it.copy(activeOverlay = BlockingOverlayState.ConfirmDeleteRule(rule))
        }
    }

    fun dismissDeleteRuleConfirmation() {
        _uiState.update { current ->
            if (current.activeOverlay is BlockingOverlayState.ConfirmDeleteRule) {
                current.copy(activeOverlay = BlockingOverlayState.None)
            } else {
                current
            }
        }
    }

    private fun clearSingleQuarantinedOverlayIfMatches(
        overlay: BlockingOverlayState,
        smsId: String,
    ): BlockingOverlayState =
        when (overlay) {
            is BlockingOverlayState.ReviewingQuarantined ->
                if (overlay.item.smsId == smsId) BlockingOverlayState.None else overlay
            is BlockingOverlayState.ConfirmDeleteQuarantined ->
                if (overlay.item.smsId == smsId) BlockingOverlayState.None else overlay
            is BlockingOverlayState.ConfirmPermanentDeleteQuarantined ->
                if (overlay.item.smsId == smsId) BlockingOverlayState.None else overlay
            else -> overlay
        }

    fun restoreQuarantinedMessage(item: QuarantinedMessageItem) {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.restoreQuarantinedMessage(item)
                }
            }.onSuccess {
                val reason = item.reason
                val broadRulePreserved =
                    reason is QuarantineReason.BlockedRule && reason.ruleKind != BlockingRuleKind.SENDER
                val bannerText =
                    if (broadRulePreserved) {
                        val ruleLabel =
                            (reason as QuarantineReason.BlockedRule)
                                .ruleKind
                                .fallbackDisplayLabel
                                .lowercase(Locale.getDefault())
                        "Message restored to inbox. Your $ruleLabel block rule remains active."
                    } else {
                        "Message restored to inbox."
                    }
                val bannerRes =
                    if (broadRulePreserved) {
                        BlockingTextResource.WithRuleKind(
                            resId = R.string.blocking_status_restored_with_rule,
                            ruleKind = (reason as QuarantineReason.BlockedRule).ruleKind,
                        )
                    } else {
                        BlockingTextResource.Plain(R.string.blocking_status_restored)
                    }
                _uiState.update { current ->
                    current.copy(
                        activeOverlay = clearSingleQuarantinedOverlayIfMatches(current.activeOverlay, item.smsId),
                        statusBannerMessage = bannerText,
                        statusBannerRes = bannerRes,
                        statusBannerIsError = false,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Could not restore message. Please try again.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_error_restore),
                        statusBannerIsError = true,
                    )
                }
            }
        }
    }

    fun deleteQuarantinedMessage(
        item: QuarantinedMessageItem,
        mode: QuarantineBatchDeleteMode = QuarantineBatchDeleteMode.MOVE_TO_RECYCLE_BIN,
    ) {
        _uiState.update { current ->
            current.copy(
                activeOverlay = clearSingleQuarantinedOverlayIfMatches(current.activeOverlay, item.smsId),
            )
        }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.deleteQuarantinedMessage(item.smsId, mode)
                }
            }.onSuccess { result ->
                val (bannerText, bannerRes) = formatBulkDeleteBanner(mode, result)
                _uiState.update { state ->
                    state.copy(
                        selectedQuarantinedIds = state.selectedQuarantinedIds - item.smsId,
                        statusBannerMessage = bannerText,
                        statusBannerRes = bannerRes,
                        statusBannerIsError = false,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update {
                    it.copy(
                        statusBannerMessage =
                            "Could not remove quarantined message. Make sure this app is your default SMS app and try again.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_error_delete_quarantined),
                        statusBannerIsError = true,
                    )
                }
            }
        }
    }

    fun reportQuarantinedMessageTo1909(item: QuarantinedMessageItem) {
        val resolvedSubId = repository.resolveSubscriptionIdForSimSlot(item.simSlot)
        val initialDraft =
            Report1909Draft(
                senderAddress = item.senderAddress,
                messageExcerpt = item.body,
                incidentTimestampEpochMillis = item.timestampEpochMillis.takeIf { it > 0L } ?: nowMillisProvider(),
                subscriptionId = resolvedSubId,
            )
        _uiState.update {
            it.copy(
                activeOverlay =
                    BlockingOverlayState.Report1909(
                        draft = initialDraft,
                        errorMessage = null,
                        isSubmitting = false,
                        initialDraft = initialDraft,
                    ),
            )
        }
    }

    fun blockQuarantinedSender(item: QuarantinedMessageItem) {
        val currentOverlay = _uiState.value.activeOverlay as? BlockingOverlayState.ReviewingQuarantined
        if (currentOverlay != null && currentOverlay.item.smsId == item.smsId && currentOverlay.isBlockingSender) {
            return
        }
        _uiState.update { current ->
            val overlay = current.activeOverlay as? BlockingOverlayState.ReviewingQuarantined
            if (overlay != null && overlay.item.smsId == item.smsId) {
                current.copy(
                    activeOverlay =
                        overlay.copy(
                            errorMessage = null,
                            errorMessageRes = null,
                            isBlockingSender = true,
                        ),
                )
            } else {
                current
            }
        }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.blockQuarantinedSenders(listOf(item.senderAddress))
                }
            }.onSuccess { result ->
                handleSingleSenderBlockSuccess(item = item, result = result)
            }.onFailure { error ->
                if (error is CancellationException) throw error
                handleSingleSenderBlockFailure(
                    item = item,
                    message = "Could not block sender. Please try again.",
                    messageRes = BlockingTextResource.Plain(R.string.blocking_error_block_sender),
                )
            }
        }
    }

    private fun handleSingleSenderBlockSuccess(
        item: QuarantinedMessageItem,
        result: BatchBlockSendersResult,
    ) {
        val displaySender = item.senderAddress.trim()
        when {
            result.newlyActiveCount > 0 -> {
                val bannerText = "Blocked $displaySender."
                val bannerRes = BlockingTextResource.WithArg(R.string.blocking_status_sender_blocked, displaySender)
                val undoAction =
                    if (result.canUndo) {
                        PendingSenderBlockUndo(
                            createdRuleIds = result.createdRuleIds,
                            reEnabledRuleIds = result.reEnabledRuleIds,
                            singleSenderDisplay = displaySender,
                            bannerMessage = bannerText,
                            bannerRes = bannerRes,
                        )
                    } else {
                        null
                    }
                _uiState.update { current ->
                    current.copy(
                        activeOverlay = clearSingleQuarantinedOverlayIfMatches(current.activeOverlay, item.smsId),
                        statusBannerMessage = bannerText,
                        statusBannerRes = bannerRes,
                        statusBannerTransfer = null,
                        statusBannerIsError = false,
                        pendingSenderBlockUndo = undoAction,
                        isUndoingSenderBlock = false,
                    )
                }
            }

            result.alreadyBlockedCount > 0 -> {
                val bannerText = "$displaySender is already blocked."
                val bannerRes =
                    BlockingTextResource.WithArg(
                        R.string.blocking_status_sender_already_blocked,
                        displaySender,
                    )
                _uiState.update { current ->
                    current.copy(
                        activeOverlay = clearSingleQuarantinedOverlayIfMatches(current.activeOverlay, item.smsId),
                        statusBannerMessage = bannerText,
                        statusBannerRes = bannerRes,
                        statusBannerTransfer = null,
                        statusBannerIsError = false,
                        pendingSenderBlockUndo = null,
                        isUndoingSenderBlock = false,
                    )
                }
            }

            else ->
                handleSingleSenderBlockFailure(
                    item = item,
                    message = "Could not block sender because the address is unavailable.",
                    messageRes = BlockingTextResource.Plain(R.string.blocking_status_sender_block_invalid),
                )
        }
    }

    private fun handleSingleSenderBlockFailure(
        item: QuarantinedMessageItem,
        message: String,
        messageRes: BlockingTextResource,
    ) {
        _uiState.update { current ->
            val overlay = current.activeOverlay as? BlockingOverlayState.ReviewingQuarantined
            if (overlay != null && overlay.item.smsId == item.smsId) {
                current.copy(
                    activeOverlay =
                        overlay.copy(
                            errorMessage = message,
                            errorMessageRes = messageRes,
                            isBlockingSender = false,
                        ),
                )
            } else {
                current.copy(
                    statusBannerMessage = message,
                    statusBannerRes = messageRes,
                    statusBannerTransfer = null,
                    statusBannerIsError = true,
                    pendingSenderBlockUndo = null,
                    isUndoingSenderBlock = false,
                )
            }
        }
    }

    fun undoLastSenderBlock() {
        val current = _uiState.value
        val pending = current.activeSenderBlockUndo ?: return
        if (current.isUndoingSenderBlock) return
        _uiState.update { it.copy(isUndoingSenderBlock = true) }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.rollbackBlockedSenders(
                        createdRuleIds = pending.createdRuleIds,
                        reEnabledRuleIds = pending.reEnabledRuleIds,
                        nowEpochMillis = nowMillisProvider(),
                    )
                }
            }.onSuccess { result ->
                val (bannerText, bannerRes) = formatUndoSenderBlockBanner(pending, result)
                _uiState.update {
                    it.copy(
                        statusBannerMessage = bannerText,
                        statusBannerRes = bannerRes,
                        statusBannerTransfer = null,
                        statusBannerIsError = false,
                        pendingSenderBlockUndo = null,
                        isUndoingSenderBlock = false,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Could not undo sender block. Please try again.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_error_undo_sender_block),
                        statusBannerTransfer = null,
                        statusBannerIsError = true,
                        pendingSenderBlockUndo = null,
                        isUndoingSenderBlock = false,
                    )
                }
            }
        }
    }

    private fun formatUndoSenderBlockBanner(
        pending: PendingSenderBlockUndo,
        result: RollbackBlockedSendersResult,
    ): Pair<String, BlockingTextResource> =
        if (pending.singleSenderDisplay != null) {
            "Undid block for ${pending.singleSenderDisplay}." to
                BlockingTextResource.WithArg(
                    R.string.blocking_status_sender_block_undone,
                    pending.singleSenderDisplay,
                )
        } else {
            val count = result.revertedCount.takeIf { it > 0 } ?: pending.totalAffectedCount
            val fallback = if (count == 1) "Undid block for 1 sender." else "Undid block for $count senders."
            fallback to
                BlockingTextResource.Plural(
                    resId = R.plurals.blocking_status_bulk_senders_block_undone,
                    quantity = count,
                )
        }

    fun selectFilter(type: BlockRuleType?) {
        _uiState.update {
            it.copy(
                selectedFilter = type,
                selectedRuleKindFilter = type?.let(BlockingRuleKind::fromBlockRuleType),
            )
        }
        scheduleRuleFiltering(debounce = false)
    }

    fun selectRuleKindFilter(kind: BlockingRuleKind?) {
        _uiState.update {
            it.copy(
                selectedRuleKindFilter = kind,
                selectedFilter = kind?.takeIf { !it.isExtended }?.legacyType,
            )
        }
        scheduleRuleFiltering(debounce = false)
    }

    fun updateRuleSearchQuery(query: String) {
        _uiState.update { it.copy(ruleSearchQuery = query) }
        scheduleRuleFiltering(debounce = true)
    }

    fun clearRuleFilters() {
        _uiState.update {
            it.copy(
                ruleSearchQuery = "",
                selectedRuleKindFilter = null,
                selectedFilter = null,
            )
        }
        scheduleRuleFiltering(debounce = false)
    }

    fun enterRuleSelectionMode() {
        _uiState.update { current ->
            val hasVisibleRules =
                (current.contentState as? BlockingContentState.Populated)
                    ?.rules
                    ?.isNotEmpty() == true
            if (!hasVisibleRules) return@update current
            current.copy(isRuleSelectionMode = true)
        }
    }

    fun toggleRuleSelection(ruleId: String) {
        _uiState.update { current ->
            val visibleIds =
                (current.contentState as? BlockingContentState.Populated)
                    ?.rules
                    ?.mapTo(HashSet()) { it.ruleId }
                    .orEmpty()
            if (ruleId !in visibleIds) return@update current
            val nextSelection =
                if (ruleId in current.selectedRuleIds) {
                    current.selectedRuleIds - ruleId
                } else {
                    current.selectedRuleIds + ruleId
                }
            current.copy(
                selectedRuleIds = nextSelection,
                isRuleSelectionMode = current.isRuleSelectionMode || nextSelection.isNotEmpty(),
            )
        }
    }

    fun selectAllVisibleRules() {
        _uiState.update { current ->
            val visibleIds =
                (current.contentState as? BlockingContentState.Populated)
                    ?.rules
                    ?.map { it.ruleId }
                    ?.toSet()
                    .orEmpty()
            current.copy(
                selectedRuleIds = visibleIds,
                isRuleSelectionMode = current.isRuleSelectionMode || visibleIds.isNotEmpty(),
            )
        }
    }

    fun clearRuleSelection() {
        _uiState.update {
            it.copy(
                selectedRuleIds = emptySet(),
                isRuleSelectionMode = false,
            )
        }
    }

    fun pauseSelectedRules() {
        setSelectedRulesEnabled(enabled = false)
    }

    fun resumeSelectedRules() {
        setSelectedRulesEnabled(enabled = true)
    }

    private fun setSelectedRulesEnabled(enabled: Boolean) {
        val current = _uiState.value
        val visibleRules = (current.contentState as? BlockingContentState.Populated)?.rules.orEmpty()
        val selectedIds = visibleRules.filter { it.ruleId in current.selectedRuleIds }.map { it.ruleId }
        if (selectedIds.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.setRulesEnabled(
                        ruleIds = selectedIds,
                        enabled = enabled,
                        nowEpochMillis = nowMillisProvider(),
                    )
                }
            }.onSuccess { result ->
                val count = result.updatedCount.takeIf { it > 0 } ?: selectedIds.size
                val bannerText =
                    if (enabled) {
                        if (count == 1) "Resumed 1 block rule." else "Resumed $count block rules."
                    } else {
                        if (count == 1) "Paused 1 block rule." else "Paused $count block rules."
                    }
                val resId =
                    if (enabled) {
                        R.plurals.blocking_status_bulk_rules_resumed
                    } else {
                        R.plurals.blocking_status_bulk_rules_paused
                    }
                _uiState.update { state ->
                    state.copy(
                        selectedRuleIds = emptySet(),
                        isRuleSelectionMode = false,
                        statusBannerMessage = bannerText,
                        statusBannerRes = BlockingTextResource.Plural(resId = resId, quantity = count),
                        statusBannerTransfer = null,
                        statusBannerIsError = false,
                        pendingSenderBlockUndo = null,
                        pendingBulkDeleteRulesUndo = null,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update { state ->
                    state.copy(
                        statusBannerMessage = "Could not update selected block rules. Please try again.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_error_bulk_toggle_rules),
                        statusBannerTransfer = null,
                        statusBannerIsError = true,
                        pendingSenderBlockUndo = null,
                        pendingBulkDeleteRulesUndo = null,
                    )
                }
            }
        }
    }

    fun requestDeleteSelectedRules() {
        val current = _uiState.value
        val visibleRules = (current.contentState as? BlockingContentState.Populated)?.rules.orEmpty()
        val selectedIds = visibleRules.filter { it.ruleId in current.selectedRuleIds }.map { it.ruleId }
        if (selectedIds.isEmpty()) return
        _uiState.update {
            it.copy(
                activeOverlay = BlockingOverlayState.ConfirmBulkDeleteRules(ruleIds = selectedIds),
            )
        }
    }

    fun dismissBulkDeleteRulesConfirmation() {
        _uiState.update { current ->
            if (current.activeOverlay is BlockingOverlayState.ConfirmBulkDeleteRules) {
                current.copy(activeOverlay = BlockingOverlayState.None)
            } else {
                current
            }
        }
    }

    fun confirmBulkDeleteRules() {
        val overlay = _uiState.value.activeOverlay as? BlockingOverlayState.ConfirmBulkDeleteRules ?: return
        val ruleIds = overlay.ruleIds.distinct()
        _uiState.update { it.copy(activeOverlay = BlockingOverlayState.None) }
        if (ruleIds.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.removeRules(ruleIds)
                }
            }.onSuccess { result ->
                val count = result.deletedCount
                if (count == 0) return@onSuccess
                val bannerText = if (count == 1) "Removed 1 block rule." else "Removed $count block rules."
                val bannerRes =
                    BlockingTextResource.Plural(
                        resId = R.plurals.blocking_status_bulk_rules_removed,
                        quantity = count,
                    )
                _uiState.update { state ->
                    state.copy(
                        selectedRuleIds = emptySet(),
                        isRuleSelectionMode = false,
                        statusBannerMessage = bannerText,
                        statusBannerRes = bannerRes,
                        statusBannerTransfer = null,
                        statusBannerIsError = false,
                        pendingSenderBlockUndo = null,
                        pendingBulkDeleteRulesUndo =
                            PendingBulkDeleteRulesUndo(
                                deletedRules = result.deletedRules,
                                bannerMessage = bannerText,
                                bannerRes = bannerRes,
                            ),
                        isUndoingBulkDeleteRules = false,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update { state ->
                    state.copy(
                        statusBannerMessage = "Could not remove selected block rules. Please try again.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_error_bulk_delete_rules),
                        statusBannerTransfer = null,
                        statusBannerIsError = true,
                        pendingSenderBlockUndo = null,
                        pendingBulkDeleteRulesUndo = null,
                    )
                }
            }
        }
    }

    fun undoLastBulkDeleteRules() {
        val current = _uiState.value
        val pending = current.activeBulkDeleteRulesUndo ?: return
        if (current.isUndoingBulkDeleteRules) return
        _uiState.update { it.copy(isUndoingBulkDeleteRules = true) }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.restoreDeletedRules(
                        rules = pending.deletedRules,
                        nowEpochMillis = nowMillisProvider(),
                    )
                }
            }.onSuccess { result ->
                val count = result.restoredCount.takeIf { it > 0 } ?: pending.count
                val bannerText = if (count == 1) "Restored 1 block rule." else "Restored $count block rules."
                _uiState.update { state ->
                    state.copy(
                        statusBannerMessage = bannerText,
                        statusBannerRes =
                            BlockingTextResource.Plural(
                                resId = R.plurals.blocking_status_bulk_rules_restored,
                                quantity = count,
                            ),
                        statusBannerTransfer = null,
                        statusBannerIsError = false,
                        pendingBulkDeleteRulesUndo = null,
                        isUndoingBulkDeleteRules = false,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update { state ->
                    state.copy(
                        statusBannerMessage = "Could not restore deleted block rules. Please try again.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_error_undo_bulk_delete_rules),
                        statusBannerTransfer = null,
                        statusBannerIsError = true,
                        pendingBulkDeleteRulesUndo = null,
                        isUndoingBulkDeleteRules = false,
                    )
                }
            }
        }
    }

    fun openAddRuleOverlay(
        initialType: BlockRuleType = BlockRuleType.SENDER,
        initialPattern: String = "",
    ) {
        openAddRuleOverlay(
            initialKind = BlockingRuleKind.fromBlockRuleType(initialType),
            initialPattern = initialPattern,
        )
    }

    fun openAddRuleOverlay(
        initialKind: BlockingRuleKind,
        initialPattern: String = "",
    ) {
        invalidateDraftPreviewSnapshot()
        _uiState.update {
            it.copy(
                activeOverlay =
                    BlockingOverlayState.AddRule(
                        draftRuleType = initialKind.legacyType,
                        draftPattern = initialPattern,
                        draftError = null,
                        draftRuleKind = initialKind,
                        initialKind = initialKind,
                        initialPattern = initialPattern,
                    ),
            )
        }
        refreshDraftRulePreview(initialKind, initialPattern, debounce = false)
    }

    fun openEditRuleDialog(rule: BlockRuleItem) {
        invalidateDraftPreviewSnapshot()
        _uiState.update {
            it.copy(
                activeOverlay =
                    BlockingOverlayState.AddRule(
                        draftRuleType = rule.kind.legacyType,
                        draftPattern = rule.pattern,
                        draftError = null,
                        draftErrorRes = null,
                        draftRuleKind = rule.kind,
                        initialKind = rule.kind,
                        initialPattern = rule.pattern,
                        editingRuleId = rule.ruleId,
                    ),
            )
        }
        refreshDraftRulePreview(rule.kind, rule.pattern, debounce = false)
    }

    fun dismissAddRuleOverlay() {
        previewJob?.cancel()
        previewJob = null
        invalidateDraftPreviewSnapshot()
        val clearMultiNumber = pendingContactPickTarget == BlockingContactPickTarget.SENDER_RULE
        if (clearMultiNumber) {
            pendingContactPickTarget = null
        }
        if (pendingContactUriAfterPermission?.second == BlockingContactPickTarget.SENDER_RULE) {
            pendingContactUriAfterPermission = null
        }
        _uiState.update { current ->
            if (current.activeOverlay is BlockingOverlayState.AddRule) {
                current.copy(
                    activeOverlay = BlockingOverlayState.None,
                    multiNumberContactChoices =
                        if (clearMultiNumber) emptyList() else current.multiNumberContactChoices,
                )
            } else {
                current
            }
        }
    }

    fun onDraftRuleTypeSelected(type: BlockRuleType) {
        onDraftRuleKindSelected(BlockingRuleKind.fromBlockRuleType(type))
    }

    fun onDraftRuleKindSelected(kind: BlockingRuleKind) {
        var currentPattern: String? = null
        _uiState.update { current ->
            val addRule = current.activeOverlay as? BlockingOverlayState.AddRule ?: return@update current
            currentPattern = addRule.draftPattern
            current.copy(
                activeOverlay =
                    addRule.copy(
                        draftRuleType = kind.legacyType,
                        draftRuleKind = kind,
                        draftError = null,
                        draftErrorRes = null,
                    ),
            )
        }
        currentPattern?.let { pattern ->
            refreshDraftRulePreview(kind, pattern, debounce = false)
        }
    }

    fun onDraftPatternChanged(pattern: String) {
        var currentKind: BlockingRuleKind? = null
        _uiState.update { current ->
            val addRule = current.activeOverlay as? BlockingOverlayState.AddRule ?: return@update current
            currentKind = addRule.draftRuleKind
            current.copy(
                activeOverlay = addRule.copy(draftPattern = pattern, draftError = null, draftErrorRes = null),
            )
        }
        currentKind?.let { kind ->
            refreshDraftRulePreview(kind, pattern, debounce = true)
        }
    }

    fun retryDraftRulePreview() {
        val addRule = _uiState.value.activeOverlay as? BlockingOverlayState.AddRule ?: return
        invalidateDraftPreviewSnapshot()
        repository.invalidateDraftPreviewSnapshot()
        refreshDraftRulePreview(
            kind = addRule.draftRuleKind,
            rawPattern = addRule.draftPattern,
            debounce = false,
        )
    }

    private fun invalidateDraftPreviewSnapshot() {
        activePreviewSnapshot = null
        previewSnapshotGeneration += 1L
    }

    private fun refreshDraftRulePreview(
        kind: BlockingRuleKind,
        rawPattern: String,
        debounce: Boolean,
    ) {
        previewJob?.cancel()
        previewJob = null
        when (val validation = DraftRulePreviewEvaluator.validateDraft(kind, rawPattern)) {
            DraftPreviewValidation.Idle -> {
                updateDraftRulePreviewState(kind, rawPattern, DraftRulePreviewState.Idle)
                return
            }

            is DraftPreviewValidation.Invalid -> {
                updateDraftRulePreviewState(
                    kind,
                    rawPattern,
                    DraftRulePreviewState.InvalidPattern(
                        message = validation.message,
                        messageRes = validation.messageRes,
                    ),
                )
                return
            }

            is DraftPreviewValidation.Ready -> Unit
        }
        val shouldDebounce = debounce && previewDebounceMillis > 0L
        if (!shouldDebounce) {
            updateDraftRulePreviewState(kind, rawPattern, DraftRulePreviewState.Loading)
        }
        previewJob =
            viewModelScope.launch {
                if (shouldDebounce) {
                    delay(previewDebounceMillis)
                    updateDraftRulePreviewState(kind, rawPattern, DraftRulePreviewState.Loading)
                }
                val preview = evaluateDraftPreviewWithSnapshot(kind, rawPattern)
                updateDraftRulePreviewState(kind, rawPattern, preview)
            }
    }

    private suspend fun evaluateDraftPreviewWithSnapshot(
        kind: BlockingRuleKind,
        rawPattern: String,
    ): DraftRulePreviewState {
        val snapshotGeneration = previewSnapshotGeneration
        val cachedSnapshot = activePreviewSnapshot
        val (resolvedSnapshot, preview) =
            runCatching {
                withContext(ioDispatcher) {
                    val snapshot = cachedSnapshot ?: repository.loadDraftRulePreviewSnapshot()
                    repository.previewDraftRuleMatchesWithSnapshot(
                        kind = kind,
                        rawPattern = rawPattern,
                        snapshot = snapshot,
                    )
                }
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                null to
                    DraftRulePreviewState.Error(
                        message = "Could not preview matching messages. Tap Retry to try again.",
                        messageRes = BlockingTextResource.Plain(R.string.blocking_preview_error),
                    )
            }
        if (resolvedSnapshot != null &&
            snapshotGeneration == previewSnapshotGeneration &&
            _uiState.value.activeOverlay is BlockingOverlayState.AddRule
        ) {
            activePreviewSnapshot = resolvedSnapshot
        }
        return preview
    }

    private fun updateDraftRulePreviewState(
        expectedKind: BlockingRuleKind,
        expectedPattern: String,
        previewState: DraftRulePreviewState,
    ) {
        _uiState.update { current ->
            val active = current.activeOverlay as? BlockingOverlayState.AddRule ?: return@update current
            if (active.draftRuleKind != expectedKind || active.draftPattern != expectedPattern) {
                return@update current
            }
            current.copy(activeOverlay = active.copy(previewState = previewState))
        }
    }

    fun saveDraftRule() {
        val addRule = _uiState.value.activeOverlay as? BlockingOverlayState.AddRule ?: return
        val draftKind = addRule.draftRuleKind
        val patternToSave = validateDraftRuleOrReportError(draftKind, addRule.draftPattern) ?: return
        val editingRuleId = addRule.editingRuleId
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    if (editingRuleId != null) {
                        repository.updateRule(
                            ruleId = editingRuleId,
                            kind = draftKind,
                            rawPattern = patternToSave,
                        )
                    } else {
                        repository.addRule(kind = draftKind, rawPattern = patternToSave)
                    }
                }
            }.onSuccess {
                previewJob?.cancel()
                previewJob = null
                invalidateDraftPreviewSnapshot()
                val statusMessage =
                    if (editingRuleId != null) {
                        "Rule updated on this device."
                    } else {
                        "Rule saved on this device."
                    }
                val statusRes =
                    if (editingRuleId != null) {
                        BlockingTextResource.Plain(R.string.blocking_status_rule_updated)
                    } else {
                        BlockingTextResource.Plain(R.string.blocking_status_rule_saved)
                    }
                _uiState.update {
                    it.copy(
                        activeOverlay = BlockingOverlayState.None,
                        statusBannerMessage = statusMessage,
                        statusBannerRes = statusRes,
                        statusBannerIsError = false,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                if (error is DuplicateBlockRuleException) {
                    setDraftRuleError(
                        message = "A block rule with this type and pattern already exists.",
                        res = BlockingTextResource.Plain(R.string.blocking_error_duplicate_rule),
                    )
                } else {
                    setDraftRuleError(
                        message = "Could not save rule. Please try again.",
                        res = BlockingTextResource.Plain(R.string.blocking_error_save_rule),
                    )
                }
            }
        }
    }

    fun toggleRuleEnabled(
        ruleId: String,
        enabled: Boolean,
    ) {
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.setRuleEnabled(ruleId = ruleId, enabled = enabled)
                }
            }.onSuccess { updated ->
                if (updated) {
                    _uiState.update {
                        it.copy(
                            statusBannerMessage = if (enabled) "Block rule resumed." else "Block rule paused.",
                            statusBannerRes =
                                BlockingTextResource.Plain(
                                    if (enabled) {
                                        R.string.blocking_status_rule_resumed
                                    } else {
                                        R.string.blocking_status_rule_paused
                                    },
                                ),
                            statusBannerIsError = false,
                        )
                    }
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Could not update rule status. Please try again.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_error_toggle_rule),
                        statusBannerIsError = true,
                    )
                }
            }
        }
    }

    private fun validateDraftRuleOrReportError(
        kind: BlockingRuleKind,
        rawPattern: String,
    ): String? {
        if (kind.isExtended) {
            return when (val result = ExtendedBlockRuleMatcher.validateAndNormalize(kind, rawPattern)) {
                is ExtendedRuleValidationResult.Valid -> rawPattern.trim()
                is ExtendedRuleValidationResult.Invalid -> {
                    setDraftRuleError(result.message, result.messageRes)
                    null
                }
            }
        }
        val trimmed = rawPattern.trim()
        if (trimmed.isEmpty()) {
            setDraftRuleError(
                message = "Enter a value to block.",
                res = BlockingTextResource.Plain(R.string.blocking_error_rule_value_empty),
            )
            return null
        }
        if (kind == BlockingRuleKind.KEYWORD && trimmed.length < BlockingRepository.MIN_KEYWORD_RULE_LENGTH) {
            setDraftRuleError(
                message = "Keyword must be at least 2 characters.",
                res = BlockingTextResource.Plain(R.string.blocking_error_keyword_min_length),
            )
            return null
        }
        return trimmed
    }

    private fun setDraftRuleError(
        message: String,
        res: BlockingTextResource,
    ) {
        _uiState.update { current ->
            val active = current.activeOverlay as? BlockingOverlayState.AddRule ?: return@update current
            current.copy(
                activeOverlay =
                    active.copy(
                        draftError = message,
                        draftErrorRes = res,
                    ),
            )
        }
    }

    fun removeRule(ruleId: String) {
        _uiState.update { current ->
            val overlay = current.activeOverlay
            if (overlay is BlockingOverlayState.ConfirmDeleteRule && overlay.rule.ruleId == ruleId) {
                current.copy(activeOverlay = BlockingOverlayState.None)
            } else {
                current
            }
        }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.removeRules(listOf(ruleId))
                }
            }.onSuccess { result ->
                val bannerText = "Block rule removed."
                val bannerRes = BlockingTextResource.Plain(R.string.blocking_status_rule_removed)
                _uiState.update { state ->
                    state.copy(
                        selectedRuleIds = state.selectedRuleIds - ruleId,
                        statusBannerMessage = bannerText,
                        statusBannerRes = bannerRes,
                        statusBannerTransfer = null,
                        statusBannerIsError = false,
                        pendingSenderBlockUndo = null,
                        pendingStarterPackUndo = null,
                        pendingBulkDeleteRulesUndo =
                            if (result.deletedRules.isNotEmpty()) {
                                PendingBulkDeleteRulesUndo(
                                    deletedRules = result.deletedRules,
                                    bannerMessage = bannerText,
                                    bannerRes = bannerRes,
                                )
                            } else {
                                null
                            },
                        isUndoingBulkDeleteRules = false,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update { state ->
                    state.copy(
                        statusBannerMessage = "Could not remove rule. Please try again.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_error_remove_rule),
                        statusBannerTransfer = null,
                        statusBannerIsError = true,
                        pendingSenderBlockUndo = null,
                        pendingStarterPackUndo = null,
                        pendingBulkDeleteRulesUndo = null,
                        isUndoingBulkDeleteRules = false,
                    )
                }
            }
        }
    }

    fun openReport1909Dialog(
        senderAddress: String = "",
        messageExcerpt: String = "",
        incidentTimestampEpochMillis: Long? = null,
        subscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    ) {
        val initialDraft =
            Report1909Draft(
                senderAddress = senderAddress,
                messageExcerpt = messageExcerpt,
                incidentTimestampEpochMillis = incidentTimestampEpochMillis?.takeIf { it > 0L } ?: nowMillisProvider(),
                subscriptionId = subscriptionId.takeIf { it >= 0 } ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID,
            )
        _uiState.update {
            it.copy(
                activeOverlay =
                    BlockingOverlayState.Report1909(
                        draft = initialDraft,
                        errorMessage = null,
                        isSubmitting = false,
                        initialDraft = initialDraft,
                    ),
            )
        }
    }

    fun updateReport1909Sender(senderAddress: String) {
        _uiState.update { current ->
            val report = current.activeOverlay as? BlockingOverlayState.Report1909 ?: return@update current
            current.copy(
                activeOverlay =
                    report.copy(
                        draft = report.draft.copy(senderAddress = senderAddress),
                        errorMessage = null,
                        errorMessageRes = null,
                        senderTouched = true,
                    ),
            )
        }
    }

    fun updateReport1909Excerpt(excerpt: String) {
        _uiState.update { current ->
            val report = current.activeOverlay as? BlockingOverlayState.Report1909 ?: return@update current
            current.copy(
                activeOverlay =
                    report.copy(
                        draft = report.draft.copy(messageExcerpt = excerpt),
                        errorMessage = null,
                        errorMessageRes = null,
                        excerptTouched = true,
                    ),
            )
        }
    }

    fun dismissReport1909Dialog() {
        _uiState.update { current ->
            if (current.activeOverlay is BlockingOverlayState.Report1909) {
                current.copy(activeOverlay = BlockingOverlayState.None)
            } else {
                current
            }
        }
    }

    fun confirmSendReport1909() {
        val report = _uiState.value.activeOverlay as? BlockingOverlayState.Report1909 ?: return
        val draft = report.draft
        if (!draft.isValid) {
            updateReport1909Overlay { active ->
                active.copy(
                    submitAttempted = true,
                    errorMessage =
                        "Enter both the spam sender and a brief complaint description before sending to 1909.",
                    errorMessageRes =
                        BlockingTextResource.Plain(R.string.blocking_error_report_1909_incomplete),
                )
            }
            return
        }
        val payload = draft.buildComplaintPayload()
        updateReport1909Overlay { active ->
            active.copy(
                submitAttempted = true,
                isSubmitting = true,
                errorMessage = null,
                errorMessageRes = null,
            )
        }
        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    report1909Dispatcher.queueReportSms(
                        payload = payload,
                        subId = draft.subscriptionId,
                    )
                }
            runCatching {
                withContext(ioDispatcher) {
                    repository.recordReport1909Attempt(
                        senderAddress = draft.senderAddress,
                        complaintExcerpt = draft.messageExcerpt,
                        dispatchedPayload = payload,
                        result = result,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }
            applyReport1909DispatchResult(result)
        }
    }

    private fun applyReport1909DispatchResult(result: Report1909DispatchResult) {
        when (result) {
            Report1909DispatchResult.Queued -> {
                _uiState.update {
                    it.copy(
                        activeOverlay = BlockingOverlayState.None,
                        statusBannerMessage = "Spam report SMS queued to 1909.",
                        statusBannerRes = BlockingTextResource.Plain(R.string.blocking_status_report_1909_queued),
                        statusBannerIsError = false,
                    )
                }
            }

            is Report1909DispatchResult.Failed -> {
                val errorMessage = "Could not queue 1909 report: ${result.reason}"
                updateReport1909Overlay { active ->
                    active.copy(
                        isSubmitting = false,
                        errorMessage = errorMessage,
                        errorMessageRes =
                            BlockingTextResource.WithArg(
                                R.string.blocking_error_report_1909_failed,
                                result.reason,
                            ),
                    )
                }
            }
        }
    }

    private fun updateReport1909Overlay(transform: (BlockingOverlayState.Report1909) -> BlockingOverlayState.Report1909) {
        _uiState.update { current ->
            val active = current.activeOverlay as? BlockingOverlayState.Report1909 ?: return@update current
            current.copy(activeOverlay = transform(active))
        }
    }

    fun openReport1909History() {
        _uiState.update { current ->
            current.copy(activeOverlay = BlockingOverlayState.Report1909History())
        }
    }

    fun dismissReport1909History() {
        _uiState.update { current ->
            if (current.activeOverlay is BlockingOverlayState.Report1909History) {
                current.copy(activeOverlay = BlockingOverlayState.None)
            } else {
                current
            }
        }
    }

    fun updateReport1909HistoryFilter(query: String) {
        _uiState.update { it.copy(report1909HistoryFilterQuery = query) }
    }

    fun clearReport1909HistoryFilter() {
        _uiState.update { it.copy(report1909HistoryFilterQuery = "") }
    }

    fun reReportOrRetryFromHistory(item: Trai1909ReportItem) {
        openReport1909Dialog(
            senderAddress = item.senderAddress,
            messageExcerpt = item.complaintExcerpt,
        )
    }

    fun requestDeleteReport1909HistoryEntry(item: Trai1909ReportItem) {
        _uiState.update { current ->
            val overlay = current.activeOverlay as? BlockingOverlayState.Report1909History ?: return@update current
            current.copy(activeOverlay = overlay.copy(pendingDeleteEntry = item))
        }
    }

    fun dismissDeleteReport1909HistoryConfirmation() {
        _uiState.update { current ->
            val overlay = current.activeOverlay as? BlockingOverlayState.Report1909History ?: return@update current
            if (overlay.pendingDeleteEntry == null) {
                current
            } else {
                current.copy(activeOverlay = overlay.copy(pendingDeleteEntry = null))
            }
        }
    }

    fun dismissReport1909HistoryStatusBanner() {
        _uiState.update { current ->
            val overlay = current.activeOverlay as? BlockingOverlayState.Report1909History ?: return@update current
            current.copy(
                activeOverlay =
                    overlay.copy(
                        statusBannerMessage = null,
                        statusBannerRes = null,
                        statusBannerIsError = false,
                    ),
            )
        }
    }

    fun deleteReport1909HistoryEntry(reportId: String) {
        _uiState.update { current ->
            val overlay = current.activeOverlay as? BlockingOverlayState.Report1909History ?: return@update current
            if (overlay.pendingDeleteEntry?.reportId == reportId) {
                current.copy(activeOverlay = overlay.copy(pendingDeleteEntry = null))
            } else {
                current
            }
        }
        viewModelScope.launch {
            val deleted =
                runCatching {
                    withContext(ioDispatcher) {
                        repository.deleteReport1909Entry(reportId)
                    }
                }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    false
                }
            _uiState.update { current ->
                val overlay = current.activeOverlay as? BlockingOverlayState.Report1909History ?: return@update current
                if (deleted) {
                    current.copy(
                        activeOverlay =
                            overlay.copy(
                                statusBannerMessage = "1909 report history entry removed.",
                                statusBannerRes =
                                    BlockingTextResource.Plain(R.string.blocking_status_report_1909_history_deleted),
                                statusBannerIsError = false,
                            ),
                    )
                } else {
                    current.copy(
                        activeOverlay =
                            overlay.copy(
                                statusBannerMessage = "Could not remove report history entry. Please try again.",
                                statusBannerRes =
                                    BlockingTextResource.Plain(R.string.blocking_error_report_1909_history_delete),
                                statusBannerIsError = true,
                            ),
                    )
                }
            }
        }
    }

    fun dismissStatusBanner() {
        val shouldFlushStarterPackPurge = hasPendingDeferredStarterPackPurge
        _uiState.update {
            it.copy(
                statusBannerMessage = null,
                statusBannerRes = null,
                statusBannerTransfer = null,
                statusBannerIsError = false,
                pendingSenderBlockUndo = null,
                isUndoingSenderBlock = false,
                pendingBulkDeleteRulesUndo = null,
                isUndoingBulkDeleteRules = false,
                pendingStarterPackUndo = null,
                isUndoingStarterPack = false,
            )
        }
        if (shouldFlushStarterPackPurge) {
            flushDeferredStarterPackPurge()
        }
    }

    fun exportBlocklist(openOutputStream: () -> OutputStream?) {
        if (_uiState.value.isBlocklistTransferInProgress) return
        _uiState.update { it.copy(isBlocklistTransferInProgress = true) }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    val rules = repository.getAllRulesSnapshot()
                    val trustedSenders = repository.getTrustedSenders()
                    val json = BlocklistTransferCodec.encodeToJson(rules = rules, trustedSenders = trustedSenders)
                    val stream = checkNotNull(openOutputStream()) { "Output stream unavailable" }
                    stream.use { output ->
                        output.write(json.toByteArray(Charsets.UTF_8))
                        output.flush()
                    }
                    rules.size to trustedSenders.size
                }
            }.onSuccess { (rulesCount, trustedCount) ->
                _uiState.update {
                    it.copy(
                        isBlocklistTransferInProgress = false,
                        statusBannerMessage = formatExportSuccessFallback(rulesCount, trustedCount),
                        statusBannerRes = null,
                        statusBannerTransfer = BlocklistTransferBanner.ExportSuccess(rulesCount, trustedCount),
                        statusBannerIsError = false,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                publishTransferError(BlocklistTransferErrorReason.EXPORT_WRITE_FAILED)
            }
        }
    }

    fun prepareBlocklistImport(
        fileNameHint: String? = null,
        openInputStream: () -> InputStream?,
        resolveFileNameHint: (() -> String?)? = null,
    ) {
        if (_uiState.value.isBlocklistTransferInProgress) return
        _uiState.update { it.copy(isBlocklistTransferInProgress = true) }
        viewModelScope.launch {
            val outcome =
                runCatching {
                    withContext(ioDispatcher) {
                        val resolvedFileNameHint =
                            fileNameHint
                                ?: resolveFileNameHint?.let { resolver ->
                                    runCatching { resolver() }
                                        .onFailure { error ->
                                            if (error is CancellationException) throw error
                                        }.getOrNull()
                                }
                        val stream =
                            openInputStream()
                                ?: return@withContext BlocklistParseResult.Failure(
                                    BlocklistTransferErrorReason.UNREADABLE_STREAM,
                                )
                        val parsedResult =
                            stream.use { input ->
                                BlocklistTransferCodec.parseStream(input, fileNameHint = resolvedFileNameHint)
                            }
                        when (parsedResult) {
                            is BlocklistParseResult.Failure -> parsedResult
                            is BlocklistParseResult.Success -> {
                                val existingRules = repository.getAllRulesSnapshot()
                                val existingTrusted = repository.getTrustedSenders()
                                BlocklistTransferCodec.computePreview(
                                    parsed = parsedResult.parsed,
                                    existingRules = existingRules,
                                    existingTrustedSenders = existingTrusted,
                                )
                            }
                        }
                    }
                }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    BlocklistParseResult.Failure(BlocklistTransferErrorReason.UNREADABLE_STREAM)
                }
            when (outcome) {
                is BlocklistImportPreviewData -> {
                    _uiState.update {
                        it.copy(
                            isBlocklistTransferInProgress = false,
                            activeOverlay =
                                BlockingOverlayState.BlocklistImportPreview(
                                    preview = outcome,
                                    selectedMode = BlocklistImportMode.MERGE,
                                ),
                        )
                    }
                }

                is BlocklistParseResult.Failure -> publishTransferError(outcome.reason)
                else -> publishTransferError(BlocklistTransferErrorReason.UNREADABLE_STREAM)
            }
        }
    }

    fun selectBlocklistImportMode(mode: BlocklistImportMode) {
        _uiState.update { current ->
            val overlay = current.activeOverlay as? BlockingOverlayState.BlocklistImportPreview ?: return@update current
            if (overlay.isApplying) return@update current
            current.copy(activeOverlay = overlay.copy(selectedMode = mode))
        }
    }

    fun dismissBlocklistImportPreview() {
        _uiState.update { current ->
            val overlay = current.activeOverlay as? BlockingOverlayState.BlocklistImportPreview ?: return@update current
            if (overlay.isApplying) return@update current
            current.copy(activeOverlay = BlockingOverlayState.None)
        }
    }

    fun confirmBlocklistImport() {
        val overlay = _uiState.value.activeOverlay as? BlockingOverlayState.BlocklistImportPreview ?: return
        if (overlay.isApplying) return
        val parsed = overlay.preview.parsed
        if (parsed.rules.isEmpty() && parsed.trustedSenders.isEmpty()) return
        _uiState.update {
            it.copy(
                isBlocklistTransferInProgress = true,
                activeOverlay = overlay.copy(isApplying = true),
            )
        }
        viewModelScope.launch {
            val issueVersionBefore = repository.observeLastSystemSyncIssue().value?.version ?: 0L
            runCatching {
                withContext(ioDispatcher) {
                    repository.applyBlocklistImport(
                        parsed = overlay.preview.parsed,
                        mode = overlay.selectedMode,
                    )
                }
            }.onSuccess { result ->
                applyBlocklistImportSuccess(result = result, issueVersionBefore = issueVersionBefore)
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _uiState.update {
                    it.copy(
                        isBlocklistTransferInProgress = false,
                        activeOverlay = BlockingOverlayState.None,
                        statusBannerMessage = formatTransferErrorFallback(BlocklistTransferErrorReason.APPLY_FAILED),
                        statusBannerRes = null,
                        statusBannerTransfer = BlocklistTransferBanner.Error(BlocklistTransferErrorReason.APPLY_FAILED),
                        statusBannerIsError = true,
                    )
                }
            }
        }
    }

    private fun applyBlocklistImportSuccess(
        result: BlocklistImportApplyResult,
        issueVersionBefore: Long,
    ) {
        invalidateDraftPreviewSnapshot()
        val latestIssue = repository.observeLastSystemSyncIssue().value
        if (latestIssue != null && latestIssue.version > issueVersionBefore) {
            _uiState.update {
                it.copy(
                    isBlocklistTransferInProgress = false,
                    activeOverlay = BlockingOverlayState.None,
                )
            }
            publishSystemBlocklistUnavailableBanner(latestIssue.reason)
            return
        }
        _uiState.update {
            it.copy(
                isBlocklistTransferInProgress = false,
                activeOverlay = BlockingOverlayState.None,
                statusBannerMessage = formatImportSuccessFallback(result),
                statusBannerRes = null,
                statusBannerTransfer =
                    BlocklistTransferBanner.ImportSuccess(
                        mode = result.mode,
                        appliedRulesCount = result.appliedRulesCount,
                        appliedTrustedSendersCount = result.appliedTrustedSendersCount,
                        duplicateCount = result.duplicateCount,
                        skippedInvalidCount = result.skippedInvalidCount,
                    ),
                statusBannerIsError = false,
            )
        }
    }

    private fun publishTransferError(reason: BlocklistTransferErrorReason) {
        _uiState.update {
            it.copy(
                isBlocklistTransferInProgress = false,
                statusBannerMessage = formatTransferErrorFallback(reason),
                statusBannerRes = null,
                statusBannerTransfer = BlocklistTransferBanner.Error(reason),
                statusBannerIsError = true,
            )
        }
    }

    private fun formatExportSuccessFallback(
        rulesCount: Int,
        trustedCount: Int,
    ): String {
        val rulesLabel = if (rulesCount == 1) "1 block rule" else "$rulesCount block rules"
        val trustedLabel = if (trustedCount == 1) "1 trusted sender" else "$trustedCount trusted senders"
        return "Exported $rulesLabel and $trustedLabel."
    }

    private fun formatImportSuccessFallback(result: BlocklistImportApplyResult): String {
        val rulesLabel =
            if (result.appliedRulesCount == 1) "1 block rule" else "${result.appliedRulesCount} block rules"
        val trustedLabel =
            if (result.appliedTrustedSendersCount == 1) {
                "1 trusted sender"
            } else {
                "${result.appliedTrustedSendersCount} trusted senders"
            }
        val skippedParts =
            buildList {
                if (result.duplicateCount > 0) {
                    add(if (result.duplicateCount == 1) "1 duplicate" else "${result.duplicateCount} duplicates")
                }
                if (result.skippedInvalidCount > 0) {
                    add("${result.skippedInvalidCount} invalid skipped")
                }
            }
        val verb =
            if (result.mode == BlocklistImportMode.REPLACE) {
                "Replaced blocklist with"
            } else {
                "Merged"
            }
        return if (skippedParts.isEmpty()) {
            "$verb $rulesLabel and $trustedLabel."
        } else {
            "$verb $rulesLabel and $trustedLabel (${skippedParts.joinToString(", ")})."
        }
    }

    private fun formatTransferErrorFallback(reason: BlocklistTransferErrorReason): String =
        when (reason) {
            BlocklistTransferErrorReason.EMPTY_FILE -> "The selected file is empty."
            BlocklistTransferErrorReason.FILE_TOO_LARGE -> "The selected file is too large (maximum 2 MB)."
            BlocklistTransferErrorReason.TOO_MANY_ROWS ->
                "The selected file has too many entries to import at once."
            BlocklistTransferErrorReason.UNSUPPORTED_SCHEMA_VERSION ->
                "This blocklist file uses a newer format that this app version cannot read."
            BlocklistTransferErrorReason.MALFORMED_JSON ->
                "The selected JSON file is not a valid blocklist export."
            BlocklistTransferErrorReason.UNREADABLE_STREAM ->
                "Could not read the selected file. Please try again."
            BlocklistTransferErrorReason.EXPORT_WRITE_FAILED ->
                "Could not export blocklist. Please try again."
            BlocklistTransferErrorReason.APPLY_FAILED ->
                "Could not import blocklist. Your existing rules were not changed."
        }

    private fun scheduleRuleFiltering(debounce: Boolean) {
        ruleFilterJob?.cancel()
        val filterGeneration = ++ruleFilterGeneration
        val shouldDebounce = debounce && ruleSearchDebounceMillis > 0L
        ruleFilterJob =
            viewModelScope.launch {
                if (shouldDebounce) {
                    delay(ruleSearchDebounceMillis)
                }
                val snapshot = _uiState.value
                val expectedQuery = snapshot.ruleSearchQuery
                val expectedFilterKind = snapshot.effectiveFilterKind
                val expectedRules = allRules
                val expectedDatasetGeneration = ruleDatasetGeneration
                val existingIndex =
                    if (cachedRuleSearchIndexGeneration == expectedDatasetGeneration) {
                        cachedRuleSearchIndex
                    } else {
                        null
                    }
                val (filtered, resolvedIndex) =
                    withContext(computeDispatcher) {
                        val index = existingIndex ?: BlockRuleSearchIndex.build(expectedRules)
                        filterBlockRules(
                            index = index,
                            query = expectedQuery,
                            kindFilter = expectedFilterKind,
                        ) to index
                    }
                if (filterGeneration != ruleFilterGeneration ||
                    expectedDatasetGeneration != ruleDatasetGeneration
                ) {
                    return@launch
                }
                cachedRuleSearchIndex = resolvedIndex
                cachedRuleSearchIndexGeneration = expectedDatasetGeneration
                publishFilteredRules(
                    filtered = filtered,
                    expectedQuery = expectedQuery,
                    expectedFilterKind = expectedFilterKind,
                    sourceRules = expectedRules,
                    sourceDatasetGeneration = expectedDatasetGeneration,
                )
            }
    }

    private fun publishFilteredRules(
        filtered: List<BlockRuleItem>,
        expectedQuery: String,
        expectedFilterKind: BlockingRuleKind?,
        sourceRules: List<BlockRuleItem>,
        sourceDatasetGeneration: Long,
    ) {
        val nextContent = resolveBlockRulesContentState(sourceRules, filtered, expectedQuery, expectedFilterKind)
        val (enabledSenderPatterns, sourceRuleIds, starterPackStatuses) =
            resolveRuleMetadata(
                sourceRules = sourceRules,
                sourceDatasetGeneration = sourceDatasetGeneration,
            )
        _uiState.update { current ->
            if (current.ruleSearchQuery != expectedQuery ||
                current.effectiveFilterKind != expectedFilterKind
            ) {
                return@update current
            }
            val nextStats =
                synchronized(statsCacheLock) {
                    resolveSpamProtectionStatsLocked(
                        rules = allRules,
                        rulesGeneration = ruleDatasetGeneration,
                        quarantinedMessages = allQuarantinedMessages,
                        quarantineGeneration = quarantineDatasetGeneration,
                    )
                }
            current.copy(
                contentState = nextContent,
                activeOverlay = reconcileOverlayAfterRulesUpdate(current.activeOverlay, sourceRuleIds),
                spamStats = nextStats,
                enabledBlockedSenderPatterns = enabledSenderPatterns,
                starterPackStatuses = starterPackStatuses,
                selectedRuleIds = pruneSelectedRuleIds(current.selectedRuleIds, filtered),
                isRuleSelectionMode = if (sourceRules.isEmpty()) false else current.isRuleSelectionMode,
            )
        }
    }

    private fun resolveSpamProtectionStatsLocked(
        rules: List<BlockRuleItem>,
        rulesGeneration: Long,
        quarantinedMessages: List<QuarantinedMessageItem>,
        quarantineGeneration: Long,
    ): SpamProtectionStats {
        if (cachedSpamStatsRuleGeneration == rulesGeneration &&
            cachedSpamStatsQuarantineGeneration == quarantineGeneration
        ) {
            return cachedSpamStats
        }
        val computed = computeSpamProtectionStats(rules, quarantinedMessages)
        cachedSpamStats = computed
        cachedSpamStatsRuleGeneration = rulesGeneration
        cachedSpamStatsQuarantineGeneration = quarantineGeneration
        spamStatsRecomputeCount++
        return computed
    }

    private fun resolveRuleMetadata(
        sourceRules: List<BlockRuleItem>,
        sourceDatasetGeneration: Long,
    ): Triple<Set<String>, Set<String>, Map<StarterSpamPackId, StarterSpamPackStatus>> {
        if (cachedRuleMetadataGeneration == sourceDatasetGeneration) {
            return Triple(cachedEnabledBlockedSenderPatterns, cachedSourceRuleIds, cachedStarterPackStatuses)
        }
        val enabledSenderPatterns =
            sourceRules
                .asSequence()
                .filter { it.isEnabled && it.kind == BlockingRuleKind.SENDER }
                .map { BlockRuleMatcher.normalizePattern(BlockRuleType.SENDER, it.pattern) }
                .filter { it.isNotBlank() }
                .toSet()
        val sourceRuleIds = sourceRules.mapTo(HashSet(sourceRules.size)) { it.ruleId }
        val starterPackStatuses = StarterSpamPacks.computeStatuses(sourceRules)
        cachedEnabledBlockedSenderPatterns = enabledSenderPatterns
        cachedSourceRuleIds = sourceRuleIds
        cachedStarterPackStatuses = starterPackStatuses
        cachedRuleMetadataGeneration = sourceDatasetGeneration
        return Triple(enabledSenderPatterns, sourceRuleIds, starterPackStatuses)
    }

    private fun resolveBlockRulesContentState(
        sourceRules: List<BlockRuleItem>,
        filtered: List<BlockRuleItem>,
        expectedQuery: String,
        expectedFilterKind: BlockingRuleKind?,
    ): BlockingContentState =
        when {
            sourceRules.isEmpty() -> BlockingContentState.Empty
            filtered.isEmpty() && (expectedFilterKind != null || expectedQuery.isNotBlank()) ->
                BlockingContentState.FilteredEmpty(
                    activeFilter = expectedFilterKind,
                    searchQuery = expectedQuery,
                )

            filtered.isEmpty() -> BlockingContentState.Empty
            else -> BlockingContentState.Populated(filtered)
        }

    private fun reconcileOverlayAfterRulesUpdate(
        overlay: BlockingOverlayState,
        sourceRuleIds: Set<String>,
    ): BlockingOverlayState =
        when (overlay) {
            is BlockingOverlayState.ConfirmDeleteRule ->
                if (overlay.rule.ruleId in sourceRuleIds) overlay else BlockingOverlayState.None

            is BlockingOverlayState.ConfirmBulkDeleteRules -> {
                val remaining = overlay.ruleIds.filter { it in sourceRuleIds }
                if (remaining.isEmpty()) BlockingOverlayState.None else overlay.copy(ruleIds = remaining)
            }

            else -> overlay
        }

    private fun pruneSelectedRuleIds(
        selectedRuleIds: Set<String>,
        visibleRules: List<BlockRuleItem>,
    ): Set<String> {
        if (selectedRuleIds.isEmpty()) return emptySet()
        val visibleIds = visibleRules.mapTo(HashSet(visibleRules.size)) { it.ruleId }
        return selectedRuleIds.filterTo(LinkedHashSet()) { it in visibleIds }
    }

    fun openStarterSpamPacks() {
        _uiState.update { current ->
            if (current.isBlocklistTransferInProgress || current.applyingStarterPackId != null) {
                return@update current
            }
            current.copy(
                activeOverlay = BlockingOverlayState.StarterSpamPacks,
                starterPacksSheetFeedbackMessage = null,
                starterPacksSheetFeedbackRes = null,
                starterPacksSheetFeedbackIsError = false,
                hasAppliedStarterPackInSheet = false,
            )
        }
    }

    fun dismissStarterSpamPacks(navigateToBlockRules: Boolean = false) {
        _uiState.update { current ->
            if (current.activeOverlay !is BlockingOverlayState.StarterSpamPacks) return@update current
            if (current.applyingStarterPackId != null) return@update current
            val nextTab =
                if (
                    navigateToBlockRules &&
                    current.hasAppliedStarterPackInSheet &&
                    current.selectedTab == BlockingTab.QUARANTINED
                ) {
                    BlockingTab.BLOCK_RULES
                } else {
                    current.selectedTab
                }
            current.copy(
                activeOverlay = BlockingOverlayState.None,
                selectedTab = nextTab,
                starterPacksSheetFeedbackMessage = null,
                starterPacksSheetFeedbackRes = null,
                starterPacksSheetFeedbackIsError = false,
                hasAppliedStarterPackInSheet = false,
            )
        }
    }

    fun applyStarterSpamPack(packId: StarterSpamPackId) {
        val snapshot = _uiState.value
        if (snapshot.applyingStarterPackId != null || snapshot.isBlocklistTransferInProgress) return
        val pack = StarterSpamPacks.findById(packId)
        _uiState.update { it.copy(applyingStarterPackId = packId) }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    val parsed = StarterSpamPacks.toParsedBlocklistImport(pack)
                    repository.applyBlocklistImport(
                        parsed = parsed,
                        mode = BlocklistImportMode.MERGE,
                        nowEpochMillis = nowMillisProvider(),
                        reEnableDisabledDuplicates = true,
                        deferDerivedArtifactPurge = true,
                    )
                }
            }.onSuccess { result ->
                onStarterPackApplied(packId, result)
            }.onFailure { error ->
                if (error is CancellationException) throw error
                onStarterPackApplyFailed()
            }
        }
    }

    private fun onStarterPackApplied(
        packId: StarterSpamPackId,
        result: BlocklistImportApplyResult,
    ) {
        invalidateDraftPreviewSnapshot()
        val bannerRes =
            BlockingTextResource.StarterPackAppliedSummary(
                packId = packId,
                addedRulesCount = result.appliedRulesCount,
                duplicateCount = result.duplicateCount,
                reEnabledRulesCount = result.reEnabledRulesCount,
            )
        val bannerText = formatStarterPackAppliedFallback(packId, result)
        val affectedNewOrReEnabled = result.insertedRuleIds.isNotEmpty() || result.reEnabledRuleIds.isNotEmpty()
        var shouldFlushPreviousPurge = false
        _uiState.update { current ->
            val isSheetOpen = current.activeOverlay is BlockingOverlayState.StarterSpamPacks
            val existingSessionUndo =
                current.pendingStarterPackUndo.takeIf { isSheetOpen && current.hasAppliedStarterPackInSheet }
            if (existingSessionUndo == null && hasPendingDeferredStarterPackPurge) {
                shouldFlushPreviousPurge = true
            }
            val nextPendingUndo =
                buildNextStarterPackUndo(
                    packId = packId,
                    result = result,
                    existingSessionUndo = existingSessionUndo,
                    bannerText = bannerText,
                    bannerRes = bannerRes,
                )
            current.copy(
                applyingStarterPackId = null,
                statusBannerMessage = bannerText,
                statusBannerRes = bannerRes,
                statusBannerTransfer = null,
                statusBannerIsError = false,
                pendingSenderBlockUndo = null,
                pendingBulkDeleteRulesUndo = null,
                pendingStarterPackUndo = nextPendingUndo,
                isUndoingStarterPack = false,
                starterPacksSheetFeedbackMessage = if (isSheetOpen) bannerText else null,
                starterPacksSheetFeedbackRes = if (isSheetOpen) bannerRes else null,
                starterPacksSheetFeedbackIsError = false,
                hasAppliedStarterPackInSheet =
                    isSheetOpen && (current.hasAppliedStarterPackInSheet || affectedNewOrReEnabled),
            )
        }
        if (shouldFlushPreviousPurge) {
            flushDeferredStarterPackPurge()
        }
        if (affectedNewOrReEnabled) {
            hasPendingDeferredStarterPackPurge = true
        }
    }

    private fun buildNextStarterPackUndo(
        packId: StarterSpamPackId,
        result: BlocklistImportApplyResult,
        existingSessionUndo: PendingStarterPackUndo?,
        bannerText: String,
        bannerRes: BlockingTextResource,
    ): PendingStarterPackUndo? {
        val affectedNewOrReEnabled = result.insertedRuleIds.isNotEmpty() || result.reEnabledRuleIds.isNotEmpty()
        return when {
            affectedNewOrReEnabled && existingSessionUndo != null ->
                PendingStarterPackUndo(
                    packId = packId,
                    insertedRuleIds = (existingSessionUndo.insertedRuleIds + result.insertedRuleIds).distinct(),
                    reEnabledRuleIds = (existingSessionUndo.reEnabledRuleIds + result.reEnabledRuleIds).distinct(),
                    appliedPackCount = existingSessionUndo.appliedPackCount + 1,
                    bannerMessage = bannerText,
                    bannerRes = bannerRes,
                )

            affectedNewOrReEnabled ->
                PendingStarterPackUndo(
                    packId = packId,
                    insertedRuleIds = result.insertedRuleIds,
                    reEnabledRuleIds = result.reEnabledRuleIds,
                    appliedPackCount = 1,
                    bannerMessage = bannerText,
                    bannerRes = bannerRes,
                )

            existingSessionUndo != null ->
                existingSessionUndo.copy(
                    bannerMessage = bannerText,
                    bannerRes = bannerRes,
                )

            else -> null
        }
    }

    private fun onStarterPackApplyFailed() {
        _uiState.update { current ->
            val isSheetOpen = current.activeOverlay is BlockingOverlayState.StarterSpamPacks
            val preservePriorSessionUndo = isSheetOpen && current.pendingStarterPackUndo != null
            val errorMsg = "Could not apply starter spam pack. Please try again."
            val errorRes = BlockingTextResource.Plain(R.string.blocking_error_starter_pack_apply)
            current.copy(
                applyingStarterPackId = null,
                statusBannerMessage = if (preservePriorSessionUndo) current.statusBannerMessage else errorMsg,
                statusBannerRes = if (preservePriorSessionUndo) current.statusBannerRes else errorRes,
                statusBannerTransfer = if (preservePriorSessionUndo) current.statusBannerTransfer else null,
                statusBannerIsError = if (preservePriorSessionUndo) current.statusBannerIsError else true,
                pendingStarterPackUndo = if (preservePriorSessionUndo) current.pendingStarterPackUndo else null,
                isUndoingStarterPack = false,
                starterPacksSheetFeedbackMessage = if (isSheetOpen) errorMsg else null,
                starterPacksSheetFeedbackRes = if (isSheetOpen) errorRes else null,
                starterPacksSheetFeedbackIsError = isSheetOpen,
            )
        }
    }

    fun openRuleSimulator() {
        ruleSimulatorJob?.cancel()
        ruleSimulatorJob = null
        ruleSimulatorRecentJob?.cancel()
        _uiState.update { current ->
            current.copy(
                activeOverlay = BlockingOverlayState.RuleSimulator(),
            )
        }
        ruleSimulatorRecentJob =
            viewModelScope.launch {
                val recent =
                    runCatching {
                        withContext(ioDispatcher) {
                            repository.loadRecentMessagesForRuleSimulator()
                        }
                    }.getOrElse { error ->
                        if (error is CancellationException) throw error
                        emptyList()
                    }
                _uiState.update { current ->
                    val simulator = current.activeOverlay as? BlockingOverlayState.RuleSimulator ?: return@update current
                    current.copy(activeOverlay = simulator.copy(recentMessages = recent))
                }
            }
    }

    fun dismissRuleSimulator() {
        ruleSimulatorJob?.cancel()
        ruleSimulatorJob = null
        ruleSimulatorRecentJob?.cancel()
        ruleSimulatorRecentJob = null
        _uiState.update { current ->
            if (current.activeOverlay !is BlockingOverlayState.RuleSimulator) return@update current
            current.copy(activeOverlay = BlockingOverlayState.None)
        }
    }

    fun updateRuleSimulatorSender(sender: String) {
        _uiState.update { current ->
            val simulator = current.activeOverlay as? BlockingOverlayState.RuleSimulator ?: return@update current
            current.copy(
                activeOverlay =
                    simulator.copy(
                        senderInput = sender,
                        selectedRecentSmsId = null,
                        selectedRecentSmsCategory = null,
                        result = null,
                    ),
            )
        }
    }

    fun updateRuleSimulatorBody(body: String) {
        _uiState.update { current ->
            val simulator = current.activeOverlay as? BlockingOverlayState.RuleSimulator ?: return@update current
            current.copy(
                activeOverlay =
                    simulator.copy(
                        bodyInput = body,
                        selectedRecentSmsId = null,
                        selectedRecentSmsCategory = null,
                        result = null,
                    ),
            )
        }
    }

    fun selectRuleSimulatorRecentMessage(sample: BlockingRuleSimulationSampleSms) {
        _uiState.update { current ->
            val simulator = current.activeOverlay as? BlockingOverlayState.RuleSimulator ?: return@update current
            current.copy(
                activeOverlay =
                    simulator.copy(
                        senderInput = sample.senderAddress,
                        bodyInput = sample.body,
                        selectedRecentSmsId = sample.smsId,
                        selectedRecentSmsCategory = sample.storedCategory,
                        result = null,
                    ),
            )
        }
    }

    fun runRuleSimulation() {
        val snapshot = _uiState.value.activeOverlay as? BlockingOverlayState.RuleSimulator ?: return
        if (snapshot.senderInput.isBlank() && snapshot.bodyInput.isBlank()) return
        ruleSimulatorJob?.cancel()
        _uiState.update { current ->
            val simulator = current.activeOverlay as? BlockingOverlayState.RuleSimulator ?: return@update current
            current.copy(activeOverlay = simulator.copy(isSimulating = true))
        }
        ruleSimulatorJob =
            viewModelScope.launch {
                val result =
                    runCatching {
                        withContext(ioDispatcher) {
                            repository.simulateMessageBlocking(
                                senderAddress = snapshot.senderInput,
                                messageBody = snapshot.bodyInput,
                                storedSmsCategory = snapshot.selectedRecentSmsCategory,
                            )
                        }
                    }.getOrElse { error ->
                        if (error is CancellationException) throw error
                        null
                    }
                _uiState.update { current ->
                    val simulator = current.activeOverlay as? BlockingOverlayState.RuleSimulator ?: return@update current
                    current.copy(
                        activeOverlay =
                            simulator.copy(
                                isSimulating = false,
                                result = result,
                            ),
                    )
                }
            }
    }

    fun editRuleFromSimulator(rule: BlockRuleItem) {
        ruleSimulatorJob?.cancel()
        ruleSimulatorJob = null
        ruleSimulatorRecentJob?.cancel()
        ruleSimulatorRecentJob = null
        openEditRuleDialog(rule)
    }

    fun resumePausedRuleFromSimulator(ruleId: String) {
        val simulator = _uiState.value.activeOverlay as? BlockingOverlayState.RuleSimulator ?: return
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) {
                    repository.setRuleEnabled(ruleId, enabled = true, nowEpochMillis = nowMillisProvider())
                }
            }.onSuccess {
                invalidateDraftPreviewSnapshot()
                if (_uiState.value.activeOverlay is BlockingOverlayState.RuleSimulator) {
                    runRuleSimulation()
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }
        }
    }

    fun addRuleFromSimulator(senderAddress: String) {
        ruleSimulatorJob?.cancel()
        ruleSimulatorJob = null
        ruleSimulatorRecentJob?.cancel()
        ruleSimulatorRecentJob = null
        openAddRuleOverlay(
            initialKind = BlockingRuleKind.SENDER,
            initialPattern = senderAddress.trim(),
        )
    }

    fun undoLastStarterPackApply() {
        val snapshot = _uiState.value
        val pending = snapshot.activeStarterPackUndo ?: return
        if (snapshot.isUndoingStarterPack) return
        hasPendingDeferredStarterPackPurge = false
        _uiState.update { it.copy(isUndoingStarterPack = true) }
        viewModelScope.launch {
            runCatching {
                withContext(ioDispatcher) { revertStarterPackRules(pending) }
            }.onSuccess { (removedCount, disabledCount) ->
                onStarterPackUndoSucceeded(pending, removedCount, disabledCount)
            }.onFailure { error ->
                if (error is CancellationException) throw error
                onStarterPackUndoFailed()
            }
        }
    }

    private suspend fun revertStarterPackRules(pending: PendingStarterPackUndo): Pair<Int, Int> {
        val removedCount =
            if (pending.insertedRuleIds.isNotEmpty()) {
                repository.removeRules(pending.insertedRuleIds).deletedRules.size
            } else {
                0
            }
        val disabledCount =
            if (pending.reEnabledRuleIds.isNotEmpty()) {
                repository
                    .setRulesEnabled(
                        ruleIds = pending.reEnabledRuleIds,
                        enabled = false,
                        nowEpochMillis = nowMillisProvider(),
                    ).updatedCount
            } else {
                0
            }
        return removedCount to disabledCount
    }

    private fun onStarterPackUndoSucceeded(
        pending: PendingStarterPackUndo,
        removedCount: Int,
        disabledCount: Int,
    ) {
        invalidateDraftPreviewSnapshot()
        val effectiveRemovedCount = if (removedCount + disabledCount > 0) removedCount else pending.count
        val totalReverted = effectiveRemovedCount + disabledCount
        val bannerRes =
            BlockingTextResource.StarterPackUndone(
                packId = pending.packId,
                removedRulesCount = effectiveRemovedCount,
                reEnabledRevertedCount = disabledCount,
                appliedPackCount = pending.appliedPackCount,
            )
        val rulesLabel = if (totalReverted == 1) "1 block rule" else "$totalReverted block rules"
        _uiState.update {
            it.copy(
                statusBannerMessage = "Undid starter pack: reverted $rulesLabel.",
                statusBannerRes = bannerRes,
                statusBannerTransfer = null,
                statusBannerIsError = false,
                pendingStarterPackUndo = null,
                isUndoingStarterPack = false,
            )
        }
    }

    private fun onStarterPackUndoFailed() {
        _uiState.update {
            it.copy(
                statusBannerMessage = "Could not undo starter spam pack. Please try again.",
                statusBannerRes = BlockingTextResource.Plain(R.string.blocking_error_starter_pack_undo),
                statusBannerTransfer = null,
                statusBannerIsError = true,
                pendingStarterPackUndo = null,
                isUndoingStarterPack = false,
            )
        }
    }

    private fun formatStarterPackAppliedFallback(
        packId: StarterSpamPackId,
        result: BlocklistImportApplyResult,
    ): String {
        val packLabel = packId.name.lowercase(Locale.ROOT).replace('_', ' ')
        val parts = mutableListOf<String>()
        if (result.appliedRulesCount > 0) {
            val addedLabel =
                if (result.appliedRulesCount == 1) "1 block rule" else "${result.appliedRulesCount} block rules"
            parts.add("added $addedLabel")
        }
        if (result.reEnabledRulesCount > 0) {
            val reEnabledLabel =
                if (result.reEnabledRulesCount == 1) {
                    "1 rule re-enabled"
                } else {
                    "${result.reEnabledRulesCount} rules re-enabled"
                }
            parts.add(reEnabledLabel)
        }
        if (result.duplicateCount > 0) {
            val dupLabel =
                if (result.duplicateCount == 1) "1 duplicate" else "${result.duplicateCount} duplicates"
            parts.add("skipped $dupLabel")
        }
        return if (result.appliedRulesCount > 0 || result.reEnabledRulesCount > 0) {
            "Applied $packLabel: ${parts.joinToString(", ")}."
        } else {
            val dupLabel =
                if (result.duplicateCount == 1) "1 duplicate" else "${result.duplicateCount} duplicates"
            "$packLabel already active: skipped $dupLabel."
        }
    }

    companion object {
        const val DEFAULT_PREVIEW_DEBOUNCE_MILLIS = 250L
        const val DEFAULT_QUARANTINE_SEARCH_DEBOUNCE_MILLIS = 200L
        const val DEFAULT_RULE_SEARCH_DEBOUNCE_MILLIS = 200L
    }
}
