package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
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
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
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
class WaveN892PassbookBillSplitUiAndStoreTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `room and in-memory stores save, update, protect settled participants, and clear split batches atomically`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                var now = 1_796_100_000_000L
                var idSeq = 0
                val inMemory =
                    InMemoryPassbookIouStore(
                        clockMillis = {
                            now += 1_000L
                            now
                        },
                        idGenerator = { "mem-${++idSeq}" },
                    )
                var roomNow = 1_796_100_000_000L
                var roomIdSeq = 0
                val roomStore =
                    RoomPassbookIouStore(
                        dao = db.passbookIouDao(),
                        ioDispatcher = Dispatchers.Unconfined,
                        clockMillis = {
                            roomNow += 1_000L
                            roomNow
                        },
                        idGenerator = { "room-${++roomIdSeq}" },
                    )

                listOf(inMemory, roomStore).forEach { store ->
                    val saved =
                        store.saveSplitBatch(
                            sourceTransactionId = "TXN-DINNER",
                            splitMode = PassbookSplitMode.EQUAL,
                            currencyCode = "INR",
                            participants =
                                listOf(
                                    PassbookSplitBatchParticipant(counterpartyName = "Aarav", amountPaise = 30_000L),
                                    PassbookSplitBatchParticipant(counterpartyName = "Diya", amountPaise = 30_000L),
                                    PassbookSplitBatchParticipant(counterpartyName = "Kabir", amountPaise = 30_000L),
                                ),
                            note = "Team dinner",
                        )
                    assertTrue(saved is PassbookSplitBatchSaveResult.Saved)
                    saved as PassbookSplitBatchSaveResult.Saved
                    assertEquals(3, saved.entries.size)
                    assertTrue(saved.entries.all { it.splitGroupId == saved.splitGroupId })
                    assertTrue(saved.entries.all { it.splitMode == PassbookSplitMode.EQUAL })
                    assertTrue(saved.entries.all { it.sourceTransactionId == "TXN-DINNER" })

                    // Record a partial repayment for Diya.
                    val diyaEntry = saved.entries.first { it.counterpartyName == "Diya" }
                    val aaravEntry = saved.entries.first { it.counterpartyName == "Aarav" }
                    val settlement =
                        store.recordSettlement(
                            iouId = diyaEntry.iouId,
                            amountPaise = 10_000L,
                            repaymentTransactionId = "TXN-REPAY-1",
                            note = "UPI partial",
                        )
                    assertNotNull(settlement)

                    // Update Aarav's amount while retaining Diya -> Diya's settlement link MUST survive.
                    val updated =
                        store.saveSplitBatch(
                            sourceTransactionId = "TXN-DINNER",
                            splitMode = PassbookSplitMode.EXACT,
                            currencyCode = "INR",
                            participants =
                                listOf(
                                    PassbookSplitBatchParticipant(
                                        existingIouId = aaravEntry.iouId,
                                        counterpartyName = "Aarav",
                                        amountPaise = 40_000L,
                                    ),
                                    PassbookSplitBatchParticipant(
                                        existingIouId = diyaEntry.iouId,
                                        counterpartyName = "Diya",
                                        amountPaise = 30_000L,
                                    ),
                                ),
                            note = "Team dinner updated",
                        )
                    assertTrue(updated is PassbookSplitBatchSaveResult.Saved)
                    updated as PassbookSplitBatchSaveResult.Saved
                    assertEquals(saved.splitGroupId, updated.splitGroupId)
                    assertEquals(2, store.entries.value.size)
                    assertEquals(1, store.settlementLinks.value.size)
                    assertEquals(
                        diyaEntry.iouId,
                        store.settlementLinks.value
                            .first()
                            .iouId,
                    )

                    // Attempting to drop Diya without explicit confirmation must be blocked.
                    val blocked =
                        store.saveSplitBatch(
                            sourceTransactionId = "TXN-DINNER",
                            splitMode = PassbookSplitMode.EXACT,
                            currencyCode = "INR",
                            participants =
                                listOf(
                                    PassbookSplitBatchParticipant(
                                        existingIouId = aaravEntry.iouId,
                                        counterpartyName = "Aarav",
                                        amountPaise = 50_000L,
                                    ),
                                ),
                        )
                    assertTrue(blocked is PassbookSplitBatchSaveResult.BlockedBySettlements)
                    blocked as PassbookSplitBatchSaveResult.BlockedBySettlements
                    assertEquals(listOf(diyaEntry.iouId), blocked.entriesWithSettlements.map { it.iouId })
                    assertEquals(2, store.entries.value.size)

                    // Attempting to clear the split without explicit confirmation must also be blocked.
                    val blockedClear = store.clearSplitBatch(sourceTransactionId = "TXN-DINNER")
                    assertTrue(blockedClear is PassbookSplitBatchSaveResult.BlockedBySettlements)

                    // Explicit confirmation clears the split and cascades its settlements cleanly.
                    val cleared =
                        store.clearSplitBatch(
                            sourceTransactionId = "TXN-DINNER",
                            allowDeleteSettledIouIds = setOf(diyaEntry.iouId),
                        )
                    assertTrue(cleared is PassbookSplitBatchSaveResult.Cleared)
                    assertTrue(store.entries.value.isEmpty())
                    assertTrue(store.settlementLinks.value.isEmpty())
                }
                roomStore.awaitPendingWrites()
            } finally {
                db.close()
            }
        }

    @Test
    fun `PassbookViewModel syncs personalSharePaise and monthly spend chart totals on split save and clear`() =
        runTest {
            val referenceDate = LocalDate.of(2026, 12, 15)
            val referenceMillis =
                referenceDate
                    .atTime(12, 0)
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            val iouStore = InMemoryPassbookIouStore()
            val metadataStore = InMemoryPassbookLocalMetadataStore()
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
                                smsId = "SMS-501",
                                senderAddress = "VM-HDFCBK",
                                body = "Rs 1200.00 debited from A/c XX4321 at URBAN BISTRO on 15-12-2026 via UPI.",
                                timestampEpochMillis = referenceMillis - 60_000L,
                            ),
                        ),
                    referenceTimeMillis = referenceMillis,
                    monthLabelOverride = "Dec 2026",
                )
            }

            val txn =
                vm.uiState.value.summary.allTransactions
                    .first { it.amountPaise == 120_000L }
            assertEquals(120_000L, vm.uiState.value.activePeriodNetSpendPaise)

            // Save 4-way equal split: ₹300 self + 3 friends x ₹300.
            val saved =
                vm.saveTransactionBillSplit(
                    transactionId = txn.id,
                    transactionAmountPaise = txn.amountPaise,
                    splitMode = PassbookSplitMode.EQUAL,
                    currencyCode = txn.currencyCode,
                    participants =
                        listOf(
                            PassbookSplitBatchParticipant(counterpartyName = "Aarav", amountPaise = 30_000L),
                            PassbookSplitBatchParticipant(counterpartyName = "Diya", amountPaise = 30_000L),
                            PassbookSplitBatchParticipant(counterpartyName = "Kabir", amountPaise = 30_000L),
                        ),
                    note = "Dinner split",
                )
            assertTrue(saved is PassbookSplitBatchSaveResult.Saved)
            assertEquals(30_000L, metadataStore.annotations.value[txn.id]?.personalSharePaise)
            assertFalse(metadataStore.annotations.value[txn.id]?.excludedFromSpend ?: false)
            assertEquals(30_000L, vm.uiState.value.activePeriodNetSpendPaise)
            assertEquals(
                30_000L,
                vm.uiState.value.activePeriodSpendChartBuckets
                    .sumOf { it.amountPaise },
            )
            assertEquals(
                3,
                vm.uiState.value.iouLedgerSummary.entriesBySourceTransactionId[txn.id]
                    ?.size,
            )

            // Save split where user paid 100% for friends (self share = 0) -> excluded from personal spend.
            val zeroSelf =
                vm.saveTransactionBillSplit(
                    transactionId = txn.id,
                    transactionAmountPaise = txn.amountPaise,
                    splitMode = PassbookSplitMode.EXACT,
                    currencyCode = txn.currencyCode,
                    participants =
                        listOf(
                            PassbookSplitBatchParticipant(counterpartyName = "Aarav", amountPaise = 70_000L),
                            PassbookSplitBatchParticipant(counterpartyName = "Diya", amountPaise = 50_000L),
                        ),
                )
            assertTrue(zeroSelf is PassbookSplitBatchSaveResult.Saved)
            assertTrue(metadataStore.annotations.value[txn.id]?.excludedFromSpend == true)
            assertNull(metadataStore.annotations.value[txn.id]?.personalSharePaise)
            assertEquals(0L, vm.uiState.value.activePeriodNetSpendPaise)

            // Clear split -> restores full ₹1,200 personal spend.
            val cleared = vm.clearTransactionBillSplit(transactionId = txn.id)
            assertTrue(cleared is PassbookSplitBatchSaveResult.Cleared)
            assertFalse(metadataStore.annotations.value[txn.id]?.excludedFromSpend ?: false)
            assertNull(metadataStore.annotations.value[txn.id]?.personalSharePaise)
            assertEquals(120_000L, vm.uiState.value.activePeriodNetSpendPaise)
            assertEquals(
                120_000L,
                vm.uiState.value.activePeriodSpendChartBuckets
                    .sumOf { it.amountPaise },
            )
            assertTrue(
                vm.uiState.value.iouLedgerSummary.entriesBySourceTransactionId[txn.id]
                    .isNullOrEmpty(),
            )
        }

    @Test
    fun `PassbookViewModel reconciles source spend on split IOU principal edit, delete, direction flip, and currency change`() =
        runTest {
            verifySplitIouSpendReconciliationOnEditDeleteFlipAndCurrencyChange()
        }

    @Test
    fun `PassbookViewModel preserves manual spend annotations when editing or deleting a non-split IOU`() =
        runTest {
            verifyNonSplitIouPreservesManualSpendAnnotations()
        }

    @Test
    fun `SplitBillSheet enforces FLAG_SECURE, supports offline autocomplete, and saves 4-way equal dinner split`() {
        val dinnerTxn = sampleDinnerTransaction()
        var savedMode: PassbookSplitMode? = null
        var savedParticipants: List<PassbookSplitBatchParticipant> = emptyList()

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookSplitBillSheet(
                    transaction = dinnerTxn,
                    existingLinkedIous = emptyList(),
                    existingCounterpartyNames = listOf("Aarav", "Diya", "Kabir"),
                    hideBalances = false,
                    onDismiss = {},
                    onSaveSplit = { mode, participants, _, _ ->
                        savedMode = mode
                        savedParticipants = participants
                        PassbookSplitBatchSaveResult.Saved(splitGroupId = "split-test", entries = emptyList())
                    },
                    onClearSplit = { PassbookSplitBatchSaveResult.Cleared },
                )
            }
        }
        composeRule.waitForIdle()

        // FLAG_SECURE must be active while the split bill sheet is mounted.
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SHEET).assertIsDisplayed()

        // Select "Aarav" via offline autocomplete chip for participant 0.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.autocompleteChip("aarav")).performScrollTo().performClick()
        composeRule.waitForIdle()

        // Add participant 1 ("Diya") and participant 2 ("Kabir").
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.ADD_PERSON_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantNameInput(1)).performScrollTo().performTextInput("Diya")

        composeRule.onNodeWithTag(PassbookSplitBillTestTags.ADD_PERSON_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantNameInput(2)).performScrollTo().performTextInput("Kabir")
        composeRule.waitForIdle()

        // Verify "Your share" preview reflects ₹300 (1,200 / 4).
        composeRule
            .onNodeWithTag(PassbookSplitBillTestTags.YOUR_SHARE_SUMMARY, useUnmergedTree = true)
            .performScrollTo()
            .assertTextContains("300", substring = true)

        composeRule
            .onNodeWithTag(PassbookSplitBillTestTags.SAVE_BUTTON)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(PassbookSplitMode.EQUAL, savedMode)
        assertEquals(3, savedParticipants.size)
        assertEquals(listOf("Aarav", "Diya", "Kabir"), savedParticipants.map { it.counterpartyName })
        assertEquals(listOf(30_000L, 30_000L, 30_000L), savedParticipants.map { it.amountPaise })
    }

    @Test
    fun `reopening SplitBillSheet restores saved percentage mode, shows settlement badge, and confirms settled removal`() {
        val dinnerTxn = sampleDinnerTransaction()
        val aaravEntry =
            PassbookIouEntry(
                iouId = "iou-aarav",
                counterpartyName = "Aarav",
                normalizedCounterpartyKey = "aarav",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 60_000L, // 50%
                sourceTransactionId = dinnerTxn.id,
                splitGroupId = "split-1",
                splitMode = PassbookSplitMode.PERCENTAGE,
                updatedAtEpochMillis = 1_000L,
            )
        val diyaEntry =
            PassbookIouEntry(
                iouId = "iou-diya",
                counterpartyName = "Diya",
                normalizedCounterpartyKey = "diya",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 30_000L, // 25%
                sourceTransactionId = dinnerTxn.id,
                splitGroupId = "split-1",
                splitMode = PassbookSplitMode.PERCENTAGE,
                updatedAtEpochMillis = 1_001L,
            )
        val existingSummaries =
            listOf(
                PassbookIouEntrySummary(
                    entry = aaravEntry,
                    principalPaise = aaravEntry.principalAmountPaise,
                    settledPaise = 20_000L,
                    remainingPaise = 40_000L,
                    effectiveStatus = PassbookIouStatus.OPEN,
                    settlements =
                        listOf(
                            PassbookIouSettlementLink(
                                settlementId = "set-1",
                                iouId = "iou-aarav",
                                amountPaise = 20_000L,
                                settledAtEpochMillis = 2_000L,
                            ),
                        ),
                ),
                PassbookIouEntrySummary(
                    entry = diyaEntry,
                    principalPaise = diyaEntry.principalAmountPaise,
                    settledPaise = 0L,
                    remainingPaise = 30_000L,
                    effectiveStatus = PassbookIouStatus.OPEN,
                    settlements = emptyList(),
                ),
            )

        var confirmedDeleteIds: Set<String> = emptySet()
        var savedParticipants: List<PassbookSplitBatchParticipant> = emptyList()

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookSplitBillSheet(
                    transaction = dinnerTxn,
                    existingLinkedIous = existingSummaries,
                    existingCounterpartyNames = listOf("Aarav", "Diya"),
                    hideBalances = false,
                    onDismiss = {},
                    onSaveSplit = { _, participants, _, allowDeleteIds ->
                        savedParticipants = participants
                        confirmedDeleteIds = allowDeleteIds
                        PassbookSplitBatchSaveResult.Saved(splitGroupId = "split-1", entries = emptyList())
                    },
                    onClearSplit = { PassbookSplitBatchSaveResult.Cleared },
                )
            }
        }
        composeRule.waitForIdle()

        // Percentage inputs are shown (proving saved PERCENTAGE mode was restored) and Aarav shows settlement badge.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(0)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantSettlementBadge(0)).performScrollTo().assertIsDisplayed()

        // Attempting to remove settled participant Aarav triggers confirmation dialog.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantRemoveButton(0)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // After removing Aarav (50%), total percentages only sum to 50% (25% self + 25% Diya) -> Save is disabled until fixed.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.VALIDATION_STATUS).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SAVE_BUTTON).performScrollTo().assertIsNotEnabled()

        // Update Diya to 75% so total = 25% self + 75% Diya = 100%, then save.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(0)).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(0)).performScrollTo().performTextInput("75")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookSplitBillTestTags.SAVE_BUTTON)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(setOf("iou-aarav"), confirmedDeleteIds)
        assertEquals(1, savedParticipants.size)
        assertEquals("Diya", savedParticipants.first().counterpartyName)
        assertEquals(90_000L, savedParticipants.first().amountPaise)
    }

    @Test
    fun `SplitBillSheet merges include-self checkbox, scopes labels, exposes field errors, and avoids nested live regions`() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookSplitBillSheet(
                    transaction = sampleDinnerTransaction(),
                    existingLinkedIous = emptyList(),
                    existingCounterpartyNames = listOf("Aarav", "Diya"),
                    hideBalances = false,
                    onDismiss = {},
                    onSaveSplit = { _, _, _, _ ->
                        PassbookSplitBatchSaveResult.Saved(splitGroupId = "split-test", entries = emptyList())
                    },
                    onClearSplit = { PassbookSplitBatchSaveResult.Cleared },
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Mode group label is visible outside selectableGroup.
        composeRule.onNodeWithText("Split mode").assertIsDisplayed()

        // 2. Include-self row is a single merged Role.Checkbox toggleable node.
        val includeSelf = composeRule.onNodeWithTag(PassbookSplitBillTestTags.INCLUDE_SELF_CHECKBOX)
        val initialCheckNode = includeSelf.fetchSemanticsNode()
        assertEquals(Role.Checkbox, initialCheckNode.config.getOrNull(SemanticsProperties.Role))
        assertEquals(ToggleableState.On, initialCheckNode.config.getOrNull(SemanticsProperties.ToggleableState))
        assertTrue(joinedTextOf(initialCheckNode).contains("Include yourself in this split"))

        includeSelf.performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(
            ToggleableState.Off,
            includeSelf.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState),
        )
        includeSelf.performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(
            ToggleableState.On,
            includeSelf.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState),
        )

        // 3. Field-level error on blank participant name, and fallback "Person 1" label in Exact/Percent/Shares.
        val name0Error =
            composeRule
                .onNodeWithTag(PassbookSplitBillTestTags.participantNameInput(0))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error)
        assertNotNull("Expected error semantics on blank participant name", name0Error)

        composeRule.onNodeWithTag(PassbookSplitBillTestTags.MODE_EXACT).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(
            joinedTextOf(composeRule.onNodeWithTag(PassbookSplitBillTestTags.SELF_VALUE_INPUT).fetchSemanticsNode())
                .contains("Amount for You"),
        )
        assertTrue(
            joinedTextOf(composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(0)).fetchSemanticsNode())
                .contains("Amount for Person 1"),
        )

        // Naming participant 0 updates scoped label and clears name error; valid Equal split has non-nested live region.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantNameInput(0)).performScrollTo().performTextInput("Aarav")
        composeRule.waitForIdle()
        assertTrue(
            joinedTextOf(composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(0)).fetchSemanticsNode())
                .contains("Amount for Aarav"),
        )
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.MODE_PERCENTAGE).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(
            joinedTextOf(composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(0)).fetchSemanticsNode())
                .contains("Percent for Aarav"),
        )
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(0)).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(0)).performScrollTo().performTextInput("20")
        composeRule.waitForIdle()
        assertNotNull(
            "Expected field-level error on mismatched percentage input",
            composeRule
                .onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(0))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error),
        )

        composeRule.onNodeWithTag(PassbookSplitBillTestTags.MODE_SHARES).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(
            joinedTextOf(composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(0)).fetchSemanticsNode())
                .contains("Shares for Aarav"),
        )

        composeRule.onNodeWithTag(PassbookSplitBillTestTags.MODE_EQUAL).performScrollTo().performClick()
        composeRule.waitForIdle()
        val statusNode = composeRule.onNodeWithTag(PassbookSplitBillTestTags.VALIDATION_STATUS).performScrollTo().fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, statusNode.config.getOrNull(SemanticsProperties.LiveRegion))
        var parent = statusNode.parent
        while (parent != null) {
            assertNull(
                "LiveRegion must not be nested on ancestor of VALIDATION_STATUS",
                parent.config.getOrNull(SemanticsProperties.LiveRegion),
            )
            parent = parent.parent
        }
    }

    @Test
    fun `SplitBillSheet exposes spoken hidden amounts and masks exact-sum mismatch errors when hideBalances is true`() {
        val dinnerTxn = sampleDinnerTransaction()
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookSplitBillSheet(
                    transaction = dinnerTxn,
                    existingLinkedIous = sampleSettledSplitSummaries(dinnerTxn.id),
                    existingCounterpartyNames = listOf("Aarav", "Diya"),
                    hideBalances = true,
                    onDismiss = {},
                    onSaveSplit = { _, _, _, _ ->
                        PassbookSplitBatchSaveResult.Saved(splitGroupId = "split-1", entries = emptyList())
                    },
                    onClearSplit = { PassbookSplitBatchSaveResult.Cleared },
                )
            }
        }
        composeRule.waitForIdle()

        // Subtitle, self share, friend share, settlement badge, and your-share summary all expose spoken "Amount hidden".
        val subtitleNode = composeRule.onNodeWithText("Urban Bistro", substring = true).fetchSemanticsNode()
        assertMaskedSpokenDescription(subtitleNode, "subtitle")
        val owesNode = composeRule.onAllNodesWithText("Owes", substring = true)[0].fetchSemanticsNode()
        assertMaskedSpokenDescription(owesNode, "friend share")
        val badgeNode =
            composeRule
                .onNodeWithTag(
                    PassbookSplitBillTestTags.participantSettlementBadge(0),
                ).performScrollTo()
                .fetchSemanticsNode()
        assertMaskedSpokenDescription(badgeNode, "settlement badge")
        val yourShareNode = composeRule.onNodeWithTag(PassbookSplitBillTestTags.YOUR_SHARE_SUMMARY).performScrollTo().fetchSemanticsNode()
        assertMaskedSpokenDescription(yourShareNode, "your-share summary")

        // Remove-settled confirm dialog exposes spoken impactSummaryContentDescription without bullets.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantRemoveButton(0)).performScrollTo().performClick()
        composeRule.waitForIdle()
        val dialogImpactNode = composeRule.onNodeWithText("already has recorded repayments", substring = true).fetchSemanticsNode()
        assertMaskedSpokenDescription(dialogImpactNode, "remove-settled dialog")
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()

        // Switch to Exact mode and trigger EXACT_SUM_MISMATCH -> delta must be masked visually and spoken as Amount hidden.
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.MODE_EXACT).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(0)).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.participantValueInput(0)).performScrollTo().performTextInput("100")
        composeRule.waitForIdle()
        val mismatchNode = composeRule.onNodeWithTag(PassbookSplitBillTestTags.VALIDATION_STATUS).performScrollTo().fetchSemanticsNode()
        assertTrue("Expected masked visual delta in mismatch status", joinedTextOf(mismatchNode).contains('•'))
        assertMaskedSpokenDescription(mismatchNode, "exact-sum mismatch status")
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun `SplitBillSheet footer reflows Clear, Cancel, and Save buttons without clipping at 320dp and 200 percent font scale`() {
        val dinnerTxn = sampleDinnerTransaction()
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookSplitBillSheet(
                    transaction = dinnerTxn,
                    existingLinkedIous = sampleSettledSplitSummaries(dinnerTxn.id),
                    existingCounterpartyNames = listOf("Aarav", "Diya"),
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

        val clearBtn =
            composeRule
                .onNodeWithTag(
                    PassbookSplitBillTestTags.CLEAR_BUTTON,
                ).performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        val cancelBtn =
            composeRule
                .onNodeWithTag(
                    PassbookSplitBillTestTags.CANCEL_BUTTON,
                ).performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        val saveBtn =
            composeRule
                .onNodeWithTag(
                    PassbookSplitBillTestTags.SAVE_BUTTON,
                ).performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

        val clearBounds = clearBtn.getUnclippedBoundsInRoot()
        val cancelBounds = cancelBtn.getUnclippedBoundsInRoot()
        val saveBounds = saveBtn.getUnclippedBoundsInRoot()

        assertTrue("Clear button exceeded 320dp ($clearBounds)", clearBounds.right <= 321.dp)
        assertTrue("Cancel button exceeded 320dp ($cancelBounds)", cancelBounds.right <= 321.dp)
        assertTrue("Save button exceeded 320dp ($saveBounds)", saveBounds.right <= 321.dp)
        assertTrue(
            "Expected footer buttons to wrap onto multiple lines ($clearBounds vs $saveBounds)",
            saveBounds.top >= clearBounds.bottom - 1.dp,
        )
    }

    private fun sampleDinnerTransaction(): FinancialTransaction =
        FinancialTransaction(
            id = "TXN-DINNER-1200",
            sourceSmsId = "SMS-501",
            merchantRaw = "Urban Bistro",
            merchantDisplayName = "Urban Bistro",
            merchantNormalized = "urban bistro",
            amountPaise = 120_000L, // ₹1,200.00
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
}

private fun joinedTextOf(node: SemanticsNode): String =
    node.config
        .getOrNull(SemanticsProperties.Text)
        .orEmpty()
        .joinToString(" ") { it.text }

private fun assertMaskedSpokenDescription(
    node: SemanticsNode,
    label: String,
) {
    val cd =
        node.config
            .getOrNull(SemanticsProperties.ContentDescription)
            .orEmpty()
            .joinToString(" ")
    assertTrue("Expected 'Amount hidden' in $label CD, got '$cd'", cd.contains("Amount hidden"))
    assertFalse("Expected no bullet glyph in $label CD, got '$cd'", cd.contains('•'))
}

private fun sampleSettledSplitSummaries(transactionId: String): List<PassbookIouEntrySummary> {
    val aaravEntry =
        PassbookIouEntry(
            iouId = "iou-aarav",
            counterpartyName = "Aarav",
            normalizedCounterpartyKey = "aarav",
            direction = PassbookIouDirection.LENT,
            principalAmountPaise = 60_000L,
            sourceTransactionId = transactionId,
            splitGroupId = "split-1",
            splitMode = PassbookSplitMode.PERCENTAGE,
            updatedAtEpochMillis = 1_000L,
        )
    val diyaEntry =
        PassbookIouEntry(
            iouId = "iou-diya",
            counterpartyName = "Diya",
            normalizedCounterpartyKey = "diya",
            direction = PassbookIouDirection.LENT,
            principalAmountPaise = 30_000L,
            sourceTransactionId = transactionId,
            splitGroupId = "split-1",
            splitMode = PassbookSplitMode.PERCENTAGE,
            updatedAtEpochMillis = 1_001L,
        )
    return listOf(
        PassbookIouEntrySummary(
            entry = aaravEntry,
            principalPaise = aaravEntry.principalAmountPaise,
            settledPaise = 20_000L,
            remainingPaise = 40_000L,
            effectiveStatus = PassbookIouStatus.OPEN,
            settlements =
                listOf(
                    PassbookIouSettlementLink(
                        settlementId = "set-1",
                        iouId = "iou-aarav",
                        amountPaise = 20_000L,
                        settledAtEpochMillis = 2_000L,
                    ),
                ),
        ),
        PassbookIouEntrySummary(
            entry = diyaEntry,
            principalPaise = diyaEntry.principalAmountPaise,
            settledPaise = 0L,
            remainingPaise = 30_000L,
            effectiveStatus = PassbookIouStatus.OPEN,
            settlements = emptyList(),
        ),
    )
}

private fun createPassbookVmWithDebitSms(
    smsId: String,
    amountText: String,
): Triple<PassbookViewModel, InMemoryPassbookLocalMetadataStore, FinancialTransaction> {
    val referenceMillis =
        LocalDate
            .of(2026, 12, 15)
            .atTime(12, 0)
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
    val metadataStore = InMemoryPassbookLocalMetadataStore()
    val vm =
        PassbookViewModel(
            initialReferenceTimeMillis = referenceMillis,
            engine = PassbookLedgerEngine(),
            financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
            defaultDispatcher = Dispatchers.Unconfined,
            ioDispatcher = Dispatchers.Unconfined,
            localMetadataStore = metadataStore,
            iouStore = InMemoryPassbookIouStore(),
        )
    runBlocking {
        vm.ingestMessages(
            messages =
                listOf(
                    PassbookSmsRecord(
                        smsId = smsId,
                        senderAddress = "VM-HDFCBK",
                        body = "Rs $amountText debited from A/c XX4321 at URBAN BISTRO on 15-12-2026 via UPI.",
                        timestampEpochMillis = referenceMillis - 60_000L,
                    ),
                ),
            referenceTimeMillis = referenceMillis,
            monthLabelOverride = "Dec 2026",
        )
    }
    val txn =
        vm.uiState.value.summary.allTransactions
            .first()
    return Triple(vm, metadataStore, txn)
}

@Suppress("LongMethod")
private fun verifySplitIouSpendReconciliationOnEditDeleteFlipAndCurrencyChange() {
    val (vm, metadataStore, txn) = createPassbookVmWithDebitSms(smsId = "SMS-502", amountText = "1200.00")
    val preservedCategorySplits =
        listOf(
            TransactionCategorySplit(
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                amountPaise = 70_000L,
            ),
            TransactionCategorySplit(
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                amountPaise = 50_000L,
            ),
        )
    vm.setTransactionAnnotation(
        transactionId = txn.id,
        note = "Team dinner",
        tags = listOf("work", "dinner"),
        excludedFromSpend = false,
        personalSharePaise = null,
        categorySplits = preservedCategorySplits,
        billedInrOverridePaise = 121_000L,
    )

    // Save 3-way split: ₹400 self + Aarav ₹400 + Diya ₹400.
    val saved =
        vm.saveTransactionBillSplit(
            transactionId = txn.id,
            transactionAmountPaise = txn.amountPaise,
            splitMode = PassbookSplitMode.EQUAL,
            currencyCode = txn.currencyCode,
            participants =
                listOf(
                    PassbookSplitBatchParticipant(counterpartyName = "Aarav", amountPaise = 40_000L),
                    PassbookSplitBatchParticipant(counterpartyName = "Diya", amountPaise = 40_000L),
                ),
        )
    assertTrue(saved is PassbookSplitBatchSaveResult.Saved)
    saved as PassbookSplitBatchSaveResult.Saved
    val aarav = saved.entries.first { it.counterpartyName == "Aarav" }
    val diya = saved.entries.first { it.counterpartyName == "Diya" }
    assertEquals(40_000L, metadataStore.annotations.value[txn.id]?.personalSharePaise)
    assertEquals(40_000L, vm.uiState.value.activePeriodNetSpendPaise)

    // Lower Aarav's principal from ₹400 to ₹250 -> self share rises to ₹550.
    assertTrue(vm.updateIouEntry(aarav.iouId, aarav.counterpartyName, PassbookIouDirection.LENT, 25_000L))
    assertEquals(55_000L, metadataStore.annotations.value[txn.id]?.personalSharePaise)
    assertFalse(metadataStore.annotations.value[txn.id]?.excludedFromSpend ?: false)
    assertEquals(55_000L, vm.uiState.value.activePeriodNetSpendPaise)

    // Raise Aarav's principal to ₹800 (total counterparties ₹1,200) -> self share = 0, excluded from spend.
    assertTrue(vm.updateIouEntry(aarav.iouId, aarav.counterpartyName, PassbookIouDirection.LENT, 80_000L))
    assertTrue(metadataStore.annotations.value[txn.id]?.excludedFromSpend == true)
    assertNull(metadataStore.annotations.value[txn.id]?.personalSharePaise)
    assertEquals(0L, vm.uiState.value.activePeriodNetSpendPaise)

    // Flip Aarav to BORROWED -> only Diya (₹400) remains LENT, so self share becomes ₹800.
    assertTrue(vm.updateIouEntry(aarav.iouId, aarav.counterpartyName, PassbookIouDirection.BORROWED, 80_000L))
    assertEquals(80_000L, metadataStore.annotations.value[txn.id]?.personalSharePaise)
    assertFalse(metadataStore.annotations.value[txn.id]?.excludedFromSpend ?: false)
    assertEquals(80_000L, vm.uiState.value.activePeriodNetSpendPaise)

    // Change Diya's currency to USD -> no matching INR LENT split entries remain, clears split override.
    assertTrue(vm.updateIouEntry(diya.iouId, diya.counterpartyName, PassbookIouDirection.LENT, 40_000L, currencyCode = "USD"))
    assertFalse(metadataStore.annotations.value[txn.id]?.excludedFromSpend ?: false)
    assertNull(metadataStore.annotations.value[txn.id]?.personalSharePaise)
    assertEquals(120_000L, vm.uiState.value.activePeriodNetSpendPaise)

    // Restore both to INR LENT (₹400 each), attach category splits, then delete Aarav -> self share recalculates to ₹800.
    assertTrue(vm.updateIouEntry(aarav.iouId, aarav.counterpartyName, PassbookIouDirection.LENT, 40_000L, currencyCode = "INR"))
    assertTrue(vm.updateIouEntry(diya.iouId, diya.counterpartyName, PassbookIouDirection.LENT, 40_000L, currencyCode = "INR"))
    assertEquals(40_000L, metadataStore.annotations.value[txn.id]?.personalSharePaise)
    vm.setTransactionAnnotation(
        transactionId = txn.id,
        note = "Team dinner",
        tags = listOf("work", "dinner"),
        excludedFromSpend = false,
        personalSharePaise = 40_000L,
        categorySplits = preservedCategorySplits,
        billedInrOverridePaise = 121_000L,
    )

    assertTrue(vm.deleteIouEntry(aarav.iouId))
    assertEquals(80_000L, metadataStore.annotations.value[txn.id]?.personalSharePaise)
    assertFalse(metadataStore.annotations.value[txn.id]?.excludedFromSpend ?: false)
    assertEquals(80_000L, vm.uiState.value.activePeriodNetSpendPaise)

    // Delete the last split IOU (Diya) -> clears personalSharePaise & excludedFromSpend, preserves other annotations.
    assertTrue(vm.deleteIouEntry(diya.iouId))
    val finalAnnotation = metadataStore.annotations.value[txn.id]
    assertNotNull(finalAnnotation)
    assertFalse(finalAnnotation!!.excludedFromSpend)
    assertNull(finalAnnotation.personalSharePaise)
    assertEquals("Team dinner", finalAnnotation.note)
    assertEquals(listOf("work", "dinner"), finalAnnotation.tags)
    assertEquals(preservedCategorySplits, finalAnnotation.categorySplits)
    assertEquals(121_000L, finalAnnotation.billedInrOverridePaise)
    assertEquals(120_000L, vm.uiState.value.activePeriodNetSpendPaise)
}

private fun verifyNonSplitIouPreservesManualSpendAnnotations() {
    val (vm, metadataStore, txn) = createPassbookVmWithDebitSms(smsId = "SMS-503", amountText = "1000.00")
    vm.setTransactionAnnotation(
        transactionId = txn.id,
        note = "Manual override",
        tags = listOf("personal"),
        excludedFromSpend = false,
        personalSharePaise = 65_000L,
    )

    val standaloneIou =
        vm.createIouEntry(
            counterpartyName = "Kabir",
            direction = PassbookIouDirection.LENT,
            principalAmountPaise = 35_000L,
            sourceTransactionId = txn.id,
            currencyCode = txn.currencyCode,
        )
    assertNotNull(standaloneIou)
    assertNull(standaloneIou!!.splitGroupId)
    assertNull(standaloneIou.splitMode)

    // Updating standalone IOU must not clobber manual personalSharePaise.
    assertTrue(vm.updateIouEntry(standaloneIou.iouId, "Kabir", PassbookIouDirection.LENT, 20_000L))
    assertEquals(65_000L, metadataStore.annotations.value[txn.id]?.personalSharePaise)
    assertFalse(metadataStore.annotations.value[txn.id]?.excludedFromSpend ?: false)
    assertEquals(65_000L, vm.uiState.value.activePeriodNetSpendPaise)

    // Deleting standalone IOU must also preserve manual personalSharePaise and excludedFromSpend.
    vm.setTransactionAnnotation(
        transactionId = txn.id,
        note = "Manual override",
        tags = listOf("personal"),
        excludedFromSpend = true,
        personalSharePaise = null,
    )
    assertTrue(vm.deleteIouEntry(standaloneIou.iouId))
    assertTrue(metadataStore.annotations.value[txn.id]?.excludedFromSpend == true)
    assertNull(metadataStore.annotations.value[txn.id]?.personalSharePaise)
    assertEquals("Manual override", metadataStore.annotations.value[txn.id]?.note)
}
