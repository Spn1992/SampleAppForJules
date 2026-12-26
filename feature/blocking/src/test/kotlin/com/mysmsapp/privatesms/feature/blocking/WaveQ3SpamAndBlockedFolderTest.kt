package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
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

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveQ3SpamAndBlockedFolderTest {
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

    private suspend fun seedQuarantinedFixture() {
        val now = 1_740_000_000_000L
        database.blockRuleDao().upsertRule(
            BlockRuleEntity(
                ruleId = "rule-spam-sender",
                ruleType = BlockRuleType.SENDER.name,
                pattern = "+919999000111",
                normalizedPattern = "+919999000111",
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms-spam",
                    senderAddress = "VM-LOANAD-P",
                    previewBody = "Pre-approved instant loan offer! Click now",
                    timestampEpochMillis = now + 2_000L,
                    simSlot = 0,
                    category = SmsCategory.SPAM.name,
                    createdAt = now,
                    updatedAt = now,
                ),
                SmsMessageMetaEntity(
                    smsId = "sms-blocked",
                    senderAddress = "+919999000111",
                    previewBody = "Hello from blocked number",
                    timestampEpochMillis = now + 1_000L,
                    simSlot = 0,
                    category = SmsCategory.PERSONAL.name,
                    createdAt = now,
                    updatedAt = now,
                ),
                SmsMessageMetaEntity(
                    smsId = "sms-normal",
                    senderAddress = "+919876543210",
                    previewBody = "See you at dinner tonight!",
                    timestampEpochMillis = now + 3_000L,
                    simSlot = 0,
                    category = SmsCategory.PERSONAL.name,
                    createdAt = now,
                    updatedAt = now,
                ),
            ),
        )
    }

    private fun createViewModel(dispatcher: kotlinx.coroutines.CoroutineDispatcher): BlockingViewModel {
        val repository =
            BlockingRepository(
                blockRuleDao = database.blockRuleDao(),
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                scanConfig = QuarantinedScanConfig(computeDispatcher = dispatcher),
            )
        return BlockingViewModel(
            repository = repository,
            report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = dispatcher,
        )
    }

    @Test
    fun repositoryAndViewModel_observeAndRestoreQuarantinedMessage() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                seedQuarantinedFixture()
                viewModel = createViewModel(dispatcher)

                val populated =
                    withTimeout(5_000L) {
                        viewModel.uiState
                            .first { it.quarantinedState is QuarantinedContentState.Populated }
                            .quarantinedState as QuarantinedContentState.Populated
                    }
                assertEquals(listOf("sms-spam", "sms-blocked"), populated.messages.map { it.smsId })
                assertEquals(QuarantineReason.Spam, populated.messages[0].reason)
                assertTrue(populated.messages[1].reason is QuarantineReason.BlockedRule)

                viewModel.restoreQuarantinedMessage(populated.messages[1])

                val afterRestoreState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { state ->
                            val q = state.quarantinedState as? QuarantinedContentState.Populated
                            q != null && q.messages.size == 1 && state.statusBannerMessage != null
                        }
                    }
                val afterRestore = afterRestoreState.quarantinedState as QuarantinedContentState.Populated
                assertEquals(listOf("sms-spam"), afterRestore.messages.map { it.smsId })
                assertEquals("Message restored to inbox.", afterRestoreState.statusBannerMessage)
                assertFalse(afterRestoreState.statusBannerIsError)
                assertEquals(
                    SmsCategory.PERSONAL.name,
                    database
                        .singleMessageOverrideDao()
                        .getAllOverrides()
                        .firstOrNull { it.messageId == "sms-blocked" }
                        ?.targetCategory,
                )
                assertTrue(
                    database
                        .blockRuleDao()
                        .observeAllRules()
                        .first()
                        .isEmpty(),
                )
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun repositoryAndViewModel_report1909AndDeleteQuarantinedMessage() =
        runBlocking {
            val dispatcher = UnconfinedTestDispatcher()
            Dispatchers.setMain(dispatcher)
            var viewModel: BlockingViewModel? = null
            try {
                seedQuarantinedFixture()
                viewModel = createViewModel(dispatcher)

                val populated =
                    withTimeout(5_000L) {
                        viewModel.uiState
                            .first { it.quarantinedState is QuarantinedContentState.Populated }
                            .quarantinedState as QuarantinedContentState.Populated
                    }
                val spamMessage = populated.messages.first { it.smsId == "sms-spam" }

                viewModel.reportQuarantinedMessageTo1909(spamMessage)
                assertEquals(
                    "VM-LOANAD-P",
                    (viewModel.uiState.value.activeOverlay as? BlockingOverlayState.Report1909)
                        ?.draft
                        ?.senderAddress,
                )
                viewModel.dismissReport1909Dialog()

                viewModel.deleteQuarantinedMessage(spamMessage)

                val afterDeleteState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { state ->
                            val q = state.quarantinedState as? QuarantinedContentState.Populated
                            q != null &&
                                q.messages.none { it.smsId == "sms-spam" } &&
                                state.statusBannerMessage != null
                        }
                    }
                val afterDelete = afterDeleteState.quarantinedState as QuarantinedContentState.Populated
                assertEquals(listOf("sms-blocked"), afterDelete.messages.map { it.smsId })
                assertEquals("Removed 1 orphaned quarantined message.", afterDeleteState.statusBannerMessage)
                assertNull(database.passbookDao().getSmsById("sms-spam"))
            } finally {
                viewModel?.viewModelScope?.cancel()
                dispatcher.scheduler.advanceUntilIdle()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun blockingScreen_rendersTwoTabs_quarantinedReviewModal_andAssertiveErrorBanner() {
        val spamItem = sampleSpamItem()
        var selectedTab: BlockingTab? = null
        var restoredId: String? = null
        var deletedId: String? = null
        var reviewDismissed = false
        var uiState by mutableStateOf(
            BlockingUiState(
                selectedTab = BlockingTab.QUARANTINED,
                contentState = BlockingContentState.Empty,
                quarantinedState = QuarantinedContentState.Populated(listOf(spamItem)),
                activeOverlay = BlockingOverlayState.ReviewingQuarantined(spamItem),
                statusBannerMessage = "Could not restore message. Please try again.",
                statusBannerIsError = true,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = uiState,
                    onSelectTab = { selectedTab = it },
                    onRestoreQuarantinedMessage = { restoredId = it.smsId },
                    onRequestDeleteQuarantinedMessage = { item ->
                        uiState = uiState.copy(activeOverlay = BlockingOverlayState.ConfirmDeleteQuarantined(item))
                    },
                    onDismissDeleteQuarantinedMessage = {
                        uiState = uiState.copy(activeOverlay = BlockingOverlayState.None)
                    },
                    onDeleteQuarantinedMessage = {
                        deletedId = it.smsId
                        uiState = uiState.copy(activeOverlay = BlockingOverlayState.None)
                    },
                    onDismissQuarantinedReview = {
                        reviewDismissed = true
                        uiState = uiState.copy(activeOverlay = BlockingOverlayState.None)
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNode(hasTestTag("quarantined_review_dialog") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("quarantined_review_restore_button").performClick()
        assertEquals("sms-1", restoredId)

        composeRule.onNodeWithTag("quarantined_review_dialog").performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        assertTrue(reviewDismissed)

        uiState = uiState.copy(activeOverlay = BlockingOverlayState.ReviewingQuarantined(spamItem))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("quarantined_review_delete_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("quarantined_review_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("blocking_confirm_delete_message_dialog").assertIsDisplayed()
        confirmWithTalkBackDescription("blocking_confirm_delete_message_confirm", "Move to Recycle Bin: Remove quarantined message?")
        assertEquals("sms-1", deletedId)

        assertBannerAndTabs(onCheckSelectedTab = { assertEquals(BlockingTab.BLOCK_RULES, selectedTab) })
    }

    @Test
    fun blockingScreen_singleDeleteEscalatesToPermanentDeleteConfirmationDialog() {
        val spamItem = sampleSpamItem()
        var permanentlyDeletedId: String? = null
        var uiState by mutableStateOf(
            BlockingUiState(
                selectedTab = BlockingTab.QUARANTINED,
                contentState = BlockingContentState.Empty,
                quarantinedState = QuarantinedContentState.Populated(listOf(spamItem)),
                activeOverlay = BlockingOverlayState.ConfirmDeleteQuarantined(spamItem),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = uiState,
                    onRequestPermanentDeleteQuarantinedMessage = {
                        val current = uiState.activeOverlay as? BlockingOverlayState.ConfirmDeleteQuarantined
                        if (current != null) {
                            uiState =
                                uiState.copy(
                                    activeOverlay = BlockingOverlayState.ConfirmPermanentDeleteQuarantined(current.item),
                                )
                        }
                    },
                    onConfirmPermanentDeleteQuarantinedMessage = {
                        permanentlyDeletedId = it.smsId
                        uiState = uiState.copy(activeOverlay = BlockingOverlayState.None)
                    },
                    onDismissDeleteQuarantinedMessage = {
                        uiState = uiState.copy(activeOverlay = BlockingOverlayState.None)
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("blocking_confirm_delete_message_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_confirm_delete_message_permanent_option").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_confirm_delete_message_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("blocking_confirm_permanent_delete_message_dialog").assertIsDisplayed()
        confirmWithTalkBackDescription(
            "blocking_confirm_permanent_delete_message_confirm",
            "Delete permanently: Delete quarantined message permanently?",
        )
        assertEquals("sms-1", permanentlyDeletedId)
    }

    private fun confirmWithTalkBackDescription(
        tag: String,
        expectedDescription: String,
    ) {
        composeRule
            .onNodeWithTag(tag)
            .assertContentDescriptionEquals(expectedDescription)
            .performClick()
    }

    private fun sampleSpamItem(): QuarantinedMessageItem =
        QuarantinedMessageItem(
            smsId = "sms-1",
            senderAddress = "VM-SPAMCO-P",
            body = "Win a free prize today by clicking this link!",
            timestampEpochMillis = 1_740_000_000_000L,
            reason = QuarantineReason.Spam,
        )

    private fun assertBannerAndTabs(onCheckSelectedTab: () -> Unit) {
        composeRule
            .onNodeWithTag("blocking_status_banner")
            .assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag("blocking_status_banner")) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive),
            ).assertIsDisplayed()
        composeRule.onNodeWithText("Quarantined (1)").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_tab_rules").performClick()
        onCheckSelectedTab()
    }
}
