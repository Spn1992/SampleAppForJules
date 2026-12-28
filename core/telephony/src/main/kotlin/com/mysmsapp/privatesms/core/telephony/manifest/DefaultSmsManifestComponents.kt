package com.mysmsapp.privatesms.core.telephony.manifest

import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.provider.Telephony
import android.telephony.SmsMessage
import android.telephony.TelephonyManager
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.AndroidTelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ComposeSmsUriParser
import com.mysmsapp.privatesms.core.telephony.OutboundSmsSignatureApplier
import com.mysmsapp.privatesms.core.telephony.SubscriptionIdExtractor
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyReceiverFallbackFactory
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.custody.CellularRoamingChecker
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.InboundSmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SystemCellularRoamingChecker
import com.mysmsapp.privatesms.core.telephony.custody.SystemMobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.custody.VaultSmsUriContract
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TelephonyManifestEntryPoint {
    fun accessGuardLazy(): dagger.Lazy<TelephonyAccessGuard>

    fun inboundSmsPersistenceHandlerLazy(): dagger.Lazy<InboundSmsPersistenceHandler>

    fun inboundMmsPersistenceHandlerLazy(): dagger.Lazy<InboundMmsPersistenceHandler>

    fun outboundSmsCustodyHandlerLazy(): dagger.Lazy<OutboundSmsCustodyHandler>

    fun mmsTransportCoordinatorLazy(): dagger.Lazy<MmsTransportCoordinator>

    fun preferenceReaderLazy(): dagger.Lazy<TelephonyMetadataPreferenceReader>

    fun cellularRoamingCheckerLazy(): dagger.Lazy<CellularRoamingChecker>

    fun appMetadataDaoLazy(): dagger.Lazy<AppMetadataDao>

    fun activeSimProviderLazy(): dagger.Lazy<ActiveSimProvider>

    fun telephonyThreadRepositoryLazy(): dagger.Lazy<TelephonyThreadRepository>
}

@Suppress("LongParameterList")
internal class ResolvedTelephonyCustodyDependencies(
    accessGuardProvider: () -> TelephonyAccessGuard,
    inboundSmsHandlerProvider: () -> InboundSmsPersistenceHandler,
    inboundMmsHandlerProvider: () -> InboundMmsPersistenceHandler,
    outboundSmsHandlerProvider: () -> OutboundSmsCustodyHandler,
    mmsTransportCoordinatorProvider: () -> MmsTransportCoordinator? = { null },
    preferenceReaderProvider: () -> TelephonyMetadataPreferenceReader = {
        TelephonyMetadataPreferenceReader.defaultDisabled()
    },
    cellularRoamingCheckerProvider: () -> CellularRoamingChecker = { CellularRoamingChecker { false } },
    appMetadataDaoProvider: () -> AppMetadataDao? = { null },
    activeSimProviderProvider: () -> ActiveSimProvider? = { null },
    telephonyThreadRepositoryProvider: () -> TelephonyThreadRepository? = { null },
) {
    val accessGuard: TelephonyAccessGuard by lazy(LazyThreadSafetyMode.SYNCHRONIZED, accessGuardProvider)
    val inboundSmsHandler: InboundSmsPersistenceHandler by lazy(LazyThreadSafetyMode.SYNCHRONIZED, inboundSmsHandlerProvider)
    val inboundMmsHandler: InboundMmsPersistenceHandler by lazy(LazyThreadSafetyMode.SYNCHRONIZED, inboundMmsHandlerProvider)
    val outboundSmsHandler: OutboundSmsCustodyHandler by lazy(LazyThreadSafetyMode.SYNCHRONIZED, outboundSmsHandlerProvider)
    val mmsTransportCoordinator: MmsTransportCoordinator? by lazy(
        LazyThreadSafetyMode.SYNCHRONIZED,
        mmsTransportCoordinatorProvider,
    )
    val preferenceReader: TelephonyMetadataPreferenceReader by lazy(
        LazyThreadSafetyMode.SYNCHRONIZED,
        preferenceReaderProvider,
    )
    val cellularRoamingChecker: CellularRoamingChecker by lazy(
        LazyThreadSafetyMode.SYNCHRONIZED,
        cellularRoamingCheckerProvider,
    )
    val appMetadataDao: AppMetadataDao? by lazy(
        LazyThreadSafetyMode.SYNCHRONIZED,
        appMetadataDaoProvider,
    )
    val activeSimProvider: ActiveSimProvider? by lazy(
        LazyThreadSafetyMode.SYNCHRONIZED,
        activeSimProviderProvider,
    )
    val telephonyThreadRepository: TelephonyThreadRepository? by lazy(
        LazyThreadSafetyMode.SYNCHRONIZED,
        telephonyThreadRepositoryProvider,
    )
}

internal object TelephonyCustodyDependencyResolver {
    fun resolve(context: Context): ResolvedTelephonyCustodyDependencies {
        val appContext = context.applicationContext ?: context
        if (appContext is GeneratedComponentManagerHolder) {
            val ep =
                EntryPointAccessors.fromApplication(
                    appContext,
                    TelephonyManifestEntryPoint::class.java,
                )
            return ResolvedTelephonyCustodyDependencies(
                accessGuardProvider = { ep.accessGuardLazy().get() },
                inboundSmsHandlerProvider = { ep.inboundSmsPersistenceHandlerLazy().get() },
                inboundMmsHandlerProvider = { ep.inboundMmsPersistenceHandlerLazy().get() },
                outboundSmsHandlerProvider = { ep.outboundSmsCustodyHandlerLazy().get() },
                mmsTransportCoordinatorProvider = { ep.mmsTransportCoordinatorLazy().get() },
                preferenceReaderProvider = { ep.preferenceReaderLazy().get() },
                cellularRoamingCheckerProvider = { ep.cellularRoamingCheckerLazy().get() },
                appMetadataDaoProvider = { ep.appMetadataDaoLazy().get() },
                activeSimProviderProvider = { ep.activeSimProviderLazy().get() },
                telephonyThreadRepositoryProvider = { ep.telephonyThreadRepositoryLazy().get() },
            )
        }
        val fallback = lazy(LazyThreadSafetyMode.SYNCHRONIZED) { TelephonyReceiverFallbackFactory.create(appContext) }
        val mobileDataChecker = lazy(LazyThreadSafetyMode.SYNCHRONIZED) { SystemMobileDataAvailabilityChecker(appContext) }
        val roamingChecker = lazy(LazyThreadSafetyMode.SYNCHRONIZED) { SystemCellularRoamingChecker(appContext) }
        return ResolvedTelephonyCustodyDependencies(
            accessGuardProvider = { fallback.value.accessGuard },
            inboundSmsHandlerProvider = {
                InboundSmsPersistenceHandler(
                    context = appContext,
                    notificationDispatcher = fallback.value.notificationDispatcher,
                    backgroundInboxSorter = fallback.value.backgroundInboxSorter,
                )
            },
            inboundMmsHandlerProvider = {
                InboundMmsPersistenceHandler(
                    context = appContext,
                    smsTransportGateway = fallback.value.smsTransportGateway,
                    mobileDataChecker = mobileDataChecker.value,
                    postPersistenceCoordinator =
                        InboundMessagePostPersistenceCoordinator(
                            context = appContext,
                            notificationDispatcher = fallback.value.notificationDispatcher,
                            backgroundInboxSorter = fallback.value.backgroundInboxSorter,
                        ),
                    activeSimProvider = fallback.value.activeSimProvider,
                )
            },
            outboundSmsHandlerProvider = {
                OutboundSmsCustodyHandler(
                    context = appContext,
                    smsTransportGateway = fallback.value.smsTransportGateway,
                    notificationDispatcher = fallback.value.notificationDispatcher,
                    providerStore =
                        TelephonySmsProviderStore(
                            context = appContext,
                            backgroundInboxSorter = fallback.value.backgroundInboxSorter,
                        ),
                    smsRoleController = fallback.value.smsRoleController,
                    activeSimProvider = fallback.value.activeSimProvider,
                )
            },
            preferenceReaderProvider = { TelephonyMetadataPreferenceReader.defaultDisabled() },
            cellularRoamingCheckerProvider = { roamingChecker.value },
            activeSimProviderProvider = { fallback.value.activeSimProvider },
            telephonyThreadRepositoryProvider = {
                AndroidTelephonyThreadRepository(
                    context = appContext,
                    accessGuard = fallback.value.accessGuard,
                    backgroundInboxSorter = fallback.value.backgroundInboxSorter,
                )
            },
        )
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TelephonyReceiverEntryPoint {
    fun accessGuard(): TelephonyAccessGuard

    fun mmsTransportCoordinator(): MmsTransportCoordinator

    fun mmsProviderPersistenceAdapter(): MmsProviderPersistenceAdapter

    fun mmsTransferLifecycleHooks(): MmsTransferLifecycleHooks

    fun smsNotificationDispatcher(): SmsNotificationDispatcher
}

/**
 * Required default-SMS `SMS_DELIVER` receiver (`SPEC.md` Section 4.1).
 *
 * Uses `goAsync()` + `Telephony.Sms.Intents.getMessagesFromIntent`, reassembles multipart SMS
 * segments, preserves `sub_id` and carrier `DATE_SENT`, inserts into `Telephony.Sms.Inbox.CONTENT_URI`,
 * and posts redacted notifications whenever `RoleManager.ROLE_SMS` is held—even during Step 5 of
 * onboarding or cold wakeups while DataStore is still `Loading`.
 */
class SmsDeliverReceiver(
    private val accessGuardOverride: TelephonyAccessGuard? = null,
    private val persistenceHandlerOverride: InboundSmsPersistenceHandler? = null,
    private val asyncDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logger: AppLogger = PrivacySafeLogger(),
) : BroadcastReceiver() {
    constructor() : this(
        accessGuardOverride = null,
        persistenceHandlerOverride = null,
        asyncDispatcher = Dispatchers.IO,
        logger = PrivacySafeLogger(),
    )

    @Volatile
    internal var lastPersistenceError: Throwable? = null
        private set

    private val receiverScope =
        CoroutineScope(
            SupervisorJob() +
                asyncDispatcher +
                CoroutineExceptionHandler { _, throwable ->
                    lastPersistenceError = throwable
                    logger.error(
                        "SmsDeliverReceiver",
                        LogEvent.DATABASE_MAINTENANCE,
                        throwable = throwable,
                        attributes = mapOf("persisted" to LogAttributeValue.of(false)),
                    )
                },
        )

    @Volatile
    internal var lastAsyncJob: Job? = null
        private set

    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent?.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return

        val messages =
            Telephony.Sms.Intents
                .getMessagesFromIntent(intent)
                ?.filterNotNull()
                ?.toTypedArray()
                ?: return
        if (messages.isEmpty()) return

        val subId = SubscriptionIdExtractor.extractSubId(intent)
        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()
        lastPersistenceError = null

        lastAsyncJob =
            receiverScope.launch {
                try {
                    val result =
                        runCatching {
                            val resolved =
                                if (accessGuardOverride != null && persistenceHandlerOverride != null) {
                                    null
                                } else {
                                    TelephonyCustodyDependencyResolver.resolve(appContext)
                                }
                            val guard = accessGuardOverride ?: resolved!!.accessGuard
                            if (!guard.canAcceptInboundCustody()) {
                                return@runCatching
                            }
                            val handler = persistenceHandlerOverride ?: resolved!!.inboundSmsHandler
                            val insertedUri =
                                handler.persistInboundSmsSuspend(
                                    messages = messages,
                                    subId = subId,
                                )
                            if (insertedUri == null) {
                                val failure = IllegalStateException("Inbound SMS persistence returned null URI")
                                recordPersistenceFailure(pendingResult, messages.size, failure)
                            }
                        }
                    result.exceptionOrNull()?.let { failure ->
                        if (failure is CancellationException) {
                            throw failure
                        }
                        recordPersistenceFailure(pendingResult, messages.size, failure)
                    }
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    private fun recordPersistenceFailure(
        pendingResult: PendingResult?,
        segmentCount: Int,
        throwable: Throwable,
    ) {
        lastPersistenceError = throwable
        runCatching { pendingResult?.resultCode = Activity.RESULT_CANCELED }
        logger.error(
            "SmsDeliverReceiver",
            LogEvent.DATABASE_MAINTENANCE,
            throwable = throwable,
            attributes =
                mapOf(
                    "segments" to LogAttributeValue.of(segmentCount),
                    "persisted" to LogAttributeValue.of(false),
                ),
        )
    }
}

/**
 * Required default-SMS `WAP_PUSH_DELIVER` receiver for MMS (`SPEC.md` Section 4.1).
 *
 * Parses OMA MMS `NotificationInd` (`0x82`) headers, writes second-scaled metadata and sender
 * `addr` rows to `content://mms`, and triggers `SmsManager.downloadMultimediaMessage` (recording
 * a retryable download status when mobile data is unavailable).
 */
class WapPushDeliverReceiver(
    private val accessGuardOverride: TelephonyAccessGuard? = null,
    private val persistenceHandlerOverride: InboundMmsPersistenceHandler? = null,
    private val asyncDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val preferenceReaderOverride: TelephonyMetadataPreferenceReader? = null,
    private val roamingCheckerOverride: CellularRoamingChecker? = null,
) : BroadcastReceiver() {
    constructor() : this(
        accessGuardOverride = null,
        persistenceHandlerOverride = null,
        asyncDispatcher = Dispatchers.IO,
    )

    var accessGuard: TelephonyAccessGuard? = null
    var mmsTransportCoordinator: MmsTransportCoordinator? = null
    var preferenceReader: TelephonyMetadataPreferenceReader? = null
    var roamingChecker: CellularRoamingChecker? = null

    private val receiverScope =
        CoroutineScope(SupervisorJob() + asyncDispatcher + CoroutineExceptionHandler { _, _ -> })

    @Volatile
    internal var lastAsyncJob: Job? = null
        private set

    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent?.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        val mimeType = intent.type
        if (mimeType != null && !mimeType.equals(MMS_WAP_PUSH_MIME_TYPE, ignoreCase = true)) {
            return
        }

        val pduBytes = intent.getByteArrayExtra(EXTRA_WAP_PUSH_DATA) ?: return
        if (pduBytes.isEmpty()) return

        val subId = SubscriptionIdExtractor.extractSubId(intent)

        val injectedCoordinator = mmsTransportCoordinator
        if (persistenceHandlerOverride == null && injectedCoordinator != null) {
            val resolvedForSync =
                if (hasSyncOverrides()) {
                    null
                } else {
                    TelephonyCustodyDependencyResolver.resolve(context)
                }
            val guard = accessGuard ?: accessGuardOverride ?: resolvedForSync!!.accessGuard
            if (!guard.canAcceptInboundCustody()) {
                return
            }
            val autoDownload = resolveAutoDownload(subId, resolvedForSync)
            injectedCoordinator.handleInboundWapPush(
                rawPduBytes = pduBytes,
                subscriptionId = subId,
                autoDownload = autoDownload,
            )
            return
        }

        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()

        lastAsyncJob =
            receiverScope.launch {
                try {
                    val resolved =
                        if (hasAsyncOverrides()) {
                            null
                        } else {
                            TelephonyCustodyDependencyResolver.resolve(appContext)
                        }
                    val guard = accessGuard ?: accessGuardOverride ?: resolved!!.accessGuard
                    if (!guard.canAcceptInboundCustody()) {
                        return@launch
                    }

                    val autoDownload = resolveAutoDownloadSuspend(subId, resolved)
                    val resolvedCoordinator =
                        if (persistenceHandlerOverride == null) {
                            resolved?.mmsTransportCoordinator
                        } else {
                            null
                        }
                    if (resolvedCoordinator != null) {
                        resolvedCoordinator.handleInboundWapPushSuspend(
                            rawPduBytes = pduBytes,
                            subscriptionId = subId,
                            autoDownload = autoDownload,
                        )
                    } else {
                        val handler = persistenceHandlerOverride ?: resolved!!.inboundMmsHandler
                        handler.persistAndDownloadInboundMmsSuspend(
                            wapPushPduBytes = pduBytes,
                            subId = subId,
                            autoDownload = autoDownload,
                        )
                    }
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    private fun hasSyncOverrides(): Boolean {
        val hasGuard = accessGuard != null || accessGuardOverride != null
        val hasPrefs = preferenceReader != null || preferenceReaderOverride != null
        val hasRoaming = roamingChecker != null || roamingCheckerOverride != null
        return hasGuard && hasPrefs && hasRoaming
    }

    private fun hasAsyncOverrides(): Boolean = hasSyncOverrides() && persistenceHandlerOverride != null

    private fun resolveAutoDownload(
        subId: Int,
        resolved: ResolvedTelephonyCustodyDependencies?,
    ): Boolean {
        val reader =
            preferenceReader
                ?: preferenceReaderOverride
                ?: resolved?.preferenceReader
                ?: TelephonyMetadataPreferenceReader.defaultDisabled()
        val checker =
            roamingChecker
                ?: roamingCheckerOverride
                ?: resolved?.cellularRoamingChecker
        val isRoaming = checker?.isNetworkRoaming(subId) ?: false
        return reader.shouldAutoDownloadMms(isRoaming)
    }

    private suspend fun resolveAutoDownloadSuspend(
        subId: Int,
        resolved: ResolvedTelephonyCustodyDependencies?,
    ): Boolean {
        val reader =
            preferenceReader
                ?: preferenceReaderOverride
                ?: resolved?.preferenceReader
                ?: TelephonyMetadataPreferenceReader.defaultDisabled()
        val checker =
            roamingChecker
                ?: roamingCheckerOverride
                ?: resolved?.cellularRoamingChecker
        val isRoaming = checker?.isNetworkRoaming(subId) ?: false
        return reader.shouldAutoDownloadMmsSuspend(isRoaming)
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
 */
@Suppress("LongParameterList")
class HeadlessSmsSendService(
    private val accessGuardOverride: TelephonyAccessGuard? = null,
    private val outboundHandlerOverride: OutboundSmsCustodyHandler? = null,
    private val serviceDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val appMetadataDaoOverride: AppMetadataDao? = null,
    private val activeSimProviderOverride: ActiveSimProvider? = null,
    private val threadRepositoryOverride: TelephonyThreadRepository? = null,
    private val logger: AppLogger = PrivacySafeLogger(),
) : Service() {
    constructor() : this(
        accessGuardOverride = null,
        outboundHandlerOverride = null,
        serviceDispatcher = Dispatchers.IO,
        appMetadataDaoOverride = null,
        activeSimProviderOverride = null,
        threadRepositoryOverride = null,
        logger = PrivacySafeLogger(),
    )

    @Volatile
    internal var lastSendError: Throwable? = null
        private set

    private val serviceScope =
        CoroutineScope(
            SupervisorJob() +
                serviceDispatcher +
                CoroutineExceptionHandler { _, throwable ->
                    lastSendError = throwable
                    logger.error(
                        "HeadlessSmsSendService",
                        LogEvent.OUTBOUND_SMS_FAILED,
                        throwable = throwable,
                    )
                },
        )

    @Volatile
    internal var lastSendJob: Job? = null
        private set

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action != TelephonyManager.ACTION_RESPOND_VIA_MESSAGE) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val resolved =
            if (accessGuardOverride != null && outboundHandlerOverride != null) {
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
        lastSendError = null

        lastSendJob =
            serviceScope.launch {
                try {
                    dispatchSignedQuickReplies(
                        recipients = recipients,
                        rawBody = draft.body,
                        subId = subId,
                        outboundHandler = outboundHandler,
                        resolved = resolved,
                    )
                } finally {
                    stopSelf(startId)
                }
            }
        return START_NOT_STICKY
    }

    private suspend fun dispatchSignedQuickReplies(
        recipients: List<String>,
        rawBody: String,
        subId: Int,
        outboundHandler: OutboundSmsCustodyHandler,
        resolved: ResolvedTelephonyCustodyDependencies?,
    ) {
        val metadataDao =
            appMetadataDaoOverride
                ?: runCatching { resolved?.appMetadataDao }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
        val activeSimProvider =
            activeSimProviderOverride
                ?: runCatching { resolved?.activeSimProvider }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
        val threadRepo =
            threadRepositoryOverride
                ?: runCatching { resolved?.telephonyThreadRepository }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
        for (recipient in recipients) {
            runCatching {
                val effectiveThreadId =
                    OutboundSmsSignatureApplier.resolveEffectiveThreadId(
                        recipient = recipient,
                        threadRepo = threadRepo,
                    )
                val signedBody =
                    OutboundSmsSignatureApplier.applyConfiguredSignature(
                        body = rawBody,
                        recipient = recipient,
                        threadId = effectiveThreadId,
                        requestedSubId = subId,
                        activeSimProvider = activeSimProvider,
                        metadataDao = metadataDao,
                    )
                outboundHandler.sendAndPersistSmsSuspend(
                    recipients = listOf(recipient),
                    body = signedBody,
                    subId = subId,
                    threadId = effectiveThreadId,
                )
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                lastSendError = throwable
                logger.error(
                    "HeadlessSmsSendService",
                    LogEvent.OUTBOUND_SMS_FAILED,
                    throwable = throwable,
                )
            }
        }
    }
}

/**
 * Internal unexported receiver handling asynchronous `SmsManager.downloadMultimediaMessage`
 * completion callbacks.
 */
class MmsDownloadResultReceiver(
    private val persistenceHandlerOverride: InboundMmsPersistenceHandler? = null,
    private val asyncDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BroadcastReceiver() {
    constructor() : this(
        persistenceHandlerOverride = null,
        asyncDispatcher = Dispatchers.IO,
    )

    private val receiverScope =
        CoroutineScope(SupervisorJob() + asyncDispatcher + CoroutineExceptionHandler { _, _ -> })

    @Volatile
    internal var lastAsyncJob: Job? = null
        private set

    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent == null) return
        val mmsId = intent.getLongExtra(EXTRA_MMS_ID, -1L)
        if (mmsId <= 0L) return
        val stagingUri = intent.getStringExtra(EXTRA_STAGING_URI)?.let(Uri::parse)
        val subId = if (intent.hasExtra(EXTRA_SUB_ID)) intent.getIntExtra(EXTRA_SUB_ID, -1) else null
        val receivedAtEpochMs =
            if (intent.hasExtra(EXTRA_RECEIVED_AT_EPOCH_MS)) {
                intent.getLongExtra(EXTRA_RECEIVED_AT_EPOCH_MS, -1L).takeIf { it > 0L }
            } else {
                null
            }
        val capturedResultCode = resultCode
        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()

        lastAsyncJob =
            receiverScope.launch {
                try {
                    val handler =
                        persistenceHandlerOverride
                            ?: TelephonyCustodyDependencyResolver.resolve(appContext).inboundMmsHandler
                    if (capturedResultCode == Activity.RESULT_OK) {
                        handler.markMmsDownloadCompletedSuspend(
                            mmsId = mmsId,
                            stagingUri = stagingUri,
                            subId = subId,
                            receivedAtEpochMs = receivedAtEpochMs,
                        )
                    } else {
                        handler.markMmsDownloadRetryable(mmsId)
                    }
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    companion object {
        const val EXTRA_MMS_ID = "com.mysmsapp.privatesms.extra.MMS_ID"
        const val EXTRA_STAGING_URI = "com.mysmsapp.privatesms.extra.MMS_STAGING_URI"
        const val EXTRA_SUB_ID = "com.mysmsapp.privatesms.extra.SUB_ID"
        const val EXTRA_RECEIVED_AT_EPOCH_MS = "com.mysmsapp.privatesms.extra.RECEIVED_AT_EPOCH_MS"
    }
}

/**
 * Internal unexported receiver handling asynchronous `SmsManager` radio send completion
 * and failure callbacks for every segment of single-part and multipart outbound SMS messages.
 */
class QuickReplySendStatusReceiver(
    private val accessGuardOverride: TelephonyAccessGuard? = null,
    private val outboundHandlerOverride: OutboundSmsCustodyHandler? = null,
    private val asyncDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BroadcastReceiver() {
    constructor() : this(
        accessGuardOverride = null,
        outboundHandlerOverride = null,
        asyncDispatcher = Dispatchers.IO,
    )

    private val receiverScope =
        CoroutineScope(SupervisorJob() + asyncDispatcher + CoroutineExceptionHandler { _, _ -> })

    @Volatile
    internal var lastAsyncJob: Job? = null
        private set

    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent == null) return
        val smsUri = intent.data
        val recipient = intent.getStringExtra(EXTRA_RECIPIENT).orEmpty()
        val partIndex = intent.getIntExtra(EXTRA_PART_INDEX, 0)
        val totalParts = intent.getIntExtra(EXTRA_TOTAL_PARTS, 1)
        val capturedResultCode = resultCode
        val capturedErrorCode = runCatching { intent.getIntExtra(EXTRA_CARRIER_ERROR_CODE, 0) }.getOrDefault(0)
        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()

        lastAsyncJob =
            receiverScope.launch {
                try {
                    val resolved =
                        if (accessGuardOverride != null && outboundHandlerOverride != null) {
                            null
                        } else {
                            TelephonyCustodyDependencyResolver.resolve(appContext)
                        }
                    val guard = accessGuardOverride ?: resolved!!.accessGuard
                    if (!guard.canAcceptInboundCustody()) return@launch

                    val handler = outboundHandlerOverride ?: resolved!!.outboundSmsHandler
                    handler.onSendStatusResultSuspend(
                        smsUri = smsUri,
                        recipient = recipient,
                        partIndex = partIndex,
                        totalParts = totalParts,
                        resultCode = capturedResultCode,
                        carrierErrorCode = capturedErrorCode,
                    )
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    companion object {
        const val EXTRA_RECIPIENT = "com.mysmsapp.privatesms.extra.SMS_RECIPIENT"
        const val EXTRA_PART_INDEX = "com.mysmsapp.privatesms.extra.SMS_PART_INDEX"
        const val EXTRA_TOTAL_PARTS = "com.mysmsapp.privatesms.extra.SMS_TOTAL_PARTS"
        const val EXTRA_CARRIER_ERROR_CODE = "errorCode"
    }
}

/**
 * Maps carrier SMS status-report PDU `TP-Status` values (3GPP TS 23.040 / 3GPP2 C.S0015) and
 * broadcast result codes into `Telephony.Sms.STATUS_*` constants.
 */
internal object SmsDeliveryStatusMapper {
    private const val TP_STATUS_DELIVERED_MAX = 0x1F
    private const val TP_STATUS_PENDING_MAX = 0x3F
    private const val CDMA_ERROR_CLASS_SHIFT = 16
    private const val CDMA_ERROR_CLASS_TEMP = 2
    private const val CDMA_ERROR_CLASS_PERM = 3

    fun mapTpStatusToProviderStatus(
        tpStatus: Int,
        format: String?,
    ): Int {
        if (format.equals("3gpp2", ignoreCase = true)) {
            val errorClass = tpStatus ushr CDMA_ERROR_CLASS_SHIFT
            return when {
                errorClass == CDMA_ERROR_CLASS_TEMP -> Telephony.Sms.STATUS_PENDING
                errorClass >= CDMA_ERROR_CLASS_PERM || tpStatus >= Telephony.Sms.STATUS_FAILED ->
                    Telephony.Sms.STATUS_FAILED
                else -> Telephony.Sms.STATUS_COMPLETE
            }
        }
        return when {
            tpStatus in 0..TP_STATUS_DELIVERED_MAX -> Telephony.Sms.STATUS_COMPLETE
            tpStatus in Telephony.Sms.STATUS_PENDING..TP_STATUS_PENDING_MAX -> Telephony.Sms.STATUS_PENDING
            else -> Telephony.Sms.STATUS_FAILED
        }
    }

    fun resolveProviderDeliveryStatus(
        intent: Intent,
        resultCode: Int,
    ): Int {
        val pduBytes = runCatching { intent.getByteArrayExtra(EXTRA_PDU) }.getOrNull()
        val format = runCatching { intent.getStringExtra(EXTRA_FORMAT) }.getOrNull()
        if (pduBytes != null && pduBytes.isNotEmpty()) {
            val parsedMessage =
                runCatching {
                    if (!format.isNullOrBlank()) {
                        SmsMessage.createFromPdu(pduBytes, format)
                    } else {
                        @Suppress("DEPRECATION")
                        SmsMessage.createFromPdu(pduBytes)
                    }
                }.getOrNull()
            if (parsedMessage != null) {
                return mapTpStatusToProviderStatus(parsedMessage.status, format)
            }
        }
        return if (resultCode == Activity.RESULT_OK) {
            Telephony.Sms.STATUS_COMPLETE
        } else {
            Telephony.Sms.STATUS_FAILED
        }
    }

    const val EXTRA_PDU = "pdu"
    const val EXTRA_FORMAT = "format"
}

/**
 * Internal unexported receiver handling asynchronous `SmsManager` carrier delivery reports
 * (`deliveryIntent`) for single-part and multipart outbound SMS messages.
 */
class SmsDeliveryStatusReceiver(
    private val accessGuardOverride: TelephonyAccessGuard? = null,
    private val outboundHandlerOverride: OutboundSmsCustodyHandler? = null,
    private val asyncDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BroadcastReceiver() {
    constructor() : this(
        accessGuardOverride = null,
        outboundHandlerOverride = null,
        asyncDispatcher = Dispatchers.IO,
    )

    private val receiverScope =
        CoroutineScope(SupervisorJob() + asyncDispatcher + CoroutineExceptionHandler { _, _ -> })

    @Volatile
    internal var lastAsyncJob: Job? = null
        private set

    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent == null) return
        val smsUri = intent.data?.takeIf(::isValidSmsRowUri) ?: return
        val totalParts = runCatching { intent.getIntExtra(EXTRA_TOTAL_PARTS, 1) }.getOrDefault(1)
        val partIndex = runCatching { intent.getIntExtra(EXTRA_PART_INDEX, 0) }.getOrDefault(0)
        if (totalParts < 1 || partIndex < 0 || partIndex >= totalParts) return

        val providerDeliveryStatus =
            SmsDeliveryStatusMapper.resolveProviderDeliveryStatus(
                intent = intent,
                resultCode = resultCode,
            )
        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()

        lastAsyncJob =
            receiverScope.launch {
                try {
                    val resolved =
                        if (accessGuardOverride != null && outboundHandlerOverride != null) {
                            null
                        } else {
                            TelephonyCustodyDependencyResolver.resolve(appContext)
                        }
                    val guard = accessGuardOverride ?: resolved!!.accessGuard
                    if (!guard.canAcceptInboundCustody()) return@launch

                    val handler = outboundHandlerOverride ?: resolved!!.outboundSmsHandler
                    handler.onDeliveryStatusResultSuspend(
                        smsUri = smsUri,
                        partIndex = partIndex,
                        totalParts = totalParts,
                        providerDeliveryStatus = providerDeliveryStatus,
                    )
                } finally {
                    pendingResult?.finish()
                }
            }
    }

    private fun isValidSmsRowUri(uri: Uri): Boolean =
        VaultSmsUriContract.isVaultSmsUri(uri) ||
            (uri.scheme == "content" && uri.authority == "sms" && !uri.pathSegments.isNullOrEmpty())

    companion object {
        const val EXTRA_PART_INDEX = "com.mysmsapp.privatesms.extra.SMS_DELIVERY_PART_INDEX"
        const val EXTRA_TOTAL_PARTS = "com.mysmsapp.privatesms.extra.SMS_DELIVERY_TOTAL_PARTS"
    }
}
