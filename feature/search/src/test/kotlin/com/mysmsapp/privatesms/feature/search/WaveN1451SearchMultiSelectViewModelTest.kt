package com.mysmsapp.privatesms.feature.search

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1451SearchMultiSelectViewModelTest {
    @Test
    fun toggleAndSelectAll_inConversationsMode_updatesAndClearsSelection() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val db = buildInMemoryDatabase()
            try {
                seedMessages(db)
                val vm = createViewModel(db, dispatcher)
                vm.setResultGrouping(SearchResultGrouping.CONVERSATIONS)
                vm.onQueryChange("invoice")
                advanceUntilIdle()

                assertEquals(SearchResultGrouping.CONVERSATIONS, vm.uiState.value.resultGrouping)
                assertEquals(
                    setOf(10L, 20L),
                    vm.uiState.value.conversationGroups
                        .map { it.threadId }
                        .toSet(),
                )

                vm.toggleThreadSelection(10L)
                assertEquals(setOf(10L), vm.uiState.value.selectedThreadIds)
                assertTrue(vm.uiState.value.isSelectionMode)

                vm.selectAllLoadedThreads()
                assertEquals(setOf(10L, 20L), vm.uiState.value.selectedThreadIds)

                // Calling Select All again when all loaded threads are selected clears selection
                vm.selectAllLoadedThreads()
                assertTrue(
                    vm.uiState.value.selectedThreadIds
                        .isEmpty(),
                )
                assertFalse(vm.uiState.value.isSelectionMode)
            } finally {
                db.close()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun selectAll_inMessagesMode_deduplicatesThreadIdsAcrossMultipleMatchingMessages() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val db = buildInMemoryDatabase()
            try {
                seedMessages(db)
                val vm = createViewModel(db, dispatcher)
                vm.setResultGrouping(SearchResultGrouping.MESSAGES)
                vm.onQueryChange("invoice")
                advanceUntilIdle()

                assertEquals(3, vm.uiState.value.results.size)
                vm.selectAllLoadedThreads()
                assertEquals(setOf(10L, 20L), vm.uiState.value.selectedThreadIds)

                vm.toggleThreadSelection(10L)
                assertEquals(setOf(20L), vm.uiState.value.selectedThreadIds)

                vm.clearSelection()
                assertTrue(
                    vm.uiState.value.selectedThreadIds
                        .isEmpty(),
                )
            } finally {
                db.close()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun queryChangeAndFilterReset_clearActiveSelection() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val db = buildInMemoryDatabase()
            try {
                seedMessages(db)
                val vm = createViewModel(db, dispatcher)
                vm.onQueryChange("invoice")
                advanceUntilIdle()

                vm.toggleThreadSelection(10L)
                assertEquals(setOf(10L), vm.uiState.value.selectedThreadIds)

                vm.onQueryChange("invoice 2026")
                assertTrue(
                    vm.uiState.value.selectedThreadIds
                        .isEmpty(),
                )
                advanceUntilIdle()

                vm.toggleUnreadOnly()
                advanceUntilIdle()
                vm.toggleThreadSelection(20L)
                assertEquals(setOf(20L), vm.uiState.value.selectedThreadIds)

                vm.clearFilters()
                assertTrue(
                    vm.uiState.value.selectedThreadIds
                        .isEmpty(),
                )
                advanceUntilIdle()
            } finally {
                db.close()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun vaultAndTrashRecords_remainExcludedFromSearchAndBulkSelection() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val db = buildInMemoryDatabase()
            try {
                seedMessages(db)
                val vm = createViewModel(db, dispatcher)
                vm.setResultGrouping(SearchResultGrouping.MESSAGES)
                vm.onQueryChange("invoice")
                advanceUntilIdle()

                val visibleThreadIds =
                    vm.uiState.value.results
                        .map { it.threadId }
                        .toSet()
                assertEquals(setOf(10L, 20L), visibleThreadIds)
                assertFalse(30L in visibleThreadIds)
                assertFalse(40L in visibleThreadIds)

                vm.selectAllLoadedThreads()
                assertEquals(setOf(10L, 20L), vm.uiState.value.selectedThreadIds)
            } finally {
                db.close()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun resolveSelectedInboxThreads_prefersHostSummaryAndSynthesizesFallback() {
        val hostThread =
            InboxThreadSummary(
                threadKey = "thread:10",
                threadId = 10L,
                senderAddress = "+155500010",
                displayTitle = "Host Alice",
                avatarInitials = "HA",
                snippet = "Host snippet",
                isMms = false,
                timestampEpochMs = 1_760_000_000_000L,
                formattedTimestamp = "10:00 AM",
                unreadCount = 0,
                isStarred = true,
                isArchived = true,
            )
        val fallbackRecord =
            MessageMetaRecord(
                messageMetaId = 201L,
                threadId = 20L,
                address = "+155500020",
                protocol = MessageProtocol.SMS,
                providerMessageId = 201L,
                storageState = MessageStorageState.PROVIDER_BACKED,
                originBeforeTrash = null,
                timestampMillis = 1_760_000_005_000L,
                isRead = false,
                displayTitle = "Bob",
                previewSummary = "Invoice due",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
            )

        val resolved =
            resolveSelectedInboxThreads(
                selectedThreadIds = linkedSetOf(10L, 20L),
                conversationGroups = emptyList(),
                results = listOf(fallbackRecord),
                archivedMetaIds = setOf(201L),
                inboxThreadsById = mapOf(10L to hostThread),
            )

        assertEquals(2, resolved.size)
        assertEquals(hostThread, resolved[0])
        assertEquals("thread:20", resolved[1].threadKey)
        assertEquals(20L, resolved[1].threadId)
        assertTrue(resolved[1].isUnread)
        assertTrue(resolved[1].isArchived)
    }

    private fun buildInMemoryDatabase(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(
                ApplicationProvider.getApplicationContext<Context>(),
                PrivateSmsDatabase::class.java,
            ).allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()

    private fun createViewModel(
        db: PrivateSmsDatabase,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): OfflineSearchViewModel =
        OfflineSearchViewModel(
            repository =
                MessageSearchRepository(
                    dao = db.vaultTrashDao(),
                    recentSearchQueryDao = db.recentSearchQueryDao(),
                ),
            activeSimProvider = EmptyActiveSimProvider,
            ioDispatcher = dispatcher,
            debounceMillis = 0L,
            contactsResolver = EmptyContactsResolver,
            invalidationDebounceMillis = 0L,
        )

    private suspend fun seedMessages(db: PrivateSmsDatabase) {
        val dao = db.vaultTrashDao()
        val entities =
            listOf(
                metaEntity(1L, 10L, "Alice", isRead = true),
                metaEntity(2L, 10L, "Alice", isRead = true),
                metaEntity(3L, 20L, "Bob", isRead = false),
                metaEntity(4L, 30L, "Vaulted", storageState = MessageStorageState.VAULT_OWNED),
                metaEntity(5L, 40L, "Trashed", storageState = MessageStorageState.TRASH_OWNED),
            )
        entities.forEach { entity ->
            val id = dao.insertMessageMeta(entity)
            dao.upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = id,
                    senderAddress = entity.address,
                    displayTitle = entity.displayTitle,
                    searchableBody = entity.previewSummary,
                ),
            )
        }
    }

    private fun metaEntity(
        id: Long,
        threadId: Long,
        title: String,
        isRead: Boolean = true,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
    ): MessageMetaEntity {
        val ts = 1_760_000_000_000L + id * 1_000L
        return MessageMetaEntity(
            messageMetaId = id,
            threadId = threadId,
            address = "+1555000$threadId",
            protocol = MessageProtocol.SMS,
            providerMessageId = id,
            storageState = storageState,
            originBeforeTrash = null,
            timestampMillis = ts,
            isRead = isRead,
            displayTitle = title,
            previewSummary = "Invoice 2026 #$id",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            createdAtMillis = ts,
            updatedAtMillis = ts,
        )
    }
}
