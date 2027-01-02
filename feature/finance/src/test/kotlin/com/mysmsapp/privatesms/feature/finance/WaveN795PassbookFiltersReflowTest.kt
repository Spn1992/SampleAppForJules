package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN795PassbookFiltersReflowTest {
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
    @Suppress("LongMethod")
    fun passbookActivityFiltersBar_wrapsAllChipGroupsAndKeepsDirectionRadioGroup() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookActivityFiltersBar(
                        searchQuery = "",
                        directionFilter = PassbookDirectionFilter.ALL,
                        activitySortOrder = PassbookActivitySortOrder.NEWEST_FIRST,
                        availableCurrencyCodes = listOf("INR", "USD"),
                        selectedCurrencyCode = null,
                        availableTags = listOf("rent", "travel", "groceries", "reimbursable"),
                        selectedTag = null,
                        selectedCategoryKey = null,
                        customCategories = listOf(PassbookCustomCategory(id = "work", label = "Work")),
                        minAmountPaise = null,
                        maxAmountPaise = null,
                        hideBalances = false,
                        onSearchQueryChange = {},
                        onSelectDirectionFilter = {},
                        onSelectActivitySortOrder = {},
                        onToggleCurrencyFilter = {},
                        onToggleTagFilter = {},
                        onToggleCategoryKeyFilter = {},
                        onOpenAmountFilterClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Inline bar keeps only Search + Filters pill; opening Filters reveals all chip groups in the sheet
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET).assertIsDisplayed()

        // Verify SectionHeader headings and localized Done dismiss label
        val headingMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        listOf("Filters", "Direction", "Currency and amount", "Category", "Tags", "Sort and reconciliation").forEach { title ->
            composeRule
                .onNode(hasText(title) and headingMatcher)
                .performScrollTo()
                .assertIsDisplayed()
        }
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Done")

        val groupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        val directionTags = PassbookDirectionFilter.entries.map { "passbook_direction_${it.name}" }
        directionTags.forEach { tag ->
            composeRule
                .onNode(hasTestTag(tag) and hasAnyAncestor(groupMatcher))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }
        composeRule
            .onNode(hasTestTag("passbook_currency_filter_INR") and hasAnyAncestor(groupMatcher))
            .assertDoesNotExist()

        // Custom category is initially hidden behind the >6 progressive disclosure toggle
        val customWorkTag = "passbook_category_${PassbookCategoryKey.custom("work").rawKey}"
        composeRule.onNodeWithTag(customWorkTag).assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_CATEGORY_TOGGLE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val secondaryTags =
            listOf(
                "passbook_currency_filter_INR",
                "passbook_currency_filter_USD",
                "passbook_amount_filter_chip",
                "passbook_category_${PassbookExpenseCategory.FOOD_AND_DINING.name}",
                customWorkTag,
            )
        val tagFilterTags = listOf("rent", "travel", "groceries", "reimbursable").map { "passbook_tag_filter_$it" }

        assertAllWithinRoot(directionTags)
        assertAllWithinRoot(secondaryTags, expectMultiRow = true)
        assertAllWithinRoot(tagFilterTags, expectMultiRow = true)
    }

    @Test
    fun passbookActivityFilterSheet_collapsedCategorySectionKeepsSelectedOverflowCategoryVisible() {
        val customWorkKey = PassbookCategoryKey.custom("work")
        composeRule.setContent {
            MySmsTheme {
                PassbookActivityFilterSheet(
                    directionFilter = PassbookDirectionFilter.ALL,
                    activitySortOrder = PassbookActivitySortOrder.NEWEST_FIRST,
                    availableCurrencyCodes = listOf("INR"),
                    selectedCurrencyCode = null,
                    availableTags = emptyList(),
                    selectedTag = null,
                    selectedCategoryKey = customWorkKey,
                    customCategories = listOf(PassbookCustomCategory(id = "work", label = "Work")),
                    minAmountPaise = null,
                    maxAmountPaise = null,
                    hideBalances = false,
                    onSelectDirectionFilter = {},
                    onSelectActivitySortOrder = {},
                    onToggleCurrencyFilter = {},
                    onToggleTagFilter = {},
                    onToggleCategoryKeyFilter = {},
                    onOpenAmountFilterClick = {},
                    onClearAll = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("passbook_category_${customWorkKey.rawKey}")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_CATEGORY_TOGGLE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    private fun assertAllWithinRoot(
        tags: List<String>,
        expectMultiRow: Boolean = false,
    ) {
        composeRule.onNodeWithTag(tags.first()).performScrollTo()
        composeRule.waitForIdle()
        val rootBounds =
            composeRule
                .onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET)
                .fetchSemanticsNode()
                .boundsInRoot
        val boundsList =
            tags.map { tag ->
                val node =
                    composeRule
                        .onNodeWithTag(tag)
                        .performScrollTo()
                        .assertIsDisplayed()
                        .assertHeightIsAtLeast(48.dp)
                node.fetchSemanticsNode().boundsInRoot
            }
        boundsList.forEachIndexed { index, bounds ->
            assertTrue(
                "Chip ${tags[index]} exceeded horizontal bounds ($bounds vs $rootBounds)",
                bounds.left >= rootBounds.left - 1f && bounds.right <= rootBounds.right + 1f,
            )
        }
        if (expectMultiRow) {
            composeRule.onNodeWithTag(tags.first()).performScrollTo()
            composeRule.waitForIdle()
            val firstBounds = composeRule.onNodeWithTag(tags.first()).fetchSemanticsNode().boundsInRoot
            val lastBounds = composeRule.onNodeWithTag(tags.last()).fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Expected multi-row wrapping at 320dp / 2.0f fontScale ($firstBounds vs $lastBounds)",
                lastBounds.top >= firstBounds.bottom - 1f,
            )
        }
    }
}
