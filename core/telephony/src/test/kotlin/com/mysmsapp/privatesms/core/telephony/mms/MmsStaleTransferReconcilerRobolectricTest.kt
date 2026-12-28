package com.mysmsapp.privatesms.core.telephony.mms

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.mms.codec.DeliveryIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsRecord
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsTransferRow
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneWorker
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStaleStorageErrorPolicy
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStaleTransferReconciler
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDownloadFailedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferKind
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferMetadata
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsFailedEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("TooManyFunctions")
class MmsStaleTransferReconcilerRobolectricTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao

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
        vaultDao = database.vaultTrashDao()
    }

    @After
    fun tearDown() {
        MmsStagedFilePruneWorker.testAccessGuardOverride = null
        MmsStagedFilePruneWorker.testPersistenceAdapterOverride = null
        MmsStagedFilePruneWorker.testLifecycleHooksOverride = null
        MmsStagedFilePruneWorker.testTransferJournalOverride = null
        MmsStagedFilePruneWorker.testClockEpochMsOverride = null
        MmsStagedFilePruneWorker.testVaultTrashDaoOverride = null
        database.close()
    }

    @Test
    fun `reconcileStaleEntries reports separate outbound and inbound counts and preserves side-effect order`() =
        runTest {
            val nowMs = 2_000_000_000L
            val journal = InMemoryJournal()
            val outbound = MmsTransferMetadata("tx-out", MmsTransferKind.OUTBOUND_SEND, "slot-out", 101L, 1, false, nowMs - 60_000L)
            val inbound = MmsTransferMetadata("tx-in", MmsTransferKind.INBOUND_DOWNLOAD, "slot-in", 202L, 2, true, nowMs - 60_000L)
            journal.record(outbound)
            journal.record(inbound)

            val deletedSlots = mutableListOf<String>()
            val persistence = FakePersistenceAdapter()
            val hooks = RecordingHooks()
            val reconciler =
                MmsStaleTransferReconciler(
                    transferJournal = journal,
                    deleteStagedSlot = { deletedSlots += it },
                    accessGuard = createAccessGuard(holdsRole = true),
                    persistenceAdapter = persistence,
                    lifecycleHooks = hooks,
                )

            val summary =
                reconciler.reconcileStaleEntries(
                    staleEntries = listOf(outbound, inbound),
                    nowEpochMs = nowMs,
                    storageErrorPolicy = MmsStaleStorageErrorPolicy.BEST_EFFORT,
                )

            assertEquals(1, summary.reconciledOutboundCount)
            assertEquals(1, summary.reconciledInboundCount)
            assertEquals(2, summary.totalReconciledCount)
            assertEquals(listOf("slot-out", "slot-in"), deletedSlots)
            assertEquals(listOf(101L to true, 202L to false), persistence.reconciledCalls)
            assertNull(journal.find("tx-out"))
            assertNull(journal.find("tx-in"))
            assertEquals(1, hooks.outboundFailed.size)
            assertEquals("+919820144110", hooks.outboundFailed.single().recipientSummary)
            assertEquals(1, hooks.inboundFailed.size)
            assertEquals("+919811122233", hooks.inboundFailed.single().senderAddress)
            assertEquals(nowMs, hooks.inboundFailed.single().occurredAtEpochMs)
        }

    @Test
    fun `reconcileStaleEntries handles BEST_EFFORT vs PROPAGATE storage error policies`() =
        runTest {
            val nowMs = 2_000_000_000L
            val entry = MmsTransferMetadata("tx-storage", MmsTransferKind.OUTBOUND_SEND, "slot-err", 101L, 1, false, nowMs - 60_000L)
            val failingJournal = InMemoryJournal(throwOnRemove = true).apply { record(entry) }
            val hooks = RecordingHooks()

            val bestEffort =
                MmsStaleTransferReconciler(
                    transferJournal = failingJournal,
                    deleteStagedSlot = { throw IllegalStateException("disk full on deleteSlot") },
                    accessGuard = createAccessGuard(holdsRole = true),
                    persistenceAdapter = FakePersistenceAdapter(),
                    lifecycleHooks = hooks,
                )
            val bestEffortSummary =
                bestEffort.reconcileStaleEntries(
                    staleEntries = listOf(entry),
                    nowEpochMs = nowMs,
                    storageErrorPolicy = MmsStaleStorageErrorPolicy.BEST_EFFORT,
                )
            assertEquals(1, bestEffortSummary.reconciledOutboundCount)
            assertEquals(1, hooks.outboundFailed.size)

            val propagateSlotFailure =
                MmsStaleTransferReconciler(
                    transferJournal = InMemoryJournal().apply { record(entry) },
                    deleteStagedSlot = { throw IllegalStateException("slot delete failed") },
                    accessGuard = createAccessGuard(holdsRole = true),
                    persistenceAdapter = FakePersistenceAdapter(),
                    lifecycleHooks = RecordingHooks(),
                )
            val slotError =
                runCatching {
                    propagateSlotFailure.reconcileStaleEntries(
                        staleEntries = listOf(entry),
                        nowEpochMs = nowMs,
                        storageErrorPolicy = MmsStaleStorageErrorPolicy.PROPAGATE,
                    )
                }.exceptionOrNull()
            assertEquals("slot delete failed", slotError?.message)

            val propagateJournalFailure =
                MmsStaleTransferReconciler(
                    transferJournal = InMemoryJournal(throwOnRemove = true).apply { record(entry) },
                    deleteStagedSlot = {},
                    accessGuard = createAccessGuard(holdsRole = true),
                    persistenceAdapter = FakePersistenceAdapter(),
                    lifecycleHooks = RecordingHooks(),
                )
            val removeError =
                runCatching {
                    propagateJournalFailure.reconcileStaleEntries(
                        staleEntries = listOf(entry),
                        nowEpochMs = nowMs,
                        storageErrorPolicy = MmsStaleStorageErrorPolicy.PROPAGATE,
                    )
                }.exceptionOrNull()
            assertEquals("journal remove failed", removeError?.message)
        }

    @Test
    fun `MmsStagedFilePruneWorker returns retry when journal removal fails`() =
        runTest {
            val nowMs = 2_000_000_000L
            val staleMs = nowMs - MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS - 60_000L
            val failingJournal =
                InMemoryJournal(throwOnRemove = true).apply {
                    record(MmsTransferMetadata("tx-retry", MmsTransferKind.OUTBOUND_ACK, "slot-ack", 10L, 1, false, staleMs))
                }
            MmsStagedFilePruneWorker.testAccessGuardOverride = createAccessGuard(holdsRole = true)
            MmsStagedFilePruneWorker.testPersistenceAdapterOverride = FakePersistenceAdapter()
            MmsStagedFilePruneWorker.testLifecycleHooksOverride = RecordingHooks()
            MmsStagedFilePruneWorker.testTransferJournalOverride = failingJournal
            MmsStagedFilePruneWorker.testClockEpochMsOverride = { nowMs }

            val worker =
                TestListenableWorkerBuilder<MmsStagedFilePruneWorker>(context)
                    .setInputData(
                        workDataOf(MmsStagedFilePruneWorker.KEY_MAX_AGE_MS to MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS),
                    ).build()

            val result = worker.doWork()
            assertTrue("Expected Result.retry() on storage failure", result is ListenableWorker.Result.Retry)
        }

    @Test
    fun `reconcileStaleEntries propagates CancellationException from persistence and lifecycle hooks`() =
        runTest {
            val nowMs = 2_000_000_000L
            val outbound = MmsTransferMetadata("tx-out", MmsTransferKind.OUTBOUND_SEND, "slot-out", 101L, 1, false, nowMs - 60_000L)
            val inbound = MmsTransferMetadata("tx-in", MmsTransferKind.INBOUND_DOWNLOAD, "slot-in", 202L, 2, true, nowMs - 60_000L)

            assertCancellationPropagates("read cancelled", outbound, nowMs) {
                MmsStaleTransferReconciler(
                    transferJournal = InMemoryJournal().apply { record(outbound) },
                    deleteStagedSlot = {},
                    accessGuard = createAccessGuard(holdsRole = true),
                    persistenceAdapter = FakePersistenceAdapter(readError = CancellationException("read cancelled")),
                    lifecycleHooks = RecordingHooks(),
                )
            }
            assertCancellationPropagates("reconcile cancelled", outbound, nowMs) {
                MmsStaleTransferReconciler(
                    transferJournal = InMemoryJournal().apply { record(outbound) },
                    deleteStagedSlot = {},
                    accessGuard = createAccessGuard(holdsRole = true),
                    persistenceAdapter = FakePersistenceAdapter(reconcileError = CancellationException("reconcile cancelled")),
                    lifecycleHooks = RecordingHooks(),
                )
            }
            assertCancellationPropagates("outbound hook cancelled", outbound, nowMs) {
                MmsStaleTransferReconciler(
                    transferJournal = InMemoryJournal().apply { record(outbound) },
                    deleteStagedSlot = {},
                    accessGuard = createAccessGuard(holdsRole = true),
                    persistenceAdapter = FakePersistenceAdapter(),
                    lifecycleHooks =
                        object : MmsTransferLifecycleHooks {
                            override suspend fun onOutboundMmsFailedSuspend(event: OutboundMmsFailedEvent) {
                                yield()
                                throw CancellationException("outbound hook cancelled")
                            }
                        },
                )
            }
            assertCancellationPropagates("inbound hook cancelled", inbound, nowMs) {
                MmsStaleTransferReconciler(
                    transferJournal = InMemoryJournal().apply { record(inbound) },
                    deleteStagedSlot = {},
                    accessGuard = createAccessGuard(holdsRole = true),
                    persistenceAdapter = FakePersistenceAdapter(),
                    lifecycleHooks =
                        object : MmsTransferLifecycleHooks {
                            override suspend fun onInboundMmsDownloadFailedSuspend(event: InboundMmsDownloadFailedEvent) {
                                yield()
                                throw CancellationException("inbound hook cancelled")
                            }
                        },
                )
            }
        }

    @Test
    fun `reconcileStaleEntries retains provider entries without custody and removes non-provider entries`() =
        runTest {
            val nowMs = 2_000_000_000L
            val journal = InMemoryJournal()
            val outbound = MmsTransferMetadata("tx-out", MmsTransferKind.OUTBOUND_SEND, "slot-out", 101L, 1, false, nowMs - 60_000L)
            val ack = MmsTransferMetadata("tx-ack", MmsTransferKind.OUTBOUND_ACK, "slot-ack", 202L, 1, false, nowMs - 60_000L)
            val noMms = MmsTransferMetadata("tx-none", MmsTransferKind.INBOUND_DOWNLOAD, "slot-none", 0L, 1, false, nowMs - 60_000L)
            listOf(outbound, ack, noMms).forEach(journal::record)

            val persistence = FakePersistenceAdapter()
            val reconciler =
                MmsStaleTransferReconciler(
                    transferJournal = journal,
                    deleteStagedSlot = {},
                    accessGuard = createAccessGuard(holdsRole = false),
                    persistenceAdapter = persistence,
                    lifecycleHooks = RecordingHooks(),
                )

            val summary =
                reconciler.reconcileStaleEntries(
                    staleEntries = listOf(outbound, ack, noMms),
                    nowEpochMs = nowMs,
                    storageErrorPolicy = MmsStaleStorageErrorPolicy.PROPAGATE,
                )

            assertEquals(0, summary.totalReconciledCount)
            assertTrue(persistence.reconciledCalls.isEmpty())
            assertNotNull(journal.find("tx-out"))
            assertNull(journal.find("tx-ack"))
            assertNull(journal.find("tx-none"))
        }

    @Test
    fun `reconcileStaleEntries marks stale VAULT_OUTBOUND_SEND as FAILED without provider or hook side effects`() =
        runTest {
            val createdMs = 1_999_000_000L
            val nowMs = 2_000_000_000L
            val metaId = seedVaultOutboundMms(msgBox = Telephony.Mms.MESSAGE_BOX_OUTBOX, timestampMs = createdMs)
            val journal = InMemoryJournal()
            val entry = MmsTransferMetadata("tx-vault", MmsTransferKind.VAULT_OUTBOUND_SEND, "slot-vault", metaId, 1, false, createdMs)
            journal.record(entry)
            val deletedSlots = mutableListOf<String>()
            val persistence = FakePersistenceAdapter()
            val hooks = RecordingHooks()
            val reconciler =
                MmsStaleTransferReconciler(
                    transferJournal = journal,
                    deleteStagedSlot = { deletedSlots += it },
                    accessGuard = createAccessGuard(holdsRole = true),
                    persistenceAdapter = persistence,
                    lifecycleHooks = hooks,
                    vaultTrashDaoProvider = { vaultDao },
                )

            val summary = reconciler.reconcileStaleEntries(listOf(entry), nowMs, MmsStaleStorageErrorPolicy.BEST_EFFORT)

            assertEquals(1, summary.reconciledOutboundCount)
            assertEquals(0, summary.reconciledInboundCount)
            assertEquals(listOf("slot-vault"), deletedSlots)
            assertNull(journal.find("tx-vault"))
            assertTrue(persistence.reconciledCalls.isEmpty())
            assertTrue(hooks.outboundFailed.isEmpty())
            assertTrue(hooks.inboundFailed.isEmpty())
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, vaultDao.getArchivedMmsPdu(metaId)?.msgBox)
            assertEquals(nowMs, vaultDao.getMessageMetaById(metaId)?.updatedAtMillis)
            val retryReset =
                vaultDao.resetVaultOutboundMmsForRetry(
                    messageMetaId = metaId,
                    msgBox = Telephony.Mms.MESSAGE_BOX_OUTBOX,
                    dateSeconds = nowMs / 1_000L,
                    transactionId = "retry-tx",
                    messageSize = 256L,
                    subId = 1,
                    simSlot = 0,
                    timestampMillis = nowMs + 1_000L,
                    deliveryReport = null,
                )
            assertTrue("Reconciled FAILED vault row should be eligible for retry reset", retryReset)
        }

    @Test
    fun `reconcileStaleEntries leaves already-sent VAULT_OUTBOUND_SEND intact and removes journal entry`() =
        runTest {
            val nowMs = 2_000_000_000L
            val metaId = seedVaultOutboundMms(msgBox = Telephony.Mms.MESSAGE_BOX_SENT, timestampMs = nowMs - 60_000L)
            val journal = InMemoryJournal()
            val entry =
                MmsTransferMetadata(
                    "tx-vault-sent",
                    MmsTransferKind.VAULT_OUTBOUND_SEND,
                    "slot-sent",
                    metaId,
                    1,
                    false,
                    nowMs - 60_000L,
                )
            journal.record(entry)
            val reconciler =
                MmsStaleTransferReconciler(
                    transferJournal = journal,
                    deleteStagedSlot = {},
                    accessGuard = createAccessGuard(holdsRole = true),
                    persistenceAdapter = FakePersistenceAdapter(),
                    lifecycleHooks = RecordingHooks(),
                    vaultTrashDaoProvider = { vaultDao },
                )

            val summary = reconciler.reconcileStaleEntries(listOf(entry), nowMs, MmsStaleStorageErrorPolicy.PROPAGATE)

            assertEquals(0, summary.reconciledOutboundCount)
            assertNull(journal.find("tx-vault-sent"))
            assertEquals(Telephony.Mms.MESSAGE_BOX_SENT, vaultDao.getArchivedMmsPdu(metaId)?.msgBox)
        }

    @Test
    fun `reconcileStaleEntries retains VAULT_OUTBOUND_SEND journal entry when VaultTrashDao is unavailable or fails`() =
        runTest {
            val nowMs = 2_000_000_000L
            val metaId = seedVaultOutboundMms(msgBox = Telephony.Mms.MESSAGE_BOX_OUTBOX, timestampMs = nowMs - 60_000L)
            val entry =
                MmsTransferMetadata(
                    "tx-vault-unavail",
                    MmsTransferKind.VAULT_OUTBOUND_SEND,
                    "slot-u",
                    metaId,
                    1,
                    false,
                    nowMs - 60_000L,
                )
            val failingDao =
                object : VaultTrashDao by vaultDao {
                    override suspend fun reconcileAbandonedVaultOutboundMms(
                        messageMetaId: Long,
                        updatedAtMillis: Long,
                    ): Boolean = throw IllegalStateException("sqlcipher locked")
                }
            val providers: List<(() -> VaultTrashDao?)?> =
                listOf(
                    null,
                    { null },
                    { throw IllegalStateException("dao provider failed") },
                    { failingDao },
                )

            for (provider in providers) {
                val journal = InMemoryJournal().apply { record(entry) }
                val reconciler =
                    MmsStaleTransferReconciler(
                        transferJournal = journal,
                        deleteStagedSlot = {},
                        accessGuard = createAccessGuard(holdsRole = true),
                        persistenceAdapter = FakePersistenceAdapter(),
                        lifecycleHooks = RecordingHooks(),
                        vaultTrashDaoProvider = provider,
                    )
                val summary = reconciler.reconcileStaleEntries(listOf(entry), nowMs, MmsStaleStorageErrorPolicy.BEST_EFFORT)
                assertEquals(0, summary.reconciledOutboundCount)
                assertNotNull("Journal entry must stay for retry when vault DAO is unavailable", journal.find("tx-vault-unavail"))
                assertEquals(Telephony.Mms.MESSAGE_BOX_OUTBOX, vaultDao.getArchivedMmsPdu(metaId)?.msgBox)
            }
        }

    @Test
    fun `reconcileStaleEntries reconciles VAULT_OUTBOUND_SEND even without ROLE_SMS custody`() =
        runTest {
            val nowMs = 2_000_000_000L
            val metaId = seedVaultOutboundMms(msgBox = Telephony.Mms.MESSAGE_BOX_OUTBOX, timestampMs = nowMs - 60_000L)
            val vaultEntry =
                MmsTransferMetadata(
                    "tx-vault-nocustody",
                    MmsTransferKind.VAULT_OUTBOUND_SEND,
                    "slot-v",
                    metaId,
                    1,
                    false,
                    nowMs - 60_000L,
                )
            val providerEntry =
                MmsTransferMetadata(
                    "tx-pub-nocustody",
                    MmsTransferKind.OUTBOUND_SEND,
                    "slot-p",
                    101L,
                    1,
                    false,
                    nowMs - 60_000L,
                )
            val journal = InMemoryJournal().apply { listOf(vaultEntry, providerEntry).forEach(::record) }
            val persistence = FakePersistenceAdapter()
            val hooks = RecordingHooks()
            val reconciler =
                MmsStaleTransferReconciler(
                    transferJournal = journal,
                    deleteStagedSlot = {},
                    accessGuard = createAccessGuard(holdsRole = false),
                    persistenceAdapter = persistence,
                    lifecycleHooks = hooks,
                    vaultTrashDaoProvider = { vaultDao },
                )

            val summary = reconciler.reconcileStaleEntries(listOf(vaultEntry, providerEntry), nowMs, MmsStaleStorageErrorPolicy.PROPAGATE)

            assertEquals(1, summary.reconciledOutboundCount)
            assertNull(journal.find("tx-vault-nocustody"))
            assertNotNull(journal.find("tx-pub-nocustody"))
            assertTrue(persistence.reconciledCalls.isEmpty())
            assertTrue(hooks.outboundFailed.isEmpty())
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, vaultDao.getArchivedMmsPdu(metaId)?.msgBox)
        }

    @Test
    fun `reconcileStaleEntries propagates CancellationException from vault DAO provider and update`() =
        runTest {
            val nowMs = 2_000_000_000L
            val vaultEntry =
                MmsTransferMetadata(
                    "tx-vault-cancel",
                    MmsTransferKind.VAULT_OUTBOUND_SEND,
                    "slot-vc",
                    55L,
                    1,
                    false,
                    nowMs - 60_000L,
                )

            assertCancellationPropagates("vault provider cancelled", vaultEntry, nowMs) {
                MmsStaleTransferReconciler(
                    transferJournal = InMemoryJournal().apply { record(vaultEntry) },
                    deleteStagedSlot = {},
                    accessGuard = createAccessGuard(holdsRole = true),
                    persistenceAdapter = FakePersistenceAdapter(),
                    lifecycleHooks = RecordingHooks(),
                    vaultTrashDaoProvider = { throw CancellationException("vault provider cancelled") },
                )
            }
            val cancellingDao =
                object : VaultTrashDao by vaultDao {
                    override suspend fun reconcileAbandonedVaultOutboundMms(
                        messageMetaId: Long,
                        updatedAtMillis: Long,
                    ): Boolean {
                        yield()
                        throw CancellationException("vault dao cancelled")
                    }
                }
            assertCancellationPropagates("vault dao cancelled", vaultEntry, nowMs) {
                MmsStaleTransferReconciler(
                    transferJournal = InMemoryJournal().apply { record(vaultEntry) },
                    deleteStagedSlot = {},
                    accessGuard = createAccessGuard(holdsRole = true),
                    persistenceAdapter = FakePersistenceAdapter(),
                    lifecycleHooks = RecordingHooks(),
                    vaultTrashDaoProvider = { cancellingDao },
                )
            }
        }

    @Test
    fun `MmsStagedFilePruneWorker reconciles stale VAULT_OUTBOUND_SEND using testVaultTrashDaoOverride`() =
        runTest {
            val nowMs = 2_000_000_000L
            val staleMs = nowMs - MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS - 60_000L
            val metaId = seedVaultOutboundMms(msgBox = Telephony.Mms.MESSAGE_BOX_OUTBOX, timestampMs = staleMs)
            val journal =
                InMemoryJournal().apply {
                    record(
                        MmsTransferMetadata("tx-worker-vault", MmsTransferKind.VAULT_OUTBOUND_SEND, "slot-wv", metaId, 1, false, staleMs),
                    )
                }
            MmsStagedFilePruneWorker.testAccessGuardOverride = createAccessGuard(holdsRole = false)
            MmsStagedFilePruneWorker.testPersistenceAdapterOverride = FakePersistenceAdapter()
            MmsStagedFilePruneWorker.testLifecycleHooksOverride = RecordingHooks()
            MmsStagedFilePruneWorker.testTransferJournalOverride = journal
            MmsStagedFilePruneWorker.testClockEpochMsOverride = { nowMs }
            MmsStagedFilePruneWorker.testVaultTrashDaoOverride = vaultDao

            val worker =
                TestListenableWorkerBuilder<MmsStagedFilePruneWorker>(context)
                    .setInputData(
                        workDataOf(MmsStagedFilePruneWorker.KEY_MAX_AGE_MS to MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS),
                    ).build()

            val result = worker.doWork()
            assertTrue("Expected Result.success()", result is ListenableWorker.Result.Success)
            val output = (result as ListenableWorker.Result.Success).outputData
            assertEquals(1, output.getInt(MmsStagedFilePruneWorker.KEY_RECONCILED_COUNT, 0))
            assertNull(journal.find("tx-worker-vault"))
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, vaultDao.getArchivedMmsPdu(metaId)?.msgBox)
        }

    private suspend fun seedVaultOutboundMms(
        msgBox: Int,
        timestampMs: Long,
    ): Long {
        val meta =
            MessageMetaEntity(
                threadId = 77L,
                address = "+919820144110",
                protocol = MessageProtocol.MMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                timestampMillis = timestampMs,
                isRead = true,
                displayTitle = "Private",
                previewSummary = "Photo",
                attachmentCount = 1,
                mmsPhotoCount = 1,
                createdAtMillis = timestampMs,
                updatedAtMillis = timestampMs,
                subscriptionId = 1,
                simSlot = 0,
                normalizedAddress = "+919820144110",
                isOutbound = true,
            )
        val pdu = createArchivedMmsPdu(msgBox = msgBox, dateSeconds = timestampMs / 1_000L)
        return vaultDao.insertVaultOutboundMmsAtomic(meta = meta, pdu = pdu, addrs = emptyList(), parts = emptyList())
    }

    private fun createArchivedMmsPdu(
        msgBox: Int,
        dateSeconds: Long,
    ): ArchivedMmsPduEntity =
        ArchivedMmsPduEntity(
            messageMetaId = 0L,
            originalPduId = 0L,
            originalThreadId = 77L,
            msgBox = msgBox,
            dateSeconds = dateSeconds,
            dateSentSeconds = dateSeconds,
            read = true,
            seen = true,
            messageIdHeader = null,
            subject = null,
            subjectCharset = null,
            contentType = "application/vnd.wap.multipart.related",
            contentLocation = null,
            expiry = null,
            messageClass = "personal",
            pduMessageType = 128,
            mmsVersion = 18,
            messageSize = 128L,
            priority = 129,
            readReport = 129,
            reportAllowed = null,
            responseStatus = null,
            status = null,
            transactionId = "tx-vault-seed",
            retrieveStatus = null,
            retrieveText = null,
            retrieveTextCharset = null,
            readStatus = null,
            contentClass = null,
            responseText = null,
            deliveryTime = null,
            deliveryReport = 129,
            locked = false,
            subId = 1,
            textOnly = false,
            creator = context.packageName,
        )

    private suspend fun assertCancellationPropagates(
        expectedMessage: String,
        entry: MmsTransferMetadata,
        nowMs: Long,
        reconcilerFactory: () -> MmsStaleTransferReconciler,
    ) {
        try {
            reconcilerFactory().reconcileStaleEntries(
                staleEntries = listOf(entry),
                nowEpochMs = nowMs,
                storageErrorPolicy = MmsStaleStorageErrorPolicy.BEST_EFFORT,
            )
            fail("Expected CancellationException($expectedMessage) to propagate")
        } catch (expected: CancellationException) {
            assertEquals(expectedMessage, expected.message)
        }
    }

    private fun createAccessGuard(holdsRole: Boolean): TelephonyAccessGuard {
        val onboarding =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit
            }
        val role =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = holdsRole

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return TelephonyAccessGuard(onboarding, role)
    }

    private class InMemoryJournal(
        private val throwOnRemove: Boolean = false,
    ) : MmsTransferJournal {
        private val entries = LinkedHashMap<String, MmsTransferMetadata>()

        override fun record(metadata: MmsTransferMetadata) {
            entries[metadata.transferId] = metadata
        }

        override fun find(transferId: String): MmsTransferMetadata? = entries[transferId]

        override fun remove(transferId: String): MmsTransferMetadata? {
            if (throwOnRemove) {
                throw IllegalStateException("journal remove failed")
            }
            return entries.remove(transferId)
        }

        override fun listOlderThan(cutoffEpochMs: Long): List<MmsTransferMetadata> =
            entries.values.filter { it.createdAtEpochMs <= cutoffEpochMs }

        override fun listAll(): List<MmsTransferMetadata> = entries.values.toList()
    }

    private class RecordingHooks : MmsTransferLifecycleHooks {
        val outboundFailed = mutableListOf<OutboundMmsFailedEvent>()
        val inboundFailed = mutableListOf<InboundMmsDownloadFailedEvent>()

        override suspend fun onOutboundMmsFailedSuspend(event: OutboundMmsFailedEvent) {
            outboundFailed += event
        }

        override suspend fun onInboundMmsDownloadFailedSuspend(event: InboundMmsDownloadFailedEvent) {
            inboundFailed += event
        }
    }

    @Suppress("TooManyFunctions")
    private class FakePersistenceAdapter(
        private val readError: Throwable? = null,
        private val reconcileError: Throwable? = null,
    ) : MmsProviderPersistenceAdapter {
        val reconciledCalls = mutableListOf<Pair<Long, Boolean>>()

        override fun persistOutboundSendReq(
            pdu: SendReqPdu,
            encodedSizeBytes: Int,
            subscriptionId: Int,
            now: EpochMillis,
        ): Long = 1L

        override fun markOutboundSent(
            mmsId: Long,
            serverMessageId: String?,
            responseStatus: MmsResponseStatus,
            sentAt: EpochMillis,
        ): Boolean = true

        override fun markOutboundFailed(
            mmsId: Long,
            responseStatus: MmsResponseStatus?,
        ): Boolean = true

        override fun resetOutboundToOutbox(
            mmsId: Long,
            subscriptionId: Int,
            transactionId: String,
            encodedSizeBytes: Int,
            now: EpochMillis,
        ): Boolean = true

        override fun persistNotificationInd(
            pdu: NotificationIndPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
        ): Long = 2L

        override fun persistRetrievedMms(
            pdu: RetrieveConfPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
            supersededNotificationMmsId: Long?,
        ): Long = 3L

        override fun applyDeliveryReport(pdu: DeliveryIndPdu): Int = 0

        override fun readPersistedMessage(mmsId: Long): PersistedMmsRecord? = null

        override fun readTransferRowForCustody(mmsId: Long): PersistedMmsTransferRow {
            readError?.let { throw it }
            return PersistedMmsTransferRow(
                mmsId = mmsId,
                messageBox = Telephony.Mms.MESSAGE_BOX_OUTBOX,
                messageType = 130,
                subscriptionId = 1,
                threadId = 42L,
                transactionId = "tx-$mmsId",
                contentLocation = "http://mmsc.local/$mmsId",
                subject = "Receipt",
                deliveryStatus = null,
                senderAddress = "+919811122233",
                recipientAddresses = listOf("+919820144110"),
            )
        }

        override fun reconcileAbandonedTransfer(
            mmsId: Long,
            isOutbound: Boolean,
        ): Boolean {
            reconcileError?.let { throw it }
            reconciledCalls += mmsId to isOutbound
            return true
        }
    }
}
