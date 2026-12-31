@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.core.telephony.custody

import android.app.Activity
import android.app.PendingIntent
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.UserManager
import android.provider.Settings
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SmsMessage
import android.telephony.SubscriptionManager
import androidx.annotation.StringRes
import androidx.core.app.PendingIntentCompat
import androidx.core.content.contentValuesOf
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.ChatSnoozeStatus
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsNotificationIndVaultPolicy
import com.mysmsapp.privatesms.core.telephony.MmsTimestampStore
import com.mysmsapp.privatesms.core.telephony.MmsUris
import com.mysmsapp.privatesms.core.telephony.NormalizedMessageTimestamps
import com.mysmsapp.privatesms.core.telephony.OutboundSimResolution
import com.mysmsapp.privatesms.core.telephony.OutboundSimResolver
import com.mysmsapp.privatesms.core.telephony.OutboundSmsSignatureApplier
import com.mysmsapp.privatesms.core.telephony.R
import com.mysmsapp.privatesms.core.telephony.SmsManagerResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.UnknownSenderQuarantinePolicy
import com.mysmsapp.privatesms.core.telephony.manifest.MmsDownloadResultReceiver
import com.mysmsapp.privatesms.core.telephony.manifest.QuickReplySendStatusReceiver
import com.mysmsapp.privatesms.core.telephony.manifest.SmsDeliveryStatusReceiver
import com.mysmsapp.privatesms.core.telephony.mms.MmsNotificationIndParser
import com.mysmsapp.privatesms.core.telephony.mms.MmsStagingProvider
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeResult
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecoderLimits
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.Wap209Headers
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceHelper
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceHelper.putRetrieveConfCommonMetadata
import com.mysmsapp.privatesms.core.telephony.mms.persistence.resolveActiveSimSelfNumbers
import com.mysmsapp.privatesms.core.telephony.mms.persistence.resolveInboundMmsGroupParticipants
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.isGroupMmsParticipantSet
import com.mysmsapp.privatesms.core.telephony.putSmsTimestamps
import com.mysmsapp.privatesms.core.telephony.schedule.SmsSegmentSplitter
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Provider URI and download status constants aligned with AOSP `SmsProvider` and `MmsProvider`.
 */
object TelephonyCustodyContract {
    val SMS_FAILED_CONTENT_URI: Uri = Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, "failed")

    const val MMS_MESSAGE_TYPE_NOTIFICATION_IND = 130 // 0x82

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
class SystemMobileDataAvailabilityChecker
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : MobileDataAvailabilityChecker {
        override fun isMobileDataAvailable(): Boolean {
            val airplaneModeOn =
                runCatching {
                    Settings.Global.getInt(
                        context.contentResolver,
                        Settings.Global.AIRPLANE_MODE_ON,
                        0,
                    ) != 0
                }.getOrDefault(false)
            if (airplaneModeOn) return false

            val mobileDataSetting =
                runCatching {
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

    fun sendTextSms(
        subId: Int,
        destinationAddress: String,
        body: String,
        sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
        deliveryIntentFactory: ((partIndex: Int, totalParts: Int) -> PendingIntent?)?,
    ) {
        sendTextSms(
            subId = subId,
            destinationAddress = destinationAddress,
            body = body,
            sentIntentFactory = sentIntentFactory,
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
class AndroidSmsTransportGateway
    @Inject
    constructor(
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
            sendTextSms(
                subId = subId,
                destinationAddress = destinationAddress,
                body = body,
                sentIntentFactory = sentIntentFactory,
                deliveryIntentFactory = null,
            )
        }

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            deliveryIntentFactory: ((partIndex: Int, totalParts: Int) -> PendingIntent?)?,
        ) {
            val smsManager =
                SmsManagerResolver.resolve(
                    context = context,
                    subId = subId,
                    policy = SmsManagerResolver.SubscriptionPolicy.DEFAULT_SMS_FALLBACK,
                )
            val parts = resolveParts(smsManager, body)
            if (parts.size > 1) {
                val sentIntents = buildPartPendingIntents(parts.size, sentIntentFactory)
                val deliveryIntents =
                    deliveryIntentFactory?.let { factory -> buildPartPendingIntents(parts.size, factory) }
                smsManager.sendMultipartTextMessage(
                    destinationAddress,
                    null,
                    parts,
                    sentIntents,
                    deliveryIntents,
                )
            } else {
                smsManager.sendTextMessage(
                    destinationAddress,
                    null,
                    body,
                    sentIntentFactory(0, 1),
                    deliveryIntentFactory?.invoke(0, 1),
                )
            }
        }

        private fun buildPartPendingIntents(
            partCount: Int,
            factory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
        ): ArrayList<PendingIntent?> =
            ArrayList<PendingIntent?>(partCount).apply {
                for (index in 0 until partCount) {
                    add(factory(index, partCount))
                }
            }

        private fun resolveParts(
            smsManager: SmsManager,
            body: String,
        ): ArrayList<String> {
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
            val smsManager =
                SmsManagerResolver.resolve(
                    context = context,
                    subId = subId,
                    policy = SmsManagerResolver.SubscriptionPolicy.DEFAULT_SMS_FALLBACK,
                )
            smsManager.downloadMultimediaMessage(
                context,
                contentLocation,
                destinationContentUri,
                null,
                downloadedIntent,
            )
        }
    }

/**
 * Reassembles inbound multipart `SMS_DELIVER` segments, preserves `sub_id` and carrier `DATE_SENT`,
 * inserts into `Telephony.Sms.Inbox.CONTENT_URI`, and posts redacted notifications.
 */
@Singleton
@Suppress("LongParameterList")
class InboundSmsPersistenceHandler
    @Inject
    internal constructor(
        @ApplicationContext private val context: Context,
        private val logger: AppLogger,
        private val postPersistenceCoordinator: InboundMessagePostPersistenceCoordinator,
    ) {
        constructor(
            context: Context,
            notificationDispatcher: SmsNotificationDispatcher,
            backgroundInboxSorter: BackgroundInboxSorter,
            logger: AppLogger = PrivacySafeLogger(),
            notificationPrivacyFilter: MessageNotificationPrivacyFilter? = null,
            telephonySyncReconciler: TelephonySyncReconciler? = null,
            contactsResolver: ContactsResolver = EmptyContactsResolver,
            smsScorer: JointSmsScorer = JointSmsScorer(),
            preferenceReader: TelephonyMetadataPreferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
            scamDetector: ScamSignalBoundary = DeterministicScamDetector(),
            passbookDao: PassbookDao? = null,
            threadTriageStateDao: ThreadTriageStateDao? = null,
            scopedMoveRuleDao: ScopedMoveRuleDao? = null,
            keywordSortingRuleDao: KeywordSortingRuleDao? = null,
            trustedSenderDao: TrustedSenderDao? = null,
            singleMessageOverrideDao: SingleMessageOverrideDao? = null,
            inboxThreadSummaryDao: InboxThreadSummaryDao? = null,
            isUserUnlocked: () -> Boolean = { DirectBootGuard.isUserUnlocked(context) },
        ) : this(
            context = context,
            logger = logger,
            postPersistenceCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = notificationDispatcher,
                    backgroundInboxSorter = backgroundInboxSorter,
                    notificationPrivacyFilter = notificationPrivacyFilter,
                    telephonySyncReconciler = telephonySyncReconciler,
                    contactsResolver = contactsResolver,
                    smsScorer = smsScorer,
                    preferenceReader = preferenceReader,
                    scamDetector = scamDetector,
                    passbookDao = passbookDao,
                    threadTriageStateDao = threadTriageStateDao,
                    scopedMoveRuleDao = scopedMoveRuleDao,
                    keywordSortingRuleDao = keywordSortingRuleDao,
                    trustedSenderDao = trustedSenderDao,
                    singleMessageOverrideDao = singleMessageOverrideDao,
                    inboxThreadSummaryDao = inboxThreadSummaryDao,
                    isUserUnlocked = isUserUnlocked,
                ),
        )

        @Suppress("LongMethod")
        suspend fun persistInboundSmsSuspend(
            messages: Array<SmsMessage>,
            subId: Int,
            receivedAtEpochMs: Long = System.currentTimeMillis(),
        ): Uri? {
            if (messages.isEmpty()) return null

            val sender =
                messages
                    .firstNotNullOfOrNull { part ->
                        (part.originatingAddress ?: part.displayOriginatingAddress)?.takeIf { it.isNotBlank() }
                    }.orEmpty()

            val fullBody =
                messages.joinToString(separator = "") { part ->
                    part.displayMessageBody ?: part.messageBody.orEmpty()
                }

            val firstPart = messages.first()
            val carrierDateSentMs = firstPart.timestampMillis.coerceAtLeast(0L)
            val resolvedThreadId = resolveOrCreateThreadIdSafely(sender)

            val values =
                ContentValues().apply {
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

            val insertedUri = insertInboundSmsWithRetry(values = values, segmentCount = messages.size)
            if (insertedUri == null) {
                logger.error(
                    "InboundSmsCustody",
                    LogEvent.DATABASE_MAINTENANCE,
                    attributes =
                        mapOf(
                            "segments" to LogAttributeValue.of(messages.size),
                            "persisted" to LogAttributeValue.of(false),
                        ),
                )
                return null
            }
            logger.info(
                "InboundSmsCustody",
                LogEvent.INBOUND_SMS_PERSISTED,
                mapOf("segments" to LogAttributeValue.of(messages.size)),
            )
            postPersistenceCoordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = insertedUri,
                    sender = sender,
                    body = fullBody,
                    subId = subId,
                    threadId = resolvedThreadId,
                    receivedAtEpochMs = receivedAtEpochMs,
                ),
            )
            return insertedUri
        }

        private suspend fun insertInboundSmsWithRetry(
            values: ContentValues,
            segmentCount: Int,
        ): Uri? {
            var lastError: Throwable? = null
            for (attempt in 1..MAX_INBOUND_SMS_INSERT_ATTEMPTS) {
                val attemptResult =
                    runCatching {
                        context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
                    }
                val failure = attemptResult.exceptionOrNull()
                if (failure is CancellationException) {
                    throw failure
                }
                if (failure == null) {
                    val inserted = attemptResult.getOrNull()
                    if (inserted != null) {
                        return inserted
                    }
                    lastError = null
                } else {
                    lastError = failure
                }
                if (attempt < MAX_INBOUND_SMS_INSERT_ATTEMPTS) {
                    delay(INBOUND_SMS_INSERT_RETRY_DELAY_MS)
                }
            }
            if (lastError != null) {
                logger.error(
                    "InboundSmsCustody",
                    LogEvent.DATABASE_MAINTENANCE,
                    throwable = lastError,
                    attributes =
                        mapOf(
                            "segments" to LogAttributeValue.of(segmentCount),
                            "persisted" to LogAttributeValue.of(false),
                        ),
                )
                throw lastError
            }
            return null
        }

        private fun resolveOrCreateThreadIdSafely(address: String): Long? {
            if (address.isBlank()) return null
            return runCatching {
                Telephony.Threads.getOrCreateThreadId(context, address)
            }.getOrNull()?.takeIf { it > 0L }
        }

        companion object {
            private const val MAX_INBOUND_SMS_INSERT_ATTEMPTS = 2
            private const val INBOUND_SMS_INSERT_RETRY_DELAY_MS = 50L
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
class InboundMmsPersistenceHandler
    @Inject
    internal constructor(
        @ApplicationContext private val context: Context,
        private val smsTransportGateway: SmsTransportGateway,
        private val mobileDataChecker: MobileDataAvailabilityChecker,
        private val logger: AppLogger = PrivacySafeLogger(),
        private val postPersistenceCoordinator: InboundMessagePostPersistenceCoordinator,
        private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    ) {
        @Suppress("LongMethod", "CyclomaticComplexMethod")
        suspend fun persistAndDownloadInboundMmsSuspend(
            wapPushPduBytes: ByteArray,
            subId: Int,
            receivedAtEpochMs: Long = System.currentTimeMillis(),
            autoDownload: Boolean = true,
        ): PersistedInboundMmsResult? {
            val parsed =
                MmsNotificationIndParser.parse(
                    pduBytes = wapPushPduBytes,
                    receivedAtEpochSeconds = receivedAtEpochMs / 1000L,
                ) ?: return null

            val dataAvailable = mobileDataChecker.isMobileDataAvailable()
            val shouldDownload = autoDownload && dataAvailable
            val initialStatus =
                if (shouldDownload) {
                    TelephonyCustodyContract.MMS_STATUS_DOWNLOADING
                } else {
                    TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE
                }

            val threadId =
                parsed.fromAddress?.takeIf { it.isNotBlank() }?.let { sender ->
                    runCatching { Telephony.Threads.getOrCreateThreadId(context, sender) }
                        .getOrNull()
                        ?.takeIf { it > 0L }
                }

            val mmsValues =
                MmsTimestampStore
                    .buildMmsContentValues(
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
                val addrValues =
                    contentValuesOf(
                        Telephony.Mms.Addr.MSG_ID to mmsId,
                        Telephony.Mms.Addr.ADDRESS to parsed.fromAddress,
                        Telephony.Mms.Addr.TYPE to TelephonyCustodyContract.MMS_ADDR_TYPE_FROM,
                        Telephony.Mms.Addr.CHARSET to TelephonyCustodyContract.MMS_CHARSET_UTF8,
                    )
                runCatching {
                    context.contentResolver.insert(MmsUris.addrUriForMessage(mmsId), addrValues)
                }
            }

            var downloadTriggered = false
            var retryablePending = !shouldDownload

            if (shouldDownload && mmsId > 0L) {
                val stagingUri = MmsStagingProvider.createStagingUri(context, mmsId)
                val downloadedPendingIntent =
                    buildMmsDownloadResultPendingIntent(
                        mmsId = mmsId,
                        stagingUri = stagingUri,
                        subId = subId,
                        receivedAtEpochMs = receivedAtEpochMs,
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
            } else if (!autoDownload) {
                logger.info(
                    "InboundMmsCustody",
                    LogEvent.INBOUND_MMS_DOWNLOAD_DEFERRED,
                )
            }

            logger.info(
                "InboundMmsCustody",
                LogEvent.INBOUND_MMS_PERSISTED,
                mapOf(
                    "downloadTriggered" to LogAttributeValue.of(downloadTriggered),
                    "retryPending" to LogAttributeValue.of(retryablePending),
                ),
            )
            postPersistenceCoordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = mmsUri,
                    senderAddress = parsed.fromAddress,
                    subject = parsed.subject,
                    previewText = parsed.subject.orEmpty(),
                    retryableDownloadPending = retryablePending || downloadTriggered,
                    subId = subId,
                    threadId = threadId,
                    receivedAtEpochMs = receivedAtEpochMs,
                ),
            )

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
            val update =
                contentValuesOf(
                    Telephony.Mms.STATUS to TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
                )
            runCatching { context.contentResolver.update(rowUri, update, null, null) }
        }

        private suspend fun handleFallbackDownloadFailureSuspend(
            mmsId: Long,
            receivedAtEpochMs: Long?,
        ) {
            if (mmsId <= 0L) return
            val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
            val nowMillis = receivedAtEpochMs ?: System.currentTimeMillis()
            if (isTerminalNotificationIndRow(rowUri, nowMillis)) {
                val update =
                    contentValuesOf(
                        Telephony.Mms.STATUS to TelephonyCustodyContract.MMS_STATUS_PERMANENT_FAILURE,
                    )
                runCatching { context.contentResolver.update(rowUri, update, null, null) }
                postPersistenceCoordinator.reconcileTerminalMmsVaultIfNeeded(rowUri)
            } else {
                markMmsDownloadRetryable(mmsId)
            }
        }

        private fun isTerminalNotificationIndRow(
            rowUri: Uri,
            nowMillis: Long,
        ): Boolean {
            val metadata = readMmsNotificationIndRowMetadata(context, rowUri) ?: return false
            return MmsNotificationIndVaultPolicy.isTerminalNotificationInd(
                pduMessageType = metadata.pduMessageType,
                status = metadata.status,
                expirySeconds = metadata.expirySeconds,
                nowMillis = nowMillis,
            )
        }

        @Suppress("ReturnCount")
        internal suspend fun markMmsDownloadCompletedSuspend(
            mmsId: Long,
            stagingUri: Uri?,
            subId: Int? = null,
            receivedAtEpochMs: Long? = null,
        ): Boolean {
            if (mmsId <= 0L) return false
            if (stagingUri == null) {
                handleFallbackDownloadFailureSuspend(mmsId, receivedAtEpochMs)
                logger.warn("InboundMmsCustody", LogEvent.INBOUND_MMS_DOWNLOAD_FAILED)
                return false
            }

            val limits = MmsDecoderLimits()
            val downloadedBytes = readBoundedStagingBytes(stagingUri, limits.maxPduBytes)
            if (downloadedBytes == null || downloadedBytes.isEmpty()) {
                handleFallbackDownloadFailureSuspend(mmsId, receivedAtEpochMs)
                logger.warn("InboundMmsCustody", LogEvent.INBOUND_MMS_DOWNLOAD_FAILED)
                return false
            }

            val retrieveConf = decodeRetrieveConfOrNull(downloadedBytes, limits)
            if (retrieveConf == null) {
                handleFallbackDownloadFailureSuspend(mmsId, receivedAtEpochMs)
                logger.warn("InboundMmsCustody", LogEvent.INBOUND_MMS_DOWNLOAD_FAILED)
                return false
            }

            val persistResult = persistFallbackRetrieveConf(mmsId = mmsId, pdu = retrieveConf)
            if (persistResult == null) {
                handleFallbackDownloadFailureSuspend(mmsId, receivedAtEpochMs)
                logger.warn("InboundMmsCustody", LogEvent.INBOUND_MMS_DOWNLOAD_FAILED)
                return false
            }

            runCatching { context.contentResolver.delete(stagingUri, null, null) }
            logger.info(
                "InboundMmsCustody",
                LogEvent.INBOUND_MMS_PERSISTED,
                mapOf("parts" to LogAttributeValue.of(retrieveConf.parts.size)),
            )

            postPersistenceCoordinator.processInboundMms(
                buildFallbackPostPersistenceRequest(
                    mmsId = mmsId,
                    retrieveConf = retrieveConf,
                    resolvedThreadId = persistResult.threadId,
                    subId = subId,
                    receivedAtEpochMs = receivedAtEpochMs,
                ),
            )
            return true
        }

        private fun buildFallbackPostPersistenceRequest(
            mmsId: Long,
            retrieveConf: RetrieveConfPdu,
            resolvedThreadId: Long?,
            subId: Int?,
            receivedAtEpochMs: Long?,
        ): InboundMmsPostPersistenceRequest {
            val rowMetadata = readFallbackMmsRowMetadata(mmsId)
            val senderAddress =
                retrieveConf.from?.address?.takeIf { it.isNotBlank() }
                    ?: readExistingFromAddresses(mmsId).firstOrNull()
            val recipientAddresses =
                buildList(retrieveConf.to.size + retrieveConf.cc.size) {
                    retrieveConf.to.forEach { add(it.address) }
                    retrieveConf.cc.forEach { add(it.address) }
                }
            val selfNumbers = resolveActiveSimSelfNumbers(activeSimProvider)
            val isGroupThread =
                isGroupMmsParticipantSet(
                    senderAddress = senderAddress,
                    recipientAddresses = recipientAddresses,
                    selfNumbers = selfNumbers,
                )
            val textPreview =
                retrieveConf.parts
                    .firstOrNull { it.contentType.equals("text/plain", ignoreCase = true) }
                    ?.decodeTextPayload()
            val subject = retrieveConf.subject?.text?.takeIf { it.isNotBlank() } ?: rowMetadata?.subject
            val effectiveSubId =
                subId
                    ?: rowMetadata?.subId
                    ?: runCatching { activeSimProvider.getDefaultSmsSubscriptionId() }
                        .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
            val effectiveReceivedAtEpochMs =
                receivedAtEpochMs
                    ?: rowMetadata?.receivedAtEpochMs
                    ?: retrieveConf.dateEpochSeconds
                        .takeIf { it > 0L }
                        ?.let { EpochMillis.fromMmsProvider(it).value }
                    ?: System.currentTimeMillis()
            return InboundMmsPostPersistenceRequest(
                mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId),
                senderAddress = senderAddress,
                subject = subject,
                previewText = textPreview ?: subject.orEmpty(),
                retryableDownloadPending = false,
                subId = effectiveSubId,
                threadId = resolvedThreadId ?: rowMetadata?.threadId,
                receivedAtEpochMs = effectiveReceivedAtEpochMs,
                isGroupThread = isGroupThread,
            )
        }

        private fun readBoundedStagingBytes(
            stagingUri: Uri,
            maxBytes: Int,
        ): ByteArray? =
            runCatching {
                context.contentResolver.openInputStream(stagingUri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(STAGING_READ_BUFFER_BYTES)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > maxBytes) {
                            throw IOException("Downloaded MMS payload exceeds maximum size ($maxBytes)")
                        }
                        out.write(buffer, 0, read)
                    }
                    out.toByteArray()
                }
            }.getOrNull()

        private fun decodeRetrieveConfOrNull(
            downloadedBytes: ByteArray,
            limits: MmsDecoderLimits,
        ): RetrieveConfPdu? {
            val decoded = MmsPduCodec.decode(downloadedBytes, limits) as? MmsDecodeResult.Success ?: return null
            val retrieveConf = decoded.pdu as? RetrieveConfPdu ?: return null
            return retrieveConf.takeIf { it.retrieveStatus.isSuccess }
        }

        private data class FallbackRetrieveConfPersistResult(
            val threadId: Long?,
        )

        private data class FallbackMmsRowMetadata(
            val subId: Int?,
            val threadId: Long?,
            val receivedAtEpochMs: Long?,
            val subject: String?,
        )

        private fun parentMmsRowExists(rowUri: Uri): Boolean =
            context.contentResolver
                .query(
                    rowUri,
                    arrayOf(Telephony.Mms._ID),
                    null,
                    null,
                    null,
                )?.use { cursor -> cursor.moveToFirst() } == true

        private fun persistFallbackRetrieveConf(
            mmsId: Long,
            pdu: RetrieveConfPdu,
        ): FallbackRetrieveConfPersistResult? =
            runCatching {
                val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
                if (!parentMmsRowExists(rowUri)) return@runCatching null
                persistFallbackAddresses(mmsId, pdu)
                pdu.parts.forEachIndexed { index, part ->
                    MmsProviderPersistenceHelper.insertPartRow(context.contentResolver, mmsId, index, part)
                }
                val participants =
                    resolveInboundMmsGroupParticipants(
                        pdu = pdu,
                        activeSimProvider = activeSimProvider,
                    )
                val resolvedThreadId = resolveFallbackThreadId(participants)
                val update = buildFallbackRetrieveConfUpdateValues(pdu = pdu, threadId = resolvedThreadId)
                val updatedRows = context.contentResolver.update(rowUri, update, null, null)
                if (updatedRows <= 0) return@runCatching null
                FallbackRetrieveConfPersistResult(threadId = resolvedThreadId)
            }.getOrNull()

        private fun resolveFallbackThreadId(participants: Set<String>): Long? {
            if (participants.isEmpty()) return null
            return runCatching { Telephony.Threads.getOrCreateThreadId(context, participants) }
                .getOrNull()
                ?.takeIf { it > 0L }
        }

        private fun readFallbackMmsRowMetadata(mmsId: Long): FallbackMmsRowMetadata? =
            runCatching {
                val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
                context.contentResolver
                    .query(
                        rowUri,
                        arrayOf(
                            Telephony.Mms.SUBSCRIPTION_ID,
                            Telephony.Mms.THREAD_ID,
                            Telephony.Mms.DATE,
                            Telephony.Mms.SUBJECT,
                        ),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (!cursor.moveToFirst()) return@use null
                        val subIdx = cursor.getColumnIndex(Telephony.Mms.SUBSCRIPTION_ID)
                        val threadIdx = cursor.getColumnIndex(Telephony.Mms.THREAD_ID)
                        val dateIdx = cursor.getColumnIndex(Telephony.Mms.DATE)
                        val subjectIdx = cursor.getColumnIndex(Telephony.Mms.SUBJECT)
                        val subId = if (subIdx >= 0 && !cursor.isNull(subIdx)) cursor.getInt(subIdx) else null
                        val threadId =
                            if (threadIdx >= 0 && !cursor.isNull(threadIdx)) {
                                cursor.getLong(threadIdx).takeIf { it > 0L }
                            } else {
                                null
                            }
                        val receivedAtEpochMs =
                            if (dateIdx >= 0 && !cursor.isNull(dateIdx)) {
                                cursor.getLong(dateIdx).takeIf { it > 0L }?.let { EpochMillis.fromMmsProvider(it).value }
                            } else {
                                null
                            }
                        val subject =
                            if (subjectIdx >= 0 && !cursor.isNull(subjectIdx)) {
                                cursor.getString(subjectIdx)?.takeIf { it.isNotBlank() }
                            } else {
                                null
                            }
                        FallbackMmsRowMetadata(
                            subId = subId,
                            threadId = threadId,
                            receivedAtEpochMs = receivedAtEpochMs,
                            subject = subject,
                        )
                    }
            }.getOrNull()

        private fun persistFallbackAddresses(
            mmsId: Long,
            pdu: RetrieveConfPdu,
        ) {
            val resolver = context.contentResolver
            val existingFrom = readExistingFromAddresses(mmsId)
            pdu.from?.let { fromAddr ->
                if (fromAddr.address.isNotBlank() && fromAddr.address !in existingFrom) {
                    MmsProviderPersistenceHelper.insertAddressRow(resolver, mmsId, fromAddr, Wap209Headers.FROM)
                }
            }
            pdu.to.forEach { addr ->
                if (addr.address.isNotBlank()) {
                    MmsProviderPersistenceHelper.insertAddressRow(resolver, mmsId, addr, Wap209Headers.TO)
                }
            }
            pdu.cc.forEach { addr ->
                if (addr.address.isNotBlank()) {
                    MmsProviderPersistenceHelper.insertAddressRow(resolver, mmsId, addr, Wap209Headers.CC)
                }
            }
        }

        private fun readExistingFromAddresses(mmsId: Long): Set<String> =
            runCatching {
                context.contentResolver
                    .query(
                        MmsUris.addrUriForMessage(mmsId),
                        arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        val existing = HashSet<String>()
                        val addrIdx = cursor.getColumnIndex(Telephony.Mms.Addr.ADDRESS)
                        val typeIdx = cursor.getColumnIndex(Telephony.Mms.Addr.TYPE)
                        while (cursor.moveToNext()) {
                            if (addrIdx < 0) continue
                            val type = if (typeIdx >= 0) cursor.getInt(typeIdx) else Wap209Headers.FROM
                            if (type == Wap209Headers.FROM) {
                                cursor.getString(addrIdx)?.takeIf { it.isNotBlank() }?.let(existing::add)
                            }
                        }
                        existing
                    }.orEmpty()
            }.getOrDefault(emptySet())

        private fun buildFallbackRetrieveConfUpdateValues(
            pdu: RetrieveConfPdu,
            threadId: Long? = null,
        ): ContentValues =
            ContentValues().apply {
                put(Telephony.Mms.STATUS, TelephonyCustodyContract.MMS_STATUS_UNSTARTED)
                putRetrieveConfCommonMetadata(
                    pdu = pdu,
                    threadId = threadId,
                    writeZeroDateSent = false,
                )
            }

        companion object {
            private const val STAGING_READ_BUFFER_BYTES = 8_192
        }

        private fun buildMmsDownloadResultPendingIntent(
            mmsId: Long,
            stagingUri: Uri,
            subId: Int,
            receivedAtEpochMs: Long,
        ): PendingIntent {
            val explicitIntent =
                Intent(context, MmsDownloadResultReceiver::class.java).apply {
                    setPackage(context.packageName)
                    putExtra(MmsDownloadResultReceiver.EXTRA_MMS_ID, mmsId)
                    putExtra(MmsDownloadResultReceiver.EXTRA_STAGING_URI, stagingUri.toString())
                    putExtra(MmsDownloadResultReceiver.EXTRA_SUB_ID, subId)
                    putExtra(MmsDownloadResultReceiver.EXTRA_RECEIVED_AT_EPOCH_MS, receivedAtEpochMs)
                }
            return requireNotNull(
                PendingIntentCompat.getBroadcast(
                    context,
                    (mmsId.hashCode() and 0x7FFFFFFF),
                    explicitIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT,
                    true,
                ),
            )
        }
    }

private const val INACTIVE_SIM_FAILURE_REASON = "Selected SIM is no longer active"

sealed interface OutboundSmsResult {
    data class Sent(
        val messageUris: List<Uri>,
        val resolvedSubId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    ) : OutboundSmsResult

    data class Failed(
        val failedUris: List<Uri>,
        val reason: String,
        val failureDetails: SmsSendFailureDetails? = null,
        val mmsFailureState: MmsUiErrorState? = null,
        val persistedBodyOverride: Boolean = false,
    ) : OutboundSmsResult
}

/**
 * Sends outbound SMS messages (for `HeadlessSmsSendService` call quick-replies, in-thread replies,
 * and explicit user-confirmed `ComposeScreen` taps), persists rows to `Telephony.Sms.Outbox.CONTENT_URI`
 * (`MESSAGE_TYPE_OUTBOX`) before radio dispatch, transitions them to `MESSAGE_TYPE_SENT` only after
 * carrier confirmation of all parts via `QuickReplySendStatusReceiver`, or marks them
 * `MESSAGE_TYPE_FAILED` with a `failed_messages` alert on error.
 */
@Singleton
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
class OutboundSmsCustodyHandler(
    private val context: Context,
    private val smsTransportGateway: SmsTransportGateway,
    private val notificationDispatcher: SmsNotificationDispatcher,
    private val providerStore: TelephonySmsProviderStore,
    private val smsRoleController: SmsRoleController? = null,
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val logger: AppLogger = PrivacySafeLogger(),
    private val preferenceReader: TelephonyMetadataPreferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
    private val trackerStore: OutboundSmsTrackerStore = SharedPreferencesOutboundSmsTrackerStore(context),
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val vaultTrashDaoProvider: (() -> VaultTrashDao?)? = null,
    private val mmsTransportCoordinatorProvider: (() -> MmsTransportCoordinator?)? = null,
    private val attachmentCryptoProvider: (() -> TinkStreamingAttachmentCrypto?)? = null,
    private val mmsCarrierConfigResolver: MmsCarrierConfigResolver? = null,
    private val mmsAttachmentPreparer: MmsAttachmentPreparer = MmsAttachmentPreparer(),
    private val vaultMembershipResolverProvider: (() -> VaultMembershipResolver?)? = null,
    private val preRegisteredVaultContactsStoreProvider: (() -> VaultPreRegisteredContactsStore?)? = null,
    private val appMetadataDaoProvider: (() -> AppMetadataDao?)? = null,
    private val telephonySyncReconcilerProvider: (() -> TelephonySyncReconciler?)? = null,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        smsTransportGateway: SmsTransportGateway,
        notificationDispatcher: SmsNotificationDispatcher,
        providerStore: TelephonySmsProviderStore,
        smsRoleController: SmsRoleController,
        contactsResolver: ContactsResolver,
        preferenceReader: TelephonyMetadataPreferenceReader,
        trackerStore: OutboundSmsTrackerStore,
        activeSimProvider: ActiveSimProvider,
        vaultTrashDaoLazy: dagger.Lazy<VaultTrashDao>,
        mmsTransportCoordinatorLazy: dagger.Lazy<MmsTransportCoordinator>,
        attachmentCryptoLazy: dagger.Lazy<TinkStreamingAttachmentCrypto>,
        mmsCarrierConfigResolver: MmsCarrierConfigResolver,
        mmsAttachmentPreparer: MmsAttachmentPreparer,
        vaultMembershipResolverLazy: dagger.Lazy<VaultMembershipResolver>,
        preRegisteredVaultContactsStoreLazy: dagger.Lazy<VaultPreRegisteredContactsStore>,
        appMetadataDaoLazy: dagger.Lazy<AppMetadataDao>,
        telephonySyncReconcilerLazy: dagger.Lazy<TelephonySyncReconciler>,
    ) : this(
        context = context,
        smsTransportGateway = smsTransportGateway,
        notificationDispatcher = notificationDispatcher,
        providerStore = providerStore,
        smsRoleController = smsRoleController,
        contactsResolver = contactsResolver,
        logger = PrivacySafeLogger(),
        preferenceReader = preferenceReader,
        trackerStore = trackerStore,
        activeSimProvider = activeSimProvider,
        vaultTrashDaoProvider = { vaultTrashDaoLazy.get() },
        mmsTransportCoordinatorProvider = { mmsTransportCoordinatorLazy.get() },
        attachmentCryptoProvider = { attachmentCryptoLazy.get() },
        mmsCarrierConfigResolver = mmsCarrierConfigResolver,
        mmsAttachmentPreparer = mmsAttachmentPreparer,
        vaultMembershipResolverProvider = { vaultMembershipResolverLazy.get() },
        preRegisteredVaultContactsStoreProvider = { preRegisteredVaultContactsStoreLazy.get() },
        appMetadataDaoProvider = { appMetadataDaoLazy.get() },
        telephonySyncReconcilerProvider = { telephonySyncReconcilerLazy.get() },
    )

    constructor(
        context: Context,
        smsTransportGateway: SmsTransportGateway,
        notificationDispatcher: SmsNotificationDispatcher,
        backgroundInboxSorter: BackgroundInboxSorter,
        logger: AppLogger = PrivacySafeLogger(),
        contactsResolver: ContactsResolver = EmptyContactsResolver,
        preferenceReader: TelephonyMetadataPreferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
        activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    ) : this(
        context = context,
        smsTransportGateway = smsTransportGateway,
        notificationDispatcher = notificationDispatcher,
        providerStore = TelephonySmsProviderStore(context, backgroundInboxSorter),
        smsRoleController = null,
        contactsResolver = contactsResolver,
        logger = logger,
        preferenceReader = preferenceReader,
        activeSimProvider = activeSimProvider,
    )

    private class OutboundPartTracker(
        val totalParts: Int,
        val succeededParts: MutableSet<Int> = mutableSetOf(),
        val failedParts: MutableSet<Int> = mutableSetOf(),
        var hasFailed: Boolean = false,
        var notifiedFailure: Boolean = false,
        var lastErrorCode: Int = 0,
        var carrierErrorCode: Int = 0,
        var failureReason: SmsSendFailureReason = SmsSendFailureReason.NONE,
    ) {
        fun toPersistedState(): PersistedSendTrackerState =
            PersistedSendTrackerState(
                totalParts = totalParts,
                succeededParts = succeededParts.toSet(),
                failedParts = failedParts.toSet(),
                hasFailed = hasFailed,
                notifiedFailure = notifiedFailure,
                lastErrorCode = lastErrorCode,
                carrierErrorCode = carrierErrorCode,
                failureReason = failureReason,
            )

        fun isComplete(): Boolean = (succeededParts.size + failedParts.size) >= totalParts
    }

    private class OutboundDeliveryTracker(
        val totalParts: Int,
        val deliveredParts: MutableSet<Int> = mutableSetOf(),
        val failedParts: MutableSet<Int> = mutableSetOf(),
        var hasFailed: Boolean = false,
    ) {
        fun toPersistedState(): PersistedDeliveryTrackerState =
            PersistedDeliveryTrackerState(
                totalParts = totalParts,
                deliveredParts = deliveredParts.toSet(),
                failedParts = failedParts.toSet(),
                hasFailed = hasFailed,
            )

        fun isComplete(): Boolean = (deliveredParts.size + failedParts.size) >= totalParts
    }

    private class RestoreAttempt {
        val deferred = CompletableDeferred<Unit>()
        val latch = CountDownLatch(1)

        @Volatile
        var failure: Throwable? = null
    }

    private val partTrackers = ConcurrentHashMap<String, OutboundPartTracker>()
    private val deliveryTrackers = ConcurrentHashMap<String, OutboundDeliveryTracker>()
    private val trackersRestored = AtomicBoolean(false)
    private val inFlightRestore = AtomicReference<RestoreAttempt?>(null)
    private val inFlightVaultRetryLock = Any()
    private val inFlightVaultRetryCounts = HashMap<Long, Int>()
    private val _inFlightVaultRetryIds = MutableStateFlow<Set<Long>>(emptySet())
    val inFlightVaultRetryIds: StateFlow<Set<Long>> = _inFlightVaultRetryIds.asStateFlow()

    private fun markVaultRetryInFlight(messageMetaId: Long) {
        synchronized(inFlightVaultRetryLock) {
            val nextCount = (inFlightVaultRetryCounts[messageMetaId] ?: 0) + 1
            inFlightVaultRetryCounts[messageMetaId] = nextCount
            if (nextCount == 1) {
                _inFlightVaultRetryIds.value = inFlightVaultRetryCounts.keys.toSet()
            }
        }
    }

    private fun unmarkVaultRetryInFlight(messageMetaId: Long) {
        synchronized(inFlightVaultRetryLock) {
            val remaining = (inFlightVaultRetryCounts[messageMetaId] ?: 0) - 1
            if (remaining <= 0) {
                inFlightVaultRetryCounts.remove(messageMetaId)
                _inFlightVaultRetryIds.value = inFlightVaultRetryCounts.keys.toSet()
            } else {
                inFlightVaultRetryCounts[messageMetaId] = remaining
            }
        }
    }

    private fun claimOrJoinRestore(): Pair<RestoreAttempt, Boolean>? {
        while (true) {
            if (trackersRestored.get()) return null
            val existing = inFlightRestore.get()
            if (existing != null) {
                return existing to false
            }
            val candidate = RestoreAttempt()
            if (inFlightRestore.compareAndSet(null, candidate)) {
                return candidate to true
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun performTrackerRestore(attempt: RestoreAttempt) {
        try {
            loadAndMergePersistedTrackers()
            trackersRestored.set(true)
            attempt.deferred.complete(Unit)
        } catch (throwable: Throwable) {
            attempt.failure = throwable
            inFlightRestore.compareAndSet(attempt, null)
            attempt.deferred.completeExceptionally(throwable)
            throw throwable
        } finally {
            attempt.latch.countDown()
        }
    }

    private fun loadAndMergePersistedTrackers() {
        for ((key, state) in trackerStore.loadAllSendTrackers()) {
            partTrackers.putIfAbsent(
                key,
                OutboundPartTracker(
                    totalParts = state.totalParts.coerceAtLeast(1),
                    succeededParts = state.succeededParts.toMutableSet(),
                    failedParts = state.failedParts.toMutableSet(),
                    hasFailed = state.hasFailed,
                    notifiedFailure = state.notifiedFailure,
                    lastErrorCode = state.lastErrorCode,
                    carrierErrorCode = state.carrierErrorCode,
                    failureReason = state.failureReason,
                ),
            )
        }
        for ((key, state) in trackerStore.loadAllDeliveryTrackers()) {
            deliveryTrackers.putIfAbsent(
                key,
                OutboundDeliveryTracker(
                    totalParts = state.totalParts.coerceAtLeast(1),
                    deliveredParts = state.deliveredParts.toMutableSet(),
                    failedParts = state.failedParts.toMutableSet(),
                    hasFailed = state.hasFailed,
                ),
            )
        }
    }

    private suspend fun ensureTrackersRestoredSuspend() {
        if (trackersRestored.get()) return
        val (attempt, isOwner) = claimOrJoinRestore() ?: return
        if (isOwner) {
            performTrackerRestore(attempt)
        } else {
            attempt.deferred.await()
        }
    }

    private fun ensureTrackersRestored() {
        if (trackersRestored.get()) return
        val (attempt, isOwner) = claimOrJoinRestore() ?: return
        if (isOwner) {
            performTrackerRestore(attempt)
        } else {
            try {
                attempt.latch.await()
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            }
            attempt.failure?.let { throw it }
        }
    }

    private suspend fun clearTrackers(trackerKey: String) {
        ensureTrackersRestoredSuspend()
        partTrackers.remove(trackerKey)
        deliveryTrackers.remove(trackerKey)
        trackerStore.clearTracker(trackerKey)
        trackerStore.removeSendFailure(trackerKey)
    }

    /**
     * Returns the persisted, PII-free [SmsSendFailureDetails] for a failed outbound SMS URI,
     * preferring the durable failure store and falling back to `Telephony.Sms.ERROR_CODE`.
     */
    fun getRecordedSendFailure(smsUri: Uri): SmsSendFailureDetails? {
        ensureTrackersRestored()
        val trackerKey = smsUri.toString()
        trackerStore.loadSendFailure(trackerKey)?.let { return it }
        partTrackers[trackerKey]?.let { tracker ->
            synchronized(tracker) {
                if (tracker.hasFailed && tracker.failureReason != SmsSendFailureReason.NONE) {
                    return SmsSendFailureDetails(
                        reason = tracker.failureReason,
                        resultCode = tracker.lastErrorCode,
                        carrierErrorCode = tracker.carrierErrorCode,
                    )
                }
            }
        }
        if (VaultSmsUriContract.isVaultSmsUri(smsUri)) {
            return null
        }
        return SmsSendFailureMapper.fromPersistedErrorCode(providerStore.readSmsErrorCode(smsUri))
    }

    /**
     * Returns the persisted, PII-free [MmsUiErrorState] for a failed outbound Private Vault MMS
     * URI (`privatevault://mms/<messageMetaId>`), or `null` if none is recorded.
     */
    fun getRecordedVaultMmsSendFailure(mmsUri: Uri): MmsUiErrorState? {
        if (VaultMmsUriContract.parseMessageMetaId(mmsUri) == null) return null
        return trackerStore.loadMmsSendFailure(mmsUri.toString())
    }

    private fun resolveVaultTrashDao(): VaultTrashDao? =
        vaultTrashDaoProvider?.let { provider -> runCatchingNonCancellation { provider.invoke() }.getOrNull() }

    private fun resolveAppMetadataDao(): AppMetadataDao? =
        appMetadataDaoProvider?.let { provider -> runCatchingNonCancellation { provider.invoke() }.getOrNull() }

    private suspend fun prepareVaultSmsOutboundBodySuspend(
        body: String,
        recipient: String,
        threadId: Long,
        subId: Int,
        includeSignature: Boolean,
    ): String {
        val bodyWithSignature =
            if (includeSignature) {
                OutboundSmsSignatureApplier.applyConfiguredSignature(
                    body = body,
                    recipient = recipient,
                    threadId = threadId.takeIf { it > 0L },
                    requestedSubId = subId,
                    activeSimProvider = activeSimProvider,
                    metadataDao = resolveAppMetadataDao(),
                )
            } else {
                body
            }
        return if (preferenceReader.isSmsSimpleCharactersEnabledSuspend()) {
            SmsSimpleCharacterTransliterator.transliterate(bodyWithSignature)
        } else {
            bodyWithSignature
        }
    }

    private fun resolveSimSlotIndex(subId: Int): Int? {
        if (subId == SubscriptionManager.INVALID_SUBSCRIPTION_ID || subId < 0) return null
        return runCatchingNonCancellation {
            activeSimProvider.getActiveSims().firstOrNull { it.subscriptionId == subId }?.simSlotIndex
        }.getOrNull()
    }

    private suspend fun notifyDiscreetVaultFailureSuspend(threadId: Long?) {
        runCatchingNonCancellation {
            notificationDispatcher.notifyDiscreetVaultMessageSuspend(
                threadId = threadId,
                sender = null,
                messageUri = null,
                messageBody = null,
                routingOptions = IncomingNotificationRoutingOptions(privacyFilterPreVerified = true),
            )
        }
    }

    /**
     * Persists an outbound Private Vault SMS atomically into encrypted SQLCipher (`VAULT_OWNED`,
     * `providerMessageId = null`) BEFORE invoking [SmsTransportGateway.sendTextSms].
     *
     * Never writes to Android's public `Telephony.Sms` provider or `message_search_fts`.
     */
    @Suppress("LongParameterList", "LongMethod", "ReturnCount")
    suspend fun sendVaultSmsSuspend(
        threadId: Long,
        recipient: String,
        displayTitle: String,
        body: String,
        subId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        timestampEpochMs: Long = System.currentTimeMillis(),
        includeSignature: Boolean = true,
    ): OutboundSmsResult {
        if (smsRoleController != null && !smsRoleController.isSmsRoleHeld()) {
            return OutboundSmsResult.Failed(emptyList(), "Default SMS role required")
        }
        val cleanedRecipient = recipient.trim()
        if (cleanedRecipient.isEmpty() || body.isBlank()) {
            return OutboundSmsResult.Failed(emptyList(), "Missing recipient or message text")
        }
        if (',' in cleanedRecipient ||
            ';' in cleanedRecipient ||
            cleanedRecipient.contains("Group MMS", ignoreCase = true)
        ) {
            return OutboundSmsResult.Failed(
                emptyList(),
                "Vault SMS replies require a single valid recipient",
            )
        }
        val vaultDao =
            resolveVaultTrashDao()
                ?: return OutboundSmsResult.Failed(emptyList(), "Encrypted vault storage unavailable")
        val requestDeliveryReport = preferenceReader.isSmsDeliveryReportsEnabledSuspend()
        val effectiveBody =
            prepareVaultSmsOutboundBodySuspend(
                body = body,
                recipient = cleanedRecipient,
                threadId = threadId,
                subId = subId,
                includeSignature = includeSignature,
            )
        val normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(cleanedRecipient)
        val resolvedTitle = displayTitle.trim().ifEmpty { cleanedRecipient }
        val preview = effectiveBody.trim().take(VAULT_PREVIEW_MAX_CHARS)

        val subIdResolution = OutboundSimResolver.resolve(subId, activeSimProvider)
        if (subIdResolution !is OutboundSimResolution.Active) {
            val failureDetails = SmsSendFailureMapper.inactiveSimFailure()
            val failedMetaId =
                runCatchingNonCancellation {
                    persistVaultOutboundSmsRow(
                        vaultDao = vaultDao,
                        threadId = threadId,
                        recipient = cleanedRecipient,
                        normalizedAddress = normalizedAddress,
                        displayTitle = resolvedTitle,
                        preview = preview,
                        body = effectiveBody,
                        subId = subId,
                        simSlot = null,
                        smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                        deliveryStatus = Telephony.Sms.STATUS_NONE,
                        errorCode = failureDetails.resultCode,
                        timestampEpochMs = timestampEpochMs,
                    )
                }.getOrElse { error ->
                    logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED, throwable = error)
                    return OutboundSmsResult.Failed(
                        failedUris = emptyList(),
                        reason = INACTIVE_SIM_FAILURE_REASON,
                        failureDetails = failureDetails,
                    )
                }
            val failedUri = VaultSmsUriContract.buildUri(failedMetaId)
            trackerStore.saveSendFailure(failedUri.toString(), failureDetails)
            logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED)
            notifyDiscreetVaultFailureSuspend(threadId = threadId.takeIf { it > 0L })
            return OutboundSmsResult.Failed(
                failedUris = listOf(failedUri),
                reason = INACTIVE_SIM_FAILURE_REASON,
                failureDetails = failureDetails,
            )
        }

        val effectiveSubId = subIdResolution.subscriptionId ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
        val resolvedSimSlot = resolveSimSlotIndex(effectiveSubId)
        val deliveryStatus =
            if (requestDeliveryReport) Telephony.Sms.STATUS_PENDING else Telephony.Sms.STATUS_NONE
        val messageMetaId =
            runCatchingNonCancellation {
                persistVaultOutboundSmsRow(
                    vaultDao = vaultDao,
                    threadId = threadId,
                    recipient = cleanedRecipient,
                    normalizedAddress = normalizedAddress,
                    displayTitle = resolvedTitle,
                    preview = preview,
                    body = effectiveBody,
                    subId = effectiveSubId,
                    simSlot = resolvedSimSlot,
                    smsType = Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                    deliveryStatus = deliveryStatus,
                    errorCode = 0,
                    timestampEpochMs = timestampEpochMs,
                )
            }.getOrElse { error ->
                val failureDetails = SmsSendFailureMapper.fromDispatchException(error)
                logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED, throwable = error)
                return OutboundSmsResult.Failed(
                    failedUris = emptyList(),
                    reason = "Vault message storage failed",
                    failureDetails = failureDetails,
                )
            }
        val vaultUri = VaultSmsUriContract.buildUri(messageMetaId)
        clearTrackers(vaultUri.toString())

        val dispatchAttempt =
            runCatchingNonCancellation {
                dispatchSmsWithStatusIntents(
                    subId = effectiveSubId,
                    recipient = cleanedRecipient,
                    body = effectiveBody,
                    smsUri = vaultUri,
                    timestampEpochMs = timestampEpochMs,
                    requestDeliveryReport = requestDeliveryReport,
                    intentRecipient = "",
                )
            }
        return if (dispatchAttempt.isSuccess) {
            logger.info("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_DISPATCHED)
            OutboundSmsResult.Sent(listOf(vaultUri), resolvedSubId = effectiveSubId)
        } else {
            val failureDetails = SmsSendFailureMapper.fromDispatchException(dispatchAttempt.exceptionOrNull())
            markVaultOutboundFailed(
                vaultDao = vaultDao,
                messageMetaId = messageMetaId,
                vaultUri = vaultUri,
                threadId = threadId,
                failureDetails = failureDetails,
                updatedAtMillis = System.currentTimeMillis(),
                throwable = dispatchAttempt.exceptionOrNull(),
            )
            OutboundSmsResult.Failed(
                failedUris = listOf(vaultUri),
                reason = "Vault message failed to send",
                failureDetails = failureDetails,
            )
        }
    }

    /**
     * Resets a failed vault-owned outbound SMS row in encrypted SQLCipher back to
     * `MESSAGE_TYPE_OUTBOX` and re-dispatches it via [SmsTransportGateway.sendTextSms] without
     * touching Android's public `Telephony.Sms` provider.
     */
    @Suppress("LongMethod", "ReturnCount")
    suspend fun retryVaultSmsSuspend(
        messageMetaId: Long,
        subIdOverride: Int? = null,
        timestampEpochMs: Long = System.currentTimeMillis(),
        bodyOverride: String? = null,
    ): OutboundSmsResult {
        markVaultRetryInFlight(messageMetaId)
        try {
            val vaultUri = VaultSmsUriContract.buildUri(messageMetaId)
            if (smsRoleController != null && !smsRoleController.isSmsRoleHeld()) {
                return OutboundSmsResult.Failed(listOf(vaultUri), "Default SMS role required")
            }
            val vaultDao =
                resolveVaultTrashDao()
                    ?: return OutboundSmsResult.Failed(listOf(vaultUri), "Encrypted vault storage unavailable")
            val (meta, envelope) =
                runCatchingNonCancellation {
                    vaultDao.getMessageMetaById(messageMetaId) to vaultDao.getArchivedSms(messageMetaId)
                }.getOrElse { error ->
                    return vaultStorageFailure(vaultUri, error)
                }
            if (meta == null || meta.storageState != MessageStorageState.VAULT_OWNED || envelope == null) {
                return OutboundSmsResult.Failed(listOf(vaultUri), "Failed vault message not found")
            }
            if (envelope.smsType != Telephony.Sms.MESSAGE_TYPE_FAILED) {
                return OutboundSmsResult.Failed(listOf(vaultUri), "Failed vault message is no longer eligible for retry")
            }
            val recipient = envelope.address.trim()
            val body = resolveEffectiveRetryBody(rowBody = envelope.body, bodyOverride = bodyOverride)
            if (recipient.isEmpty() || body == null) {
                return OutboundSmsResult.Failed(listOf(vaultUri), "Missing recipient or message text")
            }

            val requestedSubId = resolveRequestedRetrySubId(subIdOverride, envelope.subId)
            val subIdResolution = OutboundSimResolver.resolve(requestedSubId, activeSimProvider)
            if (subIdResolution !is OutboundSimResolution.Active) {
                val failureDetails = SmsSendFailureMapper.inactiveSimFailure()
                markVaultOutboundFailed(
                    vaultDao = vaultDao,
                    messageMetaId = messageMetaId,
                    vaultUri = vaultUri,
                    threadId = meta.threadId,
                    failureDetails = failureDetails,
                    updatedAtMillis = timestampEpochMs,
                )
                return OutboundSmsResult.Failed(
                    failedUris = listOf(vaultUri),
                    reason = INACTIVE_SIM_FAILURE_REASON,
                    failureDetails = failureDetails,
                )
            }

            val effectiveSubId = subIdResolution.subscriptionId ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
            return claimAndDispatchVaultRetry(
                vaultDao = vaultDao,
                messageMetaId = messageMetaId,
                vaultUri = vaultUri,
                threadId = meta.threadId,
                recipient = recipient,
                body = body,
                effectiveSubId = effectiveSubId,
                timestampEpochMs = timestampEpochMs,
                bodyOverride = bodyOverride,
            )
        } finally {
            unmarkVaultRetryInFlight(messageMetaId)
        }
    }

    /**
     * Routes a Private Vault retry request to either [retryVaultMmsSuspend] or
     * [retryVaultSmsSuspend] based on the SQLCipher `message_meta.protocol` column.
     */
    suspend fun retryVaultMessageSuspend(
        messageMetaId: Long,
        subIdOverride: Int? = null,
        timestampEpochMs: Long = System.currentTimeMillis(),
    ): OutboundSmsResult {
        val vaultDao = resolveVaultTrashDao()
        val protocol =
            vaultDao?.let { dao ->
                runCatchingNonCancellation { dao.getMessageMetaById(messageMetaId)?.protocol }.getOrNull()
            }
        return if (protocol == MessageProtocol.MMS) {
            retryVaultMmsSuspend(
                messageMetaId = messageMetaId,
                subIdOverride = subIdOverride,
                timestampEpochMs = timestampEpochMs,
            )
        } else {
            retryVaultSmsSuspend(
                messageMetaId = messageMetaId,
                subIdOverride = subIdOverride,
                timestampEpochMs = timestampEpochMs,
            )
        }
    }

    /**
     * Persists an outbound Private Vault MMS atomically into encrypted SQLCipher
     * (`message_meta` + `archived_mms_pdu` + `archived_mms_addr` + `archived_mms_part`,
     * `VAULT_OWNED`, `providerMessageId = null`) with binary parts encrypted via
     * [TinkStreamingAttachmentCrypto], then dispatches the encoded `SendReqPdu` via
     * [MmsTransportCoordinator.dispatchVaultOutboundPduSuspend].
     *
     * Never writes to Android's public `Telephony.Mms` provider or `message_search_fts`.
     */
    @Suppress("LongParameterList", "LongMethod", "ReturnCount", "CyclomaticComplexMethod")
    suspend fun sendVaultMmsSuspend(
        threadId: Long,
        recipient: String,
        displayTitle: String,
        textBody: String?,
        attachments: List<MmsAttachmentInput>,
        subId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        timestampEpochMs: Long = System.currentTimeMillis(),
    ): OutboundSmsResult {
        if (smsRoleController != null && !smsRoleController.isSmsRoleHeld()) {
            return vaultMmsGuardFailure(
                failedUris = emptyList(),
                reason = "Default SMS role required",
                failureReason = SmsSendFailureReason.PERMISSION_DENIED,
                messageResId = R.string.vault_mms_error_default_sms_role_required,
            )
        }
        val cleanedRecipient = recipient.trim()
        val cleanedText = textBody?.takeIf { it.isNotBlank() }
        if (cleanedRecipient.isEmpty() || (cleanedText == null && attachments.isEmpty())) {
            return vaultMmsGuardFailure(
                failedUris = emptyList(),
                reason = "Missing recipient or message content",
                failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                messageResId = R.string.vault_mms_error_missing_content,
            )
        }
        if (',' in cleanedRecipient ||
            ';' in cleanedRecipient ||
            cleanedRecipient.contains("Group MMS", ignoreCase = true)
        ) {
            return vaultMmsGuardFailure(
                failedUris = emptyList(),
                reason = "Vault MMS replies require a single valid recipient",
                failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                messageResId = R.string.vault_mms_error_single_recipient_required,
            )
        }
        val vaultDao =
            resolveVaultTrashDao()
                ?: return vaultMmsGuardFailure(
                    failedUris = emptyList(),
                    reason = "Encrypted vault storage unavailable",
                    failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                    messageResId = R.string.vault_mms_error_storage_unavailable,
                )
        val mmsCoordinator =
            mmsTransportCoordinatorProvider?.let { p -> runCatchingNonCancellation { p.invoke() }.getOrNull() }
                ?: return vaultMmsGuardFailure(
                    failedUris = emptyList(),
                    reason = "MMS transport unavailable",
                    failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                    messageResId = R.string.vault_mms_error_transport_unavailable,
                )
        val attachmentCrypto =
            attachmentCryptoProvider?.let { p -> runCatchingNonCancellation { p.invoke() }.getOrNull() }
                ?: return vaultMmsGuardFailure(
                    failedUris = emptyList(),
                    reason = "Encrypted attachment storage unavailable",
                    failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                    messageResId = R.string.vault_mms_error_attachment_storage_unavailable,
                )
        val carrierResolver =
            mmsCarrierConfigResolver
                ?: return vaultMmsGuardFailure(
                    failedUris = emptyList(),
                    reason = "Carrier MMS configuration unavailable",
                    failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                    messageResId = R.string.vault_mms_error_carrier_config_unavailable,
                )

        val subIdResolution = OutboundSimResolver.resolve(subId, activeSimProvider)
        if (subIdResolution !is OutboundSimResolution.Active) {
            return OutboundSmsResult.Failed(
                failedUris = emptyList(),
                reason = INACTIVE_SIM_FAILURE_REASON,
                failureDetails = SmsSendFailureMapper.inactiveSimFailure(),
            )
        }
        val effectiveSubId = subIdResolution.subscriptionId ?: SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
        val resolvedSimSlot = resolveSimSlotIndex(effectiveSubId)
        val carrierConfig = carrierResolver.resolveForSubscription(effectiveSubId)
        val preparedAttachments =
            runCatchingNonCancellation {
                mmsAttachmentPreparer.prepareAttachments(
                    attachments = attachments,
                    carrierConfig = carrierConfig,
                )
            }.getOrElse { error ->
                logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_MMS_FAILED, throwable = error)
                return vaultMmsGuardFailure(
                    failedUris = emptyList(),
                    reason = "Unable to prepare MMS attachment",
                    failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                    messageResId = R.string.vault_mms_error_attachment_prepare_failed,
                )
            }

        val requestDeliveryReport = preferenceReader.isSmsDeliveryReportsEnabledSuspend()
        val txId = VaultOutboundMmsCustodyHelper.newTransactionId()
        val sendReq =
            VaultOutboundMmsCustodyHelper.buildSendReq(
                recipient = cleanedRecipient,
                textBody = cleanedText,
                preparedAttachments = preparedAttachments,
                carrierConfig = carrierConfig,
                requestedDeliveryReport = requestDeliveryReport,
                transactionId = txId,
                timestampEpochMs = timestampEpochMs,
            )
        val encodedBytes = MmsPduCodec.encode(sendReq)
        if (encodedBytes.size > carrierConfig.maxMessageSizeBytes) {
            val sizeError = MmsErrorMapper.payloadTooLarge(encodedBytes.size, carrierConfig.maxMessageSizeBytes)
            logger.warn(
                "OutboundSmsCustody",
                LogEvent.OUTBOUND_MMS_FAILED,
                mapOf(
                    "bytes" to LogAttributeValue.of(encodedBytes.size),
                    "cap" to LogAttributeValue.of(carrierConfig.maxMessageSizeBytes),
                ),
            )
            return OutboundSmsResult.Failed(
                failedUris = emptyList(),
                reason = sizeError.userMessage,
                mmsFailureState = sizeError,
            )
        }

        val normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(cleanedRecipient)
        val resolvedTitle = displayTitle.trim().ifEmpty { cleanedRecipient }
        val preview = VaultOutboundMmsCustodyHelper.buildVaultMmsPreview(cleanedText, preparedAttachments)

        val preRegisteredStore =
            preRegisteredVaultContactsStoreProvider?.let { provider ->
                runCatchingNonCancellation { provider.invoke() }.getOrNull()
            }
        val messageMetaId =
            runCatchingNonCancellation {
                VaultOutboundMmsCustodyHelper.encryptAndPersistOutboundMms(
                    vaultDao = vaultDao,
                    attachmentCrypto = attachmentCrypto,
                    creatorPackageName = context.packageName,
                    threadId = threadId,
                    recipient = cleanedRecipient,
                    normalizedAddress = normalizedAddress,
                    displayTitle = resolvedTitle,
                    preview = preview,
                    sendReq = sendReq,
                    encodedSizeBytes = encodedBytes.size,
                    subId = effectiveSubId,
                    simSlot = resolvedSimSlot,
                    timestampEpochMs = timestampEpochMs,
                    textOnly = preparedAttachments.isEmpty(),
                    preRegisteredContactsStore = preRegisteredStore,
                )
            }.getOrElse { error ->
                logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_MMS_FAILED, throwable = error)
                return vaultMmsGuardFailure(
                    failedUris = emptyList(),
                    reason = "Vault MMS storage failed",
                    failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                    messageResId = R.string.vault_mms_error_storage_failed,
                )
            }
        if (threadId <= 0L && preRegisteredStore != null) {
            runCatchingNonCancellation {
                VaultMembershipResolver
                    .create(vaultDao, preRegisteredStore)
                    .cleanupLegacyZeroThreadSentinelRules(nowMillis = timestampEpochMs)
            }
        }

        val vaultUri = VaultMmsUriContract.buildUri(messageMetaId)
        return dispatchVaultOutboundMmsSuspend(
            mmsCoordinator = mmsCoordinator,
            vaultDao = vaultDao,
            messageMetaId = messageMetaId,
            vaultUri = vaultUri,
            threadId = threadId,
            effectiveSubId = effectiveSubId,
            transactionId = txId,
            encodedBytes = encodedBytes,
            partCount = sendReq.parts.size,
        )
    }

    /**
     * Re-reads a failed vault-owned outbound MMS from encrypted SQLCipher (`archived_mms_pdu`,
     * `archived_mms_addr`, `archived_mms_part`), decrypts binary parts via
     * [TinkStreamingAttachmentCrypto], resets the row to `MESSAGE_BOX_OUTBOX`, and re-dispatches
     * via [MmsTransportCoordinator.dispatchVaultOutboundPduSuspend] without touching `Telephony.Mms`.
     */
    @Suppress("LongMethod", "ReturnCount", "CyclomaticComplexMethod")
    suspend fun retryVaultMmsSuspend(
        messageMetaId: Long,
        subIdOverride: Int? = null,
        timestampEpochMs: Long = System.currentTimeMillis(),
    ): OutboundSmsResult {
        markVaultRetryInFlight(messageMetaId)
        try {
            val vaultUri = VaultMmsUriContract.buildUri(messageMetaId)
            if (smsRoleController != null && !smsRoleController.isSmsRoleHeld()) {
                return vaultMmsGuardFailure(
                    failedUris = listOf(vaultUri),
                    reason = "Default SMS role required",
                    failureReason = SmsSendFailureReason.PERMISSION_DENIED,
                    messageResId = R.string.vault_mms_error_default_sms_role_required,
                )
            }
            val vaultDao =
                resolveVaultTrashDao()
                    ?: return vaultMmsGuardFailure(
                        failedUris = listOf(vaultUri),
                        reason = "Encrypted vault storage unavailable",
                        failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                        messageResId = R.string.vault_mms_error_storage_unavailable,
                    )
            val mmsCoordinator =
                mmsTransportCoordinatorProvider?.let { p -> runCatchingNonCancellation { p.invoke() }.getOrNull() }
                    ?: return vaultMmsGuardFailure(
                        failedUris = listOf(vaultUri),
                        reason = "MMS transport unavailable",
                        failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                        messageResId = R.string.vault_mms_error_transport_unavailable,
                    )
            val attachmentCrypto =
                attachmentCryptoProvider?.let { p -> runCatchingNonCancellation { p.invoke() }.getOrNull() }
                    ?: return vaultMmsGuardFailure(
                        failedUris = listOf(vaultUri),
                        reason = "Encrypted attachment storage unavailable",
                        failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                        messageResId = R.string.vault_mms_error_attachment_storage_unavailable,
                    )
            val carrierResolver =
                mmsCarrierConfigResolver
                    ?: return vaultMmsGuardFailure(
                        failedUris = listOf(vaultUri),
                        reason = "Carrier MMS configuration unavailable",
                        failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                        messageResId = R.string.vault_mms_error_carrier_config_unavailable,
                    )

            val meta =
                runCatchingNonCancellation { vaultDao.getMessageMetaById(messageMetaId) }
                    .getOrElse { error -> return vaultStorageFailure(vaultUri, error) }
            val pdu =
                runCatchingNonCancellation { vaultDao.getArchivedMmsPdu(messageMetaId) }
                    .getOrElse { error -> return vaultStorageFailure(vaultUri, error) }
            val isVaultOwnedMms =
                meta != null &&
                    meta.storageState == MessageStorageState.VAULT_OWNED &&
                    meta.protocol == MessageProtocol.MMS
            if (!isVaultOwnedMms || pdu == null) {
                return vaultMmsGuardFailure(
                    failedUris = listOf(vaultUri),
                    reason = "Failed vault MMS not found",
                    failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                    messageResId = R.string.vault_mms_error_retry_not_found,
                )
            }
            if (pdu.msgBox != Telephony.Mms.MESSAGE_BOX_FAILED) {
                return vaultMmsGuardFailure(
                    failedUris = listOf(vaultUri),
                    reason = "Failed vault MMS is no longer eligible for retry",
                    failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                    messageResId = R.string.vault_mms_error_retry_ineligible,
                )
            }

            val requestedSubId = resolveRequestedRetrySubId(subIdOverride, pdu.subId)
            val subIdResolution = OutboundSimResolver.resolve(requestedSubId, activeSimProvider)
            if (subIdResolution !is OutboundSimResolution.Active) {
                return OutboundSmsResult.Failed(
                    failedUris = listOf(vaultUri),
                    reason = INACTIVE_SIM_FAILURE_REASON,
                    failureDetails = SmsSendFailureMapper.inactiveSimFailure(),
                )
            }
            val effectiveSubId = subIdResolution.subscriptionId ?: SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
            val resolvedSimSlot = resolveSimSlotIndex(effectiveSubId)
            val carrierConfig = carrierResolver.resolveForSubscription(effectiveSubId)

            val addrs =
                runCatchingNonCancellation { vaultDao.getArchivedMmsAddrs(messageMetaId) }
                    .getOrElse { error -> return vaultStorageFailure(vaultUri, error) }
            val parts =
                runCatchingNonCancellation { vaultDao.getArchivedMmsParts(messageMetaId) }
                    .getOrElse { error -> return vaultStorageFailure(vaultUri, error) }

            val requestDeliveryReport = preferenceReader.isSmsDeliveryReportsEnabledSuspend()
            val txId = VaultOutboundMmsCustodyHelper.newTransactionId()
            val sendReq =
                runCatchingNonCancellation {
                    VaultOutboundMmsCustodyHelper.reconstructRetrySendReq(
                        pdu = pdu,
                        addrs = addrs,
                        parts = parts,
                        attachmentCrypto = attachmentCrypto,
                        carrierConfig = carrierConfig,
                        requestedDeliveryReport = requestDeliveryReport,
                        transactionId = txId,
                        timestampEpochMs = timestampEpochMs,
                    )
                }.getOrElse { error ->
                    logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_MMS_FAILED, throwable = error)
                    return vaultMmsGuardFailure(
                        failedUris = listOf(vaultUri),
                        reason = "Unable to decrypt vault MMS attachments",
                        failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                        messageResId = R.string.vault_mms_error_decrypt_failed,
                    )
                } ?: return vaultMmsGuardFailure(
                    failedUris = listOf(vaultUri),
                    reason = "Vault MMS recipients or parts unavailable",
                    failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                    messageResId = R.string.vault_mms_error_parts_unavailable,
                )

            val encodedBytes = MmsPduCodec.encode(sendReq)
            if (encodedBytes.size > carrierConfig.maxMessageSizeBytes) {
                val sizeError = MmsErrorMapper.payloadTooLarge(encodedBytes.size, carrierConfig.maxMessageSizeBytes)
                return OutboundSmsResult.Failed(
                    failedUris = listOf(vaultUri),
                    reason = sizeError.userMessage,
                    mmsFailureState = sizeError,
                )
            }

            val claimed =
                runCatchingNonCancellation {
                    vaultDao.resetVaultOutboundMmsForRetry(
                        messageMetaId = messageMetaId,
                        msgBox = Telephony.Mms.MESSAGE_BOX_OUTBOX,
                        dateSeconds = EpochMillis(timestampEpochMs).toMmsProviderSeconds(),
                        transactionId = txId,
                        messageSize = encodedBytes.size.toLong(),
                        subId = effectiveSubId,
                        simSlot = resolvedSimSlot,
                        timestampMillis = timestampEpochMs,
                        deliveryReport = if (sendReq.deliveryReport) Wap209Headers.BOOL_YES else Wap209Headers.BOOL_NO,
                    )
                }.getOrElse { error -> return vaultStorageFailure(vaultUri, error) }
            if (!claimed) {
                return vaultMmsGuardFailure(
                    failedUris = listOf(vaultUri),
                    reason = "Failed vault MMS is no longer eligible for retry",
                    failureReason = SmsSendFailureReason.GENERIC_FAILURE,
                    messageResId = R.string.vault_mms_error_retry_ineligible,
                )
            }
            trackerStore.removeMmsSendFailure(vaultUri.toString())

            return dispatchVaultOutboundMmsSuspend(
                mmsCoordinator = mmsCoordinator,
                vaultDao = vaultDao,
                messageMetaId = messageMetaId,
                vaultUri = vaultUri,
                threadId = meta.threadId,
                effectiveSubId = effectiveSubId,
                transactionId = txId,
                encodedBytes = encodedBytes,
                partCount = sendReq.parts.size,
            )
        } finally {
            unmarkVaultRetryInFlight(messageMetaId)
        }
    }

    @Suppress("LongParameterList")
    private suspend fun dispatchVaultOutboundMmsSuspend(
        mmsCoordinator: MmsTransportCoordinator,
        vaultDao: VaultTrashDao,
        messageMetaId: Long,
        vaultUri: Uri,
        threadId: Long,
        effectiveSubId: Int,
        transactionId: String,
        encodedBytes: ByteArray,
        partCount: Int,
    ): OutboundSmsResult =
        when (
            val submission =
                mmsCoordinator.dispatchVaultOutboundPduSuspend(
                    messageMetaId = messageMetaId,
                    subscriptionId = effectiveSubId,
                    transactionId = transactionId,
                    encodedBytes = encodedBytes,
                    partCount = partCount,
                )
        ) {
            is MmsSubmissionResult.InFlight -> {
                trackerStore.removeMmsSendFailure(vaultUri.toString())
                logger.info("OutboundSmsCustody", LogEvent.OUTBOUND_MMS_DISPATCHED)
                OutboundSmsResult.Sent(listOf(vaultUri), resolvedSubId = effectiveSubId)
            }
            is MmsSubmissionResult.Rejected -> {
                trackerStore.saveMmsSendFailure(vaultUri.toString(), submission.error)
                runCatchingNonCancellation {
                    vaultDao.updateVaultOutboundMmsSendState(
                        messageMetaId = messageMetaId,
                        msgBox = Telephony.Mms.MESSAGE_BOX_FAILED,
                        responseStatus = null,
                        serverMessageId = null,
                        updatedAtMillis = System.currentTimeMillis(),
                    )
                }
                notifyDiscreetVaultFailureSuspend(threadId = threadId.takeIf { it > 0L })
                OutboundSmsResult.Failed(
                    failedUris = listOf(vaultUri),
                    reason = submission.error.userMessage,
                    mmsFailureState = submission.error,
                )
            }
        }

    private fun vaultMmsGuardFailure(
        failedUris: List<Uri>,
        reason: String,
        failureReason: SmsSendFailureReason,
        @StringRes messageResId: Int,
    ): OutboundSmsResult.Failed =
        OutboundSmsResult.Failed(
            failedUris = failedUris,
            reason = reason,
            failureDetails =
                SmsSendFailureDetails(
                    reason = failureReason,
                    resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                    suggestsAlternateSim = false,
                    messageResId = messageResId,
                ),
        )

    private fun vaultStorageFailure(
        vaultUri: Uri,
        error: Throwable,
    ): OutboundSmsResult.Failed {
        val failureDetails = SmsSendFailureMapper.fromDispatchException(error)
        logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED, throwable = error)
        return OutboundSmsResult.Failed(
            failedUris = listOf(vaultUri),
            reason = "Vault message storage failed",
            failureDetails = failureDetails,
        )
    }

    @Suppress("LongParameterList", "ReturnCount")
    private suspend fun claimAndDispatchVaultRetry(
        vaultDao: VaultTrashDao,
        messageMetaId: Long,
        vaultUri: Uri,
        threadId: Long,
        recipient: String,
        body: String,
        effectiveSubId: Int,
        timestampEpochMs: Long,
        bodyOverride: String? = null,
    ): OutboundSmsResult {
        val resolvedSimSlot = resolveSimSlotIndex(effectiveSubId)
        val requestDeliveryReport = preferenceReader.isSmsDeliveryReportsEnabledSuspend()
        val deliveryStatus =
            if (requestDeliveryReport) Telephony.Sms.STATUS_PENDING else Telephony.Sms.STATUS_NONE

        val claimed =
            runCatchingNonCancellation {
                vaultDao.resetVaultOutboundSmsForRetry(
                    messageMetaId = messageMetaId,
                    smsType = Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                    subId = effectiveSubId,
                    simSlot = resolvedSimSlot,
                    timestampMillis = timestampEpochMs,
                    deliveryStatus = deliveryStatus,
                    bodyOverride = bodyOverride,
                )
            }.getOrElse { error ->
                return vaultStorageFailure(vaultUri, error)
            }
        if (!claimed) {
            return OutboundSmsResult.Failed(listOf(vaultUri), "Failed vault message is no longer eligible for retry")
        }
        clearTrackers(vaultUri.toString())

        val attempt =
            runCatchingNonCancellation {
                dispatchSmsWithStatusIntents(
                    subId = effectiveSubId,
                    recipient = recipient,
                    body = body,
                    smsUri = vaultUri,
                    timestampEpochMs = timestampEpochMs,
                    requestDeliveryReport = requestDeliveryReport,
                    intentRecipient = "",
                )
            }
        return if (attempt.isSuccess) {
            logger.info("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_DISPATCHED)
            OutboundSmsResult.Sent(listOf(vaultUri), resolvedSubId = effectiveSubId)
        } else {
            val failureDetails = SmsSendFailureMapper.fromDispatchException(attempt.exceptionOrNull())
            markVaultOutboundFailed(
                vaultDao = vaultDao,
                messageMetaId = messageMetaId,
                vaultUri = vaultUri,
                threadId = threadId,
                failureDetails = failureDetails,
                updatedAtMillis = System.currentTimeMillis(),
                throwable = attempt.exceptionOrNull(),
            )
            OutboundSmsResult.Failed(
                failedUris = listOf(vaultUri),
                reason = "Retry dispatch failed",
                failureDetails = failureDetails,
                persistedBodyOverride = bodyOverride != null,
            )
        }
    }

    private fun resolveRequestedRetrySubId(
        subIdOverride: Int?,
        fallbackSubId: Int,
    ): Int =
        subIdOverride
            ?.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0 }
            ?: fallbackSubId

    @Suppress("LongParameterList")
    private suspend fun markVaultOutboundFailed(
        vaultDao: VaultTrashDao,
        messageMetaId: Long,
        vaultUri: Uri,
        threadId: Long,
        failureDetails: SmsSendFailureDetails,
        updatedAtMillis: Long,
        throwable: Throwable? = null,
    ) {
        runCatchingNonCancellation {
            vaultDao.updateVaultOutboundSmsSendState(
                messageMetaId = messageMetaId,
                smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                errorCode = failureDetails.resultCode,
                updatedAtMillis = updatedAtMillis,
            )
        }.onFailure { storageError ->
            logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED, throwable = storageError)
        }
        trackerStore.saveSendFailure(vaultUri.toString(), failureDetails)
        logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED, throwable = throwable)
        notifyDiscreetVaultFailureSuspend(threadId = threadId.takeIf { it > 0L })
    }

    @Suppress("LongParameterList", "LongMethod")
    private suspend fun persistVaultOutboundSmsRow(
        vaultDao: VaultTrashDao,
        threadId: Long,
        recipient: String,
        normalizedAddress: String,
        displayTitle: String,
        preview: String,
        body: String,
        subId: Int,
        simSlot: Int?,
        smsType: Int,
        deliveryStatus: Int,
        errorCode: Int,
        timestampEpochMs: Long,
    ): Long {
        val insertedMetaId =
            vaultDao.insertVaultOutboundSmsAtomic(
                meta =
                    MessageMetaEntity(
                        threadId = threadId,
                        address = recipient,
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = timestampEpochMs,
                        isRead = true,
                        displayTitle = displayTitle,
                        previewSummary = preview,
                        createdAtMillis = timestampEpochMs,
                        updatedAtMillis = timestampEpochMs,
                        subscriptionId = subId.takeIf { it >= 0 },
                        simSlot = simSlot,
                        normalizedAddress = normalizedAddress,
                        isOutbound = true,
                    ),
                smsEnvelope =
                    ArchivedSmsEnvelopeEntity(
                        messageMetaId = 0L,
                        originalProviderId = 0L,
                        originalThreadId = threadId,
                        address = recipient,
                        body = body,
                        dateMillis = timestampEpochMs,
                        dateSentMillis = 0L,
                        smsType = smsType,
                        read = true,
                        seen = true,
                        status = deliveryStatus,
                        subject = null,
                        serviceCenter = null,
                        protocolId = null,
                        replyPathPresent = false,
                        locked = false,
                        subId = subId,
                        errorCode = errorCode,
                        creator = context.packageName,
                        person = null,
                    ),
                vaultedThread =
                    if (threadId > 0L) {
                        VaultedThreadEntity(
                            threadId = threadId,
                            normalizedAddressKey = normalizedAddress,
                            lockedAtMillis = timestampEpochMs,
                        )
                    } else {
                        null
                    },
            )
        if (threadId <= 0L) {
            recordDirectVaultRecipientIfNeeded(
                vaultDao = vaultDao,
                recipient = recipient,
                displayTitle = displayTitle,
                timestampEpochMs = timestampEpochMs,
            )
        }
        return insertedMetaId
    }

    private suspend fun recordDirectVaultRecipientIfNeeded(
        vaultDao: VaultTrashDao,
        recipient: String,
        displayTitle: String,
        timestampEpochMs: Long,
    ) {
        val preRegisteredStore =
            preRegisteredVaultContactsStoreProvider?.let { provider ->
                runCatchingNonCancellation { provider.invoke() }.getOrNull()
            } ?: return
        preRegisteredStore.registerContact(
            rawAddress = recipient,
            displayName = displayTitle.takeIf { it.isNotBlank() && it != recipient },
            nowMillis = timestampEpochMs,
        )
        runCatchingNonCancellation {
            VaultMembershipResolver
                .create(vaultDao, preRegisteredStore)
                .cleanupLegacyZeroThreadSentinelRules(nowMillis = timestampEpochMs)
        }
    }

    private sealed interface RecipientVaultCustodyDecision {
        data object Public : RecipientVaultCustodyDecision

        data object Vaulted : RecipientVaultCustodyDecision

        data class LookupFailed(
            val reason: String,
            val failureDetails: SmsSendFailureDetails? = null,
        ) : RecipientVaultCustodyDecision
    }

    private suspend fun resolveRecipientVaultCustodySuspend(
        recipient: String,
        threadId: Long?,
    ): RecipientVaultCustodyDecision {
        val resolverProvider = vaultMembershipResolverProvider
        val daoProvider = vaultTrashDaoProvider
        if (resolverProvider == null && daoProvider == null) {
            return RecipientVaultCustodyDecision.Public
        }
        val normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(recipient)
        return runCatchingNonCancellation {
            val isVaulted =
                if (resolverProvider != null) {
                    val resolver = resolverProvider.invoke()
                    if (resolver == null) {
                        logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED)
                        return@runCatchingNonCancellation RecipientVaultCustodyDecision.LookupFailed(
                            reason = "Encrypted vault storage unavailable",
                        )
                    }
                    resolver.isThreadOrAddressVaultedStrict(
                        threadId = threadId?.takeIf { it > 0L },
                        address = normalizedAddress.ifEmpty { recipient },
                    )
                } else {
                    val vaultDao = daoProvider?.invoke()
                    if (vaultDao == null) {
                        logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED)
                        return@runCatchingNonCancellation RecipientVaultCustodyDecision.LookupFailed(
                            reason = "Encrypted vault storage unavailable",
                        )
                    }
                    val preRegisteredStore = preRegisteredVaultContactsStoreProvider?.invoke()
                    VaultMembershipResolver
                        .create(vaultDao, preRegisteredStore)
                        .isThreadOrAddressVaultedStrict(
                            threadId = threadId?.takeIf { it > 0L },
                            address = normalizedAddress.ifEmpty { recipient },
                        )
                }
            if (isVaulted) {
                RecipientVaultCustodyDecision.Vaulted
            } else {
                RecipientVaultCustodyDecision.Public
            }
        }.getOrElse { error ->
            logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED, throwable = error)
            RecipientVaultCustodyDecision.LookupFailed(
                reason = "Vault custody verification failed",
                failureDetails = SmsSendFailureMapper.fromDispatchException(error),
            )
        }
    }

    suspend fun sendAndPersistSmsSuspend(
        recipients: List<String>,
        body: String,
        subId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        timestampEpochMs: Long = System.currentTimeMillis(),
    ): OutboundSmsResult =
        sendAndPersistSmsSuspend(
            recipients = recipients,
            body = body,
            subId = subId,
            timestampEpochMs = timestampEpochMs,
            threadId = null,
        )

    suspend fun sendAndPersistSmsSuspend(
        recipients: List<String>,
        body: String,
        subId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        timestampEpochMs: Long = System.currentTimeMillis(),
        threadId: Long?,
    ): OutboundSmsResult =
        dispatchOutboundSmsBatch(
            recipients = recipients,
            body = body,
            subId = subId,
            timestampEpochMs = timestampEpochMs,
            requestDeliveryReport = preferenceReader.isSmsDeliveryReportsEnabledSuspend(),
            useSimpleCharacters = preferenceReader.isSmsSimpleCharactersEnabledSuspend(),
            threadId = threadId,
        )

    @Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod", "ReturnCount")
    private suspend fun dispatchOutboundSmsBatch(
        recipients: List<String>,
        body: String,
        subId: Int,
        timestampEpochMs: Long,
        requestDeliveryReport: Boolean,
        useSimpleCharacters: Boolean,
        threadId: Long? = null,
    ): OutboundSmsResult {
        if (smsRoleController != null && !smsRoleController.isSmsRoleHeld()) {
            return OutboundSmsResult.Failed(emptyList(), "Default SMS role required")
        }
        val cleanedRecipients = recipients.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanedRecipients.isEmpty() || body.isBlank()) {
            return OutboundSmsResult.Failed(emptyList(), "Missing recipient or message text")
        }

        val dispatchedUris = ArrayList<Uri>()
        val failedUris = ArrayList<Uri>()
        val publicRecipients = ArrayList<String>()
        var resolvedSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID
        var hasFailure = false
        var lastFailureReason: String? = null
        var lastFailureDetails: SmsSendFailureDetails? = null

        for (recipient in cleanedRecipients) {
            when (val decision = resolveRecipientVaultCustodySuspend(recipient = recipient, threadId = threadId)) {
                RecipientVaultCustodyDecision.Public -> {
                    publicRecipients += recipient
                }
                RecipientVaultCustodyDecision.Vaulted -> {
                    val displayTitle =
                        resolveContactDisplayNameSafely(context, contactsResolver, recipient) ?: recipient
                    val vaultResult =
                        sendVaultSmsSuspend(
                            threadId = threadId?.takeIf { it > 0L } ?: 0L,
                            recipient = recipient,
                            displayTitle = displayTitle,
                            body = body,
                            subId = subId,
                            timestampEpochMs = timestampEpochMs,
                            includeSignature = false,
                        )
                    if (vaultResult is OutboundSmsResult.Sent) {
                        dispatchedUris += vaultResult.messageUris
                        resolvedSubId = vaultResult.resolvedSubId
                    } else if (vaultResult is OutboundSmsResult.Failed) {
                        hasFailure = true
                        failedUris += vaultResult.failedUris
                        lastFailureReason = vaultResult.reason
                        lastFailureDetails = vaultResult.failureDetails
                    }
                }
                is RecipientVaultCustodyDecision.LookupFailed -> {
                    hasFailure = true
                    lastFailureReason = decision.reason
                    lastFailureDetails = decision.failureDetails
                }
            }
        }

        if (publicRecipients.isNotEmpty()) {
            val publicResult =
                dispatchPublicOutboundSmsBatch(
                    publicRecipients = publicRecipients,
                    body = body,
                    subId = subId,
                    timestampEpochMs = timestampEpochMs,
                    requestDeliveryReport = requestDeliveryReport,
                    useSimpleCharacters = useSimpleCharacters,
                )
            dispatchedUris += publicResult.dispatchedUris
            failedUris += publicResult.failedUris
            if (publicResult.resolvedSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                resolvedSubId = publicResult.resolvedSubId
            }
            if (publicResult.hasFailure) {
                hasFailure = true
                lastFailureReason = publicResult.failureReason ?: lastFailureReason
                lastFailureDetails = publicResult.failureDetails ?: lastFailureDetails
            }
        }

        return if (!hasFailure && failedUris.isEmpty() && dispatchedUris.isNotEmpty()) {
            OutboundSmsResult.Sent(dispatchedUris, resolvedSubId = resolvedSubId)
        } else {
            OutboundSmsResult.Failed(
                failedUris = failedUris,
                reason = lastFailureReason ?: "One or more messages failed to send",
                failureDetails = lastFailureDetails,
            )
        }
    }

    private data class PublicBatchDispatchOutcome(
        val dispatchedUris: List<Uri>,
        val failedUris: List<Uri>,
        val resolvedSubId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        val hasFailure: Boolean = false,
        val failureReason: String? = null,
        val failureDetails: SmsSendFailureDetails? = null,
    )

    @Suppress("LongParameterList", "LongMethod")
    private suspend fun dispatchPublicOutboundSmsBatch(
        publicRecipients: List<String>,
        body: String,
        subId: Int,
        timestampEpochMs: Long,
        requestDeliveryReport: Boolean,
        useSimpleCharacters: Boolean,
    ): PublicBatchDispatchOutcome {
        val effectiveBody =
            if (useSimpleCharacters) SmsSimpleCharacterTransliterator.transliterate(body) else body
        val subIdResolution = OutboundSimResolver.resolve(subId, activeSimProvider)
        if (subIdResolution !is OutboundSimResolution.Active) {
            val inactiveFailure =
                rejectBatchForInactiveSim(
                    recipients = publicRecipients,
                    effectiveBody = effectiveBody,
                    requestedSubId = subId,
                    timestampEpochMs = timestampEpochMs,
                )
            return PublicBatchDispatchOutcome(
                dispatchedUris = emptyList(),
                failedUris = inactiveFailure.failedUris,
                hasFailure = true,
                failureReason = inactiveFailure.reason,
                failureDetails = inactiveFailure.failureDetails,
            )
        }
        val effectiveSubId = subIdResolution.subscriptionId ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
        val dispatchedUris = ArrayList<Uri>()
        val failedUris = ArrayList<Uri>()
        var lastFailureDetails: SmsSendFailureDetails? = null
        var hasFailure = false

        for (recipient in publicRecipients) {
            val outboxUri =
                providerStore.insertOutboxRow(
                    recipient = recipient,
                    body = effectiveBody,
                    subId = effectiveSubId,
                    timestampEpochMs = timestampEpochMs,
                    requestDeliveryReport = requestDeliveryReport,
                )
            if (outboxUri != null) {
                clearTrackers(outboxUri.toString())
            }
            val dispatchAttempt =
                runCatchingNonCancellation {
                    dispatchSmsWithStatusIntents(
                        subId = effectiveSubId,
                        recipient = recipient,
                        body = effectiveBody,
                        smsUri = outboxUri,
                        timestampEpochMs = timestampEpochMs,
                        requestDeliveryReport = requestDeliveryReport,
                    )
                }
            if (dispatchAttempt.isSuccess) {
                if (outboxUri != null) {
                    dispatchedUris += outboxUri
                }
                logger.info("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_DISPATCHED)
            } else {
                hasFailure = true
                val failureDetails = SmsSendFailureMapper.fromDispatchException(dispatchAttempt.exceptionOrNull())
                lastFailureDetails = failureDetails
                val failedUri =
                    recordFailedSendAttempt(
                        outboxUri = outboxUri,
                        recipient = recipient,
                        effectiveBody = effectiveBody,
                        subId = effectiveSubId,
                        timestampEpochMs = timestampEpochMs,
                        failure = dispatchAttempt.exceptionOrNull(),
                        failureDetails = failureDetails,
                    )
                if (failedUri != null) {
                    failedUris += failedUri
                }
                notificationDispatcher.notifyFailedMessageSuspend(
                    messageUri = failedUri,
                    recipient = recipient,
                    threadId = null,
                    recipientDisplayName = resolveContactDisplayNameSafely(context, contactsResolver, recipient),
                )
            }
        }
        providerStore.refreshInboxIfAuthorized()
        return PublicBatchDispatchOutcome(
            dispatchedUris = dispatchedUris,
            failedUris = failedUris,
            resolvedSubId = effectiveSubId,
            hasFailure = hasFailure,
            failureDetails = lastFailureDetails,
        )
    }

    private suspend fun rejectBatchForInactiveSim(
        recipients: List<String>,
        effectiveBody: String,
        requestedSubId: Int,
        timestampEpochMs: Long,
    ): OutboundSmsResult.Failed {
        val failureDetails = SmsSendFailureMapper.inactiveSimFailure()
        val failedUris = ArrayList<Uri>(recipients.size)
        for (recipient in recipients) {
            val failedUri =
                recordFailedSendAttempt(
                    outboxUri = null,
                    recipient = recipient,
                    effectiveBody = effectiveBody,
                    subId = requestedSubId,
                    timestampEpochMs = timestampEpochMs,
                    failure = null,
                    failureDetails = failureDetails,
                )
            if (failedUri != null) {
                failedUris += failedUri
            }
            notificationDispatcher.notifyFailedMessageSuspend(
                messageUri = failedUri,
                recipient = recipient,
                threadId = null,
                recipientDisplayName = resolveContactDisplayNameSafely(context, contactsResolver, recipient),
            )
        }
        providerStore.refreshInboxIfAuthorized()
        return OutboundSmsResult.Failed(
            failedUris = failedUris,
            reason = INACTIVE_SIM_FAILURE_REASON,
            failureDetails = failureDetails,
        )
    }

    @Suppress("LongParameterList")
    private fun recordFailedSendAttempt(
        outboxUri: Uri?,
        recipient: String,
        effectiveBody: String,
        subId: Int,
        timestampEpochMs: Long,
        failure: Throwable?,
        failureDetails: SmsSendFailureDetails = SmsSendFailureMapper.fromDispatchException(failure),
    ): Uri? {
        val failedUri =
            if (outboxUri != null) {
                providerStore.markRowFailed(outboxUri, errorCode = failureDetails.resultCode)
                outboxUri
            } else {
                providerStore.insertFailedRow(
                    recipient = recipient,
                    body = effectiveBody,
                    subId = subId,
                    timestampEpochMs = timestampEpochMs,
                    errorCode = failureDetails.resultCode,
                )
            }
        if (failedUri != null) {
            trackerStore.saveSendFailure(failedUri.toString(), failureDetails)
        }
        logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED, throwable = failure)
        return failedUri
    }

    /**
     * Resets a failed outbound SMS row to `MESSAGE_TYPE_OUTBOX` and dispatches it again
     * on the selected SIM subscription.
     */
    suspend fun retryFailedSmsSuspend(
        smsUri: Uri,
        subIdOverride: Int? = null,
        timestampEpochMs: Long = System.currentTimeMillis(),
        bodyOverride: String? = null,
    ): OutboundSmsResult {
        val vaultMessageMetaId = VaultSmsUriContract.parseMessageMetaId(smsUri)
        if (vaultMessageMetaId != null) {
            return retryVaultSmsSuspend(
                messageMetaId = vaultMessageMetaId,
                subIdOverride = subIdOverride,
                timestampEpochMs = timestampEpochMs,
                bodyOverride = bodyOverride,
            )
        }
        return executeRetryFailedSms(
            smsUri = smsUri,
            subIdOverride = subIdOverride,
            timestampEpochMs = timestampEpochMs,
            bodyOverride = bodyOverride,
        )
    }

    @Suppress("LongMethod")
    private suspend fun executeRetryFailedSms(
        smsUri: Uri,
        subIdOverride: Int?,
        timestampEpochMs: Long,
        bodyOverride: String? = null,
    ): OutboundSmsResult {
        if (smsRoleController != null && !smsRoleController.isSmsRoleHeld()) {
            return OutboundSmsResult.Failed(listOf(smsUri), "Default SMS role required")
        }
        val row =
            providerStore.readSmsRowForRetry(smsUri)
                ?: return OutboundSmsResult.Failed(listOf(smsUri), "Failed message not found")
        val recipient = row.recipient.trim()
        val body = resolveEffectiveRetryBody(rowBody = row.body, bodyOverride = bodyOverride)
        if (recipient.isEmpty() || body == null) {
            return OutboundSmsResult.Failed(listOf(smsUri), "Missing recipient or message text")
        }

        val requestedSubId =
            subIdOverride
                ?.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0 }
                ?: row.subId
        val subIdResolution = OutboundSimResolver.resolve(requestedSubId, activeSimProvider)
        if (subIdResolution !is OutboundSimResolution.Active) {
            return rejectRetryForInactiveSim(smsUri, recipient)
        }
        val effectiveSubId = subIdResolution.subscriptionId ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID

        val requestDeliveryReport = preferenceReader.isSmsDeliveryReportsEnabledSuspend()
        val claimedRows =
            providerStore.resetRowToOutbox(
                smsUri = smsUri,
                subId = effectiveSubId,
                timestampEpochMs = timestampEpochMs,
                requestDeliveryReport = requestDeliveryReport,
                requireFailedType = true,
                bodyOverride = bodyOverride,
            )
        if (claimedRows <= 0) {
            return OutboundSmsResult.Failed(listOf(smsUri), "Failed message is no longer eligible for retry")
        }
        clearTrackers(smsUri.toString())
        if (bodyOverride != null) {
            reconcileEditedSmsRowIfAvailable(smsUri)
        }

        val attempt =
            runCatchingNonCancellation {
                dispatchSmsWithStatusIntents(
                    subId = effectiveSubId,
                    recipient = recipient,
                    body = body,
                    smsUri = smsUri,
                    timestampEpochMs = timestampEpochMs,
                    requestDeliveryReport = requestDeliveryReport,
                )
            }
        return if (attempt.isSuccess) {
            logger.info("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_DISPATCHED)
            refreshAfterSmsRetry(smsUri, hasBodyOverride = bodyOverride != null)
            OutboundSmsResult.Sent(listOf(smsUri), resolvedSubId = effectiveSubId)
        } else {
            val failureDetails = SmsSendFailureMapper.fromDispatchException(attempt.exceptionOrNull())
            providerStore.markRowFailed(smsUri, errorCode = failureDetails.resultCode)
            trackerStore.saveSendFailure(smsUri.toString(), failureDetails)
            logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED, throwable = attempt.exceptionOrNull())
            notificationDispatcher.notifyFailedMessageSuspend(
                messageUri = smsUri,
                recipient = recipient,
                threadId = null,
                recipientDisplayName = resolveContactDisplayNameSafely(context, contactsResolver, recipient),
            )
            refreshAfterSmsRetry(smsUri, hasBodyOverride = bodyOverride != null)
            OutboundSmsResult.Failed(
                failedUris = listOf(smsUri),
                reason = "Retry dispatch failed",
                failureDetails = failureDetails,
                persistedBodyOverride = bodyOverride != null,
            )
        }
    }

    private suspend fun reconcileEditedSmsRowIfAvailable(smsUri: Uri) {
        val reconciler =
            runCatchingNonCancellation { telephonySyncReconcilerProvider?.invoke() }.getOrNull()
                ?: return
        runCatchingNonCancellation {
            reconciler.reconcileWithProvider(
                triggeredUri = smsUri.toString(),
                includeHiddenCounts = false,
            )
        }
    }

    private fun refreshAfterSmsRetry(
        smsUri: Uri,
        hasBodyOverride: Boolean,
    ) {
        if (hasBodyOverride) {
            providerStore.refreshSmsRowInPlaceIfAuthorized(smsUri)
        } else {
            providerStore.refreshInboxIfAuthorized()
        }
    }

    private fun resolveEffectiveRetryBody(
        rowBody: String,
        bodyOverride: String?,
    ): String? = (bodyOverride ?: rowBody).takeIf { it.isNotBlank() }

    private suspend fun rejectRetryForInactiveSim(
        smsUri: Uri,
        recipient: String,
    ): OutboundSmsResult.Failed {
        val failureDetails = SmsSendFailureMapper.inactiveSimFailure()
        providerStore.markRowFailed(smsUri, errorCode = failureDetails.resultCode)
        trackerStore.saveSendFailure(smsUri.toString(), failureDetails)
        logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED)
        notificationDispatcher.notifyFailedMessageSuspend(
            messageUri = smsUri,
            recipient = recipient,
            threadId = null,
            recipientDisplayName = resolveContactDisplayNameSafely(context, contactsResolver, recipient),
        )
        providerStore.refreshInboxIfAuthorized()
        return OutboundSmsResult.Failed(
            failedUris = listOf(smsUri),
            reason = INACTIVE_SIM_FAILURE_REASON,
            failureDetails = failureDetails,
        )
    }

    @Suppress("LongParameterList")
    private fun dispatchSmsWithStatusIntents(
        subId: Int,
        recipient: String,
        body: String,
        smsUri: Uri?,
        timestampEpochMs: Long,
        requestDeliveryReport: Boolean = false,
        intentRecipient: String = recipient,
    ) {
        smsTransportGateway.sendTextSms(
            subId = subId,
            destinationAddress = recipient,
            body = body,
            sentIntentFactory = { partIndex, totalParts ->
                buildSendStatusPendingIntent(
                    smsUri = smsUri,
                    recipient = intentRecipient,
                    partIndex = partIndex,
                    totalParts = totalParts,
                    requestCode =
                        computePartRequestCode(
                            smsUri = smsUri,
                            recipient = intentRecipient,
                            partIndex = partIndex,
                            timestampEpochMs = timestampEpochMs,
                        ),
                )
            },
            deliveryIntentFactory =
                if (requestDeliveryReport && smsUri != null) {
                    { partIndex, totalParts ->
                        buildDeliveryStatusPendingIntent(
                            smsUri = smsUri,
                            partIndex = partIndex,
                            totalParts = totalParts,
                            requestCode =
                                computeDeliveryRequestCode(
                                    smsUri = smsUri,
                                    recipient = intentRecipient,
                                    partIndex = partIndex,
                                    timestampEpochMs = timestampEpochMs,
                                ),
                        )
                    }
                } else {
                    null
                },
        )
    }

    @Suppress("LongParameterList")
    internal suspend fun onSendStatusResultSuspend(
        smsUri: Uri?,
        recipient: String,
        partIndex: Int,
        totalParts: Int,
        resultCode: Int,
        timestampEpochMs: Long = System.currentTimeMillis(),
        carrierErrorCode: Int = 0,
    ) {
        val vaultMessageMetaId = VaultSmsUriContract.parseMessageMetaId(smsUri)
        val failureRecipientToNotify =
            processSendStatusOutcome(
                smsUri = smsUri,
                recipient = recipient,
                partIndex = partIndex,
                totalParts = totalParts,
                resultCode = resultCode,
                timestampEpochMs = timestampEpochMs,
                carrierErrorCode = carrierErrorCode,
            )
        if (failureRecipientToNotify != null) {
            if (vaultMessageMetaId != null) {
                val vaultThreadId =
                    resolveVaultTrashDao()
                        ?.getMessageMetaById(vaultMessageMetaId)
                        ?.threadId
                        ?.takeIf { it > 0L }
                notifyDiscreetVaultFailureSuspend(threadId = vaultThreadId)
            } else {
                notificationDispatcher.notifyFailedMessageSuspend(
                    messageUri = smsUri,
                    recipient = failureRecipientToNotify,
                    threadId = null,
                    recipientDisplayName = resolveContactDisplayNameSafely(context, contactsResolver, failureRecipientToNotify),
                )
            }
        }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "LongParameterList", "NestedBlockDepth")
    private suspend fun processSendStatusOutcome(
        smsUri: Uri?,
        recipient: String,
        partIndex: Int,
        totalParts: Int,
        resultCode: Int,
        timestampEpochMs: Long,
        carrierErrorCode: Int = 0,
    ): String? {
        ensureTrackersRestoredSuspend()
        val vaultMessageMetaId = VaultSmsUriContract.parseMessageMetaId(smsUri)
        val effectiveTotalParts = totalParts.coerceAtLeast(1)
        val effectivePartIndex = partIndex.coerceIn(0, effectiveTotalParts - 1)
        val trackerKey = smsUri?.toString()
        val tracker =
            if (trackerKey != null) {
                partTrackers.computeIfAbsent(trackerKey) {
                    OutboundPartTracker(totalParts = effectiveTotalParts)
                }
            } else {
                OutboundPartTracker(totalParts = effectiveTotalParts)
            }

        if (resultCode != Activity.RESULT_OK) {
            val failureDetails =
                SmsSendFailureMapper.fromSmsManagerResult(
                    resultCode = resultCode,
                    carrierErrorCode = carrierErrorCode,
                )
            var shouldNotify = false
            synchronized(tracker) {
                tracker.hasFailed = true
                tracker.lastErrorCode = failureDetails.resultCode
                tracker.carrierErrorCode = failureDetails.carrierErrorCode
                tracker.failureReason = failureDetails.reason
                tracker.succeededParts.remove(effectivePartIndex)
                tracker.failedParts.add(effectivePartIndex)
                if (!tracker.notifiedFailure) {
                    tracker.notifiedFailure = true
                    shouldNotify = true
                }
                val finalized = tracker.isComplete()
                if (trackerKey != null) {
                    trackerStore.saveSendFailure(trackerKey, failureDetails)
                    if (finalized) {
                        partTrackers.remove(trackerKey, tracker)
                        trackerStore.removeSendTracker(trackerKey)
                    } else {
                        trackerStore.saveSendTracker(trackerKey, tracker.toPersistedState())
                    }
                }
            }
            if (vaultMessageMetaId != null) {
                resolveVaultTrashDao()?.updateVaultOutboundSmsSendState(
                    messageMetaId = vaultMessageMetaId,
                    smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                    errorCode = failureDetails.resultCode,
                    updatedAtMillis = timestampEpochMs,
                )
            } else if (smsUri != null) {
                providerStore.markRowFailed(smsUri, errorCode = failureDetails.resultCode)
            }
            val resolvedRecipient =
                when {
                    !shouldNotify -> null
                    vaultMessageMetaId != null -> VAULT_FAILURE_NOTIFY_SENTINEL
                    else ->
                        recipient.trim().ifEmpty {
                            smsUri?.let { providerStore.readSmsRowForRetry(it)?.recipient.orEmpty() }.orEmpty()
                        }
                }
            logger.warn(
                "OutboundSmsCustody",
                LogEvent.OUTBOUND_SMS_FAILED,
                mapOf(
                    "partIndex" to LogAttributeValue.of(partIndex),
                    "totalParts" to LogAttributeValue.of(effectiveTotalParts),
                    "resultCode" to LogAttributeValue.of(resultCode),
                    "carrierErrorCode" to LogAttributeValue.of(failureDetails.carrierErrorCode),
                    "failureReason" to LogAttributeValue.of(failureDetails.reason),
                ),
            )
            if (vaultMessageMetaId == null) {
                providerStore.refreshInboxIfAuthorized()
            }
            return resolvedRecipient
        }

        var allPartsSucceeded = false
        synchronized(tracker) {
            val finalized: Boolean
            if (!tracker.hasFailed) {
                tracker.succeededParts.add(effectivePartIndex)
                if (tracker.succeededParts.size >= tracker.totalParts) {
                    allPartsSucceeded = true
                    finalized = true
                } else {
                    finalized = false
                }
            } else {
                tracker.succeededParts.add(effectivePartIndex)
                finalized = tracker.isComplete()
            }
            if (trackerKey != null) {
                if (finalized) {
                    partTrackers.remove(trackerKey, tracker)
                    trackerStore.removeSendTracker(trackerKey)
                } else {
                    trackerStore.saveSendTracker(trackerKey, tracker.toPersistedState())
                }
            }
        }

        if (allPartsSucceeded) {
            if (trackerKey != null) {
                trackerStore.removeSendFailure(trackerKey)
            }
            if (vaultMessageMetaId != null) {
                resolveVaultTrashDao()?.updateVaultOutboundSmsSendState(
                    messageMetaId = vaultMessageMetaId,
                    smsType = Telephony.Sms.MESSAGE_TYPE_SENT,
                    dateSentMillis = timestampEpochMs,
                    errorCode = 0,
                    updatedAtMillis = timestampEpochMs,
                )
            } else {
                if (smsUri != null) {
                    providerStore.markRowSent(
                        smsUri = smsUri,
                        dateSentEpochMs = timestampEpochMs,
                    )
                }
                providerStore.refreshInboxIfAuthorized()
            }
        }
        return null
    }

    internal suspend fun onDeliveryStatusResultSuspend(
        smsUri: Uri?,
        partIndex: Int,
        totalParts: Int,
        providerDeliveryStatus: Int,
    ) {
        if (smsUri == null) return
        ensureTrackersRestoredSuspend()
        processDeliveryStatusOutcomeSuspend(
            smsUri = smsUri,
            partIndex = partIndex,
            totalParts = totalParts,
            providerDeliveryStatus = providerDeliveryStatus,
        )
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    private suspend fun processDeliveryStatusOutcomeSuspend(
        smsUri: Uri,
        partIndex: Int,
        totalParts: Int,
        providerDeliveryStatus: Int,
    ) {
        val vaultMessageMetaId = VaultSmsUriContract.parseMessageMetaId(smsUri)
        val effectiveTotalParts = totalParts.coerceAtLeast(1)
        val effectivePartIndex = partIndex.coerceIn(0, effectiveTotalParts - 1)
        val trackerKey = smsUri.toString()
        val tracker =
            deliveryTrackers.computeIfAbsent(trackerKey) {
                OutboundDeliveryTracker(totalParts = effectiveTotalParts)
            }

        when {
            providerDeliveryStatus >= Telephony.Sms.STATUS_FAILED -> {
                synchronized(tracker) {
                    tracker.hasFailed = true
                    tracker.deliveredParts.remove(effectivePartIndex)
                    tracker.failedParts.add(effectivePartIndex)
                    if (tracker.isComplete()) {
                        deliveryTrackers.remove(trackerKey, tracker)
                        trackerStore.removeDeliveryTracker(trackerKey)
                    } else {
                        trackerStore.saveDeliveryTracker(trackerKey, tracker.toPersistedState())
                    }
                }
                updateDeliveryStatusPersistence(
                    smsUri = smsUri,
                    vaultMessageMetaId = vaultMessageMetaId,
                    deliveryStatus = Telephony.Sms.STATUS_FAILED,
                )
            }
            providerDeliveryStatus == Telephony.Sms.STATUS_PENDING -> {
                val shouldMarkPending =
                    synchronized(tracker) {
                        val pending = !tracker.hasFailed && !tracker.isComplete()
                        if (pending) {
                            trackerStore.saveDeliveryTracker(trackerKey, tracker.toPersistedState())
                        }
                        pending
                    }
                if (shouldMarkPending) {
                    updateDeliveryStatusPersistence(
                        smsUri = smsUri,
                        vaultMessageMetaId = vaultMessageMetaId,
                        deliveryStatus = Telephony.Sms.STATUS_PENDING,
                    )
                }
            }
            providerDeliveryStatus == Telephony.Sms.STATUS_COMPLETE -> {
                var allPartsDelivered = false
                synchronized(tracker) {
                    tracker.deliveredParts.add(effectivePartIndex)
                    val finalized =
                        if (!tracker.hasFailed && tracker.deliveredParts.size >= tracker.totalParts) {
                            allPartsDelivered = true
                            true
                        } else {
                            tracker.hasFailed && tracker.isComplete()
                        }
                    if (finalized) {
                        deliveryTrackers.remove(trackerKey, tracker)
                        trackerStore.removeDeliveryTracker(trackerKey)
                    } else {
                        trackerStore.saveDeliveryTracker(trackerKey, tracker.toPersistedState())
                    }
                }
                if (allPartsDelivered) {
                    updateDeliveryStatusPersistence(
                        smsUri = smsUri,
                        vaultMessageMetaId = vaultMessageMetaId,
                        deliveryStatus = Telephony.Sms.STATUS_COMPLETE,
                    )
                }
            }
        }
    }

    private suspend fun updateDeliveryStatusPersistence(
        smsUri: Uri,
        vaultMessageMetaId: Long?,
        deliveryStatus: Int,
    ) {
        if (vaultMessageMetaId != null) {
            resolveVaultTrashDao()?.updateVaultOutboundSmsDeliveryStatus(
                messageMetaId = vaultMessageMetaId,
                deliveryStatus = deliveryStatus,
                updatedAtMillis = System.currentTimeMillis(),
            )
        } else {
            providerStore.markRowDeliveryStatus(
                smsUri = smsUri,
                deliveryStatus = deliveryStatus,
            )
            providerStore.refreshInboxIfAuthorized()
        }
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

    private fun computeDeliveryRequestCode(
        smsUri: Uri,
        recipient: String,
        partIndex: Int,
        timestampEpochMs: Long,
    ): Int =
        (computePartRequestCode(smsUri, recipient, partIndex, timestampEpochMs) xor DELIVERY_REQUEST_CODE_SALT) and
            0x7FFFFFFF

    internal fun buildSendStatusPendingIntent(
        smsUri: Uri?,
        recipient: String,
        partIndex: Int,
        totalParts: Int,
        requestCode: Int,
    ): PendingIntent {
        val explicitIntent =
            Intent(context, QuickReplySendStatusReceiver::class.java).apply {
                setPackage(context.packageName)
                data = smsUri
                putExtra(QuickReplySendStatusReceiver.EXTRA_RECIPIENT, recipient)
                putExtra(QuickReplySendStatusReceiver.EXTRA_PART_INDEX, partIndex)
                putExtra(QuickReplySendStatusReceiver.EXTRA_TOTAL_PARTS, totalParts)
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

    internal fun buildDeliveryStatusPendingIntent(
        smsUri: Uri,
        partIndex: Int,
        totalParts: Int,
        requestCode: Int,
    ): PendingIntent {
        val explicitIntent =
            Intent(context, SmsDeliveryStatusReceiver::class.java).apply {
                setPackage(context.packageName)
                data = smsUri
                putExtra(SmsDeliveryStatusReceiver.EXTRA_PART_INDEX, partIndex)
                putExtra(SmsDeliveryStatusReceiver.EXTRA_TOTAL_PARTS, totalParts)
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

    companion object {
        private const val DELIVERY_REQUEST_CODE_SALT = 0x5A3C9E17
        private const val VAULT_PREVIEW_MAX_CHARS = 180
        private const val VAULT_FAILURE_NOTIFY_SENTINEL = "__vault_failure__"
    }
}

internal data class InboundSmsSafetyEvaluation(
    val category: SmsCategory?,
    val isScamFlagged: Boolean,
    val phishingBanner: PhishingBanner? = null,
    val categoryOverride: SmsCategory? = null,
)

@Suppress("LongParameterList")
internal suspend fun evaluateInboundSmsSafetySuspend(
    scorer: JointSmsScorer,
    scamDetector: ScamSignalBoundary,
    sms: IncomingSms,
    scopedMoveRuleDaoProvider: (() -> ScopedMoveRuleDao?)? = null,
    keywordSortingRuleDaoProvider: (() -> KeywordSortingRuleDao?)? = null,
    singleMessageOverrideDaoProvider: (() -> SingleMessageOverrideDao?)? = null,
    isUserUnlocked: () -> Boolean = { true },
): InboundSmsSafetyEvaluation {
    if (sms.sender.isBlank() && sms.body.isBlank()) {
        return InboundSmsSafetyEvaluation(category = null, isScamFlagged = false)
    }
    val unlocked = runCatchingNonCancellation { isUserUnlocked() }.getOrDefault(false)
    val scopedRules = if (unlocked) loadScopedRulesForSenderSuspend(scopedMoveRuleDaoProvider, sms.sender) else emptyList()
    val keywordRules = if (unlocked) loadEnabledKeywordRulesSuspend(keywordSortingRuleDaoProvider) else emptyList()
    val singleOverrides =
        if (unlocked) {
            loadSingleMessageOverridesForMessageSuspend(singleMessageOverrideDaoProvider, sms.messageId)
        } else {
            emptyMap()
        }
    val decision =
        runCatchingNonCancellation {
            scorer.classify(
                sms = sms,
                scopedRules = scopedRules,
                singleMessageOverrides = singleOverrides,
                includeTemplateHash = false,
                keywordRules = keywordRules,
            )
        }.getOrNull()
    val scamResult =
        runCatchingNonCancellation {
            scamDetector.evaluate(ScamEvaluationInput(sender = sms.sender, body = sms.body))
        }.getOrNull()
    val phishingBanner = decision?.phishingBanner
    val isScamFlagged = (phishingBanner != null) || (scamResult?.isSuspicious == true)
    val matchedScopedOrGuard =
        decision != null &&
            (
                decision.whyIsThisHere.appliedScopedRule != null ||
                    decision.whyIsThisHere.safetyGuardTriggered
            )
    val matchedOverrideOrKeyword =
        decision != null &&
            (
                singleOverrides.containsKey(sms.messageId) ||
                    keywordRules.any { it.ruleId == decision.winningRuleId }
            )
    val matchedUserRule = matchedScopedOrGuard || matchedOverrideOrKeyword
    return InboundSmsSafetyEvaluation(
        category = decision?.category,
        isScamFlagged = isScamFlagged,
        phishingBanner = phishingBanner,
        categoryOverride = if (matchedUserRule) decision?.category else null,
    )
}

private suspend fun loadSingleMessageOverridesForMessageSuspend(
    singleMessageOverrideDaoProvider: (() -> SingleMessageOverrideDao?)?,
    messageId: String,
): Map<String, com.mysmsapp.privatesms.core.model.SingleMessageOverride> {
    if (messageId.isBlank()) return emptyMap()
    val dao = singleMessageOverrideDaoProvider?.let { runCatchingNonCancellation { it.invoke() }.getOrNull() } ?: return emptyMap()
    return runCatchingNonCancellation {
        dao
            .getByMessageId(messageId)
            ?.let { mapOf(it.messageId to it.toModel()) }
            ?: emptyMap()
    }.getOrDefault(emptyMap())
}

private suspend fun loadScopedRulesForSenderSuspend(
    scopedMoveRuleDaoProvider: (() -> ScopedMoveRuleDao?)?,
    sender: String,
): List<com.mysmsapp.privatesms.core.model.ScopedMoveRule> {
    if (sender.isBlank()) return emptyList()
    val dao = scopedMoveRuleDaoProvider?.let { runCatchingNonCancellation { it.invoke() }.getOrNull() } ?: return emptyList()
    val normalizedSender = TraiHeaderParser.parse(sender).normalizedSender
    if (normalizedSender.isBlank()) return emptyList()
    return runCatchingNonCancellation {
        dao.getRulesForSender(normalizedSender).map { it.toModel() }
    }.getOrDefault(emptyList())
}

private suspend fun loadEnabledKeywordRulesSuspend(
    keywordSortingRuleDaoProvider: (() -> KeywordSortingRuleDao?)?,
): List<com.mysmsapp.privatesms.intelligence.rules.KeywordRuleMatchSpec> {
    val dao = keywordSortingRuleDaoProvider?.let { runCatchingNonCancellation { it.invoke() }.getOrNull() } ?: return emptyList()
    return runCatchingNonCancellation {
        dao.getEnabledSnapshot().map { it.toMatchSpec() }
    }.getOrDefault(emptyList())
}

internal object DirectBootGuard {
    fun isUserUnlocked(context: Context?): Boolean {
        if (context == null) return true
        return runCatchingNonCancellation {
            val userManager = context.getSystemService(UserManager::class.java)
            userManager == null || userManager.isUserUnlocked
        }.getOrDefault(false)
    }
}

private fun buildMutedCandidateKeys(
    threadId: Long?,
    senderAddress: String?,
): List<String> =
    buildList(capacity = 3) {
        if (threadId != null && threadId > 0L) {
            add("thread:$threadId")
        }
        val trimmedSender = senderAddress.orEmpty().trim()
        if (trimmedSender.isNotEmpty()) {
            val lowerKey = "sender:${trimmedSender.lowercase(Locale.ROOT)}"
            add(lowerKey)
            val normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
            if (normalized.isNotEmpty()) {
                val normalizedKey = "sender:$normalized"
                if (normalizedKey != lowerKey) {
                    add(normalizedKey)
                }
            }
        }
    }

@Suppress("LongParameterList", "ReturnCount")
internal suspend fun isThreadOrSenderMutedSuspend(
    threadTriageStateDaoProvider: (() -> ThreadTriageStateDao?)?,
    threadId: Long?,
    senderAddress: String?,
    isUserUnlocked: () -> Boolean = { true },
    appMetadataDaoProvider: (() -> AppMetadataDao?)? = null,
    conversationNotificationPreferenceDaoProvider: (() -> ConversationNotificationPreferenceDao?)? = null,
    nowMillis: () -> Long = System::currentTimeMillis,
): Boolean {
    if (!runCatchingNonCancellation { isUserUnlocked() }.getOrDefault(false)) return false
    val triageDao = threadTriageStateDaoProvider?.let { runCatchingNonCancellation { it.invoke() }.getOrNull() }
    val appMetadataDao = appMetadataDaoProvider?.let { runCatchingNonCancellation { it.invoke() }.getOrNull() }
    val preferenceDao =
        conversationNotificationPreferenceDaoProvider?.let { runCatchingNonCancellation { it.invoke() }.getOrNull() }
    if (triageDao == null && appMetadataDao == null && preferenceDao == null) return false
    val candidateKeys = buildMutedCandidateKeys(threadId, senderAddress)
    if (candidateKeys.isEmpty()) return false
    if (appMetadataDao != null || preferenceDao != null) {
        val snoozeStatus =
            runCatchingNonCancellation {
                PerThreadNotificationChannelManager.reconcileChatSnoozeState(
                    appMetadataDao = appMetadataDao,
                    threadTriageStateDao = triageDao,
                    conversationNotificationPreferenceDao = preferenceDao,
                    threadId = threadId,
                    sender = senderAddress,
                    nowMillis = nowMillis(),
                )
            }.getOrDefault(ChatSnoozeStatus.NONE)
        if (snoozeStatus == ChatSnoozeStatus.ACTIVE) {
            return true
        }
    }
    if (triageDao == null) return false
    return runCatchingNonCancellation {
        triageDao.getByThreadKeys(candidateKeys).any { it.isMuted }
    }.getOrDefault(false)
}

@Suppress("LongParameterList")
internal fun isThreadOrSenderMuted(
    threadTriageStateDaoProvider: (() -> ThreadTriageStateDao?)?,
    threadId: Long?,
    senderAddress: String?,
    isUserUnlocked: () -> Boolean = { true },
    appMetadataDaoProvider: (() -> AppMetadataDao?)? = null,
    conversationNotificationPreferenceDaoProvider: (() -> ConversationNotificationPreferenceDao?)? = null,
    nowMillis: () -> Long = System::currentTimeMillis,
): Boolean =
    runBlocking(Dispatchers.IO) {
        isThreadOrSenderMutedSuspend(
            threadTriageStateDaoProvider = threadTriageStateDaoProvider,
            threadId = threadId,
            senderAddress = senderAddress,
            isUserUnlocked = isUserUnlocked,
            appMetadataDaoProvider = appMetadataDaoProvider,
            conversationNotificationPreferenceDaoProvider = conversationNotificationPreferenceDaoProvider,
            nowMillis = nowMillis,
        )
    }

internal fun resolveQuarantineSmsId(
    prefix: String,
    uri: Uri?,
    fallbackEpochMs: Long,
): String {
    val providerId = uri?.let { runCatching { ContentUris.parseId(it) }.getOrNull() }?.takeIf { it > 0L }
    return if (providerId != null) "$prefix:$providerId" else "$prefix:$fallbackEpochMs"
}

@Suppress("LongParameterList")
internal suspend fun routeUnknownSenderMessageToQuarantineSuspend(
    passbookDaoProvider: (() -> PassbookDao?)?,
    threadTriageStateDaoProvider: (() -> ThreadTriageStateDao?)?,
    smsId: String,
    sender: String,
    previewBody: String,
    threadId: Long?,
    receivedAtEpochMs: Long,
    category: SmsCategory,
) {
    val passbookDao = passbookDaoProvider?.let { provider -> runCatchingNonCancellation { provider.invoke() }.getOrNull() }
    val triageDao = threadTriageStateDaoProvider?.let { provider -> runCatchingNonCancellation { provider.invoke() }.getOrNull() }
    if (passbookDao == null && triageDao == null) return

    val resolvedThreadKey =
        when {
            threadId != null && threadId > 0L -> "thread:$threadId"
            sender.isNotBlank() -> "sender:${SenderAddressNormalizer().normalize(sender)}"
            else -> null
        }

    runCatchingNonCancellation {
        passbookDao?.upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = sender,
                    previewBody = previewBody.take(QUARANTINE_PREVIEW_MAX_CHARS),
                    timestampEpochMillis = receivedAtEpochMs,
                    simSlot = 0,
                    category = category.name,
                    createdAt = receivedAtEpochMs,
                    updatedAt = receivedAtEpochMs,
                ),
            ),
        )
        if (triageDao != null && resolvedThreadKey != null) {
            val existing = triageDao.getByThreadKey(resolvedThreadKey)
            triageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = resolvedThreadKey,
                    isPinned = existing?.isPinned ?: false,
                    pinnedAtMillis = existing?.pinnedAtMillis ?: 0L,
                    isStarred = existing?.isStarred ?: false,
                    isArchived = true,
                    isMuted = true,
                    updatedAtMillis = receivedAtEpochMs,
                ),
            )
        }
    }
}

private const val QUARANTINE_PREVIEW_MAX_CHARS = 240

private fun resolveContactDisplayNameSafely(
    context: Context,
    contactsResolver: ContactsResolver,
    address: String,
): String? =
    resolveContactSafely(
        contactsResolver = contactsResolver,
        address = address,
        isUserUnlocked = { DirectBootGuard.isUserUnlocked(context) },
    )?.displayName?.trim()?.takeIf { it.isNotEmpty() }

@Suppress("LongParameterList")
internal suspend fun shouldQuarantineUnknownSenderSuspend(
    context: Context?,
    preferenceReader: TelephonyMetadataPreferenceReader,
    contactsResolver: ContactsResolver,
    senderAddress: String?,
    trustedSenderDaoProvider: (() -> TrustedSenderDao?)? = null,
    vaultTrashDaoProvider: (() -> VaultTrashDao?)? = null,
    vaultMembershipResolverProvider: (() -> VaultMembershipResolver?)? = null,
    inboxThreadSummaryDaoProvider: (() -> InboxThreadSummaryDao?)? = null,
    singleMessageOverrideDaoProvider: (() -> SingleMessageOverrideDao?)? = null,
    quarantineMessageId: String? = null,
    threadId: Long? = null,
    messageUri: Uri? = null,
    messageBody: String? = null,
    isUserUnlocked: () -> Boolean = { DirectBootGuard.isUserUnlocked(context) },
): Boolean {
    val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(senderAddress)
    return UnknownSenderQuarantinePolicy.evaluateSuspend(
        senderAddress = senderAddress,
        messageBody = messageBody,
        quarantineMode = { preferenceReader.getQuarantineUnknownSendersModeSuspend() },
        isUserUnlocked = { runCatchingNonCancellation { isUserUnlocked() }.getOrDefault(false) },
        hasReadContactsPermission = {
            runCatchingNonCancellation { contactsResolver.hasReadContactsPermission() }.getOrDefault(false)
        },
        isVaultSuppressed = {
            isVaultedOrSuppressedForQuarantineSuspend(
                vaultTrashDaoProvider = vaultTrashDaoProvider,
                vaultMembershipResolverProvider = vaultMembershipResolverProvider,
                threadId = threadId,
                normalizedSender = normalizedSender,
                messageUri = messageUri,
            )
        },
        hasRestoredOverride = {
            hasRestoredNonSpamOverrideForQuarantineSuspend(
                singleMessageOverrideDaoProvider = singleMessageOverrideDaoProvider,
                quarantineMessageId = quarantineMessageId,
            )
        },
        isTrustedSender = {
            isTrustedSenderForQuarantineSuspend(
                trustedSenderDaoProvider = trustedSenderDaoProvider,
                normalizedSender = normalizedSender,
            )
        },
        hasOutboundParticipation = {
            hasOutboundParticipationForQuarantineSuspend(
                inboxThreadSummaryDaoProvider = inboxThreadSummaryDaoProvider,
                threadId = threadId,
                senderAddress = senderAddress,
                normalizedSender = normalizedSender,
            )
        },
        isSavedContact = {
            runCatchingNonCancellation {
                contactsResolver.isSavedContact(senderAddress.orEmpty())
            }.getOrDefault(true)
        },
    )
}

private suspend fun hasRestoredNonSpamOverrideForQuarantineSuspend(
    singleMessageOverrideDaoProvider: (() -> SingleMessageOverrideDao?)?,
    quarantineMessageId: String?,
): Boolean {
    val messageId = quarantineMessageId?.trim().orEmpty()
    if (singleMessageOverrideDaoProvider == null || messageId.isEmpty()) return false
    return runCatchingNonCancellation {
        val dao = singleMessageOverrideDaoProvider.invoke() ?: return@runCatchingNonCancellation false
        val override = dao.getByMessageId(messageId) ?: return@runCatchingNonCancellation false
        !override.targetCategory.equals(SmsCategory.SPAM.name, ignoreCase = true)
    }.getOrDefault(true)
}

private suspend fun isTrustedSenderForQuarantineSuspend(
    trustedSenderDaoProvider: (() -> TrustedSenderDao?)?,
    normalizedSender: String,
): Boolean {
    if (normalizedSender.isEmpty() || trustedSenderDaoProvider == null) return false
    return runCatchingNonCancellation {
        val dao = trustedSenderDaoProvider.invoke() ?: return@runCatchingNonCancellation false
        dao.existsByNormalizedAddress(normalizedSender)
    }.getOrDefault(false)
}

/**
 * Queries indexed outbound-participation metadata in [InboxThreadSummaryDao].
 * Fails open (returns `true`) on DB lookup errors so transient database failures never silently
 * hide legitimate OTPs or active replied conversations.
 */
private suspend fun hasOutboundParticipationForQuarantineSuspend(
    inboxThreadSummaryDaoProvider: (() -> InboxThreadSummaryDao?)?,
    threadId: Long?,
    senderAddress: String?,
    normalizedSender: String,
): Boolean {
    if (inboxThreadSummaryDaoProvider == null) return false
    return runCatchingNonCancellation {
        val dao = inboxThreadSummaryDaoProvider.invoke() ?: return@runCatchingNonCancellation false
        dao.hasOutboundParticipation(
            threadId = threadId,
            senderAddress = senderAddress,
            normalizedSender = normalizedSender.takeIf { it.isNotEmpty() },
        )
    }.getOrDefault(true)
}

@Suppress("ReturnCount")
private suspend fun isVaultedOrSuppressedForQuarantineSuspend(
    vaultTrashDaoProvider: (() -> VaultTrashDao?)?,
    vaultMembershipResolverProvider: (() -> VaultMembershipResolver?)? = null,
    threadId: Long?,
    normalizedSender: String,
    messageUri: Uri?,
): Boolean {
    if (vaultMembershipResolverProvider == null && vaultTrashDaoProvider == null) return false
    return runCatchingNonCancellation {
        if (vaultMembershipResolverProvider != null) {
            val resolver = vaultMembershipResolverProvider.invoke() ?: return@runCatchingNonCancellation true
            if (
                resolver.isThreadOrAddressVaulted(
                    threadId = threadId,
                    address = normalizedSender,
                    failClosed = true,
                )
            ) {
                return@runCatchingNonCancellation true
            }
            val vaultDao = vaultTrashDaoProvider?.invoke() ?: return@runCatchingNonCancellation false
            return@runCatchingNonCancellation isMessageUriSuppressedOrNonProviderSuspend(vaultDao, messageUri)
        }
        val vaultDao = vaultTrashDaoProvider?.invoke() ?: return@runCatchingNonCancellation false
        if (
            vaultDao.isThreadOrNormalizedAddressVaulted(
                threadId = threadId,
                normalizedAddressKey = normalizedSender,
            )
        ) {
            return@runCatchingNonCancellation true
        }
        isMessageUriSuppressedOrNonProviderSuspend(vaultDao, messageUri)
    }.getOrDefault(true)
}

@Suppress("ReturnCount")
private suspend fun isMessageUriSuppressedOrNonProviderSuspend(
    vaultDao: VaultTrashDao,
    messageUri: Uri?,
): Boolean {
    val uriString = messageUri?.toString()
    if (uriString.isNullOrBlank()) return false
    if (vaultDao.findTombstoneByUri(uriString) != null) return true
    val parsedId =
        runCatching { ContentUris.parseId(messageUri) }
            .getOrNull()
            ?.takeIf { it > 0L }
            ?: return false
    val protocol =
        if (uriString.contains("/mms", ignoreCase = true)) {
            MessageProtocol.MMS
        } else {
            MessageProtocol.SMS
        }
    val existingMeta = vaultDao.findByProviderMessage(protocol, parsedId)
    return existingMeta != null && existingMeta.storageState != MessageStorageState.PROVIDER_BACKED
}
