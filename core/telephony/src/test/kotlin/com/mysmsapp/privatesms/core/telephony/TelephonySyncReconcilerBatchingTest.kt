package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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
class TelephonySyncReconcilerBatchingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var countingDao: CountingVaultTrashDao
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var stateMachine: VaultTrashStateMachine
    private val clock = 1_730_000_000_000L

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
        countingDao = CountingVaultTrashDao(database.vaultTrashDao())
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms"))
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
        stateMachine =
            VaultTrashStateMachine(
                dao = countingDao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { clock },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `reconcileWithProvider single-row fast path counts hidden messages via bounded pages with zero getMessagesByState calls`() =
        runTest {
            val reconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { clock },
                )

            seedHiddenRows(count = 620)
            val smsId = provider.seedSms(address = "+919876543210", body = "Single row arrival")
            countingDao.resetCounters()

            val report = reconciler.reconcileWithProvider(triggeredUri = "content://sms/$smsId")

            assertEquals(1, report.importedProviderMessages)
            assertEquals(310, report.preservedVaultMessages)
            assertEquals(310, report.preservedTrashMessages)
            assertEquals(0, countingDao.getMessagesByStateCalls.get())
            assertTrue(countingDao.getHiddenMessageMetasPageCalls.get() >= 2)
        }

    @Test
    fun `collection sync batches pruning, chunked transactions, and caches SIM and contact lookups per pass`() =
        runTest {
            val simMetadataCalls = AtomicInteger(0)
            val contactLookupCalls = AtomicInteger(0)
            val transactionCount = AtomicInteger(0)
            val reconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    activeSimProvider = countingSimProvider(simMetadataCalls),
                    contactsResolver = countingContactsResolver(contactLookupCalls) { true },
                    runInTransaction = { block ->
                        transactionCount.incrementAndGet()
                        block()
                    },
                    clockMillis = { clock },
                )

            val seededSmsIds = seedBulkSmsAndMms(smsCount = 250, mmsCount = 20)
            countingDao.resetCounters()

            val importReport = reconciler.reconcileWithProvider()
            assertEquals(270, importReport.importedProviderMessages)
            assertTrue("Expected chunked transactions <= 10, got ${transactionCount.get()}", transactionCount.get() in 1..10)
            assertEquals(1, simMetadataCalls.get())
            assertTrue("Expected deduplicated contact lookups <= 10, got ${contactLookupCalls.get()}", contactLookupCalls.get() <= 10)

            seededSmsIds.take(60).forEach { provider.deleteSms(it) }
            countingDao.resetCounters()
            transactionCount.set(0)

            val pruneReport = reconciler.reconcileWithProvider()
            assertEquals(60, pruneReport.prunedExternallyDeletedProviderMessages)
            assertEquals(0, countingDao.deleteMessageMetaByIdCalls.get())
            assertTrue(countingDao.deleteMessageMetasByIdsCalls.get() >= 1)
            assertTrue(transactionCount.get() <= 2)
        }

    @Test
    fun `refreshContactDisplayTitlesIfNeeded batches title updates in chunked transactions instead of per-row transactions`() =
        runTest {
            var resolveContacts = false
            val contactLookupCalls = AtomicInteger(0)
            val transactionCount = AtomicInteger(0)
            val reconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    contactsResolver = countingContactsResolver(contactLookupCalls) { resolveContacts },
                    runInTransaction = { block ->
                        transactionCount.incrementAndGet()
                        block()
                    },
                    clockMillis = { clock },
                )

            for (i in 1..150) {
                provider.seedSms(address = "+91984444000${i % 3}", body = "Body $i")
            }
            reconciler.reconcileWithProvider()

            resolveContacts = true
            countingDao.resetCounters()
            transactionCount.set(0)

            val updatedCount = reconciler.refreshContactDisplayTitlesIfNeeded()
            assertEquals(150, updatedCount)
            assertEquals(0, countingDao.perRowTitleAndFtsCalls.get())
            assertEquals(2, transactionCount.get())
        }

    private suspend fun seedHiddenRows(count: Int) {
        for (i in 1..count) {
            val state = if (i % 2 == 0) MessageStorageState.VAULT_OWNED else MessageStorageState.TRASH_OWNED
            countingDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = 500L + (i % 10),
                    address = "+9198000000${i % 10}",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = state,
                    timestampMillis = clock + i,
                    isRead = true,
                    displayTitle = "Hidden $i",
                    previewSummary = "Hidden preview $i",
                    createdAtMillis = clock,
                    updatedAtMillis = clock,
                ),
            )
        }
    }

    private fun seedBulkSmsAndMms(
        smsCount: Int,
        mmsCount: Int,
    ): List<Long> {
        val smsIds =
            (1..smsCount).map { i ->
                provider.seedSms(address = "+91981111000${i % 5}", body = "Batched SMS #$i", subId = 1)
            }
        for (i in 1..mmsCount) {
            provider.seedGroupMms(
                subject = "MMS #$i",
                addresses =
                    listOf(
                        MmsAddressEntry(0, "+91982222000${i % 4}", MmsAddressEntry.PDU_HEADER_FROM),
                        MmsAddressEntry(1, "+919833330001", MmsAddressEntry.PDU_HEADER_TO),
                    ),
                parts =
                    listOf(
                        AospSimulatingTelephonyProvider.SeedPartSpec(
                            seq = 0,
                            contentType = "text/plain",
                            textContent = "MMS body $i",
                        ),
                    ),
            )
        }
        return smsIds
    }

    private fun countingSimProvider(calls: AtomicInteger): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> {
                calls.incrementAndGet()
                return listOf(
                    ActiveSimSlot(
                        subscriptionId = 1,
                        simSlotIndex = 0,
                        displayName = "SIM 1",
                        carrierName = "Jio",
                        phoneNumber = null,
                    ),
                )
            }

            override fun getDefaultSmsSubscriptionId(): Int = 1
        }

    private fun countingContactsResolver(
        calls: AtomicInteger,
        hasPermission: () -> Boolean,
    ): ContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = hasPermission()

            override fun lookupByPhoneNumber(address: String): ContactSummary? {
                if (!hasPermission()) return null
                calls.incrementAndGet()
                return ContactSummary(displayName = "Named $address", phoneNumber = address)
            }

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = emptyList()

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
        }

    private class CountingVaultTrashDao(
        private val delegate: VaultTrashDao,
    ) : VaultTrashDao by delegate {
        val getMessagesByStateCalls = AtomicInteger(0)
        val getHiddenMessageMetasPageCalls = AtomicInteger(0)
        val deleteMessageMetaByIdCalls = AtomicInteger(0)
        val deleteMessageMetasByIdsCalls = AtomicInteger(0)
        val perRowTitleAndFtsCalls = AtomicInteger(0)

        fun resetCounters() {
            getMessagesByStateCalls.set(0)
            getHiddenMessageMetasPageCalls.set(0)
            deleteMessageMetaByIdCalls.set(0)
            deleteMessageMetasByIdsCalls.set(0)
            perRowTitleAndFtsCalls.set(0)
        }

        override suspend fun getMessagesByState(state: MessageStorageState): List<MessageMetaEntity> {
            getMessagesByStateCalls.incrementAndGet()
            return delegate.getMessagesByState(state)
        }

        override suspend fun getHiddenMessageMetasPage(
            afterMessageMetaId: Long,
            limit: Int,
        ): List<MessageMetaEntity> {
            getHiddenMessageMetasPageCalls.incrementAndGet()
            return delegate.getHiddenMessageMetasPage(afterMessageMetaId, limit)
        }

        override suspend fun deleteMessageMetaById(messageMetaId: Long) {
            deleteMessageMetaByIdCalls.incrementAndGet()
            delegate.deleteMessageMetaById(messageMetaId)
        }

        override suspend fun deleteMessageMetasByIds(ids: List<Long>) {
            deleteMessageMetasByIdsCalls.incrementAndGet()
            delegate.deleteMessageMetasByIds(ids)
        }

        override suspend fun updateProviderBackedDisplayTitleAndFts(
            messageMetaId: Long,
            displayTitle: String,
            updatedAtMillis: Long,
        ): Int {
            perRowTitleAndFtsCalls.incrementAndGet()
            return delegate.updateProviderBackedDisplayTitleAndFts(messageMetaId, displayTitle, updatedAtMillis)
        }
    }
}
