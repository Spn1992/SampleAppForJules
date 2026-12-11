package com.mysmsapp.privatesms.core.telephony.manifest

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.provider.Settings
import android.provider.Telephony
import android.telephony.TelephonyManager
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.AndroidSmsRoleController
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ComposeSmsUriParser
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyInboxThreadLoader
import com.mysmsapp.privatesms.core.telephony.DataStoreOnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsPersistenceCapability
import com.mysmsapp.privatesms.core.telephony.SubscriptionIdExtractor
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.custody.AndroidSmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.InboundSmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SystemMobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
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
interface TelephonyManifestEntryPoint {
    fun accessGuard(): TelephonyAccessGuard
    fun inboundSmsPersistenceHandler(): InboundSmsPersistenceHandler
    fun inboundMmsPersistenceHandler(): InboundMmsPersistenceHandler
    fun outboundSmsCustodyHandler(): OutboundSmsCustodyHandler
    fun mmsTransportCoordinator(): MmsTransportCoordinator
}

internal data class ResolvedTelephonyCustodyDependencies(
    val accessGuard: TelephonyAccessGuard,
    val inboundSmsHandler: InboundSmsPersistenceHandler,
    val inboundMmsHandler: InboundMmsPersistenceHandler,
    val outboundSmsHandler: OutboundSmsCustodyHandler,
    val mmsTransportCoordinator: MmsTransportCoordinator? = null,
)

internal object TelephonyCustodyDependencyResolver {
    fun resolve(context: Context): ResolvedTelephonyCustodyDependencies {
        val appContext = context.applicationContext ?: context
        if (appContext is GeneratedComponentManagerHolder) {
            val ep = EntryPointAccessors.fromApplication(
                appContext,
                TelephonyManifestEntryPoint::class.java,
            )
            return ResolvedTelephonyCustodyDependencies(
                accessGuard = ep.accessGuard(),
                inboundSmsHandler = ep.inboundSmsPersistenceHandler(),
                inboundMmsHandler = ep.inboundMmsPersistenceHandler(),
                outboundSmsHandler = ep.outboundSmsCustodyHandler(),
                mmsTransportCoordinator = ep.mmsTransportCoordinator(),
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
        val mobileDataChecker = SystemMobileDataAvailabilityChecker(appContext)
        return ResolvedTelephonyCustodyDependencies(
            accessGuard = guard,
            inboundSmsHandler = InboundSmsPersistenceHandler(
                context = appContext,
                notificationDispatcher = notifications,
                backgroundInboxSorter = sorter,
            ),
            inboundMmsHandler = InboundMmsPersistenceHandler(
                context = appContext,
                smsTransportGateway = transport,
                mobileDataChecker = mobileDataChecker,
                notificationDispatcher = notifications,
                backgroundInboxSorter = sorter,
            ),
            outboundSmsHandler = OutboundSmsCustodyHandler(
                context = appContext,
                smsTransportGateway = transport,
                notificationDispatcher = notifications,
                providerStore = com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore(
                    context = appContext,
                    backgroundInboxSorter = sorter,
                ),
                smsRoleController = roleController,
            ),
        )
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TelephonyReceiverEntryPoint {
    fun accessGuard(): TelephonyAccessGuard
    fun mmsTransportCoordinator(): MmsTransportCoordinator
}

/**
 * Required default-SMS `SMS_DELIVER` receiver (`SPEC.md` Section 4.1).
 *
 * Disabled in `AndroidManifest.xml` while `SmsPersistenceCapability.IS_ENABLED` is `false`.
 * - When `SmsPersistenceCapability.isEnabled()` is `false` (and no custody overrides are injected),
 *   unconditionally performs an emergency fallback insert into [Telephony.Sms.Inbox.CONTENT_URI]
 *   without checking `isOnboardingCompletedSync()`, preventing silent carrier message loss on
 *   upgraded installs before role handoff completes.
 * - When enabled (or invoked with explicit custody handlers), uses `goAsync()` +
 *   [InboundSmsPersistenceHandler] to reassemble multipart SMS segments, preserve `sub_id` and
 *   carrier `DATE_SENT`, insert into `Telephony.Sms.Inbox.CONTENT_URI`, and post redacted
 *   notifications whenever `RoleManager.ROLE_SMS` is held.
 */
class SmsDeliverReceiver(
    private val accessGuardOverride: TelephonyAccessGuard? = null,
    private val persistenceHandlerOverride: InboundSmsPersistenceHandler? = null,
    private val asyncDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BroadcastReceiver() {

    constructor() : this(
        accessGuardOverride = null,
        persistenceHandlerOverride = null,
        asyncDispatcher = Dispatchers.IO,
    )

    private val receiverScope = CoroutineScope(SupervisorJob() + asyncDispatcher)

    @Volatile
    internal var lastAsyncJob: Job? = null
        private set

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return

        val useFullCustody = SmsPersistenceCapability.isEnabled() || persistenceHandlerOverride != null
        if (!useFullCustody) {
            performEmergencyInboxFallback(context, intent)
            return
        }

        val resolved = if (accessGuardOverride != null && persistenceHandlerOverride != null) {
            null
        } else {
            TelephonyCustodyDependencyResolver.resolve(context)
        }
        val guard = accessGuardOverride ?: resolved!!.accessGuard
        if (!guard.canAcceptInboundCustody()) {
            return
        }

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
            ?.filterNotNull()
            ?.toTypedArray()
            ?: return
        if (messages.isEmpty()) return

        val subId = SubscriptionIdExtractor.extractSubId(intent)
        val handler = persistenceHandlerOverride ?: resolved!!.inboundSmsHandler
        val pendingResult = goAsync()

        lastAsyncJob = receiverScope.launch {
            try {
                handler.persistInboundSms(
                    messages = messages,
                    subId = subId,
                )
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private fun performEmergencyInboxFallback(context: Context, intent: Intent) {
        val messages = runCatching {
            Telephony.Sms.Intents.getMessagesFromIntent(intent)
        }.getOrNull().orEmpty().filterNotNull()

        if (messages.isEmpty()) return

        val validParts = messages.filter { part ->
            runCatching {
                part.displayOriginatingAddress != null ||
                    part.originatingAddress != null ||
                    part.displayMessageBody != null ||
                    part.messageBody != null
            }.getOrDefault(false)
        }
        if (validParts.isEmpty()) return

        val first = validParts.first()
        val address = validParts.firstNotNullOfOrNull { part ->
            runCatching { part.displayOriginatingAddress ?: part.originatingAddress }.getOrNull()
        }.orEmpty()
        val body = buildString {
            validParts.forEach { part ->
                append(runCatching { part.displayMessageBody ?: part.messageBody }.getOrNull().orEmpty())
            }
        }
        val receivedAtMs = System.currentTimeMillis()
        val sentAtMs = runCatching { first.timestampMillis }.getOrDefault(0L)
            .takeIf { it > 0L } ?: receivedAtMs

        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, receivedAtMs)
            put(Telephony.Sms.DATE_SENT, sentAtMs)
            put(Telephony.Sms.READ, 0)
            put(Telephony.Sms.SEEN, 0)
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
            put(Telephony.Sms.PROTOCOL, runCatching { first.protocolIdentifier }.getOrDefault(0))
            put(
                Telephony.Sms.REPLY_PATH_PRESENT,
                if (runCatching { first.isReplyPathPresent }.getOrDefault(false)) 1 else 0,
            )
            runCatching { first.serviceCenterAddress }.getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?.let { put(Telephony.Sms.SERVICE_CENTER, it) }
            runCatching { first.pseudoSubject }.getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?.let { put(Telephony.Sms.SUBJECT, it) }
            extractSubscriptionId(intent)?.let { subId ->
                put(Telephony.Sms.SUBSCRIPTION_ID, subId)
            }
        }

        try {
            context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
        } catch (_: SecurityException) {
            // Best-effort emergency fallback; never log SMS content or sender PII.
        } catch (_: IllegalArgumentException) {
            // Provider unavailable on stripped headless environments.
        }
    }

    private fun extractSubscriptionId(intent: Intent): Int? {
        val indexKey = "android.telephony.extra.SUBSCRIPTION_INDEX"
        if (intent.hasExtra(indexKey)) {
            val subId = intent.getIntExtra(indexKey, -1)
            if (subId >= 0) return subId
        }
        if (intent.hasExtra("subscription")) {
            val subId = intent.getIntExtra("subscription", -1)
            if (subId >= 0) return subId
        }
        return null
    }
}

/**
 * Required default-SMS `WAP_PUSH_DELIVER` receiver for MMS (`SPEC.md` Section 4.1).
 *
 * Disabled in `AndroidManifest.xml` while `SmsPersistenceCapability.IS_ENABLED` is `false`.
 * When enabled (or invoked with explicit custody handlers), parses OMA MMS `NotificationInd`
 * (`0x82`) headers, writes second-scaled metadata and sender `addr` rows to `content://mms`,
 * and triggers `SmsManager.downloadMultimediaMessage` (recording a retryable download status
 * when mobile data is unavailable).
 */
class WapPushDeliverReceiver(
    private val accessGuardOverride: TelephonyAccessGuard? = null,
    private val persistenceHandlerOverride: InboundMmsPersistenceHandler? = null,
    private val asyncDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BroadcastReceiver() {

    constructor() : this(
        accessGuardOverride = null,
        persistenceHandlerOverride = null,
        asyncDispatcher = Dispatchers.IO,
    )

    var accessGuard: TelephonyAccessGuard? = null
    var mmsTransportCoordinator: MmsTransportCoordinator? = null

    private val receiverScope = CoroutineScope(SupervisorJob() + asyncDispatcher)

    @Volatile
    internal var lastAsyncJob: Job? = null
        private set

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        val useFullCustody = SmsPersistenceCapability.isEnabled() ||
            persistenceHandlerOverride != null ||
            mmsTransportCoordinator != null
        if (!useFullCustody) return

        val mimeType = intent.type
        if (mimeType != null && !mimeType.equals(MMS_WAP_PUSH_MIME_TYPE, ignoreCase = true)) {
            return
        }

        val pduBytes = intent.getByteArrayExtra(EXTRA_WAP_PUSH_DATA) ?: return
        if (pduBytes.isEmpty()) return

        val subId = SubscriptionIdExtractor.extractSubId(intent)

        val injectedCoordinator = mmsTransportCoordinator
        if (persistenceHandlerOverride == null && injectedCoordinator != null) {
            val guard = accessGuard ?: accessGuardOverride ?: TelephonyCustodyDependencyResolver.resolve(context).accessGuard
            if (!guard.canAcceptInboundCustody()) {
                return
            }
            injectedCoordinator.handleInboundWapPush(
                rawPduBytes = pduBytes,
                subscriptionId = subId,
            )
            return
        }

        val resolved = if ((accessGuard != null || accessGuardOverride != null) && persistenceHandlerOverride != null) {
            null
        } else {
            TelephonyCustodyDependencyResolver.resolve(context)
        }
        val guard = accessGuard ?: accessGuardOverride ?: resolved!!.accessGuard
        if (!guard.canAcceptInboundCustody()) {
            return
        }

        val resolvedCoordinator = if (persistenceHandlerOverride == null) {
            resolved?.mmsTransportCoordinator
        } else {
            null
        }
        if (resolvedCoordinator != null) {
            val pendingResult = goAsync()
            lastAsyncJob = receiverScope.launch {
                try {
                    resolvedCoordinator.handleInboundWapPush(
                        rawPduBytes = pduBytes,
                        subscriptionId = subId,
                    )
                } finally {
                    pendingResult?.finish()
                }
            }
            return
        }

        val handler = persistenceHandlerOverride ?: resolved!!.inboundMmsHandler
        val pendingResult = goAsync()

        lastAsyncJob = receiverScope.launch {
            try {
                handler.persistAndDownloadInboundMms(
                    wapPushPduBytes = pduBytes,
                    subId = subId,
                )
            } finally {
                pendingResult?.finish()
            }
        }
    }

    companion object {
        const val MMS_WAP_PUSH_MIME: String = "application/vnd.wap.mms-message"
        const val MMS_WAP_PUSH_MIME_TYPE: String = MMS_WAP_PUSH_MIME
        const val EXTRA_WAP_PUSH_DATA: String = "data"
    }
}

/**
 * Required default-SMS `RESPOND_VIA_MESSAGE` service (`SPEC.md` Section 4.1) for incoming-call
 * quick replies.
 *
 * Disabled in `AndroidManifest.xml` while `SmsPersistenceCapability.IS_ENABLED` is `false`.
 * - When `SmsPersistenceCapability.isEnabled()` is `false` (and no outbound handler override is
 *   injected), posts a visible PII-free failure notification guiding the user to restore their
 *   stock default SMS app so call quick-replies are never dropped silently.
 * - When enabled (or invoked with explicit outbound handler), dispatches via [OutboundSmsCustodyHandler].
 */
class HeadlessSmsSendService(
    private val accessGuardOverride: TelephonyAccessGuard? = null,
    private val outboundHandlerOverride: OutboundSmsCustodyHandler? = null,
    private val serviceDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Service() {

    constructor() : this(
        accessGuardOverride = null,
        outboundHandlerOverride = null,
        serviceDispatcher = Dispatchers.IO,
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + serviceDispatcher)

    @Volatile
    internal var lastSendJob: Job? = null
        private set

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val useFullCustody = SmsPersistenceCapability.isEnabled() || outboundHandlerOverride != null
        if (!useFullCustody) {
            if (intent != null) {
                postRespondViaMessageFailureNotification()
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (intent?.action != TelephonyManager.ACTION_RESPOND_VIA_MESSAGE) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val resolved = if (accessGuardOverride != null && outboundHandlerOverride != null) {
            null
        } else {
            TelephonyCustodyDependencyResolver.resolve(applicationContext ?: this)
        }
        val guard = accessGuardOverride ?: resolved!!.accessGuard
        if (!guard.canAcceptInboundCustody()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val recipients = ComposeSmsUriParser.extractRecipients(intent.data)
        val draft = ComposeSmsUriParser.parseComposeIntent(intent)
        if (recipients.isEmpty() || draft.body.isBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val subId = SubscriptionIdExtractor.extractSubId(intent)
        val outboundHandler = outboundHandlerOverride ?: resolved!!.outboundSmsHandler

        lastSendJob = serviceScope.launch {
            try {
                outboundHandler.sendAndPersistSms(
                    recipients = recipients,
                    body = draft.body,
                    subId = subId,
                )
            } finally {
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun postRespondViaMessageFailureNotification() {
        val notificationManager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_FAILED_MESSAGES,
            "Failed Messages",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Alerts when an SMS quick-reply cannot be sent during Safe Preview handoff"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        notificationManager.createNotificationChannel(channel)

        val handoffIntent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID_FAILED_QUICK_REPLY,
            handoffIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val messageText =
            "MySMSApp is in Safe Preview mode and did not send your quick-reply SMS. Tap to switch back to your default SMS app."
        val notification = Notification.Builder(this, CHANNEL_FAILED_MESSAGES)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Quick-reply SMS not sent")
            .setContentText(messageText)
            .setStyle(Notification.BigTextStyle().bigText(messageText))
            .setCategory(Notification.CATEGORY_ERROR)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        try {
            notificationManager.notify(NOTIFICATION_ID_FAILED_QUICK_REPLY, notification)
        } catch (_: SecurityException) {
            // Ignore if system blocks notification delivery without POST_NOTIFICATIONS.
        }
    }

    companion object {
        const val CHANNEL_FAILED_MESSAGES = "failed_messages"
        const val NOTIFICATION_ID_FAILED_QUICK_REPLY = 4101
    }
}

/**
 * Internal unexported receiver handling asynchronous `SmsManager.downloadMultimediaMessage`
 * completion callbacks.
 */
class MmsDownloadResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val mmsId = intent.getLongExtra(EXTRA_MMS_ID, -1L)
        if (mmsId <= 0L) return
        val stagingUri = intent.getStringExtra(EXTRA_STAGING_URI)?.let(Uri::parse)
        val deps = TelephonyCustodyDependencyResolver.resolve(context)
        if (resultCode == Activity.RESULT_OK) {
            deps.inboundMmsHandler.markMmsDownloadCompleted(mmsId, stagingUri)
        } else {
            deps.inboundMmsHandler.markMmsDownloadRetryable(mmsId)
        }
    }

    companion object {
        const val EXTRA_MMS_ID = "com.mysmsapp.privatesms.extra.MMS_ID"
        const val EXTRA_STAGING_URI = "com.mysmsapp.privatesms.extra.MMS_STAGING_URI"
    }
}

/**
 * Internal unexported receiver handling asynchronous `SmsManager` radio send completion
 * and failure callbacks for every segment of single-part and multipart outbound SMS messages.
 */
class QuickReplySendStatusReceiver(
    private val accessGuardOverride: TelephonyAccessGuard? = null,
    private val outboundHandlerOverride: OutboundSmsCustodyHandler? = null,
) : BroadcastReceiver() {

    constructor() : this(
        accessGuardOverride = null,
        outboundHandlerOverride = null,
    )

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val resolved = if (accessGuardOverride != null && outboundHandlerOverride != null) {
            null
        } else {
            TelephonyCustodyDependencyResolver.resolve(context)
        }
        val guard = accessGuardOverride ?: resolved!!.accessGuard
        if (!guard.canAcceptInboundCustody()) return

        val handler = outboundHandlerOverride ?: resolved!!.outboundSmsHandler
        val recipient = intent.getStringExtra(EXTRA_RECIPIENT).orEmpty()
        val partIndex = intent.getIntExtra(EXTRA_PART_INDEX, 0)
        val totalParts = intent.getIntExtra(EXTRA_TOTAL_PARTS, 1)

        handler.onSendStatusResult(
            smsUri = intent.data,
            recipient = recipient,
            partIndex = partIndex,
            totalParts = totalParts,
            resultCode = resultCode,
        )
    }

    companion object {
        const val EXTRA_RECIPIENT = "com.mysmsapp.privatesms.extra.SMS_RECIPIENT"
        const val EXTRA_PART_INDEX = "com.mysmsapp.privatesms.extra.SMS_PART_INDEX"
        const val EXTRA_TOTAL_PARTS = "com.mysmsapp.privatesms.extra.SMS_TOTAL_PARTS"
    }
}
