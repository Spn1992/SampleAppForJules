package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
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
class WaveEOfflineSearchContactCardTest {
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
    fun offlineSearchResultCard_rendersContactTitleAndAddressSubtitleWhenDifferent() {
        val contactResult =
            MessageMetaRecord(
                messageMetaId = 101L,
                threadId = 12L,
                address = "+15551234567",
                protocol = MessageProtocol.SMS,
                providerMessageId = 500L,
                storageState = MessageStorageState.PROVIDER_BACKED,
                originBeforeTrash = null,
                timestampMillis = 1_710_000_000_000L,
                isRead = true,
                displayTitle = "Aanya Sharma",
                previewSummary = "See you at the coffee shop at 4pm",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
            )
        val rawSenderResult =
            MessageMetaRecord(
                messageMetaId = 102L,
                threadId = 13L,
                address = "AX-HDFCBK-S",
                protocol = MessageProtocol.SMS,
                providerMessageId = 501L,
                storageState = MessageStorageState.PROVIDER_BACKED,
                originBeforeTrash = null,
                timestampMillis = 1_710_000_000_000L,
                isRead = true,
                displayTitle = "AX-HDFCBK-S",
                previewSummary = "Aanya transfer completed",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
            )

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = listOf(contactResult, rawSenderResult),
                    query = "Aanya",
                    onQueryChange = {},
                    onOpenConversation = { _ -> },
                )
            }
        }

        composeRule.onNodeWithText("Aanya Sharma", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_result_address_101", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_result_address_102", useUnmergedTree = true).assertDoesNotExist()
    }
}
