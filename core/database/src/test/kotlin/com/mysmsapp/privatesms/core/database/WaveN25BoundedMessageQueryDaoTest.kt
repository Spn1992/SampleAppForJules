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
    @Suppress("LongMethod")
    fun `searchProviderBackedFtsForThreadPage finds older thread match despite cross-thread saturation and isolates vault and trash`() =
        runTest {
            val baseTime = 1_765_500_000_000L

            suspend fun seed(
                threadId: Long,
                address: String,
                providerId: Long,
                timestampMillis: Long,
                body: String,
                storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
            ) {
                val id =
                    db.vaultTrashDao().insertMessageMeta(
                        MessageMetaEntity(
                            threadId = threadId,
                            address = address,
                            protocol = MessageProtocol.SMS,
                            providerMessageId = providerId,
                            storageState = storageState,
                            timestampMillis = timestampMillis,
                            isRead = true,
                            displayTitle = address,
                            previewSummary = body,
                            createdAtMillis = baseTime,
                            updatedAtMillis = baseTime,
                        ),
                    )
                db.vaultTrashDao().upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = id,
                        senderAddress = address,
                        displayTitle = address,
                        searchableBody = body,
                    ),
                )
            }

            // Seed older match in target thread 77
            seed(
                threadId = 77L,
                address = "+15550007777",
                providerId = 10L,
                timestampMillis = baseTime - 50_000L,
                body = "Quarterly invoice receipt archived",
            )
            // Seed vaulted and trashed matches in same thread 77 (must be excluded)
            seed(
                threadId = 77L,
                address = "+15550007777",
                providerId = 11L,
                timestampMillis = baseTime + 50_000L,
                body = "Quarterly invoice secret vault",
                storageState = MessageStorageState.VAULT_OWNED,
            )
            seed(
                threadId = 77L,
                address = "+15550007777",
                providerId = 12L,
                timestampMillis = baseTime + 60_000L,
                body = "Quarterly invoice trashed",
                storageState = MessageStorageState.TRASH_OWNED,
            )
            // Seed 2,100 newer matches in other threads to saturate any global FTS limit
            for (i in 1..2_100) {
                seed(
                    threadId = 900L + (i % 10),
                    address = "+15559990000",
                    providerId = 1_000L + i,
                    timestampMillis = baseTime + i * 1_000L,
                    body = "Quarterly invoice noise #$i",
                )
            }

            val dao = db.boundedMessageQueryDao()
            val threadMatches =
                dao.searchProviderBackedFtsForThreadPage(
                    ftsQuery = "invoice*",
                    threadId = 77L,
                    limit = 50,
                )
            assertEquals(listOf(10L), threadMatches.map { it.providerMessageId })
            assertTrue(threadMatches.all { it.storageState == MessageStorageState.PROVIDER_BACKED })

            // Verify normalized address fallback when threadId <= 0
            seed(
                threadId = 88L,
                address = "+1 (555) 123-4567",
                providerId = 20L,
                timestampMillis = baseTime - 10_000L,
                body = "Quarterly invoice fallback address",
            )
            val fallbackMatches =
                dao.searchProviderBackedFtsForThreadPage(
                    ftsQuery = "invoice*",
                    threadId = 0L,
                    rawAddress = "+15551234567",
                    normalizedAddress = "+15551234567",
                    limit = 50,
                )
            assertEquals(listOf(20L), fallbackMatches.map { it.providerMessageId })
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
            dao.updateProviderBackedMmsMetaAndFts(
                messageMetaId = mmsWithAttachmentId,
                attachmentCount = 0,
                mmsPhotoCount = 0,
                previewSummary = "Updated caption invoice",
                senderAddress = "+15551112222",
                displayTitle = "Alice",
                searchableBody = "Updated caption invoice",
                updatedAtMillis = now + 5_000L,
            )
            assertTrue(dao.queryProviderBackedFilteredPage(attachmentsOnly = true, limit = 50).isEmpty())
            val updatedRow =
                dao.getProviderBackedByProtocolAndProviderIds(MessageProtocol.MMS, listOf(101L)).single()
            assertEquals(0, updatedRow.attachmentCount)
            assertEquals(0, updatedRow.mmsPhotoCount)
            assertEquals("Updated caption invoice", updatedRow.previewSummary)

            // Prune deleted empty parent MMS row (102)
            dao.deleteProviderBackedMmsMetaAndFts(mmsWithoutAttachmentId)
            val remainingFts = dao.searchProviderBackedFtsForThreadPage(ftsQuery = "invoice*", threadId = 42L, limit = 50)
            assertEquals(listOf(101L), remainingFts.map { it.providerMessageId })
        }
}
