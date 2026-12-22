package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookBackHandlerTest {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun emptySummary(): MonthlyPassbookSummary =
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
        )

    private fun triggerSystemBack() {
        composeRule.runOnIdle {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
    }

    @Test
    fun systemBack_clearsSearchQueryFirstThenActivityFiltersThenDelegatesToParent() {
        var uiState by mutableStateOf(
            PassbookUiState(
                messages = emptyList(),
                summary = emptySummary(),
                isLoading = false,
                searchQuery = "swiggy",
                directionFilter = PassbookDirectionFilter.DEBIT,
            ),
        )
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onSearchQueryChange = { uiState = uiState.copy(searchQuery = it) },
                    onClearAllFilters = {
                        uiState =
                            uiState.copy(
                                searchQuery = "",
                                directionFilter = PassbookDirectionFilter.ALL,
                                selectedAccountId = null,
                                selectedCategory = null,
                                selectedCategoryKey = null,
                            )
                    },
                )
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertEquals("", uiState.searchQuery)
        assertEquals(PassbookDirectionFilter.DEBIT, uiState.directionFilter)
        assertTrue(uiState.hasActiveActivityFilters)
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        assertEquals(PassbookDirectionFilter.ALL, uiState.directionFilter)
        assertFalse(uiState.hasActiveActivityFilters)
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        assertEquals(1, parentBackCount.get())
    }

    @Test
    fun systemBack_whenNoSearchOrFiltersActive_delegatesImmediatelyToParent() {
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = emptySummary(),
                            isLoading = false,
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

        triggerSystemBack()
        assertEquals(1, parentBackCount.get())
    }
}
