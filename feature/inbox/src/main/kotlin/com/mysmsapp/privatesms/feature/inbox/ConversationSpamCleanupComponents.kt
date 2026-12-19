package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import java.util.Locale

internal const val CUSTOM_FOLDER_MAX_LENGTH = 40

private val RESERVED_CUSTOM_FOLDER_NAMES =
    setOf(
        "personal",
        "transactions",
        "promotions",
        "all messages",
        "all",
        "spam",
        "blocked",
        "starred",
        "archived",
        "trash",
        "vault",
        "custom folder",
    )

private val SPAM_OR_QUARANTINED_CATEGORIES =
    setOf(
        "spam",
        "blocked",
        "quarantined",
        "quarantine",
        "junk",
    )

enum class CustomFolderValidationError {
    BLANK,
    TOO_LONG,
    RESERVED_NAME,
}

internal fun validateCustomFolderName(rawInput: String): CustomFolderValidationError? {
    val trimmed = rawInput.trim()
    return when {
        trimmed.isEmpty() -> CustomFolderValidationError.BLANK
        trimmed.length > CUSTOM_FOLDER_MAX_LENGTH -> CustomFolderValidationError.TOO_LONG
        trimmed.lowercase(Locale.ROOT) in RESERVED_CUSTOM_FOLDER_NAMES -> CustomFolderValidationError.RESERVED_NAME
        else -> null
    }
}

internal fun isSpamOrQuarantinedCategory(category: String): Boolean =
    category.trim().lowercase(Locale.ROOT) in SPAM_OR_QUARANTINED_CATEGORIES

@Composable
internal fun EmptySpamConfirmationDialog(
    spamCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    InboxConfirmationDialog(
        title = stringResource(R.string.inbox_empty_spam_dialog_title),
        body =
            pluralStringResource(
                R.plurals.inbox_empty_spam_dialog_body,
                spamCount,
                spamCount,
            ),
        confirmLabel = stringResource(R.string.inbox_empty_spam_confirm_cta),
        cancelLabel = stringResource(R.string.inbox_vault_lock_cancel_cta),
        dialogTestTag = "empty_spam_confirmation_dialog",
        cancelTestTag = "empty_spam_cancel_btn",
        confirmTestTag = "empty_spam_confirm_btn",
        isDestructive = true,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

@Composable
internal fun SpamCleanupBanner(
    spamCount: Int,
    isSelectionMode: Boolean,
    selectedCount: Int,
    onToggleSelectionMode: () -> Unit,
    onBulkDeleteSelected: () -> Unit,
    onRequestEmptySpam: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val summaryText =
        pluralStringResource(
            R.plurals.inbox_spam_cleanup_banner,
            spamCount,
            spamCount,
        )
    AccessibleStatusBanner(
        message = summaryText,
        severity = AccessibleStatusBannerSeverity.Warning,
        leadingIcon = Icons.Outlined.DeleteSweep,
        leadingIconContentDescription = null,
        actionsContent = {
            TextButton(
                onClick = onRequestEmptySpam,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("spam_cleanup_empty_btn"),
            ) {
                Text(
                    text = stringResource(R.string.inbox_banner_empty_spam),
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (isSelectionMode && selectedCount > 0) {
                TextButton(
                    onClick = onBulkDeleteSelected,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("spam_cleanup_bulk_delete_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_spam_cleanup_delete_selected_cta, selectedCount),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            TextButton(
                onClick = onToggleSelectionMode,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("spam_cleanup_select_btn"),
            ) {
                Text(
                    text =
                        stringResource(
                            if (isSelectionMode) {
                                R.string.inbox_all_messages_select_cancel_cta
                            } else {
                                R.string.inbox_spam_cleanup_select_cta
                            },
                        ),
                )
            }
        },
        modifier = modifier.testTag("spam_cleanup_banner"),
    )
}
