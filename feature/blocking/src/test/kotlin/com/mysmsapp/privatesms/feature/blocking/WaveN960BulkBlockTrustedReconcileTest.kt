package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistSyncCoordinator
import com.mysmsapp.privatesms.core.telephony.UnavailableSystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN960BulkBlockTrustedReconcileTest {
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun createRepository(trustedSenderDao: TrustedSenderDao = database.trustedSenderDao()): BlockingRepository {
        val blockRuleDao = database.blockRuleDao()
        return BlockingRepository(
            blockRuleDao = blockRuleDao,
            passbookDao = database.passbookDao(),
            singleMessageOverrideDao = database.singleMessageOverrideDao(),
            blockRuleMatcher = BlockRuleMatcher(blockRuleDao, trustedSenderDao),
            appMetadataDao = database.appMetadataDao(),
            vaultTrashDao = database.vaultTrashDao(),
            vaultTrashStateMachine = mockk<VaultTrashStateMachine>(relaxed = true),
            contactsResolver = EmptyContactsResolver,
            trustedSenderDao = trustedSenderDao,
            database = database,
            activeSimProvider = EmptyActiveSimProvider,
            systemBlockedNumbersProvider = UnavailableSystemBlockedNumbersProvider,
            systemBlocklistSyncCoordinator =
                SystemBlocklistSyncCoordinator(
                    systemBlockedNumbersProvider = UnavailableSystemBlockedNumbersProvider,
                    appMetadataDao = database.appMetadataDao(),
                    blockRuleDao = blockRuleDao,
                ),
        )
    }

    private suspend fun seedSms(
        smsId: String,
        sender: String,
        body: String,
        timestampMs: Long = 1_750_000_000_000L,
    ) {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = sender,
                    previewBody = body,
                    timestampEpochMillis = timestampMs,
                    simSlot = 0,
                    category = SmsCategory.PROMOTIONS.name,
                    createdAt = timestampMs,
                    updatedAt = timestampMs,
                ),
            ),
        )
    }

    @Test
    fun blockQuarantinedSenders_removesMatchingTrustedSendersActivatesQuarantineAndRestoresOnRollback() =
        runBlocking {
            val now = 1_750_000_000_000L
            val repository = createRepository()
            seedSms(smsId = "sms:1", sender = "+91 98201 44110", body = "Offer 1", timestampMs = now)
            seedSms(smsId = "sms:2", sender = "AD-HDFCBK", body = "Promo alert", timestampMs = now + 100L)

            assertEquals(
                TrustedSenderMutationResult.Success,
                repository.addTrustedSender("+919820144110", nowEpochMillis = now),
            )
            assertEquals(
                TrustedSenderMutationResult.Success,
                repository.addTrustedSender("HDFCBK", nowEpochMillis = now),
            )
            assertEquals(
                TrustedSenderMutationResult.Success,
                repository.addTrustedSender("+919999988888", nowEpochMillis = now),
            )

            val blockResult =
                repository.blockQuarantinedSenders(
                    senderAddresses = listOf("+91 98201-44110", "AD-HDFCBK"),
                    nowEpochMillis = now + 1_000L,
                )

            assertEquals(2, blockResult.blockedCount)
            assertEquals(0, blockResult.reEnabledCount)
            assertEquals(2, blockResult.removedTrustedCount)
            assertEquals(setOf("+919820144110", "HDFCBK"), blockResult.removedTrustedSenders.toSet())
            assertTrue(blockResult.canUndo)

            // Unrelated trusted sender remains intact; blocked senders were removed from Trusted Senders.
            assertEquals(listOf("+919999988888"), repository.getTrustedSenders())

            // Quarantined messages now surface both senders without deleting SMS rows.
            val quarantined = repository.observeQuarantinedMessages().first()
            assertEquals(setOf("sms:1", "sms:2"), quarantined.map { it.smsId }.toSet())
            val storedSmsIds =
                database
                    .passbookDao()
                    .observeRecentQuarantineCandidates(50)
                    .first()
                    .map { it.smsId }
                    .toSet()
            assertTrue("sms:1" in storedSmsIds)
            assertTrue("sms:2" in storedSmsIds)

            // Undo restores removed trusted senders and deletes created block rules.
            val rollback =
                repository.rollbackBlockedSenders(
                    createdRuleIds = blockResult.createdRuleIds,
                    reEnabledRuleIds = blockResult.reEnabledRuleIds,
                    removedTrustedSenders = blockResult.removedTrustedSenders,
                    nowEpochMillis = now + 2_000L,
                )
            assertEquals(2, rollback.deletedRuleCount)
            assertEquals(0, rollback.disabledRuleCount)
            assertEquals(2, rollback.restoredTrustedSenderCount)
            assertTrue(rollback.hasAnyReverted)

            assertEquals(
                setOf("+919820144110", "HDFCBK", "+919999988888"),
                repository.getTrustedSenders().toSet(),
            )
            assertTrue(repository.observeQuarantinedMessages().first().isEmpty())
            blockResult.createdRuleIds.forEach { ruleId ->
                assertNull(database.blockRuleDao().getRuleById(ruleId))
            }
        }

    @Test
    fun blockQuarantinedSenders_alreadyBlockedButTrustedSender_removesTrustedAndAllowsUndo() =
        runBlocking {
            val now = 1_750_000_000_000L
            val repository = createRepository()
            database.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "existing-enabled-rule",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = "+919820144110",
                    normalizedPattern = BlockRuleMatcher.normalizePattern(BlockRuleType.SENDER, "+919820144110"),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    isEnabled = true,
                ),
            )
            repository.addTrustedSender("+919820144110", nowEpochMillis = now)

            val result = repository.blockQuarantinedSenders(listOf("+919820144110"), nowEpochMillis = now + 1_000L)
            assertEquals(0, result.newlyActiveCount)
            assertEquals(1, result.alreadyBlockedCount)
            assertEquals(listOf("+919820144110"), result.removedTrustedSenders)
            assertTrue(result.canUndo)
            assertTrue(repository.getTrustedSenders().isEmpty())

            val rollback =
                repository.rollbackBlockedSenders(
                    createdRuleIds = result.createdRuleIds,
                    reEnabledRuleIds = result.reEnabledRuleIds,
                    removedTrustedSenders = result.removedTrustedSenders,
                    nowEpochMillis = now + 2_000L,
                )
            assertEquals(0, rollback.revertedCount)
            assertEquals(1, rollback.restoredTrustedSenderCount)
            assertTrue(rollback.hasAnyReverted)
            assertEquals(listOf("+919820144110"), repository.getTrustedSenders())
            assertTrue(database.blockRuleDao().getRuleById("existing-enabled-rule")!!.isEnabled)
        }

    @Test
    fun blockQuarantinedSenders_rollsBackBlockRuleUpsertAtomicallyWhenTrustedRemovalFails() =
        runBlocking {
            val now = 1_750_000_000_000L
            val realTrustedDao = database.trustedSenderDao()
            val failingTrustedDao =
                object : TrustedSenderDao by realTrustedDao {
                    override suspend fun deleteByIds(trustedIds: List<String>): Int =
                        throw IllegalStateException("Simulated trusted sender delete failure")
                }
            val setupRepo = createRepository(realTrustedDao)
            setupRepo.addTrustedSender("+919820144110", nowEpochMillis = now)

            val repository = createRepository(failingTrustedDao)
            var thrown: Throwable? = null
            try {
                repository.blockQuarantinedSenders(listOf("+919820144110"), nowEpochMillis = now + 1_000L)
            } catch (error: IllegalStateException) {
                thrown = error
            }

            assertNotNull(thrown)
            assertTrue(database.blockRuleDao().getAllRules().isEmpty())
            assertEquals(listOf("+919820144110"), setupRepo.getTrustedSenders())
            assertFalse(database.blockRuleDao().getAllRules().any { it.isEnabled })
        }
}
