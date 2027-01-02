package com.mysmsapp.privatesms.feature.reminders

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1313ManualBillEditorTest {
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
    val composeRule = createComposeRule()

    @Test
    fun parseOptionalBillAmountPaise_handlesValidBlankInvalidNegativeAndOverflowInputs() {
        assertEquals(BillAmountParseResult.Empty, parseOptionalBillAmountPaise(""))
        assertEquals(BillAmountParseResult.Empty, parseOptionalBillAmountPaise("   "))

        assertEquals(BillAmountParseResult.Valid(125_000L), parseOptionalBillAmountPaise("1250"))
        assertEquals(BillAmountParseResult.Valid(125_050L), parseOptionalBillAmountPaise("1,250.5"))
        assertEquals(BillAmountParseResult.Valid(125_050L), parseOptionalBillAmountPaise("1,250.50"))
        assertEquals(BillAmountParseResult.Valid(125_000_000L), parseOptionalBillAmountPaise("12,50,000"))
        assertEquals(BillAmountParseResult.Valid(50L), parseOptionalBillAmountPaise(".50"))
        assertEquals(BillAmountParseResult.Valid(75L), parseOptionalBillAmountPaise("0.75"))
        assertEquals(BillAmountParseResult.Valid(Long.MAX_VALUE), parseOptionalBillAmountPaise("92233720368547758.07"))

        assertEquals(BillAmountParseResult.Invalid, parseOptionalBillAmountPaise("0"))
        assertEquals(BillAmountParseResult.Invalid, parseOptionalBillAmountPaise("0.00"))
        assertEquals(BillAmountParseResult.Invalid, parseOptionalBillAmountPaise("-100"))
        assertEquals(BillAmountParseResult.Invalid, parseOptionalBillAmountPaise("+100"))
        assertEquals(BillAmountParseResult.Invalid, parseOptionalBillAmountPaise("12.345"))
        assertEquals(BillAmountParseResult.Invalid, parseOptionalBillAmountPaise("12..34"))
        assertEquals(BillAmountParseResult.Invalid, parseOptionalBillAmountPaise("1,,000"))
        assertEquals(BillAmountParseResult.Invalid, parseOptionalBillAmountPaise("abc"))
        assertEquals(BillAmountParseResult.Invalid, parseOptionalBillAmountPaise("1e5"))

        assertEquals(BillAmountParseResult.Overflow, parseOptionalBillAmountPaise("92233720368547758.08"))
        assertEquals(BillAmountParseResult.Overflow, parseOptionalBillAmountPaise("99999999999999999999"))
    }

    @Test
    fun billFields_showOnlyForBillType_andAllowOptionalBillerAndAmountOnCreate() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val savedPayloads = mutableListOf<SavedBillPayload>()

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "New Reminder",
                    initialTitle = "",
                    initialType = ReminderType.CUSTOM,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { title, type, _, _, _, providerName, amountPaise ->
                        savedPayloads += SavedBillPayload(title, type, providerName, amountPaise)
                    },
                )
            }
        }

        // Hidden for CUSTOM
        composeRule.onNodeWithTag("new_reminder_biller_input").assertDoesNotExist()
        composeRule.onNodeWithTag("new_reminder_bill_amount_input").assertDoesNotExist()

        // Selecting BILL reveals both fields with >= 48dp touch target height
        composeRule.onNodeWithTag("new_reminder_type_${ReminderType.BILL.name}").performScrollTo().performClick()
        composeRule
            .onNodeWithTag("new_reminder_biller_input")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("new_reminder_bill_amount_input")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Switching to TRAVEL hides them again
        composeRule.onNodeWithTag("new_reminder_type_${ReminderType.TRAVEL.name}").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_biller_input").assertDoesNotExist()
        composeRule.onNodeWithTag("new_reminder_bill_amount_input").assertDoesNotExist()

        // Switch back to BILL, save with blank biller and blank amount -> saves cleanly with nulls
        composeRule.onNodeWithTag("new_reminder_type_${ReminderType.BILL.name}").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_title_input").performScrollTo().performTextInput("Internet Bill")
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()

        assertEquals(1, savedPayloads.size)
        assertEquals("Internet Bill", savedPayloads[0].title)
        assertEquals(ReminderType.BILL, savedPayloads[0].type)
        assertNull(savedPayloads[0].providerName)
        assertNull(savedPayloads[0].amountPaise)

        // Fill biller and amount -> saves trimmed providerName and exact paise
        composeRule.onNodeWithTag("new_reminder_biller_input").performScrollTo().performTextInput("  ACT Fibernet  ")
        composeRule.onNodeWithTag("new_reminder_bill_amount_input").performScrollTo().performTextInput("1,499.50")
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()

        assertEquals(2, savedPayloads.size)
        assertEquals("ACT Fibernet", savedPayloads[1].providerName)
        assertEquals(149_950L, savedPayloads[1].amountPaise)
    }

    @Test
    fun invalidNegativeAndOverflowAmounts_blockSaveWithAssertiveLiveRegionError() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        var saveCount = 0

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "New Reminder",
                    initialTitle = "Rent",
                    initialType = ReminderType.BILL,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _, _, _, _, _ -> saveCount += 1 },
                )
            }
        }

        val assertiveMatcher = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive)

        // Negative amount blocks save
        composeRule.onNodeWithTag("new_reminder_bill_amount_input").performScrollTo().performTextInput("-500")
        composeRule
            .onNodeWithTag("new_reminder_bill_amount_error", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(assertiveMatcher)
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        assertEquals(0, saveCount)

        // Overflow amount blocks save
        composeRule.onNodeWithTag("new_reminder_bill_amount_input").performScrollTo().performTextClearance()
        composeRule
            .onNodeWithTag("new_reminder_bill_amount_input")
            .performScrollTo()
            .performTextInput("99999999999999999999")
        composeRule
            .onNodeWithTag("new_reminder_bill_amount_error", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(assertiveMatcher)
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        assertEquals(0, saveCount)

        // Clearing back to blank allows save
        composeRule.onNodeWithTag("new_reminder_bill_amount_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("new_reminder_bill_amount_error", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        assertEquals(1, saveCount)
    }

    @Test
    fun editingBillerOrBillAmount_marksHasUnsavedChangesAndPromptsDiscardDialog() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "Edit Reminder",
                    initialTitle = "Electricity Bill",
                    initialType = ReminderType.BILL,
                    initialEventEpochMillis = fixedNow + 7_200_000L,
                    initialProviderName = "BESCOM",
                    initialAmountPaise = 185_000L,
                    nowProvider = { fixedNow },
                    onDismiss = { dismissCount += 1 },
                    onSave = { _, _, _, _, _, _, _ -> },
                )
            }
        }

        // Editing biller name triggers discard dialog on dismiss
        composeRule.onNodeWithTag("new_reminder_biller_input").performScrollTo().performTextInput(" Power")
        composeRule.onNodeWithTag("new_reminder_close_button").performClick()
        composeRule.onNodeWithTag("reminder_editor_discard_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_editor_discard_keep_button").performClick()
        assertEquals(0, dismissCount)

        // Revert biller name -> clean dismiss
        composeRule.onNodeWithTag("new_reminder_biller_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("new_reminder_biller_input").performScrollTo().performTextInput("BESCOM")
        composeRule.onNodeWithTag("new_reminder_close_button").performClick()
        composeRule.onNodeWithTag("reminder_editor_discard_dialog").assertDoesNotExist()
        assertEquals(1, dismissCount)

        // Editing bill amount triggers discard dialog on dismiss
        composeRule.onNodeWithTag("new_reminder_bill_amount_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("new_reminder_bill_amount_input").performScrollTo().performTextInput("2000")
        composeRule.onNodeWithTag("new_reminder_close_button").performClick()
        composeRule.onNodeWithTag("reminder_editor_discard_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_editor_discard_confirm_button").performClick()
        assertEquals(2, dismissCount)
    }

    @Test
    fun editExistingBill_prefillsAndClearsOnSwitchAwayFromBill() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val savedPayloads = mutableListOf<SavedBillPayload>()

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "Edit Reminder",
                    initialTitle = "Gas Bill",
                    initialType = ReminderType.BILL,
                    initialEventEpochMillis = fixedNow + 7_200_000L,
                    initialProviderName = "GAIL",
                    initialAmountPaise = 92_550L,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { title, type, _, _, _, providerName, amountPaise ->
                        savedPayloads += SavedBillPayload(title, type, providerName, amountPaise)
                    },
                )
            }
        }

        composeRule.onNodeWithTag("new_reminder_biller_input").performScrollTo().assertTextContains("GAIL")
        composeRule.onNodeWithTag("new_reminder_bill_amount_input").performScrollTo().assertTextContains("925.50")

        // Switch away from BILL -> clears providerName and amountPaise
        composeRule.onNodeWithTag("new_reminder_type_${ReminderType.CUSTOM.name}").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()

        assertEquals(1, savedPayloads.size)
        assertEquals(ReminderType.CUSTOM, savedPayloads[0].type)
        assertNull(savedPayloads[0].providerName)
        assertNull(savedPayloads[0].amountPaise)
    }

    @Test
    fun financeLock_hidesExistingAmountDisablesFieldAndPreservesAmountOnSave() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val savedPayloads = mutableListOf<SavedBillPayload>()

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "Edit Reminder",
                    initialTitle = "HDFC Card",
                    initialType = ReminderType.BILL,
                    initialEventEpochMillis = fixedNow + 7_200_000L,
                    initialProviderName = "HDFC",
                    initialAmountPaise = 450_000L,
                    isFinanceLocked = true,
                    hidePassbookBalances = false,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { title, type, _, _, _, providerName, amountPaise ->
                        savedPayloads += SavedBillPayload(title, type, providerName, amountPaise)
                    },
                )
            }
        }

        // Amount field is disabled and does NOT expose 4500
        composeRule
            .onNodeWithTag("new_reminder_bill_amount_input")
            .performScrollTo()
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag("new_reminder_bill_amount_helper", useUnmergedTree = true)
            .assertIsDisplayed()

        // Saving preserves the locked initialAmountPaise
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        assertEquals(1, savedPayloads.size)
        assertEquals(450_000L, savedPayloads[0].amountPaise)
    }

    @Test
    fun financeLock_blocksTypeSwitchAndBillerEditAndPreservesBillMetadataOnSave() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val savedPayloads = mutableListOf<SavedBillPayload>()

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "Edit Reminder",
                    initialTitle = "Utility Bill",
                    initialType = ReminderType.BILL,
                    initialEventEpochMillis = fixedNow + 7_200_000L,
                    initialProviderName = "Utility Co",
                    initialAmountPaise = 123_400L,
                    isFinanceLocked = true,
                    hidePassbookBalances = false,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { title, type, _, _, _, providerName, amountPaise ->
                        savedPayloads += SavedBillPayload(title, type, providerName, amountPaise)
                    },
                )
            }
        }

        // Switching away from BILL is disabled while Finance Lock protects an existing bill amount
        composeRule
            .onNodeWithTag("new_reminder_type_${ReminderType.CUSTOM.name}")
            .performScrollTo()
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag("new_reminder_type_${ReminderType.BILL.name}")
            .performScrollTo()
            .assertIsEnabled()

        // Biller and amount fields are both disabled
        composeRule
            .onNodeWithTag("new_reminder_biller_input")
            .performScrollTo()
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag("new_reminder_bill_amount_input")
            .performScrollTo()
            .assertIsNotEnabled()

        // Saving preserves ReminderType.BILL, providerName, and amountPaise
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        assertEquals(1, savedPayloads.size)
        assertEquals(ReminderType.BILL, savedPayloads[0].type)
        assertEquals("Utility Co", savedPayloads[0].providerName)
        assertEquals(123_400L, savedPayloads[0].amountPaise)
    }

    @Test
    fun hidePassbookBalances_hidesExistingAmountPreservesWhenBlankAndReplacesWhenEntered() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val savedPayloads = mutableListOf<SavedBillPayload>()

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "Edit Reminder",
                    initialTitle = "BESCOM Bill",
                    initialType = ReminderType.BILL,
                    initialEventEpochMillis = fixedNow + 7_200_000L,
                    initialProviderName = "BESCOM",
                    initialAmountPaise = 184_000L,
                    isFinanceLocked = false,
                    hidePassbookBalances = true,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { title, type, _, _, _, providerName, amountPaise ->
                        savedPayloads += SavedBillPayload(title, type, providerName, amountPaise)
                    },
                )
            }
        }

        composeRule
            .onNodeWithTag("new_reminder_bill_amount_helper", useUnmergedTree = true)
            .assertIsDisplayed()

        // Leaving blank preserves existing amountPaise
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        assertEquals(1, savedPayloads.size)
        assertEquals(184_000L, savedPayloads[0].amountPaise)

        // Typing a new amount replaces it
        composeRule.onNodeWithTag("new_reminder_bill_amount_input").performScrollTo().performTextInput("2100.25")
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        assertEquals(2, savedPayloads.size)
        assertEquals(210_025L, savedPayloads[1].amountPaise)
    }

    private data class SavedBillPayload(
        val title: String,
        val type: ReminderType,
        val providerName: String?,
        val amountPaise: Long?,
    )
}
