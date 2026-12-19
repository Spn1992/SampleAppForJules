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
import androidx.core.app.PendingIntentCompat
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleDao
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.OtpNotificationMetadata
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsTimestampStore
import com.mysmsapp.privatesms.core.telephony.MmsUris
import com.mysmsapp.privatesms.core.telephony.NormalizedMessageTimestamps
import com.mysmsapp.privatesms.core.telephony.SmsManagerResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.manifest.MmsDownloadResultReceiver
import com.mysmsapp.privatesms.core.telephony.manifest.QuickReplySendStatusReceiver
import com.mysmsapp.privatesms.core.telephony.manifest.SmsDeliveryStatusReceiver
import com.mysmsapp.privatesms.core.telephony.mms.MmsNotificationIndParser
import com.mysmsapp.privatesms.core.telephony.mms.MmsStagingProvider
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsCharset
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeResult
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecoderLimits
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsMessageType
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPart
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.Wap209Headers
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import com.mysmsapp.privatesms.core.telephony.putMmsDateSent
import com.mysmsapp.privatesms.core.telephony.putSmsTimestamps
import com.mysmsapp.privatesms.core.telephony.schedule.SmsSegmentSplitter
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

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
class InboundSmsPersistenceHandler private constructor(
    private val context: Context,
    private val notificationDispatcher: SmsNotificationDispatcher,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val notificationPrivacyFilterProvider: (() -> MessageNotificationPrivacyFilter?)?,
    private val telephonySyncReconcilerProvider: (() -> TelephonySyncReconciler?)?,
    private val contactsResolver: ContactsResolver,
    private val smsScorer: JointSmsScorer,
    private val scamDetector: ScamSignalBoundary,
    private val logger: AppLogger,
    private val preferenceReader: TelephonyMetadataPreferenceReader,
    private val passbookDaoProvider: (() -> PassbookDao?)?,
    private val threadTriageStateDaoProvider: (() -> ThreadTriageStateDao?)?,
    private val scopedMoveRuleDaoProvider: (() -> ScopedMoveRuleDao?)?,
    private val keywordSortingRuleDaoProvider: (() -> KeywordSortingRuleDao?)?,
    private val singleMessageOverrideDaoProvider: (() -> SingleMessageOverrideDao?)?,
    private val trustedSenderDaoProvider: (() -> TrustedSenderDao?)?,
    private val isUserUnlocked: () -> Boolean,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        notificationDispatcher: SmsNotificationDispatcher,
        backgroundInboxSorter: BackgroundInboxSorter,
        notificationPrivacyFilter: Lazy<MessageNotificationPrivacyFilter>,
        telephonySyncReconciler: Lazy<TelephonySyncReconciler>,
        contactsResolver: ContactsResolver,
        scamDetector: DeterministicScamDetector,
        logger: AppLogger,
        preferenceReader: TelephonyMetadataPreferenceReader,
        passbookDao: Lazy<PassbookDao>,
        threadTriageStateDao: Lazy<ThreadTriageStateDao>,
        scopedMoveRuleDao: Lazy<ScopedMoveRuleDao>,
        keywordSortingRuleDao: Lazy<KeywordSortingRuleDao>,
        singleMessageOverrideDao: Lazy<SingleMessageOverrideDao>,
        trustedSenderDao: Lazy<TrustedSenderDao>,
    ) : this(
        context = context,
        notificationDispatcher = notificationDispatcher,
        backgroundInboxSorter = backgroundInboxSorter,
        notificationPrivacyFilterProvider = { notificationPrivacyFilter.get() },
        telephonySyncReconcilerProvider = { telephonySyncReconciler.get() },
        contactsResolver = contactsResolver,
        smsScorer = JointSmsScorer(),
        scamDetector = scamDetector,
        logger = logger,
        preferenceReader = preferenceReader,
        passbookDaoProvider = { passbookDao.get() },
        threadTriageStateDaoProvider = { threadTriageStateDao.get() },
        scopedMoveRuleDaoProvider = { scopedMoveRuleDao.get() },
        keywordSortingRuleDaoProvider = { keywordSortingRuleDao.get() },
        singleMessageOverrideDaoProvider = { singleMessageOverrideDao.get() },
        trustedSenderDaoProvider = { trustedSenderDao.get() },
        isUserUnlocked = { DirectBootGuard.isUserUnlocked(context) },
    )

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
        isUserUnlocked: () -> Boolean = { DirectBootGuard.isUserUnlocked(context) },
    ) : this(
        context = context,
        notificationDispatcher = notificationDispatcher,
        backgroundInboxSorter = backgroundInboxSorter,
        notificationPrivacyFilterProvider = notificationPrivacyFilter?.let { filter -> { filter } },
        telephonySyncReconcilerProvider = telephonySyncReconciler?.let { reconciler -> { reconciler } },
        contactsResolver = contactsResolver,
        smsScorer = smsScorer,
        scamDetector = scamDetector,
        logger = logger,
        preferenceReader = preferenceReader,
        passbookDaoProvider = passbookDao?.let { dao -> { dao } },
        threadTriageStateDaoProvider = threadTriageStateDao?.let { dao -> { dao } },
        scopedMoveRuleDaoProvider = scopedMoveRuleDao?.let { dao -> { dao } },
        keywordSortingRuleDaoProvider = keywordSortingRuleDao?.let { dao -> { dao } },
        singleMessageOverrideDaoProvider = singleMessageOverrideDao?.let { dao -> { dao } },
        trustedSenderDaoProvider = trustedSenderDao?.let { dao -> { dao } },
        isUserUnlocked = isUserUnlocked,
    )

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    fun persistInboundSms(
        messages: Array<SmsMessage>,
        subId: Int,
        receivedAtEpochMs: Long = System.currentTimeMillis(),
    ): Uri? =
        runBlocking(Dispatchers.IO) {
            persistInboundSmsSuspend(
                messages = messages,
                subId = subId,
                receivedAtEpochMs = receivedAtEpochMs,
            )
        }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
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
        telephonySyncReconcilerProvider?.let { provider ->
            runCatching {
                provider.invoke()?.let { reconciler ->
                    reconciler.reconcileWithProvider(
                        triggeredUri = insertedUri.toString(),
                        includeHiddenCounts = false,
                    )
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }
        }
        val isUnknownSenderQuarantined =
            shouldQuarantineUnknownSenderSuspend(
                context = context,
                preferenceReader = preferenceReader,
                contactsResolver = contactsResolver,
                senderAddress = sender,
                trustedSenderDaoProvider = trustedSenderDaoProvider,
            )
        if (isUnknownSenderQuarantined) {
            val smsId = resolveQuarantineSmsId(prefix = "sms", uri = insertedUri, fallbackEpochMs = receivedAtEpochMs)
            val quarantineEvaluation =
                evaluateInboundSmsSafetySuspend(
                    scorer = smsScorer,
                    scamDetector = scamDetector,
                    sms =
                        IncomingSms(
                            messageId = smsId,
                            sender = sender,
                            body = fullBody,
                            timestampEpochMs = receivedAtEpochMs,
                            isSavedContact = false,
                        ),
                    scopedMoveRuleDaoProvider = scopedMoveRuleDaoProvider,
                    keywordSortingRuleDaoProvider = keywordSortingRuleDaoProvider,
                    singleMessageOverrideDaoProvider = singleMessageOverrideDaoProvider,
                    isUserUnlocked = isUserUnlocked,
                )
            routeUnknownSenderMessageToQuarantineSuspend(
                passbookDaoProvider = passbookDaoProvider,
                threadTriageStateDaoProvider = threadTriageStateDaoProvider,
                smsId = smsId,
                sender = sender,
                previewBody = fullBody,
                threadId = resolvedThreadId,
                receivedAtEpochMs = receivedAtEpochMs,
                category = quarantineEvaluation.category ?: SmsCategory.GENERAL,
            )
        }
        val allowNotification =
            !isUnknownSenderQuarantined &&
                !isThreadOrSenderMutedSuspend(
                    threadTriageStateDaoProvider = threadTriageStateDaoProvider,
                    threadId = resolvedThreadId,
                    senderAddress = sender,
                    isUserUnlocked = isUserUnlocked,
                ) &&
                shouldAllowIncomingNotificationSuspend(
                    threadId = resolvedThreadId,
                    sender = sender,
                    insertedUri = insertedUri,
                    body = fullBody,
                )
        if (allowNotification) {
            val resolvedContact = resolveContactSafely(context, contactsResolver, sender)
            val senderDisplayName = resolvedContact?.displayName?.trim()?.takeIf { it.isNotEmpty() }
            val evaluation =
                evaluateInboundSmsSafetySuspend(
                    scorer = smsScorer,
                    scamDetector = scamDetector,
                    sms =
                        IncomingSms(
                            messageId = insertedUri?.toString() ?: "inbound-sms-$receivedAtEpochMs",
                            sender = sender,
                            body = fullBody,
                            timestampEpochMs = receivedAtEpochMs,
                            isSavedContact = resolvedContact != null,
                        ),
                    scopedMoveRuleDaoProvider = scopedMoveRuleDaoProvider,
                    keywordSortingRuleDaoProvider = keywordSortingRuleDaoProvider,
                    singleMessageOverrideDaoProvider = singleMessageOverrideDaoProvider,
                    isUserUnlocked = isUserUnlocked,
                )
            val otpMetadata =
                OtpNotificationMetadata(
                    clipboardAutoClearSeconds = preferenceReader.getOtpClipboardAutoClearSecondsSuspend(),
                    receivedAtEpochMs = receivedAtEpochMs,
                )
            notificationDispatcher.notifyIncomingSmsSuspend(
                messageUri = insertedUri,
                sender = sender,
                body = fullBody,
                subId = subId,
                threadId = resolvedThreadId,
                senderDisplayName = senderDisplayName,
                category = evaluation.category,
                otpMetadata = otpMetadata,
                smartRepliesEnabled = !evaluation.isScamFlagged,
                isScamFlagged = evaluation.isScamFlagged,
                routingOptions =
                    IncomingNotificationRoutingOptions(
                        categoryOverride = evaluation.categoryOverride,
                        phishingBanner = evaluation.phishingBanner,
                        privacyFilterPreVerified = true,
                    ),
            )
        }
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
        return insertedUri
    }

    private suspend fun shouldAllowIncomingNotificationSuspend(
        threadId: Long?,
        sender: String,
        insertedUri: Uri?,
        body: String,
    ): Boolean {
        val provider = notificationPrivacyFilterProvider ?: return false
        return runCatching {
            provider.invoke()?.let { filter ->
                filter.shouldPostIncomingNotification(
                    threadId = threadId,
                    senderAddress = sender,
                    providerMessageUri = insertedUri?.toString(),
                    messageBody = body,
                )
            }
        }.getOrNull() ?: false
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
@Suppress("LongParameterList")
class InboundMmsPersistenceHandler private constructor(
    private val context: Context,
    private val smsTransportGateway: SmsTransportGateway,
    private val mobileDataChecker: MobileDataAvailabilityChecker,
    private val notificationDispatcher: SmsNotificationDispatcher,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val notificationPrivacyFilterProvider: (() -> MessageNotificationPrivacyFilter?)?,
    private val telephonySyncReconcilerProvider: (() -> TelephonySyncReconciler?)?,
    private val contactsResolver: ContactsResolver,
    private val smsScorer: JointSmsScorer,
    private val scamDetector: ScamSignalBoundary,
    private val logger: AppLogger,
    private val preferenceReader: TelephonyMetadataPreferenceReader,
    private val passbookDaoProvider: (() -> PassbookDao?)?,
    private val threadTriageStateDaoProvider: (() -> ThreadTriageStateDao?)?,
    private val scopedMoveRuleDaoProvider: (() -> ScopedMoveRuleDao?)?,
    private val keywordSortingRuleDaoProvider: (() -> KeywordSortingRuleDao?)?,
    private val singleMessageOverrideDaoProvider: (() -> SingleMessageOverrideDao?)?,
    private val trustedSenderDaoProvider: (() -> TrustedSenderDao?)?,
    private val isUserUnlocked: () -> Boolean,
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
        contactsResolver: ContactsResolver,
        scamDetector: DeterministicScamDetector,
        logger: AppLogger,
        preferenceReader: TelephonyMetadataPreferenceReader,
        passbookDao: Lazy<PassbookDao>,
        threadTriageStateDao: Lazy<ThreadTriageStateDao>,
        scopedMoveRuleDao: Lazy<ScopedMoveRuleDao>,
        keywordSortingRuleDao: Lazy<KeywordSortingRuleDao>,
        singleMessageOverrideDao: Lazy<SingleMessageOverrideDao>,
        trustedSenderDao: Lazy<TrustedSenderDao>,
    ) : this(
        context = context,
        smsTransportGateway = smsTransportGateway,
        mobileDataChecker = mobileDataChecker,
        notificationDispatcher = notificationDispatcher,
        backgroundInboxSorter = backgroundInboxSorter,
        notificationPrivacyFilterProvider = { notificationPrivacyFilter.get() },
        telephonySyncReconcilerProvider = { telephonySyncReconciler.get() },
        contactsResolver = contactsResolver,
        smsScorer = JointSmsScorer(),
        scamDetector = scamDetector,
        logger = logger,
        preferenceReader = preferenceReader,
        passbookDaoProvider = { passbookDao.get() },
        threadTriageStateDaoProvider = { threadTriageStateDao.get() },
        scopedMoveRuleDaoProvider = { scopedMoveRuleDao.get() },
        keywordSortingRuleDaoProvider = { keywordSortingRuleDao.get() },
        singleMessageOverrideDaoProvider = { singleMessageOverrideDao.get() },
        trustedSenderDaoProvider = { trustedSenderDao.get() },
        isUserUnlocked = { DirectBootGuard.isUserUnlocked(context) },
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
        contactsResolver: ContactsResolver = EmptyContactsResolver,
        smsScorer: JointSmsScorer = JointSmsScorer(),
        preferenceReader: TelephonyMetadataPreferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
        passbookDao: PassbookDao? = null,
        threadTriageStateDao: ThreadTriageStateDao? = null,
        scamDetector: ScamSignalBoundary = DeterministicScamDetector(),
        scopedMoveRuleDao: ScopedMoveRuleDao? = null,
        keywordSortingRuleDao: KeywordSortingRuleDao? = null,
        trustedSenderDao: TrustedSenderDao? = null,
        singleMessageOverrideDao: SingleMessageOverrideDao? = null,
        isUserUnlocked: () -> Boolean = { DirectBootGuard.isUserUnlocked(context) },
    ) : this(
        context = context,
        smsTransportGateway = smsTransportGateway,
        mobileDataChecker = mobileDataChecker,
        notificationDispatcher = notificationDispatcher,
        backgroundInboxSorter = backgroundInboxSorter,
        notificationPrivacyFilterProvider = notificationPrivacyFilter?.let { filter -> { filter } },
        telephonySyncReconcilerProvider = telephonySyncReconciler?.let { reconciler -> { reconciler } },
        contactsResolver = contactsResolver,
        smsScorer = smsScorer,
        scamDetector = scamDetector,
        logger = logger,
        preferenceReader = preferenceReader,
        passbookDaoProvider = passbookDao?.let { dao -> { dao } },
        threadTriageStateDaoProvider = threadTriageStateDao?.let { dao -> { dao } },
        scopedMoveRuleDaoProvider = scopedMoveRuleDao?.let { dao -> { dao } },
        keywordSortingRuleDaoProvider = keywordSortingRuleDao?.let { dao -> { dao } },
        singleMessageOverrideDaoProvider = singleMessageOverrideDao?.let { dao -> { dao } },
        trustedSenderDaoProvider = trustedSenderDao?.let { dao -> { dao } },
        isUserUnlocked = isUserUnlocked,
    )

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    fun persistAndDownloadInboundMms(
        wapPushPduBytes: ByteArray,
        subId: Int,
        receivedAtEpochMs: Long = System.currentTimeMillis(),
        autoDownload: Boolean = true,
    ): PersistedInboundMmsResult? =
        runBlocking(Dispatchers.IO) {
            persistAndDownloadInboundMmsSuspend(
                wapPushPduBytes = wapPushPduBytes,
                subId = subId,
                receivedAtEpochMs = receivedAtEpochMs,
                autoDownload = autoDownload,
            )
        }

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
                ContentValues().apply {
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
        var retryablePending = !shouldDownload

        if (shouldDownload && mmsId > 0L) {
            val stagingUri = MmsStagingProvider.createStagingUri(context, mmsId)
            val downloadedPendingIntent =
                buildMmsDownloadResultPendingIntent(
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
        telephonySyncReconcilerProvider?.let { provider ->
            runCatching {
                provider.invoke()?.let { reconciler ->
                    reconciler.reconcileWithProvider(
                        triggeredUri = mmsUri.toString(),
                        includeHiddenCounts = false,
                    )
                }
            }
        }
        val isUnknownSenderQuarantined =
            shouldQuarantineUnknownSenderSuspend(
                context = context,
                preferenceReader = preferenceReader,
                contactsResolver = contactsResolver,
                senderAddress = parsed.fromAddress,
                trustedSenderDaoProvider = trustedSenderDaoProvider,
            )
        if (isUnknownSenderQuarantined) {
            val mmsMetaId = resolveQuarantineSmsId(prefix = "mms", uri = mmsUri, fallbackEpochMs = receivedAtEpochMs)
            val quarantineEvaluation =
                evaluateInboundSmsSafetySuspend(
                    scorer = smsScorer,
                    scamDetector = scamDetector,
                    sms =
                        IncomingSms(
                            messageId = mmsMetaId,
                            sender = parsed.fromAddress.orEmpty(),
                            body = parsed.subject.orEmpty(),
                            timestampEpochMs = receivedAtEpochMs,
                            isSavedContact = false,
                        ),
                    scopedMoveRuleDaoProvider = scopedMoveRuleDaoProvider,
                    keywordSortingRuleDaoProvider = keywordSortingRuleDaoProvider,
                    singleMessageOverrideDaoProvider = singleMessageOverrideDaoProvider,
                    isUserUnlocked = isUserUnlocked,
                )
            routeUnknownSenderMessageToQuarantineSuspend(
                passbookDaoProvider = passbookDaoProvider,
                threadTriageStateDaoProvider = threadTriageStateDaoProvider,
                smsId = mmsMetaId,
                sender = parsed.fromAddress.orEmpty(),
                previewBody = parsed.subject.orEmpty(),
                threadId = threadId,
                receivedAtEpochMs = receivedAtEpochMs,
                category = quarantineEvaluation.category ?: SmsCategory.GENERAL,
            )
        }
        val allowNotification =
            !isUnknownSenderQuarantined &&
                !isThreadOrSenderMutedSuspend(
                    threadTriageStateDaoProvider = threadTriageStateDaoProvider,
                    threadId = threadId,
                    senderAddress = parsed.fromAddress,
                    isUserUnlocked = isUserUnlocked,
                ) &&
                (
                    notificationPrivacyFilterProvider?.let { provider ->
                        runCatching {
                            provider.invoke()?.let { filter ->
                                filter.shouldPostIncomingNotification(
                                    threadId = threadId,
                                    senderAddress = parsed.fromAddress,
                                    providerMessageUri = mmsUri.toString(),
                                    messageBody = parsed.subject,
                                )
                            }
                        }.getOrNull()
                    } ?: false
                )
        if (allowNotification) {
            val resolvedContact =
                parsed.fromAddress?.let { resolveContactSafely(context, contactsResolver, it) }
            val senderDisplayName = resolvedContact?.displayName?.trim()?.takeIf { it.isNotEmpty() }
            val evaluation =
                evaluateInboundSmsSafetySuspend(
                    scorer = smsScorer,
                    scamDetector = scamDetector,
                    sms =
                        IncomingSms(
                            messageId = mmsUri.toString(),
                            sender = parsed.fromAddress.orEmpty(),
                            body = parsed.subject.orEmpty(),
                            timestampEpochMs = receivedAtEpochMs,
                            isSavedContact = resolvedContact != null,
                        ),
                    scopedMoveRuleDaoProvider = scopedMoveRuleDaoProvider,
                    keywordSortingRuleDaoProvider = keywordSortingRuleDaoProvider,
                    singleMessageOverrideDaoProvider = singleMessageOverrideDaoProvider,
                    isUserUnlocked = isUserUnlocked,
                )
            val otpMetadata =
                OtpNotificationMetadata(
                    clipboardAutoClearSeconds = preferenceReader.getOtpClipboardAutoClearSecondsSuspend(),
                    receivedAtEpochMs = receivedAtEpochMs,
                )
            notificationDispatcher.notifyIncomingMmsSuspend(
                mmsUri = mmsUri,
                sender = parsed.fromAddress,
                subject = parsed.subject,
                retryableDownloadPending = retryablePending,
                subId = subId,
                threadId = threadId,
                senderDisplayName = senderDisplayName,
                category = evaluation.category,
                otpMetadata = otpMetadata,
                isScamFlagged = evaluation.isScamFlagged,
                routingOptions =
                    IncomingNotificationRoutingOptions(
                        categoryOverride = evaluation.categoryOverride,
                        phishingBanner = evaluation.phishingBanner,
                        privacyFilterPreVerified = true,
                    ),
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
        val update =
            ContentValues().apply {
                put(Telephony.Mms.STATUS, TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE)
            }
        runCatching { context.contentResolver.update(rowUri, update, null, null) }
    }

    internal fun markMmsDownloadCompleted(
        mmsId: Long,
        stagingUri: Uri?,
    ) {
        if (mmsId <= 0L) return
        if (stagingUri == null) {
            markMmsDownloadRetryable(mmsId)
            logger.warn("InboundMmsCustody", LogEvent.INBOUND_MMS_DOWNLOAD_FAILED)
            return
        }

        val limits = MmsDecoderLimits()
        val downloadedBytes = readBoundedStagingBytes(stagingUri, limits.maxPduBytes)
        if (downloadedBytes == null || downloadedBytes.isEmpty()) {
            markMmsDownloadRetryable(mmsId)
            logger.warn("InboundMmsCustody", LogEvent.INBOUND_MMS_DOWNLOAD_FAILED)
            return
        }

        val retrieveConf = decodeRetrieveConfOrNull(downloadedBytes, limits)
        if (retrieveConf == null) {
            markMmsDownloadRetryable(mmsId)
            logger.warn("InboundMmsCustody", LogEvent.INBOUND_MMS_DOWNLOAD_FAILED)
            return
        }

        val persisted = persistFallbackRetrieveConf(mmsId = mmsId, pdu = retrieveConf)
        if (!persisted) {
            markMmsDownloadRetryable(mmsId)
            logger.warn("InboundMmsCustody", LogEvent.INBOUND_MMS_DOWNLOAD_FAILED)
            return
        }

        runCatching { context.contentResolver.delete(stagingUri, null, null) }
        logger.info(
            "InboundMmsCustody",
            LogEvent.INBOUND_MMS_PERSISTED,
            mapOf("parts" to LogAttributeValue.of(retrieveConf.parts.size)),
        )
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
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

    private fun persistFallbackRetrieveConf(
        mmsId: Long,
        pdu: RetrieveConfPdu,
    ): Boolean =
        runCatching {
            persistFallbackAddresses(mmsId, pdu)
            pdu.parts.forEachIndexed { index, part ->
                persistFallbackPart(mmsId, index, part)
            }
            val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
            val update = buildFallbackRetrieveConfUpdateValues(pdu)
            context.contentResolver.update(rowUri, update, null, null)
            true
        }.getOrDefault(false)

    private fun persistFallbackAddresses(
        mmsId: Long,
        pdu: RetrieveConfPdu,
    ) {
        val existingFrom = readExistingFromAddresses(mmsId)
        pdu.from?.let { fromAddr ->
            if (fromAddr.address.isNotBlank() && fromAddr.address !in existingFrom) {
                insertFallbackAddress(mmsId, fromAddr, Wap209Headers.FROM)
            }
        }
        pdu.to.forEach { addr ->
            if (addr.address.isNotBlank()) {
                insertFallbackAddress(mmsId, addr, Wap209Headers.TO)
            }
        }
        pdu.cc.forEach { addr ->
            if (addr.address.isNotBlank()) {
                insertFallbackAddress(mmsId, addr, Wap209Headers.CC)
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

    private fun insertFallbackAddress(
        mmsId: Long,
        address: MmsAddress,
        addrType: Int,
    ) {
        val values =
            ContentValues().apply {
                put(Telephony.Mms.Addr.MSG_ID, mmsId)
                put(Telephony.Mms.Addr.ADDRESS, address.address)
                put(Telephony.Mms.Addr.TYPE, addrType)
                put(Telephony.Mms.Addr.CHARSET, address.charsetMibEnum)
            }
        context.contentResolver.insert(MmsUris.addrUriForMessage(mmsId), values)
            ?: throw IOException("Failed to insert fallback MMS addr row")
    }

    private fun persistFallbackPart(
        mmsId: Long,
        seqOrder: Int,
        part: MmsPart,
    ) {
        val normalizedMime = part.contentType.lowercase(Locale.ROOT)
        val isInlineText = isInlineTextMime(normalizedMime)
        val partValues = buildFallbackPartValues(mmsId, seqOrder, part, normalizedMime, isInlineText)
        val insertedPartUri =
            context.contentResolver.insert(MmsUris.partUriForMessage(mmsId), partValues)
                ?: throw IOException("Failed to insert fallback MMS part row")
        if (!isInlineText && part.payload.isNotEmpty()) {
            writeFallbackBinaryPart(insertedPartUri, part.payload)
        }
    }

    private fun isInlineTextMime(normalizedMime: String): Boolean =
        normalizedMime == "text/plain" ||
            normalizedMime == "text/html" ||
            normalizedMime == WspContentTypeCodec.MIME_SMIL

    private fun buildFallbackPartValues(
        mmsId: Long,
        seqOrder: Int,
        part: MmsPart,
        normalizedMime: String,
        isInlineText: Boolean,
    ): ContentValues =
        ContentValues().apply {
            put(Telephony.Mms.Part.MSG_ID, mmsId)
            put(Telephony.Mms.Part.SEQ, if (normalizedMime == WspContentTypeCodec.MIME_SMIL) -1 else seqOrder)
            put(Telephony.Mms.Part.CONTENT_TYPE, normalizedMime)
            val effectiveCharset = part.charsetMibEnum ?: if (isInlineText) MmsCharset.MIB_UTF_8 else null
            effectiveCharset?.let { put(Telephony.Mms.Part.CHARSET, it) }
            part.contentId?.let { put(Telephony.Mms.Part.CONTENT_ID, it) }
            part.contentLocation?.let { put(Telephony.Mms.Part.CONTENT_LOCATION, it) }
            part.name?.let { put(Telephony.Mms.Part.NAME, it) }
            part.filename?.let { put(Telephony.Mms.Part.FILENAME, it) }
            if (isInlineText) {
                put(Telephony.Mms.Part.TEXT, part.decodeTextPayload().orEmpty())
            }
        }

    private fun writeFallbackBinaryPart(
        partUri: Uri,
        payload: ByteArray,
    ) {
        context.contentResolver.openOutputStream(partUri)?.use { output ->
            output.write(payload)
            output.flush()
        } ?: throw IOException("Failed to open output stream for fallback MMS binary part")
    }

    private fun buildFallbackRetrieveConfUpdateValues(pdu: RetrieveConfPdu): ContentValues =
        ContentValues().apply {
            put(Telephony.Mms.STATUS, TelephonyCustodyContract.MMS_STATUS_UNSTARTED)
            put(Telephony.Mms.MESSAGE_TYPE, MmsMessageType.RETRIEVE_CONF.wireOctet)
            put(Telephony.Mms.CONTENT_TYPE, pdu.contentType.normalizedMimeType)
            put(Telephony.Mms.RETRIEVE_STATUS, pdu.retrieveStatus.wireOctet)
            put(Telephony.Mms.MESSAGE_SIZE, pdu.parts.sumOf { it.payload.size })
            pdu.messageId?.takeIf { it.isNotBlank() }?.let { put(Telephony.Mms.MESSAGE_ID, it) }
            pdu.transactionId?.takeIf { it.isNotBlank() }?.let { put(Telephony.Mms.TRANSACTION_ID, it) }
            pdu.subject?.text?.takeIf { it.isNotBlank() }?.let { subjectText ->
                put(Telephony.Mms.SUBJECT, subjectText)
                put(Telephony.Mms.SUBJECT_CHARSET, pdu.subject.charsetMibEnum)
            }
            if (pdu.dateEpochSeconds > 0L) {
                putMmsDateSent(EpochMillis.fromMmsProvider(pdu.dateEpochSeconds))
            }
        }

    companion object {
        private const val STAGING_READ_BUFFER_BYTES = 8_192
    }

    private fun buildMmsDownloadResultPendingIntent(
        mmsId: Long,
        stagingUri: Uri,
    ): PendingIntent {
        val explicitIntent =
            Intent(context, MmsDownloadResultReceiver::class.java).apply {
                setPackage(context.packageName)
                putExtra(MmsDownloadResultReceiver.EXTRA_MMS_ID, mmsId)
                putExtra(MmsDownloadResultReceiver.EXTRA_STAGING_URI, stagingUri.toString())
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

sealed interface OutboundSmsResult {
    data class Sent(
        val messageUris: List<Uri>,
    ) : OutboundSmsResult

    data class Failed(
        val failedUris: List<Uri>,
        val reason: String,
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
@Suppress("LongParameterList", "TooManyFunctions")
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
    ) : this(
        context = context,
        smsTransportGateway = smsTransportGateway,
        notificationDispatcher = notificationDispatcher,
        providerStore = providerStore,
        smsRoleController = smsRoleController,
        contactsResolver = contactsResolver,
        logger = PrivacySafeLogger(),
        preferenceReader = preferenceReader,
    )

    constructor(
        context: Context,
        smsTransportGateway: SmsTransportGateway,
        notificationDispatcher: SmsNotificationDispatcher,
        backgroundInboxSorter: BackgroundInboxSorter,
        logger: AppLogger = PrivacySafeLogger(),
        contactsResolver: ContactsResolver = EmptyContactsResolver,
        preferenceReader: TelephonyMetadataPreferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
    ) : this(
        context = context,
        smsTransportGateway = smsTransportGateway,
        notificationDispatcher = notificationDispatcher,
        providerStore = TelephonySmsProviderStore(context, backgroundInboxSorter),
        smsRoleController = null,
        contactsResolver = contactsResolver,
        logger = logger,
        preferenceReader = preferenceReader,
    )

    private class OutboundPartTracker(
        val totalParts: Int,
        val succeededParts: MutableSet<Int> = mutableSetOf(),
        val failedParts: MutableSet<Int> = mutableSetOf(),
        var hasFailed: Boolean = false,
        var notifiedFailure: Boolean = false,
    ) {
        fun toPersistedState(): PersistedSendTrackerState =
            PersistedSendTrackerState(
                totalParts = totalParts,
                succeededParts = succeededParts.toSet(),
                failedParts = failedParts.toSet(),
                hasFailed = hasFailed,
                notifiedFailure = notifiedFailure,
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

    private val partTrackers = ConcurrentHashMap<String, OutboundPartTracker>()
    private val deliveryTrackers = ConcurrentHashMap<String, OutboundDeliveryTracker>()
    private val trackersRestored = AtomicBoolean(false)
    private val trackerRestoreLock = Any()

    private fun ensureTrackersRestored() {
        if (trackersRestored.get()) return
        synchronized(trackerRestoreLock) {
            if (trackersRestored.get()) return
            for ((key, state) in trackerStore.loadAllSendTrackers()) {
                partTrackers.putIfAbsent(
                    key,
                    OutboundPartTracker(
                        totalParts = state.totalParts.coerceAtLeast(1),
                        succeededParts = state.succeededParts.toMutableSet(),
                        failedParts = state.failedParts.toMutableSet(),
                        hasFailed = state.hasFailed,
                        notifiedFailure = state.notifiedFailure,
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
            trackersRestored.set(true)
        }
    }

    private fun clearTrackers(trackerKey: String) {
        ensureTrackersRestored()
        partTrackers.remove(trackerKey)
        deliveryTrackers.remove(trackerKey)
        trackerStore.removeSendTracker(trackerKey)
        trackerStore.removeDeliveryTracker(trackerKey)
    }

    fun sendAndPersistSms(
        recipients: List<String>,
        body: String,
        subId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        timestampEpochMs: Long = System.currentTimeMillis(),
    ): OutboundSmsResult {
        if (smsRoleController != null && !smsRoleController.isSmsRoleHeld()) {
            return OutboundSmsResult.Failed(emptyList(), "Default SMS role required")
        }
        val cleanedRecipients = recipients.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanedRecipients.isEmpty() || body.isBlank()) {
            return OutboundSmsResult.Failed(emptyList(), "Missing recipient or message text")
        }

        val requestDeliveryReport = preferenceReader.isSmsDeliveryReportsEnabled()
        val effectiveBody =
            if (preferenceReader.isSmsSimpleCharactersEnabled()) {
                SmsSimpleCharacterTransliterator.transliterate(body)
            } else {
                body
            }
        val dispatchedUris = ArrayList<Uri>()
        val failedUris = ArrayList<Uri>()

        for (recipient in cleanedRecipients) {
            val outboxUri =
                providerStore.insertOutboxRow(
                    recipient = recipient,
                    body = effectiveBody,
                    subId = subId,
                    timestampEpochMs = timestampEpochMs,
                    requestDeliveryReport = requestDeliveryReport,
                )
            if (outboxUri != null) {
                clearTrackers(outboxUri.toString())
            }
            try {
                dispatchSmsWithStatusIntents(
                    subId = subId,
                    recipient = recipient,
                    body = effectiveBody,
                    smsUri = outboxUri,
                    timestampEpochMs = timestampEpochMs,
                    requestDeliveryReport = requestDeliveryReport,
                )
                if (outboxUri != null) {
                    dispatchedUris += outboxUri
                }
                logger.info("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_DISPATCHED)
            } catch (e: Exception) {
                val failedUri =
                    if (outboxUri != null) {
                        providerStore.markRowFailed(outboxUri)
                        outboxUri
                    } else {
                        providerStore.insertFailedRow(
                            recipient = recipient,
                            body = effectiveBody,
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
                    threadId = null,
                    recipientDisplayName = resolveContactDisplayNameSafely(context, contactsResolver, recipient),
                )
            }
        }

        providerStore.refreshInboxIfAuthorized()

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
        if (smsRoleController != null && !smsRoleController.isSmsRoleHeld()) {
            return OutboundSmsResult.Failed(listOf(smsUri), "Default SMS role required")
        }
        val row =
            providerStore.readSmsRowForRetry(smsUri)
                ?: return OutboundSmsResult.Failed(listOf(smsUri), "Failed message not found")
        val recipient = row.recipient.trim()
        val body = row.body
        if (recipient.isEmpty() || body.isBlank()) {
            return OutboundSmsResult.Failed(listOf(smsUri), "Missing recipient or message text")
        }

        val effectiveSubId =
            subIdOverride
                ?.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0 }
                ?: row.subId

        val requestDeliveryReport = preferenceReader.isSmsDeliveryReportsEnabled()
        clearTrackers(smsUri.toString())
        providerStore.resetRowToOutbox(
            smsUri = smsUri,
            subId = effectiveSubId,
            timestampEpochMs = timestampEpochMs,
            requestDeliveryReport = requestDeliveryReport,
        )

        return try {
            dispatchSmsWithStatusIntents(
                subId = effectiveSubId,
                recipient = recipient,
                body = body,
                smsUri = smsUri,
                timestampEpochMs = timestampEpochMs,
                requestDeliveryReport = requestDeliveryReport,
            )
            logger.info("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_DISPATCHED)
            providerStore.refreshInboxIfAuthorized()
            OutboundSmsResult.Sent(listOf(smsUri))
        } catch (e: Exception) {
            providerStore.markRowFailed(smsUri)
            logger.error("OutboundSmsCustody", LogEvent.OUTBOUND_SMS_FAILED, throwable = e)
            notificationDispatcher.notifyFailedMessage(
                messageUri = smsUri,
                recipient = recipient,
                threadId = null,
                recipientDisplayName = resolveContactDisplayNameSafely(context, contactsResolver, recipient),
            )
            providerStore.refreshInboxIfAuthorized()
            OutboundSmsResult.Failed(listOf(smsUri), "Retry dispatch failed")
        }
    }

    @Suppress("LongParameterList")
    private fun dispatchSmsWithStatusIntents(
        subId: Int,
        recipient: String,
        body: String,
        smsUri: Uri?,
        timestampEpochMs: Long,
        requestDeliveryReport: Boolean = false,
    ) {
        smsTransportGateway.sendTextSms(
            subId = subId,
            destinationAddress = recipient,
            body = body,
            sentIntentFactory = { partIndex, totalParts ->
                buildSendStatusPendingIntent(
                    smsUri = smsUri,
                    recipient = recipient,
                    partIndex = partIndex,
                    totalParts = totalParts,
                    requestCode =
                        computePartRequestCode(
                            smsUri = smsUri,
                            recipient = recipient,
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
                                    recipient = recipient,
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

    @Suppress("CyclomaticComplexMethod", "LongMethod", "NestedBlockDepth")
    internal fun onSendStatusResult(
        smsUri: Uri?,
        recipient: String,
        partIndex: Int,
        totalParts: Int,
        resultCode: Int,
        timestampEpochMs: Long = System.currentTimeMillis(),
    ) {
        ensureTrackersRestored()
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
            var shouldNotify = false
            var finalized = false
            var persistedSnapshot: PersistedSendTrackerState? = null
            synchronized(tracker) {
                tracker.hasFailed = true
                tracker.succeededParts.remove(effectivePartIndex)
                tracker.failedParts.add(effectivePartIndex)
                if (!tracker.notifiedFailure) {
                    tracker.notifiedFailure = true
                    shouldNotify = true
                }
                finalized = tracker.isComplete()
                if (!finalized && trackerKey != null) {
                    persistedSnapshot = tracker.toPersistedState()
                }
            }
            if (trackerKey != null) {
                if (finalized) {
                    partTrackers.remove(trackerKey)
                    trackerStore.removeSendTracker(trackerKey)
                } else {
                    persistedSnapshot?.let { trackerStore.saveSendTracker(trackerKey, it) }
                }
            }
            if (smsUri != null) {
                providerStore.markRowFailed(smsUri)
            }
            if (shouldNotify) {
                val resolvedRecipient =
                    recipient.trim().ifEmpty {
                        smsUri?.let { providerStore.readSmsRowForRetry(it)?.recipient.orEmpty() }.orEmpty()
                    }
                notificationDispatcher.notifyFailedMessage(
                    messageUri = smsUri,
                    recipient = resolvedRecipient,
                    threadId = null,
                    recipientDisplayName = resolveContactDisplayNameSafely(context, contactsResolver, resolvedRecipient),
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
            providerStore.refreshInboxIfAuthorized()
            return
        }

        var allPartsSucceeded = false
        var finalized = false
        var persistedSnapshot: PersistedSendTrackerState? = null
        synchronized(tracker) {
            if (!tracker.hasFailed) {
                tracker.succeededParts.add(effectivePartIndex)
                if (tracker.succeededParts.size >= tracker.totalParts) {
                    allPartsSucceeded = true
                    finalized = true
                }
            } else {
                tracker.succeededParts.add(effectivePartIndex)
                finalized = tracker.isComplete()
            }
            if (!finalized && trackerKey != null) {
                persistedSnapshot = tracker.toPersistedState()
            }
        }

        if (trackerKey != null) {
            if (finalized) {
                partTrackers.remove(trackerKey)
                trackerStore.removeSendTracker(trackerKey)
            } else {
                persistedSnapshot?.let { trackerStore.saveSendTracker(trackerKey, it) }
            }
        }

        if (allPartsSucceeded) {
            if (smsUri != null) {
                providerStore.markRowSent(
                    smsUri = smsUri,
                    dateSentEpochMs = timestampEpochMs,
                )
            }
            providerStore.refreshInboxIfAuthorized()
        }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    internal fun onDeliveryStatusResult(
        smsUri: Uri?,
        partIndex: Int,
        totalParts: Int,
        providerDeliveryStatus: Int,
    ) {
        if (smsUri == null) return
        ensureTrackersRestored()
        val effectiveTotalParts = totalParts.coerceAtLeast(1)
        val effectivePartIndex = partIndex.coerceIn(0, effectiveTotalParts - 1)
        val trackerKey = smsUri.toString()
        val tracker =
            deliveryTrackers.computeIfAbsent(trackerKey) {
                OutboundDeliveryTracker(totalParts = effectiveTotalParts)
            }

        when {
            providerDeliveryStatus >= Telephony.Sms.STATUS_FAILED -> {
                var finalized = false
                var persistedSnapshot: PersistedDeliveryTrackerState? = null
                synchronized(tracker) {
                    tracker.hasFailed = true
                    tracker.deliveredParts.remove(effectivePartIndex)
                    tracker.failedParts.add(effectivePartIndex)
                    finalized = tracker.isComplete()
                    if (!finalized) {
                        persistedSnapshot = tracker.toPersistedState()
                    }
                }
                if (finalized) {
                    deliveryTrackers.remove(trackerKey)
                    trackerStore.removeDeliveryTracker(trackerKey)
                } else {
                    persistedSnapshot?.let { trackerStore.saveDeliveryTracker(trackerKey, it) }
                }
                providerStore.markRowDeliveryStatus(
                    smsUri = smsUri,
                    deliveryStatus = Telephony.Sms.STATUS_FAILED,
                )
                providerStore.refreshInboxIfAuthorized()
            }
            providerDeliveryStatus == Telephony.Sms.STATUS_PENDING -> {
                val (shouldMarkPending, snapshot) =
                    synchronized(tracker) {
                        val pending = !tracker.hasFailed
                        pending to if (pending) tracker.toPersistedState() else null
                    }
                if (shouldMarkPending) {
                    snapshot?.let { trackerStore.saveDeliveryTracker(trackerKey, it) }
                    providerStore.markRowDeliveryStatus(
                        smsUri = smsUri,
                        deliveryStatus = Telephony.Sms.STATUS_PENDING,
                    )
                    providerStore.refreshInboxIfAuthorized()
                }
            }
            providerDeliveryStatus == Telephony.Sms.STATUS_COMPLETE -> {
                var allPartsDelivered = false
                var finalized = false
                var persistedSnapshot: PersistedDeliveryTrackerState? = null
                synchronized(tracker) {
                    tracker.deliveredParts.add(effectivePartIndex)
                    if (!tracker.hasFailed && tracker.deliveredParts.size >= tracker.totalParts) {
                        allPartsDelivered = true
                        finalized = true
                    } else if (tracker.hasFailed && tracker.isComplete()) {
                        finalized = true
                    } else {
                        persistedSnapshot = tracker.toPersistedState()
                    }
                }
                if (finalized) {
                    deliveryTrackers.remove(trackerKey)
                    trackerStore.removeDeliveryTracker(trackerKey)
                } else {
                    persistedSnapshot?.let { trackerStore.saveDeliveryTracker(trackerKey, it) }
                }
                if (allPartsDelivered) {
                    providerStore.markRowDeliveryStatus(
                        smsUri = smsUri,
                        deliveryStatus = Telephony.Sms.STATUS_COMPLETE,
                    )
                    providerStore.refreshInboxIfAuthorized()
                }
            }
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
    val unlocked = runCatching { isUserUnlocked() }.getOrDefault(false)
    val scopedRules = if (unlocked) loadScopedRulesForSenderSuspend(scopedMoveRuleDaoProvider, sms.sender) else emptyList()
    val keywordRules = if (unlocked) loadEnabledKeywordRulesSuspend(keywordSortingRuleDaoProvider) else emptyList()
    val singleOverrides =
        if (unlocked) {
            loadSingleMessageOverridesForMessageSuspend(singleMessageOverrideDaoProvider, sms.messageId)
        } else {
            emptyMap()
        }
    val decision =
        runCatching {
            scorer.classify(
                sms = sms,
                scopedRules = scopedRules,
                singleMessageOverrides = singleOverrides,
                includeTemplateHash = false,
                keywordRules = keywordRules,
            )
        }.getOrNull()
    val scamResult =
        runCatching {
            scamDetector.evaluate(ScamEvaluationInput(sender = sms.sender, body = sms.body))
        }.getOrNull()
    val phishingBanner = decision?.phishingBanner
    val isScamFlagged = (phishingBanner != null) || (scamResult?.isSuspicious == true)
    val matchedUserRule =
        decision != null &&
            (
                decision.whyIsThisHere.appliedScopedRule != null ||
                    singleOverrides.containsKey(sms.messageId) ||
                    keywordRules.any { it.ruleId == decision.winningRuleId }
            )
    return InboundSmsSafetyEvaluation(
        category = decision?.category,
        isScamFlagged = isScamFlagged,
        phishingBanner = phishingBanner,
        categoryOverride = if (matchedUserRule) decision?.category else null,
    )
}

@Suppress("LongParameterList")
internal fun evaluateInboundSmsSafety(
    scorer: JointSmsScorer,
    scamDetector: ScamSignalBoundary,
    sms: IncomingSms,
    scopedMoveRuleDaoProvider: (() -> ScopedMoveRuleDao?)? = null,
    keywordSortingRuleDaoProvider: (() -> KeywordSortingRuleDao?)? = null,
    singleMessageOverrideDaoProvider: (() -> SingleMessageOverrideDao?)? = null,
    isUserUnlocked: () -> Boolean = { true },
): InboundSmsSafetyEvaluation =
    runBlocking(Dispatchers.IO) {
        evaluateInboundSmsSafetySuspend(
            scorer = scorer,
            scamDetector = scamDetector,
            sms = sms,
            scopedMoveRuleDaoProvider = scopedMoveRuleDaoProvider,
            keywordSortingRuleDaoProvider = keywordSortingRuleDaoProvider,
            singleMessageOverrideDaoProvider = singleMessageOverrideDaoProvider,
            isUserUnlocked = isUserUnlocked,
        )
    }

private suspend fun loadSingleMessageOverridesForMessageSuspend(
    singleMessageOverrideDaoProvider: (() -> SingleMessageOverrideDao?)?,
    messageId: String,
): Map<String, com.mysmsapp.privatesms.core.model.SingleMessageOverride> {
    if (messageId.isBlank()) return emptyMap()
    val dao = singleMessageOverrideDaoProvider?.let { runCatching { it.invoke() }.getOrNull() } ?: return emptyMap()
    return runCatching {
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
    val dao = scopedMoveRuleDaoProvider?.let { runCatching { it.invoke() }.getOrNull() } ?: return emptyList()
    val normalizedSender = TraiHeaderParser.parse(sender).normalizedSender
    if (normalizedSender.isBlank()) return emptyList()
    return runCatching {
        dao.getRulesForSender(normalizedSender).map { it.toModel() }
    }.getOrDefault(emptyList())
}

private suspend fun loadEnabledKeywordRulesSuspend(
    keywordSortingRuleDaoProvider: (() -> KeywordSortingRuleDao?)?,
): List<com.mysmsapp.privatesms.intelligence.rules.KeywordRuleMatchSpec> {
    val dao = keywordSortingRuleDaoProvider?.let { runCatching { it.invoke() }.getOrNull() } ?: return emptyList()
    return runCatching {
        dao.getEnabledSnapshot().map { it.toMatchSpec() }
    }.getOrDefault(emptyList())
}

internal object DirectBootGuard {
    fun isUserUnlocked(context: Context?): Boolean {
        if (context == null) return true
        return runCatching {
            val userManager = context.getSystemService(UserManager::class.java)
            userManager == null || userManager.isUserUnlocked
        }.getOrDefault(false)
    }
}

internal suspend fun isThreadOrSenderMutedSuspend(
    threadTriageStateDaoProvider: (() -> ThreadTriageStateDao?)?,
    threadId: Long?,
    senderAddress: String?,
    isUserUnlocked: () -> Boolean = { true },
): Boolean {
    if (!runCatching { isUserUnlocked() }.getOrDefault(false)) return false
    val triageDao = threadTriageStateDaoProvider?.let { runCatching { it.invoke() }.getOrNull() } ?: return false
    return runCatching {
        if (threadId != null && threadId > 0L && triageDao.getByThreadKey("thread:$threadId")?.isMuted == true) {
            return@runCatching true
        }
        val trimmedSender = senderAddress.orEmpty().trim()
        if (trimmedSender.isEmpty()) return@runCatching false
        val lowerKey = "sender:${trimmedSender.lowercase(Locale.ROOT)}"
        if (triageDao.getByThreadKey(lowerKey)?.isMuted == true) {
            return@runCatching true
        }
        val normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
        if (normalized.isNotEmpty()) {
            val normalizedKey = "sender:$normalized"
            if (normalizedKey != lowerKey && triageDao.getByThreadKey(normalizedKey)?.isMuted == true) {
                return@runCatching true
            }
        }
        false
    }.getOrDefault(false)
}

internal fun isThreadOrSenderMuted(
    threadTriageStateDaoProvider: (() -> ThreadTriageStateDao?)?,
    threadId: Long?,
    senderAddress: String?,
    isUserUnlocked: () -> Boolean = { true },
): Boolean =
    runBlocking(Dispatchers.IO) {
        isThreadOrSenderMutedSuspend(
            threadTriageStateDaoProvider = threadTriageStateDaoProvider,
            threadId = threadId,
            senderAddress = senderAddress,
            isUserUnlocked = isUserUnlocked,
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
    val passbookDao = passbookDaoProvider?.let { provider -> runCatching { provider.invoke() }.getOrNull() }
    val triageDao = threadTriageStateDaoProvider?.let { provider -> runCatching { provider.invoke() }.getOrNull() }
    if (passbookDao == null && triageDao == null) return

    val resolvedThreadKey =
        when {
            threadId != null && threadId > 0L -> "thread:$threadId"
            sender.isNotBlank() -> "sender:${SenderAddressNormalizer().normalize(sender)}"
            else -> null
        }

    runCatching {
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

@Suppress("LongParameterList")
internal fun routeUnknownSenderMessageToQuarantine(
    passbookDaoProvider: (() -> PassbookDao?)?,
    threadTriageStateDaoProvider: (() -> ThreadTriageStateDao?)?,
    smsId: String,
    sender: String,
    previewBody: String,
    threadId: Long?,
    receivedAtEpochMs: Long,
    category: SmsCategory,
) {
    runBlocking(Dispatchers.IO) {
        routeUnknownSenderMessageToQuarantineSuspend(
            passbookDaoProvider = passbookDaoProvider,
            threadTriageStateDaoProvider = threadTriageStateDaoProvider,
            smsId = smsId,
            sender = sender,
            previewBody = previewBody,
            threadId = threadId,
            receivedAtEpochMs = receivedAtEpochMs,
            category = category,
        )
    }
}

private const val QUARANTINE_PREVIEW_MAX_CHARS = 240

private fun resolveContactSafely(
    context: Context,
    contactsResolver: ContactsResolver,
    address: String,
): ContactSummary? {
    val trimmed = address.trim()
    if (trimmed.isEmpty()) return null
    val userManager = context.getSystemService(UserManager::class.java)
    if (userManager != null && !userManager.isUserUnlocked) return null
    return runCatching {
        contactsResolver.lookupByPhoneNumber(trimmed)
    }.getOrNull()
}

private fun resolveContactDisplayNameSafely(
    context: Context,
    contactsResolver: ContactsResolver,
    address: String,
): String? = resolveContactSafely(context, contactsResolver, address)?.displayName?.takeIf { it.isNotBlank() }

internal suspend fun shouldQuarantineUnknownSenderSuspend(
    context: Context?,
    preferenceReader: TelephonyMetadataPreferenceReader,
    contactsResolver: ContactsResolver,
    senderAddress: String?,
    trustedSenderDaoProvider: (() -> TrustedSenderDao?)? = null,
): Boolean {
    if (!preferenceReader.isQuarantineUnknownSendersEnabledSuspend()) return false
    if (context != null) {
        val userManager = context.getSystemService(UserManager::class.java)
        if (userManager != null && !userManager.isUserUnlocked) return false
    }
    if (!contactsResolver.hasReadContactsPermission()) return false
    val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(senderAddress)
    if (normalizedSender.isNotEmpty() && trustedSenderDaoProvider != null) {
        val isTrusted =
            runCatching {
                val dao = trustedSenderDaoProvider.invoke() ?: return@runCatching false
                dao.existsByNormalizedAddress(normalizedSender)
            }.getOrDefault(false)
        if (isTrusted) return false
    }
    val isSaved =
        runCatching {
            contactsResolver.isSavedContact(senderAddress.orEmpty())
        }.getOrDefault(true)
    return !isSaved
}

internal fun shouldQuarantineUnknownSender(
    context: Context?,
    preferenceReader: TelephonyMetadataPreferenceReader,
    contactsResolver: ContactsResolver,
    senderAddress: String?,
    trustedSenderDaoProvider: (() -> TrustedSenderDao?)? = null,
): Boolean =
    runBlocking(Dispatchers.IO) {
        shouldQuarantineUnknownSenderSuspend(
            context = context,
            preferenceReader = preferenceReader,
            contactsResolver = contactsResolver,
            senderAddress = senderAddress,
            trustedSenderDaoProvider = trustedSenderDaoProvider,
        )
    }
