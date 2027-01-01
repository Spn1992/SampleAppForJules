package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookTagFilterAndAnalyticsTest {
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

    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val engine = PassbookLedgerEngine()
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
    }

    @Suppress("LongParameterList")
    private fun debitSms(
        smsId: String,
        amount: String,
        date: String,
        merchant: String,
        ref: String,
        balance: String,
        epochMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = smsId,
            senderAddress = "VM-HDFCBK",
            body =
                "HDFC Bank: $amount debited from A/c XX4321 on $date to $merchant " +
                    "(UPI Ref No 432100$ref). Avl Bal: Rs $balance.",
            timestampEpochMillis = epochMillis,
        )

    private fun createSeededViewModel(): SeededTagFixture {
        val nov18 = 1_794_998_400_000L // 2026-11-18T10:40:00Z
        val messages =
            listOf(
                debitSms("SMS-FLIGHT", "Rs 5,000.00", "05-Nov-26", "IndiGo", "300001", "50,000.00", 1_793_875_200_000L),
                debitSms("SMS-HOTEL", "Rs 4,000.00", "06-Nov-26", "Beach Resort", "300002", "46,000.00", 1_793_961_600_000L),
                debitSms("SMS-DINNER", "Rs 2,000.00", "07-Nov-26", "Goa Shack", "300003", "44,000.00", 1_794_048_000_000L),
                debitSms("SMS-EXCLUDED", "Rs 3,000.00", "08-Nov-26", "Deposit Hold", "300004", "41,000.00", 1_794_134_400_000L),
                debitSms("SMS-CAB", "Rs 1,000.00", "09-Nov-26", "Uber", "300005", "40,000.00", 1_794_220_800_000L),
            )
        val localStore = InMemoryPassbookLocalMetadataStore()
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                localMetadataStore = localStore,
                ioDispatcher = Dispatchers.Unconfined,
                defaultDispatcher = Dispatchers.Unconfined,
            ).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(
                messages = messages,
                referenceTimeMillis = nov18,
                monthLabelOverride = "Nov 2026",
            )
        }
        val idBySmsId =
            vm.uiState.value.summary.settledActivity
                .associate { it.sourceSmsId to it.id }
        return seedAnnotations(vm = vm, idBySmsId = idBySmsId)
    }

    private fun seedAnnotations(
        vm: PassbookViewModel,
        idBySmsId: Map<String, String>,
    ): SeededTagFixture {
        val flightId = idBySmsId.getValue("SMS-FLIGHT")
        val hotelId = idBySmsId.getValue("SMS-HOTEL")
        val dinnerId = idBySmsId.getValue("SMS-DINNER")
        val excludedId = idBySmsId.getValue("SMS-EXCLUDED")
        val cabId = idBySmsId.getValue("SMS-CAB")

        vm.setTransactionAnnotation(flightId, "BLR to GOI ticket", listOf("GoaTrip", "Reimbursement"))
        vm.setTransactionAnnotation(hotelId, "Split 50/50 with friend", listOf("goatrip"), personalSharePaise = 200_000L)
        vm.setTransactionAnnotation(dinnerId, "Team dinner", listOf("Goa"))
        vm.setTransactionAnnotation(excludedId, "Refundable security deposit", listOf("GoaTrip"), excludedFromSpend = true)
        vm.setTransactionAnnotation(cabId, "Airport drop", listOf("Reimbursement"))
        return SeededTagFixture(
            vm = vm,
            flightId = flightId,
            hotelId = hotelId,
            dinnerId = dinnerId,
            excludedId = excludedId,
            cabId = cabId,
        )
    }

    private data class SeededTagFixture(
        val vm: PassbookViewModel,
        val flightId: String,
        val hotelId: String,
        val dinnerId: String,
        val excludedId: String,
        val cabId: String,
    )

    @Test
    fun viewModel_exactCaseInsensitiveTagFilter_availableTagsSorting_andClearAll() {
        val fixture = createSeededViewModel()
        val vm = fixture.vm
        val initial = vm.uiState.value

        // GoaTrip appears on 3 txns (flight, hotel, excluded), Reimbursement on 2, Goa on 1
        assertEquals(listOf("GoaTrip", "Reimbursement", "Goa"), initial.availableTags)
        assertFalse(initial.hasActiveActivityFilters)

        // Exact case-insensitive match: "goa" must NOT match "GoaTrip"
        vm.toggleTagFilter("goa")
        val goaState = vm.uiState.value
        assertTrue(goaState.hasActiveActivityFilters)
        assertEquals(1, goaState.activeActivityFilterCount)
        assertEquals(listOf(fixture.dinnerId), goaState.filteredSettledActivity.map { it.id })

        // Switching to "GoaTrip" matches both "GoaTrip" and "goatrip"
        vm.toggleTagFilter("GoaTrip")
        val goaTripState = vm.uiState.value
        assertEquals(
            setOf(fixture.flightId, fixture.hotelId, fixture.excludedId),
            goaTripState.filteredSettledActivity.map { it.id }.toSet(),
        )

        // Independent of free-text search: combining tag filter + search narrows further
        vm.setSearchQuery("indigo")
        val combinedState = vm.uiState.value
        assertEquals(2, combinedState.activeActivityFilterCount)
        assertEquals(listOf(fixture.flightId), combinedState.filteredSettledActivity.map { it.id })

        // Clear all resets selectedTag and searchQuery
        vm.clearActivityFilters()
        val cleared = vm.uiState.value
        assertNull(cleared.selectedTag)
        assertEquals("", cleared.searchQuery)
        assertFalse(cleared.hasActiveActivityFilters)
        assertEquals(5, cleared.filteredSettledActivity.size)
    }

    @Test
    fun tagSpendBreakdown_respectsExcludedTransactions_personalShare_andLinkedRefunds() {
        val fixture = createSeededViewModel()
        val vm = fixture.vm
        val breakdown = vm.uiState.value.tagSpendBreakdown

        // GoaTrip: flight (500,000) + hotel split share (200,000) + excluded (0) = 700,000 (2 counted txns)
        // Reimbursement: flight (500,000) + cab (100,000) = 600,000 (2 counted txns)
        // Goa: dinner (200,000) = 200,000 (1 counted txn)
        assertEquals(3, breakdown.size)
        assertEquals("goatrip", breakdown[0].tagKey)
        assertEquals(700_000L, breakdown[0].amountPaise)
        assertEquals(2, breakdown[0].transactionCount)

        assertEquals("reimbursement", breakdown[1].tagKey)
        assertEquals(600_000L, breakdown[1].amountPaise)
        assertEquals(2, breakdown[1].transactionCount)

        assertEquals("goa", breakdown[2].tagKey)
        assertEquals(200_000L, breakdown[2].amountPaise)
        assertEquals(1, breakdown[2].transactionCount)

        // Verify linked refund reduces tag spend
        val refundTotals = mapOf(fixture.flightId to 100_000L)
        val afterRefund =
            PassbookAnalyticsCalculator.computeTagBreakdown(
                settledActivity = vm.uiState.value.summary.settledActivity,
                periodBounds = vm.uiState.value.activePeriodBounds,
                selectedAccountId = null,
                annotations = vm.uiState.value.transactionAnnotations,
                refundTotalsByDebitId = refundTotals,
            )
        val goaTripAfterRefund = afterRefund.first { it.tagKey == "goatrip" }
        assertEquals(600_000L, goaTripAfterRefund.amountPaise)
    }

    @Test
    fun csvExport_activeFilteredAndFullSettled_includeSanitizedTagsAndNote() {
        val fixture = createSeededViewModel()
        val vm = fixture.vm
        vm.toggleTagFilter("Reimbursement")

        val filteredOut = ByteArrayOutputStream()
        vm.exportCsvToStream(PassbookCsvExportScope.ACTIVE_FILTERED) { filteredOut }
        val filteredCsv = filteredOut.toString(StandardCharsets.UTF_8.name())
        val filteredLines = filteredCsv.trim().split("\r\n")
        assertEquals(3, filteredLines.size) // header + flight + cab
        assertTrue(filteredLines[0].endsWith(",tags,note"))
        assertTrue(filteredCsv.contains(",GoaTrip|Reimbursement,BLR to GOI ticket"))
        assertTrue(filteredCsv.contains(",Reimbursement,Airport drop"))

        val fullOut = ByteArrayOutputStream()
        vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { fullOut }
        val fullLines = fullOut.toString(StandardCharsets.UTF_8.name()).trim().split("\r\n")
        assertEquals(6, fullLines.size) // header + all 5 settled txns
    }

    @Test
    fun composeUi_tagSpendBreakdown_masking_tapToFilter_andActivityTagChipClear() {
        val fixture = createSeededViewModel()
        val vm = fixture.vm

        composeRule.setContent {
            MySmsTheme {
                val uiState by vm.uiState.collectAsState()
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onToggleTagFilter = vm::toggleTagFilter,
                    onSearchQueryChange = vm::setSearchQuery,
                    onSelectDirectionFilter = vm::setDirectionFilter,
                    onClearAllFilters = vm::clearActivityFilters,
                )
            }
        }
        composeRule.waitForIdle()

        // Scroll to Tag Spend Breakdown card on Overview
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("tag_spend_breakdown")
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.TAG_BREAKDOWN_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.tagRow("goatrip")).assertIsDisplayed()

        // Toggle hideBalances and confirm masked content description on tag row
        vm.toggleHideBalances()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.tagRow("goatrip"))
            .assert(
                SemanticsMatcher("ContentDescription hides exact amount when hideBalances is true") { node ->
                    val cd = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString(" ")
                    cd.contains("Amount hidden", ignoreCase = true) && !cd.contains("7,000")
                },
            )
        vm.toggleHideBalances()
        composeRule.waitForIdle()

        // Tap GoaTrip row in Tag Spend Breakdown card -> switches to Activity tab & activates tag chip
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.tagRow("goatrip")).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).assertIsSelected()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.TAG_CHIP).assertIsDisplayed()
        composeRule.onNodeWithText("Tag: #GoaTrip", ignoreCase = true, useUnmergedTree = true).assertIsDisplayed()

        // Clear tag filter via active chip
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.TAG_CHIP).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW).assertDoesNotExist()

        // Select tag from PassbookActivityFilterSheet tag chip row, then clear via Clear All
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_tag_filter_row").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_tag_filter_reimbursement").performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.TAG_CHIP).assertIsDisplayed()
        composeRule.onNodeWithText("Tag: #Reimbursement", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW).assertDoesNotExist()
        assertNull(vm.uiState.value.selectedTag)
    }
}
