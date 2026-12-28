package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.extractors.IndianFinancialSmsExtractor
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
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

private fun istNoon(
    year: Int,
    month: Int,
    day: Int,
    zoneId: ZoneId = ZoneId.of("Asia/Kolkata"),
): Long =
    LocalDate
        .of(year, month, day)
        .atTime(12, 0)
        .atZone(zoneId)
        .toInstant()
        .toEpochMilli()

private fun sampleHdfcAccount(): FinancialAccountRef =
    FinancialAccountRef(
        accountId = "acc_hdfc_4321",
        institution = "HDFC Bank",
        displayName = "HDFC Bank ••4321",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "4321",
        reportedBalancePaise = 5_000_000L,
        availableCreditLimitPaise = null,
        lastSmsTimestampMillis = istNoon(2026, 3, 15),
        lastSmsId = "sms_15",
    )

private fun sampleSbiCard(): FinancialAccountRef =
    FinancialAccountRef(
        accountId = "acc_sbi_9876",
        institution = "SBI Card",
        displayName = "SBI Card ••9876",
        accountKind = AccountKind.CREDIT_CARD,
        last4 = "9876",
        reportedBalancePaise = null,
        availableCreditLimitPaise = 4_500_000L,
        lastSmsTimestampMillis = istNoon(2026, 3, 14),
        lastSmsId = "sms_card",
    )

private fun sampleExpense(
    id: String,
    merchant: String,
    amountPaise: Long,
    day: Int,
    accountId: String,
): FinancialTransaction =
    FinancialTransaction(
        id = id,
        sourceSmsId = "sms_$day",
        accountId = accountId,
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "4321",
        state = FinancialTransactionState.POSTED_EXPENSE,
        merchantRaw = merchant.uppercase(),
        merchantNormalized = merchant.lowercase(),
        merchantDisplayName = merchant,
        amountPaise = amountPaise,
        occurredAtEpochMillis = istNoon(2026, 3, day),
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
    )

private fun sampleMandate(accountId: String): FinancialTransaction =
    FinancialTransaction(
        id = "mandate_netflix_15",
        sourceSmsId = "sms_m15",
        accountId = accountId,
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "4321",
        state = FinancialTransactionState.UPCOMING_MANDATE,
        mandateStatus = MandateLifecycleStatus.OPEN,
        merchantRaw = "NETFLIX",
        merchantNormalized = "netflix",
        merchantDisplayName = "Netflix",
        amountPaise = 64_900L,
        scheduledDebitEpochMillis = istNoon(2026, 3, 15),
        occurredAtEpochMillis = istNoon(2026, 3, 14),
        paymentRail = PaymentRail.UPI_AUTOPAY,
        direction = TransactionDirection.DEBIT,
    )

private fun buildSampleState(
    hideBalances: Boolean = false,
    periodScope: PassbookPeriodScope = PassbookPeriodScope.Month,
): PassbookUiState {
    val hdfcAccount = sampleHdfcAccount()
    val sbiCard = sampleSbiCard()
    val txnDay10 = sampleExpense("txn_swiggy_10", "Swiggy", 125_000L, 10, hdfcAccount.accountId)
    val txnDay15 = sampleExpense("txn_dmart_15", "DMart", 240_000L, 15, hdfcAccount.accountId)
    val mandateDay15 = sampleMandate(hdfcAccount.accountId)
    val cardBillDay15 =
        CardBillDueSummary(
            accountId = sbiCard.accountId,
            reminderId = "rem_sbi_card_15",
            totalDuePaise = 450_000L,
            dueEpochMillis = istNoon(2026, 3, 15),
            providerName = "SBI Card",
            maskedLast4 = "9876",
        )
    val summary =
        MonthlyPassbookSummary(
            monthLabel = "Mar 2026",
            netSpendPaise = 365_000L,
            settledExpenseCount = 2,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = listOf(hdfcAccount, sbiCard),
            openUpcomingMandates = listOf(mandateDay15),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = listOf(txnDay10, txnDay15),
            allTransactions = listOf(txnDay10, txnDay15, mandateDay15),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )
    return PassbookUiState(
        messages = emptyList(),
        summary = summary,
        hideBalances = hideBalances,
        selectedTab = PassbookTab.ACTIVITY,
        periodScope = periodScope,
        referenceTimeMillis = istNoon(2026, 3, 14),
        cardBillDueByAccountId = mapOf(sbiCard.accountId to cardBillDay15),
    )
}

private fun getTextLayoutResult(
    node: SemanticsNodeInteraction,
    label: String,
): TextLayoutResult {
    val layoutResults = mutableListOf<TextLayoutResult>()
    val action = node.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)
    assertTrue("Expected GetTextLayoutResult semantics action for $label", action != null)
    action?.action?.invoke(layoutResults)
    assertTrue("Expected non-empty TextLayoutResult for $label", layoutResults.isNotEmpty())
    return layoutResults.first()
}

private fun assertNoVisualOverflow(
    layout: TextLayoutResult,
    label: String,
) {
    val maxLineRight = (0 until layout.lineCount).maxOfOrNull { layout.getLineRight(it) } ?: 0f
    val ellipsized = (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
    val hasActualClipping =
        layout.didOverflowHeight ||
            ellipsized ||
            maxLineRight > layout.size.width + 1f
    assertFalse(
        "$label must not clip or ellipsize at 200% fontScale / 320dp width " +
            "(lines=${layout.lineCount}, size=${layout.size.width}x${layout.size.height}, " +
            "maxLineRight=$maxLineRight, wOverflow=${layout.didOverflowWidth}, " +
            "hOverflow=${layout.didOverflowHeight}, ellipsized=$ellipsized)",
        hasActualClipping,
    )
}

private fun assertStackedModeToggleReflowAndSelection(composeRule: ComposeContentTestRule) {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val listLabel = app.getString(R.string.passbook_activity_mode_list)
    val calendarLabel = app.getString(R.string.passbook_activity_mode_calendar)
    val toggleBounds =
        composeRule
            .onNodeWithTag(PassbookActivityCalendarTestTags.MODE_TOGGLE)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
    val listNode =
        composeRule
            .onNodeWithTag(PassbookActivityCalendarTestTags.LIST_MODE_BUTTON)
            .assertIsDisplayed()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
    val calendarNode =
        composeRule
            .onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_MODE_BUTTON)
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
    val listBounds = listNode.fetchSemanticsNode().boundsInRoot
    val calendarBounds = calendarNode.fetchSemanticsNode().boundsInRoot
    assertTrue("Expected stacked Calendar segment below List segment", calendarBounds.top >= listBounds.bottom - 1f)
    assertTrue(
        "Expected List segment within toggle bounds",
        listBounds.left >= toggleBounds.left - 1f && listBounds.right <= toggleBounds.right + 1f,
    )
    assertTrue(
        "Expected Calendar segment within toggle bounds",
        calendarBounds.left >= toggleBounds.left - 1f && calendarBounds.right <= toggleBounds.right + 1f,
    )
    assertNoVisualOverflow(
        getTextLayoutResult(composeRule.onNodeWithText(listLabel, useUnmergedTree = true), "List mode label"),
        "List mode label",
    )
    assertNoVisualOverflow(
        getTextLayoutResult(composeRule.onNodeWithText(calendarLabel, useUnmergedTree = true), "Calendar mode label"),
        "Calendar mode label",
    )
    calendarNode.performClick()
    calendarNode.assertIsSelected()
    listNode.assertIsNotSelected()
    listNode.performClick()
    listNode.assertIsSelected()
    calendarNode.assertIsNotSelected()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookActivityCalendarComposeTest {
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

    private val indiaZone = ZoneId.of("Asia/Kolkata")

    private fun assertModeToggleDefaultState() {
        composeRule
            .onNodeWithTag(PassbookActivityCalendarTestTags.LIST_MODE_BUTTON)
            .assertIsDisplayed()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_MODE_BUTTON)
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun activityHeaderExposesModeToggleAndDaySelectionFiltersTransactionsAndShowsBills() {
        assertEquals(4, PassbookTab.entries.size)
        var openedReminderId: String? = null
        var selectedTxnId: String? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = buildSampleState(),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { selectedTxnId = it },
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onOpenBillReminder = { openedReminderId = it },
                )
            }
        }

        assertModeToggleDefaultState()

        composeRule.onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_MODE_BUTTON).assertIsSelected()
        composeRule.onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_CARD).assertIsDisplayed()

        val day15Tag = PassbookActivityCalendarTestTags.dayCellTag(LocalDate.of(2026, 3, 15))
        composeRule
            .onNodeWithTag(day15Tag)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag(day15Tag).assertIsSelected()

        composeRule
            .onNodeWithTag(
                "passbook_lazy_list",
            ).performScrollToNode(hasTestTag(PassbookActivityCalendarTestTags.CALENDAR_SELECTED_DAY_STRIP))
        composeRule.onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_SELECTED_DAY_STRIP).assertIsDisplayed()
        composeRule.onNodeWithText("Netflix").assertIsDisplayed()
        composeRule.onNodeWithText("SBI Card").assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookActivityCalendarTestTags.billRowTag("card_bill:acc_sbi_9876:rem_sbi_card_15")).performClick()
        assertEquals("rem_sbi_card_15", openedReminderId)
        composeRule.onNodeWithTag(PassbookActivityCalendarTestTags.billRowTag("mandate:mandate_netflix_15")).performClick()
        assertEquals("mandate_netflix_15", selectedTxnId)

        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("txn_dmart_15")
        composeRule.onNodeWithText("DMart").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Swiggy").fetchSemanticsNodes().isEmpty())

        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag(day15Tag))
        composeRule.onNodeWithTag(day15Tag).performClick()
        composeRule.onNodeWithTag(day15Tag).assertIsNotSelected()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("txn_swiggy_10")
        composeRule.onNodeWithText("Swiggy").assertIsDisplayed()
    }

    @Test
    fun hideBalancesMasksCalendarDailyTotalsAndBillAmountsForVisualAndTalkBack() {
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = buildSampleState(hideBalances = true),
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

        composeRule.onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        val day15Tag = PassbookActivityCalendarTestTags.dayCellTag(LocalDate.of(2026, 3, 15))
        composeRule.onNodeWithTag(day15Tag).performClick()

        val day15Node = composeRule.onNodeWithTag(day15Tag).fetchSemanticsNode()
        val day15Cd = day15Node.config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue(day15Cd.contains("Amount hidden"))
        assertFalse(day15Cd.contains("2,400"))
        assertFalse(day15Cd.contains("2.4k"))

        // Bill strip also masks due amounts without leaking raw values.
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookActivityCalendarTestTags.CALENDAR_SELECTED_DAY_STRIP))
        assertTrue(composeRule.onAllNodesWithText("₹649", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("₹4,500", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun multiMonthScopeSupportsMonthNavigationAndQuickReturnToMonthScope() {
        composeRule.setContent {
            var scope by remember { mutableStateOf<PassbookPeriodScope>(PassbookPeriodScope.Quarter(2026, 1)) }
            MySmsTheme {
                PassbookScreen(
                    state = buildSampleState(periodScope = scope),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onSelectPeriodScope = { scope = it },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule
            .onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_PREV_MONTH_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_MONTH_LABEL)
            .assertIsDisplayed()
            .assertTextEquals("Feb 2026")

        composeRule
            .onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_RETURN_MONTH_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_MONTH_LABEL)
            .assertIsDisplayed()
            .assertTextEquals("Mar 2026")
    }

    @Test
    @Config(qualifiers = "fr-rFR-w390dp-h1180dp-xxhdpi")
    fun calendarWeekdayHeadersLocalizeUsingComposeLocalLocale() {
        val baseIndex =
            PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
                settledTransactions = emptyList(),
                openUpcomingMandates = emptyList(),
                recurringBills = emptyList(),
                cardBillDueByAccountId = emptyMap(),
                zoneId = indiaZone,
            )
        val calendarMonth =
            PassbookActivityCalendarCalculator.projectCalendarMonth(
                baseIndex = baseIndex,
                periodScope = PassbookPeriodScope.Month,
                selectedYearMonth = YearMonth.of(2026, 3),
                referenceTimeMillis = istNoon(2026, 3, 14),
                zoneId = indiaZone,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookActivityCalendarCard(
                    calendarMonth = calendarMonth,
                    hideBalances = false,
                    onSelectDate = {},
                    onNavigateMonth = {},
                    onReturnToMonthScope = {},
                )
            }
        }

        DayOfWeek.entries.forEach { dayOfWeek ->
            val frenchLabel = dayOfWeek.getDisplayName(TextStyle.SHORT_STANDALONE, Locale.FRANCE)
            composeRule.onNodeWithText(frenchLabel).assertIsDisplayed()
        }
        assertTrue(composeRule.onAllNodesWithText("Sun").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Wed").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun calendarBillStripRowGuardsBlankUnknownNonNumericAndFourDigitAccountSuffixes() {
        val dueDate = LocalDate.of(2026, 3, 15)
        val bills =
            listOf(
                PassbookCalendarBillItem(
                    id = "bill_digits",
                    source = PassbookCalendarBillSource.UPCOMING_MANDATE,
                    dueDate = dueDate,
                    title = "Netflix",
                    amountPaise = 64_900L,
                    accountLast4 = "4321",
                ),
                PassbookCalendarBillItem(
                    id = "bill_blank",
                    source = PassbookCalendarBillSource.RECURRING_COMMITMENT,
                    dueDate = dueDate,
                    title = "Spotify",
                    amountPaise = 11_900L,
                    accountLast4 = "   ",
                ),
                PassbookCalendarBillItem(
                    id = "bill_unknown",
                    source = PassbookCalendarBillSource.RECURRING_COMMITMENT,
                    dueDate = dueDate,
                    title = "Broadband",
                    amountPaise = 99_900L,
                    accountLast4 = IndianFinancialSmsExtractor.UNKNOWN_LAST4,
                ),
                PassbookCalendarBillItem(
                    id = "bill_label",
                    source = PassbookCalendarBillSource.CARD_BILL_DUE,
                    dueDate = dueDate,
                    title = "Paytm Postpaid",
                    amountPaise = 150_000L,
                    accountLast4 = "UPI Wallet",
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookCalendarSelectedDayBillsStrip(
                    selectedDate = dueDate,
                    bills = bills,
                    hideBalances = false,
                    onClearDate = {},
                    onBillClick = {},
                )
            }
        }

        composeRule.onNodeWithText("••4321").assertIsDisplayed()
        composeRule.onNodeWithText("UPI Wallet").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("••").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("••0000").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("0000").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("••UPI Wallet").fetchSemanticsNodes().isEmpty())
    }

    private fun assertNarrowWeekdayHeadersAt200Percent() {
        val locale = Locale.getDefault()
        DayOfWeek.entries.forEach { dayOfWeek ->
            val headerNode =
                composeRule.onNodeWithTag(
                    PassbookActivityCalendarTestTags.weekdayHeaderTag(dayOfWeek),
                    useUnmergedTree = true,
                )
            headerNode.assertIsDisplayed()
            val semanticsNode = headerNode.fetchSemanticsNode()
            val visualText = semanticsNode.config[SemanticsProperties.Text].joinToString("")
            val contentDesc = semanticsNode.config[SemanticsProperties.ContentDescription].joinToString(" ")
            assertEquals(dayOfWeek.getDisplayName(TextStyle.NARROW_STANDALONE, locale), visualText)
            assertEquals(dayOfWeek.getDisplayName(TextStyle.FULL_STANDALONE, locale), contentDesc)
            val headerLayout = getTextLayoutResult(headerNode, "weekday header $dayOfWeek")
            assertEquals(11.sp, headerLayout.layoutInput.style.fontSize)
            assertNoVisualOverflow(headerLayout, "weekday header $dayOfWeek")
        }
    }

    private fun assertCompactDayCellTypographyAt200Percent(dueDate: LocalDate) {
        val day15Tag = PassbookActivityCalendarTestTags.dayCellTag(dueDate)
        composeRule.onNodeWithTag(day15Tag).assertIsDisplayed().assertHeightIsAtLeast(52.dp)

        val dayNumberNode = composeRule.onNodeWithText("15", useUnmergedTree = true)
        dayNumberNode.assertIsDisplayed()
        val dayNumberLayout = getTextLayoutResult(dayNumberNode, "day 15 number")
        assertEquals(12.sp, dayNumberLayout.layoutInput.style.fontSize)
        assertEquals("tnum", dayNumberLayout.layoutInput.style.fontFeatureSettings)
        assertFalse("Expected day number softWrap = false", dayNumberLayout.layoutInput.softWrap)
        assertEquals(TextOverflow.Ellipsis, dayNumberLayout.layoutInput.overflow)
        assertNoVisualOverflow(dayNumberLayout, "day 15 number")

        val shortSpendNode = composeRule.onNodeWithText("₹9", useUnmergedTree = true)
        shortSpendNode.assertIsDisplayed()
        val shortSpendLayout = getTextLayoutResult(shortSpendNode, "day 10 compact spend")
        assertEquals(11.sp, shortSpendLayout.layoutInput.style.fontSize)
        assertEquals("tnum", shortSpendLayout.layoutInput.style.fontFeatureSettings)
        assertFalse("Expected compact spend softWrap = false", shortSpendLayout.layoutInput.softWrap)
        assertEquals(TextOverflow.Ellipsis, shortSpendLayout.layoutInput.overflow)
        assertNoVisualOverflow(shortSpendLayout, "day 10 compact spend")

        val longSpendNode = composeRule.onNodeWithText("₹2.4k", useUnmergedTree = true)
        longSpendNode.assertIsDisplayed()
        val longSpendLayout = getTextLayoutResult(longSpendNode, "day 15 compact spend")
        assertEquals(11.sp, longSpendLayout.layoutInput.style.fontSize)
        assertEquals("tnum", longSpendLayout.layoutInput.style.fontFeatureSettings)
        assertFalse("Expected compact spend softWrap = false", longSpendLayout.layoutInput.softWrap)
        assertEquals(TextOverflow.Ellipsis, longSpendLayout.layoutInput.overflow)
        val longSpendMaxRight = (0 until longSpendLayout.lineCount).maxOfOrNull { longSpendLayout.getLineRight(it) } ?: 0f
        assertTrue(
            "Expected long compact spend to stay within cell width via ellipsis",
            longSpendMaxRight <= longSpendLayout.size.width + 1f,
        )
        val day15Cd =
            composeRule
                .onNodeWithTag(day15Tag)
                .fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription]
                .joinToString(" ")
        assertTrue("Expected full spend amount in day 15 contentDescription, got '$day15Cd'", day15Cd.contains("2,400"))
    }

    private fun assertBillStripTypographyAt200Percent() {
        val accountSuffixNode = composeRule.onNodeWithText("••4321", useUnmergedTree = true)
        accountSuffixNode.assertIsDisplayed()
        val accountSuffixLayout = getTextLayoutResult(accountSuffixNode, "bill account suffix")
        assertEquals(11.sp, accountSuffixLayout.layoutInput.style.fontSize)
        assertEquals("tnum", accountSuffixLayout.layoutInput.style.fontFeatureSettings)
        assertNoVisualOverflow(accountSuffixLayout, "bill account suffix")

        val billAmountNode = composeRule.onNodeWithText("₹649", useUnmergedTree = true)
        billAmountNode.assertIsDisplayed()
        val billAmountLayout = getTextLayoutResult(billAmountNode, "bill amount")
        assertEquals(14.sp, billAmountLayout.layoutInput.style.fontSize)
        assertEquals("tnum", billAmountLayout.layoutInput.style.fontFeatureSettings)
        assertNoVisualOverflow(billAmountLayout, "bill amount")
    }

    private fun buildSampleCalendarMonthForReflow(): PassbookActivityCalendarMonth {
        val hdfcAccount = sampleHdfcAccount()
        val txnDay10 = sampleExpense("txn_chai_10", "Chai Point", 900L, 10, hdfcAccount.accountId)
        val txnDay15 = sampleExpense("txn_dmart_15", "DMart", 240_000L, 15, hdfcAccount.accountId)
        val mandateDay15 = sampleMandate(hdfcAccount.accountId)
        val baseIndex =
            PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
                settledTransactions = listOf(txnDay10, txnDay15),
                openUpcomingMandates = listOf(mandateDay15),
                recurringBills = emptyList(),
                cardBillDueByAccountId = emptyMap(),
                zoneId = indiaZone,
            )
        return PassbookActivityCalendarCalculator.projectCalendarMonth(
            baseIndex = baseIndex,
            periodScope = PassbookPeriodScope.Month,
            selectedYearMonth = YearMonth.of(2026, 3),
            referenceTimeMillis = istNoon(2026, 3, 14),
            zoneId = indiaZone,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi")
    fun calendarAndBillStrip_at320dpAnd200PercentFontScale_useNarrowHeadersAndCompactTabularTypographyWithoutOverflow() {
        val calendarMonth = buildSampleCalendarMonthForReflow()
        val dueDate = LocalDate.of(2026, 3, 15)
        val bill =
            PassbookCalendarBillItem(
                id = "bill_netflix_15",
                source = PassbookCalendarBillSource.UPCOMING_MANDATE,
                dueDate = dueDate,
                title = "Netflix",
                amountPaise = 64_900L,
                accountLast4 = "4321",
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Column {
                        PassbookActivityCalendarCard(
                            calendarMonth = calendarMonth,
                            hideBalances = false,
                            onSelectDate = {},
                            onNavigateMonth = {},
                            onReturnToMonthScope = {},
                        )
                        PassbookCalendarSelectedDayBillsStrip(
                            selectedDate = dueDate,
                            bills = listOf(bill),
                            hideBalances = false,
                            onClearDate = {},
                            onBillClick = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertNarrowWeekdayHeadersAt200Percent()
        assertCompactDayCellTypographyAt200Percent(dueDate)
        assertBillStripTypographyAt200Percent()
    }

    private fun buildEmptyCalendarMonth(): PassbookActivityCalendarMonth {
        val baseIndex =
            PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
                settledTransactions = emptyList(),
                openUpcomingMandates = emptyList(),
                recurringBills = emptyList(),
                cardBillDueByAccountId = emptyMap(),
                zoneId = indiaZone,
            )
        return PassbookActivityCalendarCalculator.projectCalendarMonth(
            baseIndex = baseIndex,
            periodScope = PassbookPeriodScope.Month,
            selectedYearMonth = YearMonth.of(2026, 3),
            referenceTimeMillis = istNoon(2026, 3, 14),
            zoneId = indiaZone,
        )
    }

    @Test
    fun calendarLegendRow_hidesDecorativeBadgeAndMergesLegendItems() {
        val calendarMonth = buildEmptyCalendarMonth()

        composeRule.setContent {
            MySmsTheme {
                PassbookActivityCalendarCard(
                    calendarMonth = calendarMonth,
                    hideBalances = false,
                    onSelectDate = {},
                    onNavigateMonth = {},
                    onReturnToMonthScope = {},
                )
            }
        }
        composeRule.waitForIdle()

        val app = ApplicationProvider.getApplicationContext<Application>()
        val creditLabel = app.getString(R.string.passbook_calendar_legend_credit)
        val billDueLabel = app.getString(R.string.passbook_calendar_legend_bill_due)

        assertTrue(
            "Expected decorative '!' badge to be excluded from accessibility semantics",
            composeRule.onAllNodesWithText("!").fetchSemanticsNodes().isEmpty(),
        )
        val hiddenBadgeNodes =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertTrue(
            "Expected decorative '!' badge container to expose HideFromAccessibility",
            hiddenBadgeNodes.isNotEmpty(),
        )

        listOf(creditLabel, billDueLabel).forEach { label ->
            val legendNode = composeRule.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode()
            assertTrue(
                "Expected legend item '$label' to be a merged semantic group",
                legendNode.config.isMergingSemanticsOfDescendants,
            )
            assertFalse(
                "Expected legend item '$label' not to inherit HideFromAccessibility",
                SemanticsProperties.HideFromAccessibility in legendNode.config,
            )
            val mergedTexts =
                legendNode.config
                    .getOrNull(SemanticsProperties.Text)
                    .orEmpty()
                    .map { it.text }
            assertEquals(listOf(label), mergedTexts)
        }
    }

    @Test
    fun quietCalendarDay_withoutOtherFilters_showsDateCopyAndShowAllDaysOnly() {
        val quietDate = LocalDate.of(2026, 3, 20)
        val expectedCopy =
            ApplicationProvider
                .getApplicationContext<Application>()
                .getString(R.string.passbook_empty_calendar_day, PassbookDateFormatters.formatLocalDate(quietDate))

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = buildSampleState(),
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

        composeRule.onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookActivityCalendarTestTags.dayCellTag(quietDate)).performClick()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("settled_activity_empty")

        composeRule.onNodeWithTag("settled_activity_empty_card").assertIsDisplayed()
        composeRule.onNodeWithText(expectedCopy).assertIsDisplayed()
        composeRule
            .onNodeWithTag("passbook_empty_show_all_days_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextEquals("Show all days")
        composeRule.onNodeWithTag("passbook_clear_filters_button").assertDoesNotExist()

        composeRule.onNodeWithTag("passbook_empty_show_all_days_button").performClick()
        composeRule.onNodeWithTag("settled_activity_empty_card").assertDoesNotExist()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("txn_swiggy_10")
        composeRule.onNodeWithText("Swiggy").assertIsDisplayed()
    }

    @Test
    fun filteredQuietCalendarDay_showAllDaysPreservesFiltersAndClearFiltersResetsAll() {
        val selectedDate = LocalDate.of(2026, 3, 15)
        val expectedCopy =
            ApplicationProvider
                .getApplicationContext<Application>()
                .getString(R.string.passbook_empty_calendar_day_filters, PassbookDateFormatters.formatLocalDate(selectedDate))
        var clearAllCount = 0
        var activeSearchQuery = "Swiggy"

        composeRule.setContent {
            var searchQuery by remember { mutableStateOf("Swiggy") }
            activeSearchQuery = searchQuery
            MySmsTheme {
                PassbookScreen(
                    state = buildSampleState().copy(searchQuery = searchQuery),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onSearchQueryChange = { searchQuery = it },
                    onClearAllFilters = {
                        clearAllCount += 1
                        searchQuery = ""
                    },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule
            .onNodeWithTag(
                "passbook_lazy_list",
            ).performScrollToNode(hasTestTag(PassbookActivityCalendarTestTags.dayCellTag(selectedDate)))
        composeRule.onNodeWithTag(PassbookActivityCalendarTestTags.dayCellTag(selectedDate)).performClick()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("settled_activity_empty")

        composeRule.onNodeWithText(expectedCopy).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_empty_show_all_days_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("passbook_clear_filters_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag("passbook_empty_show_all_days_button").performClick()
        assertEquals(0, clearAllCount)
        assertEquals("Swiggy", activeSearchQuery)
        composeRule.onNodeWithTag("settled_activity_empty_card").assertDoesNotExist()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("txn_swiggy_10")
        assertTrue(composeRule.onAllNodesWithText("Swiggy").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("DMart").fetchSemanticsNodes().isEmpty())

        composeRule
            .onNodeWithTag(
                "passbook_lazy_list",
            ).performScrollToNode(hasTestTag(PassbookActivityCalendarTestTags.dayCellTag(selectedDate)))
        composeRule.onNodeWithTag(PassbookActivityCalendarTestTags.dayCellTag(selectedDate)).performClick()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("settled_activity_empty")
        composeRule.onNodeWithTag("passbook_clear_filters_button").performClick()
        composeRule.waitForIdle()

        assertEquals(1, clearAllCount)
        assertEquals("", activeSearchQuery)
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("txn_dmart_15")
        composeRule.onNodeWithText("DMart").assertIsDisplayed()
    }

    @Test
    fun nonCalendarFilteredEmptyState_remainsUnchanged() {
        val expectedCopy =
            ApplicationProvider
                .getApplicationContext<Application>()
                .getString(R.string.passbook_empty_filters)
        var clearAllCount = 0

        composeRule.setContent {
            var searchQuery by remember { mutableStateOf("NoSuchMerchant") }
            MySmsTheme {
                PassbookScreen(
                    state = buildSampleState().copy(searchQuery = searchQuery),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onSearchQueryChange = { searchQuery = it },
                    onClearAllFilters = {
                        clearAllCount += 1
                        searchQuery = ""
                    },
                )
            }
        }

        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("settled_activity_empty")
        composeRule.onNodeWithTag("settled_activity_empty_card").assertIsDisplayed()
        composeRule.onNodeWithText(expectedCopy).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_empty_show_all_days_button").assertDoesNotExist()
        composeRule.onNodeWithTag("passbook_clear_filters_button").assertIsDisplayed().performClick()

        assertEquals(1, clearAllCount)
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("txn_swiggy_10")
        composeRule.onNodeWithText("Swiggy").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi")
    fun activityViewModeToggle_at320dpAnd200PercentFontScale_stacksVerticallyWithoutOverflowAndSwitchesModes() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            var mode by remember { mutableStateOf(PassbookActivityViewMode.LIST) }
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    PassbookActivityViewModeToggle(
                        selectedMode = mode,
                        onSelectMode = { mode = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertStackedModeToggleReflowAndSelection(composeRule)
    }
}
