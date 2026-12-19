package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WaveG4aUnreadBadgesAndPreviewDensityTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `unread calculator computes per-tab and per-folder counts with 99+ cap and zero hiding`() {
        val threads =
            listOf(
                sampleThread("t1", SmsCategory.PERSONAL, unreadCount = 3, customFolder = "Family"),
                sampleThread("t2", SmsCategory.TRANSACTIONS, unreadCount = 1),
                sampleThread("t3", SmsCategory.PROMOTIONS, unreadCount = 2, isStarred = true),
                sampleThread("t4", SmsCategory.PERSONAL, unreadCount = 0, customFolder = "Family"),
                sampleThread("t5", SmsCategory.PERSONAL, unreadCount = 4, isArchived = true, customFolder = "Family"),
            )

        val byTab = InboxUnreadBadgeCalculator.computeUnreadCountsByTab(threads)
        assertEquals(4, byTab[InboxFilterTab.ALL_MESSAGES])
        assertEquals(1, byTab[InboxFilterTab.PERSONAL])
        assertEquals(1, byTab[InboxFilterTab.TRANSACTIONS])
        assertEquals(1, byTab[InboxFilterTab.PROMOTIONS])
        assertEquals(1, byTab[InboxFilterTab.STARRED])
        assertEquals(1, byTab[InboxFilterTab.ARCHIVED])

        val byFolder = InboxUnreadBadgeCalculator.computeUnreadCountsByCustomFolder(threads)
        assertEquals(1, byFolder["Family"])

        assertNull(InboxUnreadBadgeCalculator.formatUnreadBadgeCount(0))
        assertNull(InboxUnreadBadgeCalculator.formatUnreadBadgeCount(-5))
        assertEquals("1", InboxUnreadBadgeCalculator.formatUnreadBadgeCount(1))
        assertEquals("99", InboxUnreadBadgeCalculator.formatUnreadBadgeCount(99))
        assertEquals("99+", InboxUnreadBadgeCalculator.formatUnreadBadgeCount(100))
        assertEquals("99+", InboxUnreadBadgeCalculator.formatUnreadBadgeCount(250))

        assertEquals("Personal", InboxUnreadBadgeCalculator.buildTabUnreadContentDescription("Personal", 0))
        assertEquals(
            "Personal, 1 unread conversation",
            InboxUnreadBadgeCalculator.buildTabUnreadContentDescription("Personal", 1),
        )
        assertEquals(
            "Personal, 5 unread conversations",
            InboxUnreadBadgeCalculator.buildTabUnreadContentDescription("Personal", 5),
        )
        assertEquals(
            "Personal, more than 99 unread conversations",
            InboxUnreadBadgeCalculator.buildTabUnreadContentDescription("Personal", 142),
        )
    }

    @Test
    fun `preview density store defaults to 2 lines and persists 1 2 3 line options in AppMetadataDao`() =
        runBlocking {
            val dao = FakeAppMetadataDao()
            val store = InboxPreviewDensityStore(dao)

            assertEquals(InboxPreviewDensity.BALANCED, store.getPreviewDensity())
            assertEquals(2, store.observePreviewDensity().first().maxLines)

            store.setPreviewDensity(InboxPreviewDensity.COMPACT)
            assertEquals(InboxPreviewDensity.COMPACT, store.getPreviewDensity())
            assertEquals(1, readInboxPreviewDensity(dao).maxLines)

            store.setPreviewDensity(InboxPreviewDensity.COMFORTABLE)
            assertEquals(InboxPreviewDensity.COMFORTABLE, store.getPreviewDensity())
            assertEquals(3, readInboxPreviewDensity(dao).maxLines)
        }

    @Test
    fun `InboxFilterTabWithUnreadBadge preserves 48dp touch target hides zero badge and shows 99+`() {
        composeRule.setContent {
            MySmsTheme {
                androidx.compose.foundation.layout.Column {
                    InboxFilterTabWithUnreadBadge(
                        label = "Personal",
                        unreadCount = 0,
                        selected = false,
                        onClick = {},
                    )
                    InboxFilterTabWithUnreadBadge(
                        label = "Transactions",
                        unreadCount = 120,
                        selected = true,
                        onClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("inbox_filter_tab_personal")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Personal")
        composeRule.onNodeWithTag("inbox_unread_badge_0").assertDoesNotExist()

        composeRule
            .onNodeWithTag("inbox_filter_tab_transactions")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Transactions, more than 99 unread conversations")
        composeRule.onNodeWithTag("inbox_unread_badge_99+", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `AllMessagesScreen renders with configured previewDensity`() {
        val sample =
            PassbookSmsRecord(
                smsId = "sms_1",
                senderAddress = "+919820144120",
                body = "Line one of a longer preview message that spans multiple lines in the inbox list view.",
                timestampEpochMillis = 1_765_000_000_000L,
                category = "PERSONAL",
            )
        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = listOf(sample),
                    highlightedSmsId = null,
                    previewDensity = InboxPreviewDensity.COMPACT,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_body_sms_1", useUnmergedTree = true).assertIsDisplayed()
    }

    @Suppress("LongParameterList")
    private fun sampleThread(
        key: String,
        category: SmsCategory,
        unreadCount: Int,
        isStarred: Boolean = false,
        isArchived: Boolean = false,
        customFolder: String? = null,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = key,
            threadId = 1L,
            senderAddress = "+919800000000",
            displayTitle = "Contact",
            avatarInitials = "C",
            snippet = "Snippet",
            isMms = false,
            timestampEpochMs = 1_000L,
            formattedTimestamp = "Now",
            unreadCount = unreadCount,
            category = category,
            isStarred = isStarred,
            isArchived = isArchived,
            customFolderName = customFolder,
        )
}
