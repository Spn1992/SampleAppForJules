package com.mysmsapp.privatesms.core.telephony.manifest

import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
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
import com.mysmsapp.privatesms.core.telephony.InboundPduCoordinator
import com.mysmsapp.privatesms.core.telephony.OutboundSmsCoordinator
import com.mysmsapp.privatesms.core.telephony.SmsIntentPayloadParser
import com.mysmsapp.privatesms.core.telephony.SubscriptionIdExtractor
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyWorkersEntryPoint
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
 * Journals raw carrier PDUs into SQLCipher (`inbound_pdu_journal`) inside [goAsync]
 * before acknowledging completion, writes to `Telephony.Sms.Inbox.CONTENT_URI`, purges
 * raw PDU bytes upon commit, and schedules retry workers on transient provider errors.
 */
class SmsDeliverReceiver(
    var accessGuardOverride: TelephonyAccessGuard? = null,
    private val persistenceHandlerOverride: InboundSmsPersistenceHandler? = null,
    private val asyncDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BroadcastReceiver() {

    constructor() : this(
        accessGuardOverride = null,
        persistenceHandlerOverride = null,
        asyncDispatcher = Dispatchers.IO,
    )

    var inboundPduCoordinatorOverride: InboundPduCoordinator? = null
    var dispatcherOverride: CoroutineDispatcher? = null

    @Volatile
    var lastAsyncJob: Job? = null

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return

        val appContext = context.applicationContext ?: context
        val workersEntryPoint = if (appContext is GeneratedComponentManagerHolder) {
            runCatching {
                EntryPointAccessors.fromApplication(
                    appContext,
                    TelephonyWorkersEntryPoint::class.java,
                )
            }.getOrNull()
        } else {
            null
        }

        // Direct persistence handler path (used when explicitly overridden or when Hilt graph is absent)
        if (persistenceHandlerOverride != null || (inboundPduCoordinatorOverride == null && workersEntryPoint == null)) {
            val resolved = if (accessGuardOverride != null && persistenceHandlerOverride != null) {
                null
            } else {
                TelephonyCustodyDependencyResolver.resolve(context)
            }
            val guard = accessGuardOverride ?: resolved!!.accessGuard
            if (!guard.canAcceptInboundCustody()) return

            val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
                ?.filterNotNull()
                ?.toTypedArray()
                ?: return
            if (messages.isEmpty()) return

            val subId = SubscriptionIdExtractor.extractSubId(intent)
            val handler = persistenceHandlerOverride ?: resolved!!.inboundSmsHandler
            val pendingResult = goAsync()
            val dispatcher = dispatcherOverride ?: asyncDispatcher

            lastAsyncJob = CoroutineScope(SupervisorJob() + dispatcher).launch {
                try {
                    handler.persistInboundSms(
                        messages = messages,
                        subId = subId,
                    )
                } finally {
                    pendingResult?.finish()
                }
            }
            return
        }

        val guard = accessGuardOverride ?: workersEntryPoint?.accessGuard() ?: return
        if (!guard.canAcceptInboundCarrierCustody()) return
        val coordinator = inboundPduCoordinatorOverride ?: workersEntryPoint?.inboundPduCoordinator() ?: return

        val pendingResult = goAsync()
        val dispatcher = dispatcherOverride ?: asyncDispatcher
        lastAsyncJob = CoroutineScope(SupervisorJob() + dispatcher).launch {
            try {
                coordinator.handleSmsDeliverIntent(intent)
            } finally {
                pendingResult?.finish()
            }
        }
    }
}

/**
 * Required default-SMS `WAP_PUSH_DELIVER` receiver for MMS (`SPEC.md` Section 4.1).
 *
 * Journals raw OMA MMS `NotificationInd` payloads into SQLCipher (`inbound_pdu_journal`)
 * inside [goAsync] before acknowledging completion, persists to `Telephony.Mms.CONTENT_URI`,
 * purges raw PDU bytes upon commit, and downloads or schedules MMS retries.
 */
class WapPushDeliverReceiver(
    var accessGuardOverride: TelephonyAccessGuard? = null,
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
    var inboundPduCoordinatorOverride: InboundPduCoordinator? = null
    var dispatcherOverride: CoroutineDispatcher? = null

    private val receiverScope = CoroutineScope(SupervisorJob() + asyncDispatcher)

    @Volatile
    var lastAsyncJob: Job? = null

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        val mimeType = intent.type
        if (mimeType != null && !mimeType.equals(MMS_WAP_PUSH_MIME_TYPE, ignoreCase = true)) {
            return
        }

        val pduBytes = intent.getByteArrayExtra(EXTRA_WAP_PUSH_DATA) ?: return
        if (pduBytes.isEmpty()) return

        val subId = SubscriptionIdExtractor.extractSubId(intent)

        val injectedTransportCoordinator = mmsTransportCoordinator
        if (persistenceHandlerOverride == null && injectedTransportCoordinator != null) {
            val guard = accessGuard
                ?: accessGuardOverride
                ?: TelephonyCustodyDependencyResolver.resolve(context).accessGuard
            if (!guard.canAcceptInboundCustody()) {
                return
            }
            injectedTransportCoordinator.handleInboundWapPush(
                rawPduBytes = pduBytes,
                subscriptionId = subId,
            )
            return
        }

        val appContext = context.applicationContext ?: context
        val workersEntryPoint = if (appContext is GeneratedComponentManagerHolder) {
            runCatching {
                EntryPointAccessors.fromApplication(
                    appContext,
                    TelephonyWorkersEntryPoint::class.java,
                )
            }.getOrNull()
        } else {
            null
        }

        val pduCoordinator = inboundPduCoordinatorOverride
            ?: if (persistenceHandlerOverride == null) workersEntryPoint?.inboundPduCoordinator() else null

        if (persistenceHandlerOverride == null && pduCoordinator != null) {
            val guard = accessGuard ?: accessGuardOverride ?: workersEntryPoint?.accessGuard() ?: return
            if (!guard.canAcceptInboundCarrierCustody()) return

            val pendingResult = goAsync()
            val dispatcher = dispatcherOverride ?: asyncDispatcher
            lastAsyncJob = CoroutineScope(SupervisorJob() + dispatcher).launch {
                try {
                    pduCoordinator.handleWapPushDeliverIntent(intent)
                } finally {
                    pendingResult?.finish()
                }
            }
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
        val dispatcher = dispatcherOverride ?: asyncDispatcher
        lastAsyncJob = CoroutineScope(SupervisorJob() + dispatcher).launch {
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
 * quick replies. Queues quick-reply sends durably in `outbound_queue` and dispatches via `SmsManager`.
 */
class HeadlessSmsSendService(
    var accessGuardOverride: TelephonyAccessGuard? = null,
    private val outboundHandlerOverride: OutboundSmsCustodyHandler? = null,
    private val serviceDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Service() {

    constructor() : this(
        accessGuardOverride = null,
        outboundHandlerOverride = null,
        serviceDispatcher = Dispatchers.IO,
    )

    var outboundSmsCoordinatorOverride: OutboundSmsCoordinator? = null
    var dispatcherOverride: CoroutineDispatcher? = null

    @Volatile
    var lastAsyncJob: Job? = null

    @Volatile
    internal var lastSendJob: Job? = null
        private set

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != TelephonyManager.ACTION_RESPOND_VIA_MESSAGE) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val appContext = if (baseContext != null) applicationContext ?: this else null
        val workersEntryPoint = if (appContext is GeneratedComponentManagerHolder) {
            runCatching {
                EntryPointAccessors.fromApplication(
                    appContext,
                    TelephonyWorkersEntryPoint::class.java,
                )
            }.getOrNull()
        } else {
            null
        }

        if (outboundHandlerOverride != null || (outboundSmsCoordinatorOverride == null && workersEntryPoint == null)) {
            val resolved = if (accessGuardOverride != null && outboundHandlerOverride != null) {
                null
            } else {
                appContext?.let { TelephonyCustodyDependencyResolver.resolve(it) }
            }
            val guard = accessGuardOverride ?: resolved?.accessGuard
            if (guard == null || !guard.canAcceptInboundCustody()) {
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
            val dispatcher = dispatcherOverride ?: serviceDispatcher

            val job = CoroutineScope(SupervisorJob() + dispatcher).launch {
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
            lastAsyncJob = job
            lastSendJob = job
            return START_NOT_STICKY
        }

        val guard = accessGuardOverride ?: workersEntryPoint?.accessGuard()
        val coordinator = outboundSmsCoordinatorOverride ?: workersEntryPoint?.outboundSmsCoordinator()
        if (guard == null || !guard.canAcceptInboundCarrierCustody() || coordinator == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val payload = SmsIntentPayloadParser.parse(intent)
        if (payload == null || payload.recipients.isEmpty() || payload.bodyText.isBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val dispatcher = dispatcherOverride ?: serviceDispatcher
        val job = CoroutineScope(SupervisorJob() + dispatcher).launch {
            try {
                coordinator.enqueueAndSend(
                    recipients = payload.recipients,
                    messageBody = payload.bodyText,
                    subscriptionId = payload.subscriptionId,
                    sourceAction = SOURCE_RESPOND_VIA_MESSAGE,
                )
            } finally {
                stopSelf(startId)
            }
        }
        lastAsyncJob = job
        lastSendJob = job
        return START_NOT_STICKY
    }

    companion object {
        const val SOURCE_RESPOND_VIA_MESSAGE = "RESPOND_VIA_MESSAGE"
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
