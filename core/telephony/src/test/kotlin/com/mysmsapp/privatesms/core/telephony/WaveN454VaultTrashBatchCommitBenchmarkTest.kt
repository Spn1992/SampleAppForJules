package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.MmsHideSnapshotBatchItem
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RematerializationBatchItem
import com.mysmsapp.privatesms.core.database.SmsHideSnapshotBatchItem
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
@Config(sdk = [34])
class WaveN454VaultTrashBatchCommitBenchmarkTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var rawDao: VaultTrashDao
    private lateinit var spyDao: InstrumentingVaultTrashDao
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var crypto: TinkStreamingAttachmentCrypto
    private lateinit var stateMachine: VaultTrashStateMachine
    private lateinit var reconciler: TelephonySyncReconciler
    private val txnDepth = AtomicInteger(0)
    private val topLevelCommits = AtomicInteger(0)
    private val sqlQueries = AtomicInteger(0)
    private val sqlExistsThreadStateQueries = AtomicInteger(0)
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
                .setQueryCallback(
                    { sqlQuery, _ ->
                        when {
                            sqlQuery.startsWith("BEGIN") -> txnDepth.incrementAndGet()
                            sqlQuery == "TRANSACTION SUCCESSFUL" -> {
                                if (txnDepth.get() == 1) {
                                    topLevelCommits.incrementAndGet()
                                }
                            }
                            sqlQuery == "END TRANSACTION" -> txnDepth.decrementAndGet()
                            else -> {
                                sqlQueries.incrementAndGet()
                                if (
                                    sqlQuery.contains("SELECT EXISTS", ignoreCase = true) &&
                                    sqlQuery.contains("thread_id", ignoreCase = true) &&
                                    sqlQuery.contains("storage_state", ignoreCase = true)
                                ) {
                                    sqlExistsThreadStateQueries.incrementAndGet()
                                }
                            }
                        }
                    },
                    Runnable::run,
                ).build()
        rawDao = database.vaultTrashDao()
        spyDao = InstrumentingVaultTrashDao(rawDao)
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
        stateMachine =
            VaultTrashStateMachine(
                dao = spyDao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { currentClockMillis },
            )
        reconciler =
            TelephonySyncReconciler(
                dao = rawDao,
                providerGateway = provider,
                stateMachine = stateMachine,
                clockMillis = { currentClockMillis },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun bulkTransitionsOn200MessagesAcross20Threads_batchCommitsAndAvoidPerThreadExistenceQueries() =
        runTest {
            val allMetaIds = seed200MessagesAcross20Threads()
            assertEquals(TOTAL_MESSAGES, allMetaIds.size)

            val lockStats =
                measureOperation("lockToVault(200 PROVIDER->VAULT)") {
                    val result = stateMachine.lockToVault(allMetaIds)
                    assertEquals(allMetaIds, result.map { it.messageMetaId })
                }
            val vaultToTrashStats =
                measureOperation("moveToTrash(200 VAULT->TRASH)") {
                    val result = stateMachine.moveToTrash(allMetaIds)
                    assertEquals(allMetaIds, result.map { it.messageMetaId })
                }
            val restoreToVaultStats =
                measureOperation("restoreFromTrash(200 TRASH->VAULT)") {
                    val result = stateMachine.restoreFromTrash(allMetaIds)
                    assertEquals(allMetaIds, result.map { it.messageMetaId })
                }
            val unvaultStats =
                measureOperation("unvaultToInbox(200 VAULT->PROVIDER)") {
                    val result = stateMachine.unvaultToInbox(allMetaIds)
                    assertEquals(allMetaIds, result.map { it.messageMetaId })
                }
            val inboxToTrashStats =
                measureOperation("moveToTrash(200 PROVIDER->TRASH)") {
                    val result = stateMachine.moveToTrash(allMetaIds)
                    assertEquals(allMetaIds, result.map { it.messageMetaId })
                }
            val restoreToInboxStats =
                measureOperation("restoreFromTrash(200 TRASH->PROVIDER)") {
                    val result = stateMachine.restoreFromTrash(allMetaIds)
                    assertEquals(allMetaIds, result.map { it.messageMetaId })
                }

            stateMachine.lockToVault(allMetaIds)
            val vaultedThreadKeys =
                rawDao
                    .getMessageMetasByIds(allMetaIds)
                    .map { HiddenThreadSelectionKey(it.threadId, MessageStorageState.VAULT_OWNED) }
                    .toSet()
            val offboardingStats =
                measureOperation("restoreHiddenThreadsForOffboarding(200 VAULT->PROVIDER)") {
                    val outcome = stateMachine.restoreHiddenThreadsForOffboarding(vaultedThreadKeys)
                    assertEquals(TOTAL_MESSAGES, outcome.restoredMessageCount)
                    assertEquals(vaultedThreadKeys.size, outcome.restoredThreadCount)
                }

            // Expected chunk count = ceil(200 / 16) = 13.
            // Each Room @Transaction also triggers 1 InvalidationTracker sync transaction (2 top-level txns/chunk).
            assertBatchOperationStats(
                "lockToVault(PROVIDER->VAULT)",
                lockStats,
                expectedBatchCommits = MAX_CHUNK_TXNS,
                maxTopLevelCommits =
                    MAX_CHUNK_TXNS * 2,
            )
            assertBatchOperationStats(
                "moveToTrash(VAULT->TRASH)",
                vaultToTrashStats,
                expectedBatchCommits = MAX_CHUNK_TXNS,
                maxTopLevelCommits =
                    MAX_CHUNK_TXNS * 4,
            )
            assertBatchOperationStats(
                "restoreFromTrash(TRASH->VAULT)",
                restoreToVaultStats,
                expectedBatchCommits = MAX_CHUNK_TXNS,
                maxTopLevelCommits =
                    MAX_CHUNK_TXNS * 2,
            )
            assertBatchOperationStats(
                "unvaultToInbox(VAULT->PROVIDER)",
                unvaultStats,
                expectedBatchCommits = MAX_CHUNK_TXNS,
                maxTopLevelCommits =
                    MAX_CHUNK_TXNS * 2,
            )
            assertBatchOperationStats(
                "moveToTrash(PROVIDER->TRASH)",
                inboxToTrashStats,
                expectedBatchCommits = MAX_CHUNK_TXNS,
                maxTopLevelCommits =
                    MAX_CHUNK_TXNS * 2,
            )
            assertBatchOperationStats(
                "restoreFromTrash(TRASH->PROVIDER)",
                restoreToInboxStats,
                expectedBatchCommits = MAX_CHUNK_TXNS,
                maxTopLevelCommits =
                    MAX_CHUNK_TXNS * 2,
            )
            assertBatchOperationStats(
                "restoreHiddenThreadsForOffboarding",
                offboardingStats,
                expectedBatchCommits = MAX_CHUNK_TXNS,
                maxTopLevelCommits =
                    MAX_CHUNK_TXNS * 2,
            )
        }

    @Test
    fun partialProviderDeleteFailureDuringBulkHide_rollsBackOnlyUnappliedItemsAndPreservesDeletedOnes() =
        runTest {
            val sms1 = provider.seedSms("+15551000001", "First survives delete")
            val sms2 = provider.seedSms("+15551000002", "Second fails delete")
            val sms3 = provider.seedSms("+15551000003", "Third unattempted")
            reconciler.reconcileWithProvider()
            val m1 = rawDao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
            val m2 = rawDao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId
            val m3 = rawDao.findByProviderMessage(MessageProtocol.SMS, sms3)!!.messageMetaId

            val failingGateway =
                object : TelephonyProviderGateway by provider {
                    override fun deleteSms(providerSmsId: Long): Boolean =
                        if (providerSmsId == sms2) false else provider.deleteSms(providerSmsId)
                }
            val cleanedPassbookIds = mutableListOf<String>()
            val partialMachine =
                VaultTrashStateMachine(
                    dao = rawDao,
                    providerGateway = failingGateway,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    passbookCleanupHook = PassbookCleanupHook { ids -> cleanedPassbookIds.addAll(ids) },
                )

            try {
                partialMachine.lockToVault(listOf(m1, m2, m3))
                fail("Expected VaultTrashTransitionException when deleteSms returns false for sms2")
            } catch (_: VaultTrashTransitionException) {
                // Expected
            }

            // Item 1 was deleted from TelephonyProvider -> must remain VAULT_OWNED with Passbook cleanup triggered
            assertEquals(MessageStorageState.VAULT_OWNED, rawDao.getMessageMetaById(m1)?.storageState)
            assertNull(provider.readSmsEnvelope(sms1))
            assertEquals(listOf("sms:$sms1"), cleanedPassbookIds)

            // Items 2 and 3 remain in TelephonyProvider -> must be rolled back to PROVIDER_BACKED
            assertEquals(MessageStorageState.PROVIDER_BACKED, rawDao.getMessageMetaById(m2)?.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, rawDao.getMessageMetaById(m3)?.storageState)
            assertNull(rawDao.getTombstoneForMessage(m2))
            assertNull(rawDao.getTombstoneForMessage(m3))
            assertNull(rawDao.getVaultedThread(rawDao.getMessageMetaById(m2)!!.threadId))
            assertTrue(provider.readSmsEnvelope(sms2) != null)
            assertTrue(provider.readSmsEnvelope(sms3) != null)
        }

    @Test
    fun partialProviderInsertFailureDuringBulkUnvault_finalizesInsertedItemsAndKeepsFailedItemArchived() =
        runTest {
            val sms1 = provider.seedSms("+15552000001", "Unvault first ok")
            val sms2 = provider.seedSms("+15552000002", "Unvault second fails")
            val sms3 = provider.seedSms("+15552000003", "Unvault third unattempted")
            reconciler.reconcileWithProvider()
            val m1 = rawDao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
            val m2 = rawDao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId
            val m3 = rawDao.findByProviderMessage(MessageProtocol.SMS, sms3)!!.messageMetaId
            stateMachine.lockToVault(listOf(m1, m2, m3))

            val failingGateway =
                object : TelephonyProviderGateway by provider {
                    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
                        if (envelope.body == "Unvault second fails") {
                            error("Simulated provider insert failure")
                        }
                        return provider.insertSms(envelope)
                    }
                }
            val partialMachine =
                VaultTrashStateMachine(
                    dao = rawDao,
                    providerGateway = failingGateway,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                )

            try {
                partialMachine.unvaultToInbox(listOf(m1, m2, m3))
                fail("Expected VaultTrashTransitionException when insertSms fails on second item")
            } catch (_: VaultTrashTransitionException) {
                // Expected
            }

            // Item 1 was inserted & verified in provider -> finalized as PROVIDER_BACKED
            assertEquals(MessageStorageState.PROVIDER_BACKED, rawDao.getMessageMetaById(m1)?.storageState)
            assertEquals(1, provider.currentSmsCount())

            // Items 2 and 3 remain safely VAULT_OWNED with archived envelopes intact
            assertEquals(MessageStorageState.VAULT_OWNED, rawDao.getMessageMetaById(m2)?.storageState)
            assertEquals(MessageStorageState.VAULT_OWNED, rawDao.getMessageMetaById(m3)?.storageState)
            assertTrue(rawDao.getArchivedSms(m2) != null)
            assertTrue(rawDao.getArchivedSms(m3) != null)
        }

    @Test
    fun mixedOriginRestoreFromTrash_preservesExactInputOrderAcrossVaultAndInboxTargets() =
        runTest {
            val s1 = provider.seedSms("+15553000001", "Vault origin 1")
            val s2 = provider.seedSms("+15553000002", "Inbox origin 2")
            val s3 = provider.seedSms("+15553000003", "Vault origin 3")
            val s4 = provider.seedSms("+15553000004", "Inbox origin 4")
            reconciler.reconcileWithProvider()
            val m1 = rawDao.findByProviderMessage(MessageProtocol.SMS, s1)!!.messageMetaId
            val m2 = rawDao.findByProviderMessage(MessageProtocol.SMS, s2)!!.messageMetaId
            val m3 = rawDao.findByProviderMessage(MessageProtocol.SMS, s3)!!.messageMetaId
            val m4 = rawDao.findByProviderMessage(MessageProtocol.SMS, s4)!!.messageMetaId

            stateMachine.lockToVault(listOf(m1, m3))
            stateMachine.moveToTrash(listOf(m1, m2, m3, m4))

            val requestOrder = listOf(m4, m1, m2, m3)
            val restored = stateMachine.restoreFromTrash(requestOrder)
            assertEquals(requestOrder, restored.map { it.messageMetaId })
            assertEquals(
                listOf(
                    MessageStorageState.PROVIDER_BACKED,
                    MessageStorageState.VAULT_OWNED,
                    MessageStorageState.PROVIDER_BACKED,
                    MessageStorageState.VAULT_OWNED,
                ),
                restored.map { it.storageState },
            )
        }

    private fun assertBatchOperationStats(
        label: String,
        stats: OperationStats,
        expectedBatchCommits: Int,
        maxTopLevelCommits: Int,
    ) {
        assertEquals("$label should execute exactly $expectedBatchCommits batch commits", expectedBatchCommits, stats.batchCommitCalls)
        assertTrue(
            "$label should commit in batched chunks (<= $maxTopLevelCommits), got ${stats.topLevelCommits}",
            stats.topLevelCommits <= maxTopLevelCommits,
        )
        assertEquals("$label must not use single-item commit helpers", 0, stats.singleCommitCalls)
        assertEquals("$label must not use single-item archive reads", 0, stats.singleArchiveReadCalls)
        assertEquals("$label must not run per-thread exists queries", 0, stats.existsThreadQueries)
    }

    private suspend fun seed200MessagesAcross20Threads(): List<Long> {
        val tinyImage = ByteArray(1024) { idx -> (idx % 251).toByte() }
        for (threadIdx in 1..THREAD_COUNT) {
            val address = "+1555000%04d".format(threadIdx)
            for (msgIdx in 1..SMS_PER_THREAD) {
                provider.seedSms(
                    address = address,
                    body = "Thread $threadIdx SMS #$msgIdx",
                    dateMillis = currentClockMillis + threadIdx * 1000L + msgIdx,
                )
            }
            for (mmsIdx in 1..MMS_PER_THREAD) {
                provider.seedGroupMms(
                    subject = "Thread $threadIdx MMS #$mmsIdx",
                    addresses =
                        listOf(
                            MmsAddressEntry(0, address, MmsAddressEntry.PDU_HEADER_FROM),
                            MmsAddressEntry(1, "+15559990000", MmsAddressEntry.PDU_HEADER_TO),
                        ),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                fileName = "caption.txt",
                                textContent = "MMS body $threadIdx-$mmsIdx",
                            ),
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 1,
                                contentType = "image/jpeg",
                                fileName = "img_${threadIdx}_$mmsIdx.jpg",
                                binaryBytes = tinyImage,
                            ),
                        ),
                    dateSeconds = (currentClockMillis / 1000L) + threadIdx * 100L + mmsIdx,
                )
            }
        }
        reconciler.reconcileWithProvider()
        return rawDao.getMessagesByState(MessageStorageState.PROVIDER_BACKED).map { it.messageMetaId }
    }

    private suspend fun measureOperation(
        label: String,
        block: suspend () -> Unit,
    ): OperationStats {
        txnDepth.set(0)
        topLevelCommits.set(0)
        sqlQueries.set(0)
        sqlExistsThreadStateQueries.set(0)
        spyDao.reset()
        val startNanos = System.nanoTime()
        block()
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000.0
        val stats =
            OperationStats(
                batchCommitCalls = spyDao.batchCommitCalls.get(),
                topLevelCommits = topLevelCommits.get(),
                queries = sqlQueries.get(),
                existsThreadQueries = sqlExistsThreadStateQueries.get(),
                singleCommitCalls = spyDao.singleCommitCalls.get(),
                singleArchiveReadCalls = spyDao.singleArchiveReadCalls.get(),
                elapsedMillis = elapsedMillis,
            )
        println(
            "BENCHMARK [$label]: batchCommits=${stats.batchCommitCalls}, topLevelCommits=${stats.topLevelCommits}, " +
                "queries=${stats.queries}, existsThreadQueries=${stats.existsThreadQueries}, " +
                "singleCommits=${stats.singleCommitCalls}, singleArchiveReads=${stats.singleArchiveReadCalls}, " +
                "elapsedMs=${"%.2f".format(stats.elapsedMillis)}",
        )
        return stats
    }

    private data class OperationStats(
        val batchCommitCalls: Int,
        val topLevelCommits: Int,
        val queries: Int,
        val existsThreadQueries: Int,
        val singleCommitCalls: Int,
        val singleArchiveReadCalls: Int,
        val elapsedMillis: Double,
    )

    private class InstrumentingVaultTrashDao(
        private val delegate: VaultTrashDao,
    ) : VaultTrashDao by delegate {
        val batchCommitCalls = AtomicInteger(0)
        val singleCommitCalls = AtomicInteger(0)
        val singleArchiveReadCalls = AtomicInteger(0)

        fun reset() {
            batchCommitCalls.set(0)
            singleCommitCalls.set(0)
            singleArchiveReadCalls.set(0)
        }

        override suspend fun commitHideSnapshotsBatchBeforeProviderDelete(
            smsItems: List<SmsHideSnapshotBatchItem>,
            mmsItems: List<MmsHideSnapshotBatchItem>,
        ) {
            batchCommitCalls.incrementAndGet()
            delegate.commitHideSnapshotsBatchBeforeProviderDelete(smsItems, mmsItems)
        }

        override suspend fun finalizeRematerializationBatchToProviderBacked(
            items: List<RematerializationBatchItem>,
            clearVaultThreadIfEmpty: Boolean,
        ) {
            batchCommitCalls.incrementAndGet()
            delegate.finalizeRematerializationBatchToProviderBacked(items, clearVaultThreadIfEmpty)
        }

        override suspend fun transitionEncryptedOwnershipBatchWithoutProviderIo(
            updatedMetas: List<MessageMetaEntity>,
            updatedTombstoneState: MessageStorageState,
        ) {
            batchCommitCalls.incrementAndGet()
            delegate.transitionEncryptedOwnershipBatchWithoutProviderIo(updatedMetas, updatedTombstoneState)
        }

        override suspend fun commitSmsSnapshotAndSuppressBeforeProviderDelete(
            updatedMeta: MessageMetaEntity,
            smsEnvelope: ArchivedSmsEnvelopeEntity,
            tombstone: SuppressionTombstoneEntity,
            vaultThreadRule: VaultedThreadEntity?,
        ) {
            singleCommitCalls.incrementAndGet()
            delegate.commitSmsSnapshotAndSuppressBeforeProviderDelete(
                updatedMeta = updatedMeta,
                smsEnvelope = smsEnvelope,
                tombstone = tombstone,
                vaultThreadRule = vaultThreadRule,
            )
        }

        override suspend fun commitMmsSnapshotAndSuppressBeforeProviderDelete(
            updatedMeta: MessageMetaEntity,
            pdu: ArchivedMmsPduEntity,
            addrs: List<ArchivedMmsAddrEntity>,
            parts: List<ArchivedMmsPartEntity>,
            tombstone: SuppressionTombstoneEntity,
            vaultThreadRule: VaultedThreadEntity?,
        ) {
            singleCommitCalls.incrementAndGet()
            delegate.commitMmsSnapshotAndSuppressBeforeProviderDelete(
                updatedMeta = updatedMeta,
                pdu = pdu,
                addrs = addrs,
                parts = parts,
                tombstone = tombstone,
                vaultThreadRule = vaultThreadRule,
            )
        }

        override suspend fun finalizeRematerializationToProviderBacked(
            restoredMeta: MessageMetaEntity,
            ftsEntry: MessageSearchFtsEntity,
            clearVaultThreadIfEmpty: Boolean,
            originalThreadId: Long,
        ) {
            singleCommitCalls.incrementAndGet()
            delegate.finalizeRematerializationToProviderBacked(
                restoredMeta = restoredMeta,
                ftsEntry = ftsEntry,
                clearVaultThreadIfEmpty = clearVaultThreadIfEmpty,
                originalThreadId = originalThreadId,
            )
        }

        override suspend fun transitionEncryptedOwnershipWithoutProviderIo(
            updatedMeta: MessageMetaEntity,
            updatedTombstoneState: MessageStorageState,
        ) {
            singleCommitCalls.incrementAndGet()
            delegate.transitionEncryptedOwnershipWithoutProviderIo(updatedMeta, updatedTombstoneState)
        }

        override suspend fun getArchivedSms(messageMetaId: Long): ArchivedSmsEnvelopeEntity? {
            singleArchiveReadCalls.incrementAndGet()
            return delegate.getArchivedSms(messageMetaId)
        }

        override suspend fun getArchivedMmsPdu(messageMetaId: Long): ArchivedMmsPduEntity? {
            singleArchiveReadCalls.incrementAndGet()
            return delegate.getArchivedMmsPdu(messageMetaId)
        }

        override suspend fun getArchivedMmsAddrs(messageMetaId: Long): List<ArchivedMmsAddrEntity> {
            singleArchiveReadCalls.incrementAndGet()
            return delegate.getArchivedMmsAddrs(messageMetaId)
        }

        override suspend fun getArchivedMmsParts(messageMetaId: Long): List<ArchivedMmsPartEntity> {
            singleArchiveReadCalls.incrementAndGet()
            return delegate.getArchivedMmsParts(messageMetaId)
        }
    }

    companion object {
        private const val THREAD_COUNT = 20
        private const val SMS_PER_THREAD = 8
        private const val MMS_PER_THREAD = 2
        private const val TOTAL_MESSAGES = THREAD_COUNT * (SMS_PER_THREAD + MMS_PER_THREAD)
        private const val MAX_CHUNK_TXNS = 13
    }
}
