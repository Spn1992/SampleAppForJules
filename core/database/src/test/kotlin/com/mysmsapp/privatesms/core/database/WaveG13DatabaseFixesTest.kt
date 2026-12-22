package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WaveG13DatabaseFixesTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var boundedDao: BoundedMessageQueryDao
    private lateinit var triageDao: ThreadTriageStateDao
    private lateinit var starredDao: StarredMessageDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        vaultDao = db.vaultTrashDao()
        boundedDao = db.boundedMessageQueryDao()
        triageDao = db.threadTriageStateDao()
        starredDao = db.starredMessageDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun observeHiddenSummaryCountsAndInventoryMetrics_emitLightweightAggregates() =
        runTest {
            assertEquals(
                HiddenMessageSummaryCounts(vaultCount = 0, trashCount = 0, vaultOriginatedTrashCount = 0),
                vaultDao.observeHiddenMessageSummaryCounts().first(),
            )
            assertEquals(
                VaultTrashInventoryMetrics(
                    vaultConversationCount = 0,
                    vaultMessageCount = 0,
                    vaultMmsPhotoCount = 0,
                    recycleBinMessageCount = 0,
                    recycleBinMmsCount = 0,
                    vaultOriginatedTrashCount = 0,
                ),
                vaultDao.observeVaultTrashInventoryMetrics().first(),
            )

            insertMeta(threadId = 10L, address = "+15550000001", providerId = 1L, state = MessageStorageState.VAULT_OWNED)
            insertMeta(threadId = 10L, address = "+15550000001", providerId = 2L, state = MessageStorageState.VAULT_OWNED)
            insertMeta(threadId = 20L, address = "+15550000002", providerId = 3L, state = MessageStorageState.TRASH_OWNED)
            insertMeta(threadId = 30L, address = "+15550000003", providerId = 4L, state = MessageStorageState.PROVIDER_BACKED)

            assertEquals(
                HiddenMessageSummaryCounts(vaultCount = 2, trashCount = 1, vaultOriginatedTrashCount = 0),
                vaultDao.observeHiddenMessageSummaryCounts().first(),
            )
            assertEquals(
                VaultTrashInventoryMetrics(
                    vaultConversationCount = 1,
                    vaultMessageCount = 2,
                    vaultMmsPhotoCount = 0,
                    recycleBinMessageCount = 1,
                    recycleBinMmsCount = 0,
                    vaultOriginatedTrashCount = 0,
                ),
                vaultDao.observeVaultTrashInventoryMetrics().first(),
            )
        }

    @Test
    fun transitionEncryptedOwnershipBatchWithoutProviderIo_updatesMetasAndTombstonesAtomically() =
        runTest {
            val ids =
                (1L..3L).map { index ->
                    val metaId =
                        insertMeta(
                            threadId = 100L,
                            address = "+1555111000$index",
                            providerId = index,
                            state = MessageStorageState.VAULT_OWNED,
                        )
                    vaultDao.upsertSuppressionTombstone(
                        SuppressionTombstoneEntity(
                            messageMetaId = metaId,
                            protocol = MessageProtocol.SMS,
                            suppressedProviderId = index,
                            suppressedProviderUri = "content://sms/$index",
                            envelopeFingerprint = "fp-$index",
                            ownershipState = MessageStorageState.VAULT_OWNED,
                            createdAtMillis = 1_750_000_000_000L,
                        ),
                    )
                    metaId
                }

            val updatedMetas =
                vaultDao.getMessageMetasByIds(ids).map { meta ->
                    meta.copy(
                        storageState = MessageStorageState.TRASH_OWNED,
                        updatedAtMillis = 1_750_000_100_000L,
                    )
                }

            vaultDao.transitionEncryptedOwnershipBatchWithoutProviderIo(
                updatedMetas = updatedMetas,
                updatedTombstoneState = MessageStorageState.TRASH_OWNED,
            )

            assertTrue(vaultDao.getMessageMetasByIds(ids).all { it.storageState == MessageStorageState.TRASH_OWNED })
            assertTrue(
                vaultDao.getTombstonesByMessageMetaIds(ids).all { it.ownershipState == MessageStorageState.TRASH_OWNED },
            )
        }

    @Test
    fun finalizeRematerializationWithOriginalThreadId_cleansOriginalRestoredAndNormalizedAddressRules() =
        runTest {
            val rawAddress = "+1 (555) 987-6543"
            val normalizedKey = SenderAddressNormalizer.DEFAULT.normalize(rawAddress)
            val metaId =
                insertMeta(
                    threadId = 42L,
                    address = rawAddress,
                    providerId = null,
                    state = MessageStorageState.VAULT_OWNED,
                )
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = normalizedKey,
                    lockedAtMillis = 1_750_000_000_000L,
                ),
            )
            // Also seed a legacy un-normalized rule on another thread ID for the same sender
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 77L,
                    normalizedAddressKey = rawAddress,
                    lockedAtMillis = 1_750_000_000_000L,
                ),
            )

            val restoredMeta =
                vaultDao.getMessageMetaById(metaId)!!.copy(
                    threadId = 105L,
                    providerMessageId = 5001L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    updatedAtMillis = 1_750_000_050_000L,
                )
            vaultDao.finalizeRematerializationToProviderBacked(
                restoredMeta = restoredMeta,
                ftsEntry =
                    MessageSearchFtsEntity(
                        rowId = metaId,
                        senderAddress = rawAddress,
                        displayTitle = rawAddress,
                        searchableBody = "Restored secret",
                    ),
                clearVaultThreadIfEmpty = true,
                originalThreadId = 42L,
            )

            assertNull(vaultDao.getVaultedThread(42L))
            assertNull(vaultDao.getVaultedThread(77L))
            assertNull(vaultDao.getVaultedThread(105L))
            assertTrue(vaultDao.getAllVaultedThreads().isEmpty())
            assertTrue(vaultDao.getDistinctVaultedAddresses().isEmpty())
        }

    @Test
    fun boundedDao_directStarredIdLookups_chunkOver500AndExcludeHiddenStates() =
        runTest {
            val providerIds =
                (1L..510L).map { id ->
                    val metaId =
                        insertMeta(
                            threadId = 1L,
                            address = "+1555000$id",
                            providerId = id,
                            state = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = 1_750_000_000_000L + id,
                        )
                    vaultDao.upsertFtsEntry(
                        MessageSearchFtsEntity(
                            rowId = metaId,
                            senderAddress = "+1555000$id",
                            displayTitle = "Sender $id",
                            searchableBody = "Invoice Rs. $id",
                        ),
                    )
                    id
                }
            insertMeta(
                threadId = 2L,
                address = "+15559999999",
                providerId = 9999L,
                state = MessageStorageState.VAULT_OWNED,
            )
            starredDao.star(StarredMessageEntity(messageId = "sms:1", starredAtEpochMillis = 1_750_000_000_001L))
            starredDao.star(StarredMessageEntity(messageId = "sms:510", starredAtEpochMillis = 1_750_000_000_510L))

            assertEquals(setOf("sms:1", "sms:510"), boundedDao.getStarredCanonicalMessageIds().toSet())

            val loaded = boundedDao.getProviderBackedByProtocolAndProviderIds(MessageProtocol.SMS, providerIds + 9999L)
            assertEquals(510, loaded.size)
            assertTrue(loaded.none { it.providerMessageId == 9999L })

            val loadedWithBody =
                boundedDao.getProviderBackedWithBodyByProtocolAndProviderIds(MessageProtocol.SMS, listOf(1L, 510L, 9999L))
            assertEquals(2, loadedWithBody.size)
            assertEquals("Invoice Rs. 510", loadedWithBody.first().searchableBody)
        }

    @Test
    fun threadTriageStateDao_getByThreadKeysMap_chunksOver500Keys() =
        runTest {
            assertTrue(triageDao.getByThreadKeys(emptyList()).isEmpty())
            assertTrue(triageDao.getByThreadKeysMap(emptyList()).isEmpty())

            val keys =
                (1..520).map { i ->
                    val key = "thread:$i"
                    triageDao.upsert(
                        ThreadTriageStateEntity(
                            threadKey = key,
                            isMuted = i % 2 == 0,
                            updatedAtMillis = 1_750_000_000_000L + i,
                        ),
                    )
                    key
                }

            val map = triageDao.getByThreadKeysMap(keys)
            assertEquals(520, map.size)
            assertTrue(map["thread:2"]?.isMuted == true)
            assertFalse(map["thread:1"]?.isMuted == true)
        }

    @Test
    fun threadTriageStateDao_deleteByThreadKeys_handlesEmptyDuplicatesUntouchedAndOver500Keys() =
        runTest {
            assertEquals(0, triageDao.deleteByThreadKeys(emptyList()))

            val toDeleteKeys =
                (1..520).map { i ->
                    val key = "delete:$i"
                    triageDao.upsert(
                        ThreadTriageStateEntity(
                            threadKey = key,
                            isArchived = true,
                            updatedAtMillis = 1_750_000_000_000L + i,
                        ),
                    )
                    key
                }
            val untouchedKey = "keep:1"
            triageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = untouchedKey,
                    isPinned = true,
                    updatedAtMillis = 1_750_000_001_000L,
                ),
            )

            // Include duplicates and a nonexistent key alongside >500 real keys.
            val deletedCount = triageDao.deleteByThreadKeys(toDeleteKeys + listOf("delete:1", "delete:520", "missing:1"))
            assertEquals(520, deletedCount)

            val remaining = triageDao.getAll()
            assertEquals(listOf(untouchedKey), remaining.map { it.threadKey })
            assertTrue(remaining.single().isPinned)
        }

    @Test
    fun vaultTrashDao_getDistinctVaultOwnedThreadIds_returnsOnlyDistinctVaultOwnedThreads() =
        runTest {
            assertTrue(vaultDao.getDistinctVaultOwnedThreadIds().isEmpty())

            insertMeta(threadId = 10L, address = "+15550000001", providerId = 1L, state = MessageStorageState.VAULT_OWNED)
            insertMeta(threadId = 10L, address = "+15550000001", providerId = 2L, state = MessageStorageState.VAULT_OWNED)
            insertMeta(threadId = 20L, address = "+15550000002", providerId = 3L, state = MessageStorageState.VAULT_OWNED)
            insertMeta(threadId = 30L, address = "+15550000003", providerId = 4L, state = MessageStorageState.TRASH_OWNED)
            insertMeta(threadId = 40L, address = "+15550000004", providerId = 5L, state = MessageStorageState.PROVIDER_BACKED)

            assertEquals(setOf(10L, 20L), vaultDao.getDistinctVaultOwnedThreadIds().toSet())
            assertEquals(2, vaultDao.getDistinctVaultOwnedThreadIds().size)
        }

    @Test
    fun observeVaultTrashInventoryMetrics_separatesVaultOriginatedTrashAndMmsCounts() =
        runTest {
            insertMeta(
                threadId = 10L,
                address = "+15550000010",
                providerId = 1L,
                state = MessageStorageState.TRASH_OWNED,
                protocol = MessageProtocol.SMS,
                originBeforeTrash = MessageStorageState.VAULT_OWNED,
            )
            insertMeta(
                threadId = 10L,
                address = "+15550000010",
                providerId = 2L,
                state = MessageStorageState.TRASH_OWNED,
                protocol = MessageProtocol.MMS,
                originBeforeTrash = MessageStorageState.VAULT_OWNED,
            )

            val vaultOnlyMetrics = vaultDao.observeVaultTrashInventoryMetrics().first()
            assertEquals(2, vaultOnlyMetrics.recycleBinMessageCount)
            assertEquals(1, vaultOnlyMetrics.recycleBinMmsCount)
            assertEquals(2, vaultOnlyMetrics.vaultOriginatedTrashCount)
            assertEquals(1, vaultOnlyMetrics.vaultOriginatedTrashMmsCount)

            insertMeta(
                threadId = 20L,
                address = "+15550000020",
                providerId = 3L,
                state = MessageStorageState.TRASH_OWNED,
                protocol = MessageProtocol.SMS,
                originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
            )
            insertMeta(
                threadId = 21L,
                address = "+15550000021",
                providerId = 4L,
                state = MessageStorageState.TRASH_OWNED,
                protocol = MessageProtocol.MMS,
                originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
            )

            val mixedMetrics = vaultDao.observeVaultTrashInventoryMetrics().first()
            assertEquals(4, mixedMetrics.recycleBinMessageCount)
            assertEquals(2, mixedMetrics.recycleBinMmsCount)
            assertEquals(2, mixedMetrics.vaultOriginatedTrashCount)
            assertEquals(1, mixedMetrics.vaultOriginatedTrashMmsCount)
        }

    @Suppress("LongParameterList")
    private suspend fun insertMeta(
        threadId: Long,
        address: String,
        providerId: Long?,
        state: MessageStorageState,
        timestampMillis: Long = 1_750_000_000_000L,
        protocol: MessageProtocol = MessageProtocol.SMS,
        originBeforeTrash: MessageStorageState? = null,
    ): Long =
        vaultDao.insertMessageMeta(
            MessageMetaEntity(
                threadId = threadId,
                address = address,
                protocol = protocol,
                providerMessageId = providerId,
                storageState = state,
                originBeforeTrash = originBeforeTrash,
                timestampMillis = timestampMillis,
                isRead = true,
                displayTitle = address,
                previewSummary = "Preview",
                createdAtMillis = timestampMillis,
                updatedAtMillis = timestampMillis,
            ),
        )
}
