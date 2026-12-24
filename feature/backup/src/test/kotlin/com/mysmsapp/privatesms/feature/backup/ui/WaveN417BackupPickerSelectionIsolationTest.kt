package com.mysmsapp.privatesms.feature.backup.ui

import android.os.Build
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN417BackupPickerSelectionIsolationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        onConversationPickerItemComposedForTest = null
    }

    @Test
    fun conversationSelectionPicker_togglingOneRowRecomposesOnlyToggledRow() {
        val items = listOf("thread-1", "thread-2", "thread-3")
        val rowCompositions = ConcurrentHashMap<Any, AtomicInteger>()
        onConversationPickerItemComposedForTest = { key ->
            rowCompositions.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
        }
        var appliedSelection: Set<String>? = null

        composeRule.setContent {
            MySmsTheme {
                ConversationSelectionPickerSheet(
                    items = items,
                    selectedKeys = setOf("thread-1"),
                    itemKey = { it },
                    matchesQuery = { item, query -> item.contains(query, ignoreCase = true) },
                    itemTitle = { "Conversation $it" },
                    itemDetail = { "Detail for $it" },
                    searchQuery = "",
                    onUpdateSearchQuery = {},
                    onApplySelection = { appliedSelection = it },
                    onDismiss = {},
                    tags =
                        ConversationSelectionPickerTags(
                            sheetTag = "picker_sheet",
                            searchInputTag = "picker_search",
                            itemTagPrefix = "picker_item_",
                            allButtonTag = "picker_all_btn",
                            applyButtonTag = "picker_apply_btn",
                        ),
                    copy =
                        ConversationSelectionPickerCopy(
                            title = "Select conversations",
                            subtitle = "Choose conversations to include",
                            searchLabel = "Search conversations",
                            emptyText = "No conversations",
                            allButtonLabel = "All conversations",
                            applyButtonLabel = "Apply",
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val before1 = rowCompositions["thread-1"]?.get() ?: 0
        val before2 = rowCompositions["thread-2"]?.get() ?: 0
        val before3 = rowCompositions["thread-3"]?.get() ?: 0

        composeRule.onNodeWithTag("picker_item_thread-2").performClick()
        composeRule.waitForIdle()

        assertEquals("Already-selected row thread-1 must skip", before1, rowCompositions["thread-1"]?.get() ?: 0)
        assertEquals("Toggled row thread-2 must recompose once", before2 + 1, rowCompositions["thread-2"]?.get() ?: 0)
        assertEquals("Unselected row thread-3 must skip", before3, rowCompositions["thread-3"]?.get() ?: 0)

        composeRule.onNodeWithTag("picker_apply_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(setOf("thread-1", "thread-2"), appliedSelection)
    }
}
