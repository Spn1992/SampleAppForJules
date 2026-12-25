package com.mysmsapp.privatesms.feature.finance

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookPdfExportUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun exportDialog_supportsCsvAndPdfFormatSelectionWithRadioSemanticsAnd48dpTargets() {
        val state = PassbookUiState.empty().copy(showExportCsvDialog = true)
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                )
            }
        }

        val csvFormatNode = composeRule.onNodeWithTag("passbook_export_format_csv")
        val pdfFormatNode = composeRule.onNodeWithTag("passbook_export_format_pdf")
        val activeScopeNode = composeRule.onNodeWithTag("passbook_export_scope_active_filtered")
        val fullScopeNode = composeRule.onNodeWithTag("passbook_export_scope_full_settled")

        csvFormatNode
            .assertIsDisplayed()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        pdfFormatNode
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        activeScopeNode
            .assertIsDisplayed()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
        fullScopeNode
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithText("Export unencrypted CSV").assertIsDisplayed()

        pdfFormatNode.performClick()
        fullScopeNode.performClick()
        composeRule.waitForIdle()

        pdfFormatNode.assertIsSelected()
        csvFormatNode.assertIsNotSelected()
        fullScopeNode.assertIsSelected()
        composeRule.onNodeWithText("Export unencrypted PDF").assertIsDisplayed()
    }

    @Test
    fun pdfExportFeedback_rendersAccessiblePoliteLiveRegionAnnouncingCountAndFormat() {
        val state =
            PassbookUiState.empty().copy(
                csvExportFeedback =
                    PassbookCsvExportFeedback.Success(
                        exportedCount = 12,
                        scope = PassbookCsvExportScope.ACTIVE_FILTERED,
                        format = PassbookExportFormat.PDF,
                    ),
            )
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("passbook_csv_export_feedback")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithText("Exported 12 settled transactions to unencrypted PDF statement (Active filtered view).")
            .assertIsDisplayed()
    }

    @Test
    fun pdfExportErrorFeedback_rendersAccessibleErrorBanner() {
        val state =
            PassbookUiState.empty().copy(
                csvExportFeedback = PassbookCsvExportFeedback.PdfFailed,
            )
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("passbook_csv_export_feedback")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText("PDF statement export failed").assertIsDisplayed()
    }
}
