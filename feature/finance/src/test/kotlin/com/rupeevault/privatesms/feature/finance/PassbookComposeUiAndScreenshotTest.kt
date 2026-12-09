package com.rupeevault.privatesms.feature.finance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.rupeevault.privatesms.core.designsystem.PassbookColors
import com.rupeevault.privatesms.core.designsystem.RupeeVaultTheme
import com.rupeevault.privatesms.core.model.SmsMessageRecord
import com.rupeevault.privatesms.feature.reminders.RemindersScreen
import com.rupeevault.privatesms.intelligence.extractors.SamplePassbookCorpus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookComposeUiAndScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `renders Passbook screen, captures screenshots, links to source SMS, and updates spend chart on reclassification`() {
        val viewModel = PassbookViewModel(
            initialMessages = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
            initialReferenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
            monthLabelOverride = "Nov 2026",
        )
        var navigatedSmsId: String? = null

        composeRule.setContent {
            RupeeVaultTheme {
                val uiState by viewModel.uiState.collectAsState()
                Column(
                    modifier = Modifier
                        .width(390.dp)
                        .height(1180.dp)
                        .background(PassbookColors.Surface)
                ) {
                    PassbookScreen(
                        state = uiState,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onToggleFinanceLock = viewModel::toggleFinanceLock,
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = { navigatedSmsId = it },
                        modifier = Modifier.weight(1f)
                    )
                    PreviewBottomBar(activeTab = "Finance")
                }
            }
        }
        composeRule.waitForIdle()

        // Verify ground-truth Net Spend, account/RuPay disclosures, and Upcoming AutoPay strip
        composeRule.onNodeWithText("Passbook").assertIsDisplayed()
        composeRule.onNodeWithText("₹12,499").assertIsDisplayed()
        composeRule.onNodeWithTag("bank_account_tile").assertIsDisplayed()
        composeRule.onNodeWithText("as per last SMS on 29 Nov").assertIsDisplayed()
        composeRule.onNodeWithTag("rupay_card_tile").assertIsDisplayed()
        composeRule.onNodeWithText("Card Liability").assertIsDisplayed()
        composeRule.onNodeWithText("Upcoming AutoPay · 24h RBI Notice").assertIsDisplayed()

        // Capture month-end Passbook dashboard screenshot
        composeRule.saveScreenshot("/tmp/passbook_month_end_ledger.png")

        // Tap Paytm Wallet Load (SMS-11, ₹1,000 Internal Transfer) to open detail & override sheet
        composeRule.onNodeWithTag("txn_row_SMS-11").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("transaction_detail_sheet").assertIsDisplayed()

        // Capture Transaction Detail & 5-State Reclassification Sheet screenshot
        composeRule.saveScreenshot("/tmp/passbook_detail_reclassify.png")

        // Verify "Open in All Messages" preserves link to source SMS
        composeRule.onNodeWithTag("open_source_sms_button").performClick()
        composeRule.waitForIdle()
        assertEquals("SMS-11", navigatedSmsId)

        // Re-open SMS-11 and reclassify from INTERNAL_TRANSFER to POSTED_EXPENSE -> Net Spend immediately updates to ₹13,499
        composeRule.onNodeWithTag("txn_row_SMS-11").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("state_chip_POSTED_EXPENSE").performClick()
        composeRule.onNodeWithTag("save_override_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("₹13,499").assertIsDisplayed()

        // Toggle hide balances -> masks Net Spend as ₹•••••
        composeRule.onNodeWithTag("toggle_hide_balances").performClick()
        composeRule.waitForIdle()
        assertEquals(true, viewModel.uiState.value.hideBalances)
    }

    @Test
    fun `captures Stitch-aligned Passbook with active 24h Upcoming AutoPay and synced Smart Reminders`() {
        val viewModel = PassbookViewModel(
            initialMessages = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus() +
                SmsMessageRecord(
                    smsId = "SMS-16",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Pre-debit notice: INR 1,499.00 will be debited on 01 Dec 2026 from HDFC Bank A/c XX1234 towards Annual Gym Plan. Mandate UMN5544.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 30, 9, 0)
                ),
            initialReferenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS
        )

        composeRule.setContent {
            RupeeVaultTheme {
                val uiState by viewModel.uiState.collectAsState()
                Column(
                    modifier = Modifier
                        .width(390.dp)
                        .height(1180.dp)
                        .background(PassbookColors.Surface)
                ) {
                    PassbookScreen(
                        state = uiState,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onToggleFinanceLock = viewModel::toggleFinanceLock,
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = {},
                        modifier = Modifier.weight(1f)
                    )
                    PreviewBottomBar(activeTab = "Finance")
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("₹12,499").assertIsDisplayed()
        composeRule.saveScreenshot("/tmp/passbook_active_24h_notice.png")
    }

    @Test
    fun `captures Smart Reminders synced from AutoPay notices`() {
        val viewModel = PassbookViewModel(
            initialMessages = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
            initialReferenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
            monthLabelOverride = "Nov 2026",
        )
        composeRule.setContent {
            RupeeVaultTheme {
                val uiState by viewModel.uiState.collectAsState()
                Column(
                    modifier = Modifier
                        .width(390.dp)
                        .height(680.dp)
                        .background(PassbookColors.Surface)
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        RemindersScreen(
                            reminders = uiState.summary.syncedReminders,
                            onOpenSourceSms = {}
                        )
                    }
                    PreviewBottomBar(activeTab = "Reminders")
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Smart Reminders").assertIsDisplayed()
        composeRule.saveScreenshot("/tmp/passbook_reminders_sync.png")
    }

    private fun ComposeContentTestRule.saveScreenshot(targetPath: String) {
        val target = File(targetPath)
        onNode(isRoot()).captureRoboImage(target)
        assertTrue("Expected screenshot file at $targetPath", target.exists() && target.length() > 0L)
    }
}

@Composable
private fun PreviewBottomBar(activeTab: String) {
    Surface(
        color = PassbookColors.SurfaceContainerLowest,
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            PreviewNavPill("Messages", Icons.Outlined.Sms, activeTab == "Messages")
            PreviewNavPill("Reminders", Icons.Outlined.NotificationsActive, activeTab == "Reminders")
            PreviewNavPill("Finance", Icons.Filled.AccountBalanceWallet, activeTab == "Finance")
            PreviewNavPill("Search", Icons.Outlined.Search, activeTab == "Search")
        }
    }
}

@Composable
private fun PreviewNavPill(label: String, icon: ImageVector, selected: Boolean) {
    val bg = if (selected) PassbookColors.PrimaryContainer else Color.Transparent
    val fg = if (selected) PassbookColors.OnPrimaryContainer else PassbookColors.OnSurfaceVariant
    Column(
        modifier = Modifier
            .background(bg, RoundedCornerShape(50))
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = fg, modifier = Modifier.size(22.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = fg
        )
    }
}
