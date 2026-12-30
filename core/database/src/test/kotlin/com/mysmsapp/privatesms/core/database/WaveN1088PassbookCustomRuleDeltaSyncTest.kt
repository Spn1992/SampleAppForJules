package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WaveN1088PassbookCustomRuleDeltaSyncTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultResolver: VaultMembershipResolver
    private lateinit var repository: OfflinePassbookRepository
    private lateinit var ledgerEngine: PassbookLedgerEngine
    private lateinit var coordinator: PassbookIncrementalDeltaCoordinator

    private val baseTime = 1_795_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        vaultResolver =
            VaultMembershipResolver(
                vaultTrashDao = database.vaultTrashDao(),
                appMetadataDao = database.appMetadataDao(),
            )
        repository =
            OfflinePassbookRepository(
                dao = database.passbookDao(),
                logger = PrivacySafeLogger(),
                vaultMembershipResolver = vaultResolver,
            )
        ledgerEngine = PassbookLedgerEngine()
        coordinator =
            PassbookIncrementalDeltaCoordinator(
                passbookRepository = repository,
                ledgerEngine = ledgerEngine,
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `applyAddedEligibleSms extracts custom-rule SMS while excluding phishing, OTP, TRAI-P, suppressed, and vaulted`() =
        runTest {
            installCoopRule()
            seedInitialBuiltInAccount()

            val dao = database.passbookDao()
            dao.upsertSmsMessages(
                listOf(
                    smsEntity("sms:201", "VM-COOPBK-S", "A/c 4321 deducted COOP 1250.00 at Local Kirana", baseTime + 10_000L),
                    smsEntity("sms:202", "VM-COOPBK-S", "482910 is your OTP for A/c 4321 deducted COOP 500.00", baseTime + 11_000L),
                    smsEntity("sms:203", "AD-COOPBK-P", "A/c 4321 deducted COOP 400.00 festive offer", baseTime + 12_000L),
                    smsEntity("sms:204", "VM-COOPBK-S", "A/c 4321 deducted COOP 300.00 at PhishShop", baseTime + 13_000L),
                    smsEntity("sms:205", "VM-COOPBK-S", "A/c 4321 deducted COOP 200.00 at SuppressedShop", baseTime + 14_000L),
                    smsEntity("sms:206", "VM-VAULTC-S", "A/c 4321 deducted COOP 900.00 at VaultShop", baseTime + 15_000L),
                ),
            )
            database.classificationAuditDao().upsertAll(
                listOf(
                    auditEntity("sms:201", passbookEligible = false, phishingFlagged = false),
                    auditEntity("sms:202", passbookEligible = false, phishingFlagged = false),
                    auditEntity("sms:203", passbookEligible = false, phishingFlagged = false),
                    auditEntity("sms:204", passbookEligible = false, phishingFlagged = true),
                    auditEntity("sms:205", passbookEligible = false, phishingFlagged = false),
                    auditEntity("sms:206", passbookEligible = false, phishingFlagged = false),
                ),
            )
            insertVaultedTombstone(providerId = 205L, sender = "VM-COOPBK-S")
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 99L,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize("VM-VAULTC-S"),
                    lockedAtMillis = baseTime,
                ),
            )

            val result =
                coordinator.applyAddedEligibleSms(
                    addedSmsIds = listOf("sms:201", "sms:202", "sms:203", "sms:204", "sms:205", "sms:206"),
                    existingAccounts = repository.getAccountsSnapshot(),
                    nowMs = baseTime + 20_000L,
                )

            assertTrue("Expected incremental delta to apply custom-rule SMS", result is PassbookIncrementalDeltaResult.Applied)
            val persistedSourceIds =
                database
                    .passbookDao()
                    .getTransactionsSnapshot()
                    .map { it.sourceSmsId }
                    .toSet()
            assertEquals(setOf("sms:100", "sms:201"), persistedSourceIds)
        }

    @Test
    fun `loadPassbookRebuildInputs and delta candidate lookup fail closed on corrupted vault metadata`() =
        runTest {
            installCoopRule()
            database.passbookDao().upsertSmsMessages(
                listOf(
                    smsEntity("sms:301", "VM-COOPBK-S", "A/c 4321 deducted COOP 1250.00 at Local Kirana", baseTime + 1_000L),
                ),
            )
            database.classificationAuditDao().upsertAll(
                listOf(auditEntity("sms:301", passbookEligible = false, phishingFlagged = false)),
            )
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{corrupted-json",
                    createdAtEpochMillis = baseTime,
                    updatedAtEpochMillis = baseTime,
                ),
            )

            assertTrue(repository.getPassbookDeltaCandidateMessagesByIds(listOf("sms:301")).isEmpty())
            val rebuildInputs =
                repository.loadPassbookRebuildInputs(
                    hasActiveCustomSmsRules = ledgerEngine.hasActiveCustomSmsRules(),
                    matchesCustomSmsRuleSender = ledgerEngine::matchesAnyCustomSmsRuleSender,
                )
            assertTrue("Corrupted vault metadata must fail closed during rebuild", rebuildInputs.messages.isEmpty())
        }

    @Test
    fun `loadPassbookRebuildInputs merges built-in eligible and non-vaulted custom-rule messages with per-ID gating`() =
        runTest {
            installCoopRule()
            database.passbookDao().upsertSmsMessages(
                listOf(
                    smsEntity("sms:401", "AX-HDFCBK-S", "INR 500.00 debited from HDFC Bank A/c XX4821", baseTime + 1_000L),
                    smsEntity("sms:402", "VM-COOPBK-S", "A/c 4321 deducted COOP 750.00 at Local Kirana", baseTime + 2_000L),
                    smsEntity("sms:403", "VM-VAULTC-S", "A/c 4321 deducted COOP 900.00 at SecretStore", baseTime + 3_000L),
                ),
            )
            database.classificationAuditDao().upsertAll(
                listOf(
                    auditEntity("sms:401", passbookEligible = true, phishingFlagged = false),
                    auditEntity("sms:402", passbookEligible = false, phishingFlagged = false),
                    auditEntity("sms:403", passbookEligible = false, phishingFlagged = false),
                ),
            )
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 88L,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize("VM-VAULTC-S"),
                    lockedAtMillis = baseTime,
                ),
            )

            val inputs =
                repository.loadPassbookRebuildInputs(
                    hasActiveCustomSmsRules = ledgerEngine.hasActiveCustomSmsRules(),
                    matchesCustomSmsRuleSender = ledgerEngine::matchesAnyCustomSmsRuleSender,
                )

            assertFalse(inputs.alreadyGated)
            assertEquals(setOf("sms:401"), inputs.alreadyGatedSmsIds)
            assertEquals(setOf("sms:401", "sms:402"), inputs.messages.map { it.smsId }.toSet())
        }

    @Test
    fun `loadPassbookRebuildInputs and getMessagesBySenders exclude phishing-flagged rows while keeping clean and unaudited`() =
        runTest {
            installCoopRule()
            database.passbookDao().upsertSmsMessages(
                listOf(
                    smsEntity("sms:501", "AX-HDFCBK-S", "INR 500.00 debited from HDFC Bank A/c XX4821", baseTime + 1_000L),
                    smsEntity("sms:502", "VM-COOPBK-S", "A/c 4321 deducted COOP 750.00 at CleanShop", baseTime + 2_000L),
                    smsEntity("sms:503", "VM-COOPBK-S", "A/c 4321 deducted COOP 300.00 at PhishShop", baseTime + 3_000L),
                    smsEntity("sms:504", "VM-COOPBK-S", "A/c 4321 deducted COOP 450.00 at UnauditedShop", baseTime + 4_000L),
                ),
            )
            database.classificationAuditDao().upsertAll(
                listOf(
                    auditEntity("sms:501", passbookEligible = true, phishingFlagged = false),
                    auditEntity("sms:502", passbookEligible = false, phishingFlagged = false),
                    auditEntity("sms:503", passbookEligible = false, phishingFlagged = true),
                ),
            )

            val bySendersIds = repository.getMessagesBySenders(listOf("VM-COOPBK-S")).map { it.smsId }.toSet()
            assertEquals(setOf("sms:502", "sms:504"), bySendersIds)
            assertFalse("Phishing-flagged SMS must be excluded from getMessagesBySenders", "sms:503" in bySendersIds)

            val inputs =
                repository.loadPassbookRebuildInputs(
                    hasActiveCustomSmsRules = ledgerEngine.hasActiveCustomSmsRules(),
                    matchesCustomSmsRuleSender = ledgerEngine::matchesAnyCustomSmsRuleSender,
                )

            assertFalse(inputs.alreadyGated)
            assertEquals(setOf("sms:501"), inputs.alreadyGatedSmsIds)
            assertEquals(setOf("sms:501", "sms:502", "sms:504"), inputs.messages.map { it.smsId }.toSet())
            assertFalse(
                "Phishing-flagged SMS must be excluded from loadPassbookRebuildInputs",
                inputs.messages.any { it.smsId == "sms:503" },
            )
        }

    private fun installCoopRule() {
        ledgerEngine.setCustomSmsRules(
            listOf(
                CustomSmsParserRule(
                    ruleId = "rule-coop",
                    senderPattern = "COOPBK",
                    senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
                    debitKeywords = listOf("deducted"),
                    customCurrencyTokens = listOf("COOP"),
                    accountKind = AccountKind.BANK_ACCOUNT,
                    enabled = true,
                ),
                CustomSmsParserRule(
                    ruleId = "rule-vault-sender",
                    senderPattern = "VM-VAULTC-S",
                    senderMatchMode = CustomSmsSenderMatchMode.EXACT,
                    debitKeywords = listOf("deducted"),
                    customCurrencyTokens = listOf("COOP"),
                    accountKind = AccountKind.BANK_ACCOUNT,
                    enabled = true,
                ),
            ),
        )
    }

    private suspend fun seedInitialBuiltInAccount() {
        val initialSms =
            smsEntity(
                smsId = "sms:100",
                sender = "AX-HDFCBK-S",
                body = "INR 500.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. UPI Ref 634011229100.",
                timestamp = baseTime,
            )
        database.passbookDao().upsertSmsMessages(listOf(initialSms))
        database.classificationAuditDao().upsertAll(listOf(auditEntity("sms:100", passbookEligible = true, phishingFlagged = false)))
        val summary =
            ledgerEngine.processCorpus(
                messages = listOf(initialSms.toDomain()),
                referenceTimeEpochMillis = baseTime,
                alreadyGated = true,
            )
        repository.persistDerivedLedgerOnly(
            summary = summary,
            nowMillis = baseTime,
            clearExistingDerived = true,
            pruneHiddenSuppressed = false,
        )
    }

    private suspend fun insertVaultedTombstone(
        providerId: Long,
        sender: String,
    ) {
        val metaId =
            database.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = sender,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = baseTime,
                    isRead = true,
                    displayTitle = sender,
                    previewSummary = "suppressed",
                    createdAtMillis = baseTime,
                    updatedAtMillis = baseTime,
                ),
            )
        database.vaultTrashDao().upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = metaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = providerId,
                suppressedProviderUri = "content://sms/$providerId",
                envelopeFingerprint = "fp-$providerId",
                ownershipState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = baseTime,
            ),
        )
    }

    private fun smsEntity(
        smsId: String,
        sender: String,
        body: String,
        timestamp: Long,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = smsId,
            senderAddress = sender,
            previewBody = body,
            timestampEpochMillis = timestamp,
            simSlot = 0,
            category = "OTHER",
            createdAt = timestamp,
            updatedAt = timestamp,
        )

    private fun auditEntity(
        messageId: String,
        passbookEligible: Boolean,
        phishingFlagged: Boolean,
    ): ClassificationAuditEntity =
        ClassificationAuditEntity(
            messageId = messageId,
            category = if (passbookEligible) "TRANSACTIONS" else "OTHER",
            customFolderName = null,
            labelsCsv = "",
            transactionScore = if (passbookEligible) 0.99 else 0.1,
            promotionScore = 0.0,
            confidence = 0.9,
            traiSuffix = "S",
            traiPriorWeight = 0.1,
            winningRuleId = if (passbookEligible) "bank_debit" else "default_other",
            rulePackVersion = "v1",
            normalizedTemplateHash = "hash-$messageId",
            phishingFlagged = phishingFlagged,
            passbookEligible = passbookEligible,
            visibleInAllMessages = true,
            evaluatedAtEpochMs = baseTime,
        )
}
