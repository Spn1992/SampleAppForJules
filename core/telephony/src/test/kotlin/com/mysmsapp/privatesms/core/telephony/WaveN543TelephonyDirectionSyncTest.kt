package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN543TelephonyDirectionSyncTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: PrivateSmsDatabase

    private class FakeDirectionGateway : TelephonyProviderGateway {
        val smsMap = LinkedHashMap<Long, SmsEnvelope>()
        val mmsMap = LinkedHashMap<Long, ProviderMmsRecord>()

        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = smsMap[providerSmsId]

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = mmsMap[providerPduId]

        override fun openMmsPartInputStream(partId: Long): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun listAllSmsEnvelopes(): List<SmsEnvelope> = smsMap.values.toList()

        override fun listAllMmsRecords(): List<ProviderMmsRecord> = mmsMap.values.toList()

        override fun deleteSms(providerSmsId: Long): Boolean = smsMap.remove(providerSmsId) != null

        override fun deleteMms(providerPduId: Long): Boolean = mmsMap.remove(providerPduId) != null

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage =
            InsertedProviderMessage(
                envelope.originalProviderId,
                envelope.originalThreadId,
                "content://sms/${envelope.originalProviderId}",
            )

        override fun insertMms(
            envelope: MmsEnvelope,
            writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
        ): InsertedProviderMessage =
            InsertedProviderMessage(
                envelope.pdu.originalPduId,
                envelope.pdu.originalThreadId,
                "content://mms/${envelope.pdu.originalPduId}",
            )

        override fun canonicalUri(
            protocol: MessageProtocol,
            providerId: Long,
        ): String =
            when (protocol) {
                MessageProtocol.SMS -> "content://sms/$providerId"
                MessageProtocol.MMS -> "content://mms/$providerId"
            }
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun reconcileWithProvider_persistsIsOutboundForInboundAndOutboundSmsAndMms() =
        runTest {
            val gateway = FakeDirectionGateway()
            gateway.smsMap[1L] = smsEnvelope(1L, 10L, "+15550000001", "Inbound SMS", Telephony.Sms.MESSAGE_TYPE_INBOX)
            gateway.smsMap[2L] = smsEnvelope(2L, 10L, "+15550000001", "Sent SMS", Telephony.Sms.MESSAGE_TYPE_SENT)
            gateway.smsMap[3L] = smsEnvelope(3L, 10L, "+15550000001", "Outbox SMS", Telephony.Sms.MESSAGE_TYPE_OUTBOX)
            gateway.smsMap[4L] = smsEnvelope(4L, 10L, "+15550000001", "Failed SMS", Telephony.Sms.MESSAGE_TYPE_FAILED)
            gateway.mmsMap[11L] = mmsRecord(11L, 20L, "+15550000002", "Inbound MMS", Telephony.Mms.MESSAGE_BOX_INBOX)
            gateway.mmsMap[12L] = mmsRecord(12L, 20L, "+15550000002", "Sent MMS", Telephony.Mms.MESSAGE_BOX_SENT)

            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("files"), EphemeralAesGcmKeyWrapper())
            val dao = db.vaultTrashDao()
            val stateMachine = VaultTrashStateMachine(dao, gateway, crypto)
            val reconciler =
                TelephonySyncReconciler(
                    dao = dao,
                    providerGateway = gateway,
                    stateMachine = stateMachine,
                )

            reconciler.reconcileWithProvider()

            assertEquals(false, dao.findByProviderMessage(MessageProtocol.SMS, 1L)?.isOutbound)
            assertEquals(true, dao.findByProviderMessage(MessageProtocol.SMS, 2L)?.isOutbound)
            assertEquals(true, dao.findByProviderMessage(MessageProtocol.SMS, 3L)?.isOutbound)
            assertEquals(true, dao.findByProviderMessage(MessageProtocol.SMS, 4L)?.isOutbound)
            assertEquals(false, dao.findByProviderMessage(MessageProtocol.MMS, 11L)?.isOutbound)
            assertEquals(true, dao.findByProviderMessage(MessageProtocol.MMS, 12L)?.isOutbound)
        }

    @Test
    @Suppress("LongMethod")
    fun reconcileWithProvider_backfillsNullIsOutboundOnPreV47ProviderBackedRows() =
        runTest {
            val now = 1_796_000_000_000L
            val dao = db.vaultTrashDao()
            val legacySmsId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 10L,
                        address = "+15550000001",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 501L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = now + 501L,
                        isRead = true,
                        displayTitle = "+15550000001",
                        previewSummary = "Legacy sent SMS",
                        isOutbound = null,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            val legacyMmsId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 20L,
                        address = "+15550000002",
                        protocol = MessageProtocol.MMS,
                        providerMessageId = 601L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = now + 601L,
                        isRead = true,
                        displayTitle = "+15550000002",
                        previewSummary = "Legacy received MMS",
                        isOutbound = null,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )

            val gateway = FakeDirectionGateway()
            gateway.smsMap[501L] =
                smsEnvelope(
                    id = 501L,
                    threadId = 10L,
                    address = "+15550000001",
                    body = "Legacy sent SMS",
                    smsType = Telephony.Sms.MESSAGE_TYPE_SENT,
                    dateMillis = now + 501L,
                )
            gateway.mmsMap[601L] =
                mmsRecord(
                    id = 601L,
                    threadId = 20L,
                    address = "+15550000002",
                    body = "Legacy received MMS",
                    msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    dateSeconds = (now + 601L) / 1000L,
                )

            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("files2"), EphemeralAesGcmKeyWrapper())
            val stateMachine = VaultTrashStateMachine(dao, gateway, crypto)
            val reconciler =
                TelephonySyncReconciler(
                    dao = dao,
                    providerGateway = gateway,
                    stateMachine = stateMachine,
                )

            reconciler.reconcileWithProvider()

            assertEquals(true, dao.getMessageMetaById(legacySmsId)?.isOutbound)
            assertEquals(false, dao.getMessageMetaById(legacyMmsId)?.isOutbound)
        }

    @Suppress("LongParameterList")
    private fun smsEnvelope(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
        smsType: Int,
        dateMillis: Long = 1_796_000_000_000L + id,
    ): SmsEnvelope =
        SmsEnvelope(
            originalProviderId = id,
            originalThreadId = threadId,
            address = address,
            body = body,
            dateMillis = dateMillis,
            dateSentMillis = dateMillis,
            smsType = smsType,
            read = true,
            seen = true,
            subId = 1,
        )

    @Suppress("LongParameterList")
    private fun mmsRecord(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
        msgBox: Int,
        dateSeconds: Long = (1_796_000_000_000L + id) / 1000L,
    ): ProviderMmsRecord =
        ProviderMmsRecord(
            pdu =
                MmsPduHeader(
                    originalPduId = id,
                    originalThreadId = threadId,
                    msgBox = msgBox,
                    dateSeconds = dateSeconds,
                    dateSentSeconds = dateSeconds,
                    read = true,
                    seen = true,
                    subId = 1,
                ),
            addresses = listOf(MmsAddressEntry(seqOrder = 0, address = address, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
            parts =
                listOf(
                    ProviderMmsPartDescriptor(
                        partId = id * 10,
                        seqOrder = 0,
                        seq = 0,
                        contentType = "text/plain",
                        textContent = body,
                    ),
                ),
        )
}
