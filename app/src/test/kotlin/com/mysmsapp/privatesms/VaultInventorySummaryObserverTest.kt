package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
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
                awaitCondition { emissions.last().vaultMessageCount == 3 && emissions.last().recycleBinMessageCount == 1 }
                val latest = emissions.last()
                assertEquals(3, latest.vaultMessageCount)
                assertEquals(2, latest.vaultConversationCount)
                assertEquals(1, latest.recycleBinMessageCount)
                assertTrue(latest.hasHiddenItems)

                lockedFlow.value = false
                awaitCondition { !emissions.last().isVaultBiometricLocked }
                assertFalse(emissions.last().isVaultBiometricLocked)

                job.cancelAndJoin()
            } finally {
                ioDispatcher.close()
                workerExecutor.shutdownNow()
            }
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
}
