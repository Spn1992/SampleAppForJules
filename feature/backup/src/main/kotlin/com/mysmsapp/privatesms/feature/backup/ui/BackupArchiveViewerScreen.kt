package com.mysmsapp.privatesms.feature.backup.ui

import android.graphics.Bitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleListEmptyState
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleSearchEmptyStateCard
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsTonalButton
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.export.OtpRedactionFilter
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveAttachmentMetadata
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageScope
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerConversation
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerSearchHit
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.util.Locale

object BackupArchiveViewerTestTags {
    const val SCREEN = "archive_viewer_screen"
    const val LOADING = "archive_viewer_loading"
    const val ERROR_BANNER = "archive_viewer_error_banner"
    const val ERROR_RETRY_BTN = "archive_viewer_error_retry_btn"
    const val ERROR_BACK_BTN = "archive_viewer_error_back_btn"
    const val READ_ONLY_BADGE = "archive_viewer_read_only_badge"
    const val SEARCH_INPUT = "archive_viewer_search_input"
    const val SEARCH_CLEAR_BTN = "archive_viewer_search_clear_btn"
    const val SEARCH_LOADING = "archive_viewer_search_loading"
    const val SEARCH_EMPTY_STATE = "archive_viewer_search_empty_state"
    const val SEARCH_EMPTY_CLEAR_BTN = "archive_viewer_search_empty_clear_btn"
    const val SEARCH_RESULTS_LIST = "archive_viewer_search_results_list"
    const val SEARCH_LOADING_FOOTER = "archive_viewer_search_loading_footer"
    const val CONVERSATION_LIST = "archive_viewer_conversation_list"
    const val CONVERSATIONS_EMPTY_STATE = "archive_viewer_conversations_empty_state"
    const val CONVERSATIONS_LOADING_FOOTER = "archive_viewer_conversations_loading_footer"
    const val VAULT_LOCKED_BANNER = "archive_viewer_vault_locked_banner"
    const val UNLOCK_VAULT_BTN = "archive_viewer_unlock_vault_btn"
    const val THREAD_HEADER = "archive_viewer_thread_header"
    const val RESTORE_CONVERSATION_BTN = "archive_viewer_restore_conversation_btn"
    const val EXPORT_THREAD_BTN = "archive_viewer_export_thread_btn"
    const val EXPORT_THREAD_DIALOG = "archive_viewer_export_thread_dialog"
    const val EXPORT_THREAD_CONFIRM_BTN = "archive_viewer_export_thread_confirm_btn"
    const val EXPORT_THREAD_PROGRESS = "archive_viewer_export_thread_progress"
    const val EXPORT_THREAD_CANCEL_BTN = "archive_viewer_export_thread_cancel_btn"
    const val EXPORT_THREAD_STATUS = "archive_viewer_export_thread_status"
    const val EXPORT_THREAD_STATUS_DISMISS_BTN = "archive_viewer_export_thread_status_dismiss_btn"
    const val THREAD_LOADING = "archive_viewer_thread_loading"
    const val THREAD_EMPTY_STATE = "archive_viewer_thread_empty_state"
    const val THREAD_LOADING_FOOTER = "archive_viewer_thread_loading_footer"
    const val MESSAGE_LIST = "archive_viewer_message_list"
    const val MESSAGE_COPY_BTN_PREFIX = "archive_viewer_message_copy_"
    const val THREAD_SNACKBAR_HOST = "archive_viewer_thread_snackbar_host"
    const val PHOTO_LIGHTBOX_PREFIX = "archive_viewer_photo_lightbox"
}

private const val PAGE_PREFETCH_THRESHOLD = 8

internal data class ArchiveViewerClipboardPolicy(
    val isSensitive: Boolean,
    val autoClearDelaySeconds: Int,
) {
    constructor(
        message: ArchiveViewerMessage,
        copyableText: String,
        otpClipboardAutoClearSeconds: Int,
    ) : this(
        isSensitive =
            message.storageScope.isProtected ||
                OtpRedactionFilter.redactOtps(copyableText) != copyableText,
        autoClearDelaySeconds =
            when {
                message.storageScope.isProtected ->
                    otpClipboardAutoClearSeconds.coerceAtLeast(0).takeIf { it > 0 }
                        ?: RECOVERY_KEY_CLIPBOARD_AUTO_CLEAR_SECONDS
                OtpRedactionFilter.redactOtps(copyableText) != copyableText ->
                    otpClipboardAutoClearSeconds.coerceAtLeast(0)
                else -> 0
            },
    )
}

@Composable
@Suppress("LongParameterList")
internal fun BackupArchiveViewerScreen(
    state: BackupArchiveViewerUiState,
    onSearchQueryChange: (String) -> Unit,
    onLoadMoreConversations: () -> Unit,
    onLoadMoreSearchHits: () -> Unit,
    onOpenConversation: (conversationKey: String, highlightQuery: String?) -> Unit,
    onLoadMoreMessages: () -> Unit,
    onRestoreConversation: (String) -> Unit,
    onRequestUnlockVault: () -> Unit,
    onOpenThreadExportDialog: () -> Unit = {},
    onDismissThreadExportDialog: () -> Unit = {},
    onConfirmThreadExport: (PlaintextExportFormat) -> Unit = {},
    onCancelThreadExport: () -> Unit = {},
    onDismissThreadExportStatus: () -> Unit = {},
    onRetry: () -> Unit = {},
    onCloseViewer: () -> Unit = {},
    otpClipboardAutoClearSeconds: Int = 0,
    onCopyMessageText: ((String) -> Boolean)? = null,
    onLoadAttachmentPreview: (suspend (String) -> Bitmap?)? = null,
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
            !state.errorMessage.isNullOrBlank() ->
                ArchiveViewerErrorState(
                    errorMessage = state.errorMessage,
                    onRetry = onRetry,
                    onCloseViewer = onCloseViewer,
                )
            state.isInThreadReader ->
                ArchiveViewerThreadReaderContent(
                    state = state,
                    onLoadMoreMessages = onLoadMoreMessages,
                    onRestoreConversation = onRestoreConversation,
                    onOpenThreadExportDialog = onOpenThreadExportDialog,
                    onDismissThreadExportDialog = onDismissThreadExportDialog,
                    onConfirmThreadExport = onConfirmThreadExport,
                    onCancelThreadExport = onCancelThreadExport,
                    onDismissThreadExportStatus = onDismissThreadExportStatus,
                    otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
                    onCopyMessageText = onCopyMessageText,
                    onLoadAttachmentPreview = onLoadAttachmentPreview,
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
            modifier = Modifier.semantics { heading() },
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
private fun ArchiveViewerErrorState(
    errorMessage: String,
    onRetry: () -> Unit,
    onCloseViewer: () -> Unit,
) {
    AccessibleStatePlaceholder(
        kind = AccessibleStatePlaceholderKind.Error,
        icon = Icons.Outlined.ErrorOutline,
        title = stringResource(R.string.backup_viewer_error_title),
        message = errorMessage,
        modifier =
            Modifier
                .fillMaxSize()
                .testTag(BackupArchiveViewerTestTags.ERROR_BANNER),
        actionContent = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateSmsPrimaryButton(
                    onClick = onRetry,
                    modifier = Modifier.testTag(BackupArchiveViewerTestTags.ERROR_RETRY_BTN),
                ) {
                    Text(
                        text = stringResource(R.string.backup_viewer_error_retry_btn),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                PrivateSmsTonalButton(
                    onClick = onCloseViewer,
                    modifier = Modifier.testTag(BackupArchiveViewerTestTags.ERROR_BACK_BTN),
                ) {
                    Text(
                        text = stringResource(R.string.backup_viewer_error_back_btn),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        },
    )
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
    val relaxLineCaps = LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AdaptiveHeaderRow(
            titleContent = { titleModifier ->
                Column(modifier = titleModifier) {
                    Text(
                        text = state.archiveDisplayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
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
            },
            trailingContent = {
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
            },
        )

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
            BackupVaultLockedBanner(
                message = stringResource(R.string.backup_viewer_vault_locked_banner),
                onRequestUnlockVault = onRequestUnlockVault,
                bannerTestTag = BackupArchiveViewerTestTags.VAULT_LOCKED_BANNER,
                unlockButtonTestTag = BackupArchiveViewerTestTags.UNLOCK_VAULT_BTN,
            )
        }
    }

    HorizontalDivider(color = extendedColors.cardBorder)

    if (state.searchQuery.isNotBlank()) {
        ArchiveViewerSearchResultsList(
            state = state,
            locale = locale,
            onClearSearch = { onSearchQueryChange("") },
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
private fun ArchiveViewerPagedConversationList(
    state: BackupArchiveViewerUiState,
    locale: Locale,
    onLoadMoreConversations: () -> Unit,
    onOpenConversation: (String) -> Unit,
) {
    if (state.conversations.isEmpty()) {
        AccessibleListEmptyState(
            icon = Icons.Outlined.Forum,
            title = stringResource(R.string.backup_viewer_empty_conversations_title),
            message = stringResource(R.string.backup_viewer_empty_conversations),
            modifier =
                Modifier
                    .fillMaxSize()
                    .testTag(BackupArchiveViewerTestTags.CONVERSATIONS_EMPTY_STATE),
        )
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
        backupArchiveConversationItems(
            conversations = state.conversations,
            isLoadingMore = state.isLoadingMoreConversations,
            rowContent = { index, conversation ->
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
            },
            loadingFooterContent = {
                ArchiveViewerPaginationFooter(
                    contentDescription = stringResource(R.string.backup_viewer_loading_more_conversations_cd),
                    testTag = BackupArchiveViewerTestTags.CONVERSATIONS_LOADING_FOOTER,
                )
            },
        )
    }
}

@Composable
private fun ArchiveViewerConversationRow(
    conversation: ArchiveViewerConversation,
    locale: Locale,
    onClick: () -> Unit,
) {
    val openConversationLabel =
        stringResource(
            R.string.backup_viewer_open_conversation_action,
            conversation.displayLabel.ifBlank { conversation.conversationKey },
        )
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = PrivateSmsInteractiveSurfaceDefaults.border(),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(
                    onClickLabel = openConversationLabel,
                    role = Role.Button,
                    onClick = onClick,
                ).testTag("archive_viewer_conv_row_${conversation.conversationKey}"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val relaxLineCaps = LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE
            AdaptiveHeaderRow(
                titleContent = { titleModifier ->
                    Text(
                        text = conversation.displayLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = titleModifier,
                    )
                },
                trailingContent = {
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
                },
            )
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
    onClearSearch: () -> Unit,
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
        if (state.isSearching && state.searchHits.isEmpty()) {
            AccessibleStatePlaceholder(
                kind = AccessibleStatePlaceholderKind.Loading,
                message = stringResource(R.string.backup_viewer_searching),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag(BackupArchiveViewerTestTags.SEARCH_LOADING),
            )
            return
        }
        if (state.searchHits.isEmpty() && !state.isSearching) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                AccessibleSearchEmptyStateCard(
                    title = stringResource(R.string.backup_viewer_empty_search_title),
                    message = stringResource(R.string.backup_viewer_empty_search),
                    modifier = Modifier.testTag(BackupArchiveViewerTestTags.SEARCH_EMPTY_STATE),
                ) {
                    OutlinedButton(
                        onClick = onClearSearch,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(BackupArchiveViewerTestTags.SEARCH_EMPTY_CLEAR_BTN),
                    ) {
                        Text(text = stringResource(R.string.backup_viewer_search_clear_cd))
                    }
                }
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
            backupArchiveSearchHitItems(
                searchHits = state.searchHits,
                isSearching = state.isSearching,
                hitContent = { index, hit ->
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
                },
                loadingFooterContent = {
                    ArchiveViewerPaginationFooter(
                        contentDescription = stringResource(R.string.backup_viewer_loading_more_search_cd),
                        testTag = BackupArchiveViewerTestTags.SEARCH_LOADING_FOOTER,
                    )
                },
            )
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
    val openSearchHitLabel =
        stringResource(
            R.string.backup_viewer_open_search_hit_action,
            hit.senderLabel.ifBlank { hit.senderAddress },
        )
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = PrivateSmsInteractiveSurfaceDefaults.border(),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(
                    onClickLabel = openSearchHitLabel,
                    role = Role.Button,
                    onClick = onClick,
                ).testTag("archive_viewer_search_hit_${hit.messageId}"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val highlightedSender =
                remember(hit.senderLabel, hit.senderMatchRanges, highlightColor, highlightTextColor) {
                    buildHighlightedText(hit.senderLabel, hit.senderMatchRanges, highlightColor, highlightTextColor)
                }
            AdaptiveHeaderRow(
                titleContent = { titleModifier ->
                    Text(
                        text = highlightedSender,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = titleModifier,
                    )
                },
                trailingContent = {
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
                },
            )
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
@Suppress("LongParameterList")
private fun ArchiveViewerThreadReaderContent(
    state: BackupArchiveViewerUiState,
    onLoadMoreMessages: () -> Unit,
    onRestoreConversation: (String) -> Unit,
    onOpenThreadExportDialog: () -> Unit = {},
    onDismissThreadExportDialog: () -> Unit = {},
    onConfirmThreadExport: (PlaintextExportFormat) -> Unit = {},
    onCancelThreadExport: () -> Unit = {},
    onDismissThreadExportStatus: () -> Unit = {},
    otpClipboardAutoClearSeconds: Int = 0,
    onCopyMessageText: ((String) -> Boolean)? = null,
    onLoadAttachmentPreview: (suspend (String) -> Bitmap?)? = null,
) {
    val conversationKey = state.selectedConversationKey ?: return
    val locale = LocalLocale.current.platformLocale
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val clipboardLabel = stringResource(R.string.backup_viewer_copy_message_clipboard_label)
    val copiedSnackbarMessage = stringResource(R.string.backup_viewer_message_copied_snackbar)
    val copyFailedSnackbarMessage = stringResource(R.string.backup_viewer_message_copy_failed_snackbar)
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    var savedLightboxSelection by rememberSaveable(
        conversationKey,
        stateSaver = SavedArchivePhotoLightboxSelectionSaver,
    ) {
        mutableStateOf<SavedArchivePhotoLightboxSelection?>(null)
    }
    val visiblePreviewPhotosByKey = rememberVisiblePreviewPhotosByKey(state.threadMessages)
    val visiblePreviewMediaKeys = visiblePreviewPhotosByKey.keys
    val lightboxState =
        remember(savedLightboxSelection, visiblePreviewPhotosByKey) {
            savedLightboxSelection?.resolveToLightboxState(visiblePreviewPhotosByKey)
        }
    ArchiveViewerLightboxGuardEffect(
        isVaultUnlocked = state.isVaultUnlocked,
        visiblePreviewMediaKeys = visiblePreviewMediaKeys,
        lightboxState = lightboxState,
        onDismiss = { savedLightboxSelection = null },
        hasSavedSelection = savedLightboxSelection != null,
        isLoadingMessages = state.isLoadingMoreMessages,
    )
    val handleCopyMessage: (ArchiveViewerMessage, String) -> Unit = { message, text ->
        val policy =
            ArchiveViewerClipboardPolicy(
                message = message,
                copyableText = text,
                otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
            )
        val copied =
            if (onCopyMessageText != null) {
                onCopyMessageText(text)
            } else {
                SensitiveClipboardCopier.copyText(
                    context = context,
                    label = clipboardLabel,
                    text = text,
                    isSensitive = policy.isSensitive,
                    autoClearDelaySeconds = policy.autoClearDelaySeconds,
                )
            }
        val feedbackMessage =
            when {
                !copied -> copyFailedSnackbarMessage
                policy.autoClearDelaySeconds > 0 ->
                    resources.getString(
                        R.string.backup_viewer_message_copied_auto_clear_snackbar,
                        policy.autoClearDelaySeconds,
                    )
                else -> copiedSnackbarMessage
            }
        coroutineScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = feedbackMessage,
                duration = SnackbarDuration.Short,
            )
        }
    }
    val highlightTerms =
        remember(state.threadHighlightQuery) {
            extractArchiveViewerHighlightTerms(state.threadHighlightQuery)
        }

    val showHeader = shouldShowArchiveViewerThreadHeader(state)

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (showHeader) {
                ArchiveViewerThreadHeader(
                    state = state,
                    conversationKey = conversationKey,
                    onRestoreConversation = onRestoreConversation,
                    onOpenThreadExportDialog = onOpenThreadExportDialog,
                    onCancelThreadExport = onCancelThreadExport,
                    onDismissThreadExportStatus = onDismissThreadExportStatus,
                )
                HorizontalDivider(color = extendedColors.cardBorder)
            }

            ArchiveViewerThreadBodyContent(
                state = state,
                locale = locale,
                highlightTerms = highlightTerms,
                onLoadMoreMessages = onLoadMoreMessages,
                onCopyMessage = handleCopyMessage,
                onLoadAttachmentPreview = onLoadAttachmentPreview,
                onOpenPhotoLightbox = { photos, index ->
                    val keys = photos.mapNotNull { it.previewMediaKey?.takeIf(String::isNotBlank) }
                    if (keys.isNotEmpty()) {
                        savedLightboxSelection =
                            SavedArchivePhotoLightboxSelection(
                                photoMediaKeys = keys,
                                activeIndex = index.coerceIn(0, keys.lastIndex),
                                openedWhileVaultUnlocked = state.isVaultUnlocked,
                            )
                    }
                },
            )
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag(BackupArchiveViewerTestTags.THREAD_SNACKBAR_HOST),
        )
    }

    if (state.showThreadExportDialog) {
        ArchiveViewerThreadExportConfirmationDialog(
            onDismiss = onDismissThreadExportDialog,
            onConfirm = onConfirmThreadExport,
        )
    }

    val activeLightbox =
        lightboxState?.takeIf { it.isValidFor(state.isVaultUnlocked, visiblePreviewMediaKeys) }
    if (activeLightbox != null && onLoadAttachmentPreview != null) {
        ArchiveViewerPhotoLightboxDialog(
            photos = activeLightbox.photos,
            initialIndex = activeLightbox.initialIndex,
            onLoadAttachmentPreview = onLoadAttachmentPreview,
            onDismiss = { savedLightboxSelection = null },
            onActivePageChanged = { activeIndex ->
                val current = savedLightboxSelection
                if (current != null && current.activeIndex != activeIndex) {
                    savedLightboxSelection =
                        current.copy(activeIndex = activeIndex.coerceIn(0, current.photoMediaKeys.lastIndex))
                }
            },
        )
    }
}

@Composable
@Suppress("LongParameterList")
private fun ArchiveViewerThreadBodyContent(
    state: BackupArchiveViewerUiState,
    locale: Locale,
    highlightTerms: List<String>,
    onLoadMoreMessages: () -> Unit,
    onCopyMessage: (ArchiveViewerMessage, String) -> Unit,
    onLoadAttachmentPreview: (suspend (String) -> Bitmap?)?,
    onOpenPhotoLightbox: (List<ArchiveAttachmentMetadata>, Int) -> Unit,
) {
    when {
        state.threadMessages.isEmpty() && state.isLoadingMoreMessages -> {
            AccessibleStatePlaceholder(
                kind = AccessibleStatePlaceholderKind.Loading,
                message = stringResource(R.string.backup_viewer_loading_thread),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag(BackupArchiveViewerTestTags.THREAD_LOADING),
            )
        }
        state.threadMessages.isEmpty() -> {
            AccessibleListEmptyState(
                icon = Icons.Outlined.ChatBubbleOutline,
                title = stringResource(R.string.backup_viewer_empty_thread_title),
                message = stringResource(R.string.backup_viewer_empty_thread),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag(BackupArchiveViewerTestTags.THREAD_EMPTY_STATE),
            )
        }
        else -> {
            ArchiveViewerThreadMessageList(
                state = state,
                locale = locale,
                highlightTerms = highlightTerms,
                prefetchThreshold = PAGE_PREFETCH_THRESHOLD,
                onLoadMoreMessages = onLoadMoreMessages,
                onCopyMessage = onCopyMessage,
                onLoadAttachmentPreview = onLoadAttachmentPreview,
                onOpenPhotoLightbox = { photos, index ->
                    if (onLoadAttachmentPreview != null && photos.isNotEmpty()) {
                        onOpenPhotoLightbox(photos, index)
                    }
                },
                loadingFooterContent = {
                    ArchiveViewerPaginationFooter(
                        contentDescription = stringResource(R.string.backup_viewer_loading_more_messages_cd),
                        testTag = BackupArchiveViewerTestTags.THREAD_LOADING_FOOTER,
                    )
                },
            )
        }
    }
}
