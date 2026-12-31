package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
@Suppress("LongMethod")
class WaveN1052PassbookBillSplitReliabilityAndReconciliationTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `SplitBillSheet keeps draft open and renders inline error on Invalid and BlockedBySettlements without leaking amounts`() {
        val dinnerTxn = sampleDebitTransaction()
        val aaravEntry =
            PassbookIouEntry(
                iouId = "iou-aarav",
                counterpartyName = "Aarav",
                normalizedCounterpartyKey = "aarav",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 60_000L,
                sourceTransactionId = dinnerTxn.id,
                splitGroupId = "split-1",
                splitMode = PassbookSplitMode.EQUAL,
                updatedAtEpochMillis = 1_000L,
            )
        var saveResult: PassbookSplitBatchSaveResult = PassbookSplitBatchSaveResult.Invalid
        var clearResult: PassbookSplitBatchSaveResult =
            PassbookSplitBatchSaveResult.BlockedBySettlements(listOf(aaravEntry))
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookSplitBillSheet(
                    transaction = dinnerTxn,
                    existingLinkedIous =
                        listOf(
                            PassbookIouEntrySummary(
                                entry = aaravEntry,
                                principalPaise = aaravEntry.principalAmountPaise,
                                settledPaise = 10_000L,
                                remainingPaise = 50_000L,
                                effectiveStatus = PassbookIouStatus.OPEN,
                                settlements =
                                    listOf(
                                        PassbookIouSettlementLink(
                                            settlementId = "set-1",
                                            iouId = "iou-aarav",
                                            amountPaise = 10_000L,
                                            settledAtEpochMillis = 2_000L,
                                        ),
                                    ),
                            ),
                        ),
                    existingCounterpartyNames = listOf("Aarav", "Diya"),
                    hideBalances = true,
                    onDismiss = { dismissCount++ },
                    onSaveSplit = { _, _, _, _ -> saveResult },
                    onClearSplit = { clearResult },
                )
            }
        }
        composeRule.waitForIdle()

        // Edit note so we can verify draft preservation across failed saves.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.NOTE_INPUT).performScrollTo().performTextInput("Team dinner")
        composeRule.waitForIdle()

        // 1. Save returns Invalid -> sheet stays open, draft preserved, inline error rendered with no leaked amounts.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(0, dismissCount)
        val invalidErrorNode =
            composeRule
                .onNodeWithTag(PassbookSplitBillTestTags.PERSISTENCE_ERROR)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val invalidText = nodeJoinedText(invalidErrorNode)
        assertTrue(invalidText.contains("Could not save bill split"))
        assertFalse(invalidText.contains("600"))
        assertFalse(invalidText.contains("1,200"))
        composeRule
            .onNodeWithTag(PassbookSplitBillTestTags.NOTE_INPUT)
            .performScrollTo()
            .assertTextContains("Team dinner", substring = true)

        // 2. Save returns BlockedBySettlements -> names blocked participant, no leaked amounts.
        saveResult = PassbookSplitBatchSaveResult.BlockedBySettlements(listOf(aaravEntry))
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        val blockedSaveText =
            nodeJoinedText(
                composeRule
                    .onNodeWithTag(PassbookSplitBillTestTags.PERSISTENCE_ERROR)
                    .performScrollTo()
                    .assertIsDisplayed()
                    .fetchSemanticsNode(),
            )
        assertTrue(blockedSaveText.contains("Aarav"))
        assertTrue(blockedSaveText.contains("recorded repayments"))
        assertFalse(blockedSaveText.contains("600"))

        // 3. Clear returns BlockedBySettlements -> sheet stays open and displays clear-blocked error.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(0, dismissCount)
        val blockedClearText =
            nodeJoinedText(
                composeRule
                    .onNodeWithTag(PassbookSplitBillTestTags.PERSISTENCE_ERROR)
                    .performScrollTo()
                    .assertIsDisplayed()
                    .fetchSemanticsNode(),
            )
        assertTrue(blockedClearText.contains("Cannot clear yet"))
        assertTrue(blockedClearText.contains("Aarav"))

        // 4. Editing a field clears the stale persistence error banner.
        clearResult = PassbookSplitBatchSaveResult.Invalid
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.NOTE_INPUT).performScrollTo().performTextInput("!")
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(PassbookSplitBillTestTags.PERSISTENCE_ERROR).assertCountEquals(0)
    }

    @Test
    fun `SplitBillSheet dismisses immediately when clean and prompts discard confirmation when dirty`() {
        val dinnerTxn = sampleDebitTransaction()
        var dismissCount = 0
        var saveCount = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookSplitBillSheet(
                    transaction = dinnerTxn,
                    existingLinkedIous = emptyList(),
                    existingCounterpartyNames = listOf("Aarav"),
                    hideBalances = false,
                    onDismiss = { dismissCount++ },
                    onSaveSplit = { _, _, _, _ ->
                        saveCount++
                        PassbookSplitBatchSaveResult.Saved(splitGroupId = "split-1", entries = emptyList())
                    },
                    onClearSplit = { PassbookSplitBatchSaveResult.Cleared },
                )
            }
        }
        composeRule.waitForIdle()

        // Clean Cancel dismisses immediately with no dialog.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onAllNodesWithTag(PassbookSplitBillTestTags.UNSAVED_CHANGES_DIALOG).assertCountEquals(0)

        // Dirty draft (invalid: note typed, participant name still blank) -> dialog opens with Save disabled.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.NOTE_INPUT).performScrollTo().performTextInput("Goa")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookSplitBillTestTags.UNSAVED_CHANGES_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.UNSAVED_VALIDATION_ISSUES).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.UNSAVED_SAVE_BUTTON).assertIsNotEnabled()

        // Keep editing closes dialog and preserves draft.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.UNSAVED_KEEP_EDITING_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
        composeRule.onAllNodesWithTag(PassbookSplitBillTestTags.UNSAVED_CHANGES_DIALOG).assertCountEquals(0)

        // Fill participant name so draft becomes valid -> Save in dialog is enabled and triggers save.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantNameInput(0)).performScrollTo().performTextInput("Aarav")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(PassbookSplitBillTestTags.UNSAVED_VALIDATION_ISSUES).assertCountEquals(0)
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.UNSAVED_SAVE_BUTTON).assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(1, saveCount)

        // Discard dismisses the sheet.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.UNSAVED_DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissCount)
    }

    @Test
    fun `SplitBillSheet seeds EXACT, SHARES, and PERCENTAGE modes cleanly when participant names are blank`() {
        val dinnerTxn = sampleDebitTransaction() // ₹1,200.00 (120_000 paise)

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookSplitBillSheet(
                    transaction = dinnerTxn,
                    existingLinkedIous = emptyList(),
                    existingCounterpartyNames = emptyList(),
                    hideBalances = false,
                    onDismiss = {},
                    onSaveSplit = { _, _, _, _ ->
                        PassbookSplitBatchSaveResult.Saved(splitGroupId = "split-1", entries = emptyList())
                    },
                    onClearSplit = { PassbookSplitBatchSaveResult.Cleared },
                )
            }
        }
        composeRule.waitForIdle()

        // Add a second unnamed friend -> 3 people total (You + Person 1 + Person 2), all names blank.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.ADD_PERSON_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        // Switch EQUAL -> EXACT: seeds 400, 400, 400.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.MODE_EXACT).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SELF_VALUE_INPUT).performScrollTo().assertTextContains("400", substring = true)
        composeRule
            .onNodeWithTag(
                PassbookSplitBillTestTags.participantValueInput(0),
            ).performScrollTo()
            .assertTextContains("400", substring = true)
        composeRule
            .onNodeWithTag(
                PassbookSplitBillTestTags.participantValueInput(1),
            ).performScrollTo()
            .assertTextContains("400", substring = true)

        // Edit exact amounts to 200, 400, 600 (names still blank!) and switch to SHARES -> seeds 1, 2, 3.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SELF_VALUE_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SELF_VALUE_INPUT).performScrollTo().performTextInput("200")
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(1)).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(1)).performScrollTo().performTextInput("600")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookSplitBillTestTags.MODE_SHARES).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SELF_VALUE_INPUT).performScrollTo().assertTextContains("1", substring = true)
        composeRule
            .onNodeWithTag(
                PassbookSplitBillTestTags.participantValueInput(0),
            ).performScrollTo()
            .assertTextContains("2", substring = true)
        composeRule
            .onNodeWithTag(
                PassbookSplitBillTestTags.participantValueInput(1),
            ).performScrollTo()
            .assertTextContains("3", substring = true)

        // Switch SHARES -> PERCENTAGE (names still blank!) -> seeds 16.67, 33.33, 50.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.MODE_PERCENTAGE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(
                PassbookSplitBillTestTags.SELF_VALUE_INPUT,
            ).performScrollTo()
            .assertTextContains("16.67", substring = true)
        composeRule
            .onNodeWithTag(
                PassbookSplitBillTestTags.participantValueInput(0),
            ).performScrollTo()
            .assertTextContains("33.33", substring = true)
        composeRule
            .onNodeWithTag(
                PassbookSplitBillTestTags.participantValueInput(1),
            ).performScrollTo()
            .assertTextContains("50", substring = true)
    }

    @Test
    fun `PassbookScreen hides Split bill on credit transactions, keeps sheet open on failure, and shows category-split snackbar on save`() {
        val creditTxn = sampleCreditTransaction()
        val debitTxn = sampleDebitTransaction()
        val borrowedCreditIou =
            PassbookIouEntry(
                iouId = "iou-credit-borrowed",
                counterpartyName = "Rohan",
                normalizedCounterpartyKey = "rohan",
                direction = PassbookIouDirection.BORROWED,
                principalAmountPaise = creditTxn.amountPaise,
                sourceTransactionId = creditTxn.id,
                updatedAtEpochMillis = 1_000L,
            )
        val food = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val shopping = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)
        val emptyState = PassbookUiState.empty()
        val baseState =
            emptyState.copy(
                isLoading = false,
                summary =
                    emptyState.summary.copy(
                        monthLabel = "Dec 2026",
                        settledActivity = listOf(debitTxn, creditTxn),
                        allTransactions = listOf(debitTxn, creditTxn),
                    ),
                iouEntries = listOf(borrowedCreditIou),
                transactionAnnotations =
                    mapOf(
                        debitTxn.id to
                            TransactionAnnotation(
                                transactionId = debitTxn.id,
                                categorySplits =
                                    listOf(
                                        TransactionCategorySplit(categoryKey = food, amountPaise = 80_000L),
                                        TransactionCategorySplit(categoryKey = shopping, amountPaise = 40_000L),
                                    ),
                            ),
                    ),
            )
        var selectedTxId by mutableStateOf<String?>(creditTxn.id)
        var nextSaveResult: PassbookSplitBatchSaveResult = PassbookSplitBatchSaveResult.Invalid

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = baseState.copy(selectedTransactionId = selectedTxId),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { selectedTxId = it },
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onSaveTransactionBillSplit = { _, _, _, _, _, _, _ -> nextSaveResult },
                    onClearTransactionBillSplit = { _, _ -> PassbookSplitBatchSaveResult.Cleared },
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Credit transaction (even with More details expanded and linked BORROWED IOU) MUST NOT show Split bill button.
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(PassbookSplitBillTestTags.DETAIL_SPLIT_BILL_BUTTON).assertCountEquals(0)

        // 2. Switch to debit transaction -> expand More details, Split bill button is visible; open sheet.
        selectedTxId = debitTxn.id
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.DETAIL_SPLIT_BILL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantNameInput(0)).performScrollTo().performTextInput("Aarav")
        composeRule.waitForIdle()

        // 3. Save returns Invalid -> sheet stays open, inline error shown, NO success snackbar.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.PERSISTENCE_ERROR).performScrollTo().assertIsDisplayed()

        // 4. Save returns Saved -> sheet dismisses and category-split rescaled snackbar is shown.
        nextSaveResult =
            PassbookSplitBatchSaveResult.Saved(
                splitGroupId = "split-1",
                entries =
                    listOf(
                        PassbookIouEntry(
                            iouId = "iou-aarav",
                            counterpartyName = "Aarav",
                            normalizedCounterpartyKey = "aarav",
                            direction = PassbookIouDirection.LENT,
                            principalAmountPaise = 60_000L,
                            sourceTransactionId = debitTxn.id,
                            splitGroupId = "split-1",
                            splitMode = PassbookSplitMode.EQUAL,
                            updatedAtEpochMillis = 2_000L,
                        ),
                    ),
            )
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onAllNodesWithTag(PassbookSplitBillTestTags.SHEET).assertCountEquals(0)
        composeRule.onNodeWithText("Category splits adjusted to your share", substring = true).assertIsDisplayed()
    }

    @Test
    fun `room and in-memory IOU stores isolate BORROWED IOUs on save and clear and reject BORROWED IOU IDs`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                var memNow = 1_796_100_000_000L
                var memSeq = 0
                val inMemory =
                    InMemoryPassbookIouStore(
                        clockMillis = {
                            memNow += 1_000L
                            memNow
                        },
                        idGenerator = { "mem-${++memSeq}" },
                    )
                var roomNow = 1_796_100_000_000L
                var roomSeq = 0
                val roomStore =
                    RoomPassbookIouStore(
                        dao = db.passbookIouDao(),
                        ioDispatcher = Dispatchers.Unconfined,
                        clockMillis = {
                            roomNow += 1_000L
                            roomNow
                        },
                        idGenerator = { "room-${++roomSeq}" },
                    )

                listOf(inMemory, roomStore).forEach { store ->
                    val borrowed =
                        requireNotNull(
                            store.createEntry(
                                counterpartyName = "Meera",
                                direction = PassbookIouDirection.BORROWED,
                                principalAmountPaise = 50_000L,
                                currencyCode = "INR",
                                sourceTransactionId = "TXN-SHARED",
                                note = "Borrowed obligation",
                            ),
                        )
                    val borrowedSettlement =
                        requireNotNull(
                            store.recordSettlement(
                                iouId = borrowed.iouId,
                                amountPaise = 10_000L,
                                note = "Partial repayment",
                            ),
                        )

                    // Attempting to reference the BORROWED IOU ID in a bill split MUST fail with Invalid.
                    val rejected =
                        store.saveSplitBatch(
                            sourceTransactionId = "TXN-SHARED",
                            splitMode = PassbookSplitMode.EXACT,
                            currencyCode = "INR",
                            participants =
                                listOf(
                                    PassbookSplitBatchParticipant(
                                        existingIouId = borrowed.iouId,
                                        counterpartyName = "Meera",
                                        amountPaise = 50_000L,
                                    ),
                                ),
                        )
                    assertEquals(PassbookSplitBatchSaveResult.Invalid, rejected)
                    assertEquals(
                        PassbookIouDirection.BORROWED,
                        store.entries.value
                            .first { it.iouId == borrowed.iouId }
                            .direction,
                    )

                    // Saving a LENT bill split on the same transaction preserves the BORROWED IOU and its settlement.
                    val saved =
                        store.saveSplitBatch(
                            sourceTransactionId = "TXN-SHARED",
                            splitMode = PassbookSplitMode.EQUAL,
                            currencyCode = "INR",
                            participants =
                                listOf(
                                    PassbookSplitBatchParticipant(counterpartyName = "Aarav", amountPaise = 30_000L),
                                    PassbookSplitBatchParticipant(counterpartyName = "Diya", amountPaise = 30_000L),
                                ),
                        )
                    assertTrue(saved is PassbookSplitBatchSaveResult.Saved)
                    assertEquals(3, store.entries.value.size)
                    val preservedBorrowed = store.entries.value.firstOrNull { it.iouId == borrowed.iouId }
                    assertNotNull(preservedBorrowed)
                    assertEquals(PassbookIouDirection.BORROWED, preservedBorrowed?.direction)
                    assertTrue(store.settlementLinks.value.any { it.settlementId == borrowedSettlement.settlementId })

                    // Clearing the bill split removes only LENT IOUs and leaves the BORROWED IOU + settlement intact.
                    val cleared = store.clearSplitBatch(sourceTransactionId = "TXN-SHARED")
                    assertEquals(PassbookSplitBatchSaveResult.Cleared, cleared)
                    assertEquals(listOf(borrowed.iouId), store.entries.value.map { it.iouId })
                    assertEquals(
                        PassbookIouDirection.BORROWED,
                        store.entries.value
                            .single()
                            .direction,
                    )
                    assertEquals(listOf(borrowedSettlement.settlementId), store.settlementLinks.value.map { it.settlementId })
                }
                roomStore.awaitPendingWrites()
            } finally {
                db.close()
            }
        }

    @Test
    fun `PassbookViewModel reconciles categorySplits with refunds on bill split save and clear`() =
        runTest {
            val referenceMillis =
                LocalDate
                    .of(2026, 12, 15)
                    .atTime(12, 0)
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            val metadataStore = InMemoryPassbookLocalMetadataStore()
            val iouStore = InMemoryPassbookIouStore()
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = referenceMillis,
                    engine = PassbookLedgerEngine(),
                    financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                    localMetadataStore = metadataStore,
                    iouStore = iouStore,
                )
            runBlocking {
                vm.ingestMessages(
                    messages =
                        listOf(
                            PassbookSmsRecord(
                                smsId = "SMS-DEBIT-1",
                                senderAddress = "VM-HDFCBK",
                                body = "Rs 1200.00 debited from A/c XX4321 at URBAN BISTRO on 15-12-2026 via UPI.",
                                timestampEpochMillis = referenceMillis - 60_000L,
                            ),
                            PassbookSmsRecord(
                                smsId = "SMS-REFUND-1",
                                senderAddress = "VM-HDFCBK",
                                body = "Rs 200.00 credited to A/c XX4321 from URBAN BISTRO REFUND on 15-12-2026 via UPI.",
                                timestampEpochMillis = referenceMillis - 30_000L,
                            ),
                        ),
                    referenceTimeMillis = referenceMillis,
                    monthLabelOverride = "Dec 2026",
                )
            }
            val debitTxn =
                vm.uiState.value.summary.allTransactions
                    .first { it.direction == TransactionDirection.DEBIT }
            val refundTxn =
                vm.uiState.value.summary.allTransactions
                    .first { it.direction == TransactionDirection.CREDIT }

            // Link ₹200 refund -> effective spend is ₹1,000 (100_000 paise), split 60/40 across Food and Shopping.
            vm.linkRefund(
                debitTransactionId = debitTxn.id,
                refundTransactionId = refundTxn.id,
                appliedAmountPaise = 20_000L,
            )
            val food = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
            val shopping = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)
            vm.setTransactionAnnotation(
                transactionId = debitTxn.id,
                note = "Team meal",
                tags = listOf("work"),
                excludedFromSpend = false,
                personalSharePaise = null,
                categorySplits =
                    listOf(
                        TransactionCategorySplit(categoryKey = food, amountPaise = 60_000L),
                        TransactionCategorySplit(categoryKey = shopping, amountPaise = 40_000L),
                    ),
            )

            // Save bill split: friends owe ₹600 -> personalSharePaise = ₹600, minus ₹200 refund = ₹400 effective spend.
            val saved =
                vm.saveTransactionBillSplit(
                    transactionId = debitTxn.id,
                    transactionAmountPaise = debitTxn.amountPaise,
                    splitMode = PassbookSplitMode.EQUAL,
                    currencyCode = debitTxn.currencyCode,
                    participants =
                        listOf(
                            PassbookSplitBatchParticipant(counterpartyName = "Aarav", amountPaise = 60_000L),
                        ),
                )
            assertTrue(saved is PassbookSplitBatchSaveResult.Saved)
            val afterSaveAnnotation = requireNotNull(metadataStore.annotations.value[debitTxn.id])
            assertEquals(60_000L, afterSaveAnnotation.personalSharePaise)
            assertEquals(listOf(24_000L, 16_000L), afterSaveAnnotation.categorySplits.map { it.amountPaise })
            assertEquals(40_000L, afterSaveAnnotation.categorySplits.sumOf { it.amountPaise })

            // Clear bill split -> personalSharePaise = null, effective spend restores to ₹1,000 (₹1,200 - ₹200 refund).
            val cleared = vm.clearTransactionBillSplit(transactionId = debitTxn.id)
            assertEquals(PassbookSplitBatchSaveResult.Cleared, cleared)
            val afterClearAnnotation = requireNotNull(metadataStore.annotations.value[debitTxn.id])
            assertNull(afterClearAnnotation.personalSharePaise)
            assertEquals(listOf(60_000L, 40_000L), afterClearAnnotation.categorySplits.map { it.amountPaise })
            assertEquals(100_000L, afterClearAnnotation.categorySplits.sumOf { it.amountPaise })

            // Save 100% friend split (selfShare = 0) -> excluded from spend and categorySplits cleared cleanly.
            val zeroSelf =
                vm.saveTransactionBillSplit(
                    transactionId = debitTxn.id,
                    transactionAmountPaise = debitTxn.amountPaise,
                    splitMode = PassbookSplitMode.EXACT,
                    currencyCode = debitTxn.currencyCode,
                    participants =
                        listOf(
                            PassbookSplitBatchParticipant(counterpartyName = "Aarav", amountPaise = 120_000L),
                        ),
                )
            assertTrue(zeroSelf is PassbookSplitBatchSaveResult.Saved)
            val afterZeroAnnotation = requireNotNull(metadataStore.annotations.value[debitTxn.id])
            assertTrue(afterZeroAnnotation.excludedFromSpend)
            assertTrue(afterZeroAnnotation.categorySplits.isEmpty())
        }

    private fun sampleDebitTransaction(): FinancialTransaction =
        FinancialTransaction(
            id = "TXN-DINNER-1200",
            sourceSmsId = "SMS-501",
            merchantRaw = "Urban Bistro",
            merchantDisplayName = "Urban Bistro",
            merchantNormalized = "urban bistro",
            amountPaise = 120_000L,
            currencyCode = "INR",
            direction = TransactionDirection.DEBIT,
            state = FinancialTransactionState.POSTED_EXPENSE,
            accountId = "acct-hdfc-4321",
            accountKind = AccountKind.BANK_ACCOUNT,
            institution = "HDFC Bank",
            last4 = "4321",
            paymentRail = PaymentRail.UPI,
            occurredAtEpochMillis = 1_796_000_000_000L,
        )

    private fun sampleCreditTransaction(): FinancialTransaction =
        FinancialTransaction(
            id = "TXN-CREDIT-500",
            sourceSmsId = "SMS-502",
            merchantRaw = "Rohan UPI",
            merchantDisplayName = "Rohan UPI",
            merchantNormalized = "rohan upi",
            amountPaise = 50_000L,
            currencyCode = "INR",
            direction = TransactionDirection.CREDIT,
            state = FinancialTransactionState.POSTED_EXPENSE,
            accountId = "acct-hdfc-4321",
            accountKind = AccountKind.BANK_ACCOUNT,
            institution = "HDFC Bank",
            last4 = "4321",
            paymentRail = PaymentRail.UPI,
            occurredAtEpochMillis = 1_796_000_000_500L,
        )
}

private fun nodeJoinedText(node: SemanticsNode): String =
    node.config
        .getOrNull(SemanticsProperties.Text)
        .orEmpty()
        .joinToString(" ") { it.text }
