package com.mysmsapp.privatesms

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleActionRowLayout
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAccentIcon
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.decorativeSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
import com.mysmsapp.privatesms.feature.inbox.InboxPreviewDensity
import com.mysmsapp.privatesms.feature.inbox.InboxSimColorResolver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private const val ONE_MINUTE_MILLIS = 60_000L
private const val ONE_HOUR_MILLIS = 3_600_000L
private val WHITESPACE_REGEX = Regex("\\s+")

internal object StarredMessageTimeFormatters {
    private const val MONTH_DAY_PATTERN = "MMM d"
    private const val MONTH_DAY_YEAR_PATTERN = "MMM d, yyyy"
    private val monthDayFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()
    private val monthDayYearFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()

    fun monthDayFormatter(locale: Locale): DateTimeFormatter =
        monthDayFormatters.computeIfAbsent(locale) { DateTimeFormatter.ofPattern(MONTH_DAY_PATTERN, it) }

    fun monthDayYearFormatter(locale: Locale): DateTimeFormatter =
        monthDayYearFormatters.computeIfAbsent(locale) { DateTimeFormatter.ofPattern(MONTH_DAY_YEAR_PATTERN, it) }
}

internal data class StarredTimestampLabels(
    val now: String = "Now",
    val yesterday: String = "Yesterday",
    val formatMinutesAgo: (Long) -> String = { minutes -> "${minutes}m" },
)

internal fun formatStarredMessageTimestamp(
    timestampEpochMs: Long,
    nowEpochMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
    labels: StarredTimestampLabels = StarredTimestampLabels(),
): String {
    if (timestampEpochMs <= 0L) return ""
    val diffMs = (nowEpochMs - timestampEpochMs).coerceAtLeast(0L)
    if (diffMs < ONE_MINUTE_MILLIS) return labels.now
    if (diffMs < ONE_HOUR_MILLIS) return labels.formatMinutesAgo(diffMs / ONE_MINUTE_MILLIS)

    val zonedMsgDateTime = Instant.ofEpochMilli(timestampEpochMs).atZone(zoneId)
    val msgDate = zonedMsgDateTime.toLocalDate()
    val today = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId).toLocalDate()
    return when {
        msgDate == today -> TelephonyTimeFormatters.formatTimeOnly(timestampEpochMs, zoneId, locale)
        msgDate == today.minusDays(1) -> labels.yesterday
        msgDate.year == today.year -> StarredMessageTimeFormatters.monthDayFormatter(locale).format(zonedMsgDateTime)
        else -> StarredMessageTimeFormatters.monthDayYearFormatter(locale).format(zonedMsgDateTime)
    }
}

private fun computeStarredAvatarInitials(label: String): String {
    val words =
        label
            .trim()
            .split(WHITESPACE_REGEX)
            .filter { it.isNotEmpty() }
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words[0].take(2).uppercase(Locale.ROOT)
        else -> "${words[0].first()}${words[1].first()}".uppercase(Locale.ROOT)
    }
}

@Composable
internal fun InboxStarredSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .semantics { heading() },
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
@Suppress("LongParameterList")
internal fun InboxStarredMessageRow(
    item: InboxStarredMessageItem,
    parentThread: InboxThreadSummary?,
    paletteIndex: Int,
    simTintPalette: AppSimTintPalette = AppSimTintPalette(),
    previewMaxLines: Int = InboxPreviewDensity.DEFAULT.maxLines,
    nowEpochMs: Long = System.currentTimeMillis(),
    onClick: () -> Unit,
    onUnstarClick: () -> Unit,
) {
    val (avatarBg, avatarFg) = avatarPaletteFor(paletteIndex)
    val senderTitle =
        parentThread?.displayTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: item.resolvedSenderLabel.ifEmpty { item.senderAddress }
    val parentAvatarInitials = parentThread?.avatarInitials
    val avatarInitials =
        remember(parentAvatarInitials, senderTitle) {
            parentAvatarInitials?.trim()?.takeIf { it.isNotEmpty() }
                ?: computeStarredAvatarInitials(senderTitle)
        }
    val resources = LocalResources.current
    val locale = LocalLocale.current.platformLocale
    val nowLabel = stringResource(R.string.inbox_starred_timestamp_now)
    val yesterdayLabel = stringResource(R.string.inbox_starred_timestamp_yesterday)
    val nowMinuteBucket = nowEpochMs / ONE_MINUTE_MILLIS
    val formattedTimestamp =
        remember(
            item.formattedTimestamp,
            item.timestampEpochMs,
            nowMinuteBucket,
            nowLabel,
            yesterdayLabel,
            resources,
            locale,
        ) {
            item.formattedTimestamp.trim().ifEmpty {
                formatStarredMessageTimestamp(
                    timestampEpochMs = item.timestampEpochMs,
                    nowEpochMs = nowEpochMs,
                    locale = locale,
                    labels =
                        StarredTimestampLabels(
                            now = nowLabel,
                            yesterday = yesterdayLabel,
                            formatMinutesAgo = { minutes ->
                                resources.getString(R.string.inbox_starred_timestamp_minutes_ago, minutes)
                            },
                        ),
                )
            }
        }
    val resolvedSimBadgeLabel =
        remember(item, simTintPalette.availableSims, parentThread) {
            resolveStarredMessageSimBadgeLabel(
                item = item,
                availableSims = simTintPalette.availableSims,
                parentThread = parentThread,
            )
        }
    val bodyPreview = resolveStarredBodyPreview(item)
    val hasMedia = item.isMms || item.attachmentCount > 0 || item.mmsPhotoCount > 0

    AccessibleActionRowLayout(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 76.dp)
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalSpacing = 14.dp,
        verticalAlignment = Alignment.Top,
        leading = {
            StarredMessageAvatar(
                contactPhotoUri = parentThread?.contactPhotoUri,
                initials = avatarInitials,
                avatarBg = avatarBg,
                avatarFg = avatarFg,
            )
        },
        trailing = {
            IconButton(
                onClick = onUnstarClick,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag(InboxTestTags.starredMessageUnstarButton(item.messageId)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Star,
                    contentDescription = stringResource(R.string.inbox_starred_unstar_message_cd, senderTitle),
                    tint = LocalPrivateSmsExtendedColors.current.starAccent,
                    modifier =
                        Modifier
                            .size(20.dp)
                            .testTag(InboxTestTags.starredMessageStarIcon(item.messageId)),
                )
            }
        },
    ) { primaryModifier ->
        Column(
            modifier =
                primaryModifier
                    .heightIn(min = 48.dp)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = stringResource(R.string.inbox_starred_open_message_cd, senderTitle),
                        onClick = onClick,
                    ).testTag(InboxTestTags.starredMessageRow(item.messageId)),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            StarredMessageHeaderRow(
                senderTitle = senderTitle,
                formattedTimestamp = formattedTimestamp,
                isUnread = item.isUnread,
            )
            StarredMessageBodyRow(
                bodyPreview = bodyPreview,
                hasMedia = hasMedia,
                isUnread = item.isUnread,
                previewMaxLines = previewMaxLines,
            )
            if (resolvedSimBadgeLabel != null) {
                StarredMessageSimBadgeRow(
                    simBadgeLabel = resolvedSimBadgeLabel,
                    simTintPalette = simTintPalette,
                )
            }
        }
    }
}

@Composable
private fun resolveStarredBodyPreview(item: InboxStarredMessageItem): String =
    when {
        item.bodySnippet.isNotBlank() -> item.bodySnippet
        item.mmsPhotoCount > 0 ->
            pluralStringResource(
                R.plurals.inbox_starred_media_photos,
                item.mmsPhotoCount,
                item.mmsPhotoCount,
            )
        item.isMms || item.attachmentCount > 0 -> stringResource(R.string.inbox_indicator_mms)
        else -> ""
    }

@Composable
private fun StarredMessageAvatar(
    contactPhotoUri: String?,
    initials: String,
    avatarBg: Color,
    avatarFg: Color,
) {
    val context = LocalContext.current
    val avatarTargetPx = with(LocalDensity.current) { 48.dp.roundToPx() }.coerceAtLeast(1)
    val cachedPhoto =
        remember(contactPhotoUri, avatarTargetPx) {
            if (contactPhotoUri.isNullOrBlank()) {
                null
            } else {
                InboxAvatarBitmapCache.get(contactPhotoUri, avatarTargetPx)
            }
        }
    val contactPhotoBitmap by produceState<ImageBitmap?>(
        initialValue = cachedPhoto,
        key1 = contactPhotoUri,
        key2 = avatarTargetPx,
    ) {
        if (contactPhotoUri.isNullOrBlank()) {
            value = null
        } else if (value == null) {
            value =
                withContext(Dispatchers.IO) {
                    InboxAvatarBitmapCache.decodeAndCache(context, contactPhotoUri, avatarTargetPx)
                }
        }
    }
    Box(
        modifier =
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(color = avatarBg, shape = CircleShape)
                .decorativeSemantics(),
        contentAlignment = Alignment.Center,
    ) {
        val photo = contactPhotoBitmap
        if (photo != null) {
            Image(
                bitmap = photo,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .clip(CircleShape),
            )
        } else {
            Text(
                text = initials,
                style = MaterialTheme.typography.titleMedium,
                color = avatarFg,
            )
        }
    }
}

@Composable
private fun StarredMessageHeaderRow(
    senderTitle: String,
    formattedTimestamp: String,
    isUnread: Boolean,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    AdaptiveHeaderRow(
        horizontalSpacing = 8.dp,
        verticalSpacing = 4.dp,
        minWidthForInline = 200.dp,
        titleContent = { titleModifier ->
            Text(
                text = senderTitle,
                modifier = titleModifier,
                style =
                    MaterialTheme.typography.titleMedium.copy(
                        fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Medium,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = adaptiveMaxLines(),
                overflow = adaptiveTextOverflow(),
            )
        },
        trailingContent = {
            if (formattedTimestamp.isNotEmpty()) {
                Text(
                    text = formattedTimestamp,
                    style =
                        MaterialTheme.typography.bodySmall.copy(
                            fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                    color =
                        if (isUnread) {
                            extended.accentForeground
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
        },
    )
}

@Composable
private fun StarredMessageBodyRow(
    bodyPreview: String,
    hasMedia: Boolean,
    isUnread: Boolean,
    previewMaxLines: Int,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (hasMedia) {
            PrivateSmsAccentIcon(
                imageVector = Icons.Filled.Image,
                contentDescription = stringResource(R.string.inbox_indicator_mms),
                modifier =
                    Modifier
                        .padding(top = 2.dp)
                        .size(16.dp),
            )
        }
        Text(
            text = bodyPreview,
            style =
                MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Normal,
                ),
            color =
                if (isUnread) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            maxLines = previewMaxLines.coerceIn(1, 3),
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StarredMessageSimBadgeRow(
    simBadgeLabel: String,
    simTintPalette: AppSimTintPalette,
) {
    val surfaceColor = MaterialTheme.colorScheme.surface
    val isDarkTheme = surfaceColor.luminance() < 0.5f
    FlowRow(
        modifier = Modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val simColors =
            InboxSimColorResolver.resolveColorsForSimBadgeLabel(
                simBadgeLabel = simBadgeLabel,
                availableSims = simTintPalette.availableSims,
                subscriptionTints = simTintPalette.subscriptionTints,
                isDarkTheme = isDarkTheme,
                surfaceColor = surfaceColor,
            )
        InboxThreadBadge(
            text = simBadgeLabel,
            backgroundColor = simColors?.containerColor ?: MaterialTheme.colorScheme.surfaceContainer,
            contentColor = simColors?.contentColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
            bold = simColors != null,
        )
    }
}

internal data class StarredMessageUnstarMessages(
    val unstarredMessage: String,
    val unstarFailedMessage: String,
    val restarFailedMessage: String,
)

internal data class StarredMessageUnstarDependencies(
    val unstarMessage: suspend (String) -> Unit,
    val restarMessage: suspend (StarredMessageEntity) -> Unit,
    val messages: StarredMessageUnstarMessages,
    val showStatus: (message: String, isError: Boolean, undoAction: (() -> Unit)?) -> Unit,
    val nowEpochMsProvider: () -> Long = { System.currentTimeMillis() },
)

/**
 * Optimistically hides [item] via [pendingUnstarredMessageIds], unstars it on [ioDispatcher],
 * rolls back [pendingUnstarredMessageIds] immediately if unstarring fails or when Undo runs, and
 * wires an Undo callback that re-stars the message via [StarredMessageUnstarDependencies.restarMessage].
 *
 * Repeated rapid taps for the same [InboxStarredMessageItem.messageId] while already pending are
 * ignored idempotently.
 */
internal fun launchStarredMessageUnstar(
    item: InboxStarredMessageItem,
    scope: CoroutineScope,
    pendingUnstarredMessageIds: MutableState<Set<String>>,
    dependencies: StarredMessageUnstarDependencies,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    val messageId = item.messageId
    if (messageId in pendingUnstarredMessageIds.value) return
    pendingUnstarredMessageIds.value = pendingUnstarredMessageIds.value + messageId
    scope.launch {
        val result =
            withContext(ioDispatcher) {
                runCatchingNonCancellation {
                    dependencies.unstarMessage(messageId)
                }
            }
        if (result.isSuccess) {
            dependencies.showStatus(
                dependencies.messages.unstarredMessage,
                false,
                {
                    pendingUnstarredMessageIds.value = pendingUnstarredMessageIds.value - messageId
                    scope.launch {
                        val restoreResult =
                            withContext(ioDispatcher) {
                                runCatchingNonCancellation {
                                    dependencies.restarMessage(
                                        StarredMessageEntity(
                                            messageId = messageId,
                                            starredAtEpochMillis = dependencies.nowEpochMsProvider(),
                                        ),
                                    )
                                }
                            }
                        if (restoreResult.isFailure) {
                            dependencies.showStatus(
                                dependencies.messages.restarFailedMessage,
                                true,
                                null,
                            )
                        }
                    }
                },
            )
        } else {
            pendingUnstarredMessageIds.value = pendingUnstarredMessageIds.value - messageId
            dependencies.showStatus(
                dependencies.messages.unstarFailedMessage,
                true,
                null,
            )
        }
    }
}
