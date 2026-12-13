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
import android.telephony.SubscriptionManager
import androidx.core.app.RemoteInput
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleDao
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.AndroidSmsRoleController
import com.mysmsapp.privatesms.core.telephony.AndroidTelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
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
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dagger.hilt.internal.GeneratedComponentManagerHolder
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface NotificationActionEntryPoint {
    fun outboundSmsCustodyHandler(): OutboundSmsCustodyHandler
    fun telephonyThreadRepository(): TelephonyThreadRepository
    fun smsNotificationDispatcher(): SmsNotificationDispatcher
    fun vaultTrashStateMachine(): VaultTrashStateMachine
    fun vaultTrashDao(): VaultTrashDao
    fun telephonySyncReconciler(): TelephonySyncReconciler
    fun scopedMoveRuleDao(): ScopedMoveRuleDao
    fun directBootScheduleCoordinator(): DirectBootScheduleCoordinator
    fun scheduleNotificationHelper(): ScheduleNotificationHelper
}

private data class ResolvedNotificationActionDependencies(
    val outboundSmsHandler: OutboundSmsCustodyHandler,
    val threadRepository: TelephonyThreadRepository,
    val notificationDispatcher: SmsNotificationDispatcher,
    val vaultTrashStateMachine: VaultTrashStateMachine? = null,
    val vaultTrashDao: VaultTrashDao? = null,
    val telephonySyncReconciler: TelephonySyncReconciler? = null,
    val scopedMoveRuleDao: ScopedMoveRuleDao? = null,
    val scheduleCoordinator: DirectBootScheduleCoordinator? = null,
    val scheduleNotificationHelper: ScheduleNotificationHelper? = null,
)

private object NotificationActionDependencyResolver {
    fun resolve(context: Context): ResolvedNotificationActionDependencies {
        val appContext = context.applicationContext ?: context
        if (appContext is GeneratedComponentManagerHolder) {
            val ep = EntryPointAccessors.fromApplication(
                appContext,
                NotificationActionEntryPoint::class.java,
            )
            return ResolvedNotificationActionDependencies(
                outboundSmsHandler = ep.outboundSmsCustodyHandler(),
                threadRepository = ep.telephonyThreadRepository(),
                notificationDispatcher = ep.smsNotificationDispatcher(),
                vaultTrashStateMachine = runCatching { ep.vaultTrashStateMachine() }.getOrNull(),
                vaultTrashDao = runCatching { ep.vaultTrashDao() }.getOrNull(),
                telephonySyncReconciler = runCatching { ep.telephonySyncReconciler() }.getOrNull(),
                scopedMoveRuleDao = runCatching { ep.scopedMoveRuleDao() }.getOrNull(),
                scheduleCoordinator = runCatching { ep.directBootScheduleCoordinator() }.getOrNull(),
                scheduleNotificationHelper = runCatching { ep.scheduleNotificationHelper() }.getOrNull(),
            )
        }
        val onboardingStore = DataStoreOnboardingStateStore(appContext)
        val roleController = AndroidSmsRoleController(appContext)
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val counter = ContentResolverTelephonyInboxCounter(appContext, guard)
        val threadLoader = ContentResolverTelephonyInboxThreadLoader(appContext, guard)
        val sorter: BackgroundInboxSorter = DefaultBackgroundInboxSorter(
            onboardingStateStore = onboardingStore,
            smsRoleController = roleController,
            accessGuard = guard,
            inboxCounter = counter,
            threadLoader = threadLoader,
        )
        val notifications = AndroidSmsNotificationDispatcher(appContext)
        val transport = AndroidSmsTransportGateway(appContext)
        return ResolvedNotificationActionDependencies(
            outboundSmsHandler = OutboundSmsCustodyHandler(
                context = appContext,
                smsTransportGateway = transport,
                notificationDispatcher = notifications,
                backgroundInboxSorter = sorter,
            ),
            threadRepository = AndroidTelephonyThreadRepository(
                context = appContext,
                accessGuard = guard,
                backgroundInboxSorter = sorter,
            ),
            notificationDispatcher = notifications,
            scheduleNotificationHelper = ScheduleNotificationHelper(appContext),
        )
    }
}

data class NotificationActionTestOverrides(
    val vaultTrashStateMachine: VaultTrashStateMachine? = null,
    val vaultTrashDao: VaultTrashDao? = null,
    val telephonySyncReconciler: TelephonySyncReconciler? = null,
    val scopedMoveRuleDao: ScopedMoveRuleDao? = null,
    val scheduleCoordinator: DirectBootScheduleCoordinator? = null,
    val scheduleNotificationHelper: ScheduleNotificationHelper? = null,
)

/**
 * Non-exported notification quick-action receiver handling inline Reply (`RemoteInput`),
 * Mark as read, Copy OTP, Copy & Delete (via 30-day Recycle Bin), Block sender, and
 * Reminder Snooze / Mark done broadcasts via `goAsync()`.
 */
class NotificationActionReceiver(
    private val outboundSmsHandlerOverride: OutboundSmsCustodyHandler? = null,
    private val threadRepositoryOverride: TelephonyThreadRepository? = null,
    private val notificationDispatcherOverride: SmsNotificationDispatcher? = null,
    private val extraOverrides: NotificationActionTestOverrides = NotificationActionTestOverrides(),
    private val asyncDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BroadcastReceiver() {

    constructor() : this(
        outboundSmsHandlerOverride = null,
        threadRepositoryOverride = null,
        notificationDispatcherOverride = null,
        extraOverrides = NotificationActionTestOverrides(),
        asyncDispatcher = Dispatchers.IO,
    )

    private val receiverScope = CoroutineScope(SupervisorJob() + asyncDispatcher)

    @Volatile
    internal var lastAsyncJob: Job? = null
        private set

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            NotificationActionContract.ACTION_REPLY -> handleReply(context, intent)
            NotificationActionContract.ACTION_MARK_AS_READ -> handleMarkAsRead(context, intent)
            NotificationActionContract.ACTION_COPY_OTP -> handleCopyOtp(context, intent)
            NotificationActionContract.ACTION_COPY_AND_DELETE_OTP -> handleCopyAndDeleteOtp(context, intent)
            NotificationActionContract.ACTION_BLOCK_SENDER -> handleBlockSender(context, intent)
            NotificationActionContract.ACTION_REMINDER_SNOOZE -> handleReminderSnooze(context, intent)
            NotificationActionContract.ACTION_REMINDER_MARK_DONE -> handleReminderMarkDone(context, intent)
        }
    }

    private fun handleReply(context: Context, intent: Intent) {
        val replyText = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(NotificationActionContract.KEY_TEXT_REPLY)
            ?.toString()
            ?.trim()
            .orEmpty()
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        if (replyText.isEmpty() || sender.isEmpty()) {
            if (notificationId > 0) {
                val dispatcher = notificationDispatcherOverride
                    ?: NotificationActionDependencyResolver.resolve(context).notificationDispatcher
                dispatcher.cancelThreadNotification(notificationId)
            }
            return
        }

        val threadId = intent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
        val subId = intent.getIntExtra(
            NotificationActionContract.EXTRA_SUB_ID,
            SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        )

        val resolved = if (outboundSmsHandlerOverride != null && notificationDispatcherOverride != null) {
            null
        } else {
            NotificationActionDependencyResolver.resolve(context)
        }
        val outboundHandler = outboundSmsHandlerOverride ?: resolved!!.outboundSmsHandler
        val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
        val pendingResult = goAsync()

        lastAsyncJob = receiverScope.launch {
            try {
                val result = outboundHandler.sendAndPersistSms(
                    recipients = listOf(sender),
                    body = replyText,
                    subId = subId,
                )
                if (notificationId > 0) {
                    if (result is OutboundSmsResult.Sent) {
                        dispatcher.appendInlineReply(
                            notificationId = notificationId,
                            sender = sender,
                            replyText = replyText,
                            threadId = threadId.takeIf { it > 0L },
                            subId = subId,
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

    private fun handleMarkAsRead(context: Context, intent: Intent) {
        val threadId = intent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)

        val resolved = if (threadRepositoryOverride != null && notificationDispatcherOverride != null) {
            null
        } else {
            NotificationActionDependencyResolver.resolve(context)
        }
        val threadRepo = threadRepositoryOverride ?: resolved!!.threadRepository
        val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
        val pendingResult = goAsync()

        lastAsyncJob = receiverScope.launch {
            try {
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

    private fun handleCopyOtp(context: Context, intent: Intent) {
        val verificationCode = intent.getStringExtra(NotificationActionContract.EXTRA_OTP_CODE)
            ?.trim()
            .orEmpty()
        if (verificationCode.isEmpty()) return

        copySensitiveCodeToClipboard(context = context, code = verificationCode)

        val threadId = intent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)

        val resolved = if (threadRepositoryOverride != null && notificationDispatcherOverride != null) {
            null
        } else {
            NotificationActionDependencyResolver.resolve(context)
        }
        val threadRepo = threadRepositoryOverride ?: resolved!!.threadRepository
        val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
        val pendingResult = goAsync()

        lastAsyncJob = receiverScope.launch {
            try {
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

    private fun handleCopyAndDeleteOtp(context: Context, intent: Intent) {
        val verificationCode = intent.getStringExtra(NotificationActionContract.EXTRA_OTP_CODE)
            ?.trim()
            .orEmpty()
        if (verificationCode.isEmpty()) return

        copySensitiveCodeToClipboard(context = context, code = verificationCode)

        val threadId = intent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val messageUri = intent.getStringExtra(NotificationActionContract.EXTRA_MESSAGE_URI)?.trim()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)

        val resolved = resolveIfMissingForTrash(context)
        val threadRepo = threadRepositoryOverride ?: resolved?.threadRepository
        val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
        val pendingResult = goAsync()

        lastAsyncJob = receiverScope.launch {
            try {
                moveOtpMessageToTrash(
                    resolved = resolved,
                    messageUri = messageUri,
                    threadId = threadId,
                    sender = sender,
                )
                runCatching {
                    threadRepo?.markThreadAsRead(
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

    private fun resolveIfMissingForTrash(context: Context): ResolvedNotificationActionDependencies? {
        val allProvided = threadRepositoryOverride != null &&
            notificationDispatcherOverride != null &&
            extraOverrides.vaultTrashStateMachine != null &&
            extraOverrides.vaultTrashDao != null
        return if (allProvided) null else NotificationActionDependencyResolver.resolve(context)
    }

    private suspend fun moveOtpMessageToTrash(
        resolved: ResolvedNotificationActionDependencies?,
        messageUri: String?,
        threadId: Long,
        sender: String,
    ) {
        val stateMachine = extraOverrides.vaultTrashStateMachine ?: resolved?.vaultTrashStateMachine
        val dao = extraOverrides.vaultTrashDao ?: resolved?.vaultTrashDao
        val reconciler = extraOverrides.telephonySyncReconciler ?: resolved?.telephonySyncReconciler
        if (stateMachine == null || dao == null) return
        runCatching { reconciler?.reconcileWithProvider() }
        val targetMetaId = resolveMessageMetaIdForTrash(
            dao = dao,
            messageUri = messageUri,
            threadId = threadId,
            sender = sender,
        ) ?: return
        runCatching {
            stateMachine.moveToTrash(listOf(targetMetaId))
        }
    }

    private fun handleBlockSender(context: Context, intent: Intent) {
        val sender = intent.getStringExtra(NotificationActionContract.EXTRA_SENDER)?.trim().orEmpty()
        val threadId = intent.getLongExtra(NotificationActionContract.EXTRA_THREAD_ID, -1L)
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        if (sender.isEmpty()) return

        val needsResolution = extraOverrides.scopedMoveRuleDao == null ||
            threadRepositoryOverride == null ||
            notificationDispatcherOverride == null
        val resolved = if (needsResolution) NotificationActionDependencyResolver.resolve(context) else null
        val ruleDao = extraOverrides.scopedMoveRuleDao ?: resolved?.scopedMoveRuleDao
        val threadRepo = threadRepositoryOverride ?: resolved?.threadRepository
        val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
        val pendingResult = goAsync()

        lastAsyncJob = receiverScope.launch {
            try {
                if (ruleDao != null) {
                    val header = TraiHeaderParser.parse(sender)
                    val normalizedSender = header.normalizedSender.ifBlank { sender.uppercase(Locale.ROOT) }
                    val nowMs = System.currentTimeMillis()
                    val rule = ScopedMoveRule(
                        ruleId = "rule_block_${normalizedSender.lowercase(Locale.ROOT)}",
                        normalizedSender = normalizedSender,
                        displaySender = header.rawSender.ifBlank { sender },
                        scope = RuleScope.ALL_NON_OTP,
                        targetCategory = SmsCategory.SPAM,
                        customFolderName = null,
                        normalizedTemplateHash = "",
                        intentLabels = emptySet(),
                        createdAtEpochMs = nowMs,
                        updatedAtEpochMs = nowMs,
                    )
                    runCatching {
                        ruleDao.upsertRule(ScopedMoveRuleEntity.fromModel(rule))
                    }
                }
                runCatching {
                    threadRepo?.markThreadAsRead(
                        threadId = threadId,
                        fallbackAddress = sender,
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

    private fun handleReminderSnooze(context: Context, intent: Intent) {
        val scheduleId = intent.getStringExtra(NotificationActionContract.EXTRA_REMINDER_SCHEDULE_ID)
            ?.trim()
            .orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        if (scheduleId.isEmpty()) return

        val needsResolution = extraOverrides.scheduleCoordinator == null ||
            extraOverrides.scheduleNotificationHelper == null
        val resolved = if (needsResolution) NotificationActionDependencyResolver.resolve(context) else null
        val coordinator = extraOverrides.scheduleCoordinator ?: resolved?.scheduleCoordinator
        val helper = extraOverrides.scheduleNotificationHelper ?: resolved?.scheduleNotificationHelper
        val pendingResult = goAsync()

        lastAsyncJob = receiverScope.launch {
            try {
                runCatching { coordinator?.snoozeReminder(scheduleId = scheduleId) }
                if (notificationId > 0) {
                    helper?.cancelNotification(notificationId)
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private fun handleReminderMarkDone(context: Context, intent: Intent) {
        val scheduleId = intent.getStringExtra(NotificationActionContract.EXTRA_REMINDER_SCHEDULE_ID)
            ?.trim()
            .orEmpty()
        val notificationId = intent.getIntExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, -1)
        if (scheduleId.isEmpty()) return

        val needsResolution = extraOverrides.scheduleCoordinator == null ||
            extraOverrides.scheduleNotificationHelper == null
        val resolved = if (needsResolution) NotificationActionDependencyResolver.resolve(context) else null
        val coordinator = extraOverrides.scheduleCoordinator ?: resolved?.scheduleCoordinator
        val helper = extraOverrides.scheduleNotificationHelper ?: resolved?.scheduleNotificationHelper
        val pendingResult = goAsync()

        lastAsyncJob = receiverScope.launch {
            try {
                runCatching { coordinator?.markReminderDone(scheduleId = scheduleId) }
                if (notificationId > 0) {
                    helper?.cancelNotification(notificationId)
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }
}

private suspend fun resolveMessageMetaIdForTrash(
    dao: VaultTrashDao,
    messageUri: String?,
    threadId: Long,
    sender: String,
): Long? {
    if (!messageUri.isNullOrBlank()) {
        val parsedId = runCatching { ContentUris.parseId(Uri.parse(messageUri)) }
            .getOrNull()
            ?.takeIf { it > 0L }
        if (parsedId != null) {
            val protocol = if (messageUri.contains("/mms", ignoreCase = true)) {
                MessageProtocol.MMS
            } else {
                MessageProtocol.SMS
            }
            val exact = dao.findByProviderMessage(protocol, parsedId)
            if (exact != null && exact.storageState == MessageStorageState.PROVIDER_BACKED) {
                return exact.messageMetaId
            }
        }
    }
    val activeMessages = dao.getMessagesByState(MessageStorageState.PROVIDER_BACKED)
    val byThreadOrSender = activeMessages.firstOrNull { meta ->
        (threadId > 0L && meta.threadId == threadId) ||
            (sender.isNotBlank() && meta.address.equals(sender, ignoreCase = true))
    }
    return byThreadOrSender?.messageMetaId
}

private fun copySensitiveCodeToClipboard(context: Context, code: String) {
    val clipboardManager = context.getSystemService(ClipboardManager::class.java) ?: return
    val clip = ClipData.newPlainText(OTP_CLIP_LABEL, code)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clipboardManager.setPrimaryClip(clip)
}

private const val OTP_CLIP_LABEL = "Verification code"
