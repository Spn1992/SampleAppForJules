package com.mysmsapp.privatesms.core.telephony

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telephony.SmsManager
import com.mysmsapp.privatesms.core.common.AppDispatchers
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MmsPushNotification
import com.mysmsapp.privatesms.core.model.MmsSendRequest
import com.mysmsapp.privatesms.core.model.MmsTransferOutcome
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import java.util.Base64

/**
 * Abstracts low-level invocation of `SmsManager.sendMultimediaMessage` and
 * `SmsManager.downloadMultimediaMessage` so tests can either use Robolectric `ShadowSmsManager`
 * or verify exact IPC arguments deterministically.
 */
fun interface MultimediaIpcGateway {
    fun dispatch(call: MultimediaIpcCall)
}

sealed interface MultimediaIpcCall {
    data class Send(
        val smsManager: SmsManager,
        val context: Context,
        val contentUri: Uri,
        val locationUrl: String?,
        val configOverrides: Bundle?,
        val sentIntent: PendingIntent
    ) : MultimediaIpcCall

    data class Download(
        val smsManager: SmsManager,
        val context: Context,
        val locationUrl: String,
        val contentUri: Uri,
        val configOverrides: Bundle?,
        val downloadedIntent: PendingIntent
    ) : MultimediaIpcCall
}

class AndroidPlatformMultimediaIpcGateway : MultimediaIpcGateway {
    override fun dispatch(call: MultimediaIpcCall) {
        when (call) {
            is MultimediaIpcCall.Send -> call.smsManager.sendMultimediaMessage(
                call.context,
                call.contentUri,
                call.locationUrl,
                call.configOverrides,
                call.sentIntent
            )
            is MultimediaIpcCall.Download -> call.smsManager.downloadMultimediaMessage(
                call.context,
                call.locationUrl,
                call.contentUri,
                call.configOverrides,
                call.downloadedIntent
            )
        }
    }
}

data class InitiatedMmsTransfer(
    val transferId: String,
    val subscriptionId: Int,
    val providerUri: Uri?,
    val stagedContentUri: Uri
)

/**
 * Orchestrates outbound MMS sending and inbound MMS downloading via platform `SmsManager` IPC,
 * scoped `FileProvider` staging, carrier-limit compression, and `Telephony.Mms` + encrypted DB persistence.
 * Contains ZERO HTTP client sockets and works identically in `standard` and `offline` flavors.
 */
class PlatformMmsClient(
    private val context: Context,
    private val smsManagerProvider: SubscriptionSmsManagerProvider,
    private val carrierConfigReader: MmsCarrierConfigReader,
    private val payloadBuilder: MmsPduPayloadBuilder,
    private val stagingFileManager: MmsStagingFileManager,
    private val persistenceCoordinator: MmsPersistenceCoordinator,
    private val ipcGateway: MultimediaIpcGateway = AndroidPlatformMultimediaIpcGateway(),
    private val dispatchers: AppDispatchers = AppDispatchers(),
    private val logger: PrivacySafeLogger = PrivacySafeLogger()
) {
    /**
     * Per-process random authentication token embedded into explicit internal `PendingIntent`s
     * so `MmsTransferResultReceiver` rejects forged callback intents.
     */
    val callbackAuthToken: String = run {
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    suspend fun sendMultimediaMessage(request: MmsSendRequest): InitiatedMmsTransfer =
        withContext(dispatchers.io) {
            val bound = smsManagerProvider.resolveSmsManager(request.subscriptionId)
            val limits = carrierConfigReader.getLimitsForSubscription(bound.resolvedSubscriptionId)

            val composed = payloadBuilder.composeSendReq(request, limits)
            val outboxUri = persistenceCoordinator.persistOutboundQueued(
                sendReq = composed.sendReq,
                subscriptionId = bound.resolvedSubscriptionId,
                pduSizeBytes = composed.pduBytes.size,
                isGroupMms = request.recipients.size > 1
            )

            val staged = stagingFileManager.stageOutboundPdu(
                transferId = request.transferId,
                pduBytes = composed.pduBytes
            )

            val pendingIntent = createCallbackPendingIntent(
                transferId = staged.transferId,
                isInboundDownload = false,
                subscriptionId = bound.resolvedSubscriptionId,
                providerUri = outboxUri,
                stagedContentUri = staged.contentUri,
                parseContentDisposition = limits.supportMmsContentDisposition
            )

            try {
                ipcGateway.dispatch(
                    MultimediaIpcCall.Send(
                        smsManager = bound.smsManager,
                        context = context,
                        contentUri = staged.contentUri,
                        locationUrl = null,
                        configOverrides = null,
                        sentIntent = pendingIntent
                    )
                )
                logger.i(
                    TAG,
                    "delegated_outbound_mms_ipc",
                    mapOf(
                        "subId" to bound.resolvedSubscriptionId,
                        "sizeBytes" to composed.pduBytes.size
                    )
                )
            } catch (t: Throwable) {
                stagingFileManager.cleanupTransferFile(staged.transferId, isInboundDownload = false, contentUri = staged.contentUri)
                val failedOutcome = MmsErrorMapper.mapResult(
                    resultCode = MmsErrorMapper.MMS_ERROR_IO_ERROR,
                    isInboundDownload = false
                )
                persistenceCoordinator.finalizeOutboundResult(
                    outboxUri = outboxUri,
                    outcome = failedOutcome,
                    sendConfBytes = null,
                    parseContentDisposition = limits.supportMmsContentDisposition
                )
                logger.e(TAG, "outbound_mms_ipc_exception", mapOf("subId" to bound.resolvedSubscriptionId), t)
                throw t
            }

            InitiatedMmsTransfer(
                transferId = staged.transferId,
                subscriptionId = bound.resolvedSubscriptionId,
                providerUri = outboxUri,
                stagedContentUri = staged.contentUri
            )
        }

    suspend fun downloadMultimediaMessage(
        transferId: String,
        notification: MmsPushNotification
    ): InitiatedMmsTransfer = withContext(dispatchers.io) {
        require(isValidMmscContentLocation(notification.contentLocationUrl)) {
            "Invalid MMSC content-location URL in WAP push header"
        }

        val bound = smsManagerProvider.resolveSmsManager(notification.subscriptionId)
        val limits = carrierConfigReader.getLimitsForSubscription(bound.resolvedSubscriptionId)
        val staged = stagingFileManager.createInboundDownloadTarget(transferId)
        val notificationUri = notification.notificationProviderUri?.let(Uri::parse)

        val pendingIntent = createCallbackPendingIntent(
            transferId = staged.transferId,
            isInboundDownload = true,
            subscriptionId = bound.resolvedSubscriptionId,
            providerUri = notificationUri,
            stagedContentUri = staged.contentUri,
            parseContentDisposition = limits.supportMmsContentDisposition
        )

        try {
            ipcGateway.dispatch(
                MultimediaIpcCall.Download(
                    smsManager = bound.smsManager,
                    context = context,
                    locationUrl = notification.contentLocationUrl,
                    contentUri = staged.contentUri,
                    configOverrides = null,
                    downloadedIntent = pendingIntent
                )
            )
            logger.i(
                TAG,
                "delegated_inbound_mms_ipc",
                mapOf(
                    "subId" to bound.resolvedSubscriptionId,
                    "messageSizeBytes" to notification.messageSizeBytes
                )
            )
        } catch (t: Throwable) {
            stagingFileManager.cleanupTransferFile(staged.transferId, isInboundDownload = true, contentUri = staged.contentUri)
            val failedOutcome = MmsErrorMapper.mapResult(
                resultCode = MmsErrorMapper.MMS_ERROR_IO_ERROR,
                isInboundDownload = true
            )
            persistenceCoordinator.finalizeInboundDownload(
                notificationUri = notificationUri,
                outcome = failedOutcome,
                downloadedPduBytes = null,
                subscriptionId = bound.resolvedSubscriptionId,
                parseContentDisposition = limits.supportMmsContentDisposition
            )
            logger.e(TAG, "inbound_mms_ipc_exception", mapOf("subId" to bound.resolvedSubscriptionId), t)
            throw t
        }

        InitiatedMmsTransfer(
            transferId = staged.transferId,
            subscriptionId = bound.resolvedSubscriptionId,
            providerUri = notificationUri,
            stagedContentUri = staged.contentUri
        )
    }

    /**
     * Handles the `PendingIntent` broadcast from `SmsManager.sendMultimediaMessage` or
     * `SmsManager.downloadMultimediaMessage`:
     * 1. Validates the internal callback token.
     * 2. Reads downloaded `RetrieveConf` bytes (for inbound) BEFORE wiping the staged cache file.
     * 3. Always revokes the `FileProvider` URI grant and securely wipes/deletes the staged cache file.
     * 4. Maps `MMS_ERROR_*` and updates `Telephony.Mms` + encrypted Room metadata.
     */
    suspend fun handleTransferCallback(
        resultCode: Int,
        intent: Intent
    ): MmsTransferOutcome? = withContext(dispatchers.io) {
        val token = intent.getStringExtra(EXTRA_CALLBACK_TOKEN)
        if (token != callbackAuthToken) {
            logger.w(TAG, "rejected_unauthenticated_mms_callback")
            return@withContext null
        }

        val transferId = intent.getStringExtra(EXTRA_TRANSFER_ID) ?: return@withContext null
        val isInbound = intent.getBooleanExtra(EXTRA_IS_INBOUND_DOWNLOAD, false)
        val subId = intent.getIntExtra(EXTRA_SUBSCRIPTION_ID, -1)
        val providerUri = intent.getStringExtra(EXTRA_PROVIDER_URI)?.let(Uri::parse)
        val stagedUri = intent.getStringExtra(EXTRA_STAGED_URI)?.let(Uri::parse)
        val parseDisposition = intent.getBooleanExtra(EXTRA_PARSE_CONTENT_DISPOSITION, true)

        val outcome = MmsErrorMapper.mapResult(
            resultCode = resultCode,
            isInboundDownload = isInbound,
            callbackIntent = intent
        )

        var downloadedBytes: ByteArray? = null
        try {
            if (isInbound && outcome.isSuccess) {
                val stagedFile = stagingFileManager.resolveStagedFile(transferId, isInboundDownload = true)
                if (stagedFile.exists() && stagedFile.length() > 0L) {
                    downloadedBytes = stagedFile.readBytes()
                }
            }
        } finally {
            // Requirement 5: ALWAYS delete staged PDU file when PendingIntent callback fires
            stagingFileManager.cleanupTransferFile(
                transferId = transferId,
                isInboundDownload = isInbound,
                contentUri = stagedUri
            )
        }

        if (isInbound) {
            persistenceCoordinator.finalizeInboundDownload(
                notificationUri = providerUri,
                outcome = outcome,
                downloadedPduBytes = downloadedBytes,
                subscriptionId = subId,
                parseContentDisposition = parseDisposition
            )
        } else if (providerUri != null) {
            val sendConfBytes = intent.getByteArrayExtra(SmsManager.EXTRA_MMS_DATA)
            persistenceCoordinator.finalizeOutboundResult(
                outboxUri = providerUri,
                outcome = outcome,
                sendConfBytes = sendConfBytes,
                parseContentDisposition = parseDisposition
            )
        }

        logger.i(
            TAG,
            "completed_mms_callback",
            mapOf(
                "inbound" to isInbound,
                "subId" to subId,
                "resultCode" to resultCode,
                "state" to outcome.transferState.name
            )
        )
        outcome
    }

    fun buildCallbackIntentForTestingOrInternal(
        transferId: String,
        isInboundDownload: Boolean,
        subscriptionId: Int,
        providerUri: Uri?,
        stagedContentUri: Uri,
        parseContentDisposition: Boolean = true
    ): Intent = Intent(context, MmsTransferResultReceiver::class.java).apply {
        action = ACTION_MMS_TRANSFER_RESULT
        data = Uri.parse("mms-transfer://$transferId")
        setPackage(context.packageName)
        putExtra(EXTRA_CALLBACK_TOKEN, callbackAuthToken)
        putExtra(EXTRA_TRANSFER_ID, transferId)
        putExtra(EXTRA_IS_INBOUND_DOWNLOAD, isInboundDownload)
        putExtra(EXTRA_SUBSCRIPTION_ID, subscriptionId)
        providerUri?.let { putExtra(EXTRA_PROVIDER_URI, it.toString()) }
        putExtra(EXTRA_STAGED_URI, stagedContentUri.toString())
        putExtra(EXTRA_PARSE_CONTENT_DISPOSITION, parseContentDisposition)
    }

    private fun createCallbackPendingIntent(
        transferId: String,
        isInboundDownload: Boolean,
        subscriptionId: Int,
        providerUri: Uri?,
        stagedContentUri: Uri,
        parseContentDisposition: Boolean
    ): PendingIntent {
        val explicitIntent = buildCallbackIntentForTestingOrInternal(
            transferId = transferId,
            isInboundDownload = isInboundDownload,
            subscriptionId = subscriptionId,
            providerUri = providerUri,
            stagedContentUri = stagedContentUri,
            parseContentDisposition = parseContentDisposition
        )
        // Explicit component + FLAG_MUTABLE is required on Android 12-15 so OS telephony can populate
        // resultCode, EXTRA_MMS_HTTP_STATUS, and EXTRA_MMS_DATA without violating Android 14+ implicit PendingIntent rules.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(
            context,
            transferId.hashCode(),
            explicitIntent,
            flags
        )
    }

    companion object {
        private const val TAG = "PlatformMmsClient"
        const val ACTION_MMS_TRANSFER_RESULT = "com.mysmsapp.privatesms.action.MMS_TRANSFER_RESULT"
        const val EXTRA_CALLBACK_TOKEN = "extra_callback_token"
        const val EXTRA_TRANSFER_ID = "extra_transfer_id"
        const val EXTRA_IS_INBOUND_DOWNLOAD = "extra_is_inbound_download"
        const val EXTRA_SUBSCRIPTION_ID = "extra_subscription_id"
        const val EXTRA_PROVIDER_URI = "extra_provider_uri"
        const val EXTRA_STAGED_URI = "extra_staged_uri"
        const val EXTRA_PARSE_CONTENT_DISPOSITION = "extra_parse_content_disposition"

        /**
         * Validates MMSC `X-Mms-Content-Location` URLs from WAP Push headers.
         * Note: Carrier MMSC endpoints on IMS/MMS APNs (e.g., Airtel `http://100.1.201.171:8002/...`,
         * Jio MMSC) legitimately use `http` or `https` over the private radio APN; `file://`,
         * `content://`, `javascript:`, or hostless URLs are rejected.
         */
        fun isValidMmscContentLocation(rawUrl: String?): Boolean {
            if (rawUrl.isNullOrBlank() || rawUrl.length > 2048) return false
            val parsed = runCatching { Uri.parse(rawUrl.trim()) }.getOrNull() ?: return false
            val scheme = parsed.scheme?.lowercase() ?: return false
            if (scheme != "http" && scheme != "https") return false
            val host = parsed.host
            return !host.isNullOrBlank() && !rawUrl.any { it.isISOControl() }
        }
    }
}
