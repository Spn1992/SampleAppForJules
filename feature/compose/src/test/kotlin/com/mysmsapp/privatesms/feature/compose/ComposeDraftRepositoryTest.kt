package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OutboundDeliveryState
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageCategory
import com.mysmsapp.privatesms.core.notifications.SmsNotificationPoster
import com.mysmsapp.privatesms.core.telephony.OutboundSmsCoordinator
import com.mysmsapp.privatesms.core.telephony.OutboundSmsSenderGateway
import com.mysmsapp.privatesms.core.telephony.ParsedMmsNotificationInd
import com.mysmsapp.privatesms.core.telephony.PendingMmsProviderMetadata
import com.mysmsapp.privatesms.core.telephony.SmsIntentPayloadParser
import com.mysmsapp.privatesms.core.telephony.InboundTelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.WorkSchedulerGateway
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ComposeDraftRepositoryTest {

    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: ComposeDraftRepository
    private val sentDispatches = mutableListOf<Triple<String, String, Int>>()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val fakeProvider = object : InboundTelephonyProviderGateway {
            override fun insertSmsInbox(
                senderAddress: String,
                body: String,
                receivedEpochMillis: Long,
                sentEpochMillis: Long,
                subscriptionId: Int,
            ): Uri? = Uri.parse("content://sms/inbox/1")

            override fun insertSmsSent(
                destinationAddress: String,
                body: String,
                sentEpochMillis: Long,
                subscriptionId: Int,
            ): Uri? = Uri.parse("content://sms/sent/1")

            override fun insertMmsNotificationInd(
                notification: ParsedMmsNotificationInd,
                receivedEpochMillis: Long,
                subscriptionId: Int,
            ): Uri? = null

            override fun completeMmsRetrieveConf(
                mmsId: Long,
                fromAddress: String,
                retrievedEpochMillis: Long,
                subject: String?,
                parts: List<com.mysmsapp.privatesms.core.telephony.DownloadedMmsPart>,
            ): Boolean = true

            override fun readPendingMmsMetadata(mmsId: Long): PendingMmsProviderMetadata? = null
            override fun resolveThreadId(providerUri: Uri?, fallbackSender: String): Long = 42L
        }

        val outboundCoordinator = OutboundSmsCoordinator(
            outboundQueueDao = database.outboundQueueDao(),
            threadSummaryDao = database.threadSummaryDao(),
            providerGateway = fakeProvider,
            senderGateway = object : OutboundSmsSenderGateway {
                override fun sendTextSms(
                    destinationAddress: String,
                    messageBody: String,
                    subscriptionId: Int,
                ) {
                    sentDispatches += Triple(destinationAddress, messageBody, subscriptionId)
                }
            },
            notificationPoster = object : SmsNotificationPoster {
                override fun ensureChannelsRegistered() = Unit

                override fun postIncomingMessageNotification(
                    notificationId: Int,
                    senderTitle: String,
                    previewText: String,
                    category: MessageCategory,
                    isOtp: Boolean,
                ): Boolean = true

                override fun postFailureNotification(
                    notificationId: Int,
                    title: String,
                    detail: String,
                ): Boolean = true
            },
            workScheduler = object : WorkSchedulerGateway {
                override fun scheduleInboundJournalFlush() = Unit
                override fun scheduleMmsDownloadRetry(mmsId: Long, contentLocation: String, subscriptionId: Int) = Unit
                override fun scheduleOutboundQueueFlush() = Unit
            },
            clockEpochMillis = { 1_765_500_000_000L },
        )

        repository = ComposeDraftRepository(
            composeDraftDao = database.composeDraftDao(),
            outboundSmsCoordinator = outboundCoordinator,
            clockEpochMillis = { 1_765_500_000_000L },
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `parses sms smsto mms mmsto EXTRA_TEXT and sms_body into Room drafts and clears on send`() = runBlocking {
        val smstoPayload = SmsIntentPayloadParser.parse(
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:1909?body=START%200")),
        )
        assertNotNull(smstoPayload)
        val draftId = repository.saveIntentDraft(smstoPayload!!)
        val loaded = repository.loadDraft(draftId)
        assertNotNull(loaded)
        assertEquals("1909", loaded!!.recipientsRaw)
        assertEquals("START 0", loaded.bodyText)
        assertEquals("smsto", loaded.scheme)

        // Updating same recipient key merges cleanly without creating duplicate draft rows
        val updatedSmsto = SmsIntentPayloadParser.parse(
            Intent(Intent.ACTION_SENDTO, Uri.parse("sms:1909")).apply {
                putExtra(Intent.EXTRA_TEXT, "STOP DND")
            },
        )!!
        val sameDraftId = repository.saveIntentDraft(updatedSmsto)
        assertEquals(draftId, sameDraftId)
        assertEquals("STOP DND", repository.loadDraft(sameDraftId)!!.bodyText)

        // mms: with sms_body extra
        val mmsPayload = SmsIntentPayloadParser.parse(
            Intent(Intent.ACTION_SENDTO, Uri.parse("mms:+919876543210")).apply {
                putExtra("sms_body", "Receipt attached")
            },
        )!!
        val mmsDraftId = repository.saveIntentDraft(mmsPayload)
        assertEquals("mms", repository.loadDraft(mmsDraftId)!!.scheme)
        assertEquals("Receipt attached", repository.loadDraft(mmsDraftId)!!.bodyText)

        // mmsto: with query body
        val mmstoPayload = SmsIntentPayloadParser.parse(
            Intent(Intent.ACTION_VIEW, Uri.parse("mmsto:+919811122233;+919844455566?body=Group%20note")),
        )!!
        val mmstoDraftId = repository.saveIntentDraft(mmstoPayload)
        val mmstoLoaded = repository.loadDraft(mmstoDraftId)!!
        assertEquals("mmsto", mmstoLoaded.scheme)
        assertEquals("+919811122233, +919844455566", mmstoLoaded.recipientsRaw)
        assertEquals("Group note", mmstoLoaded.bodyText)

        // Send draft -> queues in outbound_queue as SENT and deletes draft row
        val sentOk = repository.sendDraftAndClear(
            draftId = sameDraftId,
            recipientsRaw = "1909",
            bodyText = "STOP DND",
            subscriptionId = 1,
        )
        assertTrue(sentOk)
        assertNull(database.composeDraftDao().getById(sameDraftId))
        assertEquals(1, sentDispatches.size)
        assertEquals("1909", sentDispatches.single().first)
        assertEquals(OutboundDeliveryState.SENT, database.outboundQueueDao().getById(1L)!!.deliveryState)
    }
}
