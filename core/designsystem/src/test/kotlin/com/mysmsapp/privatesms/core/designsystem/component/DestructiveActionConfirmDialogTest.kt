package com.mysmsapp.privatesms.core.designsystem.component

import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class DestructiveActionConfirmDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun appliesOptionalImpactSummaryContentDescription() {
        composeRule.setContent {
            MySmsTheme {
                DestructiveActionConfirmDialog(
                    title = "Delete expense?",
                    impactSummary = "Delete Coffee (••••)?",
                    impactSummaryContentDescription = "Delete Coffee (hidden amount)?",
                    confirmLabel = "Delete",
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Delete Coffee (••••)?")
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("Delete Coffee (hidden amount)?"),
                ),
            )
    }
}
