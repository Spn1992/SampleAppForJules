package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

data class SpamProtectionStats(
    val totalQuarantinedCount: Int = 0,
    val ruleBlockedCount: Int = 0,
    val spamDetectedCount: Int = 0,
    val unknownSenderCount: Int = 0,
    val activeRulesCount: Int = 0,
    val ruleHitCounts: Map<String, Int> = emptyMap(),
)

internal fun computeSpamProtectionStats(
    rules: List<BlockRuleItem>,
    quarantinedMessages: List<QuarantinedMessageItem>,
): SpamProtectionStats {
    var ruleBlocked = 0
    var spamDetected = 0
    var unknownSender = 0
    val hitCounts = HashMap<String, Int>()

    for (message in quarantinedMessages) {
        when (val reason = message.reason) {
            is QuarantineReason.BlockedRule -> {
                ruleBlocked++
                hitCounts[reason.ruleId] = (hitCounts[reason.ruleId] ?: 0) + 1
            }

            QuarantineReason.Spam -> spamDetected++
            QuarantineReason.UnknownSender -> unknownSender++
        }
    }

    return SpamProtectionStats(
        totalQuarantinedCount = quarantinedMessages.size,
        ruleBlockedCount = ruleBlocked,
        spamDetectedCount = spamDetected,
        unknownSenderCount = unknownSender,
        activeRulesCount = rules.count { it.isEnabled },
        ruleHitCounts = hitCounts,
    )
}

@Composable
internal fun SpamProtectionSummaryCard(
    stats: SpamProtectionStats,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder

    Surface(
        color = colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 4.dp)
                .testTag("blocking_spam_stats_card"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Shield,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(16.dp),
                )
                SectionHeader(
                    title = stringResource(R.string.blocking_stats_title),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                )
            }
            val fontScale = LocalDensity.current.fontScale
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val useCompactRow = maxWidth >= 240.dp && fontScale < 1.3f
                if (useCompactRow) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ProtectionStatPill(
                            label = stringResource(R.string.blocking_stats_rule_blocked_label),
                            count = stats.ruleBlockedCount,
                            testTag = "blocking_stat_rule_blocked",
                            modifier = Modifier.weight(1f),
                        )
                        ProtectionStatPill(
                            label = stringResource(R.string.blocking_stats_spam_caught_label),
                            count = stats.spamDetectedCount,
                            testTag = "blocking_stat_spam_caught",
                            modifier = Modifier.weight(1f),
                        )
                        ProtectionStatPill(
                            label = stringResource(R.string.blocking_stats_active_rules_label),
                            count = stats.activeRulesCount,
                            testTag = "blocking_stat_active_rules",
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ProtectionStatPill(
                            label = stringResource(R.string.blocking_stats_rule_blocked_label),
                            count = stats.ruleBlockedCount,
                            testTag = "blocking_stat_rule_blocked",
                        )
                        ProtectionStatPill(
                            label = stringResource(R.string.blocking_stats_spam_caught_label),
                            count = stats.spamDetectedCount,
                            testTag = "blocking_stat_spam_caught",
                        )
                        ProtectionStatPill(
                            label = stringResource(R.string.blocking_stats_active_rules_label),
                            count = stats.activeRulesCount,
                            testTag = "blocking_stat_active_rules",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProtectionStatPill(
    label: String,
    count: Int,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surface,
        shape = MaterialTheme.shapes.small,
        modifier =
            modifier
                .semantics(mergeDescendants = true) {}
                .testTag(testTag),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = colors.onSurface,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}
