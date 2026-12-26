package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN722QuarantineBlockErrorAndUndoTest {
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

    private fun fakeContactsResolver(): ContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = true

            override fun lookupByPhoneNumber(address: String): ContactSummary? = null

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = emptyList()

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
        }

    private fun createRepository(
        dao: BlockRuleDao = database.blockRuleDao(),
        db: PrivateSmsDatabase? = database,
    ): BlockingRepository =
        BlockingRepository(
            blockRuleDao = dao,
            passbookDao = database.passbookDao(),
            singleMessageOverrideDao = database.singleMessageOverrideDao(),
            blockRuleMatcher = BlockRuleMatcher(dao),
            appMetadataDao = database.appMetadataDao(),
            vaultTrashDao = database.vaultTrashDao(),
            contactsResolver = fakeContactsResolver(),
            database = db,
            classificationAuditDao = database.classificationAuditDao(),
        )

    private fun createViewModel(
        repository: BlockingRepository,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): BlockingViewModel =
        BlockingViewModel(
            repository = repository,
            report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = dispatcher,
            computeDispatcher = dispatcher,
            quarantineSearchDebounceMillis = 0L,
            nowMillisProvider = { 1_740_000_050_000L },
        )

    private suspend fun seedSms(
        smsId: String,
        sender: String,
        body: String,
        category: SmsCategory = SmsCategory.SPAM,
        timestampMillis: Long = 1_740_000_000_000L,
    ) {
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
    }

    private suspend fun seedSenderRule(
        ruleId: String,
        pattern: String,
        isEnabled: Boolean = true,
        now: Long = 1_740_000_000_000L,
    ) {
        val normalized = BlockRuleMatcher.normalizePattern(BlockRuleType.SENDER, pattern)
        database.blockRuleDao().upsertRule(
            BlockRuleEntity(
                ruleId = ruleId,
                ruleType = BlockRuleType.SENDER.name,
                pattern = pattern,
                normalizedPattern = normalized,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
                isEnabled = isEnabled,
            ),
        )
    }

    private fun mountBlockingScreen(vm: BlockingViewModel) {
        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme {
                BlockingScreen(
                    state = state,
                    onSelectTab = vm::selectTab,
                    onReviewQuarantinedMessage = vm::openQuarantinedReview,
                    onDismissQuarantinedReview = vm::dismissQuarantinedReview,
                    onBlockQuarantinedSender = vm::blockQuarantinedSender,
                    onBlockSelectedQuarantinedSenders = vm::blockSelectedQuarantinedSenders,
                    onDismissStatusBanner = vm::dismissStatusBanner,
                    onUndoSenderBlock = vm::undoLastSenderBlock,
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun repository_rollbackBlockedSenders_deletesCreatedDisablesReEnabledAndKeepsAlreadyEnabled() =
        runBlocking {
            val now = 1_740_000_000_000L
            seedSenderRule(ruleId = "rule-already-enabled", pattern = "+919900112233", isEnabled = true, now = now)
            seedSenderRule(ruleId = "rule-paused", pattern = "+918800112233", isEnabled = false, now = now)
            val repository = createRepository()

            val blockResult =
                repository.blockQuarantinedSenders(
                    senderAddresses = listOf("+91 98765-43210", "+91 88001-12233", "+919900112233", "   "),
                    nowEpochMillis = now + 1_000L,
                )
            assertEquals(1, blockResult.createdRuleIds.size)
            assertEquals(listOf("rule-paused"), blockResult.reEnabledRuleIds)
            assertTrue(blockResult.canUndo)

            val rollback =
                repository.rollbackBlockedSenders(
                    createdRuleIds = blockResult.createdRuleIds,
                    reEnabledRuleIds = blockResult.reEnabledRuleIds,
                    nowEpochMillis = now + 2_000L,
                )
            assertEquals(1, rollback.deletedRuleCount)
            assertEquals(1, rollback.disabledRuleCount)

            assertNull(database.blockRuleDao().getRuleById(blockResult.createdRuleIds.single()))
            val pausedRule = database.blockRuleDao().getRuleById("rule-paused")
            assertNotNull(pausedRule)
            assertFalse(pausedRule!!.isEnabled)
            val alreadyRule = database.blockRuleDao().getRuleById("rule-already-enabled")
            assertNotNull(alreadyRule)
            assertTrue(alreadyRule!!.isEnabled)
        }

    @Test
    fun reviewModal_storageFailure_showsInlineErrorBannerWithWorkingRetry(): Unit =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                seedSms("sms:err1", "+919811122233", "Spam alert", SmsCategory.SPAM)
                var failNextUpsert = true
                val realDao = database.blockRuleDao()
                val flakyDao =
                    object : BlockRuleDao by realDao {
                        override suspend fun upsertRule(entity: BlockRuleEntity) {
                            if (failNextUpsert) {
                                failNextUpsert = false
                                throw IllegalStateException("Disk I/O failure")
                            }
                            realDao.upsertRule(entity)
                        }
                    }
                val vm = createViewModel(createRepository(dao = flakyDao, db = null), dispatcher)
                viewModel = vm
                vm.selectTab(BlockingTab.QUARANTINED)
                withTimeout(5_000L) {
                    vm.uiState.first { (it.quarantinedState as? QuarantinedContentState.Populated)?.messages?.size == 1 }
                }
                mountBlockingScreen(vm)

                composeRule.onNodeWithTag("quarantined_review_sms:err1").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_review_block_sender_button").performClick()

                withTimeout(5_000L) {
                    vm.uiState.first {
                        (it.activeOverlay as? BlockingOverlayState.ReviewingQuarantined)?.errorMessage != null
                    }
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_review_dialog").assertIsDisplayed()
                composeRule.onNodeWithTag("quarantined_review_error_banner").assertIsDisplayed()
                composeRule
                    .onNodeWithTag("quarantined_review_error_retry_button")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .performClick()

                withTimeout(5_000L) {
                    vm.uiState.first {
                        it.activeOverlay == BlockingOverlayState.None &&
                            it.statusBannerMessage == "Blocked +919811122233." &&
                            it.activeSenderBlockUndo != null
                    }
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_review_dialog").assertDoesNotExist()
                composeRule.onNodeWithTag("blocking_status_banner_undo").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun reviewModal_activeSenderRule_hidesBlockCtaEvenForSpamReasonAndFilteredRules(): Unit =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                seedSenderRule(ruleId = "rule-active-sender", pattern = "+919876543210", isEnabled = true)
                val vm = createViewModel(createRepository(), dispatcher)
                viewModel = vm
                // Filter Block Rules tab to KEYWORD so visible rules do not contain the SENDER rule
                vm.selectRuleKindFilter(BlockingRuleKind.KEYWORD)
                withTimeout(5_000L) {
                    vm.uiState.first {
                        it.quarantinedState != QuarantinedContentState.Loading &&
                            "+919876543210" in it.enabledBlockedSenderPatterns
                    }
                }

                val spamFromBlockedSender =
                    QuarantinedMessageItem(
                        smsId = "sms:spam-already-blocked",
                        senderAddress = "+91 98765-43210",
                        body = "Promo loan message",
                        timestampEpochMillis = 1_740_000_000_000L,
                        reason = QuarantineReason.Spam,
                    )
                vm.openQuarantinedReview(spamFromBlockedSender)
                mountBlockingScreen(vm)

                composeRule.onNodeWithTag("quarantined_review_dialog").assertIsDisplayed()
                composeRule.onNodeWithTag("quarantined_review_block_sender_button").assertDoesNotExist()
                composeRule.onNodeWithTag("quarantined_review_sender_blocked_badge").assertIsDisplayed()
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun bulkBlockUndo_restoresPriorRuleState(): Unit =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                seedSenderRule(ruleId = "rule-already-active", pattern = "+919900112233", isEnabled = true)
                seedSenderRule(ruleId = "rule-paused", pattern = "+918800112233", isEnabled = false)
                seedSms("sms:u1", "+91 98765-43210", "New spam", timestampMillis = 1_740_000_003_000L)
                seedSms("sms:u2", "+91 88001-12233", "Paused sender spam", timestampMillis = 1_740_000_002_000L)
                seedSms("sms:u3", "+919900112233", "Already blocked spam", timestampMillis = 1_740_000_001_000L)

                val vm = createViewModel(createRepository(), dispatcher)
                viewModel = vm
                vm.selectTab(BlockingTab.QUARANTINED)
                withTimeout(5_000L) {
                    vm.uiState.first { (it.quarantinedState as? QuarantinedContentState.Populated)?.messages?.size == 3 }
                }
                mountBlockingScreen(vm)

                vm.enterQuarantineSelectionMode()
                vm.selectAllVisibleQuarantined()
                vm.blockSelectedQuarantinedSenders()
                withTimeout(5_000L) {
                    vm.uiState.first {
                        it.statusBannerMessage == "Blocked 2 senders (1 already blocked)." &&
                            it.activeSenderBlockUndo != null
                    }
                }
                composeRule.waitForIdle()
                composeRule
                    .onNodeWithTag("blocking_status_banner_undo")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .performClick()

                withTimeout(5_000L) {
                    vm.uiState.first {
                        it.statusBannerMessage == "Undid block for 2 senders." &&
                            it.activeSenderBlockUndo == null
                    }
                }
                val rulesAfterUndo = database.blockRuleDao().getRulesByType(BlockRuleType.SENDER.name)
                assertEquals(2, rulesAfterUndo.size)
                assertTrue(rulesAfterUndo.any { it.ruleId == "rule-already-active" && it.isEnabled })
                assertTrue(rulesAfterUndo.any { it.ruleId == "rule-paused" && !it.isEnabled })
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun singleBlockDismiss_clearsPendingUndoSoRollbackCannotRun(): Unit =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val vm = createViewModel(createRepository(), dispatcher)
                viewModel = vm
                mountBlockingScreen(vm)

                vm.blockQuarantinedSender(
                    QuarantinedMessageItem(
                        smsId = "sms:u1",
                        senderAddress = "+91 98765-43210",
                        body = "New spam",
                        timestampEpochMillis = 1_740_000_003_000L,
                        reason = QuarantineReason.Spam,
                    ),
                )
                withTimeout(5_000L) { vm.uiState.first { it.activeSenderBlockUndo != null } }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_status_banner_dismiss").performClick()
                withTimeout(5_000L) {
                    vm.uiState.first { it.statusBannerMessage == null && it.activeSenderBlockUndo == null }
                }
                vm.undoLastSenderBlock()
                val rulesAfterDismissedUndo = database.blockRuleDao().getRulesByType(BlockRuleType.SENDER.name)
                assertTrue(rulesAfterDismissedUndo.any { it.normalizedPattern == "+919876543210" && it.isEnabled })
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun bulkBlockInvalidOnly_setsErrorSeverityAndNoUndo(): Unit =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                seedSms("sms:inv1", "   ", "Blank sender", timestampMillis = 1_740_000_002_000L)
                seedSms("sms:inv2", "---", "Punctuation only", timestampMillis = 1_740_000_001_000L)
                val vm = createViewModel(createRepository(), dispatcher)
                viewModel = vm
                vm.selectTab(BlockingTab.QUARANTINED)
                withTimeout(5_000L) {
                    vm.uiState.first { (it.quarantinedState as? QuarantinedContentState.Populated)?.messages?.size == 2 }
                }
                mountBlockingScreen(vm)

                vm.enterQuarantineSelectionMode()
                vm.selectAllVisibleQuarantined()
                vm.blockSelectedQuarantinedSenders()

                withTimeout(5_000L) {
                    vm.uiState.first {
                        it.statusBannerMessage == "No valid sender addresses to block." &&
                            it.statusBannerIsError &&
                            it.activeSenderBlockUndo == null
                    }
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_status_banner").assertIsDisplayed()
                composeRule.onNodeWithText("No valid sender addresses to block.").assertIsDisplayed()
                composeRule.onNodeWithTag("blocking_status_banner_undo").assertDoesNotExist()
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun reviewModal_invalidSenderAddress_keepsModalOpenWithInlineErrorBanner(): Unit =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                seedSms("sms:invalid-sender", "---", "Unusable sender address", SmsCategory.SPAM)
                val vm = createViewModel(createRepository(), dispatcher)
                viewModel = vm
                vm.selectTab(BlockingTab.QUARANTINED)
                val invalidSenderItem =
                    withTimeout(5_000L) {
                        vm.uiState
                            .first {
                                (it.quarantinedState as? QuarantinedContentState.Populated)?.messages?.size == 1
                            }.let { (it.quarantinedState as QuarantinedContentState.Populated).messages.single() }
                    }
                vm.openQuarantinedReview(invalidSenderItem)
                mountBlockingScreen(vm)

                composeRule.onNodeWithTag("quarantined_review_block_sender_button").performClick()
                withTimeout(5_000L) {
                    vm.uiState.first {
                        (it.activeOverlay as? BlockingOverlayState.ReviewingQuarantined)?.errorMessage ==
                            "Could not block sender because the address is unavailable."
                    }
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_review_dialog").assertIsDisplayed()
                composeRule.onNodeWithTag("quarantined_review_error_banner").assertIsDisplayed()
                composeRule
                    .onNodeWithText("Could not block sender because the address is unavailable.")
                    .assertIsDisplayed()
                composeRule.onNodeWithTag("quarantined_review_error_retry_button").assertIsDisplayed()
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }
}
