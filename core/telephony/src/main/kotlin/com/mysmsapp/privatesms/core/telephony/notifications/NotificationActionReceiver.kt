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
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.isWholeAppLocked
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.AndroidContactsResolver
import com.mysmsapp.privatesms.core.telephony.AndroidTelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyReceiverFallbackFactory
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.autoreply.AndroidAwayModeStatusNotifier
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreferencesStore
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeStatusNotifier
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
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
)

private object NotificationActionDependencyResolver {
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
            )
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
        when (action) {
            NotificationActionContract.ACTION_REPLY -> handleReply(context, intent)
            NotificationActionContract.ACTION_MARK_AS_READ -> handleMarkAsRead(context, intent)
            NotificationActionContract.ACTION_COPY_OTP -> handleCopyOtp(context, intent)
            NotificationActionContract.ACTION_COPY_AND_DELETE_OTP -> handleCopyAndDeleteOtp(context, intent)
            ACTION_DELETE_MESSAGE -> handleDeleteMessage(context, intent)
            NotificationActionContract.ACTION_BLOCK_SENDER -> handleBlockSender(context, intent)
            NotificationActionContract.ACTION_SNOOZE_REMINDER -> handleSnoozeReminder(context, intent)
            NotificationActionContract.ACTION_MARK_REMINDER_DONE,
            NotificationActionContract.ACTION_MARK_BILL_PAID,
            -> handleMarkReminderDone(context, intent)
            NotificationActionContract.ACTION_PAY_BILL -> handlePayBill(context, intent)
            NotificationActionContract.ACTION_RETRY_SCHEDULED_SMS -> handleRetryScheduledSms(context, intent)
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
        val pendingResult = goAsync()

        lastAsyncJob =
            receiverScope.launch {
                try {
                    if (!isUserUnlocked(context) || isAppLockedAfterHydration(context)) return@launch
                    if (isGroupThreadExtra || replyText.isEmpty() || sender.isEmpty()) {
                        if (notificationId > 0) {
                            val dispatcher =
                                notificationDispatcherOverride
                                    ?: NotificationActionDependencyResolver.resolve(context).notificationDispatcher
                            dispatcher.cancelThreadNotification(notificationId)
                        }
                        return@launch
                    }
                    val resolved =
                        if (
                            outboundSmsHandlerOverride != null &&
                            notificationDispatcherOverride != null &&
                            contactsResolverOverride != null
                        ) {
                            null
                        } else {
                            NotificationActionDependencyResolver.resolve(context)
                        }
                    val outboundHandler = outboundSmsHandlerOverride ?: resolved!!.outboundSmsHandler
                    val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
                    val contactsResolver = contactsResolverOverride ?: resolved!!.contactsResolver
                    val threadRepo = threadRepositoryOverride ?: resolved?.threadRepository
                    val activeSimProvider = activeSimProviderOverride ?: resolved?.activeSimProvider
                    if (threadId > 0L && threadRepo != null && isGroupMmsThread(threadRepo, threadId, activeSimProvider)) {
                        if (notificationId > 0) {
                            dispatcher.cancelThreadNotification(notificationId)
                        }
                        return@launch
                    }
                    val result =
                        outboundHandler.sendAndPersistSmsSuspend(
                            recipients = listOf(sender),
                            body = replyText,
                            subId = subId,
                        )
                    if (notificationId > 0) {
                        if (result is OutboundSmsResult.Sent) {
                            val senderDisplayName =
                                runCatching {
                                    contactsResolver
                                        .lookupByPhoneNumber(sender)
                                        ?.displayName
                                        ?.trim()
                                        ?.takeIf { it.isNotEmpty() }
                                }.getOrNull()
                            dispatcher.appendInlineReplySuspend(
                                notificationId = notificationId,
                                sender = sender,
                                replyText = replyText,
                                threadId = threadId.takeIf { it > 0L },
                                subId = result.resolvedSubId,
                                senderDisplayName = senderDisplayName,
                            )
                        } else {
                            dispatcher.cancelThreadNotification(notificationId)
                        }
                    }
                } finally {
                    pendingResult?.finish()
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
        val pendingResult = goAsync()

        lastAsyncJob =
            receiverScope.launch {
                try {
                    if (!isUserUnlocked(context) || isAppLockedAfterHydration(context)) return@launch
                    val resolved =
                        if (threadRepositoryOverride != null && notificationDispatcherOverride != null) {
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
                } finally {
                    pendingResult?.finish()
                }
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
        val pendingResult = goAsync()

        lastAsyncJob =
            receiverScope.launch {
                try {
                    if (!isUserUnlocked(context) || isAppLockedAfterHydration(context)) return@launch
                    val resolved =
                        if (threadRepositoryOverride != null && notificationDispatcherOverride != null) {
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
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    @Suppress("CyclomaticComplexMethod", "ComplexCondition", "LongMethod")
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
        val pendingResult = goAsync()

        lastAsyncJob =
            receiverScope.launch {
                try {
                    if (!isUserUnlocked(context) || isAppLockedAfterHydration(context)) return@launch
                    val resolved =
                        if (
                            threadRepositoryOverride != null &&
                            notificationDispatcherOverride != null &&
                            vaultTrashDaoOverride != null &&
                            vaultTrashStateMachineOverride != null
                        ) {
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
                    }
                    if (notificationId > 0) {
                        dispatcher.cancelThreadNotification(notificationId)
                    }
                    inboxSorter?.requestDebouncedRefreshIfAuthorized()
                } finally {
                    pendingResult?.finish()
                }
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
        val pendingResult = goAsync()

        lastAsyncJob =
            receiverScope.launch {
                try {
                    if (!isUserUnlocked(context) || isAppLockedAfterHydration(context)) return@launch
                    executeDeleteMessage(
                        context = context,
                        threadId = threadId,
                        sender = sender,
                        notificationId = notificationId,
                        messageUriString = messageUriString,
                    )
                } finally {
                    pendingResult?.finish()
                }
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
    ) {
        val resolved = if (hasAllDeleteOverrides()) null else NotificationActionDependencyResolver.resolve(context)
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
        val pendingResult = goAsync()

        lastAsyncJob =
            receiverScope.launch {
                try {
                    if (!isUserUnlocked(context) || isAppLockedAfterHydration(context)) return@launch
                    val resolved =
                        if (blockRuleDaoOverride != null && notificationDispatcherOverride != null) {
                            null
                        } else {
                            NotificationActionDependencyResolver.resolve(context)
                        }
                    val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
                    val blockDao = blockRuleDaoOverride ?: resolved?.blockRuleDao
                    val inboxSorter = backgroundInboxSorterOverride ?: resolved?.backgroundInboxSorter

                    if (sender.isNotEmpty() && blockDao != null) {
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
                    }
                    if (notificationId > 0) {
                        dispatcher.cancelThreadNotification(notificationId)
                    }
                    inboxSorter?.requestDebouncedRefreshIfAuthorized()
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    private fun handleSnoozeReminder(
        context: Context,
        intent: Intent,
    ) {
        val reminderId = intent.getStringExtra(NotificationActionContract.EXTRA_REMINDER_ID)?.trim().orEmpty()
        val scheduleId =
            intent.getStringExtra(NotificationActionContract.EXTRA_SCHEDULE_UUID)?.trim()?.takeIf { it.isNotEmpty() }
        val snoozeDurationMillis = resolveValidatedSnoozeDurationMillis(intent)
        launchUnlockedNotificationAction(context, intent) {
            val coordinator =
                directBootScheduleCoordinatorOverride
                    ?: NotificationActionDependencyResolver.resolve(context).directBootScheduleCoordinator
            if (reminderId.isNotEmpty() && coordinator != null) {
                runCatching {
                    coordinator.snoozeReminder(
                        reminderId = reminderId,
                        snoozeDurationMillis = snoozeDurationMillis,
                        scheduleId = scheduleId,
                    )
                }.onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    private fun handleMarkReminderDone(
        context: Context,
        intent: Intent,
    ) {
        val reminderId = intent.getStringExtra(NotificationActionContract.EXTRA_REMINDER_ID)?.trim().orEmpty()
        launchUnlockedNotificationAction(context, intent) {
            val coordinator =
                directBootScheduleCoordinatorOverride
                    ?: NotificationActionDependencyResolver.resolve(context).directBootScheduleCoordinator
            if (reminderId.isNotEmpty() && coordinator != null) {
                runCatching { coordinator.markReminderCompleted(reminderId = reminderId) }
            }
        }
    }

    private fun handlePayBill(
        context: Context,
        intent: Intent,
    ) {
        launchUnlockedNotificationAction(context, intent) {
            launchSafeBillPaymentIntent(context)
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

    private fun handleTurnOffAwayMode(
        context: Context,
        intent: Intent,
    ) {
        val notificationId =
            intent.getIntExtra(
                NotificationActionContract.EXTRA_NOTIFICATION_ID,
                AwayModeStatusNotifier.AWAY_MODE_STATUS_NOTIFICATION_ID,
            )
        val pendingResult = goAsync()
        lastAsyncJob =
            receiverScope.launch {
                try {
                    if (!isUserUnlocked(context) || isAppLockedAfterHydration(context)) return@launch
                    val resolved =
                        if (awayModePreferencesStoreOverride != null && awayModeStatusNotifierOverride != null) {
                            null
                        } else {
                            NotificationActionDependencyResolver.resolve(context)
                        }
                    val store = awayModePreferencesStoreOverride ?: resolved?.awayModePreferencesStore
                    val notifier =
                        awayModeStatusNotifierOverride
                            ?: resolved?.awayModeStatusNotifier
                            ?: AndroidAwayModeStatusNotifier(
                                context = context.applicationContext ?: context,
                                vaultAuthSessionManager =
                                    vaultAuthSessionManagerOverride ?: resolved?.vaultAuthSessionManager,
                            )
                    if (store != null) {
                        runCatching { store.deactivateAwayMode() }
                            .onFailure { if (it is CancellationException) throw it }
                    }
                    notifier.cancel()
                    if (notificationId > 0) {
                        runCatching { NotificationManagerCompat.from(context).cancel(notificationId) }
                    }
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    private fun launchUnlockedNotificationAction(
        context: Context,
        intent: Intent,
        action: suspend () -> Unit,
    ) {
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        val pendingResult = goAsync()
        lastAsyncJob =
            receiverScope.launch {
                try {
                    if (!isUserUnlocked(context) || isAppLockedAfterHydration(context)) return@launch
                    action()
                    if (notificationId > 0) {
                        runCatching { NotificationManagerCompat.from(context).cancel(notificationId) }
                    }
                } finally {
                    pendingResult?.finish()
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
        const val DEFAULT_REMINDER_SNOOZE_MILLIS = 60L * 60L * 1000L
        const val ACTION_DELETE_MESSAGE = "com.mysmsapp.privatesms.action.NOTIFICATION_DELETE"
        const val EXTRA_IS_GROUP_THREAD = "com.mysmsapp.privatesms.extra.NOTIFICATION_IS_GROUP_THREAD"
        private val SENDER_NORMALIZE_REGEX = Regex("[\\s-]+")
    }
}

private fun resolveValidatedSnoozeDurationMillis(intent: Intent): Long {
    val requestedDurationMillis =
        intent.getLongExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, -1L)
    return if (
        requestedDurationMillis in
        NotificationActionContract.MIN_REMINDER_SNOOZE_MILLIS..NotificationActionContract.MAX_REMINDER_SNOOZE_MILLIS
    ) {
        requestedDurationMillis
    } else {
        NotificationActionReceiver.DEFAULT_REMINDER_SNOOZE_MILLIS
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

private fun launchSafeBillPaymentIntent(context: Context) {
    val upiIntent =
        Intent(Intent.ACTION_VIEW, NotificationActionContract.BILL_PAY_UPI_URI.toUri()).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
    val launchedUpi =
        if (runCatching { context.packageManager.resolveActivity(upiIntent, 0) }.getOrNull() != null) {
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
