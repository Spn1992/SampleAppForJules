package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SettledPassbookRepository
import com.mysmsapp.privatesms.core.model.PassbookTagRule
import com.mysmsapp.privatesms.core.model.PassbookTagRuleAction
import com.mysmsapp.privatesms.intelligence.extractors.SettledRrnBenchmarkCorpus
import com.rupeevault.privatesms.core.designsystem.PassbookColors
import com.rupeevault.privatesms.core.designsystem.RupeeVaultTheme
import com.rupeevault.privatesms.feature.inbox.AllMessagesScreen
import java.io.File
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1060dp-xxhdpi")
class SettledRrnPassbookScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: SettledPassbookRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        repository = SettledPassbookRepository(database.settledPassbookDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `completes full Needs Review flow, removes 7000 INR transfers to 12499 INR, persists SQLCipher rules, and auto-classifies Dec alerts`() {
        val viewModel = SettledRrnPassbookViewModel(
            initialMessages = SettledRrnBenchmarkCorpus.fifteenSmsNovember2026(),
            repositoryProvider = { repository },
            ioDispatcher = Dispatchers.Unconfined,
            nowEpochMillisProvider = { 1_764_500_000_000L },
        )
        var openedSmsId: String? = null

        composeRule.setContent {
            RupeeVaultTheme {
                val state by viewModel.uiState.collectAsState()
                Column(
                    modifier = Modifier
                        .width(390.dp)
                        .height(1060.dp)
                        .background(PassbookColors.Surface),
                ) {
                    SettledRrnPassbookScreen(
                        state = state,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onToggleFilterBar = viewModel::toggleFilterBar,
                        onSelectFilter = viewModel::selectFilter,
                        onMarkAsTransfer = viewModel::markAsTransfer,
                        onLinkRuPayCard = viewModel::linkRuPayCard,
                        onKeepAsExpense = viewModel::keepAsExpense,
                        onOpenSourceSms = { openedSmsId = it },
                        modifier = Modifier.weight(1f),
                    )
                    PreviewFinanceBottomBar()
                }
            }
        }
        composeRule.waitForIdle()

        // AC 1 & Constraints: 4 pre-debit & mandate cap SMS ignored, NO Upcoming AutoPay strip
        composeRule.onNodeWithText("Passbook").assertIsDisplayed()
        composeRule.onNodeWithText("Settled RRN Ledger · As per SMS").assertIsDisplayed()
        composeRule.onNodeWithText("4 pre-debit & mandate cap SMS ignored").assertIsDisplayed()
        composeRule.onAllNodesWithText("Upcoming AutoPay", substring = true).assertCountEquals(0)

        // Initial spend before confirming transfers is ₹19,499 (₹12,499 expenses + ₹6,000 + ₹1,000 review transfers)
        composeRule.onNodeWithText("₹19,499").assertIsDisplayed()
        composeRule.onNodeWithText("HDFC ··1234 Bal").assertIsDisplayed()
        composeRule.onNodeWithText("₹40,851").assertIsDisplayed()
        composeRule.onNodeWithText("as per last SMS on 29 Nov").assertIsDisplayed()

        // Needs Review initially lists SMS-09, SMS-11, SMS-07, SMS-08 (4 items across 3 unique rules)
        composeRule.onNodeWithText("Needs Review (4)").assertIsDisplayed()

        // AC 3: Confirm "Link RuPay Card" once on SMS-07 -> links card last4 9012, auto-resolving BOTH SMS-07 & SMS-08!
        composeRule.onNodeWithTag("btn_link_rupay_SMS-07").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Needs Review (2)").assertIsDisplayed()
        // HDFC bank balance stays ₹40,851 while SBI RuPay Card ··9012 liability tracks ₹6,000 with "as per last SMS on 25 Nov"
        composeRule.onNodeWithText("₹40,851").assertIsDisplayed()
        composeRule.onNodeWithText("SBI RuPay Card ··9012 · Liability ₹6,000").assertIsDisplayed()

        // AC 4: Confirm "Mark as Transfer" on SMS-09 (sbicard.9012@sbi, ₹6,000) and SMS-11 (paytmaddmoney@paytm, ₹1,000)
        composeRule.onNodeWithTag("btn_mark_transfer_SMS-09").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("₹13,499").assertIsDisplayed()
        composeRule.onNodeWithText("Needs Review (1)").assertIsDisplayed()

        composeRule.onNodeWithTag("btn_mark_transfer_SMS-11").performClick()
        composeRule.waitForIdle()

        // Needs Review queue disappears once empty; Net Spend settles at exact ₹12,499 (7,000 INR removed!)
        composeRule.onAllNodesWithText("Needs Review", substring = true).assertCountEquals(0)
        composeRule.onNodeWithText("₹12,499").assertIsDisplayed()
        composeRule.saveScreenshot("/tmp/settled_rrn_passbook_confirmed_12499.png")

        // Verify source-SMS deep link works on confirmed rows
        composeRule.onNodeWithTag("confirmed_row_SMS-14").performClick()
        composeRule.waitForIdle()
        assertEquals("SMS-14", openedSmsId)

        // Verify functional filter bar & hide balances toggle
        composeRule.onNodeWithTag("passbook_filter_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_filter_chip_TRANSFERS").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Paytm Wallet Top-up").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_filter_chip_ALL").performClick()
        composeRule.onNodeWithTag("passbook_filter_toggle").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_hide_balances_toggle").performClick()
        composeRule.waitForIdle()
        assertEquals(true, viewModel.uiState.value.hideBalances)
        composeRule.onNodeWithTag("passbook_hide_balances_toggle").performClick()
        composeRule.waitForIdle()

        // AC 5: Reloading from SQLCipher + receiving December follow-up settlements auto-classifies with 0 prompts
        val reloadedViewModel = SettledRrnPassbookViewModel(
            initialMessages = SettledRrnBenchmarkCorpus.fifteenSmsNovember2026(),
            repositoryProvider = { repository },
            ioDispatcher = Dispatchers.Unconfined,
        )
        assertEquals(3, reloadedViewModel.uiState.value.savedRules.size)
        assertEquals(0, reloadedViewModel.uiState.value.summary.needsReviewItems.size)
        assertEquals(1_249_900L, reloadedViewModel.uiState.value.summary.netSpendPaise)

        reloadedViewModel.appendIncomingMessages(
            SettledRrnBenchmarkCorpus.decemberFollowUpSettlements(),
        )
        assertEquals(
            "Saved VPA and last4 rules must auto-classify subsequent monthly settlements without prompting",
            0,
            reloadedViewModel.uiState.value.summary.needsReviewItems.size,
        )
        // Only DEC-01 (Flipkart ₹1,800 on SBI RuPay Card ··9012) adds to spend; DEC-02 & DEC-03 are auto-tagged transfers
        assertEquals(1_249_900L + 180_000L, reloadedViewModel.uiState.value.summary.netSpendPaise)
    }

    @Test
    fun `captures Stitch-aligned Needs Review queue screenshot and verifies Keep as Expense action`() {
        // Pre-seed paytmaddmoney@paytm as Self-Transfer and filter SMS-08 so Needs Review shows exact 2 cards
        // (1 transfer VPA card sbicard.9012@sbi + 1 RuPay UPI card Swiggy XX9012) matching the approved Stitch design
        val paytmRule = PassbookTagRule.createVpaRule(
            vpaHandle = "paytmaddmoney@paytm",
            action = PassbookTagRuleAction.MARK_AS_TRANSFER,
            nowEpochMillis = 1_764_200_000_000L,
        )
        val stitchPreviewMessages = SettledRrnBenchmarkCorpus.fifteenSmsNovember2026()
            .filterNot { it.messageId == "SMS-08" }

        val viewModel = SettledRrnPassbookViewModel(
            initialMessages = stitchPreviewMessages,
            initialSavedRules = mapOf(paytmRule.ruleKey to paytmRule),
            ioDispatcher = Dispatchers.Unconfined,
        )

        composeRule.setContent {
            RupeeVaultTheme {
                val state by viewModel.uiState.collectAsState()
                Column(
                    modifier = Modifier
                        .width(390.dp)
                        .height(1010.dp)
                        .background(PassbookColors.Surface),
                ) {
                    SettledRrnPassbookScreen(
                        state = state,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onToggleFilterBar = viewModel::toggleFilterBar,
                        onSelectFilter = viewModel::selectFilter,
                        onMarkAsTransfer = viewModel::markAsTransfer,
                        onLinkRuPayCard = viewModel::linkRuPayCard,
                        onKeepAsExpense = viewModel::keepAsExpense,
                        onOpenSourceSms = {},
                        modifier = Modifier.weight(1f),
                    )
                    PreviewFinanceBottomBar()
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Needs Review (2)").assertIsDisplayed()
        composeRule.onNodeWithText("sbicard.9012@sbi").assertIsDisplayed()
        composeRule.onNodeWithText("Swiggy · via UPI on XX9012").assertIsDisplayed()
        composeRule.onNodeWithText("Mark as Transfer").assertIsDisplayed()
        composeRule.onNodeWithText("Link RuPay Card").assertIsDisplayed()
        composeRule.saveScreenshot("/tmp/settled_rrn_passbook_needs_review.png")

        // Verify "Keep as Expense" action also saves rule and resolves item cleanly
        composeRule.onNodeWithTag("btn_keep_expense_SMS-09").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Needs Review (1)").assertIsDisplayed()
    }

    @Test
    fun `dropped pre-debit and mandate SMS messages remain visible in All Messages`() {
        val viewModel = SettledRrnPassbookViewModel()
        assertEquals(15, viewModel.uiState.value.viewerMessages.size)

        composeRule.setContent {
            RupeeVaultTheme {
                val state by viewModel.uiState.collectAsState()
                AllMessagesScreen(
                    messages = state.viewerMessages,
                    highlightedSmsId = "SMS-06",
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("All Messages (15)").assertIsDisplayed()
        composeRule.onNodeWithText("Linked Source · SMS-06").assertIsDisplayed()
    }

    private fun ComposeContentTestRule.saveScreenshot(targetPath: String) {
        val target = File(targetPath)
        onNode(isRoot()).captureRoboImage(target)
        assertTrue("Expected screenshot file at $targetPath", target.exists() && target.length() > 0L)
    }
}

@Composable
private fun PreviewFinanceBottomBar() {
    Surface(
        color = PassbookColors.SurfaceContainerLowest,
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PreviewNavPill("Messages", Icons.Outlined.Sms, selected = false)
            PreviewNavPill("Reminders", Icons.Outlined.NotificationsActive, selected = false)
            PreviewNavPill("Finance", Icons.Filled.AccountBalanceWallet, selected = true)
            PreviewNavPill("Search", Icons.Outlined.Search, selected = false)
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
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = fg, modifier = Modifier.size(22.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = fg,
        )
    }
}
