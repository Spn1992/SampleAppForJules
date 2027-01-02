package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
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
class WaveN1297StarterSpamPacksTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: BlockingRepository
    private val createdViewModels = mutableListOf<BlockingViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository =
            BlockingRepository(
                blockRuleDao = database.blockRuleDao(),
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao()),
                appMetadataDao = database.appMetadataDao(),
                trustedSenderDao = database.trustedSenderDao(),
                database = database,
                scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
            )
    }

    @After
    fun tearDown() {
        createdViewModels.forEach { it.viewModelScope.cancel() }
        createdViewModels.clear()
        database.close()
        Dispatchers.resetMain()
    }

    private fun createViewModel(): BlockingViewModel =
        BlockingViewModel(
            repository = repository,
            report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = testDispatcher,
            computeDispatcher = testDispatcher,
            previewDebounceMillis = 0L,
            ruleSearchDebounceMillis = 0L,
        ).also { createdViewModels.add(it) }

    @Test
    fun allStarterPacks_validateCleanlyWithSupportedKindsAndZeroInvalidOrDuplicates() {
        assertEquals(4, StarterSpamPacks.allPacks.size)
        val supportedKinds =
            setOf(
                BlockingRuleKind.KEYWORD,
                BlockingRuleKind.HEADER,
                BlockingRuleKind.PREFIX,
                BlockingRuleKind.REGEX,
            )
        val observedKinds = mutableSetOf<BlockingRuleKind>()
        for (pack in StarterSpamPacks.allPacks) {
            assertTrue("Pack ${pack.id} must have rules", pack.rules.isNotEmpty())
            val parsed = StarterSpamPacks.toParsedBlocklistImport(pack)
            assertEquals("Pack ${pack.id} invalid count", 0, parsed.skippedInvalidCount)
            assertEquals("Pack ${pack.id} in-pack duplicate count", 0, parsed.inFileDuplicateCount)
            assertEquals("Pack ${pack.id} rule count", pack.rules.size, parsed.rules.size)
            assertTrue(parsed.trustedSenders.isEmpty())
            for (rule in pack.rules) {
                assertTrue("Rule kind ${rule.kind} must be supported", rule.kind in supportedKinds)
                observedKinds.add(rule.kind)
                if (rule.kind.isExtended) {
                    val result = ExtendedBlockRuleMatcher.validateAndNormalize(rule.kind, rule.pattern)
                    assertTrue("Extended rule ${rule.pattern} must be valid", result is ExtendedRuleValidationResult.Valid)
                }
            }
        }
        assertEquals(supportedKinds, observedKinds)
    }

    @Test
    fun starterPackRules_matchExpectedSpamAndHonorTrustedSenders() =
        runTest(testDispatcher) {
            for (pack in StarterSpamPacks.allPacks) {
                repository.applyBlocklistImport(
                    parsed = StarterSpamPacks.toParsedBlocklistImport(pack),
                    mode = BlocklistImportMode.MERGE,
                )
            }
            repository.addTrustedSender("HDFCBK")
            val matcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao())
            val snapshot = matcher.loadCompiledSnapshot()

            assertTrue(matcher.isBlocked(snapshot, "VK-SPAM", "Your instant loan of 50000 is ready", isSavedContact = false))
            assertTrue(matcher.isBlocked(snapshot, "AD-LOAN", "Hello customer", isSavedContact = false))
            assertTrue(matcher.isBlocked(snapshot, "JM-CASINO", "Claim your casino bonus now", isSavedContact = false))
            assertTrue(matcher.isBlocked(snapshot, "1409988776", "Special offer for you", isSavedContact = false))
            assertTrue(matcher.isBlocked(snapshot, "TX-SHOP", "Flat 50% off today only", isSavedContact = false))
            assertTrue(matcher.isBlocked(snapshot, "VM-VOTE", "Join the election rally tomorrow", isSavedContact = false))
            assertFalse(matcher.isBlocked(snapshot, "HDFCBK", "Your instant loan statement is ready", isSavedContact = false))
        }

    @Test
    fun applyStarterPack_mergesTransactionallyAndDeduplicatesOnReapply() =
        runTest(testDispatcher) {
            val pack = StarterSpamPacks.findById(StarterSpamPackId.LOAN_OFFERS)
            val parsed = StarterSpamPacks.toParsedBlocklistImport(pack)

            val first = repository.applyBlocklistImport(parsed, BlocklistImportMode.MERGE)
            assertEquals(pack.ruleCount, first.appliedRulesCount)
            assertEquals(0, first.duplicateCount)
            assertEquals(pack.ruleCount, first.insertedRuleIds.size)
            assertEquals(pack.ruleCount, database.blockRuleDao().getAllRules().size)

            val second = repository.applyBlocklistImport(parsed, BlocklistImportMode.MERGE)
            assertEquals(0, second.appliedRulesCount)
            assertEquals(pack.ruleCount, second.duplicateCount)
            assertTrue(second.insertedRuleIds.isEmpty())
            assertEquals(pack.ruleCount, database.blockRuleDao().getAllRules().size)
        }

    @Test
    fun viewModelApplyAndUndo_removesOnlyNewlyInsertedRulesAndPreservesPriorRules() =
        runTest(testDispatcher) {
            val customRule = repository.addRule(BlockingRuleKind.SENDER, "+15550001111")
            val preExistingOverlap = repository.addRule(BlockingRuleKind.KEYWORD, "instant loan")
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.applyStarterSpamPack(StarterSpamPackId.LOAN_OFFERS)
            advanceUntilIdle()

            val pack = StarterSpamPacks.findById(StarterSpamPackId.LOAN_OFFERS)
            val expectedAdded = pack.ruleCount - 1
            val afterApplyState = viewModel.uiState.value
            val summary = afterApplyState.statusBannerRes as? BlockingTextResource.StarterPackAppliedSummary
            assertNotNull(summary)
            assertEquals(StarterSpamPackId.LOAN_OFFERS, summary?.packId)
            assertEquals(expectedAdded, summary?.addedRulesCount)
            assertEquals(1, summary?.duplicateCount)
            assertEquals(expectedAdded, afterApplyState.activeStarterPackUndo?.count)
            assertEquals(2 + expectedAdded, database.blockRuleDao().getAllRules().size)

            viewModel.undoLastStarterPackApply()
            advanceUntilIdle()

            val remainingIds =
                database
                    .blockRuleDao()
                    .getAllRules()
                    .map { it.ruleId }
                    .toSet()
            assertEquals(setOf(customRule.ruleId, preExistingOverlap.ruleId), remainingIds)
            assertNull(viewModel.uiState.value.activeStarterPackUndo)
            val undoneRes = viewModel.uiState.value.statusBannerRes as? BlockingTextResource.StarterPackUndone
            assertEquals(expectedAdded, undoneRes?.removedRulesCount)
        }

    @Test
    fun viewModelReapplySamePack_reportsSkippedDuplicatesAndShowsNoUndo() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.applyStarterSpamPack(StarterSpamPackId.GAMBLING_BETTING)
            advanceUntilIdle()
            assertNotNull(viewModel.uiState.value.activeStarterPackUndo)

            viewModel.applyStarterSpamPack(StarterSpamPackId.GAMBLING_BETTING)
            advanceUntilIdle()

            val pack = StarterSpamPacks.findById(StarterSpamPackId.GAMBLING_BETTING)
            val summary = viewModel.uiState.value.statusBannerRes as? BlockingTextResource.StarterPackAppliedSummary
            assertEquals(0, summary?.addedRulesCount)
            assertEquals(pack.ruleCount, summary?.duplicateCount)
            assertNull(viewModel.uiState.value.activeStarterPackUndo)
            assertEquals(pack.ruleCount, database.blockRuleDao().getAllRules().size)
        }

    @Test
    fun narrowedStarterPackRules_doNotBlockLegitimateBankAlertsOrPersonalVoteTextsFromSavedContacts() =
        runTest(testDispatcher) {
            for (pack in StarterSpamPacks.allPacks) {
                repository.applyBlocklistImport(
                    parsed = StarterSpamPacks.toParsedBlocklistImport(pack),
                    mode = BlocklistImportMode.MERGE,
                )
            }
            val matcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao())
            val snapshot = matcher.loadCompiledSnapshot()

            // Legitimate bank & EMI alerts must not be blocked by narrowed LOAN_OFFERS regex or TRAI -S/-T exemption
            assertFalse(
                matcher.isBlocked(snapshot, "AX-HDFCBK-S", "Your loan EMI of Rs 15,000 is due on 5th.", isSavedContact = false),
            )
            assertFalse(
                matcher.isBlocked(
                    snapshot,
                    "VM-SBIINB-T",
                    "Your instant loan disbursement of Rs 2,00,000 is credited.",
                    isSavedContact = false,
                ),
            )
            assertFalse(
                matcher.isBlocked(snapshot, "1600123456", "Your pre-approved loan OTP is 849201.", isSavedContact = false),
            )
            // Personal "vote for" text from a saved contact must not be blocked
            assertFalse(
                matcher.isBlocked(
                    snapshot = snapshot,
                    senderAddress = "+919876543210",
                    messageBody = "Please vote for pizza for dinner tonight!",
                    isSavedContact = true,
                ),
            )
            // Unverified spam still matches narrowed patterns
            assertTrue(
                matcher.isBlocked(snapshot, "VM-SPAMLO-P", "Avail instant loan in 2 mins!", isSavedContact = false),
            )
            assertTrue(
                matcher.isBlocked(
                    snapshot,
                    "VM-POLSP-P",
                    "Join the election campaign and cast your vote!",
                    isSavedContact = false,
                ),
            )
        }

    @Test
    fun starterPackStatuses_reflectEnabledRulesIndependentlyOfSearchAndKindFilter() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()

            assertEquals(
                StarterSpamPackApplyState.NOT_APPLIED,
                viewModel.uiState.value.starterPackStatuses[StarterSpamPackId.LOAN_OFFERS]
                    ?.state,
            )

            // Add 2 of the 5 Loan offers rules -> PARTIALLY_APPLIED
            repository.addRule(BlockingRuleKind.KEYWORD, "instant loan")
            repository.addRule(BlockingRuleKind.HEADER, "LOAN")
            advanceUntilIdle()

            val partial = viewModel.uiState.value.starterPackStatuses[StarterSpamPackId.LOAN_OFFERS]
            assertEquals(StarterSpamPackApplyState.PARTIALLY_APPLIED, partial?.state)
            assertEquals(2, partial?.activeRuleCount)

            // Apply search filter that hides all rules -> starterPackStatuses must remain accurate
            viewModel.updateRuleSearchQuery("nonexistent-query-xyz")
            viewModel.selectRuleKindFilter(BlockingRuleKind.PREFIX)
            advanceUntilIdle()

            val filteredPartial = viewModel.uiState.value.starterPackStatuses[StarterSpamPackId.LOAN_OFFERS]
            assertEquals(StarterSpamPackApplyState.PARTIALLY_APPLIED, filteredPartial?.state)
            assertEquals(2, filteredPartial?.activeRuleCount)

            // Apply full pack -> APPLIED
            viewModel.applyStarterSpamPack(StarterSpamPackId.LOAN_OFFERS)
            advanceUntilIdle()

            val applied = viewModel.uiState.value.starterPackStatuses[StarterSpamPackId.LOAN_OFFERS]
            assertEquals(StarterSpamPackApplyState.APPLIED, applied?.state)
            assertEquals(applied?.totalRuleCount, applied?.activeRuleCount)
        }

    @Test
    fun applyStarterPack_reEnablesDisabledDuplicatesAndUndoDisablesThemAgain() =
        runTest(testDispatcher) {
            val disabledOverlap = repository.addRule(BlockingRuleKind.KEYWORD, "instant loan")
            repository.setRuleEnabled(disabledOverlap.ruleId, enabled = false)
            val viewModel = createViewModel()
            advanceUntilIdle()

            // Disabled rule must NOT count as active in pack status
            assertEquals(
                0,
                viewModel.uiState.value.starterPackStatuses[StarterSpamPackId.LOAN_OFFERS]
                    ?.activeRuleCount,
            )

            viewModel.applyStarterSpamPack(StarterSpamPackId.LOAN_OFFERS)
            advanceUntilIdle()

            val pack = StarterSpamPacks.findById(StarterSpamPackId.LOAN_OFFERS)
            val summary = viewModel.uiState.value.statusBannerRes as? BlockingTextResource.StarterPackAppliedSummary
            assertNotNull(summary)
            assertEquals(pack.ruleCount - 1, summary?.addedRulesCount)
            assertEquals(1, summary?.reEnabledRulesCount)
            assertEquals(0, summary?.duplicateCount)
            assertTrue(database.blockRuleDao().getRuleById(disabledOverlap.ruleId)!!.isEnabled)
            assertEquals(
                StarterSpamPackApplyState.APPLIED,
                viewModel.uiState.value.starterPackStatuses[StarterSpamPackId.LOAN_OFFERS]
                    ?.state,
            )

            // Undo must delete inserted rules and disable the re-enabled rule again
            viewModel.undoLastStarterPackApply()
            advanceUntilIdle()

            val remaining = database.blockRuleDao().getAllRules()
            assertEquals(1, remaining.size)
            assertEquals(disabledOverlap.ruleId, remaining.single().ruleId)
            assertFalse(remaining.single().isEnabled)
        }

    @Test
    fun starterPackSheet_staysOpenAccumulatesSessionUndoAndRespectsSplitDismissActions() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()
            viewModel.selectTab(BlockingTab.QUARANTINED)
            viewModel.openStarterSpamPacks()
            advanceUntilIdle()

            viewModel.applyStarterSpamPack(StarterSpamPackId.LOAN_OFFERS)
            advanceUntilIdle()

            // Sheet remains open with inline feedback
            assertTrue(viewModel.uiState.value.activeOverlay is BlockingOverlayState.StarterSpamPacks)
            assertTrue(viewModel.uiState.value.hasAppliedStarterPackInSheet)
            assertFalse(viewModel.uiState.value.starterPacksSheetFeedbackIsError)
            assertNotNull(viewModel.uiState.value.starterPacksSheetFeedbackRes)

            // Apply a second pack in the same sheet session
            viewModel.applyStarterSpamPack(StarterSpamPackId.GAMBLING_BETTING)
            advanceUntilIdle()

            val expectedTotal =
                StarterSpamPacks.findById(StarterSpamPackId.LOAN_OFFERS).ruleCount +
                    StarterSpamPacks.findById(StarterSpamPackId.GAMBLING_BETTING).ruleCount
            assertEquals(expectedTotal, database.blockRuleDao().getAllRules().size)
            assertEquals(
                expectedTotal,
                viewModel.uiState.value.activeStarterPackUndo
                    ?.count,
            )

            // Done / scrim dismiss (navigateToBlockRules = false) keeps QUARANTINED tab
            viewModel.dismissStarterSpamPacks(navigateToBlockRules = false)
            advanceUntilIdle()
            assertEquals(BlockingTab.QUARANTINED, viewModel.uiState.value.selectedTab)
            assertTrue(viewModel.uiState.value.activeOverlay is BlockingOverlayState.None)

            // Single undo reverts both packs applied in the session
            viewModel.undoLastStarterPackApply()
            advanceUntilIdle()
            assertEquals(0, database.blockRuleDao().getAllRules().size)
            val undone = viewModel.uiState.value.statusBannerRes as? BlockingTextResource.StarterPackUndone
            assertEquals(2, undone?.appliedPackCount)

            // Re-open from QUARANTINED, apply, and tap View rules (navigateToBlockRules = true) -> switches to BLOCK_RULES
            viewModel.openStarterSpamPacks()
            advanceUntilIdle()
            viewModel.applyStarterSpamPack(StarterSpamPackId.LOAN_OFFERS)
            advanceUntilIdle()
            viewModel.dismissStarterSpamPacks(navigateToBlockRules = true)
            advanceUntilIdle()
            assertEquals(BlockingTab.BLOCK_RULES, viewModel.uiState.value.selectedTab)
            assertTrue(viewModel.uiState.value.activeOverlay is BlockingOverlayState.None)
        }

    @Test
    fun starterPackSheet_applyFailureSetsErrorFlagAndPreservesPriorSessionUndo() =
        runTest(testDispatcher) {
            var shouldFailUpsert = false
            val baseDao = database.blockRuleDao()
            val failingDao =
                object : com.mysmsapp.privatesms.core.database.BlockRuleDao by baseDao {
                    override suspend fun upsertRules(rules: List<com.mysmsapp.privatesms.core.database.BlockRuleEntity>) {
                        if (shouldFailUpsert) {
                            throw IllegalStateException("Simulated disk write failure")
                        }
                        baseDao.upsertRules(rules)
                    }
                }
            val failingRepo =
                BlockingRepository(
                    blockRuleDao = failingDao,
                    passbookDao = database.passbookDao(),
                    singleMessageOverrideDao = database.singleMessageOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(failingDao, database.trustedSenderDao()),
                    appMetadataDao = database.appMetadataDao(),
                    trustedSenderDao = database.trustedSenderDao(),
                    database = null,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                )
            val viewModel =
                BlockingViewModel(
                    repository = failingRepo,
                    report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
                    ioDispatcher = testDispatcher,
                    computeDispatcher = testDispatcher,
                    previewDebounceMillis = 0L,
                    ruleSearchDebounceMillis = 0L,
                ).also { createdViewModels.add(it) }
            advanceUntilIdle()

            viewModel.openStarterSpamPacks()
            advanceUntilIdle()

            // First pack succeeds
            viewModel.applyStarterSpamPack(StarterSpamPackId.LOAN_OFFERS)
            advanceUntilIdle()
            val expectedFirstCount = StarterSpamPacks.findById(StarterSpamPackId.LOAN_OFFERS).ruleCount
            val bannerAfterFirst = viewModel.uiState.value.statusBannerRes
            assertNotNull(viewModel.uiState.value.activeStarterPackUndo)
            assertEquals(
                expectedFirstCount,
                viewModel.uiState.value.activeStarterPackUndo
                    ?.count,
            )
            assertFalse(viewModel.uiState.value.starterPacksSheetFeedbackIsError)

            // Second pack fails while sheet is open
            shouldFailUpsert = true
            viewModel.applyStarterSpamPack(StarterSpamPackId.GAMBLING_BETTING)
            advanceUntilIdle()

            val stateAfterFailure = viewModel.uiState.value
            assertTrue(stateAfterFailure.activeOverlay is BlockingOverlayState.StarterSpamPacks)
            assertTrue(stateAfterFailure.starterPacksSheetFeedbackIsError)
            assertEquals(
                BlockingTextResource.Plain(R.string.blocking_error_starter_pack_apply),
                stateAfterFailure.starterPacksSheetFeedbackRes,
            )
            // Prior session undo and screen banner must be preserved
            assertNotNull(stateAfterFailure.activeStarterPackUndo)
            assertEquals(expectedFirstCount, stateAfterFailure.activeStarterPackUndo?.count)
            assertEquals(bannerAfterFirst, stateAfterFailure.statusBannerRes)
            assertFalse(stateAfterFailure.statusBannerIsError)

            // Dismissing the sheet clears the error flag and leaves Undo usable
            viewModel.dismissStarterSpamPacks(navigateToBlockRules = false)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.starterPacksSheetFeedbackIsError)
            assertNotNull(viewModel.uiState.value.activeStarterPackUndo)
        }

    @Test
    fun starterPackApply_defersDerivedArtifactPurgeUntilUndoDismissedOrSuperseded() =
        runTest(testDispatcher) {
            val now = 1_800_000_000_000L
            // Seed a promotional offer whose sender matches LOAN_OFFERS header "LOAN"
            database.passbookDao().upsertSmsMessages(
                listOf(
                    com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity(
                        smsId = "sms:loan-offer-1",
                        senderAddress = "AD-LOAN",
                        previewBody = "Get instant loan offer",
                        timestampEpochMillis = now,
                        simSlot = 0,
                        category = "Promotions",
                        createdAt = now,
                        updatedAt = now,
                    ),
                ),
            )
            database.extractedOfferDao().upsertAll(
                listOf(
                    com.mysmsapp.privatesms.core.database.ExtractedOfferEntity(
                        offerId = "off-loan-1",
                        sourceSmsId = "sms:loan-offer-1",
                        senderAddress = "AD-LOAN",
                        normalizedSenderKey =
                            com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
                                .normalizeSenderKey("AD-LOAN"),
                        merchantNormalized = "loan",
                        merchantDisplayName = "Loan",
                        couponCode = "LOAN50",
                        discountSummary = "Zero fee",
                        expiryEpochMillis = now + 86_400_000L,
                        confidence = 0.9f,
                        status = com.mysmsapp.privatesms.core.database.ExtractedOfferStatus.ACTIVE,
                        sourceBodyPreview = "Get instant loan offer",
                        receivedAtEpochMillis = now,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                ),
            )
            assertEquals(1, database.extractedOfferDao().countAll())

            val viewModel = createViewModel()
            advanceUntilIdle()

            // Applying pack must NOT purge the offer yet while Undo is active
            viewModel.applyStarterSpamPack(StarterSpamPackId.LOAN_OFFERS)
            advanceUntilIdle()
            assertEquals(1, database.extractedOfferDao().countAll())

            // Undoing preserves the offer completely!
            viewModel.undoLastStarterPackApply()
            advanceUntilIdle()
            assertEquals(1, database.extractedOfferDao().countAll())

            // Re-apply and dismiss banner -> deferred purge now executes!
            viewModel.applyStarterSpamPack(StarterSpamPackId.LOAN_OFFERS)
            advanceUntilIdle()
            assertEquals(1, database.extractedOfferDao().countAll())

            viewModel.dismissStatusBanner()
            advanceUntilIdle()
            assertEquals(0, database.extractedOfferDao().countAll())
        }
}
