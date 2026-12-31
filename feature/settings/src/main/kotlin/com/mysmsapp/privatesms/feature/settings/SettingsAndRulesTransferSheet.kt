package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.model.SettingsAndRulesImportPreview

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsAndRulesImportPreviewSheet(
    preview: SettingsAndRulesImportPreview,
    isApplying: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = { if (!isApplying) onDismiss() },
        sheetState = sheetState,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 12.dp)
                    .testTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_SHEET),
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

            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !isApplying,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_CANCEL_BUTTON),
                ) {
                    Text(text = stringResource(R.string.settings_import_settings_rules_cancel_cta))
                }
                Button(
                    onClick = onConfirm,
                    enabled = !isApplying && counts.totalItemsCount > 0,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(SettingsTestTags.SETTINGS_IMPORT_PREVIEW_CONFIRM_BUTTON),
                ) {
                    Text(text = stringResource(R.string.settings_import_settings_rules_confirm_cta))
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
