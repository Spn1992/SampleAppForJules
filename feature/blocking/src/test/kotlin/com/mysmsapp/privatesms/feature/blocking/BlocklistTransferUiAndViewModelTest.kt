@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BlocklistTransferUiAndViewModelTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: BlockingRepository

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
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                appMetadataDao = database.appMetadataDao(),
                trustedSenderDao = database.trustedSenderDao(),
                database = database,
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
    fun topBarOverflowMenu_exposesExportAndImportActions() {
        var exportClicked = false
        var importClicked = false
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = BlockingUiState(contentState = BlockingContentState.Empty),
                    onExportBlocklist = { exportClicked = true },
                    onImportBlocklist = { importClicked = true },
                )
            }
        }

        composeRule.onNodeWithTag("blocking_more_options_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("blocking_export_blocklist_menu_item").assertIsDisplayed().performClick()
        assertTrue(exportClicked)

        composeRule.onNodeWithTag("blocking_more_options_button").performClick()
        composeRule.onNodeWithTag("blocking_import_blocklist_menu_item").assertIsDisplayed().performClick()
        assertTrue(importClicked)
    }

    @Test
    fun viewModelExport_writesValidJsonAndShowsSuccessBanner() =
        runTest(testDispatcher) {
            repository.addRule(BlockingRuleKind.SENDER, "+15551234567")
            repository.addRule(BlockingRuleKind.WILDCARD, "+1800*")
            repository.addTrustedSender("HDFCBK")
            val viewModel = createViewModel()
            advanceUntilIdle()

            val output = ByteArrayOutputStream()
            viewModel.exportBlocklist(openOutputStream = { output })
            advanceUntilIdle()

            val exportedJson = JSONObject(output.toString(StandardCharsets.UTF_8.name()))
            assertEquals(1, exportedJson.getInt("schemaVersion"))
            assertEquals(2, exportedJson.getJSONArray("blockRules").length())
            assertEquals(1, exportedJson.getJSONArray("trustedSenders").length())
            assertFalse(viewModel.uiState.value.statusBannerIsError)
            assertEquals(
                "Exported 2 block rules and 1 trusted sender.",
                viewModel.uiState.value.statusBannerMessage,
            )
        }

    @Test
    fun previewOverlay_displaysExactCountsAllowsModeToggleAndAppliesOnConfirm() =
        runTest(testDispatcher) {
            repository.addRule(BlockingRuleKind.SENDER, "+15551112222")
            repository.addTrustedSender("BANKOTP")
            val viewModel = createViewModel()
            advanceUntilIdle()

            val csvContent =
                """
                number,type
                +15551112222,blacklist
                +15553334444,blacklist
                BANKOTP,whitelist
                NEWTRUST,whitelist
                ---,blacklist
                """.trimIndent()

            viewModel.prepareBlocklistImport(
                fileNameHint = "list.csv",
                openInputStream = { ByteArrayInputStream(csvContent.toByteArray(StandardCharsets.UTF_8)) },
            )
            advanceUntilIdle()

            composeRule.setContent {
                val state by viewModel.uiState.collectAsState()
                MySmsTheme {
                    BlockingScreen(
                        state = state,
                        onSelectBlocklistImportMode = viewModel::selectBlocklistImportMode,
                        onConfirmBlocklistImport = viewModel::confirmBlocklistImport,
                        onDismissBlocklistImport = viewModel::dismissBlocklistImportPreview,
                    )
                }
            }

            composeRule.onNodeWithTag("blocklist_import_preview_card").assertIsDisplayed()
            assertImportModeRadioGroupSemantics()
            composeRule.onNodeWithTag("blocklist_import_count_rules").assertTextEquals("1")
            composeRule.onNodeWithTag("blocklist_import_count_trusted").assertTextEquals("1")
            composeRule.onNodeWithTag("blocklist_import_count_duplicates").assertTextEquals("2")
            composeRule.onNodeWithTag("blocklist_import_count_invalid").assertTextEquals("1")

            // Toggle to Replace mode and verify counts update to full imported set.
            composeRule.onNodeWithTag("blocklist_import_mode_replace").performClick()
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag("blocklist_import_mode_hint")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            composeRule.onNodeWithTag("blocklist_import_count_rules").assertTextEquals("2")
            composeRule.onNodeWithTag("blocklist_import_count_trusted").assertTextEquals("2")
            composeRule.onNodeWithTag("blocklist_import_count_duplicates").assertTextEquals("0")

            // Toggle back to Merge (default) and confirm import.
            composeRule.onNodeWithTag("blocklist_import_mode_merge").performClick()
            composeRule.onNodeWithTag("blocklist_import_confirm_button").performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            assertEquals(BlockingOverlayState.None, viewModel.uiState.value.activeOverlay)
            assertFalse(viewModel.uiState.value.statusBannerIsError)
            assertEquals(2, repository.getAllRulesSnapshot().size)
            assertEquals(2, repository.getTrustedSenders().size)
            composeRule.onNodeWithTag("blocking_status_banner").assertIsDisplayed()
        }

    @Test
    fun viewModelImport_malformedJsonShowsErrorBannerWithoutOpeningPreview() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.prepareBlocklistImport(
                fileNameHint = "corrupt.json",
                openInputStream = { ByteArrayInputStream("{bad".toByteArray(StandardCharsets.UTF_8)) },
            )
            advanceUntilIdle()

            assertEquals(BlockingOverlayState.None, viewModel.uiState.value.activeOverlay)
            assertTrue(viewModel.uiState.value.statusBannerIsError)
            assertEquals(
                "The selected JSON file is not a valid blocklist export.",
                viewModel.uiState.value.statusBannerMessage,
            )
        }

    @Test
    fun importPreview_disabledModeChipsExposeDisabledAndRadioSemanticsWhileApplying() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()
            val csvContent = "number,type\n+15551112222,blacklist\n"
            viewModel.prepareBlocklistImport(
                fileNameHint = "list.csv",
                openInputStream = { ByteArrayInputStream(csvContent.toByteArray(StandardCharsets.UTF_8)) },
            )
            advanceUntilIdle()
            val overlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.BlocklistImportPreview

            composeRule.setContent {
                MySmsTheme {
                    BlocklistImportPreviewOverlay(
                        preview = overlay.preview,
                        selectedMode = BlocklistImportMode.MERGE,
                        isApplying = true,
                        onSelectMode = {},
                        onConfirm = {},
                        onDismiss = {},
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule
                .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
                .assertExists()
            composeRule
                .onNodeWithTag("blocklist_import_mode_merge")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assertIsNotEnabled()
            composeRule
                .onNodeWithTag("blocklist_import_mode_replace")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assertIsNotEnabled()
        }

    @Test
    fun importPreview_emptyParsedFileDisablesConfirmInMergeAndReplaceModes() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()
            val invalidOnlyCsv = "number,type\n---,blacklist\n"
            viewModel.prepareBlocklistImport(
                fileNameHint = "invalid_only.csv",
                openInputStream = { ByteArrayInputStream(invalidOnlyCsv.toByteArray(StandardCharsets.UTF_8)) },
            )
            advanceUntilIdle()

            composeRule.setContent {
                val state by viewModel.uiState.collectAsState()
                MySmsTheme {
                    BlockingScreen(
                        state = state,
                        onSelectBlocklistImportMode = viewModel::selectBlocklistImportMode,
                        onConfirmBlocklistImport = viewModel::confirmBlocklistImport,
                        onDismissBlocklistImport = viewModel::dismissBlocklistImportPreview,
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag("blocklist_import_preview_empty_notice")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            composeRule
                .onNodeWithTag("blocklist_import_confirm_button")
                .assertIsNotEnabled()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

            composeRule.onNodeWithTag("blocklist_import_mode_replace").performClick()
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag("blocklist_import_preview_empty_notice")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            composeRule
                .onNodeWithTag("blocklist_import_confirm_button")
                .assertIsNotEnabled()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        }

    @Test
    fun confirmBlocklistImport_emptyParsedEntriesReturnsEarlyWithoutWipingExistingData() =
        runTest(testDispatcher) {
            repository.addRule(BlockingRuleKind.SENDER, "+15551112222")
            repository.addTrustedSender("BANKOTP")
            val viewModel = createViewModel()
            advanceUntilIdle()

            val invalidOnlyCsv = "number,type\n---,blacklist\n"
            viewModel.prepareBlocklistImport(
                fileNameHint = "invalid_only.csv",
                openInputStream = { ByteArrayInputStream(invalidOnlyCsv.toByteArray(StandardCharsets.UTF_8)) },
            )
            advanceUntilIdle()
            viewModel.selectBlocklistImportMode(BlocklistImportMode.REPLACE)

            viewModel.confirmBlocklistImport()
            advanceUntilIdle()

            assertEquals(1, repository.getAllRulesSnapshot().size)
            assertEquals(1, repository.getTrustedSenders().size)
            assertFalse(viewModel.uiState.value.isBlocklistTransferInProgress)
            val overlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.BlocklistImportPreview
            assertEquals(BlocklistImportMode.REPLACE, overlay.selectedMode)
            assertFalse(overlay.isApplying)
        }

    @Test
    fun blockingScreen_showsAccessibleTransferProgressIndicatorWhileTransferInProgress() {
        var transferInProgress by mutableStateOf(false)
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            isBlocklistTransferInProgress = transferInProgress,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("blocking_transfer_progress_indicator").assertDoesNotExist()

        transferInProgress = true
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("blocking_transfer_progress_indicator")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertContentDescriptionEquals("Transferring blocklist…")
    }

    private fun assertImportModeRadioGroupSemantics() {
        composeRule
            .onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup) and
                    hasAnyAncestor(hasTestTag("blocklist_import_preview_card")),
            ).assertExists()
        composeRule
            .onNodeWithTag("blocklist_import_mode_merge")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        composeRule
            .onNodeWithTag("blocklist_import_mode_replace")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        composeRule
            .onNodeWithTag("blocklist_import_mode_hint")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }
}
