package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import com.mysmsapp.privatesms.core.database.MmsDownloadState
import com.mysmsapp.privatesms.core.database.OutboundDeliveryState
import com.mysmsapp.privatesms.core.database.OutboundQueueDao
import com.mysmsapp.privatesms.core.database.OutboundQueueEntity
import com.mysmsapp.privatesms.core.database.ThreadSummaryDao
import com.mysmsapp.privatesms.core.database.ThreadSummaryEntity
import com.mysmsapp.privatesms.core.notifications.SmsNotificationPoster
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

interface OutboundSmsSenderGateway {
    fun sendTextSms(
        destinationAddress: String,
        messageBody: String,
        subscriptionId: Int,
    )
}

@Singleton
class AndroidOutboundSmsSenderGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : OutboundSmsSenderGateway {

    override fun sendTextSms(
        destinationAddress: String,
        messageBody: String,
        subscriptionId: Int,
    ) {
        val smsManager = requireNotNull(
            AndroidSmsManagerMmsDownloadGateway.resolveSmsManager(context, subscriptionId),
        ) {
            "SmsManager service unavailable"
        }
        val parts = smsManager.divideMessage(messageBody)
        if (parts != null && parts.size > 1) {
            smsManager.sendMultipartTextMessage(
                destinationAddress,
                null,
                parts,
                null,
                null,
            )
        } else {
            smsManager.sendTextMessage(
                destinationAddress,
                null,
                messageBody,
                null,
                null,
            )
        }
    }
}

@Singleton
class OutboundSmsCoordinator(
    private val outboundQueueDao: OutboundQueueDao,
    private val threadSummaryDao: ThreadSummaryDao,
    private val providerGateway: InboundTelephonyProviderGateway,
    private val senderGateway: OutboundSmsSenderGateway,
    private val notificationPoster: SmsNotificationPoster,
    private val workScheduler: WorkSchedulerGateway,
    private val clockEpochMillis: () -> Long = { System.currentTimeMillis() },
) {
    @Inject
    constructor(
        outboundQueueDao: OutboundQueueDao,
        threadSummaryDao: ThreadSummaryDao,
        providerGateway: InboundTelephonyProviderGateway,
        senderGateway: OutboundSmsSenderGateway,
        notificationPoster: SmsNotificationPoster,
        workScheduler: WorkSchedulerGateway,
    ) : this(
        outboundQueueDao = outboundQueueDao,
        threadSummaryDao = threadSummaryDao,
        providerGateway = providerGateway,
        senderGateway = senderGateway,
        notificationPoster = notificationPoster,
        workScheduler = workScheduler,
        clockEpochMillis = { System.currentTimeMillis() },
    )

    /**
     * Queues and dispatches outbound quick-replies (`ACTION_RESPOND_VIA_MESSAGE`) and compose messages.
     * Persists [OutboundDeliveryState.QUEUED] -> [OutboundDeliveryState.SENDING] on disk BEFORE invoking
     * `SmsManager` and records [OutboundDeliveryState.SENT] (never `DELIVERED` without a carrier report).
     */
    suspend fun enqueueAndSend(
        recipients: List<String>,
        messageBody: String,
        subscriptionId: Int,
        sourceAction: String,
    ): List<Long> {
        val trimmedBody = messageBody.trim()
        if (recipients.isEmpty() || trimmedBody.isEmpty()) return emptyList()

        val now = clockEpochMillis()
        val queueIds = mutableListOf<Long>()
        for (rawRecipient in recipients) {
            val address = rawRecipient.trim()
            if (address.isEmpty()) continue
            val id = outboundQueueDao.insert(
                OutboundQueueEntity(
                    destinationAddress = address,
                    messageBody = trimmedBody,
                    subscriptionId = subscriptionId,
                    sourceAction = sourceAction,
                    deliveryState = OutboundDeliveryState.QUEUED,
                    providerUri = null,
                    attemptCount = 0,
                    lastErrorCode = null,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            queueIds += id
            dispatchSingleQueuedEntry(id)
        }
        return queueIds
    }

    suspend fun flushQueuedEntries(): Boolean {
        val pending = outboundQueueDao.getByStates(
            listOf(OutboundDeliveryState.QUEUED, OutboundDeliveryState.FAILED),
        )
        var allSent = true
        for (entry in pending) {
            if (!dispatchSingleQueuedEntry(entry.queueId)) {
                allSent = false
            }
        }
        return allSent
    }

    private suspend fun dispatchSingleQueuedEntry(queueId: Long): Boolean {
        val entry = outboundQueueDao.getById(queueId) ?: return false
        if (entry.deliveryState == OutboundDeliveryState.SENT ||
            entry.deliveryState == OutboundDeliveryState.DELIVERED
        ) {
            return true
        }

        val nextAttempt = entry.attemptCount + 1
        // Idempotency rule: transition to SENDING on disk BEFORE invoking SmsManager
        outboundQueueDao.updateDeliveryState(
            queueId = queueId,
            newState = OutboundDeliveryState.SENDING,
            attemptCount = nextAttempt,
            providerUri = entry.providerUri,
            lastErrorCode = null,
            updatedAtEpochMillis = clockEpochMillis(),
        )

        return try {
            senderGateway.sendTextSms(
                destinationAddress = entry.destinationAddress,
                messageBody = entry.messageBody,
                subscriptionId = entry.subscriptionId,
            )
            val sentMillis = clockEpochMillis()
            val sentUri = runCatching {
                providerGateway.insertSmsSent(
                    destinationAddress = entry.destinationAddress,
                    body = entry.messageBody,
                    sentEpochMillis = sentMillis,
                    subscriptionId = entry.subscriptionId,
                )
            }.getOrNull()

            outboundQueueDao.updateDeliveryState(
                queueId = queueId,
                newState = OutboundDeliveryState.SENT,
                attemptCount = nextAttempt,
                providerUri = sentUri?.toString(),
                lastErrorCode = null,
                updatedAtEpochMillis = sentMillis,
            )

            val threadId = providerGateway.resolveThreadId(sentUri, entry.destinationAddress)
            val classified = ThreadClassificationHelper.classify(
                senderAddress = entry.destinationAddress,
                bodyOrSnippet = entry.messageBody,
                isMms = false,
            )
            val existing = threadSummaryDao.getByThreadId(threadId)
            threadSummaryDao.upsert(
                ThreadSummaryEntity(
                    threadId = threadId,
                    senderAddress = entry.destinationAddress,
                    displayTitle = existing?.displayTitle ?: classified.displayTitle,
                    snippet = "You: ${entry.messageBody}",
                    lastMessageEpochMillis = sentMillis,
                    unreadCount = existing?.unreadCount ?: 0,
                    messageCount = (existing?.messageCount ?: 0) + 1,
                    transport = "SMS",
                    subscriptionId = entry.subscriptionId,
                    category = existing?.category ?: classified.category.name,
                    traiSuffix = existing?.traiSuffix ?: classified.traiHeaderSuffix.code?.toString(),
                    labelsCsv = existing?.labelsCsv ?: classified.labels.joinToString(","),
                    isOtp = false,
                    isStarred = existing?.isStarred ?: false,
                    mmsDownloadState = MmsDownloadState.NONE,
                    pendingMmsId = null,
                    pendingMmsContentLocation = null,
                    pendingMmsSizeBytes = 0L,
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: sentMillis,
                    updatedAtEpochMillis = sentMillis,
                ),
            )
            true
        } catch (_: Exception) {
            val failedMillis = clockEpochMillis()
            outboundQueueDao.updateDeliveryState(
                queueId = queueId,
                newState = OutboundDeliveryState.FAILED,
                attemptCount = nextAttempt,
                providerUri = entry.providerUri,
                lastErrorCode = -1,
                updatedAtEpochMillis = failedMillis,
            )
            notificationPoster.postFailureNotification(
                notificationId = ((OUTBOUND_FAILURE_NOTIFICATION_OFFSET + queueId) and 0x7FFF_FFFFL).toInt(),
                title = "Message not sent",
                detail = "Queued for retry when cellular service recovers.",
            )
            workScheduler.scheduleOutboundQueueFlush()
            false
        }
    }

    private companion object {
        const val OUTBOUND_FAILURE_NOTIFICATION_OFFSET = 800_000L
    }
}
