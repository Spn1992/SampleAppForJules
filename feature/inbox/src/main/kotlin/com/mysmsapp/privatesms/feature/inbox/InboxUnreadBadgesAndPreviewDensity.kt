package com.mysmsapp.privatesms.feature.inbox

import android.content.res.Resources
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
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
        appMetadataDao
            .observeByKey(PREF_INBOX_PREVIEW_LINES)
            .map { entity ->
                InboxPreviewDensity.fromStorageValue(entity?.metadataValue)
            }.distinctUntilChanged()

    suspend fun getPreviewDensity(): InboxPreviewDensity {
        val raw =
            runCatching {
                appMetadataDao.getByKey(PREF_INBOX_PREVIEW_LINES)?.metadataValue
            }.onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        return InboxPreviewDensity.fromStorageValue(raw)
    }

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
    @JvmOverloads
    fun buildTabUnreadContentDescription(
        tabLabel: String,
        unreadCount: Int,
        resources: Resources? = null,
    ): String =
        when {
            unreadCount <= 0 -> tabLabel
            unreadCount > BADGE_OVERFLOW_CAP ->
                resources?.let { res ->
                    runCatching {
                        res.getString(
                            R.string.inbox_tab_unread_overflow_cd,
                            tabLabel,
                            BADGE_OVERFLOW_CAP,
                        )
                    }.getOrNull()
                } ?: "$tabLabel, more than $BADGE_OVERFLOW_CAP unread conversations"

            else ->
                resources?.let { res ->
                    runCatching {
                        res.getQuantityString(
                            R.plurals.inbox_tab_unread_count_cd,
                            unreadCount,
                            tabLabel,
                            unreadCount,
                        )
                    }.getOrNull()
                } ?: if (unreadCount == 1) {
                    "$tabLabel, 1 unread conversation"
                } else {
                    "$tabLabel, $unreadCount unread conversations"
                }
        }
}

/**
 * Localized Compose helper for inbox filter tab / folder chip unread TalkBack descriptions.
 */
@Composable
fun tabUnreadContentDescription(
    tabLabel: String,
    unreadCount: Int,
): String =
    when {
        unreadCount <= 0 -> tabLabel
        unreadCount > InboxUnreadBadgeCalculator.BADGE_OVERFLOW_CAP ->
            stringResource(
                R.string.inbox_tab_unread_overflow_cd,
                tabLabel,
                InboxUnreadBadgeCalculator.BADGE_OVERFLOW_CAP,
            )

        else ->
            pluralStringResource(
                R.plurals.inbox_tab_unread_count_cd,
                unreadCount,
                tabLabel,
                unreadCount,
            )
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
