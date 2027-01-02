package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1433BlockingRuleSimulatorUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: BlockingRepository
    private val createdViewModels = mutableListOf<BlockingViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository =
            BlockingRepository(
                blockRuleDao = database.blockRuleDao(),
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao()),
                appMetadataDao = database.appMetadataDao(),
                trustedSenderDao = database.trustedSenderDao(),
                database = database,
                scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
            )
    }

    @After
    fun tearDown() {
        createdViewModels.forEach { it.viewModelScope.cancel() }
        createdViewModels.clear()
        database.close()
        Dispatchers.resetMain()
    }

    private fun createViewModel(): BlockingViewModel =
        BlockingViewModel(
            repository = repository,
            report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = testDispatcher,
            computeDispatcher = testDispatcher,
            previewDebounceMillis = 0L,
            ruleSearchDebounceMillis = 0L,
        ).also { createdViewModels.add(it) }

    private fun setBlockingScreenContent(viewModel: BlockingViewModel) {
        composeRule.setContent {
            MySmsTheme {
                val state by viewModel.uiState.collectAsState()
                BlockingScreen(
                    state = state,
                    onSelectTab = viewModel::selectTab,
                    onOpenRuleSimulator = viewModel::openRuleSimulator,
                    onDismissRuleSimulator = viewModel::dismissRuleSimulator,
                    onRuleSimulatorSenderChange = viewModel::updateRuleSimulatorSender,
                    onRuleSimulatorBodyChange = viewModel::updateRuleSimulatorBody,
                    onSelectRuleSimulatorRecentMessage = viewModel::selectRuleSimulatorRecentMessage,
                    onRunRuleSimulation = viewModel::runRuleSimulation,
                    onEditRuleFromSimulator = viewModel::editRuleFromSimulator,
                    onResumePausedRuleFromSimulator = viewModel::resumePausedRuleFromSimulator,
                    onAddRuleFromSimulator = viewModel::addRuleFromSimulator,
                )
            }
        }
    }

    private fun assertFlagSecureActive() {
        val flags = composeRule.activity.window.attributes.flags
        assertTrue(
            "Expected FLAG_SECURE to be active while Rule Simulator sheet is open",
            (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
        )
    }

    private fun assertSimulatorBlockedVerdictAndSemantics() {
        composeRule
            .onNodeWithTag(BlockingRuleSimulatorTestTags.VERDICT_BANNER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithText("Evaluation trace")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithText("Blocked by rule").assertIsDisplayed()
        composeRule
            .onNodeWithTag(BlockingRuleSimulatorTestTags.ACTION_EDIT_RULE)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun overflowMenuAndHeaderTrigger_launchSimulatorWithFlagSecureHeadingsAndLiveRegionVerdict() =
        runTest(testDispatcher) {
            repository.addRule(BlockingRuleKind.KEYWORD, "instant loan")
            database.passbookDao().upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms:recent-1",
                        senderAddress = "VM-SPAM-P",
                        previewBody = "Get instant loan in 2 minutes",
                        timestampEpochMillis = 10_000L,
                        simSlot = 0,
                        category = "Spam",
                        createdAt = 10_000L,
                        updatedAt = 10_000L,
                    ),
                ),
            )
            val viewModel = createViewModel()
            advanceUntilIdle()
            setBlockingScreenContent(viewModel)

            // Launch from overflow menu
            composeRule.onNodeWithTag("blocking_more_options_button").assertIsDisplayed().performClick()
            composeRule
                .onNodeWithTag("blocking_rule_simulator_menu_item")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            assertFlagSecureActive()
            composeRule.onNodeWithTag(BlockingRuleSimulatorTestTags.SHEET).assertIsDisplayed()
            composeRule
                .onNode(hasText("Test message") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
                .assertIsDisplayed()
            composeRule.onNodeWithTag(BlockingRuleSimulatorTestTags.CLOSE_BUTTON).assertHeightIsAtLeast(48.dp)

            // Select recent local SMS chip and run test
            composeRule
                .onNodeWithTag(BlockingRuleSimulatorTestTags.recentSmsChip("sms:recent-1"))
                .assertIsDisplayed()
                .performClick()
            composeRule
                .onNodeWithTag(BlockingRuleSimulatorTestTags.RUN_BUTTON)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            assertSimulatorBlockedVerdictAndSemantics()

            // Close sheet and verify secondary header trigger opens it again
            composeRule.onNodeWithTag(BlockingRuleSimulatorTestTags.CLOSE_BUTTON).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag("blocking_header_test_message_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(BlockingRuleSimulatorTestTags.SHEET).assertIsDisplayed()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun simulatorSheet_remainsAccessibleAndUsableAt320dpAnd200PercentFontScale() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()
            viewModel.openRuleSimulator()
            advanceUntilIdle()
            setBlockingScreenContent(viewModel)

            composeRule.onNodeWithTag(BlockingRuleSimulatorTestTags.SHEET).assertIsDisplayed()
            composeRule
                .onNodeWithTag(BlockingRuleSimulatorTestTags.SENDER_INPUT)
                .performTextInput("VM-HDFCBK-T")
            composeRule
                .onNodeWithTag(BlockingRuleSimulatorTestTags.BODY_INPUT)
                .performTextInput("Your OTP is 849201")
            composeRule
                .onNodeWithTag(BlockingRuleSimulatorTestTags.RUN_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag(BlockingRuleSimulatorTestTags.VERDICT_BANNER)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        }
}
