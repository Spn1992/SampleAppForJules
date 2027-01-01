package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import org.junit.Assert.assertEquals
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1404PassbookDuplicateLazySheetsComposeTest {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun duplicateReviewSheet_virtualizesLargePairAndRecoveryListsAndScrollsToOffScreenActions() {
        val pairs = buildDuplicatePairs(count = 30)
        val mergedEntries = buildMergedEntries(count = 25)
        val mergedCalls = mutableListOf<Pair<String, String>>()
        val unmergedCalls = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                PassbookDuplicateReviewSheet(
                    pairs = pairs,
                    annotations = emptyMap(),
                    hideBalances = false,
                    onMergePair = { keptId, droppedId -> mergedCalls += keptId to droppedId },
                    onDismissPair = { _, _ -> },
                    onDismissSheet = {},
                    mergedDuplicateEntries = mergedEntries,
                    onUnmergeDuplicateLink = { droppedId -> unmergedCalls += droppedId },
                )
            }
        }
        composeRule.waitForIdle()

        val firstPairTag = PassbookBulkSelectionTestTags.duplicateReviewMergeButtonTag(pairs.first().pairKey)
        val offScreenPair = pairs[24]
        val offScreenPairTag = PassbookBulkSelectionTestTags.duplicateReviewMergeButtonTag(offScreenPair.pairKey)
        val offScreenMerged = mergedEntries[20]
        val offScreenMergedTag =
            PassbookBulkSelectionTestTags.reviewUnmergeButtonTag(offScreenMerged.link.droppedTransactionId)

        // First pair is composed immediately; far off-screen pair and merged entry are virtualized
        composeRule.onNodeWithTag(firstPairTag).assertIsDisplayed()
        composeRule.onNodeWithTag(offScreenPairTag).assertDoesNotExist()
        composeRule.onNodeWithTag(offScreenMergedTag).assertDoesNotExist()

        // Scroll to off-screen duplicate pair and invoke Merge
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(offScreenPairTag))
        composeRule.onNodeWithTag(offScreenPairTag).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf(offScreenPair.keptTransaction.id to offScreenPair.droppedTransaction.id),
            mergedCalls,
        )

        // Scroll to merged recovery section header and off-screen recovery entry, then Unmerge
        composeRule
            .onNode(hasScrollToNodeAction())
            .performScrollToNode(hasTestTag(PassbookBulkSelectionTestTags.MERGED_DUPLICATES_SECTION))
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MERGED_DUPLICATES_SECTION).assertIsDisplayed()

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(offScreenMergedTag))
        composeRule.onNodeWithTag(offScreenMergedTag).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(offScreenMerged.link.droppedTransactionId), unmergedCalls)
    }

    @Test
    fun detailMergeCandidateSheet_virtualizesLargeCandidateListAndSelectsOffScreenCandidate() {
        val candidates = buildMergeCandidates(count = 30)
        val selectedIds = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                PassbookDetailMergeCandidateSheet(
                    candidates = candidates,
                    hideBalances = false,
                    onSelectCandidate = { txn -> selectedIds += txn.id },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val firstTag = PassbookBulkSelectionTestTags.detailMergeCandidateTag(candidates.first().transaction.id)
        val offScreenCandidate = candidates[27]
        val offScreenTag = PassbookBulkSelectionTestTags.detailMergeCandidateTag(offScreenCandidate.transaction.id)

        composeRule.onNodeWithTag(firstTag).assertIsDisplayed()
        composeRule.onNodeWithTag(offScreenTag).assertDoesNotExist()

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(offScreenTag))
        composeRule
            .onNodeWithTag(offScreenTag)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(offScreenCandidate.transaction.id), selectedIds)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun mergedRecoveryEntry_reflowsVerticallyAt200PercentFontScaleWithHoistedSheetWidth() {
        val longMerchant = "Zomato Gourmet Hyperlocal Express Kitchen South"
        val baseEntry = buildMergedEntries(count = 1).single()
        val entry =
            baseEntry.copy(
                droppedTransaction = baseEntry.droppedTransaction?.copy(merchantDisplayName = longMerchant),
            )
        val unmergeTag = PassbookBulkSelectionTestTags.reviewUnmergeButtonTag(entry.link.droppedTransactionId)

        composeRule.setContent {
            MySmsTheme {
                PassbookDuplicateReviewSheet(
                    pairs = emptyList(),
                    annotations = emptyMap(),
                    hideBalances = false,
                    onMergePair = { _, _ -> },
                    onDismissPair = { _, _ -> },
                    onDismissSheet = {},
                    mergedDuplicateEntries = listOf(entry),
                    onUnmergeDuplicateLink = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(unmergeTag))
        val merchantBounds = composeRule.onNodeWithText(longMerchant).getUnclippedBoundsInRoot()
        val unmergeBounds =
            composeRule
                .onNodeWithTag(unmergeTag)
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Unmerge button must stack below merchant text on narrow/200% font scale viewport",
            unmergeBounds.top >= merchantBounds.bottom,
        )
    }
}

private fun buildDuplicatePairs(count: Int): List<PassbookDuplicateCandidatePair> =
    List(count) { index ->
        val kept =
            sampleTransaction(
                id = "sms_kept_$index",
                merchant = "Merchant Pair $index",
                amountPaise = (index + 1) * 10_000L,
                offsetMinutes = index * 60L,
            )
        val dropped =
            sampleTransaction(
                id = "${MANUAL_CASH_ID_PREFIX}dropped_$index",
                merchant = "Merchant Pair $index",
                amountPaise = (index + 1) * 10_000L,
                offsetMinutes = index * 60L + 5L,
            )
        PassbookDuplicateCandidatePair(
            pairKey = PassbookDuplicateMatcher.canonicalDuplicatePairKey(kept.id, dropped.id),
            keptTransaction = kept,
            droppedTransaction = dropped,
            reason = PassbookDuplicateMatchReason.FUZZY_MATCH,
        )
    }

private fun buildMergedEntries(count: Int): List<PassbookMergedDuplicateEntry> =
    List(count) { index ->
        val kept =
            sampleTransaction(
                id = "sms_rec_kept_$index",
                merchant = "Kept Recovery Merchant $index",
                amountPaise = (index + 1) * 15_000L,
                offsetMinutes = index * 90L,
            )
        val dropped =
            sampleTransaction(
                id = "sms_rec_dropped_$index",
                merchant = "Dropped Recovery Merchant $index",
                amountPaise = (index + 1) * 15_000L,
                offsetMinutes = index * 90L + 3L,
            )
        PassbookMergedDuplicateEntry(
            link =
                PassbookDuplicateMergeLink(
                    keptTransactionId = kept.id,
                    droppedTransactionId = dropped.id,
                    mergedAtEpochMillis = kept.occurredAtEpochMillis + 10_000L,
                ),
            keptTransaction = kept,
            droppedTransaction = dropped,
        )
    }

private fun buildMergeCandidates(count: Int): List<PassbookDetailMergeCandidate> =
    List(count) { index ->
        PassbookDetailMergeCandidate(
            transaction =
                sampleTransaction(
                    id = "sms_cand_$index",
                    merchant = "Candidate Merchant $index",
                    amountPaise = (index + 1) * 12_500L,
                    offsetMinutes = index * 45L,
                ),
            isFuzzyMatch = index % 2 == 0,
            matchReason = if (index % 2 == 0) PassbookDuplicateMatchReason.FUZZY_MATCH else null,
        )
    }

private fun sampleTransaction(
    id: String,
    merchant: String,
    amountPaise: Long,
    offsetMinutes: Long,
): FinancialTransaction =
    FinancialTransaction(
        id = id,
        sourceSmsId = "src_$id",
        accountId = "acct_hdfc_4321",
        institution = "HDFC Bank",
        accountKind = AccountKind.CREDIT_CARD,
        last4 = "4321",
        state = FinancialTransactionState.POSTED_EXPENSE,
        merchantRaw = merchant,
        merchantNormalized = merchant.lowercase(),
        merchantDisplayName = merchant,
        amountPaise = amountPaise,
        occurredAtEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - offsetMinutes * 60_000L,
        paymentRail = PaymentRail.CARD,
        direction = TransactionDirection.DEBIT,
    )
