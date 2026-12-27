package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxSortFilterChipSemanticsTest {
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

    @Test
    fun inboxSortFilterChip_defaultMode_exposesVisibleLabelWithoutOverridingContentDescription() {
        composeRule.setContent {
            MySmsTheme {
                InboxSortFilterChip(
                    selectedSortMode = InboxSortMode.DEFAULT,
                    onSelectSortMode = {},
                    modifier = Modifier.testTag("inbox_sort_chip"),
                )
            }
        }

        val chipNode =
            composeRule
                .onNodeWithTag("inbox_sort_chip")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList))
                .fetchSemanticsNode()

        val mergedText =
            chipNode.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(separator = " ") { it.text }
                .orEmpty()
        assertEquals("Sort: Newest first", mergedText)
        assertNull(chipNode.config.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(
            "Choose conversation sort order",
            chipNode.config.getOrNull(SemanticsActions.OnClick)?.label,
        )
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun inboxSortFilterChip_customMode_exposesVisibleLabelAndPassesSemanticsInvariants() {
        composeRule.setContent {
            MySmsTheme {
                InboxSortFilterChip(
                    selectedSortMode = InboxSortMode.UNREAD_FIRST,
                    onSelectSortMode = {},
                    modifier = Modifier.testTag("inbox_sort_chip_custom"),
                )
            }
        }

        val chipNode =
            composeRule
                .onNodeWithTag("inbox_sort_chip_custom")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList))
                .fetchSemanticsNode()

        val mergedText =
            chipNode.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(separator = " ") { it.text }
                .orEmpty()
        assertEquals("Sort: Unread first", mergedText)
        assertNull(chipNode.config.getOrNull(SemanticsProperties.ContentDescription))
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }
}
