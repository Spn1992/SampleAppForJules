package com.mysmsapp.privatesms.core.telephony.notifications

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import android.telephony.SubscriptionManager
import androidx.core.app.RemoteInput
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.isWholeAppLocked
import com.mysmsapp.privatesms.core.security.KeystoreVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.core.telephony.AndroidSmsRoleController
import com.mysmsapp.privatesms.core.telephony.AndroidTelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyInboxThreadLoader
import com.mysmsapp.privatesms.core.telephony.DataStoreOnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.custody.AndroidSmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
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

@EntryPoint
@InstallIn(SingletonComponent::class)
interface NotificationActionEntryPoint {
    fun outboundSmsCustodyHandler(): OutboundSmsCustodyHandler

    fun telephonyThreadRepository(): TelephonyThreadRepository

    fun smsNotificationDispatcher(): SmsNotificationDispatcher

    fun vaultAuthSessionManager(): VaultAuthSessionManager
}

private data class ResolvedNotificationActionDependencies(
    val outboundSmsHandler: OutboundSmsCustodyHandler,
    val threadRepository: TelephonyThreadRepository,
    val notificationDispatcher: SmsNotificationDispatcher,
    val vaultAuthSessionManager: VaultAuthSessionManager,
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
        return ResolvedNotificationActionDependencies(
            outboundSmsHandler =
                OutboundSmsCustodyHandler(
                    context = appContext,
                    smsTransportGateway = transport,
                    notificationDispatcher = notifications,
                    backgroundInboxSorter = sorter,
                ),
            threadRepository =
                AndroidTelephonyThreadRepository(
                    context = appContext,
                    accessGuard = guard,
                    backgroundInboxSorter = sorter,
                ),
            notificationDispatcher = notifications,
            vaultAuthSessionManager = authSessionManager,
        )
    }
}

/**
 * Non-exported notification quick-action receiver handling inline Reply (`RemoteInput`),
 * Mark as read, and Copy OTP broadcasts via `goAsync()`.
 */
class NotificationActionReceiver(
    private val outboundSmsHandlerOverride: OutboundSmsCustodyHandler? = null,
    private val threadRepositoryOverride: TelephonyThreadRepository? = null,
    private val notificationDispatcherOverride: SmsNotificationDispatcher? = null,
    private val vaultAuthSessionManagerOverride: VaultAuthSessionManager? = null,
    private val asyncDispatcher: CoroutineDispatcher = Dispatchers.IO,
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
        }
    }

    private suspend fun isAppLockedAfterHydration(context: Context): Boolean {
        val authSessionManager =
            vaultAuthSessionManagerOverride
                ?: NotificationActionDependencyResolver.resolveAuthSessionManager(context)
        authSessionManager.awaitHydration()
        return authSessionManager.isWholeAppLocked()
    }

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
                    if (isAppLockedAfterHydration(context)) return@launch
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
                        if (outboundSmsHandlerOverride != null && notificationDispatcherOverride != null) {
                            null
                        } else {
                            NotificationActionDependencyResolver.resolve(context)
                        }
                    val outboundHandler = outboundSmsHandlerOverride ?: resolved!!.outboundSmsHandler
                    val dispatcher = notificationDispatcherOverride ?: resolved!!.notificationDispatcher
                    val result =
                        outboundHandler.sendAndPersistSms(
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
                    if (isAppLockedAfterHydration(context)) return@launch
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
                    if (isAppLockedAfterHydration(context)) return@launch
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
    }
}
