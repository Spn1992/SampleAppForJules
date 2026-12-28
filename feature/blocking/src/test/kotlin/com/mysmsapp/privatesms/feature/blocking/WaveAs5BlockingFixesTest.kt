package com.mysmsapp.privatesms.feature.blocking

import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class WaveAs5BlockingFixesTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        testDispatcher.scheduler.advanceUntilIdle()
        Dispatchers.resetMain()
    }

    @Test
    fun `trustedSenderAllowlistStore migrates legacy metadata JSON into TrustedSenderDao and supports CRUD`() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryAppMetadataDao()
            val trustedDao = InMemoryTrustedSenderDao()
            metadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = TrustedSenderAllowlistStore.KEY_TRUSTED_SENDERS,
                    metadataValue = TrustedSenderAllowlistStore.encodeList(listOf("+91 98765-43210", "HDFCBK")),
                    createdAtEpochMillis = 100L,
                    updatedAtEpochMillis = 200L,
                ),
            )

            val store = TrustedSenderAllowlistStore(metadataDao, trustedDao)
            val observed = store.observeTrustedSenders().first()

            assertEquals(listOf("+91 98765-43210", "HDFCBK"), observed)
            assertNull(metadataDao.getByKey(TrustedSenderAllowlistStore.KEY_TRUSTED_SENDERS))
            assertEquals(2, trustedDao.getAll().size)

            assertEquals(TrustedSenderMutationResult.Duplicate, store.addTrustedSender("9876543210"))
            assertEquals(TrustedSenderMutationResult.Success, store.addTrustedSender("ICICIB"))
            assertEquals(listOf("+91 98765-43210", "HDFCBK", "ICICIB"), store.getTrustedSenders())

            assertEquals(TrustedSenderMutationResult.Success, store.removeTrustedSender("9876543210"))
            assertEquals(listOf("HDFCBK", "ICICIB"), store.getTrustedSenders())
        }

    @Test
    fun `saveDraftRule rejects single-character keyword and accepts two-character keyword`() =
        runTest(testDispatcher) {
            val ruleDao = InMemoryBlockRuleDao()
            val repository =
                BlockingRepository(
                    blockRuleDao = ruleDao,
                    passbookDao = null,
                    singleMessageOverrideDao = null,
                    blockRuleMatcher = BlockRuleMatcher(ruleDao),
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                )
            val viewModel =
                BlockingViewModel(
                    repository = repository,
                    report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
                    ioDispatcher = testDispatcher,
                )
            try {
                advanceUntilIdle()

                viewModel.openAddRuleOverlay(initialType = BlockRuleType.KEYWORD, initialPattern = "a")
                viewModel.saveDraftRule()
                advanceUntilIdle()

                val errorOverlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule
                assertEquals("Keyword must be at least 2 characters.", errorOverlay.draftError)
                assertTrue(ruleDao.getAllRules().isEmpty())

                viewModel.onDraftPatternChanged("loan")
                viewModel.saveDraftRule()
                advanceUntilIdle()

                assertEquals(BlockingOverlayState.None, viewModel.uiState.value.activeOverlay)
                assertEquals(1, ruleDao.getAllRules().size)
                assertEquals("loan", ruleDao.getAllRules().first().normalizedPattern)
            } finally {
                viewModel.viewModelScope.cancel()
                advanceUntilIdle()
            }
        }

    private class InMemoryAppMetadataDao : AppMetadataDao {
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

    private class InMemoryTrustedSenderDao : TrustedSenderDao {
        private val state = MutableStateFlow<List<TrustedSenderEntity>>(emptyList())

        override fun observeAll(): Flow<List<TrustedSenderEntity>> = state

        override suspend fun getAll(): List<TrustedSenderEntity> = state.value

        override suspend fun upsert(entity: TrustedSenderEntity) {
            state.value = state.value.filterNot { it.trustedId == entity.trustedId } + entity
        }

        override suspend fun upsertAll(entities: List<TrustedSenderEntity>) {
            entities.forEach { upsert(it) }
        }

        override suspend fun deleteById(trustedId: String): Int {
            val before = state.value.size
            state.value = state.value.filterNot { it.trustedId == trustedId }
            return before - state.value.size
        }

        override suspend fun deleteByIdsChunk(trustedIds: List<String>): Int {
            val ids = trustedIds.toSet()
            val before = state.value.size
            state.value = state.value.filterNot { it.trustedId in ids }
            return before - state.value.size
        }

        override suspend fun deleteAll(): Int {
            val before = state.value.size
            state.value = emptyList()
            return before
        }

        override suspend fun existsByNormalizedAddress(normalizedAddress: String): Boolean =
            state.value.any { it.normalizedAddress == normalizedAddress }
    }

    private class InMemoryBlockRuleDao : BlockRuleDao {
        private val state = MutableStateFlow<List<BlockRuleEntity>>(emptyList())

        override fun observeAllRules(): Flow<List<BlockRuleEntity>> = state

        override suspend fun getAllRules(): List<BlockRuleEntity> = state.value

        override suspend fun getRulesByType(ruleType: String): List<BlockRuleEntity> = state.value.filter { it.ruleType == ruleType }

        override suspend fun getRuleById(ruleId: String): BlockRuleEntity? = state.value.firstOrNull { it.ruleId == ruleId }

        override suspend fun updateRuleEnabled(
            ruleId: String,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            var updated = 0
            state.value =
                state.value.map { rule ->
                    if (rule.ruleId == ruleId) {
                        updated += 1
                        rule.copy(isEnabled = isEnabled, updatedAtEpochMillis = updatedAtEpochMillis)
                    } else {
                        rule
                    }
                }
            return updated
        }

        override suspend fun updateRulePattern(
            ruleId: String,
            ruleType: String,
            pattern: String,
            normalizedPattern: String,
            updatedAtEpochMillis: Long,
        ): Int {
            var updated = 0
            state.value =
                state.value.map { rule ->
                    if (rule.ruleId == ruleId) {
                        updated += 1
                        rule.copy(
                            ruleType = ruleType,
                            pattern = pattern,
                            normalizedPattern = normalizedPattern,
                            updatedAtEpochMillis = updatedAtEpochMillis,
                        )
                    } else {
                        rule
                    }
                }
            return updated
        }

        override suspend fun upsertRule(entity: BlockRuleEntity) {
            state.value = state.value.filterNot { it.ruleId == entity.ruleId } + entity
        }

        override suspend fun deleteRuleById(ruleId: String) {
            state.value = state.value.filterNot { it.ruleId == ruleId }
        }

        override suspend fun getRulesByIdsChunk(ruleIds: List<String>): List<BlockRuleEntity> {
            val ids = ruleIds.toSet()
            return state.value.filter { it.ruleId in ids }
        }

        override suspend fun updateRulesEnabledChunk(
            ruleIds: List<String>,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            val ids = ruleIds.toSet()
            var updated = 0
            state.value =
                state.value.map { existing ->
                    if (existing.ruleId in ids) {
                        updated += 1
                        existing.copy(isEnabled = isEnabled, updatedAtEpochMillis = updatedAtEpochMillis)
                    } else {
                        existing
                    }
                }
            return updated
        }

        override suspend fun deleteRulesByIdsChunk(ruleIds: List<String>): Int {
            val ids = ruleIds.toSet()
            val before = state.value.size
            state.value = state.value.filterNot { it.ruleId in ids }
            return before - state.value.size
        }

        override suspend fun deleteByTypeAndPattern(
            ruleType: String,
            normalizedPattern: String,
        ) {
            state.value = state.value.filterNot { it.ruleType == ruleType && it.normalizedPattern == normalizedPattern }
        }
    }
}
