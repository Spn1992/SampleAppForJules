package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveEAllMessagesContactsTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun allMessagesScreen_prefersResolvedContactNameAndShowsRawAddressSubtitle() {
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-1",
                    senderAddress = "+15551234567",
                    body = "Paid electricity bill",
                    timestampEpochMillis = 1_710_000_000_000L,
                    category = "Personal",
                ),
                PassbookSmsRecord(
                    smsId = "sms-2",
                    senderAddress = "AD-HDFCBK-S",
                    body = "INR 500 debited",
                    timestampEpochMillis = 1_710_000_001_000L,
                    category = "Transactions",
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = messages,
                    highlightedSmsId = "sms-1",
                    resolvedDisplayNamesByAddress = mapOf("+15551234567" to "Aanya Sharma"),
                )
            }
        }

        composeRule.onNodeWithText("Aanya Sharma", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_address_sms-1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("AD-HDFCBK-S", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_address_sms-2", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun allMessagesScreen_ordersHighlightedFirstThenNewestDescending() {
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-oldest",
                    senderAddress = "AD-HDFCBK-S",
                    body = "Oldest statement alert",
                    timestampEpochMillis = 1_710_000_000_000L,
                    category = "Transactions",
                ),
                PassbookSmsRecord(
                    smsId = "sms-newest",
                    senderAddress = "AD-ICICIB-S",
                    body = "Newest debit alert",
                    timestampEpochMillis = 1_710_000_500_000L,
                    category = "Transactions",
                ),
                PassbookSmsRecord(
                    smsId = "sms-highlighted",
                    senderAddress = "AD-SBIBNK-S",
                    body = "Highlighted middle alert",
                    timestampEpochMillis = 1_710_000_250_000L,
                    category = "Transactions",
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = messages,
                    highlightedSmsId = "sms-highlighted",
                )
            }
        }

        val highlightedTop =
            composeRule
                .onNodeWithTag("all_messages_card_sms-highlighted")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val newestTop =
            composeRule
                .onNodeWithTag("all_messages_card_sms-newest")
                .fetchSemanticsNode()
                .boundsInRoot.top
        val oldestTop =
            composeRule
                .onNodeWithTag("all_messages_card_sms-oldest")
                .fetchSemanticsNode()
                .boundsInRoot.top
        org.junit.Assert.assertTrue("Highlighted SMS should appear first", highlightedTop < newestTop)
        org.junit.Assert.assertTrue("Remaining SMS should sort newest first", newestTop < oldestTop)
    }
}
