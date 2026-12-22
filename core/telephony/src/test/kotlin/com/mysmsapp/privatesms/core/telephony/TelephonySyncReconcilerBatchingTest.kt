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
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
            assertEquals(0, countingDao.findByProviderMessageCalls.get())
            assertEquals(4, countingDao.findExistingProviderMessageIdsCalls.get())

            val prunedProviderIds = seededSmsIds.take(60)
            val prunedMetaIds =
                prunedProviderIds.mapNotNull { pid ->
                    database.vaultTrashDao().findByProviderMessage(MessageProtocol.SMS, pid)?.messageMetaId
                }
            val retainedMetaId =
                database.vaultTrashDao().findByProviderMessage(MessageProtocol.SMS, seededSmsIds.last())!!.messageMetaId
            assertEquals(60, prunedMetaIds.size)
            assertEquals(60, database.vaultTrashDao().getFtsSearchableBodiesByIds(prunedMetaIds).size)

            prunedProviderIds.forEach { provider.deleteSms(it) }
            countingDao.resetCounters()
            transactionCount.set(0)

            val pruneReport = reconciler.reconcileWithProvider()
            assertEquals(60, pruneReport.prunedExternallyDeletedProviderMessages)
            assertEquals(0, countingDao.deleteMessageMetaByIdCalls.get())
            assertTrue(countingDao.deleteMessageMetasByIdsCalls.get() >= 1)
            assertEquals(0, countingDao.deleteFtsEntryCalls.get())
            assertTrue(countingDao.deleteFtsEntriesByIdsCalls.get() >= 1)
            assertTrue(transactionCount.get() <= 2)
            assertTrue(database.vaultTrashDao().getFtsSearchableBodiesByIds(prunedMetaIds).isEmpty())
            assertEquals(1, database.vaultTrashDao().getFtsSearchableBodiesByIds(listOf(retainedMetaId)).size)
        }

    @Test
    fun `batch import keeps duplicate IDs within a chunk and auto-vaulted messages idempotent with zero per-row lookups`() =
        runTest {
            val vaultedAddress = "+919899990001"
            val vaultedSmsId = provider.seedSms(address = vaultedAddress, body = "Vaulted SMS", subId = 1)
            val normalSmsId = provider.seedSms(address = "+919899990002", body = "Normal SMS", subId = 1)
            val vaultedMmsId = seedSingleMms(address = vaultedAddress, subject = "Vaulted MMS", text = "Vaulted MMS body")
            val normalMmsId = seedSingleMms(address = "+919899990003", subject = "Normal MMS", text = "Normal MMS body")

            countingDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 99_999L,
                    normalizedAddressKey = vaultedAddress,
                    lockedAtMillis = clock,
                ),
            )

            val duplicatingGateway =
                object : TelephonyProviderGateway by provider {
                    override fun readSmsEnvelopesByIds(providerSmsIds: Collection<Long>): List<SmsEnvelope> {
                        val rows = provider.readSmsEnvelopesByIds(providerSmsIds)
                        return rows + rows
                    }

                    override fun readMmsRecordsByIds(providerPduIds: Collection<Long>): List<ProviderMmsRecord> {
                        val rows = provider.readMmsRecordsByIds(providerPduIds)
                        return rows + rows
                    }
                }

            val reconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = duplicatingGateway,
                    stateMachine = stateMachine,
                    clockMillis = { clock },
                )
            countingDao.resetCounters()

            val report = reconciler.reconcileWithProvider()

            assertEquals(4, report.importedProviderMessages)
            assertEquals(2, report.autoVaultedIncomingMessages)
            assertEquals(0, countingDao.findByProviderMessageCalls.get())
            assertEquals(2, countingDao.findExistingProviderMessageIdsCalls.get())
            assertEquals(2, database.vaultTrashDao().getMessagesByState(MessageStorageState.PROVIDER_BACKED).size)
            assertEquals(2, database.vaultTrashDao().getMessagesByState(MessageStorageState.VAULT_OWNED).size)
            assertTrue(database.vaultTrashDao().findByProviderMessage(MessageProtocol.SMS, normalSmsId) != null)
            assertTrue(database.vaultTrashDao().findByProviderMessage(MessageProtocol.MMS, normalMmsId) != null)
            assertTrue(database.vaultTrashDao().findByProviderMessage(MessageProtocol.SMS, vaultedSmsId) == null)
            assertTrue(database.vaultTrashDao().findByProviderMessage(MessageProtocol.MMS, vaultedMmsId) == null)
        }

    @Test
    fun `batch import skips batch provider lookup when all records in writeChunk are already tracked`() =
        runTest {
            val existingSmsId = provider.seedSms(address = "+919899990010", body = "Already tracked SMS", subId = 1)
            val existingMmsId = seedSingleMms(address = "+919899990011", subject = "Already tracked MMS", text = "Tracked MMS")
            val existingSmsEnvelope = provider.readSmsEnvelopesByIds(listOf(existingSmsId))
            val existingMmsRecord = provider.readMmsRecordsByIds(listOf(existingMmsId))

            var returnAlreadyTrackedRows = false
            val trackedChunkGateway =
                object : TelephonyProviderGateway by provider {
                    override fun querySmsSyncDelta(
                        afterProviderId: Long,
                        limit: Int,
                    ): ProviderSyncDelta =
                        if (returnAlreadyTrackedRows && afterProviderId < existingSmsId + 100L) {
                            ProviderSyncDelta(
                                newRows =
                                    listOf(
                                        ProviderMessageMetadata(
                                            providerId = existingSmsId + 100L,
                                            dateEpochMillis = clock,
                                            isRead = true,
                                            subId = 1,
                                        ),
                                    ),
                                totalProviderRowCount = null,
                            )
                        } else {
                            provider.querySmsSyncDelta(afterProviderId, limit)
                        }

                    override fun queryMmsSyncDelta(
                        afterProviderId: Long,
                        limit: Int,
                    ): ProviderSyncDelta =
                        if (returnAlreadyTrackedRows && afterProviderId < existingMmsId + 100L) {
                            ProviderSyncDelta(
                                newRows =
                                    listOf(
                                        ProviderMessageMetadata(
                                            providerId = existingMmsId + 100L,
                                            dateEpochMillis = clock,
                                            isRead = true,
                                            subId = 1,
                                        ),
                                    ),
                                totalProviderRowCount = null,
                            )
                        } else {
                            provider.queryMmsSyncDelta(afterProviderId, limit)
                        }

                    override fun readSmsEnvelopesByIds(providerSmsIds: Collection<Long>): List<SmsEnvelope> =
                        if (returnAlreadyTrackedRows) existingSmsEnvelope else provider.readSmsEnvelopesByIds(providerSmsIds)

                    override fun readMmsRecordsByIds(providerPduIds: Collection<Long>): List<ProviderMmsRecord> =
                        if (returnAlreadyTrackedRows) existingMmsRecord else provider.readMmsRecordsByIds(providerPduIds)
                }

            val reconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = trackedChunkGateway,
                    stateMachine = stateMachine,
                    clockMillis = { clock },
                )
            assertEquals(2, reconciler.reconcileWithProvider().importedProviderMessages)

            returnAlreadyTrackedRows = true
            countingDao.resetCounters()

            val secondReport = reconciler.reconcileWithProvider()
            assertEquals(0, secondReport.importedProviderMessages)
            assertEquals(0, countingDao.findByProviderMessageCalls.get())
            assertEquals(0, countingDao.findExistingProviderMessageIdsCalls.get())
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
    fun `paged sync and title refresh terminate cleanly on non-advancing cursor`() =
        runTest {
            val syncPageCalls = AtomicInteger(0)
            val titlePageCalls = AtomicInteger(0)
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

            assertEquals(1, syncPageCalls.get())
            assertEquals(1, titlePageCalls.get())
        }

    @Test
    fun `single-row SMS and MMS reconciliation evicts idle per-row mutexes after 1000 distinct rows`() =
        runTest {
            val reconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { clock },
                )

            var totalImported = 0
            for (i in 1..500) {
                val smsId = provider.seedSms(address = "+91987700${i % 1000}", body = "SMS #$i", subId = 1)
                totalImported +=
                    reconciler
                        .reconcileWithProvider(triggeredUri = "content://sms/$smsId", includeHiddenCounts = false)
                        .importedProviderMessages
            }
            for (i in 1..500) {
                val mmsId = seedSingleMms(address = "+91987800${i % 1000}", subject = "MMS #$i", text = "Body #$i")
                totalImported +=
                    reconciler
                        .reconcileWithProvider(triggeredUri = "content://mms/$mmsId", includeHiddenCounts = false)
                        .importedProviderMessages
            }

            assertEquals(1_000, totalImported)
            assertEquals(0, reconciler.activePerRowLockCount())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `concurrent single-row reconciliations for same row serialize cleanly and evict lock after last waiter`() =
        runTest {
            val smsId = provider.seedSms(address = "+919879000001", body = "Contended SMS", subId = 1)
            val firstEntered = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val findCalls = AtomicInteger(0)
            val activeInCritical = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)

            val gatedDao =
                object : VaultTrashDao by countingDao {
                    override suspend fun findByProviderMessage(
                        protocol: MessageProtocol,
                        providerMessageId: Long,
                    ): MessageMetaEntity? {
                        val callIndex = findCalls.incrementAndGet()
                        val current = activeInCritical.incrementAndGet()
                        maxConcurrent.accumulateAndGet(current, ::maxOf)
                        return try {
                            if (callIndex == 1) {
                                firstEntered.complete(Unit)
                                releaseFirst.await()
                            }
                            countingDao.findByProviderMessage(protocol, providerMessageId)
                        } finally {
                            activeInCritical.decrementAndGet()
                        }
                    }
                }

            val reconciler =
                TelephonySyncReconciler(
                    dao = gatedDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { clock },
                )

            val first = launch { reconciler.reconcileWithProvider("content://sms/$smsId", includeHiddenCounts = false) }
            runCurrent()
            assertTrue(firstEntered.isCompleted)
            assertEquals(1, reconciler.activePerRowLockCount())

            val second = launch { reconciler.reconcileWithProvider("content://sms/$smsId", includeHiddenCounts = false) }
            runCurrent()
            assertEquals(1, reconciler.activePerRowLockCount())
            assertEquals(1, findCalls.get())

            releaseFirst.complete(Unit)
            first.join()
            second.join()

            assertEquals(1, maxConcurrent.get())
            assertEquals(2, findCalls.get())
            assertEquals(0, reconciler.activePerRowLockCount())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `single-row reconciliation evicts per-row mutex on exception and coroutine cancellation`() =
        runTest {
            val failingSmsId = provider.seedSms(address = "+919879000002", body = "Failing SMS", subId = 1)
            val cancelledSmsId = provider.seedSms(address = "+919879000003", body = "Cancelled SMS", subId = 1)
            val holderEntered = CompletableDeferred<Unit>()
            val neverComplete = CompletableDeferred<Unit>()

            val faultInjectingDao =
                object : VaultTrashDao by countingDao {
                    override suspend fun findByProviderMessage(
                        protocol: MessageProtocol,
                        providerMessageId: Long,
                    ): MessageMetaEntity? {
                        if (providerMessageId == failingSmsId) {
                            throw IllegalStateException("Simulated lookup failure")
                        }
                        if (providerMessageId == cancelledSmsId) {
                            holderEntered.complete(Unit)
                            neverComplete.await()
                        }
                        return countingDao.findByProviderMessage(protocol, providerMessageId)
                    }
                }

            val reconciler =
                TelephonySyncReconciler(
                    dao = faultInjectingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { clock },
                )

            try {
                reconciler.reconcileWithProvider("content://sms/$failingSmsId", includeHiddenCounts = false)
                fail("Expected IllegalStateException to propagate")
            } catch (_: IllegalStateException) {
                // Expected exception path
            }
            assertEquals(0, reconciler.activePerRowLockCount())

            val holder =
                launch { reconciler.reconcileWithProvider("content://sms/$cancelledSmsId", includeHiddenCounts = false) }
            runCurrent()
            assertTrue(holderEntered.isCompleted)
            assertEquals(1, reconciler.activePerRowLockCount())

            val waiter =
                launch { reconciler.reconcileWithProvider("content://sms/$cancelledSmsId", includeHiddenCounts = false) }
            runCurrent()
            assertEquals(1, reconciler.activePerRowLockCount())

            waiter.cancelAndJoin()
            assertEquals(1, reconciler.activePerRowLockCount())

            holder.cancelAndJoin()
            assertEquals(0, reconciler.activePerRowLockCount())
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
        val deleteFtsEntryCalls = AtomicInteger(0)
        val deleteFtsEntriesByIdsCalls = AtomicInteger(0)
        val findByProviderMessageCalls = AtomicInteger(0)
        val findExistingProviderMessageIdsCalls = AtomicInteger(0)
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
            deleteFtsEntryCalls.set(0)
            deleteFtsEntriesByIdsCalls.set(0)
            findByProviderMessageCalls.set(0)
            findExistingProviderMessageIdsCalls.set(0)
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

        override suspend fun deleteFtsEntry(messageMetaId: Long) {
            deleteFtsEntryCalls.incrementAndGet()
            delegate.deleteFtsEntry(messageMetaId)
        }

        override suspend fun deleteFtsEntriesByIds(messageMetaIds: List<Long>) {
            deleteFtsEntriesByIdsCalls.incrementAndGet()
            delegate.deleteFtsEntriesByIds(messageMetaIds)
        }

        override suspend fun findByProviderMessage(
            protocol: MessageProtocol,
            providerMessageId: Long,
        ): MessageMetaEntity? {
            findByProviderMessageCalls.incrementAndGet()
            return delegate.findByProviderMessage(protocol, providerMessageId)
        }

        override suspend fun findExistingProviderMessageIds(
            protocol: MessageProtocol,
            providerMessageIds: List<Long>,
        ): List<Long> {
            findExistingProviderMessageIdsCalls.incrementAndGet()
            return delegate.findExistingProviderMessageIds(protocol, providerMessageIds)
        }
    }
}
