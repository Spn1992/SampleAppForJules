package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveEqualButtonRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.model.SettingsAndRulesImportPreview

@Composable
internal fun SettingsAndRulesImportPreviewSheet(
    preview: SettingsAndRulesImportPreview,
    isApplying: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    applyError: String? = null,
) {
    MySmsModalBottomSheet(
        onDismissRequest = { if (!isApplying) onDismiss() },
        allowScrimDismiss = !isApplying,
        confirmDismiss = { !isApplying },
        testTag = SettingsTestTags.SETTINGS_IMPORT_PREVIEW_SHEET,
        scrollable = true,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_import_settings_rules_preview_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.settings_import_settings_rules_preview_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            val counts = preview.counts
            if (counts.totalItemsCount == 0) {
                Text(
                    text = stringResource(R.string.settings_import_settings_rules_preview_empty_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_COUNTS),
                )
            } else {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {}
                            .testTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_COUNTS),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text =
                            stringResource(
                                R.string.settings_import_settings_rules_preview_settings_count,
                                counts.settingsCount,
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            stringResource(
                                R.string.settings_import_settings_rules_preview_folders_count,
                                counts.customFoldersCount,
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            stringResource(
                                R.string.settings_import_settings_rules_preview_sender_rules_count,
                                counts.senderRulesCount,
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            stringResource(
                                R.string.settings_import_settings_rules_preview_keyword_rules_count,
                                counts.keywordRulesCount,
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            stringResource(
                                R.string.settings_import_settings_rules_preview_block_rules_count,
                                counts.blockRulesCount,
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            stringResource(
                                R.string.settings_import_settings_rules_preview_trusted_senders_count,
                                counts.trustedSendersCount,
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            if (preview.skippedEntriesCount > 0) {
                Text(
                    text =
                        stringResource(
                            R.string.settings_import_settings_rules_preview_skipped_note,
                            preview.skippedEntriesCount,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (applyError != null) {
                AccessibleStatusBanner(
                    message = applyError,
                    severity = AccessibleStatusBannerSeverity.Error,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_APPLY_ERROR),
                )
            }

            if (isApplying) {
                val applyingStatus = stringResource(R.string.settings_import_settings_rules_applying_status)
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                            .testTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_APPLYING_STATUS),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AccessibleProgressIndicator(
                        contentDescription = applyingStatus,
                        variant = AccessibleProgressIndicatorVariant.Circular,
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                    Text(
                        text = applyingStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            AdaptiveEqualButtonRow(
                horizontalSpacing = 12.dp,
                verticalSpacing = 8.dp,
                reverseOrderWhenStacked = true,
                firstButton = { buttonModifier, _ ->
                    OutlinedButton(
                        onClick = onDismiss,
                        enabled = !isApplying,
                        modifier =
                            buttonModifier
                                .heightIn(min = 48.dp)
                                .testTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_CANCEL_BUTTON),
                    ) {
                        Text(text = stringResource(R.string.settings_import_settings_rules_cancel_cta))
                    }
                },
                secondButton = { buttonModifier, _ ->
                    Button(
                        onClick = onConfirm,
                        enabled = !isApplying && counts.totalItemsCount > 0,
                        modifier =
                            buttonModifier
                                .heightIn(min = 48.dp)
                                .testTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_CONFIRM_BUTTON),
                    ) {
                        if (isApplying) {
                            AccessibleProgressIndicator(
                                contentDescription = stringResource(R.string.settings_import_settings_rules_applying_status),
                                variant = AccessibleProgressIndicatorVariant.Circular,
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(text = stringResource(R.string.settings_import_settings_rules_confirm_cta))
                    }
                },
            )
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
