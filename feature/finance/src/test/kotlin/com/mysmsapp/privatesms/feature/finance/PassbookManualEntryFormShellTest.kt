package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookManualEntryFormShellTest {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `PassbookManualEntryFormShell enforces FLAG_SECURE, 48dp delete button, custom cancel label, and discard guard`() {
        var showDiscardConfirm by mutableStateOf(false)
        var keepEditingCount = 0
        var discardCount = 0
        var deleteCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookManualEntryFormShell(
                    title = "Test Editor",
                    sheetTestTag = "test_shell_sheet",
                    onRequestDismiss = { showDiscardConfirm = true },
                    onPrimaryActionClick = {},
                    cancelButtonTestTag = "test_shell_cancel",
                    primaryButtonTestTag = "test_shell_save",
                    showDiscardConfirm = showDiscardConfirm,
                    onKeepEditing = {
                        keepEditingCount += 1
                        showDiscardConfirm = false
                    },
                    onDiscardChanges = {
                        discardCount += 1
                        showDiscardConfirm = false
                    },
                    showDeleteButton = true,
                    deleteButtonLabel = "Delete item",
                    deleteButtonTestTag = "test_shell_delete",
                    onDeleteClick = { deleteCount += 1 },
                    primaryActionLabel = "Save item",
                    cancelActionLabel = "Close editor",
                ) {
                    Text("Form body")
                }
            }
        }
        composeRule.waitForIdle()

        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
        composeRule.onNodeWithTag("test_shell_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("test_shell_cancel").assertTextEquals("Close editor")
        val deleteBounds = composeRule.onNodeWithTag("test_shell_delete").getUnclippedBoundsInRoot()
        assertTrue("Expected delete button >= 48.dp, was ${deleteBounds.height}", deleteBounds.height >= 48.dp)
        composeRule.onNodeWithTag("test_shell_delete").performClick()
        assertEquals(1, deleteCount)

        composeRule.onNodeWithTag("test_shell_cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, keepEditingCount)

        composeRule.onNodeWithTag("test_shell_cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, discardCount)
    }

    @Test
    fun `PassbookBudgetEditorDialog enforces FLAG_SECURE, sheet tag, and 48dp clear button via shared shell`() {
        val existingBudget =
            PassbookBudgetConfig(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 500_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Dec 2026",
                    activeYearMonth = "2026-12",
                    existingBudgets = listOf(existingBudget),
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_EDITOR_DIALOG).assertIsDisplayed()
        val clearBounds =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_BUTTON)
                .performScrollTo()
                .getUnclippedBoundsInRoot()
        assertTrue("Expected clear button >= 48.dp, was ${clearBounds.height}", clearBounds.height >= 48.dp)
    }

    @Test
    fun `PassbookSavingsGoalEditorDialog enforces FLAG_SECURE and 48dp delete button via shared shell`() {
        val existingGoal =
            PassbookSavingsGoal(
                goalId = "goal-1",
                name = "Emergency Fund",
                targetAmountPaise = 1_000_000L,
                currencyCode = "INR",
                targetDateEpochMillis = null,
                note = null,
                isArchived = false,
                createdAtEpochMillis = 1_700_000_000_000L,
                updatedAtEpochMillis = 1_700_000_000_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalEditorDialog(
                    existingGoal = existingGoal,
                    hideBalances = false,
                    referenceTimeMillis = 1_700_000_000_000L,
                    onDismiss = {},
                    onSave = { _, _, _, _ -> },
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_DIALOG).assertIsDisplayed()
        val deleteBounds =
            composeRule
                .onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_DELETE_BUTTON)
                .performScrollTo()
                .getUnclippedBoundsInRoot()
        assertTrue("Expected delete button >= 48.dp, was ${deleteBounds.height}", deleteBounds.height >= 48.dp)
    }
}
