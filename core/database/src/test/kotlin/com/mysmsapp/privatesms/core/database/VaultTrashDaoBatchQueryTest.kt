package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VaultTrashDaoBatchQueryTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        dao = db.vaultTrashDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun batchArchivedSmsLookup_handlesEmptyAndChunksOver500Ids() =
        runTest {
            assertTrue(dao.getArchivedSmsByIds(emptyList()).isEmpty())

            val smsIds = (1..520).map { i -> seedArchivedSms(i) }
            val loadedSms = dao.getArchivedSmsByIds(smsIds)
            assertEquals(520, loadedSms.size)
            assertEquals(smsIds.toSet(), loadedSms.map { it.messageMetaId }.toSet())
        }

    @Test
    fun batchArchivedMmsLookups_handleEmptyAndChunkOver500Ids() =
        runTest {
            assertTrue(dao.getArchivedMmsPdusByIds(emptyList()).isEmpty())
            assertTrue(dao.getArchivedMmsAddrsByIds(emptyList()).isEmpty())
            assertTrue(dao.getArchivedMmsPartsByIds(emptyList()).isEmpty())

            val mmsIds = (1..520).map { i -> seedArchivedMms(i) }
            val loadedPdus = dao.getArchivedMmsPdusByIds(mmsIds)
            val loadedAddrs = dao.getArchivedMmsAddrsByIds(mmsIds).groupBy { it.messageMetaId }
            val loadedParts = dao.getArchivedMmsPartsByIds(mmsIds).groupBy { it.messageMetaId }

            assertEquals(520, loadedPdus.size)
            assertEquals(520, loadedAddrs.size)
            assertEquals(520, loadedParts.size)
            val sampleMmsId = mmsIds.last()
            assertEquals(listOf(0, 1), loadedAddrs[sampleMmsId]!!.map { it.seqOrder })
            assertEquals(listOf(0, 1), loadedParts[sampleMmsId]!!.map { it.seqOrder })
        }

    @Test
    @Suppress("LongMethod")
    fun chunkedMetaTombstoneAttachmentAndAtomicDelete_handleEmptyAndOver500Ids() =
        runTest {
            assertTrue(dao.getMessageMetasByIds(emptyList()).isEmpty())
            assertTrue(dao.getTombstonesByMessageMetaIds(emptyList()).isEmpty())
            assertTrue(dao.getEncryptedAttachmentPathsForMessages(emptyList()).isEmpty())
            dao.deleteMessageMetasAndFtsByIds(emptyList())

            val ids =
                (1..520).map { i ->
                    val metaId = if (i % 2 == 0) seedArchivedSms(i) else seedArchivedMms(i)
                    dao.upsertSuppressionTombstone(
                        SuppressionTombstoneEntity(
                            messageMetaId = metaId,
                            protocol = if (i % 2 == 0) MessageProtocol.SMS else MessageProtocol.MMS,
                            suppressedProviderId = i.toLong(),
                            suppressedProviderUri = "content://sms/$i",
                            envelopeFingerprint = "fp-$i",
                            ownershipState = if (i % 2 == 0) MessageStorageState.VAULT_OWNED else MessageStorageState.TRASH_OWNED,
                            createdAtMillis = 1_750_000_000_000L + i,
                        ),
                    )
                    dao.upsertFtsEntry(
                        MessageSearchFtsEntity(
                            rowId = metaId,
                            senderAddress = "+91980000$i",
                            displayTitle = "Sender $i",
                            searchableBody = "Body $i",
                        ),
                    )
                    if (i % 2 != 0) {
                        dao.insertArchivedMmsParts(
                            listOf(
                                buildTestPartEntity(metaId, seqOrder = 2, text = "part $i")
                                    .copy(encryptedFileRelativePath = "enc/blob_$i.bin"),
                            ),
                        )
                    }
                    metaId
                }

            assertEquals(520, dao.getMessageMetasByIds(ids).size)
            assertEquals(520, dao.getTombstonesByMessageMetaIds(ids).size)
            assertEquals(260, dao.getEncryptedAttachmentPathsForMessages(ids).size)

            // Verify keyset pagination across VAULT_OWNED + TRASH_OWNED returns all rows in strictly increasing ID order
            val collected = mutableListOf<Long>()
            var cursor = 0L
            while (true) {
                val page = dao.getHiddenMessageMetasPage(afterMessageMetaId = cursor, limit = 150)
                if (page.isEmpty()) break
                collected += page.map { it.messageMetaId }
                cursor = page.last().messageMetaId
            }
            assertEquals(ids.sorted(), collected)

            // Atomic deletion removes both message_meta and message_fts rows across >500 IDs
            dao.deleteMessageMetasAndFtsByIds(ids)
            assertTrue(dao.getMessageMetasByIds(ids).isEmpty())
            assertTrue(dao.getFtsSearchableBodiesByIds(ids).isEmpty())
        }

    @Test
    fun hiddenMessageSummaryCounts_returnsSingleAggregateRowForVaultAndTrash() =
        runTest {
            val emptyCounts = dao.getHiddenMessageSummaryCounts()
            assertEquals(HiddenMessageSummaryCounts(0, 0, 0), emptyCounts)

            seedArchivedSms(1) // VAULT_OWNED
            seedArchivedSms(2) // VAULT_OWNED
            seedArchivedMms(3) // TRASH_OWNED
            dao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = 999L,
                    address = "+919811111111",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 999L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = 1_750_000_000_000L,
                    isRead = true,
                    displayTitle = "Visible",
                    previewSummary = "Visible",
                    createdAtMillis = 1_750_000_000_000L,
                    updatedAtMillis = 1_750_000_000_000L,
                ),
            )

            val expected =
                HiddenMessageSummaryCounts(
                    vaultCount = 2,
                    trashCount = 1,
                    vaultOriginatedTrashCount = 0,
                )
            assertEquals(expected, dao.getHiddenMessageSummaryCounts())
            assertEquals(3, expected.totalHiddenCount)
        }

    @Test
    fun getNonVaultTrashedMessageMetasPage_paginatesOnlyNonVaultTrashRows() =
        runTest {
            val providerId =
                insertSimpleMeta(
                    threadId = 100L,
                    protocol = MessageProtocol.SMS,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    providerMessageId = 100L,
                )
            val vaultId =
                insertSimpleMeta(
                    threadId = 200L,
                    protocol = MessageProtocol.SMS,
                    storageState = MessageStorageState.VAULT_OWNED,
                )
            val vaultTrashId =
                insertSimpleMeta(
                    threadId = 300L,
                    protocol = MessageProtocol.SMS,
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = MessageStorageState.VAULT_OWNED,
                )
            val nullOriginTrashId =
                insertSimpleMeta(
                    threadId = 400L,
                    protocol = MessageProtocol.SMS,
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = null,
                )
            val providerTrashId =
                insertSimpleMeta(
                    threadId = 500L,
                    protocol = MessageProtocol.MMS,
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                )

            val collected = mutableListOf<Long>()
            var cursor = 0L
            while (true) {
                val page = dao.getNonVaultTrashedMessageMetasPage(afterMessageMetaId = cursor, limit = 1)
                if (page.isEmpty()) break
                collected += page.map { it.messageMetaId }
                cursor = page.last().messageMetaId
            }

            assertEquals(listOf(nullOriginTrashId, providerTrashId), collected)
            assertTrue(providerId !in collected)
            assertTrue(vaultId !in collected)
            assertTrue(vaultTrashId !in collected)
        }

    private suspend fun insertSimpleMeta(
        threadId: Long,
        protocol: MessageProtocol,
        storageState: MessageStorageState,
        originBeforeTrash: MessageStorageState? = null,
        providerMessageId: Long? = null,
    ): Long =
        dao.insertMessageMeta(
            MessageMetaEntity(
                threadId = threadId,
                address = "+919800000$threadId",
                protocol = protocol,
                providerMessageId = providerMessageId,
                storageState = storageState,
                originBeforeTrash = originBeforeTrash,
                timestampMillis = 1_750_000_000_000L + threadId,
                isRead = true,
                displayTitle = "Thread $threadId",
                previewSummary = "Thread $threadId",
                createdAtMillis = 1_750_000_000_000L + threadId,
                updatedAtMillis = 1_750_000_000_000L + threadId,
            ),
        )

    @Test
    fun findExistingProviderMessageIds_handlesEmptyProtocolIsolationMixedMatchesAndOver500Ids() =
        runTest {
            assertTrue(dao.findExistingProviderMessageIds(MessageProtocol.SMS, emptyList()).isEmpty())
            assertTrue(dao.findExistingProviderMessageIds(MessageProtocol.MMS, emptyList()).isEmpty())

            // Seed >500 SMS rows (1..520) and overlapping + distinct MMS rows (1..10, 901..905)
            val smsProviderIds =
                (1L..520L).map { pid ->
                    dao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = pid,
                            address = "+919800000001",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = pid,
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = 1_750_000_000_000L + pid,
                            isRead = true,
                            displayTitle = "SMS $pid",
                            previewSummary = "SMS body $pid",
                            createdAtMillis = 1_750_000_000_000L + pid,
                            updatedAtMillis = 1_750_000_000_000L + pid,
                        ),
                    )
                    pid
                }
            val mmsProviderIds = (1L..10L).toList() + (901L..905L).toList()
            for (pid in mmsProviderIds) {
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 20_000L + pid,
                        address = "+919800000002",
                        protocol = MessageProtocol.MMS,
                        providerMessageId = pid,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 1_750_100_000_000L + pid,
                        isRead = true,
                        displayTitle = "MMS $pid",
                        previewSummary = "MMS body $pid",
                        createdAtMillis = 1_750_100_000_000L + pid,
                        updatedAtMillis = 1_750_100_000_000L + pid,
                    ),
                )
            }
            // Seed a hidden row with null providerMessageId to verify it never interferes
            seedArchivedSms(999)

            // Protocol isolation: MMS-only IDs must not match SMS queries, and SMS-only IDs must not match MMS queries
            assertTrue(dao.findExistingProviderMessageIds(MessageProtocol.SMS, listOf(901L, 905L, 999L)).isEmpty())
            assertTrue(dao.findExistingProviderMessageIds(MessageProtocol.MMS, listOf(11L, 250L, 520L)).isEmpty())

            // Mixed matches with duplicate input IDs
            val mmsMatches =
                dao.findExistingProviderMessageIds(
                    protocol = MessageProtocol.MMS,
                    providerMessageIds = listOf(1L, 1L, 10L, 11L, 901L, 999L),
                )
            assertEquals(setOf(1L, 10L, 901L), mmsMatches.toSet())
            assertEquals(3, mmsMatches.size)

            // Over 500 IDs (chunked query) with missing and duplicate IDs mixed in
            val smsQueryIds = smsProviderIds + listOf(521L, 522L, 1L, 250L, 520L)
            val smsMatches = dao.findExistingProviderMessageIds(MessageProtocol.SMS, smsQueryIds)
            assertEquals(520, smsMatches.size)
            assertEquals(smsProviderIds.toSet(), smsMatches.toSet())
        }

    private suspend fun seedArchivedSms(index: Int): Long {
        val metaId =
            dao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = index.toLong(),
                    address = "+91980000$index",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = 1_750_000_000_000L + index,
                    isRead = true,
                    displayTitle = "Sender $index",
                    previewSummary = "Body $index",
                    createdAtMillis = 1_750_000_000_000L + index,
                    updatedAtMillis = 1_750_000_000_000L + index,
                ),
            )
        dao.upsertArchivedSms(
            ArchivedSmsEnvelopeEntity.fromDomain(
                messageMetaId = metaId,
                envelope =
                    SmsEnvelope(
                        originalProviderId = index.toLong(),
                        originalThreadId = index.toLong(),
                        address = "+91980000$index",
                        body = "Body $index",
                        dateMillis = 1_750_000_000_000L + index,
                        dateSentMillis = 1_750_000_000_000L + index,
                        smsType = 1,
                        read = true,
                        seen = true,
                        status = -1,
                    ),
            ),
        )
        return metaId
    }

    private suspend fun seedArchivedMms(index: Int): Long {
        val metaId =
            dao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = 10_000L + index,
                    address = "+91990000$index",
                    protocol = MessageProtocol.MMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.TRASH_OWNED,
                    timestampMillis = 1_750_100_000_000L + index,
                    isRead = true,
                    displayTitle = "MMS $index",
                    previewSummary = "MMS $index",
                    createdAtMillis = 1_750_100_000_000L + index,
                    updatedAtMillis = 1_750_100_000_000L + index,
                ),
            )
        dao.upsertArchivedMmsPdu(
            ArchivedMmsPduEntity.fromDomain(
                messageMetaId = metaId,
                header =
                    MmsPduHeader(
                        originalPduId = index.toLong(),
                        originalThreadId = 10_000L + index,
                        msgBox = 1,
                        dateSeconds = 1_750_100_000L + index,
                        dateSentSeconds = 1_750_100_000L + index,
                        read = true,
                        seen = true,
                        contentType = "application/vnd.wap.multipart.related",
                    ),
            ),
        )
        dao.insertArchivedMmsAddrs(
            listOf(
                ArchivedMmsAddrEntity(messageMetaId = metaId, seqOrder = 1, address = "+91991111$index", addrType = 151, charset = 106),
                ArchivedMmsAddrEntity(messageMetaId = metaId, seqOrder = 0, address = "+91990000$index", addrType = 137, charset = 106),
            ),
        )
        dao.insertArchivedMmsParts(
            listOf(
                buildTestPartEntity(metaId, seqOrder = 1, text = "Second part $index"),
                buildTestPartEntity(metaId, seqOrder = 0, text = "First part $index"),
            ),
        )
        return metaId
    }

    @Test
    fun getDistinctTrashedThreadAddresses_returnsDistinctPairsForTrashOwnedOnly() =
        runTest {
            insertSimpleMeta(
                threadId = 10L,
                protocol = MessageProtocol.SMS,
                storageState = MessageStorageState.PROVIDER_BACKED,
                providerMessageId = 10L,
            )
            insertSimpleMeta(
                threadId = 20L,
                protocol = MessageProtocol.SMS,
                storageState = MessageStorageState.VAULT_OWNED,
            )
            // Duplicate (thread_id, address) TRASH_OWNED rows should collapse to one entry.
            insertSimpleMeta(
                threadId = 30L,
                protocol = MessageProtocol.SMS,
                storageState = MessageStorageState.TRASH_OWNED,
            )
            insertSimpleMeta(
                threadId = 30L,
                protocol = MessageProtocol.MMS,
                storageState = MessageStorageState.TRASH_OWNED,
            )
            insertSimpleMeta(
                threadId = 40L,
                protocol = MessageProtocol.SMS,
                storageState = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = MessageStorageState.VAULT_OWNED,
            )

            val projections = dao.getDistinctTrashedThreadAddresses().toSet()

            assertEquals(
                setOf(
                    TrashedThreadAddressProjection(threadId = 30L, address = "+91980000030"),
                    TrashedThreadAddressProjection(threadId = 40L, address = "+91980000040"),
                ),
                projections,
            )
        }

    @Test
    fun findThreadIdsWithMessageState_handlesEmptyMixedStatesAndOver500ThreadIds() =
        runTest {
            assertTrue(dao.findThreadIdsWithMessageState(emptyList(), MessageStorageState.VAULT_OWNED).isEmpty())

            val vaultedThreadIds = (1L..520L).toList()
            for (tid in vaultedThreadIds) {
                insertSimpleMeta(
                    threadId = tid,
                    protocol = MessageProtocol.SMS,
                    storageState = MessageStorageState.VAULT_OWNED,
                )
            }
            val trashedThreadId = 900L
            val inboxThreadId = 901L
            insertSimpleMeta(
                threadId = trashedThreadId,
                protocol = MessageProtocol.SMS,
                storageState = MessageStorageState.TRASH_OWNED,
            )
            insertSimpleMeta(
                threadId = inboxThreadId,
                protocol = MessageProtocol.SMS,
                storageState = MessageStorageState.PROVIDER_BACKED,
                providerMessageId = 901L,
            )

            val queryIds = vaultedThreadIds + listOf(trashedThreadId, inboxThreadId, 9999L, 1L, 520L)
            val matchedVaulted = dao.findThreadIdsWithMessageState(queryIds, MessageStorageState.VAULT_OWNED)
            assertEquals(vaultedThreadIds.toSet(), matchedVaulted)

            val matchedTrashed = dao.findThreadIdsWithMessageState(queryIds, MessageStorageState.TRASH_OWNED)
            assertEquals(setOf(trashedThreadId), matchedTrashed)
        }
}

private fun buildTestPartEntity(
    metaId: Long,
    seqOrder: Int,
    text: String,
): ArchivedMmsPartEntity =
    ArchivedMmsPartEntity(
        messageMetaId = metaId,
        seqOrder = seqOrder,
        seq = seqOrder,
        contentType = "text/plain",
        name = null,
        charset = null,
        contentDisposition = null,
        fileName = null,
        contentId = null,
        contentLocation = null,
        contentTransferEncoding = null,
        textContent = text,
        originalPartId = null,
        encryptedFileRelativePath = null,
        plaintextSha256 = null,
        ciphertextSha256 = null,
        plaintextByteSize = null,
        associatedData = null,
    )
