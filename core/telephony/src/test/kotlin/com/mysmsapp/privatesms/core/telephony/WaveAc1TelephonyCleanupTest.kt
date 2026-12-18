package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.manifest.ResolvedTelephonyCustodyDependencies
import com.mysmsapp.privatesms.core.telephony.mms.MmsNotificationInd
import com.mysmsapp.privatesms.core.telephony.mms.MmsNotificationIndParser
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecoderLimits
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAc1TelephonyCleanupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `MmsNotificationIndParser delegates to bounded MmsPduCodec and rejects oversized or malformed payloads`() {
        val original =
            MmsNotificationInd(
                transactionId = "txn-wave-ac1-001",
                mmsVersion = MmsNotificationInd.DEFAULT_MMS_VERSION_1_2,
                fromAddress = "+15550199",
                subject = "Bounded codec test",
                contentLocation = "https://mms.carrier.example/msg/42",
                messageSize = 8192L,
                expiryEpochSeconds = 1_750_000_000L,
                messageClass = "personal",
                messageId = "msg-id-42",
                dateSent = EpochMillis.fromMmsProvider(1_749_999_000L),
            )
        val encoded = MmsNotificationIndParser.encode(original)
        val parsed = MmsNotificationIndParser.parse(encoded)
        assertNotNull(parsed)
        assertEquals(original.transactionId, parsed!!.transactionId)
        assertEquals(original.fromAddress, parsed.fromAddress)
        assertEquals(original.subject, parsed.subject)
        assertEquals(original.contentLocation, parsed.contentLocation)
        assertEquals(original.messageSize, parsed.messageSize)
        assertEquals(original.expiryEpochSeconds, parsed.expiryEpochSeconds)
        assertEquals(original.messageClass, parsed.messageClass)
        assertEquals(original.messageId, parsed.messageId)
        assertEquals(original.dateSent, parsed.dateSent)

        // Rejects oversized payloads via MmsDecoderLimits without throwing.
        val tightLimits = MmsDecoderLimits(maxPduBytes = 16)
        assertNull(MmsNotificationIndParser.parse(encoded, limits = tightLimits))

        // Rejects truncated / malformed WAP push bytes without throwing.
        assertNull(MmsNotificationIndParser.parse(byteArrayOf()))
        assertNull(MmsNotificationIndParser.parse(byteArrayOf(0x8C.toByte(), 0x82.toByte(), 0x98.toByte())))
        assertNull(MmsNotificationIndParser.parse(ByteArray(32) { 0xFF.toByte() }))
    }

    @Test
    fun `MmsBatchQueryHelper chunks over 200 ids and falls back per-id when collection query fails`() {
        val ids = (1L..450L).toList()
        val chunkSizes = mutableListOf<Int>()
        val results =
            MmsBatchQueryHelper.queryChunkedWithFallback<Long>(
                mmsIds = ids,
                tryQueryChunk = { chunk, resolved ->
                    chunkSizes += chunk.size
                    for (id in chunk) {
                        resolved[id] = id * 2
                    }
                    true
                },
                fallbackSingle = { error("Fallback must not run when batch succeeds") },
            )
        assertEquals(listOf(200, 200, 50), chunkSizes)
        assertEquals(450, results.size)
        assertEquals(900L, results[450L])

        val fallbackHits = AtomicInteger(0)
        val fallbackResults =
            MmsBatchQueryHelper.queryChunkedWithFallback<String>(
                mmsIds = listOf(10L, 20L, 30L),
                tryQueryChunk = { _, _ -> false },
                fallbackSingle = { id ->
                    fallbackHits.incrementAndGet()
                    "row-$id"
                },
            )
        assertEquals(3, fallbackHits.get())
        assertEquals(mapOf(10L to "row-10", 20L to "row-20", 30L to "row-30"), fallbackResults)
    }

    @Test
    fun `ResolvedTelephonyCustodyDependencies instantiates each dependency lazily on demand`() {
        val guardCount = AtomicInteger(0)
        val smsCount = AtomicInteger(0)
        val mmsCount = AtomicInteger(0)
        val outboundCount = AtomicInteger(0)
        val coordinatorCount = AtomicInteger(0)

        val guard =
            TelephonyAccessGuard(
                onboardingStateStore =
                    object : OnboardingStateStore {
                        override val completionState: StateFlow<OnboardingCompletionState> =
                            MutableStateFlow(OnboardingCompletionState.Completed)

                        override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

                        override suspend fun markOnboardingCompleted() = Unit

                        override suspend fun resetOnboarding() = Unit
                    },
                smsRoleController =
                    object : SmsRoleController {
                        override val packageName: String = "com.mysmsapp.privatesms"
                        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                        override fun isSmsRoleHeld(): Boolean = true

                        override fun isSmsRoleAvailable(): Boolean = true

                        override fun isNotificationsPermissionGranted(): Boolean = true

                        override fun createRequestSmsRoleIntent(): Intent = Intent()

                        override fun createAppInfoSettingsIntent(): Intent = Intent()
                    },
            )
        val deps =
            ResolvedTelephonyCustodyDependencies(
                accessGuardProvider = {
                    guardCount.incrementAndGet()
                    guard
                },
                inboundSmsHandlerProvider = {
                    smsCount.incrementAndGet()
                    error("inboundSmsHandler should not be instantiated")
                },
                inboundMmsHandlerProvider = {
                    mmsCount.incrementAndGet()
                    error("inboundMmsHandler should not be instantiated")
                },
                outboundSmsHandlerProvider = {
                    outboundCount.incrementAndGet()
                    error("outboundSmsHandler should not be instantiated")
                },
                mmsTransportCoordinatorProvider = {
                    coordinatorCount.incrementAndGet()
                    null
                },
            )

        assertEquals(0, guardCount.get())
        assertTrue(deps.accessGuard.canAcceptInboundCustody())
        assertEquals(1, guardCount.get())
        assertEquals(0, smsCount.get())
        assertEquals(0, mmsCount.get())
        assertEquals(0, outboundCount.get())
        assertEquals(0, coordinatorCount.get())
    }

    @Test
    fun `SimMetadataBackfillHelper uses bounded ID lookups with zero full provider scans`() =
        runTest {
            val dao = database.vaultTrashDao()
            val now = 1_740_000_000_000L
            for (i in 1L..5L) {
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 100L,
                        protocol = MessageProtocol.SMS,
                        providerMessageId = i,
                        address = "+1555000$i",
                        displayTitle = "+1555000$i",
                        timestampMillis = now + i,
                        isRead = true,
                        previewSummary = "Backfill test $i",
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        subscriptionId = null,
                        simSlot = null,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            }

            val fullScanCalls = AtomicInteger(0)
            val idLookupCalls = AtomicInteger(0)
            val delegate = AospSimulatingTelephonyProvider(tempFolder.newFolder("backfill_mms"))
            val gateway =
                object : TelephonyProviderGateway by delegate {
                    override fun listSmsMetadata(): List<ProviderMessageMetadata> {
                        fullScanCalls.incrementAndGet()
                        error("Full SMS metadata scan must not be called by SimMetadataBackfillHelper")
                    }

                    override fun listMmsMetadata(): List<ProviderMessageMetadata> {
                        fullScanCalls.incrementAndGet()
                        error("Full MMS metadata scan must not be called by SimMetadataBackfillHelper")
                    }

                    override fun listSmsMetadataByIds(providerSmsIds: Collection<Long>): List<ProviderMessageMetadata> {
                        idLookupCalls.incrementAndGet()
                        return providerSmsIds.map { id ->
                            ProviderMessageMetadata(
                                providerId = id,
                                dateEpochMillis = now + id,
                                isRead = true,
                                status = null,
                                subId = 7,
                            )
                        }
                    }

                    override fun listMmsMetadataByIds(providerPduIds: Collection<Long>): List<ProviderMessageMetadata> {
                        idLookupCalls.incrementAndGet()
                        return emptyList()
                    }
                }

            val helper =
                SimMetadataBackfillHelper(
                    dao = dao,
                    providerGateway = gateway,
                    activeSimProvider =
                        object : ActiveSimProvider {
                            override fun hasReadPhoneStatePermission(): Boolean = true

                            override fun getActiveSims(): List<ActiveSimSlot> =
                                listOf(
                                    ActiveSimSlot(
                                        subscriptionId = 7,
                                        simSlotIndex = 1,
                                        carrierName = "Carrier",
                                        displayName = "SIM 2",
                                    ),
                                )

                            override fun getDefaultSmsSubscriptionId(): Int = 7
                        },
                    clockMillis = { now + 1000L },
                )

            val updated = helper.backfillMissingMetadata()
            assertEquals(5, updated)
            assertEquals(0, fullScanCalls.get())
            assertEquals(1, idLookupCalls.get())
            val remaining =
                dao
                    .getMessagesByState(MessageStorageState.PROVIDER_BACKED)
                    .filter { it.subscriptionId == null || it.simSlot == null }
            assertTrue(remaining.isEmpty())
        }

    @Test
    fun `TelephonySyncReconciler never calls getMessagesByState during collection reconciliation`() =
        runTest {
            val baseDao = database.vaultTrashDao()
            val getAllCalls = AtomicInteger(0)
            val guardedDao =
                object : VaultTrashDao by baseDao {
                    override suspend fun getMessagesByState(state: MessageStorageState): List<MessageMetaEntity> {
                        getAllCalls.incrementAndGet()
                        error("getMessagesByState must not be called during incremental reconciliation")
                    }
                }
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("reconciler_mms"))
            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("reconciler_vault"), EphemeralAesGcmKeyWrapper())
            val stateMachine =
                VaultTrashStateMachine(
                    dao = guardedDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { 1_740_000_000_000L },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = guardedDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { 1_740_000_000_000L },
                )

            provider.seedSms(address = "+15550101", body = "First")
            val firstReport = reconciler.reconcileWithProvider()
            assertEquals(1, firstReport.importedProviderMessages)

            provider.seedSms(address = "+15550102", body = "Second")
            val secondReport = reconciler.reconcileWithProvider()
            assertEquals(1, secondReport.importedProviderMessages)
            assertEquals(0, getAllCalls.get())
        }
}
