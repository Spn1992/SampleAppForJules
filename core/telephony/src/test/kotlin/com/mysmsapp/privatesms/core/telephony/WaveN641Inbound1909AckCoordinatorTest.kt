package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.Trai1909ReportEntity
import com.mysmsapp.privatesms.core.database.Trai1909ReportStatus
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundSmsPostPersistenceRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN641Inbound1909AckCoordinatorTest {
    @Test
    fun `processInboundSms acknowledges matching QUEUED 1909 report and leaves unmatched replies QUEUED`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val reportDao = db.trai1909ReportDao()
                reportDao.upsert(
                    Trai1909ReportEntity(
                        reportId = "rep-live-1",
                        senderAddress = "VM-SPAMCO-P",
                        normalizedSender = "VM-SPAMCO-P",
                        complaintExcerpt = "Instant credit card spam",
                        dispatchedPayload = "Instant credit card spam, VM-SPAMCO-P",
                        status = Trai1909ReportStatus.QUEUED.name,
                        createdAtEpochMillis = 1_796_400_000_000L,
                        updatedAtEpochMillis = 1_796_400_000_000L,
                    ),
                )

                val coordinator =
                    InboundMessagePostPersistenceCoordinator(
                        context = context,
                        notificationDispatcher = NoOpNotificationDispatcher,
                        backgroundInboxSorter = NoOpInboxSorter,
                        trai1909ReportDao = reportDao,
                        isUserUnlocked = { true },
                    )

                // 1. Unmatched informational reply from 1909 safely keeps report QUEUED
                coordinator.processInboundSms(
                    InboundSmsPostPersistenceRequest(
                        messageUri = Uri.parse("content://sms/101"),
                        sender = "1909",
                        body = "Your DND preferences are active on this number.",
                        subId = 1,
                        threadId = 10L,
                        receivedAtEpochMs = 1_796_400_060_000L,
                    ),
                )
                val afterUnmatched = reportDao.getById("rep-live-1")
                assertEquals(Trai1909ReportStatus.QUEUED.name, afterUnmatched?.status)
                assertNull(afterUnmatched?.carrierReferenceId)

                // 2. Carrier ACK reply from 1909 updates report to ACKNOWLEDGED with reference ID
                coordinator.processInboundSms(
                    InboundSmsPostPersistenceRequest(
                        messageUri = Uri.parse("content://sms/102"),
                        sender = "1909",
                        body = "Your complaint against VM-SPAMCO-P has been registered. Reference No: TRAI-88990011",
                        subId = 1,
                        threadId = 10L,
                        receivedAtEpochMs = 1_796_400_120_000L,
                    ),
                )
                val afterAck = reportDao.getById("rep-live-1")
                assertEquals(Trai1909ReportStatus.ACKNOWLEDGED.name, afterAck?.status)
                assertEquals("TRAI-88990011", afterAck?.carrierReferenceId)
                assertEquals(1_796_400_120_000L, afterAck?.acknowledgedAtEpochMillis)
            } finally {
                db.close()
            }
        }

    @Test
    fun `processInboundSms transitions matching QUEUED 1909 report to FAILED on carrier rejection reply`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val reportDao = db.trai1909ReportDao()
                reportDao.upsert(
                    Trai1909ReportEntity(
                        reportId = "rep-live-reject-1",
                        senderAddress = "VM-SPAMCO-P",
                        normalizedSender = "VM-SPAMCO-P",
                        complaintExcerpt = "Instant credit card spam",
                        dispatchedPayload = "Instant credit card spam, VM-SPAMCO-P, 25/12/26",
                        status = Trai1909ReportStatus.QUEUED.name,
                        createdAtEpochMillis = 1_796_400_000_000L,
                        updatedAtEpochMillis = 1_796_400_000_000L,
                    ),
                )

                val coordinator =
                    InboundMessagePostPersistenceCoordinator(
                        context = context,
                        notificationDispatcher = NoOpNotificationDispatcher,
                        backgroundInboxSorter = NoOpInboxSorter,
                        trai1909ReportDao = reportDao,
                        isUserUnlocked = { true },
                    )

                coordinator.processInboundSms(
                    InboundSmsPostPersistenceRequest(
                        messageUri = Uri.parse("content://sms/103"),
                        sender = "1909",
                        body = "Invalid format. Please send description, sender, date.",
                        subId = 1,
                        threadId = 10L,
                        receivedAtEpochMs = 1_796_400_060_000L,
                    ),
                )
                val afterRejection = reportDao.getById("rep-live-reject-1")
                assertEquals(Trai1909ReportStatus.FAILED.name, afterRejection?.status)
                assertEquals("Invalid format", afterRejection?.failureReason)
                assertNull(afterRejection?.carrierReferenceId)
                assertEquals(1_796_400_060_000L, afterRejection?.updatedAtEpochMillis)
            } finally {
                db.close()
            }
        }

    private object NoOpNotificationDispatcher : SmsNotificationDispatcher {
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
    }

    private object NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun requestDebouncedRefreshIfAuthorized() = Unit
    }
}
