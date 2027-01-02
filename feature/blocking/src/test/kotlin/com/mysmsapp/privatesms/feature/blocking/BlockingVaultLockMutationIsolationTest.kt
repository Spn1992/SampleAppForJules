package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumberEntry
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistReadResult
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistSyncCoordinator
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistUnavailableReason
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistWriteResult
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BlockingVaultLockMutationIsolationTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultAuthSessionManager: VaultAuthSessionManager
    private lateinit var vaultMembershipResolver: VaultMembershipResolver
    private lateinit var fakeSystemProvider: FakeSystemBlockedNumbersProvider
    private lateinit var stateMachine: VaultTrashStateMachine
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
        fakeSystemProvider = FakeSystemBlockedNumbersProvider()
        stateMachine = mockk(relaxed = true)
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
            vaultTrashStateMachine = stateMachine,
            trustedSenderDao = database.trustedSenderDao(),
            database = database,
            scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
            systemBlockedNumbersProvider = fakeSystemProvider,
            systemBlocklistSyncCoordinator =
                SystemBlocklistSyncCoordinator(
                    systemBlockedNumbersProvider = fakeSystemProvider,
                    appMetadataDao = database.appMetadataDao(),
                    blockRuleDao = database.blockRuleDao(),
                ),
            vaultAuthSessionManager = vaultAuthSessionManager,
            vaultMembershipResolver = resolver,
        )

    private fun createViewModel(
        repo: BlockingRepository = repository,
        previewDebounceMillis: Long = 0L,
    ): BlockingViewModel =
        BlockingViewModel(
            repository = repo,
            report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = testDispatcher,
            computeDispatcher = testDispatcher,
            previewDebounceMillis = previewDebounceMillis,
            vaultAuthSessionManager = vaultAuthSessionManager,
        )

    private suspend fun configurePinsAndUnlockPrimary() {
        vaultAuthSessionManager.awaitHydration()
        vaultAuthSessionManager.configureVaultPin(PRIMARY_PIN.toCharArray())
        vaultAuthSessionManager.configureDecoyVaultPin(DECOY_PIN.toCharArray())
        assertTrue(vaultAuthSessionManager.unlockVaultWithPin(PRIMARY_PIN.toCharArray()))
        repository.setSystemBlocklistSyncEnabled(true)
    }

    private suspend fun seedVaultedThread(address: String = VAULTED_NUMBER) {
        database.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(
                threadId = 101L,
                normalizedAddressKey = address,
                lockedAtMillis = 1_000L,
            ),
        )
    }

    private suspend fun seedMessage(
        providerId: Long,
        sender: String,
        storageState: MessageStorageState,
    ): Long {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms:$providerId",
                    senderAddress = sender,
                    previewBody = "Body for $providerId",
                    timestampEpochMillis = 5_000L + providerId,
                    simSlot = 0,
                    category = SmsCategory.SPAM.name,
                    createdAt = 5_000L + providerId,
                    updatedAt = 5_000L + providerId,
                ),
            ),
        )
        return database.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = if (storageState == MessageStorageState.VAULT_OWNED) 101L else 202L,
                address = sender,
                protocol = MessageProtocol.SMS,
                providerMessageId = providerId,
                storageState = storageState,
                timestampMillis = 5_000L + providerId,
                isRead = false,
                displayTitle = sender,
                previewSummary = "Body for $providerId",
                createdAtMillis = 5_000L + providerId,
                updatedAtMillis = 5_000L + providerId,
            ),
        )
    }

    private fun createThrowingResolver(): VaultMembershipResolver {
        val throwingDao =
            Proxy.newProxyInstance(
                VaultTrashDao::class.java.classLoader,
                arrayOf(VaultTrashDao::class.java),
            ) { _, method, _ ->
                if (method.name == "toString") {
                    "ThrowingVaultTrashDao"
                } else {
                    throw IllegalStateException("Simulated failure in ${method.name}")
                }
            } as VaultTrashDao
        return VaultMembershipResolver(
            vaultTrashDao = throwingDao,
            appMetadataDao = database.appMetadataDao(),
        )
    }

    @Test
    fun deleteQuarantinedMessages_excludesVaultOwnedRowsAndDerivedPassbookWhenLockedDecoyOrFailClosed() =
        runTest(testDispatcher) {
            configurePinsAndUnlockPrimary()
            seedVaultedThread()
            val vaultedMetaId = seedMessage(501L, VAULTED_NUMBER, MessageStorageState.VAULT_OWNED)
            val publicMetaId = seedMessage(502L, PUBLIC_NUMBER, MessageStorageState.PROVIDER_BACKED)
            vaultAuthSessionManager.lockVaultSession()

            val trashResult = repository.deleteQuarantinedMessages(listOf("sms:501", "sms:502"))
            assertEquals(1, trashResult.affectedCount)
            assertEquals(1, trashResult.movedToRecycleBinCount)
            coVerify(exactly = 1) { stateMachine.moveToTrash(listOf(publicMetaId)) }
            coVerify(exactly = 0) { stateMachine.moveToTrash(match { vaultedMetaId in it }) }
            assertNotNull(database.passbookDao().getSmsById("sms:501"))
            assertNull(database.passbookDao().getSmsById("sms:502"))

            assertEquals(
                VaultSessionMode.UNLOCKED_DECOY,
                vaultAuthSessionManager.unlockVaultWithPinForMode(DECOY_PIN.toCharArray()),
            )
            val decoyPurge =
                repository.deleteQuarantinedMessage(
                    smsId = "sms:501",
                    mode = QuarantineBatchDeleteMode.DELETE_PERMANENTLY,
                )
            assertEquals(0, decoyPurge.affectedCount)
            coVerify(exactly = 0) { stateMachine.purgeVaultMessagesPermanently(any()) }
            assertNotNull(database.passbookDao().getSmsById("sms:501"))

            val failClosedRepo = createRepository(createThrowingResolver())
            val failClosedPurge =
                failClosedRepo.deleteQuarantinedMessage(
                    smsId = "sms:501",
                    mode = QuarantineBatchDeleteMode.DELETE_PERMANENTLY,
                )
            assertEquals(0, failClosedPurge.affectedCount)
            coVerify(exactly = 0) { stateMachine.purgeVaultMessagesPermanently(any()) }
            assertNotNull(database.passbookDao().getSmsById("sms:501"))
        }

    @Test
    fun restoreQuarantinedMessages_skipsVaultedItemsAndVaultedSenderRulesWhenLockedOrDecoy() =
        runTest(testDispatcher) {
            configurePinsAndUnlockPrimary()
            val vaultedRule = repository.addRule(BlockingRuleKind.SENDER, VAULTED_NUMBER, 1_000L)
            val publicRule = repository.addRule(BlockingRuleKind.SENDER, PUBLIC_NUMBER, 2_000L)
            seedVaultedThread()
            seedMessage(601L, VAULTED_NUMBER, MessageStorageState.VAULT_OWNED)
            seedMessage(602L, PUBLIC_NUMBER, MessageStorageState.PROVIDER_BACKED)
            fakeSystemProvider.clearRecorded()
            vaultAuthSessionManager.lockVaultSession()

            val vaultedItem =
                QuarantinedMessageItem(
                    smsId = "sms:601",
                    senderAddress = VAULTED_NUMBER,
                    body = "Secret",
                    timestampEpochMillis = 5_601L,
                    reason = QuarantineReason.BlockedRule(vaultedRule.ruleId, vaultedRule.type, VAULTED_NUMBER),
                )
            val publicItem =
                QuarantinedMessageItem(
                    smsId = "sms:602",
                    senderAddress = PUBLIC_NUMBER,
                    body = "Public",
                    timestampEpochMillis = 5_602L,
                    reason = QuarantineReason.BlockedRule(publicRule.ruleId, publicRule.type, PUBLIC_NUMBER),
                )

            repository.restoreQuarantinedMessage(vaultedItem, nowEpochMillis = 10_000L)
            assertNotNull(database.blockRuleDao().getRuleById(vaultedRule.ruleId))
            assertTrue(fakeSystemProvider.unblockedNumbers.isEmpty())
            assertEquals(SmsCategory.SPAM.name, database.passbookDao().getSmsById("sms:601")?.category)

            val batch = repository.restoreQuarantinedMessages(listOf(vaultedItem, publicItem), nowEpochMillis = 11_000L)
            assertEquals(1, batch.restoredCount)
            assertNotNull(database.blockRuleDao().getRuleById(vaultedRule.ruleId))
            assertNull(database.blockRuleDao().getRuleById(publicRule.ruleId))
            assertEquals(listOf(PUBLIC_NUMBER), fakeSystemProvider.unblockedNumbers)
        }

    @Test
    fun ruleMutationsAndReport1909_blockVaultedWritesPreventProbingAndNeverLeakEntitiesOrSystemWrites() =
        runTest(testDispatcher) {
            configurePinsAndUnlockPrimary()
            val vaultedRule = repository.addRule(BlockingRuleKind.SENDER, VAULTED_NUMBER, 1_000L)
            val publicRule = repository.addRule(BlockingRuleKind.SENDER, PUBLIC_NUMBER, 2_000L)
            seedVaultedThread()
            fakeSystemProvider.clearRecorded()
            vaultAuthSessionManager.lockVaultSession()

            assertThrowsIllegalState { repository.addRule(BlockingRuleKind.SENDER, VAULTED_NUMBER, 3_000L) }
            assertThrowsIllegalState {
                repository.recordReport1909Attempt(
                    senderAddress = VAULTED_NUMBER,
                    complaintExcerpt = "Hidden",
                    dispatchedPayload = "Payload",
                    result = Report1909DispatchResult.Queued,
                )
            }
            assertThrowsIllegalState {
                repository.updateRule(publicRule.ruleId, BlockingRuleKind.SENDER, VAULTED_NUMBER, 4_000L)
            }
            assertThrowsIllegalArgumentNotDuplicate {
                repository.updateRule(vaultedRule.ruleId, BlockingRuleKind.SENDER, NEW_PUBLIC_NUMBER, 5_000L)
            }

            assertFalse(repository.setRuleEnabled(vaultedRule.ruleId, enabled = false, nowEpochMillis = 6_000L))
            assertEquals(0, repository.setRulesEnabled(listOf(vaultedRule.ruleId), enabled = false, 7_000L).updatedCount)
            val blockResult = repository.blockQuarantinedSenders(listOf(VAULTED_NUMBER), 8_000L)
            assertEquals(0, blockResult.blockedCount + blockResult.reEnabledCount + blockResult.alreadyBlockedCount)
            val rollbackResult =
                repository.rollbackBlockedSenders(
                    createdRuleIds = listOf(vaultedRule.ruleId),
                    reEnabledRuleIds = emptyList(),
                    removedTrustedSenders = listOf(VAULTED_NUMBER),
                )
            assertEquals(0, rollbackResult.deletedRuleCount + rollbackResult.restoredTrustedSenderCount)

            repository.removeRule(vaultedRule.ruleId)
            val removed = repository.removeRules(listOf(vaultedRule.ruleId, publicRule.ruleId))
            assertEquals(listOf(publicRule.ruleId), removed.deletedRules.map { it.ruleId })
            assertNotNull(database.blockRuleDao().getRuleById(vaultedRule.ruleId))

            val vaultedEntity = requireNotNull(database.blockRuleDao().getRuleById(vaultedRule.ruleId))
            assertEquals(0, repository.restoreDeletedRules(listOf(vaultedEntity), 9_000L).restoredCount)
            assertFalse(VAULTED_NUMBER in fakeSystemProvider.blockedNumbers)
            assertFalse(VAULTED_NUMBER in fakeSystemProvider.unblockedNumbers)
        }

    @Test
    fun applyBlocklistImport_neverMirrorsVaultedNumericSenderRulesToSystemWhileLocked() =
        runTest(testDispatcher) {
            configurePinsAndUnlockPrimary()
            repository.addRule(BlockingRuleKind.SENDER, VAULTED_NUMBER, 1_000L)
            repository.addRule(BlockingRuleKind.SENDER, PUBLIC_NUMBER, 2_000L)
            seedVaultedThread()
            fakeSystemProvider.clearRecorded()
            vaultAuthSessionManager.lockVaultSession()

            val importJson =
                BlocklistTransferCodec.encodeToJson(
                    rules =
                        listOf(
                            BlockRuleItem(
                                ruleId = "imp-1",
                                type = BlockingRuleKind.SENDER.legacyType,
                                pattern = NEW_PUBLIC_NUMBER,
                                createdAtEpochMillis = 3_000L,
                                kind = BlockingRuleKind.SENDER,
                            ),
                        ),
                    trustedSenders = emptyList(),
                    exportedAtEpochMillis = 4_000L,
                )
            val parsed =
                (
                    BlocklistTransferCodec.parseStream(
                        ByteArrayInputStream(importJson.toByteArray(Charsets.UTF_8)),
                        fileNameHint = "import.json",
                    ) as BlocklistParseResult.Success
                ).parsed

            repository.applyBlocklistImport(parsed, BlocklistImportMode.REPLACE, nowEpochMillis = 5_000L)

            assertEquals(listOf(NEW_PUBLIC_NUMBER), fakeSystemProvider.blockedNumbers)
            assertEquals(listOf(PUBLIC_NUMBER), fakeSystemProvider.unblockedNumbers)
            assertFalse(VAULTED_NUMBER in fakeSystemProvider.blockedNumbers)
            assertFalse(VAULTED_NUMBER in fakeSystemProvider.unblockedNumbers)
        }

    @Test
    fun blockingViewModel_clearsUndoOverlaysSelectionAndPreviewJobWhenVaultLocksOrEntersDecoy() =
        runTest(testDispatcher) {
            configurePinsAndUnlockPrimary()
            val rule = repository.addRule(BlockingRuleKind.SENDER, VAULTED_NUMBER, 1_000L)
            val viewModel = createViewModel(previewDebounceMillis = 500L)
            try {
                advanceUntilIdle()
                viewModel.enterRuleSelectionMode()
                viewModel.toggleRuleSelection(rule.ruleId)
                viewModel.openEditRuleDialog(rule)
                viewModel.onDraftPatternChanged("+15550100888")
                advanceTimeBy(100L)

                vaultAuthSessionManager.lockVaultSession()
                advanceUntilIdle()

                val lockedState = viewModel.uiState.value
                assertEquals(BlockingOverlayState.None, lockedState.activeOverlay)
                assertTrue(lockedState.selectedRuleIds.isEmpty())
                assertFalse(lockedState.isRuleSelectionMode)
                assertNull(lockedState.pendingBulkDeleteRulesUndo)
                assertNull(lockedState.pendingSenderBlockUndo)
                assertNull(lockedState.pendingStarterPackUndo)

                assertTrue(vaultAuthSessionManager.unlockVaultWithPin(PRIMARY_PIN.toCharArray()))
                advanceUntilIdle()
                viewModel.removeRule(rule.ruleId)
                advanceUntilIdle()
                assertNotNull(viewModel.uiState.value.pendingBulkDeleteRulesUndo)

                viewModel.openReport1909Dialog(senderAddress = VAULTED_NUMBER, messageExcerpt = "Secret")
                assertEquals(
                    VaultSessionMode.UNLOCKED_DECOY,
                    vaultAuthSessionManager.unlockVaultWithPinForMode(DECOY_PIN.toCharArray()),
                )
                advanceUntilIdle()

                val decoyState = viewModel.uiState.value
                assertEquals(BlockingOverlayState.None, decoyState.activeOverlay)
                assertNull(decoyState.pendingBulkDeleteRulesUndo)
                assertNull(decoyState.activeBulkDeleteRulesUndo)
            } finally {
                viewModel.viewModelScope.cancel()
                advanceUntilIdle()
            }
        }

    private suspend fun assertThrowsIllegalState(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected IllegalStateException")
        } catch (_: IllegalStateException) {
            // Expected.
        }
    }

    private suspend fun assertThrowsIllegalArgumentNotDuplicate(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (error: DuplicateBlockRuleException) {
            fail("Must not leak DuplicateBlockRuleException: ${error.message}")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    private class FakeSystemBlockedNumbersProvider : SystemBlockedNumbersProvider {
        val blockedNumbers: MutableList<String> = mutableListOf()
        val unblockedNumbers: MutableList<String> = mutableListOf()

        fun clearRecorded() {
            blockedNumbers.clear()
            unblockedNumbers.clear()
        }

        override fun isAvailable(): Boolean = true

        override fun unavailableReason(): SystemBlocklistUnavailableReason? = null

        override suspend fun queryBlockedNumbers(): SystemBlocklistReadResult =
            SystemBlocklistReadResult.Success(emptyList<SystemBlockedNumberEntry>())

        override suspend fun blockNumber(number: String): SystemBlocklistWriteResult {
            blockedNumbers += number
            return SystemBlocklistWriteResult.Applied
        }

        override suspend fun unblockNumber(number: String): SystemBlocklistWriteResult {
            unblockedNumbers += number
            return SystemBlocklistWriteResult.Applied
        }
    }

    companion object {
        private const val TEST_PBKDF2_ITERATIONS = 1_000
        private const val PRIMARY_PIN = "246810"
        private const val DECOY_PIN = "135790"
        private const val VAULTED_NUMBER = "+15550100999"
        private const val PUBLIC_NUMBER = "+15550100111"
        private const val NEW_PUBLIC_NUMBER = "+15550100222"
    }
}
