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
        val viewModelTeardown = PassbookViewModelTeardownTracker()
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
                ).also(viewModelTeardown::track)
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
            viewModelTeardown.cancelAndJoinAll()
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

    @Test
    fun `browsing past month keeps repository-backed cashflow forecast income baseline bills and 30d Safe-to-Spend anchored to today`() {
        withRepositoryForecastViewModel(buildForecastHistoryCorpus()) { vm ->
            val initial = vm.uiState.value
            val initialForecast = initial.forwardCashflowSummary
            val initialWithIncome30d = requireNotNull(initialForecast.withIncomeByHorizon[PassbookForecastHorizon.DAYS_30])
            assertEquals(YearMonth.of(2026, 12), initial.selectedYearMonth)
            assertEquals(8_000_000L, initialForecast.inferredMonthlyIncomePaise)
            assertEquals(3, initialForecast.inferredIncomeMonthCount)
            assertTrue(initialWithIncome30d.monthlyPoints.none { it.yearMonth == YearMonth.of(2026, 12) && it.projectedIncomePaise > 0L })
            assertTrue(
                initialWithIncome30d.monthlyPoints.any {
                    it.yearMonth == YearMonth.of(2027, 1) &&
                        it.projectedIncomePaise == 8_000_000L
                },
            )
            assertEquals(164_800L, initialForecast.billsOnly30d.totalProjectedBillsPaise)
            assertEquals(164_800L, initial.liquidPositionSummary.upcoming30dObligationsPaise)

            vm.previousMonth()
            ShadowLooper.idleMainLooper()
            vm.previousMonth()
            ShadowLooper.idleMainLooper()

            val past = vm.uiState.value
            assertEquals(YearMonth.of(2026, 10), past.selectedYearMonth)
            assertTrue(past.summary.settledActivity.none { it.occurredAtEpochMillis >= istEpoch(2026, 11, 1) })
            assertEquals(initialForecast, past.forwardCashflowSummary)
            assertEquals(
                initial.liquidPositionSummary.upcoming30dObligationsPaise,
                past.liquidPositionSummary.upcoming30dObligationsPaise,
            )
            assertEquals(
                initial.liquidPositionSummary.safeToSpend30dPaise,
                past.liquidPositionSummary.safeToSpend30dPaise,
            )
        }
    }

    @Test
    fun `browsing past quarter year and custom range keeps repository-backed forecast anchored to today`() {
        val corpus =
            listOf(
                PassbookSmsRecord(
                    smsId = "SMS-2025-Q4-SPEND",
                    senderAddress = "HDFCBK",
                    body = "Rs.1,500.00 debited from A/c XX4821 on 15-11-25 at Croma. Avl Bal: Rs.40,000.00",
                    timestampEpochMillis = istEpoch(2025, 11, 15),
                ),
            ) + buildForecastHistoryCorpus()
        withRepositoryForecastViewModel(corpus) { vm ->
            val initial = vm.uiState.value
            assertEquals(null, initial.forecastSettledActivity)

            val pastScopes =
                listOf(
                    PassbookPeriodScope.Quarter(year = 2025, quarter = 4),
                    PassbookPeriodScope.Year(year = 2025),
                    PassbookPeriodScope.CustomRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)),
                )
            pastScopes.forEach { scope ->
                vm.setPeriodScope(scope)
                ShadowLooper.idleMainLooper()
                val scopedState = vm.uiState.value
                assertNotNull("Expected forecast history for $scope", scopedState.forecastSettledActivity)
                assertEquals(initial.forwardCashflowSummary, scopedState.forwardCashflowSummary)
                assertEquals(
                    initial.liquidPositionSummary.upcoming30dObligationsPaise,
                    scopedState.liquidPositionSummary.upcoming30dObligationsPaise,
                )
            }

            vm.setPeriodScope(PassbookPeriodScope.Month)
            ShadowLooper.idleMainLooper()
            assertEquals(null, vm.uiState.value.forecastSettledActivity)
            assertEquals(initial.forwardCashflowSummary, vm.uiState.value.forwardCashflowSummary)
        }
    }

    private fun withRepositoryForecastViewModel(
        corpus: List<PassbookSmsRecord>,
        block: (PassbookViewModel) -> Unit,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        val viewModelTeardown = PassbookViewModelTeardownTracker()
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
                ).also(viewModelTeardown::track)
            runBlocking {
                vm.ingestMessages(corpus, referenceTimeMillis = dec20Millis)
            }
            ShadowLooper.idleMainLooper()
            block(vm)
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    private fun buildForecastHistoryCorpus(): List<PassbookSmsRecord> =
        listOf(
            hdfcSms(
                "SMS-OCT-SAL",
                "Salary of Rs.70,000.00 credited to A/c XX4821 on 01-10-26. Avl Bal: Rs.90,000.00",
                istEpoch(2026, 10, 1),
            ),
            hdfcSms(
                "SMS-OCT-NFLX",
                "Rs.649.00 debited from A/c XX4821 on 05-10-26 at Netflix. Avl Bal: Rs.89,351.00",
                istEpoch(2026, 10, 5),
            ),
            hdfcSms(
                "SMS-OCT-SWIGGY",
                "Rs.1,200.00 debited from A/c XX4821 on 15-10-26 at Swiggy. Avl Bal: Rs.88,151.00",
                istEpoch(2026, 10, 15),
            ),
            hdfcSms(
                "SMS-NOV-SAL",
                "Salary of Rs.80,000.00 credited to A/c XX4821 on 01-11-26. Avl Bal: Rs.1,20,000.00",
                istEpoch(2026, 11, 1),
            ),
            hdfcSms(
                "SMS-NOV-NFLX",
                "Rs.649.00 debited from A/c XX4821 on 05-11-26 at Netflix. Avl Bal: Rs.1,19,351.00",
                istEpoch(2026, 11, 5),
            ),
            hdfcSms(
                "SMS-NOV-FIBER",
                "Rs.999.00 debited from A/c XX4821 on 10-11-26 at Airtel Fiber. Avl Bal: Rs.1,18,352.00",
                istEpoch(2026, 11, 10),
            ),
            hdfcSms(
                "SMS-DEC-SAL",
                "Salary of Rs.90,000.00 credited to A/c XX4821 on 01-12-26. Avl Bal: Rs.1,50,000.00",
                istEpoch(2026, 12, 1),
            ),
            hdfcSms(
                "SMS-DEC-REFUND",
                "Refund of Rs.5,000.00 credited to A/c XX4821 on 03-12-26. Avl Bal: Rs.1,55,000.00",
                istEpoch(2026, 12, 3),
            ),
            hdfcSms(
                "SMS-DEC-NFLX",
                "Rs.649.00 debited from A/c XX4821 on 05-12-26 at Netflix. Avl Bal: Rs.1,54,351.00",
                istEpoch(2026, 12, 5),
            ),
            hdfcSms(
                "SMS-DEC-FIBER",
                "Rs.999.00 debited from A/c XX4821 on 10-12-26 at Airtel Fiber. Avl Bal: Rs.1,53,352.00",
                istEpoch(2026, 12, 10),
            ),
        )
}

private fun hdfcSms(
    smsId: String,
    body: String,
    timestampEpochMillis: Long,
): PassbookSmsRecord =
    PassbookSmsRecord(
        smsId = smsId,
        senderAddress = "HDFCBK",
        body = body,
        timestampEpochMillis = timestampEpochMillis,
    )
