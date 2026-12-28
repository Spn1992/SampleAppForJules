package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN799PassbookTrackersTabTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun trackersTab_rendersAllTrackerCards_opensModals_andPreservesSharedStateWithoutAnalyticsRecompute() {
        val vm = createSeededTrackersViewModel()
        setTrackersScreenContent(vm)

        val cache = vm.uiState.value.derivedCache
        val countsBefore = analyticsCounts(cache)

        composeRule.onNodeWithTag(PassbookTabTestTags.TRACKERS_TAB).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookTabTestTags.TRACKERS_TAB).assertIsSelected()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR).assertDoesNotExist()
        composeRule.onNodeWithTag("passbook_period_header_card").assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookTabTestTags.TRACKERS_SCOPE_CAPTION).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_FILTER_BADGE, useUnmergedTree = true).assertIsDisplayed()
        assertEquals(countsBefore, analyticsCounts(cache))

        composeRule.onNodeWithTag(PassbookNetWorthTestTags.SUMMARY_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("net_worth_trend_card")
        composeRule.onNodeWithTag(PassbookNetWorthTestTags.TREND_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("iou_ledger_card")
        composeRule.onNodeWithTag(PassbookIouTestTags.SECTION_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("savings_goals_card")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.SECTION_CARD).assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.ADD_GOAL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_NAME_INPUT).assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("passbook_tab_bar")
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.SECTION_CARD).assertDoesNotExist()
    }

    private fun createSeededTrackersViewModel(): PassbookViewModel {
        val vm = PassbookViewModel()
        runBlocking {
            vm.ingestMessages(
                messages = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
                referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
        }
        vm.setSearchQuery("Swiggy")
        val hdfcId =
            vm.uiState.value.summary.accounts
                .first()
                .accountId
        vm.toggleAccountFilter(hdfcId)
        return vm
    }

    private fun setTrackersScreenContent(vm: PassbookViewModel) {
        composeRule.setContent {
            MySmsTheme {
                val uiState by vm.uiState.collectAsState()
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onToggleAccountFilter = vm::toggleAccountFilter,
                    selectedTab = uiState.selectedTab,
                    onSelectTab = vm::selectTab,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun analyticsCounts(cache: PassbookDerivedCache): List<Int> =
        listOf(
            cache.categoryTotalsComputeCount.get(),
            cache.topMerchantSpendsComputeCount.get(),
            cache.spendTrendComparisonComputeCount.get(),
            cache.cashflowTrendSummaryComputeCount.get(),
            cache.recurringBillsSummaryComputeCount.get(),
        )

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi")
    fun tabBar_narrow320dpAt100PercentFontScale_rendersAllFourLabelsWithoutClipping() {
        assertAllFourTabLabelsUnclipped(fontScale = 1.0f)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi")
    fun tabBar_narrow320dpAt200PercentFontScale_rendersAllFourLabelsWithoutClipping() {
        assertAllFourTabLabelsUnclipped(fontScale = 2.0f)
    }

    private fun assertAllFourTabLabelsUnclipped(fontScale: Float) {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
            ) {
                MySmsTheme {
                    PassbookTabBar(
                        selectedTab = PassbookTab.TRACKERS,
                        activeFilterCount = 2,
                        onSelectTab = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val barBounds = composeRule.onNodeWithTag(PassbookTabTestTags.TAB_BAR).fetchSemanticsNode().boundsInRoot
        val tagsAndLabels =
            listOf(
                PassbookTabTestTags.OVERVIEW_TAB to "Overview",
                PassbookTabTestTags.ACTIVITY_TAB to "Activity",
                PassbookTabTestTags.BUDGETS_BILLS_TAB to "Budgets",
                PassbookTabTestTags.TRACKERS_TAB to "Trackers",
            )
        val tabBounds =
            tagsAndLabels.map { (tag, _) ->
                val node = composeRule.onNodeWithTag(tag)
                node.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                val bounds = node.fetchSemanticsNode().boundsInRoot
                assertTrue("Tab $tag left outside bar", bounds.left >= barBounds.left - 1f)
                assertTrue("Tab $tag right outside bar", bounds.right <= barBounds.right + 1f)
                bounds
            }
        assertNoTabOverlap(tabBounds, fontScale)
        tagsAndLabels.forEachIndexed { index, (_, label) ->
            assertLabelFitsInsideTab(label, tabBounds[index], fontScale)
        }
    }

    private fun assertNoTabOverlap(
        tabBounds: List<androidx.compose.ui.geometry.Rect>,
        fontScale: Float,
    ) {
        for (i in tabBounds.indices) {
            for (j in i + 1 until tabBounds.size) {
                val hOverlap = tabBounds[i].right > tabBounds[j].left + 1f && tabBounds[j].right > tabBounds[i].left + 1f
                val vOverlap = tabBounds[i].bottom > tabBounds[j].top + 1f && tabBounds[j].bottom > tabBounds[i].top + 1f
                assertFalse("Tabs $i and $j overlapped at fontScale=$fontScale", hOverlap && vOverlap)
            }
        }
    }

    private fun assertLabelFitsInsideTab(
        label: String,
        containerBounds: androidx.compose.ui.geometry.Rect,
        fontScale: Float,
    ) {
        val textNode = composeRule.onNodeWithText(label, useUnmergedTree = true)
        textNode.assertIsDisplayed()
        val textSemanticsNode = textNode.fetchSemanticsNode()
        val textBounds = textSemanticsNode.boundsInRoot
        assertTrue("Label '$label' left outside tab at fontScale=$fontScale", textBounds.left >= containerBounds.left - 1f)
        assertTrue("Label '$label' right outside tab at fontScale=$fontScale", textBounds.right <= containerBounds.right + 1f)
        assertTrue("Label '$label' top outside tab at fontScale=$fontScale", textBounds.top >= containerBounds.top - 1f)
        assertTrue("Label '$label' bottom outside tab at fontScale=$fontScale", textBounds.bottom <= containerBounds.bottom + 1f)

        val layoutResults = mutableListOf<TextLayoutResult>()
        val action = textSemanticsNode.config.getOrNull(SemanticsActions.GetTextLayoutResult)
        assertNotNull("Missing GetTextLayoutResult for '$label'", action)
        action?.action?.invoke(layoutResults)
        assertTrue("Empty TextLayoutResult for '$label'", layoutResults.isNotEmpty())
        val layout = layoutResults.first()
        val maxLineRight = (0 until layout.lineCount).maxOfOrNull { layout.getLineRight(it) } ?: 0f
        val ellipsized = (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
        val clipped = layout.didOverflowHeight || ellipsized || maxLineRight > containerBounds.width + 1f
        assertFalse(
            "Tab label '$label' clipped at fontScale=$fontScale " +
                "(lines=${layout.lineCount}, size=${layout.size.width}x${layout.size.height}, " +
                "maxLineRight=$maxLineRight, tabWidth=${containerBounds.width}, " +
                "hOverflow=${layout.didOverflowHeight}, ellipsized=$ellipsized)",
            clipped,
        )
    }
}
