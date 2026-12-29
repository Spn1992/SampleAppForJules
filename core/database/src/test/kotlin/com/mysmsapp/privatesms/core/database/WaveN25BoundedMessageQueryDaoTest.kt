package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN25BoundedMessageQueryDaoTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `attachmentsOnly excludes attachment-free MMS rows and reconciliation updates or prunes metadata and FTS`() =
        runTest {
            val now = 1_765_600_000_000L

            suspend fun seedMms(
                providerId: Long,
                body: String,
                attachmentCount: Int,
                mmsPhotoCount: Int,
            ): Long {
                val id =
                    db.vaultTrashDao().insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 42L,
                            address = "+15551112222",
                            protocol = MessageProtocol.MMS,
                            providerMessageId = providerId,
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = now + providerId * 1_000L,
                            isRead = true,
                            displayTitle = "Alice",
                            previewSummary = body,
                            attachmentCount = attachmentCount,
                            mmsPhotoCount = mmsPhotoCount,
                            createdAtMillis = now,
                            updatedAtMillis = now,
                        ),
                    )
                db.vaultTrashDao().upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = id,
                        senderAddress = "+15551112222",
                        displayTitle = "Alice",
                        searchableBody = body,
                    ),
                )
                return id
            }

            val mmsWithAttachmentId = seedMms(providerId = 101L, body = "Photo caption invoice", attachmentCount = 1, mmsPhotoCount = 1)
            val mmsWithoutAttachmentId = seedMms(providerId = 102L, body = "Text only MMS invoice", attachmentCount = 0, mmsPhotoCount = 0)

            val dao = db.boundedMessageQueryDao()

            // Before reconciliation: only mms 101 matches attachmentsOnly
            assertEquals(
                listOf(101L),
                dao.queryProviderBackedFilteredPage(attachmentsOnly = true, limit = 50).map { it.providerMessageId },
            )
            assertEquals(
                listOf(101L),
                dao.searchProviderBackedFtsPage(ftsQuery = "invoice*", attachmentsOnly = true, limit = 50).map { it.providerMessageId },
            )
            assertEquals(
                listOf(101L),
                dao.queryProviderBackedFilteredWithBodyPage(attachmentsOnly = true, limit = 50).map { it.meta.providerMessageId },
            )
            assertEquals(
                listOf(101L),
                dao
                    .searchProviderBackedFtsWithBodyPage(
                        ftsQuery = "invoice*",
                        attachmentsOnly = true,
                        limit = 50,
                    ).map { it.meta.providerMessageId },
            )

            // Reconcile mms 101 after deleting its last binary attachment (caption remains)
            dao.reconcileProviderBackedMmsBatch(
                deletedMessageMetaIds = emptyList(),
                retainedUpdates =
                    listOf(
                        ProviderBackedMmsReconciliationUpdate(
                            messageMetaId = mmsWithAttachmentId,
                            attachmentCount = 0,
                            mmsPhotoCount = 0,
                            previewSummary = "Updated caption invoice",
                            senderAddress = "+15551112222",
                            displayTitle = "Alice",
                            searchableBody = "Updated caption invoice",
                            updatedAtMillis = now + 5_000L,
                        ),
                    ),
            )
            assertTrue(dao.queryProviderBackedFilteredPage(attachmentsOnly = true, limit = 50).isEmpty())
            val updatedRow =
                dao.getProviderBackedByProtocolAndProviderIds(MessageProtocol.MMS, listOf(101L)).single()
            assertEquals(0, updatedRow.attachmentCount)
            assertEquals(0, updatedRow.mmsPhotoCount)
            assertEquals("Updated caption invoice", updatedRow.previewSummary)

            // Prune deleted empty parent MMS row (102)
            dao.reconcileProviderBackedMmsBatch(
                deletedMessageMetaIds = listOf(mmsWithoutAttachmentId),
                retainedUpdates = emptyList(),
            )
            val remainingFts = dao.searchProviderBackedFtsPage(ftsQuery = "invoice*", limit = 50)
            assertEquals(listOf(101L), remainingFts.map { it.providerMessageId })
        }
}
