package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1209BlockRulesUiAndBackHandlerTest {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val sampleRules =
        listOf(
            BlockRuleItem(
                ruleId = "r1",
                type = BlockRuleType.SENDER,
                pattern = "+15551110001",
                createdAtEpochMillis = 1_000L,
                isEnabled = true,
            ),
            BlockRuleItem(
                ruleId = "r2",
                type = BlockRuleType.KEYWORD,
                pattern = "instant loan",
                createdAtEpochMillis = 1_001L,
                isEnabled = false,
            ),
        )

    @Test
    fun selectButtonAndLongPress_enterSelectionModeAndPinBulkActionBarWithoutNestedInteractives() {
        var uiState by mutableStateOf(
            BlockingUiState(
                selectedTab = BlockingTab.BLOCK_RULES,
                contentState = BlockingContentState.Populated(sampleRules),
            ),
        )
        var pausedCount = 0
        var resumedCount = 0
        var deleteRequestedCount = 0

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = uiState,
                    onEnterRuleSelectionMode = { uiState = uiState.copy(isRuleSelectionMode = true) },
                    onToggleRuleSelection = { id ->
                        val next = if (id in uiState.selectedRuleIds) uiState.selectedRuleIds - id else uiState.selectedRuleIds + id
                        uiState = uiState.copy(selectedRuleIds = next, isRuleSelectionMode = true)
                    },
                    onSelectAllVisibleRules = {
                        uiState = uiState.copy(selectedRuleIds = sampleRules.map { it.ruleId }.toSet(), isRuleSelectionMode = true)
                    },
                    onClearRuleSelection = {
                        uiState = uiState.copy(selectedRuleIds = emptySet(), isRuleSelectionMode = false)
                    },
                    onPauseSelectedRules = { pausedCount++ },
                    onResumeSelectedRules = { resumedCount++ },
                    onRequestDeleteSelectedRules = { deleteRequestedCount++ },
                )
            }
        }
        composeRule.waitForIdle()
        assertNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode())

        composeRule
            .onNodeWithTag("blocking_rules_select_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag("blocking_rules_selection_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_rules_bulk_pause_btn").assertIsNotEnabled()
        composeRule.onNodeWithTag("blocking_rules_clear_selection_btn").performClick()
        composeRule.onNodeWithTag("blocking_rules_selection_bar").assertDoesNotExist()

        composeRule.onNodeWithTag("block_rule_content_r1").performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode())
        assertNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode())

        composeRule.onNodeWithTag("blocking_rules_selection_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_rules_select_all_btn").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag("blocking_rules_selected_count").assertTextContains("2 selected")
        composeRule.onNodeWithTag("blocking_rules_bulk_pause_btn").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag("blocking_rules_bulk_resume_btn").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag("blocking_rules_bulk_delete_btn").assertHeightIsAtLeast(48.dp).performClick()

        assertEquals(1, pausedCount)
        assertEquals(1, resumedCount)
        assertEquals(1, deleteRequestedCount)
    }

    @Test
    fun searchBarFilteredEmptyStateAndClearFilters_resetsQueryAndKindFilter() {
        var uiState by mutableStateOf(
            BlockingUiState(
                selectedTab = BlockingTab.BLOCK_RULES,
                contentState = BlockingContentState.FilteredEmpty(activeFilter = BlockingRuleKind.KEYWORD, searchQuery = "nomatch"),
                ruleSearchQuery = "nomatch",
                selectedRuleKindFilter = BlockingRuleKind.KEYWORD,
            ),
        )
        var clearedFilters = false

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = uiState,
                    onRuleSearchQueryChange = { uiState = uiState.copy(ruleSearchQuery = it) },
                    onClearRuleFilters = {
                        clearedFilters = true
                        uiState =
                            uiState.copy(
                                ruleSearchQuery = "",
                                selectedRuleKindFilter = null,
                                contentState = BlockingContentState.Populated(sampleRules),
                            )
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("blocking_rules_search_input").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_rules_search_clear_btn").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("blocking_filtered_empty_state").assertIsDisplayed()
        composeRule
            .onNodeWithTag("blocking_clear_filter_button")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertTrue(clearedFilters)
        assertEquals("", uiState.ruleSearchQuery)
        composeRule.onNodeWithTag("blocking_rules_list").assertIsDisplayed()
    }

    @Test
    fun bulkDeleteConfirmationDialogAndUndoBanner_displayExactCountAndTriggerCallbacks() {
        var confirmed = false
        var undone = false
        var uiState by mutableStateOf(
            BlockingUiState(
                selectedTab = BlockingTab.BLOCK_RULES,
                contentState = BlockingContentState.Populated(sampleRules),
                activeOverlay = BlockingOverlayState.ConfirmBulkDeleteRules(ruleIds = listOf("r1", "r2")),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = uiState,
                    onConfirmBulkDeleteRules = {
                        confirmed = true
                        val bannerMsg = "Removed 2 block rules."
                        uiState =
                            uiState.copy(
                                activeOverlay = BlockingOverlayState.None,
                                statusBannerMessage = bannerMsg,
                                pendingBulkDeleteRulesUndo =
                                    PendingBulkDeleteRulesUndo(
                                        deletedRules =
                                            listOf(
                                                BlockRuleEntity("r1", "SENDER", "+15551110001", "+15551110001", 1L, 1L, true),
                                                BlockRuleEntity("r2", "KEYWORD", "instant loan", "instant loan", 1L, 1L, false),
                                            ),
                                        bannerMessage = bannerMsg,
                                    ),
                            )
                    },
                    onUndoBulkDeleteRules = { undone = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("blocking_confirm_bulk_delete_rules_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Remove 2 rules").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_confirm_bulk_delete_rules_confirm").performClick()
        composeRule.waitForIdle()

        assertTrue(confirmed)
        composeRule
            .onNodeWithTag("blocking_status_banner_undo")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(undone)
    }

    @Test
    fun backHandlerPriority_exitsSelectionModeThenClearsQueryThenResetsKindFilterThenDelegates() {
        var uiState by mutableStateOf(
            BlockingUiState(
                selectedTab = BlockingTab.BLOCK_RULES,
                contentState = BlockingContentState.Populated(sampleRules),
                ruleSearchQuery = "loan",
                selectedRuleKindFilter = BlockingRuleKind.KEYWORD,
                selectedRuleIds = setOf("r2"),
                isRuleSelectionMode = true,
            ),
        )
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                BlockingScreen(
                    state = uiState,
                    onRuleSearchQueryChange = { uiState = uiState.copy(ruleSearchQuery = it) },
                    onSelectRuleKindFilter = { uiState = uiState.copy(selectedRuleKindFilter = it) },
                    onClearRuleSelection = { uiState = uiState.copy(selectedRuleIds = emptySet(), isRuleSelectionMode = false) },
                )
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertFalse(uiState.isRuleSelectionMode)
        assertTrue(uiState.selectedRuleIds.isEmpty())
        assertEquals("loan", uiState.ruleSearchQuery)
        assertEquals(BlockingRuleKind.KEYWORD, uiState.selectedRuleKindFilter)
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        assertEquals("", uiState.ruleSearchQuery)
        assertEquals(BlockingRuleKind.KEYWORD, uiState.selectedRuleKindFilter)
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        assertEquals(null, uiState.selectedRuleKindFilter)
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        assertEquals(1, parentBackCount.get())
    }

    private fun triggerSystemBack() {
        composeRule.runOnIdle {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
    }

    private fun assertNoNestedInteractiveNodes(root: SemanticsNode) {
        fun SemanticsNode.isInteractive(): Boolean = SemanticsActions.OnClick in config || SemanticsProperties.ToggleableState in config

        fun walk(
            node: SemanticsNode,
            interactiveAncestor: SemanticsNode?,
        ) {
            val currentIsInteractive = node.isInteractive()
            if (currentIsInteractive && interactiveAncestor != null) {
                fail("Nested interactive semantics node ${node.config} found inside ancestor ${interactiveAncestor.config}")
            }
            val nextAncestor = if (currentIsInteractive) node else interactiveAncestor
            node.children.forEach { child -> walk(child, nextAncestor) }
        }

        walk(root, interactiveAncestor = null)
    }
}
