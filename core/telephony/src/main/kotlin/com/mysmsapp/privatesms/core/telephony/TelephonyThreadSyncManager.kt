package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.BaseColumns
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.MmsDownloadState
import com.mysmsapp.privatesms.core.database.ThreadSummaryDao
import com.mysmsapp.privatesms.core.database.ThreadSummaryEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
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

interface TelephonyThreadSyncManager {
    val isObserverActive: StateFlow<Boolean>
    fun refreshSyncRegistration()
    suspend fun reconcileNow(): Int
}

/**
 * Synchronizes `Telephony.Sms` and `Telephony.Mms` into Room `thread_summaries` via
 * `ContentObserver` reconciliation once [OnboardingCompletionState.Completed] is reached,
 * and pauses immediately whenever [SmsRoleController.isSmsRoleHeld] becomes `false`.
 */
@Singleton
class AndroidTelephonyThreadSyncManager(
    private val context: Context,
    private val onboardingStateStore: OnboardingStateStore,
    private val smsRoleController: SmsRoleController,
    private val threadSummaryDao: ThreadSummaryDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockEpochMillis: () -> Long = { System.currentTimeMillis() },
) : TelephonyThreadSyncManager {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        onboardingStateStore: OnboardingStateStore,
        smsRoleController: SmsRoleController,
        threadSummaryDao: ThreadSummaryDao,
    ) : this(
        context = context,
        onboardingStateStore = onboardingStateStore,
        smsRoleController = smsRoleController,
        threadSummaryDao = threadSummaryDao,
        ioDispatcher = Dispatchers.IO,
        clockEpochMillis = { System.currentTimeMillis() },
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val registeredAtomic = AtomicBoolean(false)
    private val _isObserverActive = MutableStateFlow(false)
    override val isObserverActive: StateFlow<Boolean> = _isObserverActive.asStateFlow()

    private var activeReconcileJob: Job? = null

    private val contentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (!isAuthorizedForReconciliation()) {
                pauseAndUnregisterImmediately()
                return
            }
            triggerAsyncReconcile()
        }
    }

    init {
        scope.launch {
            onboardingStateStore.completionState.collect { state ->
                if (state == OnboardingCompletionState.Completed && smsRoleController.isSmsRoleHeld()) {
                    ensureObserverRegisteredAndReconcile()
                } else {
                    pauseAndUnregisterImmediately()
                }
            }
        }
    }

    override fun refreshSyncRegistration() {
        if (isAuthorizedForReconciliation()) {
            ensureObserverRegisteredAndReconcile()
        } else {
            pauseAndUnregisterImmediately()
        }
    }

    private fun isAuthorizedForReconciliation(): Boolean {
        return onboardingStateStore.completionState.value == OnboardingCompletionState.Completed &&
            smsRoleController.isSmsRoleHeld()
    }

    private fun ensureObserverRegisteredAndReconcile() {
        if (!isAuthorizedForReconciliation()) {
            pauseAndUnregisterImmediately()
            return
        }
        if (registeredAtomic.compareAndSet(false, true)) {
            val resolver = context.contentResolver
            resolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, contentObserver)
            resolver.registerContentObserver(Telephony.Mms.CONTENT_URI, true, contentObserver)
            resolver.registerContentObserver(Telephony.MmsSms.CONTENT_URI, true, contentObserver)
            _isObserverActive.value = true
        }
        triggerAsyncReconcile()
    }

    private fun pauseAndUnregisterImmediately() {
        activeReconcileJob?.cancel()
        activeReconcileJob = null
        if (registeredAtomic.compareAndSet(true, false)) {
            runCatching {
                context.contentResolver.unregisterContentObserver(contentObserver)
            }
        }
        _isObserverActive.value = false
    }

    private fun triggerAsyncReconcile() {
        activeReconcileJob?.cancel()
        activeReconcileJob = scope.launch {
            reconcileNow()
        }
    }

    suspend fun awaitActiveReconcile() {
        activeReconcileJob?.join()
    }

    override suspend fun reconcileNow(): Int = withContext(ioDispatcher) {
        if (!isAuthorizedForReconciliation()) {
            pauseAndUnregisterImmediately()
            return@withContext 0
        }

        val existingByThread = threadSummaryDao.getAllSnapshot().associateBy { it.threadId }
        val existingFailedMmsIds = existingByThread.values
            .filter { it.mmsDownloadState == MmsDownloadState.FAILED && it.pendingMmsId != null }
            .mapNotNull { it.pendingMmsId }
            .toSet()

        val rawRecords = mutableListOf<ProviderMessageSnapshot>()
        readSmsRows(rawRecords)
        if (!isAuthorizedForReconciliation()) {
            pauseAndUnregisterImmediately()
            return@withContext 0
        }
        readMmsRows(rawRecords, existingFailedMmsIds)
        if (!isAuthorizedForReconciliation()) {
            pauseAndUnregisterImmediately()
            return@withContext 0
        }

        val now = clockEpochMillis()
        val summaries = rawRecords
            .groupBy { it.threadId }
            .map { (threadId, threadMessages) ->
                val latest = threadMessages.maxWith(
                    compareBy<ProviderMessageSnapshot> { it.timestampEpochMillis }
                        .thenBy { it.providerId },
                )
                val unreadCount = threadMessages.count { !it.isRead }
                val pendingMms = threadMessages
                    .filter {
                        it.mmsDownloadState == MmsDownloadState.PENDING ||
                            it.mmsDownloadState == MmsDownloadState.FAILED
                    }
                    .maxByOrNull { it.timestampEpochMillis }

                val effectiveTransport = if (pendingMms != null) "MMS" else latest.transport
                val effectiveSnippet = pendingMms?.snippet ?: latest.snippet
                val classified = ThreadClassificationHelper.classify(
                    senderAddress = latest.senderAddress,
                    bodyOrSnippet = effectiveSnippet,
                    isMms = effectiveTransport == "MMS",
                )
                val previous = existingByThread[threadId]

                ThreadSummaryEntity(
                    threadId = threadId,
                    senderAddress = latest.senderAddress,
                    displayTitle = classified.displayTitle,
                    snippet = effectiveSnippet,
                    lastMessageEpochMillis = latest.timestampEpochMillis,
                    unreadCount = unreadCount,
                    messageCount = threadMessages.size,
                    transport = effectiveTransport,
                    subscriptionId = latest.subscriptionId,
                    category = classified.category.name,
                    traiSuffix = classified.traiHeaderSuffix.code?.toString(),
                    labelsCsv = classified.labels.joinToString(","),
                    isOtp = classified.isOtp,
                    isStarred = previous?.isStarred ?: false,
                    mmsDownloadState = pendingMms?.mmsDownloadState ?: latest.mmsDownloadState,
                    pendingMmsId = pendingMms?.providerId,
                    pendingMmsContentLocation = pendingMms?.mmsContentLocation,
                    pendingMmsSizeBytes = pendingMms?.mmsSizeBytes ?: 0L,
                    createdAtEpochMillis = previous?.createdAtEpochMillis ?: now,
                    updatedAtEpochMillis = now,
                )
            }
            .sortedByDescending { it.lastMessageEpochMillis }

        threadSummaryDao.reconcileAll(summaries)
        summaries.size
    }

    private fun readSmsRows(out: MutableList<ProviderMessageSnapshot>) {
        val projection = arrayOf(
            BaseColumns._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.READ,
            Telephony.Sms.TYPE,
            Telephony.Sms.SUBSCRIPTION_ID,
        )
        runCatching {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                null,
                null,
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(BaseColumns._ID)
                val threadIdx = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val readIdx = cursor.getColumnIndex(Telephony.Sms.READ)
                val typeIdx = cursor.getColumnIndex(Telephony.Sms.TYPE)
                val subIdx = cursor.getColumnIndex(Telephony.Sms.SUBSCRIPTION_ID)

                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0 && !cursor.isNull(idIdx)) cursor.getLong(idIdx) else 0L
                    val rawThreadId = if (threadIdx >= 0 && !cursor.isNull(threadIdx)) cursor.getLong(threadIdx) else 0L
                    val address = if (addrIdx >= 0 && !cursor.isNull(addrIdx)) {
                        cursor.getString(addrIdx).orEmpty().ifBlank { "Unknown" }
                    } else {
                        "Unknown"
                    }
                    val body = if (bodyIdx >= 0 && !cursor.isNull(bodyIdx)) cursor.getString(bodyIdx).orEmpty() else ""
                    val isRead = if (readIdx >= 0 && !cursor.isNull(readIdx)) cursor.getInt(readIdx) != 0 else true
                    val type = if (typeIdx >= 0 && !cursor.isNull(typeIdx)) {
                        cursor.getInt(typeIdx)
                    } else {
                        Telephony.Sms.MESSAGE_TYPE_INBOX
                    }
                    val subId = if (subIdx >= 0 && !cursor.isNull(subIdx)) cursor.getInt(subIdx) else -1
                    val timestamps = cursor.readSmsTimestamps()
                    val resolvedThreadId = if (rawThreadId > 0L) {
                        rawThreadId
                    } else {
                        ThreadClassificationHelper.fallbackThreadIdForSender(address)
                    }
                    val snippet = if (type == Telephony.Sms.MESSAGE_TYPE_SENT) "You: $body" else body

                    out += ProviderMessageSnapshot(
                        providerId = id,
                        threadId = resolvedThreadId,
                        senderAddress = address,
                        snippet = snippet,
                        timestampEpochMillis = timestamps.date.value,
                        isRead = isRead,
                        transport = "SMS",
                        subscriptionId = subId,
                        mmsDownloadState = MmsDownloadState.NONE,
                        mmsContentLocation = null,
                        mmsSizeBytes = 0L,
                    )
                }
            }
        }
    }

    private fun readMmsRows(
        out: MutableList<ProviderMessageSnapshot>,
        existingFailedMmsIds: Set<Long>,
    ) {
        val projection = arrayOf(
            BaseColumns._ID,
            Telephony.Mms.THREAD_ID,
            Telephony.Mms.DATE,
            Telephony.Mms.DATE_SENT,
            Telephony.Mms.READ,
            Telephony.Mms.MESSAGE_TYPE,
            Telephony.Mms.CONTENT_LOCATION,
            Telephony.Mms.MESSAGE_SIZE,
            Telephony.Mms.SUBJECT,
            Telephony.Mms.SUBSCRIPTION_ID,
        )
        runCatching {
            context.contentResolver.query(
                Telephony.Mms.CONTENT_URI,
                projection,
                null,
                null,
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(BaseColumns._ID)
                val threadIdx = cursor.getColumnIndex(Telephony.Mms.THREAD_ID)
                val readIdx = cursor.getColumnIndex(Telephony.Mms.READ)
                val msgTypeIdx = cursor.getColumnIndex(Telephony.Mms.MESSAGE_TYPE)
                val locIdx = cursor.getColumnIndex(Telephony.Mms.CONTENT_LOCATION)
                val sizeIdx = cursor.getColumnIndex(Telephony.Mms.MESSAGE_SIZE)
                val subjIdx = cursor.getColumnIndex(Telephony.Mms.SUBJECT)
                val subIdx = cursor.getColumnIndex(Telephony.Mms.SUBSCRIPTION_ID)

                while (cursor.moveToNext()) {
                    val mmsId = if (idIdx >= 0 && !cursor.isNull(idIdx)) cursor.getLong(idIdx) else 0L
                    val rawThreadId = if (threadIdx >= 0 && !cursor.isNull(threadIdx)) cursor.getLong(threadIdx) else 0L
                    val isRead = if (readIdx >= 0 && !cursor.isNull(readIdx)) cursor.getInt(readIdx) != 0 else true
                    val msgType = if (msgTypeIdx >= 0 && !cursor.isNull(msgTypeIdx)) {
                        cursor.getInt(msgTypeIdx)
                    } else {
                        WapPushNotificationParser.MESSAGE_TYPE_RETRIEVE_CONF
                    }
                    val contentLocation = if (locIdx >= 0 && !cursor.isNull(locIdx)) cursor.getString(locIdx) else null
                    val messageSize = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    val subject = if (subjIdx >= 0 && !cursor.isNull(subjIdx)) cursor.getString(subjIdx) else null
                    val subId = if (subIdx >= 0 && !cursor.isNull(subIdx)) cursor.getInt(subIdx) else -1
                    val timestamps = cursor.readMmsTimestamps()

                    val sender = queryMmsSender(mmsId)
                    val resolvedThreadId = if (rawThreadId > 0L) {
                        rawThreadId
                    } else {
                        ThreadClassificationHelper.fallbackThreadIdForSender(sender)
                    }

                    val isNotificationInd = msgType == WapPushNotificationParser.MESSAGE_TYPE_NOTIFICATION_IND
                    val sizeLabel = ThreadClassificationHelper.formatAttachmentSize(messageSize)
                    val snippet = if (isNotificationInd) {
                        "Incoming MMS attachment ($sizeLabel) · Waiting for mobile data"
                    } else {
                        queryMmsPartText(mmsId)
                            ?: subject?.takeIf { it.isNotBlank() }
                            ?: "MMS attachment ($sizeLabel)"
                    }
                    val downloadState = when {
                        !isNotificationInd -> MmsDownloadState.COMPLETED
                        mmsId in existingFailedMmsIds -> MmsDownloadState.FAILED
                        else -> MmsDownloadState.PENDING
                    }

                    out += ProviderMessageSnapshot(
                        providerId = mmsId,
                        threadId = resolvedThreadId,
                        senderAddress = sender,
                        snippet = snippet,
                        timestampEpochMillis = timestamps.date.value,
                        isRead = isRead,
                        transport = "MMS",
                        subscriptionId = subId,
                        mmsDownloadState = downloadState,
                        mmsContentLocation = contentLocation,
                        mmsSizeBytes = messageSize,
                    )
                }
            }
        }
    }

    private fun queryMmsSender(mmsId: Long): String {
        if (mmsId <= 0L) return "Unknown"
        return context.contentResolver.query(
            MmsUris.addrUriForMessage(mmsId),
            arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE),
            null,
            null,
            null,
        )?.use { c ->
            var fallback = "Unknown"
            while (c.moveToNext()) {
                val addrIdx = c.getColumnIndex(Telephony.Mms.Addr.ADDRESS)
                val typeIdx = c.getColumnIndex(Telephony.Mms.Addr.TYPE)
                val addr = if (addrIdx >= 0 && !c.isNull(addrIdx)) c.getString(addrIdx).orEmpty() else ""
                val type = if (typeIdx >= 0 && !c.isNull(typeIdx)) c.getInt(typeIdx) else 0
                if (addr.isNotBlank()) {
                    if (type == ContentResolverTelephonyProviderGateway.PDU_HEADER_FROM) return@use addr
                    fallback = addr
                }
            }
            fallback
        } ?: "Unknown"
    }

    private fun queryMmsPartText(mmsId: Long): String? {
        if (mmsId <= 0L) return null
        return context.contentResolver.query(
            MmsUris.partUriForMessage(mmsId),
            arrayOf(Telephony.Mms.Part.CONTENT_TYPE, Telephony.Mms.Part.TEXT),
            null,
            null,
            null,
        )?.use { c ->
            val ctIdx = c.getColumnIndex(Telephony.Mms.Part.CONTENT_TYPE)
            val textIdx = c.getColumnIndex(Telephony.Mms.Part.TEXT)
            while (c.moveToNext()) {
                val ct = if (ctIdx >= 0 && !c.isNull(ctIdx)) c.getString(ctIdx).orEmpty() else ""
                val txt = if (textIdx >= 0 && !c.isNull(textIdx)) c.getString(textIdx).orEmpty() else ""
                if (ct.equals("text/plain", ignoreCase = true) && txt.isNotBlank()) {
                    return@use txt
                }
            }
            null
        }
    }

    private data class ProviderMessageSnapshot(
        val providerId: Long,
        val threadId: Long,
        val senderAddress: String,
        val snippet: String,
        val timestampEpochMillis: Long,
        val isRead: Boolean,
        val transport: String,
        val subscriptionId: Int,
        val mmsDownloadState: String,
        val mmsContentLocation: String?,
        val mmsSizeBytes: Long,
    )
}
