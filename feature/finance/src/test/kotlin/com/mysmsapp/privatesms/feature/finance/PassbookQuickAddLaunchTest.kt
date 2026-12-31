package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookQuickAddLaunchTest {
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

    private val emptySummary =
        MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = 0L,
            settledExpenseCount = 0,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            accounts = emptyList(),
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = emptyList(),
            allTransactions = emptyList(),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )

    @Test
    fun openManualCashEditorRequested_whenUnlocked_opensFreshSheetAndConsumesRequest() {
        var openRequested by mutableStateOf(true)
        var consumedCount = 0

        composeRule.setContent {
            TestPassbookScreen(
                state = sampleUiState(isFinanceLocked = false),
                openManualCashEditorRequested = openRequested,
                onOpenManualCashEditorConsumed = {
                    consumedCount++
                    openRequested = false
                },
            )
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET).assertIsDisplayed()
        assertFalse("One-shot request must be cleared after opening sheet", openRequested)
        assertEquals(1, consumedCount)
        assertTrue(
            "Fresh cash sheet must not show Delete button from an edited entry",
            composeRule.onAllNodesWithTag(PassbookManualCashTestTags.DELETE_BUTTON).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun openManualCashEditorRequested_whenFinanceLocked_waitsUntilUnlockThenOpensSheet() {
        var isFinanceLocked by mutableStateOf(true)
        var openRequested by mutableStateOf(true)
        var consumedCount = 0

        composeRule.setContent {
            TestPassbookScreen(
                state =
                    sampleUiState(
                        isFinanceLockEnabled = true,
                        isFinanceLocked = isFinanceLocked,
                    ),
                openManualCashEditorRequested = openRequested,
                onOpenManualCashEditorConsumed = {
                    consumedCount++
                    openRequested = false
                },
            )
        }

        composeRule.waitForIdle()
        assertTrue(
            "Manual cash sheet must NOT open while Finance Lock is active",
            composeRule.onAllNodesWithTag(PassbookManualCashTestTags.DIALOG_SHEET).fetchSemanticsNodes().isEmpty(),
        )
        assertTrue("Pending request must remain armed until Finance Lock unlocks", openRequested)
        assertEquals(0, consumedCount)

        isFinanceLocked = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET).assertIsDisplayed()
        assertFalse("Pending request must be consumed once unlocked and opened", openRequested)
        assertEquals(1, consumedCount)
    }

    @Test
    fun openManualCashEditorRequested_whenLeavingPassbookBeforeUnlock_clearsPendingRequest() {
        var showPassbook by mutableStateOf(true)
        var isFinanceLocked by mutableStateOf(true)
        var openRequested by mutableStateOf(true)
        var consumedCount = 0

        composeRule.setContent {
            if (showPassbook) {
                TestPassbookScreen(
                    state =
                        sampleUiState(
                            isFinanceLockEnabled = true,
                            isFinanceLocked = isFinanceLocked,
                        ),
                    openManualCashEditorRequested = openRequested,
                    onOpenManualCashEditorConsumed = {
                        consumedCount++
                        openRequested = false
                    },
                )
            }
        }

        composeRule.waitForIdle()
        assertTrue(openRequested)
        assertEquals(0, consumedCount)

        // User leaves Passbook before unlocking Finance Lock
        showPassbook = false
        composeRule.waitForIdle()

        assertFalse("Pending request must be cleared when leaving Passbook", openRequested)
        assertEquals(1, consumedCount)

        // Returning to Passbook unlocked later must not unexpectedly open the sheet
        isFinanceLocked = false
        showPassbook = true
        composeRule.waitForIdle()
        assertTrue(
            "Sheet must remain closed after pending request was cleared on exit",
            composeRule.onAllNodesWithTag(PassbookManualCashTestTags.DIALOG_SHEET).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun financeLockEngagingWhileSheetOpen_hidesAndResetsManualCashEditor() {
        var isFinanceLocked by mutableStateOf(false)
        var openRequested by mutableStateOf(true)

        composeRule.setContent {
            TestPassbookScreen(
                state =
                    sampleUiState(
                        isFinanceLockEnabled = true,
                        isFinanceLocked = isFinanceLocked,
                    ),
                openManualCashEditorRequested = openRequested,
                onOpenManualCashEditorConsumed = { openRequested = false },
            )
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET).assertIsDisplayed()

        // Finance Lock engages
        isFinanceLocked = true
        composeRule.waitForIdle()
        assertTrue(
            "Sheet must close when Finance Lock engages",
            composeRule.onAllNodesWithTag(PassbookManualCashTestTags.DIALOG_SHEET).fetchSemanticsNodes().isEmpty(),
        )

        // Unlocking again without a new request must not re-open the old sheet
        isFinanceLocked = false
        composeRule.waitForIdle()
        assertTrue(
            "Sheet must stay closed after re-unlocking without a new request",
            composeRule.onAllNodesWithTag(PassbookManualCashTestTags.DIALOG_SHEET).fetchSemanticsNodes().isEmpty(),
        )
    }

    private fun sampleUiState(
        isFinanceLockEnabled: Boolean = false,
        isFinanceLocked: Boolean = false,
    ): PassbookUiState =
        PassbookUiState(
            messages = emptyList(),
            summary = emptySummary,
            isLoading = false,
            isFinanceLockEnabled = isFinanceLockEnabled,
            isFinanceLocked = isFinanceLocked,
        )

    @Composable
    private fun TestPassbookScreen(
        state: PassbookUiState,
        openManualCashEditorRequested: Boolean,
        onOpenManualCashEditorConsumed: () -> Unit,
    ) {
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
                openManualCashEditorRequested = openManualCashEditorRequested,
                onOpenManualCashEditorConsumed = onOpenManualCashEditorConsumed,
            )
        }
    }
}
