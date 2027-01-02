package com.mysmsapp.privatesms.core.telephony.mms.transport

import android.content.ContentUris
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Telephony
import androidx.core.content.edit
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPostPersistenceRequest
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsTransferRow
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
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
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Classifies an in-flight MMS carrier transfer without carrying any PII.
 */
enum class MmsTransferKind {
    OUTBOUND_SEND,
    VAULT_OUTBOUND_SEND,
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
            prefs.edit {
                putString(keyFor(metadata.transferId), encode(metadata))
            }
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
            prefs.edit { remove(key) }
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
                prefs.edit(commit = true) { clear() }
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
    val isGroupThread: Boolean = false,
)

data class InboundMmsDeferredEvent(
    val mmsId: Long,
    val mmsUri: Uri,
    val subscriptionId: Int,
    val threadId: Long?,
    val senderAddress: String?,
    val subject: String?,
    val receivedAtEpochMs: Long,
    val isGroupThread: Boolean = false,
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
    val isGroupThread: Boolean = false,
)

data class OutboundMmsFailedEvent(
    val mmsId: Long,
    val mmsUri: Uri,
    val subscriptionId: Int,
    val recipientSummary: String,
    val error: MmsUiErrorState,
)

data class OutboundMmsCompletedEvent(
    val mmsId: Long,
    val mmsUri: Uri,
    val subscriptionId: Int,
    val completedAtEpochMs: Long,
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

    fun onOutboundMmsCompleted(event: OutboundMmsCompletedEvent) = Unit

    suspend fun onOutboundMmsCompletedSuspend(event: OutboundMmsCompletedEvent) = onOutboundMmsCompleted(event)

    fun onOutboundMmsFailed(event: OutboundMmsFailedEvent) = Unit

    suspend fun onOutboundMmsFailedSuspend(event: OutboundMmsFailedEvent) = onOutboundMmsFailed(event)
}

object NoOpMmsTransferLifecycleHooks : MmsTransferLifecycleHooks

/**
 * Default production implementation of [MmsTransferLifecycleHooks] matching
 * `InboundMmsPersistenceHandler` semantics: vault sync/reconciliation, privacy-filtered
 * notifications, failed-message alerts, scheduled MMS outcome correlation, and debounced inbox refresh.
 */
@Singleton
class DefaultMmsTransferLifecycleHooks internal constructor(
    private val notificationDispatcher: SmsNotificationDispatcher,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val postPersistenceCoordinator: InboundMessagePostPersistenceCoordinator,
    private val hookDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scheduledSmsRadioDispatcherProvider: Provider<ScheduledSmsRadioDispatcher>? = null,
) : MmsTransferLifecycleHooks {
    private val legacyHookScope =
        CoroutineScope(SupervisorJob() + hookDispatcher + CoroutineExceptionHandler { _, _ -> })

    @Inject
    internal constructor(
        notificationDispatcher: SmsNotificationDispatcher,
        backgroundInboxSorter: BackgroundInboxSorter,
        postPersistenceCoordinator: InboundMessagePostPersistenceCoordinator,
        scheduledSmsRadioDispatcherProvider: Provider<ScheduledSmsRadioDispatcher>,
    ) : this(
        notificationDispatcher = notificationDispatcher,
        backgroundInboxSorter = backgroundInboxSorter,
        postPersistenceCoordinator = postPersistenceCoordinator,
        hookDispatcher = Dispatchers.IO,
        scheduledSmsRadioDispatcherProvider = scheduledSmsRadioDispatcherProvider,
    )

    override fun onInboundMmsCompleted(event: InboundMmsCompletedEvent) {
        legacyHookScope.launch {
            onInboundMmsCompletedSuspend(event)
        }
    }

    override suspend fun onInboundMmsCompletedSuspend(event: InboundMmsCompletedEvent) {
        postPersistenceCoordinator.processInboundMms(
            InboundMmsPostPersistenceRequest(
                mmsUri = event.mmsUri,
                senderAddress = event.senderAddress,
                subject = event.subject,
                previewText = event.textSnippet ?: event.subject.orEmpty(),
                retryableDownloadPending = false,
                subId = event.subscriptionId,
                threadId = event.threadId,
                receivedAtEpochMs = event.receivedAtEpochMs,
                isGroupThread = event.isGroupThread,
            ),
        )
    }

    override fun onInboundMmsDeferred(event: InboundMmsDeferredEvent) {
        legacyHookScope.launch {
            onInboundMmsDeferredSuspend(event)
        }
    }

    override suspend fun onInboundMmsDeferredSuspend(event: InboundMmsDeferredEvent) {
        postPersistenceCoordinator.processInboundMms(
            InboundMmsPostPersistenceRequest(
                mmsUri = event.mmsUri,
                senderAddress = event.senderAddress,
                subject = event.subject,
                previewText = event.subject.orEmpty(),
                retryableDownloadPending = true,
                subId = event.subscriptionId,
                threadId = event.threadId,
                receivedAtEpochMs = event.receivedAtEpochMs,
                isGroupThread = event.isGroupThread,
            ),
        )
    }

    override fun onInboundMmsDownloadFailed(event: InboundMmsDownloadFailedEvent) {
        legacyHookScope.launch {
            onInboundMmsDownloadFailedSuspend(event)
        }
    }

    override suspend fun onInboundMmsDownloadFailedSuspend(event: InboundMmsDownloadFailedEvent) {
        postPersistenceCoordinator.processInboundMms(
            InboundMmsPostPersistenceRequest(
                mmsUri = event.mmsUri,
                senderAddress = event.senderAddress,
                subject = event.subject,
                previewText = event.subject.orEmpty(),
                retryableDownloadPending = event.error.canRetry,
                subId = event.subscriptionId,
                threadId = event.threadId,
                receivedAtEpochMs = event.occurredAtEpochMs,
                isGroupThread = event.isGroupThread,
            ),
        )
    }

    override fun onOutboundMmsCompleted(event: OutboundMmsCompletedEvent) {
        legacyHookScope.launch {
            onOutboundMmsCompletedSuspend(event)
        }
    }

    override suspend fun onOutboundMmsCompletedSuspend(event: OutboundMmsCompletedEvent) {
        runCatching {
            scheduledSmsRadioDispatcherProvider?.get()?.onMmsTransferOutcome(
                mmsId = event.mmsId,
                succeeded = true,
                failureReason = null,
                nowEpochMillis = event.completedAtEpochMs,
            )
        }.onFailure { throwable -> if (throwable is CancellationException) throw throwable }
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
    }

    override fun onOutboundMmsFailed(event: OutboundMmsFailedEvent) {
        runCatching {
            notificationDispatcher.notifyFailedMessage(
                messageUri = event.mmsUri,
                recipient = event.recipientSummary.ifBlank { "MMS recipient" },
            )
        }
        legacyHookScope.launch {
            runCatching {
                scheduledSmsRadioDispatcherProvider?.get()?.onMmsTransferOutcome(
                    mmsId = event.mmsId,
                    succeeded = false,
                    failureReason = event.error.userMessage,
                )
            }.onFailure { throwable -> if (throwable is CancellationException) throw throwable }
        }
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
    }

    override suspend fun onOutboundMmsFailedSuspend(event: OutboundMmsFailedEvent) {
        runCatching {
            notificationDispatcher.notifyFailedMessageSuspend(
                messageUri = event.mmsUri,
                recipient = event.recipientSummary.ifBlank { "MMS recipient" },
            )
        }.onFailure { throwable -> if (throwable is CancellationException) throw throwable }
        runCatching {
            scheduledSmsRadioDispatcherProvider?.get()?.onMmsTransferOutcome(
                mmsId = event.mmsId,
                succeeded = false,
                failureReason = event.error.userMessage,
            )
        }.onFailure { throwable -> if (throwable is CancellationException) throw throwable }
        backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
    }
}

@Suppress("TooManyFunctions")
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
        dispatchSync { lifecycleHooks.onInboundMmsCompleted(event) }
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
        dispatchSuspend { lifecycleHooks.onInboundMmsCompletedSuspend(event) }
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
        dispatchSync { lifecycleHooks.onInboundMmsDeferred(event) }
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
        dispatchSuspend { lifecycleHooks.onInboundMmsDeferredSuspend(event) }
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
        dispatchSync { lifecycleHooks.onInboundMmsDownloadFailed(event) }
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
        dispatchSuspend { lifecycleHooks.onInboundMmsDownloadFailedSuspend(event) }
    }

    fun dispatchOutboundCompleted(
        lifecycleHooks: MmsTransferLifecycleHooks,
        mmsId: Long,
        subscriptionId: Int,
        completedAtEpochMs: Long,
    ) {
        val event =
            buildOutboundCompletedEvent(
                mmsId = mmsId,
                subscriptionId = subscriptionId,
                completedAtEpochMs = completedAtEpochMs,
            )
        dispatchSync { lifecycleHooks.onOutboundMmsCompleted(event) }
    }

    suspend fun dispatchOutboundCompletedSuspend(
        lifecycleHooks: MmsTransferLifecycleHooks,
        mmsId: Long,
        subscriptionId: Int,
        completedAtEpochMs: Long,
    ) {
        val event =
            buildOutboundCompletedEvent(
                mmsId = mmsId,
                subscriptionId = subscriptionId,
                completedAtEpochMs = completedAtEpochMs,
            )
        dispatchSuspend { lifecycleHooks.onOutboundMmsCompletedSuspend(event) }
    }

    fun dispatchOutboundFailed(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
        mmsId: Long,
        subscriptionId: Int,
        error: MmsUiErrorState,
    ) {
        val event =
            buildOutboundFailedEvent(
                persistenceAdapter = persistenceAdapter,
                mmsId = mmsId,
                subscriptionId = subscriptionId,
                error = error,
            )
        dispatchSync { lifecycleHooks.onOutboundMmsFailed(event) }
    }

    suspend fun dispatchOutboundFailedSuspend(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        lifecycleHooks: MmsTransferLifecycleHooks,
        mmsId: Long,
        subscriptionId: Int,
        error: MmsUiErrorState,
    ) {
        val event =
            buildOutboundFailedEvent(
                persistenceAdapter = persistenceAdapter,
                mmsId = mmsId,
                subscriptionId = subscriptionId,
                error = error,
            )
        dispatchSuspend { lifecycleHooks.onOutboundMmsFailedSuspend(event) }
    }

    private fun dispatchSync(block: () -> Unit) {
        runCatching(block)
    }

    private suspend fun dispatchSuspend(block: suspend () -> Unit) {
        runCatching { block() }
            .onFailure { throwable -> if (throwable is CancellationException) throw throwable }
    }

    private fun buildOutboundCompletedEvent(
        mmsId: Long,
        subscriptionId: Int,
        completedAtEpochMs: Long,
    ): OutboundMmsCompletedEvent =
        OutboundMmsCompletedEvent(
            mmsId = mmsId,
            mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId.coerceAtLeast(0L)),
            subscriptionId = subscriptionId,
            completedAtEpochMs = completedAtEpochMs,
        )

    private fun buildOutboundFailedEvent(
        persistenceAdapter: MmsProviderPersistenceAdapter,
        mmsId: Long,
        subscriptionId: Int,
        error: MmsUiErrorState,
    ): OutboundMmsFailedEvent {
        val persistedRow =
            if (mmsId > 0L) {
                runCatching { persistenceAdapter.readTransferRowForCustody(mmsId) }.getOrNull()
            } else {
                null
            }
        val recipientSummary = persistedRow?.recipientAddresses?.joinToString(", ").orEmpty()
        return OutboundMmsFailedEvent(
            mmsId = mmsId,
            mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId.coerceAtLeast(0L)),
            subscriptionId = subscriptionId,
            recipientSummary = recipientSummary,
            error = error,
        )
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
        val sender = retrieveConf.from?.address ?: persistedRow?.senderAddress
        val pduRecipients =
            buildList {
                retrieveConf.to.forEach { add(it.address) }
                retrieveConf.cc.forEach { add(it.address) }
            }
        val recipients = pduRecipients.ifEmpty { persistedRow?.recipientAddresses.orEmpty() }
        return InboundMmsCompletedEvent(
            mmsId = persistedMmsId,
            mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, persistedMmsId),
            subscriptionId = subscriptionId,
            threadId = persistedRow?.threadId?.takeIf { it > 0L },
            senderAddress = sender,
            subject = retrieveConf.subject?.text ?: persistedRow?.subject,
            textSnippet = textPreview,
            receivedAtEpochMs = receivedAtEpochMs,
            isGroupThread = isGroupMmsParticipantSet(senderAddress = sender, recipientAddresses = recipients),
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
        val sender = notificationInd.from?.address ?: persistedRow?.senderAddress
        return InboundMmsDeferredEvent(
            mmsId = notificationMmsId,
            mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, notificationMmsId.coerceAtLeast(0L)),
            subscriptionId = subscriptionId,
            threadId = persistedRow?.threadId?.takeIf { it > 0L },
            senderAddress = sender,
            subject = notificationInd.subject?.text ?: persistedRow?.subject,
            receivedAtEpochMs = receivedAtEpochMs,
            isGroupThread =
                isGroupMmsParticipantSet(
                    senderAddress = sender,
                    recipientAddresses = persistedRow?.recipientAddresses.orEmpty(),
                ),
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
            isGroupThread =
                isGroupMmsParticipantSet(
                    senderAddress = resolvedRow?.senderAddress,
                    recipientAddresses = resolvedRow?.recipientAddresses.orEmpty(),
                ),
        )
    }
}

internal fun isGroupMmsParticipantSet(
    senderAddress: String?,
    recipientAddresses: Collection<String>,
    selfNumbers: Collection<String> = emptyList(),
): Boolean {
    val cleanedRecipients =
        recipientAddresses
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(INSERT_ADDRESS_TOKEN_SENTINEL, ignoreCase = true) }
    if (cleanedRecipients.isEmpty()) return false
    if (selfNumbers.isNotEmpty()) {
        val allParticipants =
            buildList(cleanedRecipients.size + 1) {
                senderAddress
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.equals(INSERT_ADDRESS_TOKEN_SENTINEL, ignoreCase = true) }
                    ?.let(::add)
                addAll(cleanedRecipients)
            }
        return ActiveSimProvider.filterOutSelfNumbers(allParticipants, selfNumbers).size > 1
    }
    val distinctRecipientKeys =
        cleanedRecipients
            .mapTo(HashSet(cleanedRecipients.size)) { ActiveSimProvider.normalizePhoneKey(it) }
            .filter { it.isNotEmpty() }
    return distinctRecipientKeys.size > 1
}

private const val INSERT_ADDRESS_TOKEN_SENTINEL = "insert-address-token"
