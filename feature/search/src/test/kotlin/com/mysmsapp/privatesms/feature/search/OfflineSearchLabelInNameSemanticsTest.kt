package com.mysmsapp.privatesms.feature.search

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class OfflineSearchLabelInNameSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun openThreadButton_exposesAccessibleLabelStartingWithOpenThreadAndPassesInvariants() {
        val representative =
            MessageMetaRecord(
                messageMetaId = 101L,
                threadId = 42L,
                address = "+15551234567",
                protocol = MessageProtocol.SMS,
                providerMessageId = 101L,
                storageState = MessageStorageState.PROVIDER_BACKED,
                originBeforeTrash = null,
                timestampMillis = 1_760_000_000_000L,
                isRead = true,
                displayTitle = "Asha Patel",
                previewSummary = "Your invoice #42 is ready for review",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
            )
        val group =
            ConversationSearchGroup(
                threadId = 42L,
                representative = representative,
                matchCount = 2,
                representativeCategory = SmsCategory.PERSONAL,
            )

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchConversationGroupCard(
                    group = group,
                    query = "invoice",
                    isExpanded = false,
                    expansionState = null,
                    onToggleExpand = {},
                    onOpenThread = {},
                    onResultClick = {},
                )
            }
        }

        val openThreadNode =
            composeRule
                .onNodeWithTag("offline_search_group_open_thread_42")
                .assertIsDisplayed()
                .fetchSemanticsNode()

        val cd =
            openThreadNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertEquals("Open thread, Asha Patel", cd)
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }
}
