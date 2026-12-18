package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedDisplayTitleProjection
import com.mysmsapp.privatesms.core.database.ProviderBackedSimBackfillProjection
import com.mysmsapp.privatesms.core.database.ProviderBackedSyncKeyProjection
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
            assertEquals(0, countingDao.getHiddenMessageMetasPageCalls.get())
            assertEquals(1, countingDao.getHiddenMessageSummaryCountsCalls.get())
        }

    @Test
    fun `single-row SMS and MMS sync before initial collection sync does not skip historical messages`() =
        runTest {
            val historicalSms1 = provider.seedSms(address = "+919800000001", body = "Old SMS 1", subId = 1)
            val historicalSms2 = provider.seedSms(address = "+919800000002", body = "Old SMS 2", subId = 1)
            val historicalMms1 = seedSingleMms(address = "+919800000003", subject = "Old MMS 1", text = "Old MMS body")

            val latestSms = provider.seedSms(address = "+919800000004", body = "New SMS arrival", subId = 1)
            val latestMms = seedSingleMms(address = "+919800000005", subject = "New MMS arrival", text = "New MMS body")

            val watermarkStore = InMemoryTelephonySyncWatermarkStore()
            val reconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { clock },
                    collectionWatermarkStore = watermarkStore,
                )

            // Single-row triggers arrive before initial collection sync has run.
            val singleSmsReport = reconciler.reconcileWithProvider(triggeredUri = "content://sms/$latestSms")
            val singleMmsReport = reconciler.reconcileWithProvider(triggeredUri = "content://mms/$latestMms")
            assertEquals(1, singleSmsReport.importedProviderMessages)
            assertEquals(1, singleMmsReport.importedProviderMessages)
            assertEquals(0L, watermarkStore.getLastSmsId())
            assertEquals(0L, watermarkStore.getLastMmsId())

            // Collection sync must still import all older historical rows without duplicating latest rows.
            val collectionReport = reconciler.reconcileWithProvider()
            assertEquals(3, collectionReport.importedProviderMessages)
            assertTrue(countingDao.findByProviderMessage(MessageProtocol.SMS, historicalSms1) != null)
            assertTrue(countingDao.findByProviderMessage(MessageProtocol.SMS, historicalSms2) != null)
            assertTrue(countingDao.findByProviderMessage(MessageProtocol.SMS, latestSms) != null)
            assertTrue(countingDao.findByProviderMessage(MessageProtocol.MMS, historicalMms1) != null)
            assertTrue(countingDao.findByProviderMessage(MessageProtocol.MMS, latestMms) != null)
            assertEquals(latestSms, watermarkStore.getLastSmsId())
            assertEquals(latestMms, watermarkStore.getLastMmsId())

            // Second collection sync is a no-op with zero duplicates.
            val repeatReport = reconciler.reconcileWithProvider()
            assertEquals(0, repeatReport.importedProviderMessages)
        }

    @Test
    fun `single-row sync after gap survives process restart and still imports missed gap messages`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            context
                .getSharedPreferences(SharedPreferencesReconcilerWatermarkStore.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
            val watermarkStore = SharedPreferencesReconcilerWatermarkStore(context)

            val initialSms = provider.seedSms(address = "+919811110001", body = "Initial SMS", subId = 1)
            val initialMms = seedSingleMms(address = "+919811110002", subject = "Initial MMS", text = "Initial MMS body")

            val firstReconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { clock },
                    collectionWatermarkStore = watermarkStore,
                )
            assertEquals(2, firstReconciler.reconcileWithProvider().importedProviderMessages)

            // Gap messages arrive without triggering collection sync, then a higher-ID single-row sync arrives.
            val gapSms = provider.seedSms(address = "+919811110003", body = "Gap SMS", subId = 1)
            val gapMms = seedSingleMms(address = "+919811110004", subject = "Gap MMS", text = "Gap MMS body")
            val newerSms = provider.seedSms(address = "+919811110005", body = "Newer SMS", subId = 1)
            val newerMms = seedSingleMms(address = "+919811110006", subject = "Newer MMS", text = "Newer MMS body")

            assertEquals(1, firstReconciler.reconcileWithProvider("content://sms/$newerSms").importedProviderMessages)
            assertEquals(1, firstReconciler.reconcileWithProvider("content://mms/$newerMms").importedProviderMessages)

            // Simulate process restart with a fresh reconciler sharing the persisted watermark store.
            val restartedReconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { clock },
                    collectionWatermarkStore = SharedPreferencesReconcilerWatermarkStore(context),
                )
            val recoveryReport = restartedReconciler.reconcileWithProvider()
            assertEquals(2, recoveryReport.importedProviderMessages)
            assertTrue(countingDao.findByProviderMessage(MessageProtocol.SMS, initialSms) != null)
            assertTrue(countingDao.findByProviderMessage(MessageProtocol.MMS, initialMms) != null)
            assertTrue(countingDao.findByProviderMessage(MessageProtocol.SMS, gapSms) != null)
            assertTrue(countingDao.findByProviderMessage(MessageProtocol.MMS, gapMms) != null)
            assertTrue(countingDao.findByProviderMessage(MessageProtocol.SMS, newerSms) != null)
            assertTrue(countingDao.findByProviderMessage(MessageProtocol.MMS, newerMms) != null)
        }

    private fun seedSingleMms(
        address: String,
        subject: String,
        text: String,
    ): Long =
        provider.seedGroupMms(
            subject = subject,
            addresses =
                listOf(
                    MmsAddressEntry(0, address, MmsAddressEntry.PDU_HEADER_FROM),
                    MmsAddressEntry(1, "+919833330001", MmsAddressEntry.PDU_HEADER_TO),
                ),
            parts =
                listOf(
                    AospSimulatingTelephonyProvider.SeedPartSpec(
                        seq = 0,
                        contentType = "text/plain",
                        textContent = text,
                    ),
                ),
        )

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
            assertEquals(0, countingDao.getMessagesByStateCalls.get())
            assertEquals(1, countingDao.getProviderBackedDisplayTitlesPageCalls.get())
            assertEquals(2, transactionCount.get())
        }

    @Test
    fun `cold start ensureBaselineHydrated pages sync keys with zero getMessagesByState calls`() =
        runTest {
            val existingCount = TelephonySyncReconciler.PROJECTION_PAGE_SIZE + 25
            for (i in 1..existingCount) {
                val smsId = provider.seedSms(address = "+91985555000${i % 5}", body = "Pre-existing #$i", subId = 1)
                countingDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 700L + (i % 5),
                        address = "+91985555000${i % 5}",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = smsId,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = clock + i,
                        isRead = true,
                        displayTitle = "+91985555000${i % 5}",
                        previewSummary = "Pre-existing #$i",
                        createdAtMillis = clock,
                        updatedAtMillis = clock,
                        subscriptionId = 1,
                        simSlot = 1,
                    ),
                )
            }
            val newSmsId = provider.seedSms(address = "+919855559999", body = "Brand new after cold start", subId = 1)

            val freshReconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    activeSimProvider = countingSimProvider(AtomicInteger(0)),
                    clockMillis = { clock },
                )
            countingDao.resetCounters()

            val report = freshReconciler.reconcileWithProvider()

            assertEquals(1, report.importedProviderMessages)
            assertEquals(0, countingDao.getMessagesByStateCalls.get())
            assertEquals(0, countingDao.getProviderBackedMessagesByStateCalls.get())
            assertTrue(
                "Expected >= 2 sync key pages, got ${countingDao.getProviderBackedSyncKeysPageCalls.get()}",
                countingDao.getProviderBackedSyncKeysPageCalls.get() >= 2,
            )
            assertTrue(countingDao.findByProviderMessage(MessageProtocol.SMS, newSmsId) != null)
        }

    @Test
    fun `refreshContactDisplayTitlesIfNeeded pages across multiple projection pages with zero getMessagesByState calls`() =
        runTest {
            val rowCount = TelephonySyncReconciler.PROJECTION_PAGE_SIZE + 20
            val contactLookupCalls = AtomicInteger(0)
            val transactionCount = AtomicInteger(0)
            var firstId = 0L
            var lastId = 0L
            for (i in 1..rowCount) {
                val insertedId =
                    countingDao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 800L + (i % 4),
                            address = "+91986666000${i % 4}",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = i.toLong(),
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = clock + i,
                            isRead = true,
                            displayTitle = "+91986666000${i % 4}",
                            previewSummary = "Title row $i",
                            createdAtMillis = clock,
                            updatedAtMillis = clock,
                        ),
                    )
                if (i == 1) firstId = insertedId
                if (i == rowCount) lastId = insertedId
            }

            val reconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    contactsResolver = countingContactsResolver(contactLookupCalls) { true },
                    runInTransaction = { block ->
                        transactionCount.incrementAndGet()
                        block()
                    },
                    clockMillis = { clock },
                )
            countingDao.resetCounters()

            val updatedCount = reconciler.refreshContactDisplayTitlesIfNeeded(force = true)

            assertEquals(rowCount, updatedCount)
            assertEquals(0, countingDao.getMessagesByStateCalls.get())
            assertEquals(0, countingDao.getProviderBackedMessagesByStateCalls.get())
            assertTrue(
                "Expected >= 2 display title pages, got ${countingDao.getProviderBackedDisplayTitlesPageCalls.get()}",
                countingDao.getProviderBackedDisplayTitlesPageCalls.get() >= 2,
            )
            assertEquals(6, transactionCount.get())
            assertEquals("Named +919866660001", countingDao.getMessageMetaById(firstId)?.displayTitle)
            assertEquals("Named +919866660000", countingDao.getMessageMetaById(lastId)?.displayTitle)
        }

    @Test
    fun `backfillSimMetadataIfNeeded pages missing SIM projections and uses targeted updates without getMessagesByState`() =
        runTest {
            val resolvableCount = SimMetadataBackfillHelper.BACKFILL_CHUNK_SIZE + 15
            val insertedResolvableIds =
                seedMissingSimSmsRows(
                    count = resolvableCount,
                    subId = 1,
                    threadBase = 900L,
                    addressPrefix = "+91987777000",
                    bodyPrefix = "Backfill SMS",
                )
            seedMissingSimSmsRows(
                count = 10,
                subId = -1,
                threadBase = 950L,
                addressPrefix = "+91988888000",
                bodyPrefix = "Unknown SIM",
                timestampOffset = 10_000L,
            )

            val simCalls = AtomicInteger(0)
            val reconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    activeSimProvider = countingSimProvider(simCalls),
                    clockMillis = { clock },
                )
            countingDao.resetCounters()

            val updatedCount = reconciler.backfillSimMetadataIfNeeded()

            assertEquals(resolvableCount, updatedCount)
            assertEquals(0, countingDao.getMessagesByStateCalls.get())
            assertEquals(0, countingDao.getProviderBackedMessagesByStateCalls.get())
            assertEquals(0, countingDao.updateMessageMetaCalls.get())
            assertEquals(resolvableCount, countingDao.updateProviderBackedSimMetadataCalls.get())
            assertTrue(
                "Expected >= 2 backfill pages, got ${countingDao.getProviderBackedMissingSimMetadataPageCalls.get()}",
                countingDao.getProviderBackedMissingSimMetadataPageCalls.get() >= 2,
            )
            assertEquals(1, simCalls.get())
            assertEquals(1, countingDao.getMessageMetaById(insertedResolvableIds.first())?.simSlot)
            assertEquals(1, countingDao.getMessageMetaById(insertedResolvableIds.last())?.simSlot)

            // Second pass terminates cleanly over the remaining unresolvable rows with zero updates
            countingDao.resetCounters()
            assertEquals(0, reconciler.backfillSimMetadataIfNeeded())
            assertEquals(0, countingDao.getMessagesByStateCalls.get())
            assertEquals(1, countingDao.getProviderBackedMissingSimMetadataPageCalls.get())
        }

    @Suppress("LongParameterList")
    private suspend fun seedMissingSimSmsRows(
        count: Int,
        subId: Int,
        threadBase: Long,
        addressPrefix: String,
        bodyPrefix: String,
        timestampOffset: Long = 0L,
    ): List<Long> =
        (1..count).map { i ->
            val address = "$addressPrefix${i % 5}"
            val smsId = provider.seedSms(address = address, body = "$bodyPrefix #$i", subId = subId)
            countingDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadBase + (i % 5),
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = smsId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = clock + timestampOffset + i,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = "$bodyPrefix #$i",
                    createdAtMillis = clock,
                    updatedAtMillis = clock,
                    subscriptionId = null,
                    simSlot = null,
                ),
            )
        }

    @Test
    fun `paged sync, title refresh, and SIM backfill terminate cleanly on non-advancing cursor`() =
        runTest {
            val syncPageCalls = AtomicInteger(0)
            val titlePageCalls = AtomicInteger(0)
            val simPageCalls = AtomicInteger(0)
            val nonAdvancingDao =
                object : VaultTrashDao by countingDao {
                    override suspend fun getProviderBackedSyncKeysPage(
                        afterMessageMetaId: Long,
                        limit: Int,
                    ): List<ProviderBackedSyncKeyProjection> {
                        syncPageCalls.incrementAndGet()
                        return List(limit) {
                            ProviderBackedSyncKeyProjection(
                                messageMetaId = afterMessageMetaId,
                                protocol = MessageProtocol.SMS,
                                providerMessageId = 1L,
                            )
                        }
                    }

                    override suspend fun getProviderBackedDisplayTitlesPage(
                        afterMessageMetaId: Long,
                        limit: Int,
                    ): List<ProviderBackedDisplayTitleProjection> {
                        titlePageCalls.incrementAndGet()
                        return List(limit) {
                            ProviderBackedDisplayTitleProjection(
                                messageMetaId = afterMessageMetaId,
                                threadId = 1L,
                                protocol = MessageProtocol.SMS,
                                address = "+919800000001",
                                displayTitle = "+919800000001",
                            )
                        }
                    }

                    override suspend fun getProviderBackedMissingSimMetadataPage(
                        afterMessageMetaId: Long,
                        limit: Int,
                    ): List<ProviderBackedSimBackfillProjection> {
                        simPageCalls.incrementAndGet()
                        return List(limit) {
                            ProviderBackedSimBackfillProjection(
                                messageMetaId = afterMessageMetaId,
                                protocol = MessageProtocol.SMS,
                                providerMessageId = 1L,
                                subscriptionId = null,
                                simSlot = null,
                            )
                        }
                    }
                }

            val reconciler =
                TelephonySyncReconciler(
                    dao = nonAdvancingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { clock },
                )

            reconciler.reconcileWithProvider()
            reconciler.refreshContactDisplayTitlesIfNeeded(force = true)
            reconciler.backfillSimMetadataIfNeeded()

            assertEquals(1, syncPageCalls.get())
            assertEquals(1, titlePageCalls.get())
            assertEquals(1, simPageCalls.get())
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
        val getProviderBackedMessagesByStateCalls = AtomicInteger(0)
        val getHiddenMessageMetasPageCalls = AtomicInteger(0)
        val getHiddenMessageSummaryCountsCalls = AtomicInteger(0)
        val getProviderBackedSyncKeysPageCalls = AtomicInteger(0)
        val getProviderBackedDisplayTitlesPageCalls = AtomicInteger(0)
        val getProviderBackedMissingSimMetadataPageCalls = AtomicInteger(0)
        val updateProviderBackedSimMetadataCalls = AtomicInteger(0)
        val updateMessageMetaCalls = AtomicInteger(0)
        val deleteMessageMetaByIdCalls = AtomicInteger(0)
        val deleteMessageMetasByIdsCalls = AtomicInteger(0)
        val perRowTitleAndFtsCalls = AtomicInteger(0)

        fun resetCounters() {
            getMessagesByStateCalls.set(0)
            getProviderBackedMessagesByStateCalls.set(0)
            getHiddenMessageMetasPageCalls.set(0)
            getHiddenMessageSummaryCountsCalls.set(0)
            getProviderBackedSyncKeysPageCalls.set(0)
            getProviderBackedDisplayTitlesPageCalls.set(0)
            getProviderBackedMissingSimMetadataPageCalls.set(0)
            updateProviderBackedSimMetadataCalls.set(0)
            updateMessageMetaCalls.set(0)
            deleteMessageMetaByIdCalls.set(0)
            deleteMessageMetasByIdsCalls.set(0)
            perRowTitleAndFtsCalls.set(0)
        }

        override suspend fun getMessagesByState(state: MessageStorageState): List<MessageMetaEntity> {
            getMessagesByStateCalls.incrementAndGet()
            if (state == MessageStorageState.PROVIDER_BACKED) {
                getProviderBackedMessagesByStateCalls.incrementAndGet()
            }
            return delegate.getMessagesByState(state)
        }

        override suspend fun getHiddenMessageMetasPage(
            afterMessageMetaId: Long,
            limit: Int,
        ): List<MessageMetaEntity> {
            getHiddenMessageMetasPageCalls.incrementAndGet()
            return delegate.getHiddenMessageMetasPage(afterMessageMetaId, limit)
        }

        override suspend fun getHiddenMessageSummaryCounts(): com.mysmsapp.privatesms.core.database.HiddenMessageSummaryCounts {
            getHiddenMessageSummaryCountsCalls.incrementAndGet()
            return delegate.getHiddenMessageSummaryCounts()
        }

        override suspend fun getProviderBackedSyncKeysPage(
            afterMessageMetaId: Long,
            limit: Int,
        ): List<ProviderBackedSyncKeyProjection> {
            getProviderBackedSyncKeysPageCalls.incrementAndGet()
            return delegate.getProviderBackedSyncKeysPage(afterMessageMetaId, limit)
        }

        override suspend fun getProviderBackedDisplayTitlesPage(
            afterMessageMetaId: Long,
            limit: Int,
        ): List<ProviderBackedDisplayTitleProjection> {
            getProviderBackedDisplayTitlesPageCalls.incrementAndGet()
            return delegate.getProviderBackedDisplayTitlesPage(afterMessageMetaId, limit)
        }

        override suspend fun getProviderBackedMissingSimMetadataPage(
            afterMessageMetaId: Long,
            limit: Int,
        ): List<ProviderBackedSimBackfillProjection> {
            getProviderBackedMissingSimMetadataPageCalls.incrementAndGet()
            return delegate.getProviderBackedMissingSimMetadataPage(afterMessageMetaId, limit)
        }

        override suspend fun updateProviderBackedSimMetadata(
            messageMetaId: Long,
            subscriptionId: Int?,
            simSlot: Int?,
            updatedAtMillis: Long,
        ): Int {
            updateProviderBackedSimMetadataCalls.incrementAndGet()
            return delegate.updateProviderBackedSimMetadata(
                messageMetaId = messageMetaId,
                subscriptionId = subscriptionId,
                simSlot = simSlot,
                updatedAtMillis = updatedAtMillis,
            )
        }

        override suspend fun updateMessageMeta(entity: MessageMetaEntity) {
            updateMessageMetaCalls.incrementAndGet()
            delegate.updateMessageMeta(entity)
        }

        override suspend fun deleteMessageMetaById(messageMetaId: Long) {
            deleteMessageMetaByIdCalls.incrementAndGet()
            delegate.deleteMessageMetaById(messageMetaId)
        }

        override suspend fun deleteMessageMetasByIds(ids: List<Long>) {
            deleteMessageMetasByIdsCalls.incrementAndGet()
            delegate.deleteMessageMetasByIds(ids)
        }
    }
}
