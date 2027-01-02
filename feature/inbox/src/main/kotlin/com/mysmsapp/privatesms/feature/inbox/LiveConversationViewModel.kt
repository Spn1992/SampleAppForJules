package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.os.Build
import android.telephony.SubscriptionManager
import android.util.LruCache
import android.view.accessibility.AccessibilityManager
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.DEFAULT_SMS_SEND_DELAY_TICK_MS
import com.mysmsapp.privatesms.core.common.KEY_CONVERSATION_DOUBLE_TAP_ACTION
import com.mysmsapp.privatesms.core.common.KEY_ENTER_KEY_SENDS_MESSAGE
import com.mysmsapp.privatesms.core.common.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED
import com.mysmsapp.privatesms.core.common.PendingSendDelayEntry
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.common.SEND_DELAY_EXTEND_SECONDS
import com.mysmsapp.privatesms.core.common.SendDelayCountdownCallbacks
import com.mysmsapp.privatesms.core.common.SendDelayCountdownCoordinator
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.common.VoiceTypingSupport
import com.mysmsapp.privatesms.core.common.parseEnterKeySendsMessage
import com.mysmsapp.privatesms.core.common.parseKeepArchivedChatsArchived
import com.mysmsapp.privatesms.core.common.resolveAccessibleSmsSendDelaySeconds
import com.mysmsapp.privatesms.core.common.runSuspendCatching
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.ConversationVibrationPattern
import com.mysmsapp.privatesms.core.database.CustomFolderDao
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.CustomQuickRepliesStore
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PinnedMessageDao
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.database.ProviderBackedMmsReconciliationUpdate
import com.mysmsapp.privatesms.core.database.ReminderDao
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.StarredMessageDao
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.database.ThreadAutoDeleteDao
import com.mysmsapp.privatesms.core.database.ThreadAutoDeleteEntity
import com.mysmsapp.privatesms.core.database.ThreadReplyDraftMetadataKeys
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderPresentation
import com.mysmsapp.privatesms.core.designsystem.component.NotificationPermissionGuard
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPresetResolver
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.component.StagedPhotoTransform
import com.mysmsapp.privatesms.core.designsystem.component.clearSampledLocalImageCache
import com.mysmsapp.privatesms.core.model.ConversationDoubleTapAction
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.ThreadAutoDeleteWindow
import com.mysmsapp.privatesms.core.model.isSnoozeActiveAt
import com.mysmsapp.privatesms.core.notifications.ChatSnoozeStatus
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.DefaultSystemCapabilitySnapshotCoordinator
import com.mysmsapp.privatesms.core.telephony.DualSimSelectionState
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.FailedThreadMessageRef
import com.mysmsapp.privatesms.core.telephony.MessageDeletionCleanupCoordinator
import com.mysmsapp.privatesms.core.telephony.OutboundDeliveryState
import com.mysmsapp.privatesms.core.telephony.SharedPreferencesReconcilerWatermarkStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.core.telephony.SubscriptionIdExtractor
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistSyncCoordinator
import com.mysmsapp.privatesms.core.telephony.SystemCapabilitySnapshotCoordinator
import com.mysmsapp.privatesms.core.telephony.TelephonyChangeBatch
import com.mysmsapp.privatesms.core.telephony.TelephonySyncWatermarkStore
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.conflateTelephonyChangeBatches
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import com.mysmsapp.privatesms.core.telephony.mms.StrictMmsAttachmentBatchResult
import com.mysmsapp.privatesms.core.telephony.mms.appendDraftAttachmentIfAbsent
import com.mysmsapp.privatesms.core.telephony.mms.carrier.AndroidMmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.inspectDraftAttachmentWithFallback
import com.mysmsapp.privatesms.core.telephony.mms.loadDraftMmsAttachmentsStrict
import com.mysmsapp.privatesms.core.telephony.mms.removeDraftAttachmentByUri
import com.mysmsapp.privatesms.core.telephony.mms.replaceDraftAttachmentByUri
import com.mysmsapp.privatesms.core.telephony.mms.shouldDeleteSupersededStagedAttachment
import com.mysmsapp.privatesms.core.telephony.mms.takeBestEffortPersistableReadGrants
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledMmsAttachmentStagingException
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.feature.compose.QuickReplyTemplatesController
import com.mysmsapp.privatesms.feature.compose.SharedSchedulePresetValidator
import com.mysmsapp.privatesms.feature.compose.applyPerSimSignatureOverride
import com.mysmsapp.privatesms.feature.compose.mergePersistedPerSimSignatures
import com.mysmsapp.privatesms.feature.compose.normalizeMmsSubjectForSend
import com.mysmsapp.privatesms.feature.compose.recalculateDraftMmsBudget
import com.mysmsapp.privatesms.feature.compose.refreshExactAlarmCapabilityIntoState
import com.mysmsapp.privatesms.feature.compose.sanitizeMmsSubjectInput
import com.mysmsapp.privatesms.feature.compose.transformAndRestageStagedPhoto
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

/**
 * Isolated reply typing and draft-saved state for [LiveConversationViewModel] so keystrokes do not
 * emit full [ConversationMoveUiState] snapshots or recompose the message list.
 */
data class ConversationReplyDraftState(
    val draft: String = "",
    val isDraftSaved: Boolean = false,
    val subject: String = "",
)

private data class OrphanedMmsParentTarget(
    val messageId: String,
    val parentUri: Uri,
    val meta: com.mysmsapp.privatesms.core.database.MessageMetaEntity?,
)

/**
 * Live conversation ViewModel wired to [TelephonyThreadRepository], [OutboundSmsCustodyHandler],
 * [MmsTransportCoordinator], [MmsAttachmentUriLoader], [ActiveSimProvider],
 * [ScopedInboxRepository], and [OfflinePassbookRepository].
 *
 * Loads inbound + outbound SMS and MMS messages by `threadId` in chronological order, marks unread
 * inbound SMS and MMS rows as `READ = 1` on open, supports in-thread SMS/MMS replies with dual-SIM
 * selection and local attachments, and retries failed outbound messages and inbound MMS downloads.
 */
@HiltViewModel
@Suppress("LongParameterList")
class LiveConversationViewModel(
    private val scopedInboxRepository: ScopedInboxRepository,
    private val offlinePassbookRepository: OfflinePassbookRepository? = null,
    private val telephonyThreadRepository: TelephonyThreadRepository,
    private val outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val smsRoleController: SmsRoleController? = null,
    private val backgroundInboxSorter: BackgroundInboxSorter? = null,
    private val mmsTransportCoordinator: MmsTransportCoordinator? = null,
    private val mmsAttachmentUriLoader: MmsAttachmentUriLoader? = null,
    private val appMetadataDao: AppMetadataDao? = null,
    private val starredMessageDao: StarredMessageDao? = null,
    private val customFolderDao: CustomFolderDao? = null,
    private val mmsCarrierConfigResolver: MmsCarrierConfigResolver? = null,
    private val mmsAttachmentPreparer: MmsAttachmentPreparer = MmsAttachmentPreparer(),
    private val scheduledSmsRadioDispatcher: ScheduledSmsRadioDispatcher? = null,
    private val exactAlarmCapability: ExactAlarmCapability? = null,
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val draftSaveDebounceMs: Long = DEFAULT_DRAFT_DEBOUNCE_MS,
    private val initialPageSize: Int = TelephonyThreadRepository.DEFAULT_THREAD_PAGE_SIZE,
    private val threadTriageStateDao: ThreadTriageStateDao? = null,
    private val blockRuleDao: BlockRuleDao? = null,
    private val reminderDao: ReminderDao? = null,
    private val scheduledMessageLedgerDao: ScheduledMessageLedgerDao? = null,
    private val appContext: Context? = null,
    private val conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao? = null,
    private val directBootScheduleCoordinator: DirectBootScheduleCoordinator? = null,
    private val updateScheduledMessageAction: (
        suspend (
            scheduleUuid: String,
            scheduledForEpochMillis: Long,
            bodyText: String,
            nowEpochMillis: Long,
        ) -> ScheduledMessageWithParts?
    )? = null,
    private val mmsSmsManagerGateway: MmsSmsManagerGateway? = null,
    private val sendDelayTickMs: Long = DEFAULT_SEND_DELAY_TICK_MS,
    private val boundedMessageQueryDao: BoundedMessageQueryDao? = null,
    private val mmsPartSizeResolver: (suspend (ThreadMmsPart) -> Long?)? = null,
    private val mmsPartDeleter: (suspend (Uri) -> Int)? = null,
    private val mmsPartBatchDeleter: (suspend (List<Uri>) -> IntArray)? = null,
    private val trustedSenderDao: TrustedSenderDao? = null,
    private val threadSearchDebounceMs: Long = DEFAULT_THREAD_SEARCH_DEBOUNCE_MS,
    private val updateScheduledMessageWithRecurrenceAction: (
        suspend (
            scheduleUuid: String,
            scheduledForEpochMillis: Long,
            bodyText: String,
            nowEpochMillis: Long,
            recurrenceRule: String?,
            updateRecurrenceRule: Boolean,
        ) -> ScheduledMessageWithParts?
    )? = null,
    private val baselineHydrationVerifiedProvider: (() -> Boolean)? = null,
    private val threadSearchIndexedPageLimit: Int = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT,
    private val threadSearchMaxIndexedPages: Int = ThreadFullHistorySearchHelper.DEFAULT_MAX_INDEXED_PAGES,
    private val threadSearchMaxTelephonyPages: Int = ThreadFullHistorySearchHelper.DEFAULT_MAX_TELEPHONY_SCAN_PAGES,
    private val outgoingSendModeCoordinator: OutgoingSendModeCoordinator? = null,
    private val pinnedMessageDao: PinnedMessageDao? = null,
    private val vaultTrashDao: VaultTrashDao? = null,
    private val threadAutoDeleteDao: ThreadAutoDeleteDao? = null,
    private val systemCapabilityCoordinator: SystemCapabilitySnapshotCoordinator? = null,
    private val deletionCleanupCoordinator: MessageDeletionCleanupCoordinator? = null,
    private val customQuickRepliesStore: CustomQuickRepliesStore? = null,
    private val systemBlocklistSyncCoordinator: SystemBlocklistSyncCoordinator? = null,
    private val draftMmsAttachmentStore: DraftMmsAttachmentStore? = null,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val injectedPromoOptOutStore: PromoOptOutStore? = null,
    private val savedStateHandle: SavedStateHandle? = null,
) : ViewModel() {
    @Inject
    @Suppress("LongParameterList")
    constructor(
        scopedInboxRepository: ScopedInboxRepository,
        offlinePassbookRepository: OfflinePassbookRepository,
        telephonyThreadRepository: TelephonyThreadRepository,
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
        activeSimProvider: ActiveSimProvider,
        smsRoleController: SmsRoleController,
        backgroundInboxSorter: BackgroundInboxSorter,
        mmsTransportCoordinator: MmsTransportCoordinator,
        mmsAttachmentUriLoader: MmsAttachmentUriLoader,
        appMetadataDao: AppMetadataDao,
        starredMessageDao: StarredMessageDao,
        customFolderDao: CustomFolderDao,
        mmsCarrierConfigResolver: MmsCarrierConfigResolver,
        mmsAttachmentPreparer: MmsAttachmentPreparer,
        scheduledSmsRadioDispatcher: ScheduledSmsRadioDispatcher,
        exactAlarmCapability: ExactAlarmCapability,
        contactsResolver: ContactsResolver,
        threadTriageStateDao: ThreadTriageStateDao,
        blockRuleDao: BlockRuleDao,
        reminderDao: ReminderDao,
        scheduledMessageLedgerDao: ScheduledMessageLedgerDao,
        conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao,
        directBootScheduleCoordinator: DirectBootScheduleCoordinator,
        @ApplicationContext appContext: Context,
        mmsSmsManagerGateway: MmsSmsManagerGateway,
        boundedMessageQueryDao: BoundedMessageQueryDao,
        trustedSenderDao: TrustedSenderDao,
        outgoingSendModeCoordinator: OutgoingSendModeCoordinator,
        pinnedMessageDao: PinnedMessageDao,
        vaultTrashDao: VaultTrashDao,
        threadAutoDeleteDao: ThreadAutoDeleteDao,
        systemCapabilityCoordinator: SystemCapabilitySnapshotCoordinator,
        deletionCleanupCoordinator: MessageDeletionCleanupCoordinator,
        customQuickRepliesStore: CustomQuickRepliesStore,
        systemBlocklistSyncCoordinator: SystemBlocklistSyncCoordinator,
        draftMmsAttachmentStore: DraftMmsAttachmentStore,
        promoOptOutStore: PromoOptOutStore,
        savedStateHandle: SavedStateHandle,
    ) : this(
        scopedInboxRepository = scopedInboxRepository,
        offlinePassbookRepository = offlinePassbookRepository,
        telephonyThreadRepository = telephonyThreadRepository,
        outboundSmsCustodyHandler = outboundSmsCustodyHandler,
        activeSimProvider = activeSimProvider,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        mmsTransportCoordinator = mmsTransportCoordinator,
        mmsAttachmentUriLoader = mmsAttachmentUriLoader,
        appMetadataDao = appMetadataDao,
        starredMessageDao = starredMessageDao,
        customFolderDao = customFolderDao,
        mmsCarrierConfigResolver = mmsCarrierConfigResolver,
        mmsAttachmentPreparer = mmsAttachmentPreparer,
        scheduledSmsRadioDispatcher = scheduledSmsRadioDispatcher,
        exactAlarmCapability = exactAlarmCapability,
        contactsResolver = contactsResolver,
        ioDispatcher = Dispatchers.IO,
        threadTriageStateDao = threadTriageStateDao,
        blockRuleDao = blockRuleDao,
        reminderDao = reminderDao,
        scheduledMessageLedgerDao = scheduledMessageLedgerDao,
        appContext = appContext,
        conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
        directBootScheduleCoordinator = directBootScheduleCoordinator,
        mmsSmsManagerGateway = mmsSmsManagerGateway,
        boundedMessageQueryDao = boundedMessageQueryDao,
        trustedSenderDao = trustedSenderDao,
        threadSearchDebounceMs = DEFAULT_THREAD_SEARCH_DEBOUNCE_MS,
        outgoingSendModeCoordinator = outgoingSendModeCoordinator,
        pinnedMessageDao = pinnedMessageDao,
        vaultTrashDao = vaultTrashDao,
        threadAutoDeleteDao = threadAutoDeleteDao,
        systemCapabilityCoordinator = systemCapabilityCoordinator,
        deletionCleanupCoordinator = deletionCleanupCoordinator,
        customQuickRepliesStore = customQuickRepliesStore,
        systemBlocklistSyncCoordinator = systemBlocklistSyncCoordinator,
        draftMmsAttachmentStore = draftMmsAttachmentStore,
        defaultDispatcher = Dispatchers.Default,
        injectedPromoOptOutStore = promoOptOutStore,
        savedStateHandle = savedStateHandle,
    )

    private val effectiveCapabilityCoordinator: SystemCapabilitySnapshotCoordinator =
        systemCapabilityCoordinator
            ?: DefaultSystemCapabilitySnapshotCoordinator(
                activeSimProvider = activeSimProvider,
                smsRoleController = smsRoleController,
                exactAlarmCapability = exactAlarmCapability,
                ioDispatcher = ioDispatcher,
            )

    private val effectiveDeletionCleanupCoordinator: MessageDeletionCleanupCoordinator =
        deletionCleanupCoordinator
            ?: MessageDeletionCleanupCoordinator(
                pinnedMessageDao = pinnedMessageDao,
                starredMessageDao = starredMessageDao,
            )

    private val effectiveCustomQuickRepliesStore: CustomQuickRepliesStore? =
        customQuickRepliesStore ?: appMetadataDao?.let(::CustomQuickRepliesStore)

    private var observeJob: Job? = null
    private var smsChangesJob: Job? = null
    private var mmsTransferJob: Job? = null
    private var starredObserveJob: Job? = null
    private var pinnedObserveJob: Job? = null
    private var scheduledObserveJob: Job? = null
    private var draftSaveJob: Job? = null
    private var subjectDraftSaveJob: Job? = null
    private var attachmentsDraftSaveJob: Job? = null
    private var chatFontScalePersistJob: Job? = null
    private var loadOlderJob: Job? = null
    private var simRefreshJob: Job? = null
    private var simCarrierConfigJob: Job? = null
    private var galleryLoadJob: Job? = null
    private var gallerySizeEnrichmentJob: Job? = null
    private val galleryPartSizeCache = LruCache<String, Long>(MAX_GALLERY_PART_SIZE_CACHE_ENTRIES)
    private var inMemoryThreadSearchJob: Job? = null
    private var threadSearchJob: Job? = null
    private var searchJumpJob: Job? = null
    private var batchRetryJob: Job? = null
    private val inFlightRetryUris: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var inboundHistoryCheckJob: Job? = null
    private var promoOptOutObserveJob: Job? = null

    private enum class PromoOptOutRetryAction {
        SAVE_STOP_OPT_OUT,
        SAVE_LOCAL_MUTE,
        UNDO_OPT_OUT,
    }

    @Volatile
    private var pendingPromoOptOutRetryAction: PromoOptOutRetryAction? = null
    private val promoOptOutStore: PromoOptOutStore? =
        injectedPromoOptOutStore ?: appMetadataDao?.let(::PromoOptOutStore)

    private data class PendingDelayedReplyPayload(
        val recipient: String,
        val draft: String,
        val bodyToSend: String,
        val subscriptionId: Int,
        val threadId: Long,
    )

    private data class JumpRangeLoadResult(
        val records: List<ThreadSmsRecord>,
        val hasMoreOlder: Boolean,
        val wasCapped: Boolean,
    )

    private sealed interface PendingJumpTarget {
        data class PinnedMessage(
            val targetId: String,
        ) : PendingJumpTarget

        data class FailedMessage(
            val targetId: String,
        ) : PendingJumpTarget

        data class Date(
            val epochDay: Long,
            val zoneId: ZoneId,
            val startOfDayEpochMillis: Long,
        ) : PendingJumpTarget
    }

    private var nextThreadSearchScanCursor: ThreadMessageCursor? = null
    private var nextIndexedThreadSearchScanCursor: IndexedThreadSearchCursor? = null
    private val threadSearchMatchTimestampsById = HashMap<String, Long>()
    internal var chronologicalMergeCallCountForTest: Int = 0
        private set
    internal var onThreadHydrationStageForTest: (suspend (ThreadHydrationStageForTest) -> Unit)? = null
    private val reconcilerWatermarkStore: TelephonySyncWatermarkStore? by lazy {
        appContext?.let { SharedPreferencesReconcilerWatermarkStore(it) }
    }
    private val sendDelayCoordinator =
        SendDelayCountdownCoordinator(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            callbacks =
                SendDelayCountdownCallbacks<PendingDelayedReplyPayload>(
                    onEntryChanged = ::onDelayedSmsEntryChanged,
                    onCountdownExpired = { payload ->
                        sendSmsReply(
                            recipient = payload.recipient,
                            draft = payload.draft,
                            bodyToSend = payload.bodyToSend,
                            subId = payload.subscriptionId,
                        )
                    },
                    onSendNow = { payload ->
                        sendSmsReply(
                            recipient = payload.recipient,
                            draft = payload.draft,
                            bodyToSend = payload.bodyToSend,
                            subId = payload.subscriptionId,
                        )
                    },
                    onFlushSendOnExit = ::flushUnpausedDelayedSendPayloadOnExit,
                    onPreservePausedDraftOnExit = ::preservePausedDelayedSendDraftOnExit,
                ),
            tickMillisProvider = { sendDelayTickMs },
        )
    private var accessibilityRecommendedSendDelayMillis: Long? = null
    private var manualSelectedSubscriptionId: Int? = null
    private var hasUserChangedConversationSignatureOverride: Boolean = false
    private var signatureOverrideSaveGeneration: Long = 0L
    private var persistedThreadSubscriptionId: Int? = null
    private var currentIncomingMessages: List<IncomingSms> = emptyList()
    private val loadedCanonicalMessageIds = MutableStateFlow<Set<String>>(emptySet())
    private var loadedThreadRecords: List<ThreadSmsRecord> = emptyList()
        set(value) {
            field = value
            loadedCanonicalMessageIds.value =
                if (value.isEmpty()) {
                    emptySet()
                } else {
                    value.mapTo(HashSet(value.size)) { it.stableMessageId }
                }
        }
    private var hasMoreOlderMessages: Boolean = false
    private var isLoadingOlderMessages: Boolean = false
    private var pendingJumpTarget: PendingJumpTarget? = null
    private var lastThreadSignature: ThreadChangeSignature? = null
    private val markReadMutationsInFlight = AtomicInteger(0)
    private val evaluationMutex = Mutex()
    private val bindGeneration = AtomicLong(0L)
    private var nextSubjectRemovalUndoId: Long = 1L
    private val bulkUnpinUndoEventIdGenerator = AtomicLong(0L)
    private var hasJumpedToActivePinnedMessage: Boolean = false
    private var lastJumpedPinnedMessageId: String? = null
    private val evaluatedCacheByMessageId =
        LinkedHashMap<String, Pair<MessageEvalSignature, EvaluatedSmsMessage>>()
    private val resolvedGroupContactCache = LinkedHashMap<String, ContactSummary?>()
    private val actionBridge =
        ConversationActionBridge(
            onToggleMuteChat = { muted -> setChatMuted(muted) },
            onSelectTimedMuteDuration = { option, customUntil -> muteChatWithDuration(option, customUntil) },
            onSelectNotificationMode = { mode -> setChatNotificationMode(mode) },
            onSelectVibrationPattern = { pattern -> setChatVibrationPattern(pattern) },
            onSnoozeChat = { preset -> snoozeChat(preset) },
            onClearChatSnooze = { clearChatSnooze() },
            onScheduleRemindMe = { message, request -> scheduleRemindMe(message, request) },
            onReportNotSpam = { reportNotSpam() },
            onEmptySpam = { emptySpamMessages() },
            onSetCustomScheduleEpochMillis = { epochMillis -> onSetCustomScheduleEpochMillis(epochMillis) },
            onEditScheduledMessage = { uuid, body, epochMillis -> onEditScheduledMessage(uuid, body, epochMillis) },
            onSendScheduledMessageNow = { uuid -> onSendScheduledMessageNow(uuid) },
            onCancelScheduledMessage = { uuid -> onCancelScheduledMessage(uuid) },
            onSelectChatThemeColor = { color -> setChatThemeColor(color) },
            onSelectChatWallpaper = { wallpaper -> setChatWallpaper(wallpaper) },
            onSelectChatWallpaperPhoto = { uri -> setChatWallpaperPhoto(uri) },
            onResetChatWallpaper = { resetChatWallpaper() },
            onSelectThreadAutoDeleteWindow = { window -> setThreadAutoDeleteWindow(window) },
            onSendQuickReaction = { targetMessage, emoji -> sendQuickReaction(targetMessage, emoji) },
            onDismissUnansweredNudge = { dismissUnansweredNudge() },
            onSnoozeUnansweredNudge = { snoozeUnansweredNudge() },
            onRenameGroup = { newName -> renameGroupConversation(newName) },
            onLoadFullExportMessages = { loadFullExportMessages() },
            onToggleSubjectField = { onToggleSubjectFieldVisibility() },
            onSubjectChanged = { subject -> onReplySubjectChanged(subject) },
            onUndoRemoveSubject = { subject -> onUndoRemoveSubject(subject) },
            onConsumeSubjectRemovalUndoEvent = { eventId -> onConsumeSubjectRemovalUndoEvent(eventId) },
            onForceSmsForLongDraft = { onForceSmsForLongDraftClicked() },
            onRetryFailedMessageWithSim = { uri, subId -> onRetryFailedMessageWithSim(uri, subId) },
            onStartEditFailedMessage = { target -> onStartEditFailedMessage(target) },
            onCancelEditFailedMessage = { onCancelEditFailedMessage() },
            onCancelDelayedSend = { cancelPendingDelayedSend() },
            onSendDelayedNow = { sendPendingDelayedSendNow() },
            onFlushDelayedSendOnExit = { flushPendingDelayedSendOnExit() },
            onDeleteGalleryParts = { parts -> deleteSelectedGalleryMmsParts(parts) },
            onContinueThreadSearch = { continueThreadSearchHistory() },
            onToggleThreadSearchListView = { toggleThreadSearchListView() },
            onSelectThreadSearchResult = { messageId -> selectThreadSearchResult(messageId) },
            onSelectThreadSearchSenderFilter = { filter -> onThreadSearchSenderFilterChange(filter) },
            onSelectThreadSearchDateRangePreset = { preset -> onThreadSearchDateRangePresetChange(preset) },
            onApplyThreadSearchCustomDateRange = { startMs, endMs ->
                onApplyThreadSearchCustomDateRange(startMs, endMs)
            },
            onClearThreadSearchFilters = { clearThreadSearchFilters() },
            onSetQuotedReply = { target -> onSetQuotedReply(target) },
            onClearQuotedReply = { onClearQuotedReply() },
            onSelectScheduleRecurrenceRule = { recurrenceRule -> onSelectScheduleRecurrenceRule(recurrenceRule) },
            onSelectScheduleRecurrenceEndEpochMillis = { endEpochMillis ->
                onSelectScheduleRecurrenceEndEpochMillis(endEpochMillis)
            },
            onSelectScheduleRecurrenceMaxOccurrences = { maxOccurrences ->
                onSelectScheduleRecurrenceMaxOccurrences(maxOccurrences)
            },
            onToggleScheduleAskBeforeSending = { enabled ->
                onToggleScheduleAskBeforeSending(enabled)
            },
            onEditScheduledMessageWithConfirmation = {
                uuid,
                body,
                epochMillis,
                recurrenceRule,
                updateRecurrenceRule,
                recurrenceEndEpochMillis,
                recurrenceMaxOccurrences,
                updateRecurrenceEndRules,
                askBeforeSending,
                updateAskBeforeSending,
                ->
                onEditScheduledMessage(
                    scheduleUuid = uuid,
                    updatedBody = body,
                    updatedEpochMillis = epochMillis,
                    recurrenceRule = recurrenceRule,
                    updateRecurrenceRule = updateRecurrenceRule,
                    recurrenceEndEpochMillis = recurrenceEndEpochMillis,
                    recurrenceMaxOccurrences = recurrenceMaxOccurrences,
                    updateRecurrenceEndRules = updateRecurrenceEndRules,
                    askBeforeSending = askBeforeSending,
                    updateAskBeforeSending = updateAskBeforeSending,
                )
            },
            onEditScheduledMessageWithRecurrence = { uuid, body, epochMillis, recurrenceRule, updateRecurrenceRule ->
                onEditScheduledMessage(
                    scheduleUuid = uuid,
                    updatedBody = body,
                    updatedEpochMillis = epochMillis,
                    recurrenceRule = recurrenceRule,
                    updateRecurrenceRule = updateRecurrenceRule,
                )
            },
            onEditScheduledMessageWithRecurrenceEndRules = {
                uuid,
                body,
                epochMillis,
                recurrenceRule,
                updateRecurrenceRule,
                recurrenceEndEpochMillis,
                recurrenceMaxOccurrences,
                updateRecurrenceEndRules,
                ->
                onEditScheduledMessage(
                    scheduleUuid = uuid,
                    updatedBody = body,
                    updatedEpochMillis = epochMillis,
                    recurrenceRule = recurrenceRule,
                    updateRecurrenceRule = updateRecurrenceRule,
                    recurrenceEndEpochMillis = recurrenceEndEpochMillis,
                    recurrenceMaxOccurrences = recurrenceMaxOccurrences,
                    updateRecurrenceEndRules = updateRecurrenceEndRules,
                )
            },
            onTogglePinMessage = { message -> togglePinMessage(message) },
            onUnpinMessage = { unpinMessage() },
            onUnpinPinnedMessageById = { messageId -> unpinMessage(messageId) },
            onUnpinAllPinnedMessages = { unpinAllMessages() },
            onUndoUnpinAllPinnedMessages = { event -> onUndoUnpinAllMessages(event) },
            onConsumeBulkUnpinUndoEvent = { eventId -> onConsumeBulkUnpinUndoEvent(eventId) },
            onJumpToPinnedMessage = { jumpToPinnedMessage() },
            onJumpToPinnedMessageById = { messageId ->
                jumpToPinnedMessage(messageId = messageId, cycleAfterJump = false)
            },
            onJumpToDateEpochDay = { epochDay -> jumpToDateEpochDay(epochDay) },
            onDismissDateJumpStatus = { dismissDateJumpStatus() },
            onAddQuickReplyTemplate = { rawText -> onAddQuickReplyTemplate(rawText) },
            onEditQuickReplyTemplate = { index, newText -> onEditQuickReplyTemplate(index, newText) },
            onDeleteQuickReplyTemplate = { index -> onDeleteQuickReplyTemplate(index) },
            onReorderQuickReplyTemplate = { fromIndex, toIndex ->
                onReorderQuickReplyTemplate(fromIndex, toIndex)
            },
            onResetQuickReplyTemplates = { onResetQuickReplyTemplatesToDefaults() },
            onRetryQuickReplyMutation = { onRetryQuickReplyMutation() },
            onDismissQuickReplyError = { onDismissQuickReplyError() },
            onSelectConversationSignatureOverride = { override -> setConversationSignatureOverride(override) },
            onMarkThreadAsUnread = { markBoundThreadAsUnread() },
            onToggleThreadArchive = { toggleBoundThreadArchive() },
            onViewFailedMessage = { jumpToNextFailedMessage() },
            onRetryAllFailedMessages = { retryAllFailedMessages() },
            onConfirmSendPromoStop = { confirmSendPromoStop() },
            onConfirmLocalPromoMute = { confirmLocalPromoMute() },
            onUndoPromoOptOut = { undoPromoOptOut() },
            onRetryPromoOptOutPersistence = { retryPendingPromoOptOutPersistence() },
            onDismissPromoOptOutError = { onDismissPromoOptOutError() },
            onRefreshExpiredSnoozeState = { refreshExpiredSnoozeState() },
            onConversationMovedToVaultOrTrash = { onThreadMovedToVaultOrTrash() },
            onEditStagedPhotoAttachment = { oldUri, transform ->
                editStagedPhotoAttachment(oldUri, transform)
            },
        )
    private var cachedUnansweredNudgesEnabled: Boolean = true
    private var cachedUnansweredNudgeSuppression: UnansweredNudgeSuppression? = null
    private var cachedThreadArchived: Boolean = false
    private var boundSenderAddress: String? = null
    private var boundThreadId: Long = -1L
    private var rawThreadParticipantAddresses: List<String> = emptyList()
    private var allowMarkAsReadForBind: Boolean = true
    private var markedUnreadForCurrentBind: Boolean = false
    private var initialBindCompleted: Boolean = false
    private var hasCapturedInitialUnread: Boolean = false
    private var initialFirstUnreadMessageId: String? = null
    private var initialUnreadMessageCount: Int = 0
    private var deepLinkHighlightedMessageId: String? = null
    private val overriddenPerSimSignatureIds: MutableSet<Int> = ConcurrentHashMap.newKeySet<Int>()
    private var hasUserToggledSimpleCharacters: Boolean = false
    private var hasUserAdjustedChatFontScale: Boolean = false

    private enum class QuickReactionDispatchMode {
        NONE,
        ADD,
        REMOVE,
    }

    private data class MessageEvalSignature(
        val sender: String,
        val body: String,
        val timestampEpochMs: Long,
        val formattedTime: String,
        val isSavedContact: Boolean,
    )

    private val _uiState = MutableStateFlow(buildInitialUiState())
    val uiState: StateFlow<ConversationMoveUiState> = _uiState.asStateFlow()

    private val _replyDraftState = MutableStateFlow(ConversationReplyDraftState())
    val replyDraftState: StateFlow<ConversationReplyDraftState> = _replyDraftState.asStateFlow()

    private data class PendingForwardDispatchRequest(
        val targets: List<ForwardRecentChatItem>,
        val body: String,
        val attachmentUris: List<String>,
        val subId: Int,
        val isPrivateVaultLockedProvider: () -> Boolean = { true },
        val isRetry: Boolean,
        val sessionGeneration: Long = 0L,
        val onCompleted: ((ForwardFanOutResult) -> Unit)?,
    )

    private val forwardSessionGeneration = AtomicLong(0L)
    private var forwardDispatchJob: Job? = null

    private val _forwardSessionState =
        MutableStateFlow(ForwardSessionSavedStateCodec.restore(savedStateHandle, appContext))
    val forwardSessionState: StateFlow<ConversationForwardSessionState?> = _forwardSessionState.asStateFlow()

    private val forwardSendDelayCoordinator =
        SendDelayCountdownCoordinator(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            callbacks =
                SendDelayCountdownCallbacks<PendingForwardDispatchRequest>(
                    onEntryChanged = ::onForwardCountdownEntryChanged,
                    onCountdownExpired = ::launchForwardFanOutDispatch,
                    onSendNow = ::launchForwardFanOutDispatch,
                    onFlushSendOnExit = {},
                ),
            tickMillisProvider = { sendDelayTickMs },
        )

    private val effectiveSendModeCoordinator: OutgoingSendModeCoordinator =
        outgoingSendModeCoordinator
            ?: OutgoingSendModeCoordinator(
                appMetadataDao = appMetadataDao,
                carrierConfigResolver =
                    mmsCarrierConfigResolver
                        ?: mmsSmsManagerGateway?.let(::AndroidMmsCarrierConfigResolver),
            )

    private val quickReplyTemplatesController =
        QuickReplyTemplatesController(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            store = effectiveCustomQuickRepliesStore,
            uiState = _uiState,
            readTemplates = { it.quickReplyTemplates },
            withTemplates = { state, templates -> state.copy(quickReplyTemplates = templates) },
            onPersistenceError = { error ->
                _uiState.update { it.copy(quickReplyErrorEvent = error) }
            },
            onMutationSucceeded = {
                _uiState.update { current ->
                    if (current.quickReplyErrorEvent == null) {
                        current
                    } else {
                        current.copy(quickReplyErrorEvent = null)
                    }
                }
            },
        )

    init {
        loadSignatureSettings()
        observeSmsSendDelaySetting()
        observeAskSimEveryTimeSetting()
        observeEnterKeySendsSetting()
        observeDoubleTapMessageActionSetting()
        observeRecycleBinRetentionSetting()
        observeOutgoingSendModeSetting()
        observeRecentReactionEmojis()
        observeCustomQuickReplies()
        customFolderDao?.let { dao ->
            viewModelScope.launch {
                dao
                    .observeAllFolders()
                    .map { folders ->
                        folders.map {
                            CustomFolderPresentation(
                                displayName = it.displayName,
                                iconKey = it.iconKey,
                                accentColorKey = it.accentColorKey,
                            )
                        }
                    }.distinctUntilChanged()
                    .collect { folderOptions ->
                        _uiState.update { current ->
                            current.copy(
                                customFolders = folderOptions.map { it.displayName },
                                customFolderOptions = folderOptions,
                            )
                        }
                    }
            }
        }
    }

    private fun observeSmsSendDelaySetting() {
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            dao
                .observeByKey(KEY_SMS_SEND_DELAY_SECONDS)
                .map { entity -> parseSmsSendDelaySeconds(entity?.metadataValue) }
                .distinctUntilChanged()
                .collect { delaySeconds ->
                    _uiState.update { current ->
                        current.copy(smsSendDelaySeconds = delaySeconds)
                    }
                }
        }
    }

    private fun observeAskSimEveryTimeSetting() {
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            dao
                .observeByKey(DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME)
                .map { entity -> entity?.metadataValue?.trim()?.equals("true", ignoreCase = true) == true }
                .distinctUntilChanged()
                .collect { enabled ->
                    _uiState.update { current ->
                        current.copy(askSimEveryTimeEnabled = enabled)
                    }
                }
        }
    }

    private fun observeEnterKeySendsSetting() {
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            dao
                .observeByKey(KEY_ENTER_KEY_SENDS_MESSAGE)
                .map { entity -> parseEnterKeySendsMessage(entity?.metadataValue) }
                .distinctUntilChanged()
                .collect { enabled ->
                    _uiState.update { current ->
                        current.copy(enterKeySendsMessage = enabled)
                    }
                }
        }
    }

    private fun observeDoubleTapMessageActionSetting() {
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            dao
                .observeByKey(KEY_CONVERSATION_DOUBLE_TAP_ACTION)
                .map { entity -> ConversationDoubleTapAction.fromStorageName(entity?.metadataValue) }
                .distinctUntilChanged()
                .collect { action ->
                    _uiState.update { current ->
                        current.copy(doubleTapMessageAction = action)
                    }
                }
        }
    }

    private fun observeRecycleBinRetentionSetting() {
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            dao
                .observeByKey(RetentionPreferencesStore.KEY_RETENTION_RECYCLE_BIN)
                .map { entity -> RecycleBinRetentionWindow.fromStorageValue(entity?.metadataValue) }
                .distinctUntilChanged()
                .collect { window ->
                    _uiState.update { current ->
                        current.copy(recycleBinRetentionWindow = window)
                    }
                }
        }
    }

    private fun observeRecentReactionEmojis() {
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            dao
                .observeByKey(PREF_RECENT_REACTION_EMOJIS)
                .map { entity -> RecentReactionEmojiStore.parse(entity?.metadataValue) }
                .distinctUntilChanged()
                .collect { recents ->
                    _uiState.update { current ->
                        current.copy(recentReactionEmojis = recents)
                    }
                }
        }
    }

    private fun observeOutgoingSendModeSetting() {
        viewModelScope.launch {
            effectiveSendModeCoordinator
                .observePreferences()
                .flowOn(ioDispatcher)
                .collect { preferences ->
                    _uiState.update { current ->
                        current.copy(
                            outgoingSendMode = current.outgoingSendMode.copy(preferences = preferences),
                        )
                    }
                }
        }
    }

    private fun observeCustomQuickReplies() = quickReplyTemplatesController.observe()

    private fun resolveMmsErrorMessage(error: MmsUiErrorState): String = appContext?.let { error.resolveMessage(it) } ?: error.userMessage

    private fun localizeMmsError(error: MmsUiErrorState): MmsUiErrorState = appContext?.let { MmsErrorMapper.localize(it, error) } ?: error

    private fun resolveSmsFailureDetailsMessage(details: SmsSendFailureDetails?): String? {
        val failure = details ?: return null
        if (failure.messageResId == 0) return null
        return appContext?.let { ctx ->
            runCatching { failure.resolveMessage(ctx) }.getOrNull()?.takeIf { it.isNotBlank() }
        }
    }

    private fun loadSignatureSettings() {
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            val (loaded, persistedSimpleChars, persistedFontScale) =
                withContext(ioDispatcher) {
                    val subscriptionIds = _uiState.value.availableSims.map { it.subscriptionId }
                    val keys =
                        buildList {
                            add(SmsSignatureResolver.KEY_SIGNATURE_ENABLED)
                            add(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE)
                            subscriptionIds
                                .filter { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
                                .distinct()
                                .forEach { subId -> add(SmsSignatureResolver.simSignatureKey(subId)) }
                            add(TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED)
                            add(KEY_CHAT_FONT_SCALE)
                        }
                    val valuesByKey =
                        runCatching {
                            dao
                                .getByKeys(keys)
                                .associateBy({ it.metadataKey }, { it.metadataValue })
                        }.onFailure { throwable ->
                            if (throwable is CancellationException) throw throwable
                        }.getOrDefault(emptyMap())
                    val sigSettings =
                        SmsSignatureResolver.loadSignatureSettings(
                            subscriptionIds = subscriptionIds,
                            readMetadata = { key -> valuesByKey[key] },
                        )
                    val simpleChars =
                        valuesByKey[TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED]
                            ?.toBooleanStrictOrNull() ?: false
                    val fontScale =
                        valuesByKey[KEY_CHAT_FONT_SCALE]
                            ?.toFloatOrNull()
                            ?.let(::sanitizeChatFontScale)
                            ?: CHAT_FONT_SCALE_DEFAULT
                    Triple(sigSettings, simpleChars, fontScale)
                }
            _uiState.update { current ->
                current.copy(
                    isSignatureEnabled = loaded.isEnabled,
                    globalSignature = if (current.globalSignature.isEmpty()) loaded.globalSignature else current.globalSignature,
                    perSimSignatures =
                        mergePersistedPerSimSignatures(
                            current = current.perSimSignatures,
                            persisted = loaded.perSimSignatures,
                            overriddenSubscriptionIds = overriddenPerSimSignatureIds,
                        ),
                    simpleCharactersEnabled =
                        if (hasUserToggledSimpleCharacters) current.simpleCharactersEnabled else persistedSimpleChars,
                    chatFontScale =
                        if (hasUserAdjustedChatFontScale) current.chatFontScale else persistedFontScale,
                )
            }
        }
    }

    fun setSimpleCharactersEnabled(enabled: Boolean) {
        hasUserToggledSimpleCharacters = true
        _uiState.update { it.copy(simpleCharactersEnabled = enabled) }
        val dao = appMetadataDao ?: return
        viewModelScope.launch {
            withContext(ioDispatcher) {
                dao.upsertValue(
                    key = TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED,
                    value = enabled.toString(),
                    nowMillis = System.currentTimeMillis(),
                )
            }
        }
    }

    fun onChatFontScaleChanged(scale: Float) {
        val clamped = sanitizeChatFontScale(scale)
        hasUserAdjustedChatFontScale = true
        _uiState.update { it.copy(chatFontScale = clamped) }
        val dao = appMetadataDao ?: return
        chatFontScalePersistJob?.cancel()
        chatFontScalePersistJob =
            viewModelScope.launch {
                if (draftSaveDebounceMs > 0L) {
                    delay(minOf(draftSaveDebounceMs, CHAT_FONT_SCALE_PERSIST_DEBOUNCE_MS))
                }
                withContext(ioDispatcher) {
                    dao.upsertValue(
                        key = KEY_CHAT_FONT_SCALE,
                        value = clamped.toString(),
                        nowMillis = System.currentTimeMillis(),
                    )
                }
            }
    }

    private suspend fun loadPersistedPerSimSignatures(sims: List<ActiveSimSlot>): Map<Int, String> {
        val dao = appMetadataDao ?: return emptyMap()
        if (sims.isEmpty()) return emptyMap()
        val subIdsToLoad =
            sims
                .map { it.subscriptionId }
                .filter { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
                .distinct()
                .filter { it !in overriddenPerSimSignatureIds }
        if (subIdsToLoad.isEmpty()) return emptyMap()
        val keys = subIdsToLoad.map { subId -> SmsSignatureResolver.simSignatureKey(subId) }
        val valuesByKey =
            runCatching {
                dao
                    .getByKeys(keys)
                    .associateBy({ it.metadataKey }, { it.metadataValue })
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrDefault(emptyMap())
        return SmsSignatureResolver.loadPerSimSignatures(
            subscriptionIds = subIdsToLoad,
            readMetadata = { key -> valuesByKey[key] },
        )
    }

    fun setGlobalSignature(signature: String) {
        _uiState.update { it.copy(globalSignature = signature.trim()) }
    }

    fun setPerSimSignature(
        subscriptionId: Int,
        signature: String,
    ) {
        _uiState.update { current ->
            current.copy(
                perSimSignatures =
                    applyPerSimSignatureOverride(
                        current = current.perSimSignatures,
                        overriddenSubscriptionIds = overriddenPerSimSignatureIds,
                        subscriptionId = subscriptionId,
                        signature = signature,
                    ),
            )
        }
    }

    fun setSignatureEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isSignatureHiddenForSession = !enabled) }
    }

    fun onInsertQuickReplyTemplate(template: String) {
        val currentDraft = currentActiveDraft(_uiState.value)
        onReplyDraftChanged(QuickReplyDefaults.insertTemplate(currentDraft, template))
    }

    fun onAddQuickReplyTemplate(rawText: String) = quickReplyTemplatesController.addTemplate(rawText)

    fun onEditQuickReplyTemplate(
        index: Int,
        newText: String,
    ) = quickReplyTemplatesController.editTemplate(index = index, newText = newText)

    fun onDeleteQuickReplyTemplate(index: Int) = quickReplyTemplatesController.deleteTemplate(index)

    fun onReorderQuickReplyTemplate(
        fromIndex: Int,
        toIndex: Int,
    ) = quickReplyTemplatesController.reorderTemplate(fromIndex = fromIndex, toIndex = toIndex)

    fun onResetQuickReplyTemplatesToDefaults() = quickReplyTemplatesController.resetToDefaults()

    fun onRetryQuickReplyMutation() = quickReplyTemplatesController.retryLastFailedMutation()

    fun onDismissQuickReplyError() {
        quickReplyTemplatesController.clearLastFailedMutation()
        _uiState.update { current ->
            if (current.quickReplyErrorEvent == null) {
                current
            } else {
                current.copy(quickReplyErrorEvent = null)
            }
        }
    }

    fun onVoiceTypingTextRecognized(spokenText: String) {
        val currentDraft = currentActiveDraft(_uiState.value)
        onReplyDraftChanged(VoiceTypingSupport.appendSpokenText(currentDraft, spokenText))
    }

    private fun buildInitialUiState(): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse(""),
            messages = emptyList(),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            selectedDestination = SmsCategory.PROMOTIONS,
            selectedScope = RuleScope.SIMILAR_MESSAGES,
            availableSims = emptyList(),
            selectedSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
            hasReadPhoneStatePermission = false,
            isSmsRoleHeld = true,
            actionBridge = actionBridge,
        )

    fun bindConversation(
        senderAddress: String,
        threadId: Long = -1L,
        highlightedMessageId: String? = null,
        allowMarkAsRead: Boolean = true,
    ) {
        val normalized = senderAddress.trim()
        val normalizedHighlight = highlightedMessageId?.takeIf { it.isNotBlank() }
        if (boundSenderAddress == normalized && boundThreadId == threadId && observeJob?.isActive == true) {
            if (normalizedHighlight != null) {
                deepLinkHighlightedMessageId = normalizedHighlight
                _uiState.update { it.copy(highlightedMessageId = normalizedHighlight) }
            }
            if (allowMarkAsRead && !allowMarkAsReadForBind && !markedUnreadForCurrentBind) {
                markBoundThreadAsRead()
            }
            return
        }
        flushPendingDelayedSendOnExit()
        val generation = bindGeneration.incrementAndGet()
        boundSenderAddress = normalized
        boundThreadId = threadId
        allowMarkAsReadForBind = allowMarkAsRead
        initialBindCompleted = false
        resetStateForConversationBind(normalized = normalized, normalizedHighlight = normalizedHighlight)
        refreshSimAndRoleStateInternal(expectedGeneration = generation)
        observeStarredMessages(expectedGeneration = generation)

        observeJob =
            viewModelScope.launch {
                runInitialThreadBind(
                    normalized = normalized,
                    threadId = threadId,
                    generation = generation,
                )
            }
    }

    fun markBoundThreadAsRead() {
        if (markedUnreadForCurrentBind) return
        allowMarkAsReadForBind = true
        if (!initialBindCompleted) return
        val targetSender = boundSenderAddress.orEmpty()
        val targetThreadId = boundThreadId
        if (targetThreadId <= 0L && targetSender.isBlank()) return
        val generation = bindGeneration.get()
        viewModelScope.launch {
            markThreadAsReadSuppressingSelfObserver(
                normalized = targetSender,
                resolvedThreadId = targetThreadId,
                generation = generation,
            )
        }
    }

    suspend fun markBoundThreadAsUnread(): MarkThreadUnreadResult {
        if (!isDefaultSmsRoleCurrentlyHeld()) return reportMarkUnreadRoleRequired()
        val targetSender = boundSenderAddress.orEmpty()
        val targetThreadId = boundThreadId
        if (targetThreadId <= 0L && targetSender.isBlank()) return reportMarkUnreadFailed()
        val previousMarkedUnread = markedUnreadForCurrentBind
        val previousAllowMarkAsRead = allowMarkAsReadForBind
        markedUnreadForCurrentBind = true
        allowMarkAsReadForBind = false
        flushPendingDelayedSendOnExit()
        val generation = bindGeneration.get()
        val updateResult =
            viewModelScope
                .async {
                    markThreadAsUnreadSuppressingSelfObserver(
                        normalized = targetSender,
                        resolvedThreadId = targetThreadId,
                        generation = generation,
                    )
                }.await()
        return resolveMarkUnreadOutcome(
            updatedCount = updateResult.getOrNull(),
            targetThreadId = targetThreadId,
            targetSender = targetSender,
            previousMarkedUnread = previousMarkedUnread,
            previousAllowMarkAsRead = previousAllowMarkAsRead,
        )
    }

    suspend fun toggleBoundThreadArchive(nowMillis: Long = System.currentTimeMillis()): ToggleThreadArchiveResult {
        if (_uiState.value.isVaultOwnedThread) return ToggleThreadArchiveResult.Failed
        val dao = threadTriageStateDao ?: return reportToggleArchiveFailed()
        val targetSender = boundSenderAddress.orEmpty()
        val targetThreadId = boundThreadId
        val candidateKeys = resolveCandidateThreadKeys(threadId = targetThreadId, address = targetSender)
        if (candidateKeys.isEmpty()) return reportToggleArchiveFailed()
        val currentlyArchived = cachedThreadArchived || _uiState.value.isChatArchived
        return if (currentlyArchived) {
            unarchiveBoundThread(dao, candidateKeys, targetThreadId, targetSender, nowMillis)
        } else {
            archiveBoundThread(dao, candidateKeys.first(), targetThreadId, targetSender, nowMillis)
        }
    }

    private suspend fun unarchiveBoundThread(
        dao: ThreadTriageStateDao,
        candidateKeys: List<String>,
        targetThreadId: Long,
        targetSender: String,
        nowMillis: Long,
    ): ToggleThreadArchiveResult {
        val cleared =
            runCatching {
                withContext(ioDispatcher) {
                    dao.clearArchivedForThreadKeys(
                        threadKeys = candidateKeys,
                        updatedAtMillis = nowMillis,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }
        if (cleared.isFailure) return reportToggleArchiveFailed()
        cachedThreadArchived = false
        _uiState.update {
            it.copy(
                isChatArchived = false,
                actionFeedbackMessage =
                    resolveText(
                        R.string.inbox_feedback_conversation_unarchived,
                        "Conversation unarchived.",
                    ),
            )
        }
        backgroundInboxSorter?.refreshInboxIfAuthorized()
        return ToggleThreadArchiveResult.Unarchived(
            threadId = targetThreadId,
            senderAddress = targetSender,
        )
    }

    private suspend fun archiveBoundThread(
        dao: ThreadTriageStateDao,
        primaryKey: String,
        targetThreadId: Long,
        targetSender: String,
        nowMillis: Long,
    ): ToggleThreadArchiveResult {
        flushPendingDelayedSendOnExit()
        val persisted =
            runCatching {
                withContext(ioDispatcher) {
                    val existing = dao.getByThreadKey(primaryKey)
                    dao.upsert(
                        (existing ?: ThreadTriageStateEntity(threadKey = primaryKey)).copy(
                            isArchived = true,
                            updatedAtMillis = nowMillis,
                        ),
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }
        if (persisted.isFailure) return reportToggleArchiveFailed()
        cachedThreadArchived = true
        _uiState.update { it.copy(isChatArchived = true) }
        backgroundInboxSorter?.refreshInboxIfAuthorized()
        return ToggleThreadArchiveResult.Archived(
            threadId = targetThreadId,
            senderAddress = targetSender,
        )
    }

    private fun reportToggleArchiveFailed(): ToggleThreadArchiveResult.Failed {
        _uiState.update {
            it.copy(
                actionFeedbackMessage =
                    resolveText(
                        R.string.inbox_feedback_archive_failed,
                        "Couldn't update archive state. Try again.",
                    ),
            )
        }
        return ToggleThreadArchiveResult.Failed
    }

    private fun resolveMarkUnreadOutcome(
        updatedCount: Int?,
        targetThreadId: Long,
        targetSender: String,
        previousMarkedUnread: Boolean,
        previousAllowMarkAsRead: Boolean,
    ): MarkThreadUnreadResult =
        when {
            updatedCount == null -> {
                markedUnreadForCurrentBind = previousMarkedUnread
                allowMarkAsReadForBind = previousAllowMarkAsRead
                reportMarkUnreadFailed()
            }

            updatedCount > 0 ->
                MarkThreadUnreadResult.MarkedUnread(
                    threadId = targetThreadId,
                    senderAddress = targetSender,
                    updatedCount = updatedCount,
                )

            !isDefaultSmsRoleCurrentlyHeld() -> {
                markedUnreadForCurrentBind = previousMarkedUnread
                allowMarkAsReadForBind = previousAllowMarkAsRead
                reportMarkUnreadRoleRequired()
            }

            else -> {
                _uiState.update {
                    it.copy(
                        hasInboundMessagesInHistory = false,
                        actionFeedbackMessage =
                            resolveText(
                                R.string.inbox_feedback_mark_unread_no_inbound,
                                "No received messages to mark unread.",
                            ),
                    )
                }
                MarkThreadUnreadResult.NoInboundMessages
            }
        }

    private fun reportMarkUnreadRoleRequired(): MarkThreadUnreadResult.MissingSmsRole {
        _uiState.update {
            it.copy(
                isSmsRoleHeld = false,
                actionFeedbackMessage =
                    resolveText(
                        R.string.inbox_feedback_mark_unread_role_required,
                        "Set this app as your default SMS app to mark conversations unread.",
                    ),
            )
        }
        return MarkThreadUnreadResult.MissingSmsRole
    }

    private fun reportMarkUnreadFailed(): MarkThreadUnreadResult.Failed {
        showActionFeedback(
            resolveText(
                R.string.inbox_feedback_mark_unread_failed,
                "Couldn't mark conversation unread. Try again.",
            ),
        )
        return MarkThreadUnreadResult.Failed
    }

    private fun cancelActiveBindJobs() {
        observeJob?.cancel()
        smsChangesJob?.cancel()
        mmsTransferJob?.cancel()
        starredObserveJob?.cancel()
        pinnedObserveJob?.cancel()
        scheduledObserveJob?.cancel()
        draftSaveJob?.cancel()
        subjectDraftSaveJob?.cancel()
        attachmentsDraftSaveJob?.cancel()
        loadOlderJob?.cancel()
        simRefreshJob?.cancel()
        simCarrierConfigJob?.cancel()
        galleryLoadJob?.cancel()
        gallerySizeEnrichmentJob?.cancel()
        inMemoryThreadSearchJob?.cancel()
        threadSearchJob?.cancel()
        searchJumpJob?.cancel()
        batchRetryJob?.cancel()
        inboundHistoryCheckJob?.cancel()
        promoOptOutObserveJob?.cancel()
        flushPendingDelayedSendOnExit()
    }

    private fun resetConversationLocalCaches() {
        manualSelectedSubscriptionId = null
        hasUserChangedConversationSignatureOverride = false
        persistedThreadSubscriptionId = null
        loadedThreadRecords = emptyList()
        cachedUnansweredNudgesEnabled = true
        cachedUnansweredNudgeSuppression = null
        rawThreadParticipantAddresses = emptyList()
        resolvedGroupContactCache.clear()
        hasMoreOlderMessages = false
        isLoadingOlderMessages = false
        pendingJumpTarget = null
        hasJumpedToActivePinnedMessage = false
        lastJumpedPinnedMessageId = null
        nextThreadSearchScanCursor = null
        nextIndexedThreadSearchScanCursor = null
        threadSearchMatchTimestampsById.clear()
        chronologicalMergeCallCountForTest = 0
        lastThreadSignature = null
        markedUnreadForCurrentBind = false
        hasCapturedInitialUnread = false
        initialFirstUnreadMessageId = null
        initialUnreadMessageCount = 0
        pendingPromoOptOutRetryAction = null
        savedDraftBeforeFailedEdit = null
    }

    private fun resetStateForConversationBind(
        normalized: String,
        normalizedHighlight: String?,
    ) {
        cancelActiveBindJobs()
        resetConversationLocalCaches()
        deepLinkHighlightedMessageId = normalizedHighlight
        _replyDraftState.value = ConversationReplyDraftState()

        val unknownSenderLabel = resolveText(R.string.inbox_unknown_sender, "Unknown sender")
        val initialHeaderDisplay = normalized.ifBlank { unknownSenderLabel }
        _uiState.update { current ->
            buildInitialConversationUiState(current, initialHeaderDisplay, normalizedHighlight)
                .copy(isSignatureHiddenForSession = false)
        }
        cachedThreadArchived = false
    }

    @Suppress("LongMethod")
    private fun buildInitialConversationUiState(
        current: ConversationMoveUiState,
        initialHeaderDisplay: String,
        normalizedHighlight: String?,
    ): ConversationMoveUiState =
        current.copy(
            threadHeader = TraiHeaderParser.parse(initialHeaderDisplay),
            contactDisplayName = null,
            contactPhotoUri = null,
            contactLookupKey = null,
            hasReadContactsPermission = contactsResolver.hasReadContactsPermission(),
            messages = emptyList(),
            outboundMetaByMessageId = emptyMap(),
            mmsMetaByMessageId = emptyMap(),
            messageSimLabelByMessageId = emptyMap(),
            messageSubIdByMessageId = emptyMap(),
            isThreadGalleryOpen = false,
            isThreadGalleryLoading = false,
            isThreadGalleryEnrichingSizes = false,
            threadGalleryContent = ThreadGalleryContent(),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            replyDraft = "",
            activeQuotedReply = null,
            editingFailedMessage = null,
            isDraftSaved = false,
            selectedSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
            highlightedMessageId = normalizedHighlight,
            hasMoreOlderMessages = false,
            hasInboundMessagesInHistory = null,
            isLoadingOlderMessages = false,
            isInitialLoading = true,
            isGroupMmsThread = false,
            groupParticipants = emptyList(),
            senderDisplayNamesByAddress = emptyMap(),
            isGroupMmsSupportedByCarrier = true,
            isThreadSearchOpen = false,
            threadSearchQuery = "",
            threadSearchMatchIds = emptyList(),
            threadSearchResults = emptyList(),
            activeThreadSearchMatchIndex = -1,
            isSearchingThreadHistory = false,
            isThreadSearchTruncated = false,
            isThreadSearchJumpCapped = false,
            isThreadSearchListView = false,
            threadSearchFilter = ThreadSearchFilterState(),
            selectedMessageIds = emptySet(),
            pendingUndoAction = null,
            pendingDelayedSend = null,
            isMarkedNotSpam = false,
            snoozedUntilEpochMillis = null,
            isSpamThread = false,
            pendingScheduledMessages = emptyList(),
            isChatMuted = false,
            isChatArchived = false,
            chatNotificationMode = ChatNotificationMode.DEFAULT,
            chatVibrationPattern = ConversationVibrationPattern.DEFAULT,
            firstUnreadMessageId = null,
            unreadMessageCount = 0,
            threadId = -1L,
            chatThemeColor = ChatThemeColor.DEFAULT,
            conversationSignatureOverride = ConversationSignatureOverride.Inherit,
            chatWallpaper = ChatWallpaperConfig.DEFAULT,
            isImportingWallpaperPhoto = false,
            showIphoneReactionsAsEmoji = true,
            activeUnansweredNudge = null,
            customGroupName = null,
            pinnedMessages = emptyList(),
            activePinnedMessageIndex = 0,
            starredMessageIds = emptySet(),
            dateJumpStatusMessage = null,
            isDateJumpLoadCapped = false,
            highlightJumpNonce = 0,
            failedSendSummary = FailedSendSummaryUiState(),
            promoOptOutRecord = null,
            promoOptOutErrorMessage = null,
        )

    private suspend fun runInitialThreadBind(
        normalized: String,
        threadId: Long,
        generation: Long,
    ) {
        evaluationMutex.withLock {
            if (bindGeneration.get() != generation) return
            evaluatedCacheByMessageId.clear()
            currentIncomingMessages = emptyList()
        }
        if (normalized.isNotEmpty()) {
            viewModelScope.launch { resolveAndApplyContactHeader(normalized) }
        }
        val resolvedThreadId =
            if (threadId > 0L) {
                threadId
            } else {
                telephonyThreadRepository.resolveThreadId(normalized) ?: -1L
            }
        if (bindGeneration.get() != generation) return
        boundThreadId = resolvedThreadId
        _uiState.update { it.copy(threadId = resolvedThreadId) }

        launchPostBindRestorers(resolvedThreadId, normalized, generation)
        observePendingScheduledMessages(resolvedThreadId, normalized, generation)
        observePromoOptOutState(normalized, generation)

        val preLoadSignature =
            loadAndApplyInitialThreadBindIo(
                normalized = normalized,
                resolvedThreadId = resolvedThreadId,
                generation = generation,
            )
        if (bindGeneration.get() != generation) return
        lastThreadSignature = preLoadSignature

        observePinnedMessage(resolvedThreadId, generation)
        initialBindCompleted = true
        val shouldMarkReadNow = allowMarkAsReadForBind && !markedUnreadForCurrentBind
        if (shouldMarkReadNow) {
            markReadMutationsInFlight.incrementAndGet()
            try {
                withContext(ioDispatcher) {
                    telephonyThreadRepository.markThreadAsRead(
                        threadId = resolvedThreadId,
                        fallbackAddress = normalized,
                    )
                }
            } finally {
                markReadMutationsInFlight.decrementAndGet()
            }
            if (bindGeneration.get() != generation) return
        }

        startObservingLiveThreadUpdates(normalized, generation)

        if (shouldMarkReadNow) {
            refreshIfThreadSignatureChanged(
                normalized = normalized,
                resolvedThreadId = resolvedThreadId,
                previousSignature = preLoadSignature,
                generation = generation,
            )
        }
    }

    private suspend fun loadAndApplyInitialThreadBindIo(
        normalized: String,
        resolvedThreadId: Long,
        generation: Long,
    ): ThreadChangeSignature? =
        coroutineScope {
            val initialMetadataDeferred =
                async {
                    loadInitialBindMetadata(threadId = resolvedThreadId, address = normalized)
                }
            val signatureDeferred =
                async {
                    telephonyThreadRepository.readThreadSignature(
                        threadId = resolvedThreadId,
                        fallbackAddress = normalized,
                    )
                }
            val initialPageDeferred =
                async {
                    telephonyThreadRepository.loadMessagesPageForThread(
                        threadId = resolvedThreadId,
                        fallbackAddress = normalized,
                        beforeTimestampEpochMs = null,
                        pageSize = initialPageSize,
                    )
                }
            val failedMessagesDeferred =
                async {
                    telephonyThreadRepository.loadFailedMessagesForThread(
                        threadId = resolvedThreadId,
                        fallbackAddress = normalized,
                    )
                }

            val loadedInitialMetadata = initialMetadataDeferred.await()
            if (bindGeneration.get() != generation) {
                initialPageDeferred.cancel()
                failedMessagesDeferred.cancel()
                signatureDeferred.cancel()
                return@coroutineScope null
            }
            persistedThreadSubscriptionId = loadedInitialMetadata.persistedSubscriptionId

            val initialPage = initialPageDeferred.await()
            val failedRefs = failedMessagesDeferred.await()
            if (bindGeneration.get() != generation) {
                signatureDeferred.cancel()
                return@coroutineScope null
            }
            applyFetchedMessagesPage(
                page = initialPage,
                senderAddress = normalized,
                threadId = resolvedThreadId,
                preserveOlderPages = false,
                expectedGeneration = generation,
                failedRefs = failedRefs,
                keepArchivedChatsArchived = loadedInitialMetadata.keepArchivedChatsArchived,
            )
            if (bindGeneration.get() != generation) {
                signatureDeferred.cancel()
                return@coroutineScope null
            }

            signatureDeferred.await()
        }

    private fun launchPostBindRestorers(
        resolvedThreadId: Long,
        normalized: String,
        generation: Long,
    ) {
        viewModelScope.launch { restorePersistedDraft(resolvedThreadId, normalized, generation) }
        viewModelScope.launch {
            restorePersistedChatNotificationAndSnoozeState(resolvedThreadId, normalized, generation)
        }
    }

    private suspend fun markThreadAsReadSuppressingSelfObserver(
        normalized: String,
        resolvedThreadId: Long,
        generation: Long,
    ) {
        if (bindGeneration.get() != generation) return
        markReadMutationsInFlight.incrementAndGet()
        try {
            val updatedCount =
                withContext(ioDispatcher) {
                    telephonyThreadRepository.markThreadAsRead(
                        threadId = resolvedThreadId,
                        fallbackAddress = normalized,
                    )
                }
            if (updatedCount > 0) {
                yield()
            }
        } finally {
            markReadMutationsInFlight.decrementAndGet()
        }
    }

    private suspend fun markThreadAsUnreadSuppressingSelfObserver(
        normalized: String,
        resolvedThreadId: Long,
        generation: Long,
    ): Result<Int> {
        if (bindGeneration.get() != generation) return Result.success(0)
        markReadMutationsInFlight.incrementAndGet()
        return try {
            val result =
                withContext(ioDispatcher + NonCancellable) {
                    runSuspendCatching {
                        telephonyThreadRepository.markThreadAsUnread(
                            threadId = resolvedThreadId,
                            fallbackAddress = normalized,
                        )
                    }
                }
            if ((result.getOrNull() ?: 0) > 0) {
                yield()
            }
            result
        } finally {
            markReadMutationsInFlight.decrementAndGet()
        }
    }

    private fun checkUnloadedInboundMessagesIfNeeded(
        resolvedSender: String,
        targetThreadId: Long,
        expectedGeneration: Long,
    ) {
        inboundHistoryCheckJob?.cancel()
        if (targetThreadId <= 0L && resolvedSender.isBlank()) return
        inboundHistoryCheckJob =
            viewModelScope.launch {
                val hasInbound =
                    runSuspendCatching {
                        withContext(ioDispatcher) {
                            telephonyThreadRepository.hasInboundMessagesForThread(
                                threadId = targetThreadId,
                                fallbackAddress = resolvedSender,
                            )
                        }
                    }.getOrNull() ?: return@launch
                if (bindGeneration.get() != expectedGeneration) return@launch
                _uiState.update { current ->
                    val hasLoadedInbound =
                        current.messages.any { it.sms.messageId !in current.outboundMetaByMessageId }
                    current.copy(hasInboundMessagesInHistory = hasLoadedInbound || hasInbound)
                }
            }
    }

    private suspend fun refreshIfThreadSignatureChanged(
        normalized: String,
        resolvedThreadId: Long,
        previousSignature: ThreadChangeSignature?,
        generation: Long,
    ) {
        val postMarkSignature =
            telephonyThreadRepository.readThreadSignature(
                threadId = resolvedThreadId,
                fallbackAddress = normalized,
            )
        if (bindGeneration.get() != generation) return
        if (postMarkSignature != null && postMarkSignature != previousSignature) {
            lastThreadSignature = postMarkSignature
            refreshThreadFromTelephony(
                senderAddress = normalized,
                threadId = resolvedThreadId,
                preserveOlderPages = true,
                expectedGeneration = generation,
            )
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeStarredMessages(expectedGeneration: Long) {
        val dao = starredMessageDao ?: return
        starredObserveJob?.cancel()
        starredObserveJob =
            viewModelScope.launch {
                loadedCanonicalMessageIds
                    .flatMapLatest { messageIds ->
                        dao.observeStarredMessageIdsFor(messageIds)
                    }.flowOn(ioDispatcher)
                    .distinctUntilChanged()
                    .collect { starredIds ->
                        if (bindGeneration.get() != expectedGeneration) return@collect
                        _uiState.update { it.copy(starredMessageIds = starredIds) }
                    }
            }
    }

    private fun observePinnedMessage(
        resolvedThreadId: Long,
        expectedGeneration: Long,
    ) {
        val dao = pinnedMessageDao ?: return
        pinnedObserveJob?.cancel()
        if (resolvedThreadId <= 0L) {
            _uiState.update { it.copy(pinnedMessages = emptyList(), activePinnedMessageIndex = 0) }
            return
        }
        val vaultMembershipResolver = vaultTrashDao?.let { VaultMembershipResolver(it, appMetadataDao) }
        val preRegisteredVaultFlow =
            appMetadataDao
                ?.observeByKey(VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS)
                ?.map { it?.metadataValue }
                ?.distinctUntilChanged()
                ?: flowOf(null)
        pinnedObserveJob =
            viewModelScope.launch {
                combine(
                    dao.observePinnedMessages(resolvedThreadId),
                    preRegisteredVaultFlow,
                ) { entities, preRegisteredRawJson -> entities to preRegisteredRawJson }
                    .distinctUntilChanged()
                    .flowOn(ioDispatcher)
                    .catch {
                        if (bindGeneration.get() == expectedGeneration) {
                            _uiState.update { it.copy(pinnedMessages = emptyList(), activePinnedMessageIndex = 0) }
                        }
                    }.collect { (entities, _) ->
                        handleObservedPinnedEntities(
                            dao = dao,
                            entities = entities,
                            resolvedThreadId = resolvedThreadId,
                            expectedGeneration = expectedGeneration,
                            vaultMembershipResolver = vaultMembershipResolver,
                        )
                    }
            }
    }

    @Suppress("TooGenericExceptionCaught", "ReturnCount")
    private suspend fun handleObservedPinnedEntities(
        dao: PinnedMessageDao,
        entities: List<PinnedMessageEntity>,
        resolvedThreadId: Long,
        expectedGeneration: Long,
        vaultMembershipResolver: VaultMembershipResolver?,
    ) {
        if (bindGeneration.get() != expectedGeneration) return
        if (entities.isEmpty()) {
            clearDisplayedPinnedMessagesIfCurrent(expectedGeneration)
            return
        }
        val resolved =
            try {
                withContext(ioDispatcher) {
                    val vaultSnapshot = vaultMembershipResolver?.loadSnapshot()
                    if (
                        vaultSnapshot != null &&
                        vaultSnapshot.isVaulted(threadId = resolvedThreadId, address = boundSenderAddress)
                    ) {
                        null
                    } else {
                        resolveObservedPinnedMessagesBatch(
                            dao = dao,
                            entities = entities,
                            vaultSnapshot = vaultSnapshot,
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                clearDisplayedPinnedMessagesIfCurrent(expectedGeneration)
                return
            }
        if (bindGeneration.get() != expectedGeneration) return
        if (resolved == null) {
            clearDisplayedPinnedMessagesIfCurrent(expectedGeneration)
            return
        }
        applyResolvedPinnedMessages(resolved)
    }

    private fun clearDisplayedPinnedMessagesIfCurrent(expectedGeneration: Long) {
        if (bindGeneration.get() == expectedGeneration) {
            _uiState.update { it.copy(pinnedMessages = emptyList(), activePinnedMessageIndex = 0) }
        }
    }

    private fun applyResolvedPinnedMessages(resolved: List<PinnedConversationMessageUiModel>) {
        val currentPinIds = _uiState.value.pinnedMessages.map { it.messageId }
        if (resolved.map { it.messageId } != currentPinIds) {
            hasJumpedToActivePinnedMessage = false
            lastJumpedPinnedMessageId = null
        }
        _uiState.update { current ->
            current.copy(
                pinnedMessages = resolved,
                activePinnedMessageIndex =
                    resolveNextActivePinnedIndex(
                        previousPins = current.pinnedMessages,
                        previousIndex = current.activePinnedMessageIndex,
                        nextPins = resolved,
                    ),
            )
        }
    }

    private suspend fun resolveObservedPinnedMessagesBatch(
        dao: PinnedMessageDao,
        entities: List<PinnedMessageEntity>,
        vaultSnapshot: VaultMembershipSnapshot?,
    ): List<PinnedConversationMessageUiModel> {
        val isInitialLoading = _uiState.value.isInitialLoading
        val loadedRecordsSnapshot = loadedThreadRecords
        val missingLoadedAllowedToUnpin =
            !isInitialLoading && (!hasMoreOlderMessages || loadedRecordsSnapshot.isEmpty())
        val trashDao = vaultTrashDao
        val staleMessageIdsToUnpin = ArrayList<String>()
        val resolved =
            if (trashDao != null) {
                resolvePinnedEntitiesWithVaultTrash(
                    trashDao = trashDao,
                    entities = entities,
                    vaultSnapshot = vaultSnapshot,
                    loadedRecordsSnapshot = loadedRecordsSnapshot,
                    missingLoadedAllowedToUnpin = missingLoadedAllowedToUnpin,
                    staleMessageIdsToUnpin = staleMessageIdsToUnpin,
                )
            } else {
                resolvePinnedEntitiesWithoutVaultTrash(
                    entities = entities,
                    loadedRecordsSnapshot = loadedRecordsSnapshot,
                    missingLoadedAllowedToUnpin = missingLoadedAllowedToUnpin,
                    staleMessageIdsToUnpin = staleMessageIdsToUnpin,
                )
            }
        if (staleMessageIdsToUnpin.isNotEmpty()) {
            dao.unpinByMessageIds(staleMessageIdsToUnpin)
        }
        return resolved
    }

    @Suppress("LongParameterList")
    private suspend fun resolvePinnedEntitiesWithVaultTrash(
        trashDao: VaultTrashDao,
        entities: List<PinnedMessageEntity>,
        vaultSnapshot: VaultMembershipSnapshot?,
        loadedRecordsSnapshot: List<ThreadSmsRecord>,
        missingLoadedAllowedToUnpin: Boolean,
        staleMessageIdsToUnpin: MutableList<String>,
    ): List<PinnedConversationMessageUiModel> {
        val parsedByMessageId = entities.associate { it.messageId to parseCanonicalPinnedMessageId(it.messageId) }
        val metaByKey = HashMap<Pair<MessageProtocol, Long>, MessageMetaEntity>()
        val suppressedKeys = HashSet<Pair<MessageProtocol, Long>>()
        for (protocol in listOf(MessageProtocol.SMS, MessageProtocol.MMS)) {
            val providerIds =
                parsedByMessageId.values
                    .mapNotNull { pair -> pair?.takeIf { it.first == protocol }?.second }
                    .toSet()
            loadPinnedProviderBatchState(trashDao, protocol, providerIds, metaByKey, suppressedKeys)
        }

        val resolved = ArrayList<PinnedConversationMessageUiModel>(entities.size)
        for (entity in entities) {
            val inLoaded = hasLoadedRecordWithId(loadedRecordsSnapshot, entity.messageId)
            val parsed = parsedByMessageId[entity.messageId]
            val meta = parsed?.let { metaByKey[it] }
            if (isMetaVaultedInSnapshot(meta, vaultSnapshot)) {
                continue
            }
            val isVisible = isBatchedPinnedMessageVisible(parsed, meta, suppressedKeys, inLoaded)
            if (!isVisible || (!inLoaded && missingLoadedAllowedToUnpin)) {
                staleMessageIdsToUnpin += entity.messageId
            } else {
                resolved += entity.toUiModel(isVerifiedProviderBacked = true)
            }
        }
        return resolved
    }

    private fun isMetaVaultedInSnapshot(
        meta: MessageMetaEntity?,
        vaultSnapshot: VaultMembershipSnapshot?,
    ): Boolean = meta != null && vaultSnapshot != null && vaultSnapshot.isVaulted(meta.threadId, meta.address)

    private fun isBatchedPinnedMessageVisible(
        parsed: Pair<MessageProtocol, Long>?,
        meta: MessageMetaEntity?,
        suppressedKeys: Set<Pair<MessageProtocol, Long>>,
        inLoaded: Boolean,
    ): Boolean =
        when {
            parsed == null -> false
            parsed in suppressedKeys -> false
            meta != null -> meta.storageState == MessageStorageState.PROVIDER_BACKED
            else -> inLoaded
        }

    private fun resolvePinnedEntitiesWithoutVaultTrash(
        entities: List<PinnedMessageEntity>,
        loadedRecordsSnapshot: List<ThreadSmsRecord>,
        missingLoadedAllowedToUnpin: Boolean,
        staleMessageIdsToUnpin: MutableList<String>,
    ): List<PinnedConversationMessageUiModel> {
        val resolved = ArrayList<PinnedConversationMessageUiModel>(entities.size)
        for (entity in entities) {
            val inLoaded = hasLoadedRecordWithId(loadedRecordsSnapshot, entity.messageId)
            when {
                inLoaded -> resolved += entity.toUiModel(isVerifiedProviderBacked = true)
                missingLoadedAllowedToUnpin -> staleMessageIdsToUnpin += entity.messageId
                else -> resolved += entity.toUiModel(isVerifiedProviderBacked = false)
            }
        }
        return resolved
    }

    private suspend fun loadPinnedProviderBatchState(
        trashDao: VaultTrashDao,
        protocol: MessageProtocol,
        providerIds: Set<Long>,
        metaByKey: MutableMap<Pair<MessageProtocol, Long>, MessageMetaEntity>,
        suppressedKeys: MutableSet<Pair<MessageProtocol, Long>>,
    ) {
        if (providerIds.isEmpty()) return
        val idList = providerIds.toList()
        for (meta in trashDao.findByProviderMessages(protocol, idList)) {
            val providerId = meta.providerMessageId ?: continue
            metaByKey.putIfAbsent(meta.protocol to providerId, meta)
        }
        for (tombstone in trashDao.findTombstonesByProviderIds(protocol, idList)) {
            suppressedKeys += tombstone.protocol to tombstone.suppressedProviderId
        }
    }

    private suspend fun isPinnedMessageProviderBackedAndUnsuppressed(
        vaultTrashDao: VaultTrashDao,
        messageId: String,
        inLoadedRecords: Boolean,
    ): Boolean {
        val (protocol, providerId) = parseCanonicalPinnedMessageId(messageId) ?: return false
        if (vaultTrashDao.findTombstoneByProviderId(protocol, providerId) != null) {
            return false
        }
        val meta = vaultTrashDao.findByProviderMessage(protocol, providerId)
        if (meta != null) {
            return meta.storageState == MessageStorageState.PROVIDER_BACKED
        }
        return inLoadedRecords
    }

    private fun parseCanonicalPinnedMessageId(messageId: String): Pair<MessageProtocol, Long>? {
        val trimmed = messageId.trim()
        return when {
            trimmed.startsWith("sms:") ->
                trimmed
                    .removePrefix("sms:")
                    .toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?.let { MessageProtocol.SMS to it }
            trimmed.startsWith("mms:") ->
                trimmed
                    .removePrefix("mms:")
                    .toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?.let { MessageProtocol.MMS to it }
            else -> null
        }
    }

    private fun observePendingScheduledMessages(
        resolvedThreadId: Long,
        normalizedSender: String,
        expectedGeneration: Long,
    ) {
        val dao = scheduledMessageLedgerDao ?: return
        val normalizedTarget = SenderAddressNormalizer.DEFAULT.normalize(normalizedSender)
        scheduledObserveJob?.cancel()
        val scheduledState = ScheduledMessageState.SCHEDULED.name
        val sourceFlow =
            when {
                resolvedThreadId > 0L ->
                    dao.observeScheduledMessagesForConversation(
                        state = scheduledState,
                        conversationId = resolvedThreadId,
                        normalizedRecipientAddress = normalizedTarget,
                    )
                normalizedTarget.isNotEmpty() ->
                    dao.observeScheduledMessagesForRecipient(
                        state = scheduledState,
                        normalizedRecipientAddress = normalizedTarget,
                    )
                else -> flowOf(emptyList())
            }
        scheduledObserveJob =
            viewModelScope.launch {
                sourceFlow
                    .map { rows ->
                        rows
                            .asSequence()
                            .filter { msg ->
                                val matchesThread = resolvedThreadId > 0L && msg.conversationId == resolvedThreadId
                                val matchesSender =
                                    (resolvedThreadId <= 0L || msg.conversationId <= 0L) &&
                                        normalizedTarget.isNotEmpty() &&
                                        SenderAddressNormalizer.DEFAULT.normalize(msg.recipientAddress) == normalizedTarget
                                matchesThread || matchesSender
                            }.map { msg -> msg.toInlineScheduledMessageUiModel() }
                            .toList()
                    }.flowOn(ioDispatcher)
                    .distinctUntilChanged()
                    .collect { matching ->
                        if (bindGeneration.get() != expectedGeneration) return@collect
                        _uiState.update { it.copy(pendingScheduledMessages = matching) }
                    }
            }
    }

    private fun ScheduledMessageEntity.toInlineScheduledMessageUiModel(): InlineScheduledMessageUiModel =
        InlineScheduledMessageUiModel(
            scheduleUuid = scheduleUuid,
            bodyText = bodyText,
            scheduledForEpochMillis = scheduledForEpochMillis,
            simLabel = simLabel,
            exactAlarmGranted = exactAlarmGranted,
            recurrenceRule = recurrenceRule,
            recurrenceEndEpochMillis = recurrenceEndEpochMillis,
            recurrenceMaxOccurrences = recurrenceMaxOccurrences,
            recurrenceCompletedCount = recurrenceCompletedCount ?: 0,
            isPaused = state == ScheduledMessageState.PAUSED.name,
            isMms = isMms,
            mmsSubject = mmsSubject,
            attachmentCount = attachmentCount,
            groupRecipientCount = resolvedRecipients().size,
            askBeforeSending = askBeforeSending,
        )

    private fun resolveText(
        @StringRes resId: Int,
        fallback: String,
        vararg formatArgs: Any,
    ): String =
        appContext?.let { ctx ->
            runCatching {
                if (formatArgs.isEmpty()) ctx.getString(resId) else ctx.getString(resId, *formatArgs)
            }.getOrNull()
        } ?: fallback

    private fun resolveQuantityText(
        @PluralsRes resId: Int,
        quantity: Int,
        fallback: String,
        vararg formatArgs: Any,
    ): String =
        appContext?.let { ctx ->
            runCatching {
                if (formatArgs.isEmpty()) {
                    ctx.resources.getQuantityString(resId, quantity)
                } else {
                    ctx.resources.getQuantityString(resId, quantity, *formatArgs)
                }
            }.getOrNull()
        } ?: fallback

    private data class RestoredPersistedDraft(
        val draft: String,
        val subject: String,
        val attachments: List<DraftMmsAttachment>,
        val handoffStatusMessage: String? = null,
    ) {
        val isEmpty: Boolean
            get() {
                val hasDraftContent = draft.isNotBlank() || subject.isNotBlank() || attachments.isNotEmpty()
                return !hasDraftContent && handoffStatusMessage == null
            }
    }

    private suspend fun restorePersistedDraft(
        threadId: Long,
        address: String,
        expectedGeneration: Long,
    ) {
        val restored = loadPersistedDraftAndSubject(threadId = threadId, address = address)
        if (bindGeneration.get() != expectedGeneration || restored.isEmpty) return
        applyRestoredDraftToState(restored)
    }

    private fun applyRestoredDraftToState(restored: RestoredPersistedDraft) {
        val (appliedBody, appliedSubject) = applyRestoredTextToReplyDraftState(restored)
        var appliedAttachments = false
        val hasHandoffNotice = restored.handoffStatusMessage != null
        _uiState.update { current ->
            val canApplyAttachments = restored.attachments.isNotEmpty() && current.pendingAttachments.isEmpty()
            appliedAttachments = canApplyAttachments
            val hasDraftUpdates = appliedBody || appliedSubject || canApplyAttachments
            if (!hasDraftUpdates && !hasHandoffNotice) {
                current
            } else {
                mergeRestoredDraftIntoUiState(
                    current = current,
                    restored = restored,
                    appliedBody = appliedBody,
                    appliedSubject = appliedSubject,
                    appliedAttachments = canApplyAttachments,
                )
            }
        }
        if (appliedAttachments) {
            if (!appliedBody && !appliedSubject) {
                _replyDraftState.update { it.copy(isDraftSaved = true) }
            }
            recalculateMmsBudget()
        }
    }

    private fun applyRestoredTextToReplyDraftState(restored: RestoredPersistedDraft): Pair<Boolean, Boolean> {
        var appliedBody = false
        var appliedSubject = false
        _replyDraftState.update { current ->
            appliedBody = restored.draft.isNotBlank() && current.draft.isEmpty()
            appliedSubject = restored.subject.isNotBlank() && current.subject.isEmpty()
            if (!appliedBody && !appliedSubject) {
                current
            } else {
                current.copy(
                    draft = if (appliedBody) restored.draft else current.draft,
                    subject = if (appliedSubject) restored.subject else current.subject,
                    isDraftSaved = true,
                )
            }
        }
        return appliedBody to appliedSubject
    }

    private fun mergeRestoredDraftIntoUiState(
        current: ConversationMoveUiState,
        restored: RestoredPersistedDraft,
        appliedBody: Boolean,
        appliedSubject: Boolean,
        appliedAttachments: Boolean,
    ): ConversationMoveUiState =
        current.copy(
            replyDraft = if (appliedBody && current.replyDraft.isEmpty()) restored.draft else current.replyDraft,
            replySubject = if (appliedSubject && current.replySubject.isEmpty()) restored.subject else current.replySubject,
            isSubjectFieldVisible = current.isSubjectFieldVisible || appliedSubject,
            pendingAttachments = if (appliedAttachments) restored.attachments else current.pendingAttachments,
            mmsStatusMessage = restored.handoffStatusMessage ?: current.mmsStatusMessage,
            isDraftSaved = if (appliedBody || appliedSubject || appliedAttachments) true else current.isDraftSaved,
        )

    private fun startObservingLiveThreadUpdates(
        normalized: String,
        expectedGeneration: Long,
    ) {
        // Observe TelephonyProvider SMS + MMS updates so Sending -> Sent / Failed / Downloaded updates live
        smsChangesJob =
            viewModelScope.launch {
                telephonyThreadRepository
                    .observeTelephonyChanges()
                    .filter { markReadMutationsInFlight.get() == 0 }
                    .conflateTelephonyChangeBatches()
                    .collect { changeBatch ->
                        if (bindGeneration.get() != expectedGeneration) return@collect
                        if (markReadMutationsInFlight.get() > 0) return@collect
                        val sender = boundSenderAddress.orEmpty()
                        val tid = boundThreadId
                        val isRelevant = isTelephonyChangeBatchRelevant(changeBatch = changeBatch, threadId = tid)
                        if (bindGeneration.get() != expectedGeneration) return@collect
                        if (!isRelevant) return@collect
                        val nextSignature =
                            telephonyThreadRepository.readThreadSignature(
                                threadId = tid,
                                fallbackAddress = sender,
                            )
                        if (bindGeneration.get() != expectedGeneration) return@collect
                        if (nextSignature != null && nextSignature == lastThreadSignature) {
                            return@collect
                        }
                        lastThreadSignature = nextSignature
                        refreshThreadFromTelephony(
                            senderAddress = sender,
                            threadId = tid,
                            preserveOlderPages = true,
                            expectedGeneration = expectedGeneration,
                        )
                    }
            }

        mmsTransportCoordinator?.let { coordinator ->
            mmsTransferJob =
                viewModelScope.launch {
                    coordinator.transferStates.collect { states ->
                        if (bindGeneration.get() != expectedGeneration) return@collect
                        applyLiveMmsTransferStates(states, normalized, expectedGeneration)
                    }
                }
        }
    }

    private suspend fun isTelephonyChangeBatchRelevant(
        changeBatch: TelephonyChangeBatch,
        threadId: Long,
    ): Boolean {
        if (changeBatch !is TelephonyChangeBatch.Targeted) return true
        val recordsSnapshot = loadedThreadRecords
        val loadedSmsIds =
            recordsSnapshot
                .asSequence()
                .filter { !it.isMms && it.providerId > 0L }
                .map { it.providerId }
                .toSet()
        val loadedMmsIds =
            recordsSnapshot
                .asSequence()
                .filter { it.isMms && it.providerId > 0L }
                .map { it.providerId }
                .toSet()
        return telephonyThreadRepository.isChangeBatchRelevantToThread(
            batch = changeBatch,
            threadId = threadId,
            loadedSmsIds = loadedSmsIds,
            loadedMmsIds = loadedMmsIds,
        )
    }

    fun loadOlderMessages() {
        if (!hasMoreOlderMessages || isLoadingOlderMessages) return
        val oldestCursor = loadedThreadRecords.firstOrNull()?.toCursor() ?: return
        val targetSender = boundSenderAddress.orEmpty()
        val targetThreadId = boundThreadId
        val expectedGeneration = bindGeneration.get()

        isLoadingOlderMessages = true
        _uiState.update { it.copy(isLoadingOlderMessages = true) }

        loadOlderJob?.cancel()
        loadOlderJob =
            viewModelScope.launch {
                val olderPage =
                    telephonyThreadRepository.loadMessagesPageForThread(
                        threadId = targetThreadId,
                        fallbackAddress = targetSender,
                        beforeTimestampEpochMs = oldestCursor.timestampEpochMs,
                        pageSize = initialPageSize,
                        beforeCursor = oldestCursor,
                    )
                if (bindGeneration.get() != expectedGeneration || boundThreadId != targetThreadId) {
                    return@launch
                }
                if (olderPage.records.isEmpty()) {
                    isLoadingOlderMessages = false
                    hasMoreOlderMessages = false
                    _uiState.update {
                        it.copy(
                            hasMoreOlderMessages = false,
                            isLoadingOlderMessages = false,
                        )
                    }
                    retryPendingJumpAfterLoadOlder(hasMoreOlder = false)
                    return@launch
                }

                val currentLoadedRecords = loadedThreadRecords
                val mergedRecords =
                    withContext(ioDispatcher) {
                        mergeRecordsChronologically(olderPage.records, currentLoadedRecords)
                    }
                if (bindGeneration.get() != expectedGeneration || boundThreadId != targetThreadId) {
                    return@launch
                }
                isLoadingOlderMessages = false
                loadedThreadRecords = mergedRecords
                hasMoreOlderMessages = olderPage.hasMoreOlder
                applyLoadedThreadRecords(
                    threadRecords = mergedRecords,
                    senderAddress = targetSender,
                    hasMoreOlder = hasMoreOlderMessages,
                    isLoadingOlder = false,
                    expectedGeneration = expectedGeneration,
                )
                retryPendingJumpAfterLoadOlder(hasMoreOlder = hasMoreOlderMessages)
            }
    }

    private fun retryPendingJumpAfterLoadOlder(hasMoreOlder: Boolean) {
        when (val target = pendingJumpTarget ?: return) {
            is PendingJumpTarget.PinnedMessage ->
                applyMessageJumpLoadResult(
                    targetId = target.targetId,
                    updatedRecords = loadedThreadRecords,
                    wasCapped = hasMoreOlder,
                    config = pinnedJumpResultConfig(target.targetId),
                )
            is PendingJumpTarget.FailedMessage ->
                applyMessageJumpLoadResult(
                    targetId = target.targetId,
                    updatedRecords = loadedThreadRecords,
                    wasCapped = hasMoreOlder,
                    config = failedJumpResultConfig(target.targetId),
                )
            is PendingJumpTarget.Date ->
                applyDateJumpResult(
                    epochDay = target.epochDay,
                    zoneId = target.zoneId,
                    startOfDayEpochMillis = target.startOfDayEpochMillis,
                    wasCapped = hasMoreOlder,
                )
        }
    }

    private data class MmsTransferBatchUpdate(
        val sendingIds: Set<Long>,
        val sentIds: Set<Long>,
        val downloadingIds: Set<Long>,
        val failedErrorsByMmsId: Map<Long, MmsUiErrorState>,
        val shouldRefresh: Boolean,
    ) {
        val hasMetaUpdates: Boolean
            get() =
                sendingIds.isNotEmpty() ||
                    sentIds.isNotEmpty() ||
                    downloadingIds.isNotEmpty() ||
                    failedErrorsByMmsId.isNotEmpty()
    }

    private fun collectMmsTransferUpdates(states: Map<String, MmsTransferState>): MmsTransferBatchUpdate {
        var shouldRefresh = false
        val sendingIds = HashSet<Long>()
        val sentIds = HashSet<Long>()
        val downloadingIds = HashSet<Long>()
        val failedErrorsByMmsId = HashMap<Long, MmsUiErrorState>()
        for (state in states.values) {
            when (state) {
                is MmsTransferState.Sending -> sendingIds += state.mmsId
                is MmsTransferState.Downloading -> downloadingIds += state.mmsId
                is MmsTransferState.Sent -> {
                    sentIds += state.mmsId
                    shouldRefresh = true
                }
                is MmsTransferState.Downloaded -> shouldRefresh = true
                is MmsTransferState.Failed -> state.mmsId?.let { failedErrorsByMmsId[it] = state.error }
            }
        }
        return MmsTransferBatchUpdate(
            sendingIds = sendingIds,
            sentIds = sentIds,
            downloadingIds = downloadingIds,
            failedErrorsByMmsId = failedErrorsByMmsId,
            shouldRefresh = shouldRefresh,
        )
    }

    private fun applyMmsTransferUpdateToState(
        current: ConversationMoveUiState,
        update: MmsTransferBatchUpdate,
    ): ConversationMoveUiState {
        val updatedMmsMeta =
            current.mmsMetaByMessageId.mapValues { (_, meta) ->
                val failedError = update.failedErrorsByMmsId[meta.mmsId]
                when {
                    meta.mmsId in update.sendingIds || meta.mmsId in update.sentIds ->
                        meta.copy(errorState = null)
                    meta.mmsId in update.downloadingIds ->
                        meta.copy(
                            downloadState = MmsDownloadState.DOWNLOADING,
                            errorState = null,
                        )
                    failedError != null -> {
                        val nextState =
                            if (meta.downloadState == MmsDownloadState.DOWNLOADING ||
                                meta.downloadState == MmsDownloadState.RETRYABLE_FAILURE
                            ) {
                                MmsDownloadState.RETRYABLE_FAILURE
                            } else {
                                meta.downloadState
                            }
                        meta.copy(downloadState = nextState, errorState = failedError)
                    }
                    else -> meta
                }
            }
        val updatedOutboundMeta =
            current.outboundMetaByMessageId.mapValues { (msgId, outMeta) ->
                val mmsId = msgId.removePrefix("mms:").toLongOrNull()
                when {
                    mmsId == null -> outMeta
                    mmsId in update.sendingIds -> outMeta.copy(status = OutboundMessageStatus.SENDING)
                    mmsId in update.sentIds -> outMeta.copy(status = OutboundMessageStatus.SENT)
                    mmsId in update.failedErrorsByMmsId -> outMeta.copy(status = OutboundMessageStatus.FAILED)
                    else -> outMeta
                }
            }
        return current.copy(
            mmsMetaByMessageId = updatedMmsMeta,
            outboundMetaByMessageId = updatedOutboundMeta,
        )
    }

    private suspend fun applyLiveMmsTransferStates(
        states: Map<String, MmsTransferState>,
        senderAddress: String,
        expectedGeneration: Long,
    ) {
        if (states.isEmpty() || bindGeneration.get() != expectedGeneration) return
        val update = collectMmsTransferUpdates(states)
        if (update.hasMetaUpdates) {
            _uiState.update { current -> applyMmsTransferUpdateToState(current, update) }
        }
        if (update.shouldRefresh && boundSenderAddress == senderAddress) {
            refreshThreadFromTelephony(
                senderAddress = senderAddress,
                threadId = boundThreadId,
                expectedGeneration = expectedGeneration,
            )
        }
    }

    private suspend fun clearLoadedMessages(expectedGeneration: Long) {
        evaluationMutex.withLock {
            if (bindGeneration.get() != expectedGeneration) return
            currentIncomingMessages = emptyList()
            evaluatedCacheByMessageId.clear()
        }
        if (bindGeneration.get() != expectedGeneration) return
        loadedThreadRecords = emptyList()
        hasMoreOlderMessages = false
        isLoadingOlderMessages = false
        if (_uiState.value.editingFailedMessage != null) {
            clearEditingFailedMessageAndRestoreDraft()
        }
        _uiState.update { current ->
            current.copy(
                messages = emptyList(),
                outboundMetaByMessageId = emptyMap(),
                mmsMetaByMessageId = emptyMap(),
                messageSimLabelByMessageId = emptyMap(),
                messageSubIdByMessageId = emptyMap(),
                selectedMessageId = null,
                hasMoreOlderMessages = false,
                isLoadingOlderMessages = false,
                isInitialLoading = false,
                selectedMessageIds = emptySet(),
                pendingUndoAction = null,
                failedSendSummary = FailedSendSummaryUiState(),
            )
        }
    }

    private suspend fun refreshThreadFromTelephony(
        senderAddress: String,
        threadId: Long,
        preserveOlderPages: Boolean = false,
        expectedGeneration: Long = bindGeneration.get(),
    ): Boolean {
        val (page, failedRefs) =
            coroutineScope {
                val pageDeferred =
                    async {
                        telephonyThreadRepository.loadMessagesPageForThread(
                            threadId = threadId,
                            fallbackAddress = senderAddress,
                            beforeTimestampEpochMs = null,
                            pageSize = initialPageSize,
                        )
                    }
                val failedDeferred =
                    async {
                        telephonyThreadRepository.loadFailedMessagesForThread(
                            threadId = threadId,
                            fallbackAddress = senderAddress,
                        )
                    }
                pageDeferred.await() to failedDeferred.await()
            }
        if (bindGeneration.get() != expectedGeneration) {
            return false
        }
        return applyFetchedMessagesPage(
            page = page,
            senderAddress = senderAddress,
            threadId = threadId,
            preserveOlderPages = preserveOlderPages,
            expectedGeneration = expectedGeneration,
            failedRefs = failedRefs,
        )
    }

    private suspend fun applyFetchedMessagesPage(
        page: ThreadMessagePage,
        senderAddress: String,
        threadId: Long,
        preserveOlderPages: Boolean,
        expectedGeneration: Long,
        failedRefs: List<FailedThreadMessageRef>? = null,
        keepArchivedChatsArchived: Boolean? = null,
    ): Boolean {
        if (bindGeneration.get() != expectedGeneration) {
            return false
        }
        if (page.records.isEmpty()) {
            clearLoadedMessages(expectedGeneration)
            applyResolvedSimSelection(expectedGeneration)
            return false
        }

        val existingLoadedRecords = loadedThreadRecords
        val nextRecords =
            if (preserveOlderPages && existingLoadedRecords.size > initialPageSize) {
                withContext(ioDispatcher) {
                    val newestWindowStartCursor = page.records.first().toCursor()
                    val preservedOlder = existingLoadedRecords.filter { newestWindowStartCursor.isStrictlyAfter(it) }
                    mergeRecordsChronologically(preservedOlder, page.records)
                }
            } else {
                page.records
            }
        if (bindGeneration.get() != expectedGeneration) {
            return false
        }
        loadedThreadRecords = nextRecords
        hasMoreOlderMessages =
            if (preserveOlderPages && loadedThreadRecords.size > initialPageSize) {
                hasMoreOlderMessages
            } else {
                page.hasMoreOlder
            }
        applyLoadedThreadRecords(
            threadRecords = nextRecords,
            senderAddress = senderAddress,
            hasMoreOlder = hasMoreOlderMessages,
            isLoadingOlder = isLoadingOlderMessages,
            expectedGeneration = expectedGeneration,
        )
        if (failedRefs != null) {
            applyFailedMessageRefs(failedRefs, expectedGeneration)
        }
        val latestTimestampMs = nextRecords.maxOfOrNull { it.timestampEpochMs } ?: 0L
        if (latestTimestampMs > 0L) {
            autoUnarchiveThreadIfNewActivity(
                threadId = threadId,
                address = senderAddress,
                activityTimestampEpochMs = latestTimestampMs,
                keepArchivedChatsArchived = keepArchivedChatsArchived,
            )
        }
        return true
    }

    private data class ThreadHydrationInputs(
        val threadRecords: List<ThreadSmsRecord>,
        val resolvedSender: String,
        val expectedGeneration: Long,
        val targetThreadId: Long,
        val availableSims: List<ActiveSimSlot>,
        val resolvedSubIdForCarrier: Int,
    )

    private data class HydratedThreadRecords(
        val resolvedContact: ContactSummary?,
        val evaluated: List<EvaluatedSmsMessage>,
        val groupState: ResolvedGroupThreadState,
        val groupMmsSupported: Boolean,
        val smsFailureDetailsByMessageId: Map<String, SmsSendFailureDetails>,
    )

    internal suspend fun applyLoadedThreadRecords(
        threadRecords: List<ThreadSmsRecord>,
        senderAddress: String,
        hasMoreOlder: Boolean,
        isLoadingOlder: Boolean,
        expectedGeneration: Long = bindGeneration.get(),
    ) {
        if (bindGeneration.get() != expectedGeneration) return
        val unknownSenderLabel = resolveText(R.string.inbox_unknown_sender, "Unknown sender")
        val resolvedSender =
            senderAddress
                .takeIf {
                    it.isNotBlank() &&
                        !it.equals("Unknown sender", ignoreCase = true) &&
                        !it.equals(unknownSenderLabel, ignoreCase = true)
                }
                ?: threadRecords.firstOrNull { it.address.isNotBlank() }?.address
                ?: senderAddress.ifBlank { unknownSenderLabel }
        if (boundSenderAddress.isNullOrBlank() && resolvedSender.isNotBlank()) {
            boundSenderAddress = resolvedSender
        }
        val availableSims = _uiState.value.availableSims
        val resolvedSubIdForCarrier =
            resolveEffectiveSubscriptionId(
                availableSims = availableSims,
                manualSubscriptionId = manualSelectedSubscriptionId,
                persistedThreadSubscriptionId = persistedThreadSubscriptionId,
                threadRecords = threadRecords,
            )
        val hydrated =
            hydrateThreadRecordsInParallel(
                ThreadHydrationInputs(
                    threadRecords = threadRecords,
                    resolvedSender = resolvedSender,
                    expectedGeneration = expectedGeneration,
                    targetThreadId = boundThreadId,
                    availableSims = availableSims,
                    resolvedSubIdForCarrier = resolvedSubIdForCarrier,
                ),
            ) ?: return
        if (bindGeneration.get() != expectedGeneration) return
        rawThreadParticipantAddresses = hydrated.groupState.rawParticipantAddresses
        val latestDateLabel =
            threadRecords.lastOrNull()?.let {
                formatDaySeparatorLabel(it.timestampEpochMs)
            } ?: "Today"

        updateUiStateWithLoadedThread(
            threadRecords = threadRecords,
            resolvedSender = resolvedSender,
            resolvedContact = hydrated.resolvedContact,
            latestDateLabel = latestDateLabel,
            evaluated = hydrated.evaluated,
            groupState = hydrated.groupState,
            groupMmsSupported = hydrated.groupMmsSupported,
            smsFailureDetailsByMessageId = hydrated.smsFailureDetailsByMessageId,
            hasMoreOlder = hasMoreOlder,
            isLoadingOlder = isLoadingOlder,
        )
        refreshUnloadedInboundEligibility(
            threadRecords = threadRecords,
            resolvedSender = resolvedSender,
            hasMoreOlder = hasMoreOlder,
            expectedGeneration = expectedGeneration,
        )
    }

    private fun refreshUnloadedInboundEligibility(
        threadRecords: List<ThreadSmsRecord>,
        resolvedSender: String,
        hasMoreOlder: Boolean,
        expectedGeneration: Long,
    ) {
        val hasLoadedInbound = threadRecords.any { !it.isOutbound }
        if (hasLoadedInbound || !hasMoreOlder) {
            inboundHistoryCheckJob?.cancel()
        } else {
            checkUnloadedInboundMessagesIfNeeded(
                resolvedSender = resolvedSender,
                targetThreadId = boundThreadId,
                expectedGeneration = expectedGeneration,
            )
        }
    }

    private suspend fun resolveGroupStateAndCarrierSupport(inputs: ThreadHydrationInputs): Pair<ResolvedGroupThreadState, Boolean> {
        val groupState =
            resolveGroupMmsThreadState(
                threadId = inputs.targetThreadId,
                threadRecords = inputs.threadRecords,
                availableSims = inputs.availableSims,
            )
        val carrierGroupMmsSupported =
            !groupState.isGroupMmsThread ||
                effectiveSendModeCoordinator
                    .resolveCarrierConfig(inputs.resolvedSubIdForCarrier)
                    .groupMmsEnabled
        return groupState to carrierGroupMmsSupported
    }

    private suspend fun hydrateThreadRecordsInParallel(inputs: ThreadHydrationInputs): HydratedThreadRecords? =
        coroutineScope {
            val contactDeferred =
                async(ioDispatcher) {
                    onThreadHydrationStageForTest?.invoke(ThreadHydrationStageForTest.SENDER_CONTACT_LOOKUP)
                    contactsResolver.lookupByPhoneNumber(inputs.resolvedSender)
                }
            val evaluatedDeferred =
                async(ioDispatcher) {
                    onThreadHydrationStageForTest?.invoke(ThreadHydrationStageForTest.MESSAGE_DELTA_EVALUATION)
                    evaluateThreadRecordsDelta(inputs.threadRecords, inputs.resolvedSender, inputs.expectedGeneration)
                }
            val groupResolutionDeferred =
                async(ioDispatcher) {
                    onThreadHydrationStageForTest?.invoke(ThreadHydrationStageForTest.GROUP_MMS_RESOLUTION)
                    resolveGroupStateAndCarrierSupport(inputs)
                }
            val failureDetailsDeferred =
                async(ioDispatcher) {
                    onThreadHydrationStageForTest?.invoke(ThreadHydrationStageForTest.SMS_FAILURE_LOOKUP)
                    loadSmsFailureDetailsByMessageId(inputs.threadRecords)
                }

            val evaluated = evaluatedDeferred.await()
            if (evaluated == null || bindGeneration.get() != inputs.expectedGeneration) {
                contactDeferred.cancel()
                groupResolutionDeferred.cancel()
                failureDetailsDeferred.cancel()
                return@coroutineScope null
            }
            val resolvedContact = contactDeferred.await()
            if (bindGeneration.get() != inputs.expectedGeneration) {
                groupResolutionDeferred.cancel()
                failureDetailsDeferred.cancel()
                return@coroutineScope null
            }
            val (groupState, groupMmsSupported) = groupResolutionDeferred.await()
            if (bindGeneration.get() != inputs.expectedGeneration) {
                failureDetailsDeferred.cancel()
                return@coroutineScope null
            }
            val smsFailureDetailsByMessageId = failureDetailsDeferred.await()
            if (bindGeneration.get() != inputs.expectedGeneration) return@coroutineScope null
            HydratedThreadRecords(
                resolvedContact = resolvedContact,
                evaluated = evaluated,
                groupState = groupState,
                groupMmsSupported = groupMmsSupported,
                smsFailureDetailsByMessageId = smsFailureDetailsByMessageId,
            )
        }

    private fun loadSmsFailureDetailsByMessageId(threadRecords: List<ThreadSmsRecord>): Map<String, SmsSendFailureDetails> {
        val result = LinkedHashMap<String, SmsSendFailureDetails>()
        for (rec in threadRecords) {
            if (rec.isMms || rec.outboundState != OutboundDeliveryState.FAILED) continue
            outboundSmsCustodyHandler.getRecordedSendFailure(rec.providerUri)?.let { details ->
                result[rec.stableMessageId] = details
            }
        }
        return result
    }

    private fun captureInitialUnreadBoundaryIfNeeded(threadRecords: List<ThreadSmsRecord>) {
        if (hasCapturedInitialUnread || threadRecords.isEmpty()) return
        hasCapturedInitialUnread = true
        val unreadInbound = threadRecords.filter { !it.isOutbound && !it.isRead }
        initialFirstUnreadMessageId = unreadInbound.firstOrNull()?.stableMessageId
        initialUnreadMessageCount = unreadInbound.size
    }

    @Suppress("LongParameterList")
    private fun updateUiStateWithLoadedThread(
        threadRecords: List<ThreadSmsRecord>,
        resolvedSender: String,
        resolvedContact: ContactSummary?,
        latestDateLabel: String,
        evaluated: List<EvaluatedSmsMessage>,
        groupState: ResolvedGroupThreadState,
        groupMmsSupported: Boolean = true,
        smsFailureDetailsByMessageId: Map<String, SmsSendFailureDetails> = emptyMap(),
        hasMoreOlder: Boolean,
        isLoadingOlder: Boolean,
    ) {
        captureInitialUnreadBoundaryIfNeeded(threadRecords)
        var pendingSearchRecompute: PendingThreadSearchRecompute? = null
        _uiState.update { current ->
            val outboundMeta = buildOutboundMetaMap(threadRecords, current.availableSims, smsFailureDetailsByMessageId)
            val mmsMeta = buildMmsMetaMap(threadRecords, current.availableSims)
            val messageSubIds = buildMessageSubIdMap(threadRecords)
            val messageSimLabels = buildMessageSimLabelMap(messageSubIds, current.availableSims)
            val resolvedSubId =
                resolveEffectiveSubscriptionId(
                    availableSims = current.availableSims,
                    manualSubscriptionId = manualSelectedSubscriptionId,
                    persistedThreadSubscriptionId = persistedThreadSubscriptionId,
                    threadRecords = threadRecords,
                )
            val selected = evaluated.firstOrNull { it.sms.messageId == current.selectedMessageId } ?: evaluated.lastOrNull()
            val recomputedSearch = recomputeThreadSearchState(current, evaluated, outboundMeta.keys)
            pendingSearchRecompute = recomputedSearch.pendingRecompute
            val resolvedPinnedMessages = resolvePinnedMessagesAfterLoad(current.pinnedMessages, evaluated, hasMoreOlder)
            current.copy(
                threadHeader = TraiHeaderParser.parse(resolvedSender),
                contactDisplayName = resolvedContact?.displayName,
                contactPhotoUri = resolvedContact?.photoThumbnailUri,
                contactLookupKey = resolvedContact?.lookupKey,
                hasReadContactsPermission = contactsResolver.hasReadContactsPermission(),
                dateLabel = latestDateLabel,
                messages = evaluated,
                outboundMetaByMessageId = outboundMeta,
                mmsMetaByMessageId = mmsMeta,
                messageSimLabelByMessageId = messageSimLabels,
                messageSubIdByMessageId = messageSubIds,
                selectedSubscriptionId = resolvedSubId,
                selectedMessageId = selected?.sms?.messageId,
                selectedDestination = selected?.decision?.category ?: current.selectedDestination,
                highlightedMessageId = recomputedSearch.highlightedId,
                pinnedMessages = resolvedPinnedMessages,
                activePinnedMessageIndex =
                    resolveNextActivePinnedIndex(current.pinnedMessages, current.activePinnedMessageIndex, resolvedPinnedMessages),
                activeUnansweredNudge = resolveActiveUnansweredNudgeForLoadedThread(current, resolvedSender, evaluated, outboundMeta),
                hasMoreOlderMessages = hasMoreOlder,
                hasInboundMessagesInHistory = resolveHasInboundInHistory(threadRecords, hasMoreOlder, current.hasInboundMessagesInHistory),
                isLoadingOlderMessages = isLoadingOlder,
                isInitialLoading = false,
                isGroupMmsThread = groupState.isGroupMmsThread,
                groupParticipants = groupState.participants,
                senderDisplayNamesByAddress = groupState.senderDisplayNamesByAddress,
                isGroupMmsSupportedByCarrier = groupMmsSupported,
                mmsStatusMessage = resolveGroupMmsStatusMessage(groupState.isGroupMmsThread, groupMmsSupported, current.mmsStatusMessage),
                threadSearchMatchIds = recomputedSearch.matchIds,
                threadSearchResults = recomputedSearch.results,
                activeThreadSearchMatchIndex = recomputedSearch.activeIndex,
                firstUnreadMessageId = initialFirstUnreadMessageId,
                unreadMessageCount = initialUnreadMessageCount,
            )
        }
        clearEditingFailedMessageIfNoLongerFailed()
        pendingSearchRecompute?.let(::launchInMemoryThreadSearchRecompute)
    }

    private fun resolveHasInboundInHistory(
        threadRecords: List<ThreadSmsRecord>,
        hasMoreOlder: Boolean,
        currentHasInbound: Boolean?,
    ): Boolean? =
        when {
            threadRecords.any { !it.isOutbound } -> true
            !hasMoreOlder -> false
            else -> currentHasInbound
        }

    private fun resolveGroupMmsStatusMessage(
        isGroupMmsThread: Boolean,
        groupMmsSupported: Boolean,
        currentStatusMessage: String?,
    ): String? =
        if (isGroupMmsThread && !groupMmsSupported) {
            resolveMmsErrorMessage(MmsErrorMapper.groupMmsUnsupported())
        } else {
            currentStatusMessage
        }

    private fun resolveActiveUnansweredNudgeForLoadedThread(
        current: ConversationMoveUiState,
        resolvedSender: String,
        evaluated: List<EvaluatedSmsMessage>,
        outboundMeta: Map<String, OutboundMessageMeta>,
    ): UnansweredNudgeResult? {
        val nowMillis = System.currentTimeMillis()
        return computeActiveUnansweredNudge(
            threadKey = resolveCanonicalNotificationThreadKey(boundThreadId, resolvedSender),
            messages = evaluated,
            outboundMetaByMessageId = outboundMeta,
            isMuted = isConversationMutedAt(current.isChatMuted, current.snoozedUntilEpochMillis, nowMillis),
            isSpamThread = current.isSpamThread,
            hasDraft = _replyDraftState.value.draft.isNotBlank() || current.replyDraft.isNotBlank(),
            nowMillis = nowMillis,
        )
    }

    private data class RecomputedThreadSearchState(
        val matchIds: List<String>,
        val results: List<ThreadSearchResultItem>,
        val activeIndex: Int,
        val highlightedId: String?,
        val pendingRecompute: PendingThreadSearchRecompute? = null,
    )

    private data class PendingThreadSearchRecompute(
        val query: String,
        val filter: ThreadSearchFilterState,
        val evaluated: List<EvaluatedSmsMessage>,
        val outboundMessageIds: Set<String>,
    )

    private fun recomputeThreadSearchState(
        current: ConversationMoveUiState,
        evaluated: List<EvaluatedSmsMessage>,
        outboundMessageIds: Set<String>,
    ): RecomputedThreadSearchState {
        val isSearchActive =
            current.isThreadSearchOpen &&
                (current.threadSearchQuery.isNotBlank() || current.threadSearchFilter.hasActiveFilters)
        if (!isSearchActive) {
            return RecomputedThreadSearchState(
                matchIds = emptyList(),
                results = emptyList(),
                activeIndex = -1,
                highlightedId = current.highlightedMessageId,
            )
        }
        return RecomputedThreadSearchState(
            matchIds = current.threadSearchMatchIds,
            results = current.threadSearchResults,
            activeIndex = current.activeThreadSearchMatchIndex,
            highlightedId = current.highlightedMessageId,
            pendingRecompute =
                PendingThreadSearchRecompute(
                    query = current.threadSearchQuery,
                    filter = current.threadSearchFilter,
                    evaluated = evaluated,
                    outboundMessageIds = outboundMessageIds,
                ),
        )
    }

    private fun launchInMemoryThreadSearchRecompute(recompute: PendingThreadSearchRecompute) {
        inMemoryThreadSearchJob?.cancel()
        val expectedGeneration = bindGeneration.get()
        val filterBounds = recompute.filter.toQueryBounds()
        inMemoryThreadSearchJob =
            viewModelScope.launch {
                val inMemoryHits =
                    withContext(defaultDispatcher) {
                        computeThreadSearchHits(
                            messages = recompute.evaluated,
                            query = recompute.query,
                            outboundMessageIds = recompute.outboundMessageIds,
                            filterBounds = filterBounds,
                        )
                    }
                if (bindGeneration.get() != expectedGeneration) return@launch
                _uiState.update { current ->
                    if (!current.isThreadSearchOpen ||
                        current.threadSearchQuery != recompute.query ||
                        current.threadSearchFilter != recompute.filter
                    ) {
                        current
                    } else {
                        val mergedResults = mergeThreadSearchResultLists(current.threadSearchResults, inMemoryHits)
                        val nextSearchMatches =
                            if (mergedResults.isNotEmpty()) {
                                mergedResults.map { it.messageId }
                            } else {
                                current.threadSearchMatchIds
                            }
                        val previousActiveMatchId =
                            current.threadSearchMatchIds.getOrNull(current.activeThreadSearchMatchIndex)
                        val nextActiveSearchIndex =
                            resolveNextActiveSearchIndex(
                                previousActiveMatchId = previousActiveMatchId,
                                nextMatches = nextSearchMatches,
                            )
                        val activeMatchId = nextSearchMatches.getOrNull(nextActiveSearchIndex)
                        val loadedHighlight =
                            activeMatchId?.takeIf {
                                hasLoadedRecordWithId(loadedThreadRecords, it) ||
                                    current.messages.any { msg -> msg.sms.messageId == it }
                            }
                        current.copy(
                            threadSearchMatchIds = nextSearchMatches,
                            threadSearchResults = mergedResults,
                            activeThreadSearchMatchIndex = nextActiveSearchIndex,
                            highlightedMessageId = loadedHighlight,
                        )
                    }
                }
            }
    }

    private data class ResolvedGroupThreadState(
        val isGroupMmsThread: Boolean,
        val participants: List<GroupParticipantUiModel>,
        val senderDisplayNamesByAddress: Map<String, String>,
        val rawParticipantAddresses: List<String> = emptyList(),
    )

    private suspend fun resolveGroupMmsThreadState(
        threadId: Long,
        threadRecords: List<ThreadSmsRecord>,
        availableSims: List<ActiveSimSlot>,
    ): ResolvedGroupThreadState =
        withContext(ioDispatcher) {
            val canonicalParticipants =
                if (threadId > 0L) {
                    telephonyThreadRepository.loadThreadParticipants(threadId)
                } else {
                    emptyList()
                }
            val hydratedAddresses = ArrayList<String>(canonicalParticipants.size + threadRecords.size)
            hydratedAddresses += canonicalParticipants
            for (rec in threadRecords) {
                if (rec.participantAddresses.isNotEmpty()) {
                    hydratedAddresses += rec.participantAddresses
                } else if (rec.isMms && rec.address.isNotBlank()) {
                    hydratedAddresses += rec.address
                }
            }
            buildResolvedGroupThreadState(
                rawParticipants = hydratedAddresses,
                threadRecords = threadRecords,
                availableSims = availableSims,
            )
        }

    private fun buildResolvedGroupThreadState(
        rawParticipants: List<String>,
        threadRecords: List<ThreadSmsRecord>,
        availableSims: List<ActiveSimSlot>,
    ): ResolvedGroupThreadState {
        val selfNumbers = collectSelfNumbers(availableSims)
        val nonSelfAddresses = ActiveSimProvider.filterOutSelfNumbers(rawParticipants, selfNumbers)
        val isGroupThread = nonSelfAddresses.size > 1
        if (!isGroupThread) {
            return ResolvedGroupThreadState(
                isGroupMmsThread = false,
                participants = emptyList(),
                senderDisplayNamesByAddress = emptyMap(),
                rawParticipantAddresses = rawParticipants,
            )
        }
        val senderNames = LinkedHashMap<String, String>()
        val allLookupAddresses = LinkedHashSet<String>()
        allLookupAddresses += nonSelfAddresses
        for (rec in threadRecords) {
            if (!rec.isOutbound) {
                val sender = rec.address.trim()
                if (sender.isNotEmpty()) {
                    allLookupAddresses += sender
                }
            }
        }
        val uncachedAddresses =
            allLookupAddresses.filter { address ->
                val cacheKey = ActiveSimProvider.normalizePhoneKey(address).ifEmpty { address }
                cacheKey !in resolvedGroupContactCache
            }
        if (uncachedAddresses.isNotEmpty()) {
            val batchResults = contactsResolver.lookupBatchByPhoneNumbers(uncachedAddresses)
            for (address in uncachedAddresses) {
                val cacheKey = ActiveSimProvider.normalizePhoneKey(address).ifEmpty { address }
                val summary = batchResults[address] ?: batchResults[cacheKey]
                resolvedGroupContactCache[cacheKey] = summary
            }
        }
        val participants =
            nonSelfAddresses.map { address ->
                val cacheKey = ActiveSimProvider.normalizePhoneKey(address).ifEmpty { address }
                val contact = resolvedGroupContactCache[cacheKey]
                val displayName = contact?.displayName?.takeIf { it.isNotBlank() }
                recordDisplayName(senderNames, address, displayName)
                GroupParticipantUiModel(
                    address = address,
                    displayName = displayName,
                    photoThumbnailUri = contact?.photoThumbnailUri,
                    contactLookupKey = contact?.lookupKey,
                )
            }
        populateMissingIncomingSenderNames(threadRecords, senderNames)
        return ResolvedGroupThreadState(
            isGroupMmsThread = true,
            participants = participants,
            senderDisplayNamesByAddress = senderNames,
            rawParticipantAddresses = rawParticipants,
        )
    }

    private fun populateMissingIncomingSenderNames(
        threadRecords: List<ThreadSmsRecord>,
        senderNames: MutableMap<String, String>,
    ) {
        for (rec in threadRecords) {
            if (rec.isOutbound) continue
            val sender = rec.address.trim()
            if (sender.isEmpty()) continue
            val normalizedKey = ActiveSimProvider.normalizePhoneKey(sender)
            if (sender in senderNames || normalizedKey in senderNames) continue
            val cacheKey = normalizedKey.ifEmpty { sender }
            val contactName = resolvedGroupContactCache[cacheKey]?.displayName?.takeIf { it.isNotBlank() }
            recordDisplayName(senderNames, sender, contactName)
        }
    }

    private fun recordDisplayName(
        senderNames: MutableMap<String, String>,
        address: String,
        displayName: String?,
    ) {
        if (displayName.isNullOrBlank()) return
        senderNames[address] = displayName
        val normalizedKey = ActiveSimProvider.normalizePhoneKey(address)
        if (normalizedKey.isNotEmpty()) {
            senderNames[normalizedKey] = displayName
        }
    }

    private fun collectSelfNumbers(availableSims: List<ActiveSimSlot>): Set<String> {
        val selfNumbers = LinkedHashSet<String>()
        for (sim in availableSims) {
            sim.phoneNumber
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { selfNumbers += it }
        }
        if (activeSimProvider.hasReadPhoneStatePermission()) {
            selfNumbers += activeSimProvider.getActiveSimPhoneNumbers()
        }
        return selfNumbers
    }

    private suspend fun evaluateThreadRecordsDelta(
        threadRecords: List<ThreadSmsRecord>,
        resolvedSender: String,
        expectedGeneration: Long,
    ): List<EvaluatedSmsMessage>? {
        if (bindGeneration.get() != expectedGeneration) return null
        val effectiveSenders = threadRecords.map { rec -> rec.address.ifBlank { resolvedSender } }
        val savedStatusBySender = contactsResolver.resolveSavedContactStatus(effectiveSenders)
        if (bindGeneration.get() != expectedGeneration) return null
        val outboundMessageIds =
            threadRecords
                .filter { it.isOutbound }
                .mapTo(HashSet()) { it.stableMessageId }
        val incomingModels = buildIncomingModelsForRecords(threadRecords, effectiveSenders, savedStatusBySender)
        val deltaIncoming =
            evaluationMutex.withLock {
                if (bindGeneration.get() != expectedGeneration) return@withLock null
                currentIncomingMessages = incomingModels
                incomingModels.filter { sms ->
                    val cached = evaluatedCacheByMessageId[sms.messageId]
                    cached == null || cached.first != buildEvalSignature(sms)
                }
            } ?: return null

        val newlyEvaluated =
            if (deltaIncoming.isNotEmpty()) {
                evaluateAndEnrichBatch(
                    messages = deltaIncoming,
                    outboundMessageIds = outboundMessageIds,
                )
            } else {
                emptyList()
            }
        if (bindGeneration.get() != expectedGeneration) return null

        val expectedSignatures = incomingModels.associate { it.messageId to buildEvalSignature(it) }
        return evaluationMutex.withLock {
            if (bindGeneration.get() != expectedGeneration) return@withLock null
            for (item in newlyEvaluated) {
                val sig = buildEvalSignature(item.sms)
                if (expectedSignatures[item.sms.messageId] == sig) {
                    evaluatedCacheByMessageId[item.sms.messageId] = sig to item
                }
            }
            val activeIds = currentIncomingMessages.mapTo(HashSet(currentIncomingMessages.size)) { it.messageId }
            evaluatedCacheByMessageId.keys.retainAll(activeIds)
            incomingModels.mapNotNull { evaluatedCacheByMessageId[it.messageId]?.second }
        }
    }

    private fun buildIncomingModelsForRecords(
        threadRecords: List<ThreadSmsRecord>,
        effectiveSenders: List<String>,
        savedStatusBySender: Map<String, Boolean>,
    ): List<IncomingSms> {
        val activeSims = _uiState.value.availableSims
        return threadRecords.mapIndexed { index, rec ->
            val effectiveSender = effectiveSenders[index]
            val resolvedSimSlot =
                if (rec.subId >= 0) {
                    activeSims.firstOrNull { it.subscriptionId == rec.subId }?.slotNumber ?: 0
                } else {
                    0
                }
            IncomingSms(
                messageId = rec.stableMessageId,
                sender = effectiveSender,
                body = rec.body,
                timestampEpochMs = rec.timestampEpochMs,
                formattedTime = formatBubbleTime(rec.timestampEpochMs),
                simSlot = resolvedSimSlot,
                isSavedContact = savedStatusBySender[effectiveSender] == true,
            )
        }
    }

    private suspend fun evaluateAndEnrichBatch(
        messages: List<IncomingSms>,
        outboundMessageIds: Set<String> = currentOutboundMessageIds(),
    ): List<EvaluatedSmsMessage> {
        if (messages.isEmpty()) return emptyList()
        return scopedInboxRepository.evaluateAndPersistBatch(
            messages = messages,
            nowEpochMs = System.currentTimeMillis(),
            outboundMessageIds = outboundMessageIds,
            persistDerivedLedger = false,
            extractInMemoryTransactions = true,
        )
    }

    fun currentThreadSmsIds(): List<String> = _uiState.value.messages.map { it.sms.messageId }

    private fun currentOutboundMessageIds(): Set<String> =
        loadedThreadRecords
            .filter { it.isOutbound }
            .mapTo(HashSet()) { it.stableMessageId }

    private suspend fun autoUnarchiveThreadIfNeeded(
        threadId: Long,
        address: String,
    ) {
        val dao = threadTriageStateDao ?: return
        val candidateKeys = resolveCandidateThreadKeys(threadId = threadId, address = address)
        if (candidateKeys.isEmpty()) return
        val unarchivedAny =
            withContext(ioDispatcher) {
                dao.clearArchivedForThreadKeys(
                    threadKeys = candidateKeys,
                    updatedAtMillis = System.currentTimeMillis(),
                ) > 0
            }
        if (unarchivedAny) {
            cachedThreadArchived = false
            _uiState.update { it.copy(isChatArchived = false) }
            backgroundInboxSorter?.refreshInboxIfAuthorized()
        }
    }

    private suspend fun autoUnarchiveThreadIfNewActivity(
        threadId: Long,
        address: String,
        activityTimestampEpochMs: Long,
        keepArchivedChatsArchived: Boolean? = null,
    ) {
        val dao = threadTriageStateDao ?: return
        val candidateKeys = resolveCandidateThreadKeys(threadId = threadId, address = address)
        if (candidateKeys.isEmpty()) return
        val unarchivedAny =
            withContext(ioDispatcher) {
                val shouldKeepArchived =
                    keepArchivedChatsArchived
                        ?: parseKeepArchivedChatsArchived(
                            runSuspendCatching {
                                appMetadataDao
                                    ?.getByKeys(listOf(KEY_KEEP_ARCHIVED_CHATS_ARCHIVED))
                                    ?.firstOrNull { it.metadataKey == KEY_KEEP_ARCHIVED_CHATS_ARCHIVED }
                                    ?.metadataValue
                            }.getOrNull(),
                        )
                if (shouldKeepArchived) return@withContext false
                val now = System.currentTimeMillis()
                val updatedRows =
                    dao
                        .getByThreadKeys(candidateKeys)
                        .mapNotNull { existing ->
                            if (existing.isArchived && activityTimestampEpochMs > existing.updatedAtMillis) {
                                existing.copy(isArchived = false, updatedAtMillis = now)
                            } else {
                                null
                            }
                        }
                if (updatedRows.isNotEmpty()) {
                    dao.upsertAll(updatedRows)
                    true
                } else {
                    false
                }
            }
        if (unarchivedAny) {
            cachedThreadArchived = false
            _uiState.update { it.copy(isChatArchived = false) }
            backgroundInboxSorter?.refreshInboxIfAuthorized()
        }
    }

    private fun resolveCandidateThreadKeys(
        threadId: Long,
        address: String,
    ): List<String> =
        SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
            threadId = threadId,
            senderAddress = address,
            includeSenderKeysWithThreadId = true,
            includeLowercaseRawSender = true,
        )

    private fun buildEvalSignature(sms: IncomingSms): MessageEvalSignature =
        MessageEvalSignature(
            sender = sms.sender,
            body = sms.body,
            timestampEpochMs = sms.timestampEpochMs,
            formattedTime = sms.formattedTime,
            isSavedContact = sms.isSavedContact,
        )

    private fun updateEvaluatedCache(evaluated: List<EvaluatedSmsMessage>) {
        evaluatedCacheByMessageId.clear()
        for (item in evaluated) {
            evaluatedCacheByMessageId[item.sms.messageId] = buildEvalSignature(item.sms) to item
        }
    }

    private fun mergeRecordsChronologically(
        older: List<ThreadSmsRecord>,
        newer: List<ThreadSmsRecord>,
    ): List<ThreadSmsRecord> {
        chronologicalMergeCallCountForTest++
        return mergeThreadRecordsChronologically(older, newer)
    }

    private suspend fun resolveAndApplyContactHeader(senderAddress: String) {
        val contact =
            withContext(ioDispatcher) {
                contactsResolver.lookupByPhoneNumber(senderAddress)
            } ?: return
        _uiState.update { current ->
            if (boundSenderAddress != senderAddress) {
                current
            } else {
                current.copy(
                    contactDisplayName = contact.displayName,
                    contactPhotoUri = contact.photoThumbnailUri,
                    contactLookupKey = contact.lookupKey,
                    hasReadContactsPermission = contactsResolver.hasReadContactsPermission(),
                )
            }
        }
    }

    private fun buildOutboundMetaMap(
        records: List<ThreadSmsRecord>,
        activeSims: List<ActiveSimSlot>,
        smsFailureDetailsByMessageId: Map<String, SmsSendFailureDetails> = emptyMap(),
    ): Map<String, OutboundMessageMeta> {
        val result = LinkedHashMap<String, OutboundMessageMeta>()
        for (rec in records) {
            val state = rec.outboundState ?: continue
            val uiStatus =
                when (state) {
                    OutboundDeliveryState.SENDING -> OutboundMessageStatus.SENDING
                    OutboundDeliveryState.SENT -> OutboundMessageStatus.SENT
                    OutboundDeliveryState.FAILED -> OutboundMessageStatus.FAILED
                }
            val matchedSim = activeSims.firstOrNull { it.subscriptionId == rec.subId }
            result[rec.stableMessageId] =
                OutboundMessageMeta(
                    providerUri = rec.providerUri.toString(),
                    status = uiStatus,
                    simLabel = resolveSimLabel(rec.subId, activeSims),
                    subscriptionId = rec.subId,
                    deliveryReportStatus = rec.deliveryReportStatus,
                    simIconTint = matchedSim?.iconTintArgb,
                    simSlotIndex = matchedSim?.simSlotIndex,
                    smsFailureDetails =
                        if (uiStatus == OutboundMessageStatus.FAILED) {
                            smsFailureDetailsByMessageId[rec.stableMessageId]
                        } else {
                            null
                        },
                )
        }
        return result
    }

    private fun buildMmsMetaMap(
        records: List<ThreadSmsRecord>,
        activeSims: List<ActiveSimSlot>,
    ): Map<String, MmsMessageMeta> {
        val transferStates =
            mmsTransportCoordinator
                ?.transferStates
                ?.value
                ?.values
                .orEmpty()
        val activeDownloadingIds =
            transferStates
                .filterIsInstance<MmsTransferState.Downloading>()
                .map { it.mmsId }
                .toSet()
        val failedErrorsByMmsId =
            transferStates
                .filterIsInstance<MmsTransferState.Failed>()
                .mapNotNull { state -> state.mmsId?.let { it to state.error } }
                .toMap()
        val result = LinkedHashMap<String, MmsMessageMeta>()
        for (rec in records) {
            if (!rec.isMms) continue
            val effectiveDownloadState =
                if (rec.providerId in activeDownloadingIds) {
                    MmsDownloadState.DOWNLOADING
                } else {
                    rec.mmsDownloadState
                }
            result[rec.stableMessageId] =
                MmsMessageMeta(
                    mmsId = rec.providerId,
                    parts = rec.mmsParts,
                    downloadState = effectiveDownloadState,
                    contentLocation = rec.mmsContentLocation,
                    transactionId = rec.mmsTransactionId,
                    messageSizeBytes = rec.mmsMessageSizeBytes,
                    subscriptionId = rec.subId,
                    errorState = failedErrorsByMmsId[rec.providerId],
                    simLabel = resolveSimLabel(rec.subId, activeSims),
                    subject = rec.mmsSubject?.trim()?.takeIf { it.isNotEmpty() },
                )
        }
        return result
    }

    fun refreshSimAndRoleState() {
        refreshSimAndRoleStateInternal(expectedGeneration = bindGeneration.get())
    }

    private data class SimRoleRefreshSnapshot(
        val hasPerm: Boolean,
        val sims: List<ActiveSimSlot>,
        val roleHeld: Boolean,
        val persistedSimSignatures: Map<Int, String>,
        val effectiveSubId: Int,
        val carrierConfig: MmsCarrierConfig,
    )

    private fun refreshSimAndRoleStateInternal(expectedGeneration: Long) {
        simRefreshJob?.cancel()
        simRefreshJob =
            viewModelScope.launch {
                val refreshed =
                    withContext(ioDispatcher) {
                        val perm = activeSimProvider.hasReadPhoneStatePermission()
                        val activeSims = if (perm) activeSimProvider.getActiveSims() else emptyList()
                        val held = smsRoleController?.isSmsRoleHeld() ?: true
                        val simSigs = loadPersistedPerSimSignatures(activeSims)
                        val preferredSubId =
                            resolveEffectiveSubscriptionId(
                                availableSims = activeSims,
                                manualSubscriptionId = manualSelectedSubscriptionId,
                                persistedThreadSubscriptionId = persistedThreadSubscriptionId,
                                threadRecords = loadedThreadRecords,
                            )
                        val effectiveSubId = OutgoingSendModeCoordinator.normalizeSubscriptionId(preferredSubId)
                        val carrierConfig = effectiveSendModeCoordinator.resolveCarrierConfig(effectiveSubId)
                        SimRoleRefreshSnapshot(
                            hasPerm = perm,
                            sims = activeSims,
                            roleHeld = held,
                            persistedSimSignatures = simSigs,
                            effectiveSubId = effectiveSubId,
                            carrierConfig = carrierConfig,
                        )
                    }
                if (bindGeneration.get() != expectedGeneration) return@launch
                _uiState.update { current ->
                    val next =
                        applyRefreshedSimAndRoleState(
                            current = current,
                            refreshed = refreshed,
                        ).copy(
                            outgoingSendMode =
                                current.outgoingSendMode.copy(
                                    subscriptionId = refreshed.effectiveSubId,
                                    carrierConfig = refreshed.carrierConfig,
                                ),
                        )
                    if (refreshed.persistedSimSignatures.isEmpty()) {
                        next
                    } else {
                        next.copy(
                            perSimSignatures =
                                mergePersistedPerSimSignatures(
                                    current = next.perSimSignatures,
                                    persisted = refreshed.persistedSimSignatures,
                                    overriddenSubscriptionIds = overriddenPerSimSignatureIds,
                                ),
                        )
                    }
                }
                syncRefreshedSimsIntoForwardSession(refreshed.sims)
            }
    }

    private fun applyRefreshedSimAndRoleState(
        current: ConversationMoveUiState,
        refreshed: SimRoleRefreshSnapshot,
    ): ConversationMoveUiState {
        val sims = refreshed.sims
        val preferredSubId =
            resolveEffectiveSubscriptionId(
                availableSims = sims,
                manualSubscriptionId = manualSelectedSubscriptionId,
                persistedThreadSubscriptionId = persistedThreadSubscriptionId,
                threadRecords = loadedThreadRecords,
            )
        val simState =
            current
                .toDualSimSelectionState()
                .copy(selectedSubscriptionId = preferredSubId)
                .refresh(
                    hasReadPhoneStatePermission = refreshed.hasPerm,
                    availableSims = sims,
                )
        val resolvedSubId = simState.selectedSubscriptionId
        val updatedOutboundMeta =
            current.outboundMetaByMessageId.mapValues { (_, meta) ->
                val matchedSim = sims.firstOrNull { it.subscriptionId == meta.subscriptionId }
                meta.copy(
                    simLabel = resolveSimLabel(meta.subscriptionId, sims),
                    simIconTint = matchedSim?.iconTintArgb,
                    simSlotIndex = matchedSim?.simSlotIndex,
                )
            }
        val updatedMmsMeta =
            current.mmsMetaByMessageId.mapValues { (_, meta) ->
                meta.copy(simLabel = resolveSimLabel(meta.subscriptionId, sims))
            }
        val updatedMessageSimLabels = buildMessageSimLabelMap(current.messageSubIdByMessageId, sims)
        val filteredParticipants = filterGroupParticipantsForSims(current, sims)
        val nextIsGroup = current.isGroupMmsThread && filteredParticipants.size > 1
        val groupMmsSupported = !nextIsGroup || refreshed.carrierConfig.groupMmsEnabled
        val nextStatusMessage =
            if (nextIsGroup && !groupMmsSupported) {
                resolveMmsErrorMessage(MmsErrorMapper.groupMmsUnsupported())
            } else {
                current.mmsStatusMessage
            }
        return current.copy(
            hasReadPhoneStatePermission = simState.hasReadPhoneStatePermission,
            availableSims = simState.availableSims,
            selectedSubscriptionId = resolvedSubId,
            showSimPermissionRationale = simState.showSimPermissionRationale,
            outboundMetaByMessageId = updatedOutboundMeta,
            mmsMetaByMessageId = updatedMmsMeta,
            messageSimLabelByMessageId = updatedMessageSimLabels,
            isSmsRoleHeld = refreshed.roleHeld,
            isGroupMmsThread = nextIsGroup,
            groupParticipants = filteredParticipants,
            isGroupMmsSupportedByCarrier = groupMmsSupported,
            mmsStatusMessage = nextStatusMessage,
        )
    }

    private fun filterGroupParticipantsForSims(
        current: ConversationMoveUiState,
        sims: List<ActiveSimSlot>,
    ): List<GroupParticipantUiModel> {
        if (!current.isGroupMmsThread) return current.groupParticipants
        val selfNumbers = sims.mapNotNull { it.phoneNumber?.trim()?.takeIf(String::isNotEmpty) }
        val allowedKeys =
            ActiveSimProvider
                .filterOutSelfNumbers(
                    recipients = current.groupParticipants.map { it.address },
                    selfNumbers = selfNumbers,
                ).map { ActiveSimProvider.normalizePhoneKey(it) }
                .toHashSet()
        return current.groupParticipants.filter {
            ActiveSimProvider.normalizePhoneKey(it.address) in allowedKeys
        }
    }

    private fun applyResolvedSimSelection(expectedGeneration: Long) {
        if (bindGeneration.get() != expectedGeneration) return
        _uiState.update { current ->
            val resolvedSubId =
                resolveEffectiveSubscriptionId(
                    availableSims = current.availableSims,
                    manualSubscriptionId = manualSelectedSubscriptionId,
                    persistedThreadSubscriptionId = persistedThreadSubscriptionId,
                    threadRecords = loadedThreadRecords,
                )
            current.copy(selectedSubscriptionId = resolvedSubId)
        }
    }

    private data class InitialBindMetadata(
        val persistedSubscriptionId: Int?,
        val keepArchivedChatsArchived: Boolean,
    )

    private suspend fun loadInitialBindMetadata(
        threadId: Long,
        address: String,
    ): InitialBindMetadata =
        withContext(ioDispatcher) {
            val dao = appMetadataDao ?: return@withContext InitialBindMetadata(null, false)
            val primaryKey = threadSimMetadataKey(threadId = threadId, address = address)
            val addressKey =
                if (threadId > 0L) {
                    threadSimMetadataKey(threadId = -1L, address = address)
                } else {
                    null
                }
            val keys = listOfNotNull(primaryKey, addressKey, KEY_KEEP_ARCHIVED_CHATS_ARCHIVED).distinct()
            val valuesByKey =
                runSuspendCatching {
                    dao.getByKeys(keys).associateBy({ it.metadataKey }, { it.metadataValue })
                }.getOrDefault(emptyMap())
            val keepArchivedChatsArchived =
                parseKeepArchivedChatsArchived(valuesByKey[KEY_KEEP_ARCHIVED_CHATS_ARCHIVED])
            val primaryValue = primaryKey?.let { valuesByKey[it]?.toIntOrNull() }
            val fallbackValue = addressKey?.let { valuesByKey[it]?.toIntOrNull() }
            val persistedSubId =
                when {
                    primaryValue != null && primaryValue >= 0 -> primaryValue
                    fallbackValue != null && fallbackValue >= 0 -> fallbackValue
                    else -> null
                }
            InitialBindMetadata(
                persistedSubscriptionId = persistedSubId,
                keepArchivedChatsArchived = keepArchivedChatsArchived,
            )
        }

    private suspend fun persistThreadSimSelection(
        threadId: Long,
        address: String,
        subscriptionId: Int,
    ) {
        val dao = appMetadataDao ?: return
        val key = threadSimMetadataKey(threadId = threadId, address = address) ?: return
        withContext(ioDispatcher) {
            dao.upsertValue(
                key = key,
                value = subscriptionId.toString(),
                nowMillis = System.currentTimeMillis(),
            )
        }
    }

    fun onReplyDraftChanged(next: String) {
        _replyDraftState.update { current ->
            current.copy(
                draft = next,
                isDraftSaved = false,
            )
        }
        val currentUi = _uiState.value
        val nextNudge =
            if (next.isNotBlank()) {
                null
            } else {
                val nowMillis = System.currentTimeMillis()
                val isMutedOrSnoozed =
                    isConversationMutedAt(
                        isChatMuted = currentUi.isChatMuted,
                        snoozedUntilEpochMillis = currentUi.snoozedUntilEpochMillis,
                        nowMillis = nowMillis,
                    )
                computeActiveUnansweredNudge(
                    threadKey = resolveCanonicalNotificationThreadKey(boundThreadId, boundSenderAddress.orEmpty()),
                    messages = currentUi.messages,
                    outboundMetaByMessageId = currentUi.outboundMetaByMessageId,
                    isMuted = isMutedOrSnoozed,
                    isSpamThread = currentUi.isSpamThread,
                    hasDraft = false,
                    nowMillis = nowMillis,
                )
            }
        val shouldResetForceSms = next.isBlank() && currentUi.forceSmsForLongDraft
        val shouldUpdate =
            currentUi.mmsStatusMessage != null ||
                currentUi.scheduleConfirmationMessage != null ||
                currentUi.activeUnansweredNudge != nextNudge ||
                shouldResetForceSms
        if (shouldUpdate) {
            _uiState.update { current ->
                current.copy(
                    mmsStatusMessage = null,
                    scheduleConfirmationMessage = null,
                    activeUnansweredNudge = nextNudge,
                    forceSmsForLongDraft = if (next.isBlank()) false else current.forceSmsForLongDraft,
                )
            }
        }
        draftSaveJob?.cancel()
        if (_uiState.value.editingFailedMessage != null) return
        val address = boundSenderAddress?.trim().orEmpty()
        val threadId = boundThreadId
        draftSaveJob =
            viewModelScope.launch {
                if (draftSaveDebounceMs > 0L) {
                    delay(draftSaveDebounceMs)
                }
                persistReplyDraft(threadId = threadId, address = address, draft = next)
            }
    }

    fun onToggleSubjectFieldVisibility() {
        val currentUi = _uiState.value
        val previousSubject = _replyDraftState.value.subject.ifEmpty { currentUi.replySubject }
        val hiding = currentUi.isSubjectFieldVisible || previousSubject.isNotBlank()
        if (hiding) {
            val removedNonBlank = previousSubject.isNotBlank()
            _replyDraftState.update { it.copy(subject = "", isDraftSaved = false) }
            _uiState.update {
                it.copy(
                    isSubjectFieldVisible = false,
                    replySubject = "",
                    subjectRemovalUndoEvent =
                        if (removedNonBlank) {
                            SubjectRemovalUndoEvent(
                                id = nextSubjectRemovalUndoId++,
                                removedSubject = previousSubject,
                            )
                        } else {
                            null
                        },
                    mmsStatusMessage = null,
                    scheduleConfirmationMessage = null,
                )
            }
            val address = boundSenderAddress?.trim().orEmpty()
            val threadId = boundThreadId
            subjectDraftSaveJob?.cancel()
            subjectDraftSaveJob =
                viewModelScope.launch {
                    persistReplySubjectDraft(threadId = threadId, address = address, subject = "")
                }
        } else {
            _uiState.update {
                it.copy(
                    isSubjectFieldVisible = true,
                    subjectRemovalUndoEvent = null,
                    mmsStatusMessage = null,
                    scheduleConfirmationMessage = null,
                )
            }
        }
    }

    fun onUndoRemoveSubject(removedSubject: String? = null) {
        val subjectToRestore = removedSubject ?: _uiState.value.subjectRemovalUndoEvent?.removedSubject ?: return
        if (subjectToRestore.isBlank()) {
            onConsumeSubjectRemovalUndoEvent()
            return
        }
        val sanitized = sanitizeMmsSubjectInput(subjectToRestore)
        _replyDraftState.update { current ->
            current.copy(
                subject = sanitized,
                isDraftSaved = false,
            )
        }
        _uiState.update { current ->
            current.copy(
                replySubject = sanitized,
                isSubjectFieldVisible = true,
                subjectRemovalUndoEvent = null,
                mmsStatusMessage = null,
                scheduleConfirmationMessage = null,
            )
        }
        subjectDraftSaveJob?.cancel()
        val address = boundSenderAddress?.trim().orEmpty()
        val threadId = boundThreadId
        subjectDraftSaveJob =
            viewModelScope.launch {
                persistReplySubjectDraft(threadId = threadId, address = address, subject = sanitized)
            }
    }

    fun onConsumeSubjectRemovalUndoEvent(eventId: Long? = null) {
        _uiState.update { current ->
            val currentEvent = current.subjectRemovalUndoEvent
            if (currentEvent == null || (eventId != null && currentEvent.id != eventId)) {
                current
            } else {
                current.copy(subjectRemovalUndoEvent = null)
            }
        }
    }

    fun onReplySubjectChanged(next: String) {
        val sanitized = sanitizeMmsSubjectInput(next)
        _replyDraftState.update { current ->
            current.copy(
                subject = sanitized,
                isDraftSaved = false,
            )
        }
        _uiState.update { current ->
            current.copy(
                replySubject = sanitized,
                isSubjectFieldVisible = current.isSubjectFieldVisible || sanitized.isNotEmpty(),
                subjectRemovalUndoEvent = null,
                mmsStatusMessage = null,
                scheduleConfirmationMessage = null,
            )
        }
        subjectDraftSaveJob?.cancel()
        val address = boundSenderAddress?.trim().orEmpty()
        val threadId = boundThreadId
        subjectDraftSaveJob =
            viewModelScope.launch {
                if (draftSaveDebounceMs > 0L) {
                    delay(draftSaveDebounceMs)
                }
                persistReplySubjectDraft(threadId = threadId, address = address, subject = sanitized)
            }
    }

    fun onForceSmsForLongDraftClicked() {
        _uiState.update { current ->
            current.copy(forceSmsForLongDraft = true)
        }
    }

    private suspend fun loadPersistedDraftAndSubject(
        threadId: Long,
        address: String,
    ): RestoredPersistedDraft =
        withContext(ioDispatcher) {
            val providerDraft =
                telephonyThreadRepository.loadDraftForThread(
                    threadId = threadId,
                    fallbackAddress = address,
                )
            val draftKey =
                if (providerDraft.isNullOrBlank()) {
                    replyDraftMetadataKey(threadId = threadId, address = address)
                } else {
                    null
                }
            val subjectKey = replySubjectDraftMetadataKey(threadId = threadId, address = address)
            val attachmentsKey = replyAttachmentsDraftMetadataKey(threadId = threadId, address = address)
            val handoffNoticeKey =
                ThreadReplyDraftMetadataKeys.replyDraftHandoffNoticeKey(threadId = threadId, address = address)
            val keys = listOfNotNull(draftKey, subjectKey, attachmentsKey, handoffNoticeKey).distinct()
            val valuesByKey =
                if (keys.isEmpty()) {
                    emptyMap()
                } else {
                    runCatching {
                        appMetadataDao
                            ?.getByKeys(keys)
                            .orEmpty()
                            .associateBy({ it.metadataKey }, { it.metadataValue })
                    }.onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }.getOrDefault(emptyMap())
                }
            val resolvedDraft =
                if (!providerDraft.isNullOrBlank()) {
                    providerDraft
                } else {
                    draftKey?.let { valuesByKey[it] }?.takeIf { it.isNotBlank() }.orEmpty()
                }
            val resolvedSubject =
                subjectKey
                    ?.let { valuesByKey[it] }
                    ?.let(::sanitizeMmsSubjectInput)
                    ?.takeIf { it.isNotBlank() }
                    .orEmpty()
            val resolvedAttachments =
                resolveRestoredAttachments(
                    attachmentsKey = attachmentsKey,
                    rawAttachments = attachmentsKey?.let { valuesByKey[it] },
                )
            val handoffStatusMessage =
                consumeDraftHandoffNotice(
                    noticeKey = handoffNoticeKey,
                    rawNotice = handoffNoticeKey?.let { valuesByKey[it] },
                )
            RestoredPersistedDraft(
                draft = resolvedDraft,
                subject = resolvedSubject,
                attachments = resolvedAttachments,
                handoffStatusMessage = handoffStatusMessage,
            )
        }

    private suspend fun consumeDraftHandoffNotice(
        noticeKey: String?,
        rawNotice: String?,
    ): String? {
        if (noticeKey == null || rawNotice.isNullOrBlank()) return null
        runCatching { appMetadataDao?.deleteByKey(noticeKey) }
            .onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }
        val (droppedCount, maxAttachments) =
            ThreadReplyDraftMetadataKeys.parseAttachmentOverflowNotice(rawNotice) ?: return null
        val fallback =
            if (droppedCount == 1) {
                "1 attachment wasn't carried over because this thread reached the $maxAttachments-attachment MMS limit."
            } else {
                "$droppedCount attachments weren't carried over because this thread reached the $maxAttachments-attachment MMS limit."
            }
        return resolveQuantityText(
            resId = R.plurals.inbox_draft_handoff_attachments_truncated_notice,
            quantity = droppedCount,
            fallback = fallback,
            droppedCount,
            maxAttachments,
        )
    }

    private suspend fun resolveRestoredAttachments(
        attachmentsKey: String?,
        rawAttachments: String?,
    ): List<DraftMmsAttachment> {
        if (rawAttachments == null) return emptyList()
        val decoded =
            MmsDraftAttachmentCodec.decodeAttachments(
                serialized = rawAttachments,
                appPackageName = appContext?.packageName,
            )
        val (readable, unreadable) = decoded.partition(::isRestoredAttachmentReadable)
        if (unreadable.isNotEmpty()) {
            draftMmsAttachmentStore?.deleteStagedAttachments(unreadable)
        }
        if (readable.isEmpty() && attachmentsKey != null) {
            runCatching { appMetadataDao?.deleteByKey(attachmentsKey) }
                .onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }
        }
        return readable
    }

    private fun isRestoredAttachmentReadable(attachment: DraftMmsAttachment): Boolean {
        if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(attachment.uri)) {
            val store = draftMmsAttachmentStore
            if (store != null) {
                return store.isStagedTokenReadable(attachment.uri)
            }
            val parsedUri = runCatching { attachment.uri.toUri() }.getOrNull() ?: return false
            val loader = mmsAttachmentUriLoader ?: return false
            return runCatching { loader.isAttachmentReadable(parsedUri) }.getOrDefault(false)
        }
        val parsedUri = runCatching { attachment.uri.toUri() }.getOrNull() ?: return false
        val loader = mmsAttachmentUriLoader
        if (loader != null) {
            return runCatching { loader.isAttachmentReadable(parsedUri) }.getOrDefault(false)
        }
        val context = appContext
        if (context != null) {
            return runCatching { context.contentResolver.openInputStream(parsedUri)?.use { true } ?: false }.getOrDefault(false)
        }
        return true
    }

    private fun schedulePersistReplyAttachmentsDraft(
        threadId: Long,
        address: String,
        attachments: List<DraftMmsAttachment>,
    ) {
        attachmentsDraftSaveJob?.cancel()
        attachmentsDraftSaveJob =
            viewModelScope.launch {
                persistReplyAttachmentsDraft(
                    threadId = threadId,
                    address = address,
                    attachments = attachments,
                )
            }
    }

    private suspend fun persistReplyAttachmentsDraft(
        threadId: Long,
        address: String,
        attachments: List<DraftMmsAttachment>,
    ) {
        val key = replyAttachmentsDraftMetadataKey(threadId = threadId, address = address) ?: return
        val dao = appMetadataDao ?: return
        withContext(ioDispatcher) {
            if (attachments.isEmpty()) {
                runCatching { dao.deleteByKey(key) }
                    .onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }
            } else {
                runCatching {
                    dao.upsertValue(
                        key = key,
                        value = MmsDraftAttachmentCodec.encodeAttachments(attachments),
                        nowMillis = System.currentTimeMillis(),
                    )
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }
            }
        }
    }

    private suspend fun persistReplySubjectDraft(
        threadId: Long,
        address: String,
        subject: String,
    ) {
        val key = replySubjectDraftMetadataKey(threadId = threadId, address = address) ?: return
        val dao = appMetadataDao ?: return
        val sanitized = sanitizeMmsSubjectInput(subject)
        withContext(ioDispatcher) {
            if (sanitized.isBlank()) {
                runCatching { dao.deleteByKey(key) }
            } else {
                runCatching {
                    dao.upsertValue(
                        key = key,
                        value = sanitized,
                        nowMillis = System.currentTimeMillis(),
                    )
                }
            }
        }
        if (sanitized.isNotBlank()) {
            _replyDraftState.update { current ->
                if (current.subject == sanitized) current.copy(isDraftSaved = true) else current
            }
        }
    }

    private suspend fun persistReplyDraft(
        threadId: Long,
        address: String,
        draft: String,
    ) {
        val key = replyDraftMetadataKey(threadId = threadId, address = address)
        if (draft.isBlank()) {
            withContext(ioDispatcher) {
                telephonyThreadRepository.clearDraft(threadId = threadId, fallbackAddress = address)
                if (key != null) {
                    appMetadataDao?.deleteByKey(key)
                }
            }
            _replyDraftState.update { current ->
                if (current.draft.isBlank()) current.copy(isDraftSaved = false) else current
            }
            backgroundInboxSorter?.refreshInboxIfAuthorized()
            return
        }

        val roleHeld = _uiState.value.isSmsRoleHeld && (smsRoleController?.isSmsRoleHeld() ?: true)
        val persisted =
            withContext(ioDispatcher) {
                val savedToProvider =
                    if (roleHeld) {
                        telephonyThreadRepository.saveDraft(
                            threadId = threadId,
                            address = address,
                            body = draft,
                        )
                    } else {
                        false
                    }
                if (!savedToProvider && key != null && appMetadataDao != null) {
                    appMetadataDao.upsertValue(
                        key = key,
                        value = draft,
                        nowMillis = System.currentTimeMillis(),
                    )
                    true
                } else {
                    if (savedToProvider && key != null) {
                        appMetadataDao?.deleteByKey(key)
                    }
                    savedToProvider
                }
            }
        if (persisted) {
            _replyDraftState.update { current ->
                if (current.draft == draft) current.copy(isDraftSaved = true) else current
            }
            backgroundInboxSorter?.refreshInboxIfAuthorized()
        }
    }

    fun onThreadMovedToVaultOrTrash() {
        val threadId = boundThreadId
        val address = boundSenderAddress?.trim().orEmpty()
        val inMemoryAttachments = _uiState.value.pendingAttachments
        _replyDraftState.value = ConversationReplyDraftState()
        _uiState.update { current ->
            current.copy(
                replyDraft = "",
                replySubject = "",
                pendingAttachments = emptyList(),
                mmsBudget = null,
                isDraftSaved = false,
                mmsStatusMessage = null,
            )
        }
        viewModelScope.launch {
            clearPersistedDraft(
                threadId = threadId,
                address = address,
                inMemoryAttachments = inMemoryAttachments,
            )
        }
    }

    private suspend fun clearPersistedDraft(
        threadId: Long,
        address: String,
        cancelActiveDraftJobs: Boolean = true,
        inMemoryAttachments: List<DraftMmsAttachment> = _uiState.value.pendingAttachments,
    ) {
        if (cancelActiveDraftJobs) {
            draftSaveJob?.cancel()
            subjectDraftSaveJob?.cancel()
            attachmentsDraftSaveJob?.cancel()
        }
        val key = replyDraftMetadataKey(threadId = threadId, address = address)
        val subjectKey = replySubjectDraftMetadataKey(threadId = threadId, address = address)
        val attachmentsKey = replyAttachmentsDraftMetadataKey(threadId = threadId, address = address)
        val handoffNoticeKey =
            ThreadReplyDraftMetadataKeys.replyDraftHandoffNoticeKey(threadId = threadId, address = address)
        withContext(ioDispatcher) {
            telephonyThreadRepository.clearDraft(threadId = threadId, fallbackAddress = address)
            if (key != null) {
                appMetadataDao?.deleteByKey(key)
            }
            if (subjectKey != null) {
                appMetadataDao?.deleteByKey(subjectKey)
            }
            if (attachmentsKey != null) {
                deletePersistedStagedDraftFiles(attachmentsKey)
                appMetadataDao?.deleteByKey(attachmentsKey)
            }
            if (handoffNoticeKey != null) {
                appMetadataDao?.deleteByKey(handoffNoticeKey)
            }
            draftMmsAttachmentStore?.deleteStagedAttachments(inMemoryAttachments)
        }
    }

    private suspend fun deletePersistedStagedDraftFiles(attachmentsKey: String) {
        val store = draftMmsAttachmentStore ?: return
        val existingRaw =
            runCatching { appMetadataDao?.getByKey(attachmentsKey)?.metadataValue }
                .onFailure { throwable -> if (throwable is CancellationException) throw throwable }
                .getOrNull()
                ?: return
        val decoded =
            MmsDraftAttachmentCodec.decodeAttachments(
                serialized = existingRaw,
                appPackageName = appContext?.packageName,
            )
        store.deleteStagedAttachments(decoded)
    }

    fun onOpenScheduleSheet(nowEpochMillis: Long = System.currentTimeMillis()) {
        val snapshot = _uiState.value
        val activeDraft = currentActiveDraft(snapshot)
        val hasSubject = normalizeMmsSubjectForSend(currentActiveSubject(snapshot)) != null
        val canSchedule =
            snapshot.isSmsRoleHeld &&
                !snapshot.isSendingReply &&
                (activeDraft.isNotBlank() || snapshot.pendingAttachments.isNotEmpty() || hasSubject)
        if (!canSchedule) return
        val currentSnapshot = effectiveCapabilityCoordinator.snapshot.value
        val canExact =
            if (currentSnapshot.hasLoaded) {
                currentSnapshot.canScheduleExactAlarms
            } else {
                directBootScheduleCoordinator?.canScheduleExactAlarms?.value
                    ?: currentSnapshot.canScheduleExactAlarms
            }
        val defaultCustom =
            snapshot.customScheduledEpochMillis
                ?: ScheduleSendTimeCalculator.computePresetEpochMillis(
                    preset = ScheduleSendPreset.CUSTOM,
                    nowEpochMillis = nowEpochMillis,
                )
        _uiState.update {
            it.copy(
                showScheduleSheet = true,
                canScheduleExactAlarms = canExact,
                customScheduledEpochMillis = defaultCustom,
                scheduleValidationError = null,
                scheduleConfirmationMessage = null,
            )
        }
        refreshExactAlarmCapabilityIntoState(
            scope = viewModelScope,
            capabilityCoordinator = effectiveCapabilityCoordinator,
            uiState = _uiState,
            readCanScheduleExactAlarms = { it.canScheduleExactAlarms },
            withCanScheduleExactAlarms = { state, canScheduleExactAlarms ->
                state.copy(canScheduleExactAlarms = canScheduleExactAlarms)
            },
        )
    }

    private val _selectedScheduleRecurrenceRule = MutableStateFlow<String?>(null)
    val selectedScheduleRecurrenceRule: StateFlow<String?> = _selectedScheduleRecurrenceRule.asStateFlow()

    private val selectedScheduleRecurrenceEndEpochMillisState = MutableStateFlow<Long?>(null)
    private val selectedScheduleRecurrenceMaxOccurrencesState = MutableStateFlow<Int?>(null)
    private val scheduleAskBeforeSendingState = MutableStateFlow(false)

    fun onSelectScheduleRecurrenceRule(recurrenceRule: String?) {
        val normalized = ReminderRecurrenceCalculator.normalizeSupportedRule(recurrenceRule)
        _selectedScheduleRecurrenceRule.value = normalized
        if (normalized == null) {
            selectedScheduleRecurrenceEndEpochMillisState.value = null
            selectedScheduleRecurrenceMaxOccurrencesState.value = null
        }
        _uiState.update { current ->
            current.copy(
                selectedScheduleRecurrenceRule = normalized,
                selectedScheduleRecurrenceEndEpochMillis =
                    if (normalized == null) null else current.selectedScheduleRecurrenceEndEpochMillis,
                selectedScheduleRecurrenceMaxOccurrences =
                    if (normalized == null) null else current.selectedScheduleRecurrenceMaxOccurrences,
            )
        }
    }

    fun onSelectScheduleRecurrenceEndEpochMillis(endEpochMillis: Long?) {
        selectedScheduleRecurrenceEndEpochMillisState.value = endEpochMillis
        if (endEpochMillis != null) {
            selectedScheduleRecurrenceMaxOccurrencesState.value = null
        }
        _uiState.update { current ->
            current.copy(
                selectedScheduleRecurrenceEndEpochMillis = endEpochMillis,
                selectedScheduleRecurrenceMaxOccurrences =
                    if (endEpochMillis != null) null else current.selectedScheduleRecurrenceMaxOccurrences,
            )
        }
    }

    fun onSelectScheduleRecurrenceMaxOccurrences(maxOccurrences: Int?) {
        val normalized = maxOccurrences?.takeIf { it > 0 }
        selectedScheduleRecurrenceMaxOccurrencesState.value = normalized
        if (normalized != null) {
            selectedScheduleRecurrenceEndEpochMillisState.value = null
        }
        _uiState.update { current ->
            current.copy(
                selectedScheduleRecurrenceMaxOccurrences = normalized,
                selectedScheduleRecurrenceEndEpochMillis =
                    if (normalized != null) null else current.selectedScheduleRecurrenceEndEpochMillis,
            )
        }
    }

    fun onToggleScheduleAskBeforeSending(enabled: Boolean) {
        scheduleAskBeforeSendingState.value = enabled
        _uiState.update { current ->
            current.copy(scheduleAskBeforeSending = enabled)
        }
    }

    fun onDismissScheduleSheet() {
        _selectedScheduleRecurrenceRule.value = null
        selectedScheduleRecurrenceEndEpochMillisState.value = null
        selectedScheduleRecurrenceMaxOccurrencesState.value = null
        scheduleAskBeforeSendingState.value = false
        _uiState.update {
            it.copy(
                showScheduleSheet = false,
                selectedScheduleRecurrenceRule = null,
                selectedScheduleRecurrenceEndEpochMillis = null,
                selectedScheduleRecurrenceMaxOccurrences = null,
                scheduleAskBeforeSending = false,
                scheduleValidationError = null,
            )
        }
    }

    fun onSelectSchedulePreset(
        preset: ScheduleSendPreset,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        _uiState.update { current ->
            val validated =
                SharedSchedulePresetValidator.selectPreset(
                    preset = preset,
                    currentCustomEpochMillis = current.customScheduledEpochMillis,
                    nowEpochMillis = nowEpochMillis,
                )
            current.copy(
                selectedSchedulePreset = validated.selectedPreset,
                customScheduledEpochMillis = validated.customScheduledEpochMillis,
                scheduleValidationError = validated.validationError,
            )
        }
    }

    fun onAdjustCustomSchedule(
        deltaDays: Long = 0L,
        deltaMinutes: Long = 0L,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        _uiState.update { current ->
            val validated =
                SharedSchedulePresetValidator.adjustCustomSchedule(
                    currentCustomEpochMillis = current.customScheduledEpochMillis,
                    deltaDays = deltaDays,
                    deltaMinutes = deltaMinutes,
                    nowEpochMillis = nowEpochMillis,
                )
            current.copy(
                selectedSchedulePreset = validated.selectedPreset,
                customScheduledEpochMillis = validated.customScheduledEpochMillis,
                scheduleValidationError = validated.validationError,
            )
        }
    }

    fun onSetCustomScheduleEpochMillis(
        epochMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val error =
            if (ScheduleSendTimeCalculator.isFutureTimestamp(epochMillis, nowEpochMillis)) {
                null
            } else {
                resolveText(R.string.inbox_schedule_future_time_error, "Choose a future date and time")
            }
        _uiState.update { current ->
            current.copy(
                selectedSchedulePreset = ScheduleSendPreset.CUSTOM,
                customScheduledEpochMillis = epochMillis,
                scheduleValidationError = error,
            )
        }
    }

    private fun postScheduleStatusError(
        resId: Int,
        fallback: String,
    ) {
        _uiState.update { it.copy(mmsStatusMessage = resolveText(resId, fallback)) }
    }

    private fun canSaveEmptyScheduledBody(scheduleUuid: String): Boolean {
        val matchingScheduled =
            _uiState.value.pendingScheduledMessages.firstOrNull { it.scheduleUuid == scheduleUuid }
        return matchingScheduled != null &&
            (matchingScheduled.attachmentCount > 0 || !matchingScheduled.mmsSubject.isNullOrBlank())
    }

    @Suppress("LongParameterList")
    fun onEditScheduledMessage(
        scheduleUuid: String,
        updatedBody: String,
        updatedEpochMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
        recurrenceRule: String? = null,
        updateRecurrenceRule: Boolean = false,
        recurrenceEndEpochMillis: Long? = null,
        recurrenceMaxOccurrences: Int? = null,
        updateRecurrenceEndRules: Boolean = false,
        askBeforeSending: Boolean = false,
        updateAskBeforeSending: Boolean = false,
    ) {
        val trimmedBody = updatedBody.trim()
        if (trimmedBody.isEmpty() && !canSaveEmptyScheduledBody(scheduleUuid)) {
            postScheduleStatusError(R.string.inbox_inline_scheduled_edit_empty_error, "Enter a message before saving.")
            return
        }
        if (!ScheduleSendTimeCalculator.isFutureTimestamp(updatedEpochMillis, nowEpochMillis)) {
            postScheduleStatusError(R.string.inbox_schedule_future_time_error, "Choose a future date and time")
            return
        }
        val customRecurrenceUpdater = updateScheduledMessageWithRecurrenceAction
        val customUpdater = updateScheduledMessageAction
        val dispatcher = scheduledSmsRadioDispatcher
        if (customRecurrenceUpdater == null && customUpdater == null && dispatcher == null) {
            postScheduleStatusError(R.string.inbox_schedule_unavailable, "Message scheduling isn't available right now.")
            return
        }
        val effectiveBody =
            if (_uiState.value.simpleCharactersEnabled) {
                SmsSimpleCharacterTransliterator.transliterate(trimmedBody)
            } else {
                trimmedBody
            }
        viewModelScope.launch {
            val outcome =
                runCatching {
                    withContext(ioDispatcher) {
                        dispatchScheduledMessageUpdate(
                            scheduleUuid = scheduleUuid,
                            updatedEpochMillis = updatedEpochMillis,
                            effectiveBody = effectiveBody,
                            nowEpochMillis = nowEpochMillis,
                            recurrenceRule = recurrenceRule,
                            updateRecurrenceRule = updateRecurrenceRule,
                            recurrenceEndEpochMillis = recurrenceEndEpochMillis,
                            recurrenceMaxOccurrences = recurrenceMaxOccurrences,
                            updateRecurrenceEndRules = updateRecurrenceEndRules,
                            askBeforeSending = askBeforeSending,
                            updateAskBeforeSending = updateAskBeforeSending,
                        )
                    }
                }
            outcome.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            handleScheduledMessageEditOutcome(
                succeeded = outcome.isSuccess && outcome.getOrNull() != null,
                updatedEpochMillis = updatedEpochMillis,
            )
        }
    }

    private fun handleScheduledMessageEditOutcome(
        succeeded: Boolean,
        updatedEpochMillis: Long,
    ) {
        if (succeeded) {
            val formatted = ScheduleSendTimeCalculator.formatDateTime(updatedEpochMillis)
            val feedback =
                resolveText(
                    R.string.inbox_inline_scheduled_updated_format,
                    "Scheduled message updated for $formatted.",
                    formatted,
                )
            _uiState.update { it.copy(actionFeedbackMessage = feedback) }
        } else {
            postScheduleStatusError(
                R.string.inbox_inline_scheduled_action_failed,
                "Couldn't update scheduled message. Please try again.",
            )
        }
    }

    @Suppress("LongParameterList")
    private suspend fun dispatchScheduledMessageUpdate(
        scheduleUuid: String,
        updatedEpochMillis: Long,
        effectiveBody: String,
        nowEpochMillis: Long,
        recurrenceRule: String?,
        updateRecurrenceRule: Boolean,
        recurrenceEndEpochMillis: Long? = null,
        recurrenceMaxOccurrences: Int? = null,
        updateRecurrenceEndRules: Boolean = false,
        askBeforeSending: Boolean = false,
        updateAskBeforeSending: Boolean = false,
    ): ScheduledMessageWithParts? =
        when {
            updateScheduledMessageWithRecurrenceAction != null ->
                updateScheduledMessageWithRecurrenceAction.invoke(
                    scheduleUuid,
                    updatedEpochMillis,
                    effectiveBody,
                    nowEpochMillis,
                    recurrenceRule,
                    updateRecurrenceRule,
                )
            updateScheduledMessageAction != null ->
                updateScheduledMessageAction.invoke(
                    scheduleUuid,
                    updatedEpochMillis,
                    effectiveBody,
                    nowEpochMillis,
                )
            else ->
                scheduledSmsRadioDispatcher!!.updateScheduledMessage(
                    scheduleUuid = scheduleUuid,
                    scheduledForEpochMillis = updatedEpochMillis,
                    bodyText = effectiveBody,
                    nowEpochMillis = nowEpochMillis,
                    recurrenceRule = recurrenceRule,
                    updateRecurrenceRule = updateRecurrenceRule,
                    recurrenceEndEpochMillis = recurrenceEndEpochMillis,
                    recurrenceMaxOccurrences = recurrenceMaxOccurrences,
                    updateRecurrenceEndRules = updateRecurrenceEndRules,
                    askBeforeSending = askBeforeSending,
                    updateAskBeforeSending = updateAskBeforeSending,
                )
        }

    fun onSendScheduledMessageNow(
        scheduleUuid: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        runScheduledMessageAction(
            successMessageRes = R.string.inbox_inline_scheduled_sent_now,
            successFallbackMessage = "Sending scheduled message now.",
        ) { dispatcher ->
            dispatcher.confirmScheduledMessage(
                scheduleUuid = scheduleUuid,
                nowEpochMillis = nowEpochMillis,
            )
        }
    }

    fun onCancelScheduledMessage(
        scheduleUuid: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        runScheduledMessageAction(
            successMessageRes = R.string.inbox_inline_scheduled_canceled,
            successFallbackMessage = "Scheduled message canceled.",
        ) { dispatcher ->
            dispatcher.cancelScheduledMessage(
                scheduleUuid = scheduleUuid,
                nowEpochMillis = nowEpochMillis,
            )
        }
    }

    private fun runScheduledMessageAction(
        @StringRes successMessageRes: Int,
        successFallbackMessage: String,
        action: suspend (ScheduledSmsRadioDispatcher) -> Boolean,
    ) {
        val dispatcher = scheduledSmsRadioDispatcher
        if (dispatcher == null) {
            _uiState.update {
                it.copy(
                    mmsStatusMessage =
                        resolveText(
                            R.string.inbox_schedule_unavailable,
                            "Message scheduling isn't available right now.",
                        ),
                )
            }
            return
        }
        viewModelScope.launch {
            val outcome =
                runCatching {
                    withContext(ioDispatcher) {
                        action(dispatcher)
                    }
                }
            outcome.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            if (outcome.getOrNull() == true) {
                _uiState.update {
                    it.copy(
                        actionFeedbackMessage =
                            resolveText(
                                successMessageRes,
                                successFallbackMessage,
                            ),
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        mmsStatusMessage =
                            resolveText(
                                R.string.inbox_inline_scheduled_action_failed,
                                "Couldn't update scheduled message. Please try again.",
                            ),
                    )
                }
            }
        }
    }

    @Suppress("LongMethod", "ComplexCondition", "CyclomaticComplexMethod")
    fun onConfirmScheduleReply(nowEpochMillis: Long = System.currentTimeMillis()) {
        val recipient = boundSenderAddress?.trim().orEmpty()
        val snapshot = _uiState.value
        val normalizedSubject = normalizeMmsSubjectForSend(currentActiveSubject(snapshot))
        val draft = currentActiveDraft(snapshot).trim()
        val resolvedRecipients =
            snapshot.groupParticipants
                .map { it.address.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { if (recipient.isNotEmpty()) listOf(recipient) else emptyList() }
        val hasContent = draft.isNotEmpty() || snapshot.pendingAttachments.isNotEmpty() || normalizedSubject != null
        if (resolvedRecipients.isEmpty() || !hasContent || snapshot.isSendingReply || !snapshot.isSmsRoleHeld) {
            return
        }
        val dispatcher = scheduledSmsRadioDispatcher
        if (dispatcher == null) {
            _selectedScheduleRecurrenceRule.value = null
            selectedScheduleRecurrenceEndEpochMillisState.value = null
            selectedScheduleRecurrenceMaxOccurrencesState.value = null
            scheduleAskBeforeSendingState.value = false
            _uiState.update {
                it.copy(
                    showScheduleSheet = false,
                    selectedScheduleRecurrenceRule = null,
                    selectedScheduleRecurrenceEndEpochMillis = null,
                    selectedScheduleRecurrenceMaxOccurrences = null,
                    scheduleAskBeforeSending = false,
                    mmsStatusMessage =
                        resolveText(
                            R.string.inbox_schedule_unavailable,
                            "Message scheduling isn't available right now.",
                        ),
                )
            }
            return
        }
        val targetEpochMillis =
            ScheduleSendPresetResolver
                .resolvePreset(
                    preset = snapshot.selectedSchedulePreset,
                    nowEpochMillis = nowEpochMillis,
                    customEpochMillis = snapshot.customScheduledEpochMillis,
                ).epochMillis
        if (!ScheduleSendTimeCalculator.isFutureTimestamp(targetEpochMillis, nowEpochMillis)) {
            _uiState.update {
                it.copy(
                    scheduleValidationError =
                        resolveText(R.string.inbox_schedule_future_time_error, "Choose a future date and time"),
                )
            }
            return
        }
        val effectiveSubId =
            snapshot.selectedSubscriptionId
                .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0 }
        val simLabel = snapshot.selectedSim?.chipLabel
        val conversationId = boundThreadId.coerceAtLeast(0L)
        val isMmsSchedule =
            snapshot.isGroupMmsThread ||
                resolvedRecipients.size > 1 ||
                snapshot.pendingAttachments.isNotEmpty() ||
                normalizedSubject != null ||
                isLongSmsAutoMmsReply(snapshot, draft, normalizedSubject)

        _uiState.update {
            it.copy(
                isSendingReply = true,
                showScheduleSheet = false,
                scheduleValidationError = null,
            )
        }
        val effectiveScheduledBody =
            resolveOutboundReplyBody(
                snapshot = snapshot,
                draft = draft,
                isMms = isMmsSchedule,
            )
        val recipientDisplayName =
            if (resolvedRecipients.size > 1) {
                snapshot.groupParticipants
                    .map { participant -> participant.displayName?.takeIf { it.isNotBlank() } ?: participant.address }
                    .joinToString(", ")
                    .ifBlank { resolvedRecipients.joinToString(", ") }
            } else {
                resolvedRecipients.first()
            }
        val selectedRecurrenceRule = _selectedScheduleRecurrenceRule.value
        val selectedRecurrenceEndEpochMillis =
            if (selectedRecurrenceRule == null) null else selectedScheduleRecurrenceEndEpochMillisState.value
        val selectedRecurrenceMaxOccurrences =
            if (selectedRecurrenceRule == null) null else selectedScheduleRecurrenceMaxOccurrencesState.value
        val askBeforeSending = scheduleAskBeforeSendingState.value
        val attachmentsToStage = snapshot.pendingAttachments
        viewModelScope.launch {
            val outcome =
                runCatching {
                    withContext(ioDispatcher) {
                        if (isMmsSchedule) {
                            dispatcher.scheduleMmsMessage(
                                conversationId = conversationId,
                                recipientAddresses = resolvedRecipients,
                                recipientDisplayName = recipientDisplayName,
                                bodyText = effectiveScheduledBody,
                                mmsSubject = normalizedSubject,
                                attachments = attachmentsToStage,
                                attachmentUriLoader = mmsAttachmentUriLoader,
                                subId = effectiveSubId,
                                simLabel = simLabel,
                                scheduledForEpochMillis = targetEpochMillis,
                                nowEpochMillis = nowEpochMillis,
                                recurrenceRule = selectedRecurrenceRule,
                                recurrenceEndEpochMillis = selectedRecurrenceEndEpochMillis,
                                recurrenceMaxOccurrences = selectedRecurrenceMaxOccurrences,
                                askBeforeSending = askBeforeSending,
                            )
                        } else {
                            dispatcher.scheduleMessage(
                                conversationId = conversationId,
                                recipientAddress = resolvedRecipients.first(),
                                recipientDisplayName = recipientDisplayName,
                                bodyText = effectiveScheduledBody,
                                subId = effectiveSubId,
                                simLabel = simLabel,
                                scheduledForEpochMillis = targetEpochMillis,
                                nowEpochMillis = nowEpochMillis,
                                recurrenceRule = selectedRecurrenceRule,
                                recurrenceEndEpochMillis = selectedRecurrenceEndEpochMillis,
                                recurrenceMaxOccurrences = selectedRecurrenceMaxOccurrences,
                                askBeforeSending = askBeforeSending,
                            )
                        }
                    }
                }
            outcome.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            if (outcome.isSuccess) {
                val resolvedTid =
                    if (conversationId > 0L) {
                        conversationId
                    } else {
                        resolveBoundOrLookupThreadId(resolvedRecipients.first())
                    }
                clearPersistedDraft(
                    threadId = resolvedTid,
                    address = recipient.ifBlank { resolvedRecipients.first() },
                )
                _selectedScheduleRecurrenceRule.value = null
                selectedScheduleRecurrenceEndEpochMillisState.value = null
                selectedScheduleRecurrenceMaxOccurrencesState.value = null
                scheduleAskBeforeSendingState.value = false
                val formatted = ScheduleSendTimeCalculator.formatDateTime(targetEpochMillis)
                _replyDraftState.value = ConversationReplyDraftState()
                _uiState.update {
                    it.copy(
                        isSendingReply = false,
                        replyDraft = "",
                        replySubject = "",
                        activeQuotedReply = null,
                        pendingAttachments = emptyList(),
                        mmsBudget = null,
                        isSubjectFieldVisible = false,
                        subjectRemovalUndoEvent = null,
                        isDraftSaved = false,
                        selectedScheduleRecurrenceRule = null,
                        selectedScheduleRecurrenceEndEpochMillis = null,
                        selectedScheduleRecurrenceMaxOccurrences = null,
                        scheduleAskBeforeSending = false,
                        scheduleConfirmationMessage =
                            if (isMmsSchedule) {
                                resolveText(
                                    R.string.inbox_schedule_mms_confirmed_format,
                                    "Scheduled MMS for $formatted.",
                                    formatted,
                                )
                            } else {
                                resolveText(
                                    R.string.inbox_schedule_confirmed_format,
                                    "Scheduled SMS for $formatted.",
                                    formatted,
                                )
                            },
                    )
                }
            } else {
                val stagingError =
                    (outcome.exceptionOrNull() as? ScheduledMmsAttachmentStagingException)?.userMessage
                _uiState.update {
                    it.copy(
                        isSendingReply = false,
                        mmsStatusMessage =
                            stagingError
                                ?: resolveText(
                                    R.string.inbox_schedule_failed,
                                    "Couldn't schedule this message. Please try again.",
                                ),
                    )
                }
            }
        }
    }

    fun onDismissScheduleConfirmation() {
        _uiState.update { it.copy(scheduleConfirmationMessage = null) }
    }

    fun onAddAttachment(uri: Uri) {
        onAddAttachments(listOf(uri))
    }

    fun openStagedAttachmentInputStream(rawUri: String): InputStream? = draftMmsAttachmentStore?.openInputStream(rawUri)

    suspend fun loadForwardRecentChats(isPrivateVaultLocked: Boolean): List<ForwardRecentChatItem> =
        RecentForwardChatsResolver.loadRecentChats(
            boundedMessageQueryDao = boundedMessageQueryDao,
            vaultMembershipResolver = vaultTrashDao?.let { VaultMembershipResolver(it, appMetadataDao) },
            isPrivateVaultLocked = isPrivateVaultLocked,
            telephonyThreadRepository = telephonyThreadRepository,
            activeSimProvider = activeSimProvider,
            contactsResolver = contactsResolver,
            ioDispatcher = ioDispatcher,
        )

    suspend fun searchForwardContacts(
        query: String,
        existingChats: List<ForwardRecentChatItem>,
        isPrivateVaultLocked: Boolean = true,
    ): List<ForwardRecentChatItem> =
        RecentForwardChatsResolver.searchAdditionalContacts(
            query = query,
            existingChats = existingChats,
            contactsResolver = contactsResolver,
            vaultMembershipResolver = vaultTrashDao?.let { VaultMembershipResolver(it, appMetadataDao) },
            isPrivateVaultLocked = isPrivateVaultLocked,
            ioDispatcher = ioDispatcher,
        )

    fun openForwardSession(payload: PendingForwardPayload) {
        forwardSessionGeneration.incrementAndGet()
        forwardSendDelayCoordinator.cancel()
        forwardDispatchJob?.cancel()
        forwardDispatchJob = null
        val snapshot = _uiState.value
        val next =
            ConversationForwardSessionState(
                payload = payload,
                isSourceVaultOwnedThread = snapshot.isVaultOwnedThread,
                availableSims = snapshot.availableSims,
            )
        updateForwardSessionState { next }
    }

    fun updateForwardSearchQuery(query: String) {
        updateForwardSessionState { current ->
            current?.copy(searchQuery = query)
        }
    }

    fun toggleForwardChatSelection(
        chat: ForwardRecentChatItem,
        maxSelectionCount: Int = MAX_MULTI_FORWARD_CHATS,
    ) {
        val effectiveCap = maxSelectionCount.coerceAtLeast(1)
        val key = forwardSelectionKey(chat)
        updateForwardSessionState { current ->
            if (current == null || current.phase != ForwardSheetPhase.PICKING) return@updateForwardSessionState current
            val existingIndex = current.selectedChats.indexOfFirst { forwardSelectionKey(it) == key }
            val updated =
                if (existingIndex >= 0) {
                    current.selectedChats.filterIndexed { index, _ -> index != existingIndex }
                } else if (current.selectedChats.size < effectiveCap) {
                    current.selectedChats + chat
                } else {
                    current.selectedChats
                }
            current.copy(selectedChats = updated)
        }
    }

    fun removeForwardSelectedChat(chat: ForwardRecentChatItem) {
        val key = forwardSelectionKey(chat)
        updateForwardSessionState { current ->
            if (current == null || current.phase != ForwardSheetPhase.PICKING) return@updateForwardSessionState current
            current.copy(
                selectedChats = current.selectedChats.filterNot { forwardSelectionKey(it) == key },
            )
        }
    }

    fun requestStartForward(
        isPrivateVaultLockedProvider: () -> Boolean = { true },
        onCompleted: ((ForwardFanOutResult) -> Unit)? = null,
    ) {
        val session = _forwardSessionState.value ?: return
        if (session.phase != ForwardSheetPhase.PICKING || isForwardDispatchActive()) return
        if (session.selectedChats.isEmpty()) return
        if (session.payload.body.isBlank() && session.payload.attachmentUris.isEmpty()) return
        advanceForwardPreSendGuards(
            session = session,
            isPrivateVaultLockedProvider = isPrivateVaultLockedProvider,
            onCompleted = onCompleted,
        )
    }

    fun confirmForwardVaultBoundary(
        isPrivateVaultLockedProvider: () -> Boolean = { true },
        onCompleted: ((ForwardFanOutResult) -> Unit)? = null,
    ) {
        val session = _forwardSessionState.value ?: return
        if (session.phase != ForwardSheetPhase.VAULT_BOUNDARY_CONFIRM || isForwardDispatchActive()) return
        val confirmed = session.copy(vaultBoundaryConfirmed = true)
        updateForwardSessionState { confirmed }
        advanceForwardPreSendGuards(
            session = confirmed,
            isPrivateVaultLockedProvider = isPrivateVaultLockedProvider,
            onCompleted = onCompleted,
        )
    }

    fun selectForwardSim(
        subscriptionId: Int,
        isPrivateVaultLockedProvider: () -> Boolean = { true },
        onCompleted: ((ForwardFanOutResult) -> Unit)? = null,
    ) {
        val session = _forwardSessionState.value ?: return
        if (session.phase != ForwardSheetPhase.SIM_SELECTION || isForwardDispatchActive()) return
        val updated = session.copy(selectedSubscriptionId = subscriptionId)
        updateForwardSessionState { updated }
        advanceForwardPreSendGuards(
            session = updated,
            isPrivateVaultLockedProvider = isPrivateVaultLockedProvider,
            onCompleted = onCompleted,
        )
    }

    fun cancelForwardGuardStep() {
        val session = _forwardSessionState.value ?: return
        if (session.isDispatching || forwardDispatchJob?.isActive == true) return
        forwardSendDelayCoordinator.cancel()
        updateForwardSessionState { current ->
            current?.copy(
                phase = ForwardSheetPhase.PICKING,
                countdown = null,
                selectedSubscriptionId = null,
            )
        }
    }

    fun cancelForwardCountdownOnVaultLock() {
        val session = _forwardSessionState.value
        if (session?.phase != ForwardSheetPhase.COUNTDOWN && !forwardSendDelayCoordinator.hasPending) return
        forwardSendDelayCoordinator.cancel()
        updateForwardSessionState { current ->
            if (current?.phase == ForwardSheetPhase.COUNTDOWN) {
                current.copy(
                    phase = ForwardSheetPhase.PICKING,
                    countdown = null,
                )
            } else {
                current
            }
        }
    }

    fun sendForwardNow() {
        val session = _forwardSessionState.value ?: return
        if (session.phase != ForwardSheetPhase.COUNTDOWN || isForwardDispatchActive()) return
        forwardSendDelayCoordinator.sendNow()
    }

    fun retryFailedForwardTargets(
        isPrivateVaultLockedProvider: () -> Boolean = { true },
        onCompleted: ((ForwardFanOutResult) -> Unit)? = null,
    ) {
        val session = _forwardSessionState.value ?: return
        if (session.phase != ForwardSheetPhase.PARTIAL_FAILURE || isForwardDispatchActive()) return
        val retryTargets = session.failedTargets.map { it.target }
        if (retryTargets.isEmpty()) return
        val resolvedSubId = resolveForwardSubscriptionId(session)
        launchForwardFanOutDispatch(
            PendingForwardDispatchRequest(
                targets = retryTargets,
                body = session.payload.body,
                attachmentUris = session.payload.attachmentUris,
                subId = resolvedSubId,
                isPrivateVaultLockedProvider = isPrivateVaultLockedProvider,
                isRetry = true,
                sessionGeneration = forwardSessionGeneration.get(),
                onCompleted = onCompleted,
            ),
        )
    }

    fun requestDismissForwardSession(force: Boolean = false) {
        val current = _forwardSessionState.value ?: return
        if (current.isDispatching && !force) {
            updateForwardSessionState { state -> state?.copy(showInFlightDismissWarning = true) }
            return
        }
        forwardSessionGeneration.incrementAndGet()
        forwardSendDelayCoordinator.cancel()
        forwardDispatchJob?.cancel()
        forwardDispatchJob = null
        updateForwardSessionState { null }
    }

    fun dismissForwardInFlightWarning() {
        updateForwardSessionState { current ->
            current?.copy(showInFlightDismissWarning = false)
        }
    }

    private fun isForwardDispatchActive(): Boolean =
        forwardDispatchJob?.isActive == true || _forwardSessionState.value?.isDispatching == true

    private fun syncRefreshedSimsIntoForwardSession(sims: List<ActiveSimSlot>) {
        if (_forwardSessionState.value == null) return
        updateForwardSessionState { current ->
            if (current == null) {
                null
            } else if (current.phase == ForwardSheetPhase.SIM_SELECTION && sims.size < 2) {
                current.copy(
                    availableSims = sims,
                    phase = ForwardSheetPhase.PICKING,
                    selectedSubscriptionId = null,
                )
            } else {
                current.copy(availableSims = sims)
            }
        }
    }

    private fun advanceForwardPreSendGuards(
        session: ConversationForwardSessionState,
        isPrivateVaultLockedProvider: () -> Boolean,
        onCompleted: ((ForwardFanOutResult) -> Unit)?,
    ) {
        val snapshot = _uiState.value
        if (smsRoleController?.isSmsRoleHeld() == false) {
            _uiState.update {
                it.copy(
                    isSmsRoleHeld = false,
                    mmsStatusMessage = resolveMmsErrorMessage(MmsErrorMapper.defaultSmsRoleRequired()),
                )
            }
            return
        }
        val isVaultSource = session.isSourceVaultOwnedThread || snapshot.isVaultOwnedThread
        if (isVaultSource && !session.vaultBoundaryConfirmed) {
            updateForwardSessionState { current ->
                current?.copy(
                    isSourceVaultOwnedThread = true,
                    phase = ForwardSheetPhase.VAULT_BOUNDARY_CONFIRM,
                )
            }
            return
        }
        val sims = snapshot.availableSims.ifEmpty { session.availableSims }
        val needsSimPrompt =
            snapshot.askSimEveryTimeEnabled &&
                sims.size >= 2 &&
                session.selectedSubscriptionId == null
        if (needsSimPrompt) {
            updateForwardSessionState { current ->
                current?.copy(
                    availableSims = sims,
                    phase = ForwardSheetPhase.SIM_SELECTION,
                )
            }
            return
        }
        val resolvedSubId = resolveForwardSubscriptionId(session)
        val request =
            PendingForwardDispatchRequest(
                targets = session.selectedChats,
                body = session.payload.body,
                attachmentUris = session.payload.attachmentUris,
                subId = resolvedSubId,
                isPrivateVaultLockedProvider = isPrivateVaultLockedProvider,
                isRetry = false,
                sessionGeneration = forwardSessionGeneration.get(),
                onCompleted = onCompleted,
            )
        val delaySeconds = snapshot.smsSendDelaySeconds
        if (delaySeconds > 0) {
            val effectiveDelaySeconds =
                resolveAccessibleSmsSendDelaySeconds(
                    baseDelaySeconds = delaySeconds,
                    recommendedTimeoutMillis = resolveRecommendedSendDelayMillis(delaySeconds),
                ).coerceAtLeast(1)
            forwardSendDelayCoordinator.start(payload = request, delaySeconds = effectiveDelaySeconds)
            return
        }
        launchForwardFanOutDispatch(request)
    }

    private fun resolveForwardSubscriptionId(session: ConversationForwardSessionState): Int =
        session.selectedSubscriptionId
            ?.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
            ?: _uiState.value.selectedSubscriptionId
                .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
            ?: activeSimProvider.getDefaultSmsSubscriptionId()

    private fun onForwardCountdownEntryChanged(entry: PendingSendDelayEntry<PendingForwardDispatchRequest>?) {
        if (entry == null || entry.payload.sessionGeneration != forwardSessionGeneration.get()) return
        updateForwardSessionState { current ->
            current?.copy(
                phase = ForwardSheetPhase.COUNTDOWN,
                countdown =
                    ForwardCountdownUiState(
                        remainingSeconds = entry.state.remainingSeconds,
                        totalSeconds = entry.state.totalSeconds,
                        targetCount = entry.payload.targets.size,
                    ),
            )
        }
    }

    private fun launchForwardFanOutDispatch(request: PendingForwardDispatchRequest) {
        if (isForwardDispatchActive() || request.sessionGeneration != forwardSessionGeneration.get()) return
        if (smsRoleController?.isSmsRoleHeld() == false) {
            _uiState.update {
                it.copy(
                    isSmsRoleHeld = false,
                    mmsStatusMessage = resolveMmsErrorMessage(MmsErrorMapper.defaultSmsRoleRequired()),
                )
            }
            updateForwardSessionState { current ->
                current?.copy(phase = ForwardSheetPhase.PICKING, countdown = null)
            }
            return
        }
        val expectedGeneration = request.sessionGeneration
        val (priorSentCount, originalTotal) = prepareForwardDispatchSession(request)
        lateinit var launchedJob: Job
        launchedJob =
            viewModelScope.launch {
                try {
                    val result = executeForwardFanOutDispatch(request, expectedGeneration)
                    if (forwardSessionGeneration.get() != expectedGeneration) return@launch
                    handleForwardSessionDispatchResult(
                        request = request,
                        result = result,
                        priorSentCount = priorSentCount,
                        originalTotal = originalTotal,
                    )
                } finally {
                    if (forwardDispatchJob === launchedJob) {
                        forwardDispatchJob = null
                    }
                }
            }
        if (launchedJob.isActive) {
            forwardDispatchJob = launchedJob
        }
    }

    private suspend fun executeForwardFanOutDispatch(
        request: PendingForwardDispatchRequest,
        expectedGeneration: Long,
    ): ForwardFanOutResult =
        ConversationForwardFanOutDispatcher.dispatch(
            targets = request.targets,
            body = request.body,
            attachmentUris = request.attachmentUris,
            subId = request.subId,
            isPrivateVaultLocked = request.isPrivateVaultLockedProvider(),
            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
            mmsTransportCoordinator = mmsTransportCoordinator,
            mmsAttachmentUriLoader = mmsAttachmentUriLoader,
            isGroupMmsCarrierSupported = { effectiveSubId ->
                withContext(ioDispatcher) {
                    effectiveSendModeCoordinator.resolveCarrierConfig(effectiveSubId).groupMmsEnabled
                }
            },
            vaultMembershipResolver = vaultTrashDao?.let { VaultMembershipResolver(it, appMetadataDao) },
            ioDispatcher = ioDispatcher,
            onProgress = { progress ->
                if (forwardSessionGeneration.get() == expectedGeneration) {
                    applyForwardDispatchProgress(progress)
                }
            },
        )

    private fun prepareForwardDispatchSession(request: PendingForwardDispatchRequest): Pair<Int, Int> {
        val priorSentCount = if (request.isRetry) _forwardSessionState.value?.sentCount ?: 0 else 0
        val originalTotal =
            if (request.isRetry) {
                (_forwardSessionState.value?.totalTargetCount ?: 0).coerceAtLeast(priorSentCount + request.targets.size)
            } else {
                request.targets.size
            }
        updateForwardSessionState { current ->
            current?.copy(
                phase = ForwardSheetPhase.DISPATCHING,
                countdown = null,
                progress = ForwardProgressUiState(completedCount = 0, totalCount = request.targets.size),
                sentCount = priorSentCount,
                totalTargetCount = originalTotal,
                abortedFailureReason = null,
                abortedErrorMessage = null,
                showInFlightDismissWarning = false,
            )
        }
        return priorSentCount to originalTotal
    }

    private fun applyForwardDispatchProgress(progress: ForwardFanOutProgress) {
        updateForwardSessionState { current ->
            if (current == null || !current.isDispatching) {
                current
            } else {
                current.copy(
                    progress =
                        ForwardProgressUiState(
                            completedCount = progress.completedCount,
                            totalCount = progress.totalCount,
                            sentCount = progress.sentCount,
                            failedCount = progress.failedCount,
                        ),
                )
            }
        }
    }

    private suspend fun handleForwardSessionDispatchResult(
        request: PendingForwardDispatchRequest,
        result: ForwardFanOutResult,
        priorSentCount: Int,
        originalTotal: Int,
    ) {
        val cumulativeSent = priorSentCount + result.sentCount
        if (result.failedCount == 0 && result.abortedFailureReason == null) {
            updateForwardSessionState { null }
            val bannerResult =
                result.copy(
                    totalCount = originalTotal,
                    sentCount = cumulativeSent,
                )
            val feedbackMessage = formatForwardFanOutFeedback(bannerResult)
            if (feedbackMessage != null) {
                _uiState.update { it.copy(actionFeedbackMessage = feedbackMessage) }
            }
        } else {
            val localizedAborted =
                result.abortedFailureReason?.let { resolveForwardFailureReasonMessage(appContext, it) }
            val failureItems =
                result.failedTargets.map { failure ->
                    ForwardFailedTargetUiItem(
                        target = failure.target,
                        reason = failure.reason,
                        localizedReason = resolveForwardFailureReasonMessage(appContext, failure.reason),
                    )
                }
            updateForwardSessionState { current ->
                current?.copy(
                    phase = ForwardSheetPhase.PARTIAL_FAILURE,
                    progress = null,
                    sentCount = cumulativeSent,
                    totalTargetCount = originalTotal,
                    abortedFailureReason = result.abortedFailureReason,
                    abortedErrorMessage = localizedAborted,
                    failedTargets = failureItems,
                    showInFlightDismissWarning = false,
                )
            }
        }
        val currentThreadId = boundThreadId
        val currentSender = boundSenderAddress?.trim().orEmpty()
        val touchedCurrentThread =
            request.targets.any { target ->
                (currentThreadId > 0L && target.threadId == currentThreadId) ||
                    (currentSender.isNotEmpty() && target.recipientAddresses.any { it.equals(currentSender, ignoreCase = true) })
            }
        if (touchedCurrentThread && currentSender.isNotEmpty()) {
            refreshThreadFromTelephony(currentSender, currentThreadId)
        }
        backgroundInboxSorter?.refreshInboxIfAuthorized()
        request.onCompleted?.invoke(result)
    }

    private fun updateForwardSessionState(transform: (ConversationForwardSessionState?) -> ConversationForwardSessionState?) {
        var nextState: ConversationForwardSessionState? = null
        _forwardSessionState.update { current ->
            transform(current).also { nextState = it }
        }
        val persistable = if (_uiState.value.isVaultOwnedThread) null else nextState
        ForwardSessionSavedStateCodec.save(savedStateHandle, persistable)
    }

    fun forwardPayloadToChats(
        targets: List<ForwardRecentChatItem>,
        body: String,
        attachmentUris: List<String>,
        isPrivateVaultLocked: Boolean = true,
        onCompleted: ((ForwardFanOutResult) -> Unit)? = null,
    ) {
        if (targets.isEmpty() || (body.isBlank() && attachmentUris.isEmpty())) return
        if (smsRoleController?.isSmsRoleHeld() == false) {
            _uiState.update {
                it.copy(
                    isSmsRoleHeld = false,
                    mmsStatusMessage = resolveMmsErrorMessage(MmsErrorMapper.defaultSmsRoleRequired()),
                )
            }
            return
        }
        val subId =
            _uiState.value.selectedSubscriptionId
                .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
                ?: activeSimProvider.getDefaultSmsSubscriptionId()
        viewModelScope.launch {
            val result =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = targets,
                    body = body,
                    attachmentUris = attachmentUris,
                    subId = subId,
                    isPrivateVaultLocked = isPrivateVaultLocked,
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    mmsTransportCoordinator = mmsTransportCoordinator,
                    mmsAttachmentUriLoader = mmsAttachmentUriLoader,
                    isGroupMmsCarrierSupported = { effectiveSubId ->
                        withContext(ioDispatcher) {
                            effectiveSendModeCoordinator.resolveCarrierConfig(effectiveSubId).groupMmsEnabled
                        }
                    },
                    vaultMembershipResolver = vaultTrashDao?.let { VaultMembershipResolver(it, appMetadataDao) },
                    ioDispatcher = ioDispatcher,
                )
            val feedbackMessage = formatForwardFanOutFeedback(result)
            if (feedbackMessage != null) {
                _uiState.update { it.copy(actionFeedbackMessage = feedbackMessage) }
            }
            val currentThreadId = boundThreadId
            val currentSender = boundSenderAddress?.trim().orEmpty()
            val touchedCurrentThread =
                targets.any { target ->
                    (currentThreadId > 0L && target.threadId == currentThreadId) ||
                        (currentSender.isNotEmpty() && target.recipientAddresses.any { it.equals(currentSender, ignoreCase = true) })
                }
            if (touchedCurrentThread && currentSender.isNotEmpty()) {
                refreshThreadFromTelephony(currentSender, currentThreadId)
            }
            backgroundInboxSorter?.refreshInboxIfAuthorized()
            onCompleted?.invoke(result)
        }
    }

    private fun formatForwardFanOutFeedback(result: ForwardFanOutResult): String? {
        if (result.totalCount <= 0) return null
        result.abortedFailureReason?.let { reason ->
            return resolveForwardFailureReasonMessage(appContext, reason)
        }
        return when {
            result.failedCount == 0 ->
                appContext?.resources?.getQuantityString(
                    R.plurals.inbox_forward_summary_all_sent,
                    result.totalCount,
                    result.sentCount,
                    result.totalCount,
                ) ?: "Forwarded to ${result.sentCount} of ${result.totalCount} chats"
            result.sentCount > 0 ->
                appContext?.getString(
                    R.string.inbox_forward_summary_partial,
                    result.sentCount,
                    result.failedCount,
                ) ?: "${result.sentCount} sent, ${result.failedCount} failed"
            else ->
                appContext?.resources?.getQuantityString(
                    R.plurals.inbox_forward_summary_all_failed,
                    result.failedCount,
                    result.failedCount,
                ) ?: "Failed to forward to ${result.failedCount} chats"
        }
    }

    fun onAddAttachments(uris: List<Uri>) {
        val distinctUris = uris.distinctBy { it.toString() }
        if (distinctUris.isEmpty()) return
        val loader = mmsAttachmentUriLoader
        val expectedGeneration = bindGeneration.get()
        val address = boundSenderAddress?.trim().orEmpty()
        val threadId = boundThreadId
        viewModelScope.launch {
            val inspected =
                withContext(ioDispatcher) {
                    distinctUris.map { uri -> stageOrInspectDraftAttachment(uri, loader) }
                }
            if (bindGeneration.get() != expectedGeneration) {
                withContext(ioDispatcher) { draftMmsAttachmentStore?.deleteStagedAttachments(inspected) }
                return@launch
            }
            var shouldRecalculate = false
            var persistedAttachments: List<DraftMmsAttachment>? = null
            val skippedStaged = ArrayList<DraftMmsAttachment>()
            _uiState.update { current ->
                var attachments = current.pendingAttachments
                var changed = false
                for (attachment in inspected) {
                    val transition = appendDraftAttachmentIfAbsent(attachments, attachment)
                    if (transition.changed) {
                        attachments = transition.attachments
                        changed = true
                        if (transition.shouldRecalculateBudget) shouldRecalculate = true
                    } else if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(attachment.uri)) {
                        skippedStaged += attachment
                    }
                }
                if (!changed) {
                    current
                } else {
                    persistedAttachments = attachments
                    current.copy(pendingAttachments = attachments, mmsStatusMessage = null)
                }
            }
            if (skippedStaged.isNotEmpty()) {
                withContext(ioDispatcher) { draftMmsAttachmentStore?.deleteStagedAttachments(skippedStaged) }
            }
            if (shouldRecalculate) recalculateMmsBudget()
            persistedAttachments?.let { schedulePersistReplyAttachmentsDraft(threadId, address, it) }
        }
    }

    private fun stageOrInspectDraftAttachment(
        uri: Uri,
        loader: MmsAttachmentUriLoader?,
    ): DraftMmsAttachment {
        val inspected = inspectDraftAttachmentWithFallback(uri, loader)
        val store = draftMmsAttachmentStore
        if (store != null && loader != null && !MmsDraftAttachmentCodec.isStagedDraftTokenUri(inspected.uri)) {
            val staged = store.stageFromLoader(uri, loader)
            if (staged != null) return staged
            appContext?.contentResolver?.let { resolver ->
                takeBestEffortPersistableReadGrants(resolver, listOf(uri))
            }
        }
        return inspected
    }

    fun onRemoveAttachment(uriString: String) {
        val address = boundSenderAddress?.trim().orEmpty()
        val threadId = boundThreadId
        var shouldRecalculate = false
        var changed = false
        var remainingAttachments: List<DraftMmsAttachment> = emptyList()
        _uiState.update { current ->
            val transition = removeDraftAttachmentByUri(current.pendingAttachments, uriString)
            shouldRecalculate = transition.shouldRecalculateBudget
            changed = transition.changed
            remainingAttachments = transition.attachments
            current.copy(
                pendingAttachments = transition.attachments,
                mmsBudget = if (transition.attachments.isEmpty()) null else current.mmsBudget,
                mmsStatusMessage = null,
            )
        }
        if (shouldRecalculate) {
            recalculateMmsBudget()
        }
        if (changed) {
            if (draftMmsAttachmentStore != null && MmsDraftAttachmentCodec.isStagedDraftTokenUri(uriString)) {
                viewModelScope.launch(ioDispatcher) {
                    draftMmsAttachmentStore.deleteStagedAttachment(uriString)
                }
            }
            schedulePersistReplyAttachmentsDraft(
                threadId = threadId,
                address = address,
                attachments = remainingAttachments,
            )
        }
    }

    suspend fun editStagedPhotoAttachment(
        oldUri: String,
        transform: StagedPhotoTransform,
    ): Boolean {
        val currentSnapshot = _uiState.value
        if (currentSnapshot.isSendingReply || currentSnapshot.pendingDelayedSend != null) return false
        val store = draftMmsAttachmentStore ?: return false
        val expectedGeneration = bindGeneration.get()
        val threadId = boundThreadId
        val address = boundSenderAddress?.trim().orEmpty()
        val staged =
            transformAndRestageStagedPhoto(
                sourceUri = oldUri,
                transform = transform,
                draftMmsAttachmentStore = store,
                attachmentUriLoader = mmsAttachmentUriLoader,
            ) ?: return false

        if (bindGeneration.get() != expectedGeneration) {
            withContext(ioDispatcher) { store.deleteStagedAttachment(staged.uri) }
            return false
        }
        return commitEditedStagedAttachment(
            store = store,
            oldUri = oldUri,
            staged = staged,
            threadId = threadId,
            address = address,
        )
    }

    private suspend fun commitEditedStagedAttachment(
        store: DraftMmsAttachmentStore,
        oldUri: String,
        staged: DraftMmsAttachment,
        threadId: Long,
        address: String,
    ): Boolean {
        var changed = false
        var updatedAttachments: List<DraftMmsAttachment> = emptyList()
        _uiState.update { current ->
            if (current.isSendingReply || current.pendingDelayedSend != null) return@update current
            val transition = replaceDraftAttachmentByUri(current.pendingAttachments, oldUri, staged)
            changed = transition.changed
            updatedAttachments = transition.attachments
            if (!transition.changed) current else current.copy(pendingAttachments = transition.attachments, mmsStatusMessage = null)
        }
        if (!changed) {
            withContext(ioDispatcher) { store.deleteStagedAttachment(staged.uri) }
            return false
        }
        if (shouldDeleteSupersededStagedAttachment(oldUri, updatedAttachments)) {
            viewModelScope.launch(ioDispatcher) { store.deleteStagedAttachment(oldUri) }
        }
        recalculateMmsBudget()
        schedulePersistReplyAttachmentsDraft(
            threadId = threadId,
            address = address,
            attachments = updatedAttachments,
        )
        return true
    }

    fun onDismissMmsStatus() {
        _uiState.update { it.copy(mmsStatusMessage = null, canRetryReplySend = false) }
    }

    fun onReportMmsStatus(message: String) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return
        _uiState.update { it.copy(mmsStatusMessage = trimmed) }
    }

    fun onSelectSim(subscriptionId: Int) {
        manualSelectedSubscriptionId = subscriptionId
        persistedThreadSubscriptionId = subscriptionId.takeIf { it >= 0 }
        _uiState.update { current ->
            val simState = current.toDualSimSelectionState().selectSim(subscriptionId)
            current.copy(selectedSubscriptionId = simState.selectedSubscriptionId)
        }
        recalculateMmsBudget()
        val effectiveSubId = OutgoingSendModeCoordinator.normalizeSubscriptionId(subscriptionId)
        val expectedGeneration = bindGeneration.get()
        simCarrierConfigJob?.cancel()
        simCarrierConfigJob =
            viewModelScope.launch {
                val carrierConfig =
                    withContext(ioDispatcher) {
                        effectiveSendModeCoordinator.resolveCarrierConfig(effectiveSubId)
                    }
                if (bindGeneration.get() != expectedGeneration) return@launch
                val groupUnsupportedError = MmsErrorMapper.groupMmsUnsupported()
                val resolvedGroupUnsupportedMessage = resolveMmsErrorMessage(groupUnsupportedError)
                _uiState.update { current ->
                    val currentSubId = OutgoingSendModeCoordinator.normalizeSubscriptionId(current.selectedSubscriptionId)
                    if (currentSubId != effectiveSubId) return@update current
                    val isGroup = current.isGroupMmsThread
                    val groupMmsSupported = !isGroup || carrierConfig.groupMmsEnabled
                    current.copy(
                        outgoingSendMode =
                            current.outgoingSendMode.copy(
                                subscriptionId = effectiveSubId,
                                carrierConfig = carrierConfig,
                            ),
                        isGroupMmsSupportedByCarrier = groupMmsSupported,
                        mmsStatusMessage =
                            when {
                                isGroup && !groupMmsSupported -> resolvedGroupUnsupportedMessage
                                current.mmsStatusMessage == resolvedGroupUnsupportedMessage ||
                                    current.mmsStatusMessage == groupUnsupportedError.userMessage -> null
                                else -> current.mmsStatusMessage
                            },
                    )
                }
            }
        if (subscriptionId >= 0) {
            val threadId = boundThreadId
            val address = boundSenderAddress?.trim().orEmpty()
            viewModelScope.launch {
                persistThreadSimSelection(
                    threadId = threadId,
                    address = address,
                    subscriptionId = subscriptionId,
                )
            }
        }
    }

    private fun recalculateMmsBudget() {
        recalculateDraftMmsBudget(
            scope = viewModelScope,
            ioDispatcher = ioDispatcher,
            uiState = _uiState,
            readPendingAttachments = { it.pendingAttachments },
            readTextBody = ::currentActiveDraft,
            readSubscriptionId = { it.selectedSubscriptionId },
            withMmsBudget = { state, budget -> state.copy(mmsBudget = budget) },
            carrierConfigResolver = mmsCarrierConfigResolver,
            attachmentUriLoader = mmsAttachmentUriLoader,
            attachmentPreparer = mmsAttachmentPreparer,
        )
    }

    fun onRequestSimPermissionRationale() {
        _uiState.update { current ->
            val simState = current.toDualSimSelectionState().requestPermissionRationale()
            current.copy(showSimPermissionRationale = simState.showSimPermissionRationale)
        }
    }

    fun dismissSimPermissionRationale() {
        _uiState.update { current ->
            val simState = current.toDualSimSelectionState().dismissPermissionRationale()
            current.copy(showSimPermissionRationale = simState.showSimPermissionRationale)
        }
    }

    fun onSimPermissionResult(granted: Boolean) {
        if (granted) {
            _uiState.update { current ->
                val simState = current.toDualSimSelectionState().dismissPermissionRationale()
                current.copy(showSimPermissionRationale = simState.showSimPermissionRationale)
            }
            refreshSimAndRoleState()
        } else {
            _uiState.update { current ->
                val simState =
                    current.toDualSimSelectionState().onPermissionResult(
                        granted = false,
                        availableSims = emptyList(),
                    )
                current.copy(
                    hasReadPhoneStatePermission = simState.hasReadPhoneStatePermission,
                    availableSims = simState.availableSims,
                    selectedSubscriptionId = simState.selectedSubscriptionId,
                    showSimPermissionRationale = simState.showSimPermissionRationale,
                )
            }
        }
    }

    fun openThreadSearch() {
        _uiState.update { current ->
            if (current.isThreadSearchOpen) {
                current
            } else {
                nextThreadSearchScanCursor = null
                nextIndexedThreadSearchScanCursor = null
                threadSearchMatchTimestampsById.clear()
                current.copy(
                    isThreadSearchOpen = true,
                    threadSearchQuery = "",
                    threadSearchMatchIds = emptyList(),
                    threadSearchResults = emptyList(),
                    activeThreadSearchMatchIndex = -1,
                    isThreadSearchTruncated = false,
                    isThreadSearchJumpCapped = false,
                    isThreadSearchListView = false,
                    threadSearchFilter = ThreadSearchFilterState(),
                )
            }
        }
    }

    fun closeThreadSearch() {
        inMemoryThreadSearchJob?.cancel()
        threadSearchJob?.cancel()
        searchJumpJob?.cancel()
        nextThreadSearchScanCursor = null
        nextIndexedThreadSearchScanCursor = null
        threadSearchMatchTimestampsById.clear()
        _uiState.update { current ->
            if (!current.isThreadSearchOpen && current.threadSearchQuery.isEmpty() && !current.isSearchingThreadHistory) {
                current
            } else {
                current.copy(
                    isThreadSearchOpen = false,
                    threadSearchQuery = "",
                    threadSearchMatchIds = emptyList(),
                    threadSearchResults = emptyList(),
                    activeThreadSearchMatchIndex = -1,
                    isSearchingThreadHistory = false,
                    isThreadSearchTruncated = false,
                    isThreadSearchJumpCapped = false,
                    isThreadSearchListView = false,
                    threadSearchFilter = ThreadSearchFilterState(),
                    highlightedMessageId = deepLinkHighlightedMessageId,
                )
            }
        }
    }

    fun toggleThreadSearchListView() {
        _uiState.update { current ->
            if (!current.isThreadSearchOpen) current else current.copy(isThreadSearchListView = !current.isThreadSearchListView)
        }
    }

    fun selectThreadSearchResult(messageId: String) {
        var resolvedTargetId: String? = null
        _uiState.update { current ->
            val targetIdx = current.threadSearchMatchIds.indexOf(messageId)
            if (targetIdx < 0) {
                current.copy(isThreadSearchListView = false)
            } else {
                resolvedTargetId = messageId
                val isLoaded =
                    hasLoadedRecordWithId(loadedThreadRecords, messageId) ||
                        current.messages.any { it.sms.messageId == messageId }
                current.copy(
                    activeThreadSearchMatchIndex = targetIdx,
                    isThreadSearchListView = false,
                    isThreadSearchJumpCapped = false,
                    highlightedMessageId = if (isLoaded) messageId else null,
                    highlightJumpNonce = current.highlightJumpNonce + 1,
                )
            }
        }
        val targetId = resolvedTargetId ?: return
        if (!_uiState.value.isVaultOwnedThread && !hasLoadedRecordWithId(loadedThreadRecords, targetId)) {
            ensureSearchMatchLoaded(targetMessageId = targetId, expectedGeneration = bindGeneration.get())
        }
    }

    fun onThreadSearchSenderFilterChange(filter: ThreadSearchSenderFilter) {
        val current = _uiState.value
        val nextFilter = current.threadSearchFilter.copy(senderFilter = filter)
        if (nextFilter == current.threadSearchFilter) return
        restartThreadSearch(query = current.threadSearchQuery, filter = nextFilter)
    }

    fun onThreadSearchDateRangePresetChange(preset: ThreadSearchDateRangePreset) {
        val current = _uiState.value
        val nextFilter =
            current.threadSearchFilter.copy(
                dateRangePreset = preset,
                customStartEpochMillis =
                    if (preset == ThreadSearchDateRangePreset.CUSTOM) {
                        current.threadSearchFilter.customStartEpochMillis
                    } else {
                        null
                    },
                customEndEpochMillis =
                    if (preset == ThreadSearchDateRangePreset.CUSTOM) {
                        current.threadSearchFilter.customEndEpochMillis
                    } else {
                        null
                    },
            )
        if (nextFilter == current.threadSearchFilter) return
        restartThreadSearch(query = current.threadSearchQuery, filter = nextFilter)
    }

    fun onApplyThreadSearchCustomDateRange(
        startEpochMillis: Long?,
        endEpochMillis: Long?,
    ) {
        val current = _uiState.value
        val nextFilter =
            if (startEpochMillis == null && endEpochMillis == null) {
                current.threadSearchFilter.copy(
                    dateRangePreset = ThreadSearchDateRangePreset.ANY,
                    customStartEpochMillis = null,
                    customEndEpochMillis = null,
                )
            } else {
                current.threadSearchFilter.copy(
                    dateRangePreset = ThreadSearchDateRangePreset.CUSTOM,
                    customStartEpochMillis = startEpochMillis,
                    customEndEpochMillis = endEpochMillis,
                )
            }
        restartThreadSearch(query = current.threadSearchQuery, filter = nextFilter)
    }

    fun clearThreadSearchFilters() {
        val current = _uiState.value
        if (!current.threadSearchFilter.hasActiveFilters) return
        restartThreadSearch(query = current.threadSearchQuery, filter = ThreadSearchFilterState())
    }

    fun onThreadSearchQueryChange(query: String) {
        restartThreadSearch(query = query, filter = _uiState.value.threadSearchFilter)
    }

    internal fun setVaultOwnedThreadForTest(isVaultOwned: Boolean) {
        _uiState.update { it.copy(isVaultOwnedThread = isVaultOwned) }
    }

    private fun restartThreadSearch(
        query: String,
        filter: ThreadSearchFilterState,
    ) {
        inMemoryThreadSearchJob?.cancel()
        threadSearchJob?.cancel()
        searchJumpJob?.cancel()
        nextThreadSearchScanCursor = null
        nextIndexedThreadSearchScanCursor = null
        threadSearchMatchTimestampsById.clear()
        val trimmed = query.trim()
        val filterBounds = filter.toQueryBounds()
        val isSearchActive = trimmed.isNotEmpty() || filter.hasActiveFilters
        val isVaultOwned = _uiState.value.isVaultOwnedThread
        val shouldSearchHistory =
            !isVaultOwned && isSearchActive && (boundedMessageQueryDao != null || hasMoreOlderMessages)

        if (!isSearchActive) {
            _uiState.update { current ->
                current.copy(
                    isThreadSearchOpen = true,
                    threadSearchQuery = query,
                    threadSearchMatchIds = emptyList(),
                    threadSearchResults = emptyList(),
                    activeThreadSearchMatchIndex = -1,
                    isSearchingThreadHistory = false,
                    isThreadSearchTruncated = false,
                    isThreadSearchJumpCapped = false,
                    threadSearchFilter = filter,
                    highlightedMessageId = deepLinkHighlightedMessageId,
                )
            }
            return
        }

        _uiState.update { current ->
            current.copy(
                isThreadSearchOpen = true,
                threadSearchQuery = query,
                isSearchingThreadHistory = shouldSearchHistory,
                isThreadSearchTruncated = false,
                isThreadSearchJumpCapped = false,
                threadSearchFilter = filter,
            )
        }

        launchInMemoryThreadSearch(
            query = query,
            filter = filter,
            filterBounds = filterBounds,
            shouldSearchHistory = shouldSearchHistory,
        )

        if (shouldSearchHistory) {
            launchFullHistoryThreadSearch(query = query, trimmed = trimmed, filter = filter, filterBounds = filterBounds)
        }
    }

    private fun launchInMemoryThreadSearch(
        query: String,
        filter: ThreadSearchFilterState,
        filterBounds: ThreadSearchFilterBounds,
        shouldSearchHistory: Boolean,
    ) {
        val expectedGeneration = bindGeneration.get()
        val inMemoryDebounceMs = minOf(threadSearchDebounceMs, DEFAULT_IN_MEMORY_THREAD_SEARCH_DEBOUNCE_MS)
        inMemoryThreadSearchJob =
            viewModelScope.launch {
                if (inMemoryDebounceMs > 0L) {
                    delay(inMemoryDebounceMs)
                }
                if (bindGeneration.get() != expectedGeneration) return@launch
                val snapshot = _uiState.value
                if (!snapshot.isThreadSearchOpen ||
                    snapshot.threadSearchQuery != query ||
                    snapshot.threadSearchFilter != filter
                ) {
                    return@launch
                }
                val hits =
                    withContext(defaultDispatcher) {
                        computeThreadSearchHits(
                            messages = snapshot.messages,
                            query = query,
                            outboundMessageIds = snapshot.outboundMetaByMessageId.keys,
                            filterBounds = filterBounds,
                        )
                    }
                if (bindGeneration.get() != expectedGeneration) return@launch
                val matches = hits.map { it.messageId }
                val activeIndex = if (matches.isNotEmpty()) matches.lastIndex else -1
                val highlighted = matches.getOrNull(activeIndex)
                _uiState.update { current ->
                    val isSuperseded =
                        !current.isThreadSearchOpen ||
                            current.threadSearchQuery != query ||
                            current.threadSearchFilter != filter ||
                            (shouldSearchHistory && !current.isSearchingThreadHistory)
                    if (isSuperseded) {
                        current
                    } else {
                        current.copy(
                            threadSearchMatchIds = matches,
                            threadSearchResults = hits,
                            activeThreadSearchMatchIndex = activeIndex,
                            highlightedMessageId = highlighted,
                        )
                    }
                }
            }
    }

    private fun launchFullHistoryThreadSearch(
        query: String,
        trimmed: String,
        filter: ThreadSearchFilterState,
        filterBounds: ThreadSearchFilterBounds,
    ) {
        val expectedGeneration = bindGeneration.get()
        threadSearchJob =
            viewModelScope.launch {
                if (threadSearchDebounceMs > 0L) {
                    delay(threadSearchDebounceMs)
                }
                if (bindGeneration.get() != expectedGeneration) return@launch
                val currentState = _uiState.value
                val isSearchInactive = !currentState.isThreadSearchOpen || currentState.isVaultOwnedThread
                val hasInputsChanged = currentState.threadSearchQuery != query || currentState.threadSearchFilter != filter
                if (isSearchInactive || hasInputsChanged) {
                    return@launch
                }
                val request =
                    ThreadFullHistorySearchRequest(
                        threadId = boundThreadId,
                        fallbackAddress = boundSenderAddress.orEmpty(),
                        query = trimmed,
                        inMemoryMessages = currentState.messages,
                        oldestLoadedCursor = loadedThreadRecords.firstOrNull()?.toCursor(),
                        hasMoreOlderMessages = hasMoreOlderMessages,
                        pageSize = initialPageSize,
                        isBaselineHydrationVerified = isBaselineHydrationVerified(),
                        indexedPageLimit = threadSearchIndexedPageLimit,
                        maxIndexedPages = threadSearchMaxIndexedPages,
                        maxTelephonyScanPages = threadSearchMaxTelephonyPages,
                        outboundMessageIds = currentState.outboundMetaByMessageId.keys,
                        isOutboundFilter = filterBounds.isOutbound,
                        senderNormalizedAddressFilter = filterBounds.senderNormalizedAddress,
                        minTimestampMillis = filterBounds.minTimestampMillis,
                        maxTimestampMillis = filterBounds.maxTimestampMillis,
                        isVaultOwnedThread = currentState.isVaultOwnedThread,
                    )
                val searchResult =
                    withContext(ioDispatcher) {
                        ThreadFullHistorySearchHelper.searchFullThreadHistoryWithMetadata(
                            request = request,
                            boundedMessageQueryDao = boundedMessageQueryDao,
                            telephonyThreadRepository = telephonyThreadRepository,
                        )
                    }
                if (bindGeneration.get() != expectedGeneration) return@launch
                nextThreadSearchScanCursor = searchResult.nextTelephonyScanCursor
                nextIndexedThreadSearchScanCursor = searchResult.nextIndexedScanCursor
                val targetId =
                    applyFullHistorySearchResult(
                        query = query,
                        filter = filter,
                        searchResult = searchResult,
                    )
                if (targetId != null && !hasLoadedRecordWithId(loadedThreadRecords, targetId)) {
                    ensureSearchMatchLoaded(targetMessageId = targetId, expectedGeneration = expectedGeneration)
                }
            }
    }

    private fun applyFullHistorySearchResult(
        query: String,
        filter: ThreadSearchFilterState,
        searchResult: ThreadFullHistorySearchResult,
    ): String? {
        inMemoryThreadSearchJob?.cancel()
        val mergedMatches = searchResult.matchIds
        val mergedResults = searchResult.hits.map { it.toResultItem() }
        var activeMatchToLoad: String? = null
        _uiState.update { current ->
            if (!current.isThreadSearchOpen ||
                current.threadSearchQuery != query ||
                current.threadSearchFilter != filter
            ) {
                current
            } else {
                threadSearchMatchTimestampsById.clear()
                threadSearchMatchTimestampsById.putAll(searchResult.matchTimestampsById)
                val previousActiveId =
                    current.threadSearchMatchIds.getOrNull(current.activeThreadSearchMatchIndex)
                val activeIndex = resolveNextActiveSearchIndex(previousActiveId, mergedMatches)
                val activeId = mergedMatches.getOrNull(activeIndex)
                activeMatchToLoad = activeId
                val loadedHighlight =
                    activeId?.takeIf { hasLoadedRecordWithId(loadedThreadRecords, it) }
                current.copy(
                    threadSearchMatchIds = mergedMatches,
                    threadSearchResults = mergedResults,
                    activeThreadSearchMatchIndex = activeIndex,
                    isSearchingThreadHistory = false,
                    isThreadSearchTruncated = searchResult.isTruncated,
                    isThreadSearchJumpCapped = false,
                    highlightedMessageId = loadedHighlight,
                )
            }
        }
        return activeMatchToLoad
    }

    private fun isBaselineHydrationVerified(): Boolean {
        baselineHydrationVerifiedProvider?.let { return it() }
        val sorterState = backgroundInboxSorter?.sortingState?.value
        if (sorterState != null && sorterState !is InboxSortingState.UpToDate) {
            return false
        }
        return reconcilerWatermarkStore?.hasCompletedBaselineHydration() == true
    }

    fun continueThreadSearchHistory() {
        val currentState = _uiState.value
        val query = currentState.threadSearchQuery
        val trimmed = query.trim()
        val filter = currentState.threadSearchFilter
        val filterBounds = filter.toQueryBounds()
        val telephonyCursor = nextThreadSearchScanCursor
        val indexedCursor = nextIndexedThreadSearchScanCursor
        val hasContinuationCursor = telephonyCursor != null || indexedCursor != null
        val canSearchFullHistory = currentState.isThreadSearchOpen && !currentState.isVaultOwnedThread
        val isSearchActive = trimmed.isNotEmpty() || filter.hasActiveFilters
        if (!canSearchFullHistory || !isSearchActive || !hasContinuationCursor) {
            return
        }

        val expectedGeneration = bindGeneration.get()
        threadSearchJob?.cancel()
        _uiState.update { it.copy(isSearchingThreadHistory = true, isThreadSearchJumpCapped = false) }
        val request =
            ThreadFullHistorySearchRequest(
                threadId = boundThreadId,
                fallbackAddress = boundSenderAddress.orEmpty(),
                query = trimmed,
                inMemoryMessages = emptyList(),
                oldestLoadedCursor = loadedThreadRecords.firstOrNull()?.toCursor(),
                hasMoreOlderMessages = telephonyCursor != null,
                pageSize = initialPageSize,
                telephonyStartCursor = telephonyCursor,
                indexedStartCursor = indexedCursor,
                includeInMemory = false,
                includeIndexed = indexedCursor != null,
                isBaselineHydrationVerified = if (telephonyCursor != null) false else isBaselineHydrationVerified(),
                indexedPageLimit = threadSearchIndexedPageLimit,
                maxIndexedPages = threadSearchMaxIndexedPages,
                maxTelephonyScanPages = threadSearchMaxTelephonyPages,
                outboundMessageIds = currentState.outboundMetaByMessageId.keys,
                isOutboundFilter = filterBounds.isOutbound,
                senderNormalizedAddressFilter = filterBounds.senderNormalizedAddress,
                minTimestampMillis = filterBounds.minTimestampMillis,
                maxTimestampMillis = filterBounds.maxTimestampMillis,
                isVaultOwnedThread = false,
            )
        threadSearchJob =
            viewModelScope.launch {
                val continuedResult =
                    withContext(ioDispatcher) {
                        ThreadFullHistorySearchHelper.searchFullThreadHistoryWithMetadata(
                            request = request,
                            boundedMessageQueryDao = boundedMessageQueryDao,
                            telephonyThreadRepository = telephonyThreadRepository,
                        )
                    }
                if (bindGeneration.get() != expectedGeneration) return@launch
                nextThreadSearchScanCursor = continuedResult.nextTelephonyScanCursor
                nextIndexedThreadSearchScanCursor = continuedResult.nextIndexedScanCursor
                applyContinuedThreadSearchResult(query = query, filter = filter, continuedResult = continuedResult)
            }
    }

    private fun applyContinuedThreadSearchResult(
        query: String,
        filter: ThreadSearchFilterState,
        continuedResult: ThreadFullHistorySearchResult,
    ) {
        _uiState.update { current ->
            if (!current.isThreadSearchOpen ||
                current.threadSearchQuery != query ||
                current.threadSearchFilter != filter
            ) {
                return@update current
            }
            for ((messageId, timestampEpochMs) in continuedResult.matchTimestampsById) {
                val existing = threadSearchMatchTimestampsById[messageId]
                if (existing == null || timestampEpochMs < existing) {
                    threadSearchMatchTimestampsById[messageId] = timestampEpochMs
                }
            }
            val mergedResults =
                mergeThreadSearchResultLists(
                    continuedResult.hits.map { it.toResultItem() },
                    current.threadSearchResults,
                )
            val combined =
                if (mergedResults.isNotEmpty()) {
                    mergedResults.map { it.messageId }
                } else {
                    LinkedHashSet<String>(continuedResult.matchIds.size + current.threadSearchMatchIds.size)
                        .apply {
                            addAll(continuedResult.matchIds)
                            addAll(current.threadSearchMatchIds)
                        }.toList()
                }
            val previousActiveId =
                current.threadSearchMatchIds.getOrNull(current.activeThreadSearchMatchIndex)
            val activeIndex = resolveNextActiveSearchIndex(previousActiveId, combined)
            val activeId = combined.getOrNull(activeIndex)
            current.copy(
                threadSearchMatchIds = combined,
                threadSearchResults = mergedResults,
                activeThreadSearchMatchIndex = activeIndex,
                isSearchingThreadHistory = false,
                isThreadSearchTruncated = continuedResult.isTruncated,
                highlightedMessageId = activeId?.takeIf { hasLoadedRecordWithId(loadedThreadRecords, it) },
            )
        }
    }

    private fun mergeThreadSearchResultLists(
        first: List<ThreadSearchResultItem>,
        second: List<ThreadSearchResultItem>,
    ): List<ThreadSearchResultItem> {
        if (first.isEmpty() && second.isEmpty()) return emptyList()
        val byId = LinkedHashMap<String, ThreadSearchResultItem>(first.size + second.size)
        for (item in first) {
            byId[item.messageId] = item
        }
        for (item in second) {
            val existing = byId[item.messageId]
            byId[item.messageId] =
                if (existing == null) {
                    item
                } else {
                    existing.copy(
                        timestampEpochMs = minOf(existing.timestampEpochMs, item.timestampEpochMs),
                        snippet = existing.snippet.ifBlank { item.snippet },
                        senderAddress = existing.senderAddress.ifBlank { item.senderAddress },
                        isOutbound = existing.isOutbound || item.isOutbound,
                    )
                }
        }
        return byId.values.sortedWith(
            compareBy<ThreadSearchResultItem> { it.timestampEpochMs }.thenBy { it.messageId },
        )
    }

    fun navigateToPreviousThreadMatch() {
        var targetMatchId: String? = null
        _uiState.update { current ->
            val matches = current.threadSearchMatchIds
            if (matches.isEmpty()) return@update current
            val currentIdx = current.activeThreadSearchMatchIndex
            val nextIdx =
                if (currentIdx <= 0 || currentIdx >= matches.size) {
                    matches.lastIndex
                } else {
                    currentIdx - 1
                }
            val nextId = matches[nextIdx]
            targetMatchId = nextId
            val loadedHighlight = nextId.takeIf { hasLoadedRecordWithId(loadedThreadRecords, it) }
            current.copy(
                activeThreadSearchMatchIndex = nextIdx,
                isThreadSearchJumpCapped = false,
                highlightedMessageId = loadedHighlight,
            )
        }
        val matchId = targetMatchId ?: return
        if (!hasLoadedRecordWithId(loadedThreadRecords, matchId)) {
            ensureSearchMatchLoaded(targetMessageId = matchId, expectedGeneration = bindGeneration.get())
        }
    }

    fun navigateToNextThreadMatch() {
        var targetMatchId: String? = null
        _uiState.update { current ->
            val matches = current.threadSearchMatchIds
            if (matches.isEmpty()) return@update current
            val currentIdx = current.activeThreadSearchMatchIndex
            val nextIdx =
                if (currentIdx < 0 || currentIdx >= matches.lastIndex) {
                    0
                } else {
                    currentIdx + 1
                }
            val nextId = matches[nextIdx]
            targetMatchId = nextId
            val loadedHighlight = nextId.takeIf { hasLoadedRecordWithId(loadedThreadRecords, it) }
            current.copy(
                activeThreadSearchMatchIndex = nextIdx,
                isThreadSearchJumpCapped = false,
                highlightedMessageId = loadedHighlight,
            )
        }
        val matchId = targetMatchId ?: return
        if (!hasLoadedRecordWithId(loadedThreadRecords, matchId)) {
            ensureSearchMatchLoaded(targetMessageId = matchId, expectedGeneration = bindGeneration.get())
        }
    }

    private fun ensureSearchMatchLoaded(
        targetMessageId: String,
        expectedGeneration: Long,
    ) {
        if (!hasMoreOlderMessages || hasLoadedRecordWithId(loadedThreadRecords, targetMessageId)) return
        val targetTimestampEpochMs = threadSearchMatchTimestampsById[targetMessageId]?.takeIf { it > 0L }
        launchPaginatedJumpRangeLoad(
            minTimestampEpochMs = targetTimestampEpochMs,
            expectedGeneration = expectedGeneration,
            onLoadingStarted = { it.copy(isSearchingThreadHistory = true, isThreadSearchJumpCapped = false) },
            onLoaded = { loadResult ->
                val targetNowLoaded = hasLoadedRecordWithId(loadResult.records, targetMessageId)
                _uiState.update { current ->
                    val preservedHighlight =
                        if (targetNowLoaded && current.isThreadSearchOpen && targetMessageId in current.threadSearchMatchIds) {
                            targetMessageId
                        } else if (!targetNowLoaded) {
                            null
                        } else {
                            current.highlightedMessageId
                        }
                    current.copy(
                        isSearchingThreadHistory = false,
                        isThreadSearchJumpCapped = !targetNowLoaded && loadResult.wasCapped,
                        highlightedMessageId = preservedHighlight,
                    )
                }
            },
        )
    }

    private fun launchPaginatedJumpRangeLoad(
        minTimestampEpochMs: Long?,
        expectedGeneration: Long = bindGeneration.get(),
        onLoadingStarted: (ConversationMoveUiState) -> ConversationMoveUiState,
        onLoaded: (JumpRangeLoadResult) -> Unit,
    ) {
        val targetThreadId = boundThreadId
        val targetSender = boundSenderAddress.orEmpty()
        searchJumpJob?.cancel()
        _uiState.update(onLoadingStarted)
        searchJumpJob =
            viewModelScope.launch {
                val loadResult =
                    withContext(ioDispatcher) {
                        loadJumpRangeToTimestamp(
                            minTimestampEpochMs = minTimestampEpochMs,
                            targetThreadId = targetThreadId,
                            targetSender = targetSender,
                            initialRecords = loadedThreadRecords,
                            initialHasMoreOlder = hasMoreOlderMessages,
                        )
                    }
                if (bindGeneration.get() != expectedGeneration || boundThreadId != targetThreadId) {
                    return@launch
                }
                loadedThreadRecords = loadResult.records
                hasMoreOlderMessages = loadResult.hasMoreOlder
                applyLoadedThreadRecords(
                    threadRecords = loadResult.records,
                    senderAddress = targetSender,
                    hasMoreOlder = loadResult.hasMoreOlder,
                    isLoadingOlder = false,
                    expectedGeneration = expectedGeneration,
                )
                onLoaded(loadResult)
            }
    }

    private suspend fun loadJumpRangeToTimestamp(
        minTimestampEpochMs: Long?,
        targetThreadId: Long,
        targetSender: String,
        initialRecords: List<ThreadSmsRecord>,
        initialHasMoreOlder: Boolean,
    ): JumpRangeLoadResult {
        if (!initialHasMoreOlder) {
            return JumpRangeLoadResult(records = initialRecords, hasMoreOlder = false, wasCapped = false)
        }
        val remainingBudget = (MAX_IN_MEMORY_SEARCH_RECORDS - initialRecords.size).coerceAtLeast(0)
        if (remainingBudget <= 0) {
            return JumpRangeLoadResult(records = initialRecords, hasMoreOlder = true, wasCapped = true)
        }
        val oldestCursor = initialRecords.firstOrNull()?.toCursor()
        if (minTimestampEpochMs != null) {
            val rangePage =
                telephonyThreadRepository.loadMessagesRangeForThread(
                    threadId = targetThreadId,
                    fallbackAddress = targetSender,
                    beforeCursor = oldestCursor,
                    minTimestampEpochMs = minTimestampEpochMs,
                    maxRecords = remainingBudget,
                )
            val merged =
                if (rangePage.records.isNotEmpty()) {
                    mergeRecordsChronologically(rangePage.records, initialRecords)
                } else {
                    initialRecords
                }
            return JumpRangeLoadResult(
                records = merged,
                hasMoreOlder = rangePage.hasMoreOlder,
                wasCapped = rangePage.reachedRangeCap,
            )
        }
        val fallbackPage =
            telephonyThreadRepository.loadMessagesPageForThread(
                threadId = targetThreadId,
                fallbackAddress = targetSender,
                beforeTimestampEpochMs = oldestCursor?.timestampEpochMs,
                pageSize = remainingBudget,
                beforeCursor = oldestCursor,
            )
        if (fallbackPage.records.isEmpty()) {
            return JumpRangeLoadResult(records = initialRecords, hasMoreOlder = false, wasCapped = false)
        }
        val merged = mergeRecordsChronologically(fallbackPage.records, initialRecords)
        val moreOlder = if (merged.size == initialRecords.size) false else fallbackPage.hasMoreOlder
        return JumpRangeLoadResult(records = merged, hasMoreOlder = moreOlder, wasCapped = moreOlder)
    }

    fun togglePinMessage(message: EvaluatedSmsMessage) {
        val currentPins = _uiState.value.pinnedMessages
        if (currentPins.any { it.messageId == message.sms.messageId }) {
            unpinMessage(message.sms.messageId)
            return
        }
        val attachmentFallback = resolveText(R.string.inbox_pinned_attachment_fallback, "Attachment")
        val preview = buildPinnedMessagePreview(message.sms.body, attachmentFallback)
        val latestExistingPinnedAt = currentPins.maxOfOrNull { it.pinnedAtEpochMillis } ?: 0L
        val pinnedAtEpochMillis = maxOf(System.currentTimeMillis(), latestExistingPinnedAt + 1L)
        val pinnedUiModel =
            PinnedConversationMessageUiModel(
                messageId = message.sms.messageId,
                previewText = preview,
                messageTimestampEpochMillis = message.sms.timestampEpochMs,
                isVerifiedProviderBacked = true,
                pinnedAtEpochMillis = pinnedAtEpochMillis,
            )
        val feedback = resolveText(R.string.inbox_feedback_message_pinned, "Message pinned")
        hasJumpedToActivePinnedMessage = false
        lastJumpedPinnedMessageId = null
        _uiState.update { current ->
            val updatedPins =
                listOf(pinnedUiModel) + current.pinnedMessages.filterNot { it.messageId == pinnedUiModel.messageId }
            current.copy(
                pinnedMessages = updatedPins,
                activePinnedMessageIndex = 0,
                bulkUnpinUndoEvent = null,
                activeSheetMode = ActiveSheetMode.NONE,
                actionFeedbackMessage = feedback,
            )
        }
        val dao = pinnedMessageDao ?: return
        val threadId = boundThreadId
        if (threadId <= 0L) return
        val entity =
            PinnedMessageEntity(
                threadId = threadId,
                messageId = message.sms.messageId,
                previewText = preview,
                messageTimestampEpochMillis = message.sms.timestampEpochMs,
                pinnedAtEpochMillis = pinnedAtEpochMillis,
            )
        viewModelScope.launch(ioDispatcher) {
            dao.pinMessage(entity)
        }
    }

    fun unpinMessage(messageId: String? = null) {
        val targetId = messageId ?: _uiState.value.pinnedMessage?.messageId ?: return
        if ((pendingJumpTarget as? PendingJumpTarget.PinnedMessage)?.targetId == targetId) {
            pendingJumpTarget = null
        }
        val feedback = resolveText(R.string.inbox_feedback_message_unpinned, "Message unpinned")
        hasJumpedToActivePinnedMessage = false
        lastJumpedPinnedMessageId = null
        _uiState.update { current ->
            val updatedPins = current.pinnedMessages.filterNot { it.messageId == targetId }
            current.copy(
                pinnedMessages = updatedPins,
                activePinnedMessageIndex =
                    resolveNextActivePinnedIndex(
                        previousPins = current.pinnedMessages,
                        previousIndex = current.activePinnedMessageIndex,
                        nextPins = updatedPins,
                    ),
                activeSheetMode =
                    if (current.activeSheetMode == ActiveSheetMode.MESSAGE_ACTION_BAR) {
                        ActiveSheetMode.NONE
                    } else {
                        current.activeSheetMode
                    },
                actionFeedbackMessage = feedback,
            )
        }
        val dao = pinnedMessageDao ?: return
        val threadId = boundThreadId
        if (threadId <= 0L) return
        viewModelScope.launch(ioDispatcher) {
            dao.unpinIfMatches(threadId = threadId, messageId = targetId)
        }
    }

    fun unpinAllMessages() {
        val snapshot = _uiState.value
        val previousPins = snapshot.pinnedMessages
        if (previousPins.isEmpty()) return
        if (pendingJumpTarget is PendingJumpTarget.PinnedMessage) {
            pendingJumpTarget = null
        }
        hasJumpedToActivePinnedMessage = false
        lastJumpedPinnedMessageId = null
        val undoEvent =
            BulkUnpinUndoEvent(
                id = bulkUnpinUndoEventIdGenerator.incrementAndGet(),
                removedPins = previousPins,
                previousActiveIndex = snapshot.activePinnedMessageIndex.coerceIn(0, previousPins.lastIndex),
            )
        _uiState.update { current ->
            current.copy(
                pinnedMessages = emptyList(),
                activePinnedMessageIndex = 0,
                bulkUnpinUndoEvent = undoEvent,
                activeSheetMode =
                    if (current.activeSheetMode == ActiveSheetMode.MESSAGE_ACTION_BAR) {
                        ActiveSheetMode.NONE
                    } else {
                        current.activeSheetMode
                    },
            )
        }
        val dao = pinnedMessageDao ?: return
        val threadId = boundThreadId
        if (threadId <= 0L) return
        viewModelScope.launch(ioDispatcher) {
            dao.unpinThread(threadId)
        }
    }

    fun onUndoUnpinAllMessages(event: BulkUnpinUndoEvent? = null) {
        val targetEvent = event ?: _uiState.value.bulkUnpinUndoEvent ?: return
        if (targetEvent.removedPins.isEmpty()) {
            onConsumeBulkUnpinUndoEvent(targetEvent.id)
            return
        }
        hasJumpedToActivePinnedMessage = false
        lastJumpedPinnedMessageId = null
        val restoredPins = targetEvent.removedPins
        val restoredIndex = targetEvent.previousActiveIndex.coerceIn(0, restoredPins.lastIndex)
        _uiState.update { current ->
            current.copy(
                pinnedMessages = restoredPins,
                activePinnedMessageIndex = restoredIndex,
                bulkUnpinUndoEvent = null,
            )
        }
        val dao = pinnedMessageDao ?: return
        val threadId = boundThreadId
        if (threadId <= 0L) return
        val entities =
            restoredPins.map { pin ->
                PinnedMessageEntity(
                    threadId = threadId,
                    messageId = pin.messageId,
                    previewText = pin.previewText,
                    messageTimestampEpochMillis = pin.messageTimestampEpochMillis,
                    pinnedAtEpochMillis = pin.pinnedAtEpochMillis,
                )
            }
        viewModelScope.launch(ioDispatcher) {
            dao.pinMessages(entities)
        }
    }

    fun onConsumeBulkUnpinUndoEvent(eventId: Long? = null) {
        _uiState.update { current ->
            val currentEvent = current.bulkUnpinUndoEvent
            if (currentEvent == null || (eventId != null && currentEvent.id != eventId)) {
                current
            } else {
                current.copy(bulkUnpinUndoEvent = null)
            }
        }
    }

    fun jumpToPinnedMessage(
        messageId: String? = null,
        cycleAfterJump: Boolean = true,
    ) {
        val snapshot = _uiState.value
        val pins = snapshot.pinnedMessages
        if (pins.isEmpty()) return
        val targetIndex =
            if (messageId != null) {
                pins.indexOfFirst { it.messageId == messageId }.takeIf { it >= 0 } ?: return
            } else {
                val currentIndex = snapshot.activePinnedMessageIndex.coerceIn(0, pins.lastIndex)
                val currentPin = pins[currentIndex]
                val shouldAdvanceFirst =
                    cycleAfterJump &&
                        pins.size > 1 &&
                        hasJumpedToActivePinnedMessage &&
                        lastJumpedPinnedMessageId == currentPin.messageId
                if (shouldAdvanceFirst) (currentIndex + 1) % pins.size else currentIndex
            }
        val pinned = pins[targetIndex]
        val targetId = pinned.messageId
        hasJumpedToActivePinnedMessage = true
        lastJumpedPinnedMessageId = targetId
        if (targetIndex != snapshot.activePinnedMessageIndex) {
            _uiState.update { current ->
                if (current.pinnedMessages.isEmpty()) {
                    current.copy(activePinnedMessageIndex = 0)
                } else {
                    current.copy(activePinnedMessageIndex = targetIndex.coerceIn(0, current.pinnedMessages.lastIndex))
                }
            }
        }
        if (hasLoadedRecordWithId(loadedThreadRecords, targetId)) {
            pendingJumpTarget = null
            highlightJumpTarget(targetId)
            return
        }
        if (!hasMoreOlderMessages) {
            pendingJumpTarget = null
            clearMissingPinnedMessage(targetId)
            return
        }
        launchPaginatedJump(
            minTimestampEpochMs = pinned.messageTimestampEpochMillis.takeIf { it > 0L },
            onLoaded = { loadResult ->
                applyMessageJumpLoadResult(
                    targetId = targetId,
                    updatedRecords = loadResult.records,
                    wasCapped = loadResult.wasCapped,
                    config = pinnedJumpResultConfig(targetId),
                )
            },
        )
    }

    private data class MessageJumpResultConfig(
        val cappedTarget: PendingJumpTarget,
        @StringRes val cappedMessageRes: Int,
        val cappedFallbackMessage: String,
        val onMissingTarget: () -> Unit,
    )

    private fun pinnedJumpResultConfig(targetId: String): MessageJumpResultConfig =
        MessageJumpResultConfig(
            cappedTarget = PendingJumpTarget.PinnedMessage(targetId = targetId),
            cappedMessageRes = R.string.inbox_pinned_jump_capped,
            cappedFallbackMessage =
                "Pinned message is older than loaded history. Load older messages to jump to it.",
            onMissingTarget = { clearMissingPinnedMessage(targetId) },
        )

    private fun failedJumpResultConfig(targetId: String): MessageJumpResultConfig =
        MessageJumpResultConfig(
            cappedTarget = PendingJumpTarget.FailedMessage(targetId = targetId),
            cappedMessageRes = R.string.inbox_failed_send_jump_capped,
            cappedFallbackMessage =
                "Failed message is older than loaded history. Load older messages to jump to it.",
            onMissingTarget = { refreshFailedSendSummaryAsync() },
        )

    private fun launchPaginatedJump(
        minTimestampEpochMs: Long?,
        onLoaded: (JumpRangeLoadResult) -> Unit,
    ) {
        pendingJumpTarget = null
        launchPaginatedJumpRangeLoad(
            minTimestampEpochMs = minTimestampEpochMs,
            onLoadingStarted = {
                it.copy(
                    isLoadingOlderMessages = true,
                    dateJumpStatusMessage = null,
                    isDateJumpLoadCapped = false,
                )
            },
            onLoaded = onLoaded,
        )
    }

    private fun applyMessageJumpLoadResult(
        targetId: String,
        updatedRecords: List<ThreadSmsRecord>,
        wasCapped: Boolean,
        config: MessageJumpResultConfig,
    ) {
        val targetNowLoaded = hasLoadedRecordWithId(updatedRecords, targetId)
        when {
            targetNowLoaded -> {
                pendingJumpTarget = null
                highlightJumpTarget(targetId)
            }
            !wasCapped -> {
                pendingJumpTarget = null
                config.onMissingTarget()
            }
            else -> {
                pendingJumpTarget = config.cappedTarget
                val cappedText =
                    resolveText(
                        config.cappedMessageRes,
                        config.cappedFallbackMessage,
                    )
                _uiState.update { current ->
                    current.copy(
                        dateJumpStatusMessage = cappedText,
                        isDateJumpLoadCapped = true,
                    )
                }
            }
        }
    }

    private fun highlightJumpTarget(targetId: String) {
        _uiState.update { current ->
            current.copy(
                highlightedMessageId = targetId,
                highlightJumpNonce = current.highlightJumpNonce + 1,
                dateJumpStatusMessage = null,
                isDateJumpLoadCapped = false,
            )
        }
    }

    private fun applyFailedMessageRefs(
        failedRefs: List<FailedThreadMessageRef>,
        expectedGeneration: Long,
    ) {
        if (bindGeneration.get() != expectedGeneration) return
        val entries =
            failedRefs.map { ref ->
                FailedSendMessageEntryUiModel(
                    messageId = ref.stableMessageId,
                    providerUri = ref.providerUriString,
                    timestampEpochMillis = ref.timestampEpochMs,
                    isMms = ref.isMms,
                )
            }
        val activeIds = entries.mapTo(HashSet(entries.size)) { it.messageId }
        if ((pendingJumpTarget as? PendingJumpTarget.FailedMessage)?.targetId !in activeIds) {
            if (pendingJumpTarget is PendingJumpTarget.FailedMessage) {
                pendingJumpTarget = null
            }
        }
        val editingMessageId = _uiState.value.editingFailedMessage?.messageId
        if (editingMessageId != null && editingMessageId !in activeIds) {
            clearEditingFailedMessageAndRestoreDraft()
        }
        _uiState.update { current ->
            val previous = current.failedSendSummary
            val nextIndex =
                if (previous.activeViewIndex in entries.indices &&
                    entries[previous.activeViewIndex].messageId ==
                    previous.failedMessages.getOrNull(previous.activeViewIndex)?.messageId
                ) {
                    previous.activeViewIndex
                } else {
                    -1
                }
            current.copy(
                failedSendSummary =
                    previous.copy(
                        failedMessages = entries,
                        activeViewIndex = nextIndex,
                    ),
            )
        }
    }

    fun jumpToNextFailedMessage() {
        val summary = _uiState.value.failedSendSummary
        val failedMessages = summary.failedMessages
        if (failedMessages.isEmpty()) return

        val nextIndex = (summary.activeViewIndex + 1) % failedMessages.size
        val target = failedMessages[nextIndex]
        _uiState.update { current ->
            current.copy(
                failedSendSummary = current.failedSendSummary.copy(activeViewIndex = nextIndex),
            )
        }
        if (hasLoadedRecordWithId(loadedThreadRecords, target.messageId)) {
            pendingJumpTarget = null
            highlightJumpTarget(target.messageId)
            return
        }
        if (!hasMoreOlderMessages) {
            pendingJumpTarget = null
            refreshFailedSendSummaryAsync()
            return
        }
        launchPaginatedJump(
            minTimestampEpochMs = target.timestampEpochMillis.takeIf { it > 0L },
            onLoaded = { loadResult ->
                applyMessageJumpLoadResult(
                    targetId = target.messageId,
                    updatedRecords = loadResult.records,
                    wasCapped = loadResult.wasCapped,
                    config = failedJumpResultConfig(target.messageId),
                )
            },
        )
    }

    private fun refreshFailedSendSummaryAsync() {
        val targetThreadId = boundThreadId
        val targetSender = boundSenderAddress.orEmpty()
        val expectedGeneration = bindGeneration.get()
        viewModelScope.launch {
            val refs =
                withContext(ioDispatcher) {
                    telephonyThreadRepository.loadFailedMessagesForThread(
                        threadId = targetThreadId,
                        fallbackAddress = targetSender,
                    )
                }
            applyFailedMessageRefs(refs, expectedGeneration)
        }
    }

    private fun resolvePinnedMessagesAfterLoad(
        currentPins: List<PinnedConversationMessageUiModel>,
        evaluated: List<EvaluatedSmsMessage>,
        hasMoreOlder: Boolean,
    ): List<PinnedConversationMessageUiModel> {
        if (currentPins.isEmpty()) return emptyList()
        val evaluatedIds = evaluated.mapTo(HashSet(evaluated.size)) { it.sms.messageId }
        return currentPins.mapNotNull { pin ->
            resolveSinglePinnedMessageAfterLoad(
                pin = pin,
                evaluatedIds = evaluatedIds,
                hasMoreOlder = hasMoreOlder,
            )
        }
    }

    private fun resolveSinglePinnedMessageAfterLoad(
        pin: PinnedConversationMessageUiModel,
        evaluatedIds: Set<String>,
        hasMoreOlder: Boolean,
    ): PinnedConversationMessageUiModel? {
        if (evaluatedIds.isEmpty()) {
            clearStalePinnedMessageAsync(threadId = boundThreadId, messageId = pin.messageId)
            return null
        }
        if (pin.messageId in evaluatedIds) {
            if (vaultTrashDao != null) {
                revalidatePinnedMessageAsync(
                    threadId = boundThreadId,
                    messageId = pin.messageId,
                    inLoadedRecords = true,
                )
            }
            return pin.copy(isVerifiedProviderBacked = true)
        }
        if (!hasMoreOlder) {
            clearStalePinnedMessageAsync(threadId = boundThreadId, messageId = pin.messageId)
            return null
        }
        if (vaultTrashDao != null) {
            revalidatePinnedMessageAsync(
                threadId = boundThreadId,
                messageId = pin.messageId,
                inLoadedRecords = false,
            )
            return pin.takeIf { it.isVerifiedProviderBacked }
        }
        return pin
    }

    private fun revalidatePinnedMessageAsync(
        threadId: Long,
        messageId: String,
        inLoadedRecords: Boolean,
    ) {
        val trashDao = vaultTrashDao ?: return
        val pinDao = pinnedMessageDao ?: return
        if (threadId <= 0L) return
        val expectedGeneration = bindGeneration.get()
        viewModelScope.launch(ioDispatcher) {
            val isVisible =
                isPinnedMessageProviderBackedAndUnsuppressed(
                    vaultTrashDao = trashDao,
                    messageId = messageId,
                    inLoadedRecords = inLoadedRecords,
                )
            if (!isVisible) {
                pinDao.unpinIfMatches(threadId = threadId, messageId = messageId)
                if (bindGeneration.get() == expectedGeneration) {
                    _uiState.update { current ->
                        if (current.pinnedMessages.any { it.messageId == messageId }) {
                            val updatedPins = current.pinnedMessages.filterNot { it.messageId == messageId }
                            current.copy(
                                pinnedMessages = updatedPins,
                                activePinnedMessageIndex =
                                    resolveNextActivePinnedIndex(
                                        previousPins = current.pinnedMessages,
                                        previousIndex = current.activePinnedMessageIndex,
                                        nextPins = updatedPins,
                                    ),
                            )
                        } else {
                            current
                        }
                    }
                }
            }
        }
    }

    fun jumpToDateEpochDay(
        epochDay: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ) {
        val startOfDayEpochMillis =
            LocalDate
                .ofEpochDay(epochDay)
                .atStartOfDay(zoneId)
                .toInstant()
                .toEpochMilli()
        val oldestLoadedTs = loadedThreadRecords.firstOrNull()?.timestampEpochMs
        val needsPagination =
            hasMoreOlderMessages && (oldestLoadedTs == null || oldestLoadedTs >= startOfDayEpochMillis)
        if (!needsPagination) {
            applyDateJumpResult(
                epochDay = epochDay,
                zoneId = zoneId,
                startOfDayEpochMillis = startOfDayEpochMillis,
                wasCapped = false,
            )
            return
        }
        launchPaginatedJump(
            minTimestampEpochMs = startOfDayEpochMillis,
            onLoaded = { loadResult ->
                applyDateJumpResult(
                    epochDay = epochDay,
                    zoneId = zoneId,
                    startOfDayEpochMillis = startOfDayEpochMillis,
                    wasCapped = loadResult.wasCapped,
                )
            },
        )
    }

    fun dismissDateJumpStatus() {
        pendingJumpTarget = null
        _uiState.update { it.copy(dateJumpStatusMessage = null, isDateJumpLoadCapped = false) }
    }

    private fun applyDateJumpResult(
        epochDay: Long,
        zoneId: ZoneId,
        startOfDayEpochMillis: Long,
        wasCapped: Boolean,
    ) {
        val matchedId = resolveMessageIdForDateJump(_uiState.value.messages, epochDay, zoneId)
        val oldestLoadedTs = loadedThreadRecords.firstOrNull()?.timestampEpochMs
        val cappedBeforeDay =
            wasCapped && (oldestLoadedTs == null || oldestLoadedTs >= startOfDayEpochMillis)
        when {
            cappedBeforeDay ->
                applyCappedDateJumpState(
                    target = PendingJumpTarget.Date(epochDay, zoneId, startOfDayEpochMillis),
                    matchedId = matchedId,
                )
            matchedId != null -> {
                pendingJumpTarget = null
                highlightJumpTarget(matchedId)
            }
            else -> {
                pendingJumpTarget = null
                val emptyText =
                    resolveText(
                        R.string.inbox_date_jump_no_messages,
                        "No messages found on or after the selected date.",
                    )
                _uiState.update { it.copy(dateJumpStatusMessage = emptyText, isDateJumpLoadCapped = false) }
            }
        }
    }

    private fun applyCappedDateJumpState(
        target: PendingJumpTarget.Date,
        matchedId: String?,
    ) {
        pendingJumpTarget = target
        val cappedText =
            resolveText(
                R.string.inbox_date_jump_capped,
                "Selected date is older than loaded history. Load older messages to jump further back.",
            )
        _uiState.update { current ->
            current.copy(
                highlightedMessageId = matchedId ?: current.highlightedMessageId,
                highlightJumpNonce =
                    if (matchedId != null) {
                        current.highlightJumpNonce + 1
                    } else {
                        current.highlightJumpNonce
                    },
                dateJumpStatusMessage = cappedText,
                isDateJumpLoadCapped = true,
            )
        }
    }

    private fun clearMissingPinnedMessage(messageId: String) {
        val missingText =
            resolveText(
                R.string.inbox_feedback_pinned_message_missing,
                "Pinned message is no longer in this conversation.",
            )
        _uiState.update { current ->
            val updatedPins = current.pinnedMessages.filterNot { it.messageId == messageId }
            current.copy(
                pinnedMessages = updatedPins,
                activePinnedMessageIndex =
                    resolveNextActivePinnedIndex(
                        previousPins = current.pinnedMessages,
                        previousIndex = current.activePinnedMessageIndex,
                        nextPins = updatedPins,
                    ),
                actionFeedbackMessage = missingText,
                dateJumpStatusMessage = null,
                isDateJumpLoadCapped = false,
            )
        }
        clearStalePinnedMessageAsync(threadId = boundThreadId, messageId = messageId)
    }

    private fun resolveNextActivePinnedIndex(
        previousPins: List<PinnedConversationMessageUiModel>,
        previousIndex: Int,
        nextPins: List<PinnedConversationMessageUiModel>,
    ): Int {
        if (nextPins.isEmpty()) return 0
        val newestId = nextPins.first().messageId
        val wasBrandNewHead = previousPins.none { it.messageId == newestId }
        if (wasBrandNewHead) return 0
        val previousActiveId = previousPins.getOrNull(previousIndex)?.messageId
        if (previousActiveId != null) {
            val preservedIndex = nextPins.indexOfFirst { it.messageId == previousActiveId }
            if (preservedIndex >= 0) return preservedIndex
        }
        return previousIndex.coerceIn(0, nextPins.lastIndex)
    }

    private fun clearStalePinnedMessageAsync(
        threadId: Long,
        messageId: String,
    ) {
        val dao = pinnedMessageDao ?: return
        if (threadId <= 0L) return
        viewModelScope.launch(ioDispatcher) {
            dao.unpinIfMatches(threadId = threadId, messageId = messageId)
        }
    }

    private fun resolveNextActiveSearchIndex(
        previousActiveMatchId: String?,
        nextMatches: List<String>,
    ): Int {
        if (nextMatches.isEmpty()) return -1
        if (previousActiveMatchId != null) {
            val preservedIndex = nextMatches.indexOf(previousActiveMatchId)
            if (preservedIndex >= 0) return preservedIndex
        }
        return nextMatches.lastIndex
    }

    private fun currentActiveDraft(snapshot: ConversationMoveUiState): String = _replyDraftState.value.draft.ifEmpty { snapshot.replyDraft }

    private fun currentActiveSubject(snapshot: ConversationMoveUiState): String =
        _replyDraftState.value.subject.ifEmpty { snapshot.replySubject }

    private var savedDraftBeforeFailedEdit: String? = null

    fun onStartEditFailedMessage(target: EditingFailedMessageTarget) {
        val uri = runCatching { target.providerUri.toUri() }.getOrNull() ?: return
        val retryKey = uri.toString()
        if (retryKey in inFlightRetryUris || target.providerUri in inFlightRetryUris) return
        if (parseMmsIdFromProviderUri(uri) != null) return
        val snapshot = _uiState.value
        if (snapshot.mmsMetaByMessageId[target.messageId] != null) return
        if (snapshot.editingFailedMessage == null) {
            savedDraftBeforeFailedEdit = currentActiveDraft(snapshot)
        }
        draftSaveJob?.cancel()
        _replyDraftState.update { current ->
            current.copy(
                draft = target.originalBody,
                isDraftSaved = false,
            )
        }
        _uiState.update { current ->
            current.copy(
                editingFailedMessage = target,
                replyDraft = target.originalBody,
                mmsStatusMessage = null,
                canRetryReplySend = false,
            )
        }
    }

    fun onCancelEditFailedMessage() {
        if (_uiState.value.editingFailedMessage == null) return
        clearEditingFailedMessageAndRestoreDraft()
    }

    private fun clearEditingFailedMessageIfNoLongerFailed() {
        val snapshot = _uiState.value
        if (snapshot.isSendingReply) return
        val activeEditing = snapshot.editingFailedMessage ?: return
        val refreshedMeta = snapshot.outboundMetaByMessageId[activeEditing.messageId]
        if (refreshedMeta?.status != OutboundMessageStatus.FAILED) {
            clearEditingFailedMessageAndRestoreDraft()
        }
    }

    private fun clearEditingIfConcurrentRetry(
        retryKey: String,
        bodyOverride: String?,
    ) {
        if (bodyOverride == null && _uiState.value.editingFailedMessage?.providerUri == retryKey) {
            clearEditingFailedMessageAndRestoreDraft()
        }
    }

    private fun clearEditingFailedMessageAndRestoreDraft() {
        val restoredDraft = savedDraftBeforeFailedEdit.orEmpty()
        savedDraftBeforeFailedEdit = null
        _replyDraftState.update { current ->
            current.copy(
                draft = restoredDraft,
                isDraftSaved = false,
            )
        }
        _uiState.update { current ->
            current.copy(
                editingFailedMessage = null,
                replyDraft = restoredDraft,
            )
        }
    }

    private fun sendEditedFailedSmsReply(
        snapshot: ConversationMoveUiState,
        editingTarget: EditingFailedMessageTarget,
        draft: String,
    ) {
        if (draft.isBlank() || snapshot.isSendingReply) return
        val normalizedUri = runCatching { editingTarget.providerUri.toUri().toString() }.getOrDefault(editingTarget.providerUri)
        if (normalizedUri in inFlightRetryUris || editingTarget.providerUri in inFlightRetryUris) return
        if (!snapshot.isSmsRoleHeld) {
            showDefaultSmsRoleRequiredError()
            return
        }
        val subIdOverride =
            snapshot.selectedSubscriptionId.takeIf {
                it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0
            }
        retryFailedMessageInternal(
            providerUriString = editingTarget.providerUri,
            subIdOverride = subIdOverride,
            bodyOverride = draft,
        )
    }

    fun onSetQuotedReply(target: QuotedReplyTarget) {
        _uiState.update { it.copy(activeQuotedReply = target) }
    }

    fun onClearQuotedReply() {
        _uiState.update { it.copy(activeQuotedReply = null) }
    }

    private fun isLongSmsAutoMmsReply(
        snapshot: ConversationMoveUiState,
        draft: String,
        normalizedSubject: String?,
    ): Boolean {
        val blockedByOtherMmsOrOverride =
            snapshot.isGroupMmsThread || snapshot.pendingAttachments.isNotEmpty() || snapshot.forceSmsForLongDraft
        if (blockedByOtherMmsOrOverride || normalizedSubject != null) {
            return false
        }
        val smsCandidate =
            SmsInlineQuoteSupport.composeOutboundReplyBody(
                draft = draft,
                quotedReplyTarget = snapshot.activeQuotedReply,
                activeSignature = snapshot.activeSignature,
                simpleCharactersEnabled = snapshot.simpleCharactersEnabled,
                isMms = false,
            )
        return snapshot.outgoingSendMode.evaluateLongSms(smsCandidate).shouldConvertToMms
    }

    @Suppress("CyclomaticComplexMethod")
    fun onSendReply() {
        val snapshot = _uiState.value
        val editingTarget = snapshot.editingFailedMessage
        if (editingTarget != null) {
            sendEditedFailedSmsReply(
                snapshot = snapshot,
                editingTarget = editingTarget,
                draft = _replyDraftState.value.draft,
            )
            return
        }
        val draft = currentActiveDraft(snapshot)
        val recipient = boundSenderAddress?.trim().orEmpty()
        val normalizedSubject = normalizeMmsSubjectForSend(currentActiveSubject(snapshot))
        val isGroupThread = snapshot.isGroupMmsThread
        val groupRecipients = if (isGroupThread) resolveGroupReplyRecipients(snapshot) else emptyList()
        val hasRecipient = if (isGroupThread) groupRecipients.isNotEmpty() else recipient.isNotEmpty()
        val hasPayload = draft.isNotBlank() || snapshot.pendingAttachments.isNotEmpty() || normalizedSubject != null
        val readyToSend = hasRecipient && hasPayload && !snapshot.isSendingReply && snapshot.pendingDelayedSend == null
        if (readyToSend && !snapshot.isSmsRoleHeld) {
            showDefaultSmsRoleRequiredError()
            return
        }
        if (!canDispatchReply(snapshot, draft, normalizedSubject, recipient, groupRecipients)) return

        val attachments = snapshot.pendingAttachments
        val isLongAutoMms = isLongSmsAutoMmsReply(snapshot, draft, normalizedSubject)
        val shouldUseMms = isGroupThread || attachments.isNotEmpty() || normalizedSubject != null || isLongAutoMms
        val bodyToSend = resolveOutboundReplyBody(snapshot = snapshot, draft = draft, isMms = shouldUseMms)
        if (shouldUseMms) {
            val mmsRecipients = if (isGroupThread) groupRecipients else listOf(recipient)
            sendMmsReply(
                recipients = mmsRecipients,
                draft = bodyToSend,
                attachments = attachments,
                subId = snapshot.selectedSubscriptionId,
                isGroupMms = isGroupThread,
                subject = normalizedSubject,
            )
            return
        }
        val delaySeconds = snapshot.smsSendDelaySeconds
        if (delaySeconds > 0) {
            startDelayedSmsSend(recipient, draft, bodyToSend, snapshot.selectedSubscriptionId, delaySeconds)
            return
        }
        sendSmsReply(recipient, draft, bodyToSend, snapshot.selectedSubscriptionId)
    }

    private fun showDefaultSmsRoleRequiredError() {
        _uiState.update {
            it.copy(
                mmsStatusMessage = resolveMmsErrorMessage(MmsErrorMapper.defaultSmsRoleRequired()),
                canRetryReplySend = false,
            )
        }
    }

    fun onAccessibilityRecommendedSendDelayMillisChanged(recommendedMillis: Long?) {
        accessibilityRecommendedSendDelayMillis = recommendedMillis
    }

    private fun resolveRecommendedSendDelayMillis(baseDelaySeconds: Int): Long? {
        accessibilityRecommendedSendDelayMillis?.let { return it }
        if (baseDelaySeconds <= 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val context = appContext ?: return null
        return runCatching {
            val manager = context.getSystemService(AccessibilityManager::class.java) ?: return null
            val baseMillis =
                (baseDelaySeconds * DEFAULT_SMS_SEND_DELAY_TICK_MS)
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
            manager
                .getRecommendedTimeoutMillis(
                    baseMillis,
                    AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS,
                ).toLong()
        }.getOrNull()
    }

    private fun onDelayedSmsEntryChanged(entry: PendingSendDelayEntry<PendingDelayedReplyPayload>?) {
        val projection =
            entry?.let { active ->
                PendingDelayedSmsSend(
                    recipient = active.payload.recipient,
                    draft = active.payload.draft,
                    bodyToSend = active.payload.bodyToSend,
                    subscriptionId = active.payload.subscriptionId,
                    totalSeconds = active.state.totalSeconds,
                    remainingSeconds = active.state.remainingSeconds,
                    threadId = active.payload.threadId,
                    isPaused = active.state.isPaused,
                    onTogglePause = ::togglePausePendingDelayedSend,
                    onExtend = ::extendPendingDelayedSend,
                )
            }
        _uiState.update { it.copy(pendingDelayedSend = projection) }
    }

    private fun startDelayedSmsSend(
        recipient: String,
        draft: String,
        bodyToSend: String,
        subId: Int,
        delaySeconds: Int,
    ) {
        val effectiveDelaySeconds =
            resolveAccessibleSmsSendDelaySeconds(
                baseDelaySeconds = delaySeconds,
                recommendedTimeoutMillis = resolveRecommendedSendDelayMillis(delaySeconds),
            ).coerceAtLeast(1)
        val originThreadId = boundThreadId
        val payload =
            PendingDelayedReplyPayload(
                recipient = recipient,
                draft = draft,
                bodyToSend = bodyToSend,
                subscriptionId = subId,
                threadId = originThreadId,
            )
        if (draft.isNotBlank()) {
            draftSaveJob?.cancel()
            draftSaveJob =
                viewModelScope.launch {
                    persistReplyDraft(threadId = originThreadId, address = recipient, draft = draft)
                }
        }
        _replyDraftState.update { current ->
            if (current.draft == draft) ConversationReplyDraftState() else current
        }
        _uiState.update { current ->
            current.copy(
                replyDraft = if (current.replyDraft == draft) "" else current.replyDraft,
                isDraftSaved = false,
                mmsStatusMessage = null,
                canRetryReplySend = false,
            )
        }
        sendDelayCoordinator.start(payload = payload, delaySeconds = effectiveDelaySeconds)
    }

    fun togglePausePendingDelayedSend() {
        sendDelayCoordinator.togglePause()
    }

    fun extendPendingDelayedSend(extraSeconds: Int = SEND_DELAY_EXTEND_SECONDS) {
        sendDelayCoordinator.extend(extraSeconds)
    }

    fun cancelPendingDelayedSend() {
        val cancelledDraft = sendDelayCoordinator.cancel()?.draft ?: _uiState.value.pendingDelayedSend?.draft ?: return
        val cancelledText = resolveText(R.string.inbox_send_delay_cancelled_feedback, "Send cancelled")
        _replyDraftState.update { current ->
            if (current.draft.isEmpty()) current.copy(draft = cancelledDraft) else current
        }
        _uiState.update { current ->
            current.copy(
                pendingDelayedSend = null,
                replyDraft = if (current.replyDraft.isEmpty()) cancelledDraft else current.replyDraft,
                actionFeedbackMessage = cancelledText,
            )
        }
        if (cancelledDraft.isNotEmpty()) {
            val address = boundSenderAddress?.trim().orEmpty()
            val threadId = boundThreadId
            draftSaveJob?.cancel()
            draftSaveJob =
                viewModelScope.launch {
                    persistReplyDraft(threadId = threadId, address = address, draft = cancelledDraft)
                }
        }
    }

    fun sendPendingDelayedSendNow() {
        sendDelayCoordinator.sendNow()
    }

    /**
     * Flushes any active unpaused delayed SMS send immediately when navigating away, rebinding
     * threads, or clearing the ViewModel so the user's message is never silently dropped. If the
     * countdown is paused, transmission is skipped and the reply draft is preserved instead.
     * Atomic claiming guarantees the message cannot be dispatched twice.
     */
    fun flushPendingDelayedSendOnExit() {
        sendDelayCoordinator.flushOnExit()
    }

    private suspend fun flushUnpausedDelayedSendPayloadOnExit(payload: PendingDelayedReplyPayload) {
        val targetThreadId = payload.threadId
        val result =
            runCatching {
                outboundSmsCustodyHandler.sendAndPersistSmsSuspend(
                    recipients = listOf(payload.recipient),
                    body = payload.bodyToSend,
                    subId = payload.subscriptionId,
                )
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        if (result is OutboundSmsResult.Sent) {
            runCatching {
                val resolvedTid =
                    if (targetThreadId > 0L) {
                        targetThreadId
                    } else {
                        resolveBoundOrLookupThreadId(payload.recipient)
                    }
                clearPersistedDraft(
                    threadId = resolvedTid,
                    address = payload.recipient,
                    cancelActiveDraftJobs = false,
                )
            }
        }
    }

    private suspend fun preservePausedDelayedSendDraftOnExit(payload: PendingDelayedReplyPayload) {
        if (payload.draft.isBlank()) return
        runCatching {
            persistReplyDraft(
                threadId = payload.threadId,
                address = payload.recipient,
                draft = payload.draft,
            )
        }.onFailure { if (it is CancellationException) throw it }
    }

    private fun resolveOutboundReplyBody(
        snapshot: ConversationMoveUiState,
        draft: String,
        isMms: Boolean,
    ): String =
        SmsInlineQuoteSupport.composeOutboundReplyBody(
            draft = draft,
            quotedReplyTarget = snapshot.activeQuotedReply,
            activeSignature = snapshot.activeSignature,
            simpleCharactersEnabled = snapshot.simpleCharactersEnabled,
            isMms = isMms,
        )

    private fun sendSmsReply(
        recipient: String,
        draft: String,
        bodyToSend: String = draft,
        subId: Int,
        quickReactionMode: QuickReactionDispatchMode = QuickReactionDispatchMode.NONE,
    ) {
        _uiState.update { it.copy(isSendingReply = true, mmsStatusMessage = null, canRetryReplySend = false) }
        viewModelScope.launch {
            val sendResult =
                runCatching {
                    withContext(ioDispatcher) {
                        outboundSmsCustodyHandler.sendAndPersistSmsSuspend(
                            recipients = listOf(recipient),
                            body = bodyToSend,
                            subId = subId,
                        )
                    }
                }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    OutboundSmsResult.Failed(
                        failedUris = emptyList(),
                        reason = if (error is SecurityException) "permission" else "",
                    )
                }

            applySmsSendOutcome(sendResult, recipient, draft, quickReactionMode = quickReactionMode)
            val resolvedTid = resolveBoundOrLookupThreadId(recipient)
            boundThreadId = resolvedTid
            refreshThreadFromTelephony(recipient, resolvedTid)
            _uiState.update { it.copy(isSendingReply = false) }
        }
    }

    private fun observePromoOptOutState(
        senderAddress: String,
        generation: Long,
    ) {
        promoOptOutObserveJob?.cancel()
        pendingPromoOptOutRetryAction = null
        val store = promoOptOutStore ?: return
        if (senderAddress.isBlank()) return
        promoOptOutObserveJob =
            viewModelScope.launch {
                store
                    .observeOptOut(senderAddress)
                    .catch { emit(null) }
                    .collect { record ->
                        if (bindGeneration.get() != generation) return@collect
                        _uiState.update { it.copy(promoOptOutRecord = record) }
                    }
            }
    }

    fun confirmSendPromoStop() {
        val snapshot = _uiState.value
        val recipient = (boundSenderAddress ?: snapshot.threadHeader.rawSender).trim()
        if (recipient.isEmpty() || snapshot.isGroupMmsThread || snapshot.isVaultOwnedThread) return
        val capability = PromoOptOutClassifier.classifySenderReplyCapability(recipient)
        if (!capability.canSendStopReply || !snapshot.isSmsRoleHeld) {
            confirmLocalPromoMute()
            return
        }
        val subId =
            snapshot.selectedSubscriptionId
                .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
                ?: activeSimProvider.getDefaultSmsSubscriptionId()
        _uiState.update { it.copy(isSendingReply = true, mmsStatusMessage = null) }
        viewModelScope.launch {
            val sendResult = sendPromoStopSmsSuspend(recipient = recipient, subId = subId)
            applyPromoStopSendResultSuspend(recipient = recipient, sendResult = sendResult)
            val resolvedTid = resolveBoundOrLookupThreadId(recipient)
            boundThreadId = resolvedTid
            refreshThreadFromTelephony(recipient, resolvedTid)
            _uiState.update { it.copy(isSendingReply = false) }
        }
    }

    private suspend fun sendPromoStopSmsSuspend(
        recipient: String,
        subId: Int,
    ): OutboundSmsResult =
        runCatching {
            withContext(ioDispatcher) {
                outboundSmsCustodyHandler.sendAndPersistSmsSuspend(
                    recipients = listOf(recipient),
                    body = PromoOptOutClassifier.STOP_SMS_TEXT,
                    subId = subId,
                )
            }
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            OutboundSmsResult.Failed(
                failedUris = emptyList(),
                reason = if (error is SecurityException) "permission" else "",
            )
        }

    private suspend fun applyPromoStopSendResultSuspend(
        recipient: String,
        sendResult: OutboundSmsResult,
    ) {
        when (sendResult) {
            is OutboundSmsResult.Sent -> {
                persistPromoOptOutRecordSuspend(
                    recipient = recipient,
                    mode = PromoOptOutMode.STOP_SMS_SENT,
                    retryActionOnFailure = PromoOptOutRetryAction.SAVE_STOP_OPT_OUT,
                    successMessage =
                        resolveText(
                            R.string.inbox_feedback_promo_stop_sent,
                            "STOP sent and promotional alerts muted locally.",
                        ),
                    failureMessage =
                        resolveText(
                            R.string.inbox_error_promo_stop_sent_save_failed,
                            "STOP SMS was sent, but saving local mute failed. Tap Retry to save.",
                        ),
                )
            }
            is OutboundSmsResult.Failed -> {
                val feedbackMessage =
                    resolveSmsFailureDetailsMessage(sendResult.failureDetails)
                        ?: mapOutboundSmsFailureMessage(
                            rawReason = sendResult.reason,
                            resolveText = { resId, fallback -> resolveText(resId, fallback) },
                        )
                pendingPromoOptOutRetryAction = null
                _uiState.update {
                    it.copy(
                        mmsStatusMessage = feedbackMessage,
                        canRetryReplySend = false,
                        promoOptOutErrorMessage = null,
                    )
                }
            }
        }
    }

    fun confirmLocalPromoMute() {
        val snapshot = _uiState.value
        val recipient = (boundSenderAddress ?: snapshot.threadHeader.rawSender).trim()
        if (recipient.isEmpty() || snapshot.isGroupMmsThread || snapshot.isVaultOwnedThread) return
        viewModelScope.launch {
            persistPromoOptOutRecordSuspend(
                recipient = recipient,
                mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                retryActionOnFailure = PromoOptOutRetryAction.SAVE_LOCAL_MUTE,
                successMessage =
                    resolveText(
                        R.string.inbox_feedback_promo_muted_locally,
                        "Promotional alerts from this sender muted locally.",
                    ),
                failureMessage =
                    resolveText(
                        R.string.inbox_error_promo_mute_save_failed,
                        "Couldn't save local promotional mute. Tap Retry to try again.",
                    ),
            )
        }
    }

    fun undoPromoOptOut() {
        val snapshot = _uiState.value
        val recipient = (boundSenderAddress ?: snapshot.threadHeader.rawSender).trim()
        if (recipient.isEmpty()) return
        viewModelScope.launch {
            val store = promoOptOutStore
            val clearSucceeded =
                if (store == null) {
                    true
                } else {
                    runCatching {
                        withContext(ioDispatcher) {
                            store.clearOptOut(recipient)
                        }
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                    }.isSuccess
                }
            if (clearSucceeded) {
                pendingPromoOptOutRetryAction = null
                _uiState.update {
                    it.copy(
                        promoOptOutRecord = null,
                        promoOptOutErrorMessage = null,
                        actionFeedbackMessage =
                            resolveText(
                                R.string.inbox_feedback_promo_opt_out_undone,
                                "Promotional opt-out removed.",
                            ),
                    )
                }
            } else {
                pendingPromoOptOutRetryAction = PromoOptOutRetryAction.UNDO_OPT_OUT
                _uiState.update {
                    it.copy(
                        actionFeedbackMessage = null,
                        promoOptOutErrorMessage =
                            resolveText(
                                R.string.inbox_error_promo_undo_save_failed,
                                "Couldn't re-enable promotional alerts. Tap Retry to try again.",
                            ),
                    )
                }
            }
        }
    }

    fun onDismissPromoOptOutError() {
        pendingPromoOptOutRetryAction = null
        _uiState.update { current ->
            if (current.promoOptOutErrorMessage == null) {
                current
            } else {
                current.copy(promoOptOutErrorMessage = null)
            }
        }
    }

    fun retryPendingPromoOptOutPersistence(): Boolean {
        val action = pendingPromoOptOutRetryAction ?: return false
        when (action) {
            PromoOptOutRetryAction.SAVE_STOP_OPT_OUT -> {
                val snapshot = _uiState.value
                val recipient = (boundSenderAddress ?: snapshot.threadHeader.rawSender).trim()
                if (recipient.isEmpty()) return false
                viewModelScope.launch {
                    persistPromoOptOutRecordSuspend(
                        recipient = recipient,
                        mode = PromoOptOutMode.STOP_SMS_SENT,
                        retryActionOnFailure = PromoOptOutRetryAction.SAVE_STOP_OPT_OUT,
                        successMessage =
                            resolveText(
                                R.string.inbox_feedback_promo_stop_sent,
                                "STOP sent and promotional alerts muted locally.",
                            ),
                        failureMessage =
                            resolveText(
                                R.string.inbox_error_promo_stop_sent_save_failed,
                                "STOP SMS was sent, but saving local mute failed. Tap Retry to save.",
                            ),
                    )
                }
            }
            PromoOptOutRetryAction.SAVE_LOCAL_MUTE -> confirmLocalPromoMute()
            PromoOptOutRetryAction.UNDO_OPT_OUT -> undoPromoOptOut()
        }
        return true
    }

    private suspend fun persistPromoOptOutRecordSuspend(
        recipient: String,
        mode: PromoOptOutMode,
        retryActionOnFailure: PromoOptOutRetryAction,
        successMessage: String,
        failureMessage: String,
    ) {
        val nowMillis = System.currentTimeMillis()
        val store = promoOptOutStore
        val persisted: PromoOptOutRecord? =
            if (store == null) {
                PromoOptOutRecord(
                    normalizedSenderKey = PromoOptOutClassifier.normalizeSenderKey(recipient),
                    rawSender = recipient,
                    mode = mode,
                    optedOutAtEpochMillis = nowMillis,
                )
            } else {
                runCatching {
                    withContext(ioDispatcher) {
                        store.recordOptOut(
                            senderAddress = recipient,
                            mode = mode,
                            nowMillis = nowMillis,
                        )
                    }
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                }.getOrNull()
            }
        if (persisted != null) {
            pendingPromoOptOutRetryAction = null
            _uiState.update {
                it.copy(
                    promoOptOutRecord = persisted,
                    promoOptOutErrorMessage = null,
                    actionFeedbackMessage = successMessage,
                )
            }
        } else {
            pendingPromoOptOutRetryAction = retryActionOnFailure
            _uiState.update {
                it.copy(
                    actionFeedbackMessage = null,
                    promoOptOutErrorMessage = failureMessage,
                )
            }
        }
    }

    private suspend fun applySmsSendOutcome(
        sendResult: OutboundSmsResult,
        recipient: String,
        draft: String,
        quickReactionMode: QuickReactionDispatchMode = QuickReactionDispatchMode.NONE,
    ) {
        val isQuickReaction = quickReactionMode != QuickReactionDispatchMode.NONE
        when (sendResult) {
            is OutboundSmsResult.Sent -> {
                val resolvedTid = resolveBoundOrLookupThreadId(recipient)
                boundThreadId = resolvedTid
                autoUnarchiveThreadIfNeeded(threadId = resolvedTid, address = recipient)
                if (isQuickReaction) {
                    _uiState.update {
                        it.copy(
                            mmsStatusMessage = null,
                            canRetryReplySend = false,
                            actionFeedbackMessage = resolveQuickReactionFeedback(quickReactionMode),
                        )
                    }
                    return
                }
                clearPersistedDraft(threadId = resolvedTid, address = recipient)
                _replyDraftState.update { current ->
                    if (current.draft == draft) ConversationReplyDraftState() else current
                }
                _uiState.update { current ->
                    if (current.replyDraft == draft || current.replyDraft.isEmpty()) {
                        current.copy(
                            replyDraft = "",
                            activeQuotedReply = null,
                            isDraftSaved = false,
                            forceSmsForLongDraft = false,
                            mmsStatusMessage = null,
                            canRetryReplySend = false,
                        )
                    } else {
                        current.copy(
                            activeQuotedReply = null,
                            forceSmsForLongDraft = false,
                            mmsStatusMessage = null,
                            canRetryReplySend = false,
                        )
                    }
                }
            }
            is OutboundSmsResult.Failed -> {
                val feedbackMessage =
                    resolveSmsFailureDetailsMessage(sendResult.failureDetails)
                        ?: mapOutboundSmsFailureMessage(
                            rawReason = sendResult.reason,
                            resolveText = { resId, fallback -> resolveText(resId, fallback) },
                        )
                _uiState.update {
                    it.copy(
                        mmsStatusMessage = feedbackMessage,
                        canRetryReplySend = !isQuickReaction,
                    )
                }
            }
        }
    }

    private fun canDispatchReply(
        snapshot: ConversationMoveUiState,
        draft: String,
        normalizedSubject: String?,
        recipient: String,
        groupRecipients: List<String>,
    ): Boolean {
        val hasRecipient = if (snapshot.isGroupMmsThread) groupRecipients.isNotEmpty() else recipient.isNotEmpty()
        val hasPayload = draft.isNotBlank() || snapshot.pendingAttachments.isNotEmpty() || normalizedSubject != null
        return hasRecipient && hasPayload && !snapshot.isSendingReply && snapshot.pendingDelayedSend == null && snapshot.isSmsRoleHeld
    }

    private fun resolveGroupReplyRecipients(snapshot: ConversationMoveUiState): List<String> {
        val selfNumbers = collectSelfNumbers(snapshot.availableSims)
        val candidates =
            if (snapshot.groupParticipants.isNotEmpty()) {
                snapshot.groupParticipants.map { it.address }
            } else {
                rawThreadParticipantAddresses
            }
        return ActiveSimProvider.filterOutSelfNumbers(candidates, selfNumbers)
    }

    @Suppress("LongParameterList")
    private fun sendMmsReply(
        recipients: List<String>,
        draft: String,
        attachments: List<DraftMmsAttachment>,
        subId: Int,
        isGroupMms: Boolean,
        quickReactionMode: QuickReactionDispatchMode = QuickReactionDispatchMode.NONE,
        subject: String? = null,
    ) {
        val isQuickReaction = quickReactionMode != QuickReactionDispatchMode.NONE
        val effectiveSubId = if (subId >= 0) subId else SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
        val coordinator = validateMmsSendPreconditions(attachments) ?: return
        val primaryRecipient = boundSenderAddress?.trim()?.takeIf { it.isNotEmpty() } ?: recipients.first()
        _uiState.update { it.copy(isSendingReply = true, mmsStatusMessage = null, canRetryReplySend = false) }
        viewModelScope.launch {
            if (!ensureGroupMmsCarrierSupportedOrReportError(effectiveSubId, isGroupMms || recipients.size > 1)) {
                return@launch
            }
            val inputs = loadStrictMmsAttachmentInputsOrReportError(attachments, draft, subject) ?: return@launch
            val result =
                try {
                    withContext(ioDispatcher) {
                        coordinator.sendMultimediaMessageSuspend(
                            OutboundMmsRequest(
                                recipients = recipients,
                                textBody = draft.takeIf { it.isNotBlank() },
                                attachments = inputs,
                                subject = subject,
                                subscriptionId = effectiveSubId,
                            ),
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    _uiState.update {
                        it.copy(
                            isSendingReply = false,
                            mmsStatusMessage =
                                resolveText(
                                    R.string.inbox_mms_send_failed_preserved,
                                    "Could not send media right now. Your draft and attachments were preserved.",
                                ),
                            canRetryReplySend = !isQuickReaction,
                        )
                    }
                    return@launch
                }
            handleMmsSubmissionResult(result, primaryRecipient, quickReactionMode = quickReactionMode)
        }
    }

    private suspend fun loadStrictMmsAttachmentInputsOrReportError(
        attachments: List<DraftMmsAttachment>,
        draft: String,
        subject: String? = null,
    ): List<com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput>? {
        if (attachments.isEmpty()) {
            if (draft.isBlank() && subject.isNullOrBlank()) {
                reportMmsAttachmentLoadError(
                    message =
                        resolveText(
                            R.string.inbox_mms_empty_payload_error,
                            "Add a message or attachment before sending.",
                        ),
                    canRetry = false,
                )
                return null
            }
            return emptyList()
        }
        val loader = mmsAttachmentUriLoader
        if (loader == null) {
            reportMmsAttachmentLoadError(
                message =
                    resolveText(
                        R.string.inbox_mms_send_unavailable,
                        "Sending media isn't available right now.",
                    ),
                canRetry = false,
            )
            return null
        }
        val loadResult =
            try {
                withContext(ioDispatcher) {
                    loadDraftMmsAttachmentsStrict(attachments, loader)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                reportMmsAttachmentLoadError(
                    message =
                        resolveText(
                            R.string.inbox_mms_read_attachment_failed,
                            "Could not read the selected attachment. Please pick the file again.",
                        ),
                    canRetry = true,
                )
                return null
            }
        return when (loadResult) {
            is StrictMmsAttachmentBatchResult.Failed -> {
                reportMmsAttachmentLoadError(
                    message = loadResult.formatErrorMessage(),
                    canRetry = true,
                )
                null
            }
            is StrictMmsAttachmentBatchResult.Loaded -> loadResult.inputs
        }
    }

    private fun reportMmsAttachmentLoadError(
        message: String,
        canRetry: Boolean,
    ) {
        _uiState.update {
            it.copy(
                isSendingReply = false,
                mmsStatusMessage = message,
                canRetryReplySend = canRetry,
            )
        }
    }

    private suspend fun ensureGroupMmsCarrierSupportedOrReportError(
        effectiveSubId: Int,
        requiresGroupMms: Boolean,
    ): Boolean {
        if (!requiresGroupMms) return true
        val carrierGroupMmsSupported =
            withContext(ioDispatcher) {
                effectiveSendModeCoordinator.resolveCarrierConfig(effectiveSubId).groupMmsEnabled
            }
        if (carrierGroupMmsSupported) return true
        _uiState.update {
            it.copy(
                isSendingReply = false,
                isGroupMmsSupportedByCarrier = false,
                mmsStatusMessage = resolveMmsErrorMessage(MmsErrorMapper.groupMmsUnsupported()),
                canRetryReplySend = false,
            )
        }
        return false
    }

    private fun validateMmsSendPreconditions(attachments: List<DraftMmsAttachment>): MmsTransportCoordinator? {
        if (smsRoleController?.isSmsRoleHeld() == false) {
            _uiState.update {
                it.copy(
                    isSmsRoleHeld = false,
                    mmsStatusMessage = resolveMmsErrorMessage(MmsErrorMapper.defaultSmsRoleRequired()),
                    canRetryReplySend = false,
                )
            }
            return null
        }
        val coordinator = mmsTransportCoordinator
        if (coordinator == null || (attachments.isNotEmpty() && mmsAttachmentUriLoader == null)) {
            _uiState.update {
                it.copy(
                    mmsStatusMessage =
                        resolveText(
                            R.string.inbox_mms_send_unavailable,
                            "Sending media isn't available right now.",
                        ),
                    canRetryReplySend = false,
                )
            }
            return null
        }
        return coordinator
    }

    private suspend fun handleMmsSubmissionResult(
        result: MmsSubmissionResult?,
        primaryRecipient: String,
        quickReactionMode: QuickReactionDispatchMode = QuickReactionDispatchMode.NONE,
    ) {
        val isQuickReaction = quickReactionMode != QuickReactionDispatchMode.NONE
        when (result) {
            null -> {
                _uiState.update {
                    it.copy(
                        isSendingReply = false,
                        mmsStatusMessage =
                            resolveText(
                                R.string.inbox_mms_read_attachment_failed,
                                "Could not read the selected attachment. Please pick the file again.",
                            ),
                        canRetryReplySend = !isQuickReaction,
                    )
                }
            }
            is MmsSubmissionResult.InFlight -> {
                val resolvedTid = resolveBoundOrLookupThreadId(primaryRecipient)
                boundThreadId = resolvedTid
                autoUnarchiveThreadIfNeeded(threadId = resolvedTid, address = primaryRecipient)
                applyInFlightMmsUiUpdate(
                    threadId = resolvedTid,
                    primaryRecipient = primaryRecipient,
                    quickReactionMode = quickReactionMode,
                )
                refreshThreadFromTelephony(primaryRecipient, resolvedTid)
                backgroundInboxSorter?.refreshInboxIfAuthorized()
            }
            is MmsSubmissionResult.Rejected -> {
                _uiState.update {
                    it.copy(
                        isSendingReply = false,
                        mmsStatusMessage = resolveMmsErrorMessage(result.error),
                        canRetryReplySend = !isQuickReaction,
                    )
                }
            }
        }
    }

    private suspend fun applyInFlightMmsUiUpdate(
        threadId: Long,
        primaryRecipient: String,
        quickReactionMode: QuickReactionDispatchMode,
    ) {
        if (quickReactionMode != QuickReactionDispatchMode.NONE) {
            val feedbackText =
                if (quickReactionMode == QuickReactionDispatchMode.REMOVE) {
                    resolveText(R.string.inbox_feedback_reaction_removed, "Reaction removed")
                } else {
                    resolveText(R.string.inbox_feedback_reaction_sent, "Reaction sent")
                }
            _uiState.update {
                it.copy(
                    isSendingReply = false,
                    mmsStatusMessage = null,
                    canRetryReplySend = false,
                    actionFeedbackMessage = feedbackText,
                )
            }
            return
        }
        clearPersistedDraft(threadId = threadId, address = primaryRecipient)
        _replyDraftState.value = ConversationReplyDraftState()
        _uiState.update {
            it.copy(
                replyDraft = "",
                replySubject = "",
                activeQuotedReply = null,
                isSubjectFieldVisible = false,
                subjectRemovalUndoEvent = null,
                forceSmsForLongDraft = false,
                isDraftSaved = false,
                pendingAttachments = emptyList(),
                mmsBudget = null,
                isSendingReply = false,
                mmsStatusMessage = null,
                canRetryReplySend = false,
            )
        }
    }

    private suspend fun resolveBoundOrLookupThreadId(recipient: String): Long =
        if (boundThreadId > 0L) {
            boundThreadId
        } else {
            telephonyThreadRepository.resolveThreadId(recipient) ?: -1L
        }

    fun onRetryMmsDownload(mmsId: Long) {
        val roleHeld = smsRoleController?.isSmsRoleHeld() ?: true
        if (!roleHeld) {
            _uiState.update {
                it.copy(
                    isSmsRoleHeld = false,
                    mmsStatusMessage = resolveMmsErrorMessage(MmsErrorMapper.defaultSmsRoleRequired()),
                )
            }
            return
        }
        val coordinator = mmsTransportCoordinator ?: return
        val messageKey = "mms:$mmsId"
        val meta = _uiState.value.mmsMetaByMessageId[messageKey] ?: return
        val contentLocation = meta.contentLocation?.takeIf { it.isNotBlank() } ?: return
        val transactionId = meta.transactionId.orEmpty()
        val effectiveSubId =
            when {
                meta.subscriptionId >= 0 -> meta.subscriptionId
                _uiState.value.selectedSubscriptionId >= 0 -> _uiState.value.selectedSubscriptionId
                else -> SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
            }

        _uiState.update { current ->
            val updated = current.mmsMetaByMessageId.toMutableMap()
            updated[messageKey] =
                meta.copy(
                    downloadState = MmsDownloadState.DOWNLOADING,
                    errorState = null,
                )
            current.copy(mmsMetaByMessageId = updated, mmsStatusMessage = null)
        }

        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    coordinator.retryDownloadNotification(
                        notificationMmsId = mmsId,
                        contentLocation = contentLocation,
                        transactionId = transactionId,
                        subscriptionId = effectiveSubId,
                    )
                }
            if (result is MmsSubmissionResult.Rejected) {
                applyMmsDownloadRetryFailure(messageKey, meta, result.error)
            } else {
                backgroundInboxSorter?.refreshInboxIfAuthorized()
            }
        }
    }

    private fun applyMmsDownloadRetryFailure(
        messageKey: String,
        meta: MmsMessageMeta,
        error: MmsUiErrorState,
    ) {
        val localizedError = localizeMmsError(error)
        _uiState.update { current ->
            val updated = current.mmsMetaByMessageId.toMutableMap()
            updated[messageKey] =
                meta.copy(
                    downloadState = MmsDownloadState.RETRYABLE_FAILURE,
                    errorState = localizedError,
                )
            current.copy(
                mmsMetaByMessageId = updated,
                mmsStatusMessage = resolveMmsErrorMessage(localizedError),
            )
        }
    }

    fun onRetryFailedMessage(providerUriString: String) {
        val selectedSubId = _uiState.value.selectedSubscriptionId
        val subIdOverride = selectedSubId.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0 }
        retryFailedMessageInternal(providerUriString = providerUriString, subIdOverride = subIdOverride)
    }

    fun onRetryFailedMessageWithSim(
        providerUriString: String,
        subscriptionId: Int,
    ) {
        val subIdOverride = subscriptionId.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0 }
        retryFailedMessageInternal(providerUriString = providerUriString, subIdOverride = subIdOverride)
    }

    private data class ClaimedBatchRetryTarget(
        val entry: FailedSendMessageEntryUiModel,
        val retryKey: String?,
    )

    private fun claimBatchRetryTargets(rawTargets: List<FailedSendMessageEntryUiModel>): List<ClaimedBatchRetryTarget> =
        buildList {
            for (entry in rawTargets) {
                val retryKey = runCatching { entry.providerUri.toUri().toString() }.getOrNull()
                if (retryKey == null || inFlightRetryUris.add(retryKey)) {
                    add(ClaimedBatchRetryTarget(entry = entry, retryKey = retryKey))
                }
            }
        }

    fun retryAllFailedMessages() {
        if (batchRetryJob?.isActive == true || _uiState.value.failedSendSummary.isRetrying) return
        val rawTargets =
            _uiState.value.failedSendSummary.failedMessages
                .asReversed()
        if (rawTargets.isEmpty()) return
        if (!isDefaultSmsRoleCurrentlyHeld()) {
            reportDefaultRoleRequiredForBatchRetry()
            return
        }

        val claimedTargets = claimBatchRetryTargets(rawTargets)
        if (claimedTargets.isEmpty()) return
        val editingUri = _uiState.value.editingFailedMessage?.providerUri
        if (editingUri != null && claimedTargets.any { it.retryKey == editingUri || it.entry.providerUri == editingUri }) {
            clearEditingFailedMessageAndRestoreDraft()
        }

        val expectedGeneration = bindGeneration.get()
        val recipient = boundSenderAddress?.trim().orEmpty()
        val targetThreadId = boundThreadId
        val subIdOverride =
            _uiState.value.selectedSubscriptionId.takeIf {
                it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0
            }

        updateBatchRetryProgress(attempted = 0, total = claimedTargets.size, clearStatus = true)
        var launched = false
        try {
            batchRetryJob =
                viewModelScope.launch {
                    executeBatchRetryLoop(
                        targets = claimedTargets,
                        expectedGeneration = expectedGeneration,
                        recipient = recipient,
                        targetThreadId = targetThreadId,
                        subIdOverride = subIdOverride,
                    )
                }
            launched = true
        } finally {
            if (!launched) {
                claimedTargets.forEach { it.retryKey?.let(inFlightRetryUris::remove) }
            }
        }
    }

    private suspend fun executeBatchRetryLoop(
        targets: List<ClaimedBatchRetryTarget>,
        expectedGeneration: Long,
        recipient: String,
        targetThreadId: Long,
        subIdOverride: Int?,
    ) {
        var succeededCount = 0
        var failedCount = 0
        var lastFailureMessage: String? = null
        var stoppedForMissingRole = false
        try {
            for ((index, target) in targets.withIndex()) {
                if (bindGeneration.get() != expectedGeneration) return
                if (!isDefaultSmsRoleCurrentlyHeld()) {
                    stoppedForMissingRole = true
                    break
                }
                updateBatchRetryProgress(attempted = index + 1, total = targets.size, clearStatus = false)
                val failureMessage =
                    try {
                        retrySingleFailedEntrySuspend(target.entry, subIdOverride)
                    } finally {
                        target.retryKey?.let(inFlightRetryUris::remove)
                    }
                if (failureMessage == null) {
                    succeededCount += 1
                } else {
                    failedCount += 1
                    lastFailureMessage = failureMessage
                }
            }
        } finally {
            targets.forEach { it.retryKey?.let(inFlightRetryUris::remove) }
            finalizeBatchRetry(
                expectedGeneration = expectedGeneration,
                recipient = recipient,
                targetThreadId = targetThreadId,
                totalTargets = targets.size,
                succeededCount = succeededCount,
                failedCount = failedCount,
                lastFailureMessage = lastFailureMessage,
                stoppedForMissingRole = stoppedForMissingRole,
            )
        }
    }

    private fun updateBatchRetryProgress(
        attempted: Int,
        total: Int,
        clearStatus: Boolean,
    ) {
        _uiState.update { current ->
            current.copy(
                mmsStatusMessage = if (clearStatus) null else current.mmsStatusMessage,
                failedSendSummary =
                    current.failedSendSummary.copy(
                        isRetrying = true,
                        retryAttemptedCount = attempted,
                        retryTotalCount = total,
                    ),
            )
        }
    }

    private fun isDefaultSmsRoleCurrentlyHeld(): Boolean = smsRoleController?.isSmsRoleHeld() ?: _uiState.value.isSmsRoleHeld

    private fun reportDefaultRoleRequiredForBatchRetry() {
        val roleMessage =
            resolveText(
                R.string.inbox_failed_send_retry_default_role_required,
                "Set this app as your default SMS app to retry failed messages.",
            )
        _uiState.update { current ->
            current.copy(
                isSmsRoleHeld = false,
                mmsStatusMessage = roleMessage,
            )
        }
    }

    private suspend fun retrySingleFailedEntrySuspend(
        entry: FailedSendMessageEntryUiModel,
        subIdOverride: Int?,
    ): String? {
        val uri = runCatching { entry.providerUri.toUri() }.getOrNull() ?: return "Invalid message URI"
        val mmsId = parseMmsIdFromProviderUri(uri)
        if (entry.isMms || (mmsId != null && mmsId > 0L)) {
            val resolvedMmsId = mmsId ?: return "Invalid MMS URI"
            val coordinator =
                mmsTransportCoordinator
                    ?: return resolveText(
                        R.string.inbox_mms_retry_unavailable,
                        "Retrying this media message isn't available right now.",
                    )
            val result =
                runCatching {
                    withContext(ioDispatcher) {
                        coordinator.retryFailedOutboundMmsSuspend(
                            mmsId = resolvedMmsId,
                            subscriptionIdOverride = subIdOverride,
                        )
                    }
                }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    return error.message.orEmpty().ifBlank { "MMS retry failed" }
                }
            return when (result) {
                is MmsSubmissionResult.InFlight -> null
                is MmsSubmissionResult.Rejected -> {
                    applyOutboundMmsRetryFailure(resolvedMmsId, result.error)
                    resolveMmsErrorMessage(localizeMmsError(result.error))
                }
            }
        }
        val result =
            runCatching {
                withContext(ioDispatcher) {
                    outboundSmsCustodyHandler.retryFailedSmsSuspend(
                        smsUri = uri,
                        subIdOverride = subIdOverride,
                    )
                }
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                OutboundSmsResult.Failed(
                    failedUris = listOf(uri),
                    reason = error.message.orEmpty(),
                )
            }
        return if (result is OutboundSmsResult.Failed) {
            resolveSmsFailureDetailsMessage(result.failureDetails)
                ?: result.reason.ifBlank { "SMS retry failed" }
        } else {
            null
        }
    }

    @Suppress("LongParameterList")
    private suspend fun finalizeBatchRetry(
        expectedGeneration: Long,
        recipient: String,
        targetThreadId: Long,
        totalTargets: Int,
        succeededCount: Int,
        failedCount: Int,
        lastFailureMessage: String?,
        stoppedForMissingRole: Boolean,
    ) {
        if (bindGeneration.get() != expectedGeneration) return
        if (recipient.isNotEmpty() || targetThreadId > 0L) {
            refreshThreadFromTelephony(
                senderAddress = recipient,
                threadId = targetThreadId,
                preserveOlderPages = true,
                expectedGeneration = expectedGeneration,
            )
        }
        backgroundInboxSorter?.refreshInboxIfAuthorized()
        if (bindGeneration.get() != expectedGeneration) return

        val remainingCount = _uiState.value.failedSendSummary.failedCount
        val statusMessage =
            resolveBatchRetryStatusMessage(
                stoppedForMissingRole = stoppedForMissingRole,
                totalTargets = totalTargets,
                succeededCount = succeededCount,
                failedCount = failedCount,
                remainingCount = remainingCount,
                lastFailureMessage = lastFailureMessage,
            )
        _uiState.update { current ->
            current.copy(
                isSmsRoleHeld = if (stoppedForMissingRole) false else current.isSmsRoleHeld,
                mmsStatusMessage = statusMessage,
                failedSendSummary =
                    current.failedSendSummary.copy(
                        isRetrying = false,
                        retryAttemptedCount = 0,
                        retryTotalCount = 0,
                    ),
            )
        }
    }

    @Suppress("LongParameterList")
    private fun resolveBatchRetryStatusMessage(
        stoppedForMissingRole: Boolean,
        totalTargets: Int,
        succeededCount: Int,
        failedCount: Int,
        remainingCount: Int,
        lastFailureMessage: String?,
    ): String? {
        if (stoppedForMissingRole) {
            return resolveText(
                R.string.inbox_failed_send_retry_default_role_required,
                "Set this app as your default SMS app to retry failed messages.",
            )
        }
        val effectiveFailed = maxOf(failedCount, remainingCount)
        if (effectiveFailed <= 0) return null
        if (totalTargets <= 1 && !lastFailureMessage.isNullOrBlank()) {
            return lastFailureMessage
        }
        return resolveQuantityText(
            resId = R.plurals.inbox_failed_send_retry_partial_failure,
            quantity = effectiveFailed,
            fallback =
                if (effectiveFailed == 1) {
                    "Retried $succeededCount of $totalTargets messages. 1 message still failed to send."
                } else {
                    "Retried $succeededCount of $totalTargets messages. $effectiveFailed messages still failed to send."
                },
            effectiveFailed,
            succeededCount,
            totalTargets,
        )
    }

    private fun launchTrackedSingleRetry(
        retryKey: String,
        onBeforeLaunch: () -> Unit,
        block: suspend () -> Unit,
    ) {
        if (!inFlightRetryUris.add(retryKey)) return
        var launched = false
        try {
            onBeforeLaunch()
            viewModelScope.launch {
                try {
                    block()
                } finally {
                    inFlightRetryUris.remove(retryKey)
                }
            }
            launched = true
        } finally {
            if (!launched) {
                inFlightRetryUris.remove(retryKey)
            }
        }
    }

    private fun retryFailedMessageInternal(
        providerUriString: String,
        subIdOverride: Int?,
        bodyOverride: String? = null,
    ) {
        val uri = runCatching { providerUriString.toUri() }.getOrNull() ?: return
        val retryKey = uri.toString()
        clearEditingIfConcurrentRetry(retryKey, bodyOverride)
        val recipient = boundSenderAddress?.trim().orEmpty()
        val mmsId = parseMmsIdFromProviderUri(uri)

        if (mmsId != null && mmsId > 0L) {
            retryFailedOutboundMmsMessage(mmsId, retryKey, subIdOverride, recipient)
            return
        }

        val isEditedRetry = bodyOverride != null
        launchTrackedSingleRetry(
            retryKey = retryKey,
            onBeforeLaunch = {
                updateSmsOutboundRetryStatus(
                    retryKey = retryKey,
                    status = OutboundMessageStatus.SENDING,
                    failureDetails = null,
                    statusMessage = null,
                    isSendingReplyOverride = if (isEditedRetry) true else null,
                )
            },
        ) {
            executeTrackedSmsRetry(
                uri = uri,
                retryKey = retryKey,
                subIdOverride = subIdOverride,
                bodyOverride = bodyOverride,
                recipient = recipient,
            )
        }
    }

    private suspend fun executeTrackedSmsRetry(
        uri: Uri,
        retryKey: String,
        subIdOverride: Int?,
        bodyOverride: String?,
        recipient: String,
    ) {
        val isEditedRetry = bodyOverride != null
        try {
            val result =
                runCatching {
                    withContext(ioDispatcher) {
                        outboundSmsCustodyHandler.retryFailedSmsSuspend(
                            smsUri = uri,
                            subIdOverride = subIdOverride,
                            bodyOverride = bodyOverride,
                        )
                    }
                }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    OutboundSmsResult.Failed(
                        failedUris = listOf(uri),
                        reason = error.message.orEmpty(),
                    )
                }
            if (isEditedRetry) {
                _uiState.update { it.copy(isSendingReply = false) }
                val bodyPersisted =
                    result is OutboundSmsResult.Sent ||
                        (result is OutboundSmsResult.Failed && result.persistedBodyOverride)
                if (bodyPersisted && isEditingProviderUri(retryKey)) {
                    clearEditingFailedMessageAndRestoreDraft()
                }
            }
            if (result is OutboundSmsResult.Failed) {
                val failureMessage =
                    resolveSmsFailureDetailsMessage(result.failureDetails)
                        ?: result.reason
                updateSmsOutboundRetryStatus(
                    retryKey = retryKey,
                    status = OutboundMessageStatus.FAILED,
                    failureDetails = result.failureDetails,
                    statusMessage = failureMessage,
                )
            }
            if (recipient.isNotEmpty()) {
                refreshThreadFromTelephony(recipient, boundThreadId)
            }
            backgroundInboxSorter?.refreshInboxIfAuthorized()
        } finally {
            if (isEditedRetry && _uiState.value.isSendingReply) {
                _uiState.update { it.copy(isSendingReply = false) }
            }
        }
    }

    private fun isEditingProviderUri(retryKey: String): Boolean {
        val activeUri = _uiState.value.editingFailedMessage?.providerUri ?: return false
        return activeUri == retryKey || runCatching { activeUri.toUri().toString() }.getOrNull() == retryKey
    }

    private fun updateSmsOutboundRetryStatus(
        retryKey: String,
        status: OutboundMessageStatus,
        failureDetails: SmsSendFailureDetails?,
        statusMessage: String?,
        isSendingReplyOverride: Boolean? = null,
    ) {
        _uiState.update { current ->
            val updatedOutbound = current.outboundMetaByMessageId.toMutableMap()
            var changed = false
            for ((msgId, existing) in updatedOutbound) {
                if (existing.providerUri == retryKey) {
                    updatedOutbound[msgId] =
                        existing.copy(
                            status = status,
                            smsFailureDetails =
                                if (status == OutboundMessageStatus.FAILED) {
                                    failureDetails ?: existing.smsFailureDetails
                                } else {
                                    null
                                },
                        )
                    changed = true
                }
            }
            current.copy(
                outboundMetaByMessageId = if (changed) updatedOutbound else current.outboundMetaByMessageId,
                mmsStatusMessage = statusMessage,
                isSendingReply = isSendingReplyOverride ?: current.isSendingReply,
            )
        }
    }

    private fun markOutboundMmsRetrySending(mmsId: Long) {
        val messageKey = "mms:$mmsId"
        _uiState.update { current ->
            val updatedOutbound = current.outboundMetaByMessageId.toMutableMap()
            updatedOutbound[messageKey]?.let { existing ->
                updatedOutbound[messageKey] = existing.copy(status = OutboundMessageStatus.SENDING)
            }
            val updatedMms = current.mmsMetaByMessageId.toMutableMap()
            updatedMms[messageKey]?.let { existing ->
                updatedMms[messageKey] = existing.copy(errorState = null)
            }
            current.copy(
                outboundMetaByMessageId = updatedOutbound,
                mmsMetaByMessageId = updatedMms,
                mmsStatusMessage = null,
            )
        }
    }

    private fun retryFailedOutboundMmsMessage(
        mmsId: Long,
        retryKey: String,
        subIdOverride: Int?,
        recipient: String,
    ) {
        if (retryKey in inFlightRetryUris) return
        val roleHeld = smsRoleController?.isSmsRoleHeld() ?: true
        if (!roleHeld) {
            _uiState.update { it.copy(isSmsRoleHeld = false) }
            applyOutboundMmsRetryFailure(mmsId, MmsErrorMapper.defaultSmsRoleRequired())
            return
        }
        val coordinator = mmsTransportCoordinator
        if (coordinator == null) {
            _uiState.update {
                it.copy(
                    mmsStatusMessage =
                        resolveText(
                            R.string.inbox_mms_retry_unavailable,
                            "Retrying this media message isn't available right now.",
                        ),
                )
            }
            return
        }

        launchTrackedSingleRetry(
            retryKey = retryKey,
            onBeforeLaunch = { markOutboundMmsRetrySending(mmsId) },
        ) {
            val result =
                withContext(ioDispatcher) {
                    coordinator.retryFailedOutboundMmsSuspend(
                        mmsId = mmsId,
                        subscriptionIdOverride = subIdOverride,
                    )
                }
            when (result) {
                is MmsSubmissionResult.InFlight -> {
                    if (recipient.isNotEmpty()) {
                        refreshThreadFromTelephony(recipient, boundThreadId)
                    }
                    backgroundInboxSorter?.refreshInboxIfAuthorized()
                }
                is MmsSubmissionResult.Rejected -> {
                    applyOutboundMmsRetryFailure(mmsId, result.error)
                }
            }
        }
    }

    private fun applyOutboundMmsRetryFailure(
        mmsId: Long,
        error: MmsUiErrorState,
    ) {
        val localizedError = localizeMmsError(error)
        val messageKey = "mms:$mmsId"
        _uiState.update { current ->
            val updatedOutbound = current.outboundMetaByMessageId.toMutableMap()
            updatedOutbound[messageKey]?.let { existing ->
                updatedOutbound[messageKey] = existing.copy(status = OutboundMessageStatus.FAILED)
            }
            val updatedMms = current.mmsMetaByMessageId.toMutableMap()
            val existingMms = updatedMms[messageKey]
            updatedMms[messageKey] =
                existingMms?.copy(errorState = localizedError)
                    ?: MmsMessageMeta(
                        mmsId = mmsId,
                        parts = emptyList(),
                        errorState = localizedError,
                    )
            current.copy(
                outboundMetaByMessageId = updatedOutbound,
                mmsMetaByMessageId = updatedMms,
                mmsStatusMessage = resolveMmsErrorMessage(localizedError),
            )
        }
    }

    private fun parseMmsIdFromProviderUri(uri: Uri): Long? {
        if (!"mms".equals(uri.authority, ignoreCase = true)) return null
        return uri.lastPathSegment?.toLongOrNull()
    }

    private fun resolveMessageCustomFolderName(
        targetItem: EvaluatedSmsMessage?,
        fallback: String?,
    ): String? =
        targetItem
            ?.decision
            ?.customFolderName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: targetItem
                ?.decision
                ?.whyIsThisHere
                ?.appliedScopedRule
                ?.customFolderName
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            ?: fallback?.trim()?.takeIf { it.isNotEmpty() }

    private suspend fun persistCustomFolderIfNeeded(
        folderName: String?,
        nowMillis: Long,
    ) {
        val trimmed = folderName?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val dao = customFolderDao ?: return
        val normalized = trimmed.lowercase(Locale.ROOT)
        val existing = dao.getByNormalizedName(normalized)
        val sortOrder =
            existing?.sortOrder ?: ((dao.getAllFolders().maxOfOrNull { it.sortOrder } ?: -1) + 1)
        dao.upsertFolder(
            CustomFolderEntity(
                folderId = existing?.folderId ?: "folder_${UUID.randomUUID().toString().take(8)}",
                displayName = existing?.displayName?.takeIf { it.isNotBlank() } ?: trimmed,
                normalizedName = normalized,
                createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowMillis,
                updatedAtEpochMillis = nowMillis,
                iconKey = existing?.iconKey,
                accentColorKey = existing?.accentColorKey,
                sortOrder = sortOrder,
            ),
        )
    }

    private fun openMessageSheet(
        messageId: String,
        mode: ActiveSheetMode,
    ) {
        _uiState.update { current ->
            val targetItem = current.messages.firstOrNull { it.sms.messageId == messageId }
            val existingScope =
                targetItem
                    ?.decision
                    ?.whyIsThisHere
                    ?.appliedScopedRule
                    ?.scope
                    ?: RuleScope.SIMILAR_MESSAGES
            current.copy(
                selectedMessageId = messageId,
                selectedDestination = targetItem?.decision?.category ?: SmsCategory.PROMOTIONS,
                selectedScope = existingScope,
                selectedCustomFolderName =
                    resolveMessageCustomFolderName(
                        targetItem = targetItem,
                        fallback = current.selectedCustomFolderName,
                    ),
                activeSheetMode = mode,
            )
        }
    }

    fun openMessageActionBar(messageId: String) {
        openMessageSheet(messageId = messageId, mode = ActiveSheetMode.MESSAGE_ACTION_BAR)
    }

    fun openMessageActions(messageId: String) {
        openMessageSheet(messageId = messageId, mode = ActiveSheetMode.MESSAGE_ACTIONS)
    }

    fun openMoveRuleForSelectedMessage() {
        val selectedId = _uiState.value.selectedMessageId ?: return
        selectMessageForMove(selectedId)
    }

    fun openMoveAndSetRuleFromActions() {
        _uiState.update { it.copy(activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE) }
    }

    fun toggleStarMessage(messageId: String) {
        val currentlyStarred = messageId in _uiState.value.starredMessageIds
        _uiState.update { current ->
            val nextSet =
                if (currentlyStarred) {
                    current.starredMessageIds - messageId
                } else {
                    current.starredMessageIds + messageId
                }
            current.copy(starredMessageIds = nextSet)
        }
        val dao = starredMessageDao ?: return
        viewModelScope.launch(ioDispatcher) {
            if (currentlyStarred) {
                dao.unstar(messageId)
            } else {
                dao.star(
                    StarredMessageEntity(
                        messageId = messageId,
                        starredAtEpochMillis = System.currentTimeMillis(),
                    ),
                )
            }
        }
    }

    fun enterSelectionMode() {
        _uiState.update { current ->
            if (current.selectedMessageIds.isNotEmpty() || current.messages.isEmpty()) {
                current
            } else {
                val targetId =
                    current.messages
                        .last()
                        .sms.messageId
                current.copy(
                    selectedMessageIds = setOf(targetId),
                    activeSheetMode = ActiveSheetMode.NONE,
                )
            }
        }
    }

    fun toggleMessageSelection(messageId: String) {
        _uiState.update { current ->
            val nextSelected =
                if (messageId in current.selectedMessageIds) {
                    current.selectedMessageIds - messageId
                } else {
                    current.selectedMessageIds + messageId
                }
            current.copy(
                selectedMessageIds = nextSelected,
                activeSheetMode = if (nextSelected.isNotEmpty()) ActiveSheetMode.NONE else current.activeSheetMode,
            )
        }
    }

    fun selectAllMessages() {
        _uiState.update { current ->
            val allIds = current.messages.map { it.sms.messageId }.toSet()
            val nextSelected = if (allIds.isNotEmpty() && current.selectedMessageIds == allIds) emptySet() else allIds
            current.copy(
                selectedMessageIds = nextSelected,
                activeSheetMode = if (nextSelected.isNotEmpty()) ActiveSheetMode.NONE else current.activeSheetMode,
            )
        }
    }

    fun clearMessageSelection() {
        _uiState.update { it.copy(selectedMessageIds = emptySet()) }
    }

    fun batchToggleStarSelectedMessages() {
        val snapshot = _uiState.value
        val selectedIds = snapshot.selectedMessageIds
        if (selectedIds.isEmpty()) return
        val applyStarred = !selectedIds.all { it in snapshot.starredMessageIds }
        val count = selectedIds.size
        val summary =
            if (applyStarred) {
                resolveQuantityText(
                    resId = R.plurals.inbox_batch_starred_summary,
                    quantity = count,
                    fallback = if (count == 1) "Starred 1 message" else "Starred $count messages",
                    count,
                )
            } else {
                resolveQuantityText(
                    resId = R.plurals.inbox_batch_unstarred_summary,
                    quantity = count,
                    fallback =
                        if (count == 1) "Removed star from 1 message" else "Removed star from $count messages",
                    count,
                )
            }
        _uiState.update { current ->
            val nextStarred =
                if (applyStarred) {
                    current.starredMessageIds + selectedIds
                } else {
                    current.starredMessageIds - selectedIds
                }
            current.copy(
                starredMessageIds = nextStarred,
                selectedMessageIds = emptySet(),
                pendingUndoAction =
                    ConversationUndoAction.BatchStar(
                        messageIds = selectedIds,
                        appliedStarred = applyStarred,
                        summaryMessage = summary,
                    ),
            )
        }
        persistBatchStarState(messageIds = selectedIds, starred = applyStarred)
    }

    fun deleteSelectedMessages(onPersistDelete: ((List<EvaluatedSmsMessage>) -> Unit)? = null) {
        val snapshot = _uiState.value
        val selectedIds = snapshot.selectedMessageIds
        if (selectedIds.isEmpty()) return
        val deletedMessages = snapshot.messages.filter { it.sms.messageId in selectedIds }
        if (deletedMessages.isEmpty()) {
            clearMessageSelection()
            return
        }
        val count = deletedMessages.size
        val summary =
            resolveQuantityText(
                resId = R.plurals.inbox_batch_deleted_summary,
                quantity = count,
                fallback = if (count == 1) "Deleted 1 message" else "Deleted $count messages",
                count,
            )
        val deletedPinnedIds = snapshot.pinnedMessages.map { it.messageId }.filter { it in selectedIds }
        if ((pendingJumpTarget as? PendingJumpTarget.PinnedMessage)?.targetId in selectedIds ||
            (pendingJumpTarget as? PendingJumpTarget.FailedMessage)?.targetId in selectedIds
        ) {
            pendingJumpTarget = null
        }
        if (_uiState.value.editingFailedMessage?.messageId in selectedIds) {
            clearEditingFailedMessageAndRestoreDraft()
        }
        _uiState.update { current ->
            val updatedPins =
                if (deletedPinnedIds.isNotEmpty()) {
                    current.pinnedMessages.filterNot { it.messageId in selectedIds }
                } else {
                    current.pinnedMessages
                }
            current.copy(
                messages = current.messages.filterNot { it.sms.messageId in selectedIds },
                selectedMessageIds = emptySet(),
                pinnedMessages = updatedPins,
                activePinnedMessageIndex =
                    resolveNextActivePinnedIndex(current.pinnedMessages, current.activePinnedMessageIndex, updatedPins),
                failedSendSummary =
                    current.failedSendSummary.copy(
                        failedMessages =
                            current.failedSendSummary.failedMessages.filterNot { it.messageId in selectedIds },
                        activeViewIndex = -1,
                    ),
                pendingUndoAction =
                    ConversationUndoAction.BatchDelete(
                        deletedMessages = deletedMessages,
                        summaryMessage = summary,
                    ),
            )
        }
        for (deletedPinnedId in deletedPinnedIds) {
            clearStalePinnedMessageAsync(threadId = boundThreadId, messageId = deletedPinnedId)
        }
        onPersistDelete?.invoke(deletedMessages)
    }

    fun undoLastAction(onPersistUndoDelete: ((List<EvaluatedSmsMessage>) -> Unit)? = null) {
        val action = _uiState.value.pendingUndoAction ?: return
        when (action) {
            is ConversationUndoAction.BatchStar -> {
                val restoredStarred = !action.appliedStarred
                _uiState.update { current ->
                    val nextStarred =
                        if (restoredStarred) {
                            current.starredMessageIds + action.messageIds
                        } else {
                            current.starredMessageIds - action.messageIds
                        }
                    current.copy(
                        starredMessageIds = nextStarred,
                        pendingUndoAction = null,
                    )
                }
                persistBatchStarState(messageIds = action.messageIds, starred = restoredStarred)
            }

            is ConversationUndoAction.BatchDelete -> {
                _uiState.update { current ->
                    val existingIds = current.messages.map { it.sms.messageId }.toSet()
                    val restored =
                        (current.messages + action.deletedMessages.filterNot { it.sms.messageId in existingIds })
                            .sortedBy { it.sms.timestampEpochMs }
                    current.copy(
                        messages = restored,
                        pendingUndoAction = null,
                    )
                }
                onPersistUndoDelete?.invoke(action.deletedMessages)
            }
        }
    }

    fun dismissPendingUndoAction() {
        _uiState.update { it.copy(pendingUndoAction = null) }
    }

    private fun persistBatchStarState(
        messageIds: Set<String>,
        starred: Boolean,
    ) {
        val dao = starredMessageDao ?: return
        if (messageIds.isEmpty()) return
        viewModelScope.launch(ioDispatcher) {
            val now = System.currentTimeMillis()
            if (starred) {
                dao.starAll(
                    messageIds.map { messageId ->
                        StarredMessageEntity(
                            messageId = messageId,
                            starredAtEpochMillis = now,
                        )
                    },
                )
            } else {
                dao.unstarAll(messageIds.toList())
            }
        }
    }

    fun refreshThreadAfterMutation() {
        val sender = boundSenderAddress.orEmpty()
        val tid = boundThreadId
        _uiState.update { it.copy(activeSheetMode = ActiveSheetMode.NONE) }
        viewModelScope.launch {
            val loaded = refreshThreadFromTelephony(senderAddress = sender, threadId = tid)
            if (!loaded) {
                _uiState.update { it.copy(messages = emptyList()) }
            }
            backgroundInboxSorter?.refreshInboxIfAuthorized()
        }
    }

    fun selectMessageForMove(messageId: String) {
        openMessageSheet(messageId = messageId, mode = ActiveSheetMode.MOVE_AND_SET_RULE)
    }

    fun selectDestination(category: SmsCategory) {
        _uiState.update { current ->
            current.copy(
                selectedDestination = category,
                showCustomFolderDialog = category == SmsCategory.CUSTOM_FOLDER,
            )
        }
    }

    fun selectCustomFolder(folderName: String) {
        val trimmed = folderName.trim()
        if (validateCustomFolderName(trimmed) != null) return
        val now = System.currentTimeMillis()
        var canonicalName = trimmed
        _uiState.update { current ->
            val existingMatch = current.customFolders.firstOrNull { it.equals(trimmed, ignoreCase = true) }
            canonicalName = existingMatch ?: trimmed
            val updatedList = (current.customFolders + canonicalName).distinctBy { it.lowercase(Locale.ROOT) }
            val updatedOptions = mergeCustomFolderOption(current.customFolderOptions, canonicalName)
            current.copy(
                selectedDestination = SmsCategory.CUSTOM_FOLDER,
                selectedCustomFolderName = canonicalName,
                customFolders = updatedList,
                customFolderOptions = updatedOptions,
                showCustomFolderDialog = false,
            )
        }
        customFolderDao?.let {
            viewModelScope.launch(ioDispatcher) {
                persistCustomFolderIfNeeded(canonicalName, now)
            }
        }
    }

    fun dismissCustomFolderDialog() {
        _uiState.update { it.copy(showCustomFolderDialog = false) }
    }

    fun showActionFeedback(message: String) {
        _uiState.update { it.copy(actionFeedbackMessage = message) }
    }

    fun dismissActionFeedback() {
        _uiState.update { it.copy(actionFeedbackMessage = null) }
    }

    fun selectScope(scope: RuleScope) {
        if (scope != RuleScope.SIMILAR_MESSAGES && scope != RuleScope.ALL_NON_OTP) return
        _uiState.update { it.copy(selectedScope = scope) }
    }

    fun openWhyIsThisHere() {
        _uiState.update { it.copy(activeSheetMode = ActiveSheetMode.WHY_IS_THIS_HERE) }
    }

    fun openGroupParticipantsSheet() {
        _uiState.update { current ->
            if (current.isGroupMmsThread || current.groupParticipants.isNotEmpty()) {
                current.copy(activeSheetMode = ActiveSheetMode.GROUP_PARTICIPANTS)
            } else {
                current
            }
        }
    }

    fun openEditRuleSheet() {
        _uiState.update { current ->
            val existingRule =
                current.selectedItem
                    ?.decision
                    ?.whyIsThisHere
                    ?.appliedScopedRule
            current.copy(
                selectedDestination =
                    existingRule?.targetCategory
                        ?: current.selectedItem?.decision?.category
                        ?: SmsCategory.PROMOTIONS,
                selectedScope = existingRule?.scope ?: RuleScope.SIMILAR_MESSAGES,
                selectedCustomFolderName =
                    resolveMessageCustomFolderName(
                        targetItem = current.selectedItem,
                        fallback = existingRule?.customFolderName ?: current.selectedCustomFolderName,
                    ),
                activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
            )
        }
    }

    fun dismissSheet() {
        _uiState.update {
            it.copy(
                activeSheetMode = ActiveSheetMode.NONE,
                showCustomFolderDialog = false,
            )
        }
    }

    fun applyScopedMove(onRulesUpdated: () -> Unit = {}) {
        applyMove(
            scopeOverride = null,
            updateExistingRule = true,
            onRulesUpdated = onRulesUpdated,
        )
    }

    private fun mergeCustomFolderName(
        existing: List<String>,
        folder: String?,
    ): List<String> =
        if (folder != null) {
            (existing + folder).distinctBy { name -> name.lowercase(Locale.ROOT) }
        } else {
            existing
        }

    private fun mergeCustomFolderOption(
        existing: List<CustomFolderPresentation>,
        folder: String?,
    ): List<CustomFolderPresentation> =
        if (folder != null) {
            (existing + CustomFolderPresentation(displayName = folder))
                .distinctBy { option -> option.displayName.lowercase(Locale.ROOT) }
        } else {
            existing
        }

    fun applyJustThisMessageMove(onRulesUpdated: () -> Unit = {}) {
        applyMove(
            scopeOverride = RuleScope.JUST_THIS_MESSAGE,
            updateExistingRule = false,
            onRulesUpdated = onRulesUpdated,
        )
    }

    private fun applyMove(
        scopeOverride: RuleScope?,
        updateExistingRule: Boolean,
        onRulesUpdated: () -> Unit,
    ) {
        val current = _uiState.value
        val anchor = current.selectedItem ?: return
        val resolvedCustomFolder =
            if (current.selectedDestination == SmsCategory.CUSTOM_FOLDER) {
                val chosen =
                    resolveMessageCustomFolderName(
                        targetItem = anchor,
                        fallback = current.selectedCustomFolderName,
                    ).orEmpty()
                if (chosen.isEmpty()) {
                    _uiState.update { it.copy(showCustomFolderDialog = true) }
                    return
                }
                chosen
            } else {
                null
            }
        val existingRuleId =
            if (updateExistingRule) {
                anchor.decision.whyIsThisHere.appliedScopedRule
                    ?.ruleId
            } else {
                null
            }
        val expectedGeneration = bindGeneration.get()
        viewModelScope.launch {
            val evaluated =
                withContext(ioDispatcher) {
                    persistCustomFolderIfNeeded(resolvedCustomFolder, System.currentTimeMillis())
                    scopedInboxRepository.applyMoveDecision(
                        anchorSms = anchor.sms,
                        targetCategory = current.selectedDestination,
                        scope = scopeOverride ?: current.selectedScope,
                        customFolderName = resolvedCustomFolder,
                        existingRuleIdToUpdate = existingRuleId,
                    )
                    reEvaluateCurrentMessagesAfterRuleChange(
                        expectedGeneration = expectedGeneration,
                        clearCacheBeforeEval = true,
                    )
                } ?: return@launch
            if (bindGeneration.get() != expectedGeneration) return@launch
            _uiState.update {
                it.copy(
                    messages = evaluated,
                    customFolders = mergeCustomFolderName(it.customFolders, resolvedCustomFolder),
                    customFolderOptions = mergeCustomFolderOption(it.customFolderOptions, resolvedCustomFolder),
                    selectedCustomFolderName = resolvedCustomFolder ?: it.selectedCustomFolderName,
                    activeSheetMode = ActiveSheetMode.NONE,
                    showCustomFolderDialog = false,
                )
            }
            onRulesUpdated()
        }
    }

    fun removeRule(
        ruleId: String,
        onRulesUpdated: () -> Unit = {},
    ) {
        val expectedGeneration = bindGeneration.get()
        viewModelScope.launch {
            val evaluated =
                withContext(ioDispatcher) {
                    scopedInboxRepository.deleteScopedRule(ruleId)
                    reEvaluateCurrentMessagesAfterRuleChange(
                        expectedGeneration = expectedGeneration,
                        clearCacheBeforeEval = false,
                    )
                } ?: return@launch
            if (bindGeneration.get() != expectedGeneration) return@launch
            _uiState.update {
                it.copy(
                    messages = evaluated,
                    activeSheetMode = ActiveSheetMode.WHY_IS_THIS_HERE,
                )
            }
            onRulesUpdated()
        }
    }

    private suspend fun reEvaluateCurrentMessagesAfterRuleChange(
        expectedGeneration: Long,
        clearCacheBeforeEval: Boolean,
    ): List<EvaluatedSmsMessage>? {
        val incomingSnapshot =
            evaluationMutex.withLock {
                if (bindGeneration.get() != expectedGeneration) return@withLock null
                if (clearCacheBeforeEval) {
                    evaluatedCacheByMessageId.clear()
                }
                currentIncomingMessages.toList()
            } ?: return null
        val reEvaluated = evaluateAndEnrichBatch(incomingSnapshot)
        return evaluationMutex.withLock {
            if (bindGeneration.get() != expectedGeneration) return@withLock null
            updateEvaluatedCache(reEvaluated)
            reEvaluated
        }
    }

    fun openMessageDetails(messageId: String? = null) {
        _uiState.update { current ->
            val targetId =
                messageId ?: current.selectedMessageId ?: current.messages
                    .lastOrNull()
                    ?.sms
                    ?.messageId
            if (targetId == null) {
                current
            } else {
                current.copy(
                    selectedMessageId = targetId,
                    activeSheetMode = ActiveSheetMode.MESSAGE_DETAILS,
                )
            }
        }
    }

    private data class ThreadGalleryExtractionFlags(
        val isSavedContact: Boolean,
        val hasPhishingBanner: Boolean,
        val starredMessageIds: Set<String>,
    )

    fun openThreadGallery() {
        ThreadGalleryImageCacheErasureHook.ensureRegistered()
        val expectedGeneration = bindGeneration.get()
        val targetThreadId = boundThreadId
        val targetSender = boundSenderAddress.orEmpty()
        val snapshot = _uiState.value
        val extractionFlags =
            ThreadGalleryExtractionFlags(
                isSavedContact =
                    !snapshot.contactDisplayName.isNullOrBlank() || !snapshot.contactLookupKey.isNullOrBlank(),
                hasPhishingBanner = snapshot.messages.any { it.decision.phishingBanner != null },
                starredMessageIds = snapshot.starredMessageIds,
            )
        val cachedRecords = loadedThreadRecords.toList()
        galleryLoadJob?.cancel()
        gallerySizeEnrichmentJob?.cancel()

        if (!hasMoreOlderMessages && cachedRecords.isNotEmpty()) {
            _uiState.update {
                it.copy(
                    isThreadGalleryOpen = true,
                    isThreadGalleryLoading = true,
                    isThreadGalleryEnrichingSizes = false,
                )
            }
            galleryLoadJob =
                viewModelScope.launch {
                    val seeded =
                        withContext(ioDispatcher) {
                            if (bindGeneration.get() != expectedGeneration) return@withContext null
                            extractAndSeedThreadGalleryContent(
                                allRecords = cachedRecords,
                                flags = extractionFlags,
                            )
                        } ?: return@launch
                    applySeededThreadGalleryContent(expectedGeneration, seeded)
                }
            return
        }

        loadUncachedThreadGallery(
            expectedGeneration = expectedGeneration,
            targetThreadId = targetThreadId,
            targetSender = targetSender,
            fallbackRecords = cachedRecords,
            extractionFlags = extractionFlags,
        )
    }

    private fun loadUncachedThreadGallery(
        expectedGeneration: Long,
        targetThreadId: Long,
        targetSender: String,
        fallbackRecords: List<ThreadSmsRecord>,
        extractionFlags: ThreadGalleryExtractionFlags,
    ) {
        _uiState.update {
            it.copy(
                isThreadGalleryOpen = true,
                isThreadGalleryLoading = true,
                isThreadGalleryEnrichingSizes = false,
            )
        }
        galleryLoadJob =
            viewModelScope.launch {
                val seeded =
                    withContext(ioDispatcher) {
                        val allRecords =
                            runCatching {
                                telephonyThreadRepository
                                    .loadMessagesPageForThread(
                                        threadId = targetThreadId,
                                        fallbackAddress = targetSender,
                                        pageSize = THREAD_GALLERY_MAX_MESSAGES,
                                    ).records
                            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(fallbackRecords)
                        if (bindGeneration.get() != expectedGeneration) return@withContext null
                        val resolvedStarredIds =
                            starredMessageDao?.let { dao ->
                                runCatching {
                                    dao.getStarredMessageIdsFor(allRecords.map { it.stableMessageId })
                                }.onFailure { if (it is CancellationException) throw it }
                                    .getOrDefault(extractionFlags.starredMessageIds)
                            } ?: extractionFlags.starredMessageIds
                        if (bindGeneration.get() != expectedGeneration) return@withContext null
                        extractAndSeedThreadGalleryContent(
                            allRecords = allRecords,
                            flags = extractionFlags.copy(starredMessageIds = resolvedStarredIds),
                        )
                    } ?: return@launch
                applySeededThreadGalleryContent(expectedGeneration, seeded)
            }
    }

    private fun applySeededThreadGalleryContent(
        expectedGeneration: Long,
        seeded: ThreadGalleryContent,
    ) {
        if (bindGeneration.get() != expectedGeneration) return
        val needsEnrichment = hasMissingGalleryPartSizes(seeded)
        var shouldEnrich = false
        _uiState.update { current ->
            if (!current.isThreadGalleryOpen) {
                shouldEnrich = false
                current
            } else {
                shouldEnrich = needsEnrichment
                current.copy(
                    isThreadGalleryLoading = false,
                    isThreadGalleryEnrichingSizes = needsEnrichment,
                    threadGalleryContent = seeded,
                )
            }
        }
        if (shouldEnrich) {
            launchGallerySizeEnrichment(expectedGeneration, seeded)
        }
    }

    private fun extractAndSeedThreadGalleryContent(
        allRecords: List<ThreadSmsRecord>,
        flags: ThreadGalleryExtractionFlags,
    ): ThreadGalleryContent {
        val extracted =
            ThreadGalleryExtractor.extractFromRecords(
                records = allRecords,
                isSavedContact = flags.isSavedContact,
                hasPhishingBanner = flags.hasPhishingBanner,
                starredMessageIds = flags.starredMessageIds,
            )
        val seededMedia =
            extracted.media.map { item ->
                val cachedSize = item.sizeBytes ?: galleryPartSizeCache.get(item.part.partUri.toString())
                if (cachedSize != null) item.copy(sizeBytes = cachedSize) else item
            }
        val seededFiles =
            extracted.files.map { item ->
                val cachedSize = item.sizeBytes ?: galleryPartSizeCache.get(item.part.partUri.toString())
                if (cachedSize != null) item.copy(sizeBytes = cachedSize) else item
            }
        val summary = ThreadGalleryStorageHelpers.computeStorageSummary(media = seededMedia, files = seededFiles)
        return extracted.copy(
            media = seededMedia,
            files = seededFiles,
            storageSummary = summary,
        )
    }

    private fun hasMissingGalleryPartSizes(content: ThreadGalleryContent): Boolean =
        content.media.any { it.sizeBytes == null } || content.files.any { it.sizeBytes == null }

    private fun launchGallerySizeEnrichment(
        expectedGeneration: Long,
        seededContent: ThreadGalleryContent,
    ) {
        gallerySizeEnrichmentJob?.cancel()
        gallerySizeEnrichmentJob =
            viewModelScope.launch {
                try {
                    val enriched =
                        ThreadGalleryStorageHelpers.enrichGalleryContentWithStorageSizes(
                            content = seededContent,
                            ioDispatcher = ioDispatcher,
                        ) { part ->
                            resolveAndCacheGalleryPartSize(part)
                        }
                    if (bindGeneration.get() != expectedGeneration) return@launch
                    val resolvedSizesByUri = collectResolvedGallerySizesByUri(enriched)
                    _uiState.update { current ->
                        if (!current.isThreadGalleryOpen) {
                            current.copy(isThreadGalleryEnrichingSizes = false)
                        } else {
                            current.copy(
                                isThreadGalleryEnrichingSizes = false,
                                threadGalleryContent =
                                    mergeEnrichedGallerySizes(current.threadGalleryContent, resolvedSizesByUri),
                            )
                        }
                    }
                } finally {
                    if (bindGeneration.get() == expectedGeneration) {
                        _uiState.update { current ->
                            if (current.isThreadGalleryEnrichingSizes) {
                                current.copy(isThreadGalleryEnrichingSizes = false)
                            } else {
                                current
                            }
                        }
                    }
                }
            }
    }

    private fun collectResolvedGallerySizesByUri(enriched: ThreadGalleryContent): Map<String, Long> =
        buildMap {
            enriched.media.forEach { item ->
                item.sizeBytes?.let { put(item.part.partUri.toString(), it) }
            }
            enriched.files.forEach { item ->
                item.sizeBytes?.let { put(item.part.partUri.toString(), it) }
            }
        }

    private fun mergeEnrichedGallerySizes(
        current: ThreadGalleryContent,
        resolvedSizesByUri: Map<String, Long>,
    ): ThreadGalleryContent {
        val mergedMedia =
            current.media.map { item ->
                val size = item.sizeBytes ?: resolvedSizesByUri[item.part.partUri.toString()]
                if (size != null) item.copy(sizeBytes = size) else item
            }
        val mergedFiles =
            current.files.map { item ->
                val size = item.sizeBytes ?: resolvedSizesByUri[item.part.partUri.toString()]
                if (size != null) item.copy(sizeBytes = size) else item
            }
        val mergedSummary = ThreadGalleryStorageHelpers.computeStorageSummary(media = mergedMedia, files = mergedFiles)
        return current.copy(
            media = mergedMedia,
            files = mergedFiles,
            storageSummary = mergedSummary,
        )
    }

    private suspend fun resolveAndCacheGalleryPartSize(part: ThreadMmsPart): Long? {
        val uriKey = part.partUri.toString()
        galleryPartSizeCache.get(uriKey)?.let { return it }
        val resolved =
            mmsPartSizeResolver?.invoke(part)
                ?: appContext?.let { ctx -> ThreadGalleryStorageHelpers.resolveMmsPartSizeBytes(ctx, part) }
        if (resolved != null && resolved >= 0L) {
            galleryPartSizeCache.put(uriKey, resolved)
        }
        return resolved
    }

    suspend fun deleteSelectedGalleryMmsParts(parts: List<ThreadMmsPart>): GalleryPartDeleteResult {
        val roleHeld = smsRoleController?.isSmsRoleHeld() ?: _uiState.value.isSmsRoleHeld
        if (!roleHeld) return GalleryPartDeleteResult(blockedBySmsRole = true)
        if (parts.isEmpty()) return GalleryPartDeleteResult()

        val snapshot = _uiState.value
        val gallery = snapshot.threadGalleryContent
        val sizeByUri =
            buildMap<String, Long> {
                gallery.media.forEach { put(it.part.partUri.toString(), (it.sizeBytes ?: 0L).coerceAtLeast(0L)) }
                gallery.files.forEach { put(it.part.partUri.toString(), (it.sizeBytes ?: 0L).coerceAtLeast(0L)) }
            }

        val (deletedUris, failedCount, reclaimedBytes) =
            deleteSafeGalleryPartsOnIo(
                parts = parts,
                sizeByUri = sizeByUri,
                ioDispatcher = ioDispatcher,
                deletePartsBatchByUris = resolveMmsBatchDeleter(),
                deletePartByUri = ::deleteSingleMmsUri,
            )

        var deletedParentMmsMessageIds: Set<String> = emptySet()
        if (deletedUris.isNotEmpty()) {
            deletedParentMmsMessageIds =
                reconcileDeletedGalleryMmsMessages(
                    gallery = gallery,
                    deletedUris = deletedUris,
                    senderAddress = boundSenderAddress?.trim().orEmpty().ifEmpty { snapshot.threadHeader.rawSender },
                    displayTitle = snapshot.headerDisplayTitle,
                )
            applyDeletedGalleryParts(
                deletedUris = deletedUris,
                deletedParentMmsMessageIds = deletedParentMmsMessageIds,
            )
            backgroundInboxSorter?.refreshInboxIfAuthorized()
        }
        return GalleryPartDeleteResult(
            deletedCount = deletedUris.size,
            failedCount = failedCount,
            reclaimedBytes = reclaimedBytes,
            blockedBySmsRole = false,
            deletedPartUris = deletedUris,
            deletedParentMmsMessageIds = deletedParentMmsMessageIds,
        )
    }

    private suspend fun reconcileDeletedGalleryMmsMessages(
        gallery: ThreadGalleryContent,
        deletedUris: Set<String>,
        senderAddress: String,
        displayTitle: String,
    ): Set<String> {
        val allPartsByMessageId = collectBinaryPartsByMessageId(gallery)
        val affectedMessageIds =
            allPartsByMessageId.entries
                .filter { (_, msgParts) -> msgParts.any { it.partUri.toString() in deletedUris } }
                .map { it.key }
        if (affectedMessageIds.isEmpty()) return emptySet()

        val loadedById = loadedThreadRecords.associateBy { it.stableMessageId }
        val deletedParents = LinkedHashSet<String>()
        val affectedMmsIds = affectedMessageIds.mapNotNull { it.removePrefix("mms:").toLongOrNull() }

        withContext(ioDispatcher) {
            val metaByProviderId = fetchProviderBackedMmsMetaById(affectedMmsIds)
            val nowMs = System.currentTimeMillis()
            val (orphanTargets, retainedUpdates) =
                partitionAffectedGalleryMmsMessages(
                    affectedMessageIds = affectedMessageIds,
                    allPartsByMessageId = allPartsByMessageId,
                    deletedUris = deletedUris,
                    gallery = gallery,
                    loadedById = loadedById,
                    metaByProviderId = metaByProviderId,
                    fallbackSender = senderAddress,
                    fallbackDisplayTitle = displayTitle,
                    nowMs = nowMs,
                )
            val deletedMetaIds =
                deleteOrphanedMmsParentsInBatches(
                    orphanTargets = orphanTargets,
                    deletedParents = deletedParents,
                )
            if (deletedMetaIds.isNotEmpty() || retainedUpdates.isNotEmpty()) {
                runCatching {
                    boundedMessageQueryDao?.reconcileProviderBackedMmsBatch(
                        deletedMessageMetaIds = deletedMetaIds,
                        retainedUpdates = retainedUpdates,
                    )
                }.onFailure { if (it is CancellationException) throw it }
            }
            if (deletedParents.isNotEmpty()) {
                runCatching {
                    effectiveDeletionCleanupCoordinator.cleanupDeletedMessages(deletedParents)
                }.onFailure { if (it is CancellationException) throw it }
            }
        }
        return deletedParents
    }

    private fun resolveMmsBatchDeleter(): (suspend (List<Uri>) -> IntArray)? =
        when {
            mmsPartBatchDeleter != null -> mmsPartBatchDeleter
            mmsPartDeleter != null -> null
            appContext != null -> { uris -> applyMmsDeleteBatch(appContext.contentResolver, uris) }
            else -> null
        }

    private suspend fun deleteSingleMmsUri(uri: Uri): Int =
        mmsPartDeleter?.invoke(uri)
            ?: appContext?.contentResolver?.delete(uri, null, null)
            ?: 0

    @Suppress("LongParameterList")
    private fun partitionAffectedGalleryMmsMessages(
        affectedMessageIds: List<String>,
        allPartsByMessageId: Map<String, List<ThreadMmsPart>>,
        deletedUris: Set<String>,
        gallery: ThreadGalleryContent,
        loadedById: Map<String, ThreadSmsRecord>,
        metaByProviderId: Map<Long?, com.mysmsapp.privatesms.core.database.MessageMetaEntity>,
        fallbackSender: String,
        fallbackDisplayTitle: String,
        nowMs: Long,
    ): Pair<List<OrphanedMmsParentTarget>, List<ProviderBackedMmsReconciliationUpdate>> {
        val orphanTargets = ArrayList<OrphanedMmsParentTarget>()
        val retainedUpdates = ArrayList<ProviderBackedMmsReconciliationUpdate>()
        for (messageId in affectedMessageIds) {
            val mmsId = messageId.removePrefix("mms:").toLongOrNull() ?: continue
            val record = loadedById[messageId]
            val meta = metaByProviderId[mmsId]
            val remainingBinaryParts =
                allPartsByMessageId[messageId].orEmpty().filterNot { it.partUri.toString() in deletedUris }
            val hasTextCaption = gallery.hasTextCaptionByMessageId[messageId] ?: record?.body?.isNotBlank() ?: false
            if (!hasTextCaption && remainingBinaryParts.isEmpty()) {
                orphanTargets.add(
                    OrphanedMmsParentTarget(
                        messageId = messageId,
                        parentUri = "content://mms/$mmsId".toUri(),
                        meta = meta,
                    ),
                )
            } else if (meta != null) {
                retainedUpdates.add(
                    buildRetainedMmsReconciliationUpdate(
                        meta = meta,
                        record = record,
                        remainingBinaryParts = remainingBinaryParts,
                        fallbackSender = fallbackSender,
                        fallbackDisplayTitle = fallbackDisplayTitle,
                        nowMs = nowMs,
                    ),
                )
            }
        }
        return orphanTargets to retainedUpdates
    }

    private suspend fun deleteOrphanedMmsParentsInBatches(
        orphanTargets: List<OrphanedMmsParentTarget>,
        deletedParents: MutableSet<String>,
    ): List<Long> {
        if (orphanTargets.isEmpty()) return emptyList()
        val deletedCounts =
            deleteMmsUrisInBatches(
                uris = orphanTargets.map { it.parentUri },
                deleteBatchByUris = resolveMmsBatchDeleter(),
                deleteSingleByUri = ::deleteSingleMmsUri,
            )
        val deletedMetaIds = ArrayList<Long>(orphanTargets.size)
        for (index in orphanTargets.indices) {
            if (deletedCounts[index] > 0) {
                val target = orphanTargets[index]
                deletedParents += target.messageId
                target.meta?.let { deletedMetaIds.add(it.messageMetaId) }
            }
        }
        return deletedMetaIds
    }

    private fun collectBinaryPartsByMessageId(gallery: ThreadGalleryContent): Map<String, List<ThreadMmsPart>> {
        val result = LinkedHashMap<String, MutableList<ThreadMmsPart>>()
        gallery.media.forEach { item -> result.getOrPut(item.messageId) { ArrayList() }.add(item.part) }
        gallery.files.forEach { item -> result.getOrPut(item.messageId) { ArrayList() }.add(item.part) }
        loadedThreadRecords
            .asSequence()
            .filter { it.isMms && it.mmsParts.isNotEmpty() }
            .forEach { record ->
                val bucket = result.getOrPut(record.stableMessageId) { ArrayList() }
                val existingUris = bucket.mapTo(HashSet()) { it.partUri.toString() }
                record.mmsParts
                    .filter { ThreadGalleryStorageHelpers.isSafeDeletableTelephonyMmsPart(it) }
                    .forEach { part ->
                        if (existingUris.add(part.partUri.toString())) bucket.add(part)
                    }
            }
        return result
    }

    private suspend fun fetchProviderBackedMmsMetaById(
        affectedMmsIds: List<Long>,
    ): Map<Long?, com.mysmsapp.privatesms.core.database.MessageMetaEntity> =
        runCatching {
            boundedMessageQueryDao
                ?.getProviderBackedByProtocolAndProviderIds(MessageProtocol.MMS, affectedMmsIds)
                .orEmpty()
                .associateBy { it.providerMessageId }
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyMap())

    @Suppress("LongParameterList")
    private fun buildRetainedMmsReconciliationUpdate(
        meta: com.mysmsapp.privatesms.core.database.MessageMetaEntity,
        record: ThreadSmsRecord?,
        remainingBinaryParts: List<ThreadMmsPart>,
        fallbackSender: String,
        fallbackDisplayTitle: String,
        nowMs: Long,
    ): ProviderBackedMmsReconciliationUpdate {
        val attachmentCount = remainingBinaryParts.size
        val mmsPhotoCount =
            remainingBinaryParts.count { it.contentType.lowercase(Locale.ROOT).startsWith("image/") }
        val updatedSnippet = formatRemainingMmsSnippet(record?.body, attachmentCount, mmsPhotoCount)
        return ProviderBackedMmsReconciliationUpdate(
            messageMetaId = meta.messageMetaId,
            attachmentCount = attachmentCount,
            mmsPhotoCount = mmsPhotoCount,
            previewSummary = updatedSnippet,
            senderAddress = meta.address.ifBlank { record?.address?.takeIf { it.isNotBlank() } ?: fallbackSender },
            displayTitle = meta.displayTitle.ifBlank { fallbackDisplayTitle },
            searchableBody = updatedSnippet,
            updatedAtMillis = nowMs,
        )
    }

    private fun formatRemainingMmsSnippet(
        body: String?,
        attachmentCount: Int,
        mmsPhotoCount: Int,
    ): String {
        val trimmedBody = body?.trim().orEmpty()
        if (trimmedBody.isNotEmpty()) return trimmedBody
        return when {
            attachmentCount == 0 -> ""
            mmsPhotoCount == attachmentCount -> if (mmsPhotoCount == 1) "Photo" else "$mmsPhotoCount photos"
            else -> if (attachmentCount == 1) "Attachment" else "$attachmentCount attachments"
        }
    }

    private fun applyDeletedGalleryParts(
        deletedUris: Set<String>,
        deletedParentMmsMessageIds: Set<String> = emptySet(),
    ) {
        deletedUris.forEach { galleryPartSizeCache.remove(it) }
        loadedThreadRecords =
            ThreadGalleryStorageHelpers.pruneDeletedPartsFromRecords(
                records = loadedThreadRecords,
                deletedPartUris = deletedUris,
                deletedParentMmsMessageIds = deletedParentMmsMessageIds,
            )
        val pinnedJumpTargetId = (pendingJumpTarget as? PendingJumpTarget.PinnedMessage)?.targetId
        if (pinnedJumpTargetId != null && pinnedJumpTargetId in deletedParentMmsMessageIds) {
            pendingJumpTarget = null
        }
        _uiState.update { current ->
            val updatedGallery = pruneGalleryContent(current.threadGalleryContent, deletedUris, deletedParentMmsMessageIds)
            val updatedMmsMeta =
                current.mmsMetaByMessageId
                    .filterKeys { it !in deletedParentMmsMessageIds }
                    .mapValues { (_, meta) ->
                        meta.copy(parts = meta.parts.filterNot { it.partUri.toString() in deletedUris })
                    }
            val updatedPinnedMessages =
                current.pinnedMessages.filterNot { it.messageId in deletedParentMmsMessageIds }
            current.copy(
                messages = current.messages.filterNot { it.sms.messageId in deletedParentMmsMessageIds },
                mmsMetaByMessageId = updatedMmsMeta,
                outboundMetaByMessageId = current.outboundMetaByMessageId.filterKeys { it !in deletedParentMmsMessageIds },
                pinnedMessages = updatedPinnedMessages,
                activePinnedMessageIndex =
                    resolveNextActivePinnedIndex(
                        previousPins = current.pinnedMessages,
                        previousIndex = current.activePinnedMessageIndex,
                        nextPins = updatedPinnedMessages,
                    ),
                starredMessageIds = current.starredMessageIds - deletedParentMmsMessageIds,
                threadGalleryContent = updatedGallery,
            )
        }
    }

    private fun pruneGalleryContent(
        gallery: ThreadGalleryContent,
        deletedUris: Set<String>,
        deletedParentIds: Set<String>,
    ): ThreadGalleryContent {
        val updatedMedia =
            gallery.media.filterNot { it.part.partUri.toString() in deletedUris || it.messageId in deletedParentIds }
        val updatedFiles =
            gallery.files.filterNot { it.part.partUri.toString() in deletedUris || it.messageId in deletedParentIds }
        return gallery.copy(
            media = updatedMedia,
            files = updatedFiles,
            links = gallery.links.filterNot { it.messageId in deletedParentIds },
            starred = gallery.starred.filterNot { it.messageId in deletedParentIds },
            storageSummary = ThreadGalleryStorageHelpers.computeStorageSummary(updatedMedia, updatedFiles),
        )
    }

    fun closeThreadGallery() {
        galleryLoadJob?.cancel()
        gallerySizeEnrichmentJob?.cancel()
        _uiState.update { current ->
            current.copy(
                isThreadGalleryOpen = false,
                isThreadGalleryLoading = false,
                isThreadGalleryEnrichingSizes = false,
            )
        }
    }

    fun jumpToMessageFromGallery(messageId: String) {
        galleryLoadJob?.cancel()
        gallerySizeEnrichmentJob?.cancel()
        deepLinkHighlightedMessageId = messageId
        _uiState.update { current ->
            current.copy(
                isThreadGalleryOpen = false,
                isThreadGalleryLoading = false,
                isThreadGalleryEnrichingSizes = false,
                highlightedMessageId = messageId,
            )
        }
    }

    fun reportNotSpam(selectedMessageIds: Set<String> = _uiState.value.selectedMessageIds) {
        val snapshot = _uiState.value
        val sender =
            boundSenderAddress?.trim().orEmpty().ifEmpty {
                snapshot.threadHeader.rawSender
                    .trim()
            }
        val normalizedBlockPattern = SenderAddressNormalizer.DEFAULT.normalize(sender)
        val normalizedTrustedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress(sender)
        val rescuedMessages =
            if (selectedMessageIds.isNotEmpty()) {
                snapshot.messages.filter { it.sms.messageId in selectedMessageIds }
            } else {
                snapshot.messages
                    .filter { it.decision.category == SmsCategory.SPAM || it.decision.phishingBanner != null }
                    .ifEmpty {
                        if (snapshot.isSpamThread) snapshot.messages else emptyList()
                    }
            }
        val rescuedIds = rescuedMessages.mapTo(HashSet(rescuedMessages.size)) { it.sms.messageId }
        _uiState.update { current ->
            val updatedMessages =
                if (rescuedIds.isEmpty()) {
                    current.messages
                } else {
                    current.messages.map { item ->
                        if (item.sms.messageId in rescuedIds) {
                            item.copy(
                                decision =
                                    item.decision.copy(
                                        category = SmsCategory.PERSONAL,
                                        phishingBanner = null,
                                        customFolderName = null,
                                    ),
                            )
                        } else {
                            item
                        }
                    }
                }
            current.copy(
                messages = updatedMessages,
                selectedMessageIds = current.selectedMessageIds - selectedMessageIds,
                isMarkedNotSpam = true,
                isSpamThread = false,
                actionFeedbackMessage =
                    resolveText(R.string.inbox_feedback_marked_not_spam, "Marked as not spam"),
            )
        }
        viewModelScope.launch(ioDispatcher) {
            persistNotSpamRescue(
                sender = sender,
                normalizedBlockPattern = normalizedBlockPattern,
                normalizedTrustedAddress = normalizedTrustedAddress,
                rescuedMessages = rescuedMessages,
                rescuedIds = rescuedIds,
            )
        }
    }

    private suspend fun persistNotSpamRescue(
        sender: String,
        normalizedBlockPattern: String,
        normalizedTrustedAddress: String,
        rescuedMessages: List<EvaluatedSmsMessage>,
        rescuedIds: Set<String>,
    ) {
        val now = System.currentTimeMillis()
        if (normalizedTrustedAddress.isNotEmpty()) {
            trustedSenderDao?.upsert(
                TrustedSenderEntity(
                    trustedId = "trusted_${normalizedTrustedAddress.lowercase(Locale.ROOT)}",
                    displayAddress = sender.ifBlank { normalizedTrustedAddress },
                    normalizedAddress = normalizedTrustedAddress,
                    note = "Marked not spam",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
        }
        deleteMatchingSenderBlockRules(
            sender = sender,
            normalizedBlockPattern = normalizedBlockPattern,
            normalizedTrustedAddress = normalizedTrustedAddress,
        )
        if (sender.isNotBlank()) {
            runCatching {
                systemBlocklistSyncCoordinator?.mirrorUnblockIfEnabled(sender)
            }.onFailure { if (it is CancellationException) throw it }
        }
        if (rescuedMessages.isNotEmpty()) {
            scopedInboxRepository.persistNotSpamMessageRescues(
                rescuedMessages = rescuedMessages,
                nowEpochMs = now,
            )
            evaluationMutex.withLock {
                for (id in rescuedIds) {
                    evaluatedCacheByMessageId.remove(id)
                }
            }
        }
        backgroundInboxSorter?.refreshInboxIfAuthorized()
    }

    private suspend fun deleteMatchingSenderBlockRules(
        sender: String,
        normalizedBlockPattern: String,
        normalizedTrustedAddress: String,
    ) {
        val dao = blockRuleDao ?: return
        val candidatePatterns =
            buildSet {
                if (normalizedBlockPattern.isNotEmpty()) add(normalizedBlockPattern)
                if (normalizedTrustedAddress.isNotEmpty()) add(normalizedTrustedAddress)
                val trimmed = sender.trim()
                if (trimmed.isNotEmpty()) add(trimmed)
                val digitsOnly = trimmed.filter(Char::isDigit)
                if (digitsOnly.length >= 10) {
                    add(digitsOnly)
                    add(digitsOnly.takeLast(10))
                }
            }
        for (pattern in candidatePatterns) {
            dao.deleteByTypeAndPattern(BLOCK_RULE_TYPE_SENDER, pattern)
            dao.deleteByTypeAndPattern(BLOCK_RULE_TYPE_NUMBER, pattern)
        }
    }

    suspend fun loadFullExportMessages(): List<ExportableChatMessage> {
        val snapshot = _uiState.value
        val fallbackSender =
            boundSenderAddress?.trim().orEmpty().ifEmpty {
                snapshot.threadHeader.rawSender.trim()
            }
        val threadId = boundThreadId
        return withContext(ioDispatcher) {
            val records =
                telephonyThreadRepository.loadMessagesForThread(
                    threadId = threadId,
                    fallbackAddress = fallbackSender.ifEmpty { null },
                )
            if (records.isEmpty()) {
                return@withContext buildExportableChatMessages(
                    messages = snapshot.messages,
                    outboundMetaByMessageId = snapshot.outboundMetaByMessageId,
                    senderDisplayNamesByAddress = snapshot.senderDisplayNamesByAddress,
                )
            }
            val evaluatedById = snapshot.messages.associateBy { it.sms.messageId }
            val displayNames = snapshot.senderDisplayNamesByAddress
            records.map { rec ->
                val evaluated = evaluatedById[rec.stableMessageId]
                val rawSender = rec.address.trim().ifEmpty { fallbackSender }
                val displaySender =
                    if (rec.isOutbound) {
                        "You"
                    } else {
                        displayNames[rawSender] ?: rawSender.ifEmpty { "Unknown" }
                    }
                ExportableChatMessage(
                    messageId = rec.stableMessageId,
                    timestampEpochMs = rec.timestampEpochMs,
                    direction = if (rec.isOutbound) "OUTBOUND" else "INBOUND",
                    sender = displaySender,
                    category = evaluated?.decision?.category?.name ?: SmsCategory.PERSONAL.name,
                    body = rec.body,
                    isOtpLabeled = evaluated?.let { MessageLabel.OTP in it.decision.labels } ?: false,
                )
            }
        }
    }

    fun sendQuickReaction(
        targetMessage: EvaluatedSmsMessage,
        emoji: String,
    ) {
        val current = _uiState.value
        val normalizedEmoji = normalizeReactionEmoji(emoji)
        if (!current.isSmsRoleHeld || current.isSendingReply || normalizedEmoji.isEmpty()) return
        val (dispatchMode, reactionText) =
            resolveQuickReactionPayload(
                current = current,
                targetMessage = targetMessage,
                normalizedEmoji = normalizedEmoji,
            )
        val isRemoval = dispatchMode == QuickReactionDispatchMode.REMOVE
        val subId = current.selectedSubscriptionId
        if (current.isGroupMmsThread) {
            val groupRecipients = resolveGroupReplyRecipients(current)
            if (groupRecipients.isEmpty()) return
            recordRecentReactionIfAdded(isRemoval = isRemoval, normalizedEmoji = normalizedEmoji)
            _uiState.update { it.copy(activeSheetMode = ActiveSheetMode.NONE) }
            sendMmsReply(
                recipients = groupRecipients,
                draft = reactionText,
                attachments = emptyList(),
                subId = subId,
                isGroupMms = true,
                quickReactionMode = dispatchMode,
            )
            return
        }
        val recipient = boundSenderAddress?.trim().orEmpty().ifEmpty { current.threadHeader.rawSender.trim() }
        if (recipient.isEmpty()) return
        recordRecentReactionIfAdded(isRemoval = isRemoval, normalizedEmoji = normalizedEmoji)
        _uiState.update { it.copy(activeSheetMode = ActiveSheetMode.NONE) }
        sendSmsReply(
            recipient = recipient,
            draft = "",
            bodyToSend = reactionText,
            subId = subId,
            quickReactionMode = dispatchMode,
        )
    }

    private fun resolveQuickReactionFeedback(quickReactionMode: QuickReactionDispatchMode): String =
        if (quickReactionMode == QuickReactionDispatchMode.REMOVE) {
            resolveText(R.string.inbox_feedback_reaction_removed, "Reaction removed")
        } else {
            resolveText(R.string.inbox_feedback_reaction_sent, "Reaction sent")
        }

    private fun resolveQuickReactionPayload(
        current: ConversationMoveUiState,
        targetMessage: EvaluatedSmsMessage,
        normalizedEmoji: String,
    ): Pair<QuickReactionDispatchMode, String> {
        val folded =
            foldSmsTapbackReactions(
                messages = current.messages,
                outboundMetaByMessageId = current.outboundMetaByMessageId,
                mmsMetaByMessageId = current.mmsMetaByMessageId,
                senderDisplayNamesByAddress = current.senderDisplayNamesByAddress,
                enabled = true,
            )
        val isRemoval =
            folded.reactionRecordsByMessageId[targetMessage.sms.messageId]
                .orEmpty()
                .any { it.isFromSelf && normalizeReactionEmoji(it.emoji) == normalizedEmoji }
        val hasAttachment = !current.mmsMetaByMessageId[targetMessage.sms.messageId]?.parts.isNullOrEmpty()
        val reactionText =
            if (isRemoval) {
                formatFallbackReactionRemovalSms(
                    emoji = normalizedEmoji,
                    targetBody = targetMessage.sms.body,
                    hasAttachment = hasAttachment,
                )
            } else {
                formatFallbackReactionSms(
                    emoji = normalizedEmoji,
                    targetBody = targetMessage.sms.body,
                    hasAttachment = hasAttachment,
                )
            }
        val dispatchMode =
            if (isRemoval) QuickReactionDispatchMode.REMOVE else QuickReactionDispatchMode.ADD
        return dispatchMode to reactionText
    }

    private fun recordRecentReactionIfAdded(
        isRemoval: Boolean,
        normalizedEmoji: String,
    ) {
        if (isRemoval || normalizedEmoji.isEmpty()) return
        _uiState.update { current ->
            current.copy(
                recentReactionEmojis =
                    RecentReactionEmojiStore.record(
                        existing = current.recentReactionEmojis,
                        emoji = normalizedEmoji,
                    ),
            )
        }
        val dao = appMetadataDao ?: return
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                RecentReactionEmojiStore.persist(
                    appMetadataDao = dao,
                    emoji = normalizedEmoji,
                )
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }
        }
    }

    fun dismissUnansweredNudge(nowMillis: Long = System.currentTimeMillis()) {
        val activeNudge = _uiState.value.activeUnansweredNudge ?: return
        val suppression =
            UnansweredNudgeSuppression(
                latestMessageId = activeNudge.latestMessageId,
                isDismissed = true,
            )
        cachedUnansweredNudgeSuppression = suppression
        _uiState.update {
            it.copy(
                activeUnansweredNudge = null,
                actionFeedbackMessage = resolveText(R.string.inbox_feedback_nudge_dismissed, "Nudge dismissed"),
            )
        }
        viewModelScope.launch(ioDispatcher) {
            persistUnansweredNudgeDismissal(
                appMetadataDao = appMetadataDao,
                threadKey = activeNudge.threadKey,
                latestMessageId = activeNudge.latestMessageId,
                nowMillis = nowMillis,
            )
        }
    }

    fun snoozeUnansweredNudge(
        nowMillis: Long = System.currentTimeMillis(),
        snoozeDurationMillis: Long = UnansweredNudgeEvaluator.DEFAULT_SNOOZE_DURATION_MILLIS,
    ) {
        val activeNudge = _uiState.value.activeUnansweredNudge ?: return
        val suppression =
            UnansweredNudgeSuppression(
                latestMessageId = activeNudge.latestMessageId,
                isDismissed = false,
                snoozedUntilEpochMs = nowMillis + snoozeDurationMillis,
            )
        cachedUnansweredNudgeSuppression = suppression
        _uiState.update {
            it.copy(
                activeUnansweredNudge = null,
                actionFeedbackMessage = resolveText(R.string.inbox_feedback_nudge_snoozed, "Nudge snoozed for 24 hours"),
            )
        }
        viewModelScope.launch(ioDispatcher) {
            persistUnansweredNudgeSnooze(
                appMetadataDao = appMetadataDao,
                threadKey = activeNudge.threadKey,
                latestMessageId = activeNudge.latestMessageId,
                nowMillis = nowMillis,
                snoozeDurationMillis = snoozeDurationMillis,
            )
        }
    }

    fun renameGroupConversation(
        rawName: String?,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val current = _uiState.value
        if (!current.isGroupMmsThread) return
        val normalized = normalizeCustomGroupName(rawName)
        val feedback =
            if (normalized != null) {
                appContext?.getString(R.string.inbox_feedback_group_renamed, normalized)
                    ?: "Group renamed to $normalized"
            } else {
                resolveText(R.string.inbox_feedback_group_name_cleared, "Group name reset to default")
            }
        _uiState.update {
            it.copy(
                customGroupName = normalized,
                actionFeedbackMessage = feedback,
            )
        }
        val sender = boundSenderAddress.orEmpty()
        val canonicalKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(
                threadId = boundThreadId.takeIf { it > 0L },
                sender = sender,
            ) ?: resolveCanonicalNotificationThreadKey(boundThreadId, sender)
        viewModelScope.launch(ioDispatcher) {
            saveCustomGroupName(
                appMetadataDao = appMetadataDao,
                threadKey = canonicalKey,
                rawName = normalized,
                nowMillis = nowMillis,
            )
        }
    }

    private fun computeActiveUnansweredNudge(
        threadKey: String,
        messages: List<EvaluatedSmsMessage>,
        outboundMetaByMessageId: Map<String, OutboundMessageMeta>,
        isMuted: Boolean,
        isSpamThread: Boolean,
        hasDraft: Boolean,
        nowMillis: Long,
    ): UnansweredNudgeResult? {
        val latest = messages.lastOrNull() ?: return null
        val isOtp = MessageLabel.OTP in latest.decision.labels || OtpCodeExtractor.extractOtpCode(latest.sms.body) != null
        val hasAutoPayNotice =
            latest.sms.body.contains("autopay", ignoreCase = true) ||
                latest.sms.body.contains("auto-pay", ignoreCase = true) ||
                latest.sms.body.contains("auto debit", ignoreCase = true) ||
                latest.sms.body.contains("e-mandate", ignoreCase = true)
        return UnansweredNudgeEvaluator.evaluate(
            input =
                UnansweredNudgeInput(
                    threadKey = threadKey,
                    category = latest.decision.category,
                    isArchived = cachedThreadArchived,
                    isMuted = isMuted,
                    isOtp = isOtp,
                    hasAutoPayNotice = hasAutoPayNotice,
                    hasDraft = hasDraft,
                    isBlockedOrSpam = isSpamThread,
                    latestMessageId = latest.sms.messageId,
                    latestMessageTimestampMs = latest.sms.timestampEpochMs,
                    isLatestMessageOutbound = outboundMetaByMessageId.containsKey(latest.sms.messageId),
                ),
            nowMillis = nowMillis,
            nudgesEnabled = cachedUnansweredNudgesEnabled,
            suppression = cachedUnansweredNudgeSuppression,
            resources = appContext?.resources,
        )
    }

    fun setConversationSignatureOverride(
        override: ConversationSignatureOverride,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val normalizedOverride = SmsSignatureResolver.normalizeConversationOverride(override)
        val rollbackState =
            SignatureOverrideRollbackState(
                previousOverride = _uiState.value.conversationSignatureOverride,
                previousHasUserChanged = hasUserChangedConversationSignatureOverride,
                previousHiddenForSession = _uiState.value.isSignatureHiddenForSession,
            )
        val nextHiddenForSession =
            when (normalizedOverride) {
                ConversationSignatureOverride.Inherit,
                is ConversationSignatureOverride.Custom,
                -> false
                ConversationSignatureOverride.Disabled -> rollbackState.previousHiddenForSession
            }
        val generation = ++signatureOverrideSaveGeneration
        hasUserChangedConversationSignatureOverride = true
        val feedback = resolveSignatureOverrideFeedback(normalizedOverride)
        val dao = appMetadataDao
        if (dao == null) {
            _uiState.update { current ->
                current.copy(
                    conversationSignatureOverride = normalizedOverride,
                    isSignatureHiddenForSession = nextHiddenForSession,
                    actionFeedbackMessage = feedback,
                )
            }
            return
        }
        _uiState.update { current ->
            current.copy(
                conversationSignatureOverride = normalizedOverride,
                isSignatureHiddenForSession = nextHiddenForSession,
                actionFeedbackMessage = null,
            )
        }
        persistConversationSignatureOverride(
            dao = dao,
            normalizedOverride = normalizedOverride,
            nowMillis = nowMillis,
            generation = generation,
            successFeedback = feedback,
            rollbackState = rollbackState,
        )
    }

    private data class SignatureOverrideRollbackState(
        val previousOverride: ConversationSignatureOverride,
        val previousHasUserChanged: Boolean,
        val previousHiddenForSession: Boolean,
    )

    @Suppress("LongParameterList")
    private fun persistConversationSignatureOverride(
        dao: AppMetadataDao,
        normalizedOverride: ConversationSignatureOverride,
        nowMillis: Long,
        generation: Long,
        successFeedback: String,
        rollbackState: SignatureOverrideRollbackState,
    ) {
        val sender = boundSenderAddress.orEmpty()
        val canonicalKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(
                threadId = boundThreadId.takeIf { it > 0L },
                sender = sender,
            ) ?: resolveCanonicalNotificationThreadKey(boundThreadId, sender)
        val metadataKey = SmsSignatureResolver.threadSignatureKey(canonicalKey)
        val serialized = SmsSignatureResolver.serializeConversationOverride(normalizedOverride)
        val cleanupKeys =
            if (serialized == null) {
                PerThreadNotificationChannelManager
                    .candidateThreadKeys(threadId = boundThreadId.takeIf { it > 0L }, sender = sender)
                    .map(SmsSignatureResolver::threadSignatureKey)
                    .plus(metadataKey)
                    .distinct()
            } else {
                emptyList()
            }
        val errorFeedback =
            resolveText(
                R.string.inbox_feedback_signature_save_failed,
                "Couldn't save signature setting. Try again.",
            )
        viewModelScope.launch(ioDispatcher) {
            runCatching {
                if (serialized == null) {
                    cleanupKeys.forEach { key -> dao.deleteByKey(key) }
                } else {
                    dao.upsertValue(key = metadataKey, value = serialized, nowMillis = nowMillis)
                }
            }.onSuccess {
                if (generation == signatureOverrideSaveGeneration) {
                    _uiState.update { current -> current.copy(actionFeedbackMessage = successFeedback) }
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                if (generation == signatureOverrideSaveGeneration) {
                    hasUserChangedConversationSignatureOverride = rollbackState.previousHasUserChanged
                    _uiState.update { current ->
                        current.copy(
                            conversationSignatureOverride = rollbackState.previousOverride,
                            isSignatureHiddenForSession = rollbackState.previousHiddenForSession,
                            actionFeedbackMessage = errorFeedback,
                        )
                    }
                }
            }
        }
    }

    private fun resolveSignatureOverrideFeedback(override: ConversationSignatureOverride): String =
        when (override) {
            ConversationSignatureOverride.Inherit ->
                resolveText(R.string.inbox_feedback_signature_inherit, "Signature reset to default")
            ConversationSignatureOverride.Disabled ->
                resolveText(R.string.inbox_feedback_signature_disabled, "Signature turned off for this chat")
            is ConversationSignatureOverride.Custom ->
                resolveText(R.string.inbox_feedback_signature_custom, "Custom signature saved for this chat")
        }

    fun setChatThemeColor(
        color: ChatThemeColor,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        _uiState.update { current ->
            current.copy(
                chatThemeColor = color,
                actionFeedbackMessage =
                    resolveText(R.string.inbox_feedback_chat_theme_updated, "Chat color updated"),
            )
        }
        val sender = boundSenderAddress.orEmpty()
        val canonicalKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(
                threadId = boundThreadId.takeIf { it > 0L },
                sender = sender,
            ) ?: resolveCanonicalNotificationThreadKey(boundThreadId, sender)
        val metadataKey = buildChatThemeColorMetadataKey(canonicalKey)
        viewModelScope.launch(ioDispatcher) {
            appMetadataDao?.upsertValue(
                key = metadataKey,
                value = color.storageValue,
                nowMillis = nowMillis,
            )
        }
    }

    fun setChatWallpaper(
        wallpaper: ChatWallpaperConfig,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        var previousPhotoFile: String? = null
        val feedback =
            if (wallpaper.isDefault) {
                resolveText(R.string.inbox_feedback_chat_wallpaper_reset, "Wallpaper reset to default")
            } else {
                resolveText(R.string.inbox_feedback_chat_wallpaper_updated, "Wallpaper updated")
            }
        _uiState.update { current ->
            previousPhotoFile = current.chatWallpaper.photoFileName
            current.copy(
                chatWallpaper = wallpaper,
                actionFeedbackMessage = feedback,
            )
        }
        val sender = boundSenderAddress.orEmpty()
        val canonicalKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(
                threadId = boundThreadId.takeIf { it > 0L },
                sender = sender,
            ) ?: resolveCanonicalNotificationThreadKey(boundThreadId, sender)
        val metadataKey = buildChatWallpaperMetadataKey(canonicalKey)
        val obsoletePhotoFile = previousPhotoFile?.takeIf { it != wallpaper.photoFileName }
        viewModelScope.launch(ioDispatcher) {
            if (wallpaper.isDefault) {
                appMetadataDao?.deleteByKey(metadataKey)
            } else {
                appMetadataDao?.upsertValue(
                    key = metadataKey,
                    value = wallpaper.toStorageJson(),
                    nowMillis = nowMillis,
                )
            }
            if (obsoletePhotoFile != null) {
                appContext?.let { ConversationWallpaperStorage.deletePhotoFile(it, obsoletePhotoFile) }
            }
        }
    }

    fun setChatWallpaperPhoto(
        sourceUri: Uri,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val context = appContext ?: return
        val sender = boundSenderAddress.orEmpty()
        val canonicalKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(
                threadId = boundThreadId.takeIf { it > 0L },
                sender = sender,
            ) ?: resolveCanonicalNotificationThreadKey(boundThreadId, sender)
        val metadataKey = buildChatWallpaperMetadataKey(canonicalKey)
        _uiState.update { it.copy(isImportingWallpaperPhoto = true) }
        viewModelScope.launch(ioDispatcher) {
            try {
                val importedFileName =
                    ConversationWallpaperStorage.importWallpaperPhoto(context, sourceUri, canonicalKey)
                if (importedFileName == null) {
                    val errorMsg =
                        resolveText(
                            R.string.inbox_feedback_chat_wallpaper_photo_error,
                            "Couldn't load selected photo as wallpaper",
                        )
                    _uiState.update { it.copy(actionFeedbackMessage = errorMsg) }
                    return@launch
                }
                var previousPhotoFile: String? = null
                lateinit var updatedWallpaper: ChatWallpaperConfig
                val updatedMsg = resolveText(R.string.inbox_feedback_chat_wallpaper_updated, "Wallpaper updated")
                _uiState.update { current ->
                    previousPhotoFile = current.chatWallpaper.photoFileName
                    updatedWallpaper =
                        ChatWallpaperConfig.photo(
                            fileName = importedFileName,
                            dimInDarkTheme = current.chatWallpaper.dimInDarkTheme,
                            dimAmount = current.chatWallpaper.sanitizedDimAmount,
                        )
                    current.copy(chatWallpaper = updatedWallpaper, actionFeedbackMessage = updatedMsg)
                }
                appMetadataDao?.upsertValue(metadataKey, updatedWallpaper.toStorageJson(), nowMillis)
                val obsoletePhotoFile = previousPhotoFile?.takeIf { it != importedFileName }
                if (obsoletePhotoFile != null) {
                    ConversationWallpaperStorage.deletePhotoFile(context, obsoletePhotoFile)
                }
            } finally {
                _uiState.update { it.copy(isImportingWallpaperPhoto = false) }
            }
        }
    }

    fun resetChatWallpaper(nowMillis: Long = System.currentTimeMillis()) {
        setChatWallpaper(wallpaper = ChatWallpaperConfig.DEFAULT, nowMillis = nowMillis)
    }

    fun setThreadAutoDeleteWindow(
        window: ThreadAutoDeleteWindow,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (_uiState.value.isVaultOwnedThread) return
        val feedback = formatThreadAutoDeleteFeedback(window)
        _uiState.update { current ->
            current.copy(threadAutoDeleteWindow = window, actionFeedbackMessage = feedback)
        }
        val threadIdOpt = boundThreadId.takeIf { it > 0L }
        val sender = boundSenderAddress.orEmpty()
        val canonicalKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(threadId = threadIdOpt, sender = sender)
                ?: resolveCanonicalNotificationThreadKey(boundThreadId, sender)
        val candidateKeys =
            (resolveCandidateThreadKeys(threadId = boundThreadId, address = sender) + canonicalKey).distinct()
        viewModelScope.launch(ioDispatcher) {
            val dao = threadAutoDeleteDao ?: return@launch
            val days = window.days
            if (days == null) {
                dao.deleteByThreadKeys(candidateKeys)
            } else {
                val staleKeys = candidateKeys.filter { it != canonicalKey }
                if (staleKeys.isNotEmpty()) dao.deleteByThreadKeys(staleKeys)
                dao.upsert(
                    ThreadAutoDeleteEntity(
                        threadKey = canonicalKey,
                        retentionDays = days,
                        updatedAtEpochMillis = nowMillis,
                    ),
                )
            }
        }
    }

    private fun formatThreadAutoDeleteFeedback(window: ThreadAutoDeleteWindow): String {
        val label =
            when (window) {
                ThreadAutoDeleteWindow.OFF ->
                    return resolveText(R.string.inbox_feedback_auto_delete_off, "Auto-delete timer turned off")
                ThreadAutoDeleteWindow.DAYS_1 -> resolveText(R.string.inbox_auto_delete_option_1_day, "1 day")
                ThreadAutoDeleteWindow.DAYS_7 -> resolveText(R.string.inbox_auto_delete_option_7_days, "7 days")
                ThreadAutoDeleteWindow.DAYS_30 -> resolveText(R.string.inbox_auto_delete_option_30_days, "30 days")
                ThreadAutoDeleteWindow.DAYS_90 -> resolveText(R.string.inbox_auto_delete_option_90_days, "90 days")
            }
        return appContext?.getString(R.string.inbox_feedback_auto_delete_set_format, label)
            ?: "Auto-delete timer set to $label"
    }

    fun setChatMuted(
        muted: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val currentMode = _uiState.value.chatNotificationMode
        _uiState.update { current ->
            current.copy(
                isChatMuted = muted,
                snoozedUntilEpochMillis = null,
                actionFeedbackMessage =
                    if (muted) {
                        resolveText(R.string.inbox_feedback_chat_muted, "Notifications muted for this chat")
                    } else {
                        resolveText(R.string.inbox_feedback_chat_unmuted, "Notifications unmuted for this chat")
                    },
            )
        }
        val threadIdOpt = boundThreadId.takeIf { it > 0L }
        val sender = boundSenderAddress.orEmpty()
        val triageKey = resolveCanonicalNotificationThreadKey(boundThreadId, sender)
        val snoozeKeys = PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(threadIdOpt, sender)
        val canonicalPrefKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(threadId = threadIdOpt, sender = sender)
                ?: triageKey
        viewModelScope.launch(ioDispatcher) {
            snoozeKeys.forEach { key -> appMetadataDao?.deleteByKey(key) }
            upsertThreadTriageMuted(triageKey = triageKey, muted = muted, nowMillis = nowMillis)
            val targetAlertLevel = if (muted) ConversationAlertLevel.MUTED else currentMode.toAlertLevel()
            persistConversationNotificationPreference(
                threadIdOpt = threadIdOpt,
                sender = sender,
                canonicalPrefKey = canonicalPrefKey,
                muted = muted,
                targetAlertLevel = targetAlertLevel,
                mutedUntilEpochMillis = null,
                nowMillis = nowMillis,
            )
        }
    }

    fun muteChatWithDuration(
        option: TimedMuteDurationOption,
        customUntilEpochMillis: Long? = null,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val untilMillis =
            computeTimedMuteUntilEpochMillis(
                option = option,
                nowMillis = nowMillis,
                customUntilEpochMillis = customUntilEpochMillis,
            )
        val feedbackMessage =
            if (untilMillis != null) {
                val formatted = formatScheduleTargetTime(untilMillis)
                resolveText(
                    R.string.inbox_feedback_snoozed_format,
                    "Notifications muted until $formatted",
                    formatted,
                )
            } else {
                resolveText(R.string.inbox_feedback_chat_muted, "Notifications muted for this chat")
            }
        _uiState.update { current ->
            current.copy(
                isChatMuted = true,
                snoozedUntilEpochMillis = untilMillis,
                actionFeedbackMessage = feedbackMessage,
            )
        }
        val threadIdOpt = boundThreadId.takeIf { it > 0L }
        val sender = boundSenderAddress.orEmpty()
        val triageKey = resolveCanonicalNotificationThreadKey(boundThreadId, sender)
        val snoozeKeys = PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(threadIdOpt, sender)
        val canonicalPrefKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(threadId = threadIdOpt, sender = sender)
                ?: triageKey
        viewModelScope.launch(ioDispatcher) {
            snoozeKeys.forEach { key -> appMetadataDao?.deleteByKey(key) }
            upsertThreadTriageMuted(triageKey = triageKey, muted = true, nowMillis = nowMillis)
            persistConversationNotificationPreference(
                threadIdOpt = threadIdOpt,
                sender = sender,
                canonicalPrefKey = canonicalPrefKey,
                muted = true,
                targetAlertLevel = ConversationAlertLevel.MUTED,
                mutedUntilEpochMillis = untilMillis,
                nowMillis = nowMillis,
            )
        }
    }

    private suspend fun upsertThreadTriageMuted(
        triageKey: String,
        muted: Boolean,
        nowMillis: Long,
    ) {
        val dao = threadTriageStateDao ?: return
        val existing = dao.getByThreadKey(triageKey)
        dao.upsert(
            (existing ?: ThreadTriageStateEntity(threadKey = triageKey)).copy(
                isMuted = muted,
                updatedAtMillis = nowMillis,
            ),
        )
    }

    @Suppress("LongParameterList")
    private suspend fun persistConversationNotificationPreference(
        threadIdOpt: Long?,
        sender: String,
        canonicalPrefKey: String,
        muted: Boolean,
        targetAlertLevel: ConversationAlertLevel,
        mutedUntilEpochMillis: Long? = null,
        nowMillis: Long,
    ) {
        val prefDao = conversationNotificationPreferenceDao ?: return
        val existing =
            PerThreadNotificationChannelManager.resolvePreferenceForConversation(
                dao = prefDao,
                threadId = threadIdOpt,
                sender = sender,
            )
        val basePref =
            (existing ?: ConversationNotificationPreferenceEntity(threadKey = canonicalPrefKey)).copy(
                alertLevel = targetAlertLevel.name,
                isMuted = muted,
                mutedUntilEpochMillis = if (muted) mutedUntilEpochMillis else null,
                updatedAtEpochMillis = nowMillis,
            )
        val resolvedChannelId =
            resolveAndSyncPerThreadChannelId(
                existing = existing,
                basePref = basePref,
                effectiveMuted = muted,
            )
        prefDao.upsert(basePref.copy(customChannelId = resolvedChannelId))
    }

    private fun resolveAndSyncPerThreadChannelId(
        existing: ConversationNotificationPreferenceEntity?,
        basePref: ConversationNotificationPreferenceEntity,
        effectiveMuted: Boolean,
    ): String? {
        if (effectiveMuted) {
            return existing?.customChannelId
        }
        val hasExplicitOverrides = basePref.hasCustomChannelOverrides()
        return appContext?.let { ctx ->
            if (hasExplicitOverrides) {
                PerThreadNotificationChannelManager.ensurePerThreadChannel(ctx, basePref)
            } else {
                existing
                    ?.customChannelId
                    ?.takeIf { PerThreadNotificationChannelManager.isPerThreadChannelId(it) }
                    ?.let { staleId ->
                        PerThreadNotificationChannelManager.deleteChannelIfUncustomized(ctx, staleId)
                    }
                val silentChannelId =
                    PerThreadNotificationChannelManager.channelIdForThreadKey(
                        threadKey = basePref.threadKey,
                        alertLevel = ConversationAlertLevel.SILENT,
                    )
                val mutedChannelId =
                    PerThreadNotificationChannelManager.channelIdForThreadKey(
                        threadKey = basePref.threadKey,
                        alertLevel = ConversationAlertLevel.MUTED,
                    )
                PerThreadNotificationChannelManager.deleteChannelById(ctx, silentChannelId)
                PerThreadNotificationChannelManager.deleteChannelById(ctx, mutedChannelId)
                null
            }
        } ?: if (hasExplicitOverrides) basePref.customChannelId else null
    }

    fun setChatNotificationMode(
        mode: ChatNotificationMode,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val currentlyMuted = _uiState.value.isChatMuted
        _uiState.update { current ->
            current.copy(
                chatNotificationMode = mode,
                actionFeedbackMessage =
                    resolveText(R.string.inbox_feedback_notif_mode_updated, "Notification style updated"),
            )
        }
        val threadIdOpt = boundThreadId.takeIf { it > 0L }
        val sender = boundSenderAddress.orEmpty()
        val canonicalKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(threadId = threadIdOpt, sender = sender)
                ?: resolveCanonicalNotificationThreadKey(boundThreadId, sender)
        val metadataKey = buildChatNotificationModeMetadataKey(resolveCanonicalNotificationThreadKey(boundThreadId, sender))
        viewModelScope.launch(ioDispatcher) {
            appMetadataDao?.upsertValue(
                key = metadataKey,
                value = mode.storageValue,
                nowMillis = nowMillis,
            )
            conversationNotificationPreferenceDao?.let { prefDao ->
                val existing =
                    PerThreadNotificationChannelManager.resolvePreferenceForConversation(
                        dao = prefDao,
                        threadId = threadIdOpt,
                        sender = sender,
                    )
                val effectiveMuted = existing?.isMuted ?: currentlyMuted
                val basePref =
                    (existing ?: ConversationNotificationPreferenceEntity(threadKey = canonicalKey)).copy(
                        alertLevel = if (effectiveMuted) ConversationAlertLevel.MUTED.name else mode.toAlertLevel().name,
                        isMuted = effectiveMuted,
                        updatedAtEpochMillis = nowMillis,
                    )
                val resolvedChannelId =
                    resolveAndSyncPerThreadChannelId(
                        existing = existing,
                        basePref = basePref,
                        effectiveMuted = effectiveMuted,
                    )
                prefDao.upsert(basePref.copy(customChannelId = resolvedChannelId))
            }
        }
    }

    fun setChatVibrationPattern(
        pattern: ConversationVibrationPattern,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val previousPattern = _uiState.value.chatVibrationPattern
        val currentMode = _uiState.value.chatNotificationMode
        val currentlyMuted = _uiState.value.isChatMuted
        val prefDao = conversationNotificationPreferenceDao
        if (prefDao == null) {
            emitVibrationPatternUpdateFailed(previousPattern)
            return
        }
        _uiState.update { current -> current.copy(chatVibrationPattern = pattern) }
        val threadIdOpt = boundThreadId.takeIf { it > 0L }
        val sender = boundSenderAddress.orEmpty()
        val canonicalKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(threadId = threadIdOpt, sender = sender)
                ?: resolveCanonicalNotificationThreadKey(boundThreadId, sender)
        viewModelScope.launch(ioDispatcher) {
            val persistResult =
                runCatching {
                    persistVibrationPatternPreference(
                        prefDao = prefDao,
                        threadIdOpt = threadIdOpt,
                        sender = sender,
                        canonicalKey = canonicalKey,
                        pattern = pattern,
                        currentMode = currentMode,
                        currentlyMuted = currentlyMuted,
                        nowMillis = nowMillis,
                    )
                }
            persistResult
                .onSuccess {
                    _uiState.update { current ->
                        current.copy(
                            chatVibrationPattern = pattern,
                            actionFeedbackMessage =
                                resolveText(R.string.inbox_feedback_vibration_updated, "Vibration pattern updated"),
                        )
                    }
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                    emitVibrationPatternUpdateFailed(previousPattern)
                }
        }
    }

    private fun emitVibrationPatternUpdateFailed(previousPattern: ConversationVibrationPattern) {
        _uiState.update { current ->
            current.copy(
                chatVibrationPattern = previousPattern,
                actionFeedbackMessage =
                    resolveText(
                        R.string.inbox_feedback_vibration_update_failed,
                        "Could not update vibration pattern",
                    ),
            )
        }
    }

    @Suppress("LongParameterList")
    private suspend fun persistVibrationPatternPreference(
        prefDao: ConversationNotificationPreferenceDao,
        threadIdOpt: Long?,
        sender: String,
        canonicalKey: String,
        pattern: ConversationVibrationPattern,
        currentMode: ChatNotificationMode,
        currentlyMuted: Boolean,
        nowMillis: Long,
    ) {
        val existing =
            PerThreadNotificationChannelManager.resolvePreferenceForConversation(
                dao = prefDao,
                threadId = threadIdOpt,
                sender = sender,
            )
        val effectiveMuted = existing?.isMuted ?: currentlyMuted
        val storedPattern = pattern.takeIf { it != ConversationVibrationPattern.DEFAULT }?.name
        val basePref =
            (existing ?: ConversationNotificationPreferenceEntity(threadKey = canonicalKey)).copy(
                alertLevel =
                    existing?.alertLevel
                        ?: if (effectiveMuted) ConversationAlertLevel.MUTED.name else currentMode.toAlertLevel().name,
                isMuted = effectiveMuted,
                vibrationPattern = storedPattern,
                updatedAtEpochMillis = nowMillis,
            )
        val resolvedChannelId =
            resolveAndSyncPerThreadChannelId(
                existing = existing,
                basePref = basePref,
                effectiveMuted = effectiveMuted,
            )
        prefDao.upsert(basePref.copy(customChannelId = resolvedChannelId))
    }

    fun snoozeChat(
        preset: ChatSnoozePreset,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val untilMillis = computeChatSnoozeUntilEpochMillis(preset = preset, nowMillis = nowMillis)
        val formatted = formatScheduleTargetTime(untilMillis)
        _uiState.update { current ->
            current.copy(
                isChatMuted = true,
                snoozedUntilEpochMillis = untilMillis,
                actionFeedbackMessage =
                    resolveText(
                        R.string.inbox_feedback_snoozed_format,
                        "Notifications snoozed until $formatted",
                        formatted,
                    ),
            )
        }
        val threadIdOpt = boundThreadId.takeIf { it > 0L }
        val sender = boundSenderAddress.orEmpty()
        val snoozeKey = resolveSnoozeThreadKey(boundThreadId, sender)
        val metadataKey = buildChatSnoozeMetadataKey(snoozeKey)
        val triageKey = resolveCanonicalNotificationThreadKey(boundThreadId, sender)
        val canonicalPrefKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(threadId = threadIdOpt, sender = sender)
                ?: triageKey
        viewModelScope.launch(ioDispatcher) {
            appMetadataDao?.upsertValue(
                key = metadataKey,
                value = untilMillis.toString(),
                nowMillis = nowMillis,
            )
            threadTriageStateDao?.let { dao ->
                val existing = dao.getByThreadKey(triageKey)
                dao.upsert(
                    (existing ?: ThreadTriageStateEntity(threadKey = triageKey)).copy(
                        isMuted = true,
                        updatedAtMillis = nowMillis,
                    ),
                )
            }
            conversationNotificationPreferenceDao?.let { prefDao ->
                val existing =
                    PerThreadNotificationChannelManager.resolvePreferenceForConversation(
                        dao = prefDao,
                        threadId = threadIdOpt,
                        sender = sender,
                    )
                prefDao.upsert(
                    (existing ?: ConversationNotificationPreferenceEntity(threadKey = canonicalPrefKey)).copy(
                        alertLevel = ConversationAlertLevel.MUTED.name,
                        isMuted = true,
                        mutedUntilEpochMillis = untilMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                )
            }
        }
    }

    fun refreshExpiredSnoozeState(nowMillis: Long = System.currentTimeMillis()) {
        _uiState.update { current ->
            val snoozedUntil = current.snoozedUntilEpochMillis ?: return@update current
            if (isSnoozeActiveAt(snoozedUntil, nowMillis)) return@update current
            val nextNudge =
                computeActiveUnansweredNudge(
                    threadKey = resolveCanonicalNotificationThreadKey(boundThreadId, boundSenderAddress.orEmpty()),
                    messages = current.messages,
                    outboundMetaByMessageId = current.outboundMetaByMessageId,
                    isMuted = false,
                    isSpamThread = current.isSpamThread,
                    hasDraft = _replyDraftState.value.draft.isNotBlank() || current.replyDraft.isNotBlank(),
                    nowMillis = nowMillis,
                )
            current.copy(
                isChatMuted = false,
                snoozedUntilEpochMillis = null,
                activeUnansweredNudge = nextNudge,
            )
        }
    }

    private fun isConversationMutedAt(
        isChatMuted: Boolean,
        snoozedUntilEpochMillis: Long?,
        nowMillis: Long,
    ): Boolean =
        if (snoozedUntilEpochMillis != null) {
            isSnoozeActiveAt(snoozedUntilEpochMillis, nowMillis)
        } else {
            isChatMuted
        }

    fun clearChatSnooze(nowMillis: Long = System.currentTimeMillis()) {
        val currentMode = _uiState.value.chatNotificationMode
        _uiState.update { current ->
            current.copy(
                isChatMuted = false,
                snoozedUntilEpochMillis = null,
                actionFeedbackMessage =
                    resolveText(R.string.inbox_feedback_unsnoozed, "Notifications resumed"),
            )
        }
        val threadIdOpt = boundThreadId.takeIf { it > 0L }
        val sender = boundSenderAddress.orEmpty()
        val snoozeKeys = PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(threadIdOpt, sender)
        val triageKey = resolveCanonicalNotificationThreadKey(boundThreadId, sender)
        viewModelScope.launch(ioDispatcher) {
            snoozeKeys.forEach { key -> appMetadataDao?.deleteByKey(key) }
            threadTriageStateDao?.let { dao ->
                val existing = dao.getByThreadKey(triageKey)
                if (existing != null) {
                    dao.upsert(
                        existing.copy(
                            isMuted = false,
                            updatedAtMillis = nowMillis,
                        ),
                    )
                }
            }
            conversationNotificationPreferenceDao?.let { prefDao ->
                val existing =
                    PerThreadNotificationChannelManager.resolvePreferenceForConversation(
                        dao = prefDao,
                        threadId = threadIdOpt,
                        sender = sender,
                    )
                if (existing != null && (existing.isEffectivelyMuted() || existing.mutedUntilEpochMillis != null)) {
                    prefDao.upsert(
                        existing.copy(
                            alertLevel = currentMode.toAlertLevel().name,
                            isMuted = false,
                            mutedUntilEpochMillis = null,
                            updatedAtEpochMillis = nowMillis,
                        ),
                    )
                }
            }
        }
    }

    fun scheduleRemindMe(
        message: EvaluatedSmsMessage?,
        preset: RemindMePreset,
        nowMillis: Long = System.currentTimeMillis(),
        customNote: String? = null,
    ) {
        scheduleRemindMe(
            message = message,
            request = RemindMeScheduleRequest.forPreset(preset = preset, customNote = customNote),
            nowMillis = nowMillis,
        )
    }

    fun scheduleRemindMe(
        message: EvaluatedSmsMessage?,
        request: RemindMeScheduleRequest,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val targetEpochMillis = resolveRemindMeTargetEpochMillis(request = request, nowMillis = nowMillis)
        if (targetEpochMillis == null || targetEpochMillis <= nowMillis) {
            _uiState.update {
                it.copy(
                    actionFeedbackMessage =
                        resolveText(
                            R.string.inbox_remind_me_past_time_error,
                            "Choose a future date and time.",
                        ),
                )
            }
            return
        }
        val formatted = formatScheduleTargetTime(targetEpochMillis)
        val sender =
            boundSenderAddress?.trim().orEmpty().ifEmpty {
                _uiState.value.threadHeader.rawSender
                    .trim()
            }
        val canonicalSource = resolveRemindMeCanonicalSource(message?.sms?.messageId)
        val title =
            sanitizeRemindMeNote(request.customNote)
                ?: buildDefaultRemindMeTitle(
                    sender = sender,
                    message = message,
                    allowBodySnippet = canonicalSource?.first == MessageProtocol.SMS,
                )
        val canPostNotifications =
            appContext?.let(NotificationPermissionGuard::canPostNotifications) ?: true
        _uiState.update {
            it.copy(
                actionFeedbackMessage =
                    if (canPostNotifications) {
                        resolveText(
                            R.string.inbox_feedback_reminder_set_format,
                            "Reminder set for $formatted",
                            formatted,
                        )
                    } else {
                        resolveText(
                            R.string.inbox_feedback_reminder_saved_notifications_blocked_format,
                            "Reminder saved for $formatted, but notifications are turned off. Allow notifications in Settings to receive alerts.",
                            formatted,
                        )
                    },
            )
        }
        persistRemindMeEntry(
            canonicalSource = canonicalSource,
            title = title,
            sender = sender,
            targetEpochMillis = targetEpochMillis,
            nowMillis = nowMillis,
        )
    }

    private fun resolveRemindMeCanonicalSource(rawMessageId: String?): Pair<MessageProtocol, Long>? {
        val trimmed = rawMessageId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val canonical = parseCanonicalPinnedMessageId(trimmed.lowercase(Locale.ROOT))
        if (canonical != null) return canonical
        return trimmed.toLongOrNull()?.takeIf { it > 0L }?.let { MessageProtocol.SMS to it }
    }

    private suspend fun isRemindMeSourceSuppressed(
        protocol: MessageProtocol,
        providerId: Long,
    ): Boolean {
        val trashDao = vaultTrashDao ?: return false
        if (trashDao.findTombstoneByProviderId(protocol, providerId) != null) return true
        val meta = trashDao.findByProviderMessage(protocol, providerId)
        return meta != null && meta.storageState != MessageStorageState.PROVIDER_BACKED
    }

    private fun buildDefaultRemindMeTitle(
        sender: String,
        message: EvaluatedSmsMessage?,
        allowBodySnippet: Boolean = true,
    ): String {
        val snippet =
            if (allowBodySnippet) {
                message
                    ?.sms
                    ?.body
                    ?.trim()
                    ?.take(80)
                    .orEmpty()
            } else {
                ""
            }
        return if (snippet.isNotEmpty()) {
            resolveText(
                R.string.inbox_reminder_follow_up_with_snippet_format,
                "Follow up with $sender: $snippet",
                sender,
                snippet,
            )
        } else {
            resolveText(
                R.string.inbox_reminder_follow_up_format,
                "Follow up with $sender",
                sender,
            )
        }
    }

    private fun persistRemindMeEntry(
        canonicalSource: Pair<MessageProtocol, Long>?,
        title: String,
        sender: String,
        targetEpochMillis: Long,
        nowMillis: Long,
    ) {
        val coordinator = directBootScheduleCoordinator
        val dao = reminderDao
        if (coordinator == null && dao == null) return
        val sourceMessageId = canonicalSource?.second?.takeIf { canonicalSource.first == MessageProtocol.SMS }
        val reminderId = UUID.randomUUID().toString()
        val scheduleId = UUID.randomUUID().toString()
        val fallbackReminder =
            ReminderEntity(
                reminderId = reminderId,
                sourceMessageId = sourceMessageId,
                reminderType = REMINDER_TYPE_MESSAGE_FOLLOW_UP,
                title = title,
                providerName = sender.ifEmpty { null },
                eventEpochMillis = targetEpochMillis,
                status = REMINDER_STATUS_ACTIVE,
                createdAtEpochMillis = nowMillis,
                updatedAtEpochMillis = nowMillis,
            )
        viewModelScope.launch(ioDispatcher) {
            if (canonicalSource != null &&
                isRemindMeSourceSuppressed(canonicalSource.first, canonicalSource.second)
            ) {
                return@launch
            }
            if (coordinator != null) {
                runCatching {
                    coordinator.scheduleReminder(
                        reminderId = reminderId,
                        scheduleId = scheduleId,
                        reminderType = ReminderType.CUSTOM,
                        title = title,
                        providerName = sender.ifEmpty { null },
                        eventEpochMillis = targetEpochMillis,
                        triggerEpochMillis = targetEpochMillis,
                        nowEpochMillis = nowMillis,
                        sourceMessageId = sourceMessageId,
                    )
                }.onFailure { dao?.upsert(fallbackReminder) }
            } else {
                dao?.upsert(fallbackReminder)
            }
        }
    }

    fun emptySpamMessages(onPersistDelete: ((List<EvaluatedSmsMessage>) -> Unit)? = null) {
        val snapshot = _uiState.value
        val spamMessages =
            snapshot.messages.filter { item ->
                item.decision.phishingBanner != null || snapshot.isSpamThread
            }
        if (spamMessages.isEmpty()) return
        val spamIds = spamMessages.mapTo(HashSet(spamMessages.size)) { it.sms.messageId }
        val deletedPinnedIds = snapshot.pinnedMessages.map { it.messageId }.filter { it in spamIds }
        val count = spamMessages.size
        val summary =
            resolveQuantityText(
                resId = R.plurals.inbox_cleared_spam_summary,
                quantity = count,
                fallback = if (count == 1) "Cleared 1 spam message" else "Cleared $count spam messages",
                count,
            )
        val clearedFeedback = resolveText(R.string.inbox_feedback_spam_cleared, "Spam cleared")
        if ((pendingJumpTarget as? PendingJumpTarget.PinnedMessage)?.targetId in spamIds ||
            (pendingJumpTarget as? PendingJumpTarget.FailedMessage)?.targetId in spamIds
        ) {
            pendingJumpTarget = null
        }
        if (_uiState.value.editingFailedMessage?.messageId in spamIds) {
            clearEditingFailedMessageAndRestoreDraft()
        }
        _uiState.update { current ->
            val updatedPins =
                if (deletedPinnedIds.isNotEmpty()) {
                    current.pinnedMessages.filterNot { it.messageId in spamIds }
                } else {
                    current.pinnedMessages
                }
            current.copy(
                messages = current.messages.filterNot { it.sms.messageId in spamIds },
                selectedMessageIds = current.selectedMessageIds - spamIds,
                pinnedMessages = updatedPins,
                activePinnedMessageIndex =
                    resolveNextActivePinnedIndex(current.pinnedMessages, current.activePinnedMessageIndex, updatedPins),
                failedSendSummary =
                    current.failedSendSummary.copy(
                        failedMessages =
                            current.failedSendSummary.failedMessages.filterNot { it.messageId in spamIds },
                        activeViewIndex = -1,
                    ),
                pendingUndoAction =
                    ConversationUndoAction.BatchDelete(
                        deletedMessages = spamMessages,
                        summaryMessage = summary,
                    ),
                actionFeedbackMessage = clearedFeedback,
            )
        }
        for (deletedPinnedId in deletedPinnedIds) {
            clearStalePinnedMessageAsync(threadId = boundThreadId, messageId = deletedPinnedId)
        }
        onPersistDelete?.invoke(spamMessages)
    }

    private suspend fun restorePersistedChatNotificationAndSnoozeState(
        threadId: Long,
        address: String,
        expectedGeneration: Long,
    ) {
        val now = System.currentTimeMillis()
        val restored =
            withContext(ioDispatcher) {
                loadRestoredChatSettings(threadId = threadId, address = address, nowMillis = now)
            }
        val isTrustedSender =
            withContext(ioDispatcher) {
                isAddressTrustedInDao(address)
            }
        if (bindGeneration.get() != expectedGeneration) return
        cachedUnansweredNudgesEnabled = restored.unansweredNudgesEnabled
        cachedUnansweredNudgeSuppression = restored.unansweredNudgeSuppression
        cachedThreadArchived = restored.isArchived
        _uiState.update { current ->
            val threadKey = resolveCanonicalNotificationThreadKey(threadId, address)
            val effectiveIsSpamThread = if (isTrustedSender) false else current.isSpamThread
            val evaluatedNudge =
                computeActiveUnansweredNudge(
                    threadKey = threadKey,
                    messages = current.messages,
                    outboundMetaByMessageId = current.outboundMetaByMessageId,
                    isMuted = isConversationMutedAt(restored.isMuted, restored.snoozedUntilEpochMillis, now),
                    isSpamThread = effectiveIsSpamThread,
                    hasDraft = _replyDraftState.value.draft.isNotBlank() || current.replyDraft.isNotBlank(),
                    nowMillis = now,
                )
            current.copy(
                snoozedUntilEpochMillis = restored.snoozedUntilEpochMillis.takeIf { isSnoozeActiveAt(it, now) },
                isChatMuted = restored.isMuted,
                isChatArchived = restored.isArchived,
                chatNotificationMode = restored.notificationMode,
                chatVibrationPattern = restored.vibrationPattern,
                chatThemeColor = restored.themeColor,
                conversationSignatureOverride =
                    if (hasUserChangedConversationSignatureOverride) {
                        current.conversationSignatureOverride
                    } else {
                        restored.signatureOverride
                    },
                chatWallpaper = restored.wallpaper,
                threadAutoDeleteWindow = restored.autoDeleteWindow,
                showIphoneReactionsAsEmoji = restored.showIphoneReactionsAsEmoji,
                activeUnansweredNudge = evaluatedNudge,
                customGroupName = restored.customGroupName,
                isMarkedNotSpam = current.isMarkedNotSpam || isTrustedSender,
                isSpamThread = effectiveIsSpamThread,
            )
        }
    }

    private suspend fun isAddressTrustedInDao(address: String): Boolean {
        val dao = trustedSenderDao ?: return false
        val normalized = BlockRuleMatcher.normalizeTrustedSenderAddress(address)
        if (normalized.isEmpty()) return false
        return dao.existsByNormalizedAddress(normalized)
    }

    private suspend fun loadRestoredChatSettings(
        threadId: Long,
        address: String,
        nowMillis: Long,
    ): RestoredChatSettings {
        val threadIdOpt = threadId.takeIf { it > 0L }
        val snoozeStatus =
            PerThreadNotificationChannelManager.reconcileChatSnoozeState(
                appMetadataDao = appMetadataDao,
                threadTriageStateDao = threadTriageStateDao,
                conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
                threadId = threadIdOpt,
                sender = address,
                nowMillis = nowMillis,
            )
        val nudgeThreadKey = resolveCanonicalNotificationThreadKey(threadId, address)
        val canonicalKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(
                threadId = threadIdOpt,
                sender = address,
            ) ?: nudgeThreadKey
        val snoozeCandidateKeys =
            if (snoozeStatus == ChatSnoozeStatus.ACTIVE) {
                PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(
                    threadId = threadIdOpt,
                    sender = address,
                )
            } else {
                emptyList()
            }
        val modeKey = buildChatNotificationModeMetadataKey(nudgeThreadKey)
        val themeColorKey = buildChatThemeColorMetadataKey(canonicalKey)
        val wallpaperKey = buildChatWallpaperMetadataKey(canonicalKey)
        val signatureOverrideCandidateKeys =
            buildSignatureOverrideCandidateKeys(threadIdOpt = threadIdOpt, address = address, canonicalKey = canonicalKey)
        val metadataKeys =
            collectRestoredChatMetadataKeys(
                snoozeCandidateKeys = snoozeCandidateKeys,
                modeKey = modeKey,
                themeColorKey = themeColorKey,
                wallpaperKey = wallpaperKey,
                nudgeThreadKey = nudgeThreadKey,
                canonicalKey = canonicalKey,
                signatureOverrideCandidateKeys = signatureOverrideCandidateKeys,
            )
        return resolveRestoredChatSettingsAsync(
            threadId = threadId,
            threadIdOpt = threadIdOpt,
            address = address,
            nowMillis = nowMillis,
            snoozeStatus = snoozeStatus,
            snoozeCandidateKeys = snoozeCandidateKeys,
            nudgeThreadKey = nudgeThreadKey,
            canonicalKey = canonicalKey,
            modeKey = modeKey,
            themeColorKey = themeColorKey,
            wallpaperKey = wallpaperKey,
            signatureOverrideCandidateKeys = signatureOverrideCandidateKeys,
            metadataKeys = metadataKeys,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun resolveRestoredChatSettingsAsync(
        threadId: Long,
        threadIdOpt: Long?,
        address: String,
        nowMillis: Long,
        snoozeStatus: ChatSnoozeStatus,
        snoozeCandidateKeys: List<String>,
        nudgeThreadKey: String,
        canonicalKey: String,
        modeKey: String,
        themeColorKey: String,
        wallpaperKey: String,
        signatureOverrideCandidateKeys: List<String>,
        metadataKeys: Set<String>,
    ): RestoredChatSettings =
        coroutineScope {
            val effectivePrefDeferred =
                async {
                    PerThreadNotificationChannelManager.resolveEffectivePreferenceForConversation(
                        preferenceDao = conversationNotificationPreferenceDao,
                        appMetadataDao = appMetadataDao,
                        threadId = threadIdOpt,
                        sender = address,
                    )
                }
            val triageFlagsDeferred = async { loadTriageFlags(threadId = threadId, address = address) }
            val autoDeleteWindowDeferred = async { loadThreadAutoDeleteWindow(threadId = threadId, address = address) }
            val metadataByKeyDeferred = async { loadMetadataValuesConcurrently(metadataKeys) }

            val effectivePref = effectivePrefDeferred.await()
            val (triageMuted, triageArchived) = triageFlagsDeferred.await()
            val autoDeleteWindow = autoDeleteWindowDeferred.await()
            val metadataByKey = metadataByKeyDeferred.await()
            val prefActiveMutedUntil = effectivePref?.mutedUntilEpochMillis?.takeIf { it > nowMillis }
            val activeSnoozeUntil =
                prefActiveMutedUntil ?: readActiveSnoozeUntil(snoozeStatus, snoozeCandidateKeys, metadataByKey, nowMillis)
            val mode =
                effectivePref?.let { pref ->
                    ChatNotificationMode.fromAlertLevel(
                        PerThreadNotificationChannelManager.resolveEffectiveAlertLevel(pref, nowMillis),
                    )
                } ?: ChatNotificationMode.fromStorageValue(metadataByKey[modeKey])
            val themeColor = ChatThemeColor.fromStorageValue(metadataByKey[themeColorKey])
            val restoredWallpaper = resolveRestoredWallpaper(metadataByKey[wallpaperKey])
            val signatureOverride =
                signatureOverrideCandidateKeys
                    .firstNotNullOfOrNull { key -> metadataByKey[key]?.takeIf { it.isNotBlank() } }
                    ?.let(SmsSignatureResolver::parseConversationOverride)
                    ?: ConversationSignatureOverride.Inherit
            buildRestoredChatSettings(
                nudgeThreadKey = nudgeThreadKey,
                canonicalKey = canonicalKey,
                activeSnoozeUntil = activeSnoozeUntil,
                effectivePref = effectivePref,
                triageMuted = triageMuted,
                triageArchived = triageArchived,
                mode = mode,
                themeColor = themeColor,
                wallpaper = restoredWallpaper,
                autoDeleteWindow = autoDeleteWindow,
                signatureOverride = signatureOverride,
                metadataByKey = metadataByKey,
                nowMillis = nowMillis,
            )
        }

    @Suppress("LongParameterList")
    private fun collectRestoredChatMetadataKeys(
        snoozeCandidateKeys: List<String>,
        modeKey: String,
        themeColorKey: String,
        wallpaperKey: String,
        nudgeThreadKey: String,
        canonicalKey: String,
        signatureOverrideCandidateKeys: List<String>,
    ): Set<String> =
        buildSet {
            addAll(snoozeCandidateKeys)
            add(modeKey)
            add(themeColorKey)
            add(wallpaperKey)
            addAll(signatureOverrideCandidateKeys)
            add(PREF_SHOW_IPHONE_REACTIONS_AS_EMOJI)
            add(PREF_UNANSWERED_NUDGES_ENABLED)
            if (nudgeThreadKey.isNotBlank()) add(buildUnansweredNudgeMetadataKey(nudgeThreadKey))
            if (canonicalKey.isNotBlank()) {
                add(buildUnansweredNudgeMetadataKey(canonicalKey))
                add(buildGroupCustomNameMetadataKey(canonicalKey))
            }
        }

    private suspend fun loadMetadataValuesConcurrently(keys: Set<String>): Map<String, String?> {
        val dao = appMetadataDao ?: return emptyMap()
        if (keys.isEmpty()) return emptyMap()
        val entitiesByKey =
            runCatching { dao.getByKeys(keys.toList()) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
                .associateBy({ it.metadataKey }, { it.metadataValue })
        return keys.associateWith { key -> entitiesByKey[key] }
    }

    private suspend fun loadTriageFlags(
        threadId: Long,
        address: String,
    ): Pair<Boolean, Boolean> {
        val candidateKeys = resolveCandidateThreadKeys(threadId = threadId, address = address)
        val triageStates =
            threadTriageStateDao
                ?.getByThreadKeys(candidateKeys)
                .orEmpty()
        return triageStates.any { it.isMuted } to triageStates.any { it.isArchived }
    }

    private suspend fun loadThreadAutoDeleteWindow(
        threadId: Long,
        address: String,
    ): ThreadAutoDeleteWindow {
        val dao = threadAutoDeleteDao ?: return ThreadAutoDeleteWindow.OFF
        val candidateKeys = resolveCandidateThreadKeys(threadId = threadId, address = address)
        if (candidateKeys.isEmpty()) return ThreadAutoDeleteWindow.OFF
        val timersByKey =
            runCatching { dao.getByThreadKeys(candidateKeys) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
                .associateBy { it.threadKey }
        for (key in candidateKeys) {
            val window = timersByKey[key]?.toWindow()
            if (window != null && window.isEnabled) {
                return window
            }
        }
        return ThreadAutoDeleteWindow.OFF
    }

    @Suppress("LongParameterList")
    private fun buildRestoredChatSettings(
        nudgeThreadKey: String,
        canonicalKey: String,
        activeSnoozeUntil: Long?,
        effectivePref: ConversationNotificationPreferenceEntity?,
        triageMuted: Boolean,
        triageArchived: Boolean,
        mode: ChatNotificationMode,
        themeColor: ChatThemeColor,
        wallpaper: ChatWallpaperConfig = ChatWallpaperConfig.DEFAULT,
        autoDeleteWindow: ThreadAutoDeleteWindow = ThreadAutoDeleteWindow.OFF,
        signatureOverride: ConversationSignatureOverride = ConversationSignatureOverride.Inherit,
        metadataByKey: Map<String, String?>,
        nowMillis: Long = System.currentTimeMillis(),
    ): RestoredChatSettings {
        val primarySuppression =
            nudgeThreadKey
                .takeIf { it.isNotBlank() }
                ?.let { UnansweredNudgeSuppression.parse(metadataByKey[buildUnansweredNudgeMetadataKey(it)]) }
        val fallbackSuppression =
            canonicalKey
                .takeIf { it.isNotBlank() && it != nudgeThreadKey }
                ?.let { UnansweredNudgeSuppression.parse(metadataByKey[buildUnansweredNudgeMetadataKey(it)]) }
        val customGroupName =
            canonicalKey
                .takeIf { it.isNotBlank() }
                ?.let { normalizeCustomGroupName(metadataByKey[buildGroupCustomNameMetadataKey(it)]) }
        return RestoredChatSettings(
            snoozedUntilEpochMillis = activeSnoozeUntil,
            isMuted = activeSnoozeUntil != null || (effectivePref?.isEffectivelyMutedAt(nowMillis) == true) || triageMuted,
            notificationMode = mode,
            vibrationPattern = effectivePref?.resolvedVibrationPattern() ?: ConversationVibrationPattern.DEFAULT,
            themeColor = themeColor,
            wallpaper = wallpaper,
            autoDeleteWindow = autoDeleteWindow,
            showIphoneReactionsAsEmoji = parseShowIphoneReactionsPreference(metadataByKey[PREF_SHOW_IPHONE_REACTIONS_AS_EMOJI]),
            unansweredNudgesEnabled = parseUnansweredNudgesPreference(metadataByKey[PREF_UNANSWERED_NUDGES_ENABLED]),
            unansweredNudgeSuppression = primarySuppression ?: fallbackSuppression,
            isArchived = triageArchived,
            customGroupName = customGroupName,
            signatureOverride = signatureOverride,
        )
    }

    private fun readActiveSnoozeUntil(
        snoozeStatus: ChatSnoozeStatus,
        candidateSnoozeKeys: List<String>,
        metadataByKey: Map<String, String?>,
        nowMillis: Long,
    ): Long? {
        if (snoozeStatus != ChatSnoozeStatus.ACTIVE) return null
        return candidateSnoozeKeys.firstNotNullOfOrNull { key ->
            metadataByKey[key]
                ?.trim()
                ?.toLongOrNull()
                ?.takeIf { it > nowMillis }
        }
    }

    private data class RestoredChatSettings(
        val snoozedUntilEpochMillis: Long?,
        val isMuted: Boolean,
        val notificationMode: ChatNotificationMode,
        val vibrationPattern: ConversationVibrationPattern = ConversationVibrationPattern.DEFAULT,
        val themeColor: ChatThemeColor,
        val wallpaper: ChatWallpaperConfig = ChatWallpaperConfig.DEFAULT,
        val autoDeleteWindow: ThreadAutoDeleteWindow = ThreadAutoDeleteWindow.OFF,
        val showIphoneReactionsAsEmoji: Boolean = true,
        val unansweredNudgesEnabled: Boolean = true,
        val unansweredNudgeSuppression: UnansweredNudgeSuppression? = null,
        val isArchived: Boolean = false,
        val customGroupName: String? = null,
        val signatureOverride: ConversationSignatureOverride = ConversationSignatureOverride.Inherit,
    )

    private fun buildSignatureOverrideCandidateKeys(
        threadIdOpt: Long?,
        address: String,
        canonicalKey: String,
    ): List<String> =
        PerThreadNotificationChannelManager
            .candidateThreadKeys(threadId = threadIdOpt, sender = address)
            .plus(canonicalKey)
            .distinct()
            .map(SmsSignatureResolver::threadSignatureKey)

    private fun buildChatThemeColorMetadataKey(threadKey: String): String = "$CHAT_THEME_COLOR_METADATA_PREFIX$threadKey"

    private fun buildChatWallpaperMetadataKey(threadKey: String): String = "$CHAT_WALLPAPER_METADATA_PREFIX$threadKey"

    private fun resolveRestoredWallpaper(raw: String?): ChatWallpaperConfig {
        val parsed = ChatWallpaperConfig.fromStorageJson(raw)
        if (parsed.kind != ChatWallpaperKind.PHOTO) return parsed
        val context = appContext ?: return parsed
        val resolvedFile = ConversationWallpaperStorage.resolvePhotoFile(context, parsed.photoFileName)
        return if (resolvedFile != null) parsed else ChatWallpaperConfig.DEFAULT
    }

    private fun resolveCanonicalNotificationThreadKey(
        threadId: Long,
        address: String,
    ): String =
        if (threadId > 0L) {
            "thread:$threadId"
        } else {
            val normalized = SenderAddressNormalizer.DEFAULT.normalize(address)
            if (normalized.isNotEmpty()) "sender:$normalized" else "sender:unknown"
        }

    private fun buildChatNotificationModeMetadataKey(threadKey: String): String = "$CHAT_NOTIF_MODE_METADATA_PREFIX$threadKey"

    private fun resolveSnoozeThreadKey(
        threadId: Long,
        address: String,
    ): String =
        if (threadId > 0L) {
            "thread_$threadId"
        } else {
            SenderAddressNormalizer.DEFAULT.normalize(address).ifEmpty { "thread_unknown" }
        }

    private fun buildChatSnoozeMetadataKey(threadKey: String): String = "$CHAT_SNOOZE_METADATA_PREFIX$threadKey"

    private fun buildMessageSubIdMap(records: List<ThreadSmsRecord>): Map<String, Int> {
        val result = LinkedHashMap<String, Int>(records.size)
        for (rec in records) {
            if (rec.subId >= 0) {
                result[rec.stableMessageId] = rec.subId
            }
        }
        return result
    }

    private fun buildMessageSimLabelMap(
        subIdByMessageId: Map<String, Int>,
        activeSims: List<ActiveSimSlot>,
    ): Map<String, String> {
        if (subIdByMessageId.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>(subIdByMessageId.size)
        for ((messageId, subId) in subIdByMessageId) {
            resolveSimLabel(subId, activeSims)?.let { label ->
                result[messageId] = label
            }
        }
        return result
    }

    override fun onCleared() {
        flushPendingDelayedSendOnExit()
        forwardSendDelayCoordinator.cancel()
        galleryLoadJob?.cancel()
        gallerySizeEnrichmentJob?.cancel()
        super.onCleared()
    }

    companion object {
        private const val MAX_GALLERY_PART_SIZE_CACHE_ENTRIES = 1024
        private const val DEFAULT_DRAFT_DEBOUNCE_MS = 350L
        private const val DEFAULT_SEND_DELAY_TICK_MS = 1_000L
        private const val CHAT_FONT_SCALE_PERSIST_DEBOUNCE_MS = 150L
        private const val THREAD_SIM_KEY_PREFIX = "thread_sim:"
        private const val CHAT_SNOOZE_METADATA_PREFIX = "chat_snooze:"
        private const val CHAT_NOTIF_MODE_METADATA_PREFIX = "chat_notif_mode:"
        private const val CHAT_THEME_COLOR_METADATA_PREFIX = "chat_theme_color:"
        internal const val CHAT_WALLPAPER_METADATA_PREFIX = "chat_wallpaper:"
        private const val THREAD_GALLERY_MAX_MESSAGES = 500
        private const val BLOCK_RULE_TYPE_SENDER = "SENDER"
        private const val BLOCK_RULE_TYPE_NUMBER = "NUMBER"
        private const val REMINDER_TYPE_MESSAGE_FOLLOW_UP = "MESSAGE_FOLLOW_UP"
        private const val REMINDER_STATUS_ACTIVE = "ACTIVE"

        private const val BUBBLE_TIME_PATTERN = "h:mm a"
        private const val DAY_SAME_YEAR_PATTERN = "d MMM"
        private const val DAY_OTHER_YEAR_PATTERN = "d MMM yyyy"

        internal fun replyDraftMetadataKey(
            threadId: Long,
            address: String,
        ): String? = ThreadReplyDraftMetadataKeys.replyDraftKey(threadId = threadId, address = address)

        internal fun replySubjectDraftMetadataKey(
            threadId: Long,
            address: String,
        ): String? = ThreadReplyDraftMetadataKeys.replySubjectDraftKey(threadId = threadId, address = address)

        internal fun replyAttachmentsDraftMetadataKey(
            threadId: Long,
            address: String,
        ): String? = ThreadReplyDraftMetadataKeys.replyAttachmentsDraftKey(threadId = threadId, address = address)

        internal fun threadSimMetadataKey(
            threadId: Long,
            address: String,
        ): String? {
            val trimmed = address.trim()
            return when {
                threadId > 0L -> "${THREAD_SIM_KEY_PREFIX}thread:$threadId"
                trimmed.isNotEmpty() -> "${THREAD_SIM_KEY_PREFIX}addr:${trimmed.lowercase(Locale.ROOT)}"
                else -> null
            }
        }

        internal fun resolveEffectiveSubscriptionId(
            availableSims: List<ActiveSimSlot>,
            manualSubscriptionId: Int?,
            persistedThreadSubscriptionId: Int?,
            threadRecords: List<ThreadSmsRecord>,
        ): Int {
            if (availableSims.isEmpty()) {
                return SubscriptionManager.INVALID_SUBSCRIPTION_ID
            }
            val activeIds = availableSims.mapTo(HashSet(availableSims.size)) { it.subscriptionId }
            val resolved =
                when {
                    manualSubscriptionId != null && manualSubscriptionId in activeIds -> manualSubscriptionId
                    persistedThreadSubscriptionId != null && persistedThreadSubscriptionId in activeIds ->
                        persistedThreadSubscriptionId
                    else ->
                        threadRecords.lastOrNull { it.subId >= 0 && it.subId in activeIds }?.subId
                            ?: availableSims.firstOrNull { it.isDefaultSms }?.subscriptionId
                            ?: availableSims.first().subscriptionId
                }
            return resolved
        }

        internal fun resolveSimLabel(
            subscriptionId: Int,
            activeSims: List<ActiveSimSlot>,
        ): String? = SubscriptionIdExtractor.resolveActiveSimBadgeLabel(subscriptionId, activeSims)

        internal fun formatBubbleTime(
            timestampEpochMs: Long,
            zoneId: ZoneId = ZoneId.systemDefault(),
            locale: Locale = Locale.getDefault(),
        ): String {
            if (timestampEpochMs <= 0L) return ""
            return runCatching {
                Instant
                    .ofEpochMilli(timestampEpochMs)
                    .atZone(zoneId)
                    .format(InboxFormattingCache.dateTimeFormatter(BUBBLE_TIME_PATTERN, locale))
            }.getOrDefault("")
        }

        internal fun formatDaySeparatorLabel(
            timestampEpochMs: Long,
            today: LocalDate = LocalDate.now(ZoneId.systemDefault()),
            locale: Locale = Locale.getDefault(),
        ): String {
            if (timestampEpochMs <= 0L) return "Today"
            val date =
                runCatching {
                    Instant
                        .ofEpochMilli(timestampEpochMs)
                        .atZone(ZoneId.systemDefault())
                        .toLocalDate()
                }.getOrNull() ?: return "Today"
            return when {
                date == today -> "Today"
                date == today.minusDays(1) -> "Yesterday"
                date.year == today.year ->
                    date.format(InboxFormattingCache.dateTimeFormatter(DAY_SAME_YEAR_PATTERN, locale))
                else ->
                    date.format(InboxFormattingCache.dateTimeFormatter(DAY_OTHER_YEAR_PATTERN, locale))
            }
        }

        internal const val MAX_IN_MEMORY_SEARCH_RECORDS = 1_500
        const val DEFAULT_THREAD_SEARCH_DEBOUNCE_MS = 250L
        internal const val DEFAULT_IN_MEMORY_THREAD_SEARCH_DEBOUNCE_MS = 30L

        internal val CHRONOLOGICAL_RECORD_COMPARATOR: Comparator<ThreadSmsRecord> =
            compareBy<ThreadSmsRecord> { it.timestampEpochMs }
                .thenBy { it.providerId }
                .thenBy { if (it.isMms) 1 else 0 }

        internal fun mergeThreadRecordsChronologically(
            older: List<ThreadSmsRecord>,
            newer: List<ThreadSmsRecord>,
        ): List<ThreadSmsRecord> = ChronologicalRecordMerger.merge(older, newer)

        internal fun mapOutboundSmsFailureMessage(
            rawReason: String?,
            resolveText: (resId: Int, fallback: String) -> String = { _, fallback -> fallback },
        ): String {
            val normalized = rawReason?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return when {
                normalized.contains("default sms role") || normalized.contains("role_sms") ->
                    resolveText(
                        R.string.inbox_sms_send_failed_default_role,
                        "Set this app as your default SMS app to send messages. Your draft was preserved so you can retry.",
                    )
                normalized.contains("missing recipient") || normalized.contains("missing message") ->
                    resolveText(
                        R.string.inbox_sms_send_failed_missing_fields,
                        "Add a recipient and message text before sending. Your draft was preserved so you can retry.",
                    )
                normalized.contains("airplane") ||
                    normalized.contains("no service") ||
                    normalized.contains("radio off") ||
                    normalized.contains("no signal") ->
                    resolveText(
                        R.string.inbox_sms_send_failed_no_signal,
                        "Couldn't send message because there's no mobile signal. Your draft was preserved so you can retry.",
                    )
                normalized.contains("permission") || normalized.contains("securityexception") ->
                    resolveText(
                        R.string.inbox_sms_send_failed_permission,
                        "SMS permission is required to send messages. Your draft was preserved so you can retry.",
                    )
                else ->
                    resolveText(
                        R.string.inbox_sms_send_failed_preserved,
                        "Failed to send message. Your draft was preserved so you can retry.",
                    )
            }
        }
    }
}

internal object ThreadGalleryImageCacheErasureHook {
    private val registered =
        java.util.concurrent.atomic
            .AtomicBoolean(false)

    fun ensureRegistered() {
        if (registered.compareAndSet(false, true)) {
            DatabaseDataErasureNotifier.registerListener {
                clearSampledLocalImageCache()
                ConversationMediaPreviewCache.evictAll()
            }
        }
    }
}

private object ChronologicalRecordMerger {
    fun merge(
        older: List<ThreadSmsRecord>,
        newer: List<ThreadSmsRecord>,
    ): List<ThreadSmsRecord> {
        if (older.isEmpty() && newer.isEmpty()) return emptyList()
        if (isNonDecreasing(older) && isNonDecreasing(newer)) {
            val newerIds = collectUniqueIdsOrNull(newer)
            if (newerIds != null) {
                return mergeOrdered(older, newer, newerIds)
            }
        }
        return mergeFallback(older, newer)
    }

    private fun isNonDecreasing(records: List<ThreadSmsRecord>): Boolean {
        val comparator = LiveConversationViewModel.CHRONOLOGICAL_RECORD_COMPARATOR
        for (i in 1 until records.size) {
            if (comparator.compare(records[i - 1], records[i]) > 0) {
                return false
            }
        }
        return true
    }

    private fun collectUniqueIdsOrNull(records: List<ThreadSmsRecord>): HashSet<String>? {
        val ids = HashSet<String>((records.size * 4) / 3 + 1)
        for (rec in records) {
            if (!ids.add(rec.stableMessageId)) {
                return null
            }
        }
        return ids
    }

    private fun mergeOrdered(
        older: List<ThreadSmsRecord>,
        newer: List<ThreadSmsRecord>,
        seenIds: HashSet<String>,
    ): List<ThreadSmsRecord> {
        val comparator = LiveConversationViewModel.CHRONOLOGICAL_RECORD_COMPARATOR
        val merged = ArrayList<ThreadSmsRecord>(older.size + newer.size)
        var olderIdx = 0
        var newerIdx = 0
        while (olderIdx < older.size && newerIdx < newer.size) {
            val olderRec = older[olderIdx]
            if (olderRec.stableMessageId in seenIds) {
                olderIdx++
            } else if (comparator.compare(olderRec, newer[newerIdx]) <= 0) {
                seenIds.add(olderRec.stableMessageId)
                merged.add(olderRec)
                olderIdx++
            } else {
                merged.add(newer[newerIdx])
                newerIdx++
            }
        }
        while (olderIdx < older.size) {
            val olderRec = older[olderIdx++]
            if (seenIds.add(olderRec.stableMessageId)) {
                merged.add(olderRec)
            }
        }
        while (newerIdx < newer.size) {
            merged.add(newer[newerIdx++])
        }
        return merged
    }

    private fun mergeFallback(
        older: List<ThreadSmsRecord>,
        newer: List<ThreadSmsRecord>,
    ): List<ThreadSmsRecord> {
        val byId = LinkedHashMap<String, ThreadSmsRecord>(older.size + newer.size)
        for (rec in older) {
            byId[rec.stableMessageId] = rec
        }
        for (rec in newer) {
            byId[rec.stableMessageId] = rec
        }
        return byId.values.sortedWith(LiveConversationViewModel.CHRONOLOGICAL_RECORD_COMPARATOR)
    }
}

internal enum class ThreadHydrationStageForTest {
    SENDER_CONTACT_LOOKUP,
    MESSAGE_DELTA_EVALUATION,
    GROUP_MMS_RESOLUTION,
    SMS_FAILURE_LOOKUP,
}
