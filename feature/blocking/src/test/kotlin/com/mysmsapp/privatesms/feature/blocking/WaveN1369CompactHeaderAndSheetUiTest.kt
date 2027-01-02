package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1369CompactHeaderAndSheetUiTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun populatedTab_showsCompactSummaryBarAndSurfacesFirstRuleWithoutStackedCards() {
        val rules = sampleRules(count = 3)
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.BLOCK_RULES,
                            contentState = BlockingContentState.Populated(rules),
                            spamStats =
                                SpamProtectionStats(
                                    totalQuarantinedCount = 5,
                                    ruleBlockedCount = 2,
                                    spamDetectedCount = 3,
                                    activeRulesCount = 3,
                                ),
                            unknownSenderQuarantineMode = UnknownSenderQuarantineMode.LINKS_ONLY,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("blocking_protection_summary_bar").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("blocking_protection_summary_bar_subtitle", useUnmergedTree = true)
            .assertTextContains("3 active rules", substring = true)
            .assertTextContains("5 blocked", substring = true)
            .assertTextContains("Links only", substring = true)
        composeRule.onNodeWithTag("blocking_rules_search_input").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_rule_kind_filter_chip").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("block_rule_item_rule-0").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_carrier_honesty_card").assertDoesNotExist()
        composeRule.onNodeWithTag("blocking_spam_stats_card").assertDoesNotExist()
        composeRule.onNodeWithTag("blocking_unknown_sender_quarantine_card").assertDoesNotExist()
        composeRule.onNodeWithTag("blocking_trusted_senders_card").assertDoesNotExist()
        composeRule.onNodeWithTag("blocking_system_sync_card").assertDoesNotExist()
    }

    @Test
    fun protectionSummaryBar_opensProtectionSheetWithAllCardsInEmptyAndPopulatedStates() {
        var contentState by mutableStateOf<BlockingContentState>(BlockingContentState.Empty)
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.BLOCK_RULES,
                            contentState = contentState,
                            trustedSenders = listOf("HDFCBK"),
                            isSystemBlocklistAvailable = true,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        assertProtectionSheetContentsAndClose()

        contentState = BlockingContentState.Populated(sampleRules(count = 50))
        composeRule.waitForIdle()

        assertProtectionSheetContentsAndClose()
    }

    @Test
    fun ruleKindPickerChip_opensRadioSheetWithAllAndEightRuleKindsAndUpdatesSelection() {
        var selectedKind by mutableStateOf<BlockingRuleKind?>(null)
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.BLOCK_RULES,
                            contentState = BlockingContentState.Populated(sampleRules(count = 2)),
                            selectedRuleKindFilter = selectedKind,
                        ),
                    onSelectRuleKindFilter = { selectedKind = it },
                )
            }
        }
        composeRule.waitForIdle()

        val buttonMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val noSelectedMatcher = SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected)
        val noToggleableMatcher = SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState)

        composeRule
            .onNodeWithTag("blocking_rule_kind_filter_chip")
            .assertIsDisplayed()
            .assert(buttonMatcher)
            .assert(noSelectedMatcher)
            .assert(noToggleableMatcher)
            .assertTextContains("All", substring = true)
            .performClick()
        composeRule.waitForIdle()

        val groupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        val radioMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        composeRule.onNodeWithTag("blocking_rule_kind_picker_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_rule_kind_picker_list").assert(groupMatcher)
        composeRule
            .onNode(hasTestTag("blocking_filter_ALL") and hasAnyAncestor(groupMatcher))
            .assert(radioMatcher)
            .assertHeightIsAtLeast(48.dp)
            .assertIsSelected()
        for (kind in BlockingRuleKind.entries) {
            composeRule
                .onNode(hasTestTag("blocking_filter_${kind.name}") and hasAnyAncestor(groupMatcher))
                .performScrollTo()
                .assert(radioMatcher)
                .assertHeightIsAtLeast(48.dp)
        }

        composeRule.onNodeWithTag("blocking_filter_REGEX").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(BlockingRuleKind.REGEX, selectedKind)
        composeRule.onNodeWithTag("blocking_rule_kind_picker_sheet").assertDoesNotExist()
        composeRule
            .onNodeWithTag("blocking_rule_kind_filter_chip")
            .assert(buttonMatcher)
            .assert(noSelectedMatcher)
            .assert(noToggleableMatcher)
            .assertTextContains("Advanced pattern", substring = true)
    }

    @Test
    fun searchSelectAndFilterChip_areHiddenInEmptyLoadingErrorAndShownInPopulatedAndFilteredEmpty() {
        var contentState by mutableStateOf<BlockingContentState>(BlockingContentState.Empty)
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = BlockingUiState(selectedTab = BlockingTab.BLOCK_RULES, contentState = contentState),
                )
            }
        }

        for (hiddenState in listOf(
            BlockingContentState.Empty,
            BlockingContentState.Loading,
            BlockingContentState.Error("Failed"),
        )) {
            contentState = hiddenState
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("blocking_protection_summary_bar").assertIsDisplayed()
            composeRule.onNodeWithTag("blocking_rules_search_input").assertDoesNotExist()
            composeRule.onNodeWithTag("blocking_rules_select_btn").assertDoesNotExist()
            composeRule.onNodeWithTag("blocking_rule_kind_filter_chip").assertDoesNotExist()
        }

        contentState = BlockingContentState.FilteredEmpty(activeFilter = BlockingRuleKind.KEYWORD)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_rules_search_input").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_rule_kind_filter_chip").assertIsDisplayed()

        contentState = BlockingContentState.Populated(sampleRules(count = 1))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_rules_search_input").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_rules_select_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_rule_kind_filter_chip").assertIsDisplayed()
    }

    @Test
    fun blockRuleCard_placesSwitchAndDeleteSideBySideWithCardTapEditAndTalkBackLabel() {
        val edited = mutableListOf<String>()
        val removed = mutableListOf<String>()
        val rule = sampleRules(count = 1).first()
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.BLOCK_RULES,
                            contentState = BlockingContentState.Populated(listOf(rule)),
                        ),
                    onEditRule = { edited += it.ruleId },
                    onRequestRemoveRule = { removed += it.ruleId },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("edit_block_rule_rule-0").assertDoesNotExist()
        val switchNode =
            composeRule
                .onNodeWithTag("toggle_block_rule_rule-0")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        val deleteNode =
            composeRule
                .onNodeWithTag("remove_block_rule_rule-0")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        val switchBounds = switchNode.getUnclippedBoundsInRoot()
        val deleteBounds = deleteNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Delete button to the right of Switch without overlap",
            deleteBounds.left >= switchBounds.right,
        )
        assertTrue(
            "Expected Switch and Delete button aligned on one row",
            abs(switchBounds.top.value - deleteBounds.top.value) <= 12f,
        )

        val contentNode = composeRule.onNodeWithTag("block_rule_content_rule-0").fetchSemanticsNode()
        val clickLabel = contentNode.config[SemanticsActions.OnClick].label
        assertTrue("Expected TalkBack edit label, got $clickLabel", clickLabel?.contains("Edit") == true)

        composeRule.onNodeWithTag("block_rule_content_rule-0").performClick()
        deleteNode.performClick()
        assertEquals(listOf("rule-0"), edited)
        assertEquals(listOf("rule-0"), removed)
    }

    @Test
    fun compactHeaderAndCard_reflowAt200PercentFontScaleWithoutClippingOrOverlap() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    BlockingScreen(
                        state =
                            BlockingUiState(
                                selectedTab = BlockingTab.BLOCK_RULES,
                                contentState = BlockingContentState.Populated(sampleRules(count = 1)),
                                unknownSenderQuarantineMode = UnknownSenderQuarantineMode.LINKS_ONLY,
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val rootRight =
            composeRule
                .onRoot()
                .fetchSemanticsNode()
                .boundsInRoot.right
        val barBounds =
            composeRule
                .onNodeWithTag("blocking_protection_summary_bar")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        val chipBounds =
            composeRule
                .onNodeWithTag("blocking_rule_kind_filter_chip")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue("Summary bar clipped right", barBounds.right <= rootRight + 1f)
        assertTrue("Rule-type chip clipped right", chipBounds.right <= rootRight + 1f)
        assertTrue("Chip overlaps summary bar", chipBounds.top >= barBounds.bottom - 1f)
    }

    private fun assertProtectionSheetContentsAndClose() {
        composeRule.onNodeWithTag("blocking_protection_summary_bar").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_protection_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_carrier_honesty_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_spam_stats_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_unknown_sender_quarantine_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_trusted_senders_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_system_sync_card").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag("blocking_protection_sheet_close_btn")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_protection_sheet").assertDoesNotExist()
    }
}

private fun sampleRules(count: Int): List<BlockRuleItem> =
    List(count) { index ->
        BlockRuleItem(
            ruleId = "rule-$index",
            type = BlockRuleType.SENDER,
            pattern = "+180055501%02d".format(index),
            createdAtEpochMillis = 1_760_000_000_000L + index,
            isEnabled = true,
        )
    }
