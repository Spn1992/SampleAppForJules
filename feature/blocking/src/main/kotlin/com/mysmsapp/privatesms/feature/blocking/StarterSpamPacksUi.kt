package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

@Composable
internal fun StarterSpamPacksSection(
    applyingPackId: StarterSpamPackId?,
    onApplyStarterPack: (StarterSpamPackId) -> Unit,
    modifier: Modifier = Modifier,
    starterPackStatuses: Map<StarterSpamPackId, StarterSpamPackStatus> = emptyMap(),
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                .testTag("blocking_starter_packs_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Shield,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.blocking_starter_packs_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = stringResource(R.string.blocking_starter_packs_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        StarterSpamPacks.allPacks.forEach { pack ->
            StarterSpamPackCard(
                pack = pack,
                status = starterPackStatuses[pack.id],
                isApplyingThisPack = applyingPackId == pack.id,
                isAnyPackApplying = applyingPackId != null,
                onApplyClick = { onApplyStarterPack(pack.id) },
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun StarterSpamPacksSheetHost(
    activeOverlay: BlockingOverlayState,
    applyingPackId: StarterSpamPackId?,
    onApplyStarterPack: (StarterSpamPackId) -> Unit,
    onDismiss: () -> Unit,
    onViewRules: () -> Unit = onDismiss,
    starterPackStatuses: Map<StarterSpamPackId, StarterSpamPackStatus> = emptyMap(),
    sheetFeedbackMessage: String? = null,
    sheetFeedbackRes: BlockingTextResource? = null,
    sheetFeedbackIsError: Boolean = false,
    showViewRulesAction: Boolean = false,
) {
    if (activeOverlay is BlockingOverlayState.StarterSpamPacks) {
        StarterSpamPacksSheet(
            applyingPackId = applyingPackId,
            onApplyStarterPack = onApplyStarterPack,
            onDismiss = onDismiss,
            onViewRules = onViewRules,
            starterPackStatuses = starterPackStatuses,
            sheetFeedbackMessage = sheetFeedbackMessage,
            sheetFeedbackRes = sheetFeedbackRes,
            sheetFeedbackIsError = sheetFeedbackIsError,
            showViewRulesAction = showViewRulesAction,
        )
    }
}

@Suppress("LongParameterList")
@Composable
internal fun StarterSpamPacksSheet(
    applyingPackId: StarterSpamPackId?,
    onApplyStarterPack: (StarterSpamPackId) -> Unit,
    onDismiss: () -> Unit,
    onViewRules: () -> Unit = onDismiss,
    starterPackStatuses: Map<StarterSpamPackId, StarterSpamPackStatus> = emptyMap(),
    sheetFeedbackMessage: String? = null,
    sheetFeedbackRes: BlockingTextResource? = null,
    sheetFeedbackIsError: Boolean = false,
    showViewRulesAction: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val isApplying = applyingPackId != null
    val resolvedFeedback = sheetFeedbackRes?.resolve() ?: sheetFeedbackMessage
    MySmsModalBottomSheet(
        onDismissRequest = { if (!isApplying) onDismiss() },
        allowScrimDismiss = !isApplying,
        containerColor = colors.surfaceContainerLowest,
        testTag = "blocking_starter_packs_sheet",
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.blocking_starter_packs_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.blocking_starter_packs_sheet_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            if (!resolvedFeedback.isNullOrBlank()) {
                val feedbackContainerColor =
                    if (sheetFeedbackIsError) colors.errorContainer else colors.secondaryContainer
                val feedbackContentColor =
                    if (sheetFeedbackIsError) colors.onErrorContainer else colors.onSecondaryContainer
                val feedbackLiveRegion =
                    if (sheetFeedbackIsError) LiveRegionMode.Assertive else LiveRegionMode.Polite
                Surface(
                    color = feedbackContainerColor,
                    shape = MaterialTheme.shapes.medium,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = feedbackLiveRegion }
                            .testTag("blocking_starter_packs_sheet_feedback"),
                ) {
                    Text(
                        text = resolvedFeedback,
                        style = MaterialTheme.typography.bodySmall,
                        color = feedbackContentColor,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
            StarterSpamPacks.allPacks.forEach { pack ->
                StarterSpamPackCard(
                    pack = pack,
                    status = starterPackStatuses[pack.id],
                    isApplyingThisPack = applyingPackId == pack.id,
                    isAnyPackApplying = isApplying,
                    onApplyClick = { onApplyStarterPack(pack.id) },
                )
            }
            AdaptiveActionRow {
                if (showViewRulesAction) {
                    TextButton(
                        onClick = onViewRules,
                        enabled = !isApplying,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("blocking_starter_packs_sheet_view_rules"),
                    ) {
                        Text(stringResource(R.string.blocking_starter_packs_view_rules))
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    enabled = !isApplying,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("blocking_starter_packs_sheet_dismiss"),
                ) {
                    Text(stringResource(R.string.blocking_starter_packs_done))
                }
            }
        }
    }
}

@Composable
private fun StarterSpamPackCard(
    pack: StarterSpamPack,
    status: StarterSpamPackStatus?,
    isApplyingThisPack: Boolean,
    isAnyPackApplying: Boolean,
    onApplyClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val packTitle = stringResource(pack.titleRes)
    val effectiveStatus =
        status ?: StarterSpamPackStatus(
            packId = pack.id,
            activeRuleCount = 0,
            totalRuleCount = pack.ruleCount,
        )
    val ruleCountText =
        pluralStringResource(
            R.plurals.blocking_starter_pack_rule_count,
            pack.ruleCount,
            pack.ruleCount,
        )
    val buttonLabel =
        when {
            isApplyingThisPack -> stringResource(R.string.blocking_starter_pack_applying)
            effectiveStatus.isFullyApplied -> stringResource(R.string.blocking_starter_pack_applied_cta)
            effectiveStatus.isPartiallyApplied -> stringResource(R.string.blocking_starter_pack_add_remaining_cta)
            else -> stringResource(R.string.blocking_starter_pack_apply_cta)
        }
    var isRulesExpanded by rememberSaveable(pack.id) { mutableStateOf(false) }
    val toggleRulesLabel =
        if (isRulesExpanded) {
            stringResource(R.string.blocking_starter_pack_hide_rules_cta)
        } else {
            stringResource(R.string.blocking_starter_pack_show_rules_cta)
        }

    Surface(
        color = colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("blocking_starter_pack_card_${pack.id.tagKey}"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = packTitle,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    modifier =
                        Modifier
                            .align(Alignment.CenterVertically)
                            .padding(end = 8.dp),
                )
                StarterSpamPackStatusBadge(
                    packId = pack.id,
                    status = effectiveStatus,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
            Text(
                text = stringResource(pack.descriptionRes),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.align(Alignment.CenterVertically),
                ) {
                    Text(
                        text = ruleCountText,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                    TextButton(
                        onClick = { isRulesExpanded = !isRulesExpanded },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .disclosureState(expanded = isRulesExpanded)
                                .accessibleLabelWithContext(
                                    visibleLabel = toggleRulesLabel,
                                    supplementalContext = packTitle,
                                ).testTag("blocking_starter_pack_preview_toggle_${pack.id.tagKey}"),
                    ) {
                        Text(text = toggleRulesLabel)
                    }
                }
                Button(
                    onClick = onApplyClick,
                    enabled = !isAnyPackApplying && !effectiveStatus.isFullyApplied,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .accessibleLabelWithContext(
                                visibleLabel = buttonLabel,
                                supplementalContext = packTitle,
                            ).testTag("blocking_starter_pack_apply_${pack.id.tagKey}"),
                ) {
                    Text(text = buttonLabel)
                }
            }
            if (isRulesExpanded) {
                HorizontalDivider(color = controlBorder)
                StarterSpamPackRulePreviewList(
                    pack = pack,
                    status = effectiveStatus,
                )
            }
        }
    }
}

@Composable
private fun StarterSpamPackStatusBadge(
    packId: StarterSpamPackId,
    status: StarterSpamPackStatus,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val (containerColor, contentColor, label) =
        when (status.state) {
            StarterSpamPackApplyState.APPLIED ->
                Triple(
                    colors.primaryContainer,
                    colors.onPrimaryContainer,
                    stringResource(R.string.blocking_starter_pack_status_applied),
                )

            StarterSpamPackApplyState.PARTIALLY_APPLIED ->
                Triple(
                    colors.secondaryContainer,
                    colors.onSecondaryContainer,
                    stringResource(
                        R.string.blocking_starter_pack_status_partial_format,
                        status.activeRuleCount,
                        status.totalRuleCount,
                    ),
                )

            StarterSpamPackApplyState.NOT_APPLIED ->
                Triple(
                    colors.surfaceContainerHighest,
                    colors.onSurfaceVariant,
                    stringResource(R.string.blocking_starter_pack_status_not_applied),
                )
        }
    Surface(
        color = containerColor,
        shape = CircleShape,
        modifier = modifier.testTag("blocking_starter_pack_status_${packId.tagKey}"),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = contentColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun StarterSpamPackRulePreviewList(
    pack: StarterSpamPack,
    status: StarterSpamPackStatus,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("blocking_starter_pack_rules_${pack.id.tagKey}"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        pack.rules.forEach { spec ->
            val isRuleActive =
                StarterSpamPacks.normalizedRuleKey(spec)?.let { it in status.activeRuleKeys } == true
            val kindLabel = stringResource(spec.kind.labelRes)
            val activeLabel =
                if (isRuleActive) {
                    stringResource(R.string.blocking_starter_pack_rule_active)
                } else {
                    stringResource(R.string.blocking_starter_pack_rule_inactive)
                }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = kindLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.primary,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    Text(
                        text = activeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isRuleActive) colors.primary else colors.onSurfaceVariant,
                    )
                }
                Text(
                    text = spec.pattern,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = colors.onSurface,
                )
                if (spec.noteRes != null) {
                    Text(
                        text = stringResource(spec.noteRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun BlockingTextResource.StarterPackAppliedSummary.resolveStarterPackAppliedSummary(): String {
    val packTitle = stringResource(packId.titleRes)
    val addedText =
        pluralStringResource(R.plurals.blocking_count_block_rules, addedRulesCount, addedRulesCount)
    val duplicateText =
        pluralStringResource(R.plurals.blocking_count_duplicates, duplicateCount, duplicateCount)
    if (reEnabledRulesCount > 0) {
        val reEnabledText =
            pluralStringResource(
                R.plurals.blocking_count_reenabled_rules,
                reEnabledRulesCount,
                reEnabledRulesCount,
            )
        return when {
            addedRulesCount > 0 && duplicateCount > 0 ->
                stringResource(
                    R.string.blocking_status_starter_pack_applied_added_reenabled_skipped_format,
                    packTitle,
                    addedText,
                    reEnabledText,
                    duplicateText,
                )

            addedRulesCount > 0 ->
                stringResource(
                    R.string.blocking_status_starter_pack_applied_added_reenabled_format,
                    packTitle,
                    addedText,
                    reEnabledText,
                )

            duplicateCount > 0 ->
                stringResource(
                    R.string.blocking_status_starter_pack_applied_reenabled_skipped_format,
                    packTitle,
                    reEnabledText,
                    duplicateText,
                )

            else ->
                stringResource(
                    R.string.blocking_status_starter_pack_applied_reenabled_format,
                    packTitle,
                    reEnabledText,
                )
        }
    }
    return when {
        addedRulesCount > 0 && duplicateCount > 0 ->
            stringResource(
                R.string.blocking_status_starter_pack_applied_with_duplicates_format,
                packTitle,
                addedText,
                duplicateText,
            )

        addedRulesCount > 0 ->
            stringResource(
                R.string.blocking_status_starter_pack_applied_format,
                packTitle,
                addedText,
            )

        else ->
            stringResource(
                R.string.blocking_status_starter_pack_all_duplicates_format,
                packTitle,
                duplicateText,
            )
    }
}

@Composable
internal fun BlockingTextResource.StarterPackUndone.resolveStarterPackUndone(): String {
    val totalReverted = removedRulesCount + reEnabledRevertedCount
    val revertedText =
        pluralStringResource(R.plurals.blocking_count_block_rules, totalReverted, totalReverted)
    if (appliedPackCount > 1) {
        return stringResource(
            R.string.blocking_status_starter_pack_undone_session_format,
            revertedText,
        )
    }
    val packTitle = stringResource(packId.titleRes)
    return stringResource(
        R.string.blocking_status_starter_pack_undone_format,
        packTitle,
        revertedText,
    )
}
