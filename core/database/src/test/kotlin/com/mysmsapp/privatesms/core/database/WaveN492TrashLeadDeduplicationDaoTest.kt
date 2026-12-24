package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WaveN492TrashLeadDeduplicationDaoTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao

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
        dao = db.vaultTrashDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun observeLatestTrashLead_deduplicatesUnrelatedWritesAndEmitsOnLeadChange() =
        runTest {
            insertTrashRow(threadId = 10L, title = "Initial Trash", trashedAtMillis = 1_760_000_002_000L)

            val rawCandidateEmissions = mutableListOf<List<TrashLeadCandidateProjection>>()
            val leadEmissions = mutableListOf<TrashLeadItemProjection?>()
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val rawJob = backgroundScope.launch(dispatcher) { dao.observeLatestTrashLeadCandidates().toList(rawCandidateEmissions) }
            val leadJob = backgroundScope.launch(dispatcher) { dao.observeLatestTrashLead().toList(leadEmissions) }

            assertEquals(1, leadEmissions.size)
            assertEquals("Initial Trash", leadEmissions.last()?.displayTitle)

            insertAndUpdateProviderBackedRows(count = 5)

            assertTrue(
                "Expected raw Room query to re-emit on unrelated message_meta writes",
                rawCandidateEmissions.size > 1,
            )
            assertEquals(
                "Expected observeLatestTrashLead to emit zero extra values on unrelated writes",
                1,
                leadEmissions.size,
            )

            insertTrashRow(threadId = 11L, title = "Newer Trash Lead", trashedAtMillis = 1_760_000_004_000L)

            assertEquals(2, leadEmissions.size)
            assertEquals("Newer Trash Lead", leadEmissions.last()?.displayTitle)
            rawJob.cancel()
            leadJob.cancel()
        }

    @Test
    fun observeLatestNonVaultTrashLead_deduplicatesUnrelatedAndVaultOriginWrites() =
        runTest {
            insertTrashRow(
                threadId = 20L,
                title = "Standard Trash",
                trashedAtMillis = 1_760_000_011_000L,
                originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
            )

            val rawCandidateEmissions = mutableListOf<List<TrashLeadCandidateProjection>>()
            val leadEmissions = mutableListOf<TrashLeadItemProjection?>()
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val rawJob =
                backgroundScope.launch(dispatcher) {
                    dao.observeLatestNonVaultTrashLeadCandidates().toList(rawCandidateEmissions)
                }
            val leadJob =
                backgroundScope.launch(dispatcher) {
                    dao.observeLatestNonVaultTrashLead().toList(leadEmissions)
                }

            assertEquals(1, leadEmissions.size)
            assertEquals("Standard Trash", leadEmissions.last()?.displayTitle)

            insertAndUpdateProviderBackedRows(count = 4)
            insertTrashRow(
                threadId = 21L,
                title = "Vault Origin Trash",
                trashedAtMillis = 1_760_000_013_000L,
                originBeforeTrash = MessageStorageState.VAULT_OWNED,
            )

            assertTrue(
                "Expected raw Room query to re-emit on unrelated/vault-origin writes",
                rawCandidateEmissions.size > 1,
            )
            assertEquals(
                "Expected observeLatestNonVaultTrashLead to suppress duplicate emissions",
                1,
                leadEmissions.size,
            )

            insertTrashRow(
                threadId = 22L,
                title = "Newer Standard Trash",
                trashedAtMillis = 1_760_000_015_000L,
                originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
            )

            assertEquals(2, leadEmissions.size)
            assertEquals("Newer Standard Trash", leadEmissions.last()?.displayTitle)
            rawJob.cancel()
            leadJob.cancel()
        }

    private suspend fun insertTrashRow(
        threadId: Long,
        title: String,
        trashedAtMillis: Long,
        originBeforeTrash: MessageStorageState? = null,
    ) {
        dao.insertMessageMeta(
            sampleMeta(
                threadId = threadId,
                address = "+1555000$threadId",
                displayTitle = title,
                storageState = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = originBeforeTrash,
                timestampMillis = trashedAtMillis - 1_000L,
                trashedAtMillis = trashedAtMillis,
            ),
        )
    }

    private suspend fun insertAndUpdateProviderBackedRows(count: Int) {
        for (idx in 1..count) {
            val ts = 1_760_000_100_000L + idx * 1_000L
            val id =
                dao.insertMessageMeta(
                    sampleMeta(
                        threadId = 100L + idx,
                        address = "+15550009$idx",
                        displayTitle = "Inbox Sender $idx",
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        providerMessageId = 500L + idx,
                        timestampMillis = ts,
                    ),
                )
            val inserted = dao.getMessageMetaById(id)!!
            dao.updateMessageMeta(inserted.copy(isRead = true, updatedAtMillis = ts + 500L))
        }
    }

    @Suppress("LongParameterList")
    private fun sampleMeta(
        threadId: Long,
        address: String,
        displayTitle: String,
        storageState: MessageStorageState,
        timestampMillis: Long,
        providerMessageId: Long? = null,
        originBeforeTrash: MessageStorageState? = null,
        trashedAtMillis: Long? = null,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = threadId,
            address = address,
            protocol = MessageProtocol.SMS,
            providerMessageId = providerMessageId,
            storageState = storageState,
            originBeforeTrash = originBeforeTrash,
            timestampMillis = timestampMillis,
            isRead = false,
            displayTitle = displayTitle,
            previewSummary = "Preview for $displayTitle",
            trashedAtMillis = trashedAtMillis,
            createdAtMillis = timestampMillis,
            updatedAtMillis = timestampMillis,
        )
}
