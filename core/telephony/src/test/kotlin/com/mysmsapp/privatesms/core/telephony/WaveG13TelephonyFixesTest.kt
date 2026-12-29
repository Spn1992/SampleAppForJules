package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.telephony.SmsManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.HiddenMessageSummaryCounts
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultTrashInventoryMetrics
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.isThreadOrSenderMutedSuspend
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveG13TelephonyFixesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var baseProvider: AospSimulatingTelephonyProvider
    private lateinit var countingProvider: CountingProviderGateway
    private lateinit var stateMachine: VaultTrashStateMachine
    private lateinit var reconciler: TelephonySyncReconciler
    private val passbookBatches = mutableListOf<List<String>>()
    private val reminderBatches = mutableListOf<List<Long>>()
    private var currentClockMillis: Long = 1_765_000_000_000L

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
        vaultDao = database.vaultTrashDao()
        baseProvider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms"))
        countingProvider = CountingProviderGateway(baseProvider)
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
        stateMachine =
            VaultTrashStateMachine(
                dao = vaultDao,
                providerGateway = countingProvider,
                attachmentCrypto = crypto,
                clockMillis = { currentClockMillis },
                passbookCleanupHook = PassbookCleanupHook { ids -> passbookBatches.add(ids.toList()) },
                reminderCleanupHook = ReminderCleanupHook { ids -> reminderBatches.add(ids.toList()) },
            )
        reconciler =
            TelephonySyncReconciler(
                dao = vaultDao,
                providerGateway = countingProvider,
                stateMachine = stateMachine,
                clockMillis = { currentClockMillis },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun bulkLockToVaultAndMoveToTrash_batchProviderReadsAndCleanupHooks() =
        runTest {
            val providerIds =
                (1..5).map { idx ->
                    baseProvider.seedSms(address = "+1555000100$idx", body = "Bulk secret $idx")
                }
            reconciler.reconcileWithProvider()
            val metaIds =
                providerIds.map { providerId ->
                    vaultDao.findByProviderMessage(MessageProtocol.SMS, providerId)!!.messageMetaId
                }

            countingProvider.resetCounts()
            passbookBatches.clear()
            reminderBatches.clear()

            val locked = stateMachine.lockToVault(metaIds)
            assertEquals(5, locked.size)
            assertEquals(0, countingProvider.singleSmsReadCount)
            assertEquals(1, countingProvider.batchSmsReadCount)
            assertEquals(1, passbookBatches.size)
            assertEquals(5, passbookBatches.single().size)
            assertEquals(1, reminderBatches.size)
            assertEquals(5, reminderBatches.single().size)

            // Move encrypted vault rows to trash in a single batch without provider IO
            countingProvider.resetCounts()
            val trashed = stateMachine.moveToTrash(metaIds)
            assertEquals(5, trashed.size)
            assertEquals(0, countingProvider.singleSmsReadCount)
            assertEquals(0, countingProvider.batchSmsReadCount)
            assertTrue(vaultDao.getMessageMetasByIds(metaIds).all { it.storageState == MessageStorageState.TRASH_OWNED })
            assertTrue(vaultDao.getAllVaultedThreads().isEmpty())
            assertTrue(vaultDao.getDistinctVaultedAddresses().isEmpty())
        }

    @Test
    fun unvaultToInbox_cleansVaultedRuleEvenWhenProviderAllocatesDifferentThreadId() =
        runTest {
            val sender = "+1 (555) 234-5678"
            val providerId = baseProvider.seedSms(address = sender, body = "Private message")
            reconciler.reconcileWithProvider()
            val originalMeta = vaultDao.findByProviderMessage(MessageProtocol.SMS, providerId)!!
            val originalThreadId = originalMeta.threadId

            stateMachine.lockToVault(listOf(originalMeta.messageMetaId))
            assertNotNull(vaultDao.getVaultedThread(originalThreadId))

            // Force provider rematerialization to allocate a distinct thread ID
            countingProvider.overrideInsertedThreadId = originalThreadId + 999L
            val restored = stateMachine.unvaultToInbox(listOf(originalMeta.messageMetaId))
            assertEquals(1, restored.size)

            val restoredMeta = vaultDao.getMessageMetaById(originalMeta.messageMetaId)!!
            assertEquals(MessageStorageState.PROVIDER_BACKED, restoredMeta.storageState)
            assertEquals(originalThreadId + 999L, restoredMeta.threadId)
            assertNull(vaultDao.getVaultedThread(originalThreadId))
            assertNull(vaultDao.getVaultedThread(restoredMeta.threadId))
            assertTrue(vaultDao.getAllVaultedThreads().isEmpty())
            assertTrue(vaultDao.getDistinctVaultedAddresses().isEmpty())
        }

    @Test
    fun observeHiddenSummaryCountsAndMetrics_reflectVaultAndTrashStates() =
        runTest {
            val p1 = baseProvider.seedSms(address = "+15551112222", body = "Vault item")
            val p2 = baseProvider.seedSms(address = "+15553334444", body = "Trash item")
            reconciler.reconcileWithProvider()
            val m1 = vaultDao.findByProviderMessage(MessageProtocol.SMS, p1)!!.messageMetaId
            val m2 = vaultDao.findByProviderMessage(MessageProtocol.SMS, p2)!!.messageMetaId

            stateMachine.lockToVault(listOf(m1))
            stateMachine.moveToTrash(listOf(m2))

            assertEquals(
                HiddenMessageSummaryCounts(vaultCount = 1, trashCount = 1, vaultOriginatedTrashCount = 0),
                stateMachine.observeHiddenMessageSummaryCounts().first(),
            )
            assertEquals(
                VaultTrashInventoryMetrics(
                    vaultConversationCount = 1,
                    vaultMessageCount = 1,
                    vaultMmsPhotoCount = 0,
                    recycleBinMessageCount = 1,
                    recycleBinMmsCount = 0,
                    vaultOriginatedTrashCount = 0,
                ),
                stateMachine.observeVaultTrashInventoryMetrics().first(),
            )
        }

    @Test
    fun isThreadOrSenderMutedSuspend_usesSingleBatchedTriageLookup() =
        runTest {
            val realTriageDao = database.threadTriageStateDao()
            val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize("+1 (555) 777-8888")
            realTriageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = "sender:$normalizedSender",
                    isMuted = true,
                    updatedAtMillis = currentClockMillis,
                ),
            )
            var singleLookupCount = 0
            var batchLookupCount = 0
            val countingTriageDao =
                object : ThreadTriageStateDao by realTriageDao {
                    override suspend fun getByThreadKey(threadKey: String): ThreadTriageStateEntity? {
                        singleLookupCount++
                        return realTriageDao.getByThreadKey(threadKey)
                    }

                    override suspend fun getByThreadKeys(threadKeys: List<String>): List<ThreadTriageStateEntity> {
                        batchLookupCount++
                        return realTriageDao.getByThreadKeys(threadKeys)
                    }
                }

            val muted =
                isThreadOrSenderMutedSuspend(
                    threadTriageStateDaoProvider = { countingTriageDao },
                    threadId = 42L,
                    senderAddress = "+1 (555) 777-8888",
                )

            assertTrue(muted)
            assertEquals(0, singleLookupCount)
            assertEquals(1, batchLookupCount)
        }

    @Test
    fun mmsErrorMapper_usesPlainLanguageCopyWithoutApnJargon() {
        val mapped = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_CONFIGURATION_ERROR)
        assertFalse(mapped.userMessage.contains("APN", ignoreCase = true))
        assertFalse(mapped.userMessage.contains("Access Point Name", ignoreCase = true))
        assertTrue(mapped.userMessage.contains("mobile network settings", ignoreCase = true))
    }

    private class CountingProviderGateway(
        private val delegate: AospSimulatingTelephonyProvider,
    ) : TelephonyProviderGateway by delegate {
        var singleSmsReadCount: Int = 0
            private set
        var batchSmsReadCount: Int = 0
            private set
        var overrideInsertedThreadId: Long? = null

        fun resetCounts() {
            singleSmsReadCount = 0
            batchSmsReadCount = 0
        }

        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? {
            singleSmsReadCount++
            return delegate.readSmsEnvelope(providerSmsId)
        }

        override fun readSmsEnvelopesByIds(providerSmsIds: Collection<Long>): List<SmsEnvelope> {
            batchSmsReadCount++
            return delegate.readSmsEnvelopesByIds(providerSmsIds)
        }

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
            val inserted = delegate.insertSms(envelope)
            val overrideThread = overrideInsertedThreadId ?: return inserted
            return inserted.copy(threadId = overrideThread)
        }

        override fun insertSmsBatch(envelopes: List<SmsEnvelope>): List<InsertedProviderMessage> = super.insertSmsBatch(envelopes)
    }
}
