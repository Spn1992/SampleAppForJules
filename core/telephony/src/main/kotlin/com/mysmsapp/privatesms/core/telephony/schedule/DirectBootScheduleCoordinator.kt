package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager
import androidx.core.app.AlarmManagerCompat
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentSource
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageVaultMatcher
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.model.DeliveryStage
import com.mysmsapp.privatesms.core.model.DeliveryTitleNormalizer
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.model.ExactAlarmDeliveryMode
import com.mysmsapp.privatesms.core.model.PendingIntentRequestCodes
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationShadeSnoozeDuration
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.telephony.R
import com.mysmsapp.privatesms.core.telephony.SystemCapabilitySnapshotCoordinator
import dagger.Binds
import dagger.Module
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

enum class ReconcileReason {
    APP_STARTUP,
    FOREGROUND_RESUME,
    LOCKED_BOOT_COMPLETED,
    BOOT_COMPLETED,
    USER_UNLOCKED,
    PACKAGE_REPLACED,
    TIME_OR_TIMEZONE_CHANGED,
    EXACT_ALARM_PERMISSION_CHANGED,
    WORK_MANAGER_FALLBACK,
    BACKUP_RESTORED,
}

data class ExtractedReminderRequest(
    val reminderId: String,
    val sourceMessageId: Long?,
    val reminderType: ReminderType,
    val title: String,
    val providerName: String?,
    val eventEpochMillis: Long,
    val triggerEpochMillisList: List<Long>,
    val amountPaise: Long? = null,
    val referenceCode: String? = null,
    val status: ReminderStatus = ReminderStatus.ACTIVE,
    val sourceMessageTimestampEpochMillis: Long? = null,
    val deliveryStage: DeliveryStage? = null,
)

data class ReminderScheduleRequest(
    val reminderId: String = UUID.randomUUID().toString(),
    val scheduleId: String = UUID.randomUUID().toString(),
    val reminderType: ReminderType,
    val title: String,
    val providerName: String? = null,
    val eventEpochMillis: Long,
    val triggerEpochMillis: Long,
    val amountPaise: Long? = null,
    val referenceCode: String? = null,
    val recurrenceRule: String? = null,
    val sourceMessageId: Long? = null,
)

data class AutoReconciledBillPayment(
    val matchedTransactionId: String,
    val paymentEpochMillis: Long,
    val amountPaise: Long? = null,
)

data class ManualBillPaymentOutcome(
    val logged: Boolean,
    val settledCurrentCycle: Boolean = false,
    val advancedToNextCycleEpochMillis: Long? = null,
    val duplicateLinkedTransaction: Boolean = false,
    val unsupportedCurrency: Boolean = false,
)

interface FallbackWorkScheduler {
    fun scheduleInexactFallbackWork(
        uniqueKey: String,
        delayMillis: Long,
    )

    fun cancelInexactFallbackWork(uniqueKey: String)
}

@Singleton
class WorkManagerFallbackWorkScheduler
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : FallbackWorkScheduler {
        override fun scheduleInexactFallbackWork(
            uniqueKey: String,
            delayMillis: Long,
        ) {
            runCatching {
                val constraints =
                    Constraints
                        .Builder()
                        .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                        .build()
                val request =
                    OneTimeWorkRequestBuilder<ScheduleFallbackWorker>()
                        .setInitialDelay(delayMillis.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                        .setConstraints(constraints)
                        .addTag(FALLBACK_WORK_TAG)
                        .build()
                WorkManager.getInstance(context).enqueueUniqueWork(
                    "$FALLBACK_WORK_PREFIX$uniqueKey",
                    ExistingWorkPolicy.REPLACE,
                    request,
                )
            }
        }

        override fun cancelInexactFallbackWork(uniqueKey: String) {
            runCatching {
                WorkManager.getInstance(context).cancelUniqueWork("$FALLBACK_WORK_PREFIX$uniqueKey")
            }
        }

        companion object {
            const val FALLBACK_WORK_PREFIX = "privatesms_schedule_fallback_"
            const val FALLBACK_WORK_TAG = "privatesms_schedule_fallback"
        }
    }

@Module
@InstallIn(SingletonComponent::class)
abstract class FallbackWorkSchedulerModule {
    @Binds
    @Singleton
    abstract fun bindFallbackWorkScheduler(impl: WorkManagerFallbackWorkScheduler): FallbackWorkScheduler
}

class ScheduleFallbackWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface WorkerEntryPoint {
        fun coordinator(): DirectBootScheduleCoordinator
    }

    override suspend fun doWork(): Result {
        val entryPoint =
            EntryPointAccessors.fromApplication(
                applicationContext,
                WorkerEntryPoint::class.java,
            )
        entryPoint.coordinator().reconcileAll(ReconcileReason.WORK_MANAGER_FALLBACK)
        return Result.success()
    }
}

object AlarmTriggerIntentFactory {
    const val ACTION_ALARM_TRIGGER = "com.mysmsapp.privatesms.action.SCHEDULE_ALARM_TRIGGER"
    const val EXTRA_ITEM_TYPE = "extra_item_type"
    const val EXTRA_SCHEDULE_UUID = "extra_schedule_uuid"

    fun createAlarmPendingIntent(
        context: Context,
        itemType: DirectBootItemType,
        scheduleUuid: String,
    ): PendingIntent {
        val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
        val requestCode = PendingIntentRequestCodes.forAlarmTrigger(itemType, canonicalUuid)
        val intent = createExplicitIntent(context, itemType, canonicalUuid)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun createExplicitIntent(
        context: Context,
        itemType: DirectBootItemType,
        scheduleUuid: String,
    ): Intent {
        val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
        return Intent(context, ScheduleTriggerReceiver::class.java).apply {
            action = ACTION_ALARM_TRIGGER
            data = "privatesms://alarm/${itemType.name.lowercase()}/$canonicalUuid".toUri()
            putExtra(EXTRA_ITEM_TYPE, itemType.name)
            putExtra(EXTRA_SCHEDULE_UUID, canonicalUuid)
        }
    }
}

/**
 * Coordinates Direct Boot trigger persistence, `AlarmManager.canScheduleExactAlarms()`
 * reconciliation (`setExactAndAllowWhileIdle` vs `setAndAllowWhileIdle` + `WorkManager`),
 * redacted pre-unlock notifications, and `ACTION_USER_UNLOCKED` hydration.
 *
 * Security invariant:
 * Credential-encrypted DAOs and [ScheduledSmsRadioDispatcher] are injected via lazy [Provider]s
 * and are **never** dereferenced when `!userUnlockedChecker.isUserUnlocked()`.
 */
@Singleton
@Suppress("LongParameterList", "LargeClass")
class DirectBootScheduleCoordinator(
    private val context: Context,
    private val directBootIndexStore: DirectBootTriggerIndexStore,
    private val notificationHelper: ScheduleNotificationHelper,
    private val exactAlarmCapability: ExactAlarmCapability,
    private val userUnlockedChecker: UserUnlockedChecker,
    private val fallbackWorkScheduler: FallbackWorkScheduler,
    private val reminderDaoProvider: Provider<ReminderScheduleDao>,
    private val ledgerDaoProvider: Provider<ScheduledMessageLedgerDao>,
    private val radioDispatcherProvider: Provider<ScheduledSmsRadioDispatcher>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
    private val systemCapabilityCoordinator: SystemCapabilitySnapshotCoordinator? = null,
    private val vaultMembershipResolverProvider: Provider<VaultMembershipResolver>? = null,
    private val blockRuleDaoProvider: Provider<BlockRuleDao>? = null,
    private val blockRuleMatcherProvider: Provider<BlockRuleMatcher>? = null,
    private val threadTriageStateDaoProvider: Provider<ThreadTriageStateDao>? = null,
    private val conversationNotificationPreferenceDaoProvider: Provider<ConversationNotificationPreferenceDao>? = null,
    private val inboxThreadSummaryDaoProvider: Provider<InboxThreadSummaryDao>? = null,
    private val passbookDaoProvider: Provider<PassbookDao>? = null,
    private val appMetadataDaoProvider: Provider<AppMetadataDao>? = null,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        directBootIndexStore: DirectBootTriggerIndexStore,
        notificationHelper: ScheduleNotificationHelper,
        exactAlarmCapability: ExactAlarmCapability,
        userUnlockedChecker: UserUnlockedChecker,
        fallbackWorkScheduler: FallbackWorkScheduler,
        reminderDaoProvider: Provider<ReminderScheduleDao>,
        ledgerDaoProvider: Provider<ScheduledMessageLedgerDao>,
        radioDispatcherProvider: Provider<ScheduledSmsRadioDispatcher>,
        systemCapabilityCoordinator: SystemCapabilitySnapshotCoordinator,
        vaultMembershipResolverProvider: Provider<VaultMembershipResolver>,
        blockRuleDaoProvider: Provider<BlockRuleDao>,
        blockRuleMatcherProvider: Provider<BlockRuleMatcher>,
        threadTriageStateDaoProvider: Provider<ThreadTriageStateDao>,
        conversationNotificationPreferenceDaoProvider: Provider<ConversationNotificationPreferenceDao>,
        inboxThreadSummaryDaoProvider: Provider<InboxThreadSummaryDao>,
        passbookDaoProvider: Provider<PassbookDao>,
        appMetadataDaoProvider: Provider<AppMetadataDao>,
    ) : this(
        context = context,
        directBootIndexStore = directBootIndexStore,
        notificationHelper = notificationHelper,
        exactAlarmCapability = exactAlarmCapability,
        userUnlockedChecker = userUnlockedChecker,
        fallbackWorkScheduler = fallbackWorkScheduler,
        reminderDaoProvider = reminderDaoProvider,
        ledgerDaoProvider = ledgerDaoProvider,
        radioDispatcherProvider = radioDispatcherProvider,
        ioDispatcher = Dispatchers.IO,
        zoneIdProvider = ZoneId::systemDefault,
        systemCapabilityCoordinator = systemCapabilityCoordinator,
        vaultMembershipResolverProvider = vaultMembershipResolverProvider,
        blockRuleDaoProvider = blockRuleDaoProvider,
        blockRuleMatcherProvider = blockRuleMatcherProvider,
        threadTriageStateDaoProvider = threadTriageStateDaoProvider,
        conversationNotificationPreferenceDaoProvider = conversationNotificationPreferenceDaoProvider,
        inboxThreadSummaryDaoProvider = inboxThreadSummaryDaoProvider,
        passbookDaoProvider = passbookDaoProvider,
        appMetadataDaoProvider = appMetadataDaoProvider,
    )

    constructor(
        context: Context,
        directBootIndexStore: DirectBootTriggerIndexStore,
        notificationHelper: ScheduleNotificationHelper,
        exactAlarmCapability: ExactAlarmCapability,
        userUnlockedChecker: UserUnlockedChecker,
        fallbackWorkScheduler: FallbackWorkScheduler,
        reminderDaoProvider: Provider<ReminderScheduleDao>,
        ledgerDaoProvider: Provider<ScheduledMessageLedgerDao>,
        radioDispatcherProvider: Provider<ScheduledSmsRadioDispatcher>,
        ioDispatcher: CoroutineDispatcher,
        zoneIdProvider: () -> ZoneId,
    ) : this(
        context = context,
        directBootIndexStore = directBootIndexStore,
        notificationHelper = notificationHelper,
        exactAlarmCapability = exactAlarmCapability,
        userUnlockedChecker = userUnlockedChecker,
        fallbackWorkScheduler = fallbackWorkScheduler,
        reminderDaoProvider = reminderDaoProvider,
        ledgerDaoProvider = ledgerDaoProvider,
        radioDispatcherProvider = radioDispatcherProvider,
        ioDispatcher = ioDispatcher,
        zoneIdProvider = zoneIdProvider,
        systemCapabilityCoordinator = null,
    )

    private val reconcileMutex = Mutex()

    private class RefCountedMutex {
        val mutex = Mutex()
        var refCount = 0
    }

    private val scheduleItemLocks = HashMap<String, RefCountedMutex>()
    private val activeReconcileMutatedKeys = AtomicReference<MutableSet<String>?>(null)
    private val pendingLockedFiredKeys = ConcurrentHashMap.newKeySet<String>()

    private fun scheduleItemKey(
        itemType: DirectBootItemType,
        canonicalUuid: String,
    ): String = "${itemType.name}:${canonicalUuid.lowercase()}"

    private fun recordActiveReconcileMutation(key: String) {
        activeReconcileMutatedKeys.get()?.add(key)
    }

    private suspend fun <T> withScheduleItemLock(
        itemType: DirectBootItemType,
        canonicalUuid: String,
        block: suspend () -> T,
    ): T {
        val key = scheduleItemKey(itemType, canonicalUuid)
        val entry =
            synchronized(scheduleItemLocks) {
                scheduleItemLocks.getOrPut(key) { RefCountedMutex() }.also { it.refCount++ }
            }
        return try {
            entry.mutex.withLock {
                block()
            }
        } finally {
            synchronized(scheduleItemLocks) {
                entry.refCount--
                if (entry.refCount <= 0) {
                    scheduleItemLocks.remove(key, entry)
                }
            }
        }
    }

    private val _canScheduleExactAlarms =
        MutableStateFlow(
            systemCapabilityCoordinator
                ?.snapshot
                ?.value
                ?.takeIf { it.hasLoaded }
                ?.canScheduleExactAlarms
                ?: exactAlarmCapability.canScheduleExactAlarms(),
        )
    val canScheduleExactAlarms: StateFlow<Boolean> = _canScheduleExactAlarms.asStateFlow()

    private val _deliveryMode =
        MutableStateFlow(
            if (_canScheduleExactAlarms.value) {
                ExactAlarmDeliveryMode.EXACT
            } else {
                ExactAlarmDeliveryMode.INEXACT_FALLBACK
            },
        )
    val deliveryMode: StateFlow<ExactAlarmDeliveryMode> = _deliveryMode.asStateFlow()

    private val _armedDirectBootCount = MutableStateFlow(0)
    val armedDirectBootCount: StateFlow<Int> = _armedDirectBootCount.asStateFlow()

    private data class ArmedTriggerState(
        val triggerEpochMillis: Long,
        val appliedExact: Boolean,
        val isUnlocked: Boolean,
    )

    private val armedTriggerStates = ConcurrentHashMap<String, ArmedTriggerState>()

    private val reconcileAllCount = AtomicLong(0L)

    internal fun reconcileAllCountForTesting(): Long = reconcileAllCount.get()

    internal fun resetReconcileAllCountForTesting() {
        reconcileAllCount.set(0L)
    }

    private val exactAlarmCapabilityListener: (Boolean) -> Unit = { exactAllowed ->
        applyExactAlarmCapabilityState(exactAllowed)
    }

    init {
        val weakSelf = WeakReference(this)
        DatabaseDataErasureNotifier.registerListener {
            weakSelf.get()?.clearAllScheduledTriggersAndAlarms()
        }
        systemCapabilityCoordinator?.updateExactAlarmCapability(_canScheduleExactAlarms.value)
        systemCapabilityCoordinator?.registerExactAlarmCapabilityListener(exactAlarmCapabilityListener)
    }

    private fun applyExactAlarmCapabilityState(exactAllowed: Boolean) {
        _canScheduleExactAlarms.value = exactAllowed
        _deliveryMode.value =
            if (exactAllowed) {
                ExactAlarmDeliveryMode.EXACT
            } else {
                ExactAlarmDeliveryMode.INEXACT_FALLBACK
            }
    }

    fun refreshExactAlarmCapabilityState(): Boolean {
        val exactAllowed = exactAlarmCapability.canScheduleExactAlarms()
        applyExactAlarmCapabilityState(exactAllowed)
        systemCapabilityCoordinator?.updateExactAlarmCapability(exactAllowed)
        return exactAllowed
    }

    /**
     * Schedules a reminder in credential-encrypted Room storage, mirrors only its UUID,
     * trigger timestamp, and [DirectBootItemType] into the Tink-encrypted Direct Boot index,
     * and arms its alarm (or inexact fallback + WorkManager).
     */
    @Suppress("LongParameterList")
    suspend fun scheduleReminder(
        reminderId: String = UUID.randomUUID().toString(),
        scheduleId: String = UUID.randomUUID().toString(),
        reminderType: ReminderType,
        title: String,
        providerName: String? = null,
        eventEpochMillis: Long,
        triggerEpochMillis: Long,
        amountPaise: Long? = null,
        referenceCode: String? = null,
        nowEpochMillis: Long = System.currentTimeMillis(),
        recurrenceRule: String? = null,
        sourceMessageId: Long? = null,
        sourceThreadId: Long? = null,
        normalizedSenderKey: String? = null,
        conversationSender: String? = null,
    ) = withContext(ioDispatcher) {
        check(userUnlockedChecker.isUserUnlocked()) {
            "Cannot write full reminder metadata before user unlock."
        }
        val prepared =
            prepareReminderForScheduling(
                reminderId = reminderId,
                scheduleId = scheduleId,
                reminderType = reminderType,
                title = title,
                providerName = providerName,
                eventEpochMillis = eventEpochMillis,
                amountPaise = amountPaise,
                referenceCode = referenceCode,
                nowEpochMillis = nowEpochMillis,
                recurrenceRule = recurrenceRule,
                sourceMessageId = sourceMessageId,
                sourceThreadId = sourceThreadId,
                normalizedSenderKey = normalizedSenderKey,
                conversationSender = conversationSender,
            ) ?: return@withContext
        val canonicalScheduleId = checkNotNull(prepared.canonicalScheduleId)
        val schedule =
            ReminderScheduleEntity(
                scheduleId = canonicalScheduleId,
                reminderId = prepared.canonicalReminderId,
                triggerEpochMillis = triggerEpochMillis,
                exactAlarmGranted = prepared.exactAllowed,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            )

        prepared.reminderDao.upsertReminderWithSchedule(prepared.reminder, schedule)
        val entry =
            DirectBootTriggerEntry(
                scheduleUuid = canonicalScheduleId,
                triggerEpochMillis = triggerEpochMillis,
                itemType = reminderType.toDirectBootItemType(),
            )
        val armedCount = directBootIndexStore.upsertEntry(entry, nowEpochMillis)
        armSingleTrigger(
            entry = entry,
            exactAllowed = resolveEffectiveExactAllowed(prepared.exactAllowed),
            isUnlocked = true,
            nowEpochMillis = nowEpochMillis,
        )
        _armedDirectBootCount.value = armedCount
    }

    /**
     * Schedules multiple reminders in a single Room transaction and a single Direct Boot index
     * update, checking unlock and exact-alarm capability once and filtering suppressed source
     * message IDs in batch.
     */
    suspend fun scheduleRemindersBatch(
        requests: List<ReminderScheduleRequest>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        check(userUnlockedChecker.isUserUnlocked()) {
            "Cannot write full reminder metadata before user unlock."
        }
        if (requests.isEmpty()) return@withContext

        val reminderDao = reminderDaoProvider.get()
        val unsuppressedRequests = filterUnsuppressedScheduleRequests(reminderDao, requests)
        if (unsuppressedRequests.isEmpty()) return@withContext

        val exactAllowed = refreshExactAlarmCapabilityState()
        val dedupedByReminderId = LinkedHashMap<String, PreparedBatchReminderEntry>(unsuppressedRequests.size)
        for (request in unsuppressedRequests) {
            val canonicalReminderId = UUID.fromString(request.reminderId).toString().lowercase()
            val canonicalScheduleId = UUID.fromString(request.scheduleId).toString().lowercase()
            val normalizedSourceMessageId = request.sourceMessageId?.takeIf { it > 0L }
            val normalizedRecurrenceRule = ReminderRecurrenceCalculator.normalizeSupportedRule(request.recurrenceRule)
            val reminder =
                ReminderEntity(
                    reminderId = canonicalReminderId,
                    sourceMessageId = normalizedSourceMessageId,
                    reminderType = request.reminderType.name,
                    title = request.title,
                    providerName = request.providerName,
                    eventEpochMillis = request.eventEpochMillis,
                    amountPaise = request.amountPaise,
                    referenceCode = request.referenceCode,
                    status = ReminderStatus.ACTIVE.name,
                    recurrenceRule = normalizedRecurrenceRule,
                    createdAtEpochMillis = nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                    deliveryStage = if (request.reminderType == ReminderType.DELIVERY) DeliveryStage.SCHEDULED.name else null,
                )
            val schedule =
                ReminderScheduleEntity(
                    scheduleId = canonicalScheduleId,
                    reminderId = canonicalReminderId,
                    triggerEpochMillis = request.triggerEpochMillis,
                    exactAlarmGranted = exactAllowed,
                    createdAtEpochMillis = nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                )
            val entry =
                DirectBootTriggerEntry(
                    scheduleUuid = canonicalScheduleId,
                    triggerEpochMillis = request.triggerEpochMillis,
                    itemType = request.reminderType.toDirectBootItemType(),
                )
            dedupedByReminderId[canonicalReminderId] = PreparedBatchReminderEntry(reminder, schedule, entry)
        }

        val prepared = dedupedByReminderId.values
        reminderDao.upsertRemindersWithSchedulesBatch(
            reminders = prepared.map { it.reminder },
            schedules = prepared.map { it.schedule },
        )
        armReminderTriggerEntriesBatch(
            entries = prepared.map { it.entry },
            exactAllowed = exactAllowed,
            nowEpochMillis = nowEpochMillis,
        )
    }

    private data class PreparedBatchReminderEntry(
        val reminder: ReminderEntity,
        val schedule: ReminderScheduleEntity,
        val entry: DirectBootTriggerEntry,
    )

    private suspend fun filterUnsuppressedScheduleRequests(
        reminderDao: ReminderScheduleDao,
        requests: List<ReminderScheduleRequest>,
    ): List<ReminderScheduleRequest> {
        val sourceMessageIds =
            requests
                .mapNotNull { it.sourceMessageId?.takeIf { id -> id > 0L } }
                .distinct()
        if (sourceMessageIds.isEmpty()) return requests
        val suppressedSourceIds =
            sourceMessageIds
                .chunked(SUPPRESSION_QUERY_CHUNK_SIZE)
                .flatMapTo(HashSet()) { chunk -> reminderDao.getSuppressedSourceMessageIds(chunk) }
        if (suppressedSourceIds.isEmpty()) return requests
        return requests.filterNot { request ->
            val normalizedSourceId = request.sourceMessageId?.takeIf { it > 0L }
            normalizedSourceId != null && normalizedSourceId in suppressedSourceIds
        }
    }

    /**
     * Schedules a reminder with one or more future alert trigger timestamps in credential-encrypted
     * Room storage, deduplicating identical triggers, skipping past triggers relative to
     * [nowEpochMillis], generating deterministic schedule IDs, and arming all Direct Boot triggers.
     */
    @Suppress("LongParameterList")
    suspend fun scheduleReminder(
        reminderId: String = UUID.randomUUID().toString(),
        reminderType: ReminderType,
        title: String,
        providerName: String? = null,
        eventEpochMillis: Long,
        triggerEpochMillisList: List<Long>,
        amountPaise: Long? = null,
        referenceCode: String? = null,
        nowEpochMillis: Long = System.currentTimeMillis(),
        recurrenceRule: String? = null,
        sourceMessageId: Long? = null,
    ) = withContext(ioDispatcher) {
        check(userUnlockedChecker.isUserUnlocked()) {
            "Cannot write full reminder metadata before user unlock."
        }
        val triggers = resolveFutureReminderTriggers(triggerEpochMillisList, eventEpochMillis, nowEpochMillis)
        if (triggers.isEmpty()) return@withContext

        val prepared =
            prepareReminderForScheduling(
                reminderId = reminderId,
                reminderType = reminderType,
                title = title,
                providerName = providerName,
                eventEpochMillis = eventEpochMillis,
                amountPaise = amountPaise,
                referenceCode = referenceCode,
                nowEpochMillis = nowEpochMillis,
                recurrenceRule = recurrenceRule,
                sourceMessageId = sourceMessageId,
            ) ?: return@withContext
        val schedules =
            buildDeterministicReminderSchedules(
                canonicalReminderId = prepared.canonicalReminderId,
                triggers = triggers,
                exactAllowed = prepared.exactAllowed,
                nowEpochMillis = nowEpochMillis,
            )
        prepared.reminderDao.upsertRemindersWithSchedulesBatch(listOf(prepared.reminder), schedules)

        val itemType = reminderType.toDirectBootItemType()
        val entries =
            schedules.map { schedule ->
                DirectBootTriggerEntry(
                    scheduleUuid = schedule.scheduleId,
                    triggerEpochMillis = schedule.triggerEpochMillis,
                    itemType = itemType,
                )
            }
        armReminderTriggerEntriesBatch(
            entries = entries,
            exactAllowed = prepared.exactAllowed,
            nowEpochMillis = nowEpochMillis,
        )
    }

    private data class PreparedReminderSchedule(
        val reminderDao: ReminderScheduleDao,
        val canonicalReminderId: String,
        val canonicalScheduleId: String?,
        val exactAllowed: Boolean,
        val reminder: ReminderEntity,
    )

    @Suppress("LongParameterList", "ReturnCount")
    private suspend fun prepareReminderForScheduling(
        reminderId: String,
        reminderType: ReminderType,
        title: String,
        providerName: String?,
        eventEpochMillis: Long,
        amountPaise: Long?,
        referenceCode: String?,
        nowEpochMillis: Long,
        recurrenceRule: String?,
        sourceMessageId: Long?,
        scheduleId: String? = null,
        sourceThreadId: Long? = null,
        normalizedSenderKey: String? = null,
        conversationSender: String? = null,
    ): PreparedReminderSchedule? {
        val normalizedSourceMessageId = sourceMessageId?.takeIf { it > 0L }
        val normalizedSourceThreadId = sourceThreadId?.takeIf { it > 0L }
        val trimmedConversationSender = conversationSender?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedNormalizedSenderKey =
            normalizedSenderKey
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { SenderAddressNormalizer.DEFAULT.normalize(it).ifEmpty { it } }
                ?: trimmedConversationSender
                    ?.let { SenderAddressNormalizer.DEFAULT.normalize(it) }
                    ?.takeIf { it.isNotEmpty() }
        val reminderDao = reminderDaoProvider.get()
        if (normalizedSourceMessageId != null &&
            reminderDao.getSuppressedSourceMessageIds(listOf(normalizedSourceMessageId)).isNotEmpty()
        ) {
            return null
        }
        if (
            isConversationTargetSuppressedForScheduling(
                reminderDao = reminderDao,
                sourceThreadId = normalizedSourceThreadId,
                normalizedSenderKey = resolvedNormalizedSenderKey,
                conversationSender = trimmedConversationSender,
            )
        ) {
            return null
        }
        val canonicalReminderId = UUID.fromString(reminderId).toString().lowercase()
        val canonicalScheduleId = scheduleId?.let { UUID.fromString(it).toString().lowercase() }
        val exactAllowed = refreshExactAlarmCapabilityState()
        val normalizedRecurrenceRule = ReminderRecurrenceCalculator.normalizeSupportedRule(recurrenceRule)
        val reminder =
            ReminderEntity(
                reminderId = canonicalReminderId,
                sourceMessageId = normalizedSourceMessageId,
                sourceThreadId = normalizedSourceThreadId,
                normalizedSenderKey = resolvedNormalizedSenderKey,
                conversationSender = trimmedConversationSender,
                reminderType = reminderType.name,
                title = title,
                providerName = providerName,
                eventEpochMillis = eventEpochMillis,
                amountPaise = amountPaise,
                referenceCode = referenceCode,
                status = ReminderStatus.ACTIVE.name,
                recurrenceRule = normalizedRecurrenceRule,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
                deliveryStage = if (reminderType == ReminderType.DELIVERY) DeliveryStage.SCHEDULED.name else null,
            )
        return PreparedReminderSchedule(
            reminderDao = reminderDao,
            canonicalReminderId = canonicalReminderId,
            canonicalScheduleId = canonicalScheduleId,
            exactAllowed = exactAllowed,
            reminder = reminder,
        )
    }

    @Suppress("ReturnCount")
    private suspend fun isConversationTargetSuppressedForScheduling(
        reminderDao: ReminderScheduleDao,
        sourceThreadId: Long?,
        normalizedSenderKey: String?,
        conversationSender: String?,
    ): Boolean {
        if (sourceThreadId == null && normalizedSenderKey == null && conversationSender == null) {
            return false
        }
        if (
            reminderDao.isThreadOrSenderSuppressed(
                sourceThreadId = sourceThreadId,
                normalizedSenderKey = normalizedSenderKey,
            )
        ) {
            return true
        }
        val senderForLookup = conversationSender ?: normalizedSenderKey
        if (
            vaultMembershipResolverProvider?.get()?.isThreadOrAddressVaulted(
                threadId = sourceThreadId,
                address = senderForLookup,
                failClosed = true,
            ) == true
        ) {
            return true
        }
        if (isSenderBlocked(senderAddress = senderForLookup, normalizedSenderKey = normalizedSenderKey)) {
            return true
        }
        return false
    }

    @Suppress("ReturnCount")
    private suspend fun isSenderBlocked(
        senderAddress: String?,
        normalizedSenderKey: String?,
    ): Boolean {
        val candidateSender = senderAddress?.trim()?.takeIf { it.isNotEmpty() } ?: normalizedSenderKey ?: return false
        val matcher = blockRuleMatcherProvider?.get()
        if (matcher != null) {
            return matcher.isBlocked(senderAddress = candidateSender, messageBody = "")
        }
        val blockRuleDao = blockRuleDaoProvider?.get() ?: return false
        val rules = blockRuleDao.getAllRules().filter { it.isEnabled }
        if (rules.isEmpty()) return false
        val fallbackMatcher = BlockRuleMatcher(blockRuleDao = blockRuleDao)
        return fallbackMatcher.isBlocked(senderAddress = candidateSender, messageBody = "")
    }

    /**
     * Returns open (`ACTIVE` or `SUGGESTED`) bill reminders with their schedules and recorded
     * payment ledger rows, excluding `VAULT_OWNED` and `TRASH_OWNED` rows.
     */
    suspend fun getOpenBillRemindersWithPaymentsForReconciliation(): List<ReminderWithSchedules> =
        withContext(ioDispatcher) {
            if (!userUnlockedChecker.isUserUnlocked()) return@withContext emptyList()
            reminderDaoProvider.get().getOpenBillRemindersWithSchedules()
        }

    /**
     * Returns open (`ACTIVE` or `SUGGESTED`) package delivery reminders eligible for delivered
     * SMS reconciliation, excluding `VAULT_OWNED` and `TRASH_OWNED` rows. Returns an empty list
     * before user unlock (Direct Boot).
     */
    suspend fun getOpenDeliveryRemindersForReconciliation(): List<ReminderEntity> =
        withContext(ioDispatcher) {
            if (!userUnlockedChecker.isUserUnlocked()) return@withContext emptyList()
            reminderDaoProvider.get().getOpenDeliveryReminders()
        }

    /**
     * Batch-completes open package delivery reminders auto-reconciled against incoming delivered
     * confirmation SMS messages, cancelling pending OS alarms, Direct Boot triggers, and posted
     * notifications before reconciling once.
     */
    suspend fun completeAutoReconciledDeliveries(
        reminderIds: Collection<String>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Int {
        if (reminderIds.isEmpty()) return 0
        val completedCount =
            withContext(ioDispatcher) {
                if (!userUnlockedChecker.isUserUnlocked()) return@withContext 0
                val reminderDao = reminderDaoProvider.get()
                val canonicalIds = reminderIds.mapTo(LinkedHashSet(reminderIds.size)) { it.lowercase() }
                val existingById = loadExistingRemindersById(reminderDao, canonicalIds)
                val eligibleReminders = selectEligibleAutoReconciledDeliveries(canonicalIds, existingById)
                if (eligibleReminders.isEmpty()) return@withContext 0

                val schedulesByReminderId =
                    loadExistingSchedulesByReminderId(
                        reminderDao = reminderDao,
                        reminderIds = eligibleReminders.map { it.reminderId },
                    )
                cancelAutoReconciledDeliverySchedules(eligibleReminders, schedulesByReminderId, nowEpochMillis)
                val completedEntities =
                    eligibleReminders.map { reminder ->
                        reminder.copy(
                            status = ReminderStatus.COMPLETED.name,
                            deliveryStage = DeliveryStage.DELIVERED.name,
                            updatedAtEpochMillis = nowEpochMillis,
                        )
                    }
                persistExtractedRemindersAtomically(
                    reminderDao = reminderDao,
                    remindersToUpsert = completedEntities,
                    schedulesToUpsert = emptyList(),
                    staleScheduleIdsToDelete = emptyList(),
                )
                completedEntities.size
            }
        if (completedCount > 0) {
            reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
        }
        return completedCount
    }

    private fun selectEligibleAutoReconciledDeliveries(
        canonicalIds: Set<String>,
        existingById: Map<String, ReminderEntity>,
    ): List<ReminderEntity> =
        canonicalIds.mapNotNull { canonicalId ->
            val reminder = existingById[canonicalId] ?: return@mapNotNull null
            val isOpen =
                reminder.status == ReminderStatus.ACTIVE.name ||
                    reminder.status == ReminderStatus.SUGGESTED.name
            if (isOpen && reminder.reminderType == ReminderType.DELIVERY.name) reminder else null
        }

    private suspend fun cancelAutoReconciledDeliverySchedules(
        eligibleReminders: List<ReminderEntity>,
        schedulesByReminderId: Map<String, List<ReminderScheduleEntity>>,
        nowEpochMillis: Long,
    ) {
        val directBootKeysToRemove = mutableListOf<Pair<DirectBootItemType, String>>()
        val scheduleIdsToCancelNotifications = mutableListOf<String>()
        for (reminder in eligibleReminders) {
            val existingSchedules = schedulesByReminderId[reminder.reminderId.lowercase()].orEmpty()
            if (existingSchedules.isNotEmpty()) {
                cancelReminderScheduleAlarms(reminder.reminderType, existingSchedules)
                collectDirectBootRemovalKeys(reminder.reminderType, existingSchedules, directBootKeysToRemove)
                existingSchedules.mapTo(scheduleIdsToCancelNotifications) { it.scheduleId.lowercase() }
            }
        }
        if (directBootKeysToRemove.isNotEmpty()) {
            directBootIndexStore.removeEntries(directBootKeysToRemove, nowEpochMillis)
        }
        if (scheduleIdsToCancelNotifications.isNotEmpty()) {
            notificationHelper.cancelReminderNotifications(scheduleIdsToCancelNotifications)
        }
    }

    suspend fun isBillReminder(reminderId: String): Boolean {
        if (reminderId.isBlank()) return false
        return withContext(ioDispatcher) {
            if (!userUnlockedChecker.isUserUnlocked()) return@withContext false
            val reminder = reminderDaoProvider.get().getReminderWithSchedules(reminderId)?.reminder
            reminder?.reminderType == ReminderType.BILL.name
        }
    }

    /**
     * Marks a reminder as [ReminderStatus.COMPLETED] on [ioDispatcher] (or advances a recurring
     * reminder to its next future occurrence and re-arms a single pending trigger) and reconciles
     * active Direct Boot triggers and OS alarms.
     */
    suspend fun markReminderCompleted(
        reminderId: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        markReminderCompleted(
            reminderId = reminderId,
            nowEpochMillis = nowEpochMillis,
            matchedTransactionId = null,
        )
    }

    /**
     * Marks a reminder as [ReminderStatus.COMPLETED] with optional Passbook [matchedTransactionId]
     * provenance (or advances a recurring reminder to its next cycle) and reconciles active
     * Direct Boot triggers and OS alarms.
     */
    suspend fun markReminderCompleted(
        reminderId: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
        matchedTransactionId: String?,
    ) {
        withContext(ioDispatcher) {
            check(userUnlockedChecker.isUserUnlocked()) {
                "Cannot update reminder status before user unlock."
            }
            val reminderDao = reminderDaoProvider.get()
            completeSingleReminderLocked(
                reminderDao = reminderDao,
                reminderId = reminderId,
                matchedTransactionId = matchedTransactionId,
                nowEpochMillis = nowEpochMillis,
            )
        }
        reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
    }

    /**
     * Batch-completes bill reminders auto-reconciled against settled Passbook payments,
     * cancelling pending OS alarms and Direct Boot triggers, persisting `matchedTransactionId`
     * provenance and reconciled payment watermarks, advancing recurring bills to their next cycle,
     * and reconciling once.
     */
    suspend fun completeAutoReconciledBills(
        matchedTransactionIdByReminderId: Map<String, String>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Int =
        completeAutoReconciledBills(
            matchedPaymentsByReminderId =
                matchedTransactionIdByReminderId.mapValues { (_, transactionId) ->
                    AutoReconciledBillPayment(
                        matchedTransactionId = transactionId,
                        paymentEpochMillis = nowEpochMillis,
                    )
                },
            nowEpochMillis = nowEpochMillis,
        )

    /**
     * Batch-completes bill reminders auto-reconciled against settled Passbook payments with
     * explicit payment timestamps, cancelling pending OS alarms and Direct Boot triggers,
     * persisting reconciled payment watermarks, advancing recurring bills to their next cycle,
     * and reconciling once.
     */
    @JvmName("completeAutoReconciledBillsWithPayment")
    suspend fun completeAutoReconciledBills(
        matchedPaymentsByReminderId: Map<String, AutoReconciledBillPayment>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Int {
        if (matchedPaymentsByReminderId.isEmpty()) return 0
        val completedCount =
            withContext(ioDispatcher) {
                if (!userUnlockedChecker.isUserUnlocked()) return@withContext 0
                val reminderDao = reminderDaoProvider.get()
                completeAutoReconciledBillsLocked(
                    reminderDao = reminderDao,
                    matchedPaymentsByReminderId = matchedPaymentsByReminderId,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        if (completedCount > 0) {
            reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
        }
        return completedCount
    }

    /**
     * Appends one or more auto-reconciled bill payment ledger rows (`AUTO_RECONCILED`), ignoring
     * duplicate `(reminder_id, linked_transaction_id)` pairs. Completes the bill reminder (or
     * advances recurring cycles with zero carried-over paid balance) only when cumulative payments
     * for the current cycle reach or exceed the total bill amount.
     */
    suspend fun recordAutoReconciledBillPayments(
        paymentsByReminderId: Map<String, List<AutoReconciledBillPayment>>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Int {
        val nonEmptyPaymentsByReminderId = paymentsByReminderId.filterValues { it.isNotEmpty() }
        if (nonEmptyPaymentsByReminderId.isEmpty()) return 0
        var anyCompleted = false
        val recordedCount =
            withContext(ioDispatcher) {
                if (!userUnlockedChecker.isUserUnlocked()) return@withContext 0
                val reminderDao = reminderDaoProvider.get()
                val existingById = loadExistingRemindersById(reminderDao, nonEmptyPaymentsByReminderId.keys)
                val preparedBatch =
                    buildAutoReconcilePaymentCandidates(
                        paymentsByReminderId = nonEmptyPaymentsByReminderId,
                        existingById = existingById,
                        nowEpochMillis = nowEpochMillis,
                    )
                if (preparedBatch.candidates.isEmpty()) return@withContext 0
                val batchResult =
                    reminderDao.recordAutoReconciledPaymentsBatch(
                        eligibleRemindersById = preparedBatch.eligibleRemindersById,
                        candidatePayments = preparedBatch.candidates.map { it.entity },
                        updatedAtEpochMillis = nowEpochMillis,
                    )
                val outcome =
                    resolveAutoReconciledBatchOutcome(
                        eligibleRemindersById = preparedBatch.eligibleRemindersById,
                        candidates = preparedBatch.candidates,
                        existingPayments = batchResult.existingPayments,
                        insertedRowIds = batchResult.insertedRowIds,
                    )
                if (outcome.settledByReminderId.isNotEmpty()) {
                    anyCompleted =
                        completeAutoReconciledBillsLocked(
                            reminderDao = reminderDao,
                            matchedPaymentsByReminderId = outcome.settledByReminderId,
                            nowEpochMillis = nowEpochMillis,
                        ) > 0
                }
                outcome.totalInserted
            }
        if (anyCompleted) {
            reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
        }
        return recordedCount
    }

    private data class AutoReconcilePaymentCandidate(
        val entity: ReminderPaymentEntity,
        val sourcePayment: AutoReconciledBillPayment,
    )

    private data class PreparedAutoReconcileBatch(
        val eligibleRemindersById: Map<String, ReminderEntity>,
        val candidates: List<AutoReconcilePaymentCandidate>,
    )

    private data class AutoReconciledBatchOutcome(
        val totalInserted: Int,
        val settledByReminderId: Map<String, AutoReconciledBillPayment>,
    )

    private fun buildAutoReconcilePaymentCandidates(
        paymentsByReminderId: Map<String, List<AutoReconciledBillPayment>>,
        existingById: Map<String, ReminderEntity>,
        nowEpochMillis: Long,
    ): PreparedAutoReconcileBatch {
        val eligibleRemindersById = LinkedHashMap<String, ReminderEntity>(paymentsByReminderId.size)
        val groupedPaymentsByCanonicalId =
            LinkedHashMap<String, MutableList<AutoReconciledBillPayment>>(paymentsByReminderId.size)
        for ((reminderId, payments) in paymentsByReminderId) {
            val reminder = existingById[reminderId.lowercase()] ?: continue
            if (!isOpenBillEligibleForPayment(reminder, reminder.amountPaise)) continue
            eligibleRemindersById[reminder.reminderId] = reminder
            groupedPaymentsByCanonicalId.getOrPut(reminder.reminderId) { mutableListOf() }.addAll(payments)
        }
        val candidates = mutableListOf<AutoReconcilePaymentCandidate>()
        for ((canonicalReminderId, rawPayments) in groupedPaymentsByCanonicalId) {
            val reminder = eligibleRemindersById[canonicalReminderId] ?: continue
            appendAutoReconcileCandidatesForReminder(
                reminder = reminder,
                rawPayments = rawPayments,
                nowEpochMillis = nowEpochMillis,
                destination = candidates,
            )
        }
        return PreparedAutoReconcileBatch(
            eligibleRemindersById = eligibleRemindersById,
            candidates = candidates,
        )
    }

    private fun appendAutoReconcileCandidatesForReminder(
        reminder: ReminderEntity,
        rawPayments: List<AutoReconciledBillPayment>,
        nowEpochMillis: Long,
        destination: MutableList<AutoReconcilePaymentCandidate>,
    ) {
        val totalBillPaise = reminder.amountPaise ?: return
        val sortedPayments =
            rawPayments.sortedWith(
                compareBy<AutoReconciledBillPayment> { it.paymentEpochMillis }.thenBy { it.matchedTransactionId },
            )
        for (payment in sortedPayments) {
            val amountPaise = payment.amountPaise ?: totalBillPaise
            if (amountPaise <= 0L) continue
            destination +=
                AutoReconcilePaymentCandidate(
                    entity =
                        ReminderPaymentEntity(
                            paymentId = UUID.randomUUID().toString().lowercase(),
                            reminderId = reminder.reminderId,
                            amountPaise = amountPaise,
                            paidAtEpochMillis = payment.paymentEpochMillis,
                            sourceType = ReminderPaymentSource.AUTO_RECONCILED,
                            note = null,
                            linkedTransactionId = payment.matchedTransactionId.takeIf { it.isNotBlank() },
                            cycleEventEpochMillis = reminder.eventEpochMillis,
                            createdAtEpochMillis = nowEpochMillis,
                        ),
                    sourcePayment = payment,
                )
        }
    }

    private fun resolveAutoReconciledBatchOutcome(
        eligibleRemindersById: Map<String, ReminderEntity>,
        candidates: List<AutoReconcilePaymentCandidate>,
        existingPayments: List<ReminderPaymentEntity>,
        insertedRowIds: List<Long>,
    ): AutoReconciledBatchOutcome {
        val cumulativePaidByReminderId = sumExistingCurrentCyclePayments(eligibleRemindersById, existingPayments)
        var totalInserted = 0
        val latestInsertedByReminderId = LinkedHashMap<String, AutoReconciledBillPayment>()
        for (index in candidates.indices) {
            if ((insertedRowIds.getOrNull(index) ?: -1L) == -1L) continue
            totalInserted++
            val candidate = candidates[index]
            val reminder = eligibleRemindersById[candidate.entity.reminderId] ?: continue
            latestInsertedByReminderId[reminder.reminderId] = candidate.sourcePayment
            addCurrentCyclePaymentTotal(cumulativePaidByReminderId, reminder, candidate.entity)
        }
        val settledByReminderId =
            selectSettledAutoReconciledPayments(
                eligibleRemindersById = eligibleRemindersById,
                latestInsertedByReminderId = latestInsertedByReminderId,
                cumulativePaidByReminderId = cumulativePaidByReminderId,
            )
        return AutoReconciledBatchOutcome(
            totalInserted = totalInserted,
            settledByReminderId = settledByReminderId,
        )
    }

    private fun sumExistingCurrentCyclePayments(
        eligibleRemindersById: Map<String, ReminderEntity>,
        existingPayments: List<ReminderPaymentEntity>,
    ): MutableMap<String, Long> {
        val totals = HashMap<String, Long>(eligibleRemindersById.size)
        for (payment in existingPayments) {
            val reminder = eligibleRemindersById[payment.reminderId] ?: continue
            addCurrentCyclePaymentTotal(totals, reminder, payment)
        }
        return totals
    }

    private fun addCurrentCyclePaymentTotal(
        totals: MutableMap<String, Long>,
        reminder: ReminderEntity,
        payment: ReminderPaymentEntity,
    ) {
        if (payment.cycleEventEpochMillis == reminder.eventEpochMillis) {
            totals[reminder.reminderId] = (totals[reminder.reminderId] ?: 0L) + payment.amountPaise.coerceAtLeast(0L)
        }
    }

    private fun selectSettledAutoReconciledPayments(
        eligibleRemindersById: Map<String, ReminderEntity>,
        latestInsertedByReminderId: Map<String, AutoReconciledBillPayment>,
        cumulativePaidByReminderId: Map<String, Long>,
    ): Map<String, AutoReconciledBillPayment> {
        val settledByReminderId = LinkedHashMap<String, AutoReconciledBillPayment>()
        for ((reminderId, latestPayment) in latestInsertedByReminderId) {
            val requiredTotalPaise = eligibleRemindersById[reminderId]?.amountPaise ?: continue
            val cumulativePaidPaise = cumulativePaidByReminderId[reminderId] ?: 0L
            if (cumulativePaidPaise >= requiredTotalPaise) {
                settledByReminderId[reminderId] = latestPayment
            }
        }
        return settledByReminderId
    }

    private fun isOpenBillEligibleForPayment(
        reminder: ReminderEntity,
        totalBillPaise: Long?,
    ): Boolean =
        reminder.reminderType == ReminderType.BILL.name &&
            (reminder.status == ReminderStatus.ACTIVE.name || reminder.status == ReminderStatus.SUGGESTED.name) &&
            totalBillPaise != null &&
            totalBillPaise > 0L

    private suspend fun completeAutoReconciledBillsLocked(
        reminderDao: ReminderScheduleDao,
        matchedPaymentsByReminderId: Map<String, AutoReconciledBillPayment>,
        nowEpochMillis: Long,
    ): Int {
        val existingById = loadExistingRemindersById(reminderDao, matchedPaymentsByReminderId.keys)
        val eligibleEntries = selectEligibleAutoReconciledBills(matchedPaymentsByReminderId, existingById)
        if (eligibleEntries.isEmpty()) return 0

        val schedulesByReminderId =
            loadExistingSchedulesByReminderId(
                reminderDao = reminderDao,
                reminderIds = eligibleEntries.map { it.first.reminderId },
            )
        val batchPlan =
            buildAutoReconciledBillBatchPlan(
                eligibleEntries = eligibleEntries,
                schedulesByReminderId = schedulesByReminderId,
                nowEpochMillis = nowEpochMillis,
            )
        for ((reminderTypeName, schedules) in batchPlan.alarmsToCancel) {
            cancelReminderScheduleAlarms(reminderTypeName, schedules)
        }
        if (batchPlan.directBootKeysToRemove.isNotEmpty()) {
            directBootIndexStore.removeEntries(batchPlan.directBootKeysToRemove, nowEpochMillis)
        }
        persistExtractedRemindersAtomically(
            reminderDao = reminderDao,
            remindersToUpsert = batchPlan.remindersToUpsert,
            schedulesToUpsert = batchPlan.schedulesToUpsert,
            staleScheduleIdsToDelete = batchPlan.staleScheduleIdsToDelete,
        )
        return eligibleEntries.size
    }

    /**
     * Logs a manual partial or full payment against a bill reminder and returns structured
     * settlement metadata indicating whether the payment completed the current cycle and, for
     * recurring bills, the next cycle due timestamp.
     */
    @Suppress("LongMethod", "LongParameterList")
    suspend fun logManualBillPaymentWithOutcome(
        reminderId: String,
        amountPaise: Long,
        paidAtEpochMillis: Long = System.currentTimeMillis(),
        note: String? = null,
        nowEpochMillis: Long = System.currentTimeMillis(),
        linkedTransactionId: String? = null,
    ): ManualBillPaymentOutcome {
        if (amountPaise <= 0L) return ManualBillPaymentOutcome(logged = false)
        val normalizedLinkedTransactionId = linkedTransactionId?.trim()?.takeIf { it.isNotEmpty() }
        var shouldReconcile = false
        val outcome =
            withContext(ioDispatcher) {
                check(userUnlockedChecker.isUserUnlocked()) {
                    "Cannot log bill payment before user unlock."
                }
                val reminderDao = reminderDaoProvider.get()
                if (normalizedLinkedTransactionId != null) {
                    val linkedTxn = passbookDaoProvider?.get()?.getTransactionById(normalizedLinkedTransactionId)
                    if (linkedTxn != null) {
                        val normalizedCurrency =
                            linkedTxn.currencyCode
                                .trim()
                                .uppercase(Locale.ENGLISH)
                                .ifEmpty { "INR" }
                        if (normalizedCurrency != "INR") {
                            return@withContext ManualBillPaymentOutcome(
                                logged = false,
                                unsupportedCurrency = true,
                            )
                        }
                    }
                }
                val bundle =
                    reminderDao.getReminderWithSchedules(reminderId)
                        ?: return@withContext ManualBillPaymentOutcome(logged = false)
                val reminder = bundle.reminder
                val insertedRowId =
                    reminderDao.insertReminderPaymentIgnoreConflict(
                        ReminderPaymentEntity(
                            paymentId = UUID.randomUUID().toString().lowercase(),
                            reminderId = reminder.reminderId,
                            amountPaise = amountPaise,
                            paidAtEpochMillis = paidAtEpochMillis,
                            sourceType = ReminderPaymentSource.MANUAL,
                            note = note?.trim()?.takeIf { it.isNotEmpty() },
                            linkedTransactionId = normalizedLinkedTransactionId,
                            cycleEventEpochMillis = reminder.eventEpochMillis,
                            createdAtEpochMillis = nowEpochMillis,
                        ),
                    )
                if (insertedRowId == -1L && normalizedLinkedTransactionId != null) {
                    return@withContext ManualBillPaymentOutcome(
                        logged = false,
                        duplicateLinkedTransaction = true,
                    )
                }
                val totalBillPaise = reminder.amountPaise
                val cumulativePaidPaise = bundle.paidAmountPaise + amountPaise
                if (totalBillPaise != null && totalBillPaise > 0L && cumulativePaidPaise >= totalBillPaise) {
                    val nextCycleEpochMillis =
                        completeSingleReminderLocked(
                            reminderDao = reminderDao,
                            reminderId = reminder.reminderId,
                            matchedTransactionId = normalizedLinkedTransactionId,
                            nowEpochMillis = nowEpochMillis,
                            preloadedBundle = bundle,
                        )
                    shouldReconcile = true
                    ManualBillPaymentOutcome(
                        logged = true,
                        settledCurrentCycle = true,
                        advancedToNextCycleEpochMillis = nextCycleEpochMillis,
                    )
                } else {
                    reminderDao.updateReminderStatus(
                        reminderId = reminder.reminderId,
                        status = reminder.status,
                        updatedAtEpochMillis = nowEpochMillis,
                    )
                    ManualBillPaymentOutcome(logged = true)
                }
            }
        if (shouldReconcile) {
            reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
        }
        return outcome
    }

    /**
     * Deletes a single payment ledger entry. If the parent reminder is a completed non-recurring
     * bill whose remaining balance becomes positive, reopens it as `ACTIVE` and re-arms future
     * schedules. Marks `userModifiedAtEpochMillis` when deleting an auto-reconciled entry so
     * subsequent ingestion sweeps do not immediately re-apply the removed transaction.
     */
    suspend fun deleteBillPayment(
        paymentId: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        var shouldReconcile = false
        val deleted =
            withContext(ioDispatcher) {
                check(userUnlockedChecker.isUserUnlocked()) {
                    "Cannot delete bill payment before user unlock."
                }
                val reminderDao = reminderDaoProvider.get()
                val payment = reminderDao.getPaymentById(paymentId) ?: return@withContext false
                reminderDao.deletePaymentById(paymentId)
                val refreshedBundle =
                    reminderDao.getReminderWithSchedules(payment.reminderId)
                        ?: return@withContext true
                val reminder = refreshedBundle.reminder
                val remaining = refreshedBundle.remainingAmountPaise
                val isRecurring =
                    ReminderRecurrenceCalculator.normalizeSupportedRule(reminder.recurrenceRule) != null
                val shouldReopen =
                    reminder.status == ReminderStatus.COMPLETED.name &&
                        !isRecurring &&
                        (remaining == null || remaining > 0L)
                if (shouldReopen) {
                    reopenReminderRow(reminderDao, reminder.reminderId, reminder, nowEpochMillis)
                    rearmFutureScheduleIfNeeded(reminderDao, refreshedBundle, nowEpochMillis)
                    shouldReconcile = true
                } else if (payment.sourceType == ReminderPaymentSource.AUTO_RECONCILED) {
                    reminderDao.markReminderUserModified(reminder.reminderId, nowEpochMillis)
                } else {
                    reminderDao.updateReminderStatus(reminder.reminderId, reminder.status, nowEpochMillis)
                }
                true
            }
        if (shouldReconcile) {
            reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
        }
        return deleted
    }

    private suspend fun rearmFutureScheduleIfNeeded(
        reminderDao: ReminderScheduleDao,
        bundle: ReminderWithSchedules,
        nowEpochMillis: Long,
        reminderId: String = bundle.reminder.reminderId,
    ) {
        if (bundle.reminder.eventEpochMillis <= nowEpochMillis) return
        val hasUnfiredFutureSchedule =
            bundle.schedules.any { it.firedAtEpochMillis == null && it.triggerEpochMillis > nowEpochMillis }
        if (hasUnfiredFutureSchedule) return
        upsertFallbackReminderSchedule(
            reminderDao = reminderDao,
            reminderId = reminderId,
            eventEpochMillis = bundle.reminder.eventEpochMillis,
            nowEpochMillis = nowEpochMillis,
        )
    }

    private suspend fun upsertFallbackReminderSchedule(
        reminderDao: ReminderScheduleDao,
        reminderId: String,
        eventEpochMillis: Long,
        nowEpochMillis: Long,
    ) {
        val exactAllowed = refreshExactAlarmCapabilityState()
        val canonicalReminderId =
            runCatching { UUID.fromString(reminderId).toString().lowercase() }
                .getOrElse { reminderId.lowercase() }
        val scheduleId =
            deterministicReminderScheduleId(
                canonicalReminderId = canonicalReminderId,
                triggerEpochMillis = eventEpochMillis,
            )
        reminderDao.upsertSchedule(
            ReminderScheduleEntity(
                scheduleId = scheduleId,
                reminderId = reminderId,
                triggerEpochMillis = eventEpochMillis,
                exactAlarmGranted = exactAllowed,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            ),
        )
    }

    private fun selectEligibleAutoReconciledBills(
        matchedPaymentsByReminderId: Map<String, AutoReconciledBillPayment>,
        existingById: Map<String, ReminderEntity>,
    ): List<Pair<ReminderEntity, AutoReconciledBillPayment>> {
        val seenIds = HashSet<String>(matchedPaymentsByReminderId.size)
        val eligible = ArrayList<Pair<ReminderEntity, AutoReconciledBillPayment>>(matchedPaymentsByReminderId.size)
        for ((reminderId, matchedPayment) in matchedPaymentsByReminderId) {
            val reminder = existingById[reminderId.lowercase()] ?: continue
            val status = reminder.status
            if (status != ReminderStatus.ACTIVE.name && status != ReminderStatus.SUGGESTED.name) {
                continue
            }
            if (!seenIds.add(reminder.reminderId.lowercase())) {
                continue
            }
            eligible += reminder to matchedPayment
        }
        return eligible
    }

    private fun buildAutoReconciledBillBatchPlan(
        eligibleEntries: List<Pair<ReminderEntity, AutoReconciledBillPayment>>,
        schedulesByReminderId: Map<String, List<ReminderScheduleEntity>>,
        nowEpochMillis: Long,
    ): AutoReconciledBillBatchPlan {
        val remindersToUpsert = ArrayList<ReminderEntity>(eligibleEntries.size)
        val schedulesToUpsert = mutableListOf<ReminderScheduleEntity>()
        val staleScheduleIdsToDelete = mutableListOf<String>()
        val alarmsToCancel = ArrayList<Pair<String, List<ReminderScheduleEntity>>>(eligibleEntries.size)
        val directBootKeysToRemove = mutableListOf<Pair<DirectBootItemType, String>>()
        var exactAllowed: Boolean? = null

        for ((reminder, matchedPayment) in eligibleEntries) {
            val existingSchedules = schedulesByReminderId[reminder.reminderId.lowercase()].orEmpty()
            if (existingSchedules.isNotEmpty()) {
                alarmsToCancel += reminder.reminderType to existingSchedules
                collectDirectBootRemovalKeys(reminder.reminderType, existingSchedules, directBootKeysToRemove)
            }
            val normalizedRule = ReminderRecurrenceCalculator.normalizeSupportedRule(reminder.recurrenceRule)
            val nextEventEpochMillis =
                normalizedRule?.let { rule ->
                    ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                        baseEpochMillis = reminder.eventEpochMillis,
                        recurrenceRule = rule,
                        nowEpochMillis = nowEpochMillis,
                        zoneId = zoneIdProvider(),
                    )
                }
            if (normalizedRule != null && nextEventEpochMillis != null) {
                val resolvedExactAllowed =
                    exactAllowed ?: refreshExactAlarmCapabilityState().also { exactAllowed = it }
                val (nextReminder, nextSchedules) =
                    buildRecurringReminderNextCycle(
                        reminder = reminder,
                        existingSchedules = existingSchedules,
                        normalizedRule = normalizedRule,
                        nextEventEpochMillis = nextEventEpochMillis,
                        exactAllowed = resolvedExactAllowed,
                        nowEpochMillis = nowEpochMillis,
                        reconciledPaymentEpochMillis = matchedPayment.paymentEpochMillis,
                        reconciledTransactionId = matchedPayment.matchedTransactionId,
                    )
                remindersToUpsert += nextReminder
                schedulesToUpsert += nextSchedules
                existingSchedules.mapTo(staleScheduleIdsToDelete) { it.scheduleId }
            } else {
                remindersToUpsert += completeOneTimeAutoReconciledBill(reminder, matchedPayment, nowEpochMillis)
            }
        }
        return AutoReconciledBillBatchPlan(
            remindersToUpsert = remindersToUpsert,
            schedulesToUpsert = schedulesToUpsert,
            staleScheduleIdsToDelete = staleScheduleIdsToDelete,
            alarmsToCancel = alarmsToCancel,
            directBootKeysToRemove = directBootKeysToRemove,
        )
    }

    private fun completeOneTimeAutoReconciledBill(
        reminder: ReminderEntity,
        matchedPayment: AutoReconciledBillPayment,
        nowEpochMillis: Long,
    ): ReminderEntity =
        reminder.copy(
            status = ReminderStatus.COMPLETED.name,
            matchedTransactionId = matchedPayment.matchedTransactionId,
            lastReconciledPaymentEpochMillis =
                mergeWatermarkEpochMillis(
                    existingEpochMillis = reminder.lastReconciledPaymentEpochMillis,
                    candidateEpochMillis = matchedPayment.paymentEpochMillis,
                ),
            lastReconciledTransactionId = matchedPayment.matchedTransactionId,
            updatedAtEpochMillis = nowEpochMillis,
        )

    private data class AutoReconciledBillBatchPlan(
        val remindersToUpsert: List<ReminderEntity>,
        val schedulesToUpsert: List<ReminderScheduleEntity>,
        val staleScheduleIdsToDelete: List<String>,
        val alarmsToCancel: List<Pair<String, List<ReminderScheduleEntity>>>,
        val directBootKeysToRemove: List<Pair<DirectBootItemType, String>>,
    )

    /**
     * Reopens a completed reminder back to [ReminderStatus.ACTIVE], clears any auto-reconciled
     * Passbook transaction provenance, records [userModifiedAtEpochMillis] so prior payments do
     * not re-close it on subsequent syncs, and re-arms future OS alarms and Direct Boot triggers.
     */
    suspend fun reopenReminder(
        reminderId: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        withContext(ioDispatcher) {
            check(userUnlockedChecker.isUserUnlocked()) {
                "Cannot reopen reminder before user unlock."
            }
            val reminderDao = reminderDaoProvider.get()
            val bundle = reminderDao.getReminderWithSchedules(reminderId)
            reopenReminderRow(reminderDao, reminderId, bundle?.reminder, nowEpochMillis)
            if (bundle != null) {
                rearmFutureScheduleIfNeeded(
                    reminderDao = reminderDao,
                    bundle = bundle,
                    nowEpochMillis = nowEpochMillis,
                    reminderId = reminderId,
                )
            }
        }
        reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
    }

    private suspend fun reopenReminderRow(
        reminderDao: ReminderScheduleDao,
        reminderId: String,
        existingReminder: ReminderEntity?,
        nowEpochMillis: Long,
    ) {
        val cleanedLegacyDeliveryTitle =
            existingReminder
                ?.takeIf { it.reminderType == ReminderType.DELIVERY.name }
                ?.let { reminder ->
                    DeliveryTitleNormalizer
                        .normalizeLegacyDeliveryTitle(
                            title = reminder.title,
                            userModifiedAtEpochMillis = reminder.userModifiedAtEpochMillis,
                        ).takeIf { it != reminder.title }
                }
        if (cleanedLegacyDeliveryTitle != null) {
            reminderDao.reopenReminderByUserWithTitle(
                reminderId = reminderId,
                title = cleanedLegacyDeliveryTitle,
                status = ReminderStatus.ACTIVE.name,
                updatedAtEpochMillis = nowEpochMillis,
            )
        } else {
            reminderDao.reopenReminderByUser(
                reminderId = reminderId,
                status = ReminderStatus.ACTIVE.name,
                updatedAtEpochMillis = nowEpochMillis,
            )
        }
    }

    private suspend fun completeSingleReminderLocked(
        reminderDao: ReminderScheduleDao,
        reminderId: String,
        matchedTransactionId: String?,
        nowEpochMillis: Long,
        preloadedBundle: ReminderWithSchedules? = null,
    ): Long? {
        val bundle = preloadedBundle ?: reminderDao.getReminderWithSchedules(reminderId)
        val normalizedRule = ReminderRecurrenceCalculator.normalizeSupportedRule(bundle?.reminder?.recurrenceRule)
        val nextEventEpochMillis =
            if (bundle != null && normalizedRule != null) {
                ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                    baseEpochMillis = bundle.reminder.eventEpochMillis,
                    recurrenceRule = normalizedRule,
                    nowEpochMillis = nowEpochMillis,
                    zoneId = zoneIdProvider(),
                )
            } else {
                null
            }
        return if (bundle != null && normalizedRule != null && nextEventEpochMillis != null) {
            rescheduleRecurringReminder(
                reminderDao = reminderDao,
                bundle = bundle,
                normalizedRule = normalizedRule,
                nextEventEpochMillis = nextEventEpochMillis,
                nowEpochMillis = nowEpochMillis,
                reconciledPaymentEpochMillis = nowEpochMillis,
                reconciledTransactionId = matchedTransactionId,
            )
            nextEventEpochMillis
        } else {
            bundle?.let {
                cancelReminderScheduleAlarms(it.reminder.reminderType, it.schedules)
                removeReminderDirectBootEntries(it.reminder.reminderType, it.schedules, nowEpochMillis)
            }
            reminderDao.markReminderCompletedWithTransaction(
                reminderId = reminderId,
                status = ReminderStatus.COMPLETED.name,
                matchedTransactionId = matchedTransactionId,
                updatedAtEpochMillis = nowEpochMillis,
            )
            null
        }
    }

    @Suppress("LongParameterList")
    private suspend fun rescheduleRecurringReminder(
        reminderDao: ReminderScheduleDao,
        bundle: ReminderWithSchedules,
        normalizedRule: String,
        nextEventEpochMillis: Long,
        nowEpochMillis: Long,
        reconciledPaymentEpochMillis: Long? = null,
        reconciledTransactionId: String? = null,
    ) {
        val reminder = bundle.reminder
        cancelReminderScheduleAlarms(reminder.reminderType, bundle.schedules)
        removeReminderDirectBootEntries(reminder.reminderType, bundle.schedules, nowEpochMillis)
        val exactAllowed = refreshExactAlarmCapabilityState()
        val (nextReminder, nextSchedules) =
            buildRecurringReminderNextCycle(
                reminder = reminder,
                existingSchedules = bundle.schedules,
                normalizedRule = normalizedRule,
                nextEventEpochMillis = nextEventEpochMillis,
                exactAllowed = exactAllowed,
                nowEpochMillis = nowEpochMillis,
                reconciledPaymentEpochMillis = reconciledPaymentEpochMillis,
                reconciledTransactionId = reconciledTransactionId,
            )
        reminderDao.deleteSchedulesForReminder(reminder.reminderId)
        reminderDao.upsertRemindersWithSchedulesBatch(listOf(nextReminder), nextSchedules)
    }

    @Suppress("LongParameterList")
    private fun buildRecurringReminderNextCycle(
        reminder: ReminderEntity,
        existingSchedules: List<ReminderScheduleEntity>,
        normalizedRule: String,
        nextEventEpochMillis: Long,
        exactAllowed: Boolean,
        nowEpochMillis: Long,
        reconciledPaymentEpochMillis: Long? = null,
        reconciledTransactionId: String? = null,
    ): Pair<ReminderEntity, List<ReminderScheduleEntity>> {
        val uniqueLeadTimesMillis =
            existingSchedules
                .map { schedule -> (reminder.eventEpochMillis - schedule.triggerEpochMillis).coerceAtLeast(0L) }
                .distinct()
                .sorted()
                .ifEmpty { listOf(0L) }
        val nextTriggers =
            uniqueLeadTimesMillis
                .map { leadTime -> (nextEventEpochMillis - leadTime).coerceAtLeast(nowEpochMillis + 1L) }
                .distinct()
                .sorted()
        val mergedWatermarkEpochMillis =
            mergeWatermarkEpochMillis(
                existingEpochMillis = reminder.lastReconciledPaymentEpochMillis,
                candidateEpochMillis = reconciledPaymentEpochMillis,
            )
        val mergedWatermarkTransactionId =
            reconciledTransactionId ?: reminder.lastReconciledTransactionId
        val nextReminder =
            reminder.copy(
                eventEpochMillis = nextEventEpochMillis,
                status = ReminderStatus.ACTIVE.name,
                recurrenceRule = normalizedRule,
                updatedAtEpochMillis = nowEpochMillis,
                matchedTransactionId = null,
                lastReconciledPaymentEpochMillis = mergedWatermarkEpochMillis,
                lastReconciledTransactionId = mergedWatermarkTransactionId,
            )
        val canonicalReminderId =
            runCatching { UUID.fromString(reminder.reminderId).toString().lowercase() }
                .getOrElse { reminder.reminderId.lowercase() }
        val nextSchedules =
            buildDeterministicReminderSchedules(
                canonicalReminderId = canonicalReminderId,
                triggers = nextTriggers,
                exactAllowed = exactAllowed,
                nowEpochMillis = nowEpochMillis,
            )
        return nextReminder to nextSchedules
    }

    private fun mergeWatermarkEpochMillis(
        existingEpochMillis: Long?,
        candidateEpochMillis: Long?,
    ): Long? =
        when {
            existingEpochMillis == null -> candidateEpochMillis
            candidateEpochMillis == null -> existingEpochMillis
            else -> maxOf(existingEpochMillis, candidateEpochMillis)
        }

    private fun removeReminderDirectBootEntries(
        reminderTypeName: String,
        schedules: List<ReminderScheduleEntity>,
        nowEpochMillis: Long,
    ) {
        if (schedules.isEmpty()) return
        val keys = ArrayList<Pair<DirectBootItemType, String>>(schedules.size)
        collectDirectBootRemovalKeys(reminderTypeName, schedules, keys)
        if (keys.isNotEmpty()) {
            directBootIndexStore.removeEntries(keys, nowEpochMillis)
        }
    }

    private fun collectDirectBootRemovalKeys(
        reminderTypeName: String,
        schedules: List<ReminderScheduleEntity>,
        destination: MutableList<Pair<DirectBootItemType, String>>,
    ) {
        if (schedules.isEmpty()) return
        val itemType =
            runCatching { ReminderType.valueOf(reminderTypeName) }
                .getOrDefault(ReminderType.CUSTOM)
                .toDirectBootItemType()
        for (schedule in schedules) {
            val canonicalUuid =
                runCatching {
                    UUID.fromString(schedule.scheduleId).toString().lowercase()
                }.getOrNull() ?: continue
            destination += itemType to canonicalUuid
        }
    }

    private fun deterministicReminderScheduleId(
        canonicalReminderId: String,
        triggerEpochMillis: Long,
    ): String =
        UUID
            .nameUUIDFromBytes("privatesms:rem-sched:${canonicalReminderId.lowercase()}:$triggerEpochMillis".toByteArray())
            .toString()
            .lowercase()

    private fun buildDeterministicReminderSchedules(
        canonicalReminderId: String,
        triggers: List<Long>,
        exactAllowed: Boolean,
        nowEpochMillis: Long,
    ): List<ReminderScheduleEntity> =
        triggers.map { triggerMillis ->
            ReminderScheduleEntity(
                scheduleId = deterministicReminderScheduleId(canonicalReminderId, triggerMillis),
                reminderId = canonicalReminderId,
                triggerEpochMillis = triggerMillis,
                exactAlarmGranted = exactAllowed,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            )
        }

    private fun resolveFutureReminderTriggers(
        triggerEpochMillisList: List<Long>,
        eventEpochMillis: Long,
        nowEpochMillis: Long,
    ): List<Long> =
        triggerEpochMillisList
            .distinct()
            .filter { it > nowEpochMillis }
            .sorted()
            .ifEmpty { listOfNotNull(eventEpochMillis.takeIf { it > nowEpochMillis }) }

    private fun cancelReminderScheduleAlarms(
        reminderTypeName: String,
        schedules: List<ReminderScheduleEntity>,
    ) {
        if (schedules.isEmpty()) return
        val reminderType =
            runCatching { ReminderType.valueOf(reminderTypeName) }
                .getOrDefault(ReminderType.CUSTOM)
        val itemType = reminderType.toDirectBootItemType()
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        for (schedule in schedules) {
            val canonicalUuid =
                runCatching {
                    UUID.fromString(schedule.scheduleId).toString().lowercase()
                }.getOrNull() ?: continue
            val pendingIntent =
                AlarmTriggerIntentFactory.createAlarmPendingIntent(
                    context = context,
                    itemType = itemType,
                    scheduleUuid = canonicalUuid,
                )
            runCatching { alarmManager?.cancel(pendingIntent) }
            runCatching { pendingIntent.cancel() }
            fallbackWorkScheduler.cancelInexactFallbackWork("${itemType.name}:$canonicalUuid")
            armedTriggerStates.remove(scheduleItemKey(itemType, canonicalUuid))
        }
    }

    /**
     * Permanently removes reminders derived from vaulted, trashed, or deleted SMS rows and
     * cancels all associated OS alarms, WorkManager fallback jobs, Direct Boot trigger entries,
     * and posted notifications.
     */
    suspend fun purgeRemindersForSourceMessageIds(
        sourceMessageIds: Collection<Long>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Int =
        withContext(ioDispatcher) {
            val uniqueIds = sourceMessageIds.filter { it > 0L }.distinct()
            if (uniqueIds.isEmpty()) return@withContext 0
            if (!userUnlockedChecker.isUserUnlocked()) return@withContext 0

            val reminderDao = reminderDaoProvider.get()
            var deletedCount = 0
            val scheduleIdsToCancelNotifications = mutableListOf<String>()
            val directBootKeysToRemove = mutableListOf<Pair<DirectBootItemType, String>>()

            for (chunk in uniqueIds.chunked(SUPPRESSION_QUERY_CHUNK_SIZE)) {
                val bundles = reminderDao.getRemindersWithSchedulesBySourceMessageIds(chunk)
                collectAndCancelBundlesForPurge(
                    bundles = bundles,
                    scheduleIdsToCancelNotifications = scheduleIdsToCancelNotifications,
                    directBootKeysToRemove = directBootKeysToRemove,
                )
                deletedCount += reminderDao.deleteRemindersBySourceMessageIds(chunk)
            }

            finalizePurgedReminderCleanups(
                scheduleIdsToCancelNotifications = scheduleIdsToCancelNotifications,
                directBootKeysToRemove = directBootKeysToRemove,
                nowEpochMillis = nowEpochMillis,
            )
            deletedCount
        }

    /**
     * Permanently removes conversation-bound reminders for vaulted or deleted [sourceThreadIds]
     * and cancels all associated OS alarms, WorkManager fallback jobs, Direct Boot trigger
     * entries, and posted notifications.
     */
    suspend fun purgeRemindersForSourceThreadIds(
        sourceThreadIds: Collection<Long>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Int =
        withContext(ioDispatcher) {
            val uniqueIds = sourceThreadIds.filter { it > 0L }.distinct()
            if (uniqueIds.isEmpty()) return@withContext 0
            if (!userUnlockedChecker.isUserUnlocked()) return@withContext 0

            val reminderDao = reminderDaoProvider.get()
            var deletedCount = 0
            val scheduleIdsToCancelNotifications = mutableListOf<String>()
            val directBootKeysToRemove = mutableListOf<Pair<DirectBootItemType, String>>()

            for (chunk in uniqueIds.chunked(SUPPRESSION_QUERY_CHUNK_SIZE)) {
                val bundles = reminderDao.getRemindersWithSchedulesBySourceThreadIds(chunk)
                collectAndCancelBundlesForPurge(
                    bundles = bundles,
                    scheduleIdsToCancelNotifications = scheduleIdsToCancelNotifications,
                    directBootKeysToRemove = directBootKeysToRemove,
                )
                deletedCount += reminderDao.deleteRemindersBySourceThreadIds(chunk)
            }

            finalizePurgedReminderCleanups(
                scheduleIdsToCancelNotifications = scheduleIdsToCancelNotifications,
                directBootKeysToRemove = directBootKeysToRemove,
                nowEpochMillis = nowEpochMillis,
            )
            deletedCount
        }

    /**
     * Permanently removes conversation-bound reminders for vaulted or blocked
     * [normalizedSenderKeys] and cancels all associated OS alarms, WorkManager fallback jobs,
     * Direct Boot trigger entries, and posted notifications.
     */
    suspend fun purgeRemindersForNormalizedSenderKeys(
        normalizedSenderKeys: Collection<String>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Int =
        withContext(ioDispatcher) {
            val uniqueKeys =
                normalizedSenderKeys
                    .asSequence()
                    .map { raw ->
                        val trimmed = raw.trim()
                        if (trimmed.isEmpty()) {
                            ""
                        } else {
                            SenderAddressNormalizer.DEFAULT.normalize(trimmed).ifEmpty { trimmed }
                        }
                    }.filter { it.isNotEmpty() }
                    .distinct()
                    .toList()
            if (uniqueKeys.isEmpty()) return@withContext 0
            if (!userUnlockedChecker.isUserUnlocked()) return@withContext 0

            val reminderDao = reminderDaoProvider.get()
            var deletedCount = 0
            val scheduleIdsToCancelNotifications = mutableListOf<String>()
            val directBootKeysToRemove = mutableListOf<Pair<DirectBootItemType, String>>()

            for (chunk in uniqueKeys.chunked(SUPPRESSION_QUERY_CHUNK_SIZE)) {
                val bundles = reminderDao.getRemindersWithSchedulesByNormalizedSenderKeys(chunk)
                collectAndCancelBundlesForPurge(
                    bundles = bundles,
                    scheduleIdsToCancelNotifications = scheduleIdsToCancelNotifications,
                    directBootKeysToRemove = directBootKeysToRemove,
                )
                deletedCount += reminderDao.deleteRemindersByNormalizedSenderKeys(chunk)
            }

            finalizePurgedReminderCleanups(
                scheduleIdsToCancelNotifications = scheduleIdsToCancelNotifications,
                directBootKeysToRemove = directBootKeysToRemove,
                nowEpochMillis = nowEpochMillis,
            )
            deletedCount
        }

    private fun collectAndCancelBundlesForPurge(
        bundles: List<ReminderWithSchedules>,
        scheduleIdsToCancelNotifications: MutableList<String>,
        directBootKeysToRemove: MutableList<Pair<DirectBootItemType, String>>,
    ) {
        for (bundle in bundles) {
            val itemType =
                runCatching { ReminderType.valueOf(bundle.reminder.reminderType) }
                    .getOrDefault(ReminderType.CUSTOM)
                    .toDirectBootItemType()
            cancelReminderScheduleAlarms(bundle.reminder.reminderType, bundle.schedules)
            for (schedule in bundle.schedules) {
                val canonicalId = schedule.scheduleId.lowercase()
                scheduleIdsToCancelNotifications += canonicalId
                directBootKeysToRemove += itemType to canonicalId
            }
        }
    }

    private suspend fun finalizePurgedReminderCleanups(
        scheduleIdsToCancelNotifications: List<String>,
        directBootKeysToRemove: List<Pair<DirectBootItemType, String>>,
        nowEpochMillis: Long,
    ) {
        if (scheduleIdsToCancelNotifications.isNotEmpty()) {
            notificationHelper.cancelReminderNotifications(scheduleIdsToCancelNotifications)
        }
        if (directBootKeysToRemove.isNotEmpty()) {
            _armedDirectBootCount.value =
                directBootIndexStore.removeEntries(directBootKeysToRemove, nowEpochMillis)
        }
    }

    /**
     * Persists a batch of extracted smart-card reminders in a single Room write transaction with
     * one unlock check, one batched DB lookup, one exact-alarm capability refresh, and post-commit
     * Direct Boot index + `AlarmManager` arming for [ReminderStatus.ACTIVE] entries.
     *
     * Existing `COMPLETED` / `DISMISSED` reminders and non-`SUGGESTED` reminders receiving a
     * `SUGGESTED` downgrade are preserved idempotently, and duplicate reminder IDs within the same
     * batch are deduplicated cleanly before persisting.
     */
    @Suppress("LongMethod")
    suspend fun scheduleExtractedReminders(
        requests: List<ExtractedReminderRequest>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        if (requests.isEmpty()) return@withContext
        if (!userUnlockedChecker.isUserUnlocked()) return@withContext

        val reminderDao = reminderDaoProvider.get()
        val unsuppressedRequests = filterUnsuppressedExtractedRequests(reminderDao, requests)
        if (unsuppressedRequests.isEmpty()) return@withContext

        val canonicalizedRequests =
            unsuppressedRequests.map { request ->
                request.copy(reminderId = UUID.fromString(request.reminderId).toString().lowercase())
            }
        val uniqueCanonicalIds = canonicalizedRequests.mapTo(HashSet(canonicalizedRequests.size)) { it.reminderId }
        val existingById = loadExistingRemindersById(reminderDao, uniqueCanonicalIds)
        val acceptedById = filterAndDeduplicateExtractedReminders(canonicalizedRequests, existingById)
        if (acceptedById.isEmpty()) return@withContext

        val exactAllowed = refreshExactAlarmCapabilityState()
        val existingIdsToUpdate = acceptedById.keys.filter { it in existingById }
        val existingSchedulesByReminderId = loadExistingSchedulesByReminderId(reminderDao, existingIdsToUpdate)
        val remindersToUpsert = ArrayList<ReminderEntity>(acceptedById.size)
        val schedulesToUpsert = mutableListOf<ReminderScheduleEntity>()
        val staleScheduleIdsToDelete = mutableListOf<String>()
        val staleSchedulesToCancel = mutableListOf<Pair<String, List<ReminderScheduleEntity>>>()
        val entriesToArm = mutableListOf<DirectBootTriggerEntry>()

        for ((canonicalReminderId, request) in acceptedById) {
            val existing = existingById[canonicalReminderId]
            val triggers =
                request.triggerEpochMillisList
                    .distinct()
                    .sorted()
                    .ifEmpty { listOf(request.eventEpochMillis) }
            remindersToUpsert += buildExtractedReminderEntity(canonicalReminderId, request, existing, nowEpochMillis)
            val existingSchedules = existingSchedulesByReminderId[canonicalReminderId].orEmpty()
            val schedules =
                buildExtractedReminderSchedules(
                    canonicalReminderId = canonicalReminderId,
                    triggers = triggers,
                    existingSchedules = existingSchedules,
                    exactAllowed = exactAllowed,
                    nowEpochMillis = nowEpochMillis,
                )
            schedulesToUpsert += schedules
            val retainedScheduleIds = schedules.mapTo(HashSet(schedules.size)) { it.scheduleId.lowercase() }
            val staleSchedules = existingSchedules.filterNot { it.scheduleId.lowercase() in retainedScheduleIds }
            if (staleSchedules.isNotEmpty()) {
                staleSchedules.mapTo(staleScheduleIdsToDelete) { it.scheduleId }
                staleSchedulesToCancel += (existing?.reminderType ?: request.reminderType.name) to staleSchedules
            }
            if (request.status == ReminderStatus.ACTIVE) {
                val itemType = request.reminderType.toDirectBootItemType()
                schedules
                    .filter { it.firedAtEpochMillis == null }
                    .mapTo(entriesToArm) { schedule ->
                        DirectBootTriggerEntry(
                            scheduleUuid = schedule.scheduleId,
                            triggerEpochMillis = schedule.snoozedUntilMillis ?: schedule.triggerEpochMillis,
                            itemType = itemType,
                        )
                    }
            }
        }

        // Persist all reminders and schedules in one atomic SQLite transaction before any AlarmManager IPC.
        persistExtractedRemindersAtomically(reminderDao, remindersToUpsert, schedulesToUpsert, staleScheduleIdsToDelete)
        cancelStaleExtractedSchedules(staleSchedulesToCancel, hasEntriesToArm = entriesToArm.isNotEmpty(), nowEpochMillis)

        if (entriesToArm.isNotEmpty()) {
            armReminderTriggerEntriesBatch(
                entries = entriesToArm,
                exactAllowed = exactAllowed,
                nowEpochMillis = nowEpochMillis,
            )
        }
    }

    private suspend fun filterUnsuppressedExtractedRequests(
        reminderDao: ReminderScheduleDao,
        requests: List<ExtractedReminderRequest>,
    ): List<ExtractedReminderRequest> {
        val sourceMessageIds =
            requests
                .mapNotNull { it.sourceMessageId?.takeIf { id -> id > 0L } }
                .distinct()
        if (sourceMessageIds.isEmpty()) return requests
        val suppressedSourceIds =
            sourceMessageIds
                .chunked(SUPPRESSION_QUERY_CHUNK_SIZE)
                .flatMapTo(HashSet()) { chunk -> reminderDao.getSuppressedSourceMessageIds(chunk) }
        if (suppressedSourceIds.isEmpty()) return requests
        return requests.filterNot { it.sourceMessageId != null && it.sourceMessageId in suppressedSourceIds }
    }

    private fun buildExtractedReminderEntity(
        canonicalReminderId: String,
        request: ExtractedReminderRequest,
        existing: ReminderEntity?,
        nowEpochMillis: Long,
    ): ReminderEntity =
        ReminderEntity(
            reminderId = canonicalReminderId,
            sourceMessageId = request.sourceMessageId,
            reminderType = request.reminderType.name,
            title = request.title,
            providerName = request.providerName,
            eventEpochMillis = request.eventEpochMillis,
            amountPaise = request.amountPaise,
            referenceCode = request.referenceCode,
            status = request.status.name,
            recurrenceRule = existing?.recurrenceRule,
            createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowEpochMillis,
            updatedAtEpochMillis = nowEpochMillis,
            userModifiedAtEpochMillis = existing?.userModifiedAtEpochMillis,
            lastReconciledPaymentEpochMillis = existing?.lastReconciledPaymentEpochMillis,
            lastReconciledTransactionId = existing?.lastReconciledTransactionId,
            deliveryStage =
                if (request.reminderType == ReminderType.DELIVERY) {
                    request.deliveryStage?.name ?: existing?.deliveryStage ?: DeliveryStage.SCHEDULED.name
                } else {
                    null
                },
        )

    private suspend fun persistExtractedRemindersAtomically(
        reminderDao: ReminderScheduleDao,
        remindersToUpsert: List<ReminderEntity>,
        schedulesToUpsert: List<ReminderScheduleEntity>,
        staleScheduleIdsToDelete: List<String>,
    ) {
        if (staleScheduleIdsToDelete.isEmpty()) {
            reminderDao.upsertRemindersWithSchedulesBatch(remindersToUpsert, schedulesToUpsert)
        } else {
            reminderDao.upsertRemindersAndReplaceStaleSchedulesBatch(
                reminders = remindersToUpsert,
                schedules = schedulesToUpsert,
                staleScheduleIds = staleScheduleIdsToDelete,
            )
        }
    }

    private suspend fun cancelStaleExtractedSchedules(
        staleSchedulesToCancel: List<Pair<String, List<ReminderScheduleEntity>>>,
        hasEntriesToArm: Boolean,
        nowEpochMillis: Long,
    ) {
        if (staleSchedulesToCancel.isEmpty()) return
        val keysToRemove = mutableListOf<Pair<DirectBootItemType, String>>()
        for ((reminderTypeName, staleSchedules) in staleSchedulesToCancel) {
            cancelReminderScheduleAlarms(reminderTypeName, staleSchedules)
            collectDirectBootRemovalKeys(reminderTypeName, staleSchedules, keysToRemove)
        }
        val remaining =
            if (keysToRemove.isNotEmpty()) {
                directBootIndexStore.removeEntries(keysToRemove, nowEpochMillis)
            } else {
                null
            }
        if (!hasEntriesToArm) {
            val updatedCount = remaining ?: runCatching { directBootIndexStore.readEntries().size }.getOrNull()
            if (updatedCount != null) {
                _armedDirectBootCount.value = updatedCount
            }
        }
    }

    private suspend fun loadExistingRemindersById(
        reminderDao: ReminderScheduleDao,
        uniqueCanonicalIds: Set<String>,
    ): Map<String, ReminderEntity> {
        if (uniqueCanonicalIds.isEmpty()) return emptyMap()
        val existingById = HashMap<String, ReminderEntity>(uniqueCanonicalIds.size)
        for (chunk in uniqueCanonicalIds.chunked(SUPPRESSION_QUERY_CHUNK_SIZE)) {
            for (reminder in reminderDao.getRemindersByIds(chunk)) {
                existingById[reminder.reminderId.lowercase()] = reminder
            }
        }
        return existingById
    }

    private suspend fun loadExistingSchedulesByReminderId(
        reminderDao: ReminderScheduleDao,
        reminderIds: List<String>,
    ): Map<String, List<ReminderScheduleEntity>> {
        if (reminderIds.isEmpty()) return emptyMap()
        val grouped = HashMap<String, MutableList<ReminderScheduleEntity>>(reminderIds.size)
        for (chunk in reminderIds.chunked(SUPPRESSION_QUERY_CHUNK_SIZE)) {
            for (schedule in reminderDao.getSchedulesByReminderIds(chunk)) {
                grouped.getOrPut(schedule.reminderId.lowercase()) { mutableListOf() }.add(schedule)
            }
        }
        return grouped
    }

    private fun filterAndDeduplicateExtractedReminders(
        canonicalizedRequests: List<ExtractedReminderRequest>,
        existingById: Map<String, ReminderEntity>,
    ): LinkedHashMap<String, ExtractedReminderRequest> {
        val acceptedById = LinkedHashMap<String, ExtractedReminderRequest>(canonicalizedRequests.size)
        for (request in canonicalizedRequests) {
            val canonicalId = request.reminderId
            val existing = existingById[canonicalId]
            if (
                shouldSkipExtractedReminder(
                    existingStatus = existing?.status,
                    existingUserModifiedAtEpochMillis = existing?.userModifiedAtEpochMillis,
                    incomingStatus = request.status,
                )
            ) {
                continue
            }
            if (isStaleDeliveryUpdateForExisting(existing, request)) {
                continue
            }
            val previousInBatch = acceptedById[canonicalId]
            if (
                previousInBatch != null &&
                (
                    shouldSkipExtractedReminder(
                        existingStatus = previousInBatch.status.name,
                        existingUserModifiedAtEpochMillis = null,
                        incomingStatus = request.status,
                    ) ||
                        isOlderIntraBatchDeliveryUpdate(previousInBatch, request)
                )
            ) {
                continue
            }
            acceptedById[canonicalId] = request
        }
        return acceptedById
    }

    private fun isStaleDeliveryUpdateForExisting(
        existing: ReminderEntity?,
        incoming: ExtractedReminderRequest,
    ): Boolean {
        if (existing == null || incoming.reminderType != ReminderType.DELIVERY) return false
        if (existing.reminderType != ReminderType.DELIVERY.name) return false
        val existingSourceId = existing.sourceMessageId ?: return false
        val incomingSourceId = incoming.sourceMessageId ?: return false
        return incomingSourceId < existingSourceId
    }

    private fun isOlderIntraBatchDeliveryUpdate(
        previousInBatch: ExtractedReminderRequest,
        incoming: ExtractedReminderRequest,
    ): Boolean {
        if (incoming.reminderType != ReminderType.DELIVERY || previousInBatch.reminderType != ReminderType.DELIVERY) {
            return false
        }
        val prevTs = previousInBatch.sourceMessageTimestampEpochMillis
        val incomingTs = incoming.sourceMessageTimestampEpochMillis
        if (prevTs != null && incomingTs != null && incomingTs != prevTs) {
            return incomingTs < prevTs
        }
        val prevSourceId = previousInBatch.sourceMessageId
        val incomingSourceId = incoming.sourceMessageId
        if (prevSourceId != null && incomingSourceId != null && incomingSourceId != prevSourceId) {
            return incomingSourceId < prevSourceId
        }
        return false
    }

    private fun shouldSkipExtractedReminder(
        existingStatus: String?,
        existingUserModifiedAtEpochMillis: Long?,
        incomingStatus: ReminderStatus,
    ): Boolean {
        if (existingStatus == null) return false
        if (existingUserModifiedAtEpochMillis != null) return true
        if (existingStatus == ReminderStatus.COMPLETED.name || existingStatus == ReminderStatus.DISMISSED.name) {
            return true
        }
        return existingStatus != ReminderStatus.SUGGESTED.name && incomingStatus == ReminderStatus.SUGGESTED
    }

    private fun buildExtractedReminderSchedules(
        canonicalReminderId: String,
        triggers: List<Long>,
        existingSchedules: List<ReminderScheduleEntity>,
        exactAllowed: Boolean,
        nowEpochMillis: Long,
    ): List<ReminderScheduleEntity> {
        val existingByScheduleId = existingSchedules.associateBy { it.scheduleId.lowercase() }
        val existingByTrigger = existingSchedules.groupBy { it.triggerEpochMillis }
        return triggers.map { triggerMillis ->
            val deterministicScheduleId = deterministicReminderScheduleId(canonicalReminderId, triggerMillis)
            val preserved =
                existingByScheduleId[deterministicScheduleId]
                    ?: existingByTrigger[triggerMillis]?.firstOrNull {
                        it.snoozedUntilMillis != null || it.firedAtEpochMillis != null
                    }
                    ?: existingByTrigger[triggerMillis]?.firstOrNull()
            ReminderScheduleEntity(
                scheduleId = deterministicScheduleId,
                reminderId = canonicalReminderId,
                triggerEpochMillis = triggerMillis,
                exactAlarmGranted = exactAllowed,
                firedAtEpochMillis = preserved?.firedAtEpochMillis,
                firedInDirectBoot = preserved?.firedInDirectBoot ?: false,
                snoozedUntilMillis = preserved?.snoozedUntilMillis,
                createdAtEpochMillis = preserved?.createdAtEpochMillis ?: nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            )
        }
    }

    private fun armReminderTriggerEntriesBatch(
        entries: List<DirectBootTriggerEntry>,
        exactAllowed: Boolean,
        nowEpochMillis: Long,
    ) {
        val existingEntries = runCatching { directBootIndexStore.readEntries() }.getOrElse { emptyList() }
        val incomingUuids = entries.mapTo(HashSet(entries.size)) { it.scheduleUuid.lowercase() }
        val preservedEntries = existingEntries.filterNot { it.scheduleUuid.lowercase() in incomingUuids }
        val armedCount = directBootIndexStore.replaceEntries(preservedEntries + entries, nowEpochMillis)
        val effectiveExactAllowed = resolveEffectiveExactAllowed(exactAllowed)
        for (entry in entries) {
            armSingleTrigger(
                entry = entry,
                exactAllowed = effectiveExactAllowed,
                isUnlocked = true,
                nowEpochMillis = nowEpochMillis,
            )
        }
        _armedDirectBootCount.value = armedCount
    }

    /**
     * Promotes a [ReminderStatus.SUGGESTED] reminder to [ReminderStatus.ACTIVE] and reconciles
     * Direct Boot triggers so its alarms are armed immediately.
     */
    suspend fun confirmSuggestedReminder(
        reminderId: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        withContext(ioDispatcher) {
            check(userUnlockedChecker.isUserUnlocked()) {
                "Cannot confirm reminder before user unlock."
            }
            val reminderDao = reminderDaoProvider.get()
            val bundle = reminderDao.getReminderWithSchedules(reminderId) ?: return@withContext
            reminderDao.updateReminderStatus(
                reminderId = reminderId,
                status = ReminderStatus.ACTIVE.name,
                updatedAtEpochMillis = nowEpochMillis,
            )
            if (bundle.schedules.isEmpty()) {
                upsertFallbackReminderSchedule(
                    reminderDao = reminderDao,
                    reminderId = reminderId,
                    eventEpochMillis = bundle.reminder.eventEpochMillis,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        }
        reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
    }

    /**
     * Marks a reminder as [ReminderStatus.DISMISSED] and cleans up any armed Direct Boot alarms.
     */
    suspend fun dismissReminder(
        reminderId: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        withContext(ioDispatcher) {
            check(userUnlockedChecker.isUserUnlocked()) {
                "Cannot dismiss reminder before user unlock."
            }
            val reminderDao = reminderDaoProvider.get()
            val bundle = reminderDao.getReminderWithSchedules(reminderId)
            reminderDao.updateReminderStatus(
                reminderId = reminderId,
                status = ReminderStatus.DISMISSED.name,
                updatedAtEpochMillis = nowEpochMillis,
            )
            bundle?.let { cancelReminderScheduleAlarms(it.reminder.reminderType, it.schedules) }
        }
        reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
    }

    /**
     * Marks the specified reminders as [ReminderStatus.DISMISSED] in one chunked batch transaction,
     * cancels their OS alarms, removes all Direct Boot trigger entries in one index update, and
     * runs a single [reconcileAll] pass.
     */
    suspend fun dismissRemindersBatch(
        reminderIds: List<String>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Int {
        val distinctIds = reminderIds.distinct()
        if (distinctIds.isEmpty()) return 0
        val dismissedCount =
            withContext(ioDispatcher) {
                check(userUnlockedChecker.isUserUnlocked()) {
                    "Cannot dismiss reminders before user unlock."
                }
                val reminderDao = reminderDaoProvider.get()
                val matchingBundles = reminderDao.getRemindersWithSchedulesByIds(distinctIds)
                val directBootKeysToRemove = mutableListOf<Pair<DirectBootItemType, String>>()
                for (bundle in matchingBundles) {
                    cancelReminderScheduleAlarms(bundle.reminder.reminderType, bundle.schedules)
                    collectDirectBootRemovalKeys(bundle.reminder.reminderType, bundle.schedules, directBootKeysToRemove)
                }
                if (directBootKeysToRemove.isNotEmpty()) {
                    directBootIndexStore.removeEntries(directBootKeysToRemove, nowEpochMillis)
                }
                reminderDao.updateReminderStatusByIds(
                    reminderIds = distinctIds,
                    status = ReminderStatus.DISMISSED.name,
                    updatedAtEpochMillis = nowEpochMillis,
                )
            }
        reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
        return dismissedCount
    }

    /**
     * Marks all [ReminderStatus.COMPLETED] reminders as [ReminderStatus.DISMISSED], deletes their
     * schedule rows in Room, cancels any remaining OS alarms / Direct Boot entries, and reconciles
     * schedules. Source SMS messages in `TelephonyProvider` are never modified.
     */
    suspend fun dismissCompletedReminders(nowEpochMillis: Long = System.currentTimeMillis()): Int {
        val dismissedCount =
            withContext(ioDispatcher) {
                check(userUnlockedChecker.isUserUnlocked()) {
                    "Cannot dismiss completed reminders before user unlock."
                }
                val reminderDao = reminderDaoProvider.get()
                val completedBundles = reminderDao.getCompletedRemindersWithSchedules()
                val directBootKeysToRemove = mutableListOf<Pair<DirectBootItemType, String>>()
                for (bundle in completedBundles) {
                    cancelReminderScheduleAlarms(bundle.reminder.reminderType, bundle.schedules)
                    collectDirectBootRemovalKeys(bundle.reminder.reminderType, bundle.schedules, directBootKeysToRemove)
                }
                if (directBootKeysToRemove.isNotEmpty()) {
                    directBootIndexStore.removeEntries(directBootKeysToRemove, nowEpochMillis)
                }
                reminderDao.dismissCompletedReminders(updatedAtEpochMillis = nowEpochMillis)
            }
        reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
        return dismissedCount
    }

    /**
     * Marks the specified [ReminderStatus.COMPLETED] reminders as [ReminderStatus.DISMISSED] in one
     * batch, deletes their schedule rows in Room, cancels any remaining OS alarms / Direct Boot
     * entries, and runs a single [reconcileAll] pass. Source SMS messages in `TelephonyProvider`
     * are never modified.
     */
    suspend fun dismissCompletedRemindersByIds(
        reminderIds: List<String>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Int {
        val distinctIds = reminderIds.distinct()
        if (distinctIds.isEmpty()) return 0
        val targetIds = distinctIds.toSet()
        val dismissedCount =
            withContext(ioDispatcher) {
                check(userUnlockedChecker.isUserUnlocked()) {
                    "Cannot dismiss completed reminders before user unlock."
                }
                val reminderDao = reminderDaoProvider.get()
                val matchingBundles =
                    reminderDao
                        .getCompletedRemindersWithSchedules()
                        .filter { bundle -> bundle.reminder.reminderId in targetIds }
                val directBootKeysToRemove = mutableListOf<Pair<DirectBootItemType, String>>()
                for (bundle in matchingBundles) {
                    cancelReminderScheduleAlarms(bundle.reminder.reminderType, bundle.schedules)
                    collectDirectBootRemovalKeys(bundle.reminder.reminderType, bundle.schedules, directBootKeysToRemove)
                }
                if (directBootKeysToRemove.isNotEmpty()) {
                    directBootIndexStore.removeEntries(directBootKeysToRemove, nowEpochMillis)
                }
                reminderDao.dismissCompletedRemindersByIds(
                    reminderIds = distinctIds,
                    updatedAtEpochMillis = nowEpochMillis,
                )
            }
        reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
        return dismissedCount
    }

    /**
     * Snoozes an active reminder by [snoozeDurationMillis] and re-arms its Direct Boot trigger
     * without resetting unrelated past or future schedules on multi-trigger reminders.
     */
    suspend fun snoozeReminder(
        reminderId: String,
        snoozeDurationMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) = snoozeReminder(
        reminderId = reminderId,
        snoozeDurationMillis = snoozeDurationMillis,
        scheduleId = null,
        nowEpochMillis = nowEpochMillis,
    )

    /**
     * Snoozes a single schedule (identified by [scheduleId], or the most relevant fired/upcoming
     * schedule when [scheduleId] is null) of an active reminder by [snoozeDurationMillis] without
     * re-firing past alerts or overwriting future due-day/departure schedules.
     */
    suspend fun snoozeReminder(
        reminderId: String,
        snoozeDurationMillis: Long,
        scheduleId: String?,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val snoozedUntil = nowEpochMillis + snoozeDurationMillis.coerceAtLeast(60_000L)
        withContext(ioDispatcher) {
            check(userUnlockedChecker.isUserUnlocked()) {
                "Cannot snooze reminder before user unlock."
            }
            val reminderDao = reminderDaoProvider.get()
            val bundle = reminderDao.getReminderWithSchedules(reminderId) ?: return@withContext
            val targetSchedule = selectScheduleToSnooze(bundle.schedules, scheduleId, nowEpochMillis)
            if (targetSchedule == null) {
                val exactAllowed = refreshExactAlarmCapabilityState()
                reminderDao.upsertSchedule(
                    ReminderScheduleEntity(
                        scheduleId = UUID.randomUUID().toString().lowercase(),
                        reminderId = reminderId,
                        triggerEpochMillis = snoozedUntil,
                        exactAlarmGranted = exactAllowed,
                        snoozedUntilMillis = snoozedUntil,
                        createdAtEpochMillis = nowEpochMillis,
                        updatedAtEpochMillis = nowEpochMillis,
                    ),
                )
            } else {
                reminderDao.upsertSchedule(
                    targetSchedule.copy(
                        snoozedUntilMillis = snoozedUntil,
                        firedAtEpochMillis = null,
                        firedInDirectBoot = false,
                        updatedAtEpochMillis = nowEpochMillis,
                    ),
                )
            }
        }
        reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
    }

    private fun selectScheduleToSnooze(
        schedules: List<ReminderScheduleEntity>,
        scheduleId: String?,
        nowEpochMillis: Long,
    ): ReminderScheduleEntity? {
        if (schedules.isEmpty()) return null
        val normalizedScheduleId =
            scheduleId
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { raw ->
                    runCatching { UUID.fromString(raw).toString().lowercase() }.getOrElse { raw.lowercase() }
                }
        if (normalizedScheduleId != null) {
            schedules
                .firstOrNull { it.scheduleId.equals(normalizedScheduleId, ignoreCase = true) }
                ?.let { return it }
        }
        val mostRecentlyFired =
            schedules
                .filter { it.firedAtEpochMillis != null }
                .maxByOrNull { it.firedAtEpochMillis ?: Long.MIN_VALUE }
        if (mostRecentlyFired != null) {
            return mostRecentlyFired
        }
        val duePending =
            schedules
                .filter { (it.snoozedUntilMillis ?: it.triggerEpochMillis) <= nowEpochMillis }
                .maxByOrNull { it.snoozedUntilMillis ?: it.triggerEpochMillis }
        if (duePending != null) {
            return duePending
        }
        return schedules.minByOrNull { it.snoozedUntilMillis ?: it.triggerEpochMillis }
    }

    /**
     * Updates a reminder's title, type, and event/trigger timestamp while preserving its existing
     * recurrence rule and relative alert offsets, then reconciles its Direct Boot alarms.
     */
    suspend fun updateReminder(
        reminderId: String,
        title: String,
        reminderType: ReminderType,
        eventEpochMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        updateReminderInternal(
            reminderId = reminderId,
            title = title,
            reminderType = reminderType,
            eventEpochMillis = eventEpochMillis,
            triggerEpochMillisList = null,
            updateRecurrenceRule = false,
            recurrenceRule = null,
            nowEpochMillis = nowEpochMillis,
        )
    }

    /**
     * Updates a reminder's title, type, event/trigger timestamp, and recurrence rule (clearing it
     * when [recurrenceRule] is `null`) while preserving existing relative alert offsets, then
     * reconciles its Direct Boot alarms.
     */
    @Suppress("LongParameterList")
    suspend fun updateReminder(
        reminderId: String,
        title: String,
        reminderType: ReminderType,
        eventEpochMillis: Long,
        recurrenceRule: String?,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        updateReminderInternal(
            reminderId = reminderId,
            title = title,
            reminderType = reminderType,
            eventEpochMillis = eventEpochMillis,
            triggerEpochMillisList = null,
            updateRecurrenceRule = true,
            recurrenceRule = recurrenceRule,
            nowEpochMillis = nowEpochMillis,
        )
    }

    /**
     * Updates a reminder's title, type, event timestamp, and explicit alert trigger timestamps
     * while preserving its existing recurrence rule, then reconciles its Direct Boot alarms.
     */
    @Suppress("LongParameterList")
    suspend fun updateReminder(
        reminderId: String,
        title: String,
        reminderType: ReminderType,
        eventEpochMillis: Long,
        triggerEpochMillisList: List<Long>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        updateReminderInternal(
            reminderId = reminderId,
            title = title,
            reminderType = reminderType,
            eventEpochMillis = eventEpochMillis,
            triggerEpochMillisList = triggerEpochMillisList,
            updateRecurrenceRule = false,
            recurrenceRule = null,
            nowEpochMillis = nowEpochMillis,
        )
    }

    /**
     * Updates a reminder's title, type, event timestamp, explicit alert trigger timestamps, and
     * recurrence rule (clearing it when [recurrenceRule] is `null`), then reconciles its Direct
     * Boot alarms.
     */
    @Suppress("LongParameterList")
    suspend fun updateReminder(
        reminderId: String,
        title: String,
        reminderType: ReminderType,
        eventEpochMillis: Long,
        triggerEpochMillisList: List<Long>,
        recurrenceRule: String?,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        updateReminderInternal(
            reminderId = reminderId,
            title = title,
            reminderType = reminderType,
            eventEpochMillis = eventEpochMillis,
            triggerEpochMillisList = triggerEpochMillisList,
            updateRecurrenceRule = true,
            recurrenceRule = recurrenceRule,
            nowEpochMillis = nowEpochMillis,
        )
    }

    /**
     * Updates a reminder's title, type, event/trigger timestamp, recurrence rule (clearing it when
     * [recurrenceRule] is `null`), and optional bill metadata ([providerName] and [amountPaise])
     * while preserving existing relative alert offsets, then reconciles its Direct Boot alarms.
     */
    @Suppress("LongParameterList")
    suspend fun updateReminder(
        reminderId: String,
        title: String,
        reminderType: ReminderType,
        eventEpochMillis: Long,
        recurrenceRule: String?,
        providerName: String?,
        amountPaise: Long?,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        updateReminderInternal(
            reminderId = reminderId,
            title = title,
            reminderType = reminderType,
            eventEpochMillis = eventEpochMillis,
            triggerEpochMillisList = null,
            updateRecurrenceRule = true,
            recurrenceRule = recurrenceRule,
            updateBillMetadata = true,
            providerName = providerName,
            amountPaise = amountPaise,
            nowEpochMillis = nowEpochMillis,
        )
    }

    /**
     * Updates a reminder's title, type, event timestamp, explicit alert trigger timestamps,
     * recurrence rule (clearing it when [recurrenceRule] is `null`), and optional bill metadata
     * ([providerName] and [amountPaise]), then reconciles its Direct Boot alarms.
     */
    @Suppress("LongParameterList")
    suspend fun updateReminder(
        reminderId: String,
        title: String,
        reminderType: ReminderType,
        eventEpochMillis: Long,
        triggerEpochMillisList: List<Long>,
        recurrenceRule: String?,
        providerName: String?,
        amountPaise: Long?,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        updateReminderInternal(
            reminderId = reminderId,
            title = title,
            reminderType = reminderType,
            eventEpochMillis = eventEpochMillis,
            triggerEpochMillisList = triggerEpochMillisList,
            updateRecurrenceRule = true,
            recurrenceRule = recurrenceRule,
            updateBillMetadata = true,
            providerName = providerName,
            amountPaise = amountPaise,
            nowEpochMillis = nowEpochMillis,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun updateReminderInternal(
        reminderId: String,
        title: String,
        reminderType: ReminderType,
        eventEpochMillis: Long,
        triggerEpochMillisList: List<Long>?,
        updateRecurrenceRule: Boolean,
        recurrenceRule: String?,
        updateBillMetadata: Boolean = false,
        providerName: String? = null,
        amountPaise: Long? = null,
        nowEpochMillis: Long,
    ) {
        val trimmedTitle = title.trim()
        if (trimmedTitle.isEmpty()) return
        withContext(ioDispatcher) {
            check(userUnlockedChecker.isUserUnlocked()) {
                "Cannot update reminder before user unlock."
            }
            val reminderDao = reminderDaoProvider.get()
            val exactAllowed = refreshExactAlarmCapabilityState()
            val existingBundle = reminderDao.getReminderWithSchedules(reminderId)
            val resolvedTriggers =
                resolveUpdatedReminderTriggers(
                    existingBundle = existingBundle,
                    eventEpochMillis = eventEpochMillis,
                    explicitTriggers = triggerEpochMillisList,
                    nowEpochMillis = nowEpochMillis,
                )
            if (existingBundle != null) {
                cancelReminderScheduleAlarms(existingBundle.reminder.reminderType, existingBundle.schedules)
                removeReminderDirectBootEntries(
                    existingBundle.reminder.reminderType,
                    existingBundle.schedules,
                    nowEpochMillis,
                )
            }
            persistUpdatedReminderRow(
                reminderDao = reminderDao,
                existingBundle = existingBundle,
                reminderId = reminderId,
                trimmedTitle = trimmedTitle,
                reminderType = reminderType,
                eventEpochMillis = eventEpochMillis,
                updateRecurrenceRule = updateRecurrenceRule,
                recurrenceRule = recurrenceRule,
                updateBillMetadata = updateBillMetadata,
                providerName = providerName,
                amountPaise = amountPaise,
                nowEpochMillis = nowEpochMillis,
            )
            if (existingBundle != null && existingBundle.reminder.eventEpochMillis != eventEpochMillis) {
                reminderDao.updatePaymentCycleEventEpochMillis(
                    reminderId = reminderId,
                    oldCycleEventEpochMillis = existingBundle.reminder.eventEpochMillis,
                    newCycleEventEpochMillis = eventEpochMillis,
                )
            }
            replaceReminderSchedules(
                reminderDao = reminderDao,
                reminderId = reminderId,
                resolvedTriggers = resolvedTriggers,
                exactAllowed = exactAllowed,
                nowEpochMillis = nowEpochMillis,
            )
        }
        reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = nowEpochMillis)
    }

    private suspend fun replaceReminderSchedules(
        reminderDao: ReminderScheduleDao,
        reminderId: String,
        resolvedTriggers: List<Long>,
        exactAllowed: Boolean,
        nowEpochMillis: Long,
    ) {
        reminderDao.deleteSchedulesForReminder(reminderId)
        val canonicalReminderId =
            runCatching { UUID.fromString(reminderId).toString().lowercase() }
                .getOrElse { reminderId.lowercase() }
        val updatedSchedules =
            buildDeterministicReminderSchedules(
                canonicalReminderId = canonicalReminderId,
                triggers = resolvedTriggers,
                exactAllowed = exactAllowed,
                nowEpochMillis = nowEpochMillis,
            )
        reminderDao.upsertSchedules(updatedSchedules)
    }

    @Suppress("LongParameterList")
    private suspend fun persistUpdatedReminderRow(
        reminderDao: ReminderScheduleDao,
        existingBundle: ReminderWithSchedules?,
        reminderId: String,
        trimmedTitle: String,
        reminderType: ReminderType,
        eventEpochMillis: Long,
        updateRecurrenceRule: Boolean,
        recurrenceRule: String?,
        updateBillMetadata: Boolean,
        providerName: String?,
        amountPaise: Long?,
        nowEpochMillis: Long,
    ) {
        if (existingBundle != null) {
            val effectiveRecurrenceRule =
                if (updateRecurrenceRule) {
                    ReminderRecurrenceCalculator.normalizeSupportedRule(recurrenceRule)
                } else {
                    existingBundle.reminder.recurrenceRule
                }
            val switchedAwayFromBill =
                existingBundle.reminder.reminderType == ReminderType.BILL.name &&
                    reminderType != ReminderType.BILL
            val effectiveProviderName =
                when {
                    switchedAwayFromBill -> null
                    updateBillMetadata -> providerName?.trim()?.takeIf { it.isNotBlank() }
                    else -> existingBundle.reminder.providerName
                }
            val effectiveAmountPaise =
                when {
                    switchedAwayFromBill -> null
                    updateBillMetadata -> amountPaise?.takeIf { it > 0L }
                    else -> existingBundle.reminder.amountPaise
                }
            reminderDao.upsertReminder(
                existingBundle.reminder.copy(
                    title = trimmedTitle,
                    reminderType = reminderType.name,
                    providerName = effectiveProviderName,
                    amountPaise = effectiveAmountPaise,
                    eventEpochMillis = eventEpochMillis,
                    recurrenceRule = effectiveRecurrenceRule,
                    updatedAtEpochMillis = nowEpochMillis,
                    userModifiedAtEpochMillis = nowEpochMillis,
                ),
            )
        } else {
            reminderDao.updateReminderDetails(
                reminderId = reminderId,
                title = trimmedTitle,
                reminderType = reminderType.name,
                eventEpochMillis = eventEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            )
        }
    }

    private fun resolveUpdatedReminderTriggers(
        existingBundle: ReminderWithSchedules?,
        eventEpochMillis: Long,
        explicitTriggers: List<Long>?,
        nowEpochMillis: Long,
    ): List<Long> {
        val candidateTriggers =
            if (explicitTriggers != null) {
                explicitTriggers.distinct().sorted()
            } else if (existingBundle != null && existingBundle.schedules.isNotEmpty()) {
                val preservedOffsets =
                    existingBundle.schedules
                        .map { schedule ->
                            (existingBundle.reminder.eventEpochMillis - schedule.triggerEpochMillis).coerceAtLeast(0L)
                        }.distinct()
                        .sorted()
                preservedOffsets
                    .map { offset -> (eventEpochMillis - offset).coerceAtLeast(1L) }
                    .distinct()
                    .sorted()
            } else {
                listOf(eventEpochMillis)
            }
        val futureTriggers = candidateTriggers.filter { it > nowEpochMillis }
        return futureTriggers.ifEmpty { listOf(eventEpochMillis) }
    }

    /**
     * Arms `AlarmManager` (and `FallbackWorkScheduler` when exact alarms are unavailable) for a
     * scheduled SMS trigger immediately after persisting it in Room and the Direct Boot index.
     */
    fun armScheduledSmsTrigger(
        scheduleUuid: String,
        triggerEpochMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
        armedDirectBootCount: Int? = null,
    ): Boolean {
        val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
        val exactAllowed = refreshExactAlarmCapabilityState()
        val entry =
            DirectBootTriggerEntry(
                scheduleUuid = canonicalUuid,
                triggerEpochMillis = triggerEpochMillis,
                itemType = DirectBootItemType.SCHEDULED_SMS,
            )
        armSingleTrigger(
            entry = entry,
            exactAllowed = resolveEffectiveExactAllowed(exactAllowed),
            isUnlocked = userUnlockedChecker.isUserUnlocked(),
            nowEpochMillis = nowEpochMillis,
        )
        _armedDirectBootCount.value =
            armedDirectBootCount ?: runCatching { directBootIndexStore.readEntries().size }.getOrDefault(0)
        return exactAllowed
    }

    /**
     * Cancels both `AlarmManager` and `FallbackWorkScheduler` entries for a scheduled SMS.
     */
    fun cancelScheduledSmsTrigger(
        scheduleUuid: String,
        armedDirectBootCount: Int? = null,
    ) {
        val canonicalUuid =
            runCatching {
                UUID.fromString(scheduleUuid).toString().lowercase()
            }.getOrNull() ?: return
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val pendingIntent =
            AlarmTriggerIntentFactory.createAlarmPendingIntent(
                context = context,
                itemType = DirectBootItemType.SCHEDULED_SMS,
                scheduleUuid = canonicalUuid,
            )
        runCatching { alarmManager?.cancel(pendingIntent) }
        runCatching { pendingIntent.cancel() }
        fallbackWorkScheduler.cancelInexactFallbackWork(
            "${DirectBootItemType.SCHEDULED_SMS.name}:$canonicalUuid",
        )
        armedTriggerStates.remove(scheduleItemKey(DirectBootItemType.SCHEDULED_SMS, canonicalUuid))
        _armedDirectBootCount.value =
            armedDirectBootCount ?: runCatching { directBootIndexStore.readEntries().size }.getOrDefault(0)
    }

    internal fun updateArmedDirectBootCount(count: Int) {
        _armedDirectBootCount.value = count
    }

    /**
     * Cancels all armed Direct Boot alarms and fallback work, then clears the encrypted Direct Boot
     * trigger index. Invoked during full app data erasure.
     */
    fun clearAllScheduledTriggersAndAlarms(): Int {
        val entries = runCatching { directBootIndexStore.readEntries() }.getOrDefault(emptyList())
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        for (entry in entries) {
            val pendingIntent =
                AlarmTriggerIntentFactory.createAlarmPendingIntent(
                    context = context,
                    itemType = entry.itemType,
                    scheduleUuid = entry.scheduleUuid,
                )
            runCatching { alarmManager?.cancel(pendingIntent) }
            runCatching { pendingIntent.cancel() }
            fallbackWorkScheduler.cancelInexactFallbackWork("${entry.itemType.name}:${entry.scheduleUuid}")
        }
        runCatching { directBootIndexStore.clear() }
        pendingLockedFiredKeys.clear()
        armedTriggerStates.clear()
        _armedDirectBootCount.value = 0
        return entries.size
    }

    /**
     * Reconciles exact-alarm permission state, Direct Boot triggers, pre-unlock notifications,
     * post-unlock card hydration, and due/stuck scheduled SMS messages.
     */
    suspend fun reconcileAll(
        reason: ReconcileReason,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        reconcileMutex.withLock {
            reconcileAllCount.incrementAndGet()
            val forceFullRearm = shouldForceFullRearm(reason)
            if (forceFullRearm) {
                armedTriggerStates.clear()
            }
            val exactAllowed = refreshExactAlarmCapabilityState()
            if (!userUnlockedChecker.isUserUnlocked()) {
                reconcileLockedDirectBoot(
                    effectiveExactAllowed = resolveEffectiveExactAllowed(exactAllowed),
                    nowEpochMillis = nowEpochMillis,
                )
                return@withLock
            }

            reconcileUnlocked(
                reason = reason,
                exactAllowed = exactAllowed,
                nowEpochMillis = nowEpochMillis,
            )
        }
    }

    /**
     * Handles an OS alarm broadcast for `(itemType, scheduleUuid)` in either Direct Boot
     * (locked) or normal unlocked mode.
     */
    suspend fun onAlarmTriggered(
        itemType: DirectBootItemType,
        scheduleUuid: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) = withContext(ioDispatcher) {
        val canonicalUuid =
            runCatching {
                UUID.fromString(scheduleUuid).toString().lowercase()
            }.getOrNull() ?: return@withContext

        withScheduleItemLock(itemType, canonicalUuid) {
            if (!userUnlockedChecker.isUserUnlocked()) {
                handleLockedAlarmTrigger(
                    itemType = itemType,
                    canonicalUuid = canonicalUuid,
                    nowEpochMillis = nowEpochMillis,
                )
                return@withScheduleItemLock
            }

            // Unlocked path: hydrate full reminder notification or dispatch scheduled SMS
            when (itemType) {
                DirectBootItemType.TRAVEL_REMINDER,
                DirectBootItemType.BILL_REMINDER,
                DirectBootItemType.CUSTOM_REMINDER,
                -> {
                    val outcome =
                        fireAndHydrateUnlockedReminder(
                            scheduleId = canonicalUuid,
                            firedInDirectBoot = false,
                            nowEpochMillis = nowEpochMillis,
                        )
                    handleUnlockedReminderTriggerOutcome(
                        outcome = outcome,
                        itemType = itemType,
                        canonicalUuid = canonicalUuid,
                        nowEpochMillis = nowEpochMillis,
                    )
                }

                DirectBootItemType.SCHEDULED_SMS -> {
                    val itemKey = scheduleItemKey(itemType, canonicalUuid)
                    armedTriggerStates.remove(itemKey)
                    recordActiveReconcileMutation(itemKey)
                    fallbackWorkScheduler.cancelInexactFallbackWork(itemKey)
                    radioDispatcherProvider.get().dispatchDueMessage(
                        scheduleUuid = canonicalUuid,
                        nowEpochMillis = nowEpochMillis,
                    )
                }
            }
        }
    }

    private fun handleLockedAlarmTrigger(
        itemType: DirectBootItemType,
        canonicalUuid: String,
        nowEpochMillis: Long,
    ) {
        val itemKey = scheduleItemKey(itemType, canonicalUuid)
        armedTriggerStates.remove(itemKey)
        if (itemKey in pendingLockedFiredKeys) {
            return
        }
        val matched =
            runCatching { directBootIndexStore.findEntry(itemType, canonicalUuid) }.getOrNull()
                ?: DirectBootTriggerEntry(
                    scheduleUuid = canonicalUuid,
                    triggerEpochMillis = nowEpochMillis,
                    itemType = itemType,
                )
        if (!matched.firedWhileLocked) {
            notificationHelper.postPreUnlockRedactedAlert(matched)
            recordActiveReconcileMutation(itemKey)
            directBootIndexStore.markFiredWhileLocked(
                itemType = itemType,
                scheduleUuid = canonicalUuid,
                nowEpochMillis = nowEpochMillis,
            )
        }
    }

    private fun handleUnlockedReminderTriggerOutcome(
        outcome: ReminderTriggerOutcome,
        itemType: DirectBootItemType,
        canonicalUuid: String,
        nowEpochMillis: Long,
    ) {
        val workKey = scheduleItemKey(itemType, canonicalUuid)
        when (outcome) {
            is ReminderTriggerOutcome.NotDueYet -> {
                val entry =
                    DirectBootTriggerEntry(
                        scheduleUuid = canonicalUuid,
                        triggerEpochMillis = outcome.effectiveTriggerEpochMillis,
                        itemType = itemType,
                    )
                recordActiveReconcileMutation(workKey)
                val armedCount = directBootIndexStore.upsertEntry(entry, nowEpochMillis)
                val exactAllowed = refreshExactAlarmCapabilityState()
                armSingleTrigger(
                    entry = entry,
                    exactAllowed = resolveEffectiveExactAllowed(exactAllowed),
                    isUnlocked = true,
                    nowEpochMillis = nowEpochMillis,
                )
                _armedDirectBootCount.value = armedCount
            }

            ReminderTriggerOutcome.Fired -> {
                armedTriggerStates.remove(workKey)
                recordActiveReconcileMutation(workKey)
                fallbackWorkScheduler.cancelInexactFallbackWork(workKey)
                val remainingCount = directBootIndexStore.removeEntry(itemType, canonicalUuid, nowEpochMillis)
                _armedDirectBootCount.value = remainingCount
            }

            ReminderTriggerOutcome.Ineligible -> {
                armedTriggerStates.remove(workKey)
                recordActiveReconcileMutation(workKey)
                val alarmManager = context.getSystemService(AlarmManager::class.java)
                val pendingIntent =
                    AlarmTriggerIntentFactory.createAlarmPendingIntent(
                        context = context,
                        itemType = itemType,
                        scheduleUuid = canonicalUuid,
                    )
                runCatching { alarmManager?.cancel(pendingIntent) }
                runCatching { pendingIntent.cancel() }
                fallbackWorkScheduler.cancelInexactFallbackWork(workKey)
                val remainingCount = directBootIndexStore.removeEntry(itemType, canonicalUuid, nowEpochMillis)
                _armedDirectBootCount.value = remainingCount
            }
        }
    }

    private suspend fun reconcileLockedDirectBoot(
        effectiveExactAllowed: Boolean,
        nowEpochMillis: Long,
    ) {
        val entries = runCatching { directBootIndexStore.readEntries() }.getOrElse { emptyList() }
        _armedDirectBootCount.value = entries.size
        val newlyFiredKeys = mutableListOf<Pair<DirectBootItemType, String>>()
        val newlyFiredItemKeys = mutableListOf<String>()
        try {
            for (entry in entries) {
                reconcileLockedDirectBootEntry(
                    entry = entry,
                    effectiveExactAllowed = effectiveExactAllowed,
                    nowEpochMillis = nowEpochMillis,
                    newlyFiredKeys = newlyFiredKeys,
                    newlyFiredItemKeys = newlyFiredItemKeys,
                )
            }
        } finally {
            try {
                if (newlyFiredKeys.isNotEmpty()) {
                    directBootIndexStore.markFiredWhileLockedBatch(
                        keys = newlyFiredKeys,
                        nowEpochMillis = nowEpochMillis,
                    )
                }
            } finally {
                if (newlyFiredItemKeys.isNotEmpty()) {
                    pendingLockedFiredKeys.removeAll(newlyFiredItemKeys.toSet())
                }
            }
        }
    }

    private suspend fun reconcileLockedDirectBootEntry(
        entry: DirectBootTriggerEntry,
        effectiveExactAllowed: Boolean,
        nowEpochMillis: Long,
        newlyFiredKeys: MutableList<Pair<DirectBootItemType, String>>,
        newlyFiredItemKeys: MutableList<String>,
    ) {
        val canonicalUuid =
            runCatching {
                UUID.fromString(entry.scheduleUuid).toString().lowercase()
            }.getOrElse { entry.scheduleUuid.lowercase() }
        val itemKey = scheduleItemKey(entry.itemType, canonicalUuid)
        withScheduleItemLock(entry.itemType, canonicalUuid) {
            val latestEntry =
                runCatching {
                    directBootIndexStore.findEntry(entry.itemType, canonicalUuid)
                }.getOrNull() ?: return@withScheduleItemLock
            if (latestEntry.firedWhileLocked || itemKey in pendingLockedFiredKeys) {
                return@withScheduleItemLock
            }
            if (latestEntry.triggerEpochMillis <= nowEpochMillis) {
                armedTriggerStates.remove(itemKey)
                notificationHelper.postPreUnlockRedactedAlert(latestEntry)
                pendingLockedFiredKeys.add(itemKey)
                newlyFiredItemKeys.add(itemKey)
                newlyFiredKeys.add(latestEntry.itemType to latestEntry.scheduleUuid)
            } else {
                val appliedExact = armAlarmManagerOnly(latestEntry, effectiveExactAllowed)
                if (appliedExact != null) {
                    armedTriggerStates[itemKey] =
                        ArmedTriggerState(
                            triggerEpochMillis = latestEntry.triggerEpochMillis,
                            appliedExact = appliedExact,
                            isUnlocked = false,
                        )
                }
            }
        }
    }

    private suspend fun reconcileUnlocked(
        reason: ReconcileReason,
        exactAllowed: Boolean,
        nowEpochMillis: Long,
    ) {
        val effectiveExactAllowed = resolveEffectiveExactAllowed(exactAllowed)
        val forceFullRearm = shouldForceFullRearm(reason)
        val mutatedKeysDuringPass = ConcurrentHashMap.newKeySet<String>()
        activeReconcileMutatedKeys.set(mutatedKeysDuringPass)
        try {
            val reminderDao = reminderDaoProvider.get()
            val ledgerDao = ledgerDaoProvider.get()

            reminderDao.updatePendingExactAlarmFlag(
                exactAlarmGranted = exactAllowed,
                updatedAtEpochMillis = nowEpochMillis,
            )
            ledgerDao.updatePendingExactAlarmFlag(
                exactAlarmGranted = exactAllowed,
                updatedAtEpochMillis = nowEpochMillis,
            )

            reconcileInFlightRadioMessages(
                ledgerDao = ledgerDao,
                reason = reason,
                nowEpochMillis = nowEpochMillis,
            )

            val currentEntries =
                runCatching { directBootIndexStore.readEntries() }
                    .getOrElse { emptyList() }
            val lockedEntriesByKey =
                currentEntries.associateBy { scheduleItemKey(it.itemType, it.scheduleUuid) }

            val activeDirectBootEntries = mutableListOf<DirectBootTriggerEntry>()

            // 1. Reconcile active reminder schedules & hydrate any Direct Boot alerts
            reconcilePendingReminderSchedules(
                reminderDao = reminderDao,
                lockedEntriesByKey = lockedEntriesByKey,
                mutatedKeysDuringPass = mutatedKeysDuringPass,
                activeDirectBootEntries = activeDirectBootEntries,
                effectiveExactAllowed = effectiveExactAllowed,
                forceFullRearm = forceFullRearm,
                nowEpochMillis = nowEpochMillis,
            )

            // 2. Reconcile scheduled SMS queue & hydrate any due pre-unlock sends
            reconcilePendingScheduledMessages(
                ledgerDao = ledgerDao,
                reason = reason,
                lockedEntriesByKey = lockedEntriesByKey,
                mutatedKeysDuringPass = mutatedKeysDuringPass,
                activeDirectBootEntries = activeDirectBootEntries,
                effectiveExactAllowed = effectiveExactAllowed,
                forceFullRearm = forceFullRearm,
                nowEpochMillis = nowEpochMillis,
            )

            val desiredEntriesByKey =
                activeDirectBootEntries
                    .associateBy { scheduleItemKey(it.itemType, it.scheduleUuid) }
            cancelOrphanedDirectBootEntries(
                currentEntries = currentEntries,
                desiredKeys = desiredEntriesByKey.keys,
                mutatedKeysDuringPass = mutatedKeysDuringPass,
            )
            val desiredEntries =
                desiredEntriesByKey
                    .values
                    .sortedWith(DIRECT_BOOT_ENTRY_COMPARATOR)

            val armedCount =
                directBootIndexStore.mergeEntries(
                    desiredEntries = desiredEntries,
                    preserveLatestKeys = { mutatedKeysDuringPass.toSet() },
                    nowEpochMillis = nowEpochMillis,
                )
            _armedDirectBootCount.value = armedCount
        } finally {
            activeReconcileMutatedKeys.compareAndSet(mutatedKeysDuringPass, null)
        }
    }

    @Suppress("LongParameterList")
    private suspend fun reconcilePendingReminderSchedules(
        reminderDao: ReminderScheduleDao,
        lockedEntriesByKey: Map<String, DirectBootTriggerEntry>,
        mutatedKeysDuringPass: MutableSet<String>,
        activeDirectBootEntries: MutableList<DirectBootTriggerEntry>,
        effectiveExactAllowed: Boolean,
        forceFullRearm: Boolean,
        nowEpochMillis: Long,
    ) {
        val pendingSchedules = reminderDao.getPendingActiveSchedulesWithReminderType()
        for (pending in pendingSchedules) {
            val schedule = pending.schedule
            val reminderType =
                runCatching { ReminderType.valueOf(pending.reminderType) }
                    .getOrDefault(ReminderType.CUSTOM)
            val itemType = reminderType.toDirectBootItemType()
            val canonicalId = schedule.scheduleId.lowercase()
            val itemKey = scheduleItemKey(itemType, canonicalId)
            withScheduleItemLock(itemType, canonicalId) {
                val lockedEntry = lockedEntriesByKey[itemKey]
                val effectiveTrigger = schedule.snoozedUntilMillis ?: schedule.triggerEpochMillis

                if (lockedEntry?.firedWhileLocked == true || effectiveTrigger <= nowEpochMillis) {
                    armedTriggerStates.remove(itemKey)
                    val outcome =
                        fireAndHydrateUnlockedReminder(
                            scheduleId = schedule.scheduleId,
                            firedInDirectBoot = lockedEntry?.firedWhileLocked == true,
                            nowEpochMillis = nowEpochMillis,
                        )
                    if (outcome == ReminderTriggerOutcome.Fired) {
                        mutatedKeysDuringPass.remove(itemKey)
                    }
                    fallbackWorkScheduler.cancelInexactFallbackWork(itemKey)
                } else if (itemKey !in mutatedKeysDuringPass) {
                    val entry =
                        DirectBootTriggerEntry(
                            scheduleUuid = canonicalId,
                            triggerEpochMillis = effectiveTrigger,
                            itemType = itemType,
                        )
                    activeDirectBootEntries += entry
                    val desiredState =
                        ArmedTriggerState(
                            triggerEpochMillis = effectiveTrigger,
                            appliedExact = effectiveExactAllowed,
                            isUnlocked = true,
                        )
                    if (forceFullRearm || armedTriggerStates[itemKey] != desiredState) {
                        armSingleTrigger(
                            entry = entry,
                            exactAllowed = effectiveExactAllowed,
                            isUnlocked = true,
                            nowEpochMillis = nowEpochMillis,
                        )
                    }
                }
            }
        }
    }

    @Suppress("LongParameterList")
    private suspend fun reconcilePendingScheduledMessages(
        ledgerDao: ScheduledMessageLedgerDao,
        reason: ReconcileReason,
        lockedEntriesByKey: Map<String, DirectBootTriggerEntry>,
        mutatedKeysDuringPass: MutableSet<String>,
        activeDirectBootEntries: MutableList<DirectBootTriggerEntry>,
        effectiveExactAllowed: Boolean,
        forceFullRearm: Boolean,
        nowEpochMillis: Long,
    ) {
        val radioDispatcher by lazy { radioDispatcherProvider.get() }
        val pendingMessages = ledgerDao.getPendingScheduledMessages()
        for (message in pendingMessages) {
            val canonicalUuid = message.scheduleUuid.lowercase()
            val itemKey = scheduleItemKey(DirectBootItemType.SCHEDULED_SMS, canonicalUuid)
            withScheduleItemLock(DirectBootItemType.SCHEDULED_SMS, canonicalUuid) {
                val lockedEntry = lockedEntriesByKey[itemKey]
                if (lockedEntry?.firedWhileLocked == true || message.scheduledForEpochMillis <= nowEpochMillis) {
                    reconcileDueScheduledMessage(
                        ledgerDao = ledgerDao,
                        radioDispatcher = radioDispatcher,
                        reason = reason,
                        message = message,
                        canonicalUuid = canonicalUuid,
                        itemKey = itemKey,
                        firedWhileLocked = lockedEntry?.firedWhileLocked == true,
                        mutatedKeysDuringPass = mutatedKeysDuringPass,
                        nowEpochMillis = nowEpochMillis,
                    )
                } else if (itemKey !in mutatedKeysDuringPass) {
                    val entry =
                        DirectBootTriggerEntry(
                            scheduleUuid = canonicalUuid,
                            triggerEpochMillis = message.scheduledForEpochMillis,
                            itemType = DirectBootItemType.SCHEDULED_SMS,
                        )
                    activeDirectBootEntries += entry
                    val desiredState =
                        ArmedTriggerState(
                            triggerEpochMillis = message.scheduledForEpochMillis,
                            appliedExact = effectiveExactAllowed,
                            isUnlocked = true,
                        )
                    if (forceFullRearm || armedTriggerStates[itemKey] != desiredState) {
                        armSingleTrigger(
                            entry = entry,
                            exactAllowed = effectiveExactAllowed,
                            isUnlocked = true,
                            nowEpochMillis = nowEpochMillis,
                        )
                    }
                }
            }
        }
    }

    @Suppress("LongParameterList")
    private suspend fun reconcileDueScheduledMessage(
        ledgerDao: ScheduledMessageLedgerDao,
        radioDispatcher: ScheduledSmsRadioDispatcher,
        reason: ReconcileReason,
        message: ScheduledMessageEntity,
        canonicalUuid: String,
        itemKey: String,
        firedWhileLocked: Boolean,
        mutatedKeysDuringPass: MutableSet<String>,
        nowEpochMillis: Long,
    ) {
        armedTriggerStates.remove(itemKey)
        fallbackWorkScheduler.cancelInexactFallbackWork(itemKey)
        if (reason == ReconcileReason.BACKUP_RESTORED && !firedWhileLocked) {
            holdPastDueRestoredMessage(
                ledgerDao = ledgerDao,
                message = message,
                nowEpochMillis = nowEpochMillis,
            )
            mutatedKeysDuringPass.remove(itemKey)
        } else {
            val stillScheduled =
                itemKey !in mutatedKeysDuringPass ||
                    ledgerDao.getWithParts(canonicalUuid)?.message?.state ==
                    ScheduledMessageState.SCHEDULED.name
            if (stillScheduled) {
                val dispatched =
                    radioDispatcher.dispatchDueMessage(
                        scheduleUuid = canonicalUuid,
                        nowEpochMillis = nowEpochMillis,
                    )
                if (dispatched) {
                    mutatedKeysDuringPass.remove(itemKey)
                }
            }
        }
    }

    private suspend fun holdPastDueRestoredMessage(
        ledgerDao: ScheduledMessageLedgerDao,
        message: ScheduledMessageEntity,
        nowEpochMillis: Long,
    ) {
        val bundle = ledgerDao.getWithParts(message.scheduleUuid)
        val queuedParts =
            bundle
                ?.orderedParts
                ?.filter {
                    it.state == ScheduledMessagePartState.QUEUED.name
                }.orEmpty()
        if (queuedParts.isNotEmpty()) {
            ledgerDao.upsertParts(
                queuedParts.map { part ->
                    part.copy(
                        state = ScheduledMessagePartState.FAILED.name,
                        completedAtEpochMillis = nowEpochMillis,
                        radioResultCode = null,
                        failureReason = ScheduledSmsRadioDispatcher.FAILURE_REASON_RESTORED_PAST_DUE,
                        updatedAtEpochMillis = nowEpochMillis,
                    )
                },
            )
        } else if (bundle != null && bundle.orderedParts.isEmpty()) {
            ledgerDao.upsertParts(
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = message.scheduleUuid,
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = message.bodyText.length,
                        state = ScheduledMessagePartState.FAILED.name,
                        requestCode = 0,
                        attemptCount = 0,
                        dispatchedAtEpochMillis = null,
                        completedAtEpochMillis = nowEpochMillis,
                        radioResultCode = null,
                        failureReason = ScheduledSmsRadioDispatcher.FAILURE_REASON_RESTORED_PAST_DUE,
                        createdAtEpochMillis = message.createdAtEpochMillis,
                        updatedAtEpochMillis = nowEpochMillis,
                    ),
                ),
            )
        }
        ledgerDao.updateMessageState(
            scheduleUuid = message.scheduleUuid,
            state = ScheduledMessageState.NEEDS_ATTENTION.name,
            updatedAtEpochMillis = nowEpochMillis,
        )
    }

    private suspend fun cancelOrphanedDirectBootEntries(
        currentEntries: List<DirectBootTriggerEntry>,
        desiredKeys: Set<String>,
        mutatedKeysDuringPass: Set<String>,
    ) {
        if (currentEntries.isEmpty()) return
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        for (entry in currentEntries) {
            val key = scheduleItemKey(entry.itemType, entry.scheduleUuid)
            if (key in desiredKeys || key in mutatedKeysDuringPass) continue
            val canonicalUuid =
                runCatching {
                    UUID.fromString(entry.scheduleUuid).toString().lowercase()
                }.getOrNull() ?: continue
            withScheduleItemLock(entry.itemType, canonicalUuid) {
                if (key in mutatedKeysDuringPass) return@withScheduleItemLock
                val pendingIntent =
                    AlarmTriggerIntentFactory.createAlarmPendingIntent(
                        context = context,
                        itemType = entry.itemType,
                        scheduleUuid = canonicalUuid,
                    )
                runCatching { alarmManager?.cancel(pendingIntent) }
                runCatching { pendingIntent.cancel() }
                fallbackWorkScheduler.cancelInexactFallbackWork(key)
                armedTriggerStates.remove(key)
            }
        }
    }

    /**
     * Distinguishes device reboots / unlock recovery (or stale timed-out sends) from normal
     * same-session background process restarts:
     * - On [ReconcileReason.BOOT_COMPLETED], [ReconcileReason.USER_UNLOCKED], or if
     *   `DISPATCHED_TO_RADIO` exceeded [RADIO_CALLBACK_GRACE_WINDOW_MILLIS], marks stuck parts
     *   `FAILED`, transitions the parent schedule to `NEEDS_ATTENTION`, marks any linked
     *   `Telephony.Sms` outbox row failed, and posts a failure alert so the user can retry failed
     *   segments without silent duplicate sends.
     * - Within [RADIO_CALLBACK_GRACE_WINDOW_MILLIS] on normal process restart, preserves
     *   `DISPATCHED_TO_RADIO` so `SmsManager` `PendingIntent` delivery updates completed segments
     *   to `SENT` instead of flagging `NEEDS_ATTENTION`.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun reconcileInFlightRadioMessages(
        ledgerDao: ScheduledMessageLedgerDao,
        reason: ReconcileReason,
        nowEpochMillis: Long,
    ) {
        val isRebootOrUnlockRecovery =
            reason == ReconcileReason.BOOT_COMPLETED || reason == ReconcileReason.USER_UNLOCKED
        val inFlightMessages = ledgerDao.getInFlightSendingMessagesWithParts()
        if (inFlightMessages.isEmpty()) return
        val vaultSnapshot =
            try {
                vaultMembershipResolverProvider?.get()?.loadSnapshot()
                    ?: VaultMembershipResolver.buildSnapshot(
                        vaultedThreads = ledgerDao.getAllVaultedThreads(),
                        preRegisteredAddresses = emptyList(),
                    )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Fail closed on database or JSON decode errors so public failure notifications
                // are suppressed when Vault membership cannot be verified.
                null
            }
        for (bundle in inFlightMessages) {
            val inFlightParts =
                bundle.orderedParts.filter {
                    it.state == ScheduledMessagePartState.DISPATCHED_TO_RADIO.name
                }
            if (inFlightParts.isEmpty()) continue
            val isStale =
                inFlightParts.any { part ->
                    val dispatchedAt = part.dispatchedAtEpochMillis ?: bundle.message.updatedAtEpochMillis
                    (nowEpochMillis - dispatchedAt) >= RADIO_CALLBACK_GRACE_WINDOW_MILLIS
                }
            if (isRebootOrUnlockRecovery || isStale) {
                val isVaultedConversation =
                    vaultSnapshot == null ||
                        ScheduledMessageVaultMatcher.isVaulted(
                            message = bundle.message,
                            snapshot = vaultSnapshot,
                        )
                reconcileInterruptedInFlightBundle(
                    ledgerDao = ledgerDao,
                    bundle = bundle,
                    inFlightParts = inFlightParts,
                    isRebootOrUnlockRecovery = isRebootOrUnlockRecovery,
                    isVaultedConversation = isVaultedConversation,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        }
    }

    @Suppress("LongParameterList")
    private suspend fun reconcileInterruptedInFlightBundle(
        ledgerDao: ScheduledMessageLedgerDao,
        bundle: com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts,
        inFlightParts: List<com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity>,
        isRebootOrUnlockRecovery: Boolean,
        isVaultedConversation: Boolean,
        nowEpochMillis: Long,
    ) {
        val failureReason =
            if (isRebootOrUnlockRecovery) {
                "Interrupted by reboot before carrier confirmation"
            } else {
                "Carrier confirmation timed out"
            }
        for (part in inFlightParts) {
            ledgerDao.updatePartRadioOutcome(
                scheduleUuid = bundle.message.scheduleUuid,
                partIndex = part.partIndex,
                state = ScheduledMessagePartState.FAILED.name,
                completedAtEpochMillis = nowEpochMillis,
                radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                failureReason = failureReason,
            )
        }
        ledgerDao.updateMessageState(
            scheduleUuid = bundle.message.scheduleUuid,
            state = ScheduledMessageState.NEEDS_ATTENTION.name,
            updatedAtEpochMillis = nowEpochMillis,
        )
        if (!isVaultedConversation) {
            bundle.message.providerMessageUri?.let { rawUri ->
                runCatching {
                    radioDispatcherProvider.get().markOutboxRowFailedIfAuthorized(rawUri.toUri())
                }
            }
            bundle.message.providerMmsId?.takeIf { it > 0L }?.let { mmsId ->
                runCatching {
                    radioDispatcherProvider.get().markMmsOutboxRowFailedIfAuthorized(mmsId)
                }
            }
        }
        val totalParts = bundle.orderedParts.size.coerceAtLeast(1)
        val failedCount =
            bundle.orderedParts
                .count { part ->
                    part.state == ScheduledMessagePartState.FAILED.name ||
                        part.state == ScheduledMessagePartState.DISPATCHED_TO_RADIO.name
                }.coerceAtLeast(inFlightParts.size)
        notificationHelper.postScheduledSmsOutcomeAlert(
            scheduleUuid = bundle.message.scheduleUuid,
            succeeded = false,
            summaryText =
                context.getString(
                    R.string.telephony_scheduled_sms_interrupted_summary,
                    failedCount,
                    totalParts,
                ),
            isVaultedConversation = isVaultedConversation,
        )
    }

    private sealed interface ReminderTriggerOutcome {
        data object Fired : ReminderTriggerOutcome

        data class NotDueYet(
            val effectiveTriggerEpochMillis: Long,
        ) : ReminderTriggerOutcome

        data object Ineligible : ReminderTriggerOutcome
    }

    private suspend fun fireAndHydrateUnlockedReminder(
        scheduleId: String,
        firedInDirectBoot: Boolean,
        nowEpochMillis: Long,
    ): ReminderTriggerOutcome {
        val reminderDao = reminderDaoProvider.get()
        val schedule = reminderDao.getScheduleById(scheduleId)
        if (schedule == null) {
            notificationHelper.cancelReminderNotifications(listOf(scheduleId))
            return ReminderTriggerOutcome.Ineligible
        }
        val bundle = reminderDao.getReminderWithSchedules(schedule.reminderId)
        val reminder = bundle?.reminder
        if (reminder == null || reminder.status != ReminderStatus.ACTIVE.name) {
            notificationHelper.cancelReminderNotifications(listOf(schedule.scheduleId))
            return ReminderTriggerOutcome.Ineligible
        }
        if (schedule.firedAtEpochMillis != null) {
            return ReminderTriggerOutcome.Ineligible
        }
        val effectiveTrigger = schedule.snoozedUntilMillis ?: schedule.triggerEpochMillis
        if (!firedInDirectBoot && effectiveTrigger > nowEpochMillis) {
            return ReminderTriggerOutcome.NotDueYet(effectiveTriggerEpochMillis = effectiveTrigger)
        }
        if (isConversationReminderIneligibleAtFireTime(reminder = reminder, nowEpochMillis = nowEpochMillis)) {
            dismissIneligibleReminder(
                reminderDao = reminderDao,
                reminder = reminder,
                schedules = bundle.schedules.ifEmpty { listOf(schedule) },
                nowEpochMillis = nowEpochMillis,
            )
            return ReminderTriggerOutcome.Ineligible
        }
        val reminderType =
            runCatching { ReminderType.valueOf(reminder.reminderType) }
                .getOrDefault(ReminderType.CUSTOM)

        reminderDao.markScheduleFired(
            scheduleId = schedule.scheduleId,
            firedAtEpochMillis = nowEpochMillis,
            firedInDirectBoot = firedInDirectBoot,
            updatedAtEpochMillis = nowEpochMillis,
        )

        val snoozeDurationMillis = resolveConfiguredReminderSnoozeDurationMillis()
        notificationHelper.postHydratedReminderAlert(
            scheduleId = schedule.scheduleId,
            reminderType = reminderType,
            title = reminder.title,
            subtitle = formatReminderSubtitle(reminder = reminder, firedInDirectBoot = firedInDirectBoot),
            reminderId = reminder.reminderId,
            snoozeDurationMillis = snoozeDurationMillis,
            conversationThreadId = reminder.sourceThreadId,
            conversationSender = reminder.conversationSender,
        )
        return ReminderTriggerOutcome.Fired
    }

    private suspend fun resolveConfiguredReminderSnoozeDurationMillis(): Long {
        val persistedRaw =
            appMetadataDaoProvider?.let { provider ->
                runCatching {
                    provider
                        .get()
                        .getByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_SNOOZE_DURATION)
                        ?.metadataValue
                }.onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
            }
        return if (persistedRaw.isNullOrBlank()) {
            NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS
        } else {
            NotificationShadeSnoozeDuration.fromStorageValue(persistedRaw).durationMillis
        }
    }

    private fun formatReminderSubtitle(
        reminder: ReminderEntity,
        firedInDirectBoot: Boolean,
    ): String {
        val trimmedProvider = reminder.providerName?.trim()?.takeIf { it.isNotEmpty() }
        val subtitleParts =
            buildList {
                if (trimmedProvider != null && !reminder.title.contains(trimmedProvider, ignoreCase = true)) {
                    add(trimmedProvider)
                }
                reminder.referenceCode?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    add(context.getString(R.string.telephony_reminder_subtitle_reference, it))
                }
                if (firedInDirectBoot) {
                    add(context.getString(R.string.telephony_reminder_subtitle_delivered_after_unlock))
                }
            }
        val hasConversationTarget =
            (reminder.sourceThreadId?.takeIf { it > 0L } != null) ||
                !reminder.conversationSender.isNullOrBlank()
        return if (subtitleParts.isEmpty()) {
            if (hasConversationTarget) {
                context.getString(R.string.telephony_reminder_subtitle_tap_open_conversation)
            } else {
                context.getString(R.string.telephony_reminder_subtitle_tap_open_reminder)
            }
        } else {
            subtitleParts.joinToString(" · ")
        }
    }

    private suspend fun dismissIneligibleReminder(
        reminderDao: ReminderScheduleDao,
        reminder: ReminderEntity,
        schedules: List<ReminderScheduleEntity>,
        nowEpochMillis: Long,
    ) {
        cancelReminderScheduleAlarms(reminder.reminderType, schedules)
        val itemType =
            runCatching { ReminderType.valueOf(reminder.reminderType) }
                .getOrDefault(ReminderType.CUSTOM)
                .toDirectBootItemType()
        val scheduleIds = schedules.map { it.scheduleId.lowercase() }
        notificationHelper.cancelReminderNotifications(scheduleIds)
        _armedDirectBootCount.value =
            directBootIndexStore.removeEntries(
                keys = scheduleIds.map { itemType to it },
                nowEpochMillis = nowEpochMillis,
            )
        reminderDao.updateReminderStatus(
            reminderId = reminder.reminderId,
            status = ReminderStatus.DISMISSED.name,
            updatedAtEpochMillis = nowEpochMillis,
        )
    }

    @Suppress("ReturnCount")
    private suspend fun isConversationReminderIneligibleAtFireTime(
        reminder: ReminderEntity,
        nowEpochMillis: Long,
    ): Boolean {
        val threadId = reminder.sourceThreadId?.takeIf { it > 0L }
        val normalizedSender = reminder.normalizedSenderKey?.trim()?.takeIf { it.isNotEmpty() }
        val rawSender = reminder.conversationSender?.trim()?.takeIf { it.isNotEmpty() }
        if (threadId == null && normalizedSender == null && rawSender == null) {
            return false
        }
        val senderForLookup = rawSender ?: normalizedSender

        if (
            vaultMembershipResolverProvider?.get()?.isThreadOrAddressVaulted(
                threadId = threadId,
                address = senderForLookup,
                failClosed = true,
            ) == true
        ) {
            return true
        }
        if (isSenderBlocked(senderAddress = senderForLookup, normalizedSenderKey = normalizedSender)) {
            return true
        }
        if (isConversationMutedAtFireTime(threadId, senderForLookup, nowEpochMillis)) {
            return true
        }
        return isConversationDeletedOrRead(threadId, rawSender, normalizedSender)
    }

    private suspend fun isConversationMutedAtFireTime(
        threadId: Long?,
        senderForLookup: String?,
        nowEpochMillis: Long,
    ): Boolean {
        val candidateKeys =
            SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
                threadId = threadId ?: -1L,
                senderAddress = senderForLookup.orEmpty(),
                includeSenderKeysWithThreadId = true,
                includeLowercaseRawSender = true,
            )
        if (candidateKeys.isEmpty()) return false
        val triageDao = threadTriageStateDaoProvider?.get()
        if (triageDao != null && triageDao.getByThreadKeys(candidateKeys).any { it.isMuted }) {
            return true
        }
        val prefDao = conversationNotificationPreferenceDaoProvider?.get() ?: return false
        val preference =
            PerThreadNotificationChannelManager.resolvePreferenceForConversation(
                dao = prefDao,
                threadId = threadId,
                sender = senderForLookup,
            )
        return preference?.isEffectivelyMutedAt(nowEpochMillis) == true
    }

    private suspend fun isConversationDeletedOrRead(
        threadId: Long?,
        rawSender: String?,
        normalizedSender: String?,
    ): Boolean {
        val summaryDao = inboxThreadSummaryDaoProvider?.get() ?: return false
        val status =
            (threadId?.let { summaryDao.findUnreadStatusByThreadId(it) })
                ?: (rawSender?.let { summaryDao.findUnreadStatusBySenderAddress(it) })
                ?: (normalizedSender?.let { summaryDao.findUnreadStatusBySenderAddress(it) })
                ?: return true
        return status.unreadCount <= 0 && status.latestMessageIsRead
    }

    private fun shouldForceFullRearm(reason: ReconcileReason): Boolean = reason != ReconcileReason.FOREGROUND_RESUME

    private fun resolveEffectiveExactAllowed(exactAllowed: Boolean): Boolean {
        if (!exactAllowed) return false
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        return AlarmManagerCompat.canScheduleExactAlarms(alarmManager)
    }

    private fun armSingleTrigger(
        entry: DirectBootTriggerEntry,
        exactAllowed: Boolean,
        isUnlocked: Boolean,
        nowEpochMillis: Long,
    ) {
        val appliedExact = armAlarmManagerOnly(entry, exactAllowed)
        val effectiveAppliedExact = appliedExact ?: false
        if (isUnlocked) {
            val workKey = "${entry.itemType.name}:${entry.scheduleUuid.lowercase()}"
            if (effectiveAppliedExact) {
                fallbackWorkScheduler.cancelInexactFallbackWork(workKey)
            } else {
                val delayMillis = (entry.triggerEpochMillis - nowEpochMillis).coerceAtLeast(0L)
                fallbackWorkScheduler.scheduleInexactFallbackWork(workKey, delayMillis)
            }
        }
        if (appliedExact != null) {
            val itemKey = scheduleItemKey(entry.itemType, entry.scheduleUuid)
            armedTriggerStates[itemKey] =
                ArmedTriggerState(
                    triggerEpochMillis = entry.triggerEpochMillis,
                    appliedExact = appliedExact,
                    isUnlocked = isUnlocked,
                )
        }
    }

    /**
     * Arms [AlarmManager] with `setExactAndAllowWhileIdle` when exact alarms are permitted,
     * falling back automatically to `setAndAllowWhileIdle` on denial or [SecurityException].
     *
     * @return `true` if an exact alarm was set, `false` if inexact fallback was used, or `null` if
     *   [AlarmManager] was unavailable.
     */
    private fun armAlarmManagerOnly(
        entry: DirectBootTriggerEntry,
        canUseExact: Boolean,
    ): Boolean? {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return null
        val pendingIntent =
            AlarmTriggerIntentFactory.createAlarmPendingIntent(
                context = context,
                itemType = entry.itemType,
                scheduleUuid = entry.scheduleUuid,
            )

        if (canUseExact) {
            try {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    entry.triggerEpochMillis,
                    pendingIntent,
                )
                return true
            } catch (_: SecurityException) {
                // Android revoked SCHEDULE_EXACT_ALARM concurrently; fall through to inexact alarm
            }
        }

        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            entry.triggerEpochMillis,
            pendingIntent,
        )
        return false
    }

    companion object {
        const val RADIO_CALLBACK_GRACE_WINDOW_MILLIS = 5 * 60 * 1_000L
        private const val SUPPRESSION_QUERY_CHUNK_SIZE = 500
        private val DIRECT_BOOT_ENTRY_COMPARATOR: Comparator<DirectBootTriggerEntry> =
            compareBy(
                { it.triggerEpochMillis },
                { it.itemType.name },
                { it.scheduleUuid.lowercase() },
            )
    }
}
