package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookRefundPickerEmptyLiveRegionTest {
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
    fun manualRefundPicker_zeroMatchLiveSearchExposesPoliteLiveRegion() {
        val refund =
            sampleTransaction(
                id = "refund-live-1",
                sourceSmsId = "sms-refund-live-1",
                occurredAtEpochMillis = 1_765_000_000_000L,
                direction = TransactionDirection.CREDIT,
            )
        val debit =
            sampleTransaction(
                id = "debit-live-1",
                sourceSmsId = "sms-debit-live-1",
                occurredAtEpochMillis = 1_764_900_000_000L,
                direction = TransactionDirection.DEBIT,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookRefundLinkingSection(
                    transaction = refund,
                    allTransactions = listOf(refund, debit),
                    refundLinks = emptyList(),
                    annotation = null,
                    isEffectivelyMasked = false,
                    onLinkRefund = { _, _, _ -> },
                    onUnlinkRefund = { _, _ -> },
                    onOpenPairedTransaction = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.MANUAL_PICKER_TOGGLE).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookRefundLinkingTestTags.MANUAL_PICKER_SEARCH)
            .performTextInput("zzzz_nomatch")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookRefundLinkingTestTags.MANUAL_PICKER_EMPTY)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun sampleTransaction(
        id: String,
        sourceSmsId: String,
        occurredAtEpochMillis: Long,
        direction: TransactionDirection,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = sourceSmsId,
            accountId = "acct-hdfc-1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "SWIGGY",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            amountPaise = 45_000L,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = PaymentRail.UPI,
            direction = direction,
        )
}
