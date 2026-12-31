package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookManualRecurringUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val refMillis: Long =
        ZonedDateTime
            .of(2026, 3, 15, 12, 0, 0, 0, PassbookManualRecurringScheduleEngine.INDIA_ZONE)
            .toInstant()
            .toEpochMilli()

    @Test
    fun recurringBillsCard_showsAddRecurringCtaInEmptyStateAndDisplaysIncomeSection() {
        var addClicked = false
        var managedIncome: ManualRecurringTemplate? = null
        val incomeTemplate =
            ManualRecurringTemplate(
                id = "mrt_salary",
                direction = TransactionDirection.CREDIT,
                merchantName = "Freelance Retainer",
                amountPaise = 2_500_000L,
                cadence = PassbookRecurringCadence.MONTHLY,
                startDate = LocalDate.of(2026, 3, 1),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookRecurringBillsCard(
                    summary = PassbookRecurringBillsSummary(),
                    hideBalances = false,
                    onAddManualRecurring = { addClicked = true },
                    manualIncomeTemplates = listOf(incomeTemplate),
                    onManageManualTemplate = { managedIncome = it },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.ADD_BUTTON).assertIsDisplayed().performClick()
        assertTrue(addClicked)

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.INCOME_SECTION).assertIsDisplayed()
        composeRule.onNodeWithText("Freelance Retainer").assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.incomeManageButton("mrt_salary"))
            .assertIsDisplayed()
            .performClick()
        assertEquals("mrt_salary", managedIncome?.id)
    }

    @Test
    fun dueRecurringPromptCard_masksAmountsWhenHideBalancesAndTriggersActions() {
        val template =
            ManualRecurringTemplate(
                id = "mrt_rent",
                merchantName = "House Rent",
                amountPaise = 1_500_000L,
                cadence = PassbookRecurringCadence.MONTHLY,
                startDate = LocalDate.of(2026, 3, 1),
            )
        val due =
            DueManualRecurringOccurrence(
                template = template,
                dueDate = LocalDate.of(2026, 3, 1),
            )
        var confirmedKey: String? = null
        var editedKey: String? = null
        var skippedKey: String? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookDueRecurringPromptCard(
                    dueOccurrences = listOf(due),
                    hideBalances = true,
                    onConfirm = { confirmedKey = it.occurrenceKey },
                    onEditAndLog = { editedKey = it.occurrenceKey },
                    onSkip = { skippedKey = it.occurrenceKey },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.DUE_PROMPT_CARD).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("House Rent, Amount hidden", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("₹15,000").assertDoesNotExist()

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.dueConfirmButton(due.occurrenceKey)).performClick()
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.dueEditButton(due.occurrenceKey)).performClick()
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.dueSkipButton(due.occurrenceKey)).performClick()

        assertEquals(due.occurrenceKey, confirmedKey)
        assertEquals(due.occurrenceKey, editedKey)
        assertEquals(due.occurrenceKey, skippedKey)
    }

    @Test
    fun manualRecurringTemplateSheet_savesNewTemplateWithCadenceAndPostingMode() {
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

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.AMOUNT_INPUT).performTextInput("1250")
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.MERCHANT_INPUT).performTextInput("Broadband Bill")
        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.cadenceChip(PassbookRecurringCadence.WEEKLY))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(
                PassbookManualRecurringTestTags.postingModeChip(PassbookManualRecurringPostingMode.AUTO_POST),
            ).performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.SAVE_BUTTON)
            .performScrollTo()
            .performClick()

        val result = savedTemplate
        assertNotNull(result)
        assertEquals("Broadband Bill", result?.merchantName)
        assertEquals(125_000L, result?.amountPaise)
        assertEquals(PassbookRecurringCadence.WEEKLY, result?.cadence)
        assertEquals(PassbookManualRecurringPostingMode.AUTO_POST, result?.postingMode)
        assertEquals(LocalDate.of(2026, 3, 15), result?.startDate)
    }

    @Test
    fun manualCashEditorSheet_repeatToggleSavesRecurringTemplate() {
        var savedTemplate: ManualRecurringTemplate? = null
        var savedSingleExpense: ManualCashExpense? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookManualCashEditorSheet(
                    existingExpense = null,
                    defaultEpochMillis = refMillis,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { savedSingleExpense = it },
                    onSaveRecurringTemplate = { savedTemplate = it },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performTextInput("800")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT).performTextInput("Maid Salary")
        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.REPEAT_TOGGLE_CHIP)
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.cadenceChip(PassbookRecurringCadence.MONTHLY))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON)
            .performScrollTo()
            .performClick()

        assertEquals(null, savedSingleExpense)
        assertNotNull(savedTemplate)
        assertEquals("Maid Salary", savedTemplate?.merchantName)
        assertEquals(80_000L, savedTemplate?.amountPaise)
        assertEquals(PassbookRecurringCadence.MONTHLY, savedTemplate?.cadence)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "fr-rFR")
    fun manualRecurringTemplateSheet_formatsStartDateUsingLocalLocale() {
        val previousDefault = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val startDateEpoch = PassbookManualRecurringScheduleEngine.dueDateNoonEpochMillis(LocalDate.of(2026, 5, 15))
            val expectedFr = formatEpochMillisForCashDateDisplay(startDateEpoch, locale = Locale.FRANCE)
            val expectedUs = formatEpochMillisForCashDateDisplay(startDateEpoch, locale = Locale.US)
            assertNotEquals(expectedFr, expectedUs)

            composeRule.setContent {
                MySmsTheme {
                    PassbookManualRecurringTemplateSheet(
                        existingTemplate = null,
                        defaultEpochMillis = startDateEpoch,
                        hideBalances = false,
                        onDismiss = {},
                        onSave = {},
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag(PassbookManualRecurringTestTags.START_DATE_VALUE, useUnmergedTree = true)
                .performScrollTo()
                .assertTextContains(expectedFr, substring = true)
        } finally {
            Locale.setDefault(previousDefault)
        }
    }
}
