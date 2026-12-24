package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrustedSenderAllowlistBatchingTest {
    @Test
    fun `mergeTrustedSenders batches new rows into one upsertAll call and skips empty writes`() =
        runTest {
            val dao = CountingInMemoryTrustedSenderDao(initial = listOf(entity("t-existing", "HDFCBK", "HDFCBK")))
            val store = TrustedSenderAllowlistStore(InMemoryMetadataDao(), dao)

            val incoming =
                (1..25).map { index -> "SENDER$index" } +
                    listOf("HDFCBK", "SENDER1", "   ")
            val added = store.mergeTrustedSenders(incoming, nowEpochMillis = 1_000L)

            assertEquals(25, added)
            assertEquals(1, dao.upsertAllCalls)
            assertEquals(0, dao.upsertCalls)
            assertEquals(26, dao.currentRows().size)

            val addedOnDuplicate = store.mergeTrustedSenders(listOf("HDFCBK", "SENDER1"), nowEpochMillis = 2_000L)
            assertEquals(0, addedOnDuplicate)
            assertEquals(1, dao.upsertAllCalls)

            val addedOnEmpty = store.mergeTrustedSenders(emptyList(), nowEpochMillis = 3_000L)
            assertEquals(0, addedOnEmpty)
            assertEquals(1, dao.upsertAllCalls)
        }

    @Test
    fun `replaceTrustedSenders uses single replaceAll call and empty list clears rows without upsertAll`() =
        runTest {
            val initial = (1..15).map { index -> entity("old-$index", "OLD$index", "OLD$index") }
            val dao = CountingInMemoryTrustedSenderDao(initial = initial)
            val store = TrustedSenderAllowlistStore(InMemoryMetadataDao(), dao)

            val replacements = (1..20).map { index -> "NEW$index" } + listOf("NEW1", " ")
            val replacedCount = store.replaceTrustedSenders(replacements, nowEpochMillis = 5_000L)

            assertEquals(20, replacedCount)
            assertEquals(1, dao.replaceAllCalls)
            assertEquals(1, dao.deleteAllCalls)
            assertEquals(1, dao.upsertAllCalls)
            assertEquals(0, dao.deleteByIdCalls)
            assertEquals(0, dao.upsertCalls)
            assertEquals(0, dao.getAllCalls)
            assertEquals(20, dao.currentRows().size)

            val clearedCount = store.replaceTrustedSenders(emptyList(), nowEpochMillis = 6_000L)

            assertEquals(0, clearedCount)
            assertEquals(2, dao.replaceAllCalls)
            assertEquals(2, dao.deleteAllCalls)
            assertEquals(1, dao.upsertAllCalls)
            assertTrue(dao.currentRows().isEmpty())
        }

    @Test
    fun `removeTrustedSender batches matching deletes via deleteByIds and skips delete when not found`() =
        runTest {
            val initial =
                listOf(
                    entity("id-1", "+91 98765-43210", "+919876543210"),
                    entity("id-2", "9876543210", "9876543210"),
                    entity("id-3", "HDFCBK", "HDFCBK"),
                )
            val dao = CountingInMemoryTrustedSenderDao(initial = initial)
            val store = TrustedSenderAllowlistStore(InMemoryMetadataDao(), dao)

            val removed = store.removeTrustedSender("9876543210")

            assertEquals(TrustedSenderMutationResult.Success, removed)
            assertEquals(1, dao.deleteByIdsChunkCalls)
            assertEquals(listOf(2), dao.deleteChunkSizes)
            assertEquals(0, dao.deleteByIdCalls)
            assertEquals(listOf("HDFCBK"), dao.currentRows().map { it.displayAddress })

            val missing = store.removeTrustedSender("UNKNOWN")

            assertEquals(TrustedSenderMutationResult.NotFound, missing)
            assertEquals(1, dao.deleteByIdsChunkCalls)
            assertEquals(0, dao.deleteByIdCalls)
        }

    @Test
    fun `migrateLegacyMetadataIfNeeded loads existing once deduplicates in memory and calls upsertAll once`() =
        runTest {
            val metadataDao = InMemoryMetadataDao()
            metadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = TrustedSenderAllowlistStore.KEY_TRUSTED_SENDERS,
                    metadataValue =
                        TrustedSenderAllowlistStore.encodeList(
                            listOf(
                                "HDFCBK",
                                "+91 98765-43210",
                                "+919876543210",
                                "ICICIB",
                                "icicib",
                                "   ",
                            ),
                        ),
                    createdAtEpochMillis = 100L,
                    updatedAtEpochMillis = 200L,
                ),
            )
            val dao = CountingInMemoryTrustedSenderDao(initial = listOf(entity("existing-1", "HDFCBK", "HDFCBK")))
            val store = TrustedSenderAllowlistStore(metadataDao, dao)

            val senders = store.getTrustedSenders()

            assertEquals(listOf("+91 98765-43210", "HDFCBK", "ICICIB"), senders)
            assertNull(metadataDao.getByKey(TrustedSenderAllowlistStore.KEY_TRUSTED_SENDERS))
            assertEquals(0, dao.existsCalls)
            assertEquals(0, dao.upsertCalls)
            assertEquals(1, dao.upsertAllCalls)
            // 1 getAll during migration + 1 getAll in getTrustedSenders()
            assertEquals(2, dao.getAllCalls)
        }

    @Test
    fun `migrateLegacyMetadataIfNeeded skips DAO reads and writes when legacy payload is empty`() =
        runTest {
            val metadataDao = InMemoryMetadataDao()
            metadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = TrustedSenderAllowlistStore.KEY_TRUSTED_SENDERS,
                    metadataValue = TrustedSenderAllowlistStore.encodeList(emptyList()),
                    createdAtEpochMillis = 100L,
                    updatedAtEpochMillis = 200L,
                ),
            )
            val dao = CountingInMemoryTrustedSenderDao()
            val store = TrustedSenderAllowlistStore(metadataDao, dao)

            val senders = store.getTrustedSenders()

            assertTrue(senders.isEmpty())
            assertNull(metadataDao.getByKey(TrustedSenderAllowlistStore.KEY_TRUSTED_SENDERS))
            assertEquals(0, dao.upsertAllCalls)
            // Only the getAll from getTrustedSenders(), none from migration.
            assertEquals(1, dao.getAllCalls)
        }

    @Test
    fun `deleteByIds chunks deletions above 500 ids and skips empty input`() =
        runTest {
            val initial = (1..1_050).map { index -> entity("id-$index", "SENDER$index", "SENDER$index") }
            val dao = CountingInMemoryTrustedSenderDao(initial = initial)

            assertEquals(0, dao.deleteByIds(emptyList()))
            assertEquals(0, dao.deleteByIdsChunkCalls)

            val idsWithDuplicates = initial.map { it.trustedId } + listOf("id-1", "id-2", "id-3")
            val deleted = dao.deleteByIds(idsWithDuplicates)

            assertEquals(1_050, deleted)
            assertEquals(3, dao.deleteByIdsChunkCalls)
            assertEquals(listOf(500, 500, 50), dao.deleteChunkSizes)
            assertTrue(dao.currentRows().isEmpty())
        }

    private fun entity(
        id: String,
        display: String,
        normalized: String,
    ): TrustedSenderEntity =
        TrustedSenderEntity(
            trustedId = id,
            displayAddress = display,
            normalizedAddress = normalized,
            createdAtEpochMillis = 100L,
            updatedAtEpochMillis = 100L,
        )

    private class InMemoryMetadataDao : AppMetadataDao {
        private val state = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = state.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = state.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            state.value = state.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            state.value = state.value - key
        }
    }

    private class CountingInMemoryTrustedSenderDao(
        initial: List<TrustedSenderEntity> = emptyList(),
    ) : TrustedSenderDao {
        private val state = MutableStateFlow(initial)
        var getAllCalls = 0
        var upsertCalls = 0
        var upsertAllCalls = 0
        var deleteByIdCalls = 0
        var deleteByIdsChunkCalls = 0
        var deleteAllCalls = 0
        var replaceAllCalls = 0
        var existsCalls = 0
        val deleteChunkSizes = mutableListOf<Int>()

        fun currentRows(): List<TrustedSenderEntity> = state.value

        override fun observeAll(): Flow<List<TrustedSenderEntity>> = state

        override suspend fun getAll(): List<TrustedSenderEntity> {
            getAllCalls++
            return state.value
        }

        override suspend fun upsert(entity: TrustedSenderEntity) {
            upsertCalls++
            applyUpsert(listOf(entity))
        }

        override suspend fun upsertAll(entities: List<TrustedSenderEntity>) {
            upsertAllCalls++
            applyUpsert(entities)
        }

        override suspend fun deleteById(trustedId: String): Int {
            deleteByIdCalls++
            val before = state.value.size
            state.value = state.value.filterNot { it.trustedId == trustedId }
            return before - state.value.size
        }

        override suspend fun deleteByIdsChunk(trustedIds: List<String>): Int {
            deleteByIdsChunkCalls++
            deleteChunkSizes.add(trustedIds.size)
            val ids = trustedIds.toSet()
            val before = state.value.size
            state.value = state.value.filterNot { it.trustedId in ids }
            return before - state.value.size
        }

        override suspend fun deleteAll(): Int {
            deleteAllCalls++
            val before = state.value.size
            state.value = emptyList()
            return before
        }

        override suspend fun replaceAll(entities: List<TrustedSenderEntity>) {
            replaceAllCalls++
            super.replaceAll(entities)
        }

        override suspend fun existsByNormalizedAddress(normalizedAddress: String): Boolean {
            existsCalls++
            return state.value.any { it.normalizedAddress == normalizedAddress }
        }

        private fun applyUpsert(entities: List<TrustedSenderEntity>) {
            val updated = state.value.toMutableList()
            for (entity in entities) {
                val conflicting =
                    updated.any {
                        it.normalizedAddress == entity.normalizedAddress && it.trustedId != entity.trustedId
                    }
                check(!conflicting) {
                    "UNIQUE constraint failed: trusted_senders.normalized_address (${entity.normalizedAddress})"
                }
                updated.removeAll { it.trustedId == entity.trustedId }
                updated.add(entity)
            }
            state.value = updated
        }
    }
}
