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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

@Composable
internal fun StarterSpamPacksSection(
    applyingPackId: StarterSpamPackId?,
    onApplyStarterPack: (StarterSpamPackId) -> Unit,
    modifier: Modifier = Modifier,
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
                isApplyingThisPack = applyingPackId == pack.id,
                isAnyPackApplying = applyingPackId != null,
                onApplyClick = { onApplyStarterPack(pack.id) },
            )
        }
    }
}

@Composable
internal fun StarterSpamPacksSheetHost(
    activeOverlay: BlockingOverlayState,
    applyingPackId: StarterSpamPackId?,
    onApplyStarterPack: (StarterSpamPackId) -> Unit,
    onDismiss: () -> Unit,
) {
    if (activeOverlay is BlockingOverlayState.StarterSpamPacks) {
        StarterSpamPacksSheet(
            applyingPackId = applyingPackId,
            onApplyStarterPack = onApplyStarterPack,
            onDismiss = onDismiss,
        )
    }
}

@Composable
internal fun StarterSpamPacksSheet(
    applyingPackId: StarterSpamPackId?,
    onApplyStarterPack: (StarterSpamPackId) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isApplying = applyingPackId != null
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
            StarterSpamPacks.allPacks.forEach { pack ->
                StarterSpamPackCard(
                    pack = pack,
                    isApplyingThisPack = applyingPackId == pack.id,
                    isAnyPackApplying = isApplying,
                    onApplyClick = { onApplyStarterPack(pack.id) },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !isApplying,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("blocking_starter_packs_sheet_dismiss"),
                ) {
                    Text(stringResource(R.string.blocking_dismiss))
                }
            }
        }
    }
}

@Composable
private fun StarterSpamPackCard(
    pack: StarterSpamPack,
    isApplyingThisPack: Boolean,
    isAnyPackApplying: Boolean,
    onApplyClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val packTitle = stringResource(pack.titleRes)
    val applyCd = stringResource(R.string.blocking_starter_pack_apply_cd_format, packTitle)
    val ruleCountText =
        pluralStringResource(
            R.plurals.blocking_starter_pack_rule_count,
            pack.ruleCount,
            pack.ruleCount,
        )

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
            Text(
                text = packTitle,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
            )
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
                Text(
                    text = ruleCountText,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier =
                        Modifier
                            .align(Alignment.CenterVertically)
                            .padding(end = 8.dp),
                )
                Button(
                    onClick = onApplyClick,
                    enabled = !isAnyPackApplying,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = applyCd }
                            .testTag("blocking_starter_pack_apply_${pack.id.tagKey}"),
                ) {
                    Text(
                        text =
                            if (isApplyingThisPack) {
                                stringResource(R.string.blocking_starter_pack_applying)
                            } else {
                                stringResource(R.string.blocking_starter_pack_apply_cta)
                            },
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
    val packTitle = stringResource(packId.titleRes)
    val removedText =
        pluralStringResource(R.plurals.blocking_count_block_rules, removedRulesCount, removedRulesCount)
    return stringResource(
        R.string.blocking_status_starter_pack_undone_format,
        packTitle,
        removedText,
    )
}
