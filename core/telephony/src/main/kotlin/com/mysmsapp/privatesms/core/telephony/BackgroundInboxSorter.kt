package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.NotificationChannelRouter
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Enforces decoupled Telephony custody vs historical read access:
 * 1. [canAcceptInboundCustody]: Requires ONLY `SmsRoleController.isSmsRoleHeld()`. Once Android
 *    grants `RoleManager.ROLE_SMS` (even during Step 4/5 of onboarding or on a cold broadcast
 *    wakeup while DataStore is still `Loading`), the OS disables platform provider writes, so
 *    inbound SMS/MMS receivers and `ACTION_RESPOND_VIA_MESSAGE` must persist payloads immediately.
 * 2. [canReadHistoricalTelephony]: Requires BOTH `OnboardingCompletionState.Completed` AND active
 *    `RoleManager.ROLE_SMS` before reading historical `TelephonyProvider` messages or threads for
 *    background sorting and inbox rendering (`docs/PERMISSIONS.md`).
 */
@Singleton
class TelephonyAccessGuard @Inject constructor(
    private val onboardingStateStore: OnboardingStateStore,
    private val smsRoleController: SmsRoleController,
) {
    fun canAcceptInboundCustody(): Boolean {
        return smsRoleController.isSmsRoleHeld()
    }

    fun canReadHistoricalTelephony(): Boolean {
        return onboardingStateStore.completionStateSync() == OnboardingCompletionState.Completed &&
            smsRoleController.isSmsRoleHeld()
    }

    fun canAccessTelephonyProvider(): Boolean = canReadHistoricalTelephony()
}

interface TelephonyInboxCounter {
    suspend fun countInboxMessagesReadOnly(): Int
}

@Singleton
class ContentResolverTelephonyInboxCounter(
    private val context: Context,
    private val accessGuard: TelephonyAccessGuard,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TelephonyInboxCounter {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        accessGuard: TelephonyAccessGuard,
    ) : this(
        context = context,
        accessGuard = accessGuard,
        ioDispatcher = Dispatchers.IO,
    )

    override suspend fun countInboxMessagesReadOnly(): Int = withContext(ioDispatcher) {
        if (!accessGuard.canReadHistoricalTelephony()) {
            throw IllegalStateException(
                "Blocked Telephony provider query while onboarding is incomplete or ROLE_SMS is not held",
            )
        }
        val smsCount = queryUriCountSafely(Telephony.Sms.CONTENT_URI)
        val mmsCount = queryUriCountSafely(Telephony.Mms.CONTENT_URI)
        smsCount + mmsCount
    }

    private fun queryUriCountSafely(uri: Uri): Int {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(BaseColumns._ID),
                null,
                null,
                null,
            )?.use { cursor -> cursor.count } ?: 0
        } catch (_: SecurityException) {
            0
        } catch (_: IllegalArgumentException) {
            0
        }
    }
}

data class IngestedTelephonyMessage(
    val smsId: String,
    val threadId: Long,
    val senderAddress: String,
    val body: String,
    val timestampEpochMs: Long,
    val formattedTime: String,
    val simSlot: Int,
    val isMms: Boolean,
)

/**
 * Persists batched Telephony SMS/MMS snapshots into SQLCipher and scores them against
 * persisted user scoped rules.
 */
interface TelephonySmsBatchIngestor {
    suspend fun ingestBatch(
        messages: List<IngestedTelephonyMessage>,
    ): Map<String, ClassificationDecision>

    suspend fun finalizePassbookSnapshot() {}
}

object NoOpTelephonySmsBatchIngestor : TelephonySmsBatchIngestor {
    override suspend fun ingestBatch(
        messages: List<IngestedTelephonyMessage>,
    ): Map<String, ClassificationDecision> = emptyMap()
}

interface TelephonyInboxThreadLoader {
    suspend fun loadThreadsReadOnly(
        onBatchProgress: (processed: Int, total: Int) -> Unit = { _, _ -> },
    ): List<InboxThreadSummary>
}

object EmptyTelephonyInboxThreadLoader : TelephonyInboxThreadLoader {
    override suspend fun loadThreadsReadOnly(
        onBatchProgress: (processed: Int, total: Int) -> Unit,
    ): List<InboxThreadSummary> = emptyList()
}

@Singleton
class ContentResolverTelephonyInboxThreadLoader(
    private val context: Context,
    private val accessGuard: TelephonyAccessGuard,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scorer: JointSmsScorer = JointSmsScorer(),
    private val batchIngestor: TelephonySmsBatchIngestor = NoOpTelephonySmsBatchIngestor,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
) : TelephonyInboxThreadLoader {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        accessGuard: TelephonyAccessGuard,
        batchIngestor: TelephonySmsBatchIngestor,
    ) : this(
        context = context,
        accessGuard = accessGuard,
        ioDispatcher = Dispatchers.IO,
        scorer = JointSmsScorer(),
        batchIngestor = batchIngestor,
        batchSize = DEFAULT_BATCH_SIZE,
    )

    override suspend fun loadThreadsReadOnly(
        onBatchProgress: (processed: Int, total: Int) -> Unit,
    ): List<InboxThreadSummary> = withContext(ioDispatcher) {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return@withContext emptyList()
        }
        val rawMessages = ArrayList<RawProviderMessage>()
        rawMessages += querySmsMessagesSafely()
        rawMessages += queryMmsMessagesSafely()
        if (rawMessages.isEmpty()) return@withContext emptyList()

        val nowMs = System.currentTimeMillis()
        val total = rawMessages.size
        val decisionsById = HashMap<String, ClassificationDecision>(total)
        val effectiveBatchSize = batchSize.coerceAtLeast(1)

        var processed = 0
        for (batch in rawMessages.chunked(effectiveBatchSize)) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext emptyList()
            }
            val ingestedBatch = batch.map { msg ->
                val senderTitle = msg.sender.ifBlank { "Unknown sender" }
                IngestedTelephonyMessage(
                    smsId = msg.stableSmsId,
                    threadId = msg.threadId,
                    senderAddress = senderTitle,
                    body = msg.snippet,
                    timestampEpochMs = msg.timestampEpochMs,
                    formattedTime = formatRelativeThreadTime(msg.timestampEpochMs, nowMs),
                    simSlot = if (msg.subId >= 0) msg.subId else 0,
                    isMms = msg.isMms,
                )
            }
            val persistedDecisions = batchIngestor.ingestBatch(ingestedBatch)
            for (item in ingestedBatch) {
                val decision = persistedDecisions[item.smsId] ?: scorer.classify(
                    IncomingSms(
                        messageId = item.smsId,
                        sender = item.senderAddress,
                        body = item.body,
                        timestampEpochMs = item.timestampEpochMs,
                        formattedTime = item.formattedTime,
                    ),
                )
                decisionsById[item.smsId] = decision
            }
            processed += batch.size
            onBatchProgress(processed, total)
        }

        if (!accessGuard.canReadHistoricalTelephony()) {
            return@withContext emptyList()
        }
        batchIngestor.finalizePassbookSnapshot()

        rawMessages
            .groupBy { msg -> msg.groupingKey }
            .map { (groupKey, messages) ->
                val latest = messages.maxWith(
                    compareBy<RawProviderMessage> { it.timestampEpochMs }.thenBy { it.rowId },
                )
                val latestDecision = decisionsById[latest.stableSmsId]
                val unreadCount = messages.count { !it.isRead }
                val otpDetected = messages.any { msg ->
                    decisionsById[msg.stableSmsId]?.labels?.contains(MessageLabel.OTP) == true ||
                        NotificationChannelRouter.isOtpMessage(msg.snippet)
                }
                val hasAutoPay = messages.any { msg ->
                    decisionsById[msg.stableSmsId]?.labels?.contains(MessageLabel.MANDATE) == true ||
                        AUTOPAY_PRE_DEBIT_REGEX.containsMatchIn(msg.snippet)
                }
                val senderTitle = latest.sender.ifBlank { "Unknown sender" }
                val resolvedCategory = latestDecision?.category
                    ?: inferLightweightCategory(senderTitle, latest.snippet, otpDetected)
                InboxThreadSummary(
                    threadKey = groupKey,
                    threadId = latest.threadId,
                    senderAddress = senderTitle,
                    displayTitle = senderTitle,
                    avatarInitials = computeAvatarInitials(senderTitle),
                    snippet = latest.snippet,
                    isMms = latest.isMms,
                    mmsDownloadState = latest.mmsDownloadState,
                    timestampEpochMs = latest.timestampEpochMs,
                    formattedTimestamp = formatRelativeThreadTime(latest.timestampEpochMs, nowMs),
                    unreadCount = unreadCount,
                    simBadgeLabel = SubscriptionIdExtractor.formatSimBadgeLabel(latest.subId),
                    isOtp = otpDetected,
                    category = resolvedCategory,
                    hasAutoPayNotice = hasAutoPay,
                )
            }
            .sortedByDescending { it.timestampEpochMs }
    }

    private fun querySmsMessagesSafely(): List<RawProviderMessage> {
        val results = ArrayList<RawProviderMessage>()
        try {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                SMS_PROJECTION,
                null,
                null,
                "${Telephony.Sms.DATE} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val rowId = cursor.getLongOrDefault(Telephony.Sms._ID, 0L)
                    val threadId = cursor.getLongOrDefault(Telephony.Sms.THREAD_ID, 0L)
                    val address = cursor.getStringOrEmpty(Telephony.Sms.ADDRESS).trim()
                    val body = cursor.getStringOrEmpty(Telephony.Sms.BODY)
                    val timestamps = cursor.readSmsTimestamps()
                    val effectiveDate = if (timestamps.date.value > 0L) {
                        timestamps.date.value
                    } else {
                        timestamps.dateSent.value
                    }
                    val readFlag = cursor.getIntOrDefault(Telephony.Sms.READ, 1) != 0
                    val subId = cursor.getIntOrDefault(Telephony.Sms.SUBSCRIPTION_ID, -1)
                    results += RawProviderMessage(
                        rowId = rowId,
                        threadId = threadId,
                        sender = address,
                        snippet = body,
                        timestampEpochMs = effectiveDate,
                        isRead = readFlag,
                        subId = subId,
                        isMms = false,
                        mmsDownloadState = MmsDownloadState.NOT_APPLICABLE,
                    )
                }
            }
        } catch (_: SecurityException) {
            // Role revoked concurrently; return safe partial/empty snapshot.
        } catch (_: IllegalArgumentException) {
            // Provider column mismatch on custom test stub; fall back safely.
        }
        return results
    }

    private fun queryMmsMessagesSafely(): List<RawProviderMessage> {
        val results = ArrayList<RawProviderMessage>()
        try {
            context.contentResolver.query(
                Telephony.Mms.CONTENT_URI,
                MMS_PROJECTION,
                null,
                null,
                "${Telephony.Mms.DATE} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val mmsId = cursor.getLongOrDefault(BaseColumns._ID, 0L)
                    if (mmsId <= 0L) continue
                    val threadId = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
                    val timestamps = cursor.readMmsTimestamps()
                    val effectiveDate = if (timestamps.date.value > 0L) {
                        timestamps.date.value
                    } else {
                        timestamps.dateSent.value
                    }
                    val readFlag = cursor.getIntOrDefault(Telephony.Mms.READ, 1) != 0
                    val subId = cursor.getIntOrDefault(Telephony.Mms.SUBSCRIPTION_ID, -1)
                    val subject = cursor.getStringOrEmpty(Telephony.Mms.SUBJECT).trim()
                    val messageSize = cursor.getLongOrDefault(Telephony.Mms.MESSAGE_SIZE, 0L)
                    val mmsType = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_TYPE, 0)
                    val status = cursor.getIntOrDefault(Telephony.Mms.STATUS, 0)

                    val sender = queryMmsSenderAddress(mmsId)
                    val partPreview = queryMmsPartsPreview(mmsId)
                    val downloadState = resolveMmsDownloadState(mmsType, status)
                    val snippet = buildMmsSnippet(
                        subject = subject,
                        partPreview = partPreview,
                        messageSize = messageSize,
                        downloadState = downloadState,
                    )

                    results += RawProviderMessage(
                        rowId = mmsId,
                        threadId = threadId,
                        sender = sender,
                        snippet = snippet,
                        timestampEpochMs = effectiveDate,
                        isRead = readFlag,
                        subId = subId,
                        isMms = true,
                        mmsDownloadState = downloadState,
                    )
                }
            }
        } catch (_: SecurityException) {
            // Role revoked concurrently.
        } catch (_: IllegalArgumentException) {
            // Provider column mismatch on custom test stub.
        }
        return results
    }

    private fun queryMmsSenderAddress(mmsId: Long): String {
        val addrUri = MmsUris.addrUriForMessage(mmsId)
        var fallbackAddress = ""
        try {
            context.contentResolver.query(
                addrUri,
                arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS),
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val addr = cursor.getStringOrEmpty(Telephony.Mms.Addr.ADDRESS).trim()
                    if (addr.isEmpty() || addr.equals("insert-address-token", ignoreCase = true)) {
                        continue
                    }
                    val type = cursor.getIntOrDefault(Telephony.Mms.Addr.TYPE, 0)
                    if (type == MMS_ADDR_TYPE_FROM) {
                        return addr
                    }
                    if (fallbackAddress.isEmpty()) {
                        fallbackAddress = addr
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore missing child addr provider support.
        }
        return fallbackAddress
    }

    private data class MmsPartsPreview(
        val mediaLabel: String? = null,
        val captionText: String? = null,
    )

    private fun queryMmsPartsPreview(mmsId: Long): MmsPartsPreview {
        val partUri = MmsUris.partUriForMessage(mmsId)
        var mediaLabel: String? = null
        var captionText: String? = null
        try {
            context.contentResolver.query(
                partUri,
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.Part.SEQ,
                    Telephony.Mms.Part.CONTENT_TYPE,
                    Telephony.Mms.Part.TEXT,
                ),
                null,
                null,
                "${Telephony.Mms.Part.SEQ} ASC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val contentType = cursor.getStringOrEmpty(Telephony.Mms.Part.CONTENT_TYPE)
                        .lowercase(Locale.ROOT)
                    if (contentType == "application/smil") continue
                    if (contentType == "text/plain") {
                        val txt = cursor.getStringOrEmpty(Telephony.Mms.Part.TEXT).trim()
                        if (txt.isNotEmpty() && captionText == null) {
                            captionText = txt
                        }
                    } else if (mediaLabel == null) {
                        mediaLabel = when {
                            contentType.startsWith("image/") -> "MMS photo"
                            contentType.startsWith("video/") -> "MMS video"
                            contentType.startsWith("audio/") -> "MMS audio"
                            contentType.contains("vcard") -> "MMS contact card"
                            contentType.isNotEmpty() -> "MMS attachment"
                            else -> null
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore missing child part provider support.
        }
        return MmsPartsPreview(mediaLabel = mediaLabel, captionText = captionText)
    }

    private fun resolveMmsDownloadState(messageType: Int, status: Int): MmsDownloadState {
        return when {
            status == MMS_STATUS_TRANSIENT_FAILURE || status == MMS_STATUS_PERMANENT_FAILURE ->
                MmsDownloadState.RETRYABLE_FAILURE
            messageType == MMS_MESSAGE_TYPE_NOTIFICATION_IND && status == MMS_STATUS_DOWNLOADING ->
                MmsDownloadState.DOWNLOADING
            messageType == MMS_MESSAGE_TYPE_NOTIFICATION_IND ->
                MmsDownloadState.DOWNLOADING
            else -> MmsDownloadState.DOWNLOADED
        }
    }

    private fun buildMmsSnippet(
        subject: String,
        partPreview: MmsPartsPreview,
        messageSize: Long,
        downloadState: MmsDownloadState,
    ): String {
        val sizeSuffix = if (messageSize >= 1024L) {
            " (${messageSize / 1024L} KB)"
        } else if (messageSize > 0L) {
            " ($messageSize B)"
        } else {
            ""
        }

        if (downloadState == MmsDownloadState.RETRYABLE_FAILURE) {
            val prefix = if (subject.isNotEmpty()) "MMS · $subject" else "MMS attachment"
            return "$prefix$sizeSuffix · Tap to retry when mobile data is on"
        }

        val label = partPreview.mediaLabel ?: "MMS message"
        val detail = when {
            !partPreview.captionText.isNullOrBlank() -> partPreview.captionText
            subject.isNotEmpty() -> subject
            downloadState == MmsDownloadState.DOWNLOADING -> "Downloading multimedia attachment"
            else -> null
        }

        return if (detail != null) {
            "$label · $detail$sizeSuffix"
        } else {
            "$label$sizeSuffix"
        }
    }

    private data class RawProviderMessage(
        val rowId: Long,
        val threadId: Long,
        val sender: String,
        val snippet: String,
        val timestampEpochMs: Long,
        val isRead: Boolean,
        val subId: Int,
        val isMms: Boolean,
        val mmsDownloadState: MmsDownloadState,
    ) {
        val groupingKey: String
            get() = if (threadId > 0L) {
                "thread:$threadId"
            } else {
                "sender:${normalizeSenderForGrouping(sender)}"
            }

        val stableSmsId: String
            get() = if (isMms) "mms:$rowId" else "sms:$rowId"
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 250
        private val AUTOPAY_PRE_DEBIT_REGEX =
            Regex("""(?i)\b(will be debited|pre[- ]?debit|autopay|e[- ]?mandate)\b""")
        private const val MMS_ADDR_TYPE_FROM = 137 // PduHeaders.FROM (0x89)
        private const val MMS_MESSAGE_TYPE_NOTIFICATION_IND = 130 // 0x82
        private const val MMS_STATUS_DOWNLOADING = 129 // 0x81
        private const val MMS_STATUS_TRANSIENT_FAILURE = 130 // 0x82
        private const val MMS_STATUS_PERMANENT_FAILURE = 135 // 0x87

        private val SMS_PROJECTION = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.READ,
            Telephony.Sms.TYPE,
            Telephony.Sms.SUBSCRIPTION_ID,
        )

        private val MMS_PROJECTION = arrayOf(
            BaseColumns._ID,
            Telephony.Mms.THREAD_ID,
            Telephony.Mms.DATE,
            Telephony.Mms.DATE_SENT,
            Telephony.Mms.READ,
            Telephony.Mms.MESSAGE_BOX,
            Telephony.Mms.MESSAGE_TYPE,
            Telephony.Mms.SUBJECT,
            Telephony.Mms.MESSAGE_SIZE,
            Telephony.Mms.STATUS,
            Telephony.Mms.SUBSCRIPTION_ID,
        )

        internal fun normalizeSenderForGrouping(sender: String): String {
            val trimmed = sender.trim()
            if (trimmed.isEmpty()) return "unknown"
            val digitsOnly = trimmed.filter { it.isDigit() }
            return if (digitsOnly.length >= 10 && trimmed.none { it.isLetter() }) {
                digitsOnly.takeLast(10)
            } else {
                trimmed.uppercase(Locale.ROOT)
            }
        }

        internal fun computeAvatarInitials(displayTitle: String): String {
            val cleaned = displayTitle.trim()
            if (cleaned.isEmpty()) return "SM"
            val words = cleaned.split(Regex("[\\s\\-_]+")).filter { it.isNotEmpty() }
            val letters = cleaned.filter { it.isLetter() }
            return when {
                words.size >= 2 && words[0].first().isLetter() && words[1].first().isLetter() -> {
                    // For TRAI headers like AD-AIRTEL-S -> AD; for names like Aarav Sharma -> AS
                    if (words[0].length == 2 && cleaned.contains('-')) {
                        words[0].uppercase(Locale.ROOT)
                    } else {
                        "${words[0].first()}${words[1].first()}".uppercase(Locale.ROOT)
                    }
                }
                letters.length >= 2 -> letters.take(2).uppercase(Locale.ROOT)
                letters.length == 1 -> letters.uppercase(Locale.ROOT)
                else -> cleaned.filter { it.isDigit() }.takeLast(2).ifEmpty { "#" }
            }
        }

        internal fun inferLightweightCategory(
            sender: String,
            snippet: String,
            isOtp: Boolean,
        ): SmsCategory {
            if (isOtp) return SmsCategory.TRANSACTIONS
            val upper = sender.trim().uppercase(Locale.ROOT)
            return when {
                upper.endsWith("-P") || upper.startsWith("140") -> SmsCategory.PROMOTIONS
                upper.endsWith("-T") || upper.endsWith("-S") || upper.endsWith("-G") ->
                    SmsCategory.TRANSACTIONS
                else -> SmsCategory.PERSONAL
            }
        }

        internal fun formatRelativeThreadTime(timestampMs: Long, nowMs: Long): String {
            if (timestampMs <= 0L) return ""
            val diffMs = (nowMs - timestampMs).coerceAtLeast(0L)
            val diffMinutes = diffMs / 60_000L
            if (diffMinutes < 1L) return "Now"
            if (diffMinutes < 60L) return "${diffMinutes}m"

            val zone = ZoneId.systemDefault()
            val msgZoned = Instant.ofEpochMilli(timestampMs).atZone(zone)
            val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            val msgDate: LocalDate = msgZoned.toLocalDate()

            return when {
                msgDate == today -> msgZoned.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
                msgDate == today.minusDays(1) -> "Yesterday"
                else -> msgZoned.format(DateTimeFormatter.ofPattern("d MMM", Locale.US))
            }
        }
    }
}

private fun Cursor.getStringOrEmpty(column: String): String {
    val idx = getColumnIndex(column)
    return if (idx >= 0 && !isNull(idx)) getString(idx).orEmpty() else ""
}

private fun Cursor.getLongOrDefault(column: String, default: Long): Long {
    val idx = getColumnIndex(column)
    return if (idx >= 0 && !isNull(idx)) getLong(idx) else default
}

private fun Cursor.getIntOrDefault(column: String, default: Int): Int {
    val idx = getColumnIndex(column)
    return if (idx >= 0 && !isNull(idx)) getInt(idx) else default
}

interface BackgroundInboxSorter {
    val sortingState: StateFlow<InboxSortingState>
    val threads: StateFlow<List<InboxThreadSummary>>
        get() = MutableStateFlow(emptyList())
    fun syncAuthorizationState()
    fun startInitialSortIfAuthorized()
    fun refreshInboxIfAuthorized() {}
}

@Singleton
class DefaultBackgroundInboxSorter(
    private val onboardingStateStore: OnboardingStateStore,
    private val smsRoleController: SmsRoleController,
    private val accessGuard: TelephonyAccessGuard,
    private val inboxCounter: TelephonyInboxCounter,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val threadLoader: TelephonyInboxThreadLoader = EmptyTelephonyInboxThreadLoader,
    private val indexingScheduler: InboxIndexingScheduler = NoOpInboxIndexingScheduler,
) : BackgroundInboxSorter {

    @Inject
    constructor(
        onboardingStateStore: OnboardingStateStore,
        smsRoleController: SmsRoleController,
        accessGuard: TelephonyAccessGuard,
        inboxCounter: TelephonyInboxCounter,
        threadLoader: TelephonyInboxThreadLoader,
        indexingScheduler: InboxIndexingScheduler,
    ) : this(
        onboardingStateStore = onboardingStateStore,
        smsRoleController = smsRoleController,
        accessGuard = accessGuard,
        inboxCounter = inboxCounter,
        ioDispatcher = Dispatchers.IO,
        threadLoader = threadLoader,
        indexingScheduler = indexingScheduler,
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private var activeSortJob: Job? = null

    private val _sortingState = MutableStateFlow<InboxSortingState>(
        InboxSortingState.BlockedUntilOnboardingComplete,
    )
    override val sortingState: StateFlow<InboxSortingState> = _sortingState.asStateFlow()

    private val _threads = MutableStateFlow<List<InboxThreadSummary>>(emptyList())
    override val threads: StateFlow<List<InboxThreadSummary>> = _threads.asStateFlow()

    override fun syncAuthorizationState() {
        if (!onboardingStateStore.isOnboardingCompletedSync()) {
            activeSortJob?.cancel()
            activeSortJob = null
            indexingScheduler.cancelIndexing()
            _threads.value = emptyList()
            _sortingState.value = InboxSortingState.BlockedUntilOnboardingComplete
            return
        }
        if (!smsRoleController.isSmsRoleHeld()) {
            activeSortJob?.cancel()
            activeSortJob = null
            indexingScheduler.cancelIndexing()
            _threads.value = emptyList()
            _sortingState.value = InboxSortingState.PausedDefaultSmsRoleLost
            return
        }
        if (_sortingState.value is InboxSortingState.BlockedUntilOnboardingComplete ||
            _sortingState.value is InboxSortingState.PausedDefaultSmsRoleLost
        ) {
            startInitialSortIfAuthorized()
        } else {
            refreshInboxIfAuthorized()
        }
    }

    override fun startInitialSortIfAuthorized() {
        if (!accessGuard.canReadHistoricalTelephony()) {
            syncAuthorizationState()
            return
        }
        if (indexingScheduler !== NoOpInboxIndexingScheduler) {
            indexingScheduler.enqueueOrResumeIndexing()
            return
        }
        if (activeSortJob?.isActive == true) return

        activeSortJob = scope.launch {
            _sortingState.value = InboxSortingState.SortingInBackground(
                processedMessages = 0,
                totalMessages = 0,
            )
            if (!accessGuard.canReadHistoricalTelephony()) {
                syncAuthorizationState()
                return@launch
            }
            val total = inboxCounter.countInboxMessagesReadOnly()
            if (!accessGuard.canReadHistoricalTelephony()) {
                syncAuthorizationState()
                return@launch
            }
            val loadedThreads = threadLoader.loadThreadsReadOnly { processed, batchTotal ->
                if (accessGuard.canReadHistoricalTelephony()) {
                    _sortingState.value = InboxSortingState.SortingInBackground(
                        processedMessages = processed,
                        totalMessages = batchTotal.coerceAtLeast(total),
                    )
                }
            }
            if (!accessGuard.canReadHistoricalTelephony()) {
                syncAuthorizationState()
                return@launch
            }
            _threads.value = loadedThreads
            _sortingState.value = InboxSortingState.SortingInBackground(
                processedMessages = total,
                totalMessages = total,
            )
            _sortingState.value = InboxSortingState.UpToDate(categorizedMessages = total)
        }
    }

    override fun refreshInboxIfAuthorized() {
        if (!accessGuard.canReadHistoricalTelephony()) {
            indexingScheduler.cancelIndexing()
            return
        }
        if (indexingScheduler !== NoOpInboxIndexingScheduler) {
            indexingScheduler.enqueueOrResumeIndexing()
            return
        }
        if (activeSortJob?.isActive == true) return
        activeSortJob = scope.launch {
            if (!accessGuard.canReadHistoricalTelephony()) {
                syncAuthorizationState()
                return@launch
            }
            val total = inboxCounter.countInboxMessagesReadOnly()
            val loadedThreads = threadLoader.loadThreadsReadOnly()
            if (!accessGuard.canReadHistoricalTelephony()) {
                syncAuthorizationState()
                return@launch
            }
            _threads.value = loadedThreads
            _sortingState.value = InboxSortingState.UpToDate(categorizedMessages = total)
        }
    }
}
