package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h480dp-xxhdpi")
class WaveN45SaveSearchDialogReflowA11yTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun saveSearchPresetDialog_scrollsLongUnwrappedSummaryAndKeeps48dpActionsClickableAt200PercentScaleAnd320dp() {
        var confirmedName: String? = null
        var dismissed = false
        val longSummary =
            "\"quarterly tax invoice\" · Unread · Starred · Has attachment · " +
                "From: Finance Operations Team · Last 90 days · SIM 1"

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    SaveSearchPresetDialog(
                        initialName = "Quarterly Tax Invoices",
                        summaryText = longSummary,
                        onConfirm = { confirmedName = it },
                        onDismissRequest = { dismissed = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("save_search_dialog")
            .assertIsDisplayed()

        composeRule
            .onNodeWithText("Save search")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithText(longSummary)
            .performScrollTo()
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag("save_search_name_input")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag("save_search_dialog_confirm")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertHasClickAction()
            .performClick()
        assertEquals("Quarterly Tax Invoices", confirmedName)

        composeRule
            .onNodeWithTag("save_search_dialog_cancel")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertHasClickAction()
            .performClick()
        assertTrue(dismissed)
    }

    @Test
    fun saveSearchPresetDialog_editingModeKeepsAllThree48dpActionsClickableAt200PercentScaleAnd320dp() {
        var unsaved = false
        var confirmed = false
        var dismissed = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    SaveSearchPresetDialog(
                        initialName = "Important Receipts",
                        summaryText = "\"receipt\" · Starred · Has PDF attachment · All folders",
                        isEditingExisting = true,
                        onConfirm = { confirmed = true },
                        onUnsave = { unsaved = true },
                        onDismissRequest = { dismissed = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Edit saved search")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        listOf(
            "save_search_dialog_confirm",
            "save_search_dialog_cancel",
            "save_search_dialog_unsave",
        ).forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertHasClickAction()
                .performClick()
        }

        assertTrue(confirmed)
        assertTrue(dismissed)
        assertTrue(unsaved)
    }
}
