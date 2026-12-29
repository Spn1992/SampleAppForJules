package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleRepository
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Suppress("LongMethod")
class PassbookCustomSmsDiagnosticsAndRuleSyncTest {
    private val viewModelTeardown = PassbookViewModelTeardownTracker()
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `diagnostics and rule mutations make zero getAllMessagesSnapshot calls, exclude Vault and Trash, and avoid extra cache clears`() =
        runBlocking {
            val baseTime = 1_763_000_000_000L
            database.passbookDao().upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms:1",
                        senderAddress = "VM-LOCALB-S",
                        previewBody = "A/c 4321 settled 1200.00 at Local Mart",
                        timestampEpochMillis = baseTime + 1_000L,
                        simSlot = 0,
                        category = "TRANSACTIONS",
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:2",
                        senderAddress = "VM-VAULTT-S",
                        previewBody = "A/c 9999 settled 5000.00 at Secret Vault",
                        timestampEpochMillis = baseTime + 2_000L,
                        simSlot = 0,
                        category = "PERSONAL",
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:3",
                        senderAddress = "VM-TRASHT-S",
                        previewBody = "A/c 8888 settled 4000.00 at Trash Shop",
                        timestampEpochMillis = baseTime + 3_000L,
                        simSlot = 0,
                        category = "PERSONAL",
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:4",
                        senderAddress = "+91 98765 33333",
                        previewBody = "A/c 7777 settled 3000.00 at Vaulted Thread",
                        timestampEpochMillis = baseTime + 4_000L,
                        simSlot = 0,
                        category = "PERSONAL",
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:5",
                        senderAddress = "+91 98765 44444",
                        previewBody = "A/c 6666 settled 2000.00 at PreReg Vault",
                        timestampEpochMillis = baseTime + 5_000L,
                        simSlot = 0,
                        category = "PERSONAL",
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    ),
                ),
            )
            val vaultMetaId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 2L,
                        address = "VM-VAULTT-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 2L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = baseTime,
                        isRead = true,
                        displayTitle = "VM-VAULTT-S",
                        previewSummary = "vault",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            database.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = vaultMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 2L,
                    suppressedProviderUri = "content://sms/2",
                    envelopeFingerprint = "fp-2",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = baseTime,
                ),
            )
            val trashMetaId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 3L,
                        address = "VM-TRASHT-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 3L,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = baseTime,
                        isRead = true,
                        displayTitle = "VM-TRASHT-S",
                        previewSummary = "trash",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            database.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = trashMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 3L,
                    suppressedProviderUri = "content://sms/3",
                    envelopeFingerprint = "fp-3",
                    ownershipState = MessageStorageState.TRASH_OWNED,
                    createdAtMillis = baseTime,
                ),
            )
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 91L,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize("+91 98765 33333"),
                    lockedAtMillis = baseTime,
                ),
            )
            VaultPreRegisteredContactsStore(database.appMetadataDao()).registerContact(
                rawAddress = "+91 98765 44444",
                displayName = "PreReg Contact",
                nowMillis = baseTime,
            )

            val delegate = database.passbookDao()
            var getAllCalls = 0
            val recentLimits = mutableListOf<Int>()
            val spyDao =
                object : PassbookDao by delegate {
                    override suspend fun getAllMessagesSnapshot(): List<SmsMessageMetaEntity> {
                        getAllCalls += 1
                        return delegate.getAllMessagesSnapshot()
                    }

                    override suspend fun getRecentMessagesSnapshot(limit: Int): List<SmsMessageMetaEntity> {
                        recentLimits += limit
                        return delegate.getRecentMessagesSnapshot(limit)
                    }
                }
            var clearCacheCalls = 0
            val spyEngine =
                object : PassbookLedgerEngine() {
                    override fun clearExtractionCache() {
                        clearCacheCalls += 1
                        super.clearExtractionCache()
                    }
                }
            val vaultResolver =
                VaultMembershipResolver(
                    vaultTrashDao = database.vaultTrashDao(),
                    appMetadataDao = database.appMetadataDao(),
                )
            val passbookRepo =
                OfflinePassbookRepository(
                    dao = spyDao,
                    vaultMembershipResolver = vaultResolver,
                )
            val scopedRepo =
                ScopedInboxRepository(
                    database = database,
                    passbookLedgerEngine = spyEngine,
                    passbookRepository = passbookRepo,
                    vaultMembershipResolver = vaultResolver,
                )
            val ruleRepo =
                CustomSmsParserRuleRepository(
                    dao = database.customSmsParserRuleDao(),
                    ledgerEngine = spyEngine,
                    scopedInboxRepository = scopedRepo,
                )

            val viewModel =
                PassbookViewModel(
                    engine = spyEngine,
                    initialReferenceTimeMillis = baseTime + 10_000L,
                    repository = passbookRepo,
                    customSmsParserRuleRepository = ruleRepo,
                    financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                    defaultDispatcher = Dispatchers.Default,
                    ioDispatcher = Dispatchers.IO,
                ).also(viewModelTeardown::track)

            // 1. Refresh diagnostics
            viewModel.refreshCustomSmsDiagnostics()
            val afterRefresh =
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        !it.isLoadingCustomSmsDiagnostics && it.recentLocalSmsForTester.isNotEmpty()
                    }
                }
            assertEquals(0, getAllCalls)
            assertEquals(listOf(PassbookLedgerEngine.DEFAULT_UNCAPTURED_SCAN_WINDOW), recentLimits)
            assertEquals(listOf("sms:1"), afterRefresh.recentLocalSmsForTester.map { it.smsId })
            assertEquals(listOf("LOCALB"), afterRefresh.uncapturedSenderGroups.map { it.senderKey })

            // 2. Save rule -> clears cache once, Room Flow observeCustomSmsParserRules does NOT clear again
            clearCacheCalls = 0
            val rule =
                CustomSmsParserRule(
                    ruleId = "rule-localb",
                    senderPattern = "LOCALB",
                    senderMatchMode = CustomSmsSenderMatchMode.SUBSTRING,
                    debitKeywords = listOf("settled"),
                    accountKind = AccountKind.BANK_ACCOUNT,
                    enabled = true,
                )
            viewModel.saveCustomSmsParserRule(rule)
            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    state.customSmsParserRules.any { it.ruleId == "rule-localb" } &&
                        !state.isLoadingCustomSmsDiagnostics
                }
            }
            assertEquals(0, getAllCalls)
            assertEquals(
                "Saving a rule + Room Flow emission must clear extractionCache only once",
                1,
                clearCacheCalls,
            )

            // 3. Toggle rule
            viewModel.toggleCustomSmsParserRule("rule-localb", enabled = false)
            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    state.customSmsParserRules.any { it.ruleId == "rule-localb" && !it.enabled } &&
                        !state.isLoadingCustomSmsDiagnostics
                }
            }
            assertEquals(0, getAllCalls)

            // 4. Delete rule
            viewModel.deleteCustomSmsParserRule("rule-localb")
            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    state.customSmsParserRules.none { it.ruleId == "rule-localb" } &&
                        !state.isLoadingCustomSmsDiagnostics
                }
            }
            assertEquals(0, getAllCalls)
            assertTrue(recentLimits.all { it == PassbookLedgerEngine.DEFAULT_UNCAPTURED_SCAN_WINDOW })
            assertFalse(afterRefresh.recentLocalSmsForTester.any { it.smsId in setOf("sms:2", "sms:3", "sms:4", "sms:5") })
        }
}
