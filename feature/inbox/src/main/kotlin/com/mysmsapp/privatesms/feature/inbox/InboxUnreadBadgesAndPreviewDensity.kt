package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

const val PREF_INBOX_PREVIEW_LINES = "pref_inbox_preview_lines"

/**
 * Preview line density option for inbox thread/message list rows (`1`, `2`, or `3` lines).
 * Defaults to [BALANCED] (2 lines).
 */
enum class InboxPreviewDensity(
    val maxLines: Int,
) {
    COMPACT(1),
    BALANCED(2),
    COMFORTABLE(3),
    ;

    companion object {
        val DEFAULT: InboxPreviewDensity = BALANCED

        fun fromLineCount(lines: Int?): InboxPreviewDensity =
            when (lines) {
                1 -> COMPACT
                3 -> COMFORTABLE
                else -> BALANCED
            }

        fun fromStorageValue(raw: String?): InboxPreviewDensity {
            if (raw.isNullOrBlank()) return DEFAULT
            val trimmed = raw.trim()
            trimmed.toIntOrNull()?.let { return fromLineCount(it) }
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) } ?: DEFAULT
        }
    }
}

/**
 * Encrypted `AppMetadataDao` preference store for [InboxPreviewDensity].
 */
class InboxPreviewDensityStore(
    private val appMetadataDao: AppMetadataDao,
) {
    fun observePreviewDensity(): Flow<InboxPreviewDensity> =
        appMetadataDao.observeByKey(PREF_INBOX_PREVIEW_LINES).map { entity ->
            InboxPreviewDensity.fromStorageValue(entity?.metadataValue)
        }

    suspend fun getPreviewDensity(): InboxPreviewDensity = readInboxPreviewDensity(appMetadataDao)

    suspend fun setPreviewDensity(
        density: InboxPreviewDensity,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        appMetadataDao.upsertValue(
            key = PREF_INBOX_PREVIEW_LINES,
            value = density.maxLines.toString(),
            nowMillis = nowMillis,
        )
    }
}

suspend fun readInboxPreviewDensity(appMetadataDao: AppMetadataDao?): InboxPreviewDensity {
    val raw =
        runCatching {
            appMetadataDao?.getByKey(PREF_INBOX_PREVIEW_LINES)?.metadataValue
        }.getOrNull()
    return InboxPreviewDensity.fromStorageValue(raw)
}

/**
 * Combined unread conversation counts across all [InboxFilterTab]s and non-archived custom folders
 * computed in a single pass.
 */
data class InboxUnreadBadgeCounts(
    val byTab: Map<InboxFilterTab, Int>,
    val byCustomFolder: Map<String, Int>,
)

/**
 * Pure unread badge calculation, `99+` overflow formatting, and plural TalkBack helpers
 * shared across `feature/inbox` and companion `:app` inbox tabs.
 */
object InboxUnreadBadgeCalculator {
    const val BADGE_OVERFLOW_CAP = 99
    const val BADGE_OVERFLOW_LABEL = "99+"

    /**
     * Computes unread conversation counts per [InboxFilterTab] in a single pass.
     */
    fun computeUnreadCountsByTab(threads: List<InboxThreadSummary>): Map<InboxFilterTab, Int> {
        var allMessages = 0
        var personal = 0
        var transactions = 0
        var promotions = 0
        var starred = 0
        var archived = 0
        for (thread in threads) {
            if (!thread.isUnread) continue
            allMessages += 1
            if (thread.isArchived) {
                archived += 1
                continue
            }
            when (thread.category) {
                SmsCategory.PERSONAL,
                SmsCategory.GENERAL,
                -> personal += 1
                SmsCategory.TRANSACTIONS -> transactions += 1
                SmsCategory.PROMOTIONS -> promotions += 1
                else -> Unit
            }
            if (thread.isStarred) {
                starred += 1
            }
        }
        return LinkedHashMap<InboxFilterTab, Int>(InboxFilterTab.entries.size).apply {
            put(InboxFilterTab.ALL_MESSAGES, allMessages)
            put(InboxFilterTab.PERSONAL, personal)
            put(InboxFilterTab.TRANSACTIONS, transactions)
            put(InboxFilterTab.PROMOTIONS, promotions)
            put(InboxFilterTab.STARRED, starred)
            put(InboxFilterTab.ARCHIVED, archived)
        }
    }

    /**
     * Computes unread conversation counts across all [InboxFilterTab]s and non-archived custom
     * folders in a single zero-copy pass, honoring a custom [isThreadStarred] predicate and optional
     * [normalizeFolderKey] transform.
     */
    @Suppress("CyclomaticComplexMethod")
    fun computeUnreadCountsSinglePass(
        threads: List<InboxThreadSummary>,
        isThreadStarred: (InboxThreadSummary) -> Boolean = { it.isStarred },
        normalizeFolderKey: (String) -> String = { it },
    ): InboxUnreadBadgeCounts {
        var allMessages = 0
        var personal = 0
        var transactions = 0
        var promotions = 0
        var starred = 0
        var archived = 0
        val byCustomFolder = LinkedHashMap<String, Int>()
        for (thread in threads) {
            if (!thread.isUnread) continue
            allMessages += 1
            if (thread.isArchived) {
                archived += 1
                continue
            }
            when (thread.category) {
                SmsCategory.PERSONAL,
                SmsCategory.GENERAL,
                -> personal += 1
                SmsCategory.TRANSACTIONS -> transactions += 1
                SmsCategory.PROMOTIONS -> promotions += 1
                else -> Unit
            }
            if (isThreadStarred(thread)) {
                starred += 1
            }
            val rawFolder = thread.customFolderName?.trim().orEmpty()
            if (rawFolder.isNotEmpty()) {
                val key = normalizeFolderKey(rawFolder)
                if (key.isNotEmpty()) {
                    byCustomFolder[key] = (byCustomFolder[key] ?: 0) + 1
                }
            }
        }
        val byTab =
            LinkedHashMap<InboxFilterTab, Int>(InboxFilterTab.entries.size).apply {
                put(InboxFilterTab.ALL_MESSAGES, allMessages)
                put(InboxFilterTab.PERSONAL, personal)
                put(InboxFilterTab.TRANSACTIONS, transactions)
                put(InboxFilterTab.PROMOTIONS, promotions)
                put(InboxFilterTab.STARRED, starred)
                put(InboxFilterTab.ARCHIVED, archived)
            }
        return InboxUnreadBadgeCounts(
            byTab = byTab,
            byCustomFolder = byCustomFolder,
        )
    }

    /**
     * Computes unread conversation counts per non-archived custom folder name.
     */
    fun computeUnreadCountsByCustomFolder(threads: List<InboxThreadSummary>): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (thread in threads) {
            if (thread.isArchived || !thread.isUnread) continue
            val folder = thread.customFolderName?.trim().orEmpty()
            if (folder.isEmpty()) continue
            counts[folder] = (counts[folder] ?: 0) + 1
        }
        return counts
    }

    /**
     * Formats an unread count for badge display, returning `null` when `count <= 0` (zero-count
     * hiding) and `"99+"` when `count > 99`.
     */
    fun formatUnreadBadgeCount(count: Int): String? =
        when {
            count <= 0 -> null
            count > BADGE_OVERFLOW_CAP -> BADGE_OVERFLOW_LABEL
            else -> count.toString()
        }

    /**
     * Builds a pluralized TalkBack `contentDescription` for an inbox filter tab or folder chip.
     */
    fun buildTabUnreadContentDescription(
        tabLabel: String,
        unreadCount: Int,
    ): String =
        when {
            unreadCount <= 0 -> tabLabel
            unreadCount > BADGE_OVERFLOW_CAP -> "$tabLabel, more than $BADGE_OVERFLOW_CAP unread conversations"
            unreadCount == 1 -> "$tabLabel, 1 unread conversation"
            else -> "$tabLabel, $unreadCount unread conversations"
        }
}

/**
 * Compact unread count pill badge that hides completely when [count] <= 0 and caps at `99+`.
 */
@Composable
fun InboxUnreadCountBadge(
    count: Int,
    modifier: Modifier = Modifier,
    isSelected: Boolean = false,
) {
    val formatted = InboxUnreadBadgeCalculator.formatUnreadBadgeCount(count) ?: return
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = if (isSelected) colors.primary else colors.secondaryContainer,
        modifier =
            modifier
                .widthIn(min = 20.dp)
                .testTag("inbox_unread_badge_$formatted"),
    ) {
        Text(
            text = formatted,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (isSelected) colors.onPrimary else colors.onSecondaryContainer,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * Reusable inbox filter tab / folder chip with an unread badge, preserving `>= 48.dp` touch target
 * and plural TalkBack `contentDescription`.
 */
@Composable
fun InboxFilterTabWithUnreadBadge(
    label: String,
    unreadCount: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTagPrefix: String = "inbox_filter_tab",
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val tabContentDescription =
        InboxUnreadBadgeCalculator.buildTabUnreadContentDescription(
            tabLabel = label,
            unreadCount = unreadCount,
        )
    Surface(
        shape = CircleShape,
        color = if (selected) colors.primaryContainer else colors.surfaceContainerLow,
        border =
            BorderStroke(
                width = 1.dp,
                color = if (selected) colors.primary else extended.controlBorder,
            ),
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .semantics(mergeDescendants = true) {
                    this.selected = selected
                    contentDescription = tabContentDescription
                }.clickable(
                    role = Role.Tab,
                    onClick = onClick,
                ).testTag("${testTagPrefix}_${label.lowercase().replace(' ', '_')}"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            InboxUnreadCountBadge(
                count = unreadCount,
                isSelected = selected,
            )
        }
    }
}
