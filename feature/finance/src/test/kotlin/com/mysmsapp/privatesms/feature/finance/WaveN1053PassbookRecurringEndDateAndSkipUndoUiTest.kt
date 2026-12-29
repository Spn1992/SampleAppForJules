package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN1053PassbookRecurringEndDateAndSkipUndoUiTest {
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

    private val refMillis: Long =
        ZonedDateTime
            .of(2026, 3, 15, 12, 0, 0, 0, PassbookManualRecurringScheduleEngine.INDIA_ZONE)
            .toInstant()
            .toEpochMilli()

    private fun pickDayInOpenModal(
        dayText: String,
        confirmTag: String,
    ) {
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Switch to text input mode").performClick()
        composeRule.waitForIdle()
        val dateInput =
            composeRule.onNode(
                hasSetTextAction() and hasContentDescription("Date, MM/DD/YYYY", substring = true),
            )
        dateInput.performTextClearance()
        dateInput.performTextInput("03${dayText.padStart(2, '0')}2026")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(confirmTag).performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun templateSheet_rejectsEndDateBeforeStartDateAndClearsErrorWhenFixed() {
        var savedTemplate: ManualRecurringTemplate? = null
        composeRule.setContent {
            MySmsTheme {
                PassbookManualRecurringTemplateSheet(
                    existingTemplate = null,
                    defaultEpochMillis = refMillis,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { savedTemplate = it },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.AMOUNT_INPUT).performTextInput("1500")
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.MERCHANT_INPUT).performTextInput("Broadband")
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_BUTTON).performScrollTo().performClick()
        pickDayInOpenModal("10", PassbookManualRecurringTestTags.DATE_PICKER_CONFIRM)

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_ERROR).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.SAVE_BUTTON).performScrollTo().performClick()
        assertNull(savedTemplate)

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_BUTTON).performScrollTo().performClick()
        pickDayInOpenModal("20", PassbookManualRecurringTestTags.DATE_PICKER_CONFIRM)

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_ERROR).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.SAVE_BUTTON).performScrollTo().performClick()
        assertEquals(LocalDate.of(2026, 3, 20), savedTemplate?.endDate)
    }

    @Test
    fun templateSheet_movingStartDatePastEndDateShowsInlineErrorAndClearAllowsSave() {
        var savedTemplate: ManualRecurringTemplate? = null
        val existing =
            ManualRecurringTemplate(
                id = "mrt_edit",
                merchantName = "Gym Pass",
                amountPaise = 200_000L,
                cadence = PassbookRecurringCadence.MONTHLY,
                startDate = LocalDate.of(2026, 3, 10),
                endDate = LocalDate.of(2026, 3, 15),
            )
        composeRule.setContent {
            MySmsTheme {
                PassbookManualRecurringTemplateSheet(
                    existingTemplate = existing,
                    defaultEpochMillis = refMillis,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { savedTemplate = it },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.START_DATE_BUTTON).performScrollTo().performClick()
        pickDayInOpenModal("20", PassbookManualRecurringTestTags.DATE_PICKER_CONFIRM)

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_ERROR).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.SAVE_BUTTON).performScrollTo().performClick()
        assertNull(savedTemplate)

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_ERROR).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.SAVE_BUTTON).performScrollTo().performClick()
        assertNotNull(savedTemplate)
        assertNull(savedTemplate?.endDate)
        assertEquals(LocalDate.of(2026, 3, 20), savedTemplate?.startDate)
    }

    @Test
    fun manualCashDialog_rejectsRepeatEndDateBeforeStartDateAndAllowsSaveAfterFix() {
        var savedTemplate: ManualRecurringTemplate? = null
        composeRule.setContent {
            MySmsTheme {
                PassbookManualCashEditorSheet(
                    existingExpense = null,
                    defaultEpochMillis = refMillis,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = {},
                    onSaveRecurringTemplate = { savedTemplate = it },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performTextInput("800")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT).performTextInput("Maid Salary")
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.REPEAT_TOGGLE_CHIP).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_BUTTON).performScrollTo().performClick()
        pickDayInOpenModal("10", PassbookManualRecurringTestTags.DATE_PICKER_CONFIRM)

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_ERROR).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        assertNull(savedTemplate)

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_BUTTON).performScrollTo().performClick()
        pickDayInOpenModal("25", PassbookManualRecurringTestTags.DATE_PICKER_CONFIRM)
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_ERROR).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        assertEquals(LocalDate.of(2026, 3, 25), savedTemplate?.endDate)
    }

    @Test
    fun manualCashDialog_movingStartDatePastRepeatEndDateShowsInlineErrorAndClearAllowsSave() {
        var savedTemplate: ManualRecurringTemplate? = null
        composeRule.setContent {
            MySmsTheme {
                PassbookManualCashEditorSheet(
                    existingExpense = null,
                    defaultEpochMillis = refMillis,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = {},
                    onSaveRecurringTemplate = { savedTemplate = it },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performTextInput("500")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT).performTextInput("Milk Delivery")
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.REPEAT_TOGGLE_CHIP).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_BUTTON).performScrollTo().performClick()
        pickDayInOpenModal("18", PassbookManualRecurringTestTags.DATE_PICKER_CONFIRM)
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_ERROR).assertDoesNotExist()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.DATE_PICKER_BUTTON).performScrollTo().performClick()
        pickDayInOpenModal("22", PassbookManualCashTestTags.DATE_PICKER_CONFIRM)

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_ERROR).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        assertNull(savedTemplate)

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.END_DATE_ERROR).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        assertNotNull(savedTemplate)
        assertNull(savedTemplate?.endDate)
    }

    @Test
    fun passbookScreen_skipShowsAccessibleUndoSnackbarWithoutAmountsAndUndoRestoresDueRow() {
        val store = InMemoryPassbookManualRecurringStore()
        val viewModel = createPassbookViewModel(store)
        viewModel.toggleHideBalances()
        val template =
            ManualRecurringTemplate(
                id = "mrt_rent",
                direction = TransactionDirection.DEBIT,
                merchantName = "House Rent",
                amountPaise = 1_500_000L,
                cadence = PassbookRecurringCadence.MONTHLY,
                startDate = LocalDate.of(2026, 3, 1),
                remainingCount = 1,
            )
        viewModel.saveManualRecurringTemplate(template)
        val dueKey = PassbookManualRecurringScheduleEngine.occurrenceKey(template.id, LocalDate.of(2026, 3, 1))

        mountBudgetsPassbookScreen(viewModel)

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookManualRecurringTestTags.DUE_PROMPT_CARD))
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.dueSkipButton(dueKey)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.DUE_PROMPT_CARD).assertDoesNotExist()
        composeRule.onNodeWithText("Skipped House Rent").assertIsDisplayed()
        composeRule.onNodeWithText("₹15,000", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.DUE_PROMPT_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.dueSkipButton(dueKey)).assertIsDisplayed()
        assertEquals(
            1,
            store.templates.value
                .single()
                .remainingCount,
        )
    }

    @Test
    fun passbookScreen_sequentialSkipsReplacePreviousSnackbarAndUndoLatestCleanly() {
        val store = InMemoryPassbookManualRecurringStore()
        val viewModel = createPassbookViewModel(store)
        val rent =
            ManualRecurringTemplate(
                id = "mrt_rent",
                merchantName = "House Rent",
                amountPaise = 1_500_000L,
                startDate = LocalDate.of(2026, 3, 1),
            )
        val milk =
            ManualRecurringTemplate(
                id = "mrt_milk",
                merchantName = "Milk Vendor",
                amountPaise = 12_000L,
                startDate = LocalDate.of(2026, 3, 5),
            )
        viewModel.saveManualRecurringTemplate(rent)
        viewModel.saveManualRecurringTemplate(milk)
        val rentKey = PassbookManualRecurringScheduleEngine.occurrenceKey(rent.id, LocalDate.of(2026, 3, 1))
        val milkKey = PassbookManualRecurringScheduleEngine.occurrenceKey(milk.id, LocalDate.of(2026, 3, 5))

        mountBudgetsPassbookScreen(viewModel)

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookManualRecurringTestTags.DUE_PROMPT_CARD))
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.dueSkipButton(rentKey)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Skipped House Rent").assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.dueSkipButton(milkKey)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Skipped Milk Vendor").assertIsDisplayed()
        composeRule.onNodeWithText("Skipped House Rent").assertDoesNotExist()

        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.dueSkipButton(milkKey)).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.dueSkipButton(rentKey)).assertDoesNotExist()
        assertNotNull(store.occurrences.value[rentKey])
        assertNull(store.occurrences.value[milkKey])
    }

    private fun createPassbookViewModel(store: InMemoryPassbookManualRecurringStore): PassbookViewModel {
        val dispatcher = UnconfinedTestDispatcher()
        return PassbookViewModel(
            initialReferenceTimeMillis = refMillis,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            localMetadataStore = InMemoryPassbookLocalMetadataStore(),
            manualRecurringStore = store,
        )
    }

    private fun mountBudgetsPassbookScreen(viewModel: PassbookViewModel) {
        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = viewModel::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    selectedTab = PassbookTab.BUDGETS_AND_BILLS,
                    onSkipDueManualRecurringOccurrence = viewModel::skipDueManualRecurringOccurrence,
                    onUndoSkipDueManualRecurringOccurrence = viewModel::undoSkipDueManualRecurringOccurrence,
                )
            }
        }
    }
}
