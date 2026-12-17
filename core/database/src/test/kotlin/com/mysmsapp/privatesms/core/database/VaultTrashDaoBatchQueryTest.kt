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
