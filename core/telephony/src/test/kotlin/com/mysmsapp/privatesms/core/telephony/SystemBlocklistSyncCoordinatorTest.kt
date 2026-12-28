package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemBlocklistSyncCoordinatorTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var provider: FakeSystemBlockedNumbersProvider
    private lateinit var coordinator: SystemBlocklistSyncCoordinator

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        provider = FakeSystemBlockedNumbersProvider()
        coordinator =
            SystemBlocklistSyncCoordinator(
                systemBlockedNumbersProvider = provider,
                appMetadataDao = db.appMetadataDao(),
                blockRuleDao = db.blockRuleDao(),
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun isNumericSyncableSender_acceptsPhoneNumbersAndRejectsNonNumericPatterns() {
        assertTrue(SystemBlocklistSyncCoordinator.isNumericSyncableSender("+91 98765-43210"))
        assertTrue(SystemBlocklistSyncCoordinator.isNumericSyncableSender("(555) 123-4567"))
        assertFalse(SystemBlocklistSyncCoordinator.isNumericSyncableSender("VM-HDFCBK-S"))
        assertFalse(SystemBlocklistSyncCoordinator.isNumericSyncableSender("+1800*"))
        assertFalse(SystemBlocklistSyncCoordinator.isNumericSyncableSender("promo\\d+"))
        assertFalse(SystemBlocklistSyncCoordinator.isNumericSyncableSender("   "))
    }

    @Test
    fun mirrorBlockAndUnblock_respectSyncPreferenceAndSkipNonNumeric() =
        runTest {
            assertFalse(coordinator.isSyncEnabled())
            coordinator.mirrorBlockIfEnabled("+919876543210")
            coordinator.mirrorUnblockIfEnabled("+919876543210")
            assertTrue(provider.blockedNumbers.isEmpty())
            assertTrue(provider.unblockedNumbers.isEmpty())

            coordinator.setSyncEnabled(true)
            assertTrue(coordinator.isSyncEnabled())

            coordinator.mirrorBlockIfEnabled("VM-SPAMCO-P")
            coordinator.mirrorUnblockIfEnabled("VM-SPAMCO-P")
            assertTrue(provider.blockedNumbers.isEmpty())
            assertTrue(provider.unblockedNumbers.isEmpty())

            val blockOutcome = coordinator.mirrorBlockIfEnabled("+919876543210")
            assertTrue(blockOutcome.attemptedAnyWrite)
            assertNull(blockOutcome.firstFailureReason)
            assertEquals(listOf("+919876543210"), provider.blockedNumbers)

            val unblockOutcome = coordinator.mirrorUnblockIfEnabled("+919876543210")
            assertTrue(unblockOutcome.attemptedAnyWrite)
            assertNull(unblockOutcome.firstFailureReason)
            assertEquals(listOf("+919876543210"), provider.unblockedNumbers)
        }

    @Test
    fun mirrorUnblockIfEnabled_skipsWhenAnotherEnabledLocalNumericSenderRuleCoversSameDedupKey() =
        runTest {
            coordinator.setSyncEnabled(true)
            db.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "enabled-covering",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = "9876543210",
                    normalizedPattern = "9876543210",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                    isEnabled = true,
                ),
            )

            val skipped = coordinator.mirrorUnblockIfEnabled("+91 98765-43210")
            assertFalse(skipped.attemptedAnyWrite)
            assertTrue(provider.unblockedNumbers.isEmpty())

            // Disabling the covering rule allows Android unblock to proceed
            db.blockRuleDao().updateRuleEnabled("enabled-covering", isEnabled = false, updatedAtEpochMillis = 2_000L)
            val applied = coordinator.mirrorUnblockIfEnabled("+91 98765-43210")
            assertTrue(applied.attemptedAnyWrite)
            assertEquals(listOf("+91 98765-43210"), provider.unblockedNumbers)
        }

    @Test
    fun mirrorChangesIfEnabled_reportsFirstFailureAcrossPartialBatch() =
        runTest {
            coordinator.setSyncEnabled(true)
            provider.blockResults["+15550001111"] =
                SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)

            val outcome =
                coordinator.mirrorChangesIfEnabled(
                    numbersToBlock = listOf("+15550001111", "+15550002222"),
                )
            assertTrue(outcome.attemptedAnyWrite)
            assertEquals(SystemBlocklistUnavailableReason.PROVIDER_ERROR, outcome.firstFailureReason)
            assertEquals(listOf("+15550002222"), provider.blockedNumbers)
        }

    @Test
    fun mirrorChangesIfEnabled_routesBatchesThroughSingleBatchProviderCalls() =
        runTest {
            coordinator.setSyncEnabled(true)
            val fiftyBlocks = (1..50).map { i -> "+1555700${i.toString().padStart(4, '0')}" }
            val fiftyUnblocks = (1..50).map { i -> "+1555800${i.toString().padStart(4, '0')}" }

            val outcome =
                coordinator.mirrorChangesIfEnabled(
                    numbersToBlock = fiftyBlocks,
                    numbersToUnblock = fiftyUnblocks,
                )

            assertTrue(outcome.attemptedAnyWrite)
            assertNull(outcome.firstFailureReason)
            assertEquals(1, provider.batchBlockCalls)
            assertEquals(1, provider.batchUnblockCalls)
            assertEquals(50, provider.blockedNumbers.size)
            assertEquals(50, provider.unblockedNumbers.size)
        }

    private class FakeSystemBlockedNumbersProvider : SystemBlockedNumbersProvider {
        val blockedNumbers = mutableListOf<String>()
        val unblockedNumbers = mutableListOf<String>()
        val blockResults = mutableMapOf<String, SystemBlocklistWriteResult>()
        var batchBlockCalls = 0
        var batchUnblockCalls = 0

        override fun isAvailable(): Boolean = true

        override fun unavailableReason(): SystemBlocklistUnavailableReason? = null

        override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult = SystemBlocklistReadResult.Success(emptyList())

        override suspend fun blockNumber(number: String): SystemBlocklistWriteResult {
            blockResults[number]?.let { return it }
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
            return super.blockNumbers(numbers, existingSnapshot)
        }

        override suspend fun unblockNumbers(numbers: List<String>): SystemBlocklistBatchWriteResult {
            batchUnblockCalls++
            return super.unblockNumbers(numbers)
        }
    }
}
