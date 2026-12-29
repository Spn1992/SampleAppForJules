package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.QuickReplyManagerContent
import com.mysmsapp.privatesms.core.designsystem.component.QuickReplyManagerCopy
import com.mysmsapp.privatesms.core.designsystem.component.QuickReplyManagerTags
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

/**
 * Optional composition-local handler allowing hosts (such as [SettingsRoute] via `MainActivity`)
 * to wire quick-reply template reordering into [SettingsCustomQuickRepliesCard].
 */
val LocalSettingsQuickReplyReorderHandler =
    staticCompositionLocalOf<((fromIndex: Int, toIndex: Int) -> Unit)?> { null }

private val SettingsQuickReplyManagerTags =
    QuickReplyManagerTags(
        emptyState = null,
        addButton = SettingsWaveD9TestTags.QUICK_REPLIES_ADD_BUTTON,
        capacityHint = SettingsWaveD9TestTags.QUICK_REPLIES_CAPACITY_HINT,
        resetButton = SettingsWaveD9TestTags.QUICK_REPLIES_RESET_BUTTON,
        errorBanner = SettingsWaveD9TestTags.QUICK_REPLIES_ERROR_BANNER,
        errorRetryButton = SettingsWaveD9TestTags.QUICK_REPLIES_ERROR_RETRY_BUTTON,
        errorDismissButton = SettingsWaveD9TestTags.QUICK_REPLIES_ERROR_DISMISS_BUTTON,
        dialogInput = SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_INPUT,
        dialogSaveButton = SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_SAVE_BUTTON,
        dialogCancelButton = SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_CANCEL_BUTTON,
        deleteConfirmDialog = SettingsWaveD9TestTags.QUICK_REPLIES_DELETE_CONFIRM_DIALOG,
        deleteConfirmButton = SettingsWaveD9TestTags.QUICK_REPLIES_DELETE_CONFIRM_BUTTON,
        deleteDismissButton = SettingsWaveD9TestTags.QUICK_REPLIES_DELETE_DISMISS_BUTTON,
        resetConfirmDialog = SettingsWaveD9TestTags.QUICK_REPLIES_RESET_CONFIRM_DIALOG,
        resetConfirmButton = SettingsWaveD9TestTags.QUICK_REPLIES_RESET_CONFIRM_BUTTON,
        resetDismissButton = SettingsWaveD9TestTags.QUICK_REPLIES_RESET_DISMISS_BUTTON,
        discardDialog = SettingsWaveD9TestTags.QUICK_REPLIES_DISCARD_DIALOG,
        discardConfirmButton = SettingsWaveD9TestTags.QUICK_REPLIES_DISCARD_CONFIRM_BUTTON,
        discardKeepButton = SettingsWaveD9TestTags.QUICK_REPLIES_DISCARD_KEEP_BUTTON,
        templateRow = null,
        moveUpButton = SettingsWaveD9TestTags::quickReplyMoveUpButton,
        moveDownButton = SettingsWaveD9TestTags::quickReplyMoveDownButton,
        editButton = SettingsWaveD9TestTags::quickReplyEditButton,
        deleteButton = SettingsWaveD9TestTags::quickReplyDeleteButton,
    )

@Composable
private fun settingsQuickReplyManagerCopy(): QuickReplyManagerCopy =
    QuickReplyManagerCopy(
        emptyMessage = stringResource(R.string.settings_quick_replies_empty),
        addCta = stringResource(R.string.settings_quick_replies_add_cta),
        resetCta = stringResource(R.string.settings_quick_replies_reset_cta),
        addDialogTitle = stringResource(R.string.settings_quick_replies_add_dialog_title),
        editDialogTitle = stringResource(R.string.settings_quick_replies_edit_dialog_title),
        inputLabel = stringResource(R.string.settings_quick_replies_input_label),
        inputPlaceholder = stringResource(R.string.settings_quick_replies_input_placeholder),
        saveCta = stringResource(R.string.settings_quick_replies_save_cta),
        cancelCta = stringResource(R.string.settings_dialog_cancel),
        emptyError = stringResource(R.string.settings_quick_replies_error_empty),
        duplicateError = stringResource(R.string.settings_quick_replies_error_duplicate),
        tooLongError =
            stringResource(
                R.string.settings_quick_replies_error_too_long,
                CustomQuickRepliesStore.MAX_TEMPLATE_LENGTH,
            ),
        limitError =
            stringResource(
                R.string.settings_quick_replies_error_limit,
                CustomQuickRepliesStore.MAX_TEMPLATES_COUNT,
            ),
        deleteConfirmTitle = stringResource(R.string.settings_quick_replies_delete_confirm_title),
        deleteConfirmBodyRes = R.string.settings_quick_replies_delete_confirm_body,
        deleteConfirmCta = stringResource(R.string.settings_quick_replies_delete_confirm_cta),
        resetConfirmTitle = stringResource(R.string.settings_quick_replies_reset_confirm_title),
        resetConfirmBody = stringResource(R.string.settings_quick_replies_reset_confirm_body),
        resetConfirmCta = stringResource(R.string.settings_quick_replies_reset_confirm_cta),
        moveUpContentDescriptionRes = DesignSystemR.string.quick_reply_move_up_cd,
        moveDownContentDescriptionRes = DesignSystemR.string.quick_reply_move_down_cd,
        editContentDescriptionRes = R.string.settings_quick_replies_edit_cd,
        deleteContentDescriptionRes = R.string.settings_quick_replies_delete_cd,
        discardTitle = stringResource(R.string.settings_discard_changes_title),
        discardBody = stringResource(R.string.settings_discard_changes_body),
        discardConfirmCta = stringResource(R.string.settings_discard_changes_confirm_cta),
        discardKeepCta = stringResource(R.string.settings_discard_changes_keep_cta),
        capacityHint =
            stringResource(
                DesignSystemR.string.quick_reply_manager_capacity_hint,
                CustomQuickRepliesStore.MAX_TEMPLATES_COUNT,
            ),
        retryCta = stringResource(DesignSystemR.string.quick_reply_manager_retry_cta),
        dismissCta = stringResource(DesignSystemR.string.quick_reply_manager_dismiss_cta),
    )

@Composable
@Suppress("LongParameterList")
internal fun SettingsCustomQuickRepliesCard(
    templates: List<String>,
    onAddQuickReply: (String) -> Unit,
    onEditQuickReply: (index: Int, newText: String) -> Unit,
    onDeleteQuickReply: (index: Int) -> Unit,
    onResetQuickRepliesToDefaults: () -> Unit,
    modifier: Modifier = Modifier,
    initialExpanded: Boolean = false,
    showCollapseToggle: Boolean = !initialExpanded,
    showTitle: Boolean = true,
    onReorderQuickReply: ((fromIndex: Int, toIndex: Int) -> Unit)? = null,
    quickReplyErrorMessage: String? = null,
    onRetryQuickReplyMutation: (() -> Unit)? = null,
    onDismissQuickReplyError: (() -> Unit)? = null,
) {
    val effectiveOnReorderQuickReply = onReorderQuickReply ?: LocalSettingsQuickReplyReorderHandler.current
    var isManagerExpanded by remember(initialExpanded) { mutableStateOf(initialExpanded) }

    SettingsCardSurface(
        modifier = modifier.testTag(SettingsWaveD9TestTags.QUICK_REPLIES_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (showTitle) {
                    Text(
                        text = stringResource(R.string.settings_quick_replies_title),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = stringResource(R.string.settings_quick_replies_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text =
                    pluralStringResource(
                        R.plurals.settings_quick_replies_count_format,
                        templates.size,
                        templates.size,
                    ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )

            if (showCollapseToggle) {
                OutlinedButton(
                    onClick = { isManagerExpanded = !isManagerExpanded },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .disclosureState(isManagerExpanded)
                            .testTag(SettingsWaveD9TestTags.QUICK_REPLIES_MANAGE_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(
                        text =
                            if (isManagerExpanded) {
                                stringResource(R.string.settings_quick_replies_hide_cta)
                            } else {
                                stringResource(R.string.settings_quick_replies_manage_cta)
                            },
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            if (isManagerExpanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                QuickReplyManagerContent(
                    templates = templates,
                    onAddTemplate = onAddQuickReply,
                    onEditTemplate = onEditQuickReply,
                    onDeleteTemplate = onDeleteQuickReply,
                    onResetToDefaults = onResetQuickRepliesToDefaults,
                    onReorderTemplate = effectiveOnReorderQuickReply,
                    maxTemplateLength = CustomQuickRepliesStore.MAX_TEMPLATE_LENGTH,
                    maxTemplatesCount = CustomQuickRepliesStore.MAX_TEMPLATES_COUNT,
                    tags = SettingsQuickReplyManagerTags,
                    copy = settingsQuickReplyManagerCopy(),
                    showRowDividers = false,
                    rowContentSpacing = 2.dp,
                    templateListSpacing = 12.dp,
                    emptyStateTextStyle = MaterialTheme.typography.bodySmall,
                    errorMessage = quickReplyErrorMessage,
                    onRetryError = onRetryQuickReplyMutation,
                    onDismissError = onDismissQuickReplyError,
                )
            }
        }
    }
}
