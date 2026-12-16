package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal class FakeInMemoryTelephonyThreadRepository(
    initialRecords: List<ThreadSmsRecord>,
    private val resolvedThreadId: Long = 1L,
) : TelephonyThreadRepository {
    private val records = initialRecords.toMutableList()
    private val smsChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    override suspend fun loadMessagesForThread(
        threadId: Long,
        fallbackAddress: String?,
    ): List<ThreadSmsRecord> = records.toList()

    override suspend fun resolveThreadId(address: String): Long = resolvedThreadId

    override suspend fun markThreadAsRead(
        threadId: Long,
        fallbackAddress: String?,
    ): Int = 0

    override fun observeSmsChanges(): Flow<Unit> = smsChanges

    fun receiveSms(record: ThreadSmsRecord) {
        records.add(record)
        smsChanges.tryEmit(Unit)
    }
}

internal fun sampleMoveRuleThreadRecords(threadId: Long = 1L): List<ThreadSmsRecord> =
    listOf(
        ThreadSmsRecord(
            providerId = 1L,
            threadId = threadId,
            address = "AX-HDFCBK-S",
            body =
                "HDFC Bank Credit Card XX4821 used for INR 18,450.00 at AMAZON. " +
                    "To check EMI eligibility log on hdfcbk.io/emi T&C Apply",
            timestampEpochMs = 1_764_920_040_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
        ),
        ThreadSmsRecord(
            providerId = 2L,
            threadId = threadId,
            address = "AX-HDFCBK-S",
            body = "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000 on A/c XX1902. Check eligibility: hdfcbk.io/pl",
            timestampEpochMs = 1_764_925_320_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
        ),
    )

internal fun createNoOpOutboundSmsCustodyHandler(context: Context): OutboundSmsCustodyHandler =
    OutboundSmsCustodyHandler(
        context = context,
        smsTransportGateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) = Unit

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: PendingIntent?,
                ) = Unit
            },
        notificationDispatcher =
            object : SmsNotificationDispatcher {
                override fun ensureChannelsRegistered() = Unit

                override fun notifyIncomingSms(
                    messageUri: Uri?,
                    sender: String,
                    body: String,
                    subId: Int,
                    threadId: Long?,
                ) = Unit

                override fun notifyIncomingMms(
                    mmsUri: Uri?,
                    sender: String?,
                    subject: String?,
                    retryableDownloadPending: Boolean,
                    subId: Int,
                    threadId: Long?,
                ) = Unit

                override fun notifyFailedMessage(
                    messageUri: Uri?,
                    recipient: String,
                ) = Unit
            },
        backgroundInboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            },
    )

internal fun createTestLiveConversationViewModel(
    context: Context,
    repository: ScopedInboxRepository,
    telephonyThreadRepository: TelephonyThreadRepository,
): LiveConversationViewModel =
    LiveConversationViewModel(
        scopedInboxRepository = repository,
        telephonyThreadRepository = telephonyThreadRepository,
        outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
        ioDispatcher = Dispatchers.Unconfined,
        draftSaveDebounceMs = 0L,
    )
