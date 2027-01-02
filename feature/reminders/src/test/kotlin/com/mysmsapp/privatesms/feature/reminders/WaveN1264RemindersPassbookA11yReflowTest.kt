package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1264RemindersPassbookA11yReflowTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = app.packageName
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
                Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi")
    @Suppress("LongMethod")
    fun completedPassbookProvenanceButton_satisfiesLabelInNameAndPreservesReminderContext() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val visibleLabel = app.getString(R.string.reminders_passbook_provenance_badge)
        val openedTransactionIds = mutableListOf<String>()
        val completedBill =
            ReminderCardUiModel(
                reminderId = "bill-provenance-a11y",
                reminderType = ReminderType.BILL,
                title = "HDFC Credit Card Bill",
                subtitle = "HDFC Bank · Card XX4821",
                scheduleSummary = "Paid via Passbook · Nov 20",
                scheduleDisplay =
                    ReminderScheduleDisplay.Completed(
                        completedLabelRes = R.string.reminders_completed_paid_via_passbook,
                        formattedUpdatedDateTime = "Nov 20",
                    ),
                providerName = "HDFC Bank",
                amountPaise = 2_450_000L,
                eventEpochMillis = 1_795_500_000_000L,
                matchedTransactionId = "txn-cc-4821",
                isCompleted = true,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(completedReminders = listOf(completedBill)),
                    onOpenPassbookTransaction = { openedTransactionIds += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.FILTER_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.filterSheetOption(ReminderFilterCategory.COMPLETED)).performClick()
        composeRule.waitForIdle()

        val badgeNode =
            composeRule
                .onNodeWithTag(RemindersTestTags.completedPassbookProvenanceBadge("bill-provenance-a11y"))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .fetchSemanticsNode()

        val contentDescription =
            badgeNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.singleOrNull()
        assertNotNull("Expected provenance button contentDescription", contentDescription)
        assertTrue(
            "Expected contentDescription '$contentDescription' to begin verbatim with visible label '$visibleLabel'",
            contentDescription!!.startsWith(visibleLabel),
        )
        assertTrue(
            "Expected contentDescription '$contentDescription' to preserve reminder title context",
            contentDescription.contains("HDFC Credit Card Bill"),
        )

        composeRule
            .onNodeWithTag(RemindersTestTags.completedPassbookProvenanceBadge("bill-provenance-a11y"))
            .performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("txn-cc-4821"), openedTransactionIds)
    }

    @Test
    @Suppress("LongMethod")
    fun billPaymentPassbookLinkSection_speaksHiddenAmountAlternativeOnSelectedNoticeAndCandidateRow() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val hiddenSpoken = app.getString(R.string.reminder_bill_payment_amount_hidden_cd)
        val hiddenVisual =
            InrCurrencyFormatter
                .formatMaskedAmountDisplay(
                    paise = 185_000L,
                    hideBalances = true,
                    hiddenAmountLabel = hiddenSpoken,
                ).visualText
        val candidate =
            PassbookDebitCandidateUiModel(
                transactionId = "txn-hidden-1",
                merchantDisplayName = "Airtel Payments",
                amountPaise = 185_000L,
                formattedOccurredAt = "Nov 19",
                accountLabel = "HDFC Bank XX4821",
                occurredAtEpochMillis = 1_795_490_000_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = sampleBillReminder(),
                        isFinanceLocked = false,
                        hidePassbookBalances = true,
                        passbookDebitCandidates = listOf(candidate),
                        onLogPayment = { _, _ -> },
                        onDeletePayment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        val candidateNode =
            composeRule
                .onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-hidden-1"))
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val candidateCd = candidateNode.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()
        assertNotNull("Expected candidate row contentDescription", candidateCd)
        assertTrue(
            "Expected candidate row spoken label '$candidateCd' to contain '$hiddenSpoken'",
            candidateCd!!.contains(hiddenSpoken),
        )
        assertFalse(
            "Expected candidate row spoken label '$candidateCd' not to read raw mask '$hiddenVisual'",
            candidateCd.contains(hiddenVisual),
        )

        composeRule
            .onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-hidden-1"))
            .performClick()
        composeRule.waitForIdle()

        val selectedNoticeNode =
            composeRule
                .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_SELECTED_NOTICE)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val visibleText =
            selectedNoticeNode.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString("") { it.text }
                .orEmpty()
        assertTrue(
            "Expected selected notice visible text '$visibleText' to keep masked '$hiddenVisual'",
            visibleText.contains(hiddenVisual),
        )

        val selectedNoticeCd =
            selectedNoticeNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.singleOrNull()
        val expectedSpokenNotice =
            app.getString(
                R.string.reminder_bill_payment_link_selected_notice,
                "Airtel Payments",
                hiddenSpoken,
            )
        assertEquals(expectedSpokenNotice, selectedNoticeCd)
        assertFalse(
            "Expected selected notice contentDescription not to contain raw bullet mask",
            selectedNoticeCd!!.contains(hiddenVisual),
        )
    }

    @Test
    fun billPaymentPassbookLinkSection_doesNotOverrideSelectedNoticeCdWhenBalancesVisible() {
        val candidate =
            PassbookDebitCandidateUiModel(
                transactionId = "txn-visible-1",
                merchantDisplayName = "BESCOM Online",
                amountPaise = 300_000L,
                formattedOccurredAt = "Nov 19",
                accountLabel = "HDFC Bank XX4821",
                occurredAtEpochMillis = 1_795_490_000_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = sampleBillReminder(),
                        isFinanceLocked = false,
                        hidePassbookBalances = false,
                        passbookDebitCandidates = listOf(candidate),
                        onLogPayment = { _, _ -> },
                        onDeletePayment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-visible-1"))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        val selectedNoticeNode =
            composeRule
                .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_SELECTED_NOTICE)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertNull(
            "Expected no hidden-amount contentDescription override when balances are visible",
            selectedNoticeNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
    }

    @Test
    @Suppress("LongMethod")
    fun billPaymentPassbookLinkSection_wrapsCandidateRadioRowsInSelectableGroup() {
        val candidates =
            listOf(
                PassbookDebitCandidateUiModel(
                    transactionId = "txn-radio-1",
                    merchantDisplayName = "BESCOM Online",
                    amountPaise = 150_000L,
                    formattedOccurredAt = "Nov 18",
                    accountLabel = "HDFC Bank XX4821",
                    occurredAtEpochMillis = 1_795_480_000_000L,
                ),
                PassbookDebitCandidateUiModel(
                    transactionId = "txn-radio-2",
                    merchantDisplayName = "BESCOM AutoPay",
                    amountPaise = 300_000L,
                    formattedOccurredAt = "Nov 19",
                    accountLabel = "ICICI Bank XX9012",
                    occurredAtEpochMillis = 1_795_490_000_000L,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = sampleBillReminder(),
                        isFinanceLocked = false,
                        hidePassbookBalances = false,
                        passbookDebitCandidates = candidates,
                        onLogPayment = { _, _ -> },
                        onDeletePayment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_CANDIDATES_GROUP)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

        composeRule
            .onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-radio-1"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-radio-1"))
            .assertIsSelected()
        composeRule
            .onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-radio-2"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
    }

    @Test
    @Config(qualifiers = "w320dp-h1200dp-xxhdpi")
    @Suppress("LongMethod")
    fun billPaymentPassbookCandidateRow_reflowsWithoutClippingAt320dpAnd200PercentFontScale() {
        val amountPaise = 1_234_500L
        val formattedAmount = InrCurrencyFormatter.formatRupeesFromPaise(amountPaise)
        val candidate =
            PassbookDebitCandidateUiModel(
                transactionId = "txn-reflow-1",
                merchantDisplayName = "Bangalore Electricity Supply Company Online Portal",
                amountPaise = amountPaise,
                formattedOccurredAt = "19 Nov 2026, 09:45 AM",
                accountLabel = "HDFC Bank Savings XX4821",
                occurredAtEpochMillis = 1_795_490_000_000L,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        BillPaymentPassbookLinkSection(
                            isFinanceLocked = false,
                            hidePassbookBalances = false,
                            candidates = listOf(candidate),
                            selectedTransactionId = null,
                            isSavingPayment = false,
                            onSelectCandidate = {},
                            onClearSelection = {},
                            onUnlockFinanceClick = null,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON)
            .performClick()
        composeRule.waitForIdle()

        val rowBounds =
            composeRule
                .onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-reflow-1"))
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        val merchantBounds =
            composeRule
                .onNodeWithText(candidate.merchantDisplayName, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val metadataBounds =
            composeRule
                .onNodeWithText("${candidate.formattedOccurredAt} · ${candidate.accountLabel}", useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val amountBounds =
            composeRule
                .onNodeWithText(formattedAmount, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue(
            "Expected merchant text to stay within row width ($merchantBounds vs $rowBounds)",
            merchantBounds.right <= rowBounds.right + 1f,
        )
        assertTrue(
            "Expected metadata text to stay within row width ($metadataBounds vs $rowBounds)",
            metadataBounds.right <= rowBounds.right + 1f,
        )
        assertTrue(
            "Expected amount text to stay within row width ($amountBounds vs $rowBounds)",
            amountBounds.right <= rowBounds.right + 1f,
        )
        assertTrue(
            "Expected amount to stack below metadata at 200% font scale ($amountBounds vs $metadataBounds)",
            amountBounds.top >= metadataBounds.bottom - 1f,
        )
    }

    @Test
    @Config(qualifiers = "w370dp-h900dp-xxhdpi")
    fun remindersTopBar_nonStackedAndLargeFontLayoutsStayWithinContainerBounds() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.3f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(370.dp).testTag("topbar_nonstacked_root")) {
                        RemindersScreen(state = RemindersUiState(isLoading = false))
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val rootBounds = composeRule.onNodeWithTag("topbar_nonstacked_root").fetchSemanticsNode().boundsInRoot
        val titleBounds =
            composeRule
                .onNodeWithText("Reminders", useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val schedulerBounds =
            composeRule
                .onNodeWithTag("reminders_open_scheduler_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue("Title must stay within container ($titleBounds vs $rootBounds)", titleBounds.right <= rootBounds.right + 1f)
        assertTrue(
            "Scheduled SMS button must stay within container ($schedulerBounds vs $rootBounds)",
            schedulerBounds.right <= rootBounds.right + 1f,
        )
        assertTrue(
            "Title and Scheduled SMS button must not overlap ($titleBounds vs $schedulerBounds)",
            schedulerBounds.left >= titleBounds.right - 1f || schedulerBounds.top >= titleBounds.bottom - 1f,
        )
    }

    private fun sampleBillReminder(): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = "bill-a11y-1",
            reminderType = ReminderType.BILL,
            title = "BESCOM Electricity Bill",
            subtitle = "BESCOM",
            scheduleSummary = "Due tomorrow",
            providerName = "BESCOM",
            amountPaise = 500_000L,
            eventEpochMillis = 1_795_500_000_000L,
        )
}
