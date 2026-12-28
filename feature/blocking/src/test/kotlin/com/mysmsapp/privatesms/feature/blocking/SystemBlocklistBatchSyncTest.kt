package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumberEntry
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistBatchWriteResult
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistReadResult
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistUnavailableReason
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistWriteResult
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
@Config(sdk = [34])
class SystemBlocklistBatchSyncTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var systemProvider: CountingSystemBlockedNumbersProvider
    private lateinit var repository: BlockingRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        systemProvider = CountingSystemBlockedNumbersProvider()
        repository =
            BlockingRepository(
                blockRuleDao = database.blockRuleDao(),
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                appMetadataDao = database.appMetadataDao(),
                database = database,
                systemBlockedNumbersProvider = systemProvider,
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun reconcileSystemBlockedNumbers_reusesSnapshotAndPushesMissingLocalRulesInSingleBatchCall() =
        runTest {
            val existingSystemEntry =
                SystemBlockedNumberEntry(
                    originalNumber = "+15559000001",
                    e164Number = "+15559000001",
                )
            systemProvider.entries.add(existingSystemEntry)
            val localRules =
                (1..50).map { i ->
                    val number = "+1555900${i.toString().padStart(4, '0')}"
                    BlockRuleEntity(
                        ruleId = "reconcile-rule-$i",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = number,
                        normalizedPattern = number,
                        createdAtEpochMillis = 1_000L + i,
                        updatedAtEpochMillis = 1_000L + i,
                        isEnabled = true,
                    )
                }
            database.blockRuleDao().upsertRules(localRules)

            val result = repository.reconcileSystemBlockedNumbers(nowEpochMillis = 4_000L)
            assertTrue(result is SystemBlocklistReconcileResult.Success)
            val success = result as SystemBlocklistReconcileResult.Success
            assertEquals(49, success.pushedCount)
            assertEquals(0, success.pushFailedCount)
            assertEquals(1, systemProvider.queryBlockedNumbersCalls)
            assertEquals(1, systemProvider.batchBlockCalls)
            assertEquals(listOf(existingSystemEntry), systemProvider.lastBlockSnapshotPassed)
        }

    @Test
    fun applyBlocklistImport_replaceModeMirrorsAddedAndRemovedSendersViaBatchProviderCalls() =
        runTest {
            repository.setSystemBlocklistSyncEnabled(true)
            val initialRules =
                (1..20).map { i ->
                    val number = "+1555810${i.toString().padStart(4, '0')}"
                    BlockRuleEntity(
                        ruleId = "initial-$i",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = number,
                        normalizedPattern = number,
                        createdAtEpochMillis = 1_000L + i,
                        updatedAtEpochMillis = 1_000L + i,
                        isEnabled = true,
                    )
                }
            database.blockRuleDao().upsertRules(initialRules)

            val replacementCandidates =
                (1..25).map { i ->
                    val number = "+1555820${i.toString().padStart(4, '0')}"
                    ImportedBlockRuleCandidate(
                        kind = BlockingRuleKind.SENDER,
                        displayPattern = number,
                        normalizedPattern = number,
                        isEnabled = true,
                    )
                }
            val parsed =
                ParsedBlocklistImport(
                    format = BlocklistImportFormat.JSON,
                    rules = replacementCandidates,
                    trustedSenders = emptyList(),
                    inFileDuplicateCount = 0,
                    skippedInvalidCount = 0,
                )

            repository.applyBlocklistImport(parsed, BlocklistImportMode.REPLACE, nowEpochMillis = 3_000L)

            assertEquals(1, systemProvider.batchBlockCalls)
            assertEquals(1, systemProvider.batchUnblockCalls)
            assertEquals(25, systemProvider.blockedNumbers.size)
            assertEquals(20, systemProvider.unblockedNumbers.size)
        }

    private class CountingSystemBlockedNumbersProvider : SystemBlockedNumbersProvider {
        var queryBlockedNumbersCalls: Int = 0
        var batchBlockCalls: Int = 0
        var batchUnblockCalls: Int = 0
        var lastBlockSnapshotPassed: List<SystemBlockedNumberEntry>? = null
        val entries: MutableList<SystemBlockedNumberEntry> = mutableListOf()
        val blockedNumbers: MutableList<String> = mutableListOf()
        val unblockedNumbers: MutableList<String> = mutableListOf()

        override fun isAvailable(): Boolean = true

        override fun unavailableReason(): SystemBlocklistUnavailableReason? = null

        override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult {
            queryBlockedNumbersCalls++
            return SystemBlocklistReadResult.Success(entries.toList())
        }

        override suspend fun blockNumber(number: String): SystemBlocklistWriteResult {
            blockedNumbers.add(number)
            return SystemBlocklistWriteResult.Applied
        }

        override suspend fun unblockNumber(number: String): SystemBlocklistWriteResult {
            unblockedNumbers.add(number)
            return SystemBlocklistWriteResult.Applied
        }

        override suspend fun blockNumbers(
            numbers: List<String>,
            existingSnapshot: List<SystemBlockedNumberEntry>?,
        ): SystemBlocklistBatchWriteResult {
            batchBlockCalls++
            lastBlockSnapshotPassed = existingSnapshot
            return super.blockNumbers(numbers, existingSnapshot)
        }

        override suspend fun unblockNumbers(numbers: List<String>): SystemBlocklistBatchWriteResult {
            batchUnblockCalls++
            return super.unblockNumbers(numbers)
        }
    }
}
