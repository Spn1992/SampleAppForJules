package com.mysmsapp.privatesms.feature.blocking

import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveV18BlockingL10nAndMetadataDedupTest {
    private class ReemittingMetadataDao : AppMetadataDao {
        private val snapshots = MutableSharedFlow<Map<String, AppMetadataEntity>>(replay = 1)
        private val current = LinkedHashMap<String, AppMetadataEntity>()

        init {
            snapshots.tryEmit(emptyMap())
        }

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = snapshots.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = current[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            current[entity.metadataKey] = entity
            snapshots.emit(LinkedHashMap(current))
        }

        override suspend fun deleteByKey(key: String) {
            current.remove(key)
            snapshots.emit(LinkedHashMap(current))
        }
    }

    private class EmptyBlockRuleDao : BlockRuleDao {
        private val rules = MutableStateFlow<List<BlockRuleEntity>>(emptyList())

        override fun observeAllRules(): Flow<List<BlockRuleEntity>> = rules

        override suspend fun getAllRules(): List<BlockRuleEntity> = rules.value

        override suspend fun getRulesByType(ruleType: String): List<BlockRuleEntity> = emptyList()

        override suspend fun getRuleById(ruleId: String): BlockRuleEntity? = getAllRules().firstOrNull { it.ruleId == ruleId }

        override suspend fun updateRuleEnabled(
            ruleId: String,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int = 0

        override suspend fun updateRulePattern(
            ruleId: String,
            ruleType: String,
            pattern: String,
            normalizedPattern: String,
            updatedAtEpochMillis: Long,
        ): Int = 0

        override suspend fun upsertRule(entity: BlockRuleEntity) = Unit

        override suspend fun deleteRuleById(ruleId: String) = Unit

        override suspend fun getRulesByIdsChunk(ruleIds: List<String>): List<BlockRuleEntity> = emptyList()

        override suspend fun updateRulesEnabledChunk(
            ruleIds: List<String>,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int = 0

        override suspend fun deleteRulesByIdsChunk(ruleIds: List<String>): Int = 0

        override suspend fun deleteByTypeAndPattern(
            ruleType: String,
            normalizedPattern: String,
        ) = Unit
    }

    private fun dummyPassbookDao(): PassbookDao =
        Proxy.newProxyInstance(
            PassbookDao::class.java.classLoader,
            arrayOf(PassbookDao::class.java),
        ) { _, _, _ -> emptyList<Any>() } as PassbookDao

    private fun dummyOverrideDao(): SingleMessageOverrideDao =
        Proxy.newProxyInstance(
            SingleMessageOverrideDao::class.java.classLoader,
            arrayOf(SingleMessageOverrideDao::class.java),
        ) { _, _, _ -> null } as SingleMessageOverrideDao

    @Test
    fun `BlockingRepository observeUnknownSenderQuarantineMode suppresses unrelated metadata writes`() =
        runTest {
            val metadataDao = ReemittingMetadataDao()
            val ruleDao = EmptyBlockRuleDao()
            val repository =
                BlockingRepository(
                    blockRuleDao = ruleDao,
                    passbookDao = dummyPassbookDao(),
                    singleMessageOverrideDao = dummyOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(ruleDao),
                    appMetadataDao = metadataDao,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = UnconfinedTestDispatcher(testScheduler)),
                )

            val emissions = mutableListOf<UnknownSenderQuarantineMode>()
            val job =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    repository.observeUnknownSenderQuarantineMode().collect { emissions += it }
                }

            assertEquals(listOf(UnknownSenderQuarantineMode.OFF), emissions)

            // Unrelated metadata writes must not trigger redundant emissions.
            metadataDao.upsertValue("unrelated_a", "1", 1_000L)
            metadataDao.upsertValue("unrelated_b", "2", 2_000L)
            assertEquals(listOf(UnknownSenderQuarantineMode.OFF), emissions)

            // Updating to ALL emits once; subsequent unrelated writes are ignored.
            repository.setUnknownSenderQuarantineMode(mode = UnknownSenderQuarantineMode.ALL, nowEpochMillis = 3_000L)
            metadataDao.upsertValue("unrelated_c", "3", 4_000L)
            assertEquals(listOf(UnknownSenderQuarantineMode.OFF, UnknownSenderQuarantineMode.ALL), emissions)

            job.cancel()
        }

    @Test
    fun `TrustedSenderAllowlistStore observeTrustedSenders suppresses unrelated metadata writes`() =
        runTest {
            val metadataDao = ReemittingMetadataDao()
            val store = TrustedSenderAllowlistStore(appMetadataDao = metadataDao)

            val emissions = mutableListOf<List<String>>()
            val job =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    store.observeTrustedSenders().collect { emissions += it }
                }

            assertEquals(listOf(emptyList<String>()), emissions)

            metadataDao.upsertValue("unrelated_key", "value", 1_000L)
            assertEquals(listOf(emptyList<String>()), emissions)

            store.addTrustedSender("+919876543210", nowEpochMillis = 2_000L)
            metadataDao.upsertValue("unrelated_key_2", "value2", 3_000L)
            assertEquals(listOf(emptyList(), listOf("+919876543210")), emissions)

            job.cancel()
        }

    @Test
    fun `blocking plural resources format singular and plural quantities accurately`() {
        val resources = ApplicationProvider.getApplicationContext<android.content.Context>().resources

        assertEquals("1 hit", resources.getQuantityString(R.plurals.blocking_rule_hits_format, 1, 1))
        assertEquals("5 hits", resources.getQuantityString(R.plurals.blocking_rule_hits_format, 5, 5))
        assertEquals(
            "Matches 1 recent message",
            resources.getQuantityString(R.plurals.blocking_preview_match_count_format, 1, 1),
        )
        assertEquals(
            "Matches 3 recent messages",
            resources.getQuantityString(R.plurals.blocking_preview_match_count_format, 3, 3),
        )
        assertEquals(
            "+1 more matching message",
            resources.getQuantityString(R.plurals.blocking_preview_more_count_format, 1, 1),
        )
        assertEquals(
            "+4 more matching messages",
            resources.getQuantityString(R.plurals.blocking_preview_more_count_format, 4, 4),
        )
    }
}
