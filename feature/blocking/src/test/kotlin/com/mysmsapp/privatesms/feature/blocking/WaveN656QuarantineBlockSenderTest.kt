package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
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
import org.junit.Assert.assertNotNull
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
class WaveN656QuarantineBlockSenderTest {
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

    private fun createRepository(): BlockingRepository =
        BlockingRepository(
            blockRuleDao = database.blockRuleDao(),
            passbookDao = database.passbookDao(),
            singleMessageOverrideDao = database.singleMessageOverrideDao(),
            blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
            appMetadataDao = database.appMetadataDao(),
            vaultTrashDao = database.vaultTrashDao(),
            contactsResolver = fakeContactsResolver(),
            database = database,
            classificationAuditDao = database.classificationAuditDao(),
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

    @Suppress("LongMethod")
    @Test
    fun composeUi_reviewModalBlockSender_blocksSenderDismissesModalAndPreservesMessage(): Unit =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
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
                seedSms(
                    smsId = "sms:102",
                    sender = "+919900112233",
                    body = "Already blocked sender message",
                    category = SmsCategory.PERSONAL,
                    timestampMillis = now + 2_000L,
                )
                seedSms(
                    smsId = "sms:104",
                    sender = "+919811122233",
                    body = "Unknown sender parcel alert",
                    category = SmsCategory.PERSONAL,
                    timestampMillis = now + 1_000L,
                )
                val repository = createRepository()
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
                        (state.quarantinedState as? QuarantinedContentState.Populated)?.messages?.size == 2
                    }
                }

                composeRule.setContent {
                    val state by vm.uiState.collectAsState()
                    MySmsTheme {
                        BlockingScreen(
                            state = state,
                            onSelectTab = vm::selectTab,
                            onReviewQuarantinedMessage = vm::openQuarantinedReview,
                            onDismissQuarantinedReview = vm::dismissQuarantinedReview,
                            onBlockQuarantinedSender = vm::blockQuarantinedSender,
                            onRestoreQuarantinedMessage = vm::restoreQuarantinedMessage,
                            onRequestDeleteQuarantinedMessage = vm::requestDeleteQuarantinedMessage,
                            onReportQuarantinedMessage = vm::reportQuarantinedMessageTo1909,
                        )
                    }
                }
                composeRule.waitForIdle()

                // Review modal for active SENDER rule hides Block sender
                composeRule.onNodeWithTag("quarantined_review_sms:102").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_review_dialog").assertIsDisplayed()
                composeRule.onNodeWithTag("quarantined_review_block_sender_button").assertDoesNotExist()
                composeRule.onNodeWithTag("quarantined_review_close_button").performClick()
                composeRule.waitForIdle()

                // Review modal for unknown sender shows Block sender, persists rule, and preserves message
                composeRule
                    .onNodeWithTag("blocking_quarantined_list")
                    .performScrollToNode(hasTestTag("quarantined_message_sms:104"))
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_review_sms:104").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_review_dialog").assertIsDisplayed()
                composeRule
                    .onNodeWithTag("quarantined_review_block_sender_button")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .performClick()

                withTimeout(5_000L) {
                    vm.uiState.first { state ->
                        state.activeOverlay == BlockingOverlayState.None &&
                            state.statusBannerMessage == "Blocked +919811122233."
                    }
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("quarantined_review_dialog").assertDoesNotExist()
                composeRule.onNodeWithTag("blocking_status_banner").assertIsDisplayed()

                val senderRules = database.blockRuleDao().getRulesByType(BlockRuleType.SENDER.name)
                assertTrue(senderRules.any { it.normalizedPattern == "+919811122233" && it.isEnabled })
                assertNotNull(database.passbookDao().getSmsById("sms:104"))
                assertNotNull(database.passbookDao().getSmsById("sms:102"))
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Suppress("LongMethod")
    @Test
    fun composeUi_bulkBlockSenders_deduplicatesReEnablesPausedClearsSelectionAndPreservesMessages(): Unit =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                val now = 1_740_000_000_000L
                database.blockRuleDao().upsertRule(
                    BlockRuleEntity(
                        ruleId = "rule-already-active",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = "+919900112233",
                        normalizedPattern = "+919900112233",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        isEnabled = true,
                    ),
                )
                database.blockRuleDao().upsertRule(
                    BlockRuleEntity(
                        ruleId = "rule-paused-sender",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = "+918800112233",
                        normalizedPattern = "+918800112233",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        isEnabled = false,
                    ),
                )
                seedSms("sms:201", "+91 98765-43210", "Spam offer 1", timestampMillis = now + 5_000L)
                seedSms("sms:202", "+919876543210", "Spam offer 2", timestampMillis = now + 4_000L)
                seedSms("sms:203", "+91 88001-12233", "Paused sender spam", timestampMillis = now + 3_000L)
                seedSms("sms:204", "+919900112233", "Already blocked msg", timestampMillis = now + 2_000L)
                seedSms("sms:205", "   ", "Blank sender spam", timestampMillis = now + 1_000L)

                val repository = createRepository()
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
                        (state.quarantinedState as? QuarantinedContentState.Populated)?.messages?.size == 5
                    }
                }

                composeRule.setContent {
                    val state by vm.uiState.collectAsState()
                    MySmsTheme {
                        BlockingScreen(
                            state = state,
                            onSelectTab = vm::selectTab,
                            onEnterQuarantineSelectionMode = vm::enterQuarantineSelectionMode,
                            onToggleQuarantinedSelection = vm::toggleQuarantinedSelection,
                            onSelectAllVisibleQuarantined = vm::selectAllVisibleQuarantined,
                            onClearQuarantinedSelection = vm::clearQuarantinedSelection,
                            onRestoreSelectedQuarantined = vm::restoreSelectedQuarantinedMessages,
                            onBlockSelectedQuarantinedSenders = vm::blockSelectedQuarantinedSenders,
                            onRequestDeleteSelectedQuarantined = vm::requestDeleteSelectedQuarantined,
                        )
                    }
                }
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("blocking_quarantine_select_btn").performClick()
                composeRule.waitForIdle()
                composeRule
                    .onNodeWithTag("blocking_quarantine_bulk_block_btn")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .assertIsNotEnabled()

                composeRule.onNodeWithTag("blocking_quarantine_select_all_btn").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_quarantine_bulk_block_btn").performClick()

                withTimeout(5_000L) {
                    vm.uiState.first { state ->
                        !state.isQuarantineSelectionMode &&
                            state.selectedQuarantinedIds.isEmpty() &&
                            state.statusBannerMessage == "Blocked 2 senders (1 already blocked, 1 invalid skipped)."
                    }
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("blocking_quarantine_selection_bar").assertDoesNotExist()
                composeRule.onNodeWithTag("blocking_status_banner").assertIsDisplayed()

                val senderRules = database.blockRuleDao().getRulesByType(BlockRuleType.SENDER.name)
                assertEquals(3, senderRules.size)
                assertTrue(senderRules.all { it.isEnabled })
                assertTrue(senderRules.any { it.normalizedPattern == "+919876543210" })
                assertTrue(senderRules.any { it.ruleId == "rule-paused-sender" && it.isEnabled })
                for (id in listOf("sms:201", "sms:202", "sms:203", "sms:204", "sms:205")) {
                    assertNotNull(database.passbookDao().getSmsById(id))
                }

                // Already-blocked + blank senders -> informational banner, selection cleared
                vm.enterQuarantineSelectionMode()
                vm.toggleQuarantinedSelection("sms:204")
                vm.toggleQuarantinedSelection("sms:205")
                vm.blockSelectedQuarantinedSenders()
                withTimeout(5_000L) {
                    vm.uiState.first { state ->
                        state.selectedQuarantinedIds.isEmpty() &&
                            state.statusBannerMessage == "1 sender already blocked, 1 invalid skipped." &&
                            !state.statusBannerIsError
                    }
                }

                // Only already-blocked sender -> already-blocked banner
                vm.enterQuarantineSelectionMode()
                vm.toggleQuarantinedSelection("sms:204")
                vm.blockSelectedQuarantinedSenders()
                withTimeout(5_000L) {
                    vm.uiState.first { state ->
                        state.selectedQuarantinedIds.isEmpty() &&
                            state.statusBannerMessage == "All selected senders are already blocked." &&
                            !state.statusBannerIsError
                    }
                }
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }
}
