package com.mysmsapp.privatesms.core.telephony.notifications

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.os.UserManager
import android.telephony.SubscriptionManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.isWholeAppLocked
import com.mysmsapp.privatesms.core.security.KeystoreVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.core.telephony.AndroidContactsResolver
import com.mysmsapp.privatesms.core.telephony.AndroidSmsRoleController
import com.mysmsapp.privatesms.core.telephony.AndroidTelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyInboxThreadLoader
import com.mysmsapp.privatesms.core.telephony.DataStoreOnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.custody.AndroidSmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dagger.hilt.internal.GeneratedComponentManagerHolder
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
)

private object FailClosedVaultPinStore : VaultPinStore {
    override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

    override fun read(): VaultPinRecord = VaultPinRecord(appLockEnabled = true)

    override fun write(record: VaultPinRecord) = Unit

    override fun clear() = Unit
}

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
        return runCatching {
            VaultAuthSessionManager(KeystoreVaultPinStore(appContext))
        }.getOrElse {
            VaultAuthSessionManager(FailClosedVaultPinStore)
        }
    }

    @Suppress("LongMethod")
    fun resolve(context: Context): ResolvedNotificationActionDependencies {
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
            )
        }
        val authSessionManager = resolveAuthSessionManager(appContext)
        val onboardingStore = DataStoreOnboardingStateStore(appContext)
        val roleController = AndroidSmsRoleController(appContext)
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val counter = ContentResolverTelephonyInboxCounter(appContext, guard)
        val threadLoader = ContentResolverTelephonyInboxThreadLoader(appContext, guard)
        val sorter: BackgroundInboxSorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter = counter,
                threadLoader = threadLoader,
            )
        val notifications =
            AndroidSmsNotificationDispatcher(
                context = appContext,
                vaultAuthSessionManager = authSessionManager,
            )
        val transport = AndroidSmsTransportGateway(appContext)
        val contactsResolver = AndroidContactsResolver(appContext)
        return ResolvedNotificationActionDependencies(
            outboundSmsHandler =
                OutboundSmsCustodyHandler(
                    context = appContext,
                    smsTransportGateway = transport,
                    notificationDispatcher = notifications,
                    backgroundInboxSorter = sorter,
                    contactsResolver = contactsResolver,
                ),
            threadRepository =
                AndroidTelephonyThreadRepository(
                    context = appContext,
                    accessGuard = guard,
                    backgroundInboxSorter = sorter,
                ),
            notificationDispatcher = notifications,
            vaultAuthSessionManager = authSessionManager,
            contactsResolver = contactsResolver,
            backgroundInboxSorter = sorter,
        )
    }
}

/**
 * Non-exported notification quick-action receiver handling inline Reply (`RemoteInput`),
 * Mark as read, Copy OTP, Copy & Delete OTP, Block sender, Reminder Snooze / Mark done,
 * and Scheduled SMS Retry broadcasts via `goAsync()`.
 */
@Suppress("LongParameterList", "TooManyFunctions")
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
            NotificationActionContract.ACTION_BLOCK_SENDER -> handleBlockSender(context, intent)
            NotificationActionContract.ACTION_SNOOZE_REMINDER -> handleSnoozeReminder(context, intent)
            NotificationActionContract.ACTION_MARK_REMINDER_DONE -> handleMarkReminderDone(context, intent)
            NotificationActionContract.ACTION_RETRY_SCHEDULED_SMS -> handleRetryScheduledSms(context, intent)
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
                    if (replyText.isEmpty() || sender.isEmpty()) {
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
                    val result =
                        outboundHandler.sendAndPersistSms(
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
                            dispatcher.appendInlineReply(
                                notificationId = notificationId,
                                sender = sender,
                                replyText = replyText,
                                threadId = threadId.takeIf { it > 0L },
                                subId = subId,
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
                            NotificationActionDependencyResolver.resolve(context)
                        }
                    val threadRepo = threadRepositoryOverride ?: resolved!!.threadRepository
                    val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
                    threadRepo.markThreadAsRead(
                        threadId = threadId,
                        fallbackAddress = sender.ifBlank { null },
                    )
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
                    copySensitiveCodeToClipboard(context = context, code = verificationCode)
                    val resolved =
                        if (threadRepositoryOverride != null && notificationDispatcherOverride != null) {
                            null
                        } else {
                            NotificationActionDependencyResolver.resolve(context)
                        }
                    val threadRepo = threadRepositoryOverride ?: resolved!!.threadRepository
                    val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
                    threadRepo.markThreadAsRead(
                        threadId = threadId,
                        fallbackAddress = sender.ifBlank { null },
                    )
                    if (notificationId > 0) {
                        dispatcher.cancelThreadNotification(notificationId)
                    }
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    @Suppress("CyclomaticComplexMethod", "ComplexCondition")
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
                    copySensitiveCodeToClipboard(context = context, code = verificationCode)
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

    private suspend fun moveMessageUriToTrash(
        messageUriString: String,
        vaultDao: VaultTrashDao,
        stateMachine: VaultTrashStateMachine,
        reconciler: TelephonySyncReconciler?,
    ) {
        val parsedUri = runCatching { Uri.parse(messageUriString) }.getOrNull() ?: return
        val providerId = runCatching { ContentUris.parseId(parsedUri) }.getOrNull()?.takeIf { it > 0L } ?: return
        val protocol =
            if (messageUriString.contains("/mms", ignoreCase = true)) {
                MessageProtocol.MMS
            } else {
                MessageProtocol.SMS
            }
        var meta = vaultDao.findByProviderMessage(protocol, providerId)
        if (meta == null && reconciler != null) {
            runCatching { reconciler.reconcileWithProvider(triggeredUri = messageUriString) }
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
                        val normalized = sender.replace(Regex("[\\s-]+"), "").uppercase(Locale.US)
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
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        val pendingResult = goAsync()

        lastAsyncJob =
            receiverScope.launch {
                try {
                    if (!isUserUnlocked(context) || isAppLockedAfterHydration(context)) return@launch
                    val coordinator =
                        directBootScheduleCoordinatorOverride
                            ?: NotificationActionDependencyResolver.resolve(context).directBootScheduleCoordinator
                    if (reminderId.isNotEmpty() && coordinator != null) {
                        runCatching {
                            coordinator.snoozeReminder(
                                reminderId = reminderId,
                                snoozeDurationMillis = DEFAULT_REMINDER_SNOOZE_MILLIS,
                            )
                        }
                    }
                    if (notificationId > 0) {
                        runCatching { NotificationManagerCompat.from(context).cancel(notificationId) }
                    }
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    private fun handleMarkReminderDone(
        context: Context,
        intent: Intent,
    ) {
        val reminderId = intent.getStringExtra(NotificationActionContract.EXTRA_REMINDER_ID)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        val pendingResult = goAsync()

        lastAsyncJob =
            receiverScope.launch {
                try {
                    if (!isUserUnlocked(context) || isAppLockedAfterHydration(context)) return@launch
                    val coordinator =
                        directBootScheduleCoordinatorOverride
                            ?: NotificationActionDependencyResolver.resolve(context).directBootScheduleCoordinator
                    if (reminderId.isNotEmpty() && coordinator != null) {
                        runCatching { coordinator.markReminderCompleted(reminderId = reminderId) }
                    }
                    if (notificationId > 0) {
                        runCatching { NotificationManagerCompat.from(context).cancel(notificationId) }
                    }
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    private fun handleRetryScheduledSms(
        context: Context,
        intent: Intent,
    ) {
        val scheduleUuid = intent.getStringExtra(NotificationActionContract.EXTRA_SCHEDULE_UUID)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        val pendingResult = goAsync()

        lastAsyncJob =
            receiverScope.launch {
                try {
                    if (!isUserUnlocked(context) || isAppLockedAfterHydration(context)) return@launch
                    val radioDispatcher =
                        scheduledSmsRadioDispatcherOverride
                            ?: NotificationActionDependencyResolver.resolve(context).scheduledSmsRadioDispatcher
                    if (scheduleUuid.isNotEmpty() && radioDispatcher != null) {
                        runCatching { radioDispatcher.retryFailedParts(scheduleUuid = scheduleUuid) }
                    }
                    if (notificationId > 0) {
                        runCatching { NotificationManagerCompat.from(context).cancel(notificationId) }
                    }
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    private fun copySensitiveCodeToClipboard(
        context: Context,
        code: String,
    ) {
        val clipboardManager = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(OTP_CLIP_LABEL, code)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras =
                PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
        }
        clipboardManager.setPrimaryClip(clip)
    }

    companion object {
        private const val OTP_CLIP_LABEL = "Verification code"
        const val DEFAULT_REMINDER_SNOOZE_MILLIS = 60L * 60L * 1000L
    }
}
