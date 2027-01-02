package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1451SearchMultiSelectUiTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun longPressEntry_singleTapToggle_andBackExit_inConversationsMode() {
        val openedThreads = mutableListOf<Long>()
        val parentBackCount = AtomicInteger(0)
        var query by mutableStateOf("invoice")

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                OfflineSearchTab(
                    results = emptyList(),
                    conversationGroups = listOf(group(10L, "Alice", 101L), group(20L, "Bob", 201L)),
                    query = query,
                    onQueryChange = { query = it },
                    onOpenConversation = {},
                    onOpenConversationThread = { _, id -> openedThreads += id },
                    filters = SearchFilterCriteria(resultGrouping = SearchResultGrouping.CONVERSATIONS),
                    onToggleArchiveThreads = { _, _ -> },
                    onToggleReadThreads = { _, _ -> },
                    onMoveThreadsToTrash = {},
                    onToggleStarThreads = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("offline_search_group_10").performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("offline_search_selection_top_bar").assertIsDisplayed()
        composeRule
            .onNodeWithTag("offline_search_group_10_selection_indicator", useUnmergedTree = true)
            .assertIsDisplayed()

        // Single tap toggles second thread instead of opening conversation
        composeRule.onNodeWithTag("offline_search_group_20").performClick()
        composeRule.waitForIdle()
        assertTrue(openedThreads.isEmpty())

        // Back exits selection mode without clearing query or leaving Search
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_selection_top_bar").assertDoesNotExist()
        assertEquals("invoice", query)
        assertEquals(0, parentBackCount.get())
    }

    @Test
    fun messagesMode_highlightsSiblingMessagesOfSameThreadAndShowsUniqueCount() {
        val msg1 = record(101L, 10L, "Alice", isRead = false)
        val msg2 = record(102L, 10L, "Alice", isRead = true)
        val msg3 = record(201L, 20L, "Bob", isRead = true)
        val opened = mutableListOf<Long>()

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = listOf(msg1, msg2, msg3),
                    query = "invoice",
                    onQueryChange = {},
                    onOpenConversation = {},
                    onOpenConversationResult = { _, threadId, _ -> opened += threadId },
                    filters = SearchFilterCriteria(resultGrouping = SearchResultGrouping.MESSAGES),
                    onToggleArchiveThreads = { _, _ -> },
                    onToggleReadThreads = { _, _ -> },
                    onMoveThreadsToTrash = {},
                    onToggleStarThreads = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("offline_search_result_101").performTouchInput { longClick() }
        composeRule.waitForIdle()

        val node101 = composeRule.onNodeWithTag("offline_search_result_101").fetchSemanticsNode()
        val node102 = composeRule.onNodeWithTag("offline_search_result_102").fetchSemanticsNode()
        val node201 = composeRule.onNodeWithTag("offline_search_result_201").fetchSemanticsNode()
        assertEquals(true, node101.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(true, node102.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(false, node201.config.getOrNull(SemanticsProperties.Selected))

        // Select All selects both unique threads
        composeRule.onNodeWithTag("offline_search_selection_select_all").performClick()
        composeRule.waitForIdle()
        val updated201 = composeRule.onNodeWithTag("offline_search_result_201").fetchSemanticsNode()
        assertEquals(true, updated201.config.getOrNull(SemanticsProperties.Selected))
        assertTrue(opened.isEmpty())

        // Close button clears selection
        composeRule.onNodeWithTag("offline_search_selection_close").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_selection_top_bar").assertDoesNotExist()
    }

    @Test
    fun bulkActions_dispatchHostCallbacks_respectRoleGating_andClearSelection() {
        val archivedCalls = mutableListOf<Pair<List<Long>, Boolean>>()
        val readCalls = mutableListOf<Pair<List<Long>, Boolean>>()
        val trashCalls = mutableListOf<List<Long>>()
        val starCalls = mutableListOf<Pair<List<Long>, Boolean>>()
        var isSmsRoleHeld by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = listOf(record(101L, 10L, "Alice", isRead = false), record(201L, 20L, "Bob", isRead = true)),
                    query = "invoice",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = SearchFilterCriteria(resultGrouping = SearchResultGrouping.MESSAGES),
                    isSmsRoleHeld = isSmsRoleHeld,
                    onToggleArchiveThreads = { list, flag -> archivedCalls += list.map(InboxThreadSummary::threadId) to flag },
                    onToggleReadThreads = { list, flag -> readCalls += list.map(InboxThreadSummary::threadId) to flag },
                    onMoveThreadsToTrash = { list -> trashCalls += list.map(InboxThreadSummary::threadId) },
                    onToggleStarThreads = { list, flag -> starCalls += list.map(InboxThreadSummary::threadId) to flag },
                )
            }
        }
        composeRule.waitForIdle()

        // Without Default SMS role: Mark read disabled, Archive/Trash/Star enabled
        composeRule.onNodeWithTag("offline_search_result_101").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_selection_mark_read").assertIsNotEnabled()
        composeRule.onNodeWithTag("offline_search_selection_archive").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(10L) to true), archivedCalls)
        composeRule.onNodeWithTag("offline_search_selection_top_bar").assertDoesNotExist()

        // Polite live-region announcement for completed bulk action
        val announcementNode = composeRule.onNodeWithTag("offline_search_bulk_action_announcement").fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, announcementNode.config.getOrNull(SemanticsProperties.LiveRegion))

        // Grant role -> Mark read enabled and dispatches
        isSmsRoleHeld = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_result_101").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_selection_mark_read").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(10L) to true), readCalls)

        // Move to Recycle Bin and Star
        composeRule.onNodeWithTag("offline_search_result_201").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_selection_move_to_trash").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(20L)), trashCalls)

        composeRule.onNodeWithTag("offline_search_result_201").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_selection_star").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(20L) to true), starCalls)
    }

    @Test
    fun selectionControls_meet48dpTargets_andExposeTalkBackSemantics() {
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    conversationGroups = listOf(group(10L, "Alice", 101L)),
                    query = "invoice",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = SearchFilterCriteria(resultGrouping = SearchResultGrouping.CONVERSATIONS),
                    onToggleArchiveThreads = { _, _ -> },
                    onToggleReadThreads = { _, _ -> },
                    onMoveThreadsToTrash = {},
                    onToggleStarThreads = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        val cardBefore = composeRule.onNodeWithTag("offline_search_group_10")
        cardBefore.assertHeightIsAtLeast(48.dp)
        val longClickAction = cardBefore.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnLongClick)
        assertNotNull("Expected onLongClickLabel semantics on group card", longClickAction?.label)
        assertFalse(longClickAction?.label.isNullOrBlank())

        cardBefore.performTouchInput { longClick() }
        composeRule.waitForIdle()

        val countNode = composeRule.onNodeWithTag("offline_search_selection_count").fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, countNode.config.getOrNull(SemanticsProperties.LiveRegion))

        listOf(
            "offline_search_selection_close",
            "offline_search_selection_select_all",
            "offline_search_selection_archive",
            "offline_search_selection_mark_read",
            "offline_search_selection_move_to_trash",
            "offline_search_selection_star",
        ).forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    private fun group(
        threadId: Long,
        title: String,
        metaId: Long,
    ): ConversationSearchGroup =
        ConversationSearchGroup(
            threadId = threadId,
            representative = record(metaId = metaId, threadId = threadId, title = title, isRead = false),
            matchCount = 2,
        )

    private fun record(
        metaId: Long,
        threadId: Long,
        title: String,
        isRead: Boolean,
    ): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = metaId,
            threadId = threadId,
            address = "+1555000$threadId",
            protocol = MessageProtocol.SMS,
            providerMessageId = metaId,
            storageState = MessageStorageState.PROVIDER_BACKED,
            originBeforeTrash = null,
            timestampMillis = 1_760_000_000_000L + metaId,
            isRead = isRead,
            displayTitle = title,
            previewSummary = "Invoice #$metaId ready",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )
}
