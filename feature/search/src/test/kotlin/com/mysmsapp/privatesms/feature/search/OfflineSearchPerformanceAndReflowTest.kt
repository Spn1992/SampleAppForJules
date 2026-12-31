package com.mysmsapp.privatesms.feature.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineSearchPerformanceAndReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun searchTimestampFormatter_reusesCachedFormatterPerLocaleAndBucket() {
        val usTimeFirst = searchTimestampFormatter(isSameDay = true, locale = Locale.US)
        val usTimeSecond = searchTimestampFormatter(isSameDay = true, locale = Locale.US)
        val usDateFirst = searchTimestampFormatter(isSameDay = false, locale = Locale.US)
        val usDateSecond = searchTimestampFormatter(isSameDay = false, locale = Locale.US)
        val frTime = searchTimestampFormatter(isSameDay = true, locale = Locale.FRANCE)

        assertSame(usTimeFirst, usTimeSecond)
        assertSame(usDateFirst, usDateSecond)
        assertNotSame(usTimeFirst, usDateFirst)
        assertNotSame(usTimeFirst, frTime)
    }

    @Test
    fun offlineSearchErrorBanner_reflowsCleanlyAt200PercentFontScaleOn320dpWidth() {
        var retryClicks = 0
        val errorMessage = "Unable to search offline index right now."

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        OfflineSearchTab(
                            results = emptyList(),
                            query = "invoice",
                            onQueryChange = {},
                            onOpenConversation = {},
                            errorMessage = errorMessage,
                            onRetrySearch = { retryClicks++ },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("offline_search_error_state").assertIsDisplayed()
        composeRule.onNodeWithText(errorMessage).assertIsDisplayed()
        composeRule
            .onNodeWithTag("offline_search_retry_button")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, retryClicks)
    }

    @Test
    fun expandedConversationGroup_virtualizesLargeMatchListInLazyColumn() {
        val totalLoadedMatches = 60
        val loadedMatches =
            (1..totalLoadedMatches).map { index ->
                sampleRecord(1000L + index, 42L, "Acme Billing", "Invoice #$index payment confirmation ready for review")
            }
        val group =
            ConversationSearchGroup(
                threadId = 42L,
                representative = loadedMatches.first(),
                matchCount = totalLoadedMatches,
                representativeCategory = SmsCategory.TRANSACTIONS,
            )
        val openedMessageIds = mutableListOf<String>()

        setConversationSearchContent(
            groups = listOf(group),
            expandedThreadIds = setOf(42L),
            expandedThreadStates = mapOf(42L to ConversationGroupExpansionState(messages = loadedMatches, hasMore = true)),
            onOpenMessageId = { openedMessageIds += it },
        )

        composeRule.onNodeWithTag("offline_search_group_42").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_group_expanded_42").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_result_1001").assertIsDisplayed()

        val initiallyComposedCount = composeRule.onAllNodes(matchCardTestTagMatcher()).fetchSemanticsNodes().size
        assertTrue(
            "Expected viewport-bounded composition for $totalLoadedMatches loaded matches, but composed $initiallyComposedCount",
            initiallyComposedCount in 1..15,
        )
        composeRule.onNodeWithTag("offline_search_result_1060").assertDoesNotExist()
        composeRule.onNodeWithTag("offline_search_group_load_more_42").assertDoesNotExist()

        composeRule
            .onNodeWithTag("offline_search_results")
            .performScrollToNode(hasTestTag("offline_search_group_load_more_42"))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("offline_search_group_load_more_42").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_result_1060").assertIsDisplayed().performClick()
        assertEquals(listOf("sms:1060"), openedMessageIds)
        composeRule.onNodeWithTag("offline_search_result_1001").assertDoesNotExist()
    }

    @Test
    fun multipleExpandedConversationGroups_handleNullAndEmptyExpansionStatesWithoutDuplicateKeys() {
        val groups =
            listOf(
                ConversationSearchGroup(10L, sampleRecord(101L, 10L, "Alpha", "Invoice alpha"), matchCount = 1),
                ConversationSearchGroup(20L, sampleRecord(201L, 20L, "Beta", "Invoice beta"), matchCount = 1),
                ConversationSearchGroup(30L, sampleRecord(301L, 30L, "Gamma", "Invoice gamma"), matchCount = 1),
            )

        setConversationSearchContent(
            groups = groups,
            expandedThreadIds = setOf(10L, 20L, 30L),
            expandedThreadStates =
                mapOf(
                    20L to ConversationGroupExpansionState(),
                    30L to ConversationGroupExpansionState(isLoading = true),
                ),
        )

        composeRule.onNodeWithTag("offline_search_group_10").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_group_20").assertIsDisplayed()
        composeRule
            .onNodeWithTag("offline_search_results")
            .performScrollToNode(hasTestTag("offline_search_group_loading_30"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_group_30").assertIsDisplayed()
        composeRule.onNodeWithTag("offline_search_group_loading_30").assertIsDisplayed()
    }

    private fun setConversationSearchContent(
        groups: List<ConversationSearchGroup>,
        expandedThreadIds: Set<Long>,
        expandedThreadStates: Map<Long, ConversationGroupExpansionState>,
        onOpenMessageId: (String) -> Unit = {},
    ) {
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(360.dp).height(640.dp)) {
                    OfflineSearchTab(
                        results = emptyList(),
                        conversationGroups = groups,
                        expandedThreadIds = expandedThreadIds,
                        expandedThreadStates = expandedThreadStates,
                        query = "invoice",
                        filters = SearchFilterCriteria(resultGrouping = SearchResultGrouping.CONVERSATIONS),
                        onQueryChange = {},
                        onOpenConversation = {},
                        onOpenConversationResult = { _, _, messageId ->
                            if (messageId != null) onOpenMessageId(messageId)
                        },
                        onSetResultGrouping = {},
                        onToggleSortOrder = {},
                        onToggleConversationGroupExpanded = {},
                        onLoadMoreConversationGroupMatches = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun matchCardTestTagMatcher(): SemanticsMatcher =
        SemanticsMatcher("match card testTag") { node ->
            val tag = node.config.getOrNull(SemanticsProperties.TestTag)
            tag != null && tag.startsWith("offline_search_result_") && tag.removePrefix("offline_search_result_").all(Char::isDigit)
        }

    private fun sampleRecord(
        metaId: Long,
        threadId: Long,
        title: String,
        body: String,
    ): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = metaId,
            threadId = threadId,
            address = "+15550001111",
            protocol = MessageProtocol.SMS,
            providerMessageId = metaId,
            storageState = MessageStorageState.PROVIDER_BACKED,
            originBeforeTrash = null,
            timestampMillis = 1_765_000_000_000L + metaId,
            isRead = true,
            displayTitle = title,
            previewSummary = body,
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            simSlot = 1,
        )
}
