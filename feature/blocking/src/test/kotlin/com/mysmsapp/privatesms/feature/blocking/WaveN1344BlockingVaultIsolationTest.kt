package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1344BlockingVaultIsolationTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultAuthSessionManager: VaultAuthSessionManager
    private lateinit var vaultMembershipResolver: VaultMembershipResolver
    private lateinit var repository: BlockingRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        vaultAuthSessionManager = VaultAuthSessionManager(pbkdf2Iterations = TEST_PBKDF2_ITERATIONS)
        vaultMembershipResolver =
            VaultMembershipResolver(
                vaultTrashDao = database.vaultTrashDao(),
                appMetadataDao = database.appMetadataDao(),
            )
        repository = createRepository(vaultMembershipResolver)
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    private fun createRepository(resolver: VaultMembershipResolver?): BlockingRepository =
        BlockingRepository(
            blockRuleDao = database.blockRuleDao(),
            passbookDao = database.passbookDao(),
            singleMessageOverrideDao = database.singleMessageOverrideDao(),
            blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
            appMetadataDao = database.appMetadataDao(),
            vaultTrashDao = database.vaultTrashDao(),
            trustedSenderDao = database.trustedSenderDao(),
            database = database,
            scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
            vaultAuthSessionManager = vaultAuthSessionManager,
            vaultMembershipResolver = resolver,
        )

    private fun createViewModel(repo: BlockingRepository = repository): BlockingViewModel =
        BlockingViewModel(
            repository = repo,
            report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = testDispatcher,
            computeDispatcher = testDispatcher,
            previewDebounceMillis = 0L,
        )

    private suspend fun seedVaultedAndPublicEntries() {
        database.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(
                threadId = 101L,
                normalizedAddressKey = VAULTED_NUMBER,
                lockedAtMillis = 1_000L,
            ),
        )
        repository.addRule(BlockingRuleKind.SENDER, VAULTED_NUMBER, nowEpochMillis = 1_000L)
        repository.addRule(BlockingRuleKind.SENDER, PUBLIC_NUMBER, nowEpochMillis = 2_000L)
        repository.addRule(BlockingRuleKind.KEYWORD, PUBLIC_KEYWORD, nowEpochMillis = 3_000L)
        repository.addRule(BlockingRuleKind.NON_NUMERIC, "", nowEpochMillis = 4_000L)
        repository.addTrustedSender(VAULTED_NUMBER, nowEpochMillis = 5_000L)
        repository.addTrustedSender(PUBLIC_TRUSTED, nowEpochMillis = 6_000L)
    }

    private suspend fun configurePrimaryAndDecoyPinsAndLock() {
        vaultAuthSessionManager.awaitHydration()
        vaultAuthSessionManager.configureVaultPin(PRIMARY_PIN.toCharArray())
        vaultAuthSessionManager.configureDecoyVaultPin(DECOY_PIN.toCharArray())
        vaultAuthSessionManager.lockVaultSession()
        assertEquals(VaultSessionMode.LOCKED, vaultAuthSessionManager.vaultSessionMode.value)
        assertFalse(vaultAuthSessionManager.isUnlocked.value)
    }

    private fun buildJsonBlocklist(
        rules: List<Pair<BlockingRuleKind, String>>,
        trustedSenders: List<String>,
    ): String {
        val ruleItems =
            rules.mapIndexed { index, (kind, pattern) ->
                BlockRuleItem(
                    ruleId = "import-rule-$index",
                    type = kind.legacyType,
                    pattern = pattern,
                    createdAtEpochMillis = 10_000L + index,
                    kind = kind,
                    isEnabled = true,
                )
            }
        return BlocklistTransferCodec.encodeToJson(
            rules = ruleItems,
            trustedSenders = trustedSenders,
            exportedAtEpochMillis = 20_000L,
        )
    }

    private fun parseJson(json: String): ParsedBlocklistImport {
        val result =
            BlocklistTransferCodec.parseStream(
                ByteArrayInputStream(json.toByteArray(StandardCharsets.UTF_8)),
                fileNameHint = "probe.json",
            )
        assertTrue(result is BlocklistParseResult.Success)
        return (result as BlocklistParseResult.Success).parsed
    }

    private fun createThrowingVaultMembershipResolver(): VaultMembershipResolver {
        val throwingDao =
            Proxy.newProxyInstance(
                VaultTrashDao::class.java.classLoader,
                arrayOf(VaultTrashDao::class.java),
            ) { _, method, _ ->
                if (method.name == "toString") {
                    "ThrowingVaultTrashDao"
                } else {
                    throw IllegalStateException("Simulated VaultMembershipResolver failure in ${method.name}")
                }
            } as VaultTrashDao
        return VaultMembershipResolver(
            vaultTrashDao = throwingDao,
            appMetadataDao = database.appMetadataDao(),
        )
    }

    @Test
    fun lockedVault_hidesVaultedRuleAndTrustedSenderAcrossRepositoryUiStateAndExport() =
        runTest(testDispatcher) {
            configurePrimaryAndDecoyPinsAndLock()
            seedVaultedAndPublicEntries()

            val observedRules = repository.observeRules().first()
            val observedTrusted = repository.observeTrustedSenders().first()
            val snapshotRules = repository.getAllRulesSnapshot()
            val snapshotTrusted = repository.getTrustedSenders()

            assertFalse(observedRules.any { it.pattern == VAULTED_NUMBER })
            assertTrue(observedRules.any { it.pattern == PUBLIC_NUMBER })
            assertTrue(observedRules.any { it.kind == BlockingRuleKind.KEYWORD })
            assertTrue(observedRules.any { it.kind == BlockingRuleKind.NON_NUMERIC })
            assertFalse(VAULTED_NUMBER in observedTrusted)
            assertTrue(PUBLIC_TRUSTED in observedTrusted)

            assertFalse(snapshotRules.any { it.pattern == VAULTED_NUMBER })
            assertFalse(VAULTED_NUMBER in snapshotTrusted)

            val viewModel = createViewModel()
            advanceUntilIdle()
            val contentState = viewModel.uiState.value.contentState as BlockingContentState.Populated
            assertFalse(contentState.rules.any { it.pattern == VAULTED_NUMBER })
            assertTrue(contentState.rules.any { it.pattern == PUBLIC_NUMBER })
            assertFalse(VAULTED_NUMBER in viewModel.uiState.value.trustedSenders)
            assertTrue(PUBLIC_TRUSTED in viewModel.uiState.value.trustedSenders)

            val output = ByteArrayOutputStream()
            viewModel.exportBlocklist { output }
            advanceUntilIdle()
            val exportedJson = output.toString(StandardCharsets.UTF_8.name())
            assertFalse(exportedJson.contains(VAULTED_NUMBER))
            assertTrue(exportedJson.contains(PUBLIC_NUMBER))
            assertTrue(exportedJson.contains(PUBLIC_TRUSTED))
        }

    @Test
    fun decoyUnlockedVault_isTreatedAsLockedAndHidesVaultedEntries() =
        runTest(testDispatcher) {
            configurePrimaryAndDecoyPinsAndLock()
            seedVaultedAndPublicEntries()

            val mode = vaultAuthSessionManager.unlockVaultWithPinForMode(DECOY_PIN.toCharArray())
            assertEquals(VaultSessionMode.UNLOCKED_DECOY, mode)
            assertFalse(vaultAuthSessionManager.isUnlocked.value)

            val viewModel = createViewModel()
            advanceUntilIdle()
            val contentState = viewModel.uiState.value.contentState as BlockingContentState.Populated
            assertFalse(contentState.rules.any { it.pattern == VAULTED_NUMBER })
            assertFalse(VAULTED_NUMBER in viewModel.uiState.value.trustedSenders)

            val output = ByteArrayOutputStream()
            viewModel.exportBlocklist { output }
            advanceUntilIdle()
            val exportedJson = output.toString(StandardCharsets.UTF_8.name())
            assertFalse(exportedJson.contains(VAULTED_NUMBER))
            assertTrue(exportedJson.contains(PUBLIC_NUMBER))
        }

    @Test
    fun uiStateAndRepositoryStreams_updateReactivelyOnVaultUnlockAndLock() =
        runTest(testDispatcher) {
            configurePrimaryAndDecoyPinsAndLock()
            seedVaultedAndPublicEntries()

            val viewModel = createViewModel()
            advanceUntilIdle()
            val lockedRules = (viewModel.uiState.value.contentState as BlockingContentState.Populated).rules
            assertFalse(lockedRules.any { it.pattern == VAULTED_NUMBER })
            assertFalse(VAULTED_NUMBER in viewModel.uiState.value.trustedSenders)

            assertTrue(vaultAuthSessionManager.unlockVaultWithPin(PRIMARY_PIN.toCharArray()))
            advanceUntilIdle()
            val unlockedRules = (viewModel.uiState.value.contentState as BlockingContentState.Populated).rules
            assertTrue(unlockedRules.any { it.pattern == VAULTED_NUMBER })
            assertTrue(VAULTED_NUMBER in viewModel.uiState.value.trustedSenders)

            vaultAuthSessionManager.lockVaultSession()
            advanceUntilIdle()
            val relockedRules = (viewModel.uiState.value.contentState as BlockingContentState.Populated).rules
            assertFalse(relockedRules.any { it.pattern == VAULTED_NUMBER })
            assertFalse(VAULTED_NUMBER in viewModel.uiState.value.trustedSenders)
        }

    @Test
    fun lockedImportPreview_reportsZeroDuplicatesWhenProbingVaultedContact() =
        runTest(testDispatcher) {
            configurePrimaryAndDecoyPinsAndLock()
            seedVaultedAndPublicEntries()

            val probeJson =
                buildJsonBlocklist(
                    rules = listOf(BlockingRuleKind.SENDER to VAULTED_NUMBER),
                    trustedSenders = listOf(VAULTED_NUMBER),
                )
            val probeParsed = parseJson(probeJson)
            val codecPreview =
                BlocklistTransferCodec.computePreview(
                    parsed = probeParsed,
                    existingRules = repository.getAllRulesSnapshot(),
                    existingTrustedSenders = repository.getTrustedSenders(),
                )
            assertEquals(0, codecPreview.mergeCounts.duplicateCount)

            val viewModel = createViewModel()
            advanceUntilIdle()
            viewModel.prepareBlocklistImport(
                fileNameHint = "probe.json",
                openInputStream = { ByteArrayInputStream(probeJson.toByteArray(StandardCharsets.UTF_8)) },
            )
            advanceUntilIdle()

            val previewOverlay =
                viewModel.uiState.value.activeOverlay as? BlockingOverlayState.BlocklistImportPreview
            assertNotNull(previewOverlay)
            assertEquals(0, previewOverlay!!.preview.mergeCounts.duplicateCount)
        }

    @Test
    fun lockedMergeImport_skipsVaultedEntriesAndAppliesPublicEntriesWithoutExistenceOracle() =
        runTest(testDispatcher) {
            configurePrimaryAndDecoyPinsAndLock()
            seedVaultedAndPublicEntries()
            val originalVaultedRule =
                database.blockRuleDao().getAllRules().first { it.pattern == VAULTED_NUMBER }
            val originalVaultedTrusted =
                database.trustedSenderDao().getAll().first { it.displayAddress == VAULTED_NUMBER }

            val mergeJson =
                buildJsonBlocklist(
                    rules =
                        listOf(
                            BlockingRuleKind.SENDER to VAULTED_NUMBER,
                            BlockingRuleKind.SENDER to NEW_PUBLIC_NUMBER,
                        ),
                    trustedSenders = listOf(VAULTED_NUMBER, NEW_PUBLIC_TRUSTED),
                )
            val result =
                repository.applyBlocklistImport(
                    parsed = parseJson(mergeJson),
                    mode = BlocklistImportMode.MERGE,
                    nowEpochMillis = 30_000L,
                )

            assertEquals(1, result.appliedRulesCount)
            assertEquals(1, result.appliedTrustedSendersCount)
            assertEquals(0, result.duplicateCount)

            val allRulesInRoom = database.blockRuleDao().getAllRules()
            assertEquals(1, allRulesInRoom.count { it.pattern == VAULTED_NUMBER })
            assertEquals(originalVaultedRule.ruleId, allRulesInRoom.first { it.pattern == VAULTED_NUMBER }.ruleId)
            assertTrue(allRulesInRoom.any { it.pattern == NEW_PUBLIC_NUMBER })

            val allTrustedInRoom = database.trustedSenderDao().getAll()
            assertEquals(1, allTrustedInRoom.count { it.displayAddress == VAULTED_NUMBER })
            assertEquals(
                originalVaultedTrusted.trustedId,
                allTrustedInRoom.first { it.displayAddress == VAULTED_NUMBER }.trustedId,
            )
            assertTrue(allTrustedInRoom.any { it.displayAddress == NEW_PUBLIC_TRUSTED })
        }

    @Test
    fun lockedReplaceImport_replacesPublicRowsWhilePreservingVaultedRowsInRoom() =
        runTest(testDispatcher) {
            configurePrimaryAndDecoyPinsAndLock()
            seedVaultedAndPublicEntries()
            val originalVaultedRule =
                database.blockRuleDao().getAllRules().first { it.pattern == VAULTED_NUMBER }
            val originalVaultedTrusted =
                database.trustedSenderDao().getAll().first { it.displayAddress == VAULTED_NUMBER }

            val replaceJson =
                buildJsonBlocklist(
                    rules =
                        listOf(
                            BlockingRuleKind.SENDER to NEW_PUBLIC_NUMBER,
                            BlockingRuleKind.SENDER to VAULTED_NUMBER,
                        ),
                    trustedSenders = listOf(NEW_PUBLIC_TRUSTED, VAULTED_NUMBER),
                )
            val viewModel = createViewModel()
            advanceUntilIdle()
            viewModel.prepareBlocklistImport(
                fileNameHint = "replace.json",
                openInputStream = { ByteArrayInputStream(replaceJson.toByteArray(StandardCharsets.UTF_8)) },
            )
            advanceUntilIdle()
            viewModel.selectBlocklistImportMode(BlocklistImportMode.REPLACE)
            viewModel.confirmBlocklistImport()
            advanceUntilIdle()

            val allRulesInRoom = database.blockRuleDao().getAllRules()
            assertTrue(allRulesInRoom.any { it.ruleId == originalVaultedRule.ruleId && it.pattern == VAULTED_NUMBER })
            assertTrue(allRulesInRoom.any { it.pattern == NEW_PUBLIC_NUMBER })
            assertFalse(allRulesInRoom.any { it.pattern == PUBLIC_NUMBER })
            assertFalse(allRulesInRoom.any { it.pattern == PUBLIC_KEYWORD })

            val allTrustedInRoom = database.trustedSenderDao().getAll()
            assertTrue(
                allTrustedInRoom.any {
                    it.trustedId == originalVaultedTrusted.trustedId && it.displayAddress == VAULTED_NUMBER
                },
            )
            assertTrue(allTrustedInRoom.any { it.displayAddress == NEW_PUBLIC_TRUSTED })
            assertFalse(allTrustedInRoom.any { it.displayAddress == PUBLIC_TRUSTED })
        }

    @Test
    fun resolverFailureWhileLocked_failsClosedOnReadsExportsAndAbortsReplaceImport() =
        runTest(testDispatcher) {
            configurePrimaryAndDecoyPinsAndLock()
            seedVaultedAndPublicEntries()
            repository.addRule(BlockingRuleKind.HEADER, "VM-SPAMCO-P", nowEpochMillis = 7_000L)

            val failClosedRepository = createRepository(createThrowingVaultMembershipResolver())

            val observedRules = failClosedRepository.observeRules().first()
            val snapshotRules = failClosedRepository.getAllRulesSnapshot()
            assertEquals(setOf(BlockingRuleKind.KEYWORD, BlockingRuleKind.NON_NUMERIC), observedRules.map { it.kind }.toSet())
            assertEquals(setOf(BlockingRuleKind.KEYWORD, BlockingRuleKind.NON_NUMERIC), snapshotRules.map { it.kind }.toSet())
            assertTrue(failClosedRepository.observeTrustedSenders().first().isEmpty())
            assertTrue(failClosedRepository.getTrustedSenders().isEmpty())

            val viewModel = createViewModel(failClosedRepository)
            advanceUntilIdle()
            val output = ByteArrayOutputStream()
            viewModel.exportBlocklist { output }
            advanceUntilIdle()
            val exportedJson = output.toString(StandardCharsets.UTF_8.name())
            assertFalse(exportedJson.contains(VAULTED_NUMBER))
            assertFalse(exportedJson.contains(PUBLIC_NUMBER))
            assertFalse(exportedJson.contains("VM-SPAMCO-P"))
            assertFalse(exportedJson.contains(PUBLIC_TRUSTED))
            assertTrue(exportedJson.contains(PUBLIC_KEYWORD))

            val rulesBeforeReplace = database.blockRuleDao().getAllRules()
            val trustedBeforeReplace = database.trustedSenderDao().getAll()
            val replaceJson =
                buildJsonBlocklist(
                    rules = listOf(BlockingRuleKind.SENDER to NEW_PUBLIC_NUMBER),
                    trustedSenders = listOf(NEW_PUBLIC_TRUSTED),
                )
            try {
                failClosedRepository.applyBlocklistImport(
                    parsed = parseJson(replaceJson),
                    mode = BlocklistImportMode.REPLACE,
                    nowEpochMillis = 40_000L,
                )
                fail("Expected REPLACE import to abort when VaultMembershipResolver fails while locked")
            } catch (_: IllegalStateException) {
                // Expected fail-closed abort
            }

            assertEquals(rulesBeforeReplace, database.blockRuleDao().getAllRules())
            assertEquals(trustedBeforeReplace, database.trustedSenderDao().getAll())

            viewModel.prepareBlocklistImport(
                fileNameHint = "replace.json",
                openInputStream = { ByteArrayInputStream(replaceJson.toByteArray(StandardCharsets.UTF_8)) },
            )
            advanceUntilIdle()
            viewModel.selectBlocklistImportMode(BlocklistImportMode.REPLACE)
            viewModel.confirmBlocklistImport()
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.statusBannerIsError)
            assertEquals(
                BlocklistTransferBanner.Error(BlocklistTransferErrorReason.APPLY_FAILED),
                viewModel.uiState.value.statusBannerTransfer,
            )
            assertEquals(rulesBeforeReplace, database.blockRuleDao().getAllRules())
            assertEquals(trustedBeforeReplace, database.trustedSenderDao().getAll())
        }

    companion object {
        private const val TEST_PBKDF2_ITERATIONS = 1_000
        private const val PRIMARY_PIN = "246810"
        private const val DECOY_PIN = "135790"
        private const val VAULTED_NUMBER = "+15550100999"
        private const val PUBLIC_NUMBER = "+15550100111"
        private const val NEW_PUBLIC_NUMBER = "+15550100222"
        private const val PUBLIC_KEYWORD = "instant loan"
        private const val PUBLIC_TRUSTED = "HDFCBK"
        private const val NEW_PUBLIC_TRUSTED = "ICICIB"
    }
}
