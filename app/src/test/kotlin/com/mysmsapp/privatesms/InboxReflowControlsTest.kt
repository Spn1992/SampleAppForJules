package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class InboxReflowControlsTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 1.0f)
    fun inboxCategoryChip_keepsSingleLineEllipsisAtStandardScale() {
        val longFolder = "Quarterly Corporate Finance & Travel Reimbursement Receipts Archive Folder"
        composeRule.setContent {
            MySmsTheme {
                InboxCategoryChip(
                    label = longFolder,
                    isSelected = true,
                    unreadCount = 4,
                    iconKey = "star",
                    accentColorKey = "amber",
                    onClick = {},
                    modifier = Modifier.testTag("category_chip_std"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("category_chip_std")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("$longFolder, 4 unread conversations")

        val layout = getTextLayoutResult(longFolder)
        assertEquals("Expected single line at 1.0f", 1, layout.lineCount)
        assertTrue("Expected ellipsis at 1.0f", layout.isLineEllipsized(0))
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun inboxCategoryAndSortChips_wrapWithoutEllipsisAndKeepSemanticsAt200PercentScale() {
        val longFolder = "Family & Travel Receipts Archive"
        var categoryClicked = false
        var selectedSort = InboxSortMode.UNREAD_FIRST

        composeRule.setContent {
            MySmsTheme {
                Column {
                    InboxCategoryChip(
                        label = longFolder,
                        isSelected = true,
                        unreadCount = 5,
                        iconKey = "star",
                        accentColorKey = "amber",
                        onClick = { categoryClicked = true },
                        modifier = Modifier.testTag("category_chip_scaled"),
                    )
                    InboxSortFilterChip(
                        selectedSortMode = selectedSort,
                        onSelectSortMode = { selectedSort = it },
                        modifier = Modifier.testTag("sort_chip_scaled"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val categoryNode =
            composeRule
                .onNodeWithTag("category_chip_scaled")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertContentDescriptionEquals("$longFolder, 5 unread conversations")
        assertTrue(categoryNode.getUnclippedBoundsInRoot().right <= 321.dp)
        val categoryLayout = assertNoClippingOrEllipsis(longFolder)
        assertTrue("Expected wrapped category label, got ${categoryLayout.lineCount}", categoryLayout.lineCount > 1)
        categoryNode.performClick()
        assertTrue(categoryClicked)

        val sortNode =
            composeRule
                .onNodeWithTag("sort_chip_scaled")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList))
        assertTrue(sortNode.getUnclippedBoundsInRoot().right <= 321.dp)
        assertNoClippingOrEllipsis("Sort: Unread first")
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 1.5f)
    fun inboxSortFilterChip_wrapsWithoutEllipsisAt150PercentScale() {
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(200.dp)) {
                    InboxSortFilterChip(
                        selectedSortMode = InboxSortMode.DEFAULT,
                        onSelectSortMode = {},
                        modifier = Modifier.testTag("sort_chip_150"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val sortNode =
            composeRule
                .onNodeWithTag("sort_chip_150")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList))
        assertTrue(sortNode.getUnclippedBoundsInRoot().right <= 201.dp)
        val layout = assertNoClippingOrEllipsis("Sort: Newest first")
        assertTrue("Expected wrapped sort label in constrained 200dp width, got ${layout.lineCount}", layout.lineCount > 1)
    }

    private fun assertNoClippingOrEllipsis(text: String): TextLayoutResult {
        val layout = getTextLayoutResult(text)
        assertEquals("Expected relaxed maxLines for '$text'", Int.MAX_VALUE, layout.layoutInput.maxLines)
        assertFalse("Expected '$text' without vertical overflow", layout.didOverflowHeight)
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected line $line of '$text' not to be ellipsized", layout.isLineEllipsized(line))
            assertTrue(
                "Expected line $line of '$text' to fit within layout width " +
                    "(lineRight=${layout.getLineRight(line)}, width=${layout.size.width})",
                layout.getLineRight(line) <= layout.size.width + 1f,
            )
        }
        return layout
    }

    private fun getTextLayoutResult(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        val resolved =
            composeRule
                .onNodeWithText(text, useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layouts) == true
        assertTrue("Expected TextLayoutResult for '$text'", resolved && layouts.isNotEmpty())
        return layouts.first()
    }
}
