package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class VaultInventorySummaryObserverTest {
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `observeVaultBannerInventorySummary computes counts off main thread and suppresses provider-backed churn`() =
        runBlocking {
            val workerExecutor = Executors.newSingleThreadExecutor { Thread(it, "vault-summary-io-test") }
            val ioDispatcher = workerExecutor.asCoroutineDispatcher()
            try {
                val lockedFlow = MutableStateFlow(true)
                val emissions = CopyOnWriteArrayList<VaultTrashInventory>()
                val dao = database.vaultTrashDao()
                val job =
                    launch(Dispatchers.Default) {
                        observeVaultBannerInventorySummary(database, lockedFlow, ioDispatcher).collect {
                            emissions += it
                        }
                    }

                awaitCondition { emissions.isNotEmpty() }
                assertEquals(0, emissions.last().totalHiddenMessageCount)
                assertTrue(emissions.last().isVaultBiometricLocked)

                val baselineCount = emissions.size
                seedProviderBackedSamples(dao)
                kotlinx.coroutines.delay(120L)
                assertEquals(
                    "Routine PROVIDER_BACKED writes must not emit redundant vault inventory snapshots",
                    baselineCount,
                    emissions.size,
                )

                seedVaultAndTrashSamples(dao)
                awaitCondition { emissions.last().recycleBinMessageCount == 1 }
                val lockedLatest = emissions.last()
                assertEquals(0, lockedLatest.vaultMessageCount)
                assertEquals(0, lockedLatest.vaultConversationCount)
                assertEquals(0, lockedLatest.vaultMmsPhotoCount)
                assertEquals(1, lockedLatest.recycleBinMessageCount)
                assertTrue(lockedLatest.isVaultBiometricLocked)
                assertTrue(lockedLatest.hasHiddenItems)

                lockedFlow.value = false
                awaitCondition { !emissions.last().isVaultBiometricLocked && emissions.last().vaultMessageCount == 3 }
                val unlockedLatest = emissions.last()
                assertFalse(unlockedLatest.isVaultBiometricLocked)
                assertEquals(3, unlockedLatest.vaultMessageCount)
                assertEquals(2, unlockedLatest.vaultConversationCount)
                assertEquals(1, unlockedLatest.recycleBinMessageCount)

                job.cancelAndJoin()
            } finally {
                ioDispatcher.close()
                workerExecutor.shutdownNow()
            }
        }

    @Test
    fun `observeVaultBannerInventorySummary masks Vault and Vault-origin trash in LOCKED and UNLOCKED_DECOY modes`() =
        runBlocking {
            val dao = database.vaultTrashDao()
            dao.insertMessageMeta(
                sampleMessageMeta(20L, "+919800000020", MessageProtocol.MMS, null, MessageStorageState.VAULT_OWNED)
                    .copy(mmsPhotoCount = 2),
            )
            dao.insertMessageMeta(
                sampleMessageMeta(30L, "+919800000030", providerMessageId = null, storageState = MessageStorageState.TRASH_OWNED)
                    .copy(originBeforeTrash = MessageStorageState.VAULT_OWNED),
            )
            dao.insertMessageMeta(
                sampleMessageMeta(31L, "+919800000031", providerMessageId = null, storageState = MessageStorageState.TRASH_OWNED)
                    .copy(originBeforeTrash = MessageStorageState.PROVIDER_BACKED),
            )

            val sessionModeFlow = MutableStateFlow(VaultSessionMode.LOCKED)
            val lockedInventory =
                observeVaultBannerInventorySummary(database, sessionModeFlow, Dispatchers.Unconfined).first()
            assertEquals(0, lockedInventory.vaultConversationCount)
            assertEquals(0, lockedInventory.vaultMessageCount)
            assertEquals(0, lockedInventory.vaultMmsPhotoCount)
            assertEquals(1, lockedInventory.recycleBinMessageCount)
            assertTrue(lockedInventory.isVaultBiometricLocked)

            sessionModeFlow.value = VaultSessionMode.UNLOCKED_DECOY
            val decoyInventory =
                observeVaultBannerInventorySummary(database, sessionModeFlow, Dispatchers.Unconfined).first()
            assertEquals(lockedInventory, decoyInventory)

            sessionModeFlow.value = VaultSessionMode.UNLOCKED_REAL
            val realInventory =
                observeVaultBannerInventorySummary(database, sessionModeFlow, Dispatchers.Unconfined).first()
            assertEquals(1, realInventory.vaultConversationCount)
            assertEquals(1, realInventory.vaultMessageCount)
            assertEquals(2, realInventory.vaultMmsPhotoCount)
            assertEquals(2, realInventory.recycleBinMessageCount)
            assertFalse(realInventory.isVaultBiometricLocked)
        }

    private suspend fun awaitCondition(condition: () -> Boolean) {
        withTimeout(5_000L) {
            while (!condition()) {
                kotlinx.coroutines.delay(15L)
            }
        }
    }

    private suspend fun seedProviderBackedSamples(dao: com.mysmsapp.privatesms.core.database.VaultTrashDao) {
        dao.insertMessageMeta(
            sampleMessageMeta(10L, "+919800000001", providerMessageId = 1L, storageState = MessageStorageState.PROVIDER_BACKED),
        )
        dao.insertMessageMeta(
            sampleMessageMeta(11L, "+919800000002", providerMessageId = 2L, storageState = MessageStorageState.PROVIDER_BACKED),
        )
    }

    private suspend fun seedVaultAndTrashSamples(dao: com.mysmsapp.privatesms.core.database.VaultTrashDao) {
        dao.insertMessageMeta(
            sampleMessageMeta(20L, "+919800000020", providerMessageId = null, storageState = MessageStorageState.VAULT_OWNED),
        )
        dao.insertMessageMeta(
            sampleMessageMeta(20L, "+919800000020", providerMessageId = null, storageState = MessageStorageState.VAULT_OWNED),
        )
        dao.insertMessageMeta(
            sampleMessageMeta(21L, "+919800000021", providerMessageId = null, storageState = MessageStorageState.VAULT_OWNED),
        )
        dao.insertMessageMeta(
            sampleMessageMeta(30L, "+919800000030", providerMessageId = null, storageState = MessageStorageState.TRASH_OWNED),
        )
    }

    @Test
    fun `loadStarredMessageThreadIndexDirect resolves provider-backed SMS and MMS threads via index and ignores hidden rows`() =
        runBlocking {
            val dao = database.vaultTrashDao()
            dao.insertMessageMeta(
                sampleMessageMeta(
                    threadId = 101L,
                    address = "+919811111111",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 501L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                ),
            )
            dao.insertMessageMeta(
                sampleMessageMeta(
                    threadId = 202L,
                    address = "+919822222222",
                    protocol = MessageProtocol.MMS,
                    providerMessageId = 601L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                ),
            )
            dao.insertMessageMeta(
                sampleMessageMeta(
                    threadId = 303L,
                    address = "+919833333333",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 701L,
                    storageState = MessageStorageState.VAULT_OWNED,
                ),
            )

            // Empty starred table returns Empty immediately
            assertEquals(
                StarredMessageThreadIndex.Empty,
                observeStarredMessageThreadIndex(database, Dispatchers.IO).first(),
            )

            // Star SMS 501, MMS 601, and hidden SMS 701
            database.starredMessageDao().starAll(
                listOf(
                    StarredMessageEntity("sms:501", 1_000L),
                    StarredMessageEntity("mms:601", 2_000L),
                    StarredMessageEntity("sms:701", 3_000L),
                ),
            )

            val index =
                loadStarredMessageThreadIndexDirect(
                    database = database,
                    starredMessageIds = setOf("sms:501", "mms:601", "sms:701"),
                    ioDispatcher = Dispatchers.IO,
                )
            assertEquals(setOf(101L, 202L), index.threadIds)
            assertFalse(303L in index.threadIds)
        }

    @Test
    fun `resolveBatchMessageMetaIdsForTrash deduplicates and resolves multiple provider messages in one pass`() =
        runBlocking {
            val dao = database.vaultTrashDao()
            val id1 =
                dao.insertMessageMeta(
                    sampleMessageMeta(
                        threadId = 50L,
                        address = "+919855555555",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 1001L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                    ),
                )
            val id2 =
                dao.insertMessageMeta(
                    sampleMessageMeta(
                        threadId = 50L,
                        address = "+919855555555",
                        protocol = MessageProtocol.MMS,
                        providerMessageId = 1002L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                    ),
                )
            var reconcileCalls = 0
            val resolved =
                resolveBatchMessageMetaIdsForTrash(
                    messageIds = listOf("sms:1001", "mms:1002", "sms:1001", "invalid-id"),
                    vaultTrashDao = dao,
                    reconcileSingleUri = { reconcileCalls++ },
                )
            assertEquals(mapOf("sms:1001" to id1, "mms:1002" to id2), resolved)
            assertEquals(0, reconcileCalls)
        }

    @Test
    fun `resolveBatchMessageMetaIdsForTrash batches queries per protocol and reconciles only missing rows`() =
        runBlocking {
            val countingDao = CountingVaultTrashDao(database.vaultTrashDao())
            val sms1 = insertBatchTestMeta(countingDao, 60L, MessageProtocol.SMS, 2001L)
            val sms2 = insertBatchTestMeta(countingDao, 60L, MessageProtocol.SMS, 2002L)
            val mms1 = insertBatchTestMeta(countingDao, 60L, MessageProtocol.MMS, 3001L)
            val reconciledUris = mutableListOf<String>()
            var lateSmsId = -1L

            val resolved =
                resolveBatchMessageMetaIdsForTrash(
                    messageIds = listOf("sms:2001", "sms:2002", "sms:2003", "mms:3001", "sms:2001"),
                    vaultTrashDao = countingDao,
                    reconcileSingleUri = { uri ->
                        reconciledUris += uri
                        if (uri == "content://sms/2003") {
                            lateSmsId =
                                insertBatchTestMeta(
                                    database.vaultTrashDao(),
                                    60L,
                                    MessageProtocol.SMS,
                                    2003L,
                                )
                        }
                    },
                )

            assertEquals(
                mapOf("sms:2001" to sms1, "sms:2002" to sms2, "sms:2003" to lateSmsId, "mms:3001" to mms1),
                resolved,
            )
            assertEquals(listOf("content://sms/2003"), reconciledUris)
            assertEquals("Must not fall back to N+1 single-row lookup", 0, countingDao.singleProviderLookupCalls.get())
            assertEquals(3, countingDao.batchProviderLookupCalls.get())
        }

    @Test
    fun `resolveBatchTrashedMetaIdsForUndo awaits deferreds and batch-resolves mixed SMS and MMS tombstones`() =
        runBlocking {
            val countingDao = CountingVaultTrashDao(database.vaultTrashDao())
            val smsTrashedMetaId =
                insertBatchTestMeta(countingDao, 70L, MessageProtocol.SMS, null, MessageStorageState.TRASH_OWNED)
            val mmsTrashedMetaId =
                insertBatchTestMeta(countingDao, 70L, MessageProtocol.MMS, null, MessageStorageState.TRASH_OWNED)
            val vaultMetaId =
                insertBatchTestMeta(countingDao, 70L, MessageProtocol.SMS, null, MessageStorageState.VAULT_OWNED)
            countingDao.upsertSuppressionTombstones(
                listOf(
                    sampleTombstone(smsTrashedMetaId, MessageProtocol.SMS, 4001L, MessageStorageState.TRASH_OWNED),
                    sampleTombstone(mmsTrashedMetaId, MessageProtocol.MMS, 5001L, MessageStorageState.TRASH_OWNED),
                    sampleTombstone(vaultMetaId, MessageProtocol.SMS, 4002L, MessageStorageState.VAULT_OWNED),
                ),
            )

            val resolved =
                resolveBatchTrashedMetaIdsForUndo(
                    messageIds = listOf("sms:3999", "sms:4001", "sms:4002", "mms:5001", "sms:4001"),
                    inFlightTrashDeferreds = mapOf("sms:3999" to CompletableDeferred(listOf(900L))),
                    vaultTrashDao = countingDao,
                )

            assertEquals(setOf(900L, smsTrashedMetaId, mmsTrashedMetaId), resolved.toSet())
            assertFalse(vaultMetaId in resolved)
            assertEquals("Must not call N+1 findTombstoneByProviderId", 0, countingDao.singleTombstoneLookupCalls.get())
            assertEquals("Must not call N+1 getMessageMetaById", 0, countingDao.singleMetaLookupCalls.get())
            assertEquals(2, countingDao.batchTombstoneLookupCalls.get())
            assertEquals(1, countingDao.batchMetaLookupCalls.get())
        }

    private suspend fun insertBatchTestMeta(
        dao: VaultTrashDao,
        threadId: Long,
        protocol: MessageProtocol,
        providerMessageId: Long?,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
    ): Long =
        dao.insertMessageMeta(
            sampleMessageMeta(
                threadId = threadId,
                address = "+9198555555$threadId",
                protocol = protocol,
                providerMessageId = providerMessageId,
                storageState = storageState,
            ),
        )

    private fun sampleTombstone(
        messageMetaId: Long,
        protocol: MessageProtocol,
        suppressedProviderId: Long,
        ownershipState: MessageStorageState,
    ): SuppressionTombstoneEntity =
        SuppressionTombstoneEntity(
            messageMetaId = messageMetaId,
            protocol = protocol,
            suppressedProviderId = suppressedProviderId,
            suppressedProviderUri = "content://${protocol.name.lowercase()}/$suppressedProviderId",
            ownershipState = ownershipState,
            envelopeFingerprint = "fp-$suppressedProviderId",
            createdAtMillis = 1_750_000_000_000L,
        )

    @Test
    fun `sanitizeDatabaseResetErrorMessage strips technical details and preserves plain language`() {
        val fallback = "Could not reset encrypted storage. Please try again."
        assertEquals(
            fallback,
            sanitizeDatabaseResetErrorMessage(
                rawMessage = "Failed to delete unreadable database file: privatesms_encrypted.db-wal",
                fallback = fallback,
            ),
        )
        assertEquals(
            fallback,
            sanitizeDatabaseResetErrorMessage(
                rawMessage = "javax.crypto.AEADBadTagException in AndroidKeyStore",
                fallback = fallback,
            ),
        )
        assertEquals(
            fallback,
            sanitizeDatabaseResetErrorMessage(
                rawMessage = "   ",
                fallback = fallback,
            ),
        )
        assertEquals(
            "Reset cancelled by user.",
            sanitizeDatabaseResetErrorMessage(
                rawMessage = "Reset cancelled by user.",
                fallback = fallback,
            ),
        )
    }

    private fun sampleMessageMeta(
        threadId: Long,
        address: String,
        protocol: MessageProtocol = MessageProtocol.SMS,
        providerMessageId: Long?,
        storageState: MessageStorageState,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = threadId,
            address = address,
            protocol = protocol,
            providerMessageId = providerMessageId,
            storageState = storageState,
            timestampMillis = 1_750_000_000_000L,
            isRead = true,
            displayTitle = address,
            previewSummary = "Test preview",
            createdAtMillis = 1_750_000_000_000L,
            updatedAtMillis = 1_750_000_000_000L,
        )

    private class CountingVaultTrashDao(
        private val delegate: VaultTrashDao,
    ) : VaultTrashDao by delegate {
        val singleProviderLookupCalls = AtomicInteger(0)
        val batchProviderLookupCalls = AtomicInteger(0)
        val singleTombstoneLookupCalls = AtomicInteger(0)
        val batchTombstoneLookupCalls = AtomicInteger(0)
        val singleMetaLookupCalls = AtomicInteger(0)
        val batchMetaLookupCalls = AtomicInteger(0)

        override suspend fun findByProviderMessage(
            protocol: MessageProtocol,
            providerMessageId: Long,
        ): MessageMetaEntity? {
            singleProviderLookupCalls.incrementAndGet()
            return delegate.findByProviderMessage(protocol, providerMessageId)
        }

        override suspend fun findByProviderMessages(
            protocol: MessageProtocol,
            providerMessageIds: List<Long>,
        ): List<MessageMetaEntity> {
            batchProviderLookupCalls.incrementAndGet()
            return delegate.findByProviderMessages(protocol, providerMessageIds)
        }

        override suspend fun findTombstoneByProviderId(
            protocol: MessageProtocol,
            providerId: Long,
        ): SuppressionTombstoneEntity? {
            singleTombstoneLookupCalls.incrementAndGet()
            return delegate.findTombstoneByProviderId(protocol, providerId)
        }

        override suspend fun findTombstonesByProviderIds(
            protocol: MessageProtocol,
            providerIds: List<Long>,
        ): List<SuppressionTombstoneEntity> {
            batchTombstoneLookupCalls.incrementAndGet()
            return delegate.findTombstonesByProviderIds(protocol, providerIds)
        }

        override suspend fun getMessageMetaById(messageMetaId: Long): MessageMetaEntity? {
            singleMetaLookupCalls.incrementAndGet()
            return delegate.getMessageMetaById(messageMetaId)
        }

        override suspend fun getMessageMetasByIds(ids: List<Long>): List<MessageMetaEntity> {
            batchMetaLookupCalls.incrementAndGet()
            return delegate.getMessageMetasByIds(ids)
        }
    }
}
