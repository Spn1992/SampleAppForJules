package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN887PassbookAccessibilitySemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Suppress("LongMethod")
    fun sortChipAndImportCsv_preserveLabelInNameAndDisclosureState() {
        var sortOrder by mutableStateOf(PassbookActivitySortOrder.NEWEST_FIRST)

        composeRule.setContent {
            MySmsTheme {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    settledActivityItems(
                        combined = emptyList(),
                        selectedAccount = null,
                        hideBalances = false,
                        topPadding = 0.dp,
                        activitySortOrder = sortOrder,
                        onSelectActivitySortOrder = { sortOrder = it },
                        onClearAccountFilter = {},
                        onImportCsvClick = {},
                        onRowClick = {},
                    )
                }
            }
        }

        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()

        val moreBtn = composeRule.onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON)
        moreBtn.assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()

        val importBtn = composeRule.onNodeWithTag("passbook_import_csv_btn")
        importBtn.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val importCd = contentDescriptionOf(importBtn.fetchSemanticsNode())
        assertTrue("Expected Import CSV CD '$importCd' to start with 'Import CSV'", importCd.startsWith("Import CSV"))
        importBtn.performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val sortChip = composeRule.onNodeWithTag("passbook_activity_sort_chip")
        sortChip.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val initialSortNode = sortChip.fetchSemanticsNode()
        val initialSortCd = contentDescriptionOf(initialSortNode)
        assertTrue(
            "Expected sort chip CD '$initialSortCd' to start with 'Sort: Newest first'",
            initialSortCd.startsWith("Sort: Newest first"),
        )
        assertEquals("Collapsed", initialSortNode.config.getOrNull(SemanticsProperties.StateDescription))

        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET)
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()

        sortChip.performClick()
        composeRule.waitForIdle()

        val expandedSortNode = sortChip.fetchSemanticsNode()
        assertEquals("Expanded", expandedSortNode.config.getOrNull(SemanticsProperties.StateDescription))

        composeRule.onNodeWithTag("passbook_sort_option_MERCHANT_A_TO_Z").performClick()
        composeRule.waitForIdle()

        val updatedSortNode = sortChip.fetchSemanticsNode()
        assertEquals("Collapsed", updatedSortNode.config.getOrNull(SemanticsProperties.StateDescription))
        val updatedSortCd = contentDescriptionOf(updatedSortNode)
        assertTrue(
            "Expected updated sort chip CD '$updatedSortCd' to start with 'Sort: Merchant: A to Z'",
            updatedSortCd.startsWith("Sort: Merchant: A to Z"),
        )
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET)
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun addRecurringAndManageIncome_preserveLabelInNameAndMerchantContext() {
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
                    onAddManualRecurring = {},
                    manualIncomeTemplates = listOf(incomeTemplate),
                    onManageManualTemplate = {},
                )
            }
        }

        val addButton = composeRule.onNodeWithTag(PassbookManualRecurringTestTags.ADD_BUTTON)
        addButton.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val addCd = contentDescriptionOf(addButton.fetchSemanticsNode())
        assertTrue("Expected Add recurring CD '$addCd' to start with 'Add recurring'", addCd.startsWith("Add recurring"))

        val manageButton = composeRule.onNodeWithTag(PassbookManualRecurringTestTags.incomeManageButton("mrt_salary"))
        manageButton.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val manageCd = contentDescriptionOf(manageButton.fetchSemanticsNode())
        assertTrue("Expected Manage CD '$manageCd' to start with 'Manage'", manageCd.startsWith("Manage"))
        assertTrue("Expected Manage CD '$manageCd' to include merchant name", manageCd.contains("Freelance Retainer"))

        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun cashflowForecastOverdueRow_clearsChildTextSemanticsAndSuppressesBulletsWhenMasked() {
        var hideBalances by mutableStateOf(false)
        val forecast = sampleOverdueForecast()

        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(
                    trend = PassbookCashflowTrendSummary(),
                    forecast = forecast,
                    hideBalances = hideBalances,
                    initialMode = PassbookCashflowDisplayMode.FORECAST,
                )
            }
        }

        val unmaskedNode =
            composeRule
                .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_OVERDUE_ROW)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val unmaskedCd = contentDescriptionOf(unmaskedNode)
        assertTrue("Expected empty Text semantics on overdue row", textOf(unmaskedNode).isEmpty())
        assertTrue("Expected overdue label in CD '$unmaskedCd'", unmaskedCd.contains("Overdue"))
        assertTrue("Expected overdue bill count in CD '$unmaskedCd'", unmaskedCd.contains("2 overdue bills"))
        assertTrue("Expected unmasked overdue amount in CD '$unmaskedCd'", unmaskedCd.contains("3,500"))
        assertTrue("Expected unmasked ending balance in CD '$unmaskedCd'", unmaskedCd.contains("1,500"))

        hideBalances = true
        composeRule.waitForIdle()

        val maskedNode =
            composeRule
                .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_OVERDUE_ROW)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val maskedCd = contentDescriptionOf(maskedNode)
        val maskedText = textOf(maskedNode)
        assertTrue("Expected empty Text semantics on masked overdue row, got '$maskedText'", maskedText.isEmpty())
        assertTrue("Expected overdue label in masked CD '$maskedCd'", maskedCd.contains("Overdue"))
        assertTrue("Expected overdue bill count in masked CD '$maskedCd'", maskedCd.contains("2 overdue bills"))
        assertTrue("Expected Amount hidden in masked CD '$maskedCd'", maskedCd.contains("Amount hidden"))
        assertFalse("Expected zero bullet glyphs in masked CD '$maskedCd'", maskedCd.contains('•'))
        assertFalse("Expected zero bullet glyphs in masked Text '$maskedText'", maskedText.contains('•'))
    }

    @Test
    fun dueRecurringOccurrenceRow_exposesSingleSummaryNodeAndContextualButtons() {
        val due = sampleDueOccurrence()

        composeRule.setContent {
            MySmsTheme {
                PassbookDueRecurringPromptCard(
                    dueOccurrences = listOf(due),
                    hideBalances = true,
                    onConfirm = {},
                    onEditAndLog = {},
                    onSkip = {},
                )
            }
        }

        val cardNode =
            composeRule
                .onNodeWithTag(PassbookManualRecurringTestTags.DUE_PROMPT_CARD)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        cardNode.assertSubtreeVoiceLabelAndToggleSemantics()

        val summaryNodes =
            collectDescendants(cardNode).filter { node ->
                val cd = contentDescriptionOf(node)
                cd.contains("House Rent") && cd.contains("due")
            }
        assertEquals("Expected exactly one summary semantics node per due occurrence", 1, summaryNodes.size)
        val summaryNode = summaryNodes.single()
        assertTrue("Expected summary node to clear child Text semantics", textOf(summaryNode).isEmpty())
        assertTrue("Expected summary node to have no child semantics nodes", summaryNode.children.isEmpty())
        assertTrue(
            "Expected masked summary CD to mention Amount hidden",
            contentDescriptionOf(summaryNode).contains("Amount hidden"),
        )
        assertFalse(
            "Expected zero bullet glyphs in summary CD",
            contentDescriptionOf(summaryNode).contains('•'),
        )

        assertContextualButton(
            testTag = PassbookManualRecurringTestTags.dueConfirmButton(due.occurrenceKey),
            expectedPrefix = "Confirm",
            expectedMerchant = "House Rent",
        )
        assertContextualButton(
            testTag = PassbookManualRecurringTestTags.dueEditButton(due.occurrenceKey),
            expectedPrefix = "Edit & log",
            expectedMerchant = "House Rent",
        )
        assertContextualButton(
            testTag = PassbookManualRecurringTestTags.dueSkipButton(due.occurrenceKey),
            expectedPrefix = "Skip",
            expectedMerchant = "House Rent",
        )
    }

    private fun sampleOverdueForecast(): PassbookForwardCashflowSummary {
        val decPoint =
            PassbookForecastMonthPoint(
                yearMonth = YearMonth.of(2026, 12),
                monthLabel = "Dec 2026",
                projectedBillsPaise = 200_000L,
                projectedIncomePaise = 0L,
                netCashflowPaise = -200_000L,
                endingLiquidBalancePaise = -50_000L,
                billCount = 1,
            )
        val horizon30 =
            PassbookHorizonForecast(
                horizon = PassbookForecastHorizon.DAYS_30,
                includeRecurringIncome = false,
                startingLiquidBalancePaise = 500_000L,
                totalProjectedBillsPaise = 550_000L,
                totalProjectedIncomePaise = 0L,
                netCashflowPaise = -550_000L,
                endingLiquidBalancePaise = -50_000L,
                billCount = 3,
                overdueBillsPaise = 350_000L,
                overdueBillCount = 2,
                monthlyPoints = listOf(decPoint),
            )
        return PassbookForwardCashflowSummary(
            startingLiquidBalancePaise = 500_000L,
            billsOnlyByHorizon = mapOf(PassbookForecastHorizon.DAYS_30 to horizon30),
            withIncomeByHorizon = mapOf(PassbookForecastHorizon.DAYS_30 to horizon30),
        )
    }

    private fun sampleDueOccurrence(): DueManualRecurringOccurrence =
        DueManualRecurringOccurrence(
            template =
                ManualRecurringTemplate(
                    id = "mrt_rent",
                    merchantName = "House Rent",
                    amountPaise = 1_500_000L,
                    cadence = PassbookRecurringCadence.MONTHLY,
                    startDate = LocalDate.of(2026, 3, 1),
                ),
            dueDate = LocalDate.of(2026, 3, 1),
        )

    @Test
    fun recurringManualIncomeSection_reflowsWithoutClippingAt320dpAnd2xFontScale() {
        val incomeTemplate =
            ManualRecurringTemplate(
                id = "mrt_retainer",
                direction = TransactionDirection.CREDIT,
                merchantName = "Quarterly Consulting Retainer",
                amountPaise = 12_500_000L,
                cadence = PassbookRecurringCadence.MONTHLY,
                startDate = LocalDate.of(2026, 3, 1),
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        RecurringManualIncomeSection(
                            incomeTemplates = listOf(incomeTemplate),
                            hideBalances = false,
                            onManageTemplate = {},
                        )
                    }
                }
            }
        }

        val sectionBounds =
            composeRule
                .onNodeWithTag(PassbookManualRecurringTestTags.INCOME_SECTION)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot

        val merchantNode = composeRule.onNodeWithText("Quarterly Consulting Retainer").assertIsDisplayed().fetchSemanticsNode()
        val detailNode = composeRule.onNodeWithText("Monthly · Active").assertIsDisplayed().fetchSemanticsNode()
        val amountNode = composeRule.onNodeWithText("₹1,25,000").assertIsDisplayed().fetchSemanticsNode()
        val manageButton = composeRule.onNodeWithTag(PassbookManualRecurringTestTags.incomeManageButton("mrt_retainer"))
        manageButton.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val manageNode = manageButton.fetchSemanticsNode()

        listOf(merchantNode, detailNode, amountNode, manageNode).forEach { node ->
            val bounds = node.boundsInRoot
            assertTrue("Expected node left ${bounds.left} >= section left ${sectionBounds.left}", bounds.left >= sectionBounds.left - 1f)
            assertTrue(
                "Expected node right ${bounds.right} <= section right ${sectionBounds.right}",
                bounds.right <= sectionBounds.right + 1f,
            )
            assertTrue("Expected positive rendered width for node", bounds.width > 0f)
            assertTrue("Expected positive rendered height for node", bounds.height > 0f)
        }

        val manageCd = contentDescriptionOf(manageNode)
        assertTrue("Expected Manage CD '$manageCd' to start with 'Manage'", manageCd.startsWith("Manage"))
        assertTrue("Expected Manage CD '$manageCd' to contain merchant name", manageCd.contains("Quarterly Consulting Retainer"))
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    private fun assertContextualButton(
        testTag: String,
        expectedPrefix: String,
        expectedMerchant: String,
    ) {
        val button = composeRule.onNodeWithTag(testTag)
        button.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val cd = contentDescriptionOf(button.fetchSemanticsNode())
        assertTrue("Expected '$testTag' CD '$cd' to start with '$expectedPrefix'", cd.startsWith(expectedPrefix))
        assertTrue("Expected '$testTag' CD '$cd' to include '$expectedMerchant'", cd.contains(expectedMerchant))
    }

    private fun contentDescriptionOf(node: SemanticsNode): String =
        node.config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.joinToString(" ")
            .orEmpty()

    private fun textOf(node: SemanticsNode): String =
        node.config
            .getOrNull(SemanticsProperties.Text)
            ?.joinToString(" ") { it.text }
            .orEmpty()

    private fun collectDescendants(root: SemanticsNode): List<SemanticsNode> {
        val result = mutableListOf<SemanticsNode>()

        fun walk(node: SemanticsNode) {
            result += node
            node.children.forEach(::walk)
        }
        walk(root)
        return result
    }
}
