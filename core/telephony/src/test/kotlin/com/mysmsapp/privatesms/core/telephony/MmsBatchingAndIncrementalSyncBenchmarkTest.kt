package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LargeClass")
class MmsBatchingAndIncrementalSyncBenchmarkTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao
    private lateinit var crypto: TinkStreamingAttachmentCrypto

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        dao = database.vaultTrashDao()
        crypto =
            TinkStreamingAttachmentCrypto(
                appFilesDir = tempFolder.newFolder("bench_vault_files"),
                keyWrapper = EphemeralAesGcmKeyWrapper(),
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun seedBenchmarkCorpus(
        smsProvider: CountingAospSmsProvider,
        mmsProvider: CountingAospMmsProvider,
        nowMs: Long,
        nowSec: Long,
    ) {
        for (i in 1..1000) {
            val id = i.toLong()
            smsProvider.rows[id] =
                BenchSmsRow(
                    id = id,
                    threadId = (i % 50 + 1).toLong(),
                    address = "+91980000${String.format(Locale.US, "%04d", i % 50)}",
                    body = "Benchmark SMS message #$i",
                    dateMs = nowMs - (2000 - i) * 1000L,
                    read = i > 5,
                )
        }
        for (i in 1..200) {
            val mmsId = i.toLong()
            mmsProvider.pduRows[mmsId] =
                BenchMmsRow(
                    id = mmsId,
                    threadId = (100 + i % 40).toLong(),
                    dateSec = nowSec - (500 - i),
                    read = true,
                    subject = "MMS Photo #$i",
                    size = 4096L,
                )
            mmsProvider.addrRows[mmsId] =
                listOf(
                    BenchAddrRow(msgId = mmsId, type = 137, address = "+91991100${String.format(Locale.US, "%04d", i % 40)}"),
                )
            mmsProvider.partRows[mmsId] =
                listOf(
                    BenchPartRow(partId = mmsId * 10 + 1, msgId = mmsId, seq = 0, contentType = "text/plain", text = "Caption #$i"),
                    BenchPartRow(partId = mmsId * 10 + 2, msgId = mmsId, seq = 1, contentType = "image/jpeg", text = null),
                )
        }
    }

    private data class BenchmarkHarness(
        val reconciler: TelephonySyncReconciler,
        val guard: TelephonyAccessGuard,
        val sorter: DefaultBackgroundInboxSorter,
        val counterCalls: AtomicInteger,
        val ingestCalls: AtomicInteger,
        val finalizeCalls: AtomicInteger,
    )

    private fun buildBenchmarkHarness(
        nowMs: Long,
        testDispatcher: kotlinx.coroutines.test.TestDispatcher,
    ): BenchmarkHarness {
        val gateway = AndroidTelephonyProviderGateway(context)
        val stateMachine =
            VaultTrashStateMachine(
                dao = dao,
                providerGateway = gateway,
                attachmentCrypto = crypto,
                clockMillis = { nowMs },
            )
        val reconciler =
            TelephonySyncReconciler(
                dao = dao,
                providerGateway = gateway,
                stateMachine = stateMachine,
                clockMillis = { nowMs },
            )
        val onboardingStore = BenchOnboardingStore(OnboardingCompletionState.Completed)
        val roleController = BenchRoleController(held = true)
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val ingestCalls = AtomicInteger(0)
        val finalizeCalls = AtomicInteger(0)
        val batchIngestor =
            object : TelephonySmsBatchIngestor {
                override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
                    ingestCalls.incrementAndGet()
                    return emptyMap()
                }

                override suspend fun finalizePassbookSnapshot() {
                    finalizeCalls.incrementAndGet()
                }
            }
        val loader =
            ContentResolverTelephonyInboxThreadLoader(
                context = context,
                accessGuard = guard,
                ioDispatcher = testDispatcher,
                batchIngestor = batchIngestor,
                batchSize = 500,
                watermarkStore = InMemoryTelephonySyncWatermarkStore(),
            )
        val counterCalls = AtomicInteger(0)
        val counter =
            object : TelephonyInboxCounter {
                override suspend fun countInboxMessagesReadOnly(): Int {
                    counterCalls.incrementAndGet()
                    return 1200
                }
            }
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter = counter,
                ioDispatcher = testDispatcher,
                threadLoader = loader,
            )
        return BenchmarkHarness(reconciler, guard, sorter, counterCalls, ingestCalls, finalizeCalls)
    }

    private suspend fun assertSingleUriArrivals(
        smsProvider: CountingAospSmsProvider,
        mmsProvider: CountingAospMmsProvider,
        reconciler: TelephonySyncReconciler,
        nowMs: Long,
        nowSec: Long,
    ): Double {
        smsProvider.resetCounters()
        mmsProvider.resetCounters()
        smsProvider.rows[1001L] =
            BenchSmsRow(
                id = 1001L,
                threadId = 2L,
                address = "+919800000001",
                body = "Fresh single inbound SMS",
                dateMs = nowMs + 10_000L,
                read = false,
            )
        val singleSmsReport = reconciler.reconcileWithProvider("content://sms/1001")
        val singleSmsQueries = smsProvider.totalQueryCount.get() + mmsProvider.totalQueryCount.get()
        assertEquals(1, singleSmsReport.importedProviderMessages)
        assertTrue("Single-URI SMS reconciliation must execute <= 4 queries (actual=$singleSmsQueries)", singleSmsQueries <= 4)

        smsProvider.resetCounters()
        mmsProvider.resetCounters()
        mmsProvider.pduRows[201L] =
            BenchMmsRow(
                id = 201L,
                threadId = 101L,
                dateSec = nowSec + 20L,
                read = false,
                subject = "Fresh single MMS",
                size = 8192L,
            )
        mmsProvider.addrRows[201L] = listOf(BenchAddrRow(msgId = 201L, type = 137, address = "+919911000001"))
        mmsProvider.partRows[201L] =
            listOf(
                BenchPartRow(
                    partId = 9001L,
                    msgId = 201L,
                    seq = 0,
                    contentType = "text/plain",
                    text = "New photo",
                ),
            )

        val singleMmsStart = System.nanoTime()
        val singleMmsReport = reconciler.reconcileWithProvider("content://mms/201")
        val singleMmsMs = (System.nanoTime() - singleMmsStart) / 1_000_000.0
        val singleMmsQueries = smsProvider.totalQueryCount.get() + mmsProvider.totalQueryCount.get()
        assertEquals(1, singleMmsReport.importedProviderMessages)
        assertTrue("Single-URI MMS reconciliation must execute <= 4 queries (actual=$singleMmsQueries)", singleMmsQueries <= 4)
        return singleMmsMs
    }

    private suspend fun assertInitialAndSteadyStateSync(
        smsProvider: CountingAospSmsProvider,
        mmsProvider: CountingAospMmsProvider,
        harness: BenchmarkHarness,
        advance: () -> Unit,
    ): Triple<Double, Double, Double> {
        val initialReconcileStart = System.nanoTime()
        val initialReport = harness.reconciler.reconcileWithProvider()
        val initialReconcileMs = (System.nanoTime() - initialReconcileStart) / 1_000_000.0
        assertEquals(1200, initialReport.importedProviderMessages)
        assertEquals("AndroidTelephonyProviderGateway must never pass null projections", 0, smsProvider.nullProjectionCount.get())
        assertEquals("AndroidTelephonyProviderGateway must never pass null projections", 0, mmsProvider.nullProjectionCount.get())
        assertEquals("Full initial sync of 200 MMS must batch /part into ceil(200/500)=1 query", 1, mmsProvider.batchPartQueryCount.get())
        assertEquals("Per-row /part fallback must not run when collection /part succeeds", 0, mmsProvider.perRowPartQueryCount.get())

        smsProvider.resetCounters()
        mmsProvider.resetCounters()
        val initialLoaderStart = System.nanoTime()
        harness.sorter.startInitialSortIfAuthorized()
        advance()
        val initialLoaderMs = (System.nanoTime() - initialLoaderStart) / 1_000_000.0
        assertEquals(1, mmsProvider.batchPartQueryCount.get())
        assertEquals(0, mmsProvider.perRowPartQueryCount.get())
        assertEquals(1, harness.finalizeCalls.get())
        assertTrue(
            harness.sorter.threads.value
                .isNotEmpty(),
        )

        smsProvider.resetCounters()
        mmsProvider.resetCounters()
        harness.counterCalls.set(0)
        harness.ingestCalls.set(0)
        harness.finalizeCalls.set(0)

        val resumeStart = System.nanoTime()
        harness.sorter.refreshInboxIfAuthorized()
        advance()
        val resumeReport = harness.reconciler.reconcileWithProvider()
        val resumeElapsedMs = (System.nanoTime() - resumeStart) / 1_000_000.0

        val steadyStateTotalQueries = smsProvider.totalQueryCount.get() + mmsProvider.totalQueryCount.get()
        assertEquals(0, resumeReport.importedProviderMessages)
        assertEquals(0, harness.counterCalls.get())
        assertEquals(0, harness.ingestCalls.get())
        assertEquals(0, harness.finalizeCalls.get())
        assertEquals(0, mmsProvider.perRowAddrQueryCount.get())
        assertEquals(0, mmsProvider.perRowPartQueryCount.get())
        assertEquals(0, mmsProvider.batchPartQueryCount.get())
        assertTrue(
            "Steady-state resume must execute <= 8 provider queries (actual=$steadyStateTotalQueries)",
            steadyStateTotalQueries <= 8,
        )
        return Triple(initialReconcileMs, initialLoaderMs, resumeElapsedMs)
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `benchmark 1000 SMS and 200 MMS verifies chunked parts, steady-state resume under 8 queries, single-URI under 4 queries, and in-place markThreadAsRead`() =
        runTest {
            val smsProvider = Robolectric.setupContentProvider(CountingAospSmsProvider::class.java, "sms")
            val mmsProvider = Robolectric.setupContentProvider(CountingAospMmsProvider::class.java, "mms")
            smsProvider.resetAll()
            mmsProvider.resetAll()

            val nowMs = 1_740_000_000_000L
            val nowSec = nowMs / 1000L
            seedBenchmarkCorpus(smsProvider, mmsProvider, nowMs, nowSec)

            val testDispatcher = StandardTestDispatcher(testScheduler)
            val harness = buildBenchmarkHarness(nowMs, testDispatcher)

            // 1 & 2. Initial sync and steady-state foreground resume
            val (initialReconcileMs, initialLoaderMs, resumeElapsedMs) =
                assertInitialAndSteadyStateSync(
                    smsProvider = smsProvider,
                    mmsProvider = mmsProvider,
                    harness = harness,
                    advance = { advanceUntilIdle() },
                )

            // 3 & 4. Single inbound SMS & MMS reconciliation via triggeredUri
            val singleMmsMs = assertSingleUriArrivals(smsProvider, mmsProvider, harness.reconciler, nowMs, nowSec)

            // 5. markThreadAsRead triggers incremental read-state refresh with 0 full rescans
            smsProvider.resetCounters()
            mmsProvider.resetCounters()
            val unreadThread =
                harness.sorter.threads.value
                    .first { it.unreadCount > 0 }
            val threadRepo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = harness.guard,
                    backgroundInboxSorter = harness.sorter,
                    ioDispatcher = testDispatcher,
                )
            val markReadStart = System.nanoTime()
            val updatedRows =
                threadRepo.markThreadAsRead(
                    threadId = unreadThread.threadId,
                    fallbackAddress = unreadThread.senderAddress,
                )
            advanceUntilIdle()
            val markReadMs = (System.nanoTime() - markReadStart) / 1_000_000.0
            val markReadQueries = smsProvider.totalQueryCount.get() + mmsProvider.totalQueryCount.get()

            assertTrue(updatedRows > 0)
            assertEquals("markThreadAsRead must execute 0 provider queries (in-place read refresh)", 0, markReadQueries)
            assertEquals(
                0,
                harness.sorter.threads.value
                    .first { it.threadId == unreadThread.threadId }
                    .unreadCount,
            )

            // Sanity check elapsed timings are non-negative (benchmark metrics recorded)
            assertTrue(
                initialReconcileMs >= 0.0 &&
                    initialLoaderMs >= 0.0 &&
                    resumeElapsedMs >= 0.0 &&
                    singleMmsMs >= 0.0 &&
                    markReadMs >= 0.0,
            )
        }

    @Test
    fun `AospSimulatingTelephonyProvider 1000 SMS and 200 MMS steady-state and single-URI reconciliation stay O(1)`() =
        runTest {
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("aosp_bench_parts"))
            for (i in 1..1000) {
                provider.seedSms(
                    address = "+91980000${String.format(Locale.US, "%04d", i % 50)}",
                    body = "AOSP bench SMS $i",
                    dateMillis = 1_740_000_000_000L + i * 1000L,
                )
            }
            for (i in 1..200) {
                provider.seedGroupMms(
                    subject = "Group MMS $i",
                    addresses =
                        listOf(
                            MmsAddressEntry(
                                0,
                                "+91990000${String.format(Locale.US, "%04d", i % 40)}",
                                MmsAddressEntry.PDU_HEADER_FROM,
                            ),
                        ),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Hi $i",
                            ),
                        ),
                    dateSeconds = 1_740_000_000L + i,
                )
            }

            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = dao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                )

            val initial = reconciler.reconcileWithProvider()
            assertEquals(1200, initial.importedProviderMessages)

            // Steady-state second pass: only 2 metadata calls (listSmsMetadata + listMmsMetadata)
            val beforeSteady = provider.totalInteractionsCount
            val steady = reconciler.reconcileWithProvider()
            val steadyInteractions = provider.totalInteractionsCount - beforeSteady
            assertEquals(0, steady.importedProviderMessages)
            assertEquals(2, steadyInteractions)

            // Single inbound MMS via triggeredUri: only 1 readMmsRecord call
            val newMmsId =
                provider.seedGroupMms(
                    subject = "Single Arrival",
                    addresses = listOf(MmsAddressEntry(0, "+919999888877", MmsAddressEntry.PDU_HEADER_FROM)),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(seq = 0, contentType = "text/plain", textContent = "Arrival"),
                        ),
                    dateSeconds = 1_740_005_000L,
                )
            val beforeSingle = provider.totalInteractionsCount
            val single = reconciler.reconcileWithProvider("content://mms/$newMmsId")
            val singleInteractions = provider.totalInteractionsCount - beforeSingle
            assertEquals(1, single.importedProviderMessages)
            assertEquals(1, singleInteractions)
        }

    @Test
    fun `regression test fails if unchanged second pass or post-delete rebuild issues O(M) addr or part queries`() =
        runTest {
            val smsProvider = Robolectric.setupContentProvider(CountingAospSmsProvider::class.java, "sms")
            val mmsProvider = Robolectric.setupContentProvider(CountingAospMmsProvider::class.java, "mms")
            smsProvider.resetAll()
            mmsProvider.resetAll()

            val nowSec = 1_740_000_000L
            smsProvider.rows[1L] = BenchSmsRow(1L, 1L, "+919800000001", "To delete", nowSec * 1000L, true)
            for (i in 1..25) {
                val id = i.toLong()
                mmsProvider.pduRows[id] = BenchMmsRow(id, 200L + id, nowSec + i, true, "MMS $i", 2048L)
                mmsProvider.addrRows[id] = listOf(BenchAddrRow(id, 137, "+9198765432${String.format(Locale.US, "%02d", i)}"))
                mmsProvider.partRows[id] = listOf(BenchPartRow(id * 10, id, 0, "text/plain", "Body $i"))
            }

            val storedIds = linkedSetOf<String>()
            val ingestor =
                object : TelephonySmsBatchIngestor {
                    override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
                        messages.forEach { storedIds += it.smsId }
                        return emptyMap()
                    }

                    override suspend fun reconcileDeletedTelephonyIds(
                        pageSize: Int,
                        findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
                    ): Int {
                        val snapshot = storedIds.toList()
                        val present = findPresentIds(snapshot) ?: return 0
                        val missing = snapshot.filter { it !in present }
                        storedIds.removeAll(missing.toSet())
                        return missing.size
                    }
                }

            val guard =
                TelephonyAccessGuard(
                    BenchOnboardingStore(OnboardingCompletionState.Completed),
                    BenchRoleController(held = true),
                )
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = guard,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    batchIngestor = ingestor,
                    batchSize = 250,
                    watermarkStore = InMemoryTelephonySyncWatermarkStore(),
                )

            // Pass 1 populates caches
            assertEquals(26, loader.loadThreadsReadOnly().size)

            // Pass 2 unchanged: 0 /addr and 0 /part queries
            mmsProvider.resetCounters()
            assertEquals(26, loader.loadThreadsReadOnly().size)
            assertEquals(0, mmsProvider.perRowAddrQueryCount.get())
            assertEquals(0, mmsProvider.batchPartQueryCount.get())
            assertEquals(0, mmsProvider.perRowPartQueryCount.get())

            // Delete 1 SMS to force rebuildThreadAccumulatorsFromProvider -> cached MMS must NOT re-query /addr or /part!
            smsProvider.rows.remove(1L)
            mmsProvider.resetCounters()
            val afterDelete = loader.loadThreadsReadOnly()
            assertEquals(25, afterDelete.size)
            assertEquals("Cached MMS rows must not re-query /addr on rebuild", 0, mmsProvider.perRowAddrQueryCount.get())
            assertEquals("Cached MMS rows must not re-query /part collection on rebuild", 0, mmsProvider.batchPartQueryCount.get())
            assertEquals("Cached MMS rows must not re-query /part per row on rebuild", 0, mmsProvider.perRowPartQueryCount.get())
        }

    @Test
    fun `fallback to per-message part URI works when provider throws IllegalArgumentException on content mms part`() =
        runTest {
            Robolectric.setupContentProvider(CountingAospSmsProvider::class.java, "sms").resetAll()
            val mmsProvider = Robolectric.setupContentProvider(CountingAospMmsProvider::class.java, "mms")
            mmsProvider.resetAll()
            mmsProvider.rejectCollectionPartUri = true

            val nowSec = 1_740_000_000L
            for (i in 1..5) {
                val id = i.toLong()
                mmsProvider.pduRows[id] = BenchMmsRow(id, 300L + id, nowSec + i, true, "Fallback $i", 1024L)
                mmsProvider.addrRows[id] = listOf(BenchAddrRow(id, 137, "+91990000000$i"))
                mmsProvider.partRows[id] =
                    listOf(
                        BenchPartRow(id * 10 + 1, id, 0, "text/plain", "Fallback caption $i"),
                        BenchPartRow(id * 10 + 2, id, 1, "image/jpeg", null),
                    )
            }

            // 1. AndroidTelephonyProviderGateway fallback
            val gateway = AndroidTelephonyProviderGateway(context)
            val records = gateway.listAllMmsRecords()
            assertEquals(5, records.size)
            assertEquals(1, mmsProvider.batchPartQueryCount.get())
            assertEquals(5, mmsProvider.perRowPartQueryCount.get())
            assertTrue(records.all { it.parts.size == 2 })
            assertTrue(records.any { rec -> rec.parts.any { it.textContent == "Fallback caption 5" } })

            // 2. ContentResolverTelephonyInboxThreadLoader fallback
            mmsProvider.resetCounters()
            val guard =
                TelephonyAccessGuard(
                    BenchOnboardingStore(OnboardingCompletionState.Completed),
                    BenchRoleController(held = true),
                )
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = guard,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    watermarkStore = InMemoryTelephonySyncWatermarkStore(),
                )
            val threads = loader.loadThreadsReadOnly()
            assertEquals(5, threads.size)
            assertEquals(1, mmsProvider.batchPartQueryCount.get())
            assertEquals(5, mmsProvider.perRowPartQueryCount.get())
            assertTrue(threads.any { it.snippet.contains("Fallback caption 5") })
        }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `single-URI fast path preserves VAULT_OWNED and TRASH_OWNED, honors tombstones, and auto-vaults incoming vaulted thread messages`() =
        runTest {
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("privacy_fastpath_parts"))
            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = dao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                )

            val vaultSeedSmsId = provider.seedSms("+919811110001", "Initial private chat")
            val trashSeedSmsId = provider.seedSms("+919811110002", "Trash message")
            reconciler.reconcileWithProvider()

            val vaultMetaId = dao.findByProviderMessage(MessageProtocol.SMS, vaultSeedSmsId)!!.messageMetaId
            val trashMetaId = dao.findByProviderMessage(MessageProtocol.SMS, trashSeedSmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(vaultMetaId))
            stateMachine.moveToTrash(listOf(trashMetaId))

            // Tombstone blocks race-condition pruning/re-import on single-URI fast path with 0 provider reads!
            val beforeTombstone = provider.totalInteractionsCount
            val tombstoneReport = reconciler.reconcileWithProvider("content://sms/$vaultSeedSmsId")
            assertEquals(1, tombstoneReport.suppressedTombstoneMatches)
            assertEquals(1, tombstoneReport.preservedVaultMessages)
            assertEquals(1, tombstoneReport.preservedTrashMessages)
            assertEquals(beforeTombstone, provider.totalInteractionsCount)

            // Incoming SMS to vaulted thread auto-vaults on single-URI fast path!
            val incomingVaultSmsId = provider.seedSms("+919811110001", "New secret SMS in vaulted thread")
            val smsVaultReport = reconciler.reconcileWithProvider("content://sms/$incomingVaultSmsId")
            assertEquals(1, smsVaultReport.importedProviderMessages)
            assertEquals(1, smsVaultReport.autoVaultedIncomingMessages)
            assertNull("Auto-vaulted SMS must be removed from TelephonyProvider", provider.readSmsEnvelope(incomingVaultSmsId))
            assertEquals(2, dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size)

            // Incoming MMS to vaulted thread auto-vaults on single-URI fast path!
            val incomingVaultMmsId =
                provider.seedGroupMms(
                    subject = "Secret photo",
                    addresses = listOf(MmsAddressEntry(0, "+919811110001", MmsAddressEntry.PDU_HEADER_FROM)),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Secret MMS",
                            ),
                        ),
                )
            val mmsVaultReport = reconciler.reconcileWithProvider("content://mms/$incomingVaultMmsId")
            assertEquals(1, mmsVaultReport.importedProviderMessages)
            assertEquals(1, mmsVaultReport.autoVaultedIncomingMessages)
            assertNull("Auto-vaulted MMS must be removed from TelephonyProvider", provider.readMmsRecord(incomingVaultMmsId))
            assertEquals(3, dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size)
            assertEquals(1, dao.getMessagesByState(MessageStorageState.TRASH_OWNED).size)
        }

    @Test
    fun `benchmark deletion verification rotating slice (200 SMS + 200 MMS) and 1000-row count-drop full verification`() =
        runTest {
            val rotatingMedianMs = benchmarkRotatingSliceDeletionVerification()
            val fullVerifyMedianMs = benchmarkCountDropFullDeletionVerification()
            assertTrue(
                "Benchmark timings must be non-negative (rotatingMedianMs=$rotatingMedianMs, fullVerifyMedianMs=$fullVerifyMedianMs)",
                rotatingMedianMs >= 0.0 && fullVerifyMedianMs >= 0.0,
            )
        }

    private suspend fun benchmarkRotatingSliceDeletionVerification(): Double {
        val countingDao = BenchmarkCountingMetaDao(dao)
        val rotatingProvider = AospSimulatingTelephonyProvider(tempFolder.newFolder("bench_rotating_parts"))
        for (i in 1..200) {
            rotatingProvider.seedSms(
                address = "+91980011${String.format(Locale.US, "%04d", i % 50)}",
                body = "Rotating bench SMS #$i",
                dateMillis = 1_740_000_000_000L + i * 1000L,
            )
            rotatingProvider.seedGroupMms(
                subject = "Rotating bench MMS #$i",
                addresses =
                    listOf(
                        MmsAddressEntry(
                            0,
                            "+91990011${String.format(Locale.US, "%04d", i % 40)}",
                            MmsAddressEntry.PDU_HEADER_FROM,
                        ),
                    ),
                parts =
                    listOf(
                        AospSimulatingTelephonyProvider.SeedPartSpec(
                            seq = 0,
                            contentType = "text/plain",
                            textContent = "Rotating MMS body #$i",
                        ),
                    ),
                dateSeconds = 1_740_000_000L + i,
            )
        }
        val rotatingGateway =
            object : TelephonyProviderGateway by rotatingProvider {
                override fun querySmsSyncDelta(
                    afterProviderId: Long,
                    limit: Int,
                ): ProviderSyncDelta = rotatingProvider.querySmsSyncDelta(afterProviderId, limit).copy(totalProviderRowCount = null)

                override fun queryMmsSyncDelta(
                    afterProviderId: Long,
                    limit: Int,
                ): ProviderSyncDelta = rotatingProvider.queryMmsSyncDelta(afterProviderId, limit).copy(totalProviderRowCount = null)
            }
        var rotatingClock = 1_740_000_000_000L
        val stateMachine = VaultTrashStateMachine(countingDao, rotatingGateway, crypto, clockMillis = { rotatingClock })
        val reconciler = TelephonySyncReconciler(countingDao, rotatingGateway, stateMachine, clockMillis = { rotatingClock })
        assertEquals(400, reconciler.reconcileWithProvider().importedProviderMessages)

        val samplesMs = mutableListOf<Double>()
        repeat(5) {
            rotatingClock += TelephonySyncReconciler.DELETION_VERIFY_MIN_INTERVAL_MS
            countingDao.resetCounters()
            val startNs = System.nanoTime()
            reconciler.reconcileWithProvider()
            samplesMs += (System.nanoTime() - startNs) / 1_000_000.0
            assertEquals(0, countingDao.getMessageMetaByIdCalls.get())
            assertEquals(2, countingDao.getMessageMetasByIdsCalls.get())
        }
        return samplesMs.sorted()[samplesMs.size / 2]
    }

    private suspend fun benchmarkCountDropFullDeletionVerification(): Double {
        val fullDb =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        return try {
            val fullCountingDao = BenchmarkCountingMetaDao(fullDb.vaultTrashDao())
            val fullProvider = AospSimulatingTelephonyProvider(tempFolder.newFolder("bench_full_verify_parts"))
            val fullSmsIds =
                (1..1000).map { i ->
                    fullProvider.seedSms(
                        address = "+91980022${String.format(Locale.US, "%04d", i % 50)}",
                        body = "Full verify SMS #$i",
                        dateMillis = 1_740_000_000_000L + i * 1000L,
                    )
                }
            val fullStateMachine = VaultTrashStateMachine(fullCountingDao, fullProvider, crypto)
            val fullReconciler = TelephonySyncReconciler(fullCountingDao, fullProvider, fullStateMachine)
            assertEquals(1000, fullReconciler.reconcileWithProvider().importedProviderMessages)

            val samplesMs = mutableListOf<Double>()
            repeat(3) { iteration ->
                fullProvider.deleteSms(fullSmsIds[iteration])
                fullCountingDao.resetCounters()
                val startNs = System.nanoTime()
                val report = fullReconciler.reconcileWithProvider()
                samplesMs += (System.nanoTime() - startNs) / 1_000_000.0
                assertEquals(1, report.prunedExternallyDeletedProviderMessages)
                assertEquals(0, fullCountingDao.getMessageMetaByIdCalls.get())
                assertTrue(
                    "Count-drop verification must batch reads in 1..5 chunks with early exit, got ${fullCountingDao.getMessageMetasByIdsCalls.get()}",
                    fullCountingDao.getMessageMetasByIdsCalls.get() in 1..5,
                )
            }
            samplesMs.sorted()[samplesMs.size / 2]
        } finally {
            fullDb.close()
        }
    }
}

private class BenchmarkCountingMetaDao(
    private val delegate: VaultTrashDao,
) : VaultTrashDao by delegate {
    val getMessageMetaByIdCalls = AtomicInteger(0)
    val getMessageMetasByIdsCalls = AtomicInteger(0)

    fun resetCounters() {
        getMessageMetaByIdCalls.set(0)
        getMessageMetasByIdsCalls.set(0)
    }

    override suspend fun getMessageMetaById(messageMetaId: Long): MessageMetaEntity? {
        getMessageMetaByIdCalls.incrementAndGet()
        return delegate.getMessageMetaById(messageMetaId)
    }

    override suspend fun getMessageMetasByIds(ids: List<Long>): List<MessageMetaEntity> {
        getMessageMetasByIdsCalls.incrementAndGet()
        return delegate.getMessageMetasByIds(ids)
    }
}

private class BenchOnboardingStore(
    initial: OnboardingCompletionState,
) : OnboardingStateStore {
    val state = MutableStateFlow(initial)
    override val completionState: StateFlow<OnboardingCompletionState> = state

    override fun completionStateSync(): OnboardingCompletionState = state.value

    override suspend fun markOnboardingCompleted() {
        state.value = OnboardingCompletionState.Completed
    }

    override suspend fun resetOnboarding() {
        state.value = OnboardingCompletionState.Incomplete
    }
}

private class BenchRoleController(
    var held: Boolean,
) : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    override fun isSmsRoleHeld(): Boolean = held

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
}

data class BenchSmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val dateMs: Long,
    var read: Boolean,
)

class CountingAospSmsProvider : ContentProvider() {
    val rows = LinkedHashMap<Long, BenchSmsRow>()
    val totalQueryCount = AtomicInteger(0)
    val nullProjectionCount = AtomicInteger(0)

    fun resetCounters() {
        totalQueryCount.set(0)
        nullProjectionCount.set(0)
    }

    fun resetAll() {
        rows.clear()
        resetCounters()
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        totalQueryCount.incrementAndGet()
        if (projection == null) {
            nullProjectionCount.incrementAndGet()
        }
        val cols = projection ?: DEFAULT_SMS_COLUMNS
        val filtered = filterAndSortSmsRows(uri, selection, selectionArgs, sortOrder)
        val cursor = MatrixCursor(cols)
        for (row in filtered) {
            cursor.addRow(buildSmsRowValues(cols, row))
        }
        return cursor
    }

    private fun filterAndSortSmsRows(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): List<BenchSmsRow> {
        val singleId = uri.pathSegments.lastOrNull()?.toLongOrNull()
        var filtered =
            if (singleId != null) {
                listOfNotNull(rows[singleId])
            } else {
                rows.values.toList()
            }

        if (selection != null && selection.contains("_id > ?") && !selectionArgs.isNullOrEmpty()) {
            val afterId = selectionArgs[0].toLongOrNull() ?: 0L
            filtered = filtered.filter { it.id > afterId }
        } else if (selection != null && selection.contains("IN (") && !selectionArgs.isNullOrEmpty()) {
            val idSet = selectionArgs.mapNotNull { it.toLongOrNull() }.toSet()
            filtered = filtered.filter { it.id in idSet }
        }

        filtered =
            if (sortOrder?.contains("DESC", ignoreCase = true) == true) {
                filtered.sortedByDescending { it.dateMs }
            } else {
                filtered.sortedBy { it.id }
            }

        val limit =
            sortOrder
                ?.let { Regex("LIMIT\\s+(\\d+)", RegexOption.IGNORE_CASE).find(it) }
                ?.groupValues
                ?.get(1)
                ?.toIntOrNull()
        return if (limit != null) filtered.take(limit) else filtered
    }

    private fun buildSmsRowValues(
        cols: Array<out String>,
        row: BenchSmsRow,
    ): Array<Any?> {
        val readFlag = if (row.read) 1 else 0
        val columnMap =
            mapOf<String, Any?>(
                Telephony.Sms._ID to row.id,
                Telephony.Sms.THREAD_ID to row.threadId,
                Telephony.Sms.ADDRESS to row.address,
                Telephony.Sms.BODY to row.body,
                Telephony.Sms.DATE to row.dateMs,
                Telephony.Sms.DATE_SENT to row.dateMs,
                Telephony.Sms.READ to readFlag,
                Telephony.Sms.SEEN to readFlag,
                Telephony.Sms.STATUS to Telephony.Sms.STATUS_NONE,
                Telephony.Sms.TYPE to Telephony.Sms.MESSAGE_TYPE_INBOX,
                Telephony.Sms.SUBSCRIPTION_ID to 1,
            )
        return Array(cols.size) { idx -> columnMap[cols[idx]] }
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        val targetThreadId = selectionArgs?.firstOrNull()?.toLongOrNull() ?: return 0
        val markRead = values?.getAsInteger(Telephony.Sms.READ) == 1
        if (!markRead) return 0
        var updated = 0
        for (row in rows.values) {
            if (row.threadId == targetThreadId && !row.read) {
                row.read = true
                updated += 1
            }
        }
        return updated
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        private val DEFAULT_SMS_COLUMNS =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.READ,
                Telephony.Sms.TYPE,
                Telephony.Sms.SUBSCRIPTION_ID,
            )
    }
}

data class BenchMmsRow(
    val id: Long,
    val threadId: Long,
    val dateSec: Long,
    var read: Boolean,
    val subject: String,
    val size: Long,
)

data class BenchAddrRow(
    val msgId: Long,
    val type: Int,
    val address: String,
)

data class BenchPartRow(
    val partId: Long,
    val msgId: Long,
    val seq: Int,
    val contentType: String,
    val text: String?,
)

class CountingAospMmsProvider : ContentProvider() {
    val pduRows = LinkedHashMap<Long, BenchMmsRow>()
    val addrRows = LinkedHashMap<Long, List<BenchAddrRow>>()
    val partRows = LinkedHashMap<Long, List<BenchPartRow>>()

    var rejectCollectionPartUri: Boolean = false

    val totalQueryCount = AtomicInteger(0)
    val nullProjectionCount = AtomicInteger(0)
    val batchPartQueryCount = AtomicInteger(0)
    val perRowPartQueryCount = AtomicInteger(0)
    val perRowAddrQueryCount = AtomicInteger(0)

    fun resetCounters() {
        totalQueryCount.set(0)
        nullProjectionCount.set(0)
        batchPartQueryCount.set(0)
        perRowPartQueryCount.set(0)
        perRowAddrQueryCount.set(0)
    }

    fun resetAll() {
        pduRows.clear()
        addrRows.clear()
        partRows.clear()
        rejectCollectionPartUri = false
        resetCounters()
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        totalQueryCount.incrementAndGet()
        if (projection == null) {
            nullProjectionCount.incrementAndGet()
        }
        val segments = uri.pathSegments
        return when (segments.size) {
            0 -> queryPduCollection(projection, selection, selectionArgs, sortOrder)
            1 -> dispatchSingleSegmentQuery(uri, segments[0], projection, selectionArgs)
            2 -> dispatchTwoSegmentQuery(segments[0], segments[1], projection)
            else -> MatrixCursor(projection ?: emptyArray())
        }
    }

    private fun dispatchSingleSegmentQuery(
        uri: Uri,
        segment: String,
        projection: Array<out String>?,
        selectionArgs: Array<out String>?,
    ): Cursor =
        when {
            segment == "addr" -> throw IllegalArgumentException("Unsupported collection URI: $uri")
            segment == "part" -> queryPartCollection(uri, projection, selectionArgs)
            segment.toLongOrNull() != null -> querySinglePdu(segment.toLong(), projection)
            else -> MatrixCursor(projection ?: emptyArray())
        }

    private fun dispatchTwoSegmentQuery(
        firstSegment: String,
        secondSegment: String,
        projection: Array<out String>?,
    ): Cursor {
        val mmsId = firstSegment.toLongOrNull() ?: -1L
        return when (secondSegment) {
            "addr" -> queryPerRowAddr(mmsId, projection)
            "part" -> queryPerRowPart(mmsId, projection)
            else -> MatrixCursor(projection ?: emptyArray())
        }
    }

    private fun queryPartCollection(
        uri: Uri,
        projection: Array<out String>?,
        selectionArgs: Array<out String>?,
    ): Cursor {
        batchPartQueryCount.incrementAndGet()
        require(!rejectCollectionPartUri) { "Provider rejected collection part URI: $uri" }
        val idSet = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toSet().orEmpty()
        val cols =
            projection ?: arrayOf(
                BaseColumns._ID,
                Telephony.Mms.Part.MSG_ID,
                Telephony.Mms.Part.SEQ,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.TEXT,
            )
        val cursor = MatrixCursor(cols)
        for ((mid, parts) in partRows) {
            if (idSet.isNotEmpty() && mid !in idSet) continue
            for (part in parts) {
                cursor.addRow(buildPartValues(cols, part))
            }
        }
        return cursor
    }

    private fun querySinglePdu(
        id: Long,
        projection: Array<out String>?,
    ): Cursor {
        val cols = projection ?: arrayOf(BaseColumns._ID)
        val cursor = MatrixCursor(cols)
        pduRows[id]?.let { cursor.addRow(buildPduValues(cols, it)) }
        return cursor
    }

    private fun queryPerRowAddr(
        mmsId: Long,
        projection: Array<out String>?,
    ): Cursor {
        perRowAddrQueryCount.incrementAndGet()
        val cols =
            projection ?: arrayOf(
                Telephony.Mms.Addr._ID,
                Telephony.Mms.Addr.TYPE,
                Telephony.Mms.Addr.ADDRESS,
                Telephony.Mms.Addr.CHARSET,
            )
        val cursor = MatrixCursor(cols)
        addrRows[mmsId].orEmpty().forEachIndexed { idx, addr ->
            val columnMap =
                mapOf<String, Any?>(
                    Telephony.Mms.Addr._ID to (idx + 1).toLong(),
                    Telephony.Mms.Addr.MSG_ID to addr.msgId,
                    Telephony.Mms.Addr.TYPE to addr.type,
                    Telephony.Mms.Addr.ADDRESS to addr.address,
                    Telephony.Mms.Addr.CHARSET to 106,
                )
            cursor.addRow(Array(cols.size) { colIdx -> columnMap[cols[colIdx]] })
        }
        return cursor
    }

    private fun queryPerRowPart(
        mmsId: Long,
        projection: Array<out String>?,
    ): Cursor {
        perRowPartQueryCount.incrementAndGet()
        val cols =
            projection ?: arrayOf(
                BaseColumns._ID,
                Telephony.Mms.Part.SEQ,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.TEXT,
            )
        val cursor = MatrixCursor(cols)
        for (part in partRows[mmsId].orEmpty()) {
            cursor.addRow(buildPartValues(cols, part))
        }
        return cursor
    }

    private fun queryPduCollection(
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols = projection ?: arrayOf(BaseColumns._ID)
        var filtered = pduRows.values.toList()
        if (selection != null && selection.contains("_id > ?") && !selectionArgs.isNullOrEmpty()) {
            val afterId = selectionArgs[0].toLongOrNull() ?: 0L
            filtered = filtered.filter { it.id > afterId }
        } else if (selection != null && selection.contains("IN (") && !selectionArgs.isNullOrEmpty()) {
            val idSet = selectionArgs.mapNotNull { it.toLongOrNull() }.toSet()
            filtered = filtered.filter { it.id in idSet }
        }
        filtered =
            if (sortOrder?.contains("DESC", ignoreCase = true) == true) {
                filtered.sortedByDescending { it.dateSec }
            } else {
                filtered.sortedBy { it.id }
            }
        val limit =
            sortOrder
                ?.let { Regex("LIMIT\\s+(\\d+)", RegexOption.IGNORE_CASE).find(it) }
                ?.groupValues
                ?.get(1)
                ?.toIntOrNull()
        if (limit != null) {
            filtered = filtered.take(limit)
        }
        val cursor = MatrixCursor(cols)
        for (row in filtered) {
            cursor.addRow(buildPduValues(cols, row))
        }
        return cursor
    }

    private fun buildPduValues(
        cols: Array<out String>,
        row: BenchMmsRow,
    ): Array<Any?> {
        val readFlag = if (row.read) 1 else 0
        val columnMap =
            mapOf<String, Any?>(
                BaseColumns._ID to row.id,
                Telephony.Mms.THREAD_ID to row.threadId,
                Telephony.Mms.DATE to row.dateSec,
                Telephony.Mms.DATE_SENT to row.dateSec,
                Telephony.Mms.READ to readFlag,
                Telephony.Mms.SEEN to readFlag,
                Telephony.Mms.MESSAGE_BOX to Telephony.Mms.MESSAGE_BOX_INBOX,
                Telephony.Mms.MESSAGE_TYPE to 132,
                Telephony.Mms.SUBJECT to row.subject,
                Telephony.Mms.MESSAGE_SIZE to row.size,
                Telephony.Mms.STATUS to 128,
                Telephony.Mms.SUBSCRIPTION_ID to 1,
            )
        return Array(cols.size) { idx -> columnMap[cols[idx]] }
    }

    private fun buildPartValues(
        cols: Array<out String>,
        part: BenchPartRow,
    ): Array<Any?> =
        Array(cols.size) { idx ->
            when (cols[idx]) {
                BaseColumns._ID -> part.partId
                Telephony.Mms.Part.MSG_ID -> part.msgId
                Telephony.Mms.Part.SEQ -> part.seq
                Telephony.Mms.Part.CONTENT_TYPE -> part.contentType
                Telephony.Mms.Part.TEXT -> part.text
                else -> null
            }
        }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
