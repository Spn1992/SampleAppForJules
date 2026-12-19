package com.mysmsapp.privatesms.feature.inbox

import android.content.res.Resources
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlin.math.max

const val PREF_UNANSWERED_NUDGES_ENABLED = "pref_unanswered_nudges_enabled"
private const val UNANSWERED_NUDGE_STATE_PREFIX = "unanswered_nudge_state:"

enum class UnansweredNudgeType {
    REPLY,
    FOLLOW_UP,
}

data class UnansweredNudgeInput(
    val threadKey: String,
    val category: SmsCategory,
    val isArchived: Boolean = false,
    val isMuted: Boolean = false,
    val isOtp: Boolean = false,
    val hasAutoPayNotice: Boolean = false,
    val hasDraft: Boolean = false,
    val isBlockedOrSpam: Boolean = false,
    val latestMessageId: String,
    val latestMessageTimestampMs: Long,
    val isLatestMessageOutbound: Boolean,
)

data class UnansweredNudgeSuppression(
    val latestMessageId: String,
    val isDismissed: Boolean = false,
    val snoozedUntilEpochMs: Long? = null,
) {
    fun isActiveFor(
        messageId: String,
        nowMillis: Long,
    ): Boolean {
        if (messageId.isBlank() || latestMessageId != messageId) return false
        if (isDismissed) return true
        val snoozeUntil = snoozedUntilEpochMs ?: return false
        return snoozeUntil > nowMillis
    }

    fun serialize(): String =
        if (isDismissed) {
            "DISMISSED|$latestMessageId"
        } else {
            "SNOOZED|$latestMessageId|${snoozedUntilEpochMs ?: 0L}"
        }

    companion object {
        fun parse(raw: String?): UnansweredNudgeSuppression? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split("|")
            if (parts.size < 2) return null
            val messageId = parts[1].trim()
            if (messageId.isEmpty()) return null
            return when (parts[0].trim().uppercase()) {
                "DISMISSED" -> UnansweredNudgeSuppression(latestMessageId = messageId, isDismissed = true)
                "SNOOZED" -> {
                    val until = parts.getOrNull(2)?.trim()?.toLongOrNull() ?: return null
                    UnansweredNudgeSuppression(
                        latestMessageId = messageId,
                        isDismissed = false,
                        snoozedUntilEpochMs = until,
                    )
                }
                else -> null
            }
        }
    }
}

data class UnansweredNudgeResult(
    val threadKey: String,
    val latestMessageId: String,
    val type: UnansweredNudgeType,
    val ageMillis: Long,
    val overdueDays: Int,
    val label: String,
    val contentDescription: String,
)

/**
 * Pure, deterministic, 100% on-device unanswered message nudge evaluator.
 * Exposed publicly from `feature/inbox` for both in-conversation banners and companion
 * `:app` inbox list badges.
 */
object UnansweredNudgeEvaluator {
    const val MIN_OVERDUE_MILLIS: Long = 24L * 60L * 60L * 1000L // 24 hours
    const val MAX_OVERDUE_MILLIS: Long = 7L * 24L * 60L * 60L * 1000L // 7 days
    const val DEFAULT_SNOOZE_DURATION_MILLIS: Long = 24L * 60L * 60L * 1000L // 24 hours
    private const val DAY_MILLIS: Long = 24L * 60L * 60L * 1000L

    private val ELIGIBLE_CATEGORIES: Set<SmsCategory> =
        setOf(
            SmsCategory.PERSONAL,
            SmsCategory.GENERAL,
        )

    @Suppress("LongParameterList")
    fun evaluate(
        input: UnansweredNudgeInput,
        nowMillis: Long,
        nudgesEnabled: Boolean = true,
        suppression: UnansweredNudgeSuppression? = null,
        overdueWindowMillis: LongRange = MIN_OVERDUE_MILLIS..MAX_OVERDUE_MILLIS,
        resources: Resources? = null,
    ): UnansweredNudgeResult? {
        if (!nudgesEnabled || !isEligibleInput(input)) return null
        val ageMillis = nowMillis - input.latestMessageTimestampMs
        if (ageMillis !in overdueWindowMillis) return null
        if (suppression?.isActiveFor(input.latestMessageId, nowMillis) == true) return null
        return buildNudgeResult(input = input, ageMillis = ageMillis, resources = resources)
    }

    private fun isEligibleInput(input: UnansweredNudgeInput): Boolean {
        if (input.latestMessageId.isBlank() || input.latestMessageTimestampMs <= 0L) return false
        if (input.category !in ELIGIBLE_CATEGORIES) return false
        if (input.isArchived || input.isMuted || input.isBlockedOrSpam) return false
        return !(input.isOtp || input.hasAutoPayNotice || input.hasDraft)
    }

    private fun buildNudgeResult(
        input: UnansweredNudgeInput,
        ageMillis: Long,
        resources: Resources? = null,
    ): UnansweredNudgeResult {
        val days = max(1, (ageMillis / DAY_MILLIS).toInt())
        val type =
            if (input.isLatestMessageOutbound) UnansweredNudgeType.FOLLOW_UP else UnansweredNudgeType.REPLY
        val label = resolveNudgeLabel(type = type, days = days, resources = resources)
        val cd = resolveNudgeContentDescription(type = type, days = days, resources = resources)
        return UnansweredNudgeResult(
            threadKey = input.threadKey,
            latestMessageId = input.latestMessageId,
            type = type,
            ageMillis = ageMillis,
            overdueDays = days,
            label = label,
            contentDescription = cd,
        )
    }

    private fun resolveNudgeLabel(
        type: UnansweredNudgeType,
        days: Int,
        resources: Resources?,
    ): String {
        val resId =
            when (type) {
                UnansweredNudgeType.REPLY -> R.plurals.inbox_nudge_reply_label
                UnansweredNudgeType.FOLLOW_UP -> R.plurals.inbox_nudge_followup_label
            }
        val fromResources = resources?.let { res -> runCatching { res.getQuantityString(resId, days, days) }.getOrNull() }
        if (fromResources != null) return fromResources
        val dayPhrase = if (days == 1) "1 day ago" else "$days days ago"
        return when (type) {
            UnansweredNudgeType.REPLY -> "Received $dayPhrase · Reply?"
            UnansweredNudgeType.FOLLOW_UP -> "Sent $dayPhrase · Follow up?"
        }
    }

    private fun resolveNudgeContentDescription(
        type: UnansweredNudgeType,
        days: Int,
        resources: Resources?,
    ): String {
        val resId =
            when (type) {
                UnansweredNudgeType.REPLY -> R.plurals.inbox_nudge_reply_cd
                UnansweredNudgeType.FOLLOW_UP -> R.plurals.inbox_nudge_followup_cd
            }
        val fromResources = resources?.let { res -> runCatching { res.getQuantityString(resId, days, days) }.getOrNull() }
        if (fromResources != null) return fromResources
        val dayPhrase = if (days == 1) "1 day ago" else "$days days ago"
        return when (type) {
            UnansweredNudgeType.REPLY -> "Reply nudge: received $dayPhrase"
            UnansweredNudgeType.FOLLOW_UP -> "Follow-up nudge: sent $dayPhrase"
        }
    }

    /**
     * Evaluates an unanswered nudge directly from [InboxThreadSummary]'s persisted latest message
     * identity and direction, returning `null` when either is missing (for example, legacy rows
     * migrated before direction persistence).
     */
    fun evaluateForThreadSummary(
        summary: InboxThreadSummary,
        nowMillis: Long,
        nudgesEnabled: Boolean = true,
        suppression: UnansweredNudgeSuppression? = null,
        resources: Resources? = null,
    ): UnansweredNudgeResult? {
        val latestMessageId = summary.latestMessageId?.takeIf { it.isNotBlank() } ?: return null
        val isLatestMessageOutbound = summary.isLatestMessageOutbound ?: return null
        return evaluateForThreadSummary(
            summary = summary,
            latestMessageId = latestMessageId,
            isLatestMessageOutbound = isLatestMessageOutbound,
            nowMillis = nowMillis,
            nudgesEnabled = nudgesEnabled,
            suppression = suppression,
            resources = resources,
        )
    }

    /**
     * Convenience helper for companion `:app` inbox list wiring.
     */
    @Suppress("LongParameterList")
    fun evaluateForThreadSummary(
        summary: InboxThreadSummary,
        latestMessageId: String,
        isLatestMessageOutbound: Boolean,
        nowMillis: Long,
        nudgesEnabled: Boolean = true,
        suppression: UnansweredNudgeSuppression? = null,
        resources: Resources? = null,
    ): UnansweredNudgeResult? =
        evaluate(
            input =
                UnansweredNudgeInput(
                    threadKey = summary.threadKey,
                    category = summary.category,
                    isArchived = summary.isArchived,
                    isMuted = summary.isMuted,
                    isOtp = summary.isOtp,
                    hasAutoPayNotice = summary.hasAutoPayNotice,
                    hasDraft = summary.hasDraft,
                    latestMessageId = latestMessageId,
                    latestMessageTimestampMs = summary.timestampEpochMs,
                    isLatestMessageOutbound = isLatestMessageOutbound,
                ),
            nowMillis = nowMillis,
            nudgesEnabled = nudgesEnabled,
            suppression = suppression,
            resources = resources,
        )
}

fun buildUnansweredNudgeMetadataKey(threadKey: String): String = "$UNANSWERED_NUDGE_STATE_PREFIX${threadKey.trim()}"

fun parseUnansweredNudgesPreference(raw: String?): Boolean {
    val normalized = raw?.trim()?.lowercase() ?: return true
    return when (normalized) {
        "false", "0", "off", "no" -> false
        else -> true
    }
}

suspend fun readUnansweredNudgesEnabled(appMetadataDao: AppMetadataDao?): Boolean {
    val raw =
        runCatching {
            appMetadataDao?.getByKey(PREF_UNANSWERED_NUDGES_ENABLED)?.metadataValue
        }.getOrNull()
    return parseUnansweredNudgesPreference(raw)
}

suspend fun readUnansweredNudgeSuppression(
    appMetadataDao: AppMetadataDao?,
    threadKey: String,
): UnansweredNudgeSuppression? {
    if (appMetadataDao == null || threadKey.isBlank()) return null
    val raw =
        runCatching {
            appMetadataDao.getByKey(buildUnansweredNudgeMetadataKey(threadKey))?.metadataValue
        }.getOrNull()
    return UnansweredNudgeSuppression.parse(raw)
}

suspend fun persistUnansweredNudgeDismissal(
    appMetadataDao: AppMetadataDao?,
    threadKey: String,
    latestMessageId: String,
    nowMillis: Long = System.currentTimeMillis(),
) {
    if (appMetadataDao == null || threadKey.isBlank() || latestMessageId.isBlank()) return
    val state = UnansweredNudgeSuppression(latestMessageId = latestMessageId, isDismissed = true)
    appMetadataDao.upsertValue(
        key = buildUnansweredNudgeMetadataKey(threadKey),
        value = state.serialize(),
        nowMillis = nowMillis,
    )
}

suspend fun persistUnansweredNudgeSnooze(
    appMetadataDao: AppMetadataDao?,
    threadKey: String,
    latestMessageId: String,
    nowMillis: Long = System.currentTimeMillis(),
    snoozeDurationMillis: Long = UnansweredNudgeEvaluator.DEFAULT_SNOOZE_DURATION_MILLIS,
) {
    if (appMetadataDao == null || threadKey.isBlank() || latestMessageId.isBlank()) return
    val state =
        UnansweredNudgeSuppression(
            latestMessageId = latestMessageId,
            isDismissed = false,
            snoozedUntilEpochMs = nowMillis + snoozeDurationMillis,
        )
    appMetadataDao.upsertValue(
        key = buildUnansweredNudgeMetadataKey(threadKey),
        value = state.serialize(),
        nowMillis = nowMillis,
    )
}

suspend fun clearUnansweredNudgeSuppression(
    appMetadataDao: AppMetadataDao?,
    threadKey: String,
) {
    if (appMetadataDao == null || threadKey.isBlank()) return
    appMetadataDao.deleteByKey(buildUnansweredNudgeMetadataKey(threadKey))
}

/**
 * Compact badge chip exposed for companion `:app` inbox list rows.
 */
@Composable
fun UnansweredNudgeBadge(
    nudge: UnansweredNudgeResult,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val localizedLabel =
        if (nudge.overdueDays > 0) {
            pluralStringResource(
                id =
                    when (nudge.type) {
                        UnansweredNudgeType.REPLY -> R.plurals.inbox_nudge_reply_label
                        UnansweredNudgeType.FOLLOW_UP -> R.plurals.inbox_nudge_followup_label
                    },
                count = nudge.overdueDays,
                nudge.overdueDays,
            )
        } else {
            nudge.label
        }
    val localizedCd =
        if (nudge.overdueDays > 0) {
            pluralStringResource(
                id =
                    when (nudge.type) {
                        UnansweredNudgeType.REPLY -> R.plurals.inbox_nudge_reply_cd
                        UnansweredNudgeType.FOLLOW_UP -> R.plurals.inbox_nudge_followup_cd
                    },
                count = nudge.overdueDays,
                nudge.overdueDays,
            )
        } else {
            nudge.contentDescription
        }
    Surface(
        color = colors.tertiaryContainer,
        shape = CircleShape,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .semantics(mergeDescendants = true) {
                    contentDescription = localizedCd
                }.testTag("unanswered_nudge_badge_${nudge.threadKey}"),
    ) {
        Text(
            text = localizedLabel,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = colors.onTertiaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/**
 * In-conversation unanswered nudge banner with Dismiss and Snooze actions.
 */
@Composable
fun UnansweredNudgeBanner(
    nudge: UnansweredNudgeResult,
    onDismiss: () -> Unit,
    onSnooze: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val title =
        when (nudge.type) {
            UnansweredNudgeType.REPLY -> stringResource(R.string.inbox_nudge_reply_title)
            UnansweredNudgeType.FOLLOW_UP -> stringResource(R.string.inbox_nudge_followup_title)
        }
    val localizedLabel =
        if (nudge.overdueDays > 0) {
            pluralStringResource(
                id =
                    when (nudge.type) {
                        UnansweredNudgeType.REPLY -> R.plurals.inbox_nudge_reply_label
                        UnansweredNudgeType.FOLLOW_UP -> R.plurals.inbox_nudge_followup_label
                    },
                count = nudge.overdueDays,
                nudge.overdueDays,
            )
        } else {
            nudge.label
        }
    Surface(
        color = colors.tertiaryContainer.copy(alpha = 0.72f),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .testTag("conversation_unanswered_nudge_banner"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = colors.onTertiaryContainer,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onTertiaryContainer,
                    )
                    Text(
                        text = localizedLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onTertiaryContainer.copy(alpha = 0.9f),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val snoozeCd = stringResource(R.string.inbox_nudge_snooze_cd)
                val dismissCd = stringResource(R.string.inbox_nudge_dismiss_cd)
                TextButton(
                    onClick = onSnooze,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = snoozeCd }
                            .testTag("conversation_nudge_snooze_button"),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_nudge_snooze_cta),
                        color = colors.onTertiaryContainer,
                    )
                }
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = dismissCd }
                            .testTag("conversation_nudge_dismiss_button"),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_nudge_dismiss_cta),
                        color = colors.onTertiaryContainer,
                    )
                }
            }
        }
    }
}
