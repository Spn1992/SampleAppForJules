package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsActionChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsChipFlowRow

@Composable
internal fun ForwardMultiSelectBottomBar(
    selectedChats: List<ForwardRecentChatItem>,
    maxSelectionCount: Int,
    onRemoveChat: (ForwardRecentChatItem) -> Unit,
    onEditSingleInCompose: ((ForwardRecentChatItem) -> Unit)?,
    onConfirmForward: () -> Unit,
) {
    if (selectedChats.isEmpty()) return
    val isAtCap = selectedChats.size >= maxSelectionCount
    HorizontalDivider()
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag(ConversationForwardSheetTestTags.MULTI_SELECT_BAR),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PrivateSmsChipFlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 120.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag(ConversationForwardSheetTestTags.SELECTED_CHIPS_CONTAINER),
        ) {
            selectedChats.forEach { chat ->
                val removeCd = stringResource(R.string.inbox_forward_remove_selected_chat_cd, chat.displayLabel)
                PrivateSmsActionChip(
                    onClick = { onRemoveChat(chat) },
                    label = { Text(text = chat.displayLabel) },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    modifier =
                        Modifier
                            .semantics { contentDescription = removeCd }
                            .testTag(ConversationForwardSheetTestTags.selectedChip(chat.threadKey)),
                )
            }
        }
        if (isAtCap) {
            Text(
                text = stringResource(R.string.inbox_forward_selection_cap_notice, maxSelectionCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(ConversationForwardSheetTestTags.SELECTION_CAP_NOTICE),
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (selectedChats.size == 1 && onEditSingleInCompose != null) {
                OutlinedButton(
                    onClick = { onEditSingleInCompose(selectedChats.single()) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ConversationForwardSheetTestTags.EDIT_IN_COMPOSE_BUTTON),
                ) {
                    Text(text = stringResource(R.string.inbox_forward_edit_in_compose))
                }
            }
            Button(
                onClick = onConfirmForward,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ConversationForwardSheetTestTags.CONFIRM_FORWARD_BUTTON),
            ) {
                Text(text = stringResource(R.string.inbox_forward_confirm_cta, selectedChats.size))
            }
        }
    }
}
