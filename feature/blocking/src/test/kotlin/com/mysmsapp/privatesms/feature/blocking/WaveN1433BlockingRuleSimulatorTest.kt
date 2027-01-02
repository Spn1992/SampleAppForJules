package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.net.Uri
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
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
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1433BlockingRuleSimulatorTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var database: PrivateSmsDatabase
    private val createdViewModels = mutableListOf<BlockingViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        createdViewModels.forEach { it.viewModelScope.cancel() }
        createdViewModels.clear()
        database.close()
        Dispatchers.resetMain()
    }

    private fun createContactsResolver(
        hasPermission: Boolean = true,
        savedNumbers: Set<String> = emptySet(),
    ): ContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = hasPermission

            override fun lookupByPhoneNumber(address: String): ContactSummary? = null

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = emptyList()

            override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> =
                addresses.associateWith { it in savedNumbers }

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
        }

    private fun createRepository(
        contactsResolver: ContactsResolver = createContactsResolver(),
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        vaultMembershipResolver: VaultMembershipResolver? = null,
    ): BlockingRepository =
        BlockingRepository(
            blockRuleDao = database.blockRuleDao(),
            passbookDao = database.passbookDao(),
            singleMessageOverrideDao = database.singleMessageOverrideDao(),
            blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao()),
            appMetadataDao = database.appMetadataDao(),
            vaultTrashDao = database.vaultTrashDao(),
            trustedSenderDao = database.trustedSenderDao(),
            database = database,
            contactsResolver = contactsResolver,
            scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
            vaultAuthSessionManager = vaultAuthSessionManager,
            vaultMembershipResolver = vaultMembershipResolver,
        )

    private fun createViewModel(repository: BlockingRepository): BlockingViewModel =
        BlockingViewModel(
            repository = repository,
            report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = testDispatcher,
            computeDispatcher = testDispatcher,
            previewDebounceMillis = 0L,
            ruleSearchDebounceMillis = 0L,
        ).also { createdViewModels.add(it) }

    @Test
    fun trustedSender_bypassesBlockRulesAndUnknownSenderQuarantine() =
        runTest(testDispatcher) {
            val repo = createRepository()
            repo.addRule(BlockingRuleKind.KEYWORD, "instant loan")
            repo.addTrustedSender("VM-HDFCBK-P")
            repo.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)

            val result = repo.simulateMessageBlocking("vm-hdfcbk-p", "Your instant loan offer is ready")

            assertEquals(BlockingRuleSimulationVerdict.ALLOWED, result.verdict)
            assertTrue(result.isTrustedSender)
            assertEquals("VM-HDFCBK-P", result.matchedTrustedSenderEntry)
            assertNotNull(result.primaryMatchedRule)
            assertFalse(result.wouldQuarantineAsUnknownSender)
        }

    @Test
    fun allEightBlockingRuleKinds_matchAccuratelyWithZeroRepositoryMutations() =
        runTest(testDispatcher) {
            val repo = createRepository()
            val cases =
                listOf(
                    Triple(BlockingRuleKind.SENDER, "+15550001234", "+15550001234" to "Hello"),
                    Triple(BlockingRuleKind.HEADER, "PROMO", "AD-PROMO" to "Sale today"),
                    Triple(BlockingRuleKind.PREFIX, "140", "1409988776" to "Offer"),
                    Triple(BlockingRuleKind.KEYWORD, "jackpot", "VM-SPAM-P" to "Win a jackpot now"),
                    Triple(BlockingRuleKind.WILDCARD, "+1800*", "+18005559999" to "Toll free spam"),
                    Triple(BlockingRuleKind.NON_NUMERIC, "", "ALPHASPAM" to "Hello"),
                    Triple(BlockingRuleKind.INTERNATIONAL_PREFIX, "+44", "+447700900123" to "Intl msg"),
                    Triple(BlockingRuleKind.REGEX, "flat\\s+\\d+%\\s+off", "VM-SHOP-P" to "Flat 50% off today"),
                )

            for ((kind, pattern, message) in cases) {
                val added = repo.addRule(kind, pattern)
                val beforeRules = database.blockRuleDao().getAllRules()
                val beforeTrusted = database.trustedSenderDao().getAll()
                val beforeNonSpamOverrides = database.singleMessageOverrideDao().getNonSpamMessageIds()

                val result = repo.simulateMessageBlocking(message.first, message.second)

                assertEquals("Expected BLOCKED_BY_RULE for $kind", BlockingRuleSimulationVerdict.BLOCKED_BY_RULE, result.verdict)
                assertEquals("Expected matched rule kind $kind", kind, result.primaryMatchedRule?.kind)
                assertEquals(added.ruleId, result.primaryMatchedRule?.ruleId)
                assertEquals(beforeRules, database.blockRuleDao().getAllRules())
                assertEquals(beforeTrusted, database.trustedSenderDao().getAll())
                assertEquals(beforeNonSpamOverrides, database.singleMessageOverrideDao().getNonSpamMessageIds())
                repo.removeRule(added.ruleId)
            }
        }

    @Test
    fun bodyRuleExemptions_skipKeywordAndRegexForSavedContactsAndTraiSafeHeaders() =
        runTest(testDispatcher) {
            val savedPhone = "+919876543210"
            val repo = createRepository(contactsResolver = createContactsResolver(savedNumbers = setOf(savedPhone)))
            repo.addRule(BlockingRuleKind.KEYWORD, "instant loan")
            repo.addRule(BlockingRuleKind.REGEX, "loan\\s+otp")

            val savedResult = repo.simulateMessageBlocking(savedPhone, "Your instant loan otp is 1234")
            assertEquals(BlockingRuleSimulationVerdict.ALLOWED, savedResult.verdict)
            assertNull(savedResult.primaryMatchedRule)
            assertEquals(BlockingRuleBodyExemptionReason.SAVED_CONTACT, savedResult.bodyExemptionReason)

            val traiT = repo.simulateMessageBlocking("VM-HDFCBK-T", "Your instant loan otp is 1234")
            assertEquals(BlockingRuleSimulationVerdict.ALLOWED, traiT.verdict)
            assertEquals(BlockingRuleBodyExemptionReason.TRAI_TRANSACTIONAL, traiT.bodyExemptionReason)

            val traiS = repo.simulateMessageBlocking("AX-HDFCBK-S", "Your instant loan statement")
            assertEquals(BlockingRuleSimulationVerdict.ALLOWED, traiS.verdict)
            assertEquals(BlockingRuleBodyExemptionReason.TRAI_SERVICE, traiS.bodyExemptionReason)

            val traiG = repo.simulateMessageBlocking("VM-GOVIND-G", "Your instant loan subsidy")
            assertEquals(BlockingRuleSimulationVerdict.ALLOWED, traiG.verdict)
            assertEquals(BlockingRuleBodyExemptionReason.TRAI_GOVERNMENT, traiG.bodyExemptionReason)

            val trai160 = repo.simulateMessageBlocking("1600123456", "Your instant loan otp is 849201")
            assertEquals(BlockingRuleSimulationVerdict.ALLOWED, trai160.verdict)
            assertEquals(BlockingRuleBodyExemptionReason.TRAI_160_SERVICE_SERIES, trai160.bodyExemptionReason)
        }

    @Test
    fun pausedRuleHintsAndAdditionalActiveMatches_areReportedWithoutChangingPrimaryVerdict() =
        runTest(testDispatcher) {
            val repo = createRepository()
            val pausedRule = repo.addRule(BlockingRuleKind.KEYWORD, "bonus cash")
            repo.setRuleEnabled(pausedRule.ruleId, enabled = false)

            val pausedOnlyResult = repo.simulateMessageBlocking("VM-CASINO-P", "Claim your bonus cash today")
            assertEquals(BlockingRuleSimulationVerdict.ALLOWED, pausedOnlyResult.verdict)
            assertNull(pausedOnlyResult.primaryMatchedRule)
            assertEquals(listOf(pausedRule.ruleId), pausedOnlyResult.matchingPausedRules.map { it.ruleId })

            val activeRule1 = repo.addRule(BlockingRuleKind.HEADER, "CASINO")
            val activeRule2 = repo.addRule(BlockingRuleKind.KEYWORD, "claim")

            val multiResult = repo.simulateMessageBlocking("VM-CASINO-P", "Claim your bonus cash today")
            assertEquals(BlockingRuleSimulationVerdict.BLOCKED_BY_RULE, multiResult.verdict)
            assertNotNull(multiResult.primaryMatchedRule)
            val allActiveIds =
                (listOfNotNull(multiResult.primaryMatchedRule) + multiResult.additionalMatchedActiveRules)
                    .map { it.ruleId }
                    .toSet()
            assertEquals(setOf(activeRule1.ruleId, activeRule2.ruleId), allActiveIds)
            assertEquals(listOf(pausedRule.ruleId), multiResult.matchingPausedRules.map { it.ruleId })
        }

    @Test
    fun unknownSenderQuarantine_matchesAllLinksOnlyPermissionDeniedAndOutboundParticipation() =
        runTest(testDispatcher) {
            val unknownNumber = "+15551234567"
            val repliedNumber = "+15557654321"
            database.inboxThreadSummaryDao().upsertAll(
                listOf(
                    InboxThreadSummaryEntity(
                        threadKey = "thread:$repliedNumber",
                        threadId = 20L,
                        latestMessageRowId = 200L,
                        latestMessageIsMms = false,
                        senderAddress = repliedNumber,
                        snippet = "Sure",
                        timestampEpochMs = 10_000L,
                        latestMessageIsRead = true,
                        subId = -1,
                        mmsDownloadState = "NONE",
                        unreadCount = 0,
                        isOtp = false,
                        hasAutoPayNotice = false,
                        category = "PERSONAL",
                        updatedAtEpochMs = 10_000L,
                        hasOutboundMessage = true,
                    ),
                ),
            )

            // Mode ALL with contacts permission granted -> QUARANTINED
            val grantedRepo = createRepository(contactsResolver = createContactsResolver(hasPermission = true))
            grantedRepo.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)
            val allResult = grantedRepo.simulateMessageBlocking(unknownNumber, "Hello stranger")
            assertEquals(BlockingRuleSimulationVerdict.QUARANTINED_UNKNOWN_SENDER, allResult.verdict)
            assertTrue(allResult.wouldQuarantineAsUnknownSender)
            assertTrue(allResult.hasReadContactsPermission)

            // Outbound participation exempts from unknown-sender quarantine
            val outboundResult = grantedRepo.simulateMessageBlocking(repliedNumber, "Following up")
            assertEquals(BlockingRuleSimulationVerdict.ALLOWED, outboundResult.verdict)
            assertTrue(outboundResult.hasOutboundParticipation)
            assertFalse(outboundResult.wouldQuarantineAsUnknownSender)

            // Mode LINKS_ONLY -> requires URL
            grantedRepo.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.LINKS_ONLY)
            val noUrlResult = grantedRepo.simulateMessageBlocking(unknownNumber, "Hello without link")
            assertEquals(BlockingRuleSimulationVerdict.ALLOWED, noUrlResult.verdict)
            assertFalse(noUrlResult.containsUrl)

            val withUrlResult = grantedRepo.simulateMessageBlocking(unknownNumber, "Claim prize at https://spam.example.com")
            assertEquals(BlockingRuleSimulationVerdict.QUARANTINED_UNKNOWN_SENDER, withUrlResult.verdict)
            assertTrue(withUrlResult.containsUrl)

            // Denied READ_CONTACTS -> inactive and reports permission denied
            val deniedRepo = createRepository(contactsResolver = createContactsResolver(hasPermission = false))
            val deniedResult = deniedRepo.simulateMessageBlocking(unknownNumber, "Claim prize at https://spam.example.com")
            assertEquals(BlockingRuleSimulationVerdict.ALLOWED, deniedResult.verdict)
            assertFalse(deniedResult.hasReadContactsPermission)
            assertFalse(deniedResult.wouldQuarantineAsUnknownSender)
        }

    private suspend fun seedLockedVaultFixtures(
        repo: BlockingRepository,
        vaultedNumber: String,
        publicNumber: String,
    ) {
        repo.addRule(BlockingRuleKind.SENDER, vaultedNumber)
        repo.addRule(BlockingRuleKind.SENDER, publicNumber)
        repo.addRule(BlockingRuleKind.KEYWORD, "spamword")
        repo.addTrustedSender(vaultedNumber)
        repo.addTrustedSender(publicNumber)
        database.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(
                threadId = 77L,
                normalizedAddressKey = vaultedNumber,
                lockedAtMillis = 1_000L,
            ),
        )
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms:vaulted",
                    senderAddress = vaultedNumber,
                    previewBody = "Secret message",
                    timestampEpochMillis = 2_000L,
                    simSlot = 0,
                    category = "Personal",
                    createdAt = 2_000L,
                    updatedAt = 2_000L,
                ),
                SmsMessageMetaEntity(
                    smsId = "sms:public",
                    senderAddress = publicNumber,
                    previewBody = "Public message",
                    timestampEpochMillis = 3_000L,
                    simSlot = 0,
                    category = "Spam",
                    createdAt = 3_000L,
                    updatedAt = 3_000L,
                ),
            ),
        )
    }

    @Test
    fun lockedPrivateVault_excludesVaultedRulesTrustedSendersAndRecentMessagesInFilteredAndFailClosed() =
        runTest(testDispatcher) {
            val vaultedNumber = "+15550009999"
            val publicNumber = "+15550008888"
            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 1_000)
            vaultAuth.awaitHydration()
            vaultAuth.configureVaultPin("123456".toCharArray())
            vaultAuth.lockVaultSession()

            val membershipResolver =
                VaultMembershipResolver(
                    vaultTrashDao = database.vaultTrashDao(),
                    appMetadataDao = database.appMetadataDao(),
                )
            val filteredRepo =
                createRepository(
                    vaultAuthSessionManager = vaultAuth,
                    vaultMembershipResolver = membershipResolver,
                )
            seedLockedVaultFixtures(filteredRepo, vaultedNumber, publicNumber)

            // Filtered mode: vaulted sender rule, vaulted trusted sender, and vaulted recent SMS are hidden
            val filteredRecent = filteredRepo.loadRecentMessagesForRuleSimulator()
            assertEquals(listOf("sms:public"), filteredRecent.map { it.smsId })

            val filteredVaultedSim = filteredRepo.simulateMessageBlocking(vaultedNumber, "Hello")
            assertNull(filteredVaultedSim.primaryMatchedRule)
            assertFalse(filteredVaultedSim.isTrustedSender)

            // FailClosed mode (no resolver): recent SMS is empty, sender rules & trusted senders hidden, keyword rule stays visible
            val failClosedRepo =
                createRepository(
                    vaultAuthSessionManager = vaultAuth,
                    vaultMembershipResolver = null,
                )
            assertTrue(failClosedRepo.loadRecentMessagesForRuleSimulator().isEmpty())
            val failClosedSenderSim = failClosedRepo.simulateMessageBlocking(publicNumber, "Hello")
            assertNull(failClosedSenderSim.primaryMatchedRule)
            assertFalse(failClosedSenderSim.isTrustedSender)
            val failClosedKeywordSim = failClosedRepo.simulateMessageBlocking("VM-TEST-P", "contains spamword")
            assertEquals(BlockingRuleSimulationVerdict.BLOCKED_BY_RULE, failClosedKeywordSim.verdict)
        }

    @Test
    fun viewModelSimulatorFlow_runsSimulationResumesPausedRuleAndNavigatesToEditOrAdd() =
        runTest(testDispatcher) {
            val repo = createRepository()
            val pausedRule = repo.addRule(BlockingRuleKind.KEYWORD, "lottery")
            repo.setRuleEnabled(pausedRule.ruleId, enabled = false)
            val viewModel = createViewModel(repo)
            advanceUntilIdle()

            viewModel.openRuleSimulator()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.activeOverlay is BlockingOverlayState.RuleSimulator)

            viewModel.updateRuleSimulatorSender("VM-PROMO-P")
            viewModel.updateRuleSimulatorBody("You won a lottery prize")
            viewModel.runRuleSimulation()
            advanceUntilIdle()

            val firstResult =
                (viewModel.uiState.value.activeOverlay as BlockingOverlayState.RuleSimulator).result
            assertEquals(BlockingRuleSimulationVerdict.ALLOWED, firstResult?.verdict)
            assertEquals(1, firstResult?.matchingPausedRules?.size)

            // Resuming paused rule from simulator re-runs simulation and flips verdict to BLOCKED_BY_RULE
            viewModel.resumePausedRuleFromSimulator(pausedRule.ruleId)
            advanceUntilIdle()

            val afterResume =
                (viewModel.uiState.value.activeOverlay as BlockingOverlayState.RuleSimulator).result
            assertEquals(BlockingRuleSimulationVerdict.BLOCKED_BY_RULE, afterResume?.verdict)
            assertEquals(pausedRule.ruleId, afterResume?.primaryMatchedRule?.ruleId)

            // Add rule from simulator pre-fills sender
            viewModel.addRuleFromSimulator("+15553334444")
            val addOverlay = viewModel.uiState.value.activeOverlay as? BlockingOverlayState.AddRule
            assertNotNull(addOverlay)
            assertEquals("+15553334444", addOverlay?.draftPattern)
            assertEquals(BlockingRuleKind.SENDER, addOverlay?.draftRuleKind)
        }
}
