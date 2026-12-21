package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PrivateSmsBulkSelectionBarTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `PrivateSmsBulkSelectionBar exposes Polite liveRegion, 48dp controls, and explicit test tags`() {
        var selectAllClicks = 0
        var clearClicks = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateSmsBulkSelectionBar(
                    selectedCountText = "3 selected",
                    selectAllLabel = "Select all",
                    clearSelectionLabel = "Clear",
                    onSelectAll = { selectAllClicks += 1 },
                    onClearSelection = { clearClicks += 1 },
                    barTestTag = "bulk_bar",
                    selectedCountTestTag = "bulk_count",
                    selectAllTestTag = "bulk_select_all",
                    clearSelectionTestTag = "bulk_clear",
                ) {}
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bulk_bar").assertIsDisplayed()
        composeRule
            .onNodeWithTag("bulk_count")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText("3 selected").assertIsDisplayed()

        composeRule
            .onNodeWithTag("bulk_select_all")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule
            .onNodeWithTag("bulk_clear")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, selectAllClicks)
        assertEquals(1, clearClicks)
    }

    @Test
    fun `PrivateSmsBulkSelectionBar renders clickable FlowRow bulk action buttons`() {
        var restoreClicks = 0
        var deleteClicks = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateSmsBulkSelectionBar(
                    selectedCountText = "2 selected",
                    selectAllLabel = "Select all",
                    clearSelectionLabel = "Clear",
                    onSelectAll = {},
                    onClearSelection = {},
                ) {
                    Button(
                        onClick = { restoreClicks += 1 },
                        shape = CircleShape,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("bulk_restore"),
                    ) {
                        Text("Restore")
                    }
                    OutlinedButton(
                        onClick = { deleteClicks += 1 },
                        shape = CircleShape,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("bulk_delete"),
                    ) {
                        Text("Delete")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("bulk_restore")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule
            .onNodeWithTag("bulk_delete")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, restoreClicks)
        assertEquals(1, deleteClicks)
    }

    @Test
    fun `PrivateSmsBulkSelectionBar reflows cleanly at 2x font scale with 48dp touch targets`() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    PrivateSmsBulkSelectionBar(
                        selectedCountText = "12 messages selected",
                        selectAllLabel = "Select all",
                        clearSelectionLabel = "Clear selection",
                        onSelectAll = {},
                        onClearSelection = {},
                        barTestTag = "scaled_bulk_bar",
                        selectedCountTestTag = "scaled_bulk_count",
                        selectAllTestTag = "scaled_bulk_select_all",
                        clearSelectionTestTag = "scaled_bulk_clear",
                    ) {
                        Button(
                            onClick = {},
                            shape = CircleShape,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("scaled_bulk_action"),
                        ) {
                            Text("Restore selected")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("scaled_bulk_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("scaled_bulk_count").assertIsDisplayed()
        composeRule.onNodeWithTag("scaled_bulk_select_all").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("scaled_bulk_clear").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("scaled_bulk_action").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }
}
