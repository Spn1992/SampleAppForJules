package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.component.assertVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import kotlinx.coroutines.test.runTest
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
import org.robolectric.shadows.ShadowLooper
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class WaveN646PassbookIouTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `calculator computes per-counterparty net balances and global totals accurately`() {
        val entries =
            listOf(
                PassbookIouEntry(
                    iouId = "iou-1",
                    counterpartyName = "Rahul Sharma",
                    normalizedCounterpartyKey = "rahul sharma",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 150_000L, // ₹1,500
                    updatedAtEpochMillis = 1_000L,
                ),
                PassbookIouEntry(
                    iouId = "iou-2",
                    counterpartyName = "  rahul   sharma ",
                    normalizedCounterpartyKey = PassbookIouCalculator.normalizeCounterpartyKey("  rahul   sharma "),
                    direction = PassbookIouDirection.BORROWED,
                    principalAmountPaise = 40_000L, // ₹400
                    updatedAtEpochMillis = 2_000L,
                ),
                PassbookIouEntry(
                    iouId = "iou-3",
                    counterpartyName = "Priya Nair",
                    normalizedCounterpartyKey = "priya nair",
                    direction = PassbookIouDirection.BORROWED,
                    principalAmountPaise = 90_000L, // ₹900
                    updatedAtEpochMillis = 3_000L,
                ),
                PassbookIouEntry(
                    iouId = "iou-4",
                    counterpartyName = "Karan",
                    normalizedCounterpartyKey = "karan",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 50_000L,
                    settlementStatus = PassbookIouStatus.SETTLED,
                    updatedAtEpochMillis = 4_000L,
                ),
            )
        val settlements =
            listOf(
                PassbookIouSettlementLink(
                    settlementId = "s-1",
                    iouId = "iou-1",
                    amountPaise = 30_000L, // ₹300 repaid by Rahul -> remaining ₹1,200 lent
                    settledAtEpochMillis = 2_500L,
                ),
                PassbookIouSettlementLink(
                    settlementId = "s-4",
                    iouId = "iou-4",
                    amountPaise = 50_000L,
                    settledAtEpochMillis = 4_100L,
                ),
            )

        val summary = PassbookIouCalculator.evaluateLedger(entries, settlements)

        // Rahul: owedToUser = 120_000, userOwes = 40_000 -> net = +80_000 (Rahul owes user ₹800)
        // Priya: owedToUser = 0, userOwes = 90_000 -> net = -90_000 (user owes Priya ₹900)
        // Karan: settled -> net = 0
        assertEquals(80_000L, summary.totalOwedToUserPaise)
        assertEquals(90_000L, summary.totalUserOwesPaise)
        assertEquals(-10_000L, summary.netBalancePaise)
        assertEquals(2, summary.openCounterpartyCount)
        assertEquals(1, summary.settledCounterpartyCount)

        val rahul = summary.counterparties.first { it.normalizedCounterpartyKey == "rahul sharma" }
        assertEquals(80_000L, rahul.netBalancePaise)
        assertFalse(rahul.isSettled)

        val priya = summary.counterparties.first { it.normalizedCounterpartyKey == "priya nair" }
        assertEquals(-90_000L, priya.netBalancePaise)
        assertFalse(priya.isSettled)

        val karan = summary.counterparties.first { it.normalizedCounterpartyKey == "karan" }
        assertEquals(0L, karan.netBalancePaise)
        assertTrue(karan.isSettled)
    }

    @Test
    fun `partial and full settlements lower open balance and transition entry to settled at zero remaining paise`() {
        var now = 1_796_000_000_000L
        var idSeq = 0
        val store =
            InMemoryPassbookIouStore(
                clockMillis = {
                    now += 1_000L
                    now
                },
                idGenerator = { (++idSeq).toString() },
            )

        val created =
            store.createEntry(
                counterpartyName = "Aarav",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 100_000L,
                sourceTransactionId = "SMS-501",
                note = "Concert tickets",
            )
        assertNotNull(created)
        val iouId = created!!.iouId
        assertEquals(PassbookIouStatus.OPEN, created.settlementStatus)

        // Partial cash settlement of ₹400
        val partial =
            store.recordSettlement(
                iouId = iouId,
                amountPaise = 40_000L,
                repaymentTransactionId = null,
                note = "Cash part",
            )
        assertNotNull(partial)

        var ledger = PassbookIouCalculator.evaluateLedger(store.entries.value, store.settlementLinks.value)
        assertEquals(60_000L, ledger.totalOwedToUserPaise)
        assertEquals(
            PassbookIouStatus.OPEN,
            store.entries.value
                .first()
                .settlementStatus,
        )

        // Remaining ₹600 via linked UPI repayment transaction
        val finalRepayment =
            store.recordSettlement(
                iouId = iouId,
                amountPaise = 60_000L,
                repaymentTransactionId = "SMS-509",
                note = "UPI repayment",
            )
        assertNotNull(finalRepayment)
        assertEquals("SMS-509", finalRepayment!!.repaymentTransactionId)

        ledger = PassbookIouCalculator.evaluateLedger(store.entries.value, store.settlementLinks.value)
        assertEquals(0L, ledger.totalOwedToUserPaise)
        assertEquals(0, ledger.openCounterpartyCount)
        assertEquals(1, ledger.settledCounterpartyCount)
        assertEquals(
            PassbookIouStatus.SETTLED,
            store.entries.value
                .first()
                .settlementStatus,
        )

        // Deleting a settlement reverts entry back to OPEN
        assertTrue(store.deleteSettlement(finalRepayment.settlementId))
        ledger = PassbookIouCalculator.evaluateLedger(store.entries.value, store.settlementLinks.value)
        assertEquals(60_000L, ledger.totalOwedToUserPaise)
        assertEquals(
            PassbookIouStatus.OPEN,
            store.entries.value
                .first()
                .settlementStatus,
        )
    }

    @Test
    fun `RoomPassbookIouStore persists entries and settlement links across Room reads`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val store = RoomPassbookIouStore(dao = db.passbookIouDao())
                val entry =
                    store.createEntry(
                        counterpartyName = "Meera",
                        direction = PassbookIouDirection.BORROWED,
                        principalAmountPaise = 75_000L,
                        sourceTransactionId = "CASH-42",
                        note = "Cab fare",
                    )
                assertNotNull(entry)
                val settlement =
                    store.recordSettlement(
                        iouId = entry!!.iouId,
                        amountPaise = 75_000L,
                        repaymentTransactionId = "SMS-900",
                    )
                assertNotNull(settlement)
                store.awaitPendingWrites()

                val persistedEntries = db.passbookIouDao().getAllEntriesSnapshot()
                val persistedLinks = db.passbookIouDao().getAllSettlementLinksSnapshot()
                assertEquals(1, persistedEntries.size)
                assertEquals("SETTLED", persistedEntries.first().settlementStatus)
                assertEquals("CASH-42", persistedEntries.first().sourceTransactionId)
                assertEquals(1, persistedLinks.size)
                assertEquals("SMS-900", persistedLinks.first().repaymentTransactionId)
            } finally {
                db.close()
            }
        }

    @Test
    fun `PassbookIouLedgerCard masks all amounts when hideBalances is enabled and announces counterparty state`() {
        val entries =
            listOf(
                PassbookIouEntry(
                    iouId = "iou-mask-1",
                    counterpartyName = "Vikram",
                    normalizedCounterpartyKey = "vikram",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 250_000L, // ₹2,500
                    updatedAtEpochMillis = 1_000L,
                ),
                PassbookIouEntry(
                    iouId = "iou-mask-2",
                    counterpartyName = "Neha",
                    normalizedCounterpartyKey = "neha",
                    direction = PassbookIouDirection.BORROWED,
                    principalAmountPaise = 120_000L, // ₹1,200
                    updatedAtEpochMillis = 2_000L,
                ),
                PassbookIouEntry(
                    iouId = "iou-mask-3",
                    counterpartyName = "Arjun",
                    normalizedCounterpartyKey = "arjun",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 50_000L,
                    settlementStatus = PassbookIouStatus.SETTLED,
                    updatedAtEpochMillis = 3_000L,
                ),
            )
        val summary = PassbookIouCalculator.evaluateLedger(entries, emptyList())

        composeRule.setContent {
            MySmsTheme {
                PassbookIouLedgerCard(
                    summary = summary,
                    hideBalances = true,
                    onAddIouClick = {},
                    onOpenCounterparty = {},
                )
            }
        }

        val owedText =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.OWED_TO_YOU_VALUE)
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
        val owesText =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.YOU_OWE_VALUE)
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
        assertFalse("Owed amount must be masked", owedText.contains("2,500"))
        assertFalse("You owe amount must be masked", owesText.contains("1,200"))

        val vikramCd =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.counterpartyRow("vikram"))
                .fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription]
                .joinToString(" ")
        assertTrue("TalkBack must announce counterparty name", vikramCd.contains("Vikram"))
        assertTrue("TalkBack must announce direction", vikramCd.contains("owes you", ignoreCase = true))
        assertFalse("TalkBack must not leak raw amount when masked", vikramCd.contains("2,500"))

        // Verify 48dp minimum touch targets on interactive controls
        listOf(
            PassbookIouTestTags.ADD_IOU_BUTTON,
            PassbookIouTestTags.FILTER_OPEN,
            PassbookIouTestTags.FILTER_SETTLED,
            PassbookIouTestTags.counterpartyRow("vikram"),
        ).forEach { tag ->
            val bounds = composeRule.onNodeWithTag(tag).fetchSemanticsNode().touchBoundsInRoot
            val heightDp = with(composeRule.density) { bounds.height.toDp() }
            assertTrue("$tag height ($heightDp) must be >= 48.dp", heightDp >= 48.dp)
        }

        // Switching to Settled filter reveals Arjun and hides open counterparties
        composeRule.onNodeWithTag(PassbookIouTestTags.FILTER_SETTLED).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookIouTestTags.counterpartyRow("arjun")).assertIsDisplayed()
    }

    @Test
    fun `PassbookScreen exposes Mark as Lent or Borrowed in transaction detail sheet and updates IOU ledger`() {
        val sampleTxn =
            FinancialTransaction(
                id = "SMS-777",
                sourceSmsId = "SMS-777",
                merchantRaw = "Dinner Spot",
                merchantDisplayName = "Dinner Spot",
                merchantNormalized = "dinner spot",
                amountPaise = 180_000L,
                currencyCode = "INR",
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                accountId = "acct-hdfc-1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                institution = "HDFC Bank",
                last4 = "1234",
                paymentRail = PaymentRail.UPI,
                occurredAtEpochMillis = 1_796_000_000_000L,
            )
        var createdCounterparty: String? = null
        var createdDirection: PassbookIouDirection? = null
        var createdSourceTxId: String? = null
        var createdAmountPaise: Long? = null

        val baseEmpty = PassbookUiState.empty(referenceTimeMillis = 1_796_000_000_000L)
        val uiState =
            baseEmpty.copy(
                selectedTab = PassbookTab.ACTIVITY,
                selectedTransactionId = sampleTxn.id,
                loadedSelectedTransaction = sampleTxn,
                summary =
                    baseEmpty.summary.copy(
                        monthLabel = "Dec 2026",
                        allTransactions = listOf(sampleTxn),
                        netSpendPaise = 180_000L,
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onCreateIouEntry = { name, direction, amountPaise, sourceTxId, _, _, _ ->
                        createdCounterparty = name
                        createdDirection = direction
                        createdAmountPaise = amountPaise
                        createdSourceTxId = sourceTxId
                    },
                )
            }
        }

        composeRule.onNodeWithTag("transaction_detail_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookIouTestTags.DETAIL_MARK_IOU_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals("Dinner Spot", createdCounterparty)
        assertEquals(PassbookIouDirection.LENT, createdDirection)
        assertEquals(180_000L, createdAmountPaise)
        assertEquals("SMS-777", createdSourceTxId)
    }

    @Test
    fun `PassbookUiState hides IOU ledger when finance lock is active`() {
        val entry =
            PassbookIouEntry(
                iouId = "iou-locked",
                counterpartyName = "Siddharth",
                normalizedCounterpartyKey = "siddharth",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 100_000L,
            )
        val lockedState =
            PassbookUiState
                .empty()
                .copy(
                    isFinanceLocked = true,
                    iouEntries = listOf(entry),
                )
        assertFalse(lockedState.iouLedgerSummary.hasAnyEntries)
        assertEquals(0L, lockedState.iouLedgerSummary.totalOwedToUserPaise)
        assertNull(lockedState.iouLedgerSummary.entriesBySourceTransactionId["SMS-1"])
    }

    @Test
    fun `PassbookScreen Trackers displays PassbookIouLedgerCard when scrolled`() {
        val entry =
            PassbookIouEntry(
                iouId = "iou-overview-1",
                counterpartyName = "Ananya",
                normalizedCounterpartyKey = "ananya",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 95_000L,
                updatedAtEpochMillis = 1_000L,
            )
        val state =
            PassbookUiState
                .empty()
                .copy(
                    selectedTab = PassbookTab.TRACKERS,
                    iouEntries = listOf(entry),
                )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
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

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookIouTestTags.SECTION_CARD))
        composeRule.onNodeWithTag(PassbookIouTestTags.SECTION_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookIouTestTags.counterpartyRow("ananya")).assertIsDisplayed()

        // Tap Add IOU button and verify editor opens and accepts input
        composeRule.onNodeWithTag(PassbookIouTestTags.ADD_IOU_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_COUNTERPARTY_INPUT).performTextInput("Kabir")
    }

    @Test
    fun `PassbookUiState caches iouLedgerSummary across repeated reads and unrelated copy updates`() {
        val entries =
            listOf(
                PassbookIouEntry(
                    iouId = "iou-cache-1",
                    counterpartyName = "Riya",
                    normalizedCounterpartyKey = "riya",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 120_000L,
                    sourceTransactionId = "SMS-100",
                    updatedAtEpochMillis = 1_000L,
                ),
            )
        val settlements =
            listOf(
                PassbookIouSettlementLink(
                    settlementId = "s-cache-1",
                    iouId = "iou-cache-1",
                    amountPaise = 20_000L,
                    settledAtEpochMillis = 1_500L,
                ),
            )
        val state =
            PassbookUiState
                .empty()
                .copy(
                    iouEntries = entries,
                    iouSettlementLinks = settlements,
                )

        val first = state.iouLedgerSummary
        val second = state.iouLedgerSummary
        assertSame(first, second)
        assertEquals(1, state.derivedCache.iouLedgerSummaryComputeCount.get())

        val unrelatedCopy = state.copy(searchQuery = "dinner", hideBalances = true)
        val third = unrelatedCopy.iouLedgerSummary
        assertSame(first, third)
        assertEquals(1, unrelatedCopy.derivedCache.iouLedgerSummaryComputeCount.get())
    }

    @Test
    fun `PassbookUiState invalidates iouLedgerSummary cache on input changes and enforces lock and empty guards`() {
        val entry =
            PassbookIouEntry(
                iouId = "iou-inv-1",
                counterpartyName = "Dev",
                normalizedCounterpartyKey = "dev",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 200_000L,
                updatedAtEpochMillis = 1_000L,
            )
        val settlement =
            PassbookIouSettlementLink(
                settlementId = "s-inv-1",
                iouId = "iou-inv-1",
                amountPaise = 50_000L,
                settledAtEpochMillis = 2_000L,
            )
        val initial =
            PassbookUiState
                .empty()
                .copy(
                    iouEntries = listOf(entry),
                    iouSettlementLinks = listOf(settlement),
                )

        val first = initial.iouLedgerSummary
        assertEquals(150_000L, first.totalOwedToUserPaise)
        assertEquals(1, initial.derivedCache.iouLedgerSummaryComputeCount.get())

        val entriesChanged = initial.copy(iouEntries = listOf(entry.copy(principalAmountPaise = 250_000L)))
        val second = entriesChanged.iouLedgerSummary
        assertNotSame(first, second)
        assertEquals(200_000L, second.totalOwedToUserPaise)
        assertEquals(2, entriesChanged.derivedCache.iouLedgerSummaryComputeCount.get())

        val settlementsChanged =
            entriesChanged.copy(iouSettlementLinks = listOf(settlement.copy(amountPaise = 100_000L)))
        val third = settlementsChanged.iouLedgerSummary
        assertNotSame(second, third)
        assertEquals(150_000L, third.totalOwedToUserPaise)
        assertEquals(3, settlementsChanged.derivedCache.iouLedgerSummaryComputeCount.get())

        val lockedState = settlementsChanged.copy(isFinanceLocked = true)
        assertSame(PassbookIouLedgerSummary.EMPTY, lockedState.iouLedgerSummary)
        assertSame(PassbookIouLedgerSummary.EMPTY, lockedState.derivedCache.iouLedgerSummary(lockedState))
        assertEquals(3, lockedState.derivedCache.iouLedgerSummaryComputeCount.get())

        val reUnlockedState = lockedState.copy(isFinanceLocked = false)
        assertSame(third, reUnlockedState.iouLedgerSummary)
        assertEquals(3, reUnlockedState.derivedCache.iouLedgerSummaryComputeCount.get())

        val emptyEntriesState = reUnlockedState.copy(iouEntries = emptyList())
        assertSame(PassbookIouLedgerSummary.EMPTY, emptyEntriesState.iouLedgerSummary)
        assertEquals(3, emptyEntriesState.derivedCache.iouLedgerSummaryComputeCount.get())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class WaveN646PassbookIouSettlementFlowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `PassbookScreen transitions cleanly between counterparty and settlement sheets and shows snackbar on submit`() {
        val entry =
            PassbookIouEntry(
                iouId = "iou-flow-1",
                counterpartyName = "Ananya",
                normalizedCounterpartyKey = "ananya",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 100_000L,
                updatedAtEpochMillis = 1_000L,
            )
        var recordedIouId: String? = null
        var recordedAmountPaise: Long? = null
        val state =
            PassbookUiState
                .empty()
                .copy(
                    selectedTab = PassbookTab.TRACKERS,
                    iouEntries = listOf(entry),
                )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onRecordIouSettlement = { iouId, amountPaise, _, _ ->
                        recordedIouId = iouId
                        recordedAmountPaise = amountPaise
                    },
                )
            }
        }

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookIouTestTags.SECTION_CARD))
        composeRule.onNodeWithTag(PassbookIouTestTags.counterpartyRow("ananya")).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_SHEET).assertDoesNotExist()

        composeRule.onNodeWithTag(PassbookIouTestTags.settleButton("iou-flow-1")).performClick()
        composeRule.waitForIdle()

        // Only the settlement sheet is mounted; counterparty sheet must be unmounted.
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SHEET).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_SHEET).assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT).performTextInput("400")
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_SUBMIT_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals("iou-flow-1", recordedIouId)
        assertEquals(40_000L, recordedAmountPaise)
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_SHEET).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SHEET).assertIsDisplayed()
        composeRule.onNodeWithText("Recorded ₹400 settlement for Ananya.", substring = true).assertIsDisplayed()
    }

    @Test
    fun `PassbookScreen settlement snackbar masks amount when hideBalances is enabled`() {
        val entry =
            PassbookIouEntry(
                iouId = "iou-masked-1",
                counterpartyName = "Kabir",
                normalizedCounterpartyKey = "kabir",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 100_000L,
                updatedAtEpochMillis = 1_000L,
            )
        val state =
            PassbookUiState
                .empty()
                .copy(
                    selectedTab = PassbookTab.TRACKERS,
                    hideBalances = true,
                    iouEntries = listOf(entry),
                )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onRecordIouSettlement = { _, _, _, _ -> },
                )
            }
        }

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookIouTestTags.SECTION_CARD))
        composeRule.onNodeWithTag(PassbookIouTestTags.counterpartyRow("kabir")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookIouTestTags.settleButton("iou-masked-1")).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT).performTextInput("250")
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_SUBMIT_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Settlement recorded for Kabir.").assertIsDisplayed()
        composeRule.onNodeWithText("250", substring = true).assertDoesNotExist()
    }

    @Test
    fun `settled entries show view-history CTA in counterparty sheet and hide settlement form in settlement sheet`() {
        val openEntry =
            PassbookIouEntry(
                iouId = "iou-open-1",
                counterpartyName = "Meera",
                normalizedCounterpartyKey = "meera",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 80_000L,
                updatedAtEpochMillis = 2_000L,
            )
        val settledEntry =
            PassbookIouEntry(
                iouId = "iou-settled-1",
                counterpartyName = "Meera",
                normalizedCounterpartyKey = "meera",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 50_000L,
                settlementStatus = PassbookIouStatus.SETTLED,
                updatedAtEpochMillis = 1_000L,
            )
        val settledLink =
            PassbookIouSettlementLink(
                settlementId = "s-settled-1",
                iouId = "iou-settled-1",
                amountPaise = 50_000L,
                settledAtEpochMillis = 1_500L,
            )
        val ledger = PassbookIouCalculator.evaluateLedger(listOf(openEntry, settledEntry), listOf(settledLink))
        val counterparty = ledger.counterparties.first()
        var openedSettlementId: String? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookIouCounterpartySheet(
                    counterparty = counterparty,
                    hideBalances = false,
                    onDismiss = {},
                    onEditEntry = {},
                    onOpenSettlement = { openedSettlementId = it.entry.iouId },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookIouTestTags.settleButton("iou-open-1")).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookIouTestTags.viewHistoryButton("iou-open-1")).assertDoesNotExist()

        composeRule.onNodeWithTag(PassbookIouTestTags.settleButton("iou-settled-1")).assertDoesNotExist()
        val historyBtn = composeRule.onNodeWithTag(PassbookIouTestTags.viewHistoryButton("iou-settled-1"))
        historyBtn.assertIsDisplayed()
        val bounds = historyBtn.fetchSemanticsNode().touchBoundsInRoot
        val heightDp = with(composeRule.density) { bounds.height.toDp() }
        assertTrue("View history CTA height ($heightDp) must be >= 48.dp", heightDp >= 48.dp)

        historyBtn.performClick()
        composeRule.waitForIdle()
        assertEquals("iou-settled-1", openedSettlementId)
    }

    @Test
    fun `PassbookIouSettlementSheet hides form and displays settled notice for settled entries`() {
        val settledEntry =
            PassbookIouEntry(
                iouId = "iou-settled-2",
                counterpartyName = "Rohan",
                normalizedCounterpartyKey = "rohan",
                direction = PassbookIouDirection.BORROWED,
                principalAmountPaise = 60_000L,
                settlementStatus = PassbookIouStatus.SETTLED,
            )
        val link =
            PassbookIouSettlementLink(
                settlementId = "s-rohan-1",
                iouId = "iou-settled-2",
                amountPaise = 60_000L,
            )
        val entrySummary = PassbookIouCalculator.evaluateEntry(settledEntry, listOf(link))

        composeRule.setContent {
            MySmsTheme {
                PassbookIouSettlementSheet(
                    entrySummary = entrySummary,
                    candidateTransactions = emptyList(),
                    hideBalances = false,
                    onDismiss = {},
                    onRecordSettlement = { _, _, _, _ -> },
                    onDeleteSettlement = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_SETTLED_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_SUBMIT_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_MODE_CASH).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookIouTestTags.deleteSettlementButton("s-rohan-1")).assertIsDisplayed()
    }

    @Test
    fun `PassbookIouSettlementSheet blocks over-settlement and announces inline error`() {
        val openEntry =
            PassbookIouEntry(
                iouId = "iou-over-1",
                counterpartyName = "Neha",
                normalizedCounterpartyKey = "neha",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 50_000L,
            )
        val entrySummary = PassbookIouCalculator.evaluateEntry(openEntry, emptyList())
        var recordCalls = 0
        var dismissCalls = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookIouSettlementSheet(
                    entrySummary = entrySummary,
                    candidateTransactions = emptyList(),
                    hideBalances = false,
                    onDismiss = { dismissCalls++ },
                    onRecordSettlement = { _, _, _, _ -> recordCalls++ },
                    onDeleteSettlement = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT).performTextInput("750")
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_SUBMIT_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(0, recordCalls)
        assertEquals(0, dismissCalls)
        val errorNode = composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_ERROR, useUnmergedTree = true)
        errorNode.assertIsDisplayed()
        val errorText =
            errorNode
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
        assertTrue("Inline error must state remaining balance", errorText.contains("₹500"))
    }

    @Test
    fun `PassbookIouSettlementSheet blocks over-settlement without leaking remaining amount when masked`() {
        val openEntry =
            PassbookIouEntry(
                iouId = "iou-over-masked-1",
                counterpartyName = "Neha",
                normalizedCounterpartyKey = "neha",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 50_000L,
            )
        val entrySummary = PassbookIouCalculator.evaluateEntry(openEntry, emptyList())
        var recordCalls = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookIouSettlementSheet(
                    entrySummary = entrySummary,
                    candidateTransactions = emptyList(),
                    hideBalances = true,
                    onDismiss = {},
                    onRecordSettlement = { _, _, _, _ -> recordCalls++ },
                    onDeleteSettlement = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT).performTextInput("750")
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_SUBMIT_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(0, recordCalls)
        val errorText =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_ERROR, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
        assertFalse("Masked inline error must not leak remaining amount", errorText.contains("500"))
    }

    @Test
    fun `PassbookIouSettlementSheet guards settlement deletion with DestructiveActionConfirmDialog and masks amounts`() {
        val entry =
            PassbookIouEntry(
                iouId = "iou-del-1",
                counterpartyName = "Vikram",
                normalizedCounterpartyKey = "vikram",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 100_000L,
            )
        val link =
            PassbookIouSettlementLink(
                settlementId = "s-del-1",
                iouId = "iou-del-1",
                amountPaise = 40_000L,
            )
        val entrySummary = PassbookIouCalculator.evaluateEntry(entry, listOf(link))
        var deletedId: String? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookIouSettlementSheet(
                    entrySummary = entrySummary,
                    candidateTransactions = emptyList(),
                    hideBalances = true,
                    onDismiss = {},
                    onRecordSettlement = { _, _, _, _ -> },
                    onDeleteSettlement = { deletedId = it },
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookIouTestTags.deleteSettlementButton("s-del-1"))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertNull("Delete must wait for confirmation", deletedId)
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("400", substring = true).assertDoesNotExist()

        // Cancel leaves settlement intact
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertNull(deletedId)
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertDoesNotExist()

        // Re-open and confirm deletes settlement
        composeRule
            .onNodeWithTag(PassbookIouTestTags.deleteSettlementButton("s-del-1"))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals("s-del-1", deletedId)
    }

    @Test
    fun `PassbookIouLedgerSummary derives non-INR currency code and PassbookIouTotalsRow formats it`() {
        assertEquals("INR", PassbookIouCalculator.evaluateLedger(emptyList(), emptyList()).currencyCode)

        val entries =
            listOf(
                PassbookIouEntry(
                    iouId = "iou-usd-1",
                    counterpartyName = "Alex",
                    normalizedCounterpartyKey = "alex",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 12_000L,
                    currencyCode = "USD",
                    updatedAtEpochMillis = 2_000L,
                ),
                PassbookIouEntry(
                    iouId = "iou-usd-2",
                    counterpartyName = "Sam",
                    normalizedCounterpartyKey = "sam",
                    direction = PassbookIouDirection.BORROWED,
                    principalAmountPaise = 4_500L,
                    currencyCode = "USD",
                    updatedAtEpochMillis = 1_000L,
                ),
            )
        val summary = PassbookIouCalculator.evaluateLedger(entries, emptyList())
        assertEquals("USD", summary.currencyCode)

        composeRule.setContent {
            MySmsTheme {
                PassbookIouLedgerCard(
                    summary = summary,
                    hideBalances = false,
                    onAddIouClick = {},
                    onOpenCounterparty = {},
                )
            }
        }

        val owedText =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.OWED_TO_YOU_VALUE)
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
        val owesText =
            composeRule
                .onNodeWithTag(PassbookIouTestTags.YOU_OWE_VALUE)
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
        assertTrue("Owed total should format as USD ($owedText)", owedText.contains("$120.00"))
        assertFalse("Owed total must not hardcode INR ($owedText)", owedText.contains("₹"))
        assertTrue("You owe total should format as USD ($owesText)", owesText.contains("$45.00"))
        assertFalse("You owe total must not hardcode INR ($owesText)", owesText.contains("₹"))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h1180dp-xxhdpi")
    fun `PassbookIouEditorDialog picks due date via calendar picker as start-of-day and supports one-tap clear`() {
        val originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val systemZone = ZoneId.systemDefault()
            val refDate = LocalDate.of(2026, 11, 18)
            val referenceMillis =
                refDate
                    .atTime(15, 30)
                    .atZone(systemZone)
                    .toInstant()
                    .toEpochMilli()
            val expectedStartOfDayMillis = refDate.atStartOfDay(systemZone).toInstant().toEpochMilli()
            var savedDueDateMillis: Long? = -1L

            composeRule.setContent {
                MySmsTheme {
                    PassbookIouEditorDialog(
                        existingEntry = null,
                        hideBalances = false,
                        referenceTimeMillis = referenceMillis,
                        onDismiss = {},
                        onSave = { _, _, _, dueDateMillis, _ ->
                            savedDueDateMillis = dueDateMillis
                        },
                    )
                }
            }

            composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_DIALOG).assertIsDisplayed()
            val dateButton = composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_DUE_DATE_PICKER_BUTTON)
            dateButton.performScrollTo().assertIsDisplayed()
            val buttonBounds = dateButton.fetchSemanticsNode().touchBoundsInRoot
            val heightDp = with(composeRule.density) { buttonBounds.height.toDp() }
            assertTrue("Due date picker button height ($heightDp) must be >= 48.dp", heightDp >= 48.dp)
            composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_DUE_DATE_CLEAR_BUTTON).assertDoesNotExist()

            // Open Material3 DatePickerDialog and confirm default reference date
            dateButton.performClick()
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag(PassbookIouTestTags.EDITOR_DUE_DATE_PICKER_CONFIRM)
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()

            // Formatted date and Clear button are now visible
            composeRule.onNodeWithText("18 Nov 2026", useUnmergedTree = true).assertIsDisplayed()
            val clearBtn = composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_DUE_DATE_CLEAR_BUTTON)
            clearBtn.performScrollTo().assertIsDisplayed()
            val clearHeightDp =
                with(composeRule.density) {
                    clearBtn
                        .fetchSemanticsNode()
                        .touchBoundsInRoot.height
                        .toDp()
                }
            assertTrue("Due date clear button height ($clearHeightDp) must be >= 48.dp", clearHeightDp >= 48.dp)

            // Save with selected date -> converts to start-of-day in local timezone
            composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_COUNTERPARTY_INPUT).performScrollTo().performTextInput("Asha")
            composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_AMOUNT_INPUT).performScrollTo().performTextInput("500")
            composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(expectedStartOfDayMillis, savedDueDateMillis)

            // Clear due date in one tap and save -> null dueDateEpochMillis
            clearBtn.performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_DUE_DATE_CLEAR_BUTTON).assertDoesNotExist()
            composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_SAVE_BUTTON).performScrollTo().performClick()
            composeRule.waitForIdle()
            assertNull(savedDueDateMillis)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `PassbookIouEditorDialog dismisses cleanly when unmodified and guards unsaved edits with discard dialog`() {
        val existing =
            PassbookIouEntry(
                iouId = "iou-guard-1",
                counterpartyName = "Rohan",
                normalizedCounterpartyKey = "rohan",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 120_000L,
                note = "Lunch",
            )
        var dismissCount = 0
        var saveCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookIouEditorDialog(
                    existingEntry = existing,
                    hideBalances = true,
                    onDismiss = { dismissCount++ },
                    onSave = { _, _, _, _, _ -> saveCount++ },
                )
            }
        }

        // Toggling reveal under hideBalances without editing stays clean
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_AMOUNT_REVEAL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissCount)

        // Modifying note marks dirty -> Cancel opens PassbookDiscardChangesDialog
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_NOTE_INPUT).performScrollTo().performTextInput(" updated")
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        assertEquals(1, dismissCount)

        // Keep editing closes discard dialog and preserves edits
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissCount)

        // Discard closes sheet without saving
        composeRule.onNodeWithTag(PassbookIouTestTags.EDITOR_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
        assertEquals(0, saveCount)
    }

    @Test
    fun `PassbookIouSettlementSheet treats prefilled remaining balance as clean and guards edits with discard dialog`() {
        val openEntry =
            PassbookIouEntry(
                iouId = "iou-settle-guard-1",
                counterpartyName = "Priya",
                normalizedCounterpartyKey = "priya",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 100_000L,
            )
        val entrySummary = PassbookIouCalculator.evaluateEntry(openEntry, emptyList())
        var dismissCount = 0
        var recordCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookIouSettlementSheet(
                    entrySummary = entrySummary,
                    candidateTransactions = emptyList(),
                    hideBalances = false,
                    onDismiss = { dismissCount++ },
                    onRecordSettlement = { _, _, _, _ -> recordCount++ },
                    onDeleteSettlement = {},
                )
            }
        }

        // Prefilled remaining balance ("1000") is clean -> Cancel dismisses immediately
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissCount)

        // Modifying amount marks dirty -> Cancel opens PassbookDiscardChangesDialog
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT).performTextInput("400")
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        assertEquals(1, dismissCount)

        // Keep editing returns to sheet without dismissing
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissCount)

        // Discard closes sheet without recording settlement
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
        assertEquals(0, recordCount)

        // Switching mode to Link transaction also marks dirty
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_FILL_REMAINING_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_MODE_TX).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(3, dismissCount)
        assertEquals(0, recordCount)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class WaveN646PassbookIouAccessibilityTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `PassbookIouCounterpartySheet exposes distinct accessible names with visible-label prefixes when unmasked`() {
        val originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val dueMillis =
                LocalDate
                    .of(2026, 11, 18)
                    .atStartOfDay(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            val openLentWithDue =
                PassbookIouEntry(
                    iouId = "iou-a11y-1",
                    counterpartyName = "Meera",
                    normalizedCounterpartyKey = "meera",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 80_000L,
                    dueDateEpochMillis = dueMillis,
                    updatedAtEpochMillis = 3_000L,
                )
            val openBorrowedNoDue =
                PassbookIouEntry(
                    iouId = "iou-a11y-2",
                    counterpartyName = "Meera",
                    normalizedCounterpartyKey = "meera",
                    direction = PassbookIouDirection.BORROWED,
                    principalAmountPaise = 40_000L,
                    updatedAtEpochMillis = 2_000L,
                )
            val settledLentNoDue =
                PassbookIouEntry(
                    iouId = "iou-a11y-3",
                    counterpartyName = "Meera",
                    normalizedCounterpartyKey = "meera",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 50_000L,
                    settlementStatus = PassbookIouStatus.SETTLED,
                    updatedAtEpochMillis = 1_000L,
                )
            val settledLink =
                PassbookIouSettlementLink(
                    settlementId = "s-a11y-3",
                    iouId = "iou-a11y-3",
                    amountPaise = 50_000L,
                    settledAtEpochMillis = 1_500L,
                )
            val counterparty =
                PassbookIouCalculator
                    .evaluateLedger(
                        entries = listOf(openLentWithDue, openBorrowedNoDue, settledLentNoDue),
                        settlementLinks = listOf(settledLink),
                    ).counterparties
                    .first()

            composeRule.setContent {
                MySmsTheme {
                    PassbookIouCounterpartySheet(
                        counterparty = counterparty,
                        hideBalances = false,
                        onDismiss = {},
                        onEditEntry = {},
                        onOpenSettlement = {},
                    )
                }
            }

            val edit1 = contentDescriptionOf(PassbookIouTestTags.editButton("iou-a11y-1"))
            val edit2 = contentDescriptionOf(PassbookIouTestTags.editButton("iou-a11y-2"))
            val edit3 = contentDescriptionOf(PassbookIouTestTags.editButton("iou-a11y-3"))
            assertEquals(3, setOf(edit1, edit2, edit3).size)
            assertTrue(
                "Edit 1 should include direction, amount, and due date: $edit1",
                edit1.contains("Lent") && edit1.contains("₹800") && edit1.contains("18 Nov 2026"),
            )
            assertTrue(
                "Edit 2 should include direction and amount without due date: $edit2",
                edit2.contains("Borrowed") && edit2.contains("₹400") && !edit2.contains("due", ignoreCase = true),
            )
            assertFalse("Edit 2 must not end with trailing separator: $edit2", edit2.trimEnd().endsWith(","))
            assertTrue("Edit 3 should use principal amount when settled: $edit3", edit3.contains("Lent") && edit3.contains("₹500"))

            val settle1 = contentDescriptionOf(PassbookIouTestTags.settleButton("iou-a11y-1"))
            val settle2 = contentDescriptionOf(PassbookIouTestTags.settleButton("iou-a11y-2"))
            val history3 = contentDescriptionOf(PassbookIouTestTags.viewHistoryButton("iou-a11y-3"))
            assertEquals(2, setOf(settle1, settle2).size)
            assertTrue("Settle 1 must start with visible label 'Settle': $settle1", settle1.startsWith("Settle"))
            assertTrue(
                "Settle 1 must include entry details and due date: $settle1",
                settle1.contains("Lent") && settle1.contains("₹800") && settle1.contains("18 Nov 2026"),
            )
            assertTrue("Settle 2 must start with visible label 'Settle': $settle2", settle2.startsWith("Settle"))
            assertTrue(
                "Settle 2 must include entry details without due date: $settle2",
                settle2.contains("Borrowed") && settle2.contains("₹400") && !settle2.contains("due", ignoreCase = true),
            )
            assertFalse("Settle 2 must not end with trailing separator: $settle2", settle2.trimEnd().endsWith(","))
            assertTrue(
                "History 3 must start with visible label 'View settlement history': $history3",
                history3.startsWith("View settlement history"),
            )
            assertTrue("History 3 must include principal amount: $history3", history3.contains("Lent") && history3.contains("₹500"))

            composeRule
                .onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SHEET)
                .fetchSemanticsNode()
                .assertSubtreeVoiceLabelAndToggleSemantics()
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `PassbookIouCounterpartySheet keeps accessible names privacy-safe and distinct when hideBalances is true`() {
        val originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val dueMillis =
                LocalDate
                    .of(2026, 11, 18)
                    .atStartOfDay(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            val openLentWithDue =
                PassbookIouEntry(
                    iouId = "iou-mask-a11y-1",
                    counterpartyName = "Meera",
                    normalizedCounterpartyKey = "meera",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 80_000L,
                    dueDateEpochMillis = dueMillis,
                    updatedAtEpochMillis = 3_000L,
                )
            val openBorrowedNoDue =
                PassbookIouEntry(
                    iouId = "iou-mask-a11y-2",
                    counterpartyName = "Meera",
                    normalizedCounterpartyKey = "meera",
                    direction = PassbookIouDirection.BORROWED,
                    principalAmountPaise = 40_000L,
                    updatedAtEpochMillis = 2_000L,
                )
            val settledLentNoDue =
                PassbookIouEntry(
                    iouId = "iou-mask-a11y-3",
                    counterpartyName = "Meera",
                    normalizedCounterpartyKey = "meera",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 50_000L,
                    settlementStatus = PassbookIouStatus.SETTLED,
                    updatedAtEpochMillis = 1_000L,
                )
            val settledLink =
                PassbookIouSettlementLink(
                    settlementId = "s-mask-a11y-3",
                    iouId = "iou-mask-a11y-3",
                    amountPaise = 50_000L,
                    settledAtEpochMillis = 1_500L,
                )
            val counterparty =
                PassbookIouCalculator
                    .evaluateLedger(
                        entries = listOf(openLentWithDue, openBorrowedNoDue, settledLentNoDue),
                        settlementLinks = listOf(settledLink),
                    ).counterparties
                    .first()

            composeRule.setContent {
                MySmsTheme {
                    PassbookIouCounterpartySheet(
                        counterparty = counterparty,
                        hideBalances = true,
                        onDismiss = {},
                        onEditEntry = {},
                        onOpenSettlement = {},
                    )
                }
            }

            val edit1 = contentDescriptionOf(PassbookIouTestTags.editButton("iou-mask-a11y-1"))
            val edit2 = contentDescriptionOf(PassbookIouTestTags.editButton("iou-mask-a11y-2"))
            val edit3 = contentDescriptionOf(PassbookIouTestTags.editButton("iou-mask-a11y-3"))
            val settle1 = contentDescriptionOf(PassbookIouTestTags.settleButton("iou-mask-a11y-1"))
            val settle2 = contentDescriptionOf(PassbookIouTestTags.settleButton("iou-mask-a11y-2"))
            val history3 = contentDescriptionOf(PassbookIouTestTags.viewHistoryButton("iou-mask-a11y-3"))

            assertEquals(3, setOf(edit1, edit2, edit3).size)
            assertEquals(2, setOf(settle1, settle2).size)
            assertTrue("Settle 1 must start with visible label 'Settle': $settle1", settle1.startsWith("Settle"))
            assertTrue("Settle 2 must start with visible label 'Settle': $settle2", settle2.startsWith("Settle"))
            assertTrue(
                "History 3 must start with visible label 'View settlement history': $history3",
                history3.startsWith("View settlement history"),
            )

            listOf(edit1, edit2, edit3, settle1, settle2, history3).forEach { cd ->
                assertFalse("Masked label must not leak 800: $cd", cd.contains("800"))
                assertFalse("Masked label must not leak 400: $cd", cd.contains("400"))
                assertFalse("Masked label must not leak 500: $cd", cd.contains("500"))
                assertFalse("Masked label must not leak currency symbol: $cd", cd.contains("₹"))
                assertTrue("Masked label must include hidden-amount placeholder: $cd", cd.contains("hidden", ignoreCase = true))
            }

            listOf(
                PassbookIouTestTags.editButton("iou-mask-a11y-1"),
                PassbookIouTestTags.editButton("iou-mask-a11y-2"),
                PassbookIouTestTags.editButton("iou-mask-a11y-3"),
                PassbookIouTestTags.settleButton("iou-mask-a11y-1"),
                PassbookIouTestTags.settleButton("iou-mask-a11y-2"),
                PassbookIouTestTags.viewHistoryButton("iou-mask-a11y-3"),
            ).map { tag -> composeRule.onNodeWithTag(tag).fetchSemanticsNode() }
                .let(::assertVoiceLabelAndToggleSemantics)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `PassbookIouSettlementSheet announces empty repayment transaction picker with polite live region`() {
        val openEntry =
            PassbookIouEntry(
                iouId = "iou-empty-tx-1",
                counterpartyName = "Aarav",
                normalizedCounterpartyKey = "aarav",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 90_000L,
            )
        val entrySummary = PassbookIouCalculator.evaluateEntry(openEntry, emptyList())

        composeRule.setContent {
            MySmsTheme {
                PassbookIouSettlementSheet(
                    entrySummary = entrySummary,
                    candidateTransactions = emptyList(),
                    hideBalances = false,
                    onDismiss = {},
                    onRecordSettlement = { _, _, _, _ -> },
                    onDeleteSettlement = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookIouTestTags.SETTLEMENT_MODE_TX).performClick()
        composeRule.waitForIdle()

        val emptyNoticeNode =
            composeRule
                .onNodeWithText("No recent transactions available to link. Use Cash settlement instead.")
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(
            LiveRegionMode.Polite,
            emptyNoticeNode.config.getOrNull(SemanticsProperties.LiveRegion),
        )
    }

    @Test
    fun `PassbookTransactionIouSection marks section title with heading semantics`() {
        composeRule.setContent {
            MySmsTheme {
                PassbookTransactionIouSection(
                    linkedIouSummaries = emptyList(),
                    isEffectivelyMasked = false,
                    onMarkOrEditIou = {},
                )
            }
        }

        val headingNode =
            composeRule
                .onNodeWithText("IOU (Lent or Borrowed)")
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertTrue(
            "Section title must expose heading semantics",
            SemanticsProperties.Heading in headingNode.config,
        )
    }

    @Test
    fun `settleAllForCounterparty settles all open entries atomically in memory and Room`() =
        runTest {
            val memStore = InMemoryPassbookIouStore()
            val lent = memStore.createEntry("Rahul", PassbookIouDirection.LENT, 100_000L)!!
            val borrowed = memStore.createEntry("Rahul", PassbookIouDirection.BORROWED, 40_000L)!!
            val other = memStore.createEntry("Priya", PassbookIouDirection.LENT, 50_000L)!!
            memStore.recordSettlement(iouId = lent.iouId, amountPaise = 25_000L)

            val createdLinks = memStore.settleAllForCounterparty("rahul", "INR", note = "Settled up")
            assertEquals(2, createdLinks.size)
            assertEquals(setOf(75_000L, 40_000L), createdLinks.map { it.amountPaise }.toSet())
            assertEquals(
                PassbookIouStatus.SETTLED,
                memStore.entries.value
                    .first { it.iouId == lent.iouId }
                    .settlementStatus,
            )
            assertEquals(
                PassbookIouStatus.SETTLED,
                memStore.entries.value
                    .first { it.iouId == borrowed.iouId }
                    .settlementStatus,
            )
            assertEquals(
                PassbookIouStatus.OPEN,
                memStore.entries.value
                    .first { it.iouId == other.iouId }
                    .settlementStatus,
            )
            assertTrue(memStore.settleAllForCounterparty("rahul", "INR").isEmpty())

            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val roomStore = RoomPassbookIouStore(dao = db.passbookIouDao())
                val r1 = roomStore.createEntry("Meera", PassbookIouDirection.LENT, 80_000L)!!
                val r2 = roomStore.createEntry("Meera", PassbookIouDirection.BORROWED, 20_000L)!!
                val roomLinks = roomStore.settleAllForCounterparty("meera", "INR")
                roomStore.awaitPendingWrites()
                assertEquals(2, roomLinks.size)
                val persistedEntries = db.passbookIouDao().getAllEntriesSnapshot().associateBy { it.iouId }
                assertEquals("SETTLED", persistedEntries[r1.iouId]?.settlementStatus)
                assertEquals("SETTLED", persistedEntries[r2.iouId]?.settlementStatus)
                assertEquals(2, db.passbookIouDao().getAllSettlementLinksSnapshot().size)
            } finally {
                db.close()
            }
        }

    @Test
    fun `PassbookViewModel settleAllCounterpartyIous rejects when finance lock is active and syncs when unlocked`() {
        val iouStore = InMemoryPassbookIouStore()
        val authManager =
            FinanceAuthSessionManager().apply {
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            }
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = 1_796_000_000_000L,
                iouStore = iouStore,
                financeAuthSessionManager = authManager,
            )
        iouStore.createEntry("Karan", PassbookIouDirection.LENT, 60_000L)
        iouStore.createEntry("Karan", PassbookIouDirection.LENT, 40_000L)

        assertTrue(vm.settleAllCounterpartyIous("karan", "INR").isEmpty())
        assertEquals(2, iouStore.entries.value.count { it.settlementStatus == PassbookIouStatus.OPEN })

        authManager.unlockWithBiometricSuccess()
        authManager.setFinanceLockEnabled(enabled = false)
        ShadowLooper.idleMainLooper()
        val settled = vm.settleAllCounterpartyIous("karan", "INR")
        assertEquals(2, settled.size)
        assertEquals(0, vm.uiState.value.iouLedgerSummary.openCounterpartyCount)
        assertEquals(1, vm.uiState.value.iouLedgerSummary.settledCounterpartyCount)
    }

    @Test
    fun `PassbookIouTextFormatter builds redacted SMS reminders and plain-text summaries`() {
        val entries =
            listOf(
                PassbookIouEntry(
                    iouId = "iou-fmt-1",
                    counterpartyName = "Rahul Acct 123456789012",
                    normalizedCounterpartyKey = "rahul",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 150_000L,
                    currencyCode = "INR",
                    note = "Dinner split from 987654321098",
                    splitMode = PassbookSplitMode.EQUAL,
                ),
            )
        val summary = PassbookIouCalculator.evaluateLedger(entries, emptyList())
        val counterparty = summary.counterparties.single()

        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val smsDraft = PassbookIouTextFormatter.formatCounterpartyReminderSms(resources, counterparty)
        assertTrue(smsDraft.contains("₹1,500"))
        assertFalse(smsDraft.contains("123456789012"))

        val counterpartyText = PassbookIouTextFormatter.formatCounterpartySummaryText(resources, counterparty)
        assertTrue(counterpartyText.contains("₹1,500"))
        assertFalse(counterpartyText.contains("123456789012"))
        assertFalse(counterpartyText.contains("987654321098"))

        val splitText =
            PassbookIouTextFormatter.formatBillSplitSummaryText(
                resources = resources,
                merchantName = "Cafe 112233445566",
                totalAmountPaise = 300_000L,
                currencyCode = "INR",
                summaries = counterparty.entries,
            )
        assertTrue(splitText.contains("₹3,000"))
        assertTrue(splitText.contains("₹1,500"))
        assertFalse(splitText.contains("112233445566"))
        assertFalse(splitText.contains("123456789012"))
        assertFalse(splitText.contains("987654321098"))
    }

    private fun contentDescriptionOf(testTag: String): String =
        composeRule
            .onNodeWithTag(testTag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.joinToString(separator = " ")
            .orEmpty()
}
