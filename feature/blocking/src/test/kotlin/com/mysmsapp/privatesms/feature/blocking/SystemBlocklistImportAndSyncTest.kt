@file:Suppress("TooManyFunctions", "LargeClass")

package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumberEntry
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistReadResult
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistUnavailableReason
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistWriteResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemBlocklistImportAndSyncTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var database: PrivateSmsDatabase
    private lateinit var systemProvider: FakeSystemBlockedNumbersProvider
    private lateinit var repository: BlockingRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        systemProvider = FakeSystemBlockedNumbersProvider()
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
        database.close()
        Dispatchers.resetMain()
    }

    private fun createViewModel(): BlockingViewModel =
        BlockingViewModel(
            repository = repository,
            report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = testDispatcher,
            previewDebounceMillis = 0L,
            computeDispatcher = testDispatcher,
        )

    @Test
    fun deduplication_matchesE164AndLocalFormatAcrossOriginalAndE164Columns() =
        runTest {
            repository.addRule(BlockingRuleKind.SENDER, "9876543210", nowEpochMillis = 1_000L)
            systemProvider.entries.addAll(
                listOf(
                    SystemBlockedNumberEntry(originalNumber = "98765 43210", e164Number = "+919876543210"),
                    SystemBlockedNumberEntry(originalNumber = "+91 98765-43210", e164Number = null),
                    SystemBlockedNumberEntry(originalNumber = "9123456789", e164Number = "+919123456789"),
                    SystemBlockedNumberEntry(originalNumber = "+91 91234-56789", e164Number = "+919123456789"),
                ),
            )

            assertEquals(true to 1, repository.countImportableSystemBlockedNumbers())

            val result = repository.reconcileSystemBlockedNumbers(nowEpochMillis = 2_000L)
            assertTrue(result is SystemBlocklistReconcileResult.Success)
            val success = result as SystemBlocklistReconcileResult.Success
            assertEquals(1, success.importedCount)
            assertEquals(2, repository.getAllRulesSnapshot().size)
            assertTrue(repository.getAllRulesSnapshot().any { it.pattern == "+919123456789" && it.isEnabled })
        }

    @Test
    fun syncDisabledByDefault_doesNotMirrorMutationsUntilOptedIn() =
        runTest {
            assertFalse(repository.isSystemBlocklistSyncEnabled())

            val rule = repository.addRule(BlockingRuleKind.SENDER, "+919876543210", nowEpochMillis = 1_000L)
            repository.setRuleEnabled(rule.ruleId, enabled = false)
            repository.removeRule(rule.ruleId)

            assertTrue(systemProvider.blockedNumbers.isEmpty())
            assertTrue(systemProvider.unblockedNumbers.isEmpty())
        }

    @Test
    fun syncEnabled_skipsNonNumericHeadersKeywordsPrefixesWildcardsAndRegex() =
        runTest {
            repository.setSystemBlocklistSyncEnabled(true)

            repository.addRule(BlockingRuleKind.HEADER, "VM-SPAMCO-P", nowEpochMillis = 1_000L)
            repository.addRule(BlockingRuleKind.KEYWORD, "instant loan", nowEpochMillis = 2_000L)
            repository.addRule(BlockingRuleKind.PREFIX, "140", nowEpochMillis = 3_000L)
            repository.addRule(BlockingRuleKind.WILDCARD, "+1800*", nowEpochMillis = 4_000L)
            repository.addRule(BlockingRuleKind.REGEX, "promo\\d+", nowEpochMillis = 5_000L)
            repository.addRule(BlockingRuleKind.NON_NUMERIC, "", nowEpochMillis = 6_000L)
            repository.addRule(BlockingRuleKind.INTERNATIONAL_PREFIX, "+44", nowEpochMillis = 7_000L)
            repository.addRule(BlockingRuleKind.SENDER, "HDFCBK", nowEpochMillis = 8_000L)

            assertTrue(systemProvider.blockedNumbers.isEmpty())
            assertTrue(systemProvider.unblockedNumbers.isEmpty())
        }

    @Test
    fun syncEnabled_mirrorsNumericSenderAddPauseResumeUpdateAndRemove() =
        runTest {
            repository.setSystemBlocklistSyncEnabled(true)

            val rule = repository.addRule(BlockingRuleKind.SENDER, "+91 98765-43210", nowEpochMillis = 1_000L)
            assertEquals(listOf("+91 98765-43210"), systemProvider.blockedNumbers)

            repository.setRuleEnabled(rule.ruleId, enabled = false)
            assertEquals(listOf("+91 98765-43210"), systemProvider.unblockedNumbers)

            repository.setRuleEnabled(rule.ruleId, enabled = true)
            assertEquals(listOf("+91 98765-43210", "+91 98765-43210"), systemProvider.blockedNumbers)

            repository.updateRule(
                ruleId = rule.ruleId,
                kind = BlockingRuleKind.SENDER,
                rawPattern = "+919123456789",
            )
            assertEquals(listOf("+91 98765-43210", "+91 98765-43210"), systemProvider.unblockedNumbers)
            assertEquals(listOf("+91 98765-43210", "+91 98765-43210", "+919123456789"), systemProvider.blockedNumbers)

            repository.removeRule(rule.ruleId)
            assertEquals("+919123456789", systemProvider.unblockedNumbers.last())
        }

    @Test
    fun syncEnabled_mirrorsQuarantineBlockRollbackAndRestoreForNumericSendersOnly() =
        runTest {
            repository.setSystemBlocklistSyncEnabled(true)
            val numericSender = "+919811112222"
            val alphaSender = "VM-LOANAD-P"

            val blockResult =
                repository.blockQuarantinedSenders(
                    senderAddresses = listOf(numericSender, alphaSender),
                    nowEpochMillis = 1_000L,
                )
            assertEquals(2, blockResult.createdRuleIds.size)
            assertEquals(listOf(numericSender), systemProvider.blockedNumbers)

            repository.rollbackBlockedSenders(
                createdRuleIds = blockResult.createdRuleIds,
                reEnabledRuleIds = blockResult.reEnabledRuleIds,
            )
            assertEquals(listOf(numericSender), systemProvider.unblockedNumbers)

            val addedRule = repository.addRule(BlockingRuleKind.SENDER, numericSender, nowEpochMillis = 2_000L)
            val quarantinedItem =
                QuarantinedMessageItem(
                    smsId = "sms-1",
                    senderAddress = numericSender,
                    body = "Spam message",
                    timestampEpochMillis = 3_000L,
                    reason =
                        QuarantineReason.BlockedRule(
                            ruleId = addedRule.ruleId,
                            ruleType = BlockRuleType.SENDER,
                            pattern = addedRule.pattern,
                        ),
                )
            repository.restoreQuarantinedMessage(quarantinedItem, nowEpochMillis = 4_000L)
            assertEquals(listOf(numericSender, numericSender), systemProvider.unblockedNumbers)
        }

    @Test
    fun viewModel_prepareSystemBlocklistImport_routesThroughMergePreviewAndImports() =
        runTest(testDispatcher) {
            repository.addRule(BlockingRuleKind.SENDER, "+919876543210", nowEpochMillis = 1_000L)
            systemProvider.entries.addAll(
                listOf(
                    SystemBlockedNumberEntry(originalNumber = "9876543210", e164Number = "+919876543210"),
                    SystemBlockedNumberEntry(originalNumber = "+15551234567", e164Number = "+15551234567"),
                    SystemBlockedNumberEntry(originalNumber = "VM-PROMO", e164Number = null),
                ),
            )
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.prepareSystemBlocklistImport()
            advanceUntilIdle()

            val overlay = viewModel.uiState.value.activeOverlay
            assertTrue(overlay is BlockingOverlayState.BlocklistImportPreview)
            val preview = (overlay as BlockingOverlayState.BlocklistImportPreview).preview
            assertEquals(BlocklistImportFormat.SYSTEM_BLOCKLIST, preview.parsed.format)
            assertEquals(1, preview.mergeCounts.newRulesCount)
            assertEquals(1, preview.mergeCounts.duplicateCount)

            viewModel.confirmBlocklistImport()
            advanceUntilIdle()

            assertEquals(BlockingOverlayState.None, viewModel.uiState.value.activeOverlay)
            assertEquals(2, repository.getAllRulesSnapshot().size)
            assertTrue(repository.getAllRulesSnapshot().any { it.pattern == "+15551234567" })
        }

    @Test
    fun viewModel_onBlockingScreenLoadedAndSyncNow_reconcileWhenSyncEnabled() =
        runTest(testDispatcher) {
            repository.setSystemBlocklistSyncEnabled(true)
            systemProvider.entries.add(
                SystemBlockedNumberEntry(originalNumber = "9876500001", e164Number = "+919876500001"),
            )
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.onBlockingScreenLoaded()
            advanceUntilIdle()
            assertTrue(repository.getAllRulesSnapshot().any { it.pattern == "+919876500001" })

            systemProvider.entries.add(
                SystemBlockedNumberEntry(originalNumber = "+15550009999", e164Number = "+15550009999"),
            )
            viewModel.syncSystemBlocklistNow()
            advanceUntilIdle()
            assertTrue(repository.getAllRulesSnapshot().any { it.pattern == "+15550009999" })
        }

    @Test
    fun roleRevocationSecondaryProfileAndSecurityException_surfaceBannerAndKeepLocalRulesIntact() =
        runTest(testDispatcher) {
            repository.setSystemBlocklistSyncEnabled(true)
            val viewModel = createViewModel()
            advanceUntilIdle()

            // Role revoked during write: local Room rule must still be saved and banner surfaced
            systemProvider.unavailableReason = SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD
            repository.addRule(BlockingRuleKind.SENDER, "+919876543210", nowEpochMillis = 1_000L)
            assertEquals(1, repository.getAllRulesSnapshot().size)
            advanceUntilIdle()
            assertEquals(
                SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD,
                viewModel.uiState.value.systemBlocklistUnavailableReason,
            )
            assertTrue(viewModel.uiState.value.statusBannerIsError)
            assertEquals(
                BlockingTextResource.Plain(R.string.blocking_system_sync_unavailable_role),
                viewModel.uiState.value.statusBannerRes,
            )

            // Secondary user profile on explicit import
            systemProvider.unavailableReason = SystemBlocklistUnavailableReason.USER_CANNOT_BLOCK
            viewModel.prepareSystemBlocklistImport()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.statusBannerIsError)
            assertEquals(
                BlockingTextResource.Plain(R.string.blocking_system_sync_unavailable_user),
                viewModel.uiState.value.statusBannerRes,
            )

            // SecurityException during sync now leaves local rules intact
            systemProvider.unavailableReason = SystemBlocklistUnavailableReason.SECURITY_EXCEPTION
            viewModel.syncSystemBlocklistNow()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.statusBannerIsError)
            assertEquals(
                BlockingTextResource.Plain(R.string.blocking_system_sync_unavailable_security),
                viewModel.uiState.value.statusBannerRes,
            )
            assertEquals(1, repository.getAllRulesSnapshot().size)
        }

    @Test
    fun reconcileSystemBlockedNumbers_pushesMissingLocalNumericRulesIsIdempotentAndSkipsNonNumeric() =
        runTest {
            systemProvider.mirrorWritesIntoEntries = true
            repository.addRule(BlockingRuleKind.SENDER, "+919876543210", nowEpochMillis = 1_000L)
            repository.addRule(BlockingRuleKind.SENDER, "+15551112222", nowEpochMillis = 2_000L)
            val pausedRule = repository.addRule(BlockingRuleKind.SENDER, "+15559990000", nowEpochMillis = 3_000L)
            repository.setRuleEnabled(pausedRule.ruleId, enabled = false, nowEpochMillis = 3_500L)
            repository.addRule(BlockingRuleKind.SENDER, "HDFCBK", nowEpochMillis = 4_000L)
            repository.addRule(BlockingRuleKind.HEADER, "VM-SPAMCO-P", nowEpochMillis = 5_000L)
            repository.addRule(BlockingRuleKind.KEYWORD, "instant loan", nowEpochMillis = 6_000L)
            repository.addRule(BlockingRuleKind.PREFIX, "140", nowEpochMillis = 7_000L)
            repository.addRule(BlockingRuleKind.WILDCARD, "+1800*", nowEpochMillis = 8_000L)
            repository.addRule(BlockingRuleKind.REGEX, "promo\\d+", nowEpochMillis = 9_000L)

            systemProvider.entries.addAll(
                listOf(
                    SystemBlockedNumberEntry(originalNumber = "9876543210", e164Number = "+919876543210"),
                    SystemBlockedNumberEntry(originalNumber = "+15553334444", e164Number = "+15553334444"),
                ),
            )

            val firstResult = repository.reconcileSystemBlockedNumbers(nowEpochMillis = 10_000L)
            assertTrue(firstResult is SystemBlocklistReconcileResult.Success)
            val firstSuccess = firstResult as SystemBlocklistReconcileResult.Success
            assertEquals(1, firstSuccess.importedCount)
            assertEquals(1, firstSuccess.pushedCount)
            assertEquals(0, firstSuccess.pushFailedCount)
            assertEquals(listOf("+15551112222"), systemProvider.blockedNumbers)
            assertTrue(repository.getAllRulesSnapshot().any { it.pattern == "+15553334444" && it.isEnabled })

            // Repeat reconciliation is idempotent: no duplicate local rules or redundant system writes
            val secondResult = repository.reconcileSystemBlockedNumbers(nowEpochMillis = 11_000L)
            assertTrue(secondResult is SystemBlocklistReconcileResult.Success)
            val secondSuccess = secondResult as SystemBlocklistReconcileResult.Success
            assertEquals(0, secondSuccess.importedCount)
            assertEquals(0, secondSuccess.pushedCount)
            assertEquals(0, secondSuccess.pushFailedCount)
            assertEquals(listOf("+15551112222"), systemProvider.blockedNumbers)
        }

    @Test
    fun viewModel_enablingSyncAndSyncNow_reportsPushedPulledUpToDateAndPartialFailure() =
        runTest(testDispatcher) {
            systemProvider.mirrorWritesIntoEntries = true
            repository.addRule(BlockingRuleKind.SENDER, "+15551110001", nowEpochMillis = 1_000L)
            repository.addRule(BlockingRuleKind.SENDER, "+15551110002", nowEpochMillis = 2_000L)
            val viewModel = createViewModel()
            advanceUntilIdle()

            // Enabling sync pushes existing local numeric rules and reports pushed count
            viewModel.setSystemBlocklistSyncEnabled(true)
            advanceUntilIdle()
            assertEquals(2, systemProvider.blockedNumbers.size)
            assertEquals(setOf("+15551110001", "+15551110002"), systemProvider.blockedNumbers.toSet())
            assertFalse(viewModel.uiState.value.statusBannerIsError)
            assertEquals(
                BlockingTextResource.Plural(R.plurals.blocking_status_system_sync_pushed, 2),
                viewModel.uiState.value.statusBannerRes,
            )

            // Tapping Sync now when local and Android match reports already up to date
            viewModel.syncSystemBlocklistNow()
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.statusBannerIsError)
            assertEquals(
                BlockingTextResource.Plain(R.string.blocking_status_system_sync_up_to_date),
                viewModel.uiState.value.statusBannerRes,
            )

            // Partial push failure during Sync now surfaces error banner stating local rules remain active
            repository.setSystemBlocklistSyncEnabled(false)
            repository.addRule(BlockingRuleKind.SENDER, "+15552220001", nowEpochMillis = 3_000L)
            repository.addRule(BlockingRuleKind.SENDER, "+15552220002", nowEpochMillis = 4_000L)
            repository.setSystemBlocklistSyncEnabled(true)
            systemProvider.blockResultForNumber["+15552220001"] =
                SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)
            systemProvider.entries.add(
                SystemBlockedNumberEntry(originalNumber = "+15553330001", e164Number = "+15553330001"),
            )

            viewModel.syncSystemBlocklistNow()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.statusBannerIsError)
            assertEquals(
                BlockingTextResource.SystemSyncSummary(
                    importedCount = 1,
                    pushedCount = 1,
                    pushFailedCount = 1,
                ),
                viewModel.uiState.value.statusBannerRes,
            )
            assertTrue(
                viewModel.uiState.value.statusBannerMessage
                    .orEmpty()
                    .contains("local rules remain active"),
            )
            assertTrue(repository.getAllRulesSnapshot().any { it.pattern == "+15552220001" })
        }

    @Test
    fun applyBlocklistImport_mergeModeMirrorsAddedEnabledNumericRulesOnly() =
        runTest(testDispatcher) {
            repository.setSystemBlocklistSyncEnabled(true)
            repository.addRule(BlockingRuleKind.SENDER, "9876543210", nowEpochMillis = 1_000L)
            systemProvider.blockedNumbers.clear()
            systemProvider.unblockedNumbers.clear()

            val mergeImport =
                ParsedBlocklistImport(
                    format = BlocklistImportFormat.JSON,
                    rules =
                        listOf(
                            ImportedBlockRuleCandidate(
                                kind = BlockingRuleKind.SENDER,
                                displayPattern = "+15550002222",
                                normalizedPattern = "+15550002222",
                                isEnabled = true,
                            ),
                            ImportedBlockRuleCandidate(
                                kind = BlockingRuleKind.SENDER,
                                displayPattern = "+15550003333",
                                normalizedPattern = "+15550003333",
                                isEnabled = false,
                            ),
                            ImportedBlockRuleCandidate(
                                kind = BlockingRuleKind.SENDER,
                                displayPattern = "VM-BANKAL-P",
                                normalizedPattern = "vm-bankal-p",
                                isEnabled = true,
                            ),
                            ImportedBlockRuleCandidate(
                                kind = BlockingRuleKind.KEYWORD,
                                displayPattern = "free bonus",
                                normalizedPattern = "free bonus",
                                isEnabled = true,
                            ),
                        ),
                    trustedSenders = emptyList(),
                    inFileDuplicateCount = 0,
                    skippedInvalidCount = 0,
                )
            repository.applyBlocklistImport(mergeImport, BlocklistImportMode.MERGE, nowEpochMillis = 3_000L)
            assertEquals(listOf("+15550002222"), systemProvider.blockedNumbers)
            assertTrue(systemProvider.unblockedNumbers.isEmpty())
        }

    @Test
    fun applyBlocklistImport_replaceModeMirrorsNewRulesAndUnblocksUncoveredRemovedRules() =
        runTest(testDispatcher) {
            repository.setSystemBlocklistSyncEnabled(true)
            repository.addRule(BlockingRuleKind.SENDER, "9876543210", nowEpochMillis = 1_000L)
            repository.addRule(BlockingRuleKind.SENDER, "+15550001111", nowEpochMillis = 2_000L)
            repository.addRule(BlockingRuleKind.SENDER, "+15550002222", nowEpochMillis = 2_500L)
            systemProvider.blockedNumbers.clear()
            systemProvider.unblockedNumbers.clear()

            val replaceImport =
                ParsedBlocklistImport(
                    format = BlocklistImportFormat.JSON,
                    rules =
                        listOf(
                            ImportedBlockRuleCandidate(
                                kind = BlockingRuleKind.SENDER,
                                displayPattern = "+919876543210",
                                normalizedPattern = "+919876543210",
                                isEnabled = true,
                            ),
                            ImportedBlockRuleCandidate(
                                kind = BlockingRuleKind.SENDER,
                                displayPattern = "+15550004444",
                                normalizedPattern = "+15550004444",
                                isEnabled = true,
                            ),
                        ),
                    trustedSenders = emptyList(),
                    inFileDuplicateCount = 0,
                    skippedInvalidCount = 0,
                )
            repository.applyBlocklistImport(replaceImport, BlocklistImportMode.REPLACE, nowEpochMillis = 4_000L)
            assertEquals(listOf("+15550004444"), systemProvider.blockedNumbers)
            assertEquals(setOf("+15550001111", "+15550002222"), systemProvider.unblockedNumbers.toSet())
        }

    @Test
    fun consecutiveIdenticalProviderErrors_reEmitErrorBannerAfterDismissal() =
        runTest(testDispatcher) {
            repository.setSystemBlocklistSyncEnabled(true)
            val viewModel = createViewModel()
            advanceUntilIdle()

            systemProvider.unavailableReason = SystemBlocklistUnavailableReason.PROVIDER_ERROR
            repository.addRule(BlockingRuleKind.SENDER, "+15554440001", nowEpochMillis = 1_000L)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.statusBannerIsError)
            assertEquals(
                BlockingTextResource.Plain(R.string.blocking_system_sync_unavailable_generic),
                viewModel.uiState.value.statusBannerRes,
            )

            viewModel.dismissStatusBanner()
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.statusBannerIsError)
            assertEquals(null, viewModel.uiState.value.statusBannerMessage)

            // Second consecutive identical PROVIDER_ERROR must still surface the error banner
            repository.addRule(BlockingRuleKind.SENDER, "+15554440002", nowEpochMillis = 2_000L)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.statusBannerIsError)
            assertEquals(
                BlockingTextResource.Plain(R.string.blocking_system_sync_unavailable_generic),
                viewModel.uiState.value.statusBannerRes,
            )
            assertEquals(2, repository.getAllRulesSnapshot().size)
        }

    @Test
    fun partialBatchFailureFollowedByApplied_preservesErrorAndLocalRules() =
        runTest(testDispatcher) {
            repository.setSystemBlocklistSyncEnabled(true)
            val viewModel = createViewModel()
            advanceUntilIdle()

            // First number fails with PROVIDER_ERROR, second succeeds with Applied
            systemProvider.blockResultForNumber["+15556660001"] =
                SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)

            val batchResult =
                repository.blockQuarantinedSenders(
                    senderAddresses = listOf("+15556660001", "+15556660002"),
                    nowEpochMillis = 1_000L,
                )
            advanceUntilIdle()

            assertEquals(2, batchResult.blockedCount)
            assertEquals(listOf("+15556660002"), systemProvider.blockedNumbers)
            assertEquals(
                SystemBlocklistUnavailableReason.PROVIDER_ERROR,
                repository.observeLastSystemSyncIssue().value?.reason,
            )
            assertTrue(viewModel.uiState.value.statusBannerIsError)
            assertEquals(
                BlockingTextResource.Plain(R.string.blocking_system_sync_unavailable_generic),
                viewModel.uiState.value.statusBannerRes,
            )

            // Partial failure during rollback (unblock batch): 1st fails, 2nd succeeds
            viewModel.dismissStatusBanner()
            systemProvider.blockResultForNumber.clear()
            systemProvider.unblockResultForNumber["+15556660001"] =
                SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)

            repository.rollbackBlockedSenders(
                createdRuleIds = batchResult.createdRuleIds,
                reEnabledRuleIds = batchResult.reEnabledRuleIds,
                nowEpochMillis = 2_000L,
            )
            advanceUntilIdle()

            assertEquals(
                SystemBlocklistUnavailableReason.PROVIDER_ERROR,
                repository.observeLastSystemSyncIssue().value?.reason,
            )
            assertTrue(viewModel.uiState.value.statusBannerIsError)
        }

    @Test
    fun confirmBlocklistImport_surfacesSyncErrorBannerWhenSystemWriteFailsWhileKeepingLocalRules() =
        runTest(testDispatcher) {
            repository.setSystemBlocklistSyncEnabled(true)
            val viewModel = createViewModel()
            advanceUntilIdle()

            val jsonPayload =
                BlocklistTransferCodec.encodeToJson(
                    rules =
                        listOf(
                            BlockRuleItem(
                                ruleId = "r1",
                                type = BlockRuleType.SENDER,
                                pattern = "+15557770001",
                                createdAtEpochMillis = 1_000L,
                                kind = BlockingRuleKind.SENDER,
                                isEnabled = true,
                            ),
                            BlockRuleItem(
                                ruleId = "r2",
                                type = BlockRuleType.SENDER,
                                pattern = "+15557770002",
                                createdAtEpochMillis = 2_000L,
                                kind = BlockingRuleKind.SENDER,
                                isEnabled = true,
                            ),
                        ),
                    trustedSenders = emptyList(),
                )
            viewModel.prepareBlocklistImport(
                fileNameHint = "blocklist.json",
                openInputStream = { jsonPayload.byteInputStream() },
            )
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.activeOverlay is BlockingOverlayState.BlocklistImportPreview)

            // First mirrored number fails, second succeeds
            systemProvider.blockResultForNumber["+15557770001"] =
                SystemBlocklistWriteResult.Unavailable(SystemBlocklistUnavailableReason.PROVIDER_ERROR)

            viewModel.confirmBlocklistImport()
            advanceUntilIdle()

            assertEquals(BlockingOverlayState.None, viewModel.uiState.value.activeOverlay)
            assertEquals(2, repository.getAllRulesSnapshot().size)
            assertTrue(viewModel.uiState.value.statusBannerIsError)
            assertEquals(
                BlockingTextResource.Plain(R.string.blocking_system_sync_unavailable_generic),
                viewModel.uiState.value.statusBannerRes,
            )
        }

    @Test
    fun reconcileSystemBlockedNumbers_skipsTrustedSendersAndUnblocksLingeringTrustedEntries() =
        runTest {
            systemProvider.mirrorWritesIntoEntries = true
            repository.setSystemBlocklistSyncEnabled(true)
            repository.addTrustedSender("+919820144120", nowEpochMillis = 1_000L)
            systemProvider.entries.addAll(
                listOf(
                    SystemBlockedNumberEntry(originalNumber = "98201 44120", e164Number = "+919820144120"),
                    SystemBlockedNumberEntry(originalNumber = "+15558889999", e164Number = "+15558889999"),
                ),
            )

            assertEquals(true to 1, repository.countImportableSystemBlockedNumbers())

            val result = repository.reconcileSystemBlockedNumbers(nowEpochMillis = 2_000L)
            assertTrue(result is SystemBlocklistReconcileResult.Success)
            val success = result as SystemBlocklistReconcileResult.Success
            assertEquals(1, success.importedCount)
            assertEquals(listOf("+919820144120"), systemProvider.unblockedNumbers)
            assertTrue(repository.getAllRulesSnapshot().none { it.pattern.contains("9820144120") })
            assertTrue(repository.getAllRulesSnapshot().any { it.pattern == "+15558889999" })
            assertTrue(systemProvider.entries.none { it.e164Number == "+919820144120" })
        }

    @Test
    fun applyBlocklistImport_mergeModeSkipsPushingTrustedSenders() =
        runTest {
            repository.setSystemBlocklistSyncEnabled(true)
            repository.addTrustedSender("+15550008888", nowEpochMillis = 1_000L)
            systemProvider.blockedNumbers.clear()
            systemProvider.unblockedNumbers.clear()

            val mergeImport =
                ParsedBlocklistImport(
                    format = BlocklistImportFormat.JSON,
                    rules =
                        listOf(
                            ImportedBlockRuleCandidate(
                                kind = BlockingRuleKind.SENDER,
                                displayPattern = "+15550008888",
                                normalizedPattern = "+15550008888",
                                isEnabled = true,
                            ),
                            ImportedBlockRuleCandidate(
                                kind = BlockingRuleKind.SENDER,
                                displayPattern = "+15550009999",
                                normalizedPattern = "+15550009999",
                                isEnabled = true,
                            ),
                        ),
                    trustedSenders = emptyList(),
                    inFileDuplicateCount = 0,
                    skippedInvalidCount = 0,
                )
            repository.applyBlocklistImport(mergeImport, BlocklistImportMode.MERGE, nowEpochMillis = 2_000L)
            assertEquals(listOf("+15550009999"), systemProvider.blockedNumbers)
        }

    @Test
    fun applyBlocklistImport_replaceModeSkipsPushingTrustedSenders() =
        runTest {
            repository.setSystemBlocklistSyncEnabled(true)
            repository.addRule(BlockingRuleKind.SENDER, "+15550008888", nowEpochMillis = 1_000L)
            repository.addRule(BlockingRuleKind.SENDER, "+15550009999", nowEpochMillis = 1_500L)
            systemProvider.blockedNumbers.clear()
            systemProvider.unblockedNumbers.clear()

            val replaceImport =
                ParsedBlocklistImport(
                    format = BlocklistImportFormat.JSON,
                    rules =
                        listOf(
                            ImportedBlockRuleCandidate(
                                kind = BlockingRuleKind.SENDER,
                                displayPattern = "+15550007777",
                                normalizedPattern = "+15550007777",
                                isEnabled = true,
                            ),
                            ImportedBlockRuleCandidate(
                                kind = BlockingRuleKind.SENDER,
                                displayPattern = "+15550006666",
                                normalizedPattern = "+15550006666",
                                isEnabled = true,
                            ),
                        ),
                    trustedSenders =
                        listOf(
                            ImportedTrustedSenderCandidate(
                                displayAddress = "+15550007777",
                                normalizedAddress = "+15550007777",
                                comparisonKey = TrustedSenderMatcher.normalizeComparisonKey("+15550007777"),
                            ),
                        ),
                    inFileDuplicateCount = 0,
                    skippedInvalidCount = 0,
                )
            repository.applyBlocklistImport(replaceImport, BlocklistImportMode.REPLACE, nowEpochMillis = 3_000L)
            assertEquals(listOf("+15550006666"), systemProvider.blockedNumbers)
            assertEquals(setOf("+15550008888", "+15550009999"), systemProvider.unblockedNumbers.toSet())
        }

    @Test
    fun viewModel_init_checksSystemBlocklistAvailabilityOnIoDispatcher() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val ioExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "test-blocking-init-io")
            }
        try {
            val checkStarted = CountDownLatch(1)
            val allowCheckToFinish = CountDownLatch(1)
            val observedThread = AtomicReference<String?>()
            systemProvider.unavailableReason = SystemBlocklistUnavailableReason.USER_CANNOT_BLOCK
            systemProvider.onUnavailableReason = {
                observedThread.set(Thread.currentThread().name)
                checkStarted.countDown()
                allowCheckToFinish.await(5, TimeUnit.SECONDS)
            }

            val viewModel =
                BlockingViewModel(
                    repository = repository,
                    report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
                    ioDispatcher = ioExecutor.asCoroutineDispatcher(),
                    previewDebounceMillis = 0L,
                )

            // ViewModel init must return without waiting for the IO check to finish
            assertFalse(viewModel.uiState.value.isSystemBlocklistAvailable)
            assertNull(viewModel.uiState.value.systemBlocklistUnavailableReason)
            assertTrue(checkStarted.await(5, TimeUnit.SECONDS))
            allowCheckToFinish.countDown()

            awaitCondition {
                viewModel.uiState.value.systemBlocklistUnavailableReason ==
                    SystemBlocklistUnavailableReason.USER_CANNOT_BLOCK
            }
            assertFalse(viewModel.uiState.value.isSystemBlocklistAvailable)
            assertTrue(
                "Expected IO dispatcher thread, got ${observedThread.get()}",
                observedThread.get()?.startsWith("test-blocking-init-io") == true,
            )
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun viewModel_onBlockingScreenLoadedAndSetSyncEnabled_cancelInFlightStartupAvailabilityCheck() =
        runTest(testDispatcher) {
            val unavailableReasonCalls = AtomicInteger(0)
            systemProvider.unavailableReason = SystemBlocklistUnavailableReason.USER_CANNOT_BLOCK
            systemProvider.onUnavailableReason = { unavailableReasonCalls.incrementAndGet() }

            val viewModelForLoad = createViewModel()
            systemProvider.unavailableReason = null
            viewModelForLoad.onBlockingScreenLoaded()
            advanceUntilIdle()

            assertEquals(1, unavailableReasonCalls.get())
            assertTrue(viewModelForLoad.uiState.value.isSystemBlocklistAvailable)
            assertNull(viewModelForLoad.uiState.value.systemBlocklistUnavailableReason)

            unavailableReasonCalls.set(0)
            systemProvider.unavailableReason = SystemBlocklistUnavailableReason.USER_CANNOT_BLOCK
            val viewModelForDisable = createViewModel()
            viewModelForDisable.setSystemBlocklistSyncEnabled(false)
            advanceUntilIdle()

            assertEquals(0, unavailableReasonCalls.get())
            assertFalse(viewModelForDisable.uiState.value.isSystemBlocklistSyncEnabled)
        }

    @Test
    fun viewModel_prepareSystemBlocklistImport_offloadsParsingToComputeDispatcherAndHandlesEmptyImport() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val ioExecutor = Executors.newSingleThreadExecutor { Thread(it, "test-blocking-import-io") }
        val computeExecutor = Executors.newSingleThreadExecutor { Thread(it, "test-blocking-import-compute") }
        try {
            val queryThread = AtomicReference<String?>()
            val computeDispatches = AtomicInteger(0)
            val computeThread = AtomicReference<String?>()
            val trackingComputeDispatcher =
                trackingDispatcher(computeExecutor.asCoroutineDispatcher(), computeDispatches, computeThread)
            systemProvider.onQueryBlockedNumbers = { queryThread.set(Thread.currentThread().name) }
            systemProvider.entries.add(
                SystemBlockedNumberEntry(originalNumber = "+15551234567", e164Number = "+15551234567"),
            )

            val viewModel =
                BlockingViewModel(
                    repository = repository,
                    report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
                    ioDispatcher = ioExecutor.asCoroutineDispatcher(),
                    previewDebounceMillis = 0L,
                    computeDispatcher = trackingComputeDispatcher,
                )

            viewModel.prepareSystemBlocklistImport()
            awaitCondition { viewModel.uiState.value.activeOverlay is BlockingOverlayState.BlocklistImportPreview }
            assertTrue(
                "Expected IO dispatcher thread for query, got ${queryThread.get()}",
                queryThread.get()?.startsWith("test-blocking-import-io") == true,
            )
            assertTrue(
                "Expected compute dispatcher thread for parsing, got ${computeThread.get()}",
                computeThread.get()?.startsWith("test-blocking-import-compute") == true,
            )
            assertTrue(computeDispatches.get() >= 1)

            // Verify empty parsed blocklist still resets transfer progress and shows empty-import banner
            viewModel.dismissBlocklistImportPreview()
            systemProvider.entries.clear()
            systemProvider.entries.add(SystemBlockedNumberEntry(originalNumber = "VM-PROMO", e164Number = null))
            val dispatchesBeforeEmpty = computeDispatches.get()
            viewModel.prepareSystemBlocklistImport()
            awaitCondition {
                !viewModel.uiState.value.isBlocklistTransferInProgress &&
                    viewModel.uiState.value.statusBannerRes ==
                    BlockingTextResource.Plain(R.string.blocking_status_system_import_empty)
            }
            assertFalse(viewModel.uiState.value.statusBannerIsError)
            assertTrue(computeDispatches.get() > dispatchesBeforeEmpty)
        } finally {
            ioExecutor.shutdownNow()
            computeExecutor.shutdownNow()
        }
    }

    private fun trackingDispatcher(
        delegate: CoroutineDispatcher,
        dispatchCount: AtomicInteger,
        lastThreadName: AtomicReference<String?>,
    ): CoroutineDispatcher =
        object : CoroutineDispatcher() {
            override fun dispatch(
                context: CoroutineContext,
                block: Runnable,
            ) {
                delegate.dispatch(
                    context,
                    Runnable {
                        dispatchCount.incrementAndGet()
                        lastThreadName.set(Thread.currentThread().name)
                        block.run()
                    },
                )
            }
        }

    private fun awaitCondition(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }
        assertTrue("Condition was not satisfied within ${timeoutMs}ms", condition())
    }

    private class FakeSystemBlockedNumbersProvider : SystemBlockedNumbersProvider {
        var unavailableReason: SystemBlocklistUnavailableReason? = null
        var mirrorWritesIntoEntries: Boolean = false
        var onUnavailableReason: (() -> Unit)? = null
        var onQueryBlockedNumbers: (() -> Unit)? = null
        val entries: MutableList<SystemBlockedNumberEntry> = mutableListOf()
        val blockedNumbers: MutableList<String> = mutableListOf()
        val unblockedNumbers: MutableList<String> = mutableListOf()
        val blockResultForNumber: MutableMap<String, SystemBlocklistWriteResult> = mutableMapOf()
        val unblockResultForNumber: MutableMap<String, SystemBlocklistWriteResult> = mutableMapOf()

        override fun isAvailable(): Boolean = unavailableReason() == null

        override fun unavailableReason(): SystemBlocklistUnavailableReason? {
            onUnavailableReason?.invoke()
            return unavailableReason
        }

        override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult {
            onQueryBlockedNumbers?.invoke()
            return unavailableReason?.let { SystemBlocklistReadResult.Unavailable(it) }
                ?: SystemBlocklistReadResult.Success(entries.toList())
        }

        override suspend fun blockNumber(number: String): SystemBlocklistWriteResult {
            blockResultForNumber[number]?.let { return it }
            unavailableReason?.let { return SystemBlocklistWriteResult.Unavailable(it) }
            blockedNumbers.add(number)
            if (mirrorWritesIntoEntries) {
                entries.add(SystemBlockedNumberEntry(originalNumber = number, e164Number = number))
            }
            return SystemBlocklistWriteResult.Applied
        }

        override suspend fun unblockNumber(number: String): SystemBlocklistWriteResult {
            unblockResultForNumber[number]?.let { return it }
            unavailableReason?.let { return SystemBlocklistWriteResult.Unavailable(it) }
            unblockedNumbers.add(number)
            if (mirrorWritesIntoEntries) {
                entries.removeAll { it.originalNumber == number || it.e164Number == number }
            }
            return SystemBlocklistWriteResult.Applied
        }
    }
}
