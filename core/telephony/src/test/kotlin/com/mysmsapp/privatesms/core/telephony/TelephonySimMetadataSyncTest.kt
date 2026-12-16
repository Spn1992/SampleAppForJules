package com.mysmsapp.privatesms.core.telephony

import android.content.Context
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
import org.junit.Assert.assertNull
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
class TelephonySimMetadataSyncTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: PrivateSmsDatabase

    private val dualSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> =
                listOf(
                    ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Jio", displayName = "SIM 1"),
                    ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Airtel", displayName = "SIM 2"),
                )

            override fun getDefaultSmsSubscriptionId(): Int = 11
        }

    private class FakeSimTelephonyGateway : TelephonyProviderGateway {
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
            InsertedProviderMessage(envelope.originalProviderId, envelope.originalThreadId, "content://sms/${envelope.originalProviderId}")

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
    fun reconcileWithProvider_persistsRealSubIdAndResolvedSimSlotForSmsAndMms() =
        runTest {
            val gateway = FakeSimTelephonyGateway()
            gateway.smsMap[101L] = smsEnvelope(101L, 10L, "HDFCBK-T", "Rs. 2,450 debited on SIM 2", subId = 22)
            gateway.smsMap[102L] = smsEnvelope(102L, 11L, "+919876543210", "Unknown subId message", subId = -1)
            gateway.mmsMap[201L] = mmsRecord(201L, 12L, "ICICIB-T", "MMS receipt", subId = 11)

            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("files"), EphemeralAesGcmKeyWrapper())
            val dao = db.vaultTrashDao()
            val stateMachine = VaultTrashStateMachine(dao, gateway, crypto)
            val reconciler =
                TelephonySyncReconciler(
                    dao = dao,
                    providerGateway = gateway,
                    stateMachine = stateMachine,
                    activeSimProvider = dualSimProvider,
                )

            reconciler.reconcileWithProvider()

            val sms1 = dao.findByProviderMessage(MessageProtocol.SMS, 101L)
            assertEquals(22, sms1?.subscriptionId)
            assertEquals(2, sms1?.simSlot)

            val sms2 = dao.findByProviderMessage(MessageProtocol.SMS, 102L)
            assertNull(sms2?.subscriptionId)
            assertNull(sms2?.simSlot)

            val mms1 = dao.findByProviderMessage(MessageProtocol.MMS, 201L)
            assertEquals(11, mms1?.subscriptionId)
            assertEquals(1, mms1?.simSlot)
        }

    private fun smsEnvelope(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
        subId: Int,
    ): SmsEnvelope =
        SmsEnvelope(
            originalProviderId = id,
            originalThreadId = threadId,
            address = address,
            body = body,
            dateMillis = 1_765_000_000_000L + id,
            dateSentMillis = 1_765_000_000_000L + id,
            smsType = 1,
            read = true,
            seen = true,
            subId = subId,
        )

    private fun mmsRecord(
        id: Long,
        threadId: Long,
        address: String,
        text: String,
        subId: Int,
    ): ProviderMmsRecord =
        ProviderMmsRecord(
            pdu =
                MmsPduHeader(
                    originalPduId = id,
                    originalThreadId = threadId,
                    msgBox = 1,
                    dateSeconds = 1_765_000_020L,
                    dateSentSeconds = 1_765_000_020L,
                    read = true,
                    seen = true,
                    subId = subId,
                ),
            addresses = listOf(MmsAddressEntry(seqOrder = 0, address = address, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
            parts =
                listOf(
                    ProviderMmsPartDescriptor(
                        partId = 1L,
                        seqOrder = 0,
                        seq = 0,
                        contentType = "text/plain",
                        textContent = text,
                    ),
                ),
        )

    @Test
    fun backfillSimMetadataIfNeeded_populatesPreExistingNullRowsWithoutReimporting() =
        runTest {
            val gateway = FakeSimTelephonyGateway()
            gateway.smsMap[301L] =
                SmsEnvelope(
                    originalProviderId = 301L,
                    originalThreadId = 20L,
                    address = "SBIUPI-T",
                    body = "Credited Rs. 15,000",
                    dateMillis = 1_765_100_000_000L,
                    dateSentMillis = 1_765_100_000_000L,
                    smsType = 1,
                    read = true,
                    seen = true,
                    subId = 22,
                )

            val dao = db.vaultTrashDao()
            val preExistingId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 20L,
                        address = "SBIUPI-T",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 301L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 1_765_100_000_000L,
                        isRead = true,
                        displayTitle = "SBIUPI-T",
                        previewSummary = "Credited Rs. 15,000",
                        createdAtMillis = 1_765_100_000_000L,
                        updatedAtMillis = 1_765_100_000_000L,
                        subscriptionId = null,
                        simSlot = null,
                    ),
                )

            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("backfill"), EphemeralAesGcmKeyWrapper())
            val stateMachine = VaultTrashStateMachine(dao, gateway, crypto)
            val reconciler =
                TelephonySyncReconciler(
                    dao = dao,
                    providerGateway = gateway,
                    stateMachine = stateMachine,
                    activeSimProvider = dualSimProvider,
                )

            val updated = reconciler.backfillSimMetadataIfNeeded()
            assertEquals(1, updated)

            val after = dao.getMessageMetaById(preExistingId)
            assertEquals(22, after?.subscriptionId)
            assertEquals(2, after?.simSlot)

            // Second call is a no-op since metadata is already populated
            assertEquals(0, reconciler.backfillSimMetadataIfNeeded())
        }
}
