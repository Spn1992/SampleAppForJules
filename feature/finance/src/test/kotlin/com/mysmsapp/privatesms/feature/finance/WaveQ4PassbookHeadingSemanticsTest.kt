package com.mysmsapp.privatesms.feature.finance

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveQ4PassbookHeadingSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun passbookScreen_lockedState_exposesHeadingSemanticsOnLockTitle() {
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary =
                                MonthlyPassbookSummary(
                                    monthLabel = "Nov 2026",
                                    netSpendPaise = 0L,
                                    settledExpenseCount = 0,
                                    excludedInternalTransferPaise = 0L,
                                    excludedMandateCapPaise = 0L,
                                    expiredOptOutMandatePaise = 0L,
                                    supersededNoticeCount = 0,
                                    expiredNoticeCount = 0,
                                    accounts = emptyList(),
                                    openUpcomingMandates = emptyList(),
                                    expiredMandates = emptyList(),
                                    mandateRegistrations = emptyList(),
                                    settledActivity = emptyList(),
                                    allTransactions = emptyList(),
                                    syncedReminders = emptyList(),
                                    spendChartBuckets = emptyList(),
                                ),
                            isFinanceLockEnabled = true,
                            isFinanceLocked = true,
                        ),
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
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Passbook Locked")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun passbookScreen_unlockedState_exposesHeadingSemanticsOnNetSpendTitle() {
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary =
                                MonthlyPassbookSummary(
                                    monthLabel = "Nov 2026",
                                    netSpendPaise = 100_000L,
                                    settledExpenseCount = 1,
                                    excludedInternalTransferPaise = 0L,
                                    excludedMandateCapPaise = 0L,
                                    expiredOptOutMandatePaise = 0L,
                                    supersededNoticeCount = 0,
                                    expiredNoticeCount = 0,
                                    accounts = emptyList(),
                                    openUpcomingMandates = emptyList(),
                                    expiredMandates = emptyList(),
                                    mandateRegistrations = emptyList(),
                                    settledActivity = emptyList(),
                                    allTransactions = emptyList(),
                                    syncedReminders = emptyList(),
                                    spendChartBuckets = emptyList(),
                                ),
                            isFinanceLockEnabled = false,
                            isFinanceLocked = false,
                        ),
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
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("net_spend_title")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }
}
