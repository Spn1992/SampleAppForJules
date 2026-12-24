package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageScope
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerConversation
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerSearchHit
import com.mysmsapp.privatesms.feature.backup.viewer.EphemeralArchiveViewerStore
import java.time.ZoneId
import java.util.Locale

object BackupArchiveViewerTestTags {
    const val SCREEN = "archive_viewer_screen"
    const val LOADING = "archive_viewer_loading"
    const val ERROR_BANNER = "archive_viewer_error_banner"
    const val READ_ONLY_BADGE = "archive_viewer_read_only_badge"
    const val SEARCH_INPUT = "archive_viewer_search_input"
    const val SEARCH_CLEAR_BTN = "archive_viewer_search_clear_btn"
    const val SEARCH_RESULTS_LIST = "archive_viewer_search_results_list"
    const val CONVERSATION_LIST = "archive_viewer_conversation_list"
    const val VAULT_LOCKED_BANNER = "archive_viewer_vault_locked_banner"
    const val UNLOCK_VAULT_BTN = "archive_viewer_unlock_vault_btn"
    const val THREAD_HEADER = "archive_viewer_thread_header"
    const val THREAD_BACK_BTN = "archive_viewer_thread_back_btn"
    const val RESTORE_CONVERSATION_BTN = "archive_viewer_restore_conversation_btn"
    const val MESSAGE_LIST = "archive_viewer_message_list"
}

private const val PAGE_PREFETCH_THRESHOLD = 8

@Composable
@Suppress("LongParameterList")
internal fun BackupArchiveViewerScreen(
    state: BackupArchiveViewerUiState,
    onSearchQueryChange: (String) -> Unit,
    onLoadMoreConversations: () -> Unit,
    onLoadMoreSearchHits: () -> Unit,
    onOpenConversation: (conversationKey: String, highlightQuery: String?) -> Unit,
    onBackToConversations: () -> Unit,
    onLoadMoreMessages: () -> Unit,
    onRestoreConversation: (String) -> Unit,
    onRequestUnlockVault: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Always enforce FLAG_SECURE on all archive viewer screens so archived messages and OTPs
    // never appear in screenshots or Recents previews.
    FlagSecureScreenEffect(enabled = true)

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .testTag(BackupArchiveViewerTestTags.SCREEN),
    ) {
        when {
            state.isIndexing -> ArchiveViewerIndexingState(archiveDisplayName = state.archiveDisplayName)
            !state.errorMessage.isNullOrBlank() -> ArchiveViewerErrorState(errorMessage = state.errorMessage)
            state.isInThreadReader ->
                ArchiveViewerThreadReaderContent(
                    state = state,
                    onBackToConversations = onBackToConversations,
                    onLoadMoreMessages = onLoadMoreMessages,
                    onRestoreConversation = onRestoreConversation,
                )
            else ->
                ArchiveViewerConversationListContent(
                    state = state,
                    onSearchQueryChange = onSearchQueryChange,
                    onLoadMoreConversations = onLoadMoreConversations,
                    onLoadMoreSearchHits = onLoadMoreSearchHits,
                    onOpenConversation = onOpenConversation,
                    onRequestUnlockVault = onRequestUnlockVault,
                )
        }
    }
}

@Composable
private fun ArchiveViewerIndexingState(archiveDisplayName: String) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(24.dp)
                .testTag(BackupArchiveViewerTestTags.LOADING),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = archiveDisplayName,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        AccessibleProgressIndicator(
            contentDescription = stringResource(R.string.backup_viewer_loading_cd),
            variant = AccessibleProgressIndicatorVariant.Linear,
            modifier = Modifier.fillMaxWidth(),
            color = LocalPrivateSmsExtendedColors.current.accentForeground,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
        Text(
            text = stringResource(R.string.backup_viewer_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun ArchiveViewerErrorState(errorMessage: String) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
    ) {
        AccessibleStatusBanner(
            message = errorMessage,
            severity = AccessibleStatusBannerSeverity.Error,
            modifier = Modifier.testTag(BackupArchiveViewerTestTags.ERROR_BANNER),
        )
    }
}

@Composable
@Suppress("LongParameterList")
private fun ArchiveViewerConversationListContent(
    state: BackupArchiveViewerUiState,
    onSearchQueryChange: (String) -> Unit,
    onLoadMoreConversations: () -> Unit,
    onLoadMoreSearchHits: () -> Unit,
    onOpenConversation: (conversationKey: String, highlightQuery: String?) -> Unit,
    onRequestUnlockVault: () -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    val extendedColors = LocalPrivateSmsExtendedColors.current

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.archiveDisplayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.backup_viewer_conversation_summary,
                            state.totalConversations,
                            state.totalConversations,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = CircleShape,
                modifier = Modifier.testTag(BackupArchiveViewerTestTags.READ_ONLY_BADGE),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Visibility,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.backup_viewer_read_only_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }

        PrivateSmsSearchField(
            value = state.searchQuery,
            onValueChange = onSearchQueryChange,
            label = stringResource(R.string.backup_viewer_search_placeholder),
            placeholder = stringResource(R.string.backup_viewer_search_placeholder),
            clearButtonContentDescription = stringResource(R.string.backup_viewer_search_clear_cd),
            clearButtonTestTag = BackupArchiveViewerTestTags.SEARCH_CLEAR_BTN,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(BackupArchiveViewerTestTags.SEARCH_INPUT),
        )

        if (state.showVaultUnlockBanner && !state.isVaultUnlocked && state.hiddenProtectedMessageCount > 0) {
            ArchiveViewerVaultLockedBanner(onRequestUnlockVault = onRequestUnlockVault)
        }
    }

    HorizontalDivider(color = extendedColors.cardBorder)

    if (state.searchQuery.isNotBlank()) {
        ArchiveViewerSearchResultsList(
            state = state,
            locale = locale,
            onLoadMoreSearchHits = onLoadMoreSearchHits,
            onOpenConversation = onOpenConversation,
        )
    } else {
        ArchiveViewerPagedConversationList(
            state = state,
            locale = locale,
            onLoadMoreConversations = onLoadMoreConversations,
            onOpenConversation = { convKey -> onOpenConversation(convKey, null) },
        )
    }
}

@Composable
private fun ArchiveViewerVaultLockedBanner(onRequestUnlockVault: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(BackupArchiveViewerTestTags.VAULT_LOCKED_BANNER),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.backup_viewer_vault_locked_banner),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            OutlinedButton(
                onClick = onRequestUnlockVault,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.onTertiaryContainer),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(BackupArchiveViewerTestTags.UNLOCK_VAULT_BTN),
            ) {
                Text(
                    text = stringResource(R.string.backup_viewer_unlock_vault_btn),
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        }
    }
}

@Composable
private fun ArchiveViewerPagedConversationList(
    state: BackupArchiveViewerUiState,
    locale: Locale,
    onLoadMoreConversations: () -> Unit,
    onOpenConversation: (String) -> Unit,
) {
    if (state.conversations.isEmpty()) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.backup_viewer_empty_conversations),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    LazyColumn(
        modifier =
            Modifier
                .fillMaxSize()
                .testTag(BackupArchiveViewerTestTags.CONVERSATION_LIST),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(
            items = state.conversations,
            key = { _, item -> item.conversationKey },
        ) { index, conversation ->
            if (state.hasMoreConversations &&
                !state.isLoadingMoreConversations &&
                index >= state.conversations.size - PAGE_PREFETCH_THRESHOLD
            ) {
                LaunchedEffect(state.conversations.size) {
                    onLoadMoreConversations()
                }
            }
            ArchiveViewerConversationRow(
                conversation = conversation,
                locale = locale,
                onClick = { onOpenConversation(conversation.conversationKey) },
            )
        }
    }
}

@Composable
private fun ArchiveViewerConversationRow(
    conversation: ArchiveViewerConversation,
    locale: Locale,
    onClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = PrivateSmsInteractiveSurfaceDefaults.border(),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(onClick = onClick)
                .testTag("archive_viewer_conv_row_${conversation.conversationKey}"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = conversation.displayLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                if (conversation.latestTimestampEpochMs > 0L) {
                    val zoneId = ZoneId.systemDefault()
                    val formattedTimestamp =
                        remember(conversation.latestTimestampEpochMs, locale, zoneId) {
                            formatBackupArchiveTimestamp(
                                epochMs = conversation.latestTimestampEpochMs,
                                zoneId = zoneId,
                                locale = locale,
                            )
                        }
                    Text(
                        text = formattedTimestamp,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (conversation.latestSnippet.isNotBlank()) {
                Text(
                    text = conversation.latestSnippet,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.backup_scope_conversation_message_count,
                            conversation.messageCount,
                            conversation.messageCount,
                        ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (conversation.hasVaultMessages) {
                    ArchiveScopeBadge(scope = ArchiveMessageScope.VAULT)
                }
                if (conversation.hasTrashMessages) {
                    ArchiveScopeBadge(scope = ArchiveMessageScope.TRASH)
                }
            }
        }
    }
}

@Composable
private fun ArchiveViewerSearchResultsList(
    state: BackupArchiveViewerUiState,
    locale: Locale,
    onLoadMoreSearchHits: () -> Unit,
    onOpenConversation: (conversationKey: String, highlightQuery: String?) -> Unit,
) {
    val highlightColor = MaterialTheme.colorScheme.primaryContainer
    val highlightTextColor = MaterialTheme.colorScheme.onPrimaryContainer

    Column(modifier = Modifier.fillMaxSize()) {
        if (state.searchTotalCount > 0) {
            Text(
                text =
                    pluralStringResource(
                        R.plurals.backup_viewer_search_results_count,
                        state.searchTotalCount,
                        state.searchTotalCount,
                    ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (state.searchHits.isEmpty() && !state.isSearching) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.backup_viewer_empty_search),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return
        }
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .testTag(BackupArchiveViewerTestTags.SEARCH_RESULTS_LIST),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(
                items = state.searchHits,
                key = { _, hit -> hit.messageId },
            ) { index, hit ->
                if (state.hasMoreSearchHits &&
                    !state.isSearching &&
                    index >= state.searchHits.size - PAGE_PREFETCH_THRESHOLD
                ) {
                    LaunchedEffect(state.searchHits.size) {
                        onLoadMoreSearchHits()
                    }
                }
                ArchiveViewerSearchHitCard(
                    hit = hit,
                    locale = locale,
                    highlightColor = highlightColor,
                    highlightTextColor = highlightTextColor,
                    onClick = { onOpenConversation(hit.conversationKey, state.searchQuery) },
                )
            }
        }
    }
}

@Composable
private fun ArchiveViewerSearchHitCard(
    hit: ArchiveViewerSearchHit,
    locale: Locale,
    highlightColor: Color,
    highlightTextColor: Color,
    onClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = PrivateSmsInteractiveSurfaceDefaults.border(),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(onClick = onClick)
                .testTag("archive_viewer_search_hit_${hit.messageId}"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val highlightedSender =
                    remember(hit.senderLabel, hit.senderMatchRanges, highlightColor, highlightTextColor) {
                        buildHighlightedText(hit.senderLabel, hit.senderMatchRanges, highlightColor, highlightTextColor)
                    }
                Text(
                    text = highlightedSender,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (hit.timestampEpochMs > 0L) {
                    val zoneId = ZoneId.systemDefault()
                    val formattedTimestamp =
                        remember(hit.timestampEpochMs, locale, zoneId) {
                            formatBackupArchiveTimestamp(
                                epochMs = hit.timestampEpochMs,
                                zoneId = zoneId,
                                locale = locale,
                            )
                        }
                    Text(
                        text = formattedTimestamp,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val highlightedBody =
                remember(hit.body, hit.bodyMatchRanges, highlightColor, highlightTextColor) {
                    buildHighlightedText(hit.body, hit.bodyMatchRanges, highlightColor, highlightTextColor)
                }
            Text(
                text = highlightedBody,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (hit.storageScope.isProtected) {
                ArchiveScopeBadge(scope = hit.storageScope)
            }
        }
    }
}

@Composable
private fun ArchiveViewerThreadReaderContent(
    state: BackupArchiveViewerUiState,
    onBackToConversations: () -> Unit,
    onLoadMoreMessages: () -> Unit,
    onRestoreConversation: (String) -> Unit,
) {
    val conversationKey = state.selectedConversationKey ?: return
    val locale = LocalLocale.current.platformLocale
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val highlightTerms =
        remember(state.threadHighlightQuery) {
            if (state.threadHighlightQuery.isNotBlank()) {
                EphemeralArchiveViewerStore.extractSearchTerms(state.threadHighlightQuery)
            } else {
                emptyList()
            }
        }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag(BackupArchiveViewerTestTags.THREAD_HEADER),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(
                    onClick = onBackToConversations,
                    modifier = Modifier.testTag(BackupArchiveViewerTestTags.THREAD_BACK_BTN),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.backup_viewer_back_to_conversations_cd),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.selectedConversationLabel.ifBlank { conversationKey },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text =
                            pluralStringResource(
                                R.plurals.backup_scope_conversation_message_count,
                                state.threadTotalMessageCount,
                                state.threadTotalMessageCount,
                            ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (state.canRestoreConversation) {
                Button(
                    onClick = { onRestoreConversation(conversationKey) },
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = extendedColors.primaryAction.container,
                            contentColor = extendedColors.primaryAction.content,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(BackupArchiveViewerTestTags.RESTORE_CONVERSATION_BTN),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Restore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.backup_viewer_restore_conversation_btn),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }

        HorizontalDivider(color = extendedColors.cardBorder)

        if (state.threadMessages.isEmpty()) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.backup_viewer_empty_thread),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag(BackupArchiveViewerTestTags.MESSAGE_LIST),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(
                    items = state.threadMessages,
                    key = { _, msg -> msg.id },
                ) { index, message ->
                    if (state.hasMoreThreadMessages &&
                        !state.isLoadingMoreMessages &&
                        index >= state.threadMessages.size - PAGE_PREFETCH_THRESHOLD
                    ) {
                        LaunchedEffect(state.threadMessages.size) {
                            onLoadMoreMessages()
                        }
                    }
                    ArchiveViewerMessageBubble(
                        message = message,
                        locale = locale,
                        highlightTerms = highlightTerms,
                    )
                }
            }
        }
    }
}
