package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.PassbookCleanupHook
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN12QuarantineSearchAndBulkActionsTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private class FakeTelephonyProviderGateway : TelephonyProviderGateway {
        val smsMap = LinkedHashMap<Long, SmsEnvelope>()
        val deletedSmsIds = mutableListOf<Long>()

        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = smsMap[providerSmsId]

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = null

        override fun openMmsPartInputStream(partId: Long): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun listAllSmsEnvelopes(): List<SmsEnvelope> = smsMap.values.toList()

        override fun listAllMmsRecords(): List<ProviderMmsRecord> = emptyList()

        override fun deleteSms(providerSmsId: Long): Boolean {
            deletedSmsIds += providerSmsId
            return smsMap.remove(providerSmsId) != null
        }

        override fun deleteMms(providerPduId: Long): Boolean = true

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
            smsMap[envelope.originalProviderId] = envelope
            return InsertedProviderMessage(
                providerId = envelope.originalProviderId,
                threadId = envelope.originalThreadId,
                providerUri = canonicalUri(MessageProtocol.SMS, envelope.originalProviderId),
            )
        }

        override fun insertMms(
            envelope: MmsEnvelope,
            writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
        ): InsertedProviderMessage = throw UnsupportedOperationException("Not used in test")

        override fun canonicalUri(
            protocol: MessageProtocol,
            providerId: Long,
        ): String =
            when (protocol) {
                MessageProtocol.SMS -> "content://sms/$providerId"
                MessageProtocol.MMS -> "content://mms/$providerId"
            }
    }

    private fun fakeContactsResolver(savedNumbers: Set<String> = emptySet()): ContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = true

            override fun lookupByPhoneNumber(address: String): ContactSummary? =
                if (address in savedNumbers) {
                    ContactSummary(displayName = "Saved", phoneNumber = address)
                } else {
                    null
                }

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = emptyList()

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
        }

    @Suppress("LongParameterList")
    private suspend fun seedProviderBackedSms(
        providerGateway: FakeTelephonyProviderGateway,
        providerId: Long,
        sender: String,
        body: String,
        category: SmsCategory = SmsCategory.SPAM,
        timestampMillis: Long = 1_740_000_000_000L,
    ): Long {
        val smsId = "sms:$providerId"
        providerGateway.smsMap[providerId] =
            SmsEnvelope(
                originalProviderId = providerId,
                originalThreadId = 10L,
                address = sender,
                body = body,
                dateMillis = timestampMillis,
                dateSentMillis = timestampMillis,
                smsType = 1,
                read = false,
                seen = false,
            )
        val metaId =
            database.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 10L,
                    address = sender,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMillis,
                    isRead = false,
                    displayTitle = sender,
                    previewSummary = body,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = sender,
                    previewBody = body,
                    timestampEpochMillis = timestampMillis,
                    simSlot = 0,
                    category = category.name,
                    createdAt = timestampMillis,
                    updatedAt = timestampMillis,
                ),
            ),
        )
        return metaId
    }

    private fun createStateMachine(providerGateway: FakeTelephonyProviderGateway): VaultTrashStateMachine =
        VaultTrashStateMachine(
            dao = database.vaultTrashDao(),
            providerGateway = providerGateway,
            attachmentCrypto = mockk<TinkStreamingAttachmentCrypto>(relaxed = true),
            passbookCleanupHook =
                PassbookCleanupHook { ids ->
                    database.passbookDao().deleteMessagesAndDerivedByIds(ids)
                },
        )

    @Suppress("LongMethod")
    private suspend fun seedRichQuarantineFixture(providerGateway: FakeTelephonyProviderGateway? = null) {
        val now = 1_740_000_000_000L
        database.blockRuleDao().upsertRule(
            BlockRuleEntity(
                ruleId = "rule-sender-blocked",
                ruleType = BlockRuleType.SENDER.name,
                pattern = "+919900112233",
                normalizedPattern = "+919900112233",
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
        database.blockRuleDao().upsertRule(
            BlockRuleEntity(
                ruleId = "rule-keyword-casino",
                ruleType = BlockRuleType.KEYWORD.name,
                pattern = "jackpot",
                normalizedPattern = "jackpot",
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
        if (providerGateway != null) {
            seedProviderBackedSms(
                providerGateway = providerGateway,
                providerId = 101L,
                sender = "VM-LOANAD-P",
                body = "Instant pre-approved loan offer",
                category = SmsCategory.SPAM,
                timestampMillis = now + 4_000L,
            )
            seedProviderBackedSms(
                providerGateway = providerGateway,
                providerId = 102L,
                sender = "+919900112233",
                body = "Your OTP is 448821 for bank login",
                category = SmsCategory.PERSONAL,
                timestampMillis = now + 3_000L,
            )
            seedProviderBackedSms(
                providerGateway = providerGateway,
                providerId = 103L,
                sender = "AX-PLAYWIN",
                body = "Spin now to claim mega jackpot prize",
                category = SmsCategory.PERSONAL,
                timestampMillis = now + 2_000L,
            )
            seedProviderBackedSms(
                providerGateway = providerGateway,
                providerId = 104L,
                sender = "+919811122233",
                body = "Courier parcel arriving today",
                category = SmsCategory.PERSONAL,
                timestampMillis = now + 1_000L,
            )
        } else {
            database.passbookDao().upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms:101",
                        senderAddress = "VM-LOANAD-P",
                        previewBody = "Instant pre-approved loan offer",
                        timestampEpochMillis = now + 4_000L,
                        simSlot = 0,
                        category = SmsCategory.SPAM.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:102",
                        senderAddress = "+919900112233",
                        previewBody = "Your OTP is 448821 for bank login",
                        timestampEpochMillis = now + 3_000L,
                        simSlot = 0,
                        category = SmsCategory.PERSONAL.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:103",
                        senderAddress = "AX-PLAYWIN",
                        previewBody = "Spin now to claim mega jackpot prize",
                        timestampEpochMillis = now + 2_000L,
                        simSlot = 0,
                        category = SmsCategory.PERSONAL.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:104",
                        senderAddress = "+919811122233",
                        previewBody = "Courier parcel arriving today",
                        timestampEpochMillis = now + 1_000L,
                        simSlot = 0,
                        category = SmsCategory.PERSONAL.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                ),
            )
        }
    }

    private fun createRepository(
        dispatcher: CoroutineDispatcher,
        providerGateway: FakeTelephonyProviderGateway? = null,
    ): BlockingRepository =
        BlockingRepository(
            blockRuleDao = database.blockRuleDao(),
            passbookDao = database.passbookDao(),
            singleMessageOverrideDao = database.singleMessageOverrideDao(),
            blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
            appMetadataDao = database.appMetadataDao(),
            vaultTrashDao = database.vaultTrashDao(),
            vaultTrashStateMachine = providerGateway?.let { createStateMachine(it) },
            contactsResolver = fakeContactsResolver(savedNumbers = emptySet()),
            scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
        )

    @Test
    fun repository_batchRestore_preservesOverrideAndSenderRuleCleanupSemantics() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            seedRichQuarantineFixture()
            val repository = createRepository(dispatcher)
            repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)

            val quarantined = repository.observeQuarantinedMessages().first()
            assertEquals(setOf("sms:101", "sms:102", "sms:103", "sms:104"), quarantined.map { it.smsId }.toSet())

            val toRestore = quarantined.filter { it.smsId in setOf("sms:102", "sms:103") }
            val result = repository.restoreQuarantinedMessages(toRestore)

            assertEquals(2, result.restoredCount)
            assertEquals(setOf(BlockingRuleKind.KEYWORD), result.preservedBroadRuleKinds)

            val overrides = database.singleMessageOverrideDao().getAllOverrides().associateBy { it.messageId }
            assertEquals(SmsCategory.PERSONAL.name, overrides["sms:102"]?.targetCategory)
            assertEquals(SmsCategory.PERSONAL.name, overrides["sms:103"]?.targetCategory)
            assertNull(overrides["sms:101"])

            // Sender rule removed; keyword rule preserved
            val remainingRuleIds =
                database
                    .blockRuleDao()
                    .getAllRules()
                    .map { it.ruleId }
                    .toSet()
            assertFalse("rule-sender-blocked" in remainingRuleIds)
            assertTrue("rule-keyword-casino" in remainingRuleIds)

            // Unselected messages remain quarantined
            val remainingQuarantined =
                repository
                    .observeQuarantinedMessages()
                    .first()
                    .map { it.smsId }
                    .toSet()
            assertEquals(setOf("sms:101", "sms:104"), remainingQuarantined)
        }

    @Test
    fun repository_batchDelete_moveToRecycleBinIsRecoverableAndPermanentDeletePurgesOnlyTargets() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            val gateway = FakeTelephonyProviderGateway()
            seedRichQuarantineFixture(providerGateway = gateway)
            val repository = createRepository(dispatcher, providerGateway = gateway)
            repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)

            // 1. Safe default: MOVE_TO_RECYCLE_BIN for sms:101 and sms:104
            val moveResult =
                repository.deleteQuarantinedMessages(
                    smsIds = listOf("sms:101", "sms:104"),
                    mode = QuarantineBatchDeleteMode.MOVE_TO_RECYCLE_BIN,
                )
            assertEquals(2, moveResult.affectedCount)
            assertEquals(2, moveResult.movedToRecycleBinCount)
            assertEquals(0, moveResult.permanentlyDeletedCount)

            val trashedMetas = database.vaultTrashDao().getMessagesByState(MessageStorageState.TRASH_OWNED)
            assertEquals(setOf("VM-LOANAD-P", "+919811122233"), trashedMetas.map { it.address }.toSet())
            assertNull(database.passbookDao().getSmsById("sms:101"))
            assertNull(database.passbookDao().getSmsById("sms:104"))
            // Unselected messages remain untouched
            assertNotNull(database.passbookDao().getSmsById("sms:102"))
            assertNotNull(database.passbookDao().getSmsById("sms:103"))
            assertTrue(gateway.smsMap.containsKey(102L))
            assertTrue(gateway.smsMap.containsKey(103L))

            // 2. Explicit permanent delete for sms:102
            val permResult =
                repository.deleteQuarantinedMessages(
                    smsIds = listOf("sms:102"),
                    mode = QuarantineBatchDeleteMode.DELETE_PERMANENTLY,
                )
            assertEquals(1, permResult.affectedCount)
            assertEquals(1, permResult.permanentlyDeletedCount)
            assertNull(database.passbookDao().getSmsById("sms:102"))
            assertFalse(gateway.smsMap.containsKey(102L))
            // sms:103 is still untouched, and trashed items remain in Recycle Bin
            assertNotNull(database.passbookDao().getSmsById("sms:103"))
            assertEquals(2, database.vaultTrashDao().getMessagesByState(MessageStorageState.TRASH_OWNED).size)
        }

    @Suppress("LongMethod")
    @Test
    fun viewModel_searchReasonFiltersFilteredEmptySelectionPruningAndTabSwitchHygiene(): Unit =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val gateway = FakeTelephonyProviderGateway()
                seedRichQuarantineFixture(providerGateway = gateway)
                val repository = createRepository(dispatcher, providerGateway = gateway)
                repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)
                viewModel =
                    BlockingViewModel(
                        repository = repository,
                        report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
                        ioDispatcher = dispatcher,
                        computeDispatcher = dispatcher,
                        quarantineSearchDebounceMillis = 0L,
                    )

                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        val q = state.quarantinedState as? QuarantinedContentState.Populated
                        q != null && q.messages.size == 4
                    }
                }

                // Set a Block Rules filter first to ensure Quarantine search/filters don't alter Block Rules state
                viewModel.selectRuleKindFilter(BlockingRuleKind.KEYWORD)
                viewModel.selectTab(BlockingTab.QUARANTINED)

                // Search by body token (case-insensitive)
                viewModel.updateQuarantineSearchQuery("OTP BANK")
                val byBody = viewModel.uiState.value.quarantinedState as QuarantinedContentState.Populated
                assertEquals(listOf("sms:102"), byBody.messages.map { it.smsId })
                assertEquals(BlockingRuleKind.KEYWORD, viewModel.uiState.value.selectedRuleKindFilter)

                // Search by rule pattern (case-insensitive)
                viewModel.updateQuarantineSearchQuery("JACKPOT")
                val byRulePattern = viewModel.uiState.value.quarantinedState as QuarantinedContentState.Populated
                assertEquals(listOf("sms:103"), byRulePattern.messages.map { it.smsId })

                // Search by senderAddress
                viewModel.updateQuarantineSearchQuery("loanad")
                val bySender = viewModel.uiState.value.quarantinedState as QuarantinedContentState.Populated
                assertEquals(listOf("sms:101"), bySender.messages.map { it.smsId })

                // Filtered-empty state & Clear Filters
                viewModel.updateQuarantineSearchQuery("does-not-exist-xyz")
                assertTrue(viewModel.uiState.value.quarantinedState is QuarantinedContentState.FilteredEmpty)
                assertEquals(4, viewModel.uiState.value.totalQuarantinedCount)

                viewModel.clearQuarantineFilters()
                val restoredAll = viewModel.uiState.value.quarantinedState as QuarantinedContentState.Populated
                assertEquals(4, restoredAll.messages.size)

                // Reason filter chips
                viewModel.selectQuarantineReasonFilter(QuarantineReasonFilter.SPAM)
                assertEquals(
                    listOf("sms:101"),
                    (viewModel.uiState.value.quarantinedState as QuarantinedContentState.Populated).messages.map { it.smsId },
                )

                viewModel.selectQuarantineReasonFilter(QuarantineReasonFilter.UNKNOWN_SENDER)
                assertEquals(
                    listOf("sms:104"),
                    (viewModel.uiState.value.quarantinedState as QuarantinedContentState.Populated).messages.map { it.smsId },
                )

                viewModel.selectQuarantineReasonFilter(QuarantineReasonFilter.BLOCKED_RULE)
                assertEquals(
                    setOf("sms:102", "sms:103"),
                    (viewModel.uiState.value.quarantinedState as QuarantinedContentState.Populated).messages.map { it.smsId }.toSet(),
                )

                // Multi-select + stale selection pruning when filtering narrows visible items
                viewModel.selectAllVisibleQuarantined()
                assertEquals(setOf("sms:102", "sms:103"), viewModel.uiState.value.selectedQuarantinedIds)

                viewModel.updateQuarantineSearchQuery("otp")
                // sms:103 is no longer visible, so it must be pruned from selection
                assertEquals(setOf("sms:102"), viewModel.uiState.value.selectedQuarantinedIds)

                // Switching away from QUARANTINED clears selection
                viewModel.selectTab(BlockingTab.BLOCK_RULES)
                assertTrue(
                    viewModel.uiState.value.selectedQuarantinedIds
                        .isEmpty(),
                )

                // Switch back, clear filters, and test Empty Quarantine scoped to filtered items
                viewModel.selectTab(BlockingTab.QUARANTINED)
                viewModel.clearQuarantineFilters()
                viewModel.selectQuarantineReasonFilter(QuarantineReasonFilter.SPAM)
                viewModel.requestEmptyQuarantine()
                val emptyFilteredOverlay =
                    viewModel.uiState.value.activeOverlay as BlockingOverlayState.ConfirmBulkDeleteQuarantined
                assertEquals(listOf("sms:101"), emptyFilteredOverlay.smsIds)
                assertTrue(emptyFilteredOverlay.isEmptyQuarantine)
                assertTrue(emptyFilteredOverlay.isFilteredScope)

                // Confirm safe Move to Recycle Bin
                viewModel.confirmBulkDeleteQuarantined(QuarantineBatchDeleteMode.MOVE_TO_RECYCLE_BIN)
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.statusBannerMessage == "Moved 1 quarantined message to Recycle Bin." &&
                            state.totalQuarantinedCount == 3
                    }
                }

                // Clear filters, select remaining 2 items, and bulk restore
                viewModel.clearQuarantineFilters()
                viewModel.toggleQuarantinedSelection("sms:102")
                viewModel.toggleQuarantinedSelection("sms:104")
                viewModel.restoreSelectedQuarantinedMessages()
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.selectedQuarantinedIds.isEmpty() &&
                            state.statusBannerMessage == "Restored 2 messages to inbox." &&
                            state.totalQuarantinedCount == 1
                    }
                }
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Suppress("LongMethod")
    @Test
    fun composeUi_searchFilterChipsMultiSelectBulkActionsEmptyQuarantineAndA11y(): Unit =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val gateway = FakeTelephonyProviderGateway()
                seedRichQuarantineFixture(providerGateway = gateway)
                val repository = createRepository(dispatcher, providerGateway = gateway)
                repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)
                val vm =
                    BlockingViewModel(
                        repository = repository,
                        report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
                        ioDispatcher = dispatcher,
                        computeDispatcher = dispatcher,
                        quarantineSearchDebounceMillis = 0L,
                    )
                viewModel = vm
                vm.selectTab(BlockingTab.QUARANTINED)

                withTimeout(5_000L) {
                    vm.uiState.first { state ->
                        (state.quarantinedState as? QuarantinedContentState.Populated)?.messages?.size == 4
                    }
                }

                composeRule.setContent {
                    val state by vm.uiState.collectAsState()
                    MySmsTheme {
                        BlockingScreen(
                            state = state,
                            onSelectTab = vm::selectTab,
                            onQuarantineSearchQueryChange = vm::updateQuarantineSearchQuery,
                            onSelectQuarantineReasonFilter = vm::selectQuarantineReasonFilter,
                            onClearQuarantineFilters = vm::clearQuarantineFilters,
                            onEnterQuarantineSelectionMode = vm::enterQuarantineSelectionMode,
                            onToggleQuarantinedSelection = vm::toggleQuarantinedSelection,
                            onSelectAllVisibleQuarantined = vm::selectAllVisibleQuarantined,
                            onClearQuarantinedSelection = vm::clearQuarantinedSelection,
                            onRestoreSelectedQuarantined = vm::restoreSelectedQuarantinedMessages,
                            onRequestDeleteSelectedQuarantined = vm::requestDeleteSelectedQuarantined,
                            onRequestEmptyQuarantine = vm::requestEmptyQuarantine,
                            onRequestPermanentBulkDeleteQuarantined = vm::requestPermanentBulkDeleteQuarantined,
                            onDismissBulkDeleteQuarantined = vm::dismissBulkDeleteQuarantinedConfirmation,
                            onConfirmBulkDeleteQuarantined = vm::confirmBulkDeleteQuarantined,
                        )
                    }
                }
                composeRule.waitForIdle()

                // Verify selectableGroup() on reason filter row and 48dp touch targets
                composeRule.assertEmptyQuarantineActionVisibleOutsideFilterGroup()
                composeRule.onNodeWithTag("blocking_quarantine_filter_all").assertHeightIsAtLeast(48.dp)
                composeRule.onNodeWithTag("blocking_quarantine_filter_spam").assertHeightIsAtLeast(48.dp)

                // Search for zero matches -> filtered-empty placeholder keeps search bar & chips visible
                composeRule.onNodeWithTag("blocking_quarantine_search_input").performTextInput("nomatch999")
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_quarantine_search_input").assertIsDisplayed()
                composeRule.onNodeWithTag("blocking_quarantine_filter_all").assertIsDisplayed()
                composeRule.onNodeWithTag("blocking_quarantine_action_row").assertDoesNotExist()
                composeRule.onNodeWithTag("blocking_quarantined_filtered_empty_state").assertIsDisplayed()

                // Tap Clear filters
                composeRule.onNodeWithTag("blocking_quarantine_clear_filters_btn").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_message_sms:101").assertIsDisplayed()

                // Long-press card to enter multi-select mode -> sticky selection bar appears with LiveRegionMode.Polite
                composeRule.onNodeWithTag("quarantined_message_sms:101").performTouchInput { longClick() }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_quarantine_selection_bar").assertIsDisplayed()
                composeRule
                    .onNodeWithTag("blocking_quarantine_selected_count")
                    .assertTextContains("1 selected")
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

                // Select All Visible & Clear Selection
                composeRule.onNodeWithTag("blocking_quarantine_select_all_btn").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_quarantine_selected_count").assertTextContains("4 selected")

                composeRule.onNodeWithTag("blocking_quarantine_clear_selection_btn").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_quarantine_selection_bar").assertDoesNotExist()

                // Re-enter selection mode via long-press + tap second card -> Delete Selected -> permanent delete dialog
                composeRule.onNodeWithTag("quarantined_message_content_sms:101").performTouchInput { longClick() }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_message_content_sms:102").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_quarantine_selected_count").assertTextContains("2 selected")

                composeRule.onNodeWithTag("blocking_quarantine_bulk_delete_btn").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_confirm_bulk_delete_dialog").assertIsDisplayed()
                composeRule
                    .onNodeWithTag("blocking_confirm_bulk_delete_move_to_bin")
                    .assertContentDescriptionEquals("Move 2 to Recycle Bin: Remove quarantined messages?")
                composeRule.onNodeWithText("Move 2 to Recycle Bin").assertIsDisplayed()

                // Transition to explicit permanent-delete confirmation dialog
                composeRule.onNodeWithTag("blocking_confirm_bulk_delete_permanent_option").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_confirm_permanent_bulk_delete_dialog").assertIsDisplayed()
                composeRule.onNodeWithText("Delete 2 permanently").assertIsDisplayed()

                // Confirm permanent delete
                composeRule.onNodeWithTag("blocking_confirm_permanent_bulk_delete_confirm").performClick()
                withTimeout(5_000L) {
                    vm.uiState.first { state ->
                        state.statusBannerMessage == "Permanently deleted 2 quarantined messages." &&
                            state.selectedQuarantinedIds.isEmpty()
                    }
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_confirm_permanent_bulk_delete_dialog").assertDoesNotExist()
                composeRule.onNodeWithTag("blocking_status_banner").assertIsDisplayed()
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Suppress("LongMethod")
    @Test
    fun composeUi_selectToggleEntersEmptySelectionModeTogglesCancelAndExitsOnBulkRestore(): Unit =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val gateway = FakeTelephonyProviderGateway()
                seedRichQuarantineFixture(providerGateway = gateway)
                val repository = createRepository(dispatcher, providerGateway = gateway)
                repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)
                val vm =
                    BlockingViewModel(
                        repository = repository,
                        report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
                        ioDispatcher = dispatcher,
                        computeDispatcher = dispatcher,
                        quarantineSearchDebounceMillis = 0L,
                    )
                viewModel = vm
                vm.selectTab(BlockingTab.QUARANTINED)

                withTimeout(5_000L) {
                    vm.uiState.first { state ->
                        (state.quarantinedState as? QuarantinedContentState.Populated)?.messages?.size == 4
                    }
                }

                composeRule.setContent {
                    val state by vm.uiState.collectAsState()
                    MySmsTheme {
                        BlockingScreen(
                            state = state,
                            onSelectTab = vm::selectTab,
                            onQuarantineSearchQueryChange = vm::updateQuarantineSearchQuery,
                            onSelectQuarantineReasonFilter = vm::selectQuarantineReasonFilter,
                            onClearQuarantineFilters = vm::clearQuarantineFilters,
                            onEnterQuarantineSelectionMode = vm::enterQuarantineSelectionMode,
                            onToggleQuarantinedSelection = vm::toggleQuarantinedSelection,
                            onSelectAllVisibleQuarantined = vm::selectAllVisibleQuarantined,
                            onClearQuarantinedSelection = vm::clearQuarantinedSelection,
                            onRestoreSelectedQuarantined = vm::restoreSelectedQuarantinedMessages,
                            onRequestDeleteSelectedQuarantined = vm::requestDeleteSelectedQuarantined,
                            onRequestEmptyQuarantine = vm::requestEmptyQuarantine,
                            onRequestPermanentBulkDeleteQuarantined = vm::requestPermanentBulkDeleteQuarantined,
                            onDismissBulkDeleteQuarantined = vm::dismissBulkDeleteQuarantinedConfirmation,
                            onConfirmBulkDeleteQuarantined = vm::confirmBulkDeleteQuarantined,
                        )
                    }
                }
                composeRule.waitForIdle()

                // Select toggle is visible, >= 48dp, focusable, and shows "Select"
                val selectBtn = composeRule.onNodeWithTag("blocking_quarantine_select_btn")
                selectBtn
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .assertTextContains("Select")
                    .requestFocus()
                    .performClick()
                composeRule.waitForIdle()

                // Selection bar opens with 0 selected items; Restore/Delete disabled; Select button reads "Cancel"
                assertTrue(vm.uiState.value.isQuarantineSelectionMode)
                assertTrue(
                    vm.uiState.value.selectedQuarantinedIds
                        .isEmpty(),
                )
                composeRule.onNodeWithTag("blocking_quarantine_selection_bar").assertIsDisplayed()
                composeRule.onNodeWithTag("blocking_quarantine_selected_count").assertTextContains("0 selected")
                composeRule.onNodeWithTag("blocking_quarantine_bulk_restore_btn").assertIsNotEnabled()
                composeRule.onNodeWithTag("blocking_quarantine_bulk_block_btn").assertIsNotEnabled()
                composeRule.onNodeWithTag("blocking_quarantine_bulk_delete_btn").assertIsNotEnabled()
                selectBtn.assertTextContains("Cancel")

                // Activating Cancel exits empty selection mode cleanly
                selectBtn.performClick()
                composeRule.waitForIdle()
                assertFalse(vm.uiState.value.isQuarantineSelectionMode)
                composeRule.onNodeWithTag("blocking_quarantine_selection_bar").assertDoesNotExist()
                selectBtn.assertTextContains("Select")

                // Re-enter via Select, toggle a card checkbox, and run bulk Restore -> exits selection mode
                selectBtn.performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_message_content_sms:101").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_quarantine_selected_count").assertTextContains("1 selected")

                composeRule.onNodeWithTag("blocking_quarantine_bulk_restore_btn").performClick()
                withTimeout(5_000L) {
                    vm.uiState.first { state ->
                        !state.isQuarantineSelectionMode &&
                            state.selectedQuarantinedIds.isEmpty() &&
                            state.statusBannerMessage == "Restored 1 message to inbox."
                    }
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_quarantine_selection_bar").assertDoesNotExist()
                selectBtn.assertTextContains("Select")
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }
}

private fun ComposeContentTestRule.assertEmptyQuarantineActionVisibleOutsideFilterGroup() {
    val rootRight =
        onRoot()
            .fetchSemanticsNode()
            .boundsInRoot.right
    onNodeWithTag("blocking_quarantine_reason_filter_row")
        .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
    onNodeWithTag("blocking_empty_quarantine_button")
        .assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp)
    assertTrue(
        onNodeWithTag("blocking_empty_quarantine_button")
            .fetchSemanticsNode()
            .boundsInRoot.right <= rootRight,
    )
    onNode(
        hasTestTag("blocking_empty_quarantine_button") and
            hasAnyAncestor(hasTestTag("blocking_quarantine_reason_filter_row")),
    ).assertDoesNotExist()
}
