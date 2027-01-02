package com.mysmsapp.privatesms.feature.reminders

import android.content.Intent
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.database.EmptyPassbookMergedDuplicateObserver
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PassbookMergedDuplicateObserver
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.ReminderPaymentEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentSource
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageVaultGuard
import com.mysmsapp.privatesms.core.database.ScheduledMessageVaultMatcher
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.SmartReminderWithAccountProjection
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardMapper
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageInput
import com.mysmsapp.privatesms.core.designsystem.component.ScheduledMessagePartStatusInput
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ContactDisplayNameCache
import com.mysmsapp.privatesms.core.telephony.ContactsPermissionRefreshTracker
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
import com.mysmsapp.privatesms.core.telephony.resolveDisplayNamesBatchCached
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsSegmentSplitter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider

sealed interface RemindersUiEvent {
    data class CompletedRemindersCleared(
        val count: Int,
    ) : RemindersUiEvent

    data class ClearCompletedFailed(
        @StringRes val messageRes: Int,
    ) : RemindersUiEvent

    data class ReminderDismissed(
        val reminderId: String,
        val title: String,
    ) : RemindersUiEvent

    data class ReminderReopened(
        val reminderId: String,
        val title: String,
    ) : RemindersUiEvent

    data class ReminderDeleted(
        val reminderId: String,
        val title: String,
    ) : RemindersUiEvent

    data class ReminderCompleted(
        val reminderId: String,
        val title: String,
        val reminderType: ReminderType,
    ) : RemindersUiEvent

    data class ReminderSnoozed(
        val reminderId: String,
        val title: String,
        val snoozeLabel: String,
    ) : RemindersUiEvent

    data class RecurringBillCycleSettled(
        val reminderId: String,
        val title: String,
        val formattedNextDueDate: String,
    ) : RemindersUiEvent

    data class ReminderMutationFailed(
        @StringRes val messageRes: Int,
        val canRetry: Boolean = true,
    ) : RemindersUiEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
class RemindersViewModel(
    private val reminderDao: ReminderScheduleDao,
    private val ledgerDao: ScheduledMessageLedgerDao,
    private val passbookDao: PassbookDao,
    private val coordinator: DirectBootScheduleCoordinator,
    private val radioDispatcher: ScheduledSmsRadioDispatcher,
    private val exactAlarmCapability: ExactAlarmCapability,
    private val financeAuthSessionManager: FinanceAuthSessionManager,
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
    private val vaultAuthSessionManager: VaultAuthSessionManager? = null,
    private val vaultTrashDao: VaultTrashDao? = null,
    private val vaultMembershipResolver: VaultMembershipResolver? = null,
    private val passbookPrivacyPreferencesStore: PassbookPrivacyPreferencesStore? = null,
    private val passbookMergedDuplicateObserver: PassbookMergedDuplicateObserver = EmptyPassbookMergedDuplicateObserver,
) : ViewModel() {
    @Inject
    constructor(
        reminderDao: ReminderScheduleDao,
        ledgerDao: ScheduledMessageLedgerDao,
        passbookDao: PassbookDao,
        coordinator: DirectBootScheduleCoordinator,
        radioDispatcher: ScheduledSmsRadioDispatcher,
        exactAlarmCapability: ExactAlarmCapability,
        financeAuthSessionManager: FinanceAuthSessionManager,
        contactsResolver: ContactsResolver,
        dispatcherProvider: DispatcherProvider,
        vaultAuthSessionManager: VaultAuthSessionManager,
        vaultTrashDaoProvider: Provider<VaultTrashDao>,
        vaultMembershipResolverProvider: Provider<VaultMembershipResolver>,
        passbookPrivacyPreferencesStore: PassbookPrivacyPreferencesStore,
        passbookMergedDuplicateObserver: PassbookMergedDuplicateObserver,
    ) : this(
        reminderDao = reminderDao,
        ledgerDao = ledgerDao,
        passbookDao = passbookDao,
        coordinator = coordinator,
        radioDispatcher = radioDispatcher,
        exactAlarmCapability = exactAlarmCapability,
        financeAuthSessionManager = financeAuthSessionManager,
        contactsResolver = contactsResolver,
        dispatcherProvider = dispatcherProvider,
        vaultAuthSessionManager = vaultAuthSessionManager,
        vaultTrashDao = vaultTrashDaoProvider.get(),
        vaultMembershipResolver = vaultMembershipResolverProvider.get(),
        passbookPrivacyPreferencesStore = passbookPrivacyPreferencesStore,
        passbookMergedDuplicateObserver = passbookMergedDuplicateObserver,
    )

    private val contactDisplayNameCache = ContactDisplayNameCache()
    private val contactsPermissionTracker =
        ContactsPermissionRefreshTracker(
            contactsResolver = contactsResolver,
            displayNameCache = contactDisplayNameCache,
        )
    private val vaultGuard =
        ScheduledMessageVaultGuard(
            ledgerDao = ledgerDao,
            vaultAuthSessionManager = vaultAuthSessionManager,
            vaultTrashDao = vaultTrashDao,
            ioDispatcher = dispatcherProvider.io,
            vaultMembershipResolver = vaultMembershipResolver,
        )

    private enum class LoadStream {
        REMINDERS,
        ATTENTION_SMS,
        AUTOPAY_NOTICES,
    }

    private data class RemindersErrorState(
        @StringRes val messageRes: Int,
        val retryAction: (suspend () -> Unit)? = null,
        val onFailure: (() -> Unit)? = null,
        val isStreamLoadError: Boolean = false,
    )

    private data class ErrorAndLoadState(
        val error: RemindersErrorState?,
        val hasLoadError: Boolean,
    )

    private data class MappedReminderSections(
        val suggestedReminders: List<ReminderCardUiModel>,
        val activeReminders: List<ReminderCardUiModel>,
        val completedReminders: List<ReminderCardUiModel>,
    )

    private data class FilteredReminderSections(
        val trimmedQuery: String,
        val suggestedReminders: List<ReminderCardUiModel>,
        val activeReminders: List<ReminderCardUiModel>,
        val completedReminders: List<ReminderCardUiModel>,
        val autoPayNotices: List<SmartReminderItem>,
        val unpaidBillsTotalPaise: Long,
        val unpaidBillsCount: Int,
        val overdueBillsCount: Int,
    )

    private data class StagedSnooze(
        val reminderId: String,
        val snoozeDurationMillis: Long,
        val previewSnoozedUntilMillis: Long,
    )

    private data class RemindersHeaderState(
        val canScheduleExactAlarms: Boolean,
        val armedDirectBootCount: Int,
        val isFinanceLocked: Boolean,
        val searchQuery: String,
        val isClearingCompleted: Boolean,
    )

    private data class BillPaymentLedgerMutationState(
        val savingReminderId: String? = null,
        val saveSuccessToken: Long = 0L,
        val errorReminderId: String? = null,
        @StringRes val errorMessageRes: Int? = null,
        val confirmationReminderId: String? = null,
        @StringRes val confirmationMessageRes: Int? = null,
        val settlementReminderId: String? = null,
        val settlementNextDueDate: String? = null,
    )

    private data class BillPaymentLedgerUiData(
        val mutationState: BillPaymentLedgerMutationState,
        val passbookDebitCandidates: List<PassbookDebitCandidateUiModel>,
        val hidePassbookBalances: Boolean,
    )

    private val errorFlow = MutableStateFlow<RemindersErrorState?>(null)
    private val failedLoadStreamsFlow = MutableStateFlow<Set<LoadStream>>(emptySet())
    private val remindersStreamRetryTrigger = MutableStateFlow(0)
    private val attentionSmsStreamRetryTrigger = MutableStateFlow(0)
    private val autoPayStreamRetryTrigger = MutableStateFlow(0)
    private val pendingCompletionIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    private val pendingSnoozeFlow = MutableStateFlow<Map<String, StagedSnooze>>(emptyMap())
    private val searchQueryFlow = MutableStateFlow("")
    private val isClearingCompletedFlow = MutableStateFlow(false)
    private val billPaymentLedgerStateFlow = MutableStateFlow(BillPaymentLedgerMutationState())
    internal var currentTimeMillisProvider: () -> Long = System::currentTimeMillis
    internal var zoneIdProvider: () -> ZoneId = ZoneId::systemDefault
    internal var searchFieldsMatcher: SearchFieldsMatcher = ::matchesSearchFields
    private val currentTimeMillisFlow = MutableStateFlow(currentTimeMillisProvider())
    private val uiEventsChannel = Channel<RemindersUiEvent>(Channel.BUFFERED)
    val uiEvents: Flow<RemindersUiEvent> = uiEventsChannel.receiveAsFlow()

    private val errorAndLoadStateFlow: Flow<ErrorAndLoadState> =
        combine(errorFlow, failedLoadStreamsFlow) { error, failedStreams ->
            ErrorAndLoadState(
                error = error,
                hasLoadError = failedStreams.isNotEmpty(),
            )
        }.distinctUntilChanged()

    private val isFinanceLockedFlow: Flow<Boolean> =
        combine(
            financeAuthSessionManager.isAuthStateHydrated,
            financeAuthSessionManager.isFinanceLockEnabled,
            financeAuthSessionManager.isFinanceUnlocked,
            financeAuthSessionManager.hasPinStorageReadError,
        ) { hydrated, lockEnabled, unlocked, hasReadError ->
            val effectiveLockEnabled = lockEnabled || hasReadError
            !hydrated || (effectiveLockEnabled && !unlocked)
        }.distinctUntilChanged()

    private val headerStateFlow: Flow<RemindersHeaderState> =
        combine(
            coordinator.canScheduleExactAlarms,
            coordinator.armedDirectBootCount,
            isFinanceLockedFlow,
            searchQueryFlow,
            isClearingCompletedFlow,
        ) { canExact, armedCount, isFinanceLocked, searchQuery, isClearingCompleted ->
            RemindersHeaderState(
                canScheduleExactAlarms = canExact,
                armedDirectBootCount = armedCount,
                isFinanceLocked = isFinanceLocked,
                searchQuery = searchQuery,
                isClearingCompleted = isClearingCompleted,
            )
        }.distinctUntilChanged()

    private val visibleRemindersFlow: Flow<List<ReminderWithSchedules>> =
        remindersStreamRetryTrigger.flatMapLatest {
            combine(
                reminderDao
                    .observeNonDismissedRemindersWithSchedules()
                    .onEach { failedLoadStreamsFlow.update { it - LoadStream.REMINDERS } }
                    .distinctUntilChanged(),
                vaultGuard.vaultMembershipSnapshotFlow,
            ) { reminders, vaultSnapshot ->
                if (vaultSnapshot == null) {
                    emptyList()
                } else if (vaultSnapshot.isEmpty || reminders.isEmpty()) {
                    reminders
                } else {
                    reminders.filterNot { bundle ->
                        vaultSnapshot.isVaulted(
                            threadId = bundle.reminder.sourceThreadId,
                            normalizedSenderKey = bundle.reminder.normalizedSenderKey,
                            senderAddress = bundle.reminder.conversationSender,
                        )
                    }
                }
            }.distinctUntilChanged()
                .catch { throwable ->
                    if (throwable is CancellationException) throw throwable
                    failedLoadStreamsFlow.update { it + LoadStream.REMINDERS }
                    errorFlow.value =
                        RemindersErrorState(
                            messageRes = R.string.reminders_error_load,
                            retryAction = { retryFailedLoadStreams(reconcile = true) },
                            isStreamLoadError = true,
                        )
                    emit(emptyList())
                }
        }

    private val failingScheduledMessagesFlow: Flow<List<ScheduledMessageWithParts>> =
        attentionSmsStreamRetryTrigger.flatMapLatest {
            ledgerDao
                .observeWithPartsByStates(ATTENTION_MESSAGE_STATES)
                .onEach { failedLoadStreamsFlow.update { it - LoadStream.ATTENTION_SMS } }
                .distinctUntilChanged()
                .catch { throwable ->
                    if (throwable is CancellationException) throw throwable
                    failedLoadStreamsFlow.update { it + LoadStream.ATTENTION_SMS }
                    errorFlow.value =
                        RemindersErrorState(
                            messageRes = R.string.reminders_error_load_sms_alerts,
                            retryAction = { retryFailedLoadStreams(reconcile = true) },
                            isStreamLoadError = true,
                        )
                    emit(emptyList())
                }
        }

    private val autoPayNoticesFlow: Flow<List<SmartReminderWithAccountProjection>> =
        autoPayStreamRetryTrigger.flatMapLatest {
            passbookDao
                .observeRemindersWithAccount()
                .onEach { failedLoadStreamsFlow.update { it - LoadStream.AUTOPAY_NOTICES } }
                .distinctUntilChanged()
                .catch { throwable ->
                    if (throwable is CancellationException) throw throwable
                    failedLoadStreamsFlow.update { it + LoadStream.AUTOPAY_NOTICES }
                    errorFlow.value =
                        RemindersErrorState(
                            messageRes = R.string.reminders_error_load_autopay,
                            retryAction = { retryFailedLoadStreams(reconcile = false) },
                            isStreamLoadError = true,
                        )
                    emit(emptyList())
                }
        }

    private val mappedReminderSectionsFlow: Flow<MappedReminderSections> =
        combine(
            visibleRemindersFlow,
            coordinator.canScheduleExactAlarms,
            pendingCompletionIdsFlow,
            pendingSnoozeFlow,
            currentTimeMillisFlow,
        ) { reminders, canScheduleExactAlarms, pendingCompletionIds, pendingSnoozes, nowEpochMillis ->
            val zoneId = zoneIdProvider()
            MappedReminderSections(
                suggestedReminders =
                    reminders
                        .filter { it.reminder.status == ReminderStatus.SUGGESTED.name }
                        .map { bundle ->
                            mapReminderCard(
                                bundle = bundle,
                                canScheduleExactAlarms = canScheduleExactAlarms,
                                isSuggested = true,
                                nowEpochMillis = nowEpochMillis,
                                zoneId = zoneId,
                            )
                        },
                activeReminders =
                    reminders
                        .filter {
                            it.reminder.status == ReminderStatus.ACTIVE.name &&
                                it.reminder.reminderId !in pendingCompletionIds
                        }.map { bundle ->
                            mapReminderCard(
                                bundle = bundle,
                                canScheduleExactAlarms = canScheduleExactAlarms,
                                isSuggested = false,
                                nowEpochMillis = nowEpochMillis,
                                zoneId = zoneId,
                                stagedSnoozePreviewMillis =
                                    pendingSnoozes[bundle.reminder.reminderId]?.previewSnoozedUntilMillis,
                            )
                        },
                completedReminders =
                    reminders
                        .filter { it.reminder.status == ReminderStatus.COMPLETED.name }
                        .sortedByDescending { it.reminder.updatedAtEpochMillis }
                        .map { bundle -> mapCompletedReminderCard(bundle) },
            )
        }.distinctUntilChanged()
            .flowOn(dispatcherProvider.io)

    private val mappedAttentionMessagesFlow =
        combine(
            failingScheduledMessagesFlow,
            contactsPermissionTracker.refreshTrigger,
            vaultGuard.isVaultLockedFlow,
            vaultGuard.vaultMembershipSnapshotFlow,
        ) { messages, _, isVaultLocked, vaultSnapshot ->
            contactsPermissionTracker.recordCurrentPermission()
            if (isVaultLocked && vaultSnapshot == null) {
                emptyList()
            } else {
                val effectiveVaultSnapshot =
                    if (isVaultLocked) {
                        vaultSnapshot ?: VaultMembershipSnapshot.EMPTY
                    } else {
                        VaultMembershipSnapshot.EMPTY
                    }
                mapNeedsAttentionMessages(
                    messages = messages,
                    contactsResolver = contactsResolver,
                    contactDisplayNameCache = contactDisplayNameCache,
                    vaultMembershipSnapshot = effectiveVaultSnapshot,
                    isVaultLocked = isVaultLocked,
                )
            }
        }.distinctUntilChanged()
            .flowOn(dispatcherProvider.io)

    private val mappedAutoPayNoticesFlow =
        combine(
            autoPayNoticesFlow,
            isFinanceLockedFlow,
            passbookMergedDuplicateObserver
                .observeDroppedDuplicateTransactionIds()
                .catch { throwable ->
                    if (throwable is CancellationException) throw throwable
                    emit(emptySet())
                },
            passbookMergedDuplicateObserver
                .observeHiddenAccountIds()
                .catch { throwable ->
                    if (throwable is CancellationException) throw throwable
                    emit(emptySet())
                },
        ) { autoPayEntities, isFinanceLocked, droppedIds, hiddenAccountIds ->
            if (isFinanceLocked) {
                emptyList()
            } else {
                autoPayEntities.mapNotNull { projection ->
                    val entity = projection.reminder
                    val accountId = projection.accountId
                    if (
                        entity.linkedTransactionId in droppedIds ||
                        (accountId != null && accountId in hiddenAccountIds)
                    ) {
                        null
                    } else {
                        entity.toDomain()
                    }
                }
            }
        }.distinctUntilChanged()
            .flowOn(dispatcherProvider.io)

    private val normalizedSearchQueryFlow: Flow<String> =
        searchQueryFlow
            .map { it.trim() }
            .distinctUntilChanged()

    private val filteredReminderSectionsFlow: Flow<FilteredReminderSections> =
        combine(
            mappedReminderSectionsFlow,
            mappedAutoPayNoticesFlow,
            normalizedSearchQueryFlow,
        ) { sections, autoPayNotices, trimmedQuery ->
            filterReminderSections(
                sections = sections,
                autoPayNotices = autoPayNotices,
                trimmedQuery = trimmedQuery,
                matcher = searchFieldsMatcher,
            )
        }.distinctUntilChanged()
            .flowOn(dispatcherProvider.default)

    private data class BillPaymentRankingContext(
        val reminderId: String,
        val merchantTargets: List<String>,
        val targetAmountsPaise: Set<Long>,
    )

    private val activeBillPaymentLedgerReminderIdFlow = MutableStateFlow<String?>(null)

    fun onBillPaymentLedgerDialogOpened(reminderId: String) {
        activeBillPaymentLedgerReminderIdFlow.value = reminderId.trim().takeIf { it.isNotEmpty() }
    }

    fun onBillPaymentLedgerDialogClosed() {
        activeBillPaymentLedgerReminderIdFlow.value = null
        onClearBillPaymentFeedback()
    }

    private val activeBillPaymentLedgerContextFlow: Flow<BillPaymentRankingContext?> =
        combine(
            activeBillPaymentLedgerReminderIdFlow,
            mappedReminderSectionsFlow,
        ) { activeId, sections ->
            if (activeId == null) {
                null
            } else {
                val reminder =
                    sections.activeReminders.firstOrNull { it.reminderId == activeId }
                        ?: sections.completedReminders.firstOrNull { it.reminderId == activeId }
                BillPaymentRankingContext(
                    reminderId = activeId,
                    merchantTargets =
                        listOfNotNull(reminder?.providerName, reminder?.title)
                            .map(MerchantNormalizer::normalize)
                            .filter { it.isNotBlank() && it != "unknown" }
                            .distinct(),
                    targetAmountsPaise =
                        setOfNotNull(
                            reminder?.amountPaise?.takeIf { it > 0L },
                            reminder?.remainingAmountPaise?.takeIf { it > 0L },
                        ),
                )
            }
        }.distinctUntilChanged()

    private val passbookDebitCandidatesFlow: Flow<List<PassbookDebitCandidateUiModel>> =
        combine(
            isFinanceLockedFlow,
            activeBillPaymentLedgerReminderIdFlow.map { it != null }.distinctUntilChanged(),
        ) { isLocked, isDialogOpen ->
            !isLocked && isDialogOpen
        }.distinctUntilChanged()
            .flatMapLatest { shouldObserve ->
                if (!shouldObserve) {
                    flowOf(emptyList())
                } else {
                    combine(
                        passbookDao.observeRecentUnlinkedDebitTransactions(limit = EXPANDED_BILL_LINK_CANDIDATE_LIMIT),
                        passbookMergedDuplicateObserver
                            .observeDroppedDuplicateTransactionIds()
                            .catch { throwable ->
                                if (throwable is CancellationException) throw throwable
                                emit(emptySet())
                            },
                        passbookMergedDuplicateObserver
                            .observeHiddenAccountIds()
                            .catch { throwable ->
                                if (throwable is CancellationException) throw throwable
                                emit(emptySet())
                            },
                        activeBillPaymentLedgerContextFlow,
                    ) { rows, droppedIds, hiddenAccountIds, rankingContext ->
                        val mapped =
                            rows.mapNotNull { entity ->
                                if (entity.id in droppedIds || entity.accountId in hiddenAccountIds) {
                                    null
                                } else {
                                    mapPassbookDebitCandidate(entity)
                                }
                            }
                        rankPassbookDebitCandidates(mapped, rankingContext)
                    }.catch { throwable ->
                        if (throwable is CancellationException) throw throwable
                        emit(emptyList())
                    }
                }
            }.distinctUntilChanged()
            .flowOn(dispatcherProvider.io)

    private val hidePassbookBalancesFlow: Flow<Boolean> =
        (passbookPrivacyPreferencesStore?.observeHideBalancesDefault() ?: flowOf(false))
            .catch { throwable ->
                if (throwable is CancellationException) throw throwable
                emit(false)
            }.distinctUntilChanged()
            .flowOn(dispatcherProvider.io)

    private val billPaymentLedgerUiDataFlow: Flow<BillPaymentLedgerUiData> =
        combine(
            billPaymentLedgerStateFlow,
            passbookDebitCandidatesFlow,
            hidePassbookBalancesFlow,
            isFinanceLockedFlow,
        ) { mutationState, candidates, hideBalances, isFinanceLocked ->
            BillPaymentLedgerUiData(
                mutationState = mutationState,
                passbookDebitCandidates = if (isFinanceLocked) emptyList() else candidates,
                hidePassbookBalances = hideBalances,
            )
        }.distinctUntilChanged()

    val uiState: StateFlow<RemindersUiState> =
        combine(
            filteredReminderSectionsFlow,
            mappedAttentionMessagesFlow,
            headerStateFlow,
            errorAndLoadStateFlow,
            billPaymentLedgerUiDataFlow,
        ) { filteredSections, attentionSms, headerState, errorAndLoad, paymentLedgerData ->
            if (filteredSections.trimmedQuery != headerState.searchQuery.trim()) {
                return@combine null
            }
            contactsPermissionTracker.syncPermissionIfChanged()
            val errorState = errorAndLoad.error
            val paymentLedgerState = paymentLedgerData.mutationState
            RemindersUiState(
                isLoading = false,
                canScheduleExactAlarms = headerState.canScheduleExactAlarms,
                isDirectBootReady = true,
                armedDirectBootCount = headerState.armedDirectBootCount,
                searchQuery = headerState.searchQuery,
                isClearingCompleted = headerState.isClearingCompleted,
                autoPayNotices =
                    if (headerState.isFinanceLocked) {
                        emptyList()
                    } else {
                        filteredSections.autoPayNotices
                    },
                suggestedReminders = filteredSections.suggestedReminders,
                activeReminders = filteredSections.activeReminders,
                completedReminders = filteredSections.completedReminders,
                unpaidBillsTotalPaise = filteredSections.unpaidBillsTotalPaise,
                unpaidBillsCount = filteredSections.unpaidBillsCount,
                overdueBillsCount = filteredSections.overdueBillsCount,
                needsAttentionMessages = attentionSms,
                isFinanceLocked = headerState.isFinanceLocked,
                hidePassbookBalances = paymentLedgerData.hidePassbookBalances,
                passbookDebitCandidates =
                    if (headerState.isFinanceLocked) {
                        emptyList()
                    } else {
                        paymentLedgerData.passbookDebitCandidates
                    },
                errorMessage = null,
                errorMessageRes = errorState?.messageRes,
                canRetryError = errorState?.retryAction != null || errorAndLoad.hasLoadError,
                hasLoadError = errorAndLoad.hasLoadError,
                savingBillPaymentReminderId = paymentLedgerState.savingReminderId,
                billPaymentSaveSuccessToken = paymentLedgerState.saveSuccessToken,
                billPaymentErrorReminderId = paymentLedgerState.errorReminderId,
                billPaymentErrorMessageRes = paymentLedgerState.errorMessageRes,
                billPaymentConfirmationReminderId = paymentLedgerState.confirmationReminderId,
                billPaymentConfirmationMessageRes = paymentLedgerState.confirmationMessageRes,
                billPaymentSettlementReminderId = paymentLedgerState.settlementReminderId,
                billPaymentSettlementNextDueDate = paymentLedgerState.settlementNextDueDate,
            )
        }.filterNotNull()
            .distinctUntilChanged()
            .flowOn(dispatcherProvider.default)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue =
                    RemindersUiState(
                        isLoading = true,
                        canScheduleExactAlarms = coordinator.canScheduleExactAlarms.value,
                        isFinanceLocked = financeAuthSessionManager.isCurrentlyLocked(),
                    ),
            )

    private fun filterReminderSections(
        sections: MappedReminderSections,
        autoPayNotices: List<SmartReminderItem>,
        trimmedQuery: String,
        matcher: SearchFieldsMatcher,
    ): FilteredReminderSections {
        val isBlankQuery = trimmedQuery.isEmpty()
        val filteredSuggestedReminders =
            if (isBlankQuery) {
                sections.suggestedReminders
            } else {
                sections.suggestedReminders.filter { it.matchesTrimmedSearchQuery(trimmedQuery, matcher) }
            }
        val filteredActiveReminders =
            if (isBlankQuery) {
                sections.activeReminders
            } else {
                sections.activeReminders.filter { it.matchesTrimmedSearchQuery(trimmedQuery, matcher) }
            }
        val filteredCompletedReminders =
            if (isBlankQuery) {
                sections.completedReminders
            } else {
                sections.completedReminders.filter { it.matchesTrimmedSearchQuery(trimmedQuery, matcher) }
            }
        val filteredAutoPayNotices =
            if (isBlankQuery) {
                autoPayNotices
            } else {
                autoPayNotices.filter { it.matchesTrimmedSearchQuery(trimmedQuery, matcher) }
            }
        var unpaidBillsTotalPaise = 0L
        var unpaidBillsCount = 0
        var overdueBillsCount = 0
        for (reminder in filteredActiveReminders) {
            if (reminder.reminderType == ReminderType.BILL) {
                unpaidBillsCount++
                val remaining = reminder.remainingAmountPaise ?: reminder.amountPaise
                if (remaining != null && remaining > 0L) {
                    unpaidBillsTotalPaise += remaining
                }
                if (reminder.isOverdue) {
                    overdueBillsCount++
                }
            }
        }
        return FilteredReminderSections(
            trimmedQuery = trimmedQuery,
            suggestedReminders = filteredSuggestedReminders,
            activeReminders = filteredActiveReminders,
            completedReminders = filteredCompletedReminders,
            autoPayNotices = filteredAutoPayNotices,
            unpaidBillsTotalPaise = unpaidBillsTotalPaise,
            unpaidBillsCount = unpaidBillsCount,
            overdueBillsCount = overdueBillsCount,
        )
    }

    fun onForegroundResume() {
        currentTimeMillisFlow.value = currentTimeMillisProvider()
        contactsPermissionTracker.invalidateAndRefresh()
        if (failedLoadStreamsFlow.value.isNotEmpty()) {
            errorFlow.value = null
            viewModelScope.launch {
                retryFailedLoadStreams(reconcile = true)
            }
            return
        }
        runMutation(R.string.reminders_error_refresh) {
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME)
        }
    }

    @Suppress("LongParameterList")
    fun onCreateReminder(
        title: String,
        reminderType: ReminderType,
        triggerEpochMillis: Long,
        providerName: String? = null,
        recurrenceRule: String? = null,
        alertOffsetsMillis: List<Long> = listOf(0L),
        amountPaise: Long? = null,
    ) {
        val trimmedTitle = title.trim()
        if (trimmedTitle.isEmpty()) return
        val normalizedRecurrenceRule = ReminderRecurrencePreset.normalizeRule(recurrenceRule)
        val effectiveAmountPaise =
            if (reminderType == ReminderType.BILL) {
                amountPaise?.takeIf { it > 0L }
            } else {
                null
            }
        val resolvedTriggers =
            ReminderAlertOffsetMath.computeTriggerEpochMillisList(
                eventEpochMillis = triggerEpochMillis,
                offsetsMillis = alertOffsetsMillis,
            )
        val reminderId = UUID.randomUUID().toString().lowercase()
        runMutation(R.string.reminders_error_save) {
            val now = System.currentTimeMillis()
            val primaryTrigger = resolvedTriggers.firstOrNull { it > now } ?: resolvedTriggers.first()
            coordinator.scheduleReminder(
                reminderId = reminderId,
                scheduleId = ReminderAlertOffsetMath.deterministicScheduleId(reminderId, primaryTrigger),
                reminderType = reminderType,
                title = trimmedTitle,
                providerName = providerName?.trim()?.takeIf { it.isNotBlank() },
                eventEpochMillis = triggerEpochMillis,
                triggerEpochMillis = primaryTrigger,
                amountPaise = effectiveAmountPaise,
                nowEpochMillis = now,
                recurrenceRule = normalizedRecurrenceRule,
            )
            if (resolvedTriggers.size > 1) {
                persistReminderSchedulesAndReconcile(
                    reminderId = reminderId,
                    triggerEpochMillisList = resolvedTriggers,
                    nowEpochMillis = now,
                )
            }
        }
    }

    fun onMarkReminderCompleted(
        reminderId: String,
        title: String? = null,
        reminderType: ReminderType? = null,
    ) {
        pendingCompletionIdsFlow.update { it - reminderId }
        pendingSnoozeFlow.update { it - reminderId }
        runMutationWithResult(
            failureMessageRes = R.string.reminders_error_complete,
            onFailure = {
                uiEventsChannel.trySend(
                    RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_complete),
                )
            },
            onSuccess = { (resolvedTitle, resolvedType) ->
                uiEventsChannel.trySend(
                    RemindersUiEvent.ReminderCompleted(
                        reminderId = reminderId,
                        title = resolvedTitle,
                        reminderType = resolvedType,
                    ),
                )
            },
        ) {
            val metadata = resolveReminderMetadata(reminderId, title, reminderType)
            coordinator.markReminderCompleted(reminderId)
            metadata
        }
    }

    fun onLogPartialPayment(
        reminderId: String,
        amountPaise: Long,
        note: String? = null,
        linkedTransactionId: String? = null,
    ) {
        if (amountPaise <= 0L) return
        if (billPaymentLedgerStateFlow.value.savingReminderId != null) return
        billPaymentLedgerStateFlow.update {
            it.copy(
                savingReminderId = reminderId,
                errorReminderId = null,
                errorMessageRes = null,
                confirmationReminderId = null,
                confirmationMessageRes = null,
                settlementReminderId = null,
                settlementNextDueDate = null,
            )
        }
        val performSave: suspend () -> Unit = {
            persistManualBillPayment(
                reminderId = reminderId,
                amountPaise = amountPaise,
                note = note,
                linkedTransactionId = linkedTransactionId,
            )
        }
        viewModelScope.launch {
            try {
                runCatching { performSave() }
                    .onSuccess { errorFlow.value = null }
                    .onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                        recordBillPaymentSaveFailure(reminderId = reminderId, performSave = performSave)
                    }
            } finally {
                billPaymentLedgerStateFlow.update { current -> current.copy(savingReminderId = null) }
            }
        }
    }

    private suspend fun persistManualBillPayment(
        reminderId: String,
        amountPaise: Long,
        note: String?,
        linkedTransactionId: String?,
    ) {
        val now = currentTimeMillisProvider()
        val outcome =
            coordinator.logManualBillPaymentWithOutcome(
                reminderId = reminderId,
                amountPaise = amountPaise,
                paidAtEpochMillis = now,
                note = note,
                nowEpochMillis = now,
                linkedTransactionId = linkedTransactionId,
            )
        if (outcome.duplicateLinkedTransaction) {
            setBillPaymentLedgerError(reminderId, R.string.reminder_bill_payment_duplicate_transaction_error)
            return
        }
        if (outcome.unsupportedCurrency) {
            setBillPaymentLedgerError(reminderId, R.string.reminder_bill_payment_unsupported_currency_error)
            return
        }
        check(outcome.logged) { "Could not log bill payment for reminder." }
        val nextDueDate = outcome.advancedToNextCycleEpochMillis?.let(TelephonyTimeFormatters::formatDateTime)
        val title = if (nextDueDate != null) resolveReminderTitle(reminderId) else ""
        billPaymentLedgerStateFlow.update { current ->
            current.copy(
                saveSuccessToken = current.saveSuccessToken + 1L,
                errorReminderId = null,
                errorMessageRes = null,
                confirmationReminderId = if (nextDueDate == null) reminderId else null,
                confirmationMessageRes =
                    if (nextDueDate == null) R.string.reminder_bill_payment_saved_notice else null,
                settlementReminderId = if (nextDueDate != null) reminderId else null,
                settlementNextDueDate = nextDueDate,
            )
        }
        if (nextDueDate != null) {
            uiEventsChannel.trySend(
                RemindersUiEvent.RecurringBillCycleSettled(
                    reminderId = reminderId,
                    title = title,
                    formattedNextDueDate = nextDueDate,
                ),
            )
        }
    }

    private fun setBillPaymentLedgerError(
        reminderId: String,
        @StringRes messageRes: Int,
    ) {
        billPaymentLedgerStateFlow.update { current ->
            current.copy(
                errorReminderId = reminderId,
                errorMessageRes = messageRes,
                confirmationReminderId = null,
                confirmationMessageRes = null,
                settlementReminderId = null,
                settlementNextDueDate = null,
            )
        }
    }

    private fun mapPassbookDebitCandidate(entity: FinancialTransactionEntity): PassbookDebitCandidateUiModel? {
        val normalizedCurrency = InrCurrencyFormatter.normalizeCurrencyCode(entity.currencyCode)
        if (normalizedCurrency != InrCurrencyFormatter.DEFAULT_CURRENCY_CODE) {
            return null
        }
        val merchant =
            entity.merchantDisplayName
                .ifBlank { entity.merchantRaw }
                .ifBlank { entity.institution }
        val accountLabel =
            if (entity.last4.isNotBlank()) {
                "${entity.institution} ••••${entity.last4}"
            } else {
                entity.institution
            }
        return PassbookDebitCandidateUiModel(
            transactionId = entity.id,
            merchantDisplayName = merchant,
            amountPaise = entity.amountPaise,
            formattedOccurredAt = TelephonyTimeFormatters.formatDateTime(entity.occurredAtEpochMillis),
            accountLabel = accountLabel,
            occurredAtEpochMillis = entity.occurredAtEpochMillis,
            currencyCode = normalizedCurrency,
        )
    }

    private fun rankPassbookDebitCandidates(
        candidates: List<PassbookDebitCandidateUiModel>,
        rankingContext: BillPaymentRankingContext?,
    ): List<PassbookDebitCandidateUiModel> {
        if (candidates.size <= 1 || rankingContext == null) {
            return candidates
        }
        val merchantTargets = rankingContext.merchantTargets
        val targetAmounts = rankingContext.targetAmountsPaise
        if (merchantTargets.isEmpty() && targetAmounts.isEmpty()) {
            return candidates
        }
        return candidates.sortedWith(
            compareByDescending<PassbookDebitCandidateUiModel> { candidate ->
                val normalizedCandidateMerchant = MerchantNormalizer.normalize(candidate.merchantDisplayName)
                val merchantMatched =
                    normalizedCandidateMerchant != "unknown" &&
                        merchantTargets.any { target ->
                            MerchantNormalizer.areNormalizedEquivalent(normalizedCandidateMerchant, target)
                        }
                val amountMatched = candidate.amountPaise in targetAmounts
                (if (merchantMatched) 2 else 0) + (if (amountMatched) 1 else 0)
            }.thenByDescending { it.occurredAtEpochMillis },
        )
    }

    private fun recordBillPaymentSaveFailure(
        reminderId: String,
        performSave: suspend () -> Unit,
    ) {
        val setError: () -> Unit = {
            billPaymentLedgerStateFlow.update { current ->
                current.copy(
                    errorReminderId = reminderId,
                    errorMessageRes = R.string.reminders_error_save,
                    confirmationReminderId = null,
                    confirmationMessageRes = null,
                )
            }
        }
        setError()
        errorFlow.value =
            RemindersErrorState(
                messageRes = R.string.reminders_error_save,
                retryAction = {
                    billPaymentLedgerStateFlow.update { current ->
                        current.copy(savingReminderId = reminderId, errorReminderId = null, errorMessageRes = null)
                    }
                    try {
                        performSave()
                        errorFlow.value = null
                    } finally {
                        billPaymentLedgerStateFlow.update { current -> current.copy(savingReminderId = null) }
                    }
                },
                onFailure = {
                    setError()
                    uiEventsChannel.trySend(RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_save))
                },
            )
        uiEventsChannel.trySend(RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_save))
    }

    fun onClearBillPaymentFeedback() {
        billPaymentLedgerStateFlow.update { current ->
            current.copy(
                errorReminderId = null,
                errorMessageRes = null,
                confirmationReminderId = null,
                confirmationMessageRes = null,
                settlementReminderId = null,
                settlementNextDueDate = null,
            )
        }
    }

    fun onDeleteBillPayment(
        paymentId: String,
        reminderId: String? = null,
    ) {
        if (paymentId.isBlank()) return
        val targetReminderId =
            reminderId?.trim()?.takeIf { it.isNotEmpty() } ?: activeBillPaymentLedgerReminderIdFlow.value
        if (targetReminderId != null) {
            billPaymentLedgerStateFlow.update { current ->
                current.copy(
                    errorReminderId = null,
                    errorMessageRes = null,
                    confirmationReminderId = null,
                    confirmationMessageRes = null,
                    settlementReminderId = null,
                    settlementNextDueDate = null,
                )
            }
        }
        runMutation(
            failureMessageRes = R.string.reminders_error_delete,
            onFailure = {
                val activeLedgerId = targetReminderId ?: activeBillPaymentLedgerReminderIdFlow.value
                if (activeLedgerId != null) {
                    billPaymentLedgerStateFlow.update { current ->
                        current.copy(
                            errorReminderId = activeLedgerId,
                            errorMessageRes = R.string.reminders_error_delete,
                            confirmationReminderId = null,
                            confirmationMessageRes = null,
                            settlementReminderId = null,
                            settlementNextDueDate = null,
                        )
                    }
                } else {
                    uiEventsChannel.trySend(
                        RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_delete),
                    )
                }
            },
        ) {
            val now = currentTimeMillisProvider()
            coordinator.deleteBillPayment(
                paymentId = paymentId,
                nowEpochMillis = now,
            )
            val activeLedgerId = targetReminderId ?: activeBillPaymentLedgerReminderIdFlow.value
            if (activeLedgerId != null) {
                billPaymentLedgerStateFlow.update { current ->
                    current.copy(
                        errorReminderId = null,
                        errorMessageRes = null,
                        confirmationReminderId = activeLedgerId,
                        confirmationMessageRes = R.string.reminder_bill_payment_deleted_notice,
                        settlementReminderId = null,
                        settlementNextDueDate = null,
                    )
                }
            }
        }
    }

    fun onStageReminderCompletion(reminderId: String) {
        pendingSnoozeFlow.update { it - reminderId }
        val previousIds = pendingCompletionIdsFlow.getAndUpdate { setOf(reminderId) } - reminderId
        if (previousIds.isNotEmpty()) {
            commitReminderCompletions(previousIds)
        }
    }

    fun onCancelStagedReminderCompletion(reminderId: String) {
        pendingCompletionIdsFlow.update { it - reminderId }
    }

    fun onCommitStagedReminderCompletion(reminderId: String) {
        var shouldCommit = false
        pendingCompletionIdsFlow.update { current ->
            if (reminderId in current) {
                shouldCommit = true
                current - reminderId
            } else {
                current
            }
        }
        if (shouldCommit) {
            commitReminderCompletions(setOf(reminderId))
        }
    }

    fun flushStagedCompletions() {
        val toCommit = pendingCompletionIdsFlow.getAndUpdate { emptySet() }
        if (toCommit.isNotEmpty()) {
            commitReminderCompletions(toCommit)
        }
    }

    private fun commitReminderCompletions(reminderIds: Set<String>) {
        runMutation(
            failureMessageRes = R.string.reminders_error_complete,
            onFailure = {
                pendingCompletionIdsFlow.update { current -> current - reminderIds }
                uiEventsChannel.trySend(
                    RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_complete),
                )
            },
        ) {
            reminderIds.forEach { id ->
                coordinator.markReminderCompleted(id)
            }
        }
    }

    fun onStageReminderSnooze(
        reminderId: String,
        snoozeDurationMillis: Long = DEFAULT_SNOOZE_DURATION_MILLIS,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val effectiveDuration = snoozeDurationMillis.coerceAtLeast(MIN_SNOOZE_DURATION_MILLIS)
        val staged =
            StagedSnooze(
                reminderId = reminderId,
                snoozeDurationMillis = effectiveDuration,
                previewSnoozedUntilMillis = nowEpochMillis + effectiveDuration,
            )
        val previous = pendingSnoozeFlow.getAndUpdate { mapOf(reminderId to staged) } - reminderId
        if (previous.isNotEmpty()) {
            commitStagedSnoozes(previous.values)
        }
    }

    fun onCancelStagedReminderSnooze(reminderId: String) {
        pendingSnoozeFlow.update { it - reminderId }
    }

    fun onCommitStagedReminderSnooze(reminderId: String) {
        var toCommit: StagedSnooze? = null
        pendingSnoozeFlow.update { current ->
            val staged = current[reminderId]
            if (staged != null) {
                toCommit = staged
                current - reminderId
            } else {
                current
            }
        }
        toCommit?.let { commitStagedSnoozes(listOf(it)) }
    }

    fun flushStagedSnoozes() {
        val toCommit = pendingSnoozeFlow.getAndUpdate { emptyMap() }
        if (toCommit.isNotEmpty()) {
            commitStagedSnoozes(toCommit.values)
        }
    }

    private fun commitStagedSnoozes(stagedSnoozes: Collection<StagedSnooze>) {
        val failedIds = stagedSnoozes.mapTo(mutableSetOf()) { it.reminderId }
        runMutation(
            failureMessageRes = R.string.reminders_error_snooze,
            onFailure = {
                pendingSnoozeFlow.update { current -> current - failedIds }
                uiEventsChannel.trySend(
                    RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_snooze),
                )
            },
        ) {
            stagedSnoozes.forEach { staged ->
                coordinator.snoozeReminder(staged.reminderId, staged.snoozeDurationMillis)
            }
        }
    }

    override fun onCleared() {
        val completionsToCommit = pendingCompletionIdsFlow.getAndUpdate { emptySet() }
        val snoozesToCommit = pendingSnoozeFlow.getAndUpdate { emptyMap() }.values
        if (completionsToCommit.isNotEmpty() || snoozesToCommit.isNotEmpty()) {
            CoroutineScope(SupervisorJob() + dispatcherProvider.io).launch {
                completionsToCommit.forEach { id ->
                    runCatching { coordinator.markReminderCompleted(id) }
                }
                snoozesToCommit.forEach { staged ->
                    runCatching {
                        coordinator.snoozeReminder(staged.reminderId, staged.snoozeDurationMillis)
                    }
                }
            }
        }
        super.onCleared()
    }

    fun onConfirmSuggestedReminder(reminderId: String) {
        runMutation(R.string.reminders_error_confirm_suggested) {
            coordinator.confirmSuggestedReminder(reminderId)
        }
    }

    fun onDismissReminder(
        reminderId: String,
        title: String? = null,
    ) {
        pendingSnoozeFlow.update { it - reminderId }
        runMutationWithResult(
            failureMessageRes = R.string.reminders_error_dismiss,
            onFailure = {
                uiEventsChannel.trySend(
                    RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_dismiss),
                )
            },
            onSuccess = { resolvedTitle ->
                uiEventsChannel.trySend(
                    RemindersUiEvent.ReminderDismissed(
                        reminderId = reminderId,
                        title = resolvedTitle,
                    ),
                )
            },
        ) {
            val resolvedTitle = resolveReminderTitle(reminderId, title)
            coordinator.dismissReminder(reminderId)
            resolvedTitle
        }
    }

    fun onReopenReminder(
        reminderId: String,
        title: String? = null,
    ) {
        runMutationWithResult(
            failureMessageRes = R.string.reminders_error_reopen,
            onFailure = {
                uiEventsChannel.trySend(
                    RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_reopen),
                )
            },
            onSuccess = { resolvedTitle ->
                uiEventsChannel.trySend(
                    RemindersUiEvent.ReminderReopened(
                        reminderId = reminderId,
                        title = resolvedTitle,
                    ),
                )
            },
        ) {
            val resolvedTitle = resolveReminderTitle(reminderId, title)
            val now = currentTimeMillisProvider()
            coordinator.reopenReminder(
                reminderId = reminderId,
                nowEpochMillis = now,
            )
            resolvedTitle
        }
    }

    fun onRestoreSuggestedReminder(reminderId: String) {
        runMutation(
            failureMessageRes = R.string.reminders_error_restore_suggested,
            onFailure = {
                uiEventsChannel.trySend(
                    RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_restore_suggested),
                )
            },
        ) {
            val now = System.currentTimeMillis()
            withContext(dispatcherProvider.io) {
                reminderDao.updateReminderStatus(
                    reminderId = reminderId,
                    status = ReminderStatus.SUGGESTED.name,
                    updatedAtEpochMillis = now,
                )
            }
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now)
        }
    }

    fun onSearchQueryChange(query: String) {
        searchQueryFlow.value = query
    }

    fun onDeleteReminder(
        reminderId: String,
        title: String? = null,
    ) {
        pendingSnoozeFlow.update { it - reminderId }
        runMutationWithResult(
            failureMessageRes = R.string.reminders_error_delete,
            onFailure = {
                uiEventsChannel.trySend(
                    RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_delete),
                )
            },
            onSuccess = { resolvedTitle ->
                uiEventsChannel.trySend(
                    RemindersUiEvent.ReminderDeleted(
                        reminderId = reminderId,
                        title = resolvedTitle,
                    ),
                )
            },
        ) {
            val resolvedTitle = resolveReminderTitle(reminderId, title)
            coordinator.dismissReminder(reminderId)
            withContext(dispatcherProvider.io) {
                reminderDao.deleteSchedulesForReminder(reminderId)
            }
            resolvedTitle
        }
    }

    fun onClearCompletedReminders() {
        if (!isClearingCompletedFlow.compareAndSet(false, true)) return
        val querySnapshot = searchQueryFlow.value.trim()
        runMutation(
            failureMessageRes = R.string.reminders_error_clear_completed,
            onFailure = {
                uiEventsChannel.trySend(
                    RemindersUiEvent.ClearCompletedFailed(R.string.reminders_error_clear_completed),
                )
            },
        ) {
            isClearingCompletedFlow.value = true
            try {
                val clearedCount =
                    if (querySnapshot.isEmpty()) {
                        coordinator.dismissCompletedReminders()
                    } else {
                        dismissMatchingCompletedReminders(querySnapshot)
                    }
                if (clearedCount > 0) {
                    uiEventsChannel.trySend(RemindersUiEvent.CompletedRemindersCleared(clearedCount))
                }
            } finally {
                isClearingCompletedFlow.value = false
            }
        }
    }

    private suspend fun dismissMatchingCompletedReminders(trimmedQuery: String): Int {
        val matchingIds =
            withContext(dispatcherProvider.io) {
                reminderDao
                    .getCompletedRemindersWithSchedules()
                    .filter { bundle ->
                        mapCompletedReminderCard(bundle).matchesTrimmedSearchQuery(
                            trimmedQuery = trimmedQuery,
                            matcher = searchFieldsMatcher,
                        )
                    }.map { bundle -> bundle.reminder.reminderId }
            }
        if (matchingIds.isEmpty()) return 0
        return coordinator.dismissCompletedRemindersByIds(matchingIds)
    }

    fun onSnoozeReminder(
        reminderId: String,
        snoozeDurationMillis: Long = DEFAULT_SNOOZE_DURATION_MILLIS,
        title: String? = null,
        snoozeLabel: String? = null,
    ) {
        pendingSnoozeFlow.update { it - reminderId }
        val resolvedLabel = snoozeLabel?.takeIf { it.isNotBlank() } ?: formatFallbackSnoozeLabel(snoozeDurationMillis)
        runMutationWithResult(
            failureMessageRes = R.string.reminders_error_snooze,
            onFailure = {
                uiEventsChannel.trySend(
                    RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_snooze),
                )
            },
            onSuccess = { resolvedTitle ->
                uiEventsChannel.trySend(
                    RemindersUiEvent.ReminderSnoozed(
                        reminderId = reminderId,
                        title = resolvedTitle,
                        snoozeLabel = resolvedLabel,
                    ),
                )
            },
        ) {
            val resolvedTitle = resolveReminderTitle(reminderId, title)
            coordinator.snoozeReminder(reminderId, snoozeDurationMillis)
            resolvedTitle
        }
    }

    @Suppress("LongParameterList")
    fun onEditReminder(
        reminderId: String,
        title: String,
        reminderType: ReminderType,
        triggerEpochMillis: Long,
        recurrenceRule: String? = null,
        alertOffsetsMillis: List<Long>? = null,
        providerName: String? = null,
        amountPaise: Long? = null,
        updateBillMetadata: Boolean = false,
    ) {
        val trimmedTitle = title.trim()
        if (trimmedTitle.isEmpty()) return
        pendingSnoozeFlow.update { it - reminderId }
        val normalizedRecurrenceRule = ReminderRecurrencePreset.normalizeRule(recurrenceRule)
        val shouldUpdateBillMetadata = updateBillMetadata || providerName != null || amountPaise != null
        runMutation(R.string.reminders_error_update) {
            val existingBundle =
                withContext(dispatcherProvider.io) {
                    reminderDao.getReminderWithSchedules(reminderId)
                }
            val resolvedBillMetadata =
                resolveEditedBillMetadata(
                    existingBundle = existingBundle,
                    requestedType = reminderType,
                    requestedShouldUpdateBillMetadata = shouldUpdateBillMetadata,
                    requestedProviderName = providerName,
                    requestedAmountPaise = amountPaise,
                )
            dispatchCoordinatorReminderUpdate(
                reminderId = reminderId,
                trimmedTitle = trimmedTitle,
                reminderType = resolvedBillMetadata.reminderType,
                triggerEpochMillis = triggerEpochMillis,
                normalizedRecurrenceRule = normalizedRecurrenceRule,
                shouldUpdateBillMetadata = resolvedBillMetadata.shouldUpdateBillMetadata,
                providerName = resolvedBillMetadata.providerName,
                amountPaise = resolvedBillMetadata.amountPaise,
            )
            reconcileEditedReminderSchedules(
                reminderId = reminderId,
                existingBundle = existingBundle,
                triggerEpochMillis = triggerEpochMillis,
                alertOffsetsMillis = alertOffsetsMillis,
            )
        }
    }

    private suspend fun reconcileEditedReminderSchedules(
        reminderId: String,
        existingBundle: ReminderWithSchedules?,
        triggerEpochMillis: Long,
        alertOffsetsMillis: List<Long>?,
    ) {
        val previouslyFiredTriggers: Map<Long, Pair<Long, Boolean>> =
            existingBundle
                ?.schedules
                ?.mapNotNull { schedule ->
                    val firedAt = schedule.firedAtEpochMillis ?: return@mapNotNull null
                    schedule.triggerEpochMillis to (firedAt to schedule.firedInDirectBoot)
                }?.toMap()
                .orEmpty()
        val effectiveOffsets =
            if (alertOffsetsMillis != null) {
                ReminderAlertOffsetMath.normalizeOffsets(alertOffsetsMillis)
            } else {
                existingBundle?.let { existing ->
                    ReminderAlertOffsetMath.extractOffsetsFromSchedules(
                        eventEpochMillis = existing.reminder.eventEpochMillis,
                        triggerEpochMillisList = existing.schedules.map { it.triggerEpochMillis },
                    )
                } ?: listOf(0L)
            }
        val resolvedTriggers =
            ReminderAlertOffsetMath.computeTriggerEpochMillisList(
                eventEpochMillis = triggerEpochMillis,
                offsetsMillis = effectiveOffsets,
            )
        if (
            resolvedTriggers.size > 1 ||
            resolvedTriggers.first() != triggerEpochMillis ||
            resolvedTriggers.any { it in previouslyFiredTriggers }
        ) {
            persistReminderSchedulesAndReconcile(
                reminderId = reminderId,
                triggerEpochMillisList = resolvedTriggers,
                previouslyFiredTriggers = previouslyFiredTriggers,
            )
        }
    }

    private fun resolveEditedBillMetadata(
        existingBundle: ReminderWithSchedules?,
        requestedType: ReminderType,
        requestedShouldUpdateBillMetadata: Boolean,
        requestedProviderName: String?,
        requestedAmountPaise: Long?,
    ): ResolvedEditedBillMetadata {
        val existingReminder = existingBundle?.reminder
        val existingAmountPaise = existingReminder?.amountPaise
        val isLockedExistingBill =
            financeAuthSessionManager.isCurrentlyLocked() &&
                existingReminder?.reminderType == ReminderType.BILL.name &&
                existingAmountPaise != null &&
                existingAmountPaise > 0L
        return if (isLockedExistingBill) {
            ResolvedEditedBillMetadata(
                reminderType = ReminderType.BILL,
                shouldUpdateBillMetadata = true,
                providerName = existingReminder?.providerName,
                amountPaise = existingAmountPaise,
            )
        } else {
            ResolvedEditedBillMetadata(
                reminderType = requestedType,
                shouldUpdateBillMetadata = requestedShouldUpdateBillMetadata,
                providerName = requestedProviderName,
                amountPaise = requestedAmountPaise,
            )
        }
    }

    private data class ResolvedEditedBillMetadata(
        val reminderType: ReminderType,
        val shouldUpdateBillMetadata: Boolean,
        val providerName: String?,
        val amountPaise: Long?,
    )

    @Suppress("LongParameterList")
    private suspend fun dispatchCoordinatorReminderUpdate(
        reminderId: String,
        trimmedTitle: String,
        reminderType: ReminderType,
        triggerEpochMillis: Long,
        normalizedRecurrenceRule: String?,
        shouldUpdateBillMetadata: Boolean,
        providerName: String?,
        amountPaise: Long?,
    ) {
        if (shouldUpdateBillMetadata) {
            coordinator.updateReminder(
                reminderId = reminderId,
                title = trimmedTitle,
                reminderType = reminderType,
                eventEpochMillis = triggerEpochMillis,
                recurrenceRule = normalizedRecurrenceRule,
                providerName = providerName,
                amountPaise = amountPaise,
            )
        } else {
            coordinator.updateReminder(
                reminderId = reminderId,
                title = trimmedTitle,
                reminderType = reminderType,
                eventEpochMillis = triggerEpochMillis,
                recurrenceRule = normalizedRecurrenceRule,
            )
        }
    }

    private suspend fun persistReminderSchedulesAndReconcile(
        reminderId: String,
        triggerEpochMillisList: List<Long>,
        previouslyFiredTriggers: Map<Long, Pair<Long, Boolean>> = emptyMap(),
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val exactAllowed = exactAlarmCapability.canScheduleExactAlarms()
        val hasFutureTrigger = triggerEpochMillisList.any { it > nowEpochMillis }
        val schedules =
            triggerEpochMillisList.map { trigger ->
                val previousFire = previouslyFiredTriggers[trigger]
                val firedAtEpochMillis =
                    when {
                        previousFire != null -> previousFire.first
                        hasFutureTrigger && trigger <= nowEpochMillis -> nowEpochMillis
                        else -> null
                    }
                val firedInDirectBoot = previousFire?.second ?: false
                ReminderScheduleEntity(
                    scheduleId = ReminderAlertOffsetMath.deterministicScheduleId(reminderId, trigger),
                    reminderId = reminderId,
                    triggerEpochMillis = trigger,
                    exactAlarmGranted = exactAllowed,
                    firedAtEpochMillis = firedAtEpochMillis,
                    firedInDirectBoot = firedInDirectBoot,
                    createdAtEpochMillis = nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                )
            }
        withContext(dispatcherProvider.io) {
            reminderDao.deleteSchedulesForReminder(reminderId)
            reminderDao.upsertSchedules(schedules)
        }
        coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
    }

    fun onRetryFailedSmsParts(scheduleUuid: String) {
        runMutation(R.string.reminders_error_retry_sms_parts) {
            if (vaultGuard.isVaultLocked() && vaultGuard.isScheduleUuidVaulted(scheduleUuid)) return@runMutation
            radioDispatcher.retryFailedParts(scheduleUuid)
        }
    }

    fun onRetryLastError() {
        val pending = errorFlow.value
        if (pending != null) {
            val action = pending.retryAction ?: return
            if (pending.isStreamLoadError) {
                errorFlow.value = null
                viewModelScope.launch {
                    action()
                }
            } else {
                runMutation(pending.messageRes, pending.onFailure, action)
            }
            return
        }
        if (failedLoadStreamsFlow.value.isNotEmpty()) {
            viewModelScope.launch {
                retryFailedLoadStreams(reconcile = true)
            }
        }
    }

    private suspend fun retryFailedLoadStreams(reconcile: Boolean) {
        val failed = failedLoadStreamsFlow.value
        if (LoadStream.REMINDERS in failed || failed.isEmpty()) {
            remindersStreamRetryTrigger.update { it + 1 }
        }
        if (LoadStream.ATTENTION_SMS in failed || failed.isEmpty()) {
            attentionSmsStreamRetryTrigger.update { it + 1 }
        }
        if (LoadStream.AUTOPAY_NOTICES in failed || failed.isEmpty()) {
            autoPayStreamRetryTrigger.update { it + 1 }
        }
        if (reconcile) {
            runCatching {
                coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME)
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                if (errorFlow.value == null) {
                    errorFlow.value =
                        RemindersErrorState(
                            messageRes = R.string.reminders_error_refresh,
                            retryAction = { retryFailedLoadStreams(reconcile = true) },
                            isStreamLoadError = true,
                        )
                }
            }
        }
    }

    fun onDismissError() {
        errorFlow.value = null
    }

    private fun runMutation(
        @StringRes failureMessageRes: Int,
        onFailure: (() -> Unit)? = null,
        action: suspend () -> Unit,
    ) {
        runMutationWithResult(
            failureMessageRes = failureMessageRes,
            onFailure = onFailure,
            action = action,
        )
    }

    private fun <T> runMutationWithResult(
        @StringRes failureMessageRes: Int,
        onFailure: (() -> Unit)? = null,
        onSuccess: ((T) -> Unit)? = null,
        action: suspend () -> T,
    ) {
        val retryableAction: suspend () -> Unit = {
            val result = action()
            errorFlow.value = null
            onSuccess?.invoke(result)
        }
        viewModelScope.launch {
            runCatching {
                action()
            }.onSuccess { result ->
                errorFlow.value = null
                onSuccess?.invoke(result)
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                errorFlow.value =
                    RemindersErrorState(
                        messageRes = failureMessageRes,
                        retryAction = retryableAction,
                        onFailure = onFailure,
                    )
                onFailure?.invoke()
            }
        }
    }

    private suspend fun resolveReminderTitle(
        reminderId: String,
        titleOverride: String? = null,
    ): String {
        if (titleOverride != null) return titleOverride
        return withContext(dispatcherProvider.io) {
            val reminder = reminderDao.getReminderWithSchedules(reminderId)?.reminder ?: return@withContext ""
            val type = ReminderCategoryAssistSupport.resolveEffectiveReminderType(reminder)
            DeliveryReminderPresentationSupport.normalizeDisplayTitle(
                rawTitle = reminder.title,
                reminderType = type,
                userModifiedAtEpochMillis = reminder.userModifiedAtEpochMillis,
            )
        }
    }

    private suspend fun resolveReminderMetadata(
        reminderId: String,
        titleOverride: String? = null,
        reminderTypeOverride: ReminderType? = null,
    ): Pair<String, ReminderType> {
        if (titleOverride != null && reminderTypeOverride != null) {
            return titleOverride to reminderTypeOverride
        }
        val existing =
            withContext(dispatcherProvider.io) {
                reminderDao.getReminderWithSchedules(reminderId)?.reminder
            }
        val resolvedType =
            reminderTypeOverride
                ?: existing?.let(ReminderCategoryAssistSupport::resolveEffectiveReminderType)
                ?: ReminderType.CUSTOM
        val resolvedTitle =
            titleOverride
                ?: existing
                    ?.let {
                        DeliveryReminderPresentationSupport.normalizeDisplayTitle(
                            rawTitle = it.title,
                            reminderType = resolvedType,
                            userModifiedAtEpochMillis = it.userModifiedAtEpochMillis,
                        )
                    }.orEmpty()
        return resolvedTitle to resolvedType
    }

    private fun formatFallbackSnoozeLabel(durationMillis: Long): String {
        val minutes = (durationMillis / MIN_SNOOZE_DURATION_MILLIS).coerceAtLeast(1L)
        return if (minutes % MINUTES_PER_HOUR == 0L) {
            "${minutes / MINUTES_PER_HOUR}h"
        } else {
            "${minutes}m"
        }
    }

    fun createRequestExactAlarmIntent(): Intent = exactAlarmCapability.createRequestExactAlarmIntent()

    companion object {
        const val DEFAULT_SNOOZE_DURATION_MILLIS = 3_600_000L
        const val MIN_SNOOZE_DURATION_MILLIS = 60_000L
        private const val MINUTES_PER_HOUR = 60L
        private val ATTENTION_MESSAGE_STATES =
            listOf(
                ScheduledMessageState.NEEDS_ATTENTION.name,
                ScheduledMessageState.FAILED.name,
            )
    }
}

@JvmOverloads
private fun mapNeedsAttentionMessages(
    messages: List<ScheduledMessageWithParts>,
    contactsResolver: ContactsResolver,
    contactDisplayNameCache: ContactDisplayNameCache,
    vaultMembershipSnapshot: VaultMembershipSnapshot = VaultMembershipSnapshot.EMPTY,
    isVaultLocked: Boolean = true,
) = run {
    val visibleMessages =
        if (isVaultLocked && !vaultMembershipSnapshot.isEmpty) {
            ScheduledMessageVaultMatcher.filterNonVaulted(messages, vaultMembershipSnapshot)
        } else {
            messages
        }
    val attentionMessages =
        visibleMessages.filter {
            it.message.state == ScheduledMessageState.NEEDS_ATTENTION.name ||
                it.message.state == ScheduledMessageState.FAILED.name
        }
    val resolvedDisplayNames =
        contactsResolver.resolveDisplayNamesBatchCached(
            addresses = attentionMessages.map { it.message.recipientAddress },
            displayNameCache = contactDisplayNameCache,
        )
    attentionMessages.map { bundle ->
        val resolvedDisplayName =
            resolvedDisplayNames[bundle.message.recipientAddress.trim()]
                ?: bundle.message.recipientDisplayName
        NeedsAttentionMessageCardMapper.map(
            input =
                NeedsAttentionMessageInput(
                    scheduleUuid = bundle.message.scheduleUuid,
                    recipientDisplayName = resolvedDisplayName,
                    recipientAddress = bundle.message.recipientAddress,
                    simLabel = bundle.message.simLabel,
                    scheduledForEpochMillis = bundle.message.scheduledForEpochMillis,
                    isUnicode = SmsSegmentSplitter.isUnicodeUcs2(bundle.message.bodyText),
                    parts =
                        bundle.orderedParts.map { part ->
                            ScheduledMessagePartStatusInput(
                                partIndex = part.partIndex,
                                stateName = part.state,
                                completedAtEpochMillis = part.completedAtEpochMillis,
                                failureReason = part.failureReason,
                            )
                        },
                ),
            formatDateTime = TelephonyTimeFormatters::formatDateTime,
            formatTimeOnly = TelephonyTimeFormatters::formatTimeOnly,
            fallbackOnBlankFailureReason = false,
        )
    }
}

private fun FinanceAuthSessionManager.isCurrentlyLocked(): Boolean {
    val hydrated = isAuthStateHydrated.value
    val effectiveLockEnabled = isFinanceLockEnabled.value || hasPinStorageReadError.value
    return !hydrated || (effectiveLockEnabled && !isFinanceUnlocked.value)
}

private fun resolvePrimarySchedule(bundle: ReminderWithSchedules): ReminderScheduleEntity? =
    bundle.schedules
        .filter { it.firedAtEpochMillis == null }
        .ifEmpty { bundle.schedules }
        .minByOrNull { it.snoozedUntilMillis ?: it.triggerEpochMillis }

@Suppress("LongParameterList", "LongMethod")
private fun mapReminderCard(
    bundle: ReminderWithSchedules,
    canScheduleExactAlarms: Boolean,
    isSuggested: Boolean,
    nowEpochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    stagedSnoozePreviewMillis: Long? = null,
): ReminderCardUiModel {
    val reminder = bundle.reminder
    val type = ReminderCategoryAssistSupport.resolveEffectiveReminderType(reminder)
    val (displayTitle, deliveryStatusDisplay) =
        DeliveryReminderPresentationSupport.resolveOpenPresentation(reminder, type, nowEpochMillis, zoneId)
    val primarySchedule = resolvePrimarySchedule(bundle)
    val hydrated = stagedSnoozePreviewMillis == null && bundle.schedules.any { it.firedInDirectBoot }
    val triggerTime =
        stagedSnoozePreviewMillis
            ?: primarySchedule?.snoozedUntilMillis
            ?: primarySchedule?.triggerEpochMillis
            ?: reminder.eventEpochMillis
    val modeRes =
        resolveReminderModeRes(
            isSuggested = isSuggested,
            hydrated = hydrated,
            canScheduleExactAlarms = canScheduleExactAlarms,
            exactAlarmGranted = primarySchedule?.exactAlarmGranted,
        )
    val formattedTriggerTime = TelephonyTimeFormatters.formatDateTime(triggerTime)
    val (subtitle, subtitleDisplay) =
        buildReminderSubtitleWithDisplay(
            providerName = reminder.providerName,
            referenceCode = reminder.referenceCode,
            eventEpochMillis = reminder.eventEpochMillis,
            isSuggested = isSuggested,
        )
    return ReminderCardUiModel(
        reminderId = reminder.reminderId,
        reminderType = type,
        title = displayTitle,
        subtitle = subtitle,
        scheduleSummary = "",
        subtitleDisplay = subtitleDisplay,
        scheduleDisplay = ReminderScheduleDisplay.Active(formattedTriggerTime, modeRes),
        deliveryStatusDisplay = deliveryStatusDisplay,
        hydratedFromDirectBoot = hydrated,
        providerName = reminder.providerName,
        amountPaise = reminder.amountPaise,
        paidAmountPaise = bundle.paidAmountPaise,
        remainingAmountPaise = bundle.remainingAmountPaise,
        payments = bundle.currentCyclePayments.map(ReminderPaymentMapper::mapPayment),
        pastCycleGroups = ReminderPaymentMapper.mapPastCycleGroups(bundle.pastCyclePayments, zoneId),
        eventEpochMillis = reminder.eventEpochMillis,
        triggerEpochMillis = triggerTime,
        referenceCode = reminder.referenceCode,
        sourceMessageId = reminder.sourceMessageId,
        isOverdue = !isSuggested && type == ReminderType.BILL && reminder.eventEpochMillis in 1L until nowEpochMillis,
        smartAssistActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = type,
                title = displayTitle,
                providerName = reminder.providerName,
                referenceCode = reminder.referenceCode,
            ),
        recurrenceRule = reminder.recurrenceRule,
        alertOffsetsMillis =
            ReminderAlertOffsetMath.extractOffsetsFromSchedules(
                eventEpochMillis = reminder.eventEpochMillis,
                triggerEpochMillisList = bundle.schedules.map { it.triggerEpochMillis },
            ),
    )
}

private fun resolveReminderModeRes(
    isSuggested: Boolean,
    hydrated: Boolean,
    canScheduleExactAlarms: Boolean,
    exactAlarmGranted: Boolean?,
): Int =
    when {
        isSuggested -> R.string.reminders_mode_confirm_alert
        hydrated -> R.string.reminders_mode_locked_alert
        !canScheduleExactAlarms || exactAlarmGranted == false -> R.string.reminders_mode_approximate
        else -> R.string.reminders_mode_exact
    }

@Suppress("LongMethod")
private fun mapCompletedReminderCard(bundle: ReminderWithSchedules): ReminderCardUiModel {
    val reminder = bundle.reminder
    val type = ReminderCategoryAssistSupport.resolveEffectiveReminderType(reminder)
    val displayTitle =
        DeliveryReminderPresentationSupport.normalizeDisplayTitle(
            rawTitle = reminder.title,
            reminderType = type,
            userModifiedAtEpochMillis = reminder.userModifiedAtEpochMillis,
        )
    val isPaidViaPassbook = type == ReminderType.BILL && !reminder.matchedTransactionId.isNullOrBlank()
    val completedRes =
        when {
            isPaidViaPassbook -> R.string.reminders_completed_paid_via_passbook
            type == ReminderType.BILL -> R.string.reminders_completed_paid
            type == ReminderType.DELIVERY -> R.string.reminders_completed_delivered
            else -> R.string.reminders_completed_done
        }
    val formattedUpdatedAt = TelephonyTimeFormatters.formatDateTime(reminder.updatedAtEpochMillis)
    val (subtitle, subtitleDisplay) =
        buildReminderSubtitleWithDisplay(
            providerName = reminder.providerName,
            referenceCode = reminder.referenceCode,
            eventEpochMillis = reminder.eventEpochMillis,
            isSuggested = false,
        )
    return ReminderCardUiModel(
        reminderId = reminder.reminderId,
        reminderType = type,
        title = displayTitle,
        subtitle = subtitle,
        scheduleSummary = "",
        subtitleDisplay = subtitleDisplay,
        scheduleDisplay = ReminderScheduleDisplay.Completed(completedRes, formattedUpdatedAt),
        deliveryStatusDisplay = if (type == ReminderType.DELIVERY) DeliveryStatusDisplay.Delivered else null,
        providerName = reminder.providerName,
        amountPaise = reminder.amountPaise,
        paidAmountPaise = bundle.paidAmountPaise,
        remainingAmountPaise = bundle.remainingAmountPaise,
        payments = bundle.currentCyclePayments.map(ReminderPaymentMapper::mapPayment),
        pastCycleGroups = ReminderPaymentMapper.mapPastCycleGroups(bundle.pastCyclePayments),
        eventEpochMillis = reminder.eventEpochMillis,
        triggerEpochMillis = reminder.eventEpochMillis,
        referenceCode = reminder.referenceCode,
        sourceMessageId = reminder.sourceMessageId,
        matchedTransactionId = reminder.matchedTransactionId,
        isCompleted = true,
        recurrenceRule = reminder.recurrenceRule,
        alertOffsetsMillis =
            ReminderAlertOffsetMath.extractOffsetsFromSchedules(
                eventEpochMillis = reminder.eventEpochMillis,
                triggerEpochMillisList = bundle.schedules.map { it.triggerEpochMillis },
            ),
    )
}

private const val EXPANDED_BILL_LINK_CANDIDATE_LIMIT = 100

private object ReminderPaymentMapper {
    fun mapPayment(payment: ReminderPaymentEntity): ReminderPaymentUiModel =
        ReminderPaymentUiModel(
            paymentId = payment.paymentId,
            amountPaise = payment.amountPaise,
            paidAtEpochMillis = payment.paidAtEpochMillis,
            formattedPaidAt = TelephonyTimeFormatters.formatDateTime(payment.paidAtEpochMillis),
            isAutoReconciled = payment.sourceType == ReminderPaymentSource.AUTO_RECONCILED,
            note = payment.note,
            linkedTransactionId = payment.linkedTransactionId,
        )

    fun mapPastCycleGroups(
        pastCyclePayments: List<ReminderPaymentEntity>,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<ReminderPaymentCycleGroupUiModel> =
        pastCyclePayments
            .groupBy { it.cycleEventEpochMillis }
            .map { (cycleEventEpochMillis, cyclePayments) ->
                ReminderPaymentCycleGroupUiModel(
                    cycleEventEpochMillis = cycleEventEpochMillis,
                    formattedCycleDueDate = TelephonyTimeFormatters.formatDateOnly(cycleEventEpochMillis, zoneId = zoneId),
                    totalPaidAmountPaise = cyclePayments.sumOf { it.amountPaise.coerceAtLeast(0L) },
                    payments = cyclePayments.map(::mapPayment),
                )
            }
}

private fun buildReminderSubtitleWithDisplay(
    providerName: String?,
    referenceCode: String?,
    eventEpochMillis: Long,
    isSuggested: Boolean,
): Pair<String, ReminderSubtitleDisplay?> {
    if (isSuggested) {
        val formattedEvent = TelephonyTimeFormatters.formatDateTime(eventEpochMillis)
        return "" to ReminderSubtitleDisplay.Suggested(formattedEvent)
    }
    val parts = listOfNotNull(providerName?.takeIf { it.isNotBlank() }, referenceCode?.takeIf { it.isNotBlank() })
    return if (parts.isEmpty()) {
        "" to ReminderSubtitleDisplay.PrivateLocal
    } else {
        parts.joinToString(" · ") to null
    }
}

internal typealias SearchFieldsMatcher = (
    query: String,
    title: String,
    provider: String?,
    referenceCode: String?,
    amountPaise: Long?,
) -> Boolean

private fun ReminderCardUiModel.matchesTrimmedSearchQuery(
    trimmedQuery: String,
    matcher: SearchFieldsMatcher,
): Boolean =
    matcher(
        trimmedQuery,
        title,
        providerName,
        referenceCode,
        amountPaise,
    ) ||
        DeliveryReminderPresentationSupport
            .searchableStatusText(deliveryStatusDisplay)
            ?.contains(trimmedQuery, ignoreCase = true) == true

private fun SmartReminderItem.matchesTrimmedSearchQuery(
    trimmedQuery: String,
    matcher: SearchFieldsMatcher,
): Boolean =
    matcher(
        trimmedQuery,
        title,
        provider,
        umnOrMandateRef,
        amountPaise,
    )

@Suppress("ReturnCount")
private fun matchesSearchFields(
    query: String,
    title: String,
    provider: String?,
    referenceCode: String?,
    amountPaise: Long?,
): Boolean {
    if (title.contains(query, ignoreCase = true)) return true
    if (provider?.contains(query, ignoreCase = true) == true) return true
    if (referenceCode?.contains(query, ignoreCase = true) == true) return true
    if (amountPaise != null) {
        val formattedAmount = InrCurrencyFormatter.formatRupeesFromPaise(amountPaise)
        if (formattedAmount.contains(query, ignoreCase = true)) return true
        val ungroupedAmount = formattedAmount.replace(",", "")
        if (ungroupedAmount.contains(query, ignoreCase = true)) return true
    }
    return false
}
