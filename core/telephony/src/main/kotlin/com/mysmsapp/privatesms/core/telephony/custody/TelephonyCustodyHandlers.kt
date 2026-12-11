package com.mysmsapp.privatesms.core.telephony.custody

import android.app.Activity
import android.app.PendingIntent
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SmsMessage
import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsTimestampStore
import com.mysmsapp.privatesms.core.telephony.MmsUris
import com.mysmsapp.privatesms.core.telephony.NormalizedMessageTimestamps
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.manifest.MmsDownloadResultReceiver
import com.mysmsapp.privatesms.core.telephony.manifest.QuickReplySendStatusReceiver
import com.mysmsapp.privatesms.core.telephony.mms.MmsNotificationIndParser
import com.mysmsapp.privatesms.core.telephony.mms.MmsStagingProvider
import com.mysmsapp.privatesms.core.telephony.putSmsTimestamps
import com.mysmsapp.privatesms.core.telephony.schedule.SmsSegmentSplitter
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Provider URI and download status constants aligned with AOSP `SmsProvider` and `MmsProvider`.
 */
object TelephonyCustodyContract {
    val SMS_FAILED_CONTENT_URI: Uri = Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, "failed")

    const val MMS_MESSAGE_TYPE_NOTIFICATION_IND = 130 // 0x82
    const val MMS_MESSAGE_TYPE_RETRIEVE_CONF = 132 // 0x84

    const val MMS_STATUS_UNSTARTED = 128 // 0x80
    const val MMS_STATUS_DOWNLOADING = 129 // 0x81
    const val MMS_STATUS_TRANSIENT_FAILURE = 130 // 0x82 (retryable download status)
    const val MMS_STATUS_PERMANENT_FAILURE = 135 // 0x87

    const val MMS_ADDR_TYPE_FROM = 137 // PduHeaders.FROM (0x89)
    const val MMS_CHARSET_UTF8 = 106 // CharacterSets.UTF_8
}

/**
 * Checks cellular data availability for MMS retrieval without requiring `ACCESS_NETWORK_STATE`
 * or `INTERNET` permissions (preserving zero network permissions in the `offline` flavor).
 */
interface MobileDataAvailabilityChecker {
    fun isMobileDataAvailable(): Boolean
}

@Singleton
class SystemMobileDataAvailabilityChecker @Inject constructor(
    @ApplicationContext private val context: Context,
) : MobileDataAvailabilityChecker {

    override fun isMobileDataAvailable(): Boolean {
        val airplaneModeOn = runCatching {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.AIRPLANE_MODE_ON,
                0,
            ) != 0
        }.getOrDefault(false)
        if (airplaneModeOn) return false

        val mobileDataSetting = runCatching {
            Settings.Global.getInt(context.contentResolver, "mobile_data", 1)
        }.getOrDefault(1)
        return mobileDataSetting != 0
    }
}

/**
 * Gateway wrapping Android [SmsManager] operations for SMS sending and carrier MMS multimedia
 * retrieval across `minSdk 26` to `targetSdk 35`.
 */
interface SmsTransportGateway {
    fun sendTextSms(
        subId: Int,
        destinationAddress: String,
        body: String,
        sentIntent: PendingIntent?,
    )

    fun sendTextSms(
        subId: Int,
        destinationAddress: String,
        body: String,
        sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
    ) {
        sendTextSms(
            subId = subId,
            destinationAddress = destinationAddress,
            body = body,
            sentIntent = sentIntentFactory(0, 1),
        )
    }

    fun downloadMultimediaMessage(
        subId: Int,
        contentLocation: String,
        destinationContentUri: Uri,
        downloadedIntent: PendingIntent?,
    )
}

@Singleton
class AndroidSmsTransportGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : SmsTransportGateway {

    override fun sendTextSms(
        subId: Int,
        destinationAddress: String,
        body: String,
        sentIntent: PendingIntent?,
    ) {
        sendTextSms(
            subId = subId,
            destinationAddress = destinationAddress,
            body = body,
            sentIntentFactory = { _, _ -> sentIntent },
        )
    }

    override fun sendTextSms(
        subId: Int,
        destinationAddress: String,
        body: String,
        sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
    ) {
        val smsManager = resolveSmsManager(subId)
        val parts = resolveParts(smsManager, body)
        if (parts.size > 1) {
            val sentIntents = ArrayList<PendingIntent?>(parts.size).apply {
                for (index in parts.indices) {
                    add(sentIntentFactory(index, parts.size))
                }
            }
            smsManager.sendMultipartTextMessage(
                destinationAddress,
                null,
                parts,
                sentIntents,
                null,
            )
        } else {
            smsManager.sendTextMessage(
                destinationAddress,
                null,
                body,
                sentIntentFactory(0, 1),
                null,
            )
        }
    }

    private fun resolveParts(smsManager: SmsManager, body: String): ArrayList<String> {
        val divided = runCatching { smsManager.divideMessage(body) }.getOrNull()
        if (divided != null && divided.size > 1) {
            return divided
        }
        val fallbackSlices = SmsSegmentSplitter.split(body, smsManager)
        if (fallbackSlices.size > 1) {
            return ArrayList(fallbackSlices.map { it.text })
        }
        return divided?.takeIf { it.isNotEmpty() } ?: arrayListOf(body)
    }

    override fun downloadMultimediaMessage(
        subId: Int,
        contentLocation: String,
        destinationContentUri: Uri,
        downloadedIntent: PendingIntent?,
    ) {
        val smsManager = resolveSmsManager(subId)
        smsManager.downloadMultimediaMessage(
            context,
            contentLocation,
            destinationContentUri,
            null,
            downloadedIntent,
        )
    }

    private fun resolveSmsManager(subId: Int): SmsManager {
        val effectiveSubId = if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && subId >= 0) {
            subId
        } else {
            SubscriptionManager.getDefaultSmsSubscriptionId()
        }
        val hasValidSub = effectiveSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && effectiveSubId >= 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val base = context.getSystemService(SmsManager::class.java)
            if (base != null) {
                return if (hasValidSub) base.createForSubscriptionId(effectiveSubId) else base
            }
        }
        @Suppress("DEPRECATION")
        return if (hasValidSub) {
            SmsManager.getSmsManagerForSubscriptionId(effectiveSubId)
        } else {
            SmsManager.getDefault()
        }
    }
}

/**
 * Reassembles inbound multipart `SMS_DELIVER` segments, preserves `sub_id` and carrier `DATE_SENT`,
 * inserts into `Telephony.Sms.Inbox.CONTENT_URI`, and posts redacted notifications.
 */
@Singleton
class InboundSmsPersistenceHandler private constructor(
    private val context: Context,
    private val notificationDispatcher: SmsNotificationDispatcher,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val notificationPrivacyFilterProvider: (() -> MessageNotificationPrivacyFilter?)?,
    private val telephonySyncReconcilerProvider: (() -> TelephonySyncReconciler?)?,
    private val logger: AppLogger,
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        notificationDispatcher: SmsNotificationDispatcher,
        backgroundInboxSorter: BackgroundInboxSorter,
        notificationPrivacyFilter: Lazy<MessageNotificationPrivacyFilter>,
        telephonySyncReconciler: Lazy<TelephonySyncReconciler>,
        logger: AppLogger,
    ) : this(
        context = context,
        notificationDispatcher = notificationDispatcher,
        backgroundInboxSorter = backgroundInboxSorter,
        notificationPrivacyFilterProvider = { notificationPrivacyFilter.get() },
        telephonySyncReconcilerProvider = { telephonySyncReconciler.get() },
        logger = logger,
    )

    constructor(
        context: Context,
        notificationDispatcher: SmsNotificationDispatcher,
        backgroundInboxSorter: BackgroundInboxSorter,
        logger: AppLogger = PrivacySafeLogger(),
        notificationPrivacyFilter: MessageNotificationPrivacyFilter? = null,
        telephonySyncReconciler: TelephonySyncReconciler? = null,
    ) : this(
        context = context,
        notificationDispatcher = notificationDispatcher,
        backgroundInboxSorter = backgroundInboxSorter,
        notificationPrivacyFilterProvider = notificationPrivacyFilter?.let { filter -> { filter } },
        telephonySyncReconcilerProvider = telephonySyncReconciler?.let { reconciler -> { reconciler } },
        logger = logger,
    )

    fun persistInboundSms(
        messages: Array<SmsMessage>,
        subId: Int,
        receivedAtEpochMs: Long = System.currentTimeMillis(),
    ): Uri? {
        if (messages.isEmpty()) return null

        val sender = messages.firstNotNullOfOrNull { part ->
            (part.originatingAddress ?: part.displayOriginatingAddress)?.takeIf { it.isNotBlank() }
        }.orEmpty()

        val fullBody = messages.joinToString(separator = "") { part ->
            part.displayMessageBody ?: part.messageBody.orEmpty()
        }

        val firstPart = messages.first()
        val carrierDateSentMs = firstPart.timestampMillis.coerceAtLeast(0L)
        val resolvedThreadId = resolveOrCreateThreadIdSafely(sender)

        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, sender)
            put(Telephony.Sms.BODY, fullBody)
            putSmsTimestamps(
                NormalizedMessageTimestamps(
                    date = EpochMillis(receivedAtEpochMs),
                    dateSent = EpochMillis(carrierDateSentMs),
                ),
            )
            put(Telephony.Sms.READ, 0)
            put(Telephony.Sms.SEEN, 0)
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
            put(Telephony.Sms.SUBSCRIPTION_ID, subId)
            put(Telephony.Sms.PROTOCOL, firstPart.protocolIdentifier)
            put(Telephony.Sms.REPLY_PATH_PRESENT, if (firstPart.isReplyPathPresent) 1 else 0)
            firstPart.serviceCenterAddress?.takeIf { it.isNotBlank() }?.let { smsc ->
                put(Telephony.Sms.SERVICE_CENTER, smsc)
            }
            resolvedThreadId?.let { threadId ->
                put(Telephony.Sms.THREAD_ID, threadId)
            }
        }

        val insertedUri = context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
        logger.info(
            "InboundSmsCustody",
            LogEvent.INBOUND_SMS_PERSISTED,
            mapOf("segments" to LogAttributeValue.of(messages.size)),
        )
        telephonySyncReconcilerProvider?.let { provider ->
            runCatching {
                provider.invoke()?.let { reconciler ->
                    runBlocking(Dispatchers.IO) {
                        reconciler.reconcileWithProvider(triggeredUri = insertedUri?.toString())
                    }
                }
            }
        }
        val allowNotification = notificationPrivacyFilterProvider?.let { provider ->
            runCatching {
                provider.invoke()?.let { filter ->
                    runBlocking(Dispatchers.IO) {
                        filter.shouldPostIncomingNotification(
                            threadId = resolvedThreadId,
                            senderAddress = sender,
                            providerMessageUri = insertedUri?.toString(),
                        )
                    }
                }
            }.getOrNull()
        } ?: true
        if (allowNotification) {
            notificationDispatcher.notifyIncomingSms(
                messageUri = insertedUri,
                sender = sender,
                body = fullBody,
                subId = subId,
                threadId = resolvedThreadId,
            )
        }
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
        return insertedUri
    }

    private fun resolveOrCreateThreadIdSafely(address: String): Long? {
        if (address.isBlank()) return null
        return runCatching {
            Telephony.Threads.getOrCreateThreadId(context, address)
        }.getOrNull()?.takeIf { it > 0L }
    }
}

data class PersistedInboundMmsResult(
    val mmsUri: Uri,
    val mmsId: Long,
    val downloadTriggered: Boolean,
    val retryableDownloadPending: Boolean,
)

/**
 * Parses MMS `NotificationInd` WAP push payloads, writes second-scaled metadata and sender `addr`
 * rows to `content://mms` via [MmsTimestampStore] and [MmsUris], triggers
 * `SmsManager.downloadMultimediaMessage`, and stores a retryable download status when mobile data
 * is unavailable or transfer initiation fails.
 */
@Singleton
class InboundMmsPersistenceHandler private constructor(
    private val context: Context,
    private val smsTransportGateway: SmsTransportGateway,
    private val mobileDataChecker: MobileDataAvailabilityChecker,
    private val notificationDispatcher: SmsNotificationDispatcher,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val notificationPrivacyFilterProvider: (() -> MessageNotificationPrivacyFilter?)?,
    private val telephonySyncReconcilerProvider: (() -> TelephonySyncReconciler?)?,
    private val logger: AppLogger,
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        smsTransportGateway: SmsTransportGateway,
        mobileDataChecker: MobileDataAvailabilityChecker,
        notificationDispatcher: SmsNotificationDispatcher,
        backgroundInboxSorter: BackgroundInboxSorter,
        notificationPrivacyFilter: Lazy<MessageNotificationPrivacyFilter>,
        telephonySyncReconciler: Lazy<TelephonySyncReconciler>,
        logger: AppLogger,
    ) : this(
        context = context,
        smsTransportGateway = smsTransportGateway,
        mobileDataChecker = mobileDataChecker,
        notificationDispatcher = notificationDispatcher,
        backgroundInboxSorter = backgroundInboxSorter,
        notificationPrivacyFilterProvider = { notificationPrivacyFilter.get() },
        telephonySyncReconcilerProvider = { telephonySyncReconciler.get() },
        logger = logger,
    )

    constructor(
        context: Context,
        smsTransportGateway: SmsTransportGateway,
        mobileDataChecker: MobileDataAvailabilityChecker,
        notificationDispatcher: SmsNotificationDispatcher,
        backgroundInboxSorter: BackgroundInboxSorter,
        logger: AppLogger = PrivacySafeLogger(),
        notificationPrivacyFilter: MessageNotificationPrivacyFilter? = null,
        telephonySyncReconciler: TelephonySyncReconciler? = null,
    ) : this(
        context = context,
        smsTransportGateway = smsTransportGateway,
        mobileDataChecker = mobileDataChecker,
        notificationDispatcher = notificationDispatcher,
        backgroundInboxSorter = backgroundInboxSorter,
        notificationPrivacyFilterProvider = notificationPrivacyFilter?.let { filter -> { filter } },
        telephonySyncReconcilerProvider = telephonySyncReconciler?.let { reconciler -> { reconciler } },
        logger = logger,
    )

    fun persistAndDownloadInboundMms(
        wapPushPduBytes: ByteArray,
        subId: Int,
        receivedAtEpochMs: Long = System.currentTimeMillis(),
    ): PersistedInboundMmsResult? {
        val parsed = MmsNotificationIndParser.parse(
            pduBytes = wapPushPduBytes,
            receivedAtEpochSeconds = receivedAtEpochMs / 1000L,
        ) ?: return null

        val dataAvailable = mobileDataChecker.isMobileDataAvailable()
        val initialStatus = if (dataAvailable) {
            TelephonyCustodyContract.MMS_STATUS_DOWNLOADING
        } else {
            TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE
        }

        val threadId = parsed.fromAddress?.takeIf { it.isNotBlank() }?.let { sender ->
            runCatching { Telephony.Threads.getOrCreateThreadId(context, sender) }
                .getOrNull()
                ?.takeIf { it > 0L }
        }

        val mmsValues = MmsTimestampStore.buildMmsContentValues(
            date = EpochMillis(receivedAtEpochMs),
            dateSent = parsed.dateSent,
            messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
            threadId = threadId,
            messageId = parsed.messageId,
            transactionId = parsed.transactionId,
        ).apply {
            put(Telephony.Mms.MESSAGE_TYPE, TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND)
            put(Telephony.Mms.MMS_VERSION, parsed.mmsVersion)
            put(Telephony.Mms.CONTENT_LOCATION, parsed.contentLocation)
            put(Telephony.Mms.CONTENT_TYPE, "application/vnd.wap.mms-message")
            put(Telephony.Mms.MESSAGE_CLASS, parsed.messageClass)
            put(Telephony.Mms.READ, 0)
            put(Telephony.Mms.SEEN, 0)
            put(Telephony.Mms.STATUS, initialStatus)
            put(Telephony.Mms.SUBSCRIPTION_ID, subId)
            if (parsed.messageSize > 0L) {
                put(Telephony.Mms.MESSAGE_SIZE, parsed.messageSize)
            }
            if (parsed.expiryEpochSeconds > 0L) {
                put(Telephony.Mms.EXPIRY, parsed.expiryEpochSeconds)
            }
            if (!parsed.subject.isNullOrBlank()) {
                put(Telephony.Mms.SUBJECT, parsed.subject)
                put(Telephony.Mms.SUBJECT_CHARSET, TelephonyCustodyContract.MMS_CHARSET_UTF8)
            }
        }

        val mmsUri = context.contentResolver.insert(Telephony.Mms.CONTENT_URI, mmsValues) ?: return null
        val mmsId = runCatching { ContentUris.parseId(mmsUri) }.getOrDefault(-1L)

        if (mmsId > 0L && !parsed.fromAddress.isNullOrBlank()) {
            val addrValues = ContentValues().apply {
                put(Telephony.Mms.Addr.MSG_ID, mmsId)
                put(Telephony.Mms.Addr.ADDRESS, parsed.fromAddress)
                put(Telephony.Mms.Addr.TYPE, TelephonyCustodyContract.MMS_ADDR_TYPE_FROM)
                put(Telephony.Mms.Addr.CHARSET, TelephonyCustodyContract.MMS_CHARSET_UTF8)
            }
            runCatching {
                context.contentResolver.insert(MmsUris.addrUriForMessage(mmsId), addrValues)
            }
        }

        var downloadTriggered = false
        var retryablePending = !dataAvailable

        if (dataAvailable && mmsId > 0L) {
            val stagingUri = MmsStagingProvider.createStagingUri(context, mmsId)
            val downloadedPendingIntent = buildMmsDownloadResultPendingIntent(
                mmsId = mmsId,
                stagingUri = stagingUri,
            )
            try {
                smsTransportGateway.downloadMultimediaMessage(
                    subId = subId,
                    contentLocation = parsed.contentLocation,
                    destinationContentUri = stagingUri,
                    downloadedIntent = downloadedPendingIntent,
                )
                downloadTriggered = true
            } catch (e: Exception) {
                retryablePending = true
                markMmsDownloadRetryable(mmsId)
                logger.warn(
                    "InboundMmsCustody",
                    LogEvent.INBOUND_MMS_DOWNLOAD_DEFERRED,
                )
            }
        }

        logger.info(
            "InboundMmsCustody",
            LogEvent.INBOUND_MMS_PERSISTED,
            mapOf(
                "downloadTriggered" to LogAttributeValue.of(downloadTriggered),
                "retryPending" to LogAttributeValue.of(retryablePending),
            ),
        )
        telephonySyncReconcilerProvider?.let { provider ->
            runCatching {
                provider.invoke()?.let { reconciler ->
                    runBlocking(Dispatchers.IO) {
                        reconciler.reconcileWithProvider(triggeredUri = mmsUri.toString())
                    }
                }
            }
        }
        val allowNotification = notificationPrivacyFilterProvider?.let { provider ->
            runCatching {
                provider.invoke()?.let { filter ->
                    runBlocking(Dispatchers.IO) {
                        filter.shouldPostIncomingNotification(
                            threadId = threadId,
                            senderAddress = parsed.fromAddress,
                            providerMessageUri = mmsUri.toString(),
                        )
                    }
                }
            }.getOrNull()
        } ?: true
        if (allowNotification) {
            notificationDispatcher.notifyIncomingMms(
                mmsUri = mmsUri,
                sender = parsed.fromAddress,
                subject = parsed.subject,
                retryableDownloadPending = retryablePending,
                subId = subId,
                threadId = threadId,
            )
        }
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()

        return PersistedInboundMmsResult(
            mmsUri = mmsUri,
            mmsId = mmsId,
            downloadTriggered = downloadTriggered,
            retryableDownloadPending = retryablePending,
        )
    }

    internal fun markMmsDownloadRetryable(mmsId: Long) {
        if (mmsId <= 0L) return
        val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
        val update = ContentValues().apply {
            put(Telephony.Mms.STATUS, TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE)
        }
        runCatching { context.contentResolver.update(rowUri, update, null, null) }
    }

    internal fun markMmsDownloadCompleted(mmsId: Long, stagingUri: Uri?) {
        if (mmsId <= 0L) return
        val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
        val update = ContentValues().apply {
            put(Telephony.Mms.STATUS, TelephonyCustodyContract.MMS_STATUS_UNSTARTED)
            put(Telephony.Mms.MESSAGE_TYPE, TelephonyCustodyContract.MMS_MESSAGE_TYPE_RETRIEVE_CONF)
        }
        runCatching { context.contentResolver.update(rowUri, update, null, null) }
        if (stagingUri != null) {
            runCatching { context.contentResolver.delete(stagingUri, null, null) }
        }
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
    }

    private fun buildMmsDownloadResultPendingIntent(mmsId: Long, stagingUri: Uri): PendingIntent {
        val explicitIntent = Intent(context, MmsDownloadResultReceiver::class.java).apply {
            setPackage(context.packageName)
            putExtra(MmsDownloadResultReceiver.EXTRA_MMS_ID, mmsId)
            putExtra(MmsDownloadResultReceiver.EXTRA_STAGING_URI, stagingUri.toString())
        }
        val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        return PendingIntent.getBroadcast(
            context,
            (mmsId.hashCode() and 0x7FFFFFFF),
            explicitIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
        )
    }
}

sealed interface OutboundSmsResult {
    data class Sent(val messageUris: List<Uri>) : OutboundSmsResult
    data class Failed(val failedUris: List<Uri>, val reason: String) : OutboundSmsResult
}

/**
 * Sends outbound SMS messages (for `HeadlessSmsSendService` call quick-replies, in-thread replies,
 * and explicit user-confirmed `ComposeScreen` taps), persists rows to `Telephony.Sms.Outbox.CONTENT_URI`
 * (`MESSAGE_TYPE_OUTBOX`) before radio dispatch, transitions them to `MESSAGE_TYPE_SENT` only after
 * carrier confirmation of all parts via `QuickReplySendStatusReceiver`, or marks them
 * `MESSAGE_TYPE_FAILED` with a `failed_messages` alert on error.
 */
@Singleton
class OutboundSmsCustodyHandler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val smsTransportGateway: SmsTransportGateway,
    private val notificationDispatcher: SmsNotificationDispatcher,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val logger: AppLogger = PrivacySafeLogger(),
) {

    private class OutboundPartTracker(
        val totalParts: Int,
        val succeededParts: MutableSet<Int> = mutableSetOf(),
        var hasFailed: Boolean = false,
        var notifiedFailure: Boolean = false,
    )

    private val partTrackers = ConcurrentHashMap<String, OutboundPartTracker>()

    fun sendAndPersistSms(
        recipients: List<String>,
        body: String,
        subId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        timestampEpochMs: Long = System.currentTimeMillis(),
    ): OutboundSmsResult {
        val cleanedRecipients = recipients.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanedRecipients.isEmpty() || body.isBlank()) {
            return OutboundSmsResult.Failed(emptyList(), "Missing recipient or message text")
        }

        val dispatchedUris = ArrayList<Uri>()
        val failedUris = ArrayList<Uri>()

        for (recipient in cleanedRecipients) {
            val outboxUri = insertProviderSmsRow(
                targetUri = Telephony.Sms.Outbox.CONTENT_URI,
                messageType = Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                recipient = recipient,
                body = body,
                subId = subId,
                timestampEpochMs = timestampEpochMs,
            )
            if (outboxUri != null) {
                partTrackers.remove(outboxUri.toString())
            }
            try {
                smsTransportGateway.sendTextSms(
                    subId = subId,
                    destinationAddress = recipient,
                    body = body,
                    sentIntentFactory = { partIndex, totalParts ->
                        buildSendStatusPendingIntent(
                            smsUri = outboxUri,
                            recipient = recipient,
                            partIndex = partIndex,
                            totalParts = totalParts,
                            requestCode = computePartRequestCode(
                                smsUri = outboxUri,
                                recipient = recipient,
                                partIndex = partIndex,
                                timestampEpochMs = timestampEpochMs,
                            ),
                        )
                    },
                )
                if (outboxUri != null) {
                    dispatchedUris += outboxUri
                }
                logger.info("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_DISPATCHED)
            } catch (e: Exception) {
                val failedUri = if (outboxUri != null) {
                    updateSmsRowType(
                        smsUri = outboxUri,
                        messageType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                    )
                    outboxUri
                } else {
                    insertProviderSmsRow(
                        targetUri = TelephonyCustodyContract.SMS_FAILED_CONTENT_URI,
                        messageType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                        recipient = recipient,
                        body = body,
                        subId = subId,
                        timestampEpochMs = timestampEpochMs,
                    )
                }
                if (failedUri != null) {
                    failedUris += failedUri
                }
                logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED, throwable = e)
                notificationDispatcher.notifyFailedMessage(
                    messageUri = failedUri,
                    recipient = recipient,
                )
            }
        }

        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()

        return if (failedUris.isEmpty() && dispatchedUris.isNotEmpty()) {
            OutboundSmsResult.Sent(dispatchedUris)
        } else {
            OutboundSmsResult.Failed(failedUris, "One or more messages failed to send")
        }
    }

    /**
     * Resets a failed outbound SMS row to `MESSAGE_TYPE_OUTBOX` and dispatches it again
     * on the selected SIM subscription.
     */
    fun retryFailedSms(
        smsUri: Uri,
        subIdOverride: Int? = null,
        timestampEpochMs: Long = System.currentTimeMillis(),
    ): OutboundSmsResult {
        val row = readSmsRowForRetry(smsUri)
            ?: return OutboundSmsResult.Failed(listOf(smsUri), "Failed message not found")
        val recipient = row.recipient.trim()
        val body = row.body
        if (recipient.isEmpty() || body.isBlank()) {
            return OutboundSmsResult.Failed(listOf(smsUri), "Missing recipient or message text")
        }

        val effectiveSubId = subIdOverride
            ?.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0 }
            ?: row.subId

        partTrackers.remove(smsUri.toString())

        val resetValues = ContentValues().apply {
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_OUTBOX)
            put(Telephony.Sms.DATE, timestampEpochMs)
            put(Telephony.Sms.DATE_SENT, 0L)
            put(Telephony.Sms.SUBSCRIPTION_ID, effectiveSubId)
        }
        runCatching { context.contentResolver.update(smsUri, resetValues, null, null) }

        return try {
            smsTransportGateway.sendTextSms(
                subId = effectiveSubId,
                destinationAddress = recipient,
                body = body,
                sentIntentFactory = { partIndex, totalParts ->
                    buildSendStatusPendingIntent(
                        smsUri = smsUri,
                        recipient = recipient,
                        partIndex = partIndex,
                        totalParts = totalParts,
                        requestCode = computePartRequestCode(
                            smsUri = smsUri,
                            recipient = recipient,
                            partIndex = partIndex,
                            timestampEpochMs = timestampEpochMs,
                        ),
                    )
                },
            )
            logger.info("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_DISPATCHED)
            backgroundInboxSorter.refreshInboxIfAuthorized()
            OutboundSmsResult.Sent(listOf(smsUri))
        } catch (e: Exception) {
            updateSmsRowType(smsUri = smsUri, messageType = Telephony.Sms.MESSAGE_TYPE_FAILED)
            logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED, throwable = e)
            notificationDispatcher.notifyFailedMessage(
                messageUri = smsUri,
                recipient = recipient,
            )
            backgroundInboxSorter.refreshInboxIfAuthorized()
            OutboundSmsResult.Failed(listOf(smsUri), "Retry dispatch failed")
        }
    }

    internal fun onSendStatusResult(
        smsUri: Uri?,
        recipient: String,
        partIndex: Int,
        totalParts: Int,
        resultCode: Int,
        timestampEpochMs: Long = System.currentTimeMillis(),
    ) {
        val effectiveTotalParts = totalParts.coerceAtLeast(1)
        val trackerKey = smsUri?.toString()
        val tracker = if (trackerKey != null) {
            partTrackers.computeIfAbsent(trackerKey) {
                OutboundPartTracker(totalParts = effectiveTotalParts)
            }
        } else {
            OutboundPartTracker(totalParts = effectiveTotalParts)
        }

        if (resultCode != Activity.RESULT_OK) {
            var shouldNotify = false
            synchronized(tracker) {
                tracker.hasFailed = true
                if (!tracker.notifiedFailure) {
                    tracker.notifiedFailure = true
                    shouldNotify = true
                }
            }
            if (smsUri != null) {
                updateSmsRowType(
                    smsUri = smsUri,
                    messageType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                )
            }
            if (shouldNotify) {
                val resolvedRecipient = recipient.trim().ifEmpty {
                    smsUri?.let { readSmsRowForRetry(it)?.recipient.orEmpty() }.orEmpty()
                }
                notificationDispatcher.notifyFailedMessage(
                    messageUri = smsUri,
                    recipient = resolvedRecipient,
                )
            }
            logger.warn(
                "OutboundSmsCustody",
                LogEvent.OUTBOUND_SMS_FAILED,
                mapOf(
                    "partIndex" to LogAttributeValue.of(partIndex),
                    "totalParts" to LogAttributeValue.of(effectiveTotalParts),
                    "resultCode" to LogAttributeValue.of(resultCode),
                ),
            )
            backgroundInboxSorter.refreshInboxIfAuthorized()
            return
        }

        var allPartsSucceeded = false
        synchronized(tracker) {
            if (!tracker.hasFailed) {
                tracker.succeededParts.add(partIndex.coerceAtLeast(0))
                if (tracker.succeededParts.size >= tracker.totalParts) {
                    allPartsSucceeded = true
                }
            }
        }

        if (allPartsSucceeded) {
            if (smsUri != null) {
                updateSmsRowType(
                    smsUri = smsUri,
                    messageType = Telephony.Sms.MESSAGE_TYPE_SENT,
                    dateSentEpochMs = timestampEpochMs,
                )
            }
            if (trackerKey != null) {
                partTrackers.remove(trackerKey)
            }
            backgroundInboxSorter.refreshInboxIfAuthorized()
        }
    }

    internal fun markDispatchedSmsFailed(smsUri: Uri?, recipient: String = "") {
        onSendStatusResult(
            smsUri = smsUri,
            recipient = recipient,
            partIndex = 0,
            totalParts = 1,
            resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
        )
    }

    private data class RetrySmsRow(
        val recipient: String,
        val body: String,
        val subId: Int,
    )

    private fun readSmsRowForRetry(smsUri: Uri): RetrySmsRow? {
        return runCatching {
            context.contentResolver.query(
                smsUri,
                arrayOf(
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.SUBSCRIPTION_ID,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val subIdx = cursor.getColumnIndex(Telephony.Sms.SUBSCRIPTION_ID)
                RetrySmsRow(
                    recipient = if (addrIdx >= 0 && !cursor.isNull(addrIdx)) cursor.getString(addrIdx).orEmpty() else "",
                    body = if (bodyIdx >= 0 && !cursor.isNull(bodyIdx)) cursor.getString(bodyIdx).orEmpty() else "",
                    subId = if (subIdx >= 0 && !cursor.isNull(subIdx)) cursor.getInt(subIdx) else SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                )
            }
        }.getOrNull()
    }

    private fun updateSmsRowType(
        smsUri: Uri,
        messageType: Int,
        dateSentEpochMs: Long? = null,
    ) {
        val values = ContentValues().apply {
            put(Telephony.Sms.TYPE, messageType)
            if (dateSentEpochMs != null) {
                put(Telephony.Sms.DATE_SENT, dateSentEpochMs)
            }
        }
        notificationDispatcher.notifyFailedMessage(messageUri = smsUri, recipient = "")
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
    }

    private fun insertProviderSmsRow(
        targetUri: Uri,
        messageType: Int,
        recipient: String,
        body: String,
        subId: Int,
        timestampEpochMs: Long,
    ): Uri? {
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, recipient)
            put(Telephony.Sms.BODY, body)
            putSmsTimestamps(
                NormalizedMessageTimestamps(
                    date = EpochMillis(timestampEpochMs),
                    dateSent = if (messageType == Telephony.Sms.MESSAGE_TYPE_SENT) {
                        EpochMillis(timestampEpochMs)
                    } else {
                        EpochMillis.ZERO
                    },
                ),
            )
            put(Telephony.Sms.READ, 1)
            put(Telephony.Sms.SEEN, 1)
            put(Telephony.Sms.TYPE, messageType)
            put(Telephony.Sms.SUBSCRIPTION_ID, subId)
            runCatching { Telephony.Threads.getOrCreateThreadId(context, recipient) }
                .getOrNull()
                ?.takeIf { it > 0L }
                ?.let { put(Telephony.Sms.THREAD_ID, it) }
        }
        return context.contentResolver.insert(targetUri, values)
    }

    private fun computePartRequestCode(
        smsUri: Uri?,
        recipient: String,
        partIndex: Int,
        timestampEpochMs: Long,
    ): Int {
        val baseHash = (smsUri?.toString() ?: recipient).hashCode()
        return ((baseHash * 31) xor (partIndex * 1009) xor timestampEpochMs.hashCode()) and 0x7FFFFFFF
    }

    internal fun buildSendStatusPendingIntent(
        smsUri: Uri?,
        recipient: String,
        partIndex: Int,
        totalParts: Int,
        requestCode: Int,
    ): PendingIntent {
        val explicitIntent = Intent(context, QuickReplySendStatusReceiver::class.java).apply {
            setPackage(context.packageName)
            data = smsUri
            putExtra(QuickReplySendStatusReceiver.EXTRA_RECIPIENT, recipient)
            putExtra(QuickReplySendStatusReceiver.EXTRA_PART_INDEX, partIndex)
            putExtra(QuickReplySendStatusReceiver.EXTRA_TOTAL_PARTS, totalParts)
        }
        val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            explicitIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
        )
    }
}
