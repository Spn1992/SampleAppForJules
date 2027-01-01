package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumberEntry
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistReadResult
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistUnavailableReason
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistWriteResult
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1369SingleRuleDeleteUndoTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var systemProvider: N1369RecordingSystemProvider
    private lateinit var repository: BlockingRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        systemProvider = N1369RecordingSystemProvider()
        repository =
            BlockingRepository(
                blockRuleDao = database.blockRuleDao(),
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                appMetadataDao = database.appMetadataDao(),
                trustedSenderDao = database.trustedSenderDao(),
                database = database,
                systemBlockedNumbersProvider = systemProvider,
            )
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        database.close()
    }

    @Test
    fun removeRule_populatesUndoBannerAndRestoresEnabledRuleWithSystemBlocklistSyncMirror() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            database.blockRuleDao().upsertRules(
                listOf(
                    BlockRuleEntity(
                        ruleId = "sender-1",
                        ruleType = BlockingRuleKind.SENDER.storageType,
                        pattern = "+18005550199",
                        normalizedPattern = "+18005550199",
                        createdAtEpochMillis = 1_760_000_000_000L,
                        updatedAtEpochMillis = 1_760_000_000_000L,
                        isEnabled = true,
                    ),
                ),
            )
            repository.setSystemBlocklistSyncEnabled(true)
            val viewModel = createViewModel(dispatcher)
            try {
                advanceUntilIdle()
                systemProvider.blockedNumbers.clear()
                systemProvider.unblockedNumbers.clear()

                viewModel.removeRule("sender-1")
                advanceUntilIdle()

                val afterDelete = viewModel.uiState.value
                assertEquals(BlockingTextResource.Plain(R.string.blocking_status_rule_removed), afterDelete.statusBannerRes)
                assertNotNull(afterDelete.activeBulkDeleteRulesUndo)
                assertEquals(listOf("sender-1"), afterDelete.activeBulkDeleteRulesUndo?.deletedRules?.map { it.ruleId })
                assertEquals(listOf("+18005550199"), systemProvider.unblockedNumbers)
                assertNull(database.blockRuleDao().getRuleById("sender-1"))

                viewModel.undoLastBulkDeleteRules()
                advanceUntilIdle()

                val restored = database.blockRuleDao().getRuleById("sender-1")
                assertNotNull(restored)
                assertTrue(restored!!.isEnabled)
                assertEquals(listOf("+18005550199"), systemProvider.blockedNumbers)
                assertNull(viewModel.uiState.value.activeBulkDeleteRulesUndo)
            } finally {
                viewModel.viewModelScope.cancel()
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun removeRule_restoresPausedRulePreservingDisabledStateWithoutSystemSyncBlock() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            database.blockRuleDao().upsertRules(
                listOf(
                    BlockRuleEntity(
                        ruleId = "paused-1",
                        ruleType = BlockingRuleKind.SENDER.storageType,
                        pattern = "+18005550122",
                        normalizedPattern = "+18005550122",
                        createdAtEpochMillis = 1_760_000_000_100L,
                        updatedAtEpochMillis = 1_760_000_000_100L,
                        isEnabled = false,
                    ),
                ),
            )
            repository.setSystemBlocklistSyncEnabled(true)
            val viewModel = createViewModel(dispatcher)
            try {
                advanceUntilIdle()
                systemProvider.blockedNumbers.clear()
                systemProvider.unblockedNumbers.clear()

                viewModel.removeRule("paused-1")
                advanceUntilIdle()
                assertNotNull(viewModel.uiState.value.activeBulkDeleteRulesUndo)
                assertTrue(systemProvider.unblockedNumbers.isEmpty())

                viewModel.undoLastBulkDeleteRules()
                advanceUntilIdle()

                val restored = database.blockRuleDao().getRuleById("paused-1")
                assertNotNull(restored)
                assertFalse(restored!!.isEnabled)
                assertTrue(systemProvider.blockedNumbers.isEmpty())
            } finally {
                viewModel.viewModelScope.cancel()
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Dispatchers.resetMain()
            }
        }

    private fun createViewModel(dispatcher: kotlinx.coroutines.CoroutineDispatcher): BlockingViewModel =
        BlockingViewModel(
            repository = repository,
            report1909Dispatcher = mockk(relaxed = true),
            ioDispatcher = dispatcher,
            computeDispatcher = dispatcher,
            nowMillisProvider = { 1_760_000_500_000L },
        )
}

private class N1369RecordingSystemProvider : SystemBlockedNumbersProvider {
    val blockedNumbers = mutableListOf<String>()
    val unblockedNumbers = mutableListOf<String>()

    override fun isAvailable(): Boolean = true

    override fun unavailableReason(): SystemBlocklistUnavailableReason? = null

    override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult =
        SystemBlocklistReadResult.Success(emptyList<SystemBlockedNumberEntry>())

    override suspend fun blockNumber(number: String): SystemBlocklistWriteResult {
        blockedNumbers += number
        return SystemBlocklistWriteResult.Applied
    }

    override suspend fun unblockNumber(number: String): SystemBlocklistWriteResult {
        unblockedNumbers += number
        return SystemBlocklistWriteResult.Applied
    }
}
