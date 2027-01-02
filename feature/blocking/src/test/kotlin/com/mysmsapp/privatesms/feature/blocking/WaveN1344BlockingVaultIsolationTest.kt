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
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumberEntry
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistReadResult
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistSyncCoordinator
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistUnavailableReason
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistWriteResult
import com.mysmsapp.privatesms.core.telephony.UnavailableSystemBlockedNumbersProvider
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
@Suppress("LargeClass")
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

    private fun createRepository(
        resolver: VaultMembershipResolver?,
        systemProvider: SystemBlockedNumbersProvider = UnavailableSystemBlockedNumbersProvider,
    ): BlockingRepository =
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
            systemBlockedNumbersProvider = systemProvider,
            systemBlocklistSyncCoordinator =
                SystemBlocklistSyncCoordinator(
                    systemBlockedNumbersProvider = systemProvider,
                    appMetadataDao = database.appMetadataDao(),
                    blockRuleDao = database.blockRuleDao(),
                ),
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
        repository.addRule(BlockingRuleKind.SENDER, VAULTED_NUMBER, nowEpochMillis = 1_000L)
        repository.addRule(BlockingRuleKind.SENDER, PUBLIC_NUMBER, nowEpochMillis = 2_000L)
        repository.addRule(BlockingRuleKind.KEYWORD, PUBLIC_KEYWORD, nowEpochMillis = 3_000L)
        repository.addRule(BlockingRuleKind.NON_NUMERIC, "", nowEpochMillis = 4_000L)
        assertEquals(
            TrustedSenderMutationResult.Success,
            repository.addTrustedSender(VAULTED_NUMBER, nowEpochMillis = 5_000L),
        )
        assertEquals(
            TrustedSenderMutationResult.Success,
            repository.addTrustedSender(PUBLIC_TRUSTED, nowEpochMillis = 6_000L),
        )
        database.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(
                threadId = 101L,
                normalizedAddressKey = VAULTED_NUMBER,
                lockedAtMillis = 1_000L,
            ),
        )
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

    private suspend fun seedSystemSyncFixtures(syncRepo: BlockingRepository) {
        syncRepo.addRule(BlockingRuleKind.SENDER, VAULTED_NUMBER, nowEpochMillis = 1_000L)
        syncRepo.addRule(BlockingRuleKind.SENDER, VAULTED_SECOND_NUMBER, nowEpochMillis = 1_500L)
        syncRepo.addRule(BlockingRuleKind.SENDER, PUBLIC_NUMBER, nowEpochMillis = 2_000L)
        assertEquals(TrustedSenderMutationResult.Success, syncRepo.addTrustedSender(VAULTED_NUMBER, nowEpochMillis = 3_000L))
        assertEquals(TrustedSenderMutationResult.Success, syncRepo.addTrustedSender(VAULTED_TRUSTED_OS_NUMBER, nowEpochMillis = 3_200L))
        assertEquals(TrustedSenderMutationResult.Success, syncRepo.addTrustedSender(PUBLIC_TRUSTED_NUMBER, nowEpochMillis = 3_500L))
        listOf(
            101L to VAULTED_NUMBER,
            102L to VAULTED_SECOND_NUMBER,
            103L to VAULTED_OS_ONLY_NUMBER,
            104L to VAULTED_TRUSTED_OS_NUMBER,
        ).forEach { (threadId, address) ->
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = threadId, normalizedAddressKey = address, lockedAtMillis = 4_000L),
            )
        }
    }

    @Test
    fun systemBlocklistSync_enforcesVaultVisibilityAcrossLockedDecoyAndUnlockedStates() =
        runTest(testDispatcher) {
            configurePrimaryAndDecoyPinsAndLock()
            val fakeSystemProvider =
                FakeSystemBlockedNumbersProvider(
                    initialEntries =
                        listOf(
                            SystemBlockedNumberEntry(originalNumber = "5550100996", e164Number = VAULTED_TRUSTED_OS_NUMBER),
                            SystemBlockedNumberEntry(originalNumber = VAULTED_OS_ONLY_NUMBER, e164Number = VAULTED_OS_ONLY_NUMBER),
                            SystemBlockedNumberEntry(originalNumber = PUBLIC_OS_ONLY_NUMBER, e164Number = PUBLIC_OS_ONLY_NUMBER),
                            SystemBlockedNumberEntry(originalNumber = PUBLIC_TRUSTED_NUMBER, e164Number = PUBLIC_TRUSTED_NUMBER),
                        ),
                )
            val syncRepo = createRepository(vaultMembershipResolver, fakeSystemProvider)
            seedSystemSyncFixtures(syncRepo)

            // Locked Vault: only public OS entry is importable; Vaulted rules never push or unblock.
            assertEquals(true to 1, syncRepo.countImportableSystemBlockedNumbers())
            val lockedResult =
                syncRepo.reconcileSystemBlockedNumbers(nowEpochMillis = 10_000L) as SystemBlocklistReconcileResult.Success
            assertEquals(1, lockedResult.importedCount)
            assertEquals(1, lockedResult.pushedCount)
            assertEquals(listOf(PUBLIC_NUMBER), fakeSystemProvider.blockedNumbers)
            assertEquals(listOf(PUBLIC_TRUSTED_NUMBER), fakeSystemProvider.unblockedNumbers)
            assertTrue(database.blockRuleDao().getAllRules().any { it.pattern == PUBLIC_OS_ONLY_NUMBER })
            assertFalse(database.blockRuleDao().getAllRules().any { it.pattern == VAULTED_OS_ONLY_NUMBER })

            // Decoy Vault: treated as locked; Vaulted entries remain excluded from sync.
            fakeSystemProvider.blockedNumbers.clear()
            fakeSystemProvider.unblockedNumbers.clear()
            assertEquals(VaultSessionMode.UNLOCKED_DECOY, vaultAuthSessionManager.unlockVaultWithPinForMode(DECOY_PIN.toCharArray()))
            assertEquals(true to 0, syncRepo.countImportableSystemBlockedNumbers())
            val decoyResult =
                syncRepo.reconcileSystemBlockedNumbers(nowEpochMillis = 11_000L) as SystemBlocklistReconcileResult.Success
            assertEquals(0, decoyResult.importedCount)
            assertEquals(0, decoyResult.pushedCount)
            assertTrue(fakeSystemProvider.blockedNumbers.isEmpty())
            assertTrue(fakeSystemProvider.unblockedNumbers.isEmpty())

            // Unlocked primary Vault: Vaulted entries participate in sync normally.
            assertTrue(vaultAuthSessionManager.unlockVaultWithPin(PRIMARY_PIN.toCharArray()))
            assertEquals(true to 1, syncRepo.countImportableSystemBlockedNumbers())
            val unlockedResult =
                syncRepo.reconcileSystemBlockedNumbers(nowEpochMillis = 12_000L) as SystemBlocklistReconcileResult.Success
            assertEquals(1, unlockedResult.importedCount)
            assertEquals(1, unlockedResult.pushedCount)
            assertEquals(listOf(VAULTED_SECOND_NUMBER), fakeSystemProvider.blockedNumbers)
            assertEquals(listOf(VAULTED_TRUSTED_OS_NUMBER), fakeSystemProvider.unblockedNumbers)
            assertTrue(database.blockRuleDao().getAllRules().any { it.pattern == VAULTED_OS_ONLY_NUMBER })
        }

    @Test
    fun systemBlocklistSync_failsClosedWhenVaultResolverThrows() =
        runTest(testDispatcher) {
            configurePrimaryAndDecoyPinsAndLock()
            seedVaultedAndPublicEntries()
            val fakeSystemProvider =
                FakeSystemBlockedNumbersProvider(
                    initialEntries =
                        listOf(
                            SystemBlockedNumberEntry(originalNumber = PUBLIC_OS_ONLY_NUMBER, e164Number = PUBLIC_OS_ONLY_NUMBER),
                            SystemBlockedNumberEntry(originalNumber = VAULTED_NUMBER, e164Number = VAULTED_NUMBER),
                        ),
                )
            val failClosedRepo = createRepository(createThrowingVaultMembershipResolver(), fakeSystemProvider)

            assertEquals(true to 0, failClosedRepo.countImportableSystemBlockedNumbers())
            val result =
                failClosedRepo.reconcileSystemBlockedNumbers(nowEpochMillis = 15_000L) as SystemBlocklistReconcileResult.Success
            assertEquals(0, result.importedCount)
            assertEquals(0, result.duplicateCount)
            assertEquals(0, result.skippedInvalidCount)
            assertEquals(0, result.pushedCount)
            assertEquals(0, result.pushFailedCount)
            assertTrue(fakeSystemProvider.blockedNumbers.isEmpty())
            assertTrue(fakeSystemProvider.unblockedNumbers.isEmpty())
            assertFalse(database.blockRuleDao().getAllRules().any { it.pattern == PUBLIC_OS_ONLY_NUMBER })
        }

    @Test
    fun trai1909HistoryAndDeletion_enforcesVaultVisibilityAcrossLockedDecoyUnlockedAndFailClosed() =
        runTest(testDispatcher) {
            configurePrimaryAndDecoyPinsAndLock()
            seedVaultedAndPublicEntries()

            assertTrue(vaultAuthSessionManager.unlockVaultWithPin(PRIMARY_PIN.toCharArray()))
            val vaultedReport =
                repository.recordReport1909Attempt(
                    senderAddress = VAULTED_NUMBER,
                    complaintExcerpt = "Private vault complaint",
                    dispatchedPayload = "Private payload",
                    result = Report1909DispatchResult.Queued,
                    nowEpochMillis = 10_000L,
                )
            vaultAuthSessionManager.lockVaultSession()
            val publicReport =
                repository.recordReport1909Attempt(
                    senderAddress = PUBLIC_NUMBER,
                    complaintExcerpt = "Public spam complaint",
                    dispatchedPayload = "Public payload",
                    result = Report1909DispatchResult.Queued,
                    nowEpochMillis = 11_000L,
                )

            // Locked Vault hides Vaulted report and blocks deleting it, while allowing public deletion.
            val lockedHistory = repository.observeReport1909History().first()
            assertEquals(listOf(publicReport.reportId), lockedHistory.map { it.reportId })
            assertFalse(repository.deleteReport1909Entry(vaultedReport.reportId))
            assertNotNull(database.trai1909ReportDao().getById(vaultedReport.reportId))
            assertTrue(repository.deleteReport1909Entry(publicReport.reportId))
            assertEquals(null, database.trai1909ReportDao().getById(publicReport.reportId))

            val publicReport2 =
                repository.recordReport1909Attempt(
                    senderAddress = PUBLIC_NUMBER,
                    complaintExcerpt = "Second public complaint",
                    dispatchedPayload = "Second public payload",
                    result = Report1909DispatchResult.Queued,
                    nowEpochMillis = 12_000L,
                )

            // Decoy mode keeps Vaulted report hidden and protected from deletion.
            assertEquals(
                VaultSessionMode.UNLOCKED_DECOY,
                vaultAuthSessionManager.unlockVaultWithPinForMode(DECOY_PIN.toCharArray()),
            )
            val decoyHistory = repository.observeReport1909History().first()
            assertEquals(listOf(publicReport2.reportId), decoyHistory.map { it.reportId })
            assertFalse(repository.deleteReport1909Entry(vaultedReport.reportId))
            assertNotNull(database.trai1909ReportDao().getById(vaultedReport.reportId))

            // FailClosed hides all reports and blocks all deletions.
            val failClosedRepo = createRepository(createThrowingVaultMembershipResolver())
            assertTrue(failClosedRepo.observeReport1909History().first().isEmpty())
            assertFalse(failClosedRepo.deleteReport1909Entry(vaultedReport.reportId))
            assertFalse(failClosedRepo.deleteReport1909Entry(publicReport2.reportId))
            assertNotNull(database.trai1909ReportDao().getById(vaultedReport.reportId))
            assertNotNull(database.trai1909ReportDao().getById(publicReport2.reportId))

            // Unlocked primary Vault exposes Vaulted report and allows deleting it.
            assertTrue(vaultAuthSessionManager.unlockVaultWithPin(PRIMARY_PIN.toCharArray()))
            val unlockedHistory = repository.observeReport1909History().first()
            assertTrue(unlockedHistory.any { it.reportId == vaultedReport.reportId })
            assertTrue(unlockedHistory.any { it.reportId == publicReport2.reportId })
            assertTrue(repository.deleteReport1909Entry(vaultedReport.reportId))
            assertEquals(null, database.trai1909ReportDao().getById(vaultedReport.reportId))
        }

    @Test
    fun trustedSenderMutations_enforcesVaultVisibilityAcrossLockedDecoyUnlockedAndFailClosed() =
        runTest(testDispatcher) {
            configurePrimaryAndDecoyPinsAndLock()
            seedVaultedAndPublicEntries()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 102L, normalizedAddressKey = VAULTED_SECOND_NUMBER, lockedAtMillis = 7_000L),
            )

            // Locked Vault: reject hidden additions identically (no Duplicate oracle) and return NotFound on hidden removal.
            assertTrue(repository.addTrustedSender(VAULTED_NUMBER, nowEpochMillis = 20_000L) is TrustedSenderMutationResult.StorageError)
            assertTrue(
                repository.addTrustedSender(VAULTED_SECOND_NUMBER, nowEpochMillis = 21_000L) is TrustedSenderMutationResult.StorageError,
            )
            assertFalse(database.trustedSenderDao().getAll().any { it.displayAddress == VAULTED_SECOND_NUMBER })
            assertEquals(TrustedSenderMutationResult.NotFound, repository.removeTrustedSender(VAULTED_NUMBER, nowEpochMillis = 22_000L))
            assertTrue(database.trustedSenderDao().getAll().any { it.displayAddress == VAULTED_NUMBER })
            assertEquals(TrustedSenderMutationResult.Success, repository.addTrustedSender(NEW_PUBLIC_TRUSTED, nowEpochMillis = 23_000L))
            assertEquals(TrustedSenderMutationResult.Success, repository.removeTrustedSender(NEW_PUBLIC_TRUSTED, nowEpochMillis = 24_000L))

            // Decoy mode: treated as locked.
            assertEquals(VaultSessionMode.UNLOCKED_DECOY, vaultAuthSessionManager.unlockVaultWithPinForMode(DECOY_PIN.toCharArray()))
            assertTrue(repository.addTrustedSender(VAULTED_NUMBER, nowEpochMillis = 25_000L) is TrustedSenderMutationResult.StorageError)
            assertEquals(TrustedSenderMutationResult.NotFound, repository.removeTrustedSender(VAULTED_NUMBER, nowEpochMillis = 26_000L))

            // FailClosed: rejects all additions without Duplicate oracle and returns NotFound on all removals.
            val failClosedRepo = createRepository(createThrowingVaultMembershipResolver())
            assertTrue(
                failClosedRepo.addTrustedSender(PUBLIC_TRUSTED, nowEpochMillis = 27_000L) is TrustedSenderMutationResult.StorageError,
            )
            assertTrue(
                failClosedRepo.addTrustedSender(NEW_PUBLIC_TRUSTED, nowEpochMillis = 28_000L) is TrustedSenderMutationResult.StorageError,
            )
            assertEquals(TrustedSenderMutationResult.NotFound, failClosedRepo.removeTrustedSender(PUBLIC_TRUSTED, nowEpochMillis = 29_000L))
            assertTrue(database.trustedSenderDao().getAll().any { it.displayAddress == PUBLIC_TRUSTED })

            // Unlocked primary Vault: Vaulted trusted sender mutations succeed normally.
            assertTrue(vaultAuthSessionManager.unlockVaultWithPin(PRIMARY_PIN.toCharArray()))
            assertEquals(TrustedSenderMutationResult.Duplicate, repository.addTrustedSender(VAULTED_NUMBER, nowEpochMillis = 30_000L))
            assertEquals(TrustedSenderMutationResult.Success, repository.removeTrustedSender(VAULTED_NUMBER, nowEpochMillis = 31_000L))
            assertFalse(database.trustedSenderDao().getAll().any { it.displayAddress == VAULTED_NUMBER })
            assertEquals(
                TrustedSenderMutationResult.Success,
                repository.addTrustedSender(VAULTED_SECOND_NUMBER, nowEpochMillis = 32_000L),
            )
            assertTrue(database.trustedSenderDao().getAll().any { it.displayAddress == VAULTED_SECOND_NUMBER })
        }

    private class FakeSystemBlockedNumbersProvider(
        initialEntries: List<SystemBlockedNumberEntry>,
    ) : SystemBlockedNumbersProvider {
        val entries: MutableList<SystemBlockedNumberEntry> = initialEntries.toMutableList()
        val blockedNumbers: MutableList<String> = mutableListOf()
        val unblockedNumbers: MutableList<String> = mutableListOf()

        override fun isAvailable(): Boolean = true

        override fun unavailableReason(): SystemBlocklistUnavailableReason? = null

        override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult = SystemBlocklistReadResult.Success(entries.toList())

        override suspend fun blockNumber(number: String): SystemBlocklistWriteResult {
            blockedNumbers += number
            entries += SystemBlockedNumberEntry(originalNumber = number, e164Number = number)
            return SystemBlocklistWriteResult.Applied
        }

        override suspend fun unblockNumber(number: String): SystemBlocklistWriteResult {
            unblockedNumbers += number
            entries.removeAll { it.originalNumber == number || it.e164Number == number }
            return SystemBlocklistWriteResult.Applied
        }
    }

    companion object {
        private const val TEST_PBKDF2_ITERATIONS = 1_000
        private const val PRIMARY_PIN = "246810"
        private const val DECOY_PIN = "135790"
        private const val VAULTED_NUMBER = "+15550100999"
        private const val VAULTED_SECOND_NUMBER = "+15550100998"
        private const val VAULTED_OS_ONLY_NUMBER = "+15550100997"
        private const val VAULTED_TRUSTED_OS_NUMBER = "+15550100996"
        private const val PUBLIC_NUMBER = "+15550100111"
        private const val PUBLIC_OS_ONLY_NUMBER = "+15550100112"
        private const val PUBLIC_TRUSTED_NUMBER = "+15550100113"
        private const val NEW_PUBLIC_NUMBER = "+15550100222"
        private const val PUBLIC_KEYWORD = "instant loan"
        private const val PUBLIC_TRUSTED = "HDFCBK"
        private const val NEW_PUBLIC_TRUSTED = "ICICIB"
    }
}
