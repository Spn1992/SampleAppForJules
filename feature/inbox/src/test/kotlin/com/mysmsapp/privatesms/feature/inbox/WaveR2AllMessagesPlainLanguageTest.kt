package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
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
class WaveR2AllMessagesPlainLanguageTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun allMessagesScreen_hidesEngineeringJargonAndRawSmsIds() {
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "raw_internal_id_1",
                    senderAddress = "AD-HDFCBK-S",
                    body = "INR 500 debited",
                    timestampEpochMillis = 1_710_000_001_000L,
                    category = "Transactions",
                ),
                PassbookSmsRecord(
                    smsId = "raw_internal_id_2",
                    senderAddress = "+919876543210",
                    body = "See you at 6pm",
                    timestampEpochMillis = 1_710_000_000_000L,
                    category = "Personal",
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = messages,
                    highlightedSmsId = "raw_internal_id_1",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Every text message on this device, safely preserved").assertIsDisplayed()
        composeRule.onNodeWithText("Linked message", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("System Telephony", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("raw_internal_id_1", substring = true, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("raw_internal_id_2", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun allMessagesEmptyState_usesPlainLanguageWithoutTelephonyJargon() {
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = emptyList(),
                    highlightedSmsId = null,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("No matching messages yet").assertIsDisplayed()
        composeRule
            .onNodeWithText("Text messages saved on this device will appear here automatically.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Android Telephony", substring = true).assertDoesNotExist()
    }
}
