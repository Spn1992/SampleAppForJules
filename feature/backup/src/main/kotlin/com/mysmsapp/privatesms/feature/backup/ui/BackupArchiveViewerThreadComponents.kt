package com.mysmsapp.privatesms.feature.backup.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.longClickOnlyAction
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveAttachmentMetadata
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMediaPreviewTranscoder
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageProtocol
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageScope
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
import com.mysmsapp.privatesms.feature.backup.viewer.EphemeralArchiveViewerStore
import java.time.ZoneId
import java.util.Locale

internal fun extractArchiveViewerCopyableText(message: ArchiveViewerMessage): String? =
    listOfNotNull(
        message.subject?.trim()?.takeIf { it.isNotEmpty() },
        message.body.trim().takeIf { it.isNotEmpty() },
    ).takeIf { it.isNotEmpty() }
        ?.joinToString(separator = "\n")

@Composable
internal fun ArchiveViewerMessageBubble(
    message: ArchiveViewerMessage,
    locale: Locale,
    highlightTerms: List<String>,
    onCopyMessage: ((String) -> Unit)? = null,
    onLoadAttachmentPreview: (suspend (String) -> Bitmap?)? = null,
    onOpenPhotoLightbox: ((List<ArchiveAttachmentMetadata>, Int) -> Unit)? = null,
) {
    val isIncoming = message.isIncoming
    val bubbleColor = if (isIncoming) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.primaryContainer
    val textColor = if (isIncoming) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimaryContainer
    val metaColor =
        if (isIncoming) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
        }
    val highlightBg = MaterialTheme.colorScheme.tertiaryContainer
    val highlightFg = MaterialTheme.colorScheme.onTertiaryContainer
    val bubbleShape = RoundedCornerShape(16.dp)
    val copyableText = remember(message.subject, message.body) { extractArchiveViewerCopyableText(message) }
    val hapticFeedback = LocalHapticFeedback.current
    val copyLongClickLabel = stringResource(R.string.backup_viewer_copy_message_action)
    val canCopy = copyableText != null && onCopyMessage != null
    val copyModifier =
        if (canCopy) {
            Modifier
                .clip(bubbleShape)
                .longClickOnlyAction(
                    onLongClick = {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                        onCopyMessage(copyableText)
                    },
                    longClickLabel = copyLongClickLabel,
                    shape = bubbleShape,
                )
        } else {
            Modifier
        }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isIncoming) Alignment.Start else Alignment.End,
    ) {
        Surface(
            color = bubbleColor,
            shape = bubbleShape,
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(
                    modifier =
                        Modifier
                            .weight(1f, fill = false)
                            .then(copyModifier)
                            .semantics(mergeDescendants = true) {}
                            .testTag("archive_viewer_message_${message.id}")
                            .padding(
                                start = 14.dp,
                                top = 10.dp,
                                end = if (canCopy) 4.dp else 14.dp,
                                bottom = 10.dp,
                            ),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ArchiveViewerMessageBodyContent(
                        message = message,
                        locale = locale,
                        highlightTerms = highlightTerms,
                        textColor = textColor,
                        metaColor = metaColor,
                        highlightBg = highlightBg,
                        highlightFg = highlightFg,
                        onLoadAttachmentPreview = onLoadAttachmentPreview,
                        onOpenPhotoLightbox = onOpenPhotoLightbox,
                    )
                    ArchiveViewerMessageMetadataRow(
                        message = message,
                        locale = locale,
                        metaColor = metaColor,
                    )
                }
                if (canCopy) {
                    IconButton(
                        onClick = { onCopyMessage(copyableText) },
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("${BackupArchiveViewerTestTags.MESSAGE_COPY_BTN_PREFIX}${message.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = copyLongClickLabel,
                            tint = metaColor,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun ArchiveViewerMessageBodyContent(
    message: ArchiveViewerMessage,
    locale: Locale,
    highlightTerms: List<String>,
    textColor: Color,
    metaColor: Color,
    highlightBg: Color,
    highlightFg: Color,
    onLoadAttachmentPreview: (suspend (String) -> Bitmap?)? = null,
    onOpenPhotoLightbox: ((List<ArchiveAttachmentMetadata>, Int) -> Unit)? = null,
) {
    if (message.isIncoming && message.senderLabel.isNotBlank()) {
        Text(
            text = message.senderLabel,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = metaColor,
        )
    }
    if (!message.subject.isNullOrBlank()) {
        Text(
            text = message.subject,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = textColor,
        )
    }
    if (message.body.isNotBlank()) {
        val ranges =
            remember(message.body, highlightTerms) {
                if (highlightTerms.isNotEmpty()) {
                    EphemeralArchiveViewerStore.findMatchRanges(message.body, highlightTerms)
                } else {
                    emptyList()
                }
            }
        val highlightedBody =
            remember(message.body, ranges, highlightBg, highlightFg) {
                buildHighlightedText(message.body, ranges, highlightBg, highlightFg)
            }
        Text(
            text = highlightedBody,
            style = MaterialTheme.typography.bodyMedium,
            color = textColor,
        )
    }
    if (message.attachments.isNotEmpty()) {
        ArchiveViewerAttachmentList(
            attachments = message.attachments,
            isIncoming = message.isIncoming,
            locale = locale,
            onLoadAttachmentPreview = onLoadAttachmentPreview,
            onOpenPhotoLightbox = onOpenPhotoLightbox,
        )
    }
}

@Composable
private fun ArchiveViewerAttachmentList(
    attachments: List<ArchiveAttachmentMetadata>,
    isIncoming: Boolean,
    locale: Locale,
    onLoadAttachmentPreview: (suspend (String) -> Bitmap?)?,
    onOpenPhotoLightbox: ((List<ArchiveAttachmentMetadata>, Int) -> Unit)?,
) {
    val cardColors =
        resolveArchiveAttachmentCardColors(
            isIncoming = isIncoming,
            colorScheme = MaterialTheme.colorScheme,
            extendedColors = LocalPrivateSmsExtendedColors.current,
        )
    val previewablePhotos =
        remember(attachments) {
            attachments.filter { attachment ->
                !attachment.previewMediaKey.isNullOrBlank() &&
                    ArchiveMediaPreviewTranscoder.isSupportedPreviewImageMimeType(attachment.contentType)
            }
        }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        attachments.forEach { attachment ->
            val mediaKey = attachment.previewMediaKey?.takeIf { it.isNotBlank() }
            val isPreviewableImage =
                mediaKey != null &&
                    onLoadAttachmentPreview != null &&
                    ArchiveMediaPreviewTranscoder.isSupportedPreviewImageMimeType(attachment.contentType)
            if (isPreviewableImage) {
                val photoIndex = previewablePhotos.indexOfFirst { it.previewMediaKey == mediaKey }.coerceAtLeast(0)
                ArchiveAttachmentImageThumbnailCard(
                    attachment = attachment,
                    mediaKey = mediaKey,
                    locale = locale,
                    containerColor = cardColors.containerColor,
                    contentColor = cardColors.contentColor,
                    borderColor = cardColors.borderColor,
                    onLoadPreview = onLoadAttachmentPreview,
                    onClick = {
                        onOpenPhotoLightbox?.invoke(previewablePhotos, photoIndex)
                    },
                    accentColor = cardColors.accentColor,
                )
            } else {
                ArchiveAttachmentMetadataChip(
                    attachment = attachment,
                    locale = locale,
                    containerColor = cardColors.containerColor,
                    contentColor = cardColors.contentColor,
                    borderColor = cardColors.borderColor,
                )
            }
        }
    }
}

@Composable
private fun ArchiveViewerMessageMetadataRow(
    message: ArchiveViewerMessage,
    locale: Locale,
    metaColor: Color,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (message.timestampEpochMs > 0L) {
            val zoneId = ZoneId.systemDefault()
            val formattedTimestamp =
                remember(message.timestampEpochMs, locale, zoneId) {
                    formatBackupArchiveTimestamp(
                        epochMs = message.timestampEpochMs,
                        zoneId = zoneId,
                        locale = locale,
                    )
                }
            Text(
                text = formattedTimestamp,
                style = MaterialTheme.typography.labelSmall,
                color = metaColor,
            )
        }
        if (!message.simLabel.isNullOrBlank()) {
            ArchiveSimBadge(label = message.simLabel, tintColor = metaColor)
        }
        if (message.protocol == ArchiveMessageProtocol.MMS) {
            Text(
                text = stringResource(R.string.backup_viewer_badge_mms),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = metaColor,
            )
        }
        if (message.storageScope.isProtected) {
            ArchiveScopeBadge(scope = message.storageScope)
        }
    }
}

@Composable
internal fun ArchiveSimBadge(
    label: String,
    tintColor: Color,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.SimCard,
            contentDescription = null,
            tint = tintColor,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tintColor,
        )
    }
}

@Composable
internal fun ArchiveScopeBadge(scope: ArchiveMessageScope) {
    val label =
        when (scope) {
            ArchiveMessageScope.VAULT -> stringResource(R.string.backup_viewer_badge_vault)
            ArchiveMessageScope.TRASH -> stringResource(R.string.backup_viewer_badge_trash)
            ArchiveMessageScope.INBOX -> return
        }
    val icon =
        when (scope) {
            ArchiveMessageScope.VAULT -> Icons.Filled.Lock
            ArchiveMessageScope.TRASH -> Icons.Outlined.DeleteOutline
            ArchiveMessageScope.INBOX -> return
        }
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = CircleShape,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.size(11.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun ArchiveViewerThreadMessageList(
    state: BackupArchiveViewerUiState,
    locale: Locale,
    highlightTerms: List<String>,
    prefetchThreshold: Int,
    onLoadMoreMessages: () -> Unit,
    onCopyMessage: (ArchiveViewerMessage, String) -> Unit,
    onLoadAttachmentPreview: (suspend (String) -> Bitmap?)?,
    onOpenPhotoLightbox: (List<ArchiveAttachmentMetadata>, Int) -> Unit,
    loadingFooterContent: @Composable () -> Unit,
) {
    LazyColumn(
        modifier =
            Modifier
                .fillMaxSize()
                .testTag(BackupArchiveViewerTestTags.MESSAGE_LIST),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        backupArchiveThreadMessageItems(
            threadMessages = state.threadMessages,
            isLoadingMore = state.isLoadingMoreMessages,
            messageContent = { index, message ->
                if (state.hasMoreThreadMessages &&
                    !state.isLoadingMoreMessages &&
                    index >= state.threadMessages.size - prefetchThreshold
                ) {
                    LaunchedEffect(state.threadMessages.size) {
                        onLoadMoreMessages()
                    }
                }
                ArchiveViewerMessageBubble(
                    message = message,
                    locale = locale,
                    highlightTerms = highlightTerms,
                    onCopyMessage = { text -> onCopyMessage(message, text) },
                    onLoadAttachmentPreview = onLoadAttachmentPreview,
                    onOpenPhotoLightbox = onOpenPhotoLightbox,
                )
            },
            loadingFooterContent = { loadingFooterContent() },
        )
    }
}

@Composable
internal fun ArchiveAttachmentMetadataChip(
    attachment: ArchiveAttachmentMetadata,
    locale: Locale,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color? = null,
) {
    val primary = attachment.fileName.ifBlank { attachment.contentType }
    val sizeText =
        if (attachment.byteSize > 0L) formatBackupArchiveSize(attachment.byteSize, locale) else attachment.contentType
    val summary =
        if (attachment.fileName.isNotBlank() && attachment.byteSize > 0L) {
            stringResource(R.string.backup_viewer_attachment_metadata, primary, sizeText)
        } else if (attachment.byteSize > 0L) {
            stringResource(R.string.backup_viewer_attachment_metadata, attachment.contentType, sizeText)
        } else {
            primary
        }
    val relaxLineCaps = LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE
    Surface(
        color = containerColor,
        border = borderColor?.let { BorderStroke(1.dp, it) },
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.AttachFile,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor,
                maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun buildHighlightedText(
    text: String,
    ranges: List<IntRange>,
    highlightBackground: Color,
    highlightForeground: Color,
): AnnotatedString =
    if (ranges.isEmpty()) {
        AnnotatedString(text)
    } else {
        buildAnnotatedString {
            append(text)
            for (range in ranges) {
                val start = range.first.coerceIn(0, text.length)
                val end = (range.last + 1).coerceIn(start, text.length)
                if (end > start) {
                    addStyle(
                        style =
                            SpanStyle(
                                background = highlightBackground,
                                color = highlightForeground,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        start = start,
                        end = end,
                    )
                }
            }
        }
    }
