package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1240RecurringRenewalUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val refMillis: Long =
        ZonedDateTime
            .of(2026, 12, 10, 12, 0, 0, 0, PassbookManualRecurringScheduleEngine.INDIA_ZONE)
            .toInstant()
            .toEpochMilli()

    @Test
    fun commitmentSheet_savesSelectedLeadDaysAndReminderToggle() {
        val item =
            PassbookRecurringBillItem(
                merchantKey = "netflix",
                merchantDisplayName = "Netflix",
                amountPaise = 64_900L,
                category = PassbookExpenseCategory.SUBSCRIPTIONS,
                status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
                dateEpochMillis = refMillis,
                accountLast4 = "4321",
                cadence = PassbookRecurringCadence.MONTHLY,
                commitmentKind = PassbookCommitmentKind.SUBSCRIPTION,
                reminderEnabled = true,
                reminderLeadDays = null,
            )
        var savedReminderEnabled: Boolean? = null
        var savedReminderLeadDays: Int? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookRecurringCommitmentSheet(
                    item = item,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _ -> },
                    onReset = {},
                    onSaveReminderSettings = { enabled, leadDays ->
                        savedReminderEnabled = enabled
                        savedReminderLeadDays = leadDays
                    },
                )
            }
        }

        // All four preset lead-time chips (0, 1, 3, 7 days) must be visible when reminders are enabled.
        for (days in PassbookRecurringRenewalAlertKeys.REMINDER_LEAD_DAYS_PRESETS) {
            composeRule
                .onNodeWithTag(PassbookRecurringSheetTestTags.reminderLeadDaysChip(days))
                .performScrollTo()
                .assertIsDisplayed()
        }

        // Select 7 days lead time and save.
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.reminderLeadDaysChip(7))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.SAVE_BUTTON)
            .performScrollTo()
            .performClick()

        assertEquals(true, savedReminderEnabled)
        assertEquals(7, savedReminderLeadDays)
    }

    @Test
    fun commitmentSheet_togglingReminderOffHidesLeadChipsAndPersistsDisabled() {
        val item =
            PassbookRecurringBillItem(
                merchantKey = "spotify",
                merchantDisplayName = "Spotify",
                amountPaise = 11_900L,
                category = PassbookExpenseCategory.SUBSCRIPTIONS,
                status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
                dateEpochMillis = refMillis,
                accountLast4 = "4321",
                cadence = PassbookRecurringCadence.MONTHLY,
                commitmentKind = PassbookCommitmentKind.SUBSCRIPTION,
                reminderEnabled = true,
                reminderLeadDays = 3,
            )
        var savedReminderEnabled: Boolean? = null
        var savedReminderLeadDays: Int? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookRecurringCommitmentSheet(
                    item = item,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _ -> },
                    onReset = {},
                    onSaveReminderSettings = { enabled, leadDays ->
                        savedReminderEnabled = enabled
                        savedReminderLeadDays = leadDays
                    },
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.REMINDER_TOGGLE_CHIP)
            .performScrollTo()
            .performClick()

        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.reminderLeadDaysChip(3))
            .assertDoesNotExist()

        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.SAVE_BUTTON)
            .performScrollTo()
            .performClick()

        assertEquals(false, savedReminderEnabled)
        assertEquals(3, savedReminderLeadDays)
    }

    @Test
    fun manualRecurringTemplateSheet_savesReminderToggleAndCustomLeadDays() {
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

        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.MERCHANT_INPUT)
            .performScrollTo()
            .performTextInput("House Rent")
        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.AMOUNT_INPUT)
            .performScrollTo()
            .performTextInput("18000")

        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.reminderLeadDaysChip(1))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.SAVE_BUTTON)
            .performScrollTo()
            .performClick()

        assertNotNull(savedTemplate)
        assertTrue(savedTemplate!!.reminderEnabled)
        assertEquals(1, savedTemplate!!.reminderLeadDays)
        assertEquals(LocalDate.of(2026, 12, 10), savedTemplate!!.startDate)
    }

    @Test
    fun manualRecurringTemplateSheet_editingExistingTemplateAllowsDisablingReminder() {
        val existing =
            ManualRecurringTemplate(
                id = "tpl-existing",
                merchantName = "Broadband",
                amountPaise = 99_900L,
                cadence = PassbookRecurringCadence.MONTHLY,
                startDate = LocalDate.of(2026, 12, 10),
                reminderEnabled = true,
                reminderLeadDays = 3,
            )
        var savedTemplate: ManualRecurringTemplate? = null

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

        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.REMINDER_TOGGLE_CHIP)
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.SAVE_BUTTON)
            .performScrollTo()
            .performClick()

        assertNotNull(savedTemplate)
        assertFalse(savedTemplate!!.reminderEnabled)
        assertEquals(3, savedTemplate!!.reminderLeadDays)
    }
}
