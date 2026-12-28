package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

@Composable
fun SignaturePreviewRow(
    previewText: String,
    disableActionLabel: String,
    previewTestTag: String,
    disableButtonTestTag: String,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    onDisableSignatureClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(previewTestTag),
        shape = MaterialTheme.shapes.small,
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val reflow = shouldReflowAdaptiveLayout(maxWidth = maxWidth, fontScale = fontScale)
            val stackAction = onDisableSignatureClick != null && reflow
            if (stackAction) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(contentPadding),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Draw,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.padding(top = 2.dp).size(16.dp),
                        )
                        Text(
                            text = previewText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    TextButton(
                        onClick = onDisableSignatureClick!!,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(disableButtonTestTag),
                    ) {
                        Text(disableActionLabel)
                    }
                }
            } else {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(contentPadding),
                    verticalAlignment = if (reflow) Alignment.Top else Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Draw,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier =
                            if (reflow) {
                                Modifier.padding(top = 2.dp).size(16.dp)
                            } else {
                                Modifier.size(16.dp)
                            },
                    )
                    Text(
                        text = previewText,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = if (reflow) Int.MAX_VALUE else 2,
                        overflow = if (reflow) TextOverflow.Clip else TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (onDisableSignatureClick != null) {
                        TextButton(
                            onClick = onDisableSignatureClick,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(disableButtonTestTag),
                        ) {
                            Text(disableActionLabel)
                        }
                    }
                }
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
fun QuickReplyTemplateStrip(
    templates: List<String>,
    onSelectTemplate: (String) -> Unit,
    stripTestTag: String,
    chipTestTag: (Int) -> String,
    modifier: Modifier = Modifier,
    onManageTemplates: (() -> Unit)? = null,
    manageChipTestTag: String = "${stripTestTag}_manage",
    manageChipLabel: String = stringResource(R.string.quick_reply_manage_chip_label),
    templatesRowTestTag: String = "${stripTestTag}_templates",
    maxTemplatesHeight: Dp = Dp.Unspecified,
) {
    if (templates.isEmpty() && onManageTemplates == null) return
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(stripTestTag),
    ) {
        val availableWidth = maxWidth
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (templates.isNotEmpty()) {
                val templatesModifier =
                    if (maxTemplatesHeight != Dp.Unspecified) {
                        Modifier
                            .heightIn(max = maxTemplatesHeight)
                            .verticalScroll(rememberScrollState())
                            .testTag(templatesRowTestTag)
                    } else {
                        Modifier.testTag(templatesRowTestTag)
                    }
                PrivateSmsChipFlowRow(
                    modifier = templatesModifier,
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 8.dp,
                ) {
                    templates.forEachIndexed { index, template ->
                        AssistChip(
                            onClick = { onSelectTemplate(template) },
                            label = {
                                AdaptiveChipLabel(
                                    text = template,
                                    availableWidth = availableWidth,
                                )
                            },
                            border =
                                AssistChipDefaults.assistChipBorder(
                                    enabled = true,
                                    borderColor = controlBorder,
                                    borderWidth = 1.dp,
                                ),
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(chipTestTag(index)),
                        )
                    }
                }
            }
            if (onManageTemplates != null) {
                val manageChipCd = stringResource(R.string.quick_reply_manage_chip_cd)
                AssistChip(
                    onClick = onManageTemplates,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    label = {
                        AdaptiveChipLabel(
                            text = manageChipLabel,
                            availableWidth = availableWidth,
                        )
                    },
                    border =
                        AssistChipDefaults.assistChipBorder(
                            enabled = true,
                            borderColor = controlBorder,
                            borderWidth = 1.dp,
                        ),
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = manageChipCd }
                            .testTag(manageChipTestTag),
                )
            }
        }
    }
}
