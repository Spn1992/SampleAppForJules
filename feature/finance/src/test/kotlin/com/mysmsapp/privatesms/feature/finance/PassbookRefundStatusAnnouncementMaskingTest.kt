package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookRefundStatusAnnouncementMaskingTest {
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

    @Test
    fun linkedStatusBanner_masksImmediatelyWhenBalancesAreHiddenAfterLinking() {
        val debit = sampleTransaction("debit-1", TransactionDirection.DEBIT, amountPaise = 100_000L)
        val refund = sampleTransaction("refund-1", TransactionDirection.CREDIT, amountPaise = 40_000L)
        var isEffectivelyMasked by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookRefundLinkingSection(
                    transaction = debit,
                    allTransactions = listOf(debit, refund),
                    refundLinks = emptyList(),
                    annotation = null,
                    isEffectivelyMasked = isEffectivelyMasked,
                    onLinkRefund = { _, _, _ -> },
                    onUnlinkRefund = { _, _ -> },
                    onOpenPairedTransaction = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.suggestionLinkButton("refund-1")).performClick()
        composeRule.waitForIdle()

        assertStatusBanner(
            expectedVisualText = "Linked refund of ₹400 with Swiggy.",
            expectedContentDescription = null,
        )

        isEffectivelyMasked = true
        composeRule.waitForIdle()

        assertStatusBanner(
            expectedVisualText = "Linked refund of ₹••••• with Swiggy.",
            expectedContentDescription = "Linked refund of Amount hidden with Swiggy.",
        )
    }

    @Test
    fun linkedStatusBanner_revealsImmediatelyWhenBalancesAreShownAfterLinkingWhileHidden() {
        val debit = sampleTransaction("debit-2", TransactionDirection.DEBIT, amountPaise = 100_000L)
        val refund = sampleTransaction("refund-2", TransactionDirection.CREDIT, amountPaise = 45_000L)
        var isEffectivelyMasked by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookRefundLinkingSection(
                    transaction = debit,
                    allTransactions = listOf(debit, refund),
                    refundLinks = emptyList(),
                    annotation = null,
                    isEffectivelyMasked = isEffectivelyMasked,
                    onLinkRefund = { _, _, _ -> },
                    onUnlinkRefund = { _, _ -> },
                    onOpenPairedTransaction = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.suggestionLinkButton("refund-2")).performClick()
        composeRule.waitForIdle()

        assertStatusBanner(
            expectedVisualText = "Linked refund of ₹••••• with Swiggy.",
            expectedContentDescription = "Linked refund of Amount hidden with Swiggy.",
        )

        isEffectivelyMasked = false
        composeRule.waitForIdle()

        assertStatusBanner(
            expectedVisualText = "Linked refund of ₹450 with Swiggy.",
            expectedContentDescription = null,
        )
    }

    @Test
    fun linkedStatusBanner_preservesNonInrCurrencyAcrossMaskingTransitions() {
        val debit = sampleTransaction("debit-usd", TransactionDirection.DEBIT, amountPaise = 5_000L, currencyCode = "USD")
        val refund = sampleTransaction("refund-usd", TransactionDirection.CREDIT, amountPaise = 2_550L, currencyCode = "USD")
        var isEffectivelyMasked by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookRefundLinkingSection(
                    transaction = debit,
                    allTransactions = listOf(debit, refund),
                    refundLinks = emptyList(),
                    annotation = null,
                    isEffectivelyMasked = isEffectivelyMasked,
                    onLinkRefund = { _, _, _ -> },
                    onUnlinkRefund = { _, _ -> },
                    onOpenPairedTransaction = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.suggestionLinkButton("refund-usd")).performClick()
        composeRule.waitForIdle()

        assertStatusBanner(
            expectedVisualText = "Linked refund of $25.50 with Swiggy.",
            expectedContentDescription = null,
        )

        isEffectivelyMasked = true
        composeRule.waitForIdle()

        assertStatusBanner(
            expectedVisualText = "Linked refund of $••••• with Swiggy.",
            expectedContentDescription = "Linked refund of Amount hidden with Swiggy.",
        )

        isEffectivelyMasked = false
        composeRule.waitForIdle()

        assertStatusBanner(
            expectedVisualText = "Linked refund of $25.50 with Swiggy.",
            expectedContentDescription = null,
        )
    }

    @Test
    fun unlinkedStatusBanner_usesPairedFallbackAndStaysUnmaskedAcrossTransitions() {
        val debit = sampleTransaction("debit-unlink", TransactionDirection.DEBIT, amountPaise = 100_000L)
        val missingPairedLink =
            RefundLink(
                refundTransactionId = "refund-missing",
                debitTransactionId = debit.id,
                appliedAmountPaise = 30_000L,
                updatedAtEpochMillis = 1_765_000_000_000L,
            )
        var isEffectivelyMasked by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookRefundLinkingSection(
                    transaction = debit,
                    allTransactions = listOf(debit),
                    refundLinks = listOf(missingPairedLink),
                    annotation = null,
                    isEffectivelyMasked = isEffectivelyMasked,
                    onLinkRefund = { _, _, _ -> },
                    onUnlinkRefund = { _, _ -> },
                    onOpenPairedTransaction = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookRefundLinkingTestTags.unlinkButton("refund-missing", debit.id))
            .performClick()
        composeRule.waitForIdle()

        assertStatusBanner(
            expectedVisualText = "Unlinked refund from Paired transaction.",
            expectedContentDescription = null,
        )

        isEffectivelyMasked = true
        composeRule.waitForIdle()

        assertStatusBanner(
            expectedVisualText = "Unlinked refund from Paired transaction.",
            expectedContentDescription = null,
        )
    }

    private fun assertStatusBanner(
        expectedVisualText: String,
        expectedContentDescription: String?,
    ) {
        val statusNode = composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.STATUS_ANNOUNCEMENT)
        statusNode
            .assertIsDisplayed()
            .assertTextEquals(expectedVisualText)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        val contentDescriptions =
            statusNode
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
        if (expectedContentDescription == null) {
            assertNull("Expected no masked ContentDescription override", contentDescriptions)
        } else {
            val joined = contentDescriptions.orEmpty().joinToString(" ")
            assertEquals(expectedContentDescription, joined)
            assertFalse("Spoken ContentDescription must not contain literal bullets: $joined", joined.contains('•'))
        }
    }

    private fun sampleTransaction(
        id: String,
        direction: TransactionDirection,
        amountPaise: Long,
        currencyCode: String = "INR",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc-1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "SWIGGY",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            amountPaise = amountPaise,
            currencyCode = currencyCode,
            occurredAtEpochMillis = if (direction == TransactionDirection.DEBIT) 1_764_900_000_000L else 1_765_000_000_000L,
            paymentRail = PaymentRail.UPI,
            direction = direction,
        )
}
