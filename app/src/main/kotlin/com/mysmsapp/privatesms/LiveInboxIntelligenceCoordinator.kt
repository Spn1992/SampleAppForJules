package com.mysmsapp.privatesms

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.ExtractedOtp
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.ReminderCategory
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.ThreadSmartTag
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.telephony.RawTelephonyMessage
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxThreadLoader
import com.mysmsapp.privatesms.core.telephony.TelephonyMessageIngestionHook
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicOtpExtractor
import com.mysmsapp.privatesms.intelligence.extractors.SmartReminderExtractor
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates the live Android Telephony -> SQLCipher intelligence pipeline strictly on-device:
 * - Evaluates batched Telephony SMS/MMS messages through [ScopedInboxRepository] (`JointSmsScorer`,
 *   `ScamSignalDetector`, scoped Move rules, and Passbook gating).
 * - Extracts active OTPs via [DeterministicOtpExtractor] with explicit-tap sensitive clipboard copy.
 * - Extracts multi-domain reminders via [SmartReminderExtractor] and enriches inbox threads with
 *   real categories, smart tags (`Passbook`, `Reminder`, `Bill`, `OTP`), and phishing banners.
 * - Feeds live [SmsMessageRecord] snapshots into `PassbookViewModel` and SQLCipher FTS search.
 */
@Singleton
class LiveInboxIntelligenceCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scopedInboxRepository: ScopedInboxRepository,
    private val offlinePassbookRepository: OfflinePassbookRepository,
    private val threadLoader: TelephonyInboxThreadLoader,
    private val smsTransportGateway: SmsTransportGateway,
    private val accessGuard: TelephonyAccessGuard,
) : TelephonyMessageIngestionHook {

    private val otpExtractor = DeterministicOtpExtractor()
    private val smartReminderExtractor = SmartReminderExtractor()

    private val evaluatedByMessageId = ConcurrentHashMap<String, EvaluatedSmsMessage>()
    private val rawByThreadKey = ConcurrentHashMap<String, List<RawTelephonyMessage>>()
    private val rawRowIdByMessageId = ConcurrentHashMap<String, Long>()

    private val _recentOtps = MutableStateFlow<List<ExtractedOtp>>(emptyList())
    val recentOtps: StateFlow<List<ExtractedOtp>> = _recentOtps.asStateFlow()

    private val _liveMessages = MutableStateFlow<List<PassbookSmsRecord>>(emptyList())
    val liveMessages: StateFlow<List<PassbookSmsRecord>> = _liveMessages.asStateFlow()

    private val _threadVersion = MutableStateFlow(0L)
    val threadVersion: StateFlow<Long> = _threadVersion.asStateFlow()

    override suspend fun onBatchIngested(batch: List<RawTelephonyMessage>) {
        if (batch.isEmpty()) return
        val incomingBatch = batch.map { raw ->
            rawRowIdByMessageId[raw.stableMessageId] = raw.rowId
            raw.toIncomingSms()
        }
        val evaluated = scopedInboxRepository.evaluateAndPersistBatch(incomingBatch)
        for (item in evaluated) {
            evaluatedByMessageId[item.sms.messageId] = item
        }
    }

    override suspend fun onIngestionCompleted(
        allMessages: List<RawTelephonyMessage>,
        baseThreads: List<InboxThreadSummary>,
    ): List<InboxThreadSummary> {
        val nowMs = System.currentTimeMillis()
        val grouped = allMessages.groupBy { it.groupingKey }
        rawByThreadKey.clear()
        rawByThreadKey.putAll(grouped)

        val allIncoming = allMessages.map { raw ->
            rawRowIdByMessageId[raw.stableMessageId] = raw.rowId
            raw.toIncomingSms()
        }

        // Ensure any message not yet evaluated (e.g. if batch callback was bypassed) is evaluated.
        val missing = allIncoming.filter { !evaluatedByMessageId.containsKey(it.messageId) }
        if (missing.isNotEmpty()) {
            scopedInboxRepository.evaluateAndPersistBatch(missing).forEach { item ->
                evaluatedByMessageId[item.sms.messageId] = item
            }
        }

        val smsRecords = allMessages.map { raw ->
            val evaluated = evaluatedByMessageId[raw.stableMessageId]
            PassbookSmsRecord(
                smsId = raw.stableMessageId,
                senderAddress = raw.sender,
                body = raw.body,
                timestampEpochMillis = raw.timestampEpochMs,
                simSlot = if (raw.subId >= 0) (raw.subId % 2) + 1 else 1,
                category = evaluated?.decision?.category?.displayName ?: "Transactions",
            )
        }
        _liveMessages.value = smsRecords

        val recentOtpList = otpExtractor.extractRecentDeduplicated(
            messages = allIncoming,
            nowEpochMs = nowMs,
            rawRowIdByMessageId = rawRowIdByMessageId,
        )
        _recentOtps.value = recentOtpList

        val remindersBySmsId = smartReminderExtractor
            .extractAll(smsRecords)
            .associateBy { it.sourceSmsId }

        val enrichedThreads = baseThreads.map { thread ->
            val threadRawMessages = grouped[thread.threadKey].orEmpty()
            val threadEvaluated = threadRawMessages.mapNotNull { evaluatedByMessageId[it.stableMessageId] }
            val latestEvaluated = threadEvaluated.maxByOrNull { it.sms.timestampEpochMs }

            val hasPassbook = threadEvaluated.any { it.financialTransaction != null }
            val threadReminders = threadRawMessages.mapNotNull { remindersBySmsId[it.stableMessageId] }
            val hasBill = threadReminders.any {
                it.category == ReminderCategory.BILL || it.category == ReminderCategory.AUTOPAY
            }
            val hasOtherReminder = threadReminders.any {
                it.category != ReminderCategory.BILL && it.category != ReminderCategory.AUTOPAY
            }
            val isOtpThread = latestEvaluated?.decision?.labels?.contains(MessageLabel.OTP) == true ||
                threadRawMessages.any { raw ->
                    otpExtractor.extract(raw.toIncomingSms(), raw.rowId) != null
                }

            val tags = buildList {
                if (hasPassbook) add(ThreadSmartTag.PASSBOOK)
                if (hasBill) add(ThreadSmartTag.BILL)
                if (hasOtherReminder) add(ThreadSmartTag.REMINDER)
                if (isOtpThread) add(ThreadSmartTag.OTP)
            }

            val activePhishing = threadEvaluated
                .sortedByDescending { it.sms.timestampEpochMs }
                .firstNotNullOfOrNull { it.decision.phishingBanner }

            thread.copy(
                category = latestEvaluated?.decision?.category ?: thread.category,
                isOtp = isOtpThread,
                smartTags = tags,
                phishingWarningTitle = activePhishing?.title,
                phishingWarningDescription = activePhishing?.description,
                latestMessageId = latestEvaluated?.sms?.messageId,
            )
        }

        _threadVersion.value = _threadVersion.value + 1L
        return enrichedThreads
    }

    fun getThreadMessages(threadKey: String): Pair<TraiHeaderInfo, List<EvaluatedSmsMessage>> {
        val rawList = rawByThreadKey[threadKey].orEmpty().sortedBy { it.timestampEpochMs }
        val evaluatedList = rawList.mapNotNull { evaluatedByMessageId[it.stableMessageId] }
        val sender = rawList.lastOrNull()?.sender
            ?: evaluatedList.lastOrNull()?.sms?.sender
            ?: threadKey.removePrefix("sender:")
        return TraiHeaderParser.parse(sender) to evaluatedList
    }

    suspend fun applyScopedMove(
        threadKey: String,
        anchorSms: IncomingSms,
        targetCategory: SmsCategory,
        scope: RuleScope,
    ) {
        scopedInboxRepository.applyMoveDecision(
            anchorSms = anchorSms,
            targetCategory = targetCategory,
            scope = scope,
        )
        reEvaluateThread(threadKey)
    }

    suspend fun deleteScopedRule(
        threadKey: String,
        ruleId: String,
    ) {
        scopedInboxRepository.deleteScopedRule(ruleId)
        reEvaluateThread(threadKey)
    }

    private suspend fun reEvaluateThread(threadKey: String) {
        val rawList = rawByThreadKey[threadKey].orEmpty()
        if (rawList.isEmpty()) return
        val incoming = rawList.map { it.toIncomingSms() }
        scopedInboxRepository.evaluateAndPersistBatch(incoming).forEach { item ->
            evaluatedByMessageId[item.sms.messageId] = item
        }
        _threadVersion.value = _threadVersion.value + 1L
    }

    /**
     * Executes an offline SQLCipher FTS4 search. Never logs the query.
     */
    suspend fun searchOfflineFts(query: String): List<PassbookSmsRecord> {
        return offlinePassbookRepository.searchMessagesFts(query)
    }

    /**
     * Copies an OTP to the Android clipboard ONLY upon explicit user tap, marking the clip as
     * sensitive on API 33+ (`ClipDescription.EXTRA_IS_SENSITIVE`). Never auto-copies.
     */
    suspend fun copyOtpToClipboard(
        otp: ExtractedOtp,
        deleteAfterCopy: Boolean,
    ): Boolean {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        val clip = ClipData.newPlainText("OTP", otp.code)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard.setPrimaryClip(clip)

        if (deleteAfterCopy) {
            val rowId = otp.rawSmsRowId
            if (rowId != null) {
                threadLoader.deleteSmsByIdIfAuthorized(rowId)
            }
            _recentOtps.value = _recentOtps.value.filterNot { it.messageId == otp.messageId }
        }
        return true
    }

    /**
     * Copies a verified URL after explicit user confirmation in the Link Confirmation Dialog.
     */
    fun copyUrlToClipboard(url: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("Link", url))
    }

    fun sendReply(recipient: String, body: String): Boolean {
        if (recipient.isBlank() || body.isBlank()) return false
        if (!accessGuard.canAcceptInboundCustody()) return false
        return runCatching {
            smsTransportGateway.sendTextSms(
                subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                destinationAddress = recipient,
                body = body,
                sentIntent = null,
            )
            true
        }.getOrDefault(false)
    }

    private fun RawTelephonyMessage.toIncomingSms(): IncomingSms = IncomingSms(
        messageId = stableMessageId,
        sender = sender,
        body = body,
        timestampEpochMs = timestampEpochMs,
        formattedTime = formatMessageTime(timestampEpochMs),
    )

    companion object {
        private val TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("h:mm a", Locale.US)

        internal fun formatMessageTime(timestampEpochMs: Long): String {
            if (timestampEpochMs <= 0L) return ""
            return runCatching {
                Instant.ofEpochMilli(timestampEpochMs)
                    .atZone(ZoneId.systemDefault())
                    .toLocalTime()
                    .format(TIME_FORMATTER)
            }.getOrDefault("")
        }
    }
}
