package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookPastMonthReferenceTimeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val indiaZone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val oct15Millis: Long = istEpoch(2026, 10, 15)
    private val dec20Millis: Long = istEpoch(2026, 12, 20)

    private fun istEpoch(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(10, 0)
            .atZone(indiaZone)
            .toInstant()
            .toEpochMilli()

    private fun buildMultiMonthCorpus(): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                smsId = "SMS-OCT-1",
                senderAddress = "HDFCBK",
                body = "Rs.1,200.00 debited from A/c XX4821 on 15-10-26 at Swiggy. Avl Bal: Rs.45,000.00",
                timestampEpochMillis = oct15Millis,
            ),
            PassbookSmsRecord(
                smsId = "SMS-DEC-1",
                senderAddress = "HDFCBK",
                body = "Rs.2,500.00 debited from A/c XX4821 on 20-12-26 at Amazon. Avl Bal: Rs.50,000.00",
                timestampEpochMillis = dec20Millis,
            ),
        )

    private fun createInMemoryViewModel(
        savingsGoalStore: PassbookSavingsGoalStore = InMemoryPassbookSavingsGoalStore(),
        netWorthStore: PassbookNetWorthStore = InMemoryPassbookNetWorthStore(),
        manualRecurringStore: PassbookManualRecurringStore = InMemoryPassbookManualRecurringStore(),
    ): PassbookViewModel {
        val dispatcher = UnconfinedTestDispatcher()
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = dec20Millis,
                engine = PassbookLedgerEngine(),
                repository = null,
                financeAuthSessionManager = FinanceAuthSessionManager(),
                defaultDispatcher = dispatcher,
                ioDispatcher = dispatcher,
                ledgerDebounceMillis = 0L,
                savingsGoalStore = savingsGoalStore,
                netWorthStore = netWorthStore,
                manualRecurringStore = manualRecurringStore,
            )
        runBlocking {
            vm.ingestMessages(buildMultiMonthCorpus(), referenceTimeMillis = dec20Millis)
        }
        ShadowLooper.idleMainLooper()
        return vm
    }

    @Test
    fun `browsing past month preserves referenceTimeMillis and Activity Calendar today highlight`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val dispatcher = UnconfinedTestDispatcher()
            val repo = OfflinePassbookRepository(db.passbookDao())
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = dec20Millis,
                    engine = PassbookLedgerEngine(),
                    repository = repo,
                    financeAuthSessionManager = FinanceAuthSessionManager(),
                    defaultDispatcher = dispatcher,
                    ioDispatcher = dispatcher,
                    ledgerDebounceMillis = 0L,
                )
            runBlocking {
                vm.ingestMessages(buildMultiMonthCorpus(), referenceTimeMillis = dec20Millis)
            }
            ShadowLooper.idleMainLooper()

            val initial = vm.uiState.value
            assertEquals(YearMonth.of(2026, 12), initial.selectedYearMonth)
            assertEquals(dec20Millis, initial.referenceTimeMillis)
            assertEquals(
                listOf(LocalDate.of(2026, 12, 20)),
                initial.activityCalendarMonth.days
                    .filter { it.isToday }
                    .map { it.date },
            )

            vm.previousMonth()
            ShadowLooper.idleMainLooper()

            val past = vm.uiState.value
            assertEquals(YearMonth.of(2026, 10), past.selectedYearMonth)
            assertEquals(dec20Millis, past.referenceTimeMillis)
            assertEquals(YearMonth.of(2026, 10), past.activityCalendarMonth.displayedYearMonth)
            assertTrue(past.activityCalendarMonth.days.none { it.isToday })

            vm.nextMonth()
            ShadowLooper.idleMainLooper()

            val restored = vm.uiState.value
            assertEquals(YearMonth.of(2026, 12), restored.selectedYearMonth)
            assertEquals(dec20Millis, restored.referenceTimeMillis)
            assertEquals(
                listOf(LocalDate.of(2026, 12, 20)),
                restored.activityCalendarMonth.days
                    .filter { it.isToday }
                    .map { it.date },
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun `browsing past month preserves Savings Goals overdue status and pace`() {
        val goalStore = InMemoryPassbookSavingsGoalStore()
        goalStore.createGoal(
            name = "Overdue Nov Goal",
            targetAmountPaise = 1_000_000L,
            targetDateEpochMillis = istEpoch(2026, 11, 10),
            note = null,
        )
        goalStore.createGoal(
            name = "Spring Trip",
            targetAmountPaise = 900_000L,
            targetDateEpochMillis = istEpoch(2027, 3, 20),
            note = null,
        )
        val vm = createInMemoryViewModel(savingsGoalStore = goalStore)

        val initialByName =
            vm.uiState.value.savingsGoalProgresses
                .associateBy { it.goal.name }
        assertEquals(PassbookSavingsGoalStatus.PAST_DUE, initialByName["Overdue Nov Goal"]?.status)
        val initialTrip = requireNotNull(initialByName["Spring Trip"])

        vm.previousMonth()
        ShadowLooper.idleMainLooper()

        val pastState = vm.uiState.value
        assertEquals(YearMonth.of(2026, 10), pastState.selectedYearMonth)
        assertEquals(dec20Millis, pastState.referenceTimeMillis)

        val pastByName = pastState.savingsGoalProgresses.associateBy { it.goal.name }
        assertEquals(PassbookSavingsGoalStatus.PAST_DUE, pastByName["Overdue Nov Goal"]?.status)
        val pastTrip = requireNotNull(pastByName["Spring Trip"])
        assertEquals(initialTrip.status, pastTrip.status)
        assertEquals(initialTrip.remainingMonths, pastTrip.remainingMonths)
        assertEquals(initialTrip.requiredMonthlyPacePaise, pastTrip.requiredMonthlyPacePaise)
    }

    @Test
    fun `savings goal editor presets and date picker derive from real today while browsing past month`() {
        val vm = createInMemoryViewModel()
        vm.previousMonth()
        ShadowLooper.idleMainLooper()
        assertEquals(YearMonth.of(2026, 10), vm.uiState.value.selectedYearMonth)

        var savedTargetDateMillis: Long? = null
        composeRule.setContent {
            MySmsTheme {
                val state by vm.uiState.collectAsState()
                PassbookSavingsGoalEditorDialog(
                    existingGoal = null,
                    hideBalances = false,
                    referenceTimeMillis = state.referenceTimeMillis,
                    onDismiss = {},
                    onSave = { _, _, targetDateMillis, _ ->
                        savedTargetDateMillis = targetDateMillis
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_NAME_INPUT).performScrollTo().performTextInput("Laptop")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_TARGET_INPUT).performScrollTo().performTextInput("60000")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_DATE_PRESET_3M).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        val expectedDate =
            Instant
                .ofEpochMilli(dec20Millis)
                .atZone(ZoneId.systemDefault())
                .toLocalDate()
                .plusMonths(3)
        val actualDate = Instant.ofEpochMilli(requireNotNull(savedTargetDateMillis)).atZone(ZoneId.systemDefault()).toLocalDate()
        assertEquals(expectedDate, actualDate)
    }

    @Test
    fun `browsing past month keeps Forward Cashflow and 30d obligations anchored to real today`() {
        val recurringStore = InMemoryPassbookManualRecurringStore()
        recurringStore.upsertTemplate(
            ManualRecurringTemplate(
                id = "mrec-dec-rent",
                merchantName = "House Rent",
                amountPaise = 1_500_000L,
                cadence = PassbookRecurringCadence.MONTHLY,
                startDate = LocalDate.of(2026, 12, 30),
                createdAtEpochMillis = dec20Millis,
                updatedAtEpochMillis = dec20Millis,
            ),
        )
        val vm = createInMemoryViewModel(manualRecurringStore = recurringStore)

        val initialForecast = vm.uiState.value.forwardCashflowSummary
        val initial30dObligations = vm.uiState.value.liquidPositionSummary.upcoming30dObligationsPaise
        assertTrue(initialForecast.billsOnly30d.totalProjectedBillsPaise >= 1_500_000L)
        assertTrue(initial30dObligations >= 1_500_000L)

        vm.previousMonth()
        ShadowLooper.idleMainLooper()

        val pastState = vm.uiState.value
        assertEquals(YearMonth.of(2026, 10), pastState.selectedYearMonth)
        assertEquals(dec20Millis, pastState.referenceTimeMillis)
        assertEquals(
            initialForecast.billsOnly30d.totalProjectedBillsPaise,
            pastState.forwardCashflowSummary.billsOnly30d.totalProjectedBillsPaise,
        )
        assertEquals(initial30dObligations, pastState.liquidPositionSummary.upcoming30dObligationsPaise)
    }

    @Test
    fun `browsing past month does not overwrite historical Net Worth snapshot or corrupt trend`() {
        val netWorthStore = InMemoryPassbookNetWorthStore()
        netWorthStore.recordMonthlySnapshot(
            monthKey = "2026-10",
            liquidAssetsPaise = 1_000_000L,
            manualAssetsPaise = 0L,
            cardDuesPaise = 0L,
            manualLiabilitiesPaise = 0L,
            capturedAtEpochMillis = oct15Millis,
        )
        val vm = createInMemoryViewModel(netWorthStore = netWorthStore)
        vm.createManualAccount(
            name = "Emergency FD",
            side = PassbookManualAccountSide.ASSET,
            category = PassbookManualAccountCategory.FIXED_DEPOSIT,
            currentBalancePaise = 5_000_000L,
            note = null,
        )
        ShadowLooper.idleMainLooper()

        val initialOctSnapshot = requireNotNull(netWorthStore.snapshots.value.firstOrNull { it.monthKey == "2026-10" })
        val initialDecSnapshot = requireNotNull(netWorthStore.snapshots.value.firstOrNull { it.monthKey == "2026-12" })
        assertEquals(1_000_000L, initialOctSnapshot.netWorthPaise)
        assertTrue(initialDecSnapshot.netWorthPaise >= 5_000_000L)

        vm.previousMonth()
        ShadowLooper.idleMainLooper()
        vm.createManualAccount(
            name = "Index Fund",
            side = PassbookManualAccountSide.ASSET,
            category = PassbookManualAccountCategory.MUTUAL_FUNDS,
            currentBalancePaise = 2_000_000L,
            note = null,
        )
        ShadowLooper.idleMainLooper()

        val pastState = vm.uiState.value
        assertEquals(YearMonth.of(2026, 10), pastState.selectedYearMonth)
        assertEquals(dec20Millis, pastState.referenceTimeMillis)
        val afterOctSnapshot = requireNotNull(netWorthStore.snapshots.value.firstOrNull { it.monthKey == "2026-10" })
        val afterDecSnapshot = requireNotNull(netWorthStore.snapshots.value.firstOrNull { it.monthKey == "2026-12" })
        assertEquals(1_000_000L, afterOctSnapshot.netWorthPaise)
        assertEquals(initialDecSnapshot.netWorthPaise + 2_000_000L, afterDecSnapshot.netWorthPaise)

        val trend = pastState.netWorthTrendSummary
        assertNotNull(trend.points.lastOrNull())
        assertEquals("2026-12", trend.points.last().monthKey)
        assertTrue(trend.points.last().isCurrentMonth)
        assertFalse(trend.points.first { it.monthKey == "2026-10" }.isCurrentMonth)
    }

    @Test
    fun `setReferenceTime is not clobbered by browsing months and still updates clock`() {
        val vm = createInMemoryViewModel()
        val dec24Millis = istEpoch(2026, 12, 24)
        vm.setReferenceTime(dec24Millis)
        ShadowLooper.idleMainLooper()
        assertEquals(dec24Millis, vm.uiState.value.referenceTimeMillis)

        vm.previousMonth()
        ShadowLooper.idleMainLooper()
        assertEquals(YearMonth.of(2026, 10), vm.uiState.value.selectedYearMonth)
        assertEquals(dec24Millis, vm.uiState.value.referenceTimeMillis)

        vm.nextMonth()
        ShadowLooper.idleMainLooper()
        assertEquals(YearMonth.of(2026, 12), vm.uiState.value.selectedYearMonth)
        assertEquals(dec24Millis, vm.uiState.value.referenceTimeMillis)
    }
}
