package com.mysmsapp.privatesms.core.telephony.mms.transport

import android.app.Activity
import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.app.PendingIntentCompat
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.OutboundSimResolution
import com.mysmsapp.privatesms.core.telephony.OutboundSimResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.VaultMmsUriContract
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.codec.AcknowledgeIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.DeliveryIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsCharset
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeResult
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecoderLimits
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDeliveryStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPart
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotifyRespIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SmilDocumentBuilder
import com.mysmsapp.privatesms.core.telephony.mms.codec.Wap209Headers
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsPart
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsTransferRow
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

data class OutboundMmsRequest(
    val recipients: List<String>,
    val ccRecipients: List<String> = emptyList(),
    val bccRecipients: List<String> = emptyList(),
    val subject: String? = null,
    val textBody: String? = null,
    val textCharsetMibEnum: Int = MmsCharset.MIB_UTF_8,
    val attachments: List<MmsAttachmentInput> = emptyList(),
    val subscriptionId: Int = SubscriptionManager.DEFAULT_SUBSCRIPTION_ID,
    val requestDeliveryReport: Boolean? = null,
    val requestReadReport: Boolean = false,
)

sealed interface MmsTransferState {
    val mmsId: Long?

    data class Sending(
        override val mmsId: Long,
        val subscriptionId: Int,
        val slotId: String,
    ) : MmsTransferState

    data class Downloading(
        override val mmsId: Long,
        val subscriptionId: Int,
        val slotId: String,
    ) : MmsTransferState

    data class Sent(
        override val mmsId: Long,
        val subscriptionId: Int,
    ) : MmsTransferState

    data class Downloaded(
        override val mmsId: Long,
        val subscriptionId: Int,
    ) : MmsTransferState

    data class Failed(
        override val mmsId: Long?,
        val subscriptionId: Int,
        val error: MmsUiErrorState,
    ) : MmsTransferState
}

sealed interface MmsSubmissionResult {
    data class InFlight(
        val transferId: String,
        val mmsId: Long,
        val stagedContentUri: Uri,
        val slotId: String,
    ) : MmsSubmissionResult

    data class Rejected(
        val error: MmsUiErrorState,
    ) : MmsSubmissionResult
}

sealed interface InboundWapPushOutcome {
    data class DownloadStarted(
        val transferId: String,
        val notificationMmsId: Long,
        val stagedContentUri: Uri,
        val slotId: String,
    ) : InboundWapPushOutcome

    data class DeliveryReportApplied(
        val status: MmsDeliveryStatus,
    ) : InboundWapPushOutcome

    data class Rejected(
        val error: MmsUiErrorState,
    ) : InboundWapPushOutcome
}

@Suppress("TooManyFunctions")
interface MmsTransportCoordinator {
    val transferStates: StateFlow<Map<String, MmsTransferState>>

    fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult

    suspend fun sendMultimediaMessageSuspend(
        request: OutboundMmsRequest,
        onBeforeRadioDispatch: suspend (transferId: String, mmsId: Long) -> Unit = { _, _ -> },
    ): MmsSubmissionResult {
        val result = sendMultimediaMessage(request)
        if (result is MmsSubmissionResult.InFlight) {
            onBeforeRadioDispatch(result.transferId, result.mmsId)
        }
        return result
    }

    fun handleInboundWapPush(
        rawPduBytes: ByteArray,
        subscriptionId: Int = SubscriptionManager.DEFAULT_SUBSCRIPTION_ID,
        autoDownload: Boolean = true,
    ): InboundWapPushOutcome

    suspend fun handleInboundWapPushSuspend(
        rawPduBytes: ByteArray,
        subscriptionId: Int = SubscriptionManager.DEFAULT_SUBSCRIPTION_ID,
        autoDownload: Boolean = true,
    ): InboundWapPushOutcome =
        handleInboundWapPush(
            rawPduBytes = rawPduBytes,
            subscriptionId = subscriptionId,
            autoDownload = autoDownload,
        )

    fun retryDownloadNotification(
        notificationMmsId: Long,
        contentLocation: String,
        transactionId: String,
        subscriptionId: Int,
    ): MmsSubmissionResult

    fun retryFailedOutboundMms(
        mmsId: Long,
        subscriptionIdOverride: Int? = null,
    ): MmsSubmissionResult

    suspend fun retryFailedOutboundMmsSuspend(
        mmsId: Long,
        subscriptionIdOverride: Int? = null,
        onBeforeRadioDispatch: suspend (transferId: String, mmsId: Long) -> Unit = { _, _ -> },
    ): MmsSubmissionResult {
        val result = retryFailedOutboundMms(mmsId = mmsId, subscriptionIdOverride = subscriptionIdOverride)
        if (result is MmsSubmissionResult.InFlight) {
            onBeforeRadioDispatch(result.transferId, result.mmsId)
        }
        return result
    }

    /**
     * Stages an already-encoded Private Vault outbound `SendReqPdu` into ephemeral FileProvider
     * storage and dispatches it via [MmsSmsManagerGateway.sendMultimediaMessage] without ever
     * touching Android's public `Telephony.Mms` provider.
     */
    suspend fun dispatchVaultOutboundPduSuspend(
        messageMetaId: Long,
        subscriptionId: Int,
        transactionId: String,
        encodedBytes: ByteArray,
        partCount: Int,
    ): MmsSubmissionResult =
        MmsSubmissionResult.Rejected(
            MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_UNSPECIFIED),
        )

    fun onPendingIntentResult(
        transferId: String,
        resultCode: Int,
        responseData: ByteArray? = null,
        httpStatusCode: Int = 0,
    )

    fun onPendingIntentResult(
        transferId: String,
        resultCode: Int,
        responseData: ByteArray?,
        httpStatusCode: Int,
        transferMetadata: MmsTransferMetadata?,
    ) {
        onPendingIntentResult(
            transferId = transferId,
            resultCode = resultCode,
            responseData = responseData,
            httpStatusCode = httpStatusCode,
        )
    }

    suspend fun onPendingIntentResultSuspend(
        transferId: String,
        resultCode: Int,
        responseData: ByteArray? = null,
        httpStatusCode: Int = 0,
        transferMetadata: MmsTransferMetadata? = null,
    ) {
        if (transferMetadata != null) {
            onPendingIntentResult(
                transferId = transferId,
                resultCode = resultCode,
                responseData = responseData,
                httpStatusCode = httpStatusCode,
                transferMetadata = transferMetadata,
            )
        } else {
            onPendingIntentResult(
                transferId = transferId,
                resultCode = resultCode,
                responseData = responseData,
                httpStatusCode = httpStatusCode,
            )
        }
    }
}

/**
 * End-to-end coordinator connecting the clean-room `WAP-209` codec, single-file `FileProvider`
 * staging store, `Telephony.Mms` persistence adapter, per-SIM [MmsSmsManagerGateway], and
 * `WorkManager` orphan sweeper.
 *
 * Logging policy: strictly records PII-free event tags, PDU type names, and error enum codes.
 * Phone numbers, sender headers, URLs, transaction IDs, and payload bytes are NEVER logged.
 */
@Singleton
@Suppress("LongParameterList", "LargeClass")
class DefaultMmsTransportCoordinator(
    private val context: Context,
    private val accessGuard: TelephonyAccessGuard,
    private val carrierConfigResolver: MmsCarrierConfigResolver,
    private val attachmentPreparer: MmsAttachmentPreparer,
    private val stagingStore: MmsPduStagingStore,
    private val pruneScheduler: MmsStagedFilePruneScheduler,
    private val persistenceAdapter: MmsProviderPersistenceAdapter,
    private val smsManagerGateway: MmsSmsManagerGateway,
    private val logger: AppLogger,
    private val clockEpochMs: () -> Long = System::currentTimeMillis,
    private val decoderLimits: MmsDecoderLimits = MmsDecoderLimits(),
    private val transferJournal: MmsTransferJournal = SharedPreferencesMmsTransferJournal(context),
    private val lifecycleHooks: MmsTransferLifecycleHooks = NoOpMmsTransferLifecycleHooks,
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val preferenceReader: TelephonyMetadataPreferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
    private val vaultTrashDaoProvider: (() -> VaultTrashDao?)? = null,
    private val trackerStore: OutboundSmsTrackerStore = SharedPreferencesOutboundSmsTrackerStore(context),
) : MmsTransportCoordinator {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        accessGuard: TelephonyAccessGuard,
        carrierConfigResolver: MmsCarrierConfigResolver,
        attachmentPreparer: MmsAttachmentPreparer,
        stagingStore: MmsPduStagingStore,
        pruneScheduler: MmsStagedFilePruneScheduler,
        persistenceAdapter: MmsProviderPersistenceAdapter,
        smsManagerGateway: MmsSmsManagerGateway,
        logger: AppLogger,
        transferJournal: MmsTransferJournal,
        lifecycleHooks: MmsTransferLifecycleHooks,
        activeSimProvider: ActiveSimProvider,
        preferenceReader: TelephonyMetadataPreferenceReader,
        vaultTrashDaoLazy: dagger.Lazy<VaultTrashDao>,
        trackerStore: OutboundSmsTrackerStore,
    ) : this(
        context = context,
        accessGuard = accessGuard,
        carrierConfigResolver = carrierConfigResolver,
        attachmentPreparer = attachmentPreparer,
        stagingStore = stagingStore,
        pruneScheduler = pruneScheduler,
        persistenceAdapter = persistenceAdapter,
        smsManagerGateway = smsManagerGateway,
        logger = logger,
        clockEpochMs = System::currentTimeMillis,
        decoderLimits = MmsDecoderLimits(),
        transferJournal = transferJournal,
        lifecycleHooks = lifecycleHooks,
        activeSimProvider = activeSimProvider,
        preferenceReader = preferenceReader,
        vaultTrashDaoProvider = { vaultTrashDaoLazy.get() },
        trackerStore = trackerStore,
    )

    private val activeTransfers = ConcurrentHashMap<String, ActiveTransfer>()
    private val requestCodeCounter = AtomicInteger(1000)

    private val _transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())
    override val transferStates: StateFlow<Map<String, MmsTransferState>> = _transferStates.asStateFlow()

    override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
        val requestedDeliveryReport = request.requestDeliveryReport ?: preferenceReader.isSmsDeliveryReportsEnabled()
        return when (val prep = prepareOutboundSend(request, requestedDeliveryReport)) {
            is OutboundSendPreparation.Rejected -> MmsSubmissionResult.Rejected(prep.error)
            is OutboundSendPreparation.Ready ->
                stageAndDispatchOutboundSend(
                    mmsId = prep.mmsId,
                    subscriptionId = prep.subscriptionId,
                    transactionId = prep.transactionId,
                    encodedBytes = prep.encodedBytes,
                    partCount = prep.partCount,
                )
        }
    }

    override suspend fun sendMultimediaMessageSuspend(
        request: OutboundMmsRequest,
        onBeforeRadioDispatch: suspend (transferId: String, mmsId: Long) -> Unit,
    ): MmsSubmissionResult {
        val requestedDeliveryReport =
            request.requestDeliveryReport ?: preferenceReader.isSmsDeliveryReportsEnabledSuspend()
        return when (val prep = prepareOutboundSend(request, requestedDeliveryReport)) {
            is OutboundSendPreparation.Rejected -> MmsSubmissionResult.Rejected(prep.error)
            is OutboundSendPreparation.Ready ->
                stageAndDispatchOutboundSendSuspend(
                    mmsId = prep.mmsId,
                    subscriptionId = prep.subscriptionId,
                    transactionId = prep.transactionId,
                    encodedBytes = prep.encodedBytes,
                    partCount = prep.partCount,
                    onBeforeRadioDispatch = onBeforeRadioDispatch,
                )
        }
    }

    private fun prepareOutboundSend(
        request: OutboundMmsRequest,
        requestedDeliveryReport: Boolean,
    ): OutboundSendPreparation {
        if (!accessGuard.canReadHistoricalTelephony()) {
            val error = MmsErrorMapper.defaultSmsRoleRequired()
            return OutboundSendPreparation.Rejected(error)
        }

        val subIdResolution = OutboundSimResolver.resolve(request.subscriptionId, activeSimProvider)
        if (subIdResolution !is OutboundSimResolution.Active) {
            val error = MmsErrorMapper.simSubscriptionInactive()
            recordFailureState(transferKey = newTransferId(), mmsId = null, subId = request.subscriptionId, error = error)
            return OutboundSendPreparation.Rejected(error)
        }
        val effectiveSubId = subIdResolution.subscriptionId ?: SubscriptionManager.DEFAULT_SUBSCRIPTION_ID

        val carrierConfig = carrierConfigResolver.resolveForSubscription(effectiveSubId)
        val now = EpochMillis(clockEpochMs())
        val txId = "tx-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val sendReq =
            buildOutboundSendReq(
                request = request,
                requestedDeliveryReport = requestedDeliveryReport,
                carrierConfig = carrierConfig,
                attachmentPreparer = attachmentPreparer,
                transactionId = txId,
                now = now,
            )
        validateRetryRecipients(sendReq, carrierConfig)?.let { error ->
            recordFailureState(transferKey = newTransferId(), mmsId = null, subId = effectiveSubId, error = error)
            return OutboundSendPreparation.Rejected(error)
        }

        val encodedBytes = MmsPduCodec.encode(sendReq)
        if (encodedBytes.size > carrierConfig.maxMessageSizeBytes) {
            val error = MmsErrorMapper.payloadTooLarge(encodedBytes.size, carrierConfig.maxMessageSizeBytes)
            logger.warn(
                LOG_TAG,
                LogEvent.OUTBOUND_MMS_FAILED,
                mapOf(
                    "bytes" to LogAttributeValue.of(encodedBytes.size),
                    "cap" to LogAttributeValue.of(carrierConfig.maxMessageSizeBytes),
                ),
            )
            recordFailureState(transferKey = newTransferId(), mmsId = null, subId = effectiveSubId, error = error)
            return OutboundSendPreparation.Rejected(error)
        }

        val mmsId =
            persistenceAdapter.persistOutboundSendReq(
                pdu = sendReq,
                encodedSizeBytes = encodedBytes.size,
                subscriptionId = effectiveSubId,
                now = now,
            )
        return OutboundSendPreparation.Ready(
            mmsId = mmsId,
            subscriptionId = effectiveSubId,
            transactionId = txId,
            encodedBytes = encodedBytes,
            partCount = sendReq.parts.size,
        )
    }

    override fun retryFailedOutboundMms(
        mmsId: Long,
        subscriptionIdOverride: Int?,
    ): MmsSubmissionResult {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return MmsSubmissionResult.Rejected(MmsErrorMapper.defaultSmsRoleRequired())
        }
        val userDeliveryReportsEnabled = preferenceReader.isSmsDeliveryReportsEnabled()
        return when (
            val prep =
                prepareOutboundRetry(
                    mmsId = mmsId,
                    subscriptionIdOverride = subscriptionIdOverride,
                    userDeliveryReportsEnabled = userDeliveryReportsEnabled,
                    persistenceAdapter = persistenceAdapter,
                    carrierConfigResolver = carrierConfigResolver,
                    activeSimProvider = activeSimProvider,
                    now = EpochMillis(clockEpochMs()),
                    logger = logger,
                )
        ) {
            is OutboundRetryPreparation.Rejected -> rejectRetry(mmsId, prep.subscriptionId, prep.error)
            is OutboundRetryPreparation.Ready ->
                stageAndDispatchOutboundSend(mmsId, prep.subscriptionId, prep.transactionId, prep.encodedBytes, prep.partCount)
        }
    }

    override suspend fun retryFailedOutboundMmsSuspend(
        mmsId: Long,
        subscriptionIdOverride: Int?,
        onBeforeRadioDispatch: suspend (transferId: String, mmsId: Long) -> Unit,
    ): MmsSubmissionResult {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return MmsSubmissionResult.Rejected(MmsErrorMapper.defaultSmsRoleRequired())
        }
        val userDeliveryReportsEnabled = preferenceReader.isSmsDeliveryReportsEnabledSuspend()
        return when (
            val prep =
                prepareOutboundRetry(
                    mmsId = mmsId,
                    subscriptionIdOverride = subscriptionIdOverride,
                    userDeliveryReportsEnabled = userDeliveryReportsEnabled,
                    persistenceAdapter = persistenceAdapter,
                    carrierConfigResolver = carrierConfigResolver,
                    activeSimProvider = activeSimProvider,
                    now = EpochMillis(clockEpochMs()),
                    logger = logger,
                )
        ) {
            is OutboundRetryPreparation.Rejected -> rejectRetry(mmsId, prep.subscriptionId, prep.error)
            is OutboundRetryPreparation.Ready ->
                stageAndDispatchOutboundSendSuspend(
                    mmsId = mmsId,
                    subscriptionId = prep.subscriptionId,
                    transactionId = prep.transactionId,
                    encodedBytes = prep.encodedBytes,
                    partCount = prep.partCount,
                    onBeforeRadioDispatch = onBeforeRadioDispatch,
                )
        }
    }

    override suspend fun dispatchVaultOutboundPduSuspend(
        messageMetaId: Long,
        subscriptionId: Int,
        transactionId: String,
        encodedBytes: ByteArray,
        partCount: Int,
    ): MmsSubmissionResult {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return MmsSubmissionResult.Rejected(MmsErrorMapper.defaultSmsRoleRequired())
        }
        val stagedSlot =
            try {
                stagingStore.stageOutboundPdu(encodedBytes)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val error = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_IO_ERROR)
                logger.error(LOG_TAG, LogEvent.OUTBOUND_MMS_FAILED, throwable = t)
                return MmsSubmissionResult.Rejected(error)
            }
        pruneScheduler.scheduleOrphanPrune()

        val metadata =
            registerTransfer(
                kind = MmsTransferKind.VAULT_OUTBOUND_SEND,
                slotId = stagedSlot.slotId,
                mmsId = messageMetaId,
                subscriptionId = subscriptionId,
                transactionId = transactionId,
                contentLocation = null,
                sendAckOnDownload = false,
            )
        _transferStates.update { current ->
            val withoutStaleFailures =
                current.filterValues { state ->
                    !(state is MmsTransferState.Failed && state.mmsId == messageMetaId)
                }
            withoutStaleFailures + (metadata.transferId to MmsTransferState.Sending(messageMetaId, subscriptionId, stagedSlot.slotId))
        }
        return try {
            dispatchRegisteredOutboundSend(
                prepared = PreparedOutboundDispatch(stagedSlot = stagedSlot, metadata = metadata),
                mmsId = messageMetaId,
                subscriptionId = subscriptionId,
                partCount = partCount,
            )
        } catch (ce: CancellationException) {
            cleanupFailedDispatch(metadata.transferId, stagedSlot.slotId)
            throw ce
        } catch (t: Throwable) {
            cleanupFailedDispatch(metadata.transferId, stagedSlot.slotId)
            val error = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_UNSPECIFIED)
            recordFailureState(metadata.transferId, messageMetaId, subscriptionId, error)
            logger.error(LOG_TAG, LogEvent.OUTBOUND_MMS_FAILED, throwable = t)
            MmsSubmissionResult.Rejected(error)
        }
    }

    private fun stageAndDispatchOutboundSend(
        mmsId: Long,
        subscriptionId: Int,
        transactionId: String,
        encodedBytes: ByteArray,
        partCount: Int,
    ): MmsSubmissionResult {
        val prepared = stageAndRegisterOutboundSend(mmsId, subscriptionId, transactionId, encodedBytes)
        return try {
            dispatchRegisteredOutboundSend(prepared, mmsId, subscriptionId, partCount)
        } catch (t: Throwable) {
            handleFailedOutboundDispatch(prepared, mmsId, subscriptionId, t)
        }
    }

    @Suppress("LongParameterList")
    private suspend fun stageAndDispatchOutboundSendSuspend(
        mmsId: Long,
        subscriptionId: Int,
        transactionId: String,
        encodedBytes: ByteArray,
        partCount: Int,
        onBeforeRadioDispatch: suspend (transferId: String, mmsId: Long) -> Unit,
    ): MmsSubmissionResult {
        val prepared = stageAndRegisterOutboundSend(mmsId, subscriptionId, transactionId, encodedBytes)
        return try {
            onBeforeRadioDispatch(prepared.metadata.transferId, mmsId)
            dispatchRegisteredOutboundSend(prepared, mmsId, subscriptionId, partCount)
        } catch (ce: CancellationException) {
            cleanupFailedDispatch(prepared.metadata.transferId, prepared.stagedSlot.slotId)
            persistenceAdapter.markOutboundFailed(mmsId)
            throw ce
        } catch (t: Throwable) {
            handleFailedOutboundDispatch(prepared, mmsId, subscriptionId, t)
        }
    }

    private fun stageAndRegisterOutboundSend(
        mmsId: Long,
        subscriptionId: Int,
        transactionId: String,
        encodedBytes: ByteArray,
    ): PreparedOutboundDispatch {
        val stagedSlot = stagingStore.stageOutboundPdu(encodedBytes)
        pruneScheduler.scheduleOrphanPrune()

        val metadata =
            registerTransfer(
                kind = MmsTransferKind.OUTBOUND_SEND,
                slotId = stagedSlot.slotId,
                mmsId = mmsId,
                subscriptionId = subscriptionId,
                transactionId = transactionId,
                contentLocation = null,
                sendAckOnDownload = false,
            )
        _transferStates.update { current ->
            val withoutStaleFailures =
                current.filterValues { state ->
                    !(state is MmsTransferState.Failed && state.mmsId == mmsId)
                }
            withoutStaleFailures + (metadata.transferId to MmsTransferState.Sending(mmsId, subscriptionId, stagedSlot.slotId))
        }
        return PreparedOutboundDispatch(stagedSlot = stagedSlot, metadata = metadata)
    }

    private fun dispatchRegisteredOutboundSend(
        prepared: PreparedOutboundDispatch,
        mmsId: Long,
        subscriptionId: Int,
        partCount: Int,
    ): MmsSubmissionResult.InFlight {
        val pendingIntent = buildCallbackPendingIntent(MmsTransferResultReceiver.ACTION_MMS_SENT, prepared.metadata)
        smsManagerGateway.sendMultimediaMessage(
            subscriptionId = subscriptionId,
            contentUri = prepared.stagedSlot.contentUri,
            locationUrl = null,
            configOverrides = null,
            sentIntent = pendingIntent,
        )
        logger.info(LOG_TAG, LogEvent.OUTBOUND_MMS_DISPATCHED, mapOf("parts" to LogAttributeValue.of(partCount)))
        return MmsSubmissionResult.InFlight(
            prepared.metadata.transferId,
            mmsId,
            prepared.stagedSlot.contentUri,
            prepared.stagedSlot.slotId,
        )
    }

    private fun handleFailedOutboundDispatch(
        prepared: PreparedOutboundDispatch,
        mmsId: Long,
        subscriptionId: Int,
        throwable: Throwable,
    ): MmsSubmissionResult.Rejected {
        cleanupFailedDispatch(prepared.metadata.transferId, prepared.stagedSlot.slotId)
        persistenceAdapter.markOutboundFailed(mmsId)
        val error = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_UNSPECIFIED)
        recordFailureState(prepared.metadata.transferId, mmsId, subscriptionId, error)
        MmsTransferHookDispatcher.dispatchOutboundFailed(persistenceAdapter, lifecycleHooks, mmsId, subscriptionId, error)
        logger.error(LOG_TAG, LogEvent.OUTBOUND_MMS_FAILED, throwable = throwable)
        return MmsSubmissionResult.Rejected(error)
    }

    private fun rejectRetry(
        mmsId: Long,
        subscriptionId: Int,
        error: MmsUiErrorState,
    ): MmsSubmissionResult.Rejected {
        recordFailureState(transferKey = newTransferId(), mmsId = mmsId, subId = subscriptionId, error = error)
        return MmsSubmissionResult.Rejected(error)
    }

    override fun handleInboundWapPush(
        rawPduBytes: ByteArray,
        subscriptionId: Int,
        autoDownload: Boolean,
    ): InboundWapPushOutcome {
        val pendingHook = mutableListOf<PendingHookAction>()
        val outcome =
            handleInboundWapPushCore(
                rawPduBytes = rawPduBytes,
                subscriptionId = subscriptionId,
                autoDownload = autoDownload,
                onHook = pendingHook::add,
            )
        pendingHook.forEach { it.dispatchSync(persistenceAdapter, lifecycleHooks) }
        return outcome
    }

    override suspend fun handleInboundWapPushSuspend(
        rawPduBytes: ByteArray,
        subscriptionId: Int,
        autoDownload: Boolean,
    ): InboundWapPushOutcome {
        val pendingHook = mutableListOf<PendingHookAction>()
        val outcome =
            handleInboundWapPushCore(
                rawPduBytes = rawPduBytes,
                subscriptionId = subscriptionId,
                autoDownload = autoDownload,
                onHook = pendingHook::add,
            )
        pendingHook.forEach { it.dispatchSuspend(persistenceAdapter, lifecycleHooks) }
        return outcome
    }

    @Suppress("LongMethod")
    private fun handleInboundWapPushCore(
        rawPduBytes: ByteArray,
        subscriptionId: Int,
        autoDownload: Boolean,
        onHook: (PendingHookAction) -> Unit,
    ): InboundWapPushOutcome {
        if (!accessGuard.canAcceptInboundCustody()) {
            return InboundWapPushOutcome.Rejected(MmsErrorMapper.defaultSmsRoleRequired())
        }

        return when (val decoded = MmsPduCodec.decode(rawPduBytes, decoderLimits)) {
            is MmsDecodeResult.Rejected -> {
                logger.warn(
                    LOG_TAG,
                    LogEvent.MMS_WAP_PUSH_REJECTED,
                    mapOf("reason" to LogAttributeValue.of(decoded.reason)),
                )
                val error = MmsErrorMapper.corruptPayload(decoded.reason, canRetryDownload = false)
                recordFailureState(newTransferId(), mmsId = null, subId = subscriptionId, error = error)
                InboundWapPushOutcome.Rejected(error)
            }
            is MmsDecodeResult.Success -> {
                when (val pdu = decoded.pdu) {
                    is NotificationIndPdu -> {
                        val now = EpochMillis(clockEpochMs())
                        val notifMmsId =
                            persistenceAdapter.persistNotificationInd(
                                pdu = pdu,
                                subscriptionId = subscriptionId,
                                receivedAt = now,
                            )
                        if (!autoDownload) {
                            sendQuietNotifyResp(pdu.transactionId, MmsDeliveryStatus.DEFERRED, subscriptionId)
                            onHook(
                                PendingHookAction.InboundDeferred(
                                    notificationMmsId = notifMmsId,
                                    notificationInd = pdu,
                                    subscriptionId = subscriptionId,
                                    receivedAtEpochMs = now.value,
                                ),
                            )
                            return InboundWapPushOutcome.DownloadStarted(
                                transferId = "",
                                notificationMmsId = notifMmsId,
                                stagedContentUri = Uri.EMPTY,
                                slotId = "",
                            )
                        }
                        when (
                            val dl =
                                startDownloadInternal(
                                    notificationMmsId = notifMmsId,
                                    contentLocation = pdu.contentLocation,
                                    transactionId = pdu.transactionId,
                                    subscriptionId = subscriptionId,
                                    sendAckOnDownload = true,
                                    onHook = onHook,
                                )
                        ) {
                            is MmsSubmissionResult.InFlight ->
                                InboundWapPushOutcome.DownloadStarted(
                                    transferId = dl.transferId,
                                    notificationMmsId = notifMmsId,
                                    stagedContentUri = dl.stagedContentUri,
                                    slotId = dl.slotId,
                                )
                            is MmsSubmissionResult.Rejected -> InboundWapPushOutcome.Rejected(dl.error)
                        }
                    }
                    is DeliveryIndPdu -> {
                        val updated = persistenceAdapter.applyDeliveryReport(pdu)
                        logger.info(
                            LOG_TAG,
                            LogEvent.MMS_DELIVERY_IND_APPLIED,
                            mapOf(
                                "status" to LogAttributeValue.of(pdu.status),
                                "rows" to LogAttributeValue.of(updated),
                            ),
                        )
                        InboundWapPushOutcome.DeliveryReportApplied(
                            status = pdu.status,
                        )
                    }
                    else -> {
                        logger.warn(
                            LOG_TAG,
                            LogEvent.MMS_WAP_PUSH_REJECTED,
                            mapOf("type" to LogAttributeValue.of(pdu.messageType)),
                        )
                        val error =
                            MmsErrorMapper.corruptPayload(
                                reason =
                                    com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeFailureReason
                                        .UNSUPPORTED_OR_MISSING_MESSAGE_TYPE,
                                canRetryDownload = false,
                            )
                        InboundWapPushOutcome.Rejected(error)
                    }
                }
            }
        }
    }

    override fun retryDownloadNotification(
        notificationMmsId: Long,
        contentLocation: String,
        transactionId: String,
        subscriptionId: Int,
    ): MmsSubmissionResult {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return MmsSubmissionResult.Rejected(MmsErrorMapper.defaultSmsRoleRequired())
        }
        val subIdResolution = OutboundSimResolver.resolve(subscriptionId, activeSimProvider)
        if (subIdResolution !is OutboundSimResolution.Active) {
            return rejectRetry(notificationMmsId, subscriptionId, MmsErrorMapper.simSubscriptionInactive())
        }
        val effectiveSubId = subIdResolution.subscriptionId ?: SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
        return startDownloadInternal(
            notificationMmsId = notificationMmsId,
            contentLocation = contentLocation,
            transactionId = transactionId,
            subscriptionId = effectiveSubId,
            sendAckOnDownload = true,
        )
    }

    override fun onPendingIntentResult(
        transferId: String,
        resultCode: Int,
        responseData: ByteArray?,
        httpStatusCode: Int,
    ) {
        onPendingIntentResult(
            transferId = transferId,
            resultCode = resultCode,
            responseData = responseData,
            httpStatusCode = httpStatusCode,
            transferMetadata = null,
        )
    }

    override fun onPendingIntentResult(
        transferId: String,
        resultCode: Int,
        responseData: ByteArray?,
        httpStatusCode: Int,
        transferMetadata: MmsTransferMetadata?,
    ) {
        val pendingHooks = mutableListOf<PendingHookAction>()
        processPendingIntentResultCore(
            transferId = transferId,
            resultCode = resultCode,
            responseData = responseData,
            httpStatusCode = httpStatusCode,
            transferMetadata = transferMetadata,
            onHook = pendingHooks::add,
        )
        pendingHooks.forEach { it.dispatchSync(persistenceAdapter, lifecycleHooks) }
    }

    override suspend fun onPendingIntentResultSuspend(
        transferId: String,
        resultCode: Int,
        responseData: ByteArray?,
        httpStatusCode: Int,
        transferMetadata: MmsTransferMetadata?,
    ) {
        val pendingHooks = mutableListOf<PendingHookAction>()
        processPendingIntentResultCore(
            transferId = transferId,
            resultCode = resultCode,
            responseData = responseData,
            httpStatusCode = httpStatusCode,
            transferMetadata = transferMetadata,
            onHook = pendingHooks::add,
        )
        pendingHooks.forEach { it.dispatchSuspend(persistenceAdapter, lifecycleHooks) }
    }

    @Suppress("LongParameterList")
    private fun processPendingIntentResultCore(
        transferId: String,
        resultCode: Int,
        responseData: ByteArray?,
        httpStatusCode: Int,
        transferMetadata: MmsTransferMetadata?,
        onHook: (PendingHookAction) -> Unit,
    ) {
        val transfer =
            activeTransfers.remove(transferId)
                ?: reconstructTransferOnColdStart(transferId, transferMetadata)
                ?: return
        try {
            if (!accessGuard.canAcceptInboundCustody()) {
                val error = MmsErrorMapper.defaultSmsRoleRequired()
                recordFailureState(transferId, transfer.mmsId, transfer.subscriptionId, error)
                return
            }

            when (transfer.kind) {
                MmsTransferKind.OUTBOUND_ACK -> {
                    logger.info(
                        LOG_TAG,
                        LogEvent.MMS_ACK_COMPLETED,
                        mapOf("result" to LogAttributeValue.of(resultCode)),
                    )
                }
                MmsTransferKind.OUTBOUND_SEND ->
                    handleSendCompletion(
                        transfer = transfer,
                        resultCode = resultCode,
                        responseData = responseData,
                        httpStatusCode = httpStatusCode,
                        onHook = onHook,
                    )
                MmsTransferKind.VAULT_OUTBOUND_SEND ->
                    handleVaultSendCompletion(
                        transfer = transfer,
                        resultCode = resultCode,
                        responseData = responseData,
                        httpStatusCode = httpStatusCode,
                        onHook = onHook,
                    )
                MmsTransferKind.INBOUND_DOWNLOAD ->
                    handleDownloadCompletion(
                        transfer = transfer,
                        resultCode = resultCode,
                        httpStatusCode = httpStatusCode,
                        onHook = onHook,
                    )
            }
        } finally {
            // Requirement 5: ALWAYS remove the staged PDU file and journal entry immediately upon completion
            stagingStore.deleteSlot(transfer.slotId)
            transferJournal.remove(transferId)
        }
    }

    private fun reconstructTransferOnColdStart(
        transferId: String,
        pendingIntentMetadata: MmsTransferMetadata?,
    ): ActiveTransfer? {
        val metadata = pendingIntentMetadata ?: transferJournal.find(transferId) ?: return null
        return ActiveTransfer(
            transferId = metadata.transferId,
            kind = metadata.kind,
            slotId = metadata.slotId,
            mmsId = metadata.mmsId,
            subscriptionId = metadata.subscriptionId,
            transactionId = null,
            contentLocation = null,
            sendAckOnDownload = metadata.sendAckOnDownload,
        )
    }

    @Suppress("LongParameterList")
    private fun startDownloadInternal(
        notificationMmsId: Long,
        contentLocation: String,
        transactionId: String,
        subscriptionId: Int,
        sendAckOnDownload: Boolean,
        onHook: ((PendingHookAction) -> Unit)? = null,
    ): MmsSubmissionResult {
        val downloadSlot = stagingStore.createInboundDownloadSlot()
        pruneScheduler.scheduleOrphanPrune()

        val metadata =
            registerTransfer(
                kind = MmsTransferKind.INBOUND_DOWNLOAD,
                slotId = downloadSlot.slotId,
                mmsId = notificationMmsId,
                subscriptionId = subscriptionId,
                transactionId = transactionId,
                contentLocation = contentLocation,
                sendAckOnDownload = sendAckOnDownload,
            )
        _transferStates.update { current ->
            current + (metadata.transferId to MmsTransferState.Downloading(notificationMmsId, subscriptionId, downloadSlot.slotId))
        }

        return try {
            if (notificationMmsId > 0L) {
                persistenceAdapter.markInboundDownloading(notificationMmsId)
            }
            val pendingIntent = buildCallbackPendingIntent(MmsTransferResultReceiver.ACTION_MMS_DOWNLOADED, metadata)
            smsManagerGateway.downloadMultimediaMessage(
                subscriptionId = subscriptionId,
                locationUrl = contentLocation,
                contentUri = downloadSlot.contentUri,
                configOverrides = null,
                downloadedIntent = pendingIntent,
            )
            logger.info(LOG_TAG, LogEvent.INBOUND_MMS_DOWNLOAD_DISPATCHED)
            MmsSubmissionResult.InFlight(metadata.transferId, notificationMmsId, downloadSlot.contentUri, downloadSlot.slotId)
        } catch (t: Throwable) {
            cleanupFailedDispatch(metadata.transferId, downloadSlot.slotId)
            persistenceAdapter.markInboundDownloadFailed(notificationMmsId, retryable = true)
            val error = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_UNSPECIFIED)
            recordFailureState(metadata.transferId, notificationMmsId, subscriptionId, error)
            val hookAction =
                PendingHookAction.InboundDownloadFailed(
                    occurredAtEpochMs = clockEpochMs(),
                    notificationMmsId = notificationMmsId,
                    subscriptionId = subscriptionId,
                    error = error,
                    notificationRow = null,
                )
            if (onHook != null) {
                onHook(hookAction)
            } else {
                hookAction.dispatchSync(persistenceAdapter, lifecycleHooks)
            }
            logger.error(LOG_TAG, LogEvent.INBOUND_MMS_DOWNLOAD_FAILED, throwable = t)
            MmsSubmissionResult.Rejected(error)
        }
    }

    private fun handleSendCompletion(
        transfer: ActiveTransfer,
        resultCode: Int,
        responseData: ByteArray?,
        httpStatusCode: Int,
        onHook: (PendingHookAction) -> Unit,
    ) {
        if (resultCode != Activity.RESULT_OK) {
            persistenceAdapter.markOutboundFailed(transfer.mmsId)
            val error = MmsErrorMapper.mapSmsManagerError(resultCode, httpStatusCode)
            recordFailureState(transfer.transferId, transfer.mmsId, transfer.subscriptionId, error)
            onHook(
                PendingHookAction.OutboundFailed(
                    mmsId = transfer.mmsId,
                    subscriptionId = transfer.subscriptionId,
                    error = error,
                ),
            )
            logger.warn(
                LOG_TAG,
                LogEvent.OUTBOUND_MMS_FAILED,
                mapOf(
                    "code" to LogAttributeValue.of(error.code),
                    "platform" to LogAttributeValue.of(resultCode),
                ),
            )
            return
        }

        val sendConf =
            responseData
                ?.takeIf { it.isNotEmpty() }
                ?.let { MmsPduCodec.decode(it, decoderLimits) }
                ?.let { (it as? MmsDecodeResult.Success)?.pdu as? SendConfPdu }

        if (sendConf != null && !sendConf.responseStatus.isSuccess) {
            persistenceAdapter.markOutboundFailed(transfer.mmsId, sendConf.responseStatus)
            val error = MmsErrorMapper.mapSendConfFailure(sendConf.responseStatus)
            recordFailureState(transfer.transferId, transfer.mmsId, transfer.subscriptionId, error)
            onHook(
                PendingHookAction.OutboundFailed(
                    mmsId = transfer.mmsId,
                    subscriptionId = transfer.subscriptionId,
                    error = error,
                ),
            )
            logger.warn(
                LOG_TAG,
                LogEvent.OUTBOUND_MMS_FAILED,
                mapOf("status" to LogAttributeValue.of(sendConf.responseStatus)),
            )
            return
        }

        finalizeOutboundSent(
            transfer = transfer,
            serverMessageId = sendConf?.messageId,
            onHook = onHook,
        )
    }

    private fun finalizeOutboundSent(
        transfer: ActiveTransfer,
        serverMessageId: String?,
        onHook: (PendingHookAction) -> Unit,
    ) {
        val sentAt = EpochMillis(clockEpochMs())
        persistenceAdapter.markOutboundSent(
            mmsId = transfer.mmsId,
            serverMessageId = serverMessageId,
            sentAt = sentAt,
        )
        _transferStates.update { current ->
            current + (transfer.transferId to MmsTransferState.Sent(transfer.mmsId, transfer.subscriptionId))
        }
        onHook(
            PendingHookAction.OutboundCompleted(
                mmsId = transfer.mmsId,
                subscriptionId = transfer.subscriptionId,
                completedAtEpochMs = sentAt.value,
            ),
        )
        logger.info(LOG_TAG, LogEvent.OUTBOUND_MMS_COMPLETED)
    }

    private fun handleVaultSendCompletion(
        transfer: ActiveTransfer,
        resultCode: Int,
        responseData: ByteArray?,
        httpStatusCode: Int,
        onHook: (PendingHookAction) -> Unit,
    ) {
        val nowMillis = clockEpochMs()
        if (resultCode != Activity.RESULT_OK) {
            val error = MmsErrorMapper.mapSmsManagerError(resultCode, httpStatusCode)
            recordVaultSendFailure(transfer, error, responseStatus = null, updatedAtMillis = nowMillis, onHook = onHook)
            logger.warn(
                LOG_TAG,
                LogEvent.OUTBOUND_MMS_FAILED,
                mapOf("code" to LogAttributeValue.of(error.code), "platform" to LogAttributeValue.of(resultCode)),
            )
            return
        }

        val sendConf =
            responseData
                ?.takeIf { it.isNotEmpty() }
                ?.let { MmsPduCodec.decode(it, decoderLimits) }
                ?.let { (it as? MmsDecodeResult.Success)?.pdu as? SendConfPdu }

        if (sendConf != null && !sendConf.responseStatus.isSuccess) {
            val error = MmsErrorMapper.mapSendConfFailure(sendConf.responseStatus)
            recordVaultSendFailure(
                transfer = transfer,
                error = error,
                responseStatus = sendConf.responseStatus.wireOctet,
                updatedAtMillis = nowMillis,
                onHook = onHook,
            )
            logger.warn(LOG_TAG, LogEvent.OUTBOUND_MMS_FAILED, mapOf("status" to LogAttributeValue.of(sendConf.responseStatus)))
            return
        }

        if (transfer.mmsId > 0L) {
            trackerStore.removeMmsSendFailure(VaultMmsUriContract.buildUri(transfer.mmsId).toString())
        }
        _transferStates.update { current ->
            current + (transfer.transferId to MmsTransferState.Sent(transfer.mmsId, transfer.subscriptionId))
        }
        onHook(
            PendingHookAction.VaultOutboundStatusUpdate(
                messageMetaId = transfer.mmsId,
                msgBox = Telephony.Mms.MESSAGE_BOX_SENT,
                serverMessageId = sendConf?.messageId,
                responseStatus = sendConf?.responseStatus?.wireOctet,
                updatedAtMillis = nowMillis,
                vaultTrashDaoProvider = vaultTrashDaoProvider,
            ),
        )
        logger.info(LOG_TAG, LogEvent.OUTBOUND_MMS_COMPLETED)
    }

    private fun recordVaultSendFailure(
        transfer: ActiveTransfer,
        error: MmsUiErrorState,
        responseStatus: Int?,
        updatedAtMillis: Long,
        onHook: (PendingHookAction) -> Unit,
    ) {
        if (transfer.mmsId > 0L) {
            trackerStore.saveMmsSendFailure(VaultMmsUriContract.buildUri(transfer.mmsId).toString(), error)
        }
        recordFailureState(transfer.transferId, transfer.mmsId, transfer.subscriptionId, error)
        onHook(
            PendingHookAction.VaultOutboundStatusUpdate(
                messageMetaId = transfer.mmsId,
                msgBox = Telephony.Mms.MESSAGE_BOX_FAILED,
                serverMessageId = null,
                responseStatus = responseStatus,
                updatedAtMillis = updatedAtMillis,
                vaultTrashDaoProvider = vaultTrashDaoProvider,
            ),
        )
    }

    private fun handleDownloadCompletion(
        transfer: ActiveTransfer,
        resultCode: Int,
        httpStatusCode: Int,
        onHook: (PendingHookAction) -> Unit,
    ) {
        val notificationRow =
            if (transfer.mmsId > 0L) {
                runCatching { persistenceAdapter.readTransferRowForCustody(transfer.mmsId) }.getOrNull()
            } else {
                null
            }
        if (resultCode != Activity.RESULT_OK) {
            val error = MmsErrorMapper.mapSmsManagerError(resultCode, httpStatusCode)
            recordInboundDownloadFailure(transfer, error, notificationRow, onHook)
            logger.warn(
                LOG_TAG,
                LogEvent.INBOUND_MMS_DOWNLOAD_FAILED,
                mapOf(
                    "code" to LogAttributeValue.of(error.code),
                    "platform" to LogAttributeValue.of(resultCode),
                ),
            )
            return
        }

        val downloadedBytes =
            runCatching {
                stagingStore.readStagedPduBytes(transfer.slotId, decoderLimits.maxPduBytes)
            }.getOrElse { t ->
                val error = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_IO_ERROR)
                recordInboundDownloadFailure(transfer, error, notificationRow, onHook)
                logger.error(LOG_TAG, LogEvent.INBOUND_MMS_DOWNLOAD_FAILED, throwable = t)
                return
            }

        when (val decoded = MmsPduCodec.decode(downloadedBytes, decoderLimits)) {
            is MmsDecodeResult.Rejected -> {
                val error = MmsErrorMapper.corruptPayload(decoded.reason, canRetryDownload = true)
                recordInboundDownloadFailure(transfer, error, notificationRow, onHook)
                logger.warn(
                    LOG_TAG,
                    LogEvent.INBOUND_MMS_DOWNLOAD_FAILED,
                    mapOf("reason" to LogAttributeValue.of(decoded.reason)),
                )
            }
            is MmsDecodeResult.Success -> {
                persistDecodedRetrieveConf(
                    transfer = transfer,
                    notificationRow = notificationRow,
                    decodedPdu = decoded.pdu,
                    onHook = onHook,
                )
            }
        }
    }

    private fun persistDecodedRetrieveConf(
        transfer: ActiveTransfer,
        notificationRow: PersistedMmsTransferRow?,
        decodedPdu: com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPdu,
        onHook: (PendingHookAction) -> Unit,
    ) {
        val retrieveConf = decodedPdu as? RetrieveConfPdu
        if (retrieveConf == null) {
            val error =
                MmsErrorMapper.corruptPayload(
                    reason =
                        com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeFailureReason
                            .UNSUPPORTED_OR_MISSING_MESSAGE_TYPE,
                    canRetryDownload = true,
                )
            recordInboundDownloadFailure(transfer, error, notificationRow, onHook)
            return
        }
        if (!retrieveConf.retrieveStatus.isSuccess) {
            val error = MmsErrorMapper.mapRetrieveConfFailure(retrieveConf.retrieveStatus)
            recordInboundDownloadFailure(transfer, error, notificationRow, onHook)
            logger.warn(
                LOG_TAG,
                LogEvent.INBOUND_MMS_DOWNLOAD_FAILED,
                mapOf("status" to LogAttributeValue.of(retrieveConf.retrieveStatus)),
            )
            return
        }

        val receivedAt = EpochMillis(clockEpochMs())
        val persistedId =
            persistenceAdapter.persistRetrievedMms(
                pdu = retrieveConf,
                subscriptionId = transfer.subscriptionId,
                receivedAt = receivedAt,
                supersededNotificationMmsId = transfer.mmsId,
            )
        _transferStates.update { current ->
            current + (transfer.transferId to MmsTransferState.Downloaded(persistedId, transfer.subscriptionId))
        }
        logger.info(
            LOG_TAG,
            LogEvent.INBOUND_MMS_PERSISTED,
            mapOf("parts" to LogAttributeValue.of(retrieveConf.parts.size)),
        )

        if (transfer.sendAckOnDownload) {
            val ackTxId =
                retrieveConf.transactionId?.takeIf { it.isNotBlank() }
                    ?: transfer.transactionId?.takeIf { it.isNotBlank() }
                    ?: notificationRow?.transactionId
            val ackLocation = transfer.contentLocation ?: notificationRow?.contentLocation
            if (!ackTxId.isNullOrBlank()) {
                sendQuietAcknowledgeInd(ackTxId, transfer.subscriptionId, ackLocation)
            }
        }
        onHook(
            PendingHookAction.InboundCompleted(
                persistedMmsId = persistedId,
                retrieveConf = retrieveConf,
                subscriptionId = transfer.subscriptionId,
                receivedAtEpochMs = receivedAt.value,
            ),
        )
    }

    private fun recordInboundDownloadFailure(
        transfer: ActiveTransfer,
        error: MmsUiErrorState,
        notificationRow: PersistedMmsTransferRow?,
        onHook: (PendingHookAction) -> Unit,
    ) {
        val nowMillis = clockEpochMs()
        val expirySeconds = if (transfer.mmsId > 0L) readNotificationExpirySecondsOrNull(transfer.mmsId) else null
        val isTerminalNotification =
            com.mysmsapp.privatesms.core.telephony.MmsNotificationIndVaultPolicy.isTerminalNotificationInd(
                pduMessageType = notificationRow?.messageType ?: TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                status =
                    if (error.canRetry) {
                        TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE
                    } else {
                        TelephonyCustodyContract.MMS_STATUS_PERMANENT_FAILURE
                    },
                expirySeconds = expirySeconds,
                nowMillis = nowMillis,
            )
        val effectiveRetryable = error.canRetry && !isTerminalNotification
        val effectiveError = if (effectiveRetryable == error.canRetry) error else error.copy(canRetry = false)
        if (transfer.mmsId > 0L) {
            persistenceAdapter.markInboundDownloadFailed(transfer.mmsId, retryable = effectiveRetryable)
        }
        recordFailureState(transfer.transferId, transfer.mmsId, transfer.subscriptionId, effectiveError)
        onHook(
            PendingHookAction.InboundDownloadFailed(
                occurredAtEpochMs = nowMillis,
                notificationMmsId = transfer.mmsId,
                subscriptionId = transfer.subscriptionId,
                error = effectiveError,
                notificationRow = notificationRow,
            ),
        )
    }

    private fun readNotificationExpirySecondsOrNull(mmsId: Long): Long? =
        runCatching {
            val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
            context.contentResolver
                .query(
                    rowUri,
                    arrayOf(Telephony.Mms.EXPIRY),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val idx = cursor.getColumnIndex(Telephony.Mms.EXPIRY)
                    if (idx >= 0 && !cursor.isNull(idx)) cursor.getLong(idx) else null
                }
        }.getOrNull()

    private fun sendQuietNotifyResp(
        transactionId: String,
        status: MmsDeliveryStatus,
        subscriptionId: Int,
    ) {
        val pdu = NotifyRespIndPdu(transactionId = transactionId, status = status)
        dispatchControlPdu(MmsPduCodec.encode(pdu), subscriptionId, locationUrl = null)
    }

    private fun sendQuietAcknowledgeInd(
        transactionId: String,
        subscriptionId: Int,
        locationUrl: String?,
    ) {
        val pdu = AcknowledgeIndPdu(transactionId = transactionId)
        dispatchControlPdu(MmsPduCodec.encode(pdu), subscriptionId, locationUrl = locationUrl)
    }

    private fun dispatchControlPdu(
        encodedBytes: ByteArray,
        subscriptionId: Int,
        locationUrl: String?,
    ) {
        val slot = runCatching { stagingStore.stageOutboundPdu(encodedBytes) }.getOrNull() ?: return
        pruneScheduler.scheduleOrphanPrune()
        val metadata =
            registerTransfer(
                kind = MmsTransferKind.OUTBOUND_ACK,
                slotId = slot.slotId,
                mmsId = 0L,
                subscriptionId = subscriptionId,
                transactionId = null,
                contentLocation = locationUrl,
                sendAckOnDownload = false,
            )
        try {
            val pi = buildCallbackPendingIntent(MmsTransferResultReceiver.ACTION_MMS_SENT, metadata)
            smsManagerGateway.sendMultimediaMessage(
                subscriptionId = subscriptionId,
                contentUri = slot.contentUri,
                locationUrl = locationUrl,
                configOverrides = null,
                sentIntent = pi,
            )
        } catch (_: Throwable) {
            cleanupFailedDispatch(metadata.transferId, slot.slotId)
        }
    }

    private fun registerTransfer(
        kind: MmsTransferKind,
        slotId: String,
        mmsId: Long,
        subscriptionId: Int,
        transactionId: String?,
        contentLocation: String?,
        sendAckOnDownload: Boolean,
    ): MmsTransferMetadata {
        val transferId = newTransferId()
        val metadata =
            MmsTransferMetadata(
                transferId = transferId,
                kind = kind,
                slotId = slotId,
                mmsId = mmsId,
                subscriptionId = subscriptionId,
                sendAckOnDownload = sendAckOnDownload,
                createdAtEpochMs = clockEpochMs(),
            )
        activeTransfers[transferId] =
            ActiveTransfer(
                transferId = transferId,
                kind = kind,
                slotId = slotId,
                mmsId = mmsId,
                subscriptionId = subscriptionId,
                transactionId = transactionId,
                contentLocation = contentLocation,
                sendAckOnDownload = sendAckOnDownload,
            )
        transferJournal.record(metadata)
        return metadata
    }

    private fun cleanupFailedDispatch(
        transferId: String,
        slotId: String,
    ) {
        activeTransfers.remove(transferId)
        transferJournal.remove(transferId)
        stagingStore.deleteSlot(slotId)
    }

    private fun buildCallbackPendingIntent(
        action: String,
        metadata: MmsTransferMetadata,
    ): PendingIntent = buildTransferCallbackPendingIntent(context, requestCodeCounter.incrementAndGet(), action, metadata)

    private fun recordFailureState(
        transferKey: String,
        mmsId: Long?,
        subId: Int,
        error: MmsUiErrorState,
    ) {
        _transferStates.update { current ->
            current + (transferKey to MmsTransferState.Failed(mmsId, subId, error))
        }
    }

    private fun newTransferId(): String = UUID.randomUUID().toString()

    companion object {
        internal const val LOG_TAG: String = "MmsTransport"
    }
}

private sealed interface PendingHookAction {
    fun dispatchSync(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
    )

    suspend fun dispatchSuspend(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
    )

    data class InboundCompleted(
        val persistedMmsId: Long,
        val retrieveConf: RetrieveConfPdu,
        val subscriptionId: Int,
        val receivedAtEpochMs: Long,
    ) : PendingHookAction {
        override fun dispatchSync(
            persistenceAdapter: MmsProviderPersistenceAdapter,
            lifecycleHooks: MmsTransferLifecycleHooks,
        ) {
            MmsTransferHookDispatcher.dispatchInboundCompleted(
                persistenceAdapter,
                lifecycleHooks,
                persistedMmsId,
                retrieveConf,
                subscriptionId,
                receivedAtEpochMs,
            )
        }

        override suspend fun dispatchSuspend(
            persistenceAdapter: MmsProviderPersistenceAdapter,
            lifecycleHooks: MmsTransferLifecycleHooks,
        ) {
            MmsTransferHookDispatcher.dispatchInboundCompletedSuspend(
                persistenceAdapter,
                lifecycleHooks,
                persistedMmsId,
                retrieveConf,
                subscriptionId,
                receivedAtEpochMs,
            )
        }
    }

    data class InboundDeferred(
        val notificationMmsId: Long,
        val notificationInd: NotificationIndPdu,
        val subscriptionId: Int,
        val receivedAtEpochMs: Long,
    ) : PendingHookAction {
        override fun dispatchSync(
            persistenceAdapter: MmsProviderPersistenceAdapter,
            lifecycleHooks: MmsTransferLifecycleHooks,
        ) {
            MmsTransferHookDispatcher.dispatchInboundDeferred(
                persistenceAdapter,
                lifecycleHooks,
                notificationMmsId,
                notificationInd,
                subscriptionId,
                receivedAtEpochMs,
            )
        }

        override suspend fun dispatchSuspend(
            persistenceAdapter: MmsProviderPersistenceAdapter,
            lifecycleHooks: MmsTransferLifecycleHooks,
        ) {
            MmsTransferHookDispatcher.dispatchInboundDeferredSuspend(
                persistenceAdapter,
                lifecycleHooks,
                notificationMmsId,
                notificationInd,
                subscriptionId,
                receivedAtEpochMs,
            )
        }
    }

    data class InboundDownloadFailed(
        val occurredAtEpochMs: Long,
        val notificationMmsId: Long,
        val subscriptionId: Int,
        val error: MmsUiErrorState,
        val notificationRow: PersistedMmsTransferRow?,
    ) : PendingHookAction {
        override fun dispatchSync(
            persistenceAdapter: MmsProviderPersistenceAdapter,
            lifecycleHooks: MmsTransferLifecycleHooks,
        ) {
            MmsTransferHookDispatcher.dispatchInboundDownloadFailed(
                persistenceAdapter,
                lifecycleHooks,
                occurredAtEpochMs,
                notificationMmsId,
                subscriptionId,
                error,
                notificationRow,
            )
        }

        override suspend fun dispatchSuspend(
            persistenceAdapter: MmsProviderPersistenceAdapter,
            lifecycleHooks: MmsTransferLifecycleHooks,
        ) {
            MmsTransferHookDispatcher.dispatchInboundDownloadFailedSuspend(
                persistenceAdapter,
                lifecycleHooks,
                occurredAtEpochMs,
                notificationMmsId,
                subscriptionId,
                error,
                notificationRow,
            )
        }
    }

    data class OutboundCompleted(
        val mmsId: Long,
        val subscriptionId: Int,
        val completedAtEpochMs: Long,
    ) : PendingHookAction {
        override fun dispatchSync(
            persistenceAdapter: MmsProviderPersistenceAdapter,
            lifecycleHooks: MmsTransferLifecycleHooks,
        ) {
            MmsTransferHookDispatcher.dispatchOutboundCompleted(
                lifecycleHooks = lifecycleHooks,
                mmsId = mmsId,
                subscriptionId = subscriptionId,
                completedAtEpochMs = completedAtEpochMs,
            )
        }

        override suspend fun dispatchSuspend(
            persistenceAdapter: MmsProviderPersistenceAdapter,
            lifecycleHooks: MmsTransferLifecycleHooks,
        ) {
            MmsTransferHookDispatcher.dispatchOutboundCompletedSuspend(
                lifecycleHooks = lifecycleHooks,
                mmsId = mmsId,
                subscriptionId = subscriptionId,
                completedAtEpochMs = completedAtEpochMs,
            )
        }
    }

    data class OutboundFailed(
        val mmsId: Long,
        val subscriptionId: Int,
        val error: MmsUiErrorState,
    ) : PendingHookAction {
        override fun dispatchSync(
            persistenceAdapter: MmsProviderPersistenceAdapter,
            lifecycleHooks: MmsTransferLifecycleHooks,
        ) {
            MmsTransferHookDispatcher.dispatchOutboundFailed(
                persistenceAdapter,
                lifecycleHooks,
                mmsId,
                subscriptionId,
                error,
            )
        }

        override suspend fun dispatchSuspend(
            persistenceAdapter: MmsProviderPersistenceAdapter,
            lifecycleHooks: MmsTransferLifecycleHooks,
        ) {
            MmsTransferHookDispatcher.dispatchOutboundFailedSuspend(
                persistenceAdapter,
                lifecycleHooks,
                mmsId,
                subscriptionId,
                error,
            )
        }
    }

    data class VaultOutboundStatusUpdate(
        val messageMetaId: Long,
        val msgBox: Int,
        val serverMessageId: String?,
        val responseStatus: Int?,
        val updatedAtMillis: Long,
        val vaultTrashDaoProvider: (() -> VaultTrashDao?)?,
    ) : PendingHookAction {
        override fun dispatchSync(
            persistenceAdapter: MmsProviderPersistenceAdapter,
            lifecycleHooks: MmsTransferLifecycleHooks,
        ) {
            runBlocking {
                dispatchSuspend(persistenceAdapter, lifecycleHooks)
            }
        }

        override suspend fun dispatchSuspend(
            persistenceAdapter: MmsProviderPersistenceAdapter,
            lifecycleHooks: MmsTransferLifecycleHooks,
        ) {
            val dao =
                vaultTrashDaoProvider?.let { provider ->
                    runCatching { provider.invoke() }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                } ?: return
            runCatching {
                dao.updateVaultOutboundMmsSendState(
                    messageMetaId = messageMetaId,
                    msgBox = msgBox,
                    responseStatus = responseStatus,
                    serverMessageId = serverMessageId,
                    updatedAtMillis = updatedAtMillis,
                )
            }.onFailure { if (it is CancellationException) throw it }
        }
    }
}

private data class ActiveTransfer(
    val transferId: String,
    val kind: MmsTransferKind,
    val slotId: String,
    val mmsId: Long,
    val subscriptionId: Int,
    val transactionId: String?,
    val contentLocation: String?,
    val sendAckOnDownload: Boolean,
)

@Suppress("LongParameterList")
private fun buildOutboundSendReq(
    request: OutboundMmsRequest,
    requestedDeliveryReport: Boolean,
    carrierConfig: com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig,
    attachmentPreparer: MmsAttachmentPreparer,
    transactionId: String,
    now: EpochMillis,
): SendReqPdu {
    val preparedAttachments =
        attachmentPreparer.prepareAttachments(
            attachments = request.attachments,
            carrierConfig = carrierConfig,
        )
    val parts =
        SmilDocumentBuilder.assembleMultipartRelatedParts(
            textBody = request.textBody,
            textCharsetMibEnum = request.textCharsetMibEnum,
            attachments = preparedAttachments,
        )
    return SendReqPdu(
        transactionId = transactionId,
        dateEpochSeconds = now.toMmsProviderSeconds(),
        from = null, // Emit WAP-209 Insert-address-token (0x81) so carrier MMSC stamps SIM MSISDN
        to = request.recipients.mapNotNull { it.trim().takeIf(String::isNotEmpty)?.let(::MmsAddress) },
        cc = request.ccRecipients.mapNotNull { it.trim().takeIf(String::isNotEmpty)?.let(::MmsAddress) },
        bcc = request.bccRecipients.mapNotNull { it.trim().takeIf(String::isNotEmpty)?.let(::MmsAddress) },
        subject =
            request.subject?.takeIf { it.isNotBlank() }?.let {
                MmsEncodedText(it, request.textCharsetMibEnum)
            },
        deliveryReport = requestedDeliveryReport || carrierConfig.deliveryReportsEnabled,
        readReport = request.requestReadReport || carrierConfig.readReportsEnabled,
        parts = parts,
    )
}

private sealed interface OutboundSendPreparation {
    data class Ready(
        val mmsId: Long,
        val subscriptionId: Int,
        val transactionId: String,
        val encodedBytes: ByteArray,
        val partCount: Int,
    ) : OutboundSendPreparation

    data class Rejected(
        val error: MmsUiErrorState,
    ) : OutboundSendPreparation
}

private data class PreparedOutboundDispatch(
    val stagedSlot: com.mysmsapp.privatesms.core.telephony.mms.staging.StagedPduSlot,
    val metadata: MmsTransferMetadata,
)

private sealed interface OutboundRetryPreparation {
    data class Ready(
        val subscriptionId: Int,
        val transactionId: String,
        val encodedBytes: ByteArray,
        val partCount: Int,
    ) : OutboundRetryPreparation

    data class Rejected(
        val subscriptionId: Int,
        val error: MmsUiErrorState,
    ) : OutboundRetryPreparation
}

@Suppress("LongParameterList")
private fun prepareOutboundRetry(
    mmsId: Long,
    subscriptionIdOverride: Int?,
    userDeliveryReportsEnabled: Boolean,
    persistenceAdapter: MmsProviderPersistenceAdapter,
    carrierConfigResolver: MmsCarrierConfigResolver,
    activeSimProvider: ActiveSimProvider,
    now: EpochMillis,
    logger: AppLogger,
): OutboundRetryPreparation {
    val persisted =
        loadFailedMmsForRetry(mmsId, subscriptionIdOverride, persistenceAdapter)
            .let { (record, rejected) -> record ?: return rejected!! }
    val requestedSubId = resolveRetrySubscriptionId(subscriptionIdOverride, persisted.subscriptionId)
    val subIdResolution = OutboundSimResolver.resolve(requestedSubId, activeSimProvider)
    if (subIdResolution !is OutboundSimResolution.Active) {
        return OutboundRetryPreparation.Rejected(
            subscriptionId = requestedSubId,
            error = MmsErrorMapper.simSubscriptionInactive(),
        )
    }
    val effectiveSubId = subIdResolution.subscriptionId ?: SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
    val carrierConfig = carrierConfigResolver.resolveForSubscription(effectiveSubId)
    val txId = "tx-${UUID.randomUUID().toString().replace("-", "").take(16)}"

    val sendReq =
        buildRetrySendReq(persisted, carrierConfig, userDeliveryReportsEnabled, txId, now)
            ?: return OutboundRetryPreparation.Rejected(
                subscriptionId = effectiveSubId,
                error = MmsErrorMapper.retrySourceUnavailable("Cannot retry MMS because recipients or parts are unavailable."),
            )
    validateRetryRecipients(sendReq, carrierConfig)?.let { error ->
        return OutboundRetryPreparation.Rejected(subscriptionId = effectiveSubId, error = error)
    }

    val encodedBytes = MmsPduCodec.encode(sendReq)
    if (encodedBytes.size > carrierConfig.maxMessageSizeBytes) {
        val error = MmsErrorMapper.payloadTooLarge(encodedBytes.size, carrierConfig.maxMessageSizeBytes)
        logger.warn(
            DefaultMmsTransportCoordinator.LOG_TAG,
            LogEvent.OUTBOUND_MMS_FAILED,
            mapOf(
                "bytes" to LogAttributeValue.of(encodedBytes.size),
                "cap" to LogAttributeValue.of(carrierConfig.maxMessageSizeBytes),
            ),
        )
        return OutboundRetryPreparation.Rejected(subscriptionId = effectiveSubId, error = error)
    }

    if (
        !persistenceAdapter.resetOutboundToOutbox(
            mmsId = mmsId,
            subscriptionId = effectiveSubId,
            transactionId = txId,
            encodedSizeBytes = encodedBytes.size,
            now = now,
            deliveryReportRequested = sendReq.deliveryReport,
        )
    ) {
        return OutboundRetryPreparation.Rejected(
            subscriptionId = effectiveSubId,
            error = MmsErrorMapper.retrySourceUnavailable("Unable to reset failed MMS for retry."),
        )
    }
    return OutboundRetryPreparation.Ready(effectiveSubId, txId, encodedBytes, sendReq.parts.size)
}

private fun loadFailedMmsForRetry(
    mmsId: Long,
    subscriptionIdOverride: Int?,
    persistenceAdapter: MmsProviderPersistenceAdapter,
): Pair<com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsRecord?, OutboundRetryPreparation.Rejected?> {
    val persisted =
        persistenceAdapter.readPersistedMessage(mmsId)
            ?: return null to
                OutboundRetryPreparation.Rejected(
                    subscriptionId = subscriptionIdOverride ?: SubscriptionManager.DEFAULT_SUBSCRIPTION_ID,
                    error = MmsErrorMapper.retrySourceUnavailable("Failed MMS message could not be found to retry."),
                )
    if (persisted.messageBox != Telephony.Mms.MESSAGE_BOX_FAILED) {
        return null to
            OutboundRetryPreparation.Rejected(
                subscriptionId = resolveRetrySubscriptionId(subscriptionIdOverride, persisted.subscriptionId),
                error = MmsErrorMapper.retrySourceUnavailable("MMS message is not in a failed state for retry."),
            )
    }
    return persisted to null
}

private fun buildTransferCallbackPendingIntent(
    context: Context,
    requestCode: Int,
    action: String,
    metadata: MmsTransferMetadata,
): PendingIntent {
    val explicitIntent =
        Intent(context, MmsTransferResultReceiver::class.java).apply {
            this.action = action
            setPackage(context.packageName)
            data = "privatesms-mms://transfer/${metadata.transferId}".toUri()
            putExtra(MmsTransferResultReceiver.EXTRA_TRANSFER_ID, metadata.transferId)
            putExtra(MmsTransferResultReceiver.EXTRA_TRANSFER_KIND, metadata.kind.name)
            putExtra(MmsTransferResultReceiver.EXTRA_SLOT_ID, metadata.slotId)
            putExtra(MmsTransferResultReceiver.EXTRA_MMS_ID, metadata.mmsId)
            putExtra(MmsTransferResultReceiver.EXTRA_SUBSCRIPTION_ID, metadata.subscriptionId)
            putExtra(MmsTransferResultReceiver.EXTRA_SEND_ACK_ON_DOWNLOAD, metadata.sendAckOnDownload)
        }
    return requireNotNull(
        PendingIntentCompat.getBroadcast(
            context,
            requestCode,
            explicitIntent,
            PendingIntent.FLAG_UPDATE_CURRENT,
            true,
        ),
    )
}

private fun resolveRetrySubscriptionId(
    subscriptionIdOverride: Int?,
    persistedSubscriptionId: Int,
): Int =
    subscriptionIdOverride
        ?.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0 }
        ?: persistedSubscriptionId.takeIf { it >= 0 }
        ?: SubscriptionManager.DEFAULT_SUBSCRIPTION_ID

private fun validateRetryRecipients(
    sendReq: SendReqPdu,
    carrierConfig: com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig,
): MmsUiErrorState? {
    val totalRecipients = sendReq.to.size + sendReq.cc.size + sendReq.bcc.size
    return when {
        totalRecipients > carrierConfig.recipientLimit ->
            MmsErrorMapper.recipientLimitExceeded(totalRecipients, carrierConfig.recipientLimit)
        totalRecipients > 1 && !carrierConfig.groupMmsEnabled ->
            MmsErrorMapper.groupMmsUnsupported()
        else -> null
    }
}

private fun buildRetrySendReq(
    persisted: com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsRecord,
    carrierConfig: com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig,
    userDeliveryReportsEnabled: Boolean,
    transactionId: String,
    now: EpochMillis,
): SendReqPdu? {
    val toList = extractPersistedAddresses(persisted.addresses, Wap209Headers.TO)
    val ccList = extractPersistedAddresses(persisted.addresses, Wap209Headers.CC)
    val bccList = extractPersistedAddresses(persisted.addresses, Wap209Headers.BCC)
    val parts = reconstructPersistedParts(persisted.parts)
    if (toList.isEmpty() && ccList.isEmpty() && bccList.isEmpty()) return null
    if (parts.isEmpty()) return null
    return SendReqPdu(
        transactionId = transactionId,
        dateEpochSeconds = now.toMmsProviderSeconds(),
        from = null,
        to = toList,
        cc = ccList,
        bcc = bccList,
        subject =
            persisted.subject?.takeIf { it.isNotBlank() }?.let {
                MmsEncodedText(it, persisted.subjectCharset ?: MmsCharset.MIB_UTF_8)
            },
        deliveryReport = userDeliveryReportsEnabled || carrierConfig.deliveryReportsEnabled,
        readReport = carrierConfig.readReportsEnabled,
        parts = parts,
    )
}

private fun extractPersistedAddresses(
    addresses: List<PersistedMmsAddress>,
    addrType: Int,
): List<MmsAddress> =
    addresses
        .filter { it.addrType == addrType }
        .mapNotNull { entry ->
            entry.address.trim().takeIf { it.isNotEmpty() }?.let { trimmed ->
                MmsAddress(address = trimmed, charsetMibEnum = entry.charsetMibEnum)
            }
        }

private fun reconstructPersistedParts(persistedParts: List<PersistedMmsPart>): List<MmsPart> =
    persistedParts
        .sortedBy { part ->
            if (part.contentType.equals(WspContentTypeCodec.MIME_SMIL, ignoreCase = true)) 0 else 1
        }.mapNotNull { part ->
            val payload =
                part.binaryBytes
                    ?: part.text?.let { text ->
                        MmsCharset.encodeText(text, part.charsetMibEnum ?: MmsCharset.MIB_UTF_8)
                    }
                    ?: return@mapNotNull null
            MmsPart(
                contentType = part.contentType,
                payload = payload,
                contentId = part.contentId,
                contentLocation = part.contentLocation,
                name = part.name,
                filename = part.filename,
                charsetMibEnum = part.charsetMibEnum,
            )
        }
