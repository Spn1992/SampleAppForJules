package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton

const val MAX_GROUP_NAME_LENGTH = 64
private const val GROUP_CUSTOM_NAME_METADATA_PREFIX = "group_custom_name:"

fun buildGroupCustomNameMetadataKey(threadKey: String): String = "$GROUP_CUSTOM_NAME_METADATA_PREFIX${threadKey.trim()}"

/**
 * Normalizes a local custom group name:
 * - trims leading/trailing whitespace
 * - treats blank input as `null` (clears custom name so display falls back to participants)
 * - enforces the [MAX_GROUP_NAME_LENGTH] (64-character) limit
 */
fun normalizeCustomGroupName(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return trimmed.take(MAX_GROUP_NAME_LENGTH)
}

suspend fun readCustomGroupName(
    appMetadataDao: AppMetadataDao?,
    threadKey: String,
): String? {
    if (appMetadataDao == null || threadKey.isBlank()) return null
    val raw =
        runCatching {
            appMetadataDao.getByKey(buildGroupCustomNameMetadataKey(threadKey))?.metadataValue
        }.getOrNull()
    return normalizeCustomGroupName(raw)
}

/**
 * Persists or clears the local custom group name in encrypted [AppMetadataDao].
 * Never mutates Android `TelephonyProvider` or outbound MMS PDU headers.
 */
suspend fun saveCustomGroupName(
    appMetadataDao: AppMetadataDao?,
    threadKey: String,
    rawName: String?,
    nowMillis: Long = System.currentTimeMillis(),
): String? {
    val normalized = normalizeCustomGroupName(rawName)
    if (appMetadataDao == null || threadKey.isBlank()) return normalized
    val key = buildGroupCustomNameMetadataKey(threadKey)
    if (normalized == null) {
        appMetadataDao.deleteByKey(key)
    } else {
        appMetadataDao.upsertValue(
            key = key,
            value = normalized,
            nowMillis = nowMillis,
        )
    }
    return normalized
}

@Composable
internal fun GroupRenameDialog(
    currentName: String?,
    fallbackTitle: String,
    onSave: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var draftName by remember(currentName) { mutableStateOf(currentName.orEmpty()) }
    val hasExistingOrDraft = !currentName.isNullOrBlank() || draftName.isNotBlank()

    MySmsModalDialog(
        onDismissRequest = onDismiss,
        testTag = "group_rename_dialog",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.inbox_group_rename_dialog_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.inbox_group_rename_dialog_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            OutlinedTextField(
                value = draftName,
                onValueChange = { updated ->
                    draftName =
                        if (updated.length > MAX_GROUP_NAME_LENGTH) {
                            updated.take(MAX_GROUP_NAME_LENGTH)
                        } else {
                            updated
                        }
                },
                label = { Text(stringResource(R.string.inbox_group_rename_input_label)) },
                placeholder = {
                    Text(
                        fallbackTitle.ifBlank {
                            stringResource(R.string.inbox_group_rename_input_placeholder)
                        },
                    )
                },
                singleLine = true,
                supportingText = {
                    Text(
                        text =
                            stringResource(
                                R.string.inbox_group_rename_counter,
                                draftName.length,
                                MAX_GROUP_NAME_LENGTH,
                            ),
                        modifier = Modifier.testTag("group_rename_char_counter"),
                    )
                },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("group_rename_text_field"),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasExistingOrDraft) {
                    TextButton(
                        onClick = { onSave(null) },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("group_rename_clear_button"),
                    ) {
                        Text(stringResource(R.string.inbox_group_rename_clear_cta))
                    }
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("group_rename_cancel_button"),
                    ) {
                        Text(stringResource(R.string.inbox_group_rename_cancel_cta))
                    }
                    PrivateSmsPrimaryButton(
                        onClick = { onSave(normalizeCustomGroupName(draftName)) },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("group_rename_save_button"),
                    ) {
                        Text(stringResource(R.string.inbox_group_rename_save_cta))
                    }
                }
            }
        }
    }
}
