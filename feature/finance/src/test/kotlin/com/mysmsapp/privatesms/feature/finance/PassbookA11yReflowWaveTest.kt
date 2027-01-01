package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZonedDateTime
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookA11yReflowWaveTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun passbookCategoryColorSwatches_unselectedBorderMeetsWcag3To1AgainstContainerAcrossThemes() {
        val pairs = linkedMapOf<ThemePreference, Pair<ColorScheme, PrivateSmsExtendedColors>>()
        composeRule.setContent {
            for (preference in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
                MySmsTheme(themePreference = preference) {
                    pairs[preference] = MaterialTheme.colorScheme to LocalPrivateSmsExtendedColors.current
                }
            }
        }
        composeRule.waitForIdle()

        for ((preference, pair) in pairs) {
            val (scheme, extended) = pair
            assertEquals(1f, extended.controlBorder.alpha, 0f)
            val containerRatio = contrastRatio(extended.controlBorder, scheme.surfaceContainerLow)
            assertTrue(
                "Expected controlBorder vs surfaceContainerLow >= 3.0:1 in $preference, got $containerRatio",
                containerRatio >= 3.0,
            )
            PassbookCategoryVisualPalette.colorOptions.forEach { option ->
                val swatch = option.resolve(isDarkTheme = preference != ThemePreference.LIGHT)
                val fillRatio = contrastRatio(extended.controlBorder, swatch.container)
                assertTrue(
                    "Expected controlBorder vs swatch ${option.token} container >= 3.0:1 in $preference, got $fillRatio",
                    fillRatio >= 3.0,
                )
            }
        }
    }

    @Test
    fun transactionDetailMergedDuplicatesCard_exposesHeadingSemantics() {
        val now = ZonedDateTime.parse("2026-12-15T10:30:00+05:30").toInstant().toEpochMilli()
        val dropped = sampleLongExpenseTransaction(id = "txn_dropped", smsId = "sms_dropped", now = now)
        val entry =
            PassbookMergedDuplicateEntry(
                link =
                    PassbookDuplicateMergeLink(
                        keptTransactionId = "txn_kept",
                        droppedTransactionId = "txn_dropped",
                        mergedAtEpochMillis = now,
                    ),
                keptTransaction = null,
                droppedTransaction = dropped,
            )

        composeRule.setContent {
            MySmsTheme {
                TransactionDetailMergedDuplicatesCard(
                    entries = listOf(entry),
                    hideBalances = false,
                    onUnmergeDuplicateLink = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Merged duplicates")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun balanceHistoryLoadingCard_announcesSinglePoliteLiveRegion() {
        val now = ZonedDateTime.parse("2026-12-15T10:30:00+05:30").toInstant().toEpochMilli()
        val account =
            FinancialAccountRef(
                accountId = "hdfc_1234",
                institution = "HDFC Bank",
                displayName = "HDFC Bank ··1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                reportedBalancePaise = 42_500_00L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = now,
                lastSmsId = "sms_1",
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountBalanceHistorySheet(
                    account = account,
                    accountDisplayLabel = "HDFC Bank ··1234",
                    transactions = emptyList(),
                    hideBalances = false,
                    referenceTimeMillis = now,
                    onSelectTransaction = {},
                    onDismiss = {},
                    isLoadingHistory = true,
                )
            }
        }
        composeRule.waitForIdle()

        val loadingNode =
            composeRule
                .onNodeWithTag(PassbookAccountBalanceHistoryTestTags.LOADING_STATE)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        val texts =
            loadingNode.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertEquals(1, texts.size)
    }

    @Test
    fun mergedDuplicatesChipBanner_reflowsCleanlyAt200PercentFontScaleOn320dpWidth() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Column(modifier = Modifier.width(320.dp)) {
                        PassbookMergedDuplicatesChipBanner(
                            mergedCount = 2,
                            onOpenMergedDuplicates = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MERGED_DUPLICATES_ENTRY_BUTTON).assertIsDisplayed()
    }

    @Test
    fun activityTransactionRowAndAnnotation_reflowCleanlyAt200PercentFontScaleOn320dpWidth() {
        val now = ZonedDateTime.parse("2026-12-15T10:30:00+05:30").toInstant().toEpochMilli()
        val txn = sampleLongExpenseTransaction(id = "txn_long_1", smsId = "sms_long_1", now = now)
        val baseEmpty = PassbookUiState.empty()
        val state =
            baseEmpty.copy(
                summary =
                    baseEmpty.summary.copy(
                        monthLabel = "Dec 2026",
                        settledActivity = listOf(txn),
                        allTransactions = listOf(txn),
                    ),
                selectedTab = PassbookTab.ACTIVITY,
                transactionAnnotations =
                    mapOf(
                        txn.id to
                            TransactionAnnotation(
                                transactionId = txn.id,
                                note = "Long reimbursement note that should wrap cleanly without ellipsis at 200 percent font scale",
                                tags = listOf("reimbursable", "travel"),
                            ),
                    ),
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Column(modifier = Modifier.width(320.dp)) {
                        PassbookScreen(
                            state = state,
                            onToggleHideBalances = {},
                            onHeaderLockClick = {},
                            onUnlockWithBiometrics = {},
                            onUnlockWithPin = {},
                            onSelectTransaction = {},
                            onApplyOverride = { _, _, _ -> },
                            onOpenSourceSms = {},
                            selectedTab = PassbookTab.ACTIVITY,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_sms_long_1"))
        composeRule.onNodeWithTag("txn_row_sms_long_1").assertIsDisplayed()
        composeRule.onNodeWithTag("txn_note_txn_long_1", useUnmergedTree = true).assertIsDisplayed()
    }

    private fun sampleLongExpenseTransaction(
        id: String,
        smsId: String,
        now: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = smsId,
            accountId = "hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "Super Long Merchant Name For Large Text Accessibility Reflow",
            merchantNormalized = "super long merchant name for large text accessibility reflow",
            merchantDisplayName = "Super Long Merchant Name For Large Text Accessibility Reflow",
            amountPaise = 123_450L,
            occurredAtEpochMillis = now,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = 543_210L,
        )

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val fg = if (foreground.alpha < 1f) foreground.compositeOver(background) else foreground
        val l1 = fg.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
