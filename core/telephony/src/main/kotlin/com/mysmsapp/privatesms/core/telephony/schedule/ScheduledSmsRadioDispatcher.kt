package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.app.PendingIntentCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.database.ScheduledMessageAttachmentEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
import com.mysmsapp.privatesms.core.database.ScheduledMessageVaultMatcher
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.model.PendingIntentRequestCodes
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.OutboundSimResolution
import com.mysmsapp.privatesms.core.telephony.OutboundSimResolver
import com.mysmsapp.privatesms.core.telephony.R
import com.mysmsapp.privatesms.core.telephony.SmsManagerResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.manifest.SmsDeliveryStatusReceiver
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.ArrayList
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

data class SmsSegmentSlice(
    val partIndex: Int,
    val totalParts: Int,
    val charStartOffset: Int,
    val charEndOffset: Int,
    val text: String,
)

/**
 * Splits SMS bodies into deterministic contiguous segments for GSM-7 (160 / 153) and UCS-2 Unicode
 * such as Hindi Devanagari (70 / 67 UTF-16 code units), consulting [SmsManager.divideMessage]
 * when available and falling back deterministically in headless JVM/Robolectric runtimes.
 */
object SmsSegmentSplitter {
    private const val GSM7_SINGLE_LIMIT = 160
    private const val GSM7_MULTIPART_LIMIT = 153
    private const val UCS2_SINGLE_LIMIT = 70
    private const val UCS2_MULTIPART_LIMIT = 67

    fun isUnicodeUcs2(text: String): Boolean = SmsSegmentCounter.requiresUcs2(text)

    fun split(
        bodyText: String,
        smsManager: SmsManager? = null,
    ): List<SmsSegmentSlice> {
        if (bodyText.isEmpty()) {
            return listOf(
                SmsSegmentSlice(
                    partIndex = 0,
                    totalParts = 1,
                    charStartOffset = 0,
                    charEndOffset = 0,
                    text = "",
                ),
            )
        }

        val unicode = isUnicodeUcs2(bodyText)
        val singleLimit = if (unicode) UCS2_SINGLE_LIMIT else GSM7_SINGLE_LIMIT
        val multiLimit = if (unicode) UCS2_MULTIPART_LIMIT else GSM7_MULTIPART_LIMIT
        val totalUnits = if (unicode) bodyText.length else SmsSegmentCounter.gsm7SeptetCount(bodyText)

        val platformParts =
            runCatching {
                smsManager?.divideMessage(bodyText)?.toList()
            }.getOrNull()

        // Use SmsManager's division if it split a multi-segment message into contiguous substrings
        // that reconstruct bodyText; otherwise use deterministic standard GSM-7 / UCS-2 boundaries.
        val rawSegments =
            if (platformParts != null && isValidPlatformDivision(platformParts, bodyText, totalUnits, singleLimit)) {
                platformParts
            } else {
                deterministicChunk(
                    text = bodyText,
                    unicode = unicode,
                    totalUnits = totalUnits,
                    singleLimit = singleLimit,
                    multiLimit = multiLimit,
                )
            }

        val total = rawSegments.size
        var cursor = 0
        return rawSegments.mapIndexed { index, part ->
            val start = cursor
            val end = start + part.length
            cursor = end
            SmsSegmentSlice(
                partIndex = index,
                totalParts = total,
                charStartOffset = start,
                charEndOffset = end,
                text = part,
            )
        }
    }

    private fun isValidPlatformDivision(
        platformParts: List<String>,
        bodyText: String,
        totalUnits: Int,
        singleLimit: Int,
    ): Boolean {
        if (platformParts.isEmpty()) return false
        val fitsSingleOrSplit = totalUnits <= singleLimit || platformParts.size > 1
        return fitsSingleOrSplit && platformParts.joinToString(separator = "") == bodyText
    }

    private fun deterministicChunk(
        text: String,
        unicode: Boolean,
        totalUnits: Int,
        singleLimit: Int,
        multiLimit: Int,
    ): List<String> {
        if (totalUnits <= singleLimit) {
            return listOf(text)
        }
        return if (unicode) {
            chunkUcs2(text, multiLimit)
        } else {
            chunkGsm7(text, multiLimit)
        }
    }

    private fun chunkUcs2(
        text: String,
        multiLimit: Int,
    ): List<String> {
        val chunks = mutableListOf<String>()
        var index = 0
        while (index < text.length) {
            var nextEnd = (index + multiLimit).coerceAtMost(text.length)
            // Never split a UTF-16 surrogate pair across SMS segments
            if (nextEnd < text.length &&
                text[nextEnd - 1].isHighSurrogate() &&
                text[nextEnd].isLowSurrogate()
            ) {
                nextEnd -= 1
            }
            chunks += text.substring(index, nextEnd)
            index = nextEnd
        }
        return chunks
    }

    private fun chunkGsm7(
        text: String,
        multiLimit: Int,
    ): List<String> {
        val chunks = mutableListOf<String>()
        var index = 0
        while (index < text.length) {
            var septets = 0
            var nextEnd = index
            while (nextEnd < text.length) {
                val weight = SmsSegmentCounter.gsm7SeptetWeight(text[nextEnd])
                if (septets + weight > multiLimit && nextEnd > index) {
                    break
                }
                septets += weight
                nextEnd += 1
            }
            chunks += text.substring(index, nextEnd)
            index = nextEnd
        }
        return chunks
    }
}

interface SmsRadioTransport {
    fun sendSinglePart(
        subId: Int?,
        recipientAddress: String,
        text: String,
        sentIntent: PendingIntent,
    )

    fun sendSinglePart(
        subId: Int?,
        recipientAddress: String,
        text: String,
        sentIntent: PendingIntent,
        deliveryIntent: PendingIntent?,
    ) {
        sendSinglePart(
            subId = subId,
            recipientAddress = recipientAddress,
            text = text,
            sentIntent = sentIntent,
        )
    }

    fun sendMultipart(
        subId: Int?,
        recipientAddress: String,
        parts: List<String>,
        sentIntents: List<PendingIntent>,
    )

    fun sendMultipart(
        subId: Int?,
        recipientAddress: String,
        parts: List<String>,
        sentIntents: List<PendingIntent>,
        deliveryIntents: List<PendingIntent?>?,
    ) {
        sendMultipart(
            subId = subId,
            recipientAddress = recipientAddress,
            parts = parts,
            sentIntents = sentIntents,
        )
    }
}

@Singleton
class AndroidSmsRadioTransport
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : SmsRadioTransport {
        override fun sendSinglePart(
            subId: Int?,
            recipientAddress: String,
            text: String,
            sentIntent: PendingIntent,
        ) {
            sendSinglePart(
                subId = subId,
                recipientAddress = recipientAddress,
                text = text,
                sentIntent = sentIntent,
                deliveryIntent = null,
            )
        }

        override fun sendSinglePart(
            subId: Int?,
            recipientAddress: String,
            text: String,
            sentIntent: PendingIntent,
            deliveryIntent: PendingIntent?,
        ) {
            ensureSendSmsPermission()
            val manager =
                SmsManagerResolver.resolve(
                    context = context,
                    subId = subId,
                    policy = SmsManagerResolver.SubscriptionPolicy.RAW_NULLABLE,
                )
            manager.sendTextMessage(recipientAddress, null, text, sentIntent, deliveryIntent)
        }

        override fun sendMultipart(
            subId: Int?,
            recipientAddress: String,
            parts: List<String>,
            sentIntents: List<PendingIntent>,
        ) {
            sendMultipart(
                subId = subId,
                recipientAddress = recipientAddress,
                parts = parts,
                sentIntents = sentIntents,
                deliveryIntents = null,
            )
        }

        override fun sendMultipart(
            subId: Int?,
            recipientAddress: String,
            parts: List<String>,
            sentIntents: List<PendingIntent>,
            deliveryIntents: List<PendingIntent?>?,
        ) {
            ensureSendSmsPermission()
            val manager =
                SmsManagerResolver.resolve(
                    context = context,
                    subId = subId,
                    policy = SmsManagerResolver.SubscriptionPolicy.RAW_NULLABLE,
                )
            manager.sendMultipartTextMessage(
                recipientAddress,
                null,
                ArrayList(parts),
                ArrayList(sentIntents),
                deliveryIntents?.let { ArrayList(it) },
            )
        }

        private fun ensureSendSmsPermission() {
            val granted =
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.SEND_SMS,
                ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                throw SecurityException("SEND_SMS permission is required to dispatch scheduled SMS")
            }
        }
    }

@Module
@InstallIn(SingletonComponent::class)
abstract class SmsRadioTransportModule {
    @Binds
    @Singleton
    abstract fun bindSmsRadioTransport(impl: AndroidSmsRadioTransport): SmsRadioTransport
}

object SmsSegmentSentIntentFactory {
    const val ACTION_SMS_SEGMENT_SENT =
        "com.mysmsapp.privatesms.action.SMS_SEGMENT_SENT"
    const val EXTRA_SCHEDULE_UUID = "extra_schedule_uuid"
    const val EXTRA_PART_INDEX = "extra_part_index"

    fun createSentPendingIntent(
        context: Context,
        scheduleUuid: String,
        partIndex: Int,
    ): PendingIntent {
        val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
        val requestCode = PendingIntentRequestCodes.forSmsSegment(canonicalUuid, partIndex)
        val intent = createExplicitIntent(context, canonicalUuid, partIndex)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun createExplicitIntent(
        context: Context,
        scheduleUuid: String,
        partIndex: Int,
    ): Intent {
        val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
        return Intent(context, SmsSegmentSentReceiver::class.java).apply {
            action = ACTION_SMS_SEGMENT_SENT
            data = "privatesms://sms-segment/$canonicalUuid/$partIndex".toUri()
            putExtra(EXTRA_SCHEDULE_UUID, canonicalUuid)
            putExtra(EXTRA_PART_INDEX, partIndex)
        }
    }
}

/**
 * Per-segment scheduled SMS radio ledger coordinator.
 *
 * Idempotency invariants (`SPEC.md` Section 4.8 & Requirements 7–8):
 * 1. Writes `SENDING` + `DISPATCHED_TO_RADIO` to SQLCipher disk **before** calling [SmsRadioTransport].
 * 2. Assigns deterministic [PendingIntent] request codes per `(schedule_uuid, part_index)` so radio
 *    callbacks update segment states to `SENT` or `FAILED` even after background process death.
 * 3. On user retry (`retryFailedParts`), dispatches **strictly** `FAILED` segments and never
 *    re-transmits `SENT` or in-flight `DISPATCHED_TO_RADIO` segments.
 */
@Singleton
@Suppress("LongParameterList", "LargeClass", "TooManyFunctions")
class ScheduledSmsRadioDispatcher(
    private val context: Context,
    private val ledgerDaoProvider: Provider<ScheduledMessageLedgerDao>,
    private val directBootIndexStore: DirectBootTriggerIndexStore,
    private val notificationHelper: ScheduleNotificationHelper,
    private val exactAlarmCapability: ExactAlarmCapability,
    private val smsRadioTransport: SmsRadioTransport,
    private val providerStore: TelephonySmsProviderStore,
    private val smsRoleController: SmsRoleController,
    private val coordinatorProvider: Provider<DirectBootScheduleCoordinator>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val preferenceReader: TelephonyMetadataPreferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val mmsTransportCoordinatorProvider: Provider<MmsTransportCoordinator>? = null,
    private val scheduledMmsAttachmentStore: ScheduledMmsAttachmentStore? = null,
    private val mmsProviderPersistenceAdapterProvider: Provider<MmsProviderPersistenceAdapter>? = null,
    private val vaultTrashDaoProvider: Provider<VaultTrashDao>? = null,
    private val outgoingSendModeCoordinator: OutgoingSendModeCoordinator? = null,
    private val vaultMembershipResolverProvider: Provider<VaultMembershipResolver>? = null,
    private val vaultAuthSessionManager: VaultAuthSessionManager? = null,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        ledgerDaoProvider: Provider<ScheduledMessageLedgerDao>,
        directBootIndexStore: DirectBootTriggerIndexStore,
        notificationHelper: ScheduleNotificationHelper,
        exactAlarmCapability: ExactAlarmCapability,
        smsRadioTransport: SmsRadioTransport,
        providerStore: TelephonySmsProviderStore,
        smsRoleController: SmsRoleController,
        coordinatorProvider: Provider<DirectBootScheduleCoordinator>,
        preferenceReader: TelephonyMetadataPreferenceReader,
        activeSimProvider: ActiveSimProvider,
        mmsTransportCoordinatorProvider: Provider<MmsTransportCoordinator>,
        scheduledMmsAttachmentStore: ScheduledMmsAttachmentStore,
        mmsProviderPersistenceAdapterProvider: Provider<MmsProviderPersistenceAdapter>,
        vaultTrashDaoProvider: Provider<VaultTrashDao>,
        outgoingSendModeCoordinator: OutgoingSendModeCoordinator,
        vaultMembershipResolverProvider: Provider<VaultMembershipResolver>,
        vaultAuthSessionManager: VaultAuthSessionManager,
    ) : this(
        context = context,
        ledgerDaoProvider = ledgerDaoProvider,
        directBootIndexStore = directBootIndexStore,
        notificationHelper = notificationHelper,
        exactAlarmCapability = exactAlarmCapability,
        smsRadioTransport = smsRadioTransport,
        providerStore = providerStore,
        smsRoleController = smsRoleController,
        coordinatorProvider = coordinatorProvider,
        ioDispatcher = Dispatchers.IO,
        preferenceReader = preferenceReader,
        activeSimProvider = activeSimProvider,
        mmsTransportCoordinatorProvider = mmsTransportCoordinatorProvider,
        scheduledMmsAttachmentStore = scheduledMmsAttachmentStore,
        mmsProviderPersistenceAdapterProvider = mmsProviderPersistenceAdapterProvider,
        vaultTrashDaoProvider = vaultTrashDaoProvider,
        outgoingSendModeCoordinator = outgoingSendModeCoordinator,
        vaultMembershipResolverProvider = vaultMembershipResolverProvider,
        vaultAuthSessionManager = vaultAuthSessionManager,
    )

    private class RefCountedMutex {
        val mutex = Mutex()
        var refCount = 0
    }

    private val dispatchLocks = HashMap<String, RefCountedMutex>()
    private val pendingCancelSuppressionUuids: MutableSet<String> =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

    private suspend fun <T> withMessageDispatchLock(
        canonicalUuid: String,
        block: suspend () -> T,
    ): T {
        val entry =
            synchronized(dispatchLocks) {
                dispatchLocks.getOrPut(canonicalUuid) { RefCountedMutex() }.also { it.refCount++ }
            }
        return try {
            entry.mutex.withLock {
                block()
            }
        } finally {
            synchronized(dispatchLocks) {
                entry.refCount--
                if (entry.refCount <= 0) {
                    dispatchLocks.remove(canonicalUuid, entry)
                }
            }
        }
    }

    private data class ScheduleRecurrenceContext(
        val canonicalUuid: String,
        val dao: ScheduledMessageLedgerDao,
        val existingBundle: ScheduledMessageWithParts?,
        val exactGranted: Boolean,
        val recurrenceRule: String?,
        val recurrenceEndEpochMillis: Long?,
        val recurrenceMaxOccurrences: Int?,
        val recurrenceCompletedCount: Int?,
    ) {
        val existing: ScheduledMessageEntity?
            get() = existingBundle?.message
    }

    private suspend fun resolveScheduleRecurrenceContext(
        scheduleUuid: String,
        scheduledForEpochMillis: Long,
        recurrenceRule: String?,
        recurrenceEndEpochMillis: Long?,
        recurrenceMaxOccurrences: Int?,
    ): ScheduleRecurrenceContext {
        val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
        val normalizedRecurrenceRule = ReminderRecurrenceCalculator.normalizeSupportedRule(recurrenceRule)
        val resolvedEndEpochMillis =
            if (normalizedRecurrenceRule != null) {
                recurrenceEndEpochMillis?.takeIf { it > 0L && it > scheduledForEpochMillis }
            } else {
                null
            }
        val resolvedMaxOccurrences =
            if (normalizedRecurrenceRule != null) recurrenceMaxOccurrences?.takeIf { it > 0 } else null
        val exactGranted = exactAlarmCapability.canScheduleExactAlarms()
        val dao = ledgerDaoProvider.get()
        val existingBundle = dao.getWithParts(canonicalUuid)
        val resolvedCompletedCount =
            if (normalizedRecurrenceRule != null) existingBundle?.message?.recurrenceCompletedCount ?: 0 else null
        return ScheduleRecurrenceContext(
            canonicalUuid = canonicalUuid,
            dao = dao,
            existingBundle = existingBundle,
            exactGranted = exactGranted,
            recurrenceRule = normalizedRecurrenceRule,
            recurrenceEndEpochMillis = resolvedEndEpochMillis,
            recurrenceMaxOccurrences = resolvedMaxOccurrences,
            recurrenceCompletedCount = resolvedCompletedCount,
        )
    }

    @Suppress("LongParameterList", "LongMethod")
    suspend fun scheduleMessage(
        scheduleUuid: String = UUID.randomUUID().toString(),
        conversationId: Long,
        recipientAddress: String,
        recipientDisplayName: String,
        bodyText: String,
        subId: Int? = null,
        simLabel: String? = null,
        scheduledForEpochMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
        recurrenceRule: String? = null,
        recurrenceEndEpochMillis: Long? = null,
        recurrenceMaxOccurrences: Int? = null,
        askBeforeSending: Boolean = false,
    ): ScheduledMessageWithParts =
        withContext(ioDispatcher) {
            val recurrenceContext =
                resolveScheduleRecurrenceContext(
                    scheduleUuid = scheduleUuid,
                    scheduledForEpochMillis = scheduledForEpochMillis,
                    recurrenceRule = recurrenceRule,
                    recurrenceEndEpochMillis = recurrenceEndEpochMillis,
                    recurrenceMaxOccurrences = recurrenceMaxOccurrences,
                )
            val canonicalUuid = recurrenceContext.canonicalUuid
            val dao = recurrenceContext.dao
            val existingBundle = recurrenceContext.existingBundle
            val existing = recurrenceContext.existing
            val hasImmutable = hasImmutableParts(existingBundle?.orderedParts.orEmpty())
            val effectiveBodyText =
                if (!hasImmutable && preferenceReader.isSmsSimpleCharactersEnabledSuspend()) {
                    SmsSimpleCharacterTransliterator.transliterate(bodyText)
                } else {
                    bodyText
                }
            val existingSentPartsByIndex =
                existingBundle
                    ?.orderedParts
                    ?.filter { it.state == ScheduledMessagePartState.SENT.name }
                    ?.associateBy { it.partIndex }
                    .orEmpty()

            val parts =
                buildScheduledParts(
                    canonicalUuid = canonicalUuid,
                    bodyText = effectiveBodyText,
                    existingSentPartsByIndex = existingSentPartsByIndex,
                    nowEpochMillis = nowEpochMillis,
                )
            val hasQueuedParts = parts.any { it.state == ScheduledMessagePartState.QUEUED.name }
            val messageState =
                if (hasQueuedParts) ScheduledMessageState.SCHEDULED.name else ScheduledMessageState.SENT.name
            val message =
                ScheduledMessageEntity(
                    scheduleUuid = canonicalUuid,
                    conversationId = conversationId,
                    recipientAddress = recipientAddress,
                    recipientDisplayName = recipientDisplayName,
                    bodyText = effectiveBodyText,
                    subId = subId,
                    simLabel = simLabel,
                    scheduledForEpochMillis = scheduledForEpochMillis,
                    exactAlarmGranted = recurrenceContext.exactGranted,
                    state = messageState,
                    attemptCount = if (existingSentPartsByIndex.isNotEmpty()) existing?.attemptCount ?: 0 else 0,
                    providerMessageUri = existing?.providerMessageUri,
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                    recurrenceRule = recurrenceContext.recurrenceRule,
                    recurrenceEndEpochMillis = recurrenceContext.recurrenceEndEpochMillis,
                    recurrenceMaxOccurrences = recurrenceContext.recurrenceMaxOccurrences,
                    recurrenceCompletedCount = recurrenceContext.recurrenceCompletedCount,
                    askBeforeSending = askBeforeSending,
                )
            dao.replaceScheduledMessageWithParts(message, parts)
            syncVaultAwareDirectBootTrigger(
                dao = dao,
                message = message,
                hasQueuedParts = hasQueuedParts,
                nowEpochMillis = nowEpochMillis,
            )
            ScheduledMessageWithParts(message = message, parts = parts)
        }

    /**
     * Stages encrypted copies of any selected [attachments] in app-private files storage, persists
     * a scheduled MMS record (supporting single-recipient MMS, MMS subjects, and Group MMS
     * recipient lists), and arms the Direct Boot trigger.
     */
    @Suppress("LongParameterList", "LongMethod")
    suspend fun scheduleMmsMessage(
        scheduleUuid: String = UUID.randomUUID().toString(),
        conversationId: Long,
        recipientAddresses: List<String>,
        recipientDisplayName: String,
        bodyText: String,
        mmsSubject: String? = null,
        attachments: List<DraftMmsAttachment> = emptyList(),
        attachmentUriLoader: MmsAttachmentUriLoader? = null,
        subId: Int? = null,
        simLabel: String? = null,
        scheduledForEpochMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
        recurrenceRule: String? = null,
        recurrenceEndEpochMillis: Long? = null,
        recurrenceMaxOccurrences: Int? = null,
        sourceStagedAttachments: List<ScheduledMessageAttachmentEntity> = emptyList(),
        askBeforeSending: Boolean = false,
    ): ScheduledMessageWithParts =
        withContext(ioDispatcher) {
            val cleanedRecipients = recipientAddresses.map { it.trim() }.filter { it.isNotEmpty() }
            require(cleanedRecipients.isNotEmpty()) { "At least one recipient is required to schedule MMS." }
            val recurrenceContext =
                resolveScheduleRecurrenceContext(
                    scheduleUuid = scheduleUuid,
                    scheduledForEpochMillis = scheduledForEpochMillis,
                    recurrenceRule = recurrenceRule,
                    recurrenceEndEpochMillis = recurrenceEndEpochMillis,
                    recurrenceMaxOccurrences = recurrenceMaxOccurrences,
                )
            val canonicalUuid = recurrenceContext.canonicalUuid
            val normalizedSubject = mmsSubject?.trim()?.takeIf { it.isNotEmpty() }
            val dao = recurrenceContext.dao
            val existingBundle = recurrenceContext.existingBundle
            val existing = recurrenceContext.existing

            val stagedAttachments =
                resolveStagedMmsAttachments(
                    canonicalUuid = canonicalUuid,
                    attachments = attachments,
                    attachmentUriLoader = attachmentUriLoader,
                    sourceStagedAttachments = sourceStagedAttachments,
                    nowEpochMillis = nowEpochMillis,
                )
            ensureNonEmptyMmsPayload(
                bodyText = bodyText,
                normalizedSubject = normalizedSubject,
                stagedAttachments = stagedAttachments,
                sourceStagedAttachments = sourceStagedAttachments,
            )

            val part =
                ScheduledMessagePartEntity(
                    scheduleUuid = canonicalUuid,
                    partIndex = 0,
                    totalParts = 1,
                    charStartOffset = 0,
                    charEndOffset = bodyText.length,
                    state = ScheduledMessagePartState.QUEUED.name,
                    requestCode = PendingIntentRequestCodes.forSmsSegment(canonicalUuid, 0),
                    attemptCount = 0,
                    createdAtEpochMillis = nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                )
            val message =
                ScheduledMessageEntity(
                    scheduleUuid = canonicalUuid,
                    conversationId = conversationId,
                    recipientAddress = cleanedRecipients.first(),
                    recipientDisplayName = recipientDisplayName.ifBlank { cleanedRecipients.joinToString(", ") },
                    bodyText = bodyText,
                    subId = subId,
                    simLabel = simLabel,
                    scheduledForEpochMillis = scheduledForEpochMillis,
                    exactAlarmGranted = recurrenceContext.exactGranted,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    providerMessageUri = null,
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                    recurrenceRule = recurrenceContext.recurrenceRule,
                    recurrenceEndEpochMillis = recurrenceContext.recurrenceEndEpochMillis,
                    recurrenceMaxOccurrences = recurrenceContext.recurrenceMaxOccurrences,
                    recurrenceCompletedCount = recurrenceContext.recurrenceCompletedCount,
                    isMms = true,
                    mmsSubject = normalizedSubject,
                    groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(cleanedRecipients),
                    attachmentCount = stagedAttachments.size,
                    mmsTransferId = null,
                    providerMmsId = null,
                    askBeforeSending = askBeforeSending,
                )
            try {
                dao.replaceScheduledMessageWithPartsAndAttachments(message, listOf(part), stagedAttachments)
            } catch (ce: CancellationException) {
                scheduledMmsAttachmentStore?.deleteStagedAttachments(stagedAttachments)
                throw ce
            } catch (t: Throwable) {
                scheduledMmsAttachmentStore?.deleteStagedAttachments(stagedAttachments)
                throw t
            }
            if (!existingBundle?.attachments.isNullOrEmpty()) {
                scheduledMmsAttachmentStore?.deleteStagedAttachments(existingBundle.attachments)
            }
            syncVaultAwareDirectBootTrigger(
                dao = dao,
                message = message,
                hasQueuedParts = true,
                nowEpochMillis = nowEpochMillis,
            )
            ScheduledMessageWithParts(message = message, parts = listOf(part), attachments = stagedAttachments)
        }

    private fun resolveStagedMmsAttachments(
        canonicalUuid: String,
        attachments: List<DraftMmsAttachment>,
        attachmentUriLoader: MmsAttachmentUriLoader?,
        sourceStagedAttachments: List<ScheduledMessageAttachmentEntity>,
        nowEpochMillis: Long,
    ): List<ScheduledMessageAttachmentEntity> =
        when {
            attachments.isNotEmpty() -> {
                val store =
                    scheduledMmsAttachmentStore
                        ?: throw ScheduledMmsAttachmentStagingException(
                            "Attachment storage is not available right now.",
                        )
                store.stageAttachmentsStrict(
                    scheduleUuid = canonicalUuid,
                    attachments = attachments,
                    attachmentUriLoader = attachmentUriLoader,
                    nowEpochMillis = nowEpochMillis,
                )
            }
            sourceStagedAttachments.isNotEmpty() -> {
                try {
                    scheduledMmsAttachmentStore
                        ?.reencryptForNextOccurrence(
                            nextScheduleUuid = canonicalUuid,
                            existingAttachments = sourceStagedAttachments,
                            nowEpochMillis = nowEpochMillis,
                        ).orEmpty()
                } catch (_: ScheduledMmsAttachmentStagingException) {
                    emptyList()
                }
            }
            else -> emptyList()
        }

    private fun ensureNonEmptyMmsPayload(
        bodyText: String,
        normalizedSubject: String?,
        stagedAttachments: List<ScheduledMessageAttachmentEntity>,
        sourceStagedAttachments: List<ScheduledMessageAttachmentEntity>,
    ) {
        if (bodyText.isNotBlank() || normalizedSubject != null || stagedAttachments.isNotEmpty()) {
            return
        }
        if (sourceStagedAttachments.isNotEmpty()) {
            throw ScheduledMmsAttachmentStagingException(
                "Scheduled MMS attachments could not be staged and no text or subject was provided.",
            )
        }
        throw IllegalArgumentException(
            "Scheduled MMS requires non-blank text, a subject, or at least one attachment.",
        )
    }

    private fun buildScheduledParts(
        canonicalUuid: String,
        bodyText: String,
        existingSentPartsByIndex: Map<Int, ScheduledMessagePartEntity>,
        nowEpochMillis: Long,
    ): List<ScheduledMessagePartEntity> {
        val slices = SmsSegmentSplitter.split(bodyText)
        val maxPartCount =
            maxOf(
                slices.size,
                (existingSentPartsByIndex.keys.maxOrNull()?.plus(1)) ?: 0,
            )
        val parts = mutableListOf<ScheduledMessagePartEntity>()
        for (slice in slices) {
            val sentPart = existingSentPartsByIndex[slice.partIndex]
            parts +=
                if (sentPart != null) {
                    sentPart.copy(
                        totalParts = maxPartCount,
                        charStartOffset = sentPart.charStartOffset.coerceAtMost(bodyText.length),
                        charEndOffset = sentPart.charEndOffset.coerceAtMost(bodyText.length),
                    )
                } else {
                    ScheduledMessagePartEntity(
                        scheduleUuid = canonicalUuid,
                        partIndex = slice.partIndex,
                        totalParts = maxPartCount,
                        charStartOffset = slice.charStartOffset,
                        charEndOffset = slice.charEndOffset,
                        state = ScheduledMessagePartState.QUEUED.name,
                        requestCode = PendingIntentRequestCodes.forSmsSegment(canonicalUuid, slice.partIndex),
                        attemptCount = 0,
                        createdAtEpochMillis = nowEpochMillis,
                        updatedAtEpochMillis = nowEpochMillis,
                    )
                }
        }
        // Retain any already-SENT trailing parts if the edited body has fewer slices than sent parts
        existingSentPartsByIndex.values
            .filter { it.partIndex >= slices.size }
            .sortedBy { it.partIndex }
            .forEach { sentPart ->
                parts +=
                    sentPart.copy(
                        totalParts = maxPartCount,
                        charStartOffset = sentPart.charStartOffset.coerceAtMost(bodyText.length),
                        charEndOffset = sentPart.charEndOffset.coerceAtMost(bodyText.length),
                    )
            }
        return parts
    }

    private suspend fun syncVaultAwareDirectBootTrigger(
        dao: ScheduledMessageLedgerDao,
        message: ScheduledMessageEntity,
        hasQueuedParts: Boolean,
        nowEpochMillis: Long,
    ) {
        when {
            isMessageVaulted(dao, message) ->
                suppressVaultedDispatchTriggerLocked(message.scheduleUuid, nowEpochMillis)
            message.state == ScheduledMessageState.PAUSED.name ->
                cancelDirectBootTrigger(message.scheduleUuid, nowEpochMillis)
            else ->
                syncDirectBootTrigger(
                    canonicalUuid = message.scheduleUuid,
                    scheduledForEpochMillis = message.scheduledForEpochMillis,
                    hasQueuedParts = hasQueuedParts,
                    nowEpochMillis = nowEpochMillis,
                )
        }
    }

    private suspend fun syncDirectBootTrigger(
        canonicalUuid: String,
        scheduledForEpochMillis: Long,
        hasQueuedParts: Boolean,
        nowEpochMillis: Long,
    ) {
        if (hasQueuedParts) {
            val armedCount =
                directBootIndexStore.upsertEntry(
                    entry =
                        DirectBootTriggerEntry(
                            scheduleUuid = canonicalUuid,
                            triggerEpochMillis = scheduledForEpochMillis,
                            itemType = DirectBootItemType.SCHEDULED_SMS,
                        ),
                    nowEpochMillis = nowEpochMillis,
                )
            coordinatorProvider.get().armScheduledSmsTrigger(
                scheduleUuid = canonicalUuid,
                triggerEpochMillis = scheduledForEpochMillis,
                nowEpochMillis = nowEpochMillis,
                armedDirectBootCount = armedCount,
            )
        } else {
            val armedCount =
                directBootIndexStore.removeEntry(
                    itemType = DirectBootItemType.SCHEDULED_SMS,
                    scheduleUuid = canonicalUuid,
                    nowEpochMillis = nowEpochMillis,
                )
            coordinatorProvider.get().updateArmedDirectBootCount(armedCount)
        }
    }

    private fun cancelDirectBootTrigger(
        canonicalUuid: String,
        nowEpochMillis: Long,
    ) {
        val armedCount =
            directBootIndexStore.removeEntry(
                itemType = DirectBootItemType.SCHEDULED_SMS,
                scheduleUuid = canonicalUuid,
                nowEpochMillis = nowEpochMillis,
            )
        coordinatorProvider.get().cancelScheduledSmsTrigger(
            scheduleUuid = canonicalUuid,
            armedDirectBootCount = armedCount,
        )
    }

    /**
     * Updates an existing scheduled SMS without creating a duplicate row and refreshes
     * [DirectBootTriggerIndexStore] and alarm/fallback triggers.
     *
     * Idempotency invariant: if any segment is already `SENT` or `DISPATCHED_TO_RADIO`
     * (e.g. a partially sent `NEEDS_ATTENTION` multipart SMS), existing `SENT` and in-flight
     * segments are strictly preserved and never re-queued; only `FAILED` segments are returned to
     * `QUEUED` and `bodyText` is kept intact so character slice offsets remain valid.
     */
    @Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
    suspend fun updateScheduledMessage(
        scheduleUuid: String,
        scheduledForEpochMillis: Long,
        bodyText: String? = null,
        subId: Int? = null,
        updateSubId: Boolean = false,
        simLabel: String? = null,
        nowEpochMillis: Long = System.currentTimeMillis(),
        recurrenceRule: String? = null,
        updateRecurrenceRule: Boolean = false,
        mmsSubject: String? = null,
        updateMmsSubject: Boolean = false,
        recurrenceEndEpochMillis: Long? = null,
        recurrenceMaxOccurrences: Int? = null,
        updateRecurrenceEndRules: Boolean = false,
        askBeforeSending: Boolean = false,
        updateAskBeforeSending: Boolean = false,
    ): ScheduledMessageWithParts? =
        withContext(ioDispatcher) {
            require(scheduledForEpochMillis > nowEpochMillis) {
                "Scheduled time must be in the future"
            }
            val canonicalUuid =
                runCatching {
                    UUID.fromString(scheduleUuid).toString().lowercase()
                }.getOrNull() ?: return@withContext null

            withMessageDispatchLock(canonicalUuid) {
                val dao = ledgerDaoProvider.get()
                val existing = dao.getWithParts(canonicalUuid) ?: return@withMessageDispatchLock null
                if (isVaultLockedForMutation() && isMessageVaulted(dao, existing.message)) {
                    suppressVaultedDispatchTriggerLocked(canonicalUuid, nowEpochMillis)
                    return@withMessageDispatchLock null
                }
                val existingState =
                    runCatching { ScheduledMessageState.valueOf(existing.message.state) }
                        .getOrDefault(ScheduledMessageState.SCHEDULED)
                if (existingState == ScheduledMessageState.SENT || existingState == ScheduledMessageState.SENDING) {
                    return@withMessageDispatchLock null
                }

                val exactGranted = exactAlarmCapability.canScheduleExactAlarms()
                val resolvedSubId = if (updateSubId) subId else existing.message.subId
                val resolvedSimLabel = if (updateSubId) simLabel else (simLabel ?: existing.message.simLabel)
                val resolvedRecurrenceRule =
                    if (updateRecurrenceRule) {
                        ReminderRecurrenceCalculator.normalizeSupportedRule(recurrenceRule)
                    } else {
                        existing.message.recurrenceRule
                    }
                val resolvedEndEpochMillis =
                    when {
                        resolvedRecurrenceRule == null -> null
                        updateRecurrenceEndRules -> recurrenceEndEpochMillis?.takeIf { it > 0L }
                        else -> existing.message.recurrenceEndEpochMillis
                    }
                val resolvedMaxOccurrences =
                    when {
                        resolvedRecurrenceRule == null -> null
                        updateRecurrenceEndRules -> recurrenceMaxOccurrences?.takeIf { it > 0 }
                        else -> existing.message.recurrenceMaxOccurrences
                    }
                val resolvedCompletedCount =
                    if (resolvedRecurrenceRule == null) {
                        null
                    } else {
                        existing.message.recurrenceCompletedCount ?: 0
                    }
                val targetState =
                    if (existingState == ScheduledMessageState.PAUSED) {
                        ScheduledMessageState.PAUSED.name
                    } else {
                        ScheduledMessageState.SCHEDULED.name
                    }
                val resolvedAskBeforeSending =
                    if (updateAskBeforeSending) {
                        askBeforeSending
                    } else {
                        existing.message.askBeforeSending
                    }
                val resolvedMmsSubject =
                    resolveUpdatedMmsSubject(
                        updateMmsSubject = updateMmsSubject,
                        mmsSubject = mmsSubject,
                        existingSubject = existing.message.mmsSubject,
                    )

                val hasImmutableParts = hasImmutableParts(existing.orderedParts)

                val updatedMessage: ScheduledMessageEntity
                val updatedParts: List<ScheduledMessagePartEntity>

                if (existing.message.isMms) {
                    val resolvedBody = bodyText ?: existing.message.bodyText
                    updatedMessage =
                        existing.message.copy(
                            bodyText = resolvedBody,
                            mmsSubject = resolvedMmsSubject,
                            subId = resolvedSubId,
                            simLabel = resolvedSimLabel,
                            scheduledForEpochMillis = scheduledForEpochMillis,
                            exactAlarmGranted = exactGranted,
                            state = targetState,
                            updatedAtEpochMillis = nowEpochMillis,
                            recurrenceRule = resolvedRecurrenceRule,
                            recurrenceEndEpochMillis = resolvedEndEpochMillis,
                            recurrenceMaxOccurrences = resolvedMaxOccurrences,
                            recurrenceCompletedCount = resolvedCompletedCount,
                            mmsTransferId = null,
                            providerMmsId = null,
                            askBeforeSending = resolvedAskBeforeSending,
                        )
                    updatedParts =
                        listOf(
                            ScheduledMessagePartEntity(
                                scheduleUuid = canonicalUuid,
                                partIndex = 0,
                                totalParts = 1,
                                charStartOffset = 0,
                                charEndOffset = resolvedBody.length,
                                state = ScheduledMessagePartState.QUEUED.name,
                                requestCode = PendingIntentRequestCodes.forSmsSegment(canonicalUuid, 0),
                                attemptCount = 0,
                                createdAtEpochMillis = nowEpochMillis,
                                updatedAtEpochMillis = nowEpochMillis,
                            ),
                        )
                    // Keep staged attachments intact on reschedule/edit
                    dao.replaceScheduledMessageWithParts(updatedMessage, updatedParts)
                } else if (hasImmutableParts) {
                    // Preserve bodyText and SENT / DISPATCHED_TO_RADIO parts; only re-queue FAILED parts.
                    updatedMessage =
                        existing.message.copy(
                            subId = resolvedSubId,
                            simLabel = resolvedSimLabel,
                            scheduledForEpochMillis = scheduledForEpochMillis,
                            exactAlarmGranted = exactGranted,
                            state = targetState,
                            updatedAtEpochMillis = nowEpochMillis,
                            recurrenceRule = resolvedRecurrenceRule,
                            recurrenceEndEpochMillis = resolvedEndEpochMillis,
                            recurrenceMaxOccurrences = resolvedMaxOccurrences,
                            recurrenceCompletedCount = resolvedCompletedCount,
                            askBeforeSending = resolvedAskBeforeSending,
                        )
                    updatedParts =
                        existing.orderedParts.map { part ->
                            if (part.state == ScheduledMessagePartState.FAILED.name) {
                                part.copy(
                                    state = ScheduledMessagePartState.QUEUED.name,
                                    completedAtEpochMillis = null,
                                    radioResultCode = null,
                                    failureReason = null,
                                    updatedAtEpochMillis = nowEpochMillis,
                                )
                            } else {
                                part
                            }
                        }
                    dao.insertScheduledMessageWithParts(updatedMessage, updatedParts)
                } else {
                    val rawBody = bodyText?.takeIf { it.isNotBlank() } ?: existing.message.bodyText
                    val resolvedBody =
                        if (preferenceReader.isSmsSimpleCharactersEnabledSuspend()) {
                            SmsSimpleCharacterTransliterator.transliterate(rawBody)
                        } else {
                            rawBody
                        }
                    val slices = SmsSegmentSplitter.split(resolvedBody)
                    updatedMessage =
                        existing.message.copy(
                            bodyText = resolvedBody,
                            subId = resolvedSubId,
                            simLabel = resolvedSimLabel,
                            scheduledForEpochMillis = scheduledForEpochMillis,
                            exactAlarmGranted = exactGranted,
                            state = targetState,
                            updatedAtEpochMillis = nowEpochMillis,
                            recurrenceRule = resolvedRecurrenceRule,
                            recurrenceEndEpochMillis = resolvedEndEpochMillis,
                            recurrenceMaxOccurrences = resolvedMaxOccurrences,
                            recurrenceCompletedCount = resolvedCompletedCount,
                            askBeforeSending = resolvedAskBeforeSending,
                        )
                    updatedParts =
                        slices.map { slice ->
                            ScheduledMessagePartEntity(
                                scheduleUuid = canonicalUuid,
                                partIndex = slice.partIndex,
                                totalParts = slice.totalParts,
                                charStartOffset = slice.charStartOffset,
                                charEndOffset = slice.charEndOffset,
                                state = ScheduledMessagePartState.QUEUED.name,
                                requestCode = PendingIntentRequestCodes.forSmsSegment(canonicalUuid, slice.partIndex),
                                attemptCount = 0,
                                createdAtEpochMillis = nowEpochMillis,
                                updatedAtEpochMillis = nowEpochMillis,
                            )
                        }
                    dao.replaceScheduledMessageWithParts(updatedMessage, updatedParts)
                }

                if (existingState == ScheduledMessageState.AWAITING_CONFIRMATION) {
                    notificationHelper.cancelScheduledSmsAlert(canonicalUuid)
                }
                syncVaultAwareDirectBootTrigger(
                    dao = dao,
                    message = updatedMessage,
                    hasQueuedParts = true,
                    nowEpochMillis = nowEpochMillis,
                )
                ScheduledMessageWithParts(
                    message = updatedMessage,
                    parts = updatedParts,
                    attachments = existing.attachments,
                )
            }
        }

    /**
     * Suspends a pending `SCHEDULED` message by transitioning it to [ScheduledMessageState.PAUSED]
     * and canceling its Direct Boot index entry and OS alarm/fallback triggers.
     */
    suspend fun pauseScheduledMessage(
        scheduleUuid: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): ScheduledMessageWithParts? =
        withContext(ioDispatcher) {
            val canonicalUuid =
                runCatching {
                    UUID.fromString(scheduleUuid).toString().lowercase()
                }.getOrNull() ?: return@withContext null

            withMessageDispatchLock(canonicalUuid) {
                val dao = ledgerDaoProvider.get()
                val existing = dao.getWithParts(canonicalUuid) ?: return@withMessageDispatchLock null
                if (isVaultLockedForMutation() && isMessageVaulted(dao, existing.message)) {
                    suppressVaultedDispatchTriggerLocked(canonicalUuid, nowEpochMillis)
                    return@withMessageDispatchLock null
                }
                val existingState =
                    runCatching { ScheduledMessageState.valueOf(existing.message.state) }
                        .getOrDefault(ScheduledMessageState.SCHEDULED)
                if (existingState != ScheduledMessageState.SCHEDULED && existingState != ScheduledMessageState.PAUSED) {
                    return@withMessageDispatchLock null
                }
                val pausedMessage =
                    existing.message.copy(
                        state = ScheduledMessageState.PAUSED.name,
                        updatedAtEpochMillis = nowEpochMillis,
                    )
                dao.upsertMessage(pausedMessage)
                cancelDirectBootTrigger(canonicalUuid, nowEpochMillis)
                existing.copy(message = pausedMessage)
            }
        }

    /**
     * Resumes a [ScheduledMessageState.PAUSED] message, recalculating the next strictly-future
     * trigger timestamp when the prior schedule time has elapsed and re-syncing its Direct Boot
     * trigger (without storing any PII). Returns `null` if the schedule is not paused or its
     * recurrence end condition has already been reached.
     */
    suspend fun resumeScheduledMessage(
        scheduleUuid: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): ScheduledMessageWithParts? =
        withContext(ioDispatcher) {
            val canonicalUuid =
                runCatching {
                    UUID.fromString(scheduleUuid).toString().lowercase()
                }.getOrNull() ?: return@withContext null

            withMessageDispatchLock(canonicalUuid) {
                val dao = ledgerDaoProvider.get()
                val existing = dao.getWithParts(canonicalUuid) ?: return@withMessageDispatchLock null
                if (isVaultLockedForMutation() && isMessageVaulted(dao, existing.message)) {
                    suppressVaultedDispatchTriggerLocked(canonicalUuid, nowEpochMillis)
                    return@withMessageDispatchLock null
                }
                if (existing.message.state != ScheduledMessageState.PAUSED.name) {
                    return@withMessageDispatchLock null
                }
                val nextTriggerEpochMillis =
                    computeResumeTriggerEpochMillis(existing.message, nowEpochMillis)
                        ?: return@withMessageDispatchLock null
                val exactGranted = exactAlarmCapability.canScheduleExactAlarms()
                val resumedMessage =
                    existing.message.copy(
                        scheduledForEpochMillis = nextTriggerEpochMillis,
                        exactAlarmGranted = exactGranted,
                        state = ScheduledMessageState.SCHEDULED.name,
                        updatedAtEpochMillis = nowEpochMillis,
                    )
                dao.upsertMessage(resumedMessage)
                syncVaultAwareDirectBootTrigger(
                    dao = dao,
                    message = resumedMessage,
                    hasQueuedParts = existing.orderedParts.any { it.state == ScheduledMessagePartState.QUEUED.name },
                    nowEpochMillis = nowEpochMillis,
                )
                existing.copy(message = resumedMessage)
            }
        }

    /**
     * Advances a recurring `SCHEDULED` or `PAUSED` SMS/MMS schedule to the following recurrence
     * cycle without sending the current occurrence or incrementing `recurrenceCompletedCount`.
     * Returns `null` if the schedule is not recurring, not pending, or the next cycle would
     * exceed `recurrenceEndEpochMillis`.
     */
    suspend fun skipNextRecurringOccurrence(
        scheduleUuid: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): ScheduledMessageWithParts? =
        withContext(ioDispatcher) {
            val canonicalUuid =
                runCatching {
                    UUID.fromString(scheduleUuid).toString().lowercase()
                }.getOrNull() ?: return@withContext null

            withMessageDispatchLock(canonicalUuid) {
                val dao = ledgerDaoProvider.get()
                val existing = dao.getWithParts(canonicalUuid) ?: return@withMessageDispatchLock null
                if (isVaultLockedForMutation() && isMessageVaulted(dao, existing.message)) {
                    suppressVaultedDispatchTriggerLocked(canonicalUuid, nowEpochMillis)
                    return@withMessageDispatchLock null
                }
                val existingState =
                    runCatching { ScheduledMessageState.valueOf(existing.message.state) }
                        .getOrDefault(ScheduledMessageState.SCHEDULED)
                val isSkippable =
                    existingState == ScheduledMessageState.SCHEDULED ||
                        existingState == ScheduledMessageState.PAUSED ||
                        existingState == ScheduledMessageState.AWAITING_CONFIRMATION
                if (!isSkippable) return@withMessageDispatchLock null
                val normalizedRule =
                    ReminderRecurrenceCalculator.normalizeSupportedRule(existing.message.recurrenceRule)
                        ?: return@withMessageDispatchLock null
                val nextEpochMillis =
                    ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                        baseEpochMillis = existing.message.scheduledForEpochMillis,
                        recurrenceRule = normalizedRule,
                        nowEpochMillis = maxOf(nowEpochMillis, existing.message.scheduledForEpochMillis),
                    ) ?: return@withMessageDispatchLock null
                val endEpochMillis = existing.message.recurrenceEndEpochMillis?.takeIf { it > 0L }
                if (endEpochMillis != null && nextEpochMillis > endEpochMillis) return@withMessageDispatchLock null
                val targetState =
                    if (existingState ==
                        ScheduledMessageState.PAUSED
                    ) {
                        ScheduledMessageState.PAUSED.name
                    } else {
                        ScheduledMessageState.SCHEDULED.name
                    }
                val skippedMessage =
                    existing.message.copy(
                        scheduledForEpochMillis = nextEpochMillis,
                        exactAlarmGranted = exactAlarmCapability.canScheduleExactAlarms(),
                        state = targetState,
                        updatedAtEpochMillis = nowEpochMillis,
                    )
                dao.upsertMessage(skippedMessage)
                if (existingState == ScheduledMessageState.AWAITING_CONFIRMATION) {
                    notificationHelper.cancelScheduledSmsAlert(canonicalUuid)
                }
                syncVaultAwareDirectBootTrigger(
                    dao = dao,
                    message = skippedMessage,
                    hasQueuedParts = existing.orderedParts.any { it.state == ScheduledMessagePartState.QUEUED.name },
                    nowEpochMillis = nowEpochMillis,
                )
                existing.copy(message = skippedMessage)
            }
        }

    private fun computeResumeTriggerEpochMillis(
        message: ScheduledMessageEntity,
        nowEpochMillis: Long,
    ): Long? {
        val normalizedRule = ReminderRecurrenceCalculator.normalizeSupportedRule(message.recurrenceRule)
        if (normalizedRule != null) {
            val maxOccurrences = message.recurrenceMaxOccurrences?.takeIf { it > 0 }
            val completedCount = message.recurrenceCompletedCount ?: 0
            if (maxOccurrences != null && completedCount >= maxOccurrences) {
                return null
            }
        }
        val candidateEpochMillis =
            when {
                message.scheduledForEpochMillis > nowEpochMillis -> message.scheduledForEpochMillis
                normalizedRule != null ->
                    ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                        baseEpochMillis = message.scheduledForEpochMillis,
                        recurrenceRule = normalizedRule,
                        nowEpochMillis = nowEpochMillis,
                    ) ?: return null
                else -> nowEpochMillis + RESUME_NON_RECURRING_LEAD_MILLIS
            }
        val endEpochMillis = message.recurrenceEndEpochMillis?.takeIf { it > 0L }
        if (normalizedRule != null && endEpochMillis != null && candidateEpochMillis > endEpochMillis) {
            return null
        }
        return candidateEpochMillis
    }

    /**
     * Dispatches a scheduled message that has become due. Only transitions from `SCHEDULED` with
     * `QUEUED` segments — never re-sends messages already in `SENDING`, `SENT`, or `NEEDS_ATTENTION`.
     * When [bypassConfirmation] is `false` and the row has `askBeforeSending == true`, holds the
     * row in [ScheduledMessageState.AWAITING_CONFIRMATION] and posts a confirmation notification
     * instead of calling `SmsManager`.
     * Gates strictly on [SmsRoleController.isSmsRoleHeld] before touching `Telephony.Sms` or radio.
     */
    @Suppress("LongMethod")
    suspend fun dispatchDueMessage(
        scheduleUuid: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
        bypassConfirmation: Boolean = false,
    ): Boolean =
        withContext(ioDispatcher) {
            val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
            withMessageDispatchLock(canonicalUuid) {
                dispatchDueMessageLocked(
                    canonicalUuid = canonicalUuid,
                    nowEpochMillis = nowEpochMillis,
                    bypassConfirmation = bypassConfirmation,
                )
            }
        }

    /**
     * Confirms and immediately dispatches a scheduled SMS/MMS currently in
     * [ScheduledMessageState.AWAITING_CONFIRMATION] (or [ScheduledMessageState.SCHEDULED]),
     * dismissing any active confirmation notification.
     */
    suspend fun confirmScheduledMessage(
        scheduleUuid: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean =
        dispatchDueMessage(
            scheduleUuid = scheduleUuid,
            nowEpochMillis = nowEpochMillis,
            bypassConfirmation = true,
        )

    /**
     * Snoozes a scheduled SMS/MMS currently in [ScheduledMessageState.AWAITING_CONFIRMATION] or
     * [ScheduledMessageState.SCHEDULED] by [snoozeDurationMillis] (default 15 minutes), resetting
     * its state to [ScheduledMessageState.SCHEDULED], re-arming its Direct Boot trigger, and
     * dismissing any active confirmation notification.
     */
    suspend fun snoozeScheduledMessage(
        scheduleUuid: String,
        snoozeDurationMillis: Long = NotificationActionContract.DEFAULT_SCHEDULED_SMS_SNOOZE_MILLIS,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): ScheduledMessageWithParts? =
        withContext(ioDispatcher) {
            val canonicalUuid =
                runCatching {
                    UUID.fromString(scheduleUuid).toString().lowercase()
                }.getOrNull() ?: return@withContext null

            withMessageDispatchLock(canonicalUuid) {
                val dao = ledgerDaoProvider.get()
                val existing = dao.getWithParts(canonicalUuid) ?: return@withMessageDispatchLock null
                if (isVaultLockedForMutation() && isMessageVaulted(dao, existing.message)) {
                    suppressVaultedDispatchTriggerLocked(canonicalUuid, nowEpochMillis)
                    return@withMessageDispatchLock null
                }
                val existingState =
                    runCatching { ScheduledMessageState.valueOf(existing.message.state) }
                        .getOrDefault(ScheduledMessageState.SCHEDULED)
                if (
                    existingState != ScheduledMessageState.AWAITING_CONFIRMATION &&
                    existingState != ScheduledMessageState.SCHEDULED
                ) {
                    return@withMessageDispatchLock null
                }
                val effectiveSnoozeMillis =
                    NotificationActionContract.resolveSnoozeDurationMillis(snoozeDurationMillis)
                val nextTriggerEpochMillis = nowEpochMillis + effectiveSnoozeMillis
                val exactGranted = exactAlarmCapability.canScheduleExactAlarms()
                val snoozedMessage =
                    existing.message.copy(
                        scheduledForEpochMillis = nextTriggerEpochMillis,
                        exactAlarmGranted = exactGranted,
                        state = ScheduledMessageState.SCHEDULED.name,
                        updatedAtEpochMillis = nowEpochMillis,
                    )
                dao.upsertMessage(snoozedMessage)
                notificationHelper.cancelScheduledSmsAlert(canonicalUuid)
                syncVaultAwareDirectBootTrigger(
                    dao = dao,
                    message = snoozedMessage,
                    hasQueuedParts = existing.orderedParts.any { it.state == ScheduledMessagePartState.QUEUED.name },
                    nowEpochMillis = nowEpochMillis,
                )
                existing.copy(message = snoozedMessage)
            }
        }

    private suspend fun shouldConvertScheduledSmsToMms(
        current: ScheduledMessageWithParts,
        effectiveSubId: Int?,
    ): Boolean {
        val coordinator = outgoingSendModeCoordinator ?: return false
        if (mmsTransportCoordinatorProvider == null) return false
        val parts = current.orderedParts
        val hasPriorDispatch =
            current.message.attemptCount > 0 ||
                parts.any { it.attemptCount > 0 || it.dispatchedAtEpochMillis != null }
        val hasEligibleStates =
            parts.isNotEmpty() &&
                (
                    parts.all { it.state == ScheduledMessagePartState.QUEUED.name } ||
                        parts.all { it.state == ScheduledMessagePartState.FAILED.name }
                )
        if (hasPriorDispatch || !hasEligibleStates) {
            return false
        }
        val resolvedSubId = effectiveSubId ?: SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
        return coordinator
            .evaluateLongSms(
                body = current.message.bodyText,
                subscriptionId = resolvedSubId,
            ).shouldConvertToMms
    }

    private fun resolveUpdatedMmsSubject(
        updateMmsSubject: Boolean,
        mmsSubject: String?,
        existingSubject: String?,
    ): String? =
        if (updateMmsSubject) {
            mmsSubject?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            existingSubject
        }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private suspend fun dispatchDueMessageLocked(
        canonicalUuid: String,
        nowEpochMillis: Long,
        bypassConfirmation: Boolean = false,
    ): Boolean {
        if (canonicalUuid in pendingCancelSuppressionUuids) {
            return false
        }
        val dao = ledgerDaoProvider.get()
        var current = dao.getWithParts(canonicalUuid) ?: return false
        val currentState = current.message.state
        val isEligibleState =
            currentState == ScheduledMessageState.SCHEDULED.name ||
                (bypassConfirmation && currentState == ScheduledMessageState.AWAITING_CONFIRMATION.name)
        if (!isEligibleState) {
            return false
        }

        var queuedParts =
            current.orderedParts.filter {
                it.state == ScheduledMessagePartState.QUEUED.name
            }
        if (queuedParts.isEmpty()) {
            return false
        }
        if (isMessageVaulted(dao, current.message)) {
            suppressVaultedDispatchTriggerLocked(canonicalUuid, nowEpochMillis)
            return false
        }
        if (!bypassConfirmation && current.message.askBeforeSending) {
            val updatedRows =
                dao.updateMessageStateAndAttempts(
                    scheduleUuid = canonicalUuid,
                    expectedState = ScheduledMessageState.SCHEDULED.name,
                    state = ScheduledMessageState.AWAITING_CONFIRMATION.name,
                    attemptCount = current.message.attemptCount,
                    updatedAtEpochMillis = nowEpochMillis,
                )
            if (updatedRows <= 0) {
                return false
            }
            val remainingCount =
                directBootIndexStore.removeEntry(
                    itemType = DirectBootItemType.SCHEDULED_SMS,
                    scheduleUuid = canonicalUuid,
                    nowEpochMillis = nowEpochMillis,
                )
            coordinatorProvider.get().updateArmedDirectBootCount(remainingCount)
            notificationHelper.postScheduledSmsConfirmationAlert(
                scheduleUuid = canonicalUuid,
                recipientDisplayName =
                    current.message.recipientDisplayName.ifBlank { current.message.recipientAddress },
                bodyPreview = current.message.bodyText,
                isVaultedConversation = false,
            )
            return true
        }
        if (currentState == ScheduledMessageState.AWAITING_CONFIRMATION.name) {
            notificationHelper.cancelScheduledSmsAlert(canonicalUuid)
        }
        if (current.message.isMms) {
            return dispatchDueMmsLocked(
                dao = dao,
                canonicalUuid = canonicalUuid,
                current = current,
                queuedParts = queuedParts,
                nowEpochMillis = nowEpochMillis,
            )
        }

        if (!smsRoleController.isSmsRoleHeld()) {
            failDueMessageBeforeDispatch(
                dao = dao,
                canonicalUuid = canonicalUuid,
                queuedParts = queuedParts,
                radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                failureReason = "Default SMS role required",
                nowEpochMillis = nowEpochMillis,
            )
            return false
        }

        val subIdResolution = OutboundSimResolver.resolve(current.message.subId, activeSimProvider)
        if (subIdResolution !is OutboundSimResolution.Active) {
            failDueMessageBeforeDispatch(
                dao = dao,
                canonicalUuid = canonicalUuid,
                queuedParts = queuedParts,
                radioResultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                failureReason = FAILURE_REASON_INACTIVE_SIM,
                nowEpochMillis = nowEpochMillis,
            )
            return false
        }
        val effectiveSubId = subIdResolution.subscriptionId
        if (shouldConvertScheduledSmsToMms(current = current, effectiveSubId = effectiveSubId)) {
            if (current.message.state == ScheduledMessageState.AWAITING_CONFIRMATION.name) {
                dao.updateMessageState(
                    scheduleUuid = canonicalUuid,
                    state = ScheduledMessageState.SCHEDULED.name,
                    updatedAtEpochMillis = nowEpochMillis,
                )
            }
            return dispatchConvertedSmsAsMmsLocked(
                dao = dao,
                canonicalUuid = canonicalUuid,
                effectiveSubId = effectiveSubId,
                nowEpochMillis = nowEpochMillis,
            )
        }

        val requestDeliveryReport = preferenceReader.isSmsDeliveryReportsEnabledSuspend()
        val rematerialized =
            rematerializeTransliteratedMessageIfNeeded(
                dao = dao,
                canonicalUuid = canonicalUuid,
                current = current,
                nowEpochMillis = nowEpochMillis,
            )
        if (rematerialized != null) {
            current = rematerialized
            queuedParts = rematerialized.orderedParts
        }
        val outboxUri =
            prepareDueOutboxRow(
                canonicalUuid = canonicalUuid,
                message = current.message.withEffectiveSubId(effectiveSubId),
                nowEpochMillis = nowEpochMillis,
                requestDeliveryReport = requestDeliveryReport,
            )

        // Persist SENDING + DISPATCHED_TO_RADIO on disk BEFORE invoking SmsManager
        val claimed =
            dao.markPartsDispatchedBeforeSend(
                scheduleUuid = canonicalUuid,
                partIndices = queuedParts.map { it.partIndex },
                expectedMessageState = current.message.state,
                expectedPartState = ScheduledMessagePartState.QUEUED.name,
                dispatchedAtEpochMillis = nowEpochMillis,
            )
        if (!claimed) {
            return false
        }
        val remainingCount =
            directBootIndexStore.removeEntry(
                itemType = DirectBootItemType.SCHEDULED_SMS,
                scheduleUuid = canonicalUuid,
                nowEpochMillis = nowEpochMillis,
            )
        coordinatorProvider.get().updateArmedDirectBootCount(remainingCount)
        providerStore.refreshInboxIfAuthorized()

        val partTexts = queuedParts.map { part -> current.slicePartText(part) }
        val sentIntents =
            queuedParts.map { part ->
                SmsSegmentSentIntentFactory.createSentPendingIntent(
                    context = context,
                    scheduleUuid = canonicalUuid,
                    partIndex = part.partIndex,
                )
            }
        val deliveryIntents =
            if (requestDeliveryReport && outboxUri != null) {
                queuedParts.mapIndexed { dispatchIndex, part ->
                    context.buildScheduledDeliveryPendingIntent(
                        smsUri = outboxUri,
                        scheduleUuid = canonicalUuid,
                        segmentPartIndex = part.partIndex,
                        deliveryPartIndex = dispatchIndex,
                        deliveryTotalParts = queuedParts.size,
                    )
                }
            } else {
                null
            }

        return try {
            if (queuedParts.size == 1) {
                smsRadioTransport.sendSinglePart(
                    subId = effectiveSubId,
                    recipientAddress = current.message.recipientAddress,
                    text = partTexts.single(),
                    sentIntent = sentIntents.single(),
                    deliveryIntent = deliveryIntents?.singleOrNull(),
                )
            } else {
                smsRadioTransport.sendMultipart(
                    subId = effectiveSubId,
                    recipientAddress = current.message.recipientAddress,
                    parts = partTexts,
                    sentIntents = sentIntents,
                    deliveryIntents = deliveryIntents,
                )
            }
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            queuedParts.forEach { part ->
                dao.updatePartRadioOutcome(
                    scheduleUuid = canonicalUuid,
                    partIndex = part.partIndex,
                    state = ScheduledMessagePartState.FAILED.name,
                    completedAtEpochMillis = nowEpochMillis,
                    radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                    failureReason = describeImmediateDispatchError(t),
                )
            }
            recomputeAggregateMessageStateLocked(canonicalUuid, nowEpochMillis)
            false
        }
    }

    /**
     * Retries ONLY `FAILED` segments of a scheduled message, guaranteeing zero duplicate sends of
     * `SENT` or in-flight `DISPATCHED_TO_RADIO` segments.
     *
     * @return number of `FAILED` segments dispatched to the radio.
     */
    suspend fun retryFailedParts(
        scheduleUuid: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Int =
        withContext(ioDispatcher) {
            if (!smsRoleController.isSmsRoleHeld()) {
                return@withContext 0
            }
            val canonicalUuid = UUID.fromString(scheduleUuid).toString().lowercase()
            withMessageDispatchLock(canonicalUuid) {
                retryFailedPartsLocked(
                    canonicalUuid = canonicalUuid,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        }

    @Suppress("LongMethod")
    private suspend fun retryFailedPartsLocked(
        canonicalUuid: String,
        nowEpochMillis: Long,
    ): Int {
        val dao = ledgerDaoProvider.get()
        val current = dao.getWithParts(canonicalUuid) ?: return 0

        val failedParts =
            current.orderedParts.filter {
                it.state == ScheduledMessagePartState.FAILED.name
            }
        if (failedParts.isEmpty()) {
            return 0
        }
        if (isMessageVaulted(dao, current.message)) {
            return 0
        }
        if (current.message.isMms) {
            return retryFailedMmsLocked(
                dao = dao,
                canonicalUuid = canonicalUuid,
                current = current,
                failedParts = failedParts,
                nowEpochMillis = nowEpochMillis,
            )
        }

        val subIdResolution = OutboundSimResolver.resolve(current.message.subId, activeSimProvider)
        if (subIdResolution !is OutboundSimResolution.Active) {
            handleInactiveSimOnRetry(
                dao = dao,
                canonicalUuid = canonicalUuid,
                current = current,
                failedParts = failedParts,
                nowEpochMillis = nowEpochMillis,
            )
            return 0
        }
        val effectiveSubId = subIdResolution.subscriptionId
        if (shouldConvertScheduledSmsToMms(current = current, effectiveSubId = effectiveSubId)) {
            val dispatched =
                dispatchConvertedSmsAsMmsLocked(
                    dao = dao,
                    canonicalUuid = canonicalUuid,
                    effectiveSubId = effectiveSubId,
                    nowEpochMillis = nowEpochMillis,
                )
            return if (dispatched) 1 else 0
        }

        val requestDeliveryReport = preferenceReader.isSmsDeliveryReportsEnabledSuspend()
        val outboxUri =
            prepareDueOutboxRow(
                canonicalUuid = canonicalUuid,
                message = current.message.withEffectiveSubId(effectiveSubId),
                nowEpochMillis = nowEpochMillis,
                requestDeliveryReport = requestDeliveryReport,
            )

        // Persist SENDING + DISPATCHED_TO_RADIO strictly for FAILED part indices before radio call
        val claimed =
            dao.markPartsDispatchedBeforeSend(
                scheduleUuid = canonicalUuid,
                partIndices = failedParts.map { it.partIndex },
                expectedMessageState = current.message.state,
                expectedPartState = ScheduledMessagePartState.FAILED.name,
                dispatchedAtEpochMillis = nowEpochMillis,
            )
        if (!claimed) {
            return 0
        }
        providerStore.refreshInboxIfAuthorized()

        return if (failedParts.size > 1 && failedParts.size == current.orderedParts.size) {
            retryFullMultipartLocked(
                dao = dao,
                canonicalUuid = canonicalUuid,
                current = current,
                failedParts = failedParts,
                effectiveSubId = effectiveSubId,
                requestDeliveryReport = requestDeliveryReport,
                outboxUri = outboxUri,
                nowEpochMillis = nowEpochMillis,
            )
        } else {
            retrySinglePartsLocked(
                dao = dao,
                canonicalUuid = canonicalUuid,
                current = current,
                failedParts = failedParts,
                effectiveSubId = effectiveSubId,
                requestDeliveryReport = requestDeliveryReport,
                outboxUri = outboxUri,
                nowEpochMillis = nowEpochMillis,
            )
        }
    }

    private suspend fun retrySinglePartsLocked(
        dao: ScheduledMessageLedgerDao,
        canonicalUuid: String,
        current: ScheduledMessageWithParts,
        failedParts: List<ScheduledMessagePartEntity>,
        effectiveSubId: Int?,
        requestDeliveryReport: Boolean,
        outboxUri: Uri?,
        nowEpochMillis: Long,
    ): Int {
        var dispatchedCount = 0
        for ((retryIndex, part) in failedParts.withIndex()) {
            val sentIntent =
                SmsSegmentSentIntentFactory.createSentPendingIntent(
                    context = context,
                    scheduleUuid = canonicalUuid,
                    partIndex = part.partIndex,
                )
            val deliveryIntent =
                if (requestDeliveryReport && outboxUri != null) {
                    context.buildScheduledDeliveryPendingIntent(
                        smsUri = outboxUri,
                        scheduleUuid = canonicalUuid,
                        segmentPartIndex = part.partIndex,
                        deliveryPartIndex = retryIndex,
                        deliveryTotalParts = failedParts.size,
                    )
                } else {
                    null
                }
            val retryText = current.slicePartText(part)
            try {
                smsRadioTransport.sendSinglePart(
                    subId = effectiveSubId,
                    recipientAddress = current.message.recipientAddress,
                    text = retryText,
                    sentIntent = sentIntent,
                    deliveryIntent = deliveryIntent,
                )
                dispatchedCount++
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                dao.updatePartRadioOutcome(
                    scheduleUuid = canonicalUuid,
                    partIndex = part.partIndex,
                    state = ScheduledMessagePartState.FAILED.name,
                    completedAtEpochMillis = nowEpochMillis,
                    radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                    failureReason = describeImmediateDispatchError(t),
                )
            }
        }
        if (dispatchedCount < failedParts.size) {
            recomputeAggregateMessageStateLocked(canonicalUuid, nowEpochMillis)
        }
        return dispatchedCount
    }

    private suspend fun retryFullMultipartLocked(
        dao: ScheduledMessageLedgerDao,
        canonicalUuid: String,
        current: ScheduledMessageWithParts,
        failedParts: List<ScheduledMessagePartEntity>,
        effectiveSubId: Int?,
        requestDeliveryReport: Boolean,
        outboxUri: Uri?,
        nowEpochMillis: Long,
    ): Int {
        val partTexts = failedParts.map { part -> current.slicePartText(part) }
        val sentIntents =
            failedParts.map { part ->
                SmsSegmentSentIntentFactory.createSentPendingIntent(
                    context = context,
                    scheduleUuid = canonicalUuid,
                    partIndex = part.partIndex,
                )
            }
        val deliveryIntents =
            if (requestDeliveryReport && outboxUri != null) {
                failedParts.mapIndexed { retryIndex, part ->
                    context.buildScheduledDeliveryPendingIntent(
                        smsUri = outboxUri,
                        scheduleUuid = canonicalUuid,
                        segmentPartIndex = part.partIndex,
                        deliveryPartIndex = retryIndex,
                        deliveryTotalParts = failedParts.size,
                    )
                }
            } else {
                null
            }
        return try {
            smsRadioTransport.sendMultipart(
                subId = effectiveSubId,
                recipientAddress = current.message.recipientAddress,
                parts = partTexts,
                sentIntents = sentIntents,
                deliveryIntents = deliveryIntents,
            )
            failedParts.size
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            failedParts.forEach { part ->
                dao.updatePartRadioOutcome(
                    scheduleUuid = canonicalUuid,
                    partIndex = part.partIndex,
                    state = ScheduledMessagePartState.FAILED.name,
                    completedAtEpochMillis = nowEpochMillis,
                    radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                    failureReason = describeImmediateDispatchError(t),
                )
            }
            recomputeAggregateMessageStateLocked(canonicalUuid, nowEpochMillis)
            0
        }
    }

    /**
     * Processes a deterministic `(schedule_uuid, part_index)` radio callback from `SmsManager`,
     * including callbacks delivered after background process death.
     */
    suspend fun onSegmentRadioResult(
        scheduleUuid: String,
        partIndex: Int,
        resultCode: Int,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): ScheduledMessageState? =
        withContext(ioDispatcher) {
            val canonicalUuid =
                runCatching {
                    UUID.fromString(scheduleUuid).toString().lowercase()
                }.getOrNull() ?: return@withContext null

            withMessageDispatchLock(canonicalUuid) {
                val dao = ledgerDaoProvider.get()
                val existing = dao.getWithParts(canonicalUuid) ?: return@withMessageDispatchLock null
                val matchingPart =
                    existing.parts.firstOrNull { it.partIndex == partIndex }
                        ?: return@withMessageDispatchLock null

                // Idempotent guard: an already-SENT segment is immutable regardless of late/stale result codes.
                if (matchingPart.state == ScheduledMessagePartState.SENT.name) {
                    return@withMessageDispatchLock recomputeAggregateMessageStateLocked(
                        canonicalUuid = canonicalUuid,
                        nowEpochMillis = nowEpochMillis,
                    )
                }

                val succeeded = resultCode == Activity.RESULT_OK
                val nextPartState =
                    if (succeeded) {
                        ScheduledMessagePartState.SENT
                    } else {
                        ScheduledMessagePartState.FAILED
                    }
                val failureReason = if (succeeded) null else describeRadioResultCode(resultCode)

                dao.updatePartRadioOutcome(
                    scheduleUuid = canonicalUuid,
                    partIndex = partIndex,
                    state = nextPartState.name,
                    completedAtEpochMillis = nowEpochMillis,
                    radioResultCode = resultCode,
                    failureReason = failureReason,
                )
                recomputeAggregateMessageStateLocked(
                    canonicalUuid = canonicalUuid,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        }

    /**
     * Suppresses OS alarm/Direct Boot triggers and blocks in-flight radio dispatch for
     * [scheduleUuid] during a deferred-cancel undo grace window without deleting the Room row
     * or any staged encrypted MMS attachments.
     */
    suspend fun suppressTriggerForPendingCancel(
        scheduleUuid: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean =
        withContext(ioDispatcher) {
            val canonicalUuid =
                runCatching {
                    UUID.fromString(scheduleUuid).toString().lowercase()
                }.getOrNull() ?: return@withContext false
            withMessageDispatchLock(canonicalUuid) {
                val dao = ledgerDaoProvider.get()
                val existing = dao.getWithParts(canonicalUuid) ?: return@withMessageDispatchLock false
                if (existing.message.state == ScheduledMessageState.SENT.name) {
                    return@withMessageDispatchLock false
                }
                pendingCancelSuppressionUuids.add(canonicalUuid)
                cancelDirectBootTrigger(canonicalUuid, nowEpochMillis)
                true
            }
        }

    /**
     * Lifts deferred-cancel suppression for [scheduleUuid] and re-arms its Direct Boot and OS
     * alarm triggers when the message is still `SCHEDULED` and not vaulted, preserving all
     * existing parts and staged MMS attachments.
     */
    suspend fun restoreTriggerFromPendingCancel(
        scheduleUuid: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean =
        withContext(ioDispatcher) {
            val canonicalUuid =
                runCatching {
                    UUID.fromString(scheduleUuid).toString().lowercase()
                }.getOrNull() ?: return@withContext false
            withMessageDispatchLock(canonicalUuid) {
                pendingCancelSuppressionUuids.remove(canonicalUuid)
                val dao = ledgerDaoProvider.get()
                val existing = dao.getWithParts(canonicalUuid) ?: return@withMessageDispatchLock false
                if (existing.message.state == ScheduledMessageState.SCHEDULED.name) {
                    if (isMessageVaulted(dao, existing.message)) {
                        suppressVaultedDispatchTriggerLocked(canonicalUuid, nowEpochMillis)
                    } else {
                        val hasQueuedParts =
                            existing.orderedParts.any { it.state == ScheduledMessagePartState.QUEUED.name }
                        syncDirectBootTrigger(
                            canonicalUuid = canonicalUuid,
                            scheduledForEpochMillis = existing.message.scheduledForEpochMillis,
                            hasQueuedParts = hasQueuedParts,
                            nowEpochMillis = nowEpochMillis,
                        )
                    }
                }
                true
            }
        }

    suspend fun cancelScheduledMessage(
        scheduleUuid: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Boolean =
        withContext(ioDispatcher) {
            val canonicalUuid =
                runCatching {
                    UUID.fromString(scheduleUuid).toString().lowercase()
                }.getOrNull() ?: return@withContext false
            withMessageDispatchLock(canonicalUuid) {
                val dao = ledgerDaoProvider.get()
                val existing = dao.getWithParts(canonicalUuid)
                val isAuthorizedPendingCancel = canonicalUuid in pendingCancelSuppressionUuids
                if (!isAuthorizedPendingCancel && existing != null) {
                    if (isVaultLockedForMutation() && isMessageVaulted(dao, existing.message)) {
                        suppressVaultedDispatchTriggerLocked(canonicalUuid, nowEpochMillis)
                        return@withMessageDispatchLock false
                    }
                }
                deleteScheduledMessageLocked(
                    dao = dao,
                    canonicalUuid = canonicalUuid,
                    nowEpochMillis = nowEpochMillis,
                )
                true
            }
        }

    private suspend fun cancelScheduledMessageUnchecked(
        scheduleUuid: String,
        nowEpochMillis: Long,
    ) {
        val canonicalUuid =
            runCatching {
                UUID.fromString(scheduleUuid).toString().lowercase()
            }.getOrNull() ?: return
        withMessageDispatchLock(canonicalUuid) {
            deleteScheduledMessageLocked(
                dao = ledgerDaoProvider.get(),
                canonicalUuid = canonicalUuid,
                nowEpochMillis = nowEpochMillis,
            )
        }
    }

    private suspend fun deleteScheduledMessageLocked(
        dao: ScheduledMessageLedgerDao,
        canonicalUuid: String,
        nowEpochMillis: Long,
    ) {
        pendingCancelSuppressionUuids.remove(canonicalUuid)
        val stagedAttachments = dao.getAttachmentsForMessage(canonicalUuid)
        val armedCount =
            directBootIndexStore.removeEntry(
                itemType = DirectBootItemType.SCHEDULED_SMS,
                scheduleUuid = canonicalUuid,
                nowEpochMillis = nowEpochMillis,
            )
        coordinatorProvider.get().cancelScheduledSmsTrigger(
            scheduleUuid = canonicalUuid,
            armedDirectBootCount = armedCount,
        )
        notificationHelper.cancelScheduledSmsAlert(canonicalUuid)
        scheduledMmsAttachmentStore?.deleteStagedAttachments(stagedAttachments)
        dao.deleteScheduledMessage(canonicalUuid)
    }

    /**
     * Cancels and removes all non-sent scheduled SMS/MMS rows (along with their Direct Boot
     * trigger entries, armed alarms, and staged encrypted MMS attachments) that match any of
     * the given vaulted [threadIds] or [normalizedAddresses].
     */
    suspend fun cancelScheduledMessagesForVaultedConversations(
        threadIds: Collection<Long>,
        normalizedAddresses: Collection<String>,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Int =
        withContext(ioDispatcher) {
            val vaultedThreadIds = threadIds.filter { it > 0L }.toSet()
            val vaultedAddresses =
                normalizedAddresses
                    .map { SenderAddressNormalizer.DEFAULT.normalize(it) }
                    .filter { it.isNotEmpty() }
                    .toSet()
            if (vaultedThreadIds.isEmpty() && vaultedAddresses.isEmpty()) return@withContext 0
            val dao = ledgerDaoProvider.get()
            val nonSentStates =
                ScheduledMessageState.entries
                    .filter { it != ScheduledMessageState.SENT }
                    .map { it.name }
            val targetScheduleUuids =
                dao.getNonSentScheduleUuidsForVaultedTargets(
                    threadIds = vaultedThreadIds,
                    normalizedAddresses = vaultedAddresses,
                    nonSentStates = nonSentStates,
                )
            for (scheduleUuid in targetScheduleUuids) {
                cancelScheduledMessageUnchecked(
                    scheduleUuid = scheduleUuid,
                    nowEpochMillis = nowEpochMillis,
                )
                notificationHelper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = scheduleUuid,
                    succeeded = false,
                    summaryText = "",
                    isVaultedConversation = true,
                )
            }
            targetScheduleUuids.size
        }

    /**
     * Correlates an asynchronous outbound MMS transport outcome back to the scheduled message
     * record (`SENT` on success, `NEEDS_ATTENTION` on failure). Deletes staged encrypted attachment
     * files upon successful completion while preserving them on failure for user retry.
     */
    @Suppress("LongMethod")
    suspend fun onMmsTransferOutcome(
        mmsId: Long,
        succeeded: Boolean,
        failureReason: String? = null,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): ScheduledMessageState? =
        withContext(ioDispatcher) {
            if (mmsId <= 0L) return@withContext null
            val dao = ledgerDaoProvider.get()
            val matched = dao.getWithPartsByProviderMmsId(mmsId) ?: return@withContext null
            val canonicalUuid = matched.message.scheduleUuid
            withMessageDispatchLock(canonicalUuid) {
                val current = dao.getWithParts(canonicalUuid) ?: return@withMessageDispatchLock null
                if (shouldIgnoreMmsTransferOutcome(current.message, mmsId)) {
                    return@withMessageDispatchLock null
                }
                if (current.message.state == ScheduledMessageState.SENT.name) {
                    return@withMessageDispatchLock ScheduledMessageState.SENT
                }
                val targetState =
                    if (succeeded) {
                        ScheduledMessageState.SENT
                    } else {
                        ScheduledMessageState.NEEDS_ATTENTION
                    }
                val partState =
                    if (succeeded) {
                        ScheduledMessagePartState.SENT
                    } else {
                        ScheduledMessagePartState.FAILED
                    }
                val sanitizedReason =
                    if (succeeded) {
                        null
                    } else {
                        failureReason?.trim()?.takeIf { it.isNotEmpty() } ?: FAILURE_REASON_MMS_SEND
                    }
                dao.updateAllPartsRadioOutcome(
                    scheduleUuid = canonicalUuid,
                    state = partState.name,
                    completedAtEpochMillis = nowEpochMillis,
                    radioResultCode = if (succeeded) Activity.RESULT_OK else SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                    failureReason = sanitizedReason,
                )
                dao.updateMessageState(
                    scheduleUuid = canonicalUuid,
                    state = targetState.name,
                    updatedAtEpochMillis = nowEpochMillis,
                )
                val isVaulted = isMessageVaulted(dao, current.message)
                if (succeeded) {
                    if (!isVaulted) {
                        enqueueNextRecurringMmsOccurrenceLocked(
                            dao = dao,
                            completedBundle = current,
                            nowEpochMillis = nowEpochMillis,
                        )
                    }
                    scheduledMmsAttachmentStore?.deleteStagedAttachments(current.orderedAttachments)
                }
                notificationHelper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = canonicalUuid,
                    succeeded = succeeded,
                    summaryText =
                        if (succeeded) {
                            context.getString(R.string.telephony_scheduled_mms_sent_summary)
                        } else {
                            context.getString(R.string.telephony_scheduled_mms_failed_summary)
                        },
                    isVaultedConversation = isVaulted,
                )
                targetState
            }
        }

    private fun shouldIgnoreMmsTransferOutcome(
        message: ScheduledMessageEntity,
        mmsId: Long,
    ): Boolean =
        message.providerMmsId != mmsId ||
            message.state == ScheduledMessageState.SCHEDULED.name ||
            message.state == ScheduledMessageState.PAUSED.name

    private suspend fun dispatchConvertedSmsAsMmsLocked(
        dao: ScheduledMessageLedgerDao,
        canonicalUuid: String,
        effectiveSubId: Int?,
        nowEpochMillis: Long,
    ): Boolean {
        val promoted =
            dao.promoteScheduledSmsToMmsBeforeSend(
                scheduleUuid = canonicalUuid,
                requestCode = PendingIntentRequestCodes.forSmsSegment(canonicalUuid, 0),
                dispatchedAtEpochMillis = nowEpochMillis,
            ) ?: return false
        val remainingCount =
            directBootIndexStore.removeEntry(
                itemType = DirectBootItemType.SCHEDULED_SMS,
                scheduleUuid = canonicalUuid,
                nowEpochMillis = nowEpochMillis,
            )
        coordinatorProvider.get().updateArmedDirectBootCount(remainingCount)
        return submitClaimedMmsLocked(
            dao = dao,
            canonicalUuid = canonicalUuid,
            current = promoted,
            claimedParts = promoted.orderedParts,
            effectiveSubId = effectiveSubId ?: SubscriptionManager.DEFAULT_SUBSCRIPTION_ID,
            nowEpochMillis = nowEpochMillis,
        )
    }

    @Suppress("LongMethod")
    private suspend fun dispatchDueMmsLocked(
        dao: ScheduledMessageLedgerDao,
        canonicalUuid: String,
        current: ScheduledMessageWithParts,
        queuedParts: List<ScheduledMessagePartEntity>,
        nowEpochMillis: Long,
    ): Boolean {
        if (!smsRoleController.isSmsRoleHeld()) {
            failDueMmsToNeedsAttention(
                dao = dao,
                canonicalUuid = canonicalUuid,
                parts = queuedParts,
                radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                failureReason = "Default SMS role required",
                nowEpochMillis = nowEpochMillis,
                removeDirectBoot = true,
            )
            return false
        }
        val subIdResolution = OutboundSimResolver.resolve(current.message.subId, activeSimProvider)
        if (subIdResolution !is OutboundSimResolution.Active) {
            failDueMmsToNeedsAttention(
                dao = dao,
                canonicalUuid = canonicalUuid,
                parts = queuedParts,
                radioResultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                failureReason = FAILURE_REASON_INACTIVE_SIM,
                nowEpochMillis = nowEpochMillis,
                removeDirectBoot = true,
            )
            return false
        }
        val effectiveSubId = subIdResolution.subscriptionId ?: SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
        val claimed =
            dao.markPartsDispatchedBeforeSend(
                scheduleUuid = canonicalUuid,
                partIndices = queuedParts.map { it.partIndex },
                expectedMessageState = current.message.state,
                expectedPartState = ScheduledMessagePartState.QUEUED.name,
                dispatchedAtEpochMillis = nowEpochMillis,
            )
        if (!claimed) return false
        val remainingCount =
            directBootIndexStore.removeEntry(
                itemType = DirectBootItemType.SCHEDULED_SMS,
                scheduleUuid = canonicalUuid,
                nowEpochMillis = nowEpochMillis,
            )
        coordinatorProvider.get().updateArmedDirectBootCount(remainingCount)
        return submitClaimedMmsLocked(
            dao = dao,
            canonicalUuid = canonicalUuid,
            current = current,
            claimedParts = queuedParts,
            effectiveSubId = effectiveSubId,
            nowEpochMillis = nowEpochMillis,
        )
    }

    private suspend fun retryFailedMmsLocked(
        dao: ScheduledMessageLedgerDao,
        canonicalUuid: String,
        current: ScheduledMessageWithParts,
        failedParts: List<ScheduledMessagePartEntity>,
        nowEpochMillis: Long,
    ): Int {
        val subIdResolution = OutboundSimResolver.resolve(current.message.subId, activeSimProvider)
        if (subIdResolution !is OutboundSimResolution.Active) {
            failDueMmsToNeedsAttention(
                dao = dao,
                canonicalUuid = canonicalUuid,
                parts = failedParts,
                radioResultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                failureReason = FAILURE_REASON_INACTIVE_SIM,
                nowEpochMillis = nowEpochMillis,
                removeDirectBoot = false,
            )
            return 0
        }
        val effectiveSubId = subIdResolution.subscriptionId ?: SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
        val claimed =
            dao.markPartsDispatchedBeforeSend(
                scheduleUuid = canonicalUuid,
                partIndices = failedParts.map { it.partIndex },
                expectedMessageState = current.message.state,
                expectedPartState = ScheduledMessagePartState.FAILED.name,
                dispatchedAtEpochMillis = nowEpochMillis,
            )
        if (!claimed) return 0
        val existingProviderMmsId = current.message.providerMmsId?.takeIf { it > 0L }
        val submitted =
            if (existingProviderMmsId != null) {
                retryExistingMmsLocked(
                    dao = dao,
                    canonicalUuid = canonicalUuid,
                    existingProviderMmsId = existingProviderMmsId,
                    claimedParts = failedParts,
                    effectiveSubId = effectiveSubId,
                    nowEpochMillis = nowEpochMillis,
                )
            } else {
                submitClaimedMmsLocked(
                    dao = dao,
                    canonicalUuid = canonicalUuid,
                    current = current,
                    claimedParts = failedParts,
                    effectiveSubId = effectiveSubId,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        return if (submitted) failedParts.size else 0
    }

    @Suppress("LongParameterList")
    private suspend fun retryExistingMmsLocked(
        dao: ScheduledMessageLedgerDao,
        canonicalUuid: String,
        existingProviderMmsId: Long,
        claimedParts: List<ScheduledMessagePartEntity>,
        effectiveSubId: Int,
        nowEpochMillis: Long,
    ): Boolean =
        executeMmsSubmissionLocked(
            dao = dao,
            canonicalUuid = canonicalUuid,
            claimedParts = claimedParts,
            nowEpochMillis = nowEpochMillis,
        ) { coordinator, onBeforeRadioDispatch ->
            coordinator.retryFailedOutboundMmsSuspend(
                mmsId = existingProviderMmsId,
                subscriptionIdOverride = effectiveSubId,
                onBeforeRadioDispatch = onBeforeRadioDispatch,
            )
        }

    @Suppress("LongParameterList", "LongMethod")
    private suspend fun submitClaimedMmsLocked(
        dao: ScheduledMessageLedgerDao,
        canonicalUuid: String,
        current: ScheduledMessageWithParts,
        claimedParts: List<ScheduledMessagePartEntity>,
        effectiveSubId: Int,
        nowEpochMillis: Long,
    ): Boolean {
        if (isMessageVaulted(dao, current.message)) {
            suppressVaultedDispatchTriggerLocked(canonicalUuid, nowEpochMillis)
            scheduledMmsAttachmentStore?.deleteStagedAttachments(current.orderedAttachments)
            dao.deleteScheduledMessage(canonicalUuid)
            notificationHelper.postScheduledSmsOutcomeAlert(
                scheduleUuid = canonicalUuid,
                succeeded = false,
                summaryText = "",
                isVaultedConversation = true,
            )
            return false
        }
        if (mmsTransportCoordinatorProvider?.get() == null) {
            failDueMmsToNeedsAttention(
                dao = dao,
                canonicalUuid = canonicalUuid,
                parts = claimedParts,
                radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                failureReason = FAILURE_REASON_MMS_UNAVAILABLE,
                nowEpochMillis = nowEpochMillis,
                removeDirectBoot = false,
            )
            return false
        }
        val decryptedAttachments =
            if (current.orderedAttachments.isEmpty()) {
                if (current.message.attachmentCount > 0) {
                    claimedParts.forEach { part ->
                        dao.updatePartRadioOutcome(
                            scheduleUuid = canonicalUuid,
                            partIndex = part.partIndex,
                            state = ScheduledMessagePartState.FAILED.name,
                            completedAtEpochMillis = nowEpochMillis,
                            radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                            failureReason = FAILURE_REASON_STAGED_ATTACHMENT_UNAVAILABLE,
                        )
                    }
                    dao.updateMessageState(
                        scheduleUuid = canonicalUuid,
                        state = ScheduledMessageState.FAILED.name,
                        updatedAtEpochMillis = nowEpochMillis,
                    )
                    notificationHelper.postScheduledSmsOutcomeAlert(
                        scheduleUuid = canonicalUuid,
                        succeeded = false,
                        summaryText = context.getString(R.string.telephony_scheduled_mms_failed_summary),
                        isVaultedConversation = false,
                    )
                    return false
                }
                emptyList()
            } else {
                val store = scheduledMmsAttachmentStore
                if (store == null) {
                    failDueMmsToNeedsAttention(
                        dao = dao,
                        canonicalUuid = canonicalUuid,
                        parts = claimedParts,
                        radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                        failureReason = FAILURE_REASON_STAGED_ATTACHMENT_UNAVAILABLE,
                        nowEpochMillis = nowEpochMillis,
                        removeDirectBoot = false,
                    )
                    return false
                }
                try {
                    store.decryptStagedAttachments(current.orderedAttachments)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    failDueMmsToNeedsAttention(
                        dao = dao,
                        canonicalUuid = canonicalUuid,
                        parts = claimedParts,
                        radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                        failureReason = FAILURE_REASON_STAGED_ATTACHMENT_UNAVAILABLE,
                        nowEpochMillis = nowEpochMillis,
                        removeDirectBoot = false,
                    )
                    return false
                }
            }
        val request =
            OutboundMmsRequest(
                recipients = current.message.resolvedRecipients(),
                subject = current.message.mmsSubject,
                textBody = current.message.bodyText.takeIf { it.isNotBlank() },
                attachments = decryptedAttachments,
                subscriptionId = effectiveSubId,
            )
        return executeMmsSubmissionLocked(
            dao = dao,
            canonicalUuid = canonicalUuid,
            claimedParts = claimedParts,
            nowEpochMillis = nowEpochMillis,
        ) { coordinator, onBeforeRadioDispatch ->
            coordinator.sendMultimediaMessageSuspend(
                request = request,
                onBeforeRadioDispatch = onBeforeRadioDispatch,
            )
        }
    }

    @Suppress("LongParameterList")
    private suspend fun executeMmsSubmissionLocked(
        dao: ScheduledMessageLedgerDao,
        canonicalUuid: String,
        claimedParts: List<ScheduledMessagePartEntity>,
        nowEpochMillis: Long,
        submit: suspend (
            coordinator: MmsTransportCoordinator,
            onBeforeRadioDispatch: suspend (transferId: String, mmsId: Long) -> Unit,
        ) -> MmsSubmissionResult,
    ): Boolean {
        val coordinator = mmsTransportCoordinatorProvider?.get()
        if (coordinator == null) {
            failDueMmsToNeedsAttention(
                dao = dao,
                canonicalUuid = canonicalUuid,
                parts = claimedParts,
                radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                failureReason = FAILURE_REASON_MMS_UNAVAILABLE,
                nowEpochMillis = nowEpochMillis,
                removeDirectBoot = false,
            )
            return false
        }
        val persistCorrelation: suspend (String, Long) -> Unit = { transferId, mmsId ->
            withContext(ioDispatcher) {
                dao.updateMmsTransferCorrelation(
                    scheduleUuid = canonicalUuid,
                    mmsTransferId = transferId,
                    providerMmsId = mmsId,
                    updatedAtEpochMillis = nowEpochMillis,
                )
            }
        }
        return try {
            when (val submission = submit(coordinator, persistCorrelation)) {
                is MmsSubmissionResult.InFlight -> true
                is MmsSubmissionResult.Rejected -> {
                    failDueMmsToNeedsAttention(
                        dao = dao,
                        canonicalUuid = canonicalUuid,
                        parts = claimedParts,
                        radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                        failureReason = submission.error.userMessage.ifBlank { FAILURE_REASON_MMS_SEND },
                        nowEpochMillis = nowEpochMillis,
                        removeDirectBoot = false,
                    )
                    false
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            failDueMmsToNeedsAttention(
                dao = dao,
                canonicalUuid = canonicalUuid,
                parts = claimedParts,
                radioResultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                failureReason = describeImmediateDispatchError(t),
                nowEpochMillis = nowEpochMillis,
                removeDirectBoot = false,
            )
            false
        }
    }

    @Suppress("LongParameterList")
    private suspend fun failDueMmsToNeedsAttention(
        dao: ScheduledMessageLedgerDao,
        canonicalUuid: String,
        parts: List<ScheduledMessagePartEntity>,
        radioResultCode: Int,
        failureReason: String,
        nowEpochMillis: Long,
        removeDirectBoot: Boolean,
    ) {
        if (removeDirectBoot) {
            val remainingCount =
                directBootIndexStore.removeEntry(
                    itemType = DirectBootItemType.SCHEDULED_SMS,
                    scheduleUuid = canonicalUuid,
                    nowEpochMillis = nowEpochMillis,
                )
            coordinatorProvider.get().updateArmedDirectBootCount(remainingCount)
        }
        parts.forEach { part ->
            dao.updatePartRadioOutcome(
                scheduleUuid = canonicalUuid,
                partIndex = part.partIndex,
                state = ScheduledMessagePartState.FAILED.name,
                completedAtEpochMillis = nowEpochMillis,
                radioResultCode = radioResultCode,
                failureReason = failureReason,
            )
        }
        dao.updateMessageState(
            scheduleUuid = canonicalUuid,
            state = ScheduledMessageState.NEEDS_ATTENTION.name,
            updatedAtEpochMillis = nowEpochMillis,
        )
        val isVaulted = dao.getWithParts(canonicalUuid)?.let { isMessageVaulted(dao, it.message) } == true
        notificationHelper.postScheduledSmsOutcomeAlert(
            scheduleUuid = canonicalUuid,
            succeeded = false,
            summaryText = context.getString(R.string.telephony_scheduled_mms_failed_summary),
            isVaultedConversation = isVaulted,
        )
    }

    private data class NextRecurringOccurrenceSpec(
        val normalizedRule: String,
        val nextEpochMillis: Long,
        val completedCount: Int,
    )

    private suspend fun evaluateNextRecurringOccurrenceLocked(
        dao: ScheduledMessageLedgerDao,
        completedMessage: ScheduledMessageEntity,
        nowEpochMillis: Long,
    ): NextRecurringOccurrenceSpec? {
        val normalizedRule =
            ReminderRecurrenceCalculator.normalizeSupportedRule(completedMessage.recurrenceRule) ?: return null
        val updatedCompletedCount = (completedMessage.recurrenceCompletedCount ?: 0).coerceAtLeast(0) + 1
        dao.upsertMessage(
            completedMessage.copy(
                state = ScheduledMessageState.SENT.name,
                recurrenceCompletedCount = updatedCompletedCount,
                updatedAtEpochMillis = nowEpochMillis,
            ),
        )
        val maxOccurrences = completedMessage.recurrenceMaxOccurrences?.takeIf { it > 0 }
        if (maxOccurrences != null && updatedCompletedCount >= maxOccurrences) {
            return null
        }
        val nextEpochMillis =
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = completedMessage.scheduledForEpochMillis,
                recurrenceRule = normalizedRule,
                nowEpochMillis = nowEpochMillis,
            ) ?: return null
        val endEpochMillis = completedMessage.recurrenceEndEpochMillis?.takeIf { it > 0L }
        if (endEpochMillis != null && nextEpochMillis > endEpochMillis) {
            return null
        }
        return NextRecurringOccurrenceSpec(
            normalizedRule = normalizedRule,
            nextEpochMillis = nextEpochMillis,
            completedCount = updatedCompletedCount,
        )
    }

    private suspend fun enqueueNextRecurringMmsOccurrenceLocked(
        dao: ScheduledMessageLedgerDao,
        completedBundle: ScheduledMessageWithParts,
        nowEpochMillis: Long,
    ) {
        val completedMessage = completedBundle.message
        val spec = evaluateNextRecurringOccurrenceLocked(dao, completedMessage, nowEpochMillis) ?: return
        val nextUuid = deriveNextOccurrenceUuid(completedMessage.scheduleUuid, spec.nextEpochMillis)
        if (dao.getWithParts(nextUuid) != null) return
        val nextAttachments =
            if (completedBundle.orderedAttachments.isEmpty()) {
                emptyList()
            } else {
                runCatching {
                    scheduledMmsAttachmentStore?.reencryptForNextOccurrence(
                        nextScheduleUuid = nextUuid,
                        existingAttachments = completedBundle.orderedAttachments,
                        nowEpochMillis = nowEpochMillis,
                    )
                }.getOrNull() ?: return
            }
        val nextParts =
            buildRecurringOccurrenceParts(
                nextUuid = nextUuid,
                completedMessage = completedMessage,
                nowEpochMillis = nowEpochMillis,
            )
        val exactGranted = exactAlarmCapability.canScheduleExactAlarms()
        val nextMessage =
            completedMessage.copy(
                scheduleUuid = nextUuid,
                scheduledForEpochMillis = spec.nextEpochMillis,
                exactAlarmGranted = exactGranted,
                state = ScheduledMessageState.SCHEDULED.name,
                attemptCount = 0,
                providerMessageUri = null,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
                recurrenceRule = spec.normalizedRule,
                recurrenceEndEpochMillis = completedMessage.recurrenceEndEpochMillis,
                recurrenceMaxOccurrences = completedMessage.recurrenceMaxOccurrences,
                recurrenceCompletedCount = spec.completedCount,
                attachmentCount = nextAttachments.size,
                mmsTransferId = null,
                providerMmsId = null,
            )
        dao.insertScheduledMessageWithPartsAndAttachments(nextMessage, nextParts, nextAttachments)
        syncDirectBootTrigger(nextUuid, spec.nextEpochMillis, nextParts.isNotEmpty(), nowEpochMillis)
    }

    private fun buildRecurringOccurrenceParts(
        nextUuid: String,
        completedMessage: ScheduledMessageEntity,
        nowEpochMillis: Long,
    ): List<ScheduledMessagePartEntity> =
        if (completedMessage.isMms) {
            listOf(
                ScheduledMessagePartEntity(
                    scheduleUuid = nextUuid,
                    partIndex = 0,
                    totalParts = 1,
                    charStartOffset = 0,
                    charEndOffset = completedMessage.bodyText.length,
                    state = ScheduledMessagePartState.QUEUED.name,
                    requestCode = PendingIntentRequestCodes.forSmsSegment(nextUuid, 0),
                    attemptCount = 0,
                    createdAtEpochMillis = nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                ),
            )
        } else {
            buildScheduledParts(
                canonicalUuid = nextUuid,
                bodyText = completedMessage.bodyText,
                existingSentPartsByIndex = emptyMap(),
                nowEpochMillis = nowEpochMillis,
            )
        }

    private suspend fun recomputeAggregateMessageStateLocked(
        canonicalUuid: String,
        nowEpochMillis: Long,
    ): ScheduledMessageState? {
        val dao = ledgerDaoProvider.get()
        val current = dao.getWithParts(canonicalUuid) ?: return null
        val parts = current.orderedParts
        if (parts.isEmpty()) return null

        val aggregate = resolveAggregateMessageState(current.message.state, parts)
        if (current.message.state != aggregate.name) {
            dao.updateMessageState(
                scheduleUuid = canonicalUuid,
                state = aggregate.name,
                updatedAtEpochMillis = nowEpochMillis,
            )
            val isVaulted = isMessageVaulted(dao, current.message)
            if (aggregate == ScheduledMessageState.SENT && !isVaulted) {
                enqueueNextRecurringOccurrenceLocked(
                    dao = dao,
                    completedMessage = current.message,
                    nowEpochMillis = nowEpochMillis,
                )
            }
            notifyAggregateStateOutcome(
                canonicalUuid = canonicalUuid,
                message = current.message,
                parts = parts,
                aggregate = aggregate,
                nowEpochMillis = nowEpochMillis,
                isVaultedConversation = isVaulted,
            )
        }
        return aggregate
    }

    private suspend fun enqueueNextRecurringOccurrenceLocked(
        dao: ScheduledMessageLedgerDao,
        completedMessage: ScheduledMessageEntity,
        nowEpochMillis: Long,
    ) {
        val spec = evaluateNextRecurringOccurrenceLocked(dao, completedMessage, nowEpochMillis) ?: return
        val nextUuid = deriveNextOccurrenceUuid(completedMessage.scheduleUuid, spec.nextEpochMillis)
        if (dao.getWithParts(nextUuid) != null) {
            return
        }
        val nextParts =
            buildScheduledParts(
                canonicalUuid = nextUuid,
                bodyText = completedMessage.bodyText,
                existingSentPartsByIndex = emptyMap(),
                nowEpochMillis = nowEpochMillis,
            )
        val exactGranted = exactAlarmCapability.canScheduleExactAlarms()
        val nextMessage =
            ScheduledMessageEntity(
                scheduleUuid = nextUuid,
                conversationId = completedMessage.conversationId,
                recipientAddress = completedMessage.recipientAddress,
                recipientDisplayName = completedMessage.recipientDisplayName,
                bodyText = completedMessage.bodyText,
                subId = completedMessage.subId,
                simLabel = completedMessage.simLabel,
                scheduledForEpochMillis = spec.nextEpochMillis,
                exactAlarmGranted = exactGranted,
                state = ScheduledMessageState.SCHEDULED.name,
                attemptCount = 0,
                providerMessageUri = null,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
                recurrenceRule = spec.normalizedRule,
                recurrenceEndEpochMillis = completedMessage.recurrenceEndEpochMillis,
                recurrenceMaxOccurrences = completedMessage.recurrenceMaxOccurrences,
                recurrenceCompletedCount = spec.completedCount,
                askBeforeSending = completedMessage.askBeforeSending,
            )
        dao.insertScheduledMessageWithParts(nextMessage, nextParts)
        syncDirectBootTrigger(
            canonicalUuid = nextUuid,
            scheduledForEpochMillis = spec.nextEpochMillis,
            hasQueuedParts = nextParts.isNotEmpty(),
            nowEpochMillis = nowEpochMillis,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun notifyAggregateStateOutcome(
        canonicalUuid: String,
        message: ScheduledMessageEntity,
        parts: List<ScheduledMessagePartEntity>,
        aggregate: ScheduledMessageState,
        nowEpochMillis: Long,
        isVaultedConversation: Boolean,
    ) {
        val providerUri = message.providerMessageUri?.toUri()
        when (aggregate) {
            ScheduledMessageState.SENT -> {
                if (!isVaultedConversation && providerUri != null && smsRoleController.isSmsRoleHeld()) {
                    providerStore.markRowSent(
                        smsUri = providerUri,
                        dateSentEpochMs = nowEpochMillis,
                    )
                    providerStore.refreshInboxIfAuthorized()
                }
                notificationHelper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = canonicalUuid,
                    succeeded = true,
                    summaryText =
                        context.resources.getQuantityString(
                            R.plurals.telephony_scheduled_sms_sent_summary,
                            parts.size,
                            parts.size,
                        ),
                    isVaultedConversation = isVaultedConversation,
                )
            }
            ScheduledMessageState.NEEDS_ATTENTION,
            ScheduledMessageState.FAILED,
            -> {
                val failedParts = parts.filter { it.state == ScheduledMessagePartState.FAILED.name }
                val failedCount = failedParts.size
                val failedErrorCode = failedParts.firstNotNullOfOrNull { it.radioResultCode } ?: 0
                if (!isVaultedConversation && providerUri != null && smsRoleController.isSmsRoleHeld()) {
                    providerStore.markRowFailed(providerUri, errorCode = failedErrorCode)
                    providerStore.refreshInboxIfAuthorized()
                }
                notificationHelper.postScheduledSmsOutcomeAlert(
                    scheduleUuid = canonicalUuid,
                    succeeded = false,
                    summaryText =
                        context.getString(
                            R.string.telephony_scheduled_sms_failed_summary,
                            failedCount,
                            parts.size,
                        ),
                    isVaultedConversation = isVaultedConversation,
                )
            }
            else -> Unit
        }
    }

    private fun hasImmutableParts(parts: List<ScheduledMessagePartEntity>): Boolean =
        parts.any { part ->
            part.state == ScheduledMessagePartState.SENT.name ||
                part.state == ScheduledMessagePartState.DISPATCHED_TO_RADIO.name
        }

    private suspend fun rematerializeTransliteratedMessageIfNeeded(
        dao: ScheduledMessageLedgerDao,
        canonicalUuid: String,
        current: ScheduledMessageWithParts,
        nowEpochMillis: Long,
    ): ScheduledMessageWithParts? {
        if (hasImmutableParts(current.orderedParts) || !preferenceReader.isSmsSimpleCharactersEnabledSuspend()) {
            return null
        }
        val transliteratedBody = SmsSimpleCharacterTransliterator.transliterate(current.message.bodyText)
        if (transliteratedBody == current.message.bodyText) {
            return null
        }
        val slices = SmsSegmentSplitter.split(transliteratedBody)
        val updatedMessage =
            current.message.copy(
                bodyText = transliteratedBody,
                updatedAtEpochMillis = nowEpochMillis,
            )
        val updatedParts =
            slices.map { slice ->
                ScheduledMessagePartEntity(
                    scheduleUuid = canonicalUuid,
                    partIndex = slice.partIndex,
                    totalParts = slice.totalParts,
                    charStartOffset = slice.charStartOffset,
                    charEndOffset = slice.charEndOffset,
                    state = ScheduledMessagePartState.QUEUED.name,
                    requestCode = PendingIntentRequestCodes.forSmsSegment(canonicalUuid, slice.partIndex),
                    attemptCount = 0,
                    createdAtEpochMillis = nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                )
            }
        dao.replaceScheduledMessageWithParts(updatedMessage, updatedParts)
        return ScheduledMessageWithParts(message = updatedMessage, parts = updatedParts)
    }

    private suspend fun prepareDueOutboxRow(
        canonicalUuid: String,
        message: ScheduledMessageEntity,
        nowEpochMillis: Long,
        requestDeliveryReport: Boolean,
    ): Uri? {
        val effectiveSubId = message.subId ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
        val outboxUri =
            message.providerMessageUri
                ?.let { existingUri ->
                    val parsed = existingUri.toUri()
                    providerStore.resetRowToOutbox(
                        smsUri = parsed,
                        subId = effectiveSubId,
                        timestampEpochMs = nowEpochMillis,
                        requestDeliveryReport = requestDeliveryReport,
                    )
                    parsed
                }
                ?: providerStore.insertOutboxRow(
                    recipient = message.recipientAddress,
                    body = message.bodyText,
                    subId = effectiveSubId,
                    timestampEpochMs = nowEpochMillis,
                    requestDeliveryReport = requestDeliveryReport,
                )
        if (outboxUri != null && message.providerMessageUri != outboxUri.toString()) {
            ledgerDaoProvider.get().updateProviderMessageUri(
                scheduleUuid = canonicalUuid,
                providerMessageUri = outboxUri.toString(),
                updatedAtEpochMillis = nowEpochMillis,
            )
        }
        return outboxUri
    }

    internal fun markOutboxRowFailedIfAuthorized(
        providerUri: Uri,
        errorCode: Int = 0,
    ) {
        if (!smsRoleController.isSmsRoleHeld()) return
        providerStore.markRowFailed(providerUri, errorCode = errorCode)
        providerStore.refreshInboxIfAuthorized()
    }

    internal fun markMmsOutboxRowFailedIfAuthorized(mmsId: Long) {
        if (mmsId <= 0L || !smsRoleController.isSmsRoleHeld()) return
        val adapter = mmsProviderPersistenceAdapterProvider?.get() ?: return
        adapter.markOutboundFailed(mmsId)
        providerStore.refreshInboxIfAuthorized()
    }

    private fun ScheduledMessageEntity.withEffectiveSubId(effectiveSubId: Int?): ScheduledMessageEntity =
        if (effectiveSubId != subId) copy(subId = effectiveSubId) else this

    @Suppress("LongParameterList")
    private suspend fun failDueMessageBeforeDispatch(
        dao: ScheduledMessageLedgerDao,
        canonicalUuid: String,
        queuedParts: List<ScheduledMessagePartEntity>,
        radioResultCode: Int,
        failureReason: String,
        nowEpochMillis: Long,
    ) {
        val remainingCount =
            directBootIndexStore.removeEntry(
                itemType = DirectBootItemType.SCHEDULED_SMS,
                scheduleUuid = canonicalUuid,
                nowEpochMillis = nowEpochMillis,
            )
        coordinatorProvider.get().updateArmedDirectBootCount(remainingCount)
        queuedParts.forEach { part ->
            dao.updatePartRadioOutcome(
                scheduleUuid = canonicalUuid,
                partIndex = part.partIndex,
                state = ScheduledMessagePartState.FAILED.name,
                completedAtEpochMillis = nowEpochMillis,
                radioResultCode = radioResultCode,
                failureReason = failureReason,
            )
        }
        recomputeAggregateMessageStateLocked(canonicalUuid, nowEpochMillis)
    }

    private suspend fun handleInactiveSimOnRetry(
        dao: ScheduledMessageLedgerDao,
        canonicalUuid: String,
        current: ScheduledMessageWithParts,
        failedParts: List<ScheduledMessagePartEntity>,
        nowEpochMillis: Long,
    ) {
        failedParts.forEach { part ->
            dao.updatePartRadioOutcome(
                scheduleUuid = canonicalUuid,
                partIndex = part.partIndex,
                state = ScheduledMessagePartState.FAILED.name,
                completedAtEpochMillis = nowEpochMillis,
                radioResultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                failureReason = FAILURE_REASON_INACTIVE_SIM,
            )
        }
        current.message.providerMessageUri?.let { rawUri ->
            markOutboxRowFailedIfAuthorized(
                providerUri = rawUri.toUri(),
                errorCode = SmsManager.RESULT_ERROR_NO_SERVICE,
            )
        }
        val previousState = current.message.state
        val aggregate = recomputeAggregateMessageStateLocked(canonicalUuid, nowEpochMillis)
        if (aggregate != null && previousState == aggregate.name) {
            val isVaulted = isMessageVaulted(dao, current.message)
            notificationHelper.postScheduledSmsOutcomeAlert(
                scheduleUuid = canonicalUuid,
                succeeded = false,
                summaryText = context.getString(R.string.telephony_scheduled_sms_inactive_sim_summary),
                isVaultedConversation = isVaulted,
            )
        }
    }

    private fun isVaultLockedForMutation(): Boolean = vaultAuthSessionManager?.isUnlocked?.value != true

    @Suppress("TooGenericExceptionCaught")
    private suspend fun isMessageVaulted(
        dao: ScheduledMessageLedgerDao,
        message: ScheduledMessageEntity,
    ): Boolean =
        try {
            val normalizedRecipientKeys =
                ScheduledMessageVaultMatcher.extractNormalizedRecipientKeys(
                    recipientAddress = message.recipientAddress,
                    groupRecipientsJson = message.groupRecipientsJson,
                )
            val threadId = message.conversationId.takeIf { it > 0L }
            if (threadId == null && normalizedRecipientKeys.isEmpty()) {
                false
            } else {
                lookupVaultMembershipStrict(dao, threadId, normalizedRecipientKeys)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Fail closed on database or JSON decode errors so Vault messages are never dispatched
            // or surfaced in public notifications.
            true
        }

    private suspend fun lookupVaultMembershipStrict(
        dao: ScheduledMessageLedgerDao,
        threadId: Long?,
        normalizedRecipientKeys: Collection<String>,
    ): Boolean {
        val vaultMembershipResolver = vaultMembershipResolverProvider?.get()
        if (vaultMembershipResolver != null) {
            return vaultMembershipResolver.isThreadOrNormalizedAddressesVaultedStrict(
                threadId = threadId,
                normalizedAddressKeys = normalizedRecipientKeys,
            )
        }
        val vaultTrashDao = vaultTrashDaoProvider?.get()
        if (vaultTrashDao != null) {
            return vaultTrashDao.isThreadOrNormalizedAddressesVaulted(
                threadId = threadId,
                normalizedAddressKeys = normalizedRecipientKeys,
            )
        }
        return dao.isThreadOrNormalizedAddressesVaulted(
            threadId = threadId,
            normalizedAddressKeys = normalizedRecipientKeys,
        )
    }

    private suspend fun suppressVaultedDispatchTriggerLocked(
        canonicalUuid: String,
        nowEpochMillis: Long,
    ) {
        val remainingCount =
            directBootIndexStore.removeEntry(
                itemType = DirectBootItemType.SCHEDULED_SMS,
                scheduleUuid = canonicalUuid,
                nowEpochMillis = nowEpochMillis,
            )
        coordinatorProvider.get().cancelScheduledSmsTrigger(
            scheduleUuid = canonicalUuid,
            armedDirectBootCount = remainingCount,
        )
    }

    companion object {
        const val FAILURE_REASON_INACTIVE_SIM = "Selected SIM is no longer active"
        const val FAILURE_REASON_MMS_SEND = "MMS delivery failed"
        const val FAILURE_REASON_MMS_UNAVAILABLE = "MMS transport unavailable"
        const val FAILURE_REASON_STAGED_ATTACHMENT_UNAVAILABLE = "Staged attachment unavailable"
        const val FAILURE_REASON_RESTORED_PAST_DUE = "Scheduled time passed before backup restore"
        const val FAILURE_REASON_RESTORED_LEGACY_RECURRENCE_UNVERIFIED =
            "Recurring end limits were not recorded in this legacy backup"
        const val FAILURE_REASON_RESTORED_RECURRENCE_EXHAUSTED =
            "Recurring schedule already reached its end limit before backup restore"
        private const val RESUME_NON_RECURRING_LEAD_MILLIS = 60_000L

        fun deriveNextOccurrenceUuid(
            completedScheduleUuid: String,
            nextEpochMillis: Long,
        ): String =
            UUID
                .nameUUIDFromBytes(
                    "recurring_sms:${completedScheduleUuid.lowercase()}:$nextEpochMillis".toByteArray(Charsets.UTF_8),
                ).toString()
                .lowercase()

        fun describeRadioResultCode(resultCode: Int): String =
            when (resultCode) {
                Activity.RESULT_OK -> ""
                SmsManager.RESULT_ERROR_NO_SERVICE -> "No mobile service"
                SmsManager.RESULT_ERROR_RADIO_OFF -> "Radio off (Airplane mode)"
                SmsManager.RESULT_ERROR_NULL_PDU -> "Carrier PDU error"
                SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "SMS rate limit exceeded"
                SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED,
                SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED,
                -> "Short code restricted"
                else -> "Carrier send failure"
            }

        private fun describeImmediateDispatchError(throwable: Throwable): String =
            when (throwable) {
                is SecurityException -> "SMS permission unavailable"
                else -> "Radio dispatch failed"
            }
    }
}

private const val DELIVERY_REQUEST_CODE_SALT = 0x4D2F7B19

private fun resolveAggregateMessageState(
    currentMessageState: String,
    parts: List<ScheduledMessagePartEntity>,
): ScheduledMessageState {
    val sentCount = parts.count { it.state == ScheduledMessagePartState.SENT.name }
    val failedCount = parts.count { it.state == ScheduledMessagePartState.FAILED.name }
    val inFlightCount = parts.count { it.state == ScheduledMessagePartState.DISPATCHED_TO_RADIO.name }
    return when {
        sentCount == parts.size -> ScheduledMessageState.SENT
        inFlightCount > 0 -> ScheduledMessageState.SENDING
        sentCount > 0 && failedCount > 0 -> ScheduledMessageState.NEEDS_ATTENTION
        failedCount == parts.size -> ScheduledMessageState.FAILED
        failedCount > 0 -> ScheduledMessageState.NEEDS_ATTENTION
        else -> ScheduledMessageState.valueOf(currentMessageState)
    }
}

private fun Context.buildScheduledDeliveryPendingIntent(
    smsUri: Uri,
    scheduleUuid: String,
    segmentPartIndex: Int,
    deliveryPartIndex: Int,
    deliveryTotalParts: Int,
): PendingIntent {
    val requestCode =
        (PendingIntentRequestCodes.forSmsSegment(scheduleUuid, segmentPartIndex) xor DELIVERY_REQUEST_CODE_SALT) and
            0x7FFFFFFF
    val explicitIntent =
        Intent(this, SmsDeliveryStatusReceiver::class.java).apply {
            setPackage(packageName)
            data = smsUri
            putExtra(SmsDeliveryStatusReceiver.EXTRA_PART_INDEX, deliveryPartIndex)
            putExtra(SmsDeliveryStatusReceiver.EXTRA_TOTAL_PARTS, deliveryTotalParts.coerceAtLeast(1))
        }
    return requireNotNull(
        PendingIntentCompat.getBroadcast(
            this,
            requestCode,
            explicitIntent,
            PendingIntent.FLAG_UPDATE_CURRENT,
            true,
        ),
    )
}
