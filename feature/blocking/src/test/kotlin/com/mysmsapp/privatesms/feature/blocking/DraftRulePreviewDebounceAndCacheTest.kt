package com.mysmsapp.privatesms.feature.blocking

import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DraftRulePreviewDebounceAndCacheTest {
    private class InMemoryBlockRuleDao(
        initialRules: List<BlockRuleEntity> = emptyList(),
    ) : BlockRuleDao {
        private val rulesFlow = MutableStateFlow(initialRules)

        override fun observeAllRules(): Flow<List<BlockRuleEntity>> = rulesFlow

        override suspend fun getAllRules(): List<BlockRuleEntity> = rulesFlow.value

        override suspend fun getRulesByType(ruleType: String): List<BlockRuleEntity> = rulesFlow.value.filter { it.ruleType == ruleType }

        override suspend fun getRuleById(ruleId: String): BlockRuleEntity? = rulesFlow.value.firstOrNull { it.ruleId == ruleId }

        override suspend fun updateRuleEnabled(
            ruleId: String,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            var updated = 0
            rulesFlow.value =
                rulesFlow.value.map { rule ->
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
            rulesFlow.value =
                rulesFlow.value.map { rule ->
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
            rulesFlow.value = rulesFlow.value.filterNot { it.ruleId == entity.ruleId } + entity
        }

        override suspend fun deleteRuleById(ruleId: String) {
            rulesFlow.value = rulesFlow.value.filterNot { it.ruleId == ruleId }
        }

        override suspend fun getRulesByIdsChunk(ruleIds: List<String>): List<BlockRuleEntity> {
            val ids = ruleIds.toSet()
            return rulesFlow.value.filter { it.ruleId in ids }
        }

        override suspend fun updateRulesEnabledChunk(
            ruleIds: List<String>,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            val ids = ruleIds.toSet()
            var updated = 0
            rulesFlow.value =
                rulesFlow.value.map { existing ->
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
            val before = rulesFlow.value.size
            rulesFlow.value = rulesFlow.value.filterNot { it.ruleId in ids }
            return before - rulesFlow.value.size
        }

        override suspend fun deleteByTypeAndPattern(
            ruleType: String,
            normalizedPattern: String,
        ) {
            rulesFlow.value =
                rulesFlow.value.filterNot {
                    it.ruleType == ruleType && it.normalizedPattern == normalizedPattern
                }
        }
    }

    private fun sampleCandidateMessages(): List<QuarantineCandidateMessageProjection> =
        listOf(
            QuarantineCandidateMessageProjection(
                smsId = "m1",
                senderAddress = "+919876543210",
                previewBody = "Your OTP for HDFC Bank login is 482910. Do not share.",
                timestampEpochMillis = 1_740_000_005_000L,
                category = SmsCategory.TRANSACTIONS.name,
            ),
            QuarantineCandidateMessageProjection(
                smsId = "m2",
                senderAddress = "VM-LOANAD-P",
                previewBody = "Instant loan pre-approved! Click here to claim.",
                timestampEpochMillis = 1_740_000_004_000L,
                category = SmsCategory.SPAM.name,
            ),
            QuarantineCandidateMessageProjection(
                smsId = "m3",
                senderAddress = "+18005550199",
                previewBody = "Instant loan offer expires tonight",
                timestampEpochMillis = 1_740_000_003_000L,
                category = SmsCategory.PROMOTIONS.name,
            ),
            QuarantineCandidateMessageProjection(
                smsId = "m4",
                senderAddress = "1409876543",
                previewBody = "Telemarketing promo for credit cards",
                timestampEpochMillis = 1_740_000_002_000L,
                category = SmsCategory.PROMOTIONS.name,
            ),
            QuarantineCandidateMessageProjection(
                smsId = "m5",
                senderAddress = "+447700900123",
                previewBody = "International parcel waiting for customs fee",
                timestampEpochMillis = 1_740_000_001_000L,
                category = SmsCategory.PERSONAL.name,
            ),
        )

    private fun countingPassbookDao(
        queryCount: AtomicInteger,
        flowForCall: (callIndex: Int) -> Flow<List<QuarantineCandidateMessageProjection>>,
    ): PassbookDao =
        Proxy.newProxyInstance(
            PassbookDao::class.java.classLoader,
            arrayOf(PassbookDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "observeRecentQuarantineCandidates" -> flowForCall(queryCount.incrementAndGet())
                else -> throw UnsupportedOperationException("Unexpected PassbookDao call: ${method.name}")
            }
        } as PassbookDao

    private fun createViewModel(
        dispatcher: CoroutineDispatcher,
        passbookDao: PassbookDao,
        previewDebounceMillis: Long = BlockingViewModel.DEFAULT_PREVIEW_DEBOUNCE_MILLIS,
    ): BlockingViewModel {
        val blockRuleDao = InMemoryBlockRuleDao()
        val repository =
            BlockingRepository(
                blockRuleDao = blockRuleDao,
                passbookDao = passbookDao,
                singleMessageOverrideDao = null,
                blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
            )
        return BlockingViewModel(
            repository = repository,
            report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = dispatcher,
            previewDebounceMillis = previewDebounceMillis,
            computeDispatcher = dispatcher,
        )
    }

    private fun BlockingViewModel.currentPreview(): DraftRulePreviewState =
        (uiState.value.activeOverlay as BlockingOverlayState.AddRule).previewState

    private fun BlockingViewModel.currentMatches(): DraftRulePreviewState.Matches = currentPreview() as DraftRulePreviewState.Matches

    @Test
    fun draftRulePreviewEvaluator_precompiledTrustedSendersMatchesUncachedPath() {
        val matcher = BlockRuleMatcher(InMemoryBlockRuleDao())
        val messages = sampleCandidateMessages()
        val trustedSenders = listOf("+919876543210", "VM-LOANAD-P")
        val compiledTrusted = TrustedSenderMatcher.compile(trustedSenders)

        val cases =
            listOf(
                BlockingRuleKind.KEYWORD to "instant loan",
                BlockingRuleKind.SENDER to "+91 98765-43210",
                BlockingRuleKind.HEADER to "VM-LOANAD-P",
                BlockingRuleKind.WILDCARD to "+1800*",
                BlockingRuleKind.NON_NUMERIC to "",
                BlockingRuleKind.INTERNATIONAL_PREFIX to "+44",
                BlockingRuleKind.KEYWORD to "a",
                BlockingRuleKind.KEYWORD to "   ",
            )

        for ((kind, pattern) in cases) {
            val uncached =
                DraftRulePreviewEvaluator.evaluate(
                    kind = kind,
                    rawPattern = pattern,
                    messages = messages,
                    matcher = matcher,
                    trustedSenders = trustedSenders,
                )
            val precompiled =
                DraftRulePreviewEvaluator.evaluate(
                    kind = kind,
                    rawPattern = pattern,
                    messages = messages,
                    matcher = matcher,
                    compiledTrustedSenders = compiledTrusted,
                )
            assertEquals("Mismatch for $kind/$pattern", uncached, precompiled)
        }
    }

    @Test
    fun viewModel_debouncesRapidPatternTypingWithoutFlashingLoadingOrQueryingDb() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val queryCount = AtomicInteger(0)
            val candidatesFlow = MutableStateFlow(sampleCandidateMessages())
            val viewModel =
                createViewModel(
                    dispatcher = dispatcher,
                    passbookDao = countingPassbookDao(queryCount) { candidatesFlow },
                )
            try {
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.quarantinedState !is QuarantinedContentState.Loading)
                assertEquals(1, queryCount.get())

                val observedStates = mutableListOf<DraftRulePreviewState>()
                val collector =
                    launch(UnconfinedTestDispatcher(testScheduler)) {
                        viewModel.uiState.collect { state ->
                            (state.activeOverlay as? BlockingOverlayState.AddRule)
                                ?.previewState
                                ?.let(observedStates::add)
                        }
                    }

                viewModel.openAddRuleOverlay(BlockingRuleKind.KEYWORD)
                runCurrent()
                assertEquals(DraftRulePreviewState.Idle, viewModel.currentPreview())

                viewModel.onDraftPatternChanged("l")
                assertTrue(viewModel.currentPreview() is DraftRulePreviewState.InvalidPattern)

                observedStates.clear()
                viewModel.onDraftPatternChanged("lo")
                advanceTimeBy(100L)
                runCurrent()
                viewModel.onDraftPatternChanged("loa")
                advanceTimeBy(100L)
                runCurrent()
                viewModel.onDraftPatternChanged("loan")
                advanceTimeBy(249L)
                runCurrent()

                assertFalse(observedStates.any { it is DraftRulePreviewState.Loading })
                assertEquals(1, queryCount.get())

                advanceTimeBy(1L)
                advanceUntilIdle()
                assertEquals(listOf("m2", "m3"), viewModel.currentMatches().sampleMessages.map { it.smsId })
                assertEquals(1, queryCount.get())
                collector.cancel()
            } finally {
                viewModel.viewModelScope.cancel()
                advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun viewModel_fallbackSnapshotReusedAcrossEditsAndKindSwitches() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val queryCount = AtomicInteger(0)
            val silentStream = MutableSharedFlow<List<QuarantineCandidateMessageProjection>>()
            val fallbackCandidates = MutableStateFlow(sampleCandidateMessages())
            val viewModel =
                createViewModel(
                    dispatcher = dispatcher,
                    passbookDao =
                        countingPassbookDao(queryCount) { callIndex ->
                            if (callIndex == 1) silentStream else fallbackCandidates
                        },
                )
            try {
                advanceUntilIdle()
                assertEquals(1, queryCount.get())

                viewModel.openAddRuleOverlay(BlockingRuleKind.KEYWORD)
                viewModel.onDraftPatternChanged("loan")
                advanceTimeBy(BlockingViewModel.DEFAULT_PREVIEW_DEBOUNCE_MILLIS)
                advanceUntilIdle()
                assertEquals(2, queryCount.get())
                assertEquals(2, viewModel.currentMatches().totalMatchCount)

                viewModel.onDraftPatternChanged("OTP")
                advanceTimeBy(BlockingViewModel.DEFAULT_PREVIEW_DEBOUNCE_MILLIS)
                advanceUntilIdle()
                assertEquals(2, queryCount.get())
                assertEquals(listOf("m1"), viewModel.currentMatches().sampleMessages.map { it.smsId })

                viewModel.onDraftRuleKindSelected(BlockingRuleKind.NON_NUMERIC)
                advanceUntilIdle()
                assertEquals(2, queryCount.get())
                assertEquals(listOf("m2"), viewModel.currentMatches().sampleMessages.map { it.smsId })
            } finally {
                viewModel.viewModelScope.cancel()
                advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun viewModel_invalidatesOverlaySnapshotOnDismissAndSave() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val queryCount = AtomicInteger(0)
            val silentStream = MutableSharedFlow<List<QuarantineCandidateMessageProjection>>()
            val fallbackCandidates = MutableStateFlow(sampleCandidateMessages())
            val viewModel =
                createViewModel(
                    dispatcher = dispatcher,
                    passbookDao =
                        countingPassbookDao(queryCount) { callIndex ->
                            if (callIndex == 1) silentStream else fallbackCandidates
                        },
                )
            try {
                advanceUntilIdle()
                viewModel.openAddRuleOverlay(BlockingRuleKind.KEYWORD, initialPattern = "OTP")
                advanceUntilIdle()
                assertEquals(2, queryCount.get())
                assertEquals(1, viewModel.currentMatches().totalMatchCount)

                viewModel.dismissAddRuleOverlay()
                fallbackCandidates.value = sampleCandidateMessages().filterNot { it.smsId == "m1" }
                viewModel.openAddRuleOverlay(BlockingRuleKind.KEYWORD, initialPattern = "OTP")
                advanceUntilIdle()
                assertEquals(3, queryCount.get())
                assertEquals(0, viewModel.currentMatches().totalMatchCount)

                viewModel.saveDraftRule()
                advanceUntilIdle()
                fallbackCandidates.value = sampleCandidateMessages()
                viewModel.openAddRuleOverlay(BlockingRuleKind.KEYWORD, initialPattern = "OTP")
                advanceUntilIdle()
                assertEquals(4, queryCount.get())
                assertEquals(1, viewModel.currentMatches().totalMatchCount)
            } finally {
                viewModel.viewModelScope.cancel()
                advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun viewModel_invalidatesPreviewSnapshotWhenTrustedSendersChange() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val queryCount = AtomicInteger(0)
            val candidatesFlow = MutableStateFlow(sampleCandidateMessages())
            val viewModel =
                createViewModel(
                    dispatcher = dispatcher,
                    passbookDao = countingPassbookDao(queryCount) { candidatesFlow },
                    previewDebounceMillis = 0L,
                )
            try {
                advanceUntilIdle()
                viewModel.openAddRuleOverlay(BlockingRuleKind.KEYWORD, initialPattern = "OTP")
                advanceUntilIdle()
                assertEquals(1, viewModel.currentMatches().totalMatchCount)

                viewModel.updateTrustedSenderInput("+919876543210")
                viewModel.addTrustedSender()
                advanceUntilIdle()
                assertEquals(0, viewModel.currentMatches().totalMatchCount)

                viewModel.removeTrustedSender("+919876543210")
                advanceUntilIdle()
                assertEquals(1, viewModel.currentMatches().totalMatchCount)
            } finally {
                viewModel.viewModelScope.cancel()
                advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun draftRulePreview_exemptsSavedContactsForBodyRules_keepsExplicitSenderMatches_andSkipsLookupForNonBodyDrafts() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val batchCalls = AtomicInteger(0)
            val savedSenders = setOf("+919876543210")
            val fakeContacts =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? =
                        if (address in savedSenders) ContactSummary(displayName = "Saved", phoneNumber = address) else null

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: android.net.Uri): List<ContactSummary> = emptyList()

                    override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> {
                        batchCalls.incrementAndGet()
                        return addresses.distinct().associateWith { it in savedSenders }
                    }
                }
            val messages =
                listOf(
                    QuarantineCandidateMessageProjection(
                        smsId = "saved-1",
                        senderAddress = "+919876543210",
                        previewBody = "Did you hear about that instant loan?",
                        timestampEpochMillis = 2_000L,
                        category = SmsCategory.PERSONAL.name,
                    ),
                    QuarantineCandidateMessageProjection(
                        smsId = "unsaved-1",
                        senderAddress = "+18005550199",
                        previewBody = "Instant loan offer expires tonight",
                        timestampEpochMillis = 1_000L,
                        category = SmsCategory.PROMOTIONS.name,
                    ),
                )
            val dao = InMemoryBlockRuleDao()
            val queryCount = AtomicInteger(0)
            val repository =
                BlockingRepository(
                    blockRuleDao = dao,
                    passbookDao = countingPassbookDao(queryCount) { MutableStateFlow(messages) },
                    singleMessageOverrideDao = null,
                    blockRuleMatcher = BlockRuleMatcher(dao),
                    contactsResolver = fakeContacts,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
                )

            // 1. KEYWORD draft -> batch resolves saved contacts and excludes saved-1
            val keywordPreview =
                repository.previewDraftRuleMatches(
                    kind = BlockingRuleKind.KEYWORD,
                    rawPattern = "instant loan",
                ) as DraftRulePreviewState.Matches
            assertEquals(1, keywordPreview.totalMatchCount)
            assertEquals(listOf("unsaved-1"), keywordPreview.sampleMessages.map { it.smsId })
            assertEquals(1, batchCalls.get())

            // 2. SENDER draft -> explicit sender match still includes saved-1, and skips contact lookup
            val senderPreview =
                repository.previewDraftRuleMatches(
                    kind = BlockingRuleKind.SENDER,
                    rawPattern = "+919876543210",
                ) as DraftRulePreviewState.Matches
            assertEquals(1, senderPreview.totalMatchCount)
            assertEquals(listOf("saved-1"), senderPreview.sampleMessages.map { it.smsId })
            assertEquals("Non-body draft rule preview must not query ContactsResolver", 1, batchCalls.get())
        }
}
