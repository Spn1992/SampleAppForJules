package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN644PassbookSavingsGoalsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val utc = ZoneOffset.UTC

    private fun epochMillisOf(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atStartOfDay(utc)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `calculator computes exact monthly pace for future deadline with ceiling rounding`() {
        val created = epochMillisOf(2026, 1, 1)
        val now = epochMillisOf(2026, 1, 1)
        val target = epochMillisOf(2026, 4, 15) // 3 months ahead
        val goal =
            PassbookSavingsGoal(
                goalId = "g1",
                name = "Emergency Fund",
                targetAmountPaise = 1_000_000L, // ₹10,000
                targetDateEpochMillis = target,
                createdAtEpochMillis = created,
                updatedAtEpochMillis = created,
            )
        val contributions =
            listOf(
                PassbookSavingsGoalContribution(
                    contributionId = "c1",
                    goalId = "g1",
                    amountPaise = 100_000L, // ₹1,000
                    occurredAtEpochMillis = now,
                ),
            )

        val progress = PassbookSavingsGoalCalculator.evaluateAll(listOf(goal), contributions, now, utc).single()

        assertEquals(100_000L, progress.savedPaise)
        assertEquals(900_000L, progress.remainingPaise)
        assertEquals(10, progress.progressPercent)
        assertEquals(0.1f, progress.progressRatio, 0.001f)
        assertEquals(300_000L, progress.requiredMonthlyPacePaise)
        assertEquals(PassbookSavingsGoalStatus.ON_TRACK, progress.status)

        // Check ceiling division when remaining is not divisible by remainingMonths (100001 / 3 = ceil -> 33334)
        val oddGoal = goal.copy(targetAmountPaise = 200_001L)
        val oddProgress = PassbookSavingsGoalCalculator.evaluateAll(listOf(oddGoal), contributions, now, utc).single()
        assertEquals(100_001L, oddProgress.remainingPaise)
        assertEquals(33_334L, oddProgress.requiredMonthlyPacePaise)
    }

    @Test
    fun `calculator handles same-month deadline, past-due, behind, and overfunded goals`() {
        val created = epochMillisOf(2026, 1, 1)
        val now = epochMillisOf(2026, 3, 10)

        // Same-month deadline (March 28): remainingMonths = 1
        val sameMonthGoal =
            PassbookSavingsGoal(
                goalId = "g-same",
                name = "Taxes",
                targetAmountPaise = 500_000L,
                targetDateEpochMillis = epochMillisOf(2026, 3, 28),
                createdAtEpochMillis = epochMillisOf(2026, 3, 10),
                updatedAtEpochMillis = epochMillisOf(2026, 3, 10),
            )
        val sameMonth = PassbookSavingsGoalCalculator.evaluateAll(listOf(sameMonthGoal), emptyList(), now, utc).single()
        assertEquals(500_000L, sameMonth.requiredMonthlyPacePaise)
        assertEquals(PassbookSavingsGoalStatus.ON_TRACK, sameMonth.status)

        // Behind schedule: created Jan 1, target May 1, now Mar 10 (>50% elapsed), saved 10%
        val behindGoal =
            PassbookSavingsGoal(
                goalId = "g-behind",
                name = "Vacation",
                targetAmountPaise = 1_000_000L,
                targetDateEpochMillis = epochMillisOf(2026, 5, 1),
                createdAtEpochMillis = created,
                updatedAtEpochMillis = created,
            )
        val behind =
            PassbookSavingsGoalCalculator
                .evaluateAll(
                    listOf(behindGoal),
                    listOf(PassbookSavingsGoalContribution("c-b", "g-behind", 100_000L, occurredAtEpochMillis = now)),
                    now,
                    utc,
                ).single()
        assertEquals(PassbookSavingsGoalStatus.BEHIND, behind.status)

        // Past due: target was Feb 28, now Mar 10, still remaining
        val pastDueGoal = behindGoal.copy(goalId = "g-past", targetDateEpochMillis = epochMillisOf(2026, 2, 28))
        val pastDue = PassbookSavingsGoalCalculator.evaluateAll(listOf(pastDueGoal), emptyList(), now, utc).single()
        assertNull(pastDue.requiredMonthlyPacePaise)
        assertEquals(PassbookSavingsGoalStatus.PAST_DUE, pastDue.status)

        // Overfunded goal: saved 120% of target
        val overfunded =
            PassbookSavingsGoalCalculator
                .evaluateAll(
                    listOf(pastDueGoal),
                    listOf(
                        PassbookSavingsGoalContribution("c-o1", "g-past", 1_500_000L, occurredAtEpochMillis = now),
                        PassbookSavingsGoalContribution("c-o2", "g-past", -300_000L, occurredAtEpochMillis = now),
                    ),
                    now,
                    utc,
                ).single()
        assertEquals(1_200_000L, overfunded.savedPaise)
        assertEquals(0L, overfunded.remainingPaise)
        assertEquals(1f, overfunded.progressRatio, 0.001f)
        assertEquals(120, overfunded.progressPercent)
        assertEquals(0L, overfunded.requiredMonthlyPacePaise)
        assertEquals(PassbookSavingsGoalStatus.COMPLETED, overfunded.status)
    }

    @Test
    fun `RoomPassbookSavingsGoalStore redacts account runs and persists create, contribute, archive, and cascade delete`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookSavingsGoalDao()
                val dispatcher = UnconfinedTestDispatcher(testScheduler)
                val store =
                    RoomPassbookSavingsGoalStore(
                        dao = dao,
                        ioDispatcher = dispatcher,
                        clockMillis = { 1_796_000_000_000L },
                    )

                val created =
                    store.createGoal(
                        name = "HDFC 123456789012 Emergency",
                        targetAmountPaise = 5_000_000L,
                        note = "Transfer to 987654321098",
                    )
                assertNotNull(created)
                val createdGoalId = created!!.goalId
                store.awaitPendingWrites()

                val persistedGoal = dao.getAllGoalsSnapshot().firstOrNull { it.goalId == createdGoalId }
                assertNotNull(persistedGoal)
                assertFalse(persistedGoal!!.name.contains("123456789012"))
                assertFalse(persistedGoal.note.orEmpty().contains("987654321098"))

                val contrib = store.logContribution(createdGoalId, 1_000_000L, note = "From 456789012345")
                assertNotNull(contrib)
                store.awaitPendingWrites()
                val persistedContribs = dao.getAllContributionsSnapshot().filter { it.goalId == createdGoalId }
                assertEquals(1, persistedContribs.size)
                assertFalse(
                    persistedContribs
                        .first()
                        .note
                        .orEmpty()
                        .contains("456789012345"),
                )

                assertTrue(store.setGoalArchived(createdGoalId, true))
                store.awaitPendingWrites()
                assertTrue(dao.getAllGoalsSnapshot().first { it.goalId == createdGoalId }.isArchived)

                assertTrue(store.deleteGoal(createdGoalId))
                store.awaitPendingWrites()
                assertNull(dao.getAllGoalsSnapshot().firstOrNull { it.goalId == createdGoalId })
                assertTrue(dao.getAllContributionsSnapshot().isEmpty())
            } finally {
                db.close()
            }
        }

    @Test
    fun `PassbookViewModel enforces isFinanceLocked guards on savings goals`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val authManager =
                    FinanceAuthSessionManager(
                        pinStore = InMemoryFinancePinStore(),
                        pbkdf2Iterations = 10_000,
                    ).apply {
                        configureFinancePin("1234".toCharArray())
                        setFinanceLockEnabled(true)
                        lockSession()
                    }
                val store = InMemoryPassbookSavingsGoalStore()
                val vm =
                    PassbookViewModel(
                        initialReferenceTimeMillis = epochMillisOf(2026, 4, 1),
                        financeAuthSessionManager = authManager,
                        defaultDispatcher = dispatcher,
                        ioDispatcher = dispatcher,
                        savingsGoalStore = store,
                    )

                // While locked, mutations must be blocked and progresses must be empty
                assertTrue(vm.uiState.value.isFinanceLocked)
                assertNull(vm.createSavingsGoal("Blocked Goal", 500_000L))
                assertTrue(store.goals.value.isEmpty())

                // Seed a goal directly in store while locked — UI must not expose progress while locked
                val seeded = store.createGoal("Hidden Goal", 500_000L)!!
                assertTrue(
                    vm.uiState.value.savingsGoalProgresses
                        .isEmpty(),
                )
                assertFalse(vm.updateSavingsGoal(seeded.goalId, "Mutated", 600_000L))
                assertFalse(vm.setSavingsGoalArchived(seeded.goalId, true))
                assertNull(vm.logSavingsGoalContribution(seeded.goalId, 100_000L))
                assertFalse(vm.deleteSavingsGoal(seeded.goalId))

                // Unlock and verify mutations succeed
                authManager.unlockWithBiometricSuccess()
                assertFalse(vm.uiState.value.isFinanceLocked)
                assertEquals(1, vm.uiState.value.savingsGoalProgresses.size)

                val contrib = vm.logSavingsGoalContribution(seeded.goalId, 250_000L, note = "April saving")
                assertNotNull(contrib)
                assertEquals(
                    250_000L,
                    vm.uiState.value.savingsGoalProgresses
                        .first()
                        .savedPaise,
                )
                assertEquals(
                    50,
                    vm.uiState.value.savingsGoalProgresses
                        .first()
                        .progressPercent,
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `PassbookSavingsGoalsCard masks currency amounts, percentage, status, and progress bar under hideBalances`() {
        val now = epochMillisOf(2026, 1, 1)
        val goal =
            PassbookSavingsGoal(
                goalId = "goal-trip",
                name = "Japan Trip",
                targetAmountPaise = 10_000_000L, // ₹1,00,000
                targetDateEpochMillis = epochMillisOf(2026, 5, 1),
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val progress =
            PassbookSavingsGoalCalculator
                .evaluateAll(
                    goals = listOf(goal),
                    contributions = listOf(PassbookSavingsGoalContribution("c1", "goal-trip", 4_500_000L, occurredAtEpochMillis = now)),
                    referenceTimeMillis = now,
                    zoneId = utc,
                ).single()

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalsCard(
                    goalProgresses = listOf(progress),
                    hideBalances = true,
                    onAddGoalClick = {},
                    onContributeClick = {},
                    onEditGoalClick = {},
                    onToggleArchiveGoal = {},
                )
            }
        }

        val headingMatcher =
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and
                SemanticsMatcher.expectValue(SemanticsProperties.TestTag, PassbookSavingsGoalsTestTags.SECTION_HEADING)
        composeRule.onNode(headingMatcher).assertIsDisplayed()

        // Goal name and neutral masked progress/status labels remain visible
        listOf("Japan Trip", "Progress hidden", "Status hidden").forEach { composeRule.onNodeWithText(it).assertIsDisplayed() }

        // Percentage, status wording, and progress bar semantics must NOT be rendered when hideBalances = true
        listOf("45%", "On track").forEach { composeRule.onNodeWithText(it, useUnmergedTree = true).assertDoesNotExist() }
        assertTrue(
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isEmpty(),
        )
        val contentDescriptions =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        assertTrue(contentDescriptions.none { it.contains("45") || it.contains('%') || it.contains("percent", ignoreCase = true) })

        // Raw currency digits must NOT be rendered when hideBalances = true
        listOf("45,000", "1,00,000", "55,000").forEach { rawDigits ->
            assertTrue(composeRule.onAllNodesWithText(rawDigits, substring = true).fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun `PassbookSavingsGoalEditorDialog creates goal with validated target amount`() {
        var savedName: String? = null
        var savedTargetPaise: Long? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalEditorDialog(
                    existingGoal = null,
                    hideBalances = false,
                    referenceTimeMillis = epochMillisOf(2026, 1, 1),
                    onDismiss = {},
                    onSave = { name, targetPaise, _, _ ->
                        savedName = name
                        savedTargetPaise = targetPaise
                    },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_NAME_INPUT).performTextInput("Emergency Fund")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_TARGET_INPUT).performTextInput("25000")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()

        assertEquals("Emergency Fund", savedName)
        assertEquals(2_500_000L, savedTargetPaise)
    }

    @Test
    fun `PassbookUiState caches savingsGoalProgresses across repeated reads and unrelated copy updates`() {
        val now = epochMillisOf(2026, 2, 1)
        val goals =
            listOf(
                PassbookSavingsGoal(
                    goalId = "g-cache",
                    name = "Emergency Fund",
                    targetAmountPaise = 1_000_000L,
                    targetDateEpochMillis = epochMillisOf(2026, 6, 1),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
        val contributions =
            listOf(
                PassbookSavingsGoalContribution(
                    contributionId = "c-cache",
                    goalId = "g-cache",
                    amountPaise = 250_000L,
                    occurredAtEpochMillis = now,
                ),
            )
        val state =
            PassbookUiState
                .empty(referenceTimeMillis = now)
                .copy(
                    savingsGoals = goals,
                    savingsGoalContributions = contributions,
                )

        val first = state.savingsGoalProgresses
        val second = state.savingsGoalProgresses
        assertSame(first, second)
        assertEquals(1, state.derivedCache.savingsGoalProgressesComputeCount.get())

        val unrelatedCopy = state.copy(searchQuery = "coffee", hideBalances = true)
        val third = unrelatedCopy.savingsGoalProgresses
        assertSame(first, third)
        assertEquals(1, unrelatedCopy.derivedCache.savingsGoalProgressesComputeCount.get())
    }

    @Test
    fun `PassbookUiState invalidates savingsGoalProgresses cache on input, referenceTimeMillis, and timezone changes`() {
        val now = epochMillisOf(2026, 2, 1)
        val goal =
            PassbookSavingsGoal(
                goalId = "g-inv",
                name = "Laptop",
                targetAmountPaise = 800_000L,
                targetDateEpochMillis = epochMillisOf(2026, 5, 1),
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val contribution =
            PassbookSavingsGoalContribution(
                contributionId = "c-inv",
                goalId = "g-inv",
                amountPaise = 200_000L,
                occurredAtEpochMillis = now,
            )
        val initial =
            PassbookUiState
                .empty(referenceTimeMillis = now)
                .copy(
                    savingsGoals = listOf(goal),
                    savingsGoalContributions = listOf(contribution),
                )

        val first = initial.savingsGoalProgresses
        assertEquals(1, initial.derivedCache.savingsGoalProgressesComputeCount.get())

        val goalsChanged = initial.copy(savingsGoals = listOf(goal.copy(targetAmountPaise = 900_000L)))
        val second = goalsChanged.savingsGoalProgresses
        assertNotSame(first, second)
        assertEquals(2, goalsChanged.derivedCache.savingsGoalProgressesComputeCount.get())

        val contribChanged = goalsChanged.copy(savingsGoalContributions = listOf(contribution.copy(amountPaise = 300_000L)))
        val third = contribChanged.savingsGoalProgresses
        assertNotSame(second, third)
        assertEquals(3, contribChanged.derivedCache.savingsGoalProgressesComputeCount.get())

        val timeChanged = contribChanged.copy(referenceTimeMillis = epochMillisOf(2026, 3, 1))
        val fourth = timeChanged.savingsGoalProgresses
        assertNotSame(third, fourth)
        assertEquals(4, timeChanged.derivedCache.savingsGoalProgressesComputeCount.get())

        val originalTimeZone = TimeZone.getDefault()
        val alternateZoneId = if (originalTimeZone.id == "UTC") "Asia/Kolkata" else "UTC"
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(alternateZoneId))
            val fifth = timeChanged.savingsGoalProgresses
            assertNotSame(fourth, fifth)
            assertEquals(5, timeChanged.derivedCache.savingsGoalProgressesComputeCount.get())
        } finally {
            TimeZone.setDefault(originalTimeZone)
        }

        val emptyGoalsState = timeChanged.copy(savingsGoals = emptyList())
        assertTrue(emptyGoalsState.savingsGoalProgresses.isEmpty())
        assertEquals(5, emptyGoalsState.derivedCache.savingsGoalProgressesComputeCount.get())
    }

    @Test
    fun `PassbookUiState returns empty savingsGoalProgresses when locked without exposing cached data`() {
        val now = epochMillisOf(2026, 2, 1)
        val goal =
            PassbookSavingsGoal(
                goalId = "g-lock",
                name = "House Deposit",
                targetAmountPaise = 2_000_000L,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val unlockedState =
            PassbookUiState
                .empty(referenceTimeMillis = now)
                .copy(savingsGoals = listOf(goal))

        val cached = unlockedState.savingsGoalProgresses
        assertEquals(1, cached.size)
        assertEquals(1, unlockedState.derivedCache.savingsGoalProgressesComputeCount.get())

        val lockedState = unlockedState.copy(isFinanceLocked = true)
        assertTrue(lockedState.savingsGoalProgresses.isEmpty())
        assertTrue(lockedState.derivedCache.savingsGoalProgresses(lockedState).isEmpty())
        assertEquals(1, lockedState.derivedCache.savingsGoalProgressesComputeCount.get())

        val reUnlockedState = lockedState.copy(isFinanceLocked = false)
        assertSame(cached, reUnlockedState.savingsGoalProgresses)
        assertEquals(1, reUnlockedState.derivedCache.savingsGoalProgressesComputeCount.get())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN644PassbookSavingsGoalsEdgeStatesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val utc = ZoneOffset.UTC

    private fun epochMillisOf(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atStartOfDay(utc)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `calculator clamps remainingPaise and monthly pace when savedPaise is negative`() {
        val now = epochMillisOf(2026, 1, 1)
        val goal =
            PassbookSavingsGoal(
                goalId = "g-neg",
                name = "Rainy Day",
                targetAmountPaise = 1_000_000L,
                targetDateEpochMillis = epochMillisOf(2026, 5, 1), // 4 months ahead
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val contributions =
            listOf(
                PassbookSavingsGoalContribution("c1", "g-neg", 100_000L, occurredAtEpochMillis = now),
                PassbookSavingsGoalContribution("c2", "g-neg", -350_000L, occurredAtEpochMillis = now),
            )

        val progress = PassbookSavingsGoalCalculator.evaluateAll(listOf(goal), contributions, now, utc).single()

        assertEquals(-250_000L, progress.savedPaise)
        assertEquals(1_000_000L, progress.remainingPaise)
        assertEquals(0f, progress.progressRatio, 0.001f)
        assertEquals(0, progress.progressPercent)
        assertEquals(250_000L, progress.requiredMonthlyPacePaise)
    }

    @Test
    fun `contribution sheet blocks over-withdrawal, clears error on mode switch, and allows exact balance`() {
        val now = epochMillisOf(2026, 1, 1)
        val goal = PassbookSavingsGoal(goalId = "g-w", name = "Buffer", targetAmountPaise = 500_000L, createdAtEpochMillis = now)
        val progress =
            PassbookSavingsGoalCalculator
                .evaluateAll(
                    goals = listOf(goal),
                    contributions = listOf(PassbookSavingsGoalContribution("c1", "g-w", 50_000L, occurredAtEpochMillis = now)),
                    referenceTimeMillis = now,
                    zoneId = utc,
                ).single()
        var loggedAmount: Long? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalContributionSheet(
                    progress = progress,
                    hideBalances = false,
                    onDismiss = {},
                    onLogContribution = { _, amountPaise, _ -> loggedAmount = amountPaise },
                    onDeleteContribution = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_MODE_WITHDRAW).performClick()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_AMOUNT_INPUT).performTextInput("600")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_SUBMIT_BUTTON).performClick()

        assertNull(loggedAmount)
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_ERROR, useUnmergedTree = true)
            .assertTextContains("500", substring = true)

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_MODE_ADD).performClick()
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_ERROR, useUnmergedTree = true)
            .assertDoesNotExist()

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_MODE_WITHDRAW).performClick()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_AMOUNT_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_AMOUNT_INPUT).performTextInput("500")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_SUBMIT_BUTTON).performClick()

        assertEquals(-50_000L, loggedAmount)
    }

    @Test
    fun `contribution sheet masks over-withdrawal error under hideBalances`() {
        val now = epochMillisOf(2026, 1, 1)
        val goal = PassbookSavingsGoal(goalId = "g-mask", name = "Private Goal", targetAmountPaise = 500_000L, createdAtEpochMillis = now)
        val progress =
            PassbookSavingsGoalCalculator
                .evaluateAll(
                    goals = listOf(goal),
                    contributions = listOf(PassbookSavingsGoalContribution("c1", "g-mask", 45_000L, occurredAtEpochMillis = now)),
                    referenceTimeMillis = now,
                    zoneId = utc,
                ).single()
        var loggedAmount: Long? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalContributionSheet(
                    progress = progress,
                    hideBalances = true,
                    onDismiss = {},
                    onLogContribution = { _, amountPaise, _ -> loggedAmount = amountPaise },
                    onDeleteContribution = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_MODE_WITHDRAW).performClick()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_AMOUNT_INPUT).performTextInput("500")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_SUBMIT_BUTTON).performClick()

        assertNull(loggedAmount)
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("450", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `contribution sheet blocks further withdrawal when existing savedPaise is negative`() {
        val now = epochMillisOf(2026, 1, 1)
        val goal = PassbookSavingsGoal(goalId = "g-neg-w", name = "Legacy Goal", targetAmountPaise = 500_000L, createdAtEpochMillis = now)
        val progress =
            PassbookSavingsGoalCalculator
                .evaluateAll(
                    goals = listOf(goal),
                    contributions = listOf(PassbookSavingsGoalContribution("c1", "g-neg-w", -20_000L, occurredAtEpochMillis = now)),
                    referenceTimeMillis = now,
                    zoneId = utc,
                ).single()
        var loggedAmount: Long? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalContributionSheet(
                    progress = progress,
                    hideBalances = false,
                    onDismiss = {},
                    onLogContribution = { _, amountPaise, _ -> loggedAmount = amountPaise },
                    onDeleteContribution = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_MODE_WITHDRAW).performClick()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_AMOUNT_INPUT).performTextInput("1")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_SUBMIT_BUTTON).performClick()

        assertNull(loggedAmount)
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun `PassbookSavingsGoalsCard renders archived-only empty-active guidance with add CTA and archived toggle`() {
        val now = epochMillisOf(2026, 1, 1)
        val archivedGoal =
            PassbookSavingsGoal(
                goalId = "g-arch",
                name = "Old Car Fund",
                targetAmountPaise = 1_000_000L,
                isArchived = true,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val progress = PassbookSavingsGoalCalculator.evaluateAll(listOf(archivedGoal), emptyList(), now, utc).single()

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalsCard(
                    goalProgresses = listOf(progress),
                    hideBalances = false,
                    onAddGoalClick = {},
                    onContributeClick = {},
                    onEditGoalClick = {},
                    onToggleArchiveGoal = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.ARCHIVED_ONLY_EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EMPTY_STATE).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.ADD_GOAL_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.ARCHIVED_TOGGLE).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.goalCard("g-arch")).assertDoesNotExist()

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.ARCHIVED_TOGGLE).performClick()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.goalCard("g-arch")).assertIsDisplayed()
    }

    @Test
    fun `contribution sheet displays total count and expands history beyond 15 entries`() {
        val now = epochMillisOf(2026, 1, 1)
        val goal = PassbookSavingsGoal(goalId = "g-hist", name = "House", targetAmountPaise = 5_000_000L, createdAtEpochMillis = now)
        val contributions =
            (1..18).map { index ->
                PassbookSavingsGoalContribution(
                    contributionId = "c$index",
                    goalId = "g-hist",
                    amountPaise = 10_000L,
                    note = "Deposit $index",
                    occurredAtEpochMillis = now + (19 - index) * 86_400_000L,
                )
            }
        val progress = PassbookSavingsGoalCalculator.evaluateAll(listOf(goal), contributions, now, utc).single()

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalContributionSheet(
                    progress = progress,
                    hideBalances = false,
                    onDismiss = {},
                    onLogContribution = { _, _, _ -> },
                    onDeleteContribution = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_HISTORY_HEADING)
            .performScrollTo()
            .assertTextContains("18", substring = true)
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.deleteContributionButton("c16")).assertDoesNotExist()

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_HISTORY_TOGGLE)
            .performScrollTo()
            .performClick()

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.deleteContributionButton("c16"))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.deleteContributionButton("c18"))
            .performScrollTo()
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_HISTORY_TOGGLE)
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.deleteContributionButton("c16")).assertDoesNotExist()
    }

    @Test
    fun `contribution delete requires confirmation and masks amount under hideBalances`() {
        val now = epochMillisOf(2026, 1, 1)
        val goal = PassbookSavingsGoal(goalId = "g-del", name = "Laptop", targetAmountPaise = 1_000_000L, createdAtEpochMillis = now)
        val progress =
            PassbookSavingsGoalCalculator
                .evaluateAll(
                    goals = listOf(goal),
                    contributions = listOf(PassbookSavingsGoalContribution("c-del-1", "g-del", 450_000L, occurredAtEpochMillis = now)),
                    referenceTimeMillis = now,
                    zoneId = utc,
                ).single()
        var deletedId: String? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalContributionSheet(
                    progress = progress,
                    hideBalances = true,
                    onDismiss = {},
                    onLogContribution = { _, _, _ -> },
                    onDeleteContribution = { deletedId = it },
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.deleteContributionButton("c-del-1"))
            .performScrollTo()
            .performClick()

        assertNull(deletedId)
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("4,500", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("4500", substring = true).fetchSemanticsNodes().isEmpty())

        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DISMISS_BUTTON).performClick()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertDoesNotExist()
        assertNull(deletedId)

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.deleteContributionButton("c-del-1"))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON).performClick()

        assertEquals("c-del-1", deletedId)
    }

    @Test
    @Suppress("LongMethod")
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h1180dp-xxhdpi")
    fun `PassbookSavingsGoalEditorDialog supports calendar picker, quick presets, one-tap clear, and end-of-day timestamps`() {
        val originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val systemZone = ZoneId.systemDefault()
            val refDate = LocalDate.of(2026, 3, 15)
            val referenceMillis =
                refDate
                    .atTime(10, 0)
                    .atZone(systemZone)
                    .toInstant()
                    .toEpochMilli()
            val expectedCalendarEndOfDay = localDateToEndOfDayMillis(refDate, systemZone)
            val expectedThreeMonthsEndOfDay = localDateToEndOfDayMillis(refDate.plusMonths(3), systemZone)
            var savedTargetDateMillis: Long? = -1L

            composeRule.setContent {
                MySmsTheme {
                    PassbookSavingsGoalEditorDialog(
                        existingGoal = null,
                        hideBalances = false,
                        referenceTimeMillis = referenceMillis,
                        onDismiss = {},
                        onSave = { _, _, targetDateMillis, _ ->
                            savedTargetDateMillis = targetDateMillis
                        },
                    )
                }
            }

            composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_DIALOG).assertIsDisplayed()
            val dateButton = composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_DATE_PICKER_BUTTON)
            dateButton.performScrollTo().assertIsDisplayed()
            val buttonHeightDp =
                with(composeRule.density) {
                    dateButton
                        .fetchSemanticsNode()
                        .touchBoundsInRoot.height
                        .toDp()
                }
            assertTrue("Target date picker button height ($buttonHeightDp) must be >= 48.dp", buttonHeightDp >= 48.dp)
            composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_DATE_CLEAR_BUTTON).assertDoesNotExist()

            // Pick date via Material3 DatePickerDialog -> end-of-day conversion
            dateButton.performClick()
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_DATE_PICKER_CONFIRM)
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("15 Mar 2026", useUnmergedTree = true).assertIsDisplayed()

            composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_NAME_INPUT).performScrollTo().performTextInput("Laptop")
            composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_TARGET_INPUT).performScrollTo().performTextInput("80000")
            composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(expectedCalendarEndOfDay, savedTargetDateMillis)

            // Quick preset chip +3 mo updates target date to end-of-day 3 months ahead
            composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_DATE_PRESET_3M).performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("15 Jun 2026", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(expectedThreeMonthsEndOfDay, savedTargetDateMillis)

            // One-tap clear resets target date to null
            composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_DATE_CLEAR_BUTTON).performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_DATE_CLEAR_BUTTON).assertDoesNotExist()
            composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()
            composeRule.waitForIdle()
            assertNull(savedTargetDateMillis)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `PassbookSavingsGoalEditorDialog dismisses cleanly when unmodified and guards dirty edits with discard dialog`() {
        val now = epochMillisOf(2026, 1, 1)
        val existingGoal =
            PassbookSavingsGoal(
                goalId = "g-guard-1",
                name = "Emergency",
                targetAmountPaise = 1_000_000L,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        var dismissCount = 0
        var saveCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalEditorDialog(
                    existingGoal = existingGoal,
                    hideBalances = true,
                    referenceTimeMillis = now,
                    onDismiss = { dismissCount++ },
                    onSave = { _, _, _, _ -> saveCount++ },
                )
            }
        }

        // Clean cancel (even after reveal toggle) dismisses immediately
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_TARGET_REVEAL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissCount)

        // Dirty edit -> Cancel opens discard confirmation
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_NOTE_INPUT).performScrollTo().performTextInput("Rainy day")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        assertEquals(1, dismissCount)

        // Keep editing preserves sheet
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissCount)

        // Discard closes sheet without saving
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
        assertEquals(0, saveCount)
    }

    @Test
    fun `PassbookSavingsGoalContributionSheet dismisses cleanly when unmodified and guards edits with discard dialog`() {
        val now = epochMillisOf(2026, 1, 1)
        val goal = PassbookSavingsGoal(goalId = "g-cg", name = "Travel", targetAmountPaise = 500_000L, createdAtEpochMillis = now)
        val progress = PassbookSavingsGoalCalculator.evaluateAll(listOf(goal), emptyList(), now, utc).single()
        var dismissCount = 0
        var loggedCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalContributionSheet(
                    progress = progress,
                    hideBalances = false,
                    onDismiss = { dismissCount++ },
                    onLogContribution = { _, _, _ -> loggedCount++ },
                    onDeleteContribution = {},
                )
            }
        }

        // Clean cancel closes immediately
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissCount)

        // Typing a note marks dirty -> prompts discard dialog
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_NOTE_INPUT).performScrollTo().performTextInput("Bonus")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        assertEquals(1, dismissCount)

        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissCount)

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
        assertEquals(0, loggedCount)
    }
}
