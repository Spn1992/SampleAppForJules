@file:Suppress("TooManyFunctions")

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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

    private class FakeSystemBlockedNumbersProvider : SystemBlockedNumbersProvider {
        var unavailableReason: SystemBlocklistUnavailableReason? = null
        val entries: MutableList<SystemBlockedNumberEntry> = mutableListOf()
        val blockedNumbers: MutableList<String> = mutableListOf()
        val unblockedNumbers: MutableList<String> = mutableListOf()

        override fun isAvailable(): Boolean = unavailableReason == null

        override fun unavailableReason(): SystemBlocklistUnavailableReason? = unavailableReason

        override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult =
            unavailableReason?.let { SystemBlocklistReadResult.Unavailable(it) }
                ?: SystemBlocklistReadResult.Success(entries.toList())

        override suspend fun blockNumber(number: String): SystemBlocklistWriteResult {
            unavailableReason?.let { return SystemBlocklistWriteResult.Unavailable(it) }
            blockedNumbers.add(number)
            return SystemBlocklistWriteResult.Applied
        }

        override suspend fun unblockNumber(number: String): SystemBlocklistWriteResult {
            unavailableReason?.let { return SystemBlocklistWriteResult.Unavailable(it) }
            unblockedNumbers.add(number)
            return SystemBlocklistWriteResult.Applied
        }
    }
}
