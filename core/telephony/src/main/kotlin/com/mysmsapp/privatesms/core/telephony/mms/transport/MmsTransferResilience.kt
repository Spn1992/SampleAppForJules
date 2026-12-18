package com.mysmsapp.privatesms.core.telephony.mms.transport

import android.content.ContentUris
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleDao
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.OtpNotificationMetadata
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.custody.DirectBootGuard
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.evaluateInboundSmsSafetySuspend
import com.mysmsapp.privatesms.core.telephony.custody.isThreadOrSenderMutedSuspend
import com.mysmsapp.privatesms.core.telephony.custody.resolveQuarantineSmsId
import com.mysmsapp.privatesms.core.telephony.custody.routeUnknownSenderMessageToQuarantineSuspend
import com.mysmsapp.privatesms.core.telephony.custody.shouldQuarantineUnknownSenderSuspend
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsTransferRow
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Classifies an in-flight MMS carrier transfer without carrying any PII.
 */
enum class MmsTransferKind {
    OUTBOUND_SEND,
    OUTBOUND_ACK,
    INBOUND_DOWNLOAD,
}

/**
 * Strictly PII-free metadata persisted across process death (via `PendingIntent` extras and
 * [MmsTransferJournal]) so `MmsTransferResultReceiver` and `DefaultMmsTransportCoordinator`
 * can complete or clean up transfers after Android kills the app process.
 *
 * Security invariant: NEVER store phone numbers, message bodies, carrier `contentLocation` URLs,
 * or `transactionId` values in this model.
 */
data class MmsTransferMetadata(
    val transferId: String,
    val kind: MmsTransferKind,
    val slotId: String,
    val mmsId: Long,
    val subscriptionId: Int,
    val sendAckOnDownload: Boolean = false,
    val createdAtEpochMs: Long = 0L,
)

/**
 * Lightweight, strictly PII-free persistence store for in-flight MMS transfers.
 * Avoids requiring a Room schema migration in `:core:database`.
 */
interface MmsTransferJournal {
    fun record(metadata: MmsTransferMetadata)

    fun find(transferId: String): MmsTransferMetadata?

    fun remove(transferId: String): MmsTransferMetadata?

    fun listOlderThan(cutoffEpochMs: Long): List<MmsTransferMetadata>

    fun listAll(): List<MmsTransferMetadata>

    fun clearAll() = Unit
}

/**
 * `SharedPreferences`-backed [MmsTransferJournal] storing strictly PII-free transfer identifiers
 * (`transferId`, `kind`, `slotId`, `mmsId`, `subscriptionId`, `sendAckOnDownload`, `createdAtEpochMs`).
 */
@Singleton
class SharedPreferencesMmsTransferJournal
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : MmsTransferJournal {
        private val prefs: SharedPreferences by lazy {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }

        init {
            val weakSelf = WeakReference(this)
            DatabaseDataErasureNotifier.registerListener {
                weakSelf.get()?.clearAll()
            }
        }

        override fun record(metadata: MmsTransferMetadata) {
            if (metadata.transferId.isBlank() || metadata.slotId.isBlank()) return
            prefs
                .edit()
                .putString(keyFor(metadata.transferId), encode(metadata))
                .apply()
        }

        override fun find(transferId: String): MmsTransferMetadata? {
            if (transferId.isBlank()) return null
            val raw = prefs.getString(keyFor(transferId), null) ?: return null
            return decode(transferId, raw)
        }

        override fun remove(transferId: String): MmsTransferMetadata? {
            if (transferId.isBlank()) return null
            val key = keyFor(transferId)
            val existing = prefs.getString(key, null)?.let { decode(transferId, it) }
            prefs.edit().remove(key).apply()
            return existing
        }

        override fun listOlderThan(cutoffEpochMs: Long): List<MmsTransferMetadata> =
            listAll().filter { entry ->
                entry.createdAtEpochMs <= cutoffEpochMs
            }

        override fun listAll(): List<MmsTransferMetadata> =
            prefs.all.entries.mapNotNull { (key, value) ->
                if (!key.startsWith(ENTRY_KEY_PREFIX)) return@mapNotNull null
                val transferId = key.removePrefix(ENTRY_KEY_PREFIX)
                val raw = value as? String ?: return@mapNotNull null
                decode(transferId, raw)
            }

        override fun clearAll() {
            runCatching {
                prefs.edit().clear().commit()
            }
        }

        private fun keyFor(transferId: String): String = "$ENTRY_KEY_PREFIX$transferId"

        private fun encode(metadata: MmsTransferMetadata): String =
            listOf(
                metadata.kind.name,
                metadata.slotId,
                metadata.mmsId.toString(),
                metadata.subscriptionId.toString(),
                if (metadata.sendAckOnDownload) "1" else "0",
                metadata.createdAtEpochMs.toString(),
            ).joinToString(FIELD_DELIMITER)

        private fun decode(
            transferId: String,
            raw: String,
        ): MmsTransferMetadata? {
            val parts = raw.split(FIELD_DELIMITER)
            if (parts.size < EXPECTED_FIELD_COUNT) return null
            val kind = runCatching { MmsTransferKind.valueOf(parts[0]) }.getOrNull() ?: return null
            val slotId = parts[1].takeIf { it.isNotBlank() } ?: return null
            val mmsId = parts[2].toLongOrNull() ?: return null
            val subscriptionId = parts[3].toIntOrNull() ?: return null
            val sendAckOnDownload = parts[4] == "1"
            val createdAtEpochMs = parts[5].toLongOrNull() ?: 0L
            return MmsTransferMetadata(
                transferId = transferId,
                kind = kind,
                slotId = slotId,
                mmsId = mmsId,
                subscriptionId = subscriptionId,
                sendAckOnDownload = sendAckOnDownload,
                createdAtEpochMs = createdAtEpochMs,
            )
        }

        companion object {
            const val PREFS_NAME: String = "privatesms_mms_transfer_journal"
            private const val ENTRY_KEY_PREFIX: String = "tx_"
            private const val FIELD_DELIMITER: String = "|"
            private const val EXPECTED_FIELD_COUNT: Int = 6
        }
    }

data class InboundMmsCompletedEvent(
    val mmsId: Long,
    val mmsUri: Uri,
    val subscriptionId: Int,
    val threadId: Long?,
    val senderAddress: String?,
    val subject: String?,
    val textSnippet: String?,
    val receivedAtEpochMs: Long,
)

data class InboundMmsDeferredEvent(
    val mmsId: Long,
    val mmsUri: Uri,
    val subscriptionId: Int,
    val threadId: Long?,
    val senderAddress: String?,
    val subject: String?,
    val receivedAtEpochMs: Long,
)

data class InboundMmsDownloadFailedEvent(
    val mmsId: Long,
    val mmsUri: Uri,
    val subscriptionId: Int,
    val threadId: Long?,
    val senderAddress: String?,
    val subject: String?,
    val error: MmsUiErrorState,
    val occurredAtEpochMs: Long,
)

data class OutboundMmsFailedEvent(
    val mmsId: Long,
    val mmsUri: Uri,
    val subscriptionId: Int,
    val recipientSummary: String,
    val error: MmsUiErrorState,
)

/**
 * Post-completion and failure callbacks invoked by [DefaultMmsTransportCoordinator] after
 * persisting MMS outcomes to `Telephony.Mms`.
 */
interface MmsTransferLifecycleHooks {
    fun onInboundMmsCompleted(event: InboundMmsCompletedEvent) = Unit

    suspend fun onInboundMmsCompletedSuspend(event: InboundMmsCompletedEvent) = onInboundMmsCompleted(event)

    fun onInboundMmsDeferred(event: InboundMmsDeferredEvent) = Unit

    suspend fun onInboundMmsDeferredSuspend(event: InboundMmsDeferredEvent) = onInboundMmsDeferred(event)

    fun onInboundMmsDownloadFailed(event: InboundMmsDownloadFailedEvent) = Unit

    suspend fun onInboundMmsDownloadFailedSuspend(event: InboundMmsDownloadFailedEvent) = onInboundMmsDownloadFailed(event)

    fun onOutboundMmsFailed(event: OutboundMmsFailedEvent) = Unit
}

object NoOpMmsTransferLifecycleHooks : MmsTransferLifecycleHooks

/**
 * Default production implementation of [MmsTransferLifecycleHooks] matching
 * `InboundMmsPersistenceHandler` semantics: vault sync/reconciliation, privacy-filtered
 * notifications, failed-message alerts, and debounced inbox refresh.
 */
@Singleton
@Suppress("LongParameterList", "TooManyFunctions")
class DefaultMmsTransferLifecycleHooks private constructor(
    private val context: Context?,
    private val notificationDispatcher: SmsNotificationDispatcher,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val notificationPrivacyFilterProvider: (() -> MessageNotificationPrivacyFilter?)?,
    private val notificationAllowPredicate: (suspend (threadId: Long?, senderAddress: String?, providerMessageUri: String?) -> Boolean)?,
    private val telephonySyncReconcilerProvider: (() -> TelephonySyncReconciler?)?,
    private val contactsResolver: ContactsResolver,
    private val smsScorer: JointSmsScorer,
    private val scamDetector: ScamSignalBoundary,
    private val preferenceReader: TelephonyMetadataPreferenceReader,
    private val passbookDaoProvider: (() -> PassbookDao?)?,
    private val threadTriageStateDaoProvider: (() -> ThreadTriageStateDao?)?,
    private val scopedMoveRuleDaoProvider: (() -> ScopedMoveRuleDao?)?,
    private val keywordSortingRuleDaoProvider: (() -> KeywordSortingRuleDao?)?,
    private val singleMessageOverrideDaoProvider: (() -> SingleMessageOverrideDao?)?,
    private val trustedSenderDaoProvider: (() -> TrustedSenderDao?)?,
    private val isUserUnlocked: () -> Boolean,
    private val hookDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MmsTransferLifecycleHooks {
    private val legacyHookScope =
        CoroutineScope(SupervisorJob() + hookDispatcher + CoroutineExceptionHandler { _, _ -> })

    @Inject
    constructor(
        @ApplicationContext context: Context,
        notificationDispatcher: SmsNotificationDispatcher,
        backgroundInboxSorter: BackgroundInboxSorter,
        notificationPrivacyFilter: Lazy<MessageNotificationPrivacyFilter>,
        telephonySyncReconciler: Lazy<TelephonySyncReconciler>,
        contactsResolver: ContactsResolver,
        scamDetector: DeterministicScamDetector,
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
        notificationAllowPredicate = null,
        telephonySyncReconcilerProvider = { telephonySyncReconciler.get() },
        contactsResolver = contactsResolver,
        smsScorer = JointSmsScorer(),
        scamDetector = scamDetector,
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
        notificationDispatcher: SmsNotificationDispatcher,
        backgroundInboxSorter: BackgroundInboxSorter,
        notificationPrivacyFilter: MessageNotificationPrivacyFilter? = null,
        telephonySyncReconciler: TelephonySyncReconciler? = null,
        contactsResolver: ContactsResolver = EmptyContactsResolver,
        smsScorer: JointSmsScorer = JointSmsScorer(),
        notificationAllowPredicate: (suspend (threadId: Long?, senderAddress: String?, providerMessageUri: String?) -> Boolean)? = null,
        preferenceReader: TelephonyMetadataPreferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
        scamDetector: ScamSignalBoundary = DeterministicScamDetector(),
        passbookDao: PassbookDao? = null,
        threadTriageStateDao: ThreadTriageStateDao? = null,
        scopedMoveRuleDao: ScopedMoveRuleDao? = null,
        keywordSortingRuleDao: KeywordSortingRuleDao? = null,
        trustedSenderDao: TrustedSenderDao? = null,
        singleMessageOverrideDao: SingleMessageOverrideDao? = null,
        isUserUnlocked: () -> Boolean = { true },
        hookDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        context = null,
        notificationDispatcher = notificationDispatcher,
        backgroundInboxSorter = backgroundInboxSorter,
        notificationPrivacyFilterProvider = notificationPrivacyFilter?.let { filter -> { filter } },
        notificationAllowPredicate = notificationAllowPredicate,
        telephonySyncReconcilerProvider = telephonySyncReconciler?.let { reconciler -> { reconciler } },
        contactsResolver = contactsResolver,
        smsScorer = smsScorer,
        scamDetector = scamDetector,
        preferenceReader = preferenceReader,
        passbookDaoProvider = passbookDao?.let { dao -> { dao } },
        threadTriageStateDaoProvider = threadTriageStateDao?.let { dao -> { dao } },
        scopedMoveRuleDaoProvider = scopedMoveRuleDao?.let { dao -> { dao } },
        keywordSortingRuleDaoProvider = keywordSortingRuleDao?.let { dao -> { dao } },
        singleMessageOverrideDaoProvider = singleMessageOverrideDao?.let { dao -> { dao } },
        trustedSenderDaoProvider = trustedSenderDao?.let { dao -> { dao } },
        isUserUnlocked = isUserUnlocked,
        hookDispatcher = hookDispatcher,
    )

    override fun onInboundMmsCompleted(event: InboundMmsCompletedEvent) {
        legacyHookScope.launch {
            onInboundMmsCompletedSuspend(event)
        }
    }

    override suspend fun onInboundMmsCompletedSuspend(event: InboundMmsCompletedEvent) {
        reconcileVaultSafelySuspend(event.mmsUri)
        val previewText = event.textSnippet ?: event.subject.orEmpty()
        val isQuarantined =
            quarantineUnknownSenderIfNeededSuspend(
                mmsUri = event.mmsUri,
                senderAddress = event.senderAddress,
                previewBody = previewText,
                threadId = event.threadId,
                receivedAtEpochMs = event.receivedAtEpochMs,
            )
        val allowNotification =
            !isQuarantined &&
                shouldPostInboundNotificationSuspend(
                    threadId = event.threadId,
                    senderAddress = event.senderAddress,
                    mmsUri = event.mmsUri,
                    messageBody = previewText,
                )
        if (allowNotification) {
            dispatchInboundMmsNotificationSuspend(
                InboundNotificationPayload(
                    mmsUri = event.mmsUri,
                    sender = event.senderAddress,
                    subject = event.subject,
                    previewText = previewText,
                    retryableDownloadPending = false,
                    subId = event.subscriptionId,
                    threadId = event.threadId,
                    timestampEpochMs = event.receivedAtEpochMs,
                ),
            )
        }
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
    }

    override fun onInboundMmsDeferred(event: InboundMmsDeferredEvent) {
        legacyHookScope.launch {
            onInboundMmsDeferredSuspend(event)
        }
    }

    override suspend fun onInboundMmsDeferredSuspend(event: InboundMmsDeferredEvent) {
        reconcileVaultSafelySuspend(event.mmsUri)
        val previewText = event.subject.orEmpty()
        val isQuarantined =
            quarantineUnknownSenderIfNeededSuspend(
                mmsUri = event.mmsUri,
                senderAddress = event.senderAddress,
                previewBody = previewText,
                threadId = event.threadId,
                receivedAtEpochMs = event.receivedAtEpochMs,
            )
        val allowNotification =
            !isQuarantined &&
                shouldPostInboundNotificationSuspend(
                    threadId = event.threadId,
                    senderAddress = event.senderAddress,
                    mmsUri = event.mmsUri,
                    messageBody = previewText,
                )
        if (allowNotification) {
            dispatchInboundMmsNotificationSuspend(
                InboundNotificationPayload(
                    mmsUri = event.mmsUri,
                    sender = event.senderAddress,
                    subject = event.subject,
                    previewText = previewText,
                    retryableDownloadPending = true,
                    subId = event.subscriptionId,
                    threadId = event.threadId,
                    timestampEpochMs = event.receivedAtEpochMs,
                ),
            )
        }
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
    }

    override fun onInboundMmsDownloadFailed(event: InboundMmsDownloadFailedEvent) {
        legacyHookScope.launch {
            onInboundMmsDownloadFailedSuspend(event)
        }
    }

    override suspend fun onInboundMmsDownloadFailedSuspend(event: InboundMmsDownloadFailedEvent) {
        reconcileVaultSafelySuspend(event.mmsUri)
        val previewText = event.subject.orEmpty()
        val isQuarantined =
            quarantineUnknownSenderIfNeededSuspend(
                mmsUri = event.mmsUri,
                senderAddress = event.senderAddress,
                previewBody = previewText,
                threadId = event.threadId,
                receivedAtEpochMs = event.occurredAtEpochMs,
            )
        val allowNotification =
            !isQuarantined &&
                shouldPostInboundNotificationSuspend(
                    threadId = event.threadId,
                    senderAddress = event.senderAddress,
                    mmsUri = event.mmsUri,
                    messageBody = previewText,
                )
        if (allowNotification) {
            dispatchInboundMmsNotificationSuspend(
                InboundNotificationPayload(
                    mmsUri = event.mmsUri,
                    sender = event.senderAddress,
                    subject = event.subject,
                    previewText = previewText,
                    retryableDownloadPending = event.error.canRetry,
                    subId = event.subscriptionId,
                    threadId = event.threadId,
                    timestampEpochMs = event.occurredAtEpochMs,
                ),
            )
        }
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
    }

    override fun onOutboundMmsFailed(event: OutboundMmsFailedEvent) {
        runCatching {
            notificationDispatcher.notifyFailedMessage(
                messageUri = event.mmsUri,
                recipient = event.recipientSummary.ifBlank { "MMS recipient" },
            )
        }
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
    }

    private suspend fun quarantineUnknownSenderIfNeededSuspend(
        mmsUri: Uri,
        senderAddress: String?,
        previewBody: String,
        threadId: Long?,
        receivedAtEpochMs: Long,
    ): Boolean {
        val isQuarantined =
            shouldQuarantineUnknownSenderSuspend(
                context = context,
                preferenceReader = preferenceReader,
                contactsResolver = contactsResolver,
                senderAddress = senderAddress,
                trustedSenderDaoProvider = trustedSenderDaoProvider,
            )
        if (!isQuarantined) return false
        val mmsMetaId = resolveQuarantineSmsId(prefix = "mms", uri = mmsUri, fallbackEpochMs = receivedAtEpochMs)
        val evaluation =
            evaluateInboundSmsSafetySuspend(
                scorer = smsScorer,
                scamDetector = scamDetector,
                sms =
                    IncomingSms(
                        messageId = mmsMetaId,
                        sender = senderAddress.orEmpty(),
                        body = previewBody,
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
            sender = senderAddress.orEmpty(),
            previewBody = previewBody,
            threadId = threadId,
            receivedAtEpochMs = receivedAtEpochMs,
            category = evaluation.category ?: SmsCategory.GENERAL,
        )
        return true
    }

    private suspend fun reconcileVaultSafelySuspend(mmsUri: Uri) {
        telephonySyncReconcilerProvider?.let { provider ->
            runCatching {
                provider.invoke()?.let { reconciler ->
                    reconciler.reconcileWithProvider(
                        triggeredUri = mmsUri.toString(),
                        includeHiddenCounts = false,
                    )
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }
        }
    }

    private suspend fun shouldPostInboundNotificationSuspend(
        threadId: Long?,
        senderAddress: String?,
        mmsUri: Uri,
        messageBody: String?,
    ): Boolean {
        if (isThreadOrSenderMutedSuspend(threadTriageStateDaoProvider, threadId, senderAddress, isUserUnlocked)) {
            return false
        }
        return notificationAllowPredicate?.let { predicate ->
            runCatching {
                predicate(threadId, senderAddress, mmsUri.toString())
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrDefault(false)
        } ?: notificationPrivacyFilterProvider?.let { provider ->
            runCatching {
                provider.invoke()?.let { filter ->
                    filter.shouldPostIncomingNotification(
                        threadId = threadId,
                        senderAddress = senderAddress,
                        providerMessageUri = mmsUri.toString(),
                        messageBody = messageBody,
                    )
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrNull()
        } ?: false
    }

    private suspend fun dispatchInboundMmsNotificationSuspend(payload: InboundNotificationPayload) {
        val resolvedContact =
            payload.sender?.takeIf { it.isNotBlank() }?.let { address ->
                runCatching {
                    if (contactsResolver.hasReadContactsPermission()) {
                        contactsResolver.lookupByPhoneNumber(address)
                    } else {
                        null
                    }
                }.getOrNull()
            }
        val senderDisplayName = resolvedContact?.displayName?.trim()?.takeIf { it.isNotEmpty() }
        val evaluation =
            evaluateInboundSmsSafetySuspend(
                scorer = smsScorer,
                scamDetector = scamDetector,
                sms =
                    IncomingSms(
                        messageId = payload.mmsUri.toString(),
                        sender = payload.sender.orEmpty(),
                        body = payload.previewText,
                        timestampEpochMs = payload.timestampEpochMs,
                        isSavedContact = resolvedContact != null,
                    ),
                scopedMoveRuleDaoProvider = scopedMoveRuleDaoProvider,
                keywordSortingRuleDaoProvider = keywordSortingRuleDaoProvider,
                singleMessageOverrideDaoProvider = singleMessageOverrideDaoProvider,
                isUserUnlocked = isUserUnlocked,
            )
        runCatching {
            val otpMetadata =
                OtpNotificationMetadata(
                    clipboardAutoClearSeconds = preferenceReader.getOtpClipboardAutoClearSecondsSuspend(),
                    receivedAtEpochMs = payload.timestampEpochMs,
                )
            notificationDispatcher.notifyIncomingMmsSuspend(
                mmsUri = payload.mmsUri,
                sender = payload.sender,
                subject = payload.subject,
                retryableDownloadPending = payload.retryableDownloadPending,
                subId = payload.subId,
                threadId = payload.threadId,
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
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
    }

    private data class InboundNotificationPayload(
        val mmsUri: Uri,
        val sender: String?,
        val subject: String?,
        val previewText: String,
        val retryableDownloadPending: Boolean,
        val subId: Int,
        val threadId: Long?,
        val timestampEpochMs: Long,
    )
}

internal object MmsTransferHookDispatcher {
    @Suppress("LongParameterList")
    fun dispatchInboundCompleted(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
        persistedMmsId: Long,
        retrieveConf: RetrieveConfPdu,
        subscriptionId: Int,
        receivedAtEpochMs: Long,
    ) {
        val event =
            buildInboundCompletedEvent(
                persistenceAdapter = persistenceAdapter,
                persistedMmsId = persistedMmsId,
                retrieveConf = retrieveConf,
                subscriptionId = subscriptionId,
                receivedAtEpochMs = receivedAtEpochMs,
            )
        runCatching { lifecycleHooks.onInboundMmsCompleted(event) }
    }

    @Suppress("LongParameterList")
    suspend fun dispatchInboundCompletedSuspend(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
        persistedMmsId: Long,
        retrieveConf: RetrieveConfPdu,
        subscriptionId: Int,
        receivedAtEpochMs: Long,
    ) {
        val event =
            buildInboundCompletedEvent(
                persistenceAdapter = persistenceAdapter,
                persistedMmsId = persistedMmsId,
                retrieveConf = retrieveConf,
                subscriptionId = subscriptionId,
                receivedAtEpochMs = receivedAtEpochMs,
            )
        runCatching { lifecycleHooks.onInboundMmsCompletedSuspend(event) }
            .onFailure { throwable -> if (throwable is CancellationException) throw throwable }
    }

    @Suppress("LongParameterList")
    fun dispatchInboundDeferred(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
        notificationMmsId: Long,
        notificationInd: NotificationIndPdu,
        subscriptionId: Int,
        receivedAtEpochMs: Long,
    ) {
        val event =
            buildInboundDeferredEvent(
                persistenceAdapter = persistenceAdapter,
                notificationMmsId = notificationMmsId,
                notificationInd = notificationInd,
                subscriptionId = subscriptionId,
                receivedAtEpochMs = receivedAtEpochMs,
            )
        runCatching { lifecycleHooks.onInboundMmsDeferred(event) }
    }

    @Suppress("LongParameterList")
    suspend fun dispatchInboundDeferredSuspend(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
        notificationMmsId: Long,
        notificationInd: NotificationIndPdu,
        subscriptionId: Int,
        receivedAtEpochMs: Long,
    ) {
        val event =
            buildInboundDeferredEvent(
                persistenceAdapter = persistenceAdapter,
                notificationMmsId = notificationMmsId,
                notificationInd = notificationInd,
                subscriptionId = subscriptionId,
                receivedAtEpochMs = receivedAtEpochMs,
            )
        runCatching { lifecycleHooks.onInboundMmsDeferredSuspend(event) }
            .onFailure { throwable -> if (throwable is CancellationException) throw throwable }
    }

    @Suppress("LongParameterList")
    fun dispatchInboundDownloadFailed(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
        occurredAtEpochMs: Long,
        notificationMmsId: Long,
        subscriptionId: Int,
        error: MmsUiErrorState,
        notificationRow: PersistedMmsTransferRow?,
    ) {
        val event =
            buildInboundDownloadFailedEvent(
                persistenceAdapter = persistenceAdapter,
                occurredAtEpochMs = occurredAtEpochMs,
                notificationMmsId = notificationMmsId,
                subscriptionId = subscriptionId,
                error = error,
                notificationRow = notificationRow,
            )
        runCatching { lifecycleHooks.onInboundMmsDownloadFailed(event) }
    }

    @Suppress("LongParameterList")
    suspend fun dispatchInboundDownloadFailedSuspend(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
        occurredAtEpochMs: Long,
        notificationMmsId: Long,
        subscriptionId: Int,
        error: MmsUiErrorState,
        notificationRow: PersistedMmsTransferRow?,
    ) {
        val event =
            buildInboundDownloadFailedEvent(
                persistenceAdapter = persistenceAdapter,
                occurredAtEpochMs = occurredAtEpochMs,
                notificationMmsId = notificationMmsId,
                subscriptionId = subscriptionId,
                error = error,
                notificationRow = notificationRow,
            )
        runCatching { lifecycleHooks.onInboundMmsDownloadFailedSuspend(event) }
            .onFailure { throwable -> if (throwable is CancellationException) throw throwable }
    }

    fun dispatchOutboundFailed(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
        mmsId: Long,
        subscriptionId: Int,
        error: MmsUiErrorState,
    ) {
        val persistedRow =
            if (mmsId > 0L) {
                runCatching { persistenceAdapter.readTransferRowForCustody(mmsId) }.getOrNull()
            } else {
                null
            }
        val recipientSummary = persistedRow?.recipientAddresses?.joinToString(", ").orEmpty()
        val event =
            OutboundMmsFailedEvent(
                mmsId = mmsId,
                mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId.coerceAtLeast(0L)),
                subscriptionId = subscriptionId,
                recipientSummary = recipientSummary,
                error = error,
            )
        runCatching { lifecycleHooks.onOutboundMmsFailed(event) }
    }

    private fun buildInboundCompletedEvent(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        persistedMmsId: Long,
        retrieveConf: RetrieveConfPdu,
        subscriptionId: Int,
        receivedAtEpochMs: Long,
    ): InboundMmsCompletedEvent {
        val persistedRow = runCatching { persistenceAdapter.readTransferRowForCustody(persistedMmsId) }.getOrNull()
        val textPreview =
            retrieveConf.parts
                .firstOrNull { it.contentType.equals("text/plain", ignoreCase = true) }
                ?.decodeTextPayload()
        return InboundMmsCompletedEvent(
            mmsId = persistedMmsId,
            mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, persistedMmsId),
            subscriptionId = subscriptionId,
            threadId = persistedRow?.threadId?.takeIf { it > 0L },
            senderAddress = retrieveConf.from?.address ?: persistedRow?.senderAddress,
            subject = retrieveConf.subject?.text ?: persistedRow?.subject,
            textSnippet = textPreview,
            receivedAtEpochMs = receivedAtEpochMs,
        )
    }

    private fun buildInboundDeferredEvent(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        notificationMmsId: Long,
        notificationInd: NotificationIndPdu,
        subscriptionId: Int,
        receivedAtEpochMs: Long,
    ): InboundMmsDeferredEvent {
        val persistedRow =
            if (notificationMmsId > 0L) {
                runCatching { persistenceAdapter.readTransferRowForCustody(notificationMmsId) }.getOrNull()
            } else {
                null
            }
        return InboundMmsDeferredEvent(
            mmsId = notificationMmsId,
            mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, notificationMmsId.coerceAtLeast(0L)),
            subscriptionId = subscriptionId,
            threadId = persistedRow?.threadId?.takeIf { it > 0L },
            senderAddress = notificationInd.from?.address ?: persistedRow?.senderAddress,
            subject = notificationInd.subject?.text ?: persistedRow?.subject,
            receivedAtEpochMs = receivedAtEpochMs,
        )
    }

    @Suppress("LongParameterList")
    private fun buildInboundDownloadFailedEvent(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        occurredAtEpochMs: Long,
        notificationMmsId: Long,
        subscriptionId: Int,
        error: MmsUiErrorState,
        notificationRow: PersistedMmsTransferRow?,
    ): InboundMmsDownloadFailedEvent {
        val resolvedRow =
            notificationRow
                ?: if (notificationMmsId > 0L) {
                    runCatching { persistenceAdapter.readTransferRowForCustody(notificationMmsId) }.getOrNull()
                } else {
                    null
                }
        return InboundMmsDownloadFailedEvent(
            mmsId = notificationMmsId,
            mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, notificationMmsId.coerceAtLeast(0L)),
            subscriptionId = subscriptionId,
            threadId = resolvedRow?.threadId?.takeIf { it > 0L },
            senderAddress = resolvedRow?.senderAddress,
            subject = resolvedRow?.subject,
            error = error,
            occurredAtEpochMs = occurredAtEpochMs,
        )
    }
}
