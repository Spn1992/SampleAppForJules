package com.mysmsapp.privatesms.feature.finance

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookPdfExportUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun toolbarExportButton_usesFormatNeutralExportLabelWith48dpTarget() {
        val state = PassbookUiState.empty().copy(selectedTab = PassbookTab.ACTIVITY)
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
                    onRequestExportCsv = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON))
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_export_csv_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextEquals("Export")
        composeRule.onNodeWithText("Export CSV").assertDoesNotExist()
    }

    @Test
    fun exportDialog_usesFormatNeutralCopyForBothCsvAndPdfWithRadioSemanticsAnd48dpTargets() {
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

        // Format-neutral title and warning are shown immediately even while CSV is selected
        composeRule.onNodeWithText("Export passbook statement?").assertIsDisplayed()
        composeRule.onNodeWithText("Export passbook CSV?").assertDoesNotExist()
        composeRule
            .onNodeWithText("Warning: Exported files are NOT encrypted.", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("Export unencrypted CSV").assertIsDisplayed()

        pdfFormatNode.performClick()
        fullScopeNode.performClick()
        composeRule.waitForIdle()

        pdfFormatNode.assertIsSelected()
        csvFormatNode.assertIsNotSelected()
        fullScopeNode.assertIsSelected()
        composeRule.onNodeWithText("Export passbook statement?").assertIsDisplayed()
        composeRule
            .onNodeWithText("Warning: Exported files are NOT encrypted.", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("Export unencrypted PDF").assertIsDisplayed()
    }

    @Test
    fun exportDialogConfirm_invokesOnConfirmExportToStream_andNullCallbackIsNoOp() {
        var capturedScope: PassbookCsvExportScope? = null
        var capturedFormat: PassbookExportFormat? = null
        val state =
            PassbookUiState.empty().copy(
                showExportCsvDialog = true,
                fullSettledExportCount = 1,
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
                    onConfirmExportToStream = { scope, format, _ ->
                        capturedScope = scope
                        capturedFormat = format
                    },
                )
            }
        }

        composeRule.onNodeWithTag("passbook_export_format_pdf").performClick()
        composeRule.onNodeWithTag("passbook_export_scope_full_settled").performClick()
        composeRule.onNodeWithTag("passbook_export_csv_confirm_btn").performClick()
        composeRule.waitForIdle()

        val shadowActivity = Shadows.shadowOf(composeRule.activity)
        val started = shadowActivity.nextStartedActivityForResult
        assertNotNull(started)
        val tempFile = File.createTempFile("ui_export_", ".pdf", composeRule.activity.cacheDir)
        try {
            shadowActivity.receiveResult(
                started.intent,
                Activity.RESULT_OK,
                Intent().setData(Uri.fromFile(tempFile)),
            )
            composeRule.waitForIdle()

            assertEquals(PassbookCsvExportScope.FULL_SETTLED, capturedScope)
            assertEquals(PassbookExportFormat.PDF, capturedFormat)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun exportDialogConfirm_whenCallbackOmitted_isSafeNoOpWithoutLocalFallback() {
        val state =
            PassbookUiState.empty().copy(
                showExportCsvDialog = true,
                fullSettledExportCount = 1,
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

        composeRule.onNodeWithTag("passbook_export_format_pdf").performClick()
        composeRule.onNodeWithTag("passbook_export_scope_full_settled").performClick()
        composeRule.onNodeWithTag("passbook_export_csv_confirm_btn").performClick()
        composeRule.waitForIdle()

        val shadowActivity = Shadows.shadowOf(composeRule.activity)
        val started = shadowActivity.nextStartedActivityForResult
        assertNotNull(started)
        val tempFile = File.createTempFile("ui_noop_", ".pdf", composeRule.activity.cacheDir)
        try {
            shadowActivity.receiveResult(
                started.intent,
                Activity.RESULT_OK,
                Intent().setData(Uri.fromFile(tempFile)),
            )
            composeRule.waitForIdle()

            assertEquals(0L, tempFile.length())
            composeRule.onNodeWithTag("passbook_csv_export_feedback").assertDoesNotExist()
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun pdfExportingProgressBanner_rendersWhenPdfExportInProgress() {
        val state =
            PassbookUiState.empty().copy(
                isExportingCsv = true,
                activeExportFormat = PassbookExportFormat.PDF,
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

        composeRule.onNodeWithTag("passbook_csv_exporting_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Exporting PDF statement…").assertIsDisplayed()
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
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("Exported 12 settled transactions to unencrypted PDF statement (Active filtered view).")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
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
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("PDF statement export failed")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
    }
}
