package com.mysmsapp.privatesms.core.telephony.notifications

import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.telephony.SubscriptionManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.common.ClipboardClearScheduler
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationShadeMuteDuration
import com.mysmsapp.privatesms.core.notifications.NotificationShadeSnoozeDuration
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.isFinanceLocked
import com.mysmsapp.privatesms.core.notifications.isWholeAppLocked
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.AndroidContactsResolver
import com.mysmsapp.privatesms.core.telephony.AndroidTelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.OutboundSmsSignatureApplier
import com.mysmsapp.privatesms.core.telephony.R
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistSyncCoordinator
import com.mysmsapp.privatesms.core.telephony.TelephonyReceiverFallbackFactory
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadReadTarget
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.autoreply.AndroidAwayModeStatusNotifier
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeExpirationScheduler
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreferencesStore
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeStatusNotifier
import com.mysmsapp.privatesms.core.telephony.autoreply.WorkManagerAwayModeExpirationScheduler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.VaultSmsUriContract
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
@Suppress("TooManyFunctions")
interface NotificationActionEntryPoint {
    fun outboundSmsCustodyHandler(): OutboundSmsCustodyHandler

    fun telephonyThreadRepository(): TelephonyThreadRepository

    fun smsNotificationDispatcher(): SmsNotificationDispatcher

    fun vaultAuthSessionManager(): VaultAuthSessionManager

    fun financeAuthSessionManager(): FinanceAuthSessionManager

    fun contactsResolver(): ContactsResolver

    fun vaultTrashDao(): VaultTrashDao

    fun vaultTrashStateMachine(): VaultTrashStateMachine

    fun telephonySyncReconciler(): TelephonySyncReconciler

    fun blockRuleDao(): BlockRuleDao

    fun directBootScheduleCoordinator(): DirectBootScheduleCoordinator

    fun scheduledSmsRadioDispatcher(): ScheduledSmsRadioDispatcher

    fun backgroundInboxSorter(): BackgroundInboxSorter

    fun preferenceReader(): TelephonyMetadataPreferenceReader

    fun activeSimProvider(): ActiveSimProvider

    fun awayModePreferencesStore(): AwayModePreferencesStore

    fun awayModeStatusNotifier(): AwayModeStatusNotifier

    fun awayModeExpirationScheduler(): AwayModeExpirationScheduler

    fun appMetadataDao(): AppMetadataDao

    fun threadTriageStateDao(): ThreadTriageStateDao

    fun conversationNotificationPreferenceDao(): ConversationNotificationPreferenceDao

    fun systemBlocklistSyncCoordinator(): SystemBlocklistSyncCoordinator
}

private data class ResolvedNotificationActionDependencies(
    val outboundSmsHandler: OutboundSmsCustodyHandler,
    val threadRepository: TelephonyThreadRepository,
    val notificationDispatcher: SmsNotificationDispatcher,
    val vaultAuthSessionManager: VaultAuthSessionManager,
    val contactsResolver: ContactsResolver,
    val vaultTrashDao: VaultTrashDao? = null,
    val vaultTrashStateMachine: VaultTrashStateMachine? = null,
    val telephonySyncReconciler: TelephonySyncReconciler? = null,
    val blockRuleDao: BlockRuleDao? = null,
    val directBootScheduleCoordinator: DirectBootScheduleCoordinator? = null,
    val scheduledSmsRadioDispatcher: ScheduledSmsRadioDispatcher? = null,
    val backgroundInboxSorter: BackgroundInboxSorter? = null,
    val preferenceReader: TelephonyMetadataPreferenceReader? = null,
    val activeSimProvider: ActiveSimProvider? = null,
    val awayModePreferencesStore: AwayModePreferencesStore? = null,
    val awayModeStatusNotifier: AwayModeStatusNotifier? = null,
    val awayModeExpirationScheduler: AwayModeExpirationScheduler? = null,
    val appMetadataDao: AppMetadataDao? = null,
    val threadTriageStateDao: ThreadTriageStateDao? = null,
    val conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao? = null,
    val systemBlocklistSyncCoordinator: SystemBlocklistSyncCoordinator? = null,
)

private object NotificationActionDependencyResolver {
    fun resolveNotificationDispatcher(context: Context): SmsNotificationDispatcher {
        val appContext = context.applicationContext ?: context
        if (appContext is GeneratedComponentManagerHolder) {
            val ep =
                EntryPointAccessors.fromApplication(
                    appContext,
                    NotificationActionEntryPoint::class.java,
                )
            return ep.smsNotificationDispatcher()
        }
        return TelephonyReceiverFallbackFactory.create(appContext).notificationDispatcher
    }

    fun resolveAuthSessionManager(context: Context): VaultAuthSessionManager {
        val appContext = context.applicationContext ?: context
        if (appContext is GeneratedComponentManagerHolder) {
            val ep =
                EntryPointAccessors.fromApplication(
                    appContext,
                    NotificationActionEntryPoint::class.java,
                )
            return ep.vaultAuthSessionManager()
        }
        return TelephonyReceiverFallbackFactory.createVaultAuthSessionManager(appContext)
    }

    fun resolveFinanceAuthSessionManager(context: Context): FinanceAuthSessionManager {
        val appContext = context.applicationContext ?: context
        if (appContext is GeneratedComponentManagerHolder) {
            val ep =
                EntryPointAccessors.fromApplication(
                    appContext,
                    NotificationActionEntryPoint::class.java,
                )
            return ep.financeAuthSessionManager()
        }
        return TelephonyReceiverFallbackFactory.createFinanceAuthSessionManager(appContext)
    }

    fun resolvePreferenceReader(context: Context): TelephonyMetadataPreferenceReader {
        val appContext = context.applicationContext ?: context
        if (appContext is GeneratedComponentManagerHolder) {
            val ep =
                EntryPointAccessors.fromApplication(
                    appContext,
                    NotificationActionEntryPoint::class.java,
                )
            return ep.preferenceReader()
        }
        return TelephonyMetadataPreferenceReader.defaultDisabled()
    }

    fun resolve(
        context: Context,
        fallbackVaultTrashDao: VaultTrashDao? = null,
        isUserUnlocked: () -> Boolean = {
            val userManager = context.getSystemService(UserManager::class.java)
            userManager?.isUserUnlocked ?: true
        },
    ): ResolvedNotificationActionDependencies {
        val appContext = context.applicationContext ?: context
        if (appContext is GeneratedComponentManagerHolder) {
            return resolveFromHilt(appContext)
        }
        val fallback = TelephonyReceiverFallbackFactory.create(appContext)
        val contactsResolver = AndroidContactsResolver(appContext)
        return ResolvedNotificationActionDependencies(
            outboundSmsHandler =
                OutboundSmsCustodyHandler(
                    context = appContext,
                    smsTransportGateway = fallback.smsTransportGateway,
                    notificationDispatcher = fallback.notificationDispatcher,
                    backgroundInboxSorter = fallback.backgroundInboxSorter,
                    contactsResolver = contactsResolver,
                    activeSimProvider = fallback.activeSimProvider,
                ),
            threadRepository =
                AndroidTelephonyThreadRepository(
                    context = appContext,
                    accessGuard = fallback.accessGuard,
                    backgroundInboxSorter = fallback.backgroundInboxSorter,
                    vaultTrashDaoProvider = fallbackVaultTrashDao?.let { dao -> { dao } },
                    isUserUnlocked = isUserUnlocked,
                ),
            notificationDispatcher = fallback.notificationDispatcher,
            vaultAuthSessionManager = fallback.vaultAuthSessionManager,
            contactsResolver = contactsResolver,
            vaultTrashDao = fallbackVaultTrashDao,
            backgroundInboxSorter = fallback.backgroundInboxSorter,
            activeSimProvider = fallback.activeSimProvider,
        )
    }

    private fun resolveFromHilt(appContext: Context): ResolvedNotificationActionDependencies {
        val ep =
            EntryPointAccessors.fromApplication(
                appContext,
                NotificationActionEntryPoint::class.java,
            )
        return ResolvedNotificationActionDependencies(
            outboundSmsHandler = ep.outboundSmsCustodyHandler(),
            threadRepository = ep.telephonyThreadRepository(),
            notificationDispatcher = ep.smsNotificationDispatcher(),
            vaultAuthSessionManager = ep.vaultAuthSessionManager(),
            contactsResolver = ep.contactsResolver(),
            vaultTrashDao = ep.vaultTrashDao(),
            vaultTrashStateMachine = ep.vaultTrashStateMachine(),
            telephonySyncReconciler = ep.telephonySyncReconciler(),
            blockRuleDao = ep.blockRuleDao(),
            directBootScheduleCoordinator = ep.directBootScheduleCoordinator(),
            scheduledSmsRadioDispatcher = ep.scheduledSmsRadioDispatcher(),
            backgroundInboxSorter = ep.backgroundInboxSorter(),
            preferenceReader = ep.preferenceReader(),
            activeSimProvider = ep.activeSimProvider(),
            awayModePreferencesStore = ep.awayModePreferencesStore(),
            awayModeStatusNotifier = ep.awayModeStatusNotifier(),
            awayModeExpirationScheduler = ep.awayModeExpirationScheduler(),
            appMetadataDao = ep.appMetadataDao(),
            threadTriageStateDao = ep.threadTriageStateDao(),
            conversationNotificationPreferenceDao = ep.conversationNotificationPreferenceDao(),
            systemBlocklistSyncCoordinator = ep.systemBlocklistSyncCoordinator(),
        )
    }
}

/**
 * Non-exported notification quick-action receiver handling inline Reply (`RemoteInput`),
 * Mark as read, Copy OTP, Copy & Delete OTP, Block sender, Reminder Snooze / Mark done,
 * and Scheduled SMS Retry broadcasts via `goAsync()`.
 */
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
class NotificationActionReceiver(
    private val outboundSmsHandlerOverride: OutboundSmsCustodyHandler? = null,
    private val threadRepositoryOverride: TelephonyThreadRepository? = null,
    private val notificationDispatcherOverride: SmsNotificationDispatcher? = null,
    private val vaultAuthSessionManagerOverride: VaultAuthSessionManager? = null,
    private val asyncDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val contactsResolverOverride: ContactsResolver? = null,
    private val vaultTrashDaoOverride: VaultTrashDao? = null,
    private val vaultTrashStateMachineOverride: VaultTrashStateMachine? = null,
    private val telephonySyncReconcilerOverride: TelephonySyncReconciler? = null,
    private val blockRuleDaoOverride: BlockRuleDao? = null,
    private val directBootScheduleCoordinatorOverride: DirectBootScheduleCoordinator? = null,
    private val scheduledSmsRadioDispatcherOverride: ScheduledSmsRadioDispatcher? = null,
    private val backgroundInboxSorterOverride: BackgroundInboxSorter? = null,
    private val userUnlockedOverride: (() -> Boolean)? = null,
    private val clipboardClearSchedulerOverride: ClipboardClearScheduler? = null,
    private val preferenceReaderOverride: TelephonyMetadataPreferenceReader? = null,
    private val activeSimProviderOverride: ActiveSimProvider? = null,
    private val awayModePreferencesStoreOverride: AwayModePreferencesStore? = null,
    private val awayModeStatusNotifierOverride: AwayModeStatusNotifier? = null,
    private val awayModeExpirationSchedulerOverride: AwayModeExpirationScheduler? = null,
    private val appMetadataDaoOverride: AppMetadataDao? = null,
    private val threadTriageStateDaoOverride: ThreadTriageStateDao? = null,
    private val conversationNotificationPreferenceDaoOverride: ConversationNotificationPreferenceDao? = null,
    private val clockMillisOverride: (() -> Long)? = null,
    private val systemBlocklistSyncCoordinatorOverride: SystemBlocklistSyncCoordinator? = null,
    private val financeAuthSessionManagerOverride: FinanceAuthSessionManager? = null,
) : BroadcastReceiver() {
    constructor() : this(
        outboundSmsHandlerOverride = null,
        threadRepositoryOverride = null,
        notificationDispatcherOverride = null,
        vaultAuthSessionManagerOverride = null,
        asyncDispatcher = Dispatchers.IO,
    )

    private val receiverScope = CoroutineScope(SupervisorJob() + asyncDispatcher)

    @Volatile
    internal var lastAsyncJob: Job? = null
        private set

    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        val action = intent?.action ?: return
        if (!dispatchConversationAction(action, context, intent)) {
            dispatchReminderOrSystemAction(action, context, intent)
        }
    }

    private fun dispatchConversationAction(
        action: String,
        context: Context,
        intent: Intent,
    ): Boolean {
        when (action) {
            NotificationActionContract.ACTION_REPLY -> handleReply(context, intent)
            NotificationActionContract.ACTION_MARK_AS_READ -> handleMarkAsRead(context, intent)
            NotificationActionContract.ACTION_MARK_ALL_AS_READ -> handleMarkAllAsRead(context, intent)
            NotificationActionContract.ACTION_COPY_OTP -> handleCopyOtp(context, intent)
            NotificationActionContract.ACTION_COPY_AND_DELETE_OTP -> handleCopyAndDeleteOtp(context, intent)
            ACTION_DELETE_MESSAGE -> handleDeleteMessage(context, intent)
            NotificationActionContract.ACTION_DISMISS_NOTIFICATION -> handleDismissNotification(context, intent)
            NotificationActionContract.ACTION_BLOCK_SENDER -> handleBlockSender(context, intent)
            NotificationActionContract.ACTION_MUTE_CONVERSATION -> handleMuteConversation(context, intent)
            NotificationActionContract.ACTION_SNOOZE_CONVERSATION -> handleSnoozeConversation(context, intent)
            NotificationActionContract.ACTION_ARCHIVE_CONVERSATION -> handleArchiveConversation(context, intent)
            NotificationActionContract.ACTION_RETRY_FAILED_SMS -> handleRetryFailedSms(context, intent)
            else -> return false
        }
        return true
    }

    private fun dispatchReminderOrSystemAction(
        action: String,
        context: Context,
        intent: Intent,
    ) {
        when (action) {
            NotificationActionContract.ACTION_SNOOZE_REMINDER -> handleSnoozeReminder(context, intent)
            NotificationActionContract.ACTION_MARK_REMINDER_DONE,
            NotificationActionContract.ACTION_MARK_BILL_PAID,
            -> handleMarkReminderDone(context, intent)
            NotificationActionContract.ACTION_PAY_BILL -> handlePayBill(context, intent)
            NotificationActionContract.ACTION_RETRY_SCHEDULED_SMS -> handleRetryScheduledSms(context, intent)
            NotificationActionContract.ACTION_CONFIRM_SCHEDULED_SMS -> handleConfirmScheduledSms(context, intent)
            NotificationActionContract.ACTION_SNOOZE_SCHEDULED_SMS -> handleSnoozeScheduledSms(context, intent)
            NotificationActionContract.ACTION_CANCEL_SCHEDULED_SMS -> handleCancelScheduledSms(context, intent)
            AwayModeStatusNotifier.ACTION_TURN_OFF_AWAY_MODE -> handleTurnOffAwayMode(context, intent)
        }
    }

    private fun isUserUnlocked(context: Context): Boolean {
        userUnlockedOverride?.let { return it() }
        val userManager = context.getSystemService(UserManager::class.java)
        return userManager?.isUserUnlocked ?: true
    }

    private suspend fun isAppLockedAfterHydration(context: Context): Boolean {
        val authSessionManager =
            vaultAuthSessionManagerOverride
                ?: NotificationActionDependencyResolver.resolveAuthSessionManager(context)
        authSessionManager.awaitHydration()
        return authSessionManager.isWholeAppLocked()
    }

    private suspend fun isFinanceLockedAfterHydration(context: Context): Boolean {
        val authSessionManager =
            financeAuthSessionManagerOverride
                ?: NotificationActionDependencyResolver.resolveFinanceAuthSessionManager(context)
        authSessionManager.awaitHydration()
        return authSessionManager.isFinanceLocked()
    }

    private suspend fun isBlockedByFinanceLockForReminder(
        context: Context,
        intent: Intent,
        reminderId: String,
        coordinator: DirectBootScheduleCoordinator?,
        alwaysRequireFinanceUnlocked: Boolean = false,
    ): Boolean {
        if (!isFinanceLockedAfterHydration(context)) return false
        if (alwaysRequireFinanceUnlocked) return true
        val declaredType = intent.getStringExtra(NotificationActionContract.EXTRA_REMINDER_TYPE)?.trim()
        if (declaredType.equals(ReminderType.BILL.name, ignoreCase = true)) {
            return true
        }
        if (reminderId.isEmpty() || coordinator == null) return false
        return runCatching { coordinator.isBillReminder(reminderId) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(true)
    }

    private fun hasAllReplyOverrides(): Boolean =
        outboundSmsHandlerOverride != null &&
            notificationDispatcherOverride != null &&
            contactsResolverOverride != null &&
            appMetadataDaoOverride != null

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    private fun handleReply(
        context: Context,
        intent: Intent,
    ) {
        val replyText =
            RemoteInput
                .getResultsFromIntent(intent)
                ?.getCharSequence(NotificationActionContract.KEY_TEXT_REPLY)
                ?.toString()
                ?.trim()
                .orEmpty()
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        val threadId = intent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
        val isGroupThreadExtra = intent.getBooleanExtra(EXTRA_IS_GROUP_THREAD, false)
        val subId =
            intent.getIntExtra(
                NotificationActionContract.EXTRA_SUB_ID,
                SubscriptionManager.INVALID_SUBSCRIPTION_ID,
            )

        launchUnlockedAsync(context) {
            if (isGroupThreadExtra || replyText.isEmpty() || sender.isEmpty()) {
                if (notificationId > 0) {
                    val dispatcher =
                        notificationDispatcherOverride
                            ?: NotificationActionDependencyResolver.resolve(context).notificationDispatcher
                    dispatcher.cancelThreadNotification(notificationId)
                }
                return@launchUnlockedAsync
            }
            val resolved =
                if (hasAllReplyOverrides()) {
                    null
                } else {
                    NotificationActionDependencyResolver.resolve(context)
                }
            val outboundHandler = outboundSmsHandlerOverride ?: resolved!!.outboundSmsHandler
            val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
            val contactsResolver = contactsResolverOverride ?: resolved!!.contactsResolver
            val threadRepo = threadRepositoryOverride ?: resolved?.threadRepository
            val activeSimProvider = activeSimProviderOverride ?: resolved?.activeSimProvider
            val metadataDao = appMetadataDaoOverride ?: resolved?.appMetadataDao
            if (threadId > 0L && threadRepo != null && isGroupMmsThread(threadRepo, threadId, activeSimProvider)) {
                if (notificationId > 0) {
                    dispatcher.cancelThreadNotification(notificationId)
                }
                return@launchUnlockedAsync
            }
            val effectiveThreadId =
                OutboundSmsSignatureApplier.resolveEffectiveThreadId(
                    recipient = sender,
                    threadRepo = threadRepo,
                    intentThreadId = threadId,
                )
            val effectiveReplyBody =
                OutboundSmsSignatureApplier.applyConfiguredSignature(
                    body = replyText,
                    recipient = sender,
                    threadId = effectiveThreadId,
                    requestedSubId = subId,
                    activeSimProvider = activeSimProvider,
                    metadataDao = metadataDao,
                )
            val result =
                outboundHandler.sendAndPersistSmsSuspend(
                    recipients = listOf(sender),
                    body = effectiveReplyBody,
                    subId = subId,
                    threadId = effectiveThreadId,
                )
            val isVaultRouted =
                when (result) {
                    is OutboundSmsResult.Sent -> result.messageUris.any(VaultSmsUriContract::isVaultSmsUri)
                    is OutboundSmsResult.Failed -> result.failedUris.any(VaultSmsUriContract::isVaultSmsUri)
                }
            if (isVaultRouted) {
                if (notificationId > 0) {
                    dispatcher.cancelThreadNotification(notificationId)
                }
                return@launchUnlockedAsync
            }
            val senderDisplayName =
                runCatching {
                    contactsResolver
                        .lookupByPhoneNumber(sender)
                        ?.displayName
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                }.onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
            if (result is OutboundSmsResult.Sent) {
                if (notificationId > 0) {
                    dispatcher.appendInlineReplySuspend(
                        notificationId = notificationId,
                        sender = sender,
                        replyText = effectiveReplyBody,
                        threadId = effectiveThreadId,
                        subId = result.resolvedSubId,
                        senderDisplayName = senderDisplayName,
                    )
                }
            } else {
                val failed = result as? OutboundSmsResult.Failed
                dispatcher.notifyInlineReplyFailedSuspend(
                    notificationId = notificationId,
                    sender = sender,
                    threadId = effectiveThreadId,
                    senderDisplayName = senderDisplayName,
                    failureReason = failed?.reason,
                    failedMessageUri = failed?.failedUris?.firstOrNull(),
                )
            }
        }
    }

    private fun handleMarkAsRead(
        context: Context,
        intent: Intent,
    ) {
        val threadId = intent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)

        launchUnlockedAsync(context) {
            executeMarkAsRead(
                context = context,
                threadId = threadId,
                sender = sender,
                notificationId = notificationId,
            )
        }
    }

    private fun handleCopyOtp(
        context: Context,
        intent: Intent,
    ) {
        val verificationCode =
            intent
                .getStringExtra(NotificationActionContract.EXTRA_OTP_CODE)
                ?.trim()
                .orEmpty()
        if (verificationCode.isEmpty()) return

        val threadId = intent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)

        launchUnlockedAsync(context) {
            val resolved =
                if (hasAllMarkReadOverrides()) {
                    null
                } else {
                    NotificationActionDependencyResolver.resolve(
                        context = context,
                        fallbackVaultTrashDao = vaultTrashDaoOverride,
                        isUserUnlocked = { isUserUnlocked(context) },
                    )
                }
            val autoClearDelaySeconds =
                resolveClipboardAutoClearDelaySeconds(
                    context = context,
                    intent = intent,
                    resolved = resolved,
                )
            copySensitiveCodeToClipboard(
                context = context,
                code = verificationCode,
                autoClearDelaySeconds = autoClearDelaySeconds,
            )
            executeMarkAsRead(
                context = context,
                threadId = threadId,
                sender = sender,
                notificationId = notificationId,
                preResolved = resolved,
            )
        }
    }

    private fun hasAllMarkReadOverrides(): Boolean = threadRepositoryOverride != null && notificationDispatcherOverride != null

    private suspend fun executeMarkAsRead(
        context: Context,
        threadId: Long,
        sender: String,
        notificationId: Int,
        preResolved: ResolvedNotificationActionDependencies? = null,
    ) {
        val resolved =
            preResolved
                ?: if (hasAllMarkReadOverrides()) {
                    null
                } else {
                    NotificationActionDependencyResolver.resolve(
                        context = context,
                        fallbackVaultTrashDao = vaultTrashDaoOverride,
                        isUserUnlocked = { isUserUnlocked(context) },
                    )
                }
        val threadRepo = threadRepositoryOverride ?: resolved!!.threadRepository
        val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
        val updated =
            threadRepo.markThreadAsRead(
                threadId = threadId,
                fallbackAddress = sender.ifBlank { null },
            )
        if (updated > 0 && isUserUnlocked(context)) {
            syncNotificationMarkReadToMessageMeta(
                dao = vaultTrashDaoOverride ?: resolved?.vaultTrashDao,
                threadId = threadId,
                fallbackAddress = sender.ifBlank { null },
            )
        }
        if (notificationId > 0) {
            dispatcher.cancelThreadNotification(notificationId)
        }
    }

    private fun handleMarkAllAsRead(
        context: Context,
        intent: Intent,
    ) {
        val targets = extractMarkAllReadTargets(intent)
        val notificationIds = extractMarkAllNotificationIds(intent)
        if (targets.isEmpty() && notificationIds.isEmpty()) return

        launchUnlockedAsync(context) {
            executeMarkAllAsRead(
                context = context,
                targets = targets,
                notificationIds = notificationIds,
            )
        }
    }

    private suspend fun executeMarkAllAsRead(
        context: Context,
        targets: List<ThreadReadTarget>,
        notificationIds: List<Int>,
    ) {
        val resolved =
            if (hasAllMarkReadOverrides()) {
                null
            } else {
                NotificationActionDependencyResolver.resolve(
                    context = context,
                    fallbackVaultTrashDao = vaultTrashDaoOverride,
                    isUserUnlocked = { isUserUnlocked(context) },
                )
            }
        val threadRepo = threadRepositoryOverride ?: resolved!!.threadRepository
        val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
        if (targets.isNotEmpty()) {
            val updated = threadRepo.markThreadsAsRead(targets)
            if (updated > 0 && isUserUnlocked(context)) {
                syncNotificationMarkAllReadToMessageMeta(
                    dao = vaultTrashDaoOverride ?: resolved?.vaultTrashDao,
                    targets = targets,
                )
            }
        }
        cancelMarkedNotifications(
            dispatcher = dispatcher,
            notificationIds = notificationIds,
            targets = targets,
        )
    }

    private fun cancelMarkedNotifications(
        dispatcher: SmsNotificationDispatcher,
        notificationIds: List<Int>,
        targets: List<ThreadReadTarget>,
    ) {
        if (notificationIds.isNotEmpty()) {
            for (id in notificationIds) {
                dispatcher.cancelThreadNotification(id)
            }
        } else if (targets.isNotEmpty()) {
            dispatcher.cancelConversationNotifications(
                targets.map { target ->
                    target.threadId.takeIf { it > 0L } to target.fallbackAddress
                },
            )
        }
    }

    private fun handleRetryFailedSms(
        context: Context,
        intent: Intent,
    ) {
        val messageUriString =
            intent.getStringExtra(NotificationActionContract.EXTRA_MESSAGE_URI)?.trim().orEmpty()
        if (messageUriString.isEmpty()) return
        val smsUri = runCatching { messageUriString.toUri() }.getOrNull() ?: return
        if (VaultSmsUriContract.isVaultSmsUri(smsUri)) return

        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val threadId =
            intent
                .getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
                .takeIf { it > 0L }

        launchUnlockedAsync(context) {
            val resolved =
                if (outboundSmsHandlerOverride != null && notificationDispatcherOverride != null) {
                    null
                } else {
                    NotificationActionDependencyResolver.resolve(
                        context = context,
                        fallbackVaultTrashDao = vaultTrashDaoOverride,
                        isUserUnlocked = { isUserUnlocked(context) },
                    )
                }
            val outboundHandler = outboundSmsHandlerOverride ?: resolved!!.outboundSmsHandler
            val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
            when (val result = outboundHandler.retryFailedSmsSuspend(smsUri = smsUri)) {
                is OutboundSmsResult.Sent -> {
                    if (notificationId > 0) {
                        dispatcher.cancelThreadNotification(notificationId)
                    }
                }
                is OutboundSmsResult.Failed -> {
                    dispatcher.notifyInlineReplyFailedSuspend(
                        notificationId = notificationId,
                        sender = sender,
                        threadId = threadId,
                        senderDisplayName = null,
                        failureReason = result.reason,
                        failedMessageUri = smsUri,
                    )
                }
            }
        }
    }

    private fun handleCopyAndDeleteOtp(
        context: Context,
        intent: Intent,
    ) {
        val verificationCode =
            intent
                .getStringExtra(NotificationActionContract.EXTRA_OTP_CODE)
                ?.trim()
                .orEmpty()
        if (verificationCode.isEmpty()) return

        val threadId = intent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        val messageUriString = intent.getStringExtra(NotificationActionContract.EXTRA_MESSAGE_URI)?.trim()

        launchUnlockedAsync(context) {
            val resolved =
                if (hasAllDeleteOverrides()) {
                    null
                } else {
                    NotificationActionDependencyResolver.resolve(context)
                }
            val autoClearDelaySeconds =
                resolveClipboardAutoClearDelaySeconds(
                    context = context,
                    intent = intent,
                    resolved = resolved,
                )
            copySensitiveCodeToClipboard(context, verificationCode, autoClearDelaySeconds)
            executeDeleteMessage(
                context = context,
                threadId = threadId,
                sender = sender,
                notificationId = notificationId,
                messageUriString = messageUriString,
                preResolved = resolved,
            )
        }
    }

    private suspend fun isGroupMmsThread(
        threadRepo: TelephonyThreadRepository,
        threadId: Long,
        activeSimProvider: ActiveSimProvider?,
    ): Boolean {
        val participants =
            runCatching { threadRepo.loadThreadParticipants(threadId) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
        if (participants.size <= 1) return false
        val selfNumbers =
            runCatching { activeSimProvider?.getActiveSimPhoneNumbers().orEmpty() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptySet())
        return ActiveSimProvider.filterOutSelfNumbers(participants, selfNumbers).size > 1
    }

    private fun handleDeleteMessage(
        context: Context,
        intent: Intent,
    ) {
        val threadId = intent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        val messageUriString = intent.getStringExtra(NotificationActionContract.EXTRA_MESSAGE_URI)?.trim()

        launchUnlockedAsync(context) {
            executeDeleteMessage(
                context = context,
                threadId = threadId,
                sender = sender,
                notificationId = notificationId,
                messageUriString = messageUriString,
            )
        }
    }

    private fun hasAllDeleteOverrides(): Boolean =
        threadRepositoryOverride != null &&
            notificationDispatcherOverride != null &&
            vaultTrashDaoOverride != null &&
            vaultTrashStateMachineOverride != null

    private suspend fun executeDeleteMessage(
        context: Context,
        threadId: Long,
        sender: String,
        notificationId: Int,
        messageUriString: String?,
        preResolved: ResolvedNotificationActionDependencies? = null,
    ) {
        val resolved =
            preResolved
                ?: if (hasAllDeleteOverrides()) {
                    null
                } else {
                    NotificationActionDependencyResolver.resolve(context)
                }
        val threadRepo = threadRepositoryOverride ?: resolved!!.threadRepository
        val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
        val vaultDao = vaultTrashDaoOverride ?: resolved?.vaultTrashDao
        val stateMachine = vaultTrashStateMachineOverride ?: resolved?.vaultTrashStateMachine
        val reconciler = telephonySyncReconcilerOverride ?: resolved?.telephonySyncReconciler
        val inboxSorter = backgroundInboxSorterOverride ?: resolved?.backgroundInboxSorter

        if (!messageUriString.isNullOrBlank() && vaultDao != null && stateMachine != null) {
            moveMessageUriToTrash(
                messageUriString = messageUriString,
                vaultDao = vaultDao,
                stateMachine = stateMachine,
                reconciler = reconciler,
            )
        }
        runCatching {
            threadRepo.markThreadAsRead(
                threadId = threadId,
                fallbackAddress = sender.ifBlank { null },
            )
        }.onFailure { if (it is CancellationException) throw it }
        if (notificationId > 0) {
            dispatcher.cancelThreadNotification(notificationId)
        }
        inboxSorter?.requestDebouncedRefreshIfAuthorized()
    }

    private suspend fun moveMessageUriToTrash(
        messageUriString: String,
        vaultDao: VaultTrashDao,
        stateMachine: VaultTrashStateMachine,
        reconciler: TelephonySyncReconciler?,
    ) {
        val parsedUri = runCatching { messageUriString.toUri() }.getOrNull() ?: return
        val providerId = runCatching { ContentUris.parseId(parsedUri) }.getOrNull()?.takeIf { it > 0L } ?: return
        val protocol =
            if (messageUriString.contains("/mms", ignoreCase = true)) {
                MessageProtocol.MMS
            } else {
                MessageProtocol.SMS
            }
        var meta = vaultDao.findByProviderMessage(protocol, providerId)
        if (meta == null && reconciler != null) {
            runCatching {
                reconciler.reconcileWithProvider(
                    triggeredUri = messageUriString,
                    includeHiddenCounts = false,
                )
            }
            meta = vaultDao.findByProviderMessage(protocol, providerId)
        }
        if (meta != null && meta.storageState == MessageStorageState.PROVIDER_BACKED) {
            runCatching { stateMachine.moveToTrash(listOf(meta.messageMetaId)) }
        }
    }

    private fun handleBlockSender(
        context: Context,
        intent: Intent,
    ) {
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)

        launchUnlockedAsync(context) {
            val resolved =
                if (blockRuleDaoOverride != null && notificationDispatcherOverride != null) {
                    null
                } else {
                    NotificationActionDependencyResolver.resolve(context)
                }
            val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
            val blockDao = blockRuleDaoOverride ?: resolved?.blockRuleDao
            val coordinator = directBootScheduleCoordinatorOverride ?: resolved?.directBootScheduleCoordinator
            val inboxSorter = backgroundInboxSorterOverride ?: resolved?.backgroundInboxSorter
            val syncCoordinator =
                systemBlocklistSyncCoordinatorOverride ?: resolved?.systemBlocklistSyncCoordinator

            if (sender.isNotEmpty() && blockDao != null) {
                persistBlockedSenderRule(
                    sender = sender,
                    blockDao = blockDao,
                    coordinator = coordinator,
                    syncCoordinator = syncCoordinator,
                )
            }
            if (notificationId > 0) {
                dispatcher.cancelThreadNotification(notificationId)
            }
            inboxSorter?.requestDebouncedRefreshIfAuthorized()
        }
    }

    private suspend fun persistBlockedSenderRule(
        sender: String,
        blockDao: BlockRuleDao,
        coordinator: DirectBootScheduleCoordinator?,
        syncCoordinator: SystemBlocklistSyncCoordinator?,
    ) {
        val normalized = sender.replace(SENDER_NORMALIZE_REGEX, "").uppercase(Locale.ROOT)
        val now = System.currentTimeMillis()
        val existing =
            blockDao
                .getRulesByType(BlockRuleType.SENDER.name)
                .firstOrNull { it.normalizedPattern == normalized }
        blockDao.upsertRule(
            BlockRuleEntity(
                ruleId = existing?.ruleId ?: UUID.randomUUID().toString(),
                ruleType = BlockRuleType.SENDER.name,
                pattern = sender,
                normalizedPattern = normalized,
                createdAtEpochMillis = existing?.createdAtEpochMillis ?: now,
                updatedAtEpochMillis = now,
            ),
        )
        purgeBlockedSenderSnoozes(sender = sender, coordinator = coordinator, nowEpochMillis = now)
        if (syncCoordinator != null) {
            runCatching {
                syncCoordinator.mirrorBlockIfEnabled(sender)
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    private suspend fun purgeBlockedSenderSnoozes(
        sender: String,
        coordinator: DirectBootScheduleCoordinator?,
        nowEpochMillis: Long,
    ) {
        val normalizedSenderKey = SenderAddressNormalizer.DEFAULT.normalize(sender)
        if (normalizedSenderKey.isEmpty() || coordinator == null) return
        runCatching {
            coordinator.purgeRemindersForNormalizedSenderKeys(
                normalizedSenderKeys = listOf(normalizedSenderKey),
                nowEpochMillis = nowEpochMillis,
            )
        }.onFailure { if (it is CancellationException) throw it }
    }

    private fun handleMuteConversation(
        context: Context,
        intent: Intent,
    ) {
        val threadId = intent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        val requestedDurationMillis = intent.getLongExtra(NotificationActionContract.EXTRA_MUTE_DURATION_MILLIS, -1L)

        launchUnlockedAsync(context) {
            val hasAllMuteOverrides =
                listOf<Any?>(
                    appMetadataDaoOverride,
                    threadTriageStateDaoOverride,
                    conversationNotificationPreferenceDaoOverride,
                    notificationDispatcherOverride,
                ).all { it != null }
            val resolved =
                if (hasAllMuteOverrides) {
                    null
                } else {
                    NotificationActionDependencyResolver.resolve(context)
                }
            val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
            val metadataDao = appMetadataDaoOverride ?: resolved?.appMetadataDao
            val triageDao = threadTriageStateDaoOverride ?: resolved?.threadTriageStateDao
            val prefDao =
                conversationNotificationPreferenceDaoOverride ?: resolved?.conversationNotificationPreferenceDao
            val inboxSorter = backgroundInboxSorterOverride ?: resolved?.backgroundInboxSorter

            val threadIdOpt = threadId.takeIf { it > 0L }
            val canonicalKey =
                PerThreadNotificationChannelManager.canonicalThreadKey(
                    threadId = threadIdOpt,
                    sender = sender,
                )
            if (canonicalKey != null) {
                val now = clockMillisOverride?.invoke() ?: System.currentTimeMillis()
                val durationMillis =
                    resolveEffectiveShadeMuteDurationMillis(
                        requestedDurationMillis = requestedDurationMillis,
                        metadataDao = metadataDao,
                    )
                val untilMillis = now + durationMillis
                persistTimedConversationMute(
                    threadIdOpt = threadIdOpt,
                    sender = sender,
                    canonicalKey = canonicalKey,
                    untilMillis = untilMillis,
                    nowMillis = now,
                    metadataDao = metadataDao,
                    triageDao = triageDao,
                    prefDao = prefDao,
                )
            }
            if (notificationId > 0) {
                dispatcher.cancelThreadNotification(notificationId)
            }
            inboxSorter?.requestDebouncedRefreshIfAuthorized()
        }
    }

    private suspend fun resolveEffectiveShadeMuteDurationMillis(
        requestedDurationMillis: Long,
        metadataDao: AppMetadataDao?,
    ): Long {
        if (requestedDurationMillis > 0L) {
            return NotificationActionContract.resolveShadeMuteDurationMillis(requestedDurationMillis)
        }
        val persistedRaw =
            metadataDao?.let { dao ->
                runCatching {
                    dao
                        .getByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_MUTE_DURATION)
                        ?.metadataValue
                }.onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
            }
        return NotificationShadeMuteDuration.fromStorageValue(persistedRaw).durationMillis
    }

    @Suppress("LongParameterList")
    private suspend fun persistTimedConversationMute(
        threadIdOpt: Long?,
        sender: String,
        canonicalKey: String,
        untilMillis: Long,
        nowMillis: Long,
        metadataDao: AppMetadataDao?,
        triageDao: ThreadTriageStateDao?,
        prefDao: ConversationNotificationPreferenceDao?,
    ) {
        val snoozeMetadataKey = buildConversationSnoozeMetadataKey(threadIdOpt = threadIdOpt, sender = sender)
        if (snoozeMetadataKey != null && metadataDao != null) {
            runCatching {
                metadataDao.upsertValue(
                    key = snoozeMetadataKey,
                    value = untilMillis.toString(),
                    nowMillis = nowMillis,
                )
            }.onFailure { if (it is CancellationException) throw it }
        }
        if (triageDao != null) {
            runCatching {
                val existing = triageDao.getByThreadKey(canonicalKey)
                triageDao.upsert(
                    (existing ?: ThreadTriageStateEntity(threadKey = canonicalKey)).copy(
                        isMuted = true,
                        updatedAtMillis = nowMillis,
                    ),
                )
            }.onFailure { if (it is CancellationException) throw it }
        }
        if (prefDao != null) {
            runCatching {
                val existing =
                    PerThreadNotificationChannelManager.resolvePreferenceForConversation(
                        dao = prefDao,
                        threadId = threadIdOpt,
                        sender = sender,
                    )
                prefDao.upsert(
                    (existing ?: ConversationNotificationPreferenceEntity(threadKey = canonicalKey)).copy(
                        alertLevel = ConversationAlertLevel.MUTED.name,
                        isMuted = true,
                        mutedUntilEpochMillis = untilMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                )
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    private fun buildConversationSnoozeMetadataKey(
        threadIdOpt: Long?,
        sender: String,
    ): String? {
        if (threadIdOpt != null && threadIdOpt > 0L) {
            return "${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}thread_$threadIdOpt"
        }
        val trimmed = sender.trim()
        if (trimmed.isEmpty()) return null
        val normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmed)
        val suffix = normalized.ifEmpty { trimmed.lowercase(Locale.ROOT) }
        return "${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}$suffix"
    }

    private fun handleArchiveConversation(
        context: Context,
        intent: Intent,
    ) {
        val threadId = intent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)

        launchUnlockedAsync(context) {
            val resolved =
                if (threadTriageStateDaoOverride != null && notificationDispatcherOverride != null) {
                    null
                } else {
                    NotificationActionDependencyResolver.resolve(context)
                }
            val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
            val triageDao = threadTriageStateDaoOverride ?: resolved?.threadTriageStateDao
            val inboxSorter = backgroundInboxSorterOverride ?: resolved?.backgroundInboxSorter

            val threadIdOpt = threadId.takeIf { it > 0L }
            val canonicalKey =
                PerThreadNotificationChannelManager.canonicalThreadKey(
                    threadId = threadIdOpt,
                    sender = sender,
                )
            if (canonicalKey != null && triageDao != null) {
                val now = clockMillisOverride?.invoke() ?: System.currentTimeMillis()
                runCatching {
                    val existing = triageDao.getByThreadKey(canonicalKey)
                    triageDao.upsert(
                        (existing ?: ThreadTriageStateEntity(threadKey = canonicalKey)).copy(
                            isArchived = true,
                            updatedAtMillis = now,
                        ),
                    )
                }.onFailure { if (it is CancellationException) throw it }
            }
            if (notificationId > 0) {
                dispatcher.cancelThreadNotification(notificationId)
            }
            inboxSorter?.requestDebouncedRefreshIfAuthorized()
        }
    }

    private fun handleSnoozeConversation(
        context: Context,
        intent: Intent,
    ) {
        val request = extractSnoozeConversationRequest(intent)
        launchUnlockedAsync(context) {
            val resolved = resolveSnoozeDependenciesIfNeeded(context, request.requestedSnoozeDurationMillis)
            val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
            val coordinator = directBootScheduleCoordinatorOverride ?: resolved?.directBootScheduleCoordinator
            val metadataDao = appMetadataDaoOverride ?: resolved?.appMetadataDao

            val hasConversationTarget = request.sender.isNotEmpty() || request.threadId != null
            if (!hasConversationTarget || coordinator == null) {
                return@launchUnlockedAsync
            }

            val snoozeDurationMillis =
                resolveEffectiveShadeSnoozeDurationMillis(
                    requestedDurationMillis = request.requestedSnoozeDurationMillis,
                    metadataDao = metadataDao,
                )
            val scheduledSuccessfully =
                scheduleConversationSnooze(
                    context = context,
                    coordinator = coordinator,
                    request = request,
                    snoozeDurationMillis = snoozeDurationMillis,
                )
            if (scheduledSuccessfully && request.notificationId > 0) {
                dispatcher.cancelThreadNotification(request.notificationId)
            }
        }
    }

    private data class SnoozeConversationRequest(
        val threadId: Long?,
        val sender: String,
        val displayTitle: String,
        val messageUriString: String,
        val notificationId: Int,
        val requestedSnoozeDurationMillis: Long,
    )

    private fun extractSnoozeConversationRequest(intent: Intent): SnoozeConversationRequest =
        SnoozeConversationRequest(
            threadId = intent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L).takeIf { it > 0L },
            sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty(),
            displayTitle = intent.getStringExtra(NotificationActionContract.EXTRA_DISPLAY_TITLE)?.trim().orEmpty(),
            messageUriString = intent.getStringExtra(NotificationActionContract.EXTRA_MESSAGE_URI)?.trim().orEmpty(),
            notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1),
            requestedSnoozeDurationMillis =
                intent.getLongExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, -1L),
        )

    private fun resolveSnoozeDependenciesIfNeeded(
        context: Context,
        requestedSnoozeDurationMillis: Long,
    ): ResolvedNotificationActionDependencies? {
        val hasAllOverrides =
            directBootScheduleCoordinatorOverride != null &&
                notificationDispatcherOverride != null &&
                (requestedSnoozeDurationMillis > 0L || appMetadataDaoOverride != null)
        return if (hasAllOverrides) null else NotificationActionDependencyResolver.resolve(context)
    }

    private suspend fun scheduleConversationSnooze(
        context: Context,
        coordinator: DirectBootScheduleCoordinator,
        request: SnoozeConversationRequest,
        snoozeDurationMillis: Long,
    ): Boolean {
        val sourceMessageId = parseNumericSmsRowIdOrNull(request.messageUriString)
        val normalizedSenderKey =
            request.sender
                .takeIf { it.isNotEmpty() }
                ?.let { SenderAddressNormalizer.DEFAULT.normalize(it) }
                ?.takeIf { it.isNotEmpty() }
        val displayLabel = request.displayTitle.ifEmpty { request.sender }
        val nowMillis = clockMillisOverride?.invoke() ?: System.currentTimeMillis()
        val targetEpochMillis = nowMillis + snoozeDurationMillis
        val title =
            if (displayLabel.isNotEmpty()) {
                context.getString(R.string.telephony_snooze_follow_up_with_contact, displayLabel)
            } else {
                context.getString(R.string.telephony_snooze_follow_up_generic)
            }
        return runCatching {
            coordinator.scheduleReminder(
                reminderType = ReminderType.CUSTOM,
                title = title,
                providerName = displayLabel.ifEmpty { null },
                eventEpochMillis = targetEpochMillis,
                triggerEpochMillis = targetEpochMillis,
                nowEpochMillis = nowMillis,
                sourceMessageId = sourceMessageId,
                sourceThreadId = request.threadId,
                normalizedSenderKey = normalizedSenderKey,
                conversationSender = request.sender.ifEmpty { null },
            )
        }.onFailure { if (it is CancellationException) throw it }
            .isSuccess
    }

    private suspend fun resolveEffectiveShadeSnoozeDurationMillis(
        requestedDurationMillis: Long,
        metadataDao: AppMetadataDao?,
    ): Long {
        if (requestedDurationMillis > 0L) {
            return NotificationActionContract.resolveSnoozeDurationMillis(requestedDurationMillis)
        }
        val persistedRaw =
            metadataDao?.let { dao ->
                runCatching {
                    dao
                        .getByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_SNOOZE_DURATION)
                        ?.metadataValue
                }.onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
            }
        return NotificationShadeSnoozeDuration.fromStorageValue(persistedRaw).durationMillis
    }

    private fun parseNumericSmsRowIdOrNull(messageUriString: String): Long? {
        if (messageUriString.isEmpty()) return null
        val parsedUri = runCatching { messageUriString.toUri() }.getOrNull() ?: return null
        if (!parsedUri.authority.equals("sms", ignoreCase = true)) return null
        return runCatching { ContentUris.parseId(parsedUri) }.getOrNull()?.takeIf { it > 0L }
    }

    private fun handleSnoozeReminder(
        context: Context,
        intent: Intent,
    ) {
        val reminderId = intent.getStringExtra(NotificationActionContract.EXTRA_REMINDER_ID)?.trim().orEmpty()
        val scheduleId =
            intent.getStringExtra(NotificationActionContract.EXTRA_SCHEDULE_UUID)?.trim()?.takeIf { it.isNotEmpty() }
        val snoozeDurationMillis =
            NotificationActionContract.resolveSnoozeDurationMillis(
                intent.getLongExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, -1L),
            )
        launchConditionalNotificationAction(context, intent) {
            val coordinator =
                directBootScheduleCoordinatorOverride
                    ?: NotificationActionDependencyResolver.resolve(context).directBootScheduleCoordinator
            if (
                isBlockedByFinanceLockForReminder(
                    context = context,
                    intent = intent,
                    reminderId = reminderId,
                    coordinator = coordinator,
                )
            ) {
                return@launchConditionalNotificationAction false
            }
            if (reminderId.isNotEmpty() && coordinator != null) {
                runCatching {
                    coordinator.snoozeReminder(
                        reminderId = reminderId,
                        snoozeDurationMillis = snoozeDurationMillis,
                        scheduleId = scheduleId,
                    )
                }.onFailure { if (it is CancellationException) throw it }
            }
            true
        }
    }

    private fun handleMarkReminderDone(
        context: Context,
        intent: Intent,
    ) {
        val reminderId = intent.getStringExtra(NotificationActionContract.EXTRA_REMINDER_ID)?.trim().orEmpty()
        val isExplicitBillAction = intent.action == NotificationActionContract.ACTION_MARK_BILL_PAID
        launchConditionalNotificationAction(context, intent) {
            val coordinator =
                directBootScheduleCoordinatorOverride
                    ?: NotificationActionDependencyResolver.resolve(context).directBootScheduleCoordinator
            if (
                isBlockedByFinanceLockForReminder(
                    context = context,
                    intent = intent,
                    reminderId = reminderId,
                    coordinator = coordinator,
                    alwaysRequireFinanceUnlocked = isExplicitBillAction,
                )
            ) {
                return@launchConditionalNotificationAction false
            }
            if (reminderId.isNotEmpty() && coordinator != null) {
                runCatching { coordinator.markReminderCompleted(reminderId = reminderId) }
            }
            true
        }
    }

    private fun handlePayBill(
        context: Context,
        intent: Intent,
    ) {
        launchConditionalNotificationAction(context, intent) {
            if (isFinanceLockedAfterHydration(context)) {
                return@launchConditionalNotificationAction false
            }
            launchSafeBillPaymentIntent(context)
            true
        }
    }

    private fun handleRetryScheduledSms(
        context: Context,
        intent: Intent,
    ) {
        val scheduleUuid = intent.getStringExtra(NotificationActionContract.EXTRA_SCHEDULE_UUID)?.trim().orEmpty()
        launchUnlockedNotificationAction(context, intent) {
            val radioDispatcher =
                scheduledSmsRadioDispatcherOverride
                    ?: NotificationActionDependencyResolver.resolve(context).scheduledSmsRadioDispatcher
            if (scheduleUuid.isNotEmpty() && radioDispatcher != null) {
                runCatching { radioDispatcher.retryFailedParts(scheduleUuid = scheduleUuid) }
            }
        }
    }

    private fun handleConfirmScheduledSms(
        context: Context,
        intent: Intent,
    ) {
        val scheduleUuid = intent.getStringExtra(NotificationActionContract.EXTRA_SCHEDULE_UUID)?.trim().orEmpty()
        launchUnlockedNotificationAction(context, intent) {
            val radioDispatcher =
                scheduledSmsRadioDispatcherOverride
                    ?: NotificationActionDependencyResolver.resolve(context).scheduledSmsRadioDispatcher
            if (scheduleUuid.isNotEmpty() && radioDispatcher != null) {
                runCatching { radioDispatcher.confirmScheduledMessage(scheduleUuid = scheduleUuid) }
            }
        }
    }

    private fun handleSnoozeScheduledSms(
        context: Context,
        intent: Intent,
    ) {
        val scheduleUuid = intent.getStringExtra(NotificationActionContract.EXTRA_SCHEDULE_UUID)?.trim().orEmpty()
        val requestedDurationMillis =
            intent.getLongExtra(
                NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS,
                NotificationActionContract.DEFAULT_SCHEDULED_SMS_SNOOZE_MILLIS,
            )
        val effectiveDurationMillis =
            NotificationActionContract.resolveSnoozeDurationMillis(requestedDurationMillis)
        launchUnlockedNotificationAction(context, intent) {
            val radioDispatcher =
                scheduledSmsRadioDispatcherOverride
                    ?: NotificationActionDependencyResolver.resolve(context).scheduledSmsRadioDispatcher
            if (scheduleUuid.isNotEmpty() && radioDispatcher != null) {
                runCatching {
                    radioDispatcher.snoozeScheduledMessage(
                        scheduleUuid = scheduleUuid,
                        snoozeDurationMillis = effectiveDurationMillis,
                    )
                }
            }
        }
    }

    private fun handleCancelScheduledSms(
        context: Context,
        intent: Intent,
    ) {
        val scheduleUuid = intent.getStringExtra(NotificationActionContract.EXTRA_SCHEDULE_UUID)?.trim().orEmpty()
        launchUnlockedNotificationAction(context, intent) {
            val radioDispatcher =
                scheduledSmsRadioDispatcherOverride
                    ?: NotificationActionDependencyResolver.resolve(context).scheduledSmsRadioDispatcher
            if (scheduleUuid.isNotEmpty() && radioDispatcher != null) {
                runCatching { radioDispatcher.cancelScheduledMessage(scheduleUuid = scheduleUuid) }
            }
        }
    }

    private fun handleTurnOffAwayMode(
        context: Context,
        intent: Intent,
    ) {
        launchUnlockedNotificationAction(
            context = context,
            intent = intent,
            defaultNotificationId = AwayModeStatusNotifier.AWAY_MODE_STATUS_NOTIFICATION_ID,
        ) {
            val resolved =
                if (awayModePreferencesStoreOverride != null &&
                    awayModeStatusNotifierOverride != null &&
                    awayModeExpirationSchedulerOverride != null
                ) {
                    null
                } else {
                    NotificationActionDependencyResolver.resolve(context)
                }
            val store = awayModePreferencesStoreOverride ?: resolved?.awayModePreferencesStore
            val appContext = context.applicationContext ?: context
            val notifier =
                awayModeStatusNotifierOverride
                    ?: resolved?.awayModeStatusNotifier
                    ?: AndroidAwayModeStatusNotifier(
                        context = appContext,
                        vaultAuthSessionManager =
                            vaultAuthSessionManagerOverride ?: resolved?.vaultAuthSessionManager,
                    )
            val expirationScheduler =
                awayModeExpirationSchedulerOverride
                    ?: resolved?.awayModeExpirationScheduler
                    ?: WorkManagerAwayModeExpirationScheduler(appContext)
            if (store != null) {
                runCatching { store.pauseCurrentScheduledWindowOrDeactivate() }
                    .onFailure { if (it is CancellationException) throw it }
            }
            runCatching { expirationScheduler.cancelExpiration() }
            notifier.cancel()
        }
    }

    private fun handleDismissNotification(
        context: Context,
        intent: Intent,
    ) {
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        if (notificationId <= 0) return
        val pendingResult = goAsync()
        lastAsyncJob =
            receiverScope.launch {
                try {
                    val dispatcher =
                        notificationDispatcherOverride
                            ?: NotificationActionDependencyResolver.resolveNotificationDispatcher(context)
                    dispatcher.cancelThreadNotification(notificationId)
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    private fun launchUnlockedAsync(
        context: Context,
        action: suspend () -> Unit,
    ) {
        val pendingResult = goAsync()
        lastAsyncJob =
            receiverScope.launch {
                try {
                    if (!isUserUnlocked(context) || isAppLockedAfterHydration(context)) return@launch
                    action()
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    private fun launchUnlockedNotificationAction(
        context: Context,
        intent: Intent,
        defaultNotificationId: Int = -1,
        action: suspend () -> Unit,
    ) {
        launchConditionalNotificationAction(
            context = context,
            intent = intent,
            defaultNotificationId = defaultNotificationId,
        ) {
            action()
            true
        }
    }

    private fun launchConditionalNotificationAction(
        context: Context,
        intent: Intent,
        defaultNotificationId: Int = -1,
        action: suspend () -> Boolean,
    ) {
        val notificationId =
            intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, defaultNotificationId)
        launchUnlockedAsync(context) {
            val executed = action()
            if (executed && notificationId > 0) {
                runCatching { NotificationManagerCompat.from(context).cancel(notificationId) }
            }
        }
    }

    private suspend fun resolveClipboardAutoClearDelaySeconds(
        context: Context,
        intent: Intent,
        resolved: ResolvedNotificationActionDependencies?,
    ): Int {
        val intentDelay = readClipboardAutoClearDelaySeconds(intent)
        if (intentDelay > NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS) {
            return intentDelay
        }
        val reader =
            preferenceReaderOverride
                ?: resolved?.preferenceReader
                ?: NotificationActionDependencyResolver.resolvePreferenceReader(context)
        return reader
            .getOtpClipboardAutoClearSecondsSuspend()
            .coerceAtLeast(NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS)
    }

    private fun readClipboardAutoClearDelaySeconds(intent: Intent): Int =
        intent
            .getIntExtra(
                NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS,
                NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
            ).coerceAtLeast(NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS)

    private fun copySensitiveCodeToClipboard(
        context: Context,
        code: String,
        autoClearDelaySeconds: Int = NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
    ) {
        val sanitizedDelaySeconds =
            autoClearDelaySeconds.coerceAtLeast(NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS)
        if (clipboardClearSchedulerOverride != null) {
            SensitiveClipboardCopier.copyOtp(
                context = context,
                otpCode = code,
                autoClearDelaySeconds = sanitizedDelaySeconds,
                clearScheduler = clipboardClearSchedulerOverride,
            )
        } else {
            SensitiveClipboardCopier.copyOtp(
                context = context,
                otpCode = code,
                autoClearDelaySeconds = sanitizedDelaySeconds,
            )
        }
    }

    companion object {
        const val DEFAULT_REMINDER_SNOOZE_MILLIS = NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS
        const val ACTION_DELETE_MESSAGE = "com.mysmsapp.privatesms.action.NOTIFICATION_DELETE"
        const val EXTRA_IS_GROUP_THREAD = "com.mysmsapp.privatesms.extra.NOTIFICATION_IS_GROUP_THREAD"
        private val SENDER_NORMALIZE_REGEX = Regex("[\\s-]+")
    }
}

private suspend fun syncNotificationMarkReadToMessageMeta(
    dao: VaultTrashDao?,
    threadId: Long,
    fallbackAddress: String?,
) {
    if (dao == null) return
    val normalizedFallback = fallbackAddress?.trim().orEmpty()
    if (threadId <= 0L && normalizedFallback.isEmpty()) return
    val now = System.currentTimeMillis()
    runCatching {
        if (threadId > 0L) {
            dao.markProviderBackedThreadsAsRead(listOf(threadId), now)
        } else {
            dao.markProviderBackedAddressesAsRead(listOf(normalizedFallback), now)
        }
    }.onFailure { throwable ->
        if (throwable is CancellationException) throw throwable
    }
}

private fun extractMarkAllNotificationIds(intent: Intent): List<Int> =
    (intent.getIntArrayExtra(NotificationActionContract.EXTRA_MARK_ALL_NOTIFICATION_IDS) ?: IntArray(0))
        .filter { id ->
            id > 0 &&
                id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID &&
                id != NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID
        }.distinct()

private fun extractMarkAllReadTargets(intent: Intent): List<ThreadReadTarget> {
    val threadIds = intent.getLongArrayExtra(NotificationActionContract.EXTRA_MARK_ALL_THREAD_IDS) ?: LongArray(0)
    val senders = intent.getStringArrayExtra(NotificationActionContract.EXTRA_MARK_ALL_SENDERS) ?: emptyArray()
    val count = maxOf(threadIds.size, senders.size)
    if (count == 0) return emptyList()
    val targets = ArrayList<ThreadReadTarget>(count)
    for (index in 0 until count) {
        val threadId = threadIds.getOrElse(index) { -1L }
        val sender = senders.getOrNull(index)?.trim().orEmpty()
        if (threadId <= 0L && sender.isEmpty()) continue
        targets += ThreadReadTarget(threadId = threadId, fallbackAddress = sender.ifBlank { null })
    }
    return targets
}

private suspend fun syncNotificationMarkAllReadToMessageMeta(
    dao: VaultTrashDao?,
    targets: List<ThreadReadTarget>,
) {
    if (dao == null || targets.isEmpty()) return
    val validThreadIds = targets.map { it.threadId }.filter { it > 0L }.distinct()
    val fallbackOnlyAddresses =
        targets
            .filter { it.threadId <= 0L }
            .mapNotNull { it.fallbackAddress?.trim()?.takeIf(String::isNotEmpty) }
            .distinct()
    if (validThreadIds.isEmpty() && fallbackOnlyAddresses.isEmpty()) return
    val now = System.currentTimeMillis()
    runCatching {
        if (validThreadIds.isNotEmpty()) {
            dao.markProviderBackedThreadsAsRead(validThreadIds, now)
        }
        if (fallbackOnlyAddresses.isNotEmpty()) {
            dao.markProviderBackedAddressesAsRead(fallbackOnlyAddresses, now)
        }
    }.onFailure { throwable ->
        if (throwable is CancellationException) throw throwable
    }
}

private fun launchSafeBillPaymentIntent(context: Context) {
    val upiIntent =
        Intent(Intent.ACTION_VIEW, NotificationActionContract.BILL_PAY_UPI_URI.toUri()).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
    val launchedUpi =
        if (runCatching { upiIntent.resolveActivity(context.packageManager) }.getOrNull() != null) {
            runCatching { context.startActivity(upiIntent) }.isSuccess
        } else {
            false
        }
    if (!launchedUpi) {
        val fallbackIntent =
            Intent(Intent.ACTION_VIEW, NotificationActionContract.BILL_PAY_WEB_FALLBACK_URL.toUri()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        runCatching { context.startActivity(fallbackIntent) }
    }
}
