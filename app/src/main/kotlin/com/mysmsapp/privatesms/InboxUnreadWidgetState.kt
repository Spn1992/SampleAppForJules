package com.mysmsapp.privatesms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import android.view.View
import android.widget.RemoteViews
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.UnreadInboxThreadSummaryProjection
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationCandidate
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.notifications.maskOtpCodesInPreviewText
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal const val MAX_WIDGET_UNREAD_ROWS = 5
private const val WIDGET_BADGE_MAX_DISPLAY = 99
private const val WIDGET_VISIBLE_UNREAD_LIMIT = WIDGET_BADGE_MAX_DISPLAY + 1
private const val WIDGET_UNREAD_PAGE_SIZE = 128
private const val WIDGET_COMPOSE_REQUEST_CODE = 7100
private const val WIDGET_OPEN_APP_REQUEST_CODE = 7101
private const val WIDGET_ROW_REQUEST_CODE_BASE = 7200
private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
internal const val DEFAULT_WIDGET_REDACTED_SNIPPET_PLACEHOLDER = "New message"

internal data class InboxWidgetRow(
    val threadKey: String,
    val threadId: Long,
    val senderAddress: String,
    val displayTitle: String,
    val snippet: String,
    val timestampEpochMs: Long,
    val unreadCount: Int,
)

internal sealed interface InboxUnreadWidgetState {
    data object Locked : InboxUnreadWidgetState

    data object PreviewsHidden : InboxUnreadWidgetState

    data object LoadError : InboxUnreadWidgetState

    data object Empty : InboxUnreadWidgetState

    data class Content(
        val totalUnreadThreads: Int,
        val rows: List<InboxWidgetRow>,
    ) : InboxUnreadWidgetState
}

internal data class InboxUnreadWidgetDependencies(
    val authSessionManager: VaultAuthSessionManager,
    val inboxThreadSummaryDao: InboxThreadSummaryDao,
    val privacyFilter: MessageNotificationPrivacyFilter,
    val contactsResolver: ContactsResolver = EmptyContactsResolver,
    val previewPreferencesStore: NotificationPreviewPreferencesStore? = null,
    val threadTriageStateDao: ThreadTriageStateDao? = null,
    val redactedSnippetPlaceholder: String = DEFAULT_WIDGET_REDACTED_SNIPPET_PLACEHOLDER,
)

internal suspend fun loadInboxUnreadWidgetState(
    isUserUnlocked: Boolean,
    dependencies: InboxUnreadWidgetDependencies,
): InboxUnreadWidgetState {
    if (!isUserUnlocked) return InboxUnreadWidgetState.Locked
    val authSessionManager = dependencies.authSessionManager
    authSessionManager.awaitHydration()
    val mustRedact =
        !authSessionManager.isAuthStateHydrated.value ||
            authSessionManager.isAppLockEnabled.value ||
            authSessionManager.hasPinStorageReadError.value
    if (mustRedact) return InboxUnreadWidgetState.Locked

    val previewPrivacyMode =
        resolveWidgetPreviewPrivacyMode(dependencies.previewPreferencesStore)
            ?: return InboxUnreadWidgetState.LoadError
    if (previewPrivacyMode.hidesSenderIdentity) {
        return InboxUnreadWidgetState.PreviewsHidden
    }

    val visibleUnread = loadVisibleUnreadSummaries(dependencies)
    if (visibleUnread.isEmpty()) return InboxUnreadWidgetState.Empty

    val topRows = visibleUnread.take(MAX_WIDGET_UNREAD_ROWS)
    val resolvedContacts =
        runCatching {
            dependencies.contactsResolver.lookupBatchByPhoneNumbers(topRows.map { it.senderAddress })
        }.getOrDefault(emptyMap())

    val rows =
        topRows.map { entity ->
            val title =
                resolvedContacts[entity.senderAddress]
                    ?.displayName
                    ?.trim()
                    .orEmpty()
                    .ifBlank { entity.senderAddress }
            val rawSnippet = entity.snippet.trim()
            val snippet =
                when {
                    previewPrivacyMode.hidesMessageContent ->
                        dependencies.redactedSnippetPlaceholder.ifBlank { DEFAULT_WIDGET_REDACTED_SNIPPET_PLACEHOLDER }
                    previewPrivacyMode.masksOtpCodes -> maskOtpCodesInPreviewText(rawSnippet)
                    else -> rawSnippet
                }
            InboxWidgetRow(
                threadKey = entity.threadKey,
                threadId = entity.threadId,
                senderAddress = entity.senderAddress,
                displayTitle = title,
                snippet = snippet,
                timestampEpochMs = entity.timestampEpochMs,
                unreadCount = entity.unreadCount,
            )
        }
    return InboxUnreadWidgetState.Content(
        totalUnreadThreads = visibleUnread.size,
        rows = rows,
    )
}

private suspend fun loadVisibleUnreadSummaries(dependencies: InboxUnreadWidgetDependencies): List<UnreadInboxThreadSummaryProjection> {
    val visibleUnread = ArrayList<UnreadInboxThreadSummaryProjection>(WIDGET_VISIBLE_UNREAD_LIMIT)
    var cursorTimestampEpochMs: Long? = null
    var cursorThreadKey: String? = null

    while (visibleUnread.size < WIDGET_VISIBLE_UNREAD_LIMIT) {
        val page =
            if (cursorTimestampEpochMs == null || cursorThreadKey == null) {
                dependencies.inboxThreadSummaryDao.getUnreadSummaries(WIDGET_UNREAD_PAGE_SIZE)
            } else {
                dependencies.inboxThreadSummaryDao.getUnreadSummariesBefore(
                    beforeTimestampEpochMs = cursorTimestampEpochMs,
                    beforeThreadKey = cursorThreadKey,
                    limit = WIDGET_UNREAD_PAGE_SIZE,
                )
            }
        if (page.isEmpty()) break

        val visiblePage =
            filterVisibleUnreadSummaries(
                unreadSummaries = page,
                privacyFilter = dependencies.privacyFilter,
                threadTriageStateDao = dependencies.threadTriageStateDao,
            )
        val remainingNeeded = WIDGET_VISIBLE_UNREAD_LIMIT - visibleUnread.size
        if (visiblePage.size <= remainingNeeded) {
            visibleUnread += visiblePage
        } else {
            visibleUnread += visiblePage.take(remainingNeeded)
        }

        if (page.size < WIDGET_UNREAD_PAGE_SIZE) break

        val last = page.last()
        if (last.timestampEpochMs == cursorTimestampEpochMs && last.threadKey == cursorThreadKey) {
            break
        }
        cursorTimestampEpochMs = last.timestampEpochMs
        cursorThreadKey = last.threadKey
    }
    return visibleUnread
}

private suspend fun resolveWidgetPreviewPrivacyMode(
    previewPreferencesStore: NotificationPreviewPreferencesStore?,
): NotificationPreviewPrivacyMode? {
    val store = previewPreferencesStore ?: return NotificationPreviewPrivacyMode.DEFAULT
    return runCatching {
        store.getMode()
    }.getOrElse { throwable ->
        if (throwable is CancellationException) throw throwable
        null
    }
}

private suspend fun filterVisibleUnreadSummaries(
    unreadSummaries: List<UnreadInboxThreadSummaryProjection>,
    privacyFilter: MessageNotificationPrivacyFilter,
    threadTriageStateDao: ThreadTriageStateDao?,
): List<UnreadInboxThreadSummaryProjection> {
    if (unreadSummaries.isEmpty()) return emptyList()
    val nonArchivedSummaries =
        if (threadTriageStateDao != null) {
            val archivedKeys =
                threadTriageStateDao
                    .getByThreadKeys(unreadSummaries.map { it.threadKey })
                    .asSequence()
                    .filter { it.isArchived }
                    .map { it.threadKey }
                    .toHashSet()
            if (archivedKeys.isEmpty()) {
                unreadSummaries
            } else {
                unreadSummaries.filterNot { it.threadKey in archivedKeys }
            }
        } else {
            unreadSummaries
        }
    if (nonArchivedSummaries.isEmpty()) return emptyList()
    val candidates =
        nonArchivedSummaries.map { summary ->
            IncomingNotificationCandidate(
                threadId = summary.threadId.takeIf { it > 0L },
                senderAddress = summary.senderAddress,
                providerMessageUri = buildSummaryCanonicalMessageUri(summary),
                messageBody = summary.snippet,
            )
        }
    val allowedFlags = privacyFilter.evaluateIncomingNotifications(candidates)
    val visible = ArrayList<UnreadInboxThreadSummaryProjection>(nonArchivedSummaries.size)
    nonArchivedSummaries.forEachIndexed { index, summary ->
        if (allowedFlags.getOrElse(index) { false }) {
            visible += summary
        }
    }
    return visible
}

private fun buildSummaryCanonicalMessageUri(summary: UnreadInboxThreadSummaryProjection): String? {
    if (summary.latestMessageRowId <= 0L) return null
    val protocol = if (summary.latestMessageIsMms) MessageProtocol.MMS else MessageProtocol.SMS
    return buildCanonicalProviderMessageUri(protocol, summary.latestMessageRowId)
}

internal object InboxUnreadWidgetRenderer {
    private val rowViewIds: List<WidgetRowViewIds> =
        listOf(
            WidgetRowViewIds(
                containerId = R.id.widget_row_0,
                senderId = R.id.widget_row_0_sender,
                timeId = R.id.widget_row_0_time,
                badgeId = R.id.widget_row_0_badge,
                snippetId = R.id.widget_row_0_snippet,
            ),
            WidgetRowViewIds(
                containerId = R.id.widget_row_1,
                senderId = R.id.widget_row_1_sender,
                timeId = R.id.widget_row_1_time,
                badgeId = R.id.widget_row_1_badge,
                snippetId = R.id.widget_row_1_snippet,
            ),
            WidgetRowViewIds(
                containerId = R.id.widget_row_2,
                senderId = R.id.widget_row_2_sender,
                timeId = R.id.widget_row_2_time,
                badgeId = R.id.widget_row_2_badge,
                snippetId = R.id.widget_row_2_snippet,
            ),
            WidgetRowViewIds(
                containerId = R.id.widget_row_3,
                senderId = R.id.widget_row_3_sender,
                timeId = R.id.widget_row_3_time,
                badgeId = R.id.widget_row_3_badge,
                snippetId = R.id.widget_row_3_snippet,
            ),
            WidgetRowViewIds(
                containerId = R.id.widget_row_4,
                senderId = R.id.widget_row_4_sender,
                timeId = R.id.widget_row_4_time,
                badgeId = R.id.widget_row_4_badge,
                snippetId = R.id.widget_row_4_snippet,
            ),
        )

    fun buildRemoteViews(
        context: Context,
        state: InboxUnreadWidgetState,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_inbox_unread)
        val openAppPendingIntent = buildOpenAppPendingIntent(context)
        views.setOnClickPendingIntent(R.id.widget_title, openAppPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_locked_container, openAppPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_empty_container, openAppPendingIntent)

        clearAllRowSlots(views)
        when (state) {
            InboxUnreadWidgetState.Locked ->
                bindRedactedState(
                    context = context,
                    views = views,
                    titleResId = R.string.widget_locked_title,
                    subtitleResId = R.string.widget_locked_subtitle,
                    showComposeButton = false,
                )
            InboxUnreadWidgetState.PreviewsHidden ->
                bindRedactedState(
                    context = context,
                    views = views,
                    titleResId = R.string.widget_previews_hidden_title,
                    subtitleResId = R.string.widget_previews_hidden_subtitle,
                    showComposeButton = true,
                )
            InboxUnreadWidgetState.LoadError ->
                bindRedactedState(
                    context = context,
                    views = views,
                    titleResId = R.string.widget_load_error_title,
                    subtitleResId = R.string.widget_load_error_subtitle,
                    showComposeButton = false,
                )
            InboxUnreadWidgetState.Empty -> bindEmptyState(context, views)
            is InboxUnreadWidgetState.Content -> bindContentState(context, views, state, nowEpochMs)
        }
        return views
    }

    private fun bindRedactedState(
        context: Context,
        views: RemoteViews,
        titleResId: Int,
        subtitleResId: Int,
        showComposeButton: Boolean,
    ) {
        views.setViewVisibility(R.id.widget_locked_container, View.VISIBLE)
        views.setViewVisibility(R.id.widget_empty_container, View.GONE)
        views.setViewVisibility(R.id.widget_rows_container, View.GONE)
        views.setViewVisibility(R.id.widget_unread_count_badge, View.GONE)
        views.setContentDescription(R.id.widget_unread_count_badge, null)
        views.setTextViewText(R.id.widget_locked_title, context.getString(titleResId))
        views.setTextViewText(R.id.widget_locked_subtitle, context.getString(subtitleResId))
        if (showComposeButton) {
            views.setViewVisibility(R.id.widget_compose_button, View.VISIBLE)
            views.setOnClickPendingIntent(R.id.widget_compose_button, buildComposePendingIntent(context))
        } else {
            views.setViewVisibility(R.id.widget_compose_button, View.GONE)
        }
    }

    private fun bindEmptyState(
        context: Context,
        views: RemoteViews,
    ) {
        views.setViewVisibility(R.id.widget_locked_container, View.GONE)
        views.setViewVisibility(R.id.widget_empty_container, View.VISIBLE)
        views.setViewVisibility(R.id.widget_rows_container, View.GONE)
        views.setViewVisibility(R.id.widget_unread_count_badge, View.GONE)
        views.setContentDescription(R.id.widget_unread_count_badge, null)
        views.setViewVisibility(R.id.widget_compose_button, View.VISIBLE)
        views.setOnClickPendingIntent(R.id.widget_compose_button, buildComposePendingIntent(context))
    }

    private fun bindContentState(
        context: Context,
        views: RemoteViews,
        state: InboxUnreadWidgetState.Content,
        nowEpochMs: Long,
    ) {
        views.setViewVisibility(R.id.widget_locked_container, View.GONE)
        views.setViewVisibility(R.id.widget_empty_container, View.GONE)
        views.setViewVisibility(R.id.widget_rows_container, View.VISIBLE)
        views.setViewVisibility(R.id.widget_compose_button, View.VISIBLE)
        views.setOnClickPendingIntent(R.id.widget_compose_button, buildComposePendingIntent(context))

        val totalUnreadText = formatWidgetBadgeCount(context, state.totalUnreadThreads)
        views.setTextViewText(R.id.widget_unread_count_badge, totalUnreadText)
        views.setContentDescription(
            R.id.widget_unread_count_badge,
            formatWidgetTotalUnreadContentDescription(context, state.totalUnreadThreads),
        )
        views.setViewVisibility(R.id.widget_unread_count_badge, View.VISIBLE)

        val limitedRows = state.rows.take(rowViewIds.size)
        limitedRows.forEachIndexed { index, row ->
            val ids = rowViewIds[index]
            views.setViewVisibility(ids.containerId, View.VISIBLE)
            views.setTextViewText(ids.senderId, row.displayTitle)
            views.setTextViewText(ids.snippetId, row.snippet)
            views.setTextViewText(ids.timeId, formatWidgetTimestamp(context, row.timestampEpochMs, nowEpochMs))
            views.setTextViewText(ids.badgeId, formatWidgetBadgeCount(context, row.unreadCount))
            views.setContentDescription(
                ids.badgeId,
                formatWidgetRowUnreadContentDescription(context, row.unreadCount),
            )
            views.setOnClickPendingIntent(
                ids.containerId,
                buildConversationPendingIntent(context, row, index),
            )
        }
    }

    private fun clearAllRowSlots(views: RemoteViews) {
        for (ids in rowViewIds) {
            views.setViewVisibility(ids.containerId, View.GONE)
            views.setTextViewText(ids.senderId, "")
            views.setTextViewText(ids.snippetId, "")
            views.setTextViewText(ids.timeId, "")
            views.setTextViewText(ids.badgeId, "")
            views.setContentDescription(ids.badgeId, null)
        }
    }

    internal fun buildComposeIntent(context: Context): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
        }

    internal fun buildConversationIntent(
        context: Context,
        row: InboxWidgetRow,
    ): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
            putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, row.threadId)
            putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, row.senderAddress)
        }

    private fun buildOpenAppPendingIntent(context: Context): PendingIntent {
        val intent =
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        return PendingIntent.getActivity(
            context,
            WIDGET_OPEN_APP_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildComposePendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            WIDGET_COMPOSE_REQUEST_CODE,
            buildComposeIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun buildConversationPendingIntent(
        context: Context,
        row: InboxWidgetRow,
        index: Int,
    ): PendingIntent =
        PendingIntent.getActivity(
            context,
            WIDGET_ROW_REQUEST_CODE_BASE + index,
            buildConversationIntent(context, row),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private data class WidgetRowViewIds(
        val containerId: Int,
        val senderId: Int,
        val timeId: Int,
        val badgeId: Int,
        val snippetId: Int,
    )
}

private fun formatWidgetBadgeCount(
    context: Context,
    count: Int,
): String =
    if (count > WIDGET_BADGE_MAX_DISPLAY) {
        context.getString(R.string.widget_unread_overflow)
    } else {
        count.coerceAtLeast(1).toString()
    }

private fun formatWidgetTotalUnreadContentDescription(
    context: Context,
    count: Int,
): String =
    if (count > WIDGET_BADGE_MAX_DISPLAY) {
        context.getString(R.string.widget_unread_conversations_overflow_cd)
    } else {
        val normalized = count.coerceAtLeast(1)
        context.resources.getQuantityString(R.plurals.widget_unread_conversations_cd, normalized, normalized)
    }

private fun formatWidgetRowUnreadContentDescription(
    context: Context,
    count: Int,
): String =
    if (count > WIDGET_BADGE_MAX_DISPLAY) {
        context.getString(R.string.widget_row_unread_messages_overflow_cd)
    } else {
        val normalized = count.coerceAtLeast(1)
        context.resources.getQuantityString(R.plurals.widget_row_unread_messages_cd, normalized, normalized)
    }

private val WIDGET_TIME_24H_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()
private val WIDGET_TIME_12H_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()
private val WIDGET_DATE_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()

private fun formatWidgetTimestamp(
    context: Context,
    timestampEpochMs: Long,
    nowEpochMs: Long,
): String {
    if (timestampEpochMs <= 0L) return ""
    val locale = Locale.getDefault()
    val formatter =
        if (nowEpochMs - timestampEpochMs < MILLIS_PER_DAY) {
            if (DateFormat.is24HourFormat(context)) {
                WIDGET_TIME_24H_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
                    DateTimeFormatter.ofPattern("HH:mm", targetLocale)
                }
            } else {
                WIDGET_TIME_12H_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
                    DateTimeFormatter.ofPattern("h:mm a", targetLocale)
                }
            }
        } else {
            WIDGET_DATE_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
                DateTimeFormatter.ofPattern("MMM d", targetLocale)
            }
        }
    return Instant
        .ofEpochMilli(timestampEpochMs)
        .atZone(ZoneId.systemDefault())
        .format(formatter)
}
