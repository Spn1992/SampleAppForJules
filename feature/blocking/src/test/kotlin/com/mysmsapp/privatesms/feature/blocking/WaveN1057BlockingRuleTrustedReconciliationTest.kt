package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1057BlockingRuleTrustedReconciliationTest {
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

    @Test
    fun addRule_senderRuleRemovesMatchingTrustedSenderAndEnablesQuarantine() =
        runBlocking {
            val now = 1_760_000_000_000L
            val repository = createRepository()
            seedSms("sms:1", "+91 98201 44110", "Promo alert", now)
            seedSms("sms:2", "AD-HDFCBK", "Bank promo", now + 100L)

            repository.addTrustedSender("+919820144110", nowEpochMillis = now)
            repository.addTrustedSender("HDFCBK", nowEpochMillis = now)
            repository.addTrustedSender("+919999988888", nowEpochMillis = now)

            val phoneRule = repository.addRule(BlockingRuleKind.SENDER, "+91 98201-44110", nowEpochMillis = now + 1_000L)
            assertTrue(phoneRule.isEnabled)
            val headerRule = repository.addRule(BlockingRuleKind.SENDER, "AD-HDFCBK", nowEpochMillis = now + 2_000L)
            assertTrue(headerRule.isEnabled)

            assertEquals(listOf("+919999988888"), repository.getTrustedSenders())
            val quarantined = repository.observeQuarantinedMessages().first()
            assertEquals(setOf("sms:1", "sms:2"), quarantined.map { it.smsId }.toSet())
        }

    @Test
    fun setRuleEnabled_andUpdateRule_removeMatchingTrustedSenderForEnabledSenderRules() =
        runBlocking {
            val now = 1_760_000_000_000L
            val repository = createRepository()
            val createdRule = repository.addRule(BlockingRuleKind.SENDER, "+919820144110", nowEpochMillis = now)
            val ruleId = createdRule.ruleId

            repository.setRuleEnabled(ruleId, enabled = false)
            repository.addTrustedSender("+919820144110", nowEpochMillis = now + 1_000L)
            assertEquals(listOf("+919820144110"), repository.getTrustedSenders())

            repository.setRuleEnabled(ruleId, enabled = true)
            assertTrue(repository.getTrustedSenders().isEmpty())

            repository.addTrustedSender("+919811122233", nowEpochMillis = now + 2_000L)
            val updatedRule = repository.updateRule(ruleId, BlockingRuleKind.SENDER, "+91 98111-22233")
            assertTrue(updatedRule.isEnabled)
            assertTrue(repository.getTrustedSenders().isEmpty())
        }

    @Test
    fun keywordPrefixRegexAndDisabledSenderRuleEditsPreserveTrustedSenders() =
        runBlocking {
            val now = 1_760_000_000_000L
            val repository = createRepository()
            repository.addTrustedSender("+919820144110", nowEpochMillis = now)
            repository.addTrustedSender("HDFCBK", nowEpochMillis = now)

            assertTrue(repository.addRule(BlockingRuleKind.KEYWORD, "HDFCBK", nowEpochMillis = now + 100L).isEnabled)
            assertTrue(repository.addRule(BlockingRuleKind.PREFIX, "HDFC", nowEpochMillis = now + 200L).isEnabled)
            assertTrue(repository.addRule(BlockingRuleKind.REGEX, "HDFCBK.*", nowEpochMillis = now + 300L).isEnabled)

            val senderRule = repository.addRule(BlockingRuleKind.SENDER, "+919000000001", nowEpochMillis = now + 400L)
            repository.setRuleEnabled(senderRule.ruleId, enabled = false)
            val updatedDisabled = repository.updateRule(senderRule.ruleId, BlockingRuleKind.SENDER, "+919820144110")
            assertEquals(BlockingRuleKind.SENDER, updatedDisabled.kind)

            assertEquals(setOf("+919820144110", "HDFCBK"), repository.getTrustedSenders().toSet())
        }

    private fun createRepository(): BlockingRepository {
        val blockRuleDao = database.blockRuleDao()
        val trustedSenderDao = database.trustedSenderDao()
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
        timestampMs: Long,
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
}
