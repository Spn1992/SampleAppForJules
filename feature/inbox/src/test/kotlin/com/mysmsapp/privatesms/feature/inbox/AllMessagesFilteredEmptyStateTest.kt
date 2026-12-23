package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.junit.Assert.assertEquals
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
class AllMessagesFilteredEmptyStateTest {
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

    private val sim1 =
        ActiveSimSlot(
            subscriptionId = 1,
            simSlotIndex = 0,
            displayName = "Personal",
            carrierName = "Personal",
            isDefaultSms = true,
        )

    private val sim2 =
        ActiveSimSlot(
            subscriptionId = 2,
            simSlotIndex = 1,
            displayName = "Work",
            carrierName = "Work",
            isDefaultSms = false,
        )

    private val sampleMessages =
        listOf(
            PassbookSmsRecord(
                smsId = "sms-1",
                senderAddress = "AD-HDFCBK-S",
                body = "INR 500 debited",
                timestampEpochMillis = 1_710_000_001_000L,
                category = "Transactions",
            ),
            PassbookSmsRecord(
                smsId = "sms-2",
                senderAddress = "+919876543210",
                body = "Dinner at 8pm",
                timestampEpochMillis = 1_710_000_000_000L,
                category = "Personal",
            ),
        )

    @Test
    fun trulyEmptyList_showsZeroDataEmptyCardWithoutClearButton() {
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
        composeRule.onNodeWithTag("all_messages_filtered_empty_state").assertDoesNotExist()
        composeRule.onNodeWithTag("all_messages_clear_filter_btn").assertDoesNotExist()
    }

    @Test
    fun simFilteredEmptyState_localState_namesSimAndRestoresMessagesOnClear() {
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = sampleMessages,
                    highlightedSmsId = null,
                    availableSims = listOf(sim1, sim2),
                    messageSubIdBySmsId = mapOf("sms-1" to 1, "sms-2" to 1),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_sim_filter_2").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_filtered_empty_state").assertIsDisplayed()
        composeRule.onNodeWithText("No messages for ${sim2.chipLabel}", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "No saved messages match the ${sim2.chipLabel} filter. " +
                    "Clear the filter to view all messages on this device.",
                useUnmergedTree = true,
            ).assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_clear_filter_btn").assertIsDisplayed()

        composeRule.onNodeWithTag("all_messages_clear_filter_btn").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_filtered_empty_state").assertDoesNotExist()
        composeRule.onNodeWithTag("all_messages_card_sms-1").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_card_sms-2").assertIsDisplayed()
    }

    @Test
    fun simFilteredEmptyState_controlledCallback_invokesOnSelectSimFilterNull() {
        var selectedSimId by mutableStateOf<Int?>(2)
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = sampleMessages,
                    highlightedSmsId = null,
                    availableSims = listOf(sim1, sim2),
                    messageSubIdBySmsId = mapOf("sms-1" to 1, "sms-2" to 1),
                    selectedSimSubscriptionId = selectedSimId,
                    onSelectSimFilter = { selectedSimId = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("No messages for ${sim2.chipLabel}", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_clear_filter_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(null, selectedSimId)
        composeRule.onNodeWithTag("all_messages_card_sms-1").assertIsDisplayed()
    }

    @Test
    fun folderFilteredEmptyState_namesFolderAndRestoresMessagesOnClear() {
        var selectedFolder by mutableStateOf<String?>("Travel")
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = sampleMessages,
                    highlightedSmsId = null,
                    selectedCustomFolderFilter = selectedFolder,
                    onClearCustomFolderFilter = { selectedFolder = null },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_filtered_empty_state").assertIsDisplayed()
        composeRule.onNodeWithText("No messages for Travel", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "No saved messages match the Travel filter. " +
                    "Clear the filter to view all messages on this device.",
                useUnmergedTree = true,
            ).assertIsDisplayed()

        composeRule.onNodeWithTag("all_messages_clear_filter_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(null, selectedFolder)
        composeRule.onNodeWithTag("all_messages_card_sms-1").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_card_sms-2").assertIsDisplayed()
    }

    @Test
    fun combinedFolderAndSimFilteredEmptyState_namesBothAndClearsBoth() {
        var selectedFolder by mutableStateOf<String?>("Transactions")
        var selectedSimId by mutableStateOf<Int?>(2)
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = sampleMessages,
                    highlightedSmsId = null,
                    selectedCustomFolderFilter = selectedFolder,
                    availableSims = listOf(sim1, sim2),
                    messageSubIdBySmsId = mapOf("sms-1" to 1, "sms-2" to 1),
                    selectedSimSubscriptionId = selectedSimId,
                    onSelectSimFilter = { selectedSimId = it },
                    onClearCustomFolderFilter = { selectedFolder = null },
                )
            }
        }
        composeRule.waitForIdle()

        val combinedLabel = "Transactions · ${sim2.chipLabel}"
        composeRule.onNodeWithText("No messages for $combinedLabel", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "No saved messages match the $combinedLabel filter. " +
                    "Clear the filter to view all messages on this device.",
                useUnmergedTree = true,
            ).assertIsDisplayed()

        composeRule.onNodeWithTag("all_messages_clear_filter_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(null, selectedFolder)
        assertEquals(null, selectedSimId)
        composeRule.onNodeWithTag("all_messages_card_sms-1").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_card_sms-2").assertIsDisplayed()
    }

    @Test
    fun folderFilteredEmptyState_withoutClearCallback_omitsClearButton() {
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = sampleMessages,
                    highlightedSmsId = null,
                    selectedCustomFolderFilter = "Receipts",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_filtered_empty_state").assertIsDisplayed()
        composeRule.onNodeWithText("No messages for Receipts", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithText("No saved messages match the Receipts filter.", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_clear_filter_btn").assertDoesNotExist()
    }

    @Test
    fun unknownSimFilterId_fallsBackToGenericSimLabelAndAllowsClearing() {
        var selectedSimId by mutableStateOf<Int?>(999)
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = sampleMessages,
                    highlightedSmsId = null,
                    availableSims = listOf(sim1),
                    messageSubIdBySmsId = mapOf("sms-1" to 1, "sms-2" to 1),
                    selectedSimSubscriptionId = selectedSimId,
                    onSelectSimFilter = { selectedSimId = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_filtered_empty_state").assertIsDisplayed()
        composeRule.onNodeWithText("No messages for Selected SIM", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "No saved messages match the Selected SIM filter. " +
                    "Clear the filter to view all messages on this device.",
                useUnmergedTree = true,
            ).assertIsDisplayed()

        composeRule.onNodeWithTag("all_messages_clear_filter_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(null, selectedSimId)
        composeRule.onNodeWithTag("all_messages_card_sms-1").assertIsDisplayed()
    }
}
